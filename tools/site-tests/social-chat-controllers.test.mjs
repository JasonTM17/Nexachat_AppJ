import assert from 'node:assert/strict';
import test from 'node:test';
import { createChatRepository, reconcileInbox } from '../../site/social/chat/data/repository.js';
import { createChatEvents } from '../../site/social/chat/sync/events.js';
import { createReceipts } from '../../site/social/chat/sync/receipts.js';
import { createPageController } from '../../site/social/chat/sync/pages.js';
import { createNotifications } from '../../site/social/chat/ui/notifications.js';
import { createHistory, PAGE_LIMIT } from '../../site/social/chat/sync/history.js';

const noop = () => {};
const session = () => ({
  enabled: true, account: { id: 'me' }, sessionEpoch: 1, activeConversationId: 'a',
  conversations: [{ id: 'a', lastMessage: { seq: 4 }, unreadCount: 1 }],
});

test('repository forwards page cursor and coalesces local groups only until confirmed', async () => {
  const repository = createChatRepository({ listMessages: (id, dto) => ({ id, ...dto }) });
  assert.deepEqual(await repository.page('a', 9), { id: 'a', beforeSeq: 9, limit: PAGE_LIMIT });
  const pending = new Map([['a', { id: 'a', title: 'local' }]]);
  assert.equal(reconcileInbox([], pending)[0].title, 'local');
  const rows = reconcileInbox([null, { id: 'a' }, { id: 'a', title: 'server' }], pending);
  assert.deepEqual(rows, [{ id: 'a', title: 'server' }]);
  assert.equal(pending.size, 0);
  assert.throws(() => reconcileInbox(null, pending), TypeError);
});

test('old read acknowledgement cannot erase a later message or mutate a replacement session', async () => {
  const state = session();
  let paints = 0;
  const receipts = createReceipts({
    state, repository: { markRead: async () => {} }, connection: { sendRead: noop },
    notifyUnreadCount: noop, renderInbox: () => paints++, handleChatError: assert.fail,
  });
  const earlier = receipts.acknowledgeRead('a', 4);
  state.conversations[0].lastMessage.seq = 5;
  await earlier;
  const previousSession = receipts.acknowledgeRead('a', 5);
  state.sessionEpoch++;
  await previousSession;
  assert.equal(state.conversations[0].unreadCount, 1);
  assert.equal(paints, 0);
  await receipts.acknowledgeRead('a', 5);
  assert.equal(state.conversations[0].unreadCount, 0);
  assert.equal(paints, 1);
});

test('read errors reach only the current session', async () => {
  const state = session();
  const errors = [];
  const receipts = createReceipts({
    state, repository: { markRead: async () => { throw new Error('offline'); } },
    connection: { sendRead: noop }, handleChatError: error => errors.push(error.message),
  });
  const old = receipts.acknowledgeRead('a', 4);
  state.sessionEpoch++;
  await old;
  await receipts.acknowledgeRead('a', 4);
  assert.deepEqual(errors, ['offline']);
});

test('duplicate inbox callers share one flight, recover from synchronous failure and reject stale data', async () => {
  const state = session();
  let requests = 0;
  let resolve;
  const pages = createPageController({
    state, history: createHistory(), thread: {}, editor: {}, pendingOpenedConvs: new Map(),
    inbox: { renderInboxStatus: noop, renderInbox: noop }, handleChatError: () => false,
    repository: { list() {
      if (++requests === 1) throw new Error('unavailable');
      return new Promise(done => { resolve = done; });
    } },
  });
  const first = pages.refreshInbox();
  assert.equal(pages.refreshInbox(), first);
  await first;
  assert.equal(state.inboxLoadFailed, true);
  const retry = pages.refreshInbox();
  await Promise.resolve();
  state.sessionEpoch++;
  state.conversations = [];
  resolve([{ id: 'old' }]);
  await retry;
  assert.equal(requests, 2);
  assert.deepEqual(state.conversations, []);
});

test('a stale inbox read cannot revert a per-chat AI exclusion confirmed during the read', async () => {
  const state = session();
  state.aiOptOutRevision = 0;
  state.conversations = [{ id: 'a', lastMessage: { seq: 4 }, unreadCount: 1, aiOptOut: false }];
  let resolve;
  const pages = createPageController({
    state, history: createHistory(), threadLoads: new Map(), pendingOpenedConvs: new Map(),
    failedHistory: new Set(), readReceiptByConv: new Map(), deliveredReceiptByConv: new Map(),
    thread: { renderMessages: noop }, inbox: { renderInboxStatus: noop, renderInbox: noop },
    editor: { applyComposerAvailability: noop, setComposerStatus: noop },
    notifyUnreadCount: noop, renderThreadHeader: noop, handleChatError: () => false,
    repository: { list: () => new Promise(done => { resolve = done; }) },
  });

  const pending = pages.refreshInbox();
  // The Ask bridge's setExclusion does exactly this after a confirmed save.
  state.aiOptOutRevision += 1;
  state.conversations = state.conversations.map(conv => conv.id === 'a'
    ? { ...conv, aiOptOut: true } : conv);
  resolve([{ id: 'a', aiOptOut: false }, { id: 'b', aiOptOut: false }]);
  await pending;

  assert.equal(state.conversations.find(conv => conv.id === 'a').aiOptOut, true);
  assert.equal(state.conversations.find(conv => conv.id === 'b').aiOptOut, false);
});

test('expired typing timer and malformed envelopes leave newer state intact', () => {
  const state = session();
  const timers = [];
  const typingByConv = new Map();
  const events = createChatEvents({
    state, typingByConv, thread: {}, presenter: {}, renderThreadHeader: noop,
    setTimer(fn) { return timers.push(fn); }, clearTimer: noop,
  });
  const typing = displayName => events.handleEnvelope({
    eventType: 'USER_TYPING', conversationId: 'a', payload: { userId: 'other', displayName },
  });
  typing('One');
  typing('Two');
  timers[0]();
  events.handleEnvelope({ eventType: 'CONVERSATION_UPDATED', conversationId: 'a', payload: 'invalid' });
  assert.equal(typingByConv.get('a').name, 'Two');
  timers[1]();
  assert.equal(typingByConv.size, 0);
});

test('delayed announcement never leaks across logout', () => {
  const state = session();
  let frame;
  const els = { newMessageStatus: {} };
  const messages = createNotifications({
    state, els, win: { requestAnimationFrame: fn => { frame = fn; } }, presenter: {}, tr: key => key,
  });
  messages.announceNewMessage('a', { senderId: 'other' });
  state.sessionEpoch++;
  frame();
  assert.equal(els.newMessageStatus.textContent, '');
});
