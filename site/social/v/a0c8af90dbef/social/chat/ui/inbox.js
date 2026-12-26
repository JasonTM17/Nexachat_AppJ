import { createInboxActions } from './inbox-actions.js';
import { sameValue } from '../domain/messages.js';

function fold(text) {
  return text.toLowerCase().normalize('NFD').replace(/\p{M}/gu, '').replace(/đ/g, 'd');
}

export function createInboxView({
  client, win, onReportConversation, refreshInbox, handleChatError, changed, removeLocal,
  doc, els, tr, el, avatarNodeFor, clearStatus, showStatus, presenter, openConversation, getState, preferences,
  confirm,
}) {
  const { formatRelativeTime, conversationTitle, conversationAvatarTarget, snippetForConversation } = presenter;
  let rows = new Map();
  const menu = createInboxActions({
    doc, win, client, tr, el, getState, onReportConversation, refreshInbox, removeLocal, confirm,
    notify: key => showStatus(els.inboxStatus, tr(key), true), handleChatError, presenter, avatarNodeFor,
    onChange: () => { renderInbox(); changed(); },
  });

  function focusInbox(conversationId) {
    const row = Array.from(els.inboxList?.children || [])
      .find((item) => item.dataset.conversationId === conversationId);
    (row || els.searchInput)?.focus();
  }

  function syncFilterTabs(filterMode) {
    for (const [node, mode] of [
      [els.filterAll, 'all'],
      [els.filterUnread, 'unread'],
      [els.filterArchived, 'archived'],
      [els.filterGroups, 'groups'],
    ]) {
      if (!node) continue;
      node.classList.toggle('is-active', filterMode === mode);
      node.setAttribute('aria-pressed', String(filterMode === mode));
      if (filterMode === mode && doc.activeElement === node) {
        node.scrollIntoView?.({ inline: 'nearest', block: 'nearest' });
      }
    }
  }

  function renderInboxStatus(visible = false) {
    const {
      filterMode, searchTerm, loadingInbox, inboxLoaded, inboxLoadFailed, conversations,
      archivedConversationsFailed, archivedConversationsLoading, archivedConversationsLoaded,
    } = getState();
    const showArchived = filterMode === 'archived';
    const archivedBusy = showArchived && archivedConversationsLoading && !archivedConversationsLoaded;
    const archivedError = showArchived && archivedConversationsFailed && !archivedConversationsLoading;
    let retry = false;
    let text = '';
    let info = false;
    let showEmptyInbox = false;
    if (loadingInbox && (!inboxLoaded || inboxLoadFailed)) {
      text = tr('loadingInbox');
      info = true;
    } else if (inboxLoadFailed) {
      text = tr(conversations.length ? 'inboxRefreshError' : 'inboxError');
      retry = !loadingInbox;
    } else if (archivedBusy) {
      text = tr('loadingInbox');
      info = true;
    } else if (archivedError) {
      text = tr(archivedConversationsLoaded ? 'archivedRefreshError' : 'archivedLoadError');
      retry = true;
    } else if (inboxLoaded && !visible) {
      const key = searchTerm.trim() ? 'inboxNoMatches'
        : filterMode === 'unread' ? 'unreadEmpty'
          : filterMode === 'archived' ? 'archivedEmpty'
            : filterMode === 'groups' ? 'groupsEmpty' : 'inboxEmpty';
      if (key === 'inboxEmpty' && conversations.length === 0) {
        showEmptyInbox = true;
        info = true;
      } else {
        text = tr(key);
        info = true;
      }
    }
    if (els.inboxEmpty) els.inboxEmpty.hidden = !showEmptyInbox;
    // Keep the desktop "choose a conversation" placeholder hidden whenever the
    // inbox truly has nothing to choose (rich empty, search, or filter-empty).
    if (els.workspaceSection) {
      els.workspaceSection.dataset.inboxEmpty = String(inboxLoaded && conversations.length === 0);
    }
    if (els.inboxRetry) {
      els.inboxRetry.hidden = !retry;
      els.inboxRetry.textContent = tr('tryAgain');
    }
    if (text) {
      showStatus(els.inboxStatus, text, info);
    } else {
      clearStatus(els.inboxStatus);
    }
  }

  function renderInbox() {
    if (!els.inboxList) return;
    const focusedConversationId = doc.activeElement?.dataset?.conversationId;
    const { conversations, filterMode, searchTerm, activeConversationId, lang } = getState();
    const next = new Map();

    syncFilterTabs(filterMode);
    // Filters are noise before the first conversation exists; keep their
    // state/ARIA and bring them back as soon as any conversation is present.
    if (els.filterTabs) els.filterTabs.hidden = conversations.length === 0 && filterMode === 'all';

    const q = fold(searchTerm.trim());
    const visible = conversations.filter((conv) => {
      if (!q && preferences?.hidden(conv)) return false;
      if (filterMode === 'archived') {
        if (!conv.archived) return false;
      } else {
        if (conv.archived) return false;
        if (filterMode === 'unread' && !(Number(conv.unreadCount || 0) > 0)) return false;
        if (filterMode === 'groups' && conv.type !== 'GROUP') return false;
      }
      if (q) {
        const matches = [conversationTitle(conv), snippetForConversation(conv)]
          .some(text => fold(text).includes(q));
        const memberMatches = (member) => {
          const real = member?.displayName || '';
          const label = typeof presenter.displayNameFor === 'function'
            ? presenter.displayNameFor(member?.userId, real)
            : real;
          return fold(label || '').includes(q) || fold(real).includes(q);
        };
        if (!matches && !conv.members?.some(memberMatches)) return false;
      }
      return true;
    });

    renderInboxStatus(visible.length > 0);
    if (!visible.length) {
      clear();
      if (focusedConversationId) focusInbox(focusedConversationId);
      return;
    }
    for (const conv of visible) {
      const key = [
        lang, conv.lastMessage?.createdAt, conv.id === activeConversationId, conv.type, Boolean(conv.peerPresence?.online), Boolean(conv.pinned), conv.streakCount,
        Math.max(0, Number(conv.activeCallParticipants || 0)), Boolean(conv.activeCallVideo),
        conversationTitle(conv), conversationAvatarTarget(conv), snippetForConversation(conv),
        Math.max(0, Number(conv.unreadCount || 0)),
      ];
      const cached = rows.get(conv.id);
      if (cached && sameValue(key, cached.key)) {
        const stamp = cached.btn.querySelector?.('.chat-row-time');
        if (stamp && conv.lastMessage?.createdAt) {
          const label = formatRelativeTime(conv.lastMessage.createdAt);
          if (stamp.textContent !== label) stamp.textContent = label;
        }
        next.set(conv.id, cached);
        continue;
      }
      const btn = el('button', 'chat-inbox-row');
      btn.type = 'button';
      btn.dataset.conversationId = conv.id;
      const isSelected = conv.id === activeConversationId;
      if (isSelected) btn.classList.add('is-active');
      if (Number(conv.unreadCount || 0) > 0) btn.classList.add('has-unread');
      btn.setAttribute('aria-current', isSelected ? 'true' : 'false');

      const avatarWrap = el('span', 'chat-row-avatar-wrap');
      avatarWrap.append(avatarNodeFor(conversationAvatarTarget(conv), 'avatar-sm'));
      if (conv.type === 'DIRECT' && conv.peerPresence?.online) {
        const dot = el('span', 'chat-presence-dot');
        dot.setAttribute('aria-hidden', 'true');
        avatarWrap.append(dot);
      }

      const main = el('span', 'chat-row-main');
      const top = el('span', 'chat-row-top');
      const titleEl = el('span', 'chat-row-title', conversationTitle(conv));
      top.append(titleEl);
      if (conv.pinned) {
        top.append(el('span', 'chat-pin-tag', tr('pinnedTag')));
      }
      const timeText = conv.lastMessage?.createdAt ? formatRelativeTime(conv.lastMessage.createdAt) : '';
      if (timeText) {
        const stamp = el('time', 'chat-row-time', timeText);
        stamp.dateTime = conv.lastMessage.createdAt;
        stamp.title = new Date(stamp.dateTime).toLocaleString(lang === 'vi' ? 'vi-VN' : 'en-US');
        top.append(stamp);
      }

      const bottom = el('span', 'chat-row-bottom');
      bottom.append(el('span', 'chat-row-snippet', snippetForConversation(conv)));
      const activeCallCount = conv.type === 'GROUP' ? Math.max(0, Math.trunc(Number(conv.activeCallParticipants) || 0)) : 0;
      if (activeCallCount > 0) {
        const isVideo = Boolean(conv.activeCallVideo);
        const callPill = el('span', 'chat-group-call-pill' + (isVideo ? ' is-video' : ''),
          tr('groupCallInboxPill', { count: activeCallCount }));
        const callLabel = tr(isVideo ? 'groupCallInboxLabelVideo' : 'groupCallInboxLabelVoice', { count: activeCallCount });
        callPill.title = callLabel;
        callPill.setAttribute('aria-label', callLabel);
        bottom.append(callPill);
      }
      if (conv.type === 'DIRECT' && Number.isInteger(conv.streakCount) && conv.streakCount > 0) {
        const streak = el('span', 'chat-streak-pill', '🔥 ' + conv.streakCount);
        streak.title = tr('streakDays', { n: conv.streakCount });
        streak.setAttribute('aria-label', streak.title);
        bottom.append(streak);
      }
      const unread = Math.max(0, Number(conv.unreadCount || 0));
      if (unread > 0) {
        const badge = el('span', 'chat-unread-pill', unread > 99 ? '99+' : String(unread));
        badge.title = tr('unreadCount', { n: unread });
        badge.setAttribute('aria-label', badge.title);
        bottom.append(badge);
      }

      main.append(top, bottom);
      btn.append(avatarWrap, main);
      menu.bind(btn, conv.id, () => void openConversation(conv.id));
      next.set(conv.id, { key, btn });
    }
    const buttons = Array.from(next.values(), (entry) => entry.btn);
    const current = els.inboxList.children;
    if (buttons.length !== current.length || buttons.some((btn, i) => btn !== current[i])) {
      const scroll = els.inboxList.scrollTop;
      els.inboxList.replaceChildren(...buttons);
      els.inboxList.scrollTop = scroll;
    }
    rows = next;
    if (focusedConversationId && doc.activeElement !== next.get(focusedConversationId)?.btn) focusInbox(focusedConversationId);
  }

  function clear() {
    menu.close();
    rows.clear();
    els.inboxList?.replaceChildren();
  }

  return { closeActions: menu.close, focusInbox, renderInboxStatus, renderInbox, clear };
}
