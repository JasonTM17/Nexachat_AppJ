// Safe Web Storage helpers. Browsers with site data blocked (sandboxed
// iframes, lockdown mode, storage-disabled profiles) throw SecurityError on
// every localStorage/sessionStorage access, including the property getter.
// The console must still boot and keep working, so every read/write goes
// through these wrappers; a failed write is kept in an in-memory fallback for
// the lifetime of the page instead of crashing the UI.

export type StorageKind = 'local' | 'session';

const fallback: Record<StorageKind, Map<string, string>> = {
  local: new Map(),
  session: new Map(),
};

function storeOf(kind: StorageKind): Storage {
  return kind === 'local' ? window.localStorage : window.sessionStorage;
}

export function safeStorageGet(kind: StorageKind, key: string): string | null {
  const memory = fallback[kind];
  // A key whose last write failed lives only in memory; prefer it so a newer
  // in-memory value is never shadowed by an older stored one.
  if (memory.has(key)) return memory.get(key) ?? null;
  try {
    return storeOf(kind).getItem(key);
  } catch {
    return null;
  }
}

export function safeStorageSet(kind: StorageKind, key: string, value: string): void {
  const memory = fallback[kind];
  try {
    storeOf(kind).setItem(key, value);
    memory.delete(key);
  } catch {
    memory.set(key, value);
  }
}

export function safeStorageRemove(kind: StorageKind, key: string): void {
  fallback[kind].delete(key);
  try {
    storeOf(kind).removeItem(key);
  } catch {
    // Memory fallback already cleared; storage is unavailable.
  }
}
