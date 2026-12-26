import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const SW_SOURCE = readFileSync(new URL('../../site/social/sw.js', import.meta.url), 'utf8');

const plain = (messages) => messages.map((message) => ({ type: message.type, convId: message.convId }));

function loadServiceWorker(clients = [], { openWindow = true } = {}) {
  const listeners = new Map();
  const opened = [];
  const self = {
    addEventListener(type, fn) { listeners.set(type, fn); },
    skipWaiting() {},
    clients: {
      claim: async () => {},
      matchAll: async () => clients,
      ...(openWindow ? { openWindow: async (url) => { opened.push(url); } } : {}),
    },
  };
  vm.runInNewContext(SW_SOURCE, { self });
  return { listeners, opened };
}

async function clickNotification(sw, data) {
  let closed = false;
  let pending = null;
  const handler = sw.listeners.get('notificationclick');
  assert.equal(typeof handler, 'function', 'the service worker registers a notificationclick handler');
  handler({
    notification: { data, close() { closed = true; } },
    waitUntil(promise) { pending = promise; },
  });
  assert.equal(closed, true, 'the clicked notification is dismissed');
  await pending;
}

test('WEB-3: service worker focuses an existing Social tab and posts the conversation target', async () => {
  const posted = [];
  let focused = 0;
  const clients = [
    { url: 'https://nexachat.io.vn/download.html', postMessage: () => assert.fail('must not message a non-Social tab') },
    {
      url: 'https://nexachat.io.vn/social/#feed',
      postMessage: (message) => posted.push(message),
      focus: async () => { focused += 1; },
    },
  ];
  const sw = loadServiceWorker(clients);
  await clickNotification(sw, { convId: 'conv-1' });

  assert.deepEqual(plain(posted), [{ type: 'nexachat-notification-click', convId: 'conv-1' }]);
  assert.equal(focused, 1);
  assert.deepEqual(sw.opened, [], 'an existing Social tab is reused instead of opening a window');

  posted.length = 0;
  await clickNotification(sw, {});
  assert.deepEqual(plain(posted), [{ type: 'nexachat-notification-click', convId: '' }]);
  assert.equal(focused, 2);
  assert.deepEqual(sw.opened, []);
});

test('WEB-3: a failed postMessage falls back to opening the encoded conversation target', async () => {
  let focused = 0;
  const clients = [{
    url: 'https://nexachat.io.vn/social/',
    postMessage() { throw new Error('message port closed'); },
    focus: async () => { focused += 1; },
  }];
  const sw = loadServiceWorker(clients);
  await clickNotification(sw, { convId: 'conv 1/2' });

  assert.deepEqual(sw.opened, ['/social/#chat/conv%201%2F2']);
  assert.equal(focused, 0, 'the unusable tab is not focused');
});

test('WEB-3: a rejected focus also falls back to opening the target window', async () => {
  const posted = [];
  const clients = [{
    url: 'https://nexachat.io.vn/social/',
    postMessage: (message) => posted.push(message),
    focus: async () => { throw new Error('window is gone'); },
  }];
  const sw = loadServiceWorker(clients);
  await clickNotification(sw, { convId: 'conv-9' });

  assert.deepEqual(plain(posted), [{ type: 'nexachat-notification-click', convId: 'conv-9' }]);
  assert.deepEqual(sw.opened, ['/social/#chat/conv-9']);
});

test('WEB-3: without an existing Social tab the service worker opens the target directly', async () => {
  const sw = loadServiceWorker([{ url: 'https://nexachat.io.vn/', postMessage: () => assert.fail('not a Social tab') }]);
  await clickNotification(sw, { convId: 'conv-2' });
  assert.deepEqual(sw.opened, ['/social/#chat/conv-2']);

  await clickNotification(sw, {});
  assert.deepEqual(sw.opened, ['/social/#chat/conv-2', '/social/'], 'a conversation-less click still opens Social');
});

test('WEB-3: a missing clients.openWindow API is tolerated', async () => {
  const sw = loadServiceWorker([], { openWindow: false });
  await clickNotification(sw, { convId: 'conv-3' });
});

test('WEB-4: service worker push handler shows notification from JSON payload', async () => {
  const listeners = new Map();
  const shown = [];
  const self = {
    addEventListener(type, fn) { listeners.set(type, fn); },
    skipWaiting() {},
    registration: {
      showNotification: async (title, options) => { shown.push({ title, options }); },
    },
    clients: { claim: async () => {}, matchAll: async () => [] },
  };
  vm.runInNewContext(SW_SOURCE, { self });
  const pushHandler = listeners.get('push');
  assert.equal(typeof pushHandler, 'function');
  let pending = null;
  pushHandler({
    data: {
      json: () => ({ title: 'Alice', body: 'New message on NexaChat', convId: 'c-42', tag: 't-1', url: '/social/#chat/c-42' }),
    },
    waitUntil(p) { pending = p; },
  });
  await pending;
  assert.equal(shown.length, 1);
  assert.equal(shown[0].title, 'Alice');
  assert.equal(shown[0].options.body, 'New message on NexaChat');
  assert.equal(shown[0].options.data.convId, 'c-42');
  assert.equal(shown[0].options.data.url, '/social/#chat/c-42');
  assert.equal(shown[0].options.tag, 't-1');
});
