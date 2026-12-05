const copy = {
  vi: {
    heading: 'Chưa thể kết nối với NexaChat',
    instruction: 'Kiểm tra kết nối mạng rồi chọn Thử lại.',
    action: 'Thử lại',
    retrying: 'Đang thử kết nối lại…',
    stillOffline: 'Vẫn chưa kết nối được. Kiểm tra mạng rồi thử lại.',
  },
  en: {
    heading: 'Can’t connect to NexaChat',
    instruction: 'Check your internet connection, then select Retry.',
    action: 'Retry',
    retrying: 'Trying to reconnect…',
    stillOffline: 'Still offline. Check your connection and try again.',
  },
};

const language = navigator.language.toLowerCase().split('-')[0] === 'vi' ? 'vi' : 'en';
const retryButton = document.getElementById('retry-btn');
const status = document.getElementById('offline-status');
let retryTimer = null;

document.documentElement.lang = language;
document.getElementById('offline-heading').textContent = copy[language].heading;
document.getElementById('offline-instruction').textContent = copy[language].instruction;
retryButton.textContent = copy[language].action;

retryButton.addEventListener('click', () => {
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
});
