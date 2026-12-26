'use strict';

(function () {
  const SUPPORTED = new Set(['vi', 'en', 'ja', 'ko', 'zh', 'es']);
  function norm(value) {
    const raw = String(value || '').trim().toLowerCase().split(/[-_]/, 1)[0];
    return SUPPORTED.has(raw) ? raw : null;
  }
  const search = window.location?.search || '';
  const themeFromQuery = /[?&]theme=(light|dark)(?:&|$)/i.exec(search)?.[1]?.toLowerCase() || null;
  if (themeFromQuery) {
    document.documentElement.dataset.theme = themeFromQuery;
  }
  const languageFromQuery = norm(/[?&]lang=([a-z]{2}(?:-[a-z0-9]+)?)(?:&|$)/i.exec(search)?.[1]);
  const language = languageFromQuery || norm(navigator?.language) || 'en';
  document.documentElement.lang = language;
})();
