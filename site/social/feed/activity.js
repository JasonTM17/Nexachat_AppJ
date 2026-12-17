import { SocialSessionError } from '../social-client.js';

// Use a single request sequence for unread counts and lists. A late summary
// must never replace a newer list response, including after sign-out.
export function createActivity({
  client, session, els, el, t, setStatus, createAvatarNode, openPost, openFriends, openAuthorProfile,
}) {
  let activityAvailable = null;
  let activityUnreadCount = 0;
  let activityItems = [];
  let activityRequestSeq = 0;

  function clear() {
    activityRequestSeq += 1;
    activityAvailable = null;
    activityUnreadCount = 0;
    activityItems = [];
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

  async function refreshActivitySummary() {
    if (!session.signedIn() || !session.enabled() || typeof client?.getActivityUnreadCount !== 'function') {
      return;
    }
    const epoch = session.epoch();
    const seq = ++activityRequestSeq;
    try {
      const res = await client.getActivityUnreadCount();
      if (epoch !== session.epoch() || seq !== activityRequestSeq || !session.signedIn()) return;
      activityAvailable = true;
      activityUnreadCount = Number(res?.count || 0);
      renderActivityChrome();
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
      const page = await client.listActivity({ limit: 20 });
      if (epoch !== session.epoch() || seq !== activityRequestSeq || !session.signedIn()) return;
      activityAvailable = true;
      activityItems = Array.isArray(page?.items) ? page.items : [];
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
    activityUnreadCount = 0;
    renderActivityChrome();
    void client.markActivityRead(null).catch(() => {});
  });

  return {
    clear, render: renderActivityChrome, refresh: refreshActivitySummary,
    poll() {
      if (!els.activityDisclosure?.open && activityAvailable !== false) void refreshActivitySummary();
    },
  };
}
