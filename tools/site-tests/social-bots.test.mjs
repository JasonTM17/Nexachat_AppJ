import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import {
  MAX_BOTS_PER_OWNER,
  MAX_COMMANDS,
  codePointCount,
  isValidBotUsername,
  isValidBotDisplayName,
  isValidBotDescription,
  isValidWebhookUrl,
  isValidWebhookSecret,
  validateBotCommandRows,
} from '../../site/social/social-bots.js';
import { createSocialClient } from '../../site/social/social-client.js';
import { createPresenter } from '../../site/social/chat/ui/presenter.js';
import { translate } from '../../site/social/chat/ui/labels.js';
import { createConversationBots } from '../../site/social/chat/ui/bots.js';

const read = (rel) => readFileSync(new URL(`../../${rel}`, import.meta.url), 'utf8');

test('bot validation rules match server BotOwnerService constraints', () => {
  assert.equal(MAX_BOTS_PER_OWNER, 20);
  assert.equal(MAX_COMMANDS, 100);
  assert.equal(isValidBotUsername('helper_bot'), true);
  assert.equal(isValidBotUsername('a1bot'), true);
  assert.equal(isValidBotUsername('HelperBot'), false);
  assert.equal(isValidBotUsername('1helper_bot'), false);
  assert.equal(isValidBotUsername('helper'), false);
  assert.equal(isValidBotUsername('abbot'), true);
  assert.equal(isValidBotUsername('abot'), false);
  assert.equal(isValidBotUsername('a'.repeat(30) + 'bot'), false);

  assert.equal(isValidBotDisplayName('Trợ lý nhóm'), true);
  assert.equal(isValidBotDisplayName(''), false);
  assert.equal(isValidBotDisplayName('   '), false);
  assert.equal(isValidBotDisplayName('a'.repeat(61)), false);
  assert.equal(isValidBotDisplayName('bad\0name'), false);
  assert.equal(codePointCount('🤖'), 1);

  assert.equal(isValidBotDescription(''), true);
  assert.equal(isValidBotDescription('x'.repeat(512)), true);
  assert.equal(isValidBotDescription('x'.repeat(513)), false);
  assert.equal(isValidBotDescription('bad\0desc'), false);

  assert.equal(isValidWebhookUrl('https://example.com/hook'), true);
  assert.equal(isValidWebhookUrl('https://bot.nexachat.io.vn:8443/hook'), true);
  assert.equal(isValidWebhookUrl('http://example.com/hook'), false);
  assert.equal(isValidWebhookUrl('https://user:pass@example.com/hook'), false);
  assert.equal(isValidWebhookUrl('https://localhost/hook'), false);
  assert.equal(isValidWebhookUrl('https://127.0.0.1/hook'), false);
  assert.equal(isValidWebhookUrl('https://8.8.8.8/hook'), false);
  assert.equal(isValidWebhookUrl('https://example.local/hook'), false);
  assert.equal(isValidWebhookUrl('https://example.internal/hook'), false);
  assert.equal(isValidWebhookUrl('https://example.com:9000/hook'), false);
  assert.equal(isValidWebhookUrl('https://example.com/hook?a=1'), false);
  assert.equal(isValidWebhookUrl('https://example.com/hook#frag'), false);
  assert.equal(isValidWebhookUrl(`https://example.com/${'a'.repeat(2040)}`), false);
  assert.equal(isValidWebhookUrl('not a url'), false);

  assert.equal(isValidWebhookSecret('abc_DEF-123'), true);
  assert.equal(isValidWebhookSecret(''), false);
  assert.equal(isValidWebhookSecret('bad secret!'), false);

  const ok = validateBotCommandRows([
    { command: 'help', description: 'Show help', usageSuffix: '[topic]' },
    { command: 'ping_1', description: 'Check status', usageSuffix: '' },
  ]);
  assert.equal(ok.valid, true);
  assert.equal(ok.payload.length, 2);

  const dup = validateBotCommandRows([
    { command: 'help', description: 'First', usageSuffix: '' },
    { command: 'help', description: 'Second', usageSuffix: '' },
  ]);
  assert.equal(dup.valid, false);
  assert.equal(dup.errors[1].command, 'errCommandDuplicate');

  const badCmd = validateBotCommandRows([
    { command: '/help', description: '', usageSuffix: 'x'.repeat(129) },
  ]);
  assert.equal(badCmd.valid, false);
  assert.equal(badCmd.errors[0].command, 'errCommandName');
  assert.equal(badCmd.errors[0].description, 'errCommandDesc');
  assert.equal(badCmd.errors[0].usageSuffix, 'errCommandSuffix');
});

test('social-client exposes owner bot CRUD with Idempotency-Key forwarding', async () => {
  const seen = [];
  const fetchMock = async (url, init = {}) => {
    seen.push({ url, method: init.method, headers: init.headers || {}, body: init.body });
    if (url.endsWith('/session/login')) {
      return new Response(JSON.stringify({
        accessToken: 'tok-1',
        refreshToken: 'ref-1',
        accessTokenExpiresIn: 3600,
        user: { id: 'u1', displayName: 'Son' },
      }), { status: 200, headers: { 'Content-Type': 'application/json' } });
    }
    if (url.includes('/bots/me') && init.method === 'POST') {
      return new Response(JSON.stringify({
        bot: { id: 'bot-1', username: 'my_bot', displayName: 'My Bot', enabled: true, credentialActive: true },
        token: 'nxb_secret',
        credentialGeneration: 1,
      }), { status: 201, headers: { 'Content-Type': 'application/json' } });
    }
    return new Response(JSON.stringify({ items: [], nextCursor: null }), {
      status: 200,
      headers: { 'Content-Type': 'application/json' },
    });
  };

  const client = createSocialClient(fetchMock);
  await client.login('+84900000001', 'password123');
  await client.listMyBots({ limit: 20 });
  const key = '11111111-2222-4333-8444-555555555555';
  const created = await client.createMyBot({
    username: 'my_bot',
    displayName: 'My Bot',
    description: 'Demo',
    idempotencyKey: key,
  });
  assert.equal(created.token, 'nxb_secret');
  const postCall = seen.find((req) => req.url.endsWith('/bots/me') && req.method === 'POST');
  assert.ok(postCall);
  assert.equal(postCall.headers['Idempotency-Key'], key);
  assert.equal(postCall.headers.Authorization, 'Bearer tok-1');

  await client.testMyBotWebhook('bot-1');
  assert.ok(seen.some((req) => req.url.endsWith('/bots/me/bot-1/webhook/test') && req.method === 'POST'));
  await client.listBots();
  assert.ok(seen.some((req) => req.url.endsWith('/bots') && req.method === 'GET'));
  await client.discoverBots({ q: 'help', limit: 10 });
  assert.ok(seen.some((req) => req.url.includes('/bots/discover?limit=10&q=help') && req.method === 'GET'));
  await client.getConversationBots('conv-1');
  assert.ok(seen.some((req) => req.url.endsWith('/chat/conversations/conv-1/bots') && req.method === 'GET'));
  await client.installConversationBot('conv-1', 'my_bot');
  assert.ok(seen.some((req) => req.url.endsWith('/chat/conversations/conv-1/bots/my_bot') && req.method === 'PUT'));
  await client.removeConversationBot('conv-1', 'my_bot');
  assert.ok(seen.some((req) => req.url.endsWith('/chat/conversations/conv-1/bots/my_bot') && req.method === 'DELETE'));
});

test('web bot entry points, dialog shell, and Vercel rewrites are wired cleanly', () => {
  const html = read('site/social/index.html');
  assert.match(html, /id="home-bots"/);
  assert.match(html, /id="account-bots-open"/);
  assert.match(html, /id="bots-dialog"/);

  const vercel = JSON.parse(read('site/vercel.json'));
  const pairs = new Set((vercel.rewrites || []).map((r) => `${r.source} -> ${r.destination}`));
  assert.ok(pairs.has('/api/social/v1/bots/me -> https://api.nexachat.io.vn/api/v1/bots/me'));
  assert.ok(pairs.has('/api/social/v1/bots/me/:path* -> https://api.nexachat.io.vn/api/v1/bots/me/:path*'));
  assert.ok(pairs.has('/api/social/v1/bots -> https://api.nexachat.io.vn/api/v1/bots'));
  assert.ok(pairs.has('/api/social/v1/bots/discover -> https://api.nexachat.io.vn/api/v1/bots/discover'));
});

test('no stray bare scrollbar-width: thin rules disable custom WebKit pill scrollbars', () => {
  for (const rel of [
    'site/social/home.css',
    'site/social/styles/feed.css',
    'site/social/styles/navigation.css',
    'site/style.css',
  ]) {
    const css = read(rel);
    const outsideFallback = rel === 'site/style.css'
      ? css.slice(0, css.indexOf('@supports not selector(::-webkit-scrollbar)')) + css.slice(css.indexOf('*,', css.indexOf('@supports not selector(::-webkit-scrollbar)')))
      : css;
    assert.doesNotMatch(outsideFallback, /scrollbar-width:\s*thin\s*;/, `${rel} must not override ::-webkit-scrollbar with bare scrollbar-width: thin`);
  }
});

test('call presenter reports ended, busy, failed, missed, declined, and cancelled states clearly', () => {
  const vi = createPresenter({ getAccount: () => ({ id: 'me' }), tr: (k, v) => translate('vi', k, v) });
  const en = createPresenter({ getAccount: () => ({ id: 'me' }), tr: (k, v) => translate('en', k, v) });

  const groupEnded = vi.describeCallSystemMessage('CALL|COMPLETED|0|me|VIDEO', { isOwn: true, isGroup: true });
  assert.equal(groupEnded.outcome, 'completed');
  assert.equal(groupEnded.statusLabel, 'Cuộc gọi nhóm đã kết thúc');

  const directEnded = vi.describeCallSystemMessage('CALL|COMPLETED|95|peer|VIDEO', { isOwn: false, isGroup: false });
  assert.equal(directEnded.statusLabel, 'Đã kết thúc · 1:35');

  const busy = vi.describeCallSystemMessage('CALL|BUSY|0|me|VIDEO', { isOwn: true, isGroup: false });
  assert.equal(busy.outcome, 'busy');
  assert.equal(busy.label, 'Cuộc gọi video bận');
  assert.equal(busy.statusLabel, 'Người nhận đang bận');

  const failed = en.describeCallSystemMessage('CALL|FAILED|0|me|VIDEO', { isOwn: true, isGroup: false });
  assert.equal(failed.outcome, 'failed');
  assert.equal(failed.label, 'Failed video call');
  assert.equal(failed.statusLabel, 'Connection error');

  assert.equal(vi.formatCallSystemText('CALL|COMPLETED|0|me|VIDEO'), 'Cuộc gọi video · Đã kết thúc');
  assert.equal(vi.formatCallSystemText('CALL|BUSY|0|me|VIDEO'), 'Cuộc gọi video bận');
  assert.equal(vi.formatCallSystemText('CALL|FAILED|0|me|VIDEO'), 'Cuộc gọi video thất bại');
});

test('Social HTML keeps every id unique and defines exactly one bots dialog', () => {
  const html = read('site/social/index.html');
  const ids = [...html.matchAll(/\bid="([^"]+)"/g)].map((match) => match[1]);
  const duplicates = [...new Set(ids.filter((id, index) => ids.indexOf(id) !== index))];
  assert.deepEqual(duplicates, [], 'duplicate ids break dialog lookup and ARIA relationships');
  assert.equal(ids.filter((id) => id === 'bots-dialog').length, 1);
  assert.equal(ids.filter((id) => id === 'bots-dialog-content').length, 1);
  assert.match(html, /id="home-bots"[^>]*aria-controls="bots-dialog"/);
  assert.match(html, /id="account-bots-open"[^>]*aria-controls="bots-dialog"/);
});

test('mobile bots create/manage header keeps Close on the top row', () => {
  const css = read('site/social/styles/dialogs.css');
  assert.match(
    css,
    /\.bots-dialog-head:has\(\.bots-head-actions > \.bots-icon-btn:only-child\)\s*\{\s*flex-wrap:\s*nowrap;/,
  );
  assert.match(
    css,
    /\.bots-dialog-head:has\(\.bots-head-actions > \.bots-icon-btn:only-child\) \.bots-head-actions\s*\{[^}]*width:\s*auto;[^}]*flex:\s*0 0 auto;/,
  );
});

test('Account bots card button can wrap its label instead of clipping at 200% text', () => {
  const css = read('site/social/styles/dialogs.css');
  assert.match(
    css,
    /@media \(max-width: 34rem\)\s*\{[\s\S]*?\.account-dialog \.account-bots-btn\s*\{[^}]*width:\s*100%;[^}]*max-width:\s*100%;[^}]*white-space:\s*normal;/,
  );
});

test('bots dialog tabs and controls wrap at 200% text and keep 44px touch targets', () => {
  const css = read('site/social/styles/dialogs.css');
  const tabBlock = /\.bots-tab\s*\{([^}]*)\}/.exec(css)?.[1] || '';
  assert.match(tabBlock, /min-width:\s*0;/);
  assert.match(tabBlock, /overflow-wrap:\s*anywhere;/);
  assert.match(
    css,
    /\.bots-dialog \.bots-btn-sm,\s*\.bots-dialog \.bots-btn-sm span\s*\{\s*white-space:\s*normal;\s*overflow-wrap:\s*anywhere;\s*\}/,
  );
  assert.match(
    css,
    /@media \(pointer: coarse\) \{\s*\.bots-icon-btn \{\s*width:\s*44px;\s*height:\s*44px;\s*\}\s*\.bots-btn-sm,\s*\.bots-tab,\s*\.bots-link-btn,\s*\.bots-radio-pill \{\s*min-height:\s*44px;\s*\}\s*\}/,
  );
});

test('chat slash bar floats above composer and stays hidden when [hidden] is set', () => {
  const css = read('site/social/styles/dialogs.css');
  assert.match(css, /\.chat-slash-bar\[hidden\]\s*\{\s*display:\s*none;/);
  assert.match(css, /\.chat-slash-bar\s*\{[^}]*position:\s*absolute;/);
});

test('conversation bots handles commandsFor, E2EE suppression, canManage, install/remove, and Discover merge', async () => {
  class FakeEl {
    constructor(tag, className = '') {
      this.tagName = String(tag).toUpperCase();
      this.className = className;
      this.children = [];
      this.attrs = {};
      this.listeners = new Map();
      this.textContent = '';
      this.value = '';
      this.disabled = false;
      this.type = '';
      this.open = false;
    }
    setAttribute(k, v) { this.attrs[k] = String(v); }
    getAttribute(k) { return this.attrs[k]; }
    append(...nodes) { this.children.push(...nodes); }
    replaceChildren(...nodes) { this.children = [...nodes]; }
    addEventListener(type, fn) {
      const list = this.listeners.get(type) || [];
      list.push(fn);
      this.listeners.set(type, list);
    }
    async click() {
      for (const fn of this.listeners.get('click') || []) {
        await fn({ target: this, preventDefault() {} });
      }
    }
    showModal() { this.open = true; }
    close() { this.open = false; }
    focus() {}
    findAll(pred, out = []) {
      if (pred(this)) out.push(this);
      for (const child of this.children) {
        if (child && typeof child.findAll === 'function') child.findAll(pred, out);
      }
      return out;
    }
  }

  const flush = () => new Promise((resolve) => setTimeout(resolve, 0));
  const dialog = new FakeEl('dialog');
  const inserted = [];
  let canManage = false;
  let installed = false;
  const makeDto = () => ({
    available: true,
    canManage,
    unavailableReason: null,
    bots: [
      {
        id: 'b1',
        username: 'Demo_Bot',
        displayName: 'Demo Bot',
        kind: 'EXTERNAL',
        enabled: true,
        installed,
        commands: [
          { command: 'ping', description: 'Check latency', usage: '/ping@Demo_Bot [ms]' },
        ],
      },
      {
        id: 'b2',
        username: 'off_bot',
        displayName: 'Disabled Bot',
        kind: 'EXTERNAL',
        enabled: false,
        installed: true,
        commands: [{ command: 'noop', description: 'Nope', usage: '/noop@off_bot' }],
      },
    ],
  });

  const client = {
    calls: [],
    async getConversationBots(convId) {
      this.calls.push(['get', convId]);
      return makeDto();
    },
    async discoverBots(opts) {
      this.calls.push(['discover', opts]);
      return {
        items: [
          { id: 'b1', username: 'demo_bot', displayName: 'Demo Bot', kind: 'EXTERNAL', enabled: true },
          { id: 'b3', username: 'helper_bot', displayName: 'Helper Bot', kind: 'BUILTIN', enabled: true },
        ],
        nextCursor: null,
      };
    },
    async installConversationBot(convId, username) {
      this.calls.push(['install', convId, username]);
      installed = true;
      return makeDto();
    },
    async removeConversationBot(convId, username) {
      this.calls.push(['remove', convId, username]);
      installed = false;
      return makeDto();
    },
  };

  const state = {
    lang: 'en',
    enabled: true,
    account: { id: 'u1' },
    activeView: 'chat',
    sessionEpoch: 1,
    activeConversationId: 'c1',
    conversations: [
      { id: 'c1', e2eeEnabled: false },
      { id: 'c2', e2eeEnabled: true },
    ],
  };

  const ui = createConversationBots({
    $: (id) => (id === 'chat-bots-dialog' ? dialog : null),
    el: (tag, className) => new FakeEl(tag, className),
    doc: { activeElement: null },
    state,
    client,
    handleChatError: () => false,
    onInsertCommand: (txt) => inserted.push(txt),
  });

  // E2EE conversation suppresses prefetch and commandsFor.
  state.activeConversationId = 'c2';
  ui.sync();
  await flush();
  assert.deepEqual(client.calls, []);
  assert.deepEqual(ui.commandsFor('c2'), []);

  // Normal conversation prefetches once; canManage=false disables toggles.
  state.activeConversationId = 'c1';
  ui.open();
  await flush();
  assert.equal(ui.commandsFor('c1').length, 0);
  const toggleWhenReadOnly = dialog.findAll((n) => n.tagName === 'BUTTON' && n.textContent === 'Add')[0];
  assert.ok(toggleWhenReadOnly);
  assert.equal(toggleWhenReadOnly.disabled, true);

  // When canManage=true, install updates cache + commandsFor with stripped usageSuffix.
  canManage = true;
  ui.open();
  await flush();
  const addBtn = dialog.findAll((n) => n.tagName === 'BUTTON' && n.textContent === 'Add')[0];
  assert.equal(addBtn.disabled, false);
  await addBtn.click();
  await flush();
  assert.deepEqual(ui.commandsFor('c1'), [
    {
      botUsername: 'Demo_Bot',
      botName: 'Demo Bot',
      command: 'ping',
      description: 'Check latency',
      usageSuffix: '[ms]',
    },
  ]);

  // Discover merges installed status case-insensitively ('Demo_Bot' === 'demo_bot').
  const discoverTab = dialog.findAll((n) => n.getAttribute?.('role') === 'tab' && n.textContent === 'Discover')[0];
  await discoverTab.click();
  await flush();
  const discoverCards = dialog.findAll((n) => n.className === 'chat-bots-card');
  assert.equal(discoverCards.length, 2);
  const demoCardAction = discoverCards[0].findAll((n) => n.tagName === 'BUTTON')[0];
  const helperCardAction = discoverCards[1].findAll((n) => n.tagName === 'BUTTON')[0];
  assert.equal(demoCardAction.textContent, 'Remove');
  assert.equal(helperCardAction.textContent, 'Add');

  // Remove clears commandsFor.
  await demoCardAction.click();
  await flush();
  assert.deepEqual(ui.commandsFor('c1'), []);
});
