import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, renderHook, screen, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { I18nProvider, useI18n } from '../../src/i18n';
import LoginPage from '../../src/pages/LoginPage';
import { SessionProvider } from '../../src/auth';
import { SESSION_EXPIRED_KEY, api, tokenStore } from '../../src/api';
import { THEME_KEY, initialTheme, persistTheme } from '../../src/lib/theme';
import { safeStorageRemove, safeStorageSet } from '../../src/lib/storage';

const KEYS = [
  THEME_KEY,
  'admin.lang',
  SESSION_EXPIRED_KEY,
  'admin.idleSignedOut',
  'admin.accessToken',
  'admin.refreshToken',
  'admin.sessionProof',
];

function blockStorage() {
  const deny = () => {
    throw new DOMException('Storage access denied', 'SecurityError');
  };
  vi.spyOn(Storage.prototype, 'getItem').mockImplementation(deny);
  vi.spyOn(Storage.prototype, 'setItem').mockImplementation(deny);
  vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(deny);
}

beforeEach(() => {
  localStorage.clear();
  sessionStorage.clear();
  tokenStore.clear();
  document.documentElement.lang = 'en';
});

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  // Clear both real storage and the in-memory fallback used while blocked.
  for (const key of KEYS) {
    safeStorageRemove('local', key);
    safeStorageRemove('session', key);
  }
  sessionStorage.clear();
  localStorage.clear();
  delete (window as unknown as Record<string, unknown>).matchMedia;
});

describe('storage-restricted browsers', () => {
  it('resolves and persists the theme when localStorage throws', () => {
    window.matchMedia = vi.fn().mockReturnValue({ matches: true });
    blockStorage();
    expect(initialTheme()).toBe('dark');
    expect(() => persistTheme('light')).not.toThrow();
    expect(initialTheme()).toBe('light');
    expect(() => persistTheme('dark')).not.toThrow();
  });

  it('boots i18n and switches language when localStorage throws', async () => {
    blockStorage();
    const wrapper = ({ children }: { children: ReactNode }) => (
      <I18nProvider>{children}</I18nProvider>
    );
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.t('nav.users')).toBe('Users');
    act(() => result.current.setLang('vi'));
    await waitFor(() => expect(result.current.lang).toBe('vi'));
    expect(result.current.t('nav.users')).toBe('Tài khoản');
  });

  it('keeps tokens in memory and authenticates requests when sessionStorage throws', async () => {
    blockStorage();
    expect(() => tokenStore.set('acc-1', 'ref-1')).not.toThrow();
    expect(tokenStore.access).toBe('acc-1');
    expect(tokenStore.refresh).toBe('ref-1');

    const fetchMock = vi.fn().mockResolvedValue(new Response(
      JSON.stringify({ ok: true }),
      { status: 200, headers: { 'Content-Type': 'application/json' } },
    ));
    vi.stubGlobal('fetch', fetchMock);
    await expect(api('/api/v1/admin/me')).resolves.toEqual({ ok: true });
    const headers = (fetchMock.mock.calls[0][1] as RequestInit).headers as Record<string, string>;
    expect(headers.Authorization).toBe('Bearer acc-1');

    expect(() => tokenStore.clear()).not.toThrow();
    expect(tokenStore.access).toBeNull();
    expect(tokenStore.refresh).toBeNull();
  });

  it('shows the session-expired login notice when sessionStorage throws', async () => {
    blockStorage();
    safeStorageSet('session', SESSION_EXPIRED_KEY, '1');
    render(
      <I18nProvider>
        <SessionProvider>
          <LoginPage />
        </SessionProvider>
      </I18nProvider>,
    );
    expect(await screen.findByRole('status')).toHaveTextContent(
      'NexaChat could not verify your session. Sign in again to continue.',
    );
  });
});
