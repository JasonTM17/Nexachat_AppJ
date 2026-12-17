// Restore before CSS paints, including when the signed-in app is opened in a new window.
(() => {
  const key = 'nexa.appColor';
  const colors = new Set(['plum', 'indigo', 'blue', 'teal', 'green', 'amber', 'rose', 'slate']);
  const root = document.documentElement;
  function applyTheme(value) {
    root.setAttribute('data-theme', !root.hasAttribute?.('data-landing') && value === 'dark' ? 'dark' : 'light');
  }
  try {
    applyTheme(localStorage.getItem('social.theme'));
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
    apply(selected);
    document.getElementById('app-colors')?.addEventListener('change', (event) => {
      if (event.target.name !== 'app-color' || !event.target.checked) return;
      apply(event.target.value);
      try { localStorage.setItem(key, selected); } catch { /* Still works for this page. */ }
    });
  });
  window.addEventListener('storage', (event) => {
    if (event.key === 'social.theme' || event.key === null) applyTheme(event.newValue);
    if (event.key === key || event.key === null) apply(event.newValue);
  });
})();
