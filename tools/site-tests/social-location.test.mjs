import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import {
  parseShared, encodeLocation, encodeContact, encodeSticker, previewText, copyText,
  formatCoordinate, isE164, isStructuredWireToken, LOCATION_PREFIX,
} from '../../site/social/social-location.js';

const CHAT = readFileSync(new URL('../../site/social/chat/compose/location.js', import.meta.url), 'utf8');
const view = (name) => readFileSync(new URL(`../../site/social/chat/ui/${name}.js`, import.meta.url), 'utf8');
const HTML = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');

const loc = (lat, lon, label = null) => ({ kind: 'location', latitude: lat, longitude: lon, label });

function closeTo(actual, expected) {
  assert.ok(Math.abs(actual - expected) < 0.000001, `${actual} !~ ${expected}`);
}

test('social-chat wires location parse, card render, humanize, and send', () => {
  assert.match(CHAT, /from '\.\.\/\.\.\/social-location\.js'/);
  assert.match(view('media'), /function buildLocationView\b/);
  assert.match(view('presenter'), /function humanizeSharedText\b/);
  assert.match(CHAT, /async function sendLocation\b/);
  assert.match(view('thread'), /shared && shared\.kind === 'location'[\s\S]*?buildLocationView\(shared\)/);
  assert.match(CHAT, /encodeLocation\(latitude, longitude, label\)/);
});

test('index.html exposes the location entry, dialog, and modulepreload', () => {
  assert.match(HTML, /id="chat-attach-menu-btn"/);
  assert.match(HTML, /id="chat-attach-menu-location"/);
  assert.match(HTML, /id="chat-location-dialog"/);
  assert.match(HTML, /id="chat-location-send"/);
  assert.doesNotMatch(HTML, /rel="modulepreload" href="(?:\/social\/v\/[0-9a-f]+)?\/social\/social-location\.js"/);
  const chat = readFileSync(new URL('../../site/social/social-chat.js', import.meta.url), 'utf8');
  assert.match(chat, /import\('\.\/chat\/compose\/location\.js'\)/, 'location compose is a lazy sub-feature loaded on first attach');
  assert.doesNotMatch(chat, /from '\.\/chat\/compose\/location\.js'/, 'location compose is not a static import of the chat controller');
  const locationShare = readFileSync(new URL('../../site/social/chat/compose/location.js', import.meta.url), 'utf8');
  assert.match(locationShare, /from '\.\.\/\.\.\/social-location\.js'/);
});

test('social-app.js defines location i18n keys for vi and en', () => {
  const app = readFileSync(new URL('../../site/social/social-app.js', import.meta.url), 'utf8');
  for (const key of ['chatAttachMenuLocation', 'locationDialogTitle', 'locationSendBtn', 'locationLabelHint', 'chatAttachMenuFile']) {
    const hits = (app.match(new RegExp(`\\b${key}:`, 'g')) || []).length;
    assert.equal(hits, 2, `${key} must appear in both vi and en dicts`);
  }
});

test('location round-trips with and without label', () => {
  assert.equal(encodeLocation(21.0278, 105.8342, 'Home'), 'nexachat:loc:v1 21.0278,105.8342 Home');
  const p = parseShared('nexachat:loc:v1 21.0278,105.8342 Home');
  assert.equal(p.kind, 'location');
  closeTo(p.latitude, 21.0278);
  closeTo(p.longitude, 105.8342);
  assert.equal(p.label, 'Home');

  const withoutLabel = encodeLocation(-33.8568, 151.2153, null);
  assert.equal(withoutLabel, 'nexachat:loc:v1 -33.8568,151.2153');
  assert.equal(parseShared(withoutLabel).label, null);
});

test('location preserves labels with spaces and unicode', () => {
  const wire = encodeLocation(10.7769, 106.7009, 'Quán cà phê Sài Gòn');
  assert.equal(parseShared(wire).label, 'Quán cà phê Sài Gòn');
});

test('location rejects malformed coordinates', () => {
  for (const s of [
    'nexachat:loc:v1 91,0', 'nexachat:loc:v1 -91,0', 'nexachat:loc:v1 0,181',
    'nexachat:loc:v1 0,-181', 'nexachat:loc:v1 NaN,0', 'nexachat:loc:v1 0,Infinity',
    'nexachat:loc:v1 10,20,30', 'nexachat:loc:v1 ,20', 'nexachat:loc:v1 10,',
    'nexachat:loc:v1', 'nexachat:loc:v1 ', 'nexachat:loc:v1 abc,def',
  ]) {
    assert.equal(parseShared(s), null, `expected null for: ${s}`);
  }
});

test('location rejects injected newlines', () => {
  assert.equal(parseShared('nexachat:loc:v1 10,20\nspoofed line'), null);
  assert.equal(parseShared('nexachat:loc:v1 10,20 label\nnexachat:loc:v1 1,1'), null);
  assert.equal(parseShared('nexachat:loc:v1 10,20\r11'), null);
});

test('location trims overlong labels to 80', () => {
  const long = 'a'.repeat(120);
  const p = parseShared(`${LOCATION_PREFIX} 10,20 ${long}`);
  assert.equal(p.label.length, 80);
});

test('location label strips bidi overrides and BOM (real code points)', () => {
  const raw = LOCATION_PREFIX + ' 10,20 '
    + String.fromCharCode(0xFEFF) + 'evil'
    + String.fromCharCode(0x2066) + 'label' + String.fromCharCode(0x2069);
  assert.equal(parseShared(raw).label, 'evillabel');
});

test('location label strips C1 controls like Java isISOControl', () => {
  const raw = LOCATION_PREFIX + ' 10,20 a' + String.fromCharCode(0x85) + 'b';
  assert.equal(parseShared(raw).label, 'ab');
});

test('boundary coordinates parse', () => {
  assert.ok(parseShared('nexachat:loc:v1 90,180'));
  assert.ok(parseShared('nexachat:loc:v1 -90,-180'));
  assert.ok(parseShared('nexachat:loc:v1 0,0'));
});

test('coordinate formatting caps six decimals', () => {
  assert.equal(formatCoordinate(10.1234567), '10.123457');
  assert.equal(formatCoordinate(0.0), '0');
  assert.equal(formatCoordinate(-0.0), '0');
  assert.equal(formatCoordinate(-33.8568), '-33.8568');
  assert.equal(formatCoordinate(90.0), '90');
});

test('contact round-trips', () => {
  const wire = encodeContact('Nguyễn Văn An', '+84901234567');
  assert.equal(wire, 'nexachat:contact:v1\nNguyễn Văn An\n+84901234567');
  const p = parseShared(wire);
  assert.equal(p.kind, 'contact');
  assert.equal(p.displayName, 'Nguyễn Văn An');
  assert.equal(p.phone, '+84901234567');
});

test('contact rejects malformed shapes', () => {
  for (const s of [
    'nexachat:contact:v1', 'nexachat:contact:v1\nAn',
    'nexachat:contact:v1\nAn\n+8490\nextra', 'nexachat:contact:v1\n\n+84901234567',
    'nexachat:contact:v1\nAn\n84901234567', 'nexachat:contact:v1\nAn\n+84 90 123',
    'nexachat:contact:v1\nAn\n+', 'nexachat:contact:v1\nAn\n+8412345678901234',
    'nexachat:contact:v1 \nAn\n+84901234567',
  ]) {
    assert.equal(parseShared(s), null, `expected null for: ${JSON.stringify(s)}`);
  }
});

test('plain text never parses', () => {
  assert.equal(parseShared(null), null);
  assert.equal(parseShared(''), null);
  assert.equal(parseShared('nexachat:loc:v2 10,20'), null);
  assert.equal(parseShared('hello nexachat:loc:v1 10,20'), null);
  assert.equal(parseShared('nexachat:contact:v2\nAn\n+8490'), null);
});

test('preview text maps shared kinds', () => {
  assert.equal(previewText(loc(10, 20, null)), 'Location');
  assert.equal(previewText(loc(10, 20, 'Home')), 'Home');
  assert.equal(previewText({ kind: 'contact', displayName: 'An', phone: '+84901234567' }), 'Contact: An');
});

test('copy text falls back to raw for plain text', () => {
  assert.equal(copyText('nexachat:loc:v1 10,20'), '10, 20');
  assert.equal(copyText('nexachat:loc:v1 10,20 Home'), 'Home (10, 20)');
  assert.equal(copyText('nexachat:contact:v1\nAn\n+84901234567'), 'An, +84901234567');
  assert.equal(copyText('plain text'), 'plain text');
  assert.equal(copyText(null), '');
});

test('isE164 validates shape', () => {
  assert.equal(isE164('+84901234567'), true);
  assert.equal(isE164('+1'), true);
  assert.equal(isE164('+841234567890123'), true);
  assert.equal(isE164('+8412345678901234'), false);
  assert.equal(isE164('8490'), false);
  assert.equal(isE164('+84 90'), false);
  assert.equal(isE164('+'), false);
  assert.equal(isE164(''), false);
  assert.equal(isE164(null), false);
});

test('sticker round-trips', () => {
  const wire = encodeSticker('gc-meo-may', 'hi');
  assert.equal(wire, 'nexachat:sticker:v1 gc-meo-may/hi');
  const p = parseShared(wire);
  assert.equal(p.kind, 'sticker');
  assert.equal(p.packId, 'gc-meo-may');
  assert.equal(p.stickerId, 'hi');
});

test('sticker rejects malformed shapes', () => {
  for (const s of [
    'nexachat:sticker:v1', 'nexachat:sticker:v1 ', 'nexachat:sticker:v1gc',
    'nexachat:sticker:v1 gc-meo-may', 'nexachat:sticker:v1 /hi',
    'nexachat:sticker:v1 gc/hi/there', 'nexachat:sticker:v1 GC/hi',
    'nexachat:sticker:v1 gc_may/hi', 'nexachat:sticker:v1 gc/hello world',
    `nexachat:sticker:v1 ${'a'.repeat(33)}/hi`,
    'nexachat:sticker:v1 gc/\nhi', 'nexachat:sticker:v2 gc/hi',
  ]) {
    assert.equal(parseShared(s), null, `expected null for: ${JSON.stringify(s)}`);
  }
});

test('sticker never leaks the wire token through preview or copy', () => {
  const wire = 'nexachat:sticker:v1 gc-tho-ngoc/love';
  assert.equal(previewText(parseShared(wire)), '[Sticker]');
  assert.equal(previewText(parseShared(wire), { stickerLabel: '[Nhãn dán]' }), '[Nhãn dán]');
  assert.equal(copyText(wire), '[Sticker]');
});

test('isStructuredWireToken identifies sticker, location, and contact wire tokens', () => {
  assert.equal(isStructuredWireToken('nexachat:sticker:v1 gc-tho-ngoc/love'), true);
  assert.equal(isStructuredWireToken('nexachat:loc:v1 21.0278,105.8342 Home'), true);
  assert.equal(isStructuredWireToken('nexachat:contact:v1\nAn\n+84901234567'), true);
  assert.equal(isStructuredWireToken('plain text message'), false);
  assert.equal(isStructuredWireToken(null), false);
});
