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
