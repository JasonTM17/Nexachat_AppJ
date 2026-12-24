import { useCallback, useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { createPortal } from 'react-dom';
import {
  ApiException,
  getAdminMfaStatus,
  requestPasskeyStepUp,
  setStepUpPromptHandler,
  type StepUpCredentials,
  type StepUpGrant,
  type StepUpPromptRequest,
  type StepUpPurpose,
} from '../api';
import { useI18n, type StringKey } from '../i18n';
import {
  isWebAuthnSupported,
  WEBAUTHN_ERROR_KEYS,
  WebAuthnClientError,
} from '../lib/webauthn';
import { useApiErrorMessage, useModalLayer } from './ui';

const PURPOSE_KEYS: Record<StepUpPurpose, StringKey> = {
  ROLE_CHANGE: 'stepUp.purpose.ROLE_CHANGE',
  USER_SUSPEND: 'stepUp.purpose.USER_SUSPEND',
  E2EE_ADMIN: 'stepUp.purpose.E2EE_ADMIN',
  SOCIAL_SETTINGS: 'stepUp.purpose.SOCIAL_SETTINGS',
  CONTENT_REVEAL: 'stepUp.purpose.CONTENT_REVEAL',
  BOT_GOVERNANCE: 'stepUp.purpose.BOT_GOVERNANCE',
};

interface ActivePrompt {
  id: number;
  request: StepUpPromptRequest;
}

/**
 * Global host for step-up re-authentication prompts. Mounted once inside the
 * session provider; api.ts calls the registered handler on a 428
 * STEP_UP_REQUIRED response and awaits the grant (or null when cancelled).
 */
export function StepUpPromptHost({ sessionActive = true }: { sessionActive?: boolean }) {
  const [active, setActive] = useState<ActivePrompt | null>(null);
  const resolveRef = useRef<((grant: StepUpGrant | null) => void) | null>(null);
  const idRef = useRef(0);

  useEffect(() => {
    const unregister = setStepUpPromptHandler(
      (request) => new Promise<StepUpGrant | null>((resolve) => {
        resolveRef.current?.(null);
        resolveRef.current = resolve;
        idRef.current += 1;
        setActive({ id: idRef.current, request });
      }),
    );
    return () => {
      unregister();
      const pending = resolveRef.current;
      resolveRef.current = null;
      pending?.(null);
    };
  }, []);

  const finish = useCallback((grant: StepUpGrant | null) => {
    const resolve = resolveRef.current;
    resolveRef.current = null;
    setActive(null);
    resolve?.(grant);
  }, []);

  // A step-up prompt belongs to the session that triggered it: once the
  // operator signs out, idles out, or the session expires, drop the dialog
  // and reject the waiting action instead of leaving a credential prompt
  // floating over the sign-in screen.
  useEffect(() => {
    if (!sessionActive && active) finish(null);
  }, [sessionActive, active, finish]);

  if (!active) return null;
  return (
    <StepUpDialog
      key={active.id}
      request={active.request}
      onResolved={finish}
      onCancel={() => finish(null)}
    />
  );
}

function StepUpDialog({
  request,
  onResolved,
  onCancel,
}: {
  request: StepUpPromptRequest;
  onResolved: (grant: StepUpGrant) => void;
  onCancel: () => void;
}) {
  const { t } = useI18n();
  const formatError = useApiErrorMessage();
  const dialogRef = useRef<HTMLDivElement>(null);
  const passwordRef = useRef<HTMLInputElement>(null);
  const busyRef = useRef(false);
  const onCancelRef = useRef(onCancel);
  onCancelRef.current = onCancel;

  const [password, setPassword] = useState('');
  const [mode, setMode] = useState<'totp' | 'recovery'>('totp');
  const [code, setCode] = useState('');
  const [busy, setBusy] = useState(false);
  const [busyMode, setBusyMode] = useState<'password' | 'passkey' | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [passkeyCount, setPasskeyCount] = useState<number | null>(null);
  const passkeySupported = isWebAuthnSupported();
  busyRef.current = busy;

  const titleId = useId();
  const descId = useId();
  const passwordId = useId();
  const codeId = useId();
  const hintId = useId();
  const errorId = useId();

  useEffect(() => {
    if (!passkeySupported) return;
    let cancelled = false;
    getAdminMfaStatus()
      .then((status) => {
        if (!cancelled) setPasskeyCount(status.passkeyCount);
      })
      .catch(() => {
        if (!cancelled) setPasskeyCount(0);
      });
    return () => {
      cancelled = true;
    };
  }, [passkeySupported]);

  useModalLayer(
    () => {
      if (!busyRef.current) onCancelRef.current();
    },
    dialogRef,
    passwordRef,
  );

  useEffect(() => {
    const signal = request.signal;
    if (!signal) return;
    const onAbort = () => {
      if (!busyRef.current) onCancelRef.current();
    };
    if (signal.aborted) onAbort();
    else signal.addEventListener('abort', onAbort);
    return () => signal.removeEventListener('abort', onAbort);
  }, [request.signal]);

  const switchMode = (next: 'totp' | 'recovery') => {
    if (busyRef.current || next === mode) return;
    setMode(next);
    setCode('');
    setError(null);
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (busyRef.current) return;
    if (password.length === 0) {
      setError(t('stepUp.error.passwordMissing'));
      passwordRef.current?.focus();
      return;
    }
    const cleanCode = code.trim();
    if (mode === 'recovery' && !cleanCode) {
      setError(t('stepUp.error.recoveryRequired'));
      return;
    }
    const credentials: StepUpCredentials = mode === 'recovery'
      ? { password, recoveryCode: cleanCode }
      : { password, ...(cleanCode ? { totpCode: cleanCode } : {}) };
    busyRef.current = true;
    setBusy(true);
    setBusyMode('password');
    setError(null);
    try {
      const grant = await request.verify(credentials);
      setPassword('');
      setCode('');
      onResolved(grant);
    } catch (err) {
      if (err instanceof ApiException) {
        if (err.code === 'WRONG_PASSWORD') {
          setError(t('stepUp.error.wrongPassword'));
        } else if (err.code === 'PASSWORD_REQUIRED') {
          setError(t('stepUp.error.passwordRequired'));
        } else if (err.code === 'MFA_CODE_INVALID') {
          const needsCode = err.message.toLowerCase().includes('required');
          setError(t(needsCode ? 'stepUp.error.mfaRequired' : 'stepUp.error.mfaInvalid'));
        } else if (err.code === 'STEP_UP_CANCELLED') {
          setError(t('stepUp.cancelled'));
        } else {
          setError(formatError(err));
        }
      } else {
        setError(formatError(err));
      }
    } finally {
      busyRef.current = false;
      setBusy(false);
      setBusyMode(null);
    }
  };

  const startPasskey = async () => {
    if (busyRef.current) return;
    busyRef.current = true;
    setBusy(true);
    setBusyMode('passkey');
    setError(null);
    try {
      const grant = request.verifyPasskey
        ? await request.verifyPasskey()
        : await requestPasskeyStepUp(request.purpose);
      setPassword('');
      setCode('');
      onResolved(grant);
    } catch (err) {
      if (err instanceof WebAuthnClientError) {
        setError(t(WEBAUTHN_ERROR_KEYS[err.code]));
      } else if (err instanceof ApiException) {
        if (err.code === 'MFA_NOT_ENROLLED') {
          setPasskeyCount(0);
          setError(t('mfa.passkeys.error.noneEnrolled'));
        } else if (err.code === 'MFA_CODE_INVALID') {
          setError(t('stepUp.passkey.invalid'));
        } else if (err.code === 'STEP_UP_CANCELLED') {
          setError(t('stepUp.cancelled'));
        } else {
          setError(formatError(err));
        }
      } else {
        setError(formatError(err));
      }
    } finally {
      busyRef.current = false;
      setBusy(false);
      setBusyMode(null);
    }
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
        <div className="action-row" style={{ justifyContent: 'space-between', alignItems: 'flex-start' }}>
          <h2 id={titleId} style={{ margin: 0 }}>{t('stepUp.title')}</h2>
          <button
            type="button"
            className="btn ghost sm"
            aria-label={t('common.close')}
            disabled={busy}
            onClick={() => {
              if (!busyRef.current) onCancel();
            }}
          >
            ✕
          </button>
        </div>
        <p className="muted meta-copy" id={descId}>{t('stepUp.description')}</p>
        <p className="muted meta-copy">
          {t('stepUp.purposeLabel')}: <strong>{t(PURPOSE_KEYS[request.purpose])}</strong>
        </p>
        {passkeySupported && passkeyCount !== null && passkeyCount > 0 && (
          <div className="action-row" style={{ marginBottom: 12 }}>
            <button
              type="button"
              className="btn"
              disabled={busy}
              aria-busy={busyMode === 'passkey' || undefined}
              onClick={() => void startPasskey()}
            >
              {busyMode === 'passkey' ? t('stepUp.passkey.waiting') : t('stepUp.passkey.use')}
            </button>
          </div>
        )}
        <form noValidate onSubmit={(e) => void submit(e)}>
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
              aria-invalid={error !== null && password.length === 0 ? true : undefined}
              aria-describedby={error ? errorId : undefined}
              onChange={(e) => {
                setPassword(e.target.value);
                if (error) setError(null);
              }}
            />
          </div>
          <div className="field">
            <div className="action-row" role="group" aria-label={t('stepUp.codeMode')}>
              <button
                type="button"
                className={`btn sm ${mode === 'totp' ? 'primary' : 'ghost'}`}
                aria-pressed={mode === 'totp'}
                disabled={busy}
                onClick={() => switchMode('totp')}
              >
                {t('stepUp.useTotp')}
              </button>
              <button
                type="button"
                className={`btn sm ${mode === 'recovery' ? 'primary' : 'ghost'}`}
                aria-pressed={mode === 'recovery'}
                disabled={busy}
                onClick={() => switchMode('recovery')}
              >
                {t('stepUp.useRecovery')}
              </button>
            </div>
            <label htmlFor={codeId}>
              {mode === 'totp' ? t('stepUp.mfaCode') : t('stepUp.recoveryCode')}
              {mode === 'recovery' ? ' *' : ''}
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
              aria-describedby={hintId}
              onChange={(e) => {
                setCode(e.target.value);
                if (error) setError(null);
              }}
            />
            <span id={hintId} className="muted meta-copy">
              {mode === 'totp' ? t('stepUp.mfaHint') : t('stepUp.recoveryHint')}
            </span>
          </div>
          {error !== null && (
            <div className="form-error" id={errorId} role="alert">{error}</div>
          )}
          <div className="dialog-actions">
            <button
              type="button"
              className="btn ghost"
              disabled={busy}
              onClick={() => {
                if (!busyRef.current) onCancel();
              }}
            >
              {t('common.cancel')}
            </button>
            <button
              type="submit"
              className="btn primary"
              disabled={busy}
              aria-busy={busyMode === 'password' || undefined}
            >
              {busyMode === 'password' ? t('stepUp.verifying') : t('stepUp.submit')}
            </button>
          </div>
        </form>
      </div>
    </div>,
    document.body,
  );
}
