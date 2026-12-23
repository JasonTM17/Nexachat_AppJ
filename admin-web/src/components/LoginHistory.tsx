import { useRef, useState } from 'react';
import { api } from '../api';
import { useI18n } from '../i18n';
import { useLatestRequest } from '../lib/async';
import { expectRecord, expectRecords } from '../lib/shape';
import { Chip, ErrorBlock, Loading, fmtTime } from './ui';

type Login = {
  id: string;
  occurredAt: string;
  method: 'PHONE' | 'EMAIL' | 'GOOGLE';
  registration: boolean;
  ip: string | null;
};

type Match = {
  userId: string;
  displayName: string;
  suspended: boolean;
  registeredHere: boolean;
  occurrences: number;
  firstSeen: string;
  lastSeen: string;
};

type Results = { items: (Login | Match)[]; hasMore: boolean };
const purposes = ['FRAUD', 'IMPERSONATION', 'HARASSMENT', 'SECURITY'] as const;

function normalizeResults(value: unknown): Results {
  const data = expectRecord<Partial<Results>>(value, 'login history');
  return {
    items: expectRecords<Login | Match>(data.items, 'login history'),
    hasMore: data.hasMore === true,
  };
}

export default function LoginHistory({ userId, onOpen }: { userId: string; onOpen: (id: string) => void }) {
  const { t } = useI18n();
  const latest = useLatestRequest();
  const heading = useRef<HTMLHeadingElement>(null);
  const [purpose, setPurpose] = useState('');
  const [days, setDays] = useState(7);
  const [anchor, setAnchor] = useState<Login | null>(null);
  const [historyPage, setHistoryPage] = useState(0);
  const [page, setPage] = useState(0);
  const [results, setResults] = useState<Results | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);

  function hide() {
    latest.cancel();
    setBusy(false);
    setAnchor(null);
    setResults(null);
    setError(null);
  }

  function load(next: number, source: Login | null) {
    if (!purpose) return;
    // Pager, retry and compare controls unmount during a read. Move focus
    // before the request so a late response never interrupts another task.
    heading.current?.focus({ preventScroll: true });
    heading.current?.scrollIntoView?.({ block: 'start' });
    setAnchor(source);
    if (!source) setHistoryPage(next);
    setPage(next);
    setBusy(true);
    setError(null);
    setResults(null);
    const suffix = source ? '/' + source.id + '/shared-ip' : '';
    latest(
      api<unknown>('/api/v1/admin/users/' + userId + '/login-history' + suffix, {
        method: 'POST', body: { purpose, days, page: next },
      }).then(normalizeResults),
      (data, err) => {
        setBusy(false);
        if (data) setResults(data);
        else setError(err);
      },
    );
  }

  return (
    <section className="login-history">
      <h3 ref={heading} tabIndex={-1}>{t('history.title')}</h3>
      <p className="muted">{t('history.notice')}</p>
      <div className="action-row login-filters">
        <label htmlFor="login-reason">{t('history.purpose')}</label>
        <select id="login-reason" className="select login-reason-select" value={purpose}
          onChange={(e) => { hide(); setPurpose(e.target.value); }}>
          <option value="">{t('history.purpose')}</option>
          {purposes.map((key) => <option key={key} value={key}>{t(`history.${key}`)}</option>)}
        </select>
        <label htmlFor="login-range">{t('history.range')}</label>
        <select id="login-range" className="select" value={days}
          onChange={(e) => { hide(); setDays(Number(e.target.value)); }}>
          {[1, 7, 30].map((n) => <option key={n} value={n}>{n === 1 ? t('history.day') : t('history.days', { n })}</option>)}
        </select>
        {busy || results || error !== null ? (
          <button className="btn ghost sm" onClick={hide}>{t('history.hide')}</button>
        ) : (
          <button className="btn primary sm" disabled={!purpose} onClick={() => load(0, null)}>{t('history.show')}</button>
        )}
      </div>
      {anchor && (
        <div className="login-anchor">
          <button className="btn ghost sm" onClick={() => load(historyPage, null)}>← {t('history.title')}</button>
          <strong>{t('history.shared')}</strong>
          <code dir="ltr">{anchor.ip}</code>
          <span>{t('history.caution')}</span>
        </div>
      )}
      {busy && <Loading />}
      {error !== null && <ErrorBlock error={error} onRetry={() => load(page, anchor)} />}
      {results && (
        <div aria-live="polite">
          {!results.items.length && <p>{t(anchor ? 'history.noMatches' : 'history.empty')}</p>}
          {results.items.map((row) => 'method' in row ? (
            <article key={row.id}>
              <div className="login-event">
                <Chip tone={row.registration ? 'medium' : 'low'}>{t(row.registration ? 'history.registration' : 'history.login')}</Chip>
                <time dateTime={row.occurredAt}>{fmtTime(row.occurredAt)}</time>
              </div>
              <strong>{t(`history.${row.method}`)}</strong>
              {row.ip ? <code dir="ltr">{row.ip}</code> : <span className="muted">{t('history.unknown')}</span>}
              {row.ip && <button className="btn ghost sm" onClick={() => load(0, row)}>{t('history.shared')}</button>}
            </article>
          ) : (
            <article key={row.userId}>
              <strong dir="auto">{row.displayName}</strong>
              <code dir="ltr">{row.userId}</code>
              <div>
                {row.registeredHere && <Chip>{t('history.createdHere')}</Chip> }
                {row.suspended && <Chip tone="high">{t('users.status.suspended')}</Chip>}
              </div>
              <span>{t('history.count', { n: row.occurrences })}</span>
              <span>{fmtTime(row.firstSeen)}{row.firstSeen !== row.lastSeen && ' – ' + fmtTime(row.lastSeen)}</span>
              <button className="btn ghost sm" onClick={() => onOpen(row.userId)}>{t('history.account')}</button>
            </article>
          ))}
          {(page > 0 || results.hasMore) && (
            <nav className="pager" aria-label={t('common.pagination')}>
              <button className="btn ghost sm" disabled={!page} onClick={() => load(page - 1, anchor)}>{t('common.page.prev')}</button>
              <span>{t('history.page', { n: page + 1 })}</span>
              <button className="btn ghost sm" disabled={!results.hasMore} onClick={() => load(page + 1, anchor)}>{t('common.page.next')}</button>
            </nav>
          )}
        </div>
      )}
    </section>
  );
}
