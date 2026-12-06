import { useCallback, useEffect, useMemo, useState } from 'react';
import { api, type AuditEntry, type Page } from '../api';
import { ROLE_KEYS, labelFromMap, useI18n } from '../i18n';
import { useDebouncedValue, useLatestRequest } from '../lib/async';
import { Chip, Empty, ErrorBlock, Loading, Pager, fmtTime, truncateJson } from '../components/ui';

const PAGE_SIZE = 25;
const SEARCH_DEBOUNCE_MS = 300;
// The server binds this filter as a UUID; anything else is a 400 that would
// wipe the table. The input stays free-form (a user types the id gradually),
// but only a complete UUID is sent.
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export default function AuditPage() {
  const { t } = useI18n();
  const [actor, setActor] = useState('');
  const [action, setAction] = useState('');
  const [target, setTarget] = useState('');
  const [page, setPage] = useState(0);
  const [data, setData] = useState<Page<AuditEntry> | null>(null);
  const [failed, setFailed] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const [loadError, setLoadError] = useState<unknown>(null);
  const actorInput = useDebouncedValue(actor, SEARCH_DEBOUNCE_MS);
  const actionInput = useDebouncedValue(action, SEARCH_DEBOUNCE_MS);
  const targetInput = useDebouncedValue(target, SEARCH_DEBOUNCE_MS);
  const latest = useLatestRequest();
  const actorTrimmed = actor.trim();
  const actorInvalid = actorTrimmed.length > 0 && !UUID_RE.test(actorTrimmed);
  const actorApplied = UUID_RE.test(actorInput.trim());

  const params = useMemo(() => {
    const q = new URLSearchParams();
    const actorId = actorInput.trim();
    if (UUID_RE.test(actorId)) q.set('actorId', actorId);
    if (actionInput.trim()) q.set('action', actionInput.trim());
    if (targetInput.trim()) q.set('targetId', targetInput.trim());
    q.set('page', String(page));
    q.set('size', String(PAGE_SIZE));
    return q.toString();
  }, [actorInput, actionInput, targetInput, page]);

  const load = useCallback(() => {
    setFailed(false);
    setRefreshing(true);
    latest(api<Page<AuditEntry>>(`/api/v1/admin/audit?${params}`), (data, err) => {
      setRefreshing(false);
      if (data) {
        setData(data);
        setLoadError(null);
      } else {
        setLoadError(err);
        setFailed(true);
      }
    });
  }, [params, latest]);

  useEffect(() => {
    load();
  }, [load]);

  const totalPages = data ? Math.max(1, Math.ceil(data.total / PAGE_SIZE)) : 1;

  return (
    <>
      <div className="filters">
        <label className="filter-field">
          <span>{t('audit.filter.actor')}</span>
          <input
            className="input mono"
            placeholder={t('audit.filter.actor')}
            aria-label={t('audit.filter.actor')}
            aria-invalid={actorInvalid || undefined}
            aria-describedby={actorInvalid ? 'audit-actor-invalid audit-actor-hint' : 'audit-actor-hint'}
            value={actor}
            onChange={(e) => {
              setActor(e.target.value);
              setPage(0);
            }}
          />
          {actorInvalid && (
            <span className="form-error" id="audit-actor-invalid" role="alert">
              {t('audit.filter.actorInvalid')}
            </span>
          )}
          <span className="filter-field-hint" id="audit-actor-hint">
            {t('audit.filter.actorHint')}
          </span>
        </label>
        <label className="filter-field">
          <span>{t('audit.filter.action')}</span>
          <input
            className="input"
            placeholder={t('audit.filter.action')}
            aria-label={t('audit.filter.action')}
            value={action}
            onChange={(e) => {
              setAction(e.target.value);
              setPage(0);
            }}
          />
        </label>
        <label className="filter-field">
          <span>{t('audit.filter.target')}</span>
          <input
            className="input"
            placeholder={t('audit.filter.target')}
            aria-label={t('audit.filter.target')}
            value={target}
            onChange={(e) => {
              setTarget(e.target.value);
              setPage(0);
            }}
          />
        </label>
      </div>

      {failed ? (
        <ErrorBlock onRetry={load} error={loadError} />
      ) : !data ? (
        <Loading />
      ) : data.items.length === 0 ? (
        <Empty
          title={!(actorApplied || action || target) ? t('audit.empty.title') : undefined}
          hint={actorApplied || action || target ? t('common.empty.filtered') : t('audit.empty.hint')}
          onClearFilters={
            actor || action || target
              ? () => {
                  setActor('');
                  setAction('');
                  setTarget('');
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
                  <th scope="col">{t('audit.col.time')}</th>
                  <th scope="col" className="col-lo">{t('audit.col.actor')}</th>
                  <th scope="col">{t('audit.col.action')}</th>
                  <th scope="col" className="col-lo">{t('audit.col.target')}</th>
                  <th scope="col" className="col-lo">{t('audit.col.reason')}</th>
                  <th scope="col" className="col-lo">{t('audit.col.detail')}</th>
                </tr>
              </thead>
              <tbody>
                {data.items.map((e) => (
                  <tr className="plain" key={e.id}>
                    <td data-label={t('audit.col.time')} className="col-time">{fmtTime(e.createdAt)}</td>
                    <td data-label={t('audit.col.actor')} className="col-lo">
                      <div className="mono micro-copy">{e.actorId}</div>
                      <Chip>{labelFromMap(ROLE_KEYS, e.actorRole, t)}</Chip>
                    </td>
                    <td data-label={t('audit.col.action')}>
                      <Chip tone={e.action.endsWith('_DENIED') ? 'high' : undefined}>
                        {e.action}
                      </Chip>
                    </td>
                    <td data-label={t('audit.col.target')} className="col-lo">
                      <div>{e.targetType}</div>
                      {e.targetId && (
                        <div className="muted mono micro-copy">{e.targetId}</div>
                      )}
                    </td>
                    <td data-label={t('audit.col.reason')} className="truncate col-lo" title={e.reason ?? undefined}>
                      {e.reason ?? '—'}
                    </td>
                    <td
                      className="muted mono micro-copy col-lo"
                      data-label={t('audit.col.detail')}
                      style={{ maxWidth: 240 }}
                      title={e.detail ? JSON.stringify(e.detail) : undefined}
                    >
                      {e.detail ? truncateJson(JSON.stringify(e.detail), 36) : '—'}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <Pager page={page} totalPages={totalPages} onPage={setPage} />
        </>
      )}
    </>
  );
}
