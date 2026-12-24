import { useCallback, useEffect, useRef, useState } from 'react';
import {
  api,
  safetySignalsPath,
  type AdminSafetySignal,
  type Page,
} from '../api';
import { ALERT_CATEGORY_KEYS, useI18n } from '../i18n';
import { useLatestRequest } from '../lib/async';
import { parseDateTimeLocal } from '../lib/datetime';
import { expectPage } from '../lib/shape';
import { Chip, Empty, ErrorBlock, Loading, Pager, fmtTime, useApiErrorMessage } from './ui';

const PAGE_SIZE = 25;
const CATEGORIES = Object.keys(ALERT_CATEGORY_KEYS);

/**
 * ADMIN-only paged browser over reference-only message safety signals. The
 * endpoint never returns message content, sender, or message ids; the panel is
 * collapsed until opened so unrelated alert triage does not fetch it.
 */
export default function SafetySignalsPanel() {
  const { t } = useI18n();
  const formatError = useApiErrorMessage();
  const latest = useLatestRequest();
  const [open, setOpen] = useState(false);
  const [category, setCategory] = useState('');
  const [fromValue, setFromValue] = useState('');
  const [toValue, setToValue] = useState('');
  const [page, setPage] = useState(0);
  const [data, setData] = useState<Page<AdminSafetySignal> | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [failed, setFailed] = useState(false);
  const dataRef = useRef<Page<AdminSafetySignal> | null>(null);
  dataRef.current = data;

  const fromParsed = parseDateTimeLocal(fromValue);
  const toParsed = parseDateTimeLocal(toValue);
  const fromIso = fromParsed.iso;
  const toIso = toParsed.iso;
  const dateRangeInvalid = Boolean(
    fromParsed.invalid || toParsed.invalid || (fromIso && toIso && fromIso > toIso),
  );

  const load = useCallback(() => {
    if (!open || dateRangeInvalid) return;
    setFailed(false);
    setLoading(true);
    setError(null);
    latest(
      api<unknown>(safetySignalsPath({
        category: category || undefined,
        from: fromIso ?? undefined,
        to: toIso ?? undefined,
        page,
        size: PAGE_SIZE,
      }), { noStore: true }).then((res) => expectPage<AdminSafetySignal>(res, 'safety signals')),
      (res, err) => {
        setLoading(false);
        if (res) {
          setData(res);
          setFailed(false);
          setError(null);
          const totalPages = Math.max(1, Math.ceil(res.total / PAGE_SIZE));
          if (res.items.length === 0 && page > 0) {
            setPage(totalPages - 1);
          } else if (page > totalPages - 1) {
            setPage(totalPages - 1);
          }
        } else {
          setError(err);
          if (!dataRef.current) setFailed(true);
        }
      },
    );
  }, [open, dateRangeInvalid, category, fromIso, toIso, page, latest]);

  useEffect(() => {
    if (!open) return;
    if (dateRangeInvalid) {
      setLoading(false);
      setFailed(false);
      return;
    }
    load();
  }, [open, dateRangeInvalid, load]);

  const clearResult = () => {
    setData(null);
    setError(null);
    setFailed(false);
    setLoading(true);
  };

  const categoryLabel = (value: string): string => {
    const key = ALERT_CATEGORY_KEYS[value];
    return key ? t(key) : value;
  };

  const filtered = Boolean(category || fromValue || toValue);
  const totalPages = data ? Math.max(1, Math.ceil(data.total / PAGE_SIZE)) : 1;

  return (
    <details
      className="card audit-panel safety-signals-browser"
      onToggle={(e) => setOpen(e.currentTarget.open)}
    >
      <summary>{t('safetySignals.browse')}</summary>
      {open && (
        <>
          <p className="muted meta-copy">{t('safetySignals.notice')}</p>
          <div className="filters">
            <label className="filter-field">
              <span>{t('safetySignals.filter.category')}</span>
              <select
                className="select"
                aria-label={t('safetySignals.filter.category')}
                value={category}
                onChange={(e) => {
                  clearResult();
                  setCategory(e.target.value);
                  setPage(0);
                }}
              >
                <option value="">{t('common.all')}</option>
                {CATEGORIES.map((value) => (
                  <option key={value} value={value}>{categoryLabel(value)}</option>
                ))}
              </select>
            </label>
            <label className="filter-field">
              <span>{t('safetySignals.filter.from')}</span>
              <input
                className="input"
                type="datetime-local"
                aria-label={t('safetySignals.filter.from')}
                aria-invalid={(fromParsed.invalid || dateRangeInvalid) || undefined}
                aria-describedby={dateRangeInvalid ? 'safety-signals-date-error' : undefined}
                value={fromValue}
                onChange={(e) => {
                  clearResult();
                  setFromValue(e.target.value);
                  setPage(0);
                }}
              />
            </label>
            <label className="filter-field">
              <span>{t('safetySignals.filter.to')}</span>
              <input
                className="input"
                type="datetime-local"
                aria-label={t('safetySignals.filter.to')}
                aria-invalid={(toParsed.invalid || dateRangeInvalid) || undefined}
                aria-describedby={dateRangeInvalid ? 'safety-signals-date-error' : undefined}
                value={toValue}
                onChange={(e) => {
                  clearResult();
                  setToValue(e.target.value);
                  setPage(0);
                }}
              />
            </label>
            {dateRangeInvalid && (
              <span className="form-error" id="safety-signals-date-error" role="alert">
                {t('alerts.filter.dateInvalid')}
              </span>
            )}
            <button
              type="button"
              className="btn ghost"
              onClick={load}
              disabled={loading || dateRangeInvalid}
            >
              {t('safetySignals.refresh')}
            </button>
          </div>
          {dateRangeInvalid ? (
            <Empty title={t('common.dateRange.title')} hint={t('common.dateRange.hint')} />
          ) : failed && !data ? (
            <ErrorBlock error={error} onRetry={load} retrying={loading} />
          ) : loading && !data ? (
            <Loading />
          ) : data ? (
            <>
              {error !== null && (
                <div className="form-error" role="alert">
                  <span>{formatError(error)}</span>{' '}
                  <button
                    type="button"
                    className="btn ghost sm"
                    onClick={load}
                    disabled={loading}
                  >
                    {t('common.retry')}
                  </button>
                </div>
              )}
              {data.items.length === 0 ? (
                <Empty
                  title={t('safetySignals.empty')}
                  hint={filtered ? t('common.empty.filtered') : t('safetySignals.emptyHint')}
                />
              ) : (
                <>
                  <div className="table-wrap responsive-cards" aria-busy={loading || undefined}>
                    <table>
                      <thead>
                        <tr>
                          <th scope="col">{t('safetySignals.col.reference')}</th>
                          <th scope="col">{t('safetySignals.col.category')}</th>
                          <th scope="col">{t('safetySignals.col.created')}</th>
                          <th scope="col">{t('safetySignals.col.expires')}</th>
                        </tr>
                      </thead>
                      <tbody>
                        {data.items.map((item) => (
                          <tr className="plain" key={item.reference}>
                            <td data-label={t('safetySignals.col.reference')}>
                              <code dir="ltr">{item.reference}</code>
                            </td>
                            <td data-label={t('safetySignals.col.category')}>
                              <Chip tone="high">{categoryLabel(item.category)}</Chip>
                            </td>
                            <td data-label={t('safetySignals.col.created')} className="col-time">
                              <time dateTime={item.createdAt}>{fmtTime(item.createdAt)}</time>
                            </td>
                            <td data-label={t('safetySignals.col.expires')} className="col-time">
                              <time dateTime={item.expiresAt}>{fmtTime(item.expiresAt)}</time>
                            </td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                  <Pager
                    page={page}
                    totalPages={totalPages}
                    onPage={(next) => {
                      const target = Math.max(0, next);
                      if (target === page) return;
                      // Clear the current page before requesting the next so
                      // the pager never labels page N rows as the new page.
                      clearResult();
                      setPage(target);
                    }}
                  />
                </>
              )}
            </>
          ) : null}
        </>
      )}
    </details>
  );
}
