import { StrictMode } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import LoginPage from '../../src/pages/LoginPage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider, useSession } from '../../src/auth';
import { ApiException, tokenStore } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return {
    ...actual,
    api: vi.fn(),
    login: vi.fn(),
  };
});

import { api, login } from '../../src/api';

const renderLogin = (strictMode = false) =>
  render(
    <MemoryRouter>
      <I18nProvider>
        <SessionProvider>
          <LoginPage />
        </SessionProvider>
      </I18nProvider>
    </MemoryRouter>,
    { wrapper: strictMode ? StrictMode : undefined },
  );

beforeEach(() => {
  vi.mocked(api).mockReset();
  vi.mocked(login).mockReset();
  sessionStorage.clear();
  // The language choice persists in localStorage; reset it so the
  // Vietnamese rendering test cannot leak into the English assertions.
  localStorage.clear();
});

describe('LoginPage', () => {
  it('renders the sign-in form with labels', () => {
    renderLogin();
    expect(screen.getByLabelText('Email or phone')).toBeInTheDocument();
    expect(screen.getByLabelText('Password')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Sign in' })).toBeInTheDocument();
  });

  it('renders the brand lockup, welcome hierarchy, and footnote', () => {
    renderLogin();
    expect(screen.getByText('NexaChat Admin')).toBeInTheDocument();
    expect(
      screen.getByRole('heading', { level: 1, name: 'Welcome back' }),
    ).toBeInTheDocument();
    expect(
      screen.getByText('Sign in with an admin account to continue.'),
    ).toBeInTheDocument();
    expect(screen.getByText('Authorized staff only.')).toBeInTheDocument();
  });

  it('renders the login copy in Vietnamese', async () => {
    const user = userEvent.setup();
    renderLogin();
    await user.click(screen.getByRole('radio', { name: 'Tiếng Việt' }));
    expect(
      await screen.findByRole('heading', { level: 1, name: 'Chào mừng trở lại' }),
    ).toBeInTheDocument();
    expect(
      screen.getByText('Đăng nhập bằng tài khoản quản trị để tiếp tục.'),
    ).toBeInTheDocument();
    expect(
      screen.getByText('Chỉ dành cho nhân viên được ủy quyền.'),
    ).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Đăng nhập' })).toBeInTheDocument();
  });

  it('shows staff error when login succeeds but /me rejects', async () => {
    const user = userEvent.setup();
    renderLogin();
    (api as ReturnType<typeof vi.fn>).mockRejectedValue(
      new ApiException(403, 'FORBIDDEN', 'no'),
    );
    await user.type(screen.getByLabelText('Email or phone'), '+841234');
    await user.type(screen.getByLabelText('Password'), 'secret');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'This account does not have access to NexaChat Admin. Use an authorized staff account.',
    );

    await user.click(screen.getByRole('radio', { name: 'Tiếng Việt' }));
    await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent(
      'Tài khoản này không có quyền vào NexaChat Admin. Hãy dùng tài khoản nhân viên được cấp quyền.',
    ));
    expect(screen.getByRole('textbox')).toHaveValue('+841234');
    expect(screen.getByLabelText('Mật khẩu')).toHaveValue('secret');
  });

  it.each([
    [new ApiException(429, 'RATE_LIMITED', 'raw', 1), 'Too many sign-in attempts. Wait 1 second and try again.'],
    [new ApiException(429, 'SIGN_IN_LOCKED', 'raw'), 'Too many sign-in attempts. Wait a moment and try again.'],
    [new ApiException(403, 'ACCOUNT_SUSPENDED', 'raw'), 'This account is suspended. Contact your administrator for help.'],
    [new ApiException(0, 'TIMEOUT', 'raw'), 'The request timed out. Try again.'],
    [new ApiException(503, 'INTERNAL_FAILURE', 'raw'), 'NexaChat could not complete sign-in. Try again in a moment.'],
  ])('shows localized next steps for sign-in status %s', async (error, expected) => {
    const user = userEvent.setup();
    vi.mocked(login).mockRejectedValueOnce(error);
    renderLogin();
    await user.type(screen.getByLabelText('Email or phone'), 'staff@example.test');
    await user.type(screen.getByLabelText('Password'), 'fixture-password');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent(expected);
    expect(alert).not.toHaveTextContent(/raw|SIGN_IN_LOCKED|RATE_LIMITED|INTERNAL_FAILURE/);
  });

  it('shows the session verification notice once even in StrictMode', () => {
    sessionStorage.setItem('admin.sessionExpired', '1');
    const { unmount } = renderLogin(true);
    expect(screen.getByRole('status')).toHaveTextContent(
      'NexaChat could not verify your session. Sign in again to continue.',
    );
    expect(sessionStorage.getItem('admin.sessionExpired')).toBeNull();
    unmount();
    renderLogin(true);
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });

  it('leaves a replacement session intact when the old profile lookup fails', async () => {
    let failLookup!: (reason: ApiException) => void;
    vi.mocked(api).mockReturnValueOnce(new Promise((_resolve, reject) => {
      failLookup = reject;
    }));
    tokenStore.set('session-a', 'refresh-a');
    renderLogin();

    tokenStore.set('session-b', 'refresh-b');
    await act(async () => {
      failLookup(new ApiException(403, 'FORBIDDEN', 'Fixture profile unavailable'));
    });

    expect(tokenStore.access).toBe('session-b');
    expect(tokenStore.refresh).toBe('refresh-b');
  });

  it('escapes user input — phone typed stays a value, never HTML', async () => {
    const user = userEvent.setup();
    const { container } = renderLogin();
    await user.type(screen.getByLabelText('Email or phone'), '<img src=x onerror=alert(1)>');
    expect(container.querySelector('img')).toBeNull();
    expect(screen.getByLabelText('Email or phone')).toHaveValue('<img src=x onerror=alert(1)>');
  });

  it('toggles password visibility with an accessible button', async () => {
    const user = userEvent.setup();
    renderLogin();
    const passwordInput = screen.getByLabelText('Password');
    expect(passwordInput).toHaveAttribute('type', 'password');
    const toggle = screen.getByRole('button', { name: 'Show characters' });
    await user.click(toggle);
    expect(passwordInput).toHaveAttribute('type', 'text');
    expect(screen.getByRole('button', { name: 'Hide characters' })).toHaveAttribute('aria-pressed', 'true');
  });

  it('keeps .password-toggle absolutely positioned inside the password wrapper (R-1)', async () => {
    const fs = await import('node:fs');
    const path = await import('node:path');
    const css = fs.readFileSync(path.resolve(process.cwd(), 'src/styles.css'), 'utf8');
    const toggleRules = [...css.matchAll(/\.password-toggle\s*\{([^}]*)\}/g)].map((m) => m[1]);
    expect(toggleRules.length).toBeGreaterThan(0);
    expect(toggleRules.some((body) => /position\s*:\s*absolute/.test(body))).toBe(true);
    expect(toggleRules.some((body) => /position\s*:\s*relative/.test(body))).toBe(false);
  });

  it('preserves tokens and exposes bootError for retry when session bootstrap fails transiently (WD-14)', async () => {
    function BootProbe() {
      const { me, bootError, retryBoot } = useSession();
      return (
        <div>
          <span data-testid="me">{me ? me.userId : 'none'}</span>
          <span data-testid="boot-error">{bootError ? 'err' : 'ok'}</span>
          <button type="button" onClick={retryBoot}>Retry boot</button>
        </div>
      );
    }

    tokenStore.set('old-access', 'keep-refresh');
    vi.mocked(api)
      .mockRejectedValueOnce(new ApiException(503, 'TRANSIENT_REFRESH_FAILED', 'Temporary outage'))
      .mockResolvedValueOnce({ userId: 'u-root', role: 'ADMIN', displayName: 'Root' });

    render(
      <SessionProvider>
        <BootProbe />
      </SessionProvider>,
    );

    await act(async () => {
      await Promise.resolve();
    });

    expect(screen.getByTestId('me')).toHaveTextContent('none');
    expect(screen.getByTestId('boot-error')).toHaveTextContent('err');
    expect(tokenStore.refresh).toBe('keep-refresh');

    await userEvent.click(screen.getByRole('button', { name: 'Retry boot' }));
    expect(await screen.findByText('u-root')).toBeInTheDocument();
    expect(screen.getByTestId('boot-error')).toHaveTextContent('ok');
  });

  it('shows the unconfirmed-revocation warning when sign-out revocation times out', async () => {
    vi.useFakeTimers();
    try {
      let signOutRef!: () => Promise<void>;
      function Probe() {
        const { signOut, signOutWarning } = useSession();
        signOutRef = signOut;
        return <div data-testid="warning">{signOutWarning ? 'warn' : 'clear'}</div>;
      }
      render(
        <MemoryRouter>
          <I18nProvider>
            <SessionProvider>
              <Probe />
            </SessionProvider>
          </I18nProvider>
        </MemoryRouter>,
      );
      tokenStore.set('acc', 'ref');
      vi.stubGlobal(
        'fetch',
        vi.fn().mockImplementation((_url: string, init: RequestInit) =>
          new Promise<Response>((_resolve, reject) => {
            init.signal?.addEventListener('abort', () =>
              reject(new DOMException('Aborted', 'AbortError')),
            );
          }),
        ),
      );

      let pending!: Promise<void>;
      await act(async () => {
        pending = signOutRef();
        await Promise.resolve();
      });
      expect(tokenStore.access).toBeNull();
      expect(screen.getByTestId('warning')).toHaveTextContent('clear');

      await act(async () => {
        await vi.advanceTimersByTimeAsync(15_000);
        await pending;
      });
      expect(screen.getByTestId('warning')).toHaveTextContent('warn');
    } finally {
      vi.useRealTimers();
      vi.unstubAllGlobals();
      localStorage.clear();
    }
  });

  it('clears a stale admin.sessionExpired flag on deliberate sign-out (AD-L1)', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(null, { status: 204 })));
    function SignOutProbe() {
      const { signOut } = useSession();
      return (
        <button type="button" onClick={signOut}>
          Sign out
        </button>
      );
    }
    render(
      <MemoryRouter>
        <I18nProvider>
          <SessionProvider>
            <SignOutProbe />
          </SessionProvider>
        </I18nProvider>
      </MemoryRouter>,
    );
    tokenStore.set('acc', 'ref');
    sessionStorage.setItem('admin.sessionExpired', '1');
    await userEvent.click(screen.getByRole('button', { name: 'Sign out' }));
    expect(sessionStorage.getItem('admin.sessionExpired')).toBeNull();
    expect(tokenStore.access).toBeNull();
    vi.unstubAllGlobals();
  });
});
