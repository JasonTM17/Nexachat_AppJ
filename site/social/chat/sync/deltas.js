// Matches the Render production cap (nexachat.sync.max-watermarks = 50).
const SYNC_BATCH_LIMIT = 50;
// Bound reaction follow-up pages like the Android sync engine (20 pages) so a
// misbehaving server cannot keep the client looping forever.
const MAX_SYNC_PAGES = 20;

// The legacy server caps response-wide serverTime when an edit or recall page
// is truncated. Across batches each response has its own snapshot, so keep the
// earliest one for the next `since` watermark.
function earlierServerTime(current, candidate) {
  if (typeof candidate !== 'string' || !candidate) return current;
  const candidateMs = Date.parse(candidate);
  if (!Number.isFinite(candidateMs)) return current;
  if (current === undefined) return candidate;
  const currentMs = Date.parse(current);
  return Number.isFinite(currentMs) && currentMs <= candidateMs ? current : candidate;
}

// One in-flight request per session, with a single watermark across batches.
export function createDeltaSync({
  client, messagesByConv, getEpoch, getAccount, getConversations, getActiveId,
  canSync, canRead, mergeMessageIntoList, applyDeletedMessage, applyReactionUpdate,
  handleChatError, acknowledgeRead, notifyUnreadCount, reorderInbox, refreshInbox, renderMessages,
  announceNewMessage = () => {},
  refreshReactions = () => {},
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
      // Every batch and reaction follow-up uses the same starting time; later
      // batches may include changes after the first batch's snapshot, and a
      // later batch may cap serverTime earlier. Do not advance the watermark
      // unless every batch and follow-up page succeeds.
      let pages = watermarks;
      let drained = true;
      for (let round = 0; pages.length > 0; round += 1) {
        if (round >= MAX_SYNC_PAGES) {
          drained = false;
          break;
        }
        const followUps = [];
        for (let i = 0; i < pages.length; i += SYNC_BATCH_LIMIT) {
          const batch = pages.slice(i, i + SYNC_BATCH_LIMIT);
          const res = await client.syncChatDelta({ since, watermarks: batch });
          if (epoch !== getEpoch() || !canSync() || !Array.isArray(res?.deltas)) return;
          deltas.push(...res.deltas);
          nextSyncIso = earlierServerTime(nextSyncIso, res.serverTime);
          const requested = new Map(batch.map((wm) => [wm.conversationId, wm]));
          for (const delta of res.deltas) {
            const cid = delta?.conversationId;
            if (!cid || !Number.isFinite(delta.reactionCursor)) continue;
            const previousWatermark = requested.get(cid);
            if (!previousWatermark) continue;
            // A truncated reaction page returns hasMore + reactionCursor. Echo
            // the cursor on the next page with the same `since`; keep lastSeq
            // at the newest delivered message so nothing is requested twice.
            const lastSeq = (Array.isArray(delta.newMessages) ? delta.newMessages : [])
              .reduce((acc, msg) => (Number.isFinite(msg?.seq) && msg.seq > acc ? msg.seq : acc), previousWatermark.lastSeq);
            followUps.push({ conversationId: cid, lastSeq, reactionCursor: delta.reactionCursor });
          }
        }
        pages = followUps;
      }
      if (nextSyncIso && drained) lastSyncIso = nextSyncIso;
      const activeId = getActiveId();
      const previous = messagesByConv.get(activeId);
      let inboxDirty = false;
      let prefDirty = false;
      let muteChanged = false;
      let maxNewActiveSeq = 0;
      const conversationsById = new Map(getConversations().map((conv) => [conv.id, conv]));
      const reactionRefreshes = new Set();
      for (const delta of deltas) {
        const cid = delta.conversationId;
        if (!cid) continue;
        if (delta.reactionsFullRefresh === true) reactionRefreshes.add(cid);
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
      // `since` was older than the server's reaction retention window, so the
      // partial reaction page cannot repair cached counts: reload history for
      // the affected conversations instead of leaving stale reactions behind.
      for (const cid of reactionRefreshes) {
        if (epoch !== getEpoch() || !canSync()) break;
        try {
          const pending = refreshReactions(cid);
          if (pending && typeof pending.then === 'function') void pending.catch(() => {});
        } catch { /* A refresh failure must not fail the delta sync. */ }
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
