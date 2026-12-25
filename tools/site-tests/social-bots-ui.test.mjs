import test from 'node:test';
import assert from 'node:assert/strict';
import { initSocialBots, MAX_BOTS_PER_OWNER } from '../../site/social/social-bots.js';

/**
 * Behaviour tests for the owner Bots dialog (site/social/social-bots.js).
 * A compact DOM models the bits of browser semantics the dialog depends on:
 * dialog modal open state, focusability, focus loss when the focused node is
 * removed, checkbox/radio values and label clicks.
 */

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
      const hasVal = m[2] !== undefined || m[3] !== undefined;
      const val = m[2] !== undefined ? m[2] : m[3];
      if (!el.hasAttribute(m[1])) return false;
      if (hasVal && el.getAttribute(m[1]) !== val) return false;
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

class FakeNode {
  constructor(doc, tagName) {
    this.ownerDocument = doc;
    this.tagName = String(tagName).toUpperCase();
    this.parentElement = null;
    this._attrs = new Map();
    this._children = [];
    this._listeners = new Map();
    this._text = '';
    this.value = '';
    this.checked = false;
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
  get type() { return this.getAttribute('type') || ''; }
  set type(value) { this.setAttribute('type', value); }
  get hidden() { return this.hasAttribute('hidden'); }
  set hidden(value) { if (value) this.setAttribute('hidden', ''); else this.removeAttribute('hidden'); }
  get disabled() { return this.hasAttribute('disabled'); }
  set disabled(value) { if (value) this.setAttribute('disabled', ''); else this.removeAttribute('disabled'); }
  get open() { return this.hasAttribute('open'); }
  set open(value) { if (value) this.setAttribute('open', ''); else this.removeAttribute('open'); }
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
    for (const child of this._children) child.parentElement = null;
    this._children = [];
    this._text = value == null ? '' : String(value);
  }

  getAttribute(name) {
    const key = String(name).toLowerCase();
    return this._attrs.has(key) ? this._attrs.get(key) : null;
  }
  setAttribute(name, value) { this._attrs.set(String(name).toLowerCase(), String(value)); }
  removeAttribute(name) { this._attrs.delete(String(name).toLowerCase()); }
  hasAttribute(name) { return this._attrs.has(String(name).toLowerCase()); }

  appendChild(child) {
    if (child.parentElement) child.remove();
    child.parentElement = this;
    this._children.push(child);
    return child;
  }
  append(...nodes) {
    for (const node of nodes) {
      if (typeof node === 'string') this._text += node;
      else if (node) this.appendChild(node);
    }
  }
  replaceChildren(...nodes) {
    for (const child of this._children) child.parentElement = null;
    this._children = [];
    this._text = '';
    for (const node of nodes) {
      if (typeof node === 'string') this._text += node;
      else if (node) { node.parentElement = this; this._children.push(node); }
    }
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
    for (let cur = this; cur; cur = cur.parentElement) {
      if (matchesSelector(cur, selector)) return cur;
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
  querySelector(selector) { return this.querySelectorAll(selector)[0] || null; }

  addEventListener(type, fn) {
    const key = String(type);
    if (!this._listeners.has(key)) this._listeners.set(key, new Set());
    this._listeners.get(key).add(fn);
  }
  removeEventListener(type, fn) {
    this._listeners.get(String(type))?.delete(fn);
  }
  dispatchEvent(event) {
    const ev = { ...event };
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
    if (!this.isConnected || this.disabled || this.hidden || this.closest('[hidden]')) return false;
    for (let cur = this; cur; cur = cur.parentElement) {
      if (cur.tagName === 'DIALOG' && !cur.open) return false;
    }
    this.ownerDocument.activeElement = this;
    return true;
  }
  select() {
    this._selected = true;
    this._selection = [0, String(this.value).length];
  }
  showModal() { this.open = true; }
  close() {
    if (!this.open) return;
    this.open = false;
    this.dispatchEvent({ type: 'close' });
  }
}

class FakeDocument {
  constructor() {
    this.documentElement = new FakeNode(this, 'html');
    this.body = new FakeNode(this, 'body');
    this.documentElement.appendChild(this.body);
    this._active = this.body;
  }
  get activeElement() {
    const active = this._active;
    return active && active.isConnected ? active : this.body;
  }
  set activeElement(node) { this._active = node; }
  createElement(tag) { return new FakeNode(this, tag); }
  createElementNS(_ns, tag) { return new FakeNode(this, tag); }
  getElementById(id) {
    return this.documentElement.querySelector(`#${id}`);
  }
}

function mount({ client, clipboard = null } = {}) {
  const doc = new FakeDocument();
  const dialog = doc.createElement('dialog');
  dialog.id = 'bots-dialog';
  dialog.className = 'bots-dialog';
  const content = doc.createElement('div');
  content.id = 'bots-dialog-content';
  dialog.append(content);
  doc.body.append(dialog);
  const win = { navigator: clipboard ? { clipboard } : {} };
  const api = initSocialBots({ document: doc, window: win, client, onSessionExpired: () => {} });
  assert.ok(api, 'bot dialog mounts');
  api.setSignedIn({ id: 'user-1', displayName: 'Owner' });
  return { doc, dialog, root: content, api, win };
}

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((res, rej) => { resolve = res; reject = rej; });
  return { promise, resolve, reject };
}

const flush = async () => {
  for (let i = 0; i < 6; i += 1) await new Promise((resolve) => setTimeout(resolve, 0));
};

function makeBot(overrides = {}) {
  return {
    id: 'bot-1',
    username: 'helper_bot',
    displayName: 'Helper Bot',
    description: 'Answers questions',
    enabled: true,
    credentialActive: true,
    credentialGeneration: 2,
    commands: [{ command: 'help', description: 'Show help', usageSuffix: '' }],
    delivery: {
      mode: 'POLLING', secretConfigured: false, url: '',
      pendingUpdateCount: 0, inFlightCount: 0,
    },
    ...overrides,
  };
}

function typeInto(doc, input, value, eventType = 'input') {
  input.focus();
  input.value = value;
  input.dispatchEvent({ type: eventType });
}

function makeClient(bot, overrides = {}) {
  const calls = { updateMyBot: [], commands: [], webhook: [], rotated: 0 };
  const client = {
    async listMyBots() { return { items: [bot], nextCursor: null }; },
    async getMyBot() { return structuredClone(bot); },
    async getMyBotDelivery() { return structuredClone(bot.delivery); },
    async createMyBot() { throw new Error('unused'); },
    async updateMyBot(_id, patch) {
      calls.updateMyBot.push(patch);
      // Mirrors the server: PATCH profile does not touch commands or delivery.
      return { ...structuredClone(bot), ...patch };
    },
    async rotateMyBotToken() { calls.rotated += 1; return { bot: structuredClone(bot), token: 'nxb_new_token', credentialGeneration: 3 }; },
    async revokeMyBotToken() { return { ...structuredClone(bot), credentialActive: false }; },
    async deleteMyBot() { return null; },
    async replaceMyBotCommands(_id, commands) { calls.commands.push(commands); return { commands }; },
    async putMyBotWebhook(_id, body) { calls.webhook.push(body); return { mode: 'WEBHOOK', secretConfigured: true, url: body.url, pendingUpdateCount: 0, inFlightCount: 0 }; },
    async deleteMyBotWebhook() { return { mode: 'POLLING', secretConfigured: false, url: '', pendingUpdateCount: 0, inFlightCount: 0 }; },
    ...overrides,
  };
  return { client, calls };
}

async function openManage(mountResult) {
  const { api, root } = mountResult;
  api.openDialog(root, { initialView: 'list' });
  await flush();
  const card = root.querySelector('.bots-item-card');
  assert.ok(card, 'bot list loaded');
  card.focus();
  card.click();
  await flush();
  return root;
}

test('delivery tab offers only Replace secret when the bot has no webhook secret yet', async () => {
  const bot = makeBot();
  const { client } = makeClient(bot);
  const view = mount({ client });
  const root = await openManage(view);
  const tabByText = (label) => root.querySelectorAll('[role="tab"]').find((tab) => tab.textContent === label);
  const deliveryTab = tabByText('Nhận lệnh');
  assert.ok(deliveryTab, 'delivery tab exists');
  deliveryTab.focus();
  deliveryTab.click();
  await flush();

  const radioValues = () => root.querySelectorAll('input[type="radio"]').map((input) => input.value);
  assert.deepEqual(radioValues(), ['REPLACE'], 'CLEAR/KEEP cannot be sent before a secret exists');
  assert.ok(root.querySelector('#bots-webhook-secret'), 'first-time setup asks for a secret');

  // Once a secret is configured the server accepts KEEP and CLEAR again.
  client.getMyBotDelivery = async () => ({ mode: 'WEBHOOK', secretConfigured: true, url: 'https://hooks.example.test/x', pendingUpdateCount: 0, inFlightCount: 0 });
  const statusCard = root.querySelector('.bots-section-card');
  const refresh = statusCard.querySelectorAll('button').find((button) => button.textContent.trim() === 'Làm mới');
  assert.ok(refresh, 'delivery refresh button exists');
  refresh.focus();
  refresh.click();
  await flush();
  assert.deepEqual(radioValues(), ['KEEP', 'REPLACE', 'CLEAR']);

  // A Clear action now asks for confirmation before saving.
  const clear = root.querySelectorAll('input[type="radio"]').find((input) => input.value === 'CLEAR');
  clear.focus();
  clear.checked = true;
  clear.dispatchEvent({ type: 'change' });
  const form = root.querySelector('.bots-form');
  form.dispatchEvent({ type: 'submit', preventDefault() {} });
  assert.ok(root.querySelector('.bots-confirm-panel'), 'clearing a configured secret requires confirmation');
});

test('saving the bot profile keeps unsaved command and delivery drafts', async () => {
  const bot = makeBot();
  const { client } = makeClient(bot);
  const view = mount({ client });
  const root = await openManage(view);

  // Stage a webhook URL edit on the Delivery tab.
  root.querySelector('[data-focus-key="tab-delivery"]').click();
  await flush();
  const url = root.querySelector('#bots-webhook-url');
  typeInto(view.doc, url, 'https://edited.example.test/hook');

  // Stage an unsaved command row on the Commands tab.
  root.querySelector('[data-focus-key="tab-commands"]').click();
  root.querySelector('[data-focus-key="command-add"]').click();
  await flush();
  const nameInputs = root.querySelectorAll('.bots-cmd-name-input');
  const newRow = nameInputs[nameInputs.length - 1];
  assert.ok(newRow, 'new command row rendered');
  typeInto(view.doc, newRow, 'weather');
  const cards = root.querySelectorAll('.bots-cmd-card');
  const inputs = cards[cards.length - 1].querySelectorAll('input');
  typeInto(view.doc, inputs[1], 'Forecast');

  // Save the Profile tab.
  root.querySelector('[data-focus-key="tab-profile"]').click();
  const profileForm = root.querySelector('.bots-form');
  const nameInput = root.querySelector('#bots-edit-name');
  typeInto(view.doc, nameInput, 'Helper Bot Two');
  profileForm.dispatchEvent({ type: 'submit', preventDefault() {} });
  await flush();
  assert.match(root.textContent, /Đã lưu hồ sơ bot/);

  // Unsaved command edits survive the profile save.
  root.querySelector('[data-focus-key="tab-commands"]').click();
  const keptNames = root.querySelectorAll('.bots-cmd-name-input').map((input) => input.value);
  assert.ok(keptNames.includes('weather'), 'unsaved command row survives profile save');
  const keptDescs = root.querySelectorAll('.bots-cmd-card').at(-1).querySelectorAll('input').map((input) => input.value);
  assert.ok(keptDescs.includes('Forecast'));

  // Unsaved webhook edit survives both the profile save and a delivery refresh.
  root.querySelector('[data-focus-key="tab-delivery"]').click();
  await flush();
  assert.equal(root.querySelector('#bots-webhook-url').value, 'https://edited.example.test/hook');
});

test('late manage and delivery responses do not overwrite edits already in progress', async () => {
  const bot = makeBot();
  const detail = deferred();
  const { client } = makeClient(bot, {
    getMyBot: async () => detail.promise,
  });
  const view = mount({ client });
  view.api.openDialog(view.root, { initialView: 'list' });
  await flush();
  const card = view.root.querySelector('.bots-item-card');
  card.focus();
  card.click();
  // The cached bot renders immediately while the fresh detail request is still pending.
  const nameInput = view.root.querySelector('#bots-edit-name');
  assert.ok(nameInput, 'cached profile renders while the detail request is pending');
  typeInto(view.doc, nameInput, 'Local Edit');
  detail.resolve(structuredClone(bot));
  await flush();
  assert.equal(view.root.querySelector('#bots-edit-name').value, 'Local Edit',
    'a slow detail response must not replace text the owner already typed');

  // Delivery refresh while the URL field has unsaved edits.
  const delivery = deferred();
  client.getMyBotDelivery = async () => delivery.promise;
  view.root.querySelector('[data-focus-key="tab-delivery"]').click();
  await flush();
  const url = view.root.querySelector('#bots-webhook-url');
  typeInto(view.doc, url, 'https://mine.example.test/hook');
  delivery.resolve({ mode: 'WEBHOOK', secretConfigured: true, url: 'https://server.example.test/hook', pendingUpdateCount: 0, inFlightCount: 0 });
  await flush();
  assert.equal(view.root.querySelector('#bots-webhook-url').value, 'https://mine.example.test/hook',
    'a delivery refresh must not replace a draft the owner already edited');
});

test('token receipt fallback copy selects the revealed token and stale clipboard results are ignored', async () => {
  const bot = makeBot({ commands: [], delivery: { mode: 'POLLING', secretConfigured: false, url: '', pendingUpdateCount: 0, inFlightCount: 0 } });
  const clipboard = {
    mode: 'reject',
    writeText: async () => {
      if (clipboard.mode === 'reject') throw new Error('clipboard denied');
      if (clipboard.mode === 'deferred') return clipboard.pending.promise;
    },
  };
  const { client } = makeClient(bot, {
    createMyBot: async () => ({ bot: structuredClone(bot), token: 'nxb_secret_token', credentialGeneration: 1 }),
    rotateMyBotToken: async () => ({ bot: structuredClone(bot), token: 'nxb_rotated_token', credentialGeneration: 3 }),
  });
  const view = mount({ client, clipboard });
  view.api.openDialog(view.root, { initialView: 'create' });
  await flush();
  const form = view.root.querySelector('.bots-form');
  typeInto(view.doc, view.root.querySelector('#bots-create-username'), 'helper_bot');
  typeInto(view.doc, view.root.querySelector('#bots-create-name'), 'Helper Bot');
  form.dispatchEvent({ type: 'submit', preventDefault() {} });
  await flush();

  const tokenInput = view.root.querySelector('input[data-token-input="true"]');
  assert.ok(tokenInput, 'token receipt rendered after creation');
  assert.equal(tokenInput.type, 'password');

  // Clipboard denial: reveal + focus + select the token for manual copying.
  view.root.querySelector('[data-focus-key="token-copy"]').click();
  await flush();
  const revealed = view.root.querySelector('input[data-token-input="true"]');
  assert.equal(revealed.type, 'text', 'fallback reveals the token');
  assert.equal(revealed.value, 'nxb_secret_token');
  assert.equal(view.doc.activeElement, revealed, 'fallback keeps focus on the token input');
  assert.equal(revealed._selected, true, 'fallback selects the token for manual copy');
  assert.match(view.root.textContent, /Không tự sao chép được/);

  // A clipboard promise that settles after the receipt was replaced must not
  // mark the replacement receipt as copied.
  clipboard.mode = 'deferred';
  clipboard.pending = deferred();
  const copyBtn = view.root.querySelector('[data-focus-key="token-copy"]');
  copyBtn.focus();
  copyBtn.click();
  await flush();
  view.root.querySelector('[data-focus-key="token-done"]').click();
  const rotate = view.root.querySelector('[data-focus-key="rotate-token"]');
  rotate.focus();
  rotate.click();
  view.root.querySelector('[data-focus-key="confirm-ok"]').click();
  await flush();
  const newReceipt = view.root.querySelector('input[data-token-input="true"]');
  assert.ok(newReceipt && newReceipt.value === 'nxb_rotated_token');
  clipboard.pending.resolve();
  await flush();
  assert.doesNotMatch(view.root.querySelector('[data-focus-key="token-copy"]').textContent, /Đã sao chép token/,
    'stale clipboard completion must not update a newer receipt');
});

test('bots dialog keeps keyboard focus on the replacement control across re-renders', async () => {
  const bot = makeBot();
  const { client } = makeClient(bot);
  const view = mount({ client });
  const { doc, root } = view;
  view.api.openDialog(root, { initialView: 'list' });
  await flush();
  assert.equal(doc.activeElement, root.querySelector('[data-focus-key="refresh-list"]'),
    'list load keeps focus inside the dialog');

  const card = root.querySelector('.bots-item-card');
  card.focus();
  card.click();
  const firstBack = root.querySelector('[data-focus-key="back"]');
  assert.equal(doc.activeElement, firstBack, 'opening a bot focuses its Back control');
  await flush();
  const back = root.querySelector('[data-focus-key="back"]');
  assert.notEqual(back, firstBack);
  assert.equal(doc.activeElement, back, 'detail refresh restores focus to the replacement Back control');

  const commandsTab = root.querySelector('[data-focus-key="tab-commands"]');
  commandsTab.focus();
  commandsTab.click();
  const selectedTab = root.querySelector('[data-focus-key="tab-commands"]');
  assert.notEqual(selectedTab, commandsTab, 'tab click re-renders the dialog');
  assert.equal(selectedTab.getAttribute('aria-selected'), 'true');
  assert.equal(doc.activeElement, selectedTab, 'keyboard activation keeps focus on the new tab button');

  // Removing a command row moves focus to the Add command button instead of <body>.
  const remove = root.querySelector('.bots-icon-btn.is-danger');
  remove.focus();
  remove.click();
  assert.equal(doc.activeElement, root.querySelector('[data-focus-key="command-add"]'));

  // Tab arrow keys move to the next tab and keep focus.
  const currentTab = root.querySelector('[data-focus-key="tab-commands"]');
  currentTab.focus();
  currentTab.dispatchEvent({ type: 'keydown', key: 'ArrowRight', preventDefault() {} });
  assert.equal(doc.activeElement, root.querySelector('[data-focus-key="tab-delivery"]'));
  await flush();

  // Confirming a destructive action focuses Cancel first and restores the trigger on cancel.
  const profileTab = root.querySelector('[data-focus-key="tab-profile"]');
  profileTab.click();
  const deleteBtn = root.querySelector('[data-focus-key="delete-bot"]');
  deleteBtn.focus();
  deleteBtn.click();
  assert.ok(root.querySelector('.bots-confirm-panel'));
  const cancel = root.querySelector('[data-focus-key="confirm-cancel"]');
  assert.equal(doc.activeElement, cancel, 'confirmation panel focuses the safe action');
  cancel.click();
  assert.equal(root.querySelector('.bots-confirm-panel'), null);
  assert.equal(doc.activeElement, root.querySelector('[data-focus-key="delete-bot"]'),
    'cancelling returns focus to the control that opened the confirmation');
});

test('aria-controls attributes on dialog openers point at existing dialogs', async () => {
  const { readFileSync } = await import('node:fs');
  const html = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
  const ids = new Set([...html.matchAll(/\bid="([^"]+)"/g)].map((match) => match[1]));
  for (const opener of [
    'nav-tab-shorts', 'session-user-pill', 'home-profile', 'home-friends', 'home-requests',
    'home-discover', 'home-bots', 'shorts-button', 'home-all', 'cover-open', 'avatar-open',
    'public-preview', 'shorts-comments', 'nav-tab-profile', 'account-bots-open',
  ]) {
    const tag = html.match(new RegExp(`<[^>]*\\bid="${opener}"[^>]*>`))?.[0] || '';
    const target = /\baria-controls="([^"]+)"/.exec(tag)?.[1];
    assert.ok(target, `${opener} must declare aria-controls`);
    assert.ok(ids.has(target), `${opener} aria-controls="${target}" must reference an existing element`);
  }
});

test('bot list flags a newer failed delivery with a warning pill and accessible name', async () => {
  const healthy = makeBot({
    delivery: {
      mode: 'WEBHOOK', secretConfigured: true, url: 'https://hooks.example.test/bot',
      pendingUpdateCount: 0, inFlightCount: 0,
      lastSuccessAt: '2026-12-24T10:10:00Z', lastErrorAt: '2026-12-24T10:00:00Z',
    },
  });
  const view = mount({ client: makeClient(healthy).client });
  view.api.openDialog(view.root, { initialView: 'list' });
  await flush();
  let pills = view.root.querySelectorAll('.bots-pill');
  assert.equal(pills.some((pill) => pill.className.includes('is-warn')), false, 'healthy bot has no warning pill');
  assert.equal(view.root.querySelector('.bots-item-card').getAttribute('aria-label'), 'Quản lý bot Helper Bot');

  const failing = makeBot({
    delivery: {
      ...healthy.delivery, pendingUpdateCount: 3, lastErrorCode: 'HTTP_500',
      lastSuccessAt: '2026-12-24T10:00:00Z', lastErrorAt: '2026-12-24T10:10:00Z',
    },
  });
  const failingView = mount({ client: makeClient(failing).client });
  failingView.api.openDialog(failingView.root, { initialView: 'list' });
  await flush();
  pills = failingView.root.querySelectorAll('.bots-pill');
  const warn = pills.find((pill) => pill.className.includes('is-warn'));
  assert.ok(warn, 'failing delivery surfaces a warning pill in the list');
  assert.equal(warn.textContent, 'Lỗi gửi');
  assert.match(failingView.root.querySelector('.bots-item-card').getAttribute('aria-label'), /Lỗi gửi$/);

  // Never succeeded: a recorded error is still an issue. Admin-disabled bots stay quiet.
  const neverOk = makeBot({
    delivery: { ...healthy.delivery, lastSuccessAt: null, lastErrorAt: '2026-12-24T10:00:00Z' },
  });
  const neverView = mount({ client: makeClient(neverOk).client });
  neverView.api.openDialog(neverView.root, { initialView: 'list' });
  await flush();
  assert.ok(neverView.root.querySelectorAll('.bots-pill').some((pill) => pill.className.includes('is-warn')));

  const disabled = makeBot({ adminDisabled: true, delivery: { ...healthy.delivery, lastSuccessAt: null } });
  const disabledView = mount({ client: makeClient(disabled).client });
  disabledView.api.openDialog(disabledView.root, { initialView: 'list' });
  await flush();
  assert.equal(disabledView.root.querySelectorAll('.bots-pill').some((pill) => pill.className.includes('is-warn')), false);
});

test('bot quota limit disables Create bot with a visible reason in both languages', async () => {
  const makeBots = (count) => Array.from({ length: count }, (_, i) => makeBot({
    id: `bot-${i + 1}`, username: `helper_${i + 1}_bot`,
  }));
  const atLimit = makeClient(null, {
    listMyBots: async () => ({ items: makeBots(MAX_BOTS_PER_OWNER), nextCursor: null }),
  });
  const view = mount({ client: atLimit.client });
  view.api.openDialog(view.root, { initialView: 'list' });
  await flush();
  let create = view.root.querySelector('#bots-create-open');
  assert.equal(create.disabled, true, 'Create bot is disabled at the owner limit');
  assert.equal(create.getAttribute('aria-describedby'), 'bots-quota-helper');
  const helper = view.root.querySelector('#bots-quota-helper');
  assert.ok(helper, 'the limit reason is rendered inline, not only in an aria attribute');
  assert.equal(helper.textContent, `Đã đạt giới hạn ${MAX_BOTS_PER_OWNER} bot. Xóa bớt một bot để tạo bot mới.`);
  assert.match(view.root.querySelector('.bots-list-meta').textContent, new RegExp(`${MAX_BOTS_PER_OWNER} / ${MAX_BOTS_PER_OWNER} bot`));

  view.api.applyLanguage('en');
  create = view.root.querySelector('#bots-create-open');
  assert.equal(create.disabled, true, 'Create bot stays disabled after switching language');
  assert.equal(create.getAttribute('aria-describedby'), 'bots-quota-helper');
  assert.equal(view.root.querySelector('#bots-quota-helper').textContent,
    `You have reached the ${MAX_BOTS_PER_OWNER}-bot limit. Delete a bot to create a new one.`);

  // One slot below the limit: Create is enabled and no limit hint is shown.
  const below = makeClient(null, {
    listMyBots: async () => ({ items: makeBots(MAX_BOTS_PER_OWNER - 1), nextCursor: null }),
  });
  const belowView = mount({ client: below.client });
  belowView.api.openDialog(belowView.root, { initialView: 'list' });
  await flush();
  create = belowView.root.querySelector('#bots-create-open');
  assert.equal(create.disabled, false);
  assert.equal(create.getAttribute('aria-describedby'), null);
  assert.equal(belowView.root.querySelector('#bots-quota-helper'), null);
});

test('WEB-1: opening a bot while a list refresh is in flight leaves the list usable after Back', async () => {
  const bot = makeBot();
  const listCalls = [];
  let holdSecondList = null;
  const { client } = makeClient(bot, {
    listMyBots() {
      listCalls.push(Date.now());
      if (listCalls.length === 1) return Promise.resolve({ items: [bot], nextCursor: null });
      const d = deferred();
      holdSecondList = d;
      return d.promise;
    },
  });
  const view = mount({ client });
  const { api, root } = view;
  api.openDialog(root, { initialView: 'list' });
  await flush();
  assert.ok(root.querySelector('.bots-item-card'), 'initial list loaded');
  // Click Refresh -> second list request is in flight (holdSecondList pending).
  const refreshBtn = root.querySelector('[data-focus-key="refresh-list"]');
  refreshBtn.click();
  await flush();
  assert.ok(holdSecondList, 'refresh request started');
  // While refresh is in flight, open a bot (supersedes the list request).
  root.querySelector('.bots-item-card').click();
  await flush();
  // Resolve the stale list response.
  holdSecondList.resolve({ items: [bot], nextCursor: null });
  await flush();
  // Back to list.
  const back = root.querySelector('[data-focus-key="back"]');
  assert.ok(back, 'manage view is open');
  back.click();
  await flush();
  const createBtn = root.querySelector('[data-focus-key="create-open"]');
  const refreshAfter = root.querySelector('[data-focus-key="refresh-list"]');
  assert.equal(createBtn.disabled, false, 'Create bot should be enabled after returning to the list');
  assert.equal(refreshAfter.disabled, false, 'Refresh should be enabled after returning to the list');
  // The list lane must accept a fresh request instead of short-circuiting on a stuck flag.
  refreshAfter.click();
  await flush();
  assert.equal(listCalls.length, 3, 'Refresh after Back starts a new list request');
});

test('WEB-1: switching bots while a delivery refresh is in flight leaves delivery usable for the next bot', async () => {
  const botA = makeBot({ id: 'bot-a', username: 'bot_a', displayName: 'Bot A' });
  const botB = makeBot({ id: 'bot-b', username: 'bot_b', displayName: 'Bot B', delivery: { mode: 'WEBHOOK', secretConfigured: true, url: 'https://b.example/hook', pendingUpdateCount: 0, inFlightCount: 0, generation: 2 } });
  let holdDelivery = null;
  let deliveryCalls = 0;
  const { client } = makeClient(botA, {
    async listMyBots() { return { items: [botA, botB], nextCursor: null }; },
    async getMyBot(id) { return structuredClone(id === 'bot-a' ? botA : botB); },
    getMyBotDelivery(id) {
      deliveryCalls += 1;
      if (id === 'bot-a') { const d = deferred(); holdDelivery = d; return d.promise; }
      return Promise.resolve(structuredClone(botB.delivery));
    },
  });
  const view = mount({ client });
  const { api, root } = view;
  api.openDialog(root, { initialView: 'list' });
  await flush();
  // Open bot A.
  root.querySelectorAll('.bots-item-card')[0].click();
  await flush();
  // Go to the delivery tab -> starts the held refreshDelivery for bot A.
  root.querySelector('[data-focus-key="tab-delivery"]').click();
  await flush();
  assert.ok(holdDelivery, 'delivery refresh for A started');
  // Back to list and open bot B while A's refresh is still pending.
  root.querySelector('[data-focus-key="back"]').click();
  await flush();
  root.querySelectorAll('.bots-item-card')[1].click();
  await flush();
  // Resolve the stale A delivery response.
  holdDelivery.resolve(structuredClone(botA.delivery));
  await flush();
  root.querySelector('[data-focus-key="tab-delivery"]').click();
  await flush();
  const refreshBtn = root.querySelector('[data-focus-key="refresh-delivery"]');
  assert.ok(refreshBtn, 'delivery refresh button exists');
  assert.equal(refreshBtn.disabled, false, 'delivery Refresh should not stay disabled for bot B');
  refreshBtn.click();
  await flush();
  assert.ok(deliveryCalls >= 3, 'clicking Refresh for bot B should call getMyBotDelivery');
});

test('WEB-1: closing and reopening the dialog drops a pending list load instead of sticking it', async () => {
  const bot = makeBot();
  let listCalls = 0;
  const held = [];
  const { client } = makeClient(bot, {
    listMyBots() {
      listCalls += 1;
      if (listCalls === 1) return Promise.resolve({ items: [bot], nextCursor: null });
      const d = deferred();
      held.push(d);
      return d.promise;
    },
  });
  const view = mount({ client });
  const { api, root } = view;
  api.openDialog(root, { initialView: 'list' });
  await flush();
  assert.ok(root.querySelector('.bots-item-card'), 'initial list loaded');
  root.querySelector('[data-focus-key="refresh-list"]').click();
  await flush();
  assert.equal(listCalls, 2, 'refresh request started');
  api.closeDialog();
  api.openDialog(root, { initialView: 'list' });
  await flush();
  assert.equal(listCalls, 3, 'reopening the dialog starts a fresh list request');
  // Resolving the abandoned refresh must not clear the loading state of the new request.
  held[0].resolve({ items: [], nextCursor: null });
  await flush();
  const refreshBtn = root.querySelector('[data-focus-key="refresh-list"]');
  assert.equal(refreshBtn.disabled, true, 'stale refresh settling must not unlock the newer in-flight list');
  held[1].resolve({ items: [bot], nextCursor: null });
  await flush();
  assert.equal(root.querySelector('[data-focus-key="refresh-list"]').disabled, false);
  assert.ok(root.querySelector('.bots-item-card'), 'newest list response rendered');
});
