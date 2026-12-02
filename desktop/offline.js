document.getElementById('retry-btn')?.addEventListener('click', () => {
  if (window.nexachatDesktop && typeof window.nexachatDesktop.retryOnline === 'function') {
    window.nexachatDesktop.retryOnline();
    return;
  }
  window.location.href = 'https://nexachat.io.vn/social/';
});
