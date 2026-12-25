/**
 * Behaviour tests for the static site's lost-device account deletion form
 * (`site/delete-account.js`).
 *
 * The suite runs on Node's built-in test runner with the in-repo DOM shim, so
 * it needs no npm packages, network, browser or running server. It covers the
 * contract the W4 review found untested: validation, the OTP step flow,
 * error/rate-limit messages, focus/busy handling, phone-change reset and the
 * guarantee that the phone number and one-time code never travel in a URL.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import {
  createHarness,
  flush,
  fixtureIds,
  keydown,
  type,
} from './deletion-page.mjs';

const SITE_DIR = new URL('../../site/', import.meta.url);
const HTML = readFileSync(new URL('delete-account.html', SITE_DIR), 'utf8');
const SCRIPT = readFileSync(new URL('delete-account.js', SITE_DIR), 'utf8');

const BASE = 'https://api.nexachat.io.vn';
const PHONE = '0912345678';
const CODE = '123456';

function htmlIds() {
  return new Set([...HTML.matchAll(/\bid="([^"]+)"/g)].map((match) => match[1]));
}

function checkConfirm(page) {
  page.els.confirm.checked = true;
  page.els.confirm.dispatchEvent({ type: 'change' });
}

async function requestCode(page) {
  type(page.els.phone, PHONE);
  page.els.sendButton.click();
  await flush();
}

async function confirmDeletion(page) {
  type(page.els.code, CODE);
  checkConfirm(page);
  page.els.deleteButton.click();
  await flush();
}

function assertFocused(page, element) {
  // Compare ids, not DOM objects: a failed strictEquality diff over cyclic DOM
  // nodes can hang Node's assertion reporter instead of printing a failure.
  const active = page.document.activeElement;
  assert.equal(active ? active.id : null, element.id, `expected focus on #${element.id}`);
}

test('default page keeps web deletion disabled and wires no requests', async () => {
  const page = createHarness({ apiBase: '' });

  assert.equal(page.els.unavailable.hidden, false);
  assert.equal(page.els.formWrap.hidden, true);

  page.els.sendButton.click();
  await flush();
  assert.equal(page.calls.length, 0);
});

test('rejects API bases that are not http(s) origins', async () => {
  for (const value of ['ftp://api.example.com', 'api.example.com', 'javascript:alert(1)', '   ']) {
    const page = createHarness({ apiBase: value });
    assert.equal(page.els.unavailable.hidden, false, `expected unavailable for ${value}`);
    assert.equal(page.els.formWrap.hidden, true, `expected hidden form for ${value}`);
  }
});

test('accepts a configured HTTPS API base and trims whitespace and trailing slashes', async () => {
  const page = createHarness({ apiBase: `  ${BASE}/  ` });

  assert.equal(page.els.unavailable.hidden, true);
  assert.equal(page.els.formWrap.hidden, false);

  await requestCode(page);
  assert.equal(page.calls.length, 1);
  assert.equal(page.calls[0].url, `${BASE}/api/v1/account-deletion/request`);
});

test('drops query strings and fragments from the configured API base', async () => {
  const page = createHarness({ apiBase: 'https://api.example.com/?token=s3cr3t#fragment' });

  await requestCode(page);
  assert.equal(page.calls.length, 1);
  assert.equal(page.calls[0].url, 'https://api.example.com/api/v1/account-deletion/request');
  assert.equal(page.calls[0].url.includes('s3cr3t'), false);
  assert.equal(page.calls[0].url.includes('?'), false);
  assert.equal(page.calls[0].url.includes('#'), false);
});

test('validation: an empty or whitespace-only phone shows its error, focuses it, and sends nothing', async () => {
  const page = createHarness({ apiBase: BASE });

  type(page.els.phone, '   ');
  page.els.sendButton.click();
  await flush();

  assert.equal(page.calls.length, 0);
  assert.equal(page.els.phone.getAttribute('aria-invalid'), 'true');
  assert.equal(page.els.phoneError.hidden, false);
  assert.equal(page.els.sendError.hidden, true);
  assertFocused(page, page.els.phone);

  type(page.els.phone, PHONE);
  assert.equal(page.els.phone.getAttribute('aria-invalid'), null);
  assert.equal(page.els.phoneError.hidden, true);
});

test('request step posts JSON, reveals the OTP fields, and focuses the code field after the busy period', async () => {
  const page = createHarness({ apiBase: BASE });

  type(page.els.phone, PHONE);
  page.els.sendButton.click();
  assert.equal(page.els.sendButton.disabled, true);

  await flush();

  assert.equal(page.calls.length, 1);
  const { signal, ...requestOptions } = page.calls[0].init;
  assert.ok(signal instanceof AbortSignal);
  assert.equal(signal.aborted, false);
  assert.deepEqual(requestOptions, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ phone: PHONE }),
    credentials: 'omit',
    referrerPolicy: 'no-referrer',
    mode: 'cors',
  });
  assert.equal(page.els.sendButton.disabled, false);
  assert.equal(page.els.feedback.hidden, false);
  assert.equal(page.els.postSend.hidden, false);
  assert.equal(page.els.deleteButton.disabled, true);
  assertFocused(page, page.els.code);
});

test('OTP code input keeps digits only and the delete button needs code plus checkbox', async () => {
  const page = createHarness({ apiBase: BASE });
  await requestCode(page);

  type(page.els.code, '12a34b56789');
  assert.equal(page.els.code.value, '123456');
  assert.equal(page.els.deleteButton.disabled, true);

  checkConfirm(page);
  assert.equal(page.els.deleteButton.disabled, false);

  type(page.els.code, '12345');
  assert.equal(page.els.deleteButton.disabled, true);

  type(page.els.code, CODE);
  assert.equal(page.els.deleteButton.disabled, false);

  page.els.confirm.checked = false;
  page.els.confirm.dispatchEvent({ type: 'change' });
  assert.equal(page.els.deleteButton.disabled, true);
});

test('pasting a formatted OTP keeps all six digits instead of truncating at maxlength', async () => {
  const page = createHarness({ apiBase: BASE });
  await requestCode(page);
  const paste = (pasted, selection = null) => {
    // The shim has no live selection, so place the caret at the end unless a
    // test asks for a specific range (real inputs move it when value changes).
    const caret = selection ?? [page.els.code.value.length, page.els.code.value.length];
    page.els.code.selectionStart = caret[0];
    page.els.code.selectionEnd = caret[1];
    return page.els.code.dispatchEvent({
      type: 'paste',
      clipboardData: { getData: (kind) => (kind === 'text' ? pasted : '') },
    });
  };

  // Emails and password managers often show codes as "123 456", "123-456" or
  // with surrounding whitespace; every format must fill the field with 6 digits.
  for (const pasted of ['123 456', '123-456', ' 123456 ', '123.456', '123\u00a0456']) {
    type(page.els.code, '');
    checkConfirm(page);
    const dispatched = paste(pasted);
    assert.equal(dispatched, false, `paste of ${JSON.stringify(pasted)} is handled`);
    assert.equal(page.els.code.value, CODE, `paste of ${JSON.stringify(pasted)} keeps all digits`);
    assert.equal(page.els.deleteButton.disabled, false, 'pasted code unlocks deletion with confirmation');
  }

  // A partial paste inserts at the caret and replaces any selected digits.
  type(page.els.code, '12');
  paste(' 34-56 ', [2, 2]);
  assert.equal(page.els.code.value, CODE);
  type(page.els.code, '129999');
  paste('3456', [1, 5]);
  assert.equal(page.els.code.value, '134569');

  // Text without digits leaves the field unchanged; unsupported clipboard data
  // falls through to the browser default instead of clearing the input.
  type(page.els.code, '123');
  paste('no digits here');
  assert.equal(page.els.code.value, '123');
  assert.equal(page.els.code.dispatchEvent({ type: 'paste' }), true,
    'paste without clipboard data falls through to the browser default');

  // Sanitized paste clears a stale code error and keeps both language panes in sync.
  const bilingual = createHarness({ apiBase: BASE, bilingual: true });
  await requestCode(bilingual);
  type(bilingual.els.code, '123');
  bilingual.els.code.dispatchEvent(keydown('Enter'));
  await flush();
  assert.equal(bilingual.els.codeError.hidden, false);
  bilingual.els.code.value = '';
  bilingual.vi.code.value = '';
  bilingual.els.code.dispatchEvent({
    type: 'paste',
    clipboardData: { getData: () => '123 456' },
  });
  assert.equal(bilingual.els.code.value, CODE);
  assert.equal(bilingual.vi.code.value, CODE);
  assert.equal(bilingual.els.codeError.hidden, true);
  assert.equal(bilingual.vi.codeError.hidden, true);
  checkConfirm(bilingual);
  assert.equal(bilingual.els.deleteButton.disabled, false);
  assert.equal(bilingual.vi.deleteButton.disabled, false);
});

test('confirm step sends phone and code in the JSON body and shows the success state', async () => {
  const page = createHarness({
    apiBase: BASE,
    respond: (index) => (index === 0 ? 202 : 204),
  });

  await requestCode(page);
  await confirmDeletion(page);

  assert.equal(page.calls.length, 2);
  assert.equal(page.calls[1].url, `${BASE}/api/v1/account-deletion/confirm`);
  assert.equal(page.calls[1].init.method, 'POST');
  assert.equal(page.calls[1].init.body, JSON.stringify({ phone: PHONE, code: CODE }));

  assert.equal(page.els.form.hidden, true);
  assert.equal(page.els.success.hidden, false);
  assertFocused(page, page.els.success);
  assert.equal(page.els.phone.disabled, false);
  assert.equal(page.els.code.disabled, false);
  assert.equal(page.els.sendButton.disabled, false);
  assert.equal(page.els.deleteButton.disabled, true);
});

test('request step shows and focuses the rate-limit message on 429', async () => {
  const page = createHarness({ apiBase: BASE, respond: () => 429 });
  await requestCode(page);

  assert.equal(page.els.rateError.hidden, false);
  assertFocused(page, page.els.rateError);
  assert.equal(page.els.sendError.hidden, true);
  assert.equal(page.els.formError.hidden, true);
  assert.equal(page.els.feedback.hidden, true);
  assert.equal(page.els.postSend.hidden, true);
  assert.equal(page.els.sendButton.disabled, false);
  assert.equal(page.els.deleteButton.disabled, true);
});

test('a stalled code request releases the form without losing the phone number', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const page = createHarness({
    apiBase: BASE,
    respond: (_index, _url, init) => new Promise((_resolve, reject) => {
      init.signal?.addEventListener('abort', () => reject(init.signal.reason), { once: true });
    }),
  });
  type(page.els.phone, PHONE);
  page.els.sendButton.click();
  assert.equal(page.els.sendButton.disabled, true);

  t.mock.timers.tick(15000);
  await flush();
  assert.equal(page.els.sendButton.disabled, false);
  assert.equal(page.els.phone.disabled, false);
  assert.equal(page.els.phone.value, PHONE);
  assert.equal(page.els.sendError.hidden, false);
  assertFocused(page, page.els.sendError);
  assert.equal(page.calls[0].init.signal.aborted, true);
});

test('request step shows the send-specific error on 5xx and network failure', async () => {
  for (const respond of [() => 500, () => new Error('network down')]) {
    const page = createHarness({ apiBase: BASE, respond });
    await requestCode(page);

    assert.equal(page.calls.length, 1);
    assert.equal(page.els.sendError.hidden, false);
    assertFocused(page, page.els.sendError);
    assert.equal(page.els.rateError.hidden, true);
    assert.equal(page.els.formError.hidden, true);
    assert.equal(page.els.postSend.hidden, true);
  }
});

test('validation: malformed phone values fail before network and formatted local/E.164 phones normalize cleanly', async () => {
  for (const invalidPhone of ['abc123', '12345', '++84901234567', '0912345678901234']) {
    const page = createHarness({ apiBase: BASE });
    type(page.els.phone, invalidPhone);
    page.els.sendButton.click();
    await flush();

    assert.equal(page.calls.length, 0, `expected no POST for ${invalidPhone}`);
    assert.equal(page.els.phone.getAttribute('aria-invalid'), 'true');
    assert.equal(page.els.phoneError.hidden, false);
    assert.equal(page.els.sendError.hidden, true);
    assertFocused(page, page.els.phone);
  }

  for (const [entered, normalized] of [
    ['0912 345 678', '0912345678'],
    ['+84 (901) 234-567', '+84901234567'],
  ]) {
    const page = createHarness({ apiBase: BASE });
    type(page.els.phone, entered);
    page.els.sendButton.click();
    await flush();

    assert.equal(page.calls.length, 1);
    assert.equal(page.calls[0].init.body, JSON.stringify({ phone: normalized }));
    assert.equal(page.els.phoneError.hidden, true);
    assert.equal(page.els.postSend.hidden, false);
  }
});

test('request step treats HTTP 400 as a phone validation error instead of a server outage', async () => {
  const page = createHarness({ apiBase: BASE, respond: () => 400 });
  await requestCode(page);

  assert.equal(page.calls.length, 1);
  assert.equal(page.els.phone.getAttribute('aria-invalid'), 'true');
  assert.equal(page.els.phoneError.hidden, false);
  assert.equal(page.els.sendError.hidden, true);
  assert.equal(page.els.rateError.hidden, true);
  assert.equal(page.els.postSend.hidden, true);
  assertFocused(page, page.els.phone);
});

test('confirm step shows the code-field error on 400 and focuses the field', async () => {
  const page = createHarness({
    apiBase: BASE,
    respond: (index) => (index === 0 ? 202 : 400),
  });

  await requestCode(page);
  await confirmDeletion(page);

  assert.equal(page.els.codeError.hidden, false);
  assert.equal(page.els.code.getAttribute('aria-invalid'), 'true');
  assertFocused(page, page.els.code);
  assert.equal(page.els.rateError.hidden, true);
  assert.equal(page.els.formError.hidden, true);
  assert.equal(page.els.success.hidden, true);
  assert.equal(page.els.form.hidden, false);
});

test('confirm step shows and focuses the rate-limit message on 429', async () => {
  const page = createHarness({
    apiBase: BASE,
    respond: (index) => (index === 0 ? 202 : 429),
  });

  await requestCode(page);
  await confirmDeletion(page);

  assert.equal(page.els.rateError.hidden, false);
  assertFocused(page, page.els.rateError);
  assert.equal(page.els.codeError.hidden, true);
  assert.equal(page.els.formError.hidden, true);
  assert.equal(page.els.success.hidden, true);
});

test('confirm step shows the global error on other statuses and network failure', async () => {
  for (const status of [500, new Error('network down')]) {
    const page = createHarness({
      apiBase: BASE,
      respond: (index) => (index === 0 ? 202 : status),
    });

    await requestCode(page);
    await confirmDeletion(page);

    assert.equal(page.els.formError.hidden, false);
    assertFocused(page, page.els.formError);
    assert.equal(page.els.rateError.hidden, true);
    assert.equal(page.els.success.hidden, true);
    assert.equal(page.els.form.hidden, false);
    assert.equal(page.els.confirm.checked, false);
    assert.equal(page.els.deleteButton.disabled, true);
  }
});

test('a stalled deletion request restores the controls and reports an unconfirmed outcome', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const page = createHarness({
    apiBase: BASE,
    respond: (index, _url, init) => index === 0 ? 202 : new Promise((_resolve, reject) => {
      const signal = init.signal;
      if (signal) signal.addEventListener('abort', () => reject(signal.reason), { once: true });
    }),
  });
  await requestCode(page);
  type(page.els.code, CODE);
  checkConfirm(page);
  page.els.deleteButton.click();
  assert.equal(page.els.form.getAttribute('aria-busy'), 'true');

  t.mock.timers.tick(15000);
  await flush();

  assert.equal(page.calls.length, 2);
  assert.equal(page.calls[1].init.signal?.aborted, true);
  assert.equal(page.els.form.getAttribute('aria-busy'), null);
  assert.equal(page.els.formError.hidden, false);
  assert.equal(page.els.codeError.hidden, true);
  assert.equal(page.els.success.hidden, true);
  assert.equal(page.els.phone.value, PHONE);
  assert.equal(page.els.code.value, CODE);
  assert.equal(page.els.confirm.checked, false);
  assert.equal(page.els.deleteButton.disabled, true);
  assertFocused(page, page.els.formError);
});

test('changing the phone requires a new code and a fresh deletion confirmation', async () => {
  const page = createHarness({ apiBase: BASE });

  await requestCode(page);
  type(page.els.code, CODE);
  checkConfirm(page);
  assert.equal(page.els.deleteButton.disabled, false);

  type(page.els.phone, '0999999999');

  assert.equal(page.els.feedback.hidden, true);
  assert.equal(page.els.postSend.hidden, true);
  assert.equal(page.els.code.value, '');
  assert.equal(page.els.deleteButton.disabled, true);
  assert.equal(page.els.codeError.hidden, true);

  type(page.els.code, CODE);
  assert.equal(page.els.deleteButton.disabled, true);
  type(page.els.code, '');

  page.els.sendButton.click();
  await flush();
  assert.equal(page.calls.length, 2);
  assert.equal(page.els.postSend.hidden, false);
  assert.equal(page.els.deleteButton.disabled, true);

  type(page.els.code, CODE);
  assert.equal(page.els.confirm.checked, false);
  assert.equal(page.els.deleteButton.disabled, true);
  checkConfirm(page);
  assert.equal(page.els.deleteButton.disabled, false);
});

test('successfully resending a code clears the previous code and deletion confirmation', async () => {
  const page = createHarness({ apiBase: BASE });
  await requestCode(page);
  type(page.els.code, CODE);
  checkConfirm(page);

  page.els.sendButton.click();
  await flush();

  assert.equal(page.calls.length, 2);
  assert.equal(page.els.code.value, '');
  assert.equal(page.els.confirm.checked, false);
  assert.equal(page.els.deleteButton.disabled, true);
  assertFocused(page, page.els.code);
});

test('Enter with a six-digit code and no confirmation moves focus to the checkbox', async () => {
  const page = createHarness({ apiBase: BASE });
  await requestCode(page);
  type(page.els.code, CODE);

  page.els.code.dispatchEvent(keydown('Enter'));
  await flush();

  assert.equal(page.calls.length, 1);
  assert.equal(page.els.codeError.hidden, true);
  assert.equal(page.els.code.getAttribute('aria-invalid'), null);
  assertFocused(page, page.els.confirm);
});

test('Enter in the phone field sends one request and Enter in the code field confirms only when enabled', async () => {
  const page = createHarness({
    apiBase: BASE,
    respond: (index) => (index === 0 ? 202 : 204),
  });

  type(page.els.phone, PHONE);
  const phoneEnter = keydown('Enter');
  page.els.phone.dispatchEvent(phoneEnter);
  await flush();
  assert.equal(page.calls.length, 1);
  assert.equal(phoneEnter.defaultPrevented, true);

  const disabledCodeEnter = keydown('Enter');
  page.els.code.dispatchEvent(disabledCodeEnter);
  await flush();
  assert.equal(page.calls.length, 1);

  type(page.els.code, CODE);
  checkConfirm(page);
  const codeEnter = keydown('Enter');
  page.els.code.dispatchEvent(codeEnter);
  await flush();
  assert.equal(page.calls.length, 2);
  assert.equal(codeEnter.defaultPrevented, true);
});

test('a second click while the request is in flight does not post again', async () => {
  let resolveFetch;
  const page = createHarness({
    apiBase: BASE,
    respond: () => new Promise((resolve) => {
      resolveFetch = resolve;
    }),
  });

  type(page.els.phone, PHONE);
  page.els.sendButton.click();
  assert.equal(page.calls.length, 1);
  assert.equal(page.els.sendButton.disabled, true);

  page.els.sendButton.click();
  page.els.sendButton.click();
  assert.equal(page.calls.length, 1);

  resolveFetch({ status: 202 });
  await flush();
  assert.equal(page.els.sendButton.disabled, false);
  assert.equal(page.els.postSend.hidden, false);
});

test('switching language retains the phone, code step and checkbox without resending', async () => {
  const page = createHarness({
    apiBase: BASE,
    bilingual: true,
    respond: (index) => index === 0 ? 202 : 204,
  });
  await requestCode(page);
  type(page.els.code, CODE);
  checkConfirm(page);

  page.showLanguage('vi');
  assert.equal(page.vi.phone.value, PHONE);
  assert.equal(page.vi.postSend.hidden, false);
  assert.equal(page.vi.code.value, CODE);
  assert.equal(page.vi.confirm.checked, true);
  assert.equal(page.vi.deleteButton.disabled, false);
  assert.equal(page.calls.length, 1);
  page.vi.deleteButton.click();
  await flush();
  assert.deepEqual(page.calls.map(({ init }) => JSON.parse(init.body)), [
    { phone: PHONE }, { phone: PHONE, code: CODE },
  ]);
  assert.equal(page.vi.success.hidden, false);
  assert.equal(page.vi.code.value, '');
  assert.equal(page.els.code.value, '');
  assert.equal(page.vi.confirm.checked, false);
  assertFocused(page, page.vi.success);
  page.showLanguage('en');
  assert.equal(page.els.success.hidden, false);
  assert.equal(page.els.form.hidden, true);
});

test('changing language during a code request keeps it busy and focuses the visible result', async () => {
  let resolveFetch;
  const page = createHarness({
    apiBase: BASE,
    bilingual: true,
    respond: () => new Promise((resolve) => { resolveFetch = resolve; }),
  });
  type(page.els.phone, PHONE);
  page.els.sendButton.click();

  page.showLanguage('vi');
  assert.equal(page.vi.phone.value, PHONE);
  assert.equal(page.vi.form.getAttribute('aria-busy'), 'true');
  assert.equal(page.vi.sendButton.disabled, true);
  page.vi.sendButton.click();
  assert.equal(page.calls.length, 1);
  resolveFetch({ status: 202 });
  await flush();

  assert.equal(page.vi.form.getAttribute('aria-busy'), null);
  assert.equal(page.vi.postSend.hidden, false);
  assert.equal(page.vi.deleteButton.disabled, true);
  assertFocused(page, page.vi.code);
  assert.equal(page.els.postSend.hidden, false);
});

test('a late code request updates the visible language without taking focus from the privacy link', async () => {
  let resolveFetch;
  const page = createHarness({
    apiBase: BASE,
    bilingual: true,
    respond: () => new Promise((resolve) => { resolveFetch = resolve; }),
  });
  const privacy = page.document.createElement('a');
  privacy.setAttribute('href', '/privacy.html#lang-vi');
  page.document.body.appendChild(privacy);
  type(page.els.phone, PHONE);
  page.els.sendButton.click();
  page.showLanguage('vi');
  privacy.focus();

  resolveFetch({ status: 202 });
  await flush();

  assert.equal(page.vi.postSend.hidden, false);
  assert.equal(page.document.activeElement === privacy, true);
});

test('phone and one-time code never appear in request URLs', async () => {
  const page = createHarness({
    apiBase: `${BASE}/base/`,
    respond: (index) => (index === 0 ? 202 : 204),
  });

  await requestCode(page);
  await confirmDeletion(page);

  assert.equal(page.calls.length, 2);
  for (const { url } of page.calls) {
    assert.match(
      url,
      /^https:\/\/api\.nexachat\.io\.vn\/base\/api\/v1\/account-deletion\/(request|confirm)$/,
    );
    assert.equal(url.includes(PHONE), false);
    assert.equal(url.includes(CODE), false);
    assert.equal(url.includes('?'), false);
    assert.equal(url.includes('#'), false);
  }
});

test('native form submission is prevented so credentials are not serialised into the page URL', () => {
  const page = createHarness({ apiBase: BASE });
  const submit = { type: 'submit' };
  submit.preventDefault = () => {
    submit.defaultPrevented = true;
  };

  page.els.form.dispatchEvent(submit);
  assert.equal(submit.defaultPrevented, true);
});

test('every element id used by the script exists on the page and in the fixture', () => {
  const idsInPage = htmlIds();
  const harness = createHarness({ apiBase: BASE, bilingual: true });
  const idsInFixture = new Set(fixtureIds(harness));
  const viewIds = SCRIPT.match(/function deletionIds\(suffix\) \{[^}]+}/)?.[0];
  assert.ok(viewIds, 'Missing deletion view ID map');
  const baseIds = [...viewIds.matchAll(/'([^']+)' \+ suffix/g)].map((match) => match[1]);
  assert.ok(baseIds.length > 0);

  for (const suffix of ['', '-vi']) {
    for (const baseId of baseIds) {
      const id = baseId + suffix;
      assert.ok(idsInPage.has(id), `#${id} is missing from site/delete-account.html`);
      assert.ok(idsInFixture.has(id), `#${id} is missing from the test fixture`);
    }
  }
});

test('the fixture mirrors the page hidden/disabled flags and aria-describedby wiring', () => {
  const page = createHarness({ apiBase: '' });
  const tagsById = new Map();
  for (const match of HTML.matchAll(/<[^>]*\bid="([^"]+)"[^>]*>/g)) {
    tagsById.set(match[1], match[0]);
  }

  for (const id of fixtureIds(page)) {
    const tag = tagsById.get(id);
    assert.ok(tag, `#${id} is missing from site/delete-account.html`);
    const element = page.document.getElementById(id);

    for (const attribute of ['hidden', 'disabled']) {
      const inPage = new RegExp(`\\s${attribute}(?=[\\s>])`).test(tag);
      assert.equal(
        element.hasAttribute(attribute),
        inPage,
        `#${id} ${attribute} does not match the page`,
      );
    }

    const describedBy = /aria-describedby="([^"]+)"/.exec(tag);
    assert.equal(
      element.getAttribute('aria-describedby'),
      describedBy ? describedBy[1] : null,
      `#${id} aria-describedby does not match the page`,
    );
  }
});

test('every aria-describedby reference on the page resolves to an element', () => {
  const idsInPage = htmlIds();
  for (const match of HTML.matchAll(/aria-describedby="([^"]+)"/g)) {
    for (const reference of match[1].split(/\s+/)) {
      assert.ok(idsInPage.has(reference), `aria-describedby target #${reference} is missing`);
    }
  }
});

test('the step, rate-limit and global error messages exist in both locales with alert semantics', () => {
  for (const id of [
    'web-deletion-send-error',
    'web-deletion-rate-error',
    'web-deletion-form-error',
  ]) {
    const start = HTML.indexOf(`id="${id}"`);
    assert.notEqual(start, -1, `missing #${id}`);
    const openTag = HTML.slice(start, HTML.indexOf('>', start) + 1);
    const block = HTML.slice(start, HTML.indexOf('</p>', start));

    assert.match(openTag, /role="alert"/);
    assert.match(openTag, /\bhidden\b/);
    assert.match(block, /lang="vi"/);
    assert.match(block, /lang="en"/);
  }
});

test('the checked-in page targets the production API over HTTPS without a trailing slash', () => {
  assert.match(HTML, /<meta name="nexachat-api-base" content="https:\/\/api\.nexachat\.io\.vn">/);
});

test('the phone format hint stays visible while only the alert error toggles', async () => {
  const page = createHarness({ apiBase: BASE });
  assert.equal(page.els.phoneHint.hidden, false);
  assert.equal(page.els.phone.getAttribute('aria-describedby'), 'deletion-phone-hint deletion-phone-error');

  type(page.els.phone, '   ');
  page.els.sendButton.click();
  await flush();
  assert.equal(page.els.phoneError.hidden, false, 'validation error is shown');
  assert.equal(page.els.phoneHint.hidden, false, 'format hint must not be hidden with the error');

  type(page.els.phone, PHONE);
  assert.equal(page.els.phoneError.hidden, true, 'typing clears the error');
  assert.equal(page.els.phoneHint.hidden, false, 'format hint survives clearing the error');
});

test('success hides both locale forms and focuses the success block with its Home action', async () => {
  const page = createHarness({ apiBase: BASE, bilingual: true, respond: (index) => (index === 0 ? 202 : 204) });
  await requestCode(page);
  await confirmDeletion(page);
  for (const view of [page.els, page.vi]) {
    assert.equal(view.form.hidden, true);
    assert.equal(view.success.hidden, false);
  }
  assertFocused(page, page.els.success);
});
