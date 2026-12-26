import { beforeEach, describe, expect, it, vi, afterEach } from 'vitest';
import { act, render, renderHook, screen, waitFor } from '@testing-library/react';
import { I18nProvider, useI18n } from '../../src/i18n';
import {
  getLoadedViDictionary,
  loadViDictionary,
  resetViDictionaryCacheForTest,
} from '../../src/locales/loader';
import { en as EN_STRINGS } from '../../src/locales/en';
import VI_STRINGS from '../../src/locales/vi';
import JA_STRINGS from '../../src/locales/ja';
import KO_STRINGS from '../../src/locales/ko';
import ZH_STRINGS from '../../src/locales/zh';
import ES_STRINGS from '../../src/locales/es';
import { timeLocale } from '../../src/lib/locale';
import type { ReactNode } from 'react';

const wrapper = ({ children }: { children: ReactNode }) => (
  <I18nProvider>{children}</I18nProvider>
);

type I18nResult = { current: ReturnType<typeof useI18n> };

async function waitForLang(result: I18nResult, lang: 'en' | 'vi') {
  await waitFor(() => {
    const current = result.current as ReturnType<typeof useI18n> | null;
    expect(current?.lang ?? null).toBe(lang);
  });
}

async function switchLang(result: I18nResult, lang: 'en' | 'vi') {
  act(() => result.current.setLang(lang));
  await waitForLang(result, lang);
}

describe('i18n', () => {
  beforeEach(() => {
    localStorage.clear();
    resetViDictionaryCacheForTest();
    document.documentElement.lang = 'en';
  });
  afterEach(() => vi.restoreAllMocks());

  const stubNavigatorLang = (tags: string[]) => {
    vi.spyOn(navigator, 'languages', 'get').mockReturnValue(tags);
    vi.spyOn(navigator, 'language', 'get').mockReturnValue(tags[0] ?? 'en-US');
  };

  it('defaults to English strings without loading the Vietnamese chunk', () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.t('nav.users')).toBe('Users');
    expect(result.current.pendingLang).toBeNull();
    expect(result.current.errorLang).toBeNull();
    expect(getLoadedViDictionary()).toBeNull();
  });

  it('follows the browser language when nothing is stored', async () => {
    stubNavigatorLang(['vi-VN']);
    const { result } = renderHook(() => useI18n(), { wrapper });
    await waitForLang(result, 'vi');
    expect(result.current.t('nav.users')).toBe('Tài khoản');
    expect(localStorage.getItem('admin.lang')).toBeNull();
    expect(document.documentElement.lang).toBe('vi');
  });

  it('prefers the stored language over the browser language', () => {
    stubNavigatorLang(['vi-VN']);
    localStorage.setItem('admin.lang', 'en');
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.lang).toBe('en');
    expect(result.current.t('nav.users')).toBe('Users');
    expect(getLoadedViDictionary()).toBeNull();
  });

  it('loads a stored Vietnamese preference before rendering content', async () => {
    stubNavigatorLang(['en-US']);
    localStorage.setItem('admin.lang', 'vi');
    render(
      <I18nProvider>
        <p>stored-vi-content</p>
      </I18nProvider>,
    );
    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(screen.queryByText('stored-vi-content')).toBeNull();
    expect(await screen.findByText('stored-vi-content')).toBeInTheDocument();
    expect(document.documentElement.lang).toBe('vi');
    expect(localStorage.getItem('admin.lang')).toBe('vi');
  });

  it('keeps English rendered while Vietnamese loads, then switches and persists', async () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(getLoadedViDictionary()).toBeNull();
    act(() => result.current.setLang('vi'));
    expect(result.current.lang).toBe('en');
    expect(result.current.pendingLang).toBe('vi');
    expect(result.current.t('nav.users')).toBe('Users');
    expect(localStorage.getItem('admin.lang')).toBeNull();

    await waitFor(() => expect(result.current.lang).toBe('vi'));
    expect(result.current.t('nav.users')).toBe('Tài khoản');
    expect(result.current.pendingLang).toBeNull();
    expect(result.current.errorLang).toBeNull();
    expect(localStorage.getItem('admin.lang')).toBe('vi');
    expect(document.documentElement.lang).toBe('vi');
    expect(timeLocale()).toBe('vi-VN');
    expect(getLoadedViDictionary()).not.toBeNull();
  });

  it('switches back to inline English immediately without a chunk load', async () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    await switchLang(result, 'vi');
    expect(result.current.t('nav.users')).toBe('Tài khoản');

    act(() => result.current.setLang('en'));
    expect(result.current.lang).toBe('en');
    expect(result.current.t('nav.users')).toBe('Users');
    expect(result.current.pendingLang).toBeNull();
    expect(localStorage.getItem('admin.lang')).toBe('en');
    expect(document.documentElement.lang).toBe('en');
    expect(timeLocale()).toBe('en-US');
  });

  it('shares one in-flight import and caches the loaded Vietnamese dictionary', async () => {
    const first = loadViDictionary();
    const second = loadViDictionary();
    expect(second).toBe(first);
    await expect(first).resolves.toBe(VI_STRINGS);
    expect(getLoadedViDictionary()).toBe(VI_STRINGS);
    await expect(loadViDictionary()).resolves.toBe(VI_STRINGS);
  });

  it('reuses the loaded Vietnamese dictionary on later switches', async () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    await switchLang(result, 'vi');
    act(() => result.current.setLang('en'));
    const loaded = getLoadedViDictionary();
    expect(loaded).not.toBeNull();

    act(() => result.current.setLang('vi'));
    expect(result.current.lang).toBe('vi');
    expect(result.current.t('nav.users')).toBe('Tài khoản');
    expect(localStorage.getItem('admin.lang')).toBe('vi');
    expect(getLoadedViDictionary()).toBe(loaded);
  });

  it('has the feed strings in English and Vietnamese', async () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.t('nav.feed')).toBe('Feed');
    expect(result.current.t('feed.action.hide')).toBe('Hide');
    await switchLang(result, 'vi');
    expect(result.current.t('nav.feed')).toBe('Bản tin');
    expect(result.current.t('feed.action.hide')).toBe('Ẩn');
  });

  it('interpolates variables', () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.t('common.selected', { n: 3 })).toBe('3 selected');
  });

  it('has the rule toggle and match-hit strings in both locales', async () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.t('common.off')).toBe('off');
    expect(result.current.t('common.on')).toBe('on');
    expect(result.current.t('rules.test.hit', { offset: 14, length: 8 })).toBe(
      'offset 14 · len 8',
    );
    await switchLang(result, 'vi');
    expect(result.current.t('common.off')).toBe('Tắt');
    expect(result.current.t('common.on')).toBe('Bật');
    expect(result.current.t('rules.test.hit', { offset: 14, length: 8 })).toBe(
      'vị trí 14 · độ dài 8',
    );
  });

  it('has the rule editor and feed moderation context strings in both locales', async () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.t('rules.field.locale')).toBe('Locale');
    expect(result.current.t('rules.field.description')).toBe('Description');
    expect(result.current.t('rules.action.test')).toBe('Test');
    expect(result.current.t('feed.col.reporter')).toBe('Reporter');
    expect(result.current.t('feed.col.target')).toBe('Target ID');
    await switchLang(result, 'vi');
    expect(result.current.t('rules.field.locale')).toBe('Ngôn ngữ');
    expect(result.current.t('rules.field.description')).toBe('Mô tả');
    expect(result.current.t('rules.action.test')).toBe('Thử');
    expect(result.current.t('feed.col.reporter')).toBe('Người báo cáo');
    expect(result.current.t('feed.col.target')).toBe('ID đối tượng');
  });

  it('has the filter disclosure labels in both locales', async () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.t('filters.toggle')).toBe('Filters');
    expect(result.current.t('filters.toggleCount', { n: 2 })).toBe('Filters (2)');
    await switchLang(result, 'vi');
    expect(result.current.t('filters.toggle')).toBe('Bộ lọc');
    expect(result.current.t('filters.toggleCount', { n: 2 })).toBe('Bộ lọc (2)');
  });

  it('falls back to the key for missing strings', () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.t('nonexistent.key' as never)).toBe('nonexistent.key');
  });

  it('keeps all 6 locale key sets identical with matching placeholders and non-empty values', () => {
    const enKeys = Object.keys(EN_STRINGS).sort();
    const placeholders = (text: string) =>
      [...text.matchAll(/\{[A-Za-z0-9_]+\}/g)].map((m) => m[0]).sort();
    for (const [code, dict] of [
      ['vi', VI_STRINGS],
      ['ja', JA_STRINGS],
      ['ko', KO_STRINGS],
      ['zh', ZH_STRINGS],
      ['es', ES_STRINGS],
    ] as const) {
      expect(Object.keys(dict).sort(), `${code} keys`).toEqual(enKeys);
      for (const key of enKeys as (keyof typeof EN_STRINGS)[]) {
        expect(dict[key].length, `${code}.${key} non-empty`).toBeGreaterThan(0);
        expect(placeholders(dict[key]), `${code}.${key} placeholders`).toEqual(
          placeholders(EN_STRINGS[key]),
        );
      }
      expect(dict['lang.loadFailed'], `${code}.lang.loadFailed`).toBeTruthy();
    }
  });

  it('falls back to en when localStorage contains an invalid admin.lang value', () => {
    localStorage.setItem('admin.lang', 'fr');
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.lang).toBe('en');
    expect(result.current.t('nav.users')).toBe('Users');
    expect(getLoadedViDictionary()).toBeNull();
  });

  it('syncs timeLocale immediately on initial vi render and on toggle', async () => {
    localStorage.setItem('admin.lang', 'vi');
    let localeDuringInitialRender = '';
    const Probe = () => {
      useI18n();
      if (!localeDuringInitialRender) localeDuringInitialRender = timeLocale();
      return null;
    };
    const { result } = renderHook(() => useI18n(), {
      wrapper: ({ children }: { children: ReactNode }) => (
        <I18nProvider>
          <Probe />
          {children}
        </I18nProvider>
      ),
    });
    await waitForLang(result, 'vi');
    expect(localeDuringInitialRender).toBe('vi-VN');
    act(() => result.current.setLang('en'));
    expect(result.current.lang).toBe('en');
    expect(timeLocale()).toBe('en-US');
  });
});
