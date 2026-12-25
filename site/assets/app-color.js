// Restore before CSS paints, including when the signed-in app is opened in a new window.
(() => {
  const key = 'nexa.appColor';
  const colors = new Set(['plum', 'indigo', 'blue', 'teal', 'green', 'amber', 'rose', 'slate']);
  const root = document.documentElement;
  const landing = root.hasAttribute?.('data-landing');
  if (landing) root.setAttribute('data-theme-toggle', '');
  if ((landing || root.hasAttribute?.('data-title-vi')) && typeof location !== 'undefined') {
    const hash = String(location.hash || '');
    const match = /^#lang-(vi|en)$/.exec(hash);
    // Landing section anchors carry the pane suffix (#features-en); hint that
    // pane before first paint so a shared deep link can scroll on first visit.
    const sectionMatch = match ? null : /^#.+-(en|vi)$/.exec(hash);
    let initialLang = match ? match[1] : (sectionMatch ? sectionMatch[1] : null);
    if (!initialLang && !hash) {
      try {
        const primary = localStorage.getItem('nexachat-lang');
        if (primary === 'vi' || primary === 'en') initialLang = primary;
        else {
          const shared = localStorage.getItem('social.language');
          if (shared === 'vi' || shared === 'en') initialLang = shared;
        }
      } catch { /* Storage can be unavailable in privacy mode. */ }
    }
    if (initialLang) {
      if (root.dataset) root.dataset.lang = initialLang;
      else root.setAttribute('data-lang', initialLang);
      root.lang = initialLang;
    }
  }
  // One canonical theme key is shared by the landing and Social pages; the old
  // landing-only key is still read and migrated so existing choices survive.
  const themeKey = 'social.theme.v2';
  const legacyThemeKey = 'nexa.homeTheme';
  let theme = 'light';
  function storedTheme() {
    try {
      const canonical = localStorage.getItem(themeKey);
      if (canonical === 'dark' || canonical === 'light') return canonical;
      const legacy = localStorage.getItem(legacyThemeKey);
      if (legacy === 'dark' || legacy === 'light') {
        try { localStorage.setItem(themeKey, legacy); } catch { /* Read-only storage still restores. */ }
        return legacy;
      }
    } catch { /* Storage can be unavailable in privacy mode. */ }
    return null;
  }
  function systemTheme() {
    try {
      if (typeof matchMedia === 'function' && matchMedia('(prefers-color-scheme: dark)')?.matches) return 'dark';
    } catch { /* Unsupported media query. */ }
    return 'light';
  }
  function resolvedTheme() {
    return storedTheme() || systemTheme();
  }
  function reportTheme(explicitTheme) {
    try {
      if (typeof window !== 'undefined') window.nexachatDesktop?.setTheme?.(explicitTheme || storedTheme() || 'system');
    } catch { /* Desktop bridge is optional. */ }
  }
  // Action labels match social-app.js and lang.js: the accessible name says
  // what pressing the button does, while aria-pressed carries the dark state.
  function themeToggleLabel(dark) {
    const english = (root.dataset?.lang || root.lang) === 'en';
    if (english) return dark ? 'Switch to light theme' : 'Switch to dark theme';
    return dark ? 'Chuyển sang giao diện sáng' : 'Chuyển sang giao diện tối';
  }
  function applyTheme(value, explicitTheme) {
    theme = value === 'dark' ? 'dark' : 'light';
    root.setAttribute('data-theme', theme);
    if (landing) {
      const toggle = document.getElementById('home-theme');
      if (toggle) {
        const label = themeToggleLabel(theme === 'dark');
        toggle.setAttribute('aria-pressed', String(theme === 'dark'));
        toggle.setAttribute('aria-label', label);
        toggle.setAttribute('title', label);
      }
      for (const source of document.querySelectorAll('.hero__social-preview source')) {
        source.media = theme === 'dark' ? 'all' : 'not all';
      }
    }
    reportTheme(explicitTheme);
  }
  try {
    applyTheme(resolvedTheme());
  } catch { applyTheme('light'); }
  const defaultColor = 'plum';
  let selected = defaultColor;
  function apply(value) {
    selected = colors.has(value) ? value : defaultColor;
    if (selected === 'plum') root.removeAttribute('data-app-color');
    else root.setAttribute('data-app-color', selected);
    const radio = document.querySelector('#app-colors input[value="' + selected + '"]');
    if (radio) radio.checked = true;
    const chrome = document.querySelector('meta[name="theme-color"]');
    if (chrome && document.readyState !== 'loading') {
      const fill = window.getComputedStyle(root).getPropertyValue('--fill').trim();
      chrome.content = fill || '#733f68';
    }
  }
  try {
    apply(localStorage.getItem(key));
  } catch { apply(defaultColor); }
  document.addEventListener('DOMContentLoaded', () => {
    if (landing) {
      applyTheme(theme);
      const toggle = document.getElementById('home-theme');
      toggle.hidden = false;
      toggle.addEventListener('click', () => {
        const next = theme === 'dark' ? 'light' : 'dark';
        try { localStorage.setItem(themeKey, next); } catch { /* Tab only. */ }
        applyTheme(next, next);
      });
    }
    apply(selected);
    document.getElementById('app-colors')?.addEventListener('change', (event) => {
      if (event.target.name !== 'app-color' || !event.target.checked) return;
      apply(event.target.value);
      try { localStorage.setItem(key, selected); } catch { /* Still works for this page. */ }
    });
  });
  window.addEventListener('storage', (event) => {
    if (event.key === themeKey || event.key === legacyThemeKey || event.key === null) {
      applyTheme(resolvedTheme());
    }
    if (event.key === key || event.key === null) apply(event.newValue);
  });
  try {
    if (typeof matchMedia === 'function') {
      matchMedia('(prefers-color-scheme: dark)')?.addEventListener?.('change', () => {
        if (!storedTheme()) applyTheme(systemTheme());
      });
    }
  } catch { /* Live OS theme updates are optional. */ }
})();
