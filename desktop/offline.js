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
  ja: {
    heading: 'NexaChat に接続できません',
    instruction: 'インターネット接続を確認し、「再試行」を選択してください。',
    crashHeading: 'NexaChat が予期せず停止しました',
    crashInstruction: 'セッションが異常終了しました。「再試行」で開き直してください。',
    action: '再試行',
    retrying: '再接続しています…',
    stillOffline: 'まだオフラインです。接続を確認してもう一度お試しください。',
    retrySlow: '再接続に時間がかかっています。接続を確認してもう一度お試しください。',
    webLink: 'Web 版 NexaChat を開く',
    downloadLink: 'デスクトップ版をダウンロード',
    themeToDark: 'ダークテーマに切替',
    themeToLight: 'ライトテーマに切替',
    alternativesLabel: 'その他のオプション',
  },
  ko: {
    heading: 'NexaChat에 연결할 수 없습니다',
    instruction: '인터넷 연결을 확인한 후 다시 시도를 선택하세요.',
    crashHeading: 'NexaChat이 예기치 않게 중지되었습니다',
    crashInstruction: '앱 세션이 비정상 종료되었습니다. 다시 시도를 선택해 여세요.',
    action: '다시 시도',
    retrying: '다시 연결하는 중…',
    stillOffline: '여전히 오프라인 상태입니다. 연결을 확인하고 다시 시도하세요.',
    retrySlow: '다시 연결하는 데 예상보다 오래 걸립니다. 연결을 확인하고 다시 시도하세요.',
    webLink: '웹에서 NexaChat 열기',
    downloadLink: '데스크톱용 다운로드',
    themeToDark: '다크 테마로 전환',
    themeToLight: '라이트 테마로 전환',
    alternativesLabel: '기타 옵션',
  },
  zh: {
    heading: '无法连接到 NexaChat',
    instruction: '请检查网络连接，然后点击“重试”。',
    crashHeading: 'NexaChat 意外停止',
    crashInstruction: '应用会话异常退出。点击“重试”重新打开。',
    action: '重试',
    retrying: '正在重新连接…',
    stillOffline: '仍处于离线状态。请检查网络后重试。',
    retrySlow: '重连耗时较长。请检查网络后重试。',
    webLink: '在网页端打开 NexaChat',
    downloadLink: '下载桌面版',
    themeToDark: '切换到深色主题',
    themeToLight: '切换到浅色主题',
    alternativesLabel: '其他选项',
  },
  es: {
    heading: 'No se puede conectar con NexaChat',
    instruction: 'Comprueba tu conexión a internet y selecciona Reintentar.',
    crashHeading: 'NexaChat se detuvo inesperadamente',
    crashInstruction: 'La sesión se cerró inesperadamente. Selecciona Reintentar para recargar.',
    action: 'Reintentar',
    retrying: 'Intentando reconectar…',
    stillOffline: 'Sigue sin conexión. Comprueba tu red y vuelve a intentarlo.',
    retrySlow: 'La reconexión tarda más de lo esperado. Comprueba tu red y vuelve a intentarlo.',
    webLink: 'Abrir NexaChat en la web',
    downloadLink: 'Descargar para escritorio',
    themeToDark: 'Cambiar a tema oscuro',
    themeToLight: 'Cambiar a tema claro',
    alternativesLabel: 'Otras opciones',
  },
};

const SUPPORTED_LANGS = new Set(['vi', 'en', 'ja', 'ko', 'zh', 'es']);
function normLang(value) {
  const raw = String(value || '').trim().toLowerCase().split(/[-_]/, 1)[0];
  return SUPPORTED_LANGS.has(raw) ? raw : null;
}

const RETRY_TIMEOUT_MS = 8000;
const ONLINE_RETRY_DEBOUNCE_MS = 1500;
const LANG_KEY = 'nexachat-lang';
const SOCIAL_LANG_KEY = 'social.language';
const THEME_KEY = 'social.theme.v2';
const search = window.location?.search || '';
const languageFromQuery = normLang(/[?&]lang=([a-z]{2}(?:-[a-z0-9]+)?)(?:&|$)/i.exec(search)?.[1]);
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
  return normLang(readStorage(LANG_KEY)) || normLang(readStorage(SOCIAL_LANG_KEY));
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
  || normLang(navigator?.language)
  || 'en';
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
  const resolved = normLang(next);
  if (!resolved) return;
  if (resolved === language) {
    render();
    return;
  }
  language = resolved;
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
