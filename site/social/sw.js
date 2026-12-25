// Minimal service worker for the Social page: it only receives click events
// for notifications shown through registration.showNotification() (the
// fallback for mobile browsers that reject the Notification constructor).
self.addEventListener('install', () => {
  self.skipWaiting();
});

self.addEventListener('activate', (event) => {
  event.waitUntil(self.clients.claim());
});

self.addEventListener('notificationclick', (event) => {
  event.notification.close();
  const data = event.notification.data || {};
  const convId = typeof data.convId === 'string' ? data.convId : '';
  const target = convId ? `/social/#chat/${encodeURIComponent(convId)}` : '/social/';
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
