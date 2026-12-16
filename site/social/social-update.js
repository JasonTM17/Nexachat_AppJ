// Shared release metadata and version helpers for the Web/Desktop update notice.
// Keep WEB_RELEASE_VERSION equal to the newest released heading in CHANGELOG.md;
// tools/site-tests/social-update.test.mjs enforces that release-prep invariant.
export const WEB_RELEASE_VERSION = '1.2.77';
export const OFFICIAL_DOWNLOAD_URL = 'https://nexachat.io.vn/download.html';

const SNOOZE_KEY = 'social.update.snooze';
const DAY_MS = 24 * 60 * 60 * 1000;
const VERSION_PATTERN = /^(0|[1-9][0-9]{0,3})\.(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})$/;

/**
 * Mirrors the Android release versionCode rule:
 * MAJOR * 1,000,000 + MINOR * 1,000 + PATCH.
 */
export function versionCode(version) {
  if (typeof version !== 'string') {
    return 0;
  }
  const match = VERSION_PATTERN.exec(version.trim());
  if (!match) {
    return 0;
  }
  const code = Number(match[1]) * 1_000_000
    + Number(match[2]) * 1_000
    + Number(match[3]);
  return code > 0 && code <= 2_100_000_000 ? code : 0;
}

/**
 * Reads only the fields the Web/Desktop notice needs. An absent, disabled or
 * malformed update block is ignored instead of failing config boot.
 */
export function normalizeAppUpdate(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value)) {
    return null;
  }
  const latestVersionCode = value.latestVersionCode;
  const latestVersionName = typeof value.latestVersionName === 'string'
    ? value.latestVersionName.trim()
    : '';
  if (!Number.isInteger(latestVersionCode) || latestVersionCode <= 0
      || !latestVersionName
      || versionCode(latestVersionName) !== latestVersionCode) {
    return null;
  }
  return { latestVersionCode, latestVersionName };
}

export function officialDownloadUrl(lang) {
  return `${OFFICIAL_DOWNLOAD_URL}${lang === 'en' ? '#lang-en' : '#lang-vi'}`;
}

function readSnooze(storage) {
  try {
    const raw = storage?.getItem?.(SNOOZE_KEY);
    if (!raw) {
      return null;
    }
    const parsed = JSON.parse(raw);
    const version = Number(parsed?.versionCode);
    const until = Number(parsed?.until);
    if (!Number.isSafeInteger(version) || version <= 0 || !Number.isFinite(until)) {
      return null;
    }
    return { versionCode: version, until };
  } catch {
    return null;
  }
}

/**
 * Returns the notice details when the running client is older than the
 * published release and the user has not snoozed this version.
 */
export function resolveUpdateNotice({
  appUpdate,
  desktopVersion = '',
  webVersion = WEB_RELEASE_VERSION,
  storage = null,
  now = Date.now(),
} = {}) {
  const update = normalizeAppUpdate(appUpdate);
  if (!update) {
    return null;
  }
  const currentVersion = versionCode(desktopVersion) > 0
    ? desktopVersion.trim()
    : webVersion;
  const currentVersionCode = versionCode(currentVersion);
  if (!currentVersionCode || currentVersionCode >= update.latestVersionCode) {
    return null;
  }
  const snooze = readSnooze(storage);
  if (snooze
      && snooze.versionCode === update.latestVersionCode
      && now < snooze.until) {
    return null;
  }
  return {
    latestVersionCode: update.latestVersionCode,
    latestVersionName: update.latestVersionName,
    currentVersion,
    currentVersionCode,
  };
}

export function snoozeUpdateNotice(storage, latestVersionCode, now = Date.now()) {
  if (!storage || !Number.isInteger(latestVersionCode) || latestVersionCode <= 0) {
    return;
  }
  try {
    storage.setItem(SNOOZE_KEY, JSON.stringify({
      versionCode: latestVersionCode,
      until: now + DAY_MS,
    }));
  } catch {
    // Storage can be unavailable in privacy mode; the notice still hides now.
  }
}
