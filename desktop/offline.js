const copy = {
  vi: {
    heading: 'Chưa thể kết nối với NexaChat',
    instruction: 'Kiểm tra kết nối mạng rồi chọn Thử lại.',
    action: 'Thử lại',
  },
  en: {
    heading: 'Can’t connect to NexaChat',
    instruction: 'Check your internet connection, then select Retry.',
    action: 'Retry',
  },
};

const language = navigator.language.toLowerCase().split('-')[0] === 'vi' ? 'vi' : 'en';
const retryButton = document.getElementById('retry-btn');

document.documentElement.lang = language;
document.getElementById('offline-heading').textContent = copy[language].heading;
document.getElementById('offline-instruction').textContent = copy[language].instruction;
retryButton.textContent = copy[language].action;

retryButton.addEventListener('click', () => {
  if (typeof window.nexachatDesktop?.retryOnline === 'function') {
    window.nexachatDesktop.retryOnline();
    return;
  }
  window.location.href = 'https://nexachat.io.vn/social/';
});
