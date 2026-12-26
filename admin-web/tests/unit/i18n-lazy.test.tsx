import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, renderHook, screen, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';

const loader = vi.hoisted(() => ({
  loaded: null as Record<string, string> | null,
  load: vi.fn(),
}));

vi.mock('../../src/locales/loader', () => ({
  getLoadedDictionary: () => loader.loaded,
  loadLocaleDictionary: () => loader.load(),
  getLoadedViDictionary: () => loader.loaded,
  loadViDictionary: () => loader.load(),
  resetLocaleDictionaryCacheForTest: () => {
    loader.loaded = null;
  },
  resetViDictionaryCacheForTest: () => {
    loader.loaded = null;
  },
}));

import { I18nProvider, useI18n } from '../../src/i18n';
import { setTimeLang, timeLocale } from '../../src/lib/locale';

const wrapper = ({ children }: { children: ReactNode }) => (
  <I18nProvider>{children}</I18nProvider>
);

const VI_PARTIAL = {
  'nav.users': 'Tài khoản',
  'common.loading': 'Đang tải…',
} as unknown as Record<string, string>;

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

describe('i18n lazy Vietnamese dictionary', () => {
  beforeEach(() => {
    localStorage.clear();
    loader.loaded = null;
    loader.load.mockReset();
    document.documentElement.lang = 'en';
    setTimeLang('en');
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('does not call the Vietnamese loader for the default English locale', () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.lang).toBe('en');
    expect(result.current.t('nav.users')).toBe('Users');
    expect(loader.load).not.toHaveBeenCalled();
  });

  it('keeps English until the Vietnamese chunk resolves, then switches and persists', async () => {
    const pending = deferred<Record<string, string>>();
    loader.load.mockReturnValue(pending.promise);
    const { result } = renderHook(() => useI18n(), { wrapper });

    act(() => result.current.setLang('vi'));
    expect(loader.load).toHaveBeenCalledTimes(1);
    expect(result.current.lang).toBe('en');
    expect(result.current.pendingLang).toBe('vi');
    expect(result.current.errorLang).toBeNull();
    expect(result.current.t('nav.users')).toBe('Users');
    expect(localStorage.getItem('admin.lang')).toBeNull();
    expect(document.documentElement.lang).toBe('en');

    await act(async () => {
      pending.resolve(VI_PARTIAL);
    });
    await waitFor(() => expect(result.current.lang).toBe('vi'));
    expect(result.current.t('nav.users')).toBe('Tài khoản');
    expect(result.current.pendingLang).toBeNull();
    expect(result.current.errorLang).toBeNull();
    expect(localStorage.getItem('admin.lang')).toBe('vi');
    expect(document.documentElement.lang).toBe('vi');
    expect(timeLocale()).toBe('vi-VN');
  });

  it('keeps English, does not persist, and reports an error when the chunk fails, then retries', async () => {
    loader.load
      .mockRejectedValueOnce(new Error('chunk fetch failed'))
      .mockResolvedValueOnce(VI_PARTIAL);
    const { result } = renderHook(() => useI18n(), { wrapper });

    act(() => result.current.setLang('vi'));
    await waitFor(() => expect(result.current.errorLang).toBe('vi'));
    expect(result.current.lang).toBe('en');
    expect(result.current.pendingLang).toBeNull();
    expect(result.current.t('nav.users')).toBe('Users');
    expect(localStorage.getItem('admin.lang')).toBeNull();
    expect(document.documentElement.lang).toBe('en');
    expect(timeLocale()).toBe('en-US');

    act(() => result.current.setLang('vi'));
    await waitFor(() => expect(result.current.lang).toBe('vi'));
    expect(loader.load).toHaveBeenCalledTimes(2);
    expect(result.current.errorLang).toBeNull();
    expect(result.current.pendingLang).toBeNull();
    expect(result.current.t('nav.users')).toBe('Tài khoản');
    expect(localStorage.getItem('admin.lang')).toBe('vi');
  });

  it('ignores a late Vietnamese load after the user switched back to English', async () => {
    const pending = deferred<Record<string, string>>();
    loader.load.mockReturnValue(pending.promise);
    const { result } = renderHook(() => useI18n(), { wrapper });

    act(() => result.current.setLang('vi'));
    act(() => result.current.setLang('en'));
    expect(result.current.lang).toBe('en');
    expect(result.current.pendingLang).toBeNull();
    expect(localStorage.getItem('admin.lang')).toBe('en');

    await act(async () => {
      pending.resolve(VI_PARTIAL);
    });
    expect(result.current.lang).toBe('en');
    expect(result.current.t('nav.users')).toBe('Users');
    expect(result.current.pendingLang).toBeNull();
    expect(result.current.errorLang).toBeNull();
    expect(localStorage.getItem('admin.lang')).toBe('en');
    expect(document.documentElement.lang).toBe('en');
  });

  it('falls back to English content when a stored Vietnamese preference fails to load', async () => {
    localStorage.setItem('admin.lang', 'vi');
    loader.load.mockRejectedValueOnce(new Error('chunk fetch failed'));
    const { result } = renderHook(() => useI18n(), { wrapper });

    await waitFor(() => {
      const current = result.current as ReturnType<typeof useI18n> | null;
      expect(current?.lang ?? null).toBe('en');
    });
    expect(result.current.lang).toBe('en');
    expect(result.current.errorLang).toBe('vi');
    expect(result.current.pendingLang).toBeNull();
    expect(result.current.t('nav.users')).toBe('Users');
    expect(document.documentElement.lang).toBe('en');
    expect(timeLocale()).toBe('en-US');
    // The stored preference is preserved so the next visit retries Vietnamese.
    expect(localStorage.getItem('admin.lang')).toBe('vi');
  });

  it('falls back to English and does not persist when browser-detected Vietnamese fails', async () => {
    vi.spyOn(navigator, 'languages', 'get').mockReturnValue(['vi-VN']);
    vi.spyOn(navigator, 'language', 'get').mockReturnValue('vi-VN');
    loader.load.mockRejectedValueOnce(new Error('chunk fetch failed'));
    render(
      <I18nProvider>
        <p>english-fallback-content</p>
      </I18nProvider>,
    );

    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(await screen.findByText('english-fallback-content')).toBeInTheDocument();
    expect(document.documentElement.lang).toBe('en');
    expect(localStorage.getItem('admin.lang')).toBeNull();
  });
});
