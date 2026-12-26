import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { languageFromHash, preferredLanguage, themeToggleLabel } from '../../site/lang.js';

test('languageFromHash accepts only supported pane anchors', () => {
  assert.equal(languageFromHash('#lang-vi'), 'vi');
  assert.equal(languageFromHash('#lang-en'), 'en');
  assert.equal(languageFromHash('#main'), null);
  assert.equal(languageFromHash('#lang-fr'), null);
  assert.equal(languageFromHash(''), null);
});

test('preferredLanguage requires both a stored choice and a matching pane, mapping app-only locales to en', () => {
  assert.equal(preferredLanguage('en', () => true), 'en');
  assert.equal(preferredLanguage('vi', () => true), 'vi');
  assert.equal(preferredLanguage('ja', (lang) => lang === 'en'), 'en');
  assert.equal(preferredLanguage('ko', (lang) => lang === 'en'), 'en');
  assert.equal(preferredLanguage('zh-CN', (lang) => lang === 'en'), 'en');
  assert.equal(preferredLanguage('es', (lang) => lang === 'en'), 'en');
  assert.equal(preferredLanguage('fr', () => true), null);
  assert.equal(preferredLanguage('en', () => false), null);
  assert.equal(preferredLanguage(null, () => true), null);
});

test('theme toggle label names the next action in both languages', () => {
  assert.equal(themeToggleLabel('vi', false), 'Chuyển sang giao diện tối');
  assert.equal(themeToggleLabel('vi', true), 'Chuyển sang giao diện sáng');
  assert.equal(themeToggleLabel('en', false), 'Switch to dark theme');
  assert.equal(themeToggleLabel('en', true), 'Switch to light theme');
});

test('data-lang-switch buttons switch the join page language without touching the invite URL', async () => {
  const prevDoc = globalThis.document;
  const prevWin = globalThis.window;
  const prevLoc = globalThis.location;
  const prevHist = globalThis.history;
  const prevStore = globalThis.localStorage;
  const listeners = new Map();
  const stored = new Map();
  const makeButton = (lang) => {
    const attrs = { 'data-lang-switch': lang, 'aria-pressed': String(lang === 'vi') };
    const button = {
      attrs,
      getAttribute: (name) => (name in attrs ? attrs[name] : null),
      setAttribute: (name, value) => { attrs[name] = String(value); },
      closest: (selector) => (selector === '[data-lang-switch]' ? button : null),
    };
    return button;
  };
  const viButton = makeButton('vi');
  const enButton = makeButton('en');
  const historyCalls = [];
  const inviteUrl = 'https://nexachat.io.vn/join/' + 'A'.repeat(43);
  try {
    globalThis.location = { hash: '', search: '', pathname: '/join/' + 'A'.repeat(43), href: inviteUrl };
    globalThis.history = { state: null, replaceState: (...args) => historyCalls.push(args) };
    globalThis.localStorage = {
      getItem: (key) => (stored.has(key) ? stored.get(key) : null),
      setItem: (key, value) => stored.set(key, String(value)),
    };
    globalThis.window = {
      addEventListener: (type, fn) => listeners.set(type, fn),
      requestAnimationFrame: () => {},
      setTimeout: () => {},
    };
    globalThis.document = {
      documentElement: { dataset: { titleVi: 'Lời mời', titleEn: 'Group Invite' }, lang: 'vi' },
      getElementById: () => null,
      querySelectorAll: (selector) => (selector === '[data-lang-switch]' ? [viButton, enButton] : []),
      addEventListener: (type, fn) => listeners.set('document:' + type, fn),
    };
    await import(`../../site/lang.js?join-switch=${Date.now()}-${Math.random()}`);
    assert.equal(globalThis.document.documentElement.dataset.lang, 'vi');
    assert.equal(viButton.getAttribute('aria-pressed'), 'true');
    assert.equal(enButton.getAttribute('aria-pressed'), 'false');

    listeners.get('document:click')({ target: enButton });
    assert.equal(globalThis.document.documentElement.dataset.lang, 'en');
    assert.equal(globalThis.document.documentElement.lang, 'en');
    assert.equal(globalThis.document.title, 'Group Invite');
    assert.equal(enButton.getAttribute('aria-pressed'), 'true');
    assert.equal(viButton.getAttribute('aria-pressed'), 'false');
    assert.equal(stored.get('nexachat-lang'), 'en');
    assert.equal(stored.get('social.language'), 'en');
    assert.equal(globalThis.location.hash, '');
    assert.equal(globalThis.location.search, '');
    assert.equal(historyCalls.length, 0, 'the invite URL must stay free of fragments and query strings');

    listeners.get('document:click')({ target: viButton });
    assert.equal(globalThis.document.documentElement.dataset.lang, 'vi');
    assert.equal(globalThis.document.title, 'Lời mời');
    assert.equal(stored.get('nexachat-lang'), 'vi');
    assert.equal(historyCalls.length, 0);
  } finally {
    globalThis.document = prevDoc;
    globalThis.window = prevWin;
    globalThis.location = prevLoc;
    globalThis.history = prevHist;
    globalThis.localStorage = prevStore;
  }
});

for (const path of ['index.html', 'download.html', 'privacy.html', 'terms.html', 'delete-account.html', '404.html', 'join/index.html']) {
  test(path + ' loads the shared language preference script', () => {
    const html = readFileSync(new URL('../../site/' + path, import.meta.url), 'utf8');
    assert.match(html, /<script type="module" src="\/lang\.js"><\/script>/);
  });
}

test('lang.js preserves non-language deep-link anchors and social-app.js syncs nexachat-lang', () => {
  const langJs = readFileSync(new URL('../../site/lang.js', import.meta.url), 'utf8');
  assert.match(langJs, /if\s*\(!location\.hash\s*&&\s*pane\)/);
  assert.match(langJs, /titleEn/);
  assert.match(langJs, /titleVi/);
  assert.match(langJs, /href\.startsWith\('#lang-'\)/);
  const socialAppJs = readFileSync(new URL('../../site/social/social-app.js', import.meta.url), 'utf8');
  assert.match(socialAppJs, /setItem\(SITE_LANGUAGE_KEY,\s*lang === 'vi' \? 'vi' : 'en'\)/);
  assert.match(langJs, /skip-link/);
});

test('skip-link targeting #lang-en does not suppress default jump and moves focus/scroll cleanly', async () => {
  const prevDoc = globalThis.document;
  const prevWin = globalThis.window;
  const prevLoc = globalThis.location;
  const prevHist = globalThis.history;
  const listeners = new Map();
  let focused = false;
  let scrolled = false;
  const enPane = {
    contains: () => false,
    focus: () => { focused = true; },
    scrollIntoView: () => { scrolled = true; },
  };
  const skipLink = {
    classList: { contains: (c) => c === 'skip-link' },
    getAttribute: (n) => (n === 'href' ? '#lang-en' : null),
    closest: (sel) => (sel.includes('#lang-en') ? skipLink : null),
  };
  try {
    globalThis.location = { hash: '' };
    globalThis.history = { replaceState: () => {} };
    globalThis.window = {
      addEventListener: () => {},
      requestAnimationFrame: () => {},
      setTimeout: () => {},
    };
    globalThis.document = {
      documentElement: { dataset: {}, lang: 'vi' },
      getElementById: (id) => (id === 'lang-en' ? enPane : null),
      addEventListener: (type, fn) => listeners.set(type, fn),
    };
    await import(`../../site/lang.js?t=${Date.now()}`);
    const click = listeners.get('click');
    let prevented = false;
    click({ target: skipLink, preventDefault: () => { prevented = true; } });
    assert.equal(prevented, false);
    assert.equal(focused, true);
    assert.equal(scrolled, true);
  } finally {
    globalThis.document = prevDoc;
    globalThis.window = prevWin;
    globalThis.location = prevLoc;
    globalThis.history = prevHist;
  }
});

test('UX-11: 404.html scopes bilingual skip-link and error-card copy via data-lang', () => {
  const html404 = readFileSync(new URL('../../site/404.html', import.meta.url), 'utf8');
  const css = readFileSync(new URL('../../site/style.css', import.meta.url), 'utf8');
  assert.match(html404, /class="card error-card"/);
  assert.match(html404, /class="skip-link-sep"/);
  assert.match(css, /html\[data-lang='vi'\]\s+\.error-card p\.lead\[lang='en'\]/);
  assert.match(css, /html\[data-lang='en'\]\s+\.error-card p\.lead\[lang='vi'\]/);
  assert.match(css, /html\[data-lang='vi'\]\s+\.skip-link \[lang='en'\]/);
  assert.match(css, /html\[data-lang='en'\]\s+\.skip-link \[lang='vi'\]/);
});

test('W-L5: a deep link into a Vietnamese pane activates vi even when the stored language is en', async () => {
  const prevDoc = globalThis.document;
  const prevWin = globalThis.window;
  const prevLoc = globalThis.location;
  const prevHist = globalThis.history;
  const prevStore = globalThis.localStorage;
  const viTarget = { id: 'tin-tuc' };
  const viTarget2 = { id: 'gioi-thieu' };
  const viPane = { contains: (n) => n === viTarget || n === viTarget2 };
  const enPane = { contains: () => false };
  const listeners = new Map();
  const stored = new Map([['nexachat-lang', 'en']]);
  try {
    globalThis.location = { hash: '#tin-tuc' };
    globalThis.history = { replaceState: () => {} };
    globalThis.localStorage = {
      getItem: (k) => (stored.has(k) ? stored.get(k) : null),
      setItem: (k, v) => stored.set(k, v),
    };
    globalThis.window = {
      addEventListener: (t, fn) => listeners.set(t, fn),
      requestAnimationFrame: () => {},
      setTimeout: () => {},
    };
    globalThis.document = {
      documentElement: { dataset: {}, lang: 'en' },
      getElementById: (id) => (id === 'lang-vi' ? viPane : id === 'lang-en' ? enPane : id === 'tin-tuc' ? viTarget : id === 'gioi-thieu' ? viTarget2 : null),
      addEventListener: (t, fn) => listeners.set(t, fn),
    };
    await import(`../../site/lang.js?w-l5=${Date.now()}-${Math.random()}`);
    assert.equal(globalThis.document.documentElement.dataset.lang, 'vi', 'vi-pane anchor must win over the stored en preference');

    globalThis.location.hash = '#gioi-thieu';
    listeners.get('hashchange')?.();
    assert.equal(globalThis.document.documentElement.dataset.lang, 'vi', 'hashchange to another vi anchor keeps vi active');
  } finally {
    globalThis.document = prevDoc;
    globalThis.window = prevWin;
    globalThis.location = prevLoc;
    globalThis.history = prevHist;
    globalThis.localStorage = prevStore;
  }
});

test('SITE-1: first visit to a non-default-language section anchor reveals its pane and scrolls to the target', async () => {
  const prev = {
    document: globalThis.document,
    window: globalThis.window,
    location: globalThis.location,
    history: globalThis.history,
    localStorage: globalThis.localStorage,
  };
  const scrollCalls = [];
  const load = async ({ hash, stored = {} }) => {
    const listeners = new Map();
    const store = new Map(Object.entries(stored));
    const targets = {
      'features-en': { id: 'features-en', scrollIntoView: () => scrollCalls.push('features-en') },
      'features-vi': { id: 'features-vi', scrollIntoView: () => scrollCalls.push('features-vi') },
      'custom-en': { id: 'custom-en', scrollIntoView: () => scrollCalls.push('custom-en') },
    };
    const panes = {
      'lang-en': { contains: (node) => node === targets['features-en'] || node === targets['custom-en'] },
      'lang-vi': { contains: (node) => node === targets['features-vi'] },
    };
    globalThis.location = { hash, href: 'https://nexachat.io.vn/' + hash };
    globalThis.history = { replaceState: () => {} };
    globalThis.localStorage = {
      getItem: (key) => (store.has(key) ? store.get(key) : null),
      setItem: (key, value) => store.set(key, String(value)),
    };
    globalThis.window = {
      addEventListener: (type, fn) => listeners.set(type, fn),
      requestAnimationFrame: (fn) => fn(),
      setTimeout: (fn) => fn(),
      scrollTo: () => scrollCalls.push('top'),
    };
    globalThis.document = {
      documentElement: {
        dataset: { titleVi: 'NexaChat', titleEn: 'NexaChat' },
        lang: 'vi',
        hasAttribute: (name) => name === 'data-landing',
      },
      getElementById: (id) => panes[id] || targets[id] || null,
      querySelectorAll: () => [],
      addEventListener: (type, fn) => listeners.set('document:' + type, fn),
    };
    await import(`../../site/lang.js?site1=${Date.now()}-${Math.random()}`);
    return { listeners, store, targets };
  };
  try {
    const first = await load({ hash: '#features-en' });
    assert.equal(globalThis.document.documentElement.dataset.lang, 'en',
      'the section target pane wins over the default Vietnamese language');
    assert.deepEqual(scrollCalls, ['features-en'],
      'the revealed section scrolls into view on a first visit without a stored preference');
    assert.equal(first.store.has('nexachat-lang'), false, 'a section anchor does not persist a language');

    // A stored preference that disagrees with the target pane still scrolls the target.
    scrollCalls.length = 0;
    await load({ hash: '#features-en', stored: { 'nexachat-lang': 'vi' } });
    assert.equal(globalThis.document.documentElement.dataset.lang, 'en');
    assert.deepEqual(scrollCalls, ['features-en']);

    // A non-suffixed anchor inside the hidden pane resolves by containment and scrolls.
    scrollCalls.length = 0;
    await load({ hash: '#custom-en' });
    assert.equal(globalThis.document.documentElement.dataset.lang, 'en');
    assert.deepEqual(scrollCalls, ['custom-en']);

    // The existing hashchange path still scrolls when the active pane changes.
    scrollCalls.length = 0;
    const third = await load({ hash: '#features-en' });
    scrollCalls.length = 0;
    globalThis.location.hash = '#features-vi';
    third.listeners.get('hashchange')?.();
    assert.equal(globalThis.document.documentElement.dataset.lang, 'vi');
    assert.deepEqual(scrollCalls, ['features-vi']);

    // Language hashes keep scrolling to the top and never jump to a section target.
    scrollCalls.length = 0;
    await load({ hash: '#lang-en' });
    assert.ok(scrollCalls.length >= 1 && scrollCalls.every((call) => call === 'top'),
      '#lang-en still resets scroll to top');
  } finally {
    globalThis.document = prev.document;
    globalThis.window = prev.window;
    globalThis.location = prev.location;
    globalThis.history = prev.history;
    globalThis.localStorage = prev.localStorage;
  }
});

test('hashchange resets scroll to top only for #lang-vi/#lang-en and not deep-link anchors', async () => {
  const prevDoc = globalThis.document;
  const prevWin = globalThis.window;
  const prevLoc = globalThis.location;
  const prevHist = globalThis.history;
  const prevStore = globalThis.localStorage;
  const listeners = new Map();
  const scrollCalls = [];
  const viTarget = { id: 'tin-tuc' };
  const viPane = { contains: (n) => n === viTarget };
  const enPane = { contains: () => false };
  const stored = new Map();
  try {
    globalThis.location = { hash: '#lang-vi' };
    globalThis.history = { replaceState: () => {} };
    globalThis.localStorage = {
      getItem: (k) => (stored.has(k) ? stored.get(k) : null),
      setItem: (k, v) => stored.set(k, v),
    };
    globalThis.window = {
      addEventListener: (t, fn) => listeners.set(t, fn),
      requestAnimationFrame: (fn) => fn(),
      setTimeout: (fn) => fn(),
      scrollTo: (x, y) => scrollCalls.push([x, y]),
    };
    globalThis.document = {
      documentElement: { dataset: {}, lang: 'vi' },
      getElementById: (id) => (id === 'lang-vi' ? viPane : id === 'lang-en' ? enPane : id === 'tin-tuc' ? viTarget : null),
      addEventListener: (t, fn) => listeners.set(t, fn),
    };
    await import(`../../site/lang.js?hash-scroll=${Date.now()}-${Math.random()}`);
    scrollCalls.length = 0;

    globalThis.location.hash = '#tin-tuc';
    listeners.get('hashchange')?.();
    assert.equal(scrollCalls.length, 0, 'non-language deep link must not reset scroll');

    globalThis.location.hash = '#lang-en';
    listeners.get('hashchange')?.();
    assert.equal(globalThis.document.documentElement.dataset.lang, 'en');
    assert.ok(scrollCalls.length >= 1 && scrollCalls.every(([x, y]) => x === 0 && y === 0), 'language hashchange must scroll to top');
  } finally {
    globalThis.document = prevDoc;
    globalThis.window = prevWin;
    globalThis.location = prevLoc;
    globalThis.history = prevHist;
    globalThis.localStorage = prevStore;
  }
});
