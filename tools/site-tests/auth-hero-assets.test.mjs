import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';

const ASSET_DIR = new URL('../../site/assets/', import.meta.url);
const VARIANTS = ['vi-light', 'vi-dark', 'en-light', 'en-dark'];

function webpSize(buffer) {
  assert.equal(buffer.toString('ascii', 0, 4), 'RIFF');
  assert.equal(buffer.toString('ascii', 8, 12), 'WEBP');
  let offset = 12;
  while (offset + 8 <= buffer.length) {
    const fourcc = buffer.toString('ascii', offset, offset + 4);
    const size = buffer.readUInt32LE(offset + 4);
    const data = offset + 8;
    if (fourcc === 'VP8X') {
      return { width: 1 + buffer.readUIntLE(data + 4, 3), height: 1 + buffer.readUIntLE(data + 7, 3) };
    }
    if (fourcc === 'VP8L') {
      const bits = buffer.readUInt32LE(data + 1);
      return { width: 1 + (bits & 0x3fff), height: 1 + ((bits >> 14) & 0x3fff) };
    }
    if (fourcc === 'VP8 ') {
      assert.equal(buffer[data + 3], 0x9d);
      assert.equal(buffer[data + 4], 0x01);
      assert.equal(buffer[data + 5], 0x2a);
      return { width: buffer.readUInt16LE(data + 6) & 0x3fff, height: buffer.readUInt16LE(data + 8) & 0x3fff };
    }
    offset = data + size + (size % 2);
  }
  throw new Error('No WebP image chunk found');
}

test('auth hero previews are distinct 1600x1080 WebP captures for every language and theme', () => {
  const hashes = new Set();
  for (const variant of VARIANTS) {
    const bytes = readFileSync(new URL(`social-preview-${variant}.webp`, ASSET_DIR));
    assert.deepEqual(webpSize(bytes), { width: 1600, height: 1080 }, `${variant} must be 1600x1080`);
    assert.ok(bytes.length > 25_000 && bytes.length < 400_000, `${variant} size ${bytes.length} must stay lightweight`);
    hashes.add(createHash('sha256').update(bytes).digest('hex'));
  }
  assert.equal(hashes.size, VARIANTS.length, 'each locale/theme variant must be a distinct capture');
});

test('responsive auth preview variants keep the 40:27 aspect at 640w and 960w and stay smaller than the 1600w originals', () => {
  for (const variant of VARIANTS) {
    const original = readFileSync(new URL(`social-preview-${variant}.webp`, ASSET_DIR));
    for (const [width, height] of [[640, 432], [960, 648]]) {
      const bytes = readFileSync(new URL(`social-preview-${variant}-${width}.webp`, ASSET_DIR));
      assert.deepEqual(webpSize(bytes), { width, height }, `${variant}-${width} must be ${width}x${height}`);
      assert.ok(
        bytes.length < original.length * 0.8,
        `${variant}-${width} (${bytes.length} B) must be meaningfully smaller than ${original.length} B`,
      );
      assert.ok(bytes.length > 8_000, `${variant}-${width} (${bytes.length} B) must keep enough visual detail`);
    }
  }
});
