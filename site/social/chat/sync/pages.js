import { sortConversations } from '../domain/messages.js';
import { mergeMemberWatermarks } from '../domain/receipts.js';
import { reconcileInbox } from '../data/repository.js';

export function createPageController({
  state, repository, history, pendingOpenedConvs, threadLoads, failedHistory, readReceiptByConv,
  deliveredReceiptByConv, els, el, tr, thread, inbox, editor, ask, notifyUnreadCount,
  renderThreadHeader, handleChatError,
}) {
  const { messagesByConv, hasOlderByConv } = history;
  const { renderMessages, updateLastOwnReceiptInPlace } = thread;
  const { renderInboxStatus, renderInbox } = inbox;
  const { applyComposerAvailability, setComposerStatus } = editor;

  function applyPeerReceipts(list) {
    for (const conv of list || []) {
      if (!conv?.id) continue;
      const readSeq = Number.isFinite(conv.peerReadSeq)
        ? conv.peerReadSeq
        : (Number.isFinite(conv.peerLastReadSeq) ? conv.peerLastReadSeq : null);
      if (readSeq !== null) {
        const prev = readReceiptByConv.get(conv.id) || 0;
        if (readSeq > prev) readReceiptByConv.set(conv.id, readSeq);
      }
      const deliveredSeq = Number.isFinite(conv.peerDeliveredSeq)
        ? conv.peerDeliveredSeq
        : (Number.isFinite(conv.peerLastDeliveredSeq) ? conv.peerLastDeliveredSeq : null);
      if (deliveredSeq !== null) {
        const prev = deliveredReceiptByConv.get(conv.id) || 0;
        if (deliveredSeq > prev) deliveredReceiptByConv.set(conv.id, deliveredSeq);
      }
    }
  }

  async function loadArchivedConversations({ force = false } = {}) {
    if (!state.enabled || !state.account) return Promise.resolve();
    if (state.archivedFetchPromise) return state.archivedFetchPromise;
    if (state.archivedConversationsLoaded && !force) return Promise.resolve();
    const epoch = state.sessionEpoch;
    state.archivedConversationsLoading = true;
    state.archivedConversationsFailed = false;
    renderInbox();
    const run = (async () => {
      try {
        const data = await repository.list({ archived: true });
        if (epoch !== state.sessionEpoch || !state.account) return;
        const previousById = new Map(state.conversations
          .filter((conv) => conv?.id)
          .map((conv) => [conv.id, conv]));
        const archived = (Array.isArray(data) ? data : [])
          .filter((conv) => conv?.id)
          .map((conv) => ({
            ...mergeMemberWatermarks(previousById.get(conv.id), conv),
            archived: true,
          }));
        const archivedIds = new Set(archived.map((conv) => conv.id));
        const nextById = new Map();
        for (const conv of state.conversations) {
          if (!conv?.archived && !archivedIds.has(conv.id)) nextById.set(conv.id, conv);
        }
        for (const conv of archived) nextById.set(conv.id, conv);
        for (const [pendingId, pendingConv] of pendingOpenedConvs.entries()) {
          if (archivedIds.has(pendingId)) {
            pendingOpenedConvs.delete(pendingId);
          } else if (pendingConv && !nextById.has(pendingId)) {
            nextById.set(pendingId, pendingConv);
          }
        }
        const activeWasResolved = Boolean(state.activeConversationId
          && state.conversations.some((conv) => conv.id === state.activeConversationId));
        state.conversations = sortConversations([...nextById.values()]);
        applyPeerReceipts(archived);
        state.archivedConversationsLoaded = true;
        state.archivedConversationsFailed = false;
        notifyUnreadCount();
        if (state.activeConversationId) {
          renderThreadHeader();
          applyComposerAvailability();
          const activeIsResolved = state.conversations.some((conv) => conv.id === state.activeConversationId);
          if (!activeWasResolved && activeIsResolved) renderMessages({ preserveScroll: true });
          if (activeIsResolved) updateLastOwnReceiptInPlace(state.activeConversationId);
        }
      } catch (error) {
        if (epoch !== state.sessionEpoch) return;
        if (!handleChatError(error)) state.archivedConversationsFailed = true;
      } finally {
        if (epoch === state.sessionEpoch) {
          state.archivedConversationsLoading = false;
          renderInbox();
        }
      }
    })().finally(() => {
      if (state.archivedFetchPromise === run) state.archivedFetchPromise = null;
    });
    state.archivedFetchPromise = run;
    return run;
  }

  function refreshInbox() {
    if (!state.enabled || !state.account) return Promise.resolve();
    if (state.inboxRefreshPromise) return state.inboxRefreshPromise;
    const epoch = state.sessionEpoch;
    state.loadingInbox = true;
    if (!state.inboxLoaded || state.inboxLoadFailed) renderInboxStatus();
    const aiOptOutRevisionAtStart = state.aiOptOutRevision || 0;
    const run = (async () => {
      try {
        const archivedFetch = state.archivedConversationsLoaded
          ? repository.list({ archived: true }).then(
              (archivedData) => ({ ok: true, data: archivedData }),
              (archivedError) => ({ ok: false, error: archivedError }),
            )
          : null;
        const data = await repository.list();
        if (epoch !== state.sessionEpoch || !state.account) return;
        if (!Array.isArray(data)) throw new TypeError('Invalid inbox response');
        let archivedList = null;
        if (archivedFetch) {
          const archivedResult = await archivedFetch;
          if (epoch !== state.sessionEpoch || !state.account) return;
          if (archivedResult.ok) {
            archivedList = Array.isArray(archivedResult.data) ? archivedResult.data : [];
            state.archivedConversationsFailed = false;
          } else {
            if (handleChatError(archivedResult.error)) return;
            state.archivedConversationsFailed = true;
          }
        }
        const byId = new Map();
        const previousById = new Map();
        for (const conv of state.conversations) {
          if (!conv?.id) continue;
          previousById.set(conv.id, conv);
          if (conv.archived) byId.set(conv.id, conv);
        }
        // A confirmed local exclusion can land while this read is in flight.
        // Overlay it so a stale response cannot revert the chat or close Ask.
        const localAiOptOut = (state.aiOptOutRevision || 0) !== aiOptOutRevisionAtStart
          ? new Map(state.conversations.filter(conv => conv?.id)
              .map(conv => [conv.id, Boolean(conv.aiOptOut)]))
          : null;
        const keepLocalAiOptOut = conv => localAiOptOut?.has(conv.id)
          ? { ...conv, aiOptOut: localAiOptOut.get(conv.id) } : conv;
        const keepLocalState = conv => mergeMemberWatermarks(
          previousById.get(conv.id),
          keepLocalAiOptOut(conv),
        );
        for (const conv of data) {
          if (conv?.id) byId.set(conv.id, keepLocalState(conv));
        }
        if (archivedList) {
          for (const [id, conv] of [...byId]) {
            if (conv.archived) byId.delete(id);
          }
          for (const conv of archivedList) {
            if (conv?.id) byId.set(conv.id, { ...keepLocalState(conv), archived: true });
          }
        }
        state.conversations = reconcileInbox([...byId.values()], pendingOpenedConvs);
        applyPeerReceipts(state.conversations);
        state.inboxLoaded = true;
        state.inboxLoadFailed = false;
        notifyUnreadCount();
        if (state.activeConversationId) {
          renderThreadHeader();
          applyComposerAvailability();
          updateLastOwnReceiptInPlace(state.activeConversationId);
        }
      } catch (error) {
        if (epoch !== state.sessionEpoch) return;
        if (!handleChatError(error)) state.inboxLoadFailed = true;
      } finally {
        if (epoch === state.sessionEpoch) {
          state.loadingInbox = false;
          renderInbox();
        }
      }
    })().finally(() => {
      if (state.inboxRefreshPromise === run) state.inboxRefreshPromise = null;
    });
    state.inboxRefreshPromise = run;
    return run;
  }

  async function loadThreadMessages(convId, { beforeSeq = null, fromAsk = false, resume = false } = {}) {
    if (!convId || !state.enabled || !state.account) return false;
    const epoch = state.sessionEpoch;
    const request = Symbol();
    threadLoads.set(convId, request);
    let showedLoading = false;
    if (!beforeSeq && !resume) {
      failedHistory.delete(convId);
      if (els.loadOlderBtn) els.loadOlderBtn.hidden = true;
      const existingCached = messagesByConv.get(convId) || [];
      if (existingCached.length === 0) {
        showedLoading = true;
        const loadingEl = el('p', 'status-message info', tr('loadingMessages'));
        loadingEl.setAttribute('role', 'status');
        els.messagesList?.replaceChildren(loadingEl);
      } else if (convId === state.activeConversationId) {
        renderMessages();
      }
    }
    try {
      const page = await repository.page(convId, beforeSeq);
      if (epoch !== state.sessionEpoch || threadLoads.get(convId) !== request) return false;
      const prevHasOlder = hasOlderByConv.get(convId);
      history.acceptPage(convId, page, beforeSeq);
      const unchanged = !beforeSeq && !showedLoading && prevHasOlder === hasOlderByConv.get(convId)
        && thread.isPainted(messagesByConv.get(convId));

      if (convId === state.activeConversationId) {
        ask.checkSources();
        if (!unchanged) renderMessages({ preserveScroll: Boolean(beforeSeq) });
        else if (els.loadOlderBtn) els.loadOlderBtn.hidden = !hasOlderByConv.get(convId);
      }
      return true;
    } catch (error) {
      if (epoch !== state.sessionEpoch || threadLoads.get(convId) !== request) return false;
      if (handleChatError(error)) return false;
      if (!beforeSeq) {
        failedHistory.add(convId);
        if (convId === state.activeConversationId) renderMessages();
      } else if (!fromAsk && convId === state.activeConversationId) {
        setComposerStatus('historyError');
      }
      return false;
    } finally {
      if (threadLoads.get(convId) === request) threadLoads.delete(convId);
    }
  }

  return { loadArchivedConversations, refreshInbox, loadThreadMessages };
}
