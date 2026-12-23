import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import AlertsPage from '../../src/pages/AlertsPage';
import FeedPage from '../../src/pages/FeedPage';
import UsersPage from '../../src/pages/UsersPage';
import AuditPage from '../../src/pages/AuditPage';
import LoginHistory from '../../src/components/LoginHistory';
import LoginPage from '../../src/pages/LoginPage';
import Layout from '../../src/components/Layout';
import { RouteErrorBoundary } from '../../src/components/ErrorBoundary';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import { tokenStore } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const MALFORMED_HINT = 'NexaChat returned an unexpected response. Refresh and try again.';
const meFor = (role: 'ADMIN' | 'MODERATOR' = 'ADMIN') => ({
  userId: `me-${role.toLowerCase()}`,
  role,
  displayName: 'Root',
});

function ThrowingPage(): never {
  throw new Error('sensitive-payload-must-not-leak');
}

beforeEach(() => {
  apiMock.mockReset();
  sessionStorage.clear();
  localStorage.clear();
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

describe('Admin page payload guards', () => {
  it.each([
    ['items: null', { items: null, page: 0, size: 25, total: 5 }],
    ['items: object', { items: { 0: { id: 'a1' } }, page: 0, size: 25, total: 1 }],
  ])('AlertsPage rejects a malformed list envelope without crashing (%s)', async (_label, payload) => {
    tokenStore.set('access-token', 'refresh-token');
    const me = meFor('ADMIN');
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      if (path.startsWith('/api/v1/admin/alerts?')) {
        return Promise.resolve(payload);
      }
      return Promise.reject(new Error(`unstubbed ${path}`));
    });
    render(
      <MemoryRouter>
        <I18nProvider>
          <SessionProvider>
            <AlertsPage />
          </SessionProvider>
        </I18nProvider>
      </MemoryRouter>,
    );
    expect(await screen.findByText(MALFORMED_HINT)).toBeInTheDocument();
    expect(screen.getByText('Something went wrong')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
  });

  it.each([
    ['not an array', 'nope'],
    ['a null row', [null]],
    [
      'a missing field row',
      [{ reference: 'r1', category: 'SCAM_PHISHING', createdAt: '2026-12-18T09:30:00Z' }],
    ],
    [
      'an invalid source type',
      [
        {
          reference: 'r1',
          category: 'SCAM_PHISHING',
          createdAt: '2026-12-18T09:30:00Z',
          sourceType: 'MESSAGE',
          sourceId: 'm1',
          userId: 'u1',
          userName: 'Mai',
          snippet: 'x',
        },
      ],
    ],
  ])('AlertsPage rejects malformed contentSignals (%s) without crashing', async (_label, contentSignals) => {
    tokenStore.set('access-token', 'refresh-token');
    const me = meFor('ADMIN');
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      if (path.startsWith('/api/v1/admin/alerts?')) {
        return Promise.resolve({
          items: [{ id: 'a1' }],
          page: 0,
          size: 25,
          total: 1,
          contentSignals,
        });
      }
      return Promise.reject(new Error(`unstubbed ${path}`));
    });
    render(
      <MemoryRouter>
        <I18nProvider>
          <SessionProvider>
            <AlertsPage />
          </SessionProvider>
        </I18nProvider>
      </MemoryRouter>,
    );
    expect(await screen.findByText(MALFORMED_HINT)).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Content safety signals' })).toBeNull();
  });

  it('AlertsPage rejects a malformed row or safetySignals field without crashing', async () => {
    const me = meFor('ADMIN');
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      if (path.startsWith('/api/v1/admin/alerts?')) {
        return Promise.resolve({ items: [{ id: 'a1' }, null], page: 0, size: 25, total: 2 });
      }
      return Promise.reject(new Error(`unstubbed ${path}`));
    });
    tokenStore.set('access-token', 'refresh-token');
    render(
      <MemoryRouter>
        <I18nProvider>
          <SessionProvider>
            <AlertsPage />
          </SessionProvider>
        </I18nProvider>
      </MemoryRouter>,
    );
    expect(await screen.findByText(MALFORMED_HINT)).toBeInTheDocument();
  });

  it('FeedPage shows a retryable error when the reports page has no array of rows', async () => {
    tokenStore.set('access-token', 'refresh-token');
    const me = meFor('MODERATOR');
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      if (path.startsWith('/api/v1/admin/feed/reports?')) {
        return Promise.resolve({ items: 'not-an-array', total: 1 });
      }
      return Promise.reject(new Error(`unstubbed ${path}`));
    });
    render(
      <MemoryRouter>
        <I18nProvider>
          <SessionProvider>
            <FeedPage />
          </SessionProvider>
        </I18nProvider>
      </MemoryRouter>,
    );
    expect(await screen.findByText(MALFORMED_HINT)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
  });

  it('UsersPage shows an error block for a malformed users page and stale deleted rows', async () => {
    tokenStore.set('access-token', 'refresh-token');
    const me = meFor('ADMIN');
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      if (path.startsWith('/api/v1/admin/users?')) return Promise.resolve({ items: { broken: true } });
      if (path.startsWith('/api/v1/admin/users/deleted?')) return Promise.resolve({ not: 'an array' });
      return Promise.reject(new Error(`unstubbed ${path}`));
    });
    render(
      <MemoryRouter>
        <I18nProvider>
          <SessionProvider>
            <UsersPage />
          </SessionProvider>
        </I18nProvider>
      </MemoryRouter>,
    );
    expect(await screen.findByText(MALFORMED_HINT)).toBeInTheDocument();
  });

  it('AuditPage rejects a malformed page envelope and renders an error block', async () => {
    apiMock.mockResolvedValue({ items: 'nope', total: 0 });
    render(
      <MemoryRouter>
        <I18nProvider>
          <AuditPage />
        </I18nProvider>
      </MemoryRouter>,
    );
    expect(await screen.findByText(MALFORMED_HINT)).toBeInTheDocument();
    expect(screen.getByText('Something went wrong')).toBeInTheDocument();
  });

  it('LoginHistory rejects a malformed results payload instead of mapping over it', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue({ items: 'nope', hasMore: false });
    render(
      <I18nProvider>
        <LoginHistory userId="u1" onOpen={() => {}} />
      </I18nProvider>,
    );
    await user.selectOptions(screen.getByLabelText('Choose a reason'), 'FRAUD');
    await user.click(screen.getByRole('button', { name: 'View history' }));
    expect(await screen.findByText(MALFORMED_HINT)).toBeInTheDocument();
  });
});

describe('Admin render error boundary', () => {
  it('catches a crashing route, hides raw error internals, and recovers on navigation', async () => {
    const user = userEvent.setup();
    const consoleError = vi.spyOn(console, 'error').mockImplementation(() => {});
    tokenStore.set('access-token', 'refresh-token');
    const me = meFor('ADMIN');
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      return Promise.reject(new Error(`unstubbed ${path}`));
    });
    render(
      <MemoryRouter initialEntries={['/users']}>
        <I18nProvider>
          <SessionProvider>
            <Routes>
              <Route element={<Layout />}>
                <Route path="/overview" element={<div>overview-page</div>} />
                <Route path="/users" element={<ThrowingPage />} />
              </Route>
            </Routes>
          </SessionProvider>
        </I18nProvider>
      </MemoryRouter>,
    );
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Something went wrong');
    expect(alert).toHaveTextContent('This screen could not be displayed');
    expect(alert).not.toHaveTextContent('sensitive-payload-must-not-leak');
    // The shell (sidebar) remains usable while the page is broken.
    expect(screen.getByRole('link', { name: 'Overview' })).toBeInTheDocument();
    await user.click(screen.getByRole('link', { name: 'Overview' }));
    expect(await screen.findByText('overview-page')).toBeInTheDocument();
    expect(screen.queryByText('Something went wrong')).toBeNull();
    consoleError.mockRestore();
  });

  it('retries a failing subtree and resets when the route changes', async () => {
    const user = userEvent.setup();
    const consoleError = vi.spyOn(console, 'error').mockImplementation(() => {});
    let shouldThrow = true;
    function Flaky() {
      if (shouldThrow) throw new Error('temporary render failure');
      return <div>flaky-ok</div>;
    }
    render(
      <MemoryRouter initialEntries={['/broken']}>
        <I18nProvider>
          <button type="button" onClick={() => { shouldThrow = false; }}>
            prepare-next
          </button>
          <RouteErrorBoundary>
            <Routes>
              <Route path="/broken" element={<Flaky />} />
              <Route path="/ok" element={<div>ok-page</div>} />
            </Routes>
          </RouteErrorBoundary>
        </I18nProvider>
      </MemoryRouter>,
    );
    expect(await screen.findByRole('alert')).toHaveTextContent('This screen could not be displayed');
    // Retry while the render still fails keeps the fallback (no white screen).
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Something went wrong');
    // Next retry succeeds once the subtree stops throwing.
    await user.click(screen.getByRole('button', { name: 'prepare-next' }));
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('flaky-ok')).toBeInTheDocument();
    expect(screen.queryByText('Something went wrong')).toBeNull();
    consoleError.mockRestore();
  });
});

describe('Admin sign-out revocation', () => {
  const renderSignOutFlow = (role: 'ADMIN' | 'MODERATOR' = 'ADMIN') => {
    tokenStore.set('access-token', 'refresh-token');
    const me = meFor(role);
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      return Promise.reject(new Error(`unstubbed ${path}`));
    });
    return render(
      <MemoryRouter initialEntries={['/overview']}>
        <I18nProvider>
          <SessionProvider>
            <Routes>
              <Route element={<Layout />}>
                <Route path="/overview" element={<div>overview-page</div>} />
              </Route>
              <Route path="/login" element={<LoginPage />} />
            </Routes>
          </SessionProvider>
        </I18nProvider>
      </MemoryRouter>,
    );
  };

  it('awaits revocation, navigates after it settles, and warns on the sign-in screen when unconfirmed', async () => {
    const user = userEvent.setup();
    let resolveLogout!: (response: Response) => void;
    const fetchMock = vi.fn().mockImplementation(
      () => new Promise<Response>((resolve) => { resolveLogout = resolve; }),
    );
    vi.stubGlobal('fetch', fetchMock);
    renderSignOutFlow();
    expect(await screen.findByText('overview-page')).toBeInTheDocument();

    const logout = screen.getByRole('button', { name: 'Sign out' });
    await user.click(logout);
    expect(fetchMock).toHaveBeenCalledWith('/api/v1/auth/logout', expect.objectContaining({ method: 'POST' }));
    // Still on the shell while revocation is in flight; local session is gone
    // so protected outlet content is already hidden.
    expect(screen.getByRole('link', { name: 'Overview' })).toBeInTheDocument();
    expect(screen.queryByText('overview-page')).toBeNull();
    const pending = screen.getByRole('button', { name: 'Signing out…' });
    expect(pending).toBeDisabled();
    expect(tokenStore.access).toBeNull();
    expect(tokenStore.refresh).toBeNull();

    resolveLogout(new Response(null, { status: 503 }));
    const warning = await screen.findByText(/could not confirm that the server revoked this session/);
    expect(warning).toHaveAttribute('role', 'alert');
    expect(screen.getByRole('heading', { name: 'Welcome back' })).toBeInTheDocument();
    expect(sessionStorage.getItem('admin.accessToken')).toBeNull();
  });

  it('does not show a revocation warning when the server confirms sign-out', async () => {
    const user = userEvent.setup();
    const fetchMock = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetchMock);
    renderSignOutFlow();
    expect(await screen.findByText('overview-page')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Sign out' }));
    expect(await screen.findByRole('heading', { name: 'Welcome back' })).toBeInTheDocument();
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    expect(screen.queryByText(/could not confirm that the server revoked this session/)).toBeNull();
  });

  it('treats a network failure during logout as an unconfirmed revocation', async () => {
    const user = userEvent.setup();
    const fetchMock = vi.fn().mockRejectedValue(new TypeError('offline'));
    vi.stubGlobal('fetch', fetchMock);
    renderSignOutFlow();
    expect(await screen.findByText('overview-page')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Sign out' }));
    expect(await screen.findByText(/could not confirm that the server revoked this session/)).toBeInTheDocument();
  });
});
