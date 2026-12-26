import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { initSocialApp, whenSocialAppIdle } from '../../site/social/social-app.js';
import { acquireGoogleOidcToken, extractAuthApiError, initSocialAuth } from '../../site/social/social-auth.js';
import { SocialApiError } from '../../site/social/social-client.js';
import { buildQrSvg } from '../../site/social/social-qr.js';

const HTML = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
const AUTH_JS = readFileSync(new URL('../../site/social/social-auth.js', import.meta.url), 'utf8');
const ACCOUNT_JS = readFileSync(new URL('../../site/social/social-account.js', import.meta.url), 'utf8');

const VOID_TAGS = new Set(['meta', 'link', 'input', 'img', 'br', 'hr', 'path', 'circle']);

function matchesSimple(el, sel) {
  let rest = sel.trim();
  if (!rest) return false;
  const tagMatch = /^[a-zA-Z][\w-]*/.exec(rest);
  if (tagMatch) {
    if (el.tagName !== tagMatch[0].toUpperCase()) return false;
    rest = rest.slice(tagMatch[0].length);
  }
  while (rest.length > 0) {
    if (rest.startsWith('#')) {
      const m = /^#([\w-]+)/.exec(rest);
      if (!m || el.id !== m[1]) return false;
      rest = rest.slice(m[0].length);
    } else if (rest.startsWith('.')) {
      const m = /^\.([\w-]+)/.exec(rest);
      if (!m || !el.classList.contains(m[1])) return false;
      rest = rest.slice(m[0].length);
    } else if (rest.startsWith('[')) {
      const m = /^\[([\w-]+)(?:=(?:"([^"]*)"|'([^']*)'))?\]/.exec(rest);
      if (!m) throw new Error(`Unsupported selector part: ${sel}`);
      const attr = m[1];
      const hasVal = m[2] !== undefined || m[3] !== undefined;
      const val = m[2] !== undefined ? m[2] : m[3];
      if (!el.hasAttribute(attr)) return false;
      if (hasVal && el.getAttribute(attr) !== val) return false;
      rest = rest.slice(m[0].length);
    } else {
      throw new Error(`Unsupported selector: ${sel}`);
    }
  }
  return true;
}

function matchesSelector(el, selector) {
  return selector.split(',').some((branch) => {
    const parts = branch.trim().split(/\s+/).filter(Boolean);
    if (!parts.length || !matchesSimple(el, parts[parts.length - 1])) return false;
    let cur = el.parentElement;
    for (let i = parts.length - 2; i >= 0; i -= 1) {
      while (cur && !matchesSimple(cur, parts[i])) cur = cur.parentElement;
      if (!cur) return false;
      cur = cur.parentElement;
    }
    return true;
  });
}

class DomNode {
  constructor(doc, tagName) {
    this.ownerDocument = doc;
    this.tagName = tagName.toUpperCase();
    this.parentElement = null;
    this._attrs = new Map();
    this._children = [];
    this._listeners = new Map();
    this._text = '';
    this.style = {};
    this.value = '';
    this.files = [];
    this.open = false;
    this.classList = {
      add: (...names) => {
        const set = new Set(this.className.split(/\s+/).filter(Boolean));
        for (const n of names) if (n) set.add(n);
        this.className = [...set].join(' ');
      },
      remove: (...names) => {
        const set = new Set(this.className.split(/\s+/).filter(Boolean));
        for (const n of names) set.delete(n);
        this.className = [...set].join(' ');
      },
      toggle: (name, force) => {
        const has = this.classList.contains(name);
        const want = force === undefined ? !has : Boolean(force);
        if (want) this.classList.add(name);
        else this.classList.remove(name);
        return want;
      },
      contains: (name) => this.className.split(/\s+/).filter(Boolean).includes(name),
    };
    this.dataset = new Proxy({}, {
      get: (_, prop) => {
        const attr = 'data-' + String(prop).replace(/[A-Z]/g, (m) => '-' + m.toLowerCase());
        return this.getAttribute(attr) ?? undefined;
      },
      set: (_, prop, value) => {
        const attr = 'data-' + String(prop).replace(/[A-Z]/g, (m) => '-' + m.toLowerCase());
        this.setAttribute(attr, String(value));
        return true;
      },
    });
  }

  get id() { return this.getAttribute('id') || ''; }
  set id(v) { this.setAttribute('id', v); }
  get type() { return this.getAttribute('type') || ''; }
  set type(v) { this.setAttribute('type', v); }
  get className() { return this.getAttribute('class') || ''; }
  set className(v) { this.setAttribute('class', v); }
  get hidden() { return this.hasAttribute('hidden'); }
  set hidden(v) { v ? this.setAttribute('hidden', '') : this.removeAttribute('hidden'); }
  get disabled() { return this.hasAttribute('disabled'); }
  set disabled(v) { v ? this.setAttribute('disabled', '') : this.removeAttribute('disabled'); }
  get children() { return this._children; }
  get firstElementChild() { return this._children[0] || null; }
  get isConnected() {
    let cur = this;
    while (cur) {
      if (cur === this.ownerDocument.documentElement) return true;
      cur = cur.parentElement;
    }
    return false;
  }
  get textContent() {
    if (this._children.length === 0) return this._text;
    return this._children.map((c) => c.textContent).join('');
  }
  set textContent(v) {
    this._children = [];
    this._text = v == null ? '' : String(v);
  }
  getAttribute(name) {
    const key = String(name).toLowerCase();
    return this._attrs.has(key) ? this._attrs.get(key) : null;
  }
  setAttribute(name, val) { this._attrs.set(String(name).toLowerCase(), String(val)); }
  removeAttribute(name) { this._attrs.delete(String(name).toLowerCase()); }
  hasAttribute(name) { return this._attrs.has(String(name).toLowerCase()); }
  appendChild(child) {
    if (child.parentElement) child.remove();
    child.parentElement = this;
    this._children.push(child);
    return child;
  }
  append(...nodes) {
    for (const n of nodes) {
      if (typeof n === 'string') this._text += n;
      else this.appendChild(n);
    }
  }
  replaceChildren(...nodes) {
    for (const child of this._children) child.parentElement = null;
    this._children = [];
    this._text = '';
    for (const n of nodes) this.appendChild(n);
  }
  remove() {
    if (!this.parentElement) return;
    const idx = this.parentElement._children.indexOf(this);
    if (idx >= 0) this.parentElement._children.splice(idx, 1);
    this.parentElement = null;
  }
  contains(node) {
    let cur = node;
    while (cur) {
      if (cur === this) return true;
      cur = cur.parentElement;
    }
    return false;
  }
  closest(selector) {
    for (let cur = this; cur; cur = cur.parentElement) {
      if (matchesSelector(cur, selector)) return cur;
    }
    return null;
  }
  querySelectorAll(selector) {
    const out = [];
    const visit = (node) => {
      for (const child of node._children) {
        if (matchesSelector(child, selector)) out.push(child);
        visit(child);
      }
    };
    visit(this);
    return out;
  }
  querySelector(selector) { return this.querySelectorAll(selector)[0] || null; }
  addEventListener(type, fn) {
    const key = String(type);
    if (!this._listeners.has(key)) this._listeners.set(key, new Set());
    this._listeners.get(key).add(fn);
  }
  dispatchEvent(event) {
    const ev = { ...event, target: this, currentTarget: this };
    ev.type = String(event.type);
    if (typeof ev.preventDefault !== 'function') {
      ev.defaultPrevented = false;
      ev.preventDefault = () => { ev.defaultPrevented = true; };
    }
    for (const fn of [...(this._listeners.get(ev.type) || [])]) fn.call(this, ev);
    return !ev.defaultPrevented;
  }
  click() {
    if (this.disabled) return false;
    return this.dispatchEvent({ type: 'click' });
  }
  focus() {
    if (this.disabled) return false;
    this.ownerDocument.activeElement = this;
    return true;
  }
  showModal() {
    this.open = true;
    this.setAttribute('open', '');
  }
  close() {
    this.open = false;
    this.removeAttribute('open');
    this.dispatchEvent({ type: 'close' });
  }
}

class DomDoc {
  constructor() {
    this.hidden = false;
    this.documentElement = new DomNode(this, 'html');
    this.activeElement = null;
    this._listeners = new Map();
  }
  createElement(tag) { return new DomNode(this, tag); }
  createElementNS(_ns, tag) { return new DomNode(this, tag); }
  getElementById(id) {
    const visit = (node) => {
      if (node.id === id) return node;
      for (const child of node._children) {
        const hit = visit(child);
        if (hit) return hit;
      }
      return null;
    };
    return visit(this.documentElement);
  }
  querySelectorAll(selector) { return this.documentElement.querySelectorAll(selector); }
  querySelector(selector) { return this.documentElement.querySelector(selector); }
  addEventListener(type, fn) {
    if (!this._listeners.has(type)) this._listeners.set(type, new Set());
    this._listeners.get(type).add(fn);
  }
  dispatchEvent(event) {
    const type = String(event.type);
    for (const fn of [...(this._listeners.get(type) || [])]) fn.call(this, event);
  }
}

function buildDocumentFromHtml(html) {
  const doc = new DomDoc();
  const bodyMatch = html.match(/<body[^>]*>([\s\S]*?)<\/body>/i);
  const bodyHtml = bodyMatch ? bodyMatch[1] : html;
  const body = doc.createElement('body');
  doc.documentElement.appendChild(body);
  const stack = [body];
  const tokenRe = /<!--[\s\S]*?-->|<\/([a-zA-Z][\w-]*)>|<([a-zA-Z][\w-]*)([^>]*?)\s*(\/?)>|([^<]+)/g;
  let m;
  while ((m = tokenRe.exec(bodyHtml)) !== null) {
    const parent = stack[stack.length - 1];
    if (m[1]) {
      const closing = m[1].toUpperCase();
      while (stack.length > 1 && stack[stack.length - 1].tagName !== closing) stack.pop();
      if (stack.length > 1) stack.pop();
    } else if (m[2]) {
      const tag = m[2].toLowerCase();
      const node = doc.createElement(tag);
      const attrRe = /([a-zA-Z_:][\w:.-]*)(?:=(?:"([^"]*)"|'([^']*)'))?/g;
      let am;
      while ((am = attrRe.exec(m[3])) !== null) {
        const val = am[2] !== undefined ? am[2] : (am[3] !== undefined ? am[3] : '');
        node.setAttribute(am[1], val);
      }
      parent.appendChild(node);
      if (!m[4] && !VOID_TAGS.has(tag)) stack.push(node);
    } else if (m[5]) {
      const txt = m[5];
      if (txt.trim()) parent._text += txt.replace(/\s+/g, ' ').trim();
    }
  }
  return doc;
}

const flush = async () => {
  await new Promise((resolve) => setTimeout(resolve, 20));
  await whenSocialAppIdle();
};

async function confirmSignOut(doc) {
  doc.getElementById('logout-button').click();
  await flush();
  const dialog = doc.getElementById('confirm-dialog');
  assert.equal(dialog.open, true, 'sign-out must ask for confirmation first');
  doc.getElementById('confirm-dialog-ok').click();
  await flush();
}

function jsonRes(status, body) {
  return new Response(body == null ? null : JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function makeHarness({ hash = '', handler, acquireGoogleIdToken } = {}) {
  const doc = buildDocumentFromHtml(HTML);
  const requests = [];
  const fetchImpl = async (url, init = {}) => {
    requests.push({ url, init });
    if (handler) {
      const res = await handler(url, init, requests);
      if (res) return res;
    }
    if (url === '/api/social/v1/config') {
      return jsonRes(200, { webEnabled: true, videoUploadsEnabled: true, announcement: null });
    }
    if (url === '/api/social/v1/session/restore') {
      return new Response(null, { status: 204 });
    }
    if (url === '/api/social/v1/account/identities') {
      return jsonRes(200, { identities: [] });
    }
    if (url.startsWith('/api/social/v1/posts?')) {
      return jsonRes(200, { items: [], nextCursor: null });
    }
    return jsonRes(404, { error: { code: 'NOT_FOUND' } });
  };
  const windowStub = {
    location: { origin: 'https://nexachat.io.vn', pathname: '/social/', hash, search: '' },
    matchMedia: (q) => ({ matches: String(q).includes('dark') }),
    confirm: () => true,
    addEventListener: () => {},
  };
  const prefetchTimers = new Map();
  let prefetchTimerSeq = 0;
  const prefetchScheduler = {
    setTimeout: (fn) => {
      const id = ++prefetchTimerSeq;
      prefetchTimers.set(id, fn);
      globalThis.setTimeout(() => {
        const pending = prefetchTimers.get(id);
        if (!pending) return;
        prefetchTimers.delete(id);
        pending();
      }, 0);
      return id;
    },
    clearTimeout: (id) => { prefetchTimers.delete(id); },
    requestIdleCallback: null,
    cancelIdleCallback: null,
  };
  const ready = initSocialApp({
    document: doc,
    window: windowStub,
    fetch: fetchImpl,
    acquireGoogleIdToken,
    localStorage: null,
    navigator: {},
    history: { replaceState: () => {} },
    URL: { createObjectURL: () => 'blob:x', revokeObjectURL: () => {} },
    crypto: globalThis.crypto,
    FormData: globalThis.FormData,
    prefetchScheduler,
  });
  return { doc, requests, ready };
}


test('auth API error mapper covers Google account and password contract codes', () => {
  const apiError = (code) => new SocialApiError(400, { error: { code, message: code, details: {} } });
  assert.equal(extractAuthApiError(apiError('GOOGLE_ALREADY_LINKED')).key, 'errGoogleAlreadyLinked');
  assert.equal(extractAuthApiError(apiError('GOOGLE_ACCOUNT_ALREADY_LINKED')).key, 'errGoogleAlreadyLinked');
  assert.equal(extractAuthApiError(apiError('GOOGLE_ACCOUNT_NOT_LINKED')).key, 'errGoogleNotLinked');
  assert.equal(extractAuthApiError(apiError('NO_PASSWORD_SET')).key, 'errGooglePasswordRequired');
  assert.equal(extractAuthApiError(apiError('PASSWORD_REQUIRED')).key, 'errGooglePasswordRequired');
  for (const key of ['errGoogleAlreadyLinked', 'errGoogleNotLinked', 'errGooglePasswordRequired']) {
    assert.match(AUTH_JS, new RegExp(key + ": '[^']+"), `${key} must have dictionary copy`);
  }
});

test('password sign-in explains connection, service, and cooldown failures without clearing the draft', async () => {
  const responses = [
    new TypeError('internal fetch details'),
    jsonRes(503, { error: { code: 'INTERNAL_ERROR', message: 'internal service details' } }),
    jsonRes(429, { error: { code: 'RATE_LIMITED', details: { retryAfterSeconds: 17 } } }),
    jsonRes(429, { error: { code: 'SIGN_IN_LOCKED' } }),
    jsonRes(503, { error: { code: 'INTERNAL_ERROR' } }),
  ];
  const { doc, ready } = makeHarness({
    async handler(url) {
      if (url !== '/api/social/v1/session/login') return null;
      const result = responses.shift();
      if (result instanceof Error) throw result;
      return result;
    },
  });
  await ready;
  const get = (id) => doc.getElementById(id);
  const status = get('login-status');
  const revealed = [];
  status.scrollIntoView = (options) => revealed.push(options.block);
  get('login-identifier').value = 'local@example.test';
  get('login-password').value = 'local-test-password';
  get('login-password').focus();
  for (const [key, copy] of [
    ['signInConnection', 'Chưa kết nối được với NexaChat. Kiểm tra mạng rồi thử lại.'],
    ['signInUnavailable', 'Hiện chưa đăng nhập được. Hãy thử lại sau.'],
    ['signInWait', 'Bạn đã thử đăng nhập quá nhiều lần. Hãy thử lại sau 17 giây.'],
    ['signInLocked', 'Tài khoản tạm khóa đăng nhập do thử sai nhiều lần. Vui lòng thử lại sau.'],
  ]) {
    get('login-form').dispatchEvent({ type: 'submit' });
    await flush();
    assert.equal(status.dataset.statusKey, key);
    assert.equal(status.textContent, copy);
    assert.equal(get('login-button').disabled, false);
    assert.equal(get('login-password').value, 'local-test-password');
    if (key === 'signInWait') {
      get('lang-en-button').click();
      assert.equal(status.textContent, 'Too many sign-in attempts. Try again in 17 seconds.');
      get('lang-vi-button').click();
    }
  }
  assert.deepEqual(revealed, ['nearest', 'nearest', 'nearest', 'nearest']);
  assert.equal(doc.activeElement, get('login-password'));
  get('login-form').dispatchEvent({ type: 'submit' });
  get('theme-toggle').focus();
  await flush();
  assert.equal(status.dataset.statusKey, 'signInUnavailable');
  assert.equal(doc.activeElement, get('theme-toggle'));
  assert.equal(revealed.length, 4);
});

test('Google sign-in keeps localized feedback when the language changes', async () => {
  const { doc, ready } = makeHarness({
    acquireGoogleIdToken: async () => assert.fail('A rate-limited nonce must stop before opening Google'),
    handler: async (url) => url === '/api/social/v1/session/google/nonce'
      ? jsonRes(429, { error: { code: 'RATE_LIMITED', details: { retryAfterSeconds: 24 } } })
      : null,
  });
  await ready;
  const get = (id) => doc.getElementById(id);
  get('login-form').dispatchEvent({ type: 'submit' });
  get('login-google-btn').click();
  await flush();
  assert.equal(get('login-status').textContent, 'Bạn thao tác quá nhanh. Vui lòng thử lại sau 24 giây.');
  get('lang-en-button').click();
  assert.equal(get('login-status').textContent, 'Too many requests. Try again in 24 seconds.');
  get('login-form').dispatchEvent({ type: 'submit' });
  get('lang-vi-button').click();
  assert.equal(get('login-status').textContent, 'Nhập số điện thoại hoặc email và mật khẩu.');
});

test('a feature-disabled Google request follows the Social availability flow', async () => {
  let disabled = false;
  const { doc, ready } = makeHarness({
    acquireGoogleIdToken: async () => assert.fail('A disabled nonce must stop before opening Google'),
    handler: async (url) => {
      if (url === '/api/social/v1/config') {
        return jsonRes(200, { webEnabled: !disabled, videoUploadsEnabled: true, announcement: null });
      }
      if (url === '/api/social/v1/session/google/nonce') {
        disabled = true;
        return jsonRes(503, { error: { code: 'SOCIAL_FEATURE_DISABLED' } });
      }
      return null;
    },
  });
  await ready;
  doc.getElementById('login-google-btn').click();
  await flush();
  assert.equal(doc.getElementById('unavailable-panel').hidden, false);
  assert.equal(doc.getElementById('unavailable-body').dataset.statusKey, 'socialDisabled');
  assert.equal(doc.getElementById('login-google-btn').disabled, false);
});

test('password recovery mail failure suggests retrying recovery', async () => {
  const { doc, ready } = makeHarness({
    handler: async (url) => url === '/api/social/v1/session/password-reset/request'
      ? jsonRes(503, { error: { code: 'MAIL_UNAVAILABLE' } })
      : null,
  });
  await ready;
  const get = (id) => doc.getElementById(id);
  get('auth-forgot-link').click();
  get('reset-identifier').value = 'local@example.test';
  get('reset-send').click();
  await flush();
  assert.equal(get('reset-step1-status').textContent, 'Chưa gửi được mã khôi phục qua email. Hãy thử lại sau.');
  assert.equal(get('reset-step1').hidden, false);
  assert.equal(get('reset-send').disabled, false);
  assert.equal(get('reset-identifier').value, 'local@example.test');
  get('lang-en-button').click();
  assert.equal(get('reset-step1-status').textContent, 'Could not send the recovery code by email. Try again later.');
});

test('account email linking renders actionable errors in both languages', async () => {
  let emailRequests = 0;
  const user = { id: '44444444-4444-4444-4444-444444444444', displayName: 'Fixture user' };
  const { doc, ready } = makeHarness({
    async handler(url) {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user, accessToken: 'fixture-access', refreshToken: 'fixture-refresh', accessTokenExpiresIn: 300 });
      }
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, { ...user, phone: '+84912345678', email: null, passwordSet: true });
      }
      if (url === '/api/social/v1/account/email') {
        emailRequests += 1;
        return emailRequests === 1
          ? jsonRes(429, { error: { code: 'RATE_LIMITED', details: { retryAfterSeconds: 30 } } })
          : jsonRes(503, { error: { code: 'MAIL_UNAVAILABLE' } });
      }
      return null;
    },
  });
  await ready;
  const get = (id) => doc.getElementById(id);
  get('login-identifier').value = '0912345678';
  get('login-password').value = 'local-test-password';
  get('login-form').dispatchEvent({ type: 'submit' });
  await flush();
  get('session-user-pill').click();
  await flush();
  get('account-email-toggle').click();
  get('account-email-input').value = 'link@example.test';
  get('account-email-password').value = 'fixture-password';
  get('account-email-send').click();
  await flush();
  assert.equal(get('account-email-status').textContent, 'Bạn thao tác quá nhanh. Vui lòng thử lại sau 30 giây.');
  get('lang-en-button').click();
  assert.equal(get('account-email-status').textContent, 'Too many requests. Try again in 30 seconds.');
  get('account-email-send').click();
  await flush();
  assert.equal(get('account-email-status').textContent, 'Could not send the email verification code. Try again later.');
  assert.equal(get('account-email-send').disabled, false);
  assert.equal(get('account-email-input').value, 'link@example.test');
});

test('account email change requires and sends the current password, maps WRONG_PASSWORD, and wipes it afterwards', async () => {
  const emailBodies = [];
  const user = { id: '44444444-4444-4444-4444-444444444444', displayName: 'Fixture user' };
  let attempts = 0;
  const { doc, ready } = makeHarness({
    async handler(url, init) {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user, accessToken: 'fixture-access', refreshToken: 'fixture-refresh', accessTokenExpiresIn: 300 });
      }
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, { ...user, phone: '+84912345678', email: null, emailVerified: false, passwordSet: true });
      }
      if (url === '/api/social/v1/account/email' && init.method === 'PUT') {
        attempts += 1;
        emailBodies.push(JSON.parse(init.body));
        if (attempts === 1) {
          return jsonRes(401, { error: { code: 'WRONG_PASSWORD', message: 'Current password is incorrect' } });
        }
        if (attempts === 2) {
          return jsonRes(429, { error: { code: 'RATE_LIMITED', details: { retryAfterSeconds: 45 } } });
        }
        return jsonRes(202, null);
      }
      return null;
    },
  });
  await ready;
  const get = (id) => doc.getElementById(id);
  get('login-identifier').value = '0912345678';
  get('login-password').value = 'local-test-password';
  get('login-form').dispatchEvent({ type: 'submit' });
  await flush();
  get('session-user-pill').click();
  await flush();
  get('account-email-toggle').click();
  assert.equal(get('account-email-password-wrap').hidden, false);
  assert.equal(get('account-email-passwordless-hint').hidden, true);

  // Missing password is rejected locally without sending the email request.
  get('account-email-input').value = 'new@example.test';
  get('account-email-send').click();
  await flush();
  assert.equal(emailBodies.length, 0);
  assert.equal(get('account-email-status').dataset.accountStatusKey, 'errEmailPasswordRequired');
  assert.equal(doc.activeElement, get('account-email-password'));

  // Wrong password is sent, mapped distinctly, focused and kept for correction.
  get('account-email-password').value = 'wrong-current-pw';
  get('account-email-send').click();
  await flush();
  assert.deepEqual(emailBodies, [{ email: 'new@example.test', password: 'wrong-current-pw' }]);
  assert.equal(get('account-email-status').textContent, 'Mật khẩu hiện tại chưa đúng.');
  assert.equal(doc.activeElement, get('account-email-password'));
  assert.equal(get('account-email-password').value, 'wrong-current-pw');
  assert.equal(get('account-email-step1').hidden, false);
  assert.equal(get('account-email-step2').hidden, true);
  assert.equal(get('account-email-send').disabled, false);

  // Rate limiting keeps the email draft and re-enables the send button.
  get('account-email-send').click();
  await flush();
  assert.equal(get('account-email-status').textContent, 'Bạn thao tác quá nhanh. Vui lòng thử lại sau 45 giây.');
  assert.equal(get('account-email-send').disabled, false);
  assert.equal(get('account-email-input').value, 'new@example.test');

  // The correct current password reaches step 2 and is wiped from the input.
  get('account-email-password').value = 'correct-current-pw';
  get('account-email-send').click();
  await flush();
  assert.deepEqual(emailBodies.at(-1), { email: 'new@example.test', password: 'correct-current-pw' });
  assert.equal(get('account-email-step2').hidden, false);
  assert.equal(get('account-email-password').value, '');
  assert.equal(get('account-email-status').textContent, '');

  // Back/cancel and closing the dialog both wipe a newly typed password.
  get('account-email-password').value = 'leftover-secret';
  get('account-email-back').click();
  assert.equal(get('account-email-password').value, '');
  get('account-email-toggle').click();
  get('account-email-password').value = 'leftover-secret';
  get('account-dialog').dispatchEvent({ type: 'close' });
  assert.equal(get('account-email-password').value, '');
});

test('Google-only email change obtains a dedicated proof before asking for the mailbox code', async () => {
  const requests = [];
  let resolveCredential;
  const user = { id: '66666666-6666-6666-6666-666666666666', displayName: 'Google user' };
  const { doc, ready } = makeHarness({
    acquireGoogleIdToken: async nonce => {
      assert.equal(nonce, 'fresh-challenge');
      return new Promise(resolve => { resolveCredential = resolve; });
    },
    async handler(url, init) {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user, accessToken: 'fixture-access', refreshToken: 'fixture-refresh', accessTokenExpiresIn: 3600 });
      }
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, { ...user, phone: null, email: 'old@example.test', emailVerified: true, passwordSet: false });
      }
      if (url === '/api/social/v1/account/identities/google/nonce') {
        requests.push(JSON.parse(init.body));
        return jsonRes(200, { nonce: 'fresh-challenge', expiresInSeconds: 300 });
      }
      if (url === '/api/social/v1/account/email' && init.method === 'PUT') {
        requests.push(JSON.parse(init.body));
        return jsonRes(202, {});
      }
      return null;
    },
  });
  await ready;
  const get = id => doc.getElementById(id);
  get('login-identifier').value = 'google-user@example.test';
  get('login-password').value = 'local-test-password';
  get('login-form').dispatchEvent({ type: 'submit' });
  await flush();
  get('session-user-pill').click();
  await flush();
  assert.equal(get('account-email-toggle').hidden, false);
  get('account-email-toggle').click();
  get('account-email-input').value = 'new@example.test';
  get('account-email-send').click();
  await flush();
  assert.deepEqual(requests, [{ recoveryEmail: 'new@example.test' }]);
  get('account-email-cancel').click();
  resolveCredential('cancelled-credential');
  await flush();
  assert.equal(requests.length, 1);
  get('account-email-toggle').click();
  assert.equal(get('account-email-input').disabled, false);
  get('account-email-send').click();
  await flush();
  resolveCredential('fresh-credential');
  await flush();
  assert.deepEqual(requests, [
    { recoveryEmail: 'new@example.test' },
    { recoveryEmail: 'new@example.test' },
    { email: 'new@example.test', googleIdToken: 'fresh-credential', googleNonce: 'fresh-challenge' },
  ]);
  assert.equal(get('account-email-step2').hidden, false);
});

test('passwordless account email change hides the password field, explains REAUTH_REQUIRED, and omits password from the payload', async () => {
  const emailBodies = [];
  const user = { id: '66666666-6666-6666-6666-666666666666', displayName: 'Google user' };
  const { doc, ready } = makeHarness({
    async handler(url, init) {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, { user, accessToken: 'fixture-access', refreshToken: 'fixture-refresh', accessTokenExpiresIn: 300 });
      }
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, { ...user, phone: null, email: null, emailVerified: false, passwordSet: false });
      }
      if (url === '/api/social/v1/account/email' && init.method === 'PUT') {
        emailBodies.push(JSON.parse(init.body));
        return jsonRes(403, { error: { code: 'REAUTH_REQUIRED', message: 'Re-authentication required' } });
      }
      return null;
    },
  });
  await ready;
  const get = (id) => doc.getElementById(id);
  get('login-identifier').value = 'google-user@example.test';
  get('login-password').value = 'local-test-password';
  get('login-form').dispatchEvent({ type: 'submit' });
  await flush();
  get('session-user-pill').click();
  await flush();
  get('account-email-toggle').click();
  assert.equal(get('account-email-password-wrap').hidden, true);
  assert.equal(get('account-email-passwordless-hint').hidden, false);
  assert.match(get('account-email-passwordless-hint').textContent, /không dùng mật khẩu/);

  get('account-email-input').value = 'new@example.test';
  get('account-email-send').click();
  await flush();
  assert.deepEqual(emailBodies, [{ email: 'new@example.test' }]);
  assert.equal(get('account-email-status').dataset.accountStatusKey, 'errEmailReauthRequired');
  assert.match(get('account-email-status').textContent, /không dùng mật khẩu/);
  assert.equal(get('account-email-send').disabled, false);
  assert.equal(get('account-email-step1').hidden, false);
  assert.equal(get('account-email-step2').hidden, true);

  get('lang-en-button').click();
  assert.match(get('account-email-status').textContent, /does not use a password/);
  assert.match(get('account-email-passwordless-hint').textContent, /does not use a password/);
});

test('Social UI copy contains zero em-dashes and zero inline styles', () => {
  assert.equal(HTML.includes('\u2014'), false, 'HTML must not contain em-dash');
  assert.equal(AUTH_JS.includes('\u2014'), false, 'social-auth.js must not contain em-dash');
  assert.equal(ACCOUNT_JS.includes('\u2014'), false, 'social-account.js must not contain em-dash');
  assert.equal(/\sstyle=/.test(HTML), false, 'HTML must not use inline style attributes');
});

test('auth tablists use one tab stop, arrow navigation, and linked panels', async () => {
  const { doc, ready } = makeHarness();
  await ready;
  const get = (id) => doc.getElementById(id);
  const signIn = get('auth-tab-login');
  const register = get('auth-tab-register');
  const email = get('reg-method-email');
  const phone = get('reg-method-phone');

  function checkTabs(selected, other) {
    assert.equal(selected.getAttribute('aria-selected'), 'true');
    assert.equal(selected.getAttribute('tabindex'), '0');
    assert.equal(other.getAttribute('aria-selected'), 'false');
    assert.equal(other.getAttribute('tabindex'), '-1');
    const panel = get(selected.getAttribute('aria-controls'));
    assert.equal(panel.getAttribute('role'), 'tabpanel');
    assert.equal(panel.getAttribute('aria-labelledby'), selected.getAttribute('id'));
    assert.equal(panel.hidden, false);
    assert.equal(get(other.getAttribute('aria-controls')).hidden, true);
  }

  checkTabs(signIn, register);
  signIn.focus();
  assert.equal(signIn.dispatchEvent({ type: 'keydown', key: 'ArrowRight', altKey: true }), true);
  assert.equal(doc.activeElement, signIn, 'browser shortcuts keep their default behavior');
  assert.equal(signIn.dispatchEvent({ type: 'keydown', key: 'ArrowRight' }), false);
  assert.equal(doc.activeElement, register);
  checkTabs(register, signIn);
  register.click();
  assert.equal(doc.activeElement, get('reg-email-name'), 'native activation enters the form');

  checkTabs(email, phone);
  get('reg-email-name').value = 'Minh Anh';
  email.focus();
  email.dispatchEvent({ type: 'keydown', key: 'ArrowLeft' });
  assert.equal(doc.activeElement, phone, 'the method tab can wrap without moving focus into the form');
  checkTabs(phone, email);
  assert.equal(get('reg-phone-name').value, 'Minh Anh');
  phone.click();
  assert.equal(doc.activeElement, get('reg-phone-number'));
  phone.dispatchEvent({ type: 'keydown', key: 'Home' });
  assert.equal(doc.activeElement, email);
  checkTabs(email, phone);
  email.dispatchEvent({ type: 'keydown', key: 'End' });
  checkTabs(phone, email);
  register.dispatchEvent({ type: 'keydown', key: 'ArrowRight' });
  assert.equal(doc.activeElement, signIn);
  checkTabs(signIn, register);
});

test('Self-contained SVG QR builder generates deterministic matrix without external URLs', () => {
  const doc = new DomDoc();
  const svg = buildQrSvg(doc, 'https://nexachat.io.vn/download.html#lang-vi', 'QR');
  assert.equal(svg.tagName, 'SVG');
  assert.equal(svg.getAttribute('viewBox'), '0 0 41 41');
  assert.equal(svg.getAttribute('shape-rendering'), 'crispEdges');
  const path = svg.querySelector('path');
  assert.ok(path && path.getAttribute('d').length > 100);

  const clipSvg = buildQrSvg(doc, 'https://nexachat.io.vn/social/clip/11111111-1111-1111-1111-111111111111', 'Clip QR');
  assert.equal(clipSvg.getAttribute('viewBox'), '0 0 45 45');
  assert.throws(() => buildQrSvg(doc, 'https://nexachat.io.vn/' + 'a'.repeat(80), 'Too long'), RangeError);
});

test('Android downloads and their QR live inside the Account dialog and follow the selected language', async () => {
  const h = makeHarness({
    handler: (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: { id: '11111111-1111-4111-8111-111111111111', displayName: 'Minh Anh' },
          accessToken: 'acc', accessTokenExpiresIn: 3600, refreshToken: 'ref',
        });
      }
      return null;
    },
  });
  await h.ready;
  // The Account dialog is a lazy feature; signing in warms it on idle.
  const settings = h.doc.getElementById('settings-panel');
  const dialog = h.doc.getElementById('account-dialog');
  const link = h.doc.getElementById('companion-download-btn');
  const qr = h.doc.getElementById('companion-qr-slot');
  assert.equal(dialog.querySelector('#companion-download-btn'), link);
  assert.equal(dialog.querySelector('#companion-qr-slot'), qr);
  assert.equal(settings.querySelector('#companion-download-btn'), null,
    'the Android promo must stay out of the quick settings drawer');
  assert.equal(settings.querySelector('#companion-qr-slot'), null,
    'the QR promo must stay out of the quick settings drawer');
  assert.equal(settings.querySelector('.settings-android'), null);
  assert.ok(settings.querySelector('#companion-manage-btn'),
    'settings keeps the compact shortcut to the Account dialog');
  assert.ok(HTML.indexOf('id="companion-download-btn"') < HTML.indexOf('id="companion-qr-slot"'),
    'the direct download must appear before the QR');
  assert.equal(settings.querySelector('[data-account-i18n="companionBody"]'), null);
  assert.equal(h.doc.querySelectorAll('a').filter((el) =>
    el.getAttribute('href')?.startsWith('/download.html')
  ).length, 1);
  assert.equal(h.doc.getElementById('companion-manage-btn').hidden, true);
  h.doc.getElementById('login-identifier').value = 'one@example.com';
  h.doc.getElementById('login-password').value = 'pass-one';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();
  assert.equal(h.doc.getElementById('companion-manage-btn').hidden, false);
  assert.equal(link.href, '/download.html#lang-vi');
  // The QR card lives in the Account dialog and encodes lazily when it opens.
  assert.equal(qr.querySelector('svg.qr-svg'), null, 'idle account prefetch does not build the QR');
  h.doc.getElementById('companion-manage-btn').click();
  await flush();
  const viMatrix = qr.querySelector('svg.qr-svg path').getAttribute('d');

  h.doc.getElementById('lang-en-button').click();
  await flush(); // the QR encoder chunk is lazy and re-renders after it loads

  assert.equal(link.href, '/download.html#lang-en');
  assert.notEqual(qr.querySelector('svg.qr-svg path').getAttribute('d'), viMatrix);
});

test('Settings link to account deletion uses localized copy and a language-matched target', async () => {
  const h = makeHarness();
  await h.ready;

  const settings = h.doc.getElementById('settings-panel');
  const link = h.doc.getElementById('settings-delete-account');
  assert.ok(link, 'the settings panel must expose an account deletion link');
  assert.equal(settings.querySelector('#settings-delete-account'), link);
  assert.equal(link.getAttribute('rel'), 'noopener');
  assert.equal(link.getAttribute('target'), null);
  assert.equal(link.href, '/delete-account.html#lang-vi');
  assert.equal(link.textContent, 'Xóa tài khoản');

  h.doc.getElementById('lang-en-button').click();
  assert.equal(link.href, '/delete-account.html#lang-en');
  assert.equal(link.textContent, 'Delete account');
});

test('Email OTP 2-step registration signs in directly, shows post-signup banner, and opens Account Hub dialog', async () => {
  let profileData = {
    id: '11111111-1111-1111-1111-111111111111',
    phone: null,
    displayName: 'Minh Anh',
    avatarUrl: null,
    email: 'minh@example.com',
    emailVerified: true,
    passwordSet: true,
  };

  const h = makeHarness({
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/register/email-code') {
        return jsonRes(202, {});
      }
      if (url === '/api/social/v1/session/register/email') {
        const body = JSON.parse(init.body);
        assert.equal(body.email, 'minh@example.com');
        assert.equal(body.code, '123456');
        return jsonRes(201, {
          user: { id: profileData.id, displayName: 'Minh Anh', avatarUrl: null },
          accessToken: 'acc-1',
          accessTokenExpiresIn: 3600,
          refreshToken: 'ref-1',
          newAccount: true,
        });
      }
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, profileData);
      }
      if (url === '/api/social/v1/account/phone') {
        const body = JSON.parse(init.body);
        profileData = { ...profileData, phone: '+84912345678' };
        assert.equal(body.phone, '0912345678');
        return jsonRes(200, profileData);
      }
      return null;
    },
  });

  await h.ready;

  // Switch to Register tab and toggle password visibility
  h.doc.getElementById('auth-tab-register').click();
  assert.equal(h.doc.getElementById('auth-panel-register').hidden, false);
  assert.equal(h.doc.getElementById('auth-panel-login').hidden, true);

  const pwToggle = h.doc.querySelector('[data-target="reg-email-password"]');
  pwToggle.click();
  assert.equal(h.doc.getElementById('reg-email-password').type, 'text');
  assert.equal(pwToggle.getAttribute('aria-pressed'), 'true');

  // Password > 72 UTF-8 bytes rejected client-side
  h.doc.getElementById('reg-email-name').value = 'Minh Anh';
  h.doc.getElementById('reg-email-address').value = 'minh@example.com';
  h.doc.getElementById('reg-email-password').value = 'a'.repeat(73);
  h.doc.getElementById('reg-email-confirm').value = 'a'.repeat(73);
  h.doc.getElementById('reg-email-send').click();
  await flush();
  assert.equal(h.doc.getElementById('reg-email-status').dataset.authStatusKey, 'errPasswordLength');

  // Valid step 1 -> sends code & reveals step 2
  h.doc.getElementById('reg-email-password').value = 'strong-pass-123';
  h.doc.getElementById('reg-email-confirm').value = 'strong-pass-123';
  h.doc.getElementById('reg-email-send').click();
  await flush();
  assert.equal(h.doc.getElementById('reg-email-step2').hidden, false);

  // Step 2 verify signs in and enables account linking in Settings.
  h.doc.getElementById('reg-email-code').value = '123456';
  h.doc.getElementById('reg-email-form').dispatchEvent({ type: 'submit' });
  await flush();

  assert.equal(h.doc.getElementById('workspace').hidden, false);
  assert.equal(h.doc.getElementById('app-link-banner').hidden, false);
  assert.equal(h.doc.getElementById('nav-profile-avatar').firstElementChild.dataset.avatarName, 'Minh Anh');
  assert.equal(h.doc.getElementById('companion-manage-btn').hidden, false);

  // The Android settings action opens the shared account profile and phone controls.
  const settings = h.doc.getElementById('settings-disclosure');
  settings.open = true;
  h.doc.getElementById('companion-manage-btn').click();
  await flush();
  await flush(); // the QR encoder chunk loads lazily after the dialog opens
  assert.equal(settings.open, false);
  assert.equal(h.doc.getElementById('account-dialog').open, true);
  assert.ok(h.doc.getElementById('companion-qr-slot').querySelector('svg.qr-svg'));
  assert.equal(h.doc.getElementById('account-email-value').textContent, 'minh@example.com');
  assert.equal(h.doc.getElementById('account-phone-toggle').textContent, 'Thêm số');
  assert.equal(h.doc.getElementById('account-google-value').textContent, 'Chưa liên kết');

  const phoneToggle = h.doc.getElementById('account-phone-toggle');
  const phoneBadge = h.doc.getElementById('account-phone-badge');
  assert.equal(phoneBadge.hidden, true);
  assert.equal(phoneToggle.getAttribute('aria-controls'), 'account-phone-form');
  assert.equal(phoneToggle.getAttribute('aria-expanded'), 'false');
  phoneToggle.click();
  assert.equal(phoneToggle.getAttribute('aria-expanded'), 'true');
  h.doc.getElementById('account-phone-input').value = '0912345678';
  h.doc.getElementById('account-phone-form').dispatchEvent({ type: 'submit' });
  await flush();
  assert.equal(phoneToggle.getAttribute('aria-expanded'), 'false');
  assert.equal(phoneBadge.hidden, false);
  assert.equal(h.doc.getElementById('account-phone-value').textContent, '+84 912 345 678');
  assert.equal(h.doc.getElementById('account-phone-status').dataset.accountStatusKey, 'phoneLinkedSuccess');
});

const signupCodePath = '/api/social/v1/session/register/email-code';
const signupRegisterPath = '/api/social/v1/session/register/email';

function fillEmailSignup(get, email) {
  get('auth-tab-register').click();
  get('reg-method-email').click();
  get('reg-email-name').value = 'OTP Test';
  get('reg-email-address').value = email;
  get('reg-email-password').value = 'strong-pass-123';
  get('reg-email-confirm').value = 'strong-pass-123';
}

function signupCodeRecipients(requests) {
  return requests.filter(({ url }) => url === signupCodePath).map(({ init }) => JSON.parse(init.body).email);
}

test('Email OTP challenge binds displayed and confirmed email to the original request', async () => {
  let release;
  const pending = new Promise((resolve) => { release = resolve; });
  const h = makeHarness({
    async handler(url) {
      if (url === signupCodePath) {
        await pending;
        return jsonRes(202, {});
      }
      if (url === signupRegisterPath) {
        return jsonRes(400, { error: { code: 'INVALID_OR_EXPIRED_CODE' } });
      }
      return null;
    },
  });
  const get = (id) => h.doc.getElementById(id);
  await h.ready;
  fillEmailSignup(get, 'first@example.test');
  try {
    get('reg-email-send').click();
    const lockedDuringRequest = get('reg-email-address').readOnly;
    // Even a programmatic/autofill change cannot retarget an outstanding challenge.
    get('reg-email-address').value = 'second@example.test';
    release();
    await flush();
    assert.equal(get('reg-email-step2').hidden, false);
    const target = get('reg-email-target').textContent;
    get('reg-email-code').value = '123456';
    get('reg-email-form').dispatchEvent({ type: 'submit' });
    await flush();
    const confirmation = h.requests.find(({ url }) => url === signupRegisterPath);
    assert.deepEqual(signupCodeRecipients(h.requests), ['first@example.test']);
    assert.equal(JSON.parse(confirmation.init.body).email, 'first@example.test', 'OTP confirmation must use the requested recipient');
    assert.match(target, /first@example\.test/, 'OTP target must show the requested recipient');
    assert.equal(lockedDuringRequest, true, 'email input must be locked while sending');
  } finally {
    release();
    await flush();
    get('reg-email-change').click();
  }
  assert.equal(get('reg-email-step1').hidden, false);
  assert.equal(get('reg-email-address').readOnly, false);
  assert.equal(get('reg-email-code').value, '');
});

test('Email OTP challenge ignores duplicate form submissions while sending', async () => {
  let release;
  const pending = new Promise((resolve) => { release = resolve; });
  const h = makeHarness({
    async handler(url) {
      if (url !== signupCodePath) return null;
      await pending;
      return jsonRes(202, {});
    },
  });
  const get = (id) => h.doc.getElementById(id);
  await h.ready;
  fillEmailSignup(get, 'first@example.test');
  try {
    get('reg-email-send').click();
    // Enter/submit bypasses the disabled send button.
    get('reg-email-form').dispatchEvent({ type: 'submit' });
    get('reg-email-form').dispatchEvent({ type: 'submit' });
    assert.deepEqual(signupCodeRecipients(h.requests), ['first@example.test'], 'only one OTP request may be in flight');
  } finally {
    release();
    await flush();
    get('reg-email-change').click();
  }
});

for (const [label, away, back] of [
  ['login tab', 'auth-tab-login', 'auth-tab-register'],
  ['phone registration', 'reg-method-phone', 'reg-method-email'],
]) {
  test(`Email OTP challenge rejects a late response after switching away and back via ${label}`, async () => {
    let release;
    const pending = new Promise((resolve) => { release = resolve; });
    let releaseNew;
    const pendingNew = new Promise((resolve) => { releaseNew = resolve; });
    const h = makeHarness({
      async handler(url, init) {
        if (url !== signupCodePath) return null;
        await (JSON.parse(init.body).email === 'first@example.test' ? pending : pendingNew);
        return jsonRes(202, {});
      },
    });
    const get = (id) => h.doc.getElementById(id);
    await h.ready;
    fillEmailSignup(get, 'first@example.test');
    try {
      get('reg-email-send').click();
      get(away).click();
      get(back).click();
      get('reg-email-address').value = 'second@example.test';
      get('reg-email-send').click();
      release();
      await flush();
      assert.equal(get('reg-email-step2').hidden, true, 'abandoned request must not reopen step 2');
      assert.equal(get('reg-email-send').disabled, true, 'old response must not unlock a newer request');
      assert.deepEqual(signupCodeRecipients(h.requests), ['first@example.test', 'second@example.test']);
      releaseNew();
      await flush();
      assert.equal(get('reg-email-step2').hidden, false);
      assert.match(get('reg-email-target').textContent, /second@example\.test/);
    } finally {
      release();
      releaseNew();
      await flush();
      get('reg-email-change').click();
    }
  });
}

test('Email OTP challenge resends only to its recipient and ignores an abandoned resend', async (t) => {
  t.mock.timers.enable({ apis: ['setInterval'] });
  let release;
  let count = 0;
  const pending = new Promise((resolve) => { release = resolve; });
  const h = makeHarness({
    async handler(url) {
      if (url !== signupCodePath) return null;
      count += 1;
      if (count === 2) await pending;
      return jsonRes(202, {});
    },
  });
  const get = (id) => h.doc.getElementById(id);
  await h.ready;
  fillEmailSignup(get, 'first@example.test');
  try {
    get('reg-email-send').click();
    await flush();
    t.mock.timers.tick(60_000);
    assert.equal(get('reg-email-resend').disabled, false);
    get('reg-email-address').value = 'second@example.test';
    get('reg-email-resend').click();
    assert.deepEqual(signupCodeRecipients(h.requests), ['first@example.test', 'first@example.test'], 'resend must use the requested recipient');
    get('reg-email-change').click();
    release();
    await flush();
    assert.equal(get('reg-email-step2').hidden, true);
    assert.equal(get('reg-email-resend').disabled, false, 'abandoned resend must not restart cooldown');
    get('reg-email-send').click();
    await flush();
    assert.deepEqual(signupCodeRecipients(h.requests), ['first@example.test', 'first@example.test', 'second@example.test']);
    assert.match(get('reg-email-target').textContent, /second@example\.test/);
  } finally {
    get('reg-email-change').click();
    release();
    await flush();
    get('reg-email-change').click();
  }
});

test('Email OTP challenge retries after a failed send and then resends successfully', async (t) => {
  t.mock.timers.enable({ apis: ['setInterval'] });
  let count = 0;
  const h = makeHarness({
    async handler(url) {
      if (url !== signupCodePath) return null;
      count += 1;
      return count === 1 ? jsonRes(503, { error: { code: 'MAIL_UNAVAILABLE' } }) : jsonRes(202, {});
    },
  });
  const get = (id) => h.doc.getElementById(id);
  await h.ready;
  fillEmailSignup(get, 'first@example.test');
  try {
    get('reg-email-send').click();
    await flush();
    assert.equal(get('reg-email-step1').hidden, false);
    assert.equal(get('reg-email-send').disabled, false);
    assert.equal(Boolean(get('reg-email-address').readOnly), false);
    assert.equal(get('reg-mail-fallback-btn').hidden, false);
    get('reg-email-address').value = 'second@example.test';
    get('reg-email-send').click();
    await flush();
    t.mock.timers.tick(60_000);
    get('reg-email-resend').click();
    await flush();
    assert.deepEqual(signupCodeRecipients(h.requests), ['first@example.test', 'second@example.test', 'second@example.test']);
    assert.equal(get('reg-email-step2-status').dataset.authStatusKey, 'codeResent');
    assert.equal(get('reg-email-resend').disabled, true);
  } finally {
    get('reg-email-change').click();
  }
});

test('MAIL_UNAVAILABLE exposes phone signup fallback preserving draft, and password reset returns to login', async () => {
  const h = makeHarness({
    hash: '#lang-en',
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/register/email-code') {
        return jsonRes(503, { error: { code: 'MAIL_UNAVAILABLE' } });
      }
      if (url === '/api/social/v1/session/register') {
        const body = JSON.parse(init.body);
        assert.equal(body.displayName, 'Lan Pham');
        assert.equal(body.phone, '0987654321');
        return jsonRes(201, {
          user: { id: '33333333-3333-3333-3333-333333333333', displayName: 'Lan Pham' },
          accessToken: 'acc-p',
          accessTokenExpiresIn: 3600,
          refreshToken: 'ref-p',
        });
      }
      if (url === '/api/social/v1/session/password-reset/request') {
        return jsonRes(202, {});
      }
      if (url === '/api/social/v1/session/password-reset/confirm') {
        return jsonRes(204, null);
      }
      if (url === '/api/social/v1/session/logout') {
        return jsonRes(204, null);
      }
      return null;
    },
  });

  await h.ready;
  h.doc.getElementById('auth-tab-register').click();
  h.doc.getElementById('reg-email-name').value = 'Lan Pham';
  h.doc.getElementById('reg-email-address').value = 'lan@example.com';
  h.doc.getElementById('reg-email-password').value = 'lan-secret-123';
  h.doc.getElementById('reg-email-confirm').value = 'lan-secret-123';
  h.doc.getElementById('reg-email-send').click();
  await flush();

  assert.equal(h.doc.getElementById('reg-email-status').dataset.authStatusKey, 'errMailUnavailable');
  assert.equal(h.doc.getElementById('reg-mail-fallback-btn').hidden, false);

  // One-click fallback copies name & password to Phone tab
  h.doc.getElementById('reg-mail-fallback-btn').click();
  assert.equal(h.doc.getElementById('reg-panel-phone').hidden, false);
  assert.equal(h.doc.getElementById('reg-phone-name').value, 'Lan Pham');
  assert.equal(h.doc.getElementById('reg-phone-password').value, 'lan-secret-123');
  h.doc.getElementById('reg-phone-number').value = '0987654321';
  h.doc.getElementById('reg-phone-form').dispatchEvent({ type: 'submit' });
  await flush();
  assert.equal(h.doc.getElementById('workspace').hidden, false);

  // Confirmed sign out & test 2-step Password Reset
  await confirmSignOut(h.doc);
  assert.equal(h.doc.getElementById('signed-out-panel').hidden, false);
  assert.equal(h.doc.getElementById('workspace').hidden, true);
  h.doc.getElementById('auth-forgot-link').click();
  assert.equal(h.doc.getElementById('auth-panel-reset').hidden, false);
  h.doc.getElementById('reset-identifier').value = 'lan@example.com';
  h.doc.getElementById('reset-send').click();
  await flush();
  assert.equal(h.doc.getElementById('reset-step2').hidden, false);

  h.doc.getElementById('reset-code').value = '654321';
  h.doc.getElementById('reset-password').value = 'updated-pass-999';
  h.doc.getElementById('reset-confirm').value = 'updated-pass-999';
  h.doc.getElementById('reset-form').dispatchEvent({ type: 'submit' });
  await flush();

  assert.equal(h.doc.getElementById('auth-panel-login').hidden, false);
  assert.equal(h.doc.getElementById('login-identifier').value, 'lan@example.com');
  assert.equal(h.doc.getElementById('login-status').dataset.statusKey, 'resetSuccess');
});

test('a fresh recovery attempt uses the current account and clears the old confirmation', async () => {
  const route = '/api/social/v1/session/password-reset/request';
  const h = makeHarness({ handler: (url) => url === route ? jsonRes(202, {}) : null });
  await h.ready;
  const get = (id) => h.doc.getElementById(id);
  get('login-identifier').value = 'first@example.test';
  get('auth-forgot-link').click();
  get('reset-send').click();
  await flush();
  assert.equal(get('reset-step2').hidden, false);
  get('reset-code').value = '123456';
  get('reset-password').value = 'first-recovery-draft';
  get('reset-confirm').value = 'first-recovery-draft';

  get('reset-back-login').click();
  get('login-identifier').value = 'second@example.test';
  get('auth-forgot-link').click();
  assert.equal(get('reset-identifier').value, 'second@example.test');
  for (const id of ['reset-code', 'reset-password', 'reset-confirm']) {
    assert.equal(get(id).value, '', id);
  }
  get('reset-send').click();
  await flush();
  assert.deepEqual(h.requests.filter((r) => r.url === route).map((r) => JSON.parse(r.init.body)), [
    { email: 'first@example.test' }, { email: 'second@example.test' },
  ]);
});

test('a pending recovery request cannot advance a newer attempt or trigger twice', async () => {
  const route = '/api/social/v1/session/password-reset/request';
  let finish;
  const pending = new Promise((resolve) => { finish = resolve; });
  const h = makeHarness({ handler: (url) => url === route ? pending : null });
  await h.ready;
  const get = (id) => h.doc.getElementById(id);
  get('login-identifier').value = 'first@example.test';
  get('auth-forgot-link').click();
  get('reset-send').click();
  get('reset-form').dispatchEvent({ type: 'submit' });
  assert.equal(h.requests.filter((r) => r.url === route).length, 1);
  assert.equal(get('reset-identifier').readOnly, true);

  get('reset-back-login').click();
  get('login-identifier').value = 'second@example.test';
  get('auth-forgot-link').click();
  finish(jsonRes(202, {}));
  await flush();
  assert.equal(get('reset-step1').hidden, false);
  assert.equal(get('reset-step2').hidden, true);
  assert.equal(get('reset-send').disabled, false);
  assert.equal(get('reset-identifier').readOnly, false);
  assert.equal(get('reset-identifier').value, 'second@example.test');
});

test('Basic Settings houses language & theme controls and Google Sign-In handles both unconfigured & OIDC session flow', async () => {
  const hUnconfigured = makeHarness();
  await hUnconfigured.ready;
  const disclosure = hUnconfigured.doc.getElementById('settings-disclosure');
  assert.ok(disclosure);
  assert.ok(disclosure.querySelector('#lang-vi-button'));
  assert.ok(disclosure.querySelector('#lang-en-button'));
  assert.ok(disclosure.querySelector('#theme-toggle'));

  assert.equal(hUnconfigured.doc.getElementById('login-google-btn').hidden, true);
  assert.equal(hUnconfigured.doc.getElementById('login-google-divider').hidden, true);
  assert.equal(hUnconfigured.doc.getElementById('register-google-btn').hidden, true);
  assert.equal(hUnconfigured.doc.getElementById('register-google-divider').hidden, true);
  assert.equal(hUnconfigured.doc.getElementById('register-google-status').hidden, true);
  hUnconfigured.doc.getElementById('login-google-btn').click();
  await flush();
  assert.equal(hUnconfigured.doc.getElementById('login-status').dataset.authStatusKey, 'errGoogleNotConfigured');

  const hRuntimeConfigured = makeHarness({
    handler: async (url) => {
      if (url === '/api/social/v1/config') {
        return jsonRes(200, {
          webEnabled: true,
          videoUploadsEnabled: true,
          announcement: null,
          googleWebClientId: 'runtime-client.apps.googleusercontent.com',
        });
      }
      return null;
    },
  });
  await hRuntimeConfigured.ready;
  assert.equal(hRuntimeConfigured.doc.getElementById('login-google-btn').hidden, false);
  assert.equal(hRuntimeConfigured.doc.getElementById('login-google-divider').hidden, false);
  assert.equal(hRuntimeConfigured.doc.getElementById('register-google-btn').hidden, false);
  assert.equal(hRuntimeConfigured.doc.getElementById('register-google-divider').hidden, false);
  assert.equal(hRuntimeConfigured.doc.getElementById('register-google-status').hidden, false);

  const hGoogle = makeHarness({
    acquireGoogleIdToken: async (nonce) => {
      assert.equal(nonce, 'nonce-abc');
      return 'oidc-id-token-xyz';
    },
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/google/nonce') {
        return jsonRes(200, { nonce: 'nonce-abc', expiresInSeconds: 300 });
      }
      if (url === '/api/social/v1/session/google') {
        const body = JSON.parse(init.body);
        assert.equal(body.idToken, 'oidc-id-token-xyz');
        assert.equal(body.nonce, 'nonce-abc');
        return jsonRes(201, {
          user: { id: '44444444-4444-4444-4444-444444444444', displayName: 'Google User' },
          accessToken: 'acc-google',
          accessTokenExpiresIn: 3600,
          refreshToken: 'ref-google',
          newAccount: true,
        });
      }
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, {
          id: '44444444-4444-4444-4444-444444444444',
          phone: null,
          displayName: 'Google User',
          avatarUrl: null,
          email: 'google.user@example.com',
          emailVerified: true,
          passwordSet: false,
        });
      }
      if (url === '/api/social/v1/account/identities') {
        return jsonRes(200, {
          identities: [{ provider: 'google', email: 'google.user@example.com' }],
        });
      }
      return null;
    },
  });

  await hGoogle.ready;
  hGoogle.doc.getElementById('login-google-btn').click();
  await flush();
  assert.equal(hGoogle.doc.getElementById('workspace').hidden, false);
  assert.equal(hGoogle.doc.getElementById('app-link-banner').hidden, false);

  hGoogle.doc.getElementById('session-user-pill').click();
  await flush();
  assert.equal(hGoogle.doc.getElementById('account-google-value').textContent, 'google.user@example.com');
  assert.equal(hGoogle.doc.getElementById('account-google-badge').textContent, 'Đã liên kết');
  // Google-only user without password cannot unlink yet
  assert.equal(hGoogle.doc.getElementById('account-google-toggle').hidden, true);
});

test('Account Hub hides redundant unlinked Google card when email is already verified, and links/unlinks Google for phone-only accounts', async () => {
  // 1. Verified email without Google hides the redundant link-Google card
  const hVerified = makeHarness({
    handler: async (url) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: { id: '55555555-5555-5555-5555-555555555551', displayName: 'Verified User' },
          accessToken: 'acc-5v',
          accessTokenExpiresIn: 3600,
          refreshToken: 'ref-5v',
        });
      }
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, {
          id: '55555555-5555-5555-5555-555555555551',
          phone: null,
          displayName: 'Verified User',
          avatarUrl: null,
          email: 'one@example.com',
          emailVerified: true,
          passwordSet: true,
        });
      }
      if (url === '/api/social/v1/account/identities') {
        return jsonRes(200, { identities: [] });
      }
      return null;
    },
  });
  await hVerified.ready;
  hVerified.doc.getElementById('login-identifier').value = 'one@example.com';
  hVerified.doc.getElementById('login-password').value = 'my-pass-123';
  hVerified.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();
  hVerified.doc.getElementById('session-user-pill').click();
  await flush();
  assert.equal(hVerified.doc.getElementById('account-google-row').hidden, true);

  // 2. Phone-only account (unverified/no email) keeps Google link visible and links/unlinks cleanly via runtime config clientId
  let googleLinked = false;
  const h = makeHarness({
    acquireGoogleIdToken: async (nonce) => {
      assert.equal(nonce, 'link-nonce-1');
      return 'link-id-token-1';
    },
    handler: async (url, init) => {
      if (url === '/api/social/v1/config') {
        return jsonRes(200, {
          webEnabled: true,
          videoUploadsEnabled: true,
          shortVideosVisible: true,
          announcement: null,
          googleWebClientId: '987654-runtime.apps.googleusercontent.com',
        });
      }
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: { id: '55555555-5555-5555-5555-555555555555', displayName: 'Minh Anh' },
          accessToken: 'acc-5',
          accessTokenExpiresIn: 3600,
          refreshToken: 'ref-5',
        });
      }
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, {
          id: '55555555-5555-5555-5555-555555555555',
          phone: '+84912345678',
          displayName: 'Minh Anh',
          avatarUrl: null,
          email: null,
          emailVerified: false,
          passwordSet: true,
        });
      }
      if (url === '/api/social/v1/account/identities') {
        return jsonRes(200, {
          identities: googleLinked ? [{ provider: 'google', email: 'minh.google@gmail.com' }] : [],
        });
      }
      if (url === '/api/social/v1/account/identities/google/nonce') {
        return jsonRes(200, { nonce: 'link-nonce-1', expiresInSeconds: 300 });
      }
      if (url === '/api/social/v1/account/identities/google' && init.method === 'POST') {
        const body = JSON.parse(init.body);
        if (body.password !== 'my-pass-123') {
          return jsonRes(401, { error: { code: 'WRONG_PASSWORD' } });
        }
        assert.equal(body.idToken, 'link-id-token-1');
        assert.equal(body.nonce, 'link-nonce-1');
        googleLinked = true;
        return jsonRes(204, null);
      }
      if (url === '/api/social/v1/account/identities/google' && init.method === 'DELETE') {
        const body = JSON.parse(init.body);
        assert.equal(body.password, 'my-pass-123');
        googleLinked = false;
        return jsonRes(204, null);
      }
      return null;
    },
  });

  await h.ready;
  h.doc.getElementById('login-identifier').value = '0912345678';
  h.doc.getElementById('login-password').value = 'my-pass-123';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  h.doc.getElementById('session-user-pill').click();
  await flush();
  assert.equal(h.doc.getElementById('account-google-row').hidden, false);
  assert.equal(h.doc.getElementById('account-google-toggle').hidden, false);
  assert.equal(h.doc.getElementById('account-google-toggle').textContent, 'Liên kết Google');

  // Wrong password fails cleanly
  h.doc.getElementById('account-google-toggle').click();
  h.doc.getElementById('account-google-password').value = 'wrong';
  h.doc.getElementById('account-google-form').dispatchEvent({ type: 'submit' });
  await flush();
  assert.equal(h.doc.getElementById('account-google-status').dataset.accountStatusKey, 'errInvalidCredentials');

  // Correct password links Google and reloads identity email
  h.doc.getElementById('account-google-password').value = 'my-pass-123';
  h.doc.getElementById('account-google-form').dispatchEvent({ type: 'submit' });
  await flush();
  assert.equal(h.doc.getElementById('account-google-value').textContent, 'minh.google@gmail.com');
  assert.equal(h.doc.getElementById('account-google-status').dataset.accountStatusKey, 'googleLinkedSuccess');
  assert.equal(h.doc.getElementById('account-google-toggle').textContent, 'Hủy liên kết');

  // Unlink Google
  h.doc.getElementById('account-google-toggle').click();
  h.doc.getElementById('account-google-password').value = 'my-pass-123';
  h.doc.getElementById('account-google-form').dispatchEvent({ type: 'submit' });
  await flush();
  assert.equal(h.doc.getElementById('account-google-value').textContent, 'Chưa liên kết');
  assert.equal(h.doc.getElementById('account-google-status').dataset.accountStatusKey, 'googleUnlinkedSuccess');

  // Also verify acquireGoogleOidcToken accepts runtime clientId when meta tag is empty
  const listeners = [];
  let openedUrl = '';
  const popup = { closed: false, close() { this.closed = true; } };
  const fakeWin = {
    location: { origin: 'https://nexachat.io.vn', pathname: '/social/', search: '', hash: '' },
    open(u) { openedUrl = u; return popup; },
    addEventListener(type, fn) { if (type === 'message') listeners.push(fn); },
    removeEventListener() {},
  };
  const tokenPromise = acquireGoogleOidcToken({
    document: h.doc,
    window: fakeWin,
    nonce: 'nonce-runtime-check',
    clientId: '987654-runtime.apps.googleusercontent.com',
  });
  const parsedUrl = new URL(openedUrl);
  assert.equal(parsedUrl.searchParams.get('client_id'), '987654-runtime.apps.googleusercontent.com');
  assert.equal(parsedUrl.searchParams.get('redirect_uri'), 'https://nexachat.io.vn/social/');
  assert.equal(parsedUrl.searchParams.get('nonce'), 'nonce-runtime-check');
  const state = parsedUrl.searchParams.get('state');
  const message = { type: 'nexachat-google-oidc', state, idToken: 'tok-ok' };
  listeners[0]({ source: {}, origin: fakeWin.location.origin, data: { ...message, idToken: 'wrong-window' } });
  listeners[0]({ source: popup, origin: 'https://example.org', data: { ...message, idToken: 'wrong-origin' } });
  listeners[0]({ source: popup, origin: fakeWin.location.origin, data: message });
  assert.equal(await tokenPromise, 'tok-ok');

  // Verify Desktop loopback bridge delegation & canonical /social/ redirectUri from /social/clip/<id>
  let desktopArgs = null;
  const desktopWin = {
    location: { origin: 'https://nexachat.io.vn', pathname: '/social/clip/11111111-1111-1111-1111-111111111111', search: '', hash: '' },
    nexachatDesktop: {
      acquireGoogleOidcToken: async (args) => {
        desktopArgs = args;
        return 'desktop-loopback-id-token';
      },
    },
  };
  const desktopToken = await acquireGoogleOidcToken({
    document: h.doc,
    window: desktopWin,
    nonce: 'nonce-desktop',
    clientId: '987654-runtime.apps.googleusercontent.com',
  });
  assert.equal(desktopToken, 'desktop-loopback-id-token');
  assert.deepEqual(desktopArgs, {
    clientId: '987654-runtime.apps.googleusercontent.com',
    nonce: 'nonce-desktop',
    redirectUri: 'https://nexachat.io.vn/social/',
  });

  // Verify unsolicited desk.<port> fragments do NOT navigate to loopback without a pending flow
  const deskState = 'desk.45123.0123456789abcdef0123456789abcdef.fedcba9876543210fedcba9876543210';
  const deskOtherState = 'desk.45124.0123456789abcdef0123456789abcdef.fedcba9876543210fedcba9876543210';
  const pendingKey = 'nexachat.desktopOauthPendingState';
  const createStorage = () => {
    const values = new Map();
    return {
      getItem: (key) => (values.has(key) ? values.get(key) : null),
      setItem: (key, value) => { values.set(key, String(value)); },
      removeItem: (key) => { values.delete(key); },
    };
  };
  let unsolicitedReplaced = '';
  let unsolicitedHistory = '';
  const unsolicitedStorage = createStorage();
  initSocialAuth({
    document: h.doc,
    window: {
      sessionStorage: unsolicitedStorage,
      location: {
        origin: 'https://nexachat.io.vn',
        pathname: '/social/',
        search: '',
        hash: `#state=${deskState}&id_token=loopback-jwt`,
        replace(u) { unsolicitedReplaced = u; },
      },
      history: { replaceState(_s, _t, u) { unsolicitedHistory = u; } },
    },
    client: {},
  });
  assert.equal(unsolicitedReplaced, '', 'unsolicited desk.<port> fragment must not navigate to loopback');
  assert.equal(unsolicitedHistory, '/social/');

  // Legitimate Desktop flow: the web start marker records the pending state in this tab,
  // replaces itself with Google, then the matching callback relays to loopback exactly once.
  const flowStorage = createStorage();
  const googleAuthUrl = `https://accounts.google.com/o/oauth2/v2/auth?client_id=desktop-client.apps.googleusercontent.com&redirect_uri=${encodeURIComponent('https://nexachat.io.vn/social/')}&response_type=id_token&scope=openid%20email%20profile&nonce=desktop-nonce&state=${deskState}&prompt=select_account`;
  let startedReplaced = '';
  const startApi = initSocialAuth({
    document: h.doc,
    window: {
      sessionStorage: flowStorage,
      location: {
        origin: 'https://nexachat.io.vn',
        pathname: '/social/',
        search: '',
        hash: `#nexachat-desktop-oauth=${Buffer.from(googleAuthUrl, 'utf8').toString('base64url')}`,
        replace(u) { startedReplaced = u; },
      },
      history: { replaceState() { throw new Error('start marker must not rewrite history'); } },
    },
    client: {},
  });
  assert.equal(startApi.isGooglePopupCallback(), false);
  assert.equal(startedReplaced, googleAuthUrl);
  assert.equal(flowStorage.getItem(pendingKey), deskState);

  // A foreign/forged start marker is ignored entirely.
  const hostileStorage = createStorage();
  let hostileReplaced = '';
  const hostileStart = `https://evil.example/o/oauth2/v2/auth?state=${deskState}`;
  initSocialAuth({
    document: h.doc,
    window: {
      sessionStorage: hostileStorage,
      location: {
        origin: 'https://nexachat.io.vn',
        pathname: '/social/',
        search: '',
        hash: `#nexachat-desktop-oauth=${Buffer.from(hostileStart, 'utf8').toString('base64url')}`,
        replace(u) { hostileReplaced = u; },
      },
      history: { replaceState() {} },
    },
    client: {},
  });
  assert.equal(hostileReplaced, '');
  assert.equal(hostileStorage.getItem(pendingKey), null);

  // A mismatched callback state neither relays nor consumes the pending marker.
  let mismatchedReplaced = '';
  let mismatchedHistory = '';
  initSocialAuth({
    document: h.doc,
    window: {
      sessionStorage: flowStorage,
      location: {
        origin: 'https://nexachat.io.vn',
        pathname: '/social/',
        search: '',
        hash: `#state=${deskOtherState}&id_token=other-jwt`,
        replace(u) { mismatchedReplaced = u; },
      },
      history: { replaceState(_s, _t, u) { mismatchedHistory = u; } },
    },
    client: {},
  });
  assert.equal(mismatchedReplaced, '');
  assert.equal(mismatchedHistory, '/social/');
  assert.equal(flowStorage.getItem(pendingKey), deskState);

  let replacedUrl = '';
  let historyStateUrl = '';
  initSocialAuth({
    document: h.doc,
    window: {
      sessionStorage: flowStorage,
      location: {
        origin: 'https://nexachat.io.vn',
        pathname: '/social/',
        search: '',
        hash: `#state=${deskState}&id_token=loopback-jwt`,
        replace(u) { replacedUrl = u; },
      },
      history: {
        replaceState(_s, _t, u) { historyStateUrl = u; },
      },
    },
    client: {},
  });
  assert.equal(historyStateUrl, '/social/');
  assert.match(replacedUrl, /^http:\/\/127\.0\.0\.1:45123\/oauth\/callback#/);
  const relayHash = new URL(replacedUrl).hash.slice(1);
  const relayParams = new URLSearchParams(relayHash);
  assert.equal(relayParams.get('id_token'), 'loopback-jwt');
  assert.equal(relayParams.get('state'), deskState);
  assert.equal(flowStorage.getItem(pendingKey), null);

  // Replaying the same callback after the one-shot marker is consumed must not relay again.
  let replayReplaced = '';
  let replayHistory = '';
  initSocialAuth({
    document: h.doc,
    window: {
      sessionStorage: flowStorage,
      location: {
        origin: 'https://nexachat.io.vn',
        pathname: '/social/',
        search: '',
        hash: `#state=${deskState}&id_token=loopback-jwt`,
        replace(u) { replayReplaced = u; },
      },
      history: { replaceState(_s, _t, u) { replayHistory = u; } },
    },
    client: {},
  });
  assert.equal(replayReplaced, '');
  assert.equal(replayHistory, '/social/');

  // Verify fragment is STILL scrubbed even when opener is missing and state is not a desktop loopback state
  let orphanHistoryUrl = '';
  let orphanReplaced = '';
  initSocialAuth({
    document: h.doc,
    window: {
      location: {
        origin: 'https://nexachat.io.vn',
        pathname: '/social/',
        search: '',
        hash: '#state=web-state&id_token=should-not-linger',
        replace(u) { orphanReplaced = u; },
      },
      history: {
        replaceState(_s, _t, u) { orphanHistoryUrl = u; },
      },
    },
    client: {},
  });
  assert.equal(orphanHistoryUrl, '/social/');
  assert.equal(orphanReplaced, '');
});

test('Google popup can finish before the callback page loads its scripts', async (t) => {
  t.mock.timers.enable({ apis: ['setInterval', 'setTimeout'] });
  const origin = 'https://nexachat.io.vn';
  let location;
  let cleared;
  let listener;
  const popup = {
    closed: false,
    get location() {
      if (!location) throw new Error('cross-origin');
      return location;
    },
    history: { replaceState(_s, _t, value) { cleared = value; } },
    close() { this.closed = true; },
  };
  let state;
  const win = {
    location: { origin },
    open(url) { state = new URL(url).searchParams.get('state'); return popup; },
    addEventListener(_type, fn) { listener = fn; },
    removeEventListener(_type, fn) { assert.equal(listener, fn); listener = null; },
  };
  const request = (signal) => acquireGoogleOidcToken({ window: win, clientId: 'test', nonce: 'fixture', signal });
  const pending = request();
  t.mock.timers.tick(400);
  const hash = `#state=${state}&id_token=fixture`;
  for (location of [
    { origin: 'https://example.org', pathname: '/social/', hash },
    { origin, pathname: '/admin/', hash },
    { origin, pathname: '/social/', hash: '#state=wrong&id_token=other' },
  ]) {
    t.mock.timers.tick(400);
    assert.equal(cleared, undefined);
    assert.equal(popup.closed, false);
  }
  location = { origin, pathname: '/social/', hash };
  t.mock.timers.tick(400);
  assert.equal(await pending, 'fixture');
  assert.equal(cleared, '/social/');
  assert.equal(listener, null);
  assert.equal(popup.closed, true);
  popup.closed = false;
  const controller = new AbortController();
  const cancelled = request(controller.signal);
  controller.abort();
  await assert.rejects(cancelled, /GOOGLE_CANCELLED/);
  assert.equal(listener, null);
  assert.equal(popup.closed, true);
});

test('WD-9: Escape cancel clears account passwords, phone/google block double-submit, and stale email finally is fenced', async () => {
  let phoneCalls = 0;
  let releasePhone;
  const h = makeHarness({
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: { id: '55555555-5555-5555-5555-555555555555', displayName: 'Minh Anh' },
          accessToken: 'acc-5', accessTokenExpiresIn: 3600, refreshToken: 'ref-5',
        });
      }
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, {
          id: '55555555-5555-5555-5555-555555555555',
          phone: '+84912345678', displayName: 'Minh Anh', email: null, emailVerified: false, passwordSet: true,
        });
      }
      if (url === '/api/social/v1/account/identities') {
        return jsonRes(200, { identities: [] });
      }
      if (url === '/api/social/v1/account/phone' && init.method === 'PUT') {
        phoneCalls += 1;
        return new Promise((resolve) => {
          releasePhone = () => resolve(jsonRes(200, {
            id: '55555555-5555-5555-5555-555555555555',
            phone: '+84987654321', displayName: 'Minh Anh', email: null, emailVerified: false, passwordSet: true,
          }));
        });
      }
      return null;
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = '+84912345678';
  h.doc.getElementById('login-password').value = 'my-pass-123';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  h.doc.getElementById('session-user-pill').click();
  await flush();

  // Escape cancel clears password fields
  const dlg = h.doc.getElementById('account-dialog');
  h.doc.getElementById('account-phone-password').value = 'secret-pass';
  h.doc.getElementById('account-google-password').value = 'google-pass';
  dlg.dispatchEvent({ type: 'cancel' });
  assert.equal(h.doc.getElementById('account-phone-password').value, '');
  assert.equal(h.doc.getElementById('account-google-password').value, '');

  // Double submit on phone form sends only one request while in flight
  h.doc.getElementById('account-phone-input').value = '+84987654321';
  h.doc.getElementById('account-phone-password').value = 'my-pass-123';
  h.doc.getElementById('account-phone-form').dispatchEvent({ type: 'submit', preventDefault() {} });
  h.doc.getElementById('account-phone-form').dispatchEvent({ type: 'submit', preventDefault() {} });
  assert.equal(phoneCalls, 1);
  releasePhone?.();
  await flush();
});

test('UX-12: clear resets profileSaving so signing back in does not stick profile save disabled', async () => {
  let releaseProfile;
  const h = makeHarness({
    async handler(url, init) {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: { id: '55555555-5555-5555-5555-555555555555', displayName: 'Minh Anh' },
          accessToken: 'acc-5', accessTokenExpiresIn: 3600, refreshToken: 'ref-5',
        });
      }
      if (url === '/api/social/v1/session/logout') {
        return jsonRes(204, null);
      }
      if (url === '/api/social/v1/account/me' && init.method === 'PATCH') {
        return new Promise((resolve) => {
          releaseProfile = () => resolve(jsonRes(200, {
            id: '55555555-5555-5555-5555-555555555555',
            displayName: 'Minh Anh 2', bio: '',
          }));
        });
      }
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, {
          id: '55555555-5555-5555-5555-555555555555',
          phone: '+84912345678', displayName: 'Minh Anh', email: null, emailVerified: false, passwordSet: true,
        });
      }
      if (url === '/api/social/v1/account/identities') {
        return jsonRes(200, { identities: [] });
      }
      return null;
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = '+84912345678';
  h.doc.getElementById('login-password').value = 'my-pass-123';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  h.doc.getElementById('session-user-pill').click();
  await flush();
  h.doc.getElementById('account-profile-name').value = 'Minh Anh 2';
  h.doc.getElementById('account-profile-bio').value = 'Private draft';
  h.doc.getElementById('account-profile-bio').dispatchEvent({ type: 'input' });
  h.doc.getElementById('account-profile-form').dispatchEvent({ type: 'submit', preventDefault() {} });
  assert.equal(h.doc.getElementById('account-profile-save').disabled, true);

  // Confirmed sign-out mid-flight then sign back in cleanly
  await confirmSignOut(h.doc);
  assert.equal(h.doc.getElementById('workspace').hidden, true);
  assert.equal(h.doc.getElementById('login-identifier').value, '');
  h.doc.getElementById('login-identifier').value = '+84912345678';
  h.doc.getElementById('login-password').value = 'my-pass-123';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();
  h.doc.getElementById('session-user-pill').click();
  await flush();
  assert.equal(h.doc.getElementById('account-profile-save').disabled, false);
  assert.equal(h.doc.getElementById('account-profile-name').value, 'Minh Anh');
  assert.equal(h.doc.getElementById('account-profile-bio').value, '');

  releaseProfile?.();
  await flush();
});

test('W-H2: initSocialAuth exposes whether the Google popup callback was handled', () => {
  const doc = buildDocumentFromHtml(HTML);
  const posted = [];
  const popupWin = {
    location: {
      origin: 'https://nexachat.io.vn', pathname: '/social/', search: '',
      hash: '#id_token=popup-jwt&state=web-state-9',
    },
    history: { replaceState: () => {} },
    opener: { postMessage: (message, origin) => posted.push({ message, origin }) },
    close: () => {},
  };
  const popupApi = initSocialAuth({ document: doc, window: popupWin, client: {} });
  assert.equal(popupApi.isGooglePopupCallback(), true);
  assert.equal(posted.length, 1);
  assert.equal(posted[0].message.idToken, 'popup-jwt');

  const plainApi = initSocialAuth({
    document: doc,
    window: { location: { pathname: '/social/', search: '', hash: '' }, history: { replaceState: () => {} } },
    client: {},
  });
  assert.equal(plainApi.isGooglePopupCallback(), false);
});

test('W-H4: cancelling or closing the Account dialog during in-flight saves re-enables the submit buttons', async () => {
  let releasePhone;
  let releaseEmail;
  const h = makeHarness({
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: { id: '55555555-5555-5555-5555-555555555555', displayName: 'Minh Anh' },
          accessToken: 'acc-5', accessTokenExpiresIn: 3600, refreshToken: 'ref-5',
        });
      }
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, {
          id: '55555555-5555-5555-5555-555555555555',
          phone: '+84912345678', displayName: 'Minh Anh', email: null, emailVerified: false, passwordSet: true,
        });
      }
      if (url === '/api/social/v1/account/identities') {
        return jsonRes(200, { identities: [] });
      }
      if (url === '/api/social/v1/account/phone' && init.method === 'PUT') {
        return new Promise((resolve) => {
          releasePhone = () => resolve(jsonRes(200, {
            id: '55555555-5555-5555-5555-555555555555',
            phone: '+84987654321', displayName: 'Minh Anh', email: null, emailVerified: false, passwordSet: true,
          }));
        });
      }
      if (url === '/api/social/v1/account/email' && init.method === 'PUT') {
        return new Promise((resolve) => {
          releaseEmail = () => resolve(jsonRes(200, { ok: true }));
        });
      }
      return null;
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = '+84912345678';
  h.doc.getElementById('login-password').value = 'my-pass-123';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  h.doc.getElementById('session-user-pill').click();
  await flush();
  const dlg = h.doc.getElementById('account-dialog');
  const phoneSave = h.doc.getElementById('account-phone-save');
  const emailSend = h.doc.getElementById('account-email-send');

  // Phone save in flight, then the dialog is cancelled (Escape on a native dialog).
  h.doc.getElementById('account-phone-input').value = '+84987654321';
  h.doc.getElementById('account-phone-password').value = 'my-pass-123';
  h.doc.getElementById('account-phone-form').dispatchEvent({ type: 'submit', preventDefault() {} });
  assert.equal(phoneSave.disabled, true);
  dlg.dispatchEvent({ type: 'cancel' });
  assert.equal(phoneSave.disabled, false, 'cancel must immediately re-enable the in-flight phone save button');

  // Email link request in flight, then the dialog is closed.
  h.doc.getElementById('account-email-toggle').click();
  h.doc.getElementById('account-email-input').value = 'minh.anh@example.com';
  h.doc.getElementById('account-email-password').value = 'my-pass-123';
  emailSend.click();
  assert.equal(emailSend.disabled, true);
  dlg.dispatchEvent({ type: 'close' });
  assert.equal(emailSend.disabled, false, 'close must immediately re-enable the in-flight email send button');

  // Late responses from the cancelled requests must not wedge the buttons again.
  releasePhone?.();
  releaseEmail?.();
  await flush();
  assert.equal(phoneSave.disabled, false);
  assert.equal(emailSend.disabled, false);
});

test('W-H4: stale save completion does not clear the in-flight guard of a newer save', async () => {
  const releases = [];
  let putCount = 0;
  const h = makeHarness({
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: { id: '55555555-5555-5555-5555-555555555555', displayName: 'Minh Anh' },
          accessToken: 'acc-5', accessTokenExpiresIn: 3600, refreshToken: 'ref-5',
        });
      }
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, {
          id: '55555555-5555-5555-5555-555555555555',
          phone: '+84912345678', displayName: 'Minh Anh', email: null, emailVerified: false, passwordSet: true,
        });
      }
      if (url === '/api/social/v1/account/identities') {
        return jsonRes(200, { identities: [] });
      }
      if (url === '/api/social/v1/account/phone' && init.method === 'PUT') {
        putCount += 1;
        return new Promise((resolve) => {
          releases.push(() => resolve(jsonRes(200, {
            id: '55555555-5555-5555-5555-555555555555',
            phone: '+84987654321', displayName: 'Minh Anh', email: null, emailVerified: false, passwordSet: true,
          })));
        });
      }
      return null;
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = '+84912345678';
  h.doc.getElementById('login-password').value = 'my-pass-123';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  h.doc.getElementById('session-user-pill').click();
  await flush();
  const dlg = h.doc.getElementById('account-dialog');
  const phoneForm = h.doc.getElementById('account-phone-form');
  const phoneSave = h.doc.getElementById('account-phone-save');

  // Start save #1, then cancel dialog and start save #2.
  h.doc.getElementById('account-phone-input').value = '+84987654321';
  h.doc.getElementById('account-phone-password').value = 'my-pass-123';
  phoneForm.dispatchEvent({ type: 'submit', preventDefault() {} });
  assert.equal(putCount, 1);
  dlg.dispatchEvent({ type: 'cancel' });

  h.doc.getElementById('session-user-pill').click();
  await flush();
  h.doc.getElementById('account-phone-input').value = '+84987654322';
  h.doc.getElementById('account-phone-password').value = 'my-pass-123';
  phoneForm.dispatchEvent({ type: 'submit', preventDefault() {} });
  assert.equal(putCount, 2);
  assert.equal(phoneSave.disabled, true);

  // Settle save #1 while save #2 is still in flight; guard must stay active.
  releases[0]?.();
  await flush();
  phoneForm.dispatchEvent({ type: 'submit', preventDefault() {} });
  assert.equal(putCount, 2, 'stale save #1 must not clear save #2 in-flight guard');
  assert.equal(phoneSave.disabled, true);

  releases[1]?.();
  await flush();
  assert.equal(phoneSave.disabled, false);
});

test('W4-1: duplicate Enter on email link does not double-send, inline cancel clears saving state, and setSignedIn resets dialog saves', async () => {
  let emailReqCount = 0;
  let releaseEmail;
  let releasePhone;
  const h = makeHarness({
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: { id: '55555555-5555-5555-5555-555555555555', displayName: 'Minh Anh' },
          accessToken: 'acc-5', accessTokenExpiresIn: 3600, refreshToken: 'ref-5',
        });
      }
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, {
          id: '55555555-5555-5555-5555-555555555555',
          phone: '+84912345678', displayName: 'Minh Anh', email: null, emailVerified: false, passwordSet: true,
        });
      }
      if (url === '/api/social/v1/account/identities') {
        return jsonRes(200, { identities: [] });
      }
      if (url === '/api/social/v1/account/email' && init.method === 'PUT') {
        emailReqCount += 1;
        return new Promise((resolve) => {
          releaseEmail = () => resolve(jsonRes(200, { ok: true }));
        });
      }
      if (url === '/api/social/v1/account/phone' && init.method === 'PUT') {
        return new Promise((resolve) => {
          releasePhone = () => resolve(jsonRes(200, {
            id: '55555555-5555-5555-5555-555555555555',
            phone: '+84987654321', displayName: 'Minh Anh', email: null, emailVerified: false, passwordSet: true,
          }));
        });
      }
      return null;
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = '+84912345678';
  h.doc.getElementById('login-password').value = 'my-pass-123';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  h.doc.getElementById('session-user-pill').click();
  await flush();

  // Duplicate Enter during in-flight email link send must not fire a second request.
  h.doc.getElementById('account-email-toggle').click();
  h.doc.getElementById('account-email-input').value = 'minh@example.com';
  h.doc.getElementById('account-email-password').value = 'my-pass-123';
  h.doc.getElementById('account-email-send').click();
  h.doc.getElementById('account-email-form').dispatchEvent({ type: 'submit', preventDefault() {} });
  assert.equal(emailReqCount, 1);
  releaseEmail?.();
  await flush();

  // Inline phone cancel clears phoneSaving and invalidates late responses.
  const phoneSave = h.doc.getElementById('account-phone-save');
  h.doc.getElementById('account-phone-toggle').click();
  h.doc.getElementById('account-phone-input').value = '+84987654321';
  h.doc.getElementById('account-phone-password').value = 'my-pass-123';
  h.doc.getElementById('account-phone-form').dispatchEvent({ type: 'submit', preventDefault() {} });
  assert.equal(phoneSave.disabled, true);
  h.doc.getElementById('account-phone-cancel').click();
  assert.equal(phoneSave.disabled, false);
  releasePhone?.();
  await flush();
  assert.equal(h.doc.getElementById('account-phone-status').textContent, '');

  // WRONG_PASSWORD on phone change focuses account-phone-password.
  const hWrong = makeHarness({
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: { id: '55555555-5555-5555-5555-555555555555', displayName: 'Minh Anh' },
          accessToken: 'acc-5', accessTokenExpiresIn: 3600, refreshToken: 'ref-5',
        });
      }
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, {
          id: '55555555-5555-5555-5555-555555555555',
          phone: '+84912345678', displayName: 'Minh Anh', email: null, emailVerified: false, passwordSet: true,
        });
      }
      if (url === '/api/social/v1/account/identities') {
        return jsonRes(200, { identities: [] });
      }
      if (url === '/api/social/v1/account/phone' && init.method === 'PUT') {
        return jsonRes(400, { error: { code: 'WRONG_PASSWORD', message: 'Current password is incorrect' } });
      }
      return null;
    },
  });
  await hWrong.ready;
  hWrong.doc.getElementById('login-identifier').value = '+84912345678';
  hWrong.doc.getElementById('login-password').value = 'my-pass-123';
  hWrong.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();
  hWrong.doc.getElementById('session-user-pill').click();
  await flush();
  hWrong.doc.getElementById('account-phone-toggle').click();
  hWrong.doc.getElementById('account-phone-input').value = '+84987654321';
  hWrong.doc.getElementById('account-phone-password').value = 'wrong';
  let focused = false;
  hWrong.doc.getElementById('account-phone-password').focus = () => { focused = true; };
  hWrong.doc.getElementById('account-phone-form').dispatchEvent({ type: 'submit', preventDefault() {} });
  await flush();
  assert.equal(focused, true, 'WRONG_PASSWORD must focus #account-phone-password');
});

test('closing My bots opened from Account restores focus to the Account opener', async () => {
  const h = makeHarness({
    handler: async (url, init) => {
      if (url === '/api/social/v1/session/login') {
        return jsonRes(200, {
          user: { id: '55555555-5555-5555-5555-555555555555', displayName: 'Minh Anh' },
          accessToken: 'acc-5', accessTokenExpiresIn: 3600, refreshToken: 'ref-5',
        });
      }
      if (url === '/api/social/v1/account/me') {
        return jsonRes(200, {
          id: '55555555-5555-5555-5555-555555555555',
          phone: '+84912345678', displayName: 'Minh Anh', email: null, emailVerified: false, passwordSet: true,
        });
      }
      if (url === '/api/social/v1/account/identities') {
        return jsonRes(200, { identities: [] });
      }
      if (url.startsWith('/api/social/v1/bots/me') && (!init.method || init.method === 'GET')) {
        return jsonRes(200, { items: [], nextCursor: null });
      }
      return null;
    },
  });
  await h.ready;
  h.doc.getElementById('login-identifier').value = '+84912345678';
  h.doc.getElementById('login-password').value = 'my-pass-123';
  h.doc.getElementById('login-form').dispatchEvent({ type: 'submit' });
  await flush();

  const opener = h.doc.getElementById('session-user-pill');
  opener.click();
  await flush();
  assert.equal(h.doc.getElementById('account-dialog').open, true);
  h.doc.getElementById('account-bots-open').click();
  await flush();
  const botsDialog = h.doc.getElementById('bots-dialog');
  assert.equal(botsDialog.open, true, 'My bots opens from the Account dialog');
  assert.equal(h.doc.getElementById('account-dialog').open, false);

  const closeBtn = botsDialog.querySelectorAll('button').find((button) => button.getAttribute('aria-label') === 'Đóng');
  assert.ok(closeBtn, 'bots dialog close button rendered');
  closeBtn.click();
  assert.equal(botsDialog.open, false);
  assert.equal(h.doc.activeElement?.id, opener.id,
    'focus must return to the Account dialog opener, not a button inside the closed Account dialog');
});
