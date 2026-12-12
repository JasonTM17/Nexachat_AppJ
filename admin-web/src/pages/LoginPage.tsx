import { useEffect, useState, type FormEvent } from 'react';
import { useSession } from '../auth';
import { useI18n } from '../i18n';
import { SESSION_EXPIRED_KEY } from '../api';
import { AdminPreferences } from '../components/AdminPreferences';
import { useApiErrorMessage } from '../components/ui';

export default function LoginPage() {
  const { t } = useI18n();
  const { signIn } = useSession();
  const formatError = useApiErrorMessage('login');
  const [identifier, setIdentifier] = useState('');
  const [password, setPassword] = useState('');
  const [showPassword, setShowPassword] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const [sessionExpired, setSessionExpired] = useState(() => Boolean(sessionStorage.getItem(SESSION_EXPIRED_KEY)));
  useEffect(() => {
    // Consume the flag on mount: it is shown once and never lingers into a
    // later visit or a fresh login.
    if (sessionStorage.getItem(SESSION_EXPIRED_KEY)) {
      sessionStorage.removeItem(SESSION_EXPIRED_KEY);
    }
  }, []);
  useEffect(() => {
    document.title = `${t('login.title')} · ${t('app.name')}`;
  }, [t]);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (busy) return;
    setSessionExpired(false);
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
    <div className="login-page">
      <div className="login-stage">
        <div className="login-stage-header">
          <div className="login-brand">
            {/* Brand mark: same squircle-N geometry as the product favicon.
                Decorative — the adjacent wordmark already names the product. */}
            <svg
              className="login-mark"
              viewBox="0 0 32 32"
              aria-hidden="true"
              focusable="false"
            >
              <rect width="32" height="32" rx="8" fill="#733F68" />
              <g transform="translate(6.08 6.08) scale(0.184)">
                <path
                  fill="#FFFCFF"
                  d="M24 20H36L64 60V20H80V84H66L40 47V72L24 84Z"
                />
              </g>
            </svg>
            <span className="login-wordmark">{t('app.name')}</span>
          </div>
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
    </div>
  );
}
