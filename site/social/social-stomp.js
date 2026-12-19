const PRODUCTION_WS_URL = 'wss://api.nexachat.io.vn/ws';
const RECONNECT_DELAYS_MS = [1500, 3000, 6000, 12000, 20000];
const DEFAULT_HEARTBEAT_MS = 10000;
const SERVER_WATCHDOG_MS = DEFAULT_HEARTBEAT_MS * 3;
// Bound both WebSocket opening and the STOMP CONNECTED acknowledgement.
const HANDSHAKE_TIMEOUT_MS = 20000;

function escapeHeader(value) {
  return String(value)
    .replaceAll('\\', '\\\\')
    .replaceAll('\r', '\\r')
    .replaceAll('\n', '\\n')
    .replaceAll(':', '\\c');
}

const UNESCAPE_MAP = {
  '\\': '\\',
  c: ':',
  r: '\r',
  n: '\n',
};

function unescapeHeader(value) {
  return String(value).replace(/\\([\\crn])/g, (_, ch) => UNESCAPE_MAP[ch] ?? ch);
}

export function encodeStompFrame(command, headers = {}, body = '') {
  const lines = [String(command)];
  for (const [key, value] of Object.entries(headers)) {
    if (value !== undefined && value !== null) {
      lines.push(`${escapeHeader(key)}:${escapeHeader(value)}`);
    }
  }
  const textBody = typeof body === 'string' ? body : JSON.stringify(body);
  return `${lines.join('\n')}\n\n${textBody}\0`;
}

export function parseStompFrames(chunk, carry = '') {
  let buffer = carry + String(chunk || '');
  const frames = [];

  while (buffer.length > 0) {
    while (buffer.startsWith('\r') || buffer.startsWith('\n')) {
      buffer = buffer.slice(1);
    }
    if (!buffer.length) {
      break;
    }
    const nulIndex = buffer.indexOf('\0');
    if (nulIndex === -1) {
      break;
    }
    const rawFrame = buffer.slice(0, nulIndex);
    buffer = buffer.slice(nulIndex + 1);

    const normalized = rawFrame.replaceAll('\r\n', '\n');
    const splitIndex = normalized.indexOf('\n\n');
    const headerBlock = splitIndex === -1 ? normalized : normalized.slice(0, splitIndex);
    const body = splitIndex === -1 ? '' : normalized.slice(splitIndex + 2);
    const headerLines = headerBlock.split('\n');
    const command = (headerLines.shift() || '').trim();
    if (!command) {
      continue;
    }
    const headers = {};
    for (const line of headerLines) {
      const colon = line.indexOf(':');
      if (colon <= 0) {
        continue;
      }
      const k = unescapeHeader(line.slice(0, colon));
      const v = unescapeHeader(line.slice(colon + 1));
      if (!(k in headers)) {
        headers[k] = v;
      }
    }
    frames.push({ command, headers, body });
  }

  return { frames, rest: buffer };
}

export function resolveDefaultStompUrl(doc, loc) {
  const meta = doc?.querySelector?.('meta[name="nexachat-ws-url"]');
  const configured = meta?.getAttribute?.('content')?.trim() || '';
  if (/^wss?:\/\/[^\s]+$/i.test(configured)) {
    return configured;
  }
  if (loc?.hostname === 'nexachat.io.vn') {
    return PRODUCTION_WS_URL;
  }
  return '';
}

export function createStompClient({
  url = '',
  getAccessToken,
  WebSocketImpl = globalThis.WebSocket,
  setTimer = globalThis.setTimeout,
  clearTimer = globalThis.clearTimeout,
  setIntervalFn = globalThis.setInterval,
  clearIntervalFn = globalThis.clearInterval,
  onConnected,
  onDisconnected,
  onConnectError,
  onInboxEvent,
  onTopicEvent,
  onPresenceEvent,
  onActivityEvent,
  onCallEvent,
  onErrorEvent,
} = {}) {
  let socket = null;
  let active = false;
  let connected = false;
  let carry = '';
  let heartbeatTimer = null;
  let handshakeTimer = null;
  let lastServerActivityAt = 0;
  let reconnectTimer = null;
  let reconnectAttempt = 0;
  let subSeq = 0;
  let topicSubId = null;
  let topicDest = null;
  let wantedTopicConvId = null;
  const fixedSubs = new Map();

  function stopHandshakeTimer() {
    if (handshakeTimer !== null) {
      clearTimer(handshakeTimer);
      handshakeTimer = null;
    }
  }

  function stopTimers() {
    stopHandshakeTimer();
    if (heartbeatTimer) {
      clearIntervalFn(heartbeatTimer);
      heartbeatTimer = null;
    }
    if (reconnectTimer) {
      clearTimer(reconnectTimer);
      reconnectTimer = null;
    }
  }

  function sendRaw(frame) {
    if (!socket || socket.readyState !== 1) {
      return false;
    }
    try {
      socket.send(frame);
      return true;
    } catch {
      return false;
    }
  }

  function subscribeFixed() {
    fixedSubs.clear();
    const routes = [
      ['/user/queue/inbox', onInboxEvent],
      ['/user/queue/presence', onPresenceEvent],
      ['/user/queue/activity', onActivityEvent],
      ['/user/queue/calls', onCallEvent],
      ['/user/queue/errors', onErrorEvent],
    ];
    for (const [destination, handler] of routes) {
      const id = `sub-${++subSeq}`;
      fixedSubs.set(id, { destination, handler });
      sendRaw(encodeStompFrame('SUBSCRIBE', { id, destination }));
    }
  }

  function syncTopicSubscription() {
    const desiredDest = wantedTopicConvId ? `/topic/conversations.${wantedTopicConvId}` : null;
    if (topicDest === desiredDest) {
      return;
    }
    if (topicSubId) {
      sendRaw(encodeStompFrame('UNSUBSCRIBE', { id: topicSubId }));
      topicSubId = null;
      topicDest = null;
    }
    if (connected && desiredDest) {
      topicSubId = `sub-${++subSeq}`;
      topicDest = desiredDest;
      sendRaw(encodeStompFrame('SUBSCRIBE', { id: topicSubId, destination: desiredDest }));
    }
  }

  function handleMessageFrame(frame) {
    const subId = frame.headers.subscription;
    let envelope = null;
    if (frame.body) {
      try {
        envelope = JSON.parse(frame.body);
      } catch {
        return;
      }
    }
    if (!envelope || typeof envelope !== 'object') {
      return;
    }
    if (subId && subId === topicSubId) {
      onTopicEvent?.(envelope);
      return;
    }
    const entry = subId ? fixedSubs.get(subId) : null;
    entry?.handler?.(envelope);
  }

  function handleClose() {
    stopHandshakeTimer();
    const wasConnected = connected;
    connected = false;
    topicSubId = null;
    topicDest = null;
    fixedSubs.clear();
    if (heartbeatTimer) {
      clearIntervalFn(heartbeatTimer);
      heartbeatTimer = null;
    }
    socket = null;
    if (wasConnected) {
      onDisconnected?.();
    } else {
      onConnectError?.();
    }
    if (active) {
      scheduleReconnect();
    }
  }

  function scheduleReconnect() {
    if (!active || reconnectTimer) {
      return;
    }
    const idx = Math.min(reconnectAttempt, RECONNECT_DELAYS_MS.length - 1);
    const delay = RECONNECT_DELAYS_MS[idx];
    reconnectAttempt += 1;
    reconnectTimer = setTimer(() => {
      reconnectTimer = null;
      if (active) {
        openSocket();
      }
    }, delay);
  }

  function openSocket() {
    if (!active || !url || typeof WebSocketImpl !== 'function') {
      return;
    }
    const token = typeof getAccessToken === 'function' ? getAccessToken() : null;
    if (!token) {
      onConnectError?.();
      scheduleReconnect();
      return;
    }
    try {
      socket = new WebSocketImpl(url);
    } catch {
      onConnectError?.();
      scheduleReconnect();
      return;
    }
    carry = '';
    const attemptSocket = socket;
    socket.onopen = () => {
      if (!active || socket !== attemptSocket) return;

      const currentToken = typeof getAccessToken === 'function' ? getAccessToken() : token;
      if (!active || !currentToken) {
        disconnect();
        return;
      }
      let hostHeader = 'api.nexachat.io.vn';
      try {
        hostHeader = new URL(url).host || hostHeader;
      } catch {
        // Keep default host header if URL parsing is unavailable.
      }
      sendRaw(encodeStompFrame('CONNECT', {
        'accept-version': '1.2',
        host: hostHeader,
        'heart-beat': `${DEFAULT_HEARTBEAT_MS},${DEFAULT_HEARTBEAT_MS}`,
        Authorization: `Bearer ${currentToken}`,
      }));
    };
    socket.onmessage = (event) => {
      if (!active || socket !== attemptSocket) return;
      lastServerActivityAt = Date.now();
      const parsed = parseStompFrames(event?.data || '', carry);
      carry = parsed.rest;
      for (const frame of parsed.frames) {
        if (!active || socket !== attemptSocket) break;
        if (frame.command === 'CONNECTED') {
          stopHandshakeTimer();
          connected = true;
          reconnectAttempt = 0;
          lastServerActivityAt = Date.now();
          if (heartbeatTimer) {
            clearIntervalFn(heartbeatTimer);
          }
          heartbeatTimer = setIntervalFn(() => {
            if (Date.now() - lastServerActivityAt > SERVER_WATCHDOG_MS) {
              const stale = attemptSocket;
              socket = null;
              stale.onmessage = null;
              stale.onerror = null;
              stale.onclose = null;
              try {
                stale.close?.();
              } catch {
                // Ignore transport errors when tearing down a stalled socket.
              }
              handleClose();
              return;
            }
            sendRaw('\n');
          }, DEFAULT_HEARTBEAT_MS);
          subscribeFixed();
          syncTopicSubscription();
          onConnected?.();
        } else if (frame.command === 'MESSAGE') {
          handleMessageFrame(frame);
        } else if (frame.command === 'ERROR') {
          attemptSocket.close?.();
        }
      }
    };
    socket.onerror = () => {
      // onclose drives reconnection cleanly.
    };
    socket.onclose = () => {
      if (socket === attemptSocket) handleClose();
    };
    handshakeTimer = setTimer(() => {
      if (!active || socket !== attemptSocket || connected) return;
      // Retire this attempt even if closing the transport never emits onclose.
      // Its late callbacks must not reset a replacement connection.
      socket = null;
      try {
        attemptSocket.close?.();
      } catch {
        // Retry even if transport teardown failed.
      }
      handleClose();
    }, HANDSHAKE_TIMEOUT_MS);
  }

  function connect() {
    if (!url || typeof WebSocketImpl !== 'function') {
      return false;
    }
    if (active && socket) {
      return true;
    }
    active = true;
    stopTimers();
    openSocket();
    return true;
  }

  function disconnect() {
    active = false;
    const wasConnected = connected;
    connected = false;
    wantedTopicConvId = null;
    topicSubId = null;
    topicDest = null;
    fixedSubs.clear();
    stopTimers();
    if (socket) {
      try {
        if (socket.readyState === 1) {
          sendRaw(encodeStompFrame('DISCONNECT', {}));
        }
        socket.onopen = null;
        socket.onmessage = null;
        socket.onerror = null;
        socket.onclose = null;
        socket.close?.();
      } catch {
        // Ignore close errors on teardown.
      }
      socket = null;
    }
    if (wasConnected) {
      onDisconnected?.();
    }
  }

  function subscribeConversation(conversationId) {
    wantedTopicConvId = conversationId || null;
    if (connected) {
      syncTopicSubscription();
    }
  }

  function unsubscribeConversation() {
    subscribeConversation(null);
  }

  function sendTyping(conversationId, typing) {
    if (!connected || !conversationId) {
      return false;
    }
    return sendRaw(encodeStompFrame(
      'SEND',
      {
        destination: `/app/conversations/${conversationId}/typing`,
        'content-type': 'application/json',
      },
      JSON.stringify({ typing: Boolean(typing) })
    ));
  }

  function sendRead(conversationId, upToSeq) {
    if (!connected || !conversationId || !Number.isFinite(upToSeq)) {
      return false;
    }
    return sendRaw(encodeStompFrame(
      'SEND',
      {
        destination: `/app/conversations/${conversationId}/read`,
        'content-type': 'application/json',
      },
      JSON.stringify({ upToSeq })
    ));
  }

  function sendDelivered(conversationId, upToSeq) {
    if (!connected || !conversationId || !Number.isFinite(upToSeq)) {
      return false;
    }
    return sendRaw(encodeStompFrame(
      'SEND',
      {
        destination: `/app/conversations/${conversationId}/delivered`,
        'content-type': 'application/json',
      },
      JSON.stringify({ upToSeq })
    ));
  }

  function sendCallSignal(conversationId, signal) {
    if (!connected || !conversationId || !signal || !signal.type || !signal.callId) {
      return false;
    }
    return sendRaw(encodeStompFrame(
      'SEND',
      {
        destination: `/app/calls/${conversationId}/signal`,
        'content-type': 'application/json',
      },
      JSON.stringify(signal)
    ));
  }

  return {
    connect,
    disconnect,
    subscribeConversation,
    unsubscribeConversation,
    sendTyping,
    sendRead,
    sendDelivered,
    sendCallSignal,
    isConnected: () => connected,
  };
}
