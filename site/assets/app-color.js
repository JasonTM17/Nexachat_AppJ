// Restore before CSS paints, including when the signed-in app is opened in a new window.
(() => {
  const key = 'nexa.appColor';
  const colors = new Set(['plum', 'indigo', 'blue', 'teal', 'green', 'amber', 'rose', 'slate']);
  const root = document.documentElement;
  const landing = root.hasAttribute?.('data-landing');
  const themeKey = landing ? 'nexa.homeTheme' : 'social.theme.v2';
  let theme = 'light';
  function applyTheme(value) {
    theme = value === 'dark' ? 'dark' : 'light';
    root.setAttribute('data-theme', theme);
    if (!landing) return;
    document.getElementById('home-theme')?.setAttribute('aria-pressed', String(theme === 'dark'));
    for (const source of document.querySelectorAll('.hero__social-preview source')) {
      source.media = theme === 'dark' ? 'all' : 'not all';
    }
  }
  try {
    applyTheme(localStorage.getItem(themeKey));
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
        applyTheme(theme === 'dark' ? 'light' : 'dark');
        try { localStorage.setItem(themeKey, theme); } catch { /* Tab only. */ }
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
    if (event.key === themeKey || event.key === null) applyTheme(event.newValue);
    if (event.key === key || event.key === null) apply(event.newValue);
  });
})();
