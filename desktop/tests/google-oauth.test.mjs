import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const { createDesktopGoogleOAuthManager, STATE_PATTERN } = require('../google-oauth.js');

// Desktop opens the web start marker first; decode the Google URL it replaces itself with.
function openedGoogleAuthUrl(openedUrl) {
  const start = new URL(openedUrl);
  assert.equal(start.origin, 'https://nexachat.io.vn');
  assert.equal(start.pathname, '/social/');
  assert.ok(start.hash.startsWith('#nexachat-desktop-oauth='), `expected start marker, got ${start.hash}`);
  const encoded = start.hash.slice('#nexachat-desktop-oauth='.length);
  return new URL(Buffer.from(encoded, 'base64url').toString('utf8'));
}

function requestJsonOrText(url, options = {}) {
  return new Promise((resolve, reject) => {
    const parsed = new URL(url);
    const req = http.request({
      hostname: parsed.hostname,
      port: parsed.port,
      path: `${parsed.pathname}${parsed.search}`,
      method: options.method || 'GET',
      headers: options.headers || {},
    }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => {
        resolve({
          status: res.statusCode,
          headers: res.headers,
          body: Buffer.concat(chunks).toString('utf8'),
        });
      });
    });
    req.on('error', reject);
    if (options.body) req.write(options.body);
    req.end();
  });
}

test('Desktop loopback Google OAuth completes end-to-end, enforces host/origin/state, and closes server', async () => {
  let openedUrl = '';
  let focused = 0;
  const manager = createDesktopGoogleOAuthManager({
    openExternal: async (url) => {
      openedUrl = url;
    },
    isAllowedRedirectUri: (uri) => uri === 'https://nexachat.io.vn/social/',
    getLocale: () => 'vi-VN',
    onFocusWindow: () => {
      focused += 1;
    },
    timeoutMs: 5000,
  });

  const tokenPromise = manager.acquireGoogleOidcToken({
    clientId: 'web-client.apps.googleusercontent.com',
    nonce: 'nonce-123',
    redirectUri: 'https://nexachat.io.vn/social/',
  });

  // Wait briefly for ephemeral loopback server to openExternal.
  for (let i = 0; i < 40 && !openedUrl; i += 1) {
    await new Promise((r) => setTimeout(r, 15));
  }
  const authUrl = openedGoogleAuthUrl(openedUrl);
  assert.equal(authUrl.origin, 'https://accounts.google.com');
  assert.equal(authUrl.pathname, '/o/oauth2/v2/auth');
  const authParams = authUrl.searchParams;
  assert.equal(authParams.get('redirect_uri'), 'https://nexachat.io.vn/social/');
  assert.equal(authParams.get('nonce'), 'nonce-123');
  const state = authParams.get('state');
  const match = STATE_PATTERN.exec(state);
  assert.ok(match, `unexpected state format: ${state}`);
  const port = Number(match[1]);
  const origin = `http://127.0.0.1:${port}`;

  // 1. Callback page serves strict CSP and Vietnamese copy without leaking secrets.
  const cbRes = await requestJsonOrText(`${origin}/oauth/callback`);
  assert.equal(cbRes.status, 200);
  assert.match(cbRes.headers['content-security-policy'], /default-src 'none'/);
  assert.match(cbRes.headers['cache-control'], /no-store/);
  assert.match(cbRes.body, /NexaChat Desktop/);

  // 2. Host header mismatch is rejected (DNS rebinding guard).
  const badHostRes = await requestJsonOrText(`${origin}/oauth/callback`, {
    headers: { Host: 'evil.example.com' },
  });
  assert.equal(badHostRes.status, 403);

  // 3. Cross-origin POST to /oauth/complete is rejected.
  const badOriginRes = await requestJsonOrText(`${origin}/oauth/complete`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Origin: 'https://evil.example.com' },
    body: JSON.stringify({ state, idToken: 'bad' }),
  });
  assert.equal(badOriginRes.status, 403);

  // 4. Forged state is rejected.
  const badStateRes = await requestJsonOrText(`${origin}/oauth/complete`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Origin: origin },
    body: JSON.stringify({ state: 'desk.1234.0000', idToken: 'bad' }),
  });
  assert.equal(badStateRes.status, 403);

  // 5. Valid loopback handoff resolves token, focuses window, and shuts down server.
  const okRes = await requestJsonOrText(`${origin}/oauth/complete`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Origin: origin },
    body: JSON.stringify({ state, idToken: 'valid-id-token-jwt' }),
  });
  assert.equal(okRes.status, 200);
  const resolvedToken = await tokenPromise;
  assert.equal(resolvedToken, 'valid-id-token-jwt');
  assert.equal(focused, 1);
  assert.equal(manager.hasActive(), false);
});

test('Desktop loopback OAuth rejects foreign redirectUri and cancels prior in-flight flow', async () => {
  const manager = createDesktopGoogleOAuthManager({
    openExternal: async () => {},
    isAllowedRedirectUri: (uri) => uri === 'https://nexachat.io.vn/social/',
    timeoutMs: 5000,
  });

  await assert.rejects(
    manager.acquireGoogleOidcToken({
      clientId: 'cid',
      nonce: 'n1',
      redirectUri: 'https://evil.example/social/',
    }),
    /GOOGLE_UNAVAILABLE/,
  );

  const first = manager.acquireGoogleOidcToken({
    clientId: 'cid',
    nonce: 'n1',
    redirectUri: 'https://nexachat.io.vn/social/',
  });
  await new Promise((r) => setTimeout(r, 30));
  const second = manager.acquireGoogleOidcToken({
    clientId: 'cid',
    nonce: 'n2',
    redirectUri: 'https://nexachat.io.vn/social/',
  });
  await assert.rejects(first, /GOOGLE_CANCELLED/);
  manager.cancelActive('GOOGLE_CANCELLED');
  await assert.rejects(second, /GOOGLE_CANCELLED/);
});

test('loopback server rejects malformed request URL with 400 and missing Origin on POST with 403', async () => {  const manager = createDesktopGoogleOAuthManager({
    openExternal: async () => {},
    focusMainWindow: () => {},
    getLocale: () => 'en',
  });
  let capturedUrl = '';
  const pending = manager.acquireGoogleOidcToken({
    clientId: '12345.apps.googleusercontent.com',
    nonce: 'b'.repeat(64),
    redirectUri: 'https://nexachat.io.vn/social/',
    timeoutMs: 5000,
  });

  // Override openExternal cleanly by creating another manager where openExternal triggers raw socket probes.
  manager.cancelActive('GOOGLE_CANCELLED');
  await assert.rejects(pending, /GOOGLE_CANCELLED/);

  const net = await import('node:net');
  const http = await import('node:http');
  const probeManager = createDesktopGoogleOAuthManager({
    openExternal: async (url) => {
      capturedUrl = url;
    },
    isAllowedRedirectUri: (uri) => uri === 'https://nexachat.io.vn/social/',
    focusMainWindow: () => {},
    getLocale: () => 'en',
    timeoutMs: 5000,
  });
  const flow = probeManager.acquireGoogleOidcToken({
    clientId: '12345.apps.googleusercontent.com',
    nonce: 'c'.repeat(64),
    redirectUri: 'https://nexachat.io.vn/social/',
  });

  try {
    for (let i = 0; i < 40 && !capturedUrl; i++) {
      await new Promise((r) => setTimeout(r, 10));
    }
    const state = openedGoogleAuthUrl(capturedUrl).searchParams.get('state');
    const port = Number(STATE_PATTERN.exec(state)[1]);

    const rawResp = await new Promise((resolve, reject) => {
      const sock = net.connect(port, '127.0.0.1', () => {
        sock.write(`GET //[ HTTP/1.1\r\nHost: 127.0.0.1:${port}\r\nConnection: close\r\n\r\n`);
      });
      let data = '';
      sock.on('data', (chunk) => { data += chunk.toString('utf8'); });
      sock.on('end', () => resolve(data));
      sock.on('error', reject);
    });
    assert.match(rawResp, /^HTTP\/1\.[01] 400 /);

    const postNoOrigin = await new Promise((resolve, reject) => {
      const req = http.request({
        hostname: '127.0.0.1',
        port,
        path: '/oauth/complete',
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
      }, (res) => {
        res.resume();
        res.on('end', () => resolve(res.statusCode));
      });
      req.on('error', reject);
      req.end(JSON.stringify({ state: 'x', idToken: 'y' }));
    });
    assert.equal(postNoOrigin, 403);
  } finally {
    probeManager.cancelActive('GOOGLE_CANCELLED');
    await assert.rejects(flow, /GOOGLE_CANCELLED/);
  }
});

test('oversized /oauth/complete body gets a readable 413 with Connection: close (D-M2)', async () => {
  let openedUrl = '';
  const manager = createDesktopGoogleOAuthManager({
    openExternal: async (url) => {
      openedUrl = url;
    },
    isAllowedRedirectUri: (uri) => uri === 'https://nexachat.io.vn/social/',
    getLocale: () => 'en',
    timeoutMs: 5000,
  });
  const flow = manager.acquireGoogleOidcToken({
    clientId: '12345.apps.googleusercontent.com',
    nonce: 'd'.repeat(64),
    redirectUri: 'https://nexachat.io.vn/social/',
  });
  try {
    for (let i = 0; i < 40 && !openedUrl; i += 1) {
      await new Promise((r) => setTimeout(r, 10));
    }
    const state = openedGoogleAuthUrl(openedUrl).searchParams.get('state');
    const port = Number(STATE_PATTERN.exec(state)[1]);
    const origin = `http://127.0.0.1:${port}`;
    const bigPayload = JSON.stringify({ state, idToken: 'x'.repeat(20 * 1024) });
    const res = await requestJsonOrText(`${origin}/oauth/complete`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Origin: origin },
      body: bigPayload,
    });
    // The 413 must be fully readable (the old code destroyed the socket
    // before the response was flushed, so the client saw a reset).
    assert.equal(res.status, 413);
    assert.equal(res.headers.connection, 'close');
    assert.deepEqual(JSON.parse(res.body), { ok: false });
  } finally {
    manager.cancelActive('GOOGLE_CANCELLED');
    await assert.rejects(flow, /GOOGLE_CANCELLED/);
  }
});

test('successful 200 OK completion is fully readable and announces Connection: close (D-M2)', async () => {
  let openedUrl = '';
  const manager = createDesktopGoogleOAuthManager({
    openExternal: async (url) => {
      openedUrl = url;
    },
    isAllowedRedirectUri: (uri) => uri === 'https://nexachat.io.vn/social/',
    getLocale: () => 'en',
    timeoutMs: 5000,
  });
  const flow = manager.acquireGoogleOidcToken({
    clientId: '12345.apps.googleusercontent.com',
    nonce: 'e'.repeat(64),
    redirectUri: 'https://nexachat.io.vn/social/',
  });
  for (let i = 0; i < 40 && !openedUrl; i += 1) {
    await new Promise((r) => setTimeout(r, 10));
  }
  const state = openedGoogleAuthUrl(openedUrl).searchParams.get('state');
  const port = Number(STATE_PATTERN.exec(state)[1]);
  const origin = `http://127.0.0.1:${port}`;
  const res = await requestJsonOrText(`${origin}/oauth/complete`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Origin: origin },
    body: JSON.stringify({ state, idToken: 'token-abc' }),
  });
  assert.equal(res.status, 200);
  assert.equal(res.headers.connection, 'close');
  assert.deepEqual(JSON.parse(res.body), { ok: true, accepted: true, error: null });
  assert.equal(await flow, 'token-abc');
  assert.equal(manager.hasActive(), false);
});

test('a synchronous browser-launch failure rejects the flow instead of escaping as an uncaught exception', async () => {
  const manager = createDesktopGoogleOAuthManager({
    openExternal: () => {
      throw new Error('shell.openExternal failed synchronously');
    },
    isAllowedRedirectUri: (uri) => uri === 'https://nexachat.io.vn/social/',
    getLocale: () => 'en',
    timeoutMs: 5000,
  });
  await assert.rejects(
    manager.acquireGoogleOidcToken({
      clientId: '12345.apps.googleusercontent.com',
      nonce: 'g'.repeat(64),
      redirectUri: 'https://nexachat.io.vn/social/',
    }),
    /GOOGLE_UNAVAILABLE/,
  );
  assert.equal(manager.hasActive(), false);
});

test('callback page handoff reports a cancelled Google consent instead of success', async () => {
  let openedUrl = '';
  const manager = createDesktopGoogleOAuthManager({
    openExternal: async (url) => {
      openedUrl = url;
    },
    isAllowedRedirectUri: (uri) => uri === 'https://nexachat.io.vn/social/',
    getLocale: () => 'en',
    timeoutMs: 5000,
  });
  const flow = manager.acquireGoogleOidcToken({
    clientId: '12345.apps.googleusercontent.com',
    nonce: 'f'.repeat(64),
    redirectUri: 'https://nexachat.io.vn/social/',
  });
  const rejected = assert.rejects(flow, /GOOGLE_CANCELLED/);
  for (let i = 0; i < 40 && !openedUrl; i += 1) {
    await new Promise((r) => setTimeout(r, 10));
  }
  const state = openedGoogleAuthUrl(openedUrl).searchParams.get('state');
  const port = Number(STATE_PATTERN.exec(state)[1]);
  const origin = `http://127.0.0.1:${port}`;
  const res = await requestJsonOrText(`${origin}/oauth/complete`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Origin: origin },
    body: JSON.stringify({ state, idToken: '', error: 'access_denied' }),
  });
  assert.equal(res.status, 200);
  assert.deepEqual(JSON.parse(res.body), { ok: true, accepted: false, error: 'cancelled' });
  await rejected;
  assert.equal(manager.hasActive(), false);
});

test('callback handoff reports non-cancel Google errors as failures rather than user cancellation', async () => {
  let openedUrl = '';
  const manager = createDesktopGoogleOAuthManager({
    openExternal: async (url) => {
      openedUrl = url;
    },
    isAllowedRedirectUri: (uri) => uri === 'https://nexachat.io.vn/social/',
    getLocale: () => 'en',
    timeoutMs: 5000,
  });
  const flow = manager.acquireGoogleOidcToken({
    clientId: '12345.apps.googleusercontent.com',
    nonce: 'h'.repeat(64),
    redirectUri: 'https://nexachat.io.vn/social/',
  });
  const failed = assert.rejects(flow, /GOOGLE_FAILED/);
  for (let i = 0; i < 40 && !openedUrl; i += 1) {
    await new Promise((r) => setTimeout(r, 10));
  }
  const state = openedGoogleAuthUrl(openedUrl).searchParams.get('state');
  const port = Number(STATE_PATTERN.exec(state)[1]);
  const origin = `http://127.0.0.1:${port}`;
  const res = await requestJsonOrText(`${origin}/oauth/complete`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Origin: origin },
    body: JSON.stringify({ state, idToken: '', error: 'temporarily_unavailable' }),
  });
  assert.equal(res.status, 200);
  assert.deepEqual(JSON.parse(res.body), { ok: true, accepted: false, error: 'failed' });
  await failed;
  assert.equal(manager.hasActive(), false);
});

test('cancelActive returns false when idle and true when cancelling an active flow (M4)', async () => {
  const manager = createDesktopGoogleOAuthManager({
    openExternal: async () => {},
    isAllowedRedirectUri: (uri) => uri === 'https://nexachat.io.vn/social/',
    timeoutMs: 5000,
  });
  assert.equal(manager.cancelActive('GOOGLE_CANCELLED'), false);

  const flow = manager.acquireGoogleOidcToken({
    clientId: '12345.apps.googleusercontent.com',
    nonce: 'i'.repeat(64),
    redirectUri: 'https://nexachat.io.vn/social/',
  });
  const cancelled = assert.rejects(flow, /GOOGLE_CANCELLED/);
  assert.equal(manager.cancelActive('GOOGLE_CANCELLED'), true);
  assert.equal(manager.cancelActive('GOOGLE_CANCELLED'), false);
  await cancelled;
});

test('loopback /oauth/complete rejects non-string error with 400, non-object JSON with 400, and ignores non-string idToken (L6)', async () => {
  let openedUrl = '';
  const manager = createDesktopGoogleOAuthManager({
    openExternal: async (url) => {
      openedUrl = url;
    },
    isAllowedRedirectUri: (uri) => uri === 'https://nexachat.io.vn/social/',
    getLocale: () => 'en',
    timeoutMs: 5000,
  });
  const flow = manager.acquireGoogleOidcToken({
    clientId: '12345.apps.googleusercontent.com',
    nonce: 'j'.repeat(64),
    redirectUri: 'https://nexachat.io.vn/social/',
  });
  const failed = assert.rejects(flow, /GOOGLE_FAILED/);
  for (let i = 0; i < 40 && !openedUrl; i += 1) {
    await new Promise((r) => setTimeout(r, 10));
  }
  const state = openedGoogleAuthUrl(openedUrl).searchParams.get('state');
  const port = Number(STATE_PATTERN.exec(state)[1]);
  const origin = `http://127.0.0.1:${port}`;

  const arrayRes = await requestJsonOrText(`${origin}/oauth/complete`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Origin: origin },
    body: JSON.stringify([state]),
  });
  assert.equal(arrayRes.status, 400);

  const badErrorRes = await requestJsonOrText(`${origin}/oauth/complete`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Origin: origin },
    body: JSON.stringify({ state, idToken: 'ignored', error: 123 }),
  });
  assert.equal(badErrorRes.status, 400);
  assert.equal(manager.hasActive(), true, 'malformed error payload must not settle the active flow');

  const nonStringTokenRes = await requestJsonOrText(`${origin}/oauth/complete`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Origin: origin },
    body: JSON.stringify({ state, idToken: ['forged-token'], error: '' }),
  });
  assert.equal(nonStringTokenRes.status, 200);
  assert.deepEqual(JSON.parse(nonStringTokenRes.body), { ok: true, accepted: false, error: 'failed' });
  await failed;
  assert.equal(manager.hasActive(), false);
});

test('loopback HTTP handler short-circuits with 410 when session is already settled (L6)', async () => {
  const originalCreateServer = http.createServer;
  let capturedListener = null;
  http.createServer = (listener) => {
    capturedListener = listener;
    return originalCreateServer(listener);
  };
  try {
    let openedUrl = '';
    const manager = createDesktopGoogleOAuthManager({
      openExternal: async (url) => {
        openedUrl = url;
      },
      isAllowedRedirectUri: (uri) => uri === 'https://nexachat.io.vn/social/',
      timeoutMs: 5000,
    });
    const flow = manager.acquireGoogleOidcToken({
      clientId: '12345.apps.googleusercontent.com',
      nonce: 'k'.repeat(64),
      redirectUri: 'https://nexachat.io.vn/social/',
    });
    for (let i = 0; i < 40 && !openedUrl; i += 1) {
      await new Promise((r) => setTimeout(r, 10));
    }
    assert.equal(typeof capturedListener, 'function');
    assert.equal(manager.cancelActive('GOOGLE_CANCELLED'), true);
    await assert.rejects(flow, /GOOGLE_CANCELLED/);

    let status = null;
    let headers = null;
    let body = '';
    capturedListener(
      { method: 'POST', url: '/oauth/complete', headers: {} },
      {
        writeHead(code, hdrs) {
          status = code;
          headers = hdrs;
        },
        end(chunk) {
          body = String(chunk || '');
        },
      },
    );
    assert.equal(status, 410);
    assert.equal(headers.Connection, 'close');
    assert.deepEqual(JSON.parse(body), { ok: false });
  } finally {
    http.createServer = originalCreateServer;
  }
});
