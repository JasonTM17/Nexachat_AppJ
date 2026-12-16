// Restore before CSS paints, including when the signed-in app is opened in a new window.
(() => {
  const key = 'nexa.appColor';
  const colors = new Set(['plum', 'indigo', 'blue', 'teal', 'green', 'amber', 'rose', 'slate']);
  const root = document.documentElement;
  function applyTheme(value) {
    root.setAttribute('data-theme', value === 'dark' ? 'dark' : 'light');
  }
  try {
    applyTheme(localStorage.getItem('social.theme'));
  } catch { applyTheme('light'); }
  let selected = 'plum';
  function apply(value) {
    selected = colors.has(value) ? value : 'plum';
    if (selected === 'plum') root.removeAttribute('data-app-color');
    else root.setAttribute('data-app-color', selected);
    const radio = document.querySelector('#app-colors input[value="' + selected + '"]');
    if (radio) radio.checked = true;
  }
  try {
    apply(localStorage.getItem(key));
  } catch { /* Private browsing can deny storage. Keep the default. */ }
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
