import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import {
  adminBotActionPath,
  adminBotDetailPath,
  adminBotsPath,
  api,
  type AdminBotAction,
  type AdminBotCommand,
  type AdminBotDeliveryFilter,
  type AdminBotDetail,
  type AdminBotItem,
  type AdminBotKind,
  type AdminBotPage,
  type AdminBotStatusFilter,
  type AdminBotSummary,
} from '../api';
import { useSession } from '../auth';
import { useI18n, type StringKey } from '../i18n';
import { useLatestRequest, useVisiblePolling } from '../lib/async';
import { expectPage, expectRecord, expectRecords, isRecord, malformedResponse } from '../lib/shape';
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
  RefreshControl,
  Toast,
  fmtNum,
  fmtTime,
  useApiErrorMessage,
  useToast,
} from '../components/ui';

const PAGE_SIZE = 25;
const POLL_MS = 30_000;
const SEARCH_DEBOUNCE_MS = 300;

const BOT_URL_PARAMS = {
  q: textParam('', 64),
  kind: enumParam(['', 'BUILTIN', 'EXTERNAL'] as const, ''),
  status: enumParam(['', 'ACTIVE', 'DISABLED', 'ADMIN_DISABLED', 'DELETED'] as const, ''),
  delivery: enumParam(['', 'POLLING', 'WEBHOOK', 'ERROR'] as const, ''),
  page: pageParam(),
  bot: uuidParam(),
};

const KIND_KEYS: Record<AdminBotKind, StringKey> = {
  BUILTIN: 'bots.kind.BUILTIN',
  EXTERNAL: 'bots.kind.EXTERNAL',
};

const STATUS_KEYS: Record<AdminBotStatusFilter, StringKey> = {
  ACTIVE: 'bots.status.ACTIVE',
  DISABLED: 'bots.status.DISABLED',
  ADMIN_DISABLED: 'bots.status.ADMIN_DISABLED',
  DELETED: 'bots.status.DELETED',
};

const DELIVERY_KEYS: Record<AdminBotDeliveryFilter, StringKey> = {
  POLLING: 'bots.delivery.POLLING',
  WEBHOOK: 'bots.delivery.WEBHOOK',
  ERROR: 'bots.delivery.ERROR',
};

const ACTION_KEYS: Record<AdminBotAction, {
  title: StringKey;
  body: StringKey;
  toast: StringKey;
  danger: boolean;
}> = {
  disable: {
    title: 'bots.confirm.disable.title',
    body: 'bots.confirm.disable.body',
    toast: 'bots.toast.disabled',
    danger: true,
  },
  enable: {
    title: 'bots.confirm.enable.title',
    body: 'bots.confirm.enable.body',
    toast: 'bots.toast.enabled',
    danger: false,
  },
  'revoke-credentials': {
    title: 'bots.confirm.revoke.title',
    body: 'bots.confirm.revoke.body',
    toast: 'bots.toast.revoked',
    danger: true,
  },
};

function botStatus(bot: AdminBotItem): AdminBotStatusFilter {
  if (bot.deleted) return 'DELETED';
  if (bot.adminDisabled) return 'ADMIN_DISABLED';
  return bot.enabled ? 'ACTIVE' : 'DISABLED';
}

function statusTone(status: AdminBotStatusFilter): string {
  if (status === 'ACTIVE') return 'success';
  if (status === 'ADMIN_DISABLED') return 'critical';
  if (status === 'DISABLED') return 'medium';
  return 'low';
}

function hasDeliveryError(delivery: AdminBotItem['delivery']): boolean {
  if (delivery.mode !== 'WEBHOOK') return false;
  if (!delivery.lastErrorAt) return false;
  if (!delivery.lastSuccessAt) return true;
  return new Date(delivery.lastErrorAt).getTime() > new Date(delivery.lastSuccessAt).getTime();
}

const numeric = (value: unknown): number =>
  typeof value === 'number' && Number.isFinite(value) && value >= 0 ? value : 0;

const text = (value: unknown): string => (typeof value === 'string' ? value : '');

const nullableText = (value: unknown): string | null =>
  typeof value === 'string' ? value : null;

function normalizeBot(raw: unknown, what: string): AdminBotItem {
  const item = expectRecord<Record<string, unknown>>(raw, what);
  if (typeof item.id !== 'string' || typeof item.username !== 'string') {
    throw malformedResponse(what);
  }
  const delivery = expectRecord<Record<string, unknown>>(item.delivery, what);
  return {
    id: item.id,
    username: item.username,
    displayName: text(item.displayName) || item.username,
    description: nullableText(item.description),
    kind: item.kind === 'BUILTIN' ? 'BUILTIN' : 'EXTERNAL',
    enabled: item.enabled === true,
    adminDisabled: item.adminDisabled === true,
    deleted: item.deleted === true,
    adminDisabledAt: nullableText(item.adminDisabledAt),
    adminDisabledReason: nullableText(item.adminDisabledReason),
    ownerId: nullableText(item.ownerId),
    ownerDisplayName: nullableText(item.ownerDisplayName),
    ownerEmail: nullableText(item.ownerEmail),
    createdAt: text(item.createdAt),
    commandCount: numeric(item.commandCount),
    installCount: numeric(item.installCount),
    credentialActive: item.credentialActive === true,
    credentialGeneration: numeric(item.credentialGeneration),
    delivery: {
      mode: delivery.mode === 'WEBHOOK' ? 'WEBHOOK' : 'POLLING',
      webhookEndpoint: nullableText(delivery.webhookEndpoint),
      secretConfigured: delivery.secretConfigured === true,
      pendingUpdateCount: numeric(delivery.pendingUpdateCount),
      inFlightUpdateCount: numeric(delivery.inFlightUpdateCount),
      lastSuccessAt: nullableText(delivery.lastSuccessAt),
      lastErrorAt: nullableText(delivery.lastErrorAt),
      lastErrorCode: nullableText(delivery.lastErrorCode),
      nextRetryAt: nullableText(delivery.nextRetryAt),
      generation: numeric(delivery.generation),
    },
  };
}

function normalizeSummary(raw: unknown): AdminBotSummary {
  const value = isRecord(raw) ? raw : {};
  return {
    total: numeric(value.total),
    builtin: numeric(value.builtin),
    external: numeric(value.external),
    enabled: numeric(value.enabled),
    disabled: numeric(value.disabled),
    adminDisabled: numeric(value.adminDisabled),
    deleted: numeric(value.deleted),
    webhook: numeric(value.webhook),
    polling: numeric(value.polling),
    pendingUpdates: numeric(value.pendingUpdates),
    inFlightUpdates: numeric(value.inFlightUpdates),
    deliveryErrors: numeric(value.deliveryErrors),
  };
}

function normalizeBotPage(value: unknown): AdminBotPage {
  const page = expectPage<AdminBotItem>(value, 'bots');
  const raw = expectRecord<Record<string, unknown>>(value, 'bots');
  return {
    ...page,
    items: page.items.map((item) => normalizeBot(item, 'bots')),
    summary: normalizeSummary(raw.summary),
  };
}

function normalizeCommand(raw: AdminBotCommand): AdminBotCommand {
  return {
    command: text(raw.command),
    description: text(raw.description),
    usageSuffix: nullableText(raw.usageSuffix),
    position: numeric(raw.position),
  };
}

function normalizeDetail(value: unknown): AdminBotDetail {
  const raw = expectRecord<Record<string, unknown>>(value, 'bot detail');
  const commands = expectRecords<AdminBotCommand>(raw.commands, 'bot commands');
  return {
    bot: normalizeBot(raw.bot, 'bot detail'),
    adminDisabledBy: nullableText(raw.adminDisabledBy),
    adminDisabledByName: nullableText(raw.adminDisabledByName),
    metadataVersion: numeric(raw.metadataVersion),
    commands: commands.map(normalizeCommand),
  };
}

function DetailRow({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="bot-detail-row">
      <dt>{label}</dt>
      <dd>{children}</dd>
    </div>
  );
}

export default function BotsPage() {
  const { t } = useI18n();
  const { isAdmin, loading: sessionLoading } = useSession();
  const formatError = useApiErrorMessage();
  const toast = useToast();
  const latest = useLatestRequest();

  const [url, updateUrl] = useUrlState(BOT_URL_PARAMS);
  const page = Number(url.page);
  const selectedBotId = url.bot;

  const [data, setData] = useState<AdminBotPage | null>(null);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [failed, setFailed] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const [stale, setStale] = useState(false);
  const [updatedAt, setUpdatedAt] = useState<Date | null>(null);
  const dataRef = useRef<AdminBotPage | null>(null);
  dataRef.current = data;
  const dataKeyRef = useRef('');

  const [detail, setDetail] = useState<AdminBotDetail | null>(null);
  const [detailError, setDetailError] = useState<unknown>(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const detailSeq = useRef(0);
  const selectedBotIdRef = useRef(selectedBotId);
  selectedBotIdRef.current = selectedBotId;

  const [actionTarget, setActionTarget] = useState<{ kind: AdminBotAction; bot: AdminBotItem } | null>(null);
  const [actionBusy, setActionBusy] = useState(false);
  const [actionError, setActionError] = useState<unknown>(null);

  const searchDraft = useUrlDraft(
    url.q,
    (value) => updateUrl({ q: value, page: '0' }, { replace: true }),
    SEARCH_DEBOUNCE_MS,
  );

  const query = useMemo(
    () => adminBotsPath({
      q: url.q || undefined,
      kind: (url.kind || undefined) as AdminBotKind | undefined,
      status: (url.status || undefined) as AdminBotStatusFilter | undefined,
      delivery: (url.delivery || undefined) as AdminBotDeliveryFilter | undefined,
      page,
      size: PAGE_SIZE,
    }),
    [url.q, url.kind, url.status, url.delivery, page],
  );

  const loadDetail = useCallback((botId: string, options: { background?: boolean } = {}) => {
    const seq = ++detailSeq.current;
    if (!options.background) setDetailLoading(true);
    setDetailError(null);
    api<unknown>(adminBotDetailPath(botId))
      .then(normalizeDetail)
      .then((res) => {
        if (seq !== detailSeq.current || selectedBotIdRef.current !== botId) return;
        setDetail(res);
      })
      .catch((err) => {
        if (seq !== detailSeq.current || selectedBotIdRef.current !== botId) return;
        // A background poll keeps the last good detail visible (with the inline
        // retry notice) instead of replacing the open drawer with an error state.
        if (!options.background) setDetail(null);
        setDetailError(err ?? true);
      })
      .finally(() => {
        if (seq === detailSeq.current) setDetailLoading(false);
      });
  }, []);

  const load = useCallback(() => {
    if (!isAdmin) return;
    setFailed(false);
    setRefreshing(true);
    latest(
      api<unknown>(query).then(normalizeBotPage),
      (res, err) => {
        setRefreshing(false);
        if (res) {
          setData(res);
          dataKeyRef.current = query;
          setLoadError(null);
          setStale(false);
          setUpdatedAt(new Date());
          const totalPages = Math.max(1, Math.ceil(res.total / PAGE_SIZE));
          if (page > totalPages - 1) {
            updateUrl({ page: String(totalPages - 1) }, { replace: true });
          }
          // The 30s poll (and manual Refresh) also refreshes the open drawer so
          // status, credential badges, and action buttons never go stale.
          const selectedId = selectedBotIdRef.current;
          if (selectedId) loadDetail(selectedId, { background: true });
        } else {
          setLoadError(err ?? true);
          // Same rule as the sibling queues: only a failed refresh of the
          // query whose rows are on screen may mark those rows stale.
          if (dataKeyRef.current === query) {
            setStale(true);
          } else {
            setStale(false);
            setFailed(true);
          }
        }
      },
    );
  }, [isAdmin, query, latest, page, updateUrl, loadDetail]);

  useEffect(() => {
    if (!sessionLoading && isAdmin) load();
  }, [sessionLoading, isAdmin, load]);
  useVisiblePolling(load, POLL_MS);

  useEffect(() => {
    if (sessionLoading || !isAdmin) return;
    if (!selectedBotId) {
      detailSeq.current += 1;
      setDetail(null);
      setDetailError(null);
      setDetailLoading(false);
      setActionTarget(null);
      setActionError(null);
      return;
    }
    setDetail(null);
    loadDetail(selectedBotId);
  }, [sessionLoading, isAdmin, selectedBotId, loadDetail]);

  const filtered = url.q !== '' || url.kind !== '' || url.status !== '' || url.delivery !== '';
  const totalPages = data ? Math.max(1, Math.ceil(data.total / PAGE_SIZE)) : 1;

  const clearFilters = () => {
    searchDraft.reset('');
    updateUrl({ q: '', kind: '', status: '', delivery: '', page: '0', bot: '' }, { replace: true });
  };

  const openAction = (kind: AdminBotAction, bot: AdminBotItem) => {
    setActionError(null);
    setActionTarget({ kind, bot });
  };

  const runAction = async (reason: string) => {
    if (!actionTarget || actionBusy) return;
    const { kind, bot } = actionTarget;
    const targetId = bot.id;
    setActionBusy(true);
    setActionError(null);
    try {
      const result = normalizeDetail(await api<unknown>(adminBotActionPath(targetId, kind), {
        method: 'POST',
        body: { reason },
        noStore: true,
      }));
      if (selectedBotIdRef.current === targetId) setDetail(result);
      setData((prev) => (prev
        ? { ...prev, items: prev.items.map((item) => (item.id === result.bot.id ? result.bot : item)) }
        : prev));
      toast.show(t(ACTION_KEYS[kind].toast, { username: result.bot.username }));
      setActionTarget((cur) => (cur?.bot.id === targetId && cur.kind === kind ? null : cur));
      load();
    } catch (err) {
      if (selectedBotIdRef.current === targetId) setActionError(err ?? true);
    } finally {
      setActionBusy(false);
    }
  };

  if (sessionLoading) return <Loading />;
  if (!isAdmin) {
    return (
      <div className="empty" role="status">
        <div className="state-icon" aria-hidden="true">!</div>
        <p className="state-title">{t('bots.adminOnly.title')}</p>
        <p className="state-hint">{t('bots.adminOnly.hint')}</p>
      </div>
    );
  }

  const summary = data?.summary;
  const summaryCards: { key: StringKey; value: number; tone?: string }[] = summary
    ? [
        { key: 'bots.summary.total', value: summary.total },
        { key: 'bots.summary.enabled', value: summary.enabled },
        { key: 'bots.summary.disabled', value: summary.disabled },
        { key: 'bots.summary.adminDisabled', value: summary.adminDisabled, tone: summary.adminDisabled > 0 ? 'critical' : undefined },
        { key: 'bots.summary.deliveryErrors', value: summary.deliveryErrors, tone: summary.deliveryErrors > 0 ? 'critical' : undefined },
        { key: 'bots.summary.pendingUpdates', value: summary.pendingUpdates },
        { key: 'bots.summary.external', value: summary.external },
        { key: 'bots.summary.builtin', value: summary.builtin },
        { key: 'bots.summary.webhook', value: summary.webhook },
        { key: 'bots.summary.polling', value: summary.polling },
      ]
    : [];

  const actionCopy = actionTarget ? ACTION_KEYS[actionTarget.kind] : null;
  const selectedBot = detail?.bot ?? null;
  const detailAllowsActions = selectedBot !== null
    && selectedBot.kind === 'EXTERNAL'
    && !selectedBot.deleted;
  const selectedStatus = selectedBot ? botStatus(selectedBot) : null;
  const selectedDeliveryError = selectedBot ? hasDeliveryError(selectedBot.delivery) : false;

  return (
    <>
      <RefreshControl
        updatedAt={updatedAt}
        onRefresh={load}
        refreshing={refreshing}
        stale={stale}
      />

      {summaryCards.length > 0 && (
        <dl className="bot-kpis" aria-label={t('nav.bots')}>
          {summaryCards.map((card) => (
            <div className="bot-kpi" key={card.key}>
              <dt>{t(card.key)}</dt>
              <dd>
                {card.tone && card.value > 0 ? (
                  <Chip tone={card.tone}>{fmtNum(card.value)}</Chip>
                ) : (
                  fmtNum(card.value)
                )}
              </dd>
            </div>
          ))}
        </dl>
      )}

      <div className="filters">
        <label className="filter-field bot-search">
          <span>{t('bots.search.label')}</span>
          <input
            className="input"
            type="search"
            maxLength={64}
            placeholder={t('bots.search.placeholder')}
            value={searchDraft.value}
            onChange={(e) => searchDraft.setValue(e.target.value)}
          />
        </label>
        <label className="filter-field">
          <span>{t('bots.filter.kind')}</span>
          <select
            className="select"
            value={url.kind}
            onChange={(e) => updateUrl({ kind: e.target.value, page: '0' })}
          >
            <option value="">{t('bots.filter.allKinds')}</option>
            <option value="BUILTIN">{t('bots.kind.BUILTIN')}</option>
            <option value="EXTERNAL">{t('bots.kind.EXTERNAL')}</option>
          </select>
        </label>
        <label className="filter-field">
          <span>{t('bots.filter.status')}</span>
          <select
            className="select"
            value={url.status}
            onChange={(e) => updateUrl({ status: e.target.value, page: '0' })}
          >
            <option value="">{t('bots.filter.allStatuses')}</option>
            {(['ACTIVE', 'DISABLED', 'ADMIN_DISABLED', 'DELETED'] as const).map((value) => (
              <option key={value} value={value}>{t(STATUS_KEYS[value])}</option>
            ))}
          </select>
        </label>
        <label className="filter-field">
          <span>{t('bots.filter.delivery')}</span>
          <select
            className="select"
            value={url.delivery}
            onChange={(e) => updateUrl({ delivery: e.target.value, page: '0' })}
          >
            <option value="">{t('bots.filter.allDeliveries')}</option>
            {(['POLLING', 'WEBHOOK', 'ERROR'] as const).map((value) => (
              <option key={value} value={value}>{t(DELIVERY_KEYS[value])}</option>
            ))}
          </select>
        </label>
        {filtered && (
          <button type="button" className="btn ghost" onClick={clearFilters}>
            {t('common.filters.clear')}
          </button>
        )}
      </div>

      {failed && (!data || !stale) ? (
        <ErrorBlock onRetry={load} error={loadError} retrying={refreshing} />
      ) : !data ? (
        <Loading />
      ) : data.items.length === 0 ? (
        <Empty hint={filtered ? t('bots.empty.hint') : undefined} onClearFilters={filtered ? clearFilters : undefined} />
      ) : (
        <>
          {failed && (
            <div className="form-error" role="alert">
              {formatError(loadError)}{' '}
              <button type="button" className="btn ghost sm" onClick={load}>
                {t('common.retry')}
              </button>
            </div>
          )}
          <div className="table-wrap responsive-cards bots-table" aria-busy={refreshing || undefined}>
            <table>
              <thead>
                <tr>
                  <th scope="col">{t('bots.col.bot')}</th>
                  <th scope="col">{t('bots.col.owner')}</th>
                  <th scope="col">{t('bots.col.status')}</th>
                  <th scope="col">{t('bots.col.delivery')}</th>
                  <th scope="col" className="col-opt">{t('bots.col.activity')}</th>
                  <th scope="col">{t('bots.col.created')}</th>
                  <th scope="col" className="col-actions">{t('common.actions')}</th>
                </tr>
              </thead>
              <tbody>
                {data.items.map((bot) => {
                  const status = botStatus(bot);
                  const deliveryError = hasDeliveryError(bot.delivery);
                  return (
                    <tr className="plain" key={bot.id}>
                      <td data-label={t('bots.col.bot')}>
                        <div className="bot-identity">
                          <strong>{bot.displayName}</strong>
                          <span className="mono muted">@{bot.username}</span>
                          <Chip tone={bot.kind === 'BUILTIN' ? 'low' : 'medium'}>
                            {t(KIND_KEYS[bot.kind])}
                          </Chip>
                        </div>
                      </td>
                      <td data-label={t('bots.col.owner')}>
                        {bot.ownerId ? (
                          <Link className="row-link" to={`/users?userId=${encodeURIComponent(bot.ownerId)}`}>
                            {bot.ownerDisplayName || bot.ownerId}
                          </Link>
                        ) : (
                          <span className="muted">{t('bots.owner.builtin')}</span>
                        )}
                      </td>
                      <td data-label={t('bots.col.status')}>
                        <Chip tone={statusTone(status)}>{t(STATUS_KEYS[status])}</Chip>
                      </td>
                      <td data-label={t('bots.col.delivery')}>
                        <div>
                          {t('bots.delivery.modePending', {
                            mode: t(DELIVERY_KEYS[bot.delivery.mode]),
                            pending: fmtNum(bot.delivery.pendingUpdateCount),
                          })}
                        </div>
                        {deliveryError && (
                          <Chip tone="critical">
                            {t('bots.delivery.lastError', { code: bot.delivery.lastErrorCode || 'ERROR' })}
                          </Chip>
                        )}
                      </td>
                      <td data-label={t('bots.col.activity')} className="col-opt">
                        {t('bots.activity.value', {
                          installs: fmtNum(bot.installCount),
                          commands: fmtNum(bot.commandCount),
                        })}
                      </td>
                      <td data-label={t('bots.col.created')} className="col-time">
                        {fmtTime(bot.createdAt)}
                      </td>
                      <td data-label={t('common.actions')} className="col-actions">
                        <button
                          type="button"
                          className="btn ghost sm"
                          onClick={() => updateUrl({ bot: bot.id })}
                        >
                          {t('bots.action.inspect')}
                        </button>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
          <Pager
            page={page}
            totalPages={totalPages}
            onPage={(next) => updateUrl({ page: String(next) })}
          />
        </>
      )}

      {selectedBotId && (
        <Drawer
          title={selectedBot ? selectedBot.displayName : t('bots.detail.title')}
          sub={selectedBot ? t('bots.detail.subtitle', {
            username: selectedBot.username,
            kind: t(KIND_KEYS[selectedBot.kind]),
          }) : undefined}
          onClose={() => updateUrl({ bot: '' }, { replace: true })}
        >
          {detailLoading && !detail ? (
            <Loading />
          ) : detailError !== null && !detail ? (
            <ErrorBlock error={detailError} onRetry={() => loadDetail(selectedBotId)} />
          ) : detail && selectedBot && selectedStatus ? (
            <>
              <div className="bot-chip-row">
                <Chip tone={statusTone(selectedStatus)}>{t(STATUS_KEYS[selectedStatus])}</Chip>
                <Chip tone={selectedBot.credentialActive ? 'success' : 'low'}>
                  {selectedBot.credentialActive ? t('bots.detail.active') : t('bots.detail.inactive')}
                </Chip>
              </div>

              {detailError !== null && (
                <div className="form-error" role="alert">
                  {formatError(detailError)}{' '}
                  <button type="button" className="btn ghost sm" onClick={() => loadDetail(selectedBotId)}>
                    {t('common.retry')}
                  </button>
                </div>
              )}

              {selectedBot.adminDisabled && (
                <section className="bot-block" aria-label={t('bots.detail.adminBlock')}>
                  <h3>{t('bots.detail.adminBlock')}</h3>
                  <dl className="bot-detail-list">
                    <DetailRow label={t('bots.detail.blockedReason')}>
                      {selectedBot.adminDisabledReason || '-'}
                    </DetailRow>
                    <DetailRow label={t('bots.detail.blockedBy')}>
                      {detail.adminDisabledByName || detail.adminDisabledBy || '-'}
                    </DetailRow>
                    <DetailRow label={t('bots.detail.blockedAt')}>
                      {fmtTime(selectedBot.adminDisabledAt)}
                    </DetailRow>
                  </dl>
                </section>
              )}

              <section>
                <h3>{t('bots.detail.overview')}</h3>
                <p className="bot-description">
                  {selectedBot.description || t('bots.detail.noDescription')}
                </p>
                <dl className="bot-detail-list">
                  <DetailRow label={t('bots.detail.owner')}>
                    {selectedBot.ownerId ? (
                      <Link to={`/users?userId=${encodeURIComponent(selectedBot.ownerId)}`}>
                        {selectedBot.ownerDisplayName || selectedBot.ownerId}
                      </Link>
                    ) : (
                      t('bots.owner.builtin')
                    )}
                  </DetailRow>
                  {selectedBot.ownerEmail && (
                    <DetailRow label={t('bots.detail.ownerEmail')}>{selectedBot.ownerEmail}</DetailRow>
                  )}
                  <DetailRow label={t('bots.detail.created')}>{fmtTime(selectedBot.createdAt)}</DetailRow>
                  <DetailRow label={t('bots.detail.metadataVersion')}>
                    {fmtNum(detail.metadataVersion)}
                  </DetailRow>
                  <DetailRow label={t('bots.col.activity')}>
                    {t('bots.activity.value', {
                      installs: fmtNum(selectedBot.installCount),
                      commands: fmtNum(selectedBot.commandCount),
                    })}
                  </DetailRow>
                </dl>
              </section>

              <section>
                <h3>{t('bots.detail.delivery')}</h3>
                <dl className="bot-detail-list">
                  <DetailRow label={t('bots.detail.mode')}>
                    <Chip tone={selectedBot.delivery.mode === 'WEBHOOK' ? 'medium' : 'low'}>
                      {t(DELIVERY_KEYS[selectedBot.delivery.mode])}
                    </Chip>
                  </DetailRow>
                  {selectedBot.delivery.mode === 'WEBHOOK' && (
                    <>
                      <DetailRow label={t('bots.detail.endpoint')}>
                        <span className="mono bot-break">
                          {selectedBot.delivery.webhookEndpoint || '-'}
                        </span>
                      </DetailRow>
                      <DetailRow label={t('bots.detail.secret')}>
                        {selectedBot.delivery.secretConfigured
                          ? t('bots.detail.secretConfigured')
                          : t('bots.detail.secretMissing')}
                      </DetailRow>
                      {!selectedBot.delivery.secretConfigured && (
                        <div className="form-error" role="status">
                          {t('bots.detail.pausedNoSecret')}
                        </div>
                      )}
                    </>
                  )}
                  {selectedBot.delivery.mode === 'POLLING' && (
                    <DetailRow label={t('bots.detail.endpoint')}>
                      {t('bots.detail.endpointPolling')}
                    </DetailRow>
                  )}
                  <DetailRow label={t('bots.detail.pending')}>
                    {fmtNum(selectedBot.delivery.pendingUpdateCount)}
                  </DetailRow>
                  <DetailRow label={t('bots.detail.inFlight')}>
                    {fmtNum(selectedBot.delivery.inFlightUpdateCount)}
                  </DetailRow>
                  <DetailRow label={t('bots.detail.lastSuccess')}>
                    {fmtTime(selectedBot.delivery.lastSuccessAt)}
                  </DetailRow>
                  <DetailRow label={t('bots.detail.lastError')}>
                    {selectedBot.delivery.lastErrorAt ? (
                      <span>
                        {selectedBot.delivery.lastErrorCode || '-'} · {fmtTime(selectedBot.delivery.lastErrorAt)}
                      </span>
                    ) : (
                      '-'
                    )}
                  </DetailRow>
                  <DetailRow label={t('bots.detail.nextRetry')}>
                    {fmtTime(selectedBot.delivery.nextRetryAt)}
                  </DetailRow>
                  <DetailRow label={t('bots.detail.generation')}>
                    {fmtNum(selectedBot.delivery.generation)}
                  </DetailRow>
                </dl>
                {selectedDeliveryError && (
                  <div className="form-error" role="status">
                    {t('bots.delivery.lastError', {
                      code: selectedBot.delivery.lastErrorCode || 'ERROR',
                    })}
                  </div>
                )}
              </section>

              <section>
                <h3>{t('bots.detail.credentials')}</h3>
                <dl className="bot-detail-list">
                  <DetailRow label={t('bots.detail.tokenActive')}>
                    {selectedBot.credentialActive
                      ? t('bots.detail.active')
                      : t('bots.detail.inactive')}
                  </DetailRow>
                  <DetailRow label={t('bots.detail.credentialGeneration')}>
                    {fmtNum(selectedBot.credentialGeneration)}
                  </DetailRow>
                </dl>
              </section>

              <section>
                <h3>{t('bots.detail.commands')}</h3>
                {detail.commands.length === 0 ? (
                  <p className="muted">{t('bots.detail.commandsEmpty')}</p>
                ) : (
                  <ul className="bot-command-list">
                    {detail.commands.map((command) => (
                      <li key={command.command}>
                        <code>/{command.command}{command.usageSuffix || ''}</code>
                        <span className="muted">{command.description}</span>
                      </li>
                    ))}
                  </ul>
                )}
              </section>

              {detailAllowsActions && (
                <section className="bot-actions">
                  <div className="action-row">
                    {selectedBot.adminDisabled ? (
                      <button
                        type="button"
                        className="btn primary"
                        onClick={() => openAction('enable', selectedBot)}
                      >
                        {t('bots.action.enable')}
                      </button>
                    ) : (
                      <button
                        type="button"
                        className="btn danger"
                        onClick={() => openAction('disable', selectedBot)}
                      >
                        {t('bots.action.disable')}
                      </button>
                    )}
                    {selectedBot.credentialActive && (
                      <button
                        type="button"
                        className="btn ghost"
                        onClick={() => openAction('revoke-credentials', selectedBot)}
                      >
                        {t('bots.action.revoke')}
                      </button>
                    )}
                  </div>
                  <p className="muted meta-copy">{t('bots.action.reauthNote')}</p>
                </section>
              )}
            </>
          ) : (
            <Loading />
          )}
        </Drawer>
      )}

      {actionTarget && actionCopy && (
        <ConfirmDialog
          title={t(actionCopy.title, { username: actionTarget.bot.username })}
          requireReason
          maxReasonLength={500}
          confirmDanger={actionCopy.danger}
          busy={actionBusy}
          onConfirm={(reason) => void runAction(reason)}
          onCancel={() => {
            if (actionBusy) return;
            setActionError(null);
            setActionTarget(null);
          }}
        >
          <p>{t(actionCopy.body, { username: actionTarget.bot.username })}</p>
          {actionError !== null && (
            <div className="form-error" role="alert">{formatError(actionError)}</div>
          )}
        </ConfirmDialog>
      )}

      <Toast message={toast.message} />
    </>
  );
}
