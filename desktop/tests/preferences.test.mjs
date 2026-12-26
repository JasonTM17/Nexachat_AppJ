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
  assert.equal(normalizeLanguage('ja-JP'), 'ja');
  assert.equal(normalizeLanguage('ko'), 'ko');
  assert.equal(normalizeLanguage('zh-CN'), 'zh');
  assert.equal(normalizeLanguage('zh_Hans'), 'zh');
  assert.equal(normalizeLanguage('es-ES'), 'es');
  for (const bad of ['', 'fr', 'fr-FR', null, undefined, 42]) {
    assert.equal(normalizeLanguage(bad), null, String(bad));
  }
  assert.equal(normalizeTheme('dark'), 'dark');
  assert.equal(normalizeTheme(' LIGHT '), 'light');
  assert.equal(normalizeTheme('system'), 'system');
  assert.equal(normalizeTheme(' SYSTEM '), 'system');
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

    assert.equal(savePreferences({ app, fs, preferences: { language: 'vi', theme: 'system' } }), true);
    assert.deepEqual(JSON.parse(readFileSync(file, 'utf8')), { language: 'vi' });
    assert.deepEqual(loadPreferences({ app, fs }), { language: 'vi', theme: null });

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

test('savePreferences writes atomically via temp file and renameSync and cleans up on rename failure (L9)', () => {
  const dir = mkdtempSync(path.join(tmpdir(), 'nexachat-preferences-'));
  try {
    const app = { getPath: (name) => (name === 'userData' ? dir : null) };
    const file = path.join(dir, PREFERENCES_FILE);
    const ops = [];
    const trackingFs = {
      mkdirSync: (...args) => fs.mkdirSync(...args),
      writeFileSync: (target, data, enc) => {
        ops.push(['write', target]);
        return fs.writeFileSync(target, data, enc);
      },
      renameSync: (from, to) => {
        ops.push(['rename', from, to]);
        return fs.renameSync(from, to);
      },
      unlinkSync: (target) => {
        ops.push(['unlink', target]);
        return fs.unlinkSync(target);
      },
    };
    assert.equal(savePreferences({ app, fs: trackingFs, preferences: { language: 'en', theme: 'dark' } }), true);
    assert.deepEqual(ops, [
      ['write', `${file}.tmp`],
      ['rename', `${file}.tmp`, file],
    ]);
    assert.deepEqual(JSON.parse(readFileSync(file, 'utf8')), { language: 'en', theme: 'dark' });

    const failRenameOps = [];
    const failingRenameFs = {
      mkdirSync: (...args) => fs.mkdirSync(...args),
      writeFileSync: (target, data, enc) => {
        failRenameOps.push(['write', target]);
        return fs.writeFileSync(target, data, enc);
      },
      renameSync: () => {
        failRenameOps.push(['rename']);
        throw new Error('EXDEV');
      },
      unlinkSync: (target) => {
        failRenameOps.push(['unlink', target]);
        return fs.unlinkSync(target);
      },
    };
    assert.equal(savePreferences({ app, fs: failingRenameFs, preferences: { language: 'vi', theme: 'light' } }), true);
    assert.deepEqual(failRenameOps, [
      ['write', `${file}.tmp`],
      ['rename'],
      ['unlink', `${file}.tmp`],
      ['write', file],
    ]);
    assert.deepEqual(JSON.parse(readFileSync(file, 'utf8')), { language: 'vi', theme: 'light' });
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
