import { useCallback, useEffect, useId, useMemo, useRef, useState } from 'react';
import {
  api,
  type Page,
  type UserBulkAction,
  type UserBulkResult,
  type UserDetail,
  type UserSummary,
} from '../api';
import { ROLE_KEYS, labelFromMap, useI18n, type StringKey } from '../i18n';
import MessageMonitor from '../components/MessageMonitor';
import LoginHistory from '../components/LoginHistory';
import UserActivityHistory from '../components/UserActivityHistory';
import UserE2eeDevices from '../components/UserE2eeDevices';
import UserNotices from '../components/UserNotices';
import UserPushDevices from '../components/UserPushDevices';
import UserSessions from '../components/UserSessions';
import { UserDataTools } from '../components/UserDataTools';
import { useSession } from '../auth';
import {
  ASSIGNABLE_ROLES,
  canModerateTarget,
  canOperate,
  canRevokeSessionsFor,
  isAdmin as isAdminRole,
} from '../lib/roles';
import { useLatestRequest } from '../lib/async';
import { expectPage, expectRecords, isRecord, malformedResponse } from '../lib/shape';
import {
  enumParam,
  pageParam,
  textParam,
  useUrlDraft,
  useUrlState,
  uuidParam,
} from '../lib/url-state';
import {
  Chip,
  ConfirmDialog,
  Drawer,
  Empty,
  ErrorBlock,
  Loading,
  Pager,
  SelectAllCheckbox,
  Toast,
  fmtNum,
  fmtTime,
  fmtTimeGrouped,
  useApiErrorMessage,
  useToast,
} from '../components/ui';

const PAGE_SIZE = 25;
const WARN_MESSAGE_MAX = 500;
type WarnCategory = 'ACCOUNT' | 'MESSAGE';

// Server contract: warning context (ACCOUNT vs MESSAGE) plus an optional
// operator-authored message shown verbatim to the recipient. The audit reason
// is recorded internally and never embedded in the notice body.
function WarnFields({
  category,
  onCategory,
  message,
  onMessage,
  messageError,
  disabled,
}: {
  category: WarnCategory;
  onCategory: (next: WarnCategory) => void;
  message: string;
  onMessage: (next: string) => void;
  messageError: boolean;
  disabled?: boolean;
}) {
  const { t } = useI18n();
  const categoryId = useId();
  const categoryHintId = useId();
  const messageId = useId();
  const messageHintId = useId();
  const messageErrorId = useId();
  const length = message.trim().length;
  return (
    <>
      <div className="field">
        <label htmlFor={categoryId}>{t('users.warn.category')}</label>
        <select
          id={categoryId}
          className="select"
          value={category}
          disabled={disabled}
          aria-describedby={categoryHintId}
          onChange={(e) => onCategory(e.target.value as WarnCategory)}
        >
          <option value="ACCOUNT">{t('users.warn.category.account')}</option>
          <option value="MESSAGE">{t('users.warn.category.message')}</option>
        </select>
        <span className="muted meta-copy" id={categoryHintId}>
          {t('users.warn.categoryHint')}
        </span>
      </div>
      <div className="field">
        <label htmlFor={messageId}>
          {t('users.warn.message')}
          <span className="muted micro-copy" aria-hidden="true"> · {length}/{WARN_MESSAGE_MAX}</span>
        </label>
        <textarea
          id={messageId}
          className="textarea"
          rows={3}
          maxLength={WARN_MESSAGE_MAX}
          value={message}
          disabled={disabled}
          aria-invalid={messageError || undefined}
          aria-describedby={messageError ? `${messageHintId} ${messageErrorId}` : messageHintId}
          onChange={(e) => onMessage(e.target.value)}
        />
        <span className="muted meta-copy" id={messageHintId}>
          {t('users.warn.messageHint')}
        </span>
        {messageError && (
          <span className="form-error" id={messageErrorId} role="alert">
            {t('users.warn.messageTooLong')}
          </span>
        )}
      </div>
    </>
  );
}

// `userId` is the legacy deep-link param still emitted by alerts/feed/reports/
// e2ee links; `user` is the canonical drawer param written by this page and
// the command palette. Both are validated and cleared together on close.
const USER_URL_PARAMS = {
  q: textParam('', 254),
  status: enumParam(['', 'active', 'suspended', 'deleted'] as const, ''),
  role: enumParam(['', 'USER', 'MODERATOR', 'ADMIN', 'AUDITOR', 'SUPPORT'] as const, ''),
  page: pageParam(),
  user: uuidParam(),
  userId: uuidParam(),
};

type Action =
  | { kind: 'suspend' }
  | { kind: 'unsuspend' }
  | { kind: 'revoke' }
  | { kind: 'warn' }
  | { kind: 'role'; role: string };

const BULK_ACTIONS: { action: UserBulkAction; key: StringKey; danger: boolean }[] = [
  { action: 'SUSPEND', key: 'users.action.suspend', danger: true },
  { action: 'UNSUSPEND', key: 'users.action.unsuspend', danger: false },
  { action: 'WARN', key: 'users.action.warn', danger: false },
  { action: 'REVOKE_SESSIONS', key: 'users.action.revoke', danger: true },
];

function statusOf(u: UserSummary): StringKey {
  if (u.deletedAt) return 'users.status.deleted';
  if (u.suspendedAt) return 'users.status.suspended';
  return 'users.status.active';
}

// Email-only accounts (Google or email OTP sign-up) have no phone number, so
// both contacts must stay visible to identify the account in lists.
function UserContact({ phone, email }: { phone: string | null; email: string | null }) {
  if (!phone && !email) return <div className="muted mono">—</div>;
  return (
    <>
      {phone && <div className="muted mono user-phone">{phone}</div>}
      {email && <div className="muted user-email">{email}</div>}
    </>
  );
}

function normalizeUserDetail(value: unknown): UserDetail {
  if (!isRecord(value) || !isRecord(value.user)) throw malformedResponse('user detail');
  return value as unknown as UserDetail;
}

export default function UsersPage() {
  const { t } = useI18n();
  const { isAdmin, me } = useSession();
  const actorRole = me?.role;
  // Isolated renders without a session keep the legacy operator layout;
  // once /me resolves (always before routing in the real app) role gating applies.
  const canBulk = me === null ? true : canOperate(actorRole);
  const [url, updateUrl] = useUrlState(USER_URL_PARAMS);
  const commitSearch = useCallback(
    (next: string) => updateUrl({ q: next, page: '0' }, { replace: true }),
    [updateUrl],
  );
  const searchDraft = useUrlDraft(url.q, commitSearch, 300);
  const search = searchDraft.value;
  const setSearch = searchDraft.setValue;
  const searchInput = url.q;
  const status = url.status;
  const role = url.role;
  const [data, setData] = useState<Page<UserSummary> | null>(null);
  const [failed, setFailed] = useState(false);
  const [selected, setSelected] = useState<UserDetail | null>(null);
  const [action, setAction] = useState<Action | null>(null);
  const [busy, setBusy] = useState(false);
  const [showDeleted, setShowDeleted] = useState(false);
  const [deleted, setDeleted] = useState<UserSummary[] | null>(null);
  const [deletedBusy, setDeletedBusy] = useState(false);
  const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set());
  const [bulkAction, setBulkAction] = useState<UserBulkAction | null>(null);
  const [bulkBusy, setBulkBusy] = useState(false);
  const [bulkError, setBulkError] = useState<unknown>(null);
  const [bulkResult, setBulkResult] = useState<UserBulkResult | null>(null);
  const [warnCategory, setWarnCategory] = useState<WarnCategory>('ACCOUNT');
  const [warnMessage, setWarnMessage] = useState('');
  const [warnMessageError, setWarnMessageError] = useState(false);
  const [noticeVersion, setNoticeVersion] = useState(0);
  const [refreshing, setRefreshing] = useState(false);
  const [actionError, setActionError] = useState<unknown>(null);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [detailBusy, setDetailBusy] = useState<string | null>(null);
  const [detailFailed, setDetailFailed] = useState<string | null>(null);
  const [detailError, setDetailError] = useState<unknown>(null);
  const latest = useLatestRequest();
  const latestDetail = useLatestRequest();
  const latestDeleted = useLatestRequest();
  // Leave the deleted-accounts view and cancel any response still in flight so
  // a late result cannot cover the filtered list the operator switched to.
  const dismissDeleted = useCallback(() => {
    latestDeleted.cancel();
    setDeletedBusy(false);
    setShowDeleted(false);
  }, [latestDeleted]);
  const selectedIdRef = useRef<string | null>(null);
  selectedIdRef.current = selected?.user.id ?? null;
  const detailBusyRef = useRef<string | null>(null);
  detailBusyRef.current = detailBusy;
  const formatError = useApiErrorMessage();
  const toast = useToast();

  const effectivePage = Number(url.page);
  const setPage = useCallback(
    (nextPage: number) => updateUrl({ page: String(Math.max(0, nextPage)) }),
    [updateUrl],
  );

  const params = useMemo(() => {
    const q = new URLSearchParams();
    if (searchInput.trim()) q.set('search', searchInput.trim());
    if (status) q.set('status', status);
    if (role) q.set('role', role);
    q.set('page', String(effectivePage));
    q.set('size', String(PAGE_SIZE));
    return q.toString();
  }, [searchInput, status, role, effectivePage]);

  const load = useCallback(() => {
    const requestedPage = effectivePage;
    setFailed(false);
    setRefreshing(true);
    latest(
      api<unknown>(`/api/v1/admin/users?${params}`)
        .then((res) => expectPage<UserSummary>(res, 'users')),
      (res, err) => {
        setRefreshing(false);
        if (!res) {
          setLoadError(err);
          setFailed(true);
          return;
        }
        setLoadError(null);
        setData(res);
        // Acting on the last row of a page (e.g. suspending the only match of
        // a filtered status) can leave it empty past the end of the list; step
        // back to the last page that still has rows.
        if (res.items.length === 0 && requestedPage > 0) {
          updateUrl(
            { page: String(Math.max(0, Math.ceil(res.total / PAGE_SIZE) - 1)) },
            { replace: true },
          );
        }
      },
    );
  }, [params, effectivePage, latest, updateUrl]);

  useEffect(() => {
    load();
  }, [load]);

  // A filter or page change (including Back/Forward) starts a new result set;
  // stale row ids must not remain selected for a bulk action against another
  // slice, and the deleted-accounts view must not hide the new results.
  useEffect(() => {
    setSelectedIds(new Set());
    dismissDeleted();
  }, [params, dismissDeleted]);

  // The clicked row carries its own busy/error feedback: a failure here must
  // not surface only in a banner above the (possibly scrolled-away) table,
  // where the click would read as dead. `latestDetail` drops responses for
  // anything but the newest click.
  const openDetail = (
    id: string,
    options: { syncUrl?: boolean; bannerOnFailure?: boolean; silent?: boolean } = {},
  ) => {
    const { syncUrl = false, bannerOnFailure = false, silent = false } = options;
    setActionError(null);
    setDetailFailed(null);
    if (!silent) {
      setAction(null);
      setDetailBusy(id);
    }
    latestDetail(
      api<unknown>(`/api/v1/admin/users/${id}`).then(normalizeUserDetail),
      (res, err) => {
        if (!silent) setDetailBusy(null);
        if (res) {
          if (silent && selectedIdRef.current !== id) return;
          if (!silent) setAction(null);
          setSelected(res);
          if (syncUrl) updateUrl({ user: id, userId: '' });
        } else if (selectedIdRef.current === id || (bannerOnFailure && !silent)) {
          setActionError(err);
        } else if (!silent) {
          setDetailError(err);
          setDetailFailed(id);
        }
      },
    );
  };

  const closeDetail = useCallback(
    (clearUrl: boolean) => {
      // Cancel any in-flight detail fetch so a late response cannot reopen the
      // drawer the user just dismissed; the row's busy and error markers
      // belong to the dismissed view too.
      latestDetail.cancel();
      setActionError(null);
      setDetailBusy(null);
      setDetailFailed(null);
      // A confirmation opened from this drawer has no target once it closes.
      setAction(null);
      setSelected(null);
      if (clearUrl) updateUrl({ user: '', userId: '' }, { replace: true });
    },
    [latestDetail, updateUrl],
  );

  // URL-backed drawer: deep links, palette jumps, row clicks, and back/forward
  // all converge on `?user=<uuid>` (or legacy `?userId=<uuid>`). Removing the
  // param closes the drawer; opening one pushes a history entry so Back
  // dismisses it naturally.
  const urlOpenId = url.user || url.userId;
  const urlOpenedRef = useRef<string | null>(null);
  const previousUrlOpenIdRef = useRef('');
  useEffect(() => {
    const previous = previousUrlOpenIdRef.current;
    previousUrlOpenIdRef.current = urlOpenId;
    if (!urlOpenId) {
      urlOpenedRef.current = null;
      // Only a real param removal (Back/Forward) closes the drawer; a row
      // click resolves before its own URL param lands, so an absent param
      // from the start must not dismiss the drawer that just opened.
      if (previous && (selectedIdRef.current !== null || detailBusyRef.current !== null)) {
        closeDetail(false);
      }
      return;
    }
    if (selectedIdRef.current === urlOpenId) {
      urlOpenedRef.current = urlOpenId;
      return;
    }
    if (urlOpenedRef.current === urlOpenId) return;
    urlOpenedRef.current = urlOpenId;
    if (selectedIdRef.current && selectedIdRef.current !== urlOpenId) {
      setSelected(null);
      setActionError(null);
    }
    openDetail(urlOpenId, { bannerOnFailure: true });
    // openDetail is recreated per render; the effect is keyed on the URL id.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [urlOpenId, closeDetail]);

  const resetWarnFields = () => {
    setWarnCategory('ACCOUNT');
    setWarnMessage('');
    setWarnMessageError(false);
  };

  const updateWarnMessage = (next: string) => {
    setWarnMessage(next);
    if (warnMessageError) setWarnMessageError(false);
  };

  const warnMessageTooLong = () => warnMessage.trim().length > WARN_MESSAGE_MAX;

  const runAction = async (reason: string) => {
    if (!action) return;
    if (!selected) {
      setAction(null);
      return;
    }
    if (detailBusy) return;
    if (action.kind === 'warn' && warnMessageTooLong()) {
      setWarnMessageError(true);
      return;
    }
    setBusy(true);
    setActionError(null);
    const id = selected.user.id;
    try {
      switch (action.kind) {
        case 'suspend':
          await api(`/api/v1/admin/users/${id}/suspend`, {
            method: 'POST',
            body: { reason },
          });
          break;
        case 'unsuspend':
          await api(`/api/v1/admin/users/${id}/unsuspend`, reason ? { method: 'POST', body: { reason } } : { method: 'POST' });
          break;
        case 'revoke':
          await api(`/api/v1/admin/users/${id}/revoke-sessions`, reason ? { method: 'POST', body: { reason } } : { method: 'POST' });
          break;
        case 'warn': {
          const cleanMessage = warnMessage.trim();
          await api(`/api/v1/admin/users/${id}/actions`, {
            method: 'POST',
            body: {
              reason,
              category: warnCategory,
              ...(cleanMessage ? { message: cleanMessage } : {}),
            },
          });
          break;
        }
        case 'role':
          await api(`/api/v1/admin/users/${id}/role`, {
            method: 'PATCH',
            body: { role: action.role, reason },
          });
          break;
      }
      if (action.kind === 'warn' && selectedIdRef.current === id) {
        setNoticeVersion((value) => value + 1);
      }
      if (selectedIdRef.current === id) setAction(null);
      toast.show(t('users.success.action'));
      // Refresh the detail silently so mounted investigation panels (notices,
      // sessions, activity, monitor) keep their loaded state and purpose.
      if (selectedIdRef.current === id) openDetail(id, { silent: true });
      load();
    } catch (err) {
      // The page-top alert renders behind the open drawer scrim, so the
      // failure is shown inside the drawer instead (see below). Refetch the
      // detail as well: the server may have applied part of the action
      // before failing, and the drawer must not stay stale.
      if (selectedIdRef.current === id) {
        openDetail(id, { silent: true });
        setActionError(err);
        setAction(null);
      }
    } finally {
      setBusy(false);
    }
  };

  const runBulk = async (action: UserBulkAction, reason: string) => {
    if (bulkBusy || selectedIds.size === 0) return;
    if (action === 'WARN' && warnMessageTooLong()) {
      setWarnMessageError(true);
      return;
    }
    setBulkBusy(true);
    setBulkError(null);
    const userIds = [...selectedIds];
    const cleanMessage = action === 'WARN' ? warnMessage.trim() : '';
    try {
      const res = await api<UserBulkResult>('/api/v1/admin/users/bulk', {
        method: 'POST',
        body: {
          action,
          userIds,
          ...(reason ? { reason } : {}),
          ...(action === 'WARN'
            ? { category: warnCategory, ...(cleanMessage ? { message: cleanMessage } : {}) }
            : {}),
        },
      });
      if (!isRecord(res) || !Array.isArray(res.results)) {
        throw malformedResponse('bulk moderation result');
      }
      const result = res as unknown as UserBulkResult;
      setBulkResult(result);
      setSelectedIds(new Set());
      setBulkAction(null);
      if (action === 'WARN') setNoticeVersion((value) => value + 1);
      toast.show(t('users.bulk.done', { succeeded: result.succeeded, failed: result.failed }));
      load();
      if (selectedIdRef.current) openDetail(selectedIdRef.current, { silent: true });
    } catch (err) {
      setBulkError(err);
    } finally {
      setBulkBusy(false);
    }
  };

  const toggleDeleted = () => {
    setActionError(null);
    if (showDeleted) {
      setShowDeleted(false);
      return;
    }
    if (deletedBusy) return;
    setDeletedBusy(true);
    latestDeleted(
      api<unknown>('/api/v1/admin/users/deleted?limit=50')
        .then((rows) => expectRecords<UserSummary>(rows, 'deleted users')),
      (rows, err) => {
        setDeletedBusy(false);
        if (rows) {
          setDeleted(rows);
          setShowDeleted(true);
        } else {
          setActionError(err);
        }
      },
    );
  };

  const totalPages = data ? Math.max(1, Math.ceil(data.total / PAGE_SIZE)) : 1;
  // Only ADMIN/MODERATOR can bulk-moderate; non-admins stop at plain USER accounts.
  const selectable = data && canBulk
    ? data.items.filter((u) => !u.deletedAt && canModerateTarget(actorRole, u.role))
    : [];
  const allSelected = selectable.length > 0 && selectable.every((u) => selectedIds.has(u.id));
  const someSelected = selectable.some((u) => selectedIds.has(u.id));
  const toggleSelectAll = () => {
    if (allSelected) setSelectedIds(new Set());
    else setSelectedIds(new Set(selectable.map((u) => u.id)));
  };
  const toggleSelected = (id: string) => {
    setSelectedIds((previous) => {
      const next = new Set(previous);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  };
  const bulkActionEntry = BULK_ACTIONS.find((entry) => entry.action === bulkAction);
  const userName = (id: string) => {
    const found = data?.items.find((u) => u.id === id);
    return found?.displayName || found?.phone || id;
  };

  return (
    <>
      <div className="filters">
        <label className="filter-field">
          <span>{t('common.search')}</span>
          <input
            className="input"
            placeholder={t('common.search')}
            aria-label={t('common.search')}
            maxLength={254}
            value={search}
            onChange={(e) => {
              setSearch(e.target.value);
              dismissDeleted();
            }}
          />
        </label>
        <label className="filter-field">
          <span>{t('users.col.status')}</span>
          <select
            className="select"
            aria-label={t('users.col.status')}
            value={status}
            onChange={(e) => {
              updateUrl({ status: e.target.value, page: '0' });
              dismissDeleted();
            }}
          >
            <option value="">{t('common.all')}</option>
            <option value="active">{t('users.status.active')}</option>
            <option value="suspended">{t('users.status.suspended')}</option>
            <option value="deleted">{t('users.status.deleted')}</option>
          </select>
        </label>
        <label className="filter-field">
          <span>{t('users.col.role')}</span>
          <select
            className="select"
            aria-label={t('users.col.role')}
            value={role}
            onChange={(e) => {
              updateUrl({ role: e.target.value, page: '0' });
              dismissDeleted();
            }}
          >
            <option value="">{t('common.all')}</option>
            {ASSIGNABLE_ROLES.map((value) => (
              <option key={value} value={value}>{labelFromMap(ROLE_KEYS, value, t)}</option>
            ))}
          </select>
        </label>
        <button className="btn ghost" onClick={toggleDeleted} disabled={deletedBusy} aria-pressed={showDeleted}>
          {deletedBusy ? t('common.loading') : t('users.deleted')}
        </button>
      </div>

      {canBulk && selectedIds.size > 0 && (
        <div className="bulk-toolbar" role="group" aria-label={t('users.bulk.toolbar')}>
          <span className="muted meta-copy">
            {t('common.selected', { n: selectedIds.size })}
          </span>
          {BULK_ACTIONS.map((entry) => (
            <button
              key={entry.action}
              type="button"
              className={`btn ${entry.danger ? 'danger' : 'ghost'} sm`}
              disabled={bulkBusy}
              onClick={() => {
                setBulkError(null);
                if (entry.action === 'WARN') resetWarnFields();
                setBulkAction(entry.action);
              }}
            >
              {t(entry.key)}
            </button>
          ))}
        </div>
      )}

      {bulkError !== null && bulkAction === null && (
        <div className="form-error" role="alert">{formatError(bulkError)}</div>
      )}

      {bulkResult && (
        <section className="card bulk-result" aria-label={t('users.bulk.resultTitle')}>
          <div className="action-row">
            <strong>
              {t('users.bulk.summary', {
                succeeded: bulkResult.succeeded,
                failed: bulkResult.failed,
                total: bulkResult.total,
              })}
            </strong>
            <button
              type="button"
              className="btn ghost sm"
              onClick={() => setBulkResult(null)}
            >
              {t('common.close')}
            </button>
          </div>
          {bulkResult.results.length > 0 && (
            <ul className="bulk-result-list">
              {bulkResult.results.map((item) => (
                <li key={item.userId}>
                  <span>{userName(item.userId)}</span>{' '}
                  <code dir="ltr">{item.userId}</code>{' '}
                  <span className={item.success ? 'chip success' : 'chip high'}>
                    {t(item.success ? 'reports.bulk.itemOk' : 'reports.bulk.itemFailed')}
                  </span>
                  {!item.success && (
                    <span className="muted">
                      {' '}
                      {(() => {
                        const codeKey: Record<string, StringKey> = {
                          NOT_FOUND: 'bulk.error.NOT_FOUND',
                          USER_NOT_FOUND: 'bulk.error.USER_NOT_FOUND',
                          VALIDATION_FAILED: 'bulk.error.VALIDATION_FAILED',
                          CONFLICT: 'bulk.error.CONFLICT',
                          FORBIDDEN: 'bulk.error.FORBIDDEN',
                          NOT_ADMIN: 'bulk.error.NOT_ADMIN',
                          LAST_ADMIN: 'bulk.error.LAST_ADMIN',
                        };
                        const label = item.code
                          ? (codeKey[item.code] ? t(codeKey[item.code]) : item.code)
                          : null;
                        return [label, item.message].filter(Boolean).join(' · ');
                      })()}
                    </span>
                  )}
                </li>
              ))}
            </ul>
          )}
        </section>
      )}

      {/* With the drawer open, its scrim covers the page, so the page-top
          alert is only for failures that happen without a drawer. */}
      {actionError !== null && !selected && (
        <div className="form-error" role="alert">
          {formatError(actionError)}
        </div>
      )}

      {showDeleted && deleted ? (
        deleted.length === 0 ? (
          <Empty />
        ) : (
          <div className="table-wrap responsive-cards">
            <table className="users-table">
              <thead>
                <tr>
                  <th scope="col">{t('users.col.user')}</th>
                  <th scope="col">{t('users.col.joined')}</th>
                  <th scope="col">{t('users.col.status')}</th>
                </tr>
              </thead>
              <tbody>
                {deleted.map((u) => (
                  <tr className="plain" key={u.id}>
                    <td data-label={t('users.col.user')}>
                      <div>{u.displayName ?? '—'}</div>
                      <UserContact phone={u.phone} email={u.email} />
                    </td>
                    <td data-label={t('users.col.joined')} className="col-time">{fmtTimeGrouped(u.createdAt)}</td>
                    <td data-label={t('users.col.status')}>
                      <Chip tone="low">{t('users.status.deleted')}</Chip>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )
      ) : failed ? (
        <ErrorBlock onRetry={load} error={loadError} retrying={refreshing} />
      ) : !data ? (
        <Loading />
      ) : data.items.length === 0 ? (
        <Empty
          title={!(search || status || role) ? t('users.empty.title') : undefined}
          hint={search || status || role ? t('common.empty.filtered') : t('users.empty.hint')}
          onClearFilters={
            search || status || role
              ? () => {
                  searchDraft.reset('');
                  updateUrl({ q: '', status: '', role: '', page: '0' }, { replace: true });
                }
              : undefined
          }
        />
      ) : (
        <>
          <div className={`table-wrap responsive-cards${canBulk ? ' select-cards' : ''}`} aria-busy={refreshing || undefined}>
            <table className="users-table">
              <thead>
                <tr>
                  {canBulk && (
                    <th scope="col" className="col-select">
                      <SelectAllCheckbox
                        checked={allSelected}
                        indeterminate={someSelected && !allSelected}
                        onChange={toggleSelectAll}
                        label={t('common.selectAll')}
                        disabled={selectable.length === 0}
                      />
                    </th>
                  )}
                  <th scope="col">{t('users.col.user')}</th>
                  <th scope="col" className="col-lo">{t('users.col.role')}</th>
                  <th scope="col">{t('users.col.status')}</th>
                  <th scope="col" className="col-lo">{t('users.col.joined')}</th>
                  <th scope="col" className="col-lo">{t('users.col.lastSeen')}</th>
                </tr>
              </thead>
              <tbody>
                {data.items.map((u) => (
                  <tr
                    key={u.id}
                    tabIndex={0}
                    aria-busy={detailBusy === u.id || undefined}
                    className={detailBusy === u.id ? 'row-loading' : undefined}
                    onClick={() => openDetail(u.id, { syncUrl: true })}
                    onKeyDown={(e) => {
                      if (e.target !== e.currentTarget) return;
                      if (e.key !== 'Enter' && e.key !== ' ') return;
                      e.preventDefault();
                      openDetail(u.id, { syncUrl: true });
                    }}
                  >
                    {canBulk && (
                      <td className="col-select" onClick={(e) => e.stopPropagation()}>
                        <label className="check-hit">
                          <input
                            type="checkbox"
                            className="checkbox"
                            aria-label={`${t('common.select')} ${u.id}`}
                            disabled={Boolean(u.deletedAt) || !canModerateTarget(actorRole, u.role)}
                            checked={selectedIds.has(u.id)}
                            onChange={() => toggleSelected(u.id)}
                          />
                          <span>{t('common.select')}</span>
                        </label>
                      </td>
                    )}
                    <td data-label={t('users.col.user')} className="col-user">
                      <div>
                        <div>{u.displayName ?? '—'}</div>
                        <UserContact phone={u.phone} email={u.email} />
                      </div>
                      {detailBusy === u.id && (
                        <div className="muted meta-copy">
                          {t('common.loading')}
                        </div>
                      )}
                      {detailFailed === u.id && (
                        <div className="form-error" role="alert">
                          {formatError(detailError)}
                        </div>
                      )}
                    </td>
                    <td data-label={t('users.col.role')}>
                      <Chip>{labelFromMap(ROLE_KEYS, u.role, t)}</Chip>
                    </td>
                    <td data-label={t('users.col.status')}>
                      <Chip
                        tone={
                          u.deletedAt ? 'low' : u.suspendedAt ? 'high' : 'success'
                        }
                      >
                        {t(statusOf(u))}
                      </Chip>
                    </td>
                    <td data-label={t('users.col.joined')} className="col-joined">{fmtTimeGrouped(u.createdAt)}</td>
                    <td data-label={t('users.col.lastSeen')} className="col-seen">{fmtTimeGrouped(u.lastSeenAt)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <Pager page={effectivePage} totalPages={totalPages} onPage={setPage} />
        </>
      )}

      {selected && (
        <Drawer
          key={selected.user.id}
          title={selected.user.displayName ?? selected.user.phone ?? selected.user.email ?? selected.user.id}
          sub={selected.user.id}
          onClose={() => closeDetail(true)}
        >
          {actionError !== null && (
            <div className="form-error" role="alert">
              {formatError(actionError)}
            </div>
          )}
          {detailBusy && <Loading />}
          {(() => {
            if (detailBusy || selected.user.deletedAt) return null;
            if (me && selected.user.id === me.userId) return null;
            const knownSession = me !== null;
            const canOperateTarget = knownSession
              ? canOperate(actorRole) && (isAdminRole(actorRole) || selected.user.role === 'USER')
              : selected.user.role === 'USER';
            const canRevokeTarget = knownSession
              ? canRevokeSessionsFor(actorRole, selected.user.role)
              : selected.user.role === 'USER';
            const canChangeRoleTarget = isAdmin;
            if (!canOperateTarget && !canRevokeTarget && !canChangeRoleTarget) return null;
            return (
              <div className="action-row">
                {canOperateTarget && (
                  !selected.user.suspendedAt ? (
                    <button
                      className="btn danger sm"
                      onClick={() => setAction({ kind: 'suspend' })}
                    >
                      {t('users.action.suspend')}
                    </button>
                  ) : (
                    <button
                      className="btn primary sm"
                      onClick={() => setAction({ kind: 'unsuspend' })}
                    >
                      {t('users.action.unsuspend')}
                    </button>
                  )
                )}
                {canRevokeTarget && (
                  <button
                    className="btn ghost sm"
                    onClick={() => setAction({ kind: 'revoke' })}
                  >
                    {t('users.action.revoke')}
                  </button>
                )}
                {canChangeRoleTarget && (
                  <select
                    className="select sm"
                    style={{ width: 'auto' }}
                    aria-label={t('users.action.role')}
                    value=""
                    onChange={(e) => {
                      if (e.target.value) setAction({ kind: 'role', role: e.target.value });
                      e.target.value = '';
                    }}
                  >
                    <option value="">{t('users.action.role')}</option>
                    {ASSIGNABLE_ROLES
                      .filter((r) => r !== selected.user.role)
                      .map((r) => (
                        <option key={r} value={r}>{labelFromMap(ROLE_KEYS, r, t)}</option>
                      ))}
                  </select>
                )}
                {canOperateTarget && (
                  <button
                    className="btn ghost sm"
                    onClick={() => {
                      resetWarnFields();
                      setAction({ kind: 'warn' });
                    }}
                  >
                    {t('users.action.warn')}
                  </button>
                )}
              </div>
            );
          })()}
          <section>
            <h3>{t('users.col.status')}</h3>
            <div>
              <Chip tone={selected.user.deletedAt ? 'low' : selected.user.suspendedAt ? 'high' : 'success'}>
                {t(statusOf(selected.user))}
              </Chip>{' '}
              <Chip>{labelFromMap(ROLE_KEYS, selected.user.role, t)}</Chip>
            </div>
            {selected.user.suspendedReason && (
              <div className="snippet">{selected.user.suspendedReason}</div>
            )}
          </section>
          {!detailBusy && (
            <UserNotices
              key={'notices-' + selected.user.id}
              userId={selected.user.id}
              refreshToken={noticeVersion}
            />
          )}
          {!detailBusy && isAdmin && (
            <>
              <UserDataTools key={'data-tools-' + selected.user.id} userId={selected.user.id} />
              {!selected.user.deletedAt && (
                <>
                  <LoginHistory
                    key={selected.user.id}
                    userId={selected.user.id}
                    onOpen={(id) => openDetail(id, { syncUrl: true, bannerOnFailure: true })}
                  />
                  <UserSessions
                    key={'sessions-' + selected.user.id}
                    userId={selected.user.id}
                    onChanged={() => openDetail(selected.user.id, { silent: true })}
                    onToast={toast.show}
                  />
                  <MessageMonitor key={'messages-' + selected.user.id} userId={selected.user.id} />
                </>
              )}
              <UserActivityHistory key={'activity-' + selected.user.id} userId={selected.user.id} />
              {!selected.user.deletedAt && (
                <>
                  <UserE2eeDevices
                    key={'e2ee-' + selected.user.id}
                    userId={selected.user.id}
                    onChanged={() => openDetail(selected.user.id, { silent: true })}
                    onToast={toast.show}
                  />
                  <UserPushDevices
                    key={'push-devices-' + selected.user.id}
                    userId={selected.user.id}
                    onChanged={() => openDetail(selected.user.id, { silent: true })}
                    onToast={toast.show}
                  />
                </>
              )}
            </>
          )}
          <section>
            <h3>{t('users.col.user')}</h3>
            <table>
              <tbody>
                <tr className="plain">
                  <td className="muted">{t('users.detail.sessions')}</td>
                  <td>{fmtNum(selected.sessionCount)}</td>
                </tr>
                <tr className="plain">
                  <td className="muted">{t('users.detail.devices')}</td>
                  <td>{fmtNum(selected.deviceCount)}</td>
                </tr>
                {selected.e2eeDeviceCount !== undefined && (
                  <tr className="plain">
                    <td className="muted">{t('users.detail.e2eeDevices')}</td>
                    <td>{fmtNum(selected.e2eeDeviceCount)}</td>
                  </tr>
                )}
                <tr className="plain">
                  <td className="muted">{t('users.detail.conversations')}</td>
                  <td>{fmtNum(selected.conversationCount)}</td>
                </tr>
                <tr className="plain">
                  <td className="muted">{t('users.detail.alerts')}</td>
                  <td>{fmtNum(selected.alertCount)}</td>
                </tr>
                <tr className="plain">
                  <td className="muted">{t('users.detail.phone')}</td>
                  <td className="mono">{selected.user.phone ?? '—'}</td>
                </tr>
                <tr className="plain">
                  <td className="muted">{t('users.detail.email')}</td>
                  <td style={{ overflowWrap: 'anywhere' }}>{selected.user.email ?? '—'}</td>
                </tr>
                {/* Joined/Last seen are dropped from the table on narrow
                    screens; the drawer must still carry them. */}
                <tr className="plain">
                  <td className="muted">{t('users.col.joined')}</td>
                  <td>{fmtTime(selected.user.createdAt)}</td>
                </tr>
                <tr className="plain">
                  <td className="muted">{t('users.col.lastSeen')}</td>
                  <td>{fmtTime(selected.user.lastSeenAt)}</td>
                </tr>
              </tbody>
            </table>
          </section>
        </Drawer>
      )}

      <Toast message={toast.message} />
      {bulkAction && bulkActionEntry && (
        <ConfirmDialog
          title={t(bulkActionEntry.key)}
          requireReason={bulkAction === 'SUSPEND' || bulkAction === 'WARN'}
          allowReason={bulkAction !== 'SUSPEND' && bulkAction !== 'WARN'}
          reasonHint={bulkAction === 'WARN' ? t('users.warn.reasonHint') : undefined}
          maxReasonLength={500}
          confirmDanger={bulkAction === 'SUSPEND' || bulkAction === 'REVOKE_SESSIONS'}
          busy={bulkBusy}
          onConfirm={(reason) => void runBulk(bulkAction, reason)}
          onCancel={() => {
            setBulkError(null);
            setBulkAction(null);
          }}
        >
          <p className="muted meta-copy">{t('common.selected', { n: selectedIds.size })}</p>
          {bulkAction === 'WARN' && (
            <WarnFields
              category={warnCategory}
              onCategory={setWarnCategory}
              message={warnMessage}
              onMessage={updateWarnMessage}
              messageError={warnMessageError}
              disabled={bulkBusy}
            />
          )}
          {bulkError !== null && (
            <div className="form-error" role="alert">{formatError(bulkError)}</div>
          )}
        </ConfirmDialog>
      )}
      {action && (
        <ConfirmDialog
          title={
            action.kind === 'suspend'
              ? t('users.action.suspend')
              : action.kind === 'unsuspend'
                ? t('users.action.unsuspend')
                : action.kind === 'revoke'
                  ? t('users.action.revoke')
                  : action.kind === 'warn'
                    ? t('users.action.warn')
                    : t('users.action.role.to', { role: labelFromMap(ROLE_KEYS, action.role, t) })
          }
          requireReason={action.kind !== 'revoke' && action.kind !== 'unsuspend'}
          allowReason={action.kind === 'revoke' || action.kind === 'unsuspend'}
          reasonHint={action.kind === 'warn' ? t('users.warn.reasonHint') : undefined}
          maxReasonLength={500}
          confirmDanger={
            action.kind === 'suspend' ||
            action.kind === 'revoke' ||
            (action.kind === 'role'
              && (action.role === 'ADMIN' || selected?.user.role === 'ADMIN'))
          }
          busy={busy}
          onConfirm={(reason) => void runAction(reason)}
          onCancel={() => setAction(null)}
        >
          {selected && (
            <p className="muted meta-copy">
              {selected.user.displayName ?? selected.user.phone ?? selected.user.email ?? selected.user.id}
              {selected.user.displayName && (selected.user.phone || selected.user.email)
                ? ` · ${[selected.user.phone, selected.user.email].filter(Boolean).join(' · ')}`
                : ''}
            </p>
          )}
          {action.kind === 'warn' && (
            <WarnFields
              category={warnCategory}
              onCategory={setWarnCategory}
              message={warnMessage}
              onMessage={updateWarnMessage}
              messageError={warnMessageError}
              disabled={busy}
            />
          )}
        </ConfirmDialog>
      )}
    </>
  );
}
