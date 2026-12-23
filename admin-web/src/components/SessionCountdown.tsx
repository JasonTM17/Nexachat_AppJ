import { useEffect, useState } from 'react';
import { useSession } from '../auth';
import { tokenStore } from '../api';
import { useI18n } from '../i18n';
import { formatSessionRemaining, resolveSessionExpiresAt } from '../lib/jwt';

/**
 * Compact remaining-session indicator for the header. Hidden when the access
 * token is not a decodable JWT and `/me` did not provide a deadline. It keeps
 * its own 1s clock so ticking never re-renders the whole page tree.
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
  const remaining = Math.max(0, expiresAt - now);
  const time = formatSessionRemaining(remaining);
  const label = t('session.remaining', { time });
  // Under five minutes the chip switches to the warning tone so the operator
  // notices before the clean expiry sign-out.
  const className = `chip session-timer${remaining <= 5 * 60_000 ? ' is-soon' : ''}`;
  return (
    <span className={className} role="timer" aria-label={label} title={label}>
      <span className="session-timer-label" aria-hidden="true">{t('session.label')}</span>
      <span aria-hidden="true">{time}</span>
    </span>
  );
}
