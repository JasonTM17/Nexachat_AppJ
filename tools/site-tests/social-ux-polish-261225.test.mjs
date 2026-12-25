import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { enterSendsMessage } from '../../site/social/chat/compose/editor.js';
import { createAskConfirm } from '../../site/social/chat/ui/confirm.js';
import { createInboxActions } from '../../site/social/chat/ui/inbox-actions.js';

const read = (path) => readFileSync(new URL('../../' + path, import.meta.url), 'utf8');

const SOCIAL_CSS = read('site/social/social.css');
const DIALOGS_CSS = read('site/social/styles/dialogs.css');
const NAVIGATION_CSS = read('site/social/styles/navigation.css');
const FEED_CSS = read('site/social/styles/feed.css');
const EDITOR_JS = read('site/social/chat/compose/editor.js');
const SOCIAL_APP_JS = read('site/social/social-app.js');
const SOCIAL_CHAT_JS = read('site/social/social-chat.js');
const SOCIAL_SHORTS_JS = read('site/social/social-short-videos.js');
const CLIP_COMMENTS_JS = read('site/social/clip-comments.js');
const INBOX_ACTIONS_JS = read('site/social/chat/ui/inbox-actions.js');
const GROUP_INFO_JS = read('site/social/chat/people/group-info.js');
const GROUP_LIBRARY_JS = read('site/social/chat/people/group-library.js');

function themeTokens(selector) {
  const match = SOCIAL_CSS.match(new RegExp(selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + '\\s*\\{([^}]*)\\}'));
  assert.ok(match, `missing CSS block ${selector}`);
  return Object.fromEntries([...match[1].matchAll(/(--[\w-]+)\s*:\s*([^;]+);/g)].map((m) => [m[1], m[2].trim()]));
}

function hexToRgb(hex) {
  const value = String(hex).trim().match(/^#([0-9a-f]{6})$/i);
  assert.ok(value, `expected hex colour, got ${hex}`);
  return [0, 2, 4].map((i) => parseInt(value[1].slice(i, i + 2), 16));
}

function contrast(a, b) {
  const luminance = (rgb) => {
    const [r, g, b] = rgb.map((v) => {
      const c = v / 255;
      return c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
    });
    return 0.2126 * r + 0.7152 * g + 0.0722 * b;
  };
  const la = luminance(a);
  const lb = luminance(b);
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
}

test('filled danger buttons keep WCAG AA contrast in both themes', () => {
  const light = themeTokens(':root');
  const dark = { ...light, ...themeTokens(':root[data-theme="dark"]') };
  for (const [name, tokens] of [['light', light], ['dark', dark]]) {
    const fill = hexToRgb(tokens['--danger-fill']);
    const ink = hexToRgb(tokens['--danger-on-fill']);
    assert.ok(contrast(fill, ink) >= 4.5, `${name} danger fill contrast ${contrast(fill, ink).toFixed(2)}`);
  }
  // The broken dark pairing was --danger (#ffb4ab) as a fill with white text (1.7:1).
  assert.ok(contrast(hexToRgb(dark['--danger']), [255, 255, 255]) < 2, 'dark --danger stays a light text colour');
  assert.doesNotMatch(dark['--danger-fill'], /^#fff/i);

  const dangerRule = DIALOGS_CSS.match(/\.bots-btn-danger\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(dangerRule, /background:\s*var\(--danger-fill,\s*#ba1a1a\)/);
  assert.match(dangerRule, /color:\s*var\(--danger-on-fill,\s*#fff\)/);
  assert.doesNotMatch(dangerRule, /background:\s*var\(--danger,/);

  const confirmDanger = DIALOGS_CSS.match(/\.confirm-dialog \.dialog-actions \.button\.is-danger\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(confirmDanger, /background:\s*var\(--danger-fill/);
  assert.match(confirmDanger, /color:\s*var\(--danger-on-fill/);
  const app = SOCIAL_APP_JS;
  assert.match(app, /okBtn\.classList\?\.toggle\('is-danger', options\.tone === 'danger'\)/);
  assert.match(app, /confirmAction\(t\('confirmDeletePost'\), returnFocusTarget, \{ tone: 'danger' \}\)/);
  assert.match(read('site/social/social-notes.js'), /confirmAction\(message, remove, \{[^}]*tone: 'danger' \}\)/);
  assert.match(read('site/social/feed/comments.js'), /confirmAction\(t\('confirmDeleteComment'\), null, \{ tone: 'danger' \}\)/);
});

test('selected inbox row metadata meets AA on the tonal background', () => {
  const light = themeTokens(':root');
  const dark = { ...light, ...themeTokens(':root[data-theme="dark"]') };
  for (const [name, tokens] of [['light', light], ['dark', dark]]) {
    const ratio = contrast(hexToRgb(tokens['--primary-tonal-text']), hexToRgb(tokens['--primary-tonal']));
    assert.ok(ratio >= 4.5, `${name} tonal text contrast ${ratio.toFixed(2)}`);
  }
  // Guard the original failure: muted on the light tonal row was 4.29:1.
  assert.ok(contrast(hexToRgb(light['--muted']), hexToRgb(light['--primary-tonal'])) < 4.5);

  const activeRule = NAVIGATION_CSS.match(
    /\.chat-inbox-row\.is-active \.chat-row-snippet,\s*\.chat-inbox-row\.is-active \.chat-row-time,\s*\.chat-inbox-row\.is-active \.chat-pin-tag\s*\{\s*color:\s*var\(--primary-tonal-text\);\s*\}/,
  );
  assert.ok(activeRule, 'active row metadata uses the tonal text token');
  // Unread emphasis must stay later in the sheet so it still wins on an open unread chat.
  assert.ok(
    NAVIGATION_CSS.indexOf('.chat-inbox-row.has-unread .chat-row-time') > activeRule.index,
    'unread row emphasis remains after the active-row contrast rule',
  );
});

test('comment author links get a 44px touch target without overlapping the body', () => {
  const coarse = FEED_CSS.match(/@media \(pointer: coarse\) \{([\s\S]*?)\n\}/)?.[1] ?? '';
  const rule = coarse.match(/\.comment-card \.author-trigger\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(rule, /display:\s*flex;/);
  assert.match(rule, /min-width:\s*44px;/);
  assert.match(rule, /min-height:\s*44px;/);
  assert.match(rule, /padding:\s*0;/);
  assert.match(rule, /margin:\s*0;/);
  assert.match(coarse, /\.comment-body-wrap::before\s*\{\s*content:\s*none;\s*\}/);
  // The inline base rule stays untouched for fine pointers (compact one-sentence bubble).
  assert.match(FEED_CSS, /\.comment-card \.author-trigger\s*\{[^}]*display:\s*inline;[^}]*min-height:\s*0;[^}]*padding:\s*0;/);
  assert.doesNotMatch(rule, /margin:\s*-|padding:\s*12px/);
});

test('Enter sends on desktop keyboards but inserts a newline on touch-first devices', () => {
  const media = (matches) => ({ matches });
  const fake = (...yes) => function matchMedia(query) {
    return media(yes.some((part) => query.includes(part)));
  };
  assert.equal(enterSendsMessage(undefined), true, 'unknown environment keeps Enter sending');
  assert.equal(enterSendsMessage({}), true, 'missing matchMedia keeps Enter sending');
  assert.equal(enterSendsMessage({ matchMedia: () => { throw new Error('blocked'); } }), true);
  assert.equal(enterSendsMessage({ matchMedia: fake('hover: hover', 'pointer: fine') }), true, 'desktop');
  assert.equal(enterSendsMessage({ matchMedia: fake() }), true, 'no pointer signals keeps Enter sending');
  assert.equal(enterSendsMessage({ matchMedia: fake('pointer: coarse') }), false, 'touch phone/tablet');
  assert.equal(enterSendsMessage({ matchMedia: fake('pointer: coarse', 'pointer: fine') }), true, 'tablet with fine pointer');

  const keydown = EDITOR_JS.slice(EDITOR_JS.indexOf("els.messageInput?.addEventListener('keydown'"));
  assert.match(keydown, /if \(e\.key === 'Enter' && !e\.shiftKey && !e\.isComposing && !composing && enterSendsMessage\(win\)\)/);
  // Shift+Enter on desktop still takes the native newline branch (no interception).
  assert.doesNotMatch(keydown, /e\.key === 'Enter' && !e\.isComposing/);
});

test('createAskConfirm normalizes the styled dialog, native fallback and failures', async () => {
  const calls = [];
  const dialog = async (message, focus, options) => {
    calls.push([message, focus, options]);
    return message === 'yes';
  };
  const ask = createAskConfirm(dialog, { confirm: () => false });
  const trigger = { id: 'trigger' };
  assert.equal(await ask('yes', trigger, { confirmLabel: 'Remove', tone: 'danger' }), true);
  assert.deepEqual(calls[0], ['yes', trigger, { confirmLabel: 'Remove', tone: 'danger' }]);
  assert.equal(await ask('no'), false);

  // Synchronous boolean stubs (reduced harnesses) resolve to booleans too.
  assert.equal(await createAskConfirm(() => true, {}).call(null, 'x'), true);
  assert.equal(await createAskConfirm(() => false, {}).call(null, 'x'), false);

  // Without the styled dialog the native fallback is used.
  const nativeCalls = [];
  const fallback = createAskConfirm(undefined, { confirm: (m) => { nativeCalls.push(m); return true; } });
  assert.equal(await fallback('Native?'), true);
  assert.deepEqual(nativeCalls, ['Native?']);
  assert.equal(await createAskConfirm(undefined, {}).call(null, 'x'), false);

  // A rejected dialog never confirms.
  assert.equal(await createAskConfirm(() => Promise.reject(new Error('closed')), {}).call(null, 'x'), false);
  assert.equal(await createAskConfirm(() => { throw new Error('boom'); }, {}).call(null, 'x'), false);
});

test('chat confirmations route through the styled dialog instead of window.confirm', () => {
  assert.match(SOCIAL_APP_JS, /const chat = initSocialChat\(\{[\s\S]*?confirmAction,/);
  assert.match(SOCIAL_CHAT_JS, /const askConfirm = createAskConfirm\(confirmAction, win\);/);
  assert.match(SOCIAL_CHAT_JS, /createInboxView\(\{[\s\S]*?confirm: askConfirm,/);
  assert.match(SOCIAL_CHAT_JS, /createGroupInfo\(\{[\s\S]*?confirm: askConfirm,/);
  assert.match(read('site/social/chat/ui/inbox.js'), /createInboxActions\(\{[\s\S]*?confirm,/);
  for (const [name, source] of [['inbox-actions', INBOX_ACTIONS_JS], ['group-info', GROUP_INFO_JS], ['group-library', GROUP_LIBRARY_JS]]) {
    assert.doesNotMatch(source, /win\.confirm\(/, `${name} must not call window.confirm directly`);
  }
  assert.match(INBOX_ACTIONS_JS, /await ask\(tr\(blocked \? 'confirmUnblock' : 'confirmBlock'/);
  assert.match(INBOX_ACTIONS_JS, /await ask\(text\.confirm, button, \{ confirmLabel: text\.remove, tone: 'danger' \}\)/);
  assert.match(GROUP_INFO_JS, /await ask\(t\('removeConfirm'\), trigger, \{ tone: 'danger' \}\)/);
  assert.match(GROUP_INFO_JS, /await ask\(t\('leaveConfirm'\), trigger, \{ confirmLabel: t\('leave'\), tone: 'danger' \}\)/);
  assert.match(GROUP_LIBRARY_JS, /await ask\(t\('cancelConfirm'\), trigger, \{ confirmLabel: t\('cancel'\), tone: 'danger' \}\)/);
});

test('Shorts own-comment deletion confirms before it sends DELETE', () => {
  assert.match(SOCIAL_APP_JS, /initShortVideos\(\{[\s\S]*?confirmAction,/);
  assert.match(SOCIAL_SHORTS_JS, /initShortVideos\(\{[\s\S]*?confirmAction,\s*\n\}\)/);
  assert.match(SOCIAL_SHORTS_JS, /createClipComments\(\{[\s\S]*?confirmAction,/);
  assert.match(SOCIAL_SHORTS_JS, /deleteComment: 'Xóa', commentDeleteFailed: 'Không xóa được bình luận\.',\s*\n\s*confirmDeleteComment: 'Xóa bình luận này\?',/);
  assert.match(SOCIAL_SHORTS_JS, /deleteComment: 'Delete', commentDeleteFailed: 'Could not delete the comment\.',\s*\n\s*confirmDeleteComment: 'Delete this comment\?',/);
  assert.match(CLIP_COMMENTS_JS, /async function confirmAndDeleteClipComment\(commentId, trigger\)/);
  assert.match(CLIP_COMMENTS_JS, /confirmAction\(words\.confirmDeleteComment \|\| words\.deleteComment, trigger, \{\s*\n\s*confirmLabel: words\.deleteComment, tone: 'danger',\s*\n\s*\}\);/);
  assert.match(CLIP_COMMENTS_JS, /delBtn\.addEventListener\('click', \(\) => void confirmAndDeleteClipComment\(comment\.id, delBtn\)\);/);
});

/* ---- Functional inbox-actions confirmation test with a tiny DOM ---- */

class FakeNode {
  constructor(tag, doc) {
    this.tagName = String(tag).toUpperCase();
    this.ownerDocument = doc;
    this.children = [];
    this.attrs = new Map();
    this.listeners = new Map();
    this.textContent = '';
    this.className = '';
    this.disabled = false;
    this.open = false;
    this.parentElement = null;
  }
  setAttribute(name, value) { this.attrs.set(String(name), String(value)); }
  getAttribute(name) { return this.attrs.has(String(name)) ? this.attrs.get(String(name)) : null; }
  removeAttribute(name) { this.attrs.delete(String(name)); }
  addEventListener(type, fn) {
    if (!this.listeners.has(type)) this.listeners.set(type, []);
    this.listeners.get(type).push(fn);
  }
  removeEventListener(type, fn) {
    const list = this.listeners.get(type) || [];
    const index = list.indexOf(fn);
    if (index >= 0) list.splice(index, 1);
  }
  dispatch(type, event = {}) {
    const ev = { target: this, currentTarget: this, preventDefault() {}, ...event, type };
    for (const fn of [...(this.listeners.get(type) || [])]) fn(ev);
    return ev;
  }
  append(...nodes) {
    for (const node of nodes) {
      if (node && typeof node === 'object') { node.parentElement = this; this.children.push(node); }
      else if (node !== undefined && node !== null && String(node) !== '') { this.textContent += String(node); }
    }
  }
  replaceChildren(...nodes) { this.children = []; this.textContent = ''; this.append(...nodes); }
  get lastElementChild() { return this.children[this.children.length - 1] || null; }
  showModal() { this.open = true; }
  close() { this.open = false; }
  focus() { this.ownerDocument.activeElement = this; }
  get classList() {
    const self = this;
    return {
      add: (...names) => { const set = new Set(self.className.split(/\s+/).filter(Boolean)); names.forEach((n) => set.add(n)); self.className = [...set].join(' '); },
      remove: (...names) => { const set = new Set(self.className.split(/\s+/).filter(Boolean)); names.forEach((n) => set.delete(n)); self.className = [...set].join(' '); },
      contains: (name) => self.className.split(/\s+/).includes(name),
      toggle: (name, force) => { const has = self.classList.contains(name); const want = force === undefined ? !has : Boolean(force); if (want) self.classList.add(name); else self.classList.remove(name); return want; },
    };
  }
}

function inboxHarness({ lang = 'vi', confirm, peerBlocked = false } = {}) {
  const doc = {
    activeElement: null,
    getElementById(id) { return id === 'chat-inbox-actions' ? dialog : null; },
    createElement(tag) { return new FakeNode(tag, doc); },
    createElementNS(_ns, tag) { return new FakeNode(tag, doc); },
  };
  const dialog = new FakeNode('dialog', doc);
  const requests = [];
  const removed = [];
  const changed = [];
  const state = {
    lang, enabled: true, account: { id: '11111111-1111-4111-8111-111111111111' }, sessionEpoch: 7,
    conversations: [{
      id: 'c1', type: 'DIRECT', pinned: false, archived: false, muted: false,
      members: [{ userId: '22222222-2222-4222-8222-222222222222', displayName: 'Linh Nguyễn' }],
    }],
  };
  const actions = createInboxActions({
    doc, win: { confirm: () => { throw new Error('native confirm must not run'); } },
    client: {
      async request(path, options = {}) {
        requests.push({ path, method: options.method || 'GET' });
        if (path.endsWith('/block') && (!options.method || options.method === 'GET')) return { blocked: peerBlocked };
        return {};
      },
    },
    tr: (key) => key,
    el: (tag, className = '', text = '') => {
      const node = new FakeNode(tag, doc);
      node.className = className;
      node.textContent = text;
      return node;
    },
    getState: () => state,
    removeLocal: (conv) => { removed.push(conv.id); return true; },
    onReportConversation: () => {},
    notify: () => {},
    refreshInbox: async () => {},
    handleChatError: () => false,
    onChange: () => changed.push('changed'),
    presenter: {
      conversationAvatarTarget: (conv) => conv.members[0],
      conversationTitle: () => 'Linh Nguyễn',
      peerMemberFor: (conv) => conv.members[0],
    },
    avatarNodeFor: () => new FakeNode('span', doc),
    confirm,
  });
  const row = new FakeNode('button', doc);
  actions.bind(row, 'c1', () => {});
  const open = async () => {
    row.dispatch('contextmenu');
    await new Promise((resolve) => setImmediate(resolve));
    return dialog.children;
  };
  return { actions, dialog, requests, removed, changed, open };
}

test('inbox actions ask through the injected confirm before removing or blocking', async () => {
  const asks = [];
  let answer = false;
  const h = inboxHarness({ confirm: async (message, trigger, options) => { asks.push({ message, trigger, options }); return answer; } });
  let buttons = await h.open();
  const removeButton = buttons.find((b) => b.className === 'remove-local');
  assert.ok(removeButton, 'remove-local action is rendered');

  // Cancel: nothing removed, dialog stays open, focus target passed for restoration.
  await removeButton.dispatch('click');
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(h.removed.length, 0);
  assert.equal(h.dialog.open, true);
  assert.equal(asks[0].trigger, removeButton);
  assert.equal(asks[0].options.tone, 'danger');
  assert.equal(asks[0].options.confirmLabel, 'Xóa khỏi danh sách');

  // Confirm: removal runs once and closes the dialog.
  answer = true;
  await removeButton.dispatch('click');
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(h.removed, ['c1']);
  assert.equal(h.dialog.open, false);
  assert.deepEqual(h.changed, ['changed']);

  // Block flow waits for status, asks, and only then sends POST.
  const blockAsks = [];
  let blockAnswer = false;
  const h2 = inboxHarness({ confirm: async (message, trigger, options) => { blockAsks.push({ message, trigger, options }); return blockAnswer; } });
  buttons = await h2.open();
  const blockButton = buttons.find((b) => b.lastElementChild?.textContent === 'blockPeer');
  assert.ok(blockButton, 'block action resolved its status label');
  await blockButton.dispatch('click');
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(blockAsks.length, 1);
  assert.match(blockAsks[0].message, /^confirmBlock$/);
  assert.deepEqual(blockAsks[0].options, { confirmLabel: 'blockPeer', tone: 'danger' });
  assert.equal(h2.requests.filter((r) => r.method === 'POST').length, 0);
  blockAnswer = true;
  await blockButton.dispatch('click');
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(h2.requests.filter((r) => r.method === 'POST'), [{ path: '/chat/users/22222222-2222-4222-8222-222222222222/block', method: 'POST' }]);
  assert.equal(h2.dialog.open, false);

  // Already blocked: the confirmation uses the unblock label and is not a danger action.
  const unblockAsks = [];
  let unblockAnswer = false;
  const h3 = inboxHarness({ peerBlocked: true, confirm: async (message, trigger, options) => { unblockAsks.push({ message, trigger, options }); return unblockAnswer; } });
  buttons = await h3.open();
  const unblockButton = buttons.find((b) => b.lastElementChild?.textContent === 'unblockPeer');
  assert.ok(unblockButton, 'unblock action resolved its status label');
  await unblockButton.dispatch('click');
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(unblockAsks.length, 1);
  assert.equal(unblockAsks[0].message, 'confirmUnblock');
  assert.deepEqual(unblockAsks[0].options, { confirmLabel: 'unblockPeer', tone: undefined });
  assert.equal(h3.requests.filter((r) => r.method === 'DELETE').length, 0);
  unblockAnswer = true;
  await unblockButton.dispatch('click');
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(h3.requests.filter((r) => r.method === 'DELETE').map((r) => r.path), ['/chat/users/22222222-2222-4222-8222-222222222222/block']);
  assert.equal(h3.dialog.open, false);
});
