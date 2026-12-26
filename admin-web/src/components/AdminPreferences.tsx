import { useId } from 'react';
import { useI18n } from '../i18n';
import { ThemeToggle } from './ThemeToggle';

const LANGUAGES = [
  { code: 'vi', label: 'VI', name: 'Tiếng Việt' },
  { code: 'en', label: 'EN', name: 'English' },
  { code: 'ja', label: '日本語', name: '日本語' },
  { code: 'ko', label: '한국어', name: '한국어' },
  { code: 'zh', label: '中文', name: '简体中文' },
  { code: 'es', label: 'ES', name: 'Español' },
] as const;

export function AdminPreferences() {
  const { t, lang, setLang, errorLang } = useI18n();
  const group = useId();

  return (
    <div className="admin-preferences">
      <fieldset className="language-picker">
        <legend>{t('lang.label')}</legend>
        {LANGUAGES.map(({ code, label, name }) => (
          <label key={code} lang={code} title={name}>
            <input
              type="radio"
              name={group}
              value={code}
              aria-label={name}
              checked={lang === code}
              onChange={() => setLang(code)}
            />
            <span aria-hidden="true">{label}</span>
          </label>
        ))}
      </fieldset>
      <ThemeToggle />
      {errorLang ? (
        <p className="form-error language-error" role="alert">
          {t('lang.loadFailed')}
        </p>
      ) : null}
    </div>
  );
}
