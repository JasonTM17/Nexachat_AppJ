import test from 'node:test';
import assert from 'node:assert/strict';
import { createActivity } from '../../site/social/feed/activity.js';
import { createComments } from '../../site/social/feed/comments.js';
import { createComposer } from '../../site/social/feed/composer.js';
import { createMediaCache } from '../../site/social/feed/media-cache.js';
import { FEED_IMAGE_VARIANT_WIDTH, feedImageVariantPath, postImageList } from '../../site/social/feed/media.js';
import { canonicalImageRequestPath } from '../../site/social/social-media.js';
import { createReportDialog } from '../../site/social/feed/report-dialog.js';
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

test('a delayed close or submission cannot dismiss the next report or affect a new session', async () => {
  const session = newSession();
  const pending = [];
  const sent = [];
  const dialog = Object.assign(new EventTarget(), {
    open: false,
    showModal() { this.open = true; },
    close() { this.open = false; },
    hasAttribute() { return this.open; },
  });
  const submit = new EventTarget();
  const reports = createReportDialog({
    document: {}, session,
    client: { request(path, { body }) {
      const result = deferred();
      pending.push({ path, body, result });
      return result.promise;
    } },
    els: {
      reportDialog: dialog, reportSubmit: submit, reportCancel: new EventTarget(),
      reportReason: { focus() {} },
    },
    setStatus() {},
  });
  const report = id => {
    reports.open('POST', id, undefined, () => sent.push(id));
    submit.dispatchEvent(new Event('click'));
  };
  report('one');
  reports.close();
  report('two');
  dialog.dispatchEvent(new Event('close'));
  pending[0].result.resolve();
  await pending[0].result.promise;
  assert.equal(dialog.open, true);
  assert.equal(submit.disabled, true);
  assert.deepEqual(sent, []);
  assert.equal(pending[1].path, '/reports');
  assert.equal(pending[1].body.targetId, 'two');
  pending[1].result.resolve();
  await pending[1].result.promise;
  assert.deepEqual(sent, ['two']);
  assert.equal(dialog.open, false);

  report('three');
  session.switchAccount();
  pending[2].result.resolve();
  await pending[2].result.promise;
  assert.deepEqual(sent, ['two']);
});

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

test('feed card variants append only the fixed width to validated canonical image paths', () => {
  const uuid = '01111111-1111-4111-8111-111111111111';
  const canonical = canonicalImageRequestPath('/api/social/v1/images/' + uuid);
  assert.equal(canonical, '/images/' + uuid);
  assert.equal(FEED_IMAGE_VARIANT_WIDTH, 640);
  assert.equal(feedImageVariantPath(canonical), '/images/' + uuid + '?w=640');
  assert.notEqual(feedImageVariantPath(canonical), canonical, 'variant cache key differs from full-size original');
  assert.equal(feedImageVariantPath(canonicalImageRequestPath('/api/v1/feed/images/' + uuid)), '/images/' + uuid + '?w=640');
  assert.equal(feedImageVariantPath(canonicalImageRequestPath('https://example.org/api/social/v1/images/' + uuid)), null);
  assert.equal(feedImageVariantPath(null), null);
  assert.equal(feedImageVariantPath('/images/' + uuid + '?w=9999'), null);
  assert.equal(feedImageVariantPath('/api/social/v1/images/' + uuid), null);
  assert.equal(feedImageVariantPath('/images/../secret'), null);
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

test('activity rows separate unread dot/bold from read weight and update on mark-all-read without dropping items', async () => {
  const { readFileSync } = await import('node:fs');
  function fakeNode(tag = 'div') {
    return {
      tag,
      className: '',
      textContent: '',
      type: '',
      hidden: false,
      dataset: {},
      children: [],
      attrs: {},
      listeners: {},
      append(...nodes) { this.children.push(...nodes); },
      replaceChildren(...nodes) { this.children = [...nodes]; },
      setAttribute(k, v) { this.attrs[k] = String(v); },
      addEventListener(type, fn) { (this.listeners[type] ||= []).push(fn); },
      click() { for (const fn of this.listeners.click || []) fn({ target: this }); },
      focus() {},
    };
  }
  function findByClass(node, cls) {
    const out = [];
    const walk = (n) => {
      if ((n.className || '').split(/\s+/).includes(cls)) out.push(n);
      for (const c of n.children || []) walk(c);
    };
    walk(node);
    return out;
  }
  const disclosure = fakeNode('details');
  disclosure.open = true;
  disclosure.hidden = false;
  const els = {
    activityDisclosure: disclosure,
    activityUnreadBadge: fakeNode('span'),
    activityMarkRead: fakeNode('button'),
    activityList: fakeNode('div'),
    activityStatus: fakeNode('p'),
  };
  const markCalls = [];
  const client = {
    async listActivity() {
      return {
        items: [
          { id: 'u-1', kind: 'FRIEND_ACCEPTED', actorId: 'a-1', actorName: 'An', read: false, createdAt: '2026-12-23T05:00:00Z' },
          { id: 'r-1', kind: 'CONTACT_ADDED', actorId: 'a-2', actorName: 'Binh', read: true, createdAt: '2026-12-23T04:00:00Z' },
        ],
        unreadCount: 1,
      };
    },
    async markActivityRead(ids) { markCalls.push(ids); return { count: 0 }; },
  };
  const el = (tag, className, text) => {
    const node = fakeNode(tag);
    if (className) node.className = className;
    if (text !== undefined) node.textContent = text;
    return node;
  };
  const activity = createActivity({
    client,
    session: newSession(),
    els,
    el,
    t: (key, vars = {}) => (vars.name ? `${vars.name}:${key}` : key),
    setStatus() {},
    createAvatarNode: () => fakeNode('span'),
    openPost() {},
    openFriends() {},
    openAuthorProfile() {},
  });

  for (const fn of disclosure.listeners.toggle || []) fn();
  await new Promise((resolve) => setTimeout(resolve, 10));

  assert.equal(els.activityList.children.length, 2, 'read and read history items stay in the list');
  const unreadRow = els.activityList.children[0];
  const readRow = els.activityList.children[1];
  assert.ok(unreadRow.className.includes('is-unread'));
  assert.equal(findByClass(unreadRow, 'activity-unread-dot').length, 1, 'unread row renders an explicit dot indicator');
  assert.equal(findByClass(readRow, 'activity-unread-dot').length, 0, 'read row has no unread dot');
  assert.equal(els.activityMarkRead.hidden, false);

  els.activityMarkRead.click();
  await new Promise((resolve) => setTimeout(resolve, 10));
  assert.deepEqual(markCalls, [null]);
  assert.equal(els.activityUnreadBadge.hidden, true);
  assert.equal(els.activityMarkRead.hidden, true);
  assert.equal(els.activityList.children.length, 2, 'mark-all-read keeps items clickable in history');
  for (const row of els.activityList.children) {
    assert.ok(!row.className.includes('is-unread'), 'marked rows drop unread styling immediately');
    assert.equal(findByClass(row, 'activity-unread-dot').length, 0);
  }

  const css = readFileSync(new URL('../../site/social/social.css', import.meta.url), 'utf8');
  const baseTextRule = css.match(/\.activity-item-text\s*\{[^}]*\}/)?.[0] || '';
  const unreadTextRule = css.match(/\.activity-item\.is-unread \.activity-item-text\s*\{[^}]*\}/)?.[0] || '';
  assert.match(baseTextRule, /font-weight:\s*400/);
  assert.match(unreadTextRule, /font-weight:\s*700/);
  assert.match(css, /\.activity-disclosure\[open\] \.activity-unread-badge\s*\{\s*opacity:\s*0/);
});

function makeActivityHarness({ client, openConversation, openAuthorProfile = () => {}, openFriends = () => {}, openPost = () => {} }) {
  function fakeNode(tag = 'div') {
    return {
      tag,
      className: '',
      textContent: '',
      type: '',
      hidden: false,
      dataset: {},
      children: [],
      attrs: {},
      listeners: {},
      append(...nodes) { this.children.push(...nodes); },
      replaceChildren(...nodes) { this.children = [...nodes]; },
      setAttribute(k, v) { this.attrs[k] = String(v); },
      addEventListener(type, fn) { (this.listeners[type] ||= []).push(fn); },
      click() { for (const fn of this.listeners.click || []) fn({ target: this }); },
      focus() {},
    };
  }
  const disclosure = fakeNode('details');
  disclosure.open = false;
  disclosure.hidden = false;
  const els = {
    activityDisclosure: disclosure,
    activityUnreadBadge: fakeNode('span'),
    activityMarkRead: fakeNode('button'),
    activityList: fakeNode('div'),
    activityStatus: fakeNode('p'),
  };
  const el = (tag, className, text) => {
    const node = fakeNode(tag);
    if (className) node.className = className;
    if (text !== undefined) node.textContent = text;
    return node;
  };
  const activity = createActivity({
    client,
    session: newSession(),
    els,
    el,
    t: (key, vars = {}) => (vars.name ? `${vars.name}:${key}` : key),
    setStatus() {},
    createAvatarNode: () => fakeNode('span'),
    openPost,
    openFriends,
    openAuthorProfile,
    openConversation,
  });
  const setOpen = (open) => {
    disclosure.open = open;
    for (const fn of disclosure.listeners.toggle || []) fn();
  };
  const rowInfo = (row) => ({
    unread: row.className.includes('is-unread'),
    dots: row.children.filter((c) => (c.className || '').includes('activity-unread-dot')).length,
  });
  return { activity, els, setOpen, rowInfo };
}

const flushMicrotasks = () => new Promise((resolve) => setTimeout(resolve, 5));

test('activity row click stays read when a list request started before the click resolves stale', async () => {
  const listDeferreds = [];
  const markCalls = [];
  const itemA = { id: 'a', kind: 'POST_COMMENT', actorId: 'u-a', actorName: 'An', targetId: 'post-a', read: false, createdAt: '2026-12-23T05:00:00Z' };
  const itemB = { id: 'b', kind: 'CONTACT_ADDED', actorId: 'u-b', actorName: 'Binh', read: false, createdAt: '2026-12-23T04:00:00Z' };
  const client = {
    listActivity() { const d = deferred(); listDeferreds.push(d); return d.promise; },
    markActivityRead(ids) { markCalls.push(ids); return Promise.resolve({ count: 0 }); },
  };
  const h = makeActivityHarness({ client });
  h.setOpen(true);
  listDeferreds[0].resolve({ items: [{ ...itemA }, { ...itemB }], unreadCount: 2 });
  await flushMicrotasks();
  assert.equal(h.els.activityUnreadBadge.textContent, '2');

  h.setOpen(false);
  h.setOpen(true);
  assert.equal(listDeferreds.length, 2, 'reopening bell starts a second list load while old rows stay visible');
  h.els.activityList.children[0].click();
  assert.equal(h.els.activityUnreadBadge.textContent, '1');
  h.els.activityList.children[0].click();
  assert.deepEqual(markCalls, [['a']], 'clicking an already-read row must not POST a second read receipt');

  listDeferreds[1].resolve({ items: [{ ...itemA, read: false }, { ...itemB, read: false }], unreadCount: 2 });
  await flushMicrotasks();
  assert.deepEqual(h.rowInfo(h.els.activityList.children[0]), { unread: false, dots: 0 }, 'stale list response must not resurrect read item');
  assert.equal(h.els.activityUnreadBadge.textContent, '1', 'stale list response must not bump badge back up');
});

test('activity mark-all-read and banner markItemRead survive stale GET responses and failed receipts re-sync', async () => {
  const itemA = { id: 'a', kind: 'POST_COMMENT', actorId: 'u-a', actorName: 'An', targetId: 'post-a', read: false, createdAt: '2026-12-23T05:00:00Z' };
  const itemB = { id: 'b', kind: 'CONTACT_ADDED', actorId: 'u-b', actorName: 'Binh', read: false, createdAt: '2026-12-23T04:00:00Z' };

  const listDeferredsA = [];
  const callsA = [];
  const hA = makeActivityHarness({
    client: {
      listActivity() { const d = deferred(); listDeferredsA.push(d); return d.promise; },
      markActivityRead(ids) { callsA.push(ids); return Promise.resolve({ count: 0 }); },
    },
  });
  hA.setOpen(true);
  listDeferredsA[0].resolve({ items: [{ ...itemA }, { ...itemB }], unreadCount: 2 });
  await flushMicrotasks();
  hA.setOpen(false);
  hA.setOpen(true);
  hA.els.activityMarkRead.click();
  assert.equal(hA.els.activityMarkRead.hidden, true);
  listDeferredsA[1].resolve({ items: [{ ...itemA, read: false }, { ...itemB, read: false }], unreadCount: 2 });
  await flushMicrotasks();
  assert.equal(hA.els.activityUnreadBadge.hidden, true, 'badge stays hidden after mark-all despite stale list response');
  for (const row of hA.els.activityList.children) {
    assert.deepEqual(hA.rowInfo(row), { unread: false, dots: 0 });
  }
  assert.deepEqual(callsA, [null]);

  const summaryDeferreds = [];
  const hB = makeActivityHarness({
    client: {
      getActivityUnreadCount() { const d = deferred(); summaryDeferreds.push(d); return d.promise; },
      listActivity() { return Promise.resolve({ items: [{ ...itemA }, { ...itemB }], unreadCount: 2 }); },
      markActivityRead() { return Promise.resolve({ count: 0 }); },
    },
  });
  const firstSummary = hB.activity.refresh();
  summaryDeferreds[0].resolve({ count: 2 });
  await firstSummary;
  await flushMicrotasks();
  assert.equal(hB.els.activityUnreadBadge.textContent, '2');
  const secondSummary = hB.activity.refresh();
  hB.activity.markItemRead('a');
  assert.equal(hB.els.activityUnreadBadge.textContent, '1');
  summaryDeferreds[1].resolve({ count: 2 });
  await secondSummary;
  assert.equal(hB.els.activityUnreadBadge.textContent, '1', 'stale summary count must not overwrite banner markItemRead');

  let failReceipt = true;
  const hC = makeActivityHarness({
    client: {
      listActivity() { return Promise.resolve({ items: [{ ...itemA }, { ...itemB }], unreadCount: 2 }); },
      markActivityRead(ids) {
        if (failReceipt && ids) return Promise.reject(new Error('offline'));
        return Promise.resolve({ count: 2 });
      },
    },
  });
  hC.setOpen(true);
  await flushMicrotasks();
  assert.deepEqual(hC.rowInfo(hC.els.activityList.children[0]), { unread: true, dots: 1 });
  hC.els.activityList.children[0].click();
  assert.deepEqual(hC.rowInfo(hC.els.activityList.children[0]), { unread: false, dots: 0 });
  await flushMicrotasks();
  await flushMicrotasks();
  assert.deepEqual(hC.rowInfo(hC.els.activityList.children[0]), { unread: true, dots: 1 }, 'failed receipt re-syncs row back to server unread state');
  assert.equal(hC.els.activityUnreadBadge.textContent, '2', 'failed receipt restores badge count from server');
});

test('NOTE_REPLY activity click opens the conversation thread instead of author profile', async () => {
  const conversations = [];
  const authors = [];
  const marks = [];
  const item = { id: 'n-1', kind: 'NOTE_REPLY', actorId: 'actor-9', actorName: 'An', targetId: 'conv-42', snippet: 'Hay qua', read: false, createdAt: '2026-12-23T05:00:00Z' };
  const h = makeActivityHarness({
    client: {
      listActivity() { return Promise.resolve({ items: [{ ...item }], unreadCount: 1 }); },
      markActivityRead(ids) { marks.push(ids); return Promise.resolve({ count: 0 }); },
    },
    openConversation: (id) => conversations.push(id),
    openAuthorProfile: (id) => authors.push(id),
  });
  h.setOpen(true);
  await flushMicrotasks();
  h.els.activityList.children[0].click();
  assert.deepEqual(conversations, ['conv-42']);
  assert.deepEqual(authors, []);
  assert.deepEqual(marks, [['n-1']]);
});

function composerHarness(request, { prepareImage } = {}) {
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
    ...(prepareImage ? { prepareImage } : {}),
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

test('composer re-encodes feed images before upload, sends the processed file in FormData, and keeps the post key', async () => {
  const settle = () => new Promise(resolve => setImmediate(resolve));
  const imageId = '55555555-5555-5555-5555-555555555555';
  const original = new File(['original-jpeg-with-gps-exif'], 'camera.jpg', { type: 'image/jpeg' });
  const processed = new File(['canvas-reencoded-without-metadata'], 'camera.webp', { type: 'image/webp' });
  const requests = [];
  let prepareCall = null;
  const { els, published } = composerHarness(async (path, { body }) => {
    requests.push({ path, body });
    if (path === '/images') return { imageId };
    return { id: 'photo-post', body: body.body, image: { url: `/api/v1/feed/images/${imageId}` } };
  }, {
    prepareImage: async (file, options) => {
      prepareCall = { file, options };
      return { file: processed, width: 800, height: 600, mime: 'image/webp' };
    },
  });

  els.postMedia.files = [original];
  els.postMedia.dispatchEvent(new Event('change'));
  els.postBody.value = 'Photo caption';
  els.postSubmit.dispatchEvent(new Event('click'));
  await settle();

  assert.equal(prepareCall.file, original, 'the selected file is decoded from its original bytes');
  assert.equal(prepareCall.options.maxBytes, 4 * 1024 * 1024);
  assert.deepEqual(requests.map(r => r.path), ['/images', '/posts']);
  const upload = requests[0].body.get('file');
  assert.ok(upload, 'FormData must carry a file part');
  assert.equal(upload.name, 'camera.webp');
  assert.equal(upload.type, 'image/webp');
  assert.equal(upload.size, processed.size);
  assert.notEqual(upload, original, 'the original file with EXIF/GPS must never be uploaded');
  assert.equal(requests[1].body.imageId, imageId);
  assert.equal(requests[1].body.videoId, undefined);
  assert.deepEqual(published.map(post => post.id), ['photo-post']);
  assert.equal(els.mediaSelected.hidden, true);
});

test('composer fails closed when a feed image cannot be safely re-encoded and keeps the selection for replacement', async () => {
  const settle = () => new Promise(resolve => setImmediate(resolve));
  const original = new File(['original-jpeg-with-gps-exif'], 'camera.jpg', { type: 'image/jpeg' });
  const processed = new File(['canvas-reencoded-without-metadata'], 'camera.webp', { type: 'image/webp' });
  const requests = [];
  let mode = 'failure';
  const { els, published } = composerHarness(async (path, { body }) => {
    requests.push({ path, body });
    if (path === '/images') return { imageId: '55555555-5555-5555-5555-555555555555' };
    return { id: 'photo-post', body: body.body };
  }, {
    prepareImage: async () => {
      if (mode === 'failure') {
        const error = new Error('decode failed');
        error.code = 'IMAGE_SCRUB_FAILED';
        throw error;
      }
      if (mode === 'animated') {
        const error = new Error('animated');
        error.code = 'IMAGE_ANIMATED_UNSUPPORTED';
        throw error;
      }
      if (mode === 'bad-type') return { file: { name: 'x.gif', type: 'image/gif', size: 10 } };
      if (mode === 'too-big') return { file: { name: 'x.jpg', type: 'image/jpeg', size: 4 * 1024 * 1024 + 1 } };
      return { file: processed, width: 800, height: 600, mime: 'image/webp' };
    },
  });

  els.postMedia.files = [original];
  els.postMedia.dispatchEvent(new Event('change'));
  els.postBody.value = 'Photo caption';

  for (const [nextMode, expectedKey] of [
    ['failure', 'mediaScrubFailed'],
    ['animated', 'mediaAnimatedUnsupported'],
    ['bad-type', 'mediaScrubFailed'],
    ['too-big', 'mediaSizeError'],
  ]) {
    mode = nextMode;
    els.postSubmit.dispatchEvent(new Event('click'));
    await settle();
    assert.equal(els.composerStatus.status, expectedKey, `mode ${nextMode}`);
    assert.equal(requests.length, 0, `mode ${nextMode} must not upload`);
    assert.equal(els.mediaSelected.hidden, false, 'selection stays so the user can replace it');
    assert.equal(els.postSubmit.disabled, false);
    assert.deepEqual(published, []);
  }

  // A later image that re-encodes successfully still completes the post.
  mode = 'ok';
  els.postSubmit.dispatchEvent(new Event('click'));
  await settle();
  assert.deepEqual(requests.map(r => r.path), ['/images', '/posts']);
  assert.equal(requests[0].body.get('file').name, 'camera.webp');
  assert.deepEqual(published.map(post => post.id), ['photo-post']);
});
