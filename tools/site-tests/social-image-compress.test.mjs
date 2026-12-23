import test from 'node:test';
import assert from 'node:assert/strict';
import { compressImageForUpload, reencodeImageForFeed } from '../../site/social/social-image-compress.js';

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

function containerBytes(build) {
  const bytes = new Uint8Array(64);
  build(new DataView(bytes.buffer));
  return bytes;
}

function fakeImageFile({ name, type, size, bytes = null, lastModified = 1700000000000 }) {
  const file = { name, type, size, lastModified };
  if (bytes) {
    file.slice = (start = 0, end = bytes.byteLength) => ({
      arrayBuffer: async () => bytes.slice(start, end).buffer,
    });
  }
  return file;
}

function fakeCanvasClass({ output }) {
  const calls = { drawn: null, blobs: [] };
  class FakeOffscreenCanvas {
    constructor(w, h) { this.width = w; this.height = h; }
    getContext() {
      return {
        drawImage: (_img, _x, _y, w, h) => { calls.drawn = { w, h }; },
      };
    }
    async convertToBlob(options) {
      calls.blobs.push(options);
      return output(options);
    }
  }
  return { FakeOffscreenCanvas, calls };
}

function fakeFileClass(created) {
  return class FakeFile {
    constructor(parts, name, opts) {
      created.push({ parts, name, opts });
      this.size = parts.reduce((total, part) => total + part.size, 0);
      this.name = name;
      this.type = opts.type;
      this.lastModified = opts.lastModified;
    }
  };
}

test('reencodeImageForFeed always re-encodes still images from pixels and never returns the original file', async () => {
  const original = fakeImageFile({ name: 'camera.photo.jpg', type: 'image/jpeg', size: 900 });
  const canvasBlob = { size: 1200, type: 'image/webp' };
  const { FakeOffscreenCanvas, calls } = fakeCanvasClass({ output: () => canvasBlob });
  const created = [];
  let bitmapArgs = null;
  let closed = false;
  const out = await reencodeImageForFeed(original, {
    createImageBitmapImpl: async (file, options) => {
      bitmapArgs = { file, options };
      return { width: 3840, height: 2160, close() { closed = true; } };
    },
    OffscreenCanvasImpl: FakeOffscreenCanvas,
    FileImpl: fakeFileClass(created),
  });

  assert.equal(bitmapArgs.file, original, 'decode uses the selected original file');
  assert.deepEqual(bitmapArgs.options, { imageOrientation: 'from-image' });
  assert.deepEqual(calls.drawn, { w: 1920, h: 1080 });
  assert.equal(closed, true);
  assert.notEqual(out.file, original, 'original EXIF/GPS bytes must not be returned or uploaded');
  assert.equal(out.file.name, 'camera.photo.webp');
  assert.equal(out.file.type, 'image/webp');
  assert.equal(out.file.size, 1200, 're-encoded output is used even when larger than the original');
  assert.equal(out.mime, 'image/webp');
  assert.equal(out.width, 1920);
  assert.equal(out.height, 1080);
  assert.deepEqual(created[0].parts, [canvasBlob], 'new file is built only from the canvas-encoded blob');
});

test('reencodeImageForFeed keeps still WebP and PNG containers eligible for re-encoding', async () => {
  const stillWebp = containerBytes((view) => {
    view.setUint32(12, 0x56503858); // VP8X
    view.setUint8(20, 0x00); // no animation flag
  });
  const stillPng = containerBytes((view) => {
    view.setUint32(12, 0x49444154); // IDAT chunk type (length defaults to 0)
  });
  const { FakeOffscreenCanvas } = fakeCanvasClass({
    output: (options) => ({ size: 500, type: options.type }),
  });
  const created = [];
  const options = {
    createImageBitmapImpl: async () => ({ width: 640, height: 480, close() {} }),
    OffscreenCanvasImpl: FakeOffscreenCanvas,
    FileImpl: fakeFileClass(created),
  };
  const webp = fakeImageFile({ name: 'photo.webp', type: 'image/webp', size: 700, bytes: stillWebp });
  const png = fakeImageFile({ name: 'photo.png', type: 'image/png', size: 700, bytes: stillPng });
  assert.equal((await reencodeImageForFeed(webp, options)).file.name, 'photo.webp');
  assert.equal((await reencodeImageForFeed(png, options)).file.name, 'photo.webp');
  assert.equal(created.length, 2);
});

test('reencodeImageForFeed fails closed for animated, opaque, oversized, or unencodable images', async () => {
  const pngAnimated = containerBytes((view) => {
    view.setUint32(12, 0x6163544c); // acTL chunk type
  });
  const webpAnimated = containerBytes((view) => {
    view.setUint32(12, 0x56503858); // VP8X
    view.setUint8(20, 0x02); // animation flag
  });
  const { FakeOffscreenCanvas } = fakeCanvasClass({
    output: (options) => ({ size: 100, type: options.type }),
  });
  let decoded = 0;
  const decodeOk = async () => {
    decoded += 1;
    return { width: 100, height: 100, close() {} };
  };
  const base = {
    OffscreenCanvasImpl: FakeOffscreenCanvas,
    FileImpl: fakeFileClass([]),
    createImageBitmapImpl: decodeOk,
  };
  const rejectsWith = async (promise, code) => {
    await assert.rejects(promise, (error) => error?.code === code, `expected ${code}`);
  };

  await rejectsWith(
    reencodeImageForFeed(fakeImageFile({ name: 'a.webp', type: 'image/webp', size: 700, bytes: webpAnimated }), base),
    'IMAGE_ANIMATED_UNSUPPORTED',
  );
  await rejectsWith(
    reencodeImageForFeed(fakeImageFile({ name: 'a.png', type: 'image/png', size: 700, bytes: pngAnimated }), base),
    'IMAGE_ANIMATED_UNSUPPORTED',
  );
  assert.equal(decoded, 0, 'animated images are rejected before decoding');

  await rejectsWith(
    reencodeImageForFeed(fakeImageFile({ name: 'a.jpg', type: 'image/jpeg', size: 700 }), { ...base, createImageBitmapImpl: null }),
    'IMAGE_SCRUB_UNAVAILABLE',
  );
  await rejectsWith(
    reencodeImageForFeed(fakeImageFile({ name: 'a.jpg', type: 'image/jpeg', size: 700 }), {
      ...base,
      createImageBitmapImpl: async () => { throw new Error('decode failed'); },
    }),
    'IMAGE_SCRUB_FAILED',
  );
  await rejectsWith(
    reencodeImageForFeed(fakeImageFile({ name: 'a.jpg', type: 'image/jpeg', size: 700 }), {
      ...base,
      maxBytes: 50,
    }),
    'IMAGE_SCRUB_TOO_LARGE',
  );
  // A canvas returning a non-still MIME despite the JPEG request is rejected.
  const badCanvas = fakeCanvasClass({ output: () => ({ size: 100, type: 'image/gif' }) });
  await rejectsWith(
    reencodeImageForFeed(fakeImageFile({ name: 'a.jpg', type: 'image/jpeg', size: 700 }), {
      ...base,
      OffscreenCanvasImpl: badCanvas.FakeOffscreenCanvas,
    }),
    'IMAGE_SCRUB_FAILED',
  );
  // Containers whose chunks cannot be inspected (no slice support) fail closed.
  await rejectsWith(
    reencodeImageForFeed(fakeImageFile({ name: 'a.png', type: 'image/png', size: 700 }), base),
    'IMAGE_SCRUB_FAILED',
  );
  // Unsupported source types are refused before any decode attempt.
  await rejectsWith(
    reencodeImageForFeed(fakeImageFile({ name: 'a.gif', type: 'image/gif', size: 700 }), base),
    'IMAGE_SCRUB_FAILED',
  );
});
