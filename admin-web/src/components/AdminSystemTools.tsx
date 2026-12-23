import { useState, type FormEvent } from 'react';
import {
  api,
  type NotificationHistoryRow,
  type NotificationTestPushResult,
  type RetentionPreview,
} from '../api';
import { useI18n } from '../i18n';
import { expectRecord, expectRecords, isRecord, malformedResponse } from '../lib/shape';
import { UUID_RE } from '../lib/url-state';
import { Chip, fmtNum, fmtTime, useApiErrorMessage } from './ui';

function normalizeHistory(value: unknown): NotificationHistoryRow[] {
  return expectRecords<NotificationHistoryRow>(value, 'notification history');
}

function normalizeRetention(value: unknown): RetentionPreview {
  const raw = expectRecord<Record<string, unknown>>(value, 'retention preview');
  const jobs = Array.isArray(raw.jobs) ? raw.jobs.filter(isRecord) : [];
  return {
    generatedAt: typeof raw.generatedAt === 'string' ? raw.generatedAt : '',
    readOnly: raw.readOnly === true,
    note: typeof raw.note === 'string' ? raw.note : '',
    totalEligible: typeof raw.totalEligible === 'number' ? raw.totalEligible : 0,
    jobs: jobs.map((job) => ({
      job: typeof job.job === 'string' ? job.job : '',
      table: typeof job.table === 'string' ? job.table : '',
      enabled: job.enabled === true,
      eligibleRows: typeof job.eligibleRows === 'number' ? job.eligibleRows : 0,
      error: typeof job.error === 'string' ? job.error : null,
    })),
  };
}

/**
 * ADMIN-only system tools: test push with broadcast history and read-only
 * retention preview. History/retention are fetched only on explicit action so
 * the health dashboard stays quiet until an operator asks for them.
 */
export function AdminSystemTools() {
  const { t } = useI18n();
  const formatError = useApiErrorMessage();
  const [userId, setUserId] = useState('');
  const [title, setTitle] = useState('');
  const [body, setBody] = useState('');
  const [reason, setReason] = useState('');
  const [formError, setFormError] = useState<string | null>(null);
  const [pushError, setPushError] = useState<unknown>(null);
  const [pushBusy, setPushBusy] = useState(false);
  const [lastPush, setLastPush] = useState<NotificationTestPushResult | null>(null);
  const [history, setHistory] = useState<NotificationHistoryRow[] | null>(null);
  const [historyBusy, setHistoryBusy] = useState(false);
  const [historyError, setHistoryError] = useState<unknown>(null);
  const [preview, setPreview] = useState<RetentionPreview | null>(null);
  const [previewBusy, setPreviewBusy] = useState(false);
  const [previewError, setPreviewError] = useState<unknown>(null);

  const loadHistory = async () => {
    if (historyBusy) return;
    setHistoryBusy(true);
    setHistoryError(null);
    try {
      const res = await api<unknown>('/api/v1/admin/notifications/history');
      setHistory(normalizeHistory(res));
    } catch (err) {
      setHistoryError(err);
    } finally {
      setHistoryBusy(false);
    }
  };

  const submitPush = async (e: FormEvent) => {
    e.preventDefault();
    if (pushBusy) return;
    const cleanUserId = userId.trim();
    const cleanTitle = title.trim();
    const cleanBody = body.trim();
    const cleanReason = reason.trim();
    if (!UUID_RE.test(cleanUserId)) {
      setFormError(t('system.notify.userInvalid'));
      return;
    }
    if (!cleanTitle || !cleanBody) {
      setFormError(t('system.notify.contentRequired'));
      return;
    }
    if (cleanTitle.length > 80 || cleanBody.length > 200) {
      setFormError(t('system.notify.tooLong'));
      return;
    }
    if (!cleanReason) {
      setFormError(t('common.reason.required'));
      return;
    }
    setFormError(null);
    setPushError(null);
    setPushBusy(true);
    try {
      const res = await api<NotificationTestPushResult>('/api/v1/admin/notifications/test-push', {
        method: 'POST',
        body: {
          userId: cleanUserId,
          title: cleanTitle,
          body: cleanBody,
          reason: cleanReason,
        },
      });
      if (!isRecord(res) || typeof res.status !== 'string') {
        throw malformedResponse('test push result');
      }
      setLastPush(res);
      setReason('');
      void loadHistory();
    } catch (err) {
      setPushError(err);
    } finally {
      setPushBusy(false);
    }
  };

  const loadRetention = async () => {
    if (previewBusy) return;
    setPreviewBusy(true);
    setPreviewError(null);
    try {
      const res = await api<unknown>('/api/v1/admin/retention/preview');
      setPreview(normalizeRetention(res));
    } catch (err) {
      setPreviewError(err);
    } finally {
      setPreviewBusy(false);
    }
  };

  return (
    <>
      <section className="card" aria-labelledby="system-notify-title">
        <h2 id="system-notify-title" style={{ marginTop: 0, fontSize: '1rem' }}>
          {t('system.notify.title')}
        </h2>
        <form onSubmit={(e) => void submitPush(e)}>
          <div className="filters">
            <label className="filter-field">
              <span>{t('system.notify.userId')}</span>
              <input
                className="input mono"
                maxLength={36}
                value={userId}
                disabled={pushBusy}
                onChange={(e) => setUserId(e.target.value)}
              />
            </label>
            <label className="filter-field">
              <span>{t('system.notify.pushTitle')}</span>
              <input
                className="input"
                maxLength={80}
                value={title}
                disabled={pushBusy}
                onChange={(e) => setTitle(e.target.value)}
              />
            </label>
            <label className="filter-field">
              <span>{t('system.notify.pushBody')}</span>
              <input
                className="input"
                maxLength={200}
                value={body}
                disabled={pushBusy}
                onChange={(e) => setBody(e.target.value)}
              />
            </label>
            <label className="filter-field">
              <span>{t('common.reason')}</span>
              <input
                className="input"
                maxLength={500}
                value={reason}
                disabled={pushBusy}
                onChange={(e) => setReason(e.target.value)}
              />
            </label>
            <button
              type="submit"
              className="btn primary"
              disabled={pushBusy}
              aria-busy={pushBusy || undefined}
            >
              {t('system.notify.send')}
            </button>
            <button
              type="button"
              className="btn ghost"
              disabled={historyBusy}
              onClick={() => void loadHistory()}
            >
              {t('system.notify.history')}
            </button>
          </div>
        </form>
        {formError && <div className="form-error" role="alert">{formError}</div>}
        {pushError !== null && <div className="form-error" role="alert">{formatError(pushError)}</div>}
        {lastPush && (
          <p className="muted meta-copy" role="status">
            {t('system.notify.result', {
              status: lastPush.status,
              accepted: lastPush.acceptedCount,
              devices: lastPush.deviceCount,
            })}
          </p>
        )}
        {historyError !== null && (
          <div className="form-error" role="alert">{formatError(historyError)}</div>
        )}
        {history && (
          history.length === 0 ? (
            <p className="muted meta-copy">{t('system.notify.historyEmpty')}</p>
          ) : (
            <div className="table-wrap responsive-cards">
              <table>
                <thead>
                  <tr>
                    <th scope="col">{t('audit.col.time')}</th>
                    <th scope="col">{t('system.notify.status')}</th>
                    <th scope="col">{t('system.notify.recipient')}</th>
                    <th scope="col">{t('system.notify.pushTitle')}</th>
                    <th scope="col">{t('system.notify.delivery')}</th>
                  </tr>
                </thead>
                <tbody>
                  {history.map((row) => (
                    <tr className="plain" key={row.id}>
                      <td data-label={t('audit.col.time')} className="col-time">{fmtTime(row.createdAt)}</td>
                      <td data-label={t('system.notify.status')}><Chip>{row.status}</Chip></td>
                      <td data-label={t('system.notify.recipient')} className="mono micro-copy">{row.targetUserId ?? '-'}</td>
                      <td data-label={t('system.notify.pushTitle')}>
                        <div>{row.title}</div>
                        <div className="muted micro-copy">{row.body}</div>
                        {row.reason && <div className="muted micro-copy">{row.reason}</div>}
                      </td>
                      <td data-label={t('system.notify.delivery')} className="meta-copy">
                        {row.acceptedCount}/{row.deviceCount}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )
        )}
      </section>

      <section className="card" aria-labelledby="system-retention-title">
        <div className="action-row">
          <h2 id="system-retention-title" style={{ margin: 0, fontSize: '1rem' }}>
            {t('system.retention.title')}
          </h2>
          <button
            type="button"
            className="btn ghost sm"
            disabled={previewBusy}
            aria-busy={previewBusy || undefined}
            onClick={() => void loadRetention()}
          >
            {t('system.retention.preview')}
          </button>
        </div>
        {previewError !== null && (
          <div className="form-error" role="alert">{formatError(previewError)}</div>
        )}
        {preview && (
          <>
            <p className="muted meta-copy">
              {t('system.retention.total', { n: fmtNum(preview.totalEligible) })}
              {preview.readOnly ? ` · ${t('system.retention.readOnly')}` : ''}
            </p>
            <p className="muted meta-copy">{preview.note}</p>
            <div className="table-wrap responsive-cards">
              <table>
                <thead>
                  <tr>
                    <th scope="col">{t('system.retention.job')}</th>
                    <th scope="col">{t('system.retention.table')}</th>
                    <th scope="col">{t('system.retention.enabled')}</th>
                    <th scope="col">{t('system.retention.eligible')}</th>
                  </tr>
                </thead>
                <tbody>
                  {preview.jobs.map((job) => (
                    <tr className="plain" key={job.job}>
                      <td data-label={t('system.retention.job')}>{job.job}</td>
                      <td data-label={t('system.retention.table')} className="mono micro-copy">{job.table}</td>
                      <td data-label={t('system.retention.enabled')}>
                        <Chip tone={job.enabled ? 'success' : 'low'}>
                          {t(job.enabled ? 'common.on' : 'common.off')}
                        </Chip>
                      </td>
                      <td data-label={t('system.retention.eligible')} className="meta-copy">
                        {fmtNum(job.eligibleRows)}
                        {job.error && <div className="form-error">{job.error}</div>}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </>
        )}
      </section>
    </>
  );
}
