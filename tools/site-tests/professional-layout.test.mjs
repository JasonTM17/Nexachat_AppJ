import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { initHome } from '../../site/social/home.js';

const root = new URL('../../site/social/', import.meta.url);
const read = (path) => readFileSync(new URL(path, root), 'utf8');
const HOME_CSS = read('home.css');
const SOCIAL_CSS = read('social.css');
const COMPACT_CSS = read('styles/compact.css');
const DIALOGS_CSS = read('styles/dialogs.css');
const HTML = read('index.html');

class FakeElement {
  constructor(doc, tag = 'div', className = '') {
    this.ownerDocument = doc;
    this.tagName = tag.toUpperCase();
    this.className = className;
    this.id = '';
    this.dataset = {};
    this.attrs = new Map();
    this.children = [];
    this.parentElement = null;
    this.listeners = new Map();
    this.textContent = '';
    this.value = '';
    this.hidden = false;
    this.type = '';
    this.placeholder = '';
  }

  setAttribute(name, value) {
    const text = String(value);
    this.attrs.set(name, text);
    if (name.startsWith('data-')) {
      const key = name.slice(5).replace(/-([a-z])/g, (_, ch) => ch.toUpperCase());
      this.dataset[key] = text;
    }
    if (name === 'id') this.id = text;
  }

  getAttribute(name) {
    return this.attrs.has(name) ? this.attrs.get(name) : null;
  }

  addEventListener(type, handler) {
    const list = this.listeners.get(type) || [];
    list.push(handler);
    this.listeners.set(type, list);
  }

  dispatchEvent(event) {
    for (const handler of this.listeners.get(event.type) || []) {
      handler({ currentTarget: this, target: this, ...event });
    }
  }

  append(...nodes) {
    for (const node of nodes) {
      if (typeof node === 'string') {
        this.textContent += node;
        continue;
      }
      if (node.parentElement) node.remove();
      node.parentElement = this;
      this.children.push(node);
    }
  }

  replaceChildren(...nodes) {
    for (const child of this.children) child.parentElement = null;
    this.children = [];
    this.append(...nodes);
  }

  insertBefore(node, reference) {
    if (node.parentElement) node.remove();
    const index = reference ? this.children.indexOf(reference) : -1;
    if (index < 0) this.children.push(node);
    else this.children.splice(index, 0, node);
    node.parentElement = this;
    return node;
  }

  remove() {
    if (!this.parentElement) return;
    const index = this.parentElement.children.indexOf(this);
    if (index >= 0) this.parentElement.children.splice(index, 1);
    this.parentElement = null;
  }

  focus() {
    this.ownerDocument.activeElement = this;
  }

  click() {
    this.dispatchEvent({ type: 'click' });
  }
}

class FakeDocument {
  constructor() {
    this.hidden = false;
    this.activeElement = null;
    this.byId = new Map();
    this.ids = new Map();
    this.scrollingElement = { scrollTop: 0 };
  }

  add(id) {
    const element = new FakeElement(this);
    element.setAttribute('id', id);
    this.byId.set(id, element);
    return element;
  }

  make(tag, className) {
    return new FakeElement(this, tag, className);
  }

  querySelectorAll(selector) {
    if (selector !== '[data-home]') return [];
    return [...this.ids.values()].filter((el) => el.getAttribute('data-home') !== null);
  }
}

function makeHomeHarness() {
  const doc = new FakeDocument();
  for (const id of [
    'home-online', 'home-search', 'home-people', 'home-more', 'home-count', 'home-status',
    'home-offline-people', 'home-offline-more', 'home-offline-count', 'home-offline-status',
    'home-retry', 'home-incoming', 'home-nav', 'home-profile', 'home-avatar', 'home-name',
    'home-messages', 'home-mine', 'home-friends', 'home-all', 'home-requests', 'home-discover',
    'context-panel', 'feed-filter-mine', 'feed-title',
  ]) {
    doc.add(id);
  }
  doc.get = (id) => doc.byId.get(id) || null;
  const state = { result: { online: [], offline: [] }, fail: false };
  const client = {
    async getActiveFriends() {
      if (state.fail) throw new Error('OFFLINE');
      return state.result;
    },
  };
  const home = initHome({
    $: doc.get,
    doc,
    el: (tag, className) => doc.make(tag, className),
    client,
    avatar: () => new FakeElement(doc, 'span'),
    chat: { openDirectWithUser() {}, setActiveView() {}, openFriends() {} },
    profile() {},
    expireSession() {},
  });
  assert.ok(home, 'initHome must bind its elements');
  return { doc, home, state };
}

test('mobile feed orders the stream before notes/friends while desktop keeps the sidebar', () => {
  assert.match(
    HOME_CSS,
    /\.workspace\[data-active-view="feed"\],\s*\.workspace\[data-active-view="feed"\]:has\(\.notes-panel:not\(\[hidden\]\)\)\s*\{[^}]*grid-template-areas:\s*"banner"\s*"controls"\s*"composer"\s*"stream"\s*"notes";/,
  );
  assert.match(
    HOME_CSS,
    /\.workspace\[data-active-view="feed"\] \.context-panel:not\(:has\(> :not\(\[hidden\]\)\)\)\s*\{\s*display:\s*none;\s*\}/,
  );
  assert.match(
    HOME_CSS,
    /@media \(min-width: 56rem\)\s*\{[\s\S]*?\.workspace\[data-active-view="feed"\],\s*\.workspace\[data-active-view="feed"\]:has\(\.notes-panel:not\(\[hidden\]\)\)\s*\{[^}]*grid-template-areas:\s*"banner banner"\s*"controls notes"\s*"composer notes"\s*"stream notes";/,
  );
  const mobileRule = HOME_CSS.indexOf('grid-template-areas: "banner" "controls" "composer" "stream" "notes"');
  const desktopRule = HOME_CSS.indexOf('grid-template-areas: "banner banner" "controls notes"');
  assert.ok(mobileRule > 0 && desktopRule > mobileRule);
});

test('home rail collapses only when a loaded snapshot has no online or offline friends', async () => {
  const { doc, home, state } = makeHomeHarness();
  const rail = doc.get('home-online');
  const nav = doc.get('home-nav');
  const search = doc.get('home-search');

  home.setViewer({ id: 'me', displayName: 'Me' }, true);
  await new Promise((resolve) => setTimeout(resolve, 0));
  assert.equal(rail.hidden, true, 'both loaded lists empty collapses the rail');
  assert.equal(nav.hidden, false, 'desktop shortcuts remain visible');

  search.value = 'an';
  search.dispatchEvent({ type: 'input' });
  assert.equal(rail.hidden, false, 'typing a search never hides the search field');
  search.value = '';
  search.dispatchEvent({ type: 'input' });
  assert.equal(rail.hidden, true);

  state.result = { online: [{ userId: 'u1', displayName: 'An' }], offline: [] };
  await home.refresh(true);
  assert.equal(rail.hidden, false);
  assert.equal(doc.get('home-people').children.length, 1);

  state.result = { online: [], offline: [] };
  await home.refresh(true);
  assert.equal(rail.hidden, true);

  state.result = { online: [], offline: null };
  await home.refresh(true);
  assert.equal(rail.hidden, false, 'unavailable offline data keeps its status visible');

  state.fail = true;
  await home.refresh(true);
  assert.equal(rail.hidden, false, 'failed presence keeps the retry control visible');
  assert.equal(doc.get('home-retry').hidden, false);

  home.setViewer(null);
  assert.equal(rail.hidden, true);
  assert.equal(nav.hidden, true);
});

test('settings keeps Delete account above the mobile dock and the Android promo lives in Account', () => {
  const mobileStart = COMPACT_CSS.indexOf('@media (max-width: 860px)');
  const mobileEnd = COMPACT_CSS.indexOf('@media (max-width: 420px)');
  const mobileCss = COMPACT_CSS.slice(mobileStart, mobileEnd);
  assert.match(mobileCss, /\.header-nav-tabs\s*\{[^}]*z-index:\s*40;/);
  assert.match(mobileCss, /\.social-header:has\(\.settings-disclosure\[open\]\)\s*\{\s*z-index:\s*45;\s*\}/);
  assert.match(
    mobileCss,
    /\.settings-panel\s*\{[^}]*max-block-size:\s*min\(46rem,\s*calc\(100dvh - 176px - env\(safe-area-inset-bottom, 0px\)\)\);[^}]*padding-block-end:\s*calc\(30px \+ env\(safe-area-inset-bottom, 0px\)\);/,
    'mobile chrome reservation stays in px so 200% text does not collapse the panel',
  );
  assert.match(SOCIAL_CSS, /\.settings-panel\s*\{[^}]*max-block-size:\s*min\(46rem,\s*calc\(100dvh - 5\.5rem\)\);/);

  const settingsStart = HTML.indexOf('id="settings-panel"');
  const settingsEnd = HTML.indexOf('</details>', settingsStart);
  assert.ok(settingsStart > 0 && settingsEnd > settingsStart);
  const settings = HTML.slice(settingsStart, settingsEnd);
  assert.doesNotMatch(settings, /companion-download-btn|companion-qr-slot|class="settings-android"/);
  assert.match(settings, /id="companion-manage-btn"/);
  assert.match(settings, /id="settings-delete-account"/);

  const dialogStart = HTML.indexOf('id="account-dialog"');
  const dialogEnd = HTML.indexOf('</dialog>', dialogStart);
  assert.ok(dialogStart > 0 && dialogEnd > dialogStart);
  const dialog = HTML.slice(dialogStart, dialogEnd);
  const downloadAt = dialog.indexOf('id="companion-download-btn"');
  const qrAt = dialog.indexOf('id="companion-qr-slot"');
  assert.ok(downloadAt > 0 && qrAt > downloadAt, 'download action precedes the QR inside Account');
  assert.match(dialog, /class="[^"]*account-android/);
  assert.match(DIALOGS_CSS, /\.account-android \.qr-frame\s*\{[^}]*--qr-size:\s*clamp\(/);
});

test('dark-mode default covers use a dim plum gradient while light covers stay unchanged', () => {
  assert.match(
    DIALOGS_CSS,
    /\.author-profile-cover\s*\{[^}]*background-color:\s*color-mix\(in srgb, var\(--primary\) 76%, #241928\);/,
  );
  assert.match(
    DIALOGS_CSS,
    /\[data-theme="dark"\] \.author-profile-cover\s*\{[^}]*background-color:\s*#3a303f;[^}]*radial-gradient\(at 14% 22%, rgb\(132 102 122 \/ 0\.58\) 0, transparent 55%\)[^}]*radial-gradient\(at 86% 18%, rgb\(90 70 90 \/ 0\.7\) 0, transparent 55%\);/,
  );
  assert.ok(HTML.includes('id="account-cover"'));
  assert.match(HTML, /class="author-profile-cover[^"]*" id="account-cover"/);
  assert.match(HTML, /id="author-cover" class="author-profile-cover[^"]*"/);
});
