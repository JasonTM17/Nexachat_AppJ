import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import {
  api,
  ApiException,
  MODERATION_SOURCES,
  MODERATION_STATUSES,
  moderationQueuePath,
  type FeedAssignee,
  type ModerationQueueItem,
  type ModerationSource,
  type Page,
  type RescanResponse,
  type RescanTargetType,
} from '../api';
import { useSession } from '../auth';
import { SlaHoursInput } from '../components/SlaHoursInput';
import { canOperate } from '../lib/roles';
import {
  ALERT_CATEGORY_KEYS,
  FEED_REASON_KEYS,
  SEVERITY_KEYS,
  labelFromMap,
  useI18n,
  type StringKey,
} from '../i18n';
import { useLatestRequest } from '../lib/async';
import { parseDateTimeLocal } from '../lib/datetime';
import { expectPage, expectRecords } from '../lib/shape';
import {
  UUID_RE,
  dateTimeLocalParam,
  enumParam,
  pageParam,
  useUrlState,
} from '../lib/url-state';
import {
  Chip,
  ConfirmDialog,
  DateRangeBlocked,
  Empty,
  ErrorBlock,
  Loading,
  Pager,
  RefreshControl,
  Toast,
  fmtTime,
  useApiErrorMessage,
  useToast,
} from '../components/ui';

const PAGE_SIZE = 25;
const MAX_REASON = 500;

const SOURCE_KEY: Record<ModerationSource, StringKey> = {
  SAFETY_REPORT: 'moderation.source.SAFETY_REPORT',
  FEED_REPORT: 'moderation.source.FEED_REPORT',
  ALERT: 'moderation.source.ALERT',
  CONTENT_SAFETY: 'moderation.source.CONTENT_SAFETY',
};

const STATUS_KEY: Record<string, StringKey> = {
  OPEN: 'alerts.status.open',
  ACKNOWLEDGED: 'alerts.status.ack',
  REVIEWED: 'feed.status.reviewed',
  RESOLVED: 'alerts.status.resolved',
  DISMISSED: 'alerts.status.dismissed',
};

const KIND_KEY: Record<string, StringKey> = {
  USER: 'moderation.kind.USER',
  MESSAGE: 'moderation.kind.MESSAGE',
  CONVERSATION: 'moderation.kind.CONVERSATION',
  POST: 'moderation.kind.POST',
  COMMENT: 'moderation.kind.COMMENT',
  NOTE: 'moderation.kind.NOTE',
};

const STATUS_TONE: Record<string, string> = {
  OPEN: 'high',
  ACKNOWLEDGED: 'medium',
  REVIEWED: 'success',
  RESOLVED: 'success',
  DISMISSED: 'low',
};

const slaHoursParam = {
  fallback: '',
  parse: (raw: string | null) => {
    if (!raw || !/^\d{1,4}$/.test(raw)) return '';
    const n = Number(raw);
    return n >= 1 && n <= 720 ? String(n) : '';
  },
};

const MODERATION_URL_PARAMS = {
  sources: {
    fallback: '',
    parse: (raw: string | null) => {
      if (!raw) return '';
      const allowed = new Set<string>(MODERATION_SOURCES);
      const picked = Array.from(new Set(raw.split(',').filter((item) => allowed.has(item)))).sort();
      return picked.join(',');
    },
  },
  status: enumParam(['', ...MODERATION_STATUSES] as const, ''),
  assignee: {
    fallback: '',
    parse: (raw: string | null) => {
      if (!raw) return '';
      if (raw === 'ME' || raw === 'UNASSIGNED') return raw;
      return UUID_RE.test(raw) ? raw.toLowerCase() : '';
    },
  },
  from: dateTimeLocalParam(),
  to: dateTimeLocalParam(),
  overdue: enumParam(['', 'true'] as const, ''),
  slaHours: slaHoursParam,
  page: pageParam(),
};

const RESCAN_TYPES: RescanTargetType[] = ['POST', 'COMMENT', 'MESSAGE'];

const RESCAN_TYPE_KEYS: Record<string, StringKey> = {
  POST: 'feed.type.post',
  COMMENT: 'feed.type.comment',
  MESSAGE: 'reports.type.message',
};

function deepLinkFor(item: ModerationQueueItem): string | null {
  switch (item.source) {
    case 'SAFETY_REPORT':
      return `/reports?report=${encodeURIComponent(item.id)}`;
    case 'FEED_REPORT':
      return `/feed?report=${encodeURIComponent(item.id)}`;
    case 'ALERT':
      return `/alerts?alert=${encodeURIComponent(item.id)}`;
    default:
      return null;
  }
}

export default function ModerationPage() {
  const { t } = useI18n();
  const { me } = useSession();
  const formatError = useApiErrorMessage();
  const toast = useToast();
  const [url, updateUrl] = useUrlState(MODERATION_URL_PARAMS);
  const sources = useMemo(
    () => (url.sources ? (url.sources.split(',') as ModerationSource[]) : []),
    [url.sources],
  );
  const status = url.status;
  const assigneeFilter = url.assignee;
  const fromValue = url.from;
  const toValue = url.to;
  const overdue = url.overdue === 'true';
  const slaHours = url.slaHours;
  const page = Number(url.page);
  const fromParsed = parseDateTimeLocal(fromValue);
  const toParsed = parseDateTimeLocal(toValue);
  const fromIso = fromParsed.iso;
  const toIso = toParsed.iso;
  const dateRangeInvalid = Boolean(
    fromParsed.invalid || toParsed.invalid || (fromIso && toIso && fromIso > toIso),
  );
  const canRescan = me === null ? true : canOperate(me.role);

  const [data, setData] = useState<Page<ModerationQueueItem> | null>(null);
  const [failed, setFailed] = useState(false);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [refreshing, setRefreshing] = useState(false);
  const [stale, setStale] = useState(false);
  const [updatedAt, setUpdatedAt] = useState<Date | null>(null);
  const [assignees, setAssignees] = useState<FeedAssignee[]>([]);
  const [assigneesFailed, setAssigneesFailed] = useState(false);
  const [assigneesError, setAssigneesError] = useState<unknown>(null);
  const [filtersOpen, setFiltersOpen] = useState(false);
  const [rescanOpen, setRescanOpen] = useState(false);
  const [rescanType, setRescanType] = useState<RescanTargetType>('POST');
  const [rescanTargetId, setRescanTargetId] = useState('');
  const [rescanBusy, setRescanBusy] = useState(false);
  const [rescanError, setRescanError] = useState<unknown>(null);
  const latest = useLatestRequest();
  const latestAssignees = useLatestRequest();
  const dataRef = useRef<Page<ModerationQueueItem> | null>(null);
  dataRef.current = data;
  const dataKeyRef = useRef('');

  const loadAssignees = useCallback(() => {
    setAssigneesFailed(false);
    setAssigneesError(null);
    latestAssignees(
      api<unknown>('/api/v1/admin/alerts/assignees')
        .then((res) => expectRecords<FeedAssignee>(res, 'staff assignees')),
      (res, err) => {
        if (res) {
          setAssignees(res);
          setAssigneesFailed(false);
          setAssigneesError(null);
        } else {
          setAssigneesFailed(true);
          setAssigneesError(err);
        }
      },
    );
  }, [latestAssignees]);

  useEffect(() => {
    loadAssignees();
  }, [loadAssignees]);

  const query = useMemo(
    () => moderationQueuePath({
      sources,
      status: status || undefined,
      assignee: assigneeFilter || undefined,
      from: fromIso ?? undefined,
      to: toIso ?? undefined,
      overdue: overdue || undefined,
      slaHours: slaHours ? Number(slaHours) : undefined,
      page,
      size: PAGE_SIZE,
    }),
    [sources, status, assigneeFilter, fromIso, toIso, overdue, slaHours, page],
  );

  const load = useCallback(() => {
    if (dateRangeInvalid) {
      setRefreshing(false);
      return;
    }
    setFailed(false);
    setRefreshing(true);
    latest(
      api<unknown>(query).then((res) => expectPage<ModerationQueueItem>(res, 'moderation queue')),
      (res, err) => {
        setRefreshing(false);
        if (res) {
          setData(res);
          dataKeyRef.current = query;
          setLoadError(null);
          setStale(false);
          setUpdatedAt(new Date());
          const totalPages = Math.max(1, Math.ceil(res.total / PAGE_SIZE));
          if (page > totalPages - 1) {
            updateUrl({ page: String(totalPages - 1) }, { replace: true });
          }
        } else {
          setLoadError(err);
          // Keep rows only when the failed request matches the query those
          // rows belong to; a failed filter/page change must not present the
          // previous result set as current.
          if (dataKeyRef.current === query) {
            setStale(true);
          } else {
            setStale(false);
            setFailed(true);
          }
        }
      },
    );
  }, [query, dateRangeInvalid, latest, page, updateUrl]);

  useEffect(() => {
    load();
  }, [load]);

  const toggleSource = (source: ModerationSource, checked: boolean) => {
    const next = checked
      ? Array.from(new Set([...sources, source])).sort()
      : sources.filter((item) => item !== source);
    updateUrl({ sources: next.join(','), page: '0' });
  };

  const submitRescan = async (reason: string) => {
    if (rescanBusy) return;
    const targetId = rescanTargetId.trim();
    if (!UUID_RE.test(targetId)) return;
    setRescanBusy(true);
    setRescanError(null);
    try {
      const res = await api<RescanResponse>('/api/v1/admin/content-safety/rescan', {
        method: 'POST',
        body: { targetType: rescanType, targetId, reason },
      });
      if (res && typeof res.status === 'string') {
        // Localize the target type; fall back to the operator's selection if
        // the server echoes an unknown value instead of printing the enum.
        const accepted = RESCAN_TYPE_KEYS[res.targetType] ? res.targetType : rescanType;
        toast.show(t('rescan.accepted', { type: t(RESCAN_TYPE_KEYS[accepted]) }));
      } else {
        throw new ApiException(502, 'MALFORMED_RESPONSE', 'Unexpected rescan response');
      }
      setRescanOpen(false);
      setRescanTargetId('');
      setRescanError(null);
      load();
    } catch (err) {
      setRescanError(err);
    } finally {
      setRescanBusy(false);
    }
  };

  const targetInvalid = rescanTargetId.trim().length > 0 && !UUID_RE.test(rescanTargetId.trim());
  const totalPages = data ? Math.max(1, Math.ceil(data.total / PAGE_SIZE)) : 1;
  const activeFilterCount = (sources.length > 0 ? 1 : 0)
    + (status !== '' ? 1 : 0)
    + (assigneeFilter !== '' ? 1 : 0)
    + (fromValue !== '' ? 1 : 0)
    + (toValue !== '' ? 1 : 0)
    + (overdue ? 1 : 0)
    + (slaHours !== '' ? 1 : 0);
  const filtered = activeFilterCount > 0;

  return (
    <>
      <RefreshControl
        updatedAt={updatedAt}
        onRefresh={load}
        refreshing={refreshing}
        stale={stale}
      />
      <div className="filters-bar">
        <button
          type="button"
          className="btn ghost filters-toggle"
          aria-expanded={filtersOpen}
          aria-controls="moderation-filters"
          onClick={() => setFiltersOpen((open) => !open)}
        >
          {activeFilterCount > 0
            ? t('filters.toggleCount', { n: activeFilterCount })
            : t('filters.toggle')}
        </button>
        {canRescan && (
          <button
            type="button"
            className="btn ghost filters-rescan"
            onClick={() => {
              setRescanError(null);
              setRescanOpen(true);
            }}
          >
            {t('rescan.action')}
          </button>
        )}
      </div>
      <div
        id="moderation-filters"
        className={filtersOpen ? 'filters' : 'filters filters-collapsed'}
      >
        <fieldset className="filter-field moderation-sources">
          <legend>{t('moderation.filter.sources')}</legend>
          <div className="moderation-source-row">
            {MODERATION_SOURCES.map((source) => (
              <label className="check-row" key={source}>
                <input
                  type="checkbox"
                  checked={sources.includes(source)}
                  onChange={(e) => toggleSource(source, e.target.checked)}
                />
                <span>{t(SOURCE_KEY[source])}</span>
              </label>
            ))}
          </div>
        </fieldset>
        <label className="filter-field">
          <span>{t('feed.status')}</span>
          <select
            className="select"
            aria-label={t('feed.status')}
            value={status}
            onChange={(e) => updateUrl({ status: e.target.value, page: '0' })}
          >
            <option value="">{t('common.all')}</option>
            {MODERATION_STATUSES.map((value) => (
              <option key={value} value={value}>{t(STATUS_KEY[value])}</option>
            ))}
          </select>
        </label>
        <label className="filter-field">
          <span>{t('alerts.assignee')}</span>
          <select
            className="select"
            aria-label={t('alerts.assignee')}
            value={assigneeFilter}
            onChange={(e) => updateUrl({ assignee: e.target.value, page: '0' })}
          >
            <option value="">{t('feed.assignment.anyone')}</option>
            <option value="ME">{t('feed.assignment.mine')}</option>
            <option value="UNASSIGNED">{t('feed.assignment.unassigned')}</option>
            {assignees.filter((person) => person.userId !== me?.userId).map((person) => (
              <option key={person.userId} value={person.userId}>
                {person.displayName || person.userId}
              </option>
            ))}
          </select>
        </label>
        <label className="filter-field">
          <span>{t('alerts.filter.from')}</span>
          <input
            className="input"
            type="datetime-local"
            aria-label={t('alerts.filter.from')}
            aria-invalid={(fromParsed.invalid || dateRangeInvalid) || undefined}
            aria-describedby={dateRangeInvalid ? 'moderation-date-range-error' : undefined}
            value={fromValue}
            onChange={(e) => updateUrl({ from: e.target.value, page: '0' })}
          />
        </label>
        <label className="filter-field">
          <span>{t('alerts.filter.to')}</span>
          <input
            className="input"
            type="datetime-local"
            aria-label={t('alerts.filter.to')}
            aria-invalid={(toParsed.invalid || dateRangeInvalid) || undefined}
            aria-describedby={dateRangeInvalid ? 'moderation-date-range-error' : undefined}
            value={toValue}
            onChange={(e) => updateUrl({ to: e.target.value, page: '0' })}
          />
        </label>
        <label className="check-row filter-check">
          <input
            type="checkbox"
            checked={overdue}
            onChange={(e) => updateUrl({ overdue: e.target.checked ? 'true' : '', page: '0' })}
          />
          <span>{t('reports.filter.overdue')}</span>
        </label>
        <SlaHoursInput
          value={slaHours}
          onCommit={(next) => updateUrl({ slaHours: next, page: '0' })}
        />
        {dateRangeInvalid && (
          <span className="form-error" id="moderation-date-range-error" role="alert">
            {t('alerts.filter.dateInvalid')}
          </span>
        )}
        {assigneesFailed && (
          <span className="form-error dialog-inline-error" role="alert">
            <span>{assigneesError !== null ? formatError(assigneesError) : t('common.error')}</span>
            <button type="button" className="btn ghost sm" onClick={loadAssignees}>
              {t('common.retry')}
            </button>
          </span>
        )}
      </div>

      {dateRangeInvalid ? (
        <DateRangeBlocked
          onClear={() => updateUrl({ from: '', to: '', page: '0' }, { replace: true })}
        />
      ) : failed && (!data || !stale) ? (
        <ErrorBlock onRetry={load} error={loadError} retrying={refreshing} />
      ) : !data ? (
        <Loading />
      ) : data.items.length === 0 ? (
        <Empty
          hint={filtered ? t('common.empty.filtered') : t('moderation.empty.hint')}
          onClearFilters={
            filtered
              ? () => {
                  updateUrl(
                    {
                      sources: '',
                      status: '',
                      assignee: '',
                      from: '',
                      to: '',
                      overdue: '',
                      slaHours: '',
                      page: '0',
                    },
                    { replace: true },
                  );
                }
              : undefined
          }
        />
      ) : (
        <>
          {failed && (
            <div className="form-error" role="alert">
              {formatError(loadError)}{' '}
              <button type="button" className="btn ghost sm" onClick={load}>
                {t('common.retry')}
              </button>
            </div>
          )}
          <div className="table-wrap responsive-cards moderation-table" aria-busy={refreshing || undefined}>
            <table>
              <thead>
                <tr>
                  <th scope="col">{t('moderation.col.source')}</th>
                  <th scope="col" className="col-lo col-opt">{t('moderation.col.kind')}</th>
                  <th scope="col" className="col-lo col-opt">{t('moderation.col.category')}</th>
                  <th scope="col">{t('moderation.col.summary')}</th>
                  <th scope="col" className="col-lo">{t('moderation.col.status')}</th>
                  <th scope="col" className="col-lo">{t('alerts.assignee')}</th>
                  <th scope="col" className="col-lo">{t('moderation.col.created')}</th>
                  <th scope="col" className="col-actions">{t('common.actions')}</th>
                </tr>
              </thead>
              <tbody>
                {data.items.map((item) => {
                  const link = deepLinkFor(item);
                  const statusLabel = STATUS_KEY[item.status]
                    ? t(STATUS_KEY[item.status])
                    : item.status;
                  return (
                    <tr className="plain" key={`${item.source}:${item.id}`}>
                      <td data-label={t('moderation.col.source')}>
                        <Chip>{t(SOURCE_KEY[item.source] ?? 'moderation.col.source')}</Chip>
                      </td>
                      <td data-label={t('moderation.col.kind')} className="col-lo col-opt">
                        {KIND_KEY[item.kind] ? t(KIND_KEY[item.kind]) : item.kind}
                      </td>
                      <td data-label={t('moderation.col.category')} className="col-lo col-opt">
                        {(() => {
                          if (!item.category) return '—';
                          const key = ALERT_CATEGORY_KEYS[item.category]
                            ?? FEED_REASON_KEYS[item.category];
                          return key ? t(key) : item.category;
                        })()}
                      </td>
                      <td data-label={t('moderation.col.summary')}>
                        <div className="feed-report-text">{item.summary}</div>
                        {item.severity && (
                          <Chip tone={item.severity.toLowerCase()}>
                            {labelFromMap(SEVERITY_KEYS, item.severity, t)}
                          </Chip>
                        )}
                      </td>
                      <td data-label={t('moderation.col.status')} className="col-lo">
                        <Chip tone={STATUS_TONE[item.status] ?? 'low'}>{statusLabel}</Chip>
                      </td>
                      <td data-label={t('alerts.assignee')} className="col-lo">
                        {item.assigneeName || item.assigneeId || t('feed.assignment.unassigned')}
                      </td>
                      <td data-label={t('moderation.col.created')} className="col-lo col-time">
                        <div>{fmtTime(item.createdAt)}</div>
                        {item.overdue && <Chip tone="critical">{t('reports.overdue')}</Chip>}
                      </td>
                      <td data-label={t('common.actions')} className="col-actions">
                        {link ? (
                          <Link className="btn ghost sm" to={link}>
                            {t('moderation.action.open')}
                          </Link>
                        ) : (
                          <span className="muted">—</span>
                        )}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
          <Pager
            page={page}
            totalPages={totalPages}
            onPage={(next) => updateUrl({ page: String(next) })}
          />
        </>
      )}

      {rescanOpen && (
        <ConfirmDialog
          title={t('rescan.title')}
          requireReason
          maxReasonLength={MAX_REASON}
          busy={rescanBusy}
          confirmDisabled={!rescanType || !UUID_RE.test(rescanTargetId.trim())}
          onConfirm={(reason) => void submitRescan(reason)}
          onCancel={() => {
            setRescanError(null);
            setRescanOpen(false);
          }}
        >
          <label className="field">
            <span>{t('rescan.targetType')}</span>
            <select
              className="select"
              disabled={rescanBusy}
              value={rescanType}
              onChange={(e) => setRescanType(e.target.value as RescanTargetType)}
            >
              {RESCAN_TYPES.map((type) => (
                <option key={type} value={type}>
                  {t(RESCAN_TYPE_KEYS[type])}
                </option>
              ))}
            </select>
          </label>
          <label className="field">
            <span>{t('rescan.targetId')}</span>
            <input
              className="input mono"
              disabled={rescanBusy}
              maxLength={36}
              value={rescanTargetId}
              aria-invalid={targetInvalid || undefined}
              aria-describedby={targetInvalid ? 'rescan-target-id-error' : undefined}
              onChange={(e) => {
                setRescanTargetId(e.target.value);
                if (rescanError !== null) setRescanError(null);
              }}
            />
            {targetInvalid && (
              <span className="form-error" id="rescan-target-id-error" role="alert">
                {t('rescan.targetId.invalid')}
              </span>
            )}
          </label>
          {rescanError !== null && (
            <div className="form-error" role="alert">{formatError(rescanError)}</div>
          )}
        </ConfirmDialog>
      )}
      <Toast message={toast.message} />
    </>
  );
}
