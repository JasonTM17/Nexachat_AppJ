import { WALLPAPER_PRESETS } from './social-wallpaper.js';

const endpoint = '/account/wallpaper';
const MAX_BYTES = 512 * 1024;

// Only personal backgrounds are kept locally. Store blobs directly, never data URLs in localStorage.
async function personalBackground(userId, value) {
  const db = await new Promise((resolve, reject) => {
    const request = indexedDB.open('nexa.appearance', 1);
    request.onupgradeneeded = () => request.result.createObjectStore('wallpapers');
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
  try {
    return await new Promise((resolve, reject) => {
      const tx = db.transaction('wallpapers', value === undefined ? 'readonly' : 'readwrite');
      const store = tx.objectStore('wallpapers');
      const op = value === undefined ? store.get(userId) : value ? store.put(value, userId) : store.delete(userId);
      tx.oncomplete = () => resolve(op.result);
      tx.onabort = () => reject(tx.error);
    });
  } finally { db.close(); }
}

function decode(data) {
  if (!data || typeof data !== 'object') throw new Error('wallpaper');
  if (!data.preset && !data.photo) return null;
  if (!data.revision || Boolean(data.photo) === Boolean(data.preset)) throw new Error('wallpaper');
  if (WALLPAPER_PRESETS.some(p => p.key === data.preset)) return data.preset;
  if (!data.photo || data.photo.length > 700000) throw new Error('wallpaper');
  const bytes = Uint8Array.from(atob(data.photo), c => c.charCodeAt(0));
  if (bytes.length > MAX_BYTES || bytes[0] !== 255 || bytes[1] !== 216) throw new Error('wallpaper');
  return new Blob([bytes], { type: 'image/jpeg' });
}

async function encode(photo) {
  if (photo.size > MAX_BYTES) throw new RangeError('photo');
  const bytes = new Uint8Array(await photo.arrayBuffer());
  let binary = '';
  for (let i = 0; i < bytes.length; i += 8192) binary += String.fromCharCode(...bytes.subarray(i, i + 8192));
  return btoa(binary);
}

// Each login has its own instance. Never persist the server photo in IndexedDB.
export function createBackground(client, id, apply) {
  let revision = null;
  let synced = false;
  let generation = 0;
  let active = true;
  let local;
  let current;
  let ready = false;
  let loading;
  let controller;
  let last = 0;
  function show(value) {
    if (value !== current) apply(value);
    current = value;
  }
  async function read(token) {
    const request = new AbortController();
    controller = request;
    const timeout = setTimeout(() => request.abort(), 6000);
    let data;
    try {
      data = await client.request(endpoint, { method: 'GET', cache: 'no-store', signal: request.signal });
    } finally {
      clearTimeout(timeout);
      controller = null;
    }
    if (!active || token !== generation) return;
    if (!revision || revision !== data?.revision) {
      const value = decode(data);
      revision = data.revision || null;
      synced = Boolean(value);
      show(value ?? local);
    }
    ready = true;
    last = Date.now();
  }
  function refresh(force = false) {
    if (loading) return loading;
    if (!active || (!force && Date.now() - last < 60000)) return Promise.resolve();
    loading = read(++generation).finally(() => { loading = null; });
    return loading;
  }
  return {
    get synced() { return synced; },
    get available() { return ready; },
    get current() { return current; },
    dispose() { active = false; controller?.abort(); },
    refresh,
    async start() {
      const token = generation;
      local = await personalBackground(id).catch(() => null);
      if (!active || token !== generation) return;
      show(local);
      await refresh();
    },
    async save(value, sync) {
      const token = ++generation;
      const shared = sync && value != null;
      if (shared || synced) {
        const body = { revision };
        if (shared && typeof value === 'string') body.preset = value;
        if (shared && value instanceof Blob) body.photo = await encode(value);
        if (!active || token !== generation) return;
        const data = await client.request(endpoint, { method: 'PUT', body });
        if (!active || token !== generation) return;
        const result = decode(data);
        if (Boolean(result) !== Boolean(shared)) throw new Error('wallpaper');
        revision = data.revision || null;
        synced = Boolean(result);
        last = Date.now();
        if (shared) {
          show(result);
          return;
        }
      }
      await personalBackground(id, value);
      if (!active || token !== generation) return;
      local = value;
      show(value);
    },
  };
}
