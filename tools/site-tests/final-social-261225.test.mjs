import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { translate } from '../../site/social/chat/ui/labels.js';

const read = (path) => readFileSync(new URL('../../' + path, import.meta.url), 'utf8');

function ruleBody(css, selector) {
  const start = css.indexOf(`${selector} {`);
  assert.ok(start !== -1, `missing rule ${selector}`);
  const end = css.indexOf('}', start);
  return css.slice(start + selector.length + 2, end);
}

test('offline sync badge uses the same reconnect wording in VI and EN', () => {
  // The STOMP client keeps retrying with backoff while HTTP delta polling covers
  // the gap, so the badge describes reconnecting in both languages.
  assert.equal(translate('vi', 'syncFallback'), 'Đang kết nối lại…');
  assert.equal(translate('en', 'syncFallback'), 'Reconnecting…');
  assert.equal(translate('vi', 'syncConnecting'), 'Đang kết nối…');
  assert.equal(translate('en', 'syncConnecting'), 'Connecting…');
  assert.doesNotMatch(read('site/social/chat/ui/labels.js'), /Đang đồng bộ nền/);

  const chat = read('site/social/social-chat.js');
  assert.match(chat, /syncStatus === 'fallback' \? 'syncFallback'\s*:\s*'syncConnecting'/);
  const badge = read('site/social/index.html').match(/<span[^>]*id="chat-sync-status"[^>]*>/)?.[0] || '';
  assert.match(badge, /role="status"/);
  assert.match(badge, /aria-live="polite"/);
});

test('owner bot list wraps handles and badges instead of clipping at 200% text', () => {
  const css = read('site/social/styles/dialogs.css');
  const handle = ruleBody(css, '.bots-item-handle');
  assert.match(handle, /min-width:\s*0;/);
  assert.match(handle, /overflow-wrap:\s*anywhere;/);

  // Rules scoped to the bots dialog's narrow-phone breakpoint.
  const narrowStart = css.indexOf('@media (max-width: 34rem) {\n  .account-bots-card {');
  assert.notEqual(narrowStart, -1, 'bots narrow breakpoint missing');
  const narrow = css.slice(narrowStart, css.indexOf('@media (pointer: coarse) {', narrowStart));

  const card = ruleBody(narrow, '.bots-item-card');
  assert.match(card, /grid-template-columns:\s*auto minmax\(0, 1fr\);/);
  // The decorative chevron column is dropped so info keeps the width of the card.
  assert.match(ruleBody(narrow, '.bots-item-chevron'), /display:\s*none;/);
  const badge = ruleBody(narrow, '.bots-item-badges .bots-pill');
  assert.match(badge, /max-width:\s*100%;/);
  assert.match(badge, /white-space:\s*normal;/);
  assert.match(badge, /overflow-wrap:\s*anywhere;/);
});

test('bot management tabs grow and wrap at word boundaries on narrow phones', () => {
  const css = read('site/social/styles/dialogs.css');
  // Desktop keeps the three equal columns.
  assert.match(ruleBody(css, '.bots-tabs'), /grid-template-columns:\s*repeat\(3, minmax\(0, 1fr\)\);/);
  const narrowStart = css.indexOf('@media (max-width: 34rem) {\n  .account-bots-card {');
  assert.notEqual(narrowStart, -1, 'bots narrow breakpoint missing');
  const narrow = css.slice(narrowStart, css.indexOf('@media (pointer: coarse) {', narrowStart));

  const tabs = ruleBody(narrow, '.bots-tabs');
  assert.match(tabs, /display:\s*flex;/);
  assert.match(tabs, /flex-wrap:\s*wrap;/);
  // "Nhận lệnh" must not break inside "Nhận" when equal columns get too narrow.
  const tab = ruleBody(narrow, '.bots-tab');
  assert.match(tab, /flex:\s*1 1 5rem;/);
  assert.match(tab, /overflow-wrap:\s*break-word;/);
  assert.doesNotMatch(tab, /overflow-wrap:\s*anywhere;/);
});

test('conversation bot cards keep long handles inside the dialog at 200% text', () => {
  const css = read('site/social/styles/dialogs.css');
  assert.match(ruleBody(css, '.chat-bots-list'), /grid-template-columns:\s*minmax\(0, 1fr\);/);
  const card = ruleBody(css, '.chat-bots-card');
  assert.match(card, /grid-template-columns:\s*minmax\(0, 1fr\);/);
  assert.match(card, /min-width:\s*0;/);
  const title = ruleBody(css, '.chat-bots-card-title strong');
  assert.match(title, /min-width:\s*0;/);
  assert.match(title, /overflow-wrap:\s*anywhere;/);
  assert.match(ruleBody(css, '.chat-bots-card-title'), /min-width:\s*0;/);
});
