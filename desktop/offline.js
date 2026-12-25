const copy = {
  vi: {
    heading: 'Chưa thể kết nối với NexaChat',
    instruction: 'Kiểm tra kết nối mạng rồi chọn Thử lại.',
    crashHeading: 'Phiên NexaChat vừa gặp sự cố',
    crashInstruction: 'Ứng dụng đã dừng đột ngột. Chọn Thử lại để mở lại.',
    action: 'Thử lại',
    retrying: 'Đang thử kết nối lại…',
    stillOffline: 'Vẫn chưa kết nối được. Kiểm tra mạng rồi thử lại.',
    retrySlow: 'Kết nối lại đang mất nhiều thời gian hơn dự kiến. Kiểm tra mạng rồi thử lại.',
    webLink: 'Mở NexaChat trên web',
    downloadLink: 'Tải ứng dụng cho máy tính',
    themeToDark: 'Chuyển sang giao diện tối',
    themeToLight: 'Chuyển sang giao diện sáng',
    alternativesLabel: 'Tùy chọn khác',
  },
  en: {
    heading: 'Can’t connect to NexaChat',
    instruction: 'Check your internet connection, then select Retry.',
    crashHeading: 'NexaChat stopped unexpectedly',
    crashInstruction: 'The app session closed unexpectedly. Select Retry to reload.',
    action: 'Retry',
    retrying: 'Trying to reconnect…',
    stillOffline: 'Still offline. Check your connection and try again.',
    retrySlow: 'Reconnecting is taking longer than expected. Check your connection and try again.',
    webLink: 'Open NexaChat on the web',
    downloadLink: 'Download for desktop',
    themeToDark: 'Switch to dark theme',
    themeToLight: 'Switch to light theme',
    alternativesLabel: 'Other options',
  },
};

const RETRY_TIMEOUT_MS = 8000;
const ONLINE_RETRY_DEBOUNCE_MS = 1500;
const LANG_KEY = 'nexachat-lang';
const SOCIAL_LANG_KEY = 'social.language';
const THEME_KEY = 'social.theme.v2';
const search = window.location?.search || '';
const languageFromQuery = /[?&]lang=(vi|en)(?:&|$)/i.exec(search)?.[1]?.toLowerCase() || null;
const themeFromQuery = /[?&]theme=(light|dark)(?:&|$)/i.exec(search)?.[1]?.toLowerCase() || null;

// file:// storage can be unavailable or read-only; every access degrades to
// an in-memory switch without breaking the recovery actions.
function readStorage(key) {
  try {
    const value = window.localStorage?.getItem?.(key);
    return value === undefined || value === null ? null : String(value);
  } catch {
    return null;
  }
}

function writeStorage(key, value) {
  try {
    window.localStorage?.setItem?.(key, value);
  } catch {
    // Storage restricted: the choice still applies for this page view.
  }
}

function storedLanguage() {
  const primary = readStorage(LANG_KEY);
  if (primary === 'vi' || primary === 'en') return primary;
  const shared = readStorage(SOCIAL_LANG_KEY);
  return shared === 'vi' || shared === 'en' ? shared : null;
}

function storedTheme() {
  const stored = readStorage(THEME_KEY);
  return stored === 'dark' || stored === 'light' ? stored : null;
}

function systemTheme() {
  try {
    if (typeof window.matchMedia === 'function'
        && window.matchMedia('(prefers-color-scheme: light)').matches) {
      return 'light';
    }
  } catch {
    // Unsupported media query: the stylesheet's dark default applies.
  }
  return 'dark';
}

function setThemeAttribute(value) {
  const root = document.documentElement;
  if (root?.dataset) root.dataset.theme = value;
  else if (typeof root?.setAttribute === 'function') root.setAttribute('data-theme', value);
}

let language = languageFromQuery
  || storedLanguage()
  || (String(navigator?.language || '').toLowerCase().split('-')[0] === 'vi' ? 'vi' : 'en');
const isCrash = /[?&]reason=crash(?:&|$)/.test(search);
const retryFailed = /[?&]retryFailed=1(?:&|$)/.test(search);
const retryButton = document.getElementById('retry-btn');
const status = document.getElementById('offline-status');
const headingElement = document.getElementById('offline-heading');
const instructionElement = document.getElementById('offline-instruction');
const webLink = document.getElementById('offline-web-link');
const downloadLink = document.getElementById('offline-download-link');
const themeButton = document.getElementById('offline-theme');
const languageButtons = [
  ['vi', document.getElementById('offline-lang-vi')],
  ['en', document.getElementById('offline-lang-en')],
];
const alternativesNav = document.getElementById('offline-alternatives');
let retryTimer = null;
let onlineRetryTimer = null;
let retryPending = false;
let navigationPending = false;
// '', 'retrying', 'stillOffline' or 'retrySlow'; rendered from the active copy.
let statusKey = retryFailed ? 'stillOffline' : '';

function currentTheme() {
  const explicit = document.documentElement?.dataset?.theme;
  if (explicit === 'dark' || explicit === 'light') return explicit;
  return systemTheme();
}

function syncThemeButton() {
  if (!themeButton || typeof themeButton.setAttribute !== 'function') return;
  const dark = currentTheme() === 'dark';
  const label = dark ? copy[language].themeToLight : copy[language].themeToDark;
  themeButton.setAttribute('aria-pressed', String(dark));
  themeButton.setAttribute('aria-label', label);
  themeButton.setAttribute('title', label);
}

function renderStatus() {
  if (status) status.textContent = statusKey ? (copy[language][statusKey] || '') : '';
  if (headingElement && typeof headingElement.setAttribute === 'function') {
    headingElement.setAttribute(
      'aria-describedby',
      statusKey === 'stillOffline' ? 'offline-instruction offline-status' : 'offline-instruction',
    );
  }
}

function render() {
  const strings = copy[language] || copy.en;
  document.documentElement.lang = language;
  const heading = isCrash ? strings.crashHeading : strings.heading;
  if (headingElement) headingElement.textContent = heading;
  document.title = `${heading} · NexaChat`;
  if (instructionElement) {
    instructionElement.textContent = isCrash ? strings.crashInstruction : strings.instruction;
  }
  if (retryButton) retryButton.textContent = strings.action;
  if (webLink) webLink.textContent = strings.webLink;
  if (downloadLink) downloadLink.textContent = strings.downloadLink;
  if (alternativesNav) alternativesNav.setAttribute('aria-label', strings.alternativesLabel);
  for (const [code, button] of languageButtons) {
    if (button && typeof button.setAttribute === 'function') {
      button.setAttribute('aria-pressed', String(code === language));
    }
  }
  syncThemeButton();
  renderStatus();
}

function selectLanguage(next) {
  if (next !== 'vi' && next !== 'en') return;
  if (next === language) {
    render();
    return;
  }
  language = next;
  writeStorage(LANG_KEY, language);
  writeStorage(SOCIAL_LANG_KEY, language);
  if (typeof window.nexachatDesktop?.setLanguage === 'function') {
    try {
      window.nexachatDesktop.setLanguage(language);
    } catch {
      // The desktop bridge is optional; the screen still switches in place.
    }
  }
  render();
}

function selectTheme(next) {
  const theme = next === 'light' ? 'light' : 'dark';
  setThemeAttribute(theme);
  writeStorage(THEME_KEY, theme);
  if (typeof window.nexachatDesktop?.setTheme === 'function') {
    try {
      window.nexachatDesktop.setTheme(theme);
    } catch {
      // The desktop bridge is optional; the screen still switches in place.
    }
  }
  syncThemeButton();
}

if (themeFromQuery) setThemeAttribute(themeFromQuery);
else {
  const savedTheme = storedTheme();
  if (savedTheme) setThemeAttribute(savedTheme);
}
render();

for (const [code, button] of languageButtons) {
  if (!button || typeof button.addEventListener !== 'function') continue;
  button.addEventListener('click', () => selectLanguage(code));
}
if (themeButton && typeof themeButton.addEventListener === 'function') {
  themeButton.addEventListener('click', () => selectTheme(currentTheme() === 'dark' ? 'light' : 'dark'));
}

// Move focus to the recovery heading on load so assistive technology announces
// the failure and keyboard users can Tab straight to Retry.
if (headingElement && typeof headingElement.focus === 'function') {
  try {
    headingElement.focus({ preventScroll: true });
  } catch {
    // Ignore focus failures in constrained/embedded contexts.
  }
}

function setRetryBusy(busy) {
  retryPending = busy;
  retryButton.setAttribute('aria-disabled', busy ? 'true' : 'false');
  retryButton.setAttribute('aria-busy', busy ? 'true' : 'false');
}

function clearRetryTimer() {
  if (retryTimer === null) return;
  if (typeof clearTimeout === 'function') clearTimeout(retryTimer);
  retryTimer = null;
}

function clearOnlineRetryTimer() {
  if (onlineRetryTimer === null) return;
  if (typeof clearTimeout === 'function') clearTimeout(onlineRetryTimer);
  onlineRetryTimer = null;
}

function markNavigationPending() {
  clearOnlineRetryTimer();
  if (!retryPending) return;
  navigationPending = true;
  clearRetryTimer();
}

if (typeof window.addEventListener === 'function') {
  window.addEventListener('pagehide', markNavigationPending);
  window.addEventListener('beforeunload', markNavigationPending);
  window.addEventListener('pageshow', (event) => {
    // Restoring this page from the back/forward cache must not leave Retry
    // stuck busy from a previous attempt.
    if (!event?.persisted || !retryPending) return;
    clearRetryTimer();
    clearOnlineRetryTimer();
    setRetryBusy(false);
    navigationPending = false;
    statusKey = '';
    renderStatus();
  });
}

function handleRetryTimeout() {
  retryTimer = null;
  if (!retryPending || navigationPending) return;
  // The host owns the reload and reports a hard failure by reopening this
  // page with ?retryFailed=1. We cannot tell a slow reload from a stalled one,
  // so never claim the app is unreachable while the navigation may still be
  // in flight; restore Retry with honest slow-connection guidance instead.
  setRetryBusy(false);
  statusKey = 'retrySlow';
  renderStatus();
}

function triggerRetry() {
  clearOnlineRetryTimer();
  if (retryPending) return;
  setRetryBusy(true);
  navigationPending = false;
  statusKey = 'retrying';
  renderStatus();
  clearRetryTimer();
  if (typeof setTimeout === 'function') {
    retryTimer = setTimeout(handleRetryTimeout, RETRY_TIMEOUT_MS);
  }
  if (typeof window.nexachatDesktop?.retryOnline === 'function') {
    try {
      window.nexachatDesktop.retryOnline();
      return;
    } catch {
      clearRetryTimer();
      setRetryBusy(false);
      statusKey = 'stillOffline';
      renderStatus();
      return;
    }
  }
  window.location.href = 'https://nexachat.io.vn/social/';
}

function scheduleOnlineRetry() {
  if (retryPending || navigationPending) return;
  clearOnlineRetryTimer();
  if (typeof setTimeout === 'function') {
    onlineRetryTimer = setTimeout(() => {
      onlineRetryTimer = null;
      triggerRetry();
    }, ONLINE_RETRY_DEBOUNCE_MS);
    return;
  }
  triggerRetry();
}

retryButton.addEventListener('click', triggerRetry);
if (typeof window.addEventListener === 'function') {
  window.addEventListener('online', scheduleOnlineRetry);
  window.addEventListener('offline', clearOnlineRetryTimer);
}
