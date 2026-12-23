import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useState } from 'react';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider, useSession } from '../../src/auth';
import {
  ApiException,
  STEP_UP_HEADER,
  api,
  cachedStepUpToken,
  clearStepUpTokens,
  tokenStore,
} from '../../src/api';
import { base64UrlEncode } from '../../src/lib/webauthn';

const jsonResponse = (status: number, body: unknown) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });

function StepUpProbe() {
  const { me } = useSession();
  const [result, setResult] = useState('idle');
  const [error, setError] = useState('');
  return (
    <div>
      <div data-testid="me">{me?.role ?? ''}</div>
      <button
        type="button"
        onClick={() => {
          setResult('loading');
          setError('');
          void api<{ ok?: boolean }>('/api/v1/admin/e2ee/settings', {
            method: 'PATCH',
            body: { requireV2: false },
          })
            .then((res) => setResult(`ok:${res?.ok === true ? 'true' : 'done'}`))
            .catch((err) => {
              setResult('error');
              setError(err instanceof ApiException ? `${err.code}|${err.message}` : String(err));
            });
        }}
      >
        Run protected action
      </button>
      <div data-testid="result">{result}</div>
      <div data-testid="error">{error}</div>
    </div>
  );
}

const renderProbe = () =>
  render(
    <I18nProvider>
      <SessionProvider idleTimeoutMs={60 * 60_000}>
        <StepUpProbe />
      </SessionProvider>
    </I18nProvider>,
  );

const meResponse = () => jsonResponse(200, { userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
const stepUpRequired = () =>
  jsonResponse(428, { error: { code: 'STEP_UP_REQUIRED', message: 'Step-up authentication required or expired' } });

const bytes = (...values: number[]): ArrayBuffer => Uint8Array.from(values).buffer;

const asciiBuffer = (text: string): ArrayBuffer => {
  const out = new Uint8Array(text.length);
  for (let i = 0; i < text.length; i += 1) out[i] = text.charCodeAt(i);
  return out.buffer;
};

const assertionCredential = {
  id: 'CAkK',
  rawId: bytes(8, 9, 10),
  type: 'public-key',
  response: {
    clientDataJSON: asciiBuffer('client'),
    authenticatorData: asciiBuffer('auth'),
    signature: bytes(250, 251),
    userHandle: bytes(5, 6, 7),
  },
} as unknown as PublicKeyCredential;

const passkeyOptions = {
  challenge: 'AQIDBA',
  rpId: 'admin.example.test',
  timeout: 120000,
  userVerification: 'required',
  allowCredentials: [{ type: 'public-key', id: 'CAkK', transports: ['internal'] }],
};

const originalCredentials = Object.getOwnPropertyDescriptor(navigator, 'credentials');
const originalPublicKeyCredential = Object.getOwnPropertyDescriptor(window, 'PublicKeyCredential');

function installWebAuthn(get = vi.fn().mockResolvedValue(assertionCredential)) {
  Object.defineProperty(window, 'PublicKeyCredential', {
    configurable: true,
    writable: true,
    value: function PublicKeyCredential() {},
  });
  Object.defineProperty(navigator, 'credentials', {
    configurable: true,
    value: { create: vi.fn(), get },
  });
  return get;
}

beforeEach(() => {
  tokenStore.set('access-1', 'refresh-1');
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  if (originalCredentials) Object.defineProperty(navigator, 'credentials', originalCredentials);
  else delete (navigator as unknown as Record<string, unknown>).credentials;
  if (originalPublicKeyCredential) {
    Object.defineProperty(window, 'PublicKeyCredential', originalPublicKeyCredential);
  } else {
    delete (window as unknown as Record<string, unknown>).PublicKeyCredential;
  }
  tokenStore.clear();
  clearStepUpTokens();
  sessionStorage.clear();
  localStorage.clear();
});

describe('StepUpDialog passkey option', () => {
  it('verifies with a passkey, caches the single-use token, and retries the original request with X-Admin-Step-Up', async () => {
    const user = userEvent.setup();
    const consoleSpies = [
      vi.spyOn(console, 'log').mockImplementation(() => {}),
      vi.spyOn(console, 'info').mockImplementation(() => {}),
      vi.spyOn(console, 'warn').mockImplementation(() => {}),
      vi.spyOn(console, 'error').mockImplementation(() => {}),
    ];
    const get = installWebAuthn();
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    let settingsCalls = 0;
    let passwordStepUpCalls = 0;
    let statusCalls = 0;
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      calls.push({ url, init });
      if (url === '/api/v1/admin/me') return meResponse();
      if (url === '/api/v1/admin/mfa/status') {
        statusCalls += 1;
        return jsonResponse(200, {
          enrolled: true,
          confirmed: true,
          recoveryCodesRemaining: 10,
          passkeyCount: 1,
        });
      }
      if (url === '/api/v1/admin/step-up/passkey/options') {
        return jsonResponse(200, passkeyOptions);
      }
      if (url === '/api/v1/admin/step-up/passkey/verify') {
        return jsonResponse(200, {
          token: 'passkey-grant-token',
          expiresAt: new Date(Date.now() + 300_000).toISOString(),
          purpose: 'E2EE_ADMIN',
          mfaRequired: true,
          method: 'passkey',
        });
      }
      if (url === '/api/v1/admin/step-up') {
        passwordStepUpCalls += 1;
        return jsonResponse(500, { error: { code: 'SERVER_ERROR', message: 'unexpected password path' } });
      }
      if (url === '/api/v1/admin/e2ee/settings') {
        settingsCalls += 1;
        const headers = (init?.headers ?? {}) as Record<string, string>;
        if (headers[STEP_UP_HEADER] === 'passkey-grant-token') return jsonResponse(200, { ok: true });
        return stepUpRequired();
      }
      throw new Error(`unstubbed ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    renderProbe();
    await waitFor(() => expect(screen.getByTestId('me')).toHaveTextContent('ADMIN'));

    await user.click(screen.getByRole('button', { name: 'Run protected action' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Confirm your identity' });
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    const password = screen.getByLabelText(/Current password/);
    expect(password).toHaveFocus();
    const passkeyButton = await screen.findByRole('button', { name: 'Use passkey' });
    expect(password).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Verify and continue' })).toBeInTheDocument();

    await user.click(passkeyButton);
    await waitFor(() => expect(screen.getByTestId('result')).toHaveTextContent('ok:true'));
    expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument();
    expect(statusCalls).toBe(1);
    expect(passwordStepUpCalls).toBe(0);

    expect(get).toHaveBeenCalledTimes(1);
    const optionsArg = get.mock.calls[0][0] as { publicKey: PublicKeyCredentialRequestOptions };
    expect(Array.from(new Uint8Array(optionsArg.publicKey.challenge as ArrayBuffer))).toEqual([1, 2, 3, 4]);
    expect(optionsArg.publicKey.rpId).toBe('admin.example.test');
    expect(optionsArg.publicKey.userVerification).toBe('required');
    expect(optionsArg.publicKey.allowCredentials).toHaveLength(1);
    expect(Array.from(new Uint8Array(optionsArg.publicKey.allowCredentials![0].id as ArrayBuffer)))
      .toEqual([8, 9, 10]);

    const optionsCall = calls.find((call) => call.url === '/api/v1/admin/step-up/passkey/options');
    expect(JSON.parse(String(optionsCall?.init?.body))).toEqual({ purpose: 'E2EE_ADMIN' });
    const verifyCall = calls.find((call) => call.url === '/api/v1/admin/step-up/passkey/verify');
    expect(JSON.parse(String(verifyCall?.init?.body))).toEqual({
      purpose: 'E2EE_ADMIN',
      credential: {
        id: 'CAkK',
        rawId: 'CAkK',
        type: 'public-key',
        response: {
          clientDataJSON: base64UrlEncode(asciiBuffer('client')),
          authenticatorData: base64UrlEncode(asciiBuffer('auth')),
          signature: base64UrlEncode(bytes(250, 251)),
          userHandle: 'BQYH',
        },
      },
    });

    expect(settingsCalls).toBe(2);
    const settingsCallsList = calls.filter((call) => call.url === '/api/v1/admin/e2ee/settings');
    const firstHeaders = (settingsCallsList[0].init?.headers ?? {}) as Record<string, string>;
    const retryHeaders = (settingsCallsList[1].init?.headers ?? {}) as Record<string, string>;
    expect(firstHeaders[STEP_UP_HEADER]).toBeUndefined();
    expect(retryHeaders[STEP_UP_HEADER]).toBe('passkey-grant-token');
    expect(retryHeaders.Authorization).toBe('Bearer access-1');
    expect(cachedStepUpToken('E2EE_ADMIN')).toBeNull();
    const stored = [...Array(sessionStorage.length)]
      .map((_, index) => `${sessionStorage.key(index)}=${sessionStorage.getItem(sessionStorage.key(index) ?? '')}`)
      .join('\n');
    expect(stored).not.toContain('passkey-grant-token');
    for (const spy of consoleSpies) {
      for (const args of spy.mock.calls) {
        expect(args.map(String).join(' ')).not.toContain('passkey-grant-token');
        expect(args.map(String).join(' ')).not.toContain('clientDataJSON');
      }
    }
  });

  it('hides the passkey option when the browser is unsupported and keeps the password flow unchanged', async () => {
    const user = userEvent.setup();
    const calls: string[] = [];
    let settingsCalls = 0;
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      calls.push(url);
      if (url === '/api/v1/admin/me') return meResponse();
      if (url === '/api/v1/admin/mfa/status') {
        return jsonResponse(200, {
          enrolled: true,
          confirmed: true,
          recoveryCodesRemaining: 10,
          passkeyCount: 3,
        });
      }
      if (url === '/api/v1/admin/step-up') {
        return jsonResponse(200, {
          token: 'password-grant-token',
          expiresAt: new Date(Date.now() + 300_000).toISOString(),
          purpose: 'E2EE_ADMIN',
          mfaRequired: true,
          method: 'password',
        });
      }
      if (url === '/api/v1/admin/e2ee/settings') {
        settingsCalls += 1;
        const headers = (init?.headers ?? {}) as Record<string, string>;
        if (headers[STEP_UP_HEADER] === 'password-grant-token') return jsonResponse(200, { ok: true });
        return stepUpRequired();
      }
      throw new Error(`unstubbed ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    renderProbe();
    await waitFor(() => expect(screen.getByTestId('me')).toHaveTextContent('ADMIN'));

    await user.click(screen.getByRole('button', { name: 'Run protected action' }));
    await screen.findByRole('alertdialog', { name: 'Confirm your identity' });
    expect(screen.queryByRole('button', { name: 'Use passkey' })).toBeNull();
    expect(calls.filter((url) => url === '/api/v1/admin/mfa/status')).toHaveLength(0);

    await user.type(screen.getByLabelText(/Current password/), 'pw');
    await user.type(screen.getByLabelText(/Authenticator code/), '123456');
    await user.click(screen.getByRole('button', { name: 'Verify and continue' }));
    await waitFor(() => expect(screen.getByTestId('result')).toHaveTextContent('ok:true'));
    expect(settingsCalls).toBe(2);
  });

  it('handles MFA_NOT_ENROLLED from stale passkey options and allows password fallback', async () => {
    const user = userEvent.setup();
    const get = installWebAuthn();
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    let settingsCalls = 0;
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      calls.push({ url, init });
      if (url === '/api/v1/admin/me') return meResponse();
      if (url === '/api/v1/admin/mfa/status') {
        return jsonResponse(200, {
          enrolled: true,
          confirmed: true,
          recoveryCodesRemaining: 10,
          passkeyCount: 1,
        });
      }
      if (url === '/api/v1/admin/step-up/passkey/options') {
        return jsonResponse(409, {
          error: { code: 'MFA_NOT_ENROLLED', message: 'No passkey is enrolled for step-up' },
        });
      }
      if (url === '/api/v1/admin/step-up') {
        return jsonResponse(200, {
          token: 'password-fallback-token',
          expiresAt: new Date(Date.now() + 300_000).toISOString(),
          purpose: 'E2EE_ADMIN',
          mfaRequired: true,
          method: 'password',
        });
      }
      if (url === '/api/v1/admin/e2ee/settings') {
        settingsCalls += 1;
        const headers = (init?.headers ?? {}) as Record<string, string>;
        if (headers[STEP_UP_HEADER] === 'password-fallback-token') return jsonResponse(200, { ok: true });
        return stepUpRequired();
      }
      throw new Error(`unstubbed ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    renderProbe();
    await waitFor(() => expect(screen.getByTestId('me')).toHaveTextContent('ADMIN'));

    await user.click(screen.getByRole('button', { name: 'Run protected action' }));
    await screen.findByRole('alertdialog', { name: 'Confirm your identity' });
    await user.click(await screen.findByRole('button', { name: 'Use passkey' }));
    expect(await screen.findByText('No passkey is enrolled for this account. Use your password instead.')).toBeInTheDocument();
    expect(get).not.toHaveBeenCalled();
    expect(screen.queryByRole('button', { name: 'Use passkey' })).toBeNull();

    await user.type(screen.getByLabelText(/Current password/), 'pw');
    await user.type(screen.getByLabelText(/Authenticator code/), '123456');
    await user.click(screen.getByRole('button', { name: 'Verify and continue' }));
    await waitFor(() => expect(screen.getByTestId('result')).toHaveTextContent('ok:true'));
    expect(settingsCalls).toBe(2);
    expect(calls.filter((call) => call.url === '/api/v1/admin/step-up')).toHaveLength(1);
  });

  it('keeps the dialog open on passkey cancellation and verification errors and allows retry', async () => {
    const user = userEvent.setup();
    const get = installWebAuthn();
    get.mockRejectedValueOnce(new DOMException('cancelled', 'NotAllowedError'));
    let verifyCalls = 0;
    let settingsCalls = 0;
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      if (url === '/api/v1/admin/me') return meResponse();
      if (url === '/api/v1/admin/mfa/status') {
        return jsonResponse(200, {
          enrolled: true,
          confirmed: true,
          recoveryCodesRemaining: 10,
          passkeyCount: 1,
        });
      }
      if (url === '/api/v1/admin/step-up/passkey/options') return jsonResponse(200, passkeyOptions);
      if (url === '/api/v1/admin/step-up/passkey/verify') {
        verifyCalls += 1;
        if (verifyCalls === 1) {
          return jsonResponse(400, { error: { code: 'MFA_CODE_INVALID', message: 'Passkey verification failed' } });
        }
        return jsonResponse(200, {
          token: 'passkey-retry-token',
          expiresAt: new Date(Date.now() + 300_000).toISOString(),
          purpose: 'E2EE_ADMIN',
          mfaRequired: true,
          method: 'passkey',
        });
      }
      if (url === '/api/v1/admin/e2ee/settings') {
        settingsCalls += 1;
        const headers = (init?.headers ?? {}) as Record<string, string>;
        if (headers[STEP_UP_HEADER] === 'passkey-retry-token') return jsonResponse(200, { ok: true });
        return stepUpRequired();
      }
      throw new Error(`unstubbed ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    renderProbe();
    await waitFor(() => expect(screen.getByTestId('me')).toHaveTextContent('ADMIN'));

    await user.click(screen.getByRole('button', { name: 'Run protected action' }));
    await screen.findByRole('alertdialog', { name: 'Confirm your identity' });
    const passkeyButton = await screen.findByRole('button', { name: 'Use passkey' });
    await user.click(passkeyButton);
    expect(await screen.findByText('Passkey request was cancelled or timed out. Try again.')).toBeInTheDocument();
    expect(screen.getByRole('alertdialog')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Use passkey' })).toBeEnabled();
    expect(screen.getByLabelText(/Current password/)).toBeEnabled();

    get.mockResolvedValue(assertionCredential);
    await user.click(screen.getByRole('button', { name: 'Use passkey' }));
    expect(await screen.findByText('Passkey verification failed. Try again or use your password.')).toBeInTheDocument();
    expect(screen.getByRole('alertdialog')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Use passkey' })).toBeEnabled();

    await user.click(screen.getByRole('button', { name: 'Use passkey' }));
    await waitFor(() => expect(screen.getByTestId('result')).toHaveTextContent('ok:true'));
    expect(settingsCalls).toBe(2);
    expect(verifyCalls).toBe(2);
    expect(get).toHaveBeenCalledTimes(3);
  });
});
