import test from 'node:test';
import assert from 'node:assert/strict';
import { createDeltaSync } from '../../site/social/chat/sync/deltas.js';

function makeSync({
  client, conversations = [{ id: 'c' }], messagesByConv = new Map(), activeId = null, callbacks = {},
} = {}) {
  const calls = { reactionUpdates: [], refreshed: [], renders: 0, errors: [] };
  const sync = createDeltaSync({
    client,
    messagesByConv,
    getEpoch: () => 1,
    getAccount: () => ({ id: 'me' }),
    getConversations: () => conversations,
    getActiveId: () => activeId,
    canSync: () => true,
    canRead: () => false,
    mergeMessageIntoList: () => ({ inserted: false }),
    applyDeletedMessage: () => ({ resolvedSeq: true }),
    applyReactionUpdate: (cid, update) => { calls.reactionUpdates.push([cid, update]); },
    handleChatError: (error) => { calls.errors.push(error); },
    acknowledgeRead: async () => {},
    notifyUnreadCount: () => {},
    reorderInbox: () => {},
    refreshInbox: async () => {},
    renderMessages: () => { calls.renders += 1; },
    refreshReactions: (cid) => { calls.refreshed.push(cid); },
    ...callbacks,
  });
  return { sync, calls };
}

test('WEB-2: delta sync drains truncated reaction pages by echoing reactionCursor with the same since', async () => {
  const requests = [];
  const pages = [
    {
      serverTime: '2026-12-24T10:00:10Z',
      deltas: [{
        conversationId: 'c',
        newMessages: [{ id: 'm5', seq: 5 }],
        reactionUpdates: [{ messageId: 'm1', reactions: [{ emoji: '👍', count: 1, mine: true }] }],
        hasMore: true,
        reactionCursor: 7,
        reactionsFullRefresh: false,
      }],
    },
    {
      serverTime: '2026-12-24T10:00:11Z',
      deltas: [{
        conversationId: 'c',
        newMessages: [{ id: 'm6', seq: 6 }],
        reactionUpdates: [{ messageId: 'm2', reactions: [{ emoji: '❤️', count: 2, mine: false }] }],
        hasMore: false,
        reactionCursor: null,
        reactionsFullRefresh: false,
      }],
    },
    { serverTime: '2026-12-24T10:00:20Z', deltas: [] },
  ];
  const client = {
    async syncChatDelta(req) {
      requests.push(structuredClone(req));
      return pages.shift();
    },
  };
  const conversations = [{ id: 'c', lastMessage: { seq: 4 } }];
  const { sync, calls } = makeSync({ client, conversations });
  await sync.runDeltaSync();

  assert.equal(requests.length, 2, 'a truncated reaction page schedules exactly one follow-up');
  assert.equal(requests[0].since, undefined);
  assert.deepEqual(requests[0].watermarks, [{ conversationId: 'c', lastSeq: 4 }]);
  assert.equal(requests[1].since, requests[0].since, 'the follow-up keeps the same since');
  assert.deepEqual(requests[1].watermarks, [{ conversationId: 'c', lastSeq: 5, reactionCursor: 7 }],
    'the follow-up echoes reactionCursor and the newest delivered lastSeq');
  assert.deepEqual(calls.reactionUpdates.map(([, update]) => update.messageId), ['m1', 'm2']);
  assert.deepEqual(calls.refreshed, []);
  assert.deepEqual(calls.errors, []);

  await sync.runDeltaSync();
  assert.equal(requests.length, 3);
  assert.equal(requests[2].since, '2026-12-24T10:00:10Z',
    'after draining, the stored watermark is the earliest serverTime across pages');
  assert.deepEqual(requests[2].watermarks, [{ conversationId: 'c', lastSeq: 4 }],
    'a drained cursor is not persisted into later syncs');
});

test('WEB-2: delta sync keeps the earliest serverTime across conversation batches', async () => {
  const conversations = Array.from({ length: 60 }, (_, i) => ({ id: `conv-${i}`, lastMessage: { seq: 1 } }));
  const requests = [];
  const client = {
    async syncChatDelta(req) {
      requests.push(structuredClone(req));
      if (requests.length === 1) return { deltas: [], serverTime: '2026-12-24T10:00:10Z' };
      if (requests.length === 2) {
        // A later batch whose edit page overflowed lowers its server snapshot.
        return { deltas: [{ conversationId: 'conv-55', pinned: true }], serverTime: '2026-12-24T10:00:04Z' };
      }
      return { deltas: [], serverTime: '2026-12-24T10:00:30Z' };
    },
  };
  const { sync, calls } = makeSync({ client, conversations });
  await sync.runDeltaSync();
  assert.deepEqual(requests.map((req) => req.watermarks.length), [50, 10]);
  assert.equal(requests[1].since, requests[0].since, 'batches share the starting watermark time');

  await sync.runDeltaSync();
  assert.deepEqual(requests.slice(2).map((req) => req.since),
    ['2026-12-24T10:00:04Z', '2026-12-24T10:00:04Z'],
    'the stored since is the earliest serverTime across every batch');
  assert.deepEqual(calls.errors, []);
});

test('WEB-2: delta sync honors reactionsFullRefresh by refreshing affected conversations', async () => {
  const requests = [];
  const client = {
    async syncChatDelta(req) {
      requests.push(structuredClone(req));
      return {
        serverTime: '2026-12-24T10:00:10Z',
        deltas: [
          {
            conversationId: 'c1', reactionUpdates: [], reactionsFullRefresh: true,
            hasMore: false, reactionCursor: null,
          },
          {
            conversationId: 'c2',
            reactionUpdates: [{ messageId: 'm1', reactions: [{ emoji: '👍', count: 1, mine: false }] }],
            reactionsFullRefresh: false,
          },
        ],
      };
    },
  };
  const refreshed = [];
  const conversations = [{ id: 'c1' }, { id: 'c2' }];
  const { sync, calls } = makeSync({
    client,
    conversations,
    callbacks: { refreshReactions: (cid) => { refreshed.push(cid); } },
  });
  await sync.runDeltaSync();

  assert.equal(requests.length, 1, 'a full refresh never schedules a reaction page follow-up');
  assert.deepEqual(refreshed, ['c1'], 'the flagged conversation reloads reactions from history');
  assert.deepEqual(calls.reactionUpdates.map(([cid, update]) => [cid, update.messageId]), [['c2', 'm1']]);
  assert.deepEqual(calls.errors, []);
});

test('WEB-2: delta sync bounds reaction follow-ups and keeps the watermark while truncated', async () => {
  const requests = [];
  const client = {
    async syncChatDelta(req) {
      requests.push(structuredClone(req));
      return {
        serverTime: '2026-12-24T10:00:10Z',
        deltas: [{ conversationId: 'c', hasMore: true, reactionCursor: 100 + requests.length, reactionUpdates: [] }],
      };
    },
  };
  const { sync, calls } = makeSync({ client, conversations: [{ id: 'c' }] });
  await sync.runDeltaSync();

  assert.equal(requests.length, 20, 'a server that never stops truncating is bounded to MAX_SYNC_PAGES');
  assert.equal(requests[1].watermarks[0].reactionCursor, 101);
  assert.equal(requests[19].watermarks[0].reactionCursor, 119);
  assert.deepEqual(calls.errors, []);

  await sync.runDeltaSync();
  assert.equal(requests[20].since, undefined, 'an incomplete drain keeps the previous since watermark');
  assert.equal(requests[20].watermarks[0].reactionCursor, undefined, 'partial cursors are not persisted across runs');
});

test('WEB-2: delta sync keeps the watermark when a reaction follow-up page fails', async () => {
  const requests = [];
  let call = 0;
  const client = {
    async syncChatDelta(req) {
      requests.push(structuredClone(req));
      call += 1;
      if (call === 1) {
        return {
          serverTime: '2026-12-24T10:00:10Z',
          deltas: [{ conversationId: 'c', hasMore: true, reactionCursor: 7, reactionUpdates: [] }],
        };
      }
      if (call === 2) throw new Error('network failure');
      return { serverTime: '2026-12-24T10:00:20Z', deltas: [] };
    },
  };
  const { sync, calls } = makeSync({ client });
  await sync.runDeltaSync();
  assert.equal(requests.length, 2);
  assert.equal(calls.errors.length, 1);

  await sync.runDeltaSync();
  assert.equal(requests[2].since, undefined, 'a failed follow-up page must not advance since');
  assert.equal(requests[2].watermarks[0].reactionCursor, undefined);
});
