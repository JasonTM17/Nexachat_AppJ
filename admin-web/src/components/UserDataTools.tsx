import { useEffect, useState } from 'react';
import {
  api,
  type DeletionStatus,
  type UserDataExport,
} from '../api';
import { useI18n } from '../i18n';
import { expectRecord, isRecord } from '../lib/shape';
import { Chip, ConfirmDialog, fmtTime, useApiErrorMessage } from './ui';

const MAX_REASON = 500;

function normalizeExport(value: unknown): UserDataExport {
  return expectRecord<UserDataExport>(value, 'data export');
}

function normalizeDeletion(value: unknown): DeletionStatus {
  const raw = expectRecord<Record<string, unknown>>(value, 'deletion status');
  const checks = Array.isArray(raw.checks) ? raw.checks.filter(isRecord) : [];
  return {
    userId: typeof raw.userId === 'string' ? raw.userId : '',
    deletedAt: typeof raw.deletedAt === 'string' ? raw.deletedAt : null,
    deleted: raw.deleted === true,
    passed: raw.passed === true,
    checks: checks.map((item) => ({
      name: typeof item.name === 'string' ? item.name : '',
      passed: item.passed === true,
      expected: typeof item.expected === 'string' ? item.expected : '',
      actual: item.actual,
      note: typeof item.note === 'string' ? item.note : null,
    })),
    checkedAt: typeof raw.checkedAt === 'string' ? raw.checkedAt : '',
  };
}

function downloadJson(filename: string, value: unknown) {
  const blob = new Blob([JSON.stringify(value, null, 2)], { type: 'application/json' });
  const href = URL.createObjectURL(blob);
  try {
    const link = document.createElement('a');
    link.href = href;
    link.download = filename;
    document.body.appendChild(link);
    link.click();
    link.remove();
  } finally {
    URL.revokeObjectURL(href);
  }
}

/**
 * ADMIN-only data-subject tools in the user drawer: audited data export and
 * account-deletion verification. Raw export content stays in memory and is
 * cleared when the tab is hidden or the drawer closes.
 */
export function UserDataTools({ userId }: { userId: string }) {
  const { t } = useI18n();
  const formatError = useApiErrorMessage();
  const [exportOpen, setExportOpen] = useState(false);
  const [exportBusy, setExportBusy] = useState(false);
  const [exportError, setExportError] = useState<unknown>(null);
  const [bundle, setBundle] = useState<UserDataExport | null>(null);
  const [deletionBusy, setDeletionBusy] = useState(false);
  const [deletionError, setDeletionError] = useState<unknown>(null);
  const [deletion, setDeletion] = useState<DeletionStatus | null>(null);

  useEffect(() => {
    setBundle(null);
    setExportError(null);
    setExportOpen(false);
    setDeletion(null);
    setDeletionError(null);
  }, [userId]);

  useEffect(() => {
    if (!bundle) return;
    const clear = () => setBundle(null);
    const onVisibility = () => {
      if (document.visibilityState !== 'visible') clear();
    };
    document.addEventListener('visibilitychange', onVisibility);
    window.addEventListener('pagehide', clear);
    return () => {
      document.removeEventListener('visibilitychange', onVisibility);
      window.removeEventListener('pagehide', clear);
    };
  }, [bundle]);

  const runExport = async (reason: string) => {
    if (exportBusy) return;
    setExportBusy(true);
    setExportError(null);
    try {
      const res = await api<unknown>(
        `/api/v1/admin/users/${encodeURIComponent(userId)}/data-export`,
        { method: 'POST', body: { reason }, noStore: true },
      );
      const parsed = normalizeExport(res);
      if (document.visibilityState !== 'visible') {
        setExportOpen(false);
        return;
      }
      setBundle(parsed);
      setExportOpen(false);
    } catch (err) {
      setExportError(err);
    } finally {
      setExportBusy(false);
    }
  };

  const loadDeletion = async () => {
    if (deletionBusy) return;
    setDeletionBusy(true);
    setDeletionError(null);
    try {
      const res = await api<unknown>(
        `/api/v1/admin/users/${encodeURIComponent(userId)}/deletion-status`,
        { noStore: true },
      );
      setDeletion(normalizeDeletion(res));
    } catch (err) {
      setDeletionError(err);
    } finally {
      setDeletionBusy(false);
    }
  };

  return (
    <section className="user-data-tools">
      <h3>{t('userTools.title')}</h3>
      <p className="muted meta-copy">{t('userTools.auditWarning')}</p>
      <div className="action-row">
        <button
          type="button"
          className="btn ghost sm"
          onClick={() => {
            setExportError(null);
            setExportOpen(true);
          }}
        >
          {t('userTools.export.action')}
        </button>
        <button
          type="button"
          className="btn ghost sm"
          disabled={deletionBusy}
          aria-busy={deletionBusy || undefined}
          onClick={() => void loadDeletion()}
        >
          {t('userTools.deletion.action')}
        </button>
      </div>

      {deletionError !== null && (
        <div className="form-error" role="alert">{formatError(deletionError)}</div>
      )}
      {deletion && (
        <div className="user-deletion">
          <div className="action-row">
            <strong>{t('userTools.deletion.title')}</strong>
            <Chip tone={deletion.passed ? 'success' : 'high'}>
              {t(deletion.passed ? 'userTools.deletion.passed' : 'userTools.deletion.failed')}
            </Chip>
          </div>
          <dl className="evidence-meta">
            <div>
              <dt>{t('userTools.deletion.deleted')}</dt>
              <dd>{t(deletion.deleted ? 'common.yes' : 'common.no')}</dd>
            </div>
            <div>
              <dt>{t('userTools.deletion.deletedAt')}</dt>
              <dd>{fmtTime(deletion.deletedAt)}</dd>
            </div>
            <div>
              <dt>{t('userTools.deletion.checkedAt')}</dt>
              <dd>{fmtTime(deletion.checkedAt)}</dd>
            </div>
          </dl>
          <div className="table-wrap responsive-cards">
            <table>
              <thead>
                <tr>
                  <th scope="col">{t('userTools.deletion.check')}</th>
                  <th scope="col">{t('userTools.deletion.result')}</th>
                  <th scope="col">{t('userTools.deletion.expected')}</th>
                  <th scope="col">{t('userTools.deletion.actual')}</th>
                </tr>
              </thead>
              <tbody>
                {deletion.checks.map((check) => (
                  <tr className="plain" key={check.name}>
                    <td data-label={t('userTools.deletion.check')}>
                      <div>{check.name}</div>
                      {check.note && <div className="muted micro-copy">{check.note}</div>}
                    </td>
                    <td data-label={t('userTools.deletion.result')}>
                      <Chip tone={check.passed ? 'success' : 'high'}>
                        {t(check.passed ? 'userTools.deletion.passed' : 'userTools.deletion.failed')}
                      </Chip>
                    </td>
                    <td data-label={t('userTools.deletion.expected')} className="mono micro-copy">{check.expected}</td>
                    <td data-label={t('userTools.deletion.actual')} className="mono micro-copy" style={{ overflowWrap: 'anywhere' }}>
                      {check.actual === null || check.actual === undefined
                        ? '-'
                        : typeof check.actual === 'string'
                          ? check.actual
                          : JSON.stringify(check.actual)}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {bundle && (
        <div className="user-export">
          <div className="action-row">
            <strong>{t('userTools.export.title')}</strong>
            <button
              type="button"
              className="btn ghost sm"
              onClick={() => {
                try {
                  downloadJson(`user-${userId}-data-export.json`, bundle);
                } catch (err) {
                  setExportError(err);
                }
              }}
            >
              {t('userTools.export.download')}
            </button>
            <button type="button" className="btn ghost sm" onClick={() => setBundle(null)}>
              {t('userTools.export.close')}
            </button>
          </div>
          <div className="muted meta-copy">
            {t('userTools.export.generatedAt')}: {fmtTime(bundle.generatedAt)}
          </div>
          <details>
            <summary>{t('userTools.export.json')}</summary>
            <pre className="snippet evidence-content" dir="ltr">
              {JSON.stringify(bundle, null, 2)}
            </pre>
          </details>
        </div>
      )}
      {exportError !== null && !exportOpen && (
        <div className="form-error" role="alert">{formatError(exportError)}</div>
      )}

      {exportOpen && (
        <ConfirmDialog
          title={t('userTools.export.action')}
          requireReason
          maxReasonLength={MAX_REASON}
          busy={exportBusy}
          onConfirm={(reason) => void runExport(reason)}
          onCancel={() => {
            setExportError(null);
            setExportOpen(false);
          }}
        >
          <p className="muted meta-copy">{t('userTools.export.warning')}</p>
          {exportError !== null && (
            <div className="form-error" role="alert">{formatError(exportError)}</div>
          )}
        </ConfirmDialog>
      )}
    </section>
  );
}
