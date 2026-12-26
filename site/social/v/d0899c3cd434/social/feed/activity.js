import { formatRelativeTime } from '../relative-time.js';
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
  onBannerActivity, isVisible, language = null, openConversation = null,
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
  const pendingReadIds = new Set();
  const readsDuringLoad = new Set();
  let activeGetSeq = 0;
  let readMutationSeq = 0;
  let markAllPending = false;
  let markAllDuringLoad = false;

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
    pendingReadIds.clear();
    readsDuringLoad.clear();
    activeGetSeq = 0;
    readMutationSeq += 1;
    markAllPending = false;
    markAllDuringLoad = false;
    renderActivityChrome();
  }

  function currentLanguage() {
    if (typeof language === 'function') return language();
    return t('locale') === 'en-US' ? 'en' : 'vi';
  }

  let lastRenderedActivityItems = null;
  let lastRenderedActivityLang = null;

  function renderActivityChrome() {
    const visible = Boolean(session.signedIn() && session.enabled() && activityAvailable === true);
    const active = els.activityList?.ownerDocument?.activeElement
      || els.activityMarkRead?.ownerDocument?.activeElement
      || els.activityTrigger?.ownerDocument?.activeElement
      || null;
    const panelOpen = Boolean(els.activityDisclosure?.open);
    const activeRow = panelOpen && active && els.activityList && typeof active.closest === 'function'
      ? active.closest('.activity-item') : null;
    const focusRowId = activeRow?.dataset?.activityId || null;
    const focusRowIndex = activeRow && els.activityList?.children
      ? Array.from(els.activityList.children).indexOf(activeRow) : -1;
    const markReadFocused = Boolean(panelOpen && els.activityMarkRead
      && (active === els.activityMarkRead || els.activityMarkRead.contains?.(active)));
    if (els.activityDisclosure) {
      els.activityDisclosure.hidden = !visible;
      if (!visible) els.activityDisclosure.open = false;
    }
    const count = Math.max(0, Number(activityUnreadCount || 0));
    if (els.activityUnreadBadge) {
      els.activityUnreadBadge.textContent = count > 99 ? '99+' : String(count);
      els.activityUnreadBadge.hidden = count === 0;
      els.activityUnreadBadge.setAttribute?.('aria-hidden', 'true');
    }
    if (els.activityTrigger) {
      els.activityTrigger.setAttribute('aria-label',
        count > 0 ? t('activityUnreadLabel', { n: count }) : t('activityTitle'));
    }
    if (els.activityMarkRead) {
      els.activityMarkRead.hidden = !activityItems.some((item) => item && !item.read);
    }
    if (!els.activityList) return;
    const activityLang = currentLanguage();
    if (lastRenderedActivityItems === activityItems && lastRenderedActivityLang === activityLang) return;
    lastRenderedActivityItems = activityItems;
    lastRenderedActivityLang = activityLang;
    els.activityList.replaceChildren();
    if (!activityItems.length) return;
    for (const item of activityItems) {
      const row = el('button', `activity-item${item.read ? '' : ' is-unread'}`);
      row.type = 'button';
      if (item.id) row.dataset.activityId = item.id;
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
      const meta = formatRelativeTime(item.createdAt, currentLanguage());
      if (meta) body.append(el('span', 'activity-item-time', meta));
      row.append(body);
      if (!item.read) {
        const dot = el('span', 'activity-unread-dot');
        dot.setAttribute('aria-hidden', 'true');
        row.append(dot);
      }
      row.addEventListener('click', () => {
        if (els.activityDisclosure) els.activityDisclosure.open = false;
        const changed = applyItemReadLocal(item.id);
        if (changed && typeof client.markActivityRead === 'function') {
          sendItemReadReceipt(item.id);
        }
        if (item.targetId && (item.kind === 'POST_REACTION' || item.kind === 'POST_COMMENT')) {
          void openPost(item.targetId);
        } else if (item.targetId && item.kind === 'NOTE_REPLY' && typeof openConversation === 'function') {
          void openConversation(item.targetId);
        } else if (item.kind === 'FRIEND_REQUEST' || item.kind === 'FRIEND_ACCEPTED') {
          openFriends(item.kind === 'FRIEND_REQUEST' ? 'incoming' : 'friends', item.actorId);
        } else if (item.actorId) {
          void openAuthorProfile(item.actorId, name, els.activityTrigger);
        }
      });
      els.activityList.append(row);
    }
    if (!visible || !panelOpen || !active) return;
    let target = null;
    if (focusRowId || focusRowIndex >= 0) {
      const rows = Array.from(els.activityList.children || []);
      target = focusRowId ? rows.find((row) => row.dataset?.activityId === focusRowId) || null : null;
      if (!target && focusRowIndex >= 0) {
        target = rows[Math.max(0, Math.min(rows.length - 1, focusRowIndex))] || null;
      }
    } else if (markReadFocused) {
      if (!els.activityMarkRead?.hidden) return;
      target = els.activityList.children?.[0] || els.activityTrigger || null;
    }
    if (target && typeof target.focus === 'function') target.focus({ preventScroll: true });
  }

  function applyItemReadLocal(id) {
    if (!id) return false;
    const current = activityItems.find((item) => item && item.id === id);
    const wasUnread = current ? !current.read : activityUnreadIds.has(id);
    activityUnreadIds.delete(id);
    if (!wasUnread) return false;
    activityItems = activityItems.map((item) => (
      item && item.id === id ? { ...item, read: true } : item
    ));
    activityUnreadCount = Math.max(0, Number(activityUnreadCount || 0) - 1);
    readMutationSeq += 1;
    renderActivityChrome();
    return true;
  }

  function sendItemReadReceipt(id) {
    const epoch = session.epoch();
    const generation = activityGeneration;
    pendingReadIds.add(id);
    let request;
    try {
      request = client.markActivityRead([id]);
    } catch (error) {
      request = Promise.reject(error);
    }
    void Promise.resolve(request).then(() => {
      if (epoch !== session.epoch() || generation !== activityGeneration) return;
      pendingReadIds.delete(id);
      if (activeGetSeq !== 0) readsDuringLoad.add(id);
    }, () => {
      if (epoch !== session.epoch() || generation !== activityGeneration) return;
      pendingReadIds.delete(id);
      readsDuringLoad.delete(id);
      const rowNow = activityItems.find((entry) => entry && entry.id === id);
      if (rowNow && rowNow.read && !markAllPending) {
        activityItems = activityItems.map((entry) => (
          entry && entry.id === id ? { ...entry, read: false } : entry
        ));
        activityUnreadIds.add(id);
        activityUnreadCount += 1;
        readMutationSeq += 1;
        renderActivityChrome();
      }
    });
  }

  function observeActivityItems(items, { announceNew = false } = {}) {
    if (!Array.isArray(items)) return;
    // Newest items come first; walk backwards so the newest new friend item
    // is announced last and stays visible in the single banner slot.
    for (let i = items.length - 1; i >= 0; i -= 1) {
      const item = items[i];
      if (!item || !item.id) continue;
      const locallyRead = item.read || pendingReadIds.has(item.id) || readsDuringLoad.has(item.id);
      if (locallyRead) activityUnreadIds.delete(item.id);
      else activityUnreadIds.add(item.id);
      if (activitySeenIds.has(item.id)) continue;
      activitySeenIds.add(item.id);
      if (announceNew && !locallyRead && isFriendActivity(item)) {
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
    activeGetSeq = seq;
    readsDuringLoad.clear();
    const readSeqAtStart = readMutationSeq;
    try {
      const res = await client.getActivityUnreadCount();
      if (epoch !== session.epoch() || seq !== activityRequestSeq || !session.signedIn()) return;
      if (activeGetSeq === seq) activeGetSeq = 0;
      const readStateFresh = readMutationSeq === readSeqAtStart;
      const previousCount = Math.max(0, Number(activityUnreadCount || 0));
      const nextCount = Math.max(0, Number(res?.count || 0));
      activityAvailable = true;
      if (readStateFresh) activityUnreadCount = nextCount;
      renderActivityChrome();
      if (!activityBaselineReady) {
        // Seed the ids of notifications that predate this sign-in so fallback
        // polling only announces genuinely new friend activity.
        if (nextCount === 0 || typeof client?.listActivity !== 'function') activityBaselineReady = true;
        else void seedActivityBaseline();
      } else if (readStateFresh && nextCount > previousCount) {
        void scanActivityForNewItems();
      }
    } catch (error) {
      if (epoch !== session.epoch() || seq !== activityRequestSeq) return;
      if (activeGetSeq === seq) activeGetSeq = 0;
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
    activeGetSeq = seq;
    readsDuringLoad.clear();
    markAllDuringLoad = false;
    setStatus(els.activityStatus, 'loading', true);
    try {
      const page = await client.listActivity({ limit: ACTIVITY_LIST_LIMIT });
      if (epoch !== session.epoch() || seq !== activityRequestSeq || !session.signedIn()) return;
      if (activeGetSeq === seq) activeGetSeq = 0;
      activityAvailable = true;
      const rawItems = Array.isArray(page?.items) ? page.items : [];
      const allMarked = markAllPending || markAllDuringLoad;
      let flipped = 0;
      const items = rawItems.map((item) => {
        if (!item || item.read || !item.id) return item;
        if (allMarked || pendingReadIds.has(item.id) || readsDuringLoad.has(item.id)) {
          flipped += 1;
          return { ...item, read: true };
        }
        return item;
      });
      observeActivityItems(items, { announceNew: activityBaselineReady });
      activityBaselineReady = true;
      activityItems = items;
      if (allMarked) {
        activityUnreadCount = 0;
      } else if (page?.unreadCount !== undefined || flipped > 0) {
        const baseCount = page?.unreadCount !== undefined ? Number(page.unreadCount || 0) : Number(activityUnreadCount || 0);
        activityUnreadCount = Math.max(0, baseCount - flipped);
      }
      setStatus(els.activityStatus, activityItems.length ? '' : 'activityEmpty', !activityItems.length);
      renderActivityChrome();
    } catch (error) {
      if (epoch !== session.epoch() || seq !== activityRequestSeq) return;
      if (activeGetSeq === seq) activeGetSeq = 0;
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
    const changed = applyItemReadLocal(id);
    if (changed && id && activeGetSeq !== 0) readsDuringLoad.add(id);
    return changed;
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
    if (markAllPending || !activityItems.length || typeof client.markActivityRead !== 'function') return;
    const epoch = session.epoch();
    const generation = activityGeneration;
    const previousItems = activityItems;
    const previousUnreadCount = activityUnreadCount;
    const previousUnreadIds = new Set(activityUnreadIds);
    markAllPending = true;
    activityItems = activityItems.map((item) => (item && item.id ? { ...item, read: true } : item));
    activityUnreadIds.clear();
    activityUnreadCount = 0;
    readMutationSeq += 1;
    renderActivityChrome();
    let request;
    try {
      request = client.markActivityRead(null);
    } catch (error) {
      request = Promise.reject(error);
    }
    void Promise.resolve(request).then(() => {
      if (epoch !== session.epoch() || generation !== activityGeneration) return;
      markAllPending = false;
      if (activeGetSeq !== 0) markAllDuringLoad = true;
    }, () => {
      if (epoch !== session.epoch() || generation !== activityGeneration) return;
      markAllPending = false;
      activityItems = previousItems;
      activityUnreadCount = previousUnreadCount;
      activityUnreadIds.clear();
      for (const id of previousUnreadIds) activityUnreadIds.add(id);
      readMutationSeq += 1;
      renderActivityChrome();
    });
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
