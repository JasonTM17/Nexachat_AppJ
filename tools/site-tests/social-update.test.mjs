import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import {
  OFFICIAL_DOWNLOAD_URL,
  WEB_RELEASE_VERSION,
  normalizeAppUpdate,
  officialDownloadUrl,
  resolveUpdateNotice,
  snoozeUpdateNotice,
  versionCode,
} from '../../site/social/social-update.js';

const appUpdate = { latestVersionCode: 1002071, latestVersionName: '1.2.71' };
const DAY_MS = 24 * 60 * 60 * 1000;

function createStorage() {
  const map = new Map();
  return {
    getItem: (key) => (map.has(key) ? map.get(key) : null),
    setItem: (key, value) => map.set(String(key), String(value)),
    removeItem: (key) => map.delete(key),
  };
}

test('versionCode mirrors the Android release code rule and rejects invalid versions', () => {
  assert.equal(versionCode('1.2.71'), 1002071);
  assert.equal(versionCode(' 0.0.1 '), 1);
  assert.equal(versionCode('12.34.56'), 12034056);
  for (const invalid of ['', '1.2', 'v1.2.71', '1.2.71-beta', '01.2.71', '1.1000.0', null, 1002071]) {
    assert.equal(versionCode(invalid), 0, String(invalid));
  }
});

test('normalizeAppUpdate keeps only valid release metadata and ignores malformed blocks', () => {
  assert.deepEqual(normalizeAppUpdate({
    ...appUpdate,
    apkUrl: 'https://github.com/example/nexachat.apk',
    releaseNotes: 'notes',
  }), appUpdate);
  for (const invalid of [
    null,
    undefined,
    [],
    {},
    { latestVersionCode: 1002071 },
    { latestVersionCode: 1002071, latestVersionName: '   ' },
    { latestVersionCode: '1002071', latestVersionName: '1.2.71' },
    { latestVersionCode: 1002070, latestVersionName: '1.2.71' },
    { latestVersionCode: 0, latestVersionName: '1.2.71' },
    { latestVersionCode: 1.5, latestVersionName: '1.2.71' },
  ]) {
    assert.equal(normalizeAppUpdate(invalid), null, JSON.stringify(invalid));
  }
});

test('resolveUpdateNotice notifies an older Desktop version and uses the web marker without a bridge', () => {
  const desktop = resolveUpdateNotice({ appUpdate, desktopVersion: '1.2.70' });
  assert.deepEqual(desktop, {
    latestVersionCode: 1002071,
    latestVersionName: '1.2.71',
    currentVersion: '1.2.70',
    currentVersionCode: 1002070,
  });

  const web = resolveUpdateNotice({
    appUpdate,
    webVersion: '1.2.70',
    now: 1000,
    storage: createStorage(),
  });
  assert.equal(web.currentVersion, '1.2.70');
  assert.equal(web.latestVersionCode, 1002071);
});

test('resolveUpdateNotice stays hidden for current/newer clients, missing metadata, and snoozed versions', () => {
  const storage = createStorage();
  assert.equal(resolveUpdateNotice({ appUpdate, desktopVersion: '1.2.71', storage }), null);
  assert.equal(resolveUpdateNotice({ appUpdate, desktopVersion: '1.2.72', storage }), null);
  assert.equal(resolveUpdateNotice({ appUpdate, desktopVersion: 'not-a-version', webVersion: '1.2.71', storage }), null);
  assert.equal(resolveUpdateNotice({ appUpdate: null, desktopVersion: '1.2.70', storage }), null);
  assert.equal(resolveUpdateNotice({ appUpdate: { latestVersionCode: 1002071 }, desktopVersion: '1.2.70', storage }), null);

  const now = 50_000;
  snoozeUpdateNotice(storage, 1002071, now);
  assert.equal(resolveUpdateNotice({ appUpdate, desktopVersion: '1.2.70', storage, now: now + 1 }), null);
  assert.equal(resolveUpdateNotice({ appUpdate, desktopVersion: '1.2.70', storage, now: now + DAY_MS - 1 }), null);
  assert.ok(resolveUpdateNotice({ appUpdate, desktopVersion: '1.2.70', storage, now: now + DAY_MS }));

  const newer = { latestVersionCode: 1002072, latestVersionName: '1.2.72' };
  assert.ok(resolveUpdateNotice({ appUpdate: newer, desktopVersion: '1.2.70', storage, now: now + 1 }));
});

test('officialDownloadUrl always targets the fixed official site and language hash', () => {
  assert.equal(OFFICIAL_DOWNLOAD_URL, 'https://nexachat.io.vn/download.html');
  assert.equal(officialDownloadUrl('vi'), 'https://nexachat.io.vn/download.html#lang-vi');
  assert.equal(officialDownloadUrl('en'), 'https://nexachat.io.vn/download.html#lang-en');
  assert.equal(officialDownloadUrl('anything-else'), 'https://nexachat.io.vn/download.html#lang-vi');
});

test('WEB_RELEASE_VERSION stays aligned with the newest CHANGELOG release heading', () => {
  const changelog = readFileSync(new URL('../../CHANGELOG.md', import.meta.url), 'utf8');
  const released = [...changelog.matchAll(/^## \[(\d+\.\d+\.\d+)\]/gm)].map((match) => match[1]);
  assert.ok(released.length > 0, 'CHANGELOG must contain a released version heading');
  assert.equal(WEB_RELEASE_VERSION, released[0]);
});
