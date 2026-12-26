import { updateMemberWatermark } from '../domain/receipts.js';

const TYPING_EXPIRE_MS = 4500;

export function createChatEvents({
  groupInfo,
  pins,
  state, typingByConv, readReceiptByConv, deliveredReceiptByConv, liveLocationByConv, setTimer,
  clearTimer, presenter, thread, renderInbox, renderThreadHeader, notifyUnreadCount,
  announceNewMessage, refreshInbox, applyIncomingMessage, applyDeletedMessage,
  applyReactionUpdate, onGroupCallUpdated,
}) {
  const { updateLastOwnReceiptInPlace } = thread;
  const { peerMemberFor, conversationTitle } = presenter;

  function clearTypingState(convId, userId) {
    const current = typingByConv.get(convId);
    if (!current) return;
    for (const [id, entry] of current.members) {
      if (userId && userId !== id) continue;
      clearTimer(entry.timerId);
      current.members.delete(id);
    }
    if (!current.members.size) typingByConv.delete(convId);
    else current.name = Array.from(current.members.values(), entry => entry.name).join(', ');
  }

  function handleTyping(convId, payload) {
    const id = payload.userId;
    if (!id || id === state.account.id || !convId) return;
    clearTypingState(convId, id);
    if (payload.typing !== false) {
      const conv = state.conversations.find((c) => c.id === convId);
      const member = conv?.members?.find((m) => m.userId === id);
      const baseName = member?.displayName || payload.displayName
        || (conv?.type === 'DIRECT' ? conversationTitle(conv) : presenter.memberFallback());
      const name = (typeof presenter.displayNameFor === 'function'
        ? presenter.displayNameFor(id, baseName) : '') || baseName;
      const members = typingByConv.get(convId)?.members || new Map();
      const timerId = setTimer(() => {
        if (typingByConv.get(convId)?.members.get(id)?.timerId !== timerId) return;
        clearTypingState(convId, id);
        if (convId === state.activeConversationId) renderThreadHeader();
      }, TYPING_EXPIRE_MS);
      members.set(id, { name, timerId });
      typingByConv.set(convId, { members, name: Array.from(members.values(), entry => entry.name).join(', ') });
    }
    if (convId === state.activeConversationId) renderThreadHeader();
  }

  function applyMemberWatermark(convId, field, userId, upToSeq) {
    const index = state.conversations.findIndex((c) => c && c.id === convId);
    if (index === -1) return false;
    const current = state.conversations[index];
    const next = updateMemberWatermark(current, {
      accountId: state.account?.id, userId, field, upToSeq,
    });
    if (next === current) return false;
    const copy = [...state.conversations];
    copy[index] = next;
    state.conversations = copy;
    return true;
  }

  function handleEnvelope(envelope) {
    if (!state.enabled || !state.account || !envelope || !envelope.eventType) return;
    const convId = envelope.conversationId;
    const payload = envelope.payload ?? {};
    if (typeof payload !== 'object' || Array.isArray(payload)) return;
    switch (envelope.eventType) {
      case 'MESSAGE_CREATED': {
        const inserted = applyIncomingMessage(convId, payload, true);
        if (inserted) {
          announceNewMessage(convId, payload);
          void groupInfo?.incoming(convId, payload);
        }
        break;
      }
      case 'MESSAGE_UPDATED':
        applyIncomingMessage(convId, payload, false);
        break;
      case 'MESSAGE_DELETED':
        applyDeletedMessage(convId, payload);
        break;
      case 'REACTION_UPDATED':
        applyReactionUpdate(convId, payload);
        break;
      case 'PIN_UPDATED':
        pins.applyPinUpdated(convId, payload);
        break;
      case 'MESSAGE_READ':
        if (payload.userId && payload.userId !== state.account.id && Number.isFinite(payload.upToSeq)) {
          let changed = false;
          const prev = readReceiptByConv.get(convId) || 0;
          if (payload.upToSeq > prev) {
            readReceiptByConv.set(convId, payload.upToSeq);
            changed = true;
          }
          if (applyMemberWatermark(convId, 'lastReadSeq', payload.userId, payload.upToSeq)) changed = true;
          if (changed && convId === state.activeConversationId) updateLastOwnReceiptInPlace(convId);
        } else if (payload.userId === state.account.id && Number.isFinite(payload.upToSeq)) {
          const idx = state.conversations.findIndex((c) => c.id === convId);
          if (idx !== -1 && Number(state.conversations[idx].unreadCount || 0) > 0
              && (!state.conversations[idx].lastMessage?.seq || state.conversations[idx].lastMessage.seq <= payload.upToSeq)) {
            const copy = [...state.conversations];
            copy[idx] = {
              ...copy[idx],
              unreadCount: 0,
              lastReadSeq: Math.max(Number(copy[idx].lastReadSeq || 0), payload.upToSeq),
            };
            state.conversations = copy;
            notifyUnreadCount();
            renderInbox();
          }
        }
        break;
      case 'MESSAGE_DELIVERED':
        if (payload.userId && payload.userId !== state.account.id && Number.isFinite(payload.upToSeq)) {
          let changed = false;
          const prev = deliveredReceiptByConv.get(convId) || 0;
          if (payload.upToSeq > prev) {
            deliveredReceiptByConv.set(convId, payload.upToSeq);
            changed = true;
          }
          if (applyMemberWatermark(convId, 'lastDeliveredSeq', payload.userId, payload.upToSeq)) changed = true;
          if (changed && convId === state.activeConversationId) updateLastOwnReceiptInPlace(convId);
        }
        break;
      case 'USER_TYPING':
        handleTyping(convId, payload);
        break;
      case 'USER_ONLINE':
      case 'USER_OFFLINE': {
        const targetUserId = payload.userId;
        const online = envelope.eventType === 'USER_ONLINE';
        const lastSeenAt = payload.lastSeenAt || envelope.serverTs || new Date().toISOString();
        let changed = false;
        state.conversations = state.conversations.map((conv) => {
          const peer = peerMemberFor(conv);
          if (conv.type === 'DIRECT' && peer && peer.userId === targetUserId) {
            changed = true;
            return { ...conv, peerPresence: { online, lastSeenAt } };
          }
          return conv;
        });
        if (changed) {
          renderInbox();
          renderThreadHeader();
        }
        break;
      }
      case 'CONVERSATION_UPDATED':
        if (convId && (payload.change === 'WALLPAPER_UPDATED' || 'wallpaperKey' in payload)) {
          const nextKey = payload.wallpaperKey ?? null;
          const nextDim = Number.isFinite(Number(payload.wallpaperDim))
            ? Number(payload.wallpaperDim)
            : 0;
          state.conversations = state.conversations.map((conv) => (
            conv.id === convId ? { ...conv, wallpaperKey: nextKey, wallpaperDim: nextDim } : conv
          ));
          if (convId === state.activeConversationId) {
            renderThreadHeader();
          }
        }
        void refreshInbox();
        break;
      case 'LOCATION_LIVE_UPDATED':
        if (convId) {
          const status = String(payload.status || 'ACTIVE').toUpperCase();
          if (status === 'ACTIVE') {
            liveLocationByConv.set(convId, {
              sessionId: payload.sessionId || null,
              userId: payload.userId || null,
              lat: payload.lat,
              lon: payload.lon,
              expiresAt: payload.expiresAt || null,
              status,
            });
          } else {
            liveLocationByConv.delete(convId);
          }
          if (convId === state.activeConversationId) renderThreadHeader();
        }
        break;
      case 'GROUP_CALL_UPDATED':
        if (convId) {
          const participants = Math.max(0, Math.trunc(Number(payload.participants) || 0));
          const active = payload.active === true && participants > 0 && payload.ended !== true;
          const nextParticipants = active ? participants : 0;
          const nextVideo = active && Boolean(payload.video);
          let updated = false;
          state.conversations = state.conversations.map((conv) => {
            if (conv.id !== convId) return conv;
            updated = true;
            return {
              ...conv,
              activeCallParticipants: nextParticipants,
              activeCallVideo: nextVideo,
            };
          });
          if (updated) renderInbox();
          onGroupCallUpdated?.(convId, payload);
        }
        break;
      default:
        break;
    }
  }

  return { handleEnvelope, clearTypingState };
}
