import { useCallback, useEffect, useRef, useState } from 'react';
import { api } from '../api';
import { useI18n } from '../i18n';
import { useLatestRequest, useVisiblePolling } from '../lib/async';
import { Chip, ErrorBlock, Loading, fmtTime } from './ui';

type Entry = {
  id: string;
  seq: string;
  conversationId: string;
  conversationType: 'DIRECT' | 'GROUP';
  type: string;
  createdAt: string;
  editedAt?: string;
  state: 'AVAILABLE' | 'ENCRYPTED' | 'EXPIRED' | 'REMOVED' | 'PROTECTED';
};
type Page = { items: Entry[]; hasMore: boolean };
type Body = { content: string; expiresAt?: string };
const purposes = ['FRAUD', 'IMPERSONATION', 'HARASSMENT', 'SECURITY'] as const;

export default function MessageMonitor({ userId }: { userId: string }) {
  const { t } = useI18n();
  const [purpose, setPurpose] = useState('');
  const [active, setActive] = useState(false);
  return (
    <section className="message-monitor">
      <h3>{t('monitor.title')}</h3>
      <p className="muted">{t('monitor.notice')}</p>
      <div className="login-filters">
        <label htmlFor="message-purpose">{t('monitor.purpose')}</label>
        <select id="message-purpose" className="select" value={purpose} disabled={active}
          onChange={(e) => setPurpose(e.target.value)}>
          <option value="">{t('monitor.purpose')}</option>
          {purposes.map((key) => <option key={key} value={key}>{t(`history.${key}`)}</option>)}
        </select>
        <button className={active ? 'btn ghost sm' : 'btn primary sm'} disabled={!purpose}
          aria-expanded={active} onClick={() => setActive(!active)}>
          {t(active ? 'monitor.stop' : 'monitor.start')}
        </button>
      </div>
      {active && <Timeline userId={userId} purpose={purpose} />}
    </section>
  );
}

function Timeline({ userId, purpose }: { userId: string; purpose: string }) {
  const { t } = useI18n();
  const path = '/api/v1/admin/users/' + userId + '/messages';
  const [before, setBefore] = useState<string>();
  const [page, setPage] = useState<Page>();
  const [error, setError] = useState<unknown>();
  const [chosen, setChosen] = useState<string>();
  const [updated, setUpdated] = useState('');
  const current = useRef<AbortController>();
  const focusAnchor = useRef<HTMLDivElement>(null);

  const load = useCallback(() => {
    if (current.current || document.visibilityState !== 'visible') return;
    const request = new AbortController();
    current.current = request;
    setError(undefined);
    void api<Page>(path, { method: 'POST', body: { purpose, before }, signal: request.signal })
      .then((data) => {
        if (request.signal.aborted) return;
        setPage(data);
        setUpdated(new Date().toISOString());
        setChosen((id) => data.items.some((m) => m.id === id && m.state === 'AVAILABLE') ? id : undefined);
      })
      .catch((err: unknown) => {
        if (request.signal.aborted) return;
        setPage(undefined);
        setChosen(undefined);
        setError(err);
      })
      .finally(() => { if (current.current === request) current.current = undefined; });
  }, [path, purpose, before]);

  useEffect(() => {
    load();
    const clear = () => {
      current.current?.abort();
      current.current = undefined;
      setChosen(undefined);
      setPage(undefined);
    };
    const visibility = () => {
      if (document.visibilityState !== 'visible') clear();
      else load();
    };
    document.addEventListener('visibilitychange', visibility);
    window.addEventListener('pagehide', clear);
    return () => {
      current.current?.abort();
      current.current = undefined;
      document.removeEventListener('visibilitychange', visibility);
      window.removeEventListener('pagehide', clear);
    };
  }, [load]);
  useVisiblePolling(() => { if (!before && !error) load(); }, 10000);

  function navigate(cursor?: string) {
    // Paging replaces the list (and the pressed button) with a loading state;
    // park keyboard focus on a stable anchor instead of document.body.
    focusAnchor.current?.focus({ preventScroll: true });
    setChosen(undefined);
    setPage(undefined);
    setBefore(cursor);
  }

  return <>
    <div
      ref={focusAnchor}
      className="sr-only"
      tabIndex={-1}
      aria-label={t('monitor.title')}
    />
    <div className="monitor-toolbar">
      <Chip tone={before || error ? 'neutral' : 'success'}>
        {t(before || error ? 'monitor.paused' : 'monitor.live')}
      </Chip>
      {before && <button className="btn ghost sm" onClick={() => navigate()}>{t('monitor.latest')}</button>}
      {updated && !error && <time dateTime={updated}>{fmtTime(updated)}</time>}
    </div>
    {error ? <ErrorBlock error={error} onRetry={load} /> : !page ? <Loading /> :
      page.items.length === 0 ? <p>{t('monitor.empty')}</p> :
        page.items.map((m) => <article key={m.id}>
          <div className="login-event">
            <strong>#{m.seq}</strong><Chip>{m.type}</Chip>
            <span>{t(`monitor.${m.conversationType}`)}</span>
          </div>
          <time dateTime={m.createdAt}>{fmtTime(m.createdAt)}</time>
          {m.editedAt && <small>{t('monitor.edited')} {fmtTime(m.editedAt)}</small>}
          <details><summary>{t('monitor.chat')}</summary><code>{m.conversationId}</code></details>
          {m.state !== 'AVAILABLE' ? <span className="muted">{t(`monitor.${m.state}`)}</span>
            : chosen === m.id ?
              <Reveal key={m.editedAt ?? m.id} url={path + '/' + m.id + '/reveal'} purpose={purpose}
                close={() => {
                  setChosen(undefined);
                  window.requestAnimationFrame(() => {
                    document.querySelector<HTMLButtonElement>(`[data-monitor-inspect="${m.id}"]`)?.focus();
                  });
                }} /> :
              <button className="btn ghost sm" data-monitor-inspect={m.id} onClick={() => setChosen(m.id)}>{t('monitor.inspect')}</button>}
        </article>)}
    {page?.hasMore && <button className="btn ghost sm monitor-more"
      onClick={() => navigate(page.items[page.items.length - 1].seq)}>{t('monitor.older')}</button>}
  </>;
}

function Reveal({ url, purpose, close }: { url: string; purpose: string; close: () => void }) {
  const { t } = useI18n();
  const [reason, setReason] = useState('');
  const [content, setContent] = useState<string>();
  const [error, setError] = useState<unknown>();
  const [pending, setPending] = useState(false);
  const latest = useLatestRequest();
  const timer = useRef<number>();
  const resultRef = useRef<HTMLDivElement>(null);
  const reasonRef = useRef<HTMLTextAreaElement>(null);
  useEffect(() => () => window.clearTimeout(timer.current), []);
  useEffect(() => {
    if (content !== undefined) resultRef.current?.focus();
  }, [content]);
  useEffect(() => {
    // Activating "Review message" unmounts the row button; land focus in the
    // reason field so keyboard users continue inside the opened panel.
    if (content === undefined) reasonRef.current?.focus();
  }, [content]);
  function reveal() {
    if (pending || !reason.trim()) return;
    setPending(true);
    setError(undefined);
    latest(api<Body>(url, { method: 'POST', body: { reason: reason.trim(), purpose } }), (data, err) => {
      setPending(false);
      if (!data) { setError(err); return; }
      const ttl = data.expiresAt ? Math.min(30000, Date.parse(data.expiresAt) - Date.now()) : 30000;
      if (!(ttl > 0) || document.visibilityState !== 'visible') { close(); return; }
      setReason('');
      setContent(data.content);
      timer.current = window.setTimeout(close, ttl);
    });
  }
  return <div className="monitor-reveal">
    {content === undefined ? <>
      <label className="field">{t('monitor.reason')}
        <textarea ref={reasonRef} className="textarea" maxLength={500} rows={3} autoComplete="off"
          value={reason} disabled={pending} onChange={(e) => setReason(e.target.value)} />
      </label>
      {error != null && <ErrorBlock error={error} />}
      <button className="btn primary sm" disabled={!reason.trim() || pending} onClick={reveal}>
        {t('monitor.reveal')}
      </button>
    </> : <>
      <div ref={resultRef} role="status" aria-live="polite" tabIndex={-1}>
        <small>{t('monitor.timeout')}</small>
        <p className="monitor-body" dir="auto">{content}</p>
      </div>
    </>}
    <button className="btn ghost sm" onClick={close}>
      {t(content === undefined ? 'common.cancel' : 'common.close')}
    </button>
  </div>;
}
