import test from 'node:test';
import assert from 'node:assert/strict';
import fs, { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const {
  PREFERENCES_FILE,
  loadPreferences,
  normalizeLanguage,
  normalizeTheme,
  savePreferences,
} = require('../preferences.js');

test('preference normalizers accept only supported languages and themes', () => {
  assert.equal(normalizeLanguage('vi'), 'vi');
  assert.equal(normalizeLanguage('vi-VN'), 'vi');
  assert.equal(normalizeLanguage(' EN '), 'en');
  assert.equal(normalizeLanguage('en_US'), 'en');
  for (const bad of ['', 'fr', 'fr-FR', null, undefined, 42]) {
    assert.equal(normalizeLanguage(bad), null, String(bad));
  }
  assert.equal(normalizeTheme('dark'), 'dark');
  assert.equal(normalizeTheme(' LIGHT '), 'light');
  for (const bad of ['', 'blue', null, undefined, true]) {
    assert.equal(normalizeTheme(bad), null, String(bad));
  }
});

test('preferences persist under userData and tolerate missing, corrupt and invalid files', () => {
  const dir = mkdtempSync(path.join(tmpdir(), 'nexachat-preferences-'));
  try {
    const app = { getPath: (name) => (name === 'userData' ? dir : null) };
    const file = path.join(dir, PREFERENCES_FILE);
    assert.deepEqual(loadPreferences({ app, fs }), { language: null, theme: null });

    assert.equal(savePreferences({ app, fs, preferences: { language: 'vi', theme: 'dark' } }), true);
    assert.deepEqual(JSON.parse(readFileSync(file, 'utf8')), { language: 'vi', theme: 'dark' });
    assert.deepEqual(loadPreferences({ app, fs }), { language: 'vi', theme: 'dark' });

    assert.equal(savePreferences({ app, fs, preferences: { language: 'fr', theme: 'blue' } }), true);
    assert.deepEqual(JSON.parse(readFileSync(file, 'utf8')), {});
    assert.deepEqual(loadPreferences({ app, fs }), { language: null, theme: null });

    writeFileSync(file, '{broken', 'utf8');
    assert.deepEqual(loadPreferences({ app, fs }), { language: null, theme: null });

    writeFileSync(file, 'x'.repeat(5000), 'utf8');
    assert.deepEqual(loadPreferences({ app, fs }), { language: null, theme: null });

    writeFileSync(file, JSON.stringify({ language: 'en', theme: 'invalid' }), 'utf8');
    assert.deepEqual(loadPreferences({ app, fs }), { language: 'en', theme: null });

    assert.deepEqual(loadPreferences({ app: {}, fs }), { language: null, theme: null });
    assert.deepEqual(loadPreferences(), { language: null, theme: null });
    assert.equal(savePreferences(), false);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
