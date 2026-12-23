import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const read = (path) => readFileSync(new URL('../../' + path, import.meta.url), 'utf8');

function tagFor(html, id) {
  return html.match(new RegExp(`<[^>]*\\bid="${id}"[^>]*>`))?.[0] || '';
}

test('password rules and format hints are programmatically associated with auth fields', () => {
  const html = read('site/social/index.html');
  const expected = {
    'reg-email-password': 'reg-email-password-rule',
    'reg-email-confirm': 'reg-email-password-rule',
    'reg-phone-number': 'reg-phone-number-hint',
    'reg-phone-password': 'reg-phone-password-rule',
    'reg-phone-confirm': 'reg-phone-password-rule',
    'reset-password': 'reset-password-rule',
    'reset-confirm': 'reset-password-rule',
  };
  for (const [inputId, hintId] of Object.entries(expected)) {
    const input = tagFor(html, inputId);
    assert.match(input, new RegExp(`\\baria-describedby="${hintId}"`), `${inputId} must reference ${hintId}`);
    const hint = tagFor(html, hintId);
    assert.match(hint, /\bdata-auth-i18n="passwordRule"|\bdata-auth-i18n="phoneHint"/, `${hintId} must be a localized hint`);
  }
  const emailTarget = tagFor(html, 'reg-email-target');
  assert.match(emailTarget, /\brole="status"/);
  assert.match(emailTarget, /\baria-live="polite"/, 'the OTP recipient banner must announce changes');
  assert.match(tagFor(html, 'reg-email-code'), /\baria-describedby="reg-email-target"/);
});
