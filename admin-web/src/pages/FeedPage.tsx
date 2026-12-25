import { Fragment, useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import {
  api,
  ApiException,
  feedAssignmentPath,
  feedModerationPath,
  feedReportsPath,
  feedResolvePath,
  type FeedAssignee,
  type FeedContentFilter,
  type FeedReport,
  type FeedReportStatus,
  type FeedTargetType,
  type FeedTargetState,
  type ReportPage,
  type ReportQueueSummary,
} from '../api';
import { useSession } from '../auth';
import { canOperate } from '../lib/roles';
import { FEED_REASON_KEYS, labelFromMap, useI18n, type StringKey } from '../i18n';
import { useLatestRequest, useVisiblePolling } from '../lib/async';
import { expectPage, expectRecords, isRecord } from '../lib/shape';
import {
  UUID_RE,
  enumParam,
  pageParam,
  useUrlState,
  uuidParam,
} from '../lib/url-state';
import {
  Chip,
  ConfirmDialog,
  Empty,
  ErrorBlock,
  Loading,
  Pager,
  RefreshControl,
  SelectAllCheckbox,
  Toast,
  fmtNum,
  fmtTime,
  useApiErrorMessage,
  useToast,
} from '../components/ui';
import { ReportVideoPreview } from '../components/ReportVideoPreview';
import { ReportCasePanel } from '../components/ReportCasePanel';
import { ReportBulkActions } from '../components/ReportBulkActions';

const PAGE_SIZE = 25;
const POLL_MS = 60_000;
const MAX_REASON = 500;
const STATUSES: FeedReportStatus[] = ['OPEN', 'REVIEWED', 'DISMISSED'];
const CONTENTS: [FeedContentFilter, StringKey][] = [
  ['ALL', 'feed.filter.allContent'],
  ['SHORT_VIDEO', 'feed.type.shortVideo'],
  ['NOTE', 'feed.type.note'],
  ['POST', 'feed.type.post'],
  ['COMMENT', 'feed.type.comment'],
];

const TYPE_KEY: Record<FeedTargetType, StringKey> = {
  POST: 'feed.type.post', COMMENT: 'feed.type.comment', NOTE: 'feed.type.note',
};
const HIDE_KEY: Record<FeedTargetType, StringKey> = {
  POST: 'feed.action.hidePost', COMMENT: 'feed.action.hideComment', NOTE: 'feed.action.hideNote',
};

const STATUS_KEY: Record<FeedReportStatus, StringKey> = {
  OPEN: 'feed.status.open',
  REVIEWED: 'feed.status.reviewed',
  DISMISSED: 'feed.status.dismissed',
};

const STATE_KEY: Record<FeedTargetState, StringKey> = {
  VISIBLE: 'feed.state.visible',
  HIDDEN: 'feed.state.hidden',
  DELETED: 'feed.state.deleted',
};

const STATE_TONE: Record<FeedTargetState, string> = {
  VISIBLE: 'success',
  HIDDEN: 'high',
  DELETED: 'low',
};

const slaHoursParam = {
  fallback: '',
  parse: (raw: string | null) => {
    if (!raw || !/^\d{1,4}$/.test(raw)) return '';
    const n = Number(raw);
    return n >= 1 && n <= 720 ? String(n) : '';
  },
};

const FEED_URL_PARAMS = {
  status: enumParam(['OPEN', 'REVIEWED', 'DISMISSED'] as const, 'OPEN'),
  content: enumParam(['ALL', 'SHORT_VIDEO', 'NOTE', 'POST', 'COMMENT'] as const, 'ALL'),
  assignee: {
    fallback: '',
    parse: (raw: string | null) => {
      if (!raw) return '';
      if (raw === 'ME' || raw === 'UNASSIGNED') return raw;
      return UUID_RE.test(raw) ? raw.toLowerCase() : '';
    },
  },
  overdue: enumParam(['', 'true'] as const, ''),
  slaHours: slaHoursParam,
  page: pageParam(),
  report: uuidParam(),
};

const SUMMARY_KEYS: [keyof ReportQueueSummary, StringKey][] = [
  ['open', 'reports.summary.open'],
  ['reviewed', 'reports.summary.reviewed'],
  ['dismissed', 'reports.summary.dismissed'],
  ['overdue', 'reports.summary.overdue'],
  ['unassigned', 'reports.summary.unassigned'],
  ['total', 'reports.summary.total'],
];

function normalizeSummary(raw: unknown): ReportQueueSummary | undefined {
  if (!isRecord(raw)) return undefined;
  const keys: (keyof ReportQueueSummary)[] = [
    'open', 'reviewed', 'dismissed', 'overdue', 'unassigned', 'total', 'slaHours',
  ];
  if (!keys.every((key) => typeof raw[key] === 'number' && Number.isFinite(raw[key]))) {
    return undefined;
  }
  return raw as unknown as ReportQueueSummary;
}

function normalizeReportPage(value: unknown): ReportPage<FeedReport> {
  const page = expectPage<FeedReport>(value, 'feed reports');
  const summary = normalizeSummary((value as Record<string, unknown>).summary);
  return summary ? { ...page, summary } : page;
}

export default function FeedPage() {
  const { t } = useI18n();
  const { isAdmin, me } = useSession();
  const canOperateUi = me === null ? true : canOperate(me.role);
  const [url, updateUrl] = useUrlState(FEED_URL_PARAMS);
  const status = url.status as FeedReportStatus;
  const content = url.content as FeedContentFilter;
  const assigneeFilter = url.assignee;
  const overdue = url.overdue === 'true';
  const slaHours = url.slaHours;
  const page = Number(url.page);
  const reportId = url.report;
  const [assignees, setAssignees] = useState<FeedAssignee[]>([]);
  const [assigneesFailed, setAssigneesFailed] = useState(false);
  const [editingAssignment, setEditingAssignment] = useState<{
    report: FeedReport;
    userId: string;
  } | null>(null);
  const [assignError, setAssignError] = useState<unknown>(null);
  const [data, setData] = useState<ReportPage<FeedReport> | null>(null);
  const [failed, setFailed] = useState(false);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [actionError, setActionError] = useState<unknown>(null);
  const [stale, setStale] = useState(false);
  const [updatedAt, setUpdatedAt] = useState<Date | null>(null);
  const [refreshing, setRefreshing] = useState(false);
  const [busyIds, setBusyIds] = useState<Set<string>>(new Set());
  const [expanded, setExpanded] = useState<Set<string>>(new Set());
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [hiding, setHiding] = useState<FeedReport | null>(null);
  const [unhiding, setUnhiding] = useState<FeedReport | null>(null);
  // Dismiss / mark-reviewed are irreversible one-click status changes, so
  // they go through the same confirm pattern as the reason-guarded hide.
  const [resolving, setResolving] = useState<{
    report: FeedReport;
    next: 'REVIEWED' | 'DISMISSED';
  } | null>(null);
  const latest = useLatestRequest();
  const latestAssignees = useLatestRequest();
  const formatError = useApiErrorMessage();
  const toast = useToast();
  const [assigneesError, setAssigneesError] = useState<unknown>(null);
  const dataKeyRef = useRef('');
  const queryKey = `${status}|${content}|${assigneeFilter}|${overdue ? '1' : ''}|${slaHours}|${page}`;

  const load = useCallback((clearBanner = true) => {
    if (clearBanner) setActionError(null);
    setFailed(false);
    setRefreshing(true);
    const requestKey = queryKey;
    latest(
      api<unknown>(
        feedReportsPath(
          status,
          page,
          PAGE_SIZE,
          content,
          assigneeFilter,
          overdue,
          slaHours ? Number(slaHours) : undefined,
        ),
      ).then(normalizeReportPage),
      (res, err) => {
        setRefreshing(false);
        if (res) {
          setData(res);
          dataKeyRef.current = requestKey;
          setExpanded((previous) => {
            const visible = new Set(res.items.map((item) => item.id));
            return new Set([...previous].filter((id) => visible.has(id)));
          });
          setSelected((previous) => {
            if (previous.size === 0) return previous;
            const actionable = new Set(
              res.items.filter((item) => item.status === 'OPEN').map((item) => item.id),
            );
            return new Set([...previous].filter((id) => actionable.has(id)));
          });
          setUpdatedAt(new Date());
          setLoadError(null);
          setStale(false);
          // A mutation (resolve/hide) can shrink the list so the requested page
          // no longer exists; clamp and let the effect refetch once so the
          // pager never reads "page > total".
          const totalPages = Math.max(1, Math.ceil(res.total / PAGE_SIZE));
          if (page > totalPages - 1) {
            updateUrl({ page: String(totalPages - 1) }, { replace: true });
          }
        } else {
          setLoadError(err);
          // A failed refetch for a DIFFERENT filter must not keep showing the
          // previous filter's actionable rows; only a same-view poll may mark
          // the current rows stale.
          if (dataKeyRef.current === requestKey) setStale(true);
          else setFailed(true);
        }
      },
    );
  }, [status, page, content, assigneeFilter, overdue, slaHours, queryKey, latest, updateUrl]);

  const pollLoad = useCallback(() => load(false), [load]);

  const loadAssignees = useCallback(() => {
    setAssigneesFailed(false);
    setAssigneesError(null);
    latestAssignees(
      api<unknown>('/api/v1/admin/feed/assignees')
        .then((res) => expectRecords<FeedAssignee>(res, 'feed assignees')),
      (res, err) => {
        if (res) setAssignees(res);
        else {
          setAssigneesFailed(true);
          setAssigneesError(err);
        }
      },
    );
  }, [latestAssignees]);

  useEffect(() => {
    setExpanded(new Set());
    setSelected(new Set());
    load(true);
  }, [load]);
  useEffect(() => {
    if (isAdmin) loadAssignees();
  }, [isAdmin, loadAssignees]);
  useVisiblePolling(pollLoad, POLL_MS);

  // Deep-linked report (?report=<uuid> from the command palette): expand and
  // highlight the matching row when it is on the loaded page, otherwise show
  // a clear hint that the report is outside the current filter/page.
  const reportMissing = Boolean(reportId && data && !data.items.some((r) => r.id === reportId));
  useEffect(() => {
    if (!reportId || !data) return;
    if (!data.items.some((r) => r.id === reportId)) return;
    setExpanded((previous) => (previous.has(reportId) ? previous : new Set(previous).add(reportId)));
  }, [reportId, data]);

  const run = async (
    report: FeedReport,
    call: () => Promise<unknown>,
    success: string,
  ) => {
    setBusyIds((prev) => new Set(prev).add(report.id));
    setActionError(null);
    try {
      await call();
      toast.show(success);
      load(true);
    } catch (err) {
      if (err instanceof ApiException && [
        'REPORT_ASSIGNMENT_CONFLICT',
        'REPORT_RESOLUTION_CONFLICT',
        'NOTE_CONFLICT',
        'NOTE_UNAVAILABLE',
      ].includes(err.code)) {
        load(false);
      }
      setActionError(err);
    } finally {
      setBusyIds((prev) => {
        const next = new Set(prev);
        next.delete(report.id);
        return next;
      });
    }
  };

  const hide = (report: FeedReport, reason: string) => {
    void run(report, () =>
      api(feedModerationPath(report, 'hide'), {
        method: 'POST',
        body: { reason },
      }),
    t('feed.success.hidden'),
    ).finally(() => setHiding(null));
  };

  const unhide = (report: FeedReport, reason: string) => {
    void run(report, () =>
      api(
        feedModerationPath(report, 'unhide'),
        reason ? { method: 'POST', body: { reason } } : { method: 'POST' },
      ),
    t('feed.success.unhidden'),
    ).finally(() => setUnhiding(null));
  };

  const resolve = (report: FeedReport, next: 'REVIEWED' | 'DISMISSED', reason: string) =>
    void run(report, () =>
      api(feedResolvePath(report.id), {
        method: 'POST',
        body: {
          status: next,
          ...(reason && { reason }),
          ...(report.resolutionRevision !== undefined && { expectedRevision: report.resolutionRevision }),
          expectedStatus: report.status,
        },
      }),
    t('feed.success.resolved'),
    ).finally(() => setResolving(null));

  const assign = (report: FeedReport, userId: string | null, fromDialog = false) => {
    setBusyIds((prev) => new Set(prev).add(report.id));
    setActionError(null);
    setAssignError(null);
    api(feedAssignmentPath(report.id), {
      method: 'PATCH',
      body: { assigneeId: userId, expectedRevision: report.assignmentRevision },
    })
      .then(() => {
        toast.show(t('feed.success.assigned'));
        setEditingAssignment(null);
        setAssignError(null);
        load(true);
      })
      .catch((err) => {
        if (err instanceof ApiException && err.code === 'REPORT_ASSIGNMENT_CONFLICT') {
          setEditingAssignment(null);
          setAssignError(null);
          setActionError(err);
          load(false);
        } else if (fromDialog) {
          setAssignError(err);
          setActionError(null);
        } else {
          setEditingAssignment(null);
          setActionError(err);
        }
      })
      .finally(() => {
        setBusyIds((prev) => {
          const nextIds = new Set(prev);
          nextIds.delete(report.id);
          return nextIds;
        });
      });
  };

  const toggle = (id: string) => {
    const next = new Set(expanded);
    if (next.has(id)) next.delete(id);
    else next.add(id);
    setExpanded(next);
  };

  const toggleSelected = (id: string) => {
    setSelected((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  };

  const copyTargetId = async (targetId: string, opener?: HTMLElement | null) => {
    const returnFocus = opener
      ?? (document.activeElement instanceof HTMLElement ? document.activeElement : null);
    try {
      if (navigator.clipboard?.writeText) {
        await navigator.clipboard.writeText(targetId);
      } else {
        // Clipboard API needs a secure context; plain-HTTP LAN consoles use
        // the selection fallback so the ID is still copyable.
        const area = document.createElement('textarea');
        area.value = targetId;
        area.setAttribute('readonly', '');
        area.style.position = 'fixed';
        area.style.opacity = '0';
        document.body.appendChild(area);
        try {
          area.select();
          if (!document.execCommand?.('copy')) throw new Error('copy failed');
        } finally {
          // Always remove the temporary field and restore keyboard focus to
          // the button even when execCommand throws.
          area.remove();
          if (returnFocus?.isConnected) returnFocus.focus({ preventScroll: true });
        }
      }
      toast.show(t('feed.target.copied'));
    } catch {
      toast.show(t('feed.target.copyFailed'));
    }
  };

  const totalPages = data ? Math.max(1, Math.ceil(data.total / PAGE_SIZE)) : 1;
  const filtered = status !== 'OPEN' || content !== 'ALL' || assigneeFilter !== ''
    || overdue || slaHours !== '';
  const actionableItems = data ? data.items.filter((r) => r.status === 'OPEN') : [];
  const allSelected = actionableItems.length > 0
    && actionableItems.every((r) => selected.has(r.id));
  const someSelected = actionableItems.some((r) => selected.has(r.id));
  const selectedIds = actionableItems.filter((r) => selected.has(r.id)).map((r) => r.id);
  const selectedHasNote = actionableItems.some((r) => selected.has(r.id) && r.targetType === 'NOTE');
  const toggleSelectAll = () => {
    if (allSelected) {
      setSelected(new Set());
    } else {
      setSelected(new Set(actionableItems.map((r) => r.id)));
    }
  };
  const clearFilters = () => {
    updateUrl(
      {
        status: 'OPEN',
        content: 'ALL',
        assignee: '',
        overdue: '',
        slaHours: '',
        page: '0',
        report: '',
      },
      { replace: true },
    );
  };

  return (
    <>
      <RefreshControl
        updatedAt={updatedAt}
        onRefresh={() => load(true)}
        refreshing={refreshing}
        stale={stale}
      />
      {data?.summary && (
        <section className="summary-section" aria-label={t('reports.summary.title')}>
          <div className="status-grid summary-grid">
            {SUMMARY_KEYS.map(([key, labelKey]) => (
              <div className="card status-item" key={key}>
                <span className="muted meta-copy">{t(labelKey)}</span>
                <strong>{fmtNum(data.summary![key])}</strong>
              </div>
            ))}
          </div>
          <div className="muted meta-copy">
            {t('reports.summary.sla', { hours: data.summary.slaHours })}
          </div>
        </section>
      )}
      <div className="filters">
        <label className="filter-field">
          <span>{t('feed.status')}</span>
          <select
            className="select"
            aria-label={t('feed.status')}
            value={status}
            onChange={(e) => {
              updateUrl({ status: e.target.value, page: '0', report: '' });
              // Keep the previous list while the refetch is in flight (the
              // stale-until-replaced pattern used by Users/Alerts/Audit)
              // instead of flashing the full loading state.
            }}
          >
            {STATUSES.map((s) => (
              <option key={s} value={s}>{t(STATUS_KEY[s])}</option>
            ))}
          </select>
        </label>
        <label className="filter-field">
          <span>{t('feed.filter.content')}</span>
          <select className="select" value={content} onChange={(e) => {
            updateUrl({ content: e.target.value, page: '0', report: '' });
          }}>
            {CONTENTS.map(([value, key]) => <option key={value} value={value}>{t(key)}</option>)}
          </select>
        </label>
        <label className="filter-field">
          <span>{t('feed.assignment.assignee')}</span>
          <select className="select" value={assigneeFilter} onChange={(e) => {
            updateUrl({ assignee: e.target.value, page: '0', report: '' });
          }}>
            <option value="">{t('feed.assignment.anyone')}</option>
            <option value="ME">{t('feed.assignment.mine')}</option>
            <option value="UNASSIGNED">{t('feed.assignment.unassigned')}</option>
            {isAdmin && assignees.filter((person) => person.userId !== me?.userId).map((person) => (
              <option key={person.userId} value={person.userId}>{person.displayName || person.userId}</option>
            ))}
          </select>
        </label>
        <label className="check-row filter-check">
          <input
            type="checkbox"
            checked={overdue}
            onChange={(e) => {
              updateUrl({ overdue: e.target.checked ? 'true' : '', page: '0', report: '' });
            }}
          />
          <span>{t('reports.filter.overdue')}</span>
        </label>
        <label className="filter-field">
          <span>{t('reports.filter.slaHours')}</span>
          <input
            className="input"
            style={{ width: 96 }}
            type="number"
            min={1}
            max={720}
            placeholder="24"
            aria-label={t('reports.filter.slaHours')}
            value={slaHours}
            onChange={(e) => {
              updateUrl({ slaHours: e.target.value, page: '0', report: '' });
            }}
          />
        </label>
        {isAdmin && assigneesFailed && (
          <span className="form-error dialog-inline-error" role="alert">
            <span>{assigneesError !== null ? formatError(assigneesError) : t('common.error')}</span>
            <button type="button" className="btn ghost sm" onClick={loadAssignees}>
              {t('common.retry')}
            </button>
          </span>
        )}
      </div>

      {/* An action failure must not hide the queue underneath it: the banner
          names the failed mutation while the rows stay actionable. A list
          failure keeps the full ErrorBlock (there is nothing to show). */}
      {actionError !== null && !failed && (
        <div className="form-error" role="alert">
          {formatError(actionError)}
        </div>
      )}

      {reportMissing && (
        <div className="deep-link-banner" role="status">
          <span>{t('deepLink.reportNotFound', { id: reportId })}</span>
          <button
            type="button"
            className="btn ghost sm"
            onClick={() => updateUrl({ report: '' }, { replace: true })}
          >
            {t('common.close')}
          </button>
        </div>
      )}

      {failed && <ErrorBlock onRetry={() => load(true)} error={loadError} retrying={refreshing} />}

      {failed ? null : !data ? (
        <Loading />
      ) : data.items.length === 0 ? (
        <Empty
          title={!filtered ? t('feed.empty.open.title') : undefined}
          hint={filtered ? t('common.empty.filtered') : t('feed.empty.open.hint')}
          onClearFilters={filtered ? clearFilters : undefined}
        />
      ) : (
        <>
          {canOperateUi && (
            <ReportBulkActions
              family="feed"
              selectedIds={selectedIds}
              assignees={assignees}
              isAdmin={isAdmin}
              selectedHasNote={selectedHasNote}
              onCompleted={() => {
                setSelected(new Set());
                load(true);
              }}
            />
          )}
          <div className={`table-wrap feed-table responsive-cards${canOperateUi ? ' select-cards' : ''}`}>
            <table>
              <thead>
                <tr>
                  {canOperateUi && (
                    <th scope="col" className="col-select">
                      <SelectAllCheckbox
                        checked={allSelected}
                        indeterminate={someSelected && !allSelected}
                        onChange={toggleSelectAll}
                        label={t('common.selectAll')}
                        disabled={actionableItems.length === 0}
                      />
                    </th>
                  )}
                  <th scope="col" className="col-lo col-opt">{t('feed.col.type')}</th>
                  <th scope="col">{t('feed.col.content')}</th>
                  <th scope="col" className="col-lo">{t('feed.col.reason')}</th>
                  <th scope="col" className="col-lo">{t('feed.col.author')}</th>
                  <th scope="col" className="col-lo col-opt">{t('feed.col.reporter')}</th>
                  <th scope="col" className="col-lo col-opt">{t('feed.col.target')}</th>
                  <th scope="col" className="col-lo">{t('feed.col.state')}</th>
                  <th scope="col" className="col-lo">{t('feed.col.reported')}</th>
                  <th scope="col" className="col-actions">{t('feed.col.actions')}</th>
                </tr>
              </thead>
              <tbody>
                {data.items.map((r) => {
                  const open = expanded.has(r.id);
                  const caseOpen = reportId === r.id;
                  const rawBody = r.messageSnapshot ?? r.targetBody;
                  const body = rawBody !== null && rawBody !== undefined && rawBody.trim() !== ''
                    ? rawBody
                    : null;
                  const text = body ?? '—';
                  const longBody = text.length > 60;
                  const targetState: FeedTargetState = r.targetDeleted
                    ? 'DELETED'
                    : r.targetHidden
                      ? 'HIDDEN'
                      : 'VISIBLE';
                  const typeLabel = t(r.shortVideo
                    ? r.targetType === 'COMMENT' ? 'feed.type.shortVideoComment' : 'feed.type.shortVideo'
                    : TYPE_KEY[r.targetType]);
                  const canAssign = r.status === 'OPEN' && r.assignmentRevision !== undefined;
                  const assignedToMe = !!me && r.assigneeId === me.userId;
                  const resolvedLabel = r.resolvedByName || r.resolvedBy || null;
                  const hasResolutionMeta = r.status !== 'OPEN'
                    && Boolean(resolvedLabel || r.resolvedAt || r.resolutionReason);
                  const hasHiddenMeta = r.targetHidden
                    && Boolean(r.hiddenByName || r.hiddenBy || r.hiddenAt || r.hiddenReason);
                  return (
                    <Fragment key={r.id}>
                      <tr
                        className={caseOpen ? 'plain row-highlight' : 'plain'}
                        data-report-id={r.id}
                      >
                        {canOperateUi && (
                          <td className="col-select">
                            <label className="check-hit">
                              <input
                                type="checkbox"
                                className="checkbox"
                                aria-label={`${t('common.select')} ${r.id}`}
                                disabled={r.status !== 'OPEN'}
                                checked={selected.has(r.id)}
                                onChange={() => toggleSelected(r.id)}
                              />
                              <span>{t('common.select')}</span>
                            </label>
                          </td>
                        )}
                        <td data-label={t('feed.col.type')} className="col-lo col-opt">
                          {typeLabel}
                        </td>
                        <td data-label={t('feed.col.content')}>
                          <div
                            className={open ? 'snippet feed-report-text' : longBody ? 'truncate' : 'feed-report-text'}
                            title={!open && longBody ? text : undefined}
                          >
                            {text}
                          </div>
                          {((open && r.details) || (!body && r.details)) && (
                            <div className="muted feed-report-details">
                              {r.details}
                            </div>
                          )}
                          {body && (longBody || r.details) && (
                            <button
                              type="button"
                              className="btn ghost sm feed-expand-btn"
                              aria-expanded={open}
                              onClick={() => toggle(r.id)}
                            >
                              {t(open ? 'feed.collapse' : 'feed.expand')}
                            </button>
                          )}
                          {canOperateUi && r.targetHasVideo && !r.targetDeleted && (
                            <ReportVideoPreview key={r.id} reportId={r.id} />
                          )}
                          {r.targetChanged && <div className="muted feed-report-details">{t('feed.note.changed')}</div>}
                          {r.assignmentRevision !== undefined && (
                            <div className="muted feed-report-details">
                              {t('feed.assignment.assignee')}{' · '}
                              {r.assigneeName || r.assigneeId || t('feed.assignment.unassigned')}
                            </div>
                          )}
                        </td>
                        <td data-label={t('feed.col.reason')} className="col-lo">
                          <Chip>{labelFromMap(FEED_REASON_KEYS, r.reason, t)}</Chip>
                        </td>
                        <td data-label={t('feed.col.author')} className="col-lo">
                          {r.authorId ? (
                            <Link className="row-link" to={`/users?userId=${encodeURIComponent(r.authorId)}`}>
                              {r.authorName ?? r.authorId}
                            </Link>
                          ) : (
                            r.authorName ?? r.authorId ?? '—'
                          )}
                        </td>
                        <td data-label={t('feed.col.reporter')} className="col-lo col-opt">
                          <Link className="row-link" to={`/users?userId=${encodeURIComponent(r.reporterId)}`}>
                            {r.reporterName || r.reporterId}
                          </Link>
                        </td>
                        <td data-label={t('feed.col.target')} className="col-lo col-opt">
                          <div className="feed-target-id">
                            <span className="mono">{r.targetId}</span>
                            <button
                              type="button"
                              className="btn ghost sm"
                              aria-label={`${t('feed.target.copy')} ${r.targetId}`}
                              onClick={(e) => void copyTargetId(r.targetId, e.currentTarget)}
                            >
                              {t('feed.target.copy')}
                            </button>
                          </div>
                        </td>
                        <td data-label={t('feed.col.state')} className="col-lo">
                          <Chip tone={STATE_TONE[targetState]}>
                            {t(STATE_KEY[targetState])}
                          </Chip>
                          {hasHiddenMeta && (
                            <div className="muted feed-report-details">
                              {t('feed.hidden.meta', { name: r.hiddenByName || r.hiddenBy || '—' })}
                              {r.hiddenAt ? ` · ${fmtTime(r.hiddenAt)}` : ''}
                              {r.hiddenReason && <div>{r.hiddenReason}</div>}
                            </div>
                          )}
                        </td>
                        <td data-label={t('feed.col.reported')} className="col-lo col-time">
                          <div>{fmtTime(r.createdAt)}</div>
                          {r.overdue && (
                            <Chip
                              tone="critical"
                              label={r.slaDueAt
                                ? t('reports.slaDue', { time: fmtTime(r.slaDueAt) })
                                : undefined}
                            >
                              {t('reports.overdue')}
                            </Chip>
                          )}
                          {hasResolutionMeta && (
                            <div className="muted feed-report-details">
                              {resolvedLabel || '—'}
                              {r.resolvedAt ? ` · ${fmtTime(r.resolvedAt)}` : ''}
                              {r.resolutionReason && <div>{r.resolutionReason}</div>}
                            </div>
                          )}
                        </td>
                        <td data-label={t('feed.col.actions')} className="col-actions">
                          <div className="action-row">
                            <button
                              type="button"
                              className="btn ghost sm"
                              aria-expanded={caseOpen}
                              onClick={() => {
                                updateUrl({ report: caseOpen ? '' : r.id });
                              }}
                            >
                              {t(caseOpen ? 'case.close' : 'case.open')}
                            </button>
                            {canOperateUi && targetState === 'VISIBLE' && !r.targetChanged && (
                              <button
                                className="btn danger sm"
                                disabled={busyIds.has(r.id)}
                                onClick={() => setHiding(r)}
                              >
                                {t('feed.action.hide')}
                              </button>
                            )}
                            {canOperateUi && targetState === 'HIDDEN' && !r.targetChanged && (
                              <button
                                className="btn sm"
                                disabled={busyIds.has(r.id)}
                                onClick={() => setUnhiding(r)}
                              >
                                {t('feed.action.unhide')}
                              </button>
                            )}
                            {canOperateUi && canAssign && isAdmin && (
                              <button className="btn sm" disabled={busyIds.has(r.id)} onClick={() => {
                                setAssignError(null);
                                setEditingAssignment({ report: r, userId: r.assigneeId ?? '' });
                              }}>
                                {t('feed.assignment.edit')}
                              </button>
                            )}
                            {canOperateUi && canAssign && !isAdmin && me && (!r.assigneeId || assignedToMe) && (
                              <button className="btn sm" disabled={busyIds.has(r.id)} onClick={() => {
                                assign(r, assignedToMe ? null : me.userId);
                              }}>
                                {t(assignedToMe ? 'feed.assignment.release' : 'feed.assignment.claim')}
                              </button>
                            )}
                            {canOperateUi && r.status === 'OPEN' && (
                              <>
                                <button
                                  className="btn ghost sm"
                                  disabled={busyIds.has(r.id)}
                                  onClick={() => setResolving({ report: r, next: 'DISMISSED' })}
                                >
                                  {t('feed.action.dismiss')}
                                </button>
                                <button
                                  className="btn primary sm"
                                  disabled={busyIds.has(r.id)}
                                  onClick={() => setResolving({ report: r, next: 'REVIEWED' })}
                                >
                                  {t('feed.action.review')}
                                </button>
                              </>
                            )}
                          </div>
                        </td>
                      </tr>
                      {caseOpen && (
                        <tr className="plain case-row">
                          <td colSpan={canOperateUi ? 10 : 9}>
                            <ReportCasePanel
                              family="feed"
                              reportId={r.id}
                              refreshToken={updatedAt?.getTime()}
                              canNote={canOperateUi}
                            />
                          </td>
                        </tr>
                      )}
                    </Fragment>
                  );
                })}
              </tbody>
            </table>
          </div>
          <Pager
            page={page}
            totalPages={totalPages}
            onPage={(next) => updateUrl({ page: String(next), report: '' })}
          />
        </>
      )}

      {hiding && (
        <ConfirmDialog
          title={t(HIDE_KEY[hiding.targetType])}
          requireReason
          confirmDanger
          maxReasonLength={MAX_REASON}
          busy={busyIds.has(hiding.id)}
          onConfirm={(reason) => hide(hiding, reason)}
          onCancel={() => setHiding(null)}
        />
      )}

      {unhiding && (
        <ConfirmDialog
          title={t('feed.action.unhide')}
          allowReason
          requireReason={unhiding.targetType === 'NOTE'}
          maxReasonLength={MAX_REASON}
          busy={busyIds.has(unhiding.id)}
          onConfirm={(reason) => unhide(unhiding, reason)}
          onCancel={() => setUnhiding(null)}
        />
      )}

      {resolving && (
        <ConfirmDialog
          title={t(
            resolving.next === 'DISMISSED' ? 'feed.action.dismiss' : 'feed.action.review',
          )}
          requireReason={resolving.report.targetType === 'NOTE'}
          allowReason={resolving.report.targetType !== 'NOTE'}
          maxReasonLength={MAX_REASON}
          confirmDanger={resolving.next === 'DISMISSED'}
          busy={busyIds.has(resolving.report.id)}
          onConfirm={(reason) => {
            const { report, next } = resolving;
            resolve(report, next, reason);
          }}
          onCancel={() => setResolving(null)}
        />
      )}
      {editingAssignment && (
        <ConfirmDialog
          title={t('feed.assignment.edit')}
          busy={busyIds.has(editingAssignment.report.id)}
          confirmDisabled={editingAssignment.userId === (editingAssignment.report.assigneeId ?? '')}
          onConfirm={() => assign(editingAssignment.report, editingAssignment.userId || null, true)}
          onCancel={() => {
            setAssignError(null);
            setEditingAssignment(null);
          }}
        >
          <label className="field">
            <span>{t('feed.assignment.assignee')}</span>
            <select
              className="select"
              disabled={busyIds.has(editingAssignment.report.id)}
              value={editingAssignment.userId}
              onChange={(e) => {
                setAssignError(null);
                setEditingAssignment({ ...editingAssignment, userId: e.target.value });
              }}
            >
              <option value="">{t('feed.assignment.unassigned')}</option>
              {editingAssignment.report.assigneeId && !assignees.some((person) => person.userId === editingAssignment.report.assigneeId) && (
                <option value={editingAssignment.report.assigneeId} disabled>
                  {editingAssignment.report.assigneeName || editingAssignment.report.assigneeId}
                </option>
              )}
              {assignees.map((person) => (
                <option key={person.userId} value={person.userId}>{person.displayName || person.userId}</option>
              ))}
            </select>
          </label>
          {assignError !== null && (
            <div className="form-error" role="alert">
              {formatError(assignError)}
            </div>
          )}
          {assigneesFailed && (
            <div className="form-error dialog-inline-error" role="alert">
              <span>{t('common.error')}</span>
              <button type="button" className="btn ghost sm" onClick={loadAssignees}>
                {t('common.retry')}
              </button>
            </div>
          )}
        </ConfirmDialog>
      )}
      <Toast message={toast.message} />
    </>
  );
}
