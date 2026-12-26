import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { tileFor, tilePath } from '../../site/social/social-map.js';

const CHAT = readFileSync(new URL('../../site/social/chat/ui/media.js', import.meta.url), 'utf8');
const CLIENT = readFileSync(new URL('../../site/social/social-client.js', import.meta.url), 'utf8');

function closeTo(actual, expected, tol = 1e-6) {
  assert.ok(Math.abs(actual - expected) <= tol, `${actual} !~ ${expected}`);
}

test('tileFor places the null island origin at tile 1,1 pixel 0,0 at z1', () => {
  const t = tileFor(0, 0, 1);
  assert.equal(t.xtile, 1);
  assert.equal(t.ytile, 1);
  closeTo(t.px, 0);
  closeTo(t.py, 0);
});

test('tileFor at z0 always resolves to the single world tile centered', () => {
  const t = tileFor(0, 0, 0);
  assert.equal(t.xtile, 0);
  assert.equal(t.ytile, 0);
  closeTo(t.px, 128);
  closeTo(t.py, 128);
});

test('tileFor keeps Hanoi inside a valid z16 tile with in-range pixel offset', () => {
  const t = tileFor(21.0278, 105.8342, 16);
  const n = 2 ** 16;
  assert.ok(Number.isInteger(t.xtile) && t.xtile >= 0 && t.xtile < n);
  assert.ok(Number.isInteger(t.ytile) && t.ytile >= 0 && t.ytile < n);
  assert.ok(t.px >= 0 && t.px < 256);
  assert.ok(t.py >= 0 && t.py < 256);
  // Longitude 105.83E sits ~79% across the world, so xtile falls in the 3/4..7/8 band.
  assert.ok(t.xtile > 49152 && t.xtile < 57344, `xtile=${t.xtile}`);
  // Hanoi is in the northern hemisphere, so ytile is above the equator (smaller index).
  assert.ok(t.ytile < 32768, `ytile=${t.ytile}`);
});

test('tileFor clamps polar and out-of-range coordinates', () => {
  const north = tileFor(89, 0, 2);
  assert.ok(north.ytile >= 0 && north.ytile < 4);
  const east = tileFor(0, 179.9999, 3);
  assert.equal(east.xtile, 7);
});

test('tilePath builds an authenticated same-origin path', () => {
  assert.equal(tilePath(16, 60123, 39110), '/api/social/v1/chat/maps/tiles/16/60123/39110.png');
});

test('social-chat and social-client wire the tile thumbnail path', () => {
  assert.match(CLIENT, /fetchMapTileBlob/);
  assert.match(CLIENT, /mapsEnabled/);
  assert.match(CHAT, /import \{[^}]*\btileFor\b[^}]*\} from '\.\.\/domain\/shared-content\.js'/,
    'chat media reads the pure tile helper from the shared module without pulling the social-map wrapper');
  assert.match(readFileSync(new URL('../../site/social/social-map.js', import.meta.url), 'utf8'),
    /export \{ tileFor, tilePath \} from '\.\/chat\/domain\/shared-content\.js'/);
  assert.match(CHAT, /function buildLocationCard|chat-msg-location-thumb/);
});
