import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { languageFromHash, preferredLanguage } from '../../site/lang.js';

test('languageFromHash accepts only supported pane anchors', () => {
  assert.equal(languageFromHash('#lang-vi'), 'vi');
  assert.equal(languageFromHash('#lang-en'), 'en');
  assert.equal(languageFromHash('#main'), null);
  assert.equal(languageFromHash('#lang-fr'), null);
  assert.equal(languageFromHash(''), null);
});

test('preferredLanguage requires both a stored choice and a matching pane', () => {
  assert.equal(preferredLanguage('en', () => true), 'en');
  assert.equal(preferredLanguage('vi', () => true), 'vi');
  assert.equal(preferredLanguage('fr', () => true), null);
  assert.equal(preferredLanguage('en', () => false), null);
  assert.equal(preferredLanguage(null, () => true), null);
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
  assert.match(socialAppJs, /setItem\(SITE_LANGUAGE_KEY,\s*lang\)/);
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
