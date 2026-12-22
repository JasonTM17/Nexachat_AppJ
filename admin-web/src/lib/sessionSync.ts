// Cross-tab admin session lifecycle signals. A BroadcastChannel carries the
// fast path, while a localStorage marker covers tabs where BroadcastChannel is
// unavailable or suspended and is re-checked when a tab becomes visible again.
// No token material is ever written to localStorage: the payload only carries
// a random event id, the end reason, a per-tab id and a timestamp.

export type SessionEndReason = 'signout' | 'expired';

export interface SessionEndEvent {
  source: string;
  id: string;
  type: SessionEndReason;
  at: number;
}

export const SESSION_SYNC_CHANNEL = 'nexachat-admin-session-events';
export const SESSION_SYNC_STORAGE_KEY = 'admin.sessionEvent';
const BASELINE_KEY = 'admin.sessionEventBaseline';

function newId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;
}

let tabId = '';
function currentTabId(): string {
  if (!tabId) tabId = newId();
  return tabId;
}

function parseEvent(value: unknown): SessionEndEvent | null {
  let raw = value;
  if (typeof value === 'string') {
    try {
      raw = JSON.parse(value);
    } catch {
      return null;
    }
  }
  if (!raw || typeof raw !== 'object') return null;
  const { source, id, type, at } = raw as Partial<SessionEndEvent>;
  if (typeof source !== 'string' || !source) return null;
  if (typeof id !== 'string' || !id) return null;
  if (type !== 'signout' && type !== 'expired') return null;
  return {
    source,
    id,
    type,
    at: typeof at === 'number' && Number.isFinite(at) ? at : 0,
  };
}

function readStoredEvent(): SessionEndEvent | null {
  try {
    if (typeof localStorage === 'undefined') return null;
    return parseEvent(localStorage.getItem(SESSION_SYNC_STORAGE_KEY));
  } catch {
    return null;
  }
}

// The baseline lives in sessionStorage so each tab remembers which signal it
// has already handled without ever touching localStorage with token data.
// `undefined` means sessionStorage itself is unavailable, in which case the
// in-memory fallback still deduplicates within this page.
let lastSeenMemory = '';
function readBaseline(): string | undefined {
  try {
    return sessionStorage.getItem(BASELINE_KEY) ?? '';
  } catch {
    return undefined;
  }
}

function rememberSeen(id: string): void {
  lastSeenMemory = id;
  try {
    sessionStorage.setItem(BASELINE_KEY, id);
  } catch {
    // Memory fallback covers storage-restricted browsers.
  }
}

/**
 * Record the latest cross-tab signal as already accounted for. Called when a
 * fresh session is stored so sign-out signals from before this login do not
 * tear down the new session on the next visibility check.
 */
export function rememberSessionBaseline(): void {
  lastSeenMemory = readStoredEvent()?.id ?? '';
  try {
    sessionStorage.setItem(BASELINE_KEY, lastSeenMemory);
  } catch {
    // Memory fallback covers storage-restricted browsers.
  }
}

/** Notify other tabs that this tab signed out or its session expired. */
export function broadcastSessionEnd(type: SessionEndReason): void {
  const event: SessionEndEvent = {
    source: currentTabId(),
    id: newId(),
    type,
    at: Date.now(),
  };
  try {
    if (typeof BroadcastChannel === 'function') {
      const channel = new BroadcastChannel(SESSION_SYNC_CHANNEL);
      channel.postMessage(event);
      channel.close();
    }
  } catch {
    // The localStorage marker below is the fallback path.
  }
  try {
    if (typeof localStorage !== 'undefined') {
      localStorage.setItem(SESSION_SYNC_STORAGE_KEY, JSON.stringify(event));
    }
  } catch {
    // Storage can be unavailable; BroadcastChannel may still have delivered.
  }
}

/**
 * Subscribe to session-end signals from other tabs. Returns an unsubscribe
 * function that closes the channel and removes DOM listeners.
 */
export function subscribeSessionEnd(
  handler: (reason: SessionEndReason) => void,
): () => void {
  const receive = (raw: unknown) => {
    const event = parseEvent(raw);
    if (!event) return;
    if (event.source === currentTabId()) return;
    const baseline = readBaseline();
    if (baseline === undefined) {
      if (lastSeenMemory === event.id) return;
    } else if (baseline === event.id) {
      return;
    }
    rememberSeen(event.id);
    handler(event.type);
  };

  let channel: BroadcastChannel | null = null;
  try {
    if (typeof BroadcastChannel === 'function') {
      channel = new BroadcastChannel(SESSION_SYNC_CHANNEL);
      channel.onmessage = (message: MessageEvent) => receive(message.data);
    }
  } catch {
    channel = null;
  }

  const onStorage = (event: StorageEvent) => {
    if (event.key !== SESSION_SYNC_STORAGE_KEY || event.newValue === null) return;
    receive(event.newValue);
  };
  const onVisibility = () => {
    if (document.visibilityState !== 'visible') return;
    const stored = readStoredEvent();
    if (stored) receive(stored);
  };

  window.addEventListener('storage', onStorage);
  document.addEventListener('visibilitychange', onVisibility);
  return () => {
    channel?.close();
    channel = null;
    window.removeEventListener('storage', onStorage);
    document.removeEventListener('visibilitychange', onVisibility);
  };
}
