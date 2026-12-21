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
  getMedia, handler, video = false, lang = 'en', groupName, bridge = false, onEnded, onClose, onPC,
} = {}) {
  const clock = createClock();
  const requests = [];
  const audio = makeTrack('audio');
  const cameraTrack = video ? makeTrack('video') : null;
  const defaultStream = makeStream(video ? [audio, cameraTrack] : [audio]);
  const docListeners = new Map();
  const doc = {
    body: makeElement('body'),
    visibilityState: 'visible',
    createElement: tag => makeElement(tag),
    createElementNS: (ns, tag) => makeElement(tag),
    addEventListener(type, fn) {
      if (!docListeners.has(type)) docListeners.set(type, new Set());
      docListeners.get(type).add(fn);
    },
    removeEventListener(type, fn) { docListeners.get(type)?.delete(fn); },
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
      this.transceivers = [];
      this.addedCandidates = [];
      this.offerOptions = [];
      this.closed = false;
      instances.push(this);
      onPC?.(this, instances.length - 1);
    }
    addTrack(track) {
      const sender = { track, replaceTrack: async next => { sender.track = next; } };
      this.senders.push(sender);
    }
    addTransceiver(kind, options) { this.transceivers.push({ kind, options }); }
    async createOffer(options) {
      this.offerOptions.push(options || {});
      return { type: 'offer', sdp: 'offer-sdp' };
    }
    async createAnswer() { return { type: 'answer', sdp: 'answer-sdp' }; }
    async setLocalDescription(description) { this.localDescription = { ...description }; }
    async setRemoteDescription(description) { this.remoteDescription = description; }
    async addIceCandidate(candidate) { this.addedCandidates.push(candidate); }
    getSenders() { return this.senders; }
    close() { this.closed = true; this.connectionState = 'closed'; }
    emitCandidate(candidate) { this.onicecandidate?.({ candidate }); }
    emitTrack(track) { this.ontrack?.({ track }); }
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
          ? constraints => getMedia({ audio, cameraTrack, stream: defaultStream, constraints })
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
    clock, requests, close, dialog, audio, cameraTrack, win, doc, instances,
    winListeners, docListeners,
    get polls() { return polls; },
    opCount: op => requests.filter(r => r.op === op).length,
    status: () => dialog.children[1].textContent,
    controls: () => dialog.children[3].children,
    mic: () => dialog.children[3].children[0],
    camera: () => dialog.children[3].children[1],
    leaveButton: () => dialog.children[3].children[2],
    grid: () => dialog.children[2],
    fallback: () => dialog.children[4],
    tile: index => dialog.children[2]?.children?.[index],
    player: index => dialog.children[2]?.children?.[index]?.children?.[1],
    remoteNotice: () => dialog.children[2]?.children[1]?.children?.[3]?.textContent ?? '',
    dispatchWin(type) {
      for (const fn of [...(winListeners.get(type) || [])]) fn({ type });
    },
    setVisibility(state) {
      doc.visibilityState = state;
      for (const fn of [...(docListeners.get('visibilitychange') || [])]) fn({ type: 'visibilitychange' });
    },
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

test('Android bridge client uses /active and rejoins once after a lease loss, keeping local capture', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  let losePoll = true;
  let joins = 0;
  const f = fixture({
    bridge: true,
    handler: ({ op }) => {
      if (op === 'join') {
        joins += 1;
        return { sessionId: 's' + joins, peers: [peer], iceServers: [] };
      }
      if (op === 'active') return { active: true, participants: 2, video: false };
      if (op === 'poll') {
        if (losePoll) {
          losePoll = false;
          throw { status: 404 };
        }
        return { peers: [peer], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(f.opCount('active'), 1, 'bridge confirms the room before rejoining');
  const activeReq = f.requests.find(r => r.op === 'active');
  assert.equal(activeReq.method, 'GET');
  assert.equal(activeReq.body, undefined, 'bridge active check sends no body');
  assert.equal(f.opCount('join'), 2);
  assert.equal(f.audio.stopped, false, 'capture is reused across the bridge rejoin');
  assert.equal(f.dialog.open, true);
  assert.equal(f.opCount('leave'), 0);
  assert.equal(f.instances.length, 2, 'rejoined bridge call creates a fresh peer connection');
  assert.equal(f.instances[0].closed, true);
  // A second lease loss before the rejoin is proven ends the call instead of looping.
  losePoll = true;
  await f.clock.advance(2000);
  await flush();
  assert.equal(f.opCount('active'), 1, 'second loss does not probe /active again');
  assert.equal(f.opCount('join'), 2, 'second loss does not rejoin again');
  assert.match(f.status(), /call has ended/);
  assert.equal(f.audio.stopped, true);
  assert.equal(f.clock.pending, 0);
  assert.equal(f.requests.filter(r => r.op === 'leave').at(-1)?.body.sessionId, 's2');
  f.close();
  await flush();
});

test('bridge lease recovery tolerates a failed /active and maps 401 to access loss', async () => {
  let firstPoll = true;
  const tolerated = fixture({
    bridge: true,
    handler: ({ op }) => {
      if (op === 'poll' && firstPoll) {
        firstPoll = false;
        throw { status: 404 };
      }
      if (op === 'active') throw { status: 0 };
      return undefined;
    },
  });
  await flush();
  assert.equal(tolerated.opCount('active'), 1);
  assert.equal(tolerated.opCount('join'), 2);
  assert.equal(tolerated.audio.stopped, false);
  tolerated.close();
  await flush();

  let deniedPoll = true;
  const denied = fixture({
    bridge: true,
    handler: ({ op }) => {
      if (op === 'poll' && deniedPoll) {
        deniedPoll = false;
        throw { status: 404 };
      }
      if (op === 'active') throw { status: 401 };
      return undefined;
    },
  });
  await flush();
  assert.equal(denied.opCount('active'), 1);
  assert.equal(denied.opCount('join'), 1, 'revoked access does not rejoin');
  assert.match(denied.status(), /no longer have access/);
  assert.equal(denied.audio.stopped, true);
  assert.equal(denied.clock.pending, 0);
  denied.close();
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

test('online and visibility resume trigger an immediate poll, reset backoff and clean up listeners', async () => {
  let polls = 0;
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'poll') {
        polls += 1;
        if (polls <= 2) throw { status: 503 };
        return { peers: [], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(polls, 1);
  assert.match(f.status(), /Reconnecting/);
  assert.equal(f.clock.nextDelay, 1000);
  // Hidden visibility changes do nothing.
  f.setVisibility('hidden');
  await flush();
  assert.equal(polls, 1);
  await f.clock.advance(200);
  // Becoming visible polls immediately instead of waiting out the remaining 800ms.
  f.setVisibility('visible');
  await flush();
  assert.equal(polls, 2);
  assert.equal(f.clock.nextDelay, 1000, 'backoff restarted from base after resume');
  // Another resume inside the short cooldown is ignored.
  f.setVisibility('hidden');
  f.setVisibility('visible');
  f.dispatchWin('online');
  await flush();
  assert.equal(polls, 2);
  await f.clock.advance(1000);
  await flush();
  assert.equal(polls, 3);
  assert.equal(f.status(), 'Waiting for others to join');
  assert.equal(f.clock.nextDelay, 2000, 'stable cadence after recovery');
  // The online event also wakes a stable poll timer early.
  await f.clock.advance(500);
  f.dispatchWin('online');
  await flush();
  assert.equal(polls, 4);
  f.close();
  await flush();
  assert.equal(f.winListeners.get('online')?.size || 0, 0, 'online listener removed on end');
  assert.equal(f.docListeners.get('visibilitychange')?.size || 0, 0, 'visibility listener removed on end');
  f.dispatchWin('online');
  f.setVisibility('visible');
  await flush();
  assert.equal(polls, 4, 'no polling after the call ended');
});

test('online during a stalled poll request replaces the request immediately and ignores the stale reply', async () => {
  const first = deferred();
  const second = deferred();
  let pollCalls = 0;
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'poll') {
        pollCalls += 1;
        if (pollCalls === 1) return first.promise;
        if (pollCalls === 2) return second.promise;
        return { peers: [], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(pollCalls, 1);
  f.dispatchWin('online');
  await flush();
  assert.equal(pollCalls, 2, 'fresh poll starts without waiting for the stalled request');
  // A late reply from the abandoned poll generation is ignored completely.
  first.resolve({
    peers: [{ sessionId: 'z-peer', displayName: 'Peer', video: false }],
    signals: [{ seq: 7, from: 'z-peer', payload: JSON.stringify({ muted: true, camera: false }) }],
  });
  await flush();
  assert.equal(f.dialog.children[2].children.length, 1, 'stale reply must not add peers or process signals');
  second.resolve({ peers: [], signals: [] });
  await flush();
  assert.equal(f.audio.stopped, false);
  assert.equal(f.status(), 'Waiting for others to join');
  await f.clock.advance(2000);
  await flush();
  assert.equal(f.opCount('poll'), 3, 'normal poll cadence resumes');
  f.close();
  await flush();
});

test('resume during signal handling waits for the active poll instead of overlapping', async () => {
  const gate = deferred();
  const peer = { sessionId: 'aaa', displayName: 'Peer', video: false };
  let firstPoll = true;
  const f = fixture({
    onPC: pc => {
      const setRemote = pc.setRemoteDescription.bind(pc);
      pc.setRemoteDescription = async description => {
        await gate.promise;
        return setRemote(description);
      };
    },
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'zzz', peers: [peer], iceServers: [] };
      if (op === 'poll') {
        if (firstPoll) {
          firstPoll = false;
          return {
            peers: [peer],
            signals: [{ seq: 1, from: 'aaa', payload: JSON.stringify({ description: { type: 'offer', sdp: 'remote-offer' } }) }],
          };
        }
        return { peers: [peer], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(f.opCount('poll'), 1);
  f.dispatchWin('online');
  await flush();
  assert.equal(f.opCount('poll'), 1, 'no overlapping poll while a signal is being applied');
  gate.resolve();
  await flush();
  assert.equal(f.instances[0].remoteDescription?.sdp, 'remote-offer');
  assert.ok(f.requests.some(r => r.op === 'signal' && JSON.parse(r.body.payload).description?.type === 'answer'));
  assert.equal(f.opCount('poll'), 1, 'successful in-flight poll clears the pending kick');
  assert.equal(f.audio.stopped, false);
  f.close();
  await flush();
});

test('offerer waits out the disconnected grace period, then sends a bounded ICE restart offer', async () => {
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
  const offers = () => f.instances.flatMap(item => item.offerOptions).filter(o => o.iceRestart === true).length;
  const offerSignals = () => f.requests.filter(r => r.op === 'signal')
    .map(r => JSON.parse(r.body.payload)).filter(p => p.description?.type === 'offer');
  assert.equal(offerSignals().length, 1, 'initial offer');
  assert.equal(offers(), 0);
  pc.setState('disconnected');
  assert.equal(f.remoteNotice(), 'Reconnecting…');
  await f.clock.advance(7999);
  assert.equal(offers(), 0, 'grace period not yet elapsed');
  assert.equal(offerSignals().length, 1);
  await f.clock.advance(1);
  await flush();
  assert.equal(f.remoteNotice(), 'Disconnected');
  assert.equal(offers(), 1, 'persistent disconnected triggers one ICE restart offer');
  assert.equal(offerSignals().length, 2);
  f.close();
  await flush();
});

test('reconnecting inside the disconnected grace window cancels ICE recovery', async () => {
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
  const offers = () => pc.offerOptions.filter(o => o.iceRestart === true).length;
  pc.setState('disconnected');
  await f.clock.advance(4000);
  pc.setState('connected');
  await flush();
  assert.equal(f.remoteNotice(), '');
  await f.clock.advance(10000);
  await flush();
  assert.equal(offers(), 0, 'recovered connection never restarts ICE');
  assert.equal(f.requests.filter(r => r.op === 'signal')
    .map(r => JSON.parse(r.body.payload)).filter(p => p.description?.type === 'offer').length, 1);
  f.close();
  await flush();
});

test('offerer ICE restart attempts are bounded with backoff and reset after reconnecting', async () => {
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
  const offers = () => pc.offerOptions.filter(o => o.iceRestart === true).length;
  pc.setState('failed');
  await flush();
  assert.equal(offers(), 1);
  assert.equal(f.remoteNotice(), 'Disconnected');
  await f.clock.advance(1999);
  assert.equal(offers(), 1);
  await f.clock.advance(1);
  await flush();
  assert.equal(offers(), 2);
  await f.clock.advance(3999);
  assert.equal(offers(), 2);
  await f.clock.advance(1);
  await flush();
  assert.equal(offers(), 3);
  // Exhausted: further timers and failed events never storm.
  await f.clock.advance(8000);
  pc.setState('failed');
  await flush();
  assert.equal(offers(), 3);
  // Connecting again clears the failure budget.
  pc.setState('connected');
  await flush();
  assert.equal(f.remoteNotice(), '');
  pc.setState('failed');
  await flush();
  assert.equal(offers(), 4, 'attempts reset after connected');
  f.close();
  await flush();
});

test('answerer sends rate-limited {restart:true} requests and never creates offers', async () => {
  const peer = { sessionId: 'aaa', displayName: 'Peer', video: false };
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'zzz', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  const restarts = () => f.requests.filter(r => r.op === 'signal')
    .map(r => JSON.parse(r.body.payload)).filter(p => p.restart === true);
  assert.equal(pc.offerOptions.length, 0, 'answerer never creates an offer');
  pc.setState('disconnected');
  await f.clock.advance(8000);
  await flush();
  assert.equal(f.remoteNotice(), 'Disconnected');
  assert.equal(restarts().length, 1);
  assert.deepEqual(restarts()[0], { restart: true });
  // A failed event inside the backoff window is rate-limited.
  pc.setState('failed');
  await flush();
  assert.equal(restarts().length, 1);
  await f.clock.advance(1999);
  assert.equal(restarts().length, 1);
  await f.clock.advance(1);
  await flush();
  assert.equal(restarts().length, 2);
  await f.clock.advance(4000);
  await flush();
  assert.equal(restarts().length, 3);
  await f.clock.advance(8000);
  await flush();
  assert.equal(restarts().length, 3, 'restart requests are capped per failure episode');
  pc.setState('connected');
  await flush();
  pc.setState('failed');
  await flush();
  assert.equal(restarts().length, 4, 'request budget resets after connected');
  assert.equal(pc.offerOptions.length, 0, 'answerer still never creates an offer');
  f.close();
  await flush();
});

test('offerer answers a peer {restart:true} request with a rate-limited ICE restart offer', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  let inject = false;
  let seq = 0;
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') {
        if (inject) {
          inject = false;
          seq += 1;
          return { peers: [peer], signals: [{ seq, from: 'z-peer', payload: JSON.stringify({ restart: true }) }] };
        }
        return { peers: [peer], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  pc.setState('connected');
  const offers = () => f.instances.flatMap(item => item.offerOptions).filter(o => o.iceRestart === true).length;
  // Initial poll cadence is 1s while the peer is still connecting.
  inject = true;
  await f.clock.advance(1000);
  await flush();
  assert.equal(offers(), 1, 'restart request triggers an ICE restart offer even while our side is connected');
  // Duplicate request inside the backoff window is ignored.
  inject = true;
  f.dispatchWin('online');
  await flush();
  assert.equal(offers(), 1, 'duplicate restart request is rate-limited');
  // After the window, a new request is allowed, bounded by the attempt cap.
  await f.clock.advance(2000);
  await flush();
  inject = true;
  await f.clock.advance(2000);
  await flush();
  assert.equal(offers(), 2);
  f.close();
  await flush();
});

test('no ICE restart happens for closed peers, ended calls, or while recovering a lease', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  const baseHandler = ({ op }) => {
    if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
    if (op === 'poll') return { peers: [peer], signals: [] };
    return undefined;
  };
  const closedCase = fixture({ handler: baseHandler });
  await flush();
  const pc1 = closedCase.instances[0];
  pc1.setState('closed');
  await flush();
  pc1.setState('failed');
  await closedCase.clock.advance(10000);
  await flush();
  assert.equal(pc1.offerOptions.filter(o => o.iceRestart === true).length, 0,
    'closed peer connection never restarts');
  closedCase.close();
  await flush();

  const endedCase = fixture({ handler: baseHandler });
  await flush();
  const pc2 = endedCase.instances[0];
  endedCase.close();
  await flush();
  pc2.setState('failed');
  await endedCase.clock.advance(10000);
  await flush();
  assert.equal(pc2.offerOptions.filter(o => o.iceRestart === true).length, 0, 'ended call never restarts');

  const gate = deferred();
  let recoverJoin = 0;
  let firstPoll = true;
  const recoveringCase = fixture({
    handler: ({ op }) => {
      if (op === 'join') {
        recoverJoin += 1;
        return { sessionId: 's' + recoverJoin, peers: [peer], iceServers: [] };
      }
      if (op === 'active') return gate.promise;
      if (op === 'poll') {
        if (firstPoll) {
          firstPoll = false;
          throw { status: 404 };
        }
        return { peers: [peer], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(recoveringCase.opCount('active'), 1, 'lease recovery is waiting on /active');
  const pc3 = recoveringCase.instances[0];
  pc3.setState('failed');
  await recoveringCase.clock.advance(9000);
  await flush();
  assert.equal(pc3.offerOptions.filter(o => o.iceRestart === true).length, 0,
    'no ICE restart while recovering the room lease');
  assert.equal(recoveringCase.instances.length, 1);
  gate.resolve({ active: true, participants: 2, video: false });
  await flush();
  assert.equal(recoveringCase.instances.length, 2, 'recovery created a fresh peer connection');
  assert.equal(pc3.closed, true);
  recoveringCase.close();
  await flush();
});

test('one invalid candidate never blocks the rest of a batch or fails the room', async () => {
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
              { seq: 1, from: 'aaa', payload: JSON.stringify({ candidates: [{ candidate: 'early-bad' }, { candidate: 'early-good' }], batch: true }) },
            ],
          };
        }
        if (pollCount === 2) {
          return {
            peers: [peer],
            signals: [
              { seq: 2, from: 'aaa', payload: JSON.stringify({ description: { type: 'offer', sdp: 'remote-offer' }, batch: true }) },
              { seq: 3, from: 'aaa', payload: JSON.stringify({ candidates: [{ candidate: 'bad-1' }, { candidate: 'good-1' }, { candidate: 'bad-2' }, { candidate: 'good-2' }], batch: true }) },
              { seq: 4, from: 'aaa', payload: JSON.stringify({ candidate: { candidate: 'good-3' } }) },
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
  const original = pc.addIceCandidate.bind(pc);
  const attempts = [];
  pc.addIceCandidate = async candidate => {
    attempts.push(candidate.candidate);
    if (candidate.candidate.includes('bad')) throw new Error('invalid candidate');
    return original(candidate);
  };
  assert.equal(pc.addedCandidates.length, 0, 'early candidates wait for the remote description');
  await f.clock.advance(1000);
  await flush();
  assert.equal(pc.remoteDescription?.sdp, 'remote-offer');
  assert.deepEqual(attempts, ['early-bad', 'early-good', 'bad-1', 'good-1', 'bad-2', 'good-2', 'good-3']);
  assert.deepEqual(pc.addedCandidates.map(c => c.candidate), ['early-good', 'good-1', 'good-2', 'good-3']);
  assert.equal(f.audio.stopped, false);
  assert.equal(f.dialog.open, true);
  assert.equal(f.opCount('leave'), 0);
  assert.doesNotMatch(f.status(), /Disconnected/);
  await f.clock.advance(1000);
  await flush();
  assert.ok(f.opCount('poll') >= 3, 'poll loop continues after invalid candidates');
  f.close();
  await flush();
});

test('malformed signals are isolated and later descriptions still apply', async () => {
  const peer = { sessionId: 'aaa', displayName: 'Peer', video: false };
  let pollCount = 0;
  const f = fixture({
    onPC: pc => {
      const original = pc.setRemoteDescription.bind(pc);
      pc.setRemoteDescription = async description => {
        if (description.sdp === 'bad-offer') throw new Error('invalid sdp');
        return original(description);
      };
    },
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'zzz', peers: [peer], iceServers: [] };
      if (op === 'poll') {
        pollCount += 1;
        if (pollCount === 1) {
          return {
            peers: [peer],
            signals: [
              { seq: 1, from: 'aaa', payload: 'not-json{' },
              { seq: 2, from: 'aaa', payload: JSON.stringify({ description: { type: 'offer', sdp: 'bad-offer' } }) },
              { seq: 3, from: 'aaa', payload: JSON.stringify({ description: { type: 'answer', sdp: 'wrong-type' } }) },
              { seq: 4, from: 'aaa', payload: JSON.stringify({ description: { type: 'offer', sdp: 'good-offer' } }) },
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
  assert.equal(pc.remoteDescription?.sdp, 'good-offer');
  assert.ok(f.requests.some(r => r.op === 'signal' && JSON.parse(r.body.payload).description?.type === 'answer'));
  assert.equal(f.opCount('leave'), 0);
  assert.equal(f.audio.stopped, false);
  assert.equal(f.dialog.open, true);
  assert.equal(pollCount, 1);
  await f.clock.advance(1000);
  await flush();
  assert.equal(pollCount, 2, 'poll loop continues after malformed signals');
  f.close();
  await flush();
});

test('initial join retries a transient failure once and then succeeds', async () => {
  let joins = 0;
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') {
        joins += 1;
        if (joins === 1) throw { status: 503 };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(f.opCount('join'), 1);
  assert.equal(f.audio.stopped, false, 'call waits during the bounded join retry');
  assert.equal(f.clock.nextDelay, 400);
  assert.equal(f.controls()[0].disabled, true);
  await f.clock.advance(399);
  assert.equal(f.opCount('join'), 1);
  await f.clock.advance(1);
  await flush();
  assert.equal(f.opCount('join'), 2);
  assert.equal(f.audio.stopped, false);
  assert.equal(f.controls()[0].disabled, false);
  assert.equal(f.opCount('leave'), 0);
  f.close();
  await flush();
  assert.equal(f.audio.stopped, true);
});

test('initial join honors short Retry-After, rejects long waits and never retries access errors', async () => {
  let limited = true;
  const limitedCase = fixture({
    handler: ({ op }) => {
      if (op === 'join' && limited) {
        limited = false;
        throw { status: 429, retryAfterSeconds: 1 };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(limitedCase.opCount('join'), 1);
  assert.equal(limitedCase.clock.nextDelay, 1000);
  await limitedCase.clock.advance(999);
  assert.equal(limitedCase.opCount('join'), 1);
  await limitedCase.clock.advance(1);
  await flush();
  assert.equal(limitedCase.opCount('join'), 2);
  assert.equal(limitedCase.audio.stopped, false);
  limitedCase.close();
  await flush();

  const longCase = fixture({
    handler: ({ op }) => {
      if (op === 'join') throw { status: 429, retryAfterSeconds: 30 };
    },
  });
  await flush();
  assert.equal(longCase.opCount('join'), 1);
  assert.match(longCase.status(), /Could not connect/);
  assert.equal(longCase.audio.stopped, true);
  assert.equal(longCase.clock.pending, 0);
  longCase.close();

  for (const [status, pattern] of [
    [401, /no longer have access/], [403, /no longer have access/],
    [404, /no longer have access/], [409, /room is full/],
  ]) {
    const permanent = fixture({
      handler: ({ op }) => {
        if (op === 'join') throw { status };
      },
    });
    await flush();
    assert.equal(permanent.opCount('join'), 1, `status ${status} is not retried`);
    assert.match(permanent.status(), pattern);
    assert.equal(permanent.audio.stopped, true);
    assert.equal(permanent.clock.pending, 0);
    permanent.close();
  }
});

test('initial join retries at most twice and cancels cleanly during the retry wait', async () => {
  const exhausted = fixture({
    handler: ({ op }) => {
      if (op === 'join') throw new Error('network down');
    },
  });
  await flush();
  assert.equal(exhausted.opCount('join'), 1);
  await exhausted.clock.advance(400);
  await flush();
  assert.equal(exhausted.opCount('join'), 2);
  assert.match(exhausted.status(), /Could not connect/);
  assert.equal(exhausted.audio.stopped, true);
  assert.equal(exhausted.clock.pending, 0);
  exhausted.close();

  const cancelled = fixture({
    handler: ({ op }) => {
      if (op === 'join') throw { status: 503 };
    },
  });
  await flush();
  assert.equal(cancelled.opCount('join'), 1);
  assert.equal(cancelled.clock.nextDelay, 400);
  cancelled.close();
  await flush();
  assert.equal(cancelled.opCount('join'), 1, 'no join retry after the user leaves');
  assert.equal(cancelled.audio.stopped, true);
  assert.equal(cancelled.dialog.removed, true);
  assert.equal(cancelled.clock.pending, 0);
});

test('video join falls back to voice when camera capture fails for non-permission reasons', async () => {
  for (const errorName of ['NotFoundError', 'NotReadableError', 'OverconstrainedError', 'AbortError', 'SecurityError', 'Error']) {
    const calls = [];
    const f = fixture({
      video: true,
      getMedia: async ({ audio, constraints }) => {
        calls.push(constraints);
        if (calls.length === 1) throw errorName === 'Error' ? new Error('camera failed') : { name: errorName };
        return makeStream([audio]);
      },
    });
    await flush();
    assert.equal(calls.length, 2, `${errorName}: audio-only fallback capture attempted`);
    assert.notEqual(calls[0].video, false, `${errorName}: first request asked for video`);
    assert.deepEqual(calls[1], { audio: { echoCancellation: true, noiseSuppression: true }, video: false });
    assert.deepEqual(f.requests.find(r => r.op === 'join').body, { video: false }, `${errorName}: joins as voice`);
    assert.equal(f.audio.stopped, false);
    assert.equal(f.dialog.open, true);
    assert.equal(f.camera().hidden, true, 'camera control is hidden after fallback');
    assert.equal(f.camera().disabled, true, 'camera control stays disabled');
    assert.equal(f.camera().onclick, undefined, 'camera retry handler is not attached');
    assert.equal(f.mic().disabled, false);
    assert.equal(f.mic().attributes['aria-pressed'], 'false');
    const notice = f.fallback();
    assert.equal(notice.hidden, false);
    assert.equal(notice.attributes.role, 'status');
    assert.equal(notice.textContent, 'Camera unavailable. Joined with voice.');
    assert.equal(f.dialog.children[0].textContent, 'Group audio call');
    assert.equal(f.dialog.attributes['aria-label'], 'Group audio call');
    assert.equal(f.status(), 'Waiting for others to join');
    assert.equal(f.opCount('leave'), 0);
    f.close();
    await flush();
    assert.equal(f.audio.stopped, true);
  }

  const vi = fixture({
    video: true,
    lang: 'vi',
    groupName: 'Nhóm',
    getMedia: async ({ audio, constraints }) => {
      if (constraints.video) throw { name: 'NotFoundError' };
      return makeStream([audio]);
    },
  });
  await flush();
  assert.equal(vi.dialog.children[0].textContent, 'Gọi thoại nhóm · Nhóm');
  assert.equal(vi.dialog.attributes['aria-label'], 'Gọi thoại nhóm · Nhóm');
  assert.equal(vi.fallback().textContent, 'Không mở được camera. Đã tham gia bằng giọng nói.');
  assert.equal(vi.fallback().hidden, false);
  assert.deepEqual(vi.requests.find(r => r.op === 'join').body, { video: false });
  vi.close();
  await flush();
});

test('video join permission denial stays terminal and never retries as voice', async () => {
  const calls = [];
  const f = fixture({
    video: true,
    getMedia: async ({ constraints }) => {
      calls.push(constraints);
      throw { name: 'NotAllowedError' };
    },
  });
  await flush();
  assert.equal(calls.length, 1, 'no second audio-only getUserMedia after permission denial');
  assert.match(f.status(), /Allow microphone access/);
  assert.deepEqual(f.requests, []);
  assert.equal(f.clock.pending, 0);
  assert.equal(f.dialog.open, true);
  assert.equal(f.leaveButton().lastElementChild.textContent, 'Close');
  assert.equal(f.grid().hidden, true);
  assert.equal(f.mic().hidden, true);
  assert.equal(f.camera().hidden, true);
  assert.equal(f.fallback().hidden, true);
  assert.equal(f.dialog.children[0].textContent, 'Group video call');
  f.close();
});

test('failed audio-only fallback shows the existing media error without joining', async () => {
  let calls = 0;
  const f = fixture({
    video: true,
    getMedia: async () => {
      calls += 1;
      throw { name: calls === 1 ? 'NotFoundError' : 'NotReadableError' };
    },
  });
  await flush();
  assert.equal(calls, 2);
  assert.match(f.status(), /Could not open the microphone or camera/);
  assert.deepEqual(f.requests, []);
  assert.equal(f.clock.pending, 0);
  assert.equal(f.leaveButton().lastElementChild.textContent, 'Close');
  assert.equal(f.fallback().hidden, true, 'terminal error replaces the fallback notice');
  assert.equal(f.grid().hidden, true);
  f.close();
});

test('closing during audio fallback stops the late stream without joining', async () => {
  const late = deferred();
  const calls = [];
  const f = fixture({
    video: true,
    getMedia: ({ constraints }) => {
      calls.push(constraints);
      if (constraints.video) return Promise.reject({ name: 'NotFoundError' });
      return late.promise;
    },
  });
  await flush();
  assert.equal(calls.length, 2, 'audio-only fallback started');
  f.close();
  const track = makeTrack('audio');
  late.resolve(makeStream([track]));
  await flush();
  assert.equal(track.stopped, true, 'late fallback capture is released on close');
  assert.deepEqual(f.requests, []);
  assert.equal(f.dialog.removed, true);
  assert.equal(f.clock.pending, 0);

  const first = deferred();
  let requestCount = 0;
  const before = fixture({
    video: true,
    getMedia: () => {
      requestCount += 1;
      return first.promise;
    },
  });
  await flush();
  before.close();
  first.reject({ name: 'NotFoundError' });
  await flush();
  assert.equal(requestCount, 1, 'no fallback capture starts after the room already closed');
  assert.deepEqual(before.requests, []);
  assert.equal(before.dialog.removed, true);
  assert.equal(before.clock.pending, 0);
});

test('voice fallback offerer negotiates recvonly video and receives the remote answer and camera', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: true };
  const remoteVideo = makeTrack('video');
  const f = fixture({
    video: true,
    getMedia: async ({ audio, constraints }) => {
      if (constraints.video) throw { name: 'NotFoundError' };
      return makeStream([audio]);
    },
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') {
        return {
          peers: [peer],
          signals: [{
            seq: 1, from: 'z-peer',
            payload: JSON.stringify({ description: { type: 'answer', sdp: 'remote-answer' }, batch: true }),
          }],
        };
      }
      return undefined;
    },
  });
  await flush();
  assert.deepEqual(f.requests.find(r => r.op === 'join').body, { video: false });
  const pc = f.instances[0];
  assert.equal(pc.senders.length, 1, 'only the microphone track is sent locally');
  assert.deepEqual(pc.transceivers, [{ kind: 'video', options: { direction: 'recvonly' } }],
    'offerer adds a video m-line so it can receive the remote camera');
  const payloads = () => f.requests.filter(r => r.op === 'signal').map(r => JSON.parse(r.body.payload));
  const flags = () => payloads().filter(p => typeof p.muted === 'boolean');
  assert.ok(payloads().some(p => p.description?.type === 'offer'));
  assert.deepEqual(flags(), [{ muted: false, camera: false, batch: true }]);
  assert.equal(pc.remoteDescription?.sdp, 'remote-answer');
  assert.equal(f.player(1).classList.contains('gc-visible'), false);
  pc.emitTrack(remoteVideo);
  await flush();
  assert.equal(f.player(1).classList.contains('gc-visible'), true, 'remote camera becomes visible');
  assert.equal(f.player(0).classList.contains('gc-visible'), false, 'local tile has no camera preview');
  f.mic().onclick();
  await flush();
  assert.deepEqual(flags().at(-1), { muted: true, camera: false, batch: true });
  assert.equal(f.player(1).classList.contains('gc-visible'), true, 'muting local voice keeps the remote camera visible');
  f.close();
  await flush();
});

test('voice fallback answerer answers a remote video offer and shows the remote camera', async () => {
  const peer = { sessionId: 'aaa', displayName: 'Peer', video: true };
  const remoteVideo = makeTrack('video');
  const f = fixture({
    video: true,
    getMedia: async ({ audio, constraints }) => {
      if (constraints.video) throw { name: 'NotReadableError' };
      return makeStream([audio]);
    },
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'zzz', peers: [peer], iceServers: [] };
      if (op === 'poll') {
        return {
          peers: [peer],
          signals: [{
            seq: 1, from: 'aaa',
            payload: JSON.stringify({ description: { type: 'offer', sdp: 'remote-offer' }, batch: true }),
          }],
        };
      }
      return undefined;
    },
  });
  await flush();
  assert.deepEqual(f.requests.find(r => r.op === 'join').body, { video: false });
  const pc = f.instances[0];
  assert.equal(pc.offerOptions.length, 0, 'answerer never creates an offer');
  assert.equal(pc.transceivers.length, 0, 'answerer relies on the remote offer m-lines');
  assert.equal(pc.remoteDescription?.sdp, 'remote-offer');
  const answer = f.requests.filter(r => r.op === 'signal').map(r => JSON.parse(r.body.payload))
    .find(p => p.description?.type === 'answer');
  assert.equal(answer?.description.sdp, 'answer-sdp');
  assert.equal(answer?.batch, true);
  pc.emitTrack(remoteVideo);
  await flush();
  assert.equal(f.player(1).classList.contains('gc-visible'), true, 'remote camera becomes visible');
  assert.equal(f.player(0).classList.contains('gc-visible'), false, 'local tile has no camera preview');
  f.close();
  await flush();
});

test('camera off, camera on then mute keeps camera true locally and in flags', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: true };
  const f = fixture({
    video: true,
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  const flags = () => f.requests.filter(r => r.op === 'signal').map(r => JSON.parse(r.body.payload))
    .filter(p => typeof p.muted === 'boolean');
  assert.deepEqual(flags(), [{ muted: false, camera: true, batch: true }]);
  assert.equal(f.player(0).classList.contains('gc-visible'), true, 'initial local preview is live');

  f.camera().onclick();
  await flush();
  assert.equal(f.cameraTrack.enabled, false);
  assert.equal(f.camera().lastElementChild.textContent, 'Camera on');
  assert.equal(f.player(0).classList.contains('gc-visible'), false);
  assert.deepEqual(flags().at(-1), { muted: false, camera: false, batch: true });

  f.camera().onclick();
  await flush();
  assert.equal(f.cameraTrack.enabled, true);
  assert.equal(f.camera().lastElementChild.textContent, 'Camera off');
  assert.equal(f.player(0).classList.contains('gc-visible'), true, 'local preview returns after camera on');
  assert.deepEqual(flags().at(-1), { muted: false, camera: true, batch: true });

  f.mic().onclick();
  await flush();
  assert.equal(f.audio.enabled, false);
  assert.equal(f.cameraTrack.enabled, true, 'muting the microphone never disables the camera track');
  assert.equal(f.camera().lastElementChild.textContent, 'Camera off');
  assert.equal(f.camera().attributes['aria-pressed'], 'false');
  assert.equal(f.mic().lastElementChild.textContent, 'Unmute');
  assert.equal(f.mic().attributes['aria-pressed'], 'true');
  assert.equal(f.player(0).classList.contains('gc-visible'), true, 'local preview stays live while muted');
  assert.equal(f.tile(0).children[3].textContent, 'Muted');
  assert.deepEqual(flags(), [
    { muted: false, camera: true, batch: true },
    { muted: false, camera: false, batch: true },
    { muted: false, camera: true, batch: true },
    { muted: true, camera: true, batch: true },
  ]);
  f.close();
  await flush();
});

test('sendFlags dedupes identical muted+camera state and resends when either flag changes', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: true };
  const f = fixture({
    video: true,
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  const flags = () => f.requests.filter(r => r.op === 'signal').map(r => JSON.parse(r.body.payload))
    .filter(p => typeof p.muted === 'boolean');
  assert.deepEqual(flags(), [{ muted: false, camera: true, batch: true }]);
  f.camera().onclick();
  await flush();
  assert.deepEqual(flags().at(-1), { muted: false, camera: false, batch: true });
  const count = flags().length;
  // The already-disabled camera ending changes no advertised state: same key, no resend.
  f.cameraTrack.readyState = 'ended';
  f.cameraTrack.listeners.ended?.();
  await flush();
  assert.equal(flags().length, count, 'identical muted:camera key is deduped');
  assert.equal(f.camera().lastElementChild.textContent, 'Camera on');
  // Muting changes the key; the camera flag stays present and accurate.
  f.mic().onclick();
  await flush();
  assert.equal(flags().length, count + 1);
  assert.deepEqual(flags().at(-1), { muted: true, camera: false, batch: true });
  f.close();
  await flush();
});

test('remote camera tile stays visible when a muted+camera flags update arrives', async () => {
  const peer = { sessionId: 'aaa', displayName: 'Ana', video: true };
  const remoteVideo = makeTrack('video');
  const inbox = [];
  const deliver = (seq, payload) => {
    inbox.push({ seq, from: 'aaa', payload: JSON.stringify(payload) });
  };
  const f = fixture({
    video: false,
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'zzz', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: inbox.splice(0) };
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  pc.setState('connected');
  pc.emitTrack(remoteVideo);
  await flush();
  assert.equal(f.player(1).classList.contains('gc-visible'), true, 'remote camera starts visible');
  assert.equal(f.remoteNotice(), '');

  deliver(1, { muted: true, camera: true, batch: true });
  await f.clock.advance(1000);
  assert.equal(f.remoteNotice(), 'Muted');
  assert.equal(f.player(1).classList.contains('gc-visible'), true, 'audio mute must not hide remote video');
  assert.equal(remoteVideo.readyState, 'live');
  assert.equal(remoteVideo.enabled, true);

  deliver(2, { muted: false, camera: true, batch: true });
  await f.clock.advance(2000);
  assert.equal(f.remoteNotice(), '');
  assert.equal(f.player(1).classList.contains('gc-visible'), true);

  deliver(3, { muted: true, camera: false, batch: true });
  await f.clock.advance(2000);
  assert.equal(f.remoteNotice(), 'Muted');
  assert.equal(f.player(1).classList.contains('gc-visible'), false, 'camera off hides remote video');

  deliver(4, { muted: false, camera: true, batch: true });
  await f.clock.advance(2000);
  assert.equal(f.remoteNotice(), '');
  assert.equal(f.player(1).classList.contains('gc-visible'), true, 'camera on shows remote video again');
  f.close();
  await flush();
});

test('transient remote track mute keeps an active camera visible; camera off and ended still hide', async () => {
  const peer = { sessionId: 'aaa', displayName: 'Ana', video: true };
  const remoteVideo = makeTrack('video');
  const inbox = [];
  const deliver = (seq, payload) => {
    inbox.push({ seq, from: 'aaa', payload: JSON.stringify(payload) });
  };
  const f = fixture({
    video: false,
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'zzz', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: inbox.splice(0) };
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  pc.setState('connected');
  pc.emitTrack(remoteVideo);
  await flush();
  const visible = () => f.player(1).classList.contains('gc-visible');
  assert.equal(visible(), true);

  // Software-emulator/network stall: the receiver track reports muted while the
  // peer camera flag is still on. The video must stay visible instead of flashing initials.
  remoteVideo.muted = true;
  remoteVideo.onmute?.();
  await flush();
  assert.equal(visible(), true, 'muted track with camera flag on stays visible');
  deliver(1, { muted: true, camera: true, batch: true });
  await f.clock.advance(1000);
  assert.equal(f.remoteNotice(), 'Muted');
  assert.equal(visible(), true);

  // Camera off still hides the tile through the flag while the receiver track is live.
  deliver(2, { muted: false, camera: false, batch: true });
  await f.clock.advance(2000);
  assert.equal(visible(), false, 'camera false hides remote video');

  // Camera back on shows it again; a later unmute refresh keeps it visible.
  deliver(3, { muted: false, camera: true, batch: true });
  await f.clock.advance(2000);
  assert.equal(visible(), true, 'camera on shows remote video again');
  remoteVideo.muted = false;
  remoteVideo.onunmute?.();
  await flush();
  assert.equal(visible(), true, 'unmute refresh keeps remote video visible');

  // An ended track always hides the player, even with the camera flag still on.
  remoteVideo.readyState = 'ended';
  remoteVideo.onended?.();
  await flush();
  assert.equal(visible(), false, 'ended remote track hides video');
  f.close();
  await flush();
});

test('flags update dropped by a full signal queue is delivered after the backlog drains', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: true };
  const gate = deferred();
  let held = false;
  const f = fixture({
    video: true,
    handler: async ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      if (op === 'signal') {
        if (!held) {
          held = true;
          await gate.promise;
        }
        return null;
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(f.opCount('signal'), 1, 'initial flags signal is held in flight');
  const pc = f.instances[0];
  // Complete gathering so each candidate flushes immediately as its own batch.
  pc.completeGathering();
  await flush();
  // Queue now holds the initial offer description plus 63 candidate batches = 64 items.
  for (let i = 0; i < 63; i += 1) pc.emitCandidate({ candidate: 'queued-' + i, sdpMid: '0' });
  await flush();
  assert.equal(f.opCount('signal'), 1, 'nothing drains while the first signal is in flight');

  // Both media toggles happen while the queue is full and has no flags entry.
  f.mic().onclick();
  f.camera().onclick();
  await flush();
  assert.equal(f.opCount('signal'), 1, 'no parallel drain starts while the first signal is held');

  gate.resolve();
  await flush();
  const payloads = f.requests.filter(r => r.op === 'signal').map(r => JSON.parse(r.body.payload));
  const flags = payloads.filter(p => typeof p.muted === 'boolean');
  assert.equal(payloads.filter(p => p.description?.type === 'offer').length, 1,
    'queued offer description was not dropped for the flags update');
  assert.equal(payloads.filter(p => Array.isArray(p.candidates)).length, 63,
    'all queued candidate batches were delivered');
  assert.deepEqual(flags, [
    { muted: false, camera: true, batch: true },
    { muted: true, camera: false, batch: true },
  ], 'latest mute+camera state is delivered after the backlog');
  assert.deepEqual(payloads.at(-1), { muted: true, camera: false, batch: true });
  assert.equal(payloads.length, 66);
  f.close();
  await flush();
});
