import test from 'node:test';
import assert from 'node:assert/strict';
import { createGroupPhotos } from '../../site/social/chat/people/group-photos.js';

function setup() {
  const state = {
    sessionEpoch: 1, enabled: true, account: { id: 'me' }, activeConversationId: 'g',
    conversations: [{ id: 'g', type: 'GROUP' }],
  };
  const written = [];
  const calls = [];
  const handle = {
    getFileHandle: async name => ({
      createWritable: async () => ({
        write: async blob => written.push([name, blob.type]),
        close: async () => calls.push('closed'),
        abort: async () => calls.push('aborted'),
      }),
    }),
  };
  const client = {
    request: async path => { calls.push(path); return { savePhotos: 'ALWAYS' }; },
    fetchChatAttachmentBlob: async id => { calls.push(id); return { type: 'image/png', size: 8 }; },
  };
  const win = { showDirectoryPicker: async () => handle, crypto: { randomUUID: () => 'example' } };
  const photos = createGroupPhotos({ win, state, client, onError: assert.fail });
  const msg = {
    conversationId: 'g', type: 'IMAGE', senderId: 'other', createdAt: new Date(Date.now() + 1000).toISOString(),
    attachments: [{ id: 'image', mimeType: 'image/png', sizeBytes: 8, originalName: '../unsafe.js' }],
  };
  const allow = () => photos.choose('g', 'ALWAYS', async () => ({ savePhotos: 'ALWAYS' }));
  return { state, client, calls, written, photos, msg, allow };
}

test('automatic photo saves are limited to a granted group and new, unprotected incoming images', async () => {
  const { state, calls, written, photos, msg, allow } = setup();
  await photos.incoming('g', msg);
  await allow();
  for (const update of [
    { senderId: 'me' }, { conversationId: 'other' }, { type: 'FILE' }, { deletedAt: 'now' },
    { encrypted: true }, { encryption: 'e2ee' }, { e2eeEnvelopes: [{}] }, { expiresAt: 'later' },
    { viewOnce: true }, { disappearingSeconds: 3600 }, { createdAt: '2020-01-01T00:00:00Z' },
    { attachments: [{ ...msg.attachments[0], mimeType: 'image/svg+xml' }] },
    { attachments: [{ ...msg.attachments[0], viewOnce: true }] },
    { attachments: [{ ...msg.attachments[0], sizeBytes: 100000000 }] },
  ]) await photos.incoming('g', { ...msg, ...update });
  state.conversations[0].disappearingSeconds = 3600;
  await photos.incoming('g', msg);
  state.conversations[0].disappearingSeconds = 0;
  assert.deepEqual(calls, []);
  await photos.incoming('g', msg);
  assert.deepEqual(calls, ['/chat/conversations/g/group-info', 'image', 'closed']);
  assert.deepEqual(written, [['NexaChat-example.png', 'image/png']]);
  await photos.choose('g', 'NEVER', async () => ({ savePhotos: 'NEVER' }));
  await photos.incoming('g', msg);
  assert.equal(written.length, 1);
});

test('logout while downloading an attachment invalidates the pending directory write', async () => {
  const { client, photos, allow, written, msg } = setup();
  await allow();
  client.fetchChatAttachmentBlob = async () => {
    photos.clear();
    return { type: 'image/png', size: 8 };
  };
  await photos.incoming('g', msg);
  assert.equal(written.length, 0);
  assert.equal(photos.has('g'), false);
});

test('saving is revoked before download when another device changes the preference', async () => {
  const { client, photos, allow, calls, msg } = setup();
  await allow();
  client.request = async () => ({ savePhotos: 'NEVER' });
  await photos.incoming('g', msg);
  assert.equal(photos.has('g'), false);
  assert.deepEqual(calls, []);
});
