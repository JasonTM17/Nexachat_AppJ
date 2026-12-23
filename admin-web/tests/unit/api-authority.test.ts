import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  ApiException,
  SESSION_EXPIRED_KEY,
  api,
  tokenStore,
} from '../../src/api';
import { SESSION_SYNC_STORAGE_KEY } from '../../src/lib/sessionSync';

const jsonResponse = (status: number, body: unknown) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });

beforeEach(() => {
  tokenStore.clear();
  sessionStorage.clear();
  localStorage.clear();
});

afterEach(() => {
  vi.unstubAllGlobals();
  tokenStore.clear();
  sessionStorage.clear();
  localStorage.clear();
});

describe('global 403 NOT_ADMIN authority verification', () => {
  it('re-checks /me once and keeps the original error when the caller is still staff', async () => {
    tokenStore.set('access-a', 'refresh-a');
    const fetchMock = vi.fn().mockImplementation((url: string) => {
      if (url === '/api/v1/admin/rules') {
        return Promise.resolve(jsonResponse(403, { error: { code: 'NOT_ADMIN', message: 'no' } }));
      }
      if (url === '/api/v1/admin/me') {
        return Promise.resolve(jsonResponse(200, { userId: 'u1', role: 'MODERATOR', displayName: 'Mod' }));
      }
      return Promise.reject(new Error(`unstubbed ${url}`));
    });
    vi.stubGlobal('fetch', fetchMock);

    await expect(api('/api/v1/admin/rules')).rejects.toMatchObject({
      status: 403,
      code: 'NOT_ADMIN',
    });
    expect(fetchMock.mock.calls.map(([url]) => url)).toEqual([
      '/api/v1/admin/rules',
      '/api/v1/admin/me',
    ]);
    expect(tokenStore.access).toBe('access-a');
    expect(tokenStore.refresh).toBe('refresh-a');
    expect(sessionStorage.getItem(SESSION_EXPIRED_KEY)).toBeNull();
  });

  it('expires the session with a notice when /me also rejects with 403 NOT_ADMIN', async () => {
    tokenStore.set('access-a', 'refresh-a');
    const events: string[] = [];
    const onExpired = () => events.push('expired');
    window.addEventListener('admin:session-expired', onExpired);
    const fetchMock = vi.fn().mockImplementation((url: string) => {
      if (url === '/api/v1/admin/rules' || url === '/api/v1/admin/me') {
        return Promise.resolve(jsonResponse(403, { error: { code: 'NOT_ADMIN', message: 'no' } }));
      }
      return Promise.reject(new Error(`unstubbed ${url}`));
    });
    vi.stubGlobal('fetch', fetchMock);
    try {
      await expect(api('/api/v1/admin/rules')).rejects.toMatchObject({
        status: 403,
        code: 'NOT_ADMIN',
      });
      expect(fetchMock).toHaveBeenCalledTimes(2);
      expect(tokenStore.access).toBeNull();
      expect(tokenStore.refresh).toBeNull();
      expect(sessionStorage.getItem(SESSION_EXPIRED_KEY)).toBe('1');
      expect(events).toEqual(['expired']);
      expect(JSON.parse(localStorage.getItem(SESSION_SYNC_STORAGE_KEY) ?? '{}')).toMatchObject({
        type: 'expired',
      });
    } finally {
      window.removeEventListener('admin:session-expired', onExpired);
    }
  });

  it('expires the session when the /me probe reports a removed staff role', async () => {
    tokenStore.set('access-a', 'refresh-a');
    const fetchMock = vi.fn().mockImplementation((url: string) => {
      if (url === '/api/v1/admin/rules') {
        return Promise.resolve(jsonResponse(403, { error: { code: 'NOT_ADMIN', message: 'no' } }));
      }
      if (url === '/api/v1/admin/me') {
        return Promise.resolve(jsonResponse(200, { userId: 'u1', role: 'USER', displayName: 'Root' }));
      }
      return Promise.reject(new Error(`unstubbed ${url}`));
    });
    vi.stubGlobal('fetch', fetchMock);
    await expect(api('/api/v1/admin/rules')).rejects.toBeInstanceOf(ApiException);
    expect(tokenStore.access).toBeNull();
    expect(sessionStorage.getItem(SESSION_EXPIRED_KEY)).toBe('1');
  });

  it('shares one /me probe across concurrent NOT_ADMIN failures', async () => {
    tokenStore.set('access-a', 'refresh-a');
    let meCalls = 0;
    const fetchMock = vi.fn().mockImplementation((url: string) => {
      if (url === '/api/v1/admin/rules' || url === '/api/v1/admin/users') {
        return Promise.resolve(jsonResponse(403, { error: { code: 'NOT_ADMIN', message: 'no' } }));
      }
      if (url === '/api/v1/admin/me') {
        meCalls += 1;
        return Promise.resolve(jsonResponse(200, { userId: 'u1', role: 'ADMIN', displayName: 'Root' }));
      }
      return Promise.reject(new Error(`unstubbed ${url}`));
    });
    vi.stubGlobal('fetch', fetchMock);
    const results = await Promise.allSettled([
      api('/api/v1/admin/rules'),
      api('/api/v1/admin/users'),
    ]);
    expect(results.every((r) => r.status === 'rejected')).toBe(true);
    expect(meCalls).toBe(1);
    expect(tokenStore.access).toBe('access-a');
  });

  it('keeps AUDITOR and SUPPORT sessions active when their /me probe still reports a staff role', async () => {
    for (const role of ['AUDITOR', 'SUPPORT']) {
      tokenStore.clear();
      sessionStorage.clear();
      tokenStore.set('access-a', 'refresh-a');
      const fetchMock = vi.fn().mockImplementation((url: string) => {
        if (url === '/api/v1/admin/rules') {
          return Promise.resolve(jsonResponse(403, { error: { code: 'NOT_ADMIN', message: 'no' } }));
        }
        if (url === '/api/v1/admin/me') {
          return Promise.resolve(jsonResponse(200, { userId: 'u1', role, displayName: 'Staff' }));
        }
        return Promise.reject(new Error(`unstubbed ${url}`));
      });
      vi.stubGlobal('fetch', fetchMock);
      await expect(api('/api/v1/admin/rules')).rejects.toMatchObject({ status: 403, code: 'NOT_ADMIN' });
      expect(tokenStore.access).toBe('access-a');
      expect(sessionStorage.getItem(SESSION_EXPIRED_KEY)).toBeNull();
    }
  });

  it('does not verify authority for unauthenticated requests or other 403 codes', async () => {
    const fetchMock = vi.fn().mockImplementation((url: string) => {
      if (url === '/x' || url === '/y') {
        return Promise.resolve(jsonResponse(403, { error: { code: 'NOT_ADMIN', message: 'no' } }));
      }
      if (url === '/api/v1/admin/rules') {
        return Promise.resolve(jsonResponse(403, { error: { code: 'FORBIDDEN', message: 'no' } }));
      }
      return Promise.reject(new Error(`unstubbed ${url}`));
    });
    vi.stubGlobal('fetch', fetchMock);
    await expect(api('/x', { auth: false })).rejects.toMatchObject({ status: 403, code: 'NOT_ADMIN' });
    tokenStore.set('access-a', 'refresh-a');
    await expect(api('/api/v1/admin/rules')).rejects.toMatchObject({ status: 403, code: 'FORBIDDEN' });
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(tokenStore.access).toBe('access-a');
  });
});
