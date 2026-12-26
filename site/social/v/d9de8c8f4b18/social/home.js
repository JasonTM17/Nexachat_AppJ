import { resolveCopy } from './i18n/registry.js';
import { SocialSessionError } from './social-client.js';

const batchSize = 24;
const snapshotLifetime = 30_000;
const labels = {
  vi: {
    nav: 'Lối tắt', aside: 'Ghi chú và bạn bè', profile: 'Chỉnh sửa tài khoản', more: 'Xem thêm', mine: 'Bài viết của tôi',
    friends: 'Bạn bè', messages: 'Tin nhắn', requests: 'Lời mời kết bạn', discover: 'Tìm bạn mới', bots: 'Bot của tôi',
    active: 'Bạn bè đang hoạt động', offline: 'Bạn bè ngoại tuyến', search: 'Tìm bạn bè', all: 'Xem tất cả bạn bè',
    noOffline: 'Không có bạn nào ngoại tuyến.', unavailable: 'Chưa có dữ liệu ngoại tuyến.',
    pending: 'Đang tìm bạn…', retry: 'Thử lại', failed: 'Chưa tải được danh sách bạn bè.',
    empty: 'Chưa có bạn nào đang hoạt động.', missing: 'Không tìm thấy tên này.', chat: 'Nhắn tin với ',
  },
  en: {
    nav: 'Shortcuts', aside: 'Notes and friends', profile: 'Edit account', more: 'Show more', mine: 'My posts',
    friends: 'Friends', messages: 'Messages', requests: 'Friend requests', discover: 'Find friends', bots: 'My bots',
    active: 'Active friends', offline: 'Offline friends', search: 'Find friends', all: 'View all friends',
    noOffline: 'No friends are offline.', unavailable: 'Offline list unavailable.',
    pending: 'Finding friends…', retry: 'Try again', failed: 'Could not load friends.',
    empty: 'No friends are active right now.', missing: 'No matching names.', chat: 'Message ',
  },
};

export const fold = value => value.trim().toLowerCase().normalize('NFD').replace(/\p{M}/gu, '').replace(/đ/g, 'd');

export function initHome({ $, doc, el, client, avatar, chat, profile, bots = null, expireSession, onSettled = null }) {
  const get = name => $('home-' + name);
  const rail = get('online');
  const search = get('search');
  if (!rail || !get('people') || !search) return null;
  let viewer;
  let onFeed = false;
  let railHeld = false;
  let snapshot;
  let expiry;
  let returnPosition;
  let copy = labels.vi;
  let generation = 0;
  let loading = false;
  let state = 'pending';
  const online = group('', 'empty');
  const offline = group('offline-', 'noOffline');
  const groups = [online, offline];

  function group(prefix, empty) {
    return {
      list: get(prefix + 'people'), more: get(prefix + 'more'), count: get(prefix + 'count'),
      status: get(prefix + 'status'), rows: new Map(), people: [], limit: batchSize, empty,
    };
  }

  function badge(id, count) {
    const node = get(id);
    node.hidden = !Number.isInteger(count) || count < 1;
    node.textContent = node.hidden ? '' : count > 99 ? '99+' : String(count);
  }

  function makeRow(person, rows) {
    const button = el('button', 'home-person');
    button.type = 'button';
    const face = el('span', 'home-face');
    face.append(avatar(person, 'avatar-sm'));
    const symbol = el('span', 'home-message-icon');
    symbol.append(el('span'));
    symbol.setAttribute('aria-hidden', 'true');
    button.append(face, el('span', 'home-person-name', person.displayName), symbol);
    button.addEventListener('click', () => {
      if (viewer && rows.get(person.userId)?.button === button) void chat.openDirectWithUser(person.userId);
    });
    return { button, person };
  }

  function render() {
    const query = fold(search.value || '');
    for (const section of groups) renderGroup(section, query);
    get('retry').hidden = state !== 'failed';
    syncRail();
  }

  // A fully loaded friend snapshot with no active or offline people carries no
  // information on the feed; collapse the empty friends rail instead of leaving
  // a tall dead card above/below the stream. Pending, failed, unavailable
  // (offline === null) and active search states stay visible so users can
  // retry, see status, and keep typing.
  function syncRail() {
    const loadedEmpty = state === ''
      && Array.isArray(online.people) && Array.isArray(offline.people)
      && online.people.length === 0 && offline.people.length === 0
      && !search.value.trim();
    rail.hidden = !onFeed || loadedEmpty || railHeld;
  }

  // Keep the rail out of layout until the sibling notes panel has hydrated so
  // its arrival never pushes the friends card down (no post-load layout shift).
  function holdRail(held) {
    const next = Boolean(held);
    if (railHeld === next) return;
    railHeld = next;
    syncRail();
  }

  function renderGroup(section, query) {
    const { rows, list, limit, count, status, more } = section;
    const people = section.people || [];
    const filtered = query ? people.filter(person => fold(person.displayName).includes(query)) : people;
    const matches = filtered.slice(0, limit);
    more.hidden = matches.length === filtered.length;
    const ids = new Set(matches.map(person => person.userId));
    for (const [id, row] of rows) {
      if (!ids.has(id)) {
        if (doc.activeElement === row.button) search.focus({ preventScroll: true });
        row.button.remove();
        rows.delete(id);
      }
    }
    matches.forEach((person, index) => {
      let row = rows.get(person.userId);
      if (!row || row.person.avatarUrl !== person.avatarUrl || row.person.displayName !== person.displayName) {
        const focused = row && doc.activeElement === row.button;
        row?.button.remove();
        row = makeRow(person, rows);
        rows.set(person.userId, row);
        list.insertBefore(row.button, list.children[index] || null);
        if (focused) row.button.focus({ preventScroll: true });
      } else if (list.children[index] !== row.button) {
        list.insertBefore(row.button, list.children[index] || null);
      }
      row.button.setAttribute('aria-label', copy.chat + person.displayName);
    });
    const key = state || (!section.people ? 'unavailable' : !people.length ? section.empty : !matches.length ? 'missing' : '');
    const text = section === offline && state ? '' : copy[key] || '';
    if (status.textContent !== text) status.textContent = text;
    count.hidden = Boolean(state) || !section.people;
    count.textContent = count.hidden ? '' : String(people.length);
  }

  function forget() {
    clearTimeout(expiry);
    snapshot = null;
    returnPosition = null;
  }

  function showSnapshot() {
    online.people = snapshot.online;
    offline.people = snapshot.offline;
    badge('incoming', snapshot.incoming);
    state = '';
  }

  // Restore only this session's last server result while config and presence reload.
  function resume() {
    if (!onFeed || doc.hidden || !snapshot || state !== 'pending') return;
    const remaining = snapshot.until - Date.now();
    if (remaining <= 0) return forget();
    showSnapshot();
    render();
    if (returnPosition) {
      const { pageY, panelY, strips, focused } = returnPosition;
      returnPosition = null;
      const panel = $('context-panel');
      if (panel) panel.scrollTop = panelY;
      groups.forEach(({ list }, i) => {
        if (list.parentElement) list.parentElement.scrollLeft = strips[i];
      });
      // Removing the rail can clamp the document scroll even on a sticky sidebar.
      if (doc.scrollingElement) doc.scrollingElement.scrollTop = pageY;
      if (focused && doc.activeElement === search) {
        focused.section.rows.get(focused.id)?.button.focus({ preventScroll: true });
      }
    }
    clearTimeout(expiry);
    expiry = setTimeout(() => {
      forget();
      clearRows();
    }, remaining);
  }

  // The existing 30-second notification timer drives updates.
  async function refresh(force = false) {
    if (force) forget();
    if (!onFeed || doc.hidden || (loading && !force)) return;
    const token = ++generation;
    loading = true;
    try {
      const data = await client.getActiveFriends();
      if (token !== generation || doc.hidden) return;
      if (!Array.isArray(data?.online)) throw new Error('Missing friends');
      const seen = new Set([viewer]);
      const unique = person => {
        if (!person?.userId || seen.has(person.userId) || typeof person.displayName !== 'string') return false;
        seen.add(person.userId);
        return true;
      };
      forget();
      snapshot = {
        online: data.online.filter(unique),
        // Hidden presence is never inferred to be offline.
        offline: Array.isArray(data.offline) ? data.offline.filter(unique) : null,
        incoming: data.incomingCount,
        until: Date.now() + snapshotLifetime,
      };
      showSnapshot();
    } catch (error) {
      if (token !== generation) return;
      forget();
      if (error instanceof SocialSessionError) {
        expireSession();
        return;
      }
      for (const section of groups) section.people = [];
      badge('incoming', 0);
      state = 'failed';
    } finally {
      if (token === generation) {
        loading = false;
        render();
        onSettled?.();
      }
    }
  }

  function membershipChanged() {
    clearRows();
    void refresh(true);
  }

  function pause() {
    // Save only geometry and a session-scoped focus key, never detached DOM nodes.
    returnPosition = null;
    if (doc.hidden && onFeed && snapshot && !state) {
      returnPosition = {
        pageY: doc.scrollingElement?.scrollTop || 0,
        panelY: $('context-panel')?.scrollTop || 0,
        strips: groups.map(({ list }) => list.parentElement?.scrollLeft || 0),
      };
      for (const section of groups) {
        for (const [id, row] of section.rows) {
          if (row.button === doc.activeElement) returnPosition.focused = { section, id };
        }
      }
    }
    generation++;
    clearTimeout(expiry);
    if (snapshot) expiry = setTimeout(forget, Math.max(0, snapshot.until - Date.now()));
    loading = false;
    clearRows();
  }

  function clearRows() {
    for (const section of groups) section.people = [];
    state = 'pending';
    badge('incoming', 0);
    render();
  }

  function showProfile(person) {
    get('name').textContent = person?.displayName || '';
    get('avatar').replaceChildren(...(person && viewer ? [avatar(person)] : []));
  }

  function setViewer(person, visible = true) {
    const id = person?.id || person?.userId || null;
    const show = Boolean(id && visible);
    if (viewer === id && show === onFeed) return;
    if (viewer !== id) forget();
    viewer = id;
    onFeed = show;
    get('nav').hidden = !show;
    syncRail();
    for (const section of groups) section.limit = batchSize;
    search.value = '';
    pause();
    showProfile(show ? person : null);
    if (show) {
      resume();
      void refresh();
    }
  }

  function translate(lang) {
    copy = resolveCopy(labels, lang, 'home');
    get('nav').setAttribute('aria-label', copy.nav);
    rail.setAttribute('aria-label', copy.friends);
    $('context-panel').setAttribute('aria-label', copy.aside);
    for (const node of doc.querySelectorAll('[data-home]')) node.textContent = copy[node.dataset.home];
    search.placeholder = copy.search;
    search.setAttribute('aria-label', copy.search);
    render();
  }

  search.addEventListener('input', () => {
    for (const section of groups) section.limit = batchSize;
    render();
  });
  for (const section of groups) {
    section.more.addEventListener('click', () => {
      const start = section.list.children.length;
      section.limit += batchSize;
      render();
      section.list.children[start]?.focus();
    });
  }
  get('profile').addEventListener('click', event => profile(event.currentTarget));
  get('messages').addEventListener('click', () => chat.setActiveView('chat'));
  get('mine').addEventListener('click', () => {
    $('feed-filter-mine').click();
    $('feed-title').scrollIntoView({ block: 'start' });
    $('feed-title').focus({ preventScroll: true });
  });
  for (const [id, tab] of Object.entries({ friends: 'friends', all: 'friends', requests: 'incoming', discover: 'suggestions' })) {
    get(id).addEventListener('click', () => chat.openFriends(tab));
  }
  get('bots')?.addEventListener('click', (event) => bots?.(event.currentTarget));
  get('retry').addEventListener('click', () => void refresh(true));
  return {
    translate, refresh, membershipChanged, pause, resume, setViewer, holdRail, profile: showProfile, people: () => groups.flatMap(section => section.people || []),
    unread: count => badge('unread', count),
    mine: on => get('mine').setAttribute('aria-pressed', String(on)),
  };
}
