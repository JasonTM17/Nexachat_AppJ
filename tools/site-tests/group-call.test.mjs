import test from 'node:test';
import assert from 'node:assert/strict';
import { startGroupCall } from '../../site/social/group-call.js';

function element() {
  return {
    children: [], classList: { toggle() {} }, dataset: {},
    append(...items) { this.children.push(...items); this.lastElementChild = items.at(-1); },
    setAttribute() {}, focus() {}, pause() {}, async play() {},
    showModal() { this.open = true; }, close() { this.open = false; },
    remove() { this.removed = true; },
  };
}

function deferred() {
  let resolve;
  const promise = new Promise(done => { resolve = done; });
  return { promise, resolve };
}

const tick = () => new Promise(done => setImmediate(done));

function fixture({ getMedia, join, poll, video = false } = {}) {
  const track = { enabled: true, stop() { this.stopped = true; } };
  const stream = { getTracks: () => [track], getAudioTracks: () => [track], getVideoTracks: () => [] };
  const requests = [];
  const doc = { body: element(), createElement: element, createElementNS: element };
  const timers = new Map();
  const win = {
    addEventListener() {}, removeEventListener() {},
    setTimeout(fn, delay) { timers.set(delay, fn); return delay; },
    clearTimeout(delay) { timers.delete(delay); },
    RTCPeerConnection: class {},
    navigator: { mediaDevices: { getUserMedia: getMedia || (async () => stream) } },
  };
  const client = {
    async request(path, { method, body }) {
      assert.ok(path.startsWith('/chat/conversations/conv/group-call/'));
      assert.equal(method, 'POST');
      const op = path.split('/').pop();
      requests.push([op, body]);
      if (op === 'join') return join ? join() : { sessionId: 'my-call', peers: [], iceServers: [] };
      if (op === 'poll') return poll ? poll() : { peers: [], signals: [] };
      return null;
    },
  };
  const close = startGroupCall({ conversationId: 'conv', video, doc, win, client, lang: 'en' });
  return { requests, close, track, stream, dialog: doc.body.lastElementChild, timers };
}

test('group call releases a late microphone without joining after the user closes', async () => {
  const late = deferred();
  const f = fixture({ getMedia: () => late.promise });
  f.close();
  late.resolve(f.stream);
  await tick();
  assert.equal(f.track.stopped, true);
  assert.equal(f.dialog.removed, true);
  assert.deepEqual(f.requests, []);
});

test('group call releases a seat returned after cancellation exactly once', async () => {
  const late = deferred();
  const f = fixture({ join: () => late.promise });
  await tick();
  f.close();
  f.close();
  late.resolve({ sessionId: 'late', peers: [] });
  await tick();
  assert.deepEqual(f.requests, [['join', { video: false }], ['leave', { sessionId: 'late' }]]);
  assert.equal(f.track.stopped, true);
  assert.equal(f.timers.size, 0);
});

test('group call permission denial never joins and shows a local explanation', async () => {
  const f = fixture({ getMedia: async () => { throw { name: 'NotAllowedError' }; } });
  await tick();
  assert.match(f.dialog.children[1].textContent, /Allow microphone access/);
  assert.deepEqual(f.requests, []);
  f.close();
});

test('group call seat conflict and revoked group membership shut down media', async () => {
  for (const options of [
    { join: async () => { throw { status: 409 }; } },
    { poll: async () => { throw { status: 403 }; } },
    { poll: async () => { throw { status: 404 }; } },
  ]) {
    const f = fixture(options);
    await tick();
    assert.equal(f.track.stopped, true);
    assert.equal(f.timers.size, 0);
    assert.match(f.dialog.children[1].textContent, options.join ? /room is full/ : /no longer have access/);
    assert.equal(f.requests.filter(([op]) => op === 'leave').length, options.join ? 0 : 1);
    f.close();
  }
});

test('group call stalled poll cannot keep capture alive past a server lease', async () => {
  const late = deferred();
  const f = fixture({ poll: () => late.promise });
  await tick();
  assert.deepEqual(f.requests.at(-1), ['poll', { sessionId: 'my-call', after: 0 }]);
  f.timers.get(20000)();
  late.resolve({ peers: [], signals: [] });
  await tick();
  assert.equal(f.timers.size, 0);
  assert.equal(f.track.stopped, true);
  assert.deepEqual(f.requests.at(-1), ['leave', { sessionId: 'my-call' }]);
  f.close();
});

test('when the camera ends, keep audio, require explicit retry and stop a late capture on leave', async () => {
  const late = deferred();
  const video = {
    readyState: 'live', enabled: true,
    addEventListener(type, listener) { if (type === 'ended') this.lost = listener; },
    stop() { this.stopped = true; },
  };
  const audio = { enabled: true, stop() { this.stopped = true; } };
  const media = { getTracks: () => [audio, video], getAudioTracks: () => [audio], getVideoTracks: () => [video] };
  let count = 0;
  const f = fixture({ video: true, getMedia: async () => (++count === 1 ? media : late.promise) });
  await tick();
  video.readyState = 'ended';
  video.lost();
  const button = f.dialog.children[3].children[1];
  assert.equal(button.lastElementChild.textContent, 'Camera on');
  assert.equal(count, 1);
  assert.equal(audio.stopped, undefined);
  const retry = button.onclick();
  assert.equal(count, 2);
  f.close();
  const fresh = { stop() { this.stopped = true; } };
  late.resolve({ getVideoTracks: () => [fresh] });
  await retry;
  assert.equal(audio.stopped, true);
  assert.equal(fresh.stopped, true);
  assert.equal(f.requests.filter(([op]) => op === 'leave').length, 1);
});
