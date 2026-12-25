/**
 * Behaviour tests for the join invite page (`site/join/join.js`).
 *
 * check.py asserts the token contract through a Python reimplementation, which
 * can silently drift from the shipped script. This suite executes the real
 * join.js inside a minimal DOM stub and asserts the user-visible outcome:
 * valid tokens deep-link into the app, anything else shows the invalid state.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const SCRIPT = readFileSync(new URL('../../site/join/join.js', import.meta.url), 'utf8');
const VALID_TOKEN = 'A'.repeat(43);

function stubEl() {
  return {
    attrs: new Map(),
    listeners: {},
    setAttribute(k, v) { this.attrs.set(k, v); },
    removeAttribute(k) { this.attrs.delete(k); },
    hasAttribute(k) { return this.attrs.has(k); },
    getAttribute(k) { return this.attrs.get(k) ?? null; },
    addEventListener(type, fn) { (this.listeners[type] ??= []).push(fn); },
    focus() { this.focused = true; },
  };
}

function runJoinPage({ pathname, search = '', hash = '', readyState = 'complete' }) {
  const els = {
    'invite-valid': stubEl(),
    'invite-invalid': stubEl(),
    'btn-open-app': stubEl(),
    'join-skip': stubEl(),
    main: stubEl(),
  };
  els['invite-valid'].setAttribute('hidden', '');
  els['invite-invalid'].setAttribute('hidden', '');
  const listeners = [];
  const documentStub = {
    readyState,
    getElementById: (id) => els[id] ?? null,
    addEventListener: (type, fn) => listeners.push([type, fn]),
  };
  const windowStub = { location: { pathname, search, hash } };
  const fn = new Function('document', 'window', SCRIPT);
  fn(documentStub, windowStub);
  for (const [, listener] of listeners) listener();
  return els;
}

test('valid 43-char token reveals the valid state and deep-links the token', () => {
  const els = runJoinPage({ pathname: `/join/${VALID_TOKEN}` });
  assert.equal(els['invite-valid'].hasAttribute('hidden'), false);
  assert.equal(els['invite-invalid'].hasAttribute('hidden'), true);
  assert.equal(els['btn-open-app'].getAttribute('href'), `nexachat://join/${VALID_TOKEN}`);
  assert.equal(els['btn-open-app'].getAttribute('rel'), 'noreferrer');
});

test('the skip link focuses main without adding a fragment to the invite URL', () => {
  const els = runJoinPage({ pathname: '/join/' + VALID_TOKEN });
  let defaultPrevented = false;
  const listeners = els['join-skip'].listeners.click ?? [];
  assert.equal(listeners.length, 1);
  listeners[0]({ preventDefault() { defaultPrevented = true; } });
  assert.equal(defaultPrevented, true);
  assert.equal(els.main.focused, true);
  assert.equal(els['invite-valid'].hasAttribute('hidden'), false);
});

test('invalid token shapes reveal only the invalid state', () => {
  for (const pathname of [
    '/join/',                    // missing token
    '/join/short',               // too short
    `/join/${VALID_TOKEN}x`,     // too long
    `/join/${'!'.repeat(43)}`,   // bad charset
    '/other/abc',                // wrong prefix
  ]) {
    const els = runJoinPage({ pathname });
    assert.equal(els['invite-valid'].hasAttribute('hidden'), true, pathname);
    assert.equal(els['invite-invalid'].hasAttribute('hidden'), false, pathname);
    assert.notEqual(els['btn-open-app'].getAttribute('href'), `nexachat://join/${VALID_TOKEN}`);
  }
});

test('query string or fragment suppresses the token (deep-link hygiene)', () => {
  for (const extra of [{ search: '?x=1' }, { hash: '#frag' }]) {
    const els = runJoinPage({ pathname: `/join/${VALID_TOKEN}`, ...extra });
    assert.equal(els['invite-valid'].hasAttribute('hidden'), true);
    assert.equal(els['invite-invalid'].hasAttribute('hidden'), false);
  }
});

test('loading documents defer init until DOMContentLoaded', () => {
  const els = runJoinPage({ pathname: `/join/${VALID_TOKEN}`, readyState: 'loading' });
  assert.equal(els['invite-valid'].hasAttribute('hidden'), false);
});

test('join/index.html exposes a hash-free language switch wired to data-lang state', () => {
  const html = readFileSync(new URL('../../site/join/index.html', import.meta.url), 'utf8');
  const nav = html.match(/<nav class="language-switch join-language" aria-label="Ngôn ngữ \/ Language">([\s\S]*?)<\/nav>/);
  assert.ok(nav, 'join page needs a language switch');
  assert.equal(nav[1].includes('#lang-'), false, 'join language buttons must not add #lang-* fragments');
  assert.equal(nav[1].includes('<a '), false, 'join language switch uses buttons, not anchors');
  assert.match(nav[1], /<button type="button" data-lang-switch="vi" lang="vi" aria-pressed="true">Tiếng Việt<\/button>/);
  assert.match(nav[1], /<button type="button" data-lang-switch="en" lang="en" aria-pressed="false">English<\/button>/);
  const css = readFileSync(new URL('../../site/style.css', import.meta.url), 'utf8');
  assert.match(css, /html:not\(\[data-lang\]\) \.join-language\s*\{\s*display:\s*none;/);
  assert.match(
    css,
    /html\[data-lang='vi'\] \.join-language \[data-lang-switch='vi'\],\s*html\[data-lang='en'\] \.join-language \[data-lang-switch='en'\]\s*\{[^}]*color:\s*var\(--logo-on-brand\);[^}]*background-color:\s*var\(--btn-bg\);/,
  );
  assert.match(css, /\.join-language button\s*\{[^}]*min-height:\s*2\.75rem;/);
});

test('join/index.html places /social/ navigation inside footer nav, outside #app-fallback', () => {
  const html = readFileSync(new URL('../../site/join/index.html', import.meta.url), 'utf8');
  assert.ok(html.includes('<span lang="vi">Mở ứng dụng</span><span lang="en">Open app</span>'));
  const css = readFileSync(new URL('../../site/style.css', import.meta.url), 'utf8');
  assert.match(css, /html:not\(\[data-lang\]\)\s+body:not\(:has\(#lang-en\)\)\s+\.site-footer\s+a\[lang='en'\]/);
  assert.match(css, /html:not\(\[data-lang\]\)\s+\.skip-link-sep/);
  const fallbackMatch = html.match(/<p\b[^>]*\bid="app-fallback"[^>]*>([\s\S]*?)<\/p>/);
  assert.ok(fallbackMatch, '#app-fallback must exist');
  assert.equal(fallbackMatch[1].includes('/social/'), false, '#app-fallback must not contain /social/ links');

  const footerNavMatch = html.match(/<footer\b[^>]*>[\s\S]*?<nav\b[^>]*>([\s\S]*?)<\/nav>[\s\S]*?<\/footer>/);
  assert.ok(footerNavMatch, '<footer><nav> must exist');
  assert.match(footerNavMatch[1], /<a\b[^>]*href="\/social\/#lang-vi"[^>]*lang="vi"/);
  assert.match(footerNavMatch[1], /<a\b[^>]*href="\/social\/#lang-en"[^>]*lang="en"/);
});
