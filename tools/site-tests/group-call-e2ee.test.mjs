import test from 'node:test';
import assert from 'node:assert/strict';
import {
  startGroupCall,
  GROUP_CALL_E2EE_HELLO_TIMEOUT_MS,
} from '../../site/social/group-call.js';
import {
  buildCallE2eeOffer,
  createCallE2eeIdentity,
  createWebCallFrameCipher,
  deriveCallE2eeKeys,
  groupCallE2eeScope,
  parseCallE2eeOffer,
} from '../../site/social/call-e2ee.js';

const flush = async () => {
  for (let i = 0; i < 8; i += 1) await new Promise(done => setImmediate(done));
};

const settle = async (ms = 25) => {
  await new Promise(done => setTimeout(done, ms));
  await flush();
};

async function waitFor(predicate, label = 'condition', timeoutMs = 5000) {
  const deadline = Date.now() + timeoutMs;
  for (;;) {
    if (await predicate()) return;
    if (Date.now() > deadline) throw new Error('Timed out waiting for ' + label);
    await new Promise(done => setTimeout(done, 5));
  }
}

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
    append(...items) {
      for (const item of items) {
        item.parentNode = this;
        this.children.push(item);
      }
      this.lastElementChild = items.at(-1);
    },
    setAttribute(name, value) { this.attributes[name] = String(value); },
    getAttribute(name) { return this.attributes[name]; },
    remove() {
      this.removed = true;
      const parent = this.parentNode;
      if (parent) {
        const index = parent.children.indexOf(this);
        if (index >= 0) parent.children.splice(index, 1);
        this.parentNode = null;
      }
    },
    focus() { this.focused = true; },
    showModal() { this.open = true; },
    close() { this.open = false; },
    pause() {},
    async play() {},
  };
  return node;
}

function makeTrack(kind = 'audio') {
  return {
    kind, enabled: true, readyState: 'live', stopped: false,
    listenerSets: {}, listeners: {},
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
    getSettings() { return {}; },
    async applyConstraints() {},
  };
}

function makeStream(tracks) {
  const list = [...tracks];
  return {
    getTracks: () => [...list],
    getAudioTracks: () => list.filter(t => t.kind === 'audio'),
    getVideoTracks: () => list.filter(t => t.kind === 'video'),
    addTrack(track) { if (!list.includes(track)) list.push(track); },
    removeTrack(track) { const i = list.indexOf(track); if (i >= 0) list.splice(i, 1); },
  };
}

const VP8_KEY_HEADER = new Uint8Array([0xd0, 0x12, 0x00, 0x9d, 0x01, 0x2a, 0x40, 0x01, 0xf0, 0x00]);
const VP8_DELTA_HEADER = new Uint8Array([0x31, 0x00, 0x00]);
const encoder = new TextEncoder();

function videoFrame(text, timestamp = 1000, type = 'key') {
  const header = type === 'key' ? VP8_KEY_HEADER : VP8_DELTA_HEADER;
  const body = encoder.encode(text);
  const data = new Uint8Array(header.length + body.length);
  data.set(header, 0);
  data.set(body, header.length);
  return { data: data.buffer, timestamp, type, getMetadata: () => ({ mimeType: 'video/VP8' }) };
}

function audioFrame(text, timestamp = 480) {
  const body = encoder.encode(text);
  const data = new Uint8Array(1 + body.length);
  data[0] = 0x78;
  data.set(body, 1);
  return { data: data.buffer, timestamp, getMetadata: () => ({ mimeType: 'audio/opus' }) };
}

function cloneFrame(frame) {
  return {
    data: frame.data.slice(0),
    timestamp: frame.timestamp,
    type: frame.type,
    getMetadata: () => ({ mimeType: frame.getMetadata?.().mimeType || '' }),
  };
}

const bytesOf = frame => new Uint8Array(frame.data);

// Emulates the encoded-stream endpoint contract used by createEncodedStreams:
// frames pushed into readable flow through the attached transform and land in
// `out` only when the cipher allows them through.
class FakeStreamTap {
  constructor(label = '') {
    this.label = label;
    this.tooLate = false;
    this.streamsUsed = 0;
    this.out = [];
    this.input = null;
    this.rawIn = new ReadableStream({ start: controller => { this.input = controller; } });
    this.sink = new WritableStream({ write: frame => { this.out.push(frame); } });
  }
  createEncodedStreams() {
    if (this.streamsUsed > 0) throw new Error('InvalidStateError: encoded streams already created');
    if (this.tooLate) throw new Error('InvalidStateError: Too late to create encoded streams');
    this.streamsUsed += 1;
    return { readable: this.rawIn, writable: this.sink };
  }
  push(frame) { this.input.enqueue(frame); }
}

function makeDoc(dummyTracks) {
  const docListeners = new Map();
  return {
    body: makeElement('body'),
    visibilityState: 'visible',
    activeElement: null,
    createElement: tag => {
      const node = makeElement(tag);
      if (tag === 'canvas') {
        node.captureStream = () => {
          const track = makeTrack('video');
          dummyTracks.push(track);
          node.streamTracks = [track];
          return { getVideoTracks: () => [...node.streamTracks], getTracks: () => [...node.streamTracks] };
        };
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
}

function makeFixture({
  actor = 'me', sessionId = 'm1', video = false, peers = [], lang = 'en', e2ee = true,
  getMedia, handler,
} = {}) {
  const clock = createClock();
  const requests = [];
  const instances = [];
  const audio = makeTrack('audio');
  const cameraTrack = video ? makeTrack('video') : null;
  const defaultStream = makeStream(video ? [audio, cameraTrack] : [audio]);
  const dummyTracks = [];
  const doc = makeDoc(dummyTracks);
  const winListeners = new Map();

  class FakeRTCRtpSender extends FakeStreamTap {
    static getCapabilities(kind) {
      return {
        codecs: kind === 'video'
          ? [{ mimeType: 'video/VP8' }, { mimeType: 'video/rtx' }, { mimeType: 'video/H264' }, { mimeType: 'video/VP9' }]
          : [{ mimeType: 'audio/opus' }, { mimeType: 'audio/PCMU' }, { mimeType: 'audio/G722' }],
      };
    }
  }
  class FakeRTCRtpReceiver extends FakeStreamTap {}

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
      this.log = [];
      this.closed = false;
      instances.push(this);
    }
    makeTransceiver(direction, sender, receiver, origin) {
      const pc = this;
      const kind = receiver.track?.kind || sender.track?.kind || 'audio';
      return {
        mid: null, direction, currentDirection: null, sender, receiver, origin, codecPreferences: [],
        setCodecPreferences(list) { this.codecPreferences = list; pc.log.push('codecPrefs-' + kind); },
      };
    }
    addTrack(track) {
      const sender = new FakeRTCRtpSender();
      sender.track = track;
      sender.parameterCalls = [];
      sender.replaceCalls = [];
      sender.getParameters = () => ({ encodings: [{ maxBitrate: undefined, active: true }], transactionId: 't' });
      sender.setParameters = async params => { sender.parameterCalls.push(structuredClone(params)); };
      sender.replaceTrack = async next => { sender.track = next; sender.replaceCalls.push(next); };
      const receiver = new FakeRTCRtpReceiver();
      receiver.track = { kind: track.kind };
      this.transceivers.push(this.makeTransceiver('sendrecv', sender, receiver, 'addTrack'));
      this.senders.push(sender);
      this.log.push('addTrack-' + track.kind);
      return sender;
    }
    removeTrack(sender) {
      const transceiver = this.transceivers.find(t => t.sender === sender);
      if (!transceiver) return;
      const kind = transceiver.receiver?.track?.kind || 'audio';
      sender.track = null;
      transceiver.direction = 'recvonly';
      this.log.push('removeTrack-' + kind);
    }
    addTransceiver(kind, options) {
      const sender = new FakeRTCRtpSender();
      sender.track = null;
      const receiver = new FakeRTCRtpReceiver();
      receiver.track = { kind };
      if (this.remoteDescription) receiver.tooLate = true;
      const direction = options?.direction || 'sendrecv';
      const transceiver = this.makeTransceiver(direction, sender, receiver, 'addTransceiver');
      this.transceivers.push(transceiver);
      this.log.push('addTransceiver-' + kind + '-' + direction);
      return transceiver;
    }
    getTransceivers() { return this.transceivers; }
    getSenders() { return this.senders; }
    getReceivers() { return this.transceivers.map(t => t.receiver); }
    sdp() {
      const kinds = [];
      for (const t of this.transceivers) {
        const kind = t.receiver?.track?.kind || t.sender?.track?.kind;
        if (kind && !kinds.includes(kind)) kinds.push(kind);
      }
      const order = ['audio', 'video'].filter(k => kinds.includes(k));
      return 'v=0\r\n' + order.map(k => `m=${k} 9 UDP/TLS/RTP/SAVPF 96`).join('\r\n') + '\r\n';
    }
    async createOffer(options) {
      if (this.signalingState !== 'stable' && this.signalingState !== 'have-local-offer') {
        throw new Error('InvalidStateError: createOffer in ' + this.signalingState);
      }
      this.offerOptions.push(options || {});
      this.log.push('createOffer');
      return { type: 'offer', sdp: this.sdp() };
    }
    async createAnswer() {
      if (this.signalingState !== 'have-remote-offer') {
        throw new Error('InvalidStateError: createAnswer in ' + this.signalingState);
      }
      this.log.push('createAnswer');
      return { type: 'answer', sdp: this.sdp() };
    }
    async setLocalDescription(description) {
      if (description.type === 'offer') {
        if (this.signalingState !== 'stable' && this.signalingState !== 'have-local-offer') {
          throw new Error('InvalidStateError: setLocalDescription offer in ' + this.signalingState);
        }
        this.localDescription = { ...description };
        this.signalingState = 'have-local-offer';
      } else if (description.type === 'answer') {
        if (this.signalingState !== 'have-remote-offer') {
          throw new Error('InvalidStateError: setLocalDescription answer in ' + this.signalingState);
        }
        this.localDescription = { ...description };
        this.signalingState = 'stable';
      } else {
        throw new Error('Unsupported local description ' + description.type);
      }
      this.log.push('setLocalDescription-' + description.type);
    }
    async setRemoteDescription(description) {
      if (description.type === 'answer') {
        if (this.signalingState !== 'have-local-offer') {
          throw new Error('InvalidStateError: answer requires have-local-offer');
        }
        // Chrome rejects createEncodedStreams() once a remote description is applied.
        for (const t of this.transceivers) {
          t.receiver.tooLate = true;
          if (!t.currentDirection) t.currentDirection = t.direction === 'recvonly' ? 'recvonly' : 'sendrecv';
        }
        this.remoteDescription = { ...description };
        this.signalingState = 'stable';
      } else if (description.type === 'offer') {
        if (this.signalingState === 'closed' || this.signalingState === 'have-local-offer') {
          throw new Error('InvalidStateError: cannot set remote offer in ' + this.signalingState);
        }
        for (const t of this.transceivers) t.receiver.tooLate = true;
        // Real Chrome only associates addTrack()-created transceivers when an
        // answerer applies a remote offer; m-lines without one get a fresh
        // receiver created during SRD whose createEncodedStreams() is too late.
        for (const match of String(description.sdp || '').matchAll(/^m=(audio|video)\b/gm)) {
          const kind = match[1];
          if (this.transceivers.some(t => t.origin === 'addTrack'
              && (t.receiver?.track?.kind || t.sender?.track?.kind) === kind)) continue;
          const sender = new FakeRTCRtpSender();
          sender.track = null;
          const receiver = new FakeRTCRtpReceiver();
          receiver.track = { kind };
          receiver.tooLate = true;
          const transceiver = this.makeTransceiver('recvonly', sender, receiver, 'auto');
          transceiver.currentDirection = 'recvonly';
          this.transceivers.push(transceiver);
          this.log.push('autoTransceiver-' + kind);
        }
        for (const t of this.transceivers) {
          if (!t.currentDirection) t.currentDirection = t.direction === 'recvonly' ? 'recvonly' : 'sendrecv';
        }
        this.remoteDescription = { ...description };
        this.signalingState = 'have-remote-offer';
      } else {
        throw new Error('Unsupported remote description ' + description.type);
      }
      this.log.push('setRemoteDescription-' + description.type);
    }
    async addIceCandidate(candidate) { this.addedCandidates.push(candidate); }
    close() {
      this.closed = true;
      this.connectionState = 'closed';
      this.signalingState = 'closed';
    }
    setState(state) {
      this.connectionState = state;
      if (state === 'closed') this.signalingState = 'closed';
      this.onconnectionstatechange?.();
    }
    emitCandidate(candidate) { this.onicecandidate?.({ candidate }); }
    completeGathering() { this.iceGatheringState = 'complete'; this.onicegatheringstatechange?.(); }
  }

  const mediaDevices = {
    getUserMedia: constraints => (getMedia
      ? Promise.resolve().then(() => getMedia({ audio, cameraTrack, stream: defaultStream, constraints }))
      : Promise.resolve(defaultStream)),
  };
  const win = {
    setTimeout: (fn, ms) => clock.setTimeout(fn, ms),
    clearTimeout: id => clock.clearTimeout(id),
    addEventListener(type, fn) {
      if (!winListeners.has(type)) winListeners.set(type, new Set());
      winListeners.get(type).add(fn);
    },
    removeEventListener(type, fn) { winListeners.get(type)?.delete(fn); },
    MediaStream: class FakeStream {
      constructor(tracks = []) { this.tracks = [...tracks]; }
      addTrack(track) { if (!this.tracks.includes(track)) this.tracks.push(track); }
      getTracks() { return [...this.tracks]; }
      getVideoTracks() { return this.tracks.filter(t => t.kind === 'video'); }
      getAudioTracks() { return this.tracks.filter(t => t.kind === 'audio'); }
    },
    RTCPeerConnection: FakePC,
    navigator: { mediaDevices },
    ...(e2ee ? {
      crypto: globalThis.crypto,
      RTCRtpSender: FakeRTCRtpSender,
      RTCRtpReceiver: FakeRTCRtpReceiver,
      TransformStream: globalThis.TransformStream,
    } : {}),
  };
  const client = {
    async request(path, options = {}) {
      const op = path.split('/').pop();
      const method = options.method || 'POST';
      const body = options.body;
      requests.push({ op, method, body });
      if (handler) {
        const result = await handler({ op, body, method, actor, clock, requests });
        if (result !== undefined) return result;
      }
      if (op === 'join') return { sessionId, peers, iceServers: [] };
      if (op === 'poll') return { peers: [], signals: [] };
      if (op === 'active') return { active: true, participants: 2, video: false };
      return null;
    },
  };
  const close = startGroupCall({ conversationId: 'conv', video, doc, win, client, lang });
  const dialog = doc.body.lastElementChild;
  return {
    clock, requests, close, dialog, win, doc, instances, audio, cameraTrack, dummyTracks,
    e2eeBadge: () => dialog.children[6],
    e2eeText: () => dialog.children[6]?.children?.[1]?.textContent ?? '',
    e2eeState: () => dialog.dataset.e2ee,
    grid: () => dialog.children[2],
    tile: index => dialog.children[2]?.children?.[index],
    remoteTiles: () => (dialog.children[2]?.children || []).slice(1),
    remoteTile: index => dialog.children[2]?.children?.[index + 1],
    mic: () => dialog.children[3].children[0],
    camera: () => dialog.children[3].children[1],
    payloads: () => requests.filter(r => r.op === 'signal').map(r => JSON.parse(r.body.payload)),
  };
}

async function awaitJoined(f) {
  await waitFor(() => f.requests.some(r => r.op === 'join') && !f.mic().disabled, 'fixture joined');
  await flush();
}

async function pollTick(f, ms = 1000) {
  await f.clock.advance(ms);
  await settle(25);
}

function makeInbox() {
  return { signals: [], seq: 0 };
}

function enqueueSignal(inbox, from, message) {
  inbox.seq += 1;
  inbox.signals.push({ seq: inbox.seq, from, payload: JSON.stringify(message) });
  return inbox.seq;
}

function helloMessage(identity) {
  return { e2ee: buildCallE2eeOffer(identity, { modes: ['web-v1'], required: false }) };
}

function findTransceiver(pc, kind) {
  return pc.transceivers.find(t => (t.receiver?.track?.kind || t.sender?.track?.kind) === kind);
}

function remoteRole(ourRole) {
  return ourRole === 'a' ? 'b' : 'a';
}

async function deriveRemoteKeys({ identity, localPub, ourRole, sessionA, sessionB }) {
  return deriveCallE2eeKeys({
    source: globalThis,
    privateKey: identity.privateKey,
    localPub: identity.pub,
    peerPub: localPub,
    localRole: remoteRole(ourRole),
    mode: 'web-v1',
    scope: groupCallE2eeScope('conv', sessionA, sessionB),
  });
}

function fireRemoteTrack(pc, transceiver, currentDirection = 'sendrecv') {
  const track = makeTrack(transceiver.receiver.track.kind);
  pc.ontrack?.({
    track,
    receiver: transceiver.receiver,
    transceiver: { currentDirection },
  });
  return track;
}

const PEER_Z = { sessionId: 'z-peer', displayName: 'Zed', video: true };

// A two-peer in-memory relay: join/poll/signal/leave match the server contract.
class MeshRelay {
  constructor() {
    this.sessions = new Map();
    this.pending = new Map();
    this.seq = 0;
    this.signalLog = [];
  }
  handle(actor, sessionId, op, body) {
    if (op === 'join') {
      this.sessions.set(sessionId, {
        sessionId, displayName: actor.toUpperCase(), video: Boolean(body?.video),
      });
      return { sessionId, peers: this.peersFor(sessionId), iceServers: [] };
    }
    if (op === 'leave') {
      this.sessions.delete(body.sessionId);
      this.pending.delete(body.sessionId);
      return null;
    }
    if (op === 'active') {
      return { active: true, participants: this.sessions.size, video: false };
    }
    if (op === 'signal') {
      this.seq += 1;
      const payload = JSON.parse(body.payload);
      const entry = { seq: this.seq, from: body.sessionId, to: body.to, payload };
      this.signalLog.push(entry);
      if (!this.pending.has(body.to)) this.pending.set(body.to, []);
      this.pending.get(body.to).push({ seq: this.seq, from: body.sessionId, payload: body.payload });
      return null;
    }
    if (op === 'poll') {
      const sid = body.sessionId;
      const after = body.after || 0;
      const signals = (this.pending.get(sid) || []).filter(s => s.seq > after);
      return { peers: this.peersFor(sid), signals };
    }
    return null;
  }
  peersFor(sessionId) {
    return [...this.sessions.values()]
      .filter(m => m.sessionId !== sessionId)
      .map(({ sessionId: id, displayName, video }) => ({ sessionId: id, displayName, video }));
  }
}

async function pumpMesh(fixtures, done, rounds = 4) {
  for (let i = 0; i < rounds; i += 1) {
    for (const f of fixtures) {
      await f.clock.advance(1000);
      await settle(25);
    }
    if (done()) return;
  }
}

test('group E2EE hello is the first signal, receivers and VP8/Opus codec prefs are applied before negotiation, and media stays locked', async () => {
  const f = makeFixture({
    actor: 'm1', sessionId: 'm1', video: true,
    handler: ({ op }) => {
      if (op === 'join' || op === 'poll') return { sessionId: 'm1', peers: [PEER_Z], iceServers: [], signals: [] };
      return undefined;
    },
  });
  await awaitJoined(f);
  await settle();

  const payloads = f.payloads();
  assert.ok(payloads.length >= 3, 'hello, flags and description were sent');
  const first = payloads[0];
  assert.deepEqual(Object.keys(first), ['e2ee'], 'hello is the first queued signal to a peer');
  const hello = parseCallE2eeOffer(first.e2ee);
  assert.ok(hello, 'hello carries a structurally valid E2EE offer');
  assert.equal(hello.v, 1);
  assert.deepEqual(hello.modes, ['web-v1']);
  assert.equal(hello.required, false);
  assert.equal(hello.pub.length, 87);
  assert.equal(typeof payloads[1].muted, 'boolean', 'flags follow the hello');
  assert.equal(payloads[2].description?.type, 'offer', 'the offer follows the hello');
  assert.ok(payloads.slice(1).every(p => p.e2ee?.pub === hello.pub),
    'follow-up signals repeat the same offer until the leg falls back');

  const pc = f.instances[0];
  const audioTx = findTransceiver(pc, 'audio');
  const videoTx = findTransceiver(pc, 'video');
  assert.ok(audioTx && videoTx);
  // Preference must be restricted before the offer is created.
  assert.ok(pc.log.indexOf('codecPrefs-audio') > pc.log.indexOf('addTrack-audio'));
  assert.ok(pc.log.indexOf('codecPrefs-video') > pc.log.indexOf('addTrack-video'));
  assert.ok(pc.log.indexOf('codecPrefs-video') < pc.log.indexOf('createOffer'));
  assert.ok(pc.log.indexOf('setRemoteDescription-answer') < 0);
  assert.deepEqual(audioTx.codecPreferences.map(c => c.mimeType), ['audio/opus']);
  assert.deepEqual(videoTx.codecPreferences.map(c => c.mimeType), ['video/VP8', 'video/rtx']);

  // Every receiver (and sender) got its encoded transform before SRD; the fake
  // throws "Too late" if binding ever happens after a remote description.
  assert.equal(audioTx.receiver.streamsUsed, 1);
  assert.equal(videoTx.receiver.streamsUsed, 1);
  assert.equal(audioTx.sender.streamsUsed, 1);
  assert.equal(videoTx.sender.streamsUsed, 1);

  // Locked ciphers drop outgoing frames until the peer hello arrives.
  videoTx.sender.push(videoFrame('locked-secret-video', 1000));
  audioTx.sender.push(audioFrame('locked-secret-audio', 480));
  await settle(40);
  assert.equal(videoTx.sender.out.length, 0, 'locked video frames are dropped');
  assert.equal(audioTx.sender.out.length, 0, 'locked audio frames are dropped');

  assert.equal(f.e2eeState(), 'pending');
  assert.equal(f.e2eeBadge().hidden, false);
  assert.equal(f.e2eeText(), 'Encrypting…');
  assert.equal(f.remoteTile(0).dataset.e2ee, 'pending');
  assert.equal(f.remoteTile(0).dataset.e2eeSas, undefined);

  f.close();
  await settle();
  assert.equal(f.clock.pending, 0, 'closing clears the hello timeout and poll timers');
});

test('two-peer mesh derives the same SAS, unlocks ciphers and carries encrypted VP8/Opus both ways', async () => {
  const relay = new MeshRelay();
  const relayHandler = (actor, sessionId) => ({ op, body }) => relay.handle(actor, sessionId, op, body);
  const fa = makeFixture({ actor: 'a', sessionId: 'aaa', video: true, handler: relayHandler('a', 'aaa') });
  await awaitJoined(fa);
  const fb = makeFixture({ actor: 'b', sessionId: 'zzz', video: true, handler: relayHandler('b', 'zzz') });
  await awaitJoined(fb);

  await pumpMesh([fa, fb], () => fa.e2eeState() === 'active' && fb.e2eeState() === 'active'
    && fa.instances[0]?.remoteDescription?.type === 'answer'
    && fb.instances[0]?.remoteDescription?.type === 'offer', 4);
  assert.equal(fa.e2eeState(), 'active');
  assert.equal(fb.e2eeState(), 'active');
  assert.equal(fa.instances[0].signalingState, 'stable', 'offerer applied the answer');
  assert.equal(fb.instances[0].signalingState, 'stable', 'answerer completed negotiation');
  assert.equal(fa.e2eeText(), 'End-to-end encrypted');
  assert.equal(fb.e2eeText(), 'End-to-end encrypted');

  const tileA = fa.remoteTile(0);
  const tileB = fb.remoteTile(0);
  assert.equal(tileA.dataset.e2ee, 'active');
  assert.equal(tileB.dataset.e2ee, 'active');
  const sasA = tileA.dataset.e2eeSas;
  const sasB = tileB.dataset.e2eeSas;
  assert.match(sasA, /^[0-9A-F]{4}-[0-9A-F]{4}$/);
  assert.equal(sasA, sasB, 'both sides derive the same SAS for the leg');
  assert.equal(tileA.children[4].hidden, false, 'SAS pill is visible on the remote tile');
  assert.equal(tileA.children[4].textContent, sasA, 'SAS pill renders the code');
  assert.equal(tileB.children[4].textContent, sasB);

  // The symmetric hello is the first signal in each direction.
  const aToB = relay.signalLog.filter(s => s.from === 'aaa' && s.to === 'zzz');
  const bToA = relay.signalLog.filter(s => s.from === 'zzz' && s.to === 'aaa');
  assert.ok(aToB.length >= 3 && bToA.length >= 3);
  for (const [label, list] of [['a->b', aToB], ['b->a', bToA]]) {
    assert.deepEqual(Object.keys(list[0].payload), ['e2ee'], `${label} first signal is hello`);
    const hello = parseCallE2eeOffer(list[0].payload.e2ee);
    assert.ok(hello && hello.modes.includes('web-v1'), `${label} hello is valid`);
    assert.equal(typeof list[1].payload.muted, 'boolean', `${label} flags second`);
    assert.ok(list[2].payload.description, `${label} description third`);
    for (const later of list.slice(1)) {
      assert.equal(later.payload.e2ee?.pub, hello.pub,
        `${label} follow-up signals repeat the same offer so a lost hello recovers`);
    }
  }
  assert.equal(aToB[2].payload.description.type, 'offer', 'lower session id offers');
  assert.equal(bToA[2].payload.description.type, 'answer', 'higher session id answers');
  const pubA = parseCallE2eeOffer(aToB[0].payload.e2ee).pub;
  const pubB = parseCallE2eeOffer(bToA[0].payload.e2ee).pub;
  assert.notEqual(pubA, pubB, 'each side has its own ephemeral identity');
  for (let i = 1; i < aToB.length; i += 1) {
    assert.equal(aToB[i].payload.e2ee.pub, pubA, 'later A->B signals repeat A offer');
  }
  for (let i = 1; i < bToA.length; i += 1) {
    assert.equal(bToA[i].payload.e2ee.pub, pubB, 'later B->A signals repeat B offer');
  }

  const pcA = fa.instances[0];
  const pcB = fb.instances[0];
  for (const [label, pc] of [['offerer', pcA], ['answerer', pcB]]) {
    const audioTx = findTransceiver(pc, 'audio');
    const videoTx = findTransceiver(pc, 'video');
    assert.deepEqual(audioTx.codecPreferences.map(c => c.mimeType), ['audio/opus'], label);
    assert.deepEqual(videoTx.codecPreferences.map(c => c.mimeType), ['video/VP8', 'video/rtx'], label);
    assert.equal(audioTx.receiver.streamsUsed, 1);
    assert.equal(videoTx.receiver.streamsUsed, 1);
    for (const kind of ['audio', 'video']) {
      const tx = findTransceiver(pc, kind);
      const prefsAt = pc.log.lastIndexOf('codecPrefs-' + kind);
      assert.ok(prefsAt >= 0, `${label} ${kind} prefs applied`);
      assert.ok(pc.log.indexOf('setRemoteDescription-offer') < 0 || prefsAt < pc.log.indexOf('setRemoteDescription-offer'), `${label} ${kind} prefs before SRD offer`);
      assert.ok(pc.log.indexOf('createAnswer') < 0 || prefsAt < pc.log.indexOf('createAnswer'), `${label} ${kind} prefs before answer`);
      assert.ok(pc.log.indexOf('createOffer') < 0 || prefsAt < pc.log.indexOf('createOffer'), `${label} ${kind} prefs before offer`);
      assert.equal(tx.receiver.tooLate, true, 'receiver transforms were bound before SRD');
    }
  }
  assert.equal(aToB[2].payload.description.sdp.includes('m=video'), true);
  assert.equal(bToA[2].payload.description.sdp.includes('m=video'), true);

  // A -> B encrypted video.
  const aVideo = findTransceiver(pcA, 'video');
  const bVideo = findTransceiver(pcB, 'video');
  const plainA = videoFrame('mesh-secret-video-from-a', 9000);
  const plainABytes = bytesOf(plainA);
  aVideo.sender.push(videoFrame('mesh-secret-video-from-a', 9000));
  await waitFor(() => aVideo.sender.out.length === 1, 'A video ciphertext');
  const wireA = aVideo.sender.out[0];
  const wireABytes = bytesOf(wireA);
  assert.deepEqual([...wireABytes.slice(0, 10)], [...VP8_KEY_HEADER], 'VP8 key header stays readable');
  assert.equal(wireABytes[10], 1, 'web-v1 version follows the header');
  assert.notDeepEqual([...wireABytes.slice(10)], [...plainABytes.slice(10)], 'payload is encrypted');
  assert.equal(Buffer.from(wireABytes).includes(Buffer.from(encoder.encode('mesh-secret-video-from-a'))), false);
  aVideo.sender.out.length = 0; // capture only the wire copy
  bVideo.receiver.push(cloneFrame(wireA));
  await waitFor(() => bVideo.receiver.out.length === 1, 'B decrypted video');
  assert.deepEqual(bytesOf(bVideo.receiver.out[0]), plainABytes);

  // B -> A encrypted audio.
  const aAudio = findTransceiver(pcA, 'audio');
  const bAudio = findTransceiver(pcB, 'audio');
  const plainB = audioFrame('opus-from-b', 481);
  bAudio.sender.push(audioFrame('opus-from-b', 481));
  await waitFor(() => bAudio.sender.out.length === 1, 'B audio ciphertext');
  const wireB = bAudio.sender.out[0];
  const wireBBytes = bytesOf(wireB);
  assert.equal(wireBBytes[0], 0x78, 'Opus TOC stays readable');
  assert.equal(wireBBytes[1], 1, 'version follows the TOC');
  bAudio.sender.out.length = 0;
  aAudio.receiver.push(cloneFrame(wireB));
  await waitFor(() => aAudio.receiver.out.length === 1, 'A decrypted audio');
  assert.deepEqual(bytesOf(aAudio.receiver.out[0]), bytesOf(plainB));

  // B -> A encrypted video and A -> B encrypted audio complete the mesh pair.
  bVideo.sender.push(videoFrame('mesh-secret-video-from-b', 9100, 'delta'));
  await waitFor(() => bVideo.sender.out.length === 1, 'B video ciphertext');
  const wireBVideo = bVideo.sender.out[0];
  bVideo.sender.out.length = 0;
  assert.equal(bytesOf(wireBVideo)[3], 1, 'delta frames keep 3 header bytes before the version');
  aVideo.receiver.push(cloneFrame(wireBVideo));
  await waitFor(() => aVideo.receiver.out.length === 1, 'A decrypted B video');
  assert.deepEqual(bytesOf(aVideo.receiver.out[0]), bytesOf(videoFrame('mesh-secret-video-from-b', 9100, 'delta')));
  aAudio.sender.push(audioFrame('opus-from-a', 482));
  await waitFor(() => aAudio.sender.out.length === 1, 'A audio ciphertext');
  const wireAAudio = aAudio.sender.out[0];
  aAudio.sender.out.length = 0;
  bAudio.receiver.push(cloneFrame(wireAAudio));
  await waitFor(() => bAudio.receiver.out.length === 1, 'B decrypted A audio');
  assert.deepEqual(bytesOf(bAudio.receiver.out[0]), bytesOf(audioFrame('opus-from-a', 482)));

  // ICE restart reuses the established PC, ciphers and keys: E2EE is never renegotiated.
  const topologyLog = pc => pc.log.filter(entry => /^(addTrack|addTransceiver|removeTrack)/.test(entry)).length;
  const topologyA = topologyLog(pcA);
  const topologyB = topologyLog(pcB);
  const e2eePubsBefore = new Set(relay.signalLog.map(s => s.payload.e2ee?.pub).filter(Boolean));
  assert.equal(e2eePubsBefore.size, 2, 'one ephemeral offer per side before ICE restart');
  const answersBefore = relay.signalLog.filter(s => s.from === 'zzz' && s.payload.description?.type === 'answer').length;
  pcA.setState('failed');
  await settle(25);
  assert.equal(pcA.offerOptions.some(options => options.iceRestart === true), true,
    'offerer started an ICE restart offer after failure');
  for (let round = 0; round < 4; round += 1) {
    await fa.clock.advance(1000);
    await settle(25);
    await fb.clock.advance(1000);
    await settle(25);
    const answers = relay.signalLog.filter(s => s.from === 'zzz' && s.payload.description?.type === 'answer').length;
    if (answers > answersBefore && pcA.signalingState === 'stable') break;
  }
  assert.equal(relay.signalLog.filter(s => s.from === 'zzz' && s.payload.description?.type === 'answer').length,
    answersBefore + 1, 'answerer replied to the ICE restart offer');
  assert.equal(pcA.signalingState, 'stable');
  assert.equal(topologyLog(pcA), topologyA, 'ICE restart added no transceivers or senders on the offerer');
  assert.equal(topologyLog(pcB), topologyB, 'ICE restart added no transceivers or senders on the answerer');
  assert.equal(pcA.transceivers.length, 2, 'offerer transceivers unchanged');
  assert.equal(pcB.transceivers.length, 2, 'answerer transceivers unchanged');
  const e2eePubsAfter = new Set(relay.signalLog.map(s => s.payload.e2ee?.pub).filter(Boolean));
  assert.deepEqual(e2eePubsAfter, e2eePubsBefore,
    'ICE restart reuses the same offer/key identity and never renegotiates E2EE');
  assert.equal(fa.remoteTile(0).dataset.e2eeSas, sasA, 'offerer SAS unchanged across ICE restart');
  assert.equal(fb.remoteTile(0).dataset.e2eeSas, sasB, 'answerer SAS unchanged across ICE restart');
  assert.equal(fa.e2eeState(), 'active');
  assert.equal(fb.e2eeState(), 'active');
  pcA.setState('connected');
  aVideo.receiver.out.length = 0;
  bVideo.sender.push(videoFrame('after-restart-from-b', 9200, 'delta'));
  await waitFor(() => bVideo.sender.out.length === 1, 'B video ciphertext after restart');
  const wireAfterRestart = bVideo.sender.out[0];
  bVideo.sender.out.length = 0;
  aVideo.receiver.push(cloneFrame(wireAfterRestart));
  await waitFor(() => aVideo.receiver.out.length === 1, 'A decrypted B video after restart');
  assert.deepEqual(bytesOf(aVideo.receiver.out[0]), bytesOf(videoFrame('after-restart-from-b', 9200, 'delta')),
    'existing cipher streams still protect media after ICE restart');

  fa.close();
  fb.close();
  await settle();
  assert.equal(fa.clock.pending, 0);
  assert.equal(fb.clock.pending, 0);
});

test('a slow/silent E2EE peer does not trigger fallback before its first signal', async () => {
  const inbox = makeInbox();
  const f = makeFixture({
    actor: 'm1', sessionId: 'm1', video: true,
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'm1', peers: [PEER_Z], iceServers: [] };
      if (op === 'poll') return { peers: [PEER_Z], signals: inbox.signals.splice(0) };
      return undefined;
    },
  });
  await awaitJoined(f);
  await settle();
  const pc = f.instances[0];
  const videoTx = findTransceiver(pc, 'video');
  assert.equal(f.e2eeState(), 'pending');
  const hello = parseCallE2eeOffer(f.payloads()[0].e2ee);
  assert.ok(hello, 'hello was enqueued immediately');

  // Even well past the hello timeout, a peer that has not sent any signal yet
  // (slow join, throttled WebView polling, load) must not be downgraded: the
  // existing side stays locked and would otherwise desynchronize from a peer
  // that unlocks after receiving this side's early hello.
  await f.clock.advance(GROUP_CALL_E2EE_HELLO_TIMEOUT_MS * 3);
  await settle(30);
  assert.equal(f.e2eeState(), 'pending', 'no fallback before the peer speaks');
  videoTx.sender.push(videoFrame('slow-peer-locked', 2100));
  await settle(30);
  assert.equal(videoTx.sender.out.length, 0, 'media stays locked while waiting for the slow peer');
  await f.clock.advance(1000);
  await settle(20);
  assert.equal(f.e2eeState(), 'pending');

  // Once the delayed peer finally sends its hello, the leg unlocks symmetrically.
  const remote = await createCallE2eeIdentity(globalThis);
  enqueueSignal(inbox, 'z-peer', helloMessage(remote));
  await pollTick(f);
  await waitFor(() => f.e2eeState() === 'active', 'delayed hello still unlocks the slow leg');
  assert.equal(f.e2eeState(), 'active', 'delayed hello still unlocks the slow leg');
  const tile = f.remoteTile(0);
  assert.equal(tile.dataset.e2ee, 'active');
  assert.match(tile.dataset.e2eeSas, /^[0-9A-F]{4}-[0-9A-F]{4}$/);
  assert.equal(tile.children[4].hidden, false);
  assert.equal(tile.children[4].textContent, tile.dataset.e2eeSas);

  // A non-hello first signal from an actual legacy peer starts the bounded grace period.
  const legacyInbox = makeInbox();
  const legacy = makeFixture({
    actor: 'm1', sessionId: 'm1', video: true,
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'm1', peers: [PEER_Z], iceServers: [] };
      if (op === 'poll') return { peers: [PEER_Z], signals: legacyInbox.signals.splice(0) };
      return undefined;
    },
  });
  await awaitJoined(legacy);
  await settle();
  enqueueSignal(legacyInbox, 'z-peer', { muted: false, camera: true, batch: true });
  await pollTick(legacy);
  const firstSignalAt = legacy.clock.time;
  assert.equal(legacy.e2eeState(), 'pending');
  await legacy.clock.advance(GROUP_CALL_E2EE_HELLO_TIMEOUT_MS - 1);
  await settle(20);
  assert.equal(legacy.e2eeState(), 'pending', 'grace period starts at the first legacy signal');
  await legacy.clock.advance(1);
  await settle(20);
  assert.equal(legacy.clock.time, firstSignalAt + GROUP_CALL_E2EE_HELLO_TIMEOUT_MS);
  assert.equal(legacy.e2eeState(), 'transport', 'legacy signal starts fallback exactly at the timeout');

  f.close();
  legacy.close();
  await settle();
  assert.equal(f.clock.pending, 0);
  assert.equal(legacy.clock.pending, 0);
});

test('a lost dedicated hello is recovered from the E2EE offer repeated on the next signal', async () => {
  const inbox = makeInbox();
  const f = makeFixture({
    actor: 'm1', sessionId: 'm1', video: true,
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'm1', peers: [PEER_Z], iceServers: [] };
      if (op === 'poll') return { peers: [PEER_Z], signals: inbox.signals.splice(0) };
      return undefined;
    },
  });
  await awaitJoined(f);
  await settle();
  assert.equal(f.e2eeState(), 'pending');

  // The peer's dedicated hello POST was lost, but its next flags signal repeats
  // the same offer (wirePayload), so the leg must still unlock symmetrically.
  const remote = await createCallE2eeIdentity(globalThis);
  enqueueSignal(inbox, 'z-peer', {
    muted: false, camera: true, batch: true,
    e2ee: buildCallE2eeOffer(remote, { modes: ['web-v1'], required: false }),
  });
  await pollTick(f);
  await waitFor(() => f.e2eeState() === 'active', 'repeated offer unlocks lost hello');
  const tile = f.remoteTile(0);
  assert.equal(tile.dataset.e2ee, 'active');
  assert.match(tile.dataset.e2eeSas, /^[0-9A-F]{4}-[0-9A-F]{4}$/);
  assert.equal(tile.children[4].hidden, false);
  assert.equal(tile.children[4].textContent, tile.dataset.e2eeSas);

  // Outgoing signals keep repeating the same local offer while the leg is active
  // so the peer can recover our hello if ours was the lost one.
  const localOffer = parseCallE2eeOffer(f.payloads()[0].e2ee);
  assert.ok(f.payloads().slice(1).every(p => p.e2ee?.pub === localOffer.pub),
    'active leg signals still repeat the same offer');
  f.close();
  await settle();
  assert.equal(f.clock.pending, 0);
});

test('a legacy peer without a hello keeps media locked until the timeout, then falls back to transport passthrough', async () => {
  const inbox = makeInbox();
  const f = makeFixture({
    actor: 'm1', sessionId: 'm1', video: true,
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'm1', peers: [PEER_Z], iceServers: [] };
      if (op === 'poll') return { peers: [PEER_Z], signals: inbox.signals.splice(0) };
      return undefined;
    },
  });
  await awaitJoined(f);
  await settle();
  const pc = f.instances[0];
  const videoTx = findTransceiver(pc, 'video');
  const audioTx = findTransceiver(pc, 'audio');
  assert.equal(f.e2eeState(), 'pending');

  // Legacy peer negotiates SDP and flags without ever sending an e2ee hello.
  enqueueSignal(inbox, 'z-peer', {
    description: { type: 'answer', sdp: 'v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\nm=video 9 UDP/TLS/RTP/SAVPF 96\r\n' },
    batch: true,
  });
  enqueueSignal(inbox, 'z-peer', { muted: false, camera: true, batch: true });
  await pollTick(f);
  assert.equal(pc.remoteDescription?.type, 'answer', 'legacy answer still applies while E2EE is pending');
  assert.equal(f.e2eeState(), 'pending');
  assert.equal(pc.ontrack !== undefined, true);
  // The legacy grace period starts when the peer first speaks (this poll tick),
  // not at roster/enqueue time.
  const armedAt = f.clock.time;

  videoTx.sender.push(videoFrame('locked-until-timeout', 1200));
  await settle(40);
  assert.equal(videoTx.sender.out.length, 0, 'no plaintext leaves before the timeout');

  // One millisecond before the 5 s deadline media is still locked.
  await f.clock.advance(GROUP_CALL_E2EE_HELLO_TIMEOUT_MS - 1 - (f.clock.time - armedAt));
  await settle(20);
  assert.equal(f.clock.time, armedAt + GROUP_CALL_E2EE_HELLO_TIMEOUT_MS - 1);
  assert.equal(f.e2eeState(), 'pending');
  videoTx.sender.push(videoFrame('still-locked', 1201));
  await settle(30);
  assert.equal(videoTx.sender.out.length, 0, 'locked right up to the timeout');

  // At the deadline the leg falls back to plain DTLS-SRTP transport.
  await f.clock.advance(1);
  await settle(20);
  assert.equal(f.clock.time, armedAt + GROUP_CALL_E2EE_HELLO_TIMEOUT_MS);
  assert.equal(f.e2eeState(), 'transport');
  assert.equal(f.e2eeBadge().hidden, false);
  assert.equal(f.e2eeText(), 'Transport encryption');
  assert.equal(f.remoteTile(0).dataset.e2ee, 'fallback');
  assert.equal(f.remoteTile(0).dataset.e2eeSas, undefined);
  assert.equal(f.remoteTile(0).children[4].hidden, true, 'fallback leg shows no SAS pill');

  const passVideo = videoFrame('legacy-plain-video', 1300);
  videoTx.sender.push(videoFrame('legacy-plain-video', 1300));
  await waitFor(() => videoTx.sender.out.length === 1, 'fallback video passthrough');
  assert.deepEqual(bytesOf(videoTx.sender.out[0]), bytesOf(passVideo), 'fallback passes frames untouched');
  videoTx.sender.out.length = 0;

  audioTx.sender.push(audioFrame('legacy-plain-audio', 490));
  await waitFor(() => audioTx.sender.out.length === 1, 'fallback audio passthrough');
  assert.deepEqual(bytesOf(audioTx.sender.out[0]), bytesOf(audioFrame('legacy-plain-audio', 490)));
  audioTx.sender.out.length = 0;

  // Bound receivers are passthrough too, so legacy plaintext media decodes.
  audioTx.receiver.push(cloneFrame(audioFrame('legacy-from-peer', 491)));
  await waitFor(() => audioTx.receiver.out.length === 1, 'fallback receive passthrough');
  assert.deepEqual(bytesOf(audioTx.receiver.out[0]), bytesOf(audioFrame('legacy-from-peer', 491)));
  audioTx.receiver.out.length = 0;

  // The remote camera arrives on the pre-bound receiver and is shown.
  fireRemoteTrack(pc, videoTx);
  await settle();
  assert.equal(f.remoteTile(0).children[1].classList.contains('gc-visible'), true,
    'remote camera track is accepted on a pre-bound fallback receiver');

  // A late hello after fallback is ignored: the leg never silently switches modes.
  const lateIdentity = await createCallE2eeIdentity(globalThis);
  enqueueSignal(inbox, 'z-peer', helloMessage(lateIdentity));
  await pollTick(f);
  assert.equal(f.e2eeState(), 'transport');
  assert.equal(f.remoteTile(0).dataset.e2ee, 'fallback');
  assert.equal(f.remoteTile(0).dataset.e2eeSas, undefined);
  const afterLate = videoFrame('still-plain-after-late-hello', 1400);
  videoTx.sender.push(videoFrame('still-plain-after-late-hello', 1400));
  await waitFor(() => videoTx.sender.out.length === 1, 'late hello ignored frame');
  assert.deepEqual(bytesOf(videoTx.sender.out[0]), bytesOf(afterLate));
  const localOffer = f.payloads()[0].e2ee;
  const withE2ee = f.payloads().filter(p => p.e2ee);
  assert.ok(withE2ee.length >= 1 && withE2ee.every(p => p.e2ee.pub === localOffer.pub),
    'pre-fallback signals repeat the local offer');
  // Once fallback is chosen, later signals stop advertising E2EE.
  f.mic().onclick();
  await settle(60);
  assert.equal(f.payloads().at(-1).e2ee, undefined, 'fallback signals stop advertising E2EE');

  f.close();
  await settle();
  assert.equal(f.clock.pending, 0);
});

test('invalid or incompatible hellos are ignored until the timeout instead of unlocking or falling back early', async () => {
  const inbox = makeInbox();
  const f = makeFixture({
    actor: 'm1', sessionId: 'm1', video: false,
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'm1', peers: [PEER_Z], iceServers: [] };
      if (op === 'poll') return { peers: [PEER_Z], signals: inbox.signals.splice(0) };
      return undefined;
    },
  });
  await awaitJoined(f);
  await settle();
  const pc = f.instances[0];
  const audioTx = findTransceiver(pc, 'audio');
  const videoTx = findTransceiver(pc, 'video');
  assert.ok(videoTx, 'audio-only offerer pre-adds a recvonly video transceiver');
  assert.equal(f.e2eeState(), 'pending');

  const validIdentity = await createCallE2eeIdentity(globalThis);
  enqueueSignal(inbox, 'z-peer', {
    e2ee: { v: 1, modes: ['android-v1'], pub: validIdentity.pub, required: false },
  });
  await pollTick(f);
  const armedAt = f.clock.time;
  assert.equal(f.e2eeState(), 'pending', 'android-v1-only hello is incompatible with web-v1');
  assert.equal(f.remoteTile(0).dataset.e2eeSas, undefined);
  audioTx.sender.push(audioFrame('still-locked-1', 500));
  await settle(30);
  assert.equal(audioTx.sender.out.length, 0);

  enqueueSignal(inbox, 'z-peer', { e2ee: { v: 1, modes: ['web-v1'], pub: 'not-a-p256-key', required: false } });
  await pollTick(f);
  assert.equal(f.e2eeState(), 'pending', 'malformed hello does not commit the leg');
  audioTx.sender.push(audioFrame('still-locked-2', 501));
  await settle(30);
  assert.equal(audioTx.sender.out.length, 0);
  assert.equal(f.clock.time, armedAt + 1000, 'two poll ticks');

  await f.clock.advance(armedAt + GROUP_CALL_E2EE_HELLO_TIMEOUT_MS - f.clock.time);
  await settle(20);
  assert.equal(f.e2eeState(), 'transport', 'fallback happens only at the hello deadline');
  assert.equal(f.remoteTile(0).dataset.e2ee, 'fallback');

  // Now a valid hello is late and ignored.
  enqueueSignal(inbox, 'z-peer', helloMessage(validIdentity));
  await pollTick(f);
  assert.equal(f.e2eeState(), 'transport');
  assert.equal(f.remoteTile(0).dataset.e2eeSas, undefined);
  audioTx.sender.push(audioFrame('plain-after-timeout', 502));
  await waitFor(() => audioTx.sender.out.length === 1, 'passthrough after timeout');

  f.close();
  await settle();
  assert.equal(f.clock.pending, 0);
});

test('a structurally valid hello whose key fails derivation locks the leg permanently instead of falling back to plaintext', async () => {
  const inbox = makeInbox();
  const f = makeFixture({
    actor: 'm1', sessionId: 'm1', video: true,
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'm1', peers: [PEER_Z], iceServers: [] };
      if (op === 'poll') return { peers: [PEER_Z], signals: inbox.signals.splice(0) };
      return undefined;
    },
  });
  await awaitJoined(f);
  await settle();
  const pc = f.instances[0];
  const videoTx = findTransceiver(pc, 'video');

  // 0x04 || 0x01 * 64: passes structural validation (87 chars, 0x04 prefix)
  // but is not a P-256 point, so ECDH key import rejects.
  const offCurve = new Uint8Array(65);
  offCurve[0] = 0x04;
  offCurve.fill(0x01, 1);
  const offCurvePub = Buffer.from(offCurve).toString('base64url');
  assert.equal(offCurvePub.length, 87);
  const malformedButValidShape = { v: 1, modes: ['web-v1'], pub: offCurvePub, required: false };
  assert.deepEqual(parseCallE2eeOffer(malformedButValidShape), malformedButValidShape);

  enqueueSignal(inbox, 'z-peer', { e2ee: malformedButValidShape });
  await pollTick(f);
  await settle(30);
  assert.equal(f.e2eeState(), 'failed');
  assert.equal(f.e2eeBadge().hidden, false);
  assert.equal(f.e2eeText(), 'Could not encrypt end-to-end');
  assert.equal(f.remoteTile(0).dataset.e2ee, 'failed');
  assert.equal(f.remoteTile(0).dataset.e2eeSas, undefined);
  videoTx.sender.push(videoFrame('dropped-after-derive-failure', 1500));
  await settle(40);
  assert.equal(videoTx.sender.out.length, 0, 'failed leg drops outgoing frames');
  videoTx.receiver.push(cloneFrame(videoFrame('inbound-while-failed', 1501)));
  await settle(40);
  assert.equal(videoTx.receiver.out.length, 0, 'failed leg drops inbound frames');

  // Even well past the hello timeout the committed leg never becomes plaintext.
  await f.clock.advance(GROUP_CALL_E2EE_HELLO_TIMEOUT_MS + 1000 - f.clock.time);
  await settle(20);
  await pollTick(f);
  assert.equal(f.e2eeState(), 'failed');
  assert.equal(f.remoteTile(0).dataset.e2ee, 'failed');
  videoTx.sender.push(videoFrame('still-dropped', 1502));
  await settle(40);
  assert.equal(videoTx.sender.out.length, 0, 'no fallback passthrough after a valid hello failed');

  f.close();
  await settle();
  assert.equal(f.clock.pending, 0);
});

test('a valid remote hello unlocks both directions with the exact peer key schedule and drops tampered frames', async () => {
  const inbox = makeInbox();
  const f = makeFixture({
    actor: 'm1', sessionId: 'm1', video: true,
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'm1', peers: [PEER_Z], iceServers: [] };
      if (op === 'poll') return { peers: [PEER_Z], signals: inbox.signals.splice(0) };
      return undefined;
    },
  });
  await awaitJoined(f);
  await settle();
  const localHello = parseCallE2eeOffer(f.payloads()[0].e2ee);
  assert.ok(localHello);
  const localPub = localHello.pub;
  const pc = f.instances[0];
  const videoTx = findTransceiver(pc, 'video');
  const audioTx = findTransceiver(pc, 'audio');

  // 'm1' < 'z-peer', so this side is role 'a' and the remote is role 'b'.
  const remote = await createCallE2eeIdentity(globalThis);
  const remoteKeys = await deriveRemoteKeys({
    identity: remote, localPub, ourRole: 'a', sessionA: 'm1', sessionB: 'z-peer',
  });
  const scope = groupCallE2eeScope('conv', 'm1', 'z-peer');
  assert.equal(scope, 'group|conv|m1|z-peer');

  enqueueSignal(inbox, 'z-peer', helloMessage(remote));
  await pollTick(f);
  await waitFor(() => f.e2eeState() === 'active', 'leg unlocks after hello');
  assert.equal(f.e2eeState(), 'active');
  assert.equal(f.e2eeText(), 'End-to-end encrypted');
  assert.equal(f.remoteTile(0).dataset.e2ee, 'active');
  assert.equal(f.remoteTile(0).dataset.e2eeSas, remoteKeys.sas, 'SAS matches the independent key schedule');
  assert.match(remoteKeys.sas, /^[0-9A-F]{4}-[0-9A-F]{4}$/);

  // Outgoing frames are encrypted under the peer's receive key.
  const remoteVideoDecrypt = createWebCallFrameCipher(remoteKeys, 'video');
  const plainVideo = videoFrame('sealed-video-body', 2000);
  videoTx.sender.push(videoFrame('sealed-video-body', 2000));
  await waitFor(() => videoTx.sender.out.length === 1, 'encrypted video frame');
  const wireVideo = videoTx.sender.out[0];
  videoTx.sender.out.length = 0;
  const opened = await remoteVideoDecrypt.decrypt(wireVideo.data, {
    timestamp: 2000, frameType: 'key', mimeType: 'video/VP8',
  });
  assert.deepEqual(new Uint8Array(opened), bytesOf(plainVideo));

  const remoteAudioDecrypt = createWebCallFrameCipher(remoteKeys, 'audio');
  audioTx.sender.push(audioFrame('sealed-audio-body', 600));
  await waitFor(() => audioTx.sender.out.length === 1, 'encrypted audio frame');
  const wireAudio = audioTx.sender.out[0];
  audioTx.sender.out.length = 0;
  const openedAudio = await remoteAudioDecrypt.decrypt(wireAudio.data, {
    timestamp: 600, frameType: undefined, mimeType: 'audio/opus',
  });
  assert.deepEqual(new Uint8Array(openedAudio), bytesOf(audioFrame('sealed-audio-body', 600)));

  // Incoming frames encrypted by the peer decrypt through our receiver transform.
  const remoteVideoSend = createWebCallFrameCipher(remoteKeys, 'video');
  const inboundPlain = videoFrame('inbound-secret-video', 7000);
  const inboundWire = await remoteVideoSend.encrypt(inboundPlain.data, {
    timestamp: 7000, frameType: 'key', mimeType: 'video/VP8',
  });
  videoTx.receiver.push({
    data: inboundWire, timestamp: 7000, type: 'key', getMetadata: () => ({ mimeType: 'video/VP8' }),
  });
  await waitFor(() => videoTx.receiver.out.length === 1, 'decrypted inbound video');
  assert.deepEqual(bytesOf(videoTx.receiver.out[0]), bytesOf(inboundPlain));
  videoTx.receiver.out.length = 0;

  // Tampering or wrong AAD drops the frame and never emits plaintext; the
  // pipeline keeps working for the next valid frame.
  const tampered = new Uint8Array(inboundWire.slice(0));
  tampered[tampered.length - 1] ^= 0xff;
  videoTx.receiver.push({
    data: tampered.buffer, timestamp: 7000, type: 'key', getMetadata: () => ({ mimeType: 'video/VP8' }),
  });
  await settle(40);
  assert.equal(videoTx.receiver.out.length, 0, 'tampered frame is dropped');
  const inboundWire2 = await remoteVideoSend.encrypt(inboundPlain.data, {
    timestamp: 7001, frameType: 'key', mimeType: 'video/VP8',
  });
  videoTx.receiver.push({
    data: inboundWire2, timestamp: 7001, type: 'key', getMetadata: () => ({ mimeType: 'video/VP8' }),
  });
  await waitFor(() => videoTx.receiver.out.length === 1, 'decrypted after tamper');

  // Duplicate and late hellos cannot renegotiate or downgrade an active leg.
  enqueueSignal(inbox, 'z-peer', helloMessage(await createCallE2eeIdentity(globalThis)));
  await f.clock.advance(GROUP_CALL_E2EE_HELLO_TIMEOUT_MS + 1000 - f.clock.time);
  await settle(25);
  assert.equal(f.e2eeState(), 'active');
  assert.equal(f.remoteTile(0).dataset.e2eeSas, remoteKeys.sas);
  videoTx.sender.push(videoFrame('still-encrypted-after-timeout', 2100));
  await waitFor(() => videoTx.sender.out.length === 1, 'still encrypted');
  const stillWire = videoTx.sender.out[0];
  const stillOpen = await remoteVideoDecrypt.decrypt(stillWire.data, {
    timestamp: 2100, frameType: 'key', mimeType: 'video/VP8',
  });
  assert.deepEqual(new Uint8Array(stillOpen), bytesOf(videoFrame('still-encrypted-after-timeout', 2100)));

  f.close();
  await settle();
  assert.equal(f.clock.pending, 0);
});

test('an audio-only answerer pre-binds a video receiver for a remote video offer and decrypts it after unlock', async () => {
  const inbox = makeInbox();
  const peerVideo = { sessionId: 'aaa', displayName: 'Ana', video: true };
  const f = makeFixture({
    actor: 'zzz', sessionId: 'zzz', video: true,
    getMedia: ({ audio, constraints }) => {
      if (constraints?.video) throw { name: 'NotReadableError' };
      return makeStream([audio]);
    },
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'zzz', peers: [peerVideo], iceServers: [] };
      if (op === 'poll') return { peers: [peerVideo], signals: inbox.signals.splice(0) };
      return undefined;
    },
  });
  await awaitJoined(f);
  await settle();
  const pc = f.instances[0];
  assert.equal(pc.transceivers.length, 1, 'answerer only announced its own audio transceiver');
  assert.equal(findTransceiver(pc, 'audio') !== undefined, true);
  assert.equal(findTransceiver(pc, 'video'), undefined);
  assert.equal(f.remoteTile(0).children[1].classList.contains('gc-visible'), false);

  const localHello = parseCallE2eeOffer(f.payloads()[0].e2ee);
  const localPub = localHello.pub;
  const remote = await createCallE2eeIdentity(globalThis);
  // 'zzz' > 'aaa': this side is role 'b'.
  const remoteKeys = await deriveRemoteKeys({
    identity: remote, localPub, ourRole: 'b', sessionA: 'zzz', sessionB: 'aaa',
  });

  // Hello arrives first, unlocking the leg before the video m-line is seen.
  enqueueSignal(inbox, 'aaa', helloMessage(remote));
  await pollTick(f);
  await waitFor(() => f.e2eeState() === 'active', 'audio-only answerer unlocks after hello');
  assert.equal(f.e2eeState(), 'active');
  assert.equal(f.remoteTile(0).dataset.e2eeSas, remoteKeys.sas);

  // The remote video offer now announces a video m-line this side never added.
  enqueueSignal(inbox, 'aaa', {
    description: {
      type: 'offer',
      sdp: 'v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\nm=video 9 UDP/TLS/RTP/SAVPF 96\r\n',
    },
    offerSeq: 1,
    batch: true,
  });
  enqueueSignal(inbox, 'aaa', { muted: false, camera: true, batch: true });
  await pollTick(f);

  const videoTx = findTransceiver(pc, 'video');
  assert.ok(videoTx, 'a recvonly video transceiver was added for the remote video m-line');
  assert.equal(pc.transceivers.length, 2, 'no extra video transceiver was auto-created during SRD');
  assert.equal(videoTx.origin, 'addTrack', 'transceiver came from addTrack so Chrome matches the remote m-line');
  assert.equal(videoTx.direction, 'recvonly');
  assert.equal(videoTx.sender.track, null, 'throwaway dummy track was removed from the sender');
  assert.equal(f.dummyTracks.length, 1, 'one throwaway canvas track was used');
  assert.equal(f.dummyTracks[0].kind, 'video');
  assert.equal(f.dummyTracks[0].stopped, true, 'throwaway canvas track was stopped');
  const addAt = pc.log.lastIndexOf('addTrack-video');
  const removeAt = pc.log.indexOf('removeTrack-video');
  const srdAt = pc.log.indexOf('setRemoteDescription-offer');
  const answerAt = pc.log.indexOf('createAnswer');
  const prefsAt = pc.log.lastIndexOf('codecPrefs-video');
  assert.ok(addAt >= 0 && removeAt > addAt && removeAt < srdAt, 'recvonly video transceiver settled before SRD');
  assert.ok(prefsAt > removeAt && prefsAt < answerAt, 'VP8 preference applied before the answer');
  assert.equal(pc.log.includes('autoTransceiver-video'), false, 'no receiver created lazily during SRD');
  assert.equal(videoTx.receiver.streamsUsed, 1, 'video receiver transform bound before SRD');
  assert.equal(videoTx.receiver.tooLate, true, 'receiver binding happened before SRD applied');
  assert.deepEqual(videoTx.codecPreferences.map(c => c.mimeType), ['video/VP8', 'video/rtx']);
  const answer = f.payloads().find(p => p.description?.type === 'answer');
  assert.ok(answer?.description.sdp.includes('m=video'), 'answer keeps the video m-line');

  // The receiver cipher was created after unlock and must use the keys at once.
  const remoteVideoSend = createWebCallFrameCipher(remoteKeys, 'video');
  const plain = videoFrame('video-from-offerer', 3100);
  const wire = await remoteVideoSend.encrypt(plain.data, {
    timestamp: 3100, frameType: 'key', mimeType: 'video/VP8',
  });
  videoTx.receiver.push({
    data: wire, timestamp: 3100, type: 'key', getMetadata: () => ({ mimeType: 'video/VP8' }),
  });
  await waitFor(() => videoTx.receiver.out.length === 1, 'decrypted video on late-bound receiver');
  assert.deepEqual(bytesOf(videoTx.receiver.out[0]), bytesOf(plain));

  fireRemoteTrack(pc, videoTx);
  await settle();
  const tile = f.remoteTile(0);
  const stream = tile.children[1].srcObject;
  assert.equal(stream.getVideoTracks().length, 1, 'remote camera track joins the tile stream');
  assert.equal(tile.children[1].classList.contains('gc-visible'), true, 'remote camera becomes visible');
  assert.equal(f.e2eeState(), 'active');

  f.close();
  await settle();
  assert.equal(f.clock.pending, 0);
});

test('an unbound receiver track is dropped closed while pre-bound audio keeps flowing', async () => {
  const inbox = makeInbox();
  const f = makeFixture({
    actor: 'm1', sessionId: 'm1', video: true,
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'm1', peers: [PEER_Z], iceServers: [] };
      if (op === 'poll') return { peers: [PEER_Z], signals: inbox.signals.splice(0) };
      return undefined;
    },
  });
  await awaitJoined(f);
  await settle();
  const pc = f.instances[0];
  const remote = await createCallE2eeIdentity(globalThis);
  enqueueSignal(inbox, 'z-peer', helloMessage(remote));
  await pollTick(f);
  await waitFor(() => f.e2eeState() === 'active', 'leg unlocks before camera track');
  assert.equal(f.e2eeState(), 'active');
  const tile = f.remoteTile(0);
  // Keep the remote camera flag on through the normal flags path.
  enqueueSignal(inbox, 'z-peer', { muted: false, camera: true, batch: true });
  await pollTick(f);

  // A receiver that was not pre-bound (e.g. created during SRD) must not leak
  // plaintext into the tile, even though the transceiver is sending media.
  const rogue = pc.addTransceiver('video', { direction: 'recvonly' });
  rogue.receiver.tooLate = true; // as if Chrome created it while applying the offer
  fireRemoteTrack(pc, rogue, 'sendrecv');
  await settle();
  assert.equal(tile.children[1].srcObject, undefined, 'unbound video receiver never reaches the tile');
  assert.equal(tile.children[1].classList.contains('gc-visible'), false);

  fireRemoteTrack(pc, findTransceiver(pc, 'audio'), 'sendrecv');
  await settle();
  const stream = tile.children[1].srcObject;
  assert.ok(stream, 'pre-bound audio initializes the tile stream');
  assert.equal(stream.getAudioTracks().length, 1, 'pre-bound audio still attaches');
  assert.equal(stream.getVideoTracks().length, 0, 'unbound video stays excluded');
  assert.equal(f.e2eeState(), 'active');

  f.close();
  await settle();
  assert.equal(f.clock.pending, 0);
});

test('rejoin replaces the session identity, removes old peer ciphers and timers, and re-establishes E2EE on the new session', async () => {
  const inbox = makeInbox();
  let joinCount = 0;
  let failPollOnce = false;
  const f = makeFixture({
    actor: 'm1', sessionId: 's1', video: true,
    handler: ({ op }) => {
      if (op === 'join') {
        joinCount += 1;
        return { sessionId: joinCount === 1 ? 's1' : 's2', peers: [PEER_Z], iceServers: [] };
      }
      if (op === 'active') return { active: true, participants: 2, video: true };
      if (op === 'signal') return null;
      if (op === 'poll') {
        if (failPollOnce) {
          failPollOnce = false;
          throw { status: 404 };
        }
        return { peers: [PEER_Z], signals: inbox.signals.splice(0) };
      }
      return undefined;
    },
  });
  await awaitJoined(f);
  await settle();

  const hello1 = parseCallE2eeOffer(f.payloads()[0].e2ee);
  assert.ok(hello1);
  const oldTile = f.remoteTile(0);
  const remote1 = await createCallE2eeIdentity(globalThis);
  const keys1 = await deriveRemoteKeys({
    identity: remote1, localPub: hello1.pub, ourRole: 'a', sessionA: 's1', sessionB: 'z-peer',
  });
  enqueueSignal(inbox, 'z-peer', helloMessage(remote1));
  await pollTick(f);
  await waitFor(() => f.e2eeState() === 'active', 'initial leg unlocks before rejoin');
  assert.equal(f.e2eeState(), 'active');
  assert.equal(oldTile.dataset.e2eeSas, keys1.sas);
  const pc1 = f.instances[0];

  // Lose the lease (404) → recovery join returns a new sessionId.
  failPollOnce = true;
  await f.clock.advance(1000);
  await settle(60);
  assert.equal(joinCount, 2, 'recovery joined again');
  assert.equal(f.requests.filter(r => r.op === 'active').length, 1);
  assert.equal(pc1.closed, true, 'old peer connection was torn down');
  assert.equal(oldTile.removed, true, 'old peer tile was removed');

  const payloads = f.payloads();
  const fresh = payloads.filter(p => p.e2ee && p.e2ee.pub !== hello1.pub);
  assert.ok(fresh.length >= 2, 'fresh offer was queued for the recovered session');
  assert.deepEqual(Object.keys(fresh[0]), ['e2ee'], 'the fresh dedicated hello is first');
  const hello2 = parseCallE2eeOffer(fresh[0].e2ee);
  assert.ok(hello2);
  assert.notEqual(hello2.pub, hello1.pub, 'recovery generated a fresh ephemeral identity');
  assert.ok(fresh.every(p => p.e2ee.pub === hello2.pub),
    'later recovered-session signals repeat only the fresh offer');
  assert.equal(f.e2eeState(), 'pending', 'new peer leg starts locked again');
  assert.equal(f.remoteTiles().length, 1);
  const newTile = f.remoteTile(0);
  assert.notEqual(newTile, oldTile);
  assert.equal(newTile.dataset.e2ee, 'pending');
  const pc2 = f.instances.at(-1);
  assert.notEqual(pc2, pc1);

  // New session keys must be scoped to the new session id.
  const remote2 = await createCallE2eeIdentity(globalThis);
  const keys2 = await deriveRemoteKeys({
    identity: remote2, localPub: hello2.pub, ourRole: 'a', sessionA: 's2', sessionB: 'z-peer',
  });
  enqueueSignal(inbox, 'z-peer', helloMessage(remote2));
  await pollTick(f);
  await waitFor(() => f.e2eeState() === 'active', 'recovered leg unlocks after hello');
  assert.equal(f.e2eeState(), 'active');
  assert.equal(newTile.dataset.e2ee, 'active');
  assert.equal(newTile.dataset.e2eeSas, keys2.sas, 'SAS derives from the new session scope');
  assert.notEqual(keys2.sas, keys1.sas, 'recovered leg uses fresh keys');

  const videoTx = findTransceiver(pc2, 'video');
  videoTx.sender.push(videoFrame('post-recovery-secret', 4200));
  await waitFor(() => videoTx.sender.out.length === 1, 'encrypted frame after recovery');
  const decrypt = createWebCallFrameCipher(keys2, 'video');
  const opened = await decrypt.decrypt(videoTx.sender.out[0].data, {
    timestamp: 4200, frameType: 'key', mimeType: 'video/VP8',
  });
  assert.deepEqual(new Uint8Array(opened), bytesOf(videoFrame('post-recovery-secret', 4200)));

  f.close();
  await settle();
  assert.equal(f.clock.pending, 0);
});

test('roster removal and close cancel pending hello timers without leaking fallback work', async () => {
  const inbox = makeInbox();
  const PEER_Y = { sessionId: 'y-peer', displayName: 'Yan', video: false };
  let members = [PEER_Z, PEER_Y];
  const f = makeFixture({
    actor: 'm1', sessionId: 'm1', video: false,
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'm1', peers: members, iceServers: [] };
      if (op === 'poll') return { peers: members, signals: inbox.signals.splice(0) };
      return undefined;
    },
  });
  await awaitJoined(f);
  await settle();
  assert.equal(f.remoteTiles().length, 2);
  assert.equal(f.e2eeState(), 'pending');
  // Silent peers do not arm fallback timers: only lease watchdog + poll timer.
  assert.equal(f.clock.pending, 2);
  enqueueSignal(inbox, 'z-peer', { muted: false, camera: false, batch: true });
  enqueueSignal(inbox, 'y-peer', { muted: false, camera: false, batch: true });
  await pollTick(f);
  // Two hello timers + lease watchdog + one poll timer.
  assert.equal(f.clock.pending, 4);

  // Peer Y leaves before any hello arrives: its hello timer must be cancelled.
  members = [PEER_Z];
  await f.clock.advance(1000);
  await settle(20);
  assert.equal(f.remoteTiles().length, 1, 'departed peer tile removed');
  assert.equal(f.e2eeState(), 'pending', 'remaining peer still negotiates');
  // One hello timer + lease watchdog + one poll timer.
  assert.equal(f.clock.pending, 3, 'removed peer hello timer was cancelled');

  f.close();
  await settle();
  assert.equal(f.clock.pending, 0, 'close cancels every remaining timer');
  // Advancing after close must not resurrect fallback or UI transitions.
  await f.clock.advance(10000);
  await settle();
  assert.equal(f.e2eeState(), 'none');
  assert.equal(f.e2eeBadge().hidden, true);
  assert.equal(f.clock.pending, 0);
});

test('camera recovery keeps the encrypted sender transform on replaceTrack', async () => {
  const inbox = makeInbox();
  const freshVideo = makeTrack('video');
  const freshStream = makeStream([freshVideo]);
  const f = makeFixture({
    actor: 'm1', sessionId: 'm1', video: true,
    getMedia: ({ stream, constraints }) => {
      // Camera retry asks for video only; the initial join asks for audio+video.
      if (constraints?.video && !constraints?.audio) return freshStream;
      return stream;
    },
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'm1', peers: [PEER_Z], iceServers: [] };
      if (op === 'poll') return { peers: [PEER_Z], signals: inbox.signals.splice(0) };
      return undefined;
    },
  });
  await awaitJoined(f);
  await settle();
  const localHello = parseCallE2eeOffer(f.payloads()[0].e2ee);
  const pc = f.instances[0];
  const videoTx = findTransceiver(pc, 'video');
  const sender = videoTx.sender;
  const remote = await createCallE2eeIdentity(globalThis);
  const remoteKeys = await deriveRemoteKeys({
    identity: remote, localPub: localHello.pub, ourRole: 'a', sessionA: 'm1', sessionB: 'z-peer',
  });
  enqueueSignal(inbox, 'z-peer', helloMessage(remote));
  await pollTick(f);
  await waitFor(() => f.e2eeState() === 'active', 'camera recovery leg unlocks after hello');
  assert.equal(f.e2eeState(), 'active');
  assert.equal(videoTx.receiver.streamsUsed, 1);
  assert.equal(sender.streamsUsed, 1);

  // The camera ends; an explicit retry replaces the track on the same sender.
  f.cameraTrack.readyState = 'ended';
  f.cameraTrack.emit('ended');
  await settle();
  await f.camera().onclick();
  await settle();
  assert.equal(freshVideo.readyState, 'live');
  assert.deepEqual(sender.replaceCalls, [freshVideo], 'existing sender received the fresh track');
  assert.equal(sender.track, freshVideo);
  assert.equal(sender.streamsUsed, 1, 'sender transform was not rebuilt');
  assert.equal(pc.log.filter(e => e === 'addTrack-video').length, 1, 'no new video track was added to the PC');

  sender.push(videoFrame('after-camera-recovery', 5200));
  await waitFor(() => sender.out.length === 1, 'encrypted frame after camera recovery');
  const decrypt = createWebCallFrameCipher(remoteKeys, 'video');
  const opened = await decrypt.decrypt(sender.out[0].data, {
    timestamp: 5200, frameType: 'key', mimeType: 'video/VP8',
  });
  assert.deepEqual(new Uint8Array(opened), bytesOf(videoFrame('after-camera-recovery', 5200)));
  assert.equal(f.e2eeState(), 'active');
  assert.equal(f.remoteTile(0).dataset.e2eeSas, remoteKeys.sas);

  f.close();
  await settle();
  assert.equal(f.clock.pending, 0);
});

test('a runtime without encoded stream support stays legacy transport-only and never claims E2EE', async () => {
  const f = makeFixture({
    actor: 'old', sessionId: 'old', video: false, e2ee: false,
    handler: ({ op }) => {
      if (op === 'join') return { sessionId: 'old', peers: [{ sessionId: 'z-peer', displayName: 'Zed', video: true }], iceServers: [] };
      if (op === 'poll') return { peers: [{ sessionId: 'z-peer', displayName: 'Zed', video: true }], signals: [] };
      return undefined;
    },
  });
  await awaitJoined(f);
  await settle();
  assert.equal(f.payloads().some(p => p.e2ee), false, 'no E2EE hello is sent without encoded-stream support');
  const pc = f.instances[0];
  assert.equal(pc.log.includes('createOffer'), true, 'call still negotiates normally');
  assert.equal(pc.log.some(e => e.startsWith('codecPrefs')), false, 'legacy calls keep full codec set');
  assert.equal(pc.transceivers.every(t => t.sender.streamsUsed === 0 && t.receiver.streamsUsed === 0), true);
  assert.equal(f.e2eeState(), 'transport');
  assert.equal(f.e2eeText(), 'Transport encryption');
  assert.equal(f.remoteTile(0).dataset.e2ee, 'off');
  assert.equal(f.clock.pending, 2, 'legacy call creates no hello timeout (lease + poll only)');

  f.close();
  await settle();
  assert.equal(f.clock.pending, 0);
});
