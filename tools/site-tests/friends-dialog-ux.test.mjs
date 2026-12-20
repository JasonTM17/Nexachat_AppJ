import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { initFriends } from '../../site/social/chat/people/friends.js';

const HTML = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
const APP_JS = readFileSync(new URL('../../site/social/social-app.js', import.meta.url), 'utf8');
const GROUPS_CSS = readFileSync(new URL('../../site/social/styles/groups.css', import.meta.url), 'utf8');

const flush = () => new Promise((resolve) => setTimeout(resolve, 0));

class ShimClassList {
  constructor(node) { this.node = node; }
  values() { return new Set((this.node.className || '').split(/\s+/).filter(Boolean)); }
  save(values) { this.node.className = [...values].join(' '); }
  contains(name) { return this.values().has(name); }
  add(...names) { const values = this.values(); names.forEach((name) => values.add(name)); this.save(values); }
  remove(...names) { const values = this.values(); names.forEach((name) => values.delete(name)); this.save(values); }
  toggle(name, force) {
    const values = this.values();
    const on = force === undefined ? !values.has(name) : Boolean(force);
    if (on) values.add(name); else values.delete(name);
    this.save(values);
    return on;
  }
}

function matchCompound(node, compound) {
  let rest = compound.trim();
  const token = /^([a-zA-Z][\w-]*)|^#([\w-]+)|^\.([\w-]+)|^\[([\w-]+)(?:=(?:"([^"]*)"|'([^']*)'|([^\]]*)))?\]/;
  while (rest.length) {
    const match = token.exec(rest);
    if (!match) throw new Error(`Unsupported selector: ${compound}`);
    if (match[1] && node.tagName !== match[1].toUpperCase()) return false;
    if (match[2] && node.getAttribute('id') !== match[2]) return false;
    if (match[3] && !node.classList.contains(match[3])) return false;
    if (match[4]) {
      if (!node.hasAttribute(match[4])) return false;
      const expected = match[5] ?? match[6] ?? match[7];
      if (expected !== undefined && node.getAttribute(match[4]) !== expected) return false;
    }
    rest = rest.slice(match[0].length);
  }
  return true;
}

function matchesSelector(node, selector) {
  return selector.split(',').some((branch) => {
    const parts = branch.trim().split(/\s+/).filter(Boolean);
    if (!parts.length || !matchCompound(node, parts.at(-1))) return false;
    let ancestor = node.parentElement;
    for (let i = parts.length - 2; i >= 0; i -= 1) {
      while (ancestor && !matchCompound(ancestor, parts[i])) ancestor = ancestor.parentElement;
      if (!ancestor) return false;
      ancestor = ancestor.parentElement;
    }
    return true;
  });
}

class ShimNode {
  constructor(tag, doc) {
    this.tagName = tag.toUpperCase();
    this.ownerDocument = doc;
    this.attributes = new Map();
    this.children = [];
    this.parentElement = null;
    this.text = '';
    this.listeners = new Map();
    this.className = '';
    this.classList = new ShimClassList(this);
    this.dataset = new Proxy({}, {
      get: (_, key) => this.getAttribute('data-' + String(key).replace(/[A-Z]/g, (c) => '-' + c.toLowerCase())) ?? undefined,
      set: (_, key, value) => {
        this.setAttribute('data-' + String(key).replace(/[A-Z]/g, (c) => '-' + c.toLowerCase()), String(value));
        return true;
      },
      deleteProperty: (_, key) => {
        this.removeAttribute('data-' + String(key).replace(/[A-Z]/g, (c) => '-' + c.toLowerCase()));
        return true;
      },
    });
  }

  get id() { return this.getAttribute('id') || ''; }
  set id(value) { this.setAttribute('id', value); }
  get hidden() { return this.hasAttribute('hidden'); }
  set hidden(value) { if (value) this.setAttribute('hidden', ''); else this.removeAttribute('hidden'); }
  get disabled() { return this.hasAttribute('disabled'); }
  set disabled(value) { if (value) this.setAttribute('disabled', ''); else this.removeAttribute('disabled'); }

  get textContent() {
    return this.text + this.children.map((child) => (typeof child === 'string' ? child : child.textContent)).join('');
  }
  set textContent(value) {
    this.text = String(value ?? '');
    this.children = [];
  }

  getAttribute(name) {
    const key = String(name).toLowerCase();
    return this.attributes.has(key) ? this.attributes.get(key) : null;
  }
  setAttribute(name, value) {
    const key = String(name).toLowerCase();
    this.attributes.set(key, String(value));
    if (key === 'id') this.ownerDocument.register(this);
  }
  hasAttribute(name) { return this.attributes.has(String(name).toLowerCase()); }
  removeAttribute(name) { this.attributes.delete(String(name).toLowerCase()); }

  appendChild(child) {
    child.parentElement = this;
    this.children.push(child);
    return child;
  }
  append(...nodes) {
    for (const node of nodes) {
      if (typeof node === 'string') this.children.push(node);
      else if (node) this.appendChild(node);
    }
  }
  replaceChildren(...nodes) {
    for (const child of this.children) if (typeof child !== 'string') child.parentElement = null;
    this.text = '';
    this.children = [];
    this.append(...nodes);
  }

  addEventListener(type, fn) {
    if (!this.listeners.has(type)) this.listeners.set(type, []);
    this.listeners.get(type).push(fn);
  }
  dispatchEvent(event) {
    const payload = {
      preventDefault() {},
      ...event,
      type: String(event.type),
      target: event.target || this,
      currentTarget: this,
    };
    for (const fn of [...(this.listeners.get(payload.type) || [])]) fn(payload);
    return true;
  }
  click() {
    if (this.disabled) return false;
    this.dispatchEvent({ type: 'click' });
    return true;
  }
  focus() {
    if (this.disabled) return;
    this.ownerDocument.activeElement = this;
  }
  showModal() { this.setAttribute('open', ''); }
  close() { this.removeAttribute('open'); }

  querySelectorAll(selector) {
    const found = [];
    const visit = (node) => {
      for (const child of node.children) {
        if (typeof child === 'string') continue;
        if (matchesSelector(child, selector)) found.push(child);
        visit(child);
      }
    };
    visit(this);
    return found;
  }
  querySelector(selector) { return this.querySelectorAll(selector)[0] || null; }
}

function makeFriendsEnv({ overview, changeFriendship, openProfile, openChat, signedIn = true } = {}) {
  const ids = new Map();
  const doc = {
    activeElement: null,
    register(node) { const id = node.getAttribute('id'); if (id) ids.set(id, node); },
    createElement(tag) { return new ShimNode(tag, doc); },
    getElementById(id) { return ids.get(id) || null; },
  };
  const add = (tag, id, { className = '', hidden = false, parent = null } = {}) => {
    const node = doc.createElement(tag);
    if (className) node.className = className;
    if (hidden) node.hidden = true;
    node.setAttribute('id', id);
    if (parent) parent.appendChild(node);
    return node;
  };
  const dialog = add('dialog', 'chat-friends-dialog', { className: 'chat-new-group-dialog chat-friends-dialog' });
  add('button', 'chat-friends-close', { className: 'button button-secondary chat-new-group-close', parent: dialog });
  add('div', 'chat-friends-filters', { className: 'friend-filters', parent: dialog });
  add('input', 'chat-friends-search', { hidden: true, parent: dialog });
  add('span', 'chat-friends-results', { className: 'subtle', hidden: true, parent: dialog });
  add('p', 'chat-friends-hint', { className: 'sr-only', parent: dialog });
  add('p', 'chat-friends-status', { className: 'status-message', hidden: true, parent: dialog });
  add('div', 'chat-friends-list', { className: 'friend-list', parent: dialog });
  add('button', 'chat-friends-btn');

  const calls = { profile: [], chat: [], changes: [], changed: 0, errors: [] };
  const $ = (id) => doc.getElementById(id);
  const el = (tag, className, text) => {
    const node = doc.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined) node.textContent = text;
    return node;
  };
  const avatar = (person, sizeClass = '') => {
    const node = el('span', `avatar-initial ${sizeClass}`.trim(), (person.displayName || 'NexaChat').slice(0, 2).toUpperCase());
    return node;
  };
  const client = {
    getFriendOverview: async () => {
      if (typeof overview === 'function') return overview();
      return overview;
    },
    changeFriendship: async (userId, action) => {
      calls.changes.push([userId, action]);
      if (typeof changeFriendship === 'function') return changeFriendship(userId, action);
    },
  };
  const friends = initFriends({
    $, el, avatar, client,
    getUser: () => (signedIn ? { userId: 'u-me', displayName: 'Me' } : null),
    onError: (error) => {
      calls.errors.push(error);
      return false;
    },
    onChanged: () => { calls.changed += 1; },
    openChat: (userId) => calls.chat.push(userId),
    openProfile: (userId, name, trigger) => calls.profile.push([userId, name, trigger]),
  });
  const get = (id) => $(id);
  return { doc, dialog, get, friends, calls };
}

const person = (n, overrides = {}) => ({ userId: 'u-' + n, displayName: 'Person ' + n, ...overrides });
const tabOf = (filters, name) => filters.querySelector(`[data-tab="${name}"]`);
const pressedTabs = (filters) => filters.querySelectorAll('[aria-pressed="true"]').map((node) => node.dataset.tab);

test('opening Friends with an empty friends list lands on suggestions and keeps tab state accessible', async (t) => {
  const suggestions = Array.from({ length: 14 }, (_, index) => person(index + 1));
  const env = makeFriendsEnv({
    overview: { friends: [], suggestions, incoming: [], outgoing: [] },
  });
  t.after(() => env.friends.close());
  const filters = env.get('chat-friends-filters');
  const list = env.get('chat-friends-list');
  const search = env.get('chat-friends-search');

  env.friends.open('friends', null);
  await flush();
  await flush();

  assert.equal(env.dialog.hasAttribute('open'), true);
  const tabs = filters.querySelectorAll('button');
  assert.deepEqual(tabs.map((node) => node.dataset.tab), ['suggestions', 'incoming', 'outgoing', 'friends']);
  assert.deepEqual(pressedTabs(filters), ['suggestions']);
  assert.equal(tabOf(filters, 'friends').getAttribute('aria-pressed'), 'false');
  assert.equal(tabOf(filters, 'friends').classList.contains('is-active'), false);
  assert.equal(tabOf(filters, 'suggestions').classList.contains('is-active'), true);
  assert.equal(env.get('chat-friends-hint').textContent, 'Những người đã tham gia NexaChat. Khi kết bạn, hai bạn sẽ có trong danh bạ của nhau và có thể thấy số điện thoại của nhau.');
  assert.equal(env.get('chat-friends-close').getAttribute('aria-label'), 'Đóng');

  // Every suggestion renders with a 44px avatar/name profile trigger and both actions inline in one row.
  const rows = list.querySelectorAll('.friend-row');
  assert.equal(rows.length, 14);
  assert.equal(list.querySelector('.friend-empty'), null);
  assert.equal(search.hidden, false);
  const row = rows[0];
  assert.deepEqual(row.children.map((node) => node.className), ['friend-avatar-btn', 'friend-name friend-name-btn', 'friend-buttons']);
  assert.deepEqual(
    row.querySelectorAll('button').map((node) => node.dataset.action
      || (node.classList.contains('friend-name-btn') ? 'friend-name-btn' : 'friend-avatar-btn')),
    ['friend-avatar-btn', 'friend-name-btn', 'request', 'hide'],
  );
  assert.equal(row.querySelector('[data-action="request"]').classList.contains('button-primary'), true);
  assert.equal(row.querySelector('[data-action="hide"]').textContent, 'Ẩn');
  assert.equal(row.querySelector('.friend-avatar-btn').getAttribute('aria-label'), 'Xem hồ sơ Person 1');

  // Profile triggers still open the profile; the primary action still sends the request.
  row.querySelector('.friend-avatar-btn').click();
  row.querySelector('.friend-name').click();
  assert.deepEqual(env.calls.profile.map(([id, name]) => [id, name]), [['u-1', 'Person 1'], ['u-1', 'Person 1']]);
  assert.equal(env.calls.profile[0][2], row.querySelector('.friend-avatar-btn'));
  assert.equal(env.calls.profile[1][2], row.querySelector('.friend-name'));

  // English copy updates the active view without losing the selected tab.
  env.friends.setLanguage('en');
  assert.deepEqual(pressedTabs(filters), ['suggestions']);
  assert.equal(env.get('chat-friends-hint').textContent, 'People on NexaChat. Once you become friends, you will be in each other\u2019s contacts and may see each other\u2019s phone numbers.');
  const enRow = list.querySelector('.friend-row');
  assert.equal(enRow.querySelector('[data-action="request"]').textContent, 'Add friend');
  assert.equal(enRow.querySelector('[data-action="hide"]').textContent, 'Hide');
  assert.equal(env.get('chat-friends-close').getAttribute('aria-label'), 'Close');
});

test('manual Friends tab shows an empty state with a primary CTA back to suggestions', async (t) => {
  const suggestions = [person(1), person(2)];
  const env = makeFriendsEnv({
    overview: { friends: [], suggestions, incoming: [], outgoing: [] },
  });
  t.after(() => env.friends.close());
  const filters = env.get('chat-friends-filters');
  const list = env.get('chat-friends-list');
  const search = env.get('chat-friends-search');

  env.friends.open('friends');
  await flush();
  await flush();
  assert.deepEqual(pressedTabs(filters), ['suggestions']);

  tabOf(filters, 'friends').click();
  assert.deepEqual(pressedTabs(filters), ['friends']);
  assert.equal(tabOf(filters, 'suggestions').getAttribute('aria-pressed'), 'false');
  assert.equal(list.querySelectorAll('.friend-row').length, 0);
  assert.equal(search.hidden, true);
  const empty = list.querySelector('.friend-empty');
  assert.ok(empty, 'empty friends state must render a dedicated container');
  assert.equal(empty.querySelector('.subtle').textContent, 'Chưa có bạn bè.');
  const cta = list.querySelector('[data-action="show-suggestions"]');
  assert.ok(cta, 'empty friends state must offer a CTA to suggestions');
  assert.equal(cta.tagName, 'BUTTON');
  assert.equal(cta.type, 'button');
  assert.equal(cta.textContent, 'Xem gợi ý kết bạn');
  assert.equal(cta.classList.contains('button-primary'), true);

  // Switching language keeps the empty state and localizes both message and CTA.
  env.friends.setLanguage('en');
  assert.equal(list.querySelector('.friend-empty .subtle').textContent, 'No friends yet.');
  assert.equal(list.querySelector('[data-action="show-suggestions"]').textContent, 'See friend suggestions');
  assert.deepEqual(filters.querySelectorAll('button').map((node) => node.textContent), ['Suggestions', 'Requests', 'Sent', 'Friends']);

  // The CTA returns to suggestions, restores its rows and moves focus to the active tab.
  list.querySelector('[data-action="show-suggestions"]').click();
  assert.deepEqual(pressedTabs(filters), ['suggestions']);
  assert.equal(filters.querySelector('.is-active'), tabOf(filters, 'suggestions'));
  assert.equal(env.doc.activeElement, tabOf(filters, 'suggestions'));
  assert.equal(list.querySelector('.friend-empty'), null);
  assert.deepEqual(list.querySelectorAll('.friend-name').map((node) => node.textContent), ['Person 1', 'Person 2']);
  assert.equal(search.hidden, false);
});

test('existing friends, other sections and close/reopen keep their expected behavior', async (t) => {
  const friends = [person(7, { displayName: 'Friend Seven' })];
  const incoming = [person(8, { displayName: 'Incoming Eight' })];
  let hideCalls = 0;
  const env = makeFriendsEnv({
    overview: () => ({
      friends,
      suggestions: [person(9)],
      incoming,
      outgoing: [person(10)],
    }),
    changeFriendship: (id, action) => {
      if (action === 'hide') hideCalls += 1;
    },
  });
  t.after(() => env.friends.close());
  const filters = env.get('chat-friends-filters');
  const list = env.get('chat-friends-list');

  // Non-empty friends list keeps the Friends landing tab, with the chat action.
  env.friends.open('friends');
  await flush();
  await flush();
  assert.deepEqual(pressedTabs(filters), ['friends']);
  assert.deepEqual(list.querySelectorAll('.friend-name').map((node) => node.textContent), ['Friend Seven']);
  assert.equal(list.querySelector('[data-action="chat"]').textContent, 'Nhắn tin');
  list.querySelector('[data-action="chat"]').click();
  assert.deepEqual(env.calls.chat, ['u-7']);
  assert.equal(env.dialog.hasAttribute('open'), false);
  assert.equal(env.get('chat-friends-list').children.length, 0);

  // Explicit incoming/outgoing sections are never redirected on landing.
  env.friends.open('incoming', null);
  await flush();
  await flush();
  assert.deepEqual(pressedTabs(filters), ['incoming']);
  assert.deepEqual(list.querySelectorAll('[data-action]').map((node) => node.dataset.action), ['accept', 'decline']);
  env.friends.close();

  env.friends.open('outgoing');
  await flush();
  await flush();
  assert.deepEqual(pressedTabs(filters), ['outgoing']);
  assert.deepEqual(list.querySelectorAll('[data-action]').map((node) => node.dataset.action), ['cancel']);
  env.friends.close();

  // Empty friends redirects only on landing, not after the user switches tabs manually.
  const empty = makeFriendsEnv({
    overview: { friends: [], suggestions: [person(1)], incoming: [person(2)], outgoing: [] },
  });
  t.after(() => empty.friends.close());
  const emptyFilters = empty.get('chat-friends-filters');
  empty.friends.open('friends');
  await flush();
  await flush();
  assert.deepEqual(pressedTabs(emptyFilters), ['suggestions'], 'empty friends with pending requests still lands on suggestions');
  emptyFilters.querySelector('[data-tab="incoming"]').click();
  assert.deepEqual(pressedTabs(emptyFilters), ['incoming']);
  emptyFilters.querySelector('[data-tab="friends"]').click();
  assert.deepEqual(pressedTabs(emptyFilters), ['friends']);
  assert.equal(emptyFilters.querySelector('[data-tab="friends"]').getAttribute('aria-pressed'), 'true');
  assert.ok(empty.get('chat-friends-list').querySelector('[data-action="show-suggestions"]'));

  // Hidden suggestion reloads and close button still work.
  env.friends.close();
  env.friends.open('suggestions');
  await flush();
  await flush();
  const hide = list.querySelector('[data-action="hide"]');
  hide.click();
  await flush();
  await flush();
  assert.equal(hideCalls, 1);
  assert.equal(env.get('chat-friends-status').textContent, 'Đã ẩn gợi ý.');
  assert.equal(list.querySelectorAll('.friend-row').length, 1);
  env.get('chat-friends-close').click();
  assert.equal(env.dialog.hasAttribute('open'), false);
});

test('a failed first load keeps the landing default until Retry succeeds', async (t) => {
  let loads = 0;
  const env = makeFriendsEnv({
    overview: async () => {
      loads += 1;
      if (loads === 1) throw new Error('offline');
      return { friends: [], suggestions: [person(1), person(2)], incoming: [], outgoing: [] };
    },
  });
  t.after(() => env.friends.close());
  const filters = env.get('chat-friends-filters');
  const list = env.get('chat-friends-list');

  env.friends.open('friends');
  await flush();
  await flush();
  assert.match(env.get('chat-friends-status').textContent, /Chưa tải được danh sách bạn bè/);
  const retry = list.querySelector('button');
  assert.ok(retry);
  retry.click();
  await flush();
  await flush();
  assert.equal(loads, 2);
  assert.deepEqual(pressedTabs(filters), ['suggestions']);
  assert.equal(list.querySelectorAll('.friend-row').length, 2);
});

test('friends dialog markup, nav wiring and compact mobile CSS stay in place', () => {
  for (const id of ['chat-friends-dialog', 'chat-friends-close', 'chat-friends-filters', 'chat-friends-search',
    'chat-friends-results', 'chat-friends-hint', 'chat-friends-status', 'chat-friends-list']) {
    assert.match(HTML, new RegExp(`id="${id}"`), `index.html must keep #${id}`);
  }
  assert.match(HTML, /id="chat-friends-filters"[^>]*role="group"[^>]*aria-labelledby="chat-friends-title"/);
  assert.match(APP_JS, /\$\('nav-tab-friends'\)\?\.addEventListener\('click', \(\) => openChatFriends\('friends'\)\);/);
  assert.match(APP_JS, /function openChatFriends\(tab, actorId\) \{[\s\S]*?socialChat\.openFriends\(tab, actorId\);/);

  const css = GROUPS_CSS.replace(/\/\*[\s\S]*?\*\//g, '');
  const mobileStart = css.indexOf('@media (max-width: 480px)');
  assert.ok(mobileStart > 0, 'mobile friends media query must exist');
  const containerStart = css.indexOf('@container (width < 15rem)', mobileStart);
  assert.ok(containerStart > mobileStart, 'narrow-container fallback must follow the mobile rule');
  const mobile = css.slice(mobileStart, containerStart);
  assert.match(mobile, /\.friend-row\s*\{[^}]*grid-template-columns:\s*44px minmax\(0,\s*1fr\) auto/);
  assert.match(mobile, /\.friend-buttons\s*\{[^}]*grid-area:\s*1 \/ 3[^}]*display:\s*flex/);
  assert.match(mobile, /\.friend-buttons \.button\s*\{[^}]*min-width:\s*44px/);
  assert.match(mobile, /\.friend-buttons \.button\s*\{[^}]*min-height:\s*44px/);
  assert.match(mobile, /\.friend-buttons \.button\s*\{[^}]*border-radius:\s*999px/);
  assert.match(mobile, /\.friend-buttons:has\(\[data-action="accept"\]\)\s*\{[^}]*display:\s*grid/);
  assert.doesNotMatch(mobile, /flex-basis:\s*100%/);
  const fallback = css.slice(containerStart);
  assert.match(fallback, /\.friend-name-btn\s*\{[^}]*flex:\s*1 1 8rem[^}]*max-width:\s*100%/);
  assert.match(fallback, /\.friend-buttons\s*\{[^}]*flex:\s*1 1 100%/);
  assert.match(css, /\.friend-empty\s*\{[^}]*display:\s*grid/);
  assert.match(css, /\.friend-empty \.button\s*\{[^}]*margin-top:\s*0/);
});
