import { socialStyles } from './social-styles.mjs';
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { avatarPaletteIndex, initSocialApp, whenSocialAppIdle } from '../../site/social/social-app.js';
import { formatAbsoluteTime } from '../../site/social/relative-time.js';

const RAW_HTML = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
// The DOM harness imports the unversioned source modules, which emit
// unversioned /assets/ and /social/ URLs. Strip the content-hash prefix from
// the shell fixture so DOM-driven expectations share that URL shape; the
// versioned shell contract is pinned by web-shell-cls-cache.test.mjs and
// social-asset-versioning.test.mjs.
const HTML = RAW_HTML.replace(/\/social\/v\/[0-9a-f]+\//g, '/');
const CSS = socialStyles();

function openReactions(card) {
  card.focus();
  card.dispatchEvent({ type: 'keydown', key: 'ArrowDown' });
  const tray = card.querySelector('.reaction-picker-tray');
  assert.ok(tray && !tray.hidden);
  assert.equal(tray.getAttribute('role'), 'group');
  return tray;
}
const VOID_TAGS = new Set(['meta', 'link', 'input', 'img', 'br', 'hr', 'path', 'circle']);

function matchesSimple(el, sel) {
  let rest = sel.trim();
  if (!rest) return false;
  const tagMatch = /^[a-zA-Z][\w-]*/.exec(rest);
  if (tagMatch) {
    if (el.tagName !== tagMatch[0].toUpperCase()) return false;
    rest = rest.slice(tagMatch[0].length);
  }
  while (rest.length > 0) {
    if (rest.startsWith('#')) {
      const m = /^#([\w-]+)/.exec(rest);
      if (!m || el.id !== m[1]) return false;
      rest = rest.slice(m[0].length);
    } else if (rest.startsWith('.')) {
      const m = /^\.([\w-]+)/.exec(rest);
      if (!m || !el.classList.contains(m[1])) return false;
      rest = rest.slice(m[0].length);
    } else if (rest.startsWith('[')) {
      const m = /^\[([\w-]+)(?:=(?:"([^"]*)"|'([^']*)'))?\]/.exec(rest);
      if (!m) throw new Error(`Unsupported selector part: ${sel}`);
      const attr = m[1];
      const hasVal = m[2] !== undefined || m[3] !== undefined;
      const val = m[2] !== undefined ? m[2] : m[3];
      if (!el.hasAttribute(attr)) return false;
      if (hasVal && el.getAttribute(attr) !== val) return false;
      rest = rest.slice(m[0].length);
    } else {
      throw new Error(`Unsupported selector: ${sel}`);
    }
  }
  return true;
}

function matchesSelector(el, selector) {
  return selector.split(',').some((branch) => {
    const parts = branch.trim().split(/\s+/).filter(Boolean);
    if (!parts.length || !matchesSimple(el, parts[parts.length - 1])) {
      return false;
    }
    let cur = el.parentElement;
    for (let i = parts.length - 2; i >= 0; i -= 1) {
      while (cur && !matchesSimple(cur, parts[i])) {
        cur = cur.parentElement;
      }
      if (!cur) return false;
      cur = cur.parentElement;
    }
    return true;
  });
}

class DomNode {
  constructor(doc, tagName) {
    this.ownerDocument = doc;
    this.tagName = tagName.toUpperCase();
    this.parentElement = null;
    this._attrs = new Map();
    this._children = [];
    this._listeners = new Map();
    this._text = '';
    this.style = {};
    this.value = '';
    this.files = [];
    this.open = false;
    this.classList = {
      add: (...names) => {
        const set = new Set(this.className.split(/\s+/).filter(Boolean));
        for (const n of names) if (n) set.add(n);
        this.className = [...set].join(' ');
      },
      remove: (...names) => {
        const set = new Set(this.className.split(/\s+/).filter(Boolean));
        for (const n of names) set.delete(n);
        this.className = [...set].join(' ');
      },
      toggle: (name, force) => {
        const has = this.classList.contains(name);
        const want = force === undefined ? !has : Boolean(force);
        if (want) this.classList.add(name);
        else this.classList.remove(name);
        return want;
      },
      contains: (name) => this.className.split(/\s+/).filter(Boolean).includes(name),
    };
    this.dataset = new Proxy({}, {
      get: (_, prop) => {
        const attr = 'data-' + String(prop).replace(/[A-Z]/g, (m) => '-' + m.toLowerCase());
        return this.getAttribute(attr) ?? undefined;
      },
      set: (_, prop, value) => {
        const attr = 'data-' + String(prop).replace(/[A-Z]/g, (m) => '-' + m.toLowerCase());
        this.setAttribute(attr, String(value));
        return true;
      },
    });
  }

  get id() { return this.getAttribute('id') || ''; }
  set id(v) { this.setAttribute('id', v); }
  get className() { return this.getAttribute('class') || ''; }
  set className(v) { this.setAttribute('class', v); }
  get htmlFor() { return this.getAttribute('for') || ''; }
  set htmlFor(v) { this.setAttribute('for', v); }
  get hidden() { return this.hasAttribute('hidden'); }
  set hidden(v) { v ? this.setAttribute('hidden', '') : this.removeAttribute('hidden'); }
  get disabled() { return this.hasAttribute('disabled'); }
  set disabled(v) { v ? this.setAttribute('disabled', '') : this.removeAttribute('disabled'); }
  get children() { return this._children; }
  get firstElementChild() { return this._children[0] || null; }
  get nextElementSibling() {
    if (!this.parentElement) return null;
    const idx = this.parentElement._children.indexOf(this);
    return idx >= 0 ? (this.parentElement._children[idx + 1] || null) : null;
  }
  get isConnected() {
    let cur = this;
    while (cur) {
      if (cur === this.ownerDocument.documentElement) return true;
      cur = cur.parentElement;
    }
    return false;
  }
  get textContent() {
    if (this._children.length === 0) return this._text;
    return this._children.map((c) => c.textContent).join('');
  }
  set textContent(v) {
    this._children = [];
    this._text = v == null ? '' : String(v);
  }

  getAttribute(name) {
    const key = String(name).toLowerCase();
    return this._attrs.has(key) ? this._attrs.get(key) : null;
  }
  setAttribute(name, val) {
    this._attrs.set(String(name).toLowerCase(), String(val));
  }
  removeAttribute(name) {
    this._attrs.delete(String(name).toLowerCase());
  }
  hasAttribute(name) {
    return this._attrs.has(String(name).toLowerCase());
  }

  appendChild(child) {
    if (child.parentElement) child.remove();
    child.parentElement = this;
    this._children.push(child);
    return child;
  }
  append(...nodes) {
    for (const n of nodes) {
      if (typeof n === 'string') {
        this._text += n;
      } else {
        this.appendChild(n);
      }
    }
  }
  insertBefore(newNode, refNode) {
    if (!refNode) return this.appendChild(newNode);
    if (newNode.parentElement) newNode.remove();
    const idx = this._children.indexOf(refNode);
    if (idx === -1) return this.appendChild(newNode);
    newNode.parentElement = this;
    this._children.splice(idx, 0, newNode);
    return newNode;
  }
  replaceChildren(...nodes) {
    for (const child of this._children) child.parentElement = null;
    this._children = [];
    this._text = '';
    for (const n of nodes) this.appendChild(n);
  }
  remove() {
    if (!this.parentElement) return;
    const idx = this.parentElement._children.indexOf(this);
    if (idx >= 0) this.parentElement._children.splice(idx, 1);
    this.parentElement = null;
  }
  contains(node) {
    let cur = node;
    while (cur) {
      if (cur === this) return true;
      cur = cur.parentElement;
    }
    return false;
  }
  closest(selector) {
    let cur = this;
    while (cur) {
      if (matchesSelector(cur, selector)) return cur;
      cur = cur.parentElement;
    }
    return null;
  }
  querySelectorAll(selector) {
    const out = [];
    const visit = (node) => {
      for (const child of node._children) {
        if (matchesSelector(child, selector)) out.push(child);
        visit(child);
      }
    };
    visit(this);
    return out;
  }
  querySelector(selector) {
    return this.querySelectorAll(selector)[0] || null;
  }
  addEventListener(type, fn) {
    const key = String(type);
    if (!this._listeners.has(key)) this._listeners.set(key, new Set());
    this._listeners.get(key).add(fn);
  }
  removeEventListener(type, fn) {
    const key = String(type);
    this._listeners.get(key)?.delete(fn);
  }
  dispatchEvent(event) {
    const ev = { ...event, target: this, currentTarget: this };
    ev.type = String(event.type);
    if (typeof ev.preventDefault !== 'function') {
      ev.defaultPrevented = false;
      ev.preventDefault = () => { ev.defaultPrevented = true; };
    }
    for (const fn of [...(this._listeners.get(ev.type) || [])]) {
      fn.call(this, ev);
    }
    return !ev.defaultPrevented;
  }
  click() {
    if (this.disabled) return false;
    return this.dispatchEvent({ type: 'click' });
  }
  play() {
    this._playCalls = (this._playCalls || 0) + 1;
    this.paused = false;
    return Promise.resolve();
  }
  pause() {
    this.paused = true;
  }
  load() {}
  focus() {
    if (this.disabled) return false;
    this.ownerDocument.activeElement = this;
    return true;
  }
  scrollIntoView(opts) {
    this.scrolledIntoViewOpts = opts || {};
  }
  showModal() {
    this.open = true;
    this.setAttribute('open', '');
  }
  close() {
    this.open = false;
    this.removeAttribute('open');
    this.dispatchEvent({ type: 'close' });
  }
}

class DomDoc {
  constructor() {
    this.hidden = false;
    this.documentElement = new DomNode(this, 'html');
    this.activeElement = null;
    this._listeners = new Map();
  }
  createElement(tag) {
    return new DomNode(this, tag);
  }
  getElementById(id) {
    const visit = (node) => {
      if (node.id === id) return node;
      for (const child of node._children) {
        const hit = visit(child);
        if (hit) return hit;
      }
      return null;
    };
    return visit(this.documentElement);
  }
  querySelectorAll(selector) {
    return this.documentElement.querySelectorAll(selector);
  }
  querySelector(selector) {
    return this.documentElement.querySelector(selector);
  }
  addEventListener(type, fn) {
    if (!this._listeners.has(type)) this._listeners.set(type, new Set());
    this._listeners.get(type).add(fn);
  }
  dispatchEvent(event) {
    const type = String(event.type);
    for (const fn of [...(this._listeners.get(type) || [])]) {
      fn.call(this, event);
    }
  }
}

function buildDocumentFromHtml(html) {
  const doc = new DomDoc();
  const bodyMatch = html.match(/<body[^>]*>([\s\S]*?)<\/body>/i);
  const bodyHtml = bodyMatch ? bodyMatch[1] : html;
  const body = doc.createElement('body');
  doc.documentElement.appendChild(body);
  const stack = [body];
  const tokenRe = /<!--[\s\S]*?-->|<\/([a-zA-Z][\w-]*)>|<([a-zA-Z][\w-]*)([^>]*?)\s*(\/?)>|([^<]+)/g;
  let m;
  while ((m = tokenRe.exec(bodyHtml)) !== null) {
    const parent = stack[stack.length - 1];
    if (m[1]) {
      const closing = m[1].toUpperCase();
      while (stack.length > 1 && stack[stack.length - 1].tagName !== closing) {
        stack.pop();
      }
      if (stack.length > 1) stack.pop();
    } else if (m[2]) {
      const tag = m[2].toLowerCase();
      const node = doc.createElement(tag);
      const attrRe = /([a-zA-Z_:][\w:.-]*)(?:=(?:"([^"]*)"|'([^']*)'))?/g;
      let am;
      while ((am = attrRe.exec(m[3])) !== null) {
        const val = am[2] !== undefined ? am[2] : (am[3] !== undefined ? am[3] : '');
        node.setAttribute(am[1], val);
      }
      parent.appendChild(node);
      if (!m[4] && !VOID_TAGS.has(tag)) {
        stack.push(node);
      }
    } else if (m[5]) {
      const txt = m[5];
      if (txt.trim()) {
        parent._text += txt.replace(/\s+/g, ' ').trim();
      }
    }
  }
  return doc;
}

const flush = async () => {
  await new Promise((resolve) => setTimeout(resolve, 15));
  await whenSocialAppIdle();
};

async function confirmSignOut(h, triggerId = 'logout-button') {
  h.doc.getElementById(triggerId).click();
  await flush();
  const dialog = h.doc.getElementById('confirm-dialog');
  assert.equal(dialog.open, true, 'sign-out must ask for confirmation first');
  h.doc.getElementById('confirm-dialog-ok').click();
  await flush();
}

function jsonRes(status, body) {
  return new Response(body == null ? null : JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function notificationClickHarness({ userId, convId, autoRestore = false } = {}) {
  const listeners = new Set();
  const state = { messageCalls: 0, inboxCalls: 0 };
  let heldRestore = null;
  const serviceWorker = {
    register: async () => ({ scope: '/social/' }),
    addEventListener: (type, fn) => { if (type === 'message') listeners.add(fn); },
  };
  const conv = {
    id: convId,
    type: 'DIRECT',
    unreadCount: 0,
    members: [
      { userId, displayName: 'Minh Anh' },
      { userId: '22222222-2222-4222-8222-222222222222', displayName: 'Lan' },
    ],
    lastMessage: null,
  };
  const restorePayload = {
    user: { id: userId, displayName: 'Minh Anh', avatarUrl: null },
    accessToken: 'restored-access',
    accessTokenExpiresIn: 900,
    refreshToken: 'restored-refresh',
  };
  const h = makeHarness({
    navigator: { serviceWorker },
    handler: async (url, init = {}) => {
      const method = String(init.method || 'GET').toUpperCase();
      if (url === '/api/social/v1/session/restore') {
        if (heldRestore) return heldRestore;
        if (autoRestore) return jsonRes(200, restorePayload);
        return null;
      }
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: { id: userId, displayName: 'Minh Anh' },
          accessToken: 'acc-1',
          accessTokenExpiresIn: 900,
          refreshToken: 'ref-1',
        });
      }
      if (url === '/api/social/v1/session/logout') return new Response(null, { status: 204 });
      if (url.startsWith('/api/social/v1/posts?')) return jsonRes(200, { items: [], nextCursor: null });
      if (url === '/api/social/v1/notes') return jsonRes(200, { notesEnabled: false, selfNote: null, notes: [] });
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, { id: userId, displayName: 'Minh Anh', email: 'a@example.test', emailVerified: true });
      }
      if (url === '/api/social/v1/chat/conversations') {
        state.inboxCalls += 1;
        return jsonRes(200, [conv]);
      }
      if (url === '/api/social/v1/chat/conversations?archived=true') return jsonRes(200, []);
      if (url.startsWith(`/api/social/v1/chat/conversations/${convId}/messages`)) {
        state.messageCalls += 1;
        return jsonRes(200, { items: [], hasMore: false, nextBeforeSeq: null });
      }
      if (url === `/api/social/v1/chat/conversations/${convId}/pins`) return jsonRes(200, []);
      if (url.startsWith('/api/social/v1/chat/contacts')) return jsonRes(200, []);
      if (url === '/api/social/v1/chat/friends/active') return jsonRes(200, { online: [], offline: [], incomingCount: 0 });
      if (url === '/api/social/v1/chat/sync') return jsonRes(200, { deltas: [], serverTime: '2026-12-24T10:00:00Z' });
      if (url === '/api/social/v1/presence/active-conversation' && (method === 'POST' || method === 'DELETE')) {
        return jsonRes(200, {});
      }
      if (url.startsWith('/api/social/v1/activity')) return jsonRes(200, { items: [], unreadCount: 0, nextCursor: null });
      return null;
    },
  });
  return {
    h,
    state,
    holdRestore() {
      let resolve;
      heldRestore = new Promise((res) => { resolve = res; });
      return () => resolve(jsonRes(200, restorePayload));
    },
    emitClick(data) {
      for (const fn of listeners) fn({ data });
    },
  };
}

function createStorage() {
  const map = new Map();
  return {
    get length() { return map.size; },
    getItem: (k) => (map.has(k) ? map.get(k) : null),
    setItem: (k, v) => map.set(String(k), String(v)),
    removeItem: (k) => map.delete(k),
    entries: () => [...map.entries()],
  };
}

function makeHarness({ config = { webEnabled: true, videoUploadsEnabled: true, announcement: null }, darkSystem = false, reducedData = false, reducedMotion = false, intersectionObserver = false, navigator: navigatorOverride = null, hash = '', search = '', storage = createStorage(), handler, opener = null, desktop = null, prepareImage, preInit, deferIdle = false, deferTimers = false, clock = false, stompFactory = null } = {}) {
  const doc = buildDocumentFromHtml(HTML);
  const requests = [];
  const copied = [];
  const revokedUrls = [];
  const idleCallbacks = [];
  const timers = new Map();
  let timerSeq = 0;
  let urlCounter = 0;

  const fetchImpl = async (url, init = {}) => {
    requests.push({ url, init });
    if (handler) {
      const res = await handler(url, init, requests);
      if (res) return res;
    }
    if (url === '/api/social/v1/config') {
      return jsonRes(200, config);
    }
    if (url === '/api/social/v1/session/restore') {
      return new Response(null, { status: 204 });
    }
    return jsonRes(404, { error: { code: 'NOT_FOUND' } });
  };

  const windowEvents = new EventTarget();
  const fakeClock = {
    intervals: new Map(),
    timeouts: new Map(),
    fireIntervals(ms) {
      for (const entry of [...fakeClock.intervals.values()]) {
        if (entry.ms === ms) entry.fn();
      }
    },
  };
  const windowStub = {
    location: { origin: 'https://nexachat.io.vn', pathname: '/social/', hash, search },
    matchMedia: (q) => ({
      matches: q.includes('reduced-motion')
        ? reducedMotion
        : q.includes('reduced-data') ? reducedData : (darkSystem && q.includes('dark')),
    }),
    confirm: () => true,
    addEventListener: windowEvents.addEventListener.bind(windowEvents),
    dispatchEvent: windowEvents.dispatchEvent.bind(windowEvents),
    opener,
    close: () => {},
    ...(desktop ? { nexachatDesktop: desktop } : {}),
  };
  if (clock) {
    windowStub.setInterval = (fn, ms) => {
      const id = ++timerSeq;
      fakeClock.intervals.set(id, { fn, ms });
      return id;
    };
    windowStub.clearInterval = (id) => { fakeClock.intervals.delete(id); };
    windowStub.setTimeout = (fn, ms) => {
      const id = ++timerSeq;
      fakeClock.timeouts.set(id, { fn, ms });
      return id;
    };
    windowStub.clearTimeout = (id) => { fakeClock.timeouts.delete(id); };
  }
  const intersectionObservers = [];
  if (intersectionObserver) {
    class FakeIntersectionObserver {
      constructor(callback, options) {
        this.callback = callback;
        this.options = options || {};
        this.targets = new Set();
        intersectionObservers.push(this);
      }
      observe(target) { this.targets.add(target); }
      unobserve(target) { this.targets.delete(target); }
      disconnect() { this.targets.clear(); }
      emit(target, entry = {}) {
        this.callback([{ target, isIntersecting: true, intersectionRatio: 0, ...entry }], this);
      }
    }
    class FakeMutationObserver {
      observe() {}
      disconnect() {}
    }
    windowStub.IntersectionObserver = FakeIntersectionObserver;
    windowStub.MutationObserver = FakeMutationObserver;
  }
  const prefetchScheduler = {
    setTimeout: (fn) => {
      const id = ++timerSeq;
      timers.set(id, fn);
      if (!deferTimers) {
        globalThis.setTimeout(() => {
          const pending = timers.get(id);
          if (!pending) return;
          timers.delete(id);
          pending();
        }, 0);
      }
      return id;
    },
    clearTimeout: (id) => {
      timers.delete(id);
    },
    requestIdleCallback: deferIdle
      ? (callback) => {
        idleCallbacks.push(callback);
        return idleCallbacks.length;
      }
      : null,
    cancelIdleCallback: deferIdle
      ? (handle) => {
        if (handle > 0) idleCallbacks[handle - 1] = null;
      }
      : null,
  };

  const historyStub = {
    lastUrl: null,
    replaceState: (_s, _t, nextUrl) => {
      historyStub.lastUrl = nextUrl;
      windowStub.location.hash = nextUrl.includes('#') ? nextUrl.slice(nextUrl.indexOf('#')) : '';
    },
  };

  const urlStub = {
    createObjectURL: () => `blob:test-${++urlCounter}`,
    revokeObjectURL: (u) => revokedUrls.push(u),
  };

  const navigatorStub = {
    clipboard: {
      writeText: async (txt) => { copied.push(txt); },
    },
    ...(navigatorOverride || {}),
  };

  if (typeof preInit === 'function') preInit(doc, storage);

  const ready = initSocialApp({
    document: doc,
    window: windowStub,
    fetch: fetchImpl,
    localStorage: storage,
    navigator: navigatorStub,
    history: historyStub,
    URL: urlStub,
    crypto: globalThis.crypto,
    FormData: globalThis.FormData,
    prefetchScheduler,
    ...(prepareImage ? { prepareImage } : {}),
    ...(stompFactory ? { stompFactory } : {}),
  });

  const drainTimers = () => {
    let guard = 0;
    while (timers.size > 0 && guard < 20) {
      guard += 1;
      const [id, callback] = timers.entries().next().value;
      timers.delete(id);
      callback();
    }
  };
  const runIdle = () => {
    let guard = 0;
    do {
      guard += 1;
      drainTimers();
      for (let index = 0; index < idleCallbacks.length; index += 1) {
        const callback = idleCallbacks[index];
        idleCallbacks[index] = null;
        if (typeof callback === 'function') callback();
      }
      if (timers.size === 0 && !idleCallbacks.some((callback) => typeof callback === 'function')) break;
    } while (guard < 20);
  };
  return { doc, storage, requests, copied, revokedUrls, windowStub, historyStub, ready, navigatorStub, idleCallbacks, timers, runIdle, intersectionObservers, clock: fakeClock };
}

test('Social has a porcelain canvas and layered graphite surfaces, shared plum brand accent and a hidden rule', () => {
  assert.match(CSS, /--canvas:\s*#f6f6f7;/);
  assert.match(CSS, /--surface-lowest:\s*#ffffff;/);
  assert.match(CSS, /--surface-low:\s*#f1f1f4;/);
  assert.match(CSS, /--primary:\s*#7a3e70;/);
  assert.match(CSS, /--primary-tonal:\s*#e8c9dc;/);
  assert.match(CSS, /--accent:\s*#1d6f5a;/);
  assert.match(CSS, /--canvas:\s*#0c0d10;/);
  assert.match(CSS, /--surface-lowest:\s*#111216;/);
  assert.match(CSS, /--surface-low:\s*#16171c;/);
  assert.match(CSS, /--surface-container:\s*#1c1e24;/);
  assert.match(CSS, /--surface-high:\s*#252831;/);
  assert.match(CSS, /--surface-highest:\s*#2f323d;/);
  assert.match(CSS, /--primary:\s*#dea5d0;/);
  assert.match(CSS, /--primary-tonal:\s*#3a2236;/);
  assert.match(CSS, /--accent:\s*#7fd4b6;/);
  assert.match(CSS, /\[hidden\]\s*\{\s*display:\s*none !important;\s*\}/);
  assert.match(HTML, /class="brand__name">NexaChat <span class="brand__context">Social<\/span>/);
  assert.match(HTML, /id="theme-toggle"/);
});

test('avatarPaletteIndex matches Android AvatarPalette determinism across case and whitespace', () => {
  assert.equal(avatarPaletteIndex(''), 0);
  assert.equal(avatarPaletteIndex('  An Nguyen '), avatarPaletteIndex('an nguyen'));
  const idx = avatarPaletteIndex('Binh Tran');
  assert.ok(idx >= 0 && idx < 8);
});

test('theme follows the OS dark preference when unset, restores and migrates stored choices, and writes the shared key', async () => {
  const darkSystem = makeHarness({ darkSystem: true });
  await darkSystem.ready;
  assert.equal(darkSystem.storage.length, 0, 'must not write localStorage before user toggles');
  assert.equal(darkSystem.doc.documentElement.getAttribute('data-theme'), 'dark');
  assert.equal(darkSystem.doc.getElementById('theme-toggle').getAttribute('aria-pressed'), 'true');

  darkSystem.doc.getElementById('theme-toggle').click();
  assert.equal(darkSystem.storage.getItem('social.theme.v2'), 'light');
  assert.equal(darkSystem.doc.documentElement.getAttribute('data-theme'), 'light');
  assert.equal(darkSystem.doc.getElementById('theme-toggle').getAttribute('aria-pressed'), 'false');

  const lightSystem = makeHarness();
  await lightSystem.ready;
  assert.equal(lightSystem.doc.documentElement.getAttribute('data-theme'), 'light');
  assert.equal(lightSystem.storage.length, 0);
  lightSystem.doc.getElementById('theme-toggle').click();
  assert.equal(lightSystem.storage.getItem('social.theme.v2'), 'dark');
  assert.equal(lightSystem.doc.documentElement.getAttribute('data-theme'), 'dark');

  const restored = makeHarness({ storage: lightSystem.storage });
  await restored.ready;
  assert.equal(restored.doc.documentElement.getAttribute('data-theme'), 'dark');
  restored.doc.getElementById('theme-toggle').click();
  assert.equal(restored.storage.getItem('social.theme.v2'), 'light');
  assert.equal(restored.doc.documentElement.getAttribute('data-theme'), 'light');
  assert.equal(restored.doc.getElementById('theme-toggle').getAttribute('aria-pressed'), 'false');

  const legacyStorage = createStorage();
  legacyStorage.setItem('nexa.homeTheme', 'dark');
  const legacy = makeHarness({ storage: legacyStorage });
  await legacy.ready;
  assert.equal(legacy.doc.documentElement.getAttribute('data-theme'), 'dark', 'legacy landing choice restores in Social');
  assert.equal(legacy.storage.getItem('social.theme.v2'), 'dark', 'legacy choice migrates to the canonical key');

  const explicitStorage = createStorage();
  explicitStorage.setItem('social.theme.v2', 'light');
  const explicit = makeHarness({ darkSystem: true, storage: explicitStorage });
  await explicit.ready;
  assert.equal(explicit.doc.documentElement.getAttribute('data-theme'), 'light', 'explicit choice beats the OS dark preference');
});

test('storage events for either theme key resync Social without persisting a fallback choice', async () => {
  const storage = createStorage();
  const h = makeHarness({ darkSystem: true, storage });
  await h.ready;
  assert.equal(h.doc.documentElement.getAttribute('data-theme'), 'dark');
  storage.setItem('social.theme.v2', 'light');
  h.windowStub.dispatchEvent(Object.assign(new Event('storage'), { key: 'social.theme.v2', newValue: 'light' }));
  assert.equal(h.doc.documentElement.getAttribute('data-theme'), 'light');
  storage.removeItem('social.theme.v2');
  h.windowStub.dispatchEvent(Object.assign(new Event('storage'), { key: 'social.theme.v2', newValue: null }));
  assert.equal(h.doc.documentElement.getAttribute('data-theme'), 'dark', 'clearing the stored key returns to OS dark');
  assert.equal(storage.length, 0, 'OS fallback is never persisted');

  storage.setItem('nexa.homeTheme', 'light');
  h.windowStub.dispatchEvent(Object.assign(new Event('storage'), { key: 'nexa.homeTheme', newValue: 'light' }));
  assert.equal(h.doc.documentElement.getAttribute('data-theme'), 'light');
  assert.equal(storage.getItem('social.theme.v2'), 'light');
});

test('desktop bridge receives language and theme preferences on boot and when changed', async () => {
  const calls = [];
  const desktop = {
    setLanguage: (value) => calls.push(['language', value]),
    setTheme: (value) => calls.push(['theme', value]),
  };
  const h = makeHarness({ desktop });
  await h.ready;
  assert.ok(calls.some(([kind, value]) => kind === 'language' && value === 'vi'));
  assert.ok(calls.some(([kind, value]) => kind === 'theme' && value === 'system'));
  h.doc.getElementById('lang-en-button').click();
  assert.deepEqual(calls.at(-1), ['language', 'en']);
  h.doc.getElementById('theme-toggle').click();
  assert.deepEqual(calls.at(-1), ['theme', 'dark']);
  h.doc.getElementById('theme-toggle').click();
  assert.deepEqual(calls.at(-1), ['theme', 'light']);
});

test('the welcome screen keeps one accessible title without extra explanations in either language', async () => {
  const h = makeHarness({ hash: '#lang-en' });
  await h.ready;
  const title = () => h.doc.getElementById('social-title');
  assert.equal(title().textContent, 'NexaChat Social');
  assert.ok(title().classList.contains('sr-only'), 'the brand is the visible heading; the h1 stays screen-reader only');
  assert.equal(h.doc.querySelector('.hero-copy'), null);
  assert.equal(h.doc.getElementById('social-lead'), null);
  assert.equal(h.doc.querySelectorAll('.auth-help').length, 0);
  h.doc.getElementById('lang-vi-button').click();
  assert.equal(h.doc.documentElement.lang, 'vi');
  assert.equal(title().textContent, 'NexaChat Social');
  assert.equal(h.doc.getElementById('social-lead'), null);
  assert.equal(h.doc.querySelectorAll('.auth-help').length, 0);
});

test('the welcome hero swaps a fresh, localized 1600x1080 feed preview per theme and language', async () => {
  const h = makeHarness();
  await h.ready;
  const preview = () => h.doc.getElementById('welcome-social-preview');
  assert.ok(preview());
  assert.equal(preview().getAttribute('width'), '1600');
  assert.equal(preview().getAttribute('height'), '1080');
  assert.equal(preview().getAttribute('decoding'), 'async');
  assert.equal(preview().getAttribute('src'), '/assets/social-preview-vi-light.webp');
  assert.equal(preview().getAttribute('alt'), 'Bảng tin NexaChat Social với trình soạn bài, bài viết, ghi chú 24 giờ và Video ngắn');
  const frame = h.doc.querySelector('.welcome-preview-frame');
  assert.ok(frame && frame.getAttribute('aria-hidden') !== 'true', 'the preview image is exposed with its localized alt');
  assert.ok(frame.querySelector('.welcome-preview-chrome'));
  assert.equal(frame.querySelector('.welcome-preview-url').textContent, 'nexachat.io.vn/social');

  h.doc.getElementById('theme-toggle').click();
  assert.equal(preview().getAttribute('src'), '/assets/social-preview-vi-dark.webp');
  h.doc.getElementById('lang-en-button').click();
  assert.equal(preview().getAttribute('src'), '/assets/social-preview-en-dark.webp');
  assert.equal(preview().getAttribute('alt'), 'NexaChat Social feed with the post composer, feed posts, 24-hour notes and Short videos');
  h.doc.getElementById('theme-toggle').click();
  assert.equal(preview().getAttribute('src'), '/assets/social-preview-en-light.webp');

  const restored = makeHarness({ storage: h.storage });
  await restored.ready;
  const restoredPreview = restored.doc.getElementById('welcome-social-preview');
  assert.equal(restoredPreview.getAttribute('src'), '/assets/social-preview-en-light.webp');
  assert.equal(restoredPreview.getAttribute('alt'), 'NexaChat Social feed with the post composer, feed posts, 24-hour notes and Short videos');
});

test('changing language keeps the login draft and persists only the locale', async () => {
  const h = makeHarness();
  await h.ready;
  const identifier = h.doc.getElementById('login-identifier');
  const password = h.doc.getElementById('login-password');
  identifier.value = 'preview@example.com';
  password.value = 'a-local-preview-value';
  h.doc.getElementById('lang-en-button').click();
  assert.equal(h.doc.documentElement.lang, 'en');
  assert.equal(identifier.value, 'preview@example.com');
  assert.equal(password.value, 'a-local-preview-value');
  assert.equal(h.storage.length, 2);
  assert.equal(h.storage.getItem('social.language'), 'en');
  assert.equal(h.storage.getItem('nexachat-lang'), 'en');

  const revisit = makeHarness({ storage: h.storage });
  await revisit.ready;
  assert.equal(revisit.doc.documentElement.lang, 'en');
  assert.equal(revisit.doc.getElementById('login-identifier').value, '');
  assert.equal(revisit.doc.getElementById('login-password').value, '');

  const explicit = makeHarness({ storage: h.storage, hash: '#lang-vi' });
  await explicit.ready;
  assert.equal(explicit.doc.documentElement.lang, 'vi');
  assert.equal(h.storage.getItem('social.language'), 'en', 'a link does not change the saved language');
});

test('language toggles leave shared post and conversation links intact', async () => {
  const id = '1d72f33b-2cc3-4201-9f29-e8c8cd02be04';
  for (const hash of [`#post-${id}`, `#chat/${id}`]) {
    const h = makeHarness({ hash, search: '?utm=1' });
    await h.ready;
    h.doc.getElementById('lang-en-button').click();
    assert.equal(h.doc.documentElement.lang, 'en');
    assert.equal(h.windowStub.location.hash, hash);
    h.doc.getElementById('lang-vi-button').click();
    assert.equal(h.doc.documentElement.lang, 'vi');
    assert.equal(h.windowStub.location.hash, hash);
    assert.equal(h.historyStub.lastUrl, null);
  }
});

test('leaving an opened conversation keeps an explicit language when storage differs', async () => {
  const storage = createStorage();
  storage.setItem('social.language', 'en');
  const user = { id: '11111111-1111-4111-8111-111111111111', displayName: 'Minh Anh' };
  const h = makeHarness({
    hash: '#lang-vi',
    storage,
    handler: (url) => {
      if (url === '/api/social/v1/session/restore') {
        return jsonRes(200, {
          user, accessToken: 'session-access', refreshToken: 'session-refresh', accessTokenExpiresIn: 900,
        });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, { items: [], nextCursor: null });
      }
      if (url === '/api/social/v1/notes') {
        return jsonRes(200, { notesEnabled: false, selfNote: null, notes: [] });
      }
      if (url === '/api/social/v1/account/me') return jsonRes(200, user);
      return null;
    },
  });
  await h.ready;
  assert.equal(h.doc.documentElement.lang, 'vi');
  h.windowStub.location.hash = '#chat';
  h.windowStub.dispatchEvent(new Event('hashchange'));
  assert.equal(h.doc.getElementById('nav-tab-chat').getAttribute('aria-pressed'), 'true');
  h.doc.getElementById('nav-tab-feed').click();
  h.windowStub.dispatchEvent(new Event('hashchange'));
  assert.equal(h.doc.getElementById('nav-tab-feed').getAttribute('aria-pressed'), 'true');
  assert.equal(h.doc.documentElement.lang, 'vi');
  assert.equal(storage.getItem('social.language'), 'en');
});

test('WEB-3: a notification click received while signed out opens the conversation after sign-in', async (t) => {
  const convId = '44444444-4444-4444-8444-444444444444';
  const userId = '11111111-1111-4111-8111-111111111111';
  const { h, state, emitClick } = notificationClickHarness({ userId, convId });
  t.after(async () => { await confirmSignOut(h); });
  await h.ready;
  await flush();
  assert.equal(h.doc.getElementById('welcome').hidden, false, 'the tab starts signed out');
  assert.equal(h.doc.getElementById('workspace').hidden, true);

  emitClick({ type: 'nexachat-notification-click', convId });
  await flush();
  assert.equal(state.messageCalls, 0, 'nothing opens while signed out');
  assert.equal(h.doc.getElementById('workspace').hidden, true);

  // Unrelated service-worker messages must not discard the pending target.
  emitClick({ type: 'other-message', convId: 'ignored' });
  h.doc.getElementById('login-identifier').value = 'a@example.test';
  h.doc.getElementById('login-password').value = 'pass-123';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();
  await flush();

  assert.equal(h.doc.getElementById('nav-tab-chat').getAttribute('aria-pressed'), 'true', 'chat view opens after sign-in');
  assert.equal(h.doc.getElementById('messenger-workspace').hidden, false);
  assert.ok(state.messageCalls >= 1, 'the clicked conversation messages are requested');
  assert.ok(h.requests.some((r) => r.url.startsWith(`/api/social/v1/chat/conversations/${convId}/messages`)));
  assert.equal(h.windowStub.location.hash, `#chat/${convId}`);
});

test('WEB-3: a notification click during session restore opens the conversation once restored', async (t) => {
  const convId = '55555555-5555-4555-8555-555555555555';
  const userId = '11111111-1111-4111-8111-111111111111';
  const harness = notificationClickHarness({ userId, convId });
  const releaseRestore = harness.holdRestore();
  const { h, state, emitClick } = harness;
  t.after(async () => { await confirmSignOut(h); });
  await flush();
  assert.equal(h.doc.getElementById('workspace').hidden, true, 'restore is still in flight');

  emitClick({ type: 'nexachat-notification-click', convId });
  releaseRestore();
  await h.ready;
  await flush();
  await flush();

  assert.equal(h.doc.getElementById('nav-tab-chat').getAttribute('aria-pressed'), 'true');
  assert.ok(state.messageCalls >= 1, 'the restored session opens the clicked conversation');
  assert.ok(h.requests.some((r) => r.url.startsWith(`/api/social/v1/chat/conversations/${convId}/messages`)));
  assert.equal(h.windowStub.location.hash, `#chat/${convId}`);
});

test('WEB-3: a notification click while signed in opens the conversation immediately', async (t) => {
  const convId = '66666666-6666-4666-8666-666666666666';
  const userId = '11111111-1111-4111-8111-111111111111';
  const { h, state, emitClick } = notificationClickHarness({ userId, convId, autoRestore: true });
  t.after(async () => { await confirmSignOut(h); });
  await h.ready;
  await flush();
  assert.equal(h.doc.getElementById('workspace').hidden, false);

  emitClick({ type: 'nexachat-notification-click', convId });
  await flush();
  await flush();
  assert.equal(h.doc.getElementById('nav-tab-chat').getAttribute('aria-pressed'), 'true');
  assert.ok(state.messageCalls >= 1);
  assert.equal(h.windowStub.location.hash, `#chat/${convId}`);
});

test('opening the original short from Messenger switches to the visible Feed post', { timeout: 5000 }, async (t) => {
  const user = { id: '11111111-1111-4111-8111-111111111111', displayName: 'Minh Anh' };
  const postId = '22222222-2222-4222-8222-222222222222';
  const mediaId = '33333333-3333-4333-8333-333333333333';
  const clip = { id: postId, author: user, body: 'A short video', commentCount: 0, reactions: [],
    createdAt: '2026-12-01T11:00:00Z',
    video: { durationMs: 1000, mimeType: 'video/mp4', url: `/api/social/v1/videos/${mediaId}` },
  };
  const h = makeHarness({
    handler: (url) => {
      if (url === '/api/social/v1/session/restore') {
        return jsonRes(200, { user, accessToken: 'session-access', refreshToken: 'session-refresh', accessTokenExpiresIn: 900 });
      }
      if (url.startsWith('/api/social/v1/posts?')) return jsonRes(200, { items: [clip], nextCursor: null });
      if (url === `/api/social/v1/posts/${postId}`) return jsonRes(200, clip);
      if (url === `/api/social/v1/videos/${mediaId}`) {
        return new Response(new Blob(['clip'], { type: 'video/mp4' }));
      }
      if (url === '/api/social/v1/chat/conversations') return jsonRes(200, []);
      return null;
    },
  });
  h.windowStub.URL = { createObjectURL: () => 'blob:test-video', revokeObjectURL() {} };
  const playback = new Promise((started) => {
    Object.assign(h.doc.getElementById('shorts-player'), { pause() {}, load() {}, async play() { started(); } });
  });
  await h.ready;
  t.after(() => h.doc.getElementById('nav-tab-feed').click());
  h.doc.getElementById('nav-tab-chat').click();
  h.doc.getElementById('nav-tab-shorts').click();
  await playback;
  assert.equal(h.doc.getElementById('shorts-original').disabled, false);
  h.doc.getElementById('shorts-original').click();
  assert.equal(h.doc.getElementById('nav-tab-feed').getAttribute('aria-pressed'), 'true');
  assert.equal(h.doc.getElementById('feed-panel').hidden, false);
  assert.equal(h.doc.getElementById('messenger-workspace').hidden, true);
  for (let attempt = 0; attempt < 20 && !h.doc.getElementById(`post-${postId}`)?.scrolledIntoViewOpts; attempt += 1) {
    await flush();
  }
  const card = h.doc.getElementById(`post-${postId}`);
  assert.ok(card?.scrolledIntoViewOpts);
  assert.equal(h.doc.activeElement, card.querySelector('button'));
});

test('restoring a prior page clears the login password and validation markers', async () => {
  const h = makeHarness();
  await h.ready;
  const identifier = h.doc.getElementById('login-identifier');
  const password = h.doc.getElementById('login-password');
  identifier.value = 'preview@example.com';
  password.value = 'a-local-preview-value';
  identifier.setAttribute('aria-invalid', 'true');
  password.setAttribute('aria-invalid', 'true');

  h.windowStub.dispatchEvent(Object.assign(new Event('pageshow'), { persisted: true }));
  await flush();
  assert.equal(identifier.value, 'preview@example.com');
  assert.equal(password.value, '');
  assert.equal(identifier.hasAttribute('aria-invalid'), false);
  assert.equal(password.hasAttribute('aria-invalid'), false);
});

test('signIn handles SOCIAL_FEATURE_DISABLED by switching to unavailable state', async () => {
  let webEnabled = true;
  const h = makeHarness({
    handler: async (url) => {
      if (url === '/api/social/v1/config') {
        return jsonRes(200, { webEnabled, videoUploadsEnabled: false, announcement: null });
      }
      if (url === '/api/social/v1/session/login') {
        webEnabled = false;
        return jsonRes(403, { error: { code: 'SOCIAL_FEATURE_DISABLED' } });
      }
      return null;
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = 'one@example.com';
  h.doc.getElementById('login-password').value = 'pass-one';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  assert.equal(h.doc.getElementById('unavailable-panel').hidden, false);
  assert.equal(h.doc.getElementById('signed-out-panel').hidden, true);
  assert.equal(h.doc.getElementById('social-loading').hidden, true);
  assert.equal(h.doc.getElementById('workspace').hidden, true);
  assert.equal(h.doc.getElementById('unavailable-body').dataset.statusKey, 'socialDisabled');
  assert.equal(h.doc.getElementById('login-password').value, '');
});

test('delayed sign-in preserves focus on a persistent header control', async () => {
  let resolveLogin;
  const pendingLogin = new Promise((resolve) => { resolveLogin = resolve; });
  const h = makeHarness({
    handler: async (url) => {
      if (url === '/api/social/v1/session/login') return pendingLogin;
      if (url.startsWith('/api/social/v1/posts?')) return jsonRes(200, { items: [], nextCursor: null });
      return null;
    },
  });
  await h.ready;
  const identifier = h.doc.getElementById('login-identifier');
  const password = h.doc.getElementById('login-password');
  const theme = h.doc.getElementById('theme-toggle');
  identifier.value = 'one@example.com';
  password.value = 'fixture-password';
  password.focus();
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  theme.focus();
  resolveLogin(jsonRes(200, {
    accessToken: 'local-access',
    refreshToken: 'local-refresh',
    accessTokenExpiresIn: 300,
    user: { id: 'fixture-user', displayName: 'Fixture user' },
  }));
  await flush();
  assert.equal(h.doc.getElementById('workspace').hidden, false);
  assert.equal(h.doc.activeElement?.id, theme.id);
});

test('multi-emoji picker, inline post/comment edit, author profile/filter, search, copy, report details, comments retry, and targeted DOM preservation', async () => {
  const authorId = '11111111-1111-1111-1111-111111111111';
  const otherId = '22222222-2222-2222-2222-222222222222';
  const postId = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
  const otherPostId = 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb';
  const commentId = 'cccccccc-cccc-cccc-cccc-cccccccccccc';
  const videoId = '66666666-6666-6666-6666-666666666666';

  let post1 = {
    id: postId,
    author: { id: authorId, displayName: 'An Nguyen', avatarUrl: `/api/v1/files/avatars/${authorId}.png` },
    body: 'Hello world',
    image: null,
    video: { url: `/api/social/v1/videos/${videoId}`, mimeType: 'video/mp4' },
    createdAt: '2026-11-28T10:00:00Z',
    editedAt: null,
    commentCount: 1,
    reactions: [],
    mine: true,
  };
  const post2 = {
    id: otherPostId,
    author: { id: otherId, displayName: 'Binh Tran', avatarUrl: null },
    body: 'Bánh mì Sài Gòn',
    image: null,
    createdAt: '2026-11-28T09:00:00Z',
    editedAt: null,
    commentCount: 0,
    reactions: [],
    mine: false,
  };
  let comment1 = {
    id: commentId,
    postId,
    author: { id: authorId, displayName: 'An Nguyen', avatarUrl: `/api/v1/files/avatars/${authorId}.png` },
    body: 'First comment',
    createdAt: '2026-11-28T10:01:00Z',
    editedAt: null,
    mine: true,
  };

  let failCommentsOnce = true;
  let failPostOnce = true;
  let uploadedImageName = null;
  let uploadedImageType = null;

  const h = makeHarness({
    hash: '#lang-en',
    prepareImage: async () => ({
      file: new File(['scrubbed-webp-bytes'], 'photo.webp', { type: 'image/webp' }),
      width: 800,
      height: 600,
      mime: 'image/webp',
    }),
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: { id: authorId, displayName: 'An Nguyen', avatarUrl: `/api/v1/files/avatars/${authorId}.png` },
          accessToken: 'acc-1',
          accessTokenExpiresIn: 3600,
          refreshToken: 'ref-1',
        });
      }
      if (url === `/api/v1/files/avatars/${authorId}.png` || url === `/api/v1/files/avatars/${authorId}.png?w=160`) {
        return new Response(new Blob(['png'], { type: 'image/png' }), { status: 200 });
      }
      if (url === `/api/social/v1/videos/${videoId}`) {
        return new Response(new Blob(['mp4'], { type: 'video/mp4' }), { status: 200 });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        const parsed = new URL(`https://x${url}`);
        const q = (parsed.searchParams.get('q') || '').toLowerCase();
        const aid = parsed.searchParams.get('authorId');
        let items = [post1, post2];
        if (aid) items = items.filter((p) => p.author.id === aid);
        if (q) items = items.filter((p) => p.body.toLowerCase().includes(q));
        return jsonRes(200, { items, nextCursor: null });
      }
      if (url === `/api/social/v1/posts/${postId}` && (init.method || 'GET') === 'GET') {
        return jsonRes(200, post1);
      }
      if (url === `/api/social/v1/posts/${postId}` && init.method === 'PATCH') {
        const body = JSON.parse(init.body);
        post1 = { ...post1, body: body.body, editedAt: '2026-11-28T10:05:00Z' };
        return jsonRes(200, post1);
      }
      if (url === `/api/social/v1/posts/${postId}/reactions/${encodeURIComponent('🙏')}?limit=20`) {
        return jsonRes(200, { items: [post1.author], nextCursor: 'next-page' });
      }
      if (url === `/api/social/v1/posts/${postId}/reactions/${encodeURIComponent('🙏')}?limit=20&cursor=next-page`) {
        return jsonRes(200, { items: [post2.author], nextCursor: null });
      }
      if (url === `/api/social/v1/posts/${postId}/reactions/${encodeURIComponent('🙏')}` && init.method === 'PUT') {
        post1 = { ...post1, reactions: [{ emoji: '🙏', count: 1, mine: true }] };
        return jsonRes(200, { reactions: post1.reactions });
      }
      if (url === `/api/social/v1/posts/${postId}/reactions/${encodeURIComponent('🙏')}` && init.method === 'DELETE') {
        post1 = { ...post1, reactions: [] };
        return jsonRes(200, { reactions: [] });
      }
      if (url.startsWith(`/api/social/v1/posts/${postId}/comments`)) {
        if (failCommentsOnce) {
          failCommentsOnce = false;
          return jsonRes(500, { error: { code: 'INTERNAL_ERROR' } });
        }
        return jsonRes(200, { items: [comment1], nextCursor: null });
      }
      if (url === `/api/social/v1/comments/${commentId}` && init.method === 'PATCH') {
        const body = JSON.parse(init.body);
        comment1 = { ...comment1, body: body.body, editedAt: '2026-11-28T10:06:00Z' };
        return jsonRes(200, comment1);
      }
      if (url === `/api/social/v1/authors/${otherId}`) {
        return jsonRes(200, { userId: otherId, displayName: 'Binh Tran', avatarUrl: null, postCount: 1 });
      }
      if (url === '/api/social/v1/reports' && init.method === 'POST') {
        return jsonRes(201, { id: 'rep-1' });
      }
      if (url === '/api/social/v1/images' && init.method === 'POST') {
        const upload = init.body.get('file');
        uploadedImageName = upload.name;
        uploadedImageType = upload.type;
        return jsonRes(201, { imageId: '55555555-5555-5555-5555-555555555555' });
      }
      if (url === '/api/social/v1/posts' && init.method === 'POST') {
        if (failPostOnce) {
          failPostOnce = false;
          return jsonRes(500, { error: { code: 'INTERNAL_ERROR' } });
        }
        return jsonRes(201, {
          id: 'dddddddd-dddd-dddd-dddd-dddddddddddd',
          author: post1.author,
          body: 'With photo',
          image: null,
          createdAt: '2026-11-28T10:10:00Z',
          editedAt: null,
          commentCount: 0,
          reactions: [],
          mine: true,
        });
      }
      return null;
    },
  });

  await h.ready;
  h.doc.getElementById('login-identifier').value = 'one@example.com';
  h.doc.getElementById('login-password').value = 'pass-one';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  // Signed-in header session pill and feed rendered
  assert.equal(h.doc.getElementById('session-panel').hidden, false);
  assert.equal(h.doc.getElementById('session-user').textContent, 'An Nguyen');
  const card1 = h.doc.getElementById(`post-${postId}`);
  const card2 = h.doc.getElementById(`post-${otherPostId}`);
  assert.ok(card1 && card2);
  const like = card1.querySelector('[data-action="like"]');
  assert.equal(like.getAttribute('aria-pressed'), 'false');
  assert.equal(like.querySelector('.action-pill-label').textContent, 'Like');
  assert.equal(card1.querySelector('.post-actions-row').firstElementChild, like);
  assert.equal(like.getAttribute('aria-label'), 'Like');
  assert.equal(like.getAttribute('aria-keyshortcuts'), 'ArrowDown');
  assert.equal(card1.querySelector('.reaction-picker-tray'), null);
  assert.equal(card1.getAttribute('aria-keyshortcuts'), 'ArrowDown');
  assert.match(card1.getAttribute('aria-description'), /Hover/);
  assert.equal(card1.querySelector('.reaction-picker-trigger'), null);

  // Real avatarUrl loaded into img.avatar-img
  const avatarImg = card1.querySelector('.author-trigger img.avatar-img');
  assert.ok(avatarImg && avatarImg.src.startsWith('blob:'));

  // Load video so <video> node exists, then verify targeted DOM updates preserve it + comment draft/focus
  card1.querySelector('.video-load-button').click();
  await flush();
  const videoEl = card1.querySelector('video.post-video');
  assert.ok(videoEl);

  // Open comments -> first load fails -> inline .comments-error-banner + retry succeeds
  card1.querySelector('[data-action="comments"]').click();
  await flush();
  const errBanner = card1.querySelector('.comments-error-banner');
  assert.equal(errBanner.hidden, false);
  card1.querySelector('.comments-retry-button').click();
  await flush();
  assert.equal(errBanner.hidden, true);
  assert.ok(card1.querySelector('.comment-card'));

  // Type draft in comment box & focus it
  const commentInput = h.doc.getElementById(`comment-input-${postId}`);
  commentInput.value = 'Draft stays intact';
  commentInput.dispatchEvent({ type: 'input' });
  commentInput.focus();

  // Multi-emoji picker -> react with 🙏 -> preserves videoEl, commentInput value & focus!
  card1.dispatchEvent({ type: 'pointermove', pointerType: 'mouse' });
  await new Promise((resolve) => setTimeout(resolve, 350));
  const thanksOpt = card1.querySelector('.reaction-emoji-option[data-emoji="🙏"]');
  assert.ok(thanksOpt);
  thanksOpt.click();
  await flush();
  assert.equal(card1.querySelector('video.post-video'), videoEl, 'video element must not be recreated on react');
  assert.equal(commentInput.value, 'Draft stays intact');
  assert.equal(h.doc.activeElement, commentInput);
  const thanksPill = card1.querySelector('.reaction-pill[data-emoji="🙏"]');
  assert.ok(thanksPill && thanksPill.classList.contains('active'));
  assert.ok(thanksPill.getAttribute('aria-label').startsWith(thanksPill.textContent),
    'the counted reaction exposes its visible count in its name');
  thanksPill.click();
  await flush();
  const people = h.doc.getElementById('reaction-people');
  assert.equal(people.open, true);
  assert.match(people.textContent, /An Nguyen/);
  assert.ok(people.querySelector('.avatar-initial'));
  const more = h.doc.getElementById('reaction-people-more');
  more.click();
  await flush();
  assert.match(people.textContent, /Binh Tran/);
  assert.equal(more.hidden, true);
  h.doc.getElementById('reaction-people-close').click();
  assert.equal(h.doc.activeElement, thanksPill);
  assert.equal(card1.querySelector('.reaction-pill[data-emoji="🙏"]'), thanksPill, 'viewing does not react');
  const undoThanks = openReactions(card1).querySelector('[data-emoji="🙏"]');
  assert.equal(undoThanks.getAttribute('aria-pressed'), 'true');
  undoThanks.click();
  await flush();
  assert.equal(card1.querySelector('.reaction-pill[data-emoji="🙏"]'), null);

  // Inline post edit -> shows (edited) badge & updates text while preserving videoEl
  card1.querySelector('[data-action="edit"]').click();
  const postEditTa = card1.querySelector('.post-body-wrap textarea');
  postEditTa.value = 'Edited post text';
  postEditTa.dispatchEvent({ type: 'input' });
  card1.querySelector('.post-body-wrap [data-edit-action="save"]').click();
  await flush();
  assert.equal(card1.querySelector('.post-body').textContent, 'Edited post text');
  assert.equal(card1.querySelector('.post-header .edited-badge').hidden, false);
  assert.equal(card1.querySelector('video.post-video'), videoEl);

  // Inline comment edit -> shows (edited) badge
  const cCard = card1.querySelector('.comment-card');
  cCard.querySelector('[data-action="edit-comment"]').click();
  const cEditTa = cCard.querySelector('.comment-body-wrap textarea');
  cEditTa.value = 'Edited comment text';
  cEditTa.dispatchEvent({ type: 'input' });
  cCard.querySelector('.comment-body-wrap [data-edit-action="save"]').click();
  await flush();
  assert.equal(cCard.querySelector('.comment-body').textContent, 'Edited comment text');
  assert.equal(cCard.querySelector('.edited-badge').hidden, false);

  // Refresh feed -> preserves videoEl + commentInput draft & focus!
  h.doc.getElementById('refresh-button').click();
  await flush();
  assert.equal(card1.querySelector('video.post-video'), videoEl);
  assert.equal(commentInput.value, 'Draft stays intact');

  // Share a stable post URL, without copying the body or leaking the session URL.
  const share = card1.querySelector('[data-action="share"]');
  assert.equal((share.querySelector('.action-pill-label') || share).textContent, 'Share');
  const url = `https://nexachat.io.vn/social/#post-${postId}`;
  const shared = [];
  h.navigatorStub.share = async data => shared.push(data);
  share.click();
  await flush();
  assert.deepEqual(shared, [{url}]);
  h.navigatorStub.share = async () => { throw new DOMException('cancel', 'AbortError'); };
  share.click();
  await flush();
  assert.deepEqual(h.copied, []);
  delete h.navigatorStub.share;
  share.click();
  await flush();
  assert.deepEqual(h.copied, [url]);

  // Report dialog sends optional details
  card2.querySelector('[data-action="report"]').click();
  h.doc.getElementById('report-details').value = 'Spam details here';
  h.doc.getElementById('report-submit').click();
  await flush();
  const reportCall = h.requests.find((r) => r.url === '/api/social/v1/reports');
  assert.deepEqual(JSON.parse(reportCall.init.body), {
    targetType: 'POST',
    targetId: otherPostId,
    reason: 'SPAM',
    details: 'Spam details here',
  });

  // Author Profile modal & filter by author
  card2.querySelector('.author-trigger').click();
  await flush();
  assert.equal(h.doc.getElementById('author-dialog').open, true);
  assert.equal(h.doc.getElementById('author-dialog-title').textContent, 'Binh Tran');
  assert.equal(h.doc.getElementById('author-dialog-count').textContent, '1 post');
  h.doc.getElementById('author-dialog-filter').click();
  await flush();
  assert.equal(h.doc.getElementById('author-filter-chip').hidden, false);
  assert.equal(h.doc.getElementById('feed-list').children.length, 1);

  // Clear author filter
  h.doc.getElementById('author-filter-clear').click();
  await flush();
  assert.equal(h.doc.getElementById('author-filter-chip').hidden, true);
  assert.equal(h.doc.getElementById('feed-list').children.length, 2);

  // Keyword search + empty search state + clear
  const searchInput = h.doc.getElementById('feed-search-input');
  searchInput.value = 'no-match-xyz';
  searchInput.dispatchEvent({ type: 'keydown', key: 'Enter' });
  await flush();
  assert.equal(h.doc.getElementById('feed-list').children.length, 0);
  assert.equal(h.doc.getElementById('feed-status').dataset.statusKey, 'noSearchResults');
  h.doc.getElementById('feed-search-clear').click();
  await flush();
  assert.equal(h.doc.getElementById('feed-list').children.length, 2);

  // Selected media cleared ONLY after post succeeds
  const photoFile = new File(['abc'], 'photo.png', { type: 'image/png' });
  h.doc.getElementById('post-media').files = [photoFile];
  h.doc.getElementById('post-media').dispatchEvent({ type: 'change' });
  h.doc.getElementById('post-body').value = 'With photo';
  h.doc.getElementById('post-submit').click();
  await flush();
  assert.equal(uploadedImageName, 'photo.webp', 'feed photo upload must use the re-encoded image, not the original');
  assert.equal(uploadedImageType, 'image/webp');
  assert.equal(h.doc.getElementById('media-selected').hidden, false, 'media selection must remain after failed post');
  h.doc.getElementById('post-submit').click();
  await flush();
  assert.equal(h.doc.getElementById('media-selected').hidden, true, 'media selection clears after post succeeds');
});

async function signInHarness(h, id = 'one@example.com', pass = 'pass-one') {
  await h.ready;
  h.doc.getElementById('login-identifier').value = id;
  h.doc.getElementById('login-password').value = pass;
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();
}

test('author profile edits a contact alias through the contacts proxy and refreshes chat', async () => {
  const meId = '11111111-1111-4111-8111-111111111111';
  const creatorId = '22222222-2222-4222-8222-222222222222';
  const postId = 'aaaa1111-1111-4111-8111-111111111111';
  let alias = 'Ông chủ cũ';
  const patchBodies = [];
  const requestPaths = [];
  const post = {
    id: postId,
    author: { id: creatorId, displayName: 'Trần Văn B' },
    body: 'Alias target post',
    image: null,
    createdAt: '2026-12-17T02:00:00Z',
    editedAt: null,
    commentCount: 0,
    reactions: [],
    mine: false,
  };
  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url, init = {}) => {
      const method = (init.method || 'GET').toUpperCase();
      requestPaths.push(`${method} ${url}`);
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: { id: meId, displayName: 'Minh' }, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url === `/api/social/v1/authors/${creatorId}`) {
        return jsonRes(200, {
          userId: creatorId, displayName: 'Trần Văn B', avatarUrl: null, bio: '',
          postCount: 1, followerCount: 0, followingCount: 0, following: false,
          followedBy: false, friendshipStatus: 'FRIENDS',
        });
      }
      if (url === '/api/social/v1/chat/contacts' && method === 'GET') {
        return jsonRes(200, [{
          contactUserId: creatorId, displayName: 'Trần Văn B', aliasName: alias, avatarUrl: null,
        }]);
      }
      if (url === `/api/social/v1/chat/contacts/${creatorId}` && method === 'PATCH') {
        const body = JSON.parse(init.body);
        patchBodies.push(body);
        alias = body.aliasName;
        return jsonRes(200, {
          contactUserId: creatorId, displayName: 'Trần Văn B', aliasName: alias, avatarUrl: null,
        });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        const u = new URL(url, 'https://example.test');
        return jsonRes(200, { items: u.searchParams.get('authorId') ? [] : [post], nextCursor: null });
      }
      if (url === `/api/social/v1/posts/${postId}`) return jsonRes(200, post);
      if (url.startsWith('/api/social/v1/chat/conversations')) return jsonRes(200, []);
      return null;
    },
  });

  await signInHarness(h);
  h.doc.getElementById(`post-${postId}`).querySelector('.author-trigger').click();
  await flush();

  const form = h.doc.getElementById('author-dialog-alias-form');
  const input = h.doc.getElementById('author-dialog-alias');
  const status = h.doc.getElementById('author-dialog-alias-status');
  assert.equal(form.hidden, false, 'contact alias form is visible for a contact');
  assert.equal(input.value, 'Ông chủ cũ');

  input.value = '  Sếp mới  ';
  form.dispatchEvent({ type: 'submit', preventDefault() {} });
  await flush();

  assert.deepEqual(patchBodies, [{ aliasName: 'Sếp mới' }]);
  assert.equal(input.value, 'Sếp mới');
  assert.equal(status.textContent, 'Nickname saved.');
  assert.ok(requestPaths.includes(`PATCH /api/social/v1/chat/contacts/${creatorId}`));

  input.value = '';
  form.dispatchEvent({ type: 'submit', preventDefault() {} });
  await flush();
  assert.deepEqual(patchBodies[1], { aliasName: null });
  assert.equal(input.value, '');
});

test('inline post & comment edits validate whitespace/maxLength, survive feed refresh without stale closure, localize aria-label, and restore focus', async () => {
  const authorId = '11111111-1111-1111-1111-111111111111';
  const postId = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
  const commentId = 'cccccccc-cccc-cccc-cccc-cccccccccccc';
  let postObj = {
    id: postId,
    author: { id: authorId, displayName: 'An Nguyen', avatarUrl: null },
    body: 'Initial post',
    image: null,
    createdAt: '2026-11-28T10:00:00Z',
    editedAt: null,
    commentCount: 1,
    reactions: [],
    mine: true,
  };
  let commentObj = {
    id: commentId,
    postId,
    author: { id: authorId, displayName: 'An Nguyen', avatarUrl: null },
    body: 'Initial comment',
    createdAt: '2026-11-28T10:01:00Z',
    editedAt: null,
    mine: true,
  };
  let failNextPatch = false;

  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: { id: authorId, displayName: 'An Nguyen' }, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, { items: [{ ...postObj }], nextCursor: null });
      }
      if (url.startsWith(`/api/social/v1/posts/${postId}/comments`)) {
        return jsonRes(200, { items: [{ ...commentObj }], nextCursor: null });
      }
      if (url === `/api/social/v1/posts/${postId}` && init.method === 'PATCH') {
        if (failNextPatch) {
          failNextPatch = false;
          return jsonRes(500, { error: { code: 'INTERNAL_ERROR' } });
        }
        const body = JSON.parse(init.body);
        postObj = { ...postObj, body: body.body, editedAt: '2026-11-28T10:05:00Z' };
        return jsonRes(200, postObj);
      }
      if (url === `/api/social/v1/comments/${commentId}` && init.method === 'PATCH') {
        const body = JSON.parse(init.body);
        commentObj = { ...commentObj, body: body.body, editedAt: '2026-11-28T10:06:00Z' };
        return jsonRes(200, commentObj);
      }
      return null;
    },
  });

  await signInHarness(h);
  const card = h.doc.getElementById(`post-${postId}`);

  // Whitespace-only post edit -> editEmpty, focuses textarea, no PATCH
  card.querySelector('[data-action="edit"]').click();
  const ta = card.querySelector('.post-body-wrap textarea');
  assert.equal(ta.getAttribute('aria-label'), 'Post body');
  ta.value = '   ';
  ta.dispatchEvent({ type: 'input' });
  card.querySelector('.post-body-wrap [data-edit-action="save"]').click();
  await flush();
  assert.equal(card.querySelector('.post-body-wrap .status-message').dataset.statusKey, 'editEmpty');
  assert.equal(h.doc.activeElement, ta);
  assert.equal(h.requests.filter((r) => r.init.method === 'PATCH').length, 0);

  // Over-limit post edit -> postTooLong, no PATCH
  ta.value = 'x'.repeat(1001);
  ta.dispatchEvent({ type: 'input' });
  card.querySelector('.post-body-wrap [data-edit-action="save"]').click();
  await flush();
  assert.equal(card.querySelector('.post-body-wrap .status-message').dataset.statusKey, 'postTooLong');
  assert.equal(h.requests.filter((r) => r.init.method === 'PATCH').length, 0);

  // Switch language while editor is open -> aria-label updates to VI
  h.doc.getElementById('lang-vi-button').click();
  assert.equal(ta.getAttribute('aria-label'), 'Nội dung bài viết');
  h.doc.getElementById('lang-en-button').click();

  // Refresh feed while editing post -> newer postObj is adopted in article._post and posts[]
  postObj = { ...postObj, body: 'Server refreshed post' };
  h.doc.getElementById('refresh-button').click();
  await flush();

  // Cancel restores refreshed post body (not stale initial postObj!) and focuses [data-action="edit"]
  card.querySelector('.post-body-wrap [data-edit-action="cancel"]').click();
  assert.equal(card.querySelector('.post-body').textContent, 'Server refreshed post');
  assert.equal(h.doc.activeElement, card.querySelector('[data-action="edit"]'));

  // Re-open, refresh again, then save -> updates refreshed post in posts[] and restores focus
  card.querySelector('[data-action="edit"]').click();
  const ta2 = card.querySelector('.post-body-wrap textarea');
  postObj = { ...postObj, body: 'Refreshed before save', reactions: [{ emoji: '👍', count: 2, mine: false }] };
  h.doc.getElementById('refresh-button').click();
  await flush();

  // Failed PATCH shows editFailed and re-enables controls
  failNextPatch = true;
  ta2.value = 'Updated after refresh';
  ta2.dispatchEvent({ type: 'input' });
  card.querySelector('.post-body-wrap [data-edit-action="save"]').click();
  await flush();
  assert.equal(card.querySelector('.post-body-wrap .status-message').dataset.statusKey, 'editFailed');
  assert.equal(ta2.disabled, false);

  // Retry save succeeds -> mutates refreshed posts[] object & restores focus
  card.querySelector('.post-body-wrap [data-edit-action="save"]').click();
  await flush();
  assert.equal(card.querySelector('.post-body').textContent, 'Updated after refresh');
  assert.equal(h.doc.activeElement, card.querySelector('[data-action="edit"]'));

  // Comment edit validation (whitespace + >500) + aria-label + focus restore
  card.querySelector('[data-action="comments"]').click();
  await flush();
  const cCard = card.querySelector('.comment-card');
  cCard.querySelector('[data-action="edit-comment"]').click();
  const cTa = cCard.querySelector('.comment-body-wrap textarea');
  assert.equal(cTa.getAttribute('aria-label'), 'Write a comment');
  cTa.value = '   ';
  cTa.dispatchEvent({ type: 'input' });
  cCard.querySelector('.comment-body-wrap [data-edit-action="save"]').click();
  await flush();
  assert.equal(cCard.querySelector('.comment-body-wrap .status-message').dataset.statusKey, 'editEmpty');
  cTa.value = 'y'.repeat(501);
  cTa.dispatchEvent({ type: 'input' });
  cCard.querySelector('.comment-body-wrap [data-edit-action="save"]').click();
  await flush();
  assert.equal(cCard.querySelector('.comment-body-wrap .status-message').dataset.statusKey, 'commentTooLong');
  cCard.querySelector('.comment-body-wrap [data-edit-action="cancel"]').click();
  assert.equal(h.doc.activeElement, cCard.querySelector('[data-action="edit-comment"]'));

  // Composer & comment over-limit client validation
  const postBodyEl = h.doc.getElementById('post-body');
  postBodyEl.value = 'z'.repeat(1001);
  h.doc.getElementById('post-submit').click();
  await flush();
  assert.equal(h.doc.getElementById('composer-status').dataset.statusKey, 'postTooLong');

  const commentInput = h.doc.getElementById(`comment-input-${postId}`);
  commentInput.value = 'c'.repeat(501);
  cCard.closest('.comments-region').querySelector('.comment-composer .button-primary').click();
  await flush();
  assert.equal(cCard.closest('.comments-region').querySelector('.comment-form-status').dataset.statusKey, 'commentTooLong');
});

test('reaction list can retry and never repaints results after logout', async () => {
  const user = { id: '11111111-1111-1111-1111-111111111111', displayName: 'Tester' };
  const post = {
    id: 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa', author: user, body: 'One',
    reactions: [{ emoji: '❤️', count: 2, mine: false }], mine: true,
  };
  let resolvePeople;
  const pending = new Promise((resolve) => { resolvePeople = resolve; });
  let attempts = 0;
  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url.startsWith('/api/social/v1/posts?')) return jsonRes(200, { items: [post] });
      if (url.includes('/reactions/')) {
        attempts++;
        if (attempts === 1) return jsonRes(500, {});
        await pending;
        return jsonRes(200, { items: [{ ...user, displayName: 'Not visible' }] });
      }
      return null;
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = 'one@example.com';
  h.doc.getElementById('login-password').value = 'pass-one';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();
  const people = h.doc.getElementById('reaction-people');
  h.doc.getElementById(`post-${post.id}`).querySelector('.reaction-pill').click();
  await flush();
  const more = h.doc.getElementById('reaction-people-more');
  assert.equal(more.textContent, 'Retry');
  more.click();
  await flush();
  assert.equal(attempts, 2);
  await confirmSignOut(h);
  resolvePeople();
  await flush();
  assert.equal(people.open, false);
  assert.equal(h.doc.getElementById('reaction-people-list').children.length, 0);
});

test('changed feed filters clear old rows on failure while retry and author focus remain available', async () => {
  const authorA = '11111111-1111-1111-1111-111111111111';
  const authorB = '22222222-2222-2222-2222-222222222222';
  const postA = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
  const postB = 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb';
  let failSearch = false;
  let failAuthor = false;

  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: { id: authorA, displayName: 'Author A' }, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        const parsed = new URL(`https://x${url}`);
        const q = parsed.searchParams.get('q');
        const aid = parsed.searchParams.get('authorId');
        if (failSearch && q === 'boom') {
          return jsonRes(500, { error: { code: 'INTERNAL_ERROR' } });
        }
        if (aid === authorB) {
          if (failAuthor) return jsonRes(500, { error: { code: 'INTERNAL_ERROR' } });
          return jsonRes(200, {
            items: [{ id: postB, author: { id: authorB, displayName: 'Author B' }, body: 'B post', image: null, createdAt: '2026-11-28T10:00:00Z', editedAt: null, commentCount: 0, reactions: [], mine: false }],
            nextCursor: null,
          });
        }
        return jsonRes(200, {
          items: [{ id: postA, author: { id: authorA, displayName: 'Author A' }, body: 'A post', image: null, createdAt: '2026-11-28T10:00:00Z', editedAt: null, commentCount: 1, reactions: [], mine: true }],
          nextCursor: 'cursor-page-2',
        });
      }
      if (url.startsWith(`/api/social/v1/posts/${postA}/comments`)) {
        return jsonRes(200, {
          items: [{ id: 'c1', postId: postA, author: { id: authorB, displayName: 'Author B' }, body: 'Comment by B', createdAt: '2026-11-28T10:01:00Z', editedAt: null, mine: false }],
          nextCursor: null,
        });
      }
      if (url === `/api/social/v1/authors/${authorB}`) {
        return jsonRes(200, { userId: authorB, displayName: 'Author B', avatarUrl: null, postCount: 1 });
      }
      return null;
    },
  });

  await signInHarness(h);
  assert.equal(h.doc.getElementById('load-more-button').hidden, false);

  // Starting a different search removes the old results and their cursor.
  failSearch = true;
  const searchInput = h.doc.getElementById('feed-search-input');
  searchInput.value = 'boom';
  searchInput.dispatchEvent({ type: 'keydown', key: 'Enter' });
  assert.equal(Boolean(h.doc.getElementById(`post-${postA}`)), false, 'old rows must clear as the search starts');
  await flush();
  assert.equal(h.doc.getElementById('load-more-button').hidden, true);
  assert.equal(h.doc.getElementById('feed-status').dataset.statusKey, 'feedError');
  assert.equal(Boolean(h.doc.getElementById(`post-${postA}`)), false);

  // Retry the current search, then simulate a refresh failure in that same scope.
  failSearch = false;
  h.doc.getElementById('refresh-button').click();
  await flush();
  const cardA = h.doc.getElementById(`post-${postA}`);
  assert.ok(cardA);
  failSearch = true;
  h.doc.getElementById('refresh-button').click();
  await flush();
  assert.equal(h.doc.getElementById(`post-${postA}`), cardA);
  failSearch = false;

  // Filtering from the author's comments removes the old result and moves focus.
  cardA.querySelector('[data-action="comments"]').click();
  await flush();
  const commentTrigger = cardA.querySelector('.comment-card .author-trigger');
  commentTrigger.click();
  await flush();
  failAuthor = true;
  h.doc.getElementById('author-dialog-filter').click();
  await flush();
  assert.equal(Boolean(h.doc.getElementById(`post-${postA}`)), false);
  assert.equal(h.doc.getElementById('feed-status').dataset.statusKey, 'feedError');
  assert.equal(h.doc.activeElement.isConnected, true);
  assert.equal(h.doc.activeElement, h.doc.getElementById('author-filter-clear'));

  // Combined q + authorId query sends both params with no stale cursor
  const combinedCall = h.requests.find((r) => r.url.includes(`authorId=${authorB}`) && r.url.includes('q=boom') && !r.url.includes('cursor='));
  assert.ok(combinedCall, 'expected combined authorId + q request without stale cursor');

  failAuthor = false;
  h.doc.getElementById('refresh-button').click();
  await flush();
  assert.ok(h.doc.getElementById(`post-${postB}`));
});

test('creating a post does not replace results or errors for a search started while posting', async () => {
  const author = { id: '11111111-1111-1111-1111-111111111111', displayName: 'An' };
  const post = {
    id: 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb', author, body: 'New post', image: null,
    createdAt: '2026-11-28T10:00:00Z', editedAt: null, commentCount: 0, reactions: [], mine: true,
  };
  let finishPost;
  let saved = false;
  const posting = new Promise((resolve) => { finishPost = resolve; });
  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: author, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url === '/api/social/v1/posts' && init.method === 'POST') {
        await posting;
        saved = true;
        return jsonRes(201, post);
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        if (new URL(url, 'https://example.test').searchParams.get('q')) {
          return jsonRes(503, { error: { code: 'TEMPORARY_FAILURE' } });
        }
        return jsonRes(200, { items: saved ? [post] : [], nextCursor: null });
      }
      return null;
    },
  });
  await signInHarness(h);
  h.doc.getElementById('post-body').value = post.body;
  h.doc.getElementById('post-submit').click();
  await flush();
  const search = h.doc.getElementById('feed-search-input');
  search.value = 'unrelated';
  search.dispatchEvent({ type: 'keydown', key: 'Enter' });
  await flush();
  assert.equal(h.doc.getElementById('feed-status').dataset.statusKey, 'feedError');

  finishPost();
  await flush();
  assert.equal(saved, true);
  assert.equal(Boolean(h.doc.getElementById(`post-${post.id}`)), false);
  assert.equal(h.doc.getElementById('feed-status').dataset.statusKey, 'feedError');

  h.doc.getElementById('feed-search-clear').click();
  await flush();
  assert.ok(h.doc.getElementById(`post-${post.id}`));
});

test('author modal handles 404/500, 401 session expiry, and Escape cancel ignoring stale fetch resolution', async () => {
  const authorId = '11111111-1111-1111-1111-111111111111';
  const postId = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
  let authorMode = 'error500';
  let releaseAuthor;
  const authorGate = new Promise((resolve) => {
    releaseAuthor = resolve;
  });

  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: { id: authorId, displayName: 'An' }, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, {
          items: [{ id: postId, author: { id: authorId, displayName: 'An' }, body: 'Hi', image: null, createdAt: '2026-11-28T10:00:00Z', editedAt: null, commentCount: 0, reactions: [], mine: false }],
          nextCursor: null,
        });
      }
      if (url === `/api/social/v1/authors/${authorId}`) {
        if (authorMode === 'error500') return jsonRes(500, { error: { code: 'INTERNAL_ERROR' } });
        if (authorMode === 'delayed') {
          await authorGate;
          return jsonRes(200, { userId: authorId, displayName: 'An', avatarUrl: null, postCount: 9 });
        }
        if (authorMode === 'ok') {
          return jsonRes(200, { userId: authorId, displayName: 'An', avatarUrl: null, postCount: 1 });
        }
        return jsonRes(401, { error: { code: 'UNAUTHORIZED' } });
      }
      if (url === '/api/social/v1/session/refresh') {
        return jsonRes(401, { error: { code: 'UNAUTHORIZED' } });
      }
      return null;
    },
  });

  await signInHarness(h);
  const trigger = h.doc.getElementById(`post-${postId}`).querySelector('.author-trigger');

  // 500 error shows authorProfileError and keeps filter button hidden
  trigger.click();
  await flush();
  const authorStatus = h.doc.getElementById('author-dialog-status');
  assert.equal(authorStatus.dataset.statusKey, 'authorProfileError');
  assert.equal(h.doc.getElementById('author-dialog-filter').hidden, true);
  assert.equal(authorStatus.querySelectorAll('button').length, 1);

  // Switching language must localize the error without wiping the retry action.
  h.doc.getElementById('lang-vi-button').click();
  assert.equal(authorStatus.dataset.statusKey, 'authorProfileError');
  assert.match(authorStatus._text, /^Không tải được hồ sơ tác giả\./);
  assert.equal(authorStatus.querySelectorAll('button').length, 1, 'language switch must keep the retry button');
  assert.equal(authorStatus.querySelector('button').textContent, 'Thử lại');
  h.doc.getElementById('lang-en-button').click();
  assert.match(authorStatus._text, /^Could not load author profile\./);
  assert.equal(authorStatus.querySelectorAll('button').length, 1);
  assert.equal(authorStatus.querySelector('button').textContent, 'Retry');

  // The rebuilt retry button still retries the same author.
  authorMode = 'ok';
  authorStatus.querySelector('button').click();
  await flush();
  assert.equal(authorStatus.dataset.statusKey, '');
  assert.equal(h.doc.getElementById('author-dialog-title').textContent, 'An');
  assert.equal(h.doc.getElementById('author-dialog').open, true);
  h.doc.getElementById('author-dialog-close').click();

  // Delayed fetch cancelled by Escape/close must not repopulate dialog
  authorMode = 'delayed';
  const beforeOpen = h.requests.length;
  trigger.click();
  await flush();
  const parallelPage = h.requests.slice(beforeOpen).find(r => r.url.includes('authorId='));
  assert.ok(parallelPage, 'start posts while profile is pending');
  assert.equal(h.doc.getElementById('author-profile-posts').children.length, 0);
  h.doc.getElementById('author-dialog').close();
  assert.equal(parallelPage.init.signal.aborted, true);
  releaseAuthor();
  await flush();
  assert.equal(h.doc.getElementById('author-dialog').open, false);
  assert.equal(h.doc.getElementById('author-dialog-filter').hidden, true);

  // 401 closes dialog and expires session
  authorMode = 'unauth';
  trigger.click();
  await flush();
  assert.equal(h.doc.getElementById('author-dialog').open, false);
  assert.equal(h.doc.getElementById('login-status').dataset.statusKey, 'sessionExpired');
});

test('avatars recover after transient failure, expire session on 401, update on refresh, and prune/revoke object URLs', async () => {
  const authorId = '11111111-1111-1111-1111-111111111111';
  const post1Id = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
  const post2Id = 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb';
  const imgId = '55555555-5555-5555-5555-555555555555';
  const avatar1 = `/api/v1/files/avatars/${authorId}-v1.png`;
  const avatar2 = `/api/v1/files/avatars/${authorId}-v2.png`;
  let failAvatarOnce = true;
  let feedVersion = 1;
  let unauthAvatar = false;

  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: { id: authorId, displayName: 'An', avatarUrl: null }, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url === '/api/social/v1/session/logout') {
        return jsonRes(204, null);
      }
      if (url === '/api/social/v1/session/refresh') {
        return jsonRes(401, { error: { code: 'UNAUTHORIZED' } });
      }
      if (url === avatar1) {
        if (unauthAvatar) return jsonRes(401, { error: { code: 'UNAUTHORIZED' } });
        if (failAvatarOnce) {
          failAvatarOnce = false;
          return jsonRes(500, { error: { code: 'INTERNAL_ERROR' } });
        }
        return new Response(new Blob(['png1'], { type: 'image/png' }), { status: 200 });
      }
      if (url === avatar2) {
        return new Response(new Blob(['png2'], { type: 'image/png' }), { status: 200 });
      }
      if (url === `/api/social/v1/images/${imgId}` || url === `/api/social/v1/images/${imgId}?w=640`) {
        return new Response(new Blob(['img'], { type: 'image/png' }), { status: 200 });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        if (feedVersion === 1) {
          return jsonRes(200, {
            items: [
              { id: post1Id, author: { id: authorId, displayName: 'An', avatarUrl: avatar1 }, body: 'P1', image: { url: `/api/social/v1/images/${imgId}` }, createdAt: '2026-11-28T10:00:00Z', editedAt: null, commentCount: 0, reactions: [], mine: false },
            ],
            nextCursor: null,
          });
        }
        if (feedVersion === 2) {
          return jsonRes(200, {
            items: [
              { id: post1Id, author: { id: authorId, displayName: 'An', avatarUrl: avatar2 }, body: 'P1', image: null, createdAt: '2026-11-28T10:00:00Z', editedAt: null, commentCount: 0, reactions: [], mine: false },
              { id: post2Id, author: { id: authorId, displayName: 'An', avatarUrl: null }, body: 'P2', image: null, createdAt: '2026-11-28T10:01:00Z', editedAt: null, commentCount: 0, reactions: [], mine: false },
            ],
            nextCursor: null,
          });
        }
        return jsonRes(200, {
          items: [
            { id: post2Id, author: { id: authorId, displayName: 'An', avatarUrl: avatar1 }, body: 'P2', image: null, createdAt: '2026-11-28T10:01:00Z', editedAt: null, commentCount: 0, reactions: [], mine: false },
          ],
          nextCursor: null,
        });
      }
      return null;
    },
  });

  await signInHarness(h);
  await flush();
  const card1 = h.doc.getElementById(`post-${post1Id}`);
  assert.equal(card1.querySelector('.author-trigger img.avatar-img'), null, 'initial transient 500 keeps initials fallback');
  assert.ok(card1.querySelector('.post-image-wrap img.post-image'));

  // Refresh updates avatarUrl on existing post AND prunes removed image blob URL
  feedVersion = 2;
  h.doc.getElementById('refresh-button').click();
  await flush();
  assert.ok(card1.querySelector('.author-trigger img.avatar-img'), 'updated avatarUrl loads on refresh');
  assert.equal(h.revokedUrls.length, 1, 'pruned removed post image blob URL');

  // Switch to feedVersion 3 where post1 (with avatar2) is gone and post2 uses avatar1 (recovering from earlier transient failure!)
  feedVersion = 3;
  h.doc.getElementById('refresh-button').click();
  await flush();
  const card2 = h.doc.getElementById(`post-${post2Id}`);
  assert.ok(card2.querySelector('.author-trigger img.avatar-img'), 'transiently failed avatar1 recovers on later render');
  assert.equal(h.revokedUrls.length, 2, 'pruned unused avatar2 blob URL');

  // Sign out (confirmed) revokes remaining avatar1 blob URL
  await confirmSignOut(h);
  assert.equal(h.revokedUrls.length, 3, 'sign out revokes remaining blob URLs');

  // 401 on avatar expires session
  failAvatarOnce = false;
  unauthAvatar = true;
  await signInHarness(h);
  assert.equal(h.doc.getElementById('login-status').dataset.statusKey, 'sessionExpired');
});

test('same-card avatar retries after 500 on Refresh, deduplicates in-flight fetches, renders cached comment avatars, and expires on 401 retry', async () => {
  const author1Id = '11111111-1111-1111-1111-111111111111';
  const author3Id = '33333333-3333-3333-3333-333333333333';
  const author4Id = '44444444-4444-4444-4444-444444444444';
  const post1Id = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
  const post3Id = 'cccccccc-cccc-cccc-cccc-cccccccccccc';
  const post4Id = 'dddddddd-dddd-dddd-dddd-dddddddddddd';
  const comment1Id = 'eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee';
  const avatar1 = `/api/v1/files/avatars/${author1Id}-same.png`;
  const avatar3 = `/api/v1/files/avatars/${author3Id}-delayed.png`;
  const avatar4 = `/api/v1/files/avatars/${author4Id}-unauth.png`;

  let avatar1Mode = 'error500';
  let avatar1Fetches = 0;
  let avatar3Fetches = 0;
  let avatar4Mode = 'error500';
  let feedPhase = 1;
  let releaseAvatar3;
  const avatar3Gate = new Promise((resolve) => {
    releaseAvatar3 = resolve;
  });

  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: { id: author1Id, displayName: 'An', avatarUrl: null }, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url === '/api/social/v1/session/refresh') {
        return jsonRes(401, { error: { code: 'UNAUTHORIZED' } });
      }
      if (url === avatar1) {
        avatar1Fetches += 1;
        if (avatar1Mode === 'error500') {
          return jsonRes(500, { error: { code: 'INTERNAL_ERROR' } });
        }
        return new Response(new Blob(['png1'], { type: 'image/png' }), { status: 200 });
      }
      if (url === avatar3) {
        avatar3Fetches += 1;
        await avatar3Gate;
        return new Response(new Blob(['png3'], { type: 'image/png' }), { status: 200 });
      }
      if (url === avatar4) {
        if (avatar4Mode === 'error500') {
          return jsonRes(500, { error: { code: 'INTERNAL_ERROR' } });
        }
        return jsonRes(401, { error: { code: 'UNAUTHORIZED' } });
      }
      if (url.startsWith(`/api/social/v1/posts/${post1Id}/comments`)) {
        return jsonRes(200, {
          items: [
            { id: comment1Id, postId: post1Id, author: { id: author1Id, displayName: 'An', avatarUrl: avatar1 }, body: 'Cached avatar comment', createdAt: '2026-11-28T10:02:00Z', editedAt: null, mine: false },
          ],
          nextCursor: null,
        });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        const items = [
          { id: post1Id, author: { id: author1Id, displayName: 'An', avatarUrl: avatar1 }, body: 'Same card post', image: null, createdAt: '2026-11-28T10:00:00Z', editedAt: null, commentCount: 1, reactions: [], mine: false },
        ];
        if (feedPhase >= 2) {
          items.push({ id: post3Id, author: { id: author3Id, displayName: 'Chi', avatarUrl: avatar3 }, body: 'Delayed avatar post', image: null, createdAt: '2026-11-28T10:01:00Z', editedAt: null, commentCount: 0, reactions: [], mine: false });
        }
        if (feedPhase >= 3) {
          items.push({ id: post4Id, author: { id: author4Id, displayName: 'Dung', avatarUrl: avatar4 }, body: '401 retry post', image: null, createdAt: '2026-11-28T10:02:00Z', editedAt: null, commentCount: 0, reactions: [], mine: false });
        }
        return jsonRes(200, { items, nextCursor: null });
      }
      return null;
    },
  });

  await signInHarness(h);
  await flush();
  const card1 = h.doc.getElementById(`post-${post1Id}`);
  assert.equal(avatar1Fetches, 1);
  assert.equal(card1.querySelector('.author-trigger img.avatar-img'), null, 'initial 500 keeps initials fallback');

  // Same-card Refresh retries avatar1 and attaches img.avatar-img without creating a new card
  avatar1Mode = 'ok';
  h.doc.getElementById('refresh-button').click();
  await flush();
  assert.equal(h.doc.getElementById(`post-${post1Id}`), card1, 'refresh reuses same post card');
  assert.equal(avatar1Fetches, 2, 'refresh retries failed avatar on same card');
  assert.ok(card1.querySelector('.author-trigger img.avatar-img')?.src.startsWith('blob:'));

  // Language toggle DOM syncs must not re-fetch already loaded avatar1
  h.doc.getElementById('lang-vi-button').click();
  h.doc.getElementById('lang-en-button').click();
  await flush();
  assert.equal(avatar1Fetches, 2);

  // Expanding comments renders cached avatar1 immediately on disconnected newly built comment card
  card1.querySelector('[data-action="comments"]').click();
  await flush();
  const commentImg = card1.querySelector('.comment-card .author-trigger img.avatar-img');
  assert.ok(commentImg, 'cached avatar must render on newly created comment card');
  assert.ok(commentImg.src.startsWith('blob:'));
  assert.equal(avatar1Fetches, 2, 'cached comment avatar must not trigger extra fetch');

  // In-flight avatar fetch is deduplicated across language toggle DOM sync
  feedPhase = 2;
  h.doc.getElementById('refresh-button').click();
  await flush();
  assert.equal(avatar3Fetches, 1);
  h.doc.getElementById('lang-vi-button').click();
  h.doc.getElementById('lang-en-button').click();
  assert.equal(avatar3Fetches, 1, 'language toggle during in-flight fetch must not issue duplicate request');
  releaseAvatar3();
  await flush();
  const card3 = h.doc.getElementById(`post-${post3Id}`);
  assert.ok(card3.querySelector('.author-trigger img.avatar-img')?.src.startsWith('blob:'));
  assert.equal(avatar3Fetches, 1);

  // 401 on avatar during Refresh retry (after initial 500) expires session
  feedPhase = 3;
  h.doc.getElementById('refresh-button').click();
  await flush();
  assert.notEqual(h.doc.getElementById('login-status').dataset.statusKey, 'sessionExpired');
  avatar4Mode = 'unauth';
  h.doc.getElementById('refresh-button').click();
  await flush();
  assert.equal(h.doc.getElementById('login-status').dataset.statusKey, 'sessionExpired');
});

test('videoUploadsEnabled=false on POST /videos keeps composer visible, video error Retry re-fetches, reaction tray closes immediately, and announcement stays visible when disabled', async () => {
  const authorId = '11111111-1111-1111-1111-111111111111';
  const postId = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
  const videoId = '66666666-6666-6666-6666-666666666666';
  let videoUploadsEnabled = true;
  let webEnabled = true;
  let videoFetches = 0;

  const h = makeHarness({
    hash: '#lang-en',
    search: '?utm=1',
    handler: async (url, init) => {
      if (url === '/api/social/v1/config') {
        return jsonRes(200, {
          webEnabled,
          videoUploadsEnabled,
          announcement: {
            titleVi: 'Thông báo VI',
            bodyVi: 'Nội dung VI',
            titleEn: 'Notice EN',
            bodyEn: 'Body EN',
          },
        });
      }
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: { id: authorId, displayName: 'An' }, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, {
          items: [{ id: postId, author: { id: authorId, displayName: 'An' }, body: 'Video post', image: null, video: { url: `/api/social/v1/videos/${videoId}` }, createdAt: '2026-11-28T10:00:00Z', editedAt: null, commentCount: 0, reactions: [], mine: false }],
          nextCursor: null,
        });
      }
      if (url === `/api/social/v1/videos/${videoId}`) {
        videoFetches += 1;
        return new Response(new Blob(['mp4'], { type: 'video/mp4' }), { status: 200 });
      }
      if (url === '/api/social/v1/videos' && init.method === 'POST') {
        videoUploadsEnabled = false;
        return jsonRes(403, { error: { code: 'SOCIAL_FEATURE_DISABLED' } });
      }
      if (url.startsWith(`/api/social/v1/posts/${postId}/reactions/`)) {
        return jsonRes(200, { reactions: [{ emoji: '👍', count: 1, mine: true }] });
      }
      return null;
    },
  });

  await signInHarness(h);

  // Bilingual announcement banner displays EN, and switching to VI preserves query string
  assert.equal(h.doc.getElementById('announcement-card').hidden, false);
  assert.equal(h.doc.getElementById('announcement-title').textContent, 'Notice EN');
  h.doc.getElementById('lang-vi-button').click();
  assert.equal(h.historyStub.lastUrl, '/social/?utm=1');
  assert.equal(h.doc.getElementById('announcement-title').textContent, 'Thông báo VI');
  h.doc.getElementById('lang-en-button').click();

  // Reaction picker tray hides immediately on option click before awaiting network
  const card = h.doc.getElementById(`post-${postId}`);
  const tray = openReactions(card);
  tray.querySelector('.reaction-emoji-option[data-emoji="👍"]').click();
  assert.equal(card.querySelector('.reaction-picker-tray'), null);
  assert.equal(h.doc.activeElement, card);
  await flush();

  // Language toggle updates .video-load-button text
  h.doc.getElementById('lang-vi-button').click();
  assert.equal(card.querySelector('.video-load-button').textContent, 'Tải video');
  h.doc.getElementById('lang-en-button').click();
  assert.equal(card.querySelector('.video-load-button').textContent, 'Load video');

  // Video playback error -> shows videoPlaybackFailed + Retry -> refresh preserves error UI -> Retry evicts cache, revokes old URL, guards double-click, and re-fetches
  card.querySelector('.video-load-button').click();
  await flush();
  assert.equal(videoFetches, 1);
  const videoEl = card.querySelector('video.post-video');
  videoEl.dispatchEvent({ type: 'error' });
  const errEl = card.querySelector('.video-error');
  assert.equal(errEl.dataset.videoErrorKey, 'videoPlaybackFailed');
  h.doc.getElementById('lang-vi-button').click();
  assert.equal(card.querySelector('.video-error').textContent, 'Chưa phát được video này. Hãy thử lại.');
  h.doc.getElementById('lang-en-button').click();

  h.doc.getElementById('refresh-button').click();
  await flush();
  assert.equal(card.querySelector('.video-error')?.dataset.videoErrorKey, 'videoPlaybackFailed');
  assert.ok(card.querySelector('.video-retry-button'), 'refresh while video error is shown keeps Retry button');

  card.querySelector('.video-retry-button').click();
  assert.equal(card.querySelector('.video-retry-button'), null, 'Retry removes button synchronously to prevent double-click');
  await flush();
  assert.equal(videoFetches, 2, 'Retry must re-fetch video instead of reusing failed blob URL');
  assert.equal(h.revokedUrls.length >= 1, true, 'Retry must revoke previous failed video blob URL');

  // POST /videos returning 403 SOCIAL_FEATURE_DISABLED when webEnabled=true keeps composer visible and sets mediaVideoDisabled
  const videoFile = new File(['mp4'], 'clip.mp4', { type: 'video/mp4' });
  h.doc.getElementById('post-media').files = [videoFile];
  h.doc.getElementById('post-media').dispatchEvent({ type: 'change' });
  h.doc.getElementById('post-body').value = 'My video';
  h.doc.getElementById('post-submit').click();
  await flush();
  assert.equal(h.doc.getElementById('unavailable-panel').hidden, true);
  assert.equal(h.doc.getElementById('composer-panel').hidden, false);
  assert.equal(h.doc.getElementById('media-selected').hidden, true);
  assert.equal(h.doc.getElementById('composer-status').dataset.statusKey, 'mediaVideoDisabled');

  // Announcement stays visible when webEnabled turns false
  webEnabled = false;
  h.doc.dispatchEvent({ type: 'visibilitychange' });
  await flush();
  assert.equal(h.doc.getElementById('unavailable-panel').hidden, false);
  assert.equal(h.doc.getElementById('announcement-card').hidden, false);
});

test('inline card/comment feedback, sign-in validation/password retention, filtered publish notice, image error collapse, retry classes, and #post-<id> hash scroll', async () => {
  const meId = '11111111-1111-1111-1111-111111111111';
  const postOne = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
  const postTwo = 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb';
  const imgUuid = '33333333-3333-3333-3333-333333333333';
  let failFirstLogin = true;
  let failReaction = false;

  const h = makeHarness({
    hash: `#post-${postTwo}`,
    handler: async (url, opts) => {
      if (url === '/api/social/v1/session/login') {
        if (failFirstLogin) {
          failFirstLogin = false;
          return jsonRes(401, { error: { code: 'INVALID_CREDENTIALS' } });
        }
        return jsonRes(200, {
          user: { id: meId, displayName: 'Me' },
          accessToken: 'acc',
          accessTokenExpiresIn: 3600,
          refreshToken: 'ref',
        });
      }
      if (url === `/api/social/v1/posts?limit=15&q=match`) {
        return null;
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, {
          items: [
            {
              id: postOne,
              author: { id: meId, displayName: 'Me' },
              body: 'Broken image post',
              createdAt: '2026-12-01T10:00:00Z',
              image: { url: `/api/v1/feed/images/${imgUuid}`, width: 1600, height: 900 },
              reactions: [],
              commentCount: 0,
            },
            {
              id: postTwo,
              author: { id: meId, displayName: 'Me' },
              body: 'Linked post target',
              createdAt: '2026-12-01T09:00:00Z',
              reactions: [],
              commentCount: 0,
            },
          ],
          nextCursor: null,
        });
      }
      if (url === `/api/social/v1/images/${imgUuid}` || url === `/api/social/v1/images/${imgUuid}?w=640`) {
        return jsonRes(500, { error: { code: 'IMAGE_FAIL' } });
      }
      if (url === `/api/social/v1/posts/${postOne}/comments?limit=15`) {
        return jsonRes(500, { error: { code: 'COMMENTS_FAIL' } });
      }
      if (url.includes('/reactions/')) {
        if (failReaction) return jsonRes(500, { error: { code: 'REACT_FAIL' } });
        return jsonRes(200, { reactions: [{ emoji: '👍', count: 1, mine: true }] });
      }
      if (url === '/api/social/v1/posts' && opts?.method === 'POST') {
        return jsonRes(201, {
          id: 'dddddddd-dddd-dddd-dddd-dddddddddddd',
          author: { id: meId, displayName: 'Me' },
          body: 'Filtered post',
          createdAt: '2026-12-01T11:00:00Z',
          reactions: [],
          commentCount: 0,
        });
      }
      return null;
    },
  });
  await h.ready;

  // 1. Polite aria-live on #composer-status + unbroken header brand rules + landscape shorts CSS
  const composerStatus = h.doc.getElementById('composer-status');
  assert.equal(composerStatus.getAttribute('aria-live'), 'polite');
  assert.equal(composerStatus.getAttribute('role'), 'status');

  // 2. Empty sign-in focuses missing field, sets aria-invalid, and failed login preserves password
  const loginId = h.doc.getElementById('login-identifier');
  const loginPw = h.doc.getElementById('login-password');
  loginId.value = 'tester';
  loginPw.value = '';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();
  assert.equal(loginPw.getAttribute('aria-invalid'), 'true');
  assert.equal(h.doc.activeElement, loginPw);

  loginPw.value = 'secret-pass';
  loginPw.dispatchEvent({ type: 'input' });
  assert.equal(loginPw.getAttribute('aria-invalid'), null);
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();
  assert.equal(h.doc.getElementById('login-status').dataset.statusKey, 'signinFailed');
  assert.equal(loginPw.value, 'secret-pass', 'transient failed login should preserve password');

  // Successful login clears password and scrolls #post-<id> link target into view
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();
  assert.equal(loginPw.value, '');
  const cardTwo = h.doc.getElementById(`post-${postTwo}`);
  assert.ok(cardTwo.classList.contains('is-linked-post'));
  assert.ok(cardTwo.scrolledIntoViewOpts);

  // 3. Broken image collapses placeholder aspectRatio cleanly
  const cardOne = h.doc.getElementById(`post-${postOne}`);
  const imgWrap = cardOne.querySelector('.post-image-wrap');
  assert.equal(imgWrap.dataset.imageError, '1');
  assert.equal(imgWrap.style.aspectRatio, '');

  // 4. Retry button in failed comments uses consistent button-secondary class
  cardOne.querySelector('[data-action="comments"]').click();
  await flush();
  const retryBtn = cardOne.querySelector('.comments-retry-button');
  assert.ok(retryBtn.classList.contains('button'));
  assert.ok(retryBtn.classList.contains('button-secondary'));

  // 5. Empty comment renders inline .comment-form-status inside the card, clears on input
  const commentBtn = cardOne.querySelector('.comment-composer .button-primary');
  const commentInput = h.doc.getElementById(`comment-input-${postOne}`);
  commentBtn.click();
  await flush();
  const formStatus = cardOne.querySelector('.comment-form-status');
  assert.equal(formStatus.dataset.statusKey, 'commentValidation');
  assert.equal(commentInput.getAttribute('aria-invalid'), 'true');
  assert.equal(h.doc.activeElement, commentInput);
  commentInput.value = 'Hello';
  commentInput.dispatchEvent({ type: 'input' });
  assert.equal(formStatus.dataset.statusKey, '');

  // 6. Reaction failure + Copy show inline .post-card-status right on the card
  failReaction = true;
  openReactions(cardOne).querySelector('[data-emoji="👍"]').click();
  await flush();
  assert.equal(cardOne.querySelector('.post-card-status').dataset.statusKey, 'reactionFailed');

  cardOne.querySelector('[data-action="share"]').click();
  await flush();
  assert.equal(cardOne.querySelector('.post-card-status').dataset.statusKey, 'copied');

  // 7. Publishing under active search filter reports postPublishedFiltered
  const searchEl = h.doc.getElementById('feed-search-input');
  searchEl.value = 'match';
  searchEl.dispatchEvent({ type: 'keydown', key: 'Enter' });
  await flush();
  h.doc.getElementById('post-body').value = 'Unmatched new post';
  h.doc.getElementById('post-submit').click();
  await flush();
  assert.equal(composerStatus.dataset.statusKey, 'postPublishedFiltered');
});

test('acknowledged feed comment survives read failure and retry keeps the cursor', async () => {
  const user = { id: '11111111-1111-1111-1111-111111111111', displayName: 'An' };
  const postId = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
  const comment = (id, body, hour) => ({
    id, postId, author: user, body, createdAt: `2026-12-01T${hour}:00:00Z`, editedAt: null, mine: true,
  });
  const first = comment('bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb', 'First page comment', '10');
  const older = comment('cccccccc-cccc-cccc-cccc-cccccccccccc', 'Next page comment', '11');
  const confirmed = comment('dddddddd-dddd-dddd-dddd-dddddddddddd', 'Just published', '12');
  const recovered = comment('eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee', 'Confirmed on retry', '13');
  const post = { id: postId, author: user, body: 'Post', createdAt: '2026-12-01T09:00:00Z', commentCount: 2, reactions: [] };
  const commentsPath = `/api/social/v1/posts/${postId}/comments`;
  let pageAttempts = 0;
  const recoveryAttempts = [];
  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url.startsWith('/api/social/v1/posts?')) return jsonRes(200, { items: [post] });
      if (url === `/api/social/v1/posts/${postId}`) return jsonRes(503, null);
      if (url === commentsPath && init.method === 'POST') {
        const request = JSON.parse(init.body);
        if (request.body === confirmed.body) return jsonRes(201, confirmed);
        recoveryAttempts.push(request);
        if (recoveryAttempts.length === 1) throw new TypeError('Connection dropped after the server saved the comment');
        if (recoveryAttempts.length === 2) {
          return jsonRes(429, { error: { code: 'RATE_LIMITED', details: { retryAfterSeconds: 30 } } });
        }
        return jsonRes(200, recovered);
      }
      if (url === `${commentsPath}?limit=20`) return jsonRes(200, { items: [first], nextCursor: 'remaining' });
      if (url === `${commentsPath}?limit=20&cursor=remaining`) {
        return ++pageAttempts === 1 ? jsonRes(503, null) : jsonRes(200, { items: [older, confirmed], nextCursor: null });
      }
      return null;
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = 'an@example.com';
  h.doc.getElementById('login-password').value = 'password';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  const card = h.doc.getElementById(`post-${postId}`);
  card.querySelector('[data-action="comments"]').click();
  await flush();
  const bodies = () => card.querySelectorAll('.comment-body').map((item) => item.textContent);
  assert.deepEqual(bodies(), [first.body]);

  const input = h.doc.getElementById(`comment-input-${postId}`);
  const send = card.querySelector('.comment-composer .button-primary');
  input.value = confirmed.body;
  input.dispatchEvent({ type: 'input' });
  send.click();
  await flush();

  assert.equal(input.value, '', 'an acknowledged comment is no longer a draft');
  assert.equal(send.disabled, false);
  assert.equal(card.querySelector('.comment-form-status').textContent, 'Comment posted.');
  assert.deepEqual(bodies(), [first.body, confirmed.body]);

  card.querySelector('.comments-load-more').click();
  await flush();
  assert.equal(card.querySelector('.comments-error-text').textContent, 'Could not load comments.');
  assert.deepEqual(bodies(), [first.body, confirmed.body]);
  card.querySelector('.comments-retry-button').click();
  await flush();
  assert.equal(card.querySelector('.comments-error-banner').hidden, true);
  assert.deepEqual(bodies(), [first.body, older.body, confirmed.body]);
  assert.equal(h.requests.filter(({ url, init }) => url === commentsPath && init.method === 'POST').length, 1);
  h.doc.getElementById('lang-vi-button').click();
  const status = card.querySelector('.comment-form-status');
  assert.equal(status.textContent, 'Đã đăng bình luận.');

  input.value = recovered.body;
  input.dispatchEvent({ type: 'input' });
  send.click();
  await flush();
  assert.equal(status.textContent, 'Chưa xác nhận được bình luận. Hãy thử gửi lại.');
  assert.equal(input.value, recovered.body);
  assert.equal(send.disabled, false);
  send.click();
  await flush();
  assert.equal(status.textContent, 'Chưa xác nhận được bình luận. Hãy chờ rồi thử gửi lại.');
  assert.equal(input.value, recovered.body);
  send.click();
  await flush();
  assert.equal(input.value, '');
  assert.equal(status.textContent, 'Đã đăng bình luận.');
  assert.equal(h.doc.getElementById('feed-status').textContent, '');
  assert.deepEqual(bodies(), [first.body, older.body, confirmed.body, recovered.body]);
  assert.deepEqual(recoveryAttempts, Array(3).fill(recoveryAttempts[0]));
});

async function openPaginatedCommentFixture(respond) {
  const user = { id: '11111111-1111-4111-8111-111111111111', displayName: 'An' };
  const postId = '22222222-2222-4222-8222-222222222222';
  const post = { id: postId, author: user, body: 'Post', createdAt: '2026-12-01T09:00:00Z', commentCount: 25, reactions: [] };
  const comment = (id, body, hour) => ({
    id, postId, author: user, body, createdAt: `2026-12-01T${hour}:00:00Z`, mine: true,
  });
  const first = comment('33333333-3333-4333-8333-333333333333', 'First visible', '10');
  const published = comment('44444444-4444-4444-8444-444444444444', 'Just published', '11');
  const postPath = `/api/social/v1/posts/${postId}`;
  const commentsPath = `${postPath}/comments`;
  const h = makeHarness({
    hash: '#lang-en',
    handler: (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      return respond(url, init, { post, first, published, postPath, commentsPath })
        ?? (url.startsWith('/api/social/v1/posts?') ? jsonRes(200, { items: [post] })
          : url === `${commentsPath}?limit=20` ? jsonRes(200, { items: [first], nextCursor: 'remaining' }) : null);
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = 'an@example.com';
  h.doc.getElementById('login-password').value = 'password';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();
  const card = h.doc.getElementById(`post-${postId}`);
  const commentsButton = card.querySelector('[data-action="comments"]');
  commentsButton.click();
  await flush();
  return {
    card, commentsButton,
    refresh: h.doc.getElementById('refresh-button'),
    input: h.doc.getElementById(`comment-input-${postId}`),
    send: card.querySelector('.comment-composer .button-primary'),
    published,
  };
}

test('retrying a send that never arrived counts its 201 creation even with only one page loaded', async () => {
  const attempts = [];
  const { card, commentsButton, input, send, published } = await openPaginatedCommentFixture(
    (url, init, { commentsPath, postPath, published: comment }) => {
      if (url === commentsPath && init.method === 'POST') {
        attempts.push(JSON.parse(init.body));
        if (attempts.length === 1) throw new TypeError('The request did not reach the server');
        return jsonRes(201, comment);
      }
      if (url === postPath) return jsonRes(503, null);
      return null;
    },
  );
  input.value = published.body;
  input.dispatchEvent({ type: 'input' });
  send.click();
  await flush();
  send.click();
  await flush();

  assert.equal(attempts.length, 2);
  assert.deepEqual(attempts[0], attempts[1]);
  assert.equal(commentsButton.textContent, '26 comments');
  assert.equal(card.querySelector('.comment-form-status').textContent, 'Comment posted.');
});

test('a comment deleted while the next page loads stays absent after the older response returns', async () => {
  let respondToPage;
  let olderPage;
  let respondToOldCount;
  let countReads = 0;
  const { card, commentsButton, input, send, published } = await openPaginatedCommentFixture(
    (url, init, { commentsPath, postPath, post, published: comment }) => {
      if (url === commentsPath && init.method === 'POST') return jsonRes(201, comment);
      if (url === `${commentsPath}?limit=20&cursor=remaining`) {
        olderPage = { items: [comment], nextCursor: null };
        return new Promise((resolve) => { respondToPage = resolve; });
      }
      if (url === `/api/social/v1/comments/${comment.id}` && init.method === 'DELETE') {
        return new Response(null, { status: 204 });
      }
      if (url === postPath) {
        if (++countReads === 1) {
          return new Promise((resolve) => {
            respondToOldCount = () => resolve(jsonRes(200, { ...post, commentCount: 26 }));
          });
        }
        return jsonRes(200, post);
      }
      return null;
    },
  );
  input.value = published.body;
  input.dispatchEvent({ type: 'input' });
  send.click();
  await flush();
  card.querySelector('.comments-load-more').click();
  await flush();

  const bodies = () => card.querySelectorAll('.comment-body').map((item) => item.textContent);
  const local = card.querySelectorAll('.comment-body').find((item) => item.textContent === published.body);
  local.closest('.comment-card').querySelector('[data-action="delete-comment"]').click();
  assert.equal(card.ownerDocument.getElementById('confirm-dialog').open, true);
  card.ownerDocument.getElementById('confirm-dialog-ok').click();
  await flush();
  assert.deepEqual(bodies(), ['First visible']);
  assert.equal(commentsButton.textContent, '25 comments');

  respondToPage(jsonRes(200, olderPage));
  await flush();
  assert.deepEqual(bodies(), ['First visible']);
  respondToOldCount();
  await flush();
  assert.equal(commentsButton.textContent, '25 comments');
});

test('replayed acknowledgement reconciles its count without accepting an older Feed snapshot', async () => {
  let feedReads = 0;
  let respondToOldFeed;
  const { card, commentsButton, refresh, input, send, published } = await openPaginatedCommentFixture(
    (url, init, { commentsPath, postPath, post, published: comment }) => {
      if (url.startsWith('/api/social/v1/posts?')) {
        if (++feedReads === 2) {
          return new Promise((resolve) => {
            respondToOldFeed = () => resolve(jsonRes(200, { items: [post] }));
          });
        }
        if (feedReads === 3) return jsonRes(200, { items: [{ ...post, commentCount: 27 }] });
      }
      if (url === commentsPath && init.method === 'POST') return jsonRes(200, comment);
      if (url === postPath) return jsonRes(200, { ...post, commentCount: 26 });
      return null;
    },
  );
  refresh.click();
  await flush();
  input.value = published.body;
  input.dispatchEvent({ type: 'input' });
  send.click();
  await flush();
  assert.equal(commentsButton.textContent, '26 comments');
  assert.equal(card.querySelector('.comment-form-status').textContent, 'Comment posted.');

  respondToOldFeed();
  await flush();
  assert.equal(commentsButton.textContent, '26 comments');
  refresh.click();
  await flush();
  assert.equal(commentsButton.textContent, '27 comments');
});

test('slow restore shows sign-in without a second POST, keeps input after 204', async () => {
  const pending = Promise.withResolvers();
  const h = makeHarness({ handler: (url) => url.endsWith('/session/restore') ? pending.promise : null });
  const byId = (id) => h.doc.getElementById(id);
  try {
    await flush();
    assert.equal(byId('signed-out-panel').hidden, true);
    await new Promise((resolve) => setTimeout(resolve, 1350));
    assert.equal(byId('signed-out-panel').hidden, false);
    assert.equal(byId('workspace').hidden, true);
    assert.equal(byId('login-status').dataset.statusKey, 'restoringSession');
    byId('login-identifier').value = 'waiting@example.test';
  } finally {
    pending.resolve(new Response(null, { status: 204 }));
    await h.ready;
  }
  assert.equal(byId('login-identifier').value, 'waiting@example.test');
  assert.equal(byId('login-status').textContent, '');
  assert.equal(h.requests.filter((r) => r.url.endsWith('/session/restore')).length, 1);
});

test('foreground config refresh shares the pending restore and accepts the late session once', async () => {
  const pending = Promise.withResolvers();
  const user = { id: '11111111-1111-1111-1111-111111111111', displayName: 'Mai Anh' };
  const h = makeHarness({ handler: (url) => {
    if (url.endsWith('/session/restore')) return pending.promise;
    if (url.includes('/posts?')) return jsonRes(200, { items: [], nextCursor: null });
    return null;
  } });
  await flush();
  h.windowStub.dispatchEvent(Object.assign(new Event('pageshow'), { persisted: true }));
  await flush();
  pending.resolve(jsonRes(200, { user, accessToken: 'fixture', refreshToken: 'fixture-refresh', accessTokenExpiresIn: 900 }));
  await h.ready;
  await flush();
  assert.equal(h.doc.getElementById('workspace').hidden, false);
  assert.equal(h.doc.getElementById('session-user').textContent, 'Mai Anh');
  assert.equal(h.requests.filter((r) => r.url.endsWith('/session/restore')).length, 1);
  assert.equal(h.requests.filter((r) => r.url.includes('/posts?')).length, 1);
});

test('concurrent resume events share one Azure config read and honor disabled Social during restore', async () => {
  const pending = Promise.withResolvers();
  const disabled = Promise.withResolvers();
  const h = makeHarness({ handler: (url, init, requests) => {
    if (url.endsWith('/session/restore')) return pending.promise;
    if (url.endsWith('/config') && requests.length > 1) return disabled.promise;
    return null;
  } });
  await flush();
  h.windowStub.dispatchEvent(Object.assign(new Event('pageshow'), { persisted: true }));
  h.doc.dispatchEvent({ type: 'visibilitychange' });
  disabled.resolve(jsonRes(200, { webEnabled: false, videoUploadsEnabled: false }));
  await flush();
  pending.resolve(jsonRes(200, {
    user: { id: '11111111-1111-1111-1111-111111111111', displayName: 'Mai Anh' },
    accessToken: 'access', refreshToken: 'refresh', accessTokenExpiresIn: 900,
  }));
  await h.ready;
  assert.equal(h.doc.getElementById('workspace').hidden, true);
  assert.equal(h.doc.getElementById('signed-out-panel').hidden, true);
  assert.equal(h.doc.getElementById('unavailable-panel').hidden, false);
  assert.equal(h.requests.filter((r) => r.url.includes('/posts?')).length, 0);
  assert.equal(h.requests.filter((r) => r.url.endsWith('/config')).length, 2);
  assert.equal(h.doc.getElementById('unavailable-body').dataset.statusKey, 'socialDisabled');
});

for (const method of ['Google', 'password']) {
  test(`manual ${method} sign-in takes precedence over an outstanding startup restore`, async () => {
    const restore = Promise.withResolvers();
    const config = Promise.withResolvers();
    const manual = Promise.withResolvers();
    const flags = { webEnabled: true, videoUploadsEnabled: true, googleWebClientId: 'local-test' };
    const h = makeHarness({ config: flags, handler: (url, init, requests) => {
      if (url.endsWith('/config') && requests.length > 1) return config.promise;
      if (url.endsWith('/session/restore')) return restore.promise;
      if (url.endsWith('/session/google/nonce') || url.endsWith('/session/login')) return manual.promise;
      return null;
    } });
    const old = jsonRes(200, {
      user: { id: '11111111-1111-1111-1111-111111111111', displayName: 'Previous' },
      accessToken: 'access-old', refreshToken: 'refresh-old', accessTokenExpiresIn: 900,
    });
    const el = (id) => h.doc.getElementById(id);
    try {
      await new Promise((resolve) => setTimeout(resolve, 1400));
      assert.equal(el('signed-out-panel').hidden, false);
      if (method === 'Google') {
        el('login-google-btn').click();
        await flush();
        restore.resolve(old);
      } else {
        h.windowStub.dispatchEvent(Object.assign(new Event('pageshow'), { persisted: true }));
        restore.resolve(old);
        await h.ready;
        el('login-identifier').value = 'new@example.test';
        el('login-password').value = 'test-password';
        el('login-form').dispatchEvent({ type: 'submit' });
        config.resolve(jsonRes(200, flags));
      }
      await flush();
      assert.ok(h.requests.some((r) => r.url.endsWith(method === 'Google' ? '/google/nonce' : '/session/login')));
      assert.equal(el('workspace').hidden, true);
      assert.equal(h.requests.filter((r) => r.url.includes('/posts?')).length, 0);
    } finally {
      restore.resolve(old);
      config.resolve(jsonRes(200, flags));
      manual.resolve(jsonRes(503, { error: { code: 'UNAVAILABLE' } }));
      await h.ready;
      await flush();
    }
  });
}

test('initSocialApp restores active session automatically when /session/restore returns 200', async () => {
  const userId = '11111111-1111-1111-1111-111111111111';
  const h = makeHarness({
    handler: async (url) => {
      if (url === '/api/social/v1/session/restore') {
        return jsonRes(200, {
          user: { id: userId, displayName: 'Minh Anh', avatarUrl: null },
          accessToken: 'restored-access',
          accessTokenExpiresIn: 900,
          refreshToken: 'restored-refresh',
        });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, { items: [], nextCursor: null });
      }
      if (url === '/api/social/v1/notes') {
        return jsonRes(200, { notesEnabled: false, selfNote: null, notes: [] });
      }
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, { id: userId, displayName: 'Minh Anh', email: 'minh.anh@example.com', emailVerified: true });
      }
      return null;
    },
  });
  await h.ready;
  await flush();

  assert.equal(h.doc.getElementById('workspace').hidden, false);
  assert.equal(h.doc.getElementById('signed-out-panel').hidden, true);
  assert.equal(h.doc.getElementById('app-link-banner').hidden, true);
  assert.equal(h.doc.getElementById('session-user').textContent, 'Minh Anh');
  const restoreReq = h.requests.find((r) => r.url === '/api/social/v1/session/restore');
  assert.ok(restoreReq);
  assert.equal(restoreReq.init.credentials, 'same-origin');
  assert.equal(restoreReq.init.headers['X-NexaChat-Social-Client'], 'web');
});

test('WD-8/WD-10: confirmAction closes on logout & guards uiEpoch; reaction picker Escape returns focus and outside click closes', async () => {
  const authorId = '11111111-1111-1111-1111-111111111111';
  const postId = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
  let deleteCalls = 0;
  const reactionRequests = [];
  const post = {
    id: postId,
    author: { id: authorId, displayName: 'An', avatarUrl: null },
    body: 'Focus check post',
    createdAt: '2026-12-01T10:00:00Z',
    commentCount: 0,
    reactions: [],
    mine: true,
  };
  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: { id: authorId, displayName: 'An' },
          accessToken: 'acc-1', accessTokenExpiresIn: 3600, refreshToken: 'ref-1',
        });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, { items: [post], nextCursor: null });
      }
      if (url === `/api/social/v1/posts/${postId}` && init.method === 'DELETE') {
        deleteCalls += 1;
        return jsonRes(204, null);
      }
      if (url.includes('/reactions/')) {
        const emoji = decodeURIComponent(url.split('/').pop());
        reactionRequests.push([init.method, emoji]);
        return jsonRes(200, { reactions: init.method === 'DELETE' ? [] : [{ emoji, count: 1, mine: true }] });
      }
      return null;
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = 'one@example.com';
  h.doc.getElementById('login-password').value = 'pass-one';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  const card = h.doc.getElementById(`post-${postId}`);
  const tray = () => card.querySelector('.reaction-picker-tray');

  const pointer = { pointerType: 'touch', pointerId: 2, button: 0, clientX: 20, clientY: 40 };
  const touch = (type, overrides) => card.dispatchEvent({ type, ...pointer, stopPropagation() {}, ...overrides });
  touch('pointerdown');
  touch('pointermove', { clientY: 60 });
  touch('pointerup');
  touch('click', { detail: 1 });
  await new Promise((resolve) => setTimeout(resolve, 500));
  assert.equal(tray(), null, 'a scroll gesture cancels the hold');
  touch('pointerdown');
  await new Promise((resolve) => setTimeout(resolve, 500));
  touch('pointerup');
  assert.equal(touch('click', { detail: 1 }), false, 'the hold suppresses the following click');
  assert.ok(tray() && !tray().hidden);
  assert.deepEqual(reactionRequests, [], 'releasing a hold must not also send a like');
  h.doc.dispatchEvent({ type: 'click', target: h.doc.getElementById('feed-list') });
  assert.equal(tray(), null);
  touch('pointerdown');
  touch('pointerup');
  assert.equal(touch('click', { detail: 1 }), true, 'a normal tap should still work');
  await flush();
  assert.deepEqual(reactionRequests, []);
  assert.equal(tray(), null);
  openReactions(card).querySelector('[data-emoji="👍"]').click();
  await flush();
  assert.equal(card.querySelector('.reaction-pill[data-emoji="👍"]').textContent, '👍 1');
  const undo = openReactions(card).querySelector('[data-emoji="👍"]');
  assert.equal(undo.getAttribute('aria-pressed'), 'true');
  undo.click();
  await flush();
  assert.deepEqual(reactionRequests, [['PUT', '👍'], ['DELETE', '👍']]);
  assert.equal(card.querySelector('.reaction-pill'), null);

  // Keyboard dismissal restores focus. Clicking outside also closes the tray.
  const keyboard = openReactions(card);
  assert.equal(h.doc.activeElement, keyboard.firstElementChild);
  keyboard.dispatchEvent({ type: 'keydown', key: 'ArrowRight' });
  assert.equal(h.doc.activeElement.dataset.emoji, '❤️');
  keyboard.dispatchEvent({ type: 'keydown', key: 'Escape' });
  assert.equal(tray(), null);
  assert.equal(h.doc.activeElement, card);
  openReactions(card);
  h.doc.dispatchEvent({ type: 'click', target: h.doc.getElementById('feed-list') });
  assert.equal(tray(), null);

  const thumbBtn = openReactions(card).querySelector('[data-emoji="👍"]');
  thumbBtn.click();
  await flush();
  assert.equal(thumbBtn.disabled, false);
  assert.equal(h.doc.activeElement, card);
  assert.equal(card.disabled, false);
  const before = reactionRequests.length;
  for (const end of ['pointercancel', 'outside', 'pointerup']) {
    touch('pointerdown');
    await new Promise((resolve) => setTimeout(resolve, 500));
    const heart = tray().querySelector('[data-emoji="❤️"]');
    h.doc.elementFromPoint = (x, y) => x === 80 && y === 10 ? heart : null;
    const target = { clientX: 80, clientY: 10 };
    touch('pointermove', target);
    assert.ok(heart.classList.contains('is-target'));
    if (end === 'outside') touch('pointerup', { clientX: 130, clientY: 90 });
    else touch(end, target);
    touch('click', { detail: 1 });
    await flush();
    assert.equal(tray(), null);
    assert.ok(!heart.classList.contains('is-target'));
    assert.deepEqual(reactionRequests.slice(before), end === 'pointerup' ? [['PUT', '❤️']] : []);
  }

  assert.equal(card.querySelector('.reaction-pill.active').textContent, '❤️ 1');
  const heart = openReactions(card).querySelector('[data-emoji="❤️"]');
  assert.equal(heart.getAttribute('aria-pressed'), 'true');
  heart.click();
  await flush();
  assert.deepEqual(reactionRequests.at(-1), ['DELETE', '❤️']);
  assert.equal(card.querySelector('.reaction-pill'), null);

  // WD-8: a pending delete confirm is superseded by the sign-out confirm;
  // delete stays aborted, cancelling sign-out keeps the session, and confirming
  // sign-out runs clearSocialState.
  const dlg = h.doc.getElementById('confirm-dialog');
  if (dlg) {
    const session = h.doc.getElementById('session-panel');
    card.querySelector('[data-action="delete"]').click();
    assert.equal(dlg.open, true);
    assert.equal(h.doc.getElementById('confirm-dialog-ok').textContent, 'Delete');
    h.doc.getElementById('logout-button').click();
    await flush();
    assert.equal(dlg.open, true);
    assert.equal(h.doc.getElementById('confirm-dialog-ok').textContent, 'Sign out');
    assert.equal(h.doc.getElementById('confirm-dialog-message').textContent, 'Sign out of your account in this browser?');
    assert.equal(h.doc.getElementById('confirm-dialog-cancel').textContent, 'Cancel');
    h.doc.getElementById('confirm-dialog-cancel').click();
    await flush();
    assert.equal(dlg.open, false);
    assert.equal(deleteCalls, 0);
    assert.equal(session.hidden, false, 'cancelling sign-out must leave the session intact');

    // A confirmed sign-out closes an open delete confirm and clears the session.
    card.querySelector('[data-action="delete"]').click();
    assert.equal(dlg.open, true);
    h.doc.getElementById('logout-button').click();
    await flush();
    assert.equal(dlg.open, true);
    h.doc.getElementById('confirm-dialog-ok').click();
    await flush();
    assert.equal(dlg.open, false);
    assert.equal(deleteCalls, 0);
    assert.equal(session.hidden, true, 'confirmed sign-out clears the session');
  }
});

test('Social UX overhaul supports media filters, post overflow menu, author bio, lightbox, and activity notifications', async () => {
  const authorId = '11111111-1111-1111-1111-111111111111';
  const otherId = '22222222-2222-2222-2222-222222222222';
  const postMineText = {
    id: 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa',
    author: { id: authorId, displayName: 'An Nguyen', avatarUrl: null },
    body: 'Text update only',
    image: null,
    video: null,
    createdAt: '2026-12-10T10:00:00Z',
    commentCount: 0,
    reactions: [],
    mine: true,
  };
  const postOtherImg = {
    id: 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb',
    author: { id: otherId, displayName: 'Binh Tran', avatarUrl: null },
    body: 'Photo post',
    image: { url: '/api/v1/feed/images/55555555-5555-5555-5555-555555555555', width: 600, height: 400, mimeType: 'image/png' },
    video: null,
    createdAt: '2026-12-10T09:00:00Z',
    commentCount: 0,
    reactions: [],
    mine: false,
  };
  const postOtherVid = {
    id: 'cccccccc-cccc-cccc-cccc-cccccccccccc',
    author: { id: otherId, displayName: 'Binh Tran', avatarUrl: null },
    body: 'Video clip',
    image: null,
    video: { url: '/api/social/v1/videos/66666666-6666-6666-6666-666666666666', mimeType: 'video/mp4', durationMs: 8000 },
    createdAt: '2026-12-10T08:00:00Z',
    commentCount: 0,
    reactions: [],
    mine: false,
  };
  let markedAllRead = 0;

  const h = makeHarness({
    handler: async (url, init) => {
      if (url === '/api/social/v1/config') {
        return jsonRes(200, { webEnabled: true, videoUploadsEnabled: true, announcement: null });
      }
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          accessToken: 'tok',
          refreshToken: 'ref',
          accessTokenExpiresIn: 3600,
          user: { id: authorId, displayName: 'An Nguyen' },
        });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, { items: [postMineText, postOtherImg, postOtherVid], nextCursor: null });
      }
      if (url === `/api/social/v1/posts/${postMineText.id}`) {
        return jsonRes(200, postMineText);
      }
      if (url === `/api/social/v1/authors/${otherId}`) {
        return jsonRes(200, {
          userId: otherId,
          displayName: 'Binh Tran',
          avatarUrl: null,
          bio: 'Photographer & runner',
          postCount: 2,
        });
      }
      if (url === '/api/social/v1/activity/unread-count') {
        return jsonRes(200, { count: 2 });
      }
      if (url.startsWith('/api/social/v1/activity?')) {
        return jsonRes(200, {
          items: [{
            id: 'dddddddd-dddd-dddd-dddd-dddddddddddd',
            kind: 'POST_COMMENT',
            actorId: otherId,
            actorName: 'Binh Tran',
            targetId: postMineText.id,
            snippet: 'Looks sharp!',
            read: false,
            createdAt: '2026-12-10T10:05:00Z',
          }],
          nextCursor: null,
          unreadCount: 2,
        });
      }
      if (url === '/api/social/v1/activity/read' && init.method === 'POST') {
        markedAllRead += 1;
        return jsonRes(200, { count: 0 });
      }
      return null;
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = 'one@example.com';
  h.doc.getElementById('login-password').value = 'pass-one';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  // Activity bell shows unread badge & marks read cleanly
  const activityDisclosure = h.doc.getElementById('activity-disclosure');
  assert.equal(activityDisclosure.hidden, false);
  assert.equal(h.doc.getElementById('activity-unread-badge').textContent, '2');
  activityDisclosure.open = true;
  activityDisclosure.dispatchEvent({ type: 'toggle' });
  await flush();
  assert.equal(h.doc.getElementById('activity-list').children.length, 1);
  h.doc.getElementById('activity-mark-read').click();
  await flush();
  assert.equal(markedAllRead, 1);
  assert.equal(h.doc.getElementById('activity-unread-badge').hidden, true);

  // Feed media filter pills work without wiping loaded posts
  const feedList = h.doc.getElementById('feed-list');
  assert.equal(feedList.children.length, 3);
  h.doc.getElementById('feed-filter-photos').click();
  assert.equal(feedList.children.length, 1);
  assert.equal(feedList.children[0].dataset.postId, postOtherImg.id);
  h.doc.getElementById('feed-filter-videos').click();
  assert.equal(feedList.children.length, 1);
  assert.equal(feedList.children[0].dataset.postId, postOtherVid.id);
  assert.equal(feedList.children[0].querySelector('.video-poster-badge').textContent, 'Video · MP4');
  h.doc.getElementById('feed-filter-mine').click();
  assert.equal(feedList.children.length, 1);
  assert.equal(feedList.children[0].dataset.postId, postMineText.id);
  await flush();
  assert.ok(h.requests.some(({ url }) => url.includes(`authorId=${authorId}`)));
  const owner = feedList.children[0];
  assert.equal(owner.querySelector('.post-more-trigger').hidden, true);
  const remove = owner.querySelector('.post-owner-actions [data-action="delete"]');
  remove.click();
  assert.equal(h.doc.getElementById('confirm-dialog').open, true);
  h.doc.getElementById('confirm-dialog-cancel').click();
  await flush();
  assert.equal(h.doc.activeElement, remove);
  assert.ok(!h.requests.some(({ init }) => init.method === 'DELETE'));
  owner.querySelector('.post-owner-actions [data-action="edit"]').click();
  assert.ok(owner.querySelector('.post-body-wrap textarea'));
  owner.querySelector('.post-body-wrap [data-edit-action="cancel"]').click();
  h.doc.getElementById('feed-filter-all').click();
  assert.equal(feedList.children.length, 3);

  // Focused post bypasses active media filter (photos filter still includes focused text post)
  h.doc.getElementById('feed-filter-photos').click();
  assert.equal(feedList.children.length, 1);
  h.doc.getElementById('activity-list').children[0].click();
  await flush();
  assert.ok([...feedList.children].some((n) => n.dataset.postId === postMineText.id));
  h.doc.getElementById('author-filter-clear').click();
  await flush();
  h.doc.getElementById('feed-filter-all').click();
  assert.equal(feedList.children.length, 3);

  // Overflow menu toggles on trigger click & closes on Escape
  const mineCard = h.doc.getElementById(`post-${postMineText.id}`);
  const moreBtn = mineCard.querySelector('.post-more-trigger');
  const moreDropdown = mineCard.querySelector('.post-more-dropdown');
  assert.equal(moreDropdown.hidden, true);
  moreBtn.click();
  assert.equal(moreDropdown.hidden, false);
  moreDropdown.dispatchEvent({ type: 'keydown', key: 'Escape', preventDefault() {} });
  assert.equal(moreDropdown.hidden, true);

  // Author bio populates in author dialog
  const otherCard = h.doc.getElementById(`post-${postOtherImg.id}`);
  otherCard.querySelector('.author-trigger').click();
  await flush();
  assert.equal(h.doc.getElementById('author-dialog-bio').textContent, 'Photographer & runner');
  assert.equal(h.doc.getElementById('author-dialog-bio').hidden, false);
});

test('UX-02/UX-08/UX-09/UX-10: focusable post-image trigger, overflow confirm focus return, video gate & EN aria-labels', async () => {
  const me = { id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', displayName: 'Tester', role: 'USER' };
  const myImgPost = {
    id: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb',
    body: 'Photo post',
    author: { id: me.id, displayName: me.displayName, avatarUrl: null },
    image: { url: '/api/v1/feed/images/cccccccc-cccc-4ccc-8ccc-cccccccccccc', mimeType: 'image/png', width: 100, height: 100 },
    video: null,
    reactions: [],
    commentCount: 0,
    mine: true,
    createdAt: '2026-12-10T10:00:00Z',
  };
  const h = makeHarness({
    config: { webEnabled: true, videoUploadsEnabled: false, announcement: null },
    async handler(url) {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: me, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref',
        });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, { items: [myImgPost], nextCursor: null });
      }
      if (url === '/api/social/v1/images/cccccccc-cccc-4ccc-8ccc-cccccccccccc'
          || url === '/api/social/v1/images/cccccccc-cccc-4ccc-8ccc-cccccccccccc?w=640'
          || url === '/api/v1/feed/images/cccccccc-cccc-4ccc-8ccc-cccccccccccc') {
        return new Response('pngbytes', { status: 200, headers: { 'Content-Type': 'image/png' } });
      }
      if (url === '/api/social/v1/activity/unread-count') {
        return jsonRes(200, { count: 0 });
      }
      if (url.startsWith('/api/social/v1/notes') || url.startsWith('/api/social/v1/chat/')
          || url.startsWith('/api/social/v1/activity')) {
        return jsonRes(200, { items: [], unreadCount: 0, nextCursor: null });
      }
      return null;
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = 't@example.com';
  h.doc.getElementById('login-password').value = 'secret123';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  // UX-09: disabled video gate hides quick-video and keeps .media-picker-pill image-only
  const quickVid = h.doc.getElementById('composer-quick-video');
  assert.equal(quickVid.hidden, true);
  assert.equal(quickVid.disabled, true);
  h.doc.getElementById('composer-details').querySelector('.media-picker-pill').click();
  assert.equal(h.doc.getElementById('post-media').getAttribute('accept'), 'image/jpeg,image/png,image/webp');

  // UX-02: post-image is wrapped inside focusable button.post-image-trigger
  const card = h.doc.getElementById(`post-${myImgPost.id}`);
  const imgBtn = card.querySelector('button.post-image-trigger');
  assert.ok(imgBtn);
  assert.ok(imgBtn.querySelector('img.post-image'));
  assert.equal(imgBtn.getAttribute('aria-label'), 'Phóng to ảnh');
  assert.equal(imgBtn.querySelector('img.post-image').alt, 'Ảnh của bài viết');

  // UX-08: cancelling Delete from overflow menu restores focus to .post-more-trigger
  const moreTrigger = card.querySelector('.post-more-trigger');
  const deleteBtn = card.querySelector('[data-action="delete"]');
  moreTrigger.click();
  deleteBtn.focus();
  deleteBtn.click();
  await flush();
  assert.equal(h.doc.getElementById('confirm-dialog').open, true);
  h.doc.getElementById('confirm-dialog-cancel').click();
  await flush();
  assert.equal(h.doc.activeElement, moreTrigger);

  // UX-10: switching to EN updates chrome aria-labels
  h.doc.getElementById('lang-en-button').click();
  await flush();
  assert.equal(h.doc.getElementById('activity-trigger').getAttribute('aria-label'), 'Notifications');
  assert.equal(h.doc.getElementById('logout-button').getAttribute('aria-label'), 'Sign out');
  assert.equal(h.doc.getElementById('feed-media-filters').getAttribute('aria-label'), 'Filter posts');
  assert.equal(h.doc.getElementById('media-lightbox').getAttribute('aria-label'), 'Full-size photo view');
  assert.equal(h.doc.getElementById('media-lightbox-close').getAttribute('aria-label'), 'Close');
  // UI-14: loaded media triggers and static landmarks never keep stale Vietnamese labels.
  const enImgBtn = card.querySelector('button.post-image-trigger');
  assert.equal(enImgBtn.getAttribute('aria-label'), 'View photo');
  assert.equal(enImgBtn.querySelector('img.post-image').alt, 'Post image');
  assert.equal(h.doc.getElementById('header-nav-tabs').getAttribute('aria-label'), 'Main navigation');
  assert.equal(h.doc.querySelector('.header-actions').getAttribute('aria-label'), 'Settings');
  assert.equal(h.doc.getElementById('messenger-workspace').getAttribute('aria-label'), 'Chats');
  assert.equal(h.doc.getElementById('chat-inbox-pane').getAttribute('aria-label'), 'Conversations');
  h.doc.getElementById('lang-vi-button').click();
  await flush();
  assert.equal(card.querySelector('button.post-image-trigger').getAttribute('aria-label'), 'Phóng to ảnh');
  assert.equal(card.querySelector('button.post-image-trigger img.post-image').alt, 'Ảnh của bài viết');
  assert.equal(h.doc.getElementById('header-nav-tabs').getAttribute('aria-label'), 'Điều hướng chính');
  assert.equal(h.doc.getElementById('messenger-workspace').getAttribute('aria-label'), 'Tin nhắn');
  h.doc.getElementById('lang-en-button').click();
  await flush();
  assert.equal(card.querySelector('button.post-image-trigger').getAttribute('aria-label'), 'View photo');
});

test('W-H1: a concurrent sign-in as another account clears the previous session state', async () => {
  const userA = { id: '11111111-1111-1111-1111-111111111111', displayName: 'User A' };
  const userB = { id: '22222222-2222-2222-2222-222222222222', displayName: 'User B' };
  const imgPost = {
    id: 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa',
    author: { id: userA.id, displayName: 'User A', avatarUrl: null },
    body: 'Photo post', image: { url: '/api/v1/feed/images/33333333-3333-3333-3333-333333333333', width: 600, height: 400 }, video: null,
    createdAt: '2026-12-10T10:00:00Z', commentCount: 0, reactions: [], mine: true,
  };
  const textPostB = {
    id: 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb',
    author: { id: userB.id, displayName: 'User B', avatarUrl: null },
    body: 'Text only post', image: null, video: null,
    createdAt: '2026-12-10T11:00:00Z', commentCount: 0, reactions: [], mine: true,
  };
  let loginCount = 0;
  const h = makeHarness({
    handler: async (url) => {
      if (url === '/api/social/v1/session/login') {
        loginCount += 1;
        return jsonRes(200, {
          user: loginCount === 1 ? userA : userB,
          accessToken: `acc-${loginCount}`, accessTokenExpiresIn: 3600, refreshToken: `ref-${loginCount}`,
        });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, { items: loginCount === 1 ? [imgPost] : [textPostB], nextCursor: null });
      }
      if (url.startsWith('/api/social/v1/images/') || url.startsWith('/api/v1/feed/images/')) {
        return new Response('pngbytes', { status: 200, headers: { 'Content-Type': 'image/png' } });
      }
      if (url.startsWith('/api/social/v1/activity') || url.startsWith('/api/social/v1/notes') || url.startsWith('/api/social/v1/chat/')) {
        return jsonRes(200, { items: [], unreadCount: 0, nextCursor: null });
      }
      return null;
    },
  });
  await h.ready;
  const feedList = h.doc.getElementById('feed-list');
  const signInAs = async (name) => {
    h.doc.getElementById('login-identifier').value = `${name}@example.com`;
    h.doc.getElementById('login-password').value = 'pass-123';
    h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
    await flush();
  };

  await signInAs('a');
  assert.equal(feedList.children.length, 1);
  h.doc.getElementById('feed-filter-photos').click();
  assert.equal(h.doc.getElementById('feed-filter-photos').classList.contains('is-active'), true);
  assert.equal(feedList.children.length, 1);

  await signInAs('b');
  assert.equal(h.doc.getElementById('session-user').textContent, 'User B');
  // The previous account's 'photos' filter must not leak into the new session.
  assert.equal(h.doc.getElementById('feed-filter-all').classList.contains('is-active'), true);
  assert.equal(h.doc.getElementById('feed-filter-photos').classList.contains('is-active'), false);
  assert.equal(feedList.children.length, 1);
  assert.equal(feedList.children[0].dataset.postId, textPostB.id);
});

test('W-H2: a Google popup callback window aborts config bootstrap and session restore', async () => {
  const posted = [];
  const h = makeHarness({
    hash: '#id_token=popup-id-token&state=web-state-1',
    opener: { postMessage: (message, origin) => posted.push({ message, origin }) },
  });
  await h.ready;
  await flush();
  assert.equal(posted.length, 1);
  assert.equal(posted[0].message.type, 'nexachat-google-oidc');
  assert.equal(posted[0].message.idToken, 'popup-id-token');
  assert.equal(
    h.requests.filter((r) => r.url === '/api/social/v1/config' || r.url === '/api/social/v1/session/restore').length,
    0,
    'popup callback window must not race its own session restore',
  );
});

test('W-M3: a #main skip-to-content hash does not kick the user out of Messages', async () => {
  const me = { id: '11111111-1111-1111-1111-111111111111', displayName: 'Me' };
  const h = makeHarness({
    handler: async (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: me, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, { items: [], nextCursor: null });
      }
      if (url.startsWith('/api/social/v1/activity') || url.startsWith('/api/social/v1/notes') || url.startsWith('/api/social/v1/chat/')) {
        return jsonRes(200, { items: [], unreadCount: 0, nextCursor: null });
      }
      return null;
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = 'me@example.com';
  h.doc.getElementById('login-password').value = 'pass-123';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  h.doc.getElementById('nav-tab-chat').click();
  await flush();
  const workspace = h.doc.getElementById('messenger-workspace');
  assert.equal(workspace.hidden, false);

  h.windowStub.location.hash = '#main';
  h.windowStub.dispatchEvent(new Event('hashchange'));
  await flush();
  assert.equal(workspace.hidden, false, '#main skip link must keep the Messages view active');

  // Control: any other non-chat hash still returns to the Feed.
  h.windowStub.location.hash = '#feed';
  h.windowStub.dispatchEvent(new Event('hashchange'));
  await flush();
  assert.equal(workspace.hidden, true);
});

test('W-L1: a pending 150ms image-lightbox timer is cancelled by sign-out', async () => {
  const me = { id: '11111111-1111-1111-1111-111111111111', displayName: 'Me' };
  const imgPost = {
    id: 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb',
    author: { id: me.id, displayName: 'Me', avatarUrl: null },
    body: 'Photo post',
    image: { url: '/api/v1/feed/images/cccccccc-cccc-4ccc-8ccc-cccccccccccc', mimeType: 'image/png', width: 100, height: 100 },
    video: null,
    reactions: [], commentCount: 0, mine: true, createdAt: '2026-12-10T10:00:00Z',
  };
  const h = makeHarness({
    handler: async (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: me, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url === '/api/social/v1/session/logout') {
        return new Response(null, { status: 204 });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, { items: [imgPost], nextCursor: null });
      }
      if (url === '/api/social/v1/images/cccccccc-cccc-4ccc-8ccc-cccccccccccc'
          || url === '/api/social/v1/images/cccccccc-cccc-4ccc-8ccc-cccccccccccc?w=640'
          || url === '/api/v1/feed/images/cccccccc-cccc-4ccc-8ccc-cccccccccccc') {
        return new Response('pngbytes', { status: 200, headers: { 'Content-Type': 'image/png' } });
      }
      if (url.startsWith('/api/social/v1/activity') || url.startsWith('/api/social/v1/notes') || url.startsWith('/api/social/v1/chat/')) {
        return jsonRes(200, { items: [], unreadCount: 0, nextCursor: null });
      }
      return null;
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = 'me@example.com';
  h.doc.getElementById('login-password').value = 'pass-123';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  const imgBtn = h.doc.getElementById(`post-${imgPost.id}`).querySelector('button.post-image-trigger');
  assert.ok(imgBtn);
  imgBtn.click(); // starts the 150ms lightbox timer
  h.doc.getElementById('logout-button').click();
  assert.equal(h.doc.getElementById('confirm-dialog').open, true);
  h.doc.getElementById('confirm-dialog-ok').click(); // clearSocialState must cancel it
  await flush();
  await new Promise((resolve) => setTimeout(resolve, 250));
  const lightbox = h.doc.getElementById('media-lightbox');
  assert.equal(lightbox.hasAttribute('open'), false, 'stale lightbox timer must not open the lightbox after sign-out');
  assert.equal(lightbox.open, false);
});

test('new posts default to everyone and a restricted failure cannot fall back to public', async () => {
  const user = { id: '11111111-1111-1111-1111-111111111111', displayName: 'Me' };
  const writes = [];
  const h = makeHarness({
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url.startsWith('/api/social/v1/posts') && init?.method === 'POST') {
        writes.push({ url, ...JSON.parse(init.body) });
        if (writes.length === 1) return jsonRes(404, {});
        return jsonRes(201, {
          id: 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa', author: user, body: 'draft',
          createdAt: '2026-12-10T12:00:00Z', reactions: [], commentCount: 0, mine: true,
        });
      }
      if (url.startsWith('/api/social/v1/')) return jsonRes(200, { items: [], unreadCount: 0, nextCursor: null });
      return null;
    },
  });
  await h.ready;
  const byId = id => h.doc.getElementById(id);
  byId('login-identifier').value = 'me@example.com';
  byId('login-password').value = 'fixture';
  byId('login-form').dispatchEvent({ type: 'submit' });
  await flush();
  const audience = byId('post-audience');
  assert.equal(audience.closest('.post-audience').hidden, false);
  assert.equal(audience.value, 'EVERYONE');
  byId('post-body').value = 'draft';
  audience.value = 'FRIENDS';
  byId('post-submit').click();
  await flush();
  assert.equal(writes.length, 1);
  assert.equal(writes[0].url, '/api/social/v1/posts/restricted');
  assert.equal(writes[0].audience, 'FRIENDS');
  assert.equal(audience.value, 'FRIENDS');
  audience.value = 'ONLY_ME';
  byId('post-submit').click();
  await flush();
  assert.equal(writes[1].audience, 'ONLY_ME');
  assert.notEqual(writes[0].clientPostId, writes[1].clientPostId);
  assert.equal(audience.value, 'EVERYONE');
});

test('W-L4: publishing under an active media filter reports postPublishedFiltered and keeps the post out of the filtered view', async () => {
  const me = { id: '11111111-1111-1111-1111-111111111111', displayName: 'Me' };
  const imgPost = {
    id: 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa',
    author: { id: me.id, displayName: 'Me', avatarUrl: null },
    body: 'Photo post',
    image: { url: '/api/v1/feed/images/33333333-3333-3333-3333-333333333333', mimeType: 'image/png', width: 600, height: 400 },
    video: null,
    reactions: [], commentCount: 0, mine: true, createdAt: '2026-12-10T10:00:00Z',
  };
  const h = makeHarness({
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: me, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, { items: [imgPost], nextCursor: null });
      }
      if (url === '/api/social/v1/posts' && init?.method === 'POST') {
        return jsonRes(201, {
          id: 'dddddddd-dddd-dddd-dddd-dddddddddddd',
          author: { id: me.id, displayName: 'Me' },
          body: 'Text only new post',
          image: null, video: null,
          createdAt: '2026-12-10T12:00:00Z', reactions: [], commentCount: 0, mine: true,
        });
      }
      if (url.startsWith('/api/social/v1/activity') || url.startsWith('/api/social/v1/notes') || url.startsWith('/api/social/v1/chat/')) {
        return jsonRes(200, { items: [], unreadCount: 0, nextCursor: null });
      }
      return null;
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = 'me@example.com';
  h.doc.getElementById('login-password').value = 'pass-123';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  const feedList = h.doc.getElementById('feed-list');
  h.doc.getElementById('feed-filter-photos').click();
  assert.equal(feedList.children.length, 1);
  assert.equal(feedList.children[0].dataset.postId, imgPost.id);

  h.doc.getElementById('post-body').value = 'Text only new post';
  h.doc.getElementById('post-submit').click();
  await flush();
  assert.equal(h.doc.getElementById('composer-status').dataset.statusKey, 'postPublishedFiltered');
  assert.equal(feedList.children.length, 1, 'filtered-out post stays hidden under the photos filter');
  assert.equal(feedList.children[0].dataset.postId, imgPost.id);

  // Switching back to the All filter must reveal the newly published post without reloading.
  h.doc.getElementById('feed-filter-all').click();
  assert.equal(feedList.children.length, 2);
  assert.equal(feedList.children[0].dataset.postId, 'dddddddd-dddd-dddd-dddd-dddddddddddd');
  assert.equal(feedList.children[1].dataset.postId, imgPost.id);
});

test('W4-4 & W4-5: empty feed shows noFilteredResults when hidden by media filter, ignores paused shorts, and toggleReaction updates refreshed post', async () => {
  const me = { id: '11111111-1111-1111-1111-111111111111', displayName: 'Me' };
  let feedCall = 0;
  let releaseReaction;
  let delayFeed = false;
  let finishFeed;
  const mutations = [];
  const freshPost = {
    id: 'eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee',
    author: { id: me.id, displayName: 'Me', avatarUrl: null },
    body: 'Refreshed body',
    image: { url: '/api/v1/feed/images/e1111111-1111-4111-8111-111111111111', mimeType: 'image/png' },
    video: null,
    reactions: [{ emoji: '👍', count: 0, mine: false }],
    commentCount: 0, mine: true, createdAt: '2026-12-10T11:00:00Z',
  };
  const h = makeHarness({
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: me, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        feedCall += 1;
        if (delayFeed) await new Promise(resolve => { finishFeed = resolve; });
        return jsonRes(200, { items: feedCall === 1 ? [] : [freshPost], nextCursor: null });
      }
      if (url === '/api/social/v1/posts' && init?.method === 'POST') {
        return jsonRes(201, { ...freshPost, image: null, id: 'ffffffff-ffff-ffff-ffff-ffffffffffff', body: 'New text while empty' });
      }
      if (url.includes('/images/')) {
        return new Response('pngbytes', { headers: { 'Content-Type': 'image/png' } });
      }
      if (url.includes('/reactions/')) {
        const emoji = decodeURIComponent(url.split('/').pop());
        mutations.push([init.method, emoji]);
        return new Promise((resolve) => {
          releaseReaction = () => resolve(jsonRes(200, { reactions: [{ emoji, count: 1, mine: true }] }));
        });
      }
      if (url.startsWith('/api/social/v1/activity') || url.startsWith('/api/social/v1/notes') || url.startsWith('/api/social/v1/chat/')) {
        return jsonRes(200, { items: [], unreadCount: 0, nextCursor: null });
      }
      return null;
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = 'me@example.com';
  h.doc.getElementById('login-password').value = 'pass-123';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  h.doc.getElementById('feed-filter-photos').click();
  h.doc.getElementById('post-body').value = 'New text while empty';
  h.doc.getElementById('post-submit').click();
  await flush();
  assert.equal(h.doc.getElementById('feed-status').dataset.statusKey, 'noFilteredResults');

  // Switch to All and refresh feed while a reaction is in flight -> refreshed post receives updated reactions.
  h.doc.getElementById('feed-filter-all').click();
  h.doc.getElementById('refresh-button').click();
  await flush();
  const card = h.doc.getElementById('feed-list').children[0];
  assert.equal(card.dataset.postId, freshPost.id);
  assert.equal(card.querySelector('.reaction-pill'), null);
  openReactions(card).querySelector('[data-emoji="👍"]').click();
  h.doc.getElementById('refresh-button').click();
  await flush();
  const refreshed = h.doc.getElementById('feed-list').children[0];
  refreshed.dispatchEvent({ type: 'keydown', key: 'ArrowDown' });
  assert.ok(!refreshed.querySelector('.reaction-picker-tray'), 'pending write survives a feed refresh');
  refreshed.querySelector('.post-image-trigger').dispatchEvent({ type: 'dblclick' });
  await flush();
  assert.deepEqual(mutations, [['PUT', '👍']], 'double-tap cannot race the outstanding picker request');
  releaseReaction();
  await flush();
  const refreshedCard = h.doc.getElementById('feed-list').children[0];
  assert.equal(refreshedCard.querySelector('.reaction-pill.active').textContent, '👍 1');
  const stale = openReactions(refreshedCard).querySelector('[data-emoji="👍"]');
  assert.equal(stale.getAttribute('aria-pressed'), 'true');
  refreshedCard.querySelector('.post-image-trigger').dispatchEvent({ type: 'dblclick' });
  assert.equal(refreshedCard.querySelector('.reaction-picker-tray'), null);
  stale.click();
  await flush();
  assert.deepEqual(mutations, [['PUT', '👍'], ['PUT', '❤️']]);

  // Now reverse completion order. A delayed feed read cannot overwrite an acknowledged choice.
  delayFeed = true;
  h.doc.getElementById('refresh-button').click();
  await flush();
  releaseReaction();
  await flush();
  assert.equal(refreshedCard.querySelector('.reaction-pill.active').textContent, '❤️ 1');
  const choice = openReactions(refreshedCard).querySelector('[data-emoji="❤️"]');
  assert.equal(choice.getAttribute('aria-pressed'), 'true');
  finishFeed();
  await flush();
  assert.ok(!refreshedCard.querySelector('.reaction-picker-tray'));
  assert.equal(refreshedCard.querySelector('.reaction-pill.active').textContent, '❤️ 1');
  openReactions(refreshedCard);
  stale.click();
  await flush();
  assert.equal(mutations.length, 2, 'a detached option cannot act on a later picker');
});

test('older Desktop clients show the localized official-website update notice, snooze per version and reopen for newer releases', async () => {
  const opened = [];
  const desktop = {
    appVersion: '1.2.70',
    openExternal: async (url) => { opened.push(url); },
  };
  const config = {
    webEnabled: true,
    videoUploadsEnabled: true,
    shortVideosVisible: true,
    announcement: null,
    appUpdate: { latestVersionCode: 1002071, latestVersionName: '1.2.71' },
  };
  const h = makeHarness({ config, desktop });
  await h.ready;

  const banner = h.doc.getElementById('update-banner');
  const action = h.doc.getElementById('update-banner-action');
  const later = h.doc.getElementById('update-banner-later');
  assert.equal(banner.hidden, false);
  assert.equal(banner.getAttribute('role'), 'status');
  assert.equal(h.doc.getElementById('update-banner-title').textContent, 'Đã có phiên bản NexaChat mới');
  assert.equal(
    h.doc.getElementById('update-banner-body').textContent,
    'Phiên bản 1.2.71 đã có trên trang web chính thức. Bản bạn đang dùng: 1.2.70.',
  );
  assert.equal(action.textContent, 'Cập nhật trên trang web chính thức');
  assert.equal(action.href, 'https://nexachat.io.vn/download.html#lang-vi');
  assert.equal(action.getAttribute('target'), '_blank');
  assert.equal(action.getAttribute('rel'), 'noopener');
  action.click();
  await flush();
  assert.deepEqual(opened, ['https://nexachat.io.vn/download.html#lang-vi']);

  h.doc.getElementById('lang-en-button').click();
  assert.equal(h.doc.getElementById('update-banner-title').textContent, 'A new NexaChat version is available');
  assert.equal(
    h.doc.getElementById('update-banner-body').textContent,
    'Version 1.2.71 is now available on the official website. You are using 1.2.70.',
  );
  assert.equal(action.textContent, 'Update on the official website');
  assert.equal(action.href, 'https://nexachat.io.vn/download.html#lang-en');
  assert.equal(later.textContent, 'Later');

  later.click();
  assert.equal(banner.hidden, true);
  assert.equal(JSON.parse(h.storage.getItem('social.update.snooze')).versionCode, 1002071);

  // A config refresh within the snooze window must not re-show the same version.
  h.doc.dispatchEvent({ type: 'visibilitychange' });
  await flush();
  assert.equal(banner.hidden, true);

  // A newer release is a new notice, even while the previous one is snoozed.
  config.appUpdate = { latestVersionCode: 1002072, latestVersionName: '1.2.72' };
  h.doc.dispatchEvent({ type: 'visibilitychange' });
  await flush();
  assert.equal(banner.hidden, false);
  assert.match(h.doc.getElementById('update-banner-body').textContent, /1\.2\.72/);
});

test('web clients never show a desktop download notice, even with a newer published release', async () => {
  const current = makeHarness({
    config: {
      webEnabled: true,
      videoUploadsEnabled: true,
      shortVideosVisible: true,
      announcement: null,
      appUpdate: { latestVersionCode: 1002077, latestVersionName: '1.2.77' },
    },
  });
  await current.ready;
  assert.equal(current.doc.getElementById('update-banner').hidden, true);

  const malformed = makeHarness({
    config: {
      webEnabled: true,
      videoUploadsEnabled: true,
      shortVideosVisible: true,
      announcement: null,
      appUpdate: { latestVersionCode: 1002078, latestVersionName: 'not-a-version' },
    },
  });
  await malformed.ready;
  assert.equal(malformed.doc.getElementById('update-banner').hidden, true);

  const newer = makeHarness({
    config: {
      webEnabled: true,
      videoUploadsEnabled: true,
      shortVideosVisible: true,
      announcement: null,
      appUpdate: { latestVersionCode: 1009000, latestVersionName: '1.9.0' },
    },
  });
  await newer.ready;
  assert.equal(newer.doc.getElementById('update-banner').hidden, true);
  assert.equal(newer.storage.getItem('social.update.snooze'), null);
});

test('the Desktop update action falls back to the official page when the bridge rejects, throws or declines', async () => {
  const config = {
    webEnabled: true,
    videoUploadsEnabled: true,
    shortVideosVisible: true,
    announcement: null,
    appUpdate: { latestVersionCode: 1002071, latestVersionName: '1.2.71' },
  };
  const navigations = [];
  const h = makeHarness({
    config,
    desktop: {
      appVersion: '1.2.70',
      openExternal: async () => { throw new Error('bridge unavailable'); },
    },
  });
  h.windowStub.location.assign = (url) => { navigations.push(url); };
  await h.ready;
  h.doc.getElementById('update-banner-action').click();
  await flush();
  assert.deepEqual(navigations, ['https://nexachat.io.vn/download.html#lang-vi']);

  h.doc.getElementById('lang-en-button').click();
  h.windowStub.nexachatDesktop = {
    appVersion: '1.2.70',
    openExternal: () => { throw new Error('bridge unavailable'); },
  };
  h.doc.getElementById('update-banner-action').click();
  assert.deepEqual(navigations, [
    'https://nexachat.io.vn/download.html#lang-vi',
    'https://nexachat.io.vn/download.html#lang-en',
  ]);

  h.windowStub.nexachatDesktop = {
    appVersion: '1.2.70',
    openExternal: async () => false,
  };
  h.doc.getElementById('update-banner-action').click();
  await flush();
  assert.deepEqual(navigations, [
    'https://nexachat.io.vn/download.html#lang-vi',
    'https://nexachat.io.vn/download.html#lang-en',
    'https://nexachat.io.vn/download.html#lang-en',
  ]);
});

test('multi-photo feed posts render every post.images photo with accessible controls while single-image and legacy payloads stay intact', async () => {
  const author = { id: '11111111-1111-4111-8111-111111111111', displayName: 'An' };
  const ids = {
    multi: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
    single: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb',
    partial: 'cccccccc-cccc-4ccc-8ccc-cccccccccccc',
    text: 'dddddddd-dddd-4ddd-8ddd-dddddddddddd',
  };
  const imageIds = {
    a: 'e1111111-1111-4111-8111-111111111111',
    b: 'e2222222-2222-4222-8222-222222222222',
    c: 'e3333333-3333-4333-8333-333333333333',
    d: 'e4444444-4444-4444-8444-444444444444',
    e: 'e5555555-5555-4555-8555-555555555555',
    f: 'e6666666-6666-4666-8666-666666666666',
  };
  const image = (id, width = 640, height = 480) => ({
    url: `/api/v1/feed/images/${id}`, width, height, mimeType: 'image/png',
  });
  const multiPost = {
    id: ids.multi, author, body: 'Gallery post', createdAt: '2026-12-10T10:00:00Z', editedAt: null,
    commentCount: 0, reactions: [], mine: false,
    image: image(imageIds.a, 800, 600),
    images: [image(imageIds.a, 800, 600), image(imageIds.b, 600, 800), image(imageIds.c, 640, 640)],
  };
  const singlePost = {
    id: ids.single, author, body: 'Legacy single photo', createdAt: '2026-12-10T09:00:00Z', editedAt: null,
    commentCount: 0, reactions: [], mine: false,
    image: image(imageIds.d, 1200, 900),
  };
  const partialPost = {
    id: ids.partial, author, body: 'One photo fails', createdAt: '2026-12-10T08:00:00Z', editedAt: null,
    commentCount: 0, reactions: [], mine: false,
    image: image(imageIds.e),
    images: [image(imageIds.e), image(imageIds.f)],
  };
  const textPost = {
    id: ids.text, author, body: 'Text only', createdAt: '2026-12-10T07:00:00Z', editedAt: null,
    commentCount: 0, reactions: [], mine: false,
  };
  let items = [multiPost, singlePost, partialPost, textPost];
  const imageFetches = [];
  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: author, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, { items, nextCursor: null });
      }
      const imageMatch = /^\/api\/social\/v1\/images\/([0-9a-f-]+)(\?w=640)?$/.exec(url);
      if (imageMatch) {
        imageFetches.push({ id: imageMatch[1], variant: Boolean(imageMatch[2]) });
        if (imageMatch[1] === imageIds.f) {
          return jsonRes(500, { error: { code: 'IMAGE_FAIL' } });
        }
        return new Response('pngbytes', { status: 200, headers: { 'Content-Type': 'image/png' } });
      }
      if (url.startsWith('/api/social/v1/activity') || url.startsWith('/api/social/v1/notes')
          || url.startsWith('/api/social/v1/chat/')) {
        return jsonRes(200, { items: [], unreadCount: 0, nextCursor: null });
      }
      return null;
    },
  });
  await signInHarness(h);
  const feedList = h.doc.getElementById('feed-list');
  assert.equal(feedList.children.length, 4);

  // Multi-photo post: all post.images render as an accessible button grid.
  const multiCard = h.doc.getElementById(`post-${ids.multi}`);
  const grid = multiCard.querySelector('.post-image-grid');
  assert.ok(grid, 'multi-photo post renders a photo grid');
  assert.equal(grid.getAttribute('role'), 'group');
  assert.equal(grid.getAttribute('aria-label'), 'Post photos (3)');
  assert.equal(grid.dataset.photoCount, '3');
  const tiles = grid.querySelectorAll('.post-image-tile');
  assert.equal(tiles.length, 3);
  tiles.forEach((tile, index) => {
    assert.equal(tile.tagName, 'BUTTON');
    assert.equal(tile.disabled, false);
    assert.equal(tile.getAttribute('aria-label'), `View photo ${index + 1} of 3`);
    assert.equal(tile.getAttribute('aria-haspopup'), 'dialog');
    const img = tile.querySelector('img.post-image');
    assert.ok(img);
    assert.match(img.src, /^blob:test-/);
    assert.equal(img.alt, `Post photo ${index + 1} of 3`);
  });
  assert.equal(imageFetches.filter((fetch) => fetch.variant && [imageIds.a, imageIds.b, imageIds.c].includes(fetch.id)).length, 3);
  assert.equal(imageFetches.every((fetch) => fetch.variant), true, 'feed cards and gallery tiles request only 640w variants');

  // Older single-image payload still uses the original non-gallery path.
  const singleCard = h.doc.getElementById(`post-${ids.single}`);
  assert.equal(singleCard.querySelector('.post-image-grid'), null);
  assert.equal(singleCard.querySelector('.post-image-wrap').classList.contains('post-image-set'), false);
  const singleTrigger = singleCard.querySelector('button.post-image-trigger');
  assert.ok(singleTrigger && singleTrigger.querySelector('img.post-image'));
  assert.equal(singleTrigger.getAttribute('aria-label'), 'View photo');
  assert.equal(singleTrigger.querySelector('img.post-image').alt, 'Post image');

  // A failed gallery photo degrades per tile without hiding the healthy ones.
  const partialCard = h.doc.getElementById(`post-${ids.partial}`);
  const partialTiles = partialCard.querySelectorAll('.post-image-tile');
  assert.equal(partialTiles.length, 2);
  assert.equal(partialTiles[0].disabled, false);
  assert.ok(partialTiles[0].querySelector('img.post-image'));
  assert.equal(partialTiles[1].disabled, false);
  assert.equal(partialTiles[1].classList.contains('is-error'), true);
  assert.match(partialTiles[1].textContent, /Could not load the image\./);
  assert.equal(partialTiles[1].getAttribute('aria-label'), 'Post photo 2 of 2, Could not load the image. Retry');

  // UI-14: gallery triggers and alts re-localize in place on both VI and EN switches.
  h.doc.getElementById('lang-vi-button').click();
  await flush();
  assert.equal(grid.getAttribute('aria-label'), 'Ảnh của bài viết (3 ảnh)');
  assert.equal(tiles[0].getAttribute('aria-label'), 'Xem ảnh 1/3');
  assert.equal(tiles[0].querySelector('img.post-image').alt, 'Ảnh 1/3 của bài viết');
  assert.equal(singleTrigger.getAttribute('aria-label'), 'Phóng to ảnh');
  assert.equal(singleTrigger.querySelector('img.post-image').alt, 'Ảnh của bài viết');
  assert.equal(partialTiles[1].getAttribute('aria-label'), 'Ảnh 2/2 của bài viết, Không tải được ảnh. Thử lại');
  h.doc.getElementById('lang-en-button').click();
  await flush();
  assert.equal(grid.getAttribute('aria-label'), 'Post photos (3)');
  assert.equal(tiles[0].getAttribute('aria-label'), 'View photo 1 of 3');
  assert.equal(tiles[0].querySelector('img.post-image').alt, 'Post photo 1 of 3');
  assert.equal(singleTrigger.getAttribute('aria-label'), 'View photo');
  assert.equal(partialTiles[1].getAttribute('aria-label'), 'Post photo 2 of 2, Could not load the image. Retry');

  // Each gallery tile opens the lightbox with its own full-size original while the card keeps the 640w variant.
  const tileThree = tiles[2];
  const tileThreeSrc = tileThree.querySelector('img.post-image').src;
  tileThree.click();
  await new Promise((resolve) => setTimeout(resolve, 200));
  const lightbox = h.doc.getElementById('media-lightbox');
  assert.equal(lightbox.open, true);
  const lightboxImg = h.doc.getElementById('media-lightbox-img');
  assert.notEqual(lightboxImg.src, tileThreeSrc, 'lightbox swaps from the 640w preview to the full-size original');
  assert.match(lightboxImg.src, /^blob:test-/);
  assert.deepEqual(imageFetches[imageFetches.length - 1], { id: imageIds.c, variant: false });
  assert.equal(tileThree.querySelector('img.post-image').src, tileThreeSrc, 'gallery tile stays on its 640w variant');
  assert.equal(h.doc.getElementById('media-lightbox-caption').textContent, 'Gallery post');
  h.doc.getElementById('media-lightbox-close').click();
  assert.equal(lightbox.open, false);
  assert.equal(h.doc.activeElement, tileThree);

  // Refresh preserves loaded gallery tiles and does not refetch blobs.
  const fetchesBeforeRefresh = imageFetches.length;
  h.doc.getElementById('refresh-button').click();
  await flush();
  assert.equal(h.doc.getElementById(`post-${ids.multi}`), multiCard, 'refresh reuses the same post card');
  assert.equal(h.doc.getElementById(`post-${ids.multi}`).querySelectorAll('.post-image-tile')[2], tileThree,
    'loaded gallery tiles survive feed reconciliation');
  assert.equal(imageFetches.length, fetchesBeforeRefresh, 'loaded gallery images are not refetched on refresh');

  // The Photos filter matches multi-photo posts as well as single-image ones.
  h.doc.getElementById('feed-filter-photos').click();
  await flush();
  assert.deepEqual(
    Array.from(feedList.children).map((node) => node.dataset.postId),
    [ids.multi, ids.single, ids.partial],
  );
  h.doc.getElementById('feed-filter-all').click();
  await flush();

  // Removing the post revokes every blob URL in its gallery.
  const multiBlobUrls = tiles.map((tile) => tile.querySelector('img.post-image').src);
  items = items.filter((post) => post.id !== ids.multi);
  h.doc.getElementById('refresh-button').click();
  await flush();
  assert.equal(h.doc.getElementById(`post-${ids.multi}`), null);
  assert.equal(multiBlobUrls.every((url) => h.revokedUrls.includes(url)), true,
    'pruneMedia revokes all gallery photo object URLs');
});

test('feed cards load 640w image variants while the lightbox loads the full-size original and tolerates failure', async () => {
  const author = { id: '11111111-1111-4111-8111-111111111111', displayName: 'An' };
  const postId = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa';
  const imageId = '99999999-9999-4999-8999-999999999999';
  const post = {
    id: postId, author, body: 'Single photo', createdAt: '2026-12-10T10:00:00Z', editedAt: null,
    commentCount: 0, reactions: [], mine: true,
    image: { url: `/api/v1/feed/images/${imageId}`, width: 1080, height: 1350, mimeType: 'image/jpeg' },
  };
  const imageRequests = [];
  let failFullSize = true;
  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: author, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, { items: [post], nextCursor: null });
      }
      if (url === `/api/social/v1/images/${imageId}?w=640`) {
        imageRequests.push({ url, variant: true });
        return new Response('variant-bytes', { status: 200, headers: { 'Content-Type': 'image/jpeg' } });
      }
      if (url === `/api/social/v1/images/${imageId}`) {
        imageRequests.push({ url, variant: false });
        if (failFullSize) return jsonRes(503, { error: { code: 'UNAVAILABLE' } });
        return new Response('full-size-bytes', { status: 200, headers: { 'Content-Type': 'image/jpeg' } });
      }
      if (url.startsWith('/api/social/v1/activity') || url.startsWith('/api/social/v1/notes')
          || url.startsWith('/api/social/v1/chat/')) {
        return jsonRes(200, { items: [], unreadCount: 0, nextCursor: null });
      }
      return null;
    },
  });
  await h.ready;
  await signInHarness(h);
  const card = h.doc.getElementById(`post-${postId}`);
  const cardImg = card.querySelector('img.post-image');
  const trigger = card.querySelector('button.post-image-trigger');
  assert.ok(cardImg && trigger);
  const variantSrc = cardImg.src;
  assert.deepEqual(imageRequests, [{ url: `/api/social/v1/images/${imageId}?w=640`, variant: true }]);

  // A failed full-size fetch keeps the 640w preview visible in the lightbox.
  trigger.click();
  await new Promise((resolve) => setTimeout(resolve, 200));
  const lightbox = h.doc.getElementById('media-lightbox');
  const lightboxImg = h.doc.getElementById('media-lightbox-img');
  assert.equal(lightbox.open, true);
  assert.equal(lightboxImg.src, variantSrc);
  assert.deepEqual(imageRequests[imageRequests.length - 1], { url: `/api/social/v1/images/${imageId}`, variant: false });
  h.doc.getElementById('media-lightbox-close').click();
  assert.equal(lightbox.open, false);

  // A later open retries the original and upgrades the lightbox image.
  failFullSize = false;
  const fullSizeRequestsBefore = imageRequests.filter((request) => !request.variant).length;
  trigger.click();
  await new Promise((resolve) => setTimeout(resolve, 200));
  assert.equal(lightbox.open, true);
  assert.notEqual(lightboxImg.src, variantSrc);
  assert.match(lightboxImg.src, /^blob:test-/);
  assert.equal(imageRequests.filter((request) => !request.variant).length, fullSizeRequestsBefore + 1);
  assert.equal(imageRequests.filter((request) => request.variant).length, 1, 'card variant is not refetched');
  assert.equal(cardImg.src, variantSrc, 'card image keeps the 640w variant after lightbox opens');
  h.doc.getElementById('media-lightbox-close').click();
  assert.equal(lightbox.open, false);
});

test('feed reaction picker uses the aligned Android/chat emoji set, renders removable legacy fire reactions, and switching replaces the previous emoji', async () => {
  const user = { id: '11111111-1111-4111-8111-111111111111', displayName: 'Me' };
  const postId = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa';
  let reactions = [{ emoji: '🔥', count: 2, mine: true }];
  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, {
          items: [{
            id: postId, author: user, body: 'Legacy reaction post', image: null,
            createdAt: '2026-12-10T10:00:00Z', editedAt: null, commentCount: 0,
            reactions, mine: true,
          }],
          nextCursor: null,
        });
      }
      const reactionMatch = /^\/api\/social\/v1\/posts\/[^/]+\/reactions\/(.+)$/.exec(url);
      if (reactionMatch) {
        if (url.endsWith('?limit=20')) return jsonRes(200, { items: [user], nextCursor: null });
        const emoji = decodeURIComponent(reactionMatch[1]);
        if (init.method === 'DELETE') {
          reactions = reactions.filter((reaction) => reaction.emoji !== emoji);
        } else {
          // The server holds at most one reaction per user per post: PUT
          // replaces the caller's previous emoji instead of adding another.
          reactions = [{ emoji, count: 1, mine: true }];
        }
        return jsonRes(200, { reactions });
      }
      if (url.startsWith('/api/social/v1/activity') || url.startsWith('/api/social/v1/notes')
          || url.startsWith('/api/social/v1/chat/')) {
        return jsonRes(200, { items: [], unreadCount: 0, nextCursor: null });
      }
      return null;
    },
  });
  await signInHarness(h);
  const card = h.doc.getElementById(`post-${postId}`);

  // Legacy 🔥 summary renders from existing data and can be removed.
  const legacyPill = card.querySelector('.reaction-pill[data-emoji="🔥"]');
  assert.ok(legacyPill, 'legacy fire reaction still renders');
  assert.equal(legacyPill.textContent, '🔥 2');
  assert.equal(legacyPill.classList.contains('active'), true);
  assert.equal(legacyPill.getAttribute('aria-haspopup'), 'dialog');
  assert.equal(legacyPill.getAttribute('aria-label'), '🔥 2, People who reacted with 🔥');
  legacyPill.click();
  await flush();
  assert.equal(h.doc.getElementById('reaction-people').open, true);
  assert.equal(card.querySelector('.reaction-pill[data-emoji="🔥"]'), legacyPill);
  h.doc.getElementById('reaction-people-close').click();
  const removeFire = openReactions(card).querySelector('[data-emoji="🔥"]');
  assert.equal(removeFire.getAttribute('aria-pressed'), 'true');
  assert.equal(removeFire.dataset.emoji, '🔥');
  removeFire.click();
  await flush();
  assert.equal(card.querySelector('.reaction-pill[data-emoji="🔥"]'), null, 'legacy fire reaction is removable');
  assert.ok(h.requests.some((request) => request.url
    === `/api/social/v1/posts/${postId}/reactions/${encodeURIComponent('🔥')}`
    && request.init.method === 'DELETE'));

  // An owned emoji outside the suggested set must also remain removable.
  reactions = [{ emoji: '🥳', mine: true, count: 1 }, { emoji: '💯', mine: false, count: 1 }];
  h.doc.getElementById('refresh-button').click();
  await flush();
  const extras = openReactions(card);
  assert.equal(extras.querySelector('[data-emoji="💯"]'), null);
  const removeExtra = extras.querySelector('[data-emoji="🥳"]');
  assert.equal(removeExtra.getAttribute('aria-pressed'), 'true');
  removeExtra.click();
  await flush();
  assert.equal(card.querySelector('.reaction-pill[data-emoji="🥳"]'), null);
  assert.ok(h.requests.some((request) => request.url
    === `/api/social/v1/posts/${postId}/reactions/${encodeURIComponent('🥳')}`
    && request.init.method === 'DELETE'));

  // The picker offers exactly the aligned Android/chat set (🙏 replaces 🔥).
  const tray = openReactions(card);
  const options = tray.querySelectorAll('.reaction-emoji-option[data-emoji]');
  assert.deepEqual(options.map((option) => option.dataset.emoji), ['👍', '❤️', '😂', '😮', '😢', '🙏']);
  assert.deepEqual(options.map((option) => option.textContent), ['👍', '❤️', '😂', '😮', '😢', '🙏']);
  assert.deepEqual(options.map((option) => option.dataset.label), ['Like', 'Love', 'Laugh', 'Surprised', 'Sad', 'Thanks']);
  assert.equal(card.querySelector('.reaction-emoji-option[data-emoji="🔥"]'), null);
  options[5].click();
  await flush();
  assert.equal(card.querySelector('.reaction-pill[data-emoji="🙏"]')?.textContent, '🙏 1');
  assert.equal(card.querySelector('.reaction-picker-tray'), null);
  assert.ok(h.requests.some((request) => request.url
    === `/api/social/v1/posts/${postId}/reactions/${encodeURIComponent('🙏')}`
    && request.init.method === 'PUT'));

  // Switching to another emoji replaces 🙏: only the new emoji stays active,
  // and the old pill disappears from the card.
  const switchTray = openReactions(card);
  assert.equal(h.doc.activeElement.dataset.emoji, '🙏');
  const switchOptions = switchTray.querySelectorAll('.reaction-emoji-option[data-emoji]');
  assert.deepEqual(switchOptions.map((option) => option.dataset.emoji), ['👍', '❤️', '😂', '😮', '😢', '🙏']);
  switchOptions[1].click();
  await flush();
  const activePills = Array.from(card.querySelectorAll('.reaction-pill'))
    .filter((pill) => pill.classList.contains('active'));
  assert.equal(activePills.length, 1, 'only one reaction may be active for the caller');
  assert.equal(activePills[0].dataset.emoji, '❤️');
  assert.equal(card.querySelector('.reaction-pill[data-emoji="🙏"]'), null);
  assert.ok(h.requests.some((request) => request.url
    === `/api/social/v1/posts/${postId}/reactions/${encodeURIComponent('❤️')}`
    && request.init.method === 'PUT'));
  assert.equal(card.querySelector('.reaction-pill[data-emoji="🔥"]'), null);

  // The trailing More button opens the catalog grid; picking a catalog emoji
  // uses the same post reaction PUT path.
  const moreTray = openReactions(card);
  const moreButton = moreTray.children.at(-1);
  assert.equal(moreButton.dataset.action, 'more-reactions');
  assert.equal(moreButton.getAttribute('aria-label'), 'More reactions');
  moreButton.click();
  assert.equal(moreTray.className.includes('is-expanded'), true);
  assert.equal(moreTray.querySelector('[data-action="more-reactions"]').getAttribute('aria-expanded'), 'true');
  const sparkle = moreTray.querySelector('.reaction-extra-option[data-emoji="✨"]');
  assert.ok(sparkle, 'expanded more picker lists ✨');
  assert.equal(sparkle.getAttribute('aria-label'), 'React with Sparkles');
  sparkle.click();
  await flush();
  assert.equal(card.querySelector('.reaction-pill[data-emoji="✨"]')?.textContent, '✨ 1');
  assert.ok(h.requests.some((request) => request.url
    === `/api/social/v1/posts/${postId}/reactions/${encodeURIComponent('✨')}`
    && request.init.method === 'PUT'));
});

test('photo Notes render authenticated backgrounds on rail and detail cards, and the composer offers CLOSE_FRIENDS', async () => {
  const me = { id: '11111111-1111-4111-8111-111111111111', displayName: 'Me' };
  const serverNow = '2026-12-16T08:00:00Z';
  const expiresAt = '2026-12-16T09:00:00Z';
  const ids = {
    own: '10000000-0000-4000-8000-000000000001',
    peerPhoto: '10000000-0000-4000-8000-000000000002',
    peerText: '10000000-0000-4000-8000-000000000003',
    peerBroken: '10000000-0000-4000-8000-000000000004',
  };
  const reportVersion = 'c1b21033-0942-4509-aded-231123db8adb';
  let ownRevision = 7;
  let ownText = 'My photo note';
  let savedBody = null;
  const snapshot = () => ({
    serverNow,
    own: {
      id: ids.own, authorId: me.id, displayName: 'Me', text: ownText, expiresAt,
      audience: 'CLOSE_FRIENDS', revision: ownRevision, canReply: false,
      imageUrl: `/api/v1/notes/${ids.own}/image?v=${ownRevision}`,
    },
    notes: [
      {
        id: ids.peerPhoto, authorId: '22222222-2222-4222-8222-222222222222', displayName: 'Lan',
        text: 'Photo from Lan', expiresAt, canReply: true, reportVersion,
        imageUrl: `/api/v1/notes/${ids.peerPhoto}/image?v=3`,
      },
      {
        id: ids.peerText, authorId: '33333333-3333-4333-8333-333333333333', displayName: 'Minh',
        text: 'Text only from Minh', expiresAt, canReply: true, reportVersion,
      },
      {
        id: ids.peerBroken, authorId: '44444444-4444-4444-8444-444444444444', displayName: 'Dung',
        text: 'Broken photo from Dung', expiresAt, canReply: true, reportVersion,
        imageUrl: `/api/v1/notes/${ids.peerBroken}/image?v=2`,
      },
    ],
  });
  const photoRequests = [];
  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: me, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url === '/api/social/v1/notes') {
        return jsonRes(200, snapshot());
      }
      if (url === '/api/social/v1/notes/me' && init.method === 'PUT') {
        savedBody = JSON.parse(init.body);
        ownText = savedBody.text;
        ownRevision += 1;
        return jsonRes(200, snapshot().own);
      }
      const imageMatch = /^\/api\/social\/v1\/notes\/([0-9a-f-]+)\/image\?v=(\d+)(?:&w=(\d+))?$/.exec(url);
      if (imageMatch) {
        photoRequests.push({
          id: imageMatch[1],
          version: Number(imageMatch[2]),
          width: imageMatch[3] ? Number(imageMatch[3]) : null,
        });
        if (imageMatch[1] === ids.peerBroken) {
          return jsonRes(500, { error: { code: 'NOTE_IMAGE_FAIL' } });
        }
        return new Response('pngbytes', { status: 200, headers: { 'Content-Type': 'image/png' } });
      }
      if (url === '/api/social/v1/session/logout') {
        return new Response(null, { status: 204 });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, { items: [], nextCursor: null });
      }
      if (url.startsWith('/api/social/v1/activity') || url.startsWith('/api/social/v1/chat/')) {
        return jsonRes(200, { items: [], unreadCount: 0, nextCursor: null });
      }
      return null;
    },
  });
  await signInHarness(h);
  assert.equal(h.doc.getElementById('notes-panel').hidden, false);
  const list = h.doc.getElementById('notes-list');
  assert.equal(list.children.length, 4);
  const cardFor = (id) => Array.from(list.children).find((node) => node.dataset.noteId === id);

  // Own photo note: background image, audience/lifetime metadata and text.
  const ownCard = cardFor(ids.own);
  assert.ok(ownCard.classList.contains('note-card-own'));
  assert.equal(ownCard.classList.contains('has-photo'), true);
  const ownPhoto = ownCard.querySelector('.note-photo-layer img.note-photo');
  assert.ok(ownPhoto && ownPhoto.src.startsWith('blob:test-'));
  assert.equal(ownPhoto.alt, '');
  assert.equal(ownCard.querySelector('.note-meta').textContent, 'Close friends · 1h left');
  assert.equal(ownCard.querySelector('.note-body').textContent, 'My photo note');

  // Peer photo note: background renders while text and reply affordance stay.
  const peerCard = cardFor(ids.peerPhoto);
  assert.equal(peerCard.classList.contains('has-photo'), true);
  assert.ok(peerCard.querySelector('.note-photo-layer img.note-photo').src.startsWith('blob:test-'));
  assert.equal(peerCard.querySelector('.note-body').textContent, 'Photo from Lan');
  assert.equal(peerCard.querySelector('.sr-only').textContent, 'Reply privately to Lan');

  // Text-only note stays unchanged; a failed photo falls back to text.
  const textCard = cardFor(ids.peerText);
  assert.equal(textCard.classList.contains('has-photo'), false);
  assert.equal(textCard.querySelector('.note-photo-layer'), null);
  assert.equal(textCard.querySelector('.note-body').textContent, 'Text only from Minh');
  const brokenCard = cardFor(ids.peerBroken);
  assert.equal(brokenCard.classList.contains('has-photo'), false);
  assert.equal(brokenCard.querySelector('.note-photo-layer'), null);
  assert.equal(brokenCard.querySelector('.note-body').textContent, 'Broken photo from Dung');
  // Every card requests the small 320 variant, never the full-size image, and each is fetched once.
  assert.deepEqual(
    photoRequests.map(({ id, version, width }) => ({ id, version, width }))
      .sort((a, b) => a.id.localeCompare(b.id)),
    [
      { id: ids.own, version: 7, width: 320 },
      { id: ids.peerBroken, version: 2, width: 320 },
      { id: ids.peerPhoto, version: 3, width: 320 },
    ].sort((a, b) => a.id.localeCompare(b.id)),
  );

  // Detail/reply card shows the same photo background and the note text.
  const peerCardPhotoUrl = peerCard.querySelector('.note-photo-layer img.note-photo').src;
  peerCard.click();
  assert.equal(h.doc.getElementById('note-dialog').open, true);
  const quote = h.doc.getElementById('note-quote');
  assert.equal(quote.hidden, false);
  assert.equal(quote.classList.contains('has-photo'), true);
  assert.equal(quote.textContent, 'Photo from Lan');
  assert.ok(quote.querySelector('.note-quote-text'));
  // The quote reuses the card's cached 320 variant immediately without another 320 request.
  assert.equal(quote.querySelector('.note-photo-layer img.note-photo').src, peerCardPhotoUrl);
  await flush();
  // The dialog preview then requests and switches to the larger 640 variant separately.
  const quotePhotoUrl = quote.querySelector('.note-photo-layer img.note-photo').src;
  assert.ok(quotePhotoUrl.startsWith('blob:test-'));
  assert.notEqual(quotePhotoUrl, peerCardPhotoUrl);
  assert.equal(peerCard.querySelector('.note-photo-layer img.note-photo').src, peerCardPhotoUrl);
  assert.deepEqual(
    photoRequests.filter((request) => request.id === ids.peerPhoto)
      .map(({ version, width }) => ({ version, width })),
    [{ version: 3, width: 320 }, { version: 3, width: 640 }],
  );
  assert.equal(photoRequests.filter((request) => request.id === ids.own).length, 1);
  assert.equal(photoRequests.filter((request) => request.id === ids.peerBroken).length, 1);
  assert.equal(h.doc.activeElement, h.doc.getElementById('note-input'));
  h.doc.getElementById('note-cancel').click();
  assert.equal(h.doc.getElementById('note-dialog').open, false);
  assert.equal(quote.classList.contains('has-photo'), false);
  assert.equal(quote.textContent, '');

  // Text-only detail keeps the original plain quote block.
  textCard.click();
  assert.equal(quote.hidden, false);
  assert.equal(quote.classList.contains('has-photo'), false);
  assert.equal(quote.querySelector('.note-photo-layer'), null);
  assert.equal(quote.textContent, 'Text only from Minh');
  h.doc.getElementById('note-cancel').click();

  // Composer exposes Close friends and preserves an existing CLOSE_FRIENDS note on edit.
  ownCard.click();
  assert.equal(h.doc.getElementById('note-dialog').open, true);
  const audience = h.doc.getElementById('note-audience');
  assert.equal(audience.value, 'CLOSE_FRIENDS');
  assert.deepEqual(
    audience.querySelectorAll('option').map((option) => option.textContent),
    ['Everyone', 'Friends', 'Close friends'],
  );
  assert.equal(h.doc.getElementById('note-audience-hint').textContent,
    'People you marked as close friends in the NexaChat app.');
  assert.equal(h.doc.getElementById('note-submit').disabled, false);
  const input = h.doc.getElementById('note-input');
  input.value = 'Updated photo note';
  input.dispatchEvent({ type: 'input' });
  h.doc.getElementById('note-form').dispatchEvent({ type: 'submit' });
  await flush();
  assert.deepEqual(savedBody, {
    noteId: ids.own, expectedRevision: 7, text: 'Updated photo note', audience: 'CLOSE_FRIENDS',
  });
  assert.equal(h.doc.getElementById('notes-status').textContent, 'Note saved.');
  assert.equal(cardFor(ids.own).querySelector('.note-body').textContent, 'Updated photo note');
  // The edited note's revision bump fetches its new 320 variant; the untouched peer photo stays cached.
  assert.deepEqual(
    photoRequests.filter((request) => request.id === ids.own)
      .map(({ version, width }) => ({ version, width })),
    [{ version: 7, width: 320 }, { version: 8, width: 320 }],
  );
  assert.deepEqual(
    photoRequests.filter((request) => request.id === ids.peerPhoto)
      .map(({ version, width }) => ({ version, width })),
    [{ version: 3, width: 320 }, { version: 3, width: 640 }],
  );

  // Signing out revokes every cached note photo object URL, including the dialog variant.
  const noteBlobUrls = Array.from(list.querySelectorAll('img.note-photo')).map((img) => img.src);
  assert.ok(noteBlobUrls.length >= 2);
  assert.ok(!noteBlobUrls.includes(quotePhotoUrl));
  await confirmSignOut(h);
  assert.equal(h.doc.getElementById('notes-list').children.length, 0);
  assert.equal(noteBlobUrls.every((url) => h.revokedUrls.includes(url)), true);
  assert.equal(h.revokedUrls.includes(quotePhotoUrl), true);
});

test('tab visibilitychange does not re-apply language/surface DOM when config is unchanged', async () => {
  let feedCalls = 0;
  const h = makeHarness({
    config: {
      webEnabled: true,
      videoUploadsEnabled: true,
      shortVideosVisible: true,
      announcement: null,
      appUpdate: { latestVersionCode: 1002072, latestVersionName: '1.2.72' },
    },
    fetchImpl: async (url) => {
      if (String(url).endsWith('/config')) {
        return {
          ok: true,
          status: 200,
          async text() {
            return JSON.stringify({
              webEnabled: true,
              videoUploadsEnabled: true,
              shortVideosVisible: true,
              announcement: null,
              appUpdate: { latestVersionCode: 1002072, latestVersionName: '1.2.72' },
            });
          },
        };
      }
      feedCalls += 1;
      return { ok: true, status: 200, async text() { return JSON.stringify({ items: [], nextCursor: null }); } };
    },
  });
  await h.ready;
  const composerInput = h.doc.getElementById('post-body');
  composerInput.placeholder = 'sentinel-unchanged';
  h.doc.dispatchEvent({ type: 'visibilitychange' });
  await flush();
  assert.equal(composerInput.placeholder, 'sentinel-unchanged');
  assert.ok(feedCalls >= 0);
});

test('feed reactions update optimistically with reaction-pill tones and rollback on error; composer allows 25 MiB MP4', async () => {
  const authorId = '11111111-1111-1111-1111-111111111111';
  const postId = 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb';
  let resolveReaction = null;
  let shouldFail = false;
  const post = {
    id: postId,
    author: { id: authorId, displayName: 'An', avatarUrl: null },
    body: 'Reaction and video limit check',
    createdAt: '2026-12-01T10:00:00Z',
    commentCount: 0,
    reactions: [],
    mine: false,
  };
  const h = makeHarness({
    hash: '#lang-vi',
    handler: async (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: { id: authorId, displayName: 'An' },
          accessToken: 'acc-1', accessTokenExpiresIn: 3600, refreshToken: 'ref-1',
        });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, { items: [post], nextCursor: null });
      }
      if (url.includes('/reactions/')) {
        return new Promise((resolve) => {
          resolveReaction = () => {
            if (shouldFail) resolve(jsonRes(500, { error: { code: 'SERVER_ERROR' } }));
            else {
              const emoji = decodeURIComponent(url.split('/').pop());
              resolve(jsonRes(200, { reactions: [{ emoji, count: 1, mine: true }] }));
            }
          };
        });
      }
      return null;
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = 'one@example.com';
  h.doc.getElementById('login-password').value = 'pass-one';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  const card = h.doc.getElementById(`post-${postId}`);
  const tray = openReactions(card);
  tray.querySelector('.reaction-emoji-option[data-emoji="❤️"]').click();

  // Before the network resolves, the pill renders optimistically with Facebook-style tone.
  const lovePill = card.querySelector('.reaction-pill[data-emoji="❤️"]');
  const like = card.querySelector('[data-action="like"]');
  assert.equal(like.getAttribute('aria-label'), 'Yêu thích');
  assert.equal(like.getAttribute('aria-pressed'), 'true');
  like.click();
  assert.equal(h.requests.filter(r => r.url.includes('/reactions/')).length, 1, 'pending reaction blocks quick tap');
  assert.ok(lovePill);
  assert.equal(lovePill.textContent, '❤️ 1');
  assert.equal(lovePill.classList.contains('active'), true);
  assert.equal(lovePill.dataset.reactionTone, 'love');
  resolveReaction();
  await flush();
  assert.equal(card.querySelector('.reaction-pill[data-emoji="❤️"]')?.textContent, '❤️ 1');

  // Switching to haha when network fails shows optimistic haha pill then rolls back cleanly to ❤️ 1.
  shouldFail = true;
  const switchTray = openReactions(card);
  switchTray.querySelector('.reaction-emoji-option[data-emoji="😂"]').click();
  const hahaPill = card.querySelector('.reaction-pill[data-emoji="😂"]');
  assert.equal(like.getAttribute('aria-label'), 'Cười');
  assert.ok(hahaPill);
  assert.equal(hahaPill.textContent, '😂 1');
  assert.equal(hahaPill.dataset.reactionTone, 'haha');
  assert.equal(card.querySelector('.reaction-pill[data-emoji="❤️"]'), null);
  resolveReaction();
  await flush();
  const restoredLovePill = card.querySelector('.reaction-pill[data-emoji="❤️"]');
  assert.equal(like.getAttribute('aria-label'), 'Yêu thích');
  assert.equal(like.dataset.emoji, '❤️');
  assert.ok(restoredLovePill);
  assert.equal(restoredLovePill.textContent, '❤️ 1');
  assert.equal(restoredLovePill.dataset.reactionTone, 'love');
  assert.equal(card.querySelector('.reaction-pill[data-emoji="😂"]'), null);

  // Composer accepts 10 MiB MP4 (up to 25 MiB) while rejecting >4 MiB image and >25 MiB video.
  const mediaInput = h.doc.getElementById('post-media');
  const composerStatus = h.doc.getElementById('composer-status');
  mediaInput.files = [{ name: 'clip.mp4', type: 'video/mp4', size: 10 * 1024 * 1024 }];
  mediaInput.dispatchEvent({ type: 'change' });
  assert.equal(composerStatus.dataset.statusKey, '');
  mediaInput.files = [{ name: 'huge.mp4', type: 'video/mp4', size: 25 * 1024 * 1024 + 1 }];
  mediaInput.dispatchEvent({ type: 'change' });
  assert.equal(composerStatus.dataset.statusKey, 'videoSizeError');
  mediaInput.files = [{ name: 'big.jpg', type: 'image/jpeg', size: 4 * 1024 * 1024 + 1 }];
  mediaInput.dispatchEvent({ type: 'change' });
  assert.equal(composerStatus.dataset.statusKey, 'mediaSizeError');
});

test('a delayed pageshow restore cannot reload private notes after hiding the tab', async () => {
  let resume;
  const user = { id: '11111111-1111-4111-8111-111111111111', displayName: 'Minh' };
  const h = makeHarness({
    handler(url) {
      if (url.endsWith('/config') && resume !== undefined) {
        return new Promise(resolve => { resume = () => resolve(jsonRes(200, { webEnabled: true })); });
      }
      if (url.endsWith('/session/restore')) {
        return jsonRes(200, { user, accessToken: 'access', refreshToken: 'refresh', accessTokenExpiresIn: 900 });
      }
      if (url.endsWith('/account/me')) return jsonRes(200, user);
      if (url.endsWith('/notes')) return jsonRes(200, { notesEnabled: true, selfNote: null, notes: [] });
      if (url.includes('/posts?')) return jsonRes(200, { items: [], nextCursor: null });
    },
  });
  await h.ready;
  await flush();
  const noteLoads = () => h.requests.filter(r => r.url.endsWith('/notes')).length;
  const before = noteLoads();
  assert.ok(before > 0);
  h.windowStub.dispatchEvent(new Event('pagehide'));
  resume = null;
  h.windowStub.dispatchEvent(Object.assign(new Event('pageshow'), { persisted: true }));
  await flush();
  h.doc.hidden = true;
  h.doc.dispatchEvent({ type: 'visibilitychange' });
  resume();
  resume = undefined;
  await flush();
  assert.equal(noteLoads(), before, 'no refresh in the background');
  h.doc.hidden = false;
  h.doc.dispatchEvent({ type: 'visibilitychange' });
  await flush();
  assert.ok(noteLoads() > before, 'refresh when visible');
});

test('author profile page supports follow/unfollow, friend request lifecycle, posts/shorts tabs, and follower list navigation', async () => {
  const meId = '11111111-1111-4111-8111-111111111111';
  const creatorId = '22222222-2222-4222-8222-222222222222';
  const fanId = '33333333-3333-4333-8333-333333333333';
  const textPostId = 'aaaa1111-1111-4111-8111-111111111111';
  const shortPostId = 'bbbb2222-2222-4222-8222-222222222222';
  const shortMediaId = 'cccc3333-3333-4333-8333-333333333333';
  const feedTextPost = {
    id: textPostId,
    author: { id: creatorId, displayName: 'Nhịp Sống Chậm' },
    body: 'First mindful note',
    image: null,
    createdAt: '2026-12-17T02:00:00Z',
    editedAt: null,
    commentCount: 2,
    reactions: [{ emoji: '❤️', count: 3, mine: false }],
    mine: false,
  };
  const creatorShort = {
    id: shortPostId,
    author: { id: creatorId, displayName: 'Nhịp Sống Chậm' },
    body: 'Morning breath',
    video: { durationMs: 14000, mimeType: 'video/mp4', url: `/api/v1/feed/videos/${shortMediaId}` },
    createdAt: '2026-12-17T03:00:00Z',
    editedAt: null,
    commentCount: 0,
    reactions: [],
    mine: false,
  };
  let creatorFollowing = false;
  let creatorFollowerCount = 5;
  let creatorFriendState = 'NONE';

  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url, init = {}) => {
      const method = (init.method || 'GET').toUpperCase();
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: { id: meId, displayName: 'Minh' }, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url === `/api/social/v1/authors/${creatorId}/follow`) {
        creatorFollowing = method === 'PUT';
        creatorFollowerCount = creatorFollowing ? 6 : 5;
        return jsonRes(200, { following: creatorFollowing, followerCount: creatorFollowerCount, followingCount: 2 });
      }
      if (url === `/api/social/v1/authors/${creatorId}/followers?limit=30`) {
        return jsonRes(200, {
          items: [{ userId: fanId, displayName: 'Fan One', avatarUrl: null, bio: 'Early follower', following: false }],
          nextCursor: null,
        });
      }
      if (url === `/api/social/v1/authors/${creatorId}`) {
        return jsonRes(200, {
          userId: creatorId,
          displayName: 'Nhịp Sống Chậm',
          avatarUrl: null,
          bio: 'Calm daily reminders',
          postCount: 2,
          followerCount: creatorFollowerCount,
          followingCount: 2,
          following: creatorFollowing,
          followedBy: true,
          friendshipStatus: creatorFriendState,
        });
      }
      if (url === `/api/social/v1/authors/${fanId}/follow`) {
        return jsonRes(200, { following: method === 'PUT', followerCount: method === 'PUT' ? 2 : 1, followingCount: 4 });
      }
      if (url === `/api/social/v1/authors/${fanId}`) {
        return jsonRes(200, {
          userId: fanId,
          displayName: 'Fan One',
          avatarUrl: null,
          bio: 'Early follower',
          postCount: 0,
          followerCount: 1,
          followingCount: 4,
          following: false,
          followedBy: false,
          friendshipStatus: 'INCOMING_PENDING',
        });
      }
      if (url === `/api/social/v1/chat/friends/${creatorId}/request` && method === 'POST') {
        creatorFriendState = 'OUTGOING_PENDING';
        return new Response(null, { status: 204 });
      }
      if (url === `/api/social/v1/chat/friends/${creatorId}/cancel` && method === 'POST') {
        creatorFriendState = 'NONE';
        return new Response(null, { status: 204 });
      }
      if (url === `/api/social/v1/chat/friends/${fanId}/accept` && method === 'POST') {
        return new Response(null, { status: 204 });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        const u = new URL(url, 'https://example.test');
        if (u.searchParams.get('authorId') === fanId) return jsonRes(200, { items: [], nextCursor: null });
        if (u.searchParams.get('media') === 'SHORT_VIDEO') return jsonRes(200, { items: [creatorShort], nextCursor: null });
        if (u.searchParams.get('authorId') === creatorId) return jsonRes(200, { items: [feedTextPost, creatorShort], nextCursor: null });
        return jsonRes(200, { items: [feedTextPost], nextCursor: null });
      }
      if (url === `/api/social/v1/posts/${shortPostId}`) {
        return jsonRes(200, creatorShort);
      }
      if (url === `/api/social/v1/videos/${shortMediaId}`) {
        return new Response(new Blob(['clip'], { type: 'video/mp4' }));
      }
      return null;
    },
  });

  h.windowStub.URL = { createObjectURL: () => 'blob:test-video', revokeObjectURL() {} };
  let playbackStarted = false;
  const playback = new Promise((started) => {
    Object.assign(h.doc.getElementById('shorts-player'), {
      pause() {},
      load() {},
      async play() { playbackStarted = true; started(); },
    });
  });

  await signInHarness(h);
  const trigger = h.doc.getElementById(`post-${textPostId}`).querySelector('.author-trigger');
  trigger.click();
  await flush();

  // Stats, Follow toggle & Friend request lifecycle
  assert.equal(h.doc.getElementById('author-dialog').open, true);
  assert.equal(h.doc.getElementById('author-stat-followers-value').textContent, '5');
  assert.equal(h.doc.getElementById('author-dialog-relation-badge').textContent, 'Follows you');
  assert.equal(h.doc.getElementById('author-dialog-follow').textContent, 'Follow');
  h.doc.getElementById('author-dialog-follow').click();
  await flush();
  assert.equal(h.doc.getElementById('author-dialog-follow').textContent, 'Following');
  assert.equal(h.doc.getElementById('author-dialog-follow').getAttribute('aria-pressed'), 'true');
  assert.equal(h.doc.getElementById('author-stat-followers-value').textContent, '6');

  assert.equal(h.doc.getElementById('author-dialog-friend').textContent, 'Add friend');
  h.doc.getElementById('author-dialog-friend').click();
  await flush();
  assert.equal(h.doc.getElementById('author-dialog-friend').textContent, 'Requested · Cancel');
  h.doc.getElementById('author-dialog-friend').click();
  await flush();
  assert.equal(h.doc.getElementById('author-dialog-friend').textContent, 'Add friend');

  // Switch between Posts & Short videos tabs inside profile
  assert.equal(h.doc.getElementById('author-profile-posts').children.length, 2);
  h.doc.getElementById('author-tab-shorts').click();
  await flush();
  assert.equal(h.doc.getElementById('author-profile-shorts').children.length, 1);

  // Open Followers list, toggle inline Follow on Fan One, open Fan One, accept friend, go Back to Creator
  h.doc.getElementById('author-stat-followers-btn').click();
  await flush();
  assert.equal(h.doc.getElementById('author-connections-list').children.length, 1);
  const fanRow = h.doc.getElementById('author-connections-list').children[0];
  const inlineFollow = fanRow.querySelector('.author-connection-follow');
  assert.ok(inlineFollow);
  inlineFollow.click();
  await flush();
  fanRow.querySelector('.author-connection-main').click();
  await flush();
  assert.equal(h.doc.getElementById('author-dialog-title').textContent, 'Fan One');
  assert.equal(h.doc.getElementById('author-dialog-friend').textContent, 'Accept');
  assert.equal(h.doc.getElementById('author-dialog-friend-decline').hidden, false);
  h.doc.getElementById('author-dialog-friend').click();
  await flush();
  assert.equal(h.doc.getElementById('author-dialog-friend').textContent, 'Friends');
  assert.equal(h.doc.getElementById('author-dialog-friend').disabled, true);

  h.doc.getElementById('author-dialog-back').click();
  await flush();
  assert.equal(h.doc.getElementById('author-dialog-title').textContent, 'Nhịp Sống Chậm');

  // Return to main view of Creator from Connections list: reloads saved tab content ('shorts') and moves focus from hidden Back button
  const backBtn = h.doc.getElementById('author-dialog-back');
  backBtn.focus();
  backBtn.click();
  await flush();
  assert.equal(backBtn.hidden, true);
  assert.equal(h.doc.activeElement, h.doc.getElementById('author-stat-followers-btn'));
  assert.equal(h.doc.getElementById('author-profile-shorts').children.length, 1);

  h.doc.getElementById('author-tab-posts').click();
  await flush();
  assert.equal(h.doc.getElementById('author-profile-posts').children.length, 2);

  // Switch to Shorts tab, click Short tile -> closes profile & opens Shorts
  h.doc.getElementById('author-tab-shorts').click();
  await flush();
  h.doc.getElementById('author-profile-shorts').children[0].click();
  await playback;
  await flush();
  assert.equal(playbackStarted, true);
  assert.equal(h.doc.getElementById('author-dialog').open, false);
  assert.equal(h.doc.getElementById('shorts-dialog').open, true);
  assert.equal(h.doc.getElementById('shorts-author').textContent, 'Nhịp Sống Chậm');

  // Reopen Creator profile from Shorts -> filtering Feed closes BOTH #author-dialog and #shorts-dialog
  h.doc.getElementById('shorts-author-button').click();
  await flush();
  assert.equal(h.doc.getElementById('author-dialog').open, true);
  h.doc.getElementById('author-dialog-filter').click();
  await flush();
  assert.equal(h.doc.getElementById('author-dialog').open, false);
  assert.equal(h.doc.getElementById('shorts-dialog').open, false);
  assert.equal(h.doc.getElementById('author-filter-chip').hidden, false);
});

test('feed following filter pill fetches following stream and USER_FOLLOWED activity opens actor profile', async () => {
  const meId = '11111111-1111-4111-8111-111111111111';
  const followedId = '22222222-2222-4222-8222-222222222222';
  const strangerId = '33333333-3333-4333-8333-333333333333';
  const allPost = {
    id: 'aaaa1111-1111-4111-8111-111111111111',
    author: { id: strangerId, displayName: 'Stranger' },
    body: 'Public post',
    createdAt: '2026-12-17T01:00:00Z',
    commentCount: 0,
    reactions: [],
    mine: false,
  };
  const followedPost = {
    id: 'bbbb2222-2222-4222-8222-222222222222',
    author: { id: followedId, displayName: 'Followed Friend' },
    body: 'Following post',
    createdAt: '2026-12-17T02:00:00Z',
    commentCount: 0,
    reactions: [],
    mine: false,
  };

  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url, init = {}) => {
      const method = (init.method || 'GET').toUpperCase();
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: { id: meId, displayName: 'Minh' }, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url === '/api/social/v1/activity/unread-count') {
        return jsonRes(200, { count: 1 });
      }
      if (url.startsWith('/api/social/v1/activity')) {
        return jsonRes(200, {
          unreadCount: 1,
          items: [{
            id: 'dddd1111-1111-4111-8111-111111111111',
            kind: 'USER_FOLLOWED',
            actorId: followedId,
            actorName: 'Followed Friend',
            createdAt: '2026-12-17T02:00:00Z',
            read: false,
          }],
        });
      }
      if (url === '/api/social/v1/posts' && method === 'POST') {
        return jsonRes(201, {
          id: 'eeeeeeee-1111-4111-8111-111111111111',
          author: { id: meId, displayName: 'Minh' },
          body: 'My new status while viewing Following',
          createdAt: '2026-12-17T04:00:00Z',
          commentCount: 0,
          reactions: [],
          mine: true,
        });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        const u = new URL(url, 'https://example.test');
        if (u.searchParams.get('following') === 'true') {
          return jsonRes(200, { items: [followedPost], nextCursor: null });
        }
        return jsonRes(200, { items: [allPost, followedPost], nextCursor: null });
      }
      if (url === `/api/social/v1/authors/${followedId}`) {
        return jsonRes(200, {
          userId: followedId,
          displayName: 'Followed Friend',
          postCount: 1,
          followerCount: 10,
          followingCount: 3,
          following: true,
          followedBy: true,
          friendshipStatus: 'NONE',
        });
      }
      return null;
    },
  });

  await signInHarness(h);
  assert.equal(h.doc.getElementById('feed-list').children.length, 2);

  // Switch Feed filter to Following & verify publishing own post does NOT inject into Following stream
  h.doc.getElementById('feed-filter-following').click();
  await flush();
  assert.equal(h.doc.getElementById('feed-list').children.length, 1);
  assert.equal(h.doc.getElementById('feed-list').children[0].dataset.postId, followedPost.id);

  h.doc.getElementById('post-body').value = 'My new status while viewing Following';
  h.doc.getElementById('post-submit').click();
  await flush();
  assert.equal(h.doc.getElementById('composer-status').dataset.statusKey, 'postPublishedFiltered');
  assert.equal(h.doc.getElementById('feed-list').children.length, 1);

  // Switch back to All
  h.doc.getElementById('feed-filter-all').click();
  await flush();
  assert.equal(h.doc.getElementById('feed-list').children.length, 2);

  // Open Activity list -> shows USER_FOLLOWED and opens actor profile on click
  const disc = h.doc.getElementById('activity-disclosure');
  disc.open = true;
  disc.dispatchEvent({ type: 'toggle' });
  await flush();
  const rows = h.doc.getElementById('activity-list').children;
  assert.equal(rows.length, 1);
  assert.match(rows[0].textContent, /Followed Friend started following you/);
  rows[0].click();
  await flush();
  assert.equal(h.doc.getElementById('author-dialog').open, true);
  assert.equal(h.doc.getElementById('author-dialog-title').textContent, 'Followed Friend');
});

test('author dialog gates Shorts when disabled, supports tablist keys, preserves connection follow focus, and returns focus safely', async () => {
  const meId = '11111111-1111-4111-8111-111111111111';
  const creatorId = '22222222-2222-4222-8222-222222222222';
  const fanId = '33333333-3333-4333-8333-333333333333';
  const normalPostId = 'aaaa1111-1111-4111-8111-111111111111';
  const shortPostId = 'bbbb2222-2222-4222-8222-222222222222';
  const shortMediaId = '44444444-4444-4444-8444-444444444444';
  const normalPost = {
    id: normalPostId,
    author: { id: creatorId, displayName: 'Creator A' },
    body: 'Regular text post',
    createdAt: '2026-12-17T01:00:00Z',
    commentCount: 0,
    reactions: [],
    mine: false,
  };
  const shortPost = {
    id: shortPostId,
    author: { id: creatorId, displayName: 'Creator A' },
    body: 'Short clip body',
    createdAt: '2026-12-17T02:00:00Z',
    commentCount: 0,
    reactions: [],
    mine: false,
    video: { url: `/api/v1/feed/videos/${shortMediaId}`, mimeType: 'video/mp4', durationMs: 12000 },
  };
  let shortVideosVisible = false;
  let resolveFollow;

  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url, init = {}) => {
      const method = (init.method || 'GET').toUpperCase();
      if (url === '/api/social/v1/config') {
        return jsonRes(200, { webEnabled: true, shortVideosVisible, videoUploadsEnabled: true, announcement: null });
      }
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: { id: meId, displayName: 'Minh' }, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        const u = new URL(url, 'https://example.test');
        if (u.searchParams.get('authorId') === creatorId && u.searchParams.get('media') === 'SHORT_VIDEO') {
          return jsonRes(200, { items: [shortPost], nextCursor: null });
        }
        return jsonRes(200, { items: [normalPost, shortPost], nextCursor: null });
      }
      if (url === `/api/social/v1/posts/${shortPostId}`) {
        return jsonRes(200, shortPost);
      }
      if (url === `/api/social/v1/videos/${shortMediaId}`) {
        return new Response(new Uint8Array([0, 1, 2]), { status: 200, headers: { 'Content-Type': 'video/mp4' } });
      }
      if (url === `/api/social/v1/authors/${creatorId}`) {
        return jsonRes(200, {
          userId: creatorId,
          displayName: 'Creator A',
          postCount: 2,
          followerCount: 4,
          followingCount: 1,
          following: false,
          followedBy: false,
          friendshipStatus: 'NONE',
        });
      }
      if (url.startsWith(`/api/social/v1/authors/${creatorId}/followers`)) {
        return jsonRes(200, {
          items: [{ userId: fanId, displayName: 'Fan Two', following: false }],
          nextCursor: null,
        });
      }
      if (url === `/api/social/v1/authors/${fanId}/follow` && method === 'PUT') {
        return new Promise((resolve) => {
          resolveFollow = () => resolve(jsonRes(200, { following: true, followerCount: 1 }));
        });
      }
      return null;
    },
  });

  h.windowStub.URL = { createObjectURL: () => 'blob:short-test', revokeObjectURL() {} };
  Object.assign(h.doc.getElementById('shorts-player'), {
    pause() {},
    load() {},
    async play() {},
  });

  await signInHarness(h);

  // 1) shortVideosVisible=false hides #author-profile-tabs & short tiles/posts
  const trigger = h.doc.getElementById(`post-${normalPostId}`).querySelector('.author-trigger');
  trigger.click();
  await flush();
  assert.equal(h.doc.getElementById('author-profile-tabs').hidden, true);
  assert.equal(h.doc.getElementById('author-tab-shorts').hidden, true);
  assert.equal(h.doc.getElementById('author-profile-posts').children.length, 1);

  // Native cancel + close cleans up and returns focus to trigger
  const dlg = h.doc.getElementById('author-dialog');
  dlg.dispatchEvent({ type: 'cancel' });
  dlg.close();
  await flush();
  assert.equal(h.doc.getElementById('author-profile-posts').children.length, 0);
  assert.ok(h.doc.activeElement === trigger, 'author dialog close returns focus to trigger');

  // 2) Re-enable shortVideosVisible via config refresh and reopen profile
  shortVideosVisible = true;
  h.windowStub.dispatchEvent(new Event('focus'));
  h.doc.hidden = false;
  h.doc.dispatchEvent({ type: 'visibilitychange' });
  await flush();
  await flush();
  trigger.click();
  await flush();
  assert.equal(h.doc.getElementById('author-profile-tabs').hidden, false);
  assert.equal(h.doc.getElementById('author-tab-shorts').hidden, false);

  // Keyboard ArrowRight / ArrowLeft on #author-profile-tabs switches tabs and moves focus
  const tabsEl = h.doc.getElementById('author-profile-tabs');
  h.doc.getElementById('author-tab-posts').focus();
  tabsEl.dispatchEvent({ type: 'keydown', key: 'ArrowRight', preventDefault() {} });
  await flush();
  assert.equal(h.doc.getElementById('author-tab-shorts').getAttribute('aria-selected'), 'true');
  assert.ok(h.doc.activeElement === h.doc.getElementById('author-tab-shorts'), 'ArrowRight focuses author-tab-shorts');
  assert.equal(h.doc.getElementById('author-profile-shorts').children.length, 1);

  tabsEl.dispatchEvent({ type: 'keydown', key: 'ArrowLeft', preventDefault() {} });
  await flush();
  assert.equal(h.doc.getElementById('author-tab-posts').getAttribute('aria-selected'), 'true');
  assert.ok(h.doc.activeElement === h.doc.getElementById('author-tab-posts'), 'ArrowLeft focuses author-tab-posts');

  // 3) Inline connection follow preserves focus across list rebuild using aria-busy
  h.doc.getElementById('author-stat-followers-btn').click();
  await flush();
  const initialFollowBtn = h.doc.getElementById('author-connections-list').children[0].querySelector('.author-connection-follow');
  initialFollowBtn.focus();
  initialFollowBtn.click();
  const busyBtn = h.doc.getElementById('author-connections-list').children[0].querySelector('.author-connection-follow');
  assert.equal(busyBtn.disabled, false);
  assert.equal(busyBtn.getAttribute('aria-busy'), 'true');
  assert.ok(h.doc.activeElement === busyBtn, 'busy follow button retains focus across rebuild');
  resolveFollow();
  await flush();
  const doneBtn = h.doc.getElementById('author-connections-list').children[0].querySelector('.author-connection-follow');
  assert.equal(doneBtn.getAttribute('aria-busy'), 'false');
  assert.equal(doneBtn.getAttribute('aria-pressed'), 'true');
  assert.ok(h.doc.activeElement === doneBtn, 'completed follow button retains focus across rebuild');

  // 4) Clicking Short tile closes #author-dialog, opens #shorts-dialog, and closing #shorts-dialog restores focus to connected trigger
  h.doc.getElementById('author-dialog-back').click();
  await flush();
  tabsEl.dispatchEvent({ type: 'keydown', key: 'End', preventDefault() {} });
  await flush();
  const shortTile = h.doc.getElementById('author-profile-shorts').children[0];
  shortTile.click();
  await flush();
  assert.equal(h.doc.getElementById('author-dialog').open, false);
  assert.equal(h.doc.getElementById('shorts-dialog').open, true);
  h.doc.getElementById('shorts-close').click();
  await flush();
  assert.equal(h.doc.getElementById('shorts-dialog').open, false);
  assert.ok(h.doc.activeElement === trigger, 'closing Shorts after tile launch returns focus to connected trigger');
});

test('B-10: #post-<uuid> permalinks fetch posts outside the first page, reuse loaded posts, and report unavailable targets', async () => {
  const me = { id: '11111111-1111-4111-8111-111111111111', displayName: 'An Nguyen' };
  const firstPagePost = {
    id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
    author: me,
    body: 'First page post',
    createdAt: '2026-12-01T10:00:00Z',
    reactions: [],
    commentCount: 0,
    mine: true,
  };
  const deepPost = {
    id: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb',
    author: { id: '22222222-2222-4222-8222-222222222222', displayName: 'Binh Tran' },
    body: 'Post outside the first page',
    createdAt: '2026-12-01T08:00:00Z',
    reactions: [],
    commentCount: 0,
  };
  const missingId = 'cccccccc-cccc-4ccc-8ccc-cccccccccccc';
  const requests = [];
  const h = makeHarness({
    hash: `#post-${deepPost.id}`,
    handler: async (url) => {
      requests.push(url);
      if (url === '/api/social/v1/session/restore') {
        return jsonRes(200, { user: me, accessToken: 'session-access', refreshToken: 'session-refresh', accessTokenExpiresIn: 900 });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, { items: [firstPagePost], nextCursor: null });
      }
      if (url === `/api/social/v1/posts/${deepPost.id}`) return jsonRes(200, deepPost);
      if (url === `/api/social/v1/posts/${missingId}`) return jsonRes(404, { error: { code: 'NOT_FOUND' } });
      return null;
    },
  });
  await h.ready;
  await flush();
  await flush();

  // 1) Boot permalink for a post outside the first page fetches /posts/{id}, shows and scrolls to it.
  assert.equal(requests.filter((url) => url === `/api/social/v1/posts/${deepPost.id}`).length, 1, 'deep permalink must fetch /posts/{id}');
  const deepCard = h.doc.getElementById(`post-${deepPost.id}`);
  assert.ok(deepCard, 'deep-linked post card renders in the feed');
  assert.ok(deepCard.classList.contains('is-linked-post'));
  assert.ok(deepCard.scrolledIntoViewOpts);
  const feedList = h.doc.getElementById('feed-list');
  assert.equal(feedList.children.length, 2, 'fetched post is added without dropping the first page');
  assert.equal(feedList.children[0], deepCard, 'fetched permalink target is shown first');
  assert.equal(h.doc.getElementById(`post-${firstPagePost.id}`).parentElement, feedList);

  // 2) A permalink to an already-loaded post highlights it in place with no extra request.
  h.windowStub.location.hash = `#post-${firstPagePost.id}`;
  h.windowStub.dispatchEvent(new Event('hashchange'));
  await flush();
  await flush();
  const firstCard = h.doc.getElementById(`post-${firstPagePost.id}`);
  assert.ok(firstCard.classList.contains('is-linked-post'));
  assert.equal(deepCard.classList.contains('is-linked-post'), false);
  assert.equal(
    requests.filter((url) => url === `/api/social/v1/posts/${firstPagePost.id}`).length,
    0,
    'already-loaded posts use the in-memory card',
  );

  // 3) Unknown permalink: the feed stays intact and the status explains the dead link.
  h.windowStub.location.hash = `#post-${missingId}`;
  h.windowStub.dispatchEvent(new Event('hashchange'));
  await flush();
  await flush();
  assert.equal(requests.filter((url) => url === `/api/social/v1/posts/${missingId}`).length, 1);
  assert.equal(h.doc.getElementById('feed-status').dataset.statusKey, 'postLinkUnavailable');
  assert.ok(h.doc.getElementById(`post-${firstPagePost.id}`), 'existing feed stays rendered after a dead permalink');
  assert.ok(h.doc.getElementById(`post-${deepPost.id}`));

  // 4) Returning to a loaded deep permalink clears the unavailable notice without re-fetching.
  h.windowStub.location.hash = `#post-${deepPost.id}`;
  h.windowStub.dispatchEvent(new Event('hashchange'));
  await flush();
  assert.equal(h.doc.getElementById('feed-status').dataset.statusKey, '');
  assert.ok(h.doc.getElementById(`post-${deepPost.id}`).classList.contains('is-linked-post'));
  assert.equal(
    requests.filter((url) => url === `/api/social/v1/posts/${deepPost.id}`).length,
    1,
    'loaded deep target is highlighted without re-fetching',
  );
});

test('feed posts and comments show localized relative times with absolute tooltips and update on language switch', async (t) => {
  const user = { id: '11111111-1111-4111-8111-111111111111', displayName: 'Minh Anh' };
  const postId = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa';
  const commentId = 'cccccccc-cccc-4ccc-8ccc-cccccccccccc';
  const now = Date.parse('2026-12-19T12:00:00Z');
  t.mock.method(Date, 'now', () => now);
  const postCreatedAt = new Date(now - 5 * 60_000).toISOString();
  const commentCreatedAt = new Date(now - 2 * 60 * 60_000).toISOString();
  const post = {
    id: postId, author: user, body: 'Fresh post', image: null, video: null,
    createdAt: postCreatedAt, editedAt: null, commentCount: 1, reactions: [], mine: true,
  };
  const comment = {
    id: commentId, postId, author: user, body: 'Fresh comment',
    createdAt: commentCreatedAt, editedAt: null, mine: true, reactions: [],
  };
  const h = makeHarness({
    handler: (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url.startsWith('/api/social/v1/posts?')) return jsonRes(200, { items: [post], nextCursor: null });
      if (url.startsWith(`/api/social/v1/posts/${postId}/comments`)) {
        return jsonRes(200, { items: [comment], nextCursor: null });
      }
      return null;
    },
  });
  await signInHarness(h);
  const card = h.doc.getElementById(`post-${postId}`);
  assert.ok(card);
  const postTime = card.querySelector('.post-header .post-time');
  assert.equal(postTime.textContent, '5 phút trước');
  assert.equal(postTime.dateTime, postCreatedAt);
  assert.equal(postTime.getAttribute('datetime'), postCreatedAt);
  assert.equal(postTime.title, formatAbsoluteTime(postCreatedAt, 'vi'));
  assert.equal(postTime.getAttribute('title'), formatAbsoluteTime(postCreatedAt, 'vi'));
  assert.equal(postTime.getAttribute('aria-label'), null);
  assert.equal(postTime.parentElement.querySelector('.post-time-full').textContent, formatAbsoluteTime(postCreatedAt, 'vi'));

  card.querySelector('[data-action="comments"]').click();
  await flush();
  await flush();
  const commentTime = card.querySelector('.comment-card .post-time');
  assert.ok(commentTime);
  assert.equal(commentTime.textContent, '2 giờ trước');
  assert.equal(commentTime.title, formatAbsoluteTime(commentCreatedAt, 'vi'));
  assert.equal(commentTime.getAttribute('aria-label'), null);
  assert.equal(commentTime.parentElement.querySelector('.post-time-full').textContent, formatAbsoluteTime(commentCreatedAt, 'vi'));
  assert.equal(commentTime.getAttribute('datetime'), commentCreatedAt);

  h.doc.getElementById('lang-en-button').click();
  await flush();
  assert.equal(postTime.textContent, '5m ago');
  assert.equal(postTime.title, formatAbsoluteTime(postCreatedAt, 'en'));
  assert.equal(postTime.getAttribute('aria-label'), null);
  assert.equal(postTime.parentElement.querySelector('.post-time-full').textContent, formatAbsoluteTime(postCreatedAt, 'en'));
  assert.equal(postTime.getAttribute('datetime'), postCreatedAt);
  const commentTimeEn = card.querySelector('.comment-card .post-time');
  assert.equal(commentTimeEn.textContent, '2h ago');
  assert.equal(commentTimeEn.title, formatAbsoluteTime(commentCreatedAt, 'en'));
  assert.equal(commentTimeEn.getAttribute('aria-label'), null);
  assert.equal(commentTimeEn.parentElement.querySelector('.post-time-full').textContent, formatAbsoluteTime(commentCreatedAt, 'en'));
});

test('sign-out from the header and the Account dialog asks for confirmation, keeps the session on cancel, and signs out only when confirmed', async () => {
  const user = { id: '11111111-1111-1111-1111-111111111111', displayName: 'An Nguyen' };
  let logoutCalls = 0;
  const h = makeHarness({
    handler: async (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url === '/api/social/v1/session/logout') {
        logoutCalls += 1;
        return new Response(null, { status: 204 });
      }
      if (url.startsWith('/api/social/v1/posts?')) return jsonRes(200, { items: [], nextCursor: null });
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, {
          id: user.id, displayName: user.displayName, email: 'an@example.test', emailVerified: true,
          phone: null, passwordSet: true, bio: '',
        });
      }
      if (url === '/api/social/v1/account/identities') return jsonRes(200, { identities: [] });
      if (url === '/api/social/v1/chat/friends/active') return jsonRes(200, { online: [], offline: [], incomingCount: 0 });
      if (url === '/api/social/v1/notes') return jsonRes(200, { serverNow: new Date().toISOString(), own: null, notes: [] });
      return null;
    },
  });
  await h.ready;
  const signIn = async () => {
    h.doc.getElementById('login-identifier').value = 'an@example.test';
    h.doc.getElementById('login-password').value = 'pass-123';
    h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
    await flush();
  };
  await signIn();
  const dlg = h.doc.getElementById('confirm-dialog');
  const ok = h.doc.getElementById('confirm-dialog-ok');
  const cancel = h.doc.getElementById('confirm-dialog-cancel');
  const msg = h.doc.getElementById('confirm-dialog-message');
  const session = h.doc.getElementById('session-panel');
  const signedOut = h.doc.getElementById('signed-out-panel');
  const accountDialog = h.doc.getElementById('account-dialog');
  const accountLogout = h.doc.getElementById('account-logout-button');
  assert.ok(accountLogout, 'Account dialog exposes a dedicated sign-out action');
  assert.equal(accountLogout.textContent.trim(), 'Đăng xuất');
  assert.equal(accountLogout.closest('.account-signout') !== null, true, 'sign-out is a clearly separated Account dialog section');

  // Header button opens the confirm step first; cancelling leaves the session intact.
  h.doc.getElementById('logout-button').click();
  await flush();
  assert.equal(dlg.open, true);
  assert.equal(msg.textContent, 'Đăng xuất khỏi tài khoản trên trình duyệt này?');
  assert.equal(ok.textContent, 'Đăng xuất');
  assert.equal(cancel.textContent, 'Hủy');
  assert.equal(logoutCalls, 0);
  assert.equal(session.hidden, false);
  cancel.click();
  await flush();
  assert.equal(dlg.open, false);
  assert.equal(logoutCalls, 0);
  assert.equal(session.hidden, false);
  assert.equal(signedOut.hidden, true);

  // Account dialog action opens the same confirm step; Escape (cancel event) keeps the session and the Account dialog.
  h.doc.getElementById('session-user-pill').click();
  await flush();
  assert.equal(accountDialog.open, true);
  accountLogout.click();
  await flush();
  assert.equal(dlg.open, true);
  assert.equal(accountDialog.open, true);
  dlg.dispatchEvent({ type: 'cancel' });
  await flush();
  assert.equal(dlg.open, false);
  assert.equal(logoutCalls, 0);
  assert.equal(session.hidden, false);
  assert.equal(accountDialog.open, true, 'cancelling sign-out returns to the Account dialog');

  // English labels follow the active language, and confirming clears the session once.
  h.doc.getElementById('lang-en-button').click();
  await flush();
  assert.equal(accountLogout.textContent.trim(), 'Sign out');
  accountLogout.click();
  await flush();
  assert.equal(dlg.open, true);
  assert.equal(msg.textContent, 'Sign out of your account in this browser?');
  assert.equal(ok.textContent, 'Sign out');
  assert.equal(cancel.textContent, 'Cancel');
  assert.equal(logoutCalls, 0);
  ok.click();
  await flush();
  assert.equal(dlg.open, false);
  assert.equal(accountDialog.open, false, 'confirmed sign-out closes the Account dialog');
  assert.equal(logoutCalls, 1);
  assert.equal(session.hidden, true);
  assert.equal(signedOut.hidden, false);
  assert.equal(h.doc.getElementById('login-status').dataset.statusKey, 'signedOut');

  // The English desktop header path also confirms before signing out.
  await signIn();
  assert.equal(session.hidden, false);
  h.doc.getElementById('logout-button').click();
  await flush();
  assert.equal(dlg.open, true);
  assert.equal(msg.textContent, 'Sign out of your account in this browser?');
  assert.equal(ok.textContent, 'Sign out');
  cancel.click();
  await flush();
  assert.equal(session.hidden, false, 'cancelled header sign-out keeps the session');
  assert.equal(logoutCalls, 1);
  h.doc.getElementById('logout-button').click();
  await flush();
  ok.click();
  await flush();
  assert.equal(dlg.open, false);
  assert.equal(logoutCalls, 2);
  assert.equal(session.hidden, true);
  assert.equal(signedOut.hidden, false);
});

test('signing in stores only a boolean signed-in hint, signing out clears it, and signed-out login still works', async () => {
  const user = { id: '11111111-1111-4111-8111-111111111111', displayName: 'Minh Anh', avatarUrl: null };
  const h = makeHarness({
    handler: (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user, accessToken: 'fixture-access', refreshToken: 'fixture-refresh', accessTokenExpiresIn: 900 });
      }
      if (url === '/api/social/v1/session/logout') return jsonRes(204, null);
      if (url.startsWith('/api/social/v1/posts?')) return jsonRes(200, { items: [], nextCursor: null });
      if (url === '/api/social/v1/notes') return jsonRes(200, { notesEnabled: false, selfNote: null, notes: [] });
      return null;
    },
  });
  await h.ready;
  assert.equal(h.storage.length, 0, 'signed-out boot writes no storage');
  await signInHarness(h);
  assert.equal(h.doc.getElementById('workspace').hidden, false);
  assert.deepEqual(h.storage.entries(), [['social.signedInHint', '1']], 'only the boolean hint is persisted');
  const serialized = JSON.stringify(h.storage.entries());
  for (const secret of [user.id, user.displayName, 'fixture-access', 'fixture-refresh', 'one@example.com', 'pass-one']) {
    assert.ok(!serialized.includes(secret), `signed-in hint storage must not contain ${secret}`);
  }

  await confirmSignOut(h);
  assert.equal(h.doc.getElementById('workspace').hidden, true);
  assert.equal(h.doc.getElementById('workspace-skeleton').hidden, true);
  assert.equal(h.doc.getElementById('signed-out-panel').hidden, false);
  assert.equal(h.storage.getItem('social.signedInHint'), null, 'logout clears the signed-in hint');
  assert.equal(h.storage.length, 0);

  await signInHarness(h);
  assert.equal(h.doc.getElementById('workspace').hidden, false);
  assert.equal(h.storage.getItem('social.signedInHint'), '1', 'a later signed-out login sets the hint again');
});

test('signed-in hint paints the workspace skeleton before restore and never the welcome shell', async () => {
  const pending = Promise.withResolvers();
  const storage = createStorage();
  storage.setItem('social.signedInHint', '1');
  const h = makeHarness({
    storage,
    preInit: (doc) => doc.documentElement.setAttribute('data-signed-in-hint', ''),
    handler: (url) => {
      if (url === '/api/social/v1/session/restore') return pending.promise;
      if (url.startsWith('/api/social/v1/posts?')) return jsonRes(200, { items: [], nextCursor: null });
      if (url === '/api/social/v1/notes') return jsonRes(200, { notesEnabled: false, selfNote: null, notes: [] });
      return null;
    },
  });
  const el = (id) => h.doc.getElementById(id);
  await flush();
  assert.equal(el('welcome').hidden, true);
  assert.equal(el('social-loading').hidden, true);
  assert.equal(el('workspace').hidden, false);
  assert.equal(el('workspace-skeleton').hidden, false);
  assert.equal(el('signed-out-panel').hidden, true);
  assert.equal(el('session-panel').hidden, true);
  assert.equal(el('composer-panel').hidden, true);
  assert.equal(el('feed-panel').hidden, true);
  assert.equal(el('session-user').textContent, '');
  assert.equal(el('workspace-skeleton').textContent.trim(), '', 'skeleton carries no user or private data');
  assert.equal(h.doc.documentElement.hasAttribute('data-signed-in-hint'), true,
    'the hint attribute stays on <html> until restore settles the shell');
  assert.equal(el('header-nav-tabs').getAttribute('inert'), '', 'pre-restore header tabs stay inert');
  assert.equal(el('header-nav-tabs').getAttribute('aria-hidden'), 'true');
  assert.equal(el('session-panel').getAttribute('inert'), '', 'pre-restore session slot stays inert');

  pending.resolve(jsonRes(200, {
    user: { id: '11111111-1111-4111-8111-111111111111', displayName: 'Minh Anh', avatarUrl: null },
    accessToken: 'restored-access', refreshToken: 'restored-refresh', accessTokenExpiresIn: 900,
  }));
  await h.ready;
  await flush();
  assert.equal(h.doc.documentElement.hasAttribute('data-signed-in-hint'), false, 'restore removes the hint attribute');
  assert.equal(el('welcome').hidden, true);
  assert.equal(el('workspace').hidden, false);
  assert.equal(el('workspace-skeleton').hidden, true);
  assert.equal(el('session-panel').hidden, false);
  assert.equal(el('session-panel').getAttribute('inert'), null);
  assert.equal(el('header-nav-tabs').getAttribute('inert'), null);
  assert.equal(el('session-user').textContent, 'Minh Anh');
  assert.deepEqual(storage.entries(), [['social.signedInHint', '1']], 'restore keeps the hint boolean-only');
});

for (const [label, makeResponse] of [
  ['204 no content', () => new Response(null, { status: 204 })],
  ['401 unauthorized', () => jsonRes(401, { error: { code: 'UNAUTHORIZED' } })],
  ['404 not found', () => jsonRes(404, { error: { code: 'NOT_FOUND' } })],
]) {
  test(`stale signed-in hint clears on ${label} restore and paints the signed-out shell`, async () => {
    const storage = createStorage();
    storage.setItem('social.signedInHint', '1');
    const h = makeHarness({ storage, handler: (url) => (url.endsWith('/session/restore') ? makeResponse() : null) });
    await h.ready;
    await flush();
    const el = (id) => h.doc.getElementById(id);
    assert.equal(storage.getItem('social.signedInHint'), null);
    assert.equal(h.doc.documentElement.hasAttribute('data-signed-in-hint'), false, `${label}: hint attribute clears on restore failure`);
    assert.equal(el('welcome').hidden, false);
    assert.equal(el('signed-out-panel').hidden, false);
    assert.equal(el('social-loading').hidden, true);
    assert.equal(el('workspace').hidden, true);
    assert.equal(el('workspace-skeleton').hidden, true);
    assert.equal(
      el('welcome-social-preview').getAttribute('srcset'),
      '/assets/social-preview-vi-light-640.webp 640w, /assets/social-preview-vi-light-960.webp 960w, /assets/social-preview-vi-light.webp 1600w',
    );
  });
}

test('signed-in hint clears and the unavailable panel shows when config is disabled', async () => {
  const storage = createStorage();
  storage.setItem('social.signedInHint', '1');
  const h = makeHarness({ storage, config: { webEnabled: false, videoUploadsEnabled: false, announcement: null } });
  await h.ready;
  await flush();
  const el = (id) => h.doc.getElementById(id);
  assert.equal(storage.getItem('social.signedInHint'), null);
  assert.equal(el('welcome').hidden, false);
  assert.equal(el('unavailable-panel').hidden, false);
  assert.equal(el('unavailable-body').dataset.statusKey, 'socialDisabled');
  assert.equal(el('signed-out-panel').hidden, true);
  assert.equal(el('workspace').hidden, true);
  assert.equal(el('workspace-skeleton').hidden, true);
  assert.equal(h.requests.filter((r) => r.url.endsWith('/session/restore')).length, 0);
});

test('signed-in hint clears and the unavailable panel shows when config is unavailable', async () => {
  const storage = createStorage();
  storage.setItem('social.signedInHint', '1');
  const h = makeHarness({
    storage,
    handler: (url) => (url === '/api/social/v1/config' ? jsonRes(500, { error: { code: 'INTERNAL_ERROR' } }) : null),
  });
  await h.ready;
  await flush();
  const el = (id) => h.doc.getElementById(id);
  assert.equal(storage.getItem('social.signedInHint'), null);
  assert.equal(el('welcome').hidden, false);
  assert.equal(el('unavailable-panel').hidden, false);
  assert.equal(el('unavailable-body').dataset.statusKey, 'configUnavailable');
  assert.equal(el('signed-out-panel').hidden, true);
  assert.equal(el('workspace').hidden, true);
  assert.equal(el('workspace-skeleton').hidden, true);
  assert.equal(h.requests.filter((r) => r.url.endsWith('/session/restore')).length, 0);
});

test('signed-in hint clears when a feature request reports SOCIAL_FEATURE_DISABLED', async () => {
  const storage = createStorage();
  storage.setItem('social.signedInHint', '1');
  let disabled = false;
  const user = { id: '11111111-1111-4111-8111-111111111111', displayName: 'Minh Anh', avatarUrl: null };
  const h = makeHarness({
    storage,
    handler: (url) => {
      if (url === '/api/social/v1/config') {
        return jsonRes(200, { webEnabled: !disabled, videoUploadsEnabled: !disabled, announcement: null });
      }
      if (url === '/api/social/v1/session/restore') {
        return jsonRes(200, { user, accessToken: 'access', refreshToken: 'refresh', accessTokenExpiresIn: 900 });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        if (disabled) return jsonRes(403, { error: { code: 'SOCIAL_FEATURE_DISABLED' } });
        return jsonRes(200, { items: [], nextCursor: null });
      }
      if (url === '/api/social/v1/notes') {
        if (disabled) return jsonRes(403, { error: { code: 'SOCIAL_FEATURE_DISABLED' } });
        return jsonRes(200, { notesEnabled: false, selfNote: null, notes: [] });
      }
      return null;
    },
  });
  await h.ready;
  await flush();
  assert.equal(storage.getItem('social.signedInHint'), '1');
  assert.equal(h.doc.getElementById('workspace').hidden, false);
  disabled = true;
  h.doc.getElementById('refresh-button').click();
  await flush();
  await flush();
  assert.equal(storage.getItem('social.signedInHint'), null);
  assert.equal(h.doc.getElementById('workspace').hidden, true);
  assert.equal(h.doc.getElementById('workspace-skeleton').hidden, true);
  assert.equal(h.doc.getElementById('welcome').hidden, false);
  assert.equal(h.doc.getElementById('unavailable-panel').hidden, false);
});

test('signed-in hint keeps the workspace skeleton past the restore display budget until restore settles', async () => {
  const pending = Promise.withResolvers();
  const storage = createStorage();
  storage.setItem('social.signedInHint', '1');
  const h = makeHarness({ storage, handler: (url) => (url.endsWith('/session/restore') ? pending.promise : null) });
  const el = (id) => h.doc.getElementById(id);
  try {
    await flush();
    await new Promise((resolve) => setTimeout(resolve, 1350));
    assert.equal(el('welcome').hidden, true);
    assert.equal(el('signed-out-panel').hidden, true);
    assert.equal(el('workspace').hidden, false);
    assert.equal(el('workspace-skeleton').hidden, false);
    assert.notEqual(el('login-status').dataset.statusKey, 'restoringSession');
  } finally {
    pending.resolve(new Response(null, { status: 204 }));
    await h.ready;
  }
  await flush();
  assert.equal(storage.getItem('social.signedInHint'), null);
  assert.equal(el('welcome').hidden, false);
  assert.equal(el('signed-out-panel').hidden, false);
  assert.equal(el('workspace').hidden, true);
  assert.equal(el('workspace-skeleton').hidden, true);
});

test('session expiry after a hinted reload clears the signed-in hint', async () => {
  const storage = createStorage();
  storage.setItem('social.signedInHint', '1');
  let expire = false;
  const user = { id: '11111111-1111-4111-8111-111111111111', displayName: 'Minh Anh', avatarUrl: null };
  const h = makeHarness({
    storage,
    handler: (url) => {
      if (url === '/api/social/v1/session/restore') {
        return jsonRes(200, { user, accessToken: 'access', refreshToken: 'refresh', accessTokenExpiresIn: 900 });
      }
      if (url === '/api/social/v1/session/refresh') return jsonRes(401, { error: { code: 'UNAUTHORIZED' } });
      if (url.startsWith('/api/social/v1/posts?')) {
        return expire ? jsonRes(401, { error: { code: 'UNAUTHORIZED' } }) : jsonRes(200, { items: [], nextCursor: null });
      }
      if (url === '/api/social/v1/notes') {
        return expire ? jsonRes(401, { error: { code: 'UNAUTHORIZED' } }) : jsonRes(200, { notesEnabled: false, selfNote: null, notes: [] });
      }
      return null;
    },
  });
  await h.ready;
  await flush();
  assert.equal(storage.getItem('social.signedInHint'), '1');
  expire = true;
  h.doc.getElementById('refresh-button').click();
  await flush();
  await flush();
  assert.equal(storage.getItem('social.signedInHint'), null);
  assert.equal(h.doc.getElementById('welcome').hidden, false);
  assert.equal(h.doc.getElementById('signed-out-panel').hidden, false);
  assert.equal(h.doc.getElementById('workspace').hidden, true);
  assert.equal(h.doc.getElementById('login-status').dataset.statusKey, 'sessionExpired');
});

test('signed-in hint keeps the hidden welcome preview inert until the signed-out shell can show', async () => {
  const pending = Promise.withResolvers();
  const storage = createStorage();
  storage.setItem('social.signedInHint', '1');
  const h = makeHarness({ storage, handler: (url) => (url.endsWith('/session/restore') ? pending.promise : null) });
  const preview = () => h.doc.getElementById('welcome-social-preview');
  await flush();
  const initialSrcset = '/assets/social-preview-vi-light-640.webp 640w, /assets/social-preview-vi-light-960.webp 960w, /assets/social-preview-vi-light.webp 1600w';
  assert.equal(preview().getAttribute('srcset'), initialSrcset);
  h.doc.getElementById('lang-en-button').click();
  h.doc.getElementById('theme-toggle').click();
  assert.equal(h.doc.documentElement.getAttribute('data-theme'), 'dark');
  assert.equal(preview().getAttribute('srcset'), initialSrcset, 'hidden preview stays on the inert initial source while the hint is pending');
  pending.resolve(new Response(null, { status: 204 }));
  await h.ready;
  await flush();
  assert.equal(storage.getItem('social.signedInHint'), null);
  assert.equal(preview().getAttribute('src'), '/assets/social-preview-en-dark.webp');
  assert.equal(
    preview().getAttribute('srcset'),
    '/assets/social-preview-en-dark-640.webp 640w, /assets/social-preview-en-dark-960.webp 960w, /assets/social-preview-en-dark.webp 1600w',
  );
});

test('lazy features stay off the signed-out shell, load on demand before idle, then idle-warm the rest without duplicate CSS', async () => {
  const meId = '11111111-1111-4111-8111-111111111111';
  const otherId = '22222222-2222-4222-8222-222222222222';
  const postId = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa';
  const post = {
    id: postId,
    author: { id: otherId, displayName: 'Lan Nguyen', avatarUrl: null },
    body: 'Lazy feature smoke post',
    image: null, video: null,
    createdAt: '2026-12-20T07:00:00Z', editedAt: null,
    commentCount: 0, reactions: [], mine: false,
  };
  const requests = [];
  const h = makeHarness({
    deferIdle: true,
    handler: async (url, init = {}) => {
      requests.push({ url, method: init.method || 'GET' });
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: { id: meId, displayName: 'Minh Anh', avatarUrl: null },
          accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref',
        });
      }
      if (url.startsWith('/api/social/v1/posts?')) return jsonRes(200, { items: [post], nextCursor: null });
      if (url === '/api/social/v1/notes') return jsonRes(200, { serverNow: '2026-12-20T08:00:00Z', own: null, notes: [] });
      if (url === '/api/social/v1/chat/friends/active') return jsonRes(200, { online: [], offline: [], incomingCount: 0 });
      if (url === '/api/social/v1/chat/conversations') return jsonRes(200, []);
      if (url === '/api/social/v1/chat/sync') return jsonRes(200, { deltas: [], serverTime: '2026-12-20T08:00:00Z' });
      if (url === '/api/social/v1/activity/unread-count') return jsonRes(200, { count: 0 });
      if (url.startsWith('/api/social/v1/activity')) return jsonRes(200, { items: [], unreadCount: 0, nextCursor: null });
      if (url === `/api/social/v1/authors/${otherId}`) {
        return jsonRes(200, {
          userId: otherId, displayName: 'Lan Nguyen', avatarUrl: null, bio: 'Bio', postCount: 1,
          followerCount: 0, followingCount: 0, following: false, followedBy: false, friendshipStatus: 'NONE',
        });
      }
      if (url === `/api/social/v1/authors/${otherId}/posts?limit=9`) return jsonRes(200, { items: [post], nextCursor: null });
      if (url === '/api/social/v1/reports' && (init.method || 'GET') === 'POST') return jsonRes(201, { id: 'rep-1' });
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, { id: meId, phone: null, displayName: 'Minh Anh', avatarUrl: null, email: 'a@example.test', emailVerified: true, passwordSet: true, bio: '' });
      }
      if (url === '/api/social/v1/session/logout') return new Response(null, { status: 204 });
      if (url === '/api/social/v1/account/identities') return jsonRes(200, { identities: [] });
      if (url.startsWith('/api/social/v1/account/wallpaper')) return jsonRes(200, { preset: 'plum', dim: 0, imageUrl: null });
      return null;
    },
  });
  const styleLinks = () => Array.from(h.doc.querySelectorAll('link'))
    .filter((link) => link.getAttribute('rel') === 'stylesheet')
    .map((link) => link.getAttribute('href'));
  const lazyStyleLinks = () => Array.from(h.doc.querySelectorAll('link'))
    .filter((link) => link.hasAttribute('data-lazy-style'))
    .map((link) => link.getAttribute('data-lazy-style'));
  const LEGACY_STYLES = [
    '/assets/fonts/nexa-fonts.css', '/social/social.css', '/social/styles/shorts.css',
    '/social/styles/feed.css', '/social/styles/activity-banner.css', '/social/styles/dialogs.css',
    '/social/styles/navigation.css', '/social/styles/thread.css', '/social/styles/compact.css',
    '/social/styles/emoji-picker.css', '/social/styles/emoji-shortcuts.css', '/social/styles/media.css',
    '/social/styles/conversation.css', '/social/styles/groups.css', '/social/home.css',
    '/social/group-info.css', '/social/group-call.css', '/assets/app-color.css', '/social/chat-settings.css',
  ];

  await h.ready;
  await flush();
  assert.equal(h.doc.getElementById('welcome').hidden, false);
  assert.deepEqual(styleLinks(), [], 'the small DOM shim parses body only; no feature CSS link is injected signed out');
  assert.deepEqual(lazyStyleLinks(), []);
  assert.equal(h.idleCallbacks.length, 0, 'signed-out boot must not schedule idle prefetch');

  h.doc.getElementById('login-identifier').value = 'a@example.test';
  h.doc.getElementById('login-password').value = 'pass-123';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();
  assert.ok(h.doc.getElementById(`post-${postId}`), 'feed renders before heavy features');
  assert.equal(h.idleCallbacks.filter(Boolean).length, 1, 'sign-in queues one idle prefetch after the first feed page');
  assert.ok(!requests.some((r) => r.url === '/api/social/v1/notes'), 'notes stay lazy until needed or idle');
  assert.ok(!requests.some((r) => r.url === '/api/social/v1/chat/conversations'), 'chat inbox stays lazy until needed or idle');
  assert.deepEqual(lazyStyleLinks(), [], 'no feature CSS is injected before a feature or idle prefetch runs');
  assert.equal(h.doc.getElementById('notes-panel').hidden, true);
  assert.equal(h.doc.getElementById('messenger-workspace').hidden, true);

  // A click before idle must still open the feature and inject its stylesheet.
  h.doc.getElementById('nav-tab-shorts').click();
  await flush();
  assert.equal(h.doc.getElementById('shorts-dialog').open, true);
  assert.deepEqual(lazyStyleLinks(), ['/social/styles/shorts.css']);
  h.doc.getElementById('shorts-close').click();
  await flush();
  assert.equal(h.doc.getElementById('shorts-dialog').open, false);

  // Chat on demand loads the chat graph and its six feature stylesheets.
  h.doc.getElementById('nav-tab-chat').click();
  await flush();
  assert.equal(h.doc.getElementById('messenger-workspace').hidden, false);
  assert.equal(h.doc.getElementById('nav-tab-chat').getAttribute('aria-pressed'), 'true');
  assert.equal(lazyStyleLinks().length, 8);
  assert.ok(lazyStyleLinks().includes('/social/styles/thread.css'));
  assert.ok(lazyStyleLinks().includes('/social/group-call.css'));
  const LEGACY_LAZY_STYLES = [
    '/social/styles/shorts.css', '/social/styles/thread.css', '/social/styles/emoji-picker.css',
    '/social/styles/emoji-shortcuts.css', '/social/styles/groups.css', '/social/group-info.css',
    '/social/group-call.css', '/social/chat-settings.css',
  ];
  assert.deepEqual(lazyStyleLinks(), LEGACY_LAZY_STYLES, 'feature CSS keeps the legacy /social cascade order');

  // Back to Feed, then Account / Author / Report on demand.
  h.doc.getElementById('nav-tab-feed').click();
  await flush();
  assert.equal(h.doc.getElementById('messenger-workspace').hidden, true);
  h.doc.getElementById('session-user-pill').click();
  await flush();
  assert.equal(h.doc.getElementById('account-dialog').open, true);
  h.doc.getElementById('account-dialog-close').click();
  await flush();
  assert.equal(h.doc.getElementById('account-dialog').open, false);
  h.doc.getElementById(`post-${postId}`).querySelector('.author-trigger').click();
  await flush();
  assert.equal(h.doc.getElementById('author-dialog').open, true);
  assert.equal(h.doc.getElementById('author-dialog-title').textContent, 'Lan Nguyen');
  h.doc.getElementById('author-dialog-close').click();
  await flush();
  h.doc.getElementById(`post-${postId}`).querySelector('.post-more-trigger').click();
  h.doc.getElementById(`post-${postId}`).querySelector('[data-action="report"]').click();
  await flush();
  assert.equal(h.doc.getElementById('report-dialog').open, true);
  h.doc.getElementById('report-cancel').click();
  await flush();

  // The deferred idle prefetch now runs; only notes still needs loading.
  assert.equal(h.doc.getElementById('notes-panel').hidden, true);
  h.runIdle();
  await flush();
  assert.equal(h.doc.getElementById('notes-panel').hidden, false);
  assert.ok(requests.some((r) => r.url === '/api/social/v1/notes'));
  assert.deepEqual(lazyStyleLinks(), LEGACY_LAZY_STYLES, 'idle prefetch does not duplicate or reorder CSS');
  assert.equal(Array.from(h.doc.querySelectorAll('link')).filter((l) => l.hasAttribute('data-lazy-style')).length, 8);
  h.doc.getElementById('logout-button').click();
  await flush();
  h.doc.getElementById('confirm-dialog-ok').click();
  await flush();
});

test('a #chat deep link loads the lazy chat module and opens Messages after sign-in', async () => {
  const meId = '11111111-1111-4111-8111-111111111111';
  const requests = [];
  const h = makeHarness({
    hash: '#chat',
    deferIdle: true,
    handler: async (url) => {
      requests.push(url);
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: { id: meId, displayName: 'Minh Anh', avatarUrl: null },
          accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref',
        });
      }
      if (url.startsWith('/api/social/v1/posts?')) return jsonRes(200, { items: [], nextCursor: null });
      if (url === '/api/social/v1/notes') return jsonRes(200, { serverNow: '2026-12-20T08:00:00Z', own: null, notes: [] });
      if (url === '/api/social/v1/chat/friends/active') return jsonRes(200, { online: [], offline: [], incomingCount: 0 });
      if (url === '/api/social/v1/chat/conversations') return jsonRes(200, []);
      if (url === '/api/social/v1/chat/sync') return jsonRes(200, { deltas: [], serverTime: '2026-12-20T08:00:00Z' });
      if (url === '/api/social/v1/activity/unread-count') return jsonRes(200, { count: 0 });
      if (url.startsWith('/api/social/v1/activity')) return jsonRes(200, { items: [], unreadCount: 0, nextCursor: null });
      if (url === '/api/social/v1/session/logout') return new Response(null, { status: 204 });
      return null;
    },
  });
  await h.ready;
  await flush();
  assert.equal(h.doc.getElementById('messenger-workspace').hidden, true, 'signed-out deep link stays inert');
  h.doc.getElementById('login-identifier').value = 'a@example.test';
  h.doc.getElementById('login-password').value = 'pass-123';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();
  assert.equal(h.doc.getElementById('messenger-workspace').hidden, false);
  assert.equal(h.doc.getElementById('nav-tab-chat').getAttribute('aria-pressed'), 'true');
  assert.equal(h.doc.getElementById('feed-panel').hidden, true);
  assert.ok(requests.includes('/api/social/v1/chat/conversations'));
  h.doc.getElementById('logout-button').click();
  await flush();
  h.doc.getElementById('confirm-dialog-ok').click();
  await flush();
});

test('lazy chat resets its view across account switches and canceled idle work does not leak the next session', async () => {
  const userA = { id: '11111111-1111-4111-8111-111111111111', displayName: 'Account A' };
  const userB = { id: '33333333-3333-4333-8333-333333333333', displayName: 'Account B' };
  const requests = [];
  let loginCount = 0;
  const h = makeHarness({
    deferIdle: true,
    handler: async (url, init = {}) => {
      requests.push({ url, method: init.method || 'GET' });
      if (url === '/api/social/v1/session/login') {
        loginCount += 1;
        return jsonRes(200, {
          user: loginCount === 1 ? userA : userB,
          accessToken: `acc-${loginCount}`, accessTokenExpiresIn: 3600, refreshToken: `ref-${loginCount}`,
        });
      }
      if (url === '/api/social/v1/session/logout') return new Response(null, { status: 204 });
      if (url.startsWith('/api/social/v1/posts?')) return jsonRes(200, { items: [], nextCursor: null });
      if (url === '/api/social/v1/notes') return jsonRes(200, { serverNow: '2026-12-20T08:00:00Z', own: null, notes: [] });
      if (url === '/api/social/v1/chat/friends/active') return jsonRes(200, { online: [], offline: [], incomingCount: 0 });
      if (url === '/api/social/v1/chat/conversations') return jsonRes(200, []);
      if (url === '/api/social/v1/chat/sync') return jsonRes(200, { deltas: [], serverTime: '2026-12-20T08:00:00Z' });
      if (url === '/api/social/v1/activity/unread-count') return jsonRes(200, { count: 0 });
      if (url.startsWith('/api/social/v1/activity')) return jsonRes(200, { items: [], unreadCount: 0, nextCursor: null });
      return null;
    },
  });
  await h.ready;
  await flush();
  const signIn = async (email) => {
    h.doc.getElementById('login-identifier').value = email;
    h.doc.getElementById('login-password').value = 'pass-123';
    h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
    await flush();
  };
  await signIn('a@example.test');
  // Open Chat on demand (idle prefetch was deferred).
  h.doc.getElementById('nav-tab-chat').click();
  await flush();
  assert.equal(h.doc.getElementById('messenger-workspace').hidden, false);
  assert.equal(h.doc.getElementById('session-user').textContent, 'Account A');

  // Sign out from the Chat view; pending idle work for A is canceled.
  h.doc.getElementById('logout-button').click();
  await flush();
  h.doc.getElementById('confirm-dialog-ok').click();
  await flush();
  assert.equal(h.doc.getElementById('messenger-workspace').hidden, true);
  assert.equal(h.doc.getElementById('workspace').hidden, true);
  assert.equal(h.doc.getElementById('welcome').hidden, false);
  h.runIdle();
  await flush();
  assert.ok(!requests.some((r) => r.url === '/api/social/v1/notes'), 'canceled idle prefetch must not run after logout');

  // The next account starts on Feed, not in A's open Chat workspace.
  await signIn('b@example.test');
  assert.equal(h.doc.getElementById('session-user').textContent, 'Account B');
  assert.equal(h.doc.getElementById('nav-tab-feed').getAttribute('aria-pressed'), 'true');
  assert.equal(h.doc.getElementById('feed-panel').hidden, false);
  assert.equal(h.doc.getElementById('messenger-workspace').hidden, true);
  const conversationsForB = requests.filter((r) => r.url === '/api/social/v1/chat/conversations').length;
  assert.ok(conversationsForB >= 1, 'chat re-syncs for the new account');
  // B's idle prefetch was queued again and loads notes/features cleanly.
  h.runIdle();
  await flush();
  assert.ok(requests.some((r) => r.url === '/api/social/v1/notes'));
  assert.equal(h.doc.getElementById('session-user').textContent, 'Account B');
  h.doc.getElementById('logout-button').click();
  await flush();
  h.doc.getElementById('confirm-dialog-ok').click();
  await flush();
});

function lazyPrefetchHandler(requests) {
  return async (url, init = {}) => {
    requests.push({ url, method: init.method || 'GET' });
    if (url === '/api/social/v1/session/login') {
      return jsonRes(200, {
        user: { id: '11111111-1111-4111-8111-111111111111', displayName: 'Minh Anh', avatarUrl: null },
        accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref',
      });
    }
    if (url.startsWith('/api/social/v1/posts?')) return jsonRes(200, { items: [], nextCursor: null });
    if (url === '/api/social/v1/notes') return jsonRes(200, { serverNow: '2026-12-20T08:00:00Z', own: null, notes: [] });
    if (url === '/api/social/v1/chat/friends/active') return jsonRes(200, { online: [], offline: [], incomingCount: 0 });
    if (url === '/api/social/v1/chat/conversations') return jsonRes(200, []);
    if (url === '/api/social/v1/chat/sync') return jsonRes(200, { deltas: [], serverTime: '2026-12-20T08:00:00Z' });
    if (url === '/api/social/v1/activity/unread-count') return jsonRes(200, { count: 0 });
    if (url.startsWith('/api/social/v1/activity')) return jsonRes(200, { items: [], unreadCount: 0, nextCursor: null });
    if (url === '/api/social/v1/account/me') {
      return jsonRes(200, {
        id: '11111111-1111-4111-8111-111111111111', phone: null, displayName: 'Minh Anh', avatarUrl: null,
        email: 'a@example.test', emailVerified: true, passwordSet: true, bio: '',
      });
    }
    if (url === '/api/social/v1/session/logout') return new Response(null, { status: 204 });
    if (url === '/api/social/v1/account/identities') return jsonRes(200, { identities: [] });
    if (url.startsWith('/api/social/v1/account/wallpaper')) return jsonRes(200, { preset: 'plum', dim: 0, imageUrl: null });
    if (url.startsWith('/api/social/v1/reports')) return jsonRes(200, { items: [], nextCursor: null });
    return null;
  };
}

function lazyStylesOf(doc) {
  return Array.from(doc.querySelectorAll('link'))
    .filter((link) => link.hasAttribute('data-lazy-style'))
    .map((link) => link.getAttribute('data-lazy-style'));
}

test('feed unread badge hydrates from a bounded summary without loading the Chat module', async () => {
  const requests = [];
  const base = lazyPrefetchHandler(requests);
  const hiddenConvId = '33333333-3333-4333-8333-333333333333';
  const storage = createStorage();
  storage.setItem(`nexachat.chat.removed.v1.11111111-1111-4111-8111-111111111111.${hiddenConvId}`, '5');
  let summaryCalls = 0;
  const handler = async (url, init) => {
    if (url === '/api/social/v1/chat/conversations?limit=50') {
      summaryCalls += 1;
      return jsonRes(200, [
        { id: 'c1', type: 'DIRECT', unreadCount: 3, muted: false, archived: false, lastMessage: { seq: 5 } },
        { id: 'c2', type: 'GROUP', unreadCount: 2, muted: true, archived: false, lastMessage: { seq: 9 } },
        { id: 'c3', type: 'GROUP', unreadCount: 4, muted: false, archived: true, lastMessage: { seq: 9 } },
        { id: hiddenConvId, type: 'DIRECT', unreadCount: 7, muted: false, archived: false, lastMessage: { seq: 4 } },
      ]);
    }
    return base(url, init);
  };
  const h = makeHarness({ deferIdle: true, storage, handler });
  await signInHarness(h);
  await flush();
  const badge = h.doc.getElementById('chat-unread-badge');
  assert.equal(badge.hidden, false, 'the feed badge reflects unmuted unread conversations');
  assert.equal(badge.textContent, '3');
  assert.ok(h.doc.title.startsWith('(3)'), 'the document title carries the unread count');
  assert.equal(summaryCalls, 1, 'the badge summary uses one bounded inbox read');
  assert.ok(!requests.some((r) => r.url === '/api/social/v1/chat/contacts'), 'Chat contacts stay lazy');
  assert.deepEqual(lazyStylesOf(h.doc), [], 'no Chat stylesheet or module loads for the badge');
  await confirmSignOut(h);
});

test('idle prefetch waits for the feed settle delay and an idle callback before warming every lazy feature', async () => {
  const requests = [];
  const h = makeHarness({ deferIdle: true, deferTimers: true, handler: lazyPrefetchHandler(requests) });
  await signInHarness(h);
  assert.ok(h.doc.getElementById('feed-panel'));
  assert.equal(h.timers.size, 1, 'sign-in arms exactly one settle timer after the first feed page');
  assert.equal(h.idleCallbacks.filter(Boolean).length, 0, 'no idle callback is requested while the feed is still settling');
  assert.deepEqual(lazyStylesOf(h.doc), [], 'no feature CSS loads before the settle + idle windows');
  assert.ok(!requests.some((r) => r.url === '/api/social/v1/notes'), 'notes stay lazy until idle');
  assert.ok(!requests.some((r) => r.url === '/api/social/v1/chat/conversations'), 'chat stays lazy until idle');

  h.runIdle();
  await flush();
  assert.equal(h.timers.size, 0);
  assert.ok(requests.some((r) => r.url === '/api/social/v1/notes'), 'notes warm in the idle window');
  assert.ok(!requests.some((r) => r.url === '/api/social/v1/chat/conversations'),
    'the idle wave never fetches the Chat inbox');
  assert.ok(!requests.some((r) => r.url === '/api/social/v1/chat/contacts'),
    'the idle wave never fetches Chat contacts');
  assert.deepEqual(lazyStylesOf(h.doc), ['/social/styles/shorts.css'],
    'the idle wave warms only the lightweight feature CSS (Chat stays on intent/click)');
  assert.equal(h.doc.getElementById('notes-panel').hidden, false);
  assert.equal(h.doc.getElementById('messenger-workspace').hidden, true);
  await confirmSignOut(h);
});

test('save-data, reduced-data and offline environments skip idle prefetch while explicit opens stay instant', async () => {
  const variants = [
    ['save-data', { navigator: { connection: { saveData: true } } }],
    ['reduced-data', { reducedData: true }],
    ['offline', { navigator: { onLine: false } }],
  ];
  for (const [label, options] of variants) {
    const requests = [];
    const h = makeHarness({ deferIdle: true, deferTimers: true, ...options, handler: lazyPrefetchHandler(requests) });
    await signInHarness(h);
    assert.equal(h.timers.size, 0, `${label}: no idle prefetch timer is armed`);
    h.runIdle();
    await flush();
    assert.ok(!requests.some((r) => r.url === '/api/social/v1/notes'), `${label}: notes are not prefetched`);
    assert.ok(!requests.some((r) => r.url === '/api/social/v1/chat/conversations'), `${label}: chat is not prefetched`);
    assert.deepEqual(lazyStylesOf(h.doc), [], `${label}: feature CSS stays lazy`);
    assert.equal(h.doc.getElementById('notes-panel').hidden, true);
    if (label === 'offline') {
      h.doc.getElementById('nav-tab-chat').dispatchEvent({ type: 'pointerenter' });
      await flush();
      assert.ok(!requests.some((r) => r.url === '/api/social/v1/chat/conversations'), 'offline intent prefetch is skipped');
    } else {
      h.doc.getElementById('nav-tab-shorts').click();
      await flush();
      assert.equal(h.doc.getElementById('shorts-dialog').open, true, `${label}: explicit click still opens Shorts`);
      assert.deepEqual(lazyStylesOf(h.doc), ['/social/styles/shorts.css']);
      h.doc.getElementById('shorts-close').click();
      await flush();
    }
    await confirmSignOut(h);
  }
});

test('constrained 3g or low-memory devices prefetch the lightweight set and leave Chat for intent', async () => {
  for (const [label, navigatorOverride] of [
    ['3g', { connection: { effectiveType: '3g' } }],
    ['2 GB memory', { deviceMemory: 2 }],
  ]) {
    const requests = [];
    const h = makeHarness({
      deferIdle: true, deferTimers: true, navigator: navigatorOverride, handler: lazyPrefetchHandler(requests),
    });
    await signInHarness(h);
    assert.equal(h.timers.size, 1, `${label}: idle wave is scheduled`);
    h.runIdle();
    await flush();
    assert.ok(requests.some((r) => r.url === '/api/social/v1/notes'), `${label}: notes belong to the priority set`);
    assert.deepEqual(lazyStylesOf(h.doc), ['/social/styles/shorts.css'], `${label}: only lightweight Shorts CSS warms`);
    assert.ok(!requests.some((r) => r.url === '/api/social/v1/chat/conversations'), `${label}: Chat is not eagerly prefetched`);
    assert.equal(h.doc.getElementById('messenger-workspace').hidden, true);

    h.doc.getElementById('nav-tab-chat').dispatchEvent({ type: 'pointerenter' });
    await flush();
    assert.ok(!requests.some((r) => r.url === '/api/social/v1/chat/conversations'),
      `${label}: intent prefetch loads the Chat module without fetching the inbox before Chat opens`);
    assert.ok(!requests.some((r) => r.url === '/api/social/v1/chat/contacts'),
      `${label}: intent prefetch loads Chat without fetching contacts before Chat opens`);
    const styles = lazyStylesOf(h.doc);
    assert.equal(styles.length, 8, `${label}: Shorts CSS + 7 Chat stylesheets load without duplicates`);
    assert.equal(styles.filter((href) => href === '/social/styles/shorts.css').length, 1);
    h.doc.getElementById('nav-tab-chat').click();
    await flush();
    assert.ok(requests.some((r) => r.url === '/api/social/v1/chat/conversations'),
      `${label}: opening Chat hydrates the inbox`);
    assert.equal(lazyStylesOf(h.doc).length, 8, `${label}: opening Chat reuses the warmed stylesheets`);
    await confirmSignOut(h);
  }
});

test('hidden documents cancel pending idle prefetch, skip stale callbacks and reschedule once visible', async () => {
  // Scenario A: hidden while the settle timer is still pending.
  const requestsA = [];
  const hA = makeHarness({ deferIdle: true, deferTimers: true, handler: lazyPrefetchHandler(requestsA) });
  await signInHarness(hA);
  assert.equal(hA.timers.size, 1);
  hA.doc.hidden = true;
  hA.doc.dispatchEvent({ type: 'visibilitychange' });
  assert.equal(hA.timers.size, 0, 'hiding cancels the pending settle timer');
  hA.runIdle();
  await flush();
  assert.ok(!requestsA.some((r) => r.url === '/api/social/v1/notes'), 'nothing prefetches while hidden');
  hA.doc.hidden = false;
  hA.doc.dispatchEvent({ type: 'visibilitychange' });
  await flush();
  assert.equal(hA.timers.size, 1, 'returning visible reschedules the settle timer');
  hA.runIdle();
  await flush();
  assert.ok(requestsA.some((r) => r.url === '/api/social/v1/notes'), 'prefetch completes after returning visible');
  assert.deepEqual(lazyStylesOf(hA.doc), ['/social/styles/shorts.css'], 'hidden-document flow warms only lightweight CSS');
  assert.ok(!requestsA.some((r) => r.url === '/api/social/v1/chat/conversations'));
  await confirmSignOut(hA);

  // Scenario B: hidden after the settle timer queued the idle callback.
  const requestsB = [];
  const hB = makeHarness({ deferIdle: true, handler: lazyPrefetchHandler(requestsB) });
  await signInHarness(hB);
  assert.equal(hB.idleCallbacks.filter(Boolean).length, 1, 'settle completed and one idle callback is queued');
  hB.doc.hidden = true;
  hB.doc.dispatchEvent({ type: 'visibilitychange' });
  assert.equal(hB.idleCallbacks.filter(Boolean).length, 0, 'hiding cancels the queued idle callback');
  hB.runIdle();
  await flush();
  assert.ok(!requestsB.some((r) => r.url === '/api/social/v1/notes'));
  hB.doc.hidden = false;
  hB.doc.dispatchEvent({ type: 'visibilitychange' });
  await flush();
  assert.equal(hB.idleCallbacks.filter(Boolean).length, 1, 'visible again queues a fresh idle callback');
  hB.runIdle();
  await flush();
  assert.ok(requestsB.some((r) => r.url === '/api/social/v1/notes'));
  await confirmSignOut(hB);

  // Scenario C: a stale idle callback fires while hidden and defers instead of prefetching.
  const requestsC = [];
  const hC = makeHarness({ deferIdle: true, handler: lazyPrefetchHandler(requestsC) });
  await signInHarness(hC);
  assert.equal(hC.idleCallbacks.filter(Boolean).length, 1);
  hC.doc.hidden = true;
  hC.runIdle();
  await flush();
  assert.ok(!requestsC.some((r) => r.url === '/api/social/v1/notes'), 'stale callback must not prefetch while hidden');
  hC.doc.hidden = false;
  hC.doc.dispatchEvent({ type: 'visibilitychange' });
  await flush();
  assert.equal(hC.idleCallbacks.filter(Boolean).length, 1, 'deferred prefetch reschedules after becoming visible');
  hC.runIdle();
  await flush();
  assert.ok(requestsC.some((r) => r.url === '/api/social/v1/notes'));
  await confirmSignOut(hC);
});

test('intent prefetch warms hovered, focused or touched features, binds listeners once and detaches on logout', async () => {
  const requests = [];
  const h = makeHarness({
    navigator: { connection: { saveData: true } },
    handler: lazyPrefetchHandler(requests),
  });
  const listenerCount = (id, type) => h.doc.getElementById(id)._listeners.get(type)?.size || 0;
  await signInHarness(h);
  assert.equal(h.timers.size, 0, 'save-data keeps the idle wave off');
  assert.equal(listenerCount('nav-tab-chat', 'pointerenter'), 1);
  assert.equal(listenerCount('nav-tab-chat', 'focus'), 1);
  assert.equal(listenerCount('nav-tab-chat', 'touchstart'), 1);
  assert.equal(listenerCount('nav-tab-shorts', 'focus'), 1);
  assert.equal(listenerCount('notes-panel', 'touchstart'), 1);
  assert.equal(listenerCount('session-user-pill', 'pointerenter'), 1);
  assert.equal(listenerCount('notes-compose', 'focus'), 1);

  // Hover warms the Chat module even though idle prefetch is disabled by
  // save-data, but must not fetch the inbox or contacts before Chat opens.
  h.doc.getElementById('nav-tab-chat').dispatchEvent({ type: 'pointerenter' });
  await flush();
  assert.equal(requests.filter((r) => r.url === '/api/social/v1/chat/conversations').length, 0,
    'hover intent loads Chat without inbox requests');
  assert.equal(requests.filter((r) => r.url === '/api/social/v1/chat/contacts').length, 0,
    'hover intent loads Chat without contacts requests');
  h.doc.getElementById('nav-tab-chat').dispatchEvent({ type: 'pointerenter' });
  h.doc.getElementById('nav-tab-chat').dispatchEvent({ type: 'focus' });
  h.doc.getElementById('nav-tab-chat').dispatchEvent({ type: 'touchstart' });
  await flush();
  assert.equal(lazyStylesOf(h.doc).filter((href) => href === '/social/styles/thread.css').length, 1,
    'repeated intent events reuse the single-flight Chat import and CSS');
  h.doc.getElementById('nav-tab-chat').click();
  await flush();
  const chatRequests = requests.filter((r) => r.url === '/api/social/v1/chat/conversations').length;
  assert.ok(chatRequests >= 1, 'opening Chat hydrates the inbox');
  assert.ok(requests.some((r) => r.url === '/api/social/v1/chat/contacts'), 'opening Chat loads contacts');
  h.doc.getElementById('nav-tab-chat').dispatchEvent({ type: 'pointerenter' });
  await flush();
  assert.equal(requests.filter((r) => r.url === '/api/social/v1/chat/conversations').length, chatRequests,
    'later intent events do not duplicate inbox requests');

  // Focus warms Shorts; touchstart warms Notes.
  h.doc.getElementById('nav-tab-shorts').dispatchEvent({ type: 'focus' });
  await flush();
  assert.equal(lazyStylesOf(h.doc).filter((href) => href === '/social/styles/shorts.css').length, 1);
  h.doc.getElementById('notes-panel').dispatchEvent({ type: 'touchstart' });
  await flush();
  assert.ok(requests.some((r) => r.url === '/api/social/v1/notes'), 'touch intent loads Notes');
  assert.equal(h.doc.getElementById('notes-panel').hidden, false);

  // Explicit opens remain single-flight after intent warms the bundle.
  h.doc.getElementById('nav-tab-shorts').click();
  await flush();
  assert.equal(h.doc.getElementById('shorts-dialog').open, true);
  assert.deepEqual(lazyStylesOf(h.doc).sort(), [
    '/social/styles/shorts.css', '/social/styles/thread.css',
    '/social/styles/emoji-picker.css', '/social/styles/emoji-shortcuts.css',
    '/social/styles/groups.css', '/social/group-info.css',
    '/social/group-call.css', '/social/chat-settings.css',
  ].sort());
  assert.equal(lazyStylesOf(h.doc).length, 8);
  h.doc.getElementById('shorts-close').click();
  await flush();

  // Logout detaches every intent listener.
  await confirmSignOut(h);
  for (const id of ['nav-tab-chat', 'nav-tab-shorts', 'notes-panel', 'session-user-pill', 'notes-compose']) {
    for (const type of ['pointerenter', 'focus', 'touchstart']) {
      assert.equal(listenerCount(id, type), 0, `${id} ${type} listener removed on logout`);
    }
  }
  // Signing back in binds each listener exactly once.
  await signInHarness(h);
  assert.equal(listenerCount('nav-tab-chat', 'pointerenter'), 1);
  assert.equal(listenerCount('notes-panel', 'touchstart'), 1);
  await confirmSignOut(h);
});

test('mobile Friends intent prefetch warms Chat and detaches on logout', async () => {
  const requests = [];
  const h = makeHarness({
    navigator: { connection: { saveData: true } },
    handler: lazyPrefetchHandler(requests),
  });
  const listenerCount = (id, type) => h.doc.getElementById(id)._listeners.get(type)?.size || 0;
  await signInHarness(h);
  assert.equal(h.timers.size, 0, 'save-data keeps the idle wave off');
  assert.equal(requests.filter((r) => r.url === '/api/social/v1/chat/conversations').length, 0,
    'Chat stays lazy before any intent');
  for (const type of ['pointerenter', 'focus', 'touchstart']) {
    assert.equal(listenerCount('nav-tab-friends', type), 1, `Friends ${type} listener is bound`);
  }
  h.doc.getElementById('nav-tab-friends').dispatchEvent({ type: 'touchstart' });
  await flush();
  assert.ok(!requests.some((r) => r.url === '/api/social/v1/chat/conversations'),
    'Friends touch intent warms the Chat module without fetching the inbox before Chat opens');
  assert.ok(!requests.some((r) => r.url === '/api/social/v1/chat/contacts'),
    'Friends touch intent does not fetch contacts before Chat opens');
  assert.equal(lazyStylesOf(h.doc).filter((href) => href === '/social/styles/thread.css').length, 1,
    'Friends touch intent loads the Chat stylesheets');
  await confirmSignOut(h);
  for (const type of ['pointerenter', 'focus', 'touchstart']) {
    assert.equal(listenerCount('nav-tab-friends', type), 0, `Friends ${type} listener removed on logout`);
  }
});

test('STOMP-aware foreground polling relaxes inbox/activity reconciliation and coalesces friends/notes', async () => {
  const requests = [];
  const baseHandler = lazyPrefetchHandler(requests);
  const stompClients = [];
  let live = false;
  const stompFactory = (hooks) => {
    const client = {
      hooks,
      connect: () => true,
      disconnect: () => { live = false; },
      isConnected: () => live,
      subscribeConversation() {},
      unsubscribeConversation() {},
      sendTyping() {},
      sendRead() {},
      sendDelivered() {},
      sendCallSignal: () => true,
    };
    stompClients.push(client);
    return client;
  };
  const h = makeHarness({
    clock: true,
    deferIdle: true,
    stompFactory,
    handler: async (url, init) => {
      if (url === '/api/social/v1/chat/contacts') return jsonRes(200, []);
      return baseHandler(url, init);
    },
  });
  const count = (path) => requests.filter((r) => r.url === path).length;
  await signInHarness(h);
  h.runIdle();
  await flush();
  assert.ok(!requests.some((r) => r.url === '/api/social/v1/chat/conversations'),
    'idle prefetch leaves the Chat inbox lazy');
  assert.ok(h.clock.intervals.size >= 1, 'sign-in arms the 30 s foreground tick');

  // Open Chat once (hydrates inbox + contacts + STOMP), then return to Feed.
  h.doc.getElementById('nav-tab-chat').click();
  await flush();
  assert.ok(stompClients.length >= 1, 'opening Chat creates the STOMP client');
  assert.ok(count('/api/social/v1/chat/conversations') >= 1);
  live = true;
  stompClients.at(-1).hooks.onConnected?.();
  await flush();
  h.doc.getElementById('nav-tab-feed').click();
  await flush();

  // STOMP live: 8 foreground ticks = 4 minutes.
  requests.length = 0;
  for (let i = 0; i < 8; i += 1) {
    h.clock.fireIntervals(30000);
    await flush();
  }
  assert.equal(count('/api/social/v1/chat/conversations'), 1,
    'inbox reconciles once per 4 min while STOMP is live');
  assert.equal(count('/api/social/v1/activity/unread-count'), 1,
    'activity unread reconciles once per 4 min while STOMP is live');
  assert.equal(count('/api/social/v1/chat/friends/active'), 4,
    'friends refresh on alternating 60 s ticks');
  assert.equal(count('/api/social/v1/notes'), 4,
    'notes refresh on the other alternating 60 s ticks');

  // Hidden tabs skip the tick entirely.
  requests.length = 0;
  h.doc.hidden = true;
  h.clock.fireIntervals(30000);
  await flush();
  assert.equal(requests.length, 0, 'hidden documents do not poll');
  h.doc.hidden = false;

  // STOMP disconnected: the original 30 s REST fallback returns.
  live = false;
  requests.length = 0;
  h.clock.fireIntervals(30000);
  await flush();
  assert.equal(count('/api/social/v1/chat/conversations'), 1, 'disconnected STOMP restores 30 s inbox fallback');
  assert.equal(count('/api/social/v1/activity/unread-count'), 1, 'disconnected STOMP restores 30 s activity fallback');
  assert.equal(count('/api/social/v1/chat/friends/active'), 1, 'friends still refresh every tick when STOMP is down');

  // Returning to a visible tab (focus resume) refreshes every surface even while live.
  live = true;
  requests.length = 0;
  h.doc.dispatchEvent({ type: 'visibilitychange' });
  await flush();
  assert.ok(count('/api/social/v1/chat/conversations') >= 1, 'focus refreshes the inbox');
  assert.ok(count('/api/social/v1/activity/unread-count') >= 1, 'focus refreshes activity');
  assert.ok(count('/api/social/v1/chat/friends/active') >= 1, 'focus refreshes friends');
  assert.ok(count('/api/social/v1/notes') >= 1, 'focus refreshes notes');
  await confirmSignOut(h);
});

function videoPostHarness(options = {}) {
  const authorId = '11111111-1111-1111-1111-111111111111';
  const postId = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
  const videoId = '66666666-6666-6666-6666-666666666666';
  const videoRequests = [];
  const h = makeHarness({
    hash: '#lang-en',
    intersectionObserver: true,
    ...options,
    handler: async (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: { id: authorId, displayName: 'An Nguyen' }, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref',
        });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        return jsonRes(200, {
          items: [{
            id: postId,
            author: { id: authorId, displayName: 'An Nguyen', avatarUrl: null },
            body: 'Video post',
            image: null,
            video: { url: `/api/social/v1/videos/${videoId}`, mimeType: 'video/mp4', durationMs: 8000 },
            createdAt: '2026-11-28T10:00:00Z',
            editedAt: null,
            commentCount: 0,
            reactions: [],
            mine: true,
          }],
          nextCursor: null,
        });
      }
      if (url === `/api/social/v1/videos/${videoId}`) {
        videoRequests.push(url);
        return new Response(new Blob(['mp4'], { type: 'video/mp4' }), { status: 200 });
      }
      return null;
    },
  });
  return { h, videoRequests, postId, videoId };
}

function videoObservers(h) {
  return {
    preload: h.intersectionObservers.find((observer) => observer.options.rootMargin === '360px 0px'),
    playback: h.intersectionObservers.find((observer) => Array.isArray(observer.options.threshold)),
  };
}

test('capable feed sessions auto-load videos near the viewport, auto-play the visible clip, and restore the poster on exit', async () => {
  const { h, videoRequests } = videoPostHarness();
  await signInHarness(h);
  const wrap = h.doc.querySelector('.post-video-wrap');
  assert.ok(wrap && !wrap.hidden);
  const { preload, playback } = videoObservers(h);
  assert.ok(preload && playback);
  assert.ok(preload.targets.has(wrap), 'video wrap is observed for near-viewport preload');
  assert.ok(wrap.querySelector('.video-poster-card'), 'poster and Load control render before automatic load');
  assert.equal(videoRequests.length, 0);
  assert.equal(wrap.querySelector('.video-load-button').textContent, 'Load video');

  preload.emit(wrap, { isIntersecting: true });
  await flush();
  assert.equal(videoRequests.length, 1, 'near-viewport preload fetches the clip on capable connections');
  const video = wrap.querySelector('video.post-video');
  assert.ok(video);
  assert.equal(wrap.querySelector('.video-poster-card'), null, 'poster is replaced once the clip attaches');
  assert.equal(video._playCalls, undefined, 'clip is not played before it is visible');

  playback.emit(wrap, { isIntersecting: true, intersectionRatio: 0.8 });
  await flush();
  assert.equal(video._playCalls, 1, 'the visible capable clip auto-plays muted');

  preload.emit(wrap, { isIntersecting: false });
  await flush();
  assert.ok(wrap.querySelector('.video-poster-card'), 'leaving the viewport restores the poster/Load control');
  assert.equal(wrap.querySelector('video.post-video'), null);
});

test('constrained or reduced-motion feed sessions skip auto-load/auto-play while manual Load still works', async () => {
  const variants = [
    ['save-data', { navigator: { connection: { saveData: true } } }],
    ['reduced-data', { reducedData: true }],
    ['slow-2g', { navigator: { connection: { effectiveType: 'slow-2g' } } }],
    ['2g', { navigator: { connection: { effectiveType: '2g' } } }],
    ['3g', { navigator: { connection: { effectiveType: '3g' } } }],
    ['low-memory', { navigator: { deviceMemory: 1 } }],
    ['reduced-motion', { reducedMotion: true }],
    ['offline', { navigator: { onLine: false } }],
  ];
  for (const [label, options] of variants) {
    const { h, videoRequests } = videoPostHarness(options);
    await signInHarness(h);
    const wrap = h.doc.querySelector('.post-video-wrap');
    const { preload, playback } = videoObservers(h);
    preload.emit(wrap, { isIntersecting: true });
    await flush();
    assert.equal(videoRequests.length, 0, label + ': no automatic video download near the viewport');
    const loadButton = wrap.querySelector('.video-load-button');
    assert.ok(loadButton, label + ': manual Load control remains available');
    assert.equal(loadButton.textContent, 'Load video');
    loadButton.click();
    await flush();
    assert.equal(videoRequests.length, 1, label + ': manual Load fetches on demand');
    const video = wrap.querySelector('video.post-video');
    assert.ok(video, label + ': video attaches after manual Load');
    playback.emit(wrap, { isIntersecting: true, intersectionRatio: 0.8 });
    await flush();
    assert.equal(video._playCalls, undefined, label + ': video does not auto-play');
  }
});

test('notification panel exposes unread count and keeps keyboard focus across rebuilds and mark-all-read', async () => {
  const authorId = '11111111-1111-4111-8111-111111111111';
  const activityItems = [
    { id: 'act-1', kind: 'POST_COMMENT', actorId: authorId, actorName: 'An', targetId: 'p-1', read: false, createdAt: '2026-12-23T05:00:00Z' },
    { id: 'act-2', kind: 'POST_REACTION', actorId: authorId, actorName: 'An', targetId: 'p-1', read: false, createdAt: '2026-12-23T04:00:00Z' },
  ];
  let marked = 0;
  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: { id: authorId, displayName: 'An' }, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url.startsWith('/api/social/v1/posts?')) return jsonRes(200, { items: [], nextCursor: null });
      if (url === '/api/social/v1/activity/unread-count') return jsonRes(200, { count: 2 });
      if (url.startsWith('/api/social/v1/activity?')) {
        return jsonRes(200, { items: activityItems.map((item) => ({ ...item })), nextCursor: null, unreadCount: 2 });
      }
      if (url === '/api/social/v1/activity/read' && init.method === 'POST') {
        marked += 1;
        return jsonRes(200, { count: 0 });
      }
      return null;
    },
  });
  await signInHarness(h);
  await flush();
  const trigger = h.doc.getElementById('activity-trigger');
  assert.equal(trigger.getAttribute('aria-label'), 'Notifications, 2 unread');
  assert.equal(h.doc.getElementById('activity-unread-badge').getAttribute('aria-hidden'), 'true');

  const disclosure = h.doc.getElementById('activity-disclosure');
  disclosure.open = true;
  disclosure.dispatchEvent({ type: 'toggle' });
  await flush();
  const list = h.doc.getElementById('activity-list');
  assert.equal(list.children.length, 2);
  assert.equal(list.children[0].dataset.activityId, 'act-1');

  // A list refresh rebuilds rows; focus follows the same item id.
  const firstRow = list.children[0];
  firstRow.focus();
  assert.equal(h.doc.activeElement, firstRow);
  disclosure.dispatchEvent({ type: 'toggle' });
  await flush();
  const rebuiltFirst = h.doc.getElementById('activity-list').children[0];
  assert.notEqual(rebuiltFirst, firstRow, 'rows were rebuilt');
  assert.equal(h.doc.activeElement, rebuiltFirst, 'focus stays on the same notification');

  // Activating "Mark all read" hides the focused button; focus moves into the
  // remaining list instead of dropping to <body>.
  const markRead = h.doc.getElementById('activity-mark-read');
  markRead.focus();
  markRead.click();
  await flush();
  assert.equal(marked, 1);
  assert.equal(markRead.hidden, true);
  assert.equal(h.doc.activeElement, h.doc.getElementById('activity-list').children[0]);
  assert.equal(trigger.getAttribute('aria-label'), 'Notifications');
});

test('feed Load more keeps focus while loading, then moves to the first new post on the last page', async () => {
  const me = { id: '11111111-1111-4111-8111-111111111111', displayName: 'An' };
  const post = (id, body) => ({ id, author: me, body, image: null, video: null, createdAt: '2026-12-10T10:00:00Z', commentCount: 0, reactions: [], mine: true });
  const p1 = post('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', 'First page');
  const p2 = post('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 'Second page');
  const p3 = post('cccccccc-cccc-4ccc-8ccc-cccccccccccc', 'Third page');
  const page2 = Promise.withResolvers();
  const page3 = Promise.withResolvers();
  const h = makeHarness({
    hash: '#lang-en',
    handler: (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: me, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url.startsWith('/api/social/v1/posts?')) {
        if (url.includes('cursor=cursor-2')) return page2.promise;
        if (url.includes('cursor=cursor-3')) return page3.promise;
        return jsonRes(200, { items: [p1], nextCursor: 'cursor-2' });
      }
      return null;
    },
  });
  await signInHarness(h);
  await flush();
  const more = h.doc.getElementById('load-more-button');
  assert.equal(more.hidden, false);
  more.focus();
  more.click();
  await flush();
  assert.equal(more.disabled, false, 'focused Load more must not become disabled');
  assert.equal(more.getAttribute('aria-busy'), 'true');
  assert.equal(h.doc.activeElement, more, 'focus stays on Load more while fetching');

  page2.resolve(jsonRes(200, { items: [p2], nextCursor: 'cursor-3' }));
  await flush();
  assert.equal(more.hidden, false);
  assert.equal(more.getAttribute('aria-busy'), null);
  assert.equal(more.getAttribute('aria-disabled'), null);
  assert.equal(h.doc.activeElement, more, 'focus remains on Load more when another page exists');

  more.click();
  await flush();
  page3.resolve(jsonRes(200, { items: [p3], nextCursor: null }));
  await flush();
  assert.equal(more.hidden, true);
  const newPost = h.doc.getElementById(`post-${p3.id}`);
  assert.ok(newPost);
  assert.equal(h.doc.activeElement, newPost.querySelector('.author-trigger'),
    'focus moves to the first newly appended post instead of <body>');
});

test('feed comment Load more and comment reporting keep focus and confirm in the card', async () => {
  const reportedCommentId = '55555555-5555-4555-8555-555555555555';
  let releaseOlder;
  const reportedBodies = [];
  const { card } = await openPaginatedCommentFixture((url, init, { commentsPath, post }) => {
    if (url === `${commentsPath}?limit=20&cursor=remaining`) {
      return new Promise((resolve) => {
        releaseOlder = () => resolve(jsonRes(200, {
          items: [{ id: reportedCommentId, postId: post.id, author: { id: 'other', displayName: 'Binh' }, body: 'Older comment', createdAt: '2026-12-01T08:00:00Z', mine: false }],
          nextCursor: null,
        }));
      });
    }
    if (url === `/api/social/v1/posts/${post.id}/comments?limit=20`) {
      return jsonRes(200, {
        items: [{ id: '66666666-6666-4666-8666-666666666666', postId: post.id, author: { id: 'other', displayName: 'Binh' }, body: 'Report me', createdAt: '2026-12-01T10:00:00Z', mine: false }],
        nextCursor: 'remaining',
      });
    }
    if (url === '/api/social/v1/reports' && init.method === 'POST') {
      reportedBodies.push(JSON.parse(init.body));
      return jsonRes(201, { id: 'report-1' });
    }
    return null;
  });
  const doc = card.ownerDocument;
  const more = card.querySelector('.comments-load-more');
  assert.equal(more.hidden, false);
  more.focus();
  more.click();
  await flush();
  assert.equal(more.disabled, false, 'focused comments Load more must not become disabled');
  assert.equal(more.getAttribute('aria-busy'), 'true');
  assert.equal(doc.activeElement, more, 'focus remains on Load more while loading');
  releaseOlder();
  await flush();
  assert.equal(more.hidden, true);
  const olderCard = Array.from(card.querySelectorAll('.comment-card'))
    .find((node) => node.dataset.commentId === reportedCommentId);
  assert.ok(olderCard);
  assert.equal(doc.activeElement, olderCard.querySelector('.author-trigger'),
    'focus moves to the first newly loaded comment');

  // Reporting that comment confirms in the post card, not the distant feed status.
  const reportButton = olderCard.querySelector('[data-action="report-comment"]');
  reportButton.click();
  await flush();
  assert.equal(doc.getElementById('report-dialog').open, true);
  doc.getElementById('report-submit').click();
  await flush();
  await flush();
  assert.equal(doc.getElementById('report-dialog').open, false);
  assert.deepEqual(reportedBodies.map((body) => body.targetType), ['COMMENT']);
  assert.equal(card.querySelector('.post-card-status').textContent, 'Report sent.');
  assert.equal(doc.getElementById('feed-status').textContent, '');
  assert.equal(doc.activeElement, reportButton, 'focus returns to the report trigger');
});

test('feed auto-loads the next page when Load more intersects and pauses after a failed auto-load', async () => {
  const me = { id: '11111111-1111-4111-8111-000000000001', displayName: 'An' };
  const mkPost = (id, body) => ({
    id,
    body,
    createdAt: '2026-12-27T07:00:00Z',
    author: me,
    reactions: [],
    commentCount: 0,
    mine: true,
  });
  const p1 = mkPost('aaaaaaaa-1111-4111-8111-000000000001', 'Page 1 post');
  const p2 = mkPost('aaaaaaaa-1111-4111-8111-000000000002', 'Page 2 post');
  const p3 = mkPost('aaaaaaaa-1111-4111-8111-000000000003', 'Page 3 post');
  let failCursor3 = true;
  const requests = [];
  const h = makeHarness({
    intersectionObserver: true,
    handler: (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user: me, accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref' });
      }
      if (url === '/api/social/v1/notes') return jsonRes(200, { serverNow: '2026-12-27T07:00:00Z', own: null, notes: [] });
      if (url.startsWith('/api/social/v1/activity')) return jsonRes(200, { items: [], unreadCount: 0 });
      if (url.startsWith('/api/social/v1/posts?')) {
        requests.push(url);
        if (url.includes('cursor=c2')) return jsonRes(200, { items: [p2], nextCursor: 'c3' });
        if (url.includes('cursor=c3')) {
          return failCursor3
            ? jsonRes(500, { error: { code: 'SERVER_ERROR', message: 'Boom' } })
            : jsonRes(200, { items: [p3], nextCursor: null });
        }
        return jsonRes(200, { items: [p1], nextCursor: 'c2' });
      }
      return null;
    },
  });
  await signInHarness(h);
  await flush();
  const more = h.doc.getElementById('load-more-button');
  assert.equal(more.hidden, false);
  const observer = h.intersectionObservers.find((io) => io.targets.has(more));
  assert.ok(observer, 'expected IntersectionObserver attached to #load-more-button');

  // Auto-load page 2 without clicking.
  observer.emit(more, { isIntersecting: true });
  await flush();
  await flush();
  assert.ok(h.doc.getElementById(`post-${p2.id}`), 'page 2 post appended automatically');
  assert.ok(requests.some((u) => u.includes('cursor=c2')));

  // Auto-load page 3 fails once and pauses auto-load.
  const failedObserver = h.intersectionObservers.find((io) => io.targets.has(more));
  assert.ok(failedObserver);
  failedObserver.emit(more, { isIntersecting: true });
  await flush();
  await flush();
  const failedCount = requests.filter((u) => u.includes('cursor=c3')).length;
  assert.equal(failedCount, 1);

  // Additional intersections while paused must not spam retries.
  failedObserver.emit(more, { isIntersecting: true });
  await flush();
  assert.equal(requests.filter((u) => u.includes('cursor=c3')).length, 1);

  // Manual click unpauses and loads page 3.
  failCursor3 = false;
  more.click();
  await flush();
  await flush();
  assert.ok(h.doc.getElementById(`post-${p3.id}`), 'manual retry loads page 3');
  assert.equal(more.hidden, true);
});
