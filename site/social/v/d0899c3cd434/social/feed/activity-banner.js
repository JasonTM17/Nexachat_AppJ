const ACTIVITY_BANNER_TIMEOUT_MS = 8000;

function isFriendActivity(item) {
  return Boolean(item) && (item.kind === 'FRIEND_REQUEST' || item.kind === 'FRIEND_ACCEPTED');
}

// Owns the single in-app friend-request / friend-accepted banner shown above
// every signed-in view. Activity state (unread count and list) stays in the
// activity controller; this controller only announces and handles the banner.
export function createActivityBanner({
  client,
  session,
  els,
  el,
  t,
  createAvatarNode,
  openFriends,
  onMarkedRead,
  setTimer = (fn, ms) => setTimeout(fn, ms),
  clearTimer = (id) => clearTimeout(id),
  autoDismissMs = ACTIVITY_BANNER_TIMEOUT_MS,
} = {}) {
  const host = els?.activityBanner || null;
  const seenIds = new Set();
  const paused = new Set();
  let current = null;
  let card = null;
  let refs = null;
  let timerId = null;
  let remainingMs = autoDismissMs;
  let timerStartedAt = 0;

  function canAnnounce() {
    return Boolean(session?.signedIn?.() && session?.enabled?.());
  }

  function textFor(item) {
    const key = item.kind === 'FRIEND_REQUEST' ? 'activityFriendRequest' : 'activityFriendAccepted';
    return t(key, { name: item.actorName || 'NexaChat' });
  }

  function actionKeyFor(item) {
    return item.kind === 'FRIEND_REQUEST' ? 'activityBannerViewRequest' : 'activityBannerViewFriends';
  }

  function stopTimer() {
    if (timerId !== null) {
      clearTimer(timerId);
      timerId = null;
    }
  }

  function startTimer() {
    if (!current || timerId !== null || paused.size > 0) return;
    if (remainingMs <= 0) {
      dismissCurrent();
      return;
    }
    timerStartedAt = Date.now();
    timerId = setTimer(() => {
      timerId = null;
      dismissCurrent();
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

  function dismissCurrent() {
    stopTimer();
    current = null;
    card = null;
    refs = null;
    paused.clear();
    remainingMs = autoDismissMs;
    host?.replaceChildren?.();
  }

  function markActivityRead(item) {
    if (!item?.id || typeof client?.markActivityRead !== 'function') return;
    onMarkedRead?.(item.id);
    try {
      const result = client.markActivityRead([item.id]);
      void Promise.resolve(result).catch(() => {});
    } catch {
      // A failed read receipt must not block opening the friends dialog.
    }
  }

  function selectPrimary(item) {
    if (!item || current !== item) return;
    // Clear the current banner before any callback so a second click cannot
    // trigger the same action twice.
    dismissCurrent();
    markActivityRead(item);
    openFriends?.(item.kind === 'FRIEND_REQUEST' ? 'incoming' : 'friends', item.actorId);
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
    const kindClass = item.kind === 'FRIEND_REQUEST' ? 'is-friend-request' : 'is-friend-accepted';
    const cardEl = el('div', `activity-banner-card ${kindClass}`);
    cardEl.dataset.kind = item.kind;

    const avatarWrap = el('span', 'activity-banner-avatar');
    const actor = { displayName: item.actorName || 'NexaChat', avatarUrl: item.actorAvatarUrl || null };
    if (typeof createAvatarNode === 'function') {
      avatarWrap.append(createAvatarNode(actor, 'avatar-sm'));
    } else {
      avatarWrap.append(el('span', 'avatar-initial avatar-sm', actor.displayName.slice(0, 2).toUpperCase()));
    }

    const copy = el('div', 'activity-banner-copy');
    const textEl = el('p', 'activity-banner-text', textFor(item));
    copy.append(textEl);

    const actions = el('div', 'activity-banner-actions');
    const actionBtn = el('button', 'activity-banner-action', t(actionKeyFor(item)));
    actionBtn.type = 'button';
    actionBtn.addEventListener('click', () => selectPrimary(item));

    const closeBtn = el('button', 'activity-banner-close', '\u00d7');
    closeBtn.type = 'button';
    closeBtn.setAttribute('aria-label', t('close'));
    closeBtn.addEventListener('click', () => {
      if (current !== item) return;
      dismissCurrent();
    });

    actions.append(actionBtn, closeBtn);
    cardEl.append(avatarWrap, copy, actions);
    refs = { text: textEl, action: actionBtn, close: closeBtn };
    return cardEl;
  }

  function announce(item) {
    if (!canAnnounce() || !isFriendActivity(item)) return false;
    if (!item.id) return false;
    if (seenIds.has(item.id)) return false;
    seenIds.add(item.id);
    if (!host || typeof el !== 'function' || typeof host.replaceChildren !== 'function') return false;

    stopTimer();
    paused.clear();
    current = item;
    remainingMs = autoDismissMs;
    card = buildCard(item);
    host.replaceChildren(card);
    bindCardEvents(card, item);
    startTimer();
    return true;
  }

  function handleEnvelope(envelope) {
    if (!envelope || envelope.eventType !== 'ACTIVITY_CREATED') return false;
    const payload = envelope.payload;
    if (!payload || typeof payload !== 'object' || Array.isArray(payload)) return false;
    return announce(payload);
  }

  function render() {
    if (!current || !refs) return;
    refs.text.textContent = textFor(current);
    refs.action.textContent = t(actionKeyFor(current));
    refs.close.setAttribute('aria-label', t('close'));
  }

  function clear() {
    dismissCurrent();
    seenIds.clear();
  }

  return {
    announce,
    handleEnvelope,
    render,
    clear,
    current: () => current,
    isVisible: () => Boolean(current && card),
  };
}
