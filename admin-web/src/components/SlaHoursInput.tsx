import { useEffect, useId, useState } from 'react';
import { useI18n } from '../i18n';

function isValidSla(raw: string): boolean {
  if (raw === '') return true;
  if (!/^\d{1,4}$/.test(raw)) return false;
  const n = Number(raw);
  return n >= 1 && n <= 720;
}

export function SlaHoursInput({
  value,
  onCommit,
}: {
  value: string;
  onCommit: (next: string) => void;
}) {
  const { t } = useI18n();
  const errorId = useId();
  const hintId = useId();
  const [draft, setDraft] = useState(value);

  useEffect(() => {
    setDraft(value);
  }, [value]);

  const trimmed = draft.trim();
  const invalid = trimmed !== '' && !isValidSla(trimmed);
  // While an invalid draft is being typed the previously committed filter is
  // still what the URL/query applies: say so explicitly instead of leaving the
  // field and the results silently out of sync. Leaving the field restores the
  // applied value so display and query agree again.
  const pendingHint = invalid && value !== '';

  return (
    <label className="filter-field">
      <span>{t('reports.filter.slaHours')}</span>
      <input
        className="input"
        style={{ width: 96 }}
        type="number"
        min={1}
        max={720}
        placeholder="24"
        aria-label={t('reports.filter.slaHours')}
        aria-invalid={invalid || undefined}
        aria-describedby={invalid
          ? (pendingHint ? `${errorId} ${hintId}` : errorId)
          : undefined}
        value={draft}
        onChange={(e) => {
          const next = e.target.value;
          setDraft(next);
          const nextTrimmed = next.trim();
          if (nextTrimmed === '' || isValidSla(nextTrimmed)) {
            onCommit(nextTrimmed);
          }
        }}
        onBlur={() => {
          if (invalid) setDraft(value);
        }}
        onKeyDown={(e) => {
          if (e.key === 'Escape' && invalid) {
            e.preventDefault();
            setDraft(value);
          }
        }}
      />
      {invalid && (
        <span id={errorId} className="form-error filter-field-hint" role="alert">
          {t('reports.filter.slaHoursInvalid')}
        </span>
      )}
      {pendingHint && (
        <span id={hintId} className="filter-field-hint">
          {t('reports.filter.slaHoursPending', { hours: value })}
        </span>
      )}
    </label>
  );
}
