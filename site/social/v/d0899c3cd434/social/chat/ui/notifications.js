import { isEncryptedMessage } from '../domain/messages.js';

export function createNotifications({
  state, doc, win, els, tr, presenter, messagesByConv, direct, onUnreadChange, setActiveView, preferences,
  isThreadVisible,
}) {
  const { conversationTitle, humanizeSharedText, peerMemberFor } = presenter;

  function threadIsHidden() {
    if (typeof isThreadVisible === 'function') return !isThreadVisible();
    // Callers without the navigation helper still hide a collapsed mobile inbox.
    return state.mobileView === 'inbox';
  }

  function openConversationFromNotification(convId, epoch = state.sessionEpoch) {
    if (state.sessionEpoch !== epoch || !state.account || !state.enabled
        || !state.conversations.some((item) => item.id === convId)) return;
    win.focus?.();
    // Reuse the feed-to-chat resume path when the thread is already painted.
    const resume = state.activeView === 'feed' && state.mobileView === 'thread'
      && state.activeConversationId === convId;
    setActiveView('chat', resume ? {} : { initialConversationId: convId });
  }

  function notificationOptions(convId, rawBody) {
    return {
      body: rawBody,
      tag: `nexachat-${convId}`,
      renotify: true,
      icon: '/icon-192.png',
      badge: '/icon-192.png',
    };
  }

  function computeTotalUnread() {
    let total = 0;
    for (const conv of state.conversations) {
      if (!conv.muted && !conv.archived && !preferences?.hidden(conv)) {
        total += Math.max(0, Number(conv.unreadCount || 0));
      }
    }
    return total;
  }

  let lastDesktopUnread = null;

  function notifyUnreadCount() {
    const total = computeTotalUnread();
    onUnreadChange(total);
    if (total === lastDesktopUnread) return;
    lastDesktopUnread = total;
    try {
      win?.nexachatDesktop?.setUnreadCount?.(total);
    } catch {
      // Ignore desktop bridge errors in standalone browser context.
    }
  }

  function maybeNotifyDesktop(convId, message) {
    const NotificationImpl = win?.Notification;
    if (!NotificationImpl || NotificationImpl.permission !== 'granted') return;
    const conv = state.conversations.find((c) => c.id === convId);
    if (conv?.muted) return;
    const hidden = doc?.hidden === true || !state.pageForeground || state.activeView !== 'chat'
      || convId !== state.activeConversationId || threadIsHidden();
    if (!hidden) return;
    try {
      const title = conversationTitle(conv);
      const rawBody = isEncryptedMessage(message)
        ? tr('e2eeSnippet')
        : (message?.content ? humanizeSharedText(message.content) : tr('newMessage'));
      const epoch = state.sessionEpoch;
      const options = notificationOptions(convId, rawBody);
      try {
        const notification = new NotificationImpl(title, options);
        notification.onclick = () => {
          notification.close?.();
          openConversationFromNotification(convId, epoch);
        };
      } catch {
        // Mobile browsers reject the Notification constructor. Fall back to a
        // page service worker when one is available.
        try {
          const ready = win?.navigator?.serviceWorker?.ready;
          if (ready && typeof ready.then === 'function') {
            ready.then((registration) => {
              if (typeof registration?.showNotification !== 'function') return;
              const shown = registration.showNotification(title, {
                ...options,
                data: { convId, epoch },
              });
              if (shown && typeof shown.catch === 'function') shown.catch(() => {});
            }).catch?.(() => {});
          }
        } catch {
          // Constrained environments without notifications stay silent.
        }
      }
    } catch {
      // Ignore Notification constructor failures in constrained environments.
    }
  }

  function announceNewMessage(convId, message) {
    const senderId = message?.senderId ?? message?.sender?.id;
    if (senderId && senderId === state.account?.id) return;
    maybeNotifyDesktop(convId, message);
    if (!els.newMessageStatus || convId !== state.activeConversationId) return;
    els.newMessageStatus.textContent = '';
    const scheduleFrame = typeof win?.requestAnimationFrame === 'function'
      ? (fn) => win.requestAnimationFrame(fn)
      : (typeof requestAnimationFrame === 'function' ? requestAnimationFrame : (fn) => fn());
    const epoch = state.sessionEpoch;
    scheduleFrame(() => {
      if (epoch !== state.sessionEpoch || convId !== state.activeConversationId) return;
      if (els.newMessageStatus) els.newMessageStatus.textContent = tr('newMessage');
    });
  }

  async function requestNotificationPermission() {
    const NotificationImpl = win?.Notification;
    if (!NotificationImpl || typeof NotificationImpl.requestPermission !== 'function') {
      return 'denied';
    }
    try {
      return await NotificationImpl.requestPermission();
    } catch {
      return 'denied';
    }
  }

  function notificationPermission() {
    const NotificationImpl = win?.Notification;
    if (!NotificationImpl) return 'unsupported';
    return NotificationImpl.permission || 'default';
  }

  let promptAttempted = false;

  /** Asks once from a user gesture (first send) so background tabs can alert. */
  function promptNotificationPermissionOnce() {
    if (promptAttempted) return;
    const NotificationImpl = win?.Notification;
    if (!NotificationImpl || NotificationImpl.permission !== 'default'
        || typeof NotificationImpl.requestPermission !== 'function') return;
    promptAttempted = true;
    try {
      if (win?.localStorage?.getItem('nexachat-notify-prompted') === '1') return;
      win.localStorage.setItem('nexachat-notify-prompted', '1');
    } catch {
      // Without storage the prompt may be offered once per page load.
    }
    void requestNotificationPermission();
  }

  function getActiveAvatarPaths() {
    const paths = new Set();
    for (const conv of state.conversations) {
      if (conv?.avatarUrl) paths.add(conv.avatarUrl);
      const peer = peerMemberFor(conv);
      if (peer?.avatarUrl) paths.add(peer.avatarUrl);
      for (const m of (conv?.members || [])) {
        if (m?.avatarUrl) paths.add(m.avatarUrl);
      }
    }
    for (const list of messagesByConv.values()) {
      for (const msg of list) {
        if (msg?.senderAvatarUrl) paths.add(msg.senderAvatarUrl);
      }
    }
    for (const c of direct.contacts()) {
      if (c?.avatarUrl) paths.add(c.avatarUrl);
    }
    return [...paths];
  }

  return {
    computeTotalUnread, notifyUnreadCount, announceNewMessage, requestNotificationPermission,
    notificationPermission, promptNotificationPermissionOnce, getActiveAvatarPaths,
  };
}
