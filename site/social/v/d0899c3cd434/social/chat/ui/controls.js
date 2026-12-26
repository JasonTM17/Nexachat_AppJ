export function bindChatControls({
  state, win, els, history, threadLoads, inbox, callController, groupInfo, setActiveMobileView,
  loadArchivedConversations, archive, clearActivePresence, renderInbox, refreshInbox, loadThreadMessages,
}) {
  const { nextBeforeSeqByConv, messagesByConv } = history;
  const { focusInbox } = inbox;

  function setFilterMode(mode) {
    state.filterMode = ['all', 'unread', 'archived', 'groups'].includes(mode) ? mode : 'all';
    if (state.filterMode === 'archived' && !state.archivedConversationsLoaded && !state.archivedConversationsLoading
        && state.enabled && state.account) {
      void loadArchivedConversations();
      return;
    }
    renderInbox();
  }

  els.filterAll?.addEventListener('click', () => {
    setFilterMode('all');
  });
  els.filterUnread?.addEventListener('click', () => {
    setFilterMode('unread');
  });
  els.filterArchived?.addEventListener('click', () => {
    setFilterMode('archived');
  });
  els.filterGroups?.addEventListener('click', () => {
    setFilterMode('groups');
  });
  els.archiveBtn?.addEventListener('click', () => void archive.toggleArchiveConversation(state.activeConversationId));
  els.searchInput?.addEventListener('input', () => {
    state.searchTerm = els.searchInput.value || '';
    renderInbox();
  });
  els.inboxRetry?.addEventListener('click', () => {
    els.searchInput?.focus?.();
    if (state.filterMode === 'archived' && state.archivedConversationsFailed && !state.inboxLoadFailed) {
      void loadArchivedConversations({ force: true });
    } else {
      void refreshInbox();
    }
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
    const conv = state.conversations.find((c) => c.id === state.activeConversationId);
    if (!conv) return;
    if (String(conv.type || '').toUpperCase() === 'GROUP') groupInfo?.startCall?.(false);
    else void callController.startCall(conv.id, 'AUDIO');
  });
  els.callVideoBtn?.addEventListener('click', () => {
    const conv = state.conversations.find((c) => c.id === state.activeConversationId);
    if (!conv) return;
    if (String(conv.type || '').toUpperCase() === 'GROUP') groupInfo?.startCall?.(true);
    else void callController.startCall(conv.id, 'VIDEO');
  });
  els.groupInfoBtn?.addEventListener('click', () => {
    groupInfo?.open?.();
  });
}
