import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import App from '../../src/App';
import Layout from '../../src/components/Layout';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider, useSession } from '../../src/auth';
import {
  ApiException,
  IDLE_SIGNED_OUT_KEY,
  SESSION_EXPIRED_KEY,
  tokenStore,
} from '../../src/api';
import {
  SESSION_SYNC_STORAGE_KEY,
  broadcastSessionRefresh,
} from '../../src/lib/sessionSync';
import {
  decodeJwtExp,
  formatSessionRemaining,
  resolveSessionExpiresAt,
} from '../../src/lib/jwt';
import { IDLE_TIMEOUT_STORAGE_KEY, resolveIdleTimeoutMs } from '../../src/lib/sessionPolicy';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn(), revokeSession: vi.fn() };
});

import { api, revokeSession } from '../../src/api';

const apiMock = vi.mocked(api);
const revokeMock = vi.mocked(revokeSession);

const adminMe = { userId: 'admin-1', role: 'ADMIN', displayName: 'Root' };
const moderatorMe = { userId: 'admin-1', role: 'MODERATOR', displayName: 'Root' };

function Probe() {
  const { me, isAdmin, loading, signOutWarning } = useSession();
  return (
    <div>
      <span data-testid="me">{me ? `${me.userId}:${me.role}` : 'none'}</span>
      <span data-testid="admin">{isAdmin ? 'yes' : 'no'}</span>
      <span data-testid="loading">{loading ? 'yes' : 'no'}</span>
      <span data-testid="warning">{signOutWarning ? 'warn' : 'clear'}</span>
    </div>
  );
}

const settle = async () => {
  await act(async () => {
    for (let i = 0; i < 6; i += 1) await Promise.resolve();
  });
};

const advance = async (ms: number) => {
  await act(async () => {
    await vi.advanceTimersByTimeAsync(ms);
  });
};

const renderProbe = (props: { idleTimeoutMs?: number; idleWarningMs?: number } = {}) =>
  render(
    <MemoryRouter initialEntries={['/overview']}>
      <I18nProvider>
        <SessionProvider {...props}>
          <Probe />
        </SessionProvider>
      </I18nProvider>
    </MemoryRouter>,
  );

const renderApp = (props: { idleTimeoutMs?: number; idleWarningMs?: number } = {}) =>
  render(
    <MemoryRouter initialEntries={['/overview']}>
      <I18nProvider>
        <SessionProvider {...props}>
          <App />
        </SessionProvider>
      </I18nProvider>
    </MemoryRouter>,
  );

const defaultRoutes = (me: typeof adminMe | typeof moderatorMe = adminMe) =>
  apiMock.mockImplementation((path: string) => {
    if (path === '/api/v1/admin/me') return Promise.resolve(me as never);
    return Promise.reject(new ApiException(503, 'OFFLINE', 'fixture'));
  });

const dispatchRefresh = (me: { userId: string; role: string; displayName: string | null }, id: string) => {
  window.dispatchEvent(
    new StorageEvent('storage', {
      key: SESSION_SYNC_STORAGE_KEY,
      newValue: JSON.stringify({ source: 'other-tab', id, type: 'refresh', at: Date.now(), me }),
    }),
  );
};

const dispatchEnd = (type: 'signout' | 'expired', id: string) => {
  window.dispatchEvent(
    new StorageEvent('storage', {
      key: SESSION_SYNC_STORAGE_KEY,
      newValue: JSON.stringify({ source: 'other-tab', id, type, at: Date.now() }),
    }),
  );
};

const setVisibility = (state: 'visible' | 'hidden') => {
  Object.defineProperty(document, 'visibilityState', {
    configurable: true,
    get: () => state,
  });
};

function base64Url(value: string): string {
  return btoa(value).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function jwtWithExp(expEpochSeconds: number): string {
  return `${base64Url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }))}.${base64Url(
    JSON.stringify({ sub: 'admin-1', exp: expEpochSeconds }),
  )}.signature`;
}

beforeEach(() => {
  apiMock.mockReset();
  revokeMock.mockReset();
  revokeMock.mockResolvedValue(true);
  localStorage.clear();
  sessionStorage.clear();
  setVisibility('visible');
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
  delete (document as unknown as Record<string, unknown>).visibilityState;
});

describe('session profile refresh and authority changes (P1.2)', () => {
  it('refreshes /me on focus and visibility after the 30s throttle and applies role demotion without reload', async () => {
    vi.useFakeTimers();
    tokenStore.set('access-a', 'refresh-a');
    defaultRoutes(adminMe);
    renderProbe();
    await settle();
    expect(screen.getByTestId('me')).toHaveTextContent('admin-1:ADMIN');
    expect(screen.getByTestId('admin')).toHaveTextContent('yes');
    expect(apiMock.mock.calls.filter(([p]) => p === '/api/v1/admin/me')).toHaveLength(1);

    // Immediate focus / visibility churn is throttled.
    act(() => {
      window.dispatchEvent(new Event('focus'));
      document.dispatchEvent(new Event('visibilitychange'));
    });
    await settle();
    expect(apiMock.mock.calls.filter(([p]) => p === '/api/v1/admin/me')).toHaveLength(1);

    // Hidden visibility events are ignored.
    await advance(30_000);
    defaultRoutes(moderatorMe);
    act(() => {
      setVisibility('hidden');
      document.dispatchEvent(new Event('visibilitychange'));
    });
    await settle();
    expect(apiMock.mock.calls.filter(([p]) => p === '/api/v1/admin/me')).toHaveLength(1);

    act(() => {
      setVisibility('visible');
      document.dispatchEvent(new Event('visibilitychange'));
    });
    await settle();
    expect(apiMock.mock.calls.filter(([p]) => p === '/api/v1/admin/me')).toHaveLength(2);
    expect(screen.getByTestId('me')).toHaveTextContent('admin-1:MODERATOR');
    expect(screen.getByTestId('admin')).toHaveTextContent('no');
    expect(tokenStore.access).toBe('access-a');

    // A later focus refresh re-checks and updates again; the refresh is shared
    // to other tabs via the session-sync channel (profile only, no tokens).
    await advance(30_000);
    defaultRoutes(adminMe);
    act(() => {
      window.dispatchEvent(new Event('focus'));
    });
    await settle();
    expect(screen.getByTestId('me')).toHaveTextContent('admin-1:ADMIN');
    const stored = localStorage.getItem(SESSION_SYNC_STORAGE_KEY) ?? '';
    expect(stored).toContain('"type":"refresh"');
    expect(stored).not.toContain('access-a');
    expect(stored).not.toContain('refresh-a');
  });

  it('signs out with the existing expired notice when a refresh returns 403 NOT_ADMIN', async () => {
    vi.useFakeTimers();
    tokenStore.set('access-a', 'refresh-a');
    defaultRoutes(adminMe);
    renderApp();
    await settle();
    expect(screen.getByText('Root')).toBeInTheDocument();

    await advance(30_000);
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.reject(new ApiException(403, 'NOT_ADMIN', 'role removed'));
      }
      return Promise.reject(new ApiException(503, 'OFFLINE', 'fixture'));
    });
    act(() => {
      window.dispatchEvent(new Event('focus'));
    });
    await settle();

    expect(tokenStore.access).toBeNull();
    expect(tokenStore.refresh).toBeNull();
    expect(screen.queryByText('Root')).toBeNull();
    vi.useRealTimers();
    expect(await screen.findByLabelText('Email or phone')).toBeInTheDocument();
    expect(screen.getByRole('status')).toHaveTextContent(
      'NexaChat could not verify your session. Sign in again to continue.',
    );
  });

  it('signs out with the expired notice when /me no longer reports a staff role', async () => {
    vi.useFakeTimers();
    tokenStore.set('access-a', 'refresh-a');
    defaultRoutes(adminMe);
    renderApp();
    await settle();
    expect(screen.getByText('Root')).toBeInTheDocument();

    await advance(30_000);
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'admin-1', role: 'USER', displayName: 'Root' } as never);
      }
      return Promise.reject(new ApiException(503, 'OFFLINE', 'fixture'));
    });
    act(() => {
      window.dispatchEvent(new Event('focus'));
    });
    await settle();

    expect(tokenStore.access).toBeNull();
    expect(screen.getByLabelText('Email or phone')).toBeInTheDocument();
    expect(screen.getByRole('status')).toHaveTextContent(
      'NexaChat could not verify your session. Sign in again to continue.',
    );
  });

  it('keeps the current session when a focus refresh fails transiently', async () => {
    vi.useFakeTimers();
    tokenStore.set('access-a', 'refresh-a');
    defaultRoutes(adminMe);
    renderProbe();
    await settle();
    await advance(30_000);
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.reject(new ApiException(503, 'TRANSIENT_REFRESH_FAILED', 'offline'));
      }
      return Promise.reject(new ApiException(503, 'OFFLINE', 'fixture'));
    });
    act(() => {
      window.dispatchEvent(new Event('focus'));
    });
    await settle();
    expect(screen.getByTestId('me')).toHaveTextContent('admin-1:ADMIN');
    expect(tokenStore.access).toBe('access-a');
    expect(sessionStorage.getItem(SESSION_EXPIRED_KEY)).toBeNull();
  });
});

describe('cross-tab session lifecycle hardening', () => {
  it('applies a role change broadcast from another tab and hides admin-only navigation', async () => {
    tokenStore.set('access-a', 'refresh-a');
    defaultRoutes(adminMe);
    renderApp();
    await settle();
    expect(screen.getByRole('link', { name: 'Social' })).toBeInTheDocument();

    act(() => {
      dispatchRefresh({ userId: 'admin-1', role: 'MODERATOR', displayName: 'Root' }, 'evt-role');
    });
    expect(screen.queryByRole('link', { name: 'Social' })).toBeNull();
    expect(screen.getByText('MODERATOR')).toBeInTheDocument();
    expect(tokenStore.access).toBe('access-a');
  });

  it('treats a broadcast refresh with a non-staff role as a server-side revocation', async () => {
    tokenStore.set('access-a', 'refresh-a');
    defaultRoutes(adminMe);
    renderApp();
    await settle();
    act(() => {
      dispatchRefresh({ userId: 'admin-1', role: 'USER', displayName: 'Root' }, 'evt-demoted');
    });
    await settle();
    expect(tokenStore.access).toBeNull();
    expect(screen.getByLabelText('Email or phone')).toBeInTheDocument();
    expect(screen.getByRole('status')).toHaveTextContent(
      'NexaChat could not verify your session. Sign in again to continue.',
    );
  });

  it('suppresses the revocation warning for an intentional remote logout while still revoking this tab token', async () => {
    tokenStore.set('access-a', 'refresh-a');
    revokeMock.mockResolvedValue(false);
    defaultRoutes(adminMe);
    renderApp();
    await settle();
    expect(screen.getByText('Root')).toBeInTheDocument();

    act(() => {
      dispatchEnd('signout', 'evt-duplicate-logout');
    });
    await settle();
    expect(revokeMock).toHaveBeenCalledWith('refresh-a', 'access-a');
    expect(screen.getByLabelText('Email or phone')).toBeInTheDocument();
    expect(screen.queryByText(/could not confirm that the server revoked this session/i)).toBeNull();
    expect(sessionStorage.getItem(SESSION_EXPIRED_KEY)).toBeNull();
  });

  it('keeps the expired notice for a real server revocation signal from another tab', async () => {
    tokenStore.set('access-a', 'refresh-a');
    defaultRoutes(adminMe);
    renderApp();
    await settle();
    act(() => {
      dispatchEnd('expired', 'evt-server-revoked');
    });
    await settle();
    expect(tokenStore.access).toBeNull();
    expect(screen.getByRole('status')).toHaveTextContent(
      'NexaChat could not verify your session. Sign in again to continue.',
    );
    expect(revokeMock).not.toHaveBeenCalled();
  });

  it('broadcasts profile refresh and end events without token material', () => {
    broadcastSessionRefresh({ userId: 'u1', role: 'ADMIN', displayName: 'Root' });
    const raw = localStorage.getItem(SESSION_SYNC_STORAGE_KEY) ?? '';
    expect(JSON.parse(raw)).toMatchObject({
      type: 'refresh',
      me: { userId: 'u1', role: 'ADMIN', displayName: 'Root' },
    });
    expect(raw).not.toContain('token');
  });
});

describe('inactivity lock', () => {
  it('warns 60s before timeout, resets on activity, supports Stay signed in, and auto signs out', async () => {
    vi.useFakeTimers();
    tokenStore.set('access-a', 'refresh-a');
    defaultRoutes(adminMe);
    renderProbe({ idleTimeoutMs: 10_000, idleWarningMs: 3_000 });
    await settle();
    expect(screen.getByTestId('me')).toHaveTextContent('admin-1:ADMIN');

    // Activity before the warning window resets the clock.
    await advance(5_000);
    act(() => {
      window.dispatchEvent(new KeyboardEvent('keydown', { key: 'a' }));
    });
    await advance(5_000);
    expect(screen.queryByRole('alertdialog')).toBeNull();
    await advance(2_000);
    const dialog = screen.getByRole('alertdialog', { name: 'Still there?' });
    expect(dialog).toHaveTextContent('You will be signed out in 3s because of inactivity.');
    expect(screen.getByRole('button', { name: 'Stay signed in' })).toHaveFocus();

    await advance(1_000);
    expect(screen.getByRole('alertdialog')).toHaveTextContent(
      'You will be signed out in 2s because of inactivity.',
    );
    // Clicking inside the dialog without choosing does not extend the lock.
    act(() => {
      fireEvent.mouseDown(dialog);
      fireEvent.keyDown(dialog, { key: 'a' });
    });
    expect(screen.getByRole('alertdialog')).toBeInTheDocument();

    // Stay signed in resets the inactivity clock and dismisses the warning.
    act(() => {
      fireEvent.click(screen.getByRole('button', { name: 'Stay signed in' }));
    });
    expect(screen.queryByRole('alertdialog')).toBeNull();
    await advance(6_000);
    expect(screen.queryByRole('alertdialog')).toBeNull();
    await advance(1_000);
    expect(screen.getByRole('alertdialog')).toBeInTheDocument();
    await advance(3_000);

    expect(screen.getByTestId('me')).toHaveTextContent('none');
    expect(tokenStore.access).toBeNull();
    expect(tokenStore.refresh).toBeNull();
    expect(sessionStorage.getItem(IDLE_SIGNED_OUT_KEY)).toBe('1');
    expect(revokeMock).toHaveBeenCalledWith('refresh-a', 'access-a');
    expect(JSON.parse(localStorage.getItem(SESSION_SYNC_STORAGE_KEY) ?? '{}')).toMatchObject({
      type: 'signout',
    });
  });

  it('signs out immediately from the warning dialog and clears the idle notice', async () => {
    vi.useFakeTimers();
    tokenStore.set('access-a', 'refresh-a');
    defaultRoutes(adminMe);
    renderProbe({ idleTimeoutMs: 5_000, idleWarningMs: 2_000 });
    await settle();
    await advance(3_000);
    expect(screen.getByRole('alertdialog')).toBeInTheDocument();
    act(() => {
      fireEvent.click(screen.getByRole('button', { name: 'Sign out now' }));
    });
    await settle();
    expect(screen.getByTestId('me')).toHaveTextContent('none');
    expect(tokenStore.access).toBeNull();
    expect(sessionStorage.getItem(IDLE_SIGNED_OUT_KEY)).toBeNull();
    expect(sessionStorage.getItem(SESSION_EXPIRED_KEY)).toBeNull();
    expect(revokeMock).toHaveBeenCalledTimes(1);
  });

  it('shows the idle notice on the login screen and expires immediately when returning after the timeout', async () => {
    vi.useFakeTimers();
    tokenStore.set('access-a', 'refresh-a');
    defaultRoutes(adminMe);
    renderApp({ idleTimeoutMs: 5_000, idleWarningMs: 2_000 });
    await settle();
    expect(screen.getByText('Root')).toBeInTheDocument();

    // Hidden tabs skip the warning tick; on return past the timeout the lock
    // evaluates the wall-clock elapsed time and signs out.
    act(() => {
      setVisibility('hidden');
      document.dispatchEvent(new Event('visibilitychange'));
    });
    await advance(6_000);
    act(() => {
      setVisibility('visible');
      document.dispatchEvent(new Event('visibilitychange'));
    });
    await settle();
    expect(tokenStore.access).toBeNull();
    expect(screen.getByLabelText('Email or phone')).toBeInTheDocument();
    expect(screen.getByRole('status')).toHaveTextContent(
      'You were signed out automatically after a period of inactivity.',
    );
  });

  it('resolves the idle timeout from provider override, env, localStorage, then default', () => {
    delete (import.meta.env as Record<string, unknown>).VITE_ADMIN_IDLE_TIMEOUT_MINUTES;
    expect(resolveIdleTimeoutMs()).toBe(15 * 60_000);
    localStorage.setItem(IDLE_TIMEOUT_STORAGE_KEY, '30');
    expect(resolveIdleTimeoutMs()).toBe(30 * 60_000);
    localStorage.setItem(IDLE_TIMEOUT_STORAGE_KEY, 'nope');
    expect(resolveIdleTimeoutMs()).toBe(15 * 60_000);
    expect(resolveIdleTimeoutMs(4_000)).toBe(4_000);
  });
});

describe('access token rotation countdown', () => {
  it('shows the remaining access-token time and keeps the operator signed in after exp passes', async () => {
    vi.useFakeTimers();
    const exp = Math.ceil(Date.now() / 1000) + 120;
    const token = jwtWithExp(exp);
    tokenStore.set(token, 'refresh-a');
    defaultRoutes(adminMe);
    render(
      <MemoryRouter initialEntries={['/overview']}>
        <I18nProvider>
          <SessionProvider>
            <Probe />
            <Routes>
              <Route element={<Layout />}>
                <Route path="/overview" element={<div>overview-page</div>} />
              </Route>
            </Routes>
          </SessionProvider>
        </I18nProvider>
      </MemoryRouter>,
    );
    await settle();
    const timer = screen.getByRole('timer', { name: 'Session expires in 2:00' });
    expect(timer).toHaveTextContent('2:00');

    await advance(119_000);
    expect(screen.getByRole('timer')).toHaveAccessibleName('Session expires in 0:01');
    // Reaching exp is a rotation point (the next 401 refreshes the token), not
    // a sign-out: the operator, refresh lineage, and absence of a notice stay.
    await advance(5_000);
    expect(screen.getByTestId('me')).toHaveTextContent('admin-1:ADMIN');
    expect(tokenStore.access).toBe(token);
    expect(tokenStore.refresh).toBe('refresh-a');
    expect(sessionStorage.getItem(SESSION_EXPIRED_KEY)).toBeNull();
    expect(screen.queryByRole('timer')).toBeNull();
    expect(JSON.parse(localStorage.getItem(SESSION_SYNC_STORAGE_KEY) ?? '{}')).not.toMatchObject({
      type: 'expired',
    });
  });

  it('ends the session cleanly when the API layer reports that refresh was rejected', async () => {
    vi.useFakeTimers();
    const token = jwtWithExp(Math.ceil(Date.now() / 1000) + 60);
    tokenStore.set(token, 'refresh-a');
    defaultRoutes(adminMe);
    renderApp();
    await settle();
    expect(screen.getByText('Root')).toBeInTheDocument();

    await advance(90_000);
    expect(screen.getByText('Root')).toBeInTheDocument();

    // api.ts clears the tokens, sets the notice flag, and dispatches this event
    // only after a terminal refresh refusal or server revocation.
    act(() => {
      tokenStore.clear();
      sessionStorage.setItem(SESSION_EXPIRED_KEY, '1');
      window.dispatchEvent(new CustomEvent('admin:session-expired'));
    });
    await settle();
    expect(screen.queryByText('Root')).toBeNull();
    expect(tokenStore.access).toBeNull();
    expect(tokenStore.refresh).toBeNull();
    vi.useRealTimers();
    expect(await screen.findByLabelText('Email or phone')).toBeInTheDocument();
    expect(screen.getByRole('status')).toHaveTextContent(
      'NexaChat could not verify your session. Sign in again to continue.',
    );
  });

  it('handles missing or malformed tokens without crashing and falls back to /me expiresAt', async () => {
    expect(decodeJwtExp('not-a-jwt')).toBeNull();
    expect(decodeJwtExp(null)).toBeNull();
    expect(decodeJwtExp('a.b.c')).toBeNull();
    expect(formatSessionRemaining(3_725_000)).toBe('1:02:05');
    expect(resolveSessionExpiresAt('opaque-token')).toBeNull();
    expect(resolveSessionExpiresAt('opaque-token', '2026-12-23T12:00:00Z')).toBe(
      Date.parse('2026-12-23T12:00:00Z'),
    );

    tokenStore.set('opaque-token', 'refresh-a');
    defaultRoutes(adminMe);
    renderProbe();
    await settle();
    expect(screen.getByTestId('me')).toHaveTextContent('admin-1:ADMIN');
    expect(screen.queryByRole('timer')).toBeNull();
  });

  it('uses /me expiresAt for an opaque access token and shows the countdown', async () => {
    vi.useFakeTimers();
    const expiresAt = new Date(Date.now() + 90_000).toISOString();
    tokenStore.set('opaque-token', 'refresh-a');
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ ...adminMe, expiresAt } as never);
      }
      return Promise.reject(new ApiException(503, 'OFFLINE', 'fixture'));
    });
    render(
      <MemoryRouter initialEntries={['/overview']}>
        <I18nProvider>
          <SessionProvider>
            <Probe />
            <Routes>
              <Route element={<Layout />}>
                <Route path="/overview" element={<div>overview-page</div>} />
              </Route>
            </Routes>
          </SessionProvider>
        </I18nProvider>
      </MemoryRouter>,
    );
    await settle();
    expect(screen.getByRole('timer', { name: /Session expires in 1:30/ })).toBeInTheDocument();
  });
});
