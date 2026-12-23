import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import App from '../../src/App';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider, useSession } from '../../src/auth';
import {
  ApiException,
  SESSION_EXPIRED_KEY,
  tokenStore,
} from '../../src/api';
import {
  SESSION_SYNC_CHANNEL,
  SESSION_SYNC_STORAGE_KEY,
} from '../../src/lib/sessionSync';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn(), revokeSession: vi.fn() };
});

import { api, revokeSession } from '../../src/api';

const me = { userId: 'admin-me', role: 'ADMIN', displayName: 'Root' };
const apiMock = vi.mocked(api);

const renderApp = () =>
  render(
    <MemoryRouter initialEntries={['/overview']}>
      <I18nProvider>
        <SessionProvider>
          <App />
        </SessionProvider>
      </I18nProvider>
    </MemoryRouter>,
  );

const remoteSignal = (type: 'signout' | 'expired', id: string) =>
  JSON.stringify({ source: 'other-tab', id, type, at: Date.now() });

const dispatchStorageSignal = (type: 'signout' | 'expired', id: string) => {
  window.dispatchEvent(
    new StorageEvent('storage', {
      key: SESSION_SYNC_STORAGE_KEY,
      newValue: remoteSignal(type, id),
    }),
  );
};

const setVisibility = (state: 'visible' | 'hidden') => {
  Object.defineProperty(document, 'visibilityState', {
    configurable: true,
    get: () => state,
  });
};

beforeEach(() => {
  apiMock.mockReset();
  apiMock.mockImplementation((path: string) => {
    if (path === '/api/v1/admin/me') return Promise.resolve(me);
    return Promise.reject(new ApiException(503, 'OFFLINE', 'fixture'));
  });
  vi.mocked(revokeSession).mockReset();
  vi.mocked(revokeSession).mockResolvedValue(true);
  localStorage.clear();
  sessionStorage.clear();
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.useRealTimers();
  delete (document as unknown as Record<string, unknown>).visibilityState;
});

describe('cross-tab admin session lifecycle', () => {
  it('clears state and revokes its own refresh token when another tab signs out', async () => {
    tokenStore.set('access-a', 'refresh-a');
    renderApp();
    expect(await screen.findByText('Root')).toBeInTheDocument();

    act(() => {
      dispatchStorageSignal('signout', 'evt-signout');
      // Duplicate delivery (BroadcastChannel + storage) must act only once.
      dispatchStorageSignal('signout', 'evt-signout');
    });

    expect(tokenStore.access).toBeNull();
    expect(tokenStore.refresh).toBeNull();
    expect(revokeSession).toHaveBeenCalledTimes(1);
    expect(revokeSession).toHaveBeenCalledWith('refresh-a', 'access-a');
    expect(await screen.findByLabelText('Email or phone')).toBeInTheDocument();
    expect(screen.queryByText('Root')).toBeNull();
    expect(sessionStorage.getItem(SESSION_EXPIRED_KEY)).toBeNull();
  });

  it('suppresses the false revocation warning when another tab signs out intentionally even if this tab revoke fails', async () => {
    tokenStore.set('access-a', 'refresh-a');
    vi.mocked(revokeSession).mockResolvedValue(false);
    renderApp();
    expect(await screen.findByText('Root')).toBeInTheDocument();

    act(() => {
      dispatchStorageSignal('signout', 'evt-signout-revoke-failed');
    });

    expect(await screen.findByLabelText('Email or phone')).toBeInTheDocument();
    expect(revokeSession).toHaveBeenCalledWith('refresh-a', 'access-a');
    // Intentional duplicate-tab logout must not scare the operator with an
    // unconfirmed-revocation warning.
    expect(screen.queryByText(/could not confirm that the server revoked this session/i)).toBeNull();
    expect(sessionStorage.getItem(SESSION_EXPIRED_KEY)).toBeNull();
  });

  it('drops a remote sign-out revocation warning once a newer sign-in owns the tab', async () => {
    tokenStore.set('access-a', 'refresh-a');
    let settleRevoke: ((value: boolean) => void) | null = null;
    vi.mocked(revokeSession).mockImplementation(() => new Promise<boolean>((resolve) => {
      settleRevoke = resolve;
    }));
    renderApp();
    expect(await screen.findByText('Root')).toBeInTheDocument();

    act(() => {
      dispatchStorageSignal('signout', 'evt-signout-superseded');
    });
    expect(await screen.findByLabelText('Email or phone')).toBeInTheDocument();
    await waitFor(() => expect(settleRevoke).not.toBeNull());

    // The operator signs in again before the old tab's revoke resolves.
    act(() => {
      tokenStore.set('access-b', 'refresh-b');
      settleRevoke?.(false);
    });
    await waitFor(() => expect(revokeSession).toHaveBeenCalledTimes(1));
    expect(screen.queryByText(/could not confirm that the server revoked this session/i)).toBeNull();
  });

  it('still revokes its own refresh token when a bare sign-out marker arrives first', async () => {
    tokenStore.set('access-a', 'refresh-a');
    renderApp();
    expect(await screen.findByText('Root')).toBeInTheDocument();

    // A storage-only sign-out marker must never clear this tab's tokens ahead
    // of the sessionSync handler, which needs them to revoke this lineage.
    act(() => {
      window.dispatchEvent(new StorageEvent('storage', {
        key: 'admin.signOutAt',
        newValue: String(Date.now()),
      }));
    });
    act(() => {
      dispatchStorageSignal('signout', 'evt-signout-after-marker');
    });

    expect(revokeSession).toHaveBeenCalledTimes(1);
    expect(revokeSession).toHaveBeenCalledWith('refresh-a', 'access-a');
    expect(tokenStore.access).toBeNull();
  });

  it('shows the expired notice when boot /admin/me rejects with 403', async () => {
    tokenStore.set('access-a', 'refresh-a');
    apiMock.mockImplementationOnce(() =>
      Promise.reject(new ApiException(403, 'FORBIDDEN', 'role removed')),
    );
    renderApp();

    expect(await screen.findByLabelText('Email or phone')).toBeInTheDocument();
    expect(await screen.findByRole('status')).toHaveTextContent(
      'NexaChat could not verify your session. Sign in again to continue.',
    );
    expect(tokenStore.access).toBeNull();
  });

  it('clears state and shows the expired notice on the login screen for a remote expiry', async () => {
    tokenStore.set('access-a', 'refresh-a');
    renderApp();
    expect(await screen.findByText('Root')).toBeInTheDocument();

    act(() => {
      dispatchStorageSignal('expired', 'evt-expired');
    });

    expect(tokenStore.access).toBeNull();
    expect(tokenStore.refresh).toBeNull();
    expect(revokeSession).not.toHaveBeenCalled();
    expect(await screen.findByLabelText('Email or phone')).toBeInTheDocument();
    expect(await screen.findByRole('status')).toHaveTextContent(
      'NexaChat could not verify your session. Sign in again to continue.',
    );
    expect(screen.queryByText('Root')).toBeNull();
  });

  it('ignores signals older than the session and catches missed ones on visibility', async () => {
    localStorage.setItem(SESSION_SYNC_STORAGE_KEY, remoteSignal('signout', 'stale-event'));
    tokenStore.set('access-a', 'refresh-a');
    setVisibility('visible');
    renderApp();
    expect(await screen.findByText('Root')).toBeInTheDocument();

    act(() => {
      document.dispatchEvent(new Event('visibilitychange'));
    });
    expect(tokenStore.access).toBe('access-a');
    expect(screen.getByText('Root')).toBeInTheDocument();

    // A sign-out missed while this tab was suspended is picked up on return.
    localStorage.setItem(SESSION_SYNC_STORAGE_KEY, remoteSignal('signout', 'missed-event'));
    act(() => {
      setVisibility('hidden');
      document.dispatchEvent(new Event('visibilitychange'));
    });
    expect(tokenStore.access).toBe('access-a');
    act(() => {
      setVisibility('visible');
      document.dispatchEvent(new Event('visibilitychange'));
    });
    expect(tokenStore.access).toBeNull();
    expect(await screen.findByLabelText('Email or phone')).toBeInTheDocument();
  });

  it('broadcasts sign-out without writing tokens to localStorage', async () => {
    const posted: unknown[] = [];
    const channels: string[] = [];
    class FakeChannel {
      onmessage: ((event: MessageEvent) => void) | null = null;
      constructor(public name: string) {
        channels.push(name);
      }
      postMessage(data: unknown) {
        posted.push(data);
      }
      close() {}
    }
    vi.stubGlobal('BroadcastChannel', FakeChannel);
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(null, { status: 204 })));

    let runSignOut: (() => Promise<void>) | null = null;
    function Probe() {
      const { signOut } = useSession();
      runSignOut = signOut;
      return null;
    }
    render(
      <SessionProvider>
        <Probe />
      </SessionProvider>,
    );
    tokenStore.set('secret-access', 'secret-refresh');
    await act(async () => {
      if (runSignOut) await runSignOut();
    });

    expect(tokenStore.access).toBeNull();
    expect(posted).toHaveLength(1);
    expect(posted[0]).toMatchObject({ type: 'signout' });
    expect(channels).toContain(SESSION_SYNC_CHANNEL);

    const raw = localStorage.getItem(SESSION_SYNC_STORAGE_KEY) ?? '';
    expect(JSON.parse(raw)).toMatchObject({ type: 'signout' });
    expect(raw).not.toContain('secret-access');
    expect(raw).not.toContain('secret-refresh');
  });
});
