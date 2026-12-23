import { useCallback, useEffect, useRef, useState } from 'react';
import { api, type RagStatsSnapshot, type SystemHealth } from '../api';
import { useI18n, type StringKey } from '../i18n';
import { useSession } from '../auth';
import { isAdmin as isAdminRole } from '../lib/roles';
import { AdminSystemTools } from '../components/AdminSystemTools';
import { useLatestRequest, useVisiblePolling } from '../lib/async';
import { timeLocale } from '../lib/locale';
import {
  Chip,
  ErrorBlock,
  Loading,
  fmtClock,
  fmtTime,
  useApiErrorMessage,
} from '../components/ui';

// Poll cadence: healthy checks every 30s; consecutive failures back off to
// 60s then 120s so a struggling server is not hammered.
const BACKOFF_MS = [30_000, 60_000, 120_000];
const RAG_POLL_MS = 60_000;

// Map a service status string to a chip tone + localized label. Anything that
// is not a known-healthy value must not render as healthy: unknown statuses
// fall through to the critical 'unknown' state.
export function serviceStatus(status: string): { tone: string; key: StringKey } {
  const s = status.trim().toUpperCase();
  if (s === 'UP' || s === 'OK' || s === 'HEALTHY') {
    return { tone: 'success', key: 'system.up' };
  }
  if (s === 'DEGRADED' || s === 'WARN' || s === 'WARNING') {
    return { tone: 'high', key: 'system.degraded' };
  }
  if (s === 'UNPROBED') {
    return { tone: 'medium', key: 'system.unprobed' };
  }
  if (s === 'DOWN' || s === 'OUTAGE' || s === 'ERROR') {
    return { tone: 'critical', key: 'system.down' };
  }
  return { tone: 'critical', key: 'system.unknown' };
}

function QueueCard({
  title,
  enabled,
  dryRun,
  rows,
}: {
  title: string;
  enabled: boolean;
  dryRun: boolean;
  rows: { label: StringKey; value: number; alert?: boolean }[];
}) {
  const { t } = useI18n();
  return (
    <div className="card">
      <div
        style={{
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center',
          gap: 8,
          flexWrap: 'wrap',
        }}
      >
        <div style={{ fontWeight: 600 }}>{title}</div>
        <div className="action-row">
          <Chip tone={enabled ? 'success' : 'medium'}>
            {enabled ? t('common.on') : t('common.off')}
          </Chip>
          {dryRun && <Chip tone="medium">{t('alerts.dryRun')}</Chip>}
        </div>
      </div>
      <dl style={{ margin: '8px 0 0' }}>
        {rows.map((row) => (
          <div className="rag-stat" key={row.label}>
            <dt>{t(row.label)}</dt>
            <dd>
              {row.alert && row.value > 0 ? (
                <Chip tone="critical">{fmtMetric(row.value)}</Chip>
              ) : (
                fmtMetric(row.value)
              )}
            </dd>
          </div>
        ))}
      </dl>
    </div>
  );
}

function fmtUptime(
  seconds: number,
  t: (key: StringKey, vars?: Record<string, string | number>) => string,
): string {
  const d = Math.floor(seconds / 86400);
  const h = Math.floor((seconds % 86400) / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  if (d > 0) return t('system.uptime.daysHours', { d, h });
  if (h > 0) return t('system.uptime.hoursMinutes', { h, m });
  return t('system.uptime.minutes', { m });
}

const metricFormatters = new Map<string, Intl.NumberFormat>();

function fmtMetric(value: number): string {
  const locale = timeLocale();
  let formatter = metricFormatters.get(locale);
  if (!formatter) {
    formatter = new Intl.NumberFormat(locale, { maximumFractionDigits: 1 });
    metricFormatters.set(locale, formatter);
  }
  return formatter.format(value);
}

function RagStatsSection() {
  const { t } = useI18n();
  const formatError = useApiErrorMessage();
  const [stats, setStats] = useState<RagStatsSnapshot | null>(null);
  const [failed, setFailed] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [stale, setStale] = useState(false);
  const [updatedAt, setUpdatedAt] = useState<Date | null>(null);
  const [refreshing, setRefreshing] = useState(false);
  const hasData = useRef(false);
  const latest = useLatestRequest();

  const load = useCallback(() => {
    setRefreshing(true);
    latest(api<RagStatsSnapshot>('/api/v1/admin/rag/stats'), (snapshot, err) => {
      setRefreshing(false);
      if (!snapshot) {
        setError(err);
        if (hasData.current) setStale(true);
        else setFailed(true);
        return;
      }
      hasData.current = true;
      setStats(snapshot);
      setUpdatedAt(new Date());
      setError(null);
      setFailed(false);
      setStale(false);
    });
  }, [latest]);

  useEffect(() => {
    load();
  }, [load]);
  useVisiblePolling(load, RAG_POLL_MS);

  const groups: {
    title: StringKey;
    rows: { label: StringKey; value: number; tone?: string }[];
  }[] | null = stats
    ? [
        {
          title: 'rag.group.traffic',
          rows: [
            { label: 'rag.requests', value: stats.requests },
            { label: 'rag.extractive', value: stats.extractive },
            { label: 'rag.notFound', value: stats.notFound },
          ],
        },
        {
          title: 'rag.group.cache',
          rows: [
            { label: 'rag.cacheHits', value: stats.cacheHits },
            { label: 'rag.llmFallbackCalls', value: stats.llmFallbackCalls },
          ],
        },
        {
          title: 'rag.group.llm',
          rows: [
            { label: 'rag.llmCalls', value: stats.llmCalls },
            { label: 'rag.llmFailures', value: stats.llmFailures },
            {
              label: 'rag.llmBulkheadRejections',
              value: stats.llmBulkheadRejections,
              tone: stats.llmBulkheadRejections > 0 ? 'critical' : undefined,
            },
            { label: 'rag.inputChars', value: stats.inputChars },
            { label: 'rag.meanInputChars', value: stats.meanInputChars },
          ],
        },
        {
          title: 'rag.group.embedding',
          rows: [
            { label: 'rag.embeddingCalls', value: stats.embeddingCalls },
            { label: 'rag.embeddingFailures', value: stats.embeddingFailures },
            { label: 'rag.indexedMessages', value: stats.indexedMessages },
          ],
        },
        {
          title: 'rag.group.tokens',
          rows: [
            { label: 'rag.promptTokens', value: stats.promptTokens },
            { label: 'rag.completionTokens', value: stats.completionTokens },
            { label: 'rag.totalTokens', value: stats.totalTokens },
            { label: 'rag.totalLatencyMs', value: stats.totalLatencyMs },
            { label: 'rag.meanLatencyMs', value: stats.meanLatencyMs },
            { label: 'rag.totalChunksRetrieved', value: stats.totalChunksRetrieved },
            { label: 'rag.meanChunksRetrieved', value: stats.meanChunksRetrieved },
          ],
        },
        {
          title: 'rag.group.guardrails',
          rows: [
            {
              label: 'rag.promptInjectionBlocked',
              value: stats.promptInjectionBlocked,
              tone: stats.promptInjectionBlocked > 0 ? 'critical' : undefined,
            },
            { label: 'rag.queryExpansionCalls', value: stats.queryExpansionCalls },
            {
              label: 'rag.queryExpansionFailures',
              value: stats.queryExpansionFailures,
              tone: stats.queryExpansionFailures > 0 ? 'critical' : undefined,
            },
          ],
        },
        {
          title: 'rag.group.providerFirst',
          rows: [
            { label: 'rag.providerFirstRequests', value: stats.providerFirstRequests },
            { label: 'rag.providerFirstRejected', value: stats.providerFirstRejected },
            { label: 'rag.providerFirstAbstained', value: stats.providerFirstAbstained },
            {
              label: 'rag.providerFirstGroundingRejected',
              value: stats.providerFirstGroundingRejected,
            },
            { label: 'rag.providerFirstDegraded', value: stats.providerFirstDegraded },
          ],
        },
      ]
    : null;

  return (
    <section className="card rag-panel" aria-labelledby="rag-panel-title">
      <div className="rag-panel-head">
        <div>
          <h2 id="rag-panel-title">{t('rag.title')}</h2>
          <div className="sub muted">{t('rag.sinceRestart')}</div>
          {updatedAt && (
            <div className="muted meta-copy">
              {t('common.updatedAt', { time: fmtClock(updatedAt) })}
            </div>
          )}
        </div>
        <button className="btn ghost sm" onClick={load} disabled={refreshing}>
          {t('common.refresh')}
        </button>
      </div>
      {failed && !stats ? (
        <ErrorBlock error={error} onRetry={load} retrying={refreshing} />
      ) : !stats || !groups ? (
        <div className="muted" role="status">{t('common.loading')}</div>
      ) : (
        <>
          {stale && (
            <div className="form-error" role="alert">
              {t('common.stale')} · {formatError(error)}
            </div>
          )}
          <div className="rag-grid">
            {groups.map((group) => (
              <section key={group.title}>
                <h3>{t(group.title)}</h3>
                <dl>
                  {group.rows.map((row) => (
                    <div className="rag-stat" key={row.label}>
                      <dt>{t(row.label)}</dt>
                      <dd>
                        {row.tone ? (
                          <Chip tone={row.tone}>{fmtMetric(row.value)}</Chip>
                        ) : (
                          fmtMetric(row.value)
                        )}
                      </dd>
                    </div>
                  ))}
                </dl>
              </section>
            ))}
          </div>
        </>
      )}
    </section>
  );
}

export default function SystemPage() {
  const { t } = useI18n();
  const { me } = useSession();
  const canUseAdminTools = me ? isAdminRole(me.role) : true;
  const formatError = useApiErrorMessage();
  const [health, setHealth] = useState<SystemHealth | null>(null);
  const [failed, setFailed] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [refreshing, setRefreshing] = useState(false);
  // Consecutive poll failures drive the retry cadence (BACKOFF_MS).
  const failuresRef = useRef(0);
  const seqRef = useRef(0);

  const load = useCallback(() => {
    const seq = ++seqRef.current;
    setRefreshing(true);
    return api<SystemHealth>('/api/v1/admin/system/health')
      .then((h) => {
        if (seq !== seqRef.current) return;
        failuresRef.current = 0;
        setFailed(false);
        setHealth(h);
        setError(null);
      })
      .catch((err) => {
        if (seq !== seqRef.current) return;
        failuresRef.current += 1;
        setError(err);
        setFailed(true);
      })
      .finally(() => {
        if (seq === seqRef.current) setRefreshing(false);
      });
  }, []);

  useEffect(() => {
    void load();
    // Ticks skip the request while the tab is hidden; returning to the tab
    // refreshes immediately via the visibilitychange handler. Each completed
    // poll schedules the next at the delay implied by the failure count.
    let timer: ReturnType<typeof setTimeout> | undefined;
    let cancelled = false;
    const schedule = () => {
      const delay = BACKOFF_MS[Math.min(failuresRef.current, BACKOFF_MS.length - 1)];
      timer = setTimeout(tick, delay);
    };
    const tick = () => {
      if (document.visibilityState !== 'visible') {
        schedule();
        return;
      }
      void load().then(() => {
        if (!cancelled) schedule();
      });
    };
    timer = setTimeout(tick, BACKOFF_MS[0]);
    const onVisibility = () => {
      if (document.visibilityState === 'visible') void load();
    };
    document.addEventListener('visibilitychange', onVisibility);
    return () => {
      cancelled = true;
      seqRef.current += 1;
      clearTimeout(timer);
      document.removeEventListener('visibilitychange', onVisibility);
    };
  }, [load]);

  // A transient poll failure must not blank a monitoring dashboard that
  // already holds data — only the never-loaded state gets the full block.
  if (failed && !health) return <ErrorBlock error={error} onRetry={load} retrying={refreshing} />;
  if (!health) return <Loading />;

  return (
    <>
      <div className="refresh-row">
        <button className="btn ghost sm" onClick={() => void load()} disabled={refreshing}>
          {t('common.refresh')}
        </button>
      </div>
      {failed && (
        <div className="form-error" role="alert">
          {formatError(error)} {t('system.stale', { time: fmtTime(health.checkedAt) })}{' '}
          <button className="btn ghost sm" onClick={() => void load()} disabled={refreshing}>
            {t('common.retry')}
          </button>
        </div>
      )}
      <div className="kpi-grid">
        <div className="card kpi">
          <div className="label">{t('system.status')}</div>
          <div className="value">
            <Chip tone={serviceStatus(health.status).tone}>
              {t(serviceStatus(health.status).key)}
            </Chip>
          </div>
          <div className="sub">{fmtTime(health.checkedAt)}</div>
        </div>
        <div className="card kpi">
          <div className="label">{t('system.uptime')}</div>
          <div className="value">{fmtUptime(health.uptimeSeconds, t)}</div>
        </div>
        <div className="card kpi">
          <div className="label">{t('system.version')}</div>
          <div className="value" style={{ overflowWrap: 'anywhere' }}>
            {health.app?.version || '—'}
          </div>
          {health.app?.name && <div className="sub">{health.app.name}</div>}
        </div>
        <div className="card kpi">
          <div className="label">{t('system.build')}</div>
          <div className="value" style={{ overflowWrap: 'anywhere' }}>
            {health.app?.build || '—'}
          </div>
        </div>
      </div>
      {health.storage && (
        <section className="card" aria-labelledby="system-storage-title">
          <h2 id="system-storage-title" style={{ marginTop: 0, fontSize: '1rem' }}>
            {t('system.storage.title')}
          </h2>
          <div className="status-grid">
            <div className="card status-item">
              <div>
                <div style={{ fontWeight: 600 }}>
                  {t('system.storage.provider')}: {health.storage.provider}
                </div>
                {health.storage.usableMiB != null ? (
                  <div className="muted meta-copy">
                    {t('system.storage.usable')}: {fmtMetric(health.storage.usableMiB)} MiB
                  </div>
                ) : (
                  health.storage.detail && (
                    <div className="muted meta-copy">{health.storage.detail}</div>
                  )
                )}
              </div>
              <Chip tone={serviceStatus(health.storage.status).tone}>
                {t(serviceStatus(health.storage.status).key)}
              </Chip>
            </div>
          </div>
        </section>
      )}
      {(health.alertQueue || health.contentSafetyQueue) && (
        <section className="card" aria-labelledby="system-queues-title">
          <h2 id="system-queues-title" style={{ marginTop: 0, fontSize: '1rem' }}>
            {t('system.queue.title')}
          </h2>
          <div className="status-grid">
            {health.alertQueue && (
              <QueueCard
                title={t('system.queue.alert')}
                enabled={health.alertQueue.enabled}
                dryRun={health.alertQueue.dryRun}
                rows={[
                  { label: 'system.queue.depth', value: health.alertQueue.depth },
                  { label: 'system.queue.dropped', value: health.alertQueue.dropped, alert: true },
                  { label: 'system.queue.scanned', value: health.alertQueue.scanned },
                  { label: 'system.queue.alertsCreated', value: health.alertQueue.alertsCreated },
                  { label: 'system.queue.optOutSkips', value: health.alertQueue.optOutSkips },
                  { label: 'system.queue.failures', value: health.alertQueue.failures, alert: true },
                ]}
              />
            )}
            {health.contentSafetyQueue && (
              <QueueCard
                title={t('system.queue.content')}
                enabled={health.contentSafetyQueue.enabled}
                dryRun={health.contentSafetyQueue.dryRun}
                rows={[
                  { label: 'system.queue.depth', value: health.contentSafetyQueue.depth },
                  {
                    label: 'system.queue.dropped',
                    value: health.contentSafetyQueue.dropped,
                    alert: true,
                  },
                  { label: 'system.queue.scanned', value: health.contentSafetyQueue.scanned },
                  {
                    label: 'system.queue.signalsChanged',
                    value: health.contentSafetyQueue.signalsChanged,
                  },
                  {
                    label: 'system.queue.failures',
                    value: health.contentSafetyQueue.failures,
                    alert: true,
                  },
                ]}
              />
            )}
          </div>
        </section>
      )}
      <RagStatsSection />
      {canUseAdminTools && <AdminSystemTools />}
      <section className="card" aria-labelledby="system-services-title">
        <h2 id="system-services-title" style={{ marginTop: 0, fontSize: '1rem' }}>{t('system.services')}</h2>
        <div className="status-grid">
          {health.services.map((svc) => (
            <div className="card status-item" key={svc.name}>
              <div>
                <div style={{ fontWeight: 600 }}>{svc.name}</div>
                {svc.detail && <div className="muted meta-copy">{svc.detail}</div>}
              </div>
              <Chip tone={serviceStatus(svc.status).tone}>
                {t(serviceStatus(svc.status).key)}
              </Chip>
            </div>
          ))}
        </div>
      </section>
    </>
  );
}
