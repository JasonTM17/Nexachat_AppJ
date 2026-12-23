import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { createPortal } from 'react-dom';
import {
  api,
  EVIDENCE_PURPOSES,
  safetyEvidencePath,
  type EvidencePurpose,
  type ReportEvidence,
} from '../api';
import { useI18n, type StringKey } from '../i18n';
import { fmtTime, useApiErrorMessage, useModalLayer } from './ui';

const MAX_REASON = 500;

/**
 * ADMIN-only, reason- and purpose-gated disclosure of reported message
 * evidence. Nothing is fetched until the operator submits the form, and the
 * returned plaintext lives only in component state: closing the dialog,
 * hiding the tab, or reaching `expiresAt` clears it.
 */
export function EvidenceDialog({
  reportId,
  onClose,
}: {
  reportId: string;
  onClose: () => void;
}) {
  const { t } = useI18n();
  const purposeLabel = (value: string): string => {
    const key = `evidence.purpose.${value}` as StringKey;
    const label = t(key);
    return label === key ? value : label;
  };
  const formatError = useApiErrorMessage();
  const dialogRef = useRef<HTMLDivElement>(null);
  const purposeRef = useRef<HTMLSelectElement>(null);
  const reasonRef = useRef<HTMLTextAreaElement>(null);
  const busyRef = useRef(false);
  const [purpose, setPurpose] = useState<EvidencePurpose | ''>('');
  const [reason, setReason] = useState('');
  const [purposeError, setPurposeError] = useState(false);
  const [reasonError, setReasonError] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [evidence, setEvidence] = useState<ReportEvidence | null>(null);
  busyRef.current = busy;
  const titleId = useId();
  const purposeId = useId();
  const reasonId = useId();

  useModalLayer(
    () => {
      if (!busyRef.current) onClose();
    },
    dialogRef,
    evidence ? undefined : purposeRef,
  );

  useEffect(() => {
    if (!evidence) return;
    const clear = () => setEvidence(null);
    const onVisibility = () => {
      if (document.visibilityState !== 'visible') clear();
    };
    document.addEventListener('visibilitychange', onVisibility);
    window.addEventListener('pagehide', clear);
    const expiresMs = Date.parse(evidence.expiresAt);
    const timer = Number.isFinite(expiresMs)
      ? window.setTimeout(clear, Math.max(0, Math.min(expiresMs - Date.now(), 5 * 60_000)))
      : null;
    return () => {
      document.removeEventListener('visibilitychange', onVisibility);
      window.removeEventListener('pagehide', clear);
      if (timer !== null) window.clearTimeout(timer);
    };
  }, [evidence]);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (busyRef.current) return;
    const cleanPurpose = purpose;
    const cleanReason = reason.trim();
    setPurposeError(!cleanPurpose);
    setReasonError(!cleanReason);
    if (!cleanPurpose) {
      purposeRef.current?.focus();
      return;
    }
    if (!cleanReason) {
      reasonRef.current?.focus();
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const res = await api<ReportEvidence>(safetyEvidencePath(reportId), {
        method: 'POST',
        body: { purpose: cleanPurpose, reason: cleanReason },
        noStore: true,
      });
      if (document.visibilityState !== 'visible') {
        onClose();
        return;
      }
      setEvidence(res);
    } catch (err) {
      setError(err);
    } finally {
      setBusy(false);
    }
  };

  return createPortal(
    <div className="dialog-backdrop">
      <div
        className="dialog"
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-busy={busy || undefined}
        tabIndex={-1}
        ref={dialogRef}
      >
        <h2 id={titleId}>{t('evidence.title')}</h2>
        {evidence ? (
          <>
            <div className="form-error" role="alert">
              {t('evidence.warning')}
            </div>
            <dl className="evidence-meta">
              <div>
                <dt>{t('evidence.purpose')}</dt>
                <dd>{purposeLabel(evidence.purpose)}</dd>
              </div>
              <div>
                <dt>{t('evidence.expiresAt')}</dt>
                <dd>{fmtTime(evidence.expiresAt)}</dd>
              </div>
            </dl>
            <pre className="snippet evidence-content" dir="auto">{evidence.content}</pre>
            <div className="dialog-actions">
              <button type="button" className="btn primary" onClick={onClose}>
                {t('common.close')}
              </button>
            </div>
          </>
        ) : (
          <form noValidate onSubmit={(e) => void submit(e)}>
            <p className="muted meta-copy">{t('evidence.notice')}</p>
            <div className="field">
              <label htmlFor={purposeId}>{t('evidence.purpose')} *</label>
              <select
                id={purposeId}
                className="select"
                ref={purposeRef}
                value={purpose}
                disabled={busy}
                required
                aria-invalid={purposeError || undefined}
                onChange={(e) => {
                  setPurpose(e.target.value as EvidencePurpose | '');
                  if (purposeError) setPurposeError(false);
                }}
              >
                <option value="">{t('evidence.purpose.placeholder')}</option>
                {EVIDENCE_PURPOSES.map((value) => (
                  <option key={value} value={value}>{purposeLabel(value)}</option>
                ))}
              </select>
              {purposeError && (
                <div className="form-error" role="alert">{t('evidence.purpose.required')}</div>
              )}
            </div>
            <div className="field">
              <label htmlFor={reasonId}>{t('common.reason')} *</label>
              <textarea
                id={reasonId}
                className="textarea"
                rows={2}
                ref={reasonRef}
                maxLength={MAX_REASON}
                required
                disabled={busy}
                value={reason}
                aria-invalid={reasonError || undefined}
                onChange={(e) => {
                  setReason(e.target.value);
                  if (reasonError) setReasonError(false);
                }}
              />
              {reasonError && (
                <div className="form-error" role="alert">{t('common.reason.required')}</div>
              )}
            </div>
            {error !== null && (
              <div className="form-error" role="alert">{formatError(error)}</div>
            )}
            <div className="dialog-actions">
              <button type="button" className="btn ghost" onClick={onClose} disabled={busy}>
                {t('common.cancel')}
              </button>
              <button type="submit" className="btn danger" disabled={busy} aria-busy={busy || undefined}>
                {t('evidence.action')}
              </button>
            </div>
          </form>
        )}
      </div>
    </div>,
    document.body,
  );
}

