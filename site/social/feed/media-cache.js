/**
 * Cache authenticated media per session and kind. A pending load is shared by
 * all its consumers. Eviction invalidates its token even if the same path is
 * immediately requested again, so a stale response cannot publish a blob URL.
 */
export function createMediaCache({ fetchBlob, accepts, url, timeoutMs = 0 }) {
  const entries = new Map();

  function load(key) {
    const current = entries.get(key);
    if (current) return current.pending;
    const entry = { pending: null, objectUrl: null, controller: new AbortController() };
    const timeout = timeoutMs ? setTimeout(() => entry.controller.abort(), timeoutMs) : null;
    entry.pending = fetchBlob(key, entry.controller.signal).then((blob) => {
      if (entries.get(key) !== entry) throw new Error('stale media request');
      if (!blob || !accepts(blob.type)) throw new Error('unsupported media type');
      entry.objectUrl = url.createObjectURL(blob);
      return entry.objectUrl;
    }).catch((error) => {
      if (entries.get(key) === entry) entries.delete(key);
      throw error;
    }).finally(() => clearTimeout(timeout));
    entries.set(key, entry);
    return entry.pending;
  }

  function evict(key) {
    const entry = entries.get(key);
    entries.delete(key);
    if (entry && !entry.objectUrl) entry.controller.abort();
    if (entry?.objectUrl) url.revokeObjectURL(entry.objectUrl);
  }

  function retain(keys) {
    for (const key of entries.keys()) {
      if (!keys.has(key)) evict(key);
    }
  }

  return {
    load, evict, retain,
    has: (key) => entries.has(key),
    peek: (key) => entries.get(key)?.objectUrl,
    clear: () => retain(new Set()),
  };
}
