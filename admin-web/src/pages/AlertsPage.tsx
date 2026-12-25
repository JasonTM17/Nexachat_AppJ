import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import {
  alertAssignmentPath,
  api,
  ApiException,
  feedTargetPath,
  type AlertDetail,
  type AlertSummary,
  type FeedAssignee,
  type Page,
  type RevealedMessage,
} from '../api';
import { ALERT_CATEGORY_KEYS, SEVERITY_KEYS, labelFromMap, useI18n, type StringKey } from '../i18n';
import { useSession } from '../auth';
import { canAddAlertNote, canOperate } from '../lib/roles';
import { useLatestRequest, useVisiblePolling } from '../lib/async';
import {
  expectPage,
  expectRecord,
  expectRecords,
  isRecord,
  malformedResponse,
} from '../lib/shape';
import {
  UUID_RE,
  dateTimeLocalParam,
  enumParam,
  pageParam,
  useUrlState,
  uuidParam,
} from '../lib/url-state';
import { parseDateTimeLocal } from '../lib/datetime';
import {
  Chip,
  ConfirmDialog,
  DateRangeBlocked,
  Drawer,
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
import SafetySignalsPanel from '../components/SafetySignalsPanel';

const PAGE_SIZE = 25;
const POLL_MS = 60_000;
// Plaintext reveal is a short-lived disclosure: keep it on screen for at most
// 30 seconds regardless of server behaviour.
const REVEAL_TTL_MS = 30_000;
const SEVERITIES = ['LOW', 'MEDIUM', 'HIGH', 'CRITICAL'];
const CATEGORIES = [
  'SELF_HARM',
  'THREAT_VIOLENCE',
  'SCAM_PHISHING',
  'CREDENTIAL_SHARING',
  'ID_NUMBER',
  'MINOR_SOLICITATION',
  'DOXXING',
  'CUSTOM',
];
const STATUSES = ['OPEN', 'ACKNOWLEDGED', 'RESOLVED', 'DISMISSED'];

const ALERT_URL_PARAMS = {
  status: enumParam(['', ...STATUSES] as const, 'OPEN'),
  severity: enumParam(['', ...SEVERITIES] as const, ''),
  category: enumParam(['', ...CATEGORIES] as const, ''),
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
  page: pageParam(),
  alert: uuidParam(),
};

type Pending =
  | { kind: 'status'; status: string }
  | { kind: 'action'; action: string }
  | { kind: 'reveal' }
  | { kind: 'hideContent'; signal: ContentSignal }
  | { kind: 'bulk'; ids: string[] };

function statusKey(status: string): StringKey {
  switch (status) {
    case 'ACKNOWLEDGED':
      return 'alerts.status.ack';
    case 'RESOLVED':
      return 'alerts.status.resolved';
    case 'DISMISSED':
      return 'alerts.status.dismissed';
    default:
      return 'alerts.status.open';
  }
}

function categoryLabel(
  category: string,
  t: (key: StringKey, vars?: Record<string, string | number>) => string,
): string {
  const key = ALERT_CATEGORY_KEYS[category];
  return key ? t(key) : category;
}

type AlertPage = Page<AlertSummary> & {
  safetySignals?: { reference: string; category: string }[];
  contentSignals?: ContentSignal[];
  legacyRevealEnabled?: boolean;
};

type SafetySignal = { reference: string; category: string };

type ContentSignal = {
  reference: string;
  category: string;
  createdAt: string;
  sourceType: 'POST' | 'COMMENT';
  sourceId: string;
  userId: string;
  userName: string;
  snippet: string;
};

const CONTENT_SIGNAL_TYPES = new Set(['POST', 'COMMENT']);

function normalizeContentSignals(raw: unknown): ContentSignal[] {
  if (!Array.isArray(raw)) throw malformedResponse('alerts');
  return raw.map((item) => {
    if (!isRecord(item)) throw malformedResponse('alerts');
    const {
      reference,
      category,
      createdAt,
      sourceType,
      sourceId,
      userId,
      userName,
      snippet,
    } = item;
    if (
      typeof reference !== 'string' ||
      typeof category !== 'string' ||
      typeof createdAt !== 'string' ||
      typeof sourceType !== 'string' ||
      !CONTENT_SIGNAL_TYPES.has(sourceType) ||
      typeof sourceId !== 'string' ||
      typeof userId !== 'string' ||
      typeof userName !== 'string' ||
      (typeof snippet !== 'string' && snippet !== null)
    ) {
      throw malformedResponse('alerts');
    }
    return {
      reference,
      category,
      createdAt,
      sourceType: sourceType as ContentSignal['sourceType'],
      sourceId,
      userId,
      userName,
      // The server's snippet projection is nullable for blank bodies; one
      // empty snippet must not reject the whole alerts page as malformed.
      snippet: snippet ?? '',
    };
  });
}

function normalizeAlertPage(value: unknown): AlertPage {
  const page = expectPage<AlertSummary>(value, 'alerts');
  const rawValue = value as Record<string, unknown>;
  const raw = rawValue.safetySignals;
  // Older servers omit the field: preserve `undefined` so the page keeps
  // offering the reveal fallback. A present-but-malformed value is rejected.
  let safetySignals: SafetySignal[] | undefined;
  if (raw !== undefined) {
    if (!Array.isArray(raw)) throw malformedResponse('alerts');
    safetySignals = raw.filter((item): item is SafetySignal =>
      isRecord(item) && typeof item.reference === 'string' && typeof item.category === 'string');
  }
  const rawContent = rawValue.contentSignals;
  const contentSignals =
    rawContent === undefined ? undefined : normalizeContentSignals(rawContent);
  const legacyRevealEnabled =
    typeof rawValue.legacyRevealEnabled === 'boolean'
      ? rawValue.legacyRevealEnabled
      : undefined;
  return {
    ...page,
    ...(safetySignals !== undefined ? { safetySignals } : {}),
    ...(contentSignals !== undefined ? { contentSignals } : {}),
    ...(legacyRevealEnabled !== undefined ? { legacyRevealEnabled } : {}),
  };
}

function normalizeAlertDetail(value: unknown): AlertDetail {
  const detail = expectRecord<AlertDetail>(value, 'alert detail');
  if (!isRecord(detail.alert)) throw malformedResponse('alert detail');
  const alert = detail.alert as AlertSummary;
  const ruleNames = Array.isArray(alert.ruleNames)
    ? alert.ruleNames.filter((name): name is string => typeof name === 'string')
    : [];
  const notes = Array.isArray(detail.notes)
    ? (detail.notes.filter(isRecord) as AlertDetail['notes'])
    : [];
  return { ...detail, alert: { ...alert, ruleNames }, notes };
}

export default function AlertsPage() {
  const { t } = useI18n();
  const { me, isAdmin } = useSession();
  const canOperateUi = me === null ? true : canOperate(me.role);
  const canNoteUi = me === null ? true : canAddAlertNote(me.role);
  const [url, updateUrl] = useUrlState(ALERT_URL_PARAMS);
  const status = url.status;
  const severity = url.severity;
  const category = url.category;
  const assigneeFilter = url.assignee;
  const fromValue = url.from;
  const toValue = url.to;
  const fromParsed = parseDateTimeLocal(fromValue);
  const toParsed = parseDateTimeLocal(toValue);
  const fromIso = fromParsed.iso;
  const toIso = toParsed.iso;
  const dateRangeInvalid = Boolean(
    fromParsed.invalid || toParsed.invalid || (fromIso && toIso && fromIso > toIso),
  );
  const page = Number(url.page);
  const setPage = useCallback(
    (nextPage: number) => updateUrl({ page: String(Math.max(0, nextPage)) }),
    [updateUrl],
  );
  const [data, setData] = useState<AlertPage | null>(null);
  const [failed, setFailed] = useState(false);
  const [checked, setChecked] = useState<Set<string>>(new Set());
  const [detail, setDetail] = useState<AlertDetail | null>(null);
  const [pending, setPending] = useState<Pending | null>(null);
  const [revealed, setRevealed] = useState<RevealedMessage[] | null>(null);
  const [noteText, setNoteText] = useState('');
  const [actionError, setActionError] = useState<unknown>(null);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [detailError, setDetailError] = useState<unknown>(null);
  const [stale, setStale] = useState(false);
  const [updatedAt, setUpdatedAt] = useState<Date | null>(null);
  const [refreshing, setRefreshing] = useState(false);
  const [busy, setBusy] = useState(false);
  const [noteBusy, setNoteBusy] = useState(false);
  const [assignBusy, setAssignBusy] = useState(false);
  const [assignees, setAssignees] = useState<FeedAssignee[]>([]);
  const [assigneesFailed, setAssigneesFailed] = useState(false);
  const [assigneePick, setAssigneePick] = useState('');
  const [detailBusy, setDetailBusy] = useState<string | null>(null);
  const [detailFailed, setDetailFailed] = useState<string | null>(null);
  const formatError = useApiErrorMessage();
  const toast = useToast();
  const dataKeyRef = useRef('');
  const openIdRef = useRef<string | null>(null);
  const revealTimer = useRef<number | null>(null);
  const revealedRef = useRef<HTMLElement>(null);

  const clearRevealed = useCallback(() => {
    if (revealTimer.current !== null) {
      window.clearTimeout(revealTimer.current);
      revealTimer.current = null;
    }
    setRevealed(null);
  }, []);

  const showRevealed = useCallback((messages: RevealedMessage[], expectedAlertId?: string) => {
    if (expectedAlertId && openIdRef.current !== expectedAlertId) return;
    if (revealTimer.current !== null) {
      window.clearTimeout(revealTimer.current);
      revealTimer.current = null;
    }
    // A hidden tab must not receive fresh plaintext: drop it before it is
    // stored in React state.
    if (document.visibilityState !== 'visible') {
      setRevealed(null);
      return;
    }
    setRevealed(messages);
    revealTimer.current = window.setTimeout(() => {
      revealTimer.current = null;
      // The revealed region itself is the current focus target; move focus to
      // the stable drawer container before removing it so keyboard users are
      // not dropped onto document.body after auto-hide.
      const dialog = revealedRef.current?.closest<HTMLElement>('[role="dialog"]');
      dialog?.focus({ preventScroll: true });
      setRevealed(null);
    }, REVEAL_TTL_MS);
  }, []);

  const params = useMemo(() => {
    const q = new URLSearchParams();
    if (status) q.set('status', status);
    if (severity) q.set('severity', severity);
    if (category) q.set('category', category);
    if (assigneeFilter) q.set('assignee', assigneeFilter);
    if (fromIso) q.set('from', fromIso);
    if (toIso) q.set('to', toIso);
    q.set('page', String(page));
    q.set('size', String(PAGE_SIZE));
    return q.toString();
  }, [status, severity, category, assigneeFilter, fromIso, toIso, page]);

  const latest = useLatestRequest();
  const latestDetail = useLatestRequest();
  const latestAssignees = useLatestRequest();

  const loadAssignees = useCallback(() => {
    setAssigneesFailed(false);
    latestAssignees(
      api<unknown>('/api/v1/admin/alerts/assignees')
        .then((res) => expectRecords<FeedAssignee>(res, 'alert assignees')),
      (res, err) => {
        if (res) setAssignees(res);
        else if (err) setAssigneesFailed(true);
      },
    );
  }, [latestAssignees]);

  useEffect(() => {
    loadAssignees();
  }, [loadAssignees]);

  const load = useCallback(() => {
    if (dateRangeInvalid) {
      setRefreshing(false);
      return;
    }
    setFailed(false);
    setRefreshing(true);
    const requestKey = params;
    latest(api<unknown>(`/api/v1/admin/alerts?${params}`).then(normalizeAlertPage), (res, err) => {
      setRefreshing(false);
      if (res) {
        setData(res);
        dataKeyRef.current = requestKey;
        // Polling must not silently throw away a moderator's in-progress bulk
        // selection; prune only rows that really left the current result set.
        setChecked((previous) => {
          const actionable = new Set(
            res.items
              .filter((item) => item.status !== 'RESOLVED' && item.status !== 'DISMISSED')
              .map((item) => item.id),
          );
          return new Set([...previous].filter((id) => actionable.has(id)));
        });
        setUpdatedAt(new Date());
        setLoadError(null);
        setStale(false);
        // A mutation (e.g. bulk-dismiss) can shrink the list so the requested
        // page no longer exists; clamp and let the params effect refetch once
        // so the pager never reads "page > total".
        const totalPages = Math.max(1, Math.ceil(res.total / PAGE_SIZE));
        if (page > totalPages - 1) {
          updateUrl({ page: String(totalPages - 1) }, { replace: true });
        }
      } else {
        setLoadError(err);
        // Keep rows only for the same query; a failed refetch after a filter
        // change must not present the previous filter's rows as current.
        if (dataKeyRef.current === requestKey) setStale(true);
        else setFailed(true);
      }
    });
  }, [params, latest, page, updateUrl, dateRangeInvalid]);

  useEffect(() => {
    // A new query means a failed action's banner no longer describes the
    // view; it stays only for the post-action reload of the same view.
    setActionError(null);
    load();
  }, [load]);

  // Any view change that updates the URL without going through the filter
  // controls (Back/Forward, palette jumps, cleared params) must drop a bulk
  // selection made for the previous list.
  const selectionKey = `${status}\0${severity}\0${category}\0${assigneeFilter}\0${fromValue}\0${toValue}\0${page}`;
  useEffect(() => {
    setChecked(new Set());
  }, [selectionKey]);
  useVisiblePolling(load, POLL_MS);

  // Revealed plaintext must not survive a hidden tab, navigation away, or a
  // page unload; remove it as soon as the page loses visibility.
  useEffect(() => {
    const hide = () => clearRevealed();
    const onVisibility = () => {
      if (document.visibilityState !== 'visible') hide();
    };
    document.addEventListener('visibilitychange', onVisibility);
    window.addEventListener('pagehide', hide);
    return () => {
      document.removeEventListener('visibilitychange', onVisibility);
      window.removeEventListener('pagehide', hide);
      if (revealTimer.current !== null) {
        window.clearTimeout(revealTimer.current);
        revealTimer.current = null;
      }
    };
  }, [clearRevealed]);

  useEffect(() => {
    if (revealed) revealedRef.current?.focus({ preventScroll: true });
  }, [revealed]);

  // Fetching the detail is guarded per row: the clicked row shows progress and,
  // if the request fails, an inline error right where the click happened —
  // a banner above the (possibly scrolled-away) table would read as a dead
  // click. `latestDetail` drops responses for anything but the newest click.
  const openDetail = (
    id: string,
    options: { syncUrl?: boolean; bannerOnFailure?: boolean } = {},
  ) => {
    const { syncUrl = false, bannerOnFailure = false } = options;
    // Only a refresh of the already-open drawer for this alert reports into
    // the drawer banner; a table row retry keeps its error inline on the row.
    const sameAlert = detail?.alert.id === id && openIdRef.current === id;
    openIdRef.current = id;
    if (detail?.alert.id !== id) {
      setNoteText('');
      clearRevealed();
    }
    setActionError(null);
    setDetailFailed(null);
    setDetailError(null);
    setDetailBusy(id);
    latestDetail(api<unknown>(`/api/v1/admin/alerts/${id}`).then(normalizeAlertDetail), (res, err) => {
      setDetailBusy(null);
      if (res) {
        if (openIdRef.current !== id) return;
        setDetail(res);
        setAssigneePick(res.alert.assigneeId ?? '');
        if (syncUrl) updateUrl({ alert: id });
      } else if ((sameAlert && openIdRef.current === id) || bannerOnFailure) {
        setActionError(err);
      } else {
        setDetailError(err);
        setDetailFailed(id);
      }
    });
  };

  const closeDetail = useCallback(
    (clearUrl: boolean) => {
      // Cancel any in-flight detail fetch so a late response cannot reopen
      // the drawer the user just dismissed; the row's busy and error markers
      // belong to the dismissed view too.
      openIdRef.current = null;
      latestDetail.cancel();
      setDetailBusy(null);
      setDetailFailed(null);
      // A confirmation opened from this drawer has no target once it closes.
      setPending(null);
      setNoteText('');
      clearRevealed();
      setDetail(null);
      if (clearUrl) updateUrl({ alert: '' }, { replace: true });
    },
    [latestDetail, clearRevealed, updateUrl],
  );

  // URL-backed drawer: ?alert=<uuid> deep links, palette jumps, row clicks,
  // and back/forward all converge here. Removing the param closes the drawer.
  const urlAlertId = url.alert;
  const urlOpenedRef = useRef<string | null>(null);
  const previousUrlAlertIdRef = useRef('');
  useEffect(() => {
    const previous = previousUrlAlertIdRef.current;
    previousUrlAlertIdRef.current = urlAlertId;
    if (!urlAlertId) {
      urlOpenedRef.current = null;
      // Only a real param removal (Back/Forward) closes the drawer; a row
      // click resolves before its own URL param lands, so an absent param
      // from the start must not dismiss the drawer that just opened.
      if (previous && openIdRef.current !== null) closeDetail(false);
      return;
    }
    if (detail?.alert.id === urlAlertId) {
      urlOpenedRef.current = urlAlertId;
      return;
    }
    if (urlOpenedRef.current === urlAlertId) return;
    urlOpenedRef.current = urlAlertId;
    if (detail && detail.alert.id !== urlAlertId) {
      setDetail(null);
      setActionError(null);
    }
    openDetail(urlAlertId, { bannerOnFailure: true });
    // openDetail is recreated per render; the effect is keyed on the URL id.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [urlAlertId, detail, closeDetail]);

  const confirm = async (reason: string) => {
    if (!pending) return;
    const currentPending = pending;
    const alertId = detail?.alert.id ?? null;
    if (
      (currentPending.kind === 'status' || currentPending.kind === 'action' || currentPending.kind === 'reveal')
      && !alertId
    ) {
      setPending(null);
      return;
    }
    setBusy(true);
    setActionError(null);
    let revealedMessages: RevealedMessage[] | null = null;
    try {
      if (currentPending.kind === 'status' && alertId) {
        await api(`/api/v1/admin/alerts/${alertId}`, {
          method: 'PATCH',
          body: { status: currentPending.status, reason },
        });
      } else if (currentPending.kind === 'action' && alertId) {
        await api(`/api/v1/admin/alerts/${alertId}/actions`, {
          method: 'POST',
          body: { action: currentPending.action, reason },
        });
      } else if (currentPending.kind === 'reveal' && alertId) {
        const res = await api<{ messages?: unknown } | null>(
          `/api/v1/admin/alerts/${alertId}/reveal`,
          { method: 'POST', body: { reason } },
        );
        revealedMessages = expectRecords<RevealedMessage>(res?.messages, 'revealed messages');
      } else if (currentPending.kind === 'hideContent') {
        await api(feedTargetPath(currentPending.signal.sourceType, currentPending.signal.sourceId, 'hide'), {
          method: 'POST',
          body: { reason },
        });
      } else if (currentPending.kind === 'bulk') {
        await api('/api/v1/admin/alerts/bulk-dismiss', {
          method: 'POST',
          body: { ids: currentPending.ids, reason },
        });
        setChecked(new Set());
      }
      setPending((cur) => (cur === currentPending ? null : cur));
      if (alertId && openIdRef.current === alertId) {
        openDetail(alertId);
        // openDetail clears `revealed` to hide stale context from the previous
        // alert; re-apply the fresh reveal afterwards so it survives, armed
        // with its own auto-hide timer.
        if (revealedMessages) showRevealed(revealedMessages, alertId);
      }
      toast.show(t(currentPending.kind === 'hideContent' ? 'alerts.content.hidden' : 'alerts.success.action'));
      load();
    } catch (err) {
      // The page-top alert renders behind the open drawer scrim, so the
      // failure is shown inside the drawer instead (see below). Refetch the
      // detail too: the server may have applied part of the action before
      // failing, and the drawer must not stay stale. openDetail() clears
      // actionError synchronously, so the error is re-set after it.
      if (alertId) {
        if (openIdRef.current === alertId) {
          openDetail(alertId);
          setActionError(err);
        }
      } else {
        setActionError(err);
      }
      setPending((cur) => (cur === currentPending ? null : cur));
      load();
    } finally {
      setBusy(false);
    }
  };

  const assignAlert = (assigneeId: string | null) => {
    if (!detail || assignBusy) return;
    const id = detail.alert.id;
    setAssignBusy(true);
    setActionError(null);
    api(alertAssignmentPath(id), {
      method: 'PATCH',
      body: {
        assigneeId,
        expectedRevision: detail.alert.assignmentRevision ?? 0,
      },
    })
      .then(() => {
        toast.show(t('alerts.success.action'));
        load();
        if (openIdRef.current === id) openDetail(id);
      })
      .catch((err) => {
        if (
          err instanceof ApiException
          && err.code === 'REPORT_ASSIGNMENT_CONFLICT'
        ) {
          load();
        }
        if (openIdRef.current === id) {
          openDetail(id);
          setActionError(err);
        }
      })
      .finally(() => setAssignBusy(false));
  };

  const assignMe = () => {
    if (!detail || !me || assignBusy) return;
    assignAlert(me.userId);
  };

  const addNote = () => {
    if (!detail || !noteText.trim() || noteBusy) return;
    const id = detail.alert.id;
    const sentNote = noteText.trim();
    setNoteBusy(true);
    setActionError(null);
    api(`/api/v1/admin/alerts/${id}/notes`, {
      method: 'POST',
      body: { body: sentNote },
    })
      .then(() => {
        toast.show(t('alerts.success.note'));
        if (openIdRef.current === id) {
          // Keep anything the moderator typed while the POST was in flight.
          setNoteText((current) => (current.trim() === sentNote ? '' : current));
          openDetail(id);
        }
      })
      .catch((err) => {
        if (openIdRef.current === id) setActionError(err);
      })
      .finally(() => setNoteBusy(false));
  };

  const toggle = (id: string) => {
    const next = new Set(checked);
    if (next.has(id)) next.delete(id);
    else next.add(id);
    setChecked(next);
  };

  const totalPages = data ? Math.max(1, Math.ceil(data.total / PAGE_SIZE)) : 1;
  const drawerBusy = Boolean(detail && detailBusy === detail.alert.id);
  // The server owns the assignee filter so pager totals and later pages match
  // the selected staff member; rows returned for the query render as-is.
  const actionableItems = (data?.items ?? []).filter(
    (a) => a.status !== 'RESOLVED' && a.status !== 'DISMISSED',
  );
  const emptyFiltered = status !== 'OPEN' || severity !== '' || category !== '' || assigneeFilter !== ''
    || fromValue !== '' || toValue !== '';
  const allSelected =
    actionableItems.length > 0 && actionableItems.every((a) => checked.has(a.id));
  const toggleAll = () => {
    const next = new Set(checked);
    if (allSelected) {
      actionableItems.forEach((a) => next.delete(a.id));
    } else {
      actionableItems.forEach((a) => next.add(a.id));
    }
    setChecked(next);
  };

  const pendingTitle = pending
    ? pending.kind === 'status'
      ? pending.status === 'OPEN'
        ? t('alerts.action.reopen')
        : t(statusKey(pending.status))
      : pending.kind === 'action'
        ? pending.action === 'ESCALATE'
          ? t('alerts.action.escalate')
          : t('alerts.action.warnUser')
        : pending.kind === 'reveal'
          ? t('alerts.action.reveal')
          : pending.kind === 'hideContent'
            ? t(
                pending.signal.sourceType === 'POST'
                  ? 'alerts.content.hidePost'
                  : 'alerts.content.hideComment',
              )
            : t('alerts.action.dismissBulk')
    : '';

  return (
    <>
      <RefreshControl
        updatedAt={updatedAt}
        onRefresh={load}
        refreshing={refreshing}
        stale={stale}
      />
      <div aria-live="polite" aria-relevant="additions">
        {!stale && !!data?.safetySignals?.length && (
          <section className="safety-signals" aria-labelledby="safety-title">
            <h2 id="safety-title">{t('alerts.safety.title')}</h2>
            <p className="muted">{t('alerts.safety.hint')}</p>
            <ul>
              {data.safetySignals.map(({ reference, category }) => (
                <li key={reference}>
                  <Chip tone="high">{categoryLabel(category, t)}</Chip>
                  <code dir="ltr">{reference}</code>
                </li>
              ))}
            </ul>
          </section>
        )}
        {!stale && !!data?.contentSignals?.length && (
          <section
            className="safety-signals content-signals"
            aria-labelledby="content-safety-title"
          >
            <h2 id="content-safety-title">{t('alerts.content.title')}</h2>
            <p className="muted">{t('alerts.content.hint')}</p>
            <ul>
              {data.contentSignals.map((signal) => {
                const author = signal.userName.trim() || signal.userId;
                const snippet = signal.snippet.trim() ? signal.snippet : '';
                return (
                  <li key={`${signal.sourceType}:${signal.reference}`}>
                    <div className="content-signal-head">
                      <Chip tone="high">{categoryLabel(signal.category, t)}</Chip>
                      <Chip>
                        {t(
                          signal.sourceType === 'POST'
                            ? 'feed.type.post'
                            : 'feed.type.comment',
                        )}
                      </Chip>
                      <span className="content-signal-author" title={author}>
                        {t('alerts.content.author')}: {author}
                      </span>
                      <time dateTime={signal.createdAt}>{fmtTime(signal.createdAt)}</time>
                    </div>
                    {snippet ? (
                      <p className="snippet content-signal-snippet" dir="auto">
                        {snippet}
                      </p>
                    ) : (
                      <span className="muted">
                        {t('alerts.content.reference')}: {signal.reference}
                      </span>
                    )}
                    <div className="content-signal-meta">
                      {snippet && <code dir="ltr">{signal.reference}</code>}
                      <span className="muted">
                        {t('alerts.content.source')}: {signal.sourceId}
                      </span>
                    </div>
                    <div className="action-row">
                      <Link
                        className="btn ghost sm"
                        to={`/users?userId=${encodeURIComponent(signal.userId)}`}
                      >
                        {t('alerts.content.openAuthor')}
                      </Link>
                      {canOperateUi && (
                        <button
                          type="button"
                          className="btn ghost sm"
                          onClick={() => setPending({ kind: 'hideContent', signal })}
                        >
                          {t(
                            signal.sourceType === 'POST'
                              ? 'alerts.content.hidePost'
                              : 'alerts.content.hideComment',
                          )}
                        </button>
                      )}
                    </div>
                  </li>
                );
              })}
            </ul>
          </section>
        )}
      </div>
      {isAdmin && <SafetySignalsPanel />}
      <div className="filters">
        <label className="filter-field">
          <span>{t('alerts.col.status')}</span>
          <select
            className="select"
            aria-label={t('alerts.col.status')}
            value={status}
            onChange={(e) => {
              updateUrl({ status: e.target.value, page: '0' });
              setChecked(new Set());
            }}
          >
            <option value="">{t('common.all')}</option>
            {STATUSES.map((s) => (
              <option key={s} value={s}>{t(statusKey(s))}</option>
            ))}
          </select>
        </label>
        <label className="filter-field">
          <span>{t('alerts.col.severity')}</span>
          <select
            className="select"
            aria-label={t('alerts.col.severity')}
            value={severity}
            onChange={(e) => {
              updateUrl({ severity: e.target.value, page: '0' });
              setChecked(new Set());
            }}
          >
            <option value="">{t('common.all')}</option>
            {SEVERITIES.map((s) => (
              <option key={s} value={s}>{labelFromMap(SEVERITY_KEYS, s, t)}</option>
            ))}
          </select>
        </label>
        <label className="filter-field">
          <span>{t('alerts.col.category')}</span>
          <select
            className="select"
            aria-label={t('alerts.col.category')}
            value={category}
            onChange={(e) => {
              updateUrl({ category: e.target.value, page: '0' });
              setChecked(new Set());
            }}
          >
            <option value="">{t('common.all')}</option>
            {CATEGORIES.map((c) => (
              <option key={c} value={c}>{categoryLabel(c, t)}</option>
            ))}
          </select>
        </label>
        <label className="filter-field">
          <span>{t('alerts.assignee')}</span>
          <select
            className="select"
            aria-label={t('alerts.assignee')}
            value={assigneeFilter}
            onChange={(e) => {
              updateUrl({ assignee: e.target.value, page: '0' });
              setChecked(new Set());
            }}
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
            aria-describedby={dateRangeInvalid ? 'alerts-date-range-error' : undefined}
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
            aria-describedby={dateRangeInvalid ? 'alerts-date-range-error' : undefined}
            value={toValue}
            onChange={(e) => updateUrl({ to: e.target.value, page: '0' })}
          />
        </label>
        {dateRangeInvalid && (
          <span className="form-error" id="alerts-date-range-error" role="alert">
            {t('alerts.filter.dateInvalid')}
          </span>
        )}
        {assigneesFailed && data && !failed && (
          <span className="muted meta-copy">
            {t('alerts.assignees.unavailable')}{' '}
            <button type="button" className="btn ghost sm" onClick={loadAssignees}>
              {t('common.retry')}
            </button>
          </span>
        )}
        {canOperateUi && checked.size > 0 && (
          <button
            className="btn danger sm"
            onClick={() => setPending({ kind: 'bulk', ids: [...checked] })}
          >
            {t('alerts.action.dismissBulk')} · {t('common.selected', { n: checked.size })}
          </button>
        )}
      </div>

      {/* With the drawer open, its scrim covers the page, so the page-top
          alert is only for failures that happen without a drawer. */}
      {actionError !== null && !detail && (
        <div className="form-error" role="alert">
          {formatError(actionError)}
        </div>
      )}

      {dateRangeInvalid ? (
        <DateRangeBlocked
          onClear={() => {
            setChecked(new Set());
            updateUrl({ from: '', to: '', page: '0' }, { replace: true });
          }}
        />
      ) : failed ? (
        <ErrorBlock onRetry={load} error={loadError} />
      ) : !data ? (
        <Loading />
      ) : data.items.length === 0 ? (
        <Empty
          title={!emptyFiltered ? t('alerts.empty.open.title') : undefined}
          hint={emptyFiltered ? t('common.empty.filtered') : t('alerts.empty.open.hint')}
          onClearFilters={
            emptyFiltered
              ? () => {
                  updateUrl(
                    {
                      status: 'OPEN',
                      severity: '',
                      category: '',
                      assignee: '',
                      from: '',
                      to: '',
                      page: '0',
                    },
                    { replace: true },
                  );
                  setChecked(new Set());
                }
              : undefined
          }
        />
      ) : (
        <>
          <div className="table-wrap responsive-cards alerts-table">
            <table>
              <thead>
                <tr>
                  {canOperateUi && (
                    <th scope="col" aria-label={t('common.select')}>
                      {actionableItems.length > 0 && (
                        <label className="check-hit">
                          <input
                            type="checkbox"
                            className="checkbox"
                            aria-label={t('common.selectAll')}
                            checked={allSelected}
                            onChange={toggleAll}
                          />
                          <span>{t('common.selectAll')}</span>
                        </label>
                      )}
                    </th>
                  )}
                  <th scope="col">{t('alerts.col.severity')}</th>
                  <th scope="col" className="col-lo">{t('alerts.col.category')}</th>
                  <th scope="col">{t('alerts.col.snippet')}</th>
                  <th scope="col">{t('alerts.col.status')}</th>
                  <th scope="col" className="col-lo">{t('alerts.col.created')}</th>
                </tr>
              </thead>
              <tbody>
                {data.items.map((a) => (
                  <tr
                    key={a.id}
                    tabIndex={0}
                    aria-busy={detailBusy === a.id || undefined}
                    className={detailBusy === a.id ? 'row-loading' : undefined}
                    onClick={() => openDetail(a.id, { syncUrl: true })}
                    onKeyDown={(e) => {
                      // Inner controls (the select checkbox) keep their own
                      // key semantics; only the row itself activates.
                      if (e.target !== e.currentTarget) return;
                      if (e.key !== 'Enter' && e.key !== ' ') return;
                      e.preventDefault();
                      openDetail(a.id, { syncUrl: true });
                    }}
                  >
                    {canOperateUi && (
                      <td className="alert-select" onClick={(e) => e.stopPropagation()}>
                        <label className="check-hit">
                          <input
                            type="checkbox"
                            className="checkbox"
                            aria-label={`${t('common.select')} ${a.id}`}
                            disabled={a.status === 'RESOLVED' || a.status === 'DISMISSED'}
                            checked={checked.has(a.id)}
                            onChange={() => toggle(a.id)}
                          />
                          <span>{t('common.select')}</span>
                        </label>
                      </td>
                    )}
                    <td data-label={t('alerts.col.severity')}>
                      <Chip tone={a.severity.toLowerCase()}>{labelFromMap(SEVERITY_KEYS, a.severity, t)}</Chip>
                      {detailBusy === a.id && (
                        <div className="muted meta-copy">
                          {t('common.loading')}
                        </div>
                      )}
                      {detailFailed === a.id && (
                        <div className="form-error" role="alert">
                          {formatError(detailError)}
                        </div>
                      )}
                    </td>
                    <td data-label={t('alerts.col.category')}>{categoryLabel(a.category, t)}</td>
                    <td
                      data-label={t('alerts.col.snippet')}
                      className="truncate"
                      title={a.snippetTombstoned ? undefined : (a.snippet ?? undefined)}
                    >
                      {a.snippetTombstoned ? (
                        <span className="muted">{t('alerts.tombstoned')}</span>
                      ) : (
                        a.snippet ?? '—'
                      )}
                      {a.escalated && (
                        <Chip tone="high" label={t('alerts.escalated')}>!</Chip>
                      )}
                    </td>
                    <td data-label={t('alerts.col.status')}>
                      <Chip tone={`status-${a.status.toLowerCase()}`}>
                        {t(statusKey(a.status))}
                      </Chip>
                    </td>
                    <td data-label={t('alerts.col.created')}>{fmtTime(a.createdAt)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <Pager
            page={page}
            totalPages={totalPages}
            onPage={(next) => {
              setChecked(new Set());
              setPage(next);
            }}
          />
        </>
      )}

      {detail && (
        <Drawer
          title={`${categoryLabel(detail.alert.category, t)} · ${labelFromMap(SEVERITY_KEYS, detail.alert.severity, t)}`}
          sub={detail.alert.id}
          onClose={() => closeDetail(true)}
        >
          {actionError !== null && (
            <div className="form-error" role="alert">
              {formatError(actionError)}
            </div>
          )}
          {drawerBusy && (
            <p className="state-hint" role="status">{t('common.loading')}</p>
          )}
          <div className="action-row" aria-busy={drawerBusy || undefined}>
            {canOperateUi && (detail.alert.status === 'OPEN' || detail.alert.status === 'ACKNOWLEDGED') && (
              <button
                className="btn ghost sm"
                onClick={assignMe}
                disabled={drawerBusy || assignBusy || (me !== null && detail.alert.assigneeId === me.userId)}
              >
                {t('alerts.action.assign')}
              </button>
            )}
            {canOperateUi && detail.alert.status === 'OPEN' && (
              <button
                className="btn ghost sm"
                disabled={drawerBusy}
                onClick={() => setPending({ kind: 'status', status: 'ACKNOWLEDGED' })}
              >
                {t('alerts.action.ack')}
              </button>
            )}
            {canOperateUi && (detail.alert.status === 'RESOLVED' || detail.alert.status === 'DISMISSED') && (
              <button
                className="btn ghost sm"
                disabled={drawerBusy}
                onClick={() => setPending({ kind: 'status', status: 'OPEN' })}
              >
                {t('alerts.action.reopen')}
              </button>
            )}
            {canOperateUi && (detail.alert.status === 'OPEN' || detail.alert.status === 'ACKNOWLEDGED') && (
              <>
                <button
                  className="btn primary sm"
                  disabled={drawerBusy}
                  onClick={() => setPending({ kind: 'status', status: 'RESOLVED' })}
                >
                  {t('alerts.action.resolve')}
                </button>
                <button
                  className="btn ghost sm"
                  disabled={drawerBusy}
                  onClick={() => setPending({ kind: 'status', status: 'DISMISSED' })}
                >
                  {t('alerts.action.dismiss')}
                </button>
                {!detail.alert.escalated && (
                  <button
                    className="btn ghost sm"
                    disabled={drawerBusy}
                    onClick={() => setPending({ kind: 'action', action: 'ESCALATE' })}
                  >
                    {t('alerts.action.escalate')}
                  </button>
                )}
                <button
                  className="btn ghost sm"
                  disabled={drawerBusy}
                  onClick={() => setPending({ kind: 'action', action: 'WARN_USER' })}
                >
                  {t('alerts.action.warnUser')}
                </button>
              </>
            )}
            {isAdmin && (detail.alert.status === 'OPEN' || detail.alert.status === 'ACKNOWLEDGED')
              && (data?.legacyRevealEnabled ?? data?.safetySignals === undefined) && (
              <button
                className="btn ghost sm"
                disabled={drawerBusy}
                onClick={() => setPending({ kind: 'reveal' })}
              >
                {t('alerts.action.reveal')}
              </button>
            )}
          </div>

          <section aria-busy={drawerBusy || undefined}>
            <h3>{t('alerts.col.status')}</h3>
            <Chip tone={`status-${detail.alert.status.toLowerCase()}`}>
              {t(statusKey(detail.alert.status))}
            </Chip>{' '}
            {detail.alert.escalated && <Chip tone="high">{t('alerts.escalated')}</Chip>}{' '}
            {detail.alert.dryRun && <Chip tone="medium">{t('alerts.dryRun')}</Chip>}
            <div className="muted meta-copy" style={{ marginTop: 6 }}>
              {t('alerts.col.created')}: {fmtTime(detail.alert.createdAt)}
            </div>
            <div className="muted meta-copy" style={{ marginTop: 4 }}>
              {t('alerts.assignee')}:{' '}
              {detail.alert.assigneeName
                || (detail.alert.assigneeId === me?.userId
                  ? (me?.displayName ?? me?.userId)
                  : detail.alert.assigneeId)
                || t('feed.assignment.unassigned')}
              {detail.alert.assignmentRevision !== undefined && (
                <> · {t('alerts.assignee.revision', { n: detail.alert.assignmentRevision })}</>
              )}
            </div>
            {detail.alert.resolutionReason && (
              <div className="muted meta-copy" style={{ marginTop: 4 }}>
                {t('alerts.resolutionReason')}: {detail.alert.resolutionReason}
              </div>
            )}
            {!drawerBusy && canOperateUi && (
              <div className="alerts-assignee-picker">
                <label className="field">
                  <span>{t('alerts.assignee.pick')}</span>
                  <select
                    className="select"
                    disabled={assignBusy}
                    value={assigneePick}
                    onChange={(e) => setAssigneePick(e.target.value)}
                  >
                    <option value="">{t('feed.assignment.unassigned')}</option>
                    {detail.alert.assigneeId
                      && !assignees.some((person) => person.userId === detail.alert.assigneeId) && (
                      <option value={detail.alert.assigneeId}>
                        {detail.alert.assigneeName || detail.alert.assigneeId}
                      </option>
                    )}
                    {assignees.map((person) => (
                      <option key={person.userId} value={person.userId}>
                        {person.displayName || person.userId}
                      </option>
                    ))}
                  </select>
                </label>
                <div className="action-row">
                  <button
                    type="button"
                    className="btn ghost sm"
                    disabled={assignBusy || !assigneePick || assigneePick === (detail.alert.assigneeId ?? '')}
                    onClick={() => assignAlert(assigneePick || null)}
                  >
                    {t('alerts.assignee.apply')}
                  </button>
                  {detail.alert.assigneeId && (
                    <button
                      type="button"
                      className="btn ghost sm"
                      disabled={assignBusy}
                      onClick={() => assignAlert(null)}
                    >
                      {t('alerts.assignee.unassign')}
                    </button>
                  )}
                </div>
              </div>
            )}
          </section>

          <section>
            <h3>{t('alerts.col.snippet')}</h3>
            {detail.alert.snippetTombstoned ? (
              <div className="muted">{t('alerts.tombstoned')}</div>
            ) : (
              <div className="snippet">{detail.alert.snippet ?? '—'}</div>
            )}
            <div className="muted meta-copy" style={{ marginTop: 6 }}>
              {detail.senderDisplayName ?? String(detail.alert.senderId)}
            </div>
          </section>

          <section>
            <h3>{t('alerts.rules')}</h3>
            <div className="action-row">
              {detail.alert.ruleNames.map((name) => (
                <Chip key={name}>{name}</Chip>
              ))}
            </div>
          </section>

          {revealed && (
            <section
              ref={revealedRef}
              role="status"
              aria-live="polite"
              aria-label={t('alerts.revealed')}
              tabIndex={-1}
            >
              <h3>{t('alerts.revealed')}</h3>
              <p className="muted micro-copy">{t('alerts.revealed.autoHide')}</p>
              {revealed.length === 0 ? (
                <div className="muted">{t('alerts.revealed.empty')}</div>
              ) : (
                revealed.map((m) => (
                  <div className="snippet" key={m.id}>
                    {m.content ?? '—'}
                    <div className="muted micro-copy" style={{ marginTop: 4 }}>
                      #{m.seq} · {fmtTime(m.createdAt)}
                    </div>
                  </div>
                ))
              )}
            </section>
          )}

          <section>
            <h3>{t('alerts.notes')}</h3>
            {detail.notes.map((n) => (
              <div className="note" key={n.id}>
                <div>{n.body}</div>
                <div className="meta">
                  {n.authorName || n.authorId} · {fmtTime(n.createdAt)}
                </div>
              </div>
            ))}
            {canNoteUi && (
              <>
                <div className="field" style={{ marginTop: 10 }}>
                  <textarea
                    className="textarea"
                    rows={2}
                    maxLength={1000}
                    placeholder={t('alerts.note.placeholder')}
                    aria-label={t('alerts.note.placeholder')}
                    value={noteText}
                    onChange={(e) => setNoteText(e.target.value)}
                  />
                </div>
                <button
                  className="btn ghost sm"
                  onClick={addNote}
                  disabled={!noteText.trim() || noteBusy}
                >
                  {t('alerts.note.add')}
                </button>
              </>
            )}
          </section>
        </Drawer>
      )}

      {pending && (
        <ConfirmDialog
          title={pendingTitle}
          requireReason
          maxReasonLength={500}
          confirmDanger={pending.kind === 'bulk' || pending.kind === 'hideContent'}
          busy={busy}
          onConfirm={(reason) => void confirm(reason)}
          onCancel={() => setPending(null)}
        >
          {pending.kind === 'reveal' && (
            <p className="muted">{t('alerts.reveal.reason')}</p>
          )}
          {pending.kind === 'bulk' && (
            <p className="muted meta-copy">{t('common.selected', { n: pending.ids.length })}</p>
          )}
        </ConfirmDialog>
      )}
      <Toast message={toast.message} />
    </>
  );
}
