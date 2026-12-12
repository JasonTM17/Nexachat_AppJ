// Typed fetch layer for the admin API. Access + refresh tokens live in
// sessionStorage (per-tab, cleared on tab close); on a 401 with TOKEN_EXPIRED
// one refresh attempt is made before the session is abandoned.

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
  ) {
    super(message);
  }
}

const ACCESS_KEY = 'admin.accessToken';
const REFRESH_KEY = 'admin.refreshToken';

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

let sessionGeneration = 0;

function writeTokens(access: string, refresh: string) {
  sessionStorage.setItem(ACCESS_KEY, access);
  sessionStorage.setItem(REFRESH_KEY, refresh);
}

export const tokenStore = {
  get access() {
    return sessionStorage.getItem(ACCESS_KEY);
  },
  get refresh() {
    return sessionStorage.getItem(REFRESH_KEY);
  },
  get generation() {
    return sessionGeneration;
  },
  set(access: string, refresh: string) {
    sessionGeneration += 1;
    sessionStorage.removeItem(IDEMPOTENCY_KEY);
    // A fresh login invalidates any stale "session expired" notice.
    sessionStorage.removeItem(SESSION_EXPIRED_KEY);
    writeTokens(access, refresh);
  },
  clear() {
    sessionGeneration += 1;
    sessionStorage.removeItem(ACCESS_KEY);
    sessionStorage.removeItem(REFRESH_KEY);
    sessionStorage.removeItem(IDEMPOTENCY_KEY);
  },
};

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

function idempotencyKeyFor(refresh: string): string {
  const stored = sessionStorage.getItem(IDEMPOTENCY_KEY);
  if (stored) {
    try {
      const saved = JSON.parse(stored) as { key?: string; refreshHash?: string };
      if (saved.key && saved.refreshHash === refreshHash(refresh)) return saved.key;
    } catch {
      // A corrupt entry is replaced by a fresh reservation below.
    }
  }
  // randomUUID exists only in secure contexts; the fallback keeps a plain-HTTP
  // LAN deployment usable (the key is opaque, not required to be a UUID).
  const key =
    typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function'
      ? crypto.randomUUID()
      : `${Date.now().toString(16)}-${Math.random().toString(16).slice(2)}`;
  sessionStorage.setItem(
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
    return new ApiException(res.status, err?.code ?? 'UNKNOWN', err?.message ?? res.statusText, retryDelay ?? retryHeader);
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
  sessionStorage.setItem(SESSION_EXPIRED_KEY, '1');
  window.dispatchEvent(new CustomEvent(SESSION_EXPIRED_EVENT));
}

async function tryRefresh(generation: number): Promise<RefreshOutcome> {
  if (generation !== sessionGeneration) return 'expired';
  if (refreshing?.generation === generation) return refreshing.result;
  const refresh = tokenStore.refresh;
  if (!refresh) {
    if (tokenStore.access) {
      expireSession(generation);
    }
    return 'expired';
  }
  // Reserve before dispatch: a reload mid-flight reuses this key instead of
  // letting the server treat the retried refresh as a new attempt.
  const idempotencyKey = idempotencyKeyFor(refresh);
  const result = (async (): Promise<RefreshOutcome> => {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);
    try {
      const res = await fetch(`${API_BASE}/api/v1/auth/refresh`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Idempotency-Key': idempotencyKey,
        },
        body: JSON.stringify({ refreshToken: refresh }),
        signal: controller.signal,
      });
      if (!res.ok) {
        if (res.status === 401 || res.status === 403) {
          expireSession(generation);
          return 'expired';
        }
        return 'transient';
      }
      if (generation !== sessionGeneration) return 'expired';
      const body = await res.json();
      if (generation !== sessionGeneration) return 'expired';
      // Rotation preserves the account binding of requests already in flight.
      writeTokens(body.accessToken, body.refreshToken);
      // The attempt is answered; a later 401 mints its own key.
      sessionStorage.removeItem(IDEMPOTENCY_KEY);
      return 'ok';
    } catch {
      return 'transient';
    } finally {
      clearTimeout(timer);
      if (refreshing?.generation === generation) refreshing = null;
    }
  })();
  refreshing = { generation, result };
  return result;
}

function timeoutFor(path: string): number {
  return path.startsWith('/api/v1/admin/overview') || path.startsWith('/api/v1/admin/system/health')
    ? HEALTH_TIMEOUT_MS
    : REQUEST_TIMEOUT_MS;
}

export async function api<T>(
  path: string,
  options: { method?: string; body?: unknown; auth?: boolean; asBlob?: boolean; signal?: AbortSignal } = {},
): Promise<T> {
  const { method = 'GET', body, auth = true, asBlob = false, signal } = options;
  const generation = auth ? sessionGeneration : null;
  const callerAborted = () => Boolean(signal?.aborted);
  const executeFetchWithBody = async <R>(
    readBody: (res: Response) => Promise<R>,
    allowRefreshShortcut = false,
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
      const attemptRes = await fetch(`${API_BASE}${path}`, {
        method,
        headers: {
          ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
          ...(auth && tokenStore.access ? { Authorization: `Bearer ${tokenStore.access}` } : {}),
        },
        body: body !== undefined ? JSON.stringify(body) : undefined,
        signal: controller.signal,
        // Media responses are personal staff content: never cached, never
        // credentialed cross-origin, never followed through a redirect.
        ...(asBlob ? { cache: 'no-store' as RequestCache, credentials: 'omit' as RequestCredentials, redirect: 'error' as RequestRedirect } : {}),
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

  let attempt = await executeFetchWithBody(readAttempt, generation !== null);
  if (generation !== null) requireCurrentSession(generation);
  // A caller abort must never start a refresh or a retry.
  if (attempt.res.status === 401 && generation !== null && !callerAborted()) {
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
          if (retryRes.status === 401 && generation !== null) {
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
  return attempt.data as T;
}

export async function login(identifier: string, password: string) {
  const generation = sessionGeneration;
  const body = await api<{
    accessToken: string;
    refreshToken: string;
    user: { id: string };
  }>('/api/v1/auth/login', {
    method: 'POST',
    body: { identifier, password },
    auth: false,
  });
  requireCurrentSession(generation);
  tokenStore.set(body.accessToken, body.refreshToken);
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
}

export interface AlertNote {
  id: number;
  alertId: string;
  authorId: string;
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
  actorRole: string;
  action: string;
  targetType: string;
  targetId: string | null;
  reason: string | null;
  detail: Record<string, unknown> | null;
  ip: string | null;
  createdAt: string;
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
  };
  days: number;
  series: { date: string; registrations: number; messages: number }[];
  generatedAt: string;
}

export interface SystemHealth {
  status: string;
  checkedAt: string;
  uptimeSeconds: number;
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
}

export interface MeResponse {
  userId: string;
  role: string;
  displayName: string | null;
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

export function feedReportsPath(
  status: FeedReportStatus,
  page: number,
  size: number,
  content?: FeedContentFilter,
  assignee?: string,
): string {
  const q = new URLSearchParams({ status, page: String(page), size: String(size) });
  if (content) q.set('content', content);
  if (assignee) q.set('assignee', assignee);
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
