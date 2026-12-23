import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import {
  api,
  ApiException,
  type OpsAlertPipelineSettings,
  type OpsReleaseExpectation,
  type OpsStatus,
} from '../api';
import { useSession } from '../auth';
import { isAdmin as isAdminRole } from '../lib/roles';
import { useI18n, type StringKey } from '../i18n';
import { useLatestRequest, useVisiblePolling } from '../lib/async';
import { expectRecord } from '../lib/shape';
import {
  Chip,
  ConfirmDialog,
  ErrorBlock,
  Loading,
  RefreshControl,
  Toast,
  fmtNum,
  fmtTime,
  useApiErrorMessage,
  useToast,
} from '../components/ui';

const POLL_MS = 60_000;
const SHA_RE = /^[0-9a-fA-F]{7,64}$/;
const TOKEN_RE = /^[A-Za-z0-9._+-]{1,64}$/;

function opsStatusTone(status: string | null | undefined): string {
  const s = (status ?? '').trim().toUpperCase();
  if (s === 'UP' || s === 'OK' || s === 'HEALTHY') return 'success';
  if (s === 'DEGRADED' || s === 'WARN' || s === 'WARNING' || s === 'STALE' || s === 'MISSING') return 'high';
  if (s === 'UNKNOWN' || s === 'UNPROBED' || s === 'NOT_CONFIGURED') return 'medium';
  if (s === 'DOWN' || s === 'FAIL' || s === 'FAILED' || s === 'ERROR') return 'critical';
  return 'medium';
}

function driftTone(flag: string): string {
  return /DOWN|FAIL|MISMATCH|STALE|BREAK|ERROR|UNHEALTHY|MISSING|DRIFT|DROPPED/i.test(flag)
    ? 'high'
    : 'medium';
}

const DRIFT_FLAG_KEYS: Record<string, StringKey> = {
  deploy_drift: 'ops.drift.flag.deploy_drift',
  version_drift: 'ops.drift.flag.version_drift',
  peer_down: 'ops.drift.flag.peer_down',
  cert_expiring: 'ops.drift.flag.cert_expiring',
  backup_stale: 'ops.drift.flag.backup_stale',
  restore_drill_missing: 'ops.drift.flag.restore_drill_missing',
  restore_drill_stale: 'ops.drift.flag.restore_drill_stale',
  alert_pipeline_disabled: 'ops.drift.flag.alert_pipeline_disabled',
  alert_pipeline_dry_run: 'ops.drift.flag.alert_pipeline_dry_run',
  alert_queue_dropped: 'ops.drift.flag.alert_queue_dropped',
  alert_queue_failures: 'ops.drift.flag.alert_queue_failures',
  content_safety_queue_dropped: 'ops.drift.flag.content_safety_queue_dropped',
  content_safety_queue_failures: 'ops.drift.flag.content_safety_queue_failures',
  flyway_failed: 'ops.drift.flag.flyway_failed',
  database_down: 'ops.drift.flag.database_down',
};

function isConflict(err: unknown): boolean {
  return (err instanceof ApiException && (err.code === 'ADMIN_OPS_SETTINGS_CONFLICT' || err.status === 409));
}

function Metric({ label, value }: { label: string; value: string | number | null | undefined }) {
  return (
    <div className="rag-stat">
      <dt>{label}</dt>
      <dd>{value === null || value === undefined || value === '' ? '—' : value}</dd>
    </div>
  );
}

export default function OpsPage() {
  const { t } = useI18n();
  const { me } = useSession();
  const canManage = isAdminRole(me?.role);
  const formatError = useApiErrorMessage();
  const toast = useToast();
  const latest = useLatestRequest();
  const latestPipeline = useLatestRequest();
  const latestExpectation = useLatestRequest();

  const [status, setStatus] = useState<OpsStatus | null>(null);
  const [failed, setFailed] = useState(false);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [refreshing, setRefreshing] = useState(false);
  const [stale, setStale] = useState(false);
  const [updatedAt, setUpdatedAt] = useState<Date | null>(null);

  const [pipeline, setPipeline] = useState<OpsAlertPipelineSettings | null>(null);
  const [pipelineError, setPipelineError] = useState<unknown>(null);
  const [pipeEnabled, setPipeEnabled] = useState(false);
  const [pipeDryRun, setPipeDryRun] = useState(false);
  const [pipeReferenceOnly, setPipeReferenceOnly] = useState(false);
  const [pipeReason, setPipeReason] = useState('');
  const [pipeSaving, setPipeSaving] = useState(false);
  const [pipeSaveError, setPipeSaveError] = useState<string | null>(null);
  const [pipeNotice, setPipeNotice] = useState<string | null>(null);
  const [pipeResetOpen, setPipeResetOpen] = useState(false);

  const [expectation, setExpectation] = useState<OpsReleaseExpectation | null>(null);
  const [expectationError, setExpectationError] = useState<unknown>(null);
  const [expSha, setExpSha] = useState('');
  const [expVersion, setExpVersion] = useState('');
  const [expTag, setExpTag] = useState('');
  const [expReason, setExpReason] = useState('');
  const [expSaving, setExpSaving] = useState(false);
  const [expSaveError, setExpSaveError] = useState<string | null>(null);
  const [expNotice, setExpNotice] = useState<string | null>(null);
  const [expResetOpen, setExpResetOpen] = useState(false);

  const hasDataRef = useRef(false);
  const statusSeq = useRef(0);

  const syncPipelineForm = (settings: OpsAlertPipelineSettings) => {
    setPipeEnabled(Boolean(settings.enabled));
    setPipeDryRun(Boolean(settings.dryRun));
    setPipeReferenceOnly(Boolean(settings.referenceOnly));
  };

  const syncExpectationForm = (view: OpsReleaseExpectation) => {
    setExpSha(view.sha ?? '');
    setExpVersion(view.version ?? '');
    setExpTag(view.tag ?? '');
  };

  const loadStatus = useCallback(() => {
    const seq = ++statusSeq.current;
    setRefreshing(true);
    latest(
      api<unknown>('/api/v1/admin/ops/status').then((res) => expectRecord<OpsStatus>(res, 'ops status')),
      (res, err) => {
        if (seq !== statusSeq.current) return;
        setRefreshing(false);
        if (res) {
          hasDataRef.current = true;
          setStatus(res);
          setLoadError(null);
          setFailed(false);
          setStale(false);
          setUpdatedAt(new Date());
        } else {
          setLoadError(err);
          if (hasDataRef.current) setStale(true);
          else setFailed(true);
        }
      },
    );
  }, [latest]);

  const loadPipeline = useCallback(() => {
    latestPipeline(
      api<unknown>('/api/v1/admin/ops/alert-pipeline')
        .then((res) => expectRecord<OpsAlertPipelineSettings>(res, 'alert pipeline')),
      (res, err) => {
        if (res) {
          setPipeline(res);
          syncPipelineForm(res);
          setPipelineError(null);
        } else {
          setPipelineError(err);
        }
      },
    );
  }, [latestPipeline]);

  const loadExpectation = useCallback(() => {
    latestExpectation(
      api<unknown>('/api/v1/admin/ops/release-expectation')
        .then((res) => expectRecord<OpsReleaseExpectation>(res, 'release expectation')),
      (res, err) => {
        if (res) {
          setExpectation(res);
          syncExpectationForm(res);
          setExpectationError(null);
        } else {
          setExpectationError(err);
        }
      },
    );
  }, [latestExpectation]);

  useEffect(() => {
    loadStatus();
  }, [loadStatus]);
  useVisiblePolling(loadStatus, POLL_MS);

  useEffect(() => {
    if (!canManage) return;
    loadPipeline();
    loadExpectation();
  }, [canManage, loadPipeline, loadExpectation]);

  const savePipeline = async (e: FormEvent) => {
    e.preventDefault();
    if (pipeSaving || !pipeline) return;
    const reason = pipeReason.trim();
    setPipeSaveError(null);
    setPipeNotice(null);
    if (!reason) {
      setPipeSaveError(t('common.reason.required'));
      return;
    }
    setPipeSaving(true);
    try {
      const res = await api<unknown>('/api/v1/admin/ops/alert-pipeline', {
        method: 'PUT',
        body: {
          enabled: pipeEnabled,
          dryRun: pipeDryRun,
          referenceOnly: pipeReferenceOnly,
          expectedRevision: pipeline.revision,
          reason,
        },
      });
      const updated = expectRecord<OpsAlertPipelineSettings>(res, 'alert pipeline');
      setPipeline(updated);
      syncPipelineForm(updated);
      setPipeReason('');
      setPipeNotice(t('ops.saved'));
      toast.show(t('ops.saved'));
    } catch (err) {
      if (isConflict(err)) {
        setPipeSaveError(t('ops.error.conflict'));
        loadPipeline();
      } else {
        setPipeSaveError(formatError(err));
      }
    } finally {
      setPipeSaving(false);
    }
  };

  const saveExpectation = async (e: FormEvent) => {
    e.preventDefault();
    if (expSaving || !expectation) return;
    setExpSaveError(null);
    setExpNotice(null);
    const sha = expSha.trim();
    const version = expVersion.trim();
    const tag = expTag.trim();
    const reason = expReason.trim();
    if (sha && !SHA_RE.test(sha)) {
      setExpSaveError(t('ops.release.shaInvalid'));
      return;
    }
    if ((version && !TOKEN_RE.test(version)) || (tag && !TOKEN_RE.test(tag))) {
      setExpSaveError(t('ops.release.tokenInvalid'));
      return;
    }
    if (!sha && !version && !tag) {
      setExpSaveError(t('ops.release.oneRequired'));
      return;
    }
    if (!reason) {
      setExpSaveError(t('common.reason.required'));
      return;
    }
    setExpSaving(true);
    try {
      const res = await api<unknown>('/api/v1/admin/ops/release-expectation', {
        method: 'PUT',
        body: {
          sha,
          version,
          tag,
          expectedRevision: expectation.revision,
          reason,
        },
      });
      const updated = expectRecord<OpsReleaseExpectation>(res, 'release expectation');
      setExpectation(updated);
      syncExpectationForm(updated);
      setExpReason('');
      setExpNotice(t('ops.saved'));
      toast.show(t('ops.saved'));
    } catch (err) {
      if (isConflict(err)) {
        setExpSaveError(t('ops.error.conflict'));
        loadExpectation();
      } else {
        setExpSaveError(formatError(err));
      }
    } finally {
      setExpSaving(false);
    }
  };

  const resetPipeline = async (reason: string) => {
    if (pipeSaving || !pipeline) return;
    setPipeSaving(true);
    setPipeSaveError(null);
    setPipeNotice(null);
    try {
      const res = await api<unknown>('/api/v1/admin/ops/alert-pipeline', {
        method: 'DELETE',
        body: { expectedRevision: pipeline.revision, reason },
      });
      const updated = expectRecord<OpsAlertPipelineSettings>(res, 'alert pipeline');
      setPipeline(updated);
      syncPipelineForm(updated);
      setPipeReason('');
      setPipeResetOpen(false);
      setPipeNotice(t('ops.reset.done'));
      toast.show(t('ops.reset.done'));
      loadStatus();
    } catch (err) {
      setPipeResetOpen(false);
      if (isConflict(err)) {
        setPipeSaveError(t('ops.error.conflict'));
        loadPipeline();
        loadStatus();
      } else {
        setPipeSaveError(formatError(err));
      }
    } finally {
      setPipeSaving(false);
    }
  };

  const resetExpectation = async (reason: string) => {
    if (expSaving || !expectation) return;
    setExpSaving(true);
    setExpSaveError(null);
    setExpNotice(null);
    try {
      const res = await api<unknown>('/api/v1/admin/ops/release-expectation', {
        method: 'DELETE',
        body: { expectedRevision: expectation.revision, reason },
      });
      const updated = expectRecord<OpsReleaseExpectation>(res, 'release expectation');
      setExpectation(updated);
      syncExpectationForm(updated);
      setExpReason('');
      setExpResetOpen(false);
      setExpNotice(t('ops.reset.done'));
      toast.show(t('ops.reset.done'));
      loadStatus();
    } catch (err) {
      setExpResetOpen(false);
      if (isConflict(err)) {
        setExpSaveError(t('ops.error.conflict'));
        loadExpectation();
        loadStatus();
      } else {
        setExpSaveError(formatError(err));
      }
    } finally {
      setExpSaving(false);
    }
  };

  if (failed && !status) {
    return <ErrorBlock error={loadError} onRetry={loadStatus} retrying={refreshing} />;
  }
  if (!status) return <Loading />;

  const release = status.release;
  const expected = status.expectedRelease;
  const flyway = status.flyway;
  const database = status.database;
  const appUpdate = status.appUpdate;
  const effectivePipeline = status.alertPipeline;
  const queue = status.alertPipelineQueue;
  const contentQueue = status.contentSafetyQueue;
  const backup = status.backup;
  const peers = Array.isArray(status.peers) ? status.peers : [];
  const driftFlags = Array.isArray(status.driftFlags) ? status.driftFlags : [];

  return (
    <>
      <RefreshControl
        updatedAt={updatedAt}
        onRefresh={loadStatus}
        refreshing={refreshing}
        stale={stale}
      />
      {failed && (
        <div className="form-error" role="alert">
          {formatError(loadError)}{' '}
          <button type="button" className="btn ghost sm" onClick={loadStatus}>
            {t('common.retry')}
          </button>
        </div>
      )}

      <section className="card" aria-labelledby="ops-drift-title">
        <div className="action-row">
          <h2 id="ops-drift-title" style={{ margin: 0, fontSize: '1rem' }}>
            {t('ops.drift.title')}
          </h2>
          <Chip tone={status.healthy ? 'success' : 'high'}>
            {t(status.healthy ? 'ops.healthy' : 'ops.unhealthy')}
          </Chip>
        </div>
        {driftFlags.length === 0 ? (
          <p className="muted meta-copy">{t('ops.drift.none')}</p>
        ) : (
          <ul className="ops-drift-list">
            {driftFlags.map((flag) => {
              const flagKey = DRIFT_FLAG_KEYS[flag];
              return (
                <li key={flag}>
                  <Chip tone={driftTone(flag)} label={flagKey ? t(flagKey) : undefined}>
                    {flag}
                  </Chip>
                </li>
              );
            })}
          </ul>
        )}
        <p className="muted meta-copy">{t('system.checkedAt')}: {fmtTime(status.checkedAt)}</p>
      </section>

      <div className="status-grid ops-grid">
        <section className="card" aria-labelledby="ops-release-title">
          <h2 id="ops-release-title">{t('ops.release.title')}</h2>
          <dl>
            <Metric label={t('ops.release.sha')} value={release?.releaseSha} />
            <Metric label={t('ops.release.version')} value={release?.version} />
            <Metric label={t('ops.release.builtAt')} value={release?.builtAt} />
            <Metric label={t('ops.release.expectedSha')} value={expected?.sha} />
            <Metric label={t('ops.release.expectedVersion')} value={expected?.version} />
            <Metric label={t('ops.release.expectedTag')} value={expected?.tag} />
            <Metric label={t('ops.release.source')} value={expected?.source} />
            <Metric label={t('ops.release.revision')} value={expected?.revision} />
          </dl>
        </section>

        <section className="card" aria-labelledby="ops-db-title">
          <h2 id="ops-db-title">{t('ops.db.title')}</h2>
          <div className="action-row">
            <span>{t('ops.db.database')}</span>
            <Chip tone={opsStatusTone(database?.status)}>{database?.status || 'UNKNOWN'}</Chip>
          </div>
          <dl>
            <Metric label={t('ops.db.latency')} value={database?.latencyMs !== null && database?.latencyMs !== undefined ? `${database.latencyMs} ms` : null} />
            <Metric label={t('ops.db.detail')} value={database?.detail} />
          </dl>
          <div className="action-row">
            <span>{t('ops.db.flyway')}</span>
            <Chip tone={opsStatusTone(flyway?.status)}>{flyway?.status || 'UNKNOWN'}</Chip>
          </div>
          <dl>
            <Metric label={t('ops.db.flywayVersion')} value={flyway?.currentVersion} />
            <Metric label={t('ops.db.flywayApplied')} value={flyway?.appliedCount} />
            <Metric label={t('ops.db.flywayFailed')} value={flyway?.failedCount} />
            <Metric label={t('ops.db.detail')} value={flyway?.detail} />
          </dl>
        </section>

        <section className="card" aria-labelledby="ops-app-title">
          <h2 id="ops-app-title">{t('ops.appUpdate.title')}</h2>
          <div className="action-row">
            <Chip tone={appUpdate?.enabled ? 'success' : 'medium'}>
              {t(appUpdate?.enabled ? 'common.on' : 'common.off')}
            </Chip>
          </div>
          <dl>
            <Metric label={t('ops.appUpdate.latestName')} value={appUpdate?.latestVersionName} />
            <Metric label={t('ops.appUpdate.latestCode')} value={appUpdate?.latestVersionCode} />
            <Metric label={t('ops.appUpdate.minCode')} value={appUpdate?.minSupportedVersionCode} />
            <Metric label={t('ops.appUpdate.graceDays')} value={appUpdate?.gracePeriodDays} />
          </dl>
        </section>

        <section className="card" aria-labelledby="ops-pipeline-title">
          <h2 id="ops-pipeline-title">{t('ops.pipeline.title')}</h2>
          <div className="action-row">
            <Chip tone={effectivePipeline?.enabled ? 'success' : 'medium'}>
              {t(effectivePipeline?.enabled ? 'common.on' : 'common.off')}
            </Chip>
            {effectivePipeline?.dryRun && <Chip tone="medium">{t('alerts.dryRun')}</Chip>}
            {effectivePipeline?.referenceOnly && <Chip tone="medium">{t('ops.pipeline.referenceOnly')}</Chip>}
          </div>
          <dl>
            <Metric label={t('ops.pipeline.source')} value={effectivePipeline?.source} />
            <Metric label={t('ops.pipeline.revision')} value={effectivePipeline?.revision} />
            <Metric label={t('ops.pipeline.updatedAt')} value={effectivePipeline?.updatedAt ? fmtTime(effectivePipeline.updatedAt) : null} />
          </dl>
          <h3>{t('ops.queue.title')}</h3>
          <dl>
            <Metric label={t('ops.queue.depth')} value={`${fmtNum(queue?.depth ?? 0)} / ${fmtNum(queue?.capacity ?? 0)}`} />
            <Metric label={t('ops.queue.dropped')} value={fmtNum(queue?.dropped ?? 0)} />
            <Metric label={t('ops.queue.failures')} value={fmtNum(queue?.failures ?? 0)} />
            <Metric label={t('ops.queue.scanned')} value={fmtNum(queue?.scanned ?? 0)} />
            <Metric label={t('ops.queue.alertsCreated')} value={fmtNum(queue?.alertsCreated ?? 0)} />
            <Metric label={t('ops.queue.retention')} value={queue ? `${t(queue.retentionEnabled ? 'common.on' : 'common.off')}${queue.retentionDryRun ? ` · ${t('alerts.dryRun')}` : ''} · ${queue.retentionDays}d` : null} />
          </dl>
        </section>

        {contentQueue && (
          <section className="card" aria-labelledby="ops-content-queue-title">
            <h2 id="ops-content-queue-title">{t('ops.contentQueue.title')}</h2>
            <div className="action-row">
              <Chip tone={contentQueue.enabled ? 'success' : 'medium'}>
                {t(contentQueue.enabled ? 'common.on' : 'common.off')}
              </Chip>
              {contentQueue.dryRun && <Chip tone="medium">{t('alerts.dryRun')}</Chip>}
            </div>
            <dl>
              <Metric label={t('ops.queue.depth')} value={fmtNum(contentQueue.depth)} />
              <Metric label={t('ops.queue.dropped')} value={fmtNum(contentQueue.dropped)} />
              <Metric label={t('ops.queue.failures')} value={fmtNum(contentQueue.failures)} />
              <Metric label={t('ops.queue.scanned')} value={fmtNum(contentQueue.scanned)} />
              <Metric label={t('ops.contentQueue.signalsChanged')} value={fmtNum(contentQueue.signalsChanged)} />
            </dl>
          </section>
        )}

        <section className="card" aria-labelledby="ops-backup-title">
          <h2 id="ops-backup-title">{t('ops.backup.title')}</h2>
          <div className="action-row">
            <Chip tone={opsStatusTone(backup?.status)}>{backup?.status || 'UNKNOWN'}</Chip>
            <span className="muted meta-copy">
              {t('ops.backup.configured')}: {t(backup?.configured ? 'common.yes' : 'common.no')}
            </span>
          </div>
          <dl>
            <Metric label={t('ops.backup.latest')} value={backup?.latestBundle} />
            <Metric label={t('ops.backup.manifestAt')} value={backup?.latestManifestAt ? fmtTime(backup.latestManifestAt) : null} />
            <Metric label={t('ops.backup.ageHours')} value={backup?.ageHours !== null && backup?.ageHours !== undefined ? `${backup.ageHours} h` : null} />
            <Metric label={t('ops.backup.staleAfter')} value={backup?.staleAfterHours !== undefined ? `${backup.staleAfterHours} h` : null} />
            <Metric label={t('ops.backup.detail')} value={backup?.detail} />
          </dl>
          <h3>{t('ops.backup.restoreDrill')}</h3>
          <div className="action-row">
            <Chip tone={backup?.restoreDrill?.stale ? 'high' : opsStatusTone(backup?.restoreDrill?.status)}>
              {backup?.restoreDrill?.status || 'UNKNOWN'}
            </Chip>
          </div>
          <dl>
            <Metric label={t('ops.backup.drilledAt')} value={backup?.restoreDrill?.drilledAt ? fmtTime(backup.restoreDrill.drilledAt) : null} />
            <Metric label={t('ops.backup.drillAge')} value={backup?.restoreDrill?.ageDays !== null && backup?.restoreDrill?.ageDays !== undefined ? `${backup.restoreDrill.ageDays} d` : null} />
          </dl>
        </section>
      </div>

      <section className="card" aria-labelledby="ops-peers-title">
        <h2 id="ops-peers-title" style={{ marginTop: 0, fontSize: '1rem' }}>
          {t('ops.peers.title')}
        </h2>
        {peers.length === 0 ? (
          <p className="muted meta-copy">{t('ops.peers.empty')}</p>
        ) : (
          <div className="table-wrap responsive-cards">
            <table>
              <thead>
                <tr>
                  <th scope="col">{t('ops.peers.name')}</th>
                  <th scope="col" className="col-lo">{t('ops.peers.role')}</th>
                  <th scope="col">{t('ops.peers.status')}</th>
                  <th scope="col">{t('ops.peers.release')}</th>
                  <th scope="col">{t('ops.peers.tls')}</th>
                  <th scope="col">{t('ops.peers.expected')}</th>
                </tr>
              </thead>
              <tbody>
                {peers.map((peer) => (
                  <tr className="plain" key={peer.name}>
                    <td data-label={t('ops.peers.name')}>
                      <div>{peer.name}</div>
                      {peer.detail && <div className="muted micro-copy">{peer.detail}</div>}
                    </td>
                    <td data-label={t('ops.peers.role')} className="col-lo">{peer.role || '-'}</td>
                    <td data-label={t('ops.peers.status')}>
                      <Chip tone={opsStatusTone(peer.status)}>{peer.status || 'UNKNOWN'}</Chip>
                    </td>
                    <td data-label={t('ops.peers.release')} className="meta-copy">
                      {peer.runtime?.releaseSha || '-'}
                      {peer.runtime?.version ? ` · ${peer.runtime.version}` : ''}
                      {peer.webReleaseVersion ? ` · web ${peer.webReleaseVersion}` : ''}
                    </td>
                    <td data-label={t('ops.peers.tls')} className="meta-copy">
                      {peer.tls
                        ? `${peer.tls.status}${peer.tls.daysRemaining !== null && peer.tls.daysRemaining !== undefined ? ` · ${peer.tls.daysRemaining}d` : ''}${peer.tls.expiringSoon ? ` · ${t('ops.peers.tlsSoon')}` : ''}`
                        : '—'}
                    </td>
                    <td data-label={t('ops.peers.expected')}>
                      {peer.matchesExpected === null || peer.matchesExpected === undefined ? (
                        <Chip tone="medium">{t('ops.peers.unknown')}</Chip>
                      ) : (
                        <Chip tone={peer.matchesExpected ? 'success' : 'high'}>
                          {t(peer.matchesExpected ? 'common.yes' : 'common.no')}
                        </Chip>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      {canManage && (
        <>
          <section className="card" aria-labelledby="ops-pipeline-editor-title">
            <h2 id="ops-pipeline-editor-title" style={{ marginTop: 0, fontSize: '1rem' }}>
              {t('ops.pipelineEditor.title')}
            </h2>
            {pipelineError !== null && !pipeline && (
              <div className="form-error" role="alert">
                {formatError(pipelineError)}{' '}
                <button type="button" className="btn ghost sm" onClick={loadPipeline}>
                  {t('common.retry')}
                </button>
              </div>
            )}
            {!pipeline && pipelineError === null && (
              <p className="muted meta-copy" role="status">{t('common.loading')}</p>
            )}
            {pipeline && (
              <form noValidate onSubmit={(e) => void savePipeline(e)}>
                <p className="muted meta-copy">
                  {t('ops.pipeline.source')}: {pipeline.source} · {t('ops.pipeline.revision')}: {pipeline.revision}
                  {pipeline.defaults && (
                    <>
                      {' · '}
                      {t('ops.pipeline.defaults', {
                        enabled: String(pipeline.defaults.enabled),
                        dryRun: String(pipeline.defaults.dryRun),
                        referenceOnly: String(pipeline.defaults.referenceOnly),
                      })}
                    </>
                  )}
                </p>
                <div className="filters">
                  <label className="check-row filter-check">
                    <input
                      type="checkbox"
                      checked={pipeEnabled}
                      disabled={pipeSaving}
                      onChange={(e) => setPipeEnabled(e.target.checked)}
                    />
                    <span>{t('ops.pipeline.enabled')}</span>
                  </label>
                  <label className="check-row filter-check">
                    <input
                      type="checkbox"
                      checked={pipeDryRun}
                      disabled={pipeSaving}
                      onChange={(e) => setPipeDryRun(e.target.checked)}
                    />
                    <span>{t('ops.pipeline.dryRun')}</span>
                  </label>
                  <label className="check-row filter-check">
                    <input
                      type="checkbox"
                      checked={pipeReferenceOnly}
                      disabled={pipeSaving}
                      onChange={(e) => setPipeReferenceOnly(e.target.checked)}
                    />
                    <span>{t('ops.pipeline.referenceOnly')}</span>
                  </label>
                  <label className="filter-field">
                    <span>{t('common.reason')}</span>
                    <input
                      className="input"
                      maxLength={500}
                      required
                      value={pipeReason}
                      disabled={pipeSaving}
                      onChange={(e) => setPipeReason(e.target.value)}
                    />
                  </label>
                  <button
                    type="submit"
                    className="btn primary"
                    disabled={pipeSaving}
                    aria-busy={pipeSaving || undefined}
                  >
                    {t('common.save')}
                  </button>
                  <button
                    type="button"
                    className="btn ghost"
                    disabled={pipeSaving || pipeline.revision === 0}
                    title={pipeline.revision === 0 ? t('ops.reset.unavailable') : undefined}
                    onClick={() => {
                      setPipeSaveError(null);
                      setPipeNotice(null);
                      setPipeResetOpen(true);
                    }}
                  >
                    {t('ops.reset.pipelineAction')}
                  </button>
                </div>
                {pipeSaveError && <div className="form-error" role="alert">{pipeSaveError}</div>}
                {pipeNotice && <p className="muted meta-copy" role="status">{pipeNotice}</p>}
              </form>
            )}
          </section>

          <section className="card" aria-labelledby="ops-release-editor-title">
            <h2 id="ops-release-editor-title" style={{ marginTop: 0, fontSize: '1rem' }}>
              {t('ops.releaseEditor.title')}
            </h2>
            {expectationError !== null && !expectation && (
              <div className="form-error" role="alert">
                {formatError(expectationError)}{' '}
                <button type="button" className="btn ghost sm" onClick={loadExpectation}>
                  {t('common.retry')}
                </button>
              </div>
            )}
            {!expectation && expectationError === null && (
              <p className="muted meta-copy" role="status">{t('common.loading')}</p>
            )}
            {expectation && (
              <form noValidate onSubmit={(e) => void saveExpectation(e)}>
                <p className="muted meta-copy">
                  {t('ops.release.source')}: {expectation.source} · {t('ops.release.revision')}: {expectation.revision}
                </p>
                <div className="filters">
                  <label className="filter-field">
                    <span>{t('ops.release.sha')}</span>
                    <input
                      className="input mono"
                      maxLength={64}
                      value={expSha}
                      disabled={expSaving}
                      onChange={(e) => setExpSha(e.target.value)}
                    />
                  </label>
                  <label className="filter-field">
                    <span>{t('ops.release.version')}</span>
                    <input
                      className="input"
                      maxLength={64}
                      value={expVersion}
                      disabled={expSaving}
                      onChange={(e) => setExpVersion(e.target.value)}
                    />
                  </label>
                  <label className="filter-field">
                    <span>{t('ops.release.tag')}</span>
                    <input
                      className="input"
                      maxLength={64}
                      value={expTag}
                      disabled={expSaving}
                      onChange={(e) => setExpTag(e.target.value)}
                    />
                  </label>
                  <label className="filter-field">
                    <span>{t('common.reason')}</span>
                    <input
                      className="input"
                      maxLength={500}
                      required
                      value={expReason}
                      disabled={expSaving}
                      onChange={(e) => setExpReason(e.target.value)}
                    />
                  </label>
                  <button
                    type="submit"
                    className="btn primary"
                    disabled={expSaving}
                    aria-busy={expSaving || undefined}
                  >
                    {t('common.save')}
                  </button>
                  <button
                    type="button"
                    className="btn ghost"
                    disabled={expSaving || expectation.revision === 0}
                    title={expectation.revision === 0 ? t('ops.reset.unavailable') : undefined}
                    onClick={() => {
                      setExpSaveError(null);
                      setExpNotice(null);
                      setExpResetOpen(true);
                    }}
                  >
                    {t('ops.reset.expectationAction')}
                  </button>
                </div>
                {expSaveError && <div className="form-error" role="alert">{expSaveError}</div>}
                {expNotice && <p className="muted meta-copy" role="status">{expNotice}</p>}
              </form>
            )}
          </section>
        </>
      )}
      {pipeResetOpen && pipeline && (
        <ConfirmDialog
          title={t('ops.reset.pipelineTitle')}
          requireReason
          maxReasonLength={500}
          confirmDanger
          busy={pipeSaving}
          onConfirm={(reason) => void resetPipeline(reason)}
          onCancel={() => {
            if (!pipeSaving) setPipeResetOpen(false);
          }}
        >
          <p className="muted meta-copy">{t('ops.reset.pipelineHint')}</p>
          <p className="muted meta-copy">
            {t('ops.pipeline.source')}: {pipeline.source} · {t('ops.pipeline.revision')}: {pipeline.revision}
          </p>
        </ConfirmDialog>
      )}
      {expResetOpen && expectation && (
        <ConfirmDialog
          title={t('ops.reset.expectationTitle')}
          requireReason
          maxReasonLength={500}
          confirmDanger
          busy={expSaving}
          onConfirm={(reason) => void resetExpectation(reason)}
          onCancel={() => {
            if (!expSaving) setExpResetOpen(false);
          }}
        >
          <p className="muted meta-copy">{t('ops.reset.expectationHint')}</p>
          <p className="muted meta-copy">
            {t('ops.release.source')}: {expectation.source} · {t('ops.release.revision')}: {expectation.revision}
          </p>
        </ConfirmDialog>
      )}
      <Toast message={toast.message} />
    </>
  );
}
