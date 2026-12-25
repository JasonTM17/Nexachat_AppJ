import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import {
  api,
  type NotificationHistoryRow,
  type NotificationTestPushResult,
  type RetentionPreview,
  type RetentionStatus,
} from '../api';
import { useI18n, type StringKey } from '../i18n';
import { useLatestRequest } from '../lib/async';
import { expectRecord, expectRecords, isRecord, malformedResponse } from '../lib/shape';
import { UUID_RE } from '../lib/url-state';
import { Chip, ErrorBlock, Loading, fmtNum, fmtTime, useApiErrorMessage } from './ui';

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

const RETENTION_PURPOSES = ['FRAUD', 'IMPERSONATION', 'HARASSMENT', 'SECURITY'] as const;

const PUSH_STATUS_KEYS: Record<string, StringKey> = {
  SENT: 'system.notify.status.SENT',
  PARTIAL: 'system.notify.status.PARTIAL',
  NO_DEVICES: 'system.notify.status.NO_DEVICES',
  FAILED: 'system.notify.status.FAILED',
};

function normalizeRetentionStatus(value: unknown): RetentionStatus {
  const raw = expectRecord<Record<string, unknown>>(value, 'retention status');
  if (!Array.isArray(raw.jobs)) throw malformedResponse('retention status');
  const count = (input: unknown) =>
    typeof input === 'number' && Number.isFinite(input) ? input : 0;
  return {
    generatedAt: typeof raw.generatedAt === 'string' ? raw.generatedAt : '',
    enabled: raw.enabled === true,
    dryRun: raw.dryRun === true,
    batchSize: count(raw.batchSize),
    intervalMs: count(raw.intervalMs),
    statementTimeoutMs: count(raw.statementTimeoutMs),
    transactionTimeoutSeconds: count(raw.transactionTimeoutSeconds),
    totalJobs: count(raw.totalJobs),
    enabledJobs: count(raw.enabledJobs),
    metricsScope: typeof raw.metricsScope === 'string' ? raw.metricsScope : '',
    jobs: raw.jobs.filter(isRecord).map((job) => ({
      job: typeof job.job === 'string' ? job.job : '',
      table: typeof job.table === 'string' ? job.table : '',
      enabled: job.enabled === true,
      parameters: isRecord(job.parameters) ? job.parameters : {},
      runs: count(job.runs),
      dryRuns: count(job.dryRuns),
      failures: count(job.failures),
      rowsDeleted: count(job.rowsDeleted),
      rowsObserved: count(job.rowsObserved),
      filesDeleted: count(job.filesDeleted),
      errors: count(job.errors),
    })),
  };
}

function formatParameters(parameters: Record<string, unknown>): string {
  const entries = Object.entries(parameters);
  if (entries.length === 0) return '—';
  return entries
    .map(([key, value]) => `${key}=${
      typeof value === 'object' && value !== null ? JSON.stringify(value) : String(value)
    }`)
    .join(', ');
}

/**
 * ADMIN-only system tools: test push with broadcast history, read-only
 * retention preview/status. Reads are fetched only on explicit action so the
 * health dashboard stays quiet until an operator asks for them.
 */
export function AdminSystemTools() {
  const { t } = useI18n();
  const formatError = useApiErrorMessage();
  const retentionStatusId = useId();
  const latestRetentionStatus = useLatestRequest();
  const [retentionPurpose, setRetentionPurpose] = useState('');
  const [retentionStatus, setRetentionStatus] = useState<RetentionStatus | null>(null);
  const [retentionStatusBusy, setRetentionStatusBusy] = useState(false);
  const [retentionStatusError, setRetentionStatusError] = useState<unknown>(null);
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

  const historySeq = useRef(0);
  useEffect(() => () => {
    historySeq.current += 1;
  }, []);

  // A test push reloads history automatically, so an operator-triggered list
  // request may still be in flight. Only the newest request may write rows;
  // otherwise the older response could hide the push that just completed.
  const loadHistory = async () => {
    const seq = ++historySeq.current;
    setHistoryBusy(true);
    setHistoryError(null);
    try {
      const res = await api<unknown>('/api/v1/admin/notifications/history');
      if (seq !== historySeq.current) return;
      setHistory(normalizeHistory(res));
    } catch (err) {
      if (seq === historySeq.current) setHistoryError(err);
    } finally {
      if (seq === historySeq.current) setHistoryBusy(false);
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

  const loadRetentionStatus = () => {
    if (!retentionPurpose || retentionStatusBusy) return;
    setRetentionStatusBusy(true);
    setRetentionStatusError(null);
    latestRetentionStatus(
      api<unknown>(
        `/api/v1/admin/retention/status?purpose=${encodeURIComponent(retentionPurpose)}`,
        { noStore: true },
      ).then(normalizeRetentionStatus),
      (res, err) => {
        setRetentionStatusBusy(false);
        if (res) setRetentionStatus(res);
        else setRetentionStatusError(err);
      },
    );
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
              status: PUSH_STATUS_KEYS[lastPush.status] ? t(PUSH_STATUS_KEYS[lastPush.status]) : lastPush.status,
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
                      <td data-label={t('system.notify.status')}><Chip>{PUSH_STATUS_KEYS[row.status] ? t(PUSH_STATUS_KEYS[row.status]) : row.status}</Chip></td>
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

      <section className="card" aria-labelledby="system-retention-status-title">
        <h2 id="system-retention-status-title" style={{ marginTop: 0, fontSize: '1rem' }}>
          {t('system.retentionStatus.title')}
        </h2>
        <p className="muted meta-copy">{t('system.retentionStatus.notice')}</p>
        <div className="login-filters">
          <label htmlFor={retentionStatusId}>{t('system.retentionStatus.purpose')}</label>
          <select
            id={retentionStatusId}
            className="select"
            value={retentionPurpose}
            disabled={retentionStatusBusy}
            onChange={(e) => {
              latestRetentionStatus.cancel();
              setRetentionPurpose(e.target.value);
              setRetentionStatus(null);
              setRetentionStatusError(null);
              setRetentionStatusBusy(false);
            }}
          >
            <option value="">{t('system.retentionStatus.purpose')}</option>
            {RETENTION_PURPOSES.map((key) => (
              <option key={key} value={key}>{t(`history.${key}`)}</option>
            ))}
          </select>
          <button
            type="button"
            className="btn primary sm"
            disabled={!retentionPurpose || retentionStatusBusy}
            aria-busy={retentionStatusBusy || undefined}
            onClick={loadRetentionStatus}
          >
            {t(retentionStatus ? 'system.retentionStatus.refresh' : 'system.retentionStatus.show')}
          </button>
        </div>
        {retentionStatusError !== null && retentionStatus && (
          <div className="form-error" role="alert">
            <span>{formatError(retentionStatusError)}</span>{' '}
            <button
              type="button"
              className="btn ghost sm"
              onClick={loadRetentionStatus}
              disabled={retentionStatusBusy}
            >
              {t('common.retry')}
            </button>
          </div>
        )}
        {retentionStatusBusy && !retentionStatus ? (
          <Loading />
        ) : retentionStatusError !== null && !retentionStatus ? (
          <ErrorBlock
            error={retentionStatusError}
            onRetry={loadRetentionStatus}
            retrying={retentionStatusBusy}
          />
        ) : retentionStatus ? (
          <>
            <div className="action-row" style={{ marginTop: 8 }}>
              <Chip tone={retentionStatus.enabled ? 'success' : 'medium'}>
                {t(retentionStatus.enabled ? 'common.on' : 'common.off')}
              </Chip>
              {retentionStatus.dryRun && <Chip tone="medium">{t('alerts.dryRun')}</Chip>}
              <Chip>
                {t('system.retentionStatus.jobsSummary', {
                  enabled: fmtNum(retentionStatus.enabledJobs),
                  total: fmtNum(retentionStatus.totalJobs),
                })}
              </Chip>
            </div>
            <p className="muted meta-copy">
              {t('system.retentionStatus.generatedAt', { time: fmtTime(retentionStatus.generatedAt) })}
            </p>
            <dl className="evidence-meta">
              <div>
                <dt>{t('system.retentionStatus.batchSize')}</dt>
                <dd>{fmtNum(retentionStatus.batchSize)}</dd>
              </div>
              <div>
                <dt>{t('system.retentionStatus.interval')}</dt>
                <dd>{fmtNum(retentionStatus.intervalMs)} ms</dd>
              </div>
              <div>
                <dt>{t('system.retentionStatus.statementTimeout')}</dt>
                <dd>{fmtNum(retentionStatus.statementTimeoutMs)} ms</dd>
              </div>
              <div>
                <dt>{t('system.retentionStatus.transactionTimeout')}</dt>
                <dd>{fmtNum(retentionStatus.transactionTimeoutSeconds)} s</dd>
              </div>
            </dl>
            {retentionStatus.metricsScope && (
              <p className="muted meta-copy">{retentionStatus.metricsScope}</p>
            )}
            {retentionStatus.jobs.length === 0 ? (
              <p className="muted meta-copy">{t('system.retentionStatus.empty')}</p>
            ) : (
              <div
                className="table-wrap responsive-cards"
                aria-busy={retentionStatusBusy || undefined}
              >
                <table>
                  <thead>
                    <tr>
                      <th scope="col">{t('system.retentionStatus.col.job')}</th>
                      <th scope="col" className="col-lo">{t('system.retentionStatus.col.table')}</th>
                      <th scope="col" className="col-lo">{t('system.retentionStatus.col.enabled')}</th>
                      <th scope="col" className="col-lo">{t('system.retentionStatus.col.parameters')}</th>
                      <th scope="col">{t('system.retentionStatus.col.runs')}</th>
                      <th scope="col">{t('system.retentionStatus.col.dryRuns')}</th>
                      <th scope="col">{t('system.retentionStatus.col.failures')}</th>
                      <th scope="col">{t('system.retentionStatus.col.rowsDeleted')}</th>
                      <th scope="col">{t('system.retentionStatus.col.rowsObserved')}</th>
                      <th scope="col">{t('system.retentionStatus.col.filesDeleted')}</th>
                      <th scope="col">{t('system.retentionStatus.col.errors')}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {retentionStatus.jobs.map((job) => (
                      <tr className="plain" key={job.job}>
                        <td data-label={t('system.retentionStatus.col.job')}>
                          <strong>{job.job}</strong>
                        </td>
                        <td
                          data-label={t('system.retentionStatus.col.table')}
                          className="mono micro-copy col-lo"
                        >
                          {job.table || '—'}
                        </td>
                        <td data-label={t('system.retentionStatus.col.enabled')} className="col-lo">
                          <Chip tone={job.enabled ? 'success' : 'low'}>
                            {t(job.enabled ? 'common.on' : 'common.off')}
                          </Chip>
                        </td>
                        <td
                          data-label={t('system.retentionStatus.col.parameters')}
                          className="mono micro-copy col-lo"
                          style={{ overflowWrap: 'anywhere' }}
                        >
                          {formatParameters(job.parameters)}
                        </td>
                        <td data-label={t('system.retentionStatus.col.runs')}>{fmtNum(job.runs)}</td>
                        <td data-label={t('system.retentionStatus.col.dryRuns')}>{fmtNum(job.dryRuns)}</td>
                        <td data-label={t('system.retentionStatus.col.failures')}>{fmtNum(job.failures)}</td>
                        <td data-label={t('system.retentionStatus.col.rowsDeleted')}>{fmtNum(job.rowsDeleted)}</td>
                        <td data-label={t('system.retentionStatus.col.rowsObserved')}>{fmtNum(job.rowsObserved)}</td>
                        <td data-label={t('system.retentionStatus.col.filesDeleted')}>{fmtNum(job.filesDeleted)}</td>
                        <td data-label={t('system.retentionStatus.col.errors')}>{fmtNum(job.errors)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </>
        ) : null}
      </section>
    </>
  );
}
