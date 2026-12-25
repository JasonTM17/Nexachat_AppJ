import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import {
  api,
  ApiException,
  type OpsAlertPipelineSettings,
  type OpsReleaseExpectation,
  type OpsStatus,
} from '../api';
import { useSession } from '../auth';
import { useUnsavedChangesWarning } from '../hooks/useUnsavedChangesWarning';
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
  if (
    s === 'DEGRADED'
    || s === 'WARN'
    || s === 'WARNING'
    || s === 'STALE'
    || s === 'MISSING'
    || s === 'ABSENT'
    || s === 'UNAVAILABLE'
  ) {
    return 'high';
  }
  if (s === 'UNKNOWN' || s === 'UNPROBED' || s === 'NOT_CONFIGURED') return 'medium';
  if (
    s === 'DOWN'
    || s === 'FAIL'
    || s === 'FAILED'
    || s === 'ERROR'
    || s === 'UNREACHABLE'
    || s === 'UNREADABLE'
    || s === 'INVALID'
    || s === 'INVALID_URL'
    || s === 'NOT_HTTPS'
    || s === 'NO_CERTIFICATE'
    || s === 'TLS_ERROR'
  ) {
    return 'critical';
  }
  return 'medium';
}

const OPS_STATUS_KEYS: Record<string, StringKey> = {
  UP: 'ops.status.UP',
  DOWN: 'ops.status.DOWN',
  DEGRADED: 'ops.status.DEGRADED',
  OK: 'ops.status.OK',
  HEALTHY: 'ops.status.HEALTHY',
  WARN: 'ops.status.WARN',
  WARNING: 'ops.status.WARNING',
  STALE: 'ops.status.STALE',
  MISSING: 'ops.status.MISSING',
  ABSENT: 'ops.status.ABSENT',
  UNREADABLE: 'ops.status.UNREADABLE',
  INVALID: 'ops.status.INVALID',
  UNREACHABLE: 'ops.status.UNREACHABLE',
  UNAVAILABLE: 'ops.status.UNAVAILABLE',
  INVALID_URL: 'ops.status.INVALID_URL',
  NOT_HTTPS: 'ops.status.NOT_HTTPS',
  NO_CERTIFICATE: 'ops.status.NO_CERTIFICATE',
  TLS_ERROR: 'ops.status.TLS_ERROR',
  UNKNOWN: 'ops.status.UNKNOWN',
  UNPROBED: 'ops.status.UNPROBED',
  NOT_CONFIGURED: 'ops.status.NOT_CONFIGURED',
  FAIL: 'ops.status.FAIL',
  FAILED: 'ops.status.FAILED',
  ERROR: 'ops.status.ERROR',
};

const OPS_SOURCE_KEYS: Record<string, StringKey> = {
  runtime: 'ops.source.runtime',
  defaults: 'ops.source.defaults',
  own_instance: 'ops.source.own_instance',
};

const OPS_ROLE_KEYS: Record<string, StringKey> = {
  primary: 'ops.peer.role.primary',
  backup: 'ops.peer.role.backup',
  site: 'ops.peer.role.site',
};

const OPS_DETAIL_KEYS: Record<string, StringKey> = {
  ok: 'ops.detail.ok',
  fresh: 'ops.detail.fresh',
  not_configured: 'ops.detail.not_configured',
  unreadable_directory: 'ops.detail.unreadable_directory',
  no_complete_manifest: 'ops.detail.no_complete_manifest',
  manifest_older_than_threshold: 'ops.detail.manifest_older_than_threshold',
  inspection_failed: 'ops.detail.inspection_failed',
  'no result': 'ops.detail.no_result',
  query_failed: 'ops.detail.query_failed',
  history_unreadable: 'ops.detail.history_unreadable',
  transport_error: 'ops.detail.transport_error',
  invalid_payload: 'ops.detail.invalid_payload',
  probe_failed: 'ops.detail.probe_failed',
  probe_timeout: 'ops.detail.probe_timeout',
  probe_interrupted: 'ops.detail.probe_interrupted',
  probe_unavailable: 'ops.detail.probe_unavailable',
  update_script_unavailable: 'ops.detail.update_script_unavailable',
  config_unavailable: 'ops.detail.config_unavailable',
  http_error: 'ops.detail.http_error',
};

type OpsTranslate = (key: StringKey, vars?: Record<string, string | number>) => string;

function opsStatusLabel(status: string | null | undefined, t: OpsTranslate): string {
  const normalized = (status ?? 'UNKNOWN').trim().toUpperCase();
  const key = OPS_STATUS_KEYS[normalized];
  return key ? t(key) : (status || t('ops.value.unknown'));
}

function opsSourceLabel(source: string | null | undefined, t: OpsTranslate): string {
  if (!source) return '—';
  const key = OPS_SOURCE_KEYS[source.trim().toLowerCase()];
  return key ? t(key) : source;
}

function opsRoleLabel(role: string | null | undefined, t: OpsTranslate): string {
  if (!role) return '—';
  const key = OPS_ROLE_KEYS[role.trim().toLowerCase()];
  return key ? t(key) : role;
}

function opsValueLabel(value: string | null | undefined, t: OpsTranslate): string | null {
  if (value === null || value === undefined || value === '') return null;
  if (value.trim().toLowerCase() === 'unknown') return t('ops.value.unknown');
  return value;
}

function opsDetailLabel(detail: string | null | undefined, t: OpsTranslate): string | null {
  if (detail === null || detail === undefined || detail === '') return null;
  const trimmed = detail.trim();
  const exactKey = OPS_DETAIL_KEYS[trimmed];
  if (exactKey) return t(exactKey);
  const httpMatch = /^http_(\d{3})$/.exec(trimmed);
  if (httpMatch) return t('ops.detail.http_status', { status: httpMatch[1] });
  const selectMatch = /^select 1 -> (.+)$/.exec(trimmed);
  if (selectMatch) return t('ops.detail.select_ok', { value: selectMatch[1] });
  const flywayMatch = /^applied=(\S+) latest=(\S+) failed=(\S+)$/.exec(trimmed);
  if (flywayMatch) {
    const [, applied, latest, failed] = flywayMatch;
    return t('ops.detail.flyway_summary', {
      applied: applied === 'unknown' ? t('ops.value.unknown') : applied,
      latest: latest === 'unknown' ? t('ops.value.unknown') : latest,
      failed: failed === 'unknown' ? t('ops.value.unknown') : failed,
    });
  }
  return detail;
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
  const pipelineRef = useRef<OpsAlertPipelineSettings | null>(null);
  const expectationRef = useRef<OpsReleaseExpectation | null>(null);
  const pipeConflictBaseline = useRef<OpsAlertPipelineSettings | null>(null);
  const expConflictBaseline = useRef<OpsReleaseExpectation | null>(null);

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

  // Conflict reloads must never throw away input the admin is still editing.
  // Per field: whenever the local value differs from the pre-mutation
  // baseline it carries admin intent and is kept; untouched fields adopt the
  // authoritative server value so the console never drifts stale. Same rule
  // as the revisioned E2EE and Social editors.
  const loadPipeline = useCallback(() => {
    const before = pipeConflictBaseline.current || pipelineRef.current;
    latestPipeline(
      api<unknown>('/api/v1/admin/ops/alert-pipeline')
        .then((res) => expectRecord<OpsAlertPipelineSettings>(res, 'alert pipeline')),
      (res, err) => {
        if (res) {
          setPipeline(res);
          pipelineRef.current = res;
          if (!before) {
            syncPipelineForm(res);
          } else {
            setPipeEnabled((cur) => (cur === Boolean(before.enabled) ? Boolean(res.enabled) : cur));
            setPipeDryRun((cur) => (cur === Boolean(before.dryRun) ? Boolean(res.dryRun) : cur));
            setPipeReferenceOnly((cur) => (
              cur === Boolean(before.referenceOnly) ? Boolean(res.referenceOnly) : cur
            ));
          }
          pipeConflictBaseline.current = null;
          setPipelineError(null);
        } else {
          setPipelineError(err);
        }
      },
    );
  }, [latestPipeline]);

  const loadExpectation = useCallback(() => {
    const before = expConflictBaseline.current || expectationRef.current;
    latestExpectation(
      api<unknown>('/api/v1/admin/ops/release-expectation')
        .then((res) => expectRecord<OpsReleaseExpectation>(res, 'release expectation')),
      (res, err) => {
        if (res) {
          setExpectation(res);
          expectationRef.current = res;
          if (!before) {
            syncExpectationForm(res);
          } else {
            const beforeSha = before.sha ?? '';
            const beforeVersion = before.version ?? '';
            const beforeTag = before.tag ?? '';
            setExpSha((cur) => (cur === beforeSha ? (res.sha ?? '') : cur));
            setExpVersion((cur) => (cur === beforeVersion ? (res.version ?? '') : cur));
            setExpTag((cur) => (cur === beforeTag ? (res.tag ?? '') : cur));
          }
          expConflictBaseline.current = null;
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
      pipelineRef.current = updated;
      pipeConflictBaseline.current = null;
      syncPipelineForm(updated);
      setPipeReason('');
      setPipeNotice(t('ops.saved'));
      toast.show(t('ops.saved'));
      loadStatus();
    } catch (err) {
      if (isConflict(err)) {
        // Keep the operator's edits via the per-field merge and drop the reason
        // so a retry cannot submit someone else's values under a stale reason.
        pipeConflictBaseline.current = pipeline;
        setPipeReason('');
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
      expectationRef.current = updated;
      expConflictBaseline.current = null;
      syncExpectationForm(updated);
      setExpReason('');
      setExpNotice(t('ops.saved'));
      toast.show(t('ops.saved'));
      loadStatus();
    } catch (err) {
      if (isConflict(err)) {
        expConflictBaseline.current = expectation;
        setExpReason('');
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
      pipelineRef.current = updated;
      pipeConflictBaseline.current = null;
      syncPipelineForm(updated);
      setPipeReason('');
      setPipeResetOpen(false);
      setPipeNotice(t('ops.reset.done'));
      toast.show(t('ops.reset.done'));
      loadStatus();
    } catch (err) {
      setPipeResetOpen(false);
      if (isConflict(err)) {
        pipeConflictBaseline.current = pipeline;
        setPipeReason('');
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
      expectationRef.current = updated;
      expConflictBaseline.current = null;
      syncExpectationForm(updated);
      setExpReason('');
      setExpResetOpen(false);
      setExpNotice(t('ops.reset.done'));
      toast.show(t('ops.reset.done'));
      loadStatus();
    } catch (err) {
      setExpResetOpen(false);
      if (isConflict(err)) {
        expConflictBaseline.current = expectation;
        setExpReason('');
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

  const pipeDirty = pipeline !== null && (
    pipeEnabled !== Boolean(pipeline.enabled)
    || pipeDryRun !== Boolean(pipeline.dryRun)
    || pipeReferenceOnly !== Boolean(pipeline.referenceOnly)
    || pipeReason.trim() !== ''
  );
  const expDirty = expectation !== null && (
    expSha !== (expectation.sha ?? '')
    || expVersion !== (expectation.version ?? '')
    || expTag !== (expectation.tag ?? '')
    || expReason.trim() !== ''
  );
  useUnsavedChangesWarning(pipeDirty || expDirty);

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
      {stale && loadError !== null && (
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
                  <Chip tone={driftTone(flag)} title={flag}>
                    {flagKey ? t(flagKey) : flag}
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
            <Metric label={t('ops.release.sha')} value={opsValueLabel(release?.releaseSha, t)} />
            <Metric label={t('ops.release.version')} value={opsValueLabel(release?.version, t)} />
            <Metric label={t('ops.release.builtAt')} value={opsValueLabel(release?.builtAt, t)} />
            <Metric label={t('ops.release.expectedSha')} value={opsValueLabel(expected?.sha, t)} />
            <Metric label={t('ops.release.expectedVersion')} value={opsValueLabel(expected?.version, t)} />
            <Metric label={t('ops.release.expectedTag')} value={opsValueLabel(expected?.tag, t)} />
            <Metric label={t('ops.release.source')} value={opsSourceLabel(expected?.source, t)} />
            <Metric label={t('ops.release.revision')} value={expected?.revision} />
          </dl>
        </section>

        <section className="card" aria-labelledby="ops-db-title">
          <h2 id="ops-db-title">{t('ops.db.title')}</h2>
          <div className="action-row">
            <span>{t('ops.db.database')}</span>
            <Chip tone={opsStatusTone(database?.status)}>{opsStatusLabel(database?.status, t)}</Chip>
          </div>
          <dl>
            <Metric label={t('ops.db.latency')} value={database?.latencyMs !== null && database?.latencyMs !== undefined ? t('ops.unit.ms', { n: fmtNum(database.latencyMs) }) : null} />
            <Metric label={t('ops.db.detail')} value={opsDetailLabel(database?.detail, t)} />
          </dl>
          <div className="action-row">
            <span>{t('ops.db.flyway')}</span>
            <Chip tone={opsStatusTone(flyway?.status)}>{opsStatusLabel(flyway?.status, t)}</Chip>
          </div>
          <dl>
            <Metric label={t('ops.db.flywayVersion')} value={opsValueLabel(flyway?.currentVersion, t)} />
            <Metric label={t('ops.db.flywayApplied')} value={flyway?.appliedCount} />
            <Metric label={t('ops.db.flywayFailed')} value={flyway?.failedCount} />
            <Metric label={t('ops.db.detail')} value={opsDetailLabel(flyway?.detail, t)} />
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
            <Metric label={t('ops.pipeline.source')} value={opsSourceLabel(effectivePipeline?.source, t)} />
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
            <Metric label={t('ops.queue.retention')} value={queue ? `${t(queue.retentionEnabled ? 'common.on' : 'common.off')}${queue.retentionDryRun ? ` · ${t('alerts.dryRun')}` : ''} · ${t('ops.unit.days', { n: fmtNum(queue.retentionDays) })}` : null} />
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
            <Chip tone={opsStatusTone(backup?.status)}>{opsStatusLabel(backup?.status, t)}</Chip>
            <span className="muted meta-copy">
              {t('ops.backup.configured')}: {t(backup?.configured ? 'common.yes' : 'common.no')}
            </span>
          </div>
          <dl>
            <Metric label={t('ops.backup.latest')} value={backup?.latestBundle} />
            <Metric label={t('ops.backup.manifestAt')} value={backup?.latestManifestAt ? fmtTime(backup.latestManifestAt) : null} />
            <Metric label={t('ops.backup.ageHours')} value={backup?.ageHours !== null && backup?.ageHours !== undefined ? t('ops.unit.hours', { n: fmtNum(backup.ageHours) }) : null} />
            <Metric label={t('ops.backup.staleAfter')} value={backup?.staleAfterHours !== undefined ? t('ops.unit.hours', { n: fmtNum(backup.staleAfterHours) }) : null} />
            <Metric label={t('ops.backup.detail')} value={opsDetailLabel(backup?.detail, t)} />
          </dl>
          <h3>{t('ops.backup.restoreDrill')}</h3>
          <div className="action-row">
            <Chip tone={backup?.restoreDrill?.stale ? 'high' : opsStatusTone(backup?.restoreDrill?.status)}>
              {opsStatusLabel(backup?.restoreDrill?.status, t)}
            </Chip>
          </div>
          <dl>
            <Metric label={t('ops.backup.drilledAt')} value={backup?.restoreDrill?.drilledAt ? fmtTime(backup.restoreDrill.drilledAt) : null} />
            <Metric label={t('ops.backup.drillAge')} value={backup?.restoreDrill?.ageDays !== null && backup?.restoreDrill?.ageDays !== undefined ? t('ops.unit.days', { n: fmtNum(backup.restoreDrill.ageDays) }) : null} />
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
                      {peer.detail && <div className="muted micro-copy">{opsDetailLabel(peer.detail, t)}</div>}
                    </td>
                    <td data-label={t('ops.peers.role')} className="col-lo">{opsRoleLabel(peer.role, t)}</td>
                    <td data-label={t('ops.peers.status')}>
                      <Chip tone={opsStatusTone(peer.status)}>{opsStatusLabel(peer.status, t)}</Chip>
                    </td>
                    <td data-label={t('ops.peers.release')} className="meta-copy">
                      {opsValueLabel(peer.runtime?.releaseSha, t) || '-'}
                      {peer.runtime?.version ? ` · ${opsValueLabel(peer.runtime.version, t)}` : ''}
                      {peer.webReleaseVersion ? ` · web ${peer.webReleaseVersion}` : ''}
                    </td>
                    <td data-label={t('ops.peers.tls')} className="meta-copy">
                      {peer.tls
                        ? `${opsStatusLabel(peer.tls.status, t)}${peer.tls.daysRemaining !== null && peer.tls.daysRemaining !== undefined ? ` · ${t('ops.unit.days', { n: fmtNum(peer.tls.daysRemaining) })}` : ''}${peer.tls.expiringSoon ? ` · ${t('ops.peers.tlsSoon')}` : ''}`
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
                  {t('ops.pipeline.source')}: {opsSourceLabel(pipeline.source, t)} · {t('ops.pipeline.revision')}: {pipeline.revision}
                  {pipeline.defaults && (
                    <>
                      {' · '}
                      {t('ops.pipeline.defaults', {
                        enabled: t(pipeline.defaults.enabled ? 'common.on' : 'common.off'),
                        dryRun: t(pipeline.defaults.dryRun ? 'common.on' : 'common.off'),
                        referenceOnly: t(pipeline.defaults.referenceOnly ? 'common.on' : 'common.off'),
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
                  {t('ops.release.source')}: {opsSourceLabel(expectation.source, t)} · {t('ops.release.revision')}: {expectation.revision}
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
            {t('ops.pipeline.source')}: {opsSourceLabel(pipeline.source, t)} · {t('ops.pipeline.revision')}: {pipeline.revision}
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
            {t('ops.release.source')}: {opsSourceLabel(expectation.source, t)} · {t('ops.release.revision')}: {expectation.revision}
          </p>
        </ConfirmDialog>
      )}
      <Toast message={toast.message} />
    </>
  );
}
