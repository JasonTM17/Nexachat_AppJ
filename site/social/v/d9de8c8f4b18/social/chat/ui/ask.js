import { initChatAsk } from '../../social-ask.js';
import { isEncryptedConversation, isEncryptedMessage } from '../domain/messages.js';

export function createAskBridge({
  state, doc, client, els, history, threadLoads, failedHistory, presenter, handleChatError,
  isThreadVisible, loadThreadMessages, setTimer, clearTimer,
}) {
  const { conversationTitle } = presenter;
  const { messagesByConv, nextBeforeSeqByConv, hasOlderByConv } = history;
  let cachedList = null;
  let cachedConvId = null;
  let cachedFlags = null;
  return initChatAsk({
    doc, client, onError: handleChatError, setTimer, clearTimer,
    setExclusion(id, aiOptOut) {
      const current = state.conversations.find(item => item.id === id);
      if (current && Boolean(current.aiOptOut) !== Boolean(aiOptOut)) {
        state.aiOptOutRevision = (state.aiOptOutRevision || 0) + 1;
      }
      state.conversations = state.conversations.map(item => item.id === id ? { ...item, aiOptOut } : item);
    },
    currentChat() {
      if (!isThreadVisible()) return null;
      const conv = state.conversations.find((c) => c.id === state.activeConversationId);
      if (!conv || isEncryptedConversation(conv) || failedHistory.has(conv.id)) return null;
      const list = messagesByConv.get(conv.id) || [];
      if (list !== cachedList || conv.id !== cachedConvId || !cachedFlags) {
        let hasAttachments = false;
        let hasLinks = false;
        for (const m of list) {
          if (!m || m.deletedAt) continue;
          if (Array.isArray(m.attachments) && m.attachments.length > 0) hasAttachments = true;
          if (typeof m.content === 'string' && /https?:\/\//i.test(m.content)) hasLinks = true;
          if (hasAttachments && hasLinks) break;
        }
        cachedList = list;
        cachedConvId = conv.id;
        cachedFlags = { hasAttachments, hasLinks };
      }
      const { hasAttachments, hasLinks } = cachedFlags;
      return {
        id: conv.id,
        title: conversationTitle(conv),
        isGroup: String(conv.type || '').toUpperCase() === 'GROUP',
        hasAttachments,
        hasLinks,
        optedOut: Boolean(conv.aiOptOut),
      };
    },
    canLoadSource(seq) {
      const cursor = nextBeforeSeqByConv.get(state.activeConversationId);
      return Number.isSafeInteger(seq) && seq > 0 && seq < cursor && hasOlderByConv.get(state.activeConversationId);
    },
    async loadSource(seq, isCurrent) {
      const id = state.activeConversationId;
      // Keep pages contiguous so scrolling back from the source never skips messages.
      // A very old citation can be reached with another explicit click.
      for (let page = 0; page < 3 && isCurrent() && id === state.activeConversationId; page++) {
        const cursor = nextBeforeSeqByConv.get(id);
        if (!hasOlderByConv.get(id) || !(seq < cursor) || threadLoads.has(id)) break;
        if (!await loadThreadMessages(id, { beforeSeq: cursor, fromAsk: true })) return false;
        if (!(nextBeforeSeqByConv.get(id) < cursor)) break;
      }
      return true;
    },
    sourceUnavailable(id) {
      const msg = messagesByConv.get(state.activeConversationId)?.find((m) => m.id === id);
      return Boolean(msg && (msg.deletedAt || isEncryptedMessage(msg)));
    },
    sourceRow(id) {
      const msg = messagesByConv.get(state.activeConversationId)?.find((m) => m.id === id);
      if (!msg || msg.deletedAt || isEncryptedMessage(msg)) return null;
      return [...els.messagesList.children].find((row) => row.dataset.messageId === id);
    },
  });
}
