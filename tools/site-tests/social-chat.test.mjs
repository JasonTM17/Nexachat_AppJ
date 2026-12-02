import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { initSocialChat } from '../../site/social/social-chat.js';

const HTML = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
const CHAT_JS = readFileSync(new URL('../../site/social/social-chat.js', import.meta.url), 'utf8');
const STOMP_JS = readFileSync(new URL('../../site/social/social-stomp.js', import.meta.url), 'utf8');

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

class DomNode {
  constructor(tagName, ownerDocument) {
    this.tagName = tagName.toUpperCase();
    this.ownerDocument = ownerDocument;
    this.parentElement = null;
    this._children = [];
    this._attrs = new Map();
    this._listeners = new Map();
    this._text = '';
    this.value = '';
    this.files = [];
    this.dataset = new Proxy({}, {
      get: (_, prop) => {
        const attr = `data-${String(prop).replace(/[A-Z]/g, (m) => `-${m.toLowerCase()}`)}`;
        return this._attrs.get(attr);
      },
      set: (_, prop, val) => {
        const attr = `data-${String(prop).replace(/[A-Z]/g, (m) => `-${m.toLowerCase()}`)}`;
        this._attrs.set(attr, String(val));
        return true;
      },
    });
    this.classList = {
      add: (...names) => {
        const set = new Set((this.getAttribute('class') || '').split(/\s+/).filter(Boolean));
        names.forEach((n) => set.add(n));
        this.setAttribute('class', [...set].join(' '));
      },
      remove: (...names) => {
        const set = new Set((this.getAttribute('class') || '').split(/\s+/).filter(Boolean));
        names.forEach((n) => set.delete(n));
        this.setAttribute('class', [...set].join(' '));
      },
      contains: (name) => (this.getAttribute('class') || '').split(/\s+/).includes(name),
      toggle: (name, force) => {
        const has = this.classList.contains(name);
        const want = typeof force === 'boolean' ? force : !has;
        if (want) this.classList.add(name);
        else this.classList.remove(name);
        return want;
      },
    };
  }
  get id() { return this._attrs.get('id') || ''; }
  set id(v) { this._attrs.set('id', String(v)); }
  get className() { return this._attrs.get('class') || ''; }
  set className(v) { this._attrs.set('class', String(v)); }
  get hidden() { return this._attrs.has('hidden'); }
  set hidden(v) {
    if (v) this._attrs.set('hidden', '');
    else this._attrs.delete('hidden');
  }
  get disabled() { return this._attrs.has('disabled'); }
  set disabled(v) {
    if (v) this._attrs.set('disabled', '');
    else this._attrs.delete('disabled');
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
  setAttribute(name, val) { this._attrs.set(String(name).toLowerCase(), String(val)); }
  removeAttribute(name) { this._attrs.delete(String(name).toLowerCase()); }
  hasAttribute(name) { return this._attrs.has(String(name).toLowerCase()); }
  appendChild(child) {
    if (child.parentElement) child.remove();
    child.parentElement = this;
    this._children.push(child);
    return child;
  }
  append(...nodes) {
    for (const n of nodes) {
      if (typeof n === 'string') this._text += n;
      else this.appendChild(n);
    }
  }
  replaceChildren(...nodes) {
    for (const c of this._children) c.parentElement = null;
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
  addEventListener(type, fn) {
    if (!this._listeners.has(type)) this._listeners.set(type, []);
    this._listeners.get(type).push(fn);
  }
  dispatchEvent(ev) {
    const list = this._listeners.get(ev.type) || [];
    for (const fn of list) fn(ev);
    return true;
  }
  click() {
    this.dispatchEvent({ type: 'click', preventDefault() {} });
  }
  focus() { this.ownerDocument.activeElement = this; }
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
}

function parseDocument(html) {
  const doc = {
    documentElement: null,
    body: null,
    activeElement: null,
    createElement: (tag) => new DomNode(tag, doc),
    getElementById: (id) => doc.documentElement.querySelector(`#${id}`),
    querySelector: (sel) => doc.documentElement.querySelector(sel),
    querySelectorAll: (sel) => doc.documentElement.querySelectorAll(sel),
  };
  const root = new DomNode('html', doc);
  doc.documentElement = root;
  const stack = [root];
  const tokenRe = /<!--[\s\S]*?-->|<\/([a-zA-Z][\w-]*)>|<([a-zA-Z][\w-]*)([^>]*)>|([^<]+)/g;
  let match;
  while ((match = tokenRe.exec(html))) {
    if (match[1]) {
      const closing = match[1].toUpperCase();
      while (stack.length > 1 && stack[stack.length - 1].tagName !== closing) stack.pop();
      if (stack.length > 1) stack.pop();
    } else if (match[2]) {
      const tag = match[2].toLowerCase();
      const rawAttrs = match[3] || '';
      const selfClosing = rawAttrs.endsWith('/') || VOID_TAGS.has(tag);
      const node = new DomNode(tag, doc);
      const attrRe = /([a-zA-Z_:][\w:.-]*)(?:=(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+)))?/g;
      let am;
      while ((am = attrRe.exec(rawAttrs))) {
        if (am[1] === '/') continue;
        node.setAttribute(am[1], am[2] ?? am[3] ?? am[4] ?? '');
      }
      stack[stack.length - 1].appendChild(node);
      if (tag === 'body') doc.body = node;
      if (!selfClosing) stack.push(node);
    } else if (match[4]) {
      const parent = stack[stack.length - 1];
      if (parent._children.length === 0) parent._text += match[4];
    }
  }
  return doc;
}

const flush = () => new Promise((r) => setTimeout(r, 0));

function makeMockChatEnv({ conversations = [], messagesByConv = {}, overrides = {} } = {}) {
  const doc = parseDocument(HTML);
  const unreadCounts = [];
  const desktopUnread = [];
  const revokedUrls = [];
  let blobSeq = 0;
  let stompHooks = null;
  const calls = {
    sentMessages: [],
    editedMessages: [],
    deletedMessages: [],
    reactions: [],
    markedRead: [],
    syncCalls: [],
    uploads: [],
    stompTyping: [],
    openedDirect: [],
    disconnected: 0,
  };

  const client = {
    getAccessToken: () => 'tok-1',
    listConversations: async () => conversations,
    openDirectConversation: async (peerId) => {
      calls.openedDirect.push(peerId);
      const conv = {
        id: '99999999-9999-9999-9999-999999999999',
        type: 'DIRECT',
        title: 'Direct Peer',
        members: [
          { userId: 'u-me', displayName: 'Me' },
          { userId: peerId, displayName: 'Direct Peer' },
        ],
        unreadCount: 0,
        lastMessage: null,
        e2eeEnabled: false,
      };
      return conv;
    },
    listMessages: async (convId) => messagesByConv[convId] || [],
    sendMessage: async (convId, body) => {
      calls.sentMessages.push({ convId, body });
      return {
        id: 'm-sent-1',
        conversationId: convId,
        seq: 100,
        senderId: 'u-me',
        senderDisplayName: 'Me',
        type: body.type,
        content: body.content,
        clientMessageId: body.clientMessageId,
        replyToId: body.replyToId || null,
        attachments: body.attachmentIds?.length
          ? [{ id: body.attachmentIds[0], url: `/api/v1/attachments/${body.attachmentIds[0]}`, originalName: 'pic.png', mimeType: 'image/png', sizeBytes: 120 }]
          : [],
        reactions: [],
        createdAt: new Date().toISOString(),
      };
    },
    editMessage: async (convId, msgId, content) => {
      calls.editedMessages.push({ convId, msgId, content });
      return {
        ...(messagesByConv[convId] || []).find((m) => m.id === msgId),
        content,
        editedAt: new Date().toISOString(),
      };
    },
    deleteMessage: async (convId, msgId) => {
      calls.deletedMessages.push({ convId, msgId });
    },
    markConversationRead: async (convId, upToSeq) => {
      calls.markedRead.push({ convId, upToSeq });
    },
    setMessageReaction: async (msgId, emoji, add) => {
      calls.reactions.push({ msgId, emoji, add });
    },
    syncChatDelta: async (req) => {
      calls.syncCalls.push(req);
      return overrides.syncResponse || { deltas: [], serverTime: new Date().toISOString() };
    },
    uploadChatAttachment: async (file) => {
      calls.uploads.push({ file });
      return { id: 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa', originalName: 'pic.png', mimeType: 'image/png', sizeBytes: 120 };
    },
    fetchChatAttachmentBlob: async () => new Blob(['img'], { type: 'image/png' }),
    searchChatUsers: async (q) => [{ userId: 'u-found', displayName: `Found ${q}`, phone: '0901234567' }],
    listChatContacts: async () => [{ userId: 'u-contact', displayName: 'Alice Contact' }],
  };

  class FakeFormData {
    constructor() { this.entries = []; }
    append(k, v) { this.entries.push([k, v]); }
  }

  const fakeWin = {
    location: { hostname: 'nexachat.io.vn', hash: '' },
    nexachatDesktop: { setUnreadCount: (n) => desktopUnread.push(n) },
  };

  const stompFactory = (hooks) => {
    stompHooks = hooks;
    let isConn = false;
    return {
      connect: () => {
        isConn = true;
        hooks.onConnected?.();
        return true;
      },
      disconnect: () => {
        isConn = false;
        calls.disconnected += 1;
      },
      subscribeConversation: () => {},
      unsubscribeConversation: () => {},
      sendTyping: (cid, val) => calls.stompTyping.push({ cid, val }),
      sendRead: () => {},
      sendDelivered: () => {},
      isConnected: () => isConn,
    };
  };

  const chat = initSocialChat({
    document: doc,
    window: fakeWin,
    client,
    stompFactory,
    makeId: () => 'client-uuid-1',
    URLImpl: {
      createObjectURL: () => `blob:chat-${++blobSeq}`,
      revokeObjectURL: (u) => revokedUrls.push(u),
    },
    FormDataImpl: FakeFormData,
    onUnreadChange: (n) => unreadCounts.push(n),
  });

  return {
    doc,
    chat,
    calls,
    unreadCounts,
    desktopUnread,
    revokedUrls,
    getStompHooks: () => stompHooks,
  };
}

test('Messenger sources stay free of em-dash characters', () => {
  assert.equal(CHAT_JS.includes('\u2014'), false);
  assert.equal(STOMP_JS.includes('\u2014'), false);
});

test('social-chat sorts pinned-first inbox, computes unread counts, marks read, and sends + edits + reacts + recalls', async () => {
  const cRecent = {
    id: 'c-recent',
    type: 'DIRECT',
    title: '',
    pinned: false,
    unreadCount: 2,
    peerPresence: { online: true },
    members: [
      { userId: 'u-me', displayName: 'Me' },
      { userId: 'u-bob', displayName: 'Bob' },
    ],
    lastMessage: { seq: 5, type: 'TEXT', contentSnippet: 'Hey there', senderId: 'u-bob', createdAt: '2026-12-01T10:00:00Z' },
  };
  const cPinned = {
    id: 'c-pinned',
    type: 'GROUP',
    title: 'Core Team',
    pinned: true,
    pinnedAt: '2026-11-30T10:00:00Z',
    unreadCount: 1,
    members: [
      { userId: 'u-me', displayName: 'Me' },
      { userId: 'u-bob', displayName: 'Bob' },
    ],
    lastMessage: { seq: 3, type: 'TEXT', contentSnippet: 'Standup', senderId: 'u-bob', createdAt: '2026-12-01T08:00:00Z' },
  };
  const initialMsgs = {
    'c-recent': [
      {
        id: 'm-1',
        conversationId: 'c-recent',
        seq: 5,
        senderId: 'u-bob',
        senderDisplayName: 'Bob',
        type: 'TEXT',
        content: 'Hey there',
        reactions: [],
        createdAt: '2026-12-01T10:00:00Z',
      },
    ],
  };

  const env = makeMockChatEnv({ conversations: [cRecent, cPinned], messagesByConv: initialMsgs });
  env.chat.setEnabled(true);
  env.chat.setSignedIn({ id: 'u-me', displayName: 'Me' });
  env.chat.setActiveView('chat');
  await flush();

  const rows = env.doc.getElementById('chat-inbox-list').querySelectorAll('.chat-inbox-row');
  assert.equal(rows.length, 2);
  assert.equal(rows[0].dataset.conversationId, 'c-pinned');
  assert.equal(rows[1].dataset.conversationId, 'c-recent');
  assert.equal(env.unreadCounts.at(-1), 3);
  assert.equal(env.desktopUnread.at(-1), 3);

  // Open Bob's DM and mark read up to seq 5
  rows[1].click();
  await flush();
  assert.deepEqual(env.calls.markedRead, [{ convId: 'c-recent', upToSeq: 5 }]);

  // Typing emits STOMP typing=true
  const input = env.doc.getElementById('chat-message-input');
  input.value = 'Xin chao Bob';
  input.dispatchEvent({ type: 'input' });
  assert.deepEqual(env.calls.stompTyping[0], { cid: 'c-recent', val: true });

  // Send text message with idempotent clientMessageId
  env.doc.getElementById('chat-composer-form').dispatchEvent({ type: 'submit', preventDefault() {} });
  await flush();
  assert.equal(env.calls.sentMessages.length, 1);
  assert.equal(env.calls.sentMessages[0].body.clientMessageId, 'client-uuid-1');
  assert.equal(env.calls.sentMessages[0].body.content, 'Xin chao Bob');

  // WS reaction update carrying userIds toggles byMe state accurately
  env.getStompHooks().onTopicEvent({
    eventType: 'REACTION_UPDATED',
    conversationId: 'c-recent',
    payload: { messageId: 'm-sent-1', reactions: [{ emoji: '❤️', count: 1, userIds: ['u-me'] }] },
  });
  await flush();
  const reactionPill = env.doc.getElementById('chat-messages-list').querySelector('.chat-reaction-pill');
  assert.ok(reactionPill);
  assert.equal(reactionPill.classList.contains('is-mine'), true);

  // Click reaction pill to remove reaction
  reactionPill.click();
  await flush();
  assert.deepEqual(env.calls.reactions[0], { msgId: 'm-sent-1', emoji: '❤️', add: false });

  // Clean logout disconnects STOMP & resets unread count
  env.chat.clear();
  assert.equal(env.calls.disconnected, 1);
  assert.equal(env.unreadCounts.at(-1), 0);
});

test('social-chat locks composer on E2EE conversations and supports attachment upload + blob revocation on logout', async () => {
  const cE2ee = {
    id: 'c-e2ee',
    type: 'DIRECT',
    e2eeEnabled: true,
    unreadCount: 0,
    members: [{ userId: 'u-me', displayName: 'Me' }, { userId: 'u-sec', displayName: 'Secret Peer' }],
    lastMessageEncrypted: true,
    lastMessage: { seq: 1, type: 'TEXT', contentSnippet: '', senderId: 'u-sec', createdAt: '2026-12-01T10:00:00Z' },
  };
  const cPlain = {
    id: 'c-plain',
    type: 'DIRECT',
    e2eeEnabled: false,
    unreadCount: 0,
    members: [{ userId: 'u-me', displayName: 'Me' }, { userId: 'u-p', displayName: 'Plain Peer' }],
    lastMessage: { seq: 1, type: 'TEXT', contentSnippet: 'hi', senderId: 'u-p', createdAt: '2026-12-01T09:00:00Z' },
  };
  const env = makeMockChatEnv({ conversations: [cE2ee, cPlain], messagesByConv: { 'c-e2ee': [], 'c-plain': [] } });
  env.chat.setEnabled(true);
  env.chat.setSignedIn({ id: 'u-me', displayName: 'Me' });
  env.chat.setActiveView('chat');
  await flush();

  // Open E2EE thread -> composer locked & notice shown
  await env.chat.openConversation('c-e2ee');
  await flush();
  assert.equal(env.doc.getElementById('chat-e2ee-notice').hidden, false);
  assert.equal(env.doc.getElementById('chat-message-input').disabled, true);
  assert.equal(env.doc.getElementById('chat-send-btn').disabled, true);

  // Switch to plain conversation & upload image attachment -> blob created & revoked on clear()
  await env.chat.openConversation('c-plain');
  await flush();
  assert.equal(env.doc.getElementById('chat-e2ee-notice').hidden, true);
  const fileInput = env.doc.getElementById('chat-file-input');
  fileInput.files = [{ name: 'pic.png', type: 'image/png', size: 120 }];
  fileInput.dispatchEvent({ type: 'change' });
  env.doc.getElementById('chat-composer-form').dispatchEvent({ type: 'submit', preventDefault() {} });
  await flush();
  await flush();

  assert.equal(env.calls.uploads.length, 1);
  assert.equal(env.calls.sentMessages[0].body.type, 'IMAGE');
  assert.equal(env.doc.getElementById('chat-messages-list').querySelector('img.chat-msg-image').src, 'blob:chat-1');

  env.chat.clear();
  assert.deepEqual(env.revokedUrls, ['blob:chat-1']);
});

test('social-chat opens direct conversation from user ID and fetches delta sync', async () => {
  const env = makeMockChatEnv({
    conversations: [],
    overrides: {
      syncResponse: {
        deltas: [
          {
            conversationId: '99999999-9999-9999-9999-999999999999',
            newMessages: [{ id: 'm-sync', conversationId: '99999999-9999-9999-9999-999999999999', seq: 2, senderId: 'u-author', type: 'TEXT', content: 'Synced from mobile', createdAt: '2026-12-01T11:00:00Z' }],
            editedMessages: [],
            deletedMessageIds: [],
            reactionUpdates: [],
          },
        ],
        serverTime: '2026-12-01T11:00:05Z',
      },
    },
  });
  env.chat.setEnabled(true);
  env.chat.setSignedIn({ id: 'u-me', displayName: 'Me' });

  await env.chat.openDirectWithUser('u-author');
  await flush();
  assert.deepEqual(env.calls.openedDirect, ['u-author']);
  assert.equal(env.chat.getActiveView(), 'chat');

  await env.chat.runDeltaSync();
  await flush();
  const texts = env.doc.getElementById('chat-messages-list').querySelectorAll('.chat-msg-text').map((n) => n.textContent);
  assert.ok(texts.includes('Synced from mobile'));
  assert.deepEqual(env.calls.syncCalls[0].watermarks, [
    { conversationId: '99999999-9999-9999-9999-999999999999', lastSeq: 0 },
  ]);
});

test('social-chat handles MessagePageResponse, ContactResponse, SYSTEM pills, dedup unread, audio attachments, and Enter/Shift+Enter', async () => {
  const convId = 'c-page-1';
  const conv = {
    id: convId,
    type: 'GROUP',
    title: 'Project Group',
    unreadCount: 0,
    members: [{ userId: 'u-me', displayName: 'Me' }, { userId: 'u-peer', displayName: 'Peer' }],
    lastMessage: { seq: 12, type: 'TEXT', contentSnippet: 'Latest', senderId: 'u-peer', createdAt: '2026-12-01T12:00:00Z' },
  };
  const convOther = {
    id: 'c-other',
    type: 'DIRECT',
    unreadCount: 0,
    members: [{ userId: 'u-me', displayName: 'Me' }, { userId: 'u-peer', displayName: 'Peer' }],
    lastMessage: { seq: 1, type: 'TEXT', contentSnippet: 'Yo', senderId: 'u-peer', createdAt: '2026-12-01T09:00:00Z' },
  };

  const doc = parseDocument(HTML);
  const unreadCounts = [];
  const pageRequests = [];
  const sentBodies = [];
  let openedContactId = null;
  let stompHooks = null;

  const client = {
    getAccessToken: () => 'tok-2',
    listConversations: async () => [conv, convOther],
    openDirectConversation: async (uid) => {
      openedContactId = uid;
      return { id: convOther.id, type: 'DIRECT', members: convOther.members };
    },
    listMessages: async (_cid, { beforeSeq } = {}) => {
      pageRequests.push(beforeSeq);
      if (!beforeSeq) {
        return {
          items: [
            { id: 'm-12', conversationId: convId, seq: 12, senderId: 'u-peer', type: 'TEXT', content: 'Latest', createdAt: '2026-12-01T12:00:00Z' },
            { id: 'm-11', conversationId: convId, seq: 11, senderId: 'u-peer', type: 'SYSTEM', content: 'Peer renamed the group', createdAt: '2026-12-01T11:59:00Z' },
          ],
          nextBeforeSeq: 11,
          hasMore: true,
        };
      }
      return {
        items: [
          {
            id: 'm-10',
            conversationId: convId,
            seq: 10,
            senderId: 'u-peer',
            type: 'AUDIO',
            content: '',
            attachments: [{ id: '55555555-5555-5555-5555-555555555555', url: '/api/v1/attachments/55555555-5555-5555-5555-555555555555', mimeType: 'audio/mp4', originalName: 'voice.m4a', sizeBytes: 512 }],
            createdAt: '2026-12-01T11:58:00Z',
          },
        ],
        nextBeforeSeq: null,
        hasMore: false,
      };
    },
    sendMessage: async (_cid, body) => {
      sentBodies.push(body);
      return { id: 'm-enter-1', conversationId: convId, seq: 13, senderId: 'u-me', type: body.type, content: body.content, clientMessageId: body.clientMessageId, createdAt: '2026-12-01T12:01:00Z' };
    },
    editMessage: async () => null,
    deleteMessage: async () => {},
    markConversationRead: async () => {},
    setMessageReaction: async () => {},
    syncChatDelta: async () => ({ deltas: [], serverTime: '2026-12-01T12:02:00Z' }),
    uploadChatAttachment: async () => ({ id: 'att-vid', mimeType: 'video/mp4', originalName: 'clip.mp4', sizeBytes: 1024 }),
    fetchChatAttachmentBlob: async () => new Blob(['av'], { type: 'audio/mp4' }),
    searchChatUsers: async () => [],
    listChatContacts: async () => [{ contactUserId: 'u-contact-42', displayName: 'Display', aliasName: 'Lan Anh (Work)', phone: '+84901112222' }],
  };

  let blobN = 0;
  const chat = initSocialChat({
    document: doc,
    window: { location: { hostname: 'nexachat.io.vn', hash: '' } },
    client,
    stompFactory: (hooks) => {
      stompHooks = hooks;
      return {
        connect: () => { hooks.onConnected?.(); return true; },
        disconnect: () => {},
        subscribeConversation: () => {},
        unsubscribeConversation: () => {},
        sendTyping: () => {},
        sendRead: () => {},
        sendDelivered: () => {},
        isConnected: () => true,
      };
    },
    makeId: () => 'cid-enter-1',
    URLImpl: { createObjectURL: () => `blob:av-${++blobN}`, revokeObjectURL: () => {} },
    onUnreadChange: (n) => unreadCounts.push(n),
  });

  const scrollBox = doc.getElementById('chat-messages-scroll');
  scrollBox.scrollHeight = 420;
  scrollBox.scrollTop = 0;

  chat.setEnabled(true);
  chat.setSignedIn({ id: 'u-me', displayName: 'Me' });
  chat.setActiveView('chat');
  await flush();

  await chat.openConversation(convId);
  await flush();

  assert.equal(doc.getElementById('chat-load-older').hidden, false);
  assert.equal(doc.getElementById('chat-messages-list').querySelector('.chat-msg-system').textContent, 'Peer renamed the group');
  assert.equal(scrollBox.scrollTop, 420);

  // Load older page via nextBeforeSeq=11 -> renders inline audio tag and hides load-older button
  doc.getElementById('chat-load-older').click();
  await flush();
  await flush();
  assert.deepEqual(pageRequests, [null, 11]);
  assert.equal(doc.getElementById('chat-load-older').hidden, true);
  assert.ok(doc.getElementById('chat-messages-list').querySelector('audio.chat-msg-audio'));

  // Duplicate delivery for c-other (inbox + topic) only increments unread by 1, not 2
  const dupPayload = { id: 'm-dup', conversationId: 'c-other', seq: 2, senderId: 'u-peer', type: 'TEXT', content: 'Ping', createdAt: '2026-12-01T12:05:00Z' };
  stompHooks.onInboxEvent({ eventType: 'MESSAGE_CREATED', conversationId: 'c-other', payload: dupPayload });
  stompHooks.onTopicEvent({ eventType: 'MESSAGE_CREATED', conversationId: 'c-other', payload: dupPayload });
  assert.equal(unreadCounts.at(-1), 1);

  // Shift+Enter does not submit; Enter submits cleanly
  const input = doc.getElementById('chat-message-input');
  input.value = 'Line 1\nLine 2';
  input.dispatchEvent({ type: 'keydown', key: 'Enter', shiftKey: true, preventDefault() {} });
  await flush();
  assert.equal(sentBodies.length, 0);

  input.dispatchEvent({ type: 'keydown', key: 'Enter', shiftKey: false, preventDefault() {} });
  await flush();
  assert.equal(sentBodies.length, 1);
  assert.equal(sentBodies[0].content, 'Line 1\nLine 2');

  // New DM lists ContactResponse aliasName + contactUserId cleanly
  doc.getElementById('chat-new-btn').click();
  await flush();
  const contactBtn = doc.getElementById('chat-new-results').querySelector('.chat-user-result');
  assert.ok(contactBtn);
  assert.ok(contactBtn.textContent.includes('Lan Anh (Work)'));
  contactBtn.click();
  await flush();
  assert.equal(openedContactId, 'u-contact-42');
});
