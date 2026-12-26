export function createViewController({
  groupInfo,
  settings, pins, loadArchivedConversations,
  state, doc, win, els, friends, groupPicker, ask, wallpaper, editor, thread, locationShare,
  connection, messagesByConv, clearActivePresence, reportActivePresence, isNarrowViewport,
  setActiveMobileView, renderThreadHeader, renderInbox, renderMessages, openConversation,
  refreshInbox, runDeltaSync, acknowledgeRead, notifyUnreadCount, onViewChange, groupCallBanner,
  contacts,
}) {
  const { ensureStompConnected, stopSyncPoll, scheduleSyncPoll } = connection;
  const { toggleAttachMenu } = editor;
  const { closeLocationDialog } = locationShare;

  function setActiveView(view, { initialConversationId = null, openingDirect = false } = {}) {
    const previousView = state.activeView;
    state.activeView = view === 'chat' ? 'chat' : 'feed';
    if (state.activeView !== 'chat') {
      pins.setThreadActionStatus(null);
      settings?.close();
      friends.close();
      groupPicker.close();
      editor.closeStickers?.();
      ask.close();
      wallpaper.close();
      groupInfo?.close();
      toggleAttachMenu(false);
      closeLocationDialog();
      state.threadSelection += 1;
      clearActivePresence();
    }
    if (els.workspaceSection) {
      els.workspaceSection.hidden = !(state.enabled && Boolean(state.account) && state.activeView === 'chat');
    }
    onViewChange(state.activeView);
    groupCallBanner?.sync();
    if (!state.enabled || !state.account) return;

    if (state.activeView === 'chat') {
      contacts?.ensure?.();
      if (state.inboxLoaded) renderInbox();
      ensureStompConnected();
      if (!initialConversationId && previousView === 'chat' && state.mobileView === 'thread') {
        // Re-clicking Messages only collapses the thread on a narrow (phone)
        // viewport; on desktop the open thread, read acks and optimistic
        // sends must keep working.
        if (isNarrowViewport()) {
          state.threadSelection += 1;
          clearActivePresence();
          setActiveMobileView('inbox');
          if (typeof win?.location?.hash === 'string' && win.location.hash.startsWith('#chat/')) {
            win?.history?.replaceState?.(win.history.state, '', '#chat');
          }
        }
      }
      const openTarget = initialConversationId && (previousView !== 'chat'
        || state.activeConversationId !== initialConversationId || state.mobileView !== 'thread');
      if (openTarget) {
        const epoch = state.sessionEpoch;
        const selection = ++state.threadSelection;
        const current = () => epoch === state.sessionEpoch && selection === state.threadSelection && state.enabled;
        const openTargetThread = async () => {
          if (!state.inboxLoaded) await refreshInbox();
          if (!current()) return;
          if (!state.conversations.some((conv) => conv.id === initialConversationId)) {
            await loadArchivedConversations({ force: true });
          }
          if (!current()) return;
          if (state.conversations.some((conv) => conv.id === initialConversationId)) {
            void openConversation(initialConversationId);
          } else {
            setActiveMobileView('inbox');
            if (typeof win?.location?.hash === 'string' && win.location.hash.startsWith('#chat/')) {
              win?.history?.replaceState?.(win.history.state, '', '#chat');
            }
          }
        };
        void openTargetThread();
      } else if (!state.inboxLoaded) {
        void refreshInbox();
      } else {
        if (!openingDirect && previousView !== 'chat' && state.activeConversationId && state.mobileView === 'thread') {
          // Feed can receive STOMP events while the thread is hidden. The
          // cache uses copy-on-write, so unchanged rows can keep their DOM.
          renderThreadHeader();
          if (!thread.isPainted(messagesByConv.get(state.activeConversationId))) renderMessages();
          reportActivePresence(state.activeConversationId);
          const msgs = messagesByConv.get(state.activeConversationId) || [];
          const maxSeq = msgs.reduce((max, m) => (Number.isFinite(m.seq) && m.seq > max ? m.seq : max), 0);
          if (maxSeq > 0) void acknowledgeRead(state.activeConversationId, maxSeq);
          const convIdx = state.conversations.findIndex((c) => c.id === state.activeConversationId);
          if (convIdx !== -1 && Number(state.conversations[convIdx].unreadCount || 0) > 0) {
            const copy = [...state.conversations];
            copy[convIdx] = { ...copy[convIdx], unreadCount: 0 };
            state.conversations = copy;
            notifyUnreadCount();
            renderInbox();
          }
        }
        if (!initialConversationId) {
          void runDeltaSync();
        }
      }
      if (!connection.connected()) {
        scheduleSyncPoll();
      }
    } else {
      stopSyncPoll();
    }
  }

  function setForeground(isForeground) {
    state.pageForeground = Boolean(isForeground);
    groupCallBanner?.sync();
    if (!state.enabled || !state.account) return;
    if (!state.pageForeground) {
      stopSyncPoll();
      clearActivePresence();
      return;
    }
    if (state.activeView === 'chat') {
      contacts?.ensure?.();
      if (state.inboxLoaded) renderInbox();
      ensureStompConnected();
      if (state.mobileView === 'thread' && state.activeConversationId && doc.hidden !== true) {
        reportActivePresence(state.activeConversationId);
        const idx = state.conversations.findIndex((c) => c.id === state.activeConversationId);
        if (idx !== -1 && Number(state.conversations[idx].unreadCount || 0) > 0) {
          const msgs = messagesByConv.get(state.activeConversationId) || [];
          const latestSeq = msgs.reduce((max, m) => (Number.isFinite(m.seq) && m.seq > max ? m.seq : max), 0);
          const copy = [...state.conversations];
          copy[idx] = { ...copy[idx], unreadCount: 0 };
          state.conversations = copy;
          notifyUnreadCount();
          renderInbox();
          if (latestSeq > 0) void acknowledgeRead(state.activeConversationId, latestSeq);
        }
      }
      void runDeltaSync();
    } else if (state.inboxLoaded) {
      // Focus reconciliation only refreshes an inbox the member has opened;
      // intent-prefetching the chat module must not fetch before Chat opens.
      void refreshInbox();
    }
  }

  return { setActiveView, setForeground };
}
