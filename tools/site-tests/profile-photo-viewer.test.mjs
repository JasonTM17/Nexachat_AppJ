import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createAuthorDialog } from '../../site/social/feed/author-dialog.js';
import {
  PROFILE_PHOTO_COPY,
  createProfilePhotoViewer,
  profilePhotoCopy,
  profilePhotoInitials,
} from '../../site/social/feed/profile-photo-viewer.js';

const HTML = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
const APP_JS = readFileSync(new URL('../../site/social/social-app.js', import.meta.url), 'utf8');
const DIALOGS_CSS = readFileSync(new URL('../../site/social/styles/dialogs.css', import.meta.url), 'utf8');

const VOID_TAGS = new Set([
  'meta', 'link', 'input', 'img', 'br', 'hr', 'path', 'circle', 'rect', 'line',
  'polyline', 'polygon', 'use', 'stop', 'ellipse', 'source', 'track',
]);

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
      if (!el.hasAttribute(m[1])) return false;
      const val = m[2] !== undefined ? m[2] : m[3];
      if (val !== undefined && el.getAttribute(m[1]) !== val) return false;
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
    if (!parts.length || !matchesSimple(el, parts[parts.length - 1])) return false;
    let cur = el.parentElement;
    for (let i = parts.length - 2; i >= 0; i -= 1) {
      while (cur && !matchesSimple(cur, parts[i])) cur = cur.parentElement;
      if (!cur) return false;
      cur = cur.parentElement;
    }
    return true;
  });
}

class TestNode {
  constructor(doc, tagName) {
    this.ownerDocument = doc;
    this.tagName = String(tagName).toUpperCase();
    this.parentElement = null;
    this._attrs = new Map();
    this._children = [];
    this._listeners = new Map();
    this._text = '';
    this.style = {};
    this.classList = {
      add: (...names) => {
        const set = new Set(this.className.split(/\s+/).filter(Boolean));
        for (const name of names) if (name) set.add(name);
        this.className = [...set].join(' ');
      },
      remove: (...names) => {
        const set = new Set(this.className.split(/\s+/).filter(Boolean));
        for (const name of names) set.delete(name);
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
        const attr = `data-${String(prop).replace(/[A-Z]/g, (m) => `-${m.toLowerCase()}`)}`;
        return this.getAttribute(attr) ?? undefined;
      },
      set: (_, prop, value) => {
        const attr = `data-${String(prop).replace(/[A-Z]/g, (m) => `-${m.toLowerCase()}`)}`;
        this.setAttribute(attr, String(value));
        return true;
      },
    });
  }

  get id() { return this.getAttribute('id') || ''; }
  set id(value) { this.setAttribute('id', value); }
  get className() { return this.getAttribute('class') || ''; }
  set className(value) { this.setAttribute('class', value); }
  get hidden() { return this.hasAttribute('hidden'); }
  set hidden(value) { if (value) this.setAttribute('hidden', ''); else this.removeAttribute('hidden'); }
  get disabled() { return this.hasAttribute('disabled'); }
  set disabled(value) { if (value) this.setAttribute('disabled', ''); else this.removeAttribute('disabled'); }
  get open() { return this.hasAttribute('open'); }
  set open(value) { if (value) this.setAttribute('open', ''); else this.removeAttribute('open'); }
  get src() { return this.getAttribute('src') || ''; }
  set src(value) {
    if (value == null || value === '') this.removeAttribute('src');
    else this.setAttribute('src', String(value));
  }
  get alt() { return this.getAttribute('alt') || ''; }
  set alt(value) { this.setAttribute('alt', value == null ? '' : String(value)); }
  get children() { return this._children; }
  get firstElementChild() { return this._children[0] || null; }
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
    return this._children.map((child) => child.textContent).join('') + this._text;
  }
  set textContent(value) {
    const hadChildren = this._children.length > 0;
    const next = value == null ? '' : String(value);
    const changed = next !== this._text;
    for (const child of this._children) child.parentElement = null;
    this._children = [];
    this._text = next;
    if (hadChildren) this.ownerDocument?._notify({ type: 'childList', target: this });
    if (changed) this.ownerDocument?._notify({ type: 'characterData', target: this });
  }

  getAttribute(name) {
    const key = String(name).toLowerCase();
    return this._attrs.has(key) ? this._attrs.get(key) : null;
  }
  setAttribute(name, value) {
    const key = String(name).toLowerCase();
    const next = String(value);
    if (this._attrs.get(key) === next) return;
    this._attrs.set(key, next);
    this.ownerDocument?._notify({ type: 'attributes', target: this, attributeName: key });
  }
  removeAttribute(name) {
    const key = String(name).toLowerCase();
    if (!this._attrs.has(key)) return;
    this._attrs.delete(key);
    this.ownerDocument?._notify({ type: 'attributes', target: this, attributeName: key });
  }
  hasAttribute(name) {
    return this._attrs.has(String(name).toLowerCase());
  }

  appendChild(child) {
    if (child.parentElement) child.remove();
    child.parentElement = this;
    this._children.push(child);
    this.ownerDocument?._notify({ type: 'childList', target: this });
    return child;
  }
  append(...nodes) {
    for (const node of nodes) {
      if (typeof node === 'string') this._text += node;
      else this.appendChild(node);
    }
  }
  insertBefore(newNode, refNode) {
    if (!refNode) return this.appendChild(newNode);
    if (newNode.parentElement) newNode.remove();
    const idx = this._children.indexOf(refNode);
    if (idx < 0) return this.appendChild(newNode);
    newNode.parentElement = this;
    this._children.splice(idx, 0, newNode);
    this.ownerDocument?._notify({ type: 'childList', target: this });
    return newNode;
  }
  replaceChildren(...nodes) {
    for (const child of this._children) child.parentElement = null;
    this._children = [];
    this._text = '';
    for (const node of nodes) {
      if (typeof node === 'string') this._text += node;
      else {
        node.parentElement = this;
        this._children.push(node);
      }
    }
    this.ownerDocument?._notify({ type: 'childList', target: this });
  }
  remove() {
    if (!this.parentElement) return;
    const idx = this.parentElement._children.indexOf(this);
    if (idx >= 0) this.parentElement._children.splice(idx, 1);
    const parent = this.parentElement;
    this.parentElement = null;
    this.ownerDocument?._notify({ type: 'childList', target: parent });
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
    this._listeners.get(String(type))?.delete(fn);
  }
  dispatchEvent(event) {
    const ev = event;
    ev.type = String(event.type);
    if (ev.target === undefined) ev.target = this;
    ev.currentTarget = this;
    if (typeof ev.preventDefault !== 'function') {
      ev.defaultPrevented = false;
      ev.preventDefault = () => { ev.defaultPrevented = true; };
    }
    for (const fn of [...(this._listeners.get(ev.type) || [])]) fn.call(this, ev);
    return !ev.defaultPrevented;
  }
  click() {
    if (this.disabled) return false;
    return this.dispatchEvent({ type: 'click' });
  }
  focus() {
    if (this.disabled || this.hidden || this.closest('[hidden]')) return false;
    for (let cur = this; cur; cur = cur.parentElement) {
      if (cur.tagName === 'DIALOG' && !cur.open) return false;
    }
    this.ownerDocument.activeElement = this;
    return true;
  }
  showModal() {
    this.open = true;
  }
  close() {
    if (!this.open) return;
    this.open = false;
    this.dispatchEvent({ type: 'close' });
  }
}

class FakeMutationObserver {
  constructor(doc, callback) {
    this.doc = doc;
    this.callback = callback;
    this.registrations = [];
    this.records = [];
    this.scheduled = false;
    doc._observers.add(this);
  }
  observe(target, options = {}) {
    this.registrations.push({ target, options });
  }
  disconnect() {
    this.registrations = [];
    this.doc._observers.delete(this);
  }
  _accepts(record) {
    return this.registrations.some(({ target, options }) => {
      const within = record.target === target || (options.subtree && target.contains(record.target));
      if (!within) return false;
      if (record.type === 'attributes') {
        if (!options.attributes) return false;
        if (options.attributeFilter && !options.attributeFilter.includes(record.attributeName)) return false;
        return record.target === target || Boolean(options.subtree);
      }
      if (record.type === 'childList') return Boolean(options.childList);
      if (record.type === 'characterData') return Boolean(options.characterData);
      return false;
    });
  }
  _enqueue(record) {
    if (!this._accepts(record)) return;
    this.records.push(record);
    if (this.scheduled) return;
    this.scheduled = true;
    queueMicrotask(() => {
      this.scheduled = false;
      const records = this.records;
      this.records = [];
      if (!this.doc._observers.has(this)) return;
      this.callback(records, this);
    });
  }
}

class TestDocument {
  constructor() {
    this._observers = new Set();
    this.documentElement = new TestNode(this, 'html');
    this.body = new TestNode(this, 'body');
    this.documentElement.appendChild(this.body);
    this.documentElement.lang = 'vi';
    this.activeElement = this.body;
    this.hidden = false;
    const doc = this;
    this.defaultView = {
      MutationObserver: class extends FakeMutationObserver {
        constructor(callback) { super(doc, callback); }
      },
    };
  }
  _notify(record) {
    for (const observer of [...this._observers]) observer._enqueue(record);
  }
  createElement(tag) {
    return new TestNode(this, tag);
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
  addEventListener() {}
  removeEventListener() {}
}

function extractDialog(html, id) {
  const idIndex = html.indexOf(`id="${id}"`);
  assert.ok(idIndex > 0, `index.html must contain #${id}`);
  const open = html.lastIndexOf('<dialog', idIndex);
  assert.ok(open >= 0, `#${id} must be a <dialog>`);
  const re = /<dialog\b|<\/dialog>/g;
  re.lastIndex = open;
  let depth = 0;
  let end = -1;
  let match;
  while ((match = re.exec(html)) !== null) {
    if (match[0].startsWith('</')) {
      depth -= 1;
      if (depth === 0) {
        end = match.index + match[0].length;
        break;
      }
    } else {
      depth += 1;
    }
  }
  assert.ok(end > open, `#${id} must be a closed <dialog>`);
  return html.slice(open, end);
}

function parseFragment(doc, html) {
  const container = doc.createElement('div');
  const stack = [container];
  const tokenRe = /<!--[\s\S]*?-->|<\/([a-zA-Z][\w-]*)>|<([a-zA-Z][\w-]*)([^>]*?)\s*(\/?)>|([^<]+)/g;
  let m;
  while ((m = tokenRe.exec(html)) !== null) {
    const parent = stack[stack.length - 1];
    if (m[1]) {
      const closing = m[1].toUpperCase();
      while (stack.length > 1 && stack[stack.length - 1].tagName !== closing) stack.pop();
      if (stack.length > 1) stack.pop();
    } else if (m[2]) {
      const tag = m[2].toLowerCase();
      const node = doc.createElement(tag);
      const attrRe = /([a-zA-Z_:][\w:.-]*)(?:=(?:"([^"]*)"|'([^']*)'))?/g;
      let am;
      while ((am = attrRe.exec(m[3])) !== null) {
        node._attrs.set(am[1].toLowerCase(), am[2] !== undefined ? am[2] : (am[3] !== undefined ? am[3] : ''));
      }
      parent.appendChild(node);
      if (!m[4] && !VOID_TAGS.has(tag)) stack.push(node);
    } else if (m[5]) {
      const txt = m[5].replace(/\s+/g, ' ').trim();
      if (txt) parent._text += (parent._text ? ' ' : '') + txt;
    }
  }
  return container;
}

function createDocumentFromIndex() {
  const doc = new TestDocument();
  const markup = extractDialog(HTML, 'author-dialog') + extractDialog(HTML, 'profile-photo-viewer');
  const fragment = parseFragment(doc, markup);
  for (const child of [...fragment._children]) {
    child.parentElement = null;
    doc.body.appendChild(child);
  }
  return doc;
}

const flush = () => new Promise((resolve) => setTimeout(resolve, 0));
const $ = (doc, id) => doc.getElementById(id);

function createViewerFixture({ openProfile = true } = {}) {
  const doc = createDocumentFromIndex();
  const viewer = createProfilePhotoViewer({
    document: doc,
    language: () => (doc.documentElement.lang === 'en' ? 'en' : 'vi'),
  });
  const authorDialog = $(doc, 'author-dialog');
  if (openProfile) authorDialog.showModal();
  return {
    doc,
    viewer,
    authorDialog,
    coverTrigger: $(doc, 'author-cover-trigger'),
    avatarTrigger: $(doc, 'author-avatar-trigger'),
    viewerEl: $(doc, 'profile-photo-viewer'),
    caption: $(doc, 'profile-photo-viewer-caption'),
    counter: $(doc, 'profile-photo-viewer-counter'),
    closeBtn: $(doc, 'profile-photo-viewer-close'),
    stage: $(doc, 'profile-photo-viewer-stage'),
    frame: $(doc, 'profile-photo-viewer-frame'),
    img: $(doc, 'profile-photo-viewer-img'),
    loading: $(doc, 'profile-photo-viewer-loading'),
    loadingText: $(doc, 'profile-photo-viewer-loading-text'),
    fallback: $(doc, 'profile-photo-viewer-fallback'),
    fallbackAvatar: $(doc, 'profile-photo-viewer-fallback-avatar'),
    fallbackName: $(doc, 'profile-photo-viewer-fallback-name'),
    fallbackText: $(doc, 'profile-photo-viewer-fallback-text'),
    prev: $(doc, 'profile-photo-viewer-prev'),
    next: $(doc, 'profile-photo-viewer-next'),
  };
}

function setProfileImages(fx, { name = 'Nhật Nam', cover = null, avatar = null } = {}) {
  const doc = fx.doc;
  $(doc, 'author-dialog-title').textContent = name;
  const coverImg = $(doc, 'author-cover').querySelector('img');
  if (cover) {
    coverImg.setAttribute('src', cover);
    coverImg.hidden = false;
  } else {
    coverImg.removeAttribute('src');
    coverImg.hidden = true;
  }
  const avatarHost = $(doc, 'author-dialog-avatar');
  const node = doc.createElement('span');
  node.setAttribute('class', 'avatar-initial avatar-lg');
  if (avatar) {
    const img = doc.createElement('img');
    img.setAttribute('class', 'avatar-img');
    img.setAttribute('src', avatar);
    node.appendChild(img);
  } else {
    node.textContent = profilePhotoInitials(name);
  }
  avatarHost.replaceChildren(node);
  fx.viewer.sync();
  return { coverImg, avatarImg: avatarHost.querySelector('img.avatar-img') };
}

test('profile photo viewer markup and styles expose accessible triggers and a fullscreen dialog', () => {
  const doc = createDocumentFromIndex();
  const cover = $(doc, 'author-cover');
  const coverTrigger = $(doc, 'author-cover-trigger');
  const avatar = $(doc, 'author-dialog-avatar');
  const avatarTrigger = $(doc, 'author-avatar-trigger');

  assert.equal(cover.getAttribute('aria-hidden'), 'true');
  assert.ok(cover.querySelector('img'), '#author-cover keeps the appearance.js cover image');
  assert.equal(cover.parentElement.className, 'author-profile-cover-wrap');
  assert.equal(coverTrigger.parentElement, cover.parentElement);
  assert.equal(avatar.parentElement.className, 'author-profile-avatar-wrap');
  assert.equal(avatarTrigger.parentElement, avatar.parentElement);

  for (const trigger of [coverTrigger, avatarTrigger]) {
    assert.equal(trigger.tagName, 'BUTTON');
    assert.equal(trigger.getAttribute('type'), 'button');
    assert.equal(trigger.getAttribute('aria-haspopup'), 'dialog');
    assert.equal(trigger.getAttribute('aria-controls'), 'profile-photo-viewer');
    assert.equal(trigger.hidden, true, 'triggers start hidden until an image is rendered');
    assert.match(trigger.getAttribute('aria-label'), /^Xem ảnh/);
    assert.ok(trigger.querySelector('.author-photo-cue svg'), 'trigger carries a decorative zoom cue');
  }
  assert.match(coverTrigger.getAttribute('aria-label'), /ảnh bìa/);
  assert.match(avatarTrigger.getAttribute('aria-label'), /ảnh đại diện/);

  // The author dialog and its photo viewer load lazily with the author chunk.
  assert.doesNotMatch(HTML, /<link rel="modulepreload" href="(?:\/social\/v\/[0-9a-f]+)?\/social\/feed\/profile-photo-viewer\.js">/);
  const authorDialog = readFileSync(new URL('../../site/social/feed/author-dialog.js', import.meta.url), 'utf8');
  assert.match(authorDialog, /from '\.\/profile-photo-viewer\.js'/);
  assert.match(APP_JS, /import\('\.\/feed\/author-dialog\.js'\)/);

  const viewerEl = $(doc, 'profile-photo-viewer');
  assert.equal(viewerEl.tagName, 'DIALOG');
  assert.equal(viewerEl.getAttribute('aria-labelledby'), 'profile-photo-viewer-caption');
  assert.equal($(doc, 'profile-photo-viewer-close').tagName, 'BUTTON');
  assert.equal($(doc, 'profile-photo-viewer-close').getAttribute('aria-label'), 'Đóng');
  assert.equal($(doc, 'profile-photo-viewer-img').hidden, true);
  assert.equal($(doc, 'profile-photo-viewer-loading').hidden, true);
  assert.equal($(doc, 'profile-photo-viewer-fallback').hidden, true);
  assert.equal($(doc, 'profile-photo-viewer-counter').hidden, true);
  assert.equal($(doc, 'profile-photo-viewer-prev').hidden, true);
  assert.equal($(doc, 'profile-photo-viewer-next').hidden, true);

  assert.match(DIALOGS_CSS, /\.profile-photo-viewer\s*\{[^}]*position:\s*fixed;[^}]*height:\s*100dvh;/);
  assert.match(DIALOGS_CSS, /\.profile-photo-viewer-img\s*\{[^}]*max-width:\s*min\(96vw,\s*100%\);[^}]*max-height:\s*min\(90dvh,\s*100%\);[^}]*object-fit:\s*contain;/);
  assert.match(DIALOGS_CSS, /\.author-photo-trigger\s*\{[^}]*min-width:\s*44px;[^}]*min-height:\s*44px;/);
  assert.match(DIALOGS_CSS, /\.author-photo-trigger:hover \.author-photo-cue,\s*\.author-photo-trigger:focus-visible \.author-photo-cue\s*\{[^}]*opacity:\s*1;/);
  assert.match(DIALOGS_CSS, /\.author-photo-trigger:focus-visible\s*\{[^}]*outline:\s*3px solid var\(--primary\);/);
  assert.match(DIALOGS_CSS, /\.profile-photo-viewer \[hidden\]\s*\{\s*display:\s*none !important;\s*\}/);
  assert.match(DIALOGS_CSS, /\.profile-photo-viewer-btn:focus-visible\s*\{[^}]*outline:\s*2px solid #fff;/);
  assert.match(DIALOGS_CSS, /\.profile-photo-viewer::backdrop\s*\{[^}]*background:/);
  assert.match(DIALOGS_CSS, /html\.profile-photo-viewer-locked,\s*html\.profile-photo-viewer-locked body\s*\{\s*overflow:\s*hidden;/);
  assert.match(DIALOGS_CSS, /html\.profile-photo-viewer-locked\s*\{\s*scrollbar-gutter:\s*auto;\s*\}/);
  assert.match(DIALOGS_CSS, /@media \(hover: none\)\s*\{[^}]*\.author-photo-cue\s*\{\s*opacity:\s*1;/);
  assert.match(DIALOGS_CSS, /@media \(prefers-reduced-motion: reduce\)\s*\{[^}]*\.profile-photo-viewer\s*\{\s*transition:\s*none;/);
  assert.match(DIALOGS_CSS, /@starting-style\s*\{\s*\.profile-photo-viewer\[open\]\s*\{\s*opacity:\s*0;/);
});

test('cover and avatar triggers stay hidden and inert when the profile has no photos', () => {
  const fx = createViewerFixture();
  const { coverImg, avatarImg } = setProfileImages(fx, { cover: null, avatar: null });
  assert.equal(coverImg.hidden, true);
  assert.equal(avatarImg, null);
  assert.equal(fx.coverTrigger.hidden, true);
  assert.equal(fx.avatarTrigger.hidden, true);
  assert.equal(fx.coverTrigger.focus(), false, 'hidden triggers are not keyboard focusable');

  fx.coverTrigger.click();
  fx.avatarTrigger.click();
  assert.equal(fx.viewer.isOpen(), false);
  assert.equal(fx.viewerEl.open, false);
  assert.equal(fx.doc.documentElement.classList.contains('profile-photo-viewer-locked'), false);
});

test('clicking a cover-only profile opens the viewer with loading state then the sharp cover image', () => {
  const fx = createViewerFixture();
  setProfileImages(fx, { name: 'Nhật Nam', cover: 'blob:cover-1', avatar: null });
  assert.equal(fx.coverTrigger.hidden, false);
  assert.equal(fx.avatarTrigger.hidden, true);
  assert.equal(fx.coverTrigger.getAttribute('aria-label'), 'Xem ảnh bìa của Nhật Nam');

  fx.coverTrigger.click();
  assert.equal(fx.viewer.isOpen(), true);
  assert.equal(fx.viewerEl.open, true);
  assert.equal(fx.img.getAttribute('src'), 'blob:cover-1');
  assert.equal(fx.img.getAttribute('alt'), 'Ảnh bìa của Nhật Nam');
  assert.equal(fx.caption.textContent, 'Nhật Nam · Ảnh bìa');
  assert.equal(fx.counter.hidden, true, 'single photo has no gallery counter');
  assert.equal(fx.prev.hidden, true);
  assert.equal(fx.next.hidden, true);
  assert.equal(fx.loading.hidden, false, 'loading placeholder shows before the image resolves');
  assert.equal(fx.img.hidden, true);
  assert.equal(fx.fallback.hidden, true);
  assert.equal(fx.loadingText.textContent, 'Đang tải ảnh…');
  assert.equal(fx.doc.activeElement, fx.closeBtn, 'focus moves into the viewer');
  assert.equal(fx.doc.documentElement.classList.contains('profile-photo-viewer-locked'), true);

  fx.img.dispatchEvent({ type: 'load' });
  assert.equal(fx.img.hidden, false);
  assert.equal(fx.loading.hidden, true);
  assert.equal(fx.fallback.hidden, true);
});

test('cover and avatar form a two-photo gallery with counter, prev/next buttons and arrow keys', () => {
  const fx = createViewerFixture();
  setProfileImages(fx, { cover: 'blob:cover-2', avatar: 'blob:avatar-2' });
  assert.equal(fx.coverTrigger.hidden, false);
  assert.equal(fx.avatarTrigger.hidden, false);
  assert.equal(fx.avatarTrigger.getAttribute('aria-label'), 'Xem ảnh đại diện của Nhật Nam');

  fx.avatarTrigger.click();
  assert.equal(fx.viewer.isOpen(), true);
  assert.equal(fx.viewer.currentIndex(), 1);
  assert.equal(fx.img.getAttribute('src'), 'blob:avatar-2');
  assert.equal(fx.caption.textContent, 'Nhật Nam · Ảnh đại diện');
  assert.equal(fx.counter.hidden, false);
  assert.equal(fx.counter.textContent, '2/2');
  assert.equal(fx.prev.hidden, false);
  assert.equal(fx.next.hidden, false);
  assert.equal(fx.prev.getAttribute('aria-label'), 'Ảnh trước');
  assert.equal(fx.next.getAttribute('aria-label'), 'Ảnh sau');
  assert.equal(fx.closeBtn.getAttribute('aria-label'), 'Đóng');
  assert.equal(fx.img.getAttribute('alt'), 'Ảnh đại diện của Nhật Nam');
  assert.equal(fx.loading.hidden, false);
  fx.img.dispatchEvent({ type: 'load' });
  assert.equal(fx.img.hidden, false);

  fx.next.click();
  assert.equal(fx.viewer.currentIndex(), 0, 'next wraps from avatar to cover');
  assert.equal(fx.counter.textContent, '1/2');
  assert.equal(fx.caption.textContent, 'Nhật Nam · Ảnh bìa');
  assert.equal(fx.img.getAttribute('src'), 'blob:cover-2');
  assert.equal(fx.img.getAttribute('alt'), 'Ảnh bìa của Nhật Nam');
  assert.equal(fx.loading.hidden, false, 'switching photos shows the loader again');
  fx.img.dispatchEvent({ type: 'load' });

  fx.prev.click();
  assert.equal(fx.viewer.currentIndex(), 1);
  assert.equal(fx.counter.textContent, '2/2');
  assert.equal(fx.img.getAttribute('src'), 'blob:avatar-2');

  const left = { type: 'keydown', key: 'ArrowLeft' };
  fx.viewerEl.dispatchEvent(left);
  assert.equal(left.defaultPrevented, true);
  assert.equal(fx.viewer.currentIndex(), 0);
  assert.equal(fx.counter.textContent, '1/2');

  const right = { type: 'keydown', key: 'ArrowRight' };
  fx.viewerEl.dispatchEvent(right);
  assert.equal(right.defaultPrevented, true);
  assert.equal(fx.viewer.currentIndex(), 1);
  assert.equal(fx.counter.textContent, '2/2');

  assert.deepEqual(fx.viewer.items().map((item) => item.kind), ['cover', 'avatar']);
  assert.deepEqual(fx.viewer.items().map((item) => item.src), ['blob:cover-2', 'blob:avatar-2']);
});

test('close button, Escape, cancel and backdrop close the viewer; focus returns to the exact trigger', () => {
  const fx = createViewerFixture();
  setProfileImages(fx, { cover: 'blob:cover-3', avatar: 'blob:avatar-3' });

  // Close button from the cover trigger.
  fx.coverTrigger.click();
  assert.equal(fx.viewer.isOpen(), true);
  fx.closeBtn.click();
  assert.equal(fx.viewer.isOpen(), false);
  assert.equal(fx.viewerEl.open, false);
  assert.equal(fx.doc.activeElement, fx.coverTrigger);
  assert.equal(fx.doc.documentElement.classList.contains('profile-photo-viewer-locked'), false);
  assert.equal(fx.img.getAttribute('src'), null, 'image source is released after close');

  // Escape from the avatar trigger.
  fx.avatarTrigger.click();
  fx.img.dispatchEvent({ type: 'load' });
  assert.equal(fx.viewer.isOpen(), true);
  const escape = { type: 'keydown', key: 'Escape' };
  fx.viewerEl.dispatchEvent(escape);
  assert.equal(escape.defaultPrevented, true);
  assert.equal(fx.viewer.isOpen(), false);
  assert.equal(fx.viewerEl.open, false);
  assert.equal(fx.doc.activeElement, fx.avatarTrigger);

  // Native cancel event also restores focus to the avatar trigger.
  fx.avatarTrigger.click();
  const cancel = { type: 'cancel' };
  fx.viewerEl.dispatchEvent(cancel);
  assert.equal(cancel.defaultPrevented, true);
  assert.equal(fx.viewer.isOpen(), false);
  assert.equal(fx.doc.activeElement, fx.avatarTrigger);

  // Clicking the image itself must not dismiss the viewer.
  fx.coverTrigger.click();
  fx.viewerEl.dispatchEvent({ type: 'click', target: fx.img });
  assert.equal(fx.viewer.isOpen(), true);

  // Clicking the dark stage/backdrop closes and returns focus to the cover trigger.
  fx.viewerEl.dispatchEvent({ type: 'click', target: fx.stage });
  assert.equal(fx.viewer.isOpen(), false);
  assert.equal(fx.doc.activeElement, fx.coverTrigger);

  // Clicking the dialog backdrop element itself also closes.
  fx.coverTrigger.click();
  fx.viewerEl.dispatchEvent({ type: 'click', target: fx.viewerEl });
  assert.equal(fx.viewer.isOpen(), false);
  assert.equal(fx.doc.activeElement, fx.coverTrigger);
});

test('image load failures show a localized initials fallback and recover on the next photo', () => {
  const fx = createViewerFixture();
  setProfileImages(fx, { name: 'Nhật Nam', cover: 'blob:broken-cover', avatar: 'blob:avatar-4' });
  fx.coverTrigger.click();
  fx.img.dispatchEvent({ type: 'error' });

  assert.equal(fx.img.hidden, true, 'broken icon stays hidden');
  assert.equal(fx.img.getAttribute('src'), null);
  assert.equal(fx.loading.hidden, true);
  assert.equal(fx.fallback.hidden, false);
  assert.equal(fx.fallbackAvatar.textContent, 'NN');
  assert.equal(fx.fallbackName.textContent, 'Nhật Nam');
  assert.equal(fx.fallbackText.textContent, 'Không thể tải ảnh');
  assert.equal(fx.caption.textContent, 'Nhật Nam · Ảnh bìa');

  // Switching to the next photo resets the error state and loads the avatar.
  fx.next.click();
  assert.equal(fx.fallback.hidden, true);
  assert.equal(fx.loading.hidden, false);
  assert.equal(fx.img.getAttribute('src'), 'blob:avatar-4');
  fx.img.dispatchEvent({ type: 'load' });
  assert.equal(fx.img.hidden, false);
  assert.equal(fx.fallback.hidden, true);

  // A second failure on the avatar also falls back gracefully.
  fx.img.dispatchEvent({ type: 'error' });
  assert.equal(fx.fallback.hidden, false);
  assert.equal(fx.fallbackText.textContent, 'Không thể tải ảnh');
  assert.equal(fx.fallbackName.textContent, 'Nhật Nam');
});

test('viewer and trigger labels localize between Vietnamese and English', () => {
  for (const language of ['vi', 'en']) {
    assert.deepEqual(Object.keys(PROFILE_PHOTO_COPY[language]).sort(), Object.keys(PROFILE_PHOTO_COPY.vi).sort());
  }
  assert.equal(profilePhotoCopy('vi').close, 'Đóng');
  assert.equal(profilePhotoCopy('en').close, 'Close');
  assert.equal(profilePhotoCopy('fr').close, 'Đóng', 'unsupported language falls back to Vietnamese');
  assert.equal(profilePhotoInitials('Nhật Nam'), 'NN');

  const fx = createViewerFixture();
  setProfileImages(fx, { name: 'Nhật Nam', cover: 'blob:cover-5', avatar: 'blob:avatar-5' });
  fx.coverTrigger.click();
  fx.img.dispatchEvent({ type: 'error' });
  assert.equal(fx.coverTrigger.getAttribute('aria-label'), 'Xem ảnh bìa của Nhật Nam');
  assert.equal(fx.avatarTrigger.getAttribute('aria-label'), 'Xem ảnh đại diện của Nhật Nam');
  assert.equal(fx.fallbackText.textContent, 'Không thể tải ảnh');

  fx.doc.documentElement.lang = 'en';
  fx.viewer.translate();
  assert.equal(fx.coverTrigger.getAttribute('aria-label'), "View Nhật Nam's cover photo");
  assert.equal(fx.avatarTrigger.getAttribute('aria-label'), "View Nhật Nam's profile photo");
  assert.equal(fx.caption.textContent, 'Nhật Nam · Cover photo');
  assert.equal(fx.img.getAttribute('alt'), "Nhật Nam's cover photo");
  assert.equal(fx.closeBtn.getAttribute('aria-label'), 'Close');
  assert.equal(fx.prev.getAttribute('aria-label'), 'Previous photo');
  assert.equal(fx.next.getAttribute('aria-label'), 'Next photo');
  assert.equal(fx.loadingText.textContent, 'Loading photo…');
  assert.equal(fx.fallbackText.textContent, 'Could not load photo');

  fx.next.click();
  fx.viewer.translate();
  assert.equal(fx.caption.textContent, 'Nhật Nam · Profile photo');
  assert.equal(fx.img.getAttribute('alt'), "Nhật Nam's profile photo");

  fx.doc.documentElement.lang = 'vi';
  fx.viewer.translate();
  assert.equal(fx.caption.textContent, 'Nhật Nam · Ảnh đại diện');
  assert.equal(fx.closeBtn.getAttribute('aria-label'), 'Đóng');
  assert.equal(fx.coverTrigger.getAttribute('aria-label'), 'Xem ảnh bìa của Nhật Nam');
});

test('viewer is hidden outside the profile dialog and closes when the profile dialog closes', async () => {
  const fx = createViewerFixture({ openProfile: false });
  setProfileImages(fx, { cover: 'blob:cover-6', avatar: 'blob:avatar-6' });
  assert.equal(fx.coverTrigger.hidden, true, 'triggers require an open profile dialog');
  assert.equal(fx.avatarTrigger.hidden, true);

  fx.authorDialog.showModal();
  await flush();
  assert.equal(fx.coverTrigger.hidden, false, 'observer reveals triggers when the profile dialog opens');
  assert.equal(fx.avatarTrigger.hidden, false);

  fx.coverTrigger.click();
  assert.equal(fx.viewer.isOpen(), true);
  fx.authorDialog.close();
  await flush();
  assert.equal(fx.viewer.isOpen(), false, 'viewer closes with its parent profile dialog');
  assert.equal(fx.viewerEl.open, false);
  assert.equal(fx.doc.documentElement.classList.contains('profile-photo-viewer-locked'), false);
  assert.equal(fx.coverTrigger.hidden, true);
  assert.equal(fx.avatarTrigger.hidden, true);
});

test('async avatar and cover image arrivals reveal triggers without manual sync', async () => {
  const fx = createViewerFixture();
  const title = $(fx.doc, 'author-dialog-title');
  title.textContent = 'Mai Anh';
  const coverImg = $(fx.doc, 'author-cover').querySelector('img');
  assert.equal(fx.coverTrigger.hidden, true);

  // Cover blob painted later (same sequence appearance.js uses).
  await flush();
  coverImg.setAttribute('src', 'blob:late-cover');
  coverImg.hidden = false;
  await flush();
  assert.equal(fx.coverTrigger.hidden, false);
  assert.equal(fx.coverTrigger.getAttribute('aria-label'), 'Xem ảnh bìa của Mai Anh');
  assert.equal(fx.avatarTrigger.hidden, true);

  // Avatar image appended later inside the avatar host.
  const avatarHost = $(fx.doc, 'author-dialog-avatar');
  const node = fx.doc.createElement('span');
  node.setAttribute('class', 'avatar-initial avatar-lg');
  const avatarImg = fx.doc.createElement('img');
  avatarImg.setAttribute('class', 'avatar-img');
  node.appendChild(avatarImg);
  avatarHost.replaceChildren(node);
  await flush();
  assert.equal(fx.avatarTrigger.hidden, true, 'initials-only node has no src yet');
  avatarImg.setAttribute('src', 'blob:late-avatar');
  await flush();
  assert.equal(fx.avatarTrigger.hidden, false);
  assert.equal(fx.avatarTrigger.getAttribute('aria-label'), 'Xem ảnh đại diện của Mai Anh');

  // Removing the image source hides the trigger again.
  avatarImg.removeAttribute('src');
  await flush();
  assert.equal(fx.avatarTrigger.hidden, true);
});

test('profile photo viewer upgrades an avatar variant preview to the full-size original and keeps the preview on failure', async () => {
  const avatarUuid = '11111111-1111-1111-1111-111111111111';
  const avatarPath = `/api/v1/files/avatars/${avatarUuid}.png`;
  const coverPath = '/api/v1/files/avatars/22222222-2222-4222-8222-222222222222.jpg';
  const profile = {
    userId: 'u-nhat',
    displayName: 'Nhật Nam',
    postCount: 0,
    friendshipStatus: 'NONE',
    coverUrl: coverPath,
    avatarUrl: avatarPath,
  };
  const calls = [];
  const resolvers = [];
  const fx = createAuthorDialogFixture({
    profile,
    loadFullPhoto: (path) => {
      calls.push(path);
      return new Promise((resolve, reject) => resolvers.push({ resolve, reject }));
    },
  });
  const { doc, authors } = fx;
  const avatarTrigger = $(doc, 'author-avatar-trigger');
  const viewerEl = $(doc, 'profile-photo-viewer');
  const img = $(doc, 'profile-photo-viewer-img');

  authors.open('u-nhat', 'Nhật Nam', fx.opener);
  await flush();
  await flush();
  assert.equal(avatarTrigger.hidden, false);
  avatarTrigger.click();
  await flush();
  assert.equal(viewerEl.open, true);
  // The 160w preview renders immediately while the original loads.
  assert.equal(img.getAttribute('src'), `blob:${avatarPath}`);
  assert.deepEqual(calls, [avatarPath], 'viewer requests the raw full-size path without ?w=160');
  assert.equal(resolvers.length, 1);
  resolvers[0].resolve('blob:full-avatar');
  await flush();
  await flush();
  assert.equal(img.getAttribute('src'), 'blob:full-avatar');
  img.dispatchEvent({ type: 'load' });
  assert.equal($(doc, 'profile-photo-viewer-loading').hidden, true);
  assert.equal(img.hidden, false);
  assert.equal($(doc, 'profile-photo-viewer-caption').textContent, 'Nhật Nam · Ảnh đại diện');

  // A failed full-size load falls back to the variant preview instead of error UI.
  $(doc, 'profile-photo-viewer-prev').click();
  await flush();
  assert.equal(img.getAttribute('src'), `blob:${coverPath}`);
  assert.equal(calls.length, 1, 'covers are already full-size and never trigger an upgrade');
  $(doc, 'profile-photo-viewer-next').click();
  await flush();
  assert.equal(resolvers.length, 2);
  resolvers[1].reject(new Error('offline'));
  await flush();
  assert.equal(img.getAttribute('src'), `blob:${avatarPath}`);
  img.dispatchEvent({ type: 'load' });
  assert.equal($(doc, 'profile-photo-viewer-fallback').hidden, true);
  assert.equal($(doc, 'profile-photo-viewer-loading').hidden, true);

  $(doc, 'profile-photo-viewer-close').click();
  await flush();
  assert.equal(viewerEl.open, false);
});

test('profile photo viewer ignores a stale full-size avatar completion after switching photos', async () => {
  const avatarPath = '/api/v1/files/avatars/11111111-1111-1111-1111-111111111111.png';
  const coverPath = '/api/v1/files/avatars/22222222-2222-4222-8222-222222222222.jpg';
  let resolveFull;
  const fx = createAuthorDialogFixture({
    profile: {
      userId: 'u-nhat',
      displayName: 'Nhật Nam',
      postCount: 0,
      friendshipStatus: 'NONE',
      coverUrl: coverPath,
      avatarUrl: avatarPath,
    },
    loadFullPhoto: () => new Promise((resolve) => { resolveFull = resolve; }),
  });
  const { doc, authors } = fx;
  const img = $(doc, 'profile-photo-viewer-img');
  authors.open('u-nhat', 'Nhật Nam', fx.opener);
  await flush();
  await flush();
  $(doc, 'author-avatar-trigger').click();
  await flush();
  assert.equal(img.getAttribute('src'), `blob:${avatarPath}`);
  $(doc, 'profile-photo-viewer-prev').click();
  await flush();
  assert.equal(img.getAttribute('src'), `blob:${coverPath}`);
  resolveFull('blob:full-avatar');
  await flush();
  await flush();
  assert.equal(img.getAttribute('src'), `blob:${coverPath}`, 'stale full-size avatar must not replace the cover');
});

function createAuthorDialogFixture({ viewerId = 'me', profile, avatarAsync = true, loadFullPhoto } = {}) {
  const doc = createDocumentFromIndex();
  const byId = (id) => $(doc, id);
  const els = {
    authorDialog: byId('author-dialog'),
    authorDialogBack: byId('author-dialog-back'),
    authorDialogClose: byId('author-dialog-close'),
    authorDialogBarTitle: byId('author-dialog-bar-title'),
    authorDialogStatus: byId('author-dialog-status'),
    authorDialogTitle: byId('author-dialog-title'),
    authorDialogCount: byId('author-dialog-count'),
    authorDialogBio: byId('author-dialog-bio'),
    authorDialogRelationBadge: byId('author-dialog-relation-badge'),
    authorStatFollowersValue: byId('author-stat-followers-value'),
    authorStatFollowingValue: byId('author-stat-following-value'),
    authorStatFollowersBtn: byId('author-stat-followers-btn'),
    authorStatFollowingBtn: byId('author-stat-following-btn'),
    authorDialogFollow: byId('author-dialog-follow'),
    authorDialogFriend: byId('author-dialog-friend'),
    authorDialogFriendDecline: byId('author-dialog-friend-decline'),
    authorDialogMessage: byId('author-dialog-message'),
    authorDialogFilter: byId('author-dialog-filter'),
    authorDialogAvatar: byId('author-dialog-avatar'),
    authorProfileMainView: byId('author-profile-main-view'),
    authorConnectionsView: byId('author-connections-view'),
    authorProfileTabs: byId('author-profile-tabs'),
    authorTabPosts: byId('author-tab-posts'),
    authorTabShorts: byId('author-tab-shorts'),
    authorProfilePosts: byId('author-profile-posts'),
    authorProfileShorts: byId('author-profile-shorts'),
    authorProfileContentStatus: byId('author-profile-content-status'),
    authorProfileMore: byId('author-profile-more'),
    authorConnectionsList: byId('author-connections-list'),
    authorConnectionsStatus: byId('author-connections-status'),
    authorConnectionsMore: byId('author-connections-more'),
  };
  const ui = {
    el: (tag, className, text) => {
      const node = doc.createElement(tag);
      if (className) node.className = className;
      if (text !== undefined) node.textContent = text;
      return node;
    },
    t: (key) => key,
    actionButton: (text) => {
      const button = doc.createElement('button');
      button.setAttribute('type', 'button');
      button.textContent = text;
      return button;
    },
    setStatus: (node, key) => {
      if (!node) return;
      if (key) node.dataset.statusKey = key;
      else delete node.dataset.statusKey;
    },
    formatTime: () => '',
    createSvgIcon: (path, className) => {
      const svg = doc.createElement('svg');
      if (className) svg.setAttribute('class', className);
      const p = doc.createElement('path');
      p.setAttribute('d', path);
      svg.appendChild(p);
      return svg;
    },
  };
  const createAvatarNode = (person, sizeClass = '') => {
    const node = doc.createElement('span');
    node.setAttribute('class', `avatar-initial ${sizeClass}`.trim());
    node.textContent = profilePhotoInitials(person?.displayName || 'NexaChat');
    if (person?.avatarUrl) {
      node.dataset.avatarUrl = person.avatarUrl;
      const img = doc.createElement('img');
      img.setAttribute('class', 'avatar-img');
      const paint = () => {
        if (node.isConnected) {
          img.setAttribute('src', `blob:${person.avatarUrl}`);
          node.appendChild(img);
        }
      };
      if (avatarAsync) queueMicrotask(paint);
      else paint();
    }
    return node;
  };
  const setCover = (url) => {
    const host = byId('author-cover');
    const img = host.querySelector('img');
    // Same early return as appearance.js setCover: an unchanged cover path is
    // already painted and must not be cleared on re-render/translate.
    if (url && host.dataset.path === url) return;
    img.removeAttribute('src');
    img.hidden = true;
    host.dataset.path = url || '';
    if (!url) return;
    queueMicrotask(() => {
      if (host.dataset.path !== url) return;
      img.setAttribute('src', `blob:${url}`);
      img.hidden = false;
    });
  };
  const client = {
    async request(url) {
      if (url.startsWith('/authors/')) return profile;
      if (url.startsWith('/posts?')) return { items: [], nextCursor: null };
      throw new Error(`Unexpected request: ${url}`);
    },
  };
  const session = { epoch: () => 1, expire() {} };
  const authors = createAuthorDialog({
    document: doc,
    client,
    els,
    session,
    ui,
    viewer: () => ({ id: viewerId }),
    createAvatarNode,
    ...(typeof loadFullPhoto === 'function' ? { loadFullPhoto } : {}),
    setCover,
    shorts: () => ({ clear() {}, openPost() {}, syncAuthorFollow() {} }),
    shortsEnabled: () => false,
    openPost: async () => {},
    applyAuthorFilter: () => {},
    message: () => {},
    membershipChanged: () => {},
    refreshFollowing: () => {},
  });
  const opener = doc.createElement('button');
  opener.setAttribute('type', 'button');
  doc.body.appendChild(opener);
  return { doc, authors, els, opener };
}

test('real author dialog wires cover and avatar triggers for another user and own profile preview', async () => {
  const profile = {
    userId: 'u-nhat',
    displayName: 'Nhật Nam',
    postCount: 0,
    friendshipStatus: 'NONE',
    coverUrl: '/api/v1/users/u-nhat/cover',
    avatarUrl: '/api/v1/users/u-nhat/avatar',
  };
  const fx = createAuthorDialogFixture({ profile });
  const { doc, authors } = fx;
  const coverTrigger = $(doc, 'author-cover-trigger');
  const avatarTrigger = $(doc, 'author-avatar-trigger');
  const viewerEl = $(doc, 'profile-photo-viewer');
  const img = $(doc, 'profile-photo-viewer-img');

  fx.opener.focus();
  authors.open('u-nhat', 'Nhật Nam', fx.opener);
  await flush();
  await flush();

  assert.equal(fx.els.authorDialog.open, true);
  assert.equal($(doc, 'author-dialog-title').textContent, 'Nhật Nam');
  assert.equal(coverTrigger.hidden, false, 'cover trigger appears once the cover blob is painted');
  assert.equal(avatarTrigger.hidden, false, 'avatar trigger appears once the avatar image is mounted');
  assert.equal(coverTrigger.getAttribute('aria-label'), 'Xem ảnh bìa của Nhật Nam');
  assert.equal(avatarTrigger.getAttribute('aria-label'), 'Xem ảnh đại diện của Nhật Nam');

  coverTrigger.click();
  assert.equal(viewerEl.open, true);
  assert.equal(img.getAttribute('src'), 'blob:/api/v1/users/u-nhat/cover');
  assert.equal($(doc, 'profile-photo-viewer-caption').textContent, 'Nhật Nam · Ảnh bìa');
  assert.equal($(doc, 'profile-photo-viewer-counter').textContent, '1/2');
  img.dispatchEvent({ type: 'load' });
  assert.equal(img.hidden, false);
  $(doc, 'profile-photo-viewer-next').click();
  assert.equal(img.getAttribute('src'), 'blob:/api/v1/users/u-nhat/avatar');
  assert.equal($(doc, 'profile-photo-viewer-caption').textContent, 'Nhật Nam · Ảnh đại diện');
  assert.equal($(doc, 'profile-photo-viewer-counter').textContent, '2/2');
  viewerEl.dispatchEvent({ type: 'keydown', key: 'Escape' });
  assert.equal(viewerEl.open, false);
  assert.equal(doc.activeElement, coverTrigger, 'focus returns to the exact photo trigger inside the profile dialog');

  // Language switch translates trigger labels and the open viewer caption.
  doc.documentElement.lang = 'en';
  authors.translate();
  assert.equal(coverTrigger.getAttribute('aria-label'), "View Nhật Nam's cover photo");
  assert.equal(avatarTrigger.getAttribute('aria-label'), "View Nhật Nam's profile photo");
  coverTrigger.click();
  assert.equal($(doc, 'profile-photo-viewer-caption').textContent, 'Nhật Nam · Cover photo');
  assert.equal($(doc, 'profile-photo-viewer-close').getAttribute('aria-label'), 'Close');
  assert.equal($(doc, 'profile-photo-viewer-prev').getAttribute('aria-label'), 'Previous photo');
  assert.equal($(doc, 'profile-photo-viewer-next').getAttribute('aria-label'), 'Next photo');

  // Closing the profile dialog closes the viewer, hides triggers and restores opener focus.
  authors.close();
  assert.equal(viewerEl.open, false);
  assert.equal(coverTrigger.hidden, true);
  assert.equal(avatarTrigger.hidden, true);
  assert.equal(doc.activeElement, fx.opener);
  assert.equal(doc.documentElement.classList.contains('profile-photo-viewer-locked'), false);

  // Own profile preview (viewer id === author id, SELF) uses the same dialog and viewer.
  const own = createAuthorDialogFixture({ viewerId: 'u-nhat', profile: { ...profile, friendshipStatus: 'SELF' } });
  const ownCover = $(own.doc, 'author-cover-trigger');
  const ownAvatar = $(own.doc, 'author-avatar-trigger');
  own.opener.focus();
  own.authors.open('u-nhat', 'Nhật Nam', own.opener);
  await flush();
  await flush();
  assert.equal(own.els.authorDialog.open, true);
  assert.equal(ownCover.hidden, false);
  assert.equal(ownAvatar.hidden, false);
  assert.equal(own.els.authorDialogFollow.hidden, true, 'own profile hides follow controls');
  ownAvatar.click();
  const ownViewer = $(own.doc, 'profile-photo-viewer');
  assert.equal(ownViewer.open, true);
  assert.equal($(own.doc, 'profile-photo-viewer-img').getAttribute('src'), 'blob:/api/v1/users/u-nhat/avatar');
  assert.equal($(own.doc, 'profile-photo-viewer-caption').textContent, 'Nhật Nam · Ảnh đại diện');
  ownViewer.dispatchEvent({ type: 'keydown', key: 'Escape' });
  assert.equal(ownViewer.open, false);
  assert.equal(own.doc.activeElement, ownAvatar);
});

test('real author dialog keeps triggers hidden for a profile without cover or avatar images', async () => {
  const profile = {
    userId: 'u-plain',
    displayName: 'Mai Anh',
    postCount: 0,
    friendshipStatus: 'NONE',
  };
  const fx = createAuthorDialogFixture({ profile });
  const { doc, authors } = fx;
  authors.open('u-plain', 'Mai Anh', fx.opener);
  await flush();
  await flush();

  const coverTrigger = $(doc, 'author-cover-trigger');
  const avatarTrigger = $(doc, 'author-avatar-trigger');
  assert.equal(coverTrigger.hidden, true);
  assert.equal(avatarTrigger.hidden, true);
  coverTrigger.click();
  avatarTrigger.click();
  assert.equal($(doc, 'profile-photo-viewer').open, false);
  authors.close();
});
