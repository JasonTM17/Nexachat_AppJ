import { sortConversations } from '../domain/messages.js';

export function createConversationController({
  preferences, pins,
  state, win, els, repository, history, pendingOpenedConvs, threadLoads, failedHistory, editor, ask,
  wallpaper, locationShare, thread, connection, tr, showStatus, handleChatError, renderInbox,
  renderThreadHeader, loadThreadMessages, acknowledgeRead, reportActivePresence, setActiveView,
  onMobileViewChange,
}) {
  const { messagesByConv, hasOlderByConv } = history;
  const { toggleAttachMenu, getDraft, setDraft, applyComposerAvailability } = editor;
  const { closeLocationDialog } = locationShare;

  function setActiveMobileView(view) {
    if (view !== 'thread') {
      editor.closeStickers?.();
      ask.close();
      wallpaper.close();
      closeLocationDialog();
    }
    state.mobileView = view;
    if (els.workspaceSection) els.workspaceSection.dataset.chatView = view;
    onMobileViewChange?.(view);
  }

  function isNarrowViewport() {
    return Boolean(win?.matchMedia?.('(max-width: 860px)')?.matches);
  }

  function isThreadVisible() {
    return state.enabled && state.account && state.activeView === 'chat' && state.activeConversationId
      && (state.mobileView === 'thread' || !isNarrowViewport());
  }

  async function openConversation(convId) {
    if (!convId || !state.enabled || !state.account) return;
    preferences?.restore(convId);
    toggleAttachMenu(false);
    const epoch = state.sessionEpoch;
    const selection = ++state.threadSelection;
    const targetHash = `#chat/${encodeURIComponent(convId)}`;
    if (convId === state.activeConversationId && state.mobileView === 'thread' && hasOlderByConv.has(convId)
        && !threadLoads.has(convId) && !failedHistory.has(convId) && win?.location?.hash === targetHash) {
      void pins.loadConversationPins(convId);
      if (els.messageInput && !els.messageInput.disabled) {
        els.messageInput.focus?.();
      }
      return;
    }
    const prevId = state.activeConversationId;
    // Back hides the phone thread. Revalidate silently because STOMP may
    // have delivered a later event while an intermediate message was missed.
    const resume = prevId === convId && state.mobileView === 'inbox'
      && hasOlderByConv.has(convId) && !threadLoads.has(convId) && !failedHistory.has(convId);
    setActiveMobileView('thread');
    if (els.threadEmpty) els.threadEmpty.hidden = true;
    if (els.threadActive) els.threadActive.hidden = false;
    if (prevId !== convId) {
      editor.closeStickers?.();
      ask.close();
      wallpaper.close();
      closeLocationDialog();
      const previousDraft = getDraft(prevId);
      state.activeConversationId = convId;
      if (prevId) setDraft(prevId, previousDraft);
      editor.restoreDraft(convId);
    }
    thread.closeReaction();
    pins.setThreadActionStatus(null);
    pins.renderPinnedBanner();
    void pins.loadConversationPins(convId);

    connection.subscribe(prevId, convId);

    if (!resume) renderInbox();
    renderThreadHeader();
    applyComposerAvailability();
    const loaded = await loadThreadMessages(convId, { resume });
    if (epoch !== state.sessionEpoch || selection !== state.threadSelection || !state.enabled) return;
    ask.sync(state.lang);
    const conv = state.conversations.find((c) => c.id === convId);
    const msgs = messagesByConv.get(convId) || [];
    const maxSeq = Math.max(
      Number(conv?.lastMessage?.seq || 0),
      ...msgs.map((m) => (Number.isFinite(m.seq) ? m.seq : 0)),
    );
    if (loaded && maxSeq > 0) {
      void acknowledgeRead(convId, maxSeq);
    }
    if (win?.location && win.location.hash !== targetHash) {
      win.location.hash = targetHash;
    }
    reportActivePresence(convId);
    if (loaded && els.messageInput && !els.messageInput.disabled) {
      els.messageInput.focus?.();
    }
  }

  async function showCreatedConversation(conv) {
    const existing = state.conversations.find((c) => c.id === conv.id);
    const merged = existing ? { ...existing, ...conv } : conv;
    const others = state.conversations.filter((c) => c.id !== conv.id);
    pendingOpenedConvs.set(conv.id, merged);
    state.conversations = sortConversations([merged, ...others]);
    state.inboxLoaded = true;
    await openConversation(conv.id);
  }

  async function openDirectWithUser(userId) {
    if (!state.enabled || !state.account || !userId) return;
    // Resolving a feed shortcut must not resume or acknowledge the last thread.
    const origin = state.activeView;
    const epoch = state.sessionEpoch;
    const selection = ++state.threadSelection;
    try {
      const conv = await repository.openDirect(userId);
      if (epoch !== state.sessionEpoch || selection !== state.threadSelection
          || state.activeView !== origin || !state.enabled || !state.account) return;
      if (!conv?.id) {
        showStatus(origin === 'feed' ? els.feedStatus : els.inboxStatus, tr('openDmFailed'));
        return;
      }
      if (origin === 'feed') setActiveView('chat', { openingDirect: true });
      await showCreatedConversation(conv);
    } catch (error) {
      if (epoch === state.sessionEpoch && selection === state.threadSelection
          && state.activeView === origin && !handleChatError(error)) {
        showStatus(origin === 'feed' ? els.feedStatus : els.inboxStatus, tr('openDmFailed'));
      }
    }
  }

  return { isNarrowViewport, isThreadVisible, setActiveMobileView, openConversation, openDirectWithUser, showCreatedConversation };
}
