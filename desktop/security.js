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

function isAppShellUrl(targetUrl, env = process.env, options = {}) {
  if (!isAllowedOrigin(targetUrl, env, options)) return false;
  const parsed = parseUrl(targetUrl);
  if (!parsed) return false;
  const base = DEFAULT_START_PATH.replace(/\/+$/, '') || '/';
  return parsed.pathname === base || parsed.pathname.startsWith(`${base}/`);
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

function resolveValidatedOrigin(candidates, env = process.env, options = {}) {
  const present = [];
  for (const value of candidates) {
    if (value === undefined || value === null) continue;
    let trimmed;
    try {
      trimmed = String(value).trim();
    } catch {
      return '';
    }
    if (!trimmed) continue;
    present.push(trimmed);
  }
  if (present.length === 0) return '';
  for (const candidate of present) {
    if (!isAllowedOrigin(candidate, env, options)) {
      return '';
    }
  }
  return present[0];
}

function resolvePermissionRequestUrl(details, env = process.env, options = {}) {
  if (!details || typeof details !== 'object') return '';
  return resolveValidatedOrigin(
    [details.requestingUrl, details.securityOrigin, details.requestingOrigin, details.embeddingOrigin],
    env,
    options,
  );
}

function resolvePermissionCheckOrigin(requestingOrigin, details, env = process.env, options = {}) {
  return resolveValidatedOrigin(
    [details?.securityOrigin, requestingOrigin, details?.requestingUrl, details?.embeddingOrigin],
    env,
    options,
  );
}

function handleWillRedirect(
  event,
  targetUrl,
  _isInPlace,
  isMainFrame,
  { env = process.env, options = {}, openExternal = () => {} } = {},
) {
  const mainFrame = Boolean(isMainFrame ?? event?.isMainFrame);
  const allowed = isAllowedOrigin(targetUrl, env, options);
  // Main-frame redirects follow the same app-shell policy as will-navigate:
  // official auxiliary pages on an allowed origin belong in the system browser,
  // not in the app window. Subframes only need an allowed origin.
  if (allowed && (!mainFrame || isAppShellUrl(targetUrl, env, options))) {
    return;
  }
  // Disallowed redirects are blocked on every frame; only a main-frame
  // navigation is handed to the external browser, so a subframe redirect
  // can never pop the user out of the app.
  event.preventDefault();
  if (mainFrame) {
    const safeExternal = sanitizeExternalUrl(targetUrl);
    if (safeExternal) {
      openExternal(safeExternal);
    }
  }
}

module.exports = {
  DEFAULT_START_ORIGIN,
  DEFAULT_START_PATH,
  ALLOWED_ORIGINS,
  ALLOWED_PERMISSIONS,
  getAllowedOrigins,
  resolveStartUrl,
  isAppShellUrl,
  isAllowedOrigin,
  isAllowedPermission,
  sanitizeExternalUrl,
  parseUnreadCount,
  resolvePermissionRequestUrl,
  resolvePermissionCheckOrigin,
  handleWillRedirect,
};
