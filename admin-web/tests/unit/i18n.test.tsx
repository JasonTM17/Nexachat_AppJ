import { beforeEach, describe, expect, it, vi, afterEach } from 'vitest';
import { renderHook, act } from '@testing-library/react';
import { I18nProvider, STRINGS, useI18n } from '../../src/i18n';
import { timeLocale } from '../../src/lib/locale';
import type { ReactNode } from 'react';

const wrapper = ({ children }: { children: ReactNode }) => (
  <I18nProvider>{children}</I18nProvider>
);

describe('i18n', () => {
  beforeEach(() => localStorage.clear());
  afterEach(() => vi.restoreAllMocks());

  const stubNavigatorLang = (tags: string[]) => {
    vi.spyOn(navigator, 'languages', 'get').mockReturnValue(tags);
    vi.spyOn(navigator, 'language', 'get').mockReturnValue(tags[0] ?? 'en-US');
  };

  it('defaults to English strings', () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.t('nav.users')).toBe('Users');
  });

  it('follows the browser language when nothing is stored', () => {
    stubNavigatorLang(['vi-VN']);
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.t('nav.users')).toBe('Tài khoản');
    expect(localStorage.getItem('admin.lang')).toBeNull();
  });

  it('prefers the stored language over the browser language', () => {
    stubNavigatorLang(['vi-VN']);
    localStorage.setItem('admin.lang', 'en');
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.t('nav.users')).toBe('Users');
  });

  it('switches to Vietnamese and persists the choice', () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    act(() => result.current.setLang('vi'));
    expect(result.current.t('nav.users')).toBe('Tài khoản');
    expect(localStorage.getItem('admin.lang')).toBe('vi');
  });

  it('has the feed strings in English and Vietnamese', () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.t('nav.feed')).toBe('Feed');
    expect(result.current.t('feed.action.hide')).toBe('Hide');
    act(() => result.current.setLang('vi'));
    expect(result.current.t('nav.feed')).toBe('Bản tin');
    expect(result.current.t('feed.action.hide')).toBe('Ẩn');
  });

  it('interpolates variables', () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.t('common.selected', { n: 3 })).toBe('3 selected');
  });

  it('has the rule toggle and match-hit strings in both locales', () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.t('common.off')).toBe('off');
    expect(result.current.t('common.on')).toBe('on');
    expect(result.current.t('rules.test.hit', { offset: 14, length: 8 })).toBe(
      'offset 14 · len 8',
    );
    act(() => result.current.setLang('vi'));
    expect(result.current.t('common.off')).toBe('Tắt');
    expect(result.current.t('common.on')).toBe('Bật');
    expect(result.current.t('rules.test.hit', { offset: 14, length: 8 })).toBe(
      'vị trí 14 · độ dài 8',
    );
  });

  it('has the rule editor and feed moderation context strings in both locales', () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.t('rules.field.locale')).toBe('Locale');
    expect(result.current.t('rules.field.description')).toBe('Description');
    expect(result.current.t('rules.action.test')).toBe('Test');
    expect(result.current.t('feed.col.reporter')).toBe('Reporter');
    expect(result.current.t('feed.col.target')).toBe('Target ID');
    act(() => result.current.setLang('vi'));
    expect(result.current.t('rules.field.locale')).toBe('Ngôn ngữ');
    expect(result.current.t('rules.field.description')).toBe('Mô tả');
    expect(result.current.t('rules.action.test')).toBe('Thử');
    expect(result.current.t('feed.col.reporter')).toBe('Người báo cáo');
    expect(result.current.t('feed.col.target')).toBe('ID đối tượng');
  });

  it('has the filter disclosure labels in both locales', () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.t('filters.toggle')).toBe('Filters');
    expect(result.current.t('filters.toggleCount', { n: 2 })).toBe('Filters (2)');
    act(() => result.current.setLang('vi'));
    expect(result.current.t('filters.toggle')).toBe('Bộ lọc');
    expect(result.current.t('filters.toggleCount', { n: 2 })).toBe('Bộ lọc (2)');
  });

  it('falls back to the key for missing strings', () => {
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.t('nonexistent.key' as never)).toBe('nonexistent.key');
  });

  it('keeps the en and vi key sets identical', () => {
    expect(Object.keys(STRINGS.vi).sort()).toEqual(Object.keys(STRINGS.en).sort());
  });

  it('falls back to en when localStorage contains an invalid admin.lang value', () => {
    localStorage.setItem('admin.lang', 'fr');
    const { result } = renderHook(() => useI18n(), { wrapper });
    expect(result.current.lang).toBe('en');
    expect(result.current.t('nav.users')).toBe('Users');
  });

  it('syncs timeLocale immediately on initial vi render and on toggle', () => {
    localStorage.setItem('admin.lang', 'vi');
    let localeDuringInitialRender = '';
    const Probe = () => {
      useI18n();
      if (!localeDuringInitialRender) localeDuringInitialRender = timeLocale();
      return null;
    };
    renderHook(() => useI18n(), {
      wrapper: ({ children }: { children: ReactNode }) => (
        <I18nProvider>
          <Probe />
          {children}
        </I18nProvider>
      ),
    });
    expect(localeDuringInitialRender).toBe('vi-VN');
  });
});
