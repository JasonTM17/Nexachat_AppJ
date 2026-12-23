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
