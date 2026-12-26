import assert from 'node:assert/strict';
import test from 'node:test';
import {
  SUPPORTED_LANGUAGES,
  loadSocialLocale,
  localeTag,
  normalizeLanguage,
  resetSocialLocaleCacheForTest,
  resolveCopy,
} from '../../site/social/i18n/registry.js';
import { formatRelativeTime } from '../../site/social/relative-time.js';

const placeholders = (value) =>
  [...String(value).matchAll(/\{[A-Za-z0-9_]+\}/g)].map((m) => m[0]).sort();

test('normalizeLanguage and localeTag support all 6 NexaChat languages', () => {
  assert.deepEqual([...SUPPORTED_LANGUAGES], ['vi', 'en', 'ja', 'ko', 'zh', 'es']);
  assert.equal(normalizeLanguage('vi-VN'), 'vi');
  assert.equal(normalizeLanguage('en_US'), 'en');
  assert.equal(normalizeLanguage('ja-JP'), 'ja');
  assert.equal(normalizeLanguage('ko-KR'), 'ko');
  assert.equal(normalizeLanguage('zh-CN'), 'zh');
  assert.equal(normalizeLanguage('zh-Hans'), 'zh');
  assert.equal(normalizeLanguage('es-ES'), 'es');
  assert.equal(normalizeLanguage('fr', 'en'), 'en');
  assert.equal(localeTag('vi'), 'vi-VN');
  assert.equal(localeTag('en'), 'en-US');
  assert.equal(localeTag('ja'), 'ja-JP');
  assert.equal(localeTag('ko'), 'ko-KR');
  assert.equal(localeTag('zh'), 'zh-CN');
  assert.equal(localeTag('es'), 'es-ES');
});

test('all lazy Social locale bundles load cleanly with identical namespaces, keys, and placeholders', async () => {
  resetSocialLocaleCacheForTest();
  const [ja, ko, zh, es] = await Promise.all([
    loadSocialLocale('ja'),
    loadSocialLocale('ko'),
    loadSocialLocale('zh'),
    loadSocialLocale('es'),
  ]);
  const baseNamespaces = Object.keys(ja).sort();
  assert.equal(baseNamespaces.length, 22);

  for (const [code, bundle] of [['ja', ja], ['ko', ko], ['zh', zh], ['es', es]]) {
    assert.deepEqual(Object.keys(bundle).sort(), baseNamespaces, `${code} namespaces`);
    for (const ns of baseNamespaces) {
      const baseKeys = Object.keys(ja[ns]).sort();
      const locKeys = Object.keys(bundle[ns]).sort();
      assert.deepEqual(locKeys, baseKeys, `${code}.${ns} keys`);
      for (const key of baseKeys) {
        const val = bundle[ns][key];
        assert.equal(typeof val, 'string', `${code}.${ns}.${key} must be string`);
        assert.ok(val.length > 0, `${code}.${ns}.${key} must be non-empty`);
        assert.deepEqual(
          placeholders(val),
          placeholders(ja[ns][key]),
          `${code}.${ns}.${key} placeholders`,
        );
      }
    }
  }

  const sample = { vi: { save: 'Lưu', extra: 'Thêm' }, en: { save: 'Save', extra: 'Extra' } };
  assert.equal(resolveCopy(sample, 'ja', 'appearance').save, ja.appearance.save);
  assert.equal(resolveCopy(sample, 'ko', 'appearance').save, ko.appearance.save);
  assert.equal(resolveCopy(sample, 'zh', 'appearance').save, zh.appearance.save);
  assert.equal(resolveCopy(sample, 'es', 'appearance').save, es.appearance.save);
  assert.equal(resolveCopy(sample, 'ja', 'appearance').extra, 'Extra');
});

test('formatRelativeTime localizes timestamps across all 6 languages', () => {
  const now = Date.UTC(2026, 11, 26, 12, 0, 0);
  const fiveMinAgo = new Date(now - 5 * 60_000).toISOString();
  assert.equal(formatRelativeTime(fiveMinAgo, 'vi', now), '5 phút trước');
  assert.equal(formatRelativeTime(fiveMinAgo, 'en', now), '5m ago');
  assert.equal(formatRelativeTime(fiveMinAgo, 'ja', now), '5分前');
  assert.equal(formatRelativeTime(fiveMinAgo, 'ko', now), '5분 전');
  assert.equal(formatRelativeTime(fiveMinAgo, 'zh', now), '5 分钟前');
  assert.equal(formatRelativeTime(fiveMinAgo, 'es', now), 'Hace 5 min');
});
