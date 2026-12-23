import { useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import {
  api,
  ApiException,
  e2eeConversationsPath,
  e2eeDevicesPath,
  type E2eeAdminSnapshot,
  type E2eeConversationState,
  type E2eeConversationSummary,
  type E2eeDeviceRosterEntry,
  type E2eeDeviceStatus,
  type Page,
} from '../api';
import { useSession } from '../auth';
import { useI18n } from '../i18n';
import { expectPage } from '../lib/shape';
import {
  enumParam,
  pageParam,
  textParam,
  useUrlDraft,
  useUrlState,
} from '../lib/url-state';
import {
  Chip,
  ConfirmDialog,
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

type TriState = 'inherit' | 'on' | 'off';

const PAGE_SIZE = 25;
const SEARCH_DEBOUNCE_MS = 300;
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function toTriState(val: boolean | null): TriState {
  if (val === true) return 'on';
  if (val === false) return 'off';
  return 'inherit';
}

function fromTriState(val: TriState): boolean | null {
  if (val === 'on') return true;
  if (val === 'off') return false;
  return null;
}

function emptyPage<T>(): Page<T> {
  return { items: [], page: 0, size: PAGE_SIZE, total: 0, hasMore: false };
}

const E2EE_URL_PARAMS = {
  convState: enumParam(['ENABLED', 'DISABLED', 'ALL'] as const, 'ENABLED'),
  convVersion: enumParam(['', '1', '2'] as const, ''),
  convQ: textParam('', 100),
  convPage: pageParam(),
  devStatus: enumParam(['ACTIVE', 'REVOKED', 'ALL'] as const, 'ACTIVE'),
  devV2: enumParam(['', 'true', 'false'] as const, ''),
  devUser: textParam('', 36),
  devPage: pageParam(),
};

export default function E2eePage() {
  const { t } = useI18n();
  const { isAdmin, loading: sessionLoading } = useSession();
  const formatError = useApiErrorMessage();
  const toast = useToast();

  const [snapshot, setSnapshot] = useState<E2eeAdminSnapshot | null>(null);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [refreshing, setRefreshing] = useState(false);
  const [conflict, setConflict] = useState(false);
  const [actionError, setActionError] = useState<unknown>(null);

  const [activationMode, setActivationMode] = useState<TriState>('inherit');
  const [settingsUiMode, setSettingsUiMode] = useState<TriState>('inherit');
  const [requireV2, setRequireV2] = useState(false);
  const [maxActiveDevices, setMaxActiveDevices] = useState('10');

  const [url, updateUrl] = useUrlState(E2EE_URL_PARAMS);
  const convState = url.convState as E2eeConversationState;
  const convVersion = url.convVersion as '' | '1' | '2';
  const convPage = Number(url.convPage);
  const deviceStatus = url.devStatus as E2eeDeviceStatus;
  const deviceV2 = url.devV2 as '' | 'true' | 'false';
  const devicePage = Number(url.devPage);
  const commitConvSearch = useCallback(
    (value: string) => updateUrl({ convQ: value, convPage: '0' }, { replace: true }),
    [updateUrl],
  );
  const commitDeviceUser = useCallback(
    (value: string) => updateUrl({ devUser: value, devPage: '0' }, { replace: true }),
    [updateUrl],
  );
  const convSearchDraft = useUrlDraft(url.convQ, commitConvSearch, SEARCH_DEBOUNCE_MS);
  const deviceUserDraft = useUrlDraft(url.devUser, commitDeviceUser, SEARCH_DEBOUNCE_MS);
  const convSearch = convSearchDraft.value;
  const setConvSearch = convSearchDraft.setValue;
  const deviceUserId = deviceUserDraft.value;
  const setDeviceUserId = deviceUserDraft.setValue;
  const debouncedConvSearch = url.convQ.trim();
  const debouncedDeviceUserId = url.devUser.trim();
  const deviceUserIdInvalid = debouncedDeviceUserId !== '' && !UUID_RE.test(debouncedDeviceUserId);

  const setConvPage = useCallback(
    (page: number) => updateUrl({ convPage: String(Math.max(0, page)) }),
    [updateUrl],
  );
  const setDevicePage = useCallback(
    (page: number) => updateUrl({ devPage: String(Math.max(0, page)) }),
    [updateUrl],
  );

  const [conversations, setConversations] = useState<Page<E2eeConversationSummary> | null>(null);
  const [convLoading, setConvLoading] = useState(false);
  const [convError, setConvError] = useState<unknown>(null);

  const [devices, setDevices] = useState<Page<E2eeDeviceRosterEntry> | null>(null);
  const [deviceLoading, setDeviceLoading] = useState(false);
  const [deviceError, setDeviceError] = useState<unknown>(null);

  const [confirmSave, setConfirmSave] = useState(false);
  const [disableTarget, setDisableTarget] = useState<E2eeConversationSummary | null>(null);
  const [busy, setBusy] = useState(false);

  const refreshRequest = useRef(0);
  const convRequest = useRef(0);
  const deviceRequest = useRef(0);
  const conflictBaseline = useRef<E2eeAdminSnapshot['settings'] | null>(null);
  const snapshotRef = useRef<E2eeAdminSnapshot | null>(null);
  const loadedConvPage = useRef(0);
  const loadedDevicePage = useRef(0);

  const adoptSettings = useCallback((next: E2eeAdminSnapshot) => {
    snapshotRef.current = next;
    setSnapshot(next);
    setActivationMode(toTriState(next.settings.activationOverride));
    setSettingsUiMode(toTriState(next.settings.settingsUiOverride));
    setRequireV2(next.settings.requireV2);
    setMaxActiveDevices(String(next.settings.maxActiveDevices));
  }, []);

  const loadSnapshot = useCallback(() => {
    const req = ++refreshRequest.current;
    // Merge against the pre-mutation baseline when a conflict reload requested
    // it, otherwise against the last rendered server snapshot: Refresh must
    // never silently discard unsaved policy edits (same rule as SocialPage).
    const before = conflictBaseline.current || snapshotRef.current?.settings || null;
    setLoadError(null);
    setRefreshing(true);
    api<E2eeAdminSnapshot>('/api/v1/admin/e2ee')
      .then((next) => {
        if (req !== refreshRequest.current) return;
        if (!before) {
          adoptSettings(next);
          return;
        }
        setSnapshot(next);
        snapshotRef.current = next;
        const beforeActivation = toTriState(before.activationOverride);
        const beforeUi = toTriState(before.settingsUiOverride);
        const beforeMax = String(before.maxActiveDevices);
        setActivationMode((cur) => cur === beforeActivation ? toTriState(next.settings.activationOverride) : cur);
        setSettingsUiMode((cur) => cur === beforeUi ? toTriState(next.settings.settingsUiOverride) : cur);
        setRequireV2((cur) => cur === before.requireV2 ? next.settings.requireV2 : cur);
        setMaxActiveDevices((cur) => cur === beforeMax ? String(next.settings.maxActiveDevices) : cur);
        conflictBaseline.current = null;
      })
      .catch((err) => {
        if (req === refreshRequest.current) setLoadError(err ?? true);
      })
      .finally(() => {
        if (req === refreshRequest.current) setRefreshing(false);
      });
  }, [adoptSettings]);

  const loadConversations = useCallback((page: number) => {
    const req = ++convRequest.current;
    setConvLoading(true);
    setConvError(null);
    const version = convVersion === '' ? undefined : (Number(convVersion) as 1 | 2);
    api<unknown>(e2eeConversationsPath({
      page,
      size: PAGE_SIZE,
      state: convState,
      version,
      q: debouncedConvSearch || undefined,
    }))
      .then((res) => expectPage<E2eeConversationSummary>(res, 'e2ee conversations'))
      .then((data) => {
        if (req !== convRequest.current) return;
        setConversations(data);
        loadedConvPage.current = page;
        if (data.items.length === 0 && page > 0) {
          const lastPage = Math.max(0, Math.ceil(data.total / PAGE_SIZE) - 1);
          loadedConvPage.current = lastPage;
          updateUrl({ convPage: String(lastPage) }, { replace: true });
        }
      })
      .catch((err) => {
        if (req !== convRequest.current) return;
        setConvError(err ?? true);
        // A failed page turn must not leave the pager requesting the same
        // failed page forever ("Next" would become a no-op). Snap back to the
        // page whose rows are still on screen.
        if (page !== loadedConvPage.current) {
          updateUrl({ convPage: String(loadedConvPage.current) }, { replace: true });
        }
      })
      .finally(() => {
        if (req === convRequest.current) setConvLoading(false);
      });
  }, [convState, convVersion, debouncedConvSearch, updateUrl]);

  const loadDevices = useCallback((page: number) => {
    const req = ++deviceRequest.current;
    if (deviceUserIdInvalid) {
      setDeviceLoading(false);
      setDeviceError(null);
      loadedDevicePage.current = 0;
      setDevices(emptyPage<E2eeDeviceRosterEntry>());
      return;
    }
    setDeviceLoading(true);
    setDeviceError(null);
    const supportsV2 = deviceV2 === '' ? undefined : deviceV2 === 'true';
    api<unknown>(e2eeDevicesPath({
      page,
      size: PAGE_SIZE,
      status: deviceStatus,
      supportsV2,
      userId: debouncedDeviceUserId || undefined,
    }))
      .then((res) => expectPage<E2eeDeviceRosterEntry>(res, 'e2ee devices'))
      .then((data) => {
        if (req !== deviceRequest.current) return;
        setDevices(data);
        loadedDevicePage.current = page;
        if (data.items.length === 0 && page > 0) {
          const lastPage = Math.max(0, Math.ceil(data.total / PAGE_SIZE) - 1);
          loadedDevicePage.current = lastPage;
          updateUrl({ devPage: String(lastPage) }, { replace: true });
        }
      })
      .catch((err) => {
        if (req !== deviceRequest.current) return;
        setDeviceError(err ?? true);
        if (page !== loadedDevicePage.current) {
          updateUrl({ devPage: String(loadedDevicePage.current) }, { replace: true });
        }
      })
      .finally(() => {
        if (req === deviceRequest.current) setDeviceLoading(false);
      });
  }, [deviceStatus, deviceV2, debouncedDeviceUserId, deviceUserIdInvalid, updateUrl]);

  useEffect(() => {
    conflictBaseline.current = null;
    snapshotRef.current = null;
    loadedConvPage.current = 0;
    loadedDevicePage.current = 0;
    if (!sessionLoading && isAdmin) {
      loadSnapshot();
    }
    return () => {
      refreshRequest.current += 1;
    };
  }, [sessionLoading, isAdmin, loadSnapshot]);

  useEffect(() => {
    if (!sessionLoading && isAdmin) {
      loadConversations(convPage);
    }
    return () => {
      convRequest.current += 1;
    };
  }, [sessionLoading, isAdmin, convPage, loadConversations]);

  useEffect(() => {
    if (!sessionLoading && isAdmin) {
      loadDevices(devicePage);
    }
    return () => {
      deviceRequest.current += 1;
    };
  }, [sessionLoading, isAdmin, devicePage, loadDevices]);

  if (sessionLoading) return <Loading />;
  if (!isAdmin) {
    return (
      <div className="empty" role="status">
        <div className="state-icon" aria-hidden="true">!</div>
        <p className="state-title">{t('e2ee.adminOnly.title')}</p>
        <p className="state-hint">{t('e2ee.adminOnly.hint')}</p>
      </div>
    );
  }
  if (loadError !== null && !snapshot) return <ErrorBlock onRetry={loadSnapshot} error={loadError} />;
  if (!snapshot) return <Loading />;

  const parsedMax = Number(maxActiveDevices);
  const maxValid = Number.isInteger(parsedMax) && parsedMax >= 1 && parsedMax <= 20;
  const s = snapshot.settings;
  const o = snapshot.overview;
  // Older API snapshots predate overCapUsers; treat the missing field as zero
  // instead of crashing fmtNum(undefined) on a cached/stale bundle.
  const overCapUsers = o.overCapUsers ?? 0;
  const v2Share = o.activeDevices > 0 ? Math.round((o.v2CapableDevices / o.activeDevices) * 100) : 0;
  const dirty = activationMode !== toTriState(s.activationOverride)
    || settingsUiMode !== toTriState(s.settingsUiOverride)
    || requireV2 !== s.requireV2
    || parsedMax !== s.maxActiveDevices;
  const controlsBusy = refreshing || busy;

  const activationLabel = (mode: TriState) =>
    mode === 'on'
      ? t('e2ee.policy.activation.on')
      : mode === 'off'
        ? t('e2ee.policy.activation.off')
        : t('e2ee.policy.activation.inherit');

  const uiLabel = (mode: TriState) =>
    mode === 'on'
      ? t('e2ee.policy.settingsUi.show')
      : mode === 'off'
        ? t('e2ee.policy.settingsUi.hide')
        : t('e2ee.policy.settingsUi.inherit');

  const savePolicy = async (reason: string) => {
    if (!maxValid) return;
    setBusy(true);
    setActionError(null);
    const before = s;
    try {
      const updated = await api<E2eeAdminSnapshot>('/api/v1/admin/e2ee/settings', {
        method: 'PATCH',
        body: {
          expectedRevision: s.revision,
          activationEnabled: fromTriState(activationMode),
          requireV2,
          settingsUiEnabled: fromTriState(settingsUiMode),
          maxActiveDevices: parsedMax,
          reason,
        },
      });
      adoptSettings(updated);
      setConflict(false);
      setConfirmSave(false);
      toast.show(t('e2ee.policy.saved'));
    } catch (err) {
      setConfirmSave(false);
      if (err instanceof ApiException && err.code === 'E2EE_SETTINGS_CONFLICT') {
        conflictBaseline.current = before;
        setConflict(true);
        loadSnapshot();
      } else {
        setActionError(err);
      }
    } finally {
      setBusy(false);
    }
  };

  const disableConversation = async (reason: string) => {
    if (!disableTarget) return;
    setBusy(true);
    setActionError(null);
    try {
      await api(`/api/v1/admin/e2ee/conversations/${encodeURIComponent(disableTarget.conversationId)}/disable`, {
        method: 'POST',
        body: { reason },
      });
      setDisableTarget(null);
      toast.show(t('e2ee.conversations.disabled'));
      loadSnapshot();
      loadConversations(convPage);
    } catch (err) {
      setActionError(err);
      setDisableTarget(null);
    } finally {
      setBusy(false);
    }
  };

  const totalPages = conversations ? Math.max(1, Math.ceil(conversations.total / PAGE_SIZE)) : 1;
  const deviceTotalPages = devices ? Math.max(1, Math.ceil(devices.total / PAGE_SIZE)) : 1;
  const hasConvFilters = convState !== 'ENABLED' || convVersion !== '' || debouncedConvSearch !== '';

  return (
    <>
      <div className="social-stack" aria-busy={refreshing}>
        <div className="social-banner is-info" role="note">
          <strong>{t('e2ee.privacy.title')}</strong>
          <div style={{ marginTop: 4 }}>{t('e2ee.privacy.body')}</div>
        </div>

        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 12, flexWrap: 'wrap' }}>
          <Link to="/audit?action=E2EE_SETTINGS_UPDATE" className="btn ghost sm">
            {t('e2ee.policy.viewAudit')}
          </Link>
          <button
            type="button"
            className="btn ghost sm"
            onClick={() => {
              loadSnapshot();
              loadConversations(convPage);
              loadDevices(devicePage);
            }}
            disabled={controlsBusy || convLoading || deviceLoading}
          >
            {t('common.refresh')}
          </button>
        </div>

        {loadError !== null && (
          <div className="social-banner is-error" role="alert">
            <span>{formatError(loadError)}</span>{' '}
            <button type="button" className="btn ghost sm" onClick={loadSnapshot} disabled={controlsBusy}>
              {t('common.retry')}
            </button>
          </div>
        )}
        {conflict && !refreshing && (
          <div className="social-banner is-warn" role="alert">
            {t('e2ee.conflict')}
          </div>
        )}
        {actionError !== null && (
          <div className="social-banner is-error" role="alert">
            {formatError(actionError)}
          </div>
        )}

        <div className="kpi-grid">
          <div className="card kpi">
            <div className="label">{t('e2ee.kpi.activeDevices')}</div>
            <div className="value">{fmtNum(o.activeDevices)}</div>
          </div>
          <div className="card kpi">
            <div className="label">{t('e2ee.kpi.v2Devices')}</div>
            <div className="value">{fmtNum(o.v2CapableDevices)}</div>
            <div className="sub">{t('e2ee.kpi.v2Share', { pct: v2Share })}</div>
          </div>
          <div className="card kpi">
            <div className="label">{t('e2ee.kpi.usersWithDevices')}</div>
            <div className="value">{fmtNum(o.usersWithActiveDevice)}</div>
          </div>
          <div className="card kpi">
            <div className="label">{t('e2ee.kpi.enabledConversations')}</div>
            <div className="value">{fmtNum(o.enabledConversations)}</div>
            <div className="sub">{t('e2ee.kpi.split', { v2: fmtNum(o.v2Conversations), v1: fmtNum(o.v1Conversations) })}</div>
          </div>
          <div className="card kpi">
            <div className="label">{t('e2ee.kpi.revokedDevices')}</div>
            <div className="value">{fmtNum(o.revokedDevices)}</div>
          </div>
        </div>

        <section className="card" aria-labelledby="e2ee-policy-title">
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
            <h2 id="e2ee-policy-title">{t('e2ee.policy.title')}</h2>
            <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
              <Chip tone={overCapUsers > 0 ? 'high' : undefined}>
                {t('e2ee.policy.overCapChip', { count: fmtNum(overCapUsers) })}
              </Chip>
              <Chip>{t('e2ee.policy.revision', { rev: s.revision })}</Chip>
            </div>
          </div>
          <p className="page-blurb">{t('e2ee.policy.blurb')}</p>
          {overCapUsers > 0 && (
            <div className="social-banner is-warn" role="status">
              {t('e2ee.policy.overCapNotice', { count: fmtNum(overCapUsers), max: s.maxActiveDevices })}
            </div>
          )}

          <div style={{ display: 'grid', gap: 14, maxWidth: 640 }}>
            <label className="field">
              <span>
                {t('e2ee.policy.activation')}{' '}
                <Chip tone={s.activationEnabled ? 'success' : undefined}>
                  {t('e2ee.policy.effective', { state: s.activationEnabled ? t('common.on') : t('common.off') })}
                </Chip>
              </span>
              <select
                className="select"
                aria-label={t('e2ee.policy.activation')}
                value={activationMode}
                disabled={controlsBusy}
                onChange={(e) => setActivationMode(e.target.value as TriState)}
              >
                <option value="inherit">{t('e2ee.policy.activation.inherit')}</option>
                <option value="on">{t('e2ee.policy.activation.on')}</option>
                <option value="off">{t('e2ee.policy.activation.off')}</option>
              </select>
              <span className="muted meta-copy">
                {t('e2ee.policy.activation.inheritDetail', { state: s.envActivationDefault ? t('common.on') : t('common.off') })}
              </span>
            </label>

            <label className="field">
              <span>
                {t('e2ee.policy.settingsUi')}{' '}
                <Chip tone={s.settingsUiEnabled ? 'success' : undefined}>
                  {t('e2ee.policy.effective', { state: s.settingsUiEnabled ? t('common.on') : t('common.off') })}
                </Chip>
              </span>
              <select
                className="select"
                aria-label={t('e2ee.policy.settingsUi')}
                value={settingsUiMode}
                disabled={controlsBusy}
                onChange={(e) => setSettingsUiMode(e.target.value as TriState)}
              >
                <option value="inherit">{t('e2ee.policy.settingsUi.inherit')}</option>
                <option value="on">{t('e2ee.policy.settingsUi.show')}</option>
                <option value="off">{t('e2ee.policy.settingsUi.hide')}</option>
              </select>
            </label>

            <label className="check-row">
              <input
                type="checkbox"
                checked={requireV2}
                disabled={controlsBusy}
                onChange={(e) => setRequireV2(e.target.checked)}
              />
              <span>
                {t('e2ee.policy.requireV2')}{' '}
                <Chip tone={s.requireV2 ? 'success' : undefined}>
                  {s.requireV2 ? t('common.on') : t('common.off')}
                </Chip>
                <span className="state-hint social-flag-hint">{t('e2ee.policy.requireV2Hint')}</span>
              </span>
            </label>

            <label className="field" style={{ maxWidth: 260 }}>
              <span>{t('e2ee.policy.maxDevices')}</span>
              <input
                type="number"
                min={1}
                max={20}
                step={1}
                className="input"
                aria-label={t('e2ee.policy.maxDevices')}
                aria-invalid={!maxValid || undefined}
                aria-describedby={!maxValid ? 'e2ee-max-devices-error' : undefined}
                value={maxActiveDevices}
                disabled={controlsBusy}
                onChange={(e) => setMaxActiveDevices(e.target.value)}
              />
              {!maxValid ? (
                <span id="e2ee-max-devices-error" className="form-error" role="alert">
                  {t('e2ee.policy.maxDevicesHint')}
                </span>
              ) : (
                <span className="muted meta-copy">{t('e2ee.policy.maxDevicesHint')}</span>
              )}
            </label>
          </div>

          {s.updatedAt && (
            <p className="muted meta-copy" style={{ marginTop: 12 }}>
              {t('e2ee.policy.updatedBy', { time: fmtTime(s.updatedAt), actor: s.updatedBy ?? '—' })}
            </p>
          )}

          <button
            type="button"
            className="btn primary"
            disabled={!dirty || !maxValid || controlsBusy}
            onClick={() => setConfirmSave(true)}
          >
            {t('e2ee.policy.save')}
          </button>
        </section>

        <section className="card" aria-labelledby="e2ee-convs-title">
          <h2 id="e2ee-convs-title">{t('e2ee.conversations.title')}</h2>
          <p className="page-blurb">{t('e2ee.conversations.blurb')}</p>
          <div className="filters">
            <label className="filter-field">
              <span>{t('e2ee.conversations.filter.state')}</span>
              <select
                className="select"
                aria-label={t('e2ee.conversations.filter.state')}
                value={convState}
                onChange={(e) => updateUrl({ convState: e.target.value, convPage: '0' })}
              >
                <option value="ENABLED">{t('e2ee.conversations.filter.state.enabled')}</option>
                <option value="DISABLED">{t('e2ee.conversations.filter.state.disabled')}</option>
                <option value="ALL">{t('e2ee.conversations.filter.state.all')}</option>
              </select>
            </label>
            <label className="filter-field">
              <span>{t('e2ee.conversations.filter.version')}</span>
              <select
                className="select"
                aria-label={t('e2ee.conversations.filter.version')}
                value={convVersion}
                onChange={(e) => updateUrl({ convVersion: e.target.value, convPage: '0' })}
              >
                <option value="">{t('e2ee.conversations.filter.version.all')}</option>
                <option value="2">{t('e2ee.conversations.filter.version.v2')}</option>
                <option value="1">{t('e2ee.conversations.filter.version.v1')}</option>
              </select>
            </label>
            <label className="filter-field">
              <span>{t('e2ee.conversations.filter.search')}</span>
              <input
                className="input"
                aria-label={t('e2ee.conversations.filter.search')}
                placeholder={t('e2ee.conversations.filter.searchPlaceholder')}
                maxLength={100}
                value={convSearch}
                onChange={(e) => setConvSearch(e.target.value)}
              />
            </label>
          </div>
          {convError !== null && conversations && (
            <div className="form-error" role="alert">
              <span>{formatError(convError)}</span>{' '}
              <button
                type="button"
                className="btn ghost sm"
                onClick={() => loadConversations(convPage)}
                disabled={convLoading}
              >
                {t('common.retry')}
              </button>
            </div>
          )}
          {convError !== null && !conversations ? (
            <ErrorBlock error={convError} onRetry={() => loadConversations(convPage)} retrying={convLoading} />
          ) : !conversations ? (
            <Loading />
          ) : conversations.items.length === 0 ? (
            <Empty
              title={t(hasConvFilters ? 'e2ee.conversations.emptyFiltered' : 'e2ee.conversations.empty')}
              hint={hasConvFilters ? undefined : t('e2ee.conversations.blurb')}
            />
          ) : (
            <>
              <div className="table-wrap responsive-cards" aria-busy={convLoading || undefined}>
                <table>
                  <thead>
                    <tr>
                      <th scope="col">{t('e2ee.conversations.col.conversation')}</th>
                      <th scope="col">{t('e2ee.conversations.col.members')}</th>
                      <th scope="col">{t('e2ee.conversations.col.status')}</th>
                      <th scope="col">{t('e2ee.conversations.col.protocol')}</th>
                      <th scope="col" className="col-lo">{t('e2ee.conversations.col.messages')}</th>
                      <th scope="col" className="col-lo">{t('e2ee.conversations.col.createdAt')}</th>
                      <th scope="col" className="col-lo">{t('e2ee.conversations.col.lastMessage')}</th>
                      <th scope="col" className="col-actions">{t('common.actions')}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {conversations.items.map((conv) => (
                      <tr className="plain" key={conv.conversationId}>
                        <td data-label={t('e2ee.conversations.col.conversation')} className="mono micro-copy">
                          {conv.conversationId}
                        </td>
                        <td data-label={t('e2ee.conversations.col.members')}>
                          {conv.members.map((m) => m.displayName || m.id.slice(0, 8)).join(' · ') || '—'}
                        </td>
                        <td data-label={t('e2ee.conversations.col.status')}>
                          <Chip tone={conv.e2eeEnabled ? 'success' : 'low'}>
                            {t(conv.e2eeEnabled ? 'e2ee.conversations.status.enabled' : 'e2ee.conversations.status.disabled')}
                          </Chip>
                        </td>
                        <td data-label={t('e2ee.conversations.col.protocol')}>
                          <Chip tone={conv.e2eeVersion === 2 ? 'success' : 'medium'}>
                            {t(conv.e2eeVersion === 2 ? 'e2ee.conversations.v2' : 'e2ee.conversations.v1')}
                          </Chip>
                        </td>
                        <td data-label={t('e2ee.conversations.col.messages')} className="col-lo">
                          {fmtNum(conv.encryptedMessageCount)}
                        </td>
                        <td data-label={t('e2ee.conversations.col.createdAt')} className="col-time col-lo">
                          {fmtTime(conv.createdAt)}
                        </td>
                        <td data-label={t('e2ee.conversations.col.lastMessage')} className="col-time col-lo">
                          {fmtTime(conv.lastMessageAt ?? conv.createdAt)}
                        </td>
                        <td data-label={t('common.actions')} className="col-actions">
                          <div className="action-row">
                            {conv.e2eeEnabled ? (
                              <button
                                type="button"
                                className="btn danger sm"
                                disabled={controlsBusy}
                                aria-label={`${t('e2ee.conversations.disable')} · ${conv.conversationId}`}
                                onClick={() => setDisableTarget(conv)}
                              >
                                {t('e2ee.conversations.disable')}
                              </button>
                            ) : (
                              <span className="muted">—</span>
                            )}
                          </div>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
              <Pager page={conversations.page} totalPages={totalPages} onPage={setConvPage} />
            </>
          )}
        </section>

        <section className="card" aria-labelledby="e2ee-roster-title">
          <h2 id="e2ee-roster-title">{t('e2ee.roster.title')}</h2>
          <p className="page-blurb">{t('e2ee.roster.blurb')}</p>
          <div className="filters">
            <label className="filter-field">
              <span>{t('e2ee.roster.filter.status')}</span>
              <select
                className="select"
                aria-label={t('e2ee.roster.filter.status')}
                value={deviceStatus}
                onChange={(e) => updateUrl({ devStatus: e.target.value, devPage: '0' })}
              >
                <option value="ACTIVE">{t('e2ee.devices.active')}</option>
                <option value="REVOKED">{t('e2ee.devices.revoked')}</option>
                <option value="ALL">{t('common.all')}</option>
              </select>
            </label>
            <label className="filter-field">
              <span>{t('e2ee.roster.filter.supportsV2')}</span>
              <select
                className="select"
                aria-label={t('e2ee.roster.filter.supportsV2')}
                value={deviceV2}
                onChange={(e) => updateUrl({ devV2: e.target.value, devPage: '0' })}
              >
                <option value="">{t('common.all')}</option>
                <option value="true">{t('e2ee.roster.filter.supportsV2.v2')}</option>
                <option value="false">{t('e2ee.roster.filter.supportsV2.v1')}</option>
              </select>
            </label>
            <label className="filter-field">
              <span>{t('e2ee.roster.filter.userId')}</span>
              <input
                className="input mono"
                aria-label={t('e2ee.roster.filter.userId')}
                aria-invalid={deviceUserIdInvalid || undefined}
                aria-describedby={deviceUserIdInvalid ? 'e2ee-roster-userid-error' : undefined}
                maxLength={36}
                placeholder="00000000-0000-0000-0000-000000000000"
                value={deviceUserId}
                onChange={(e) => setDeviceUserId(e.target.value)}
              />
              {deviceUserIdInvalid && (
                <span className="filter-field-hint" id="e2ee-roster-userid-error" role="alert">
                  {t('e2ee.roster.filter.userIdInvalid')}
                </span>
              )}
            </label>
          </div>
          {deviceError !== null && devices && (
            <div className="form-error" role="alert">
              <span>{formatError(deviceError)}</span>{' '}
              <button
                type="button"
                className="btn ghost sm"
                onClick={() => loadDevices(devicePage)}
                disabled={deviceLoading}
              >
                {t('common.retry')}
              </button>
            </div>
          )}
          {deviceError !== null && !devices ? (
            <ErrorBlock error={deviceError} onRetry={() => loadDevices(devicePage)} retrying={deviceLoading} />
          ) : !devices ? (
            <Loading />
          ) : devices.items.length === 0 ? (
            <Empty title={t('e2ee.roster.empty')} />
          ) : (
            <>
              <div className="table-wrap responsive-cards" aria-busy={deviceLoading || undefined}>
                <table>
                  <thead>
                    <tr>
                      <th scope="col">{t('e2ee.roster.col.device')}</th>
                      <th scope="col">{t('e2ee.roster.col.user')}</th>
                      <th scope="col">{t('e2ee.roster.col.keys')}</th>
                      <th scope="col">{t('e2ee.roster.col.protocol')}</th>
                      <th scope="col">{t('e2ee.roster.col.status')}</th>
                      <th scope="col" className="col-lo">{t('e2ee.roster.col.createdAt')}</th>
                      <th scope="col" className="col-lo">{t('e2ee.roster.col.revokedAt')}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {devices.items.map((device) => (
                      <tr className="plain" key={device.id}>
                        <td data-label={t('e2ee.roster.col.device')} className="mono micro-copy">
                          {device.id}
                        </td>
                        <td data-label={t('e2ee.roster.col.user')}>
                          <Link to={`/users?userId=${encodeURIComponent(device.userId)}`}>
                            {device.userName || device.userId.slice(0, 8)}
                          </Link>
                          <div className="mono micro-copy muted">{device.userId}</div>
                        </td>
                        <td data-label={t('e2ee.roster.col.keys')} className="mono micro-copy">
                          <div>{device.fingerprint || '—'}</div>
                          {device.signingKeyFingerprint && (
                            <div className="muted">{device.signingKeyFingerprint}</div>
                          )}
                        </td>
                        <td data-label={t('e2ee.roster.col.protocol')}>
                          <Chip tone={device.supportsV2 ? 'success' : 'medium'}>
                            {t(device.supportsV2 ? 'e2ee.devices.v2' : 'e2ee.devices.v1')}
                          </Chip>
                        </td>
                        <td data-label={t('e2ee.roster.col.status')}>
                          <Chip tone={device.revokedAt ? 'low' : 'success'}>
                            {t(device.revokedAt ? 'e2ee.devices.revoked' : 'e2ee.devices.active')}
                          </Chip>
                        </td>
                        <td data-label={t('e2ee.roster.col.createdAt')} className="col-time col-lo">
                          {fmtTime(device.createdAt)}
                        </td>
                        <td data-label={t('e2ee.roster.col.revokedAt')} className="col-time col-lo">
                          {device.revokedAt ? fmtTime(device.revokedAt) : '—'}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
              <Pager page={devices.page} totalPages={deviceTotalPages} onPage={setDevicePage} />
            </>
          )}
        </section>
      </div>

      {confirmSave && (
        <ConfirmDialog
          title={t('e2ee.policy.confirmTitle')}
          requireReason
          maxReasonLength={500}
          confirmDanger={activationMode === 'off'}
          busy={busy}
          onConfirm={(reason) => void savePolicy(reason)}
          onCancel={() => setConfirmSave(false)}
        >
          <p className="muted meta-copy">
            {t('e2ee.policy.confirmSummary', {
              activation: activationLabel(activationMode),
              v2: requireV2 ? t('common.on') : t('common.off'),
              ui: uiLabel(settingsUiMode),
              max: parsedMax,
            })}
          </p>
        </ConfirmDialog>
      )}

      {disableTarget && (
        <ConfirmDialog
          title={t('e2ee.conversations.confirmDisable')}
          requireReason
          maxReasonLength={500}
          confirmDanger
          busy={busy}
          onConfirm={(reason) => void disableConversation(reason)}
          onCancel={() => setDisableTarget(null)}
        >
          <p className="muted meta-copy">{t('e2ee.conversations.disableHint')}</p>
          <p className="mono micro-copy">{disableTarget.conversationId}</p>
        </ConfirmDialog>
      )}

      <Toast message={toast.message} />
    </>
  );
}
