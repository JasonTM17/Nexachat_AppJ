import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  ApiException,
  SESSION_EXPIRED_KEY,
  api,
  auditExportPath,
  exportAuditCsv,
  login,
  revokeSession,
  tokenStore,
} from '../../src/api';
import { SESSION_SYNC_STORAGE_KEY } from '../../src/lib/sessionSync';

const jsonResponse = (status: number, body: unknown) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((resolvePromise) => { resolve = resolvePromise; });
  return { promise, resolve };
}

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
  tokenStore.clear();
  sessionStorage.clear();
  localStorage.clear();
});

describe('api', () => {
  it('sends Authorization when a token is stored', async () => {
    tokenStore.set('acc', 'ref');
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse(200, { ok: true }));
    vi.stubGlobal('fetch', fetchMock);
    await api('/api/v1/admin/me');
    const headers = (fetchMock.mock.calls[0][1] as RequestInit).headers as Record<string, string>;
    expect(headers.Authorization).toBe('Bearer acc');
  });

  it('exports audit CSV with bearer auth, no-store fetch options and no token in the URL', async () => {
    tokenStore.set('acc', 'ref');
    const fetchMock = vi.fn().mockResolvedValue(new Response('id,createdAt\r\n', {
      status: 200,
      headers: { 'Content-Type': 'text/csv; charset=utf-8' },
    }));
    vi.stubGlobal('fetch', fetchMock);

    expect(auditExportPath('')).toBe('/api/v1/admin/audit/export');
    const filters = new URLSearchParams({ action: 'AUDIT_EXPORT', targetType: 'USER' });
    expect(auditExportPath(filters)).toBe(
      '/api/v1/admin/audit/export?action=AUDIT_EXPORT&targetType=USER',
    );

    const blob = await exportAuditCsv(filters);
    // jsdom's Response.blob() can come from a different realm than the test's
    // global Blob constructor, so assert its behavior and MIME metadata instead
    // of cross-realm identity.
    expect(blob.size).toBe('id,createdAt\r\n'.length);
    expect(blob.type).toContain('text/csv');
    expect(await blob.text()).toBe('id,createdAt\r\n');
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/v1/admin/audit/export?action=AUDIT_EXPORT&targetType=USER');
    expect(url).not.toContain('acc');
    expect((init.headers as Record<string, string>).Authorization).toBe('Bearer acc');
    expect(init.cache).toBe('no-store');
    expect(init.credentials).toBe('omit');
    expect(init.redirect).toBe('error');
    expect(init.method).toBe('GET');
  });

  it('throws ApiException with the envelope code on error', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        jsonResponse(403, { error: { code: 'FORBIDDEN', message: 'no' } }),
      ),
    );
    await expect(api('/x', { auth: false })).rejects.toMatchObject({
      status: 403,
      code: 'FORBIDDEN',
    });
  });

  it.each([
    ['body preferred', 429, { error: { details: { retryAfterSeconds: 12 } } }, '60', 12],
    ['proxy response', 429, 'Not JSON', '9', 9],
    ['invalid duration', 429, { error: { details: { retryAfterSeconds: -1 } } }, '1.5', undefined],
    ['unrelated failure', 503, { error: { details: { retryAfterSeconds: 12 } } }, '9', undefined],
  ])('accepts a positive whole retry delay for throttling only (%s)', async (_, status, body, header, expected) => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(
      typeof body === 'string' ? body : JSON.stringify(body),
      { status, headers: { 'Retry-After': header } },
    )));
    await expect(api('/x', { auth: false })).rejects.toMatchObject({ retryAfterSeconds: expected });
  });

  it('resolves undefined for 204 and for an empty 200 body', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(new Response(null, { status: 204 })));
    await expect(api('/x', { method: 'POST' })).resolves.toBeUndefined();
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(new Response('', { status: 200 })));
    await expect(api('/x', { method: 'POST' })).resolves.toBeUndefined();
  });

  it('refreshes once on 401 then retries', async () => {
    tokenStore.set('old', 'good-refresh');
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
      .mockResolvedValueOnce(
        jsonResponse(200, { accessToken: 'new-acc', refreshToken: 'new-ref' }),
      )
      .mockResolvedValueOnce(jsonResponse(200, { me: true }));
    vi.stubGlobal('fetch', fetchMock);
    const out = await api('/api/v1/admin/me');
    expect(out).toEqual({ me: true });
    expect(tokenStore.access).toBe('new-acc');
    expect(fetchMock).toHaveBeenCalledTimes(3);
  });

  it('rotates an access JWT whose exp already passed on 401 without ending the session', async () => {
    const b64url = (value: string) =>
      btoa(value).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
    const jwt = (exp: number) =>
      `${b64url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }))}.${b64url(JSON.stringify({ sub: 'admin-1', exp }))}.sig`;
    const expiredAccess = jwt(Math.floor(Date.now() / 1000) - 60);
    const refreshedAccess = jwt(Math.floor(Date.now() / 1000) + 900);
    tokenStore.set(expiredAccess, 'good-refresh');
    const expired = vi.fn();
    window.addEventListener('admin:session-expired', expired);
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
      .mockResolvedValueOnce(
        jsonResponse(200, { accessToken: refreshedAccess, refreshToken: 'new-ref' }),
      )
      .mockResolvedValueOnce(jsonResponse(200, { userId: 'admin-1', role: 'ADMIN' }));
    vi.stubGlobal('fetch', fetchMock);
    try {
      await expect(api('/api/v1/admin/me')).resolves.toEqual({ userId: 'admin-1', role: 'ADMIN' });
      expect(fetchMock).toHaveBeenCalledTimes(3);
      expect(tokenStore.access).toBe(refreshedAccess);
      expect(tokenStore.refresh).toBe('new-ref');
      expect(expired).not.toHaveBeenCalled();
      expect(sessionStorage.getItem(SESSION_EXPIRED_KEY)).toBeNull();
    } finally {
      window.removeEventListener('admin:session-expired', expired);
    }
  });

  it('ends a session with an expired access JWT cleanly when the refresh token is rejected', async () => {
    tokenStore.set('expired-access', 'revoked-refresh');
    const events: string[] = [];
    const onExpired = () => events.push('expired');
    window.addEventListener('admin:session-expired', onExpired);
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'INVALID_REFRESH' } }));
    vi.stubGlobal('fetch', fetchMock);
    try {
      const err = await api('/api/v1/admin/me').catch((e: unknown) => e);
      expect(err).toBeInstanceOf(ApiException);
      // One refresh attempt and no retry loop once the refresh is refused.
      expect(fetchMock).toHaveBeenCalledTimes(2);
      expect(tokenStore.access).toBeNull();
      expect(tokenStore.refresh).toBeNull();
      expect(sessionStorage.getItem(SESSION_EXPIRED_KEY)).toBe('1');
      expect(events).toEqual(['expired']);
    } finally {
      window.removeEventListener('admin:session-expired', onExpired);
    }
  });

  it('discards refresh credentials received after signing out', async () => {
    tokenStore.set('session-a', 'refresh-a');
    const parsing = deferred<void>();
    const body = deferred<{ accessToken: string; refreshToken: string }>();
    const refreshed = jsonResponse(200, {});
    vi.spyOn(refreshed, 'json').mockImplementation(() => {
      parsing.resolve();
      return body.promise;
    });
    const fetchMock = vi.fn()
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
      .mockResolvedValueOnce(refreshed)
      .mockResolvedValue(jsonResponse(200, { ok: true }));
    vi.stubGlobal('fetch', fetchMock);

    const pending = api('/api/v1/admin/me');
    await parsing.promise;
    tokenStore.clear();
    body.resolve({ accessToken: 'rotated-a', refreshToken: 'rotated-refresh-a' });

    await expect(pending).rejects.toBeInstanceOf(ApiException);
    expect(tokenStore.access).toBeNull();
    expect(tokenStore.refresh).toBeNull();
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it('never refreshes or retries a delayed 401 under a replacement session', async () => {
    tokenStore.set('session-a', 'refresh-a');
    const response = deferred<Response>();
    const fetchMock = vi.fn()
      .mockReturnValueOnce(response.promise)
      .mockResolvedValueOnce(jsonResponse(200, { accessToken: 'rotated-b', refreshToken: 'rotated-refresh-b' }))
      .mockResolvedValue(jsonResponse(200, { ok: true }));
    vi.stubGlobal('fetch', fetchMock);

    const pending = api('/api/v1/admin/actions', { method: 'POST', body: { id: 'fixture' } });
    tokenStore.set('session-b', 'refresh-b');
    response.resolve(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }));

    await expect(pending).rejects.toBeInstanceOf(ApiException);
    expect(tokenStore.access).toBe('session-b');
    expect(tokenStore.refresh).toBe('refresh-b');
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('ignores a delayed sign-in response after replacing the session', async () => {
    const response = deferred<Response>();
    vi.stubGlobal('fetch', vi.fn().mockReturnValueOnce(response.promise));

    const pending = login('fixture-account', 'fixture-password');
    tokenStore.set('session-b', 'refresh-b');
    response.resolve(jsonResponse(200, { accessToken: 'session-a', refreshToken: 'refresh-a' }));

    await expect(pending).rejects.toMatchObject({ code: 'ABORTED' });
    expect(tokenStore.access).toBe('session-b');
    expect(tokenStore.refresh).toBe('refresh-b');
  });

  it('keeps a replacement session and its refresh intact when the older refresh fails', async () => {
    tokenStore.set('session-a', 'refresh-a');
    const oldStarted = deferred<void>();
    const oldRefresh = deferred<Response>();
    const freshRefresh = deferred<Response>();
    const refreshTokens: string[] = [];
    const expired = vi.fn();
    window.addEventListener('admin:session-expired', expired);
    const fetchMock = vi.fn((url: string, init: RequestInit) => {
      if (url.endsWith('/auth/refresh')) {
        const { refreshToken } = JSON.parse(init.body as string) as { refreshToken: string };
        refreshTokens.push(refreshToken);
        if (refreshToken === 'refresh-a') {
          oldStarted.resolve();
          return oldRefresh.promise;
        }
        return freshRefresh.promise;
      }
      const headers = init.headers as Record<string, string>;
      return Promise.resolve(headers.Authorization === 'Bearer rotated-b'
        ? jsonResponse(200, { ok: true })
        : jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }));
    });
    vi.stubGlobal('fetch', fetchMock);

    const interrupted = api('/first');
    const interruptedResult = interrupted.catch((error: unknown) => error);
    await oldStarted.promise;
    tokenStore.set('session-b', 'refresh-b');
    const current = api('/second');
    const currentResult = current.catch((error: unknown) => error);

    try {
      await vi.waitFor(() => expect(refreshTokens).toEqual(['refresh-a', 'refresh-b']), { timeout: 250 });
      const currentKey = sessionStorage.getItem('admin.idempotencyKey');
      expect(currentKey).not.toBeNull();
      oldRefresh.resolve(jsonResponse(401, { error: { code: 'INVALID_REFRESH' } }));

      expect(await interruptedResult).toBeInstanceOf(ApiException);
      expect(expired).not.toHaveBeenCalled();
      expect(tokenStore.access).toBe('session-b');
      expect(sessionStorage.getItem('admin.idempotencyKey')).toBe(currentKey);

      const joining = api('/third');
      await Promise.resolve();
      freshRefresh.resolve(jsonResponse(200, { accessToken: 'rotated-b', refreshToken: 'rotated-refresh-b' }));
      await expect(Promise.all([current, joining])).resolves.toEqual([{ ok: true }, { ok: true }]);
      expect(refreshTokens).toEqual(['refresh-a', 'refresh-b']);
      expect(tokenStore.access).toBe('rotated-b');
    } finally {
      oldRefresh.resolve(jsonResponse(401, { error: { code: 'INVALID_REFRESH' } }));
      freshRefresh.resolve(jsonResponse(401, { error: { code: 'INVALID_REFRESH' } }));
      await Promise.all([interruptedResult, currentResult]);
      window.removeEventListener('admin:session-expired', expired);
    }
  });

  it('gives up when refresh fails', async () => {
    tokenStore.set('old', 'bad-refresh');
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'X' } }));
    vi.stubGlobal('fetch', fetchMock);
    await expect(api('/api/v1/admin/me')).rejects.toBeInstanceOf(ApiException);
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it('expires the session on 401 when refreshToken is missing (A4-1)', async () => {
    sessionStorage.setItem('admin.accessToken', 'stale-access');
    sessionStorage.removeItem('admin.refreshToken');
    const events: string[] = [];
    const onExpired = () => events.push('expired');
    window.addEventListener('admin:session-expired', onExpired);
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } })));
    try {
      await expect(api('/api/v1/admin/me')).rejects.toBeInstanceOf(ApiException);
      expect(tokenStore.access).toBeNull();
      expect(tokenStore.refresh).toBeNull();
      expect(events).toEqual(['expired']);
      expect(sessionStorage.getItem('admin.sessionExpired')).toBe('1');
    } finally {
      window.removeEventListener('admin:session-expired', onExpired);
    }
  });

  it('treats a failed refresh as an expired session: clears tokens and signals', async () => {
    tokenStore.set('old', 'bad-refresh');
    const events: string[] = [];
    const onExpired = () => events.push('expired');
    window.addEventListener('admin:session-expired', onExpired);
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'INVALID_REFRESH' } }));
    vi.stubGlobal('fetch', fetchMock);
    await expect(api('/api/v1/admin/me')).rejects.toBeInstanceOf(ApiException);
    expect(tokenStore.access).toBeNull();
    expect(tokenStore.refresh).toBeNull();
    expect(events).toEqual(['expired']);
    expect(sessionStorage.getItem('admin.sessionExpired')).toBe('1');
    window.removeEventListener('admin:session-expired', onExpired);
    sessionStorage.clear();
  });

  it('broadcasts expiry to other tabs without writing tokens to localStorage', async () => {
    tokenStore.set('secret-access', 'secret-refresh');
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'INVALID_REFRESH' } }));
    vi.stubGlobal('fetch', fetchMock);

    await expect(api('/api/v1/admin/me')).rejects.toBeInstanceOf(ApiException);
    const raw = localStorage.getItem(SESSION_SYNC_STORAGE_KEY);
    expect(raw).not.toBeNull();
    expect(JSON.parse(raw ?? '{}')).toMatchObject({ type: 'expired' });
    expect(raw).not.toContain('secret-access');
    expect(raw).not.toContain('secret-refresh');
  });

  it('does not signal expiry when there is no refresh token at all', async () => {
    const events: string[] = [];
    const onExpired = () => events.push('expired');
    window.addEventListener('admin:session-expired', onExpired);
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } })),
    );
    await expect(api('/x')).rejects.toBeInstanceOf(ApiException);
    expect(events).toEqual([]);
    window.removeEventListener('admin:session-expired', onExpired);
  });

  it('reserves an Idempotency-Key before refreshing and drops it on success', async () => {
    tokenStore.set('old', 'good-refresh');
    let reservedKey = '';
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
      .mockImplementationOnce((_url: string, init: RequestInit) => {
        // The key is already in storage when the request leaves.
        reservedKey = (
          JSON.parse(sessionStorage.getItem('admin.idempotencyKey') ?? '{}') as { key?: string }
        ).key ?? '';
        expect((init.headers as Record<string, string>)['Idempotency-Key']).toBe(reservedKey);
        return Promise.resolve(
          jsonResponse(200, { accessToken: 'new-acc', refreshToken: 'new-ref' }),
        );
      })
      .mockResolvedValueOnce(jsonResponse(200, { me: true }));
    vi.stubGlobal('fetch', fetchMock);

    await expect(api('/api/v1/admin/me')).resolves.toEqual({ me: true });
    expect(reservedKey).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
    expect(sessionStorage.getItem('admin.idempotencyKey')).toBeNull();
  });

  it('shares one reserved key with a second request that joins the refresh mid-flight', async () => {
    tokenStore.set('old', 'good-refresh');
    let releaseRefresh: (res: Response) => void = () => {};
    const headerKeys: string[] = [];
    let plainCalls = 0;
    const fetchMock = vi.fn().mockImplementation((url: string, init: RequestInit) => {
      if (url.endsWith('/auth/refresh')) {
        headerKeys.push((init.headers as Record<string, string>)['Idempotency-Key']);
        return new Promise<Response>((resolve) => {
          releaseRefresh = resolve;
        });
      }
      plainCalls += 1;
      return Promise.resolve(
        plainCalls <= 2
          ? jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } })
          : jsonResponse(200, { ok: true }),
      );
    });
    vi.stubGlobal('fetch', fetchMock);

    const first = api('/a');
    const second = api('/b');
    await new Promise((r) => setTimeout(r, 0));
    expect(headerKeys).toHaveLength(1);

    releaseRefresh(jsonResponse(200, { accessToken: 'new-acc', refreshToken: 'new-ref' }));
    await expect(Promise.all([first, second])).resolves.toEqual([
      { ok: true },
      { ok: true },
    ]);
    expect(sessionStorage.getItem('admin.idempotencyKey')).toBeNull();
  });

  it('mints a new key when the stored one is bound to another refresh token', async () => {
    tokenStore.set('old', 'good-refresh');
    sessionStorage.setItem(
      'admin.idempotencyKey',
      JSON.stringify({ key: 'stale-key', refreshHash: 'deadbeef' }),
    );
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
      .mockImplementationOnce((_url: string, init: RequestInit) => {
        expect((init.headers as Record<string, string>)['Idempotency-Key']).not.toBe('stale-key');
        return Promise.resolve(
          jsonResponse(200, { accessToken: 'new-acc', refreshToken: 'new-ref' }),
        );
      })
      .mockResolvedValueOnce(jsonResponse(200, { me: true }));
    vi.stubGlobal('fetch', fetchMock);

    await api('/api/v1/admin/me');
    expect(fetchMock).toHaveBeenCalledTimes(3);
  });

  it('drops the reserved key when the refresh expires the session', async () => {
    tokenStore.set('old', 'bad-refresh');
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'INVALID_REFRESH' } }));
    vi.stubGlobal('fetch', fetchMock);

    await expect(api('/api/v1/admin/me')).rejects.toBeInstanceOf(ApiException);
    expect(sessionStorage.getItem('admin.idempotencyKey')).toBeNull();
  });

  it('keeps an Idempotency-Key refresh usable when randomUUID is unavailable but getRandomValues exists', async () => {
    tokenStore.set('old', 'good-refresh');
    const originalCrypto = globalThis.crypto;
    vi.stubGlobal('crypto', {
      getRandomValues: (array: Uint8Array) => {
        for (let i = 0; i < array.length; i += 1) array[i] = i;
        return array;
      },
    });
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
      .mockImplementationOnce((_url: string, init: RequestInit) => {
        const key = (init.headers as Record<string, string>)['Idempotency-Key'];
        expect(key).toBe('00010203-0405-4607-8809-0a0b0c0d0e0f');
        return Promise.resolve(jsonResponse(200, { accessToken: 'new-acc', refreshToken: 'new-ref' }));
      })
      .mockResolvedValueOnce(jsonResponse(200, { me: true }));
    vi.stubGlobal('fetch', fetchMock);

    try {
      await expect(api('/api/v1/admin/me')).resolves.toEqual({ me: true });
    } finally {
      vi.stubGlobal('crypto', originalCrypto);
    }
  });

  it('omits the Idempotency-Key header when no cryptographic source exists', async () => {
    tokenStore.set('old', 'good-refresh');
    vi.stubGlobal('crypto', undefined);
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
      .mockImplementationOnce((_url: string, init: RequestInit) => {
        expect(Object.keys(init.headers as Record<string, string>)).not.toContain('Idempotency-Key');
        return Promise.resolve(jsonResponse(200, { accessToken: 'new-acc', refreshToken: 'new-ref' }));
      })
      .mockResolvedValueOnce(jsonResponse(200, { me: true }));
    vi.stubGlobal('fetch', fetchMock);

    await expect(api('/api/v1/admin/me')).resolves.toEqual({ me: true });
    expect(sessionStorage.getItem('admin.idempotencyKey')).toBeNull();
  });

  it('keeps logout and its refresh fallback alive across tab close and revokes the rotated lineage', async () => {
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
      .mockResolvedValueOnce(jsonResponse(200, { accessToken: 'new-acc', refreshToken: 'new-ref' }))
      .mockResolvedValueOnce(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetchMock);

    await expect(revokeSession('ref-a', 'expired-access')).resolves.toBe(true);

    expect(fetchMock).toHaveBeenCalledTimes(3);
    expect(fetchMock.mock.calls[0][0]).toBe('/api/v1/auth/logout');
    expect((fetchMock.mock.calls[0][1] as RequestInit).keepalive).toBe(true);
    expect(fetchMock.mock.calls[1][0]).toBe('/api/v1/auth/refresh');
    expect((fetchMock.mock.calls[1][1] as RequestInit).keepalive).toBe(true);
    expect(JSON.parse(fetchMock.mock.calls[1][1].body as string)).toEqual({ refreshToken: 'ref-a' });
    expect(fetchMock.mock.calls[2][0]).toBe('/api/v1/auth/logout');
    expect((fetchMock.mock.calls[2][1] as RequestInit).keepalive).toBe(true);
    const headers = fetchMock.mock.calls[2][1].headers as Record<string, string>;
    expect(headers.Authorization).toBe('Bearer new-acc');
    expect(JSON.parse(fetchMock.mock.calls[2][1].body as string)).toEqual({ refreshToken: 'new-ref' });
  });

  it('reports unconfirmed revocation for non-401 failures, failed refresh/retry, and network errors', async () => {
    const cases: Array<{ name: string; responses: Array<Response | Error>; expectedCalls: number }> = [
      { name: 'logout 503', responses: [jsonResponse(503, { error: { code: 'INTERNAL_ERROR' } })], expectedCalls: 1 },
      { name: 'logout 429', responses: [jsonResponse(429, { error: { code: 'RATE_LIMITED' } })], expectedCalls: 1 },
      {
        name: 'refresh rejected after expired access',
        responses: [
          jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }),
          jsonResponse(401, { error: { code: 'REFRESH_TOKEN_INVALID' } }),
        ],
        expectedCalls: 2,
      },
      {
        name: 'rotated logout retry fails',
        responses: [
          jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }),
          jsonResponse(200, { accessToken: 'new-acc', refreshToken: 'new-ref' }),
          jsonResponse(500, { error: { code: 'INTERNAL_ERROR' } }),
        ],
        expectedCalls: 3,
      },
      { name: 'network failure', responses: [new TypeError('offline')], expectedCalls: 1 },
    ];
    for (const entry of cases) {
      const queue = [...entry.responses];
      const fetchMock = vi.fn().mockImplementation(() => {
        const next = queue.shift();
        if (next instanceof Error) return Promise.reject(next);
        return Promise.resolve(next);
      });
      vi.stubGlobal('fetch', fetchMock);
      await expect(revokeSession('ref-a', 'expired-access'), entry.name).resolves.toBe(false);
      expect(fetchMock, entry.name).toHaveBeenCalledTimes(entry.expectedCalls);
    }
  });

  it('times out a hung logout request so unconfirmed revocation can surface', async () => {
    vi.useFakeTimers();
    const fetchMock = vi.fn().mockImplementation((_url: string, init: RequestInit) =>
      new Promise<Response>((_resolve, reject) => {
        init.signal?.addEventListener('abort', () =>
          reject(new DOMException('Aborted', 'AbortError')),
        );
      }),
    );
    vi.stubGlobal('fetch', fetchMock);

    let settled = false;
    const pending = revokeSession('ref-a', 'access-a');
    void pending.then(() => {
      settled = true;
    });
    const assertion = expect(pending).resolves.toBe(false);
    await vi.advanceTimersByTimeAsync(14_999);
    expect(settled).toBe(false);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1);
    await assertion;
    expect(settled).toBe(true);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect((fetchMock.mock.calls[0][1] as RequestInit).signal).toBeInstanceOf(AbortSignal);
  });

  it('times out a hung refresh fallback during logout and reports unconfirmed revocation', async () => {
    vi.useFakeTimers();
    let calls = 0;
    const fetchMock = vi.fn().mockImplementation((url: string, init: RequestInit) => {
      calls += 1;
      if (url.endsWith('/auth/logout')) {
        return Promise.resolve(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }));
      }
      return new Promise<Response>((_resolve, reject) => {
        init.signal?.addEventListener('abort', () =>
          reject(new DOMException('Aborted', 'AbortError')),
        );
      });
    });
    vi.stubGlobal('fetch', fetchMock);

    const pending = revokeSession('ref-a', 'expired-access');
    const assertion = expect(pending).resolves.toBe(false);
    await vi.advanceTimersByTimeAsync(15_000);
    await assertion;
    expect(calls).toBe(2);
  });

  it('confirms a direct 204 logout and needs no request when there is no refresh token to revoke', async () => {
    const direct = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', direct);
    await expect(revokeSession('ref-a', 'access-a')).resolves.toBe(true);
    expect(direct).toHaveBeenCalledTimes(1);
    expect(direct.mock.calls[0][0]).toBe('/api/v1/auth/logout');
    expect((direct.mock.calls[0][1] as RequestInit).keepalive).toBe(true);

    const empty = vi.fn();
    vi.stubGlobal('fetch', empty);
    await expect(revokeSession(null, 'access-a')).resolves.toBe(true);
    expect(empty).not.toHaveBeenCalled();
  });

  it('rejects a hung request as a retryable TIMEOUT ApiException', async () => {
    vi.useFakeTimers();
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((_url: string, init: RequestInit) => {
        return new Promise((_resolve, reject) => {
          init.signal?.addEventListener('abort', () =>
            reject(new DOMException('Aborted', 'AbortError')),
          );
        });
      }),
    );

    const pending = api('/api/v1/admin/users', { auth: false });
    const assertion = expect(pending).rejects.toMatchObject({ status: 0, code: 'TIMEOUT' });
    await vi.advanceTimersByTimeAsync(15_000);
    await assertion;
  });

  it('times overview and health out sooner than other endpoints', async () => {
    vi.useFakeTimers();
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((_url: string, init: RequestInit) => {
        return new Promise((_resolve, reject) => {
          init.signal?.addEventListener('abort', () =>
            reject(new DOMException('Aborted', 'AbortError')),
          );
        });
      }),
    );

    const pending = api('/api/v1/admin/system/health', { auth: false });
    const assertion = expect(pending).rejects.toMatchObject({ status: 0, code: 'TIMEOUT' });
    await vi.advanceTimersByTimeAsync(10_000);
    await assertion;
  });

  it('times out a hung /auth/refresh request and clears refreshing so a later call can retry', async () => {
    vi.useFakeTimers();
    tokenStore.set('old', 'good-refresh');
    let refreshAttempts = 0;
    const fetchMock = vi.fn().mockImplementation((url: string, init?: RequestInit) => {
      if (url.endsWith('/auth/refresh')) {
        refreshAttempts += 1;
        if (refreshAttempts === 1) {
          return new Promise<Response>((_resolve, reject) => {
            init?.signal?.addEventListener('abort', () =>
              reject(new DOMException('Aborted', 'AbortError')),
            );
          });
        }
        return Promise.resolve(jsonResponse(200, { accessToken: 'new-acc', refreshToken: 'new-ref' }));
      }
      if (refreshAttempts < 2) {
        return Promise.resolve(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }));
      }
      return Promise.resolve(jsonResponse(200, { me: true }));
    });
    vi.stubGlobal('fetch', fetchMock);

    const first = api('/api/v1/admin/me');
    const firstAssertion = expect(first).rejects.toBeInstanceOf(ApiException);
    await vi.advanceTimersByTimeAsync(15_000);
    await firstAssertion;
    expect(refreshAttempts).toBe(1);

    tokenStore.set('old-2', 'good-refresh-2');
    const second = await api('/api/v1/admin/me');
    expect(second).toEqual({ me: true });
    expect(refreshAttempts).toBe(2);
  });

  it('grants a fresh timeout budget to the retry after token refresh and expires if retry still returns 401', async () => {
    tokenStore.set('old', 'good-refresh');
    const events: string[] = [];
    const onExpired = () => events.push('expired');
    window.addEventListener('admin:session-expired', onExpired);
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
      .mockResolvedValueOnce(jsonResponse(200, { accessToken: 'new-acc', refreshToken: 'new-ref' }))
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_REVOKED' } }));
    vi.stubGlobal('fetch', fetchMock);

    await expect(api('/api/v1/admin/me')).rejects.toBeInstanceOf(ApiException);
    expect(events).toEqual(['expired']);
    expect(tokenStore.access).toBeNull();
    expect(tokenStore.refresh).toBeNull();
    window.removeEventListener('admin:session-expired', onExpired);
  });

  it('keeps timeout and caller abort active through slow response body reads (R-2)', async () => {
    vi.useFakeTimers();
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation((_url: string, init: RequestInit) => {
        const res = {
          ok: true,
          status: 200,
          blob: () =>
            new Promise<Blob>((_resolve, reject) => {
              init.signal?.addEventListener('abort', () =>
                reject(new DOMException('Aborted', 'AbortError')),
              );
            }),
          text: async () => '',
        } as unknown as Response;
        return Promise.resolve(res);
      }),
    );

    const caller = new AbortController();
    const abortedByCaller = api('/api/v1/admin/reports/r1/video', {
      auth: false,
      asBlob: true,
      signal: caller.signal,
    });
    const callerAssertion = expect(abortedByCaller).rejects.toMatchObject({
      status: 0,
      code: 'ABORTED',
    });
    await vi.advanceTimersByTimeAsync(100);
    caller.abort();
    await callerAssertion;

    const timedOutBody = api('/api/v1/admin/reports/r1/video', {
      auth: false,
      asBlob: true,
    });
    const timeoutAssertion = expect(timedOutBody).rejects.toMatchObject({
      status: 0,
      code: 'TIMEOUT',
    });
    await vi.advanceTimersByTimeAsync(15_000);
    await timeoutAssertion;
  });

  it('preserves refresh token and emits TRANSIENT_REFRESH_FAILED on transient 503 or network error from /auth/refresh (WD-14)', async () => {
    tokenStore.set('old-access', 'keep-refresh');
    const expired = vi.fn();
    window.addEventListener('admin:session-expired', expired);
    try {
      const fetchMock = vi
        .fn()
        .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
        .mockResolvedValueOnce(jsonResponse(503, { error: { code: 'BACKEND_UNAVAILABLE' } }));
      vi.stubGlobal('fetch', fetchMock);

      await expect(api('/api/v1/admin/me')).rejects.toMatchObject({
        status: 503,
        code: 'TRANSIENT_REFRESH_FAILED',
      });
      expect(tokenStore.access).toBe('old-access');
      expect(tokenStore.refresh).toBe('keep-refresh');
      expect(expired).not.toHaveBeenCalled();
      expect(sessionStorage.getItem('admin.sessionExpired')).toBeNull();

      fetchMock
        .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
        .mockRejectedValueOnce(new TypeError('network down'));
      await expect(api('/api/v1/admin/me')).rejects.toMatchObject({
        status: 503,
        code: 'TRANSIENT_REFRESH_FAILED',
      });
      expect(tokenStore.refresh).toBe('keep-refresh');
      expect(expired).not.toHaveBeenCalled();
    } finally {
      window.removeEventListener('admin:session-expired', expired);
    }
  });

  it('parses the post-refresh 401 envelope before expiring the session (AD-H1)', async () => {
    tokenStore.set('old', 'good-refresh');
    const events: string[] = [];
    const onExpired = () => events.push('expired');
    window.addEventListener('admin:session-expired', onExpired);
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
      .mockResolvedValueOnce(jsonResponse(200, { accessToken: 'new-acc', refreshToken: 'new-ref' }))
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_REVOKED', message: 'revoked' } }));
    vi.stubGlobal('fetch', fetchMock);
    try {
      const err = await api('/api/v1/admin/me').catch((e: unknown) => e);
      // Must be the server's 401 envelope, not a generation-mismatch ABORTED.
      expect(err).toBeInstanceOf(ApiException);
      expect(err).toMatchObject({ status: 401, code: 'TOKEN_REVOKED' });
      expect(events).toEqual(['expired']);
      expect(tokenStore.access).toBeNull();
      expect(tokenStore.refresh).toBeNull();
    } finally {
      window.removeEventListener('admin:session-expired', onExpired);
    }
  });

  it('surfaces a business 401 WRONG_PASSWORD without refreshing or expiring the session', async () => {
    tokenStore.set('old', 'good-refresh');
    const expired = vi.fn();
    window.addEventListener('admin:session-expired', expired);
    const fetchMock = vi.fn().mockResolvedValueOnce(
      jsonResponse(401, { error: { code: 'WRONG_PASSWORD', message: 'Current password is incorrect' } }),
    );
    vi.stubGlobal('fetch', fetchMock);
    try {
      const err = await api('/api/v1/admin/step-up', {
        method: 'POST',
        body: { purpose: 'ROLE_CHANGE', password: 'wrong' },
        verifyAuthority: false,
      }).catch((e: unknown) => e);
      expect(err).toBeInstanceOf(ApiException);
      expect(err).toMatchObject({ status: 401, code: 'WRONG_PASSWORD' });
      expect(fetchMock).toHaveBeenCalledTimes(1);
      expect(tokenStore.access).toBe('old');
      expect(tokenStore.refresh).toBe('good-refresh');
      expect(expired).not.toHaveBeenCalled();
      expect(sessionStorage.getItem('admin.sessionExpired')).toBeNull();
    } finally {
      window.removeEventListener('admin:session-expired', expired);
    }
  });

  it('keeps the refreshed session when a replayed request answers 401 WRONG_PASSWORD', async () => {
    tokenStore.set('old', 'good-refresh');
    const expired = vi.fn();
    window.addEventListener('admin:session-expired', expired);
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
      .mockResolvedValueOnce(jsonResponse(200, { accessToken: 'new-acc', refreshToken: 'new-ref' }))
      .mockResolvedValueOnce(
        jsonResponse(401, { error: { code: 'WRONG_PASSWORD', message: 'Current password is incorrect' } }),
      );
    vi.stubGlobal('fetch', fetchMock);
    try {
      const err = await api('/api/v1/admin/mfa/totp/disable', {
        method: 'POST',
        body: { password: 'wrong', totpCode: '123456' },
      }).catch((e: unknown) => e);
      expect(err).toMatchObject({ status: 401, code: 'WRONG_PASSWORD' });
      expect(fetchMock).toHaveBeenCalledTimes(3);
      expect(tokenStore.access).toBe('new-acc');
      expect(tokenStore.refresh).toBe('new-ref');
      expect(expired).not.toHaveBeenCalled();
      expect(sessionStorage.getItem('admin.sessionExpired')).toBeNull();
    } finally {
      window.removeEventListener('admin:session-expired', expired);
    }
  });

  it('clears a stale admin.sessionExpired flag when a fresh session is stored (AD-L1)', () => {
    sessionStorage.setItem('admin.sessionExpired', '1');
    tokenStore.set('fresh-access', 'fresh-refresh');
    expect(sessionStorage.getItem('admin.sessionExpired')).toBeNull();
    expect(tokenStore.access).toBe('fresh-access');
  });
});

it('keeps only the per-tab proof for a cookie-bound refresh and rejects a switched proof', async () => {
  const sessionProof = 'A'.repeat(43);
  const f = vi.fn()
    .mockResolvedValueOnce(jsonResponse(200, { accessToken: 'old', sessionProof }))
    .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
    .mockResolvedValueOnce(jsonResponse(200, { accessToken: 'new', sessionProof: 'B'.repeat(43) }));
  vi.stubGlobal('fetch', f);
  await login('test', 'password');
  expect(sessionStorage.getItem('admin.refreshToken')).toBeNull();
  expect(tokenStore.refresh).toBe('cookie.' + sessionProof);
  await expect(api('/api/v1/admin/me')).rejects.toBeTruthy();
  expect(f.mock.calls[2][1].credentials).toBe('include');
  expect(tokenStore.access).toBeNull();
});

it('serializes the protected logout retry and the next browser login', async () => {
  const sessionProof = 'C'.repeat(43);
  const wait = deferred<Response>();
  const f = vi.fn()
    .mockResolvedValueOnce(jsonResponse(401, {}))
    .mockImplementationOnce(() => wait.promise)
    .mockResolvedValueOnce(new Response(null, { status: 204 }))
    .mockResolvedValueOnce(jsonResponse(200, { accessToken: 'next', sessionProof: 'D'.repeat(43) }));
  vi.stubGlobal('fetch', f);
  const revoke = revokeSession('cookie.' + sessionProof, 'old-access');
  await vi.waitFor(() => expect(f).toHaveBeenCalledTimes(2));
  const signIn = login('next', 'secret');
  await Promise.resolve();
  const callsBeforeRelease = f.mock.calls.length;
  wait.resolve(jsonResponse(200, { accessToken: 'rotated', sessionProof }));
  const results = await Promise.allSettled([revoke, signIn]);
  expect(callsBeforeRelease).toBe(2);
  expect(results[0]).toEqual({ status: 'fulfilled', value: true });
  expect(results[1].status).toBe('fulfilled');
  expect(f.mock.calls.map(([url]) => url.split('/').pop())).toEqual(['logout', 'refresh', 'logout', 'login']);
  expect(tokenStore.access).toBe('next');
});

it('expires the session on terminal 409 REFRESH_RECOVERY_UNAVAILABLE instead of retrying forever', async () => {
  tokenStore.set('old', 'stale-refresh');
  const events: string[] = [];
  const onExpired = () => events.push('expired');
  window.addEventListener('admin:session-expired', onExpired);
  const fetchMock = vi
    .fn()
    .mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }))
    .mockResolvedValueOnce(jsonResponse(409, {
      error: { code: 'REFRESH_RECOVERY_UNAVAILABLE', message: 'replay window elapsed' },
    }));
  vi.stubGlobal('fetch', fetchMock);
  try {
    await expect(api('/api/v1/admin/me')).rejects.toBeInstanceOf(ApiException);
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(tokenStore.access).toBeNull();
    expect(tokenStore.refresh).toBeNull();
    expect(sessionStorage.getItem('admin.idempotencyKey')).toBeNull();
    expect(sessionStorage.getItem(SESSION_EXPIRED_KEY)).toBe('1');
    expect(events).toEqual(['expired']);
  } finally {
    window.removeEventListener('admin:session-expired', onExpired);
  }
});

it('expires a restored shell after a reload when sessionStorage is cleared externally before a 401', async () => {
  // Simulate a fresh page load with a session already in sessionStorage.
  sessionStorage.clear();
  sessionStorage.setItem('admin.accessToken', 'old');
  sessionStorage.setItem('admin.refreshToken', 'refresh-old');
  vi.resetModules();
  const reloaded = await import('../../src/api');
  const events: string[] = [];
  const onExpired = () => events.push('expired');
  window.addEventListener('admin:session-expired', onExpired);
  sessionStorage.clear();
  const fetchMock = vi.fn().mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }));
  vi.stubGlobal('fetch', fetchMock);
  try {
    await expect(reloaded.api('/api/v1/admin/me')).rejects.toBeInstanceOf(reloaded.ApiException);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(sessionStorage.getItem(reloaded.SESSION_EXPIRED_KEY)).toBe('1');
    expect(events).toEqual(['expired']);
  } finally {
    window.removeEventListener('admin:session-expired', onExpired);
  }
});

it('expires an authenticated shell when sessionStorage was cleared externally before a 401', async () => {
  tokenStore.set('old', 'refresh-old');
  // Simulate browser/site-data eviction removing the per-tab token keys while
  // the React shell still believes it is signed in.
  sessionStorage.clear();
  const events: string[] = [];
  const onExpired = () => events.push('expired');
  window.addEventListener('admin:session-expired', onExpired);
  const fetchMock = vi.fn().mockResolvedValueOnce(jsonResponse(401, { error: { code: 'TOKEN_EXPIRED' } }));
  vi.stubGlobal('fetch', fetchMock);
  try {
    await expect(api('/api/v1/admin/me')).rejects.toBeInstanceOf(ApiException);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(sessionStorage.getItem(SESSION_EXPIRED_KEY)).toBe('1');
    expect(events).toEqual(['expired']);
  } finally {
    window.removeEventListener('admin:session-expired', onExpired);
  }
});
