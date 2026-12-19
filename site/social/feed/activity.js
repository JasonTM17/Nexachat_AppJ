import { SocialSessionError } from '../social-client.js';

const FRIEND_ACTIVITY_KINDS = new Set(['FRIEND_REQUEST', 'FRIEND_ACCEPTED']);
const ACTIVITY_LIST_LIMIT = 20;

function isFriendActivity(item) {
  return Boolean(item) && FRIEND_ACTIVITY_KINDS.has(item.kind);
}

// Use a single request sequence for unread counts and lists. A late summary
// must never replace a newer list response, including after sign-out.
export function createActivity({
  client, session, els, el, t, setStatus, createAvatarNode, openPost, openFriends, openAuthorProfile,
  onBannerActivity, isVisible,
}) {
  let activityAvailable = null;
  let activityUnreadCount = 0;
  let activityItems = [];
  let activityRequestSeq = 0;
  let activityGeneration = 0;
  let activitySeenIds = new Set();
  let activityUnreadIds = new Set();
  let activityStompIds = new Set();
  let activityBaselineReady = false;
  let activityBaselinePromise = null;
  let activityScanPromise = null;
  let activityScanPending = false;

  function clear() {
    activityRequestSeq += 1;
    activityGeneration += 1;
    activityAvailable = null;
    activityUnreadCount = 0;
    activityItems = [];
    activitySeenIds = new Set();
    activityUnreadIds = new Set();
    activityStompIds = new Set();
    activityBaselineReady = false;
    activityBaselinePromise = null;
    activityScanPromise = null;
    activityScanPending = false;
    renderActivityChrome();
  }

  function formatRelativeActivityTime(iso) {
    const date = iso ? new Date(iso) : null;
    if (!date || Number.isNaN(date.valueOf())) return '';
    const diffSec = Math.max(0, Math.floor((Date.now() - date.valueOf()) / 1000));
    if (diffSec < 60) return t('justNow');
    const diffMin = Math.floor(diffSec / 60);
    if (diffMin < 60) return t('minutesAgo', { count: diffMin });
    const diffHour = Math.floor(diffMin / 60);
    if (diffHour < 24) return t('hoursAgo', { count: diffHour });
    return t('daysAgo', { count: Math.floor(diffHour / 24) });
  }

  function renderActivityChrome() {
    const visible = Boolean(session.signedIn() && session.enabled() && activityAvailable === true);
    if (els.activityDisclosure) {
      els.activityDisclosure.hidden = !visible;
      if (!visible) els.activityDisclosure.open = false;
    }
    if (els.activityUnreadBadge) {
      const count = Math.max(0, Number(activityUnreadCount || 0));
      els.activityUnreadBadge.textContent = count > 99 ? '99+' : String(count);
      els.activityUnreadBadge.hidden = count === 0;
    }
    if (els.activityMarkRead) {
      els.activityMarkRead.hidden = !activityItems.some((item) => item && !item.read);
    }
    if (!els.activityList) return;
    els.activityList.replaceChildren();
    if (!activityItems.length) return;
    for (const item of activityItems) {
      const row = el('button', `activity-item${item.read ? '' : ' is-unread'}`);
      row.type = 'button';
      row.append(createAvatarNode({ displayName: item.actorName, avatarUrl: item.actorAvatarUrl }, 'avatar-sm'));
      const body = el('div', 'activity-item-body');
      const name = item.actorName || 'NexaChat';
      const textKey = item.kind === 'USER_FOLLOWED' ? 'activityFollowed'
        : item.kind === 'FRIEND_REQUEST' ? 'activityFriendRequest'
        : item.kind === 'FRIEND_ACCEPTED' ? 'activityFriendAccepted'
        : item.kind === 'POST_COMMENT' ? 'activityCommented'
        : item.kind === 'NOTE_REPLY' ? 'activityRepliedNote'
          : item.kind === 'CONTACT_ADDED' ? 'activityAddedContact'
            : 'activityReacted';
      body.append(el('span', 'activity-item-text', t(textKey, { name })));
      if (item.snippet) {
        body.append(el('span', 'activity-item-snippet', item.snippet));
      }
      const meta = formatRelativeActivityTime(item.createdAt);
      if (meta) body.append(el('span', 'activity-item-time', meta));
      row.append(body);
      row.addEventListener('click', () => {
        if (els.activityDisclosure) els.activityDisclosure.open = false;
        if (!item.read && item.id && typeof client.markActivityRead === 'function') {
          item.read = true;
          activityUnreadIds.delete(item.id);
          activityUnreadCount = Math.max(0, activityUnreadCount - 1);
          renderActivityChrome();
          void client.markActivityRead([item.id]).catch(() => {});
        }
        if (item.targetId && (item.kind === 'POST_REACTION' || item.kind === 'POST_COMMENT')) {
          void openPost(item.targetId);
        } else if (item.kind === 'FRIEND_REQUEST' || item.kind === 'FRIEND_ACCEPTED') {
          openFriends(item.kind === 'FRIEND_REQUEST' ? 'incoming' : 'friends', item.actorId);
        } else if (item.actorId) {
          void openAuthorProfile(item.actorId, name, els.activityTrigger);
        }
      });
      els.activityList.append(row);
    }
  }

  function observeActivityItems(items, { announceNew = false } = {}) {
    if (!Array.isArray(items)) return;
    // Newest items come first; walk backwards so the newest new friend item
    // is announced last and stays visible in the single banner slot.
    for (let i = items.length - 1; i >= 0; i -= 1) {
      const item = items[i];
      if (!item || !item.id) continue;
      if (item.read) activityUnreadIds.delete(item.id);
      else activityUnreadIds.add(item.id);
      if (activitySeenIds.has(item.id)) continue;
      activitySeenIds.add(item.id);
      if (announceNew && !item.read && isFriendActivity(item)) {
        onBannerActivity?.(item);
      }
    }
  }

  function seedActivityBaseline() {
    if (activityBaselinePromise) return activityBaselinePromise;
    if (!session.signedIn() || typeof client?.listActivity !== 'function') {
      activityBaselineReady = true;
      return Promise.resolve();
    }
    const epoch = session.epoch();
    const generation = activityGeneration;
    const run = (async () => {
      try {
        const page = await client.listActivity({ limit: ACTIVITY_LIST_LIMIT });
        if (epoch !== session.epoch() || generation !== activityGeneration || !session.signedIn()) return;
        activityAvailable = true;
        observeActivityItems(Array.isArray(page?.items) ? page.items : [], { announceNew: false });
        activityBaselineReady = true;
      } catch (error) {
        if (epoch !== session.epoch() || generation !== activityGeneration) return;
        if (error instanceof SocialSessionError) {
          session.expire();
          return;
        }
        if (error?.status === 404 || error?.status === 403 || error?.status === 501) {
          activityAvailable = false;
          renderActivityChrome();
        }
      }
    })().finally(() => {
      if (activityBaselinePromise === run) activityBaselinePromise = null;
    });
    activityBaselinePromise = run;
    return run;
  }

  function scanActivityForNewItems() {
    if (activityScanPromise) {
      activityScanPending = true;
      return activityScanPromise;
    }
    if (!activityBaselineReady) return seedActivityBaseline();
    if (!session.signedIn() || typeof client?.listActivity !== 'function') return Promise.resolve();
    const epoch = session.epoch();
    const generation = activityGeneration;
    const run = (async () => {
      try {
        const page = await client.listActivity({ limit: ACTIVITY_LIST_LIMIT });
        if (epoch !== session.epoch() || generation !== activityGeneration || !session.signedIn()) return;
        activityAvailable = true;
        observeActivityItems(Array.isArray(page?.items) ? page.items : [], { announceNew: true });
      } catch (error) {
        if (epoch !== session.epoch() || generation !== activityGeneration) return;
        if (error instanceof SocialSessionError) {
          session.expire();
          return;
        }
        if (error?.status === 404 || error?.status === 403 || error?.status === 501) {
          activityAvailable = false;
          renderActivityChrome();
        }
      }
    })().finally(() => {
      if (activityScanPromise === run) {
        activityScanPromise = null;
        if (activityScanPending && generation === activityGeneration) {
          activityScanPending = false;
          void scanActivityForNewItems();
        }
      }
    });
    activityScanPromise = run;
    return run;
  }

  async function refreshActivitySummary() {
    if (!session.signedIn() || !session.enabled() || typeof client?.getActivityUnreadCount !== 'function') {
      return;
    }
    const epoch = session.epoch();
    const seq = ++activityRequestSeq;
    try {
      const res = await client.getActivityUnreadCount();
      if (epoch !== session.epoch() || seq !== activityRequestSeq || !session.signedIn()) return;
      const previousCount = Math.max(0, Number(activityUnreadCount || 0));
      const nextCount = Math.max(0, Number(res?.count || 0));
      activityAvailable = true;
      activityUnreadCount = nextCount;
      renderActivityChrome();
      if (!activityBaselineReady) {
        // Seed the ids of notifications that predate this sign-in so fallback
        // polling only announces genuinely new friend activity.
        if (nextCount === 0 || typeof client?.listActivity !== 'function') activityBaselineReady = true;
        else void seedActivityBaseline();
      } else if (nextCount > previousCount) {
        void scanActivityForNewItems();
      }
    } catch (error) {
      if (epoch !== session.epoch() || seq !== activityRequestSeq) return;
      if (error?.status === 404 || error?.status === 403 || error?.status === 501) {
        activityAvailable = false;
        renderActivityChrome();
      }
    }
  }

  async function loadActivityList() {
    if (!session.signedIn() || typeof client?.listActivity !== 'function') return;
    const epoch = session.epoch();
    const seq = ++activityRequestSeq;
    setStatus(els.activityStatus, 'loading', true);
    try {
      const page = await client.listActivity({ limit: ACTIVITY_LIST_LIMIT });
      if (epoch !== session.epoch() || seq !== activityRequestSeq || !session.signedIn()) return;
      activityAvailable = true;
      const items = Array.isArray(page?.items) ? page.items : [];
      observeActivityItems(items, { announceNew: activityBaselineReady });
      activityBaselineReady = true;
      activityItems = items;
      if (page?.unreadCount !== undefined) {
        activityUnreadCount = Number(page.unreadCount || 0);
      }
      setStatus(els.activityStatus, activityItems.length ? '' : 'activityEmpty', !activityItems.length);
      renderActivityChrome();
    } catch (error) {
      if (epoch !== session.epoch() || seq !== activityRequestSeq) return;
      if (error instanceof SocialSessionError) {
        session.expire();
        return;
      }
      if (error?.status === 404 || error?.status === 403 || error?.status === 501) {
        activityAvailable = false;
        renderActivityChrome();
        return;
      }
      setStatus(els.activityStatus, 'activityError');
    }
  }

  function handleActivityEvent(envelope) {
    if (!session.signedIn() || !session.enabled()) return false;
    if (!envelope || envelope.eventType !== 'ACTIVITY_CREATED') return false;
    const payload = envelope.payload;
    if (!payload || typeof payload !== 'object' || Array.isArray(payload) || !payload.id) return false;
    if (activityStompIds.has(payload.id)) return false;
    activityStompIds.add(payload.id);
    const firstSeen = !activitySeenIds.has(payload.id);
    activitySeenIds.add(payload.id);
    if (firstSeen) {
      if (payload.read === true) {
        activityUnreadIds.delete(payload.id);
      } else {
        activityUnreadIds.add(payload.id);
        activityUnreadCount = Math.max(0, Number(activityUnreadCount || 0)) + 1;
        renderActivityChrome();
      }
    }
    if (els.activityDisclosure?.open) {
      void loadActivityList();
    }
    if (firstSeen && isFriendActivity(payload)) {
      onBannerActivity?.(payload);
    }
    return true;
  }

  function markItemRead(id) {
    if (!id) return false;
    const wasUnread = activityUnreadIds.delete(id);
    let itemChanged = false;
    activityItems = activityItems.map((item) => {
      if (!item || item.id !== id || item.read) return item;
      itemChanged = true;
      return { ...item, read: true };
    });
    if (!wasUnread && !itemChanged) return false;
    activityUnreadCount = Math.max(0, activityUnreadCount - 1);
    renderActivityChrome();
    return true;
  }

  if (els.activityDisclosure && typeof els.activityDisclosure.addEventListener === 'function') {
    els.activityDisclosure.addEventListener('toggle', () => {
      if (els.activityDisclosure.open) {
        void loadActivityList();
      }
    });
    els.activityDisclosure.addEventListener('keydown', (event) => {
      if (event.key === 'Escape' && els.activityDisclosure.open) {
        event.preventDefault();
        els.activityDisclosure.open = false;
        els.activityTrigger?.focus?.();
      }
    });
  }
  els.activityMarkRead?.addEventListener('click', () => {
    if (!activityItems.length || typeof client.markActivityRead !== 'function') return;
    activityItems = activityItems.map((item) => ({ ...item, read: true }));
    activityUnreadIds.clear();
    activityUnreadCount = 0;
    renderActivityChrome();
    void client.markActivityRead(null).catch(() => {});
  });

  return {
    clear, render: renderActivityChrome, refresh: refreshActivitySummary,
    handleActivityEvent, markItemRead,
    poll() {
      if (!session.signedIn() || !session.enabled()) return;
      if (typeof isVisible === 'function' && !isVisible()) return;
      if (!els.activityDisclosure?.open && activityAvailable !== false) void refreshActivitySummary();
    },
  };
}
