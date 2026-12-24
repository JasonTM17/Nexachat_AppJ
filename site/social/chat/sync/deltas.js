// Matches the Render production cap (nexachat.sync.max-watermarks = 50).
const SYNC_BATCH_LIMIT = 50;

// One in-flight request per session, with a single watermark across batches.
export function createDeltaSync({
  client, messagesByConv, getEpoch, getAccount, getConversations, getActiveId,
  canSync, canRead, mergeMessageIntoList, applyDeletedMessage, applyReactionUpdate,
  handleChatError, acknowledgeRead, notifyUnreadCount, reorderInbox, refreshInbox, renderMessages,
  announceNewMessage = () => {},
}) {
  let lastSyncIso = null;
  let deltaSyncPromise = null;

  function runDeltaSync() {
    if (!canSync() || !getConversations().length) return Promise.resolve();
    if (!deltaSyncPromise) {
      const request = syncDeltas().finally(() => {
        if (deltaSyncPromise === request) deltaSyncPromise = null;
      });
      deltaSyncPromise = request;
    }
    return deltaSyncPromise;
  }

  async function syncDeltas() {
    const epoch = getEpoch();
    const watermarks = [];
    for (const conv of getConversations()) {
      if (!conv?.id) continue;
      const cached = messagesByConv.get(conv.id) || [];
      const maxLocalSeq = cached.reduce((acc, m) => (Number.isFinite(m.seq) && m.seq > acc ? m.seq : acc), 0);
      watermarks.push({
        conversationId: conv.id,
        lastSeq: Math.max(maxLocalSeq, Number(conv.lastMessage?.seq || 0)),
      });
    }
    if (!watermarks.length) return;
    try {
      const since = lastSyncIso || undefined;
      const deltas = [];
      let nextSyncIso;
      // Every batch uses the same starting time. Do not advance it unless all batches succeed.
      for (let i = 0; i < watermarks.length; i += SYNC_BATCH_LIMIT) {
        const res = await client.syncChatDelta({
          since,
          watermarks: watermarks.slice(i, i + SYNC_BATCH_LIMIT),
        });
        if (epoch !== getEpoch() || !canSync() || !Array.isArray(res?.deltas)) return;
        deltas.push(...res.deltas);
        if (i === 0) nextSyncIso = res.serverTime;
      }
      // Later batches may include changes after the first batch's snapshot.
      if (nextSyncIso) lastSyncIso = nextSyncIso;
      const activeId = getActiveId();
      const previous = messagesByConv.get(activeId);
      let inboxDirty = false;
      let prefDirty = false;
      let muteChanged = false;
      let maxNewActiveSeq = 0;
      const conversationsById = new Map(getConversations().map((conv) => [conv.id, conv]));
      for (const delta of deltas) {
        const cid = delta.conversationId;
        if (!cid) continue;
        const conv = conversationsById.get(cid);
        if (conv && (typeof delta.muted === 'boolean' || typeof delta.archived === 'boolean' || typeof delta.pinned === 'boolean')) {
          // The server includes current preferences even on an empty sync.
          const orderChanged = (typeof delta.pinned === 'boolean' && delta.pinned !== Boolean(conv.pinned))
            || (delta.pinnedAt !== undefined && delta.pinnedAt !== (conv.pinnedAt ?? null))
            || (typeof delta.archived === 'boolean' && delta.archived !== Boolean(conv.archived));
          if (typeof delta.muted === 'boolean') {
            muteChanged ||= Boolean(conv.muted) !== delta.muted;
            conv.muted = delta.muted;
          }
          if (delta.mutedUntil !== undefined) conv.mutedUntil = delta.mutedUntil;
          if (typeof delta.archived === 'boolean') conv.archived = delta.archived;
          if (typeof delta.pinned === 'boolean') conv.pinned = delta.pinned;
          if (delta.pinnedAt !== undefined) conv.pinnedAt = delta.pinnedAt;
          prefDirty ||= orderChanged;
        }
        if (Array.isArray(delta.newMessages)) {
          const myId = getAccount()?.id;
          for (const msg of delta.newMessages) {
            const { inserted } = mergeMessageIntoList(cid, msg);
            if (cid === activeId) {
              if (msg?.senderId !== myId && Number.isFinite(msg?.seq) && msg.seq > maxNewActiveSeq) {
                maxNewActiveSeq = msg.seq;
              }
            }
            if (inserted) {
              inboxDirty = true;
              if (msg?.senderId !== myId) announceNewMessage(cid, msg);
            }
          }
        }
        if (Array.isArray(delta.editedMessages)) {
          for (const msg of delta.editedMessages) {
            mergeMessageIntoList(cid, msg);
          }
        }
        if (Array.isArray(delta.changes)) {
          for (const msg of delta.changes) {
            if (msg?.deletedAt) {
              applyDeletedMessage(cid, { messageId: msg.id, deletedAt: msg.deletedAt, seq: msg.seq }, { render: false });
            } else {
              mergeMessageIntoList(cid, msg);
              if (cid === activeId && msg?.senderId !== getAccount().id && Number.isFinite(msg?.seq) && msg.seq > maxNewActiveSeq) {
                maxNewActiveSeq = msg.seq;
              }
            }
            inboxDirty = true;
          }
        }
        if (Array.isArray(delta.deletedMessageIds)) {
          for (const mid of delta.deletedMessageIds) {
            const { resolvedSeq } = applyDeletedMessage(cid, { messageId: mid }, { render: false });
            if (!resolvedSeq) inboxDirty = true;
          }
        }
        if (Array.isArray(delta.reactionUpdates)) {
          for (const r of delta.reactionUpdates) {
            applyReactionUpdate(cid, r, { render: false });
          }
        }
      }
      if (prefDirty && !inboxDirty) {
        reorderInbox();
      } else if (muteChanged && !inboxDirty) {
        notifyUnreadCount();
      }
      // Apply recalls immediately, even when the inbox request is slow.
      if (activeId && epoch === getEpoch() && getActiveId() === activeId && previous !== messagesByConv.get(activeId)) {
        renderMessages({ incoming: true });
      }
      if (inboxDirty) {
        await refreshInbox();
      }
      if (
        maxNewActiveSeq > 0
        && epoch === getEpoch()
        && getActiveId() === activeId
        && canRead()
      ) {
        void acknowledgeRead(activeId, maxNewActiveSeq);
      }
    } catch (error) {
      if (epoch !== getEpoch()) return;
      handleChatError(error);
    }
  }

  function reset() {
    lastSyncIso = null;
    deltaSyncPromise = null;
  }

  return { runDeltaSync, reset };
}
