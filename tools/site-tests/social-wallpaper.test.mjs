import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createSocialClient } from '../../site/social/social-client.js';
import { initChatWallpaper, isPhotoKey, photoVersion, normalizeDimStep, WALLPAPER_PRESETS } from '../../site/social/social-wallpaper.js';

const HTML = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');

class SimpleNode {
  constructor(tagName, ownerDocument) {
    this.tagName = tagName.toUpperCase();
    this.ownerDocument = ownerDocument;
    this.parentElement = null;
    this._children = [];
    this._attrs = new Map();
    this._listeners = new Map();
    this._text = '';
    this.value = '';
    this.files = [];
    this.disabled = false;
    this.open = false;
    this.hidden = false;
    this.classList = {
      add: (...names) => {
        const set = new Set((this.getAttribute('class') || '').split(/\s+/).filter(Boolean));
        names.forEach((n) => set.add(n));
        this.setAttribute('class', [...set].join(' '));
      },
      remove: (...names) => {
        const set = new Set((this.getAttribute('class') || '').split(/\s+/).filter(Boolean));
        names.forEach((n) => set.delete(n));
        this.setAttribute('class', [...set].join(' '));
      },
      contains: (name) => (this.getAttribute('class') || '').split(/\s+/).includes(name),
      toggle: (name, force) => {
        const has = this.classList.contains(name);
        const want = typeof force === 'boolean' ? force : !has;
        if (want) this.classList.add(name);
        else this.classList.remove(name);
        return want;
      },
    };
  }
  get id() { return this._attrs.get('id') || ''; }
  get src() { return this._attrs.get('src') || ''; }
  set src(v) { this.setAttribute('src', String(v)); }
  get textContent() { return this._text + this._children.map((c) => c.textContent).join(''); }
  set textContent(v) { this._text = String(v ?? ''); this._children = []; }
  getAttribute(name) { return this._attrs.has(name) ? this._attrs.get(name) : null; }
  hasAttribute(name) { return this._attrs.has(name); }
  setAttribute(name, val) {
    this._attrs.set(name, String(val));
    if (name === 'hidden') this.hidden = true;
  }
  removeAttribute(name) {
    this._attrs.delete(name);
    if (name === 'hidden') this.hidden = false;
  }
  appendChild(child) {
    child.parentElement = this;
    this._children.push(child);
    return child;
  }
  append(...nodes) {
    for (const n of nodes) {
      if (typeof n !== 'string') this.appendChild(n);
    }
  }
  addEventListener(type, fn) {
    if (!this._listeners.has(type)) this._listeners.set(type, []);
    this._listeners.get(type).push(fn);
  }
  dispatchEvent(ev) {
    const list = this._listeners.get(ev.type) || [];
    for (const fn of list) fn(ev);
    return true;
  }
  click() {
    this.dispatchEvent({ type: 'click', target: this, preventDefault() {} });
  }
  showModal() { this.open = true; this.setAttribute('open', ''); }
  close() { this.open = false; this.removeAttribute('open'); }
  querySelectorAll(pred) {
    const out = [];
    const visit = (node) => {
      for (const child of node._children) {
        if (pred(child)) out.push(child);
        visit(child);
      }
    };
    visit(this);
    return out;
  }
}

function parseDoc(html) {
  const doc = {
    documentElement: null,
    createElement: (tag) => new SimpleNode(tag, doc),
    getElementById: (id) => doc.documentElement.querySelectorAll((n) => n.id === id)[0] || null,
  };
  const root = new SimpleNode('html', doc);
  doc.documentElement = root;
  const VOID = new Set(['meta', 'link', 'input', 'img', 'br', 'hr', 'path', 'circle']);
  const stack = [root];
  const re = /<!--[\s\S]*?-->|<\/([a-zA-Z][\w-]*)>|<([a-zA-Z][\w-]*)([^>]*)>|([^<]+)/g;
  let m;
  while ((m = re.exec(html))) {
    if (m[1]) {
      const closing = m[1].toUpperCase();
      while (stack.length > 1 && stack[stack.length - 1].tagName !== closing) stack.pop();
      if (stack.length > 1) stack.pop();
    } else if (m[2]) {
      const tag = m[2].toLowerCase();
      const raw = m[3] || '';
      const node = new SimpleNode(tag, doc);
      const are = /([a-zA-Z_:][\w:.-]*)(?:=(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+)))?/g;
      let am;
      while ((am = are.exec(raw))) {
        const val = am[2] !== undefined ? am[2] : (am[3] !== undefined ? am[3] : (am[4] !== undefined ? am[4] : ''));
        node.setAttribute(am[1], val);
      }
      stack[stack.length - 1].appendChild(node);
      if (!raw.endsWith('/') && !VOID.has(tag)) stack.push(node);
    }
  }
  return doc;
}

const flush = () => new Promise((r) => setTimeout(r, 0));

test('wallpaper helpers normalize dim steps and photo tokens', () => {
  assert.equal(WALLPAPER_PRESETS.length, 8);
  assert.equal(isPhotoKey('photo:abc123'), true);
  assert.equal(photoVersion('photo:abc123'), 'abc123');
  assert.equal(isPhotoKey('aurora'), false);
  assert.equal(photoVersion('photo: '), null);
  assert.equal(normalizeDimStep(37), 40);
  assert.equal(normalizeDimStep(120), 80);
});

test('social-client wallpaper endpoints hit expected paths, methods, and auth headers', async () => {
  const requests = [];
  const fetchMock = async (url, init = {}) => {
    requests.push({ url, init });
    if (String(url).includes('/session/refresh')) {
      return new Response(JSON.stringify({
        accessToken: 'tok-wp',
        refreshToken: 'ref-wp',
        expiresInSeconds: 900,
        user: { id: 'u1' },
      }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    }
    if (String(url).includes('/session/login')) {
      return new Response(JSON.stringify({
        accessToken: 'tok-wp',
        refreshToken: 'ref-wp',
        expiresInSeconds: 900,
        user: { id: 'u1' },
      }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    }
    if (String(url).endsWith('/wallpaper/photo?dim=30')) {
      return new Response(JSON.stringify({ wallpaperKey: 'photo:deadbeef', wallpaperDim: 30 }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    }
    if (String(url).includes('/wallpaper/photo?v=deadbeef')) {
      return new Response(new Uint8Array([1, 2, 3]), {
        status: 200,
        headers: { 'Content-Type': 'image/png' },
      });
    }
    return new Response(null, { status: 204 });
  };

  const client = createSocialClient(fetchMock);
  await client.login('+84900000001', 'secret');
  requests.length = 0;

  const convId = '11111111-1111-1111-1111-111111111111';
  await client.setConversationWallpaper(convId, { key: 'aurora', dim: 25 });
  const form = { append() {} };
  await client.uploadConversationWallpaperPhoto(convId, { size: 10 }, 30);
  const blob = await client.fetchConversationWallpaperBlob(convId, 'deadbeef');
  await client.clearConversationWallpaper(convId);

  const wpRequests = requests.filter((r) => String(r.url).includes('/conversations/'));
  assert.equal(wpRequests.length, 4);
  assert.equal(wpRequests[0].url, `/api/social/v1/chat/conversations/${convId}/wallpaper`);
  assert.equal(wpRequests[0].init.method, 'PUT');
  assert.equal(wpRequests[1].url, `/api/social/v1/chat/conversations/${convId}/wallpaper/photo?dim=30`);
  assert.equal(wpRequests[1].init.method, 'POST');
  assert.equal(wpRequests[2].url, `/api/social/v1/chat/conversations/${convId}/wallpaper/photo?v=deadbeef`);
  assert.equal(wpRequests[2].init.method, 'GET');
  assert.ok(blob instanceof Blob);
  assert.equal(wpRequests[3].url, `/api/social/v1/chat/conversations/${convId}/wallpaper`);
  assert.equal(wpRequests[3].init.method, 'DELETE');
  assert.ok(form);
});

test('initChatWallpaper applies presets, uploads custom photo, rejects invalid files, and clears cleanly', async () => {
  const doc = parseDoc(HTML);
  const revoked = [];
  const win = {
    URL: {
      createObjectURL: blob => blob.name ? 'blob:local-draft' : 'blob:wp-preview-1',
      revokeObjectURL: (u) => revoked.push(u),
    },
  };
  let active = { id: 'c-1', wallpaperKey: null, wallpaperDim: 0 };
  const apiCalls = [];
  const client = {
    setConversationWallpaper: async (id, body) => { apiCalls.push({ op: 'set', id, body }); },
    clearConversationWallpaper: async (id) => { apiCalls.push({ op: 'clear', id }); },
    uploadConversationWallpaperPhoto: async (id, file, dim) => {
      apiCalls.push({ op: 'upload', id, name: file.name, dim });
      return { wallpaperKey: 'photo:feedface', wallpaperDim: 40 };
    },
    fetchConversationWallpaperBlob: async (id, v) => {
      apiCalls.push({ op: 'blob', id, v });
      return { size: 4 };
    },
  };

  const controller = initChatWallpaper({
    doc,
    win,
    client,
    currentConv: () => active,
    onConvPatched: (_id, key, dim) => {
      active = { ...active, wallpaperKey: key, wallpaperDim: dim };
    },
    onError: () => false,
  });

  controller.open();
  const swatches = doc.getElementById('chat-wallpaper-swatches')._children;
  assert.equal(swatches.length, 9);
  const auroraBtn = swatches.find((b) => b.getAttribute('data-preset') === 'aurora');
  auroraBtn.click();
  assert.equal(apiCalls.length, 0, 'preview is private until explicitly applied');
  controller.close();
  assert.equal(apiCalls.length, 0);
  controller.open();
  auroraBtn.click();
  doc.getElementById('chat-wallpaper-apply').click();
  await flush();

  assert.equal(apiCalls[0].op, 'set');
  assert.equal(active.wallpaperKey, 'aurora');
  assert.equal(doc.getElementById('chat-messages-stage').classList.contains('has-wallpaper'), true);
  assert.equal(doc.getElementById('chat-wallpaper-layer').getAttribute('data-preset'), 'aurora');

  controller.open();
  // Invalid MIME type is blocked client-side
  const fileInput = doc.getElementById('chat-wallpaper-file');
  fileInput.files = [{ type: 'image/gif', size: 100, name: 'anim.gif' }];
  fileInput.dispatchEvent({ type: 'change' });
  await flush();
  assert.match(doc.getElementById('chat-wallpaper-status').textContent, /PNG, JPG/);

  // Valid PNG upload fetches blob and renders custom image layer
  fileInput.files = [{ type: 'image/png', size: 512, name: 'bg.png' }];
  fileInput.dispatchEvent({ type: 'change' });
  assert.equal(active.wallpaperKey, 'aurora');
  doc.getElementById('chat-wallpaper-apply').click();
  await flush();
  await flush();
  assert.equal(active.wallpaperKey, 'photo:feedface');
  assert.equal(doc.getElementById('chat-wallpaper-img').src, 'blob:wp-preview-1');
  assert.equal(doc.getElementById('chat-wallpaper-scrim').getAttribute('data-dim'), '40');

  // W-4: wallpaper dialog accessible labels follow language sync
  controller.sync('en');
  assert.equal(doc.getElementById('chat-wallpaper-close').getAttribute('aria-label'), 'Close');
  assert.equal(doc.getElementById('chat-wallpaper-close').title, 'Close');
  controller.sync('vi');
  assert.equal(doc.getElementById('chat-wallpaper-close').getAttribute('aria-label'), 'Đóng');

  // Clear revokes object URLs
  controller.clear();
  assert.deepEqual(revoked, ['blob:local-draft', 'blob:wp-preview-1']);
  assert.equal(doc.getElementById('chat-messages-stage').classList.contains('has-wallpaper'), false);
});
