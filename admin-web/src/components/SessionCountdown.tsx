import { useEffect, useState } from 'react';
import { useSession } from '../auth';
import { tokenStore } from '../api';
import { useI18n } from '../i18n';
import { formatSessionRemaining, resolveSessionExpiresAt } from '../lib/jwt';

/**
 * Compact remaining-time indicator for the header's access token. Hidden when
 * the access token is not a decodable JWT and `/me` did not provide a
 * deadline. Reaching zero does not sign the operator out: the API layer
 * rotates the token on the next 401, and the chip hides until the refreshed
 * token gives it a new countdown. It keeps its own 1s clock so ticking never
 * re-renders the whole page tree.
 */
export function SessionCountdown() {
  const { t } = useI18n();
  const { me } = useSession();
  const [now, setNow] = useState(() => Date.now());

  useEffect(() => {
    const id = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(id);
  }, []);

  const expiresAt = me ? resolveSessionExpiresAt(tokenStore.access, me.expiresAt) : null;
  if (!me || expiresAt === null) return null;
  const remaining = expiresAt - now;
  if (remaining <= 0) return null;
  const time = formatSessionRemaining(remaining);
  const label = t('session.remaining', { time });
  // Under five minutes the chip switches to the warning tone so the operator
  // notices the upcoming rotation point.
  const className = `chip session-timer${remaining <= 5 * 60_000 ? ' is-soon' : ''}`;
  return (
    <span className={className} role="timer" aria-label={label} title={label}>
      <span className="session-timer-label" aria-hidden="true">{t('session.label')}</span>
      <span aria-hidden="true">{time}</span>
    </span>
  );
}
