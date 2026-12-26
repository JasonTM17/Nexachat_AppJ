import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createSocialClient, SocialApiError, SocialSessionError } from '../../site/social/social-client.js';
import { canonicalImageRequestPath, canonicalVideoRequestPath, imageUuid, isMediaId, safeAvatarFilePath } from '../../site/social/social-media.js';

const LOGOUT_PROOF_HEADER = 'X-NexaChat-Social-Logout-Proof';
const ORIGINAL_LOGOUT_PROOF = 'A'.repeat(43);
const REPLACEMENT_LOGOUT_PROOF = `${'B'.repeat(42)}A`;

function jsonResponse(status, payload, headers = {}) {
  if (status === 204) {
    return new Response(null, { status });
  }
  return new Response(JSON.stringify(payload), {
    status,
    headers: { 'Content-Type': 'application/json', ...headers },
  });
}

function authPayload(accessToken, refreshToken) {
  return {
    user: { id: '11111111-1111-1111-1111-111111111111', displayName: 'Test User' },
    accessToken,
    accessTokenExpiresIn: 3600,
    refreshToken,
    recallWindowSeconds: 0,
    groupAdminMayRecallAfterWindow: false,
  };
}

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

function installFakeLocks(events = [], enabled = true) {
  const originalDescriptor = Object.getOwnPropertyDescriptor(globalThis, 'navigator');
  let tail = Promise.resolve();
  const locks = {
    request(name, callback) {
      events.push(`request:${name}`);
      const run = tail.then(async () => {
        events.push(`start:${name}`);
        return callback();
      });
      tail = run.catch(() => {});
      return run;
    },
  };
  const originalNavigator = globalThis.navigator;
  const fakeNavigator = originalNavigator ? Object.create(originalNavigator) : {};
  Object.defineProperty(fakeNavigator, 'locks', { value: enabled ? locks : undefined, configurable: true });
  Object.defineProperty(globalThis, 'navigator', { value: fakeNavigator, configurable: true });
  return () => {
    if (originalDescriptor) {
      Object.defineProperty(globalThis, 'navigator', originalDescriptor);
    } else {
      delete globalThis.navigator;
    }
  };
}

async function waitFor(condition, message) {
  for (let attempt = 0; attempt < 100; attempt += 1) {
    if (condition()) {
      return;
    }
    await new Promise((resolve) => setTimeout(resolve, 5));
  }
  throw new Error(message);
}

async function signedInClient(fetchImpl) {
  const client = createSocialClient(fetchImpl);
  await client.login('user@example.com', 'correct horse battery staple');
  return client;
}

test('login uses the same-origin session path without a bearer and stores nothing durably', async () => {
  const calls = [];
  const client = createSocialClient(async (url, init) => {
    calls.push({ url, init });
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, authPayload('access-1', 'refresh-1'));
    }
    return jsonResponse(200, { items: [], nextCursor: null });
  });

  await client.login('user@example.com', 'secret');
  await client.request('/posts?limit=20');

  assert.equal(calls[0].url, '/api/social/v1/session/login');
  assert.equal(calls[0].url.startsWith('/api/social/v1/'), true);
  assert.equal(calls[0].init.credentials, 'same-origin');
  assert.equal(calls[0].init.headers['X-NexaChat-Social-Client'], 'web');
  assert.equal(calls[0].init.cache, 'no-store');
  assert.equal(calls[0].init.redirect, 'error');
  assert.equal(calls[0].init.headers.Authorization, undefined);
  assert.equal(calls[1].url, '/api/social/v1/posts?limit=20');
  assert.equal(calls[1].init.credentials, 'omit');
  assert.equal(calls[1].init.headers.Authorization, 'Bearer access-1');

  const source = readFileSync(new URL('../../site/social/social-client.js', import.meta.url), 'utf8');
  for (const forbidden of ['localStorage', 'sessionStorage', 'document.cookie', 'indexedDB']) {
    assert.equal(source.includes(forbidden), false, `${forbidden} must not be used`);
  }
  assert.equal(calls[0].url.includes('secret'), false);
  assert.equal(calls[0].url.includes('user@example.com'), false);
});

test('simultaneous and delayed 401s share one refresh and replay each request once', async () => {
  const calls = [];
  const endpointCounts = new Map();
  let refreshCount = 0;
  let releaseDelayed;
  const delayedGate = new Promise((resolve) => {
    releaseDelayed = resolve;
  });

  const fetchImpl = async (url, init) => {
    calls.push({ url, init });
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, authPayload('access-1', 'refresh-1'));
    }
    if (url === '/api/social/v1/session/refresh') {
      refreshCount += 1;
      return jsonResponse(200, authPayload('access-2', 'refresh-2'));
    }
    if (url.startsWith('/api/social/v1/posts/')) {
      const count = (endpointCounts.get(url) || 0) + 1;
      endpointCounts.set(url, count);
      if (count === 1) {
        if (url.endsWith('/c')) {
          await delayedGate;
        }
        return jsonResponse(401, { error: { code: 'UNAUTHORIZED' } });
      }
      return jsonResponse(200, { ok: url });
    }
    throw new Error(`unexpected URL ${url}`);
  };

  const client = await signedInClient(fetchImpl);
  const first = client.request('/posts/a');
  const second = client.request('/posts/b');
  const delayed = client.request('/posts/c');
  await Promise.all([first, second]);
  releaseDelayed();
  await delayed;

  assert.equal(refreshCount, 1);
  for (const path of ['/api/social/v1/posts/a', '/api/social/v1/posts/b', '/api/social/v1/posts/c']) {
    assert.equal(endpointCounts.get(path), 2, `${path} must be replayed exactly once`);
  }
  const replays = calls.filter((call) => call.url.startsWith('/api/social/v1/posts/') && call.init.headers.Authorization === 'Bearer access-2');
  assert.equal(replays.length, 3);
  const refresh = calls.find((call) => call.url === '/api/social/v1/session/refresh');
  assert.match(refresh.init.headers['Idempotency-Key'], /^[0-9a-f-]{36}$/i);
  assert.deepEqual(JSON.parse(refresh.init.body), {});
});

test('a refresh that adopts another account from the shared cookie fails closed', async () => {
  const calls = [];
  const userPayload = (id, accessToken, refreshToken) => ({
    ...authPayload(accessToken, refreshToken),
    user: { id, displayName: id === 'user-a' ? 'Account A' : 'Account B' },
  });
  let postsCalls = 0;
  const client = createSocialClient(async (url, init) => {
    calls.push({ url, init });
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, userPayload('user-a', 'access-a', 'refresh-a'));
    }
    if (url === '/api/social/v1/session/refresh') {
      // Another tab signed in as B, so the shared HttpOnly cookie now rotates
      // into B's session.
      return jsonResponse(200, userPayload('user-b', 'access-b', 'refresh-b'));
    }
    if (url.startsWith('/api/social/v1/posts')) {
      postsCalls += 1;
      return jsonResponse(401, { error: { code: 'UNAUTHORIZED' } });
    }
    throw new Error(`unexpected URL ${url}`);
  });

  await client.login('a@example.com', 'secret');
  await assert.rejects(
    () => client.request('/posts?limit=20'),
    SocialSessionError,
  );

  assert.equal(postsCalls, 1, 'the request must not be replayed with the other account token');
  assert.equal(calls.some((call) => call.init?.headers?.Authorization === 'Bearer access-b'), false);
  assert.equal(await client.getAccessToken(), null);
});

test('logout during a deferred refresh signs out locally and prevents request resurrection', async () => {
  const calls = [];
  const refreshGate = deferred();
  let refreshStarted;
  const refreshIsStarted = new Promise((resolve) => {
    refreshStarted = resolve;
  });
  let postCount = 0;

  const fetchImpl = async (url, init) => {
    calls.push({ url, init });
    if (url === '/api/social/v1/session/login') {
      const replacement = JSON.parse(init.body).identifier === 'new@example.com';
      return jsonResponse(200, replacement
        ? authPayload('access-3', 'refresh-3')
        : authPayload('access-1', 'refresh-1'));
    }
    if (url === '/api/social/v1/session/refresh') {
      refreshStarted();
      await refreshGate.promise;
      return jsonResponse(200, authPayload('access-2', 'refresh-2'));
    }
    if (url === '/api/social/v1/session/logout') {
      return jsonResponse(204, null);
    }
    if (url === '/api/social/v1/posts') {
      postCount += 1;
      return jsonResponse(401, { error: { code: 'UNAUTHORIZED' } });
    }
    throw new Error(`unexpected URL ${url}`);
  };

  const client = await signedInClient(fetchImpl);
  const pending = client.request('/posts').then(
    () => null,
    (error) => error,
  );
  await refreshIsStarted;
  const logoutRequest = client.logout();
  let signInRequest;
  try {
    assert.equal(client.getAccessToken(), null);
    await assert.rejects(client.request('/posts'), SocialSessionError);
    signInRequest = client.login('new@example.com', 'secret');
  } finally {
    refreshGate.resolve();
  }
  const [logoutResult, failure] = await Promise.all([logoutRequest, pending, signInRequest]);

  assert.equal(failure instanceof SocialSessionError, true);
  assert.equal(postCount, 1, 'the original request must not replay after logout');
  assert.equal(logoutResult.local, true);
  assert.equal(logoutResult.revoked, true);
  assert.equal(client.getAccessToken(), 'access-3');
  const logout = calls.find((call) => call.url === '/api/social/v1/session/logout');
  assert.equal(logout.init.headers.Authorization, 'Bearer access-1');
  assert.equal(logout.init.headers[LOGOUT_PROOF_HEADER], undefined);
  assert.deepEqual(JSON.parse(logout.init.body), {});
});

test('a deferred logout is ordered with a restore through the session lock', async () => {
  const restoreNavigator = installFakeLocks([]);
  const logoutStarted = deferred();
  const releaseLogout = deferred();
  const payload = authPayload('access-1', 'refresh-1');
  const cookieUpdates = [];
  let cookieSession = payload;
  const fetchImpl = async (url, init) => {
    if (url === '/api/social/v1/session/login') {
      cookieUpdates.push('login');
      return jsonResponse(200, payload);
    }
    if (url === '/api/social/v1/session/logout') {
      logoutStarted.resolve();
      await releaseLogout.promise;
      cookieSession = null;
      cookieUpdates.push('logout');
      return jsonResponse(204, null);
    }
    if (url === '/api/social/v1/session/restore') {
      cookieUpdates.push('restore');
      return cookieSession ? jsonResponse(200, cookieSession) : jsonResponse(204, null);
    }
    throw new Error(`unexpected URL ${url}`);
  };

  try {
    const client = createSocialClient(fetchImpl);
    await client.login('user@example.com', 'secret');
    const logout = client.logout();
    await logoutStarted.promise;
    const restore = createSocialClient(fetchImpl).restoreSession();
    // Let any runnable work reach fetch before the held response is released.
    await new Promise(setImmediate);
    releaseLogout.resolve();
    const [signedOut, restored] = await Promise.all([logout, restore]);

    assert.deepEqual(signedOut, { local: true, revoked: true, status: 204 });
    assert.equal(restored, null, 'restore must observe the cleared cookie after the locked logout');
    assert.deepEqual(cookieUpdates, ['login', 'logout', 'restore']);
  } finally {
    releaseLogout.resolve();
    restoreNavigator();
  }
});

test('logout keeps the local result when revocation is unconfirmed or the session is absent', async () => {
  let logoutCount = 0;
  const client = await signedInClient(async (url) => {
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, authPayload('access-1', 'refresh-1'));
    }
    assert.equal(url, '/api/social/v1/session/logout');
    logoutCount += 1;
    return jsonResponse(401, { error: { code: 'UNAUTHORIZED' } });
  });

  assert.deepEqual(await client.logout(), { local: true, revoked: false, status: 401 });
  assert.equal(client.getAccessToken(), null);
  assert.deepEqual(await client.logout(), { local: true, revoked: false, status: 0 });
  assert.equal(logoutCount, 1);
});

test('a write retried after one 401 preserves its JSON idempotency key and headers', async () => {
  const bodies = [];
  const writeCalls = [];
  let postCount = 0;
  const clientPostId = '22222222-2222-4222-8222-222222222222';
  const fetchImpl = async (url, init) => {
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, authPayload('access-1', 'refresh-1'));
    }
    if (url === '/api/social/v1/session/refresh') {
      return jsonResponse(200, authPayload('access-2', 'refresh-2'));
    }
    if (url === '/api/social/v1/posts' && init.method === 'POST') {
      postCount += 1;
      bodies.push(JSON.parse(init.body));
      writeCalls.push({ url, init });
      return postCount === 1
        ? jsonResponse(401, { error: { code: 'UNAUTHORIZED' } })
        : jsonResponse(201, { id: '33333333-3333-3333-3333-333333333333' });
    }
    throw new Error(`unexpected URL ${url}`);
  };

  const client = await signedInClient(fetchImpl);
  await client.request('/posts', {
    method: 'POST',
    body: { body: 'hello', clientPostId },
  });

  assert.equal(postCount, 2);
  assert.equal(bodies.length, 2);
  assert.deepEqual(bodies[0], bodies[1]);
  assert.equal(bodies[0].clientPostId, clientPostId);
  assert.equal(writeCalls[0].init.headers['Content-Type'], 'application/json');
  assert.equal(writeCalls[1].init.headers.Authorization, 'Bearer access-2');
});

test('foreign, blocked-shaped, or malformed image URLs are never turned into fetch paths', async () => {
  const valid = '44444444-4444-4444-4444-444444444444';
  assert.equal(canonicalImageRequestPath(`/api/v1/feed/images/${valid}`), `/images/${valid}`);
  assert.equal(canonicalImageRequestPath(`/api/social/v1/images/${valid}`), `/images/${valid}`);
  assert.equal(imageUuid(`/api/v1/feed/images/${valid}`), valid);
  for (const bad of [
    'https://evil.example/image.png',
    '//evil.example/image.png',
    `/api/v1/feed/images/${valid}/extra`,
    `/api/v1/files/${valid}`,
    `/api/v1/feed/images/not-a-uuid`,
    '',
    null,
  ]) {
    assert.equal(canonicalImageRequestPath(bad), null, String(bad));
  }

  let fetchCount = 0;
  const client = createSocialClient(async () => {
    fetchCount += 1;
    return jsonResponse(200, {});
  });
  await assert.rejects(() => client.request('https://evil.example/image.png'), TypeError);
  await assert.rejects(() => client.request('/../image.png'), TypeError);
  assert.equal(fetchCount, 0);
});

test('an ambiguous refresh transport failure fails closed once and does not reuse the predecessor token', async () => {
  const refreshBodies = [];
  let refreshCount = 0;
  const fetchImpl = async (url, init) => {
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, authPayload('access-1', 'refresh-1'));
    }
    if (url === '/api/social/v1/session/refresh') {
      refreshCount += 1;
      refreshBodies.push(JSON.parse(init.body));
      throw new TypeError('network outcome unknown');
    }
    if (url === '/api/social/v1/posts') {
      return jsonResponse(401, { error: { code: 'UNAUTHORIZED' } });
    }
    throw new Error(`unexpected URL ${url}`);
  };

  const client = await signedInClient(fetchImpl);
  await assert.rejects(() => client.request('/posts'), SocialSessionError);
  await assert.rejects(() => client.request('/posts'), SocialSessionError);

  assert.equal(refreshCount, 1);
  assert.deepEqual(refreshBodies, [{}]);
});

test('a response body resolving after logout cannot escape the request boundary', async () => {
  const responseGate = deferred();
  let releaseBody;
  const bodyGate = new Promise((resolve) => {
    releaseBody = resolve;
  });
  const fetchImpl = async (url) => {
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, authPayload('access-1', 'refresh-1'));
    }
    if (url === '/api/social/v1/session/logout') {
      return jsonResponse(204, null);
    }
    if (url === '/api/social/v1/posts') {
      await responseGate.promise;
      return new Response(JSON.stringify({ items: [{ id: 'late' }], nextCursor: null }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    }
    throw new Error(`unexpected URL ${url}`);
  };

  const client = await signedInClient(fetchImpl);
  const originalText = Response.prototype.text;
  Response.prototype.text = async function delayedText() {
    await bodyGate;
    return originalText.call(this);
  };
  try {
    const pending = client.request('/posts').then(
      () => null,
      (error) => error,
    );
    responseGate.resolve();
    await client.logout();
    releaseBody();
    const failure = await pending;
    assert.equal(failure instanceof SocialSessionError, true);
    assert.equal(failure && failure.items, undefined);
  } finally {
    Response.prototype.text = originalText;
  }
});

test('the no-JS login fallback cannot serialize credentials and hidden UI wins over display rules', () => {
  const html = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
  const css = readFileSync(new URL('../../site/social/social.css', import.meta.url), 'utf8');
  assert.match(html, /<form id="login-form" method="post" novalidate>/);
  assert.match(html, /<input class="text-input" id="login-identifier"(?!.*name=)/);
  assert.match(html, /<input class="text-input" id="login-password"(?!.*name=)/);
  assert.match(css, /\[hidden\] \{ display: none !important; \}/);
});

test('multipart FormData is sent without a manual Content-Type and preserved across a 401 replay', async () => {
  const calls = [];
  let uploadAttempts = 0;
  const fetchImpl = async (url, init) => {
    calls.push({ url, init });
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, authPayload('access-1', 'refresh-1'));
    }
    if (url === '/api/social/v1/session/refresh') {
      return jsonResponse(200, authPayload('access-2', 'refresh-2'));
    }
    if (url === '/api/social/v1/videos') {
      uploadAttempts += 1;
      if (uploadAttempts === 1) {
        return jsonResponse(401, { error: { code: 'UNAUTHORIZED' } });
      }
      return jsonResponse(201, {
        imageId: '66666666-6666-6666-6666-666666666666',
        url: '/api/social/v1/videos/66666666-6666-6666-6666-666666666666',
        mimeType: 'video/mp4',
      });
    }
    throw new Error(`unexpected URL ${url}`);
  };

  const client = await signedInClient(fetchImpl);
  const form = new FormData();
  form.append('file', new Blob(['fake-mp4'], { type: 'video/mp4' }), 'clip.mp4');
  const result = await client.request('/videos', { method: 'POST', body: form });

  assert.equal(result.mimeType, 'video/mp4');
  const uploads = calls.filter((call) => call.url === '/api/social/v1/videos');
  assert.equal(uploads.length, 2);
  for (const call of uploads) {
    assert.equal(call.init.body, form, 'the exact same FormData object must be reused on the replay');
    assert.equal(call.init.headers['Content-Type'], undefined, 'the multipart boundary must come from the browser');
    assert.equal(typeof call.init.headers.Authorization, 'string');
  }
  assert.equal(uploads[0].init.headers.Authorization, 'Bearer access-1');
  assert.equal(uploads[1].init.headers.Authorization, 'Bearer access-2');
});

test('json bodies still carry an explicit Content-Type', async () => {
  const calls = [];
  const fetchImpl = async (url, init) => {
    calls.push({ url, init });
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, authPayload('access-1', 'refresh-1'));
    }
    return jsonResponse(201, { id: 'post-1' });
  };
  const client = await signedInClient(fetchImpl);
  await client.request('/posts', { method: 'POST', body: { body: 'hi', clientPostId: 'x' } });
  const create = calls.find((call) => call.url === '/api/social/v1/posts');
  assert.equal(create.init.headers['Content-Type'], 'application/json');
  assert.equal(typeof create.init.body, 'string');
});

test('canonicalVideoRequestPath accepts only exact same-origin video paths', () => {
  const id = '66666666-6666-6666-6666-666666666666';
  assert.equal(canonicalVideoRequestPath(`/api/social/v1/videos/${id}`), `/videos/${id}`);
  assert.equal(canonicalVideoRequestPath(`/api/v1/feed/videos/${id}`), `/videos/${id}`);
  assert.equal(canonicalVideoRequestPath(`/api/social/v1/videos/${id}/extra`), null);
  assert.equal(canonicalVideoRequestPath(`/api/social/v1/videos/${id}?x=1`), null);
  assert.equal(canonicalVideoRequestPath(`https://evil.example/api/social/v1/videos/${id}`), null);
  assert.equal(canonicalVideoRequestPath(`//evil.example/api/social/v1/videos/${id}`), null);
  assert.equal(canonicalVideoRequestPath(`/api/social/v1/images/${id}`), null);
  assert.equal(canonicalVideoRequestPath(`/api/social/v1/videos/${id.toUpperCase()}`), `/videos/${id}`);
  assert.equal(canonicalVideoRequestPath(null), null);
  assert.equal(canonicalVideoRequestPath(undefined), null);
});

test('isMediaId accepts only a bare UUID', () => {
  assert.equal(isMediaId('8f80fbb6-1111-4a2b-9c3d-0123456789ab'), true);
  assert.equal(isMediaId('8F80FBB6-1111-4A2B-9C3D-0123456789AB'), true);
  assert.equal(isMediaId('not-a-uuid'), false);
  assert.equal(isMediaId('8f80fbb6-1111-4a2b-9c3d-0123456789ab/extra'), false);
  assert.equal(isMediaId(null), false);
  assert.equal(isMediaId(undefined), false);
  assert.equal(isMediaId(42), false);
});

test('safeAvatarFilePath and requestFile allow only safe relative /api/v1/files/ paths', async () => {
  assert.equal(
    safeAvatarFilePath('/api/v1/files/avatars/11111111-1111-1111-1111-111111111111.png'),
    '/api/v1/files/avatars/11111111-1111-1111-1111-111111111111.png',
  );
  for (const bad of [
    'https://evil.example/a.png',
    '//evil.example/a.png',
    '/api/v1/files/../secret',
    '/api/social/v1/images/11111111-1111-1111-1111-111111111111',
    '',
    null,
  ]) {
    assert.equal(safeAvatarFilePath(bad), null, String(bad));
  }

  const calls = [];
  const client = await signedInClient(async (url, init) => {
    calls.push({ url, init });
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, authPayload('access-1', 'refresh-1'));
    }
    return new Response(new Blob(['png'], { type: 'image/png' }), { status: 200 });
  });
  const blob = await client.requestFile('/api/v1/files/avatars/test.png');
  assert.equal(blob.type, 'image/png');
  assert.equal(calls[1].url, '/api/v1/files/avatars/test.png');
  assert.equal(calls[1].init.headers.Authorization, 'Bearer access-1');
  await assert.rejects(() => client.requestFile('/api/v1/users/me'), TypeError);
});

test('authenticated blob GETs force revalidation while JSON requests stay no-store', async () => {
  const calls = [];
  const client = await signedInClient(async (url, init) => {
    calls.push({ url, init });
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, authPayload('access-cache', 'refresh-cache'));
    }
    if (init.method === 'GET' && init.cache === 'no-cache') {
      return new Response(new Blob(['media'], { type: 'image/png' }), { status: 200 });
    }
    return jsonResponse(200, { items: [] });
  });

  await client.requestFile('/api/v1/files/avatars/cache-test.png');
  await client.request('/images/77777777-7777-4777-8777-777777777777', { asBlob: true });
  await client.request('/videos/88888888-8888-4888-8888-888888888888', { asBlob: true });
  await client.fetchChatAttachmentBlob('/api/v1/attachments/44444444-4444-4444-4444-444444444444');
  await client.request('/posts?limit=20');
  await client.request('/chat/conversations', { method: 'POST', body: { title: 'x' } });
  assert.equal((await client.request('/chat/attachments', { method: 'POST', body: new FormData(), asBlob: true })) instanceof Blob, true);

  const [login, file, image, video, attachment, posts, post, postBlob] = calls;
  assert.equal(login.init.cache, 'no-store');
  for (const call of [file, image, video, attachment]) {
    assert.equal(call.init.method, 'GET');
    assert.equal(call.init.cache, 'no-cache', `${call.url} must revalidate cached authenticated media with the API`);
    assert.notEqual(call.init.cache, 'default', 'long-lived private media must not be reused without revalidation');
    assert.notEqual(call.init.cache, 'no-store');
  }
  assert.equal(file.url, '/api/v1/files/avatars/cache-test.png');
  assert.equal(image.url, '/api/social/v1/images/77777777-7777-4777-8777-777777777777');
  assert.equal(video.url, '/api/social/v1/videos/88888888-8888-4888-8888-888888888888');
  assert.equal(attachment.url, '/api/social/v1/chat/attachments/44444444-4444-4444-4444-444444444444/content');
  for (const call of [posts, post, postBlob]) {
    assert.equal(call.init.cache, 'no-store', `${call.url} must stay out of the HTTP cache`);
  }
});

test('parseResponse with asBlob: true parses non-2xx JSON error bodies into SocialApiError.payload', async () => {
  const client = await signedInClient(async (url) => {
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, authPayload('access-1', 'refresh-1'));
    }
    if (url === '/api/social/v1/videos/66666666-6666-6666-6666-666666666666') {
      return jsonResponse(403, { error: { code: 'SOCIAL_FEATURE_DISABLED', message: 'disabled' } });
    }
    if (url === '/api/v1/files/avatars/missing.png') {
      return jsonResponse(404, { error: { code: 'FILE_NOT_FOUND' } });
    }
    throw new Error(`unexpected URL ${url}`);
  });

  await assert.rejects(
    () => client.request('/videos/66666666-6666-6666-6666-666666666666', { asBlob: true }),
    (err) => {
      assert.equal(err instanceof SocialApiError, true);
      assert.equal(err.status, 403);
      assert.equal(err.payload instanceof Blob, false);
      assert.equal(err.payload?.error?.code, 'SOCIAL_FEATURE_DISABLED');
      return true;
    },
  );

  await assert.rejects(
    () => client.requestFile('/api/v1/files/avatars/missing.png'),
    (err) => {
      assert.equal(err instanceof SocialApiError, true);
      assert.equal(err.status, 404);
      assert.equal(err.payload instanceof Blob, false);
      assert.equal(err.payload?.error?.code, 'FILE_NOT_FOUND');
      return true;
    },
  );
});

test('requestFile replays once after a 401 refresh and throws SocialSessionError if replay also returns 401', async () => {
  let fileAttempts = 0;
  let refreshCount = 0;
  const client = await signedInClient(async (url, init) => {
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, authPayload('access-1', 'refresh-1'));
    }
    if (url === '/api/social/v1/session/refresh') {
      refreshCount += 1;
      return jsonResponse(200, authPayload(`access-${refreshCount + 1}`, `refresh-${refreshCount + 1}`));
    }
    if (url === '/api/v1/files/avatars/replayed.png') {
      fileAttempts += 1;
      if (fileAttempts === 1) {
        return jsonResponse(401, { error: { code: 'UNAUTHORIZED' } });
      }
      assert.equal(init.headers.Authorization, 'Bearer access-2');
      return new Response(new Blob(['png'], { type: 'image/png' }), { status: 200 });
    }
    if (url === '/api/v1/files/avatars/still-unauthorized.png') {
      return jsonResponse(401, { error: { code: 'UNAUTHORIZED' } });
    }
    throw new Error(`unexpected URL ${url}`);
  });

  const blob = await client.requestFile('/api/v1/files/avatars/replayed.png');
  assert.equal(blob.type, 'image/png');
  assert.equal(fileAttempts, 2);
  assert.equal(refreshCount, 1);

  await assert.rejects(
    () => client.requestFile('/api/v1/files/avatars/still-unauthorized.png'),
    SocialSessionError,
  );
  assert.equal(refreshCount, 2);
});

test('communication settings isolate valid booleans and confirm changes in the original session', async () => {
  const values = {
    showPresence: true, showSeen: true, streakReminders: false, socialNotifications: false,
    emailNotifications: false, quietHoursEnabled: false, quietHoursStartMinute: 1380,
    quietHoursEndMinute: 420, quietHoursTimezone: 'UTC', pushMutedUntil: null,
  };
  const writes = [];
  const client = createSocialClient(async (url, init) => {
    if (url.endsWith('/session/login')) return jsonResponse(200, authPayload('acct', 'refresh'));
    assert.equal(url, '/api/social/v1/account/settings');
    assert.equal(init.headers.Authorization, 'Bearer acct');
    if (init.method === 'PATCH') writes.push(JSON.parse(init.body));
    return jsonResponse(200, { ...values, aiSummaryConsent: true, translateTargetLang: 'vi' });
  });
  await client.login('alice', 'fixture');
  const prefs = await client.getCommunicationSettings();
  assert.deepEqual(prefs.values, values);
  for (const invalid of [{}, null, { aiSummaryConsent: false }, { showSeen: 0 }, { showSeen: true, extra: true }, { quietHoursStartMinute: 1440 }]) {
    await assert.rejects(prefs.save(invalid), TypeError);
  }
  await assert.rejects(prefs.save({ showSeen: false }), /confirm/i);
  values.showSeen = false;
  assert.deepEqual(await prefs.save({ showSeen: false }), values);
  values.showSeen = null;
  await assert.rejects(client.getCommunicationSettings(), TypeError);
  await client.login('bob', 'fixture');
  await assert.rejects(prefs.save({ showPresence: false }), SocialSessionError);
  assert.deepEqual(writes, [{ showSeen: false }, { showSeen: false }]);
});

test('AI exclusion is scoped to one chat and never changes account consent', async () => {
  const verbs = [];
  let id = 'thread';
  const client = createSocialClient(async (url, init) => {
    if (url.endsWith('/session/login')) return jsonResponse(200, authPayload('acct', 'refresh'));
    assert.equal(url, '/api/social/v1/chat/conversations/thread/ai-opt-out');
    assert.equal(init.body, undefined);
    verbs.push(init.method);
    return jsonResponse(200, { conversationId: id, aiOptOut: init.method === 'PUT' });
  });
  await client.login('alice', 'fixture');
  const chat = await client.getChatAiExclusion('thread');
  assert.equal(chat.enabled, false);
  await chat.save(true);
  await chat.save(false);
  await assert.rejects(chat.save('false'), TypeError);
  id = 'wrong';
  await assert.rejects(chat.save(false), /confirm/i);
  await assert.rejects(client.getChatAiExclusion('thread'), TypeError);
  await client.login('bob', 'fixture');
  await assert.rejects(chat.save(true), SocialSessionError);
  assert.deepEqual(verbs, ['GET', 'PUT', 'DELETE', 'DELETE', 'GET']);
});

test('AI privacy reads authenticated settings, updates only consent and refuses stale sessions', async () => {
  const calls = [];
  const client = createSocialClient(async (url, init) => {
    if (url.endsWith('/session/login')) return jsonResponse(200, authPayload('acct', 'refresh'));
    calls.push({ url, init });
    return jsonResponse(200, { aiSummaryConsent: init.method === 'PATCH', showPresence: true });
  });
  await client.login('alice', 'fixture');
  const snapshot = await client.getAiPrivacy();
  assert.equal(snapshot.enabled, false);
  await snapshot.save(true);
  for (const { url, init } of calls) {
    assert.equal(url, '/api/social/v1/account/settings');
    assert.equal(init.headers.Authorization, 'Bearer acct');
    assert.equal(init.cache, 'no-store');
  }
  assert.deepEqual(calls.map(c => c.init.method), ['GET', 'PATCH']);
  assert.deepEqual(JSON.parse(calls[1].init.body), { aiSummaryConsent: true });
  await assert.rejects(snapshot.save('false'), TypeError);
  await assert.rejects(snapshot.save(false), /confirm/i);
  await client.login('bob', 'fixture');
  await assert.rejects(snapshot.save(true), SocialSessionError);
  assert.equal(calls.length, 3);
});

test('public signup, password reset, and authenticated account-linking methods target exact proxy routes with safe headers', async () => {
  const calls = [];
  let profileAttempt = 0;
  const client = createSocialClient(async (url, init) => {
    calls.push({ url, init });
    if (url === '/api/social/v1/session/register/email-code') {
      return jsonResponse(202, {});
    }
    if (url === '/api/social/v1/session/register/email') {
      return jsonResponse(201, { ...authPayload('acc-reg', 'ref-reg'), newAccount: true });
    }
    if (url === '/api/social/v1/session/register') {
      return jsonResponse(201, authPayload('acc-phone', 'ref-phone'));
    }
    if (url === '/api/social/v1/session/password-reset/request') {
      return jsonResponse(202, {});
    }
    if (url === '/api/social/v1/session/password-reset/confirm') {
      return jsonResponse(204, null);
    }
    if (url === '/api/social/v1/session/refresh') {
      return jsonResponse(200, authPayload('acc-refreshed', 'ref-2'));
    }
    if (url === '/api/social/v1/account/me') {
      profileAttempt += 1;
      if (profileAttempt === 1) {
        return jsonResponse(401, { error: { code: 'UNAUTHORIZED' } });
      }
      return jsonResponse(200, {
        id: '11111111-1111-1111-1111-111111111111',
        phone: null,
        displayName: 'New User',
        avatarUrl: null,
        email: 'new@example.com',
        emailVerified: true,
        passwordSet: true,
      });
    }
    if (url === '/api/social/v1/account/phone') {
      return jsonResponse(200, {
        id: '11111111-1111-1111-1111-111111111111',
        phone: '+84912345678',
        displayName: 'New User',
        avatarUrl: null,
        email: 'new@example.com',
        emailVerified: true,
        passwordSet: true,
      });
    }
    if (url === '/api/social/v1/account/email') {
      return jsonResponse(202, null);
    }
    if (url === '/api/social/v1/account/email/verify') {
      return jsonResponse(200, { email: 'linked@example.com', emailVerified: true });
    }
    if (url === '/api/social/v1/session/google/nonce') {
      return jsonResponse(200, { nonce: 'nonce-signin-1', expiresInSeconds: 300 });
    }
    if (url === '/api/social/v1/session/google') {
      return jsonResponse(200, {
        user: { id: '11111111-1111-1111-1111-111111111111', displayName: 'Google User' },
        accessToken: 'acc-g',
        accessTokenExpiresIn: 3600,
        refreshToken: 'ref-g',
      });
    }
    if (url === '/api/social/v1/account/identities') {
      return jsonResponse(200, { identities: [{ provider: 'google', email: 'g@example.com' }] });
    }
    if (url === '/api/social/v1/account/identities/google/nonce') {
      return jsonResponse(200, { nonce: 'nonce-link-1', expiresInSeconds: 300 });
    }
    if (url === '/api/social/v1/account/identities/google') {
      return jsonResponse(204, null);
    }
    throw new Error(`unexpected URL ${url}`);
  });

  await client.requestEmailSignupCode('new@example.com');
  const regEmail = await client.registerWithEmail({
    displayName: 'New User',
    email: 'new@example.com',
    code: '123456',
    password: 'correct-horse-password',
  });
  assert.equal(regEmail.newAccount, true);
  assert.equal(regEmail.user.displayName, 'Test User');

  const profile = await client.getMyProfile();
  assert.equal(profile.emailVerified, true);
  assert.equal(profileAttempt, 2);
  const meCall = calls.filter((c) => c.url === '/api/social/v1/account/me')[1];
  assert.equal(meCall.init.headers.Authorization, 'Bearer acc-refreshed');

  const linkedPhone = await client.linkPhone('0912345678', null);
  assert.equal(linkedPhone.phone, '+84912345678');

  await client.requestEmailLink('linked@example.com', 'current-link-password');
  const emailLinkCall = calls.find((call) => call.url === '/api/social/v1/account/email');
  assert.deepEqual(JSON.parse(emailLinkCall.init.body), {
    email: 'linked@example.com',
    password: 'current-link-password',
  });
  const verifiedEmail = await client.verifyEmailLink('654321');
  assert.equal(verifiedEmail.emailVerified, true);

  await client.requestPasswordReset({ email: 'new@example.com' });
  await client.confirmPasswordReset({ email: 'new@example.com', code: '111222', newPassword: 'new-strong-password' });
  const regPhone = await client.registerWithPhone({
    displayName: 'Phone User',
    phone: '0912345678',
    password: 'phone-password-123',
  });
  assert.equal(regPhone.user.displayName, 'Test User');

  const gNonce = await client.requestGoogleSignInNonce();
  assert.equal(gNonce.nonce, 'nonce-signin-1');
  const gSession = await client.signInWithGoogle('fake-id-token', gNonce.nonce);
  assert.equal(gSession.user.displayName, 'Google User');
  const identities = await client.getLinkedIdentities();
  assert.equal(identities.identities[0].provider, 'google');
  const linkNonce = await client.requestGoogleLinkNonce();
  assert.equal(linkNonce.nonce, 'nonce-link-1');
  await client.linkGoogle('fake-id-token', linkNonce.nonce, 'pw');
  await client.unlinkGoogle('pw');

  const cookieSessionPaths = new Set([
    '/api/social/v1/session/login',
    '/api/social/v1/session/register',
    '/api/social/v1/session/register/email',
    '/api/social/v1/session/google',
    '/api/social/v1/session/refresh',
    '/api/social/v1/session/restore',
    '/api/social/v1/session/logout',
  ]);
  for (const call of calls) {
    if (cookieSessionPaths.has(call.url)) {
      assert.equal(call.init.credentials, 'same-origin', `${call.url} must allow same-origin cookie`);
      assert.equal(call.init.headers['X-NexaChat-Social-Client'], 'web');
    } else {
      assert.equal(call.init.credentials, 'omit', `${call.url} must omit credentials`);
    }
    assert.equal(call.init.cache, 'no-store');
    assert.equal(call.init.redirect, 'error');
  }
});

test('requestEmailLink sends the current password only when supplied and keeps credential errors distinct from session expiry', async () => {
  const bodies = [];
  let refreshCalls = 0;
  const client = await signedInClient(async (url, init) => {
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, authPayload('access-email', 'refresh-email'));
    }
    if (url === '/api/social/v1/session/refresh') {
      refreshCalls += 1;
      return jsonResponse(200, authPayload('access-email-2', 'refresh-email-2'));
    }
    if (url === '/api/social/v1/account/email') {
      assert.equal(init.method, 'PUT');
      const body = JSON.parse(init.body);
      bodies.push(body);
      if (body.password === 'wrong-password') {
        return jsonResponse(401, { error: { code: 'WRONG_PASSWORD', message: 'Current password is incorrect' } });
      }
      if (body.email === 'passwordless@example.com') {
        assert.equal('password' in body, false, 'passwordless email requests must omit the password field');
        return jsonResponse(403, { error: { code: 'REAUTH_REQUIRED', message: 'Re-authentication required' } });
      }
      return jsonResponse(202, null);
    }
    throw new Error(`unexpected ${init.method} ${url}`);
  });
  await client.requestEmailLink('first@example.com', 'current-password-1');
  await assert.rejects(
    () => client.requestEmailLink('first@example.com', 'wrong-password'),
    (error) => error instanceof SocialApiError
      && error.status === 401
      && error.payload?.error?.code === 'WRONG_PASSWORD',
  );
  await assert.rejects(
    () => client.requestEmailLink('passwordless@example.com'),
    (error) => error instanceof SocialApiError
      && error.status === 403
      && error.payload?.error?.code === 'REAUTH_REQUIRED'
      && !(error instanceof SocialSessionError),
  );
  await client.requestEmailLink('second@example.com', '');
  await client.requestEmailLink('third@example.com', null);
  assert.equal(refreshCalls, 0, 'credential failures must not rotate the session');
  assert.deepEqual(bodies, [
    { email: 'first@example.com', password: 'current-password-1' },
    { email: 'first@example.com', password: 'wrong-password' },
    { email: 'passwordless@example.com' },
    { email: 'second@example.com' },
    { email: 'third@example.com' },
  ]);
});

test('restoreSession silently ignores 204, establishes session on 200, and drops stale races', async () => {
  const emptyClient = createSocialClient(async (url, init) => {
    assert.equal(url, '/api/social/v1/session/restore');
    assert.equal(init.credentials, 'same-origin');
    assert.equal(init.headers['X-NexaChat-Social-Client'], 'web');
    assert.match(init.headers['Idempotency-Key'], /^[0-9a-f-]{36}$/i);
    return new Response(null, { status: 204 });
  });
  assert.equal(await emptyClient.restoreSession(), null);

  const calls = [];
  const restoreClient = createSocialClient(async (url, init) => {
    calls.push({ url, init });
    if (url === '/api/social/v1/session/restore') {
      return jsonResponse(200, authPayload('restored-acc', 'restored-ref'));
    }
    return jsonResponse(200, { items: [], nextCursor: null });
  });
  const restored = await restoreClient.restoreSession();
  assert.equal(restored.user.displayName, 'Test User');
  await restoreClient.request('/posts?limit=20');
  assert.equal(calls[1].init.credentials, 'omit');
  assert.equal(calls[1].init.headers.Authorization, 'Bearer restored-acc');

  const restoreGate = deferred();
  let restoreStarted;
  const restoreIsStarted = new Promise((resolve) => {
    restoreStarted = resolve;
  });
  const raceClient = createSocialClient(async (url) => {
    if (url === '/api/social/v1/session/restore') {
      restoreStarted();
      await restoreGate.promise;
      return jsonResponse(200, authPayload('stale-acc', 'stale-ref'));
    }
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, authPayload('fresh-acc', 'fresh-ref'));
    }
    return jsonResponse(200, { items: [], nextCursor: null });
  });
  const pendingRestore = raceClient.restoreSession();
  await restoreIsStarted;
  const login = raceClient.login('user@example.com', 'secret');
  restoreGate.resolve();
  assert.equal(await pendingRestore, null);
  await login;
  assert.equal((await raceClient.restoreSession()).user.displayName, 'Test User');
});


test('restoreSession runs through the cross-tab session lock and observes the rotated cookie', async () => {
  const lockEvents = [];
  const restoreNavigator = installFakeLocks(lockEvents);
  const firstRestoreGate = deferred();
  let cookie = 'rt-restore-1';
  let inFlight = 0;
  let maxInFlight = 0;
  const seenCookies = [];
  const bodies = [];

  try {
    const fetchImpl = async (url, init) => {
      if (url !== '/api/social/v1/session/restore') {
        throw new Error(`unexpected URL ${url}`);
      }
      inFlight += 1;
      maxInFlight = Math.max(maxInFlight, inFlight);
      const tokenAtStart = cookie;
      seenCookies.push(tokenAtStart);
      bodies.push(init.body === undefined ? undefined : JSON.parse(init.body));
      const callNumber = seenCookies.length;
      try {
        if (callNumber === 1) {
          await firstRestoreGate.promise;
        }
        cookie = `rt-restore-rotated-${callNumber}`;
        return jsonResponse(200, authPayload(`access-restore-${callNumber}`, cookie));
      } finally {
        inFlight -= 1;
      }
    };
    const clientA = createSocialClient(fetchImpl);
    const clientB = createSocialClient(fetchImpl);

    const restoreA = clientA.restoreSession();
    const restoreB = clientB.restoreSession();
    await waitFor(() => seenCookies.length === 1, 'first restore did not start');
    await waitFor(() => lockEvents.filter((event) => event.startsWith('request:')).length === 2, 'second restore did not wait on the lock');
    firstRestoreGate.resolve();
    const [restoredA, restoredB] = await Promise.all([restoreA, restoreB]);

    assert.equal(restoredA.user.displayName, 'Test User');
    assert.equal(restoredB.user.displayName, 'Test User');
    assert.deepEqual(seenCookies, ['rt-restore-1', 'rt-restore-rotated-1']);
    assert.equal(maxInFlight, 1);
    assert.deepEqual(bodies, [undefined, undefined]);
    assert.ok(lockEvents.every((event) => event.endsWith(':nexachat-social-session')));
  } finally {
    restoreNavigator();
  }
});

test('concurrent refreshes from separate clients are serialized and never send a refresh token body', async () => {
  const lockEvents = [];
  const restoreNavigator = installFakeLocks(lockEvents);
  const firstRefreshGate = deferred();
  let cookie = null;
  let loginCount = 0;
  let refreshInFlight = 0;
  let maxRefreshInFlight = 0;
  let unauthorizedCount = 0;
  const seenCookies = [];
  const refreshBodies = [];

  try {
    const fetchImpl = async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        loginCount += 1;
        cookie = `rt-login-${loginCount}`;
        return jsonResponse(200, authPayload(`access-login-${loginCount}`, cookie));
      }
      if (url === '/api/social/v1/session/refresh') {
        refreshInFlight += 1;
        maxRefreshInFlight = Math.max(maxRefreshInFlight, refreshInFlight);
        const tokenAtStart = cookie;
        seenCookies.push(tokenAtStart);
        refreshBodies.push(JSON.parse(init.body));
        const callNumber = seenCookies.length;
        try {
          if (callNumber === 1) {
            await firstRefreshGate.promise;
          }
          cookie = `rt-refresh-${callNumber}`;
          return jsonResponse(200, authPayload(`access-refresh-${callNumber}`, cookie));
        } finally {
          refreshInFlight -= 1;
        }
      }
      if (url === '/api/social/v1/posts/a' || url === '/api/social/v1/posts/b') {
        if (init.headers.Authorization.startsWith('Bearer access-login-')) {
          unauthorizedCount += 1;
          return jsonResponse(401, { error: { code: 'UNAUTHORIZED' } });
        }
        return jsonResponse(200, { ok: url });
      }
      throw new Error(`unexpected URL ${url}`);
    };

    const clientA = createSocialClient(fetchImpl);
    await clientA.login('a@example.com', 'secret');
    const clientB = createSocialClient(fetchImpl);
    await clientB.login('b@example.com', 'secret');
    // Only count locks acquired by the refreshes below.
    lockEvents.length = 0;

    const requestA = clientA.request('/posts/a');
    const requestB = clientB.request('/posts/b');
    await waitFor(() => unauthorizedCount === 2, 'both requests did not receive their initial 401');
    await waitFor(() => seenCookies.length === 1, 'first refresh did not start');
    await waitFor(() => lockEvents.filter((event) => event.startsWith('request:')).length === 2, 'second refresh did not wait on the lock');
    firstRefreshGate.resolve();
    await Promise.all([requestA, requestB]);

    assert.deepEqual(seenCookies, ['rt-login-2', 'rt-refresh-1']);
    assert.equal(maxRefreshInFlight, 1);
    assert.deepEqual(refreshBodies, [{}, {}]);
    assert.equal(refreshBodies.some((body) => Object.hasOwn(body, 'refreshToken')), false);
    assert.ok(lockEvents.every((event) => event.endsWith(':nexachat-social-session')));
  } finally {
    restoreNavigator();
  }
});

test('social chat REST helpers call scoped /api/social/v1/chat/* endpoints with same-origin Bearer auth', async () => {
  const calls = [];
  const client = await signedInClient(async (url, init) => {
    calls.push({ url, init });
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, authPayload('access-chat', 'refresh-chat'));
    }
    if (url.endsWith('/attachments')) {
      return jsonResponse(201, { id: 'att-1' });
    }
    if (url.includes('/chat/attachments/')) {
      return new Response(new Blob(['hello'], { type: 'text/plain' }), { status: 200 });
    }
    return jsonResponse(200, []);
  });

  await client.listConversations();
  await client.openDirectConversation('22222222-2222-2222-2222-222222222222');
  await client.listMessages('33333333-3333-3333-3333-333333333333', { beforeSeq: 50, limit: 20 });
  await client.sendMessage('33333333-3333-3333-3333-333333333333', { type: 'TEXT', content: 'hi', clientMessageId: 'cid-1' });
  await client.editMessage('33333333-3333-3333-3333-333333333333', 'msg-1', 'edited');
  await client.deleteMessage('33333333-3333-3333-3333-333333333333', 'msg-1');
  await client.markConversationRead('33333333-3333-3333-3333-333333333333', 10);
  await client.setMessageReaction('msg-1', '👍', true);
  await client.setMessageReaction('msg-1', '👍', false);
  await client.syncChatDelta({ watermarks: [{ conversationId: '33333333-3333-3333-3333-333333333333', lastSeq: 5 }] });
  await client.searchChatUsers('alice');
  await client.searchChatUsers('0901234567');
  await client.searchChatUsers('alice@example.com');
  await client.listChatContacts();
  await client.uploadChatAttachment({ name: 'pic.png' });
  await client.fetchChatAttachmentBlob('/api/v1/attachments/44444444-4444-4444-4444-444444444444');

  const chatCalls = calls.slice(1);
  assert.equal(chatCalls.length, 16);
  for (const call of chatCalls) {
    assert.equal(call.url.startsWith('/api/social/v1/chat/'), true);
    assert.equal(call.init.credentials, 'omit');
    assert.equal(call.init.headers.Authorization, 'Bearer access-chat');
  }
  for (const call of chatCalls.slice(0, -1)) {
    assert.equal(call.init.cache, 'no-store');
  }
  const attachmentRead = chatCalls[chatCalls.length - 1];
  assert.equal(attachmentRead.url, '/api/social/v1/chat/attachments/44444444-4444-4444-4444-444444444444/content');
  assert.equal(attachmentRead.init.method, 'GET');
  assert.equal(attachmentRead.init.cache, 'no-cache');
  assert.equal(client.getAccessToken(), 'access-chat');
  assert.deepEqual(JSON.parse(chatCalls[1].init.body), {
    userId: '22222222-2222-2222-2222-222222222222',
  });
  assert.equal(chatCalls[2].url, '/api/social/v1/chat/conversations/33333333-3333-3333-3333-333333333333/messages?beforeSeq=50&limit=20');
  assert.equal(chatCalls[7].init.method, 'PUT');
  assert.equal(chatCalls[8].init.method, 'DELETE');
  assert.deepEqual(JSON.parse(chatCalls[9].init.body), {
    watermarks: [{ conversationId: '33333333-3333-3333-3333-333333333333', lastSeq: 5 }],
  });
  assert.equal(chatCalls[10].url, '/api/social/v1/chat/users/search?q=alice');
  assert.equal(chatCalls[11].url, '/api/social/v1/chat/users/search?phone=%2B84901234567');
  assert.equal(chatCalls[12].url, '/api/social/v1/chat/users/search?email=alice%40example.com');
  assert.equal(chatCalls[14].url, '/api/social/v1/chat/attachments');
  assert.equal(chatCalls[15].url, '/api/social/v1/chat/attachments/44444444-4444-4444-4444-444444444444/content');
});

test('contact alias updates PATCH the proxy route and clear with a null alias', async () => {
  const calls = [];
  const client = await signedInClient(async (url, init) => {
    calls.push({ url, init });
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, authPayload('access-alias', 'refresh-alias'));
    }
    return jsonResponse(200, { contactUserId: '22222222-2222-2222-2222-222222222222' });
  });

  await client.updateChatContactAlias('22222222-2222-2222-2222-222222222222', '  Sếp  ');
  await client.updateChatContactAlias('22222222-2222-2222-2222-222222222222', '   ');

  const updates = calls.filter(call => call.url.includes('/chat/contacts/'));
  assert.equal(updates.length, 2);
  assert.equal(updates[0].url, '/api/social/v1/chat/contacts/22222222-2222-2222-2222-222222222222');
  assert.equal(updates[0].init.method, 'PATCH');
  assert.equal(updates[0].init.credentials, 'omit');
  assert.equal(updates[0].init.headers.Authorization, 'Bearer access-alias');
  assert.deepEqual(JSON.parse(updates[0].init.body), { aliasName: 'Sếp' });
  assert.deepEqual(JSON.parse(updates[1].init.body), { aliasName: null });
});

for (const useWebLocks of [true, false]) {
  test(`a deferred restore cannot overwrite a newer login cookie (Web Locks: ${useWebLocks})`, async () => {
    const restoreNavigator = installFakeLocks([], useWebLocks);
    const restoreStarted = deferred();
    const releaseRestore = deferred();
    const events = [];
    let cookie = 'old-account';
    const client = createSocialClient(async (url, init) => {
      if (url === '/api/social/v1/session/restore') {
        assert.equal(init.credentials, 'same-origin');
        const accountAtStart = cookie;
        events.push('restore:start');
        restoreStarted.resolve();
        await releaseRestore.promise;
        // The real restore endpoint rotates the HttpOnly cookie as part of
        // the HTTP response, before the JS client can discard stale payloads.
        cookie = accountAtStart;
        events.push('restore:cookie');
        return jsonResponse(200, authPayload('old-access', 'old-rotated'));
      }
      if (url === '/api/social/v1/session/login') {
        assert.equal(init.credentials, 'same-origin');
        events.push('login:start');
        cookie = 'new-account';
        events.push('login:cookie');
        return jsonResponse(200, authPayload('new-access', 'new-refresh'));
      }
      throw new Error(`unexpected URL ${url}`);
    });
    try {
      const restore = client.restoreSession();
      await restoreStarted.promise;
      const login = client.login('new@example.com', 'secret');
      // Let any runnable login work reach fetch while restore is in flight.
      await new Promise(setImmediate);
      releaseRestore.resolve();
      assert.equal(await restore, null);
      await login;
      assert.equal(client.getAccessToken(), 'new-access');
      assert.equal(cookie, 'new-account');
      assert.deepEqual(events, ['restore:start', 'restore:cookie', 'login:start', 'login:cookie']);
    } finally {
      releaseRestore.resolve();
      restoreNavigator();
    }
  });
}

test('a restore superseded while waiting for the session lock never makes a cookie-changing request', async () => {
  const restoreNavigator = installFakeLocks();
  const holderStarted = deferred();
  const releaseHolder = deferred();
  const events = [];
  const client = createSocialClient(async (url) => {
    if (url === '/api/social/v1/session/restore') {
      events.push('restore');
      return jsonResponse(200, authPayload('stale-access', 'stale-refresh'));
    }
    if (url === '/api/social/v1/session/login') {
      events.push('login');
      return jsonResponse(200, authPayload('new-access', 'new-refresh'));
    }
    throw new Error(`unexpected URL ${url}`);
  });
  try {
    const holder = navigator.locks.request('nexachat-social-session', async () => {
      holderStarted.resolve();
      await releaseHolder.promise;
    });
    await holderStarted.promise;
    const restore = client.restoreSession();
    const login = client.login('new@example.com', 'secret');
    releaseHolder.resolve();
    await holder;
    assert.equal(await restore, null);
    await login;
    assert.equal(client.getAccessToken(), 'new-access');
    assert.deepEqual(events, ['login']);
  } finally {
    releaseHolder.resolve();
    restoreNavigator();
  }
});

test('refresh retries after rate limits and server errors but clears invalid or expired sessions', async () => {
  for (const status of [429, 500, 502, 503, 504]) {
    let phase = 'fail_refresh';
    let refreshCount = 0;
    const fetchImpl = async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonResponse(200, authPayload('access-1', 'refresh-1'));
      }
      if (url === '/api/social/v1/session/refresh') {
        refreshCount += 1;
        if (phase === 'fail_refresh') {
          return jsonResponse(status, { error: { code: 'TEMPORARY_UNAVAILABLE', message: 'retry later' } });
        }
        return jsonResponse(200, authPayload('access-2', 'refresh-2'));
      }
      if (url === '/api/social/v1/posts') {
        if (init?.headers?.Authorization !== 'Bearer access-2') {
          return jsonResponse(401, { error: { code: 'UNAUTHORIZED' } });
        }
        return jsonResponse(200, { items: [], nextCursor: null });
      }
      throw new Error(`unexpected URL ${url}`);
    };

    const client = await signedInClient(fetchImpl);
    await assert.rejects(() => client.request('/posts'), (err) => err instanceof SocialApiError && err.status === status);
    assert.equal(client.getAccessToken(), 'access-1', `status ${status} must keep the session intact`);

    phase = 'recover';
    const recovered = await client.request('/posts');
    assert.deepEqual(recovered, { items: [], nextCursor: null });
    assert.equal(client.getAccessToken(), 'access-2');
    assert.equal(refreshCount, 2);
  }

  for (const terminalStatus of [400, 401, 403]) {
    const fetchImpl = async (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonResponse(200, authPayload('access-1', 'refresh-1'));
      }
      if (url === '/api/social/v1/session/refresh') {
        const code = terminalStatus === 400 ? 'VALIDATION_FAILED' : 'UNAUTHORIZED';
        return jsonResponse(terminalStatus, { error: { code } });
      }
      if (url === '/api/social/v1/posts') {
        return jsonResponse(401, { error: { code: 'UNAUTHORIZED' } });
      }
      throw new Error(`unexpected URL ${url}`);
    };

    const client = await signedInClient(fetchImpl);
    await assert.rejects(() => client.request('/posts'), SocialSessionError);
    assert.equal(client.getAccessToken(), null, `status ${terminalStatus} must clear the session`);
  }
});

test('Ask posts only a bounded question to the selected chat using the session and caller cancellation', async () => {
  const sent = [];
  const client = await signedInClient(async (url, init) => {
    if (url.endsWith('/session/login')) return jsonResponse(200, authPayload('access-chat', 'refresh-chat'));
    sent.push({ url, init });
    return jsonResponse(200, { mode: 'NOT_FOUND' });
  });
  const { signal } = new AbortController();
  await assert.rejects(client.askConversation('../other', 'when?'), TypeError);
  await assert.rejects(client.askConversation('alice', ' '), TypeError);
  await assert.rejects(client.askConversation('alice', 'x'.repeat(501)), TypeError);
  const response = await client.askConversation('alice', '  Họp lúc nào?  ', { signal });
  assert.equal(response.mode, 'NOT_FOUND');
  assert.equal(sent.length, 1);
  const [{ url, init }] = sent;
  assert.equal(url, '/api/social/v1/chat/conversations/alice/ask');
  assert.equal(init.method, 'POST');
  assert.equal(init.headers.Authorization, 'Bearer access-chat');
  assert.equal(init.cache, 'no-store');
  assert.equal(init.credentials, 'omit');
  assert.equal(init.signal, signal);
  assert.deepEqual(JSON.parse(init.body), { question: 'Họp lúc nào?', language: 'AUTO' });
});

test('Ask forwards only the latest three complete verified prior turns', async () => {
  const sent = [];
  const client = await signedInClient(async (url, init) => {
    if (url.endsWith('/session/login')) return jsonResponse(200, authPayload('access-chat', 'refresh-chat'));
    sent.push({ url, init });
    return jsonResponse(200, { mode: 'LLM' });
  });
  const turns = [
    { question: 'Q1', answer: 'A1', receipt: 'r1', extra: 'drop' },
    { question: 'Q2', answer: 'A2', receipt: 'r2' },
    { question: 'Q3', answer: 'A3', receipt: 'r3' },
    { question: 'Q4', answer: 'A4', receipt: 'r4' },
    { question: 'missing receipt', answer: 'A5', receipt: ' ' },
  ];
  await client.askConversation('alice', ' Còn địa điểm? ', { verifiedPriorTurns: turns });
  assert.equal(sent.length, 1);
  assert.deepEqual(JSON.parse(sent[0].init.body), {
    question: 'Còn địa điểm?',
    language: 'AUTO',
    verifiedPriorTurns: [
      { question: 'Q2', answer: 'A2', receipt: 'r2' },
      { question: 'Q3', answer: 'A3', receipt: 'r3' },
      { question: 'Q4', answer: 'A4', receipt: 'r4' },
    ],
  });
});

test('Rate-limited Ask errors expose the Retry-After header alongside the payload details', async () => {
  const client = await signedInClient(async (url) => {
    if (url.endsWith('/session/login')) return jsonResponse(200, authPayload('access-ask', 'refresh-ask'));
    return jsonResponse(429, {
      error: { code: 'RATE_LIMITED', details: { retryAfterSeconds: 7 } },
    }, { 'Retry-After': '9' });
  });
  await assert.rejects(() => client.askConversation('alice', 'when?'), (error) => {
    assert.equal(error instanceof SocialApiError, true);
    assert.equal(error.status, 429);
    assert.equal(error.payload?.error?.details?.retryAfterSeconds, 7);
    assert.equal(error.retryAfterSeconds, 9);
    return true;
  });
});

test('Google link nonce refreshes a near-expiry access token before requesting the nonce', async () => {
  const calls = [];
  const client = createSocialClient(async (url, init) => {
    calls.push({ url, init });
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, { ...authPayload('access-1', 'refresh-1'), accessTokenExpiresIn: 60 });
    }
    if (url === '/api/social/v1/session/refresh') {
      return jsonResponse(200, authPayload('access-2', 'refresh-2'));
    }
    if (url === '/api/social/v1/account/identities/google/nonce') {
      return jsonResponse(200, { nonce: 'nonce-link-2', expiresInSeconds: 300 });
    }
    throw new Error(`unexpected URL ${url}`);
  });

  await client.login('user@example.com', 'correct horse battery staple');
  const nonce = await client.requestGoogleLinkNonce();

  assert.equal(nonce.nonce, 'nonce-link-2');
  assert.deepEqual(calls.map((call) => call.url), [
    '/api/social/v1/session/login',
    '/api/social/v1/session/refresh',
    '/api/social/v1/account/identities/google/nonce',
  ]);
  assert.equal(calls[2].init.headers.Authorization, 'Bearer access-2');
  assert.equal(client.getAccessToken(), 'access-2');
});

test('group and friend requests use authenticated, bounded social routes', async () => {
  const calls = [];
  const client = await signedInClient(async (url, init) => {
    if (url.endsWith('/session/login')) return jsonResponse(200, authPayload('test-access', 'test-refresh'));
    calls.push([url, init.method, init.body, init.headers.Authorization]);
    return jsonResponse(204);
  });
  await client.createGroupConversation({ title: ' Team ', memberIds: ['a', ' b ', 'a'] });
  await client.getFriendOverview();
  const actions = ['request', 'accept', 'decline', 'cancel', 'hide'];
  for (const action of actions) await client.changeFriendship('u', action);
  const base = '/api/social/v1/chat/';
  assert.deepEqual(calls[0].slice(0, 3), [base + 'conversations/group', 'POST', JSON.stringify({ title: 'Team', memberIds: ['a', 'b'] })]);
  assert.deepEqual(calls[1].slice(0, 2), [base + 'friends/overview', 'GET']);
  assert.deepEqual(calls.slice(2).map(call => call.slice(0, 2)), actions.map(a => [base + 'friends/u/' + a, 'POST']));
  assert.ok(calls.every(call => call[3] === 'Bearer test-access'));
  await assert.rejects(client.changeFriendship('../u', 'accept'), TypeError);
  await assert.rejects(client.changeFriendship('u', 'unknown'), TypeError);
  await assert.rejects(client.createGroupConversation({ title: ' ', memberIds: ['a', 'b'] }), TypeError);
  await assert.rejects(client.createGroupConversation({ title: 'x'.repeat(81), memberIds: ['a', 'b'] }), TypeError);
  await assert.rejects(client.createGroupConversation({ title: 'Team', memberIds: ['a', 'a'] }), TypeError);
  await assert.rejects(client.createGroupConversation({ title: 'Team', memberIds: Array.from({ length: 201 }, (_, i) => String(i)) }), TypeError);
  assert.equal(calls.length, 7);
});

test('social chat parity helpers call pins, archive and group endpoints with validated payloads', async () => {
  const calls = [];
  const client = await signedInClient(async (url, init) => {
    calls.push({ url, init });
    if (url === '/api/social/v1/session/login') {
      return jsonResponse(200, authPayload('access-chat', 'refresh-chat'));
    }
    if (url.endsWith('/conversations/group')) {
      return jsonResponse(201, { id: '77777777-7777-4777-8777-777777777777', type: 'GROUP', members: [] });
    }
    if (/\/pins\/[^/]+$/.test(url)) {
      return jsonResponse(204, null);
    }
    if (url.endsWith('/pins')) {
      return init.method === 'GET'
        ? jsonResponse(200, [{ messageId: '44444444-4444-4444-4444-444444444444' }])
        : jsonResponse(204, null);
    }
    if (url.endsWith('/archive')) {
      return jsonResponse(204, null);
    }
    throw new Error(`unexpected URL ${url}`);
  });
  const conv = '33333333-3333-3333-3333-333333333333';
  const message = '44444444-4444-4444-4444-444444444444';

  const pins = await client.listConversationPins(conv);
  assert.deepEqual(pins, [{ messageId: message }]);
  await client.pinConversationMessage(conv, message);
  await client.unpinConversationMessage(conv, message);
  await client.setConversationArchived(conv, true);
  await client.setConversationArchived(conv, false);
  await client.createGroupConversation({ title: '  Team lunch  ', memberIds: ['u-1', ' u-2 ', 'u-1'] });

  const chatCalls = calls.slice(1);
  assert.equal(chatCalls.length, 6);
  for (const call of chatCalls) {
    assert.equal(call.url.startsWith('/api/social/v1/chat/'), true, call.url);
    assert.equal(call.init.credentials, 'omit');
    assert.equal(call.init.cache, 'no-store');
    assert.equal(call.init.headers.Authorization, 'Bearer access-chat');
  }
  assert.equal(chatCalls[0].url, `/api/social/v1/chat/conversations/${conv}/pins`);
  assert.equal(chatCalls[0].init.method, 'GET');
  assert.equal(chatCalls[1].url, `/api/social/v1/chat/conversations/${conv}/pins`);
  assert.equal(chatCalls[1].init.method, 'POST');
  assert.deepEqual(JSON.parse(chatCalls[1].init.body), { messageId: message });
  assert.equal(chatCalls[2].url, `/api/social/v1/chat/conversations/${conv}/pins/${message}`);
  assert.equal(chatCalls[2].init.method, 'DELETE');
  assert.equal(chatCalls[3].url, `/api/social/v1/chat/conversations/${conv}/archive`);
  assert.equal(chatCalls[3].init.method, 'PUT');
  assert.equal(chatCalls[4].url, `/api/social/v1/chat/conversations/${conv}/archive`);
  assert.equal(chatCalls[4].init.method, 'DELETE');
  assert.equal(chatCalls[5].url, '/api/social/v1/chat/conversations/group');
  assert.equal(chatCalls[5].init.method, 'POST');
  assert.deepEqual(JSON.parse(chatCalls[5].init.body), {
    title: 'Team lunch',
    memberIds: ['u-1', 'u-2'],
  });

  const callsBeforeValidation = calls.length;
  await assert.rejects(() => client.createGroupConversation({ title: '', memberIds: ['u-1', 'u-2'] }), /Group title/);
  await assert.rejects(() => client.createGroupConversation({ title: 'x'.repeat(81), memberIds: ['u-1', 'u-2'] }), /Group title/);
  await assert.rejects(() => client.createGroupConversation({ title: 'Team', memberIds: ['u-1'] }), /two other members/);
  await assert.rejects(() => client.createGroupConversation({ title: 'Team', memberIds: ['u-1', 'u-1'] }), /two other members/);
  await assert.rejects(() => client.createGroupConversation({ title: 'Team', memberIds: 'u-1' }), /two other members/);
  await assert.rejects(() => client.pinConversationMessage(conv, 'bad/id'), TypeError);
  await assert.rejects(() => client.listConversationPins(''), TypeError);
  assert.equal(calls.length, callsBeforeValidation, 'client-side validation must not issue requests');
});

test('protected session accepts proof without a JSON refresh credential, including restore', async () => {
  const calls = [];
  const client = createSocialClient(async (url, init) => {
    calls.push({ url, init });
    if (url.endsWith('/logout')) return jsonResponse(204);
    return jsonResponse(200, authPayload('access', undefined), { [LOGOUT_PROOF_HEADER]: ORIGINAL_LOGOUT_PROOF });
  });
  await client.login('a@example.com', 'secret');
  await client.logout();
  assert.equal(calls[1].init.headers[LOGOUT_PROOF_HEADER], ORIGINAL_LOGOUT_PROOF);
  assert.equal((await client.restoreSession()).user.id, authPayload().user.id);
});
