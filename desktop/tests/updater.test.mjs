import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const {
  checkForUpdates,
  compareVersions,
  downloadAndVerifyUpdate,
  isAllowedReleaseUrl,
  parseSemver,
  parseSha256Text,
  recordUpdateCheck,
  selectReleaseAssets,
  shouldRunScheduledCheck,
} = require('../updater.js');
const { menuLabels } = require('../menu-labels.js');

test('semver parsing and comparison handle v-prefix and numeric ordering', () => {
  assert.deepEqual(parseSemver('v1.2.127'), [1, 2, 127]);
  assert.equal(parseSemver('not-a-version'), null);
  assert.equal(compareVersions('1.2.126', '1.2.127'), -1);
  assert.equal(compareVersions('1.2.127', '1.2.127'), 0);
  assert.equal(compareVersions('1.2.128', '1.2.127'), 1);
  assert.equal(compareVersions('1.9.0', '1.10.0'), -1);
});

test('release URL allowlist blocks non-HTTPS, userinfo, and foreign hosts', () => {
  assert.equal(isAllowedReleaseUrl('https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v1.2.127/app.exe'), true);
  assert.equal(isAllowedReleaseUrl('https://objects.githubusercontent.com/abc'), true);
  assert.equal(isAllowedReleaseUrl('http://github.com/JasonTM17/Nexachat_AppJ'), false);
  assert.equal(isAllowedReleaseUrl('https://user:pass@github.com/a'), false);
  assert.equal(isAllowedReleaseUrl('https://evil.example.com/app.exe'), false);
  assert.equal(isAllowedReleaseUrl('https://github.com.evil.com/app.exe'), false);
});

test('selectReleaseAssets pairs platform installer with exact .sha256 checksum asset', () => {
  const assets = [
    { name: 'NexaChat-1.2.127-win-x64.exe', browser_download_url: 'https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v1.2.127/NexaChat-1.2.127-win-x64.exe' },
    { name: 'NexaChat-1.2.127-win-x64.exe.sha256', browser_download_url: 'https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v1.2.127/NexaChat-1.2.127-win-x64.exe.sha256' },
    { name: 'NexaChat-1.2.127-mac-arm64.dmg', browser_download_url: 'https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v1.2.127/NexaChat-1.2.127-mac-arm64.dmg' },
  ];
  const win = selectReleaseAssets(assets, 'win32', 'x64');
  assert.equal(win?.installerAsset.name, 'NexaChat-1.2.127-win-x64.exe');
  assert.equal(win?.sha256Asset.name, 'NexaChat-1.2.127-win-x64.exe.sha256');
  assert.equal(selectReleaseAssets(assets, 'darwin', 'arm64'), null, 'missing .sha256 must fail closed');
});

test('checkForUpdates handles up-to-date, update-available, and draft releases', async () => {
  const baseFetch = (body) => async () => new Response(JSON.stringify(body), { status: 200 });
  const upToDate = await checkForUpdates({
    currentVersion: '1.2.127',
    fetchImpl: baseFetch({ tag_name: 'v1.2.127', draft: false, prerelease: false, assets: [] }),
  });
  assert.equal(upToDate.status, 'up-to-date');

  const draft = await checkForUpdates({
    currentVersion: '1.2.126',
    fetchImpl: baseFetch({ tag_name: 'v1.2.127', draft: true, prerelease: false, assets: [] }),
  });
  assert.equal(draft.status, 'up-to-date');

  const available = await checkForUpdates({
    currentVersion: '1.2.126',
    platform: 'win32',
    arch: 'x64',
    fetchImpl: baseFetch({
      tag_name: 'v1.2.127',
      draft: false,
      prerelease: false,
      html_url: 'https://github.com/JasonTM17/Nexachat_AppJ/releases/tag/v1.2.127',
      assets: [
        { name: 'NexaChat-1.2.127-win-x64.exe', browser_download_url: 'https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v1.2.127/NexaChat-1.2.127-win-x64.exe' },
        { name: 'NexaChat-1.2.127-win-x64.exe.sha256', browser_download_url: 'https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v1.2.127/NexaChat-1.2.127-win-x64.exe.sha256' },
      ],
    }),
  });
  assert.equal(available.status, 'update-available');
  assert.equal(available.latestVersion, '1.2.127');
  assert.equal(available.installerAsset.name, 'NexaChat-1.2.127-win-x64.exe');
});

test('downloadAndVerifyUpdate verifies SHA-256 and deletes .part on mismatch', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'nexachat-updater-'));
  try {
    const payload = Buffer.from('fake-installer-binary-content');
    const goodHash = crypto.createHash('sha256').update(payload).digest('hex');
    const badHash = '0'.repeat(64);
    assert.equal(parseSha256Text(`${goodHash}  NexaChat-1.2.127-win-x64.exe\n`), goodHash);

    const installerAsset = {
      name: 'NexaChat-1.2.127-win-x64.exe',
      browser_download_url: 'https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v1.2.127/NexaChat-1.2.127-win-x64.exe',
    };
    const sha256Asset = {
      name: 'NexaChat-1.2.127-win-x64.exe.sha256',
      browser_download_url: 'https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v1.2.127/NexaChat-1.2.127-win-x64.exe.sha256',
    };

    const verified = await downloadAndVerifyUpdate({
      installerAsset,
      sha256Asset,
      downloadDir: dir,
      fetchImpl: async (url) => (url.endsWith('.sha256')
        ? new Response(`${goodHash}  ${installerAsset.name}\n`, { status: 200 })
        : new Response(payload, { status: 200 })),
    });
    assert.equal(verified.sha256, goodHash);
    assert.equal(fs.existsSync(verified.verifiedPath), true);
    assert.equal(fs.existsSync(`${verified.verifiedPath}.part`), false);

    await assert.rejects(
      () => downloadAndVerifyUpdate({
        installerAsset,
        sha256Asset,
        downloadDir: dir,
        fetchImpl: async (url) => (url.endsWith('.sha256')
          ? new Response(`${badHash}\n`, { status: 200 })
          : new Response(payload, { status: 200 })),
      }),
      /SHA256_MISMATCH/,
    );
    assert.equal(fs.existsSync(`${path.join(dir, installerAsset.name)}.part`), false);

    const app = { getPath: (name) => (name === 'userData' ? dir : null) };
    assert.equal(shouldRunScheduledCheck({ app, fsModule: fs, nowMs: 1_000_000 }), true);
    assert.equal(recordUpdateCheck({ app, fsModule: fs, nowMs: 1_000_000 }), true);
    assert.equal(shouldRunScheduledCheck({ app, fsModule: fs, nowMs: 1_005_000 }), false);
    assert.equal(shouldRunScheduledCheck({ app, fsModule: fs, nowMs: 1_000_000 + 25 * 3600 * 1000 }), true);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('all 6 desktop locales include update menu and dialog labels', () => {
  const keys = [
    'help',
    'checkUpdates',
    'updateAvailableTitle',
    'updateAvailableMessage',
    'updateDownloadVerify',
    'updateOpenRelease',
    'updateLater',
    'updateUpToDateTitle',
    'updateUpToDateMessage',
    'updateErrorTitle',
    'updateErrorMessage',
    'updateVerifiedTitle',
    'updateVerifiedMessage',
    'updateVerifyFailedMessage',
  ];
  for (const locale of ['en', 'vi', 'ja', 'ko', 'zh', 'es']) {
    const labels = menuLabels(locale);
    for (const key of keys) {
      assert.equal(typeof labels[key], 'string', `${locale}.${key}`);
      assert.ok(labels[key].trim().length > 0, `${locale}.${key} empty`);
    }
  }
});
