import test from 'node:test';
import assert from 'node:assert/strict';
import { createSocialClient } from '../../site/social/social-client.js';
import { conversationPreferences, canEditAvatar } from '../../site/social/chat/data/preferences.js';

function setup() {
  const data = new Map();
  const storage = { getItem: k => data.get(k), setItem: (k, v) => data.set(k, v), removeItem: k => data.delete(k) };
  return { data, storage };
}

test('removing a conversation is scoped to the browser, account and last received sequence', () => {
  const { storage, data } = setup();
  const a = conversationPreferences(storage, () => 'alice');
  const b = conversationPreferences(storage, () => 'bob');
  const conv = { id: 'c', lastMessage: { seq: 11, content: 'private message' } };
  assert.equal(a.remove(conv), true);
  assert.equal(b.hidden(conv), false);
  assert.equal(conversationPreferences(storage, () => 'alice').hidden(conv), true);
  assert.equal(a.hidden({ id: 'd' }), false);
  assert.equal(a.hidden({ id: 'c', lastMessage: { seq: 10 } }), true);
  assert.equal(a.hidden({ id: 'c', lastMessage: { seq: 12 } }), false);
  assert.equal(a.hidden(conv), false);
  assert.doesNotMatch(JSON.stringify([...data]), /private message/);
});

test('an empty chat can be removed and opened intentionally', () => {
  const prefs = conversationPreferences(setup().storage, () => 'a');
  prefs.remove({ id: 'c' });
  assert.equal(prefs.hidden({ id: 'c' }), true);
  prefs.restore('c');
  assert.equal(prefs.hidden({ id: 'c' }), false);
});

test('only known colors apply, scoped to one user and conversation', () => {
  const { storage } = setup();
  let user = 'one';
  const prefs = conversationPreferences(storage, () => user);
  assert.equal(prefs.setColor('c', 'teal'), true);
  assert.equal(prefs.color('other'), '');
  assert.equal(prefs.setColor('c', 'invalid'), false);
  assert.equal(prefs.color('c'), 'teal');
  user = 'two';
  assert.equal(prefs.color('c'), '');
  user = 'one';
  assert.equal(prefs.setColor('c', ''), true);
  assert.equal(prefs.color('c'), '');
  const blocked = conversationPreferences({ setItem() { throw Error(); } }, () => 'a');
  assert.equal(blocked.remove({ id: 'c' }), false);
});

test('only the signed-in group admin can update a shared avatar', () => {
  const members = [{ userId: 'one', role: 'ADMIN' }, { userId: 'two', role: 'MEMBER' }];
  assert.equal(canEditAvatar({ type: 'GROUP', members }, 'one'), true);
  assert.equal(canEditAvatar({ type: 'GROUP', members }, 'two'), false);
  assert.equal(canEditAvatar({ type: 'DIRECT', members }, 'one'), false);
  assert.equal(canEditAvatar({ type: 'GROUP' }, null), false);
});

test('upload rejects path traversal before any request', async () => {
  let calls = 0;
  const client = createSocialClient(() => { calls++; });
  await assert.rejects(client.uploadGroupAvatar('../other', new Blob()), TypeError);
  assert.equal(calls, 0);
});
