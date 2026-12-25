import { useCallback, useEffect, useState } from 'react';
import { api, type E2eeDeviceMetadata } from '../api';
import { useI18n } from '../i18n';
import { useLatestRequest } from '../lib/async';
import { expectRecords } from '../lib/shape';
import { Chip, ConfirmDialog, ErrorBlock, Loading, Toast, fmtTime, useApiErrorMessage, useToast } from './ui';

export default function UserE2eeDevices({
  userId,
  onChanged,
  onToast,
}: {
  userId: string;
  onChanged?: () => void;
  onToast?: (message: string) => void;
}) {
  const { t } = useI18n();
  const formatError = useApiErrorMessage();
  const latest = useLatestRequest();
  const localToast = useToast();
  const showToast = onToast ?? localToast.show;
  const [devices, setDevices] = useState<E2eeDeviceMetadata[] | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [actionError, setActionError] = useState<unknown>(null);
  const [target, setTarget] = useState<E2eeDeviceMetadata | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(() => {
    setLoading(true);
    setError(null);
    latest(
      api<unknown>(`/api/v1/admin/e2ee/users/${encodeURIComponent(userId)}/devices`)
        .then((res) => expectRecords<E2eeDeviceMetadata>(res, 'e2ee devices')),
      (res, err) => {
        setLoading(false);
        if (res) setDevices(res);
        else setError(err);
      },
    );
  }, [latest, userId]);

  useEffect(() => {
    setDevices(null);
    setError(null);
    setActionError(null);
    setTarget(null);
    load();
  }, [load]);

  const confirmRevoke = async (reason: string) => {
    if (!target) return;
    setBusy(true);
    setActionError(null);
    try {
      await api(`/api/v1/admin/e2ee/devices/${encodeURIComponent(target.id)}/revoke`, {
        method: 'POST',
        body: { reason },
      });
      setTarget(null);
      showToast(t('e2ee.devices.revokedSuccess'));
      load();
      onChanged?.();
    } catch (err) {
      setActionError(err);
      setTarget(null);
    } finally {
      setBusy(false);
    }
  };

  return (
    <section>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
        <h3>{t('e2ee.devices.title')}</h3>
        <button type="button" className="btn ghost sm" onClick={load} disabled={loading || busy}>
          {t('common.refresh')}
        </button>
      </div>
      <p className="muted meta-copy" style={{ marginTop: 4 }}>{t('e2ee.devices.notice')}</p>
      {actionError !== null && (
        <div className="form-error" role="alert">{formatError(actionError)}</div>
      )}
      {loading && !devices ? (
        <Loading />
      ) : error !== null && !devices ? (
        <ErrorBlock error={error} onRetry={load} retrying={loading} />
      ) : !devices || devices.length === 0 ? (
        <>
          {error !== null && (
            <div className="form-error dialog-inline-error" role="alert">
              <span>{formatError(error)}</span>
              <button type="button" className="btn ghost sm" onClick={load} disabled={loading}>
                {t('common.retry')}
              </button>
            </div>
          )}
          <p className="muted meta-copy">{t('e2ee.devices.empty')}</p>
        </>
      ) : (
        <div style={{ display: 'grid', gap: 10 }} aria-busy={loading || undefined}>
          {error !== null && (
            <div className="form-error dialog-inline-error" role="alert">
              <span>{formatError(error)}</span>
              <button type="button" className="btn ghost sm" onClick={load} disabled={loading}>
                {t('common.retry')}
              </button>
            </div>
          )}
          {devices.map((device) => (
            <article key={device.id} className="card" style={{ padding: 12 }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', alignItems: 'center' }}>
                  <Chip tone={device.revokedAt ? 'low' : 'success'}>
                    {t(device.revokedAt ? 'e2ee.devices.revoked' : 'e2ee.devices.active')}
                  </Chip>
                  <Chip tone={device.supportsV2 ? 'success' : 'medium'}>
                    {t(device.supportsV2 ? 'e2ee.devices.v2' : 'e2ee.devices.v1')}
                  </Chip>
                </div>
                {!device.revokedAt && (
                  <button
                    type="button"
                    className="btn danger sm"
                    disabled={busy}
                    aria-label={`${t('e2ee.devices.revoke')} · ${device.id}`}
                    onClick={() => setTarget(device)}
                  >
                    {t('e2ee.devices.revoke')}
                  </button>
                )}
              </div>
              <div className="mono micro-copy muted" style={{ marginTop: 6, overflowWrap: 'anywhere' }}>
                {device.id}
              </div>
              <dl style={{ margin: '8px 0 0', display: 'grid', gap: 4, fontSize: '0.8125rem' }}>
                <div>
                  <dt className="muted" style={{ display: 'inline' }}>{t('e2ee.devices.fingerprint')}: </dt>
                  <dd className="mono" style={{ display: 'inline', margin: 0 }}>{device.fingerprint || '—'}</dd>
                </div>
                {device.signingKeyFingerprint && (
                  <div>
                    <dt className="muted" style={{ display: 'inline' }}>{t('e2ee.devices.signingFingerprint')}: </dt>
                    <dd className="mono" style={{ display: 'inline', margin: 0 }}>{device.signingKeyFingerprint}</dd>
                  </div>
                )}
                <div>
                  <dt className="muted" style={{ display: 'inline' }}>{t('e2ee.devices.createdAt')}: </dt>
                  <dd style={{ display: 'inline', margin: 0 }}>{fmtTime(device.createdAt)}</dd>
                </div>
                {device.revokedAt && (
                  <div>
                    <dt className="muted" style={{ display: 'inline' }}>{t('e2ee.devices.revokedAt')}: </dt>
                    <dd style={{ display: 'inline', margin: 0 }}>{fmtTime(device.revokedAt)}</dd>
                  </div>
                )}
              </dl>
            </article>
          ))}
        </div>
      )}
      {target && (
        <ConfirmDialog
          title={t('e2ee.devices.confirmRevoke')}
          requireReason
          maxReasonLength={500}
          confirmDanger
          busy={busy}
          onConfirm={(reason) => void confirmRevoke(reason)}
          onCancel={() => setTarget(null)}
        >
          <p className="muted meta-copy">{t('e2ee.devices.revokeHint')}</p>
          <p className="mono micro-copy" style={{ overflowWrap: 'anywhere' }}>{target.fingerprint || target.id}</p>
        </ConfirmDialog>
      )}
      {!onToast && <Toast message={localToast.message} />}
    </section>
  );
}
