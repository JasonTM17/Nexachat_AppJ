'use strict';

const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');

const LATEST_RELEASE_API_URL = 'https://api.github.com/repos/JasonTM17/Nexachat_AppJ/releases/latest';
const UPDATE_STATE_FILE = 'update-state.json';
const MAX_INSTALLER_BYTES = 512 * 1024 * 1024;
const DEFAULT_TIMEOUT_MS = 15_000;
const CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000;

const ALLOWED_RELEASE_HOSTS = new Set([
  'api.github.com',
  'github.com',
  'objects.githubusercontent.com',
  'release-assets.githubusercontent.com',
]);

function parseSemver(raw) {
  const cleaned = String(raw || '').trim().replace(/^v/i, '');
  const match = /^(\d+)\.(\d+)\.(\d+)(?:-[0-9A-Za-z.-]+)?$/.exec(cleaned);
  if (!match) return null;
  return [Number(match[1]), Number(match[2]), Number(match[3])];
}

function compareVersions(current, latest) {
  const a = parseSemver(current);
  const b = parseSemver(latest);
  if (!a || !b) return 0;
  for (let i = 0; i < 3; i += 1) {
    if (a[i] < b[i]) return -1;
    if (a[i] > b[i]) return 1;
  }
  return 0;
}

function isAllowedReleaseUrl(rawUrl) {
  try {
    const parsed = new URL(String(rawUrl || '').trim());
    if (parsed.protocol !== 'https:') return false;
    if (parsed.username || parsed.password) return false;
    return ALLOWED_RELEASE_HOSTS.has(parsed.hostname.toLowerCase());
  } catch {
    return false;
  }
}

function parseSha256Text(rawText) {
  const trimmed = String(rawText || '').trim();
  const match = /^([0-9a-fA-F]{64})(?:\s|$)/.exec(trimmed);
  return match ? match[1].toLowerCase() : null;
}

function matchInstallerPredicate(platform, arch) {
  if (platform === 'win32') {
    return (name) => /^NexaChat-.+-win-x64\.exe$/i.test(name);
  }
  if (platform === 'darwin') {
    const wantedArch = arch === 'arm64' ? 'arm64' : 'x64';
    return (name) => new RegExp(`^NexaChat-.+-mac-${wantedArch}\\.dmg$`, 'i').test(name);
  }
  if (platform === 'linux') {
    return (name) => /^NexaChat-.+-linux-x64\.AppImage$/i.test(name);
  }
  return () => false;
}

function selectReleaseAssets(assets, platform = process.platform, arch = process.arch) {
  if (!Array.isArray(assets)) return null;
  const matcher = matchInstallerPredicate(platform, arch);
  const installer = assets.find((asset) =>
    asset && typeof asset.name === 'string' && matcher(asset.name) && isAllowedReleaseUrl(asset.browser_download_url));
  if (!installer) return null;
  const shaName = `${installer.name}.sha256`;
  const sha256Asset = assets.find((asset) =>
    asset && asset.name === shaName && isAllowedReleaseUrl(asset.browser_download_url));
  if (!sha256Asset) return null;
  return { installerAsset: installer, sha256Asset };
}

async function fetchWithTimeout(fetchImpl, url, options = {}, timeoutMs = DEFAULT_TIMEOUT_MS) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  if (typeof timer.unref === 'function') timer.unref();
  try {
    return await fetchImpl(url, { ...options, signal: controller.signal });
  } finally {
    clearTimeout(timer);
  }
}

async function checkForUpdates({
  currentVersion,
  platform = process.platform,
  arch = process.arch,
  fetchImpl = globalThis.fetch,
  timeoutMs = DEFAULT_TIMEOUT_MS,
} = {}) {
  if (typeof fetchImpl !== 'function') {
    return { status: 'error', reason: 'NO_FETCH' };
  }
  try {
    const response = await fetchWithTimeout(
      fetchImpl,
      LATEST_RELEASE_API_URL,
      {
        method: 'GET',
        headers: {
          Accept: 'application/vnd.github+json',
          'User-Agent': `NexaChat-Desktop/${currentVersion || '1.0.0'}`,
        },
        redirect: 'error',
      },
      timeoutMs,
    );
    if (!response?.ok) {
      return { status: 'error', reason: `HTTP_${response?.status || 0}` };
    }
    const release = await response.json();
    if (!release || release.draft === true || release.prerelease === true) {
      return { status: 'up-to-date', currentVersion };
    }
    const latestTag = String(release.tag_name || '').trim();
    const latestVersion = latestTag.replace(/^v/i, '');
    if (!parseSemver(latestVersion)) {
      return { status: 'error', reason: 'INVALID_VERSION' };
    }
    if (compareVersions(currentVersion, latestVersion) >= 0) {
      return { status: 'up-to-date', currentVersion, latestVersion };
    }
    const releaseUrl = isAllowedReleaseUrl(release.html_url)
      ? release.html_url
      : 'https://github.com/JasonTM17/Nexachat_AppJ/releases/latest';
    const selected = selectReleaseAssets(release.assets, platform, arch);
    return {
      status: 'update-available',
      currentVersion,
      latestVersion,
      releaseUrl,
      installerAsset: selected?.installerAsset || null,
      sha256Asset: selected?.sha256Asset || null,
    };
  } catch {
    return { status: 'error', reason: 'NETWORK_ERROR' };
  }
}

function sanitizeAssetFilename(name) {
  const base = path.basename(String(name || '').trim());
  if (!base || base === '.' || base === '..' || !/^[A-Za-z0-9._-]+$/.test(base)) {
    throw new Error('INVALID_ASSET_NAME');
  }
  return base;
}

async function downloadAndVerifyUpdate({
  installerAsset,
  sha256Asset,
  downloadDir,
  fetchImpl = globalThis.fetch,
  fsModule = fs,
  timeoutMs = 120_000,
  maxBytes = MAX_INSTALLER_BYTES,
} = {}) {
  if (!installerAsset || !sha256Asset) throw new Error('MISSING_ASSETS');
  if (!isAllowedReleaseUrl(installerAsset.browser_download_url)
      || !isAllowedReleaseUrl(sha256Asset.browser_download_url)) {
    throw new Error('DISALLOWED_URL');
  }
  const safeName = sanitizeAssetFilename(installerAsset.name);
  const shaResp = await fetchWithTimeout(fetchImpl, sha256Asset.browser_download_url, { method: 'GET' }, 15_000);
  if (!shaResp?.ok) throw new Error('SHA256_DOWNLOAD_FAILED');
  const expectedSha = parseSha256Text(await shaResp.text());
  if (!expectedSha) throw new Error('SHA256_INVALID');

  const binResp = await fetchWithTimeout(fetchImpl, installerAsset.browser_download_url, { method: 'GET' }, timeoutMs);
  if (!binResp?.ok) throw new Error('INSTALLER_DOWNLOAD_FAILED');

  fsModule.mkdirSync(downloadDir, { recursive: true });
  const finalPath = path.join(downloadDir, safeName);
  const partPath = `${finalPath}.part`;
  const hasher = crypto.createHash('sha256');
  let totalBytes = 0;

  try {
    const fd = fsModule.openSync(partPath, 'w');
    try {
      if (binResp.body && typeof binResp.body.getReader === 'function') {
        const reader = binResp.body.getReader();
        while (true) {
          const { done, value } = await reader.read();
          if (done) break;
          const chunk = Buffer.from(value);
          totalBytes += chunk.length;
          if (totalBytes > maxBytes) throw new Error('INSTALLER_TOO_LARGE');
          hasher.update(chunk);
          fsModule.writeSync(fd, chunk);
        }
      } else {
        const buffer = Buffer.from(await binResp.arrayBuffer());
        totalBytes = buffer.length;
        if (totalBytes > maxBytes) throw new Error('INSTALLER_TOO_LARGE');
        hasher.update(buffer);
        fsModule.writeSync(fd, buffer);
      }
    } finally {
      fsModule.closeSync(fd);
    }
    const actualSha = hasher.digest('hex').toLowerCase();
    if (actualSha !== expectedSha) {
      throw new Error('SHA256_MISMATCH');
    }
    fsModule.renameSync(partPath, finalPath);
    return { verifiedPath: finalPath, sha256: actualSha, size: totalBytes };
  } catch (err) {
    try { fsModule.unlinkSync(partPath); } catch { /* Best-effort cleanup. */ }
    throw err;
  }
}

function updateStatePath(app) {
  try {
    if (!app || typeof app.getPath !== 'function') return null;
    const dir = app.getPath('userData');
    return typeof dir === 'string' && dir.trim() ? path.join(dir, UPDATE_STATE_FILE) : null;
  } catch {
    return null;
  }
}

function shouldRunScheduledCheck({ app, fsModule = fs, nowMs = Date.now() } = {}) {
  const file = updateStatePath(app);
  if (!file) return true;
  try {
    const parsed = JSON.parse(fsModule.readFileSync(file, 'utf8'));
    const last = Number(parsed?.lastUpdateCheckAt || 0);
    return !Number.isFinite(last) || nowMs - last >= CHECK_INTERVAL_MS;
  } catch {
    return true;
  }
}

function recordUpdateCheck({ app, fsModule = fs, nowMs = Date.now() } = {}) {
  const file = updateStatePath(app);
  if (!file) return false;
  try {
    fsModule.mkdirSync(path.dirname(file), { recursive: true });
    fsModule.writeFileSync(file, JSON.stringify({ lastUpdateCheckAt: nowMs }), 'utf8');
    return true;
  } catch {
    return false;
  }
}

module.exports = {
  ALLOWED_RELEASE_HOSTS,
  CHECK_INTERVAL_MS,
  LATEST_RELEASE_API_URL,
  MAX_INSTALLER_BYTES,
  checkForUpdates,
  compareVersions,
  downloadAndVerifyUpdate,
  isAllowedReleaseUrl,
  parseSemver,
  parseSha256Text,
  recordUpdateCheck,
  selectReleaseAssets,
  shouldRunScheduledCheck,
};
