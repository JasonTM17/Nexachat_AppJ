import { Fragment, useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import {
  api,
  ApiException,
  safetyAssignmentPath,
  safetyReportsPath,
  safetyResolvePath,
  type FeedAssignee,
  type FeedReportStatus,
  type ReportPage,
  type ReportQueueSummary,
  type SafetyReport,
  type SafetyReportTargetType,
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
import { EvidenceDialog } from '../components/EvidenceDialog';
import { ReportCasePanel } from '../components/ReportCasePanel';
import { ReportBulkActions } from '../components/ReportBulkActions';

const PAGE_SIZE = 25;
const POLL_MS = 60_000;
const MAX_REASON = 500;
const STATUSES: FeedReportStatus[] = ['OPEN', 'REVIEWED', 'DISMISSED'];
const TYPES: [SafetyReportTargetType | '', StringKey][] = [
  ['', 'reports.filter.allTypes'],
  ['USER', 'reports.type.user'],
  ['MESSAGE', 'reports.type.message'],
  ['CONVERSATION', 'reports.type.conversation'],
];

const STATUS_KEY: Record<FeedReportStatus, StringKey> = {
  OPEN: 'feed.status.open',
  REVIEWED: 'feed.status.reviewed',
  DISMISSED: 'feed.status.dismissed',
};

const STATUS_TONE: Record<FeedReportStatus, string> = {
  OPEN: 'high',
  REVIEWED: 'success',
  DISMISSED: 'low',
};

const TYPE_KEY: Record<SafetyReportTargetType, StringKey> = {
  USER: 'reports.type.user',
  MESSAGE: 'reports.type.message',
  CONVERSATION: 'reports.type.conversation',
};

const REASON_HINT_KEY: Record<SafetyReportTargetType, StringKey> = {
  USER: 'reports.target.hint.user',
  MESSAGE: 'reports.target.hint.message',
  CONVERSATION: 'reports.target.hint.conversation',
};

const slaHoursParam = {
  fallback: '',
  parse: (raw: string | null) => {
    if (!raw || !/^\d{1,4}$/.test(raw)) return '';
    const n = Number(raw);
    return n >= 1 && n <= 720 ? String(n) : '';
  },
};

const REPORTS_URL_PARAMS = {
  status: enumParam(['OPEN', 'REVIEWED', 'DISMISSED'] as const, 'OPEN'),
  targetType: enumParam(['', 'USER', 'MESSAGE', 'CONVERSATION'] as const, ''),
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

function normalizeReportPage(value: unknown): ReportPage<SafetyReport> {
  const page = expectPage<SafetyReport>(value, 'safety reports');
  const summary = normalizeSummary((value as Record<string, unknown>).summary);
  return summary ? { ...page, summary } : page;
}

export default function ReportsPage() {
  const { t } = useI18n();
  const { isAdmin, me } = useSession();
  const canOperateUi = me === null ? true : canOperate(me.role);
  const [url, updateUrl] = useUrlState(REPORTS_URL_PARAMS);
  const status = url.status as FeedReportStatus;
  const targetType = url.targetType as SafetyReportTargetType | '';
  const assigneeFilter = url.assignee;
  const overdue = url.overdue === 'true';
  const slaHours = url.slaHours;
  const page = Number(url.page);
  const reportId = url.report;
  const [assignees, setAssignees] = useState<FeedAssignee[]>([]);
  const [assigneesFailed, setAssigneesFailed] = useState(false);
  const [editingAssignment, setEditingAssignment] = useState<{
    report: SafetyReport;
    userId: string;
  } | null>(null);
  const [data, setData] = useState<ReportPage<SafetyReport> | null>(null);
  const [failed, setFailed] = useState(false);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [actionError, setActionError] = useState<unknown>(null);
  const [stale, setStale] = useState(false);
  const [updatedAt, setUpdatedAt] = useState<Date | null>(null);
  const [refreshing, setRefreshing] = useState(false);
  const [busyIds, setBusyIds] = useState<Set<string>>(new Set());
  const [expanded, setExpanded] = useState<Set<string>>(new Set());
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [evidenceId, setEvidenceId] = useState<string | null>(null);
  const [resolving, setResolving] = useState<{
    report: SafetyReport;
    next: 'REVIEWED' | 'DISMISSED';
  } | null>(null);
  const latest = useLatestRequest();
  const latestAssignees = useLatestRequest();
  const formatError = useApiErrorMessage();
  const toast = useToast();
  const [assigneesError, setAssigneesError] = useState<unknown>(null);
  const [assignError, setAssignError] = useState<unknown>(null);
  const dataKeyRef = useRef('');
  const queryKey = `${status}|${targetType}|${assigneeFilter}|${overdue ? '1' : ''}|${slaHours}|${page}`;

  const load = useCallback((clearBanner = true) => {
    if (clearBanner) setActionError(null);
    setFailed(false);
    setRefreshing(true);
    const requestKey = queryKey;
    latest(
      api<unknown>(
        safetyReportsPath(
          status,
          targetType,
          page,
          PAGE_SIZE,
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
          const totalPages = Math.max(1, Math.ceil(res.total / PAGE_SIZE));
          if (page > totalPages - 1) {
            updateUrl({ page: String(totalPages - 1) }, { replace: true });
          }
        } else {
          setLoadError(err);
          if (dataKeyRef.current === requestKey) setStale(true);
          else setFailed(true);
        }
      },
    );
  }, [status, targetType, assigneeFilter, overdue, slaHours, page, queryKey, latest, updateUrl]);

  const pollLoad = useCallback(() => load(false), [load]);

  const loadAssignees = useCallback(() => {
    setAssigneesFailed(false);
    setAssigneesError(null);
    latestAssignees(
      api<unknown>('/api/v1/admin/reports/assignees')
        .then((res) => expectRecords<FeedAssignee>(res, 'safety report assignees')),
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

  // Deep-linked report (?report=<uuid>): expand the full snapshot + case
  // panel and highlight the matching row when visible; otherwise show a hint.
  const reportMissing = Boolean(reportId && data && !data.items.some((r) => r.id === reportId));
  useEffect(() => {
    if (!reportId || !data) return;
    if (!data.items.some((r) => r.id === reportId)) return;
    setExpanded((previous) => (previous.has(reportId) ? previous : new Set(previous).add(reportId)));
  }, [reportId, data]);

  const assign = (report: SafetyReport, userId: string | null, fromDialog = false) => {
    setBusyIds((prev) => new Set(prev).add(report.id));
    setActionError(null);
    setAssignError(null);
    api(safetyAssignmentPath(report.id), {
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
          // A stale revision needs a fresh list; the page banner is clear once
          // the dialog closes.
          setEditingAssignment(null);
          setAssignError(null);
          setActionError(err);
          load(false);
        } else if (fromDialog) {
          // Keep the dialog open so the failure is visible above its backdrop.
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

  const resolve = (report: SafetyReport, next: 'REVIEWED' | 'DISMISSED', reason: string) => {
    setBusyIds((prev) => new Set(prev).add(report.id));
    setActionError(null);
    api(safetyResolvePath(report.id), {
      method: 'POST',
      body: {
        status: next,
        ...(reason && { reason }),
        ...(report.resolutionRevision !== undefined && { expectedRevision: report.resolutionRevision }),
        expectedStatus: report.status,
      },
    })
      .then(() => {
        toast.show(t('feed.success.resolved'));
        load(true);
      })
      .catch((err) => {
        if (
          err instanceof ApiException
          && (err.code === 'REPORT_RESOLUTION_CONFLICT' || err.code === 'NOT_FOUND')
        ) {
          // Conflict: keep the current filters/page and refetch the fresh queue
          // instead of leaving stale rows actionable.
          load(false);
        }
        setActionError(err);
      })
      .finally(() => {
        setBusyIds((prev) => {
          const nextIds = new Set(prev);
          nextIds.delete(report.id);
          return nextIds;
        });
        setResolving(null);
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

  const totalPages = data ? Math.max(1, Math.ceil(data.total / PAGE_SIZE)) : 1;
  const filtered = status !== 'OPEN' || targetType !== '' || assigneeFilter !== ''
    || overdue || slaHours !== '';
  const actionableItems = data ? data.items.filter((report) => report.status === 'OPEN') : [];
  const allSelected = actionableItems.length > 0
    && actionableItems.every((report) => selected.has(report.id));
  const someSelected = actionableItems.some((report) => selected.has(report.id));
  const toggleSelectAll = () => {
    if (allSelected) {
      setSelected(new Set());
    } else {
      setSelected(new Set(actionableItems.map((report) => report.id)));
    }
  };
  const clearFilters = () => {
    updateUrl(
      {
        status: 'OPEN',
        targetType: '',
        assignee: '',
        overdue: '',
        slaHours: '',
        page: '0',
        report: '',
      },
      { replace: true },
    );
  };

  const renderTarget = (report: SafetyReport) => {
    if (report.targetType === 'USER') {
      const label = report.targetUserName?.trim() || report.targetId;
      return (
        <>
          <div className="feed-report-text">{label}</div>
          <div className="muted feed-report-details">
            <code dir="ltr">{report.targetId}</code>
          </div>
          <div className="content-signal-meta">
            {report.targetUserDeleted && <Chip tone="low">{t('reports.target.deleted')}</Chip>}
            {report.targetUserSuspended && <Chip tone="high">{t('reports.target.suspended')}</Chip>}
          </div>
        </>
      );
    }
    if (report.targetType === 'CONVERSATION') {
      const kind = report.conversationType === 'GROUP'
        ? t('reports.conversation.group')
        : t('reports.conversation.direct');
      return (
        <>
          <div className="content-signal-head">
            <Chip>{kind}</Chip>
            <span>{report.conversationName?.trim() || t('reports.target.untitled')}</span>
          </div>
          <div className="muted feed-report-details">
            <code dir="ltr">{report.targetId}</code>
          </div>
        </>
      );
    }
    const raw = report.messageSnapshot?.trim() ?? '';
    const text = raw || t(REASON_HINT_KEY[report.targetType]);
    const open = expanded.has(report.id);
    const longText = text.length > 60;
    const sender = report.senderName?.trim() || report.senderId || report.targetId;
    const metaParts = [sender];
    if (report.conversationId) {
      metaParts.push(t('reports.target.conversation', { id: shortId(report.conversationId) }));
    }
    if (report.messageSeq !== null && report.messageSeq !== undefined) {
      metaParts.push(t('reports.target.seq', { seq: report.messageSeq }));
    }
    return (
      <>
        <div
          className={open ? 'snippet feed-report-text' : longText ? 'truncate' : 'feed-report-text'}
          title={!open && longText ? text : undefined}
        >
          {text}
        </div>
        <div className="content-signal-meta">
          {report.messageType && <Chip>{report.messageType}</Chip>}
          <span className="muted">{metaParts.join(' · ')}</span>
        </div>
        {report.snapshotReporterProvided && (
          <div className="muted feed-report-details">{t('reports.target.reporterProvided')}</div>
        )}
        <div className="content-signal-meta">
          {report.targetDeleted && <Chip tone="low">{t('reports.target.deleted')}</Chip>}
          {report.targetExpired && <Chip tone="low">{t('reports.target.expired')}</Chip>}
        </div>
      </>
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
            }}
          >
            {STATUSES.map((s) => (
              <option key={s} value={s}>{t(STATUS_KEY[s])}</option>
            ))}
          </select>
        </label>
        <label className="filter-field">
          <span>{t('reports.filter.targetType')}</span>
          <select
            className="select"
            aria-label={t('reports.filter.targetType')}
            value={targetType}
            onChange={(e) => {
              updateUrl({ targetType: e.target.value, page: '0', report: '' });
            }}
          >
            {TYPES.map(([value, key]) => (
              <option key={value || 'all'} value={value}>{t(key)}</option>
            ))}
          </select>
        </label>
        <label className="filter-field">
          <span>{t('feed.assignment.assignee')}</span>
          <select
            className="select"
            aria-label={t('feed.assignment.assignee')}
            value={assigneeFilter}
            onChange={(e) => {
              updateUrl({ assignee: e.target.value, page: '0', report: '' });
            }}
          >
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
          title={!filtered ? t('reports.empty.open.title') : undefined}
          hint={filtered ? t('common.empty.filtered') : t('reports.empty.open.hint')}
          onClearFilters={filtered ? clearFilters : undefined}
        />
      ) : (
        <>
          {canOperateUi && (
            <ReportBulkActions
              family="safety"
              selectedIds={actionableItems.filter((r) => selected.has(r.id)).map((r) => r.id)}
              assignees={assignees}
              isAdmin={isAdmin}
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
                  <th scope="col" className="col-lo col-opt">{t('reports.col.type')}</th>
                  <th scope="col">{t('reports.col.target')}</th>
                  <th scope="col" className="col-lo">{t('reports.col.reason')}</th>
                  <th scope="col" className="col-lo col-opt">{t('reports.col.reporter')}</th>
                  <th scope="col" className="col-lo">{t('reports.col.status')}</th>
                  <th scope="col" className="col-lo">{t('reports.col.reported')}</th>
                  <th scope="col" className="col-actions">{t('reports.col.actions')}</th>
                </tr>
              </thead>
              <tbody>
                {data.items.map((report) => {
                  const open = expanded.has(report.id);
                  const caseOpen = reportId === report.id;
                  const rawSnapshot = report.messageSnapshot?.trim() ?? '';
                  const snapshotLong = rawSnapshot.length > 60;
                  const userLink = report.targetUserId
                    ? `/users?userId=${encodeURIComponent(report.targetUserId)}`
                    : null;
                  const canAssign = report.status === 'OPEN' && report.assignmentRevision !== undefined;
                  const assignedToMe = !!me && report.assigneeId === me.userId;
                  const ageDays = Math.floor((Date.now() - Date.parse(report.createdAt)) / 86_400_000);
                  const resolvedLabel = report.resolvedByName || report.resolvedBy || null;
                  const hasResolutionMeta = report.status !== 'OPEN'
                    && Boolean(resolvedLabel || report.resolvedAt || report.resolutionReason);
                  return (
                    <Fragment key={report.id}>
                      <tr
                        className={caseOpen ? 'plain row-highlight' : 'plain'}
                        data-report-id={report.id}
                      >
                        {canOperateUi && (
                          <td className="col-select">
                            <label className="check-hit">
                              <input
                                type="checkbox"
                                className="checkbox"
                                aria-label={`${t('common.select')} ${report.id}`}
                                disabled={report.status !== 'OPEN'}
                                checked={selected.has(report.id)}
                                onChange={() => toggleSelected(report.id)}
                              />
                              <span>{t('common.select')}</span>
                            </label>
                          </td>
                        )}
                        <td data-label={t('reports.col.type')} className="col-lo col-opt">
                          {t(TYPE_KEY[report.targetType])}
                        </td>
                        <td data-label={t('reports.col.target')}>
                          {renderTarget(report)}
                          {report.details && (
                            <div className="muted feed-report-details">{report.details}</div>
                          )}
                          {report.targetType === 'MESSAGE' && rawSnapshot && snapshotLong && (
                            <button
                              type="button"
                              className="btn ghost sm feed-expand-btn"
                              aria-expanded={open}
                              onClick={() => toggle(report.id)}
                            >
                              {t(open ? 'feed.collapse' : 'feed.expand')}
                            </button>
                          )}
                          <div className="muted feed-report-details">
                            {t('feed.assignment.assignee')}{' · '}
                            {report.assigneeName || report.assigneeId || t('feed.assignment.unassigned')}
                          </div>
                        </td>
                        <td data-label={t('reports.col.reason')} className="col-lo">
                          <Chip>{labelFromMap(FEED_REASON_KEYS, report.reason, t)}</Chip>
                        </td>
                        <td data-label={t('reports.col.reporter')} className="col-lo col-opt">
                          <Link
                            className="row-link"
                            to={`/users?userId=${encodeURIComponent(report.reporterId)}`}
                          >
                            {report.reporterName || report.reporterId}
                          </Link>
                        </td>
                        <td data-label={t('reports.col.status')} className="col-lo">
                          <Chip tone={STATUS_TONE[report.status]}>{t(STATUS_KEY[report.status])}</Chip>
                          {hasResolutionMeta && (
                            <div className="muted feed-report-details">
                              {resolvedLabel || '—'}
                              {report.resolvedAt ? ` · ${fmtTime(report.resolvedAt)}` : ''}
                              {report.resolutionReason && (
                                <div>{report.resolutionReason}</div>
                              )}
                            </div>
                          )}
                        </td>
                        <td data-label={t('reports.col.reported')} className="col-lo col-time">
                          <div>{fmtTime(report.createdAt)}</div>
                          {report.overdue && (
                            <Chip
                              tone="critical"
                              label={report.slaDueAt
                                ? t('reports.slaDue', { time: fmtTime(report.slaDueAt) })
                                : undefined}
                            >
                              {t('reports.overdue')}
                            </Chip>
                          )}
                          {report.status === 'OPEN' && ageDays >= 1 && (
                            <Chip tone={ageDays >= 3 ? 'high' : 'medium'}>
                              {t('reports.age.days', { n: ageDays })}
                            </Chip>
                          )}
                        </td>
                        <td data-label={t('reports.col.actions')} className="col-actions">
                          <div className="action-row">
                            {userLink && (
                              <Link className="btn ghost sm" to={userLink}>
                                {t('reports.action.openUser')}
                              </Link>
                            )}
                            <button
                              type="button"
                              className="btn ghost sm"
                              aria-expanded={caseOpen}
                              onClick={() => {
                                updateUrl({ report: caseOpen ? '' : report.id });
                              }}
                            >
                              {t(caseOpen ? 'case.close' : 'case.open')}
                            </button>
                            {isAdmin && report.targetType === 'MESSAGE' && (
                              <button
                                type="button"
                                className="btn ghost sm"
                                onClick={() => setEvidenceId(report.id)}
                              >
                                {t('evidence.action')}
                              </button>
                            )}
                            {canOperateUi && canAssign && isAdmin && (
                              <button
                                type="button"
                                className="btn ghost sm"
                                disabled={busyIds.has(report.id)}
                                onClick={() => {
                                  setAssignError(null);
                                  setEditingAssignment({
                                    report,
                                    userId: report.assigneeId ?? '',
                                  });
                                }}
                              >
                                {t('feed.assignment.edit')}
                              </button>
                            )}
                            {canOperateUi && canAssign && !isAdmin && me && (!report.assigneeId || assignedToMe) && (
                              <button
                                type="button"
                                className="btn ghost sm"
                                disabled={busyIds.has(report.id)}
                                onClick={() => assign(report, assignedToMe ? null : me.userId)}
                              >
                                {t(assignedToMe ? 'feed.assignment.release' : 'feed.assignment.claim')}
                              </button>
                            )}
                            {canOperateUi && report.status === 'OPEN' && (
                              <>
                                <button
                                  className="btn ghost sm"
                                  disabled={busyIds.has(report.id)}
                                  onClick={() => setResolving({ report, next: 'DISMISSED' })}
                                >
                                  {t('feed.action.dismiss')}
                                </button>
                                <button
                                  className="btn primary sm"
                                  disabled={busyIds.has(report.id)}
                                  onClick={() => setResolving({ report, next: 'REVIEWED' })}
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
                          <td colSpan={canOperateUi ? 8 : 7}>
                            <ReportCasePanel
                              family="safety"
                              reportId={report.id}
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

      {resolving && (
        <ConfirmDialog
          title={t(resolving.next === 'DISMISSED' ? 'feed.action.dismiss' : 'feed.action.review')}
          requireReason={resolving.next === 'DISMISSED'}
          allowReason={resolving.next === 'REVIEWED'}
          maxReasonLength={MAX_REASON}
          confirmDanger={resolving.next === 'DISMISSED'}
          busy={busyIds.has(resolving.report.id)}
          onConfirm={(reason) => resolve(resolving.report, resolving.next, reason)}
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
              {editingAssignment.report.assigneeId
                && !assignees.some((person) => person.userId === editingAssignment.report.assigneeId) && (
                <option value={editingAssignment.report.assigneeId} disabled>
                  {editingAssignment.report.assigneeName || editingAssignment.report.assigneeId}
                </option>
              )}
              {assignees.map((person) => (
                <option key={person.userId} value={person.userId}>
                  {person.displayName || person.userId}
                </option>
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
              <span>{assigneesError !== null ? formatError(assigneesError) : t('common.error')}</span>
              <button type="button" className="btn ghost sm" onClick={loadAssignees}>
                {t('common.retry')}
              </button>
            </div>
          )}
        </ConfirmDialog>
      )}
      {evidenceId && (
        <EvidenceDialog reportId={evidenceId} onClose={() => setEvidenceId(null)} />
      )}
      <Toast message={toast.message} />
    </>
  );
}

function shortId(id: string): string {
  return id.length > 8 ? `${id.slice(0, 8)}…` : id;
}
