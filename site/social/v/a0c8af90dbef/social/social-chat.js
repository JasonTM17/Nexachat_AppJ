import { conversationPreferences } from './chat/data/preferences.js';
import { createConversationSettings } from './chat/ui/conversation-settings.js';
import { createArchive } from './chat/ui/archive.js';
import { bindChatControls } from './chat/ui/controls.js';
import { createGroupInfo } from './chat/people/group-info.js';
import { createGroupCallBanner } from './chat/ui/group-call-banner.js';
import { createGroupCallAlert } from './chat/ui/group-call-alert.js';
import { createChatSession } from './chat/navigation/session.js';
import { createViewController } from './chat/navigation/views.js';
import { createConversationController } from './chat/navigation/conversations.js';
import { createPins } from './chat/sync/pins.js';
import { createPageController } from './chat/sync/pages.js';
import { createChatRepository } from './chat/data/repository.js';
import { createChatContacts } from './chat/data/contacts.js';
import { createChatEvents } from './chat/sync/events.js';
import { createMessageUpdates } from './chat/sync/messages.js';
import { createReceipts } from './chat/sync/receipts.js';
import { ASK_CHROME } from './chat/ui/ask-chrome.js';
import { createNotifications } from './chat/ui/notifications.js';
import { createChatUi } from './chat/ui/helpers.js';
import { SocialSessionError } from './social-client.js';
import { initFriends } from './chat/people/friends.js';
import { initGroupPicker } from './chat/people/group.js';
import { initChatWallpaper } from './social-wallpaper.js';
import { createStompClient } from './social-stomp.js';
import { createConnection } from './chat/sync/connection.js';
import { chatElements } from './chat/ui/elements.js';
import { createThreadHeader } from './chat/ui/header.js';
import { createEditor } from './chat/compose/editor.js';
import { isEncryptedConversation, sortConversations } from './chat/domain/messages.js';
import { createDeltaSync } from './chat/sync/deltas.js';
import { createHistory } from './chat/sync/history.js';
import { createPresence } from './chat/sync/presence.js';
import { createMessageActions } from './chat/compose/actions.js';
import { createDirectPicker } from './chat/people/direct.js';
import { createMediaView } from './chat/ui/media.js';
import { createThreadView } from './chat/ui/thread.js';
import { createInboxView } from './chat/ui/inbox.js';
import { createPresenter, formatCallDurationLabel, parseCallSystemMessage } from './chat/ui/presenter.js';
import { translate } from './chat/ui/labels.js';
import { showChatToast, hideChatToast } from './chat/ui/toast.js';
import { createAskConfirm } from './chat/ui/confirm.js';

export { parseCallSystemMessage };

const MAX_CHAT_ATTACHMENT_BYTES = 25 * 1024 * 1024;
export function initSocialChat({
  document: doc,
  window: win,
  storage,
  client,
  stompFactory = createStompClient,
  makeAvatar,
  makeId = () => (globalThis.crypto?.randomUUID ? globalThis.crypto.randomUUID() : `msg-${Date.now()}-${Math.random().toString(16).slice(2)}`),
  onReportConversation,
  openProfile,
  onUnreadChange = () => {},
  onFriendsChanged = () => {},
  onViewChange = () => {},
  onActivityEvent = () => {},
  onSessionExpired = () => {},
  URLImpl = (win && win.URL) || globalThis.URL,
  FormDataImpl = (win && win.FormData) || globalThis.FormData,
  WebSocketImpl = (win && win.WebSocket) || globalThis.WebSocket,
  setTimer = (fn, ms) => setTimeout(fn, ms),
  clearTimer = (id) => clearTimeout(id),
  setIntervalFn = (fn, ms) => setInterval(fn, ms),
  clearIntervalFn = (id) => clearInterval(id),
  PeerConnectionImpl,
  mediaDevices,
  AudioContextImpl,
  maxAttachmentBytes = MAX_CHAT_ATTACHMENT_BYTES,
  confirmAction,
} = {}) {
  const askConfirm = createAskConfirm(confirmAction, win);
  const state = {
    lang: 'vi',
    languageApplied: false,
    account: null,
    enabled: false,
    activeView: 'feed',
    mobileView: 'inbox',
    pageForeground: true,
    sessionEpoch: 0,
    conversations: [],
    contactsById: new Map(),
    aiOptOutRevision: 0,
    activeConversationId: null,
    threadSelection: 0,
    filterMode: 'all',
    archivedConversationsLoaded: false,
    archivedConversationsLoading: false,
    archivedConversationsFailed: false,
    archivedFetchPromise: null,
    searchTerm: '',
    inboxLoaded: false,
    loadingInbox: false,
    inboxRefreshPromise: null,
    inboxLoadFailed: false,
  };
  const history = createHistory();
  const { messagesByConv } = history;
  const threadLoads = new Map();
  const failedHistory = new Set();
  const pendingOpenedConvs = new Map();
  const typingByConv = new Map(); // convId -> { name, timerId }
  const readReceiptByConv = new Map(); // convId -> maxSeq
  const deliveredReceiptByConv = new Map(); // convId -> maxSeq
  const submitting = new Set();
  const liveLocationByConv = new Map(); // convId -> { sessionId, userId, lat, lon, expiresAt, status }

  const $ = (id) => (doc ? doc.getElementById(id) : null);

  const els = chatElements($);

  const ui = createChatUi({
    doc, makeAvatar,
  });
  const { el, avatarNodeFor, clearStatus, showStatus } = ui;

  // ---- Lazy sub-feature loaders (single-flight) ----
  // Call, group-call, Ask, conversation bots and location compose load on
  // first use so opening the inbox does not pull their modules upfront. The
  // facades keep the same synchronous method surface the chat controllers use.
  let callControllerImpl = null;
  let callControllerLoad = null;
  let groupCallLoad = null;
  let askBridge = null;
  let askLoad = null;
  let askChromeLang = null;
  let askChromeSynced = false;
  let locationShareImpl = null;
  let locationShareLoad = null;
  let convBotsImpl = null;
  let convBotsLoad = null;
  const askTrigger = $('chat-ask-open');
  const askDialog = $('chat-ask');

  function ensureCallController() {
    if (callControllerImpl) return Promise.resolve(callControllerImpl);
    if (!callControllerLoad) {
      callControllerLoad = import('./social-call.js').then(({ initSocialCall }) => {
        if (!callControllerImpl) {
          callControllerImpl = initSocialCall({
            doc,
            win,
            client,
            getAccount: () => state.account,
            getConversation: (convId) => state.conversations.find((c) => c.id === convId) || null,
            getPeerDisplay: (conv) => conversationAvatarTarget(conv, ''),
            makeAvatar: avatarNodeFor,
            sendSignal: (...args) => connection.sendCall(...args),
            isStompConnected: () => connection.connected(),
            onCallEnded: (convId) => refreshAfterCallEnd(convId),
            getLang: () => state.lang,
            PeerConnectionImpl,
            mediaDevices,
            AudioContextImpl,
            randomUUID: () => makeId(),
            setTimer,
            clearTimer,
            setIntervalFn,
            clearIntervalFn,
          });
          callControllerImpl.syncLanguage?.();
        }
        return callControllerImpl;
      }).catch((error) => {
        callControllerLoad = null;
        throw error;
      });
    }
    return callControllerLoad;
  }
  const callController = {
    startCall(convId, media) {
      const epoch = state.sessionEpoch;
      return ensureCallController()
        .then((controller) => (epoch === state.sessionEpoch && state.enabled && state.account
          ? controller.startCall(convId, media) : undefined))
        .catch((error) => { handleChatError(error); });
    },
    handleCallEvent(event) {
      const epoch = state.sessionEpoch;
      return ensureCallController()
        .then((controller) => (epoch === state.sessionEpoch && state.enabled && state.account
          ? controller.handleCallEvent(event) : undefined))
        .catch((error) => { handleChatError(error); });
    },
    handleErrorEvent(error) {
      if (callControllerImpl) callControllerImpl.handleErrorEvent(error);
    },
    handleStompDisconnected() {
      return callControllerImpl?.handleStompDisconnected?.();
    },
    syncLanguage() {
      callControllerImpl?.syncLanguage?.();
    },
    handlePageHide() {
      callControllerImpl?.handlePageHide?.();
    },
    clear() {
      callControllerImpl?.clear();
    },
    hasActiveCall() {
      return Boolean(callControllerImpl?.hasActiveCall?.());
    },
  };

  function startGroupCallLazy(options) {
    const epoch = state.sessionEpoch;
    if (!groupCallLoad) {
      groupCallLoad = import('./group-call.js')
        .then(({ startGroupCall }) => startGroupCall)
        .catch((error) => {
          groupCallLoad = null;
          throw error;
        });
    }
    return groupCallLoad
      .then((startGroupCall) => (epoch === state.sessionEpoch && state.enabled && state.account
        ? startGroupCall(options) : null))
      .catch((error) => {
        handleChatError(error);
        return null;
      });
  }

  function currentAskChat() {
    if (!isThreadVisible()) return null;
    const conv = state.conversations.find((c) => c.id === state.activeConversationId);
    if (!conv || isEncryptedConversation(conv) || failedHistory.has(conv.id)) return null;
    return conv;
  }
  function syncAskChrome(lang) {
    const dict = ASK_CHROME[lang === 'en' ? 'en' : 'vi'];
    if (!askChromeSynced || askChromeLang !== lang) {
      askChromeSynced = true;
      askChromeLang = lang;
      const label = $('chat-ask-label');
      if (label) label.textContent = dict.ask;
      if (askTrigger) {
        askTrigger.title = dict.ask;
        askTrigger.setAttribute('aria-label', dict.ask);
      }
      const result = $('chat-ask-result');
      if (result) {
        result.setAttribute('role', 'region');
        result.setAttribute('aria-label', dict.answerLabel);
      }
      const newQuestion = $('chat-ask-new');
      if (newQuestion) newQuestion.textContent = dict.newQuestion;
    }
    if (askTrigger) askTrigger.hidden = !currentAskChat() || !client.askConversation || !askDialog?.showModal;
  }
  function ensureAskBridge() {
    if (askBridge) return Promise.resolve(askBridge);
    if (!askLoad) {
      askLoad = import('./chat/ui/ask.js').then(({ createAskBridge }) => {
        if (!askBridge) {
          askBridge = createAskBridge({
            state, doc, client, els, history, threadLoads, failedHistory, presenter, handleChatError,
            isThreadVisible, loadThreadMessages, setTimer, clearTimer,
          });
          syncAskChrome(state.lang);
          askBridge.sync(state.lang);
        }
        return askBridge;
      }).catch((error) => {
        askLoad = null;
        throw error;
      });
    }
    return askLoad;
  }
  const ask = {
    sync(lang) {
      syncAskChrome(lang);
      askBridge?.sync(lang);
    },
    close() { askBridge?.close(); },
    invalidate(id) { askBridge?.invalidate(id); },
    checkSources() { askBridge?.checkSources(); },
  };
  askTrigger?.addEventListener('click', () => {
    if (askBridge) return;
    void ensureAskBridge().then((bridge) => {
      bridge.sync(state.lang);
      if (askTrigger && !askTrigger.hidden && !askDialog?.open) askTrigger.click();
    }).catch((error) => { handleChatError(error); });
  });

  function ensureLocationShare() {
    if (locationShareImpl) return Promise.resolve(locationShareImpl);
    if (!locationShareLoad) {
      locationShareLoad = import('./chat/compose/location.js').then(({ createLocationShare }) => {
        if (!locationShareImpl) {
          locationShareImpl = createLocationShare({
            els, tr, client, makeId, submitting, messagesByConv, getAccount, getActiveId, getConversations,
            isEnabled, getEpoch, isThreadVisible, handleChatError, renderMessages, applyIncomingMessage, editor,
          });
        }
        return locationShareImpl;
      }).catch((error) => {
        locationShareLoad = null;
        throw error;
      });
    }
    return locationShareLoad;
  }
  const locationShare = {
    startLocationShare() {
      const convId = state.activeConversationId;
      const epoch = state.sessionEpoch;
      return ensureLocationShare().then((share) => {
        if (epoch !== state.sessionEpoch || convId !== state.activeConversationId || !isThreadVisible()) return;
        share.startLocationShare();
      }).catch((error) => { handleChatError(error); });
    },
    closeLocationDialog() {
      locationShareImpl?.closeLocationDialog?.();
    },
  };

  function ensureConversationBots() {
    if (convBotsImpl) return Promise.resolve(convBotsImpl);
    if (!convBotsLoad) {
      convBotsLoad = import('./chat/ui/bots.js').then(({ createConversationBots }) => {
        if (!convBotsImpl) {
          convBotsImpl = createConversationBots({
            $, el, doc, state, client, handleChatError,
            onInsertCommand: (text) => editor.insertDraftText(text),
          });
          convBotsImpl.syncLanguage?.();
        }
        return convBotsImpl;
      }).catch((error) => {
        convBotsLoad = null;
        throw error;
      });
    }
    return convBotsLoad;
  }
  const convBots = {
    sync() { convBotsImpl?.sync(); },
    syncLanguage() { convBotsImpl?.syncLanguage(); },
    open(opener) {
      return ensureConversationBots().then((impl) => {
        impl.syncLanguage?.();
        impl.open(opener);
      }).catch((error) => { handleChatError(error); });
    },
    clear() { convBotsImpl?.clear(); },
    commandsFor(convId) { return convBotsImpl?.commandsFor?.(convId) || []; },
  };

  // Late-bound callbacks break cycles between events, navigation and page loading.
  const acknowledgeRead = (...args) => receipts.acknowledgeRead(...args);
  const mergeMessageIntoList = (...args) => updates.mergeMessageIntoList(...args);
  const applyIncomingMessage = (...args) => updates.applyIncomingMessage(...args);
  const applyDeletedMessage = (...args) => updates.applyDeletedMessage(...args);
  const applyReactionUpdate = (...args) => updates.applyReactionUpdate(...args);
  const handleEnvelope = (...args) => events.handleEnvelope(...args);
  const clearTypingState = (...args) => events.clearTypingState(...args);
  const refreshInbox = (...args) => pages.refreshInbox(...args);
  const loadThreadMessages = (...args) => pages.loadThreadMessages(...args);
  const isThreadVisible = (...args) => navigation.isThreadVisible(...args);
  const openConversation = (...args) => navigation.openConversation(...args);
  const openDirectWithUser = (...args) => navigation.openDirectWithUser(...args);
  const showCreatedConversation = (...args) => navigation.showCreatedConversation(...args);
  const setActiveView = (...args) => views.setActiveView(...args);

  const getAccount = () => state.account;
  const getEpoch = () => state.sessionEpoch;
  const getActiveId = () => state.activeConversationId;
  const getConversations = () => state.conversations;
  const canRead = () => state.pageForeground && doc?.hidden !== true && state.activeView === 'chat' && state.mobileView === 'thread';
  const contacts = createChatContacts({
    client, state,
    onChange: (options) => handleContactsChange(options),
    onError: (error) => { handleChatError(error); },
  });
  const presenter = createPresenter({
    tr, getAccount,
    aliasFor: (userId, fallback) => contacts.aliasFor(userId, fallback),
  });
  const { conversationAvatarTarget } = presenter;
  const { reportActivePresence, clearActivePresence } = createPresence({
    client, getEpoch, setTimer, clearTimer,
    isActive: (id) => state.enabled && state.account && id && id === state.activeConversationId && canRead(),
  });
  const direct = createDirectPicker({
    client, el, els, tr, setTimer, clearTimer, avatarNodeFor,
    getAccount, getEpoch, handleChatError, openDirectWithUser,
  });
  const { toggleNewDmPanel } = direct;
  let browserStorage = storage;
  try { browserStorage ||= win?.localStorage; } catch { /* Settings show a storage error on use. */ }
  const preferences = conversationPreferences(browserStorage, () => state.account?.id);
  const inbox = createInboxView({
    preferences,
    doc, els, tr, el, avatarNodeFor, clearStatus, showStatus, presenter, openConversation,
    client, win, onReportConversation, refreshInbox, handleChatError, confirm: askConfirm,
    removeLocal(conv) {
      if (submitting.has(conv.id) || !preferences.remove(conv)) return false;
      onRemoveFromInbox(conv.id);
      return true;
    },
    changed: () => { notifyUnreadCount(); renderThreadHeader(); },
    getState: () => state,
  });
  const { renderInbox } = inbox;
  const notifications = createNotifications({
    preferences,
    state, doc, win, els, tr, presenter, messagesByConv, direct, onUnreadChange, setActiveView,
    isThreadVisible,
  });
  const { computeTotalUnread, notifyUnreadCount, announceNewMessage, requestNotificationPermission, promptNotificationPermissionOnce, getActiveAvatarPaths } = notifications;

  const media = createMediaView({
    doc, win, client, URLImpl, setTimer, els, el, tr, getEpoch, showStatus, handleChatError,
  });
  const isEnabled = () => state.enabled;
  let settings;
  const editor = createEditor({
    storage,
    onSendingChange: sending => settings?.syncSending?.(sending),
    els, doc, win, tr, showStatus, clearStatus, maxAttachmentBytes, submitting,
    getActiveId, isEnabled, getAccount, getConversations,
    onTyping: (id) => connection.sendTyping(id),
    handleSubmitComposer: (...args) => actions.handleSubmitComposer(...args),
    startLocationShare: () => locationShare.startLocationShare(),
    getInstalledCommands: () => {
      const convId = getActiveId();
      if (!convBotsImpl) {
        // Slash suggestions are the first bot use: load the bots controller and
        // its silent installed-command prefetch, then re-evaluate the bar.
        if (convId && state.enabled && state.account) {
          void ensureConversationBots()
            .then((impl) => impl.sync())
            .then(() => { editor?.refreshSlashSuggestions?.(); })
            .catch((error) => { handleChatError(error); });
        }
        return [];
      }
      return convBotsImpl.commandsFor(convId) || [];
    },
  });
  const {
    startReply, startEdit, applyComposerAvailability,
    setComposerStatus, setThreadStatus, setComposeActionsDisabled, getDraft, setDraft,
  } = editor;
  const pins = createPins({
    state, client, els, tr, setTimer, clearTimer, history, threadLoads,
    loadThreadMessages, presenter, handleChatError,
    renderMessages: (...args) => thread.renderMessages(...args),
  });
  const thread = createThreadView({
    starMessage: msg => groupInfo.star(msg),
    pins, avatarNodeFor,
    onCallBack: (conv, isVideo) => {
      if (!conv || !state.enabled || !state.account) return;
      if (String(conv.type || '').toUpperCase() === 'GROUP') {
        groupInfo?.startCall?.(Boolean(isVideo), conv.id);
      } else {
        void callController.startCall(conv.id, isVideo ? 'VIDEO' : 'AUDIO');
      }
    },
    doc, els, tr, el, presenter, history, media, threadLoads, failedHistory,
    readReceiptByConv, deliveredReceiptByConv, submitting, openConversation,
    getState: () => ({
      activeConversationId: state.activeConversationId, account: state.account, lang: state.lang,
      conv: state.conversations.find((c) => c.id === state.activeConversationId),
    }),
    startReply, startEdit,
    toggleReaction: (...args) => actions.toggleReaction(...args),
    recallMessage: (msg) => actions.recallMessage(msg),
  });
  const { renderMessages } = thread;
  const actions = createMessageActions({
    client, makeId, getAccount, isEnabled, getEpoch, getConversations, getActiveId,
    messagesByConv, submitting, tr, handleChatError, applyIncomingMessage, applyDeletedMessage,
    applyComposerAvailability, renderMessages, setComposerStatus, setThreadStatus,
    updateReactionRow: (...args) => thread.updateReactionRow(...args),
    setComposeActionsDisabled, getDraft, setDraft,
    promptNotificationPermission: promptNotificationPermissionOnce,
  });
  const sync = createDeltaSync({
    client, messagesByConv, getEpoch, getAccount, getConversations, getActiveId, canRead,
    canSync: () => state.enabled && state.account && state.inboxLoaded,
    mergeMessageIntoList, applyDeletedMessage, applyReactionUpdate,
    handleChatError, acknowledgeRead, notifyUnreadCount, refreshInbox, renderMessages,
    announceNewMessage,
    refreshReactions(convId) {
      // reactionsFullRefresh means `since` predates the server's reaction-event
      // retention window; reload cached history so reactions are re-derived.
      if (!messagesByConv.get(convId)?.length || threadLoads.has(convId)) return;
      void loadThreadMessages(convId, { resume: true });
    },
    reorderInbox() {
      archive.sync();
      settings.sync();
      state.conversations = sortConversations(state.conversations);
      notifyUnreadCount();
      renderInbox();
    },
  });
  function runDeltaSync(options = {}) {
    const activeId = state.activeConversationId;
    if (state.activeView === 'chat' && activeId
        && (options?.refreshPins || !connection.connected() || !pins.hasLoaded(activeId))) {
      void pins.loadConversationPins(activeId);
    }
    return sync.runDeltaSync();
  }

  const connection = createConnection({
    doc, win, client, stompFactory, WebSocketImpl, setTimer, clearTimer,
    isEnabled, getAccount, getActiveId, canPoll: () => state.pageForeground && state.activeView === 'chat',
    updateSyncBadge, runDeltaSync, refreshInbox, handleEnvelope,
    onActivityEvent: (envelope) => onActivityEvent?.(envelope),
    onCall: (event) => callController.handleCallEvent(event),
    onCallError: (error) => callController.handleErrorEvent(error),
    onDisconnected: () => callController.handleStompDisconnected?.(),
  });

  const friends = initFriends({
    $, el, avatar: avatarNodeFor, client, getUser: () => state.enabled && state.account,
    onError: handleChatError,
    onChanged: () => {
      direct.invalidateContacts();
      toggleNewDmPanel(false);
      onFriendsChanged();
      void contacts.refresh();
    },
    openChat: openDirectWithUser,
    openProfile,
    aliasFor: (userId, fallback) => presenter.displayNameFor(userId, fallback),
    aliasOf: (userId) => contacts.aliasOf(userId),
    saveAlias: (userId, aliasName) => contacts.saveAlias(userId, aliasName, { skipFriends: true }),
    ensureContacts: () => { void contacts.ensure(); },
  });

  const groupPicker = initGroupPicker({
    $, el, tr, avatar: avatarNodeFor, client, setTimer, clearTimer,
    getUser: () => state.enabled && state.account,
    onError: handleChatError,
    beforeOpen: () => toggleNewDmPanel(false),
    refreshInbox,
    onCreated: (conv) => {
      state.filterMode = 'all';
      state.searchTerm = '';
      if (els.searchInput) els.searchInput.value = '';
      void showCreatedConversation(conv);
      void refreshInbox();
    },
  });

  let callEndRefreshTimer = null;
  function clearCallEndTimers() {
    if (callEndRefreshTimer !== null) {
      clearTimer(callEndRefreshTimer);
      callEndRefreshTimer = null;
    }
    hideChatToast(doc?.getElementById?.('chat-call-toast'), clearTimer);
  }
  function showGroupCallToast(message) {
    if (!message) return;
    const toast = doc?.getElementById?.('chat-call-toast');
    if (!toast) return;
    showChatToast(toast, message, { durationMs: 3500, setTimer, clearTimer });
  }
  function refreshAfterCallEnd(convId) {
    const epoch = state.sessionEpoch;
    const syncOnce = () => {
      if (!state.enabled || !state.account || state.sessionEpoch !== epoch) return;
      if (convId && convId === state.activeConversationId && !threadLoads.has(convId)) {
        void loadThreadMessages(convId);
      } else {
        void runDeltaSync();
      }
      void refreshInbox();
    };
    syncOnce();
    if (callEndRefreshTimer !== null) {
      clearTimer(callEndRefreshTimer);
      callEndRefreshTimer = null;
    }
    callEndRefreshTimer = setTimer(() => {
      callEndRefreshTimer = null;
      syncOnce();
    }, 900);
  }

  const wallpaper = initChatWallpaper({
    doc,
    win,
    client,
    currentConv: () => state.conversations.find((c) => c.id === state.activeConversationId) || null,
    onConvPatched: (convId, wallpaperKey, wallpaperDim) => {
      state.conversations = state.conversations.map((c) => (
        c.id === convId ? { ...c, wallpaperKey, wallpaperDim } : c
      ));
    },
    onError: handleChatError,
  });

  let groupCallBanner = null;
  let groupCallAlert = null;
  function showGroupCallBusy() {
    pins.setThreadActionStatus('groupCallBusy');
    // The thread status row is only visible in the open thread; when the join
    // came from Feed or the Inbox list, surface the reason in that view's
    // status line as well instead of dismissing silently.
    const target = state.activeView === 'chat'
      ? (isThreadVisible() ? null : els.inboxStatus)
      : els.feedStatus;
    if (target) showStatus(target, tr('groupCallBusy'));
  }
  const groupInfo = createGroupInfo({
    state, doc, win, client, el, els, presenter, avatarNodeFor, onError: handleChatError, callController, confirm: askConfirm,
    startGroupCall: startGroupCallLazy, renderInbox, renderThreadHeader, refreshInbox, notifyUnreadCount, wallpaper, media, pins, makeId,
    onLeave: onRemoveFromInbox,
    onCallChange: () => groupCallBanner?.refresh(),
    onCallEnded: (convId, durationSec) => {
      const msg = durationSec > 0
        ? tr('groupCallEndedWithDuration', { duration: formatCallDurationLabel(durationSec) })
        : tr('groupCallEndedToast');
      showGroupCallToast(msg);
      refreshAfterCallEnd(convId);
    },
    isRealtimeConnected: connection.connected,
    onCallBusy: showGroupCallBusy,
  });
  groupCallBanner = createGroupCallBanner({
    state, doc, win, els, client, tr, isThreadVisible, onError: handleChatError,
    isRealtimeConnected: connection.connected,
    setTimer, clearTimer,
    onJoin: (conversationId, video) => {
      groupCallAlert?.dismissForConversation(conversationId);
      if (state.activeConversationId === conversationId) return groupInfo.startCall(video);
      return false;
    },
    isInRoom: conversationId => groupInfo.isInCall(conversationId),
  });
  groupCallAlert = createGroupCallAlert({
    state, els, el, tr, setTimer, clearTimer,
    onJoin: (conversationId, video, groupName) => groupInfo.startCall(video, conversationId, groupName),
    isInRoom: conversationId => groupInfo.isInCall(conversationId),
    isViewingConversation: conversationId => Boolean(
      conversationId && state.activeView === 'chat'
      && state.activeConversationId === conversationId && isThreadVisible()),
  });
  const header = createThreadHeader({
    els, tr, ask, wallpaper, avatarNodeFor, presenter, typingByConv, liveLocationByConv,
    getState: () => state,
  });
  const archive = createArchive({
    state, client, tr, els, notifyUnreadCount, renderInbox, renderThreadHeader,
    refreshInbox, handleChatError, setThreadActionStatus: pins.setThreadActionStatus,
  });
  settings = createConversationSettings({
    $, el, state, client, preferences, submitting, handleChatError,
    onGroupInfo: () => groupInfo.open(),
    onBots: (opener) => convBots.open(opener),
    onAvatar(id, avatarUrl) {
      state.conversations = state.conversations.map(c => c.id === id ? { ...c, avatarUrl } : c);
      renderInbox();
      renderThreadHeader();
    },
    onRemove: onRemoveFromInbox,
  });
  function onRemoveFromInbox(id) {
      if (state.activeConversationId !== id) return;
      state.threadSelection += 1;
      clearActivePresence();
      connection.subscribe(id, null);
      setActiveMobileView('inbox');
      const draft = getDraft(id);
      state.activeConversationId = null;
      setDraft(id, draft);
      setDraft(null);
      thread.clear();
      els.messagesList?.replaceChildren();
      els.threadActive.hidden = true;
      els.threadEmpty.hidden = false;
      state.searchTerm = '';
      if (els.searchInput) els.searchInput.value = '';
      win?.history?.replaceState?.(win.history.state, '', '#chat');
      renderThreadHeader();
      renderInbox();
      notifyUnreadCount();
      els.searchInput?.focus();
  }
  function renderThreadHeader() {
    header.renderThreadHeader();
    archive.sync();
    groupInfo.sync();
    settings.sync();
    convBots.sync();
    groupCallBanner?.sync();
    if (state.activeView === 'chat' && state.activeConversationId) {
      groupCallAlert?.dismissForConversation(state.activeConversationId);
    }
  }

  function tr(key, vars) { return translate(state.lang, key, vars); }

  function handleContactsChange(options = {}) {
    direct.invalidateContacts();
    groupPicker.invalidateContacts?.();
    if (!options.skipFriends) friends.contactsChanged?.();
    renderInbox();
    renderThreadHeader();
    if (state.activeConversationId) renderMessages({ preserveScroll: true });
  }

  function handleChatError(error) {
    if (error instanceof SocialSessionError) {
      onSessionExpired();
      return true;
    }
    return false;
  }

  function updateSyncBadge(syncStatus = connection.status()) {
    groupCallBanner?.realtimeChanged?.();
    groupInfo?.realtimeChanged?.();
    if (!els.syncStatus) return;
    const key = syncStatus === 'live' ? 'syncLive'
      : syncStatus === 'fallback' ? 'syncFallback'
        : 'syncConnecting';
    els.syncStatus.textContent = tr(key);
    els.syncStatus.dataset.syncState = syncStatus;
  }

  const repository = createChatRepository(client);
  const receipts = createReceipts({
    state, repository, handleChatError, connection, notifyUnreadCount, renderInbox,
  });

  const updates = createMessageUpdates({
    state, doc, messagesByConv, ask, editor, connection, renderMessages, renderInbox,
    renderThreadHeader, notifyUnreadCount, refreshInbox, acknowledgeRead, clearTypingState,
    updateReactionRow: (...args) => thread.updateReactionRow(...args),
    updateEditedRow: (...args) => thread.updateEditedRow(...args),
    replaceRecalledRow: (...args) => thread.replaceRecalledRow(...args),
  });

  const events = createChatEvents({
    groupInfo,
    pins,
    state, typingByConv, readReceiptByConv, deliveredReceiptByConv, liveLocationByConv, setTimer,
    clearTimer, presenter, thread, renderInbox, renderThreadHeader, notifyUnreadCount,
    announceNewMessage, refreshInbox, applyIncomingMessage, applyDeletedMessage,
    applyReactionUpdate,
    onGroupCallUpdated: (convId, payload) => {
      groupCallBanner?.applyRealtime(convId, payload);
      groupCallAlert?.handleUpdate(convId, payload);
      groupInfo?.applyRealtime?.(convId, payload);
    },
  });

  const pages = createPageController({
    state, repository, history, pendingOpenedConvs, threadLoads, failedHistory, readReceiptByConv,
    deliveredReceiptByConv, els, el, tr, thread, inbox, editor, ask, notifyUnreadCount,
    renderThreadHeader, handleChatError,
  });

  const navigation = createConversationController({
    preferences,
    pins,
    state, win, els, repository, history, pendingOpenedConvs, threadLoads, failedHistory, editor, ask,
    wallpaper, locationShare, thread, connection, tr, showStatus, handleChatError, renderInbox,
    renderThreadHeader, loadThreadMessages, acknowledgeRead, reportActivePresence, setActiveView,
    onMobileViewChange: view => {
      if (view !== 'thread') groupCallBanner?.sync();
      else groupCallAlert?.dismissForConversation(state.activeConversationId);
    },
  });
  const { isNarrowViewport, setActiveMobileView } = navigation;

  const views = createViewController({
    groupInfo,
    settings,
    groupCallBanner,
    loadArchivedConversations: pages.loadArchivedConversations,
    pins,
    state, doc, win, els, friends, groupPicker, ask, wallpaper, editor, thread, locationShare,
    connection, messagesByConv, clearActivePresence, reportActivePresence, isNarrowViewport,
    setActiveMobileView, renderThreadHeader, renderInbox, renderMessages, openConversation,
    refreshInbox, runDeltaSync, acknowledgeRead, notifyUnreadCount, onViewChange, contacts,
  });
  const { setForeground } = views;

  const session = createChatSession({
    groupInfo,
    groupCallBanner,
    groupCallAlert,
    archive, settings, convBots, contacts,
    pins,
    state, win, els, tr, friends, groupPicker, ask, wallpaper, callController, header, inbox,
    thread, media, editor, direct, locationShare, sync, history, connection, threadLoads,
    failedHistory, submitting, pendingOpenedConvs, typingByConv, readReceiptByConv,
    deliveredReceiptByConv, liveLocationByConv, clearActivePresence, clearTypingState,
    setActiveMobileView, clearStatus, updateSyncBadge, notifyUnreadCount, refreshInbox, renderInbox,
    renderThreadHeader, renderMessages,
  });
  const { setSignedIn, setEnabled, setLanguage, clear } = session;

  bindChatControls({
    archive, loadArchivedConversations: pages.loadArchivedConversations,
    state, win, els, history, threadLoads, inbox, callController, groupInfo, setActiveMobileView,
    clearActivePresence, renderInbox, refreshInbox, loadThreadMessages,
  });

  updateSyncBadge();

  return {
    setSignedIn,
    setEnabled,
    setLanguage,
    setForeground,
    setActiveView,
    getActiveView: () => state.activeView,
    isRealtimeConnected: connection.connected,
    isInboxHydrated: () => state.inboxLoaded,
    getUnreadCount: () => computeTotalUnread(),
    getActiveAvatarPaths,
    openConversation,
    openDirectWithUser,
    openFriends: friends.open,
    refreshTimes: renderInbox,
    refreshInbox,
    invalidateContacts: () => {
      direct.invalidateContacts();
      void contacts.refresh();
    },
    runDeltaSync,
    requestNotificationPermission,
    clear() {
      clearCallEndTimers();
      convBots.clear();
      clear();
    },
  };
}
