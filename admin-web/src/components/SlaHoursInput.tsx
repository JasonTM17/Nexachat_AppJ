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
  const [draft, setDraft] = useState(value);

  useEffect(() => {
    setDraft(value);
  }, [value]);

  const trimmed = draft.trim();
  const invalid = trimmed !== '' && !isValidSla(trimmed);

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
        aria-describedby={invalid ? errorId : undefined}
        value={draft}
        onChange={(e) => {
          const next = e.target.value;
          setDraft(next);
          const nextTrimmed = next.trim();
          if (nextTrimmed === '' || isValidSla(nextTrimmed)) {
            onCommit(nextTrimmed);
          }
        }}
      />
      {invalid && (
        <span id={errorId} className="form-error filter-field-hint" role="alert">
          {t('reports.filter.slaHoursInvalid')}
        </span>
      )}
    </label>
  );
}
