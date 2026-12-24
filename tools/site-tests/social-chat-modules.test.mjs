import test from 'node:test';
import assert from 'node:assert/strict';
import { mergeMessage } from '../../site/social/chat/domain/messages.js';
import { resolveAttachmentPath } from '../../site/social/chat/domain/attachments.js';
import { createHistory } from '../../site/social/chat/sync/history.js';
import { createPresence } from '../../site/social/chat/sync/presence.js';
import { createConnection } from '../../site/social/chat/sync/connection.js';
import { createDeltaSync } from '../../site/social/chat/sync/deltas.js';
import { createPresenter } from '../../site/social/chat/ui/presenter.js';
import { translate } from '../../site/social/chat/ui/labels.js';
import {
  contactAliasOf, contactLabel, indexContacts, normalizeAlias,
} from '../../site/social/chat/domain/contacts.js';
import { createChatContacts } from '../../site/social/chat/data/contacts.js';
import { buildReceiptDescriptor } from '../../site/social/chat/domain/receipts.js';

const row = (seq) => ({ id: String(seq), seq, content: 'hello', senderId: 'peer' });

test('replayed JSON in a different property order keeps the list and the rendered rows', () => {
  const original = { ...row(1), attachments: [{ id: 'a', mimeType: 'image/png' }] };
  const { items } = mergeMessage([], original);
  const replay = { ...row(1), attachments: [{ mimeType: 'image/png', id: 'a' }] };
  assert.equal(mergeMessage(items, replay).items, items);
  const edit = mergeMessage(items, { id: '1', content: 'changed' });
  assert.notEqual(edit.items, items);
  assert.equal(edit.items[0].content, 'changed');
  assert.equal(items[0].content, 'hello');
  assert.equal(edit.inserted, false);
});

test('server ack replaces optimistic client id once without mutating the draft', () => {
  const draft = { id: 'pending', clientMessageId: 'local', optimistic: true };
  const sent = { ...row(2), clientMessageId: 'local' };
  const result = mergeMessage([draft, row(1)], sent);
  assert.deepEqual(result.items.map(m => m.id), ['1', '2']);
  assert.equal(result.inserted, false);
  assert.equal(result.items[1].optimistic, false);
  assert.equal(draft.optimistic, true);
  assert.equal(mergeMessage(result.items, sent).items, result.items);
});

test('history preserves an older cursor across resume and resets on a real gap', () => {
  const history = createHistory();
  const page = (...ids) => ({ items: ids.map(row), hasMore: true, nextBeforeSeq: ids[0] });
  history.acceptPage('c', page(4, 5));
  history.acceptPage('c', page(2, 3), 4);
  const cached = history.messagesByConv.get('c');
  history.acceptPage('c', page(4, 5));
  assert.equal(history.messagesByConv.get('c'), cached);
  assert.equal(history.nextBeforeSeqByConv.get('c'), 2);
  history.acceptPage('c', page(10, 11));
  assert.deepEqual(history.messagesByConv.get('c').map(m => m.seq), [10, 11]);
  assert.equal(history.nextBeforeSeqByConv.get('c'), 10);
  history.clear();
  assert.equal(history.messagesByConv.size + history.hasOlderByConv.size + history.nextBeforeSeqByConv.size, 0);
});

test('presence has a single heartbeat and a stale callback cannot follow a session change', () => {
  const calls = [];
  let epoch = 1;
  let timer;
  const presence = createPresence({
    client: {
      setActiveConversationPresence: id => calls.push(id),
      clearActiveConversationPresence: opts => calls.push(opts),
    },
    setTimer: (fn, ms) => (timer = { fn, ms }),
    clearTimer: id => { if (timer === id) timer = null; },
    getEpoch: () => epoch, isActive: () => true,
  });
  presence.reportActivePresence('a');
  timer.fn();
  assert.equal(timer.ms, 60000);
  const stale = timer;
  presence.clearActivePresence({ keepalive: true });
  assert.equal(timer, null);
  epoch++;
  stale.fn();
  assert.deepEqual(calls, ['a', { keepalive: true }]);
});

test('HTTP fallback resumes exactly once when returning from a hidden tab without STOMP', () => {
  let active = true;
  const pending = new Set();
  const connection = createConnection({
    doc: {}, win: {}, client: {}, getAccount: () => ({ id: 'u' }), isEnabled: () => true,
    canPoll: () => active, getActiveId: () => null, updateSyncBadge() {},
    stompFactory: () => ({ isConnected: () => false, connect: () => false, disconnect() {} }),
    setTimer: fn => { pending.add(fn); return fn; }, clearTimer: fn => pending.delete(fn),
  });
  connection.ensureStompConnected();
  assert.equal(pending.size, 1);
  active = false;
  connection.stopSyncPoll();
  connection.scheduleSyncPoll();
  assert.equal(pending.size, 0);
  active = true;
  connection.ensureStompConnected();
  connection.ensureStompConnected();
  assert.equal(pending.size, 1);
  connection.disconnectStomp();
  assert.equal(pending.size, 0);
});

test('concurrent foreground requests share a promise and a signed-out result cannot repaint', async () => {
  const gate = Promise.withResolvers();
  let epoch = 0;
  let requests = 0;
  const writes = [];
  const sync = createDeltaSync({
    getEpoch: () => epoch, getActiveId: () => 'c', getAccount: () => ({ id: 'me' }),
    canSync: () => true, getConversations: () => [{ id: 'c' }], messagesByConv: new Map(),
    client: { syncChatDelta() { requests++; return gate.promise; } },
    mergeMessageIntoList: () => writes.push('merge'), renderMessages: () => writes.push('paint'),
    handleChatError: error => { throw error; },
  });
  const first = sync.runDeltaSync();
  assert.equal(sync.runDeltaSync(), first);
  epoch++;
  sync.reset();
  gate.resolve({ deltas: [{ conversationId: 'c', newMessages: [row(2)] }] });
  await first;
  assert.equal(requests, 1);
  assert.deepEqual(writes, []);
});

test('delta sync announces only newly inserted peer messages once', async () => {
  const announced = [];
  const seen = new Set();
  const sync = createDeltaSync({
    getEpoch: () => 1, getActiveId: () => null, getAccount: () => ({ id: 'me' }),
    canSync: () => true, canRead: () => false, getConversations: () => [{ id: 'c' }],
    messagesByConv: new Map(),
    client: {
      syncChatDelta: async () => ({
        serverTime: '2026-12-24T00:00:00Z',
        deltas: [{
          conversationId: 'c',
          newMessages: [
            { ...row(1), senderId: 'peer' },
            { ...row(2), senderId: 'me' },
            { ...row(1), senderId: 'peer' },
          ],
          changes: [{ ...row(3), senderId: 'peer' }],
        }],
      }),
    },
    mergeMessageIntoList: (_cid, msg) => {
      const inserted = !seen.has(msg.id);
      seen.add(msg.id);
      return { inserted };
    },
    renderMessages: () => {}, refreshInbox: async () => {}, acknowledgeRead: async () => {},
    notifyUnreadCount: () => {}, reorderInbox: () => {}, handleChatError: error => { throw error; },
    announceNewMessage: (cid, msg) => announced.push([cid, msg.id]),
  });
  await sync.runDeltaSync();
  assert.deepEqual(announced, [['c', '1']]);
});

test('only authenticated attachment routes and bare UUIDs can be resolved', () => {
  const id = '11111111-1111-4111-8111-111111111111';
  assert.equal(resolveAttachmentPath(id), '/api/social/v1/chat/attachments/' + id);
  assert.equal(resolveAttachmentPath('/api/v1/attachments/' + id + '/content'), resolveAttachmentPath(id));
  for (const path of ['https://example.org/image', '//example.org', 'blob:abc', 'data:text/html,x', '']) {
    assert.equal(resolveAttachmentPath(path), null);
  }
});

test('presenter reads the current account and language without recreating the chat', () => {
  let lang = 'vi';
  let id = 'a';
  const presenter = createPresenter({ getAccount: () => ({ id }), tr: (key, vars) => translate(lang, key, vars) });
  const conv = { type: 'DIRECT', members: [{ userId: 'a', displayName: 'An' }, { userId: 'b', displayName: 'Bình' }] };
  assert.equal(presenter.conversationTitle(conv), 'Bình');
  const call = presenter.formatCallSystemText('CALL|MISSED|0|b|VIDEO');
  lang = 'en';
  id = 'b';
  assert.equal(presenter.conversationTitle(conv), 'An');
  assert.notEqual(presenter.formatCallSystemText('CALL|MISSED|0|b|VIDEO'), call);
});

test('contact directory indexes aliases and resolves owner-facing labels with fallbacks', () => {
  const directory = indexContacts([
    { contactUserId: 'u-1', displayName: 'Ngọc An', aliasName: '  Bé Na  ' },
    { userId: 'u-2', displayName: 'Minh', aliasName: '   ' },
    { userId: 'u-me', displayName: 'Me' },
    null,
  ]);
  assert.equal(normalizeAlias('  x '), 'x');
  assert.equal(contactAliasOf(directory, 'u-1'), 'Bé Na');
  assert.equal(contactAliasOf(directory, 'u-2'), '');
  assert.equal(contactLabel(directory, 'u-1', 'Runtime Name'), 'Bé Na');
  assert.equal(contactLabel(directory, 'u-2', 'Runtime Name'), 'Runtime Name');
  assert.equal(contactLabel(directory, 'u-2', ''), 'Minh');
  assert.equal(contactLabel(directory, 'missing', 'Fallback'), 'Fallback');
  assert.equal(contactLabel(directory, 'missing', ''), '');
  assert.equal(directory.has('u-me'), true);
  assert.equal(directory.has('missing'), false);
});

test('chat contacts controller loads once, saves aliases, and notifies without a full refresh', async () => {
  const state = { enabled: true, account: { id: 'u-me' }, sessionEpoch: 1, contactsById: new Map() };
  const changes = [];
  const calls = [];
  const client = {
    listChatContacts: async () => {
      calls.push('list');
      return [{ contactUserId: 'u-1', displayName: 'Ngọc An', aliasName: 'Na' }];
    },
    updateChatContactAlias: async (id, aliasName) => {
      calls.push(['patch', id, aliasName]);
      if (aliasName === 'boom') throw new Error('offline');
      return { contactUserId: id, displayName: 'Ngọc An', aliasName };
    },
  };
  const contacts = createChatContacts({
    client, state, onChange: options => changes.push(options), onError: () => {},
  });
  await contacts.ensure();
  await contacts.ensure();
  assert.deepEqual(calls, ['list']);
  assert.equal(contacts.aliasFor('u-1', 'Ngọc An'), 'Na');
  assert.equal(contacts.isLoaded(), true);

  const saved = await contacts.saveAlias('u-1', '  Bé Na  ', { skipFriends: true });
  assert.deepEqual(calls.at(-1), ['patch', 'u-1', 'Bé Na']);
  assert.equal(saved.aliasName, 'Bé Na');
  assert.equal(contacts.aliasOf('u-1'), 'Bé Na');
  assert.equal(contacts.aliasFor('u-1', 'Ngọc An'), 'Bé Na');
  assert.deepEqual(changes.at(-1), { skipFriends: true });

  const cleared = await contacts.saveAlias('u-1', '   ');
  assert.deepEqual(calls.at(-1), ['patch', 'u-1', null]);
  assert.equal(cleared.aliasName, '');
  assert.equal(contacts.aliasFor('u-1', 'Ngọc An'), 'Ngọc An');
  assert.deepEqual(changes.at(-1), { skipFriends: false });

  await assert.rejects(() => contacts.saveAlias('u-1', 'boom'), /offline/);
  assert.equal(contacts.aliasFor('u-1', 'Ngọc An'), 'Ngọc An');

  contacts.clear();
  assert.equal(contacts.isLoaded(), false);
  assert.equal(state.contactsById.size, 0);
});

test('presenter applies saved alias to direct titles, avatars and receipt names', () => {
  const directory = indexContacts([
    { contactUserId: 'u-1', displayName: 'Ngọc An', aliasName: 'Bé Na' },
  ]);
  const presenter = createPresenter({
    getAccount: () => ({ id: 'u-me' }),
    tr: (key, vars) => translate('vi', key, vars),
    aliasFor: (userId, fallback) => contactLabel(directory, userId, fallback),
  });
  const direct = {
    type: 'DIRECT',
    members: [
      { userId: 'u-me', displayName: 'Me' },
      { userId: 'u-1', displayName: 'Ngọc An' },
    ],
  };
  assert.equal(presenter.conversationTitle(direct), 'Bé Na');
  assert.equal(presenter.conversationAvatarTarget(direct).displayName, 'Bé Na');
  assert.equal(presenter.displayNameFor('u-1', 'Ngọc An'), 'Bé Na');
  assert.equal(presenter.displayNameFor('u-1', ''), 'Bé Na');
  assert.equal(presenter.displayNameFor('missing', 'Real'), 'Real');

  const descriptor = buildReceiptDescriptor({
    conv: {
      type: 'GROUP',
      members: [
        { userId: 'u-me', displayName: 'Me', lastReadSeq: 9 },
        { userId: 'u-1', displayName: 'Ngọc An', lastReadSeq: 9 },
      ],
    },
    accountId: 'u-me', msgSeq: 1, memberFallback: 'Thành viên',
    nameFor: presenter.displayNameFor,
  });
  assert.deepEqual(descriptor, { key: 'receiptSeenNames', vars: { names: 'Bé Na' } });
});

test('presenter describes direct and group call cards with direction, outcome, and duration', () => {
  const presenter = createPresenter({
    getAccount: () => ({ id: 'me' }),
    tr: (key, vars) => translate('vi', key, vars),
  });
  const outgoing = presenter.describeCallSystemMessage('CALL|COMPLETED|125|me', { isOwn: true, isGroup: false });
  assert.equal(outgoing.outcome, 'completed');
  assert.equal(outgoing.direction, 'outgoing');
  assert.equal(outgoing.durationLabel, '2:05');
  assert.equal(outgoing.label, 'Cuộc gọi thoại đi');

  const groupVideo = presenter.describeCallSystemMessage('CALL|COMPLETED|0|me|VIDEO', { isOwn: true, isGroup: true });
  assert.equal(groupVideo.outcome, 'completed');
  assert.equal(groupVideo.direction, 'group');
  assert.equal(groupVideo.isVideo, true);
  assert.equal(groupVideo.durationLabel, '');
  assert.equal(groupVideo.label, 'Cuộc gọi video nhóm');

  const missed = presenter.describeCallSystemMessage('CALL|MISSED|0|peer|VIDEO', { isOwn: false, isGroup: false });
  assert.equal(missed.outcome, 'missed');
  assert.equal(missed.isVideo, true);
  assert.equal(missed.label, 'Cuộc gọi video nhỡ');
});
