import { useState } from 'react';
import {
  api,
  reportBulkAssignPath,
  reportBulkResolvePath,
  type FeedAssignee,
  type FeedReportStatus,
  type ReportBulkResult,
  type ReportFamily,
} from '../api';
import { useI18n, type StringKey } from '../i18n';
import { ConfirmDialog, useApiErrorMessage } from './ui';

const MAX_REASON = 500;

const BULK_OUTCOME_KEYS: Record<string, StringKey> = {
  RESOLVED: 'reports.bulk.outcome.RESOLVED',
  UNCHANGED: 'reports.bulk.outcome.UNCHANGED',
  ASSIGNED: 'reports.bulk.outcome.ASSIGNED',
  RELEASED: 'reports.bulk.outcome.RELEASED',
  NOT_FOUND: 'reports.bulk.outcome.NOT_FOUND',
  VALIDATION_FAILED: 'reports.bulk.outcome.VALIDATION_FAILED',
  CONFLICT: 'reports.bulk.outcome.CONFLICT',
  FORBIDDEN: 'reports.bulk.outcome.FORBIDDEN',
};

const BULK_ERROR_KEYS: Record<string, StringKey> = {
  NOT_FOUND: 'bulk.error.NOT_FOUND',
  USER_NOT_FOUND: 'bulk.error.USER_NOT_FOUND',
  VALIDATION_FAILED: 'bulk.error.VALIDATION_FAILED',
  CONFLICT: 'bulk.error.CONFLICT',
  FORBIDDEN: 'bulk.error.FORBIDDEN',
  NOT_ADMIN: 'bulk.error.NOT_ADMIN',
  LAST_ADMIN: 'bulk.error.LAST_ADMIN',
  REPORT_RESOLUTION_CONFLICT: 'bulk.error.REPORT_RESOLUTION_CONFLICT',
  REPORT_ASSIGNMENT_CONFLICT: 'bulk.error.REPORT_ASSIGNMENT_CONFLICT',
};

type BulkDialog = 'resolve' | null;

/**
 * Bulk triage toolbar for safety/feed report queues: claim, release, admin
 * assign, and resolve selected rows with per-target result feedback.
 */
export function ReportBulkActions({
  family,
  selectedIds,
  assignees,
  isAdmin,
  selectedHasNote = false,
  onCompleted,
}: {
  family: ReportFamily;
  selectedIds: string[];
  assignees: FeedAssignee[];
  isAdmin: boolean;
  /** Feed queues require a reason to resolve NOTE reports. */
  selectedHasNote?: boolean;
  onCompleted: () => void;
}) {
  const { t } = useI18n();
  const formatError = useApiErrorMessage();
  // Unknown server codes never reach the UI raw: fall back to the localized
  // outcome label, then to the generic error copy.
  const errorLabel = (errorCode: string | null, outcome: string): string | null => {
    if (!errorCode) return null;
    const key = BULK_ERROR_KEYS[errorCode];
    if (key) return t(key);
    const outcomeKey = BULK_OUTCOME_KEYS[outcome];
    return outcomeKey ? t(outcomeKey) : t('common.error');
  };
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [result, setResult] = useState<ReportBulkResult | null>(null);
  const [dialog, setDialog] = useState<BulkDialog>(null);
  const [assigneeId, setAssigneeId] = useState('');
  const [resolveStatus, setResolveStatus] = useState<'REVIEWED' | 'DISMISSED'>('REVIEWED');

  const run = async (call: () => Promise<ReportBulkResult>) => {
    if (busy) return;
    setBusy(true);
    setError(null);
    try {
      const res = await call();
      setResult(res);
      setDialog(null);
      setAssigneeId('');
      onCompleted();
    } catch (err) {
      setError(err);
    } finally {
      setBusy(false);
    }
  };

  const assign = (target: string | null, release: boolean) => {
    const reportIds = [...selectedIds];
    void run(() =>
      api<ReportBulkResult>(reportBulkAssignPath(family), {
        method: 'POST',
        body: release
          ? { reportIds, release: true }
          : { reportIds, ...(target ? { assigneeId: target } : {}), release: false },
      }),
    );
  };

  const resolve = (status: FeedReportStatus, reason: string) => {
    const reportIds = [...selectedIds];
    void run(() =>
      api<ReportBulkResult>(reportBulkResolvePath(family), {
        method: 'POST',
        body: { reportIds, status, ...(reason ? { reason } : {}) },
      }),
    );
  };

  const reasonRequired = family === 'safety'
    ? resolveStatus === 'DISMISSED'
    : selectedHasNote;

  return (
    <>
      {selectedIds.length > 0 && (
        <div className="bulk-toolbar" role="group" aria-label={t('reports.bulk.toolbar')}>
          <span className="muted meta-copy">{t('common.selected', { n: selectedIds.length })}</span>
          <button
            type="button"
            className="btn ghost sm"
            disabled={busy}
            onClick={() => assign(null, false)}
          >
            {t('reports.bulk.claim')}
          </button>
          <button
            type="button"
            className="btn ghost sm"
            disabled={busy}
            onClick={() => assign(null, true)}
          >
            {t('reports.bulk.release')}
          </button>
          {isAdmin && (
            <span className="bulk-assign">
              <select
                className="select sm"
                aria-label={t('reports.bulk.assignTo')}
                value={assigneeId}
                disabled={busy}
                onChange={(e) => setAssigneeId(e.target.value)}
              >
                <option value="">{t('reports.bulk.assignTo')}</option>
                {assignees.map((person) => (
                  <option key={person.userId} value={person.userId}>
                    {person.displayName || person.userId}
                  </option>
                ))}
              </select>
              <button
                type="button"
                className="btn ghost sm"
                disabled={busy || !assigneeId}
                onClick={() => {
                  if (assigneeId) assign(assigneeId, false);
                }}
              >
                {t('reports.bulk.assign')}
              </button>
            </span>
          )}
          <button
            type="button"
            className="btn primary sm"
            disabled={busy}
            onClick={() => {
              setError(null);
              setResolveStatus('REVIEWED');
              setDialog('resolve');
            }}
          >
            {t('reports.bulk.resolve')}
          </button>
        </div>
      )}

      {error !== null && dialog === null && (
        <div className="form-error" role="alert">{formatError(error)}</div>
      )}

      {result && (
        <section className="card bulk-result" aria-label={t('reports.bulk.resultTitle')}>
          <div className="action-row">
            <strong>
              {t('reports.bulk.summary', { succeeded: result.succeeded, failed: result.failed })}
            </strong>
            <button
              type="button"
              className="btn ghost sm"
              onClick={() => setResult(null)}
            >
              {t('common.close')}
            </button>
          </div>
          {result.results.length > 0 && (
            <ul className="bulk-result-list">
              {result.results.map((item) => (
                <li key={item.reportId}>
                  <code dir="ltr">{item.reportId}</code>{' '}
                  <span className={item.success ? 'chip success' : 'chip high'}>
                    {t(item.success ? 'reports.bulk.itemOk' : 'reports.bulk.itemFailed')}
                  </span>{' '}
                  <span>{BULK_OUTCOME_KEYS[item.outcome] ? t(BULK_OUTCOME_KEYS[item.outcome]) : item.outcome}</span>
                  {!item.success && (
                    <span className="muted">
                      {' '}
                      {[
                        errorLabel(item.errorCode, item.outcome),
                        item.message,
                      ].filter(Boolean).join(' · ')}
                    </span>
                  )}
                </li>
              ))}
            </ul>
          )}
        </section>
      )}

      {dialog === 'resolve' && (
        <ConfirmDialog
          title={t('reports.bulk.resolve')}
          requireReason={reasonRequired}
          allowReason={!reasonRequired}
          maxReasonLength={MAX_REASON}
          confirmDanger={resolveStatus === 'DISMISSED'}
          busy={busy}
          onConfirm={(reason) => resolve(resolveStatus, reason)}
          onCancel={() => {
            setError(null);
            setDialog(null);
          }}
        >
          <label className="field">
            <span>{t('reports.bulk.status')}</span>
            <select
              className="select"
              disabled={busy}
              value={resolveStatus}
              onChange={(e) => setResolveStatus(e.target.value as 'REVIEWED' | 'DISMISSED')}
            >
              <option value="REVIEWED">{t('feed.status.reviewed')}</option>
              <option value="DISMISSED">{t('feed.status.dismissed')}</option>
            </select>
          </label>
          <p className="muted meta-copy">{t('common.selected', { n: selectedIds.length })}</p>
          {error !== null && <div className="form-error" role="alert">{formatError(error)}</div>}
        </ConfirmDialog>
      )}
    </>
  );
}
