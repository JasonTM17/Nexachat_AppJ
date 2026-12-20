import test from 'node:test';
import assert from 'node:assert/strict';
import { createSocialClient } from '../../site/social/social-client.js';
import {
  AVATAR_VARIANT_WIDTH,
  avatarVariantPath,
  safeAvatarFilePath,
} from '../../site/social/social-media.js';
import { createFeedMedia } from '../../site/social/feed/media.js';

const UUID = '123e4567-e89b-12d3-a456-426614174000';
const AVATAR_JPG = `/api/v1/files/avatars/${UUID}.jpg`;
const AVATAR_PNG = `/api/v1/files/avatars/${UUID}.png`;

test('avatarVariantPath appends an allowlisted width only to server-generated avatar keys', () => {
  assert.equal(AVATAR_VARIANT_WIDTH, 160);
  assert.equal(avatarVariantPath(AVATAR_JPG), `${AVATAR_JPG}?w=160`);
  assert.equal(avatarVariantPath(AVATAR_PNG), `${AVATAR_PNG}?w=160`);
  assert.equal(avatarVariantPath(`/api/v1/files/avatars/${UUID}.jpeg`), `/api/v1/files/avatars/${UUID}.jpeg?w=160`);
  assert.equal(avatarVariantPath(AVATAR_JPG, 96), `${AVATAR_JPG}?w=96`);
  assert.equal(avatarVariantPath(AVATAR_JPG, 320), `${AVATAR_JPG}?w=320`);
  // Disallowed widths fall back to the default width instead of asking the API for a 400.
  assert.equal(avatarVariantPath(AVATAR_JPG, 999), `${AVATAR_JPG}?w=160`);
  assert.equal(avatarVariantPath(AVATAR_JPG, '160'), `${AVATAR_JPG}?w=160`);
  // Other safe file URLs are returned unchanged.
  assert.equal(avatarVariantPath(`/api/v1/files/avatars/${UUID}.webp`), `/api/v1/files/avatars/${UUID}.webp`);
  assert.equal(avatarVariantPath(`/api/v1/files/avatars/${UUID}.PNG`), `/api/v1/files/avatars/${UUID}.PNG`);
  assert.equal(avatarVariantPath('/api/v1/files/avatars/legacy.png'), '/api/v1/files/avatars/legacy.png');
  assert.equal(avatarVariantPath('/api/v1/files/attachments/photo.jpg'), '/api/v1/files/attachments/photo.jpg');
  assert.equal(avatarVariantPath('/api/v1/files/covers/team.jpg'), '/api/v1/files/covers/team.jpg');
  // Unsafe or foreign URLs are rejected exactly like safeAvatarFilePath.
  for (const bad of [
    'https://evil.example/api/v1/files/avatars/' + UUID + '.jpg',
    '//evil.example' + AVATAR_JPG,
    `/api/v1/files/avatars/${UUID}.jpg?w=999`,
    `/api/v1/files/avatars/${UUID}.jpg/../secret`,
    '/api/v1/users/me/avatar',
    '',
    null,
    undefined,
  ]) {
    assert.equal(avatarVariantPath(bad), null, String(bad));
    assert.equal(safeAvatarFilePath(bad), null, String(bad));
  }
});

test('requestFile accepts an avatar variant query path and keeps browser HTTP caching', async () => {
  const calls = [];
  const client = createSocialClient(async (url, init) => {
    calls.push({ url, init });
    if (url === '/api/social/v1/session/login') {
      return new Response(JSON.stringify({
        user: { id: '11111111-1111-1111-1111-111111111111', displayName: 'Test User' },
        accessToken: 'access-1',
        accessTokenExpiresIn: 3600,
        refreshToken: 'refresh-1',
        recallWindowSeconds: 0,
        groupAdminMayRecallAfterWindow: false,
      }), { status: 200, headers: { 'Content-Type': 'application/json' } });
    }
    return new Response(new Blob(['jpeg'], { type: 'image/jpeg' }), { status: 200 });
  });
  await client.login('user@example.com', 'synthetic-pass');

  const variant = avatarVariantPath(AVATAR_JPG);
  const blob = await client.requestFile(variant);
  assert.equal(blob.type, 'image/jpeg');
  const fileCall = calls.find((call) => call.url.startsWith('/api/v1/files/'));
  assert.equal(fileCall.url, `${AVATAR_JPG}?w=160`);
  assert.equal(fileCall.init.method, 'GET');
  assert.equal(fileCall.init.cache, 'default');
  assert.equal(fileCall.init.headers.Authorization, 'Bearer access-1');
  await assert.rejects(() => client.requestFile('/api/v1/users/me'), TypeError);
  await assert.rejects(() => client.requestFile('/api/v1/files/avatars/../secret.jpg?w=160'), TypeError);
});

class FakeNode {
  constructor(tag, className = '', text = '') {
    this.tagName = tag.toUpperCase();
    this.className = className;
    this.textContent = text;
    this.dataset = {};
    this.children = [];
    this.parentElement = null;
    this.isConnected = true;
    this.attrs = new Map();
    this.listeners = new Map();
    this.src = '';
  }
  setAttribute(name, value) {
    this.attrs.set(name, String(value));
    if (name === 'src') this.src = String(value);
  }
  getAttribute(name) { return this.attrs.has(name) ? this.attrs.get(name) : null; }
  removeAttribute(name) {
    this.attrs.delete(name);
    if (name === 'src') this.src = '';
  }
  append(...nodes) {
    for (const node of nodes) {
      node.parentElement = this;
      this.children.push(node);
    }
  }
  insertBefore(node, reference) {
    node.parentElement = this;
    const index = this.children.indexOf(reference);
    if (index < 0) this.children.push(node);
    else this.children.splice(index, 0, node);
  }
  remove() {
    const parent = this.parentElement;
    if (!parent) return;
    const index = parent.children.indexOf(this);
    if (index >= 0) parent.children.splice(index, 1);
    this.parentElement = null;
  }
  get firstElementChild() { return this.children[0] || null; }
  addEventListener(type, fn) {
    if (!this.listeners.has(type)) this.listeners.set(type, []);
    this.listeners.get(type).push(fn);
  }
  hasClass(name) { return this.className.split(/\s+/).includes(name); }
  matches(selector) {
    if (selector === 'img.avatar-img') return this.tagName === 'IMG' && this.hasClass('avatar-img');
    if (selector === '.avatar-img') return this.hasClass('avatar-img');
    if (selector === '.avatar-initial') return this.hasClass('avatar-initial');
    return false;
  }
  querySelector(selector) {
    for (const child of this.children) {
      if (child.matches(selector)) return child;
      const nested = child.querySelector(selector);
      if (nested) return nested;
    }
    return null;
  }
}

function createMediaHarness() {
  const requested = [];
  const revoked = [];
  let blobs = 0;
  const url = {
    createObjectURL: () => `blob:${++blobs}`,
    revokeObjectURL: (value) => revoked.push(value),
  };
  const document = {
    hidden: false,
    querySelectorAll: () => [],
    addEventListener() {},
  };
  const media = createFeedMedia({
    client: {
      async requestFile(path) {
        requested.push(path);
        return { type: 'image/jpeg' };
      },
    },
    env: { document, window: {}, URL: url },
    session: { epoch: () => 1, expire() {} },
    els: {},
    el: (tag, className = '', text = '') => new FakeNode(tag, className, text),
    actionButton: () => new FakeNode('button'),
    createSvgIcon: () => new FakeNode('svg'),
    t: (key) => key,
    hasPost: () => true,
    onDoubleTap: () => {},
  });
  return { media, requested, revoked, url };
}

const flush = () => new Promise((resolve) => setTimeout(resolve, 0));

test('small avatars load the 160w variant, share its cache, and prune by variant key', async () => {
  const { media, requested, revoked } = createMediaHarness();
  const secondUuid = '223e4567-e89b-12d3-a456-426614174001';
  const avatar1 = `/api/v1/files/avatars/${UUID}.jpg`;
  const avatar2 = `/api/v1/files/avatars/${secondUuid}.png`;

  const node1 = media.createAvatarNode({ displayName: 'An', avatarUrl: avatar1 }, 'avatar-sm');
  await flush();
  assert.equal(node1.dataset.avatarUrl, avatar1, 'logical avatar path is preserved for sync checks');
  assert.deepEqual(requested, [`${avatar1}?w=160`]);
  assert.equal(node1.querySelector('img.avatar-img').src, 'blob:1');

  // Same avatar elsewhere (comment/inbox/chat) reuses the cached variant blob.
  const node1b = media.createAvatarNode({ displayName: 'An', avatarUrl: avatar1 }, 'avatar-sm');
  await flush();
  assert.deepEqual(requested, [`${avatar1}?w=160`]);
  assert.equal(node1b.querySelector('img.avatar-img').src, 'blob:1');

  // Refreshing the avatar to a new URL swaps to the new variant and caches it.
  const trigger = new FakeNode('div', 'author-trigger');
  trigger.append(node1);
  media.syncAvatarNode(trigger, { displayName: 'An', avatarUrl: avatar2 }, 'avatar-sm');
  await flush();
  assert.deepEqual(requested, [`${avatar1}?w=160`, `${avatar2}?w=160`]);
  assert.equal(trigger.querySelector('.avatar-initial').dataset.avatarUrl, avatar2);

  // Pruning retains the active avatar variant and revokes the removed one.
  media.prune([], [avatar2]);
  assert.deepEqual(revoked, ['blob:1']);
  media.prune([], [avatar2, avatar1]);
  await flush();
  // avatar1 was evicted, so asking for it again refetches its variant.
  media.createAvatarNode({ displayName: 'An', avatarUrl: avatar1 });
  await flush();
  assert.deepEqual(requested, [`${avatar1}?w=160`, `${avatar2}?w=160`, `${avatar1}?w=160`]);

  // Legacy and non-avatar file URLs keep their original request paths.
  media.prune([], []);
  requested.length = 0;
  revoked.length = 0;
  media.createAvatarNode({ displayName: 'Legacy', avatarUrl: '/api/v1/files/avatars/legacy.png' });
  await flush();
  assert.deepEqual(requested, ['/api/v1/files/avatars/legacy.png']);
  media.clear();
});

test('loadFullPhoto fetches the raw full-size path, caches one path, and rejects unsafe paths', async () => {
  const { media, requested, revoked } = createMediaHarness();
  const photo = `/api/v1/files/avatars/${UUID}.png`;
  const other = `/api/v1/files/avatars/223e4567-e89b-12d3-a456-426614174001.png`;

  const first = await media.loadFullPhoto(photo);
  assert.equal(first, 'blob:1');
  assert.deepEqual(requested, [photo], 'full-size upgrade must not carry the ?w=160 variant');
  assert.equal(await media.loadFullPhoto(photo), 'blob:1', 'same photo reuses the cached original');
  assert.deepEqual(requested, [photo]);

  const second = await media.loadFullPhoto(other);
  assert.equal(second, 'blob:2');
  assert.deepEqual(requested, [photo, other]);
  assert.deepEqual(revoked, ['blob:1'], 'previous full-size photo blob is revoked');

  media.clear();
  assert.deepEqual(revoked, ['blob:1', 'blob:2']);
  await assert.rejects(() => media.loadFullPhoto('https://evil.example/photo.jpg'), TypeError);
  await assert.rejects(() => media.loadFullPhoto('/api/v1/files/avatars/../secret.jpg'), TypeError);
});
