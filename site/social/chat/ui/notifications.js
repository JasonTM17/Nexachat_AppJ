import { isEncryptedMessage } from '../domain/messages.js';

export function createNotifications({
  state, doc, win, els, tr, presenter, messagesByConv, direct, onUnreadChange,
}) {
  const { conversationTitle, humanizeSharedText, peerMemberFor } = presenter;

  function computeTotalUnread() {
    let total = 0;
    for (const conv of state.conversations) {
      if (!conv.muted && !conv.archived) {
        total += Math.max(0, Number(conv.unreadCount || 0));
      }
    }
    return total;
  }

  function notifyUnreadCount() {
    const total = computeTotalUnread();
    onUnreadChange(total);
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
    const hidden = doc?.hidden === true || !state.pageForeground || state.activeView !== 'chat' || convId !== state.activeConversationId;
    if (!hidden) return;
    try {
      const title = conversationTitle(conv);
      const rawBody = isEncryptedMessage(message)
        ? tr('e2eeSnippet')
        : (message?.content ? humanizeSharedText(message.content) : tr('newMessage'));
      new NotificationImpl(title, { body: rawBody, tag: `nexachat-${convId}` });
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

  return { computeTotalUnread, notifyUnreadCount, announceNewMessage, requestNotificationPermission, getActiveAvatarPaths };
}
