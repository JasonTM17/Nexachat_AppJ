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
    tagName: String(tag).toUpperCase(), className: '', textContent: '', hidden: false, disabled: false, volume: 1,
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

function makeTrack(kind = 'audio', options = {}) {
  const track = {
    kind, enabled: true, readyState: 'live', stopped: false,
    settings: { ...(options.settings || {}) },
    appliedConstraints: [], listenerSets: {}, listeners: {},
    stop() { this.stopped = true; this.readyState = 'ended'; },
    addEventListener(type, listener) {
      const set = this.listenerSets[type] || (this.listenerSets[type] = []);
      if (!set.includes(listener)) set.push(listener);
      this.listeners[type] = listener;
    },
    removeEventListener(type, listener) {
      const set = this.listenerSets[type];
      if (!set) return;
      const index = set.indexOf(listener);
      if (index >= 0) set.splice(index, 1);
      this.listeners[type] = set.at(-1);
    },
    emit(type) {
      for (const listener of [...(this.listenerSets[type] || [])]) listener({ type });
    },
    getSettings() { return { ...this.settings }; },
    async applyConstraints(constraints) {
      const next = { ...constraints };
      if (options.onApplyConstraints) {
        const result = await options.onApplyConstraints(next, this);
        if (result === false) return undefined;
        if (result && typeof result === 'object') Object.assign(next, result);
      }
      this.appliedConstraints.push({ ...constraints });
      Object.assign(this.settings, next);
      return undefined;
    },
  };
  if (options.deviceId) track.settings.deviceId = options.deviceId;
  return track;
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
  devices, supportedConstraints, audioContext, sink, volumeWritable = true, storage, audioOptions = {},
} = {}) {
  const clock = createClock();
  const requests = [];
  const audio = makeTrack('audio', audioOptions);
  const cameraTrack = video ? makeTrack('video') : null;
  const defaultStream = makeStream(video ? [audio, cameraTrack] : [audio]);
  const docListeners = new Map();
  const doc = {
    body: makeElement('body'),
    visibilityState: 'visible',
    createElement: tag => {
      const node = makeElement(tag);
      if (tag === 'video') {
        if (sink) {
          node.sinkCalls = [];
          node.setSinkId = id => {
            node.sinkCalls.push(id);
            if (typeof sink === 'function') return sink(node, id);
            node.sinkId = id;
            return Promise.resolve();
          };
        }
        if (!volumeWritable) {
          Object.defineProperty(node, 'volume', { get: () => 1, set: () => {}, configurable: true });
        }
      }
      return node;
    },
    createElementNS: (ns, tag) => makeElement(tag),
    addEventListener(type, fn) {
      if (!docListeners.has(type)) docListeners.set(type, new Set());
      docListeners.get(type).add(fn);
    },
    removeEventListener(type, fn) { docListeners.get(type)?.delete(fn); },
  };
  const mdListeners = new Map();
  const winListeners = new Map();
  const instances = [];
  class FakeStream {
    constructor(tracks = []) { this.tracks = [...tracks]; }
    addTrack(track) { this.tracks.push(track); }
    getTracks() { return [...this.tracks]; }
    getVideoTracks() { return this.tracks.filter(t => t.kind === 'video'); }
    getAudioTracks() { return this.tracks.filter(t => t.kind === 'audio'); }
  }
  class FakePC {
    constructor(config) {
      this.config = config;
      this.connectionState = 'new';
      this.signalingState = 'stable';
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
      const sender = {
        track,
        parameterCalls: [],
        replaceTrack: async next => { sender.track = next; },
        getParameters() {
          return { encodings: [{ maxBitrate: undefined, active: true }], transactionId: 't' };
        },
        async setParameters(params) {
          sender.parameterCalls.push(structuredClone(params));
        },
      };
      this.senders.push(sender);
    }
    addTransceiver(kind, options) { this.transceivers.push({ kind, options }); }
    async createOffer(options) {
      if (this.signalingState !== 'stable' && this.signalingState !== 'have-local-offer') {
        throw new Error('InvalidStateError: cannot create offer in ' + this.signalingState);
      }
      this.offerOptions.push(options || {});
      return { type: 'offer', sdp: 'offer-sdp' };
    }
    async createAnswer() {
      if (this.signalingState !== 'have-remote-offer') {
        throw new Error('InvalidStateError: cannot create answer in ' + this.signalingState);
      }
      return { type: 'answer', sdp: 'answer-sdp' };
    }
    async setLocalDescription(description) {
      if (description.type === 'offer') {
        if (this.signalingState !== 'stable' && this.signalingState !== 'have-local-offer') {
          throw new Error('InvalidStateError: cannot set local offer in ' + this.signalingState);
        }
        this.localDescription = { ...description };
        this.signalingState = 'have-local-offer';
      } else if (description.type === 'answer') {
        if (this.signalingState !== 'have-remote-offer') {
          throw new Error('InvalidStateError: cannot set local answer in ' + this.signalingState);
        }
        this.localDescription = { ...description };
        this.signalingState = 'stable';
      } else {
        throw new Error('Unsupported local description type ' + description.type);
      }
    }
    async setRemoteDescription(description) {
      if (description.type === 'answer') {
        // Chrome accepts an answer only while a local offer is outstanding.
        if (this.signalingState !== 'have-local-offer') {
          throw new Error('InvalidStateError: answer requires have-local-offer, got ' + this.signalingState);
        }
        this.remoteDescription = description;
        this.signalingState = 'stable';
      } else if (description.type === 'offer') {
        if (this.signalingState === 'closed' || this.signalingState === 'have-local-offer') {
          throw new Error('InvalidStateError: cannot set remote offer in ' + this.signalingState);
        }
        this.remoteDescription = description;
        this.signalingState = 'have-remote-offer';
      } else {
        throw new Error('Unsupported remote description type ' + description.type);
      }
    }
    async addIceCandidate(candidate) { this.addedCandidates.push(candidate); }
    getSenders() { return this.senders; }
    close() {
      this.closed = true;
      this.connectionState = 'closed';
      this.signalingState = 'closed';
    }
    emitCandidate(candidate) { this.onicecandidate?.({ candidate }); }
    emitTrack(track) { this.ontrack?.({ track }); }
    completeGathering() {
      this.iceGatheringState = 'complete';
      this.onicegatheringstatechange?.();
    }
    setState(state) {
      this.connectionState = state;
      if (state === 'closed') this.signalingState = 'closed';
      this.onconnectionstatechange?.();
    }
  }
  const mediaDevices = {
    getUserMedia: getMedia
      ? constraints => getMedia({ audio, cameraTrack, stream: defaultStream, constraints })
      : async () => defaultStream,
    addEventListener(type, fn) {
      if (!mdListeners.has(type)) mdListeners.set(type, new Set());
      mdListeners.get(type).add(fn);
    },
    removeEventListener(type, fn) { mdListeners.get(type)?.delete(fn); },
  };
  if (devices !== undefined) {
    mediaDevices.enumerateDevices = typeof devices === 'function' ? devices : async () => devices;
  }
  if (supportedConstraints !== undefined) {
    mediaDevices.getSupportedConstraints = () => supportedConstraints;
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
    navigator: { mediaDevices },
    ...(audioContext ? { AudioContext: audioContext } : {}),
    ...(storage !== undefined ? { localStorage: storage } : {}),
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
      requests.push({ op, method, body, keepalive: Boolean(options.keepalive), at: clock.time });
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
  const audioPanel = dialog.children[5];
  return {
    clock, requests, close, dialog, audio, cameraTrack, win, doc, instances,
    winListeners, docListeners, mdListeners, mediaDevices,
    get polls() { return polls; },
    opCount: op => requests.filter(r => r.op === op).length,
    status: () => dialog.children[1].textContent,
    controls: () => dialog.children[3].children,
    mic: () => dialog.children[3].children[0],
    camera: () => dialog.children[3].children[1],
    audioButton: () => dialog.children[3].children[2],
    leaveButton: () => dialog.children[3].children[3],
    grid: () => dialog.children[2],
    fallback: () => dialog.children[4],
    audioPanel: () => audioPanel,
    audioClose: () => audioPanel.children[0].children[1],
    micSelect: () => audioPanel.children[1].children[1],
    devicesHint: () => audioPanel.children[1].children[2],
    micGain: () => audioPanel.children[2].children[1],
    micGainOutput: () => audioPanel.children[2].children[0].children[1],
    noiseToggle: () => audioPanel.children[3].children[0].children[0],
    echoToggle: () => audioPanel.children[3].children[1].children[0],
    autoGainToggle: () => audioPanel.children[3].children[2].children[0],
    processingHint: () => audioPanel.children[3].children[3],
    speakerField: () => audioPanel.children[4],
    speakerSelect: () => audioPanel.children[4].children[1],
    speakerVolume: () => audioPanel.children[5].children[1],
    speakerOutput: () => audioPanel.children[5].children[0].children[1],
    audioReset: () => audioPanel.children[6].children[0],
    audioStatus: () => audioPanel.children[6].children[1],
    activeOptions: select => (select.children || []).filter(child => !child.removed),
    tile: index => dialog.children[2]?.children?.[index],
    player: index => dialog.children[2]?.children?.[index]?.children?.[1],
    remoteNotice: () => dialog.children[2]?.children?.[1]?.children?.[3]?.textContent ?? '',
    dispatchWin(type) {
      for (const fn of [...(winListeners.get(type) || [])]) fn({ type });
    },
    dispatchMedia(type) {
      for (const fn of [...(mdListeners.get(type) || [])]) fn({ type });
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
  const payloads = () => f.requests.filter(r => r.op === 'signal').map(r => JSON.parse(r.body.payload));
  // 6 retries per message are bounded; polling keeps the lease alive throughout.
  // At t=28s the offer description has also exhausted its budget, and the
  // dropped flags message is automatically re-sent with the latest media state.
  await f.clock.advance(28000);
  assert.equal(payloads().filter(p => typeof p.muted === 'boolean').length, 8,
    'seven flags attempts plus one automatic resend after the drop');
  assert.equal(payloads().filter(p => p.description?.type === 'offer').length, 7,
    'dropped description is not retried beyond its budget');
  assert.equal(signalCalls, 15);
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
  const latest = payloads().at(-1);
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

  for (const [status, pattern] of [
    [409, /room is full/],
    [401, /no longer have access/],
    [403, /no longer have access/],
    [404, /call has ended/],
  ]) {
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

test('bridge offline at lease watchdog retries joins with backoff, skips active after attempt 0, and resumes with fresh peers', async () => {
  const oldPeer = { sessionId: 'old-peer', displayName: 'Old Peer', video: false };
  const newPeer = { sessionId: 'new-peer', displayName: 'New Peer', video: false };
  let online = false;
  let joins = 0;
  let recoveryJoins = 0;
  const f = fixture({
    bridge: true,
    handler: ({ op }) => {
      if (op === 'join') {
        joins += 1;
        if (joins === 1) return { sessionId: 's1', peers: [oldPeer], iceServers: [{ urls: 'stun:old' }] };
        recoveryJoins += 1;
        if (recoveryJoins <= 4) throw { status: 0 };
        online = true;
        return { sessionId: 's2', peers: [newPeer], iceServers: [{ urls: 'stun:new' }] };
      }
      if (op === 'active') return { active: true, participants: 2, video: false };
      if (op === 'poll') {
        if (!online) throw { status: 0 };
        return { peers: [newPeer], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(f.instances.length, 1);
  assert.equal(f.tile(1).children[2].textContent, 'Old Peer');
  // The network stays down past the 30s lease: polls keep failing transiently.
  await f.clock.advance(29999);
  assert.match(f.status(), /Reconnecting/);
  assert.equal(f.opCount('active'), 0, 'lease recovery has not started before the watchdog');
  await f.clock.advance(1);
  assert.equal(f.opCount('active'), 1, 'watchdog attempts recovery at 30s');
  assert.equal(f.opCount('join'), 2, 'initial join + first recovery join at 30s');
  assert.match(f.status(), /Reconnecting/);
  assert.equal(f.audio.stopped, false);
  await f.clock.advance(1199);
  assert.equal(f.opCount('join'), 3, 'attempt 0 is still inside its internal join retries');
  await f.clock.advance(1);
  assert.equal(f.opCount('join'), 4, 'attempt 0 exhausted 3 recovery joins at 31.2s');
  assert.match(f.status(), /Reconnecting/);
  await f.clock.advance(1000);
  assert.equal(f.opCount('join'), 5, 'outer backoff 1000ms then attempt 1 first join at 32.2s');
  assert.equal(f.opCount('active'), 1, 'bridge retries never probe active after attempt 0');
  assert.match(f.status(), /Reconnecting/);
  await f.clock.advance(400);
  assert.equal(f.opCount('active'), 1);
  assert.equal(f.opCount('join'), 6);
  const recoveryRequests = f.requests.filter(r => r.at >= 30000 && (r.op === 'active' || r.op === 'join'));
  assert.deepEqual(recoveryRequests.map(r => [r.op, r.at]), [
    ['active', 30000], ['join', 30000], ['join', 30400], ['join', 31200], ['join', 32200], ['join', 32600],
  ]);
  assert.equal(f.audio.stopped, false, 'local capture survives the outage');
  assert.equal(f.opCount('leave'), 0);
  assert.equal(f.instances.length, 2, 'fresh peer connection for the fresh roster');
  assert.equal(f.instances[0].closed, true);
  assert.equal(f.instances[1].closed, false);
  assert.deepEqual(
    f.grid().children.filter(t => !t.removed).map(t => t.children[2].textContent),
    ['You', 'New Peer'],
    'old peer tile removed, new peer tile added',
  );
  assert.equal(f.status(), '2 people in this call');
  const lastPoll = f.requests.filter(r => r.op === 'poll').at(-1);
  assert.deepEqual(lastPoll.body, { sessionId: 's2', after: 0 });
  assert.equal(lastPoll.at, 32600);
  assert.ok(f.clock.pending > 0, 'poll cadence and lease watchdog resumed');
  await f.clock.advance(1000);
  const nextPoll = f.requests.filter(r => r.op === 'poll').at(-1);
  assert.equal(nextPoll.at, 33600);
  assert.deepEqual(nextPoll.body, { sessionId: 's2', after: 0 });
  f.close();
  await flush();
  assert.equal(f.audio.stopped, true);
  assert.equal(f.requests.filter(r => r.op === 'leave').at(-1).body.sessionId, 's2');
});

test('bridge active network error on attempt 0 still falls back to join-only retries', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  let joins = 0;
  let recoveryJoins = 0;
  let firstPoll = true;
  const f = fixture({
    bridge: true,
    handler: ({ op }) => {
      if (op === 'join') {
        joins += 1;
        if (joins === 1) return { sessionId: 's1', peers: [], iceServers: [] };
        recoveryJoins += 1;
        if (recoveryJoins <= 3) throw { status: 0 };
        return { sessionId: 's2', peers: [peer], iceServers: [] };
      }
      if (op === 'active') throw { status: 0 };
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
  assert.equal(f.opCount('active'), 1, 'attempt 0 tolerated the failed active probe');
  assert.equal(f.opCount('join'), 2, 'initial join + first recovery join');
  assert.match(f.status(), /Reconnecting/);
  assert.equal(f.audio.stopped, false);
  await f.clock.advance(1199);
  assert.equal(f.opCount('join'), 3);
  await f.clock.advance(1);
  assert.equal(f.opCount('join'), 4, 'attempt 0 finished 3 transient join calls at 1200ms');
  assert.match(f.status(), /Reconnecting/);
  await f.clock.advance(1000);
  assert.equal(f.opCount('join'), 5, 'attempt 1 joins at 2200ms without probing active again');
  assert.equal(f.opCount('active'), 1);
  const recovery = f.requests.filter(r => r.op === 'active' || r.op === 'join');
  assert.deepEqual(recovery.map(r => [r.op, r.at]), [
    ['join', 0], ['active', 0], ['join', 0], ['join', 400], ['join', 1200], ['join', 2200],
  ]);
  assert.equal(f.audio.stopped, false);
  assert.equal(f.status(), '2 people in this call');
  assert.deepEqual(f.requests.filter(r => r.op === 'poll').at(-1).body, { sessionId: 's2', after: 0 });
  assert.equal(f.instances.length, 1, 'rejoined room roster created its peer connection');
  assert.equal(f.instances[0].closed, false);
  f.close();
  await flush();
});

test('web transient rejoin failures retry with backoff honoring Retry-After and re-probe active', async () => {
  const oldPeer = { sessionId: 'old-peer', displayName: 'Old Peer', video: false };
  const newPeer = { sessionId: 'new-peer', displayName: 'New Peer', video: false };
  let joins = 0;
  let recoveryJoins = 0;
  let firstPoll = true;
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') {
        joins += 1;
        if (joins === 1) return { sessionId: 's1', peers: [oldPeer], iceServers: [] };
        recoveryJoins += 1;
        if (recoveryJoins === 1 || recoveryJoins === 2) throw { status: 503 };
        if (recoveryJoins === 3) throw { status: 429, retryAfterSeconds: 2 };
        return { sessionId: 's2', peers: [newPeer], iceServers: [] };
      }
      if (op === 'active') return { active: true, participants: 2, video: false };
      if (op === 'poll') {
        if (firstPoll) {
          firstPoll = false;
          throw { status: 404 };
        }
        return { peers: [newPeer], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(f.opCount('active'), 1);
  assert.equal(f.opCount('join'), 2);
  assert.match(f.status(), /Reconnecting/);
  assert.equal(f.audio.stopped, false);
  await f.clock.advance(1199);
  assert.equal(f.opCount('join'), 3);
  await f.clock.advance(1);
  assert.equal(f.opCount('join'), 4);
  // Last internal join error carried Retry-After: 2s, so the outer retry waits
  // 2000ms (not the 1000ms base) until t=3200ms.
  assert.equal(f.clock.nextDelay, 2000);
  await f.clock.advance(1999);
  assert.equal(f.opCount('active'), 1, 'no retry before Retry-After elapses');
  assert.equal(f.opCount('join'), 4);
  await f.clock.advance(1);
  assert.equal(f.opCount('active'), 2, 'web re-probes active on the retry');
  assert.equal(f.opCount('join'), 5);
  const recovery = f.requests.filter(r => r.op === 'active' || r.op === 'join');
  assert.deepEqual(recovery.map(r => [r.op, r.at]), [
    ['join', 0], ['active', 0], ['join', 0], ['join', 400], ['join', 1200],
    ['active', 3200], ['join', 3200],
  ]);
  assert.equal(f.audio.stopped, false);
  assert.equal(f.status(), '2 people in this call');
  assert.equal(f.instances.length, 2);
  assert.equal(f.instances[0].closed, true);
  assert.deepEqual(
    f.grid().children.filter(t => !t.removed).map(t => t.children[2].textContent),
    ['You', 'New Peer'],
  );
  assert.deepEqual(f.requests.filter(r => r.op === 'poll').at(-1).body, { sessionId: 's2', after: 0 });
  f.close();
  await flush();
});

test('web recovery retries malformed 200 join responses and keeps peers until a valid join', async () => {
  const oldPeer = { sessionId: 'old-peer', displayName: 'Old Peer', video: false };
  const newPeer = { sessionId: 'new-peer', displayName: 'New Peer', video: false };
  const malformed = [null, {}, { sessionId: '' }, { sessionId: 42 }];
  let joins = 0;
  let firstPoll = true;
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') {
        joins += 1;
        if (joins === 1) return { sessionId: 's1', peers: [oldPeer], iceServers: [] };
        if (malformed.length) return malformed.shift();
        return { sessionId: 's2', peers: [newPeer], iceServers: [] };
      }
      if (op === 'active') return { active: true, participants: 2, video: false };
      if (op === 'poll') {
        if (firstPoll) {
          firstPoll = false;
          throw { status: 404 };
        }
        return { peers: [newPeer], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(joins, 2);
  assert.equal(f.opCount('active'), 1);
  assert.match(f.status(), /Reconnecting/);
  await f.clock.advance(400);
  assert.equal(joins, 3);
  await f.clock.advance(800);
  assert.equal(joins, 4, 'three malformed responses exhaust the inner join retries');
  assert.match(f.status(), /Reconnecting/);
  assert.equal(f.audio.stopped, false);
  assert.deepEqual(
    f.grid().children.filter(tile => !tile.removed).map(tile => tile.children[2].textContent),
    ['You', 'Old Peer'],
    'existing peers stay connected while the rejoin response is malformed',
  );
  await f.clock.advance(999);
  assert.equal(joins, 4, 'the outer rejoin backoff waits before retrying');
  await f.clock.advance(1);
  // The fourth malformed shape is retried inside the second outer attempt.
  assert.equal(f.opCount('active'), 2);
  assert.equal(joins, 5);
  await f.clock.advance(400);
  assert.equal(joins, 6);
  assert.equal(f.status(), '2 people in this call');
  assert.equal(f.audio.stopped, false);
  assert.equal(f.instances.length, 2);
  assert.equal(f.instances[0].closed, true);
  assert.deepEqual(
    f.grid().children.filter(tile => !tile.removed).map(tile => tile.children[2].textContent),
    ['You', 'New Peer'],
  );
  assert.deepEqual(f.requests.filter(r => r.op === 'poll').at(-1).body, { sessionId: 's2', after: 0 });
  f.close();
  await flush();
});

test('web recovery ends cleanly after malformed 200 join responses exhaust retries', async (t) => {
  const unhandled = [];
  const capture = (reason) => unhandled.push(reason);
  process.on('unhandledRejection', capture);
  t.after(() => process.off('unhandledRejection', capture));
  let joins = 0;
  let firstPoll = true;
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') {
        joins += 1;
        if (joins === 1) return { sessionId: 's1', peers: [], iceServers: [] };
        return null;
      }
      if (op === 'active') return { active: true, participants: 2, video: false };
      if (op === 'poll') {
        if (firstPoll) {
          firstPoll = false;
          throw { status: 404 };
        }
        return { peers: [], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(joins, 2);
  assert.match(f.status(), /Reconnecting/);
  assert.equal(f.audio.stopped, false);
  await f.clock.advance(36600);
  await flush();
  assert.equal(joins, 25, 'initial join plus 8 outer attempts x 3 internal joins');
  assert.match(f.status(), /Could not connect/);
  assert.doesNotMatch(f.status(), /Reconnecting/);
  assert.equal(f.audio.stopped, true);
  assert.equal(f.clock.pending, 0, 'no retry timer or watchdog remains');
  assert.equal(f.opCount('leave'), 1);
  assert.equal(f.requests.filter(r => r.op === 'leave')[0].body.sessionId, 's1');
  assert.equal(f.opCount('poll'), 1, 'no poll resumes after malformed recovery responses');
  assert.deepEqual(unhandled, [], 'malformed join responses never reject outside the retry loop');
  f.close();
});

test('initial group call join treats a malformed 200 response as a bounded failure', async () => {
  let joins = 0;
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') {
        joins += 1;
        return null;
      }
      if (op === 'active') return { active: true, participants: 2, video: false };
      return undefined;
    },
  });
  await flush();
  assert.equal(joins, 1);
  await f.clock.advance(399);
  assert.equal(joins, 1);
  await f.clock.advance(1);
  assert.equal(joins, 2);
  await flush();
  assert.match(f.status(), /Could not connect/);
  assert.equal(f.audio.stopped, true);
  assert.equal(f.clock.pending, 0);
  assert.equal(f.opCount('leave'), 0, 'no leave is sent without a valid session');
  f.close();
});

test('web recovery ends immediately when active reports the room inactive during retries', async () => {
  const newPeer = { sessionId: 'new-peer', displayName: 'New Peer', video: false };
  let joins = 0;
  let recoveryJoins = 0;
  let activeCalls = 0;
  let firstPoll = true;
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') {
        joins += 1;
        if (joins === 1) return { sessionId: 's1', peers: [], iceServers: [] };
        recoveryJoins += 1;
        if (recoveryJoins <= 3) throw { status: 503 };
        return { sessionId: 's2', peers: [newPeer], iceServers: [] };
      }
      if (op === 'active') {
        activeCalls += 1;
        if (activeCalls === 1) return { active: true, participants: 2, video: false };
        return { active: false, participants: 0, video: false };
      }
      if (op === 'poll') {
        if (firstPoll) {
          firstPoll = false;
          throw { status: 404 };
        }
        return { peers: [newPeer], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(f.opCount('active'), 1);
  assert.equal(f.opCount('join'), 2);
  await f.clock.advance(1199);
  assert.equal(f.opCount('join'), 3);
  assert.equal(f.audio.stopped, false);
  await f.clock.advance(1);
  assert.equal(f.opCount('join'), 4);
  assert.equal(f.audio.stopped, false, 'still retrying after attempt 0 exhausts');
  assert.match(f.status(), /Reconnecting/);
  await f.clock.advance(1000);
  assert.equal(f.opCount('active'), 2);
  assert.equal(f.opCount('join'), 4, 'ended room does not trigger another join');
  assert.match(f.status(), /call has ended/);
  assert.equal(f.audio.stopped, true);
  assert.equal(f.clock.pending, 0);
  assert.equal(f.opCount('leave'), 1);
  assert.equal(f.requests.filter(r => r.op === 'leave')[0].body.sessionId, 's1');
  assert.equal(f.opCount('poll'), 1);
  f.close();
});

test('recovery join permanent statuses (409/401/403/404) and denied or inactive active probes stay terminal immediately', async () => {
  for (const [status, pattern] of [
    [409, /room is full/],
    [401, /no longer have access/],
    [403, /no longer have access/],
    [404, /call has ended/],
  ]) {
    let first = true;
    let firstPoll = true;
    const f = fixture({
      handler: ({ op }) => {
        if (op === 'join') {
          if (first) { first = false; return { sessionId: 's1', peers: [], iceServers: [] }; }
          throw { status };
        }
        if (op === 'active') return { active: true, participants: 2, video: false };
        if (op === 'poll') {
          if (firstPoll) { firstPoll = false; throw { status: 404 }; }
          return { peers: [], signals: [] };
        }
        return undefined;
      },
    });
    await flush();
    assert.equal(f.opCount('join'), 2, `status ${status}: recovery join attempted once`);
    assert.equal(f.opCount('active'), 1, `status ${status}: active probed once`);
    assert.equal(f.opCount('leave'), 1);
    assert.equal(f.requests.filter(r => r.op === 'leave')[0].body.sessionId, 's1');
    assert.match(f.status(), pattern, `status ${status}`);
    assert.equal(f.audio.stopped, true, `status ${status}: media stopped`);
    assert.equal(f.clock.pending, 0, `status ${status}: no retry timers left`);
    assert.equal(f.opCount('poll'), 1, `status ${status}: no poll resumed`);
    await f.clock.advance(40000);
    assert.equal(f.opCount('join'), 2, `status ${status}: no retry after terminal failure`);
    f.close();
  }

  const inactive = fixture({
    handler: ({ op }) => {
      if (op === 'poll') throw { status: 404 };
      if (op === 'active') return { active: false, participants: 0, video: false };
      return undefined;
    },
  });
  await flush();
  assert.equal(inactive.opCount('active'), 1);
  assert.equal(inactive.opCount('join'), 1, 'inactive room never rejoins');
  assert.match(inactive.status(), /call has ended/);
  assert.equal(inactive.audio.stopped, true);
  assert.equal(inactive.clock.pending, 0);
  await inactive.clock.advance(40000);
  assert.equal(inactive.opCount('join'), 1);
  inactive.close();

  for (const status of [401, 403]) {
    let firstPoll = true;
    const denied = fixture({
      handler: ({ op }) => {
        if (op === 'poll' && firstPoll) {
          firstPoll = false;
          throw { status: 404 };
        }
        if (op === 'active') throw { status };
        return undefined;
      },
    });
    await flush();
    assert.equal(denied.opCount('active'), 1);
    assert.equal(denied.opCount('join'), 1, `active ${status} never rejoins`);
    assert.match(denied.status(), /no longer have access/);
    assert.equal(denied.audio.stopped, true);
    assert.equal(denied.clock.pending, 0);
    denied.close();
  }
});

test('recovery gives up with the connection error after 8 bounded outer attempts (1,2,4,5,5,5,5s backoff)', async () => {
  let first = true;
  let firstPoll = true;
  let recoveryJoins = 0;
  const f = fixture({
    bridge: true,
    handler: ({ op }) => {
      if (op === 'join') {
        if (first) { first = false; return { sessionId: 's1', peers: [], iceServers: [] }; }
        recoveryJoins += 1;
        throw { status: 503 };
      }
      if (op === 'active') return { active: true, participants: 2, video: false };
      if (op === 'poll') {
        if (firstPoll) { firstPoll = false; throw { status: 404 }; }
        return { peers: [], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(f.opCount('active'), 1);
  assert.equal(recoveryJoins, 1);
  await f.clock.advance(30000);
  assert.equal(f.audio.stopped, false, 'still recovering within the bounded retry window');
  assert.match(f.status(), /Reconnecting/);
  assert.equal(f.opCount('active'), 1, 'bridge probes active only on attempt 0');
  assert.equal(f.opCount('leave'), 0);
  assert.equal(recoveryJoins, 20, '6 full attempts plus 2 joins into attempt 7 at t=30000');
  await f.clock.advance(6599);
  assert.equal(f.audio.stopped, false);
  assert.match(f.status(), /Reconnecting/);
  assert.equal(recoveryJoins, 23);
  await f.clock.advance(1);
  assert.equal(recoveryJoins, 24);
  assert.equal(f.opCount('join'), 25, 'initial join + 8 outer attempts x 3 internal joins');
  assert.match(f.status(), /Could not connect/);
  assert.equal(f.audio.stopped, true);
  assert.equal(f.clock.pending, 0);
  assert.equal(f.opCount('leave'), 1);
  assert.equal(f.requests.filter(r => r.op === 'leave')[0].body.sessionId, 's1');
  assert.deepEqual(
    f.requests.filter(r => r.op === 'join' && r.body).slice(1).map(r => r.at),
    [
      0, 400, 1200,
      2200, 2600, 3400,
      5400, 5800, 6600,
      10600, 11000, 11800,
      16800, 17200, 18000,
      23000, 23400, 24200,
      29200, 29600, 30400,
      35400, 35800, 36600,
    ],
  );
  f.close();
});

test('online and visible resume during recovery backoff retries immediately, with cooldown and without overlap', async () => {
  let first = true;
  let firstPoll = true;
  let recoveryJoins = 0;
  const f = fixture({
    bridge: true,
    handler: ({ op }) => {
      if (op === 'join') {
        if (first) { first = false; return { sessionId: 's1', peers: [], iceServers: [] }; }
        recoveryJoins += 1;
        if (recoveryJoins <= 6) throw { status: 0 };
        return { sessionId: 's2', peers: [], iceServers: [] };
      }
      if (op === 'active') return { active: true, participants: 2, video: false };
      if (op === 'poll') {
        if (firstPoll) { firstPoll = false; throw { status: 404 }; }
        return { peers: [], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(f.opCount('active'), 1);
  assert.equal(f.opCount('join'), 2);
  assert.equal(f.clock.nextDelay, 400, 'first recovery join is retried internally after 400ms');
  await f.clock.advance(1200);
  assert.equal(f.audio.stopped, false);
  assert.match(f.status(), /Reconnecting/);
  assert.equal(f.opCount('join'), 4);
  assert.equal(f.clock.nextDelay, 1000, 'outer retry timer pending at t=1200');
  // Online wakes the next attempt right away instead of waiting until t=2200.
  f.dispatchWin('online');
  await flush();
  assert.equal(f.opCount('join'), 5);
  assert.equal(f.requests.filter(r => r.op === 'join').at(-1).at, 1200);
  assert.equal(f.opCount('active'), 1, 'bridge retry skips active');
  // A visible event inside the 1s resume cooldown is ignored: attempt 1 must
  // still finish its 3 internal joins and fall back to the 2000ms outer delay.
  f.setVisibility('visible');
  await flush();
  assert.equal(f.opCount('join'), 5);
  await f.clock.advance(1200);
  assert.equal(f.clock.time, 2400);
  assert.equal(f.opCount('join'), 7, 'attempt 1 exhausted its 3 internal joins');
  assert.equal(f.clock.nextDelay, 2000, 'cooldown suppressed the duplicate resume kick');
  assert.equal(f.audio.stopped, false);
  assert.match(f.status(), /Reconnecting/);
  // After the cooldown, a visible resume while waiting out the 2s backoff
  // starts attempt 2 immediately at t=2500, which succeeds.
  await f.clock.advance(100);
  f.setVisibility('visible');
  await flush();
  assert.equal(f.clock.time, 2500);
  assert.equal(f.opCount('join'), 8);
  assert.equal(f.requests.filter(r => r.op === 'join').at(-1).at, 2500);
  assert.equal(f.opCount('active'), 1);
  assert.equal(f.audio.stopped, false);
  assert.equal(f.status(), 'Waiting for others to join');
  assert.deepEqual(f.requests.filter(r => r.op === 'poll').at(-1).body, { sessionId: 's2', after: 0 });
  assert.equal(f.requests.filter(r => r.op === 'poll').at(-1).at, 2500);
  assert.equal(f.opCount('leave'), 0);
  f.close();
  await flush();
  assert.equal(f.audio.stopped, true);
});

test('resume during an in-flight recovery probe never overlaps requests and kicks the next attempt past backoff', async () => {
  const gate = deferred();
  const oldPeer = { sessionId: 'old-peer', displayName: 'Old Peer', video: false };
  const newPeer = { sessionId: 'new-peer', displayName: 'New Peer', video: false };
  let activeCalls = 0;
  let joins = 0;
  let recoveryJoins = 0;
  let firstPoll = true;
  let concurrent = 0;
  let maxConcurrent = 0;
  const f = fixture({
    handler: async ({ op }) => {
      if (op !== 'active' && op !== 'join') {
        if (op === 'poll') {
          if (firstPoll) { firstPoll = false; throw { status: 404 }; }
          return { peers: [newPeer], signals: [] };
        }
        return undefined;
      }
      concurrent += 1;
      maxConcurrent = Math.max(maxConcurrent, concurrent);
      try {
        if (op === 'active') {
          activeCalls += 1;
          if (activeCalls === 1) return await gate.promise;
          return { active: true, participants: 2, video: false };
        }
        joins += 1;
        if (joins === 1) return { sessionId: 's1', peers: [oldPeer], iceServers: [] };
        recoveryJoins += 1;
        if (recoveryJoins <= 3) throw { status: 0 };
        return { sessionId: 's2', peers: [newPeer], iceServers: [] };
      } finally {
        concurrent -= 1;
      }
    },
  });
  await flush();
  assert.equal(f.opCount('active'), 1, 'recovery is waiting on the first active probe');
  assert.equal(f.opCount('join'), 1);
  assert.match(f.status(), /Reconnecting/);
  // Resume while active is in flight: cooldown starts, no overlapping request.
  f.dispatchWin('online');
  f.setVisibility('visible');
  await flush();
  assert.equal(f.opCount('active'), 1);
  assert.equal(f.opCount('join'), 1);
  gate.resolve({ active: true, participants: 2, video: false });
  await flush();
  assert.equal(f.opCount('join'), 2, 'recovery join started after active resolved');
  assert.equal(f.opCount('active'), 1);
  // The in-flight attempt's internal join retries occupy t=0..1200ms.
  await f.clock.advance(500);
  assert.equal(f.opCount('join'), 3, 'second internal recovery join at t=400ms');
  assert.equal(f.opCount('active'), 1, 'online resume did not start an overlapping attempt');
  await f.clock.advance(500);
  assert.equal(f.clock.time, 1000, 'resume cooldown expired while join retry sleeps');
  f.dispatchWin('online');
  await flush();
  assert.equal(f.opCount('join'), 3, 'no overlap while the join request chain is in flight');
  assert.equal(f.opCount('active'), 1);
  await f.clock.advance(200);
  assert.equal(f.clock.time, 1200);
  // Attempt 0 failed at t=1200ms; the pending resume kick skips the 1000ms
  // outer backoff, re-probes active on attempt 1, and succeeds immediately.
  assert.equal(f.opCount('active'), 2, 'attempt 1 re-probed active immediately');
  assert.equal(f.opCount('join'), 5, 'attempt 1 join succeeded');
  assert.equal(f.requests.filter(r => r.op === 'join').at(-1).at, 1200, 'outer backoff skipped');
  assert.equal(maxConcurrent, 1, 'active/join requests never overlapped');
  assert.equal(f.audio.stopped, false);
  assert.equal(f.instances.length, 2);
  assert.equal(f.instances[0].closed, true);
  assert.deepEqual(
    f.grid().children.filter(t => !t.removed).map(t => t.children[2].textContent),
    ['You', 'New Peer'],
  );
  assert.equal(f.status(), '2 people in this call');
  const lastPoll = f.requests.filter(r => r.op === 'poll').at(-1);
  assert.equal(lastPoll.at, 1200);
  assert.deepEqual(lastPoll.body, { sessionId: 's2', after: 0 });
  assert.equal(f.opCount('leave'), 0);
  assert.ok(f.clock.pending > 0);
  f.close();
  await flush();
  assert.equal(f.audio.stopped, true);
});

test('lease watchdog while recovering does not end the call; recovery completes and later lease loss still ends it', async () => {
  const gate = deferred();
  const newPeer = { sessionId: 'new-peer', displayName: 'New Peer', video: false };
  let firstPoll = true;
  let joins = 0;
  const f = fixture({
    handler: async ({ op }) => {
      if (op === 'join') {
        joins += 1;
        return { sessionId: 's' + joins, peers: joins === 1 ? [] : [newPeer], iceServers: [] };
      }
      if (op === 'active') return await gate.promise;
      if (op === 'poll') {
        if (firstPoll) { firstPoll = false; throw { status: 404 }; }
        return new Promise(() => {});
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(f.opCount('active'), 1);
  assert.equal(f.opCount('join'), 1);
  assert.match(f.status(), /Reconnecting/);
  await f.clock.advance(30000);
  assert.equal(f.audio.stopped, false, 'watchdog at 30s must not fail while recovering');
  assert.match(f.status(), /Reconnecting/);
  assert.equal(f.dialog.open, true);
  assert.equal(f.opCount('active'), 1, 'hung active request is not overlapped by watchdog');
  assert.equal(f.opCount('join'), 1);
  assert.equal(f.opCount('leave'), 0);
  await f.clock.advance(30000);
  assert.equal(f.audio.stopped, false, 'a second watchdog while still recovering also keeps the call');
  assert.match(f.status(), /Reconnecting/);
  assert.equal(f.opCount('active'), 1);
  assert.equal(f.opCount('join'), 1);
  gate.resolve({ active: true, participants: 2, video: false });
  await flush();
  assert.equal(f.opCount('join'), 2);
  assert.equal(f.audio.stopped, false);
  assert.equal(f.status(), '2 people in this call');
  assert.deepEqual(f.requests.filter(r => r.op === 'poll').at(-1).body, { sessionId: 's2', after: 0 });
  assert.equal(f.requests.filter(r => r.op === 'poll').at(-1).at, 60000);
  // The renewed lease/watchdog still bounds a second lease loss before three
  // stable polls (autoRejoinUsed semantics preserved).
  await f.clock.advance(30000);
  assert.match(f.status(), /call has ended/);
  assert.equal(f.audio.stopped, true);
  assert.equal(f.clock.pending, 0);
  assert.equal(f.opCount('join'), 2);
  f.close();
});

test('closing during recovery cancels retries and late active/join replies never leak sessions or peers', async () => {
  // Late active probe resolution after close must not issue a recovery join.
  const activeGate = deferred();
  let firstPoll = true;
  let joins = 0;
  const lateActive = fixture({
    handler: async ({ op }) => {
      if (op === 'join') {
        joins += 1;
        return { sessionId: 's' + joins, peers: [], iceServers: [] };
      }
      if (op === 'active') return await activeGate.promise;
      if (op === 'poll') {
        if (firstPoll) { firstPoll = false; throw { status: 404 }; }
        return { peers: [], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(lateActive.opCount('active'), 1);
  assert.equal(lateActive.opCount('join'), 1);
  lateActive.close();
  await flush();
  assert.equal(lateActive.audio.stopped, true);
  assert.equal(lateActive.dialog.removed, true);
  assert.deepEqual(
    lateActive.requests.filter(r => r.op === 'leave').map(r => r.body.sessionId),
    ['s1'],
  );
  activeGate.resolve({ active: true, participants: 2, video: false });
  await flush();
  assert.equal(lateActive.opCount('join'), 1, 'late active reply after close does not join');
  assert.equal(lateActive.instances.length, 0);
  assert.deepEqual(
    lateActive.requests.filter(r => r.op === 'leave').map(r => r.body.sessionId),
    ['s1'],
  );
  assert.equal(lateActive.clock.pending, 0);

  // Late recovery join resolution after close releases the late session once.
  const joinGate = deferred();
  let recoverPoll = true;
  let bridgeJoins = 0;
  const lateJoin = fixture({
    bridge: true,
    handler: async ({ op }) => {
      if (op === 'join') {
        bridgeJoins += 1;
        if (bridgeJoins === 1) return { sessionId: 's1', peers: [], iceServers: [] };
        return await joinGate.promise;
      }
      if (op === 'active') return { active: true, participants: 2, video: false };
      if (op === 'poll') {
        if (recoverPoll) { recoverPoll = false; throw { status: 404 }; }
        return { peers: [], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(lateJoin.opCount('active'), 1);
  assert.equal(lateJoin.opCount('join'), 2);
  lateJoin.close();
  await flush();
  assert.equal(lateJoin.audio.stopped, true);
  assert.deepEqual(
    lateJoin.requests.filter(r => r.op === 'leave').map(r => r.body.sessionId),
    ['s1'],
  );
  joinGate.resolve({ sessionId: 'late-session', peers: [{ sessionId: 'late-peer', displayName: 'Late', video: false }], iceServers: [] });
  await flush();
  assert.deepEqual(
    lateJoin.requests.filter(r => r.op === 'leave').map(r => r.body.sessionId),
    ['s1', 'late-session'],
    'late join response releases the replacement session exactly once',
  );
  assert.equal(lateJoin.opCount('join'), 2);
  assert.equal(lateJoin.instances.length, 0, 'late join response does not create peer connections');
  assert.equal(lateJoin.opCount('poll'), 1, 'late join response does not resume polling');
  assert.equal(lateJoin.dialog.open, false);
  assert.equal(lateJoin.clock.pending, 0);

  // Closing while waiting out a recovery backoff cancels the retry timer.
  let retryPoll = true;
  let retryJoins = 0;
  const retryClose = fixture({
    bridge: true,
    handler: ({ op }) => {
      if (op === 'join') {
        retryJoins += 1;
        if (retryJoins === 1) return { sessionId: 's1', peers: [], iceServers: [] };
        throw { status: 0 };
      }
      if (op === 'active') return { active: true, participants: 2, video: false };
      if (op === 'poll') {
        if (retryPoll) { retryPoll = false; throw { status: 404 }; }
        return { peers: [], signals: [] };
      }
      return undefined;
    },
  });
  await flush();
  await retryClose.clock.advance(1200);
  assert.equal(retryClose.opCount('join'), 4);
  assert.match(retryClose.status(), /Reconnecting/);
  assert.equal(retryClose.audio.stopped, false);
  retryClose.close();
  await flush();
  assert.equal(retryClose.audio.stopped, true);
  assert.equal(retryClose.clock.pending, 0, 'retry timer canceled on close');
  assert.deepEqual(
    retryClose.requests.filter(r => r.op === 'leave').map(r => r.body.sessionId),
    ['s1'],
  );
  await retryClose.clock.advance(40000);
  assert.equal(retryClose.opCount('join'), 4, 'no join after close');
  assert.equal(retryClose.opCount('active'), 1);
  assert.equal(retryClose.clock.pending, 0);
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

test('video join requests a crisp camera frame and keeps resolution under uplink pressure', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: true };
  let constraints;
  const f = fixture({
    video: true,
    getMedia: async ({ stream, constraints: requested }) => {
      constraints = requested;
      return stream;
    },
    handler: async ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return null;
    },
  });
  await flush();
  assert.equal(constraints.video.facingMode, 'user');
  assert.ok(constraints.video.width.ideal >= 1280, 'requests at least 720p width');
  assert.ok(constraints.video.height.ideal >= 720, 'requests at least 720p height');
  assert.equal(constraints.video.frameRate.ideal, 24, 'requests a phone-safe frame rate');
  assert.equal(constraints.video.frameRate.max, 30);
  assert.equal(f.cameraTrack.contentHint, 'motion');
  const pc = f.instances[0];
  const sender = pc.senders.find(item => item.track.kind === 'video');
  assert.ok(sender, 'video sender created');
  const tuned = sender.parameterCalls.at(-1);
  assert.ok(tuned, 'video sender parameters applied');
  assert.equal(tuned.encodings[0].maxBitrate, 2000000);
  assert.equal(tuned.degradationPreference, 'maintain-resolution');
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
  const inbox = [];
  let seq = 0;
  const deliver = payload => inbox.push({ seq: ++seq, from: 'z-peer', payload: JSON.stringify(payload) });
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: inbox.splice(0) };
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  deliver({ description: { type: 'answer', sdp: 'initial-answer' }, answerTo: 1, batch: true });
  await f.clock.advance(1000);
  await flush();
  assert.equal(pc.signalingState, 'stable', 'initial handshake completed');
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
  assert.equal(offerSignals()[1].offerSeq, 2, 'restart offer carries its generation');
  f.close();
  await flush();
});

test('reconnecting inside the disconnected grace window cancels ICE recovery', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  const inbox = [];
  let seq = 0;
  const deliver = payload => inbox.push({ seq: ++seq, from: 'z-peer', payload: JSON.stringify(payload) });
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: inbox.splice(0) };
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  deliver({ description: { type: 'answer', sdp: 'initial-answer' }, answerTo: 1, batch: true });
  await f.clock.advance(1000);
  await flush();
  assert.equal(pc.signalingState, 'stable', 'initial handshake completed');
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

test('offerer ICE restart offers wait for answers, back off after answered failures, and reset after reconnecting', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  const inbox = [];
  let seq = 0;
  const deliver = payload => inbox.push({ seq: ++seq, from: 'z-peer', payload: JSON.stringify(payload) });
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: inbox.splice(0) };
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  deliver({ description: { type: 'answer', sdp: 'initial-answer' }, answerTo: 1, batch: true });
  await f.clock.advance(1000);
  await flush();
  assert.equal(pc.signalingState, 'stable', 'initial handshake completed');
  const offers = () => pc.offerOptions.filter(o => o.iceRestart === true).length;
  pc.setState('failed');
  await flush();
  assert.equal(offers(), 1);
  assert.equal(f.remoteNotice(), 'Disconnected');
  // No second restart offer while the first answer is still outstanding.
  await f.clock.advance(7999);
  assert.equal(offers(), 1, 'second offer waits for the 8s answer timeout');
  // Unanswered attempt times out and immediately retries while still failed.
  await f.clock.advance(1);
  await flush();
  assert.equal(offers(), 2);
  // Answer the second offer (generation 3); ICE is still failed, so the next
  // retry waits for backoff(2) = 4s after the answer.
  deliver({ description: { type: 'answer', sdp: 'restart-answer-2' }, answerTo: 3, batch: true });
  await f.clock.advance(1000);
  await flush();
  assert.equal(pc.signalingState, 'stable');
  assert.equal(offers(), 2);
  await f.clock.advance(3999);
  assert.equal(offers(), 2);
  await f.clock.advance(1);
  await flush();
  assert.equal(offers(), 3);
  // Unanswered third attempt times out at 8s and exhausts the budget.
  await f.clock.advance(8000);
  await flush();
  assert.equal(offers(), 3);
  assert.equal(f.remoteNotice(), 'Disconnected');
  pc.setState('failed');
  await flush();
  assert.equal(offers(), 3, 'exhausted: further failed events never storm');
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

test('offerer answers a peer {restart:true} request with a pending-gated, rate-limited ICE restart offer', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  const inbox = [];
  let seq = 0;
  const deliver = payload => inbox.push({ seq: ++seq, from: 'z-peer', payload: JSON.stringify(payload) });
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: inbox.splice(0) };
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  deliver({ description: { type: 'answer', sdp: 'initial-answer' }, answerTo: 1, batch: true });
  await f.clock.advance(1000);
  await flush();
  assert.equal(pc.signalingState, 'stable', 'initial handshake completed');
  pc.setState('connected');
  const offers = () => f.instances.flatMap(item => item.offerOptions).filter(o => o.iceRestart === true).length;
  deliver({ restart: true });
  f.dispatchWin('online');
  await flush();
  assert.equal(offers(), 1, 'restart request triggers an ICE restart offer even while our side is connected');
  assert.equal(pc.signalingState, 'have-local-offer', 'restart offer awaits its answer');
  // A duplicate request while the answer is pending must not replace the offer.
  await f.clock.advance(1000);
  deliver({ restart: true });
  f.dispatchWin('online');
  await flush();
  assert.equal(offers(), 1, 'duplicate request while awaiting the answer is ignored');
  // Answer the restart offer (generation 2), still connected on our side.
  deliver({ description: { type: 'answer', sdp: 'restart-answer' }, answerTo: 2, batch: true });
  await f.clock.advance(1000);
  f.dispatchWin('online');
  await flush();
  assert.equal(pc.signalingState, 'stable');
  assert.equal(offers(), 1);
  // Inside the post-answer backoff window another request stays rate-limited.
  deliver({ restart: true });
  await f.clock.advance(1000);
  f.dispatchWin('online');
  await flush();
  assert.equal(offers(), 1, 'duplicate restart request inside the backoff window is ignored');
  // After the window a new request is allowed.
  await f.clock.advance(1000);
  deliver({ restart: true });
  f.dispatchWin('online');
  await flush();
  assert.equal(offers(), 2);
  f.close();
  await flush();
});

test('delayed restart answer never allows a second offer before the timeout and then completes negotiation', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  const inbox = [];
  let seq = 0;
  const deliver = payload => inbox.push({ seq: ++seq, from: 'z-peer', payload: JSON.stringify(payload) });
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: inbox.splice(0) };
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  deliver({ description: { type: 'answer', sdp: 'initial-answer' }, answerTo: 1, batch: true });
  await f.clock.advance(1000);
  await flush();
  pc.setState('failed');
  await flush();
  const offers = () => pc.offerOptions.filter(o => o.iceRestart === true).length;
  assert.equal(offers(), 1);
  assert.equal(pc.signalingState, 'have-local-offer');
  // No answer for 5s: poll cadence speeds up but no second offer is created.
  await f.clock.advance(5000);
  assert.equal(offers(), 1, 'no replacement offer while the first one is unanswered');
  // A delayed valid answer arrives at t=6s (still before the 8s timeout).
  deliver({ description: { type: 'answer', sdp: 'delayed-answer' }, answerTo: 2, batch: true });
  await f.clock.advance(1000);
  await flush();
  assert.equal(pc.remoteDescription?.sdp, 'delayed-answer');
  assert.equal(pc.signalingState, 'stable', 'delayed answer advances signaling state');
  assert.equal(offers(), 1);
  // The answer cancels the 8s timeout; still failed means retry after backoff(1)=2s.
  await f.clock.advance(1999);
  assert.equal(offers(), 1);
  await f.clock.advance(1);
  await flush();
  assert.equal(offers(), 2, 'backoff retry after the answered-but-still-failed restart');
  // The second offer can also be answered; connection recovery clears the notice.
  deliver({ description: { type: 'answer', sdp: 'second-answer' }, answerTo: 3, batch: true });
  await f.clock.advance(1000);
  await flush();
  assert.equal(pc.signalingState, 'stable');
  pc.setState('connected');
  await flush();
  assert.equal(f.remoteNotice(), '', 'connection state recovers cleanly');
  f.close();
  await flush();
});

test('stale restart answer for a superseded offer is ignored and the valid answer recovers signaling', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  const inbox = [];
  let seq = 0;
  const deliver = payload => inbox.push({ seq: ++seq, from: 'z-peer', payload: JSON.stringify(payload) });
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: inbox.splice(0) };
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  deliver({ description: { type: 'answer', sdp: 'initial-answer' }, answerTo: 1, batch: true });
  await f.clock.advance(1000);
  await flush();
  const offers = () => pc.offerOptions.filter(o => o.iceRestart === true).length;
  // First restart offer (generation 2) is never answered, so the 8s timeout
  // creates a replacement offer (generation 3).
  pc.setState('failed');
  await flush();
  assert.equal(offers(), 1);
  await f.clock.advance(8000);
  await flush();
  assert.equal(offers(), 2);
  assert.equal(pc.signalingState, 'have-local-offer');
  // The stale answer to generation 2 arrives while generation 3 is pending.
  deliver({ description: { type: 'answer', sdp: 'stale-answer' }, answerTo: 2, batch: true });
  await f.clock.advance(1000);
  await flush();
  assert.equal(pc.signalingState, 'have-local-offer', 'stale answer never moves signaling state');
  assert.equal(pc.remoteDescription?.sdp, 'initial-answer', 'stale answer was not applied');
  // The valid answer to the latest generation 3 is still accepted.
  deliver({ description: { type: 'answer', sdp: 'fresh-answer' }, answerTo: 3, batch: true });
  await f.clock.advance(1000);
  await flush();
  assert.equal(pc.remoteDescription?.sdp, 'fresh-answer');
  assert.equal(pc.signalingState, 'stable');
  pc.setState('connected');
  await flush();
  assert.equal(f.remoteNotice(), '');
  // A duplicate/late answer after recovery is ignored quietly.
  deliver({ description: { type: 'answer', sdp: 'duplicate-answer' }, answerTo: 3, batch: true });
  await f.clock.advance(1000);
  await flush();
  assert.equal(pc.remoteDescription?.sdp, 'fresh-answer');
  assert.equal(pc.signalingState, 'stable');
  assert.equal(f.remoteNotice(), '', 'connected peer keeps its clean notice on a late answer');
  assert.equal(offers(), 2);
  f.close();
  await flush();
});

test('restart answer apply failure while connected keeps the live notice, and a valid answer still recovers', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  const inbox = [];
  let seq = 0;
  const deliver = payload => inbox.push({ seq: ++seq, from: 'z-peer', payload: JSON.stringify(payload) });
  const f = fixture({
    onPC: pc => {
      const original = pc.setRemoteDescription.bind(pc);
      pc.setRemoteDescription = async description => {
        if (description.sdp === 'bad-answer') throw new Error('invalid answer');
        return original(description);
      };
    },
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: inbox.splice(0) };
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  deliver({ description: { type: 'answer', sdp: 'initial-answer' }, answerTo: 1, batch: true });
  await f.clock.advance(1000);
  await flush();
  pc.setState('connected');
  await flush();
  assert.equal(f.remoteNotice(), '');
  deliver({ restart: true });
  f.dispatchWin('online');
  await flush();
  const offers = () => f.instances.flatMap(item => item.offerOptions).filter(o => o.iceRestart === true).length;
  assert.equal(offers(), 1);
  assert.equal(pc.signalingState, 'have-local-offer');
  // Malformed answer is rejected by the apply step while the peer is connected.
  deliver({ description: { type: 'answer', sdp: 'bad-answer' }, answerTo: 2, batch: true });
  await f.clock.advance(1000);
  f.dispatchWin('online');
  await flush();
  assert.equal(f.remoteNotice(), '', 'apply failure never flashes Disconnected on a live peer');
  assert.equal(pc.signalingState, 'have-local-offer');
  // The pending offer is still answerable with the valid description.
  deliver({ description: { type: 'answer', sdp: 'good-answer' }, answerTo: 2, batch: true });
  await f.clock.advance(1000);
  f.dispatchWin('online');
  await flush();
  assert.equal(pc.signalingState, 'stable');
  assert.equal(pc.remoteDescription?.sdp, 'good-answer');
  assert.equal(f.remoteNotice(), '');
  f.close();
  await flush();
});

test('remote restart request bypasses an exhausted local offerer attempt cap while staying rate-limited', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  const inbox = [];
  let seq = 0;
  const deliver = payload => inbox.push({ seq: ++seq, from: 'z-peer', payload: JSON.stringify(payload) });
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: inbox.splice(0) };
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  deliver({ description: { type: 'answer', sdp: 'initial-answer' }, answerTo: 1, batch: true });
  await f.clock.advance(1000);
  await flush();
  const offers = () => pc.offerOptions.filter(o => o.iceRestart === true).length;
  pc.setState('failed');
  await flush();
  assert.equal(offers(), 1);
  await f.clock.advance(8000);
  await flush();
  assert.equal(offers(), 2);
  await f.clock.advance(8000);
  await flush();
  assert.equal(offers(), 3);
  await f.clock.advance(8000);
  await flush();
  assert.equal(offers(), 3, 'unanswered third attempt exhausts the local budget');
  pc.setState('failed');
  await flush();
  assert.equal(offers(), 3, 'local failed events cannot exceed the cap');
  // A remote restart request still triggers an offer (generation 5).
  deliver({ restart: true });
  await f.clock.advance(1000);
  await flush();
  assert.equal(offers(), 4, 'remote request bypasses the local attempt cap');
  // Duplicate while that offer awaits its answer is ignored.
  deliver({ restart: true });
  await f.clock.advance(1000);
  await flush();
  assert.equal(offers(), 4, 'remote request is gated by the pending answer');
  // Answer it while still failed: cooldown is backoff(4)=8s.
  deliver({ description: { type: 'answer', sdp: 'remote-answer' }, answerTo: 5, batch: true });
  await f.clock.advance(1000);
  await flush();
  assert.equal(pc.signalingState, 'stable');
  deliver({ restart: true });
  await f.clock.advance(1000);
  await flush();
  assert.equal(offers(), 4, 'remote requests stay rate-limited during the cooldown');
  await f.clock.advance(7000);
  await flush();
  assert.equal(offers(), 4, 'local retry stays capped after the cooldown');
  deliver({ restart: true });
  await f.clock.advance(1000);
  await flush();
  assert.equal(offers(), 5, 'a later remote request recovers again after the cooldown');
  f.close();
  await flush();
});

test('poll cadence speeds up to 1s while a peer is disconnected or failed', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  const inbox = [];
  let seq = 0;
  const deliver = payload => inbox.push({ seq: ++seq, from: 'z-peer', payload: JSON.stringify(payload) });
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: inbox.splice(0) };
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  deliver({ description: { type: 'answer', sdp: 'initial-answer' }, answerTo: 1, batch: true });
  await f.clock.advance(1000);
  await flush();
  assert.equal(pc.signalingState, 'stable');
  pc.setState('connected');
  await flush();
  // Next poll still runs on the 1s connecting timer, then settles to 2s.
  await f.clock.advance(1000);
  await flush();
  assert.equal(f.clock.nextDelay, 2000, 'stable connected cadence stays 2s');
  // Disconnected: the pending 2s wait is shortened to 1s immediately.
  pc.setState('disconnected');
  assert.equal(f.clock.nextDelay, 1000, 'disconnected peer shortens the waiting poll to 1s');
  await f.clock.advance(1000);
  await flush();
  assert.equal(f.clock.nextDelay, 1000, 'disconnected peer polls every 1s');
  // Failed: flips to 1s cadence while a restart is pending.
  pc.setState('failed');
  await f.clock.advance(1000);
  await flush();
  assert.equal(f.clock.nextDelay, 1000, 'failed peer polls every 1s');
  f.close();
  await flush();
});

test('dropped flags resend the latest media state and dropped descriptions show failure', async () => {
  const peer = { sessionId: 'z-peer', displayName: 'Peer', video: false };
  let flagFailures = 7;
  let descriptionFailures = 7;
  const f = fixture({
    handler: ({ op, body }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      if (op === 'signal') {
        const payload = JSON.parse(body.payload);
        if (typeof payload.muted === 'boolean' && flagFailures > 0) {
          flagFailures -= 1;
          throw { status: 429, retryAfterSeconds: 1 };
        }
        if (payload.description && descriptionFailures > 0) {
          descriptionFailures -= 1;
          throw { status: 429, retryAfterSeconds: 1 };
        }
        return null;
      }
      return undefined;
    },
  });
  await flush();
  const payloads = () => f.requests.filter(r => r.op === 'signal').map(r => JSON.parse(r.body.payload));
  // 7 flags attempts drop at 14s, 7 description attempts drop at 28s, then the
  // dropped flags state is re-sent with the latest flags and succeeds.
  await f.clock.advance(28000);
  await flush();
  const flags = payloads().filter(p => typeof p.muted === 'boolean');
  assert.equal(flags.length, 8, 'seven failed attempts plus one successful resend');
  assert.deepEqual(flags.at(-1), { muted: false, camera: false, batch: true });
  assert.equal(payloads().filter(p => p.description?.type === 'offer').length, 7,
    'dropped description is bounded and not re-sent');
  assert.equal(f.remoteNotice(), 'Disconnected', 'dropped description surfaces a failure notice');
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
    assert.deepEqual(calls[1], {
      audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true }, video: false,
    });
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

test('group call normalizes null ICE credentials and uses keepalive on pagehide', async () => {
  const f = fixture({
    handler: ({ op }) => {
      if (op === 'join') {
        return {
          sessionId: 'self',
          iceServers: [{ urls: ['stun:stun.l.google.com:19302'], username: null, credential: null }],
          peers: [{ sessionId: 'other', displayName: 'Peer', video: false }],
          signals: [],
        };
      }
      return undefined;
    },
  });
  await flush();
  assert.equal(f.instances.length, 1);
  assert.deepEqual(f.instances[0].config.iceServers, [{ urls: ['stun:stun.l.google.com:19302'] }]);
  f.dispatchWin('pagehide');
  await flush();
  const leaveReq = f.requests.find((r) => r.op === 'leave');
  assert.ok(leaveReq, 'pagehide must send leave');
  assert.equal(leaveReq.keepalive, true, 'pagehide leave must set keepalive: true');
});

function fakeAudioContext({ startState = 'running', resumeRejects = false, resumeHangs = false } = {}) {
  const instances = [];
  class FakeAudioContext {
    constructor() {
      this.state = startState;
      this.closed = false;
      this.resumeCalls = 0;
      this.source = null;
      this.gain = null;
      this.destination = null;
      this.outputTrack = null;
      instances.push(this);
    }
    async resume() {
      this.resumeCalls += 1;
      if (resumeHangs) return new Promise(() => {});
      if (resumeRejects) throw new Error('resume blocked');
      this.state = 'running';
    }
    createMediaStreamSource(stream) {
      const node = {
        stream, connected: [], disconnected: false,
        connect(dest) { this.connected.push(dest); },
        disconnect() { this.disconnected = true; },
      };
      this.source = node;
      return node;
    }
    createGain() {
      const node = {
        gain: { value: 1 }, connected: [], disconnected: false,
        connect(dest) { this.connected.push(dest); },
        disconnect() { this.disconnected = true; },
      };
      this.gain = node;
      return node;
    }
    createMediaStreamDestination() {
      const track = makeTrack('audio');
      const node = {
        track, stream: makeStream([track]), disconnected: false,
        connect() {},
        disconnect() { this.disconnected = true; },
      };
      this.destination = node;
      this.outputTrack = track;
      return node;
    }
    close() {
      this.closed = true;
      this.state = 'closed';
      return Promise.resolve();
    }
  }
  FakeAudioContext.instances = instances;
  return FakeAudioContext;
}

const onePeer = (sessionId = 'z-peer') => ({ sessionId, displayName: 'Peer', video: false });

test('audio panel opens during a call, closes via Escape first, and never pauses the room', async () => {
  const f = fixture({
    video: true,
    devices: [
      { kind: 'audioinput', deviceId: 'mic-1', label: 'Built-in mic' },
      { kind: 'audiooutput', deviceId: 'spk-1', label: 'Built-in speaker' },
    ],
    sink: true,
  });
  assert.equal(f.audioButton().disabled, true, 'audio button waits until capture and join complete');
  await flush();
  assert.equal(f.audioButton().disabled, false);
  assert.equal(f.audioButton().dataset.icon, 'audio');
  assert.equal(f.audioButton().attributes['aria-expanded'], 'false');
  assert.equal(f.audioButton().attributes['aria-controls'], 'gc-audio-panel');
  assert.equal(f.audioPanel().hidden, true);
  assert.equal(f.audioPanel().attributes['aria-label'], 'Audio settings');
  assert.equal(f.mic().disabled, false);
  assert.equal(f.mic().attributes['aria-label'], undefined);

  f.audioButton().onclick();
  await flush();
  assert.equal(f.audioPanel().hidden, false);
  assert.equal(f.audioButton().attributes['aria-expanded'], 'true');
  assert.equal(f.audioClose().focused, true);
  assert.equal(f.leaveButton().tabIndex, -1);
  assert.equal(f.dialog.open, true);

  let prevented = false;
  f.dialog.oncancel({ preventDefault() { prevented = true; } });
  assert.equal(prevented, true);
  assert.equal(f.audioPanel().hidden, true);
  assert.equal(f.audioButton().attributes['aria-expanded'], 'false');
  assert.equal(f.leaveButton().tabIndex, 0);
  assert.equal(f.audioButton().focused, true);
  assert.equal(f.dialog.removed, undefined);
  assert.equal(f.opCount('leave'), 0);

  f.audioButton().onclick();
  await flush();
  f.audioClose().onclick();
  assert.equal(f.audioPanel().hidden, true);
  assert.equal(f.opCount('leave'), 0);

  f.dialog.oncancel({ preventDefault() { prevented = true; } });
  await flush();
  assert.equal(f.dialog.removed, true);
  assert.equal(f.opCount('leave'), 1);
});

test('a terminal failure while the audio panel is open resets panel state and closes with one Escape', async () => {
  const f = fixture();
  await flush();
  f.audioButton().onclick();
  await flush();
  assert.equal(f.audioPanel().hidden, false);
  assert.equal(f.leaveButton().tabIndex, -1, 'Leave is skipped while tabbing into the open panel');

  f.audio.emit('ended');
  await flush();
  assert.equal(f.audioPanel().hidden, true);
  assert.equal(f.audioButton().attributes['aria-expanded'], 'false');
  assert.equal(f.audioButton().hidden, true);
  assert.equal(f.dialog.classList.contains('gc-failed'), true);
  assert.equal(f.leaveButton().lastElementChild.textContent, 'Close');
  assert.equal(f.leaveButton().focused, true);

  let prevented = false;
  f.dialog.oncancel({ preventDefault() { prevented = true; } });
  await flush();
  assert.equal(prevented, false, 'stale panel state must not swallow the closing Escape');
  assert.equal(f.dialog.removed, true);
});

test('unsupported processing options render unchecked with an explanation', async () => {
  const f = fixture({
    supportedConstraints: { noiseSuppression: false, echoCancellation: true, autoGainControl: false },
  });
  await flush();
  f.audioButton().onclick();
  await flush();
  assert.equal(f.noiseToggle().disabled, true);
  assert.equal(f.noiseToggle().checked, false);
  assert.equal(f.echoToggle().disabled, false);
  assert.equal(f.echoToggle().checked, true);
  assert.equal(f.autoGainToggle().disabled, true);
  assert.equal(f.autoGainToggle().checked, false);
  assert.equal(f.processingHint().hidden, false);
  assert.match(f.processingHint().textContent, /unavailable options/);
  f.close();
  await flush();
});

test('audio device lists skip pseudo devices, dedupe ids, and label blank devices safely', async () => {
  const f = fixture({
    devices: [
      { kind: 'audioinput', deviceId: 'default', label: 'Default' },
      { kind: 'audioinput', deviceId: 'communications', label: 'Communications' },
      { kind: 'audioinput', deviceId: '', label: 'Empty' },
      { kind: 'audioinput', deviceId: 'mic-1', label: 'Built-in mic' },
      { kind: 'audioinput', deviceId: 'mic-2', label: '   ' },
      { kind: 'audioinput', deviceId: 'mic-1', label: 'Duplicate mic' },
      { kind: 'audioinput', deviceId: 'mic-3', label: '<b>USB</b>' },
      { kind: 'audiooutput', deviceId: 'spk-1', label: 'Speaker' },
      { kind: 'videoinput', deviceId: 'cam-1', label: 'Camera' },
    ],
    sink: true,
  });
  await flush();
  f.audioButton().onclick();
  await flush();
  assert.deepEqual(f.activeOptions(f.micSelect()).map(option => [option.value, option.textContent]), [
    ['', 'Default'],
    ['mic-1', 'Built-in mic'],
    ['mic-2', 'Microphone 2'],
    ['mic-3', '<b>USB</b>'],
  ]);
  assert.equal(f.micSelect().disabled, false);
  assert.equal(f.devicesHint().hidden, true);
  assert.deepEqual(f.activeOptions(f.speakerSelect()).map(option => [option.value, option.textContent]), [
    ['', 'Default'],
    ['spk-1', 'Speaker'],
  ]);
  assert.equal(f.speakerField().hidden, false);
  assert.equal(f.speakerSelect().disabled, false);
  assert.equal(f.micSelect().attributes['aria-label'], 'Microphone');
  assert.equal(f.speakerSelect().attributes['aria-label'], 'Speaker');
  f.close();
  await flush();
});

test('audio panel degrades gracefully when device enumeration or output routing is unsupported', async () => {
  const bridged = fixture({
    bridge: true,
    sink: true,
    devices: [
      { kind: 'audioinput', deviceId: 'mic-1', label: 'Built-in mic' },
      { kind: 'audiooutput', deviceId: 'spk-1', label: 'Speaker' },
    ],
  });
  await flush();
  bridged.audioButton().onclick();
  await flush();
  assert.equal(bridged.micSelect().disabled, false, 'Android WebView can still pick microphones');
  assert.deepEqual(bridged.activeOptions(bridged.micSelect()).map(option => option.value), ['', 'mic-1']);
  assert.equal(bridged.speakerField().hidden, true, 'Android WebView hides the unsupported output picker');
  assert.equal(bridged.speakerVolume().disabled, false, 'speaker volume still works');
  bridged.close();
  await flush();

  const bare = fixture();
  await flush();
  bare.audioButton().onclick();
  await flush();
  assert.equal(bare.micSelect().disabled, true);
  assert.equal(bare.devicesHint().hidden, false);
  assert.match(bare.devicesHint().textContent, /does not support choosing audio devices/);
  assert.equal(bare.speakerField().hidden, true);
  assert.equal(bare.micGain().disabled, false);
  assert.equal(bare.noiseToggle().disabled, false, 'processing still works without enumerateDevices');
  bare.close();
  await flush();
});

test('speaker volume and output routing apply to every remote player, including peers that join later', async () => {
  const peers = [onePeer()];
  const f = fixture({
    sink: true,
    devices: [
      { kind: 'audiooutput', deviceId: 'spk-1', label: 'Speaker' },
      { kind: 'audiooutput', deviceId: 'spk-2', label: 'Headphones' },
    ],
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers, iceServers: [] };
      if (op === 'poll') return { peers, signals: [] };
      return undefined;
    },
  });
  await flush();
  const self = f.player(0);
  const remote = f.player(1);
  assert.equal(self.volume, 1);
  assert.equal(remote.volume, 1);
  assert.deepEqual(self.sinkCalls, []);
  assert.equal(f.grid().attributes['data-count'], '2');
  assert.equal(f.tile(0).classList.contains('gc-local'), true);
  f.audioButton().onclick();
  await flush();

  f.speakerVolume().value = '35';
  f.speakerVolume().oninput();
  assert.equal(remote.volume, 0.35);
  assert.equal(self.volume, 1);
  assert.equal(f.speakerOutput().textContent, '35%');

  f.speakerSelect().value = 'spk-2';
  f.speakerSelect().onchange();
  await flush();
  assert.deepEqual(remote.sinkCalls, ['spk-2']);
  assert.deepEqual(self.sinkCalls, []);

  peers.push(onePeer('zz-peer'));
  await f.clock.advance(1000);
  await flush();
  assert.equal(f.grid().attributes['data-count'], '3');
  const later = f.player(2);
  assert.ok(later);
  assert.equal(later.volume, 0.35);
  assert.deepEqual(later.sinkCalls, ['spk-2']);
  assert.equal(self.volume, 1);
  assert.deepEqual(self.sinkCalls, []);

  const signalsBefore = f.requests.filter(request => request.op === 'signal').length;
  f.speakerVolume().value = '0';
  f.speakerVolume().oninput();
  assert.equal(remote.volume, 0);
  assert.equal(later.volume, 0);
  assert.equal(self.volume, 1);
  assert.equal(f.requests.filter(request => request.op === 'signal').length, signalsBefore, 'volume never changes signaling flags');
  f.close();
  await flush();
});

test('speaker routing reverts on failure and resets when the chosen output disappears', async () => {
  let outputs = [
    { kind: 'audiooutput', deviceId: 'spk-1', label: 'Speaker' },
    { kind: 'audiooutput', deviceId: 'spk-bad', label: 'Broken' },
  ];
  const peer = onePeer();
  const f = fixture({
    devices: () => [
      { kind: 'audioinput', deviceId: 'mic-1', label: 'Mic' },
      ...outputs,
    ],
    sink: (player, id) => (id === 'spk-bad' ? Promise.reject(new Error('blocked')) : Promise.resolve()),
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  const remote = f.player(1);
  f.audioButton().onclick();
  await flush();

  f.speakerSelect().value = 'spk-bad';
  f.speakerSelect().onchange();
  await flush();
  assert.deepEqual(remote.sinkCalls, ['spk-bad', '']);
  assert.equal(f.speakerSelect().value, '');
  assert.equal(f.audioStatus().textContent, 'Could not switch audio device. Kept the previous one.');
  assert.equal(f.audioStatus().classList.contains('is-error'), true);

  f.speakerSelect().value = 'spk-1';
  f.speakerSelect().onchange();
  await flush();
  assert.deepEqual(remote.sinkCalls, ['spk-bad', '', 'spk-1']);
  assert.equal(f.speakerSelect().value, 'spk-1');
  assert.equal(f.audioStatus().textContent, '');

  outputs = [{ kind: 'audiooutput', deviceId: 'spk-2', label: 'Other' }];
  f.dispatchMedia('devicechange');
  await flush();
  assert.equal(f.speakerSelect().value, '');
  assert.equal(remote.sinkCalls.at(-1), '');
  assert.deepEqual(f.activeOptions(f.speakerSelect()).map(option => option.value), ['', 'spk-2']);

  f.close();
  await flush();
  assert.equal(f.mdListeners.get('devicechange')?.size || 0, 0, 'devicechange listener is removed on leave');
});

test('switching microphone replaces every peer sender, preserves mute, and stops the old capture', async () => {
  const micA = makeTrack('audio', { deviceId: 'mic-1' });
  const micB = makeTrack('audio', { deviceId: 'mic-2' });
  const calls = [];
  const peer = onePeer();
  const f = fixture({
    devices: [
      { kind: 'audioinput', deviceId: 'mic-1', label: 'Built-in mic' },
      { kind: 'audioinput', deviceId: 'mic-2', label: 'USB mic' },
    ],
    getMedia: async ({ constraints }) => {
      calls.push(constraints);
      return makeStream([constraints.audio?.deviceId?.exact === 'mic-2' ? micB : micA]);
    },
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  f.audioButton().onclick();
  await flush();
  assert.equal(f.micSelect().value, 'mic-1');
  assert.deepEqual(f.activeOptions(f.micSelect()).map(option => option.textContent), ['Default', 'Built-in mic', 'USB mic']);

  f.mic().onclick();
  assert.equal(micA.enabled, false);
  const signalsBefore = f.requests.filter(request => request.op === 'signal').length;
  f.micSelect().value = 'mic-2';
  f.micSelect().onchange();
  await flush();
  await flush();

  assert.equal(calls.length, 2);
  assert.deepEqual(calls[1], {
    audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true, deviceId: { exact: 'mic-2' } },
    video: false,
  });
  assert.equal(micA.stopped, true);
  assert.equal(micB.stopped, false);
  assert.equal(micB.enabled, false, 'the replacement capture stays muted');
  assert.equal(f.instances[0].senders[0].track, micB);
  assert.deepEqual(f.player(0).srcObject.getAudioTracks(), [micB]);
  assert.equal(f.mic().attributes['aria-pressed'], 'true');
  assert.equal(f.mic().lastElementChild.textContent, 'Unmute');
  assert.equal(f.requests.filter(request => request.op === 'signal').length, signalsBefore, 'unchanged flags emit no redundant signal');

  f.mic().onclick();
  assert.equal(micB.enabled, true);
  assert.equal(f.mic().attributes['aria-pressed'], 'false');
  assert.equal(f.mic().lastElementChild.textContent, 'Mute');
  assert.equal(f.opCount('leave'), 0);

  micA.emit('ended');
  await flush();
  assert.equal(f.dialog.open, true);
  assert.equal(f.opCount('leave'), 0);
  micB.emit('ended');
  await flush();
  assert.equal(f.leaveButton().lastElementChild.textContent, 'Close');
  assert.equal(f.status(), 'Could not open the microphone or camera. Check your device and try again.');
  assert.equal(f.opCount('leave'), 1);
  f.close();
  await flush();
});

test('muting during a pending microphone swap keeps the replacement track muted with matching flags', async () => {
  const micA = makeTrack('audio', { deviceId: 'mic-1' });
  const micB = makeTrack('audio', { deviceId: 'mic-2' });
  const peer = onePeer();
  const gate = deferred();
  const f = fixture({
    devices: [
      { kind: 'audioinput', deviceId: 'mic-1', label: 'Built-in mic' },
      { kind: 'audioinput', deviceId: 'mic-2', label: 'USB mic' },
    ],
    getMedia: async ({ constraints }) => makeStream([constraints.audio?.deviceId?.exact === 'mic-2' ? micB : micA]),
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  const sender = f.instances[0].senders[0];
  sender.replaceTrack = async next => {
    await gate.promise;
    sender.track = next;
  };
  f.audioButton().onclick();
  await flush();
  f.micSelect().value = 'mic-2';
  f.micSelect().onchange();
  await flush();
  assert.equal(micB.enabled, true);
  assert.equal(micA.enabled, true);

  f.mic().onclick();
  assert.equal(micA.enabled, false);
  assert.equal(micB.enabled, false, 'pending replacement track is muted immediately');
  assert.equal(f.mic().attributes['aria-pressed'], 'true');
  assert.equal(f.mic().lastElementChild.textContent, 'Unmute');
  const mutedFlags = f.requests.filter(request => request.op === 'signal')
    .map(request => JSON.parse(request.body.payload)).filter(payload => typeof payload.muted === 'boolean');
  assert.equal(mutedFlags.at(-1).muted, true);

  gate.resolve();
  await flush();
  await flush();
  assert.equal(sender.track, micB);
  assert.equal(micB.enabled, false, 'replacement stays muted after the swap commits');
  assert.deepEqual(f.player(0).srcObject.getAudioTracks(), [micB]);
  assert.equal(f.mic().attributes['aria-pressed'], 'true');
  assert.equal(f.mic().lastElementChild.textContent, 'Unmute');
  assert.equal(micA.stopped, true);
  assert.equal(f.dialog.open, true);
  f.close();
  await flush();
});

test('a failed microphone switch keeps the active capture and a late switch after close stops its stream', async () => {
  const micA = makeTrack('audio', { deviceId: 'mic-1' });
  let capture = 0;
  let pending = null;
  const f = fixture({
    devices: [
      { kind: 'audioinput', deviceId: 'mic-1', label: 'Built-in mic' },
      { kind: 'audioinput', deviceId: 'mic-2', label: 'USB mic' },
      { kind: 'audioinput', deviceId: 'mic-3', label: 'Late mic' },
    ],
    getMedia: async () => {
      capture += 1;
      if (capture === 1) return makeStream([micA]);
      if (capture === 2) throw { name: 'NotFoundError' };
      pending = deferred();
      return pending.promise;
    },
  });
  await flush();
  f.audioButton().onclick();
  await flush();

  f.micSelect().value = 'mic-2';
  f.micSelect().onchange();
  await flush();
  assert.equal(micA.stopped, false);
  assert.equal(f.player(0).srcObject.getAudioTracks()[0], micA);
  assert.equal(f.micSelect().value, 'mic-1');
  assert.equal(f.audioStatus().textContent, 'Could not switch audio device. Kept the previous one.');
  assert.equal(f.dialog.open, true);
  assert.equal(f.opCount('leave'), 0);

  const lateTrack = makeTrack('audio', { deviceId: 'mic-3' });
  f.micSelect().value = 'mic-3';
  f.micSelect().onchange();
  await flush();
  f.close();
  pending.resolve(makeStream([lateTrack]));
  await flush();
  assert.equal(lateTrack.stopped, true);
  assert.equal(micA.stopped, true);
  assert.equal(f.dialog.removed, true);
  assert.equal(f.clock.pending, 0);
});

test('a peer that rejects the microphone swap is removed and rebuilt with the current capture', async () => {
  const micA = makeTrack('audio', { deviceId: 'mic-1' });
  const micB = makeTrack('audio', { deviceId: 'mic-2' });
  const peer = onePeer();
  const f = fixture({
    devices: [
      { kind: 'audioinput', deviceId: 'mic-1', label: 'Mic' },
      { kind: 'audioinput', deviceId: 'mic-2', label: 'USB' },
    ],
    getMedia: async ({ constraints }) => makeStream([constraints.audio?.deviceId?.exact ? micB : micA]),
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  const firstPC = f.instances[0];
  const oldTile = f.tile(1);
  firstPC.senders[0].replaceTrack = async () => { throw new Error('closed'); };
  f.audioButton().onclick();
  await flush();
  f.micSelect().value = 'mic-2';
  f.micSelect().onchange();
  await flush();
  await flush();
  assert.equal(firstPC.closed, true);
  assert.equal(oldTile.removed, true);
  assert.equal(f.grid().attributes['data-count'], '1');
  assert.equal(micB.stopped, false);

  await f.clock.advance(1000);
  await flush();
  assert.equal(f.instances.length, 2);
  assert.equal(f.instances[1].senders[0].track, micB);
  assert.equal(f.grid().attributes['data-count'], '2');
  const activeTiles = f.grid().children.filter(tile => !tile.removed);
  assert.equal(activeTiles.length, 2);
  assert.equal(activeTiles[1].children[2].textContent, 'Peer');
  f.close();
  await flush();
});

test('mic volume uses a lazy Web Audio graph only away from 100% and returns to raw on reset', async () => {
  const Ctx = fakeAudioContext();
  const micA = makeTrack('audio', { deviceId: 'mic-1' });
  const peer = onePeer();
  const f = fixture({
    audioContext: Ctx,
    getMedia: async () => makeStream([micA]),
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  const pc = f.instances[0];
  assert.equal(Ctx.instances.length, 0, '100% stays on the raw capture track');
  assert.equal(pc.senders[0].track, micA);
  f.audioButton().onclick();
  await flush();

  f.micGain().value = '150';
  f.micGain().oninput();
  await flush();
  await flush();
  assert.equal(Ctx.instances.length, 1);
  const ctx = Ctx.instances[0];
  assert.equal(ctx.gain.gain.value, 1.5);
  assert.equal(ctx.source.connected[0], ctx.gain);
  assert.equal(ctx.gain.connected[0], ctx.destination);
  assert.equal(f.micGainOutput().textContent, '150%');
  assert.equal(pc.senders[0].track, ctx.outputTrack);
  assert.deepEqual(f.player(0).srcObject.getAudioTracks(), [ctx.outputTrack]);
  assert.equal(micA.stopped, false, 'raw microphone keeps feeding the gain graph');
  assert.equal(micA.enabled, true);

  f.micGain().value = '75';
  f.micGain().oninput();
  await flush();
  assert.equal(ctx.gain.gain.value, 0.75);
  assert.equal(Ctx.instances.length, 1, 'gain updates reuse the existing graph');

  f.mic().onclick();
  assert.equal(ctx.outputTrack.enabled, false, 'mute disables the outgoing graph track');
  assert.equal(micA.enabled, true, 'raw input stays live so unmute cannot go silent');
  f.mic().onclick();
  assert.equal(ctx.outputTrack.enabled, true);
  assert.equal(f.mic().lastElementChild.textContent, 'Mute');

  f.micGain().value = '100';
  f.micGain().oninput();
  await flush();
  await flush();
  assert.equal(ctx.closed, true);
  assert.equal(ctx.source.disconnected, true);
  assert.equal(ctx.gain.disconnected, true);
  assert.equal(ctx.destination.disconnected, true);
  assert.equal(ctx.outputTrack.stopped, true);
  assert.equal(pc.senders[0].track, micA);
  assert.deepEqual(f.player(0).srcObject.getAudioTracks(), [micA]);
  assert.equal(micA.stopped, false);

  f.micGain().value = '150';
  f.micGain().oninput();
  await flush();
  await flush();
  assert.equal(Ctx.instances.length, 2);
  f.audioReset().onclick();
  await flush();
  await flush();
  await flush();
  assert.equal(Ctx.instances[1].closed, true);
  assert.equal(f.micGain().value, '100');
  assert.equal(f.micGainOutput().textContent, '100%');
  assert.equal(pc.senders[0].track, micA);
  assert.deepEqual(f.player(0).srcObject.getAudioTracks(), [micA]);
  f.close();
  await flush();
});

test('mic volume falls back to raw audio with a reset slider when Web Audio cannot start', async () => {
  const unsupported = fixture();
  await flush();
  unsupported.audioButton().onclick();
  await flush();
  unsupported.micGain().value = '150';
  unsupported.micGain().oninput();
  await flush();
  assert.equal(unsupported.micGain().value, '100');
  assert.equal(unsupported.micGainOutput().textContent, '100%');
  assert.equal(unsupported.audioStatus().textContent, 'This browser does not support microphone volume.');
  assert.equal(unsupported.audioStatus().classList.contains('is-error'), true);
  assert.equal(unsupported.player(0).srcObject.getAudioTracks()[0], unsupported.audio);
  unsupported.close();
  await flush();

  const Ctx = fakeAudioContext({ startState: 'suspended', resumeRejects: true });
  const micA = makeTrack('audio');
  const f = fixture({ audioContext: Ctx, getMedia: async () => makeStream([micA]) });
  await flush();
  f.audioButton().onclick();
  await flush();
  f.micGain().value = '150';
  f.micGain().oninput();
  await flush();
  assert.equal(Ctx.instances.length, 1);
  assert.equal(Ctx.instances[0].resumeCalls, 1);
  assert.equal(Ctx.instances[0].closed, true);
  assert.equal(f.micGain().value, '100');
  assert.equal(f.micGainOutput().textContent, '100%');
  assert.equal(f.audioStatus().textContent, 'This browser does not support microphone volume.');
  assert.equal(f.player(0).srcObject.getAudioTracks()[0], micA);
  assert.equal(micA.stopped, false);
  f.close();
  await flush();
});

test('a suspended gain graph falls back to raw capture instead of leaving the microphone silent', async () => {
  const Ctx = fakeAudioContext();
  const micA = makeTrack('audio');
  const peer = onePeer();
  const f = fixture({
    audioContext: Ctx,
    getMedia: async () => makeStream([micA]),
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  f.audioButton().onclick();
  await flush();
  f.micGain().value = '150';
  f.micGain().oninput();
  await flush();
  await flush();
  const ctx = Ctx.instances[0];
  assert.equal(f.instances[0].senders[0].track, ctx.outputTrack);

  ctx.state = 'suspended';
  ctx.resume = async () => { throw new Error('needs a user gesture'); };
  f.setVisibility('hidden');
  f.setVisibility('visible');
  await flush();
  await flush();
  await flush();

  assert.equal(ctx.closed, true);
  assert.equal(ctx.outputTrack.stopped, true);
  assert.equal(f.instances[0].senders[0].track, micA);
  assert.deepEqual(f.player(0).srcObject.getAudioTracks(), [micA]);
  assert.equal(f.micGain().value, '100');
  assert.equal(f.micGainOutput().textContent, '100%');
  assert.equal(f.audioStatus().textContent, 'This browser does not support microphone volume.');
  assert.equal(micA.stopped, false);
  f.close();
  await flush();
});

test('voice processing toggles apply all constraints, respect supported keys, and revert failures', async () => {
  const applyCalls = [];
  let rejectEchoOff = false;
  const makeDeviceTrack = () => makeTrack('audio', {
    settings: { noiseSuppression: true, echoCancellation: true, autoGainControl: true },
    onApplyConstraints: constraints => {
      applyCalls.push({ ...constraints });
      if (constraints.noiseSuppression === false) return false;
      if (constraints.echoCancellation === false && rejectEchoOff) throw new Error('no echo cancellation');
      return undefined;
    },
  });
  // Every capture from this device reports all three processing flags as on,
  // even if a recapture asked for noiseSuppression:false (unsupported device).
  const f = fixture({
    getMedia: async () => makeStream([makeDeviceTrack()]),
    supportedConstraints: { noiseSuppression: true, echoCancellation: true, autoGainControl: false },
  });
  await flush();
  f.audioButton().onclick();
  await flush();
  assert.equal(f.noiseToggle().disabled, false);
  assert.equal(f.echoToggle().disabled, false);
  assert.equal(f.autoGainToggle().disabled, true);
  assert.equal(f.noiseToggle().checked, true);

  f.noiseToggle().checked = false;
  f.noiseToggle().onchange();
  await flush();
  await flush();
  await flush();
  assert.deepEqual(applyCalls.at(-1), { echoCancellation: true, noiseSuppression: false, autoGainControl: true });
  assert.equal(f.noiseToggle().checked, true, 'ignored constraint reverts from actual readback');
  assert.equal(f.audioStatus().textContent, 'Could not apply audio settings.');
  assert.equal(f.audioStatus().classList.contains('is-error'), true);

  f.echoToggle().checked = false;
  f.echoToggle().onchange();
  await flush();
  assert.equal(f.echoToggle().checked, false);
  assert.equal(f.player(0).srcObject.getAudioTracks()[0].settings.echoCancellation, false);
  assert.equal(f.audioStatus().textContent, '');
  assert.equal(f.audioStatus().classList.contains('is-error'), false);

  f.echoToggle().checked = true;
  f.echoToggle().onchange();
  await flush();
  assert.equal(f.echoToggle().checked, true);
  assert.equal(f.player(0).srcObject.getAudioTracks()[0].settings.echoCancellation, true);

  rejectEchoOff = true;
  f.echoToggle().checked = false;
  f.echoToggle().onchange();
  await flush();
  await flush();
  await flush();
  assert.equal(f.echoToggle().checked, true, 'rejected constraint rolls back to the last applied value');
  assert.equal(f.audioStatus().textContent, 'Could not apply audio settings.');
  assert.equal(f.audioStatus().classList.contains('is-error'), true);
  f.close();
  await flush();
});

test('processing toggles ignored by applyConstraints are re-captured with the requested profile', async () => {
  const micA = makeTrack('audio', {
    deviceId: 'mic-1',
    settings: { echoCancellation: true, noiseSuppression: true, autoGainControl: true },
    onApplyConstraints: () => false,
  });
  const micB = makeTrack('audio', {
    deviceId: 'mic-1',
    settings: { echoCancellation: true, noiseSuppression: false, autoGainControl: true },
  });
  const calls = [];
  let capture = 0;
  const peer = onePeer();
  const f = fixture({
    devices: [{ kind: 'audioinput', deviceId: 'mic-1', label: 'Built-in mic' }],
    getMedia: async ({ constraints }) => {
      calls.push(constraints);
      capture += 1;
      return makeStream([capture === 1 ? micA : micB]);
    },
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  f.mic().onclick();
  assert.equal(micA.enabled, false);
  f.audioButton().onclick();
  await flush();
  f.noiseToggle().checked = false;
  f.noiseToggle().onchange();
  await flush();
  await flush();
  await flush();

  assert.equal(calls.length, 2);
  assert.deepEqual(calls[1], {
    audio: {
      echoCancellation: true, noiseSuppression: false, autoGainControl: true,
      deviceId: { exact: 'mic-1' },
    },
    video: false,
  });
  assert.equal(micA.stopped, true);
  assert.equal(micB.stopped, false);
  assert.equal(micB.enabled, false, 'mute survives a processing recapture');
  assert.equal(f.instances[0].senders[0].track, micB);
  assert.deepEqual(f.player(0).srcObject.getAudioTracks(), [micB]);
  assert.equal(f.noiseToggle().checked, false);
  assert.equal(f.audioStatus().textContent, '');
  assert.equal(f.audioStatus().classList.contains('is-error'), false);
  f.mic().onclick();
  assert.equal(micB.enabled, true);
  assert.equal(f.mic().lastElementChild.textContent, 'Mute');
  f.close();
  await flush();
});

test('a failed processing recapture restores the previous microphone profile and reverts the toggle', async () => {
  const micA = makeTrack('audio', {
    deviceId: 'mic-1',
    settings: { echoCancellation: true, noiseSuppression: true, autoGainControl: true },
    onApplyConstraints: () => false,
  });
  const micC = makeTrack('audio', {
    deviceId: 'mic-1',
    settings: { echoCancellation: true, noiseSuppression: true, autoGainControl: true },
  });
  const calls = [];
  let capture = 0;
  const f = fixture({
    devices: [{ kind: 'audioinput', deviceId: 'mic-1', label: 'Built-in mic' }],
    getMedia: async ({ constraints }) => {
      calls.push(constraints);
      capture += 1;
      if (capture === 1) return makeStream([micA]);
      if (constraints.audio.noiseSuppression === false) throw { name: 'NotReadableError' };
      return makeStream([micC]);
    },
  });
  await flush();
  f.audioButton().onclick();
  await flush();
  f.noiseToggle().checked = false;
  f.noiseToggle().onchange();
  await flush();
  await flush();
  await flush();

  assert.equal(calls.length, 3);
  assert.equal(calls[1].audio.noiseSuppression, false);
  assert.equal(calls[2].audio.noiseSuppression, true, 'restore attempt uses the previous processing profile');
  assert.equal(micA.stopped, true);
  assert.equal(micC.stopped, false);
  assert.equal(f.player(0).srcObject.getAudioTracks()[0], micC);
  assert.equal(f.noiseToggle().checked, true);
  assert.equal(f.audioStatus().textContent, 'Could not apply audio settings.');
  assert.equal(f.dialog.open, true);
  assert.equal(f.leaveButton().lastElementChild.textContent, 'Leave call');
  f.close();
  await flush();
});

test('a second processing toggle during recapture wins and applies the latest requested profile', async () => {
  const micA = makeTrack('audio', {
    deviceId: 'mic-1',
    settings: { echoCancellation: true, noiseSuppression: true, autoGainControl: true },
    onApplyConstraints: () => false,
  });
  const micB = makeTrack('audio', {
    deviceId: 'mic-1',
    settings: { echoCancellation: true, noiseSuppression: false, autoGainControl: true },
    onApplyConstraints: () => false,
  });
  const micC = makeTrack('audio', {
    deviceId: 'mic-1',
    settings: { echoCancellation: true, noiseSuppression: true, autoGainControl: true },
  });
  const calls = [];
  const pendingRecapture = deferred();
  let capture = 0;
  const f = fixture({
    devices: [{ kind: 'audioinput', deviceId: 'mic-1', label: 'Built-in mic' }],
    getMedia: async ({ constraints }) => {
      calls.push(constraints);
      capture += 1;
      if (capture === 1) return makeStream([micA]);
      if (capture === 2) return pendingRecapture.promise;
      return makeStream([micC]);
    },
  });
  await flush();
  f.audioButton().onclick();
  await flush();
  f.noiseToggle().checked = false;
  f.noiseToggle().onchange();
  await flush();
  assert.equal(calls.length, 2);
  assert.equal(calls[1].audio.noiseSuppression, false);

  f.noiseToggle().checked = true;
  f.noiseToggle().onchange();
  await flush();
  pendingRecapture.resolve(makeStream([micB]));
  await flush();
  await flush();
  await flush();
  await flush();

  assert.equal(calls.length, 3);
  assert.equal(calls[2].audio.noiseSuppression, true);
  assert.equal(micB.stopped, true, 'intermediate capture is replaced by the latest intent');
  assert.equal(micC.stopped, false);
  assert.equal(f.player(0).srcObject.getAudioTracks()[0], micC);
  assert.equal(f.noiseToggle().checked, true);
  assert.equal(f.audioStatus().textContent, '');
  f.close();
  await flush();
});

test('switching microphone while a processing applyConstraints is pending keeps the toggle on the new capture', async () => {
  const gate = deferred();
  const micA = makeTrack('audio', {
    deviceId: 'mic-1',
    settings: { echoCancellation: true, noiseSuppression: true, autoGainControl: true },
    onApplyConstraints: async () => {
      await gate.promise;
      return false; // Chromium-style ignored live change
    },
  });
  const captures = [];
  const peer = onePeer();
  const f = fixture({
    devices: [
      { kind: 'audioinput', deviceId: 'mic-1', label: 'Built-in mic' },
      { kind: 'audioinput', deviceId: 'mic-2', label: 'USB mic' },
    ],
    getMedia: async ({ constraints }) => {
      captures.push(constraints);
      if (captures.length === 1) return makeStream([micA]);
      return makeStream([makeTrack('audio', {
        settings: {
          echoCancellation: constraints.audio.echoCancellation,
          noiseSuppression: constraints.audio.noiseSuppression,
          autoGainControl: constraints.audio.autoGainControl,
          deviceId: 'mic-2',
        },
      })]);
    },
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  f.audioButton().onclick();
  await flush();
  f.noiseToggle().checked = false;
  f.noiseToggle().onchange();
  await flush();
  f.micSelect().value = 'mic-2';
  f.micSelect().onchange();
  await flush();
  gate.resolve();
  await flush();
  await flush();
  await flush();
  await flush();

  assert.equal(captures.length, 2);
  assert.equal(captures[1].audio.noiseSuppression, false, 'new capture uses the toggle the user just chose');
  const newTrack = f.player(0).srcObject.getAudioTracks()[0];
  assert.notEqual(newTrack, micA);
  assert.equal(newTrack.settings.noiseSuppression, false);
  assert.equal(micA.stopped, true);
  assert.equal(f.instances[0].senders[0].track, newTrack);
  assert.equal(f.noiseToggle().checked, false);
  assert.equal(f.audioStatus().textContent, '');
  assert.equal(f.audioStatus().classList.contains('is-error'), false);
  assert.equal(f.dialog.open, true);
  f.close();
  await flush();
});

test('a newer processing toggle arriving while applyConstraints is pending is not overwritten by the stale request', async () => {
  const gate = deferred();
  let applyCount = 0;
  let captures = 0;
  const makeDeviceTrack = () => makeTrack('audio', {
    settings: { noiseSuppression: true, echoCancellation: true, autoGainControl: true },
    onApplyConstraints: async () => {
      applyCount += 1;
      if (applyCount === 1) {
        await gate.promise;
        return false; // ignored Chromium-style live change
      }
      return undefined;
    },
  });
  const f = fixture({
    getMedia: async () => {
      captures += 1;
      return makeStream([makeDeviceTrack()]);
    },
  });
  await flush();
  f.audioButton().onclick();
  await flush();
  f.noiseToggle().checked = false;
  f.noiseToggle().onchange();
  await flush();
  assert.equal(f.noiseToggle().checked, false);
  f.noiseToggle().checked = true;
  f.noiseToggle().onchange();
  await flush();
  gate.resolve();
  await flush();
  await flush();
  await flush();
  await flush();

  assert.equal(captures, 1, 'the stale request must not recapture with the older toggle value');
  assert.equal(f.noiseToggle().checked, true);
  assert.equal(f.audioStatus().textContent, '');
  assert.equal(f.audioStatus().classList.contains('is-error'), false);
  assert.equal(f.player(0).srcObject.getAudioTracks()[0].settings.noiseSuppression, true);
  f.close();
  await flush();
});

test('mic gain changed during a pending microphone switch reaches the replacement gain graph', async () => {
  const Ctx = fakeAudioContext();
  const micA = makeTrack('audio', { deviceId: 'mic-1' });
  const micB = makeTrack('audio', { deviceId: 'mic-2' });
  const peer = onePeer();
  const gate = deferred();
  const f = fixture({
    audioContext: Ctx,
    devices: [
      { kind: 'audioinput', deviceId: 'mic-1', label: 'Built-in mic' },
      { kind: 'audioinput', deviceId: 'mic-2', label: 'USB mic' },
    ],
    getMedia: async ({ constraints }) => makeStream([constraints.audio?.deviceId?.exact === 'mic-2' ? micB : micA]),
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  f.audioButton().onclick();
  await flush();
  f.micGain().value = '150';
  f.micGain().oninput();
  await flush();
  await flush();
  assert.equal(Ctx.instances.length, 1);
  const first = Ctx.instances[0];
  const sender = f.instances[0].senders[0];
  assert.equal(sender.track, first.outputTrack);
  const deliver = sender.replaceTrack.bind(sender);
  sender.replaceTrack = async next => {
    await gate.promise;
    return deliver(next);
  };

  f.micSelect().value = 'mic-2';
  f.micSelect().onchange();
  await flush();
  assert.equal(Ctx.instances.length, 2);
  const second = Ctx.instances[1];
  assert.equal(second.gain.gain.value, 1.5);
  f.micGain().value = '125';
  f.micGain().oninput();
  await flush();
  gate.resolve();
  await flush();
  await flush();
  await flush();

  assert.equal(f.micSelect().value, 'mic-2');
  assert.equal(second.gain.gain.value, 1.25, 'latest slider value is applied to the swapped graph');
  assert.equal(f.micGainOutput().textContent, '125%');
  assert.equal(first.closed, true);
  assert.equal(sender.track, second.outputTrack);
  assert.equal(micB.stopped, false);
  assert.equal(micB.enabled, true);
  f.close();
  await flush();
});

test('mic gain raised again during graph teardown does not get lost on the raw track', async () => {
  const Ctx = fakeAudioContext();
  const micA = makeTrack('audio');
  const peer = onePeer();
  const gate = deferred();
  const f = fixture({
    audioContext: Ctx,
    getMedia: async () => makeStream([micA]),
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  f.audioButton().onclick();
  await flush();
  f.micGain().value = '150';
  f.micGain().oninput();
  await flush();
  await flush();
  assert.equal(Ctx.instances.length, 1);
  const first = Ctx.instances[0];
  const sender = f.instances[0].senders[0];
  assert.equal(sender.track, first.outputTrack);
  const deliver = sender.replaceTrack.bind(sender);
  sender.replaceTrack = async next => {
    await gate.promise;
    return deliver(next);
  };

  f.micGain().value = '100';
  f.micGain().oninput();
  await flush();
  assert.equal(first.closed, false, 'teardown is waiting for the pending sender swap');
  f.micGain().value = '150';
  f.micGain().oninput();
  await flush();
  gate.resolve();
  await flush();
  await flush();
  await flush();
  await flush();

  assert.equal(Ctx.instances.length, 2, 'a new gain graph is built for the re-raised slider');
  const second = Ctx.instances[1];
  assert.equal(second.gain.gain.value, 1.5);
  assert.equal(first.closed, true);
  assert.equal(sender.track, second.outputTrack);
  assert.equal(f.micGain().value, '150');
  assert.equal(f.micGainOutput().textContent, '150%');
  assert.equal(f.audioStatus().textContent, '');
  assert.equal(f.dialog.open, true);
  f.close();
  await flush();
});

test('mic gain raised during recovery teardown is applied to a fresh graph instead of staying raw', async () => {
  const Ctx = fakeAudioContext();
  const micA = makeTrack('audio');
  const peer = onePeer();
  const gate = deferred();
  const f = fixture({
    audioContext: Ctx,
    getMedia: async () => makeStream([micA]),
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  f.audioButton().onclick();
  await flush();
  f.micGain().value = '150';
  f.micGain().oninput();
  await flush();
  await flush();
  assert.equal(Ctx.instances.length, 1);
  const first = Ctx.instances[0];
  const sender = f.instances[0].senders[0];
  assert.equal(sender.track, first.outputTrack);
  const deliver = sender.replaceTrack.bind(sender);
  sender.replaceTrack = async next => {
    await gate.promise;
    return deliver(next);
  };

  first.state = 'suspended';
  first.resume = async () => { throw new Error('needs a user gesture'); };
  f.setVisibility('hidden');
  f.setVisibility('visible');
  await flush();
  await flush();
  assert.equal(f.micGain().value, '100');
  assert.equal(first.closed, false, 'recovery teardown is waiting for the swap');
  f.micGain().value = '150';
  f.micGain().oninput();
  await flush();
  gate.resolve();
  await flush();
  await flush();
  await flush();
  await flush();

  assert.equal(Ctx.instances.length, 2);
  const second = Ctx.instances[1];
  assert.equal(second.gain.gain.value, 1.5);
  assert.equal(first.closed, true);
  assert.equal(sender.track, second.outputTrack);
  assert.equal(f.micGain().value, '150');
  assert.equal(f.micGainOutput().textContent, '150%');
  assert.equal(f.audioStatus().textContent, '');
  assert.equal(f.dialog.open, true);
  f.close();
  await flush();
});

test('Web Audio resume that never settles times out and falls back to raw capture', async () => {
  const Ctx = fakeAudioContext({ startState: 'suspended', resumeHangs: true });
  const micA = makeTrack('audio');
  const f = fixture({ audioContext: Ctx, getMedia: async () => makeStream([micA]) });
  await flush();
  f.audioButton().onclick();
  await flush();
  f.micGain().value = '150';
  f.micGain().oninput();
  await flush();
  assert.equal(Ctx.instances.length, 1);
  assert.equal(Ctx.instances[0].resumeCalls, 1);
  assert.equal(Ctx.instances[0].closed, false);
  assert.equal(f.micGain().value, '150');

  await f.clock.advance(1200);
  await flush();
  await flush();
  assert.equal(Ctx.instances[0].closed, true);
  assert.equal(f.micGain().value, '100');
  assert.equal(f.micGainOutput().textContent, '100%');
  assert.equal(f.audioStatus().textContent, 'This browser does not support microphone volume.');
  assert.equal(f.player(0).srcObject.getAudioTracks()[0], micA);
  assert.equal(micA.stopped, false);
  f.close();
  await flush();
});

test('microphone loss while the join request is pending fails safely and releases the returned seat', async () => {
  const gate = deferred();
  const f = fixture({ handler: ({ op }) => (op === 'join' ? gate.promise : undefined) });
  await flush();
  assert.equal(f.opCount('join'), 1);

  f.audio.emit('ended');
  await flush();
  assert.equal(f.dialog.classList.contains('gc-failed'), true);
  assert.equal(f.status(), 'Could not open the microphone or camera. Check your device and try again.');
  assert.equal(f.leaveButton().lastElementChild.textContent, 'Close');

  gate.resolve({ sessionId: 'late-seat', peers: [], iceServers: [] });
  await flush();
  const leave = f.requests.find(request => request.op === 'leave');
  assert.ok(leave, 'a seat returned after the local failure is released immediately');
  assert.deepEqual(leave.body, { sessionId: 'late-seat' });
  assert.equal(f.opCount('poll'), 0);
  assert.equal(f.instances.length, 0);
  f.close();
  await flush();
});

test('an already-ended microphone at join fails locally without posting join or starting a lease timer', async () => {
  const deadAudio = makeTrack('audio');
  deadAudio.stop();
  const f = fixture({ getMedia: async () => makeStream([deadAudio]) });
  await flush();
  assert.equal(f.opCount('join'), 0);
  assert.equal(f.opCount('leave'), 0);
  assert.equal(f.opCount('poll'), 0);
  assert.equal(f.clock.pending, 0);
  assert.equal(f.dialog.classList.contains('gc-failed'), true);
  assert.equal(f.status(), 'Could not open the microphone or camera. Check your device and try again.');
  assert.equal(f.leaveButton().lastElementChild.textContent, 'Close');
  assert.equal(deadAudio.stopped, true);
  f.close();
  await flush();
});

test('a peer joining during a speaker switch receives the new output device', async () => {
  const pending = deferred();
  const peers = [onePeer('peer-1')];
  const f = fixture({
    sink: (player, id) => pending.promise.then(() => { player.sinkId = id; }),
    devices: [
      { kind: 'audiooutput', deviceId: 'spk-1', label: 'Speaker' },
      { kind: 'audiooutput', deviceId: 'spk-2', label: 'Headphones' },
    ],
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers, iceServers: [] };
      if (op === 'poll') return { peers, signals: [] };
      return undefined;
    },
  });
  await flush();
  f.audioButton().onclick();
  await flush();
  f.speakerSelect().value = 'spk-2';
  f.speakerSelect().onchange();
  await flush();
  const first = f.player(1);
  assert.deepEqual(first.sinkCalls, ['spk-2']);
  assert.equal(f.speakerSelect().disabled, true, 'output picker locks while switching');

  peers.push(onePeer('peer-2'));
  await f.clock.advance(1000);
  await flush();
  const second = f.player(2);
  assert.deepEqual(second.sinkCalls, ['spk-2'], 'peer added mid-switch routes to the target output');

  pending.resolve();
  await flush();
  await flush();
  await flush();
  assert.equal(first.sinkId, 'spk-2');
  assert.equal(second.sinkId, 'spk-2');
  assert.equal(f.speakerSelect().disabled, false);
  assert.equal(f.speakerSelect().value, 'spk-2');
  assert.equal(f.audioStatus().textContent, '');
  f.close();
  await flush();
});

test('speaker volume is disabled when the media element ignores volume changes', async () => {
  const f = fixture({ volumeWritable: false });
  await flush();
  f.audioButton().onclick();
  await flush();
  assert.equal(f.speakerVolume().disabled, true);
  assert.equal(f.speakerOutput().textContent, '—');
  assert.equal(f.speakerVolume().value, '100');
  f.close();
  await flush();
});

test('audio preferences persist between calls without storing device selections', async () => {
  const store = new Map();
  const storage = {
    getItem: key => (store.has(key) ? store.get(key) : null),
    setItem: (key, value) => { store.set(key, String(value)); },
  };
  const f = fixture({ storage, audioContext: fakeAudioContext() });
  await flush();
  f.audioButton().onclick();
  await flush();
  f.micGain().value = '150';
  f.micGain().oninput();
  await flush();
  f.speakerVolume().value = '35';
  f.speakerVolume().oninput();
  f.echoToggle().checked = false;
  f.echoToggle().onchange();
  await flush();
  const saved = JSON.parse(store.get('nexachat.groupCall.audio.v1'));
  assert.deepEqual(saved, {
    micGain: 1.5, outputVolume: 0.35, noiseSuppression: true, echoCancellation: false, autoGainControl: true,
  });
  assert.equal('micId' in saved, false);
  assert.equal('outputId' in saved, false);
  f.close();
  await flush();

  const secondCtx = fakeAudioContext();
  const second = fixture({ storage, audioContext: secondCtx });
  await flush();
  await flush();
  await flush();
  assert.equal(secondCtx.instances.length, 1, 'persisted 150% mic gain is applied on join, not only shown in the slider');
  assert.equal(secondCtx.instances[0].gain.gain.value, 1.5);
  assert.equal(second.player(0).srcObject.getAudioTracks()[0], secondCtx.instances[0].outputTrack);
  second.audioButton().onclick();
  await flush();
  assert.equal(second.micGain().value, '150');
  assert.equal(second.micGainOutput().textContent, '150%');
  assert.equal(second.speakerVolume().value, '35');
  assert.equal(second.speakerOutput().textContent, '35%');
  assert.equal(second.echoToggle().checked, false);
  second.audioReset().onclick();
  await flush();
  await flush();
  await flush();
  await flush();
  assert.deepEqual(JSON.parse(store.get('nexachat.groupCall.audio.v1')), {
    micGain: 1, outputVolume: 1, noiseSuppression: true, echoCancellation: true, autoGainControl: true,
  });
  assert.equal(secondCtx.instances[0].closed, true);
  assert.equal(second.player(0).srcObject.getAudioTracks()[0], second.audio);
  second.close();
  await flush();

  const third = fixture({
    audioContext: fakeAudioContext(),
    storage: { getItem: () => '{bad', setItem: () => { throw new Error('denied'); } },
  });
  await flush();
  third.audioButton().onclick();
  await flush();
  assert.equal(third.micGain().value, '100');
  assert.equal(third.speakerVolume().value, '100');
  third.micGain().value = '130';
  third.micGain().oninput();
  await flush();
  assert.equal(third.micGainOutput().textContent, '130%');
  third.close();
  await flush();
});

test('reset requested during a microphone switch runs after it and restores the default microphone', async () => {
  const micA = makeTrack('audio', { deviceId: 'mic-1' });
  const micB = makeTrack('audio', { deviceId: 'mic-2' });
  const micC = makeTrack('audio', { deviceId: 'mic-1' });
  const pendingSwitch = deferred();
  const calls = [];
  let capture = 0;
  const f = fixture({
    devices: [
      { kind: 'audioinput', deviceId: 'mic-1', label: 'Built-in mic' },
      { kind: 'audioinput', deviceId: 'mic-2', label: 'USB mic' },
    ],
    getMedia: async ({ constraints }) => {
      calls.push(constraints);
      capture += 1;
      if (capture === 1) return makeStream([micA]);
      if (capture === 2) return pendingSwitch.promise;
      return makeStream([micC]);
    },
  });
  await flush();
  f.audioButton().onclick();
  await flush();
  f.micSelect().value = 'mic-2';
  f.micSelect().onchange();
  await flush();
  assert.equal(calls.length, 2);
  f.audioReset().onclick();
  assert.equal(calls.length, 2, 'reset waits for the in-flight capture');
  pendingSwitch.resolve(makeStream([micB]));
  await flush();
  await flush();
  await flush();
  await flush();

  assert.equal(calls.length, 3);
  assert.equal(calls[2].audio.deviceId, undefined, 'pending reset asks for the default microphone');
  assert.equal(calls[2].audio.noiseSuppression, true);
  assert.equal(micA.stopped, true);
  assert.equal(micB.stopped, true);
  assert.equal(micC.stopped, false);
  assert.equal(f.micSelect().value, '');
  assert.equal(f.player(0).srcObject.getAudioTracks()[0], micC);
  assert.equal(f.audioStatus().textContent, '');
  assert.equal(f.dialog.open, true);
  f.close();
  await flush();
});

test('reset restores default microphone, default speaker, 100% levels, and processing on', async () => {
  const Ctx = fakeAudioContext();
  const micA = makeTrack('audio', {
    deviceId: 'mic-1',
    settings: { noiseSuppression: true, echoCancellation: true, autoGainControl: true },
  });
  const micB = makeTrack('audio', { deviceId: 'mic-2' });
  const micC = makeTrack('audio', { deviceId: 'mic-1' });
  const peer = onePeer();
  let captures = 0;
  const captureConstraints = [];
  const f = fixture({
    audioContext: Ctx,
    sink: true,
    devices: [
      { kind: 'audioinput', deviceId: 'mic-1', label: 'Built-in mic' },
      { kind: 'audioinput', deviceId: 'mic-2', label: 'USB mic' },
      { kind: 'audiooutput', deviceId: 'spk-1', label: 'Speaker' },
      { kind: 'audiooutput', deviceId: 'spk-2', label: 'Headphones' },
    ],
    getMedia: async ({ constraints }) => {
      captures += 1;
      captureConstraints.push(constraints);
      if (captures === 1) return makeStream([micA]);
      if (constraints.audio?.deviceId?.exact === 'mic-2') return makeStream([micB]);
      return makeStream([micC]);
    },
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 's1', peers: [peer], iceServers: [] };
      if (op === 'poll') return { peers: [peer], signals: [] };
      return undefined;
    },
  });
  await flush();
  const remote = f.player(1);
  f.audioButton().onclick();
  await flush();

  f.micSelect().value = 'mic-2';
  f.micSelect().onchange();
  await flush();
  await flush();
  assert.equal(f.micSelect().value, 'mic-2');
  assert.equal(micB.stopped, false);
  f.speakerSelect().value = 'spk-2';
  f.speakerSelect().onchange();
  await flush();
  f.speakerVolume().value = '30';
  f.speakerVolume().oninput();
  f.micGain().value = '150';
  f.micGain().oninput();
  await flush();
  await flush();
  f.echoToggle().checked = false;
  f.echoToggle().onchange();
  await flush();
  assert.equal(remote.volume, 0.3);
  assert.equal(remote.sinkCalls.at(-1), 'spk-2');
  assert.equal(Ctx.instances.length, 1);

  f.audioReset().onclick();
  await flush();
  await flush();
  await flush();
  await flush();
  assert.equal(f.micGain().value, '100');
  assert.equal(f.micGainOutput().textContent, '100%');
  assert.equal(f.speakerVolume().value, '100');
  assert.equal(f.speakerOutput().textContent, '100%');
  assert.equal(f.echoToggle().checked, true);
  assert.equal(f.noiseToggle().checked, true);
  assert.equal(remote.volume, 1);
  assert.equal(remote.sinkCalls.at(-1), '');
  assert.equal(f.speakerSelect().value, '');
  assert.equal(f.micSelect().value, '');
  assert.equal(captureConstraints.length, 3);
  assert.equal(captureConstraints[2].audio.deviceId, undefined, 'reset asks the browser for the default microphone');
  assert.equal(captureConstraints[2].audio.echoCancellation, true);
  assert.equal(micB.stopped, true);
  assert.equal(micC.stopped, false);
  assert.equal(Ctx.instances[0].closed, true, 'gain graph returns to raw at 100%');
  assert.equal(f.instances[0].senders[0].track, micC);
  assert.equal(f.player(0).srcObject.getAudioTracks()[0], micC);
  f.close();
  await flush();
});
