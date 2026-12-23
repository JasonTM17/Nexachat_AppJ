import { useId } from 'react';
import { useI18n } from '../i18n';
import { ThemeToggle } from './ThemeToggle';

const LANGUAGES = [
  { code: 'vi', name: 'Tiếng Việt' },
  { code: 'en', name: 'English' },
] as const;

export function AdminPreferences() {
  const { t, lang, setLang } = useI18n();
  const group = useId();

  return (
    <div className="admin-preferences">
      <fieldset className="language-picker">
        <legend>{t('lang.label')}</legend>
        {LANGUAGES.map(({ code, name }) => (
          <label key={code} lang={code} title={name}>
            <input
              type="radio"
              name={group}
              value={code}
              aria-label={name}
              checked={lang === code}
              onChange={() => setLang(code)}
            />
            <span aria-hidden="true">{code.toUpperCase()}</span>
          </label>
        ))}
      </fieldset>
      <ThemeToggle />
    </div>
  );
}
