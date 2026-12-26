import { useEffect, useState, type FormEvent } from 'react';
import { useSession } from '../auth';
import { useI18n } from '../i18n';
import { IDLE_SIGNED_OUT_KEY, SESSION_EXPIRED_KEY } from '../api';
import { safeStorageGet, safeStorageRemove } from '../lib/storage';
import { AdminPreferences } from '../components/AdminPreferences';
import { AdminBrand, AdminBrandMark } from '../components/AdminBrand';
import { useApiErrorMessage } from '../components/ui';

export default function LoginPage() {
  const { t } = useI18n();
  const { signIn, signOutWarning } = useSession();
  const formatError = useApiErrorMessage('login');
  const [identifier, setIdentifier] = useState('');
  const [password, setPassword] = useState('');
  const [showPassword, setShowPassword] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const [sessionExpired, setSessionExpired] = useState(() => Boolean(safeStorageGet('session', SESSION_EXPIRED_KEY)));
  const [idleSignedOut, setIdleSignedOut] = useState(() => Boolean(safeStorageGet('session', IDLE_SIGNED_OUT_KEY)));
  useEffect(() => {
    // Consume the flags on mount: each is shown once and never lingers into a
    // later visit or a fresh login.
    if (safeStorageGet('session', SESSION_EXPIRED_KEY)) {
      safeStorageRemove('session', SESSION_EXPIRED_KEY);
    }
    if (safeStorageGet('session', IDLE_SIGNED_OUT_KEY)) {
      safeStorageRemove('session', IDLE_SIGNED_OUT_KEY);
    }
  }, []);
  useEffect(() => {
    document.title = `${t('login.title')} · ${t('app.name')}`;
  }, [t]);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (busy) return;
    setSessionExpired(false);
    setIdleSignedOut(false);
    setError(null);
    setBusy(true);
    try {
      await signIn(identifier.trim(), password);
    } catch (err) {
      setError(err ?? true);
    } finally {
      setBusy(false);
    }
  };

  return (
    <main className="login-page">
      <aside className="login-brand">
        <div className="login-brand-head">
          <AdminBrandMark size={34} />
          <span className="login-brand-eyebrow">{t('login.eyebrow')}</span>
        </div>
        <div className="login-brand-copy">
          <p className="login-brand-headline">{t('login.headline')}</p>
          <p className="login-brand-hint">{t('login.hint')}</p>
        </div>
        <div className="login-brand-preview" aria-hidden="true">
          <div className="lbp-top">
            <span className="lbp-bar w30" />
            <span className="lbp-pill" />
          </div>
          <div className="lbp-tiles">
            <div className="lbp-tile"><span className="lbp-cap" /><span className="lbp-num" /></div>
            <div className="lbp-tile"><span className="lbp-cap short" /><span className="lbp-num" /></div>
            <div className="lbp-tile"><span className="lbp-cap" /><span className="lbp-num" /></div>
          </div>
          <div className="lbp-chart">
            <span className="lbp-gridline g1" />
            <span className="lbp-gridline g2" />
            <svg viewBox="0 0 320 88" preserveAspectRatio="none">
              <polyline points="0,72 46,62 92,66 138,48 184,54 230,34 276,30 320,14" />
            </svg>
          </div>
          <div className="lbp-rows">
            <div className="lbp-row"><span className="lbp-dot" /><span className="lbp-bar" /><span className="lbp-pill" /></div>
            <div className="lbp-row"><span className="lbp-dot" /><span className="lbp-bar mid" /><span className="lbp-pill warn" /></div>
            <div className="lbp-row"><span className="lbp-dot" /><span className="lbp-bar short" /><span className="lbp-pill ok" /></div>
          </div>
        </div>
        <p className="login-brand-foot">{t('login.restricted')}</p>
      </aside>
      <div className="login-stage">
        <div className="login-stage-header">
          <AdminBrand />
          <AdminPreferences />
        </div>
        <div className="card login-card">
          <h1>{t('login.welcome')}</h1>
          <p className="login-sub">{t('login.subtitle')}</p>
          <form onSubmit={submit} aria-busy={busy}>
            {sessionExpired && (
              <div className="form-notice" role="status">
                {t('login.notice.sessionExpired')}
              </div>
            )}
            {idleSignedOut && (
              <div className="form-notice" role="status">
                {t('login.notice.idle')}
              </div>
            )}
            {signOutWarning && (
              <div className="form-notice" role="alert">
                {t('login.notice.revocationUnconfirmed')}
              </div>
            )}
            {error !== null && (
              <div className="form-error" role="alert">
                {formatError(error)}
              </div>
            )}
            <div className="field">
              <label htmlFor="identifier">{t('login.phone')}</label>
              <input
                id="identifier"
                className="input"
                type="text"
                autoComplete="username"
                enterKeyHint="next"
                value={identifier}
                onChange={(e) => setIdentifier(e.target.value)}
                required
                // autofocus is deliberate and pre-existing: this is a
                // single-purpose sign-in screen and the identifier is the
                // first field of the only task — keyboard and AT users land
                // exactly where the workflow starts, with a visible ring.
                autoFocus
                readOnly={busy}
              />
            </div>
            <div className="field">
              <label htmlFor="password">{t('login.password')}</label>
              <div className="password-input-wrap">
                <input
                  id="password"
                  className="input"
                  type={showPassword ? 'text' : 'password'}
                  autoComplete="current-password"
                  enterKeyHint="go"
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  required
                  readOnly={busy}
                />
                <button
                  type="button"
                  className="password-toggle"
                  onClick={() => setShowPassword((prev) => !prev)}
                  aria-label={showPassword ? t('login.hideCharacters') : t('login.showCharacters')}
                  aria-pressed={showPassword}
                >
                  {showPassword ? t('login.hidePassword') : t('login.showPassword')}
                </button>
              </div>
            </div>
            <button
              className="btn primary login-submit"
              type="submit"
              aria-disabled={busy || undefined}
            >
              {busy ? t('common.loading') : t('login.submit')}
            </button>
          </form>
        </div>
        <p className="login-foot">{t('login.foot')}</p>
      </div>
    </main>
  );
}
