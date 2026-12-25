import { useCallback, useEffect, useId, useState } from 'react';
import {
  adminUserDeviceRevokePath,
  adminUserDevicesPath,
  api,
  ApiException,
  type AdminUserDevice,
} from '../api';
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
type Purpose = (typeof PURPOSES)[number];

/**
 * ADMIN-only push-notification device inspection and single-device revocation.
 * Listing requires an explicit purpose because every read is audited and the
 * endpoint returns 429 after 30 reads/minute; changing the purpose discards the
 * previous result so rows read under another purpose are never relabelled.
 */
export default function UserPushDevices({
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
  const [purpose, setPurpose] = useState<Purpose | ''>('');
  const [devices, setDevices] = useState<AdminUserDevice[] | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [actionError, setActionError] = useState<unknown>(null);
  const [target, setTarget] = useState<AdminUserDevice | null>(null);
  const [revokeError, setRevokeError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback((showSpinner = true) => {
    if (!purpose) return;
    if (showSpinner) {
      setLoading(true);
      setActionError(null);
    }
    setError(null);
    latest(
      api<unknown>(adminUserDevicesPath(userId), {
        method: 'POST',
        body: { purpose },
        noStore: true,
      }).then((res) => expectRecords<AdminUserDevice>(res, 'push devices')),
      (res, err) => {
        setLoading(false);
        if (res) {
          setDevices(res);
          setError(null);
        } else {
          setError(err);
        }
      },
    );
  }, [latest, purpose, userId]);

  useEffect(() => {
    // A purpose change (or account switch) discards rows read under the old
    // purpose and cancels any in-flight response for them.
    latest.cancel();
    setDevices(null);
    setLoading(false);
    setError(null);
    setActionError(null);
    setTarget(null);
    setRevokeError(null);
    return () => latest.cancel();
  }, [purpose, userId, latest]);

  const confirmRevoke = async (reason: string) => {
    if (!target || !purpose || busy) return;
    const deviceId = target.id;
    setBusy(true);
    setRevokeError(null);
    try {
      await api(adminUserDeviceRevokePath(userId, deviceId), {
        method: 'POST',
        body: { purpose, reason },
      });
      setTarget(null);
      setActionError(null);
      showToast(t('pushDevices.revoked'));
      load(false);
      onChanged?.();
    } catch (err) {
      const gone = err instanceof ApiException
        && (err.status === 404 || err.code === 'NOT_FOUND' || err.code === 'USER_NOT_FOUND');
      if (gone) {
        // The device or account disappeared since the list loaded: refresh the
        // rows and surface the reason in the section instead of a stale dialog.
        setTarget(null);
        load(false);
        setActionError(err);
      } else {
        // Keep the dialog open so permission, rate-limit, or step-up failures
        // stay visible above the drawer scrim.
        setRevokeError(err);
      }
    } finally {
      setBusy(false);
    }
  };

  const closeRevoke = () => {
    if (busy) return;
    setTarget(null);
    setRevokeError(null);
  };

  return (
    <section className="push-devices">
      <h3>{t('pushDevices.title')}</h3>
      <p className="muted meta-copy" style={{ marginTop: 4 }}>{t('pushDevices.notice')}</p>
      <div className="login-filters">
        <label htmlFor={selectId}>{t('pushDevices.purpose')}</label>
        <select
          id={selectId}
          className="select"
          value={purpose}
          disabled={loading || busy}
          onChange={(e) => setPurpose(e.target.value as Purpose | '')}
        >
          <option value="">{t('pushDevices.purpose')}</option>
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
          {t(devices ? 'pushDevices.refresh' : 'pushDevices.show')}
        </button>
      </div>
      {actionError !== null && (
        <div className="form-error" role="alert">{formatError(actionError)}</div>
      )}
      {loading && !devices ? (
        <Loading />
      ) : error !== null && !devices ? (
        <ErrorBlock error={error} onRetry={() => load()} retrying={loading} />
      ) : devices ? (
        <>
          {error !== null && (
            <div className="form-error" role="alert">
              <span>{formatError(error)}</span>{' '}
              <button
                type="button"
                className="btn ghost sm"
                onClick={() => load(false)}
                disabled={loading}
              >
                {t('common.retry')}
              </button>
            </div>
          )}
          {devices.length === 0 ? (
            <p className="muted meta-copy">{t('pushDevices.empty')}</p>
          ) : (
            <div style={{ display: 'grid', gap: 10 }} aria-busy={loading || undefined}>
              {devices.map((device) => {
                const platform = device.platform?.trim() || '—';
                const label = device.deviceLabel?.trim() || t('pushDevices.unknownDevice');
                return (
                  <article key={device.id} className="card" style={{ padding: 12 }}>
                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                      <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', alignItems: 'center' }}>
                        <Chip>{platform}</Chip>
                        <strong dir="auto" style={{ overflowWrap: 'anywhere' }}>{label}</strong>
                      </div>
                      <button
                        type="button"
                        className="btn danger sm"
                        disabled={busy}
                        aria-label={`${t('pushDevices.revoke')}: ${label}`}
                        onClick={() => {
                          setRevokeError(null);
                          setTarget(device);
                        }}
                      >
                        {t('pushDevices.revoke')}
                      </button>
                    </div>
                    <div className="mono micro-copy muted" style={{ marginTop: 6, overflowWrap: 'anywhere' }}>
                      {device.id}
                    </div>
                    <dl style={{ margin: '8px 0 0', display: 'grid', gap: 4, fontSize: '0.8125rem' }}>
                      <div>
                        <dt className="muted" style={{ display: 'inline' }}>{t('pushDevices.createdAt')}: </dt>
                        <dd style={{ display: 'inline', margin: 0 }}>{fmtTime(device.createdAt)}</dd>
                      </div>
                      <div>
                        <dt className="muted" style={{ display: 'inline' }}>{t('pushDevices.updatedAt')}: </dt>
                        <dd style={{ display: 'inline', margin: 0 }}>{fmtTime(device.updatedAt)}</dd>
                      </div>
                      <div>
                        <dt className="muted" style={{ display: 'inline' }}>{t('pushDevices.lastUsedAt')}: </dt>
                        <dd style={{ display: 'inline', margin: 0 }}>
                          {device.lastUsedAt ? fmtTime(device.lastUsedAt) : t('pushDevices.neverUsed')}
                        </dd>
                      </div>
                    </dl>
                  </article>
                );
              })}
            </div>
          )}
        </>
      ) : null}
      {target && purpose && (
        <ConfirmDialog
          title={t('pushDevices.confirmRevoke')}
          requireReason
          maxReasonLength={500}
          confirmDanger
          busy={busy}
          onConfirm={(reason) => void confirmRevoke(reason)}
          onCancel={closeRevoke}
        >
          <p className="muted meta-copy">{t('pushDevices.revokeHint')}</p>
          <p dir="auto" style={{ overflowWrap: 'anywhere' }}>
            {target.deviceLabel?.trim() || t('pushDevices.unknownDevice')} · {target.platform || '—'}
          </p>
          <p className="muted meta-copy">
            {t('pushDevices.purposeLabel')}: {t(`history.${purpose}`)}
          </p>
          {revokeError !== null && (
            <div className="form-error" role="alert">{formatError(revokeError)}</div>
          )}
        </ConfirmDialog>
      )}
      {!onToast && <Toast message={localToast.message} />}
    </section>
  );
}
