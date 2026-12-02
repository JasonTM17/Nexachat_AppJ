const DEFAULT_START_ORIGIN = 'https://nexachat.io.vn';
const DEFAULT_START_PATH = '/social/';

const ALLOWED_ORIGINS = new Set([
  'https://nexachat.io.vn',
  'https://www.nexachat.io.vn',
]);

const ALLOWED_PERMISSIONS = new Set([
  'notifications',
  'media',
  'clipboard-read',
  'clipboard-sanitized-write',
]);

function normalizeOrigin(candidate) {
  try {
    const parsed = new URL(String(candidate || '').trim());
    if (parsed.protocol === 'https:') {
      return parsed.origin;
    }
    if (
      parsed.protocol === 'http:'
      && (parsed.hostname === '127.0.0.1' || parsed.hostname === 'localhost')
    ) {
      return parsed.origin;
    }
  } catch {
    return null;
  }
  return null;
}

function getAllowedOrigins(env = process.env) {
  const set = new Set(ALLOWED_ORIGINS);
  const overrideOrigin = normalizeOrigin(env && env.NEXACHAT_DESKTOP_ORIGIN);
  if (overrideOrigin) {
    set.add(overrideOrigin);
  }
  return set;
}

function resolveStartUrl(env = process.env) {
  const overrideOrigin = normalizeOrigin(env && env.NEXACHAT_DESKTOP_ORIGIN);
  const base = overrideOrigin || DEFAULT_START_ORIGIN;
  return `${base}${DEFAULT_START_PATH}`;
}

function isAllowedOrigin(targetUrl, env = process.env) {
  try {
    const parsed = new URL(String(targetUrl || '').trim());
    if (parsed.username || parsed.password) {
      return false;
    }
    return getAllowedOrigins(env).has(parsed.origin);
  } catch {
    return false;
  }
}

function isAllowedPermission(permission, originUrl, env = process.env) {
  if (!ALLOWED_PERMISSIONS.has(String(permission || ''))) {
    return false;
  }
  return isAllowedOrigin(originUrl, env);
}

function sanitizeExternalUrl(targetUrl) {
  try {
    const parsed = new URL(String(targetUrl || '').trim());
    if (parsed.protocol !== 'https:') {
      return null;
    }
    if (parsed.username || parsed.password) {
      return null;
    }
    return parsed.toString();
  } catch {
    return null;
  }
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
