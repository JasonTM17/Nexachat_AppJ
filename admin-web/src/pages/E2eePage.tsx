import { useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import {
  api,
  ApiException,
  type E2eeAdminSnapshot,
  type E2eeConversationSummary,
  type Page,
} from '../api';
import { useSession } from '../auth';
import { useI18n } from '../i18n';
import { expectPage } from '../lib/shape';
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

  const [conversations, setConversations] = useState<Page<E2eeConversationSummary> | null>(null);
  const [convPage, setConvPage] = useState(0);
  const [convLoading, setConvLoading] = useState(false);
  const [convError, setConvError] = useState<unknown>(null);

  const [confirmSave, setConfirmSave] = useState(false);
  const [disableTarget, setDisableTarget] = useState<E2eeConversationSummary | null>(null);
  const [busy, setBusy] = useState(false);

  const refreshRequest = useRef(0);
  const convRequest = useRef(0);
  const conflictBaseline = useRef<E2eeAdminSnapshot['settings'] | null>(null);

  const adoptSettings = useCallback((next: E2eeAdminSnapshot) => {
    setSnapshot(next);
    setActivationMode(toTriState(next.settings.activationOverride));
    setSettingsUiMode(toTriState(next.settings.settingsUiOverride));
    setRequireV2(next.settings.requireV2);
    setMaxActiveDevices(String(next.settings.maxActiveDevices));
  }, []);

  const loadSnapshot = useCallback(() => {
    const req = ++refreshRequest.current;
    const before = conflictBaseline.current;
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
    api<unknown>(`/api/v1/admin/e2ee/conversations?page=${page}&size=${PAGE_SIZE}`)
      .then((res) => expectPage<E2eeConversationSummary>(res, 'e2ee conversations'))
      .then((data) => {
        if (req !== convRequest.current) return;
        setConversations(data);
        if (data.items.length === 0 && page > 0) {
          setConvPage(Math.max(0, Math.ceil(data.total / PAGE_SIZE) - 1));
        }
      })
      .catch((err) => {
        if (req === convRequest.current) setConvError(err ?? true);
      })
      .finally(() => {
        if (req === convRequest.current) setConvLoading(false);
      });
  }, []);

  useEffect(() => {
    conflictBaseline.current = null;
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

  return (
    <>
      <div className="social-stack" aria-busy={refreshing}>
        <div className="social-banner" role="note">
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
            }}
            disabled={controlsBusy || convLoading}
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
            <Chip>{t('e2ee.policy.revision', { rev: s.revision })}</Chip>
          </div>
          <p className="page-blurb">{t('e2ee.policy.blurb')}</p>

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
                value={maxActiveDevices}
                disabled={controlsBusy}
                onChange={(e) => setMaxActiveDevices(e.target.value)}
              />
              <span className="muted meta-copy">{t('e2ee.policy.maxDevicesHint')}</span>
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
          {convError !== null && !conversations ? (
            <ErrorBlock error={convError} onRetry={() => loadConversations(convPage)} retrying={convLoading} />
          ) : !conversations ? (
            <Loading />
          ) : conversations.items.length === 0 ? (
            <Empty title={t('e2ee.conversations.empty')} hint={t('e2ee.conversations.blurb')} />
          ) : (
            <>
              <div className="table-wrap responsive-cards" aria-busy={convLoading || undefined}>
                <table>
                  <thead>
                    <tr>
                      <th scope="col">{t('e2ee.conversations.col.conversation')}</th>
                      <th scope="col">{t('e2ee.conversations.col.members')}</th>
                      <th scope="col">{t('e2ee.conversations.col.protocol')}</th>
                      <th scope="col" className="col-lo">{t('e2ee.conversations.col.messages')}</th>
                      <th scope="col" className="col-lo">{t('e2ee.conversations.col.lastMessage')}</th>
                      <th scope="col">{t('common.actions')}</th>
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
                        <td data-label={t('e2ee.conversations.col.protocol')}>
                          <Chip tone={conv.e2eeVersion === 2 ? 'success' : 'medium'}>
                            {t(conv.e2eeVersion === 2 ? 'e2ee.conversations.v2' : 'e2ee.conversations.v1')}
                          </Chip>
                        </td>
                        <td data-label={t('e2ee.conversations.col.messages')} className="col-lo">
                          {fmtNum(conv.encryptedMessageCount)}
                        </td>
                        <td data-label={t('e2ee.conversations.col.lastMessage')} className="col-time col-lo">
                          {fmtTime(conv.lastMessageAt ?? conv.createdAt)}
                        </td>
                        <td data-label={t('common.actions')}>
                          <button
                            type="button"
                            className="btn danger sm"
                            disabled={controlsBusy}
                            onClick={() => setDisableTarget(conv)}
                          >
                            {t('e2ee.conversations.disable')}
                          </button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
              <Pager page={convPage} totalPages={totalPages} onPage={setConvPage} />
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
