import { useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { api, type E2eeAdminSnapshot, type Overview } from '../api';
import { useSession } from '../auth';
import { useI18n, type StringKey } from '../i18n';
import { useLatestRequest, useVisiblePolling } from '../lib/async';
import { timeLocale } from '../lib/locale';
import { enumParam, useUrlState } from '../lib/url-state';
import {
  Chip,
  ErrorBlock,
  Loading,
  RefreshControl,
  fmtBytes,
  fmtNum,
} from '../components/ui';

const POLL_MS = 60_000;

// The four headline health numbers carry the page; every other counter lives
// in the compact strip below so the trend charts stay near the first screen.
const HEADLINE_KPI_KEYS: ReadonlySet<StringKey> = new Set<StringKey>([
  'kpi.registrationsToday',
  'kpi.dau',
  'kpi.messagesToday',
  'kpi.pendingAlerts',
]);

interface TrendPoint {
  date: string;
  value: number;
}

const chartDayFormatters = new Map<string, Intl.DateTimeFormat>();
const percentFormatters = new Map<string, Intl.NumberFormat>();

// ISO day strings must not shift into the previous local day for users behind
// UTC, so chart date labels are formatted explicitly in UTC.
function fmtChartDay(iso: string): string {
  const d = new Date(`${iso}T00:00:00Z`);
  if (Number.isNaN(d.getTime())) return iso;
  const locale = timeLocale();
  let formatter = chartDayFormatters.get(locale);
  if (!formatter) {
    formatter = new Intl.DateTimeFormat(locale, {
      month: 'short',
      day: 'numeric',
      timeZone: 'UTC',
    });
    chartDayFormatters.set(locale, formatter);
  }
  return formatter.format(d);
}

function Spark({ points, label }: { points: TrendPoint[]; label: string }) {
  const { t } = useI18n();
  if (points.length === 0) return null;
  const w = 560;
  const h = 140;
  const pad = 8;
  // Extra right inset keeps the final point inside the card edge.
  const padR = 36;
  const values = points.map((p) => p.value);
  const dataMax = Math.max(...values);
  const scaleMax = Math.max(1, dataMax);
  const min = Math.min(...values);
  const stepX = points.length > 1 ? (w - pad - padR) / (points.length - 1) : 0;
  const coords = values.map((v, i) => {
    const x = points.length === 1 ? (w - pad - padR) / 2 + pad : pad + i * stepX;
    const y = h - pad - (v / scaleMax) * (h - pad * 2);
    return `${x},${y}`;
  });
  const area = points.length === 1
    ? `${pad},${h - pad} ${coords[0]} ${w - padR},${h - pad}`
    : `${pad},${h - pad} ${coords.join(' ')} ${w - padR},${h - pad}`;
  const start = fmtChartDay(points[0].date);
  const end = fmtChartDay(points[points.length - 1].date);
  const windowLabel = t('chart.window', { start, end });
  const minMaxLabel = t('chart.minMax', { min: fmtNum(min), max: fmtNum(dataMax) });
  return (
    <>
      <div className="chart-window">
        <h2>{label}</h2>
        <span>{windowLabel}</span>
      </div>
      <svg className="spark" viewBox={`0 0 ${w} ${h}`} role="img" aria-label={label}>
        <title>{`${label}: ${windowLabel}; ${minMaxLabel}`}</title>
        {[pad, h / 2, h - pad].map((y) => (
          <line key={y} x1={pad} x2={w - padR} y1={y} y2={y} strokeDasharray="4 4" />
        ))}
        <polygon className="fill" points={area} />
        {points.length === 1 ? (
          <circle
            cx={(w - pad - padR) / 2 + pad}
            cy={h - pad - (values[0] / scaleMax) * (h - pad * 2)}
            r={4}
            fill="var(--primary)"
          />
        ) : (
          <polyline points={coords.join(' ')} />
        )}
      </svg>
      <div className="chart-axis" aria-hidden="true">
        <span>{start}</span>
        <span className="minmax">{minMaxLabel}</span>
        <span>{end}</span>
      </div>
      <details className="chart-data">
        <summary>{t('chart.data')}</summary>
        <div className="chart-data-scroll">
          <table>
            <thead>
              <tr>
                <th scope="col">{t('chart.date')}</th>
                <th scope="col">{label}</th>
              </tr>
            </thead>
            <tbody>
              {points.map((p) => (
                <tr className="plain" key={p.date}>
                  <td>{fmtChartDay(p.date)}</td>
                  <td>{fmtNum(p.value)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </details>
    </>
  );
}

// Yesterday is the second-to-last point of the daily series (the last point is
// today); a series shorter than two points cannot support a delta.
function deltaVsYesterday(
  today: number,
  series: number[],
): { text: string; tone: string } | null {
  if (series.length < 2) return null;
  const delta = today - series[series.length - 2];
  return {
    text: delta > 0 ? `+${fmtNum(delta)}` : fmtNum(delta),
    tone: delta > 0 ? 'success' : delta < 0 ? 'critical' : 'low',
  };
}

// Rates format through Intl so the decimal separator follows the display
// locale instead of a hardcoded en-US percent string.
const OVERVIEW_URL_PARAMS = {
  days: enumParam(['7', '30', '90'] as const, '7'),
};

function fmtPercent(rate: number): string {
  const locale = timeLocale();
  let formatter = percentFormatters.get(locale);
  if (!formatter) {
    formatter = new Intl.NumberFormat(locale, {
      style: 'percent',
      minimumFractionDigits: 2,
      maximumFractionDigits: 2,
    });
    percentFormatters.set(locale, formatter);
  }
  return formatter.format(rate);
}

export default function OverviewPage() {
  const { t } = useI18n();
  const { isAdmin } = useSession();
  const [url, updateUrl] = useUrlState(OVERVIEW_URL_PARAMS);
  const days = Number(url.days) as 7 | 30 | 90;
  const [data, setData] = useState<Overview | null>(null);
  const [e2eeStats, setE2eeStats] = useState<E2eeAdminSnapshot | null>(null);
  const [failed, setFailed] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [stale, setStale] = useState(false);
  const [updatedAt, setUpdatedAt] = useState<Date | null>(null);
  const [refreshing, setRefreshing] = useState(false);
  // load() is stable so it cannot close over `data`; this ref mirrors it so the
  // failure branch can tell an initial-load failure from a failed refresh.
  const dataKeyRef = useRef('');
  // The poll, the visibility handler and the manual button can overlap; only
  // the newest response may write state.
  const latest = useLatestRequest();
  // The E2EE summary is fetched alongside each overview load; guard it with
  // the same newest-response rule so an older poll cannot overwrite fresh data.
  const latestE2ee = useLatestRequest();

  const load = useCallback(() => {
    setRefreshing(true);
    const requestKey = String(days);
    const path = days === 7 ? '/api/v1/admin/overview' : `/api/v1/admin/overview?days=${days}`;
    latest(api<Overview>(path), (d, err) => {
      setRefreshing(false);
      if (!d) {
        // A failed poll must not wipe the last good data: keep it and flag the
        // header as stale instead of swapping in the error block.
        setError(err);
        if (dataKeyRef.current === requestKey) setStale(true);
        else setFailed(true);
        return;
      }
      dataKeyRef.current = requestKey;
      setData(d);
      setUpdatedAt(new Date());
      setError(null);
      setFailed(false);
      setStale(false);
    });
    if (isAdmin) {
      latestE2ee(api<E2eeAdminSnapshot>('/api/v1/admin/e2ee'), (snap) => {
        // A failed refresh must not wipe the last good E2EE summary card.
        if (snap) setE2eeStats(snap);
      });
    }
  }, [latest, latestE2ee, days, isAdmin]);

  useEffect(() => {
    load();
  }, [load]);
  useVisiblePolling(load, POLL_MS);

  const rangeFilter = (
    <div className="filters" role="group" aria-label={t('overview.range.label')}>
      {([7, 30, 90] as const).map((n) => (
        <button
          key={n}
          type="button"
          className={`btn sm ${days === n ? 'primary' : 'ghost'}`}
          aria-pressed={days === n}
          onClick={() => updateUrl({ days: String(n) })}
        >
          {t(`overview.range.${n}` as 'overview.range.7')}
        </button>
      ))}
    </div>
  );

  if (!data) {
    if (!failed) return <Loading />;
    // Keep the range selector reachable so a failed switch can be undone even
    // before any data has loaded.
    return (
      <>
        {rangeFilter}
        <ErrorBlock onRetry={load} error={error} retrying={refreshing} />
      </>
    );
  }

  const k = data.kpis;
  const optionalKpi = (value: number | undefined): number | null =>
    typeof value === 'number' && Number.isFinite(value) ? value : null;
  const openSafetyReports = optionalKpi(k.openSafetyReports);
  const openFeedReports = optionalKpi(k.openFeedReports);
  const overdueReports = optionalKpi(k.overdueReports);
  const activeContentSignals = optionalKpi(k.activeContentSignals);
  const activeSafetySignals = optionalKpi(k.activeSafetySignals);
  const regValues = data.series.map((p) => p.registrations);
  const msgValues = data.series.map((p) => p.messages);
  const regSeries = data.series.map((p) => ({ date: p.date, value: p.registrations }));
  const msgSeries = data.series.map((p) => ({ date: p.date, value: p.messages }));
  const tiles: {
    key: StringKey;
    value: string;
    sub?: string;
    delta?: { text: string; tone: string };
    link?: string;
  }[] = [
    {
      key: 'kpi.registrationsToday',
      value: fmtNum(k.registrationsToday),
      delta: deltaVsYesterday(k.registrationsToday, regValues) ?? undefined,
    },
    { key: 'kpi.dau', value: fmtNum(k.dau) },
    { key: 'kpi.wau', value: fmtNum(k.wau) },
    {
      key: 'kpi.messagesToday',
      value: fmtNum(k.messagesToday),
      delta: deltaVsYesterday(k.messagesToday, msgValues) ?? undefined,
    },
    { key: 'kpi.activeCalls', value: fmtNum(k.activeCalls) },
    {
      key: 'kpi.pendingAlerts',
      value: fmtNum(k.pendingAlerts),
      sub: k.queue.dryRun ? t('kpi.queue.dryRun') : undefined,
      // The most common moderator jump deep-links straight to the queue.
      link: '/alerts',
    },
    ...(openSafetyReports !== null
      ? [{ key: 'kpi.openSafetyReports' as StringKey, value: fmtNum(openSafetyReports), link: '/reports' }]
      : []),
    ...(openFeedReports !== null
      ? [{ key: 'kpi.openFeedReports' as StringKey, value: fmtNum(openFeedReports), link: '/feed' }]
      : []),
    ...(overdueReports !== null
      ? [{ key: 'kpi.overdueReports' as StringKey, value: fmtNum(overdueReports), link: '/reports?overdue=true' }]
      : []),
    ...(activeContentSignals !== null
      ? [{ key: 'kpi.activeContentSignals' as StringKey, value: fmtNum(activeContentSignals) }]
      : []),
    ...(activeSafetySignals !== null
      ? [{ key: 'kpi.activeSafetySignals' as StringKey, value: fmtNum(activeSafetySignals) }]
      : []),
    { key: 'kpi.databaseBytes', value: fmtBytes(k.databaseBytes) },
    { key: 'kpi.uploadsBytes', value: fmtBytes(k.uploadsBytes) },
    { key: 'kpi.errorRate', value: fmtPercent(k.errorRate) },
    {
      key: 'kpi.queue',
      value: fmtNum(k.queue.depth),
      sub: t('kpi.queue.detail', {
        dropped: fmtNum(k.queue.dropped),
        scanned: fmtNum(k.queue.scanned),
      }),
    },
    ...(k.contentSafetyQueue
      ? [
          {
            key: 'kpi.contentQueue' as StringKey,
            value: fmtNum(k.contentSafetyQueue.depth),
            sub: t('kpi.contentQueue.detail', {
              dropped: fmtNum(k.contentSafetyQueue.dropped),
              scanned: fmtNum(k.contentSafetyQueue.scanned),
              failures: fmtNum(k.contentSafetyQueue.failures),
            }),
          },
        ]
      : []),
  ];

  const headlineTiles = tiles.filter((tile) => HEADLINE_KPI_KEYS.has(tile.key));
  const counterTiles = tiles.filter((tile) => !HEADLINE_KPI_KEYS.has(tile.key));
  const renderTile = (
    tile: (typeof tiles)[number],
    variant: 'kpi-hero' | 'kpi-compact',
  ) => {
    const body = (
      <>
        <div className="label">
          {t(tile.key)}
          {/* No-break space keeps the arrow glued to the last word so a
              narrow tile never strands "→" alone on its own line. */}
          {tile.link && <span aria-hidden="true">{'\u00A0→'}</span>}
          {tile.key === 'kpi.queue' && !k.queue.enabled && (
            <Chip tone="medium">{t('kpi.queue.off')}</Chip>
          )}
          {tile.key === 'kpi.contentQueue' &&
            k.contentSafetyQueue !== undefined &&
            !k.contentSafetyQueue.enabled && (
              <Chip tone="medium">{t('kpi.queue.off')}</Chip>
            )}
        </div>
        <div className="value">
          {tile.value}
          {tile.delta && (
            <Chip
              tone={tile.delta.tone}
              label={`${tile.delta.text} ${t('overview.delta.yesterday')}`}
            >
              {tile.delta.text}
            </Chip>
          )}
        </div>
        {tile.sub && <div className="sub">{tile.sub}</div>}
      </>
    );
    const className = `card kpi ${variant}${tile.link ? ' kpi-link' : ''}`;
    // Linked tiles keep the KPI look; only the wrapper changes.
    return tile.link ? (
      <Link key={tile.key} to={tile.link} className={className}>
        {body}
      </Link>
    ) : (
      <div className={className} key={tile.key}>
        {body}
      </div>
    );
  };

  return (
    <>
      <RefreshControl
        updatedAt={updatedAt}
        onRefresh={load}
        refreshing={refreshing}
        stale={stale}
      />
      {rangeFilter}
      {failed ? (
        <ErrorBlock onRetry={load} error={error} retrying={refreshing} />
      ) : (
        <>
      <div className="overview-metrics">
        <div className="overview-headline">
          {headlineTiles.map((tile) => renderTile(tile, 'kpi-hero'))}
        </div>
        {counterTiles.length > 0 && (
          <div className="overview-counters">
            {counterTiles.map((tile) => renderTile(tile, 'kpi-compact'))}
          </div>
        )}
      </div>
      {isAdmin && e2eeStats && (
        <Link to="/e2ee" className="card kpi kpi-link e2ee-banner">
          <div>
            <div className="label">{t('overview.e2ee.title')}<span aria-hidden="true">{'\u00A0→'}</span></div>
            <div className="sub">
              {t('overview.e2ee.detail', {
                devices: fmtNum(e2eeStats.overview.activeDevices),
                chats: fmtNum(e2eeStats.overview.enabledConversations),
              })}
            </div>
          </div>
          <Chip tone={e2eeStats.settings.activationEnabled ? 'success' : undefined}>
            {e2eeStats.settings.activationEnabled ? t('common.on') : t('common.off')}
          </Chip>
        </Link>
      )}
      {data.series.length > 0 && (
        <div className="chart-row">
          <div className="card chart-card">
            <Spark label={t('chart.registrations')} points={regSeries} />
          </div>
          <div className="card chart-card">
            <Spark label={t('chart.messages')} points={msgSeries} />
          </div>
        </div>
      )}
        </>
      )}
    </>
  );
}
