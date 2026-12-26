import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { socialStyles } from './social-styles.mjs';
import { createDirectPicker } from '../../site/social/chat/people/direct.js';
import { translate } from '../../site/social/chat/ui/labels.js';

const CSS = socialStyles();
const HTML = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
const APP = readFileSync(new URL('../../site/social/social-app.js', import.meta.url), 'utf8');
const INBOX_JS = readFileSync(new URL('../../site/social/chat/ui/inbox.js', import.meta.url), 'utf8');
const DIRECT_JS = readFileSync(new URL('../../site/social/chat/people/direct.js', import.meta.url), 'utf8');
const THREAD_JS = readFileSync(new URL('../../site/social/chat/ui/thread.js', import.meta.url), 'utf8');
const NAV_CSS = readFileSync(new URL('../../site/social/styles/navigation.css', import.meta.url), 'utf8');
const THREAD_CSS = readFileSync(new URL('../../site/social/styles/thread.css', import.meta.url), 'utf8');
const GROUPS_CSS = readFileSync(new URL('../../site/social/styles/groups.css', import.meta.url), 'utf8');
const COMPACT_CSS = readFileSync(new URL('../../site/social/styles/compact.css', import.meta.url), 'utf8');

function ruleBody(source, selectorPattern) {
  const match = source.match(new RegExp(selectorPattern + '\\s*\\{([^}]*)\\}'));
  return match?.[1] ?? '';
}

function htmlTag(id) {
  const match = HTML.match(new RegExp(`<[^>]*\\bid="${id}"[^>]*>`));
  assert.ok(match, `missing #${id}`);
  return match[0];
}

test('UI-08: empty inbox owns one centered CTA empty state and collapses filters until conversations exist', () => {
  const emptyBlock = HTML.slice(HTML.indexOf('id="chat-inbox-empty"'), HTML.indexOf('id="chat-inbox-status"'));
  assert.match(emptyBlock, /^id="chat-inbox-empty" hidden>/);
  assert.match(emptyBlock, /<span class="chat-empty-icon" aria-hidden="true"><\/span>/);
  assert.match(emptyBlock, /<p class="chat-inbox-empty-title" data-i18n="chatInboxEmptyTitle">Chưa có cuộc trò chuyện nào<\/p>/);
  assert.match(emptyBlock, /<p class="chat-inbox-empty-body" data-i18n="chatInboxEmptyBody">Nhắn tin cho bạn bè để bắt đầu\.<\/p>/);
  assert.match(emptyBlock, /<button class="button button-primary chat-inbox-empty-cta" id="chat-inbox-empty-cta" type="button" aria-controls="chat-new-panel" data-i18n="chatNewChat">Nhắn mới<\/button>/);

  assert.match(htmlTag('chat-filter-tabs'), /\bhidden\b/, 'filters start collapsed before inbox data arrives');
  assert.match(htmlTag('chat-inbox-pane'), /data-panel="inbox"/);
  assert.match(htmlTag('messenger-workspace'), /data-inbox-empty="false" data-new-chat="false"/);

  for (const [key, vi, en] of [
    ['chatInboxEmptyTitle', 'Chưa có cuộc trò chuyện nào', 'No conversations yet'],
    ['chatInboxEmptyBody', 'Nhắn tin cho bạn bè để bắt đầu.', 'Message a friend to get started.'],
  ]) {
    assert.equal((APP.match(new RegExp(`^\\s*${key}:`, 'gm')) || []).length, 2, `${key} needs vi and en copy`);
    assert.ok(APP.includes(`${key}: '${vi}'`), `${key} vi copy`);
    assert.ok(APP.includes(`${key}: '${en}'`), `${key} en copy`);
  }
  for (const key of ['chatInboxEmptyTitle', 'chatInboxEmptyBody', 'chatNewChat']) {
    assert.ok(HTML.includes(`data-i18n="${key}"`), `${key} is applied to static HTML`);
  }

  // Layout: centered flexible block using design tokens, 44px pill CTA, no heavy card chrome.
  const emptyBody = ruleBody(NAV_CSS, '\\.chat-inbox-empty');
  for (const decl of ['display: flex;', 'flex-direction: column;', 'align-items: center;', 'justify-content: center;', 'flex: 1 1 auto;', 'text-align: center;']) {
    assert.ok(emptyBody.includes(decl), `.chat-inbox-empty needs ${decl}`);
  }
  assert.doesNotMatch(emptyBody, /#[0-9a-f]{3,8}\b/i, 'empty state uses theme tokens, not raw colors');
  assert.match(ruleBody(NAV_CSS, '\\.chat-inbox-empty-title'), /color:\s*var\(--ink\);/);
  assert.match(ruleBody(NAV_CSS, '\\.chat-inbox-empty-body'), /color:\s*var\(--muted\);/);
  const cta = ruleBody(NAV_CSS, '\\.chat-inbox-empty-cta');
  assert.match(cta, /min-height:\s*44px;/);
  assert.match(cta, /border-radius:\s*999px;/);
  assert.match(NAV_CSS, /\.chat-inbox-pane:has\(#chat-inbox-empty:not\(\[hidden\]\)\)\s+\.chat-inbox-list\s*\{\s*display:\s*none;\s*\}/);

  // Group/friends shortcuts stay one compact row of quiet secondary controls
  // (standard control radius + 44px height), not stacked pills or cards.
  const people = ruleBody(GROUPS_CSS, '\\.chat-people-actions');
  assert.match(people, /display:\s*flex;/);
  assert.doesNotMatch(people, /display:\s*grid;/);
  const peopleButtons = ruleBody(GROUPS_CSS, '\\.chat-people-actions \\.button');
  assert.match(peopleButtons, /min-height:\s*44px;/);
  assert.match(peopleButtons, /border-radius:\s*var\(--control-radius\);/);
  assert.match(peopleButtons, /background:\s*transparent;/);
  assert.doesNotMatch(peopleButtons, /border-radius:\s*999px;/);

  // State logic: filters hide only for a truly empty default inbox; aria/state stay intact.
  assert.match(INBOX_JS, /syncFilterTabs\(filterMode\);\s*\n\s*\/\/[^\n]*\n\s*\/\/[^\n]*\n\s*if \(els\.filterTabs\) els\.filterTabs\.hidden = conversations\.length === 0 && filterMode === 'all';/);
  assert.match(INBOX_JS, /if \(key === 'inboxEmpty' && conversations\.length === 0\) \{\s*showEmptyInbox = true;/);
  assert.match(INBOX_JS, /if \(els\.inboxEmpty\) els\.inboxEmpty\.hidden = !showEmptyInbox;/);
  assert.match(INBOX_JS, /els\.workspaceSection\.dataset\.inboxEmpty = String\(inboxLoaded && conversations\.length === 0\);/);
  assert.match(CSS, /\[hidden\]\s*\{\s*display:\s*none\s*!important;\s*\}/, 'hidden attribute always wins over layout display rules');
});

test('UI-08: new chat takes over the inbox area with one search field and hides duplicate chrome', () => {
  const panelTag = htmlTag('chat-new-panel');
  assert.match(panelTag, /role="region"/);
  assert.match(panelTag, /data-i18n-aria-label="chatNewChat"/);
  assert.match(panelTag, /\bhidden\b/);
  assert.equal((HTML.match(/id="chat-new-search-input"/g) || []).length, 1);
  assert.equal((HTML.match(/id="chat-search-input"/g) || []).length, 1);
  assert.match(htmlTag('chat-new-btn'), /aria-controls="chat-new-panel" aria-expanded="false"/);
  assert.match(htmlTag('chat-inbox-empty-cta'), /aria-controls="chat-new-panel"/);

  const takeover = NAV_CSS.match(/\.chat-inbox-pane\[data-panel="new"\]\s+:is\(([^)]*)\)\s*\{\s*display:\s*none;\s*\}/);
  assert.ok(takeover, 'new-chat mode hides the inbox controls via the pane data attribute');
  for (const selector of ['.chat-inbox-controls', '#chat-inbox-status', '#chat-inbox-retry', '.chat-inbox-list', '.chat-inbox-empty']) {
    assert.ok(takeover[1].includes(selector), `${selector} is hidden while composing a new chat`);
  }

  const panel = ruleBody(NAV_CSS, '\\.chat-new-panel');
  for (const decl of ['display: flex;', 'flex-direction: column;', 'flex: 1 1 auto;', 'min-height: 0;', 'overflow-y: auto;', 'background: var(--canvas);']) {
    assert.ok(panel.includes(decl), `.chat-new-panel needs ${decl}`);
  }
  assert.match(NAV_CSS, /\.chat-inbox-controls \.chat-search-input,\s*\.chat-new-search-input\s*\{[^}]*border-radius:\s*var\(--radius-md\);[^}]*background:\s*var\(--surface-container\);/);
  assert.doesNotMatch(ruleBody(NAV_CSS, '.chat-new-search-input'), /border-radius:\s*24px;/, 'inbox search is a standard 10px input, not a 24px pill');
  assert.match(ruleBody(NAV_CSS, '\\.chat-new-results \\.status-message'), /text-align:\s*center;/);
  assert.match(COMPACT_CSS, /@media \(max-width: 420px\)\s*\{[\s\S]*?\.chat-new-panel\s*\{[^}]*height:\s*clamp\(280px, calc\(100dvh - 300px\), 480px\);/);
  assert.match(COMPACT_CSS, /@media \(min-width: 421px\) and \(max-width: 860px\)\s*\{\s*\.chat-new-panel\s*\{\s*padding-bottom:\s*48px;\s*\}\s*\}/);

  // Wiring: one open state drives panel, button, pane, workspace flag, focus, Escape and CTA.
  assert.match(DIRECT_JS, /els\.newPanel\.hidden = !newDmOpen;/);
  assert.match(DIRECT_JS, /els\.inboxPane\.dataset\.panel = newDmOpen \? 'new' : 'inbox';/);
  assert.match(DIRECT_JS, /els\.workspaceSection\.dataset\.newChat = String\(newDmOpen\);/);
  assert.match(DIRECT_JS, /els\.newBtn\.setAttribute\('aria-expanded', String\(newDmOpen\)\);/);
  assert.match(DIRECT_JS, /els\.inboxEmptyCta\?\.addEventListener\('click', \(\) => toggleNewDmPanel\(true\)\);/);
  assert.match(DIRECT_JS, /els\.newPanel\?\.addEventListener\('keydown', \(event\) => \{\s*if \(event\.key !== 'Escape' \|\| !newDmOpen\) return;[\s\S]*?returnToInbox\(\);/);
  assert.match(DIRECT_JS, /function returnToInbox\(\) \{\s*toggleNewDmPanel\(false\);\s*els\.newBtn\?\.focus\?\.\(\);\s*\}/);
  assert.match(DIRECT_JS, /toggleNewDmPanel\(false\);\s*void openDirectWithUser\(uid\);/, 'selecting a user closes the panel before opening the chat');
  assert.match(DIRECT_JS, /newDmSeq \+= 1;[\s\S]*?clearTimer\(newDmTimer\);[\s\S]*?els\.newResults\?\.replaceChildren\(\);/, 'closing cancels pending searches and clears results');
});

test('UI-08: desktop thread placeholder never stacks with the empty inbox or the new-chat panel', () => {
  assert.match(
    THREAD_CSS,
    /\.messenger-workspace\[data-inbox-empty="true"\] \.chat-thread-empty,\s*\.messenger-workspace\[data-new-chat="true"\] \.chat-thread-empty\s*\{\s*display:\s*none;\s*\}/,
  );
  const threadEmpty = HTML.slice(HTML.indexOf('id="chat-thread-empty"'), HTML.indexOf('id="chat-thread-active"'));
  assert.match(threadEmpty, /<span class="chat-empty-icon" aria-hidden="true"><\/span>/);
  assert.match(threadEmpty, /data-i18n="chatEmptyHeading"/);
  assert.match(threadEmpty, /data-i18n="chatEmptyBody"/);
  for (const key of ['chatEmptyHeading', 'chatEmptyBody']) {
    assert.equal((APP.match(new RegExp(`^\\s*${key}:`, 'gm')) || []).length, 2, `${key} keeps vi and en copy`);
  }
  const placeholder = ruleBody(THREAD_CSS, '\\.chat-thread-empty');
  for (const decl of ['display: flex;', 'flex-direction: column;', 'align-items: center;', 'justify-content: center;', 'text-align: center;']) {
    assert.ok(placeholder.includes(decl), `.chat-thread-empty needs ${decl}`);
  }
});

test('UI-08: active zero-message thread renders a centered localized title/subtitle state above the composer', () => {
  assert.equal(translate('vi', 'noMessagesTitle'), 'Chưa có tin nhắn');
  assert.equal(translate('vi', 'noMessagesSubtitle'), 'Hãy gửi lời chào!');
  assert.equal(translate('en', 'noMessagesTitle'), 'No messages yet');
  assert.equal(translate('en', 'noMessagesSubtitle'), 'Say hello!');
  assert.equal(translate('vi', 'noMessages'), 'Chưa có tin nhắn. Hãy gửi lời chào!', 'legacy label stays available');

  assert.match(THREAD_JS, /function emptyThreadState\(\)/);
  assert.match(THREAD_JS, /el\('div', 'chat-empty-state'\)/);
  assert.match(THREAD_JS, /empty\.setAttribute\('role', 'status'\)/);
  assert.match(THREAD_JS, /el\('span', 'chat-empty-icon'\)/);
  assert.match(THREAD_JS, /icon\.setAttribute\('aria-hidden', 'true'\)/);
  assert.match(THREAD_JS, /el\('p', 'chat-empty-title', tr\('noMessagesTitle'\)\)/);
  assert.match(THREAD_JS, /el\('p', 'chat-empty-subtitle', tr\('noMessagesSubtitle'\)\)/);
  assert.match(THREAD_JS, /els\.messagesList\.append\(emptyThreadState\(\)\)/);
  assert.doesNotMatch(THREAD_JS, /status-message info', tr\('noMessages'\)/, 'the old tiny bottom-left status line must be gone');
  assert.match(THREAD_JS, /if \(!failedHistory\.has\(activeConversationId\)\) \{\s*els\.messagesList\.append\(emptyThreadState\(\)\);/, 'failed history keeps its own error state');

  const listEmpty = ruleBody(THREAD_CSS, '\\.chat-messages-list:has\\(> \\.chat-empty-state\\)');
  for (const decl of ['flex: 1 1 auto;', 'margin-block-start: 0;', 'align-items: center;']) {
    assert.ok(listEmpty.includes(decl), `empty message list needs ${decl}`);
  }
  const state = ruleBody(THREAD_CSS, '\\.chat-empty-state');
  for (const decl of ['display: flex;', 'flex-direction: column;', 'align-items: center;', 'margin: auto;', 'max-width: 21rem;', 'text-align: center;']) {
    assert.ok(state.includes(decl), `.chat-empty-state needs ${decl}`);
  }
  assert.doesNotMatch(state, /position:\s*(absolute|fixed)/, 'empty state participates in layout and never overlays messages/composer');
  assert.match(ruleBody(THREAD_CSS, '\\.chat-empty-title'), /font-weight:\s*700;/);
  assert.match(ruleBody(THREAD_CSS, '\\.chat-empty-title'), /overflow-wrap:\s*anywhere;/);
  const subtitle = ruleBody(THREAD_CSS, '\\.chat-empty-subtitle');
  assert.match(subtitle, /color:\s*var\(--muted\);/);
  assert.match(subtitle, /overflow-wrap:\s*anywhere;/);

  // Shared neutral empty-state tile, theme-aware, same-origin SVG mask. The
  // /social CSP img-src 'self' blob: blocks data: mask images, so the glyph
  // lives in a static same-origin SVG asset instead of a data URI.
  const icon = ruleBody(NAV_CSS, '\\.chat-empty-icon');
  assert.match(icon, /background:\s*var\(--surface-container\);/);
  assert.match(icon, /color:\s*var\(--primary\);/);
  assert.match(icon, /box-shadow:\s*inset 0 0 0 1px var\(--hairline\);/);
  assert.doesNotMatch(icon, /--primary-tonal/, 'empty pane tile stays neutral, not a pastel plum disc');
  assert.match(THREAD_CSS, /\.chat-thread-empty \.chat-empty-icon,\s*\.chat-empty-state \.chat-empty-icon\s*\{[^}]*width:\s*64px;[^}]*height:\s*64px;/);
  const glyphStart = NAV_CSS.indexOf('.chat-empty-icon::before');
  const iconGlyph = NAV_CSS.slice(glyphStart, NAV_CSS.indexOf('}', glyphStart));
  assert.match(iconGlyph, /mask:\s*url\("\/social\/assets\/chat-empty-icon\.svg"\)\s*center\s*\/\s*contain\s+no-repeat;/);
  assert.match(iconGlyph, /-webkit-mask:\s*url\("\/social\/assets\/chat-empty-icon\.svg"\)\s*center\s*\/\s*contain\s+no-repeat;/);
  assert.doesNotMatch(iconGlyph, /data:image|https?:\/\//, 'icon mask is a same-origin asset, never a data URI or external fetch');
  const glyphSvg = readFileSync(new URL('../../site/social/assets/chat-empty-icon.svg', import.meta.url), 'utf8');
  assert.match(glyphSvg, /^<svg xmlns="http:\/\/www\.w3\.org\/2000\/svg" viewBox="0 0 24 24"/);
  assert.doesNotMatch(glyphSvg, /%3A|http%3A/i, 'SVG namespace must not be percent-encoded');

  // Mobile keeps the empty state compact and clear of the floating dock at 100% and 200% text.
  assert.match(COMPACT_CSS, /\.chat-inbox-empty\s*\{[^}]*min-height:\s*clamp\(240px, calc\(100dvh - 330px\), 480px\);/);
});

class ShimNode {
  constructor(tag, doc) {
    this.tagName = tag.toUpperCase();
    this.ownerDocument = doc;
    this.children = [];
    this.parentElement = null;
    this.attributes = new Map();
    this.listeners = new Map();
    this._text = '';
    this.className = '';
    this.value = '';
    this.type = '';
    this.dataset = new Proxy({}, {
      get: (_, key) => this.getAttribute('data-' + String(key).replace(/[A-Z]/g, (c) => '-' + c.toLowerCase())) ?? undefined,
      set: (_, key, value) => {
        this.setAttribute('data-' + String(key).replace(/[A-Z]/g, (c) => '-' + c.toLowerCase()), String(value));
        return true;
      },
    });
  }
  get textContent() { return this._text + this.children.map((child) => child.textContent).join(''); }
  set textContent(value) { this._text = String(value ?? ''); this.children = []; }
  get hidden() { return this.hasAttribute('hidden'); }
  set hidden(value) { if (value) this.setAttribute('hidden', ''); else this.removeAttribute('hidden'); }
  getAttribute(name) { const key = String(name).toLowerCase(); return this.attributes.has(key) ? this.attributes.get(key) : null; }
  setAttribute(name, value) { this.attributes.set(String(name).toLowerCase(), String(value)); }
  removeAttribute(name) { this.attributes.delete(String(name).toLowerCase()); }
  hasAttribute(name) { return this.attributes.has(String(name).toLowerCase()); }
  append(...nodes) {
    for (const node of nodes) {
      const child = typeof node === 'string'
        ? Object.assign(new ShimNode('#text', this.ownerDocument), { _text: node })
        : node;
      if (child.parentElement) {
        const index = child.parentElement.children.indexOf(child);
        if (index >= 0) child.parentElement.children.splice(index, 1);
      }
      child.parentElement = this;
      this.children.push(child);
    }
  }
  replaceChildren(...nodes) { this.children = []; this._text = ''; this.append(...nodes); }
  addEventListener(type, fn) {
    if (!this.listeners.has(type)) this.listeners.set(type, []);
    this.listeners.get(type).push(fn);
  }
  dispatchEvent(event) {
    event.target ||= this;
    event.preventDefault ||= () => {};
    event.stopPropagation ||= () => {};
    for (const fn of this.listeners.get(event.type) || []) fn(event);
    return true;
  }
  focus() { this.ownerDocument.activeElement = this; }
  click() { this.dispatchEvent({ type: 'click' }); }
}

function nodesWithClass(root, cls) {
  const out = [];
  const visit = (node) => {
    for (const child of node.children) {
      if (!child.className) continue;
      if (child.className.split(/\s+/).includes(cls)) out.push(child);
      visit(child);
    }
  };
  visit(root);
  return out;
}

const PICKER_COPY = {
  newChat: 'Nhắn mới',
  cancel: 'Hủy',
  searchLabel: 'Tìm người',
  searchingUsers: 'Đang tìm người dùng…',
  loadingContacts: 'Đang tải danh bạ gợi ý…',
  noSearchUsers: 'Không tìm thấy người dùng phù hợp.',
  noSuggestedContacts: 'Chưa có liên hệ gợi ý. Bạn có thể tìm theo tên hoặc số điện thoại.',
  searchUsersError: 'Chưa tìm kiếm được người dùng.',
  contactsError: 'Chưa tải được danh bạ gợi ý.',
  tryAgain: 'Thử lại',
};

const flush = () => new Promise((resolve) => setTimeout(resolve, 0));

function makePicker({ client = {} } = {}) {
  const doc = { activeElement: null };
  doc.createElement = (tag) => new ShimNode(tag, doc);
  const node = (tag) => new ShimNode(tag, doc);
  const els = {
    newBtn: node('button'),
    inboxEmptyCta: node('button'),
    inboxPane: node('aside'),
    workspaceSection: node('section'),
    newPanel: node('div'),
    newSearchInput: node('input'),
    newResults: node('div'),
  };
  const opened = [];
  const searches = [];
  const contactsRequests = [];
  const timers = [];
  const fullClient = {
    searchChatUsers: async (query) => {
      searches.push(query);
      return [{ userId: 'u-found', displayName: `Found ${query}`, phone: '0900 111 222' }];
    },
    listChatContacts: async () => {
      contactsRequests.push(true);
      return [
        { contactUserId: 'u-contact-1', displayName: 'Alice Contact', phone: '0901 234 567' },
        { userId: 'u-me', displayName: 'Me' },
      ];
    },
    ...client,
  };
  const picker = createDirectPicker({
    client: fullClient,
    el: (tag, className, text) => {
      const el = new ShimNode(tag, doc);
      if (className) el.className = className;
      if (text !== undefined) el.textContent = text;
      return el;
    },
    els,
    tr: (key) => PICKER_COPY[key] || key,
    setTimer: (fn) => { timers.push(fn); return timers.length; },
    clearTimer: (id) => { if (id) timers[id - 1] = null; },
    avatarNodeFor: (user, cls) => {
      const el = new ShimNode('span', doc);
      el.className = cls;
      el.textContent = (user.displayName || '').slice(0, 2);
      return el;
    },
    getAccount: () => ({ id: 'u-me' }),
    getEpoch: () => 1,
    handleChatError: () => false,
    openDirectWithUser: (userId) => { opened.push(userId); return Promise.resolve(); },
  });
  return { picker, els, doc, opened, searches, contactsRequests, timers, client: fullClient };
}

test('new chat picker replaces the inbox chrome, loads suggestions, and closes via CTA, Hủy, or Escape', async () => {
  const { picker, els, doc, contactsRequests } = makePicker();
  picker.translate();
  assert.equal(els.newPanel.hidden, true);
  assert.equal(els.inboxPane.dataset.panel, 'inbox');
  assert.equal(els.workspaceSection.dataset.newChat, 'false');
  assert.equal(els.newBtn.textContent, 'Nhắn mới');
  assert.equal(els.newBtn.getAttribute('aria-expanded'), 'false');

  // Empty-inbox CTA opens the dedicated panel and focuses its single search field.
  els.newSearchInput.value = 'stale';
  els.inboxEmptyCta.click();
  assert.equal(els.newPanel.hidden, false);
  assert.equal(els.inboxPane.dataset.panel, 'new');
  assert.equal(els.workspaceSection.dataset.newChat, 'true');
  assert.equal(els.newBtn.textContent, 'Hủy');
  assert.equal(els.newBtn.getAttribute('aria-expanded'), 'true');
  assert.equal(els.newSearchInput.value, '');
  assert.equal(doc.activeElement, els.newSearchInput);
  let status = nodesWithClass(els.newResults, 'status-message')[0];
  assert.equal(status.textContent, PICKER_COPY.loadingContacts);
  assert.equal(status.getAttribute('role'), 'status');
  assert.equal(status.className, 'status-message info');

  await flush();
  assert.deepEqual(contactsRequests, [true]);
  const rows = nodesWithClass(els.newResults, 'chat-user-result');
  assert.equal(rows.length, 1, 'current account is filtered out of suggestions');
  assert.match(rows[0].textContent, /Alice Contact/);
  assert.match(rows[0].textContent, /0901 234 567/);

  // Escape closes the panel, restores focus and clears transient lookup state.
  els.newPanel.dispatchEvent({ type: 'keydown', key: 'Escape' });
  assert.equal(els.newPanel.hidden, true);
  assert.equal(els.inboxPane.dataset.panel, 'inbox');
  assert.equal(els.workspaceSection.dataset.newChat, 'false');
  assert.equal(els.newBtn.textContent, 'Nhắn mới');
  assert.equal(els.newBtn.getAttribute('aria-expanded'), 'false');
  assert.equal(doc.activeElement, els.newBtn);
  assert.equal(els.newResults.children.length, 0);

  // Header button toggles open and "Hủy" closes without needing a route change.
  els.newBtn.click();
  assert.equal(els.newPanel.hidden, false);
  assert.equal(els.newBtn.textContent, 'Hủy');
  els.newBtn.click();
  assert.equal(els.newPanel.hidden, true);
  assert.equal(els.inboxPane.dataset.panel, 'inbox');
  assert.equal(els.newBtn.textContent, 'Nhắn mới');
});

test('new chat picker keeps search loading, empty and error states and opens the selected user', async () => {
  const { picker, els, doc, opened, searches, timers, client } = makePicker();
  await picker.toggleNewDmPanel(true);
  await flush();
  const input = els.newSearchInput;

  // Debounced query shows the searching state immediately, then the found user.
  input.value = 'Lan';
  input.dispatchEvent({ type: 'input' });
  let status = nodesWithClass(els.newResults, 'status-message')[0];
  assert.equal(status.textContent, PICKER_COPY.searchingUsers);
  assert.equal(status.getAttribute('role'), 'status');
  assert.equal(timers.filter(Boolean).length, 1);
  timers.find(Boolean)();
  await flush();
  assert.deepEqual(searches, ['Lan']);
  const found = nodesWithClass(els.newResults, 'chat-user-result');
  assert.equal(found.length, 1);
  assert.match(found[0].textContent, /Found Lan/);
  found[0].click();
  await flush();
  assert.deepEqual(opened, ['u-found']);
  assert.equal(els.newPanel.hidden, true);
  assert.equal(els.inboxPane.dataset.panel, 'inbox');
  assert.equal(els.workspaceSection.dataset.newChat, 'false');

  // Reopen for the error/empty path.
  await picker.toggleNewDmPanel(true);
  await flush();
  const originalSearch = client.searchChatUsers;
  client.searchChatUsers = async (query) => {
    searches.push(query);
    throw new Error('synthetic search outage');
  };
  input.value = 'Broken';
  input.dispatchEvent({ type: 'input' });
  timers.filter(Boolean).at(-1)();
  await flush();
  status = nodesWithClass(els.newResults, 'status-message')[0];
  assert.equal(status.textContent, PICKER_COPY.searchUsersError);
  assert.equal(status.getAttribute('role'), 'alert');
  assert.equal(status.className, 'status-message');
  const retry = nodesWithClass(els.newResults, 'chat-contact-retry')[0];
  assert.ok(retry, 'search failure offers a retry action');
  client.searchChatUsers = async (query) => {
    searches.push(query);
    return [];
  };
  retry.click();
  await flush();
  assert.deepEqual(searches, ['Lan', 'Broken', 'Broken']);
  status = nodesWithClass(els.newResults, 'status-message')[0];
  assert.equal(status.textContent, PICKER_COPY.noSearchUsers);
  assert.equal(status.getAttribute('role'), 'status');
  assert.equal(nodesWithClass(els.newResults, 'chat-contact-retry').length, 0);
  assert.equal(doc.activeElement, input, 'retry refocuses the search field');
  client.searchChatUsers = originalSearch;

  // Language switch updates button copy and the visible status copy.
  picker.translate();
  assert.equal(els.newBtn.textContent, 'Hủy');
});

test('opening New chat returns the page to the top so the heading clears the sticky header', () => {
  const previousWindow = globalThis.window;
  const scrolls = [];
  globalThis.window = { scrollTo: (...args) => scrolls.push(args) };
  try {
    const { els } = makePicker();
    els.inboxEmptyCta.click();
    assert.equal(els.newPanel.hidden, false);
    assert.deepEqual(scrolls, [[0, 0]]);
  } finally {
    if (previousWindow === undefined) delete globalThis.window;
    else globalThis.window = previousWindow;
  }
});
