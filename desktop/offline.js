const copy = {
  vi: {
    heading: 'Chưa thể kết nối với NexaChat',
    instruction: 'Kiểm tra kết nối mạng rồi chọn Thử lại.',
    crashHeading: 'Phiên NexaChat vừa gặp sự cố',
    crashInstruction: 'Ứng dụng đã dừng đột ngột. Chọn Thử lại để mở lại.',
    action: 'Thử lại',
    retrying: 'Đang thử kết nối lại…',
    stillOffline: 'Vẫn chưa kết nối được. Kiểm tra mạng rồi thử lại.',
  },
  en: {
    heading: 'Can’t connect to NexaChat',
    instruction: 'Check your internet connection, then select Retry.',
    crashHeading: 'NexaChat stopped unexpectedly',
    crashInstruction: 'The app session closed unexpectedly. Select Retry to reload.',
    action: 'Retry',
    retrying: 'Trying to reconnect…',
    stillOffline: 'Still offline. Check your connection and try again.',
  },
};

const language = navigator.language.toLowerCase().split('-')[0] === 'vi' ? 'vi' : 'en';
const search = window.location?.search || '';
const isCrash = /[?&]reason=crash(?:&|$)/.test(search);
const retryFailed = /[?&]retryFailed=1(?:&|$)/.test(search);
const retryButton = document.getElementById('retry-btn');
const status = document.getElementById('offline-status');
let retryTimer = null;

document.documentElement.lang = language;
document.getElementById('offline-heading').textContent = isCrash
  ? copy[language].crashHeading
  : copy[language].heading;
document.getElementById('offline-instruction').textContent = isCrash
  ? copy[language].crashInstruction
  : copy[language].instruction;
retryButton.textContent = copy[language].action;
if (retryFailed && status) {
  status.textContent = copy[language].stillOffline;
}

function triggerRetry() {
  if (retryButton.disabled) return;
  retryButton.disabled = true;
  if (status) status.textContent = copy[language].retrying;
  if (retryTimer) clearTimeout(retryTimer);
  if (typeof setTimeout === 'function') {
    retryTimer = setTimeout(() => {
      retryButton.disabled = false;
      if (status) status.textContent = copy[language].stillOffline;
    }, 8000);
  }
  if (typeof window.nexachatDesktop?.retryOnline === 'function') {
    window.nexachatDesktop.retryOnline();
    return;
  }
  window.location.href = 'https://nexachat.io.vn/social/';
}

retryButton.addEventListener('click', triggerRetry);
if (typeof window.addEventListener === 'function') {
  window.addEventListener('online', triggerRetry);
}
