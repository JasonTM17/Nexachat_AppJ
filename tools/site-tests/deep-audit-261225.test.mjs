import assert from 'node:assert/strict';
import test from 'node:test';
import { createMediaView } from '../../site/social/chat/ui/media.js';
import { showGroupArchive } from '../../site/social/chat/people/group-library.js';
import { createSocialClient } from '../../site/social/social-client.js';

const ID_1 = '11111111-1111-4111-8111-111111111111';
const ID_2 = '22222222-2222-4222-8222-222222222222';
const ID_3 = '33333333-3333-4333-8333-333333333333';

function createMiniDom() {
  const doc = {
    activeElement: null,
    body: null,
    createElement(tag) {
      const attrs = new Map();
      const listeners = new Map();
      const classes = new Set();
      const el = {
        nodeType: 1,
        tagName: String(tag).toUpperCase(),
        children: [],
        parentNode: null,
        dataset: {},
        style: {},
        textContent: '',
        hidden: false,
        disabled: false,
        tabIndex: tag === 'button' || tag === 'a' || tag === 'input' ? 0 : -1,
        get className() {
          return Array.from(classes).join(' ');
        },
        set className(val) {
          classes.clear();
          String(val || '').split(/\s+/).filter(Boolean).forEach((c) => classes.add(c));
        },
        classList: {
          add: (...names) => names.forEach((n) => classes.add(n)),
          remove: (...names) => names.forEach((n) => classes.delete(n)),
          contains: (n) => classes.has(n),
        },
        setAttribute(k, v) {
          attrs.set(k, String(v));
          if (k === 'src') el.src = String(v);
        },
        getAttribute(k) {
          return attrs.has(k) ? attrs.get(k) : null;
        },
        removeAttribute(k) {
          attrs.delete(k);
          if (k === 'src') delete el.src;
        },
        append(...nodes) {
          for (const node of nodes) {
            if (node && typeof node === 'object') {
              if (node.parentNode) node.parentNode.removeChild?.(node);
              node.parentNode = el;
              el.children.push(node);
            }
          }
        },
        prepend(...nodes) {
          for (let i = nodes.length - 1; i >= 0; i -= 1) {
            const node = nodes[i];
            if (node && typeof node === 'object') {
              if (node.parentNode) node.parentNode.removeChild?.(node);
              node.parentNode = el;
              el.children.unshift(node);
            }
          }
        },
        removeChild(node) {
          const idx = el.children.indexOf(node);
          if (idx >= 0) {
            el.children.splice(idx, 1);
            node.parentNode = null;
          }
        },
        replaceChildren(...nodes) {
          const activeWasInside = el.contains(doc.activeElement);
          for (const child of el.children) child.parentNode = null;
          el.children = [];
          if (activeWasInside) doc.activeElement = doc.body;
          el.append(...nodes);
        },
        contains(target) {
          if (!target) return false;
          if (target === el) return true;
          return el.children.some((child) => child.contains?.(target));
        },
        addEventListener(type, fn) {
          if (!listeners.has(type)) listeners.set(type, []);
          listeners.get(type).push(fn);
        },
        dispatchEvent(type, extra = {}) {
          const list = listeners.get(type) || [];
          for (const fn of list) fn({ type, target: el, preventDefault() {}, ...extra });
        },
        click() {
          el.dispatchEvent('click');
        },
        focus() {
          doc.activeElement = el;
        },
        get isConnected() {
          let cur = el;
          while (cur) {
            if (cur === doc.body) return true;
            cur = cur.parentNode;
          }
          return false;
        },
        querySelector(selector) {
          return el.querySelectorAll(selector)[0] || null;
        },
        querySelectorAll(selector) {
          const selectors = String(selector).split(',').map((s) => s.trim()).filter(Boolean);
          const out = [];
          const matchesSingle = (node, sel) => {
            const parts = sel.split(/\s+/);
            const matchPart = (n, p) => {
              if (!n || n.nodeType !== 1) return false;
              if (p.startsWith('.')) return n.classList.contains(p.slice(1));
              return n.tagName.toLowerCase() === p.toLowerCase();
            };
            if (!matchPart(node, parts[parts.length - 1])) return false;
            if (parts.length === 1) return true;
            let cur = node.parentNode;
            for (let i = parts.length - 2; i >= 0; i -= 1) {
              while (cur && !matchPart(cur, parts[i])) cur = cur.parentNode;
              if (!cur) return false;
              cur = cur.parentNode;
            }
            return true;
          };
          const visit = (node) => {
            for (const child of node.children) {
              if (selectors.some((sel) => matchesSingle(child, sel))) out.push(child);
              visit(child);
            }
          };
          visit(el);
          return out;
        },
      };
      return el;
    },
  };
  doc.body = doc.createElement('body');
  doc.activeElement = doc.body;
  return doc;
}

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

function makeMediaHarness(fetchChatAttachmentBlob) {
  const doc = createMiniDom();
  const messagesScroll = doc.createElement('div');
  const messagesList = doc.createElement('div');
  const lightbox = doc.createElement('dialog');
  lightbox.open = false;
  lightbox.showModal = () => { lightbox.open = true; };
  lightbox.close = () => { lightbox.open = false; lightbox.dispatchEvent('close'); };
  const lightboxImg = doc.createElement('img');
  const lightboxStatus = doc.createElement('p');
  lightbox.append(lightboxImg, lightboxStatus);
  doc.body.append(messagesScroll, messagesList, lightbox);

  const media = createMediaView({
    doc,
    win: {
      IntersectionObserver: class {
        constructor(cb) { this.cb = cb; }
        observe(target) { this.cb([{ isIntersecting: true, target }], this); }
        unobserve() {}
        disconnect() {}
      },
    },
    client: { fetchChatAttachmentBlob },
    URLImpl: { createObjectURL: (b) => `blob:${b.tag}`, revokeObjectURL() {} },
    setTimer: setTimeout,
    els: {
      messagesScroll,
      messagesList,
      imageLightbox: lightbox,
      imageLightboxImg: lightboxImg,
      imageLightboxStatus: lightboxStatus,
    },
    el: (tag, cls, text = '') => {
      const node = doc.createElement(tag);
      if (cls) node.className = cls;
      if (text) node.textContent = text;
      return node;
    },
    tr: (k) => k,
    getEpoch: () => 1,
    showStatus() {},
    handleChatError() {},
  });
  return { doc, media, lightbox, lightboxImg, lightboxStatus };
}

test('H1: chat image retry keeps lightbox trigger and restores focus', async () => {
  let attempt = 0;
  const { doc, media, lightbox } = makeMediaHarness(async () => {
    attempt += 1;
    if (attempt <= 2) throw new Error('network');
    return { tag: 'ok-img' };
  });

  const wrap = media.buildAttachmentView({ id: ID_1, mimeType: 'image/png', originalName: 'pic.png' });
  doc.body.append(wrap);
  await new Promise((r) => setTimeout(r, 15));

  const retryBtn1 = wrap.querySelector('.chat-attachment-error button');
  assert.ok(retryBtn1, 'error fallback retry button should appear');
  retryBtn1.focus();
  retryBtn1.click();
  await new Promise((r) => setTimeout(r, 15));

  const retryBtn2 = wrap.querySelector('.chat-attachment-error button');
  assert.ok(retryBtn2, 'repeat failure keeps retry button');
  assert.equal(doc.activeElement, retryBtn2, 'focus stays on retry button after repeat failure');

  retryBtn2.click();
  await new Promise((r) => setTimeout(r, 15));

  const trigger = wrap.querySelector('.chat-image-trigger');
  assert.ok(trigger, 'lightbox trigger button must be preserved after retry succeeds');
  assert.equal(doc.activeElement, trigger, 'focus moves from retry button to image trigger');
  assert.equal(trigger.querySelector('img')?.src, 'blob:ok-img');
  trigger.click();
  assert.equal(lightbox.open, true, 'preserved trigger still opens lightbox');
});

test('H3: group archive requests eager load instead of observing messagesScroll', async () => {
  const doc = createMiniDom();
  const body = doc.createElement('div');
  const seenOptions = [];
  showGroupArchive({
    body,
    run: async (fn, onSuccess) => {
      const data = await fn();
      onSuccess(data);
    },
    request: async () => ({
      items: [{
        messageId: 'm1',
        createdAt: '2026-12-25T00:00:00Z',
        attachment: { id: ID_1, mimeType: 'image/png', fileName: 'archive.png' },
      }],
      nextCursor: null,
    }),
    t: (k) => k,
    el: (tag, cls, text = '') => {
      const node = doc.createElement(tag);
      if (cls) node.className = cls;
      if (text) node.textContent = text;
      return node;
    },
    button: (label, onClick) => {
      const btn = doc.createElement('button');
      btn.textContent = label;
      if (onClick) btn.addEventListener('click', onClick);
      return btn;
    },
    block: (...nodes) => {
      const div = doc.createElement('div');
      div.append(...nodes);
      return div;
    },
    media: {
      buildAttachmentView(att, opts) {
        seenOptions.push({ att, opts });
        return doc.createElement('div');
      },
    },
    locale: 'en-US',
    jump() {},
  });
  await new Promise((r) => setTimeout(r, 15));
  assert.equal(seenOptions.length, 1);
  assert.equal(seenOptions[0].opts?.eager, true);
});

test('H4: chat lightbox ignores stale image fetch and surfaces error status', async () => {
  const p1 = `/api/social/v1/chat/attachments/${ID_1}`;
  const p2 = `/api/social/v1/chat/attachments/${ID_2}`;
  const p3 = `/api/social/v1/chat/attachments/${ID_3}`;
  const reqs = {
    [p1]: deferred(),
    [p2]: deferred(),
    [p3]: deferred(),
  };
  const { doc, media, lightbox, lightboxImg, lightboxStatus } = makeMediaHarness((path) => reqs[path].promise);

  const wrapA = media.buildAttachmentView({ id: ID_1, mimeType: 'image/png', originalName: 'a.png' });
  const wrapB = media.buildAttachmentView({ id: ID_2, mimeType: 'image/png', originalName: 'b.png' });
  doc.body.append(wrapA, wrapB);
  const triggerA = wrapA.querySelector('.chat-image-trigger');
  const triggerB = wrapB.querySelector('.chat-image-trigger');
  assert.ok(triggerA && triggerB);

  triggerA.click();
  lightbox.close();
  triggerB.click();

  reqs[p2].resolve({ tag: 'B' });
  await new Promise((r) => setTimeout(r, 15));
  reqs[p1].resolve({ tag: 'A' });
  await new Promise((r) => setTimeout(r, 15));
  assert.equal(lightboxImg.src, 'blob:B', 'stale image A must not overwrite image B');

  lightbox.close();
  const wrapFail = media.buildAttachmentView({ id: ID_3, mimeType: 'image/png', originalName: 'f.png' });
  doc.body.append(wrapFail);
  wrapFail.querySelector('.chat-image-trigger').click();
  reqs[p3].reject(new Error('boom'));
  await new Promise((r) => setTimeout(r, 15));
  assert.equal(lightboxStatus.hidden, false);
  assert.ok(lightboxStatus.querySelector('button'), 'lightbox failure should offer retry button');
});

test('L14: social client parses HTTP-date Retry-After headers', async () => {
  const futureDate = new Date(Date.now() + 12_000).toUTCString();
  const client = createSocialClient(async () => new Response(
    JSON.stringify({ error: { code: 'RATE_LIMITED', message: 'slow down' } }),
    {
      status: 429,
      headers: { 'Content-Type': 'application/json', 'Retry-After': futureDate },
    },
  ));
  await assert.rejects(
    () => client.requestEmailSignupCode({ email: 'a@example.com' }),
    (err) => err?.status === 429 && Number.isFinite(err.retryAfterSeconds) && err.retryAfterSeconds >= 10 && err.retryAfterSeconds <= 15,
  );
});
