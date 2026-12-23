// Admin console session policy: inactivity lock (default 15 minutes with a
// 60-second warning) and the profile refresh cadence on focus/visibility.

export const DEFAULT_IDLE_TIMEOUT_MS = 15 * 60_000;
export const DEFAULT_IDLE_WARNING_MS = 60_000;
export const PROFILE_REFRESH_INTERVAL_MS = 30_000;
export const IDLE_TIMEOUT_STORAGE_KEY = 'admin.idleTimeoutMinutes';

function parseTimeoutMinutes(raw: unknown): number | null {
  const minutes = typeof raw === 'number' ? raw : Number(String(raw ?? '').trim());
  if (!Number.isFinite(minutes) || minutes <= 0) return null;
  // Cap at 24 hours so a corrupt or hostile stored value cannot disable the lock.
  if (minutes > 24 * 60) return 24 * 60;
  return Math.round(minutes * 60_000);
}

/**
 * Resolve the configured inactivity timeout:
 * 1. explicit provider prop (tests/embedding),
 * 2. `VITE_ADMIN_IDLE_TIMEOUT_MINUTES` build env,
 * 3. `admin.idleTimeoutMinutes` localStorage operator/deployment override,
 * 4. 15 minutes.
 */
export function resolveIdleTimeoutMs(override?: number): number {
  if (typeof override === 'number' && Number.isFinite(override) && override > 0) {
    return override;
  }
  const fromEnv = parseTimeoutMinutes(
    (import.meta.env.VITE_ADMIN_IDLE_TIMEOUT_MINUTES as string | undefined) ?? '',
  );
  if (fromEnv !== null) return fromEnv;
  try {
    const fromStorage = parseTimeoutMinutes(localStorage.getItem(IDLE_TIMEOUT_STORAGE_KEY));
    if (fromStorage !== null) return fromStorage;
  } catch {
    // Storage can be unavailable in restricted contexts.
  }
  return DEFAULT_IDLE_TIMEOUT_MS;
}

export function resolveIdleWarningMs(override: number | undefined, timeoutMs: number): number {
  if (typeof override === 'number' && Number.isFinite(override) && override >= 0) {
    return Math.min(override, timeoutMs);
  }
  return Math.min(DEFAULT_IDLE_WARNING_MS, Math.max(0, timeoutMs - 1000));
}

/** Staff roles allowed into the admin console. */
export function isStaffRole(role: unknown): role is 'ADMIN' | 'MODERATOR' {
  return role === 'ADMIN' || role === 'MODERATOR';
}
