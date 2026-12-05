import { runInNewContext } from 'node:vm';
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import test from 'node:test';

const pageScript = readFileSync(new URL('../offline.js', import.meta.url), 'utf8');

function load(language, retryOnline) {
  const nodes = {
    'offline-heading': { textContent: '' },
    'offline-instruction': { textContent: '' },
    'retry-btn': {
      textContent: '',
      addEventListener(name, callback) {
        assert.equal(name, 'click');
        this.click = callback;
      },
    },
  };
  const document = { documentElement: {}, getElementById: (id) => nodes[id] };
  const window = { location: { href: 'file:///offline.html' }, nexachatDesktop: { retryOnline } };
  runInNewContext(pageScript, { document, navigator: { language }, window });
  return { nodes, document, window };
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
