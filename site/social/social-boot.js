// Pre-paint signed-in hint. Reads only the boolean "1" flag (never personal
// data) so a returning member's reload keeps the welcome shell hidden and the
// static workspace skeleton visible until social-app.js takes over.
(function () {
  try {
    if (window.localStorage && window.localStorage.getItem('social.signedInHint') === '1') {
      document.documentElement.setAttribute('data-signed-in-hint', '');
    }
  } catch (error) {
    // Storage unavailable: fall back to the default signed-out shell.
  }
})();
