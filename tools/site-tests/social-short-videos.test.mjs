import assert from 'node:assert/strict';
import test from 'node:test';
import { clipIdFromPath, clipShareUrl, initShortVideos, shortVideo } from '../../site/social/social-short-videos.js';

const postId = 'c1b21033-0942-4509-aded-231123db8adb';
const mediaId = '5b5317e1-d3e3-4c08-8c01-18aa369a813a';
const url = `/api/v1/feed/videos/${mediaId}`;
const clip = { id: postId, author: { displayName: 'QA Author' }, body: 'QA caption', video: { durationMs: 1000, mimeType: 'video/mp4', url } };

function viewer(loadNextPage, readClip = () => clip) {
  const elements = new Map();
  function getElementById(id) {
    if (!elements.has(id)) {
      elements.set(id, Object.assign(new EventTarget(), {
        setAttribute() {}, focus() {}, showModal() { this.open = true; }, close() { this.open = false; },
      }));
    }
    return elements.get(id);
  }
  const control = (name) => getElementById(`shorts-${name}`);
  const requests = [];
  const revoked = [];
  const player = Object.assign(control('player'), {
    currentTime: 0,
    removeAttribute() { this.src = ''; },
    pause() {},
    load() { this.currentTime = 0; },
    async play() {},
  });
  const module = initShortVideos({
    document: { getElementById },
    window: {
      location: { pathname: '/social/' },
      URL: { createObjectURL: () => 'blob:qa-clip', revokeObjectURL: (value) => revoked.push(value) },
    },
    client: {
      async request(path) {
        requests.push(path);
        if (path === `/posts/${postId}`) return readClip();
        if (path === `/videos/${mediaId}`) return new Blob(['clip'], { type: 'video/mp4' });
        const cursor = new URL(path, 'https://example.test').searchParams.get('cursor');
        if (cursor) return loadNextPage(cursor);
        return { items: [clip], nextCursor: 'page-2' };
      },
    },
    beforeOpen() {}, openOriginal() {}, onError() {},
  });
  module.setLanguage('en');
  module.setEnabled(true);
  const click = (name) => control(name).dispatchEvent(new Event('click'));
  click('button');
  return { click, control, player, requests, revoked };
}

const flush = () => new Promise((resolve) => setImmediate(resolve));

test('a clip share uses the owned HTTPS path and an exact post identifier', () => {
  assert.equal(clipShareUrl(postId.toUpperCase()), `https://nexachat.io.vn/social/clip/${postId}`);
  assert.equal(clipIdFromPath(`/social/clip/${postId.toUpperCase()}/`), postId);
  for (const path of [
    `/social/clip/${postId}?version=old`, `/social/clip/${postId}/other`,
    `https://example.test/social/clip/${postId}`, '/social/clip/%2e%2e',
  ]) {
    assert.equal(clipIdFromPath(path), null);
    assert.equal(clipShareUrl(path), null);
  }
  assert.equal(clipShareUrl([postId]), null);
});

test('a visible clip requires server-verified MP4 duration and an authorized media route', () => {
  const author = { displayName: 'QA Author' };
  const post = { id: postId, author, body: 'QA caption', video: { durationMs: 90_000, mimeType: 'video/mp4', url } };
  assert.deepEqual(shortVideo(post), {
    id: postId, media: `/videos/${mediaId}`, name: author.displayName, caption: post.body,
  });
  for (const durationMs of [null, 0, -1, 90_001, '1000']) {
    assert.equal(shortVideo({ ...post, video: { ...post.video, durationMs } }), null);
  }
  for (const video of [
    null, { ...post.video, url: 'https://other.test' + url },
    { ...post.video, url: url + '?token=unexpected' }, { ...post.video, mimeType: 'video/webm' },
  ]) assert.equal(shortVideo({ ...post, video }), null);
  assert.equal(shortVideo({ ...post, id: mediaId + '/extra' }), null);
});

test('a playable short survives paging, retry and a final access check without reloading media', async () => {
  let failPage;
  let attempts = 0;
  const h = viewer((cursor) => {
    attempts += 1;
    if (attempts === 1) return new Promise((_resolve, reject) => { failPage = reject; });
    if (attempts === 2 && cursor === 'page-2') return { items: [clip], nextCursor: 'page-3' };
    return { items: [], nextCursor: null };
  });
  await flush();
  assert.equal(h.player.src, 'blob:qa-clip');
  h.player.currentTime = 0.6;

  h.click('next');
  assert.equal(h.player.hidden, false);
  assert.equal(h.player.currentTime, 0.6);
  failPage(Object.assign(new Error('temporary offline'), { status: 503 }));
  await flush();
  assert.equal(h.control('retry').hidden, false);
  assert.equal(h.control('caption').textContent, 'QA caption');
  assert.equal(h.control('original').disabled, false);
  assert.equal(h.requests.filter((path) => path === `/posts/${postId}`).length, 1);

  h.click('retry');
  await flush();
  assert.equal(h.control('next').disabled, false);
  h.click('next');
  await flush();
  assert.equal(h.control('next').disabled, true);
  assert.equal(h.control('share').disabled, false);
  assert.equal(h.player.currentTime, 0.6);
  assert.deepEqual(h.revoked, []);
  assert.equal(h.requests.filter((path) => path === `/posts/${postId}`).length, 2);
  assert.equal(h.requests.filter((path) => path === `/videos/${mediaId}`).length, 1);
});

test('only a single-pointer vertical swipe pages the short-video viewer', async () => {
  let pages = 0;
  const h = viewer(() => {
    pages += 1;
    return { items: [], nextCursor: null };
  });
  await flush();

  const stage = h.control('stage');
  const point = (identifier, clientX, clientY) => ({ identifier, clientX, clientY });
  const touch = (name, touches, changedTouches = []) =>
    stage.dispatchEvent(Object.assign(new Event(name), { touches, changedTouches }));
  const start = point(0, 40, 180);

  touch('touchstart', [start]);
  touch('touchend', [], [point(0, 180, 100)]);
  await flush();
  assert.equal(pages, 0);

  touch('touchstart', [start]);
  touch('touchcancel', [], [start]);
  touch('touchend', [], [point(0, 40, 100)]);
  await flush();
  assert.equal(pages, 0);

  touch('touchstart', [start, point(1, 80, 200)]);
  touch('touchend', [point(1, 80, 200)], [point(0, 40, 80)]);
  await flush();
  assert.equal(pages, 0);

  touch('touchstart', [start]);
  h.control('dialog').dispatchEvent(Object.assign(new Event('touchstart'), {
    touches: [start, point(1, 80, 420)],
  }));
  touch('touchend', [], [point(0, 40, 100)]);
  await flush();
  assert.equal(pages, 0);

  touch('touchstart', [start]);
  touch('touchend', [], [point(0, 40, 100)]);
  await flush();
  assert.equal(pages, 1);
});

test('an unavailable clip feed removes the previously loaded media and actions', async () => {
  const h = viewer(() => { throw Object.assign(new Error('unavailable'), { status: 403 }); });
  await flush();
  h.click('next');
  await flush();
  assert.equal(h.player.hidden, true);
  assert.equal(h.control('caption').textContent, '');
  assert.equal(h.control('original').disabled, true);
  assert.deepEqual(h.revoked, ['blob:qa-clip']);
});

test('an empty last page checks access again and clears a clip that was hidden', async () => {
  let visible = true;
  const h = viewer(() => {
    visible = false;
    return { items: [], nextCursor: null };
  }, () => {
    if (!visible) throw Object.assign(new Error('clip removed'), { status: 404 });
    return clip;
  });
  await flush();
  h.click('next');
  await flush();
  assert.equal(h.player.hidden, true);
  assert.equal(h.control('original').disabled, true);
  assert.equal(h.control('share').disabled, true);
  assert.equal(h.control('retry').hidden, true);
  assert.deepEqual(h.revoked, ['blob:qa-clip']);
});

test('a decoder failure during final paging cannot prevent the access check', async () => {
  let finishPage;
  let visible = true;
  const h = viewer(() => new Promise((resolve) => { finishPage = resolve; }), () => {
    if (!visible) throw Object.assign(new Error('clip removed'), { status: 404 });
    return clip;
  });
  await flush();
  h.click('next');
  h.player.dispatchEvent(new Event('error'));
  visible = false;
  finishPage({ items: [], nextCursor: null });
  await flush();

  assert.equal(h.requests.filter((path) => path === `/posts/${postId}`).length, 2);
  assert.equal(h.control('caption').textContent, '');
  assert.equal(h.control('original').disabled, true);
  assert.equal(h.control('retry').hidden, true);
});

test('ending pagination can recover the selected clip when its first detail lookup failed', async () => {
  let attempts = 0;
  const h = viewer(() => ({ items: [], nextCursor: null }), () => {
    if (++attempts === 1) throw Object.assign(new Error('temporarily unavailable'), { status: 503 });
    return clip;
  });
  await flush();
  assert.equal(h.control('retry').hidden, false);
  h.click('next');
  await flush();

  assert.equal(h.player.hidden, false);
  assert.equal(h.control('caption').textContent, 'QA caption');
  assert.equal(h.control('next').disabled, true);
});

test('deep-link shorts step in chronological feed order and preserve user unmute preference', async () => {
  const id1 = '11111111-1111-1111-1111-111111111111';
  const id2 = '22222222-2222-2222-2222-222222222222';
  const id3 = '33333333-3333-3333-3333-333333333333';
  const m1 = 'aaaaaaaa-1111-1111-1111-111111111111';
  const m2 = 'aaaaaaaa-2222-2222-2222-222222222222';
  const m3 = 'aaaaaaaa-3333-3333-3333-333333333333';
  const makeClip = (id, mid, caption) => ({
    id,
    author: { displayName: 'QA Author' },
    body: caption,
    video: { durationMs: 2000, mimeType: 'video/mp4', url: `/api/v1/feed/videos/${mid}` },
  });
  const byId = new Map([
    [id1, makeClip(id1, m1, 'First newest')],
    [id2, makeClip(id2, m2, 'Middle deep link')],
    [id3, makeClip(id3, m3, 'Third oldest')],
  ]);

  const elements = new Map();
  function getElementById(id) {
    if (!elements.has(id)) {
      elements.set(id, Object.assign(new EventTarget(), {
        setAttribute() {}, focus() {}, showModal() { this.open = true; }, close() { this.open = false; },
      }));
    }
    return elements.get(id);
  }
  const control = (name) => getElementById(`shorts-${name}`);
  const player = Object.assign(control('player'), {
    currentTime: 0,
    removeAttribute() { this.src = ''; },
    pause() {},
    load() { this.currentTime = 0; },
    async play() {},
  });

  const mod = initShortVideos({
    document: { getElementById },
    window: {
      location: { pathname: `/social/clip/${id2}` },
      URL: { createObjectURL: () => 'blob:qa-clip', revokeObjectURL() {} },
    },
    client: {
      async request(path) {
        for (const [id, item] of byId) {
          if (path === `/posts/${id}`) return item;
        }
        if (path.startsWith('/videos/')) return new Blob(['clip'], { type: 'video/mp4' });
        return { items: [byId.get(id1), byId.get(id2), byId.get(id3)], nextCursor: null };
      },
    },
    beforeOpen() {}, openOriginal() {}, onError() {},
  });
  mod.setLanguage('en');
  mod.setEnabled(true);
  await flush();

  // Deep link starts muted on id2
  assert.equal(control('caption').textContent, 'Middle deep link');
  assert.equal(player.muted, true);

  // User unmutes clip
  player.muted = false;
  player.dispatchEvent(new Event('volumechange'));

  // Stepping next should align [id1, id2, id3] and play id3 (NOT id1!), preserving muted=false
  control('next').dispatchEvent(new Event('click'));
  await flush();
  assert.equal(control('caption').textContent, 'Third oldest');
  assert.equal(player.muted, false);
  assert.equal(control('previous').disabled, false);

  // Stepping previous returns to id2 then id1 while keeping muted=false
  control('previous').dispatchEvent(new Event('click'));
  await flush();
  assert.equal(control('caption').textContent, 'Middle deep link');
  assert.equal(player.muted, false);
  control('previous').dispatchEvent(new Event('click'));
  await flush();
  assert.equal(control('caption').textContent, 'First newest');
  assert.equal(player.muted, false);
});
