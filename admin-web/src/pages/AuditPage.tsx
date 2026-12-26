import { useCallback, useEffect, useMemo, useState, type KeyboardEvent } from 'react';
import {
  api,
  exportAuditCsv,
  type AuditEntry,
  type AuditPageResult,
} from '../api';
import { useSession } from '../auth';
import { canOperate, isAdmin as isAdminRole } from '../lib/roles';
import { ROLE_KEYS, labelFromMap, useI18n } from '../i18n';
import { useLatestRequest } from '../lib/async';
import { isoToDateTimeLocal, parseDateTimeLocal } from '../lib/datetime';
import { expectPage } from '../lib/shape';
import {
  UUID_RE,
  dateTimeLocalParam,
  enumParam,
  pageParam,
  textParam,
  useUrlDraft,
  useUrlState,
} from '../lib/url-state';
import UserActivityHistory from '../components/UserActivityHistory';
import {
  AuditExportsPanel,
  AuditGovernancePanel,
  AuditSavedViewsPanel,
} from '../components/AuditPanels';
import { Chip, DateRangeBlocked, Empty, ErrorBlock, Loading, fmtTimeGrouped, truncateJson, useApiErrorMessage } from '../components/ui';

const PAGE_SIZE = 25;
const SEARCH_DEBOUNCE_MS = 300;
const DEFAULT_PURPOSE = 'routine_review';

// IPv6 addresses are one long unbroken token. Inserting break opportunities
// only after each colon keeps them readable in the full desktop table (where
// the IP column is narrower than a 39-character address) instead of letting
// `overflow-wrap: anywhere` split them mid-chunk. The parts sit inside one
// `.audit-ip-value` wrapper so responsive card mode (where the cell is a grid
// and every direct child becomes its own row) lays the address out as a single
// flowing block instead of one grid row per colon chunk.
function renderAuditIp(ip: string | null | undefined) {
  const value = ip ?? '-';
  if (!value.includes(':')) return value;
  const parts = value.split(':');
  return (
    <span className="audit-ip-value">
      {parts.map((part, index) => (
        <span key={index}>
          {part}
          {index < parts.length - 1 && (
            <>
              :<wbr />
            </>
          )}
        </span>
      ))}
    </span>
  );
}
// Keep in sync with AdminAuditService callers. The quick-pick sends the exact
// action string the server writes, so every entry returns matching rows.
export const AUDIT_ACTION_PRESETS = [
  'E2EE_SETTINGS_UPDATE',
  'E2EE_DEVICE_REVOKE',
  'E2EE_CONVERSATION_DISABLE',
  'USER_SUSPEND',
  'USER_UNSUSPEND',
  'USER_REVOKE_SESSIONS',
  'USER_CHANGE_ROLE',
  'USER_WARN',
  'USER_SESSIONS_VIEW',
  'USER_SESSION_REVOKE',
  'USER_ACTIVITY_VIEW',
  'USER_DEVICES_VIEW',
  'USER_DEVICE_REVOKE',
  'BOT_DISABLE',
  'BOT_ENABLE',
  'BOT_CREDENTIAL_REVOKE',
  'CONTENT_SAFETY_RESCAN',
  'LOGIN_HISTORY_VIEW',
  'LOGIN_IP_COMPARE',
  'AUDIT_READ',
  'AUDIT_EXPORT',
  'AUDIT_EXPORT_REQUEST',
  'MFA_TOTP_SETUP',
  'MFA_TOTP_CONFIRM',
  'MFA_TOTP_DISABLE',
  'MESSAGE_TIMELINE',
  'MESSAGE_REVEAL',
  'MESSAGE_TIMELINE_DENIED',
  'MESSAGE_REVEAL_DENIED',
  'SAFETY_REPORT_RESOLVE',
  'SAFETY_REPORT_ASSIGN',
  'ALERT_UPDATE',
  'ALERT_ASSIGN',
  'ALERT_NOTE',
  'ALERT_ESCALATE',
  'ALERT_BULK_DISMISS',
  'ALERT_REVEAL',
  'RULE_CREATE',
  'RULE_UPDATE',
  'RULE_DELETE',
  'FEED_REPORT_ASSIGN',
  'FEED_REPORT_RESOLVE',
  'FEED_REPORT_VIDEO_VIEW',
  'FEED_POST_HIDE',
  'FEED_POST_UNHIDE',
  'FEED_COMMENT_HIDE',
  'FEED_COMMENT_UNHIDE',
  'NOTE_REPORT_HIDE',
  'NOTE_REPORT_UNHIDE',
  'SOCIAL_FLAGS_UPDATE',
  'SOCIAL_CMS_DRAFT_SAVE',
  'SOCIAL_CMS_PUBLISH',
  'SOCIAL_CMS_UNPUBLISH',
  'ADMIN_OPS_ALERT_PIPELINE_UPDATE',
  'ADMIN_OPS_ALERT_PIPELINE_RESET',
  'ADMIN_OPS_RELEASE_EXPECTATION_UPDATE',
  'ADMIN_OPS_RELEASE_EXPECTATION_RESET',
  'RETENTION_PREVIEW',
  'RETENTION_STATUS_VIEW',
] as const;

// Server filters targetType case-insensitively, matching legacy lowercase rows.
export const AUDIT_TARGET_TYPES = [
  'USER',
  'BOT',
  'MESSAGE',
  'CONVERSATION',
  'REPORT',
  'POST',
  'COMMENT',
  'NOTE',
  'ALERT',
  'ALERT_RULE',
  'E2EE_SETTINGS',
  'E2EE_DEVICE',
  'SOCIAL_SETTINGS',
  'AUDIT',
  'ADMIN_RUNTIME_SETTINGS',
  'RETENTION',
] as const;

const AUDIT_URL_PARAMS = {
  tab: enumParam(['audit', 'history'] as const, 'audit'),
  purpose: textParam(DEFAULT_PURPOSE, 200),
  actor: textParam('', 254),
  action: textParam('', 50),
  target: textParam('', 64),
  targetType: enumParam(['', ...AUDIT_TARGET_TYPES] as const, ''),
  ip: textParam('', 64),
  from: dateTimeLocalParam(),
  to: dateTimeLocalParam(),
  page: pageParam(),
  cursor: textParam('', 128),
};

const AUDIT_CURSOR_MAX = 128;
const MAX_LONG_DIGITS = '9223372036854775807';

/**
 * Client-side mirror of the server's canonical audit cursor (unpadded
 * base64url of "v1:<positive long id>", at most 128 characters). Rejecting a
 * malformed deep link here starts from the first page instead of sending a
 * request the server answers with 400 on every retry.
 */
export function isValidAuditCursor(raw: string): boolean {
  if (!raw || raw.length > AUDIT_CURSOR_MAX || !/^[A-Za-z0-9_-]+$/.test(raw)) return false;
  if (raw.length % 4 === 1) return false;
  try {
    const padded = raw.replace(/-/g, '+').replace(/_/g, '/')
      + '='.repeat((4 - (raw.length % 4)) % 4);
    const decoded = atob(padded);
    const canonical = btoa(decoded).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
    if (canonical !== raw) return false;
    const match = /^v1:([1-9][0-9]{0,18})$/.exec(decoded);
    if (!match) return false;
    const digits = match[1];
    return digits.length < MAX_LONG_DIGITS.length
      || (digits.length === MAX_LONG_DIGITS.length && digits <= MAX_LONG_DIGITS);
  } catch {
    return false;
  }
}

function normalizeAuditPage(value: unknown): AuditPageResult {
  const page = expectPage<AuditEntry>(value, 'audit events') as AuditPageResult;
  const raw = value as Record<string, unknown>;
  const nextCursor = typeof raw.nextCursor === 'string' && raw.nextCursor ? raw.nextCursor : null;
  const nextAfterId = typeof raw.nextAfterId === 'number' ? raw.nextAfterId : null;
  return { ...page, nextCursor, nextAfterId };
}

export default function AuditPage() {
  const { t } = useI18n();
  const { me } = useSession();
  // Export is ADMIN-only on the server; hide the control from known staff
  // without that role (isolated unit renders without a session stay neutral).
  const canExport = me ? isAdminRole(me.role) : true;
  // User activity is an ADMIN-only endpoint; hide the tab from non-admins
  // instead of letting them fill the form and collect a guaranteed 403.
  const canUseHistory = canExport;
  // Saved-view mutations are write routes; AUDITOR/SUPPORT stay read-only.
  const canMutateViews = me ? canOperate(me.role) : true;
  const formatError = useApiErrorMessage();
  const [url, updateUrl] = useUrlState(AUDIT_URL_PARAMS);
  const rawCursor = url.cursor;
  const cursorInvalid = rawCursor !== '' && !isValidAuditCursor(rawCursor);
  const cursor = cursorInvalid ? '' : rawCursor;
  const [cursorResetNotice, setCursorResetNotice] = useState(false);
  const tab: 'audit' | 'history' = canUseHistory ? url.tab : 'audit';
  const setTab = useCallback(
    (next: 'audit' | 'history') => updateUrl({ tab: next === 'audit' ? '' : next }),
    [updateUrl],
  );
  const commitPurpose = useCallback(
    (value: string) => updateUrl({ purpose: value, page: '0', cursor: '' }, { replace: true }),
    [updateUrl],
  );
  const purposeDraft = useUrlDraft(url.purpose, commitPurpose, SEARCH_DEBOUNCE_MS);
  const effectivePurpose = (url.purpose || DEFAULT_PURPOSE).trim() || DEFAULT_PURPOSE;
  const exportPurpose = purposeDraft.value.trim() || DEFAULT_PURPOSE;
  // Text controls keep a local draft for responsive typing; the debounced
  // value lives in the URL and is also what the list query/export use.
  const commitActor = useCallback(
    (value: string) => updateUrl({ actor: value, page: '0', cursor: '' }, { replace: true }),
    [updateUrl],
  );
  const commitAction = useCallback(
    (value: string) => updateUrl({ action: value, page: '0', cursor: '' }, { replace: true }),
    [updateUrl],
  );
  const commitTarget = useCallback(
    (value: string) => updateUrl({ target: value, page: '0', cursor: '' }, { replace: true }),
    [updateUrl],
  );
  const commitIp = useCallback(
    (value: string) => updateUrl({ ip: value, page: '0', cursor: '' }, { replace: true }),
    [updateUrl],
  );
  const commitFrom = useCallback(
    (value: string) => updateUrl({ from: value, page: '0', cursor: '' }, { replace: true }),
    [updateUrl],
  );
  const commitTo = useCallback(
    (value: string) => updateUrl({ to: value, page: '0', cursor: '' }, { replace: true }),
    [updateUrl],
  );
  const actorDraft = useUrlDraft(url.actor, commitActor, SEARCH_DEBOUNCE_MS);
  const actionDraft = useUrlDraft(url.action, commitAction, SEARCH_DEBOUNCE_MS);
  const targetDraft = useUrlDraft(url.target, commitTarget, SEARCH_DEBOUNCE_MS);
  const ipDraft = useUrlDraft(url.ip, commitIp, SEARCH_DEBOUNCE_MS);
  const fromDraft = useUrlDraft(url.from, commitFrom, SEARCH_DEBOUNCE_MS);
  const toDraft = useUrlDraft(url.to, commitTo, SEARCH_DEBOUNCE_MS);
  const actor = actorDraft.value;
  const setActor = actorDraft.setValue;
  const action = actionDraft.value;
  const setAction = actionDraft.setValue;
  const target = targetDraft.value;
  const setTarget = targetDraft.setValue;
  const targetType = url.targetType;
  const ip = ipDraft.value;
  const setIp = ipDraft.setValue;
  const from = fromDraft.value;
  const setFrom = fromDraft.setValue;
  const to = toDraft.value;
  const setTo = toDraft.setValue;
  const [historyMounted, setHistoryMounted] = useState(false);
  const [cursorStack, setCursorStack] = useState<string[]>(['']);

  useEffect(() => {
    if (tab === 'history') setHistoryMounted(true);
  }, [tab]);

  useEffect(() => {
    if (!canUseHistory && url.tab === 'history') updateUrl({ tab: '' }, { replace: true });
  }, [canUseHistory, url.tab, updateUrl]);

  useEffect(() => {
    setCursorStack((prev) => {
      if (!cursor) return prev.length === 1 && prev[0] === '' ? prev : [''];
      if (prev.includes(cursor)) return prev;
      return ['', cursor];
    });
  }, [cursor]);

  // A malformed/oversized ?cursor= deep link is dropped instead of retrying a
  // request the server rejects; the operator sees why they are back on page 1.
  useEffect(() => {
    if (!cursorInvalid) return;
    setCursorResetNotice(true);
    setCursorStack(['']);
    updateUrl({ cursor: '', page: '0' }, { replace: true });
  }, [cursorInvalid, updateUrl]);

  const [data, setData] = useState<AuditPageResult | null>(null);
  const [dataParams, setDataParams] = useState<string | null>(null);
  const [failed, setFailed] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [exporting, setExporting] = useState(false);
  const [exportError, setExportError] = useState<unknown>(null);
  const [expandedDetailIds, setExpandedDetailIds] = useState<Set<number>>(() => new Set());
  const actorInput = url.actor;
  const actionInput = url.action;
  const targetInput = url.target;
  const ipInput = url.ip;
  const latest = useLatestRequest();
  const actorTrimmed = actor.trim();
  const actorInvalid = actorTrimmed.length > 0 && !UUID_RE.test(actorTrimmed);
  const actorApplied = UUID_RE.test(actorInput.trim());

  const fromParsed = parseDateTimeLocal(from);
  const toParsed = parseDateTimeLocal(to);
  const fromIso = fromParsed.iso;
  const toIsoValue = toParsed.iso;
  const dateRangeInvalid = Boolean(
    fromParsed.invalid || toParsed.invalid || (fromIso && toIsoValue && fromIso > toIsoValue),
  );
  const filterKey = `${actorInput}\0${actionInput}\0${targetInput}\0${targetType}\0${ipInput}\0${url.from}\0${url.to}\0${effectivePurpose}`;
  const effectivePage = Number(url.page);
  const setPage = useCallback(
    (nextPage: number) => updateUrl({ page: String(Math.max(0, nextPage)), cursor: '' }),
    [updateUrl],
  );

  const filterParams = useMemo(() => {
    const q = new URLSearchParams();
    const actorId = actorInput.trim();
    if (UUID_RE.test(actorId)) q.set('actorId', actorId);
    if (actionInput.trim()) q.set('action', actionInput.trim());
    if (targetType) q.set('targetType', targetType);
    if (targetInput.trim()) q.set('targetId', targetInput.trim());
    if (ipInput.trim()) q.set('ip', ipInput.trim());
    const committedFrom = parseDateTimeLocal(url.from).iso;
    const committedTo = parseDateTimeLocal(url.to).iso;
    if (committedFrom) q.set('from', committedFrom);
    if (committedTo) q.set('to', committedTo);
    return q;
  }, [actorInput, actionInput, targetInput, targetType, ipInput, url.from, url.to]);

  const params = useMemo(() => {
    const q = new URLSearchParams(filterParams);
    if (cursor) {
      q.set('cursor', cursor);
      q.set('size', String(PAGE_SIZE));
    } else {
      q.set('page', String(effectivePage));
      q.set('size', String(PAGE_SIZE));
    }
    q.set('purpose', effectivePurpose);
    return q.toString();
  }, [filterParams, effectivePage, cursor, effectivePurpose]);

  // Export must follow what is currently visible in the filter controls, not
  // the 300 ms-debounced values used by the list request: an operator who
  // clears/changes a filter and immediately clicks Export otherwise downloads
  // rows from the previous scope.
  const rawFilterParams = useMemo(() => {
    const q = new URLSearchParams();
    const actorId = actor.trim();
    if (UUID_RE.test(actorId)) q.set('actorId', actorId);
    if (action.trim()) q.set('action', action.trim());
    if (targetType) q.set('targetType', targetType);
    if (target.trim()) q.set('targetId', target.trim());
    if (ip.trim()) q.set('ip', ip.trim());
    const fromValue = parseDateTimeLocal(from).iso;
    const toValue = parseDateTimeLocal(to).iso;
    if (fromValue) q.set('from', fromValue);
    if (toValue) q.set('to', toValue);
    return q;
  }, [actor, action, target, targetType, ip, from, to]);

  const exportParams = useMemo(() => {
    const q = new URLSearchParams(rawFilterParams);
    q.set('purpose', exportPurpose);
    return q;
  }, [rawFilterParams, exportPurpose]);

  const rawFilterRecord = useMemo(
    () => Object.fromEntries(rawFilterParams.entries()) as Record<string, string>,
    [rawFilterParams],
  );

  useEffect(() => {
    setExportError(null);
  }, [filterKey]);

  const exportCsv = useCallback(async () => {
    if (exporting || dateRangeInvalid) return;
    setExporting(true);
    setExportError(null);
    try {
      const blob = await exportAuditCsv(exportParams);
      const url = URL.createObjectURL(blob);
      try {
        const link = document.createElement('a');
        const stamp = new Date().toISOString().replace(/[-:]/g, '').replace(/\.\d{3}Z$/, 'Z');
        link.href = url;
        link.download = `admin-audit-${stamp}.csv`;
        document.body.appendChild(link);
        link.click();
        link.remove();
      } finally {
        URL.revokeObjectURL(url);
      }
    } catch (err) {
      setExportError(err);
    } finally {
      setExporting(false);
    }
  }, [dateRangeInvalid, exporting, exportParams]);

  const load = useCallback(() => {
    if (dateRangeInvalid || actorInvalid) {
      latest.cancel();
      setRefreshing(false);
      return;
    }
    const requestedPage = effectivePage;
    setFailed(false);
    setRefreshing(true);
    latest(
      api<unknown>(`/api/v1/admin/audit?${params}`).then(normalizeAuditPage),
      (res, err) => {
        setRefreshing(false);
        if (res) {
          setData(res);
          setDataParams(params);
          setLoadError(null);
          if (!cursor && res.items.length === 0 && requestedPage > 0) {
            updateUrl(
              { page: String(Math.max(0, Math.ceil(res.total / PAGE_SIZE) - 1)) },
              { replace: true },
            );
          }
        } else {
          setLoadError(err);
          setFailed(true);
        }
      },
    );
  }, [actorInvalid, dateRangeInvalid, params, effectivePage, latest, updateUrl, cursor]);

  useEffect(() => {
    load();
  }, [load]);

  const totalPages = data ? Math.max(1, Math.ceil(data.total / PAGE_SIZE)) : 1;
  const staleData = Boolean(data && dataParams !== params);
  const historySeed = UUID_RE.test(target.trim()) ? target.trim() : undefined;
  const resetCursorPage = () => {
    setCursorStack(['']);
    updateUrl({ cursor: '', page: '0' }, { replace: true });
  };

  const cursorIndex = cursorStack.indexOf(cursor);
  const canPrev = cursor ? cursorIndex > 0 : effectivePage > 0;
  const canNext = Boolean(
    data && (data.nextCursor || (!cursor && data.hasMore && effectivePage < totalPages - 1)),
  );
  const showNav = Boolean(
    data && (cursor || data.nextCursor || data.hasMore || effectivePage > 0 || totalPages > 1),
  );

  const goPrev = () => {
    if (cursor) {
      const idx = cursorStack.indexOf(cursor);
      if (idx > 0) {
        const prevCursor = cursorStack[idx - 1];
        setCursorStack(cursorStack.slice(0, idx));
        updateUrl({ cursor: prevCursor, page: '0' });
      } else {
        setCursorStack(['']);
        updateUrl({ cursor: '', page: '0' });
      }
      return;
    }
    if (effectivePage > 0) setPage(effectivePage - 1);
  };

  const goNext = () => {
    if (!data) return;
    if (data.nextCursor) {
      const nextCursor = data.nextCursor;
      setCursorStack((prev) => (prev.includes(nextCursor) ? prev : [...prev, nextCursor]));
      updateUrl({ cursor: nextCursor, page: '0' });
      return;
    }
    if (!cursor && data.hasMore && effectivePage < totalPages - 1) {
      setPage(effectivePage + 1);
    }
  };

  const applySavedView = (filters: Record<string, unknown>) => {
    const text = (value: unknown, max: number) =>
      typeof value === 'string' ? value.slice(0, max) : '';
    const rawActor = text(filters.actorId, 64).trim();
    const nextActor = UUID_RE.test(rawActor) ? rawActor : '';
    const nextAction = text(filters.action, 50);
    const rawTargetType = text(filters.targetType, 50);
    const nextTargetType = (AUDIT_TARGET_TYPES as readonly string[]).includes(rawTargetType)
      ? rawTargetType
      : '';
    const nextTarget = text(filters.targetId, 64);
    const nextIp = text(filters.ip, 64);
    const nextFrom = isoToDateTimeLocal(filters.from);
    const nextTo = isoToDateTimeLocal(filters.to);
    actorDraft.reset(nextActor);
    actionDraft.reset(nextAction);
    targetDraft.reset(nextTarget);
    ipDraft.reset(nextIp);
    fromDraft.reset(nextFrom);
    toDraft.reset(nextTo);
    updateUrl(
      {
        actor: nextActor,
        action: nextAction,
        targetType: nextTargetType,
        target: nextTarget,
        ip: nextIp,
        from: nextFrom,
        to: nextTo,
        page: '0',
        cursor: '',
      },
      { replace: true },
    );
  };

  const onTabKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
    if (!canUseHistory) return;
    let next: 'audit' | 'history' | null = null;
    if (e.key === 'ArrowRight' || e.key === 'ArrowLeft') {
      next = tab === 'audit' ? 'history' : 'audit';
    } else if (e.key === 'Home') {
      next = 'audit';
    } else if (e.key === 'End') {
      next = 'history';
    }
    if (!next) return;
    e.preventDefault();
    setTab(next);
    document.getElementById(`audit-tab-${next}`)?.focus();
  };

  const hasFilters = Boolean(actorApplied || action || target || targetType || ip || from || to);

  return (
    <>
      <div
        className="tab-bar"
        role="tablist"
        aria-label={t('audit.tabs')}
        onKeyDown={onTabKeyDown}
      >
        <button
          type="button"
          role="tab"
          id="audit-tab-audit"
          className="tab"
          aria-selected={tab === 'audit'}
          aria-controls="audit-panel-audit"
          tabIndex={tab === 'audit' ? 0 : -1}
          onClick={() => setTab('audit')}
        >
          {t('audit.tab.audit')}
        </button>
        {canUseHistory && (
          <button
            type="button"
            role="tab"
            id="audit-tab-history"
            className="tab"
            aria-selected={tab === 'history'}
            aria-controls="audit-panel-history"
            tabIndex={tab === 'history' ? 0 : -1}
            onClick={() => setTab('history')}
          >
            {t('audit.tab.user')}
          </button>
        )}
      </div>
      {canUseHistory && (
        <div role="tabpanel" id="audit-panel-history" aria-labelledby="audit-tab-history" hidden={tab !== 'history'}>
          {historyMounted && (
            <UserActivityHistory key={historySeed ?? 'manual'} initialUserId={historySeed} />
          )}
        </div>
      )}
      <div role="tabpanel" id="audit-panel-audit" aria-labelledby="audit-tab-audit" hidden={tab !== 'audit'}>
        {cursorResetNotice && (
          <div className="deep-link-banner" role="status">
            <span>{t('audit.cursor.invalid')}</span>
            <button
              type="button"
              className="btn ghost sm"
              onClick={() => setCursorResetNotice(false)}
            >
              {t('common.close')}
            </button>
          </div>
        )}
        <div className="filters">
          <label className="filter-field">
            <span>{t('audit.filter.purpose')}</span>
            <input
              className="input"
              required
              maxLength={200}
              placeholder={DEFAULT_PURPOSE}
              aria-label={t('audit.filter.purpose')}
              value={purposeDraft.value}
              onChange={(e) => purposeDraft.setValue(e.target.value)}
              onBlur={() => {
                if (!purposeDraft.value.trim()) purposeDraft.reset(url.purpose || DEFAULT_PURPOSE);
              }}
            />
          </label>
          <label className="filter-field">
            <span>{t('audit.filter.actor')}</span>
            <input
              className="input mono"
              placeholder={t('audit.filter.actor')}
              aria-label={t('audit.filter.actor')}
              aria-invalid={actorInvalid || undefined}
              aria-describedby={actorInvalid ? 'audit-actor-invalid audit-actor-hint' : 'audit-actor-hint'}
              value={actor}
              onChange={(e) => setActor(e.target.value)}
            />
            {actorInvalid && (
              <span className="form-error" id="audit-actor-invalid" role="alert">
                {t('audit.filter.actorInvalid')}
              </span>
            )}
            <span className="filter-field-hint" id="audit-actor-hint">
              {t('audit.filter.actorHint')}
            </span>
          </label>
          <label className="filter-field">
            <span>{t('audit.filter.preset')}</span>
            <select
              className="select"
              aria-label={t('audit.filter.preset')}
              value={AUDIT_ACTION_PRESETS.includes(action as (typeof AUDIT_ACTION_PRESETS)[number]) ? action : ''}
              onChange={(e) => {
                actionDraft.reset(e.target.value);
                updateUrl({ action: e.target.value, page: '0', cursor: '' });
              }}
            >
              <option value="">{t('audit.filter.presetAll')}</option>
              {AUDIT_ACTION_PRESETS.map((preset) => (
                <option key={preset} value={preset}>{preset}</option>
              ))}
            </select>
          </label>
          <label className="filter-field">
            <span>{t('audit.filter.ip')}</span>
            <input
              className="input mono"
              maxLength={64}
              placeholder={t('audit.filter.ipPlaceholder')}
              aria-label={t('audit.filter.ip')}
              value={ip}
              onChange={(e) => setIp(e.target.value)}
            />
          </label>
          <label className="filter-field">
            <span>{t('audit.filter.action')}</span>
            <input
              className="input"
              maxLength={50}
              placeholder={t('audit.filter.action')}
              aria-label={t('audit.filter.action')}
              value={action}
              onChange={(e) => setAction(e.target.value)}
            />
          </label>
          <label className="filter-field">
            <span>{t('audit.filter.targetType')}</span>
            <select
              className="select"
              aria-label={t('audit.filter.targetType')}
              value={targetType}
              onChange={(e) => updateUrl({ targetType: e.target.value, page: '0', cursor: '' })}
            >
              <option value="">{t('audit.filter.targetTypeAll')}</option>
              {AUDIT_TARGET_TYPES.map((value) => (
                <option key={value} value={value}>{value}</option>
              ))}
            </select>
          </label>
          <label className="filter-field">
            <span>{t('audit.filter.target')}</span>
            <input
              className="input"
              maxLength={64}
              placeholder={t('audit.filter.target')}
              aria-label={t('audit.filter.target')}
              value={target}
              onChange={(e) => setTarget(e.target.value)}
            />
          </label>
          <label className="filter-field">
            <span>{t('audit.filter.from')}</span>
            <input
              className="input"
              type="datetime-local"
              aria-label={t('audit.filter.from')}
              aria-invalid={(fromParsed.invalid || dateRangeInvalid) || undefined}
              aria-describedby={dateRangeInvalid ? 'audit-date-range-error' : undefined}
              value={from}
              onChange={(e) => setFrom(e.target.value)}
            />
          </label>
          <label className="filter-field">
            <span>{t('audit.filter.to')}</span>
            <input
              className="input"
              type="datetime-local"
              aria-label={t('audit.filter.to')}
              aria-invalid={(toParsed.invalid || dateRangeInvalid) || undefined}
              aria-describedby={dateRangeInvalid ? 'audit-date-range-error' : undefined}
              value={to}
              onChange={(e) => setTo(e.target.value)}
            />
          </label>
          {dateRangeInvalid && (
            <span className="form-error" id="audit-date-range-error" role="alert">
              {t('audit.filter.dateInvalid')}
            </span>
          )}
          <button
            type="button"
            className="btn ghost"
            onClick={load}
            disabled={refreshing || dateRangeInvalid || actorInvalid}
          >
            {t('common.refresh')}
          </button>
          {canExport && (
            <button
              type="button"
              className="btn ghost"
              onClick={() => void exportCsv()}
              disabled={exporting || actorInvalid || dateRangeInvalid}
              aria-busy={exporting || undefined}
            >
              {t(exporting ? 'audit.export.busy' : 'audit.export.action')}
            </button>
          )}
        </div>

        {exportError !== null && (
          <div className="form-error" role="alert">
            {formatError(exportError)}
          </div>
        )}

        {dateRangeInvalid ? (
          <DateRangeBlocked
            onClear={() => {
              fromDraft.reset('');
              toDraft.reset('');
              updateUrl({ from: '', to: '', page: '0', cursor: '' }, { replace: true });
            }}
          />
        ) : actorInvalid ? (
          <div className="empty">
            <div className="state-icon" aria-hidden="true">!</div>
            <p className="state-title">{t('audit.filter.actorInvalid.title')}</p>
            <p className="state-hint">{t('audit.filter.actorInvalid')}</p>
            <button
              type="button"
              className="btn ghost"
              onClick={() => {
                actorDraft.reset('');
                updateUrl({ actor: '', page: '0', cursor: '' }, { replace: true });
              }}
            >
              {t('audit.filter.actorInvalid.clear')}
            </button>
          </div>
        ) : failed && (!data || staleData) ? (
          <>
            <ErrorBlock onRetry={load} error={loadError} retrying={refreshing} />
            {cursor && (
              <div className="action-row" style={{ justifyContent: 'center' }}>
                <button type="button" className="btn ghost" onClick={resetCursorPage}>
                  {t('audit.cursor.reset')}
                </button>
              </div>
            )}
          </>
        ) : !data ? (
          <Loading />
        ) : (
          <>
            {failed && (
              <div className="form-error" role="alert">
                <span>{formatError(loadError)}</span>{' '}
                <button
                  type="button"
                  className="btn ghost sm"
                  onClick={load}
                  disabled={refreshing}
                >
                  {t('common.retry')}
                </button>
                {cursor && (
                  <>
                    {' '}
                    <button type="button" className="btn ghost sm" onClick={resetCursorPage}>
                      {t('audit.cursor.reset')}
                    </button>
                  </>
                )}
              </div>
            )}
            {data.items.length === 0 ? (
              <Empty
                title={!hasFilters ? t('audit.empty.title') : undefined}
                hint={hasFilters ? t('common.empty.filtered') : t('audit.empty.hint')}
                onClearFilters={
                  hasFilters
                    ? () => {
                        actorDraft.reset('');
                        actionDraft.reset('');
                        targetDraft.reset('');
                        ipDraft.reset('');
                        fromDraft.reset('');
                        toDraft.reset('');
                        updateUrl(
                          {
                            actor: '',
                            action: '',
                            target: '',
                            targetType: '',
                            ip: '',
                            from: '',
                            to: '',
                            page: '0',
                            cursor: '',
                          },
                          { replace: true },
                        );
                      }
                    : undefined
                }
              />
            ) : (
              <>
                <div className="table-wrap responsive-cards" aria-busy={refreshing || undefined}>
                  <table className="audit-table">
                    <thead>
                      <tr>
                        <th scope="col">{t('audit.col.time')}</th>
                        <th scope="col" className="col-lo">{t('audit.col.actor')}</th>
                        <th scope="col">{t('audit.col.action')}</th>
                        <th scope="col" className="col-lo">{t('audit.col.target')}</th>
                        <th scope="col" className="col-lo">{t('audit.col.reason')}</th>
                        <th scope="col" className="col-lo audit-ip-col">{t('audit.col.ip')}</th>
                        <th scope="col" className="col-lo audit-detail-col">{t('audit.col.detail')}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {data.items.map((e) => (
                        <tr className="plain" key={e.id}>
                          <td data-label={t('audit.col.time')} className="col-time">{fmtTimeGrouped(e.createdAt)}</td>
                          <td data-label={t('audit.col.actor')} className="col-lo">
                            {e.actorName && <div>{e.actorName}</div>}
                            <div className="mono micro-copy">{e.actorId}</div>
                            <Chip>{labelFromMap(ROLE_KEYS, e.actorRole, t)}</Chip>
                          </td>
                          <td data-label={t('audit.col.action')}>
                            <Chip tone={e.action.endsWith('_DENIED') ? 'high' : undefined}>
                              {e.action}
                            </Chip>
                          </td>
                          <td data-label={t('audit.col.target')} className="col-lo">
                            <div>{e.targetType}</div>
                            {e.targetId && (
                              <div className="muted mono micro-copy">{e.targetId}</div>
                            )}
                          </td>
                          <td data-label={t('audit.col.reason')} className="truncate col-lo" title={e.reason ?? undefined}>
                            {e.reason ?? '—'}
                          </td>
                          <td data-label={t('audit.col.ip')} className="col-lo audit-ip-col mono micro-copy audit-ip">
                            {renderAuditIp(e.ip)}
                          </td>
                          <td
                            className="muted mono micro-copy col-lo audit-detail-col"
                            data-label={t('audit.col.detail')}
                            title={e.detail ? JSON.stringify(e.detail) : undefined}
                          >
                            {e.detail ? (
                              (() => {
                                const raw = JSON.stringify(e.detail);
                                const isLong = raw.length > 36;
                                const isOpen = expandedDetailIds.has(e.id);
                                if (!isLong) return raw;
                                return (
                                  <>
                                    <span>{isOpen ? raw : truncateJson(raw, 36)}</span>{' '}
                                    <button
                                      type="button"
                                      className="btn ghost sm"
                                      aria-expanded={isOpen}
                                      onClick={() => {
                                        setExpandedDetailIds((prev) => {
                                          const next = new Set(prev);
                                          if (next.has(e.id)) next.delete(e.id);
                                          else next.add(e.id);
                                          return next;
                                        });
                                      }}
                                    >
                                      {t(isOpen ? 'feed.collapse' : 'feed.expand')}
                                    </button>
                                  </>
                                );
                              })()
                            ) : (
                              '—'
                            )}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
                {showNav && (
                  <nav className="pager" aria-label={t('common.pagination')}>
                    <button
                      type="button"
                      className="btn ghost sm"
                      disabled={!canPrev}
                      onClick={goPrev}
                    >
                      {t('common.page.prev')}
                    </button>
                    <span>
                      {cursor
                        ? t('audit.page.cursor', { n: Math.max(1, cursorIndex + 1) })
                        : `${effectivePage + 1} / ${totalPages}`}
                    </span>
                    <button
                      type="button"
                      className="btn ghost sm"
                      disabled={!canNext}
                      onClick={goNext}
                    >
                      {t('common.page.next')}
                    </button>
                  </nav>
                )}
              </>
            )}
          </>
        )}

        <div className="audit-panels">
          <AuditSavedViewsPanel
            currentFilters={rawFilterRecord}
            onApply={applySavedView}
            canMutate={canMutateViews}
          />
          {canExport && (
            <AuditExportsPanel
              filterParams={rawFilterParams}
              purpose={exportPurpose}
              dateRangeInvalid={dateRangeInvalid || actorInvalid}
            />
          )}
          {canExport && <AuditGovernancePanel defaultPurpose={effectivePurpose} />}
        </div>
      </div>
    </>
  );
}
