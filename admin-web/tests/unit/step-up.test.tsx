import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen, waitFor, within } from '@testing-library/react';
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
  requestAdminStepUp,
  stepUpPurposeFor,
  tokenStore,
} from '../../src/api';

const jsonResponse = (status: number, body: unknown) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });

function StepUpProbe({
  path = '/api/v1/admin/e2ee/settings',
  method = 'PATCH',
  body = { reason: 'probe' },
}: {
  path?: string;
  method?: string;
  body?: Record<string, unknown>;
}) {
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
          void api<{ ok?: boolean }>(path, { method, body })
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

function renderProbe(path?: string, method?: string, body?: Record<string, unknown>) {
  return render(
    <I18nProvider>
      <SessionProvider idleTimeoutMs={60 * 60_000}>
        <StepUpProbe path={path} method={method} body={body} />
      </SessionProvider>
    </I18nProvider>,
  );
}

const meResponse = () => jsonResponse(200, { userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
const stepUpRequired = () =>
  jsonResponse(428, { error: { code: 'STEP_UP_REQUIRED', message: 'Step-up authentication required or expired' } });

beforeEach(() => {
  tokenStore.clear();
  sessionStorage.clear();
  localStorage.clear();
  tokenStore.set('access-1', 'refresh-1');
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  tokenStore.clear();
  sessionStorage.clear();
  localStorage.clear();
});

describe('step-up purpose mapping', () => {
  it('maps every dangerous admin mutation to the backend purpose', () => {
    const cases: [string, string, string | null][] = [
      ['PATCH', '/api/v1/admin/users/u1/role', 'ROLE_CHANGE'],
      ['POST', '/api/v1/admin/users/u1/suspend', 'USER_SUSPEND'],
      ['POST', '/api/v1/admin/users/bulk', 'USER_SUSPEND'],
      ['POST', '/admin/users/bulk', 'USER_SUSPEND'],
      ['PATCH', '/api/v1/admin/e2ee/settings', 'E2EE_ADMIN'],
      ['POST', '/api/v1/admin/e2ee/conversations/c1/disable', 'E2EE_ADMIN'],
      ['POST', '/api/v1/admin/e2ee/devices/d1/revoke', 'E2EE_ADMIN'],
      ['POST', '/api/v1/admin/e2ee/users/u1/revoke-all', 'E2EE_ADMIN'],
      ['PATCH', '/api/v1/admin/social/settings/flags', 'SOCIAL_SETTINGS'],
      ['POST', '/api/v1/admin/social/settings/announcement/publish', 'SOCIAL_SETTINGS'],
      ['POST', '/api/v1/admin/social/settings/announcement/unpublish', 'SOCIAL_SETTINGS'],
      ['POST', '/api/v1/admin/alerts/a1/reveal', 'CONTENT_REVEAL'],
      ['POST', '/api/v1/admin/users/u1/messages/m1/reveal', 'CONTENT_REVEAL'],
      ['POST', '/api/v1/admin/feed/reports/r1/video', 'CONTENT_REVEAL'],
      ['POST', '/api/v1/admin/reports/r1/evidence', 'CONTENT_REVEAL'],
      // Query strings are ignored and the /api/v1 prefix is optional.
      ['post', '/api/v1/admin/e2ee/devices/d1/revoke?x=1', 'E2EE_ADMIN'],
      ['PATCH', '/admin/users/u1/role', 'ROLE_CHANGE'],
      // Non-mapped method/path combinations never prompt.
      ['GET', '/api/v1/admin/e2ee/settings', null],
      ['PATCH', '/api/v1/admin/e2ee/settings/extra', null],
      ['POST', '/api/v1/admin/users/u1/unsuspend', null],
      ['POST', '/api/v1/admin/alerts/a1/notes', null],
      ['POST', '/api/v1/admin/step-up', null],
    ];
    for (const [method, path, expected] of cases) {
      expect(stepUpPurposeFor(method, path), `${method} ${path}`).toBe(expected);
    }
  });
});

describe('step-up cache lifecycle', () => {
  it('prompts for USER_SUSPEND on a 428 from bulk staff suspension and retries with the header', async () => {
    const user = userEvent.setup();
    const bulkCalls: { header?: string; body: unknown }[] = [];
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      if (url === '/api/v1/admin/me') return meResponse();
      if (url === '/api/v1/admin/users/bulk') {
        const headers = (init?.headers ?? {}) as Record<string, string>;
        bulkCalls.push({
          header: headers[STEP_UP_HEADER],
          body: JSON.parse(String(init?.body)),
        });
        if (!headers[STEP_UP_HEADER]) return stepUpRequired();
        if (headers[STEP_UP_HEADER] === 'bulk-grant') return jsonResponse(200, { ok: true });
        return stepUpRequired();
      }
      if (url === '/api/v1/admin/step-up') {
        return jsonResponse(200, {
          token: 'bulk-grant',
          expiresAt: new Date(Date.now() + 300_000).toISOString(),
          purpose: 'USER_SUSPEND',
          mfaRequired: true,
        });
      }
      throw new Error(`unstubbed ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    renderProbe('/api/v1/admin/users/bulk', 'POST', {
      action: 'SUSPEND',
      userIds: ['u-staff'],
      reason: 'abuse',
    });
    await waitFor(() => expect(screen.getByTestId('me')).toHaveTextContent('ADMIN'));

    await user.click(screen.getByRole('button', { name: 'Run protected action' }));
    await screen.findByRole('alertdialog', { name: 'Confirm your identity' });
    expect(screen.getByText('Suspend a staff account')).toBeInTheDocument();
    await user.type(screen.getByLabelText(/Current password/), 'pw');
    await user.click(screen.getByRole('button', { name: 'Verify and continue' }));

    await waitFor(() => expect(screen.getByTestId('result')).toHaveTextContent('ok:true'));
    expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument();
    const stepUpCall = fetchMock.mock.calls.find(([url]) => url === '/api/v1/admin/step-up');
    expect(stepUpCall).toBeTruthy();
    expect(JSON.parse(String((stepUpCall?.[1] as RequestInit | undefined)?.body))).toEqual({
      purpose: 'USER_SUSPEND',
      password: 'pw',
    });
    expect(bulkCalls).toHaveLength(2);
    expect(bulkCalls[0].header).toBeUndefined();
    expect(bulkCalls[1].header).toBe('bulk-grant');
    expect(bulkCalls[1].body).toEqual({
      action: 'SUSPEND',
      userIds: ['u-staff'],
      reason: 'abuse',
    });
  });

  it('caches explicit grants per purpose/generation and clears on logout or rotation', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      jsonResponse(200, {
        token: 'explicit-token',
        expiresAt: new Date(Date.now() + 300_000).toISOString(),
        purpose: 'E2EE_ADMIN',
        mfaRequired: false,
      }),
    );
    vi.stubGlobal('fetch', fetchMock);
    const grant = await requestAdminStepUp('E2EE_ADMIN', { password: 'pw' });
    expect(grant.token).toBe('explicit-token');
    expect(cachedStepUpToken('E2EE_ADMIN')).toBe('explicit-token');
    expect(cachedStepUpToken('SOCIAL_SETTINGS')).toBeNull();
    expect([...Array(sessionStorage.length)].map((_, i) => sessionStorage.key(i)))
      .toContain(`admin.stepUp.${tokenStore.generation}.E2EE_ADMIN`);

    // Logout clears both memory and sessionStorage entries.
    tokenStore.clear();
    expect(cachedStepUpToken('E2EE_ADMIN')).toBeNull();
    expect([...Array(sessionStorage.length)].map((_, i) => sessionStorage.key(i)))
      .not.toContain(`admin.stepUp.1.E2EE_ADMIN`);

    // Session rotation (new login generation) also clears any cached grant.
    tokenStore.set('access-2', 'refresh-2');
    fetchMock.mockResolvedValueOnce(
      jsonResponse(200, {
        token: 'rotated-out-token',
        expiresAt: new Date(Date.now() + 300_000).toISOString(),
        purpose: 'SOCIAL_SETTINGS',
        mfaRequired: false,
      }),
    );
    await requestAdminStepUp('SOCIAL_SETTINGS', { password: 'pw' });
    expect(cachedStepUpToken('SOCIAL_SETTINGS')).toBe('rotated-out-token');
    tokenStore.set('access-3', 'refresh-3');
    expect(cachedStepUpToken('SOCIAL_SETTINGS')).toBeNull();
    clearStepUpTokens();
  });

  it('attaches a valid cached token once without prompting and clears it after use', async () => {
    const settingsHeaders: Record<string, string>[] = [];
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      if (url === '/api/v1/admin/step-up') {
        return jsonResponse(200, {
          token: 'cached-token',
          expiresAt: new Date(Date.now() + 300_000).toISOString(),
          purpose: 'E2EE_ADMIN',
          mfaRequired: false,
        });
      }
      if (url === '/api/v1/admin/e2ee/settings') {
        const headers = (init?.headers ?? {}) as Record<string, string>;
        settingsHeaders.push(headers);
        return headers[STEP_UP_HEADER] === 'cached-token'
          ? jsonResponse(200, { ok: true })
          : stepUpRequired();
      }
      throw new Error(`unstubbed ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    await requestAdminStepUp('E2EE_ADMIN', { password: 'pw' });
    expect(cachedStepUpToken('E2EE_ADMIN')).toBe('cached-token');
    const res = await api<{ ok: boolean }>('/api/v1/admin/e2ee/settings', {
      method: 'PATCH',
      body: { expectedRevision: 1, requireV2: false, maxActiveDevices: 10, reason: 'cached' },
    });
    expect(res.ok).toBe(true);
    expect(settingsHeaders).toHaveLength(1);
    expect(settingsHeaders[0][STEP_UP_HEADER]).toBe('cached-token');
    expect(cachedStepUpToken('E2EE_ADMIN')).toBeNull();
    expect(fetchMock.mock.calls.filter(([url]) => url === '/api/v1/admin/step-up')).toHaveLength(1);
  });

  it('rejects a malformed step-up response without echoing the token', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(
      jsonResponse(200, { token: 'leak-token-value', expiresAt: 'not-a-date', purpose: 'E2EE_ADMIN' }),
    ));
    await expect(requestAdminStepUp('E2EE_ADMIN', { password: 'pw' })).rejects.toMatchObject({
      code: 'MALFORMED_RESPONSE',
    });
    try {
      await requestAdminStepUp('E2EE_ADMIN', { password: 'pw' });
    } catch (err) {
      expect(String(err)).not.toContain('leak-token-value');
      expect((err as Error).message).not.toContain('leak-token-value');
    }
    expect(cachedStepUpToken('E2EE_ADMIN')).toBeNull();
  });
});

describe('step-up prompt flow', () => {
  it('prompts on 428, submits password + TOTP, retries once with the header, and never stores secrets', async () => {
    const user = userEvent.setup();
    const consoleSpies = [
      vi.spyOn(console, 'log').mockImplementation(() => {}),
      vi.spyOn(console, 'info').mockImplementation(() => {}),
      vi.spyOn(console, 'warn').mockImplementation(() => {}),
      vi.spyOn(console, 'error').mockImplementation(() => {}),
    ];
    const calls: { url: string; init?: RequestInit }[] = [];
    let settingsCalls = 0;
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      calls.push({ url, init });
      if (url === '/api/v1/admin/me') return meResponse();
      if (url === '/api/v1/admin/e2ee/settings') {
        settingsCalls += 1;
        const headers = (init?.headers ?? {}) as Record<string, string>;
        if (!headers[STEP_UP_HEADER]) return stepUpRequired();
        if (headers[STEP_UP_HEADER] === 'grant-token-abc') return jsonResponse(200, { ok: true });
        return stepUpRequired();
      }
      if (url === '/api/v1/admin/step-up') {
        return jsonResponse(200, {
          token: 'grant-token-abc',
          expiresAt: new Date(Date.now() + 300_000).toISOString(),
          purpose: 'E2EE_ADMIN',
          mfaRequired: true,
        });
      }
      throw new Error(`unstubbed ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    renderProbe();
    await waitFor(() => expect(screen.getByTestId('me')).toHaveTextContent('ADMIN'));

    await user.click(screen.getByRole('button', { name: 'Run protected action' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Confirm your identity' });
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    expect(screen.getByText('Change E2EE fleet settings')).toBeInTheDocument();

    const password = screen.getByLabelText(/Current password/);
    expect(password).toHaveFocus();
    expect(password).toHaveAttribute('type', 'password');
    expect(password).toHaveAttribute('autocomplete', 'current-password');
    const codeInput = screen.getByLabelText(/Authenticator code/);
    expect(codeInput).toHaveAttribute('autocomplete', 'one-time-code');

    // Focus trap: Tab/Shift+Tab stay inside the alertdialog.
    for (let i = 0; i < 6; i += 1) {
      await user.tab();
      expect(dialog.contains(document.activeElement)).toBe(true);
    }
    await user.tab({ shift: true });
    expect(dialog.contains(document.activeElement)).toBe(true);
    password.focus();
    expect(password).toHaveFocus();

    await user.type(password, 's3cret-pass');
    await user.type(codeInput, '123456');
    await user.click(screen.getByRole('button', { name: 'Verify and continue' }));

    await waitFor(() => expect(screen.getByTestId('result')).toHaveTextContent('ok:true'));
    expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument();

    const stepUpCall = calls.find((call) => call.url === '/api/v1/admin/step-up');
    expect(stepUpCall).toBeTruthy();
    expect(JSON.parse(String(stepUpCall?.init?.body))).toEqual({
      purpose: 'E2EE_ADMIN',
      password: 's3cret-pass',
      totpCode: '123456',
    });
    expect(settingsCalls).toBe(2);
    const settingsCallsList = calls.filter((call) => call.url === '/api/v1/admin/e2ee/settings');
    const firstHeaders = (settingsCallsList[0].init?.headers ?? {}) as Record<string, string>;
    const retryHeaders = (settingsCallsList[1].init?.headers ?? {}) as Record<string, string>;
    expect(firstHeaders[STEP_UP_HEADER]).toBeUndefined();
    expect(retryHeaders[STEP_UP_HEADER]).toBe('grant-token-abc');
    expect(retryHeaders.Authorization).toBe('Bearer access-1');

    // The single-use token and credentials are not retained anywhere.
    expect(cachedStepUpToken('E2EE_ADMIN')).toBeNull();
    const stored = [...Array(sessionStorage.length)]
      .map((_, i) => `${sessionStorage.key(i)}=${sessionStorage.getItem(sessionStorage.key(i) ?? '')}`)
      .join('\n');
    expect(stored).not.toContain('grant-token-abc');
    expect(stored).not.toContain('s3cret-pass');
    expect(stored).not.toContain('123456');
    for (const spy of consoleSpies) {
      for (const args of spy.mock.calls) {
        const line = args.map(String).join(' ');
        expect(line).not.toContain('grant-token-abc');
        expect(line).not.toContain('s3cret-pass');
        expect(line).not.toContain('123456');
      }
    }
  });

  it('keeps the dialog open for wrong password and MFA errors, supports recovery codes, and retries after correction', async () => {
    const user = userEvent.setup();
    const stepUpBodies: Record<string, unknown>[] = [];
    let settingsCalls = 0;
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      if (url === '/api/v1/admin/me') return meResponse();
      const headers = (init?.headers ?? {}) as Record<string, string>;
      if (url === '/api/v1/admin/e2ee/settings') {
        settingsCalls += 1;
        return headers[STEP_UP_HEADER] === 'recovery-token'
          ? jsonResponse(200, { ok: true })
          : stepUpRequired();
      }
      if (url === '/api/v1/admin/step-up') {
        const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
        stepUpBodies.push(body);
        if (body.password !== 'correct-pw') {
          return jsonResponse(400, { error: { code: 'WRONG_PASSWORD', message: 'Current password is incorrect' } });
        }
        if (!body.totpCode && !body.recoveryCode) {
          return jsonResponse(400, {
            error: { code: 'MFA_CODE_INVALID', message: 'A TOTP or recovery code is required for step-up' },
          });
        }
        if (body.totpCode === '000000') {
          return jsonResponse(400, { error: { code: 'MFA_CODE_INVALID', message: 'Invalid authentication code' } });
        }
        if (body.recoveryCode === 'ABCD-EFGH') {
          return jsonResponse(200, {
            token: 'recovery-token',
            expiresAt: new Date(Date.now() + 300_000).toISOString(),
            purpose: 'E2EE_ADMIN',
            mfaRequired: true,
          });
        }
        return jsonResponse(400, { error: { code: 'MFA_CODE_INVALID', message: 'Invalid authentication code' } });
      }
      throw new Error(`unstubbed ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    renderProbe();
    await waitFor(() => expect(screen.getByTestId('me')).toHaveTextContent('ADMIN'));

    await user.click(screen.getByRole('button', { name: 'Run protected action' }));
    const password = await screen.findByLabelText(/Current password/);
    await user.type(password, 'wrong-pw');
    await user.click(screen.getByRole('button', { name: 'Verify and continue' }));
    expect(await screen.findByText('Current password is incorrect. Try again.')).toBeInTheDocument();
    expect(screen.getByRole('alertdialog')).toBeInTheDocument();
    expect(screen.getByTestId('error')).toHaveTextContent('');

    // Correct password with no MFA code: backend says MFA is required.
    await user.clear(password);
    await user.type(password, 'correct-pw');
    await user.click(screen.getByRole('button', { name: 'Verify and continue' }));
    expect(await screen.findByText(/MFA is enabled for this account/)).toBeInTheDocument();

    // Wrong authenticator code stays in dialog with a clear MFA error.
    const codeInput = screen.getByLabelText(/Authenticator code/);
    await user.type(codeInput, '000000');
    await user.click(screen.getByRole('button', { name: 'Verify and continue' }));
    expect(await screen.findByText(/The authentication code is invalid or was already used/)).toBeInTheDocument();

    // Switch to recovery code mode and finish.
    await user.click(screen.getByRole('button', { name: 'Use recovery code' }));
    const recoveryInput = screen.getByLabelText(/Recovery code/);
    expect(recoveryInput).toHaveValue('');
    expect(recoveryInput).toHaveAttribute('autocomplete', 'off');
    await user.type(recoveryInput, 'ABCD-EFGH');
    await user.click(screen.getByRole('button', { name: 'Verify and continue' }));

    await waitFor(() => expect(screen.getByTestId('result')).toHaveTextContent('ok:true'));
    expect(settingsCalls).toBe(2);
    const lastBody = stepUpBodies[stepUpBodies.length - 1];
    expect(lastBody).toEqual({ purpose: 'E2EE_ADMIN', password: 'correct-pw', recoveryCode: 'ABCD-EFGH' });
    expect(lastBody).not.toHaveProperty('totpCode');
    for (const body of stepUpBodies) {
      expect(JSON.stringify(body)).not.toContain('token');
    }
  });

  it('surfaces a clear cancellation error when Esc or Close cancels the prompt without calling step-up', async () => {
    const user = userEvent.setup();
    let roleCalls = 0;
    let stepUpCalls = 0;
    const fetchMock = vi.fn(async (url: string) => {
      if (url === '/api/v1/admin/me') return meResponse();
      if (url === '/api/v1/admin/users/u1/role') {
        roleCalls += 1;
        return stepUpRequired();
      }
      if (url === '/api/v1/admin/step-up') {
        stepUpCalls += 1;
        return jsonResponse(500, { error: { code: 'SERVER_ERROR', message: 'should not be called' } });
      }
      throw new Error(`unstubbed ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    renderProbe('/api/v1/admin/users/u1/role', 'PATCH');
    await waitFor(() => expect(screen.getByTestId('me')).toHaveTextContent('ADMIN'));

    await user.click(screen.getByRole('button', { name: 'Run protected action' }));
    await screen.findByRole('alertdialog', { name: 'Confirm your identity' });
    expect(screen.getByText('Change a staff role')).toBeInTheDocument();
    await user.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument());
    expect(screen.getByTestId('error')).toHaveTextContent('STEP_UP_CANCELLED|Step-up verification was cancelled');
    expect(roleCalls).toBe(1);
    expect(stepUpCalls).toBe(0);

    // The global formatter maps the cancellation to operator-friendly copy.
    await user.click(screen.getByRole('button', { name: 'Run protected action' }));
    await screen.findByRole('alertdialog');
    await user.click(screen.getByRole('button', { name: 'Close' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument());
    expect(screen.getByTestId('error')).toHaveTextContent('STEP_UP_CANCELLED');
  });

  it('closes an open step-up prompt and cancels the action when the session ends', async () => {
    const user = userEvent.setup();
    let signOutSession: (() => Promise<void>) | null = null;
    function SignOutCapture() {
      const session = useSession();
      signOutSession = session.signOut;
      return null;
    }
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      if (url === '/api/v1/admin/me') return meResponse();
      if (url === '/api/v1/auth/logout') return new Response(null, { status: 204 });
      if (url === '/api/v1/admin/e2ee/settings') return stepUpRequired();
      if (url === '/api/v1/admin/step-up') {
        throw new Error(`unexpected step-up call ${String(init?.method)}`);
      }
      throw new Error(`unstubbed ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    render(
      <I18nProvider>
        <SessionProvider idleTimeoutMs={60 * 60_000}>
          <StepUpProbe />
          <SignOutCapture />
        </SessionProvider>
      </I18nProvider>,
    );
    await waitFor(() => expect(screen.getByTestId('me')).toHaveTextContent('ADMIN'));

    await user.click(screen.getByRole('button', { name: 'Run protected action' }));
    await screen.findByRole('alertdialog', { name: 'Confirm your identity' });

    await act(async () => {
      await signOutSession?.();
    });

    await waitFor(() => expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument());
    expect(screen.getByTestId('me')).toHaveTextContent('');
    await waitFor(() => expect(screen.getByTestId('error')).toHaveTextContent('STEP_UP_CANCELLED'));
    expect(tokenStore.access).toBeNull();
  });

  it('keeps the session and dialog open when the current password is rejected with 401', async () => {
    const user = userEvent.setup();
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      if (url === '/api/v1/admin/me') return meResponse();
      if (url === '/api/v1/auth/refresh') {
        return jsonResponse(200, { accessToken: 'rotated', refreshToken: 'rotated-refresh' });
      }
      if (url === '/api/v1/admin/e2ee/settings') {
        const headers = (init?.headers ?? {}) as Record<string, string>;
        return headers[STEP_UP_HEADER] ? jsonResponse(200, { ok: true }) : stepUpRequired();
      }
      if (url === '/api/v1/admin/step-up') {
        return jsonResponse(401, {
          error: { code: 'WRONG_PASSWORD', message: 'Current password is incorrect' },
        });
      }
      throw new Error(`unstubbed ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    renderProbe();
    await waitFor(() => expect(screen.getByTestId('me')).toHaveTextContent('ADMIN'));

    await user.click(screen.getByRole('button', { name: 'Run protected action' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Confirm your identity' });
    await user.type(within(dialog).getByLabelText(/Current password/), 'wrong-password');
    await user.click(within(dialog).getByRole('button', { name: 'Verify and continue' }));

    expect(await within(dialog).findByRole('alert')).toHaveTextContent(
      'Current password is incorrect. Try again.',
    );
    expect(screen.getByRole('alertdialog', { name: 'Confirm your identity' })).toBeInTheDocument();
    expect(screen.getByTestId('me')).toHaveTextContent('ADMIN');
    expect(tokenStore.access).toBe('access-1');
    expect(fetchMock.mock.calls.some(([url]) => url === '/api/v1/auth/refresh')).toBe(false);
  });

  it('ignores an expired cached token, prompts for a fresh one, and retries with it', async () => {
    const user = userEvent.setup();
    const generation = tokenStore.generation;
    sessionStorage.setItem(
      `admin.stepUp.${generation}.E2EE_ADMIN`,
      JSON.stringify({
        generation,
        purpose: 'E2EE_ADMIN',
        token: 'stale-token',
        expiresAt: Date.now() - 1000,
      }),
    );
    const settingsHeaders: Record<string, string>[] = [];
    let stepUpCalls = 0;
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      if (url === '/api/v1/admin/me') return meResponse();
      if (url === '/api/v1/admin/e2ee/settings') {
        const headers = (init?.headers ?? {}) as Record<string, string>;
        settingsHeaders.push(headers);
        return headers[STEP_UP_HEADER] === 'fresh-token'
          ? jsonResponse(200, { ok: true })
          : stepUpRequired();
      }
      if (url === '/api/v1/admin/step-up') {
        stepUpCalls += 1;
        return jsonResponse(200, {
          token: 'fresh-token',
          expiresAt: new Date(Date.now() + 300_000).toISOString(),
          purpose: 'E2EE_ADMIN',
          mfaRequired: false,
        });
      }
      throw new Error(`unstubbed ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    renderProbe();
    await waitFor(() => expect(screen.getByTestId('me')).toHaveTextContent('ADMIN'));

    await user.click(screen.getByRole('button', { name: 'Run protected action' }));
    const password = await screen.findByLabelText(/Current password/);
    await user.type(password, 'pw');
    await user.click(screen.getByRole('button', { name: 'Verify and continue' }));
    await waitFor(() => expect(screen.getByTestId('result')).toHaveTextContent('ok:true'));

    expect(stepUpCalls).toBe(1);
    expect(settingsHeaders).toHaveLength(2);
    expect(settingsHeaders[0][STEP_UP_HEADER]).toBeUndefined();
    expect(settingsHeaders[1][STEP_UP_HEADER]).toBe('fresh-token');
  });

  it('shows the normal error when the retry fails, without leaking the token, and never retries twice', async () => {
    const user = userEvent.setup();
    let settingsCalls = 0;
    let stepUpCalls = 0;
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      if (url === '/api/v1/admin/me') return meResponse();
      if (url === '/api/v1/admin/e2ee/settings') {
        settingsCalls += 1;
        const headers = (init?.headers ?? {}) as Record<string, string>;
        if (!headers[STEP_UP_HEADER]) return stepUpRequired();
        return headers[STEP_UP_HEADER] === 'single-use-token-xyz'
          ? jsonResponse(409, { error: { code: 'E2EE_SETTINGS_CONFLICT', message: 'stale revision' } })
          : stepUpRequired();
      }
      if (url === '/api/v1/admin/step-up') {
        stepUpCalls += 1;
        return jsonResponse(200, {
          token: 'single-use-token-xyz',
          expiresAt: new Date(Date.now() + 300_000).toISOString(),
          purpose: 'E2EE_ADMIN',
          mfaRequired: false,
        });
      }
      throw new Error(`unstubbed ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    renderProbe();
    await waitFor(() => expect(screen.getByTestId('me')).toHaveTextContent('ADMIN'));

    await user.click(screen.getByRole('button', { name: 'Run protected action' }));
    await user.type(await screen.findByLabelText(/Current password/), 'pw');
    await user.click(screen.getByRole('button', { name: 'Verify and continue' }));

    await waitFor(() => expect(screen.getByTestId('result')).toHaveTextContent('error'));
    const errorText = screen.getByTestId('error').textContent ?? '';
    expect(errorText).toContain('E2EE_SETTINGS_CONFLICT');
    expect(errorText).not.toContain('single-use-token-xyz');
    expect(errorText).not.toContain('pw');
    expect(settingsCalls).toBe(2);
    expect(stepUpCalls).toBe(1);
    expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument();
    expect(cachedStepUpToken('E2EE_ADMIN')).toBeNull();
  });

  it('shows the normal 428 error if the single retry is still rejected (no prompt loop)', async () => {
    const user = userEvent.setup();
    let settingsCalls = 0;
    let stepUpCalls = 0;
    const fetchMock = vi.fn(async (url: string) => {
      if (url === '/api/v1/admin/me') return meResponse();
      if (url === '/api/v1/admin/e2ee/settings') {
        settingsCalls += 1;
        return stepUpRequired();
      }
      if (url === '/api/v1/admin/step-up') {
        stepUpCalls += 1;
        return jsonResponse(200, {
          token: 'burned-token',
          expiresAt: new Date(Date.now() + 300_000).toISOString(),
          purpose: 'E2EE_ADMIN',
          mfaRequired: false,
        });
      }
      throw new Error(`unstubbed ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    renderProbe();
    await waitFor(() => expect(screen.getByTestId('me')).toHaveTextContent('ADMIN'));

    await user.click(screen.getByRole('button', { name: 'Run protected action' }));
    await user.type(await screen.findByLabelText(/Current password/), 'pw');
    await user.click(screen.getByRole('button', { name: 'Verify and continue' }));

    await waitFor(() => expect(screen.getByTestId('result')).toHaveTextContent('error'));
    expect(screen.getByTestId('error')).toHaveTextContent('STEP_UP_REQUIRED');
    expect(settingsCalls).toBe(2);
    expect(stepUpCalls).toBe(1);
    expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument();
  });
});
