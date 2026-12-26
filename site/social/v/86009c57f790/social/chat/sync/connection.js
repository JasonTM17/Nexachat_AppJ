import { resolveDefaultStompUrl } from '../../social-stomp.js';

const SYNC_POLL_INTERVAL_MS = 8000;

export function createConnection({
  doc, win, client, stompFactory, WebSocketImpl, setTimer, clearTimer,
  isEnabled, getAccount, getActiveId, canPoll, updateSyncBadge, runDeltaSync,
  refreshInbox, handleEnvelope, onActivityEvent, onCall, onCallError, onDisconnected,
}) {
  let syncStatus = 'connecting'; // 'live' | 'connecting' | 'fallback'
  let stompClient = null;
  let syncPollTimer = null;
  let subscribedTopicId = null;
  let lastAuthRefreshAttemptAt = 0;

  function stopSyncPoll() {
    if (syncPollTimer !== null) {
      clearTimer(syncPollTimer);
      syncPollTimer = null;
    }
  }

  function scheduleSyncPoll() {
    stopSyncPoll();
    if (!isEnabled() || !getAccount() || !canPoll()) return;
    if (stompClient && stompClient.isConnected()) return;
    syncPollTimer = setTimer(() => {
      syncPollTimer = null;
      // The poll only runs while STOMP is down (fallback), so also refresh the
      // inbox: runDeltaSync alone cannot discover brand-new conversations when
      // the local conversation list is still empty.
      void Promise.all([runDeltaSync(), refreshInbox()]).finally(() => {
        if (isEnabled() && getAccount() && canPoll() && (!stompClient || !stompClient.isConnected())) {
          scheduleSyncPoll();
        }
      });
    }, SYNC_POLL_INTERVAL_MS);
  }

  function disconnectStomp() {
    lastAuthRefreshAttemptAt = 0;
    subscribedTopicId = null;
    if (stompClient) {
      stompClient.disconnect();
      stompClient = null;
    }
    stopSyncPoll();
  }

  function ensureStompConnected() {
    if (!isEnabled() || !getAccount()) return;
    if (stompClient) {
      if (!stompClient.isConnected() && syncPollTimer === null) scheduleSyncPoll();
      if (getActiveId() && subscribedTopicId !== getActiveId()) {
        if (subscribedTopicId) {
          stompClient.unsubscribeConversation(subscribedTopicId);
        }
        subscribedTopicId = getActiveId();
        stompClient.subscribeConversation(getActiveId());
      }
      return;
    }
    if (typeof stompFactory !== 'function') return;
    syncStatus = 'connecting';
    updateSyncBadge(syncStatus);
    const wsUrl = resolveDefaultStompUrl(doc, win?.location);
    stompClient = stompFactory({
      url: wsUrl,
      getAccessToken: () => client.getAccessToken?.(),
      WebSocketImpl,
      onConnected: () => {
        syncStatus = 'live';
        updateSyncBadge(syncStatus);
        stopSyncPoll();
        if (getActiveId()) {
          subscribedTopicId = getActiveId();
          stompClient?.subscribeConversation(getActiveId());
        }
        void runDeltaSync({ refreshPins: true });
      },
      onDisconnected: () => {
        syncStatus = 'fallback';
        subscribedTopicId = null;
        updateSyncBadge(syncStatus);
        onDisconnected?.();
        // Calling refreshInbox() on disconnect also lets the HTTP client refresh an expired JWT before the next STOMP CONNECT.
        void refreshInbox();
        scheduleSyncPoll();
      },
      onConnectError: () => {
        syncStatus = 'fallback';
        subscribedTopicId = null;
        updateSyncBadge(syncStatus);
        scheduleSyncPoll();
        const now = Date.now();
        if (now - lastAuthRefreshAttemptAt >= 10000) {
          lastAuthRefreshAttemptAt = now;
          void refreshInbox();
        }
      },
      onInboxEvent: (envelope) => handleEnvelope(envelope),
      onTopicEvent: (envelope) => handleEnvelope(envelope),
      onPresenceEvent: (envelope) => handleEnvelope(envelope),
      onActivityEvent: (envelope) => onActivityEvent?.(envelope),
      onCallEvent: (event) => onCall(event),
      onErrorEvent: (errorFrame) => onCallError(errorFrame),
    });
    const started = stompClient.connect();
    if (!started) {
      syncStatus = 'fallback';
      updateSyncBadge(syncStatus);
      scheduleSyncPoll();
    }
  }

  function subscribe(prevId, convId) {
    if (stompClient && stompClient.isConnected()) {
      if (prevId && prevId !== convId) {
        stompClient.unsubscribeConversation(prevId);
      }
      subscribedTopicId = convId;
      if (convId) stompClient.subscribeConversation(convId);
    }
  }

  return {
    stopSyncPoll, scheduleSyncPoll, disconnectStomp, ensureStompConnected, subscribe,
    status: () => syncStatus,
    connected: () => Boolean(stompClient?.isConnected?.()),
    sendCall: (id, signal) => Boolean(stompClient?.sendCallSignal?.(id, signal)),
    sendTyping: (id) => stompClient?.sendTyping?.(id, true),
    sendRead: (id, seq) => stompClient?.sendRead?.(id, seq),
    sendDelivered: (id, seq) => stompClient?.sendDelivered?.(id, seq),
  };
}
