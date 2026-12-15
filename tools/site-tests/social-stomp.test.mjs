import test from 'node:test';
import assert from 'node:assert/strict';
import {
  createStompClient,
  encodeStompFrame,
  parseStompFrames,
  resolveDefaultStompUrl,
} from '../../site/social/social-stomp.js';

test('encodeStompFrame and parseStompFrames round-trip headers, escaped delimiters, and split chunks', () => {
  const frameA = encodeStompFrame('MESSAGE', {
    subscription: 'sub-1',
    destination: '/topic/conversations.abc',
    'x-meta': 'a:b\\c\nd',
  }, { ok: true });
  const frameB = encodeStompFrame('CONNECTED', { version: '1.2', 'heart-beat': '10000,10000' }, '');

  const combined = `\n${frameA}${frameB}`;
  const mid = combined.indexOf('\0') + 3;

  const first = parseStompFrames(combined.slice(0, mid), '');
  assert.equal(first.frames.length >= 1, true);
  const second = parseStompFrames(combined.slice(mid), first.rest);
  const all = [...first.frames, ...second.frames];

  assert.equal(all.length, 2);
  assert.equal(all[0].command, 'MESSAGE');
  assert.equal(all[0].headers['x-meta'], 'a:b\\c\nd');
  assert.deepEqual(JSON.parse(all[0].body), { ok: true });
  assert.equal(all[1].command, 'CONNECTED');
  assert.equal(all[1].headers.version, '1.2');
});

test('resolveDefaultStompUrl prefers explicit meta tag and defaults to production host on nexachat.io.vn', () => {
  const withMeta = {
    querySelector: (sel) => (sel === 'meta[name="nexachat-ws-url"]'
      ? { getAttribute: () => 'wss://staging.nexachat.io.vn/ws' }
      : null),
  };
  assert.equal(resolveDefaultStompUrl(withMeta, { hostname: 'localhost' }), 'wss://staging.nexachat.io.vn/ws');
  assert.equal(resolveDefaultStompUrl(null, { hostname: 'nexachat.io.vn' }), 'wss://api.nexachat.io.vn/ws');
  assert.equal(resolveDefaultStompUrl(null, { hostname: 'localhost' }), '');
});

test('createStompClient sends Bearer token in CONNECT, subscribes fixed queues + active topic, and routes events', () => {
  const sockets = [];
  class MockWebSocket {
    constructor(url) {
      this.url = url;
      this.readyState = 0;
      this.sent = [];
      sockets.push(this);
    }
    send(data) {
      this.sent.push(data);
    }
    close() {
      this.readyState = 3;
      this.onclose?.();
    }
  }

  let connectedCount = 0;
  let disconnectedCount = 0;
  const inboxEvents = [];
  const topicEvents = [];
  const presenceEvents = [];
  const timers = [];

  const stomp = createStompClient({
    url: 'wss://api.nexachat.io.vn/ws',
    getAccessToken: () => 'access-jwt-123',
    WebSocketImpl: MockWebSocket,
    setTimer: (fn, ms) => {
      const id = timers.length + 1;
      timers.push({ id, fn, ms, cleared: false });
      return id;
    },
    clearTimer: (id) => {
      const entry = timers.find((t) => t.id === id);
      if (entry) entry.cleared = true;
    },
    setIntervalFn: () => 99,
    clearIntervalFn: () => {},
    onConnected: () => { connectedCount += 1; },
    onDisconnected: () => { disconnectedCount += 1; },
    onInboxEvent: (ev) => inboxEvents.push(ev),
    onTopicEvent: (ev) => topicEvents.push(ev),
    onPresenceEvent: (ev) => presenceEvents.push(ev),
  });

  assert.equal(stomp.connect(), true);
  assert.equal(sockets.length, 1);
  const ws = sockets[0];
  ws.readyState = 1;
  ws.onopen();

  const connectFrame = parseStompFrames(ws.sent[0]).frames[0];
  assert.equal(connectFrame.command, 'CONNECT');
  assert.equal(connectFrame.headers.Authorization, 'Bearer access-jwt-123');
  assert.equal(connectFrame.headers.host, 'api.nexachat.io.vn');

  stomp.subscribeConversation('conv-1');
  ws.onmessage({ data: encodeStompFrame('CONNECTED', { version: '1.2' }, '') });
  assert.equal(connectedCount, 1);
  assert.equal(stomp.isConnected(), true);

  const subFrames = ws.sent.slice(1).map((raw) => parseStompFrames(raw).frames[0]);
  const byDest = new Map(subFrames.map((f) => [f.headers.destination, f.headers.id]));
  assert.ok(byDest.has('/user/queue/inbox'));
  assert.ok(byDest.has('/user/queue/presence'));
  assert.ok(byDest.has('/topic/conversations.conv-1'));

  ws.onmessage({
    data: encodeStompFrame('MESSAGE', { subscription: byDest.get('/user/queue/inbox') }, { eventType: 'MESSAGE_CREATED', conversationId: 'conv-1' }),
  });
  ws.onmessage({
    data: encodeStompFrame('MESSAGE', { subscription: byDest.get('/user/queue/presence') }, { eventType: 'USER_ONLINE', payload: { userId: 'u2' } }),
  });
  ws.onmessage({
    data: encodeStompFrame('MESSAGE', { subscription: byDest.get('/topic/conversations.conv-1') }, { eventType: 'USER_TYPING', conversationId: 'conv-1', payload: { userId: 'u2' } }),
  });

  assert.equal(inboxEvents.length, 1);
  assert.equal(presenceEvents.length, 1);
  assert.equal(topicEvents.length, 1);

  assert.equal(stomp.sendTyping('conv-1', true), true);
  assert.equal(stomp.sendRead('conv-1', 12), true);
  assert.equal(stomp.sendDelivered('conv-1', 12), true);
  const outbound = ws.sent.slice(-3).map((raw) => parseStompFrames(raw).frames[0]);
  assert.equal(outbound[0].headers.destination, '/app/conversations/conv-1/typing');
  assert.deepEqual(JSON.parse(outbound[0].body), { typing: true });
  assert.equal(outbound[1].headers.destination, '/app/conversations/conv-1/read');
  assert.deepEqual(JSON.parse(outbound[1].body), { upToSeq: 12 });
  assert.equal(outbound[2].headers.destination, '/app/conversations/conv-1/delivered');

  ws.close();
  assert.equal(disconnectedCount, 1);
  assert.equal(stomp.isConnected(), false);
  assert.equal(timers.some((t) => !t.cleared && t.ms === 1500), true);

  stomp.disconnect();
  assert.equal(timers.every((t) => t.cleared), true);
});

test('createStompClient fires onConnectError instead of onDisconnected when handshake fails before CONNECTED', () => {
  const sockets = [];
  class MockWebSocket {
    constructor(url) {
      this.url = url;
      this.readyState = 0;
      this.sent = [];
      sockets.push(this);
    }
    send(data) {
      this.sent.push(data);
    }
    close() {
      this.readyState = 3;
      this.onclose?.();
    }
  }

  let disconnectedCount = 0;
  let connectErrorCount = 0;
  const timers = [];

  const stomp = createStompClient({
    url: 'wss://api.nexachat.io.vn/ws',
    getAccessToken: () => 'expired-jwt',
    WebSocketImpl: MockWebSocket,
    setTimer: (fn, ms) => {
      const id = timers.length + 1;
      timers.push({ id, fn, ms, cleared: false });
      return id;
    },
    clearTimer: (id) => {
      const entry = timers.find((t) => t.id === id);
      if (entry) entry.cleared = true;
    },
    setIntervalFn: () => 99,
    clearIntervalFn: () => {},
    onDisconnected: () => { disconnectedCount += 1; },
    onConnectError: () => { connectErrorCount += 1; },
  });

  assert.equal(stomp.connect(), true);
  sockets[0].readyState = 1;
  sockets[0].onopen();
  sockets[0].onmessage({ data: encodeStompFrame('ERROR', { message: 'Unauthorized' }, '') });

  assert.equal(disconnectedCount, 0);
  assert.equal(connectErrorCount, 1);
  assert.equal(timers.some((t) => !t.cleared && t.ms === 1500), true);
  stomp.disconnect();
  assert.equal(connectErrorCount, 1);
});

function handshakeFixture() {
  const sockets = [];
  const timers = new Map();
  let now = 0;
  let sequence = 0;
  let connectedCount = 0;
  let errorCount = 0;
  let disconnectedCount = 0;
  class AsyncCloseSocket {
    constructor() {
      this.readyState = 0;
      this.sent = [];
      this.closeCount = 0;
      sockets.push(this);
    }
    send(frame) {
      this.sent.push(frame);
    }
    close() {
      // The browser delivers the close event asynchronously.
      this.closeCount += 1;
      this.readyState = 2;
    }
    open() {
      this.readyState = 1;
      this.onopen?.();
    }
    connected() {
      this.onmessage?.({ data: encodeStompFrame('CONNECTED', { version: '1.2' }) });
    }
  }
  const stomp = createStompClient({
    url: 'wss://example.test/ws',
    getAccessToken: () => 'fixture-token',
    WebSocketImpl: AsyncCloseSocket,
    setTimer: (callback, ms) => {
      const id = ++sequence;
      timers.set(id, { callback, deadline: now + ms });
      return id;
    },
    clearTimer: (id) => timers.delete(id),
    setIntervalFn: () => 99,
    clearIntervalFn: () => {},
    onConnected: () => { connectedCount += 1; },
    onConnectError: () => { errorCount += 1; },
    onDisconnected: () => { disconnectedCount += 1; },
  });
  const advance = (ms) => {
    const target = now + ms;
    for (;;) {
      const next = [...timers.entries()].sort((a, b) => a[1].deadline - b[1].deadline)[0];
      if (!next || next[1].deadline > target) break;
      now = next[1].deadline;
      timers.delete(next[0]);
      next[1].callback();
    }
    now = target;
  };
  return {
    stomp, sockets, advance,
    counts: () => ({ connectedCount, errorCount, disconnectedCount }),
  };
}

for (const opens of [false, true]) {
  test(`STOMP retries if transport never ${opens ? 'receives CONNECTED' : 'opens'}`, () => {
    const { stomp, sockets, advance, counts } = handshakeFixture();
    try {
      stomp.connect();
      const oldSocket = sockets[0];
      const oldClose = oldSocket.onclose;
      const oldMessage = oldSocket.onmessage;
      if (opens) oldSocket.open();

      // Neither CONNECTED nor close arrives. The client must recover itself,
      // not remain permanently in HTTP fallback for a stuck transport.
      advance(20_000);
      assert.deepEqual(counts(), { connectedCount: 0, errorCount: 1, disconnectedCount: 0 });
      assert.equal(oldSocket.closeCount, 1);
      assert.equal(stomp.isConnected(), false);
      advance(1_500);
      assert.equal(sockets.length, 2);
      sockets[1].open();
      sockets[1].connected();
      assert.equal(stomp.isConnected(), true);

      // A delayed old close or frame must not tear down the healthy replacement.
      oldClose?.();
      oldMessage?.({ data: encodeStompFrame('ERROR', { message: 'late frame' }) });
      advance(25_000);
      assert.equal(stomp.isConnected(), true);
      assert.equal(sockets[1].closeCount, 0);
      assert.equal(sockets.length, 2);
      assert.deepEqual(counts(), { connectedCount: 1, errorCount: 1, disconnectedCount: 0 });
    } finally {
      stomp.disconnect();
    }
  });
}

test('healthy handshake and explicit disconnect cancel the STOMP deadline', () => {
  const { stomp, sockets, advance, counts } = handshakeFixture();
  stomp.connect();
  sockets[0].open();
  advance(5_000);
  sockets[0].connected();
  advance(30_000);
  assert.equal(stomp.isConnected(), true);
  assert.equal(sockets[0].closeCount, 0);
  stomp.disconnect();

  stomp.connect();
  sockets[1].open();
  stomp.disconnect();
  advance(60_000);
  assert.equal(sockets.length, 2);
  assert.deepEqual(counts(), { connectedCount: 1, errorCount: 0, disconnectedCount: 1 });
});

test('heartbeat watchdog closes stalled socket when server activity stops', () => {
  let currentInterval = null;
  let clock = 1000;
  const origNow = Date.now;
  Date.now = () => clock;
  try {
    const sockets = [];
    class MockWs {
      constructor() { this.readyState = 1; this.closed = 0; sockets.push(this); }
      send() {}
      close() { this.closed += 1; this.readyState = 3; this.onclose?.(); }
    }
    const stomp = createStompClient({
      url: 'wss://api.nexachat.io.vn/ws',
      getAccessToken: () => 'tok',
      WebSocketImpl: MockWs,
      setIntervalFn: (fn) => { currentInterval = fn; return 1; },
      clearIntervalFn: () => { currentInterval = null; },
    });
    stomp.connect();
    sockets[0].onopen();
    sockets[0].onmessage({ data: encodeStompFrame('CONNECTED', { version: '1.2' }, '') });
    assert.ok(currentInterval);
    clock += 35_000;
    currentInterval();
    assert.equal(sockets[0].closed, 1);
    stomp.disconnect();
  } finally {
    Date.now = origNow;
  }
});

test('heartbeat watchdog retires half-open socket without onclose and triggers reconnect immediately', () => {
  let currentInterval = null;
  let reconnectDelay = null;
  let disconnectEvents = 0;
  let clock = 1000;
  const origNow = Date.now;
  Date.now = () => clock;
  try {
    const sockets = [];
    class HalfOpenWs {
      constructor() { this.readyState = 1; this.closed = 0; sockets.push(this); }
      send() {}
      // Simulates a half-open TCP socket where close() never emits onclose.
      close() { this.closed += 1; }
    }
    const stomp = createStompClient({
      url: 'wss://api.nexachat.io.vn/ws',
      getAccessToken: () => 'tok',
      WebSocketImpl: HalfOpenWs,
      setIntervalFn: (fn) => { currentInterval = fn; return 1; },
      clearIntervalFn: () => { currentInterval = null; },
      setTimer: (_fn, ms) => { reconnectDelay = ms; return 2; },
      clearTimer: () => {},
      onDisconnected: () => { disconnectEvents += 1; },
    });
    stomp.connect();
    sockets[0].onopen();
    sockets[0].onmessage({ data: encodeStompFrame('CONNECTED', { version: '1.2' }, '') });
    const orphanOnClose = sockets[0].onclose;
    assert.equal(stomp.isConnected(), true);

    clock += 35_000;
    currentInterval();

    assert.equal(sockets[0].closed, 1);
    assert.equal(stomp.isConnected(), false);
    assert.equal(disconnectEvents, 1);
    assert.equal(sockets[0].onclose, null);
    assert.ok(reconnectDelay !== null && reconnectDelay > 0);
    stomp.disconnect();
  } finally {
    Date.now = origNow;
  }
});

test('createStompClient subscribes /user/queue/calls and /user/queue/errors and sends call signals', () => {
  const sent = [];
  const callEvents = [];
  const errorEvents = [];
  class CallSocket {
    constructor() { this.readyState = 1; }
    send(frame) { sent.push(frame); }
    close() { this.readyState = 3; }
  }
  let sock = null;
  const stomp = createStompClient({
    url: 'wss://api.nexachat.io.vn/ws',
    getAccessToken: () => 'tok-call',
    WebSocketImpl: class extends CallSocket {
      constructor() { super(); sock = this; }
    },
    onCallEvent: (ev) => callEvents.push(ev),
    onErrorEvent: (err) => errorEvents.push(err),
  });
  stomp.connect();
  sock.onopen();
  sock.onmessage({ data: encodeStompFrame('CONNECTED', { version: '1.2' }, '') });

  const subs = sent
    .map((raw) => parseStompFrames(raw).frames[0])
    .filter((f) => f && f.command === 'SUBSCRIBE');
  const callsSub = subs.find((f) => f.headers.destination === '/user/queue/calls');
  const errSub = subs.find((f) => f.headers.destination === '/user/queue/errors');
  assert.ok(callsSub, 'must subscribe /user/queue/calls');
  assert.ok(errSub, 'must subscribe /user/queue/errors');

  sock.onmessage({
    data: encodeStompFrame('MESSAGE', { subscription: callsSub.headers.id }, JSON.stringify({ eventType: 'CALL_INVITE', callId: 'c1' })),
  });
  sock.onmessage({
    data: encodeStompFrame('MESSAGE', { subscription: errSub.headers.id }, JSON.stringify({ code: 'CALL_BUSY', callId: 'c1' })),
  });
  assert.deepEqual(callEvents, [{ eventType: 'CALL_INVITE', callId: 'c1' }]);
  assert.deepEqual(errorEvents, [{ code: 'CALL_BUSY', callId: 'c1' }]);

  const ok = stomp.sendCallSignal('conv-1', { type: 'INVITE', callId: 'c1', mediaType: 'VIDEO' });
  assert.equal(ok, true);
  const sigFrame = parseStompFrames(sent.at(-1)).frames[0];
  assert.equal(sigFrame.command, 'SEND');
  assert.equal(sigFrame.headers.destination, '/app/calls/conv-1/signal');
  assert.deepEqual(JSON.parse(sigFrame.body), { type: 'INVITE', callId: 'c1', mediaType: 'VIDEO' });
  stomp.disconnect();
});
