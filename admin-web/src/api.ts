// New HTTPS sessions pair the access token and per-tab proof with a server-set
// HttpOnly cookie. Existing sessions keep their native refresh path until login.

import { broadcastSessionEnd, rememberSessionBaseline } from './lib/sessionSync';
import { isStaffRole, type AdminRole, type StaffRole } from './lib/roles';
import { safeStorageGet, safeStorageRemove, safeStorageSet } from './lib/storage';
import {
  isWebAuthnSupported,
  mapWebAuthnError,
  serializeAssertionCredential,
  toRequestOptions,
  WebAuthnClientError,
  type AssertionCredentialPayload,
  type RegistrationCredentialPayload,
  type ServerRegistrationOptions,
  type ServerStepUpOptions,
} from './lib/webauthn';

export type { AdminRole, StaffRole };

export const API_BASE: string =
  (import.meta.env.VITE_API_URL as string | undefined)?.replace(/\/$/, '') ?? '';

export interface ApiError {
  status: number;
  code: string;
  message: string;
}

export class ApiException extends Error implements ApiError {
  constructor(
    public status: number,
    public code: string,
    message: string,
    public readonly retryAfterSeconds?: number,
    public readonly details?: Record<string, unknown>,
  ) {
    super(message);
  }
}

const ACCESS_KEY = 'admin.accessToken';
const REFRESH_KEY = 'admin.refreshToken';
const PROOF_KEY = 'admin.sessionProof';
const COOKIE_PREFIX = 'cookie.';
type Credentials = { accessToken: string; refreshToken?: string; sessionProof?: string };

function sessionHandle(body: Credentials): string | null {
  if (!body.accessToken) return null;
  if (body.sessionProof !== undefined) {
    return !body.refreshToken && /^[a-zA-Z0-9_-]{43}$/.test(body.sessionProof)
      ? COOKIE_PREFIX + body.sessionProof : null;
  }
  return body.refreshToken && !body.refreshToken.startsWith(COOKIE_PREFIX) ? body.refreshToken : null;
}

// Set-Cookie is applied before JS observes the response. Serialize the entire
// rotation/revocation (including a 401 retry) with logins across tabs.
let sessionQueue = Promise.resolve();
async function withBrowserSession<T>(work: () => Promise<T>): Promise<T> {
  if (navigator.locks?.request) {
    return await navigator.locks.request('nexachat-admin-session', work);
  }
  const result = sessionQueue.then(work);
  sessionQueue = result.then(() => undefined, () => undefined);
  return result;
}

function refreshOptions(handle: string): RequestInit {
  return handle.startsWith(COOKIE_PREFIX)
    ? { credentials: 'include', redirect: 'error', cache: 'no-store' } : {};
}

function rotatedHandle(body: Credentials, current: string): string | null {
  const next = sessionHandle(body);
  return current.startsWith(COOKIE_PREFIX) && next !== current ? null : next;
}

// One refresh replay key survives a page reload: it is reserved before the
// refresh request is dispatched and removed once that refresh succeeds (or the
// session expires), so a retried refresh is recognised as the same attempt.
const IDEMPOTENCY_KEY = 'admin.idempotencyKey';
// The server rejects requests that hang forever behind a dead proxy; the
// request layer turns the abort into a retryable ApiException instead.
const REQUEST_TIMEOUT_MS = 15_000;
const HEALTH_TIMEOUT_MS = 10_000;

// Set when a mid-session refresh fails; LoginPage shows a notice from it once
// and removes it, and a fresh login or deliberate sign-out clears it too.
export const SESSION_EXPIRED_EVENT = 'admin:session-expired';
export const SESSION_EXPIRED_KEY = 'admin.sessionExpired';
// Set when the inactivity lock signs the operator out; consumed once on login.
export const IDLE_SIGNED_OUT_KEY = 'admin.idleSignedOut';

let sessionGeneration = 0;
// In-memory marker for "this tab held a session". It survives an external
// sessionStorage.clear() (unlike the token keys), letting a later 401 expire
// the shell instead of stranding it with me set but no credentials. Seed it
// from storage so a page reload that restored a session is covered too.
let hadSession = Boolean(
  safeStorageGet('session', ACCESS_KEY)
  || safeStorageGet('session', REFRESH_KEY)
  || safeStorageGet('session', PROOF_KEY),
);

function writeTokens(access: string, refresh: string) {
  safeStorageSet('session', ACCESS_KEY, access);
  if (refresh.startsWith(COOKIE_PREFIX)) {
    safeStorageRemove('session', REFRESH_KEY);
    safeStorageSet('session', PROOF_KEY, refresh.slice(COOKIE_PREFIX.length));
  } else {
    safeStorageRemove('session', PROOF_KEY);
    safeStorageSet('session', REFRESH_KEY, refresh);
  }
}

export const tokenStore = {
  get access() {
    return safeStorageGet('session', ACCESS_KEY);
  },
  get refresh() {
    const proof = safeStorageGet('session', PROOF_KEY);
    return proof ? COOKIE_PREFIX + proof : safeStorageGet('session', REFRESH_KEY);
  },
  get generation() {
    return sessionGeneration;
  },
  set(access: string, refresh: string) {
    sessionGeneration += 1;
    hadSession = true;
    clearStepUpTokens();
    safeStorageRemove('session', IDEMPOTENCY_KEY);
    // A fresh login invalidates any stale "session expired" notice.
    safeStorageRemove('session', SESSION_EXPIRED_KEY);
    writeTokens(access, refresh);
    rememberSessionBaseline();
  },
  clear() {
    sessionGeneration += 1;
    hadSession = false;
    clearStepUpTokens();
    safeStorageRemove('session', ACCESS_KEY);
    safeStorageRemove('session', PROOF_KEY);
    safeStorageRemove('session', REFRESH_KEY);
    safeStorageRemove('session', IDEMPOTENCY_KEY);
  },
};

// ---- Step-up re-authentication for dangerous admin actions ----
// A step-up token is opaque, single-use, short-lived (five minutes), and bound
// by the server to actor + purpose + access token. Only the token is cached
// (memory + sessionStorage keyed by session generation and purpose), never the
// password, TOTP, or recovery code. The cache is cleared on login/logout and
// every token is removed from the cache as soon as it is presented.
export type StepUpPurpose = 'ROLE_CHANGE' | 'USER_SUSPEND' | 'E2EE_ADMIN' | 'SOCIAL_SETTINGS' | 'CONTENT_REVEAL' | 'BOT_GOVERNANCE';
export const STEP_UP_HEADER = 'X-Admin-Step-Up';
const STEP_UP_STORAGE_PREFIX = 'admin.stepUp.';

export interface StepUpCredentials {
  password: string;
  totpCode?: string;
  recoveryCode?: string;
}

export interface StepUpGrant {
  token: string;
  expiresAt: string;
  purpose: StepUpPurpose;
  mfaRequired: boolean;
  method?: string;
}

export interface StepUpResponse {
  token: string;
  expiresAt: string;
  purpose: StepUpPurpose;
  mfaRequired: boolean;
  method?: string;
}

interface StepUpCacheEntry {
  generation: number;
  purpose: StepUpPurpose;
  token: string;
  expiresAt: number;
}

const stepUpMemory = new Map<string, StepUpCacheEntry>();

function stepUpKey(generation: number, purpose: StepUpPurpose): string {
  return `${STEP_UP_STORAGE_PREFIX}${generation}.${purpose}`;
}

function readStepUpEntry(key: string): StepUpCacheEntry | null {
  const memory = stepUpMemory.get(key);
  if (memory) return memory;
  try {
    const raw = sessionStorage.getItem(key);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as Partial<StepUpCacheEntry>;
    if (
      typeof parsed.token !== 'string' || !parsed.token
      || typeof parsed.expiresAt !== 'number' || !Number.isFinite(parsed.expiresAt)
      || typeof parsed.generation !== 'number'
      || typeof parsed.purpose !== 'string'
    ) {
      sessionStorage.removeItem(key);
      return null;
    }
    const entry: StepUpCacheEntry = {
      generation: parsed.generation,
      purpose: parsed.purpose as StepUpPurpose,
      token: parsed.token,
      expiresAt: parsed.expiresAt,
    };
    stepUpMemory.set(key, entry);
    return entry;
  } catch {
    return null;
  }
}

function removeStepUpEntry(key: string) {
  stepUpMemory.delete(key);
  try {
    sessionStorage.removeItem(key);
  } catch {
    // Storage can be unavailable in restricted contexts; memory was cleared.
  }
}

function storeStepUpToken(generation: number, purpose: StepUpPurpose, token: string, expiresAt: number) {
  const key = stepUpKey(generation, purpose);
  const entry: StepUpCacheEntry = { generation, purpose, token, expiresAt };
  stepUpMemory.set(key, entry);
  try {
    sessionStorage.setItem(key, JSON.stringify(entry));
  } catch {
    // Memory cache still covers this tab.
  }
}

export function clearStepUpTokens(): void {
  stepUpMemory.clear();
  try {
    const keys: string[] = [];
    for (let i = 0; i < sessionStorage.length; i += 1) {
      const key = sessionStorage.key(i);
      if (key && key.startsWith(STEP_UP_STORAGE_PREFIX)) keys.push(key);
    }
    for (const key of keys) sessionStorage.removeItem(key);
  } catch {
    // Ignore unavailable storage.
  }
}

function clearStepUpToken(purpose: StepUpPurpose): void {
  removeStepUpEntry(stepUpKey(sessionGeneration, purpose));
}

/** Peek at a cached, unexpired step-up token for the current session generation. */
export function cachedStepUpToken(purpose: StepUpPurpose): string | null {
  const key = stepUpKey(sessionGeneration, purpose);
  const entry = readStepUpEntry(key);
  if (!entry || entry.generation !== sessionGeneration || entry.purpose !== purpose) return null;
  if (!entry.token || entry.expiresAt <= Date.now()) return null;
  return entry.token;
}

function takeValidStepUpToken(purpose: StepUpPurpose): string | null {
  const key = stepUpKey(sessionGeneration, purpose);
  const entry = readStepUpEntry(key);
  removeStepUpEntry(key);
  if (!entry || entry.generation !== sessionGeneration || entry.purpose !== purpose) return null;
  if (!entry.token || entry.expiresAt <= Date.now()) return null;
  return entry.token;
}

function normalizeAdminPath(path: string): string {
  const clean = path.split('?')[0].split('#')[0].replace(/\/+$/, '');
  return clean.startsWith('/api/v1/') ? clean.slice('/api/v1'.length) : clean;
}

/**
 * Map a request method + path to the server's step-up purpose. Mirrors the
 * controllers that call AdminStepUpService.require; unknown paths return null
 * and never prompt.
 */
export function stepUpPurposeFor(method: string, path: string): StepUpPurpose | null {
  const m = method.toUpperCase();
  const p = normalizeAdminPath(path);
  if (m === 'PATCH' && /^\/admin\/users\/[^/]+\/role$/.test(p)) return 'ROLE_CHANGE';
  if (m === 'POST' && /^\/admin\/users\/[^/]+\/suspend$/.test(p)) return 'USER_SUSPEND';
  // Bulk suspension escalates to the same fresh re-auth when any target is a
  // staff account; other bulk actions never require step-up on the server.
  if (m === 'POST' && p === '/admin/users/bulk') return 'USER_SUSPEND';
  if (m === 'PATCH' && p === '/admin/e2ee/settings') return 'E2EE_ADMIN';
  if (
    m === 'POST'
    && /^\/admin\/e2ee\/(conversations\/[^/]+\/disable|devices\/[^/]+\/revoke|users\/[^/]+\/revoke-all)$/.test(p)
  ) {
    return 'E2EE_ADMIN';
  }
  if (m === 'PATCH' && p === '/admin/social/settings/flags') return 'SOCIAL_SETTINGS';
  if (
    m === 'POST'
    && /^\/admin\/social\/settings\/announcement\/(publish|unpublish)$/.test(p)
  ) {
    return 'SOCIAL_SETTINGS';
  }
  if (m === 'POST' && p === '/admin/social/settings/email-broadcasts/release') {
    return 'SOCIAL_SETTINGS';
  }
  if (m === 'POST' && /^\/admin\/bots\/[^/]+\/(disable|enable|revoke-credentials)$/.test(p)) {
    return 'BOT_GOVERNANCE';
  }
  if (
    m === 'POST'
    && (
      /^\/admin\/alerts\/[^/]+\/reveal$/.test(p)
      || /^\/admin\/users\/[^/]+\/messages\/[^/]+\/reveal$/.test(p)
      || /^\/admin\/feed\/reports\/[^/]+\/video$/.test(p)
      || /^\/admin\/reports\/[^/]+\/evidence$/.test(p)
    )
  ) {
    return 'CONTENT_REVEAL';
  }
  return null;
}

export interface StepUpPromptRequest {
  purpose: StepUpPurpose;
  verify: (credentials: StepUpCredentials) => Promise<StepUpGrant>;
  verifyPasskey?: () => Promise<StepUpGrant>;
  signal?: AbortSignal;
}
export type StepUpPromptHandler = (request: StepUpPromptRequest) => Promise<StepUpGrant | null>;

let stepUpPromptHandler: StepUpPromptHandler | null = null;
let stepUpPromptChain: Promise<unknown> = Promise.resolve();

/** Register the global modal host. Returns an unregister callback. */
export function setStepUpPromptHandler(handler: StepUpPromptHandler | null): () => void {
  stepUpPromptHandler = handler;
  return () => {
    if (stepUpPromptHandler === handler) stepUpPromptHandler = null;
  };
}

/** Serialize prompts so concurrent 428 responses never stack dialogs. */
function promptForStepUp(request: StepUpPromptRequest): Promise<StepUpGrant | null> {
  const invoke = () => {
    const handler = stepUpPromptHandler;
    return handler ? handler(request) : Promise.resolve(null);
  };
  const run = stepUpPromptChain.then(invoke, invoke);
  stepUpPromptChain = run.then(() => undefined, () => undefined);
  return run;
}

/**
 * Explicit step-up helper: verifies the current password (+ TOTP or recovery
 * code when MFA is confirmed), caches the single-use grant, and returns it.
 * Callers that only need the grant for the next mapped request can rely on
 * the api wrapper picking it up from the cache automatically.
 */
export async function requestAdminStepUp(
  purpose: StepUpPurpose,
  credentials: StepUpCredentials,
  options: { signal?: AbortSignal } = {},
): Promise<StepUpGrant> {
  if (!tokenStore.access) {
    throw new ApiException(401, 'UNAUTHORIZED', 'Authentication required');
  }
  const body: Record<string, string> = { purpose, password: credentials.password };
  const totp = credentials.totpCode?.trim();
  const recovery = credentials.recoveryCode?.trim();
  if (totp) body.totpCode = totp;
  if (recovery) body.recoveryCode = recovery;
  const response = await api<unknown>('/api/v1/admin/step-up', {
    method: 'POST',
    body,
    noStore: true,
    signal: options.signal,
    verifyAuthority: false,
  });
  return parseStepUpGrant(purpose, response);
}

function parseStepUpGrant(purpose: StepUpPurpose, response: unknown): StepUpGrant {
  if (typeof response !== 'object' || response === null) {
    throw new ApiException(502, 'MALFORMED_RESPONSE', 'Unexpected step-up response');
  }
  const raw = response as Record<string, unknown>;
  const token = typeof raw.token === 'string' ? raw.token : '';
  const expiresRaw = raw.expiresAt;
  const expiresAtMs = typeof expiresRaw === 'number'
    ? expiresRaw
    : typeof expiresRaw === 'string' ? Date.parse(expiresRaw) : Number.NaN;
  if (!token || !Number.isFinite(expiresAtMs)) {
    throw new ApiException(502, 'MALFORMED_RESPONSE', 'Unexpected step-up response');
  }
  const generation = sessionGeneration;
  storeStepUpToken(generation, purpose, token, expiresAtMs);
  const method = typeof raw.method === 'string' && raw.method ? raw.method : undefined;
  return {
    token,
    expiresAt: typeof expiresRaw === 'string' ? expiresRaw : new Date(expiresAtMs).toISOString(),
    purpose,
    mfaRequired: raw.mfaRequired === true,
    ...(method ? { method } : {}),
  };
}

/**
 * Verify step-up with an enrolled staff passkey: request assertion options,
 * run navigator.credentials.get, verify the signed assertion, and cache the
 * returned single-use grant exactly like the password path.
 */
export async function requestPasskeyStepUp(
  purpose: StepUpPurpose,
  options: { signal?: AbortSignal } = {},
): Promise<StepUpGrant> {
  if (!isWebAuthnSupported()) {
    throw new WebAuthnClientError('unsupported');
  }
  if (!tokenStore.access) {
    throw new ApiException(401, 'UNAUTHORIZED', 'Authentication required');
  }
  const generation = sessionGeneration;
  const serverOptions = await getPasskeyStepUpOptions(purpose, options);
  const publicKey = toRequestOptions(serverOptions);
  let credential: Credential | null;
  try {
    credential = await navigator.credentials.get({
      publicKey,
      ...(options.signal ? { signal: options.signal } : {}),
    });
  } catch (err) {
    throw mapWebAuthnError(err);
  }
  if (!credential || credential.type !== 'public-key') {
    throw new WebAuthnClientError('failed');
  }
  const assertion = serializeAssertionCredential(credential as PublicKeyCredential);
  const response = await verifyPasskeyStepUp(purpose, assertion, options);
  requireCurrentSession(generation);
  return parseStepUpGrant(purpose, response);
}

export function requireCurrentSession(generation: number) {
  if (generation !== sessionGeneration) {
    throw new ApiException(0, 'ABORTED', 'The request was cancelled');
  }
}

// FNV-1a over the refresh token: enough to bind a reserved replay key to the
// exact refresh it was minted for without storing a second copy of the token.
function refreshHash(token: string): string {
  let hash = 0x811c9dc5;
  for (let i = 0; i < token.length; i += 1) {
    hash ^= token.charCodeAt(i);
    hash = Math.imul(hash, 0x01000193);
  }
  return (hash >>> 0).toString(16);
}

const UUID_V4_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

function newUuidV4(): string | null {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  if (typeof crypto === 'undefined' || typeof crypto.getRandomValues !== 'function') {
    return null;
  }
  const bytes = new Uint8Array(16);
  crypto.getRandomValues(bytes);
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

function idempotencyKeyFor(refresh: string): string | null {
  const stored = safeStorageGet('session', IDEMPOTENCY_KEY);
  if (stored) {
    try {
      const saved = JSON.parse(stored) as { key?: string; refreshHash?: string };
      if (saved.key && UUID_V4_PATTERN.test(saved.key) && saved.refreshHash === refreshHash(refresh)) {
        return saved.key;
      }
    } catch {
      // A corrupt entry is replaced by a fresh reservation below.
    }
  }
  // randomUUID exists only in secure contexts; getRandomValues still yields a
  // canonical UUIDv4 on plain-HTTP LAN deployments. Without either, omit the
  // header rather than sending a non-UUID the server would reject with 400.
  const key = newUuidV4();
  if (!key) {
    safeStorageRemove('session', IDEMPOTENCY_KEY);
    return null;
  }
  safeStorageSet(
    'session',
    IDEMPOTENCY_KEY,
    JSON.stringify({ key, refreshHash: refreshHash(refresh) }),
  );
  return key;
}

async function parseError(res: Response): Promise<ApiException> {
  const readRetryDelay = (value: unknown): number | undefined => {
    if (typeof value === 'string' && /^\d+$/.test(value)) value = Number(value);
    return typeof value === 'number' && Number.isSafeInteger(value) && value > 0 ? value : undefined;
  };
  const retryHeader = res.status === 429 ? readRetryDelay(res.headers.get('Retry-After')) : undefined;
  try {
    const body = await res.json();
    const err = body?.error;
    const retryDelay = res.status === 429 ? readRetryDelay(err?.details?.retryAfterSeconds) : undefined;
    const details = err?.details && typeof err.details === 'object' && !Array.isArray(err.details)
      ? (err.details as Record<string, unknown>)
      : undefined;
    return new ApiException(
      res.status,
      err?.code ?? 'UNKNOWN',
      err?.message ?? res.statusText,
      retryDelay ?? retryHeader,
      details,
    );
  } catch {
    return new ApiException(res.status, 'UNKNOWN', res.statusText, retryHeader);
  }
}

type RefreshOutcome = 'ok' | 'expired' | 'transient';
let refreshing: { generation: number; result: Promise<RefreshOutcome> } | null = null;

// A failed refresh means the session is gone, not merely one bad request:
// clear the tokens and notify the app shell (auth.tsx drops to /login;
// LoginPage reads the flag and shows a notice).
function expireSession(generation: number) {
  if (generation !== sessionGeneration) return;
  tokenStore.clear();
  safeStorageSet('session', SESSION_EXPIRED_KEY, '1');
  window.dispatchEvent(new CustomEvent(SESSION_EXPIRED_EVENT));
  broadcastSessionEnd('expired');
}

async function tryRefresh(generation: number): Promise<RefreshOutcome> {
  if (generation !== sessionGeneration) return 'expired';
  if (refreshing?.generation === generation) return refreshing.result;
  const refresh = tokenStore.refresh;
  if (!refresh) {
    // A session may have existed in memory before storage was cleared, or the
    // access token alone may remain; either way the authenticated shell must
    // expire rather than staying mounted through repeated 401s.
    if (hadSession || tokenStore.access) {
      expireSession(generation);
    }
    return 'expired';
  }
  // Reserve before dispatch: a reload mid-flight reuses this key instead of
  // letting the server treat the retried refresh as a new attempt.
  const idempotencyKey = idempotencyKeyFor(refresh);
  const rotate = async (): Promise<RefreshOutcome> => {
    if (generation !== sessionGeneration) return 'expired';
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);
    try {
      const headers: Record<string, string> = { 'Content-Type': 'application/json' };
      if (idempotencyKey) headers['Idempotency-Key'] = idempotencyKey;
      const res = await fetch(`${API_BASE}/api/v1/auth/refresh`, {
        method: 'POST',
        headers,
        ...refreshOptions(refresh),
        body: JSON.stringify({ refreshToken: refresh }),
        signal: controller.signal,
      });
      if (!res.ok) {
        // Terminal refusals (expired/reused/invalid refresh, or 409
        // REFRESH_RECOVERY_UNAVAILABLE after the replay window) end the
        // session. Treating 409 as transient would retry the same dead
        // idempotency key forever. 408/429/5xx stay retryable.
        if ((res.status >= 400 && res.status < 500)
            && res.status !== 408 && res.status !== 429) {
          expireSession(generation);
          return 'expired';
        }
        return 'transient';
      }
      if (generation !== sessionGeneration) return 'expired';
      const body = await res.json();
      if (generation !== sessionGeneration) return 'expired';
      // Rotation preserves the account binding of requests already in flight.
      const next = rotatedHandle(body, refresh);
      if (!next) {
        expireSession(generation);
        return 'expired';
      }
      writeTokens(body.accessToken, next);
      // The attempt is answered; a later 401 mints its own key.
      safeStorageRemove('session', IDEMPOTENCY_KEY);
      return 'ok';
    } catch {
      return 'transient';
    } finally {
      clearTimeout(timer);
      if (refreshing?.generation === generation) refreshing = null;
    }
  };
  const result = refresh.startsWith(COOKIE_PREFIX) ? withBrowserSession(rotate) : rotate();
  refreshing = { generation, result };
  return result;
}

function timeoutFor(path: string): number {
  return path.startsWith('/api/v1/admin/overview') || path.startsWith('/api/v1/admin/system/health')
    ? HEALTH_TIMEOUT_MS
    : REQUEST_TIMEOUT_MS;
}

export interface ApiOptions {
  method?: string;
  body?: unknown;
  auth?: boolean;
  asBlob?: boolean;
  /** Opt out of the browser HTTP cache for sensitive staff-only reads. */
  noStore?: boolean;
  signal?: AbortSignal;
  /** Internal: set false on the authority probe itself to avoid recursion. */
  verifyAuthority?: boolean;
  /** Explicit single-use step-up token (otherwise a cached token is attached). */
  stepUpToken?: string;
}

/**
 * A 403 NOT_ADMIN on an authenticated request might mean the operator's role
 * was changed or removed mid-session. Re-check `/me` once (shared across
 * concurrent failures); if the caller is still staff keep the original
 * rejection so admin-only surfaces show their normal permission error, and if
 * they are no longer staff expire the session so the app routes to login.
 */
let authorityProbe: { generation: number; promise: Promise<void> } | null = null;

async function verifyStaffAuthority(generation: number): Promise<void> {
  if (generation !== sessionGeneration) return;
  if (authorityProbe && authorityProbe.generation === generation) {
    await authorityProbe.promise;
    return;
  }
  const probe = (async () => {
    try {
      const me = await api<MeResponse>('/api/v1/admin/me', { verifyAuthority: false });
      if (generation !== sessionGeneration) return;
      if (!me || !isStaffRole(me.role)) {
        expireSession(generation);
      }
    } catch (err) {
      if (generation !== sessionGeneration) return;
      if (err instanceof ApiException && (err.status === 401 || err.status === 403)) {
        expireSession(generation);
      }
    } finally {
      if (authorityProbe?.generation === generation) authorityProbe = null;
    }
  })();
  authorityProbe = { generation, promise: probe };
  await probe;
}

// Re-auth endpoints answer 401 WRONG_PASSWORD for a mistyped current password.
// That is a request-level business failure, not an expired access token: it
// must not rotate the refresh lineage or expire the operator's other tabs.
const BUSINESS_401_CODES = new Set(['WRONG_PASSWORD']);

function mayReturnWrongPassword(method: string, path: string): boolean {
  const clean = path.split('?')[0];
  if (method === 'POST') {
    return clean === '/api/v1/admin/step-up' || clean === '/api/v1/admin/mfa/totp/disable';
  }
  return method === 'DELETE' && /^\/api\/v1\/admin\/mfa\/passkeys\/[^/]+$/.test(clean);
}

async function readBusinessAuthFailure(res: Response): Promise<ApiException | null> {
  try {
    const body = await res.clone().json();
    const code = body?.error?.code;
    if (typeof code === 'string' && BUSINESS_401_CODES.has(code)) {
      return await parseError(res);
    }
  } catch {
    // Unreadable/absent envelope: fall through to the normal refresh path.
  }
  return null;
}

export async function api<T>(path: string, options: ApiOptions = {}): Promise<T> {
  if (options.auth === false || options.verifyAuthority === false) {
    return apiRequest<T>(path, options);
  }
  const generation = sessionGeneration;
  try {
    return await apiRequest<T>(path, options);
  } catch (err) {
    if (err instanceof ApiException && err.status === 403 && err.code === 'NOT_ADMIN') {
      await verifyStaffAuthority(generation);
    }
    throw err;
  }
}

async function apiRequest<T>(
  path: string,
  options: ApiOptions = {},
): Promise<T> {
  const {
    method = 'GET', body, auth = true, asBlob = false, noStore = false, signal, stepUpToken,
  } = options;
  const generation = auth ? sessionGeneration : null;
  const purpose = auth && generation !== null ? stepUpPurposeFor(method, path) : null;
  // Attach a cached/explicit step-up token up front; taking it consumes the
  // cache entry so the single-use token can never be replayed by this client.
  const initialStepUpToken = stepUpToken ?? (purpose ? takeValidStepUpToken(purpose) ?? undefined : undefined);
  const callerAborted = () => Boolean(signal?.aborted);
  const executeFetchWithBody = async <R>(
    readBody: (res: Response) => Promise<R>,
    allowRefreshShortcut = false,
    extraHeaders: Record<string, string> = {},
  ): Promise<{ res: Response; data: R | undefined }> => {
    const controller = new AbortController();
    // Bind a caller-supplied signal to this attempt's controller: aborting either
    // one stops both headers and body streaming, and an already-aborted caller signal aborts now.
    const onCallerAbort = () => controller.abort();
    if (signal) {
      if (signal.aborted) {
        controller.abort();
      } else {
        signal.addEventListener('abort', onCallerAbort);
      }
    }
    const timer = setTimeout(() => controller.abort(), timeoutFor(path));
    try {
      const protectedLogin = path === '/api/v1/auth/login' && location.protocol === 'https:';
      const attemptRes = await fetch(`${API_BASE}${path}`, {
        method,
        headers: {
          ...extraHeaders,
          ...(protectedLogin ? { 'X-NexaChat-Admin-Session': 'protected' } : {}),
          ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
          ...(auth && tokenStore.access ? { Authorization: `Bearer ${tokenStore.access}` } : {}),
        },
        ...(protectedLogin ? { credentials: 'include' as const, redirect: 'error' as const } : {}),
        body: body !== undefined ? JSON.stringify(body) : undefined,
        signal: controller.signal,
        // Media responses are personal staff content: never cached, never
        // credentialed cross-origin, never followed through a redirect.
        ...(asBlob
          ? { cache: 'no-store' as RequestCache, credentials: 'omit' as RequestCredentials, redirect: 'error' as RequestRedirect }
          : noStore
            ? { cache: 'no-store' as RequestCache }
            : {}),
      });
      // Return 401 without reading body only when initial attempt may trigger auth-refresh retry.
      if (allowRefreshShortcut && attemptRes.status === 401 && generation !== null) {
        return { res: attemptRes, data: undefined };
      }
      const data = await readBody(attemptRes);
      return { res: attemptRes, data };
    } catch (err) {
      if (controller.signal.aborted) {
        if (callerAborted()) {
          throw new ApiException(0, 'ABORTED', 'The request was cancelled');
        }
        throw new ApiException(0, 'TIMEOUT', 'The request timed out');
      }
      throw err;
    } finally {
      clearTimeout(timer);
      if (signal) signal.removeEventListener('abort', onCallerAbort);
    }
  };

  const readAttempt = async (attemptRes: Response): Promise<T | undefined> => {
    if (generation !== null) requireCurrentSession(generation);
    if (!attemptRes.ok) throw await parseError(attemptRes);
    if (attemptRes.status === 204) return undefined as T;
    const value = await (asBlob ? attemptRes.blob() : attemptRes.text());
    if (generation !== null) requireCurrentSession(generation);
    if (typeof value !== 'string') return value as T;
    return (value ? JSON.parse(value) : undefined) as T;
  };

  const retryWithStepUp = async (): Promise<T> => {
    if (purpose === null || generation === null) {
      throw new ApiException(428, 'STEP_UP_REQUIRED', 'Step-up authentication required or expired');
    }
    // A 428 means any cached token for this purpose was rejected or expired.
    clearStepUpToken(purpose);
    if (!stepUpPromptHandler) {
      // No UI host is mounted (non-UI caller): surface the original condition.
      throw new ApiException(428, 'STEP_UP_REQUIRED', 'Step-up authentication required or expired');
    }
    let grant: StepUpGrant | null = null;
    try {
      grant = await promptForStepUp({
        purpose,
        signal,
        verify: (credentials) => requestAdminStepUp(purpose, credentials),
        verifyPasskey: () => requestPasskeyStepUp(purpose),
      });
    } catch (err) {
      if (err instanceof ApiException && (err.status === 401 || err.status === 403)) throw err;
      grant = null;
    }
    if (callerAborted()) throw new ApiException(0, 'ABORTED', 'The request was cancelled');
    if (!grant) throw new ApiException(428, 'STEP_UP_CANCELLED', 'Step-up verification was cancelled');
    requireCurrentSession(generation);
    // requestAdminStepUp cached the token; consume it now so it is presented
    // exactly once and never reused even if the retry fails.
    const token = takeValidStepUpToken(purpose) ?? grant.token;
    try {
      const retried = await executeFetchWithBody(
        readAttempt,
        false,
        { [STEP_UP_HEADER]: token },
      );
      return retried.data as T;
    } finally {
      clearStepUpToken(purpose);
    }
  };

  let attempt: { res: Response; data: T | undefined };
  try {
    attempt = await executeFetchWithBody(
      readAttempt,
      generation !== null,
      initialStepUpToken ? { [STEP_UP_HEADER]: initialStepUpToken } : {},
    );
    if (generation !== null) requireCurrentSession(generation);
    // A caller abort must never start a refresh or a retry.
    if (attempt.res.status === 401 && generation !== null && !callerAborted()) {
      if (mayReturnWrongPassword(method, path)) {
        const businessFailure = await readBusinessAuthFailure(attempt.res);
        if (businessFailure) throw businessFailure;
        if (callerAborted()) throw new ApiException(0, 'ABORTED', 'The request was cancelled');
      }
      const refreshed = await tryRefresh(generation);
      if (refreshed === 'ok') {
        if (callerAborted()) throw new ApiException(0, 'ABORTED', 'The request was cancelled');
        requireCurrentSession(generation);
        attempt = await executeFetchWithBody(async (retryRes) => {
          try {
            // Read (and parse) the retry response first: the 401 error body
            // must be consumed while generation is still current. Expiring
            // first would bump the generation and turn the parsed error into
            // ABORTED, losing the server envelope and the logout rollback.
            return await readAttempt(retryRes);
          } catch (err) {
            const businessAuthFailure = err instanceof ApiException
              && err.status === 401
              && BUSINESS_401_CODES.has(err.code);
            if (retryRes.status === 401 && generation !== null && !businessAuthFailure) {
              expireSession(generation);
            }
            throw err;
          }
        }, false);
        requireCurrentSession(generation);
      } else if (refreshed === 'transient') {
        throw new ApiException(503, 'TRANSIENT_REFRESH_FAILED', 'Unable to verify session; please retry');
      }
    }
    if (attempt.res.status === 401 && !attempt.res.ok) {
      throw await parseError(attempt.res);
    }
  } catch (err) {
    if (
      err instanceof ApiException
      && err.status === 428
      && err.code === 'STEP_UP_REQUIRED'
      && purpose !== null
      && generation !== null
      && !callerAborted()
    ) {
      return retryWithStepUp();
    }
    throw err;
  }
  return attempt.data as T;
}

/**
 * Ask the server to revoke the refresh-token lineage and report whether it
 * confirmed the revocation. Sign-out awaits this so an unconfirmed logout can
 * be surfaced instead of silently leaving a live session server-side.
 */
export async function revokeSession(
  refreshToken: string | null,
  accessToken: string | null,
): Promise<boolean> {
  if (!refreshToken) return true;
  if (typeof fetch !== 'function') return false;
  const revoke = () => sendRevocation(refreshToken, accessToken);
  return refreshToken.startsWith(COOKIE_PREFIX) ? withBrowserSession(revoke).catch(() => false) : revoke();
}

async function sendRevocation(refreshToken: string, accessToken: string | null): Promise<boolean> {
  // Bound the whole revocation (logout, optional refresh, retried logout) so a
  // dead network cannot keep sign-out waiting forever and hide the
  // unconfirmed-revocation warning.
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);
  const sendLogout = (token: string | null, refresh: string) => {
    const headers: Record<string, string> = { 'Content-Type': 'application/json' };
    if (token) headers.Authorization = `Bearer ${token}`;
    return fetch(`${API_BASE}/api/v1/auth/logout`, {
      method: 'POST',
      headers,
      ...refreshOptions(refresh),
      body: JSON.stringify({ refreshToken: refresh }),
      keepalive: true,
      signal: controller.signal,
    });
  };
  try {
    const res = await sendLogout(accessToken, refreshToken);
    if (res.ok) return true;
    if (res.status !== 401) return false;
    const refreshed = await fetch(`${API_BASE}/api/v1/auth/refresh`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      ...refreshOptions(refreshToken),
      body: JSON.stringify({ refreshToken }),
      // Keep the refresh alive across tab close: the rotated lineage must be
      // revocable by the logout below even if the page is unloaded mid-flight.
      keepalive: true,
      signal: controller.signal,
    });
    if (!refreshed.ok) return false;
    const body = (await refreshed.json()) as Credentials;
    const next = rotatedHandle(body, refreshToken);
    if (next) {
      const retried = await sendLogout(body.accessToken, next);
      return retried.ok;
    }
    return false;
  } catch {
    // Local sign-out still proceeds; the caller reports the unconfirmed revoke.
    return false;
  } finally {
    clearTimeout(timer);
  }
}

export async function login(identifier: string, password: string) {
  const generation = sessionGeneration;
  return withBrowserSession(() => signIn(generation, identifier, password));
}

async function signIn(generation: number, identifier: string, password: string) {
  requireCurrentSession(generation);
  const body = await api<Credentials & {
    user: { id: string };
  }>('/api/v1/auth/login', {
    method: 'POST',
    body: { identifier, password },
    auth: false,
  });
  requireCurrentSession(generation);
  const handle = sessionHandle(body);
  if (!handle) throw new ApiException(401, 'UNAUTHORIZED', 'Invalid session');
  tokenStore.set(body.accessToken, handle);
  return body;
}

export interface Page<T> {
  items: T[];
  page: number;
  size: number;
  total: number;
  hasMore: boolean;
}

export interface UserSummary {
  id: string;
  phone: string | null;
  displayName: string | null;
  avatarUrl: string | null;
  email: string | null;
  role: string;
  suspendedAt: string | null;
  suspendedReason: string | null;
  createdAt: string;
  lastSeenAt: string | null;
  deletedAt: string | null;
}

export interface UserDetail {
  user: UserSummary;
  deviceCount: number;
  e2eeDeviceCount?: number;
  sessionCount: number;
  conversationCount: number;
  alertCount: number;
}

export interface AlertSummary {
  id: string;
  messageId: string;
  conversationId: string;
  senderId: string;
  messageSeq: number;
  category: string;
  severity: string;
  ruleNames: string[];
  snippet: string | null;
  snippetTombstoned: boolean;
  status: string;
  assigneeId: string | null;
  escalated: boolean;
  dryRun: boolean;
  createdAt: string;
  resolutionReason?: string | null;
  assignmentRevision?: number;
  assigneeName?: string | null;
}

export interface AlertNote {
  id: number;
  alertId: string;
  authorId: string;
  authorName?: string | null;
  body: string;
  createdAt: string;
}

export interface AlertDetail {
  alert: AlertSummary;
  notes: AlertNote[];
  senderDisplayName: string | null;
}

export interface RevealedMessage {
  id: string;
  seq: number;
  senderId: string;
  content: string | null;
  createdAt: string;
}

export interface AlertRule {
  id: string;
  name: string;
  category: string;
  severity: string;
  patternType: string;
  pattern: string | null;
  locale: string;
  builtIn: boolean;
  enabled: boolean;
  description: string | null;
}

export interface AuditEntry {
  id: number;
  actorId: string;
  actorName?: string | null;
  actorRole: string;
  action: string;
  targetType: string;
  targetId: string | null;
  reason: string | null;
  detail: Record<string, unknown> | null;
  ip: string | null;
  createdAt: string;
}

/** Staff moderation notice shown to a user, with read/delivery state. */
export interface AdminNotice {
  id: string;
  kind: string;
  body: string;
  alertId: string | null;
  createdBy: string | null;
  createdByName: string | null;
  createdAt: string;
  readAt: string | null;
  /** ACCOUNT | MESSAGE for structured warnings, LEGACY for older rows. */
  category?: string;
  /** True when the operator supplied the user-facing message text. */
  custom?: boolean;
}

/** Push-notification device registration metadata; never includes tokens. */
export interface AdminUserDevice {
  id: string;
  platform: string;
  deviceLabel: string | null;
  createdAt: string | null;
  updatedAt: string | null;
  lastUsedAt: string | null;
}

export function adminUserDevicesPath(userId: string): string {
  return `/api/v1/admin/users/${encodeURIComponent(userId)}/devices`;
}

export function adminUserDeviceRevokePath(userId: string, deviceId: string): string {
  return `/api/v1/admin/users/${encodeURIComponent(userId)}/devices/${encodeURIComponent(deviceId)}/revoke`;
}

/** Active refresh-token session metadata (never contains token material). */
export interface ActiveSession {
  id: string;
  deviceLabel: string | null;
  createdAt: string;
  expiresAt: string;
}

export interface Overview {
  kpis: {
    registrationsToday: number;
    dau: number;
    wau: number;
    messagesToday: number;
    activeCalls: number;
    databaseBytes: number;
    uploadsBytes: number;
    pendingAlerts: number;
    errorRate: number;
    queue: {
      depth: number;
      dropped: number;
      scanned: number;
      alertsCreated: number;
      enabled: boolean;
      dryRun: boolean;
    };
    contentSafetyQueue?: {
      depth: number;
      dropped: number;
      scanned: number;
      signalsChanged: number;
      failures: number;
      enabled: boolean;
      dryRun: boolean;
    };
    /** Operator workload KPIs added alongside the legacy alert count. */
    openSafetyReports?: number;
    openFeedReports?: number;
    overdueReports?: number;
    activeContentSignals?: number;
    activeSafetySignals?: number;
  };
  days: number;
  series: { date: string; registrations: number; messages: number }[];
  generatedAt: string;
}

export interface SystemHealth {
  status: string;
  checkedAt: string;
  uptimeSeconds: number;
  app?: {
    name: string;
    version: string | null;
    build: string | null;
  };
  storage?: {
    provider: string;
    status: string;
    detail: string;
    usableMiB: number | null;
  };
  alertQueue?: {
    depth: number;
    dropped: number;
    scanned: number;
    alertsCreated: number;
    optOutSkips: number;
    failures: number;
    enabled: boolean;
    dryRun: boolean;
  };
  contentSafetyQueue?: {
    depth: number;
    dropped: number;
    scanned: number;
    signalsChanged: number;
    failures: number;
    enabled: boolean;
    dryRun: boolean;
  };
  services: { name: string; status: string; detail: string }[];
}

/** Count-only RAG snapshot mirrored by /api/v1/admin/rag/stats. */
export interface RagStatsSnapshot {
  requests: number;
  cacheHits: number;
  notFound: number;
  extractive: number;
  llmCalls: number;
  llmFallbackCalls: number;
  llmFailures: number;
  llmBulkheadRejections: number;
  inputChars: number;
  meanInputChars: number;
  embeddingCalls: number;
  embeddingFailures: number;
  indexedMessages: number;
  promptTokens: number;
  completionTokens: number;
  totalTokens: number;
  totalLatencyMs: number;
  meanLatencyMs: number;
  totalChunksRetrieved: number;
  meanChunksRetrieved: number;
  providerFirstRequests: number;
  providerFirstRejected: number;
  providerFirstAbstained: number;
  providerFirstGroundingRejected: number;
  providerFirstDegraded: number;
  promptInjectionBlocked: number;
  queryExpansionCalls: number;
  queryExpansionFailures: number;
}

export interface MeResponse {
  userId: string;
  role: string;
  displayName: string | null;
  /** Optional server-provided session deadline (ISO string or epoch). */
  expiresAt?: string | number | null;
}

export type FeedReportStatus = 'OPEN' | 'REVIEWED' | 'DISMISSED';
export type FeedTargetType = 'POST' | 'COMMENT' | 'NOTE';
export type FeedTargetState = 'VISIBLE' | 'HIDDEN' | 'DELETED';
export type FeedContentFilter = 'ALL' | FeedTargetType | 'SHORT_VIDEO';

export interface FeedAssignee {
  userId: string;
  displayName: string | null;
  role: 'ADMIN' | 'MODERATOR';
}

export interface FeedReport {
  id: string;
  targetType: FeedTargetType;
  targetId: string;
  reason: string;
  details: string | null;
  messageSnapshot: string | null;
  status: FeedReportStatus;
  createdAt: string;
  reporterId: string;
  reporterName: string | null;
  authorId: string | null;
  authorName: string | null;
  targetBody: string | null;
  targetDeleted: boolean;
  targetHidden: boolean;
  targetCreatedAt: string | null;
  // Optional for older API responses that predate the flag.
  targetHasVideo?: boolean;
  shortVideo?: boolean;
  targetChanged?: boolean;
  assigneeId?: string | null;
  assigneeName?: string | null;
  assignmentRevision?: number;
  resolvedBy?: string | null;
  resolvedByName?: string | null;
  resolvedAt?: string | null;
  resolutionReason?: string | null;
  resolutionRevision?: number;
  updatedAt?: string | null;
  overdue?: boolean;
  slaDueAt?: string | null;
  hiddenBy?: string | null;
  hiddenByName?: string | null;
  hiddenAt?: string | null;
  hiddenReason?: string | null;
}

export interface SocialAnnouncement {
  titleVi: string;
  bodyVi: string;
  titleEn: string;
  bodyEn: string;
}

export interface SocialAdminState {
  revision: number;
  webEnabled: boolean;
  videoUploadsEnabled: boolean;
  shortVideosVisible?: boolean;
  draft: SocialAnnouncement | null;
  published: SocialAnnouncement | null;
  publishedAt: string | null;
}

export type EmailCategory = 'IMPORTANT' | 'APP_UPDATE' | 'SECURITY';

export interface AppUpdateInfo {
  latestVersionCode: number;
  latestVersionName: string;
  minSupportedVersionCode: number;
  releasedAt: string;
  gracePeriodDays: number;
  apkUrl: string;
  sha256: string;
  releaseNotes: string;
}

export interface MailBroadcastEntry {
  id: string;
  sourceType: 'APP_RELEASE_AUTO' | 'APP_RELEASE_ADMIN' | 'ANNOUNCEMENT' | 'TEST_SEND' | string;
  releaseKey: string;
  category: EmailCategory | string;
  versionCode: number | null;
  versionName: string | null;
  status: 'IN_PROGRESS' | 'COMPLETED' | 'PARTIAL' | 'FAILED' | 'SKIPPED' | string;
  totalCount: number;
  sentCount: number;
  failedCount: number;
  skippedCount: number;
  startedAt: string;
  completedAt: string | null;
}

export interface EmailBroadcastStatus {
  mailAvailable: boolean;
  autoReleaseEmailEnabled: boolean;
  eligibleRecipientCount: number;
  emailAnnouncedVersionCode: number;
  emailAnnouncedAt: string | null;
  currentAppUpdate: AppUpdateInfo | null;
  history: MailBroadcastEntry[];
}

export interface TestEmailResult {
  sent: boolean;
  category: string;
}

export interface ReleaseBroadcastResult {
  accepted: boolean;
  versionCode: number;
  versionName: string;
  alreadyAnnounced: boolean;
}

export interface E2eePolicy {
  revision: number;
  activationEnabled: boolean;
  activationOverride: boolean | null;
  envActivationDefault: boolean;
  requireV2: boolean;
  settingsUiEnabled: boolean;
  settingsUiOverride: boolean | null;
  maxActiveDevices: number;
  updatedBy: string | null;
  updatedAt: string | null;
  updatedReason?: string | null;
}

export interface E2eeOverviewStats {
  activeDevices: number;
  v2CapableDevices: number;
  revokedDevices: number;
  usersWithActiveDevice: number;
  enabledConversations: number;
  v2Conversations: number;
  v1Conversations: number;
  overCapUsers: number;
}

export interface E2eeAdminSnapshot {
  settings: E2eePolicy;
  overview: E2eeOverviewStats;
}

export interface E2eeDeviceMetadata {
  id: string;
  userId: string;
  fingerprint: string;
  signingKeyFingerprint: string | null;
  supportsV2: boolean;
  createdAt: string | null;
  revokedAt: string | null;
  revokedBy?: string | null;
  revokeReason?: string | null;
}

export interface E2eeDeviceRosterEntry {
  id: string;
  userId: string;
  userName: string | null;
  fingerprint: string;
  signingKeyFingerprint: string | null;
  supportsV2: boolean;
  createdAt: string | null;
  revokedAt: string | null;
  revokedBy?: string | null;
  revokeReason?: string | null;
}

/** Safe public device metadata for an over-cap user (never key material). */
export interface E2eeOverCapDevice {
  id: string;
  fingerprint: string;
  signingKeyFingerprint: string | null;
  supportsV2: boolean;
  createdAt: string | null;
}

export interface E2eeOverCapUser {
  userId: string;
  userName: string | null;
  activeDeviceCount: number;
  overBy: number;
  devices: E2eeOverCapDevice[];
}

export interface E2eeOverCapPage {
  maxActiveDevices: number;
  items: E2eeOverCapUser[];
  page: number;
  size: number;
  total: number;
  hasMore: boolean;
}

export interface E2eePolicyHistoryEntry {
  id: number;
  revision: number;
  actorId: string | null;
  actorName: string | null;
  actorRole: string | null;
  before: Record<string, unknown> | null;
  after: Record<string, unknown> | null;
  reason: string | null;
  createdAt: string | null;
}

export interface E2eeRevokeAllResult {
  userId: string;
  revokedCount: number;
  revokedDeviceIds: string[];
  revokedAt: string | null;
}

export interface E2eeConversationDeviceView {
  id: string;
  fingerprint: string;
  signingKeyFingerprint: string | null;
  supportsV2: boolean;
  createdAt: string | null;
  revokedAt: string | null;
  revokedBy: string | null;
  revokeReason: string | null;
}

export interface E2eeConversationMemberDevices {
  userId: string;
  displayName: string | null;
  activeDeviceCount: number;
  revokedDeviceCount: number;
  hasActiveDevice: boolean;
  allActiveSupportV2: boolean;
  devices: E2eeConversationDeviceView[];
}

export interface E2eeConversationDeviceSummary {
  activeDevices: number;
  revokedDevices: number;
  v2CapableActiveDevices: number;
  allMembersHaveActiveDevice: boolean;
  allActiveDevicesSupportV2: boolean;
}

export interface E2eeConversationRevocationSummary {
  revokedDevices: number;
  activeDevices: number;
  membersWithRevokedDevices: number;
  lastRevokedAt: string | null;
}

export interface E2eeConversationDetail {
  conversationId: string;
  type: string;
  title: string | null;
  e2eeEnabled: boolean;
  e2eeVersion: number;
  memberCount: number;
  members: E2eeConversationMemberDevices[];
  deviceSummary: E2eeConversationDeviceSummary;
  revocationSummary: E2eeConversationRevocationSummary;
  encryptedMessageCount: number;
  createdAt: string | null;
  lastMessageAt: string | null;
}

export interface E2eeMemberSummary {
  id: string;
  displayName: string | null;
}

export interface E2eeConversationSummary {
  conversationId: string;
  members: E2eeMemberSummary[];
  e2eeEnabled: boolean;
  e2eeVersion: number;
  encryptedMessageCount: number;
  createdAt: string | null;
  lastMessageAt: string | null;
}

export type E2eeConversationState = 'ENABLED' | 'DISABLED' | 'ALL';
export type E2eeDeviceStatus = 'ACTIVE' | 'REVOKED' | 'ALL';

export function e2eeConversationsPath(opts: {
  page: number;
  size: number;
  state?: E2eeConversationState;
  version?: 1 | 2;
  q?: string;
}): string {
  const params = new URLSearchParams({ page: String(opts.page), size: String(opts.size) });
  if (opts.state) params.set('state', opts.state);
  if (opts.version) params.set('version', String(opts.version));
  if (opts.q) params.set('q', opts.q);
  return `/api/v1/admin/e2ee/conversations?${params.toString()}`;
}

export function e2eeDevicesPath(opts: {
  page: number;
  size: number;
  status?: E2eeDeviceStatus;
  supportsV2?: boolean;
  userId?: string;
  deviceId?: string;
  q?: string;
}): string {
  const params = new URLSearchParams({ page: String(opts.page), size: String(opts.size) });
  if (opts.status) params.set('status', opts.status);
  if (opts.supportsV2 !== undefined) params.set('supportsV2', String(opts.supportsV2));
  if (opts.userId) params.set('userId', opts.userId);
  if (opts.deviceId) params.set('deviceId', opts.deviceId);
  if (opts.q) params.set('q', opts.q);
  return `/api/v1/admin/e2ee/devices?${params.toString()}`;
}

export function e2eeOverCapPath(opts: { page: number; size: number; q?: string }): string {
  const params = new URLSearchParams({ page: String(opts.page), size: String(opts.size) });
  if (opts.q) params.set('q', opts.q);
  return `/api/v1/admin/e2ee/over-cap?${params.toString()}`;
}

export function e2eeConversationDetailPath(conversationId: string): string {
  return `/api/v1/admin/e2ee/conversations/${encodeURIComponent(conversationId)}`;
}

export function e2eePolicyHistoryPath(opts: { page: number; size: number }): string {
  const params = new URLSearchParams({ page: String(opts.page), size: String(opts.size) });
  return `/api/v1/admin/e2ee/policy/history?${params.toString()}`;
}

export function e2eeDeviceRevokePath(deviceId: string): string {
  return `/api/v1/admin/e2ee/devices/${encodeURIComponent(deviceId)}/revoke`;
}

export function e2eeUserRevokeAllPath(userId: string): string {
  return `/api/v1/admin/e2ee/users/${encodeURIComponent(userId)}/revoke-all`;
}

export function e2eeConversationDisablePath(conversationId: string): string {
  return `/api/v1/admin/e2ee/conversations/${encodeURIComponent(conversationId)}/disable`;
}

// ---- Staff self-service MFA (TOTP, passkeys and step-up) ----

export interface AdminMfaStatus {
  enrolled: boolean;
  confirmed: boolean;
  recoveryCodesRemaining: number;
  passkeyCount: number;
}

export interface AdminMfaSetup {
  secret: string;
  otpauthUri: string;
}

export interface AdminMfaDisableRequest {
  password: string;
  totpCode?: string;
  recoveryCode?: string;
}

export interface AdminPasskeySummary {
  id: string;
  credentialId: string;
  label: string | null;
  transports: string[];
  createdAt: string | null;
  lastUsedAt: string | null;
  signCount: number;
  aaguid?: string | null;
}

export interface AdminPasskeyList {
  items: AdminPasskeySummary[];
}

function optionalSignal(signal?: AbortSignal): { signal?: AbortSignal } {
  return signal ? { signal } : {};
}

function nonNegativeInteger(value: unknown): number {
  return typeof value === 'number' && Number.isFinite(value) ? Math.max(0, Math.trunc(value)) : 0;
}

export async function getAdminMfaStatus(options: { signal?: AbortSignal } = {}): Promise<AdminMfaStatus> {
  const res = await api<unknown>('/api/v1/admin/mfa/status', {
    noStore: true,
    ...optionalSignal(options.signal),
  });
  if (typeof res !== 'object' || res === null || Array.isArray(res)) {
    throw new ApiException(502, 'MALFORMED_RESPONSE', 'Unexpected MFA status response');
  }
  const raw = res as Record<string, unknown>;
  return {
    enrolled: raw.enrolled === true,
    confirmed: raw.confirmed === true,
    recoveryCodesRemaining: nonNegativeInteger(raw.recoveryCodesRemaining),
    passkeyCount: nonNegativeInteger(raw.passkeyCount),
  };
}

export async function getPasskeys(options: { signal?: AbortSignal } = {}): Promise<AdminPasskeySummary[]> {
  const res = await api<unknown>('/api/v1/admin/mfa/passkeys', {
    noStore: true,
    ...optionalSignal(options.signal),
  });
  if (
    typeof res !== 'object'
    || res === null
    || Array.isArray(res)
    || !Array.isArray((res as { items?: unknown }).items)
  ) {
    throw new ApiException(502, 'MALFORMED_RESPONSE', 'Unexpected passkey list response');
  }
  return (res as { items: AdminPasskeySummary[] }).items;
}

export async function getPasskeyRegistrationOptions(
  options: { signal?: AbortSignal } = {},
): Promise<ServerRegistrationOptions> {
  return api<ServerRegistrationOptions>('/api/v1/admin/mfa/passkeys/registration/options', {
    method: 'POST',
    body: {},
    noStore: true,
    ...optionalSignal(options.signal),
  });
}

export interface PasskeyRegistrationVerifyRequest {
  label?: string;
  credential: RegistrationCredentialPayload;
}

export async function verifyPasskeyRegistration(
  body: PasskeyRegistrationVerifyRequest,
  options: { signal?: AbortSignal } = {},
): Promise<AdminPasskeySummary> {
  const payload: Record<string, unknown> = { credential: body.credential };
  const label = body.label?.trim();
  if (label) payload.label = label;
  return api<AdminPasskeySummary>('/api/v1/admin/mfa/passkeys/registration/verify', {
    method: 'POST',
    body: payload,
    noStore: true,
    ...optionalSignal(options.signal),
  });
}

export async function revokePasskey(
  id: string,
  password: string,
  options: { signal?: AbortSignal } = {},
): Promise<void> {
  await api<void>(`/api/v1/admin/mfa/passkeys/${encodeURIComponent(id)}`, {
    method: 'DELETE',
    body: { password },
    noStore: true,
    ...optionalSignal(options.signal),
  });
}

export async function getPasskeyStepUpOptions(
  purpose: StepUpPurpose,
  options: { signal?: AbortSignal } = {},
): Promise<ServerStepUpOptions> {
  return api<ServerStepUpOptions>('/api/v1/admin/step-up/passkey/options', {
    method: 'POST',
    body: { purpose },
    noStore: true,
    verifyAuthority: false,
    ...optionalSignal(options.signal),
  });
}

export async function verifyPasskeyStepUp(
  purpose: StepUpPurpose,
  credential: AssertionCredentialPayload,
  options: { signal?: AbortSignal } = {},
): Promise<StepUpResponse> {
  return api<StepUpResponse>('/api/v1/admin/step-up/passkey/verify', {
    method: 'POST',
    body: { purpose, credential },
    noStore: true,
    verifyAuthority: false,
    ...optionalSignal(options.signal),
  });
}

export function feedReportsPath(
  status: FeedReportStatus,
  page: number,
  size: number,
  content?: FeedContentFilter,
  assignee?: string,
  overdue = false,
  slaHours?: number,
): string {
  const q = new URLSearchParams({ status, page: String(page), size: String(size) });
  if (content) q.set('content', content);
  if (assignee) q.set('assignee', assignee);
  if (overdue) q.set('overdue', 'true');
  if (slaHours !== undefined) q.set('slaHours', String(slaHours));
  return `/api/v1/admin/feed/reports?${q.toString()}`;
}

export function feedTargetPath(
  type: Exclude<FeedTargetType, 'NOTE'>,
  id: string,
  action: 'hide' | 'unhide',
): string {
  const kind = type === 'POST' ? 'posts' : 'comments';
  return `/api/v1/admin/feed/${kind}/${encodeURIComponent(id)}/${action}`;
}

export type SafetyReportTargetType = 'USER' | 'MESSAGE' | 'CONVERSATION';

export interface SafetyReport {
  id: string;
  targetType: SafetyReportTargetType;
  targetId: string;
  reason: string;
  details: string | null;
  messageSnapshot: string | null;
  snapshotReporterProvided: boolean;
  status: FeedReportStatus;
  createdAt: string;
  reporterId: string;
  reporterName: string | null;
  assigneeId: string | null;
  assigneeName: string | null;
  assignmentRevision: number;
  targetUserId: string | null;
  targetUserName: string | null;
  targetUserDeleted: boolean;
  targetUserSuspended: boolean;
  conversationId: string | null;
  conversationType: string | null;
  conversationName: string | null;
  senderId: string | null;
  senderName: string | null;
  messageType: string | null;
  messageSeq: number | null;
  targetCreatedAt: string | null;
  targetDeleted: boolean;
  targetExpired: boolean;
  resolvedBy?: string | null;
  resolvedByName?: string | null;
  resolvedAt?: string | null;
  resolutionReason?: string | null;
  resolutionRevision?: number;
  updatedAt?: string | null;
  overdue?: boolean;
  slaDueAt?: string | null;
}

export function safetyReportsPath(
  status: FeedReportStatus,
  targetType: SafetyReportTargetType | '',
  page: number,
  size: number,
  assignee?: string,
  overdue = false,
  slaHours?: number,
): string {
  const q = new URLSearchParams({ status, page: String(page), size: String(size) });
  if (targetType) q.set('targetType', targetType);
  if (assignee) q.set('assignee', assignee);
  if (overdue) q.set('overdue', 'true');
  if (slaHours !== undefined) q.set('slaHours', String(slaHours));
  return `/api/v1/admin/reports?${q.toString()}`;
}

// ---- Reference-only message safety signals (ADMIN-only, paged) ----

export interface AdminSafetySignal {
  reference: string;
  category: string;
  createdAt: string;
  expiresAt: string;
}

export function safetySignalsPath(params: {
  category?: string;
  from?: string;
  to?: string;
  page: number;
  size: number;
}): string {
  const q = new URLSearchParams({ page: String(params.page), size: String(params.size) });
  if (params.category) q.set('category', params.category);
  if (params.from) q.set('from', params.from);
  if (params.to) q.set('to', params.to);
  return `/api/v1/admin/safety-signals?${q.toString()}`;
}

export function safetyResolvePath(reportId: string): string {
  return `/api/v1/admin/reports/${encodeURIComponent(reportId)}/resolve`;
}

export function safetyAssignmentPath(reportId: string): string {
  return `/api/v1/admin/reports/${encodeURIComponent(reportId)}/assignment`;
}

export function feedResolvePath(reportId: string): string {
  return `/api/v1/admin/feed/reports/${encodeURIComponent(reportId)}/resolve`;
}

export function feedAssignmentPath(reportId: string): string {
  return `/api/v1/admin/feed/reports/${encodeURIComponent(reportId)}/assignment`;
}

export function feedModerationPath(report: FeedReport, action: 'hide' | 'unhide'): string {
  return report.targetType === 'NOTE'
    ? `/api/v1/admin/feed/reports/${encodeURIComponent(report.id)}/note/${action}`
    : feedTargetPath(report.targetType, report.targetId, action);
}

export function auditExportPath(filters: URLSearchParams | string): string {
  const query = typeof filters === 'string' ? filters : filters.toString();
  return query ? `/api/v1/admin/audit/export?${query}` : '/api/v1/admin/audit/export';
}

/** Download the filtered audit log as CSV via the authenticated API layer. */
export function exportAuditCsv(filters: URLSearchParams | string): Promise<Blob> {
  return api<Blob>(auditExportPath(filters), { asBlob: true });
}

// ---- Report workflow: SLA summary, timeline/notes, bulk actions, evidence ----

export interface ReportQueueSummary {
  open: number;
  reviewed: number;
  dismissed: number;
  overdue: number;
  unassigned: number;
  total: number;
  slaHours: number;
}

export type ReportPage<T> = Page<T> & { summary?: ReportQueueSummary };

export interface ReportTimelineEvent {
  id: number;
  kind: string;
  actorId: string;
  actorName: string | null;
  body: string | null;
  detail: Record<string, unknown> | null;
  createdAt: string;
}

export interface ReportTimelineNote {
  id: number;
  actorId: string;
  actorName: string | null;
  body: string;
  createdAt: string;
}

export interface ReportTimeline {
  events: ReportTimelineEvent[];
  notes: ReportTimelineNote[];
}

export interface ReportBulkItem {
  reportId: string;
  success: boolean;
  outcome: string;
  errorCode: string | null;
  message: string | null;
}

export interface ReportBulkResult {
  succeeded: number;
  failed: number;
  results: ReportBulkItem[];
}

export type EvidencePurpose = 'FRAUD' | 'IMPERSONATION' | 'HARASSMENT' | 'SECURITY';
export const EVIDENCE_PURPOSES: EvidencePurpose[] = [
  'FRAUD',
  'IMPERSONATION',
  'HARASSMENT',
  'SECURITY',
];

export interface ReportEvidence {
  reportId: string;
  messageId: string;
  senderId: string;
  conversationId: string;
  purpose: string;
  content: string;
  expiresAt: string;
}

export type ReportFamily = 'safety' | 'feed';

function reportBase(family: ReportFamily): string {
  return family === 'safety' ? '/api/v1/admin/reports' : '/api/v1/admin/feed/reports';
}

export function reportTimelinePath(family: ReportFamily, reportId: string): string {
  return `${reportBase(family)}/${encodeURIComponent(reportId)}/timeline`;
}

export function reportNotesPath(family: ReportFamily, reportId: string): string {
  return `${reportBase(family)}/${encodeURIComponent(reportId)}/notes`;
}

export function reportBulkAssignPath(family: ReportFamily): string {
  return `${reportBase(family)}/bulk/assign`;
}

export function reportBulkResolvePath(family: ReportFamily): string {
  return `${reportBase(family)}/bulk/resolve`;
}

export function safetyEvidencePath(reportId: string): string {
  return `/api/v1/admin/reports/${encodeURIComponent(reportId)}/evidence`;
}

// ---- Alerts triage ----

export function alertAssignmentPath(alertId: string): string {
  return `/api/v1/admin/alerts/${encodeURIComponent(alertId)}/assignment`;
}

// ---- Unified moderation queue + content-safety rescan ----

export type ModerationSource =
  | 'SAFETY_REPORT'
  | 'FEED_REPORT'
  | 'ALERT'
  | 'CONTENT_SAFETY';
export const MODERATION_SOURCES: ModerationSource[] = [
  'SAFETY_REPORT',
  'FEED_REPORT',
  'ALERT',
  'CONTENT_SAFETY',
];
export type ModerationStatus =
  | 'OPEN'
  | 'ACKNOWLEDGED'
  | 'REVIEWED'
  | 'RESOLVED'
  | 'DISMISSED';
export const MODERATION_STATUSES: ModerationStatus[] = [
  'OPEN',
  'ACKNOWLEDGED',
  'REVIEWED',
  'RESOLVED',
  'DISMISSED',
];

export interface ModerationQueueItem {
  source: ModerationSource;
  id: string;
  kind: string;
  status: string;
  severity: string | null;
  category: string | null;
  createdAt: string;
  updatedAt: string;
  assigneeId: string | null;
  assigneeName: string | null;
  overdue: boolean;
  summary: string;
}

export function moderationQueuePath(opts: {
  sources?: ModerationSource[];
  status?: string;
  assignee?: string;
  from?: string;
  to?: string;
  overdue?: boolean;
  slaHours?: number;
  page: number;
  size: number;
}): string {
  const q = new URLSearchParams();
  for (const source of opts.sources ?? []) q.append('source', source);
  if (opts.status) q.set('status', opts.status);
  if (opts.assignee) q.set('assignee', opts.assignee);
  if (opts.from) q.set('from', opts.from);
  if (opts.to) q.set('to', opts.to);
  if (opts.overdue) q.set('overdue', 'true');
  if (opts.slaHours !== undefined) q.set('slaHours', String(opts.slaHours));
  q.set('page', String(opts.page));
  q.set('size', String(opts.size));
  return `/api/v1/admin/moderation/queue?${q.toString()}`;
}

export type RescanTargetType = 'POST' | 'COMMENT' | 'MESSAGE';
export interface RescanResponse {
  status: string;
  targetType: string;
  targetId: string;
}

// ---- Bulk account moderation + data-subject tools + notification/retention ----

export type UserBulkAction = 'SUSPEND' | 'UNSUSPEND' | 'WARN' | 'REVOKE_SESSIONS';

export interface UserBulkItemResult {
  userId: string;
  success: boolean;
  code: string | null;
  message: string | null;
  noticeId: string | null;
}

export interface UserBulkResult {
  bulkId: string;
  action: string;
  total: number;
  succeeded: number;
  failed: number;
  results: UserBulkItemResult[];
}

export interface UserDataExport {
  generatedAt: string;
  subjectUserId: string;
  requestedBy: string;
  reason: string;
  purpose: string | null;
  profile: Record<string, unknown>;
  counts: Record<string, unknown>;
  notices: Record<string, unknown>[];
  feedPosts: Record<string, unknown>[];
  conversations: Record<string, unknown>[];
  limits: Record<string, unknown>;
  excluded: string[];
}

export interface DeletionCheck {
  name: string;
  passed: boolean;
  expected: string;
  actual: unknown;
  note: string | null;
}

export interface DeletionStatus {
  userId: string;
  deletedAt: string | null;
  deleted: boolean;
  passed: boolean;
  checks: DeletionCheck[];
  checkedAt: string;
}

export interface NotificationTestPushResult {
  historyId: string;
  status: string;
  deviceCount: number;
  acceptedCount: number;
  createdAt: string;
}

export interface NotificationHistoryRow {
  id: string;
  kind: string;
  requestedBy: string | null;
  targetUserId: string | null;
  title: string;
  body: string;
  reason: string | null;
  status: string;
  deviceCount: number;
  acceptedCount: number;
  detail: Record<string, unknown> | null;
  createdAt: string;
}

export interface RetentionJobPreview {
  job: string;
  table: string;
  enabled: boolean;
  eligibleRows: number;
  error: string | null;
}

export interface RetentionPreview {
  generatedAt: string;
  readOnly: boolean;
  note: string;
  totalEligible: number;
  jobs: RetentionJobPreview[];
}

export interface RetentionJobStatus {
  job: string;
  table: string;
  enabled: boolean;
  parameters: Record<string, unknown>;
  runs: number;
  dryRuns: number;
  failures: number;
  rowsDeleted: number;
  rowsObserved: number;
  filesDeleted: number;
  errors: number;
}

export interface RetentionStatus {
  generatedAt: string;
  enabled: boolean;
  dryRun: boolean;
  batchSize: number;
  intervalMs: number;
  statementTimeoutMs: number;
  transactionTimeoutSeconds: number;
  totalJobs: number;
  enabledJobs: number;
  metricsScope: string;
  jobs: RetentionJobStatus[];
}

// ---- Audit compliance: cursor, async exports, saved views, governance ----

export interface AuditPageResult extends Page<AuditEntry> {
  nextCursor?: string | null;
  nextAfterId?: number | null;
}

export interface AuditExportJob {
  id: string;
  requestedBy: string;
  filters: Record<string, unknown>;
  purpose: string;
  status: string;
  rowCount: number;
  totalRows: number;
  processedRows: number;
  maxRows: number;
  byteSize: number | null;
  error: string | null;
  createdAt: string;
  startedAt: string | null;
  finishedAt: string | null;
  expiresAt: string | null;
}

export function auditExportDownloadPath(exportId: string): string {
  return `/api/v1/admin/audit/exports/${encodeURIComponent(exportId)}/download`;
}

export interface AuditSavedView {
  id: string;
  userId: string;
  name: string;
  filters: Record<string, unknown>;
  createdAt: string;
  updatedAt: string;
}

export interface AuditGovernancePolicy {
  retentionDays: number;
  archiveEnabled: boolean;
  archiveAfterDays: number;
  revision: number;
  updatedBy: string | null;
  updatedAt: string | null;
}

export interface AuditArchivePreview {
  archiveAfterDays: number;
  cutoff: string;
  eligibleRows: number;
  minId: number | null;
  maxId: number | null;
  oldestCreatedAt: string | null;
  newestCreatedAt: string | null;
  archiveEnabled: boolean;
  maxRowsPerBatch: number;
  sourceRetentionNote: string;
}

export interface AuditArchiveRunResult {
  batchId: string | null;
  rowCount: number;
  fromId: number | null;
  toId: number | null;
  manifestHash: string | null;
  createdAt: string;
  note: string;
}

export interface AuditArchiveBatch {
  id: string;
  requestedBy: string;
  fromId: number;
  toId: number;
  rowCount: number;
  manifestHash: string;
  createdAt: string;
  expiresAt: string | null;
}

export interface AuditChainVerifyResult {
  valid: boolean;
  checked: number;
  fromId: number | null;
  toId: number | null;
  breakId: number | null;
  reason: string | null;
}

// ---- Ops / release dashboard + runtime settings ----

export interface OpsReleaseMetadata {
  releaseSha: string;
  version: string;
  builtAt: string;
}

export interface OpsTlsStatus {
  status: string;
  notAfter: string | null;
  daysRemaining: number | null;
  expiringSoon: boolean;
}

export interface OpsPeerStatus {
  name: string;
  role: string;
  url: string;
  status: string;
  runtime: OpsReleaseMetadata | null;
  tls: OpsTlsStatus | null;
  webReleaseVersion: string | null;
  appUpdate: { latestVersionName: string | null; latestVersionCode: number | null } | null;
  matchesExpected: boolean | null;
  detail: string | null;
}

export interface OpsAlertPipelineSettings {
  enabled: boolean;
  dryRun: boolean;
  referenceOnly: boolean;
  revision: number;
  source: string;
  overrides: { enabled: boolean | null; dryRun: boolean | null; referenceOnly: boolean | null } | null;
  defaults: { enabled: boolean; dryRun: boolean; referenceOnly: boolean } | null;
  updatedBy: string | null;
  updatedAt: string | null;
}

export interface OpsReleaseExpectation {
  sha: string | null;
  version: string | null;
  tag: string | null;
  revision: number;
  source: string;
  updatedBy: string | null;
  updatedAt: string | null;
}

export interface OpsBackupStatus {
  configured: boolean;
  status: string;
  latestBundle: string | null;
  latestManifestAt: string | null;
  ageHours: number | null;
  stale: boolean;
  staleAfterHours: number;
  restoreDrill: {
    configured: boolean;
    status: string;
    drilledAt: string | null;
    ageDays: number | null;
    stale: boolean;
  } | null;
  detail: string | null;
}

export interface OpsStatus {
  checkedAt: string;
  release: OpsReleaseMetadata;
  expectedRelease: OpsReleaseExpectation;
  flyway: {
    status: string;
    currentVersion: string | null;
    appliedCount: number | null;
    failedCount: number | null;
    detail: string | null;
  };
  database: { status: string; latencyMs: number | null; detail: string | null };
  appUpdate: {
    enabled: boolean;
    latestVersionName: string | null;
    latestVersionCode: number | null;
    minSupportedVersionCode: number | null;
    gracePeriodDays: number | null;
  };
  alertPipeline: OpsAlertPipelineSettings;
  alertPipelineQueue: {
    depth: number;
    capacity: number;
    dropped: number;
    scanned: number;
    alertsCreated: number;
    optOutSkips: number;
    failures: number;
    retentionEnabled: boolean;
    retentionDryRun: boolean;
    retentionDays: number;
  };
  contentSafetyQueue?: {
    depth: number;
    dropped: number;
    scanned: number;
    signalsChanged: number;
    failures: number;
    enabled: boolean;
    dryRun: boolean;
  };
  peers: OpsPeerStatus[];
  backup: OpsBackupStatus;
  driftFlags: string[];
  healthy: boolean;
}

// ---- Admin bot governance ----

export type AdminBotKind = 'BUILTIN' | 'EXTERNAL';
export type AdminBotStatusFilter = 'ACTIVE' | 'DISABLED' | 'ADMIN_DISABLED' | 'DELETED';
export type AdminBotDeliveryFilter = 'POLLING' | 'WEBHOOK' | 'ERROR';
export type AdminBotAction = 'disable' | 'enable' | 'revoke-credentials';

export interface AdminBotSummary {
  total: number;
  builtin: number;
  external: number;
  enabled: number;
  disabled: number;
  adminDisabled: number;
  deleted: number;
  webhook: number;
  polling: number;
  pendingUpdates: number;
  inFlightUpdates: number;
  deliveryErrors: number;
}

export interface AdminBotDelivery {
  mode: 'POLLING' | 'WEBHOOK';
  webhookEndpoint: string | null;
  secretConfigured: boolean;
  pendingUpdateCount: number;
  inFlightUpdateCount: number;
  lastSuccessAt: string | null;
  lastErrorAt: string | null;
  lastErrorCode: string | null;
  nextRetryAt: string | null;
  generation: number;
}

export interface AdminBotItem {
  id: string;
  username: string;
  displayName: string;
  description: string | null;
  kind: AdminBotKind;
  enabled: boolean;
  adminDisabled: boolean;
  deleted: boolean;
  adminDisabledAt: string | null;
  adminDisabledReason: string | null;
  ownerId: string | null;
  ownerDisplayName: string | null;
  ownerEmail: string | null;
  createdAt: string;
  commandCount: number;
  installCount: number;
  credentialActive: boolean;
  credentialGeneration: number;
  delivery: AdminBotDelivery;
}

export interface AdminBotCommand {
  command: string;
  description: string;
  usageSuffix: string | null;
  position: number;
}

export interface AdminBotDetail {
  bot: AdminBotItem;
  adminDisabledBy: string | null;
  adminDisabledByName: string | null;
  metadataVersion: number;
  commands: AdminBotCommand[];
}

export interface AdminBotPage extends Page<AdminBotItem> {
  summary: AdminBotSummary;
}

export interface AdminBotsQuery {
  q?: string;
  kind?: AdminBotKind | '';
  status?: AdminBotStatusFilter | '';
  delivery?: AdminBotDeliveryFilter | '';
  page?: number;
  size?: number;
}

export function adminBotsPath(opts: AdminBotsQuery = {}): string {
  const q = new URLSearchParams();
  if (opts.q) q.set('q', opts.q);
  if (opts.kind) q.set('kind', opts.kind);
  if (opts.status) q.set('status', opts.status);
  if (opts.delivery) q.set('delivery', opts.delivery);
  if (opts.page !== undefined) q.set('page', String(opts.page));
  if (opts.size !== undefined) q.set('size', String(opts.size));
  const query = q.toString();
  return `/api/v1/admin/bots${query ? `?${query}` : ''}`;
}

export function adminBotDetailPath(botId: string): string {
  return `/api/v1/admin/bots/${encodeURIComponent(botId)}`;
}

export function adminBotActionPath(botId: string, action: AdminBotAction): string {
  return `/api/v1/admin/bots/${encodeURIComponent(botId)}/${action}`;
}
