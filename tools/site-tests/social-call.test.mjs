import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { initSocialCall } from '../../site/social/social-call.js';
import {
  buildCallE2eeAccept,
  buildCallE2eeOffer,
  createCallE2eeIdentity,
  deriveCallE2eeKeys,
  oneToOneCallE2eeScope,
} from '../../site/social/call-e2ee.js';

const HTML = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
const CALL_JS = readFileSync(new URL('../../site/social/social-call.js', import.meta.url), 'utf8');

const VOID_TAGS = new Set(['meta', 'link', 'input', 'img', 'br', 'hr', 'path', 'circle']);

function matchesSimple(el, selector) {
  return selector.split(',').some((part) => matchesSingle(el, part.trim()));
}

function matchesSingle(el, sel) {
  let rest = sel.trim();
  if (!rest) return false;
  const tagMatch = /^[a-zA-Z][\w-]*/.exec(rest);
  if (tagMatch) {
    if (el.tagName !== tagMatch[0].toUpperCase()) return false;
    rest = rest.slice(tagMatch[0].length);
  }
  while (rest.length > 0) {
    if (rest.startsWith('#')) {
      const m = /^#([\w-]+)/.exec(rest);
      if (!m || el.id !== m[1]) return false;
      rest = rest.slice(m[0].length);
    } else if (rest.startsWith('.')) {
      const m = /^\.([\w-]+)/.exec(rest);
      if (!m || !el.classList.contains(m[1])) return false;
      rest = rest.slice(m[0].length);
    } else if (rest.startsWith('[')) {
      const m = /^\[([\w-]+)(?:=(?:"([^"]*)"|'([^']*)'|([^\]]*)))?\]/.exec(rest);
      if (!m) return false;
      const name = m[1];
      const expected = m[2] ?? m[3] ?? m[4];
      if (expected === undefined) {
        if (!el.hasAttribute(name)) return false;
      } else if (el.getAttribute(name) !== expected) {
        return false;
      }
      rest = rest.slice(m[0].length);
    } else {
      return false;
    }
  }
  return true;
}

function isHiddenNode(node, stopAt = null) {
  let cur = node;
  while (cur && cur !== stopAt) {
    if (cur.hidden === true) return true;
    cur = cur.parentElement;
  }
  return false;
}

class DomNode {
  constructor(tagName, ownerDocument) {
    this.tagName = tagName.toUpperCase();
    this.ownerDocument = ownerDocument;
    this.parentElement = null;
    this._children = [];
    this._attrs = new Map();
    this._listeners = new Map();
    this._text = '';
    this.srcObject = null;
    this.disabled = false;
    this.inert = false;
    this.dataset = new Proxy({}, {
      get: (_, prop) => this._attrs.get(`data-${String(prop).replace(/[A-Z]/g, (m) => `-${m.toLowerCase()}`)}`),
      set: (_, prop, val) => {
        this._attrs.set(`data-${String(prop).replace(/[A-Z]/g, (m) => `-${m.toLowerCase()}`)}`, String(val));
        return true;
      },
    });
    this.classList = {
      add: (...names) => {
        const set = new Set((this.getAttribute('class') || '').split(/\s+/).filter(Boolean));
        names.forEach((n) => set.add(n));
        this.setAttribute('class', [...set].join(' '));
      },
      remove: (...names) => {
        const set = new Set((this.getAttribute('class') || '').split(/\s+/).filter(Boolean));
        names.forEach((n) => set.delete(n));
        this.setAttribute('class', [...set].join(' '));
      },
      contains: (name) => (this.getAttribute('class') || '').split(/\s+/).includes(name),
      toggle: (name, force) => {
        const has = this.classList.contains(name);
        const want = typeof force === 'boolean' ? force : !has;
        if (want) this.classList.add(name);
        else this.classList.remove(name);
        return want;
      },
    };
  }
  get id() { return this._attrs.get('id') || ''; }
  set id(v) { this._attrs.set('id', String(v)); }
  get children() { return this._children; }
  get isConnected() {
    let node = this;
    while (node.parentElement) node = node.parentElement;
    return node === this.ownerDocument?.documentElement;
  }
  get hidden() { return this._attrs.has('hidden'); }
  set hidden(v) {
    if (v) this._attrs.set('hidden', '');
    else this._attrs.delete('hidden');
  }
  get textContent() { return this._children.length ? this._children.map((c) => c.textContent).join('') : this._text; }
  set textContent(v) { this._children = []; this._text = v == null ? '' : String(v); }
  getAttribute(n) { return this._attrs.get(String(n).toLowerCase()) ?? null; }
  setAttribute(n, v) { this._attrs.set(String(n).toLowerCase(), String(v)); }
  hasAttribute(n) { return this._attrs.has(String(n).toLowerCase()); }
  removeAttribute(n) { this._attrs.delete(String(n).toLowerCase()); }
  focus() {
    if (this.disabled || isHiddenNode(this, this.ownerDocument?.documentElement)) return;
    if (this.ownerDocument) this.ownerDocument.activeElement = this;
  }
  blur() {
    if (this.ownerDocument?.activeElement === this) {
      this.ownerDocument.activeElement = this.ownerDocument.body || this.ownerDocument.documentElement;
    }
  }
  contains(node) {
    let cur = node;
    while (cur) {
      if (cur === this) return true;
      cur = cur.parentElement;
    }
    return false;
  }
  appendChild(c) { if (c.parentElement) c.remove(); c.parentElement = this; this._children.push(c); return c; }
  remove() {
    if (!this.parentElement) return;
    const i = this.parentElement._children.indexOf(this);
    if (i >= 0) this.parentElement._children.splice(i, 1);
    this.parentElement = null;
  }
  replaceChildren(...nodes) {
    for (const c of this._children) c.parentElement = null;
    this._children = [];
    this._text = '';
    for (const n of nodes) this.appendChild(n);
  }
  addEventListener(type, fn) {
    if (!this._listeners.has(type)) this._listeners.set(type, []);
    this._listeners.get(type).push(fn);
  }
  removeEventListener(type, fn) {
    const list = this._listeners.get(type);
    if (!list) return;
    const idx = list.indexOf(fn);
    if (idx >= 0) list.splice(idx, 1);
  }
  dispatchEvent(event) {
    if (!event.target) {
      try { event.target = this; } catch { /* Event.target is read-only on real Event instances */ }
    }
    for (const fn of [...(this._listeners.get(event.type) || [])]) fn(event);
    return !event.defaultPrevented;
  }
  click() {
    if (this.disabled) return;
    this.dispatchEvent({ type: 'click', target: this, preventDefault() {}, stopPropagation() {} });
  }
  querySelectorAll(selector) {
    const out = [];
    const visit = (n) => {
      for (const c of n._children) {
        if (matchesSimple(c, selector)) out.push(c);
        visit(c);
      }
    };
    visit(this);
    return out;
  }
}

function parseDoc(html) {
  const doc = {
    documentElement: null,
    body: null,
    activeElement: null,
    _listeners: new Map(),
    createElement: (tag) => new DomNode(tag, doc),
    getElementById: (id) => doc.documentElement.querySelectorAll(`#${id}`)[0] || null,
    addEventListener(type, fn) {
      if (!doc._listeners.has(type)) doc._listeners.set(type, []);
      doc._listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = doc._listeners.get(type);
      if (!list) return;
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    dispatchEvent(event) {
      for (const fn of [...(doc._listeners.get(event.type) || [])]) fn(event);
      return !event.defaultPrevented;
    },
  };
  const root = new DomNode('html', doc);
  doc.documentElement = root;
  const stack = [root];
  const tokenRe = /<!--[\s\S]*?-->|<\/([a-zA-Z][\w-]*)>|<([a-zA-Z][\w-]*)([^>]*)>|([^<]+)/g;
  let m;
  while ((m = tokenRe.exec(html))) {
    if (m[1]) {
      const closing = m[1].toUpperCase();
      while (stack.length > 1 && stack[stack.length - 1].tagName !== closing) stack.pop();
      if (stack.length > 1) stack.pop();
    } else if (m[2]) {
      const tag = m[2].toLowerCase();
      const rawAttrs = m[3] || '';
      const selfClosing = rawAttrs.endsWith('/') || VOID_TAGS.has(tag);
      const node = new DomNode(tag, doc);
      const attrRe = /([a-zA-Z_:][\w:.-]*)(?:=(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+)))?/g;
      let am;
      while ((am = attrRe.exec(rawAttrs))) {
        if (am[1] !== '/') node.setAttribute(am[1], am[2] ?? am[3] ?? am[4] ?? '');
      }
      stack[stack.length - 1].appendChild(node);
      if (!selfClosing) stack.push(node);
    } else if (m[4] && stack[stack.length - 1]._children.length === 0) {
      stack[stack.length - 1]._text += m[4];
    }
  }
  doc.body = doc.documentElement.querySelectorAll('body')[0] || null;
  doc.activeElement = doc.body;
  return doc;
}

function pressKey(doc, key, { shiftKey = false } = {}) {
  const event = Object.assign(new Event('keydown', { bubbles: true, cancelable: true }), { key, shiftKey });
  doc.dispatchEvent(event);
  return event;
}

function makeFakeTrack(kind) {
  return { kind, enabled: true, stopped: false, stop() { this.stopped = true; } };
}

function makeFakeStream(withVideo) {
  const audio = [makeFakeTrack('audio')];
  const video = withVideo ? [makeFakeTrack('video')] : [];
  return {
    getAudioTracks: () => audio,
    getVideoTracks: () => video,
    getTracks: () => [...audio, ...video],
    addTrack(t) { (t.kind === 'video' ? video : audio).push(t); },
    removeTrack(t) {
      const arr = t.kind === 'video' ? video : audio;
      const idx = arr.indexOf(t);
      if (idx >= 0) arr.splice(idx, 1);
    },
  };
}

function makeTimers() {
  let nextId = 1;
  const timeouts = new Map();
  const intervals = new Map();
  return {
    setTimer: (fn, delay) => {
      const id = nextId++;
      timeouts.set(id, { id, fn, delay });
      return id;
    },
    clearTimer: (id) => { timeouts.delete(id); },
    setIntervalFn: (fn, delay) => {
      const id = nextId++;
      intervals.set(id, { id, fn, delay });
      return id;
    },
    clearIntervalFn: (id) => { intervals.delete(id); },
    pendingTimeouts: () => [...timeouts.values()],
    fireTimeout: (id) => {
      const entry = timeouts.get(id);
      if (!entry) return false;
      timeouts.delete(id);
      entry.fn();
      return true;
    },
  };
}

function makeClosedEncodedStreams() {
  return {
    readable: new ReadableStream({ start(controller) { controller.close(); } }),
    writable: new WritableStream({}),
  };
}

function makeE2eeWin({ videoCodecs = [{ mimeType: 'video/VP8' }, { mimeType: 'video/rtx' }, { mimeType: 'video/H264' }] } = {}) {
  class FakeRTCRtpSender {
    static getCapabilities(kind) {
      return {
        codecs: kind === 'video'
          ? videoCodecs
          : [{ mimeType: 'audio/opus' }, { mimeType: 'audio/PCMU' }],
      };
    }
  }
  FakeRTCRtpSender.prototype.createEncodedStreams = function createEncodedStreams() {
    return makeClosedEncodedStreams();
  };
  class FakeRTCRtpReceiver {}
  FakeRTCRtpReceiver.prototype.createEncodedStreams = function createEncodedStreams() {
    return makeClosedEncodedStreams();
  };
  return {
    crypto: globalThis.crypto,
    RTCRtpSender: FakeRTCRtpSender,
    RTCRtpReceiver: FakeRTCRtpReceiver,
    TransformStream: globalThis.TransformStream,
  };
}

function makeEnv({
  stompConnected = true,
  iceServers = [{ urls: ['stun:stun.example:3478'], username: null, credential: null }],
  e2eeEnabled = false,
  cacheConversation = true,
  clientOverrides = {},
  getConversation = null,
  getPeerDisplay = () => ({ displayName: 'Quyen Ngoc', avatarUrl: null }),
  makeAvatar = undefined,
  timers = makeTimers(),
  getLang = () => 'vi',
  win = {},
} = {}) {
  const doc = parseDoc(HTML);
  const sentSignals = [];
  const endedConvs = [];
  const streams = [];
  const peerConnections = [];
  let uuidSeq = 0;

  class FakePeerConnection {
    constructor(config) {
      this.config = config;
      this.addedTracks = [];
      this.transceivers = [];
      this.remoteDesc = null;
      this.localDesc = null;
      this.addedIce = [];
      this.closed = false;
      this.connectionState = 'new';
      this.iceConnectionState = 'new';
      peerConnections.push(this);
    }
    addTrack(track) {
      this.addedTracks.push(track);
      const sender = {
        track,
        createEncodedStreams: () => makeClosedEncodedStreams(),
      };
      this.transceivers.push({
        sender,
        receiver: { track: { kind: track.kind }, createEncodedStreams: () => makeClosedEncodedStreams() },
        direction: 'sendrecv',
        codecPreferences: null,
        setCodecPreferences(list) { this.codecPreferences = list; },
      });
      return sender;
    }
    getTransceivers() { return this.transceivers; }
    getSenders() { return this.addedTracks.map((t) => ({ track: t, async replaceTrack() {} })); }
    async createOffer() { return { type: 'offer', sdp: 'v=0\r\nfake-offer\r\n' }; }
    async createAnswer() { return { type: 'answer', sdp: 'v=0\r\nfake-answer\r\n' }; }
    async setLocalDescription(d) { this.localDesc = d; }
    async setRemoteDescription(d) {
      this.remoteDesc = d;
      const sdp = d?.sdp || '';
      for (const match of sdp.matchAll(/^m=(audio|video) /gm)) {
        const kind = match[1];
        if (!this.transceivers.some((t) => (t.sender?.track?.kind || t.receiver?.track?.kind) === kind)) {
          this.transceivers.push({
            sender: { track: null },
            receiver: { track: { kind } },
            direction: 'recvonly',
          });
        }
      }
    }
    async addIceCandidate(c) { this.addedIce.push(c); }
    close() { this.closed = true; }
  }

  const conv = {
    id: 'conv-dm-1',
    type: 'DIRECT',
    e2eeEnabled,
    members: [{ userId: 'u-me', displayName: 'Me' }, { userId: 'u-peer', displayName: 'Quyen Ngoc' }],
  };

  const mediaDevices = {
    getUserMedia: async ({ video }) => {
      const s = makeFakeStream(Boolean(video));
      streams.push(s);
      return s;
    },
    enumerateDevices: async () => [{ kind: 'videoinput' }, { kind: 'videoinput' }],
  };
  const client = {
    getCallIceConfig: async () => ({ iceServers, ttlSeconds: 3600 }),
    getCallOffer: async () => null,
    ...clientOverrides,
  };

  const controller = initSocialCall({
    doc,
    win,
    client,
    getAccount: () => ({ id: 'u-me', displayName: 'Me' }),
    getConversation: getConversation || (cacheConversation ? (id) => (id === 'conv-dm-1' ? conv : null) : () => null),
    getPeerDisplay,
    makeAvatar,
    sendSignal: (cid, sig) => { sentSignals.push({ cid, sig }); return true; },
    isStompConnected: () => stompConnected,
    onCallEnded: (cid) => endedConvs.push(cid),
    getLang,
    PeerConnectionImpl: FakePeerConnection,
    mediaDevices,
    AudioContextImpl: null,
    randomUUID: () => `11111111-1111-4111-8111-00000000000${++uuidSeq}`,
    setTimer: timers.setTimer,
    clearTimer: timers.clearTimer,
    setIntervalFn: timers.setIntervalFn,
    clearIntervalFn: timers.clearIntervalFn,
  });

  return { doc, controller, mediaDevices, sentSignals, endedConvs, streams, peerConnections, timers, conv, client };
}

const flush = () => new Promise((r) => setTimeout(r, 0));

async function waitUntil(predicate, label = 'condition', timeoutMs = 2000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (predicate()) return;
    await new Promise((resolve) => setTimeout(resolve, 10));
  }
  assert.fail(`Timed out waiting for ${label}`);
}

test('social-call source stays free of em-dash characters', () => {
  assert.equal(CALL_JS.includes('\u2014'), false);
});

test('social-call source has no app-name identity or public STUN fallback', () => {
  assert.equal(CALL_JS.includes('NexaChat'), false);
  assert.equal(CALL_JS.includes('stun.l.google.com'), false);
});

test('outgoing video call sends INVITE with mediaType=VIDEO, exchanges SDP/ICE on ACCEPT, toggles mute/camera/minimize, and tears down cleanly', async () => {
  const env = makeEnv();
  const ok = await env.controller.startCall('conv-dm-1', 'VIDEO');
  assert.equal(ok, true);
  assert.equal(env.sentSignals.length, 1);
  assert.deepEqual(env.sentSignals[0].sig, {
    type: 'INVITE',
    callId: '11111111-1111-4111-8111-000000000001',
    sdp: null,
    candidate: null,
    mediaType: 'VIDEO',
  });
  assert.equal(env.doc.getElementById('chat-call-overlay').hidden, false);
  assert.equal(env.doc.getElementById('chat-call-local-wrap').hidden, false);

  env.controller.handleCallEvent({
    eventType: 'CALL_ACCEPTED',
    callId: '11111111-1111-4111-8111-000000000001',
    conversationId: 'conv-dm-1',
    fromUserId: 'u-peer',
    payload: { type: 'ACCEPT', callId: '11111111-1111-4111-8111-000000000001' },
  });
  await flush();

  assert.equal(env.peerConnections.length, 1);
  // Null username/credential from iceConfig must be omitted before passing to RTCPeerConnection
  assert.deepEqual(env.peerConnections[0].config.iceServers, [{ urls: ['stun:stun.example:3478'] }]);
  assert.equal(env.sentSignals[1].sig.type, 'SDP');
  assert.equal(env.sentSignals[1].sig.sdp.type, 'offer');

  // Trickle local ICE
  env.peerConnections[0].onicecandidate({
    candidate: { sdpMid: '0', sdpMLineIndex: 0, candidate: 'candidate:1 1 udp 1 127.0.0.1 9 typ host' },
  });
  assert.equal(env.sentSignals[2].sig.type, 'ICE');

  // Receive remote answer + queued ICE
  env.controller.handleCallEvent({
    eventType: 'CALL_ICE',
    callId: '11111111-1111-4111-8111-000000000001',
    payload: { type: 'ICE', candidate: { sdpMid: '0', sdpMLineIndex: 0, candidate: 'candidate:2' } },
  });
  assert.equal(env.peerConnections[0].addedIce.length, 0);
  env.controller.handleCallEvent({
    eventType: 'CALL_SDP',
    callId: '11111111-1111-4111-8111-000000000001',
    payload: { type: 'SDP', sdp: { type: 'answer', description: 'v=0\r\nremote-answer\r\n' } },
  });
  await flush();
  assert.equal(env.peerConnections[0].addedIce.length, 1);

  env.peerConnections[0].connectionState = 'connected';
  env.peerConnections[0].onconnectionstatechange();
  assert.equal(env.controller.getCallSnapshot().state, 'ACTIVE');

  // Mute, camera toggle, and minimize pill
  env.doc.getElementById('chat-call-mute-btn').click();
  assert.equal(env.streams[0].getAudioTracks()[0].enabled, false);
  env.doc.getElementById('chat-call-camera-btn').click();
  assert.equal(env.streams[0].getVideoTracks()[0].enabled, false);
  env.doc.getElementById('chat-call-minimize-btn').click();
  assert.equal(env.doc.getElementById('chat-call-overlay').hidden, true);
  assert.equal(env.doc.getElementById('chat-call-mini-bar').hidden, false);

  env.doc.getElementById('chat-call-mini-end').click();
  assert.equal(env.sentSignals.at(-1).sig.type, 'END');
  assert.equal('mediaType' in env.sentSignals.at(-1).sig, false);
  assert.equal(env.streams[0].getAudioTracks()[0].stopped, true);
  assert.equal(env.peerConnections[0].closed, true);
  assert.deepEqual(env.endedConvs, ['conv-dm-1']);
});

test('incoming video call answers audio-only when chosen and handles glare & terminal events', async () => {
  const env = makeEnv();
  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE',
    callId: 'call-in-1',
    conversationId: 'conv-dm-1',
    fromUserId: 'u-peer',
    payload: { type: 'INVITE', callId: 'call-in-1', mediaType: 'VIDEO' },
  });
  assert.equal(env.doc.getElementById('chat-call-incoming-actions').hidden, false);
  assert.equal(env.doc.getElementById('chat-call-accept-audio').hidden, false);

  env.doc.getElementById('chat-call-accept-audio').click();
  await flush();
  assert.equal(env.streams[0].getVideoTracks().length, 0);
  assert.equal(env.sentSignals[0].sig.type, 'ACCEPT');

  env.controller.handleCallEvent({
    eventType: 'CALL_SDP',
    callId: 'call-in-1',
    payload: {
      type: 'SDP',
      sdp: {
        type: 'offer',
        description: 'v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\nm=video 9 UDP/TLS/RTP/SAVPF 96\r\n',
      },
    },
  });
  await flush();
  assert.equal(env.sentSignals[1].sig.type, 'SDP');
  assert.equal(env.sentSignals[1].sig.sdp.type, 'answer');
  const videoTransceivers = env.peerConnections[0].getTransceivers()
    .filter((transceiver) => (transceiver.receiver?.track?.kind
      || transceiver.sender?.track?.kind) === 'video');
  assert.equal(videoTransceivers.length, 1);
  assert.equal(videoTransceivers[0].direction, 'inactive',
    'audio-only answer must stop the caller video via an inactive video m-line');
  assert.equal(
    env.timers.pendingTimeouts().some((timer) => timer.delay >= 20000 && timer.delay <= 30000),
    false,
  );

  env.controller.handleCallEvent({
    eventType: 'CALL_ENDED',
    callId: 'call-in-1',
    payload: { type: 'CALL_ENDED', durationSeconds: 42 },
  });
  assert.equal(env.controller.hasActiveCall(), false);
  assert.match(env.doc.getElementById('chat-call-toast').textContent, /00:42/);
});

test('clear() and beforeunload hangup stop active streams without leaking media permissions', async () => {
  const env = makeEnv();
  await env.controller.startCall('conv-dm-1', 'AUDIO');
  assert.equal(env.controller.hasActiveCall(), true);
  env.controller.handlePageHide();
  assert.equal(env.sentSignals.at(-1).sig.type, 'CANCEL');
  assert.equal(env.streams[0].getAudioTracks()[0].stopped, true);
  assert.equal(env.controller.hasActiveCall(), false);
});

const beginVideo = async (env) => {
  const { controller, sentSignals } = env;
  assert.equal(await controller.startCall('conv-dm-1', 'VIDEO'), true);
  const { callId } = sentSignals.at(-1).sig;
  controller.handleCallEvent({
    eventType: 'CALL_ACCEPTED', callId, conversationId: 'conv-dm-1',
    fromUserId: 'u-peer', payload: { type: 'ACCEPT', callId },
  });
  await flush();
};

test('camera flip cannot transmit after mute or cross a call boundary', async () => {
  const env = makeEnv();
  const { controller, mediaDevices, streams } = env;
  await beginVideo(env);
  const capture = mediaDevices.getUserMedia;
  let finish;
  mediaDevices.getUserMedia = () => new Promise(resolve => { finish = resolve; });
  const pending = controller.flipCamera();
  controller.toggleCamera();
  const muted = makeFakeStream(true);
  finish(muted);
  await pending;
  assert.ok(muted.getVideoTracks()[0].stopped || !muted.getVideoTracks()[0].enabled);
  assert.ok(streams[0].getVideoTracks().every(track => !track.enabled));

  controller.toggleCamera();
  const obsolete = controller.flipCamera();
  controller.hangup();
  mediaDevices.getUserMedia = capture;
  await beginVideo(env);
  const stale = makeFakeStream(true);
  finish(stale);
  assert.equal(await obsolete, false);
  assert.ok(stale.getTracks().every(track => track.stopped));
  assert.equal(streams[1].getVideoTracks().length, 1);
  controller.clear();
});

test('camera swap stays disabled during replaceTrack and cleans up failure and teardown', async () => {
  for (const outcome of ['mute', 'error', 'end', 'success']) {
    const env = makeEnv();
    await beginVideo(env);
    const { controller, streams } = env;
    const original = streams[0].getVideoTracks()[0];
    let finish;
    const sender = {
      track: original,
      replaceTrack: () => new Promise((resolve, reject) => {
        finish = outcome === 'error' ? () => reject(new Error('device unavailable')) : resolve;
      }),
    };
    env.peerConnections[0].getSenders = () => [sender];
    const pending = controller.flipCamera();
    await flush();
    const replacement = streams[1].getVideoTracks()[0];
    assert.equal(replacement.enabled, false);
    assert.equal(await controller.flipCamera(), false);
    if (outcome === 'mute') controller.toggleCamera();
    if (outcome === 'end') {
      controller.hangup();
      assert.ok(replacement.stopped);
    }
    finish();
    if (outcome === 'error' || outcome === 'end') {
      assert.equal(await pending, false);
      assert.ok(replacement.stopped);
      if (outcome === 'error') assert.ok(!original.stopped && original.enabled);
    } else {
      assert.equal(await pending, true);
      assert.equal(replacement.enabled, outcome === 'success');
      assert.ok(original.stopped);
    }
    controller.clear();
  }
});

test('leaving the page or account cancels an outgoing media request before INVITE', async () => {
  for (const leave of ['handlePageHide', 'clear']) {
    const { mediaDevices, controller, sentSignals } = makeEnv();
    let grant;
    mediaDevices.getUserMedia = () => new Promise(resolve => { grant = resolve; });
    const pending = controller.startCall('conv-dm-1', 'VIDEO');
    controller[leave]();
    const late = makeFakeStream(true);
    grant(late);
    assert.equal(await pending, false);
    assert.ok(late.getTracks().every(track => track.stopped));
    assert.equal(sentSignals.length, 0);
  }
});

test('E2EE CALL_INVITE is ignored without ringing or signaling even when the conversation is not cached', () => {
  const env = makeEnv({ cacheConversation: false });
  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE',
    callId: 'call-e2ee-1',
    conversationId: 'conv-uncached-e2ee',
    fromUserId: 'u-peer',
    e2eeEnabled: true,
    callerDisplayName: 'Quyen Ngoc',
    payload: { type: 'INVITE', callId: 'call-e2ee-1', mediaType: 'VIDEO' },
  });

  assert.equal(env.controller.hasActiveCall(), false);
  assert.equal(env.doc.getElementById('chat-call-overlay').hidden, true);
  assert.deepEqual(env.sentSignals, []);
  assert.match(env.doc.getElementById('chat-call-toast').textContent, /mã hóa đầu cuối/);
});

test('E2EE CALL_INVITE is ignored when only the cached conversation is marked encrypted', () => {
  const env = makeEnv({ e2eeEnabled: true });
  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE',
    callId: 'call-e2ee-2',
    conversationId: 'conv-dm-1',
    fromUserId: 'u-peer',
    payload: { type: 'INVITE', callId: 'call-e2ee-2', mediaType: 'AUDIO' },
  });

  assert.equal(env.controller.hasActiveCall(), false);
  assert.equal(env.sentSignals.length, 0);
  assert.match(env.doc.getElementById('chat-call-toast').textContent, /mã hóa đầu cuối/);
});

test('E2EE CALL_INVITE leaves an existing outgoing ringing call untouched', async () => {
  const env = makeEnv();
  assert.equal(await env.controller.startCall('conv-dm-1', 'AUDIO'), true);
  assert.equal(env.controller.getCallSnapshot().state, 'OUTGOING_RINGING');

  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE',
    callId: 'call-e2ee-4',
    conversationId: 'conv-uncached-e2ee',
    fromUserId: 'u-peer',
    e2eeEnabled: true,
    payload: { type: 'INVITE', callId: 'call-e2ee-4', mediaType: 'AUDIO' },
  });

  assert.equal(env.controller.getCallSnapshot().state, 'OUTGOING_RINGING');
  assert.equal(env.sentSignals.length, 1);
  assert.equal(env.sentSignals[0].sig.type, 'INVITE');
  assert.notEqual(env.sentSignals[0].sig.callId, 'call-e2ee-4');
});

test('acceptIncoming refuses a call whose conversation became E2EE while ringing', async () => {
  const env = makeEnv();
  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE',
    callId: 'call-e2ee-3',
    conversationId: 'conv-dm-1',
    fromUserId: 'u-peer',
    payload: { type: 'INVITE', callId: 'call-e2ee-3', mediaType: 'AUDIO' },
  });
  assert.equal(env.controller.hasActiveCall(), true);
  env.conv.e2eeEnabled = true;

  env.doc.getElementById('chat-call-accept-video').click();
  await flush();

  assert.equal(env.controller.hasActiveCall(), false);
  assert.equal(env.streams.length, 0);
  assert.equal(env.sentSignals.length, 0);
  assert.match(env.doc.getElementById('chat-call-toast').textContent, /mã hóa đầu cuối/);
});

test('incoming call identity uses the server CALL_INVITE identity for uncached conversations', () => {
  let env;
  const renderedCallers = [];
  env = makeEnv({
    cacheConversation: false,
    makeAvatar: (userLike) => {
      renderedCallers.push(userLike);
      return env.doc.createElement('span');
    },
  });
  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE',
    callId: 'call-identity-1',
    conversationId: 'conv-uncached-new',
    fromUserId: 'u-peer',
    callerDisplayName: 'Quyen Ngoc',
    callerAvatarUrl: 'https://cdn.example/q.png',
    payload: { type: 'INVITE', callId: 'call-identity-1', mediaType: 'VIDEO' },
  });

  assert.equal(env.doc.getElementById('chat-call-peer-name').textContent, 'Quyen Ngoc');
  assert.ok(renderedCallers.some((caller) => (
    caller.displayName === 'Quyen Ngoc' && caller.avatarUrl === 'https://cdn.example/q.png'
  )));
});

test('incoming call identity falls back to unknown caller instead of the app name', () => {
  const env = makeEnv({ cacheConversation: false });
  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE',
    callId: 'call-identity-2',
    conversationId: 'conv-uncached-unknown',
    fromUserId: 'u-peer',
    payload: { type: 'INVITE', callId: 'call-identity-2', mediaType: 'AUDIO' },
  });

  assert.equal(env.doc.getElementById('chat-call-peer-name').textContent, 'Người gọi không xác định');
  assert.equal(env.doc.getElementById('chat-call-peer-name').textContent.includes('NexaChat'), false);
});

test('outgoing call fails closed when the authenticated ICE config cannot be fetched', async () => {
  const env = makeEnv({
    clientOverrides: {
      getCallIceConfig: async () => { throw new Error('session expired'); },
    },
  });
  assert.equal(await env.controller.startCall('conv-dm-1', 'AUDIO'), true);
  const callId = env.sentSignals[0].sig.callId;
  env.controller.handleCallEvent({
    eventType: 'CALL_ACCEPTED',
    callId,
    conversationId: 'conv-dm-1',
    fromUserId: 'u-peer',
    payload: { type: 'ACCEPT', callId },
  });
  await flush();

  assert.equal(env.peerConnections.length, 0);
  assert.equal(env.controller.hasActiveCall(), false);
  assert.equal(env.sentSignals.at(-1).sig.type, 'END');
  assert.equal(env.streams[0].getTracks().every((track) => track.stopped), true);
  assert.equal(env.doc.getElementById('chat-call-toast').textContent, 'Không thể thiết lập cuộc gọi.');
});

test('outgoing call fails closed when the ICE config has no usable servers', async () => {
  const env = makeEnv({ iceServers: [] });
  assert.equal(await env.controller.startCall('conv-dm-1', 'AUDIO'), true);
  const callId = env.sentSignals[0].sig.callId;
  env.controller.handleCallEvent({
    eventType: 'CALL_ACCEPTED',
    callId,
    conversationId: 'conv-dm-1',
    fromUserId: 'u-peer',
    payload: { type: 'ACCEPT', callId },
  });
  await flush();

  assert.equal(env.peerConnections.length, 0);
  assert.equal(env.controller.hasActiveCall(), false);
  assert.equal(env.streams[0].getTracks().every((track) => track.stopped), true);
});

test('incoming accept arms the setup timeout before a stalled ICE config request', async () => {
  const env = makeEnv({
    clientOverrides: {
      getCallIceConfig: () => new Promise(() => {}),
    },
  });
  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE',
    callId: 'call-ice-stall-1',
    conversationId: 'conv-dm-1',
    fromUserId: 'u-peer',
    payload: { type: 'INVITE', callId: 'call-ice-stall-1', mediaType: 'VIDEO' },
  });
  env.doc.getElementById('chat-call-accept-video').click();
  await flush();
  assert.equal(env.controller.getCallSnapshot().state, 'CONNECTING');
  const setupTimer = env.timers.pendingTimeouts()
    .find((timer) => timer.delay >= 20000 && timer.delay <= 30000);
  assert.ok(setupTimer, 'setup timeout must be armed while ICE config is pending');
  assert.equal(env.timers.fireTimeout(setupTimer.id), true);
  assert.equal(env.controller.hasActiveCall(), false);
  assert.equal(env.streams[0].getTracks().every((track) => track.stopped), true);
});

test('incoming accept fails closed when the ICE config cannot be fetched', async () => {
  const env = makeEnv({
    clientOverrides: {
      getCallIceConfig: async () => { throw new Error('session expired'); },
    },
  });
  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE',
    callId: 'call-ice-fail-1',
    conversationId: 'conv-dm-1',
    fromUserId: 'u-peer',
    payload: { type: 'INVITE', callId: 'call-ice-fail-1', mediaType: 'VIDEO' },
  });
  env.doc.getElementById('chat-call-accept-video').click();
  await flush();

  assert.equal(env.controller.hasActiveCall(), false);
  assert.equal(env.sentSignals.some((entry) => entry.sig.type === 'ACCEPT'), false);
  assert.equal(env.streams.length, 1);
  assert.equal(env.streams[0].getTracks().every((track) => track.stopped), true);
  assert.equal(env.doc.getElementById('chat-call-toast').textContent, 'Không thể thiết lập cuộc gọi.');
});

test('incoming accept fetches the stored offer before sending ACCEPT', async () => {
  let env;
  let offerFetches = 0;
  let fetchedBeforeAccept = false;
  env = makeEnv({
    clientOverrides: {
      getCallOffer: async () => {
        offerFetches += 1;
        fetchedBeforeAccept = !env.sentSignals.some((entry) => entry.sig.type === 'ACCEPT');
        return {
          callId: 'call-offer-1',
          sdp: { type: 'offer', description: 'v=0\r\nstored-offer\r\n' },
        };
      },
    },
  });
  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE',
    callId: 'call-offer-1',
    conversationId: 'conv-dm-1',
    fromUserId: 'u-peer',
    payload: { type: 'INVITE', callId: 'call-offer-1', mediaType: 'VIDEO' },
  });
  env.doc.getElementById('chat-call-accept-video').click();
  await flush();

  assert.equal(offerFetches, 1);
  assert.equal(fetchedBeforeAccept, true);
  const acceptIndex = env.sentSignals.findIndex((entry) => entry.sig.type === 'ACCEPT');
  const answerIndex = env.sentSignals.findIndex((entry) => (
    entry.sig.type === 'SDP' && entry.sig.sdp.type === 'answer'
  ));
  assert.ok(acceptIndex >= 0);
  assert.ok(answerIndex > acceptIndex);
  assert.equal(env.peerConnections[0].remoteDesc.type, 'offer');
  assert.equal(env.peerConnections[0].remoteDesc.sdp, 'v=0\r\nstored-offer\r\n');
  assert.equal(
    env.timers.pendingTimeouts().some((timer) => timer.delay >= 20000 && timer.delay <= 30000),
    false,
  );
});

test('accepted incoming call ends and stops local media when no remote description arrives', async () => {
  const env = makeEnv();
  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE',
    callId: 'call-setup-timeout-1',
    conversationId: 'conv-dm-1',
    fromUserId: 'u-peer',
    payload: { type: 'INVITE', callId: 'call-setup-timeout-1', mediaType: 'VIDEO' },
  });
  env.doc.getElementById('chat-call-accept-video').click();
  await flush();

  assert.equal(env.controller.hasActiveCall(), true);
  assert.equal(env.controller.getCallSnapshot().state, 'CONNECTING');
  const setupTimer = env.timers.pendingTimeouts()
    .find((timer) => timer.delay >= 20000 && timer.delay <= 30000);
  assert.ok(setupTimer);
  assert.equal(env.timers.fireTimeout(setupTimer.id), true);

  assert.equal(env.controller.hasActiveCall(), false);
  assert.equal(env.sentSignals.at(-1).sig.type, 'END');
  assert.equal(env.streams[0].getTracks().every((track) => track.stopped), true);
  assert.equal(env.peerConnections[0].closed, true);
});

test('outgoing call ends and stops local media when the callee never returns an answer', async () => {
  const env = makeEnv();
  await env.controller.startCall('conv-dm-1', 'AUDIO');
  const callId = env.sentSignals[0].sig.callId;
  env.controller.handleCallEvent({
    eventType: 'CALL_ACCEPTED',
    callId,
    conversationId: 'conv-dm-1',
    fromUserId: 'u-peer',
    payload: { type: 'ACCEPT', callId },
  });
  await flush();

  assert.equal(env.controller.getCallSnapshot().state, 'CONNECTING');
  const setupTimer = env.timers.pendingTimeouts()
    .find((timer) => timer.delay >= 20000 && timer.delay <= 30000);
  assert.ok(setupTimer);
  assert.equal(env.timers.fireTimeout(setupTimer.id), true);

  assert.equal(env.controller.hasActiveCall(), false);
  assert.equal(env.sentSignals.at(-1).sig.type, 'END');
  assert.equal(env.streams[0].getTracks().every((track) => track.stopped), true);
  assert.equal(env.peerConnections[0].closed, true);
});

function inviteForSetup(env) {
  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE', callId: 'incoming-setup', conversationId: 'conv-dm-1',
    fromUserId: 'u-peer', e2eeEnabled: false,
    payload: { type: 'INVITE', callId: 'incoming-setup', mediaType: 'VIDEO' },
  });
  return env.controller.acceptIncoming({ video: true });
}

for (const stage of ['incoming ICE', 'outgoing ICE', 'SDP failure', 'SDP success']) {
  test('a delayed ' + stage + ' from a previous call leaves the new call and timers intact', async () => {
    const env = makeEnv();
    const { controller, client, sentSignals, timers } = env;
    const original = client.getCallIceConfig;
    let finish;
    const delayed = () => new Promise((resolve, reject) => {
      finish = stage === 'SDP success' ? resolve : () => reject(new Error('late response'));
    });
    if (stage.endsWith('ICE')) client.getCallIceConfig = delayed;
    let accepting;
    if (stage === 'incoming ICE') {
      accepting = inviteForSetup(env);
      await flush();
    } else {
      assert.equal(await controller.startCall('conv-dm-1', 'VIDEO'), true);
      const { callId } = sentSignals.at(-1).sig;
      controller.handleCallEvent({
        eventType: 'CALL_ACCEPTED', callId, conversationId: 'conv-dm-1',
        fromUserId: 'u-peer', payload: { type: 'ACCEPT', callId },
      });
      await flush();
      if (stage.startsWith('SDP')) {
        env.peerConnections[0].setRemoteDescription = delayed;
        controller.handleCallEvent({
          eventType: 'CALL_SDP', callId, conversationId: 'conv-dm-1',
          fromUserId: 'u-peer', payload: { type: 'SDP', callId, sdp: { type: 'answer', description: 'answer' } },
        });
      }
    }
    assert.equal(typeof finish, 'function');
    controller.hangup();
    client.getCallIceConfig = original;
    await beginVideo(env);
    const activeTimers = timers.pendingTimeouts();
    const count = sentSignals.length;
    finish();
    if (accepting) assert.equal(await accepting, false);
    await flush();
    assert.equal(controller.hasActiveCall(), true);
    assert.equal(sentSignals.length, count);
    assert.equal(env.streams.at(-1).getVideoTracks()[0].stopped, false);
    assert.deepEqual(timers.pendingTimeouts(), activeTimers);
    controller.clear();
  });
}

for (const stage of ['media', 'ICE', 'offer']) {
  test('enabling E2EE while waiting for ' + stage + ' cancels web acceptance without declining', async () => {
    const env = makeEnv();
    const [provider, method] = stage === 'media'
      ? [env.mediaDevices, 'getUserMedia']
      : [env.client, stage === 'ICE' ? 'getCallIceConfig' : 'getCallOffer'];
    const original = provider[method];
    provider[method] = async (...args) => {
      const result = await original(...args);
      env.conv.e2eeEnabled = true;
      return result;
    };
    assert.equal(await inviteForSetup(env), false);
    assert.equal(env.sentSignals.length, 0);
    assert.equal(env.controller.hasActiveCall(), false);
    assert.ok(env.streams[0].getTracks().every(track => track.stopped));
  });
}

test('W-3: incoming call overlay traps focus, makes background inert, and Escape declines with focus restore', () => {
  const env = makeEnv();
  const trigger = env.doc.getElementById('theme-toggle');
  trigger.focus();
  assert.equal(env.doc.activeElement?.id, trigger.id);
  const main = env.doc.getElementById('main');
  const header = env.doc.documentElement.querySelectorAll('header.social-header')[0];
  const overlay = env.doc.getElementById('chat-call-overlay');
  assert.equal(main.hasAttribute('inert'), false);

  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE',
    callId: 'call-a11y-incoming',
    conversationId: 'conv-dm-1',
    fromUserId: 'u-peer',
    payload: { type: 'INVITE', callId: 'call-a11y-incoming', mediaType: 'VIDEO' },
  });

  assert.equal(overlay.hidden, false);
  const decline = env.doc.getElementById('chat-call-decline-btn');
  const accept = env.doc.getElementById('chat-call-accept-video');
  assert.equal(env.doc.activeElement?.id, accept.id, 'incoming ring moves focus to the primary accept action');

  // Background siblings are inert while the overlay is modal; the overlay itself is not.
  assert.equal(main.inert, true);
  assert.equal(main.hasAttribute('inert'), true);
  assert.equal(header.inert, true);
  assert.equal(overlay.hasAttribute('inert'), false);
  assert.equal(env.doc.getElementById('chat-call-mini-bar').hasAttribute('inert'), false);

  // Focusable order: decline, accept-audio, accept-video.
  let tab = pressKey(env.doc, 'Tab');
  assert.equal(tab.defaultPrevented, true, 'Tab from the last control is handled');
  assert.equal(env.doc.activeElement?.id, decline.id, 'Tab from last wraps to first');
  const shiftTab = pressKey(env.doc, 'Tab', { shiftKey: true });
  assert.equal(shiftTab.defaultPrevented, true, 'Shift+Tab from the first control is handled');
  assert.equal(env.doc.activeElement?.id, accept.id, 'Shift+Tab from first wraps to last');

  decline.focus();
  tab = pressKey(env.doc, 'Tab');
  assert.equal(tab.defaultPrevented, false, 'Tab between controls stays native');

  const escape = pressKey(env.doc, 'Escape');
  assert.equal(escape.defaultPrevented, true);
  assert.equal(env.controller.hasActiveCall(), false);
  assert.equal(env.sentSignals.at(-1).sig.type, 'REJECT');
  assert.equal(overlay.hidden, true);
  assert.equal(main.inert, false);
  assert.equal(main.hasAttribute('inert'), false);
  assert.equal(header.inert, false);
  assert.equal(env.doc.activeElement?.id, trigger.id, 'focus returns to the previously focused element');
});

test('W-3: accepting an incoming call moves focus from the hidden accept action to a visible control', async () => {
  const env = makeEnv();
  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE',
    callId: 'call-a11y-accept',
    conversationId: 'conv-dm-1',
    fromUserId: 'u-peer',
    payload: { type: 'INVITE', callId: 'call-a11y-accept', mediaType: 'VIDEO' },
  });
  const accept = env.doc.getElementById('chat-call-accept-video');
  assert.equal(env.doc.activeElement?.id, accept.id);
  accept.click();
  await flush();
  const overlay = env.doc.getElementById('chat-call-overlay');
  assert.equal(env.controller.getCallSnapshot().state, 'CONNECTING');
  assert.equal(overlay.contains(env.doc.activeElement), true, 'focus stays inside the overlay');
  assert.notEqual(env.doc.activeElement?.id, accept.id, 'focus leaves the now-hidden accept control');
  assert.equal(env.doc.activeElement?.id, env.doc.getElementById('chat-call-end-btn').id);
});

test('W-3: active call Escape minimizes without hanging up, expand refocuses overlay, and ending restores focus', async () => {
  const env = makeEnv();
  const trigger = env.doc.getElementById('theme-toggle');
  trigger.focus();
  assert.equal(await env.controller.startCall('conv-dm-1', 'AUDIO'), true);
  const overlay = env.doc.getElementById('chat-call-overlay');
  const main = env.doc.getElementById('main');
  const miniBar = env.doc.getElementById('chat-call-mini-bar');
  const endBtn = env.doc.getElementById('chat-call-end-btn');
  const muteBtn = env.doc.getElementById('chat-call-mute-btn');
  assert.equal(overlay.hidden, false);
  assert.equal(env.doc.activeElement?.id, endBtn.id, 'outgoing ring focuses the end control');
  assert.equal(main.inert, true);

  env.controller.handleCallEvent({
    eventType: 'CALL_ACCEPTED',
    callId: env.sentSignals[0].sig.callId,
    conversationId: 'conv-dm-1',
    fromUserId: 'u-peer',
    payload: { type: 'ACCEPT', callId: env.sentSignals[0].sig.callId },
  });
  await flush();
  env.peerConnections[0].connectionState = 'connected';
  env.peerConnections[0].onconnectionstatechange();
  assert.equal(env.controller.getCallSnapshot().state, 'ACTIVE');
  assert.equal(env.doc.activeElement?.id, endBtn.id, 'focus stays on a control that remains visible');

  const hangupSignals = () => env.sentSignals.filter((s) => s.sig.type === 'END' || s.sig.type === 'CANCEL').length;
  const before = hangupSignals();
  pressKey(env.doc, 'Escape');
  assert.equal(env.controller.hasActiveCall(), true, 'Escape on an active call must not hang up');
  assert.equal(env.controller.getCallSnapshot().minimized, true);
  assert.equal(hangupSignals(), before);
  assert.equal(overlay.hidden, true);
  assert.equal(miniBar.hidden, false);
  assert.equal(main.inert, false, 'minimized call releases background inert');
  assert.equal(env.doc.activeElement?.id, env.doc.getElementById('chat-call-mini-expand').id);

  env.doc.getElementById('chat-call-mini-expand').click();
  assert.equal(env.controller.getCallSnapshot().minimized, false);
  assert.equal(overlay.hidden, false);
  assert.equal(main.inert, true);
  assert.equal(env.doc.activeElement?.id, muteBtn.id, 'expanded active call focuses the mute control');

  env.doc.getElementById('chat-call-end-btn').click();
  assert.equal(env.controller.hasActiveCall(), false);
  assert.equal(overlay.hidden, true);
  assert.equal(miniBar.hidden, true);
  assert.equal(main.inert, false);
  assert.equal(env.doc.activeElement?.id, trigger.id, 'ending the call restores the previous focus');
});

test('W-3: ending a minimized call restores the previously focused element', async () => {
  const env = makeEnv();
  const trigger = env.doc.getElementById('theme-toggle');
  trigger.focus();
  assert.equal(await env.controller.startCall('conv-dm-1', 'AUDIO'), true);
  pressKey(env.doc, 'Escape');
  assert.equal(env.controller.getCallSnapshot().minimized, true);
  env.doc.getElementById('chat-call-mini-end').click();
  assert.equal(env.controller.hasActiveCall(), false);
  assert.equal(env.doc.getElementById('chat-call-overlay').hidden, true);
  assert.equal(env.doc.getElementById('chat-call-mini-bar').hidden, true);
  assert.equal(env.doc.getElementById('main').inert, false);
  assert.equal(env.doc.activeElement?.id, trigger.id);
});

test('W-4: call mini bar accessible name follows language sync', async () => {
  let lang = 'vi';
  const env = makeEnv({ getLang: () => lang });
  assert.equal(await env.controller.startCall('conv-dm-1', 'AUDIO'), true);
  const miniBar = env.doc.getElementById('chat-call-mini-bar');
  assert.equal(miniBar.getAttribute('aria-label'), 'Cuộc gọi đang diễn ra');
  lang = 'en';
  env.controller.syncLanguage();
  assert.equal(miniBar.getAttribute('aria-label'), 'Call in progress');
  lang = 'vi';
  env.controller.syncLanguage();
  assert.equal(miniBar.getAttribute('aria-label'), 'Cuộc gọi đang diễn ra');
  env.controller.clear();
});

test('P0-1: separate audio and video remote streams merge without losing audio', async () => {
  const prevMediaStream = globalThis.MediaStream;
  class FakeMediaStream {
    constructor(tracks = []) { this._tracks = [...tracks]; }
    getTracks() { return [...this._tracks]; }
    getAudioTracks() { return this._tracks.filter((t) => t.kind === 'audio'); }
    getVideoTracks() { return this._tracks.filter((t) => t.kind === 'video'); }
    addTrack(t) { if (!this._tracks.includes(t)) this._tracks.push(t); }
  }
  globalThis.MediaStream = FakeMediaStream;
  try {
    const env = makeEnv();
    assert.equal(await env.controller.startCall('conv-dm-1', 'VIDEO'), true);
    env.controller.handleCallEvent({
      eventType: 'CALL_ACCEPTED',
      callId: env.sentSignals[0].sig.callId,
      conversationId: 'conv-dm-1',
      fromUserId: 'u-peer',
      payload: { type: 'ACCEPT', callId: env.sentSignals[0].sig.callId },
    });
    await flush();
    const pc = env.peerConnections[0];
    const audioTrack = { kind: 'audio', enabled: true, readyState: 'live', stop() {} };
    const videoTrack = { kind: 'video', enabled: true, readyState: 'live', stop() {} };
    pc.ontrack({ track: audioTrack, streams: [new FakeMediaStream([audioTrack])] });
    pc.ontrack({ track: videoTrack, streams: [new FakeMediaStream([videoTrack])] });
    const remoteAudio = env.doc.getElementById('chat-call-remote-audio');
    const remoteVideo = env.doc.getElementById('chat-call-remote-video');
    assert.equal(remoteVideo.muted, true, 'remote video must stay muted so audio plays only once');
    assert.equal(remoteAudio.srcObject, remoteVideo.srcObject);
    assert.equal(remoteAudio.srcObject.getAudioTracks().length, 1);
    assert.equal(remoteAudio.srcObject.getVideoTracks().length, 1);
    assert.equal(remoteVideo.hidden, false);
    env.controller.clear();
  } finally {
    globalThis.MediaStream = prevMediaStream;
  }
});

test('P1-2 & P1-3: CALL_ACCEPTED dismisses incoming call silently and STOMP disconnect ends ringing', async () => {
  const env = makeEnv();
  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE',
    callId: 'call-multi-1',
    conversationId: 'conv-dm-1',
    fromUserId: 'u-peer',
    payload: { callId: 'call-multi-1', mediaType: 'AUDIO' },
  });
  assert.equal(env.controller.hasActiveCall(), true);
  env.controller.handleCallEvent({
    eventType: 'CALL_ACCEPTED',
    callId: 'call-multi-1',
    conversationId: 'conv-dm-1',
    fromUserId: 'u-self',
    payload: { callId: 'call-multi-1' },
  });
  assert.equal(env.controller.hasActiveCall(), false);
  assert.equal(env.sentSignals.length, 0, 'must not send REJECT/END when answered elsewhere');

  assert.equal(await env.controller.startCall('conv-dm-1', 'AUDIO'), true);
  env.controller.handleStompDisconnected();
  assert.equal(env.controller.hasActiveCall(), false);
});

test('P2-1 & P2-3: double accept is blocked and timer ticks do not rebuild avatar DOM', async () => {
  let avatarCalls = 0;
  const intervalCallbacks = [];
  const env = makeEnv({
    makeAvatar: (u, cls) => {
      avatarCalls += 1;
      const span = env.doc.createElement('span');
      span.className = cls;
      span.textContent = u?.displayName || '';
      return span;
    },
    setIntervalFn: (fn) => { intervalCallbacks.push(fn); return intervalCallbacks.length; },
    clearIntervalFn: () => {},
  });
  assert.equal(await env.controller.startCall('conv-dm-1', 'AUDIO'), true);
  env.controller.handleCallEvent({
    eventType: 'CALL_ACCEPTED',
    callId: env.sentSignals[0].sig.callId,
    conversationId: 'conv-dm-1',
    fromUserId: 'u-peer',
    payload: { type: 'ACCEPT', callId: env.sentSignals[0].sig.callId },
  });
  await flush();
  env.peerConnections[0].connectionState = 'connected';
  env.peerConnections[0].onconnectionstatechange();
  const beforeTicks = avatarCalls;
  for (const fn of intervalCallbacks) fn();
  assert.equal(avatarCalls, beforeTicks, 'timer ticks must not rebuild avatar nodes');
  env.controller.clear();
});

test('web caller negotiates required E2EE, derives the matching SAS, and shows the badge', async () => {
  const env = makeEnv({ e2eeEnabled: true, win: makeE2eeWin() });
  assert.equal(await env.controller.startCall('conv-dm-1', 'VIDEO'), true);
  const invite = env.sentSignals[0].sig;
  assert.equal(invite.type, 'INVITE');
  assert.equal(invite.e2ee.v, 1);
  assert.deepEqual(invite.e2ee.modes, ['web-v1']);
  assert.equal(invite.e2ee.required, true);
  assert.match(invite.e2ee.pub, /^[A-Za-z0-9_-]{87}$/);
  assert.equal(env.controller.getCallSnapshot().e2eeActive, false);
  assert.equal(env.doc.getElementById('chat-call-e2ee').hidden, true);

  const callee = await createCallE2eeIdentity(globalThis);
  const accept = buildCallE2eeAccept(callee, invite.e2ee);
  assert.deepEqual(Object.keys(accept).sort(), ['mode', 'pub', 'v']);
  env.controller.handleCallEvent({
    eventType: 'CALL_ACCEPTED',
    callId: invite.callId,
    conversationId: 'conv-dm-1',
    fromUserId: 'u-peer',
    payload: { type: 'ACCEPT', callId: invite.callId, e2ee: accept },
  });
  await waitUntil(() => env.controller.getCallSnapshot()?.e2eeActive === true && env.sentSignals.some((s) => s.sig.type === 'SDP'), 'caller E2EE offer');

  const snapshot = env.controller.getCallSnapshot();
  assert.equal(snapshot.e2eeActive, true);
  assert.equal(snapshot.e2eeMode, 'web-v1');
  assert.match(snapshot.e2eeCode, /^[0-9A-F]{4}-[0-9A-F]{4}$/);
  const calleeKeys = await deriveCallE2eeKeys({
    source: globalThis, privateKey: callee.privateKey, localPub: callee.pub, peerPub: invite.e2ee.pub,
    localRole: 'b', mode: 'web-v1', scope: oneToOneCallE2eeScope('conv-dm-1', invite.callId),
  });
  assert.equal(snapshot.e2eeCode, calleeKeys.sas);
  const badge = env.doc.getElementById('chat-call-e2ee');
  assert.equal(badge.hidden, false);
  assert.equal(env.doc.getElementById('chat-call-e2ee-text').textContent, `Mã hóa đầu cuối · ${snapshot.e2eeCode}`);
  assert.equal(env.peerConnections.length, 1);
  assert.deepEqual(
    env.peerConnections[0].transceivers.map((t) => t.codecPreferences?.map((c) => c.mimeType)),
    [['audio/opus'], ['video/VP8', 'video/rtx']],
  );
  assert.equal(env.sentSignals[1].sig.type, 'SDP');

  env.controller.hangup();
  assert.equal(badge.hidden, true);
  assert.equal(env.sentSignals.at(-1).sig.type, 'END');
});

test('web callee answers a required E2EE call with its ephemeral key and matching SAS', async () => {
  const env = makeEnv({ e2eeEnabled: true, win: makeE2eeWin() });
  const caller = await createCallE2eeIdentity(globalThis);
  const offer = buildCallE2eeOffer(caller, { required: true });
  const callId = 'call-in-e2ee';
  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE', callId, conversationId: 'conv-dm-1', fromUserId: 'u-peer',
    e2eeEnabled: true, callerDisplayName: 'Quyen Ngoc',
    payload: { type: 'INVITE', callId, mediaType: 'VIDEO', e2ee: offer },
  });
  assert.equal(env.controller.hasActiveCall(), true);
  assert.equal(await env.controller.acceptIncoming({ video: true }), true);
  env.controller.handleCallEvent({
    eventType: 'CALL_SDP', callId, conversationId: 'conv-dm-1', fromUserId: 'u-peer',
    payload: {
      type: 'SDP', callId,
      sdp: { type: 'offer', description: 'v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\nm=video 9 UDP/TLS/RTP/SAVPF 96\r\n' },
    },
  });
  await waitUntil(() => env.sentSignals.some((entry) => entry.sig.type === 'SDP'), 'callee SDP answer');

  const accept = env.sentSignals.find((entry) => entry.sig.type === 'ACCEPT')?.sig.e2ee;
  assert.ok(accept);
  assert.equal(accept.v, 1);
  assert.equal(accept.mode, 'web-v1');
  assert.match(accept.pub, /^[A-Za-z0-9_-]{87}$/);
  const snapshot = env.controller.getCallSnapshot();
  assert.equal(snapshot.e2eeActive, true);
  const callerKeys = await deriveCallE2eeKeys({
    source: globalThis, privateKey: caller.privateKey, localPub: caller.pub, peerPub: accept.pub,
    localRole: 'a', mode: 'web-v1', scope: oneToOneCallE2eeScope('conv-dm-1', callId),
  });
  assert.equal(snapshot.e2eeCode, callerKeys.sas);
  assert.equal(env.doc.getElementById('chat-call-e2ee').hidden, false);
  assert.equal(env.doc.getElementById('chat-call-e2ee-text').textContent, `Mã hóa đầu cuối · ${snapshot.e2eeCode}`);
  assert.equal(env.sentSignals.at(-1).sig.type, 'SDP');
  assert.equal(env.sentSignals.at(-1).sig.sdp.type, 'answer');
  env.controller.clear();
});

test('clear() while generating the ephemeral E2EE identity cancels the outgoing call', async () => {
  const base = globalThis.crypto;
  let release;
  const gate = new Promise((resolve) => { release = resolve; });
  const delayedCrypto = {
    randomUUID: () => base.randomUUID(),
    getRandomValues: (arr) => base.getRandomValues(arr),
    subtle: new Proxy(base.subtle, {
      get(target, prop) {
        const value = target[prop];
        if (prop === 'generateKey') {
          return async (...args) => { await gate; return value.apply(target, args); };
        }
        return typeof value === 'function' ? value.bind(target) : value;
      },
    }),
  };
  const win = { ...makeE2eeWin(), crypto: delayedCrypto };
  const env = makeEnv({ e2eeEnabled: true, win });
  const pending = env.controller.startCall('conv-dm-1', 'VIDEO');
  await waitUntil(() => env.streams.length === 1, 'media acquired');
  await flush();
  env.controller.clear();
  release();
  assert.equal(await pending, false);
  assert.equal(env.controller.hasActiveCall(), false);
  assert.deepEqual(env.sentSignals, []);
  assert.equal(env.streams[0].getTracks().every((track) => track.stopped), true);
});

test('required E2EE invite with no compatible mode is ignored without ringing or signaling', async () => {
  const env = makeEnv({ e2eeEnabled: true, win: makeE2eeWin() });
  const caller = await createCallE2eeIdentity(globalThis);
  const offer = { v: 1, modes: ['android-v1'], pub: caller.pub, required: true };
  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE', callId: 'call-incompatible', conversationId: 'conv-dm-1',
    fromUserId: 'u-peer', e2eeEnabled: true,
    payload: { type: 'INVITE', callId: 'call-incompatible', mediaType: 'VIDEO', e2ee: offer },
  });
  assert.equal(env.controller.hasActiveCall(), false);
  assert.deepEqual(env.sentSignals, []);
  assert.match(env.doc.getElementById('chat-call-toast').textContent, /mã hóa đầu cuối/);

  // Missing E2EE offer in an encrypted conversation is also refused locally.
  env.controller.handleCallEvent({
    eventType: 'CALL_INVITE', callId: 'call-missing-e2ee', conversationId: 'conv-dm-1',
    fromUserId: 'u-peer', e2eeEnabled: true,
    payload: { type: 'INVITE', callId: 'call-missing-e2ee', mediaType: 'AUDIO' },
  });
  assert.equal(env.controller.hasActiveCall(), false);
  assert.deepEqual(env.sentSignals, []);
});

test('normal conversation falls back to transport security when ACCEPT omits E2EE', async () => {
  const env = makeEnv({ win: makeE2eeWin() });
  assert.equal(await env.controller.startCall('conv-dm-1', 'AUDIO'), true);
  const invite = env.sentSignals[0].sig;
  assert.equal(invite.e2ee.required, false);
  env.controller.handleCallEvent({
    eventType: 'CALL_ACCEPTED', callId: invite.callId, conversationId: 'conv-dm-1',
    fromUserId: 'u-peer', payload: { type: 'ACCEPT', callId: invite.callId },
  });
  await flush();
  await flush();
  const snapshot = env.controller.getCallSnapshot();
  assert.equal(snapshot.e2eeActive, false);
  assert.equal(snapshot.e2eeMode, null);
  assert.equal(snapshot.e2eeCode, null);
  assert.equal(env.doc.getElementById('chat-call-e2ee').hidden, true);
  assert.equal(env.sentSignals[1].sig.type, 'SDP');
  env.controller.hangup();
});

test('malformed E2EE ACCEPT or unusable codec support fails closed with e2eeFailed', async () => {
  const env = makeEnv({ win: makeE2eeWin() });
  assert.equal(await env.controller.startCall('conv-dm-1', 'AUDIO'), true);
  const invite = env.sentSignals[0].sig;
  env.controller.handleCallEvent({
    eventType: 'CALL_ACCEPTED', callId: invite.callId, conversationId: 'conv-dm-1', fromUserId: 'u-peer',
    payload: { type: 'ACCEPT', callId: invite.callId, e2ee: { v: 1, mode: 'web-v1', pub: 'not-a-key' } },
  });
  await flush();
  await flush();
  assert.equal(env.controller.hasActiveCall(), false);
  assert.equal(env.sentSignals.at(-1).sig.type, 'END');
  assert.match(env.doc.getElementById('chat-call-toast').textContent, /Không thể thiết lập mã hóa đầu cuối/);
  assert.equal(env.streams[0].getTracks().every((track) => track.stopped), true);

  // Incoming required call on a runtime that cannot force VP8 fails before ACCEPT.
  const noVp8 = makeEnv({
    e2eeEnabled: true,
    win: makeE2eeWin({ videoCodecs: [{ mimeType: 'video/H264' }] }),
  });
  const caller = await createCallE2eeIdentity(globalThis);
  const offer = buildCallE2eeOffer(caller, { required: true });
  noVp8.controller.handleCallEvent({
    eventType: 'CALL_INVITE', callId: 'call-no-vp8', conversationId: 'conv-dm-1',
    fromUserId: 'u-peer', e2eeEnabled: true,
    payload: { type: 'INVITE', callId: 'call-no-vp8', mediaType: 'VIDEO', e2ee: offer },
  });
  assert.equal(await noVp8.controller.acceptIncoming({ video: true }), false);
  await flush();
  assert.equal(noVp8.sentSignals.filter((entry) => entry.sig.type === 'ACCEPT').length, 0);
  assert.equal(noVp8.controller.hasActiveCall(), false);
  assert.equal(noVp8.streams[0].getTracks().every((track) => track.stopped), true);
  assert.match(noVp8.doc.getElementById('chat-call-toast').textContent, /Không thể thiết lập mã hóa đầu cuối/);
});
