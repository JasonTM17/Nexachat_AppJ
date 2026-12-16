export function safeTimestampMs(isoOrNum) {
  if (typeof isoOrNum === 'number' && Number.isFinite(isoOrNum)) {
    return isoOrNum;
  }
  const parsed = Date.parse(isoOrNum);
  return Number.isFinite(parsed) ? parsed : 0;
}

export function sortConversations(items) {
  return [...items].sort((a, b) => {
    const aPinned = Boolean(a.pinned);
    const bPinned = Boolean(b.pinned);
    if (aPinned !== bPinned) {
      return aPinned ? -1 : 1;
    }
    if (aPinned && bPinned) {
      const pDiff = safeTimestampMs(b.pinnedAt) - safeTimestampMs(a.pinnedAt);
      if (pDiff !== 0) return pDiff;
    }
    const aTime = safeTimestampMs(a.lastMessage?.createdAt || a.pinnedAt || 0);
    const bTime = safeTimestampMs(b.lastMessage?.createdAt || b.pinnedAt || 0);
    return bTime - aTime;
  });
}

export function sortMessages(messages) {
  return [...messages].sort((a, b) => {
    const aSeq = Number.isFinite(a.seq) ? a.seq : Number.MAX_SAFE_INTEGER;
    const bSeq = Number.isFinite(b.seq) ? b.seq : Number.MAX_SAFE_INTEGER;
    if (aSeq !== bSeq) return aSeq - bSeq;
    const tDiff = safeTimestampMs(a.createdAt) - safeTimestampMs(b.createdAt);
    if (tDiff !== 0) return tDiff;
    return String(a.id || '').localeCompare(String(b.id || ''));
  });
}

export function isEncryptedConversation(conv) {
  return Boolean(conv && (conv.e2eeEnabled === true || conv.encryption));
}

export function isEncryptedMessage(msg) {
  return Boolean(msg && (msg.encryption || (Array.isArray(msg.e2eeEnvelopes) && msg.e2eeEnvelopes.length > 0)));
}

export function normalizeReactions(rawReactions, currentUserId) {
  if (!Array.isArray(rawReactions)) return [];
  return rawReactions
    .filter((entry) => entry && typeof entry.emoji === 'string' && Number(entry.count) > 0)
    .map((entry) => {
      const userIds = Array.isArray(entry.userIds) ? entry.userIds : null;
      const byMe = typeof entry.byMe === 'boolean'
        ? entry.byMe
        : Boolean(currentUserId && userIds && userIds.includes(currentUserId));
      return {
        emoji: entry.emoji,
        count: Number(entry.count),
        byMe,
      };
    });
}

// Message DTOs are JSON. Compare values independent of object key order.
export function sameValue(a, b) {
  if (a === b) return true;
  if (!a || !b || typeof a !== 'object' || typeof b !== 'object' || Array.isArray(a) !== Array.isArray(b)) return false;
  const keys = Object.keys(a);
  return keys.length === Object.keys(b).length
    && keys.every((key) => Object.hasOwn(b, key) && sameValue(a[key], b[key]));
}

export function mergeMessage(list, message) {
  const byId = list.findIndex((m) => m.id === message.id);
  const idx = byId < 0 && message.clientMessageId
    ? list.findIndex((m) => m.clientMessageId === message.clientMessageId)
    : byId;
  const previous = list[idx];
  const updated = { ...previous, ...message, optimistic: false, failed: false };
  if (previous && sameValue(previous, updated)) return { items: list, inserted: false };
  const next = [...list];
  next[idx < 0 ? list.length : idx] = updated;
  return { items: sortMessages(next), inserted: idx < 0, previous };
}
