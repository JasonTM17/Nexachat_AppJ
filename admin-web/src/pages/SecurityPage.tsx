import { useCallback, useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { createPortal } from 'react-dom';
import {
  api,
  ApiException,
  getAdminMfaStatus,
  getPasskeyRegistrationOptions,
  getPasskeys,
  revokePasskey,
  verifyPasskeyRegistration,
  type AdminMfaDisableRequest,
  type AdminMfaSetup,
  type AdminMfaStatus,
  type AdminPasskeySummary,
} from '../api';
import { useI18n, type StringKey } from '../i18n';
import { expectRecord, malformedResponse } from '../lib/shape';
import {
  isWebAuthnSupported,
  mapWebAuthnError,
  serializeRegistrationCredential,
  toCreationOptions,
  WEBAUTHN_ERROR_KEYS,
  WebAuthnClientError,
} from '../lib/webauthn';
import {
  Chip,
  ErrorBlock,
  Loading,
  Toast,
  fmtTime,
  useApiErrorMessage,
  useModalLayer,
  useToast,
} from '../components/ui';

type Translate = (key: StringKey, vars?: Record<string, string | number>) => string;

function normalizePasskey(value: unknown): AdminPasskeySummary {
  const raw = expectRecord<Record<string, unknown>>(value, 'passkey');
  if (typeof raw.id !== 'string' || !raw.id) throw malformedResponse('passkey');
  if (typeof raw.credentialId !== 'string' || !raw.credentialId) throw malformedResponse('passkey');
  const transports = Array.isArray(raw.transports)
    ? raw.transports.filter((item): item is string => typeof item === 'string')
    : [];
  return {
    id: raw.id,
    credentialId: raw.credentialId,
    label: typeof raw.label === 'string' && raw.label.trim() ? raw.label.trim() : null,
    transports,
    createdAt: typeof raw.createdAt === 'string' ? raw.createdAt : null,
    lastUsedAt: typeof raw.lastUsedAt === 'string' ? raw.lastUsedAt : null,
    signCount: typeof raw.signCount === 'number' && Number.isFinite(raw.signCount)
      ? Math.max(0, Math.trunc(raw.signCount))
      : 0,
  };
}

function credentialFingerprint(credentialId: string): string {
  if (credentialId.length <= 16) return credentialId;
  return `${credentialId.slice(0, 8)}…${credentialId.slice(-6)}`;
}

function webAuthnErrorText(error: WebAuthnClientError, t: Translate): string {
  return t(WEBAUTHN_ERROR_KEYS[error.code]);
}

function registrationErrorText(
  error: unknown,
  t: Translate,
  formatError: (error: unknown) => string,
): string {
  if (error instanceof WebAuthnClientError) return webAuthnErrorText(error, t);
  if (error instanceof ApiException) {
    if (error.status === 409 || error.code === 'CONFLICT') return t('mfa.passkeys.error.alreadyRegistered');
    if (error.status === 400) return t('mfa.passkeys.error.registrationFailed');
  }
  return formatError(error);
}

function revokeErrorText(
  error: unknown,
  t: Translate,
  formatError: (error: unknown) => string,
): string {
  if (error instanceof ApiException) {
    if (error.code === 'WRONG_PASSWORD') return t('stepUp.error.wrongPassword');
    if (error.code === 'PASSWORD_REQUIRED') return t('mfa.passkeys.error.passwordRequired');
    if (error.code === 'NOT_FOUND' || error.status === 404) return t('mfa.passkeys.error.notFound');
  }
  return formatError(error);
}

function normalizeSetup(value: unknown): AdminMfaSetup {
  const raw = expectRecord<Record<string, unknown>>(value, 'TOTP setup');
  if (typeof raw.secret !== 'string' || !raw.secret || typeof raw.otpauthUri !== 'string' || !raw.otpauthUri) {
    throw malformedResponse('TOTP setup');
  }
  return { secret: raw.secret, otpauthUri: raw.otpauthUri };
}

function normalizeRecoveryCodes(value: unknown): string[] {
  const raw = expectRecord<Record<string, unknown>>(value, 'MFA confirmation');
  if (!Array.isArray(raw.recoveryCodes) || raw.recoveryCodes.some((code) => typeof code !== 'string')) {
    throw malformedResponse('MFA confirmation');
  }
  return raw.recoveryCodes as string[];
}

async function copyText(text: string): Promise<boolean> {
  const returnFocus = document.activeElement instanceof HTMLElement
    ? document.activeElement
    : null;
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text);
      return true;
    }
  } catch {
    // Fall through to the legacy path below.
  }
  const area = document.createElement('textarea');
  try {
    area.value = text;
    area.setAttribute('readonly', '');
    area.style.position = 'fixed';
    area.style.opacity = '0';
    document.body.appendChild(area);
    area.select();
    return typeof document.execCommand === 'function' && document.execCommand('copy');
  } catch {
    return false;
  } finally {
    area.remove();
    if (returnFocus?.isConnected) returnFocus.focus({ preventScroll: true });
  }
}

function downloadText(filename: string, content: string) {
  const blob = new Blob([content], { type: 'text/plain;charset=utf-8' });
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

function mfaErrorText(
  error: unknown,
  t: Translate,
  formatError: (error: unknown) => string,
): string {
  if (error instanceof ApiException) {
    if (error.code === 'WRONG_PASSWORD') return t('stepUp.error.wrongPassword');
    if (error.code === 'MFA_CODE_INVALID') return t('mfa.codeInvalid');
    if (error.code === 'MFA_NOT_ENROLLED') return t('mfa.notEnrolled');
    if (error.code === 'MFA_ALREADY_ENABLED') return t('mfa.alreadyEnabled');
  }
  return formatError(error);
}

/**
 * Self-service staff security page: TOTP enrollment, one-time recovery codes,
 * disabling, and browser WebAuthn passkey enrollment/removal. Available to
 * every staff role (ADMIN/MODERATOR/AUDITOR/SUPPORT).
 */
export default function SecurityPage() {
  const { t } = useI18n();
  const formatError = useApiErrorMessage();
  const toast = useToast();

  const [status, setStatus] = useState<AdminMfaStatus | null>(null);
  const [statusError, setStatusError] = useState<unknown>(null);
  const [refreshing, setRefreshing] = useState(false);

  const [setup, setSetup] = useState<AdminMfaSetup | null>(null);
  const [setupBusy, setSetupBusy] = useState(false);
  const [setupError, setSetupError] = useState<unknown>(null);
  const [code, setCode] = useState('');
  const [confirmBusy, setConfirmBusy] = useState(false);
  const [confirmError, setConfirmError] = useState<unknown>(null);
  const [codeMissing, setCodeMissing] = useState(false);

  const [recoveryCodes, setRecoveryCodes] = useState<string[] | null>(null);
  const [copied, setCopied] = useState<'secret' | 'uri' | 'codes' | null>(null);
  const [copyFailed, setCopyFailed] = useState(false);
  const [downloadFailed, setDownloadFailed] = useState(false);
  const copyTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  const [disableOpen, setDisableOpen] = useState(false);
  const [disableBusy, setDisableBusy] = useState(false);
  const [disableError, setDisableError] = useState<unknown>(null);

  const [passkeys, setPasskeys] = useState<AdminPasskeySummary[] | null>(null);
  const [passkeysError, setPasskeysError] = useState<unknown>(null);
  const [passkeysRefreshing, setPasskeysRefreshing] = useState(false);

  const [addOpen, setAddOpen] = useState(false);
  const [label, setLabel] = useState('');
  const [labelTooLong, setLabelTooLong] = useState(false);
  const [addBusy, setAddBusy] = useState(false);
  const [addError, setAddError] = useState<unknown>(null);

  const [revokeTarget, setRevokeTarget] = useState<AdminPasskeySummary | null>(null);
  const [revokeBusy, setRevokeBusy] = useState(false);
  const [revokeError, setRevokeError] = useState<unknown>(null);

  const statusRequest = useRef(0);
  const passkeysRequest = useRef(0);
  const labelInputRef = useRef<HTMLInputElement>(null);
  const addButtonRef = useRef<HTMLButtonElement>(null);
  const addWasOpen = useRef(false);
  const webAuthnSupported = isWebAuthnSupported();

  const loadStatus = useCallback(() => {
    const req = ++statusRequest.current;
    setRefreshing(true);
    setStatusError(null);
    getAdminMfaStatus()
      .then((next) => {
        if (req !== statusRequest.current) return;
        setStatus(next);
      })
      .catch((err) => {
        if (req !== statusRequest.current) return;
        setStatusError(err ?? true);
      })
      .finally(() => {
        if (req === statusRequest.current) setRefreshing(false);
      });
  }, []);

  const loadPasskeys = useCallback(() => {
    const req = ++passkeysRequest.current;
    setPasskeysRefreshing(true);
    setPasskeysError(null);
    getPasskeys()
      .then((items) => items.map(normalizePasskey))
      .then((next) => {
        if (req !== passkeysRequest.current) return;
        setPasskeys(next);
      })
      .catch((err) => {
        if (req !== passkeysRequest.current) return;
        setPasskeysError(err ?? true);
      })
      .finally(() => {
        if (req === passkeysRequest.current) setPasskeysRefreshing(false);
      });
  }, []);

  useEffect(() => {
    loadStatus();
    loadPasskeys();
    return () => {
      statusRequest.current += 1;
      passkeysRequest.current += 1;
    };
  }, [loadStatus, loadPasskeys]);

  useEffect(() => {
    if (addOpen) {
      addWasOpen.current = true;
      labelInputRef.current?.focus();
    } else if (addWasOpen.current) {
      addWasOpen.current = false;
      addButtonRef.current?.focus();
    }
  }, [addOpen]);

  useEffect(() => () => {
    if (copyTimer.current) clearTimeout(copyTimer.current);
  }, []);

  const markCopied = (kind: 'secret' | 'uri' | 'codes') => {
    setCopyFailed(false);
    setCopied(kind);
    if (copyTimer.current) clearTimeout(copyTimer.current);
    copyTimer.current = setTimeout(() => setCopied(null), 2500);
  };

  const copyValue = async (kind: 'secret' | 'uri' | 'codes', value: string) => {
    const ok = await copyText(value);
    if (ok) markCopied(kind);
    else {
      if (copyTimer.current) clearTimeout(copyTimer.current);
      setCopied(null);
      setCopyFailed(true);
    }
  };

  const startSetup = async () => {
    if (setupBusy) return;
    setSetupBusy(true);
    setSetupError(null);
    setConfirmError(null);
    setCodeMissing(false);
    try {
      const res = await api<unknown>('/api/v1/admin/mfa/totp/setup', {
        method: 'POST',
        noStore: true,
      });
      const next = normalizeSetup(res);
      setRecoveryCodes(null);
      setSetup(next);
      setCode('');
      setCopied(null);
      setCopyFailed(false);
    } catch (err) {
      setSetupError(err);
    } finally {
      setSetupBusy(false);
    }
  };

  const cancelSetup = () => {
    setSetup(null);
    setCode('');
    setConfirmError(null);
    setSetupError(null);
    setCodeMissing(false);
    setCopied(null);
    setCopyFailed(false);
  };

  const confirmSetup = async (e: FormEvent) => {
    e.preventDefault();
    if (!setup || confirmBusy) return;
    const clean = code.trim();
    if (!clean) {
      setCodeMissing(true);
      return;
    }
    setConfirmBusy(true);
    setConfirmError(null);
    setCodeMissing(false);
    try {
      const res = await api<unknown>('/api/v1/admin/mfa/totp/confirm', {
        method: 'POST',
        body: { code: clean },
        noStore: true,
      });
      const codes = normalizeRecoveryCodes(res);
      setSetup(null);
      setCode('');
      setRecoveryCodes(codes);
      setCopied(null);
      setCopyFailed(false);
      setDownloadFailed(false);
      toast.show(t('mfa.enabled.success'));
      loadStatus();
    } catch (err) {
      setConfirmError(err);
    } finally {
      setConfirmBusy(false);
    }
  };

  const dismissRecoveryCodes = () => {
    setRecoveryCodes(null);
    setCopied(null);
    setCopyFailed(false);
    setDownloadFailed(false);
  };

  const disableMfa = async (payload: AdminMfaDisableRequest) => {
    if (disableBusy) return;
    setDisableBusy(true);
    setDisableError(null);
    try {
      await api('/api/v1/admin/mfa/totp/disable', {
        method: 'POST',
        body: payload,
        noStore: true,
      });
      setDisableOpen(false);
      setRecoveryCodes(null);
      setSetup(null);
      setCode('');
      toast.show(t('mfa.disable.success'));
      loadStatus();
    } catch (err) {
      setDisableError(err);
    } finally {
      setDisableBusy(false);
    }
  };

  const openAdd = () => {
    if (addBusy) return;
    setLabel('');
    setLabelTooLong(false);
    setAddError(null);
    setAddOpen(true);
  };

  const cancelAdd = () => {
    if (addBusy) return;
    setAddOpen(false);
    setLabel('');
    setLabelTooLong(false);
    setAddError(null);
  };

  const addPasskey = async (e: FormEvent) => {
    e.preventDefault();
    if (addBusy) return;
    const trimmedLabel = label.trim();
    if (trimmedLabel.length > 100) {
      setLabelTooLong(true);
      labelInputRef.current?.focus();
      return;
    }
    if (!webAuthnSupported) {
      setAddError(new WebAuthnClientError('unsupported'));
      return;
    }
    setAddBusy(true);
    setAddError(null);
    try {
      const serverOptions = await getPasskeyRegistrationOptions();
      const publicKey = toCreationOptions(serverOptions);
      let credential: Credential | null;
      try {
        credential = await navigator.credentials.create({ publicKey });
      } catch (err) {
        throw mapWebAuthnError(err);
      }
      if (!credential || credential.type !== 'public-key') {
        throw new WebAuthnClientError('failed');
      }
      const credentialPayload = serializeRegistrationCredential(credential as PublicKeyCredential);
      await verifyPasskeyRegistration({
        ...(trimmedLabel ? { label: trimmedLabel } : {}),
        credential: credentialPayload,
      });
      setAddOpen(false);
      setLabel('');
      setLabelTooLong(false);
      setAddError(null);
      toast.show(t('mfa.passkeys.added'));
      loadStatus();
      loadPasskeys();
    } catch (err) {
      setAddError(err);
    } finally {
      setAddBusy(false);
    }
  };

  const openRevoke = (passkey: AdminPasskeySummary) => {
    setRevokeError(null);
    setRevokeTarget(passkey);
  };

  const cancelRevoke = () => {
    if (revokeBusy) return;
    setRevokeTarget(null);
    setRevokeError(null);
  };

  const submitRevoke = async (passkey: AdminPasskeySummary, password: string) => {
    if (revokeBusy) return;
    setRevokeBusy(true);
    setRevokeError(null);
    try {
      await revokePasskey(passkey.id, password);
      setRevokeTarget(null);
      toast.show(t('mfa.passkeys.revoked'));
      loadStatus();
      loadPasskeys();
    } catch (err) {
      setRevokeError(err);
      if (err instanceof ApiException && (err.status === 404 || err.code === 'NOT_FOUND')) {
        loadStatus();
        loadPasskeys();
      }
    } finally {
      setRevokeBusy(false);
    }
  };

  return (
    <>
      <div className="social-stack" aria-busy={refreshing || undefined}>
        <section className="card" aria-labelledby="mfa-status-title">
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
            <h2 id="mfa-status-title" style={{ margin: 0 }}>{t('mfa.status.title')}</h2>
            <button
              type="button"
              className="btn ghost sm"
              onClick={loadStatus}
              disabled={refreshing}
            >
              {t('common.refresh')}
            </button>
          </div>
          <p className="page-blurb">{t('mfa.status.description')}</p>
          {statusError !== null && !status ? (
            <ErrorBlock error={statusError} onRetry={loadStatus} retrying={refreshing} />
          ) : !status ? (
            <Loading />
          ) : (
            <>
              {statusError !== null && (
                <div className="form-error" role="alert">
                  {formatError(statusError)}{' '}
                  <button type="button" className="btn ghost sm" onClick={loadStatus} disabled={refreshing}>
                    {t('common.retry')}
                  </button>
                </div>
              )}
              <div className="action-row">
                <Chip tone={status.confirmed ? 'success' : 'medium'}>
                  {t(status.confirmed ? 'mfa.status.confirmed' : status.enrolled ? 'mfa.status.pending' : 'mfa.status.notEnrolled')}
                </Chip>
                <Chip tone={status.passkeyCount > 0 ? 'success' : 'medium'}>
                  {`${t('mfa.status.passkeys')}: ${status.passkeyCount}`}
                </Chip>
                <span className="muted meta-copy">
                  {t('mfa.status.recoveryRemaining')}: <strong>{status.recoveryCodesRemaining}</strong>
                </span>
              </div>
              <p className="muted meta-copy" style={{ marginTop: 8 }}>
                {t('mfa.status.requiredNote')}
              </p>
            </>
          )}
        </section>

        {recoveryCodes !== null && (
          <section className="card" aria-labelledby="mfa-recovery-title">
            <h2 id="mfa-recovery-title" style={{ marginTop: 0 }}>{t('mfa.recovery.title')}</h2>
            <div className="social-banner is-warn" role="note">
              <strong>{t('mfa.recovery.warning')}</strong>
            </div>
            <p className="muted meta-copy">{t('mfa.recovery.hint')}</p>
            <ul className="recovery-codes" style={{ listStyle: 'none', padding: 0, display: 'grid', gap: 6 }}>
              {recoveryCodes.map((recoveryCode) => (
                <li key={recoveryCode}>
                  <code dir="ltr">{recoveryCode}</code>
                </li>
              ))}
            </ul>
            {copyFailed && (
              <div className="form-error" role="alert">{t('mfa.setup.copyFailed')}</div>
            )}
            {downloadFailed && (
              <div className="form-error" role="alert">{t('mfa.recovery.downloadFailed')}</div>
            )}
            <div className="action-row">
              <button
                type="button"
                className="btn ghost sm"
                onClick={() => void copyValue('codes', recoveryCodes.join('\n'))}
              >
                {copied === 'codes' ? t('mfa.recovery.copied') : t('mfa.recovery.copyAll')}
              </button>
              <button
                type="button"
                className="btn ghost sm"
                onClick={() => {
                  setDownloadFailed(false);
                  try {
                    downloadText(
                      'nexachat-admin-recovery-codes.txt',
                      `${t('mfa.recovery.title')}\n\n${recoveryCodes.join('\n')}\n`,
                    );
                  } catch {
                    setDownloadFailed(true);
                  }
                }}
              >
                {t('mfa.recovery.download')}
              </button>
              <button type="button" className="btn primary sm" onClick={dismissRecoveryCodes}>
                {t('mfa.recovery.done')}
              </button>
            </div>
          </section>
        )}

        {status && !status.confirmed && recoveryCodes === null && (
          <section className="card" aria-labelledby="mfa-setup-title">
            <h2 id="mfa-setup-title" style={{ marginTop: 0 }}>{t('mfa.setup.title')}</h2>
            <p className="page-blurb">{t('mfa.setup.description')}</p>
            {setupError !== null && (
              <div className="form-error" role="alert">{mfaErrorText(setupError, t, formatError)}</div>
            )}
            {!setup ? (
              <button
                type="button"
                className="btn primary"
                disabled={setupBusy}
                aria-busy={setupBusy || undefined}
                onClick={() => void startSetup()}
              >
                {status.enrolled ? t('mfa.setup.restart') : t('mfa.setup.start')}
              </button>
            ) : (
              <>
                <div className="social-banner is-warn" role="note">
                  {t('mfa.setup.secretWarning')}
                </div>
                <dl className="evidence-meta">
                  <div>
                    <dt>{t('mfa.setup.secret')}</dt>
                    <dd>
                      <code dir="ltr" style={{ overflowWrap: 'anywhere' }}>{setup.secret}</code>{' '}
                      <button
                        type="button"
                        className="btn ghost sm"
                        aria-label={`${t('mfa.setup.copy')}: ${t('mfa.setup.secret')}`}
                        onClick={() => void copyValue('secret', setup.secret)}
                      >
                        {t('mfa.setup.copy')}
                      </button>
                    </dd>
                  </div>
                  <div>
                    <dt>{t('mfa.setup.uri')}</dt>
                    <dd>
                      <code dir="ltr" style={{ overflowWrap: 'anywhere' }}>{setup.otpauthUri}</code>{' '}
                      <button
                        type="button"
                        className="btn ghost sm"
                        aria-label={`${t('mfa.setup.copy')}: ${t('mfa.setup.uri')}`}
                        onClick={() => void copyValue('uri', setup.otpauthUri)}
                      >
                        {t('mfa.setup.copy')}
                      </button>
                    </dd>
                  </div>
                </dl>
                <p className="muted meta-copy">{t('mfa.setup.uriHint')}</p>
                {(copied === 'secret' || copied === 'uri') && (
                  <p className="muted meta-copy" role="status">{t('mfa.setup.copied')}</p>
                )}
                {copyFailed && (
                  <div className="form-error" role="alert">{t('mfa.setup.copyFailed')}</div>
                )}
                <form noValidate onSubmit={(e) => void confirmSetup(e)}>
                  <div className="field" style={{ maxWidth: 320 }}>
                    <label htmlFor="mfa-confirm-code">{t('mfa.setup.code')} *</label>
                    <input
                      id="mfa-confirm-code"
                      className="input"
                      type="text"
                      inputMode="numeric"
                      autoComplete="one-time-code"
                      maxLength={16}
                      disabled={confirmBusy}
                      value={code}
                      aria-invalid={codeMissing || undefined}
                      aria-describedby="mfa-confirm-code-hint"
                      onChange={(e) => {
                        setCode(e.target.value);
                        if (codeMissing) setCodeMissing(false);
                        if (confirmError !== null) setConfirmError(null);
                      }}
                    />
                    <span className="muted meta-copy" id="mfa-confirm-code-hint">
                      {t('mfa.setup.codeHint')}
                    </span>
                    {codeMissing && (
                      <span className="form-error" role="alert">{t('mfa.setup.codeRequired')}</span>
                    )}
                  </div>
                  {confirmError !== null && (
                    <div className="form-error" role="alert">{mfaErrorText(confirmError, t, formatError)}</div>
                  )}
                  <div className="action-row">
                    <button
                      type="submit"
                      className="btn primary"
                      disabled={confirmBusy}
                      aria-busy={confirmBusy || undefined}
                    >
                      {confirmBusy ? t('mfa.setup.confirming') : t('mfa.setup.confirm')}
                    </button>
                    <button
                      type="button"
                      className="btn ghost"
                      disabled={confirmBusy}
                      onClick={cancelSetup}
                    >
                      {t('mfa.setup.cancel')}
                    </button>
                  </div>
                </form>
              </>
            )}
          </section>
        )}

        {status?.confirmed && recoveryCodes === null && (
          <section className="card" aria-labelledby="mfa-disable-title">
            <h2 id="mfa-disable-title" style={{ marginTop: 0 }}>{t('mfa.disable.title')}</h2>
            <p className="page-blurb">{t('mfa.disable.description')}</p>
            <button
              type="button"
              className="btn danger"
              onClick={() => {
                setDisableError(null);
                setDisableOpen(true);
              }}
            >
              {t('mfa.disable.action')}
            </button>
          </section>
        )}

        <section className="card" aria-labelledby="mfa-passkeys-title">
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
            <h2 id="mfa-passkeys-title" style={{ margin: 0 }}>{t('mfa.passkeys.title')}</h2>
            {status && (
              <Chip tone={status.passkeyCount > 0 ? 'success' : 'medium'}>
                {t('mfa.passkeys.count', { n: status.passkeyCount })}
              </Chip>
            )}
          </div>
          <p className="muted meta-copy" role="note" style={{ marginTop: 8 }}>
            {t('mfa.passkeys.description')}
          </p>
          {!webAuthnSupported && (
            <div className="social-banner is-warn" role="note">{t('mfa.passkeys.unsupported')}</div>
          )}
          {passkeysError !== null && passkeys === null ? (
            <ErrorBlock error={passkeysError} onRetry={loadPasskeys} retrying={passkeysRefreshing} />
          ) : passkeys === null ? (
            <Loading />
          ) : (
            <>
              {passkeysError !== null && (
                <div className="form-error" role="alert">
                  {formatError(passkeysError)}{' '}
                  <button type="button" className="btn ghost sm" onClick={loadPasskeys} disabled={passkeysRefreshing}>
                    {t('common.retry')}
                  </button>
                </div>
              )}
              {passkeys.length === 0 ? (
                <p className="muted meta-copy">{t('mfa.passkeys.empty')}</p>
              ) : (
                <ul
                  className="passkey-list"
                  style={{ listStyle: 'none', padding: 0, margin: '12px 0 0', display: 'grid', gap: 10 }}
                >
                  {passkeys.map((passkey) => {
                    const displayLabel = passkey.label ?? t('mfa.passkeys.unnamed');
                    return (
                      <li
                        key={passkey.id}
                        style={{ border: '1px solid var(--border)', borderRadius: 'var(--radius)', padding: 12 }}
                      >
                        <div className="action-row" style={{ justifyContent: 'space-between', alignItems: 'center' }}>
                          <strong>{displayLabel}</strong>
                          <button
                            type="button"
                            className="btn danger sm"
                            aria-label={t('mfa.passkeys.removeNamed', { label: displayLabel })}
                            disabled={revokeBusy && revokeTarget?.id === passkey.id}
                            onClick={() => openRevoke(passkey)}
                          >
                            {t('mfa.passkeys.remove')}
                          </button>
                        </div>
                        <dl className="evidence-meta">
                          <div>
                            <dt>{t('mfa.passkeys.fingerprint')}</dt>
                            <dd><code dir="ltr">{credentialFingerprint(passkey.credentialId)}</code></dd>
                          </div>
                          <div>
                            <dt>{t('mfa.passkeys.transports')}</dt>
                            <dd>{passkey.transports.length > 0 ? passkey.transports.join(', ') : '-'}</dd>
                          </div>
                          <div>
                            <dt>{t('mfa.passkeys.createdAt')}</dt>
                            <dd>{fmtTime(passkey.createdAt)}</dd>
                          </div>
                          <div>
                            <dt>{t('mfa.passkeys.lastUsedAt')}</dt>
                            <dd>
                              {passkey.lastUsedAt
                                ? fmtTime(passkey.lastUsedAt)
                                : t('mfa.passkeys.neverUsed')}
                            </dd>
                          </div>
                          <div>
                            <dt>{t('mfa.passkeys.signCount')}</dt>
                            <dd>{passkey.signCount}</dd>
                          </div>
                        </dl>
                      </li>
                    );
                  })}
                </ul>
              )}
            </>
          )}
          {webAuthnSupported && !addOpen && (
            <div className="action-row" style={{ marginTop: 12 }}>
              <button
                ref={addButtonRef}
                type="button"
                className="btn primary"
                onClick={openAdd}
              >
                {t('mfa.passkeys.add')}
              </button>
            </div>
          )}
          {webAuthnSupported && addOpen && (
            <form noValidate onSubmit={(e) => void addPasskey(e)} style={{ marginTop: 12 }}>
              <div className="field" style={{ maxWidth: 360 }}>
                <label htmlFor="passkey-label">{t('mfa.passkeys.label')}</label>
                <input
                  id="passkey-label"
                  ref={labelInputRef}
                  className="input"
                  type="text"
                  autoComplete="off"
                  maxLength={100}
                  disabled={addBusy}
                  value={label}
                  aria-invalid={labelTooLong || undefined}
                  aria-describedby={labelTooLong ? 'passkey-label-error' : undefined}
                  onChange={(e) => {
                    setLabel(e.target.value);
                    if (labelTooLong) setLabelTooLong(false);
                    if (addError !== null) setAddError(null);
                  }}
                />
                {labelTooLong && (
                  <span className="form-error" id="passkey-label-error" role="alert">
                    {t('mfa.passkeys.labelTooLong')}
                  </span>
                )}
              </div>
              {addError !== null && (
                <div className="form-error" role="alert">
                  {registrationErrorText(addError, t, formatError)}
                </div>
              )}
              <div className="action-row">
                <button
                  type="submit"
                  className="btn primary"
                  disabled={addBusy}
                  aria-busy={addBusy || undefined}
                >
                  {addBusy ? t('mfa.passkeys.registering') : t('mfa.passkeys.register')}
                </button>
                <button type="button" className="btn ghost" disabled={addBusy} onClick={cancelAdd}>
                  {t('common.cancel')}
                </button>
              </div>
            </form>
          )}
        </section>
      </div>

      {disableOpen && (
        <DisableMfaDialog
          busy={disableBusy}
          error={disableError}
          onCancel={() => {
            if (disableBusy) return;
            setDisableOpen(false);
            setDisableError(null);
          }}
          onSubmit={(payload) => void disableMfa(payload)}
        />
      )}

      {revokeTarget && (
        <RevokePasskeyDialog
          key={revokeTarget.id}
          passkey={revokeTarget}
          busy={revokeBusy}
          error={revokeError}
          onCancel={cancelRevoke}
          onSubmit={(password) => void submitRevoke(revokeTarget, password)}
        />
      )}

      <Toast message={toast.message} />
    </>
  );
}

function DisableMfaDialog({
  busy,
  error,
  onCancel,
  onSubmit,
}: {
  busy: boolean;
  error: unknown;
  onCancel: () => void;
  onSubmit: (payload: AdminMfaDisableRequest) => void;
}) {
  const { t } = useI18n();
  const formatError = useApiErrorMessage();
  const dialogRef = useRef<HTMLDivElement>(null);
  const passwordRef = useRef<HTMLInputElement>(null);
  const busyRef = useRef(busy);
  busyRef.current = busy;
  const [password, setPassword] = useState('');
  const [mode, setMode] = useState<'totp' | 'recovery'>('totp');
  const [code, setCode] = useState('');
  const [missing, setMissing] = useState<string | null>(null);
  const titleId = useId();
  const descId = useId();
  const passwordId = useId();
  const codeId = useId();

  useModalLayer(
    () => {
      if (!busyRef.current) onCancel();
    },
    dialogRef,
    passwordRef,
  );

  const submit = (e: FormEvent) => {
    e.preventDefault();
    if (busyRef.current) return;
    if (password.length === 0) {
      setMissing('password');
      passwordRef.current?.focus();
      return;
    }
    const clean = code.trim();
    if (!clean) {
      setMissing('code');
      return;
    }
    setMissing(null);
    const payload: AdminMfaDisableRequest = mode === 'recovery'
      ? { password, recoveryCode: clean }
      : { password, totpCode: clean };
    onSubmit(payload);
  };

  return createPortal(
    <div className="dialog-backdrop">
      <div
        className="dialog"
        role="alertdialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={descId}
        aria-busy={busy || undefined}
        tabIndex={-1}
        ref={dialogRef}
      >
        <h2 id={titleId}>{t('mfa.disable.title')}</h2>
        <p className="muted meta-copy" id={descId}>{t('mfa.disable.description')}</p>
        <form noValidate onSubmit={submit}>
          <div className="field">
            <label htmlFor={passwordId}>{t('mfa.disable.password')} *</label>
            <input
              id={passwordId}
              ref={passwordRef}
              className="input"
              type="password"
              name="current-password"
              autoComplete="current-password"
              required
              disabled={busy}
              value={password}
              onChange={(e) => {
                setPassword(e.target.value);
                if (missing === 'password') setMissing(null);
              }}
            />
            {missing === 'password' && (
              <span className="form-error" role="alert">{t('stepUp.error.passwordMissing')}</span>
            )}
          </div>
          <div className="field">
            <div className="action-row" role="group" aria-label={t('stepUp.codeMode')}>
              <button
                type="button"
                className={`btn sm ${mode === 'totp' ? 'primary' : 'ghost'}`}
                aria-pressed={mode === 'totp'}
                disabled={busy}
                onClick={() => {
                  setMode('totp');
                  setCode('');
                  setMissing(null);
                }}
              >
                {t('stepUp.useTotp')}
              </button>
              <button
                type="button"
                className={`btn sm ${mode === 'recovery' ? 'primary' : 'ghost'}`}
                aria-pressed={mode === 'recovery'}
                disabled={busy}
                onClick={() => {
                  setMode('recovery');
                  setCode('');
                  setMissing(null);
                }}
              >
                {t('stepUp.useRecovery')}
              </button>
            </div>
            <label htmlFor={codeId}>
              {mode === 'totp' ? t('mfa.disable.totp') : t('mfa.disable.recovery')} *
            </label>
            <input
              id={codeId}
              className="input"
              type="text"
              name={mode === 'totp' ? 'one-time-code' : 'recovery-code'}
              inputMode={mode === 'totp' ? 'numeric' : 'text'}
              autoComplete={mode === 'totp' ? 'one-time-code' : 'off'}
              spellCheck={false}
              maxLength={mode === 'totp' ? 16 : 32}
              disabled={busy}
              value={code}
              onChange={(e) => {
                setCode(e.target.value);
                if (missing === 'code') setMissing(null);
              }}
            />
            {missing === 'code' && (
              <span className="form-error" role="alert">{t('mfa.disable.codeRequired')}</span>
            )}
          </div>
          {error !== null && (
            <div className="form-error" role="alert">{mfaErrorText(error, t, formatError)}</div>
          )}
          <div className="dialog-actions">
            <button type="button" className="btn ghost" disabled={busy} onClick={onCancel}>
              {t('common.cancel')}
            </button>
            <button type="submit" className="btn danger" disabled={busy} aria-busy={busy || undefined}>
              {busy ? t('mfa.disable.busy') : t('mfa.disable.confirm')}
            </button>
          </div>
        </form>
      </div>
    </div>,
    document.body,
  );
}

function RevokePasskeyDialog({
  passkey,
  busy,
  error,
  onCancel,
  onSubmit,
}: {
  passkey: AdminPasskeySummary;
  busy: boolean;
  error: unknown;
  onCancel: () => void;
  onSubmit: (password: string) => void;
}) {
  const { t } = useI18n();
  const formatError = useApiErrorMessage();
  const dialogRef = useRef<HTMLDivElement>(null);
  const passwordRef = useRef<HTMLInputElement>(null);
  const busyRef = useRef(busy);
  busyRef.current = busy;
  const [password, setPassword] = useState('');
  const [missing, setMissing] = useState(false);
  const titleId = useId();
  const descId = useId();
  const passwordId = useId();
  const displayLabel = passkey.label ?? t('mfa.passkeys.unnamed');

  useModalLayer(
    () => {
      if (!busyRef.current) onCancel();
    },
    dialogRef,
    passwordRef,
  );

  const submit = (e: FormEvent) => {
    e.preventDefault();
    if (busyRef.current) return;
    if (password.length === 0) {
      setMissing(true);
      passwordRef.current?.focus();
      return;
    }
    setMissing(false);
    onSubmit(password);
  };

  return createPortal(
    <div className="dialog-backdrop">
      <div
        className="dialog"
        role="alertdialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={descId}
        aria-busy={busy || undefined}
        tabIndex={-1}
        ref={dialogRef}
      >
        <h2 id={titleId}>{t('mfa.passkeys.revoke.title')}</h2>
        <p className="muted meta-copy" id={descId}>{t('mfa.passkeys.revoke.description')}</p>
        <p className="muted meta-copy">
          {displayLabel} · <code dir="ltr">{credentialFingerprint(passkey.credentialId)}</code>
        </p>
        <form noValidate onSubmit={submit}>
          <div className="field">
            <label htmlFor={passwordId}>{t('stepUp.password')} *</label>
            <input
              id={passwordId}
              ref={passwordRef}
              className="input"
              type="password"
              name="current-password"
              autoComplete="current-password"
              required
              disabled={busy}
              value={password}
              aria-invalid={missing || undefined}
              aria-describedby={missing ? `${passwordId}-error` : undefined}
              onChange={(e) => {
                setPassword(e.target.value);
                if (missing) setMissing(false);
              }}
            />
            {missing && (
              <span className="form-error" id={`${passwordId}-error`} role="alert">
                {t('stepUp.error.passwordMissing')}
              </span>
            )}
          </div>
          {error !== null && (
            <div className="form-error" role="alert">{revokeErrorText(error, t, formatError)}</div>
          )}
          <div className="dialog-actions">
            <button type="button" className="btn ghost" disabled={busy} onClick={onCancel}>
              {t('common.cancel')}
            </button>
            <button type="submit" className="btn danger" disabled={busy} aria-busy={busy || undefined}>
              {busy ? t('mfa.passkeys.revoke.busy') : t('mfa.passkeys.revoke.confirm')}
            </button>
          </div>
        </form>
      </div>
    </div>,
    document.body,
  );
}
