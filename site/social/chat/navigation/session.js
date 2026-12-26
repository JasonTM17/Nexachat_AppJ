export function createChatSession({
  groupInfo,
  groupCallBanner,
  groupCallAlert,
  pins, archive, settings, convBots, contacts,
  state, win, els, tr, friends, groupPicker, ask, wallpaper, callController, header, inbox,
  thread, media, editor, direct, locationShare, sync, history, connection, threadLoads,
  failedHistory, submitting, pendingOpenedConvs, typingByConv, readReceiptByConv,
  deliveredReceiptByConv, liveLocationByConv, clearActivePresence, clearTypingState,
  setActiveMobileView, clearStatus, updateSyncBadge, notifyUnreadCount, refreshInbox, renderInbox,
  renderThreadHeader, renderMessages,
}) {
  const { disconnectStomp, ensureStompConnected } = connection;
  const { closeImageLightbox, revokeAttachmentUrls } = media;
  const { toggleAttachMenu } = editor;
  const { toggleNewDmPanel } = direct;
  const { closeLocationDialog } = locationShare;

  function setSignedIn(user) {
    if (!user) {
      clear();
      return;
    }
    const switchedAccount = Boolean(state.account && state.account.id !== user.id);
    if (switchedAccount) clear();
    if (!state.account) state.sessionEpoch += 1;
    state.account = user;
    // clear() detaches the pagehide listener; make sure a fresh sign-in
    // re-attaches it exactly once.
    attachPageHideListener();
    if (els.workspaceSection) els.workspaceSection.hidden = !(state.enabled && state.activeView === 'chat');
    state.inboxLoaded = false;
    state.inboxLoadFailed = false;
    direct.invalidateContacts();
    // Chat is lazy-loaded on intent (hover/focus/touch) before the user opens
    // the Messenger view. Hydrate the inbox, contacts and STOMP only once that
    // view is actually requested so an idle feed stays free of chat requests.
    if (state.enabled && state.activeView === 'chat' && !switchedAccount) {
      contacts?.ensure?.();
      void refreshInbox();
      ensureStompConnected();
    }
  }

  function setEnabled(nextEnabled) {
    state.enabled = Boolean(nextEnabled);
    ask.sync(state.lang);
    wallpaper.sync(state.lang);
    if (!state.enabled) {
      settings?.close();
      editor.closeStickers?.();
      friends.close();
      groupPicker.close();
      closeLocationDialog();
      closeImageLightbox();
      callController.clear();
      wallpaper.clear();
      groupInfo?.clear();
      groupCallBanner?.clear();
      groupCallAlert?.clear();
      inbox.closeActions();
      state.threadSelection += 1;
      disconnectStomp();
      if (els.workspaceSection) els.workspaceSection.hidden = true;
      return;
    }
    if (els.workspaceSection) {
      els.workspaceSection.hidden = !(state.account && state.activeView === 'chat');
    }
    groupCallBanner?.sync();
    if (!state.account || state.activeView !== 'chat') return;
    contacts?.ensure?.();
    if (!state.inboxLoaded) {
      void refreshInbox();
    }
    ensureStompConnected();
  }

  function clear() {
    friends.close();
    groupPicker.reset();
    ask.close();
    wallpaper.clear();
    groupCallBanner?.clear();
    groupCallAlert?.clear();
    groupInfo?.clear();
    toggleAttachMenu(false);
    closeLocationDialog();
    closeImageLightbox();
    callController.clear();
    header.clear();
    clearActivePresence();
    liveLocationByConv.clear();
    if (win?.removeEventListener && pageHideHandler) {
      win.removeEventListener('pagehide', pageHideHandler);
    }
    state.sessionEpoch += 1;
    editor.clearStoredDrafts(state.account?.id);
    state.account = null;
    state.conversations = [];
    state.aiOptOutRevision = 0;
    state.activeConversationId = null;
    state.threadSelection += 1;
    setActiveMobileView('inbox');
    state.inboxLoaded = false;
    state.loadingInbox = false;
    state.inboxRefreshPromise = null;
    state.inboxLoadFailed = false;
    pendingOpenedConvs.clear();
    threadLoads.clear();
    failedHistory.clear();
    thread.clear();
    pins.clear();
    archive.clear();
    convBots?.clear?.();
    settings?.sync();
    state.archivedConversationsLoaded = false;
    state.archivedConversationsLoading = false;
    state.archivedConversationsFailed = false;
    state.archivedFetchPromise = null;
    state.searchTerm = '';
    state.filterMode = 'all';
    if (els.searchInput) els.searchInput.value = '';
    for (const tab of [els.filterAll, els.filterUnread, els.filterArchived, els.filterGroups]) {
      if (!tab) continue;
      tab.classList.toggle('is-active', tab === els.filterAll);
      tab.setAttribute('aria-pressed', String(tab === els.filterAll));
    }
    editor.clear();
    submitting.clear();
    direct.invalidateContacts();
    contacts?.clear?.();
    sync.reset();
    history.clear();
    readReceiptByConv.clear();
    deliveredReceiptByConv.clear();
    for (const key of [...typingByConv.keys()]) clearTypingState(key);
    disconnectStomp();
    revokeAttachmentUrls();
    toggleNewDmPanel(false);
    if (els.newSearchInput) els.newSearchInput.value = '';
    if (els.threadTitle) els.threadTitle.textContent = '';
    if (els.threadStatus) {
      els.threadStatus.textContent = '';
      delete els.threadStatus.dataset.online;
    }
    els.threadAvatar?.replaceChildren();
    inbox.clear();
    if (els.messagesList) els.messagesList.replaceChildren();
    if (els.threadActive) els.threadActive.hidden = true;
    if (els.threadEmpty) els.threadEmpty.hidden = false;
    if (els.workspaceSection) els.workspaceSection.hidden = true;
    if (els.inboxEmpty) els.inboxEmpty.hidden = true;
    if (els.filterTabs) els.filterTabs.hidden = true;
    if (els.workspaceSection) {
      els.workspaceSection.dataset.inboxEmpty = 'false';
      els.workspaceSection.dataset.newChat = 'false';
    }
    clearStatus(els.inboxStatus);
    if (els.inboxRetry) els.inboxRetry.hidden = true;
    notifyUnreadCount();
  }

  function setLanguage(nextLang) {
    const next = nextLang === 'en' ? 'en' : 'vi';
    if (state.languageApplied && next === state.lang) return;
    state.languageApplied = true;
    state.lang = next;
    friends.setLanguage(state.lang);
    groupPicker.setLanguage(state.lang);
    groupInfo?.syncLanguage?.();
    convBots?.syncLanguage?.();
    ask.sync(state.lang);
    wallpaper.sync(state.lang);
    callController.syncLanguage();
    groupCallAlert?.render();
    updateSyncBadge();
    els.filterTabs?.setAttribute('aria-label', tr('filterLabel'));
    if (els.searchInput) {
      els.searchInput.placeholder = tr('searchPlaceholder');
      els.searchInput.setAttribute('aria-label', tr('searchLabel'));
    }
    if (els.newSearchInput) {
      els.newSearchInput.placeholder = tr('newSearchPlaceholder');
      els.newSearchInput.setAttribute('aria-label', tr('newSearchLabel'));
    }
    if (els.messageInput) {
      els.messageInput.placeholder = tr('composerPlaceholder');
      els.messageInput.setAttribute('aria-label', tr('composerLabel'));
    }
    direct.translate();
    editor.translate();
    pins.translate();
    media.translate();
    if (els.filterArchived) els.filterArchived.textContent = tr('filterArchived');
    if (els.filterGroups) els.filterGroups.textContent = tr('filterGroups');
    if (els.workspaceSection && state.enabled && state.account) {
      renderInbox();
      if (state.activeConversationId) {
        renderThreadHeader();
        renderMessages({ preserveScroll: true });
      }
    }
  }

  const pageHideHandler = () => {
    editor.flushDraft?.();
    ask.close();
    wallpaper.close();
    groupCallBanner?.clear();
    groupCallAlert?.clear();
    groupInfo?.clear();
    inbox.closeActions();
    closeImageLightbox();
    callController.handlePageHide();
    clearActivePresence({ keepalive: true });
  };
  // Idempotent: re-attaching after a clear() must not stack duplicate listeners.
  function attachPageHideListener() {
    if (!win?.addEventListener || !pageHideHandler) return;
    win.removeEventListener?.('pagehide', pageHideHandler);
    win.addEventListener('pagehide', pageHideHandler);
  }
  attachPageHideListener();

  return { setSignedIn, setEnabled, setLanguage, clear };
}
