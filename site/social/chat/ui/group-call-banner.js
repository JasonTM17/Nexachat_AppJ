import {
  GROUP_CALL_POLL_MS, GROUP_CALL_RECONCILE_MS, parseActiveInfo, parseGroupInfo,
} from './group-call-active.js';

// Compact "group call in progress" banner for the open group thread. Polls the
// member-only active endpoint while the thread is visible and falls back to
// /group-info when the server has not shipped /group-call/active yet. While
// realtime (STOMP) is connected, GROUP_CALL_UPDATED events update the banner
// immediately and polling slows to a reconciliation interval; the fast poll
// is the fallback whenever realtime is unavailable.
export function createGroupCallBanner({
  state, doc, win, els, client, tr, onJoin, isInRoom, isThreadVisible, onError, setTimer, clearTimer,
  isRealtimeConnected,
}) {
  const timerSet = setTimer || ((fn, ms) => setTimeout(fn, ms));
  const timerClear = clearTimer || (id => clearTimeout(id));
  const banner = els?.groupCallBanner || null;
  const text = els?.groupCallBannerText || null;
  const audioBtn = els?.groupCallJoinAudio || null;
  const videoBtn = els?.groupCallJoinVideo || null;
  let timer = null;
  let inFlight = false;
  let again = false;
  let seq = 0;
  let currentConv = null;
  let epoch = state.sessionEpoch;
  let source = 'active';
  let call = { active: false, participants: 0, video: false };
  let liveText = null;

  function realtimeConnected() {
    try { return Boolean(isRealtimeConnected?.()); } catch { return false; }
  }
  function pollDelay() {
    return realtimeConnected() ? GROUP_CALL_RECONCILE_MS : GROUP_CALL_POLL_MS;
  }
  let realtimeState = realtimeConnected();

  function group() {
    if (!state.enabled || !state.account || state.activeView !== 'chat') return null;
    const conv = state.conversations.find(entry => entry.id === state.activeConversationId);
    return conv && String(conv.type || '').toUpperCase() === 'GROUP' ? conv : null;
  }

  function inRoom(convId) {
    return Boolean(convId && isInRoom?.(convId));
  }

  function canPoll() {
    if (!group() || !state.enabled || !state.account || typeof client?.request !== 'function') return false;
    if (doc?.hidden === true || state.pageForeground === false) return false;
    if (isThreadVisible && !isThreadVisible()) return false;
    return true;
  }

  function stopTimer() {
    if (timer !== null) {
      timerClear(timer);
      timer = null;
    }
  }

  // Every hide path (inactive/in-room render, !canPoll sync/refresh/poll, init,
  // clear) goes through here so the live region is re-armed on the next show.
  // Button labels are compared against the DOM itself, so nothing else is cached.
  function hideBanner() {
    liveText = null;
    if (banner && !banner.hidden) banner.hidden = true;
  }

  function render() {
    if (!banner) return;
    const conv = group();
    const show = Boolean(conv && call.active && call.participants > 0 && !inRoom(conv.id));
    if (!show) {
      // Reset the cached sentence so a later active call (even with the same
      // count) announces itself once when the banner reappears. Repeated polls
      // while the banner stays visible never rewrite the live region.
      hideBanner();
      return;
    }
    if (banner.hidden) banner.hidden = false;
    if (text) {
      // This node is the polite live region. Only touch it when the announced
      // sentence actually changes; a 3s poll returning the same count must not
      // re-trigger screen-reader announcements.
      const nextText = tr('groupCallBanner', { count: call.participants });
      if (nextText !== liveText) {
        liveText = nextText;
        text.textContent = nextText;
      }
    }
    const audioLabel = tr('groupCallJoinVoice');
    const videoLabel = tr('groupCallJoinVideo');
    if (audioBtn) {
      if (audioBtn.textContent !== audioLabel) audioBtn.textContent = audioLabel;
      if (audioBtn.getAttribute?.('aria-label') !== audioLabel) audioBtn.setAttribute('aria-label', audioLabel);
      audioBtn.classList.toggle('is-primary', !call.video);
      audioBtn.classList.toggle('is-secondary', call.video);
    }
    if (videoBtn) {
      if (videoBtn.textContent !== videoLabel) videoBtn.textContent = videoLabel;
      if (videoBtn.getAttribute?.('aria-label') !== videoLabel) videoBtn.setAttribute('aria-label', videoLabel);
      videoBtn.classList.toggle('is-primary', call.video);
      videoBtn.classList.toggle('is-secondary', !call.video);
    }
  }

  function setCall(next) {
    call = next || { active: false, participants: 0, video: false };
    render();
  }

  function schedule(delay = pollDelay()) {
    if (timer !== null || inFlight || !canPoll()) return;
    if (inRoom(state.activeConversationId)) return;
    timer = timerSet(() => { timer = null; void poll(); }, delay);
  }

  async function poll() {
    if (!canPoll()) {
      hideBanner();
      return;
    }
    if (inRoom(state.activeConversationId)) {
      render();
      return;
    }
    if (inFlight) {
      again = true;
      return;
    }
    const convId = state.activeConversationId;
    if (convId !== currentConv || state.sessionEpoch !== epoch) {
      currentConv = convId;
      epoch = state.sessionEpoch;
      source = 'active';
      seq += 1;
      call = { active: false, participants: 0, video: false };
    }
    const mine = ++seq;
    const myEpoch = state.sessionEpoch;
    inFlight = true;
    try {
      let next = null;
      if (source === 'active') {
        const payload = await client.request('/chat/conversations/' + encodeURIComponent(convId) + '/group-call/active');
        if (mine !== seq || myEpoch !== state.sessionEpoch || state.activeConversationId !== convId) return;
        next = parseActiveInfo(payload);
        if (!next) source = 'group-info';
      }
      if (!next) {
        const payload = await client.request('/chat/conversations/' + encodeURIComponent(convId) + '/group-info');
        if (mine !== seq || myEpoch !== state.sessionEpoch || state.activeConversationId !== convId) return;
        next = parseGroupInfo(payload);
      }
      if (mine !== seq || myEpoch !== state.sessionEpoch || state.activeConversationId !== convId) return;
      setCall(next);
    } catch (error) {
      if (mine !== seq || myEpoch !== state.sessionEpoch) return;
      const status = error?.status;
      if (status === 401 || status === 403) {
        let handled = false;
        try { handled = Boolean(onError?.(error)); } catch { handled = false; }
        if (status === 401 || handled) {
          stopTimer();
          seq += 1;
          inFlight = false;
          again = false;
          setCall({ active: false, participants: 0, video: false });
          return;
        }
        setCall({ active: false, participants: 0, video: false });
        return;
      }
      if (status === 404 || status === 405 || status === 501) {
        if (source === 'active') {
          source = 'group-info';
          again = true;
        } else {
          setCall({ active: false, participants: 0, video: false });
        }
      }
      // Transient failures keep the last known state until the next poll.
    } finally {
      if (mine === seq) inFlight = false;
    }
    if (mine !== seq) return;
    if (again) {
      again = false;
      if (canPoll() && !inRoom(state.activeConversationId)) {
        void poll();
        return;
      }
    }
    schedule();
  }

  function refresh() {
    stopTimer();
    if (!canPoll()) {
      hideBanner();
      return;
    }
    if (inRoom(state.activeConversationId)) {
      render();
      return;
    }
    if (inFlight) {
      again = true;
      return;
    }
    void poll();
  }

  function sync() {
    const conv = group();
    if (!conv) {
      stopTimer();
      seq += 1;
      inFlight = false;
      again = false;
      currentConv = null;
      call = { active: false, participants: 0, video: false };
      hideBanner();
      return;
    }
    if (!canPoll()) {
      stopTimer();
      hideBanner();
      return;
    }
    if (inRoom(conv.id)) {
      stopTimer();
      render();
      return;
    }
    if (conv.id !== currentConv || epoch !== state.sessionEpoch) {
      stopTimer();
      seq += 1;
      inFlight = false;
      again = false;
      currentConv = conv.id;
      epoch = state.sessionEpoch;
      source = 'active';
      call = { active: false, participants: 0, video: false };
      render();
      void poll();
      return;
    }
    render();
    if (timer === null && !inFlight) void poll();
  }

  function clear() {
    stopTimer();
    seq += 1;
    inFlight = false;
    again = false;
    currentConv = null;
    source = 'active';
    call = { active: false, participants: 0, video: false };
    hideBanner();
  }

  function applyRealtime(convId, payload) {
    if (!convId || !payload || typeof payload !== 'object') return;
    if (convId !== state.activeConversationId) return;
    const participants = Math.max(0, Math.trunc(Number(payload.participants) || 0));
    const active = payload.active === true && participants > 0 && payload.ended !== true;
    currentConv = convId;
    epoch = state.sessionEpoch;
    setCall({
      active,
      participants: active ? participants : 0,
      video: active && Boolean(payload.video),
    });
  }

  // Called when STOMP connects or disconnects. Reconnecting refreshes once so
  // updates missed during the outage are caught, then reconciles slowly; losing
  // realtime replaces a pending reconciliation timer with the 3s fallback poll.
  function realtimeChanged() {
    const connected = realtimeConnected();
    if (connected === realtimeState) return;
    realtimeState = connected;
    if (!canPoll() || inRoom(state.activeConversationId)) return;
    if (connected) refresh();
    else if (timer !== null) {
      stopTimer();
      schedule();
    }
  }

  function onAudio() {
    const conv = group();
    if (conv && onJoin) onJoin(conv.id, false);
  }

  function onVideo() {
    const conv = group();
    if (conv && onJoin) onJoin(conv.id, true);
  }

  const onVisibility = () => sync();
  const onFocus = () => refresh();
  doc?.addEventListener?.('visibilitychange', onVisibility);
  win?.addEventListener?.('focus', onFocus);
  audioBtn?.addEventListener?.('click', onAudio);
  videoBtn?.addEventListener?.('click', onVideo);
  hideBanner();
  return { sync, refresh, clear, applyRealtime, realtimeChanged };
}
