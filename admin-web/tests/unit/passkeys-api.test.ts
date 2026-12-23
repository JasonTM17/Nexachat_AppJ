import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  ApiException,
  getAdminMfaStatus,
  getPasskeyRegistrationOptions,
  getPasskeys,
  getPasskeyStepUpOptions,
  requestAdminStepUp,
  revokePasskey,
  tokenStore,
  verifyPasskeyRegistration,
  verifyPasskeyStepUp,
} from '../../src/api';

const jsonResponse = (status: number, body: unknown) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });

const noContent = () => new Response(null, { status: 204 });

const credential = {
  id: 'AQID',
  rawId: 'AQID',
  type: 'public-key' as const,
  response: {
    clientDataJSON: 'Y2xpZW50',
    attestationObject: 'YXR0ZXN0',
  },
};

const assertion = {
  id: 'AQID',
  rawId: 'AQID',
  type: 'public-key' as const,
  response: {
    clientDataJSON: 'Y2xpZW50',
    authenticatorData: 'YXV0aA',
    signature: 'c2ln',
  },
};

beforeEach(() => {
  tokenStore.set('access-1', 'refresh-1');
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  tokenStore.clear();
  sessionStorage.clear();
  localStorage.clear();
});

describe('passkey API client', () => {
  it('lists active passkeys with a no-store GET', async () => {
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse(200, {
      items: [{ id: 'p1', credentialId: 'AQID', label: 'Laptop', transports: ['internal'], createdAt: '2026-01-01T00:00:00Z', lastUsedAt: null, signCount: 0 }],
    }));
    vi.stubGlobal('fetch', fetchMock);
    const items = await getPasskeys();
    expect(items).toHaveLength(1);
    expect(items[0].label).toBe('Laptop');
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/v1/admin/mfa/passkeys');
    expect(init.method).toBe('GET');
    expect(init.cache).toBe('no-store');
  });

  it('rejects a malformed passkey list envelope', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(200, { items: 'nope' })));
    await expect(getPasskeys()).rejects.toMatchObject({ code: 'MALFORMED_RESPONSE' });
  });

  it('requests registration options with a POST and no-store', async () => {
    const options = {
      challenge: 'AQID',
      rp: { id: 'admin.example.test', name: 'NexaChat Admin' },
      user: { id: 'BQYH', name: 'admin', displayName: 'Admin' },
      pubKeyCredParams: [{ type: 'public-key', alg: -7 }],
    };
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse(200, options));
    vi.stubGlobal('fetch', fetchMock);
    await expect(getPasskeyRegistrationOptions()).resolves.toEqual(options);
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/v1/admin/mfa/passkeys/registration/options');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({});
    expect(init.cache).toBe('no-store');
  });

  it('verifies a registration credential and trims or omits the label', async () => {
    const summary = { id: 'p1', credentialId: 'AQID', label: 'Work', transports: ['internal'], createdAt: '2026-01-01T00:00:00Z', lastUsedAt: null, signCount: 0 };
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse(200, summary));
    vi.stubGlobal('fetch', fetchMock);
    await verifyPasskeyRegistration({ label: '  Work  ', credential });
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/v1/admin/mfa/passkeys/registration/verify');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).toEqual({ label: 'Work', credential });

    fetchMock.mockResolvedValueOnce(jsonResponse(200, summary));
    await verifyPasskeyRegistration({ label: '   ', credential });
    const secondBody = JSON.parse(String((fetchMock.mock.calls[1][1] as RequestInit).body));
    expect(secondBody).toEqual({ credential });
    expect(secondBody).not.toHaveProperty('label');
  });

  it('revokes a passkey with a DELETE request carrying the password JSON body', async () => {
    const fetchMock = vi.fn().mockResolvedValue(noContent());
    vi.stubGlobal('fetch', fetchMock);
    await expect(revokePasskey('pk/1', 'current-pw')).resolves.toBeUndefined();
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/v1/admin/mfa/passkeys/pk%2F1');
    expect(init.method).toBe('DELETE');
    expect(init.cache).toBe('no-store');
    const headers = init.headers as Record<string, string>;
    expect(headers['Content-Type']).toBe('application/json');
    expect(headers.Authorization).toBe('Bearer access-1');
    expect(JSON.parse(String(init.body))).toEqual({ password: 'current-pw' });
  });

  it('maps passkey step-up options and verification responses with method', async () => {
    const fetchMock = vi.fn()
      .mockResolvedValueOnce(jsonResponse(200, {
        challenge: 'AQID',
        rpId: 'admin.example.test',
        timeout: 120000,
        userVerification: 'required',
        allowCredentials: [{ type: 'public-key', id: 'AQID' }],
      }))
      .mockResolvedValueOnce(jsonResponse(200, {
        token: 'passkey-token',
        expiresAt: '2026-12-23T18:00:00Z',
        purpose: 'E2EE_ADMIN',
        mfaRequired: true,
        method: 'passkey',
      }));
    vi.stubGlobal('fetch', fetchMock);
    await getPasskeyStepUpOptions('E2EE_ADMIN');
    const [optionsUrl, optionsInit] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(optionsUrl).toBe('/api/v1/admin/step-up/passkey/options');
    expect(optionsInit.method).toBe('POST');
    expect(JSON.parse(String(optionsInit.body))).toEqual({ purpose: 'E2EE_ADMIN' });
    expect(optionsInit.cache).toBe('no-store');

    const response = await verifyPasskeyStepUp('E2EE_ADMIN', assertion);
    expect(response.method).toBe('passkey');
    const [verifyUrl, verifyInit] = fetchMock.mock.calls[1] as [string, RequestInit];
    expect(verifyUrl).toBe('/api/v1/admin/step-up/passkey/verify');
    expect(verifyInit.method).toBe('POST');
    expect(JSON.parse(String(verifyInit.body))).toEqual({
      purpose: 'E2EE_ADMIN',
      credential: assertion,
    });
  });

  it('parses MFA status passkeyCount and omits missing counts as zero', async () => {
    const fetchMock = vi.fn()
      .mockResolvedValueOnce(jsonResponse(200, {
        enrolled: true,
        confirmed: true,
        recoveryCodesRemaining: 9,
        passkeyCount: 2,
      }))
      .mockResolvedValueOnce(jsonResponse(200, { enrolled: false, confirmed: false, recoveryCodesRemaining: 0 }));
    vi.stubGlobal('fetch', fetchMock);
    await expect(getAdminMfaStatus()).resolves.toEqual({
      enrolled: true,
      confirmed: true,
      recoveryCodesRemaining: 9,
      passkeyCount: 2,
    });
    await expect(getAdminMfaStatus()).resolves.toMatchObject({ passkeyCount: 0 });
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/v1/admin/mfa/status');
    expect(init.cache).toBe('no-store');
  });

  it('exposes the optional method on password step-up grants', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(200, {
      token: 'password-token',
      expiresAt: '2026-12-23T18:00:00Z',
      purpose: 'E2EE_ADMIN',
      mfaRequired: true,
      method: 'password',
    })));
    const grant = await requestAdminStepUp('E2EE_ADMIN', { password: 'pw', totpCode: '123456' });
    expect(grant.method).toBe('password');
  });

  it('throws an ApiException carrying the server error envelope', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(409, {
      error: { code: 'CONFLICT', message: 'This passkey is already registered' },
    })));
    await expect(verifyPasskeyRegistration({ credential })).rejects.toEqual(expect.objectContaining({
      status: 409,
      code: 'CONFLICT',
    }));
  });

  it('rejects malformed MFA status payloads', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse(200, null)));
    await expect(getAdminMfaStatus()).rejects.toBeInstanceOf(ApiException);
  });
});
