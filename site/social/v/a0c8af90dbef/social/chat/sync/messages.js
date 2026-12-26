import { mergeMessage, isEncryptedMessage, normalizeReactions, sortConversations, sameValue } from '../domain/messages.js';

export function createMessageUpdates({
  state, doc, messagesByConv, ask, editor, connection, renderMessages, renderInbox,
  renderThreadHeader, notifyUnreadCount, refreshInbox, acknowledgeRead, clearTypingState,
  updateReactionRow, updateEditedRow, replaceRecalledRow,
}) {
  const { clearContextBar } = editor;

  function mergeMessageIntoList(convId, message) {
    if (!convId || !message?.id) return { inserted: false, changed: false };
    const list = messagesByConv.get(convId) || [];
    const { items, inserted, previous } = mergeMessage(list, message);
    const changed = items !== list;
    if (changed) {
      if (convId === state.activeConversationId && previous && (message.deletedAt || message.content !== previous.content)) {
        ask.invalidate(message.id);
      }
      messagesByConv.set(convId, items);
    }
    const updated = changed ? (items.find((m) => m.id === message.id) || null) : null;
    return { inserted, changed, updated, previous };
  }

  function applyIncomingMessage(convId, message, isNew) {
    if (!convId || !message || !message.id) return false;
    const { inserted, changed, updated, previous } = mergeMessageIntoList(convId, message);
    // A second delivery of the same MESSAGE_CREATED (queue + topic) must not
    // re-render, re-count unread, or send a duplicate read acknowledgement.
    if (isNew && !inserted) return false;
    if (isNew && message.senderId) clearTypingState(convId, message.senderId);

    const isOwn = state.account && message.senderId === state.account.id;
    const threadOpen = state.activeView === 'chat' && state.mobileView === 'thread' && state.activeConversationId === convId;
    const viewingThisThread = threadOpen && state.pageForeground && doc.hidden !== true;
    const convIdx = state.conversations.findIndex((c) => c.id === convId);
    if (convIdx !== -1) {
      const conv = state.conversations[convIdx];
      const nextUnread = viewingThisThread || isOwn
        ? 0
        : (isNew && inserted)
          ? Math.max(0, Number(conv.unreadCount || 0)) + 1
          : Number(conv.unreadCount || 0);
      const prevSeq = conv.lastMessage?.seq || 0;
      const shouldReplaceLast = !conv.lastMessage || !Number.isFinite(message.seq) || message.seq >= prevSeq;
      const updated = {
        ...conv,
        unreadCount: nextUnread,
        lastMessage: shouldReplaceLast
          ? {
              seq: message.seq,
              type: message.type,
              contentSnippet: message.content || '',
              senderId: message.senderId,
              createdAt: message.createdAt,
              deletedAt: message.deletedAt || null,
            }
          : conv.lastMessage,
        lastMessageEncrypted: shouldReplaceLast ? isEncryptedMessage(message) : conv.lastMessageEncrypted,
      };
      const copy = [...state.conversations];
      copy[convIdx] = updated;
      state.conversations = sortConversations(copy);
      notifyUnreadCount();
      renderInbox();
    } else if (isNew) {
      void refreshInbox();
    }

    if (threadOpen) {
      renderThreadHeader();
      // A pure edit of an already painted row (HTTP edit response or
      // MESSAGE_UPDATED) patches that row only; structural changes still fall
      // back to the full renderer.
      const patched = !isNew && changed && updated && previous && previous.id === updated.id
        && updateEditedRow?.(convId, updated.id);
      if (!patched) renderMessages({ preserveScroll: !isNew, incoming: isNew });
      if (viewingThisThread && !isOwn && Number.isFinite(message.seq)) {
        void acknowledgeRead(convId, message.seq);
      } else if (!viewingThisThread && !isOwn && Number.isFinite(message.seq)) {
        connection.sendDelivered(convId, message.seq);
      }
    } else if (!isOwn && Number.isFinite(message.seq)) {
      connection.sendDelivered(convId, message.seq);
    }
    return inserted;
  }

  function applyDeletedMessage(convId, payload, { render = true } = {}) {
    const messageId = payload.messageId || payload.id;
    if (!convId || !messageId) return { resolvedSeq: false };
    if (convId === state.activeConversationId) ask.invalidate(messageId);
    const deletedAt = payload.deletedAt || new Date().toISOString();
    const list = messagesByConv.get(convId);
    const existing = list ? list.find((m) => m.id === messageId) : null;
    const targetSeq = Number.isFinite(payload.seq) ? payload.seq : existing?.seq;
    let listChanged = false;
    // A quote can be on the current page even when its original is off-page.
    if ((existing && !existing.deletedAt) || list?.some((m) => m.replyTo?.id === messageId)) {
      listChanged = true;
      messagesByConv.set(convId, list.map((m) => {
        if (m.id === messageId) return { ...m, deletedAt, content: '', attachments: [], reactions: [] };
        if (m.replyTo?.id === messageId) {
          return { ...m, replyTo: { ...m.replyTo, deleted: true, content: null, contentSnippet: null } };
        }
        return m;
      }));
    }
    const conv = state.conversations.find((c) => c.id === convId);
    if (conv && conv.lastMessage && Number.isFinite(targetSeq) && conv.lastMessage.seq === targetSeq) {
      conv.lastMessage = { ...conv.lastMessage, deletedAt, contentSnippet: '' };
      renderInbox();
    }
    if (convId === state.activeConversationId) {
      if (editor.context()?.message?.id === messageId) {
        clearContextBar();
      }
      if (render && listChanged && !replaceRecalledRow?.(convId, messageId)) {
        renderMessages({ preserveScroll: true });
      }
    }
    return { resolvedSeq: Number.isFinite(targetSeq) };
  }

  function applyReactionUpdate(convId, payload, { render = true } = {}) {
    const messageId = payload.messageId;
    if (!convId || !messageId) return;
    const list = messagesByConv.get(convId);
    if (!list) return;
    const normalized = normalizeReactions(payload.reactions, state.account?.id);
    const existing = list.find((m) => m.id === messageId);
    if (!existing || sameValue(existing.reactions || [], normalized)) return;
    messagesByConv.set(convId, list.map((m) => (
      m.id === messageId ? { ...m, reactions: normalized } : m
    )));
    if (render && convId === state.activeConversationId && !updateReactionRow?.(convId, messageId)) {
      renderMessages({ preserveScroll: true });
    }
  }

  return { mergeMessageIntoList, applyIncomingMessage, applyDeletedMessage, applyReactionUpdate };
}
