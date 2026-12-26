import { normalizeAppUpdate } from './social-update.js';

const API = '/api/social/v1';
const SOCIAL_CLIENT_HEADER = { 'X-NexaChat-Social-Client': 'web' };
const LOGOUT_PROOF_HEADER = 'X-NexaChat-Social-Logout-Proof';
const SESSION_LOCK_NAME = 'nexachat-social-session';
// The Google popup can stay open for up to 120s; refresh first so the
// access token bound into the link nonce outlives the whole popup window.
const GOOGLE_LINK_NONCE_MIN_REMAINING_MS = 180_000;
// Web Locks coordinates tabs; this FIFO also serializes cookie changes within
// the current page on browsers that do not provide Web Locks.
let localSessionLockTail = Promise.resolve();

export class SocialApiError extends Error {
  constructor(status, payload, message) {
    super(message || `Social API request failed with status ${status}`);
    this.name = 'SocialApiError';
    this.status = status;
    this.payload = payload || null;
  }
}

export class SocialSessionError extends Error {
  constructor(message = 'The social session is no longer active') {
    super(message);
    this.name = 'SocialSessionError';
    this.status = 401;
  }
}

function isSafeRelativePath(path) {
  return typeof path === 'string'
    && path.startsWith('/')
    && !path.startsWith('//')
    && !path.includes('..')
    && !path.includes(String.fromCharCode(92))
    && !/\s/.test(path);
}

function validApiPath(path) {
  return isSafeRelativePath(path);
}

function validFilePath(path) {
  return isSafeRelativePath(path) && path.startsWith('/api/v1/files/');
}

async function readPayload(response, asBlob) {
  if (response.status === 204) {
    return null;
  }
  if (asBlob) {
    return response.blob();
  }
  const text = await response.text();
  if (!text) {
    return null;
  }
  try {
    return JSON.parse(text);
  } catch {
    return null;
  }
}

function readLogoutProof(response) {
  const proof = response.headers?.get?.(LOGOUT_PROOF_HEADER) ?? null;
  if (proof !== null && (proof.length !== 43 || !/^[A-Za-z0-9_-]+$/.test(proof))) {
    throw new SocialSessionError();
  }
  return proof;
}

function validSession(payload, proof) {
  return Boolean(payload?.accessToken && (proof === null ? payload.refreshToken : !payload.refreshToken));
}

function logoutProofHeaders(proof) {
  return proof === null ? {} : { [LOGOUT_PROOF_HEADER]: proof };
}

function randomIdempotencyKey() {
  if (!globalThis.crypto || typeof globalThis.crypto.randomUUID !== 'function') {
    throw new Error('crypto.randomUUID is required for refresh idempotency');
  }
  return globalThis.crypto.randomUUID();
}

function withSessionLock(callback) {
  const locks = globalThis.navigator?.locks;
  if (locks && typeof locks.request === 'function') {
    return locks.request(SESSION_LOCK_NAME, callback);
  }
  const pending = localSessionLockTail.then(callback);
  localSessionLockTail = pending.then(() => undefined, () => undefined);
  return pending;
}

function retryAfterHeaderSeconds(response) {
  const raw = response?.headers?.get?.('Retry-After');
  if (typeof raw !== 'string' || !raw.trim()) return null;
  const trimmed = raw.trim();
  const seconds = Number(trimmed);
  if (Number.isFinite(seconds)) {
    return seconds > 0 ? Math.floor(seconds) : null;
  }
  const targetMs = Date.parse(trimmed);
  if (!Number.isFinite(targetMs)) return null;
  const deltaSeconds = Math.ceil((targetMs - Date.now()) / 1000);
  return deltaSeconds > 0 ? deltaSeconds : null;
}

function apiError(response, payload) {
  const message = payload && payload.error && typeof payload.error.message === 'string'
    ? payload.error.message
    : undefined;
  const error = new SocialApiError(response.status, payload, message);
  const retryAfter = retryAfterHeaderSeconds(response);
  if (retryAfter !== null) error.retryAfterSeconds = retryAfter;
  return error;
}

/**
 * Anonymous bootstrap read of the public feature configuration. Not part of
 * the session client on purpose: it must work before login, must never carry
 * credentials, and a malformed or unreachable answer must fail closed — the
 * caller treats any throw as "unavailable".
 */
export async function fetchSocialConfig(fetchImpl = globalThis.fetch) {
  if (typeof fetchImpl !== 'function') {
    throw new TypeError('fetchSocialConfig requires a fetch implementation');
  }
  const response = await fetchImpl(`${API}/config`, {
    method: 'GET',
    credentials: 'omit',
    cache: 'no-store',
    redirect: 'error',
  });
  if (!response.ok) {
    throw new SocialApiError(response.status, null, 'Config request failed');
  }
  const payload = await readPayload(response, false);
  if (!payload || typeof payload.webEnabled !== 'boolean'
      || typeof payload.videoUploadsEnabled !== 'boolean'
      || (payload.shortVideosVisible !== undefined && typeof payload.shortVideosVisible !== 'boolean')) {
    throw new SocialApiError(response.status, payload, 'Config response was malformed');
  }
  const announcement = payload.announcement == null ? null : payload.announcement;
  if (announcement !== null) {
    const fields = [announcement.titleVi, announcement.bodyVi, announcement.titleEn, announcement.bodyEn];
    if (fields.some((value) => typeof value !== 'string' || !value.trim())) {
      throw new SocialApiError(response.status, payload, 'Config announcement was malformed');
    }
  }
  if (payload.googleWebClientId !== undefined && payload.googleWebClientId !== null
      && typeof payload.googleWebClientId !== 'string') {
    throw new SocialApiError(response.status, payload, 'Config Google client ID was malformed');
  }
  if (payload.mapsEnabled !== undefined && typeof payload.mapsEnabled !== 'boolean') {
    throw new SocialApiError(response.status, payload, 'Config maps flag was malformed');
  }
  if (payload.webPushPublicKey !== undefined && payload.webPushPublicKey !== null
      && typeof payload.webPushPublicKey !== 'string') {
    throw new SocialApiError(response.status, payload, 'Config web push key was malformed');
  }
  const googleWebClientId = typeof payload.googleWebClientId === 'string'
    ? payload.googleWebClientId.trim()
    : '';
  const webPushPublicKey = typeof payload.webPushPublicKey === 'string'
    ? payload.webPushPublicKey.trim()
    : '';
  const result = {
    webEnabled: payload.webEnabled,
    videoUploadsEnabled: payload.videoUploadsEnabled,
    shortVideosVisible: payload.shortVideosVisible ?? true,
    announcement,
  };
  const appUpdate = normalizeAppUpdate(payload.appUpdate);
  if (appUpdate) {
    result.appUpdate = appUpdate;
  }
  if (googleWebClientId) {
    result.googleWebClientId = googleWebClientId;
  }
  if (payload.mapsEnabled === true) {
    result.mapsEnabled = true;
  }
  if (webPushPublicKey) {
    result.webPushPublicKey = webPushPublicKey;
  }
  return result;
}

export function createSocialClient(fetchImpl = globalThis.fetch) {
  if (typeof fetchImpl !== 'function') {
    throw new TypeError('createSocialClient requires a fetch implementation');
  }

  let session = null;
  let generation = 0;
  let refreshInFlight = null;

  function clearSession() {
    generation += 1;
    session = null;
    refreshInFlight = null;
  }

  function clearMatching(activeGeneration) {
    if (generation === activeGeneration) {
      clearSession();
    }
  }

  function storeSession(payload, logoutProof) {
    const expiresIn = Number(payload && payload.accessTokenExpiresIn);
    session = {
      accessToken: payload.accessToken,
      expiresAt: Date.now() + (Number.isFinite(expiresIn) ? expiresIn * 1000 : 0),
      user: payload.user || null,
      logoutProof,
    };
  }

  function assertFresh(activeGeneration) {
    if (!session || generation !== activeGeneration) {
      throw new SocialSessionError();
    }
  }

  async function parseResponse(response, asBlob) {
    const payload = await readPayload(response, response.ok ? asBlob : false);
    if (!response.ok) {
      throw apiError(response, payload);
    }
    return payload;
  }

  async function establishSession(path, body) {
    const loginGeneration = generation + 1;
    generation = loginGeneration;
    session = null;
    refreshInFlight = null;
    // Login and registration set the same HttpOnly cookie as restore/refresh.
    // A stale response can overwrite it even if its JS payload is discarded.
    return withSessionLock(async () => {
      if (generation !== loginGeneration) {
        throw new SocialSessionError();
      }
      const response = await fetchImpl(`${API}${path}`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          ...SOCIAL_CLIENT_HEADER,
          ...(globalThis.location?.protocol === 'https:' ? { 'X-NexaChat-Social-Session': 'protected' } : {}),
        },
        body: JSON.stringify(body),
        credentials: 'same-origin',
        cache: 'no-store',
        redirect: 'error',
      });
      const payload = await readPayload(response, false);
      if (generation !== loginGeneration) {
        throw new SocialSessionError();
      }
      if (!response.ok) {
        throw apiError(response, payload);
      }
      const proof = readLogoutProof(response);
      if (!validSession(payload, proof)) {
        throw new SocialApiError(response.status, payload, 'Session response did not include session tokens');
      }
      storeSession(payload, proof);
      return { user: payload.user || null, newAccount: Boolean(payload.newAccount) };
    });
  }

  async function restoreSession() {
    if (session) {
      return { user: session.user || null, newAccount: false };
    }
    const restoreGeneration = generation;
    return withSessionLock(async () => {
      if (generation !== restoreGeneration) {
        return null;
      }
      if (session) {
        return { user: session.user || null, newAccount: false };
      }
      let response;
      let logoutProof;
      try {
        response = await fetchImpl(`${API}/session/restore`, {
          method: 'POST',
          headers: {
            'Idempotency-Key': randomIdempotencyKey(),
            ...SOCIAL_CLIENT_HEADER,
          },
          credentials: 'same-origin',
          cache: 'no-store',
          redirect: 'error',
        });
        logoutProof = readLogoutProof(response);
      } catch {
        return null;
      }
      if (response.status === 204 || !response.ok) {
        return null;
      }
      const payload = await readPayload(response, false);
      if (generation !== restoreGeneration) {
        return null;
      }
      if (!validSession(payload, logoutProof)) {
        return null;
      }
      storeSession(payload, logoutProof);
      return { user: payload.user || null, newAccount: false };
    });
  }

  async function publicPost(path, body) {
    const response = await fetchImpl(`${API}${path}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
      credentials: 'omit',
      cache: 'no-store',
      redirect: 'error',
    });
    const payload = await readPayload(response, false);
    if (!response.ok) {
      throw apiError(response, payload);
    }
    return payload;
  }

  async function login(identifier, password) {
    return establishSession('/session/login', { identifier, password });
  }

  async function requestEmailSignupCode(email) {
    return publicPost('/session/register/email-code', { email });
  }

  async function registerWithEmail({ displayName, email, code, password }) {
    return establishSession('/session/register/email', { displayName, email, code, password });
  }

  async function registerWithPhone({ displayName, phone, password }) {
    return establishSession('/session/register', { displayName, phone, password });
  }

  async function requestPasswordReset({ email, phone }) {
    const body = {};
    if (email) body.email = email;
    if (phone) body.phone = phone;
    return publicPost('/session/password-reset/request', body);
  }

  async function confirmPasswordReset({ email, phone, code, newPassword }) {
    const body = { code, newPassword };
    if (email) body.email = email;
    if (phone) body.phone = phone;
    return publicPost('/session/password-reset/confirm', body);
  }

  async function requestGoogleSignInNonce() {
    return publicPost('/session/google/nonce', {});
  }

  async function signInWithGoogle(idToken, nonce) {
    return establishSession('/session/google', { idToken, nonce });
  }

  // Bind the decision to the session that displayed the setting, including after a refresh.
  async function getAiPrivacy({ signal } = {}) {
    const ownerGeneration = generation;
    const settings = await request('/account/settings', { signal });
    assertFresh(ownerGeneration);
    if (typeof settings?.aiSummaryConsent !== 'boolean') throw new TypeError('Missing AI setting');
    return {
      enabled: settings.aiSummaryConsent,
      async save(enabled, { signal } = {}) {
        assertFresh(ownerGeneration);
        if (typeof enabled !== 'boolean') throw new TypeError('Expected a boolean');
        const saved = await request('/account/settings', {
          method: 'PATCH', body: { aiSummaryConsent: enabled }, signal,
        });
        assertFresh(ownerGeneration);
        if (saved?.aiSummaryConsent !== enabled) throw new Error('AI setting not confirmed');
      },
    };
  }

  async function getCommunicationSettings({ signal } = {}) {
    const ownerGeneration = generation;
    const boolFields = ['showPresence', 'showSeen', 'socialNotifications', 'streakReminders', 'emailNotifications'];
    const writableBooleans = [...boolFields, 'quietHoursEnabled', 'clearPushMute'];
    const writableMinutes = ['quietHoursStartMinute', 'quietHoursEndMinute'];
    const writableStrings = ['quietHoursTimezone', 'pushMutedUntil', 'preferredLanguage'];
    function read(settings) {
      assertFresh(ownerGeneration);
      const out = Object.fromEntries(boolFields.map(key => {
        if (typeof settings?.[key] !== 'boolean') throw new TypeError('Missing preference');
        return [key, settings[key]];
      }));
      out.quietHoursEnabled = typeof settings?.quietHoursEnabled === 'boolean' ? settings.quietHoursEnabled : false;
      out.quietHoursStartMinute = Number.isInteger(settings?.quietHoursStartMinute)
        && settings.quietHoursStartMinute >= 0 && settings.quietHoursStartMinute <= 1439
        ? settings.quietHoursStartMinute : 1380;
      out.quietHoursEndMinute = Number.isInteger(settings?.quietHoursEndMinute)
        && settings.quietHoursEndMinute >= 0 && settings.quietHoursEndMinute <= 1439
        ? settings.quietHoursEndMinute : 420;
      out.quietHoursTimezone = typeof settings?.quietHoursTimezone === 'string' && settings.quietHoursTimezone.trim()
        ? settings.quietHoursTimezone.trim() : 'UTC';
      out.pushMutedUntil = typeof settings?.pushMutedUntil === 'string' && settings.pushMutedUntil.trim()
        ? settings.pushMutedUntil.trim() : null;
      return out;
    }
    const path = '/account/settings';
    return {
      values: read(await request(path, { signal })),
      async save(changes, { signal } = {}) {
        assertFresh(ownerGeneration);
        const entries = Object.entries(changes ?? {});
        if (!entries.length || entries.some(([key, value]) => {
          if (writableBooleans.includes(key)) return typeof value !== 'boolean';
          if (writableMinutes.includes(key)) return !Number.isInteger(value) || value < 0 || value > 1439;
          if (writableStrings.includes(key)) return typeof value !== 'string' || !value.trim();
          return true;
        })) {
          throw new TypeError('Invalid preferences');
        }
        const saved = read(await request(path, { method: 'PATCH', body: Object.fromEntries(entries), signal }));
        if (entries.some(([key, value]) => {
          if (key === 'clearPushMute') return value === true && saved.pushMutedUntil !== null;
          if (key === 'preferredLanguage' || key === 'pushMutedUntil') return false;
          return saved[key] !== value;
        })) throw new Error('Preferences not confirmed');
        return saved;
      },
    };
  }

  async function syncPreferredLanguage(lang) {
    if (!session || typeof lang !== 'string' || !lang.trim()) return;
    try {
      await request('/account/settings', {
        method: 'PATCH',
        body: { preferredLanguage: lang.trim() },
      });
    } catch {
      // Best-effort sync for localized emails; UI language switching must never fail.
    }
  }

  async function subscribeWebPush({ endpoint, p256dh, auth } = {}) {
    if (typeof endpoint !== 'string' || !endpoint.trim()
        || typeof p256dh !== 'string' || !p256dh.trim()
        || typeof auth !== 'string' || !auth.trim()) {
      throw new TypeError('Invalid web push subscription');
    }
    return request('/account/web-push', {
      method: 'POST',
      body: { endpoint: endpoint.trim(), p256dh: p256dh.trim(), auth: auth.trim() },
    });
  }

  async function unsubscribeWebPush(endpoint) {
    if (typeof endpoint !== 'string' || !endpoint.trim()) {
      throw new TypeError('Missing web push endpoint');
    }
    const qs = new URLSearchParams({ endpoint: endpoint.trim() }).toString();
    return request(`/account/web-push?${qs}`, { method: 'DELETE' });
  }

  async function getAccountNotices({ lang, signal } = {}) {
    const qs = typeof lang === 'string' && lang.trim()
      ? `?${new URLSearchParams({ lang: lang.trim() }).toString()}`
      : '';
    return request(`/account/notices${qs}`, { method: 'GET', signal });
  }

  async function markAccountNoticeRead(noticeId) {
    const safeId = safeSegment(noticeId, 'noticeId');
    return request(`/account/notices/${safeId}/read`, { method: 'POST' });
  }

  async function getChatAiExclusion(conversationId, { signal } = {}) {
    const ownerGeneration = generation;
    const path = `/chat/conversations/${safeSegment(conversationId, 'conversationId')}/ai-opt-out`;
    const state = await request(path, { signal });
    assertFresh(ownerGeneration);
    if (state?.conversationId !== conversationId || typeof state.aiOptOut !== 'boolean') {
      throw new TypeError('Missing chat preference');
    }
    return {
      enabled: state.aiOptOut,
      async save(enabled, { signal } = {}) {
        assertFresh(ownerGeneration);
        if (typeof enabled !== 'boolean') throw new TypeError('Expected a boolean');
        const saved = await request(path, { method: enabled ? 'PUT' : 'DELETE', signal });
        assertFresh(ownerGeneration);
        if (saved?.conversationId !== conversationId || saved.aiOptOut !== enabled) {
          throw new Error('Chat preference not confirmed');
        }
      },
    };
  }

  async function getMyProfile() {
    return request('/account/me', { method: 'GET' });
  }

  async function updateMyProfile({ displayName, bio } = {}) {
    const body = {};
    if (displayName !== undefined) body.displayName = displayName;
    if (bio !== undefined) body.bio = bio;
    return request('/account/me', { method: 'PATCH', body });
  }

  async function listActivity({ limit, cursor } = {}) {
    const params = new URLSearchParams();
    if (limit !== undefined && limit !== null) params.set('limit', String(limit));
    if (cursor) params.set('cursor', String(cursor));
    const qs = params.toString();
    return request(`/activity${qs ? `?${qs}` : ''}`, { method: 'GET' });
  }

  async function getActivityUnreadCount() {
    return request('/activity/unread-count', { method: 'GET' });
  }

  async function markActivityRead(ids = null) {
    return request('/activity/read', {
      method: 'POST',
      body: ids ? { ids } : {},
    });
  }

  async function linkPhone(phone, password) {
    const body = password ? { phone, password } : { phone };
    return request('/account/phone', { method: 'PUT', body });
  }

  async function requestEmailLink(email, password, proof) {
    const body = { email };
    if (typeof password === 'string' && password.length > 0) {
      body.password = password;
    } else if (proof) {
      body.googleIdToken = proof.googleIdToken;
      body.googleNonce = proof.googleNonce;
    }
    return request('/account/email', { method: 'PUT', body });
  }

  async function verifyEmailLink(code) {
    return request('/account/email/verify', { method: 'POST', body: { code } });
  }

  async function getLinkedIdentities() {
    return request('/account/identities', { method: 'GET' });
  }

  async function requestGoogleLinkNonce(recoveryEmail) {
    const activeGeneration = generation;
    assertFresh(activeGeneration);
    const accessToken = session.accessToken;
    if (session.expiresAt <= Date.now() + GOOGLE_LINK_NONCE_MIN_REMAINING_MS) {
      await refreshAccess(accessToken, activeGeneration);
    }
    const body = recoveryEmail ? { recoveryEmail } : {};
    return request('/account/identities/google/nonce', { method: 'POST', body });
  }

  async function linkGoogle(idToken, nonce, password) {
    return request('/account/identities/google', { method: 'POST', body: { idToken, nonce, password } });
  }

  async function unlinkGoogle(password) {
    return request('/account/identities/google', { method: 'DELETE', body: { password } });
  }

  function getAccessToken() {
    return session ? session.accessToken : null;
  }

  function safeSegment(value, name) {
    const clean = typeof value === 'string' ? value.trim() : '';
    if (!clean || clean.includes('/') || clean.includes('..') || /\s/.test(clean)) {
      throw new TypeError(`${name} must be a non-empty identifier`);
    }
    return encodeURIComponent(clean);
  }

  async function listConversations({ limit, cursor, archived } = {}) {
    const params = new URLSearchParams();
    if (limit !== undefined && limit !== null) params.set('limit', String(limit));
    if (cursor) params.set('cursor', String(cursor));
    if (archived !== undefined && archived !== null) params.set('archived', String(Boolean(archived)));
    const qs = params.toString();
    return request(`/chat/conversations${qs ? `?${qs}` : ''}`, { method: 'GET' });
  }

  async function createGroupConversation(input = {}, options = {}) {
    // Older desktop clients pass the title and member array separately.
    const legacy = typeof input === 'string';
    const { title, memberIds } = legacy ? { title: input, memberIds: options } : input;
    const signal = legacy ? undefined : options.signal;
    const cleanTitle = typeof title === 'string' ? title.trim() : '';
    if (!cleanTitle || cleanTitle.length > 80) {
      throw new TypeError('Group title must be 1-80 characters');
    }
    const ids = Array.isArray(memberIds)
      ? [...new Set(memberIds.map((id) => (typeof id === 'string' ? id.trim() : '')).filter(Boolean))]
      : [];
    if (ids.length < 2 || ids.length > 200) {
      throw new TypeError('Group needs at least two other members');
    }
    return request('/chat/conversations/group', {
      method: 'POST',
      body: { title: cleanTitle, memberIds: ids }, signal,
    });
  }

  async function getActiveFriends() {
    return request('/chat/friends/active', { method: 'GET', cache: 'no-store' });
  }

  async function getFriendOverview() {
    return request('/chat/friends/overview', { method: 'GET' });
  }

  async function changeFriendship(userId, action) {
    if (!['request', 'accept', 'decline', 'cancel', 'hide'].includes(action)) {
      throw new TypeError('Invalid friend action');
    }
    return request(`/chat/friends/${safeSegment(userId, 'userId')}/${action}`, { method: 'POST' });
  }

  async function followAuthor(authorId) {
    return request(`/authors/${safeSegment(authorId, 'authorId')}/follow`, { method: 'PUT' });
  }

  async function unfollowAuthor(authorId) {
    return request(`/authors/${safeSegment(authorId, 'authorId')}/follow`, { method: 'DELETE' });
  }

  async function listAuthorFollowers(authorId, cursor = null, limit = 30) {
    const params = new URLSearchParams({ limit: String(limit) });
    if (cursor) params.set('cursor', cursor);
    return request(`/authors/${safeSegment(authorId, 'authorId')}/followers?${params.toString()}`, { method: 'GET' });
  }

  async function listAuthorFollowing(authorId, cursor = null, limit = 30) {
    const params = new URLSearchParams({ limit: String(limit) });
    if (cursor) params.set('cursor', cursor);
    return request(`/authors/${safeSegment(authorId, 'authorId')}/following?${params.toString()}`, { method: 'GET' });
  }

  async function openDirectConversation(peerUserId) {
    return request('/chat/conversations/direct', {
      method: 'POST',
      body: { userId: peerUserId },
    });
  }

  async function listConversationPins(conversationId) {
    const conv = safeSegment(conversationId, 'conversationId');
    return request(`/chat/conversations/${conv}/pins`, { method: 'GET' });
  }

  async function pinConversationMessage(conversationId, messageId) {
    const conv = safeSegment(conversationId, 'conversationId');
    const msg = safeSegment(messageId, 'messageId');
    return request(`/chat/conversations/${conv}/pins`, {
      method: 'POST',
      body: { messageId: msg },
    });
  }

  async function unpinConversationMessage(conversationId, messageId) {
    const conv = safeSegment(conversationId, 'conversationId');
    const msg = safeSegment(messageId, 'messageId');
    return request(`/chat/conversations/${conv}/pins/${msg}`, { method: 'DELETE' });
  }

  async function setConversationArchived(conversationId, archived) {
    const conv = safeSegment(conversationId, 'conversationId');
    return request(`/chat/conversations/${conv}/archive`, {
      method: archived ? 'PUT' : 'DELETE',
    });
  }

  async function askConversation(conversationId, question, { signal, verifiedPriorTurns } = {}) {
    const conv = safeSegment(conversationId, 'conversationId');
    const text = typeof question === 'string' ? question.trim() : '';
    if (!text || text.length > 500) throw new TypeError('Expected a question of 1–500 characters');
    const body = { question: text, language: 'AUTO' };
    const prior = Array.isArray(verifiedPriorTurns)
      ? verifiedPriorTurns
        .filter((turn) => turn
          && typeof turn.question === 'string' && turn.question.trim()
          && typeof turn.answer === 'string' && turn.answer.trim()
          && typeof turn.receipt === 'string' && turn.receipt.trim())
        .slice(-3)
        .map((turn) => ({ question: turn.question, answer: turn.answer, receipt: turn.receipt }))
      : [];
    if (prior.length) body.verifiedPriorTurns = prior;
    return request(`/chat/conversations/${conv}/ask`, { method: 'POST', body, signal });
  }

  async function listMessages(conversationId, { beforeSeq, afterSeq, limit } = {}) {
    const conv = safeSegment(conversationId, 'conversationId');
    const params = new URLSearchParams();
    if (beforeSeq !== undefined && beforeSeq !== null) params.set('beforeSeq', String(beforeSeq));
    if (afterSeq !== undefined && afterSeq !== null) params.set('afterSeq', String(afterSeq));
    if (limit !== undefined && limit !== null) params.set('limit', String(limit));
    const qs = params.toString();
    return request(`/chat/conversations/${conv}/messages${qs ? `?${qs}` : ''}`, { method: 'GET' });
  }

  async function sendMessage(conversationId, { clientMessageId, type = 'TEXT', content = '', replyToId = null, attachmentIds = [] } = {}) {
    const conv = safeSegment(conversationId, 'conversationId');
    const payload = { clientMessageId, type, content };
    if (replyToId) payload.replyToId = replyToId;
    if (Array.isArray(attachmentIds) && attachmentIds.length) payload.attachmentIds = attachmentIds;
    return request(`/chat/conversations/${conv}/messages`, {
      method: 'POST',
      body: payload,
    });
  }

  async function editMessage(conversationId, messageId, content) {
    const conv = safeSegment(conversationId, 'conversationId');
    const msg = safeSegment(messageId, 'messageId');
    return request(`/chat/conversations/${conv}/messages/${msg}`, {
      method: 'PATCH',
      body: { content },
    });
  }

  async function deleteMessage(conversationId, messageId) {
    const conv = safeSegment(conversationId, 'conversationId');
    const msg = safeSegment(messageId, 'messageId');
    return request(`/chat/conversations/${conv}/messages/${msg}`, { method: 'DELETE' });
  }

  async function markConversationRead(conversationId, upToSeq) {
    const conv = safeSegment(conversationId, 'conversationId');
    return request(`/chat/conversations/${conv}/read`, {
      method: 'POST',
      body: { upToSeq },
    });
  }

  async function markConversationDelivered(conversationId, upToSeq) {
    const conv = safeSegment(conversationId, 'conversationId');
    return request(`/chat/conversations/${conv}/delivered`, {
      method: 'POST',
      body: { upToSeq },
    });
  }

  async function setMessageReaction(messageId, emoji, active) {
    const msg = safeSegment(messageId, 'messageId');
    const encodedEmoji = encodeURIComponent(String(emoji || '').trim());
    if (!encodedEmoji) {
      throw new TypeError('emoji is required');
    }
    return request(`/chat/messages/${msg}/reactions/${encodedEmoji}`, {
      method: active ? 'PUT' : 'DELETE',
    });
  }

  async function syncChatDelta({ watermarks, conversations, limitPerConv, since, syncVersion } = {}) {
    const rawList = Array.isArray(watermarks) ? watermarks : (Array.isArray(conversations) ? conversations : []);
    const normalized = rawList
      .filter((entry) => entry && entry.conversationId)
      .slice(0, 100)
      .map((entry) => {
        const item = {
          conversationId: entry.conversationId,
          lastSeq: Number.isFinite(entry.lastSeq) ? entry.lastSeq : 0,
        };
        if (Number.isFinite(entry.reactionCursor)) item.reactionCursor = entry.reactionCursor;
        if (Number.isFinite(entry.changeCursor)) item.changeCursor = entry.changeCursor;
        if (Number.isFinite(entry.generation) && entry.generation >= 1) item.generation = entry.generation;
        return item;
      });
    const body = { watermarks: normalized };
    if (since) body.since = since;
    if (Number.isInteger(limitPerConv) && limitPerConv > 0) body.limitPerConv = limitPerConv;
    if (Number.isInteger(syncVersion)) body.syncVersion = syncVersion;
    return request('/chat/sync', { method: 'POST', body });
  }

  async function uploadGroupAvatar(conversationId, file) {
    const conv = safeSegment(conversationId, 'conversationId');
    const form = new FormData();
    form.append('file', file);
    return request(`/chat/conversations/${conv}/avatar`, { method: 'POST', body: form });
  }

  async function uploadChatAttachment(fileOrForm, { width, height } = {}) {
    let form;
    if (typeof FormData !== 'undefined' && fileOrForm instanceof FormData) {
      form = fileOrForm;
    } else {
      form = new FormData();
      form.append('file', fileOrForm);
      if (Number.isInteger(width) && width > 0) form.append('width', String(width));
      if (Number.isInteger(height) && height > 0) form.append('height', String(height));
    }
    return request('/chat/attachments', { method: 'POST', body: form });
  }

  async function fetchChatAttachmentBlob(attachmentIdOrPath, { signal } = {}) {
    const raw = String(attachmentIdOrPath || '').trim();
    const match = raw.match(/^\/api\/(?:social\/v1\/chat|v1)\/attachments\/([^/?#]+?)(?:\/content)?$/);
    const id = safeSegment(match ? match[1] : raw, 'attachmentId');
    return request(`/chat/attachments/${id}/content`, { method: 'GET', signal, asBlob: true });
  }

  async function setConversationWallpaper(conversationId, { key = null, dim = 0 } = {}) {
    const conv = safeSegment(conversationId, 'conversationId');
    const normalizedKey = typeof key === 'string' && key.trim() ? key.trim() : null;
    const clampedDim = normalizedKey == null ? 0 : Math.max(0, Math.min(100, Math.round(Number(dim) || 0)));
    return request(`/chat/conversations/${conv}/wallpaper`, {
      method: 'PUT',
      body: { key: normalizedKey, dim: clampedDim },
    });
  }

  async function clearConversationWallpaper(conversationId) {
    const conv = safeSegment(conversationId, 'conversationId');
    return request(`/chat/conversations/${conv}/wallpaper`, { method: 'DELETE' });
  }

  async function uploadConversationWallpaperPhoto(conversationId, file, dim = 20) {
    const conv = safeSegment(conversationId, 'conversationId');
    const form = (typeof FormData !== 'undefined' && file instanceof FormData)
      ? file
      : (() => {
        const fd = new FormData();
        fd.append('file', file);
        return fd;
      })();
    const params = new URLSearchParams();
    if (Number.isFinite(Number(dim))) {
      params.set('dim', String(Math.max(0, Math.min(100, Math.round(Number(dim))))));
    }
    const qs = params.toString();
    return request(`/chat/conversations/${conv}/wallpaper/photo${qs ? `?${qs}` : ''}`, {
      method: 'POST',
      body: form,
    });
  }

  async function fetchConversationWallpaperBlob(conversationId, version, { signal } = {}) {
    const conv = safeSegment(conversationId, 'conversationId');
    const v = typeof version === 'string' && version.trim() ? `?v=${encodeURIComponent(version.trim())}` : '';
    return request(`/chat/conversations/${conv}/wallpaper/photo${v}`, {
      method: 'GET',
      signal,
      asBlob: true,
    });
  }

  // Authenticated map proxy reads. Tiles return blobs because a raw <img> cannot
  // carry the session bearer token; the caller wraps the blob in an object URL.
  async function fetchMapTileBlob(z, x, y, { signal } = {}) {
    return request(`/chat/maps/tiles/${Number(z)}/${Number(x)}/${Number(y)}.png`, { method: 'GET', signal, asBlob: true });
  }

  async function searchPlaces(query, limit) {
    const params = new URLSearchParams({ q: String(query || '') });
    if (limit != null) params.set('limit', String(limit));
    return request(`/chat/maps/search?${params.toString()}`, { method: 'GET' });
  }

  async function reverseGeocode(lat, lon) {
    const params = new URLSearchParams({ lat: String(lat), lon: String(lon) });
    return request(`/chat/maps/reverse?${params.toString()}`, { method: 'GET' });
  }

  async function searchChatUsers(rawQuery) {
    const trimmed = String(rawQuery || '').trim();
    const params = new URLSearchParams();
    if (trimmed.includes('@')) {
      params.set('email', trimmed);
    } else if (/^\+?[0-9\s().-]{7,}$/.test(trimmed)) {
      const compact = trimmed.replace(/[\s().-]/g, '');
      const e164 = (compact.startsWith('0') && /^0\d{8,10}$/.test(compact))
        ? `+84${compact.slice(1)}`
        : (compact.startsWith('+') ? compact : `+${compact}`);
      params.set('phone', e164);
    } else {
      params.set('q', trimmed);
    }
    return request(`/chat/users/search?${params.toString()}`, { method: 'GET' });
  }

  async function setActiveConversationPresence(conversationId) {
    if (!conversationId) return null;
    return request('/presence/active-conversation', {
      method: 'POST',
      body: { conversationId },
    });
  }

  async function clearActiveConversationPresence({ keepalive = false } = {}) {
    if (keepalive && session?.accessToken) {
      try {
        await fetchImpl(`${API}/presence/active-conversation`, {
          method: 'DELETE',
          headers: { Authorization: `Bearer ${session.accessToken}` },
          credentials: 'omit',
          cache: 'no-store',
          redirect: 'error',
          keepalive: true,
        });
      } catch {
        // Best-effort unload/blur presence clear.
      }
      return null;
    }
    return request('/presence/active-conversation', { method: 'DELETE' });
  }

  async function listChatContacts() {
    return request('/chat/contacts', { method: 'GET' });
  }

  async function updateChatContactAlias(userId, aliasName) {
    const normalized = aliasName == null ? null : String(aliasName).trim();
    return request(`/chat/contacts/${safeSegment(userId, 'userId')}`, {
      method: 'PATCH',
      body: { aliasName: normalized ? normalized : null },
    });
  }

  async function getCallIceConfig() {
    return request('/chat/calls/ice-config', { method: 'GET' });
  }

  async function getCallOffer(callId) {
    return request(`/chat/calls/${safeSegment(callId, 'callId')}/offer`, { method: 'GET' });
  }

  function idempotencyHeaders(idempotencyKey) {
    const key = typeof idempotencyKey === 'string' && idempotencyKey.trim()
      ? idempotencyKey.trim()
      : randomIdempotencyKey();
    return { 'Idempotency-Key': key };
  }

  async function listMyBots({ limit = 20, cursor = null, signal } = {}) {
    const params = new URLSearchParams({ limit: String(limit) });
    if (cursor) params.set('cursor', String(cursor));
    return request(`/bots/me?${params.toString()}`, { method: 'GET', signal });
  }

  async function getMyBot(botId, { signal } = {}) {
    return request(`/bots/me/${safeSegment(botId, 'botId')}`, { method: 'GET', signal });
  }

  async function createMyBot({ username, displayName, description, idempotencyKey } = {}, { signal } = {}) {
    const body = { username, displayName };
    if (description !== undefined && description !== null && description !== '') {
      body.description = description;
    }
    return request('/bots/me', {
      method: 'POST',
      headers: idempotencyHeaders(idempotencyKey),
      body,
      signal,
    });
  }

  async function updateMyBot(botId, patch = {}, { signal } = {}) {
    const body = {};
    if (patch.displayName !== undefined) body.displayName = patch.displayName;
    if (patch.description !== undefined) body.description = patch.description;
    if (patch.enabled !== undefined) body.enabled = Boolean(patch.enabled);
    return request(`/bots/me/${safeSegment(botId, 'botId')}`, {
      method: 'PATCH',
      body,
      signal,
    });
  }

  async function replaceMyBotCommands(botId, commands = [], { signal } = {}) {
    return request(`/bots/me/${safeSegment(botId, 'botId')}/commands`, {
      method: 'PUT',
      body: { commands },
      signal,
    });
  }

  async function rotateMyBotToken(botId, idempotencyKey, { signal } = {}) {
    return request(`/bots/me/${safeSegment(botId, 'botId')}/token/rotate`, {
      method: 'POST',
      headers: idempotencyHeaders(idempotencyKey),
      signal,
    });
  }

  async function revokeMyBotToken(botId, { signal } = {}) {
    return request(`/bots/me/${safeSegment(botId, 'botId')}/token`, {
      method: 'DELETE',
      signal,
    });
  }

  async function deleteMyBot(botId, { signal } = {}) {
    return request(`/bots/me/${safeSegment(botId, 'botId')}`, {
      method: 'DELETE',
      signal,
    });
  }

  async function getMyBotDelivery(botId, { signal } = {}) {
    return request(`/bots/me/${safeSegment(botId, 'botId')}/delivery`, {
      method: 'GET',
      signal,
    });
  }

  async function putMyBotWebhook(botId, body = {}, { signal } = {}) {
    return request(`/bots/me/${safeSegment(botId, 'botId')}/webhook`, {
      method: 'PUT',
      body,
      signal,
    });
  }

  async function deleteMyBotWebhook(botId, dropPendingUpdates = false, { signal } = {}) {
    const qs = dropPendingUpdates ? '?dropPendingUpdates=true' : '?dropPendingUpdates=false';
    return request(`/bots/me/${safeSegment(botId, 'botId')}/webhook${qs}`, {
      method: 'DELETE',
      signal,
    });
  }

  async function testMyBotWebhook(botId, { signal } = {}) {
    return request(`/bots/me/${safeSegment(botId, 'botId')}/webhook/test`, {
      method: 'POST',
      signal,
    });
  }

  async function listBots({ signal } = {}) {
    return request('/bots', { method: 'GET', signal });
  }

  async function discoverBots({ q = '', limit = 20, cursor = null, signal } = {}) {
    const params = new URLSearchParams({ limit: String(limit) });
    if (q && String(q).trim()) params.set('q', String(q).trim());
    if (cursor) params.set('cursor', String(cursor));
    return request(`/bots/discover?${params.toString()}`, { method: 'GET', signal });
  }

  async function getConversationBots(conversationId, { signal } = {}) {
    return request(`/chat/conversations/${safeSegment(conversationId, 'conversationId')}/bots`, {
      method: 'GET',
      signal,
    });
  }

  async function installConversationBot(conversationId, username, { signal } = {}) {
    return request(`/chat/conversations/${safeSegment(conversationId, 'conversationId')}/bots/${safeSegment(username, 'username')}`, {
      method: 'PUT',
      signal,
    });
  }

  async function removeConversationBot(conversationId, username, { signal } = {}) {
    return request(`/chat/conversations/${safeSegment(conversationId, 'conversationId')}/bots/${safeSegment(username, 'username')}`, {
      method: 'DELETE',
      signal,
    });
  }

  async function refreshAccess(capturedAccessToken, activeGeneration) {
    assertFresh(activeGeneration);
    if (session.accessToken !== capturedAccessToken) {
      return session.accessToken;
    }
    if (!refreshInFlight) {
      const refreshGeneration = generation;
      const { logoutProof } = session;
      const expectedUserId = session.user && typeof session.user.id === 'string' ? session.user.id : null;
      refreshInFlight = (async () => {
        try {
          let payload;
          let refreshedProof;
          try {
            const response = await withSessionLock(() => fetchImpl(`${API}/session/refresh`, {
              method: 'POST',
              headers: {
                'Content-Type': 'application/json',
                'Idempotency-Key': randomIdempotencyKey(),
                ...SOCIAL_CLIENT_HEADER,
                ...logoutProofHeaders(logoutProof),
              },
              body: JSON.stringify({}),
              credentials: 'same-origin',
              cache: 'no-store',
              redirect: 'error',
            }));
            payload = await readPayload(response, false);
            if (!response.ok) {
              // Missing or expired protected cookies return 400 and are cleared
              // by the server. Only retry explicit throttling or server errors.
              if (response.status === 429 || response.status >= 500) {
                throw apiError(response, payload);
              }
              throw new SocialSessionError();
            }
            refreshedProof = readLogoutProof(response);
          } catch (error) {
            if (error instanceof SocialApiError) {
              throw error;
            }
            clearMatching(refreshGeneration);
            if (error instanceof SocialSessionError) {
              throw error;
            }
            throw new SocialSessionError();
          }
          if (!validSession(payload, refreshedProof) || refreshedProof !== logoutProof) {
            clearMatching(refreshGeneration);
            throw new SocialSessionError('Refresh response did not include session tokens');
          }
          if (generation !== refreshGeneration || !session) {
            throw new SocialSessionError();
          }
          // The refresh cookie is shared by every tab in this origin. Another
          // tab signing in must not silently turn this tab's retried request
          // into a different account's session.
          if (expectedUserId && payload.user?.id !== expectedUserId) {
            clearMatching(refreshGeneration);
            throw new SocialSessionError('Refresh response switched accounts');
          }
          storeSession(payload, refreshedProof);
          return payload.accessToken;
        } finally {
          if (generation === refreshGeneration) {
            refreshInFlight = null;
          }
        }
      })();
    }
    return refreshInFlight;
  }

  async function authorizedRequest(fullUrl, { method = 'GET', body, headers: extraHeaders, signal, asBlob = false, withStatus = false, keepalive = false } = {}) {
    const activeGeneration = generation;
    assertFresh(activeGeneration);

    let accessToken = session.accessToken;
    if (session.expiresAt <= Date.now()) {
      accessToken = await refreshAccess(accessToken, activeGeneration);
    }

    const send = (token) => {
      const headers = {};
      if (extraHeaders && typeof extraHeaders === 'object') {
        for (const [key, value] of Object.entries(extraHeaders)) {
          if (value !== undefined && value !== null && key.toLowerCase() !== 'authorization') {
            headers[key] = String(value);
          }
        }
      }
      headers.Authorization = `Bearer ${token}`;
      const init = {
        method,
        headers,
        credentials: 'omit',
        // JSON and mutations must stay out of the HTTP cache. Authenticated
        // blob GETs (feed media, attachments, avatars) may keep an ETag
        // validator, but every reuse must revalidate with the API so a 24h
        // private media cache cannot bypass authorization or outlive a session
        // on a shared browser.
        cache: asBlob && method === 'GET' ? 'no-cache' : 'no-store',
        redirect: 'error',
      };
      if (signal) {
        init.signal = signal;
      }
      if (keepalive) {
        init.keepalive = true;
      }
      if (body instanceof FormData) {
        // The browser mints the multipart boundary; setting Content-Type
        // manually would drop it. The same FormData object is reused verbatim
        // when a single 401 replay resends the request.
        init.body = body;
      } else if (body !== undefined) {
        headers['Content-Type'] = 'application/json';
        init.body = JSON.stringify(body);
      }
      return fetchImpl(fullUrl, init);
    };

    let response = await send(accessToken);
    if (response.status === 401) {
      const errorPayload = typeof response.clone === 'function'
        ? await readPayload(response.clone(), false)
        : null;
      const errCode = errorPayload?.error?.code;
      if (errCode === 'WRONG_PASSWORD' || errCode === 'INVALID_CREDENTIALS') {
        assertFresh(activeGeneration);
        throw apiError(response, errorPayload);
      }
      const renewedToken = await refreshAccess(accessToken, activeGeneration);
      assertFresh(activeGeneration);
      response = await send(renewedToken);
      if (response.status === 401) {
        const replayPayload = typeof response.clone === 'function'
          ? await readPayload(response.clone(), false)
          : null;
        const replayCode = replayPayload?.error?.code;
        if (replayCode === 'WRONG_PASSWORD' || replayCode === 'INVALID_CREDENTIALS') {
          assertFresh(activeGeneration);
          throw apiError(response, replayPayload);
        }
        clearMatching(activeGeneration);
        throw new SocialSessionError();
      }
    }
    const payload = await parseResponse(response, asBlob);
    assertFresh(activeGeneration);
    return withStatus ? { status: response.status, payload } : payload;
  }

  async function request(path, options = {}) {
    if (!validApiPath(path)) {
      throw new TypeError('Social API paths must be relative same-origin paths beneath the API prefix');
    }
    return authorizedRequest(`${API}${path}`, options);
  }

  async function requestFile(path, { signal } = {}) {
    if (!validFilePath(path)) {
      throw new TypeError('File paths must be relative same-origin /api/v1/files/ paths');
    }
    return authorizedRequest(path, { method: 'GET', signal, asBlob: true });
  }

  async function logout() {
    if (!session) {
      return { local: true, revoked: false, status: 0 };
    }
    const { accessToken, logoutProof } = session;
    clearSession();
    try {
      const response = await withSessionLock(() => fetchImpl(`${API}/session/logout`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${accessToken}`,
          ...SOCIAL_CLIENT_HEADER,
          ...logoutProofHeaders(logoutProof),
        },
        body: JSON.stringify({}),
        credentials: 'same-origin',
        cache: 'no-store',
        redirect: 'error',
      }));
      return { local: true, revoked: response.status === 204, status: response.status };
    } catch {
      return { local: true, revoked: false, status: 0, networkError: true };
    }
  }

  return {
    login,
    restoreSession,
    discardRestore: clearSession,
    logout,
    request,
    requestFile,
    requestEmailSignupCode,
    registerWithEmail,
    registerWithPhone,
    requestPasswordReset,
    confirmPasswordReset,
    requestGoogleSignInNonce,
    signInWithGoogle,
    getMyProfile,
    getAiPrivacy,
    getCommunicationSettings,
    syncPreferredLanguage,
    subscribeWebPush,
    unsubscribeWebPush,
    getAccountNotices,
    markAccountNoticeRead,
    getChatAiExclusion,
    updateMyProfile,
    listActivity,
    getActivityUnreadCount,
    markActivityRead,
    linkPhone,
    requestEmailLink,
    verifyEmailLink,
    getLinkedIdentities,
    requestGoogleLinkNonce,
    linkGoogle,
    unlinkGoogle,
    getAccessToken,
    listConversations,
    openDirectConversation,
    createGroupConversation,
    getFriendOverview,
    getActiveFriends,
    changeFriendship,
    followAuthor,
    unfollowAuthor,
    listAuthorFollowers,
    listAuthorFollowing,
    listConversationPins,
    pinConversationMessage,
    unpinConversationMessage,
    setConversationArchived,
    askConversation,
    listMessages,
    sendMessage,
    editMessage,
    deleteMessage,
    markConversationRead,
    markConversationDelivered,
    setMessageReaction,
    syncChatDelta,
    uploadGroupAvatar,
    uploadChatAttachment,
    fetchChatAttachmentBlob,
    setConversationWallpaper,
    clearConversationWallpaper,
    uploadConversationWallpaperPhoto,
    fetchConversationWallpaperBlob,
    fetchMapTileBlob,
    searchPlaces,
    reverseGeocode,
    searchChatUsers,
    listChatContacts,
    updateChatContactAlias,
    getCallIceConfig,
    getCallOffer,
    listMyBots,
    getMyBot,
    createMyBot,
    updateMyBot,
    replaceMyBotCommands,
    rotateMyBotToken,
    revokeMyBotToken,
    deleteMyBot,
    getMyBotDelivery,
    putMyBotWebhook,
    deleteMyBotWebhook,
    testMyBotWebhook,
    listBots,
    discoverBots,
    getConversationBots,
    installConversationBot,
    removeConversationBot,
    setActiveConversationPresence,
    clearActiveConversationPresence,
  };
}
