// Pure read-receipt logic shared by the thread view and realtime sync.

const WATERMARK_FIELDS = ['lastReadSeq', 'lastDeliveredSeq'];

function legacyDescriptor(msgSeq, convReadSeq, convDeliveredSeq) {
  if (msgSeq <= convReadSeq) return { key: 'readTag', vars: {} };
  if (msgSeq <= convDeliveredSeq) return { key: 'deliveredTag', vars: {} };
  return { key: 'sentTag', vars: {} };
}

function memberDisplayName(member, memberFallback, nameFor) {
  const displayName = typeof member?.displayName === 'string' ? member.displayName.trim() : '';
  const fallback = displayName || (typeof memberFallback === 'string' ? memberFallback.trim() : '');
  const labeled = typeof nameFor === 'function'
    ? nameFor(member?.userId, fallback)
    : '';
  if (typeof labeled === 'string' && labeled.trim()) return labeled.trim();
  if (fallback) return fallback;
  return typeof member?.userId === 'string' ? member.userId : '';
}

export function buildReceiptDescriptor({
  conv,
  accountId,
  msgSeq,
  convReadSeq = 0,
  convDeliveredSeq = 0,
  memberFallback = '',
  nameFor,
} = {}) {
  if (!Number.isFinite(msgSeq)) return null;
  const readSeq = Number.isFinite(convReadSeq) ? convReadSeq : 0;
  const deliveredSeq = Number.isFinite(convDeliveredSeq) ? convDeliveredSeq : 0;
  const members = Array.isArray(conv?.members)
    ? conv.members.filter((member) => member && member.userId !== accountId)
    : [];

  if (conv?.type === 'GROUP') {
    const visible = members.filter((member) => Number.isFinite(member.lastReadSeq));
    if (visible.length > 0) {
      const seen = [];
      const unseen = [];
      for (const member of visible) {
        const name = memberDisplayName(member, memberFallback, nameFor);
        if (member.lastReadSeq >= msgSeq) seen.push(name);
        else unseen.push(name);
      }
      if (seen.length && unseen.length) {
        return {
          key: 'receiptSeenAndUnseen',
          vars: { seen: seen.join(', '), unseen: unseen.join(', ') },
        };
      }
      if (seen.length) return { key: 'receiptSeenNames', vars: { names: seen.join(', ') } };
      return { key: 'receiptUnseenNames', vars: { names: unseen.join(', ') } };
    }
  } else if (conv?.type === 'DIRECT') {
    const peer = members[0];
    if (peer && Number.isFinite(peer.lastReadSeq) && peer.lastReadSeq >= msgSeq) {
      const base = typeof peer.displayName === 'string' ? peer.displayName.trim() : '';
      const labeled = typeof nameFor === 'function' ? nameFor(peer.userId, base) : '';
      const name = typeof labeled === 'string' && labeled.trim() ? labeled.trim() : base;
      if (name) return { key: 'receiptSeenBy', vars: { name } };
      return { key: 'readTag', vars: {} };
    }
  }
  return legacyDescriptor(msgSeq, readSeq, deliveredSeq);
}

// Advance a member's watermark only when it is already visible (finite) on the
// conversation row. Hidden receipts (null/undefined) are never revealed.
export function updateMemberWatermark(conv, { accountId, userId, field, upToSeq } = {}) {
  if (!conv || !Array.isArray(conv.members)) return conv;
  if (!userId || userId === accountId) return conv;
  if (!WATERMARK_FIELDS.includes(field) || !Number.isFinite(upToSeq)) return conv;
  const index = conv.members.findIndex((member) => member && member.userId === userId);
  if (index === -1) return conv;
  const member = conv.members[index];
  const prev = member[field];
  if (!Number.isFinite(prev)) return conv;
  const next = Math.max(prev, upToSeq);
  if (next === prev) return conv;
  const members = [...conv.members];
  members[index] = { ...member, [field]: next };
  return { ...conv, members };
}

// Inbox reads can race realtime watermarks. Keep the higher visible value when
// both rows expose a finite watermark; a hidden incoming value still hides it.
export function mergeMemberWatermarks(previous, incoming) {
  if (!previous || !incoming) return incoming;
  if (!Array.isArray(previous.members) || !Array.isArray(incoming.members)) return incoming;
  const previousById = new Map();
  for (const member of previous.members) {
    if (member?.userId) previousById.set(member.userId, member);
  }
  if (!previousById.size) return incoming;
  let changed = false;
  const members = incoming.members.map((member) => {
    const prev = member?.userId ? previousById.get(member.userId) : null;
    if (!prev) return member;
    let next = member;
    for (const field of WATERMARK_FIELDS) {
      if (Number.isFinite(member[field]) && Number.isFinite(prev[field]) && prev[field] > member[field]) {
        if (next === member) next = { ...member };
        next[field] = prev[field];
        changed = true;
      }
    }
    return next;
  });
  return changed ? { ...incoming, members } : incoming;
}
