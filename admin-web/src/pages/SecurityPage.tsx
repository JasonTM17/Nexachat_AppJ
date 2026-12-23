import { useCallback, useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { createPortal } from 'react-dom';
import {
  api,
  ApiException,
  type AdminMfaDisableRequest,
  type AdminMfaSetup,
  type AdminMfaStatus,
} from '../api';
import { useI18n } from '../i18n';
import { expectRecord, malformedResponse } from '../lib/shape';
import {
  Chip,
  ErrorBlock,
  Loading,
  Toast,
  useApiErrorMessage,
  useModalLayer,
  useToast,
} from '../components/ui';

function normalizeStatus(value: unknown): AdminMfaStatus {
  const raw = expectRecord<Record<string, unknown>>(value, 'MFA status');
  return {
    enrolled: raw.enrolled === true,
    confirmed: raw.confirmed === true,
    recoveryCodesRemaining: typeof raw.recoveryCodesRemaining === 'number'
      && Number.isFinite(raw.recoveryCodesRemaining)
      ? Math.max(0, Math.trunc(raw.recoveryCodesRemaining))
      : 0,
  };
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
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text);
      return true;
    }
  } catch {
    // Fall through to the legacy path below.
  }
  try {
    const area = document.createElement('textarea');
    area.value = text;
    area.setAttribute('readonly', '');
    area.style.position = 'fixed';
    area.style.opacity = '0';
    document.body.appendChild(area);
    area.select();
    const ok = typeof document.execCommand === 'function' && document.execCommand('copy');
    area.remove();
    return ok;
  } catch {
    return false;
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
  t: (key: Parameters<ReturnType<typeof useI18n>['t']>[0], vars?: Record<string, string | number>) => string,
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
 * and disabling. Available to every staff role (ADMIN/MODERATOR/AUDITOR/SUPPORT).
 * Passkeys/WebAuthn are not implemented by the backend yet and are explicitly
 * marked unavailable here instead of faked.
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
  const copyTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  const [disableOpen, setDisableOpen] = useState(false);
  const [disableBusy, setDisableBusy] = useState(false);
  const [disableError, setDisableError] = useState<unknown>(null);

  const statusRequest = useRef(0);

  const loadStatus = useCallback(() => {
    const req = ++statusRequest.current;
    setRefreshing(true);
    setStatusError(null);
    api<unknown>('/api/v1/admin/mfa/status', { noStore: true })
      .then(normalizeStatus)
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

  useEffect(() => {
    loadStatus();
    return () => {
      statusRequest.current += 1;
    };
  }, [loadStatus]);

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
    else setCopyFailed(true);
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
                  try {
                    downloadText(
                      'nexachat-admin-recovery-codes.txt',
                      `${t('mfa.recovery.title')}\n\n${recoveryCodes.join('\n')}\n`,
                    );
                  } catch (err) {
                    setCopyFailed(true);
                    void err;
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
          <h2 id="mfa-passkeys-title" style={{ marginTop: 0 }}>{t('mfa.passkeys.title')}</h2>
          <p className="muted meta-copy">{t('mfa.passkeys.unavailable')}</p>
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
