/**
 * Regression tests for public marketing-site UI/UX fixes:
 * - form error styling inside `.prose` pages (specificity over `.prose p`);
 * - 404 recovery actions stay in one language without JavaScript;
 * - app-color palettes keep AA contrast on banners, CTA hover and route states;
 * - the join invite fallback never steals focus or stacks timers;
 * - hash changes into a previously hidden landing pane scroll to the fragment;
 * - language changes in another tab stay in sync.
 */
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const SITE = new URL('../../site/', import.meta.url);
const read = (path) => readFileSync(new URL(path, SITE), 'utf8');

test('prose form errors keep the error color and size instead of muted body copy', () => {
  const css = read('style.css');
  assert.match(css, /\.prose \.form-error\s*\{[^}]*color:\s*var\(--error\);/);
  assert.match(css, /\.prose \.form-error\s*\{[^}]*font-size:\s*0\.875rem;/);
  // Guard the trap this fixes: `.prose p` (0,1,1) outranks `.form-error` (0,1,0).
  assert.match(css, /\.prose p,\s*\.prose li\s*\{[^}]*color:\s*var\(--text-muted\);/);
  const html = read('delete-account.html');
  assert.ok((html.match(/class="form-error/g) || []).length >= 8);
});

test('404 recovery actions hide the inactive language without JavaScript', () => {
  const html = read('404.html');
  assert.doesNotMatch(html, /id="lang-(vi|en)"/);
  assert.match(
    html,
    /<span class="page-actions"><a class="btn" href="\/#lang-vi" lang="vi">Trang chủ<\/a><a class="btn" href="\/#lang-en" lang="en">Home<\/a><\/span>/,
  );
  const css = read('style.css');
  assert.match(
    css,
    /html:not\(\[data-lang\]\)\s+body:not\(:has\(#lang-en\)\)\s+\.page-actions\s+a\[lang='en'\]/,
  );
});

function rgb(hex) {
  const value = hex.replace('#', '');
  return [0, 2, 4].map((offset) => Number.parseInt(value.slice(offset, offset + 2), 16));
}

function luminance(hex) {
  const [r, g, b] = rgb(hex).map((channel) => channel / 255).map((channel) => (
    channel <= 0.03928 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4
  ));
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

function contrast(a, b) {
  const first = luminance(a);
  const second = luminance(b);
  return (Math.max(first, second) + 0.05) / (Math.min(first, second) + 0.05);
}

function mix(a, b, weight) {
  const first = rgb(a);
  const second = rgb(b);
  return '#' + first.map((channel, index) => Math.round(
    channel * weight + second[index] * (1 - weight),
  ).toString(16).padStart(2, '0')).join('');
}

function appColorPresets(css) {
  const presets = {};
  for (const match of css.matchAll(/:root\[data-app-color="(\w+)"\]\s*\{([^}]*)\}/g)) {
    presets[match[1]] = Object.fromEntries(
      [...match[2].matchAll(/--([\w-]+):\s*(#[0-9a-f]{6})/gi)].map((token) => [token[1], token[2].toLowerCase()]),
    );
  }
  return presets;
}

test('app-color palettes keep AA contrast on banner titles, CTA hover and route hover/press states', () => {
  const css = read('assets/app-color.css');
  assert.match(
    css,
    /:root\[data-app-color\] \.platform-banner strong \{[^}]*color:\s*color-mix\(in srgb, var\(--primary\) 72%, var\(--ink\)\);/,
  );
  assert.match(
    css,
    /:root\[data-app-color\] \.btn-light:hover \{[^}]*color:\s*color-mix\(in srgb, var\(--btn-bg\) 80%, #000\);/,
  );
  assert.match(
    css,
    /:root\[data-app-color\] \.product-route:not\(:first-child\):hover,\s*:root\[data-app-color\] \.product-route:not\(:first-child\):active \{[^}]*color:\s*color-mix\(in srgb, var\(--primary\) 78%, var\(--ink\)\);/,
  );
  // The landing CTA keeps its fixed palette gradient in both schemes; translucent
  // white tints and the soft lead colour dropped below 4.5:1 on lighter fills.
  assert.match(css, /:root\[data-app-color\] \.cta__lead \{[^}]*color:\s*#fff;/);
  assert.match(
    css,
    /:root\[data-app-color\] \.cta__actions \.cta__web \{[^}]*background:\s*var\(--pressed\);/,
  );
  assert.match(
    css,
    /:root\[data-app-color\] \.cta__actions \.cta__web:hover \{[^}]*background:\s*var\(--deep\);/,
  );

  const presets = appColorPresets(css);
  assert.ok(Object.keys(presets).length >= 7);
  const lightInk = '#171c22';
  const darkInk = '#edf1f5';
  for (const [name, tokens] of Object.entries(presets)) {
    assert.match(tokens.fill, /^#[0-9a-f]{6}$/, name + ' missing --fill');
    assert.match(tokens.bright, /^#[0-9a-f]{6}$/, name + ' missing --bright');

    // .btn-light:hover keeps the #eedbea hover surface in both schemes.
    assert.ok(contrast(mix(tokens.fill, '#000000', 0.8), '#eedbea') >= 4.5, name + ' CTA hover');
    // .platform-banner strong sits on a 12% primary tint over the scheme's card surface.
    assert.ok(
      contrast(mix(tokens.fill, lightInk, 0.72), mix(tokens.fill, '#ffffff', 0.12)) >= 4.5,
      name + ' light banner title',
    );
    assert.ok(
      contrast(mix(tokens.bright, darkInk, 0.72), mix(tokens.bright, '#171a1e', 0.12)) >= 4.5,
      name + ' dark banner title',
    );
    // .product-route hover (--secondary-bg) and press (--secondary-hover).
    assert.ok(contrast(mix(tokens.fill, lightInk, 0.78), '#ecf0f4') >= 4.5, name + ' light route hover');
    assert.ok(contrast(mix(tokens.fill, lightInk, 0.78), '#e5eaef') >= 4.5, name + ' light route press');
    assert.ok(contrast(mix(tokens.bright, darkInk, 0.78), '#21252a') >= 4.5, name + ' dark route hover');
    assert.ok(contrast(mix(tokens.bright, darkInk, 0.78), '#2b3036') >= 4.5, name + ' dark route press');
    // White CTA copy and the solid web button on the pressed -> fill -> pressed gradient.
    for (const surface of ['fill', 'pressed', 'deep']) {
      assert.match(tokens[surface] ?? '', /^#[0-9a-f]{6}$/, name + ' missing --' + surface);
      assert.ok(contrast('#ffffff', tokens[surface]) >= 4.5, `${name} CTA white on --${surface}`);
    }
  }
});

test('privacy policy discloses every localStorage key the public site scripts write', () => {
  const written = new Set();
  for (const source of [read('lang.js'), read('assets/app-color.js')]) {
    const constants = Object.fromEntries(
      [...source.matchAll(/const\s+(\w+)\s*=\s*'([^']+)'/g)].map((match) => [match[1], match[2]]),
    );
    for (const match of source.matchAll(/localStorage\.setItem\(\s*(?:'([^']+)'|(\w+))/g)) {
      const key = match[1] || constants[match[2]];
      assert.ok(key, `unresolved localStorage.setItem argument in ${match[0]}`);
      written.add(key);
    }
  }
  assert.deepEqual([...written].sort(), ['nexa.appColor', 'nexachat-lang', 'social.language', 'social.theme.v2']);
  const html = read('privacy.html');
  const viStart = html.indexOf('<section id="lang-vi"');
  const enStart = html.indexOf('<section id="lang-en"');
  assert.ok(viStart > 0 && enStart > viStart, 'privacy.html needs both language sections');
  for (const [lang, section] of [['vi', html.slice(viStart, enStart)], ['en', html.slice(enStart)]]) {
    for (const key of written) {
      assert.ok(section.includes(`<code>${key}</code>`), `privacy.html (${lang}) must disclose ${key}`);
    }
  }
});

function stubElement() {
  return {
    attrs: new Map(),
    listeners: {},
    focused: false,
    setAttribute(name, value) { this.attrs.set(name, String(value)); },
    removeAttribute(name) { this.attrs.delete(name); },
    hasAttribute(name) { return this.attrs.has(name); },
    getAttribute(name) { return this.attrs.get(name) ?? null; },
    addEventListener(type, listener) { (this.listeners[type] ??= []).push(listener); },
    focus() { this.focused = true; },
  };
}

function runJoinPage() {
  const els = Object.fromEntries([
    'invite-valid', 'invite-invalid', 'invite-pending', 'btn-open-app', 'join-skip', 'main', 'app-fallback',
  ].map((id) => [id, stubElement()]));
  for (const id of ['invite-valid', 'invite-invalid', 'invite-pending', 'app-fallback']) {
    els[id].setAttribute('hidden', '');
  }
  const body = stubElement();
  const documentElement = stubElement();
  const otherControl = stubElement();
  const timers = new Map();
  const cleared = [];
  let nextTimer = 1;
  const documentStub = {
    readyState: 'complete',
    hidden: false,
    visibilityState: 'visible',
    activeElement: body,
    body,
    documentElement,
    getElementById: (id) => els[id] ?? null,
    addEventListener() {},
  };
  const windowStub = {
    location: { pathname: '/join/' + 'A'.repeat(43), search: '', hash: '' },
  };
  const evaluate = new Function('document', 'window', 'setTimeout', 'clearTimeout', read('join/join.js'));
  evaluate(
    documentStub,
    windowStub,
    (callback, delay) => {
      const id = nextTimer++;
      timers.set(id, { callback, delay });
      return id;
    },
    (id) => {
      cleared.push(id);
      timers.delete(id);
    },
  );
  const clickOpen = () => {
    for (const listener of els['btn-open-app'].listeners.click ?? []) listener();
  };
  const fireTimers = () => {
    const pending = [...timers.entries()];
    timers.clear();
    for (const [, { callback }] of pending) callback();
  };
  return { els, documentStub, otherControl, timers, cleared, clickOpen, fireTimers };
}

test('join invite fallback does not steal focus from a visitor who tabbed elsewhere', () => {
  const page = runJoinPage();
  assert.equal(page.els['invite-valid'].hasAttribute('hidden'), false);
  assert.equal(page.els['btn-open-app'].getAttribute('href'), 'nexachat://join/' + 'A'.repeat(43));

  page.clickOpen();
  assert.equal(page.timers.size, 1);
  assert.equal([...page.timers.values()][0].delay, 2500);

  // The visitor tabs to another control while waiting for the app to open.
  page.documentStub.activeElement = page.otherControl;
  page.fireTimers();
  assert.equal(page.els['app-fallback'].hasAttribute('hidden'), false);
  assert.equal(page.els['app-fallback'].focused, false);
  assert.equal(page.documentStub.activeElement, page.otherControl);
});

test('join invite fallback focuses the status when focus stayed on the trigger and never stacks timers', () => {
  const focused = runJoinPage();
  focused.clickOpen();
  focused.fireTimers();
  assert.equal(focused.els['app-fallback'].hasAttribute('hidden'), false);
  assert.equal(focused.els['app-fallback'].focused, true);

  const repeated = runJoinPage();
  repeated.clickOpen();
  repeated.clickOpen();
  assert.equal(repeated.cleared.length, 1, 'second click clears the first fallback timer');
  assert.equal(repeated.timers.size, 1);
  repeated.documentStub.activeElement = repeated.otherControl;
  repeated.fireTimers();
  assert.equal(repeated.els['app-fallback'].hasAttribute('hidden'), false);
  assert.equal(repeated.els['app-fallback'].focused, false);

  // Clicking again after the recovery hint is visible must not re-run or refocus it.
  repeated.clickOpen();
  assert.equal(repeated.timers.size, 0);
  assert.equal(repeated.els['app-fallback'].focused, false);
});

function paneStub(id) {
  const children = new Set();
  return {
    id,
    add(node) { children.add(node); return node; },
    contains(node) { return node === this || children.has(node); },
  };
}

async function withLangPage({ hash = '', stored = new Map() } = {}, run) {
  const previous = {
    document: globalThis.document,
    window: globalThis.window,
    location: globalThis.location,
    history: globalThis.history,
    localStorage: globalThis.localStorage,
  };
  const listeners = new Map();
  const scrollCalls = [];
  const viPane = paneStub('lang-vi');
  const enPane = paneStub('lang-en');
  const featuresVi = viPane.add({
    id: 'features-vi',
    scrolled: 0,
    scrollIntoView() { this.scrolled += 1; },
  });
  const featuresEn = enPane.add({
    id: 'features-en',
    scrolled: 0,
    scrollIntoView() { this.scrolled += 1; },
  });
  const outsideTarget = {
    id: 'main',
    scrolled: 0,
    scrollIntoView() { this.scrolled += 1; },
  };
  const elements = new Map([
    ['lang-vi', viPane],
    ['lang-en', enPane],
    ['features-vi', featuresVi],
    ['features-en', featuresEn],
    ['main', outsideTarget],
  ]);
  try {
    globalThis.location = { hash, href: 'https://nexachat.io.vn/' + hash };
    const historyCalls = [];
    globalThis.history = {
      state: null,
      replaceState(state, title, url) { historyCalls.push(url); },
    };
    globalThis.localStorage = {
      getItem: (key) => (stored.has(key) ? stored.get(key) : null),
      setItem: (key, value) => { stored.set(key, String(value)); },
    };
    globalThis.window = {
      addEventListener(type, listener) {
        if (!listeners.has(type)) listeners.set(type, []);
        listeners.get(type).push(listener);
      },
      requestAnimationFrame(callback) { callback(); },
      setTimeout(callback) { callback(); },
      scrollTo(x, y) { scrollCalls.push([x, y]); },
    };
    globalThis.document = {
      documentElement: {
        dataset: { titleVi: 'NexaChat VI', titleEn: 'NexaChat EN' },
        lang: 'vi',
        hasAttribute: () => false,
      },
      getElementById: (id) => elements.get(id) ?? null,
      querySelectorAll: () => [],
      addEventListener(type, listener) { listeners.set('document:' + type, listener); },
    };
    await import(`../../site/lang.js?public-site-ux=${Date.now()}-${Math.random()}`);
    const fire = (type, event) => {
      for (const listener of listeners.get(type) ?? []) listener(event);
    };
    await run({
      fire,
      listeners,
      scrollCalls,
      historyCalls,
      stored,
      featuresVi,
      featuresEn,
      outsideTarget,
      documentElement: globalThis.document.documentElement,
      location: globalThis.location,
    });
  } finally {
    for (const [key, value] of Object.entries(previous)) {
      if (value === undefined) delete globalThis[key];
      else globalThis[key] = value;
    }
  }
}

test('hashchange to a fragment in the newly shown landing pane scrolls to the target', async () => {
  await withLangPage({ hash: '#features-vi' }, async (page) => {
    assert.equal(page.documentElement.dataset.lang, 'vi');
    assert.equal(page.featuresEn.scrolled, 0);

    page.location.hash = '#features-en';
    page.fire('hashchange');

    assert.equal(page.documentElement.dataset.lang, 'en');
    assert.equal(page.featuresEn.scrolled, 1);
    assert.equal(page.featuresVi.scrolled, 0);
    assert.equal(page.scrollCalls.length, 0, 'non-language fragments do not jump to the top');

    // Once the pane is already active, the browser handles native fragment scrolling.
    page.fire('hashchange');
    assert.equal(page.featuresEn.scrolled, 1, 'already visible pane is not scrolled twice');

    // Unrelated anchors outside the panes keep their native behavior.
    page.location.hash = '#main';
    page.fire('hashchange');
    assert.equal(page.outsideTarget.scrolled, 0);
    assert.equal(page.documentElement.dataset.lang, 'vi');
  });
});

test('language changes in another tab update the current public page via storage events', async () => {
  const stored = new Map([['nexachat-lang', 'vi'], ['social.language', 'vi']]);
  await withLangPage({ stored }, async (page) => {
    assert.equal(page.documentElement.dataset.lang, 'vi');
    assert.ok((page.listeners.get('storage') ?? []).length >= 1, 'storage listener registered');

    stored.set('nexachat-lang', 'en');
    stored.set('social.language', 'en');
    page.fire('storage', { key: 'nexachat-lang', newValue: 'en' });
    assert.equal(page.documentElement.dataset.lang, 'en');
    assert.equal(page.documentElement.lang, 'en');
    assert.equal(globalThis.document.title, 'NexaChat EN');

    stored.set('nexachat-lang', 'vi');
    stored.set('social.language', 'vi');
    page.fire('storage', { key: 'social.language', newValue: 'vi' });
    assert.equal(page.documentElement.dataset.lang, 'vi');
    assert.equal(globalThis.document.title, 'NexaChat VI');

    stored.set('nexachat-lang', 'en');
    page.fire('storage', { key: 'unrelated', newValue: 'x' });
    assert.equal(page.documentElement.dataset.lang, 'vi', 'unrelated storage keys are ignored');

    // A section deep link in this tab keeps its pane even when another tab changes the preference.
    page.location.hash = '#features-vi';
    stored.set('social.language', 'en');
    page.fire('storage', { key: 'social.language', newValue: 'en' });
    assert.equal(page.documentElement.dataset.lang, 'vi');
    assert.equal(page.historyCalls.length, 0, 'deep-link fragments are not rewritten');

    // A visible language fragment follows the cross-tab preference and stays reload-consistent.
    page.location.hash = '#lang-vi';
    stored.set('nexachat-lang', 'en');
    page.fire('storage', { key: 'nexachat-lang', newValue: 'en' });
    assert.equal(page.documentElement.dataset.lang, 'en');
    assert.equal(page.historyCalls.at(-1), '#lang-en');
  });
});
