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
});
