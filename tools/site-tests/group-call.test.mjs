import test from 'node:test';
import assert from 'node:assert/strict';
import { startGroupCall } from '../../site/social/group-call.js';

const flush = async () => {
  for (let i = 0; i < 8; i += 1) await new Promise(done => setImmediate(done));
};

function createClock() {
  let now = 0;
  let nextId = 1;
  const jobs = new Map();
  return {
    setTimeout(fn, delay) {
      const id = nextId++;
      jobs.set(id, { at: now + Math.max(0, Number(delay) || 0), fn });
      return id;
    },
    clearTimeout(id) { jobs.delete(id); },
    get time() { return now; },
    get pending() { return jobs.size; },
    get nextDelay() {
      let min = Infinity;
      for (const job of jobs.values()) min = Math.min(min, job.at - now);
      return min;
    },
    async advance(ms) {
      const target = now + ms;
      for (;;) {
        let chosen = null;
        for (const [id, job] of jobs) {
          if (job.at <= target && (!chosen || job.at < chosen.job.at || (job.at === chosen.job.at && id < chosen.id))) {
            chosen = { id, job };
          }
        }
        if (!chosen) break;
        jobs.delete(chosen.id);
        now = chosen.job.at;
        chosen.job.fn();
        await flush();
      }
      now = target;
      await flush();
    },
  };
}

function makeElement(tag = 'div') {
  const classes = new Set();
  const node = {
    tagName: String(tag).toUpperCase(), className: '', textContent: '', hidden: false, disabled: false,
    children: [], dataset: {}, attributes: {},
    classList: {
      toggle(name, force) {
        const want = force === undefined ? !classes.has(name) : Boolean(force);
        if (want) classes.add(name);
        else classes.delete(name);
        return want;
      },
      add(name) { classes.add(name); },
      remove(name) { classes.delete(name); },
      contains(name) { return classes.has(name); },
    },
    append(...items) { this.children.push(...items); this.lastElementChild = items.at(-1); },
    setAttribute(name, value) { this.attributes[name] = String(value); },
    remove() { this.removed = true; },
    focus() { this.focused = true; },
    showModal() { this.open = true; },
    close() { this.open = false; },
    pause() {},
    async play() {},
  };
  return node;
}

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((done, fail) => { resolve = done; reject = fail; });
  return { promise, resolve, reject };
}

function makeTrack(kind = 'audio') {
  return {
    kind, enabled: true, readyState: 'live', stopped: false,
    listeners: {},
    stop() { this.stopped = true; this.readyState = 'ended'; },
    addEventListener(type, listener) { this.listeners[type] = listener; },
  };
}

function makeStream(tracks) {
  const list = [...tracks];
  return {
    getTracks: () => [...list],
    getAudioTracks: () => list.filter(t => t.kind === 'audio'),
    getVideoTracks: () => list.filter(t => t.kind === 'video'),
    addTrack(track) { list.push(track); },
    removeTrack(track) { const i = list.indexOf(track); if (i >= 0) list.splice(i, 1); },
  };
}

function fixture({
  getMedia, handler, video = false, lang = 'en', groupName, bridge = false, onEnded, onClose,
} = {}) {
  const clock = createClock();
  const requests = [];
  const audio = makeTrack('audio');
  const cameraTrack = video ? makeTrack('video') : null;
  const defaultStream = makeStream(video ? [audio, cameraTrack] : [audio]);
  const doc = {
    body: makeElement('body'),
    createElement: tag => makeElement(tag),
    createElementNS: (ns, tag) => makeElement(tag),
  };
  const winListeners = new Map();
  const instances = [];
  class FakeStream {
    constructor() { this.tracks = []; }
    addTrack(track) { this.tracks.push(track); }
    getTracks() { return [...this.tracks]; }
    getVideoTracks() { return this.tracks.filter(t => t.kind === 'video'); }
    getAudioTracks() { return this.tracks.filter(t => t.kind === 'audio'); }
  }
  class FakePC {
    constructor(config) {
      this.config = config;
      this.connectionState = 'new';
      this.iceGatheringState = 'new';
      this.remoteDescription = null;
      this.localDescription = null;
      this.senders = [];
      this.addedCandidates = [];
      this.closed = false;
      instances.push(this);
    }
    addTrack(track) {
      const sender = { track, replaceTrack: async next => { sender.track = next; } };
      this.senders.push(sender);
    }
    addTransceiver() {}
    async createOffer() { return { type: 'offer', sdp: 'offer-sdp' }; }
    async createAnswer() { return { type: 'answer', sdp: 'answer-sdp' }; }
    async setLocalDescription(description) { this.localDescription = { ...description }; }
    async setRemoteDescription(description) { this.remoteDescription = description; }
    async addIceCandidate(candidate) { this.addedCandidates.push(candidate); }
    getSenders() { return this.senders; }
    close() { this.closed = true; this.connectionState = 'closed'; }
    emitCandidate(candidate) { this.onicecandidate?.({ candidate }); }
    completeGathering() {
      this.iceGatheringState = 'complete';
      this.onicegatheringstatechange?.();
    }
    setState(state) { this.connectionState = state; this.onconnectionstatechange?.(); }
  }
  const win = {
    setTimeout: (fn, ms) => clock.setTimeout(fn, ms),
    clearTimeout: id => clock.clearTimeout(id),
    addEventListener(type, fn) {
      if (!winListeners.has(type)) winListeners.set(type, new Set());
      winListeners.get(type).add(fn);
    },
    removeEventListener(type, fn) { winListeners.get(type)?.delete(fn); },
    MediaStream: FakeStream,
    RTCPeerConnection: FakePC,
    navigator: {
      mediaDevices: {
        getUserMedia: getMedia
          ? () => getMedia({ audio, cameraTrack, stream: defaultStream })
          : async () => defaultStream,
      },
    },
  };
  let joinSeq = 0;
  let polls = 0;
  const client = {
    ...(bridge ? { groupCallBridge: true } : {}),
    async request(path, options = {}) {
      assert.ok(path.startsWith('/chat/conversations/conv/group-call/'), path);
      const op = path.split('/').pop();
      const method = options.method || 'GET';
      const body = options.body;
      requests.push({ op, method, body, at: clock.time });
      if (handler) {
        const result = await handler({ op, method, body, path, requests, clock });
        if (result !== undefined) return result;
      }
      if (op === 'join') return { sessionId: `my-call-${++joinSeq}`, peers: [], iceServers: [] };
      if (op === 'poll') { polls += 1; return { peers: [], signals: [] }; }
      if (op === 'active') return { active: true, participants: 2, video: false };
      return null;
    },
  };
  const close = startGroupCall({
    conversationId: 'conv', video, doc, win, client, lang, groupName, onEnded, onClose,
  });
  const dialog = doc.body.lastElementChild;
  return {
    clock, requests, close, dialog, audio, cameraTrack, win, instances,
    get polls() { return polls; },
    opCount: op => requests.filter(r => r.op === op).length,
    status: () => dialog.children[1].textContent,
    controls: () => dialog.children[3].children,
    mic: () => dialog.children[3].children[0],
    camera: () => dialog.children[3].children[1],
    leaveButton: () => dialog.children[3].children[2],
  };
}

test('group call releases a late microphone without joining after the user closes', async () => {
  const late = deferred();
  const laterTrack = makeTrack('audio');
  const f = fixture({ getMedia: () => late.promise });
  f.close();
  late.resolve(makeStream([laterTrack]));
  await flush();
  assert.equal(laterTrack.stopped, true);
  assert.equal(f.audio.stopped, false);
  assert.equal(f.dialog.removed, true);
  assert.deepEqual(f.requests, []);
  assert.equal(f.clock.pending, 0);
});

test('group call releases a seat returned after cancellation exactly once', async () => {
  const late = deferred();
  const f = fixture({ handler: ({ op }) => (op === 'join' ? late.promise : undefined) });
  await flush();
  f.close();
  f.close();
  late.resolve({ sessionId: 'late', peers: [] });
  await flush();
  assert.deepEqual(f.requests.map(r => [r.op, r.body]), [['join', { video: false }], ['leave', { sessionId: 'late' }]]);
  assert.equal(f.audio.stopped, true);
  assert.equal(f.clock.pending, 0);
  assert.equal(f.dialog.removed, true);
});

test('group call permission denial never joins and shows a local explanation', async () => {
  const f = fixture({ getMedia: async () => { throw { name: 'NotAllowedError' }; } });
  await flush();
  assert.match(f.status(), /Allow microphone access/);
  assert.deepEqual(f.requests, []);
  assert.equal(f.clock.pending, 0);
  f.close();
});

test('group call seat conflict, revoked membership and ended room are distinct outcomes', async () => {
  const busy = fixture({ handler: ({ op }) => { if (op === 'join') throw { status: 409 }; } });
  await flush();
  assert.equal(busy.audio.stopped, true);
  assert.equal(busy.clock.pending, 0);
  assert.match(busy.status(), /room is full/);
  assert.equal(busy.opCount('leave'), 0);
  busy.close();

  const revoked = fixture({ handler: ({ op }) => { if (op === 'poll') throw { status: 403 }; } });
  await flush();
  assert.equal(revoked.audio.stopped, true);
  assert.equal(revoked.clock.pending, 0);
  assert.match(revoked.status(), /no longer have access/);
  assert.equal(revoked.opCount('leave'), 1);
  revoked.close();

  const ended = fixture({
    handler: ({ op }) => {
      if (op === 'poll') throw { status: 404 };
      if (op === 'active') return { active: false, participants: 0, video: false };
    },
  });
  await flush();
  assert.equal(ended.audio.stopped, true);
  assert.equal(ended.clock.pending, 0);
  assert.match(ended.status(), /call has ended/);
  assert.equal(ended.opCount('join'), 1, 'an ended room is not resurrected');
  assert.equal(ended.opCount('active'), 1);
  assert.equal(ended.opCount('leave'), 1);
  ended.close();
});

test('stalled poll survives past the old 20s watchdog and only ends after one failed auto rejoin', async () => {
  let pollMode = 'hang';
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'poll' && pollMode === 'hang') return new Promise(() => {});
      return undefined;
    },
  });
  await flush();
  assert.equal(f.opCount('poll'), 1);
  await f.clock.advance(20000);
  assert.equal(f.audio.stopped, false, '20s watchdog must not kill a 25s lease');
  await f.clock.advance(9999);
  assert.equal(f.audio.stopped, false);
  await f.clock.advance(1);
  // Watchdog at 30s asks the server whether the room still exists, then rejoins once.
  assert.equal(f.opCount('active'), 1);
  assert.equal(f.opCount('join'), 2);
  assert.equal(f.audio.stopped, false);
  assert.equal(f.opCount('leave'), 0);
  // The fresh session polls again (also stalled). A second lost lease cannot loop forever.
  await f.clock.advance(30000);
  assert.equal(f.opCount('join'), 2);
  assert.match(f.status(), /call has ended/);
  assert.equal(f.audio.stopped, true);
  assert.equal(f.clock.pending, 0);
  f.close();
});

test('when the camera ends, keep audio, require explicit retry and stop a late capture on leave', async () => {
  const late = deferred();
  let count = 0;
  const f = fixture({
    video: true,
    getMedia: async ({ audio, cameraTrack }) => {
      count += 1;
      if (count === 1) return makeStream([audio, cameraTrack]);
      return late.promise;
    },
  });
  await flush();
  f.cameraTrack.readyState = 'ended';
  f.cameraTrack.listeners.ended?.();
  const button = f.controls()[1];
  assert.equal(button.lastElementChild.textContent, 'Camera on');
  assert.equal(count, 1);
  assert.equal(f.audio.stopped, false);
  const retry = button.onclick();
  assert.equal(count, 2);
  f.close();
  const fresh = makeTrack('video');
  late.resolve(makeStream([fresh]));
  await retry;
  await flush();
  assert.equal(f.audio.stopped, true);
  assert.equal(fresh.stopped, true);
  assert.equal(f.opCount('leave'), 1);
});

test('429 signal responses retry with Retry-After backoff without tearing down the room', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  let descAttempts = 0;
  const f = fixture({
    handler: ({ op, body }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      if (op === 'signal') {
        const payload = JSON.parse(body.payload);
        if (payload.description) {
          descAttempts += 1;
          if (descAttempts === 1) {
            throw { status: 429, retryAfterSeconds: 1, payload: { error: { code: 'RATE_LIMITED', details: { retryAfterSeconds: 1 } } } };
          }
          if (descAttempts === 2) {
            throw { status: 429, payload: { error: { code: 'RATE_LIMITED', details: { retryAfterSeconds: 2 } } } };
          }
        }
        return null;
      }
      return undefined;
    },
  });
  await flush();
  const signals = () => f.requests.filter(r => r.op === 'signal');
  const payloads = () => signals().map(r => JSON.parse(r.body.payload));
  // Initial flags succeed, then the offer description is rate limited once.
  assert.equal(payloads().length, 2);
  assert.deepEqual(payloads()[0], { muted: false, camera: false, batch: true });
  assert.equal(payloads()[1].description.type, 'offer');
  assert.equal(payloads()[1].batch, true);
  assert.equal(descAttempts, 1);
  assert.equal(f.audio.stopped, false);
  assert.equal(f.dialog.open, true);
  assert.equal(f.opCount('leave'), 0);
  assert.doesNotMatch(f.status(), /Could not connect/);
  // retryAfterSeconds 1: no retry before 1s.
  await f.clock.advance(999);
  assert.equal(descAttempts, 1);
  await f.clock.advance(1);
  assert.equal(descAttempts, 2);
  await f.clock.advance(1999);
  assert.equal(descAttempts, 2, 'second 429 asks for 2s');
  await f.clock.advance(1);
  assert.equal(descAttempts, 3);
  assert.equal(payloads().length, 4);
  // The offer description was delivered intact with the batch capability flag.
  assert.deepEqual(payloads()[3].description, payloads()[1].description);
  assert.equal(f.audio.stopped, false);
  assert.equal(f.opCount('leave'), 0);
  f.close();
  await flush();
  assert.equal(f.audio.stopped, true);
  assert.equal(f.opCount('leave'), 1);
});

test('exhausted signal retries drop only the signal and never fail the room', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  let signalCalls = 0;
  let limited = true;
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      if (op === 'signal') {
        signalCalls += 1;
        if (limited) throw { status: 429, retryAfterSeconds: 1 };
        return null;
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(f.opCount('signal'), 1);
  // 6 retries per message are bounded; polling keeps the lease alive throughout.
  await f.clock.advance(60000);
  assert.equal(signalCalls, 14, 'two messages, seven attempts each');
  assert.equal(f.audio.stopped, false);
  assert.equal(f.dialog.open, true);
  assert.equal(f.opCount('leave'), 0);
  assert.ok(f.opCount('poll') >= 10, 'polling continued while signals were rate limited');
  // Once the burst passes, the connection is still usable.
  limited = false;
  const before = signalCalls;
  f.mic().onclick();
  await f.clock.advance(2000);
  assert.equal(signalCalls, before + 1);
  assert.ok(f.opCount('signal') > before);
  const latest = JSON.parse(f.requests.filter(r => r.op === 'signal').at(-1).body.payload);
  assert.deepEqual(latest, { muted: true, camera: false, batch: true });
  assert.equal(f.audio.stopped, false);
  f.close();
  await flush();
  assert.equal(f.audio.stopped, true);
});

test('offerer always batches ICE candidates into one signal, including before the peer sends any signal', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  assert.ok(pc);
  const payloads = () => f.requests.filter(r => r.op === 'signal').map(r => JSON.parse(r.body.payload));
  // Setup before any peer capability signal: offerer sends flags + offer.
  assert.equal(f.opCount('signal'), 2);
  assert.deepEqual(payloads()[0], { muted: false, camera: false, batch: true });
  assert.equal(payloads()[1].description.type, 'offer');

  // Multiple candidates collected in the 400ms window become one batched signal.
  const candidates = Array.from({ length: 6 }, (_, i) => ({ candidate: 'cand-' + i, sdpMid: '0' }));
  for (const candidate of candidates) pc.emitCandidate(candidate);
  await f.clock.advance(399);
  assert.equal(f.opCount('signal'), 2, 'candidates wait for the 400ms batch window');
  await f.clock.advance(1);
  assert.equal(f.opCount('signal'), 3, 'six candidates become one batched signal');
  assert.deepEqual(payloads()[2], { candidates, batch: true });
  assert.equal(f.opCount('signal'), 3, 'offerer setup is flags + offer + one candidate batch');
  await flush();

  // A single candidate also uses the batched shape instead of the legacy single-candidate payload.
  pc.emitCandidate({ candidate: 'only-one', sdpMid: '0' });
  await f.clock.advance(399);
  assert.equal(f.opCount('signal'), 3, 'single candidate still waits for the batch window');
  await f.clock.advance(1);
  assert.equal(f.opCount('signal'), 4);
  assert.deepEqual(payloads()[3], { candidates: [{ candidate: 'only-one', sdpMid: '0' }], batch: true });

  // Later candidate windows batch separately and keep their order.
  const second = Array.from({ length: 3 }, (_, i) => ({ candidate: 'second-' + i, sdpMid: '0' }));
  for (const candidate of second) pc.emitCandidate(candidate);
  await f.clock.advance(400);
  await flush();
  assert.equal(f.opCount('signal'), 5);
  assert.deepEqual(payloads()[4], { candidates: second, batch: true });
  assert.ok(payloads().every(p => Array.isArray(p.candidates) || p.description || typeof p.muted === 'boolean'));
  assert.equal(payloads().some(p => p.candidate !== undefined), false, 'no individual {candidate} payloads are emitted');
  f.close();
  await flush();
});

test('ICE gathering completion flushes all queued candidates early in one batch and cancels the timer', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  const payloads = () => f.requests.filter(r => r.op === 'signal').map(r => JSON.parse(r.body.payload));
  const candidates = Array.from({ length: 15 }, (_, i) => ({ candidate: 'fast-' + i, sdpMid: '0' }));
  for (const candidate of candidates) pc.emitCandidate(candidate);
  await f.clock.advance(100);
  assert.equal(f.opCount('signal'), 2, 'nothing sent while gathering is still in progress');
  assert.equal(f.clock.nextDelay, 300, 'candidate batch timer is pending for the remaining 300ms');

  // The browser finishes gathering within the window: flush immediately so the
  // whole setup is flags + offer + one candidate batch without waiting 400ms.
  pc.completeGathering();
  await flush();
  assert.equal(f.opCount('signal'), 3, 'gathering completion flushes one candidates batch');
  assert.deepEqual(payloads()[2], { candidates, batch: true });
  assert.equal(f.clock.nextDelay, 900, 'candidate timer was cancelled; only the poll timer remains');
  await f.clock.advance(2000);
  assert.equal(f.opCount('signal'), 3, 'no duplicate or empty candidate batch after early flush');
  assert.equal(f.audio.stopped, false);
  f.close();
  await flush();
});

test('gathering complete before candidates sends no empty batch and later candidates flush immediately', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  const payloads = () => f.requests.filter(r => r.op === 'signal').map(r => JSON.parse(r.body.payload));
  pc.completeGathering();
  await flush();
  assert.equal(f.opCount('signal'), 2, 'completion without queued candidates emits nothing');

  // A candidate reported after the complete state flushes synchronously.
  pc.emitCandidate({ candidate: 'after-complete', sdpMid: '0' });
  await flush();
  assert.equal(f.opCount('signal'), 3);
  assert.deepEqual(payloads()[2], { candidates: [{ candidate: 'after-complete', sdpMid: '0' }], batch: true });

  // The null end-of-candidates event also flushes when state is already complete.
  const late = [{ candidate: 'null-flush-1', sdpMid: '0' }, { candidate: 'null-flush-2', sdpMid: '0' }];
  pc.iceGatheringState = 'gathering';
  for (const candidate of late) pc.emitCandidate(candidate);
  await f.clock.advance(50);
  assert.equal(f.opCount('signal'), 3, 'still gathering: queued candidates wait');
  pc.iceGatheringState = 'complete';
  pc.emitCandidate(null);
  await flush();
  assert.equal(f.opCount('signal'), 4);
  assert.deepEqual(payloads()[3], { candidates: late, batch: true });
  f.close();
  await flush();
});

test('slow ICE gathering flushes at the bounded window and sends late candidates in a second batch', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  const payloads = () => f.requests.filter(r => r.op === 'signal').map(r => JSON.parse(r.body.payload));
  const first = Array.from({ length: 15 }, (_, i) => ({ candidate: 'slow-' + i, sdpMid: '0' }));
  for (const candidate of first) pc.emitCandidate(candidate);
  await f.clock.advance(399);
  assert.equal(f.opCount('signal'), 2, 'first candidates are held no longer than 400ms');
  await f.clock.advance(1);
  assert.equal(f.opCount('signal'), 3);
  assert.deepEqual(payloads()[2], { candidates: first, batch: true });

  // A late candidate after the window opens a new bounded batch; completion
  // then flushes it without waiting for that second timer.
  const late = [{ candidate: 'slow-late', sdpMid: '0' }];
  for (const candidate of late) pc.emitCandidate(candidate);
  await f.clock.advance(100);
  assert.equal(f.opCount('signal'), 3);
  pc.completeGathering();
  await flush();
  assert.equal(f.opCount('signal'), 4);
  assert.deepEqual(payloads()[3], { candidates: late, batch: true });
  assert.equal(f.opCount('signal'), 4, 'late candidate never becomes an individual signal');
  assert.equal(payloads().some(p => p.candidate !== undefined), false);
  f.close();
  await flush();
});

test('batched candidate signals retry intact on transient errors without falling back to individual candidates', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  let candidateAttempts = 0;
  const f = fixture({
    handler: ({ op, body }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      if (op === 'signal') {
        const payload = JSON.parse(body.payload);
        if (Array.isArray(payload.candidates)) {
          candidateAttempts += 1;
          if (candidateAttempts === 1) throw { status: 429, retryAfterSeconds: 1 };
        }
      }
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  const candidates = [{ candidate: 'c1', sdpMid: '0' }, { candidate: 'c2', sdpMid: '0' }];
  for (const candidate of candidates) pc.emitCandidate(candidate);
  await f.clock.advance(400);
  await flush();
  const batches = () => f.requests.filter(r => r.op === 'signal')
    .map(r => JSON.parse(r.body.payload)).filter(p => Array.isArray(p.candidates));
  assert.equal(candidateAttempts, 1);
  assert.equal(batches().length, 1);
  assert.deepEqual(batches()[0], { candidates, batch: true });
  await f.clock.advance(999);
  assert.equal(candidateAttempts, 1, '429 retry waits for Retry-After');
  await f.clock.advance(1);
  await flush();
  assert.equal(candidateAttempts, 2);
  assert.equal(batches().length, 2);
  assert.deepEqual(batches()[1], { candidates, batch: true }, 'retried payload keeps both candidates in one batch');
  const signals = f.requests.filter(r => r.op === 'signal').map(r => JSON.parse(r.body.payload));
  assert.equal(signals.some(p => p.candidate !== undefined), false, 'retry never degenerates into per-candidate signals');
  assert.equal(f.opCount('signal'), 4, 'flags + offer + failed batch + retried batch');
  assert.equal(f.audio.stopped, false);
  f.close();
  await flush();
});

test('receiver queues batched candidates until the remote description and applies them in order', async () => {
  const peer = { sessionId: 'aaa', displayName: 'Peer', video: false };
  let pollCount = 0;
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'zzz', peers: [peer], iceServers: [] };
      if (op === 'poll') {
        pollCount += 1;
        if (pollCount === 1) {
          return {
            peers: [peer],
            signals: [
              { seq: 1, from: 'aaa', payload: JSON.stringify({ candidates: [{ candidate: 'early-1' }, { candidate: 'early-2' }], batch: true }) },
            ],
          };
        }
        if (pollCount === 2) {
          return {
            peers: [peer],
            signals: [
              { seq: 2, from: 'aaa', payload: JSON.stringify({ description: { type: 'offer', sdp: 'remote-offer' }, batch: true }) },
              { seq: 3, from: 'aaa', payload: JSON.stringify({ candidate: { candidate: 'late-1' } }) },
            ],
          };
        }
        return { peers: [peer], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  assert.equal(pc.addedCandidates.length, 0, 'early candidates wait for the description');
  await f.clock.advance(1000);
  assert.equal(pc.remoteDescription.sdp, 'remote-offer');
  assert.deepEqual(pc.addedCandidates.map(c => c.candidate), ['early-1', 'early-2', 'late-1']);
  // The answer was sent with the batch capability.
  const answer = f.requests.filter(r => r.op === 'signal').map(r => JSON.parse(r.body.payload)).find(p => p.description?.type === 'answer');
  assert.equal(answer?.batch, true);
  f.close();
  await flush();
});

test('poll failures back off exponentially, keep media, and recover on success', async () => {
  let pollCount = 0;
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'poll') {
        pollCount += 1;
        if (pollCount === 1) throw { status: 503 };
        if (pollCount === 2) throw new Error('network down');
        if (pollCount === 3) return { peers: [], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(pollCount, 1);
  assert.equal(f.audio.stopped, false);
  assert.match(f.status(), /Reconnecting/);
  assert.equal(f.clock.nextDelay, 1000);
  await f.clock.advance(1000);
  assert.equal(pollCount, 2);
  assert.equal(f.audio.stopped, false);
  assert.equal(f.clock.nextDelay, 2000);
  await f.clock.advance(1999);
  assert.equal(pollCount, 2);
  await f.clock.advance(1);
  assert.equal(pollCount, 3);
  assert.equal(f.status(), 'Waiting for others to join');
  assert.equal(f.clock.nextDelay, 2000, 'stable cadence resumes after success');
  assert.equal(f.opCount('leave'), 0);
  f.close();
  await flush();
});

test('poll 429 honors Retry-After over exponential backoff', async () => {
  let pollCount = 0;
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'poll') {
        pollCount += 1;
        if (pollCount === 1) throw { status: 429, retryAfterSeconds: 3 };
        return { peers: [], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(pollCount, 1);
  assert.equal(f.audio.stopped, false);
  assert.equal(f.clock.nextDelay, 3000);
  await f.clock.advance(2999);
  assert.equal(pollCount, 1);
  await f.clock.advance(1);
  assert.equal(pollCount, 2);
  f.close();
  await flush();
});

test('poll 404 rejoins once with fresh peers on an active room and keeps local capture', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  let joins = 0;
  let firstPoll = true;
  const f = fixture({
    handler: ({ op, body }) => {
      if (op === 'join') {
        joins += 1;
        return { sessionId: joins === 1 ? 's1' : 's2', peers: joins === 1 ? [peer] : [peer], iceServers: [] };
      }
      if (op === 'active') return { active: true, participants: 2, video: true };
      if (op === 'poll') {
        if (firstPoll) {
          firstPoll = false;
          throw { status: 404 };
        }
        assert.equal(body.sessionId, 's2');
        assert.equal(body.after, 0);
        return { peers: [peer], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(f.opCount('active'), 1);
  assert.equal(f.opCount('join'), 2);
  assert.equal(f.audio.stopped, false, 'capture is reused across the rejoin');
  assert.equal(f.opCount('leave'), 0);
  assert.equal(f.dialog.open, true);
  const pcs = f.instances;
  assert.equal(pcs.length, 2, 'old peer connection was replaced');
  assert.equal(pcs[0].closed, true);
  const lastPoll = f.requests.filter(r => r.op === 'poll').at(-1);
  assert.deepEqual(lastPoll.body, { sessionId: 's2', after: 0 });
  // Leaving now releases the new session.
  f.close();
  await flush();
  assert.equal(f.requests.filter(r => r.op === 'leave').at(-1).body.sessionId, 's2');
  assert.equal(f.audio.stopped, true);
});

test('poll 404 on an old server without /active still rejoins, and a second loss ends the call', async () => {
  let joins = 0;
  let polls = 0;
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') {
        joins += 1;
        return { sessionId: 's' + joins, peers: [], iceServers: [] };
      }
      if (op === 'active') throw { status: 404 };
      if (op === 'poll') {
        polls += 1;
        if (polls === 1 || polls === 3) throw { status: 404 };
        return { peers: [], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(joins, 2);
  assert.equal(f.audio.stopped, false);
  // Second 404 arrives before three stable polls: stop instead of rejoining forever.
  await f.clock.advance(2000);
  assert.equal(f.opCount('join'), 2);
  assert.equal(f.audio.stopped, true);
  assert.match(f.status(), /call has ended/);
  assert.equal(f.clock.pending, 0);
  f.close();
});

test('auto rejoin returns after three stable polls and rejoin failures map to clear messages', async () => {
  let loseOnce = false;
  let joins = 0;
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') {
        joins += 1;
        return { sessionId: 's' + joins, peers: [], iceServers: [] };
      }
      if (op === 'active') return { active: true, participants: 1, video: false };
      if (op === 'poll' && loseOnce) {
        loseOnce = false;
        throw { status: 404 };
      }
      return undefined;
    },
  });
  await flush();
  // Next poll 404 -> rejoin (join #2).
  loseOnce = true;
  await f.clock.advance(2000);
  assert.equal(joins, 2);
  assert.equal(f.audio.stopped, false);
  // Three stable polls (2s each) restore the rejoin allowance.
  await f.clock.advance(6500);
  assert.ok(f.opCount('poll') >= 5);
  loseOnce = true;
  await f.clock.advance(2500);
  assert.equal(joins, 3, 'after a stable period another lease loss may rejoin once');
  assert.equal(f.audio.stopped, false);
  f.close();
  await flush();

  for (const [status, pattern] of [[409, /room is full/], [403, /no longer have access/], [503, /Could not connect/]]) {
    let first = true;
    const failed = fixture({
      handler: ({ op }) => {
        if (op === 'join') {
          if (first) { first = false; return { sessionId: 's1', peers: [], iceServers: [] }; }
          throw { status };
        }
        if (op === 'poll') throw { status: 404 };
        if (op === 'active') return { active: true, participants: 1, video: false };
        return undefined;
      },
    });
    await flush();
    await failed.clock.advance(2500);
    assert.equal(failed.audio.stopped, true, `status ${status} closes media`);
    assert.match(failed.status(), pattern);
    assert.equal(failed.clock.pending, 0);
    failed.close();
  }
});

test('Android bridge client never requests /active or rejoins after a lease loss', async () => {
  let firstPoll = true;
  const f = fixture({
    bridge: true,
    handler: ({ op }) => {
      if (op === 'poll' && firstPoll) {
        firstPoll = false;
        throw { status: 404 };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(f.requests.some(r => r.op === 'active'), false);
  assert.equal(f.opCount('join'), 1);
  assert.match(f.status(), /call has ended/);
  assert.equal(f.audio.stopped, true);
  assert.equal(f.clock.pending, 0);
  f.close();
});

test('room heading includes the group name and join sends the requested media flag', async () => {
  const f = fixture({ video: true, groupName: 'Team Room' });
  await flush();
  assert.equal(f.dialog.children[0].textContent, 'Group video call · Team Room');
  assert.equal(f.dialog.attributes['aria-label'], 'Group video call · Team Room');
  assert.deepEqual(f.requests.find(r => r.op === 'join').body, { video: true });
  f.close();
  await flush();
});

test('redundant mute toggles coalesce into one flags signal while a description is in flight', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  const gate = deferred();
  let firstSignal = true;
  const f = fixture({
    handler: async ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      if (op === 'signal') {
        if (firstSignal) {
          firstSignal = false;
          await gate.promise;
        }
        return null;
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(f.opCount('signal'), 1);
  // Mute, unmute, mute while the first flags signal is still in flight.
  f.mic().onclick();
  f.mic().onclick();
  f.mic().onclick();
  assert.equal(f.opCount('signal'), 1, 'nothing else sends until the in-flight signal resolves');
  gate.resolve();
  await flush();
  const payloads = f.requests.filter(r => r.op === 'signal').map(r => JSON.parse(r.body.payload));
  assert.deepEqual(payloads[0], { muted: false, camera: false, batch: true });
  const flags = payloads.filter(p => typeof p.muted === 'boolean');
  assert.equal(flags.length, 2, 'intermediate mute states are coalesced');
  assert.deepEqual(flags[1], { muted: true, camera: false, batch: true });
  assert.ok(payloads.some(p => p.description?.type === 'offer'));
  f.close();
  await flush();
});

test('tile video elements are hidden from accessibility tree while tiles stay accessible', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: true };
  const f = fixture({
    video: true,
    handler: async ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return null;
    },
  });
  await flush();
  const grid = f.dialog.children[2];
  assert.equal(grid.children.length, 2, 'local and remote tiles rendered');
  for (const tile of grid.children) {
    assert.notEqual(tile.attributes['aria-hidden'], 'true', 'tile container stays accessible');
    const video = tile.children.find(child => child.tagName === 'VIDEO');
    assert.ok(video, 'tile contains a video element');
    assert.equal(video.attributes['aria-hidden'], 'true');
    assert.equal(video.tabIndex, -1);
    assert.equal(video.controls, false);
    assert.equal(video.disablePictureInPicture, true);
    assert.equal(video.attributes.controlslist, 'nodownload nofullscreen noremoteplayback');
  }
  f.close();
  await flush();
});
