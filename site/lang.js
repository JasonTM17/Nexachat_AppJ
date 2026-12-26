const STORAGE_KEY = 'nexachat-lang';
const SOCIAL_STORAGE_KEY = 'social.language';
const LANGUAGES = new Set(['vi', 'en']);
const APP_ONLY_LANGUAGES = new Set(['ja', 'ko', 'zh', 'es']);

export function languageFromHash(hash) {
  const match = /^#lang-(vi|en)$/.exec(String(hash || ''));
  return match ? match[1] : null;
}

export function preferredLanguage(stored, hasPane) {
  if (LANGUAGES.has(stored) && hasPane(stored)) return stored;
  const primary = String(stored || '').trim().toLowerCase().split(/[-_]/, 1)[0];
  if (APP_ONLY_LANGUAGES.has(primary) && hasPane('en')) return 'en';
  return null;
}

function readStored() {
  try {
    const primary = localStorage.getItem(STORAGE_KEY);
    if (LANGUAGES.has(primary)) return primary;
    const shared = localStorage.getItem(SOCIAL_STORAGE_KEY);
    if (LANGUAGES.has(shared)) return shared;
    const sharedBase = String(shared || '').trim().toLowerCase().split(/[-_]/, 1)[0];
    return APP_ONLY_LANGUAGES.has(sharedBase) ? 'en' : null;
  } catch {
    return null;
  }
}

function store(language) {
  try {
    localStorage.setItem(STORAGE_KEY, language);
    const shared = localStorage.getItem(SOCIAL_STORAGE_KEY);
    const sharedBase = String(shared || '').trim().toLowerCase().split(/[-_]/, 1)[0];
    // Preserve non-VI/EN app language selections (ja, ko, zh, es) when the
    // public site falls back to English automatically.
    if (language === 'en' && APP_ONLY_LANGUAGES.has(sharedBase)) return;
    localStorage.setItem(SOCIAL_STORAGE_KEY, language);
  } catch {
    // Storage can be unavailable in private browsing; the page still works.
  }
}

function paneFor(language) {
  return typeof document === 'undefined' ? null : document.getElementById('lang-' + language);
}

// Action labels match social-app.js so both theme toggles announce what the
// next press does while aria-pressed exposes the current dark state.
export function themeToggleLabel(language, dark) {
  if (language === 'en') return dark ? 'Switch to light theme' : 'Switch to dark theme';
  return dark ? 'Chuyển sang giao diện sáng' : 'Chuyển sang giao diện tối';
}

function isLandingPage() {
  return document.documentElement.hasAttribute?.('data-landing');
}

// Keep real section anchors, query parameters and any existing history state.
function clearLandingFragment() {
  const url = new URL(location.href);
  url.hash = '';
  history.replaceState(history.state, '', url.href);
}

// The inactive landing pane keeps its hero image in data-src so it does not
// download until that language is actually shown. Vietnamese stays a static
// src in the HTML for the no-JS and no-lang.js fallback.
function hydrateHeroImage(language) {
  const pane = paneFor(language);
  if (!pane || typeof pane.querySelectorAll !== 'function') return;
  const images = pane.querySelectorAll('img[data-src]');
  if (!images.length) return;
  // Match the theme source before setting src so a dark-mode visitor fetches
  // only the dark variant, not the light one first.
  const dark = document.documentElement.dataset?.theme === 'dark';
  for (const source of pane.querySelectorAll('.hero__social-preview source')) {
    const srcset = source.getAttribute?.('data-srcset');
    if (srcset) {
      source.setAttribute('srcset', srcset);
      source.removeAttribute('data-srcset');
    }
    source.media = dark ? 'all' : 'not all';
  }
  for (const img of images) {
    const src = img.getAttribute('data-src');
    if (!src) continue;
    const srcset = img.getAttribute('data-srcset');
    if (srcset) {
      img.setAttribute('srcset', srcset);
      img.removeAttribute('data-srcset');
    }
    img.setAttribute('src', src);
    img.removeAttribute('data-src');
  }
}

function applyDocumentLanguage(language) {
  if (typeof document === 'undefined' || !document.documentElement) return;
  const resolved = language === 'en' ? 'en' : 'vi';
  document.documentElement.dataset.lang = resolved;
  document.documentElement.lang = resolved;
  try {
    if (typeof window !== 'undefined') window.nexachatDesktop?.setLanguage?.(resolved);
  } catch { /* Desktop bridge is optional. */ }
  for (const link of document.querySelectorAll?.('.language-switch a[href^="#lang-"]') || []) {
    if (languageFromHash(link.getAttribute?.('href')) === resolved) link.setAttribute('aria-current', 'true');
    else link.removeAttribute('aria-current');
  }
  // Join and other fragment-free pages switch language in place with buttons;
  // the URL (and any invite token path) is never rewritten.
  for (const button of document.querySelectorAll?.('[data-lang-switch]') || []) {
    button.setAttribute?.('aria-pressed', String(button.getAttribute?.('data-lang-switch') === resolved));
  }
  if (isLandingPage()) {
    hydrateHeroImage(resolved);
    const toggle = document.getElementById('home-theme');
    if (toggle) {
      const dark = document.documentElement.dataset?.theme === 'dark';
      const label = themeToggleLabel(resolved, dark);
      toggle.title = label;
      toggle.setAttribute('aria-label', label);
      toggle.setAttribute('aria-pressed', String(dark));
    }
    for (const link of document.querySelectorAll('.home-lang')) {
      if (link.lang === resolved) link.setAttribute('aria-current', 'true');
      else link.removeAttribute('aria-current');
    }
    if (languageFromHash(location.hash)) clearLandingFragment();
  }
  const nextTitle = resolved === 'en'
    ? document.documentElement.dataset?.titleEn
    : document.documentElement.dataset?.titleVi;
  if (nextTitle) {
    document.title = nextTitle;
  }
}

// A fragment inside the pane that was hidden before the language applied could
// not be reached by the browser's own scroll; jump once the pane is shown.
function scrollToPaneFragment(language) {
  if (!location.hash) return;
  const pane = paneFor(language);
  const target = document.getElementById(location.hash.slice(1));
  if (pane && target && (typeof pane.contains !== 'function' || pane.contains(target))) {
    target.scrollIntoView?.();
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
      // Apply through data-lang without writing #lang-* to the URL: replacing
      // the hash here makes Chrome scroll past the header and focus the pane.
      applyDocumentLanguage(preferred);
    } else {
      const before = document.documentElement.dataset?.lang || 'vi';
      const active = resolveActiveLanguage();
      applyDocumentLanguage(active);
      // First visit to a section in the pane that was still hidden at parse
      // time: the browser tried to scroll before that pane was shown, so jump
      // once it is visible. When the pane was already active, the browser's
      // native fragment scroll already reached the target.
      if (active !== before) scrollToPaneFragment(active);
    }
  }

  window.addEventListener('hashchange', () => {
    const previous = document.documentElement.dataset?.lang;
    const next = resolveActiveLanguage();
    const isLangHash = Boolean(languageFromHash(location.hash));
    if (isLangHash) store(next);
    applyDocumentLanguage(next);
    if (isLangHash && typeof window !== 'undefined') {
      const resetTop = () => window.scrollTo?.(0, 0);
      window.requestAnimationFrame?.(resetTop);
      window.setTimeout?.(resetTop, 0);
      return;
    }
    // A fragment inside the pane that was hidden before the hash change could
    // not be reached by the browser's own scroll; jump once the pane is shown.
    if (previous !== next && location.hash) {
      scrollToPaneFragment(next);
    }
  });

  window.addEventListener('storage', (event) => {
    if (!event || (event.key !== STORAGE_KEY && event.key !== SOCIAL_STORAGE_KEY && event.key !== null)) return;
    const hashLanguage = languageFromHash(location.hash);
    if (!hashLanguage && location.hash) {
      // A section deep link keeps that section's pane even when another tab changes the preference.
      applyDocumentLanguage(resolveActiveLanguage());
      return;
    }
    const stored = readStored();
    const next = LANGUAGES.has(stored) ? stored : 'vi';
    applyDocumentLanguage(next);
    if (!isLandingPage() && hashLanguage && hashLanguage !== next
        && typeof history !== 'undefined' && history.replaceState) {
      history.replaceState(history.state, '', '#lang-' + next);
    }
  });

  document.addEventListener('click', (event) => {
    if (event.defaultPrevented || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    const switchButton = event.target?.closest?.('[data-lang-switch]');
    if (switchButton) {
      const language = switchButton.getAttribute?.('data-lang-switch');
      if (LANGUAGES.has(language)) {
        store(language);
        applyDocumentLanguage(language);
        // Keep location.hash/search untouched: the invite page rejects any URL
        // fragment or query, and reloads must stay on the same invite token.
      }
      return;
    }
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
        if (!isLandingPage()) {
          history.replaceState(history.state, '', href);
        } else if (location.hash) {
          // Keep unrelated anchors. A section in the other pane would override
          // the new language on reload.
          const target = document.getElementById(location.hash.slice(1));
          const previousPane = paneFor(language === 'vi' ? 'en' : 'vi');
          if (target && previousPane?.contains(target)) clearLandingFragment();
        }
      }
    }
  });
}
