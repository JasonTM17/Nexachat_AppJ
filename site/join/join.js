(function () {
  'use strict';

  var TOKEN_PATTERN = /^[A-Za-z0-9_-]{43}$/;

  function validateToken(token) {
    if (typeof token !== 'string') {
      return false;
    }
    return TOKEN_PATTERN.test(token);
  }

  function extractToken(pathname, search, hash) {
    if (search && search.length > 0) {
      return null;
    }
    if (hash && hash.length > 0) {
      return null;
    }
    if (!pathname || typeof pathname !== 'string') {
      return null;
    }
    var prefix = '/join/';
    if (!pathname.startsWith(prefix)) {
      return null;
    }
    var token = pathname.substring(prefix.length);
    if (!validateToken(token)) {
      return null;
    }
    return token;
  }

  function init() {
    var validSection = document.getElementById('invite-valid');
    var invalidSection = document.getElementById('invite-invalid');
    var pendingSection = document.getElementById('invite-pending');
    var openBtn = document.getElementById('btn-open-app');
    var skip = document.getElementById('join-skip');
    var main = document.getElementById('main');

    if (skip && main) {
      skip.addEventListener('click', function (event) {
        // The invite URL must remain fragment-free, including after reload.
        event.preventDefault();
        main.focus();
      });
    }

    function syncJoinLangButtons(lang) {
      var resolved = lang === 'en' ? 'en' : 'vi';
      var buttons = (document.querySelectorAll && document.querySelectorAll('[data-join-lang]')) || [];
      for (var i = 0; i < buttons.length; i += 1) {
        var btn = buttons[i];
        btn.setAttribute('aria-pressed', btn.getAttribute('data-join-lang') === resolved ? 'true' : 'false');
      }
    }
    var initialJoinLang = (document.documentElement && ((document.documentElement.dataset && document.documentElement.dataset.lang) || document.documentElement.lang)) || 'vi';
    syncJoinLangButtons(initialJoinLang);
    var langButtons = (document.querySelectorAll && document.querySelectorAll('[data-join-lang]')) || [];
    for (var j = 0; j < langButtons.length; j += 1) {
      langButtons[j].addEventListener('click', function () {
        var next = this.getAttribute('data-join-lang') === 'en' ? 'en' : 'vi';
        document.documentElement.dataset.lang = next;
        document.documentElement.lang = next;
        var nextTitle = next === 'en'
          ? document.documentElement.dataset.titleEn
          : document.documentElement.dataset.titleVi;
        if (nextTitle) document.title = nextTitle;
        try {
          localStorage.setItem('nexachat-lang', next);
          localStorage.setItem('social.language', next);
        } catch {
          // Ignore storage restrictions in private browsing.
        }
        syncJoinLangButtons(next);
      });
    }

    // The pending state is the default markup so first paint is never blank;
    // whichever outcome resolves replaces it.
    if (pendingSection) {
      pendingSection.setAttribute('hidden', '');
    }

    var token = extractToken(
      window.location.pathname,
      window.location.search,
      window.location.hash
    );

    if (token) {
      openBtn.setAttribute('href', 'nexachat://join/' + token);
      openBtn.setAttribute('rel', 'noreferrer');
      validSection.removeAttribute('hidden');

      // The custom scheme has no handler on devices without the app. If the
      // page is still visible a moment after the click, tell the user the
      // app did not open instead of failing silently.
      var fallbackTimer = 0;
      openBtn.addEventListener('click', function () {
        var fallback = document.getElementById('app-fallback');
        if (!fallback || !fallback.hasAttribute('hidden')) return;
        if (fallbackTimer) clearTimeout(fallbackTimer);
        fallbackTimer = setTimeout(function () {
          fallbackTimer = 0;
          if (!document.hidden && document.visibilityState === 'visible') {
            fallback.removeAttribute('hidden');
            var active = document.activeElement;
            var onTrigger = !active || active === openBtn || active === document.body ||
              active === document.documentElement;
            // Do not pull focus away if the visitor already tabbed to another control.
            if (onTrigger && typeof fallback.focus === 'function') fallback.focus();
          }
        }, 2500);
      });
    } else {
      invalidSection.removeAttribute('hidden');
    }
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }
})();
