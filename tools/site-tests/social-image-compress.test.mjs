import test from 'node:test';
import assert from 'node:assert/strict';
import { compressImageForUpload } from '../../site/social/social-image-compress.js';

test('compressImageForUpload passes through videos, GIFs, small images, and unsupported environments unchanged', async () => {
  const video = { name: 'clip.mp4', type: 'video/mp4', size: 2_000_000 };
  const gif = { name: 'anim.gif', type: 'image/gif', size: 2_000_000 };
  const smallImg = { name: 'thumb.jpg', type: 'image/jpeg', size: 120 * 1024 };

  assert.equal((await compressImageForUpload(video)).file, video);
  assert.equal((await compressImageForUpload(gif)).file, gif);
  assert.equal((await compressImageForUpload(smallImg)).file, smallImg);

  const largeMissingCanvas = { name: 'big.jpg', type: 'image/jpeg', size: 800 * 1024 };
  assert.equal((await compressImageForUpload(largeMissingCanvas, {
    createImageBitmapImpl: async () => ({ width: 4000, height: 3000, close() {} }),
  })).file, largeMissingCanvas);
});

test('compressImageForUpload resizes oversized still images and picks smaller compressed output', async () => {
  const original = { name: 'camera.photo.png', type: 'image/png', size: 4_000_000, lastModified: 1700000000000 };
  let closed = false;
  let drawn = null;
  class FakeOffscreenCanvas {
    constructor(w, h) { this.width = w; this.height = h; }
    getContext() {
      return {
        drawImage: (_img, _x, _y, w, h) => { drawn = { w, h }; },
      };
    }
    async convertToBlob({ type }) {
      return { size: 180_000, type };
    }
  }
  class FakeFile {
    constructor(parts, name, opts) {
      this.size = parts[0].size;
      this.name = name;
      this.type = opts.type;
    }
  }

  const out = await compressImageForUpload(original, {
    createImageBitmapImpl: async () => ({ width: 3840, height: 2160, close() { closed = true; } }),
    OffscreenCanvasImpl: FakeOffscreenCanvas,
    FileImpl: FakeFile,
  });

  assert.equal(closed, true);
  assert.deepEqual(drawn, { w: 1920, h: 1080 });
  assert.equal(out.width, 1920);
  assert.equal(out.height, 1080);
  assert.equal(out.file.name, 'camera.photo.webp');
  assert.equal(out.file.type, 'image/webp');
  assert.equal(out.file.size, 180_000);
});

test('compressImageForUpload preserves original file if compressed output is not smaller', async () => {
  const original = { name: 'already-tight.webp', type: 'image/webp', size: 250_000 };
  class FakeOffscreenCanvas {
    constructor(w, h) { this.width = w; this.height = h; }
    getContext() { return { drawImage() {} }; }
    async convertToBlob({ type }) { return { size: 300_000, type }; }
  }
  const out = await compressImageForUpload(original, {
    createImageBitmapImpl: async () => ({ width: 1200, height: 900, close() {} }),
    OffscreenCanvasImpl: FakeOffscreenCanvas,
  });
  assert.equal(out.file, original);
  assert.equal(out.width, 1200);
  assert.equal(out.height, 900);
});
