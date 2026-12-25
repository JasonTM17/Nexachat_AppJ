// Access tokens are opaque to the console except for their `exp` claim, which
// drives the header countdown to the next token rotation. It never ends the
// session by itself: api.ts refreshes on 401 and only a rejected refresh or a
// server revocation signs the operator out. Every helper tolerates
// missing/malformed tokens so legacy or test fixtures with non-JWT access
// tokens simply render no countdown instead of crashing.

function decodeBase64Url(segment: string): string | null {
  if (!segment) return null;
  const normalized = segment.replace(/-/g, '+').replace(/_/g, '/');
  if (normalized.length % 4 === 1) return null;
  const padded = normalized + '='.repeat((4 - (normalized.length % 4)) % 4);
  try {
    const binary = atob(padded);
    let encoded = '';
    for (let i = 0; i < binary.length; i += 1) {
      encoded += `%${binary.charCodeAt(i).toString(16).padStart(2, '0')}`;
    }
    return decodeURIComponent(encoded);
  } catch {
    return null;
  }
}

export function decodeJwtPayload(token: string | null | undefined): Record<string, unknown> | null {
  if (typeof token !== 'string' || !token) return null;
  const parts = token.split('.');
  if (parts.length !== 3 || !parts[0] || !parts[1] || !parts[2]) return null;
  const json = decodeBase64Url(parts[1]);
  if (!json) return null;
  try {
    const parsed: unknown = JSON.parse(json);
    return parsed && typeof parsed === 'object' && !Array.isArray(parsed)
      ? (parsed as Record<string, unknown>)
      : null;
  } catch {
    return null;
  }
}

/** Decode the JWT `exp` claim (epoch seconds) to an epoch-millisecond deadline. */
export function decodeJwtExp(token: string | null | undefined): number | null {
  const payload = decodeJwtPayload(token);
  const exp = payload?.exp;
  if (typeof exp !== 'number' || !Number.isFinite(exp) || exp <= 0) return null;
  // RFC 7519 defines NumericDate in seconds; tolerate millisecond values too.
  const ms = exp > 1e12 ? exp : exp * 1000;
  return Number.isFinite(ms) ? ms : null;
}

/** Normalize an optional `expiresAt` value from `/me` (ISO string, sec, or ms). */
export function parseSessionExpiresAt(value: unknown): number | null {
  if (value === null || value === undefined) return null;
  if (typeof value === 'number') {
    if (!Number.isFinite(value) || value <= 0) return null;
    const ms = value > 1e12 ? value : value * 1000;
    return Number.isFinite(ms) ? ms : null;
  }
  if (typeof value === 'string' && value.trim()) {
    const numeric = Number(value);
    if (Number.isFinite(numeric) && numeric > 0) {
      return numeric > 1e12 ? numeric : numeric * 1000;
    }
    const parsed = Date.parse(value);
    return Number.isNaN(parsed) ? null : parsed;
  }
  return null;
}

/**
 * Prefer the access-token `exp` (rotated by refresh) and fall back to an
 * explicit `/me` deadline when the token is not a decodable JWT.
 */
export function resolveSessionExpiresAt(
  accessToken: string | null | undefined,
  meExpiresAt?: unknown,
): number | null {
  return decodeJwtExp(accessToken) ?? parseSessionExpiresAt(meExpiresAt);
}

/** Compact countdown: M:SS under an hour, H:MM:SS above. */
export function formatSessionRemaining(remainingMs: number): string {
  const totalSeconds = Math.max(0, Math.floor(remainingMs / 1000));
  const hours = Math.floor(totalSeconds / 3600);
  const minutes = Math.floor((totalSeconds % 3600) / 60);
  const seconds = totalSeconds % 60;
  const two = (n: number) => String(n).padStart(2, '0');
  return hours > 0 ? `${hours}:${two(minutes)}:${two(seconds)}` : `${minutes}:${two(seconds)}`;
}
