import { useCallback, useEffect, useId, useState } from 'react';
import { api, type ActiveSession } from '../api';
import { useI18n } from '../i18n';
import { useLatestRequest } from '../lib/async';
import { expectRecords } from '../lib/shape';
import {
  Chip,
  ConfirmDialog,
  ErrorBlock,
  Loading,
  Toast,
  fmtTime,
  useApiErrorMessage,
  useToast,
} from './ui';

const PURPOSES = ['FRAUD', 'IMPERSONATION', 'HARASSMENT', 'SECURITY'] as const;

export default function UserSessions({
  userId,
  onChanged,
  onToast,
}: {
  userId: string;
  onChanged?: () => void;
  onToast?: (message: string) => void;
}) {
  const { t } = useI18n();
  const selectId = useId();
  const latest = useLatestRequest();
  const formatError = useApiErrorMessage();
  const localToast = useToast();
  const showToast = onToast ?? localToast.show;
  const [purpose, setPurpose] = useState('');
  const [sessions, setSessions] = useState<ActiveSession[] | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [actionError, setActionError] = useState<unknown>(null);
  const [target, setTarget] = useState<ActiveSession | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback((showSpinner = true) => {
    if (!purpose) return;
    if (showSpinner) setLoading(true);
    setError(null);
    setActionError(null);
    latest(
      api<unknown>(`/api/v1/admin/users/${encodeURIComponent(userId)}/sessions`, {
        method: 'POST',
        body: { purpose },
      }).then((res) => expectRecords<ActiveSession>(res, 'user sessions')),
      (res, err) => {
        setLoading(false);
        if (res) setSessions(res);
        else setError(err);
      },
    );
  }, [latest, purpose, userId]);

  useEffect(() => {
    // Changing the purpose discards the old result: it was read under a
    // different investigation purpose and must not be relabelled.
    latest.cancel();
    setSessions(null);
    setLoading(false);
    setError(null);
    setActionError(null);
    setTarget(null);
    return () => latest.cancel();
  }, [purpose, latest, userId]);

  const confirmRevoke = async (reason: string) => {
    if (!target || !purpose) return;
    setBusy(true);
    setActionError(null);
    try {
      await api(
        `/api/v1/admin/users/${encodeURIComponent(userId)}/sessions/${encodeURIComponent(target.id)}/revoke`,
        { method: 'POST', body: { purpose, reason } },
      );
      setTarget(null);
      showToast(t('sessions.revoked'));
      load(false);
      onChanged?.();
    } catch (err) {
      setTarget(null);
      setActionError(err);
    } finally {
      setBusy(false);
    }
  };

  return (
    <section className="user-sessions">
      <h3>{t('sessions.title')}</h3>
      <p className="muted meta-copy" style={{ marginTop: 4 }}>{t('sessions.notice')}</p>
      <div className="login-filters">
        <label htmlFor={selectId}>{t('sessions.purpose')}</label>
        <select
          id={selectId}
          className="select"
          value={purpose}
          disabled={loading || busy}
          onChange={(e) => setPurpose(e.target.value)}
        >
          <option value="">{t('sessions.purpose')}</option>
          {PURPOSES.map((key) => (
            <option key={key} value={key}>{t(`history.${key}`)}</option>
          ))}
        </select>
        <button
          type="button"
          className="btn primary sm"
          disabled={!purpose || loading || busy}
          onClick={() => load()}
        >
          {t(sessions ? 'sessions.refresh' : 'sessions.show')}
        </button>
      </div>
      {actionError !== null && (
        <div className="form-error" role="alert">{formatError(actionError)}</div>
      )}
      {loading && <Loading />}
      {error !== null && (
        <ErrorBlock error={error} onRetry={() => load()} retrying={loading} />
      )}
      {sessions && !loading && error === null && (
        <div aria-live="polite">
          {sessions.length === 0 ? (
            <p className="muted meta-copy">{t('sessions.empty')}</p>
          ) : (
            <div style={{ display: 'grid', gap: 10 }}>
              {sessions.map((session) => (
                <article key={session.id} className="card" style={{ padding: 12 }}>
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                    <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', alignItems: 'center' }}>
                      <Chip tone="success">{t('sessions.active')}</Chip>
                      <strong dir="auto" style={{ overflowWrap: 'anywhere' }}>
                        {session.deviceLabel?.trim() || t('sessions.unknownDevice')}
                      </strong>
                    </div>
                    <button
                      type="button"
                      className="btn danger sm"
                      disabled={busy}
                      aria-label={`${t('sessions.revoke')}: ${session.deviceLabel?.trim() || t('sessions.unknownDevice')}`}
                      onClick={() => setTarget(session)}
                    >
                      {t('sessions.revoke')}
                    </button>
                  </div>
                  <dl style={{ margin: '8px 0 0', display: 'grid', gap: 4, fontSize: '0.8125rem' }}>
                    <div>
                      <dt className="muted" style={{ display: 'inline' }}>{t('sessions.createdAt')}: </dt>
                      <dd style={{ display: 'inline', margin: 0 }}>{fmtTime(session.createdAt)}</dd>
                    </div>
                    <div>
                      <dt className="muted" style={{ display: 'inline' }}>{t('sessions.expiresAt')}: </dt>
                      <dd style={{ display: 'inline', margin: 0 }}>{fmtTime(session.expiresAt)}</dd>
                    </div>
                  </dl>
                </article>
              ))}
            </div>
          )}
        </div>
      )}
      {target && (
        <ConfirmDialog
          title={t('sessions.confirmRevoke')}
          requireReason
          maxReasonLength={500}
          confirmDanger
          busy={busy}
          onConfirm={(reason) => void confirmRevoke(reason)}
          onCancel={() => setTarget(null)}
        >
          <p className="muted meta-copy">{t('sessions.revokeHint')}</p>
          <p dir="auto" style={{ overflowWrap: 'anywhere' }}>
            {target.deviceLabel?.trim() || t('sessions.unknownDevice')}
          </p>
        </ConfirmDialog>
      )}
      {!onToast && <Toast message={localToast.message} />}
    </section>
  );
}
