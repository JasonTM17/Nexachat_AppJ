export const SUPPORTED_LANGUAGES = Object.freeze(['vi', 'en', 'ja', 'ko', 'zh', 'es']);

export const LAZY_LANGUAGES = new Set(['ja', 'ko', 'zh', 'es']);

export const LANGUAGE_LABELS = Object.freeze({
  vi: 'Tiếng Việt',
  en: 'English',
  ja: '日本語',
  ko: '한국어',
  zh: '简体中文',
  es: 'Español',
});

export const LOCALE_TAGS = Object.freeze({
  vi: 'vi-VN',
  en: 'en-US',
  ja: 'ja-JP',
  ko: 'ko-KR',
  zh: 'zh-CN',
  es: 'es-ES',
});

const LOADERS = {
  ja: () => import('./ja.js'),
  ko: () => import('./ko.js'),
  zh: () => import('./zh.js'),
  es: () => import('./es.js'),
};

const cache = new Map();
const inflight = new Map();

export function normalizeLanguage(raw, fallback = 'vi') {
  const value = String(raw ?? '').trim().toLowerCase();
  if (!value) return fallback;
  const primary = value.split(/[-_]/, 1)[0];
  return SUPPORTED_LANGUAGES.includes(primary) ? primary : fallback;
}

export function localeTag(lang) {
  return LOCALE_TAGS[normalizeLanguage(lang, 'vi')] || 'en-US';
}

export function getLoadedSocialLocale(lang) {
  const normalized = normalizeLanguage(lang, 'vi');
  return cache.get(normalized) || null;
}

export function loadSocialLocale(lang) {
  const normalized = normalizeLanguage(lang, 'vi');
  if (!LAZY_LANGUAGES.has(normalized)) return Promise.resolve(null);
  if (cache.has(normalized)) return Promise.resolve(cache.get(normalized));
  if (inflight.has(normalized)) return inflight.get(normalized);
  const promise = LOADERS[normalized]()
    .then((mod) => {
      const bundle = mod?.default || {};
      cache.set(normalized, bundle);
      return bundle;
    })
    .catch((err) => {
      inflight.delete(normalized);
      throw err;
    });
  inflight.set(normalized, promise);
  return promise;
}

/**
 * Resolves localized copy for a module namespace.
 * For built-in vi/en it returns the module's own table directly so object
 * identity and fallback behavior remain exact; for lazy locales (ja/ko/zh/es)
 * it merges the loaded namespace over the English fallback.
 */
export function resolveCopy(copyMap, lang, namespace) {
  const normalized = normalizeLanguage(lang, 'vi');
  if (normalized === 'vi' || normalized === 'en') {
    return copyMap[normalized] || copyMap.en || copyMap.vi;
  }
  const base = copyMap.en || copyMap.vi;
  const bundle = cache.get(normalized);
  const override = namespace && bundle ? bundle[namespace] : null;
  if (!override || typeof override !== 'object') return base;
  return { ...base, ...override };
}

export function resetSocialLocaleCacheForTest() {
  cache.clear();
  inflight.clear();
}
