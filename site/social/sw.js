// Service worker for the Social page: handles RFC 8291 Web Push messages
// when tabs are closed and routes notification clicks back to the right view.
self.addEventListener('install', () => {
  self.skipWaiting();
});

self.addEventListener('activate', (event) => {
  event.waitUntil(self.clients.claim());
});

self.addEventListener('push', (event) => {
  let payload = {};
  if (event?.data) {
    try {
      const parsed = event.data.json();
      if (parsed && typeof parsed === 'object') payload = parsed;
    } catch {
      try {
        const text = String(event.data.text() || '').trim();
        if (text) payload = { body: text };
      } catch {
        payload = {};
      }
    }
  }
  const title = typeof payload.title === 'string' && payload.title.trim()
    ? payload.title.trim()
    : 'NexaChat';
  const body = typeof payload.body === 'string' ? payload.body.trim() : '';
  const convId = typeof payload.convId === 'string' ? payload.convId : '';
  const rawUrl = typeof payload.url === 'string' ? payload.url : '';
  const url = rawUrl.startsWith('/social') ? rawUrl : (convId ? `/social/#chat/${encodeURIComponent(convId)}` : '/social/');
  const tag = typeof payload.tag === 'string' && payload.tag.trim() ? payload.tag.trim() : undefined;
  const options = {
    body,
    icon: '/icon-192.png',
    badge: '/icon-192.png',
    ...(tag ? { tag } : {}),
    data: { convId, url },
  };
  if (typeof self.registration?.showNotification === 'function') {
    event.waitUntil(self.registration.showNotification(title, options));
  }
});

self.addEventListener('notificationclick', (event) => {
  event.notification.close();
  const data = event.notification.data || {};
  const convId = typeof data.convId === 'string' ? data.convId : '';
  const safeUrl = typeof data.url === 'string' && data.url.startsWith('/social') ? data.url : '';
  const target = safeUrl || (convId ? `/social/#chat/${encodeURIComponent(convId)}` : '/social/');
  event.waitUntil((async () => {
    const clients = await self.clients.matchAll({ type: 'window', includeUncontrolled: true });
    const existing = clients.find((client) => typeof client.url === 'string' && client.url.includes('/social'));
    if (existing) {
      try {
        existing.postMessage({ type: 'nexachat-notification-click', convId });
        if (typeof existing.focus === 'function') await existing.focus();
        return;
      } catch {
        // Delivery or focus failed: fall through to opening the target directly.
      }
    }
    if (typeof self.clients.openWindow === 'function') await self.clients.openWindow(target);
  })());
});
