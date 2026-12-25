import { runInNewContext } from 'node:vm';
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import test from 'node:test';

const pageScript = readFileSync(new URL('../offline.js', import.meta.url), 'utf8');

function createButton() {
  const attributes = {};
  return {
    textContent: '',
    disabled: false,
    attributes,
    addEventListener(name, callback) {
      if (name === 'click') this.click = callback;
    },
    setAttribute(name, value) {
      attributes[name] = String(value);
    },
    getAttribute(name) {
      return attributes[name] ?? null;
    },
  };
}

function load(language, retryOnline, search = '') {
  const focusCalls = [];
  const nodes = {
    'offline-heading': {
      textContent: '',
      focus(...args) {
        focusCalls.push(args);
      },
    },
    'offline-instruction': { textContent: '' },
    'retry-btn': createButton(),
    'offline-web-link': { textContent: '' },
    'offline-download-link': { textContent: '' },
  };
  const document = { documentElement: { dataset: {} }, title: '', getElementById: (id) => nodes[id] };
  const window = { location: { href: 'file:///offline.html', search }, nexachatDesktop: { retryOnline } };
  runInNewContext(pageScript, { document, navigator: { language }, window });
  return { nodes, document, window, focusCalls };
}

test('the offline screen sets one language for the instruction and retry action', () => {
  for (const [locale, language, action] of [
    ['vi-VN', 'vi', 'Thử lại'],
    ['en-GB', 'en', 'Retry'],
    ['fr-FR', 'en', 'Retry'],
  ]) {
    const { nodes, document } = load(locale);
    assert.equal(document.documentElement.lang, language);
    assert.equal(nodes['retry-btn'].textContent, action);
    assert.ok(nodes['offline-heading'].textContent.includes('NexaChat'));
    assert.ok(nodes['offline-instruction'].textContent.includes(action));
    assert.equal(document.title, `${nodes['offline-heading'].textContent} · NexaChat`);
  }
});

test('the offline screen prefers the host-provided language query over navigator.language', () => {
  for (const [navigatorLanguage, search, expected, action] of [
    ['en-US', '?reason=offline&lang=vi', 'vi', 'Thử lại'],
    ['vi-VN', '?lang=en', 'en', 'Retry'],
    ['en-US', '?lang=VI', 'vi', 'Thử lại'],
    ['vi-VN', '?lang=fr', 'vi', 'Thử lại'],
    ['en-US', '?lang=fr', 'en', 'Retry'],
    ['en-US', '?reason=offline&lang=vi&retryFailed=1', 'vi', 'Thử lại'],
  ]) {
    const { nodes, document } = load(navigatorLanguage, undefined, search);
    assert.equal(document.documentElement.lang, expected, `${navigatorLanguage} ${search}`);
    assert.equal(nodes['retry-btn'].textContent, action);
    assert.ok(nodes['offline-heading'].textContent.includes('NexaChat'));
  }
});

test('retry uses the desktop bridge and retains the official web fallback', () => {
  let retries = 0;
  const desktop = load('vi-VN', () => retries++);
  desktop.nodes['retry-btn'].click();
  assert.equal(retries, 1);
  assert.equal(desktop.window.location.href, 'file:///offline.html');

  const browser = load('en-US');
  browser.nodes['retry-btn'].click();
  assert.equal(browser.window.location.href, 'https://nexachat.io.vn/social/');
});

test('the offline screen distinguishes crash recovery and retry failures cleanly', () => {
  const crashNodes = {
    'offline-heading': { textContent: '' },
    'offline-instruction': { textContent: '' },
    'offline-status': { textContent: '' },
    'retry-btn': createButton(),
  };
  const crashDocument = { documentElement: {}, title: '', getElementById: (id) => crashNodes[id] };
  runInNewContext(pageScript, {
    document: crashDocument,
    navigator: { language: 'en-US' },
    window: { location: { href: 'file:///offline.html', search: '?reason=crash&retryFailed=1' } },
  });
  assert.ok(crashNodes['offline-heading'].textContent.includes('stopped unexpectedly'));
  assert.ok(crashNodes['offline-status'].textContent.includes('Still offline'));
  assert.equal(crashDocument.title, 'NexaChat stopped unexpectedly · NexaChat');
});

function loadWithTimers(language, { retryOnline, search = '' } = {}) {
  const nodes = {
    'offline-heading': { textContent: '' },
    'offline-instruction': { textContent: '' },
    'offline-status': { textContent: '' },
    'retry-btn': createButton(),
  };
  const listeners = new Map();
  const timers = new Map();
  let nextTimerId = 1;
  const window = {
    location: { href: 'file:///offline.html', search },
    nexachatDesktop: retryOnline ? { retryOnline } : undefined,
    addEventListener(name, callback) {
      const list = listeners.get(name) || [];
      list.push(callback);
      listeners.set(name, list);
    },
  };
  const setTimeout = (fn, ms) => {
    const id = nextTimerId++;
    timers.set(id, { fn, ms });
    return id;
  };
  const clearTimeout = (id) => {
    timers.delete(id);
  };
  runInNewContext(pageScript, {
    document: { documentElement: {}, getElementById: (id) => nodes[id] },
    navigator: { language },
    window,
    setTimeout,
    clearTimeout,
  });
  return {
    nodes,
    timers,
    dispatch(name, event) {
      for (const callback of listeners.get(name) || []) callback(event);
    },
  };
}

test('a slow retry stays busy and the watchdog never reports still offline', () => {
  let retries = 0;
  const page = loadWithTimers('en-US', { retryOnline: () => retries++ });
  page.nodes['retry-btn'].click();
  page.nodes['retry-btn'].click();
  assert.equal(retries, 1);
  assert.equal(page.nodes['retry-btn'].disabled, false);
  assert.equal(page.nodes['retry-btn'].getAttribute('aria-disabled'), 'true');
  assert.equal(page.nodes['retry-btn'].getAttribute('aria-busy'), 'true');
  assert.equal(page.nodes['offline-status'].textContent, 'Trying to reconnect…');
  assert.equal(page.timers.size, 1);
  const [watchdog] = [...page.timers.values()];
  assert.equal(watchdog.ms, 8000);

  watchdog.fn();
  assert.doesNotMatch(page.nodes['offline-status'].textContent, /Still offline/);
  assert.match(page.nodes['offline-status'].textContent, /taking longer than expected/);
  assert.equal(page.nodes['retry-btn'].getAttribute('aria-disabled'), 'false');
  assert.equal(page.nodes['retry-btn'].getAttribute('aria-busy'), 'false');
});

test('navigation start cancels the watchdog and keeps the busy state honest', () => {
  const page = loadWithTimers('vi-VN', { retryOnline: () => {} });
  page.nodes['retry-btn'].click();
  assert.equal(page.nodes['offline-status'].textContent, 'Đang thử kết nối lại…');
  const watchdog = [...page.timers.values()][0];
  assert.ok(watchdog);

  page.dispatch('pagehide');
  assert.equal(page.timers.size, 0);

  // Even a captured callback cannot overwrite the state once unloading began.
  watchdog.fn();
  assert.equal(page.nodes['retry-btn'].getAttribute('aria-disabled'), 'true');
  assert.equal(page.nodes['offline-status'].textContent, 'Đang thử kết nối lại…');

  // Restoring from the back/forward cache re-enables Retry cleanly.
  page.dispatch('pageshow', { persisted: true });
  assert.equal(page.nodes['retry-btn'].getAttribute('aria-disabled'), 'false');
  assert.equal(page.nodes['offline-status'].textContent, '');
});

test('a failing retry bridge reports still offline immediately and restores Retry', () => {
  const page = loadWithTimers('en-US', {
    retryOnline: () => {
      throw new Error('bridge unavailable');
    },
  });
  page.nodes['retry-btn'].click();
  assert.equal(page.nodes['retry-btn'].getAttribute('aria-disabled'), 'false');
  assert.equal(
    page.nodes['offline-status'].textContent,
    'Still offline. Check your connection and try again.',
  );
  assert.equal(page.timers.size, 0);
});

test('the offline screen focuses its recovery heading and forces theme color-scheme', () => {
  for (const search of ['', '?reason=offline', '?reason=crash', '?reason=offline&retryFailed=1']) {
    const { focusCalls, nodes } = load('en-US', undefined, search);
    assert.equal(focusCalls.length, 1, search);
    assert.equal(focusCalls[0].length, 1, search);
    assert.equal(focusCalls[0][0].preventScroll, true, search);
    assert.ok(nodes['offline-heading'].textContent.includes('NexaChat'));
  }

  const html = readFileSync(new URL('../offline.html', import.meta.url), 'utf8');
  assert.match(html, /<h1 id="offline-heading" tabindex="-1" aria-describedby="offline-instruction">/);
  assert.match(
    html,
    /id="offline-status"[^>]*role="status"[^>]*aria-live="polite"|id="offline-status"[^>]*aria-live="polite"[^>]*role="status"/,
  );

  const css = readFileSync(new URL('../offline.css', import.meta.url), 'utf8');
  assert.match(css, /:root\[data-theme="light"\]\s*\{\s*color-scheme:\s*light;/);
  assert.match(css, /:root\[data-theme="dark"\]\s*\{\s*color-scheme:\s*dark;/);
  assert.match(css, /#offline-heading:focus\s*\{\s*outline:\s*none;/);
  assert.match(css, /@media\s*\(forced-colors:\s*active\)/);
  assert.match(css, /border:\s*1px\s+solid\s+ButtonText/);
  assert.match(css, /outline:\s*2px\s+solid\s+Highlight/);
});

test('retryFailed=1 links offline-status into heading aria-describedby and missing navigator.language falls back to en (L12)', () => {
  const makeHeading = () => {
    const attrs = { 'aria-describedby': 'offline-instruction' };
    return {
      textContent: '',
      setAttribute(name, value) {
        attrs[name] = String(value);
      },
      getAttribute(name) {
        return attrs[name] ?? null;
      },
    };
  };
  const failedNodes = {
    'offline-heading': makeHeading(),
    'offline-instruction': { textContent: '' },
    'offline-status': { textContent: '' },
    'retry-btn': createButton(),
  };
  const failedDoc = { documentElement: {}, title: '', getElementById: (id) => failedNodes[id] };
  runInNewContext(pageScript, {
    document: failedDoc,
    navigator: {},
    window: { location: { href: 'file:///offline.html', search: '?reason=offline&retryFailed=1' } },
  });
  assert.equal(failedDoc.documentElement.lang, 'en');
  assert.equal(failedNodes['offline-heading'].getAttribute('aria-describedby'), 'offline-instruction offline-status');

  const okNodes = {
    'offline-heading': makeHeading(),
    'offline-instruction': { textContent: '' },
    'offline-status': { textContent: '' },
    'retry-btn': createButton(),
  };
  runInNewContext(pageScript, {
    document: { documentElement: {}, title: '', getElementById: (id) => okNodes[id] },
    navigator: { language: null },
    window: { location: { href: 'file:///offline.html', search: '?reason=offline' } },
  });
  assert.equal(okNodes['offline-heading'].getAttribute('aria-describedby'), 'offline-instruction');
});

test('online auto-retry is debounced and cancelled by offline flapping, manual Retry, or pagehide (L12)', () => {
  let retries = 0;
  const page = loadWithTimers('en-US', { retryOnline: () => { retries += 1; } });

  page.dispatch('online');
  assert.equal(retries, 0);
  assert.equal(page.timers.size, 1);
  const [firstTimer] = [...page.timers.values()];
  assert.equal(firstTimer.ms, 1500);

  // Rapid duplicate online events collapse to one debounced timer.
  page.dispatch('online');
  assert.equal(page.timers.size, 1);
  const [secondTimer] = [...page.timers.values()];
  assert.notEqual(secondTimer, firstTimer);

  // Flapping offline cancels the scheduled auto-retry.
  page.dispatch('offline');
  assert.equal(page.timers.size, 0);

  // Manual retry supersedes any pending online auto-retry.
  page.dispatch('online');
  assert.equal(page.timers.size, 1);
  page.nodes['retry-btn'].click();
  assert.equal(retries, 1);
  assert.equal(page.timers.size, 1, 'only the 8s watchdog remains active');
  assert.equal([...page.timers.values()][0].ms, 8000);

  // Reset via bfcache restore, verify online debounce fires once when settled.
  page.dispatch('pageshow', { persisted: true });
  page.dispatch('pagehide');
  assert.equal(page.timers.size, 0);
  page.dispatch('online');
  assert.equal(page.timers.size, 1);
  const [settledTimer] = [...page.timers.values()];
  settledTimer.fn();
  assert.equal(retries, 2);
});

function interactiveButton(attributes = {}) {
  const attrs = { ...attributes };
  const listeners = {};
  return {
    textContent: '',
    attributes: attrs,
    addEventListener(name, callback) {
      (listeners[name] ||= []).push(callback);
    },
    click() {
      for (const callback of listeners.click || []) callback();
    },
    setAttribute(name, value) {
      attrs[name] = String(value);
    },
    getAttribute(name) {
      return attrs[name] ?? null;
    },
  };
}

function loadInteractive({
  search = '',
  navigatorLanguage = 'vi-VN',
  storage = {},
  lightSystem = false,
  storageThrows = false,
  retryOnline = () => {},
} = {}) {
  const store = new Map(Object.entries(storage));
  const nodes = {
    'offline-heading': interactiveButton({ 'aria-describedby': 'offline-instruction' }),
    'offline-instruction': { textContent: '' },
    'offline-status': { textContent: '' },
    'retry-btn': interactiveButton(),
    'offline-web-link': { textContent: '' },
    'offline-download-link': { textContent: '' },
    'offline-lang-vi': interactiveButton({ 'aria-pressed': 'true' }),
    'offline-lang-en': interactiveButton({ 'aria-pressed': 'false' }),
    'offline-theme': interactiveButton({ 'aria-pressed': 'false' }),
  };
  nodes['offline-heading'].focus = () => {};
  const calls = [];
  const root = {
    dataset: {},
    setAttribute(name, value) {
      root[name] = value;
    },
  };
  const document = { documentElement: root, title: '', getElementById: (id) => nodes[id] };
  const localStorage = {
    getItem(key) {
      if (storageThrows) throw new Error('Storage restricted');
      return store.has(key) ? store.get(key) : null;
    },
    setItem(key, value) {
      if (storageThrows) throw new Error('Storage restricted');
      store.set(key, String(value));
    },
  };
  const window = {
    location: { href: 'file:///offline.html', search },
    localStorage,
    matchMedia: (query) => ({
      matches: query === '(prefers-color-scheme: light)' ? lightSystem : !lightSystem,
    }),
    nexachatDesktop: {
      retryOnline,
      setLanguage: (value) => calls.push(['language', value]),
      setTheme: (value) => calls.push(['theme', value]),
    },
    addEventListener() {},
  };
  runInNewContext(pageScript, { document, navigator: { language: navigatorLanguage }, window });
  return { nodes, root, document, store, calls };
}

test('offline page language buttons switch every string in place and persist the choice', () => {
  const page = loadInteractive({ search: '?reason=offline&retryFailed=1&theme=dark', navigatorLanguage: 'vi-VN' });
  assert.equal(page.document.documentElement.lang, 'vi');
  assert.equal(page.nodes['offline-status'].textContent, 'Vẫn chưa kết nối được. Kiểm tra mạng rồi thử lại.');
  assert.equal(page.nodes['offline-heading'].getAttribute('aria-describedby'), 'offline-instruction offline-status');

  page.nodes['offline-lang-en'].click();
  assert.equal(page.document.documentElement.lang, 'en');
  assert.equal(page.document.title, 'Can’t connect to NexaChat · NexaChat');
  assert.equal(page.nodes['offline-heading'].textContent, 'Can’t connect to NexaChat');
  assert.equal(page.nodes['offline-instruction'].textContent, 'Check your internet connection, then select Retry.');
  assert.equal(page.nodes['retry-btn'].textContent, 'Retry');
  assert.equal(page.nodes['offline-web-link'].textContent, 'Open NexaChat on the web');
  assert.equal(page.nodes['offline-download-link'].textContent, 'Download for desktop');
  assert.equal(page.nodes['offline-status'].textContent, 'Still offline. Check your connection and try again.');
  assert.equal(page.nodes['offline-lang-en'].getAttribute('aria-pressed'), 'true');
  assert.equal(page.nodes['offline-lang-vi'].getAttribute('aria-pressed'), 'false');
  assert.equal(page.store.get('nexachat-lang'), 'en');
  assert.equal(page.store.get('social.language'), 'en');
  assert.deepEqual(page.calls, [['language', 'en']]);
  assert.equal(page.root.dataset.theme, 'dark', 'language switching keeps the host theme');
  assert.equal(page.nodes['offline-theme'].getAttribute('aria-label'), 'Switch to light theme');

  page.nodes['offline-lang-vi'].click();
  assert.equal(page.document.documentElement.lang, 'vi');
  assert.equal(page.nodes['offline-status'].textContent, 'Vẫn chưa kết nối được. Kiểm tra mạng rồi thử lại.');
  assert.equal(page.store.get('nexachat-lang'), 'vi');
  assert.equal(page.store.get('social.language'), 'vi');
  assert.deepEqual(page.calls.at(-1), ['language', 'vi']);
});

test('offline page language survives a pending retry and updates its status copy', () => {
  const page = loadInteractive({ navigatorLanguage: 'vi-VN' });
  page.nodes['retry-btn'].click();
  assert.equal(page.nodes['retry-btn'].getAttribute('aria-disabled'), 'true');
  assert.equal(page.nodes['offline-status'].textContent, 'Đang thử kết nối lại…');
  page.nodes['offline-lang-en'].click();
  assert.equal(page.nodes['retry-btn'].textContent, 'Retry');
  assert.equal(page.nodes['offline-status'].textContent, 'Trying to reconnect…');
  assert.equal(page.nodes['retry-btn'].getAttribute('aria-disabled'), 'true');
});

test('offline page prefers query, then stored, then navigator language and theme', () => {
  const stored = loadInteractive({
    navigatorLanguage: 'vi-VN',
    storage: { 'nexachat-lang': 'en', 'social.theme.v2': 'light' },
    lightSystem: false,
  });
  assert.equal(stored.document.documentElement.lang, 'en');
  assert.equal(stored.root.dataset.theme, 'light');
  assert.equal(stored.nodes['offline-theme'].getAttribute('aria-pressed'), 'false');
  assert.equal(stored.nodes['offline-theme'].getAttribute('aria-label'), 'Switch to dark theme');

  const query = loadInteractive({
    navigatorLanguage: 'en-US',
    storage: { 'nexachat-lang': 'en', 'social.theme.v2': 'light' },
    search: '?lang=vi&theme=dark',
  });
  assert.equal(query.document.documentElement.lang, 'vi');
  assert.equal(query.root.dataset.theme, 'dark');
  assert.equal(query.nodes['offline-theme'].getAttribute('aria-label'), 'Chuyển sang giao diện sáng');

  const systemLight = loadInteractive({ navigatorLanguage: 'en-US', lightSystem: true });
  assert.equal(systemLight.root.dataset.theme, undefined, 'system preference stays CSS-driven until toggled');
  assert.equal(systemLight.nodes['offline-theme'].getAttribute('aria-pressed'), 'false');
  assert.equal(systemLight.nodes['offline-theme'].getAttribute('aria-label'), 'Switch to dark theme');
});

test('offline page theme toggle flips theme, label and persistence, and survives read-only storage', () => {
  const page = loadInteractive({ navigatorLanguage: 'vi-VN', lightSystem: false });
  assert.equal(page.nodes['offline-theme'].getAttribute('aria-pressed'), 'true');
  assert.equal(page.nodes['offline-theme'].getAttribute('aria-label'), 'Chuyển sang giao diện sáng');
  page.nodes['offline-theme'].click();
  assert.equal(page.root.dataset.theme, 'light');
  assert.equal(page.store.get('social.theme.v2'), 'light');
  assert.equal(page.nodes['offline-theme'].getAttribute('aria-pressed'), 'false');
  assert.equal(page.nodes['offline-theme'].getAttribute('aria-label'), 'Chuyển sang giao diện tối');
  assert.equal(page.nodes['offline-theme'].getAttribute('title'), 'Chuyển sang giao diện tối');
  assert.deepEqual(page.calls.at(-1), ['theme', 'light']);
  page.nodes['offline-theme'].click();
  assert.equal(page.root.dataset.theme, 'dark');
  assert.equal(page.store.get('social.theme.v2'), 'dark');
  assert.equal(page.nodes['offline-theme'].getAttribute('aria-pressed'), 'true');
  assert.equal(page.nodes['offline-theme'].getAttribute('aria-label'), 'Chuyển sang giao diện sáng');
  page.nodes['offline-lang-en'].click();
  assert.equal(page.nodes['offline-theme'].getAttribute('aria-label'), 'Switch to light theme');

  const restricted = loadInteractive({ navigatorLanguage: 'vi-VN', storageThrows: true });
  restricted.nodes['offline-lang-en'].click();
  assert.equal(restricted.document.documentElement.lang, 'en');
  restricted.nodes['offline-theme'].click();
  assert.equal(restricted.root.dataset.theme, 'light');
  assert.equal(restricted.nodes['offline-theme'].getAttribute('aria-label'), 'Switch to dark theme');
  assert.equal(restricted.nodes['offline-heading'].textContent, 'Can’t connect to NexaChat');
});

test('offline page ships in-page language and theme controls under the same strict CSP', () => {
  const html = readFileSync(new URL('../offline.html', import.meta.url), 'utf8');
  assert.match(html, /<div class="tools">[\s\S]*id="offline-lang-vi"[^>]*aria-pressed="true">Tiếng Việt<\/button>[\s\S]*id="offline-lang-en"[^>]*aria-pressed="false">English<\/button>/);
  assert.match(html, /id="offline-theme"[^>]*aria-pressed="false"[^>]*aria-label="Chuyển sang giao diện sáng"[^>]*title="Chuyển sang giao diện sáng"/);
  const scriptTags = html.match(/<script\b[^>]*>/g) || [];
  assert.equal(scriptTags.length, 2, 'only offline-init.js and offline.js are loaded');
  for (const tag of scriptTags) {
    assert.match(tag, /\bsrc="(?:offline-init|offline)\.js"/, 'no inline script is added');
  }
  assert.equal(html.includes('style='), false, 'no inline style is added');

  const css = readFileSync(new URL('../offline.css', import.meta.url), 'utf8');
  assert.match(css, /\.tools\s*\{[^}]*display:\s*flex;[^}]*flex-wrap:\s*wrap;/);
  assert.match(css, /\.lang-switch\s*\{[^}]*flex-wrap:\s*wrap;[^}]*border-radius:\s*26px;/, 'wrapped rows keep a rounded-rectangle radius at 200% text');
  assert.match(css, /\.tools \.lang-switch button\s*\{[^}]*min-height:\s*44px;[^}]*border-radius:\s*22px;/);
  assert.match(css, /\.tools \.theme-toggle\s*\{[^}]*width:\s*44px;[^}]*height:\s*44px;/);
  assert.match(css, /\.tools \.lang-switch button\[aria-pressed="true"\][^{]*\{[^}]*background:\s*#733f68;[^}]*color:\s*#fffcff;/);
  assert.match(css, /\.tools \.lang-switch button\[aria-pressed="true"\]:hover:not\(:disabled\):not\(\[aria-disabled="true"\]\)/, 'the selected pill keeps its fill while hovered');
  assert.match(css, /:root\[data-theme="light"\]\s*\.icon-moon\s*\{\s*display:\s*block;/);
  assert.match(css, /:root\[data-theme="dark"\]\s*\.icon-sun\s*\{\s*display:\s*block;/);
  assert.match(css, /\.tools \.theme-toggle:focus-visible\s*\{[^}]*outline:\s*2px solid var\(--link\);/);
});

test('the offline screen localizes web and desktop-download fallback links under the page CSP', () => {
  for (const [locale, search, expectedLang, web, download] of [
    ['vi-VN', '', 'vi', 'Mở NexaChat trên web', 'Tải ứng dụng cho máy tính'],
    ['en-US', '', 'en', 'Open NexaChat on the web', 'Download for desktop'],
    ['vi-VN', '?lang=en&theme=dark&reason=offline&retryFailed=1', 'en', 'Open NexaChat on the web', 'Download for desktop'],
    ['en-US', '?lang=vi&reason=crash', 'vi', 'Mở NexaChat trên web', 'Tải ứng dụng cho máy tính'],
  ]) {
    const { nodes, document } = load(locale, undefined, search);
    assert.equal(document.documentElement.lang, expectedLang, `${locale} ${search}`);
    assert.equal(nodes['offline-web-link'].textContent, web, `${locale} ${search}`);
    assert.equal(nodes['offline-download-link'].textContent, download, `${locale} ${search}`);
  }

  const html = readFileSync(new URL('../offline.html', import.meta.url), 'utf8');
  assert.match(html, /<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src 'self' data:; style-src 'self'; script-src 'self'">/);
  assert.match(
    html,
    /<nav class="alternatives"[^>]*>[\s\S]*?<a id="offline-web-link" href="https:\/\/nexachat\.io\.vn\/social\/">[^<]+<\/a>[\s\S]*?<a id="offline-download-link" href="https:\/\/nexachat\.io\.vn\/download\.html">[^<]+<\/a>[\s\S]*?<\/nav>/,
  );

  const css = readFileSync(new URL('../offline.css', import.meta.url), 'utf8');
  assert.match(css, /\.alternatives a\s*\{[^}]*min-height:\s*44px;/);
  assert.match(css, /\.alternatives a\s*\{[^}]*text-decoration:\s*underline;/);
  assert.match(css, /\.alternatives a:focus-visible\s*\{[^}]*outline:\s*2px solid var\(--link\);/);
  // Theme query params override the media query and keep the link colours aligned.
  assert.match(css, /:root\[data-theme="light"\]\s*\{\s*color-scheme:\s*light;\s*--link:\s*#733f68;/);
  assert.match(css, /:root\[data-theme="dark"\]\s*\{\s*color-scheme:\s*dark;\s*--link:\s*#f4b2e2;/);
});
