'use strict';

(function () {
  const search = window.location?.search || '';
  const themeFromQuery = /[?&]theme=(light|dark)(?:&|$)/i.exec(search)?.[1]?.toLowerCase() || null;
  if (themeFromQuery) {
    document.documentElement.dataset.theme = themeFromQuery;
  }
  const languageFromQuery = /[?&]lang=(vi|en)(?:&|$)/i.exec(search)?.[1]?.toLowerCase() || null;
  const language = languageFromQuery
    || (String(navigator?.language || '').toLowerCase().split('-')[0] === 'vi' ? 'vi' : 'en');
  document.documentElement.lang = language;
})();
