import test from 'node:test';
import assert from 'node:assert/strict';
import { createActivity } from '../../site/social/feed/activity.js';
import { createComments } from '../../site/social/feed/comments.js';
import { createComposer } from '../../site/social/feed/composer.js';
import { createMediaCache } from '../../site/social/feed/media-cache.js';
import { postImageList } from '../../site/social/feed/media.js';
import { createPostReactions } from '../../site/social/feed/reactions.js';

function newSession() {
  let revision = 1;
  return {
    epoch: () => revision,
    signedIn: () => true,
    enabled: () => true,
    switchAccount: () => { revision += 1; },
  };
}

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((done, fail) => { resolve = done; reject = fail; });
  return { promise, resolve, reject };
}

test('media URLs are shared, revoked once and never created for stale account responses', async () => {
  const loads = [];
  const revoked = [];
  let created = 0;
  const cache = createMediaCache({
    fetchBlob(key, signal) {
      const request = deferred();
      request.signal = signal;
      loads.push(request);
      return request.promise;
    },
    accepts: type => type === 'image/jpeg',
    url: {
      createObjectURL: () => 'blob:' + (++created),
      revokeObjectURL: url => revoked.push(url),
    },
  });

  const previous = cache.load('photo');
  assert.equal(cache.load('photo'), previous);
  cache.clear();
  assert.equal(loads[0].signal.aborted, true);
  const current = cache.load('photo');
  assert.equal(loads.length, 2);
  loads[0].resolve({ type: 'image/jpeg' });
  await assert.rejects(previous, /stale/);
  assert.equal(created, 0);
  loads[1].resolve({ type: 'image/jpeg' });
  assert.equal(await current, 'blob:1');
  cache.retain(new Set(['photo']));
  assert.equal(cache.peek('photo'), 'blob:1');
  const bad = cache.load('avatar');
  loads[2].resolve({ type: 'text/html' });
  await assert.rejects(bad, /unsupported/);
  assert.equal(cache.has('avatar'), false);
  cache.retain(new Set());
  cache.clear();
  assert.deepEqual(revoked, ['blob:1']);
});

test('a primary image supports legacy paths and galleries cannot pull untrusted URLs', () => {
  const uuid = '01111111-1111-4111-8111-111111111111';
  const image = { url: '/api/v1/feed/images/' + uuid };
  const untrusted = { url: 'https://example.org/api/social/v1/images/' + uuid };
  const gallery = Array.from({ length: 11 }, (_, i) => ({
    url: '/api/social/v1/images/' + i.toString(16) + uuid.slice(1),
  }));
  assert.deepEqual(postImageList({ image, images: [untrusted] }), [image]);
  assert.deepEqual(postImageList({ image, images: [untrusted, ...gallery] }), gallery.slice(0, 10));
  assert.deepEqual(postImageList({ image: untrusted }), []);
});

test('a short-video comment update survives an older feed refresh, then clears at sign-out', () => {
  const post = { id: 'clip', commentCount: 2 };
  const comments = createComments({
    cards: { findPost: () => post, findCardForPost: () => null },
    ui: {}, media: {},
  });
  const olderRead = comments.nextSequence();
  comments.onCommentsChanged(post.id, 3);
  comments.onCommentsChanged(post.id, -1);
  const stale = { id: post.id, commentCount: 2 };
  comments.acceptCommentCount(stale, olderRead);
  assert.equal(stale.commentCount, 3);
  comments.clear();
  const current = { id: post.id, commentCount: 1 };
  comments.acceptCommentCount(current, comments.nextSequence());
  assert.equal(current.commentCount, 1);
});

test('feed and short videos share a per-post write lock and roll back during refresh', async () => {
  const original = [{ emoji: '👍', count: 3, mine: true }];
  const post = { id: 'one', reactions: original };
  const write = deferred();
  const requests = [];
  const errors = [];
  const reactions = createPostReactions({
    session: newSession(), els: {}, ui: {}, media: {}, isRefreshing: () => true,
    cards: {
      findPost: () => post, findCardForPost: () => null, setCardStatus() {},
      handleCardError: (_, code) => errors.push(code),
    },
    client: {
      request(path, options) {
        requests.push([path, options.method]);
        return write.promise;
      },
    },
  });
  const result = reactions.toggle(post, '😮');
  assert.ok(reactions.writes.has(post.id));
  assert.equal(reactions.heartOnPhoto(post), false);
  assert.deepEqual(requests, [['/posts/one/reactions/' + encodeURIComponent('😮'), 'PUT']]);
  assert.deepEqual(post.reactions, [
    { emoji: '👍', count: 2, mine: false },
    { emoji: '😮', count: 1, mine: true },
  ]);
  const refreshed = { id: post.id };
  reactions.restoreDuringRefresh(refreshed);
  assert.deepEqual(refreshed.reactions, post.reactions);
  write.reject(new Error('offline'));
  await result;
  reactions.restoreDuringRefresh(refreshed);
  assert.deepEqual(refreshed.reactions, original);
  assert.deepEqual(errors, ['reactionFailed']);
  assert.equal(reactions.writes.size, 0);
});

test('late activity counts cannot overwrite a newer response or cross into another account', async () => {
  const requests = [];
  const session = newSession();
  const els = { activityUnreadBadge: {}, activityDisclosure: {} };
  const activity = createActivity({
    session, els,
    client: {
      getActivityUnreadCount() {
        const next = deferred();
        requests.push(next);
        return next.promise;
      },
    },
  });
  const old = activity.refresh();
  const current = activity.refresh();
  requests[1].resolve({ count: 102 });
  await current;
  requests[0].resolve({ count: 1 });
  await old;
  assert.equal(els.activityUnreadBadge.textContent, '99+');
  const previousAccount = activity.refresh();
  session.switchAccount();
  activity.clear();
  requests[2].resolve({ count: 7 });
  await previousAccount;
  assert.equal(els.activityUnreadBadge.hidden, true);
  assert.equal(els.activityDisclosure.hidden, true);
});

function composerHarness(request) {
  const els = {
    postBody: new EventTarget(), postMedia: new EventTarget(), postSubmit: new EventTarget(),
    mediaRemove: new EventTarget(), mediaSelected: {}, mediaName: {}, composerStatus: {},
  };
  const session = newSession();
  const published = [];
  const composer = createComposer({
    els, session, env: { crypto, FormData }, client: { request },
    t: key => key, setStatus: (target, key) => { target.status = key; },
    handleError: (_, code) => { els.composerStatus.status = code; },
    videoEnabled: () => true,
    onPublished: post => published.push(post),
  });
  return { els, session, composer, published };
}

test('composer accepts 25 MiB MP4, refuses oversized files and preserves its key on retry', async () => {
  const settle = () => new Promise(resolve => setImmediate(resolve));
  const videoId = '81111111-1111-4111-8111-111111111111';
  const requests = [];
  const { els, published } = composerHarness(async (path, { body }) => {
    requests.push({ path, body });
    if (path === '/videos') return { videoId };
    if (requests.length === 2) throw new Error('timeout');
    return { id: 'video-post', body: body.body };
  });
  const selectVideo = size => {
    const file = new File(['video'], 'example.mp4', { type: 'video/mp4' });
    Object.defineProperty(file, 'size', { value: size });
    els.postMedia.files = [file];
    els.postMedia.dispatchEvent(new Event('change'));
  };
  selectVideo(25 * 1024 * 1024 + 1);
  assert.equal(els.composerStatus.status, 'videoSizeError');
  selectVideo(25 * 1024 * 1024);
  assert.equal(els.composerStatus.status, '');
  els.postBody.value = 'Caption';
  els.postSubmit.dispatchEvent(new Event('click'));
  els.postSubmit.dispatchEvent(new Event('click'));
  await settle();
  assert.equal(els.composerStatus.status, 'postFailed');
  assert.equal(els.postBody.value, 'Caption');
  els.postSubmit.dispatchEvent(new Event('click'));
  await settle();
  assert.deepEqual(requests.map(r => r.path), ['/videos', '/posts', '/posts']);
  assert.ok(requests[1].body.clientPostId);
  assert.equal(requests[1].body.videoId, videoId);
  assert.deepEqual(requests[1].body, requests[2].body);
  assert.deepEqual(published, [{ id: 'video-post', body: 'Caption' }]);
});

test('a stale publication cannot clear the next account’s draft', async () => {
  const result = deferred();
  const { session, els, composer, published } = composerHarness(() => result.promise);
  els.postBody.value = 'Old draft';
  els.postSubmit.dispatchEvent(new Event('click'));
  assert.ok(els.postSubmit.disabled);
  session.switchAccount();
  composer.clear();
  els.postBody.value = 'New draft';
  result.resolve({ id: 'old-id' });
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(els.postBody.value, 'New draft');
  assert.deepEqual(published, []);
  assert.equal(els.postSubmit.disabled, false);
});
