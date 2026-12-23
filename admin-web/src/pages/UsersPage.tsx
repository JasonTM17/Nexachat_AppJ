import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import {
  api,
  type Page,
  type UserDetail,
  type UserSummary,
} from '../api';
import { ROLE_KEYS, labelFromMap, useI18n, type StringKey } from '../i18n';
import MessageMonitor from '../components/MessageMonitor';
import LoginHistory from '../components/LoginHistory';
import UserActivityHistory from '../components/UserActivityHistory';
import UserE2eeDevices from '../components/UserE2eeDevices';
import UserNotices from '../components/UserNotices';
import UserSessions from '../components/UserSessions';
import { useSession } from '../auth';
import { useDebouncedValue, useLatestRequest } from '../lib/async';
import { expectPage, expectRecords, isRecord, malformedResponse } from '../lib/shape';
import {
  Chip,
  ConfirmDialog,
  Drawer,
  Empty,
  ErrorBlock,
  Loading,
  Pager,
  Toast,
  fmtNum,
  fmtTime,
  useApiErrorMessage,
  useToast,
} from '../components/ui';

const PAGE_SIZE = 25;

type Action =
  | { kind: 'suspend' }
  | { kind: 'unsuspend' }
  | { kind: 'revoke' }
  | { kind: 'warn' }
  | { kind: 'role'; role: string };

function statusOf(u: UserSummary): StringKey {
  if (u.deletedAt) return 'users.status.deleted';
  if (u.suspendedAt) return 'users.status.suspended';
  return 'users.status.active';
}

function normalizeUserDetail(value: unknown): UserDetail {
  if (!isRecord(value) || !isRecord(value.user)) throw malformedResponse('user detail');
  return value as unknown as UserDetail;
}

export default function UsersPage() {
  const { t } = useI18n();
  const { isAdmin, me } = useSession();
  const [search, setSearch] = useState('');
  const [status, setStatus] = useState('');
  const [role, setRole] = useState('');
  const [data, setData] = useState<Page<UserSummary> | null>(null);
  const [failed, setFailed] = useState(false);
  const [selected, setSelected] = useState<UserDetail | null>(null);
  const [action, setAction] = useState<Action | null>(null);
  const [busy, setBusy] = useState(false);
  const [showDeleted, setShowDeleted] = useState(false);
  const [deleted, setDeleted] = useState<UserSummary[] | null>(null);
  const [deletedBusy, setDeletedBusy] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const [actionError, setActionError] = useState<unknown>(null);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [detailBusy, setDetailBusy] = useState<string | null>(null);
  const [detailFailed, setDetailFailed] = useState<string | null>(null);
  const [detailError, setDetailError] = useState<unknown>(null);
  const searchInput = useDebouncedValue(search, 300);
  const latest = useLatestRequest();
  const latestDetail = useLatestRequest();
  const latestDeleted = useLatestRequest();
  const selectedIdRef = useRef<string | null>(null);
  selectedIdRef.current = selected?.user.id ?? null;
  const formatError = useApiErrorMessage();
  const toast = useToast();

  const filterKey = `${searchInput}\0${status}\0${role}`;
  const [pagination, setPagination] = useState(() => ({ key: filterKey, page: 0 }));
  const effectivePage = pagination.key === filterKey ? pagination.page : 0;
  const setPage = useCallback(
    (nextPage: number) => setPagination({ key: filterKey, page: nextPage }),
    [filterKey],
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
          setPage(Math.max(0, Math.ceil(res.total / PAGE_SIZE) - 1));
        }
      },
    );
  }, [params, effectivePage, latest, setPage]);

  useEffect(() => {
    load();
  }, [load]);

  // The clicked row carries its own busy/error feedback: a failure here must
  // not surface only in a banner above the (possibly scrolled-away) table,
  // where the click would read as dead. `latestDetail` drops responses for
  // anything but the newest click.
  const openDetail = (id: string, bannerOnFailure = false, silent = false) => {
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
          if (!silent) setAction(null);
          setSelected(res);
        } else if (selectedIdRef.current || bannerOnFailure) {
          setActionError(err);
        } else {
          setDetailError(err);
          setDetailFailed(id);
        }
      },
    );
  };

  // Reports and alert queues deep-link here with ?userId=<uuid>. Open the
  // drawer once per id so a failed lookup surfaces as a banner while a closing
  // drawer does not immediately reopen.
  const [searchParams] = useSearchParams();
  const deepUserId = searchParams.get('userId');
  const deepLinkOpenedRef = useRef<string | null>(null);
  useEffect(() => {
    if (!deepUserId || !/^[0-9a-fA-F-]{36}$/.test(deepUserId)) return;
    if (deepLinkOpenedRef.current === deepUserId || selectedIdRef.current === deepUserId) return;
    deepLinkOpenedRef.current = deepUserId;
    openDetail(deepUserId, true);
    // openDetail is recreated per render; the effect is keyed on the URL id.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [deepUserId]);

  const runAction = async (reason: string) => {
    if (!selected || !action || detailBusy) return;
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
        case 'warn':
          await api(`/api/v1/admin/users/${id}/actions`, {
            method: 'POST',
            body: { reason },
          });
          break;
        case 'role':
          await api(`/api/v1/admin/users/${id}/role`, {
            method: 'PATCH',
            body: { role: action.role, reason },
          });
          break;
      }
      setAction(null);
      toast.show(t('users.success.action'));
      // Refresh the detail silently so mounted investigation panels (notices,
      // sessions, activity, monitor) keep their loaded state and purpose.
      openDetail(id, false, true);
      load();
    } catch (err) {
      // The page-top alert renders behind the open drawer scrim, so the
      // failure is shown inside the drawer instead (see below). Refetch the
      // detail as well: the server may have applied part of the action
      // before failing, and the drawer must not stay stale.
      openDetail(id, false, true);
      setActionError(err);
      setAction(null);
    } finally {
      setBusy(false);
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
              setShowDeleted(false);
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
              setStatus(e.target.value);
              setPage(0);
              setShowDeleted(false);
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
              setRole(e.target.value);
              setPage(0);
              setShowDeleted(false);
            }}
          >
            <option value="">{t('common.all')}</option>
            <option value="USER">{labelFromMap(ROLE_KEYS, 'USER', t)}</option>
            <option value="MODERATOR">{labelFromMap(ROLE_KEYS, 'MODERATOR', t)}</option>
            <option value="ADMIN">{labelFromMap(ROLE_KEYS, 'ADMIN', t)}</option>
          </select>
        </label>
        <button className="btn ghost" onClick={toggleDeleted} disabled={deletedBusy} aria-pressed={showDeleted}>
          {deletedBusy ? t('common.loading') : t('users.deleted')}
        </button>
      </div>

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
            <table>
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
                      <div className="muted mono">{u.phone ?? '—'}</div>
                    </td>
                    <td data-label={t('users.col.joined')} className="col-time">{fmtTime(u.createdAt)}</td>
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
                  setSearch('');
                  setStatus('');
                  setRole('');
                  setPage(0);
                }
              : undefined
          }
        />
      ) : (
        <>
          <div className="table-wrap responsive-cards" aria-busy={refreshing || undefined}>
            <table>
              <thead>
                <tr>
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
                    onClick={() => openDetail(u.id)}
                    onKeyDown={(e) => {
                      if (e.target !== e.currentTarget) return;
                      if (e.key !== 'Enter' && e.key !== ' ') return;
                      e.preventDefault();
                      openDetail(u.id);
                    }}
                  >
                    <td data-label={t('users.col.user')}>
                      <div>
                        <div>{u.displayName ?? '—'}</div>
                        <div className="muted mono">{u.phone ?? '—'}</div>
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
                    <td data-label={t('users.col.joined')}>{fmtTime(u.createdAt)}</td>
                    <td data-label={t('users.col.lastSeen')}>{fmtTime(u.lastSeenAt)}</td>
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
          title={selected.user.displayName ?? selected.user.phone ?? selected.user.id}
          sub={selected.user.id}
          onClose={() => {
            // Cancel any in-flight detail fetch so a late response cannot
            // reopen the drawer the user just dismissed; the row's busy and
            // error markers belong to the dismissed view too.
            latestDetail.cancel();
            setActionError(null);
            setDetailBusy(null);
            setDetailFailed(null);
            setSelected(null);
          }}
        >
          {actionError !== null && (
            <div className="form-error" role="alert">
              {formatError(actionError)}
            </div>
          )}
          {detailBusy && <Loading />}
          {!detailBusy && !selected.user.deletedAt &&
            (!me || selected.user.id !== me.userId) &&
            (isAdmin || selected.user.role === 'USER') && (
            <div className="action-row">
              {!selected.user.suspendedAt ? (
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
              )}
              <button
                className="btn ghost sm"
                onClick={() => setAction({ kind: 'revoke' })}
              >
                {t('users.action.revoke')}
              </button>
              {isAdmin && (
                <>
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
                    {['USER', 'MODERATOR', 'ADMIN']
                      .filter((r) => r !== selected.user.role)
                      .map((r) => (
                        <option key={r} value={r}>{labelFromMap(ROLE_KEYS, r, t)}</option>
                      ))}
                  </select>
                </>
              )}
              <button
                className="btn ghost sm"
                onClick={() => setAction({ kind: 'warn' })}
              >
                {t('users.action.warn')}
              </button>
            </div>
          )}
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
            <UserNotices key={'notices-' + selected.user.id} userId={selected.user.id} />
          )}
          {!detailBusy && isAdmin && (
            <>
              {!selected.user.deletedAt && (
                <>
                  <LoginHistory key={selected.user.id} userId={selected.user.id} onOpen={openDetail} />
                  <UserSessions
                    key={'sessions-' + selected.user.id}
                    userId={selected.user.id}
                    onChanged={() => openDetail(selected.user.id, false, true)}
                  />
                  <MessageMonitor key={'messages-' + selected.user.id} userId={selected.user.id} />
                </>
              )}
              <UserActivityHistory key={'activity-' + selected.user.id} userId={selected.user.id} />
              {!selected.user.deletedAt && (
                <UserE2eeDevices
                  key={'e2ee-' + selected.user.id}
                  userId={selected.user.id}
                  onChanged={() => openDetail(selected.user.id, false, true)}
                />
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
              {selected.user.displayName ?? selected.user.phone ?? selected.user.id}
              {selected.user.phone && selected.user.displayName ? ` · ${selected.user.phone}` : ''}
            </p>
          )}
        </ConfirmDialog>
      )}
    </>
  );
}
