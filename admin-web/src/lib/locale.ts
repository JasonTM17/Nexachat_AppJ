// Shared display-locale holder: the i18n provider writes here and pure
// formatters (fmtTime) read from here, avoiding an i18n <-> ui cycle.
const LOCALE_TAGS: Record<string, string> = {
  en: 'en-US',
  vi: 'vi-VN',
  ja: 'ja-JP',
  ko: 'ko-KR',
  zh: 'zh-CN',
  es: 'es-ES',
};

let locale = 'en-US';

export function setTimeLang(lang: string) {
  locale = LOCALE_TAGS[lang] || 'en-US';
}

export function timeLocale(): string {
  return locale;
}
