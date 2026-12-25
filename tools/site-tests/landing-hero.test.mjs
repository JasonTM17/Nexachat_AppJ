import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const SITE = new URL('../../site/', import.meta.url);
const INDEX_HTML = readFileSync(new URL('index.html', SITE), 'utf8');
const STYLE_CSS = readFileSync(new URL('style.css', SITE), 'utf8');
const EN_HERO = '/assets/social-preview-en-light.webp';
const VI_HERO = '/assets/social-preview-vi-light.webp';

function paneHtml(language) {
  const start = INDEX_HTML.indexOf(`id="lang-${language}"`);
  assert.ok(start >= 0, `missing #lang-${language}`);
  const end = INDEX_HTML.indexOf('<div class="home-lang-pane"', start + 1);
  return INDEX_HTML.slice(start, end > start ? end : undefined);
}

function heroPicture(language) {
  const picture = paneHtml(language).match(/<picture class="hero__social-preview">([\s\S]*?)<\/picture>/);
  assert.ok(picture, `missing hero picture in #lang-${language}`);
  return picture[1];
}

test('landing HTML eagerly ships only the default Vietnamese hero; English hydrates from data-src', () => {
  const vi = heroPicture('vi');
  const en = heroPicture('en');

  assert.match(vi, /<img\b[^>]*\bsrc="\/assets\/social-preview-vi-light\.webp"/);
  assert.doesNotMatch(vi, /\bdata-src=/);
  assert.match(vi, /<source media="\(prefers-color-scheme: dark\)" srcset="\/assets\/social-preview-vi-dark-640\.webp 640w, \/assets\/social-preview-vi-dark-960\.webp 960w, \/assets\/social-preview-vi-dark\.webp 1600w"/);

  assert.match(en, /<img\b[^>]*\bdata-src="\/assets\/social-preview-en-light\.webp"/);
  assert.doesNotMatch(en, /\ssrc=/, 'the inactive English hero must not have an eager src');
  assert.match(en, /<source media="\(prefers-color-scheme: dark\)" data-srcset="\/assets\/social-preview-en-dark-640\.webp 640w, \/assets\/social-preview-en-dark-960\.webp 960w, \/assets\/social-preview-en-dark\.webp 1600w"/);
  assert.doesNotMatch(en, /\ssrcset=/, 'the inactive English dark source must not have an eager srcset');

  for (const [tag, label] of [[vi, 'vi'], [en, 'en']]) {
    for (const fragment of ['width="1600"', 'height="1080"', 'fetchpriority="high"', 'decoding="sync"']) {
      assert.ok(tag.includes(fragment), `${label} hero must keep ${fragment}`);
    }
    const alt = tag.match(/<img\b[^>]*\balt="([^"]+)"/)?.[1] || '';
    assert.ok(alt.trim().length > 20, `${label} hero must keep descriptive alt text`);
  }

  assert.equal((INDEX_HTML.match(/\ssrc="\/assets\/social-preview-(en|vi)-light\.webp"/g) || []).length, 1);
  assert.equal((INDEX_HTML.match(/\sdata-src="\/assets\/social-preview-(en|vi)-light\.webp"/g) || []).length, 1);
  assert.equal((INDEX_HTML.match(/\ssrcset="\/assets\/social-preview-(en|vi)-dark-640\.webp 640w, \/assets\/social-preview-(en|vi)-dark-960\.webp 960w, \/assets\/social-preview-(en|vi)-dark\.webp 1600w"/g) || []).length, 1);
  assert.equal((INDEX_HTML.match(/\sdata-srcset="\/assets\/social-preview-(en|vi)-dark-640\.webp 640w, \/assets\/social-preview-(en|vi)-dark-960\.webp 960w, \/assets\/social-preview-(en|vi)-dark\.webp 1600w"/g) || []).length, 1);

  // Without JavaScript or when lang.js fails to load, html stays Vietnamese and
  // the default visible pane already carries a static hero image src.
  assert.match(INDEX_HTML, /<html lang="vi"[^>]*data-landing/);
  assert.match(STYLE_CSS, /#lang-en\s*\{\s*display:\s*none;\s*\}/);
  assert.match(
    STYLE_CSS,
    /html:not\(\[data-lang\]\) body:has\(#lang-en:target\) #lang-vi,\s*html:not\(\[data-lang\]\) body:has\(#lang-en :target\) #lang-vi,\s*html\[data-lang='en'\] #lang-vi\s*\{\s*display:\s*none;\s*\}/,
  );
});

function fakeHeroImage(initial) {
  const attrs = new Map(Object.entries(initial));
  return {
    getAttribute: (name) => (attrs.has(name) ? attrs.get(name) : null),
    setAttribute: (name, value) => { attrs.set(name, String(value)); },
    removeAttribute: (name) => { attrs.delete(name); },
    hasAttribute: (name) => attrs.has(name),
  };
}

function fakePane(images, sources = []) {
  return {
    contains: () => false,
    querySelectorAll: (selector) => {
      if (selector === 'img[data-src]') return images.filter((image) => image.hasAttribute('data-src'));
      if (selector === '.hero__social-preview source') return sources;
      return [];
    },
    focus: () => {},
    scrollIntoView: () => {},
  };
}

function fakeHeroSource(initial) {
  const attrs = new Map(Object.entries(initial));
  return {
    media: attrs.get('media') || 'not all',
    getAttribute: (name) => (attrs.has(name) ? attrs.get(name) : null),
    setAttribute: (name, value) => { attrs.set(name, String(value)); },
    removeAttribute: (name) => { attrs.delete(name); },
    hasAttribute: (name) => attrs.has(name),
  };
}

function fakeThemeToggle() {
  const attrs = new Map();
  return {
    title: '',
    setAttribute(name, value) { attrs.set(name, String(value)); },
    getAttribute(name) { return attrs.has(name) ? attrs.get(name) : null; },
  };
}

async function openLanding({ stored = [], hash = '', theme = 'light' } = {}) {
  const viImage = fakeHeroImage({ src: VI_HERO });
  const viSource = fakeHeroSource({ media: 'not all', srcset: '/assets/social-preview-vi-dark.webp' });
  const enImage = fakeHeroImage({ 'data-src': EN_HERO });
  const enSource = fakeHeroSource({ media: 'not all', 'data-srcset': '/assets/social-preview-en-dark.webp' });
  const toggle = fakeThemeToggle();
  const panes = new Map([
    ['lang-vi', fakePane([viImage], [viSource])],
    ['lang-en', fakePane([enImage], [enSource])],
    ['home-theme', toggle],
  ]);
  const listeners = new Map();
  const storage = new Map(stored);
  const previous = {
    document: globalThis.document,
    window: globalThis.window,
    location: globalThis.location,
    history: globalThis.history,
    localStorage: globalThis.localStorage,
  };
  globalThis.location = { hash, href: 'https://nexachat.io.vn/' };
  globalThis.history = { state: null, replaceState: () => {} };
  globalThis.localStorage = {
    getItem: (key) => (storage.has(key) ? storage.get(key) : null),
    setItem: (key, value) => { storage.set(key, value); },
  };
  globalThis.window = {
    addEventListener: (type, handler) => listeners.set(type, handler),
    requestAnimationFrame: () => {},
    setTimeout: () => {},
    scrollTo: () => {},
  };
  globalThis.document = {
    documentElement: {
      dataset: { theme },
      lang: 'vi',
      hasAttribute: (name) => name === 'data-landing',
    },
    getElementById: (id) => panes.get(id) || null,
    querySelectorAll: () => [],
    addEventListener: (type, handler) => listeners.set(`document:${type}`, handler),
  };
  await import(`../../site/lang.js?landing-hero=${Date.now()}-${Math.random()}`);
  return {
    viImage,
    viSource,
    enImage,
    enSource,
    toggle,
    storage,
    listeners,
    dataset: globalThis.document.documentElement.dataset,
    restore() {
      for (const [key, value] of Object.entries(previous)) {
        if (value === undefined) delete globalThis[key];
        else globalThis[key] = value;
      }
    },
  };
}

test('lang.js leaves the English hero unloaded for default Vietnamese visitors and hydrates it for stored English', async () => {
  const vi = await openLanding();
  try {
    assert.equal(vi.dataset.lang, 'vi');
    assert.equal(vi.viImage.getAttribute('src'), VI_HERO);
    assert.equal(vi.enImage.hasAttribute('src'), false, 'inactive English hero must not hydrate');
    assert.equal(vi.enImage.getAttribute('data-src'), EN_HERO);
    assert.equal(vi.enSource.hasAttribute('srcset'), false, 'inactive English dark source must not hydrate');
    assert.equal(vi.enSource.getAttribute('data-srcset'), '/assets/social-preview-en-dark.webp');
  } finally {
    vi.restore();
  }

  for (const [stored, theme] of [
    [[['nexachat-lang', 'en']], 'light'],
    [[['social.language', 'en']], 'light'],
    [[['nexachat-lang', 'en']], 'dark'],
  ]) {
    const en = await openLanding({ stored, theme });
    try {
      assert.equal(en.dataset.lang, 'en', JSON.stringify(stored));
      assert.equal(en.enImage.getAttribute('src'), EN_HERO);
      assert.equal(en.enImage.hasAttribute('data-src'), false, 'hydrated hero must not keep data-src');
      assert.equal(en.enSource.getAttribute('srcset'), '/assets/social-preview-en-dark.webp');
      assert.equal(en.enSource.hasAttribute('data-srcset'), false);
      assert.equal(en.enSource.media, theme === 'dark' ? 'all' : 'not all');
      assert.equal(en.viImage.getAttribute('src'), VI_HERO);
      assert.equal(en.viSource.media, 'not all', 'the inactive pane source must be left alone');
    } finally {
      en.restore();
    }
  }
});

test('switching the landing language hydrates the newly active hero once', async () => {
  const page = await openLanding();
  try {
    assert.equal(page.enImage.hasAttribute('src'), false);
    globalThis.location.hash = '#lang-en';
    page.listeners.get('hashchange')?.();
    assert.equal(page.dataset.lang, 'en');
    assert.equal(page.enImage.getAttribute('src'), EN_HERO);
    assert.equal(page.enImage.hasAttribute('data-src'), false);
    assert.equal(page.enSource.getAttribute('srcset'), '/assets/social-preview-en-dark.webp');
    assert.equal(page.enSource.hasAttribute('data-srcset'), false);
    assert.equal(page.storage.get('nexachat-lang'), 'en');

    // Returning to Vietnamese or switching again must not disturb either src.
    globalThis.location.hash = '#lang-vi';
    page.listeners.get('hashchange')?.();
    assert.equal(page.dataset.lang, 'vi');
    assert.equal(page.viImage.getAttribute('src'), VI_HERO);
    assert.equal(page.enImage.getAttribute('src'), EN_HERO);
  } finally {
    page.restore();
  }
});

test('landing theme toggle announces the next action and pressed state in the active language', async () => {
  const vi = await openLanding({ theme: 'light' });
  try {
    assert.equal(vi.toggle.getAttribute('aria-label'), 'Chuyển sang giao diện tối');
    assert.equal(vi.toggle.title, 'Chuyển sang giao diện tối');
    assert.equal(vi.toggle.getAttribute('aria-pressed'), 'false');

    globalThis.location.hash = '#lang-en';
    vi.listeners.get('hashchange')?.();
    assert.equal(vi.toggle.getAttribute('aria-label'), 'Switch to dark theme');
    assert.equal(vi.toggle.title, 'Switch to dark theme');
    assert.equal(vi.toggle.getAttribute('aria-pressed'), 'false');
  } finally {
    vi.restore();
  }

  const dark = await openLanding({ theme: 'dark', stored: [['nexachat-lang', 'en']] });
  try {
    assert.equal(dark.dataset.lang, 'en');
    assert.equal(dark.toggle.getAttribute('aria-label'), 'Switch to light theme');
    assert.equal(dark.toggle.title, 'Switch to light theme');
    assert.equal(dark.toggle.getAttribute('aria-pressed'), 'true');

    globalThis.location.hash = '#lang-vi';
    dark.listeners.get('hashchange')?.();
    assert.equal(dark.toggle.getAttribute('aria-label'), 'Chuyển sang giao diện sáng');
    assert.equal(dark.toggle.getAttribute('aria-pressed'), 'true');
  } finally {
    dark.restore();
  }
});

test('landing theme toggle ships a static accessible name before scripts run', () => {
  const tag = INDEX_HTML.match(/<button[^>]*\bid="home-theme"[^>]*>/)?.[0] ?? '';
  assert.match(tag, /\baria-label="Chuyển sang giao diện tối"/);
  assert.match(tag, /\btitle="Chuyển sang giao diện tối"/);
  assert.match(tag, /\baria-pressed="false"/);
});
