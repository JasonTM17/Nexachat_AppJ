export function bindChatControls({
  state, win, els, history, threadLoads, inbox, callController, setActiveMobileView,
  clearActivePresence, renderInbox, refreshInbox, loadThreadMessages,
}) {
  const { nextBeforeSeqByConv, messagesByConv } = history;
  const { focusInbox } = inbox;

  // Wire DOM event listeners.
  els.filterAll?.addEventListener('click', () => {
    state.filterMode = 'all';
    renderInbox();
  });
  els.filterUnread?.addEventListener('click', () => {
    state.filterMode = 'unread';
    renderInbox();
  });
  els.searchInput?.addEventListener('input', () => {
    state.searchTerm = els.searchInput.value || '';
    renderInbox();
  });
  els.inboxRetry?.addEventListener('click', () => {
    els.searchInput?.focus?.();
    void refreshInbox();
  });
  els.backBtn?.addEventListener('click', () => {
    state.threadSelection += 1;
    setActiveMobileView('inbox');
    clearActivePresence();
    if (win?.location?.hash !== '#chat') {
      win?.history?.replaceState?.(win.history.state, '', '#chat');
    }
    focusInbox(state.activeConversationId);
  });
  els.loadOlderBtn?.addEventListener('click', () => {
    if (!state.activeConversationId || threadLoads.has(state.activeConversationId)) return;
    const cursor = nextBeforeSeqByConv.get(state.activeConversationId);
    const list = messagesByConv.get(state.activeConversationId) || [];
    const firstSeq = Number.isFinite(cursor) ? cursor : list.find((m) => Number.isFinite(m.seq))?.seq;
    if (firstSeq) {
      void loadThreadMessages(state.activeConversationId, { beforeSeq: firstSeq });
    }
  });
  els.callAudioBtn?.addEventListener('click', () => {
    if (state.activeConversationId) void callController.startCall(state.activeConversationId, 'AUDIO');
  });
  els.callVideoBtn?.addEventListener('click', () => {
    if (state.activeConversationId) void callController.startCall(state.activeConversationId, 'VIDEO');
  });
}
