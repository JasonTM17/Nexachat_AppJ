// Global in-app banner announcing a newly started group call while the user
// is on Feed, Inbox, or another conversation. Mirrors activity-banner UX:
// single visible card, hover/focus pauses auto-dismiss, deduplicated per start.
const GROUP_CALL_ALERT_TIMEOUT_MS = 25_000;

export function createGroupCallAlert({
  state,
  els,
  el,
  tr,
  onJoin,
  isInRoom,
  isViewingConversation,
  setTimer = (fn, ms) => setTimeout(fn, ms),
  clearTimer = (id) => clearTimeout(id),
  autoDismissMs = GROUP_CALL_ALERT_TIMEOUT_MS,
} = {}) {
  const host = els?.groupCallAlert || null;
  const seenKeys = new Set();
  const paused = new Set();
  let current = null;
  let card = null;
  let refs = null;
  let timerId = null;
  let remainingMs = autoDismissMs;
  let timerStartedAt = 0;

  function canShow() {
    return Boolean(state?.enabled && state?.account);
  }

  function stopTimer() {
    if (timerId !== null) {
      clearTimer(timerId);
      timerId = null;
    }
  }

  function dismiss() {
    stopTimer();
    current = null;
    card = null;
    refs = null;
    paused.clear();
    remainingMs = autoDismissMs;
    host?.replaceChildren?.();
  }

  function startTimer() {
    if (!current || timerId !== null || paused.size > 0) return;
    if (remainingMs <= 0) {
      dismiss();
      return;
    }
    timerStartedAt = Date.now();
    timerId = setTimer(() => {
      timerId = null;
      dismiss();
    }, remainingMs);
  }

  function pauseTimer(reason) {
    if (!current || paused.has(reason)) return;
    if (paused.size === 0 && timerId !== null) {
      clearTimer(timerId);
      timerId = null;
      const elapsed = Math.max(0, Date.now() - timerStartedAt);
      remainingMs = Math.max(0, remainingMs - elapsed);
    }
    paused.add(reason);
  }

  function resumeTimer(reason) {
    if (!paused.has(reason)) return;
    paused.delete(reason);
    if (current && paused.size === 0) startTimer();
  }

  function textFor(item) {
    const key = item.video ? 'groupCallAlertVideo' : 'groupCallAlertVoice';
    return tr(key, {
      starter: item.starterName || tr('groupCallAlertSomeone'),
      group: item.groupName || tr('groupCallAlertGroup'),
    });
  }

  function syncButtons(item) {
    if (!refs) return;
    const voiceLabel = tr('groupCallJoinVoice');
    const videoLabel = tr('groupCallJoinVideo');
    const closeLabel = tr('lightboxClose');
    refs.text.textContent = textFor(item);
    refs.voice.textContent = voiceLabel;
    refs.voice.setAttribute?.('aria-label', voiceLabel);
    refs.voice.classList?.toggle?.('is-primary', !item.video);
    refs.voice.classList?.toggle?.('is-secondary', item.video);
    refs.video.textContent = videoLabel;
    refs.video.setAttribute?.('aria-label', videoLabel);
    refs.video.classList?.toggle?.('is-primary', item.video);
    refs.video.classList?.toggle?.('is-secondary', !item.video);
    refs.close.setAttribute?.('aria-label', closeLabel);
    if (refs.status) {
      refs.status.textContent = item.busy ? tr('groupCallBusy') : '';
      refs.status.hidden = !item.busy;
    }
  }

  function join(item, video) {
    if (!item || current !== item) return;
    const accepted = onJoin?.(item.conversationId, Boolean(video), item.groupName);
    if (accepted === false) {
      // Joining was refused (for example a direct call is already active):
      // keep the card visible and explain why instead of dismissing silently.
      item.busy = true;
      syncButtons(item);
      return;
    }
    dismiss();
  }

  function bindCardEvents(cardEl, item) {
    if (typeof cardEl?.addEventListener !== 'function') return;
    const isCurrent = () => card === cardEl && current === item;
    cardEl.addEventListener('pointerenter', () => {
      if (isCurrent()) pauseTimer('pointer');
    });
    cardEl.addEventListener('pointerleave', () => {
      if (isCurrent()) resumeTimer('pointer');
    });
    cardEl.addEventListener('focusin', () => {
      if (isCurrent()) pauseTimer('focus');
    });
    cardEl.addEventListener('focusout', (event) => {
      if (!isCurrent()) return;
      const next = event?.relatedTarget;
      if (next && typeof cardEl.contains === 'function' && cardEl.contains(next)) return;
      resumeTimer('focus');
    });
  }

  function buildCard(item) {
    const cardEl = el('div', `group-call-alert-card ${item.video ? 'is-video' : 'is-voice'}`);
    cardEl.dataset.conversationId = item.conversationId;

    const dot = el('span', 'group-call-alert-dot');
    dot.setAttribute?.('aria-hidden', 'true');

    const copy = el('div', 'group-call-alert-copy');
    const textEl = el('p', 'group-call-alert-text', textFor(item));
    const statusEl = el('p', 'group-call-alert-status', '');
    statusEl.setAttribute?.('role', 'status');
    statusEl.setAttribute?.('aria-live', 'polite');
    statusEl.hidden = true;
    copy.append(textEl, statusEl);

    const actions = el('div', 'group-call-alert-actions');
    const voiceBtn = el('button', 'chat-group-call-join', tr('groupCallJoinVoice'));
    voiceBtn.type = 'button';
    voiceBtn.addEventListener('click', () => join(item, false));

    const videoBtn = el('button', 'chat-group-call-join', tr('groupCallJoinVideo'));
    videoBtn.type = 'button';
    videoBtn.addEventListener('click', () => join(item, true));

    const closeBtn = el('button', 'activity-banner-close', '\u00d7');
    closeBtn.type = 'button';
    closeBtn.setAttribute?.('aria-label', tr('lightboxClose'));
    closeBtn.addEventListener('click', () => {
      if (current === item) dismiss();
    });

    actions.append(voiceBtn, videoBtn, closeBtn);
    cardEl.append(dot, copy, actions);
    refs = { text: textEl, status: statusEl, voice: voiceBtn, video: videoBtn, close: closeBtn };
    item.busy = false;
    syncButtons(item);
    return cardEl;
  }

  function handleUpdate(conversationId, payload) {
    if (!conversationId || !payload || typeof payload !== 'object') return false;
    const participants = Math.max(0, Math.trunc(Number(payload.participants) || 0));
    const active = payload.active === true && participants > 0;
    if (payload.ended === true || !active) {
      if (current?.conversationId === conversationId) dismiss();
      return false;
    }
    if (!canShow() || payload.started !== true) return false;
    if (payload.starterUserId && payload.starterUserId === state.account?.id) return false;
    if (isInRoom?.(conversationId)) return false;
    if (isViewingConversation?.(conversationId)) return false;

    const bucket = Number.isFinite(Number(payload.startedAtMs)) && Number(payload.startedAtMs) > 0
      ? Number(payload.startedAtMs)
      : Math.floor(Date.now() / 15_000);
    const dedupeKey = `${conversationId}:${bucket}`;
    if (seenKeys.has(dedupeKey)) return false;
    seenKeys.add(dedupeKey);
    if (!host || typeof el !== 'function' || typeof host.replaceChildren !== 'function') return false;

    stopTimer();
    paused.clear();
    const conv = state.conversations?.find?.((entry) => entry.id === conversationId);
    const item = {
      conversationId,
      groupName: payload.groupName || conv?.title || '',
      starterName: payload.starterName || '',
      video: Boolean(payload.video),
      participants,
      busy: false,
    };
    current = item;
    remainingMs = autoDismissMs;
    card = buildCard(item);
    host.replaceChildren(card);
    bindCardEvents(card, item);
    startTimer();
    return true;
  }

  function dismissForConversation(conversationId) {
    if (conversationId && current?.conversationId === conversationId) dismiss();
  }

  function render() {
    if (current && refs) syncButtons(current);
  }

  function clear() {
    dismiss();
    seenKeys.clear();
  }

  return {
    handleUpdate,
    dismissForConversation,
    render,
    clear,
    current: () => current,
    isVisible: () => Boolean(current && card),
  };
}
