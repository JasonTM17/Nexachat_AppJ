const STORAGE_KEY = 'nexachat-lang';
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
    return localStorage.getItem(STORAGE_KEY);
  } catch {
    return null;
  }
}

function store(language) {
  try {
    localStorage.setItem(STORAGE_KEY, language);
  } catch {
    // Storage can be unavailable in private browsing; the page still works.
  }
}

function paneFor(language) {
  return typeof document === 'undefined' ? null : document.getElementById('lang-' + language);
}

if (typeof document !== 'undefined') {
  const fromHash = languageFromHash(location.hash);
  if (fromHash) {
    store(fromHash);
  } else {
    const stored = preferredLanguage(readStored(), (language) => Boolean(paneFor(language)));
    const pane = stored && paneFor(stored);
    if (pane) {
      history.replaceState(null, '', '#lang-' + stored);
      pane.scrollIntoView();
    }
  }

  document.addEventListener('click', (event) => {
    const link = event.target?.closest?.('a[href$="#lang-vi"], a[href$="#lang-en"]');
    const language = link && languageFromHash(link.getAttribute('href'));
    if (language) store(language);
  });
}
