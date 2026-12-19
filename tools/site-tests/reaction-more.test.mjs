import test from 'node:test';
import assert from 'node:assert/strict';
import { bindReactionTray, dismissReactions, reactionName } from '../../site/social/reaction-tray.js';
import { emojiCategories, emojis, emojiName } from '../../site/social/chat/domain/emojis.js';

const PRIMARY = ['👍', '❤️', '😂', '😮', '😢', '🙏'];

function matchesSimple(el, raw) {
  let rest = raw.trim();
  if (!rest) return false;
  const tag = /^[a-zA-Z][\w-]*/.exec(rest);
  if (tag) {
    if (el.tagName !== tag[0].toUpperCase()) return false;
    rest = rest.slice(tag[0].length);
  }
  while (rest.length) {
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
      if (!m) throw new Error(`Unsupported selector part: ${raw}`);
      const attr = m[1];
      const hasValue = m[2] !== undefined || m[3] !== undefined;
      const value = m[2] !== undefined ? m[2] : m[3];
      if (!el.hasAttribute(attr)) return false;
      if (hasValue && el.getAttribute(attr) !== value) return false;
      rest = rest.slice(m[0].length);
    } else {
      throw new Error(`Unsupported selector: ${raw}`);
    }
  }
  return true;
}

function matchesSelector(el, selector) {
  return selector.split(',').some((branch) => {
    const parts = branch.trim().split(/\s+/).filter(Boolean);
    if (!parts.length || !matchesSimple(el, parts[parts.length - 1])) return false;
    let cursor = el.parentElement;
    for (let i = parts.length - 2; i >= 0; i -= 1) {
      while (cursor && !matchesSimple(cursor, parts[i])) cursor = cursor.parentElement;
      if (!cursor) return false;
      cursor = cursor.parentElement;
    }
    return true;
  });
}

class FakeClassList {
  constructor(el) {
    this.el = el;
    this.names = new Set();
  }
  load(value) {
    this.names = new Set(String(value || '').split(/\s+/).filter(Boolean));
    this.sync();
  }
  sync() {
    this.el._className = Array.from(this.names).join(' ');
  }
  add(...names) {
    for (const name of names) if (name) this.names.add(name);
    this.sync();
  }
  remove(...names) {
    for (const name of names) this.names.delete(name);
    this.sync();
  }
  toggle(name, force) {
    const has = this.names.has(name);
    const want = force === undefined ? !has : Boolean(force);
    if (want) this.names.add(name);
    else this.names.delete(name);
    this.sync();
    return want;
  }
  contains(name) {
    return this.names.has(name);
  }
}

function invokeListeners(node, event, capture) {
  const listeners = node._listeners?.get(event.type);
  if (!listeners) return;
  event.currentTarget = node;
  for (const entry of [...listeners]) {
    if (entry.capture !== capture) continue;
    entry.fn.call(node, event);
    if (event._stopped) break;
  }
}

class FakeElement {
  constructor(doc, tagName) {
    this.ownerDocument = doc;
    this.tagName = String(tagName).toUpperCase();
    this.parentElement = null;
    this._children = [];
    this._attrs = new Map();
    this._listeners = new Map();
    this._text = '';
    this._className = '';
    this.classList = new FakeClassList(this);
    this.style = {};
    this.dataset = new Proxy({}, {
      get: (_, prop) => this.getAttribute('data-' + String(prop).replace(/[A-Z]/g, (m) => '-' + m.toLowerCase())) ?? undefined,
      set: (_, prop, value) => {
        this.setAttribute('data-' + String(prop).replace(/[A-Z]/g, (m) => '-' + m.toLowerCase()), String(value));
        return true;
      },
    });
    this.clientLeft = 0;
    this.clientTop = 0;
    this.scrollLeft = 0;
    this.scrollTop = 0;
    this._rect = { left: 0, top: 0, right: 0, bottom: 0, width: 0, height: 0 };
    this._offsetWidth = null;
    this._offsetHeight = null;
  }

  get id() { return this.getAttribute('id') || ''; }
  set id(value) { this.setAttribute('id', value); }
  get className() { return this._className; }
  set className(value) { this.classList.load(value); }
  get title() { return this.getAttribute('title') || ''; }
  set title(value) { this.setAttribute('title', value); }
  get hidden() { return this.hasAttribute('hidden'); }
  set hidden(value) { if (value) this.setAttribute('hidden', ''); else this.removeAttribute('hidden'); }
  get disabled() { return this.hasAttribute('disabled'); }
  set disabled(value) { if (value) this.setAttribute('disabled', ''); else this.removeAttribute('disabled'); }
  get children() { return this._children; }
  get firstElementChild() { return this._children[0] || null; }
  get lastElementChild() { return this._children[this._children.length - 1] || null; }
  get isConnected() {
    for (let node = this; node; node = node.parentElement) {
      if (node === this.ownerDocument.documentElement) return true;
    }
    return false;
  }
  get textContent() {
    if (!this._children.length) return this._text;
    return this._children.map((child) => child.textContent).join('');
  }
  set textContent(value) {
    for (const child of this._children) child.parentElement = null;
    this._children = [];
    this._text = value == null ? '' : String(value);
  }
  get offsetWidth() {
    if (this._offsetWidth !== null) return this._offsetWidth;
    if (this.classList.contains('reaction-picker-tray')) {
      const max = parseFloat(this.style.maxWidth);
      return Math.min(320, Number.isFinite(max) ? max : 320);
    }
    return 0;
  }
  get offsetHeight() {
    if (this._offsetHeight !== null) return this._offsetHeight;
    if (this.classList.contains('reaction-picker-tray')) {
      if (this.classList.contains('is-expanded')) {
        const max = parseFloat(this.style.maxHeight);
        return Math.min(300, Number.isFinite(max) ? max : 300);
      }
      return 52;
    }
    return 0;
  }

  getAttribute(name) {
    const key = String(name).toLowerCase();
    return this._attrs.has(key) ? this._attrs.get(key) : null;
  }
  setAttribute(name, value) {
    this._attrs.set(String(name).toLowerCase(), String(value));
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
    for (const node of nodes) {
      if (typeof node === 'string') this._text += node;
      else this.appendChild(node);
    }
  }
  replaceChildren(...nodes) {
    for (const child of this._children) child.parentElement = null;
    this._children = [];
    this._text = '';
    for (const node of nodes) this.appendChild(node);
  }
  remove() {
    if (!this.parentElement) return;
    const index = this.parentElement._children.indexOf(this);
    if (index >= 0) this.parentElement._children.splice(index, 1);
    this.parentElement = null;
  }
  contains(node) {
    for (let cursor = node; cursor; cursor = cursor.parentElement) {
      if (cursor === this) return true;
    }
    return false;
  }
  closest(selector) {
    for (let cursor = this; cursor; cursor = cursor.parentElement) {
      try {
        if (matchesSelector(cursor, selector)) return cursor;
      } catch {
        return null;
      }
    }
    return null;
  }
  matches(selector) {
    try {
      return matchesSelector(this, selector);
    } catch {
      return false;
    }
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
  addEventListener(type, fn, options) {
    const capture = typeof options === 'boolean' ? options : Boolean(options?.capture);
    const key = String(type);
    if (!this._listeners.has(key)) this._listeners.set(key, []);
    this._listeners.get(key).push({ fn, capture });
  }
  removeEventListener(type, fn) {
    const key = String(type);
    this._listeners.set(key, (this._listeners.get(key) || []).filter((entry) => entry.fn !== fn));
  }
  dispatchEvent(event) {
    event.target = this;
    event._stopped = false;
    event.defaultPrevented = false;
    if (!event.preventDefault) event.preventDefault = () => { event.defaultPrevented = true; };
    if (!event.stopPropagation) event.stopPropagation = () => { event._stopped = true; };
    const path = [];
    for (let node = this; node; node = node.parentElement) path.push(node);
    if (path[path.length - 1] === this.ownerDocument.documentElement) path.push(this.ownerDocument);
    for (let i = path.length - 1; i >= 0; i -= 1) {
      if (event._stopped) return !event.defaultPrevented;
      invokeListeners(path[i], event, true);
    }
    for (let i = 0; i < path.length; i += 1) {
      if (event._stopped) break;
      invokeListeners(path[i], event, false);
    }
    return !event.defaultPrevented;
  }
  click() {
    if (this.disabled) return false;
    return this.dispatchEvent({ type: 'click', detail: 1 });
  }
  focus() {
    if (this.disabled || this.hidden) return false;
    this.ownerDocument.activeElement = this;
    return true;
  }
  setRect(value) {
    this._rect = { ...value };
    return this;
  }
  getBoundingClientRect() {
    return this._rect;
  }
  getClientRects() {
    return this.isConnected ? [this._rect] : [];
  }
  scrollIntoView() {}
}

class FakeDocument {
  constructor(width, height) {
    this._listeners = new Map();
    this.documentElement = new FakeElement(this, 'html');
    this.body = new FakeElement(this, 'body');
    this.documentElement.append(this.body);
    this.documentElement.clientWidth = width;
    this.documentElement.clientHeight = height;
    this.documentElement.scrollTop = 0;
    this.scrollingElement = this.documentElement;
    this.activeElement = this.body;
    const windowListeners = new Map();
    this.defaultView = {
      addEventListener: (type, fn) => {
        if (!windowListeners.has(type)) windowListeners.set(type, new Set());
        windowListeners.get(type).add(fn);
      },
      removeEventListener: (type, fn) => windowListeners.get(type)?.delete(fn),
      dispatchEvent: (event) => {
        for (const fn of [...(windowListeners.get(event.type) || [])]) fn.call(this.defaultView, event);
        return true;
      },
    };
  }
  createElement(tagName) {
    return new FakeElement(this, tagName);
  }
  querySelectorAll(selector) {
    return this.documentElement.querySelectorAll(selector);
  }
  querySelector(selector) {
    return this.documentElement.querySelector(selector);
  }
  getSelection() {
    return { toString: () => '' };
  }
  addEventListener(type, fn, options) {
    const capture = typeof options === 'boolean' ? options : Boolean(options?.capture);
    const key = String(type);
    if (!this._listeners.has(key)) this._listeners.set(key, []);
    this._listeners.get(key).push({ fn, capture });
  }
  removeEventListener(type, fn) {
    const key = String(type);
    this._listeners.set(key, (this._listeners.get(key) || []).filter((entry) => entry.fn !== fn));
  }
  dispatchEvent(event) {
    event.target = event.target || this;
    event._stopped = false;
    event.defaultPrevented = false;
    if (!event.preventDefault) event.preventDefault = () => { event.defaultPrevented = true; };
    if (!event.stopPropagation) event.stopPropagation = () => { event._stopped = true; };
    invokeListeners(this, event, true);
    if (!event._stopped) invokeListeners(this, event, false);
    return !event.defaultPrevented;
  }
}

function rect(left, top, width, height) {
  return { left, top, right: left + width, bottom: top + height, width, height };
}

function bindCard(doc, {
  reactions = [], language = () => 'vi', enabled = () => true, picks = [], cardRect,
} = {}) {
  const viewportWidth = doc.documentElement.clientWidth;
  const card = doc.createElement('article');
  card.className = 'post-card';
  card.setRect(cardRect || rect(0, 260, viewportWidth, 60));
  doc.body.append(card);
  const like = doc.createElement('button');
  like.className = 'action-pill post-like';
  like.setAttribute('data-action', 'like');
  like.setRect(rect(card._rect.left + 12, card._rect.bottom - 40, 68, 36));
  card.append(like);
  let currentReactions = reactions.map((r) => ({ ...r }));
  let currentLanguage = language();
  let currentEnabled = enabled;
  const picker = bindReactionTray({
    doc,
    anchor: card,
    host: card,
    trigger: like,
    language: () => currentLanguage,
    reactions: () => currentReactions,
    enabled: () => currentEnabled(),
    choose: (emoji, active, origin) => picks.push({ emoji, active, origin }),
  });
  return {
    doc,
    card,
    like,
    picker,
    picks,
    setReactions(next) { currentReactions = next.map((r) => ({ ...r })); },
    setLanguage(next) { currentLanguage = next; },
    setEnabled(next) { currentEnabled = next; },
  };
}

function makeEnv({ width = 320, height = 640, language = 'vi', reactions = [], cardRect } = {}) {
  const doc = new FakeDocument(width, height);
  const picks = [];
  const bound = bindCard(doc, { reactions, language: () => language, picks, cardRect });
  return {
    ...bound,
    picks,
    setViewport(nextWidth, nextHeight) {
      doc.documentElement.clientWidth = nextWidth;
      doc.documentElement.clientHeight = nextHeight;
    },
  };
}

function openWithKeyboard(card) {
  card.focus();
  card.dispatchEvent({ type: 'keydown', key: 'ArrowDown' });
  return card.querySelector('.reaction-picker-tray');
}

function pressKey(element, key) {
  const event = { type: 'keydown', key };
  element.dispatchEvent(event);
  return event;
}

function trayBox(tray, host) {
  const hostRect = host.getBoundingClientRect();
  const left = hostRect.left + (parseFloat(tray.style.left) || 0) - host.scrollLeft + host.clientLeft;
  const top = hostRect.top + (parseFloat(tray.style.top) || 0) - host.scrollTop + host.clientTop;
  return {
    left,
    top,
    right: left + tray.offsetWidth,
    bottom: top + tray.offsetHeight,
    width: tray.offsetWidth,
    height: tray.offsetHeight,
  };
}

const flush = () => new Promise((resolve) => setTimeout(resolve, 0));

test('shared emoji catalog keeps exports and reactionName resolves localized primary and extra names', () => {
  assert.ok(emojiCategories.length >= 7);
  assert.equal(emojis.length, emojiCategories.reduce((sum, group) => sum + group.emojis.length, 0));
  for (const emoji of ['✨', '🏆', '🧡']) {
    assert.ok(emojis.some((entry) => entry.emoji === emoji), `catalog must include ${emoji}`);
  }
  assert.deepEqual(PRIMARY.map((emoji) => reactionName(emoji, 'vi')),
    ['Thích', 'Yêu thích', 'Cười', 'Ngạc nhiên', 'Buồn', 'Cảm ơn']);
  assert.deepEqual(PRIMARY.map((emoji) => reactionName(emoji, 'en')),
    ['Like', 'Love', 'Laugh', 'Surprised', 'Sad', 'Thanks']);
  assert.equal(reactionName('❤️', 'en'), 'Love', 'primary short names win over catalog names');
  assert.equal(reactionName('❤', 'vi'), 'Yêu thích', 'primary names also match without a variation selector');
  assert.equal(reactionName('✨', 'vi'), 'Lấp lánh');
  assert.equal(reactionName('✨', 'en'), 'Sparkles');
  assert.equal(reactionName('🏆', 'vi'), 'Cúp');
  assert.equal(reactionName('🏆', 'en'), 'Trophy');
  assert.equal(reactionName('🧡', 'vi'), 'Trái tim cam');
  assert.equal(reactionName('🧡', 'en'), 'Orange heart');
  assert.equal(reactionName('✨', 'fr'), 'Lấp lánh', 'unknown language falls back to Vietnamese');
  const grin = emojis.find((entry) => entry.emoji === '😀');
  assert.equal(reactionName('😀', 'en'), emojiName(grin, 'en'));
  assert.equal(reactionName('✈', 'vi'), 'Máy bay', 'variation-selector variant resolves');
  assert.equal(reactionName('🫠', 'vi'), '🫠', 'unknown emoji falls back to its glyph');
  assert.equal(reactionName('🫠', 'en'), '🫠');
});

test('compact tray keeps the six primaries, inserts owned extras and ends with a localized More button', () => {
  const env = makeEnv({
    language: 'vi',
    reactions: [
      { emoji: '❤️', count: 1, mine: true },
      { emoji: '🧡', count: 1, mine: true },
      { emoji: '🥳', count: 1, mine: true },
      { emoji: '🔥', count: 2, mine: false },
    ],
  });
  const tray = openWithKeyboard(env.card);
  assert.ok(tray);
  assert.equal(tray.parentElement, env.card);
  assert.equal(tray.getAttribute('role'), 'group');
  assert.equal(tray.getAttribute('aria-label'), 'Chọn cảm xúc');
  assert.equal(tray.dataset.mode, 'compact');
  assert.equal(env.like.getAttribute('aria-expanded'), 'true');
  assert.equal(env.card.getAttribute('aria-keyshortcuts'), 'ArrowDown');
  assert.match(env.card.getAttribute('aria-description'), /mũi tên xuống/);
  assert.match(env.like.getAttribute('aria-description'), /Di chuột/);

  const children = tray.children;
  assert.deepEqual(
    children.slice(0, -1).map((button) => button.dataset.emoji),
    ['👍', '❤️', '😂', '😮', '😢', '🙏', '🧡', '🥳'],
    'six primaries first, then owned non-primary reactions in order; non-owned extras stay hidden',
  );
  assert.equal(children.find((button) => button.dataset.emoji === '🔥'), undefined);
  const more = children[children.length - 1];
  assert.equal(more.tagName, 'BUTTON');
  assert.equal(more.type, 'button');
  assert.equal(more.classList.contains('reaction-more-option'), true);
  assert.equal(more.classList.contains('reaction-emoji-option'), true);
  assert.equal(more.dataset.action, 'more-reactions');
  assert.equal(more.dataset.emoji, undefined);
  assert.equal(more.textContent, '...');
  assert.equal(more.getAttribute('aria-label'), 'Thêm cảm xúc');
  assert.equal(more.title, 'Thêm cảm xúc');
  assert.ok(more.getAttribute('aria-haspopup'));
  assert.equal(more.getAttribute('aria-expanded'), 'false');
  assert.equal(more.hasAttribute('aria-pressed'), false);

  const primary = [0, 1, 2, 3, 4, 5].map((index) => children[index]);
  assert.deepEqual(primary.map((button) => button.getAttribute('data-label')),
    ['Thích', 'Yêu thích', 'Cười', 'Ngạc nhiên', 'Buồn', 'Cảm ơn']);
  assert.deepEqual(primary.map((button) => button.getAttribute('aria-label')), [
    'Thả cảm xúc Thích',
    'Bỏ cảm xúc Yêu thích',
    'Thả cảm xúc Cười',
    'Thả cảm xúc Ngạc nhiên',
    'Thả cảm xúc Buồn',
    'Thả cảm xúc Cảm ơn',
  ]);
  assert.deepEqual(primary.map((button) => button.getAttribute('aria-pressed')),
    ['false', 'true', 'false', 'false', 'false', 'false']);
  const ownedHeart = children[6];
  assert.equal(ownedHeart.getAttribute('aria-label'), 'Bỏ cảm xúc Trái tim cam');
  assert.equal(ownedHeart.dataset.label, 'Trái tim cam');
  assert.equal(ownedHeart.getAttribute('aria-pressed'), 'true');
  const ownedParty = children[7];
  assert.equal(ownedParty.getAttribute('aria-label'), 'Bỏ cảm xúc 🥳');
  assert.equal(ownedParty.dataset.label, '🥳');
  assert.equal(ownedParty.getAttribute('aria-pressed'), 'true');
  assert.equal(env.doc.activeElement, children[1], 'keyboard open focuses the first owned reaction');

  ownedHeart.click();
  assert.deepEqual(env.picks, [{ emoji: '🧡', active: true, origin: env.card }]);
  assert.equal(env.card.querySelector('.reaction-picker-tray'), null);
  assert.equal(env.doc.activeElement, env.card);
  assert.equal(env.like.getAttribute('aria-expanded'), 'false');

  // Primary clicks keep choosing and closing as before.
  env.setReactions([]);
  const second = openWithKeyboard(env.card);
  assert.equal(env.doc.activeElement, second.children[0]);
  second.querySelector('[data-emoji="😂"]').click();
  assert.deepEqual(env.picks.at(-1), { emoji: '😂', active: false, origin: env.card });
  assert.equal(env.card.querySelector('.reaction-picker-tray'), null);
  assert.equal(env.like.getAttribute('aria-expanded'), 'false');
});

test('More opens the expanded catalog grid with localized labels, active state and extra choices', () => {
  const env = makeEnv({
    language: 'vi',
    reactions: [{ emoji: '🧡', count: 1, mine: true }, { emoji: '🥳', count: 1, mine: true }],
  });
  const tray = openWithKeyboard(env.card);
  const more = tray.children.at(-1);
  more.click();

  assert.equal(tray.isConnected, true, 'More keeps the picker open in the same tray');
  assert.equal(tray.dataset.mode, 'expanded');
  assert.equal(tray.classList.contains('is-expanded'), true);
  assert.equal(tray.parentElement, env.card);
  assert.equal(tray.querySelector('[data-action="more-reactions"]'), more, 'the More toggle survives in the header');
  assert.equal(more.getAttribute('aria-expanded'), 'true');
  assert.equal(more.getAttribute('aria-label'), 'Thêm cảm xúc');
  assert.equal(more.title, 'Thêm cảm xúc');
  const back = tray.querySelector('.reaction-back-option');
  assert.ok(back);
  assert.equal(back.textContent, 'Quay lại');
  assert.equal(back.getAttribute('aria-label'), 'Quay lại');
  assert.equal(back.title, 'Quay lại');

  const grid = tray.querySelector('.reaction-more-grid');
  assert.ok(grid);
  assert.equal(grid.getAttribute('role'), 'group');
  assert.equal(grid.getAttribute('aria-label'), 'Thêm cảm xúc');
  const extras = grid.querySelectorAll('.reaction-extra-option');
  assert.ok(extras.length >= 40, `expected a rich grid, got ${extras.length}`);
  assert.ok(extras.length >= emojis.length);
  const byEmoji = new Map(extras.map((button) => [button.dataset.emoji, button]));
  for (const emoji of ['✨', '🏆', '🧡']) assert.ok(byEmoji.has(emoji), `expanded grid lists ${emoji}`);
  for (const button of extras) {
    assert.equal(button.tagName, 'BUTTON');
    assert.equal(button.type, 'button');
    assert.equal(button.classList.contains('reaction-emoji-option'), true);
    assert.equal(button.classList.contains('reaction-extra-option'), true);
    assert.match(button.getAttribute('aria-label'), /^(Thả|Bỏ) cảm xúc .+/);
  }
  assert.equal(byEmoji.get('✨').getAttribute('aria-label'), 'Thả cảm xúc Lấp lánh');
  assert.equal(byEmoji.get('✨').getAttribute('aria-pressed'), 'false');
  assert.equal(byEmoji.get('🏆').getAttribute('aria-label'), 'Thả cảm xúc Cúp');
  assert.equal(byEmoji.get('🏆').getAttribute('aria-pressed'), 'false');
  assert.equal(byEmoji.get('🧡').getAttribute('aria-label'), 'Bỏ cảm xúc Trái tim cam');
  assert.equal(byEmoji.get('🧡').getAttribute('aria-pressed'), 'true');
  assert.equal(byEmoji.get('🥳').getAttribute('aria-pressed'), 'true');
  assert.equal(byEmoji.get('😀').getAttribute('aria-label'), 'Thả cảm xúc Mặt cười toe toét');
  assert.equal(env.doc.activeElement, extras[0], 'expanded grid focuses its first emoji');

  byEmoji.get('✨').click();
  assert.deepEqual(env.picks, [{ emoji: '✨', active: false, origin: env.card }]);
  assert.equal(env.card.querySelector('.reaction-picker-tray'), null);
  assert.equal(env.doc.activeElement, env.card, 'choosing an extra emoji restores focus to the picker origin');
  assert.equal(env.like.getAttribute('aria-expanded'), 'false');

  // Active extra choice is removable via the same grid path.
  env.setReactions([{ emoji: '🧡', count: 1, mine: true }]);
  const activeTray = openWithKeyboard(env.card);
  activeTray.children.at(-1).click();
  const activeHeart = activeTray.querySelector('.reaction-extra-option[data-emoji="🧡"]');
  assert.equal(activeHeart.getAttribute('aria-pressed'), 'true');
  assert.equal(activeHeart.getAttribute('aria-label'), 'Bỏ cảm xúc Trái tim cam');
  activeHeart.click();
  assert.deepEqual(env.picks.at(-1), { emoji: '🧡', active: true, origin: env.card });
});

test('expanded picker localizes More, Back, grid labels and More title in English', () => {
  const env = makeEnv({ language: 'en', reactions: [] });
  const tray = openWithKeyboard(env.card);
  const more = tray.children.at(-1);
  assert.equal(more.getAttribute('aria-label'), 'More reactions');
  assert.equal(more.title, 'More reactions');
  more.click();
  assert.equal(tray.querySelector('.reaction-back-option').textContent, 'Back');
  assert.equal(tray.querySelector('.reaction-more-title').textContent, 'More reactions');
  const extra = (emoji) => tray.querySelector(`.reaction-extra-option[data-emoji="${emoji}"]`);
  assert.equal(extra('✨').getAttribute('aria-label'), 'React with Sparkles');
  assert.equal(extra('🏆').getAttribute('aria-label'), 'React with Trophy');
  assert.equal(extra('🧡').getAttribute('aria-label'), 'React with Orange heart');
  assert.equal(extra('😀').getAttribute('aria-label'), 'React with Grinning face');
  extra('🏆').click();
  assert.deepEqual(env.picks, [{ emoji: '🏆', active: false, origin: env.card }]);
});

test('Back collapses to the compact row and arrow keys navigate compact buttons and the expanded grid', () => {
  const env = makeEnv({ language: 'vi', reactions: [] });
  const tray = openWithKeyboard(env.card);
  const more = tray.children.at(-1);
  assert.equal(env.doc.activeElement, tray.children[0]);

  // Compact row: Left wraps to More, Right/Down cycle and reach More.
  pressKey(env.doc.activeElement, 'ArrowLeft');
  assert.equal(env.doc.activeElement, more, 'ArrowLeft from the first emoji reaches the trailing More button');
  pressKey(env.doc.activeElement, 'ArrowRight');
  assert.equal(env.doc.activeElement, tray.children[0]);
  for (let i = 0; i < 6; i += 1) pressKey(env.doc.activeElement, 'ArrowDown');
  assert.equal(env.doc.activeElement, more, 'ArrowDown cycles through all six primaries to More');
  pressKey(env.doc.activeElement, 'ArrowRight');
  assert.equal(env.doc.activeElement, tray.children[0]);

  // Expanded grid: arrow keys move within the grid, Up exits to Back, Down returns.
  more.click();
  const extras = tray.querySelectorAll('.reaction-extra-option');
  assert.equal(env.doc.activeElement, extras[0]);
  let event = pressKey(env.doc.activeElement, 'ArrowRight');
  assert.equal(event.defaultPrevented, true);
  assert.equal(env.doc.activeElement, extras[1]);
  pressKey(env.doc.activeElement, 'ArrowDown');
  assert.equal(env.doc.activeElement, extras[7]);
  pressKey(env.doc.activeElement, 'ArrowUp');
  assert.equal(env.doc.activeElement, extras[1]);
  pressKey(env.doc.activeElement, 'ArrowUp');
  assert.equal(env.doc.activeElement, tray.querySelector('.reaction-back-option'));
  pressKey(env.doc.activeElement, 'ArrowDown');
  assert.equal(env.doc.activeElement, extras[0]);
  pressKey(env.doc.activeElement, 'ArrowLeft');
  assert.equal(env.doc.activeElement, more, 'Left from the first grid cell reaches the header More toggle');

  // Tab is left to the browser; focus leaving the tray dismisses it.
  const tabEvent = pressKey(env.doc.activeElement, 'Tab');
  assert.equal(tabEvent.defaultPrevented, false);
  const outside = env.doc.createElement('button');
  env.doc.body.append(outside);
  outside.focus();
  tray.dispatchEvent({ type: 'focusout', relatedTarget: outside });
  assert.equal(env.card.querySelector('.reaction-picker-tray'), null);
  assert.equal(env.doc.activeElement, outside);

  // Back returns to compact mode and focuses More.
  const second = openWithKeyboard(env.card);
  second.children.at(-1).click();
  const back = second.querySelector('.reaction-back-option');
  back.click();
  assert.equal(env.card.querySelector('.reaction-picker-tray'), second, 'Back keeps the same open tray');
  assert.equal(second.classList.contains('is-expanded'), false);
  assert.equal(second.dataset.mode, 'compact');
  assert.equal(second.children.at(-1).dataset.action, 'more-reactions');
  assert.equal(second.children.at(-1).getAttribute('aria-expanded'), 'false');
  assert.equal(env.doc.activeElement, second.children.at(-1), 'Back returns focus to More');

  // Clicking the header More toggle again also collapses.
  second.children.at(-1).click();
  second.querySelector('[data-action="more-reactions"]').click();
  assert.equal(second.dataset.mode, 'compact');
  assert.equal(second.children.at(-1).dataset.action, 'more-reactions');

  // Escape closes the whole picker even from the expanded grid and restores focus.
  second.children.at(-1).click();
  assert.equal(second.dataset.mode, 'expanded');
  const focused = env.doc.activeElement;
  assert.equal(focused.classList.contains('reaction-extra-option'), true);
  const escape = pressKey(focused, 'Escape');
  assert.equal(escape.defaultPrevented, true);
  assert.equal(env.card.querySelector('.reaction-picker-tray'), null);
  assert.equal(env.doc.activeElement, env.card);
  assert.deepEqual(env.picks, []);
});

test('expanded picker repositions inside a 320px viewport, above or below, and owns pointer events', async () => {
  const env = makeEnv({
    width: 320,
    height: 640,
    cardRect: rect(0, 560, 320, 60),
  });
  const compact = openWithKeyboard(env.card);
  compact.style.maxWidth = compact.style.maxWidth || '312px';
  const compactBox = trayBox(compact, env.card);
  assert.ok(compactBox.left >= 4 && compactBox.right <= 316, `compact horizontal clamp: ${JSON.stringify(compactBox)}`);
  assert.ok(compactBox.top >= 6 && compactBox.bottom <= 634, `compact vertical clamp: ${JSON.stringify(compactBox)}`);
  assert.equal(compactBox.height, 52);

  compact.children.at(-1).click();
  assert.equal(compact.classList.contains('is-expanded'), true);
  const expandedBox = trayBox(compact, env.card);
  assert.equal(compact.style.maxWidth, '312px');
  assert.equal(compact.style.maxHeight, '628px');
  assert.equal(expandedBox.width, 312);
  assert.equal(expandedBox.height, 300);
  assert.ok(expandedBox.left >= 4 && expandedBox.right <= 316, `expanded horizontal clamp: ${JSON.stringify(expandedBox)}`);
  assert.ok(expandedBox.top >= 6 && expandedBox.bottom <= 634, `expanded vertical clamp: ${JSON.stringify(expandedBox)}`);
  assert.notEqual(compact.style.top, undefined);
  assert.ok(expandedBox.top < compactBox.top, 'expanded picker repositions upward when its height grows');
  assert.ok(expandedBox.bottom <= 555, 'expanded picker stays clear of the anchor edge');
  assert.ok(expandedBox.bottom <= 634);

  // A focused grid button keeps hover/leave and pointerdown inside the tray owned.
  const extra = compact.querySelector('.reaction-extra-option[data-emoji="✨"]');
  assert.equal(env.doc.activeElement, compact.querySelector('.reaction-extra-option'));
  env.card.dispatchEvent({ type: 'pointerleave', pointerType: 'mouse' });
  await new Promise((resolve) => setTimeout(resolve, 280));
  assert.equal(env.card.querySelector('.reaction-picker-tray'), compact, 'mouse leave does not close a focused expanded tray');
  extra.dispatchEvent({
    type: 'pointerdown', pointerType: 'touch', pointerId: 9, button: 0, isPrimary: true, clientX: 40, clientY: 400,
  });
  extra.dispatchEvent({
    type: 'pointermove', pointerType: 'mouse', pointerId: 9, buttons: 0, clientX: 40, clientY: 400,
  });
  await new Promise((resolve) => setTimeout(resolve, 330));
  assert.equal(env.card.querySelector('.reaction-picker-tray'), compact, 'pointer events inside the expanded grid stay owned');
  assert.equal(env.card.classList.contains('reaction-hold'), false);

  // Near the top edge the compact tray opens below, and the expanded tray stays below/clamped.
  const topEnv = makeEnv({ width: 320, height: 640, cardRect: rect(0, 20, 320, 60) });
  const topTray = openWithKeyboard(topEnv.card);
  const topCompact = trayBox(topTray, topEnv.card);
  assert.equal(topTray.classList.contains('below'), true);
  assert.ok(topCompact.top >= 80 && topCompact.bottom <= 634, `top compact clamp: ${JSON.stringify(topCompact)}`);
  topTray.children.at(-1).click();
  const topExpanded = trayBox(topTray, topEnv.card);
  assert.equal(topTray.classList.contains('below'), true);
  assert.ok(topExpanded.top >= 80 && topExpanded.bottom <= 634, `top expanded clamp: ${JSON.stringify(topExpanded)}`);
  assert.ok(topExpanded.left >= 4 && topExpanded.right <= 316);

  // Pointer hover still opens the compact tray with the pointer point as anchor.
  const hoverEnv = makeEnv({ width: 320, height: 640, cardRect: rect(0, 260, 320, 60) });
  hoverEnv.card.dispatchEvent({
    type: 'pointermove', pointerType: 'mouse', buttons: 0, target: hoverEnv.card, clientX: 160, clientY: 290,
  });
  await new Promise((resolve) => setTimeout(resolve, 320));
  const hoverTray = hoverEnv.card.querySelector('.reaction-picker-tray');
  assert.ok(hoverTray, 'hover opens the compact picker');
  hoverTray.children.at(-1).click();
  assert.equal(hoverTray.classList.contains('is-expanded'), true);
  const hoverBox = trayBox(hoverTray, hoverEnv.card);
  assert.ok(hoverBox.left >= 4 && hoverBox.right <= 316);
  assert.ok(hoverBox.top >= 6 && hoverBox.bottom <= 634);
});

test('one picker per document; outside click, scroll and resize still dismiss it', () => {
  const doc = new FakeDocument(320, 640);
  const first = bindCard(doc, { picks: [] });
  const second = bindCard(doc, { picks: [], cardRect: rect(0, 140, 320, 60) });
  const firstTray = openWithKeyboard(first.card);
  assert.ok(firstTray);
  const secondTray = openWithKeyboard(second.card);
  assert.ok(secondTray);
  assert.equal(first.card.querySelector('.reaction-picker-tray'), null, 'opening another picker closes the first');
  assert.equal(second.card.querySelector('.reaction-picker-tray'), secondTray);

  doc.dispatchEvent({ type: 'click', target: doc.body });
  assert.equal(second.card.querySelector('.reaction-picker-tray'), null);

  openWithKeyboard(second.card);
  doc.defaultView.dispatchEvent({ type: 'resize' });
  assert.equal(second.card.querySelector('.reaction-picker-tray'), null);

  openWithKeyboard(second.card);
  doc.documentElement.scrollTop = 80;
  doc.dispatchEvent({ type: 'scroll' });
  assert.equal(second.card.querySelector('.reaction-picker-tray'), null);

  openWithKeyboard(second.card);
  second.picker.close();
  assert.equal(second.card.querySelector('.reaction-picker-tray'), null);
  openWithKeyboard(first.card);
  dismissReactions(doc, first.card);
  assert.equal(first.card.querySelector('.reaction-picker-tray'), null);
});
