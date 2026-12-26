import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';
import { clipIdFromPath, clipShareUrl, initShortVideos, shortVideo } from '../../site/social/social-short-videos.js';

const postId = 'c1b21033-0942-4509-aded-231123db8adb';
const mediaId = '5b5317e1-d3e3-4c08-8c01-18aa369a813a';
const url = `/api/v1/feed/videos/${mediaId}`;
const clip = { id: postId, author: { displayName: 'QA Author' }, body: 'QA caption', video: { durationMs: 1000, mimeType: 'video/mp4', url } };

function viewer(loadNextPage, readClip = () => clip, launcher = 'shorts-button', navigator = {}, fixtures = {}) {
  const elements = new Map();
  const document = { getElementById, activeElement: null, body: { id: 'body' }, createElement() {
    const el = createElementFor(Symbol());
    return el;
  } };
  document.activeElement = document.body;
  function createElementFor(id) {
    if (elements.has(id)) return elements.get(id);
    const attributes = new Map();
    let disabledState = false;
    const el = Object.assign(new EventTarget(), {
      id,
      dataset: {},
      children: [],
      setAttribute(name, value) { attributes.set(name, value); },
      getAttribute(name) { return attributes.get(name) ?? null; },
      focus() { if (!this.hidden && !this.disabled) document.activeElement = this; },
      showModal() { this.open = true; }, close() { this.open = false; },
      append(...children) { this.children.push(...children); },
      remove() { if (control('dialog').tray === this) control('dialog').tray = null; },
      contains(node) { return this.children.includes(node); },
    });
    Object.defineProperty(el, 'disabled', {
      get: () => disabledState,
      set(value) {
        disabledState = Boolean(value);
        // Browsers blur a focused control when it becomes disabled.
        if (disabledState && document.activeElement === el) document.activeElement = document.body;
      },
      enumerable: true,
      configurable: true,
    });
    elements.set(id, el);
    return el;
  }
  function getElementById(id) {
    return createElementFor(id);
  }
  const control = (name) => getElementById(`shorts-${name}`);
  control('dialog').append = tray => { control('dialog').tray = tray; };
  Object.assign(control('link'), {
    select() { this.focus(); this.selectedText = this.value; },
  });
  const requests = [];
  const revoked = [];
  const created = [];
  const originalPosts = [];
  const timers = new Map();
  let timerSequence = 0;
  const timerSet = fixtures.setTimeout ?? ((fn, ms) => {
    const id = ++timerSequence;
    timers.set(id, { fn, ms: Number(ms) || 0 });
    return id;
  });
  const timerClear = fixtures.clearTimeout ?? ((id) => { timers.delete(id); });
  const runTimers = (maxDelay = Infinity) => {
    let ran = 0;
    for (const [id, timer] of [...timers.entries()].sort((a, b) => a[1].ms - b[1].ms)) {
      if (timer.ms > maxDelay || !timers.has(id)) continue;
      timers.delete(id);
      timer.fn();
      ran += 1;
    }
    return ran;
  };
  const player = Object.assign(control('player'), {
    currentTime: 0,
    removeAttribute() { this.src = ''; },
    pause() {},
    load() { this.currentTime = 0; },
    async play() {},
  });
  const module = initShortVideos({
    document,
    window: {
      location: { pathname: fixtures.pathname ?? '/social/' },
      navigator,
      setTimeout: timerSet,
      clearTimeout: timerClear,
      ...(typeof fixtures.matchMedia === 'function' ? { matchMedia: fixtures.matchMedia } : {}),
      URL: {
        createObjectURL() {
          const value = created.length === 0 ? 'blob:qa-clip' : `blob:qa-clip-${created.length + 1}`;
          created.push(value);
          return value;
        },
        revokeObjectURL: (value) => revoked.push(value),
      },
    },
    client: {
      async request(path, opts = {}) {
        const { signal } = opts;
        requests.push(path);
        if (fixtures.onRequest) fixtures.onRequest(path, opts);
        if (path === `/posts/${postId}`) return readClip();
        if (path === `/videos/${mediaId}`) return new Blob(['clip'], { type: 'video/mp4' });
        if (fixtures.routes?.has(path)) return fixtures.routes.get(path)(signal, opts);
        const cursor = new URL(path, 'https://example.test').searchParams.get('cursor');
        if (cursor) return loadNextPage(cursor);
        return fixtures.firstPage ?? { items: [clip], nextCursor: 'page-2' };
      },
    },
    beforeOpen() {}, openOriginal: (id) => originalPosts.push(id), onError() {},
    ...(fixtures.options || {}),
  });
  module.setLanguage('en');
  module.setEnabled(true);
  const click = (name) => control(name).dispatchEvent(new Event('click'));
  getElementById(launcher).dispatchEvent(new Event('click'));
  return { click, control, player, requests, created, revoked, originalPosts, module, timers, runTimers, focusedId: () => document.activeElement?.id, activeElement: () => document.activeElement };
}

const flush = () => new Promise((resolve) => setImmediate(resolve));
// The comments controller loads on first open; wait for the lazy module and
// its initial page fetch to settle before asserting drawer state.
const openCommentsDrawer = async (h) => {
  h.click('comments');
  for (let i = 0; i < 40; i += 1) {
    await flush();
    if (h.control('dialog').getAttribute('data-comments-open') === 'true') break;
  }
  await flush();
  await flush();
  await flush();
};

const secondId = '22222222-2222-2222-2222-222222222222';
const secondMedia = 'aaaaaaaa-2222-2222-2222-222222222222';
const thirdId = '33333333-3333-3333-3333-333333333333';
const thirdMedia = 'aaaaaaaa-3333-3333-3333-333333333333';
const second = {
  ...clip, id: secondId, body: 'Second caption',
  video: { ...clip.video, url: `/api/v1/feed/videos/${secondMedia}` },
};
const third = {
  ...clip, id: thirdId, body: 'Third caption',
  video: { ...clip.video, url: `/api/v1/feed/videos/${thirdMedia}` },
};
const mp4 = () => new Blob(['clip'], { type: 'video/mp4' });

function swipeUp(stage) {
  const start = { identifier: 0, clientX: 40, clientY: 180 };
  stage.dispatchEvent(Object.assign(new Event('touchstart'), { touches: [start] }));
  stage.dispatchEvent(Object.assign(new Event('touchend'), {
    touches: [], changedTouches: [{ ...start, clientY: 100 }],
  }));
}

test('the next clip prefetches fresh media during its detail request without attaching it early', async () => {
  let finishDetail;
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip, second], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, () => new Promise((resolve) => { finishDetail = resolve; })],
      [`/videos/${secondMedia}`, () => mp4()],
    ]),
  });
  await flush();
  // Opening Shorts loads only the active clip; the adjacent prefetch waits for playback + idle.
  assert.equal(h.requests.filter((path) => path === `/posts/${secondId}`).length, 0);
  assert.equal(h.requests.filter((path) => path === `/videos/${secondMedia}`).length, 0);
  h.runTimers(250);
  await flush();
  // Adjacent prefetch warms detail + media once, but keeps the visible clip untouched.
  assert.equal(h.requests.filter((path) => path === `/posts/${secondId}`).length, 1);
  assert.equal(h.requests.filter((path) => path === `/videos/${secondMedia}`).length, 1);
  assert.equal(h.control('caption').textContent, clip.body);
  assert.equal(h.player.src, 'blob:qa-clip');
  assert.deepEqual(h.created, ['blob:qa-clip'], 'prefetch must not allocate an object URL before activation');

  swipeUp(h.control('stage'));
  await flush();
  assert.equal(h.requests.filter((path) => path === `/posts/${secondId}`).length, 1, 'swipe promotes the in-flight prefetch');
  assert.equal(h.requests.filter((path) => path === `/videos/${secondMedia}`).length, 1);
  assert.equal(h.control('caption').textContent, clip.body, 'the previous frame and caption stay until the next clip is ready');
  assert.equal(h.control('stage').getAttribute('aria-busy'), 'true');
  assert.deepEqual(h.created, ['blob:qa-clip']);

  finishDetail({ ...second, body: 'Fresh caption' });
  await flush();
  assert.equal(h.control('caption').textContent, 'Fresh caption');
  assert.equal(h.requests.filter((path) => path === `/videos/${secondMedia}`).length, 1);
  assert.deepEqual(h.created, ['blob:qa-clip', 'blob:qa-clip-2']);
});

test('opening Shorts loads only the active clip until playback starts, then warms the next clip after an idle delay', async () => {
  let finishPlay;
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip, second, third], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, () => second],
      [`/videos/${secondMedia}`, () => mp4()],
      [`/posts/${thirdId}`, () => third],
      [`/videos/${thirdMedia}`, () => mp4()],
    ]),
  });
  let plays = 0;
  h.player.play = () => {
    plays += 1;
    return new Promise((resolve) => { finishPlay = resolve; });
  };
  await flush();
  const count = (path) => h.requests.filter((entry) => entry === path).length;
  assert.equal(count(`/posts/${postId}`), 1);
  assert.equal(count(`/videos/${mediaId}`), 1);
  assert.equal(count(`/posts/${secondId}`), 0, 'adjacent detail is not fetched on open');
  assert.equal(count(`/videos/${secondMedia}`), 0, 'adjacent media blob is not fetched on open');
  assert.equal(count(`/posts/${thirdId}`), 0);
  assert.equal(count(`/videos/${thirdMedia}`), 0);
  assert.equal(h.control('caption').textContent, clip.body);
  assert.equal(h.player.src, 'blob:qa-clip');
  assert.equal(plays, 1);
  assert.equal(h.runTimers(250), 0, 'no idle prefetch is armed before playback starts');

  finishPlay();
  await flush();
  assert.equal(count(`/posts/${secondId}`), 0, 'prefetch waits for the idle delay after playback starts');
  assert.equal(count(`/videos/${secondMedia}`), 0);
  assert.equal(h.runTimers(250), 1);
  await flush();
  assert.equal(count(`/posts/${secondId}`), 1);
  assert.equal(count(`/videos/${secondMedia}`), 1);
  assert.equal(count(`/posts/${thirdId}`), 0, 'clips beyond the active/adjacent window stay untouched');
  assert.equal(count(`/videos/${thirdMedia}`), 0);
  assert.deepEqual(h.created, ['blob:qa-clip'], 'warming the next clip must not allocate an object URL early');
});

test('a first-frame media event arms the idle next-clip prefetch once even before play resolves', async () => {
  let finishPlay;
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip, second], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, () => second],
      [`/videos/${secondMedia}`, () => mp4()],
    ]),
  });
  h.player.play = () => new Promise((resolve) => { finishPlay = resolve; });
  await flush();
  const count = (path) => h.requests.filter((entry) => entry === path).length;
  assert.equal(count(`/posts/${secondId}`), 0);
  h.player.dispatchEvent(new Event('loadeddata'));
  h.player.dispatchEvent(new Event('canplay'));
  h.player.dispatchEvent(new Event('playing'));
  await flush();
  assert.equal(count(`/posts/${secondId}`), 0, 'readiness events still wait for the idle delay');
  assert.equal(h.runTimers(250), 1, 'duplicate readiness events share one idle timer');
  await flush();
  assert.equal(count(`/posts/${secondId}`), 1);
  assert.equal(count(`/videos/${secondMedia}`), 1);
  finishPlay();
  await flush();
  h.runTimers(250);
  await flush();
  assert.equal(count(`/posts/${secondId}`), 1, 'late play resolution must not duplicate the prefetch');
  assert.equal(count(`/videos/${secondMedia}`), 1);
});

test('save-data skips adjacent prefetch on open and after swiping while loading clips on demand', async () => {
  const h = viewer(undefined, undefined, undefined, { connection: { saveData: true } }, {
    firstPage: { items: [clip, second, third], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, () => second],
      [`/videos/${secondMedia}`, () => mp4()],
      [`/posts/${thirdId}`, () => third],
      [`/videos/${thirdMedia}`, () => mp4()],
    ]),
  });
  await flush();
  const count = (path) => h.requests.filter((entry) => entry === path).length;
  assert.equal(count(`/posts/${postId}`), 1);
  assert.equal(count(`/videos/${mediaId}`), 1);
  assert.equal(count(`/posts/${secondId}`), 0);
  assert.equal(count(`/videos/${secondMedia}`), 0);
  assert.equal(h.runTimers(250), 0, 'saveData must not arm the idle prefetch timer');
  await flush();
  assert.equal(count(`/posts/${secondId}`), 0, 'saveData must not prefetch the next clip');
  assert.equal(count(`/videos/${secondMedia}`), 0);
  assert.equal(count(`/posts/${thirdId}`), 0);
  assert.equal(count(`/videos/${thirdMedia}`), 0);

  h.click('next');
  await flush();
  assert.equal(h.control('caption').textContent, second.body);
  assert.equal(h.player.src, 'blob:qa-clip-2');
  assert.equal(count(`/posts/${secondId}`), 1, 'swiping loads the next clip on demand');
  assert.equal(count(`/videos/${secondMedia}`), 1);
  h.runTimers(250);
  await flush();
  assert.equal(count(`/posts/${thirdId}`), 0, 'saveData keeps skipping prefetch after a swipe');
  assert.equal(count(`/videos/${thirdMedia}`), 0);
  assert.deepEqual(h.created, ['blob:qa-clip', 'blob:qa-clip-2']);
});

test('constrained connections, low memory and reduced motion skip adjacent prefetch while on-demand swipes still work', async () => {
  const variants = [
    ['3g', { navigator: { connection: { effectiveType: '3g' } } }],
    ['2g', { navigator: { connection: { effectiveType: '2g' } } }],
    ['slow-2g', { navigator: { connection: { effectiveType: 'slow-2g' } } }],
    ['low memory', { navigator: { deviceMemory: 2 } }],
    ['reduced data', { matchMedia: (query) => ({ matches: query.includes('reduced-data') }) }],
    ['reduced motion', { matchMedia: (query) => ({ matches: query.includes('reduced-motion') }) }],
    ['offline', { navigator: { onLine: false } }],
  ];
  for (const [label, variant] of variants) {
    const h = viewer(undefined, undefined, undefined, variant.navigator || {}, {
      firstPage: { items: [clip, second, third], nextCursor: null },
      matchMedia: variant.matchMedia,
      routes: new Map([
        [`/posts/${secondId}`, () => second],
        [`/videos/${secondMedia}`, () => mp4()],
        [`/posts/${thirdId}`, () => third],
        [`/videos/${thirdMedia}`, () => mp4()],
      ]),
    });
    await flush();
    const count = (path) => h.requests.filter((entry) => entry === path).length;
    assert.equal(count(`/posts/${postId}`), 1, `${label}: active clip still loads`);
    assert.equal(count(`/videos/${mediaId}`), 1, `${label}: active media still loads`);
    assert.equal(h.runTimers(250), 0, `${label}: no adjacency prefetch timer is armed`);
    await flush();
    assert.equal(count(`/posts/${secondId}`), 0, `${label}: next clip is not prefetched`);
    assert.equal(count(`/videos/${secondMedia}`), 0, `${label}: next media is not prefetched`);
    assert.equal(count(`/posts/${thirdId}`), 0, `${label}: adjacent window stays untouched`);
    h.click('next');
    await flush();
    assert.equal(count(`/posts/${secondId}`), 1, `${label}: explicit navigation loads the next clip on demand`);
    assert.equal(count(`/videos/${secondMedia}`), 1, `${label}: explicit navigation loads the next media on demand`);
    assert.equal(h.control('caption').textContent, second.body, `${label}: manual navigation succeeds`);
  }
});

test('capable signaled devices still warm the next clip after playback', async () => {
  const h = viewer(
    undefined,
    undefined,
    undefined,
    { connection: { effectiveType: '4g', saveData: false }, deviceMemory: 8 },
    {
      firstPage: { items: [clip, second], nextCursor: null },
      matchMedia: () => ({ matches: false }),
      routes: new Map([
        [`/posts/${secondId}`, () => second],
        [`/videos/${secondMedia}`, () => mp4()],
      ]),
    },
  );
  await flush();
  assert.equal(h.runTimers(250), 1, 'capable connections arm the idle prefetch timer');
  await flush();
  assert.equal(h.requests.filter((path) => path === `/posts/${secondId}`).length, 1);
  assert.equal(h.requests.filter((path) => path === `/videos/${secondMedia}`).length, 1);
});

test('closing Shorts before the idle delay cancels the pending adjacent prefetch', async () => {
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip, second, third], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, () => second],
      [`/videos/${secondMedia}`, () => mp4()],
      [`/posts/${thirdId}`, () => third],
      [`/videos/${thirdMedia}`, () => mp4()],
    ]),
  });
  const count = (path) => h.requests.filter((entry) => entry === path).length;
  await flush();
  assert.equal(h.timers.size, 1, 'playback started and armed the idle prefetch timer');
  h.click('close');
  assert.equal(h.timers.size, 0, 'closing cancels the pending idle prefetch timer');
  assert.equal(h.runTimers(250), 0);
  await flush();
  assert.equal(count(`/posts/${secondId}`), 0);
  assert.equal(count(`/videos/${secondMedia}`), 0);
  assert.equal(h.control('dialog').open, false);
});

test('a stale media hint is aborted and only the current post media can be attached', async () => {
  let hintSignal;
  let resolveHint;
  let finishDetail;
  let finishCurrent;
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip, second], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, () => new Promise((resolve) => { finishDetail = resolve; })],
      [`/videos/${secondMedia}`, (signal) => new Promise((resolve) => {
        hintSignal = signal;
        resolveHint = resolve;
      })],
      [`/videos/${thirdMedia}`, () => new Promise((resolve) => { finishCurrent = resolve; })],
    ]),
  });
  await flush();
  swipeUp(h.control('stage'));
  await flush();
  assert.equal(hintSignal?.aborted, false);
  assert.equal(h.requests.includes(`/videos/${thirdMedia}`), false);

  finishDetail({ ...second, video: third.video });
  await flush();
  assert.equal(hintSignal.aborted, true);
  assert.equal(h.requests.filter((path) => path === `/videos/${thirdMedia}`).length, 1);
  resolveHint(mp4());
  await flush();
  assert.equal(h.control('caption').textContent, clip.body);
  assert.deepEqual(h.created, ['blob:qa-clip']);

  finishCurrent(mp4());
  await flush();
  assert.equal(h.control('caption').textContent, second.body);
  assert.deepEqual(h.created, ['blob:qa-clip', 'blob:qa-clip-2']);
});

test('fresh post denial discards an already downloaded hint without creating another object URL', async () => {
  let rejectDetail;
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip, second], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, () => new Promise((_resolve, reject) => { rejectDetail = reject; })],
      [`/videos/${secondMedia}`, () => mp4()],
    ]),
  });
  await flush();
  swipeUp(h.control('stage'));
  await flush();
  assert.equal(h.requests.filter((path) => path === `/videos/${secondMedia}`).length, 1);
  assert.deepEqual(h.created, ['blob:qa-clip']);
  rejectDetail(Object.assign(new Error('not visible'), { status: 403 }));
  await flush();
  assert.equal(h.player.hidden, true);
  assert.equal(h.control('caption').textContent, '');
  assert.deepEqual(h.created, ['blob:qa-clip']);
  assert.deepEqual(h.revoked, ['blob:qa-clip']);
});

test('fresh media denial prevents playback even when the current post confirms the same path', async () => {
  let finishDetail;
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip, second], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, () => new Promise((resolve) => { finishDetail = resolve; })],
      [`/videos/${secondMedia}`, () => {
        throw Object.assign(new Error('not visible'), { status: 404 });
      }],
    ]),
  });
  await flush();
  swipeUp(h.control('stage'));
  await flush();
  assert.equal(h.control('caption').textContent, clip.body);
  assert.deepEqual(h.created, ['blob:qa-clip']);

  finishDetail(second);
  await flush();
  assert.equal(h.player.hidden, true);
  assert.equal(h.control('caption').textContent, '');
  assert.deepEqual(h.created, ['blob:qa-clip']);
  assert.deepEqual(h.revoked, ['blob:qa-clip']);
});

test('logout during navigation aborts both fresh requests and drops late responses', async () => {
  let finishDetail;
  let finishMedia;
  let detailSignal;
  let mediaSignal;
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip, second], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, (signal) => new Promise((resolve) => { detailSignal = signal; finishDetail = resolve; })],
      [`/videos/${secondMedia}`, (signal) => new Promise((resolve) => { mediaSignal = signal; finishMedia = resolve; })],
    ]),
  });
  await flush();
  swipeUp(h.control('stage'));
  await flush();
  assert.equal(detailSignal?.aborted, false);
  assert.equal(mediaSignal?.aborted, false);
  h.module.setEnabled(false);
  assert.equal(detailSignal.aborted, true);
  assert.equal(mediaSignal.aborted, true);
  finishDetail(second);
  finishMedia(mp4());
  await flush();
  assert.equal(h.control('dialog').open, false);
  assert.deepEqual(h.created, ['blob:qa-clip']);
  assert.deepEqual(h.revoked, ['blob:qa-clip']);
});

test('direct clips without a feed hint request video only after fresh detail', async () => {
  let finishDetail;
  const h = viewer(undefined, undefined, undefined, undefined, {
    pathname: `/social/clip/${secondId}`,
    routes: new Map([
      [`/posts/${secondId}`, () => new Promise((resolve) => { finishDetail = resolve; })],
      [`/videos/${secondMedia}`, () => mp4()],
    ]),
  });
  await flush();
  assert.deepEqual(h.requests, [`/posts/${secondId}`]);
  assert.deepEqual(h.created, []);
  finishDetail(second);
  await flush();
  assert.deepEqual(h.requests, [`/posts/${secondId}`, `/videos/${secondMedia}`]);
  assert.equal(h.control('caption').textContent, second.body);
});

test('a delayed detail and media fetch keep the previous frame and caption until the new clip is ready', async () => {
  let finishDetail;
  let finishMedia;
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip, second], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, () => new Promise((resolve) => { finishDetail = resolve; })],
      [`/videos/${secondMedia}`, () => new Promise((resolve) => { finishMedia = resolve; })],
    ]),
  });
  await flush();
  h.player.currentTime = 0.6;
  h.control('details').scrollTop = 28;

  h.click('next');
  assert.equal(h.player.hidden, false);
  assert.equal(h.player.src, 'blob:qa-clip');
  assert.equal(h.player.currentTime, 0.6);
  assert.equal(h.control('caption').textContent, clip.body);
  assert.equal(h.control('details').scrollTop, 28);
  assert.equal(h.control('stage').getAttribute('aria-busy'), 'true');
  assert.equal(h.control('status').textContent, 'Loading video…');
  assert.equal(h.control('share').disabled, true);
  assert.equal(h.control('original').disabled, true);
  assert.deepEqual(h.revoked, []);

  finishDetail(second);
  await flush();
  assert.equal(h.player.src, 'blob:qa-clip');
  assert.equal(h.control('caption').textContent, clip.body);
  assert.deepEqual(h.created, ['blob:qa-clip']);

  finishMedia(mp4());
  await flush();
  assert.equal(h.player.src, 'blob:qa-clip-2');
  assert.equal(h.control('caption').textContent, second.body);
  assert.equal(h.control('details').scrollTop, 0);
  assert.equal(h.control('stage').getAttribute('aria-busy'), 'false');
  assert.equal(h.control('status').textContent, '');
  assert.deepEqual(h.revoked, [], 'the previous clip stays cached for instant back-navigation');

  h.click('original');
  assert.deepEqual(h.originalPosts, [secondId]);
  assert.deepEqual(h.revoked.slice().sort(), ['blob:qa-clip', 'blob:qa-clip-2']);
});

test('rapid swipes cancel the stale target and settle on the latest clip', async () => {
  let finishSecond;
  let finishThird;
  let secondSignal;
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip, second, third], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, () => second],
      [`/videos/${secondMedia}`, (signal) => new Promise((resolve) => {
        secondSignal = signal;
        finishSecond = resolve;
      })],
      [`/posts/${thirdId}`, () => third],
      [`/videos/${thirdMedia}`, () => new Promise((resolve) => { finishThird = resolve; })],
    ]),
  });
  await flush();
  for (let i = 0; i < 4; i += 1) swipeUp(h.control('stage'));
  await flush();
  // Four swipes from the first of three clips land on the last clip; the stale
  // second-clip media fetch is aborted instead of queueing behind it.
  assert.equal(secondSignal.aborted, true, 'superseded prefetch is cancelled');
  assert.equal(h.requests.filter((path) => path === `/posts/${secondId}`).length, 1);
  assert.equal(h.requests.filter((path) => path === `/posts/${thirdId}`).length, 1);
  assert.equal(h.requests.filter((path) => path === `/videos/${thirdMedia}`).length, 1);
  assert.equal(h.control('caption').textContent, clip.body, 'previous frame stays until the latest target is ready');
  assert.equal(h.player.src, 'blob:qa-clip');
  assert.equal(h.control('stage').getAttribute('aria-busy'), 'true');
  assert.deepEqual(h.created, ['blob:qa-clip']);

  finishSecond(mp4());
  await flush();
  assert.equal(h.control('caption').textContent, clip.body, 'cancelled target must not replace the view');
  assert.deepEqual(h.created, ['blob:qa-clip']);

  finishThird(mp4());
  await flush();
  assert.equal(h.control('caption').textContent, third.body);
  assert.equal(h.player.src, 'blob:qa-clip-2');
  assert.equal(h.control('stage').getAttribute('aria-busy'), 'false');
  assert.deepEqual(h.created, ['blob:qa-clip', 'blob:qa-clip-2']);
  // The first clip is now two steps away and its object URL is released.
  assert.deepEqual(h.revoked, ['blob:qa-clip']);
});

test('closing while a rapid-swipe target loads aborts every fetch and releases only created object URLs', async () => {
  let finishSecondMedia;
  let secondMediaSignal;
  let finishThirdMedia;
  let thirdMediaSignal;
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip, second, third], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, () => second],
      [`/videos/${secondMedia}`, (signal) => new Promise((resolve) => {
        secondMediaSignal = signal;
        finishSecondMedia = resolve;
      })],
      [`/posts/${thirdId}`, () => third],
      [`/videos/${thirdMedia}`, (signal) => new Promise((resolve) => {
        thirdMediaSignal = signal;
        finishThirdMedia = resolve;
      })],
    ]),
  });
  await flush();
  swipeUp(h.control('stage'));
  swipeUp(h.control('stage'));
  await flush();
  assert.equal(secondMediaSignal.aborted, true, 'superseded target is cancelled');
  assert.equal(thirdMediaSignal.aborted, false);
  assert.deepEqual(h.revoked, [], 'prefetched blobs do not allocate object URLs');
  h.click('close');
  assert.equal(thirdMediaSignal.aborted, true, 'closing aborts the in-flight target');
  assert.deepEqual(h.revoked, ['blob:qa-clip'], 'only the visible object URL existed');
  finishSecondMedia(mp4());
  finishThirdMedia(mp4());
  await flush();
  assert.equal(h.control('caption').textContent, '');
  assert.equal(h.player.hidden, true);
  assert.equal(h.control('stage').getAttribute('aria-busy'), 'false');
  assert.deepEqual(h.created, ['blob:qa-clip'], 'late responses after close cannot allocate URLs');
});

test('a failed replacement keeps the visible clip with a retry and clears the failed swipe', async () => {
  let rejectMedia;
  let attempts = 0;
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip, second], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, () => second],
      [`/videos/${secondMedia}`, () => ++attempts === 1
        ? new Promise((_resolve, reject) => { rejectMedia = reject; }) : mp4()],
    ]),
  });
  await flush();
  swipeUp(h.control('stage'));
  swipeUp(h.control('stage'));
  await flush();
  rejectMedia(Object.assign(new Error('temporarily unavailable'), { status: 503 }));
  await flush();
  assert.equal(h.player.src, 'blob:qa-clip');
  assert.equal(h.control('caption').textContent, clip.body);
  assert.equal(h.control('retry').hidden, false);
  assert.equal(h.control('share').disabled, false);
  assert.equal(h.control('stage').getAttribute('aria-busy'), 'false');
  assert.deepEqual(h.revoked, []);

  h.click('retry');
  await flush();
  assert.equal(h.control('caption').textContent, second.body);
  assert.equal(h.control('retry').hidden, true);
  assert.equal(h.player.src, 'blob:qa-clip-2');
  assert.equal(attempts, 2);
  assert.deepEqual(h.revoked, []);
});

test('an authorization error while loading a replacement clears the visible clip and actions', async () => {
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip, second], nextCursor: null },
    routes: new Map([[`/posts/${secondId}`, () => {
      throw Object.assign(new Error('unavailable'), { status: 403 });
    }]]),
  });
  await flush();
  h.click('next');
  await flush();
  assert.equal(h.player.hidden, true);
  assert.equal(h.control('caption').textContent, '');
  assert.equal(h.control('share').disabled, true);
  assert.equal(h.control('original').disabled, true);
  assert.equal(h.control('retry').hidden, true);
  assert.deepEqual(h.revoked, ['blob:qa-clip']);
});

test('closing Shorts returns focus to its visible launcher', async () => {
  const emptyPage = () => ({ items: [], nextCursor: null });
  const header = viewer(emptyPage, undefined, 'nav-tab-shorts');
  await flush();
  assert.equal(header.control('dialog').open, true);
  header.control('dialog').dispatchEvent(new Event('cancel', { cancelable: true }));
  assert.equal(header.focusedId(), 'nav-tab-shorts');

  const feed = viewer(emptyPage);
  await flush();
  feed.click('close');
  assert.equal(feed.focusedId(), 'shorts-button');

  const hiddenFeed = viewer(emptyPage);
  await flush();
  hiddenFeed.control('button').hidden = true;
  hiddenFeed.click('close');
  assert.equal(hiddenFeed.focusedId(), 'nav-tab-shorts');
});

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

test('keyboard Share focuses and selects the manual link when OS APIs cannot share', async () => {
  const unavailable = async () => { throw new DOMException('Unavailable', 'NotAllowedError'); };
  for (const navigator of [{}, { clipboard: { writeText: unavailable } }, { share: unavailable }]) {
    const h = viewer(() => ({ items: [] }), undefined, undefined, navigator);
    await flush();
    h.control('share').focus();
    h.click('share');
    await flush();

    assert.equal(h.control('link').hidden, false);
    assert.equal(h.focusedId(), 'shorts-link');
    assert.equal(h.control('link').selectedText, clipShareUrl(postId));
  }
});

test('a late share failure preserves focus after the user tabs away', async () => {
  let rejectShare;
  const h = viewer(() => ({ items: [] }), undefined, undefined, {
    share: () => new Promise((_resolve, reject) => { rejectShare = reject; }),
  });
  await flush();
  h.control('share').focus();
  h.click('share');
  h.control('original').focus();
  rejectShare(new DOMException('Unavailable', 'NotAllowedError'));
  await flush();

  assert.equal(h.focusedId(), 'shorts-original');
  assert.equal(h.control('link').hidden, false);
  assert.equal(h.control('link').value, clipShareUrl(postId));
  assert.equal(h.control('link').selectedText, undefined);
});

test('a late share failure cannot reveal a link after closing and reopening the same clip', async () => {
  let rejectCopy;
  const h = viewer(() => ({ items: [] }), undefined, undefined, {
    clipboard: { writeText: () => new Promise((_resolve, reject) => { rejectCopy = reject; }) },
  });
  await flush();
  h.control('share').focus();
  h.click('share');
  h.click('close');
  h.click('button');
  await flush();
  assert.equal(h.control('caption').textContent, clip.body);
  rejectCopy(new DOMException('Unavailable', 'NotAllowedError'));
  await flush();

  assert.equal(h.focusedId(), 'shorts-close');
  assert.equal(h.control('link').hidden, true);
  assert.equal(h.control('link').value, '');
});

test('cancelling native Share keeps focus on Share and leaves the manual link hidden', async () => {
  const h = viewer(() => ({ items: [] }), undefined, undefined, {
    share: async () => { throw new DOMException('Cancelled', 'AbortError'); },
  });
  await flush();
  h.control('share').focus();
  h.click('share');
  await flush();

  assert.equal(h.focusedId(), 'shorts-share');
  assert.equal(h.control('link').hidden, true);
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
        setAttribute() {}, getAttribute() { return null; }, focus() {}, showModal() { this.open = true; }, close() { this.open = false; },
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

test('continues pagination across zero-eligible pages while nextCursor exists instead of showing empty', async () => {
  const idValid = '99999999-9999-9999-9999-999999999999';
  const idMedia = '88888888-8888-8888-8888-888888888888';
  const validClip = {
    id: idValid,
    author: { displayName: 'QA Author' },
    body: 'Clip on page 2',
    video: { durationMs: 12000, mimeType: 'video/mp4', url: `/api/v1/feed/videos/${idMedia}` },
  };
  const h = viewer(
    (cursor) => (cursor === 'cursor-page-2'
      ? { items: [validClip], nextCursor: null }
      : { items: [], nextCursor: null }),
    undefined,
    undefined,
    undefined,
    {
      firstPage: { items: [{ id: 'skip-me', body: 'not a short' }], nextCursor: 'cursor-page-2' },
      routes: new Map([
        [`/posts/${idValid}`, () => validClip],
        [`/videos/${idMedia}`, () => mp4()],
      ]),
    },
  );
  h.click('button');
  await flush();
  assert.equal(h.control('caption').textContent, 'Clip on page 2');
  assert.equal(h.player.hidden, false);
});

test('custom Reels controls toggle mute, pause/play on stage tap, scrub progress, and expand caption', async () => {
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip, second], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, () => second],
      [`/videos/${secondMedia}`, () => mp4()],
    ]),
  });
  let paused = false;
  h.player.duration = 10;
  h.player.currentTime = 2;
  Object.defineProperty(h.player, 'paused', { get: () => paused, configurable: true });
  h.player.pause = () => { paused = true; h.player.dispatchEvent(new Event('pause')); };
  h.player.play = async () => { paused = false; h.player.dispatchEvent(new Event('play')); };
  await flush();

  assert.equal(h.control('avatar').textContent, 'Q');
  assert.equal(h.control('counter').textContent, '1 / 2');
  assert.equal(h.control('counter').hidden, false);
  assert.equal(h.control('mute').getAttribute('data-muted'), 'true');
  assert.equal(h.control('mute').disabled, false);

  h.control('mute').dispatchEvent(new Event('click'));
  assert.equal(h.player.muted, false);
  assert.equal(h.control('mute').getAttribute('data-muted'), 'false');

  h.control('stage').dispatchEvent(new Event('click'));
  assert.equal(paused, true);
  assert.equal(h.control('stage').getAttribute('data-paused'), 'true');
  assert.equal(h.control('play-indicator').hidden, false);

  h.control('stage').dispatchEvent(new Event('click'));
  await flush();
  assert.equal(paused, false);
  assert.equal(h.control('play-indicator').hidden, true);

  h.player.dispatchEvent(new Event('timeupdate'));
  assert.equal(h.control('progress-bar').hidden, false);
  assert.equal(h.control('progress-bar').getAttribute('aria-valuenow'), '20');
  assert.equal(h.control('time').textContent, '0:02 / 0:10');

  h.control('progress-bar').getBoundingClientRect = () => ({ left: 100, width: 200 });
  h.control('progress-bar').dispatchEvent(Object.assign(new Event('click'), { clientX: 250 }));
  assert.equal(h.player.currentTime, 7.5);
  assert.equal(h.control('progress-bar').getAttribute('aria-valuenow'), '75');

  h.control('caption').dispatchEvent(new Event('click'));
  assert.equal(h.control('details').getAttribute('data-expanded'), 'true');
  h.control('caption').dispatchEvent(new Event('click'));
  assert.equal(h.control('details').getAttribute('data-expanded'), 'false');
});

test('W-5: Shorts mute toggle exposes its action label without a contradictory aria-pressed state', async () => {
  const h = viewer(undefined, () => clip, undefined, undefined, {
    firstPage: { items: [clip], nextCursor: null },
  });
  await flush();
  const mute = h.control('mute');
  assert.equal(mute.getAttribute('data-muted'), 'true');
  assert.equal(mute.getAttribute('aria-label'), 'Unmute audio');
  assert.equal(mute.getAttribute('aria-pressed'), null, 'muted toggle must not announce pressed/unmute together');
  mute.dispatchEvent(new Event('click'));
  assert.equal(mute.getAttribute('data-muted'), 'false');
  assert.equal(mute.getAttribute('aria-label'), 'Mute audio');
  assert.equal(mute.getAttribute('aria-pressed'), null);
  h.module.setLanguage('vi');
  assert.equal(mute.getAttribute('aria-label'), 'Tắt tiếng');
  assert.equal(mute.getAttribute('aria-pressed'), null);
  h.module.setLanguage('en');
  mute.dispatchEvent(new Event('click'));
  assert.equal(mute.getAttribute('data-muted'), 'true');
  assert.equal(mute.getAttribute('aria-label'), 'Unmute audio');
  assert.equal(mute.getAttribute('aria-pressed'), null);
});

test('Shorts keeps comments drawer closed and unloaded until user opens comments', async () => {
  const clipWithCount = { ...clip, commentCount: 3 };
  let commentFetchCount = 0;
  const h = viewer(undefined, () => clipWithCount, undefined, undefined, {
    firstPage: { items: [clipWithCount], nextCursor: null },
    routes: new Map([
      [`/posts/${postId}/comments?limit=20`, () => {
        commentFetchCount += 1;
        return {
          items: [{ id: '1', author: { displayName: 'Minh' }, body: 'Hay quá!', createdAt: '2026-12-10T10:00:00Z' }],
          nextCursor: null,
        };
      }],
    ]),
  });
  await flush();

  // Comments stay closed and unfetched by default (TikTok view)
  assert.equal(h.control('dialog').getAttribute('data-comments-open'), 'false');
  assert.equal(h.control('comments-drawer').hidden, true);
  assert.equal(h.control('comments').getAttribute('aria-expanded'), 'false');
  assert.equal(commentFetchCount, 0);

  // Clicking comments opens the drawer & lazily loads comments
  await openCommentsDrawer(h);
  assert.equal(h.control('dialog').getAttribute('data-comments-open'), 'true');
  assert.equal(h.control('comments-drawer').hidden, false);
  assert.equal(h.control('comments').getAttribute('aria-expanded'), 'true');
  assert.equal(commentFetchCount, 1);

  // Clicking drawer close collapses back to compact TikTok player and returns focus
  h.control('comments-close').dispatchEvent(new Event('click'));
  assert.equal(h.control('dialog').getAttribute('data-comments-open'), 'false');
  assert.equal(h.control('comments-drawer').hidden, true);
});

test('Escape closes an open Shorts comments drawer before closing the dialog', async () => {
  const clipWithCount = { ...clip, commentCount: 2 };
  const h = viewer(undefined, () => clipWithCount, undefined, undefined, {
    firstPage: { items: [clipWithCount], nextCursor: null },
    routes: new Map([
      [`/posts/${postId}/comments?limit=20`, () => ({ items: [], nextCursor: null })],
    ]),
  });
  await flush();

  await openCommentsDrawer(h);
  assert.equal(h.control('dialog').getAttribute('data-comments-open'), 'true');
  assert.equal(h.control('dialog').open, true);

  // First Escape closes only the comments drawer and returns focus to the comments rail button
  h.control('dialog').dispatchEvent(new Event('cancel', { cancelable: true }));
  assert.equal(h.control('dialog').getAttribute('data-comments-open'), 'false');
  assert.equal(h.control('comments-drawer').hidden, true);
  assert.equal(h.control('dialog').open, true);
  assert.equal(h.focusedId(), 'shorts-comments');

  // Second Escape closes the Shorts dialog and restores trigger focus
  h.control('dialog').dispatchEvent(new Event('cancel', { cancelable: true }));
  assert.equal(h.control('dialog').open, false);
  assert.equal(h.focusedId(), 'shorts-button');
});

test('UX-01/UX-07: m/Arrows inside comments drawer do not mute or switch clip, and caption toggles via keyboard', async () => {
  const nextClip = { ...clip, id: '99999999-9999-4999-8999-999999999999', caption: 'Clip 2' };
  const clipWithComments = { ...clip, commentCount: 1, caption: 'Long caption here' };
  const h = viewer(undefined, (id) => (id === nextClip.id ? nextClip : clipWithComments), undefined, undefined, {
    firstPage: { items: [clipWithComments, nextClip], nextCursor: null },
    routes: new Map([
      [`/posts/${postId}/comments?limit=20`, () => ({ items: [], nextCursor: null })],
    ]),
  });
  await flush();

  // UX-07: Enter / Space on caption toggles expansion & aria-expanded
  const caption = h.control('caption');
  assert.equal(caption.getAttribute('aria-expanded'), 'false');
  caption.dispatchEvent(Object.assign(new Event('keydown', { bubbles: true, cancelable: true }), { key: 'Enter' }));
  assert.equal(h.control('details').getAttribute('data-expanded'), 'true');
  assert.equal(caption.getAttribute('aria-expanded'), 'true');
  caption.dispatchEvent(Object.assign(new Event('keydown', { bubbles: true, cancelable: true }), { key: ' ' }));
  assert.equal(h.control('details').getAttribute('data-expanded'), 'false');
  assert.equal(caption.getAttribute('aria-expanded'), 'false');

  // UX-01: Typing 'm' or ArrowDown inside comment input does not mute or change clip
  await openCommentsDrawer(h);
  const commentInput = h.control('comment-input');
  h.control('mute').dispatchEvent(new Event('click'));
  assert.equal(h.player.muted, false);
  const mEvt = Object.assign(new Event('keydown', { bubbles: true, cancelable: true }), { key: 'm' });
  Object.defineProperty(mEvt, 'target', { value: commentInput });
  let prevented = false;
  mEvt.preventDefault = () => { prevented = true; };
  h.control('dialog').dispatchEvent(mEvt);
  assert.equal(prevented, false);
  assert.equal(h.player.muted, false);

  const downEvt = Object.assign(new Event('keydown', { bubbles: true, cancelable: true }), { key: 'ArrowDown' });
  Object.defineProperty(downEvt, 'target', { value: commentInput });
  h.control('dialog').dispatchEvent(downEvt);
  await flush();
  assert.equal(h.control('author').textContent, clipWithComments.author.displayName);
});

test('W-L2: keyboard activation on #shorts-details toggles the caption without bubbling to play/pause', async () => {
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip], nextCursor: null },
  });
  await flush();
  const details = h.control('details');
  assert.equal(details.getAttribute('data-expanded'), 'false');
  let stopped = false;
  details.dispatchEvent(Object.assign(new Event('keydown'), {
    key: ' ',
    stopPropagation: () => { stopped = true; },
  }));
  assert.equal(stopped, true, 'details keydown must stop propagation so Space cannot toggle playback');
  assert.equal(details.getAttribute('data-expanded'), 'true', 'Space on details expands the caption');
  // The dialog-level play/pause guard must also exclude #shorts-details explicitly.
  const source = readFileSync(new URL('../../site/social/social-short-videos.js', import.meta.url), 'utf8');
  assert.match(source, /#shorts-caption, #shorts-details/);
});

test('late comments from the previous Short cannot replace the current drawer', async () => {
  let finishFirst;
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip, second], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, () => second],
      [`/videos/${secondMedia}`, () => mp4()],
      [`/posts/${postId}/comments?limit=20`, () => new Promise(resolve => { finishFirst = resolve; })],
      [`/posts/${secondId}/comments?limit=20`, () => ({ items: [{ id: 'new', body: 'Second' }] })],
    ]),
  });
  const list = h.control('comments-list');
  list.replaceChildren = (...nodes) => { list.children = nodes; };
  list.append = (...nodes) => { list.children.push(...nodes); };
  await flush();
  await openCommentsDrawer(h);
  assert.ok(finishFirst);
  h.click('next');
  await flush();
  assert.equal(h.control('caption').textContent, second.body);
  assert.equal(list.children.length, 1);
  const current = list.children[0];
  finishFirst({ items: [{ id: 'old', body: 'First' }] });
  await flush();
  assert.equal(list.children.length, 1);
  assert.equal(list.children[0], current);
});

test('W-L3: switching clips resets heart/comment pending state and clears the carried-over comment draft', async () => {
  let releaseHeart;
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip, second], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, () => second],
      [`/videos/${secondMedia}`, () => mp4()],
      [`/posts/${postId}/reactions/${encodeURIComponent('❤️')}`, () => new Promise((resolve) => {
        releaseHeart = () => resolve({ reactions: [{ emoji: '❤️', count: 1, mine: true }] });
      })],
    ]),
  });
  await flush();
  const openTray = () => {
    h.control('stage').dispatchEvent(Object.assign(new Event('keydown'), { key: 'ArrowDown' }));
    return h.control('dialog').tray;
  };
  assert.equal(h.control('reactions').hidden, true);
  const heartBtn = openTray().children.find(button => button.dataset.emoji === '❤️');
  const commentInput = h.control('comment-input');
  commentInput.value = 'draft note';
  heartBtn.dispatchEvent(new Event('click'));
  assert.ok(releaseHeart);
  assert.equal(openTray(), null, 'cannot choose another reaction while the request is pending');

  h.click('next'); // switch to the second clip while the heart request is still pending
  await flush();
  assert.equal(h.control('caption').textContent, second.body);
  const secondTray = openTray();
  assert.ok(secondTray, 'clip switch must allow reactions on the new clip');
  assert.equal(commentInput.value, '', 'clip switch must clear the carried-over comment draft');

  releaseHeart?.(); // stale response from the previous clip arrives late
  await flush();
  assert.equal(h.control('reactions').hidden, true, 'stale heart response must not touch the new clip');
  assert.equal(h.control('dialog').tray, secondTray);
  assert.equal(h.control('caption').textContent, second.body);
});

test('short videos accept video/mp4 responses carrying codec MIME parameters', async () => {
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [second], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, () => second],
      [`/videos/${secondMedia}`, () => new Blob(['clip'], { type: 'video/mp4; codecs="avc1.42E01E, mp4a.40.2"' })],
    ]),
  });
  await flush();
  await flush();
  assert.equal(h.created.length, 1);
  assert.equal(h.control('caption').textContent, second.body);
});

test('Shorts caption toggle, author profile trigger, and Follow button sync state cleanly', async () => {
  const authorId = '44444444-4444-4444-4444-444444444444';
  const myId = '99999999-9999-9999-9999-999999999999';
  const longBody = 'Line one of caption.\nLine two keeps explaining something meaningful and exceeds seventy two characters easily.';
  const richClip = { ...clip, author: { id: authorId, displayName: 'Nhịp Sống Chậm' }, body: longBody };
  const profileCalls = [];
  const followSyncCalls = [];
  const calls = [];
  const h = viewer(undefined, () => richClip, undefined, undefined, {
    firstPage: { items: [richClip], nextCursor: null },
    onRequest: (path, opts) => calls.push({ path, method: opts?.method || 'GET' }),
    routes: new Map([
      [`/authors/${authorId}/follow`, (_sig, opts) => ({
        authorId,
        following: opts?.method === 'PUT',
        followerCount: opts?.method === 'PUT' ? 12 : 11,
      })],
    ]),
    options: {
      viewerId: () => myId,
      getAuthorFollowState: async () => false,
      openAuthorProfile: (id, name, trigger) => profileCalls.push({ id, name, trigger }),
      onFollowChanged: (id, res) => followSyncCalls.push({ id, res }),
    },
  });
  await flush();
  await flush();

  // Caption starts collapsed and toggles with button or caption click
  const details = h.control('details');
  const toggleBtn = h.control('caption-toggle');
  assert.equal(details.getAttribute('data-expanded'), 'false');
  assert.equal(toggleBtn.hidden, false);
  assert.equal(toggleBtn.textContent, 'Show more');
  toggleBtn.dispatchEvent(new Event('click'));
  assert.equal(details.getAttribute('data-expanded'), 'true');
  assert.equal(toggleBtn.textContent, 'Show less');
  h.control('caption').dispatchEvent(new Event('click'));
  assert.equal(details.getAttribute('data-expanded'), 'false');

  // Follow button toggles PUT -> DELETE and syncAuthorFollow updates externally
  const followBtn = h.control('follow');
  assert.equal(followBtn.hidden, false);
  assert.equal(followBtn.getAttribute('aria-pressed'), 'false');
  followBtn.dispatchEvent(new Event('click'));
  await flush();
  assert.equal(followBtn.getAttribute('aria-pressed'), 'true');
  assert.equal(followBtn.textContent, 'Following');
  assert.equal(calls.filter((c) => c.path === `/authors/${authorId}/follow` && c.method === 'PUT').length, 1);
  assert.equal(followSyncCalls.length, 1);

  h.module.syncAuthorFollow(authorId, false);
  assert.equal(followBtn.getAttribute('aria-pressed'), 'false');
  assert.equal(followBtn.textContent, 'Follow');

  // Author trigger pauses video and opens profile
  h.player.paused = false;
  h.click('author-button');
  assert.equal(profileCalls.length, 1);
  assert.equal(profileCalls[0].id, authorId);
  assert.equal(profileCalls[0].name, 'Nhịp Sống Chậm');
});

test('Shorts like rail, dblclick burst idempotency, wheel navigation, and Following tab', async () => {
  const authorId = '55555555-5555-5555-5555-555555555555';
  const richFirst = { ...clip, author: { id: authorId, displayName: 'Creator One' }, reactions: [] };
  const richSecond = { ...second, author: { id: authorId, displayName: 'Creator One' }, reactions: [] };
  const calls = [];
  let likedState = false;
  const h = viewer(undefined, () => richFirst, undefined, undefined, {
    firstPage: { items: [richFirst, richSecond], nextCursor: null },
    onRequest: (path, opts) => calls.push({ path, method: opts?.method || 'GET' }),
    routes: new Map([
      [`/posts/${secondId}`, () => richSecond],
      [`/videos/${secondMedia}`, () => mp4()],
      [`/posts/${postId}/reactions/${encodeURIComponent('❤️')}`, (_sig, opts) => {
        likedState = opts?.method === 'PUT';
        return { reactions: likedState ? [{ emoji: '❤️', count: 1, mine: true }] : [] };
      }],
      ['/posts?media=SHORT_VIDEO&limit=12&following=true', () => ({ items: [richSecond], nextCursor: null })],
    ]),
  });
  await flush();
  await flush();

  // Double click adds ❤️ and opens burst; repeated double click keeps ❤️ (addOnly)
  h.control('stage').dispatchEvent(new Event('dblclick'));
  await flush();
  assert.equal(h.control('burst').hidden, false);
  assert.equal(h.control('like').getAttribute('aria-pressed'), 'true');
  assert.equal(h.control('like-icon').getAttribute('hidden'), '');
  assert.equal(h.control('like-emoji').hidden, false);
  const putCountBefore = calls.filter((c) => c.path.includes('/reactions/')).length;
  h.control('stage').dispatchEvent(new Event('dblclick'));
  await flush();
  assert.equal(calls.filter((c) => c.path.includes('/reactions/')).length, putCountBefore);

  // Like button unlikes
  h.click('like');
  await flush();
  assert.equal(h.control('like').getAttribute('aria-pressed'), 'false');

  // Wheel down switches to second clip
  h.control('stage').dispatchEvent(Object.assign(new Event('wheel'), { deltaY: 120, deltaX: 0 }));
  await flush();
  assert.equal(h.control('caption').textContent, second.body);

  // Following tab loads filtered Shorts stream
  h.click('tab-following');
  await flush();
  assert.ok(h.requests.includes('/posts?media=SHORT_VIDEO&limit=12&following=true'));
  assert.equal(h.control('tab-following').getAttribute('aria-selected'), 'true');
});

test('Shorts comments drawer links commenter to author profile and deletes own comment', async () => {
  const authorId = '66666666-6666-6666-6666-666666666666';
  const commentAuthorId = '77777777-7777-7777-7777-777777777777';
  const commentId = 'cccccccc-1111-2222-3333-444444444444';
  const clipWithComments = { ...clip, author: { id: authorId, displayName: 'Clip Owner' }, commentCount: 1 };
  const profileCalls = [];
  const deletes = [];
  const h = viewer(undefined, () => clipWithComments, undefined, undefined, {
    firstPage: { items: [clipWithComments], nextCursor: null },
    onRequest: (path, opts) => {
      if (opts?.method === 'DELETE') deletes.push(path);
    },
    routes: new Map([
      [`/posts/${postId}/comments?limit=20`, () => ({
        items: [{
          id: commentId,
          author: { id: commentAuthorId, displayName: 'Commenter A' },
          body: 'Nice clip',
          mine: true,
          createdAt: '2026-12-17T03:00:00Z',
        }],
        nextCursor: null,
      })],
      [`/comments/${commentId}`, () => ({})],
    ]),
    options: {
      openAuthorProfile: (id, name, trigger) => profileCalls.push({ id, name, trigger }),
    },
  });
  const listEl = h.control('comments-list');
  listEl.children = [];
  listEl.replaceChildren = (...nodes) => { listEl.children = nodes; };
  listEl.append = (...nodes) => { listEl.children.push(...nodes); };
  await flush();
  await flush();

  await openCommentsDrawer(h);
  assert.equal(listEl.children.length, 1);
  const item = listEl.children[0];
  const findByClass = (root, cls) => {
    if (!root) return null;
    if (root.className === cls) return root;
    for (const child of root.children || []) {
      const found = findByClass(child, cls);
      if (found) return found;
    }
    return null;
  };
  const authorBtn = findByClass(item, 'shorts-comment-author-btn');
  assert.ok(authorBtn, 'comment author should be clickable to open profile');
  authorBtn.dispatchEvent(new Event('click'));
  assert.equal(profileCalls.length, 1);
  assert.equal(profileCalls[0].id, commentAuthorId);

  const delBtn = findByClass(item, 'shorts-comment-delete');
  assert.ok(delBtn, 'own comment should expose delete button');
  delBtn.focus();
  delBtn.dispatchEvent(new Event('click'));
  await flush();
  assert.deepEqual(deletes, [`/comments/${commentId}`]);
  assert.equal(listEl.children.length, 0);
  assert.equal(h.focusedId(), 'shorts-comment-input', 'deleting focused comment moves focus to comment input');
});

test('Shorts comment report action uses the injected report flow with the clicked trigger', async () => {
  const commentAuthorId = '77777777-7777-7777-7777-777777777777';
  const commentId = 'cccccccc-1111-2222-3333-444444444444';
  const clipWithComments = { ...clip, commentCount: 1 };
  const reportCalls = [];
  const h = viewer(undefined, () => clipWithComments, undefined, undefined, {
    firstPage: { items: [clipWithComments], nextCursor: null },
    routes: new Map([
      [`/posts/${postId}/comments?limit=20`, () => ({
        items: [{
          id: commentId,
          author: { id: commentAuthorId, displayName: 'Commenter B' },
          body: 'Report me',
          mine: false,
          createdAt: '2026-12-17T03:00:00Z',
          reactions: [],
        }],
        nextCursor: null,
      })],
    ]),
    options: {
      openReport: (id, trigger) => reportCalls.push({ id, trigger }),
    },
  });
  const listEl = h.control('comments-list');
  listEl.children = [];
  listEl.replaceChildren = (...nodes) => { listEl.children = nodes; };
  listEl.append = (...nodes) => { listEl.children.push(...nodes); };
  await flush();
  await flush();
  await openCommentsDrawer(h);
  await flush();
  const findByClass = (root, cls) => {
    if (!root) return null;
    if (root.className === cls) return root;
    for (const child of root.children || []) {
      const found = findByClass(child, cls);
      if (found) return found;
    }
    return null;
  };
  const reportBtn = findByClass(listEl.children[0], 'shorts-comment-report');
  assert.ok(reportBtn, 'non-own comment should expose a report button');
  assert.equal(reportBtn.textContent, 'Report');
  assert.equal(reportBtn.getAttribute('aria-label'), 'Report comment by Commenter B');
  reportBtn.dispatchEvent(new Event('click'));
  assert.equal(reportCalls.length, 1);
  assert.equal(reportCalls[0].id, commentId);
  assert.equal(reportCalls[0].trigger, reportBtn);
});

test('W-1: Shorts comment input keeps text typed while the previous comment POST is in flight', async () => {
  let releasePost;
  const h = viewer(undefined, () => clip, undefined, undefined, {
    firstPage: { items: [clip], nextCursor: null },
    routes: new Map([
      [`/posts/${postId}/comments?limit=20`, () => ({ items: [], nextCursor: null })],
      [`/posts/${postId}/comments`, (_signal, opts) => new Promise((resolve) => {
        releasePost = () => resolve({
          id: 'sent-comment-1',
          author: { displayName: 'QA Author' },
          body: opts?.body?.body,
        });
      })],
    ]),
  });
  await flush();
  await openCommentsDrawer(h);
  const input = h.control('comment-input');
  input.value = 'first comment';
  h.control('comment-form').dispatchEvent(new Event('submit', { cancelable: true }));
  await flush();
  assert.equal(typeof releasePost, 'function', 'comment POST should be pending');
  input.value = 'second comment typed during send';
  releasePost();
  await flush();
  assert.equal(input.value, 'second comment typed during send', 'draft typed during the pending POST must survive');
});

test('W-1: Shorts comment input still clears after an untouched successful send', async () => {
  let releasePost;
  const h = viewer(undefined, () => clip, undefined, undefined, {
    firstPage: { items: [clip], nextCursor: null },
    routes: new Map([
      [`/posts/${postId}/comments?limit=20`, () => ({ items: [], nextCursor: null })],
      [`/posts/${postId}/comments`, () => new Promise((resolve) => {
        releasePost = () => resolve({ id: 'sent-comment-2', author: { displayName: 'QA Author' } });
      })],
    ]),
  });
  await flush();
  await openCommentsDrawer(h);
  const input = h.control('comment-input');
  input.value = '  quick comment  ';
  h.control('comment-form').dispatchEvent(new Event('submit', { cancelable: true }));
  await flush();
  assert.equal(typeof releasePost, 'function', 'comment POST should be pending');
  assert.equal(input.value, '  quick comment  ');
  releasePost();
  await flush();
  assert.equal(input.value, '', 'untouched input clears once the send succeeds');
});

test('W-2: a failed Shorts comment delete restores focus to the re-enabled delete button', async () => {
  const authorId = '66666666-6666-6666-6666-666666666666';
  const commentAuthorId = '77777777-7777-7777-7777-777777777777';
  const commentId = 'cccccccc-1111-2222-3333-444444444444';
  const clipWithComments = { ...clip, author: { id: authorId, displayName: 'Clip Owner' }, commentCount: 1 };
  const h = viewer(undefined, () => clipWithComments, undefined, undefined, {
    firstPage: { items: [clipWithComments], nextCursor: null },
    routes: new Map([
      [`/posts/${postId}/comments?limit=20`, () => ({
        items: [{
          id: commentId,
          author: { id: commentAuthorId, displayName: 'Commenter A' },
          body: 'Nice clip',
          mine: true,
          createdAt: '2026-12-17T03:00:00Z',
        }],
        nextCursor: null,
      })],
      [`/comments/${commentId}`, () => Promise.reject(new Error('delete failed'))],
    ]),
  });
  const listEl = h.control('comments-list');
  listEl.children = [];
  listEl.replaceChildren = (...nodes) => { listEl.children = nodes; };
  listEl.append = (...nodes) => { listEl.children.push(...nodes); };
  await flush();
  await flush();
  await openCommentsDrawer(h);
  await flush();
  const findByClass = (root, cls) => {
    if (!root) return null;
    if (root.className === cls) return root;
    for (const child of root.children || []) {
      const found = findByClass(child, cls);
      if (found) return found;
    }
    return null;
  };
  const delBtn = findByClass(listEl.children[0], 'shorts-comment-delete');
  assert.ok(delBtn, 'own comment should expose delete button');
  delBtn.focus();
  assert.equal(h.activeElement(), delBtn);
  delBtn.dispatchEvent(new Event('click'));
  await flush();
  await flush();
  assert.equal(delBtn.disabled, false, 'failed delete re-enables the trigger');
  assert.equal(h.activeElement(), delBtn, 'failed delete restores focus to the delete button');
});

test('Shorts clears cached followStates and drops stale hydration on session disable/switch', async () => {
  const authorId = '88888888-8888-8888-8888-888888888888';
  const userA = '11111111-1111-1111-1111-111111111111';
  const userB = '22222222-2222-2222-2222-222222222222';
  let activeUser = userA;
  let resolveSlowHydration;
  let hydrationCount = 0;
  const clipByAuthor = { ...clip, author: { id: authorId, displayName: 'Creator X' } };
  const h = viewer(undefined, () => clipByAuthor, undefined, undefined, {
    firstPage: { items: [clipByAuthor], nextCursor: null },
    options: {
      viewerId: () => activeUser,
      getAuthorFollowState: () => {
        hydrationCount += 1;
        if (hydrationCount === 1) {
          return new Promise((resolve) => { resolveSlowHydration = resolve; });
        }
        return Promise.resolve(false);
      },
    },
  });
  await flush();
  await flush();
  assert.equal(hydrationCount, 1);

  // User A logs out while follow hydration is in-flight; resolve late with true
  h.module.setEnabled(false);
  resolveSlowHydration(true);
  await flush();

  // User B signs in -> must NOT inherit User A's late true response
  activeUser = userB;
  h.module.setEnabled(true);
  h.control('button').dispatchEvent(new Event('click'));
  await flush();
  await flush();
  await flush();
  assert.equal(hydrationCount, 2);
  assert.equal(h.control('follow').getAttribute('aria-pressed'), 'false');
});

test('Shorts like and follow preserve focus with aria-busy, sync on early step, and surface failures', async () => {
  const authorId = '99999999-9999-4999-8999-999999999999';
  const clipA = { ...clip, author: { id: authorId, displayName: 'Creator A' }, reactions: [] };
  const clipB = { ...second, author: { id: authorId, displayName: 'Creator A' }, reactions: [] };
  const syncedReactions = [];
  let resolveLikeA;
  const h = viewer(
    undefined,
    () => clipA,
    undefined,
    undefined,
    {
      firstPage: { items: [clipA, clipB], nextCursor: null },
      options: {
        viewerId: () => '11111111-1111-4111-8111-111111111111',
        getAuthorFollowState: async () => false,
        onReactionsChanged: (id, reactions) => syncedReactions.push({ id, reactions }),
      },
      routes: new Map([
        [`/posts/${secondId}`, () => clipB],
        [`/videos/${secondMedia}`, () => new Blob(['clip2'], { type: 'video/mp4' })],
        [`/posts/${postId}/reactions/${encodeURIComponent('👍')}`, () => new Promise((resolve) => {
          resolveLikeA = () => resolve({ reactions: [{ emoji: '👍', count: 1, mine: true }] });
        })],
        [`/posts/${secondId}/reactions/${encodeURIComponent('👍')}`, () => {
          throw Object.assign(new Error('server error'), { status: 500 });
        }],
        [`/authors/${authorId}/follow`, () => {
          throw Object.assign(new Error('server error'), { status: 500 });
        }],
      ]),
    },
  );
  await flush();
  await flush();

  // Focus & click Like -> remains focusable (disabled=false, aria-busy='true') while request is in flight
  h.control('like').focus();
  h.click('like');
  assert.equal(h.control('like').disabled, false);
  assert.equal(h.control('like').getAttribute('aria-busy'), 'true');
  assert.equal(h.focusedId(), 'shorts-like');

  // Step to second clip before pending reaction resolves -> callback STILL syncs clipA reactions to feed
  h.click('next');
  await flush();
  assert.equal(h.control('caption').textContent, clipB.body);
  resolveLikeA();
  await flush();
  assert.equal(syncedReactions.length, 1);
  assert.equal(syncedReactions[0].id, postId);

  // Failing like surfaces reactionFailed error in #shorts-status while preserving focus
  h.control('like').focus();
  h.click('like');
  await flush();
  assert.equal(h.focusedId(), 'shorts-like');
  assert.equal(h.control('like').getAttribute('aria-busy'), 'false');
  assert.equal(h.control('status').textContent, 'Could not update reaction.');

  // Failing follow surfaces followFailed error in #shorts-status
  h.control('follow').focus();
  h.click('follow');
  await flush();
  assert.equal(h.focusedId(), 'shorts-follow');
  assert.equal(h.control('follow').getAttribute('aria-busy'), 'false');
  assert.equal(h.control('status').textContent, 'Could not update follow status.');
});

test('Shorts feed tablist handles ArrowRight, ArrowLeft, End, and Home cleanly', async () => {
  const h = viewer(undefined, () => clip, undefined, undefined, {
    firstPage: { items: [clip], nextCursor: null },
  });
  await flush();

  const feedTabs = h.control('feed-tabs');
  h.control('tab-foryou').focus();
  feedTabs.dispatchEvent(Object.assign(new Event('keydown'), { key: 'ArrowRight' }));
  await flush();
  assert.equal(h.control('tab-following').getAttribute('aria-selected'), 'true');
  assert.equal(h.focusedId(), 'shorts-tab-following');

  // Pressing ArrowLeft on Following must move back to For you
  feedTabs.dispatchEvent(Object.assign(new Event('keydown'), { key: 'ArrowLeft' }));
  await flush();
  assert.equal(h.control('tab-foryou').getAttribute('aria-selected'), 'true');
  assert.equal(h.focusedId(), 'shorts-tab-foryou');

  feedTabs.dispatchEvent(Object.assign(new Event('keydown'), { key: 'End' }));
  await flush();
  assert.equal(h.control('tab-following').getAttribute('aria-selected'), 'true');

  feedTabs.dispatchEvent(Object.assign(new Event('keydown'), { key: 'Home' }));
  await flush();
  assert.equal(h.control('tab-foryou').getAttribute('aria-selected'), 'true');
});

function makeClipSet(count) {
  const ids = [];
  const rows = [];
  const media = [];
  for (let i = 1; i <= count; i += 1) {
    const suffix = String(i).padStart(12, '0');
    const id = `0000000${i}-1111-4111-8111-${suffix}`;
    const mid = `aaaaaaaa-2222-4222-8222-${suffix}`;
    ids.push(id);
    media.push(`/videos/${mid}`);
    rows.push({
      id,
      author: { displayName: `Creator ${i}` },
      body: `Caption ${i}`,
      video: { durationMs: 3000, mimeType: 'video/mp4', url: `/api/v1/feed/videos/${mid}` },
    });
  }
  return { ids, rows, media };
}

function clipRoutes(set, { pending = false } = {}) {
  const byId = new Map(set.rows.map((row) => [row.id, row]));
  const routes = new Map();
  const detailSignals = {};
  const mediaSignals = {};
  const resolvers = [];
  for (let i = 0; i < set.rows.length; i += 1) {
    const row = set.rows[i];
    const detailKey = `/posts/${row.id}`;
    const mediaKey = set.media[i];
    if (!pending) {
      routes.set(detailKey, () => row);
      routes.set(mediaKey, () => new Blob([`clip-${i + 1}`], { type: 'video/mp4' }));
      continue;
    }
    routes.set(detailKey, (signal) => {
      detailSignals[i + 1] = signal;
      return new Promise((resolve) => resolvers.push({ clip: i + 1, resolve: () => resolve(row) }));
    });
    routes.set(mediaKey, (signal) => {
      mediaSignals[i + 1] = signal;
      return new Promise((resolve) => resolvers.push({
        clip: i + 1,
        resolve: () => resolve(new Blob([`clip-${i + 1}`], { type: 'video/mp4' })),
      }));
    });
  }
  const finish = (n) => {
    for (const item of resolvers.filter((entry) => entry.clip === n)) item.resolve();
  };
  return { byId, routes, detailSignals, mediaSignals, finish };
}

test('prefetch stays inside the bounded active/adjacent window and evicts old object URLs', async () => {
  const set = makeClipSet(5);
  const fixture = clipRoutes(set);
  const h = viewer(undefined, () => set.rows[0], undefined, undefined, {
    firstPage: { items: set.rows, nextCursor: null },
    routes: fixture.routes,
  });
  const count = (path) => h.requests.filter((entry) => entry === path).length;
  const arrowDown = () => h.control('dialog').dispatchEvent(
    Object.assign(new Event('keydown', { bubbles: true, cancelable: true }), { key: 'ArrowDown' }),
  );
  await flush();
  assert.equal(count(`/posts/${set.ids[0]}`), 1);
  assert.equal(count(set.media[0]), 1);
  assert.equal(count(`/posts/${set.ids[1]}`), 0, 'next clip waits for playback + idle delay');
  assert.equal(count(set.media[1]), 0);
  h.runTimers(250);
  await flush();

  // Active clip 1 + next clip 2 only; nothing beyond the adjacent window.
  for (let i = 1; i <= 2; i += 1) {
    assert.equal(count(`/posts/${set.ids[i - 1]}`), 1, `detail ${i} prefetched once`);
    assert.equal(count(set.media[i - 1]), 1, `media ${i} prefetched once`);
  }
  assert.equal(count(`/posts/${set.ids[2]}`), 0, 'clip 3 must wait until clip 2 is active');
  assert.equal(h.created.length, 1, 'only the active clip allocates an object URL');
  assert.equal(h.player.src, 'blob:qa-clip');
  assert.equal(h.player.getAttribute('preload'), 'auto');

  // Unrelated renders must not restart or duplicate prefetch requests.
  h.click('mute');
  h.player.dispatchEvent(new Event('volumechange'));
  await flush();
  assert.equal(count(`/posts/${set.ids[1]}`), 1);
  assert.equal(count(set.media[1]), 1);

  // Clip 2 is already warm: switching happens synchronously without a loading state.
  arrowDown();
  assert.equal(h.control('caption').textContent, 'Caption 2');
  assert.equal(h.player.src, 'blob:qa-clip-2');
  assert.equal(h.control('stage').getAttribute('aria-busy'), 'false');
  assert.equal(h.control('status').textContent, '');
  assert.equal(count(`/posts/${set.ids[1]}`), 1, 'warmed clip is not fetched again');
  await flush();
  assert.equal(count(`/posts/${set.ids[2]}`), 0, 'next neighbour waits for the idle delay after the switch');
  h.runTimers(250);
  await flush();
  assert.equal(count(`/posts/${set.ids[2]}`), 1, 'clip 3 prefetched once as the next neighbour');
  assert.equal(count(set.media[2]), 1);
  assert.equal(count(`/posts/${set.ids[3]}`), 0, 'clip 4 stays outside the window');
  assert.equal(h.created.length, 2);
  assert.deepEqual(h.revoked, [], 'previous clip 1 stays cached for back-navigation');

  // Two steps forward: clip 1 leaves the window and its object URL is released.
  arrowDown();
  assert.equal(h.control('caption').textContent, 'Caption 3');
  await flush();
  h.runTimers(250);
  await flush();
  assert.equal(count(`/posts/${set.ids[3]}`), 1);
  assert.equal(count(set.media[3]), 1);
  assert.equal(count(`/posts/${set.ids[4]}`), 0);
  assert.deepEqual(h.revoked, ['blob:qa-clip'], 'clip 1 evicted when two steps away');

  arrowDown();
  assert.equal(h.control('caption').textContent, 'Caption 4');
  await flush();
  h.runTimers(250);
  await flush();
  assert.equal(count(`/posts/${set.ids[4]}`), 1, 'clip 5 prefetched once');
  assert.equal(count(set.media[4]), 1);
  assert.equal(h.created.length, 4);
  assert.deepEqual(h.revoked, ['blob:qa-clip', 'blob:qa-clip-2'], 'cache holds at most the active clip and two neighbours');

  // Returning to the still-warm previous clip reuses its existing object URL.
  const createdBefore = h.created.length;
  h.control('dialog').dispatchEvent(
    Object.assign(new Event('keydown', { bubbles: true, cancelable: true }), { key: 'ArrowUp' }),
  );
  assert.equal(h.control('caption').textContent, 'Caption 3');
  assert.equal(h.player.src, 'blob:qa-clip-3');
  assert.equal(h.created.length, createdBefore, 'cached clip reuses its object URL');
  assert.equal(count(`/posts/${set.ids[2]}`), 1);
  assert.equal(count(set.media[2]), 1);
  assert.equal(h.requests.some((path) => path.includes('/comments')), false, 'prefetching never loads comments');

  h.click('close');
  assert.equal(h.player.getAttribute('preload'), 'none');
  assert.deepEqual(h.revoked.slice().sort(), h.created.slice().sort(), 'closing releases every cached object URL');
});

test('clip switches reuse the single video node without teardown and keep comments lazy', async () => {
  const set = makeClipSet(3);
  const fixture = clipRoutes(set);
  const h = viewer(undefined, () => set.rows[0], undefined, undefined, {
    firstPage: { items: set.rows, nextCursor: null },
    routes: fixture.routes,
  });
  const node = h.player;
  let plays = 0;
  let pauses = 0;
  let loads = 0;
  let removals = 0;
  let srcWrites = 0;
  let currentSrc = node.src;
  node.play = async () => { plays += 1; };
  node.pause = () => { pauses += 1; };
  node.load = () => { loads += 1; };
  const baseRemove = node.removeAttribute.bind(node);
  node.removeAttribute = (name) => { if (name === 'src') removals += 1; return baseRemove(name); };
  Object.defineProperty(node, 'src', {
    get: () => currentSrc,
    set: (value) => { srcWrites += 1; currentSrc = value; },
    configurable: true,
    enumerable: true,
  });
  await flush();
  assert.equal(h.control('player'), node);
  assert.equal(plays, 1, 'only the active clip starts playback');
  assert.equal(srcWrites, 1);
  assert.equal(loads, 0);
  assert.equal(removals, 0);
  assert.equal(node.getAttribute('preload'), 'auto');
  assert.equal(h.control('comments-drawer').hidden, true);

  const stepNext = () => h.control('dialog').dispatchEvent(
    Object.assign(new Event('keydown', { bubbles: true, cancelable: true }), { key: 'ArrowDown' }),
  );
  stepNext();
  await flush();
  stepNext();
  await flush();
  assert.equal(h.control('caption').textContent, 'Caption 3');
  assert.equal(h.control('player'), node, 'the same video element is reused across clip switches');
  assert.equal(srcWrites, 3, 'one source write per distinct clip, never re-created');
  assert.equal(plays, 3, 'playback is only requested for the active clip');
  assert.ok(pauses >= 2, 'the outgoing clip is paused on each switch');
  assert.equal(loads, 0, 'switching clips must not tear down the decoder with load()');
  assert.equal(removals, 0, 'switching clips must not strip the src attribute');
  assert.equal(h.requests.some((path) => path.includes('/comments')), false);
  assert.equal(h.control('comments-list').children.length, 0);

  // Opening the drawer is what triggers the single lazy comments fetch.
  await openCommentsDrawer(h);
  assert.equal(h.requests.filter((path) => path.includes('/comments?limit=20')).length, 1);
  h.click('comments-close');

  h.click('close');
  assert.equal(loads, 1, 'closing is the only teardown');
  assert.equal(removals, 1);
  assert.equal(node.getAttribute('preload'), 'none');
  assert.equal(node.hidden, true);
  assert.deepEqual(h.revoked.slice().sort(), h.created.slice().sort());
});

test('rapid keyboard navigation aborts stale targets, ignores auto-repeat, and settles on the latest clip', async () => {
  const set = makeClipSet(4);
  // Clip 1 media is local; clips 2-4 stay pending so we can observe cancellation.
  const fixture = clipRoutes(set, { pending: true });
  const routes = new Map(fixture.routes);
  routes.set(`/posts/${set.ids[0]}`, () => set.rows[0]);
  routes.set(set.media[0], () => new Blob(['clip'], { type: 'video/mp4' }));
  const h = viewer(undefined, () => set.rows[0], undefined, undefined, {
    firstPage: { items: set.rows, nextCursor: null },
    routes,
  });
  const keydown = (opts = {}) => h.control('dialog').dispatchEvent(
    Object.assign(new Event('keydown', { bubbles: true, cancelable: true }), { key: 'ArrowDown', ...opts }),
  );
  const { detailSignals, mediaSignals, finish } = fixture;
  await flush();
  assert.equal(h.requests.filter((path) => path === `/posts/${set.ids[1]}`).length, 0, 'adjacent prefetch waits for the idle delay');
  h.runTimers(250);
  await flush();
  assert.equal(detailSignals[2]?.aborted, false, 'clip 2 prefetched in background');
  assert.equal(mediaSignals[2]?.aborted, false);
  assert.equal(h.requests.filter((path) => path === `/posts/${set.ids[1]}`).length, 1);
  assert.equal(h.requests.filter((path) => path === `/posts/${set.ids[2]}`).length, 0);

  keydown(); // promote in-flight clip 2
  assert.equal(detailSignals[2].aborted, false);
  keydown(); // advance to clip 3 -> cancel clip 2
  assert.equal(detailSignals[2].aborted, true, 'stale detail request aborted');
  assert.equal(mediaSignals[2].aborted, true, 'stale media request aborted');
  assert.equal(detailSignals[3].aborted, false);
  keydown(); // advance to clip 4 -> cancel clip 3
  assert.equal(detailSignals[3].aborted, true);
  assert.equal(mediaSignals[3].aborted, true);
  assert.equal(detailSignals[4].aborted, false);
  keydown(); // already at the last clip: stays put
  keydown({ repeat: true }); // held key must not skip unpredictably
  assert.equal(h.control('stage').getAttribute('aria-busy'), 'true');
  assert.equal(h.control('caption').textContent, 'Caption 1', 'previous frame stays until the latest target is ready');
  assert.equal(h.player.src, 'blob:qa-clip');
  assert.equal(h.requests.filter((path) => path === `/posts/${set.ids[3]}`).length, 1);

  await flush();
  finish(2);
  finish(3);
  await flush();
  assert.equal(h.control('caption').textContent, 'Caption 1', 'cancelled targets cannot replace the view');
  assert.equal(h.control('stage').getAttribute('aria-busy'), 'true');
  assert.equal(h.created.length, 1);

  finish(4);
  await flush();
  assert.equal(h.control('caption').textContent, 'Caption 4');
  assert.equal(h.control('counter').textContent, '4 / 4');
  assert.equal(h.control('stage').getAttribute('aria-busy'), 'false');
  assert.equal(h.player.src, 'blob:qa-clip-2');
  assert.equal(h.created.length, 2);
  assert.deepEqual(h.revoked, ['blob:qa-clip'], 'distant clip URL released');
  assert.equal(h.requests.some((path) => path.includes('/comments')), false);
});

test('redundant renders skip caption layout measurements until the caption changes', async () => {
  const h = viewer(undefined, undefined, undefined, undefined, {
    firstPage: { items: [clip, second], nextCursor: null },
    routes: new Map([
      [`/posts/${secondId}`, () => second],
      [`/videos/${secondMedia}`, () => mp4()],
    ]),
  });
  await flush();
  h.runTimers(250);
  await flush();
  const captionNode = h.control('caption');
  let reads = 0;
  Object.defineProperty(captionNode, 'scrollHeight', { get: () => { reads += 1; return 20; }, configurable: true });
  Object.defineProperty(captionNode, 'clientHeight', { get: () => 20, configurable: true });

  // Mute toggles and volumechange re-render the viewer without touching caption layout.
  h.click('mute');
  h.click('mute');
  h.player.dispatchEvent(new Event('volumechange'));
  assert.equal(reads, 0, 'unchanged caption must not force a layout read on unrelated renders');

  // A different caption triggers exactly one fresh measurement.
  h.control('dialog').dispatchEvent(
    Object.assign(new Event('keydown', { bubbles: true, cancelable: true }), { key: 'ArrowDown' }),
  );
  assert.equal(h.control('caption').textContent, second.body);
  await flush();
  assert.equal(reads, 1, 'caption change measures layout once');
});

test('Shorts comments use the shared relative time with an absolute tooltip instead of a 2-digit year', async (t) => {
  const now = Date.parse('2026-12-19T12:00:00Z');
  t.mock.method(Date, 'now', () => now);
  const createdAt = new Date(now - 5 * 60_000).toISOString();
  const commentId = 'dddddddd-1111-2222-3333-444444444444';
  const clipWithComments = { ...clip, commentCount: 1 };
  const h = viewer(undefined, () => clipWithComments, undefined, undefined, {
    firstPage: { items: [clipWithComments], nextCursor: null },
    routes: new Map([
      [`/posts/${postId}/comments?limit=20`, () => ({
        items: [{
          id: commentId,
          author: { displayName: 'Minh' },
          body: 'Nice clip',
          mine: false,
          createdAt,
        }],
        nextCursor: null,
      })],
    ]),
  });
  const listEl = h.control('comments-list');
  listEl.children = [];
  listEl.replaceChildren = (...nodes) => { listEl.children = nodes; };
  listEl.append = (...nodes) => { listEl.children.push(...nodes); };
  await flush();
  await openCommentsDrawer(h);
  const findByClass = (root, cls) => {
    if (!root) return null;
    if (root.className === cls) return root;
    for (const child of root.children || []) {
      const found = findByClass(child, cls);
      if (found) return found;
    }
    return null;
  };
  const timeEl = findByClass(listEl.children[0], 'shorts-comment-time');
  assert.ok(timeEl, 'comment renders a time element');
  assert.equal(timeEl.textContent, '5m ago');
  assert.equal(timeEl.getAttribute('datetime'), createdAt);
  assert.doesNotMatch(timeEl.textContent, /\d{1,2}\/\d{1,2}\/\d{2}/, 'no 2-digit-year short date');
  assert.ok(timeEl.title, 'full absolute timestamp is available on hover');
  assert.equal(timeEl.getAttribute('aria-label'), null);
  assert.ok(timeEl.title);
  assert.doesNotMatch(timeEl.title, /\d{1,2}\/\d{1,2}\/\d{2}/, 'tooltip uses medium localized date');
});
