import { SocialSessionError } from './social-client.js';

const batchSize = 24;
const labels = {
  vi: {
    nav: 'Lối tắt', aside: 'Ghi chú và bạn bè', profile: 'Xem hồ sơ', more: 'Xem thêm', mine: 'Bài viết của tôi',
    friends: 'Bạn bè', messages: 'Tin nhắn', requests: 'Lời mời kết bạn', discover: 'Tìm bạn mới',
    active: 'Bạn bè đang hoạt động', search: 'Tìm bạn online', all: 'Xem tất cả bạn bè',
    pending: 'Đang tìm bạn…', retry: 'Thử lại', failed: 'Chưa tải được danh sách bạn bè.',
    empty: 'Chưa có bạn nào đang hoạt động.', missing: 'Không tìm thấy tên này.', chat: 'Nhắn tin với ',
  },
  en: {
    nav: 'Shortcuts', aside: 'Notes and friends', profile: 'View profile', more: 'Show more', mine: 'My posts',
    friends: 'Friends', messages: 'Messages', requests: 'Friend requests', discover: 'Find friends',
    active: 'Active friends', search: 'Find friends', all: 'View all friends',
    pending: 'Finding friends…', retry: 'Try again', failed: 'Could not load friends.',
    empty: 'No friends are active right now.', missing: 'No matching names.', chat: 'Message ',
  },
};

const fold = value => value.trim().toLowerCase().normalize('NFD').replace(/\p{M}/gu, '').replace(/đ/g, 'd');

export function initHome({ $, doc, el, client, avatar, chat, profile, expireSession }) {
  const get = name => $('home-' + name);
  const rail = get('online');
  const search = get('search');
  const list = get('people');
  if (!rail || !list || !search) return null;
  let viewer;
  let copy = labels.vi;
  let people = [];
  let limit = batchSize;
  let generation = 0;
  let loading = false;
  let state = 'pending';
  const rows = new Map();

  function badge(id, count) {
    const node = get(id);
    node.hidden = !Number.isInteger(count) || count < 1;
    node.textContent = node.hidden ? '' : count > 99 ? '99+' : String(count);
  }

  function makeRow(person) {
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
    const filtered = query ? people.filter(person => fold(person.displayName).includes(query)) : people;
    const matches = filtered.slice(0, limit);
    get('more').hidden = matches.length === filtered.length;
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
        row = makeRow(person);
        rows.set(person.userId, row);
        list.insertBefore(row.button, list.children[index] || null);
        if (focused) row.button.focus({ preventScroll: true });
      } else if (list.children[index] !== row.button) {
        list.insertBefore(row.button, list.children[index] || null);
      }
      row.button.setAttribute('aria-label', copy.chat + person.displayName);
    });
    const status = state || (!people.length ? 'empty' : !matches.length ? 'missing' : '');
    const text = copy[status] || '';
    if (get('status').textContent !== text) get('status').textContent = text;
    get('retry').hidden = state !== 'failed';
    get('count').hidden = Boolean(state);
    get('count').textContent = state ? '' : String(people.length);
  }

  // The existing 30-second notification timer drives updates. Invalidate in-flight
  // snapshots on account changes, tab suspension and membership changes.
  async function refresh(force = false) {
    if (!viewer || doc.hidden || (loading && !force)) return;
    const token = ++generation;
    loading = true;
    try {
      const data = await client.getActiveFriends();
      if (token !== generation || doc.hidden) return;
      if (!Array.isArray(data?.online)) throw new Error('Missing friends');
      const seen = new Set([viewer]);
      people = data.online.filter(person => {
        if (!person?.userId || seen.has(person.userId) || typeof person.displayName !== 'string') return false;
        seen.add(person.userId);
        return true;
      });
      badge('incoming', data.incomingCount);
      state = '';
    } catch (error) {
      if (token !== generation) return;
      if (error instanceof SocialSessionError) {
        expireSession();
        return;
      }
      people = [];
      badge('incoming', 0);
      state = 'failed';
    } finally {
      if (token === generation) {
        loading = false;
        render();
      }
    }
  }

  function pause() {
    generation++;
    loading = false;
    people = [];
    state = 'pending';
    badge('incoming', 0);
    render();
  }

  function showProfile(person) {
    get('name').textContent = person?.displayName || '';
    get('avatar').replaceChildren(...(person && viewer ? [avatar(person)] : []));
  }

  function setViewer(person) {
    const id = person?.id || person?.userId || null;
    if (viewer === id) return;
    viewer = id;
    get('nav').hidden = rail.hidden = !viewer;
    limit = batchSize;
    search.value = '';
    pause();
    showProfile(person);
    if (viewer) void refresh();
  }

  function translate(lang) {
    copy = labels[lang] || labels.vi;
    get('nav').setAttribute('aria-label', copy.nav);
    $('context-panel').setAttribute('aria-label', copy.aside);
    for (const node of doc.querySelectorAll('[data-home]')) node.textContent = copy[node.dataset.home];
    search.placeholder = copy.search;
    search.setAttribute('aria-label', copy.search);
    render();
  }

  search.addEventListener('input', () => {
    limit = batchSize;
    render();
  });
  get('more').addEventListener('click', () => {
    const start = list.children.length;
    limit += batchSize;
    render();
    list.children[start]?.focus();
  });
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
  get('retry').addEventListener('click', () => void refresh(true));
  return {
    translate, refresh, pause, setViewer, profile: showProfile, people: () => people,
    unread: count => badge('unread', count),
    mine: on => get('mine').setAttribute('aria-pressed', String(on)),
  };
}
