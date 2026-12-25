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
    alternativesLabel: 'Other options',
  },
};

const RETRY_TIMEOUT_MS = 8000;
const ONLINE_RETRY_DEBOUNCE_MS = 1500;
const search = window.location?.search || '';
const languageFromQuery = /[?&]lang=(vi|en)(?:&|$)/i.exec(search)?.[1]?.toLowerCase() || null;
const themeFromQuery = /[?&]theme=(light|dark)(?:&|$)/i.exec(search)?.[1]?.toLowerCase() || null;
if (themeFromQuery) {
  document.documentElement.dataset.theme = themeFromQuery;
}
const language = languageFromQuery
  || (String(navigator?.language || '').toLowerCase().split('-')[0] === 'vi' ? 'vi' : 'en');
const isCrash = /[?&]reason=crash(?:&|$)/.test(search);
const retryFailed = /[?&]retryFailed=1(?:&|$)/.test(search);
const retryButton = document.getElementById('retry-btn');
const status = document.getElementById('offline-status');
let retryTimer = null;
let onlineRetryTimer = null;
let retryPending = false;
let navigationPending = false;

document.documentElement.lang = language;
const heading = isCrash ? copy[language].crashHeading : copy[language].heading;
const headingElement = document.getElementById('offline-heading');
headingElement.textContent = heading;
document.title = `${heading} · NexaChat`;
document.getElementById('offline-instruction').textContent = isCrash
  ? copy[language].crashInstruction
  : copy[language].instruction;
retryButton.textContent = copy[language].action;
const webLink = document.getElementById('offline-web-link');
const downloadLink = document.getElementById('offline-download-link');
const alternativesNav = document.getElementById('offline-alternatives');
if (webLink) webLink.textContent = copy[language].webLink;
if (downloadLink) downloadLink.textContent = copy[language].downloadLink;
if (alternativesNav) alternativesNav.setAttribute('aria-label', copy[language].alternativesLabel);
if (retryFailed && status) {
  status.textContent = copy[language].stillOffline;
  if (headingElement && typeof headingElement.setAttribute === 'function') {
    headingElement.setAttribute('aria-describedby', 'offline-instruction offline-status');
  }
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
    if (status) status.textContent = '';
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
  if (status) status.textContent = copy[language].retrySlow;
}

function triggerRetry() {
  clearOnlineRetryTimer();
  if (retryPending) return;
  setRetryBusy(true);
  navigationPending = false;
  if (status) status.textContent = copy[language].retrying;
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
      if (status) status.textContent = copy[language].stillOffline;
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
