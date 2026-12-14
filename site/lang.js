const STORAGE_KEY = 'nexachat-lang';
const SOCIAL_STORAGE_KEY = 'social.language';
const LANGUAGES = new Set(['vi', 'en']);

export function languageFromHash(hash) {
  const match = /^#lang-(vi|en)$/.exec(String(hash || ''));
  return match ? match[1] : null;
}

export function preferredLanguage(stored, hasPane) {
  return LANGUAGES.has(stored) && hasPane(stored) ? stored : null;
}

function readStored() {
  try {
    const primary = localStorage.getItem(STORAGE_KEY);
    if (LANGUAGES.has(primary)) return primary;
    const shared = localStorage.getItem(SOCIAL_STORAGE_KEY);
    return LANGUAGES.has(shared) ? shared : null;
  } catch {
    return null;
  }
}

function store(language) {
  try {
    localStorage.setItem(STORAGE_KEY, language);
    localStorage.setItem(SOCIAL_STORAGE_KEY, language);
  } catch {
    // Storage can be unavailable in private browsing; the page still works.
  }
}

function paneFor(language) {
  return typeof document === 'undefined' ? null : document.getElementById('lang-' + language);
}

function applyDocumentLanguage(language) {
  if (typeof document === 'undefined' || !document.documentElement) return;
  const resolved = language === 'en' ? 'en' : 'vi';
  document.documentElement.dataset.lang = resolved;
  document.documentElement.lang = resolved;
  const nextTitle = resolved === 'en'
    ? document.documentElement.dataset?.titleEn
    : document.documentElement.dataset?.titleVi;
  if (nextTitle) {
    document.title = nextTitle;
  }
}

function resolveActiveLanguage() {
  const fromHash = languageFromHash(location.hash);
  if (fromHash) return fromHash;
  const hashId = location.hash ? location.hash.slice(1) : '';
  if (hashId) {
    const target = document.getElementById(hashId);
    if (target && paneFor('en')?.contains(target)) return 'en';
    if (target && paneFor('vi')?.contains(target)) return 'vi';
  }
  const stored = readStored();
  if (LANGUAGES.has(stored)) return stored;
  return 'vi';
}

if (typeof document !== 'undefined') {
  const fromHash = languageFromHash(location.hash);
  if (fromHash) {
    store(fromHash);
    applyDocumentLanguage(fromHash);
    if (typeof window !== 'undefined') {
      const resetTop = () => window.scrollTo?.(0, 0);
      window.requestAnimationFrame?.(resetTop);
      window.setTimeout?.(resetTop, 0);
      window.addEventListener?.('load', resetTop, { once: true });
    }
  } else {
    const stored = readStored();
    const preferred = preferredLanguage(stored, (language) => Boolean(paneFor(language)));
    const pane = preferred && paneFor(preferred);
    if (!location.hash && pane) {
      history.replaceState(null, '', '#lang-' + preferred);
      applyDocumentLanguage(preferred);
    } else {
      applyDocumentLanguage(resolveActiveLanguage());
    }
  }

  window.addEventListener('hashchange', () => {
    const next = resolveActiveLanguage();
    const isLangHash = Boolean(languageFromHash(location.hash));
    if (isLangHash) store(next);
    applyDocumentLanguage(next);
    if (isLangHash && typeof window !== 'undefined') {
      const resetTop = () => window.scrollTo?.(0, 0);
      window.requestAnimationFrame?.(resetTop);
      window.setTimeout?.(resetTop, 0);
    }
  });

  document.addEventListener('click', (event) => {
    const link = event.target?.closest?.('a[href$="#lang-vi"], a[href$="#lang-en"]');
    const href = link?.getAttribute?.('href') || '';
    const language = link && languageFromHash(href);
    if (language) {
      store(language);
      applyDocumentLanguage(language);
      if (link.classList?.contains?.('skip-link')) {
        const target = paneFor(language);
        target?.scrollIntoView?.();
        target?.focus?.();
        return;
      }
      if (href.startsWith('#lang-') && typeof history !== 'undefined' && history.replaceState) {
        event.preventDefault?.();
        history.replaceState(null, '', href);
      }
    }
  });
}
