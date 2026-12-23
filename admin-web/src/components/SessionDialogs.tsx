import { useId, useRef } from 'react';
import { createPortal } from 'react-dom';
import { useI18n } from '../i18n';
import { useModalLayer } from './ui';

/**
 * Inactivity warning shown ~60 seconds before the idle lock signs the
 * operator out. Escape / backdrop intentionally count as "stay signed in";
 * only the explicit buttons decide the session's fate.
 */
export function IdleWarningDialog({
  secondsLeft,
  onStay,
  onSignOut,
}: {
  secondsLeft: number;
  onStay: () => void;
  onSignOut: () => void;
}) {
  const { t } = useI18n();
  const dialogRef = useRef<HTMLDivElement>(null);
  const stayRef = useRef<HTMLButtonElement>(null);
  const titleId = useId();
  const descId = useId();
  useModalLayer(onStay, dialogRef, stayRef);
  return createPortal(
    <div className="dialog-backdrop">
      <div
        className="dialog"
        data-idle-warning="open"
        role="alertdialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={descId}
        tabIndex={-1}
        ref={dialogRef}
      >
        <h2 id={titleId}>{t('session.idle.title')}</h2>
        <p id={descId}>{t('session.idle.body', { seconds: secondsLeft })}</p>
        <div className="dialog-actions">
          <button type="button" className="btn ghost" onClick={onSignOut}>
            {t('session.idle.signOut')}
          </button>
          <button type="button" className="btn primary" ref={stayRef} onClick={onStay}>
            {t('session.idle.stay')}
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}
