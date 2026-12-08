const DEFAULT_START_ORIGIN = 'https://nexachat.io.vn';
const DEFAULT_START_PATH = '/social/';

const ALLOWED_ORIGINS = new Set([
  'https://nexachat.io.vn',
  'https://www.nexachat.io.vn',
]);

const ALLOWED_PERMISSIONS = new Set([
  'notifications',
  'media',
  'clipboard-sanitized-write',
  'geolocation',
]);

function parseUrl(candidate) {
  try {
    return new URL(String(candidate || '').trim());
  } catch {
    return null;
  }
}

function normalizeOrigin(candidate) {
  const parsed = parseUrl(candidate);
  if (!parsed) return null;
  if (parsed.protocol === 'https:') {
    return parsed.origin;
  }
  if (
    parsed.protocol === 'http:'
    && (parsed.hostname === '127.0.0.1' || parsed.hostname === 'localhost')
  ) {
    return parsed.origin;
  }
  return null;
}

function getAllowedOrigins(env = process.env, options = {}) {
  const set = new Set(ALLOWED_ORIGINS);
  if (!options?.isPackaged) {
    const overrideOrigin = normalizeOrigin(env && env.NEXACHAT_DESKTOP_ORIGIN);
    if (overrideOrigin) {
      set.add(overrideOrigin);
    }
  }
  return set;
}

function resolveStartUrl(env = process.env, options = {}) {
  const overrideOrigin = !options?.isPackaged
    ? normalizeOrigin(env && env.NEXACHAT_DESKTOP_ORIGIN)
    : null;
  const base = overrideOrigin || DEFAULT_START_ORIGIN;
  return `${base}${DEFAULT_START_PATH}`;
}

function isAllowedOrigin(targetUrl, env = process.env, options = {}) {
  const parsed = parseUrl(targetUrl);
  if (!parsed || parsed.username || parsed.password) return false;
  try {
    return getAllowedOrigins(env, options).has(parsed.origin);
  } catch {
    return false;
  }
}

function isAllowedPermission(permission, originUrl, env = process.env, options = {}) {
  if (!ALLOWED_PERMISSIONS.has(String(permission || ''))) {
    return false;
  }
  return isAllowedOrigin(originUrl, env, options);
}

function sanitizeExternalUrl(targetUrl) {
  const parsed = parseUrl(targetUrl);
  if (!parsed || parsed.protocol !== 'https:' || parsed.username || parsed.password) {
    return null;
  }
  return parsed.toString();
}

function parseUnreadCount(value) {
  const numeric = Number(value);
  if (!Number.isFinite(numeric) || numeric <= 0) {
    return 0;
  }
  return Math.min(999, Math.floor(numeric));
}

module.exports = {
  DEFAULT_START_ORIGIN,
  DEFAULT_START_PATH,
  ALLOWED_ORIGINS,
  ALLOWED_PERMISSIONS,
  getAllowedOrigins,
  resolveStartUrl,
  isAllowedOrigin,
  isAllowedPermission,
  sanitizeExternalUrl,
  parseUnreadCount,
};
