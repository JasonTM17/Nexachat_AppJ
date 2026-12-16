import { reconcileInbox } from '../data/repository.js';

export function createPageController({
  state, repository, history, pendingOpenedConvs, threadLoads, failedHistory, readReceiptByConv,
  deliveredReceiptByConv, els, el, tr, thread, inbox, editor, ask, notifyUnreadCount,
  renderThreadHeader, handleChatError,
}) {
  const { messagesByConv, hasOlderByConv } = history;
  const { renderMessages } = thread;
  const { renderInboxStatus, renderInbox } = inbox;
  const { applyComposerAvailability, setComposerStatus } = editor;

  function refreshInbox() {
    if (!state.enabled || !state.account) return Promise.resolve();
    if (state.inboxRefreshPromise) return state.inboxRefreshPromise;
    const epoch = state.sessionEpoch;
    state.loadingInbox = true;
    if (!state.inboxLoaded || state.inboxLoadFailed) renderInboxStatus();
    const run = (async () => {
      try {
        const data = await repository.list();
        if (epoch !== state.sessionEpoch || !state.account) return;
        state.conversations = reconcileInbox(data, pendingOpenedConvs);
        for (const conv of state.conversations) {
          if (Number.isFinite(conv?.peerLastReadSeq)) {
            const prev = readReceiptByConv.get(conv.id) || 0;
            if (conv.peerLastReadSeq > prev) readReceiptByConv.set(conv.id, conv.peerLastReadSeq);
          }
          if (Number.isFinite(conv?.peerLastDeliveredSeq)) {
            const prev = deliveredReceiptByConv.get(conv.id) || 0;
            if (conv.peerLastDeliveredSeq > prev) deliveredReceiptByConv.set(conv.id, conv.peerLastDeliveredSeq);
          }
        }
        state.inboxLoaded = true;
        state.inboxLoadFailed = false;
        notifyUnreadCount();
        if (state.activeConversationId) {
          renderThreadHeader();
          applyComposerAvailability();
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
    if (!beforeSeq && !resume) {
      failedHistory.delete(convId);
      if (els.loadOlderBtn) els.loadOlderBtn.hidden = true;
      const existingCached = messagesByConv.get(convId) || [];
      if (existingCached.length === 0) {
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
      history.acceptPage(convId, page, beforeSeq);
      const unchanged = resume && thread.isPainted(messagesByConv.get(convId));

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

  return { refreshInbox, loadThreadMessages };
}
