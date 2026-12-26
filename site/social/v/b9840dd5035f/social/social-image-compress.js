const COMPRESSIBLE_IMAGE_MIMES = new Set(['image/jpeg', 'image/png', 'image/webp']);
const STILL_IMAGE_MIMES = new Set(['image/jpeg', 'image/png', 'image/webp']);
const MAX_FEED_IMAGE_BYTES = 4 * 1024 * 1024;
const DEFAULT_MAX_DIMENSION = 1920;
const DEFAULT_MIN_BYTES = 200 * 1024;
const DEFAULT_QUALITY = 0.82;

function replaceImageExtension(filename, targetMime) {
  const ext = targetMime === 'image/webp' ? '.webp' : targetMime === 'image/png' ? '.png' : '.jpg';
  const clean = String(filename || 'photo').trim() || 'photo';
  const dot = clean.lastIndexOf('.');
  const stem = dot > 0 ? clean.slice(0, dot) : clean;
  return `${stem}${ext}`;
}

function fitDimensions(width, height, maxDimension) {
  if (!Number.isFinite(width) || !Number.isFinite(height) || width <= 0 || height <= 0) {
    return null;
  }
  const longest = Math.max(width, height);
  if (longest <= maxDimension) {
    return { width: Math.round(width), height: Math.round(height) };
  }
  const scale = maxDimension / longest;
  return {
    width: Math.max(1, Math.round(width * scale)),
    height: Math.max(1, Math.round(height * scale)),
  };
}

async function encodeCanvas(bitmap, targetWidth, targetHeight, quality, { OffscreenCanvasImpl, doc }) {
  let canvas;
  if (typeof OffscreenCanvasImpl === 'function') {
    canvas = new OffscreenCanvasImpl(targetWidth, targetHeight);
  } else if (doc && typeof doc.createElement === 'function') {
    canvas = doc.createElement('canvas');
    canvas.width = targetWidth;
    canvas.height = targetHeight;
  } else {
    return null;
  }
  const ctx = canvas.getContext?.('2d');
  if (!ctx || typeof ctx.drawImage !== 'function') return null;
  ctx.drawImage(bitmap, 0, 0, targetWidth, targetHeight);

  if (typeof canvas.convertToBlob === 'function') {
    for (const mime of ['image/webp', 'image/jpeg']) {
      try {
        const blob = await canvas.convertToBlob({ type: mime, quality });
        if (blob && blob.size > 0 && (blob.type === mime || mime === 'image/jpeg')) {
          return { blob, mime: blob.type || mime };
        }
      } catch {
        // Try next supported format.
      }
    }
    return null;
  }
  if (typeof canvas.toBlob === 'function') {
    for (const mime of ['image/webp', 'image/jpeg']) {
      const blob = await new Promise((resolve) => canvas.toBlob(resolve, mime, quality));
      if (blob && blob.size > 0 && (blob.type === mime || mime === 'image/jpeg')) {
        return { blob, mime: blob.type || mime };
      }
    }
  }
  return null;
}

/** Returns true only when still-image browser downscaling should be attempted. */
export function shouldCompressImage(file, {
  minBytesToCompress = DEFAULT_MIN_BYTES,
  createImageBitmapImpl = globalThis.createImageBitmap,
} = {}) {
  if (!file || typeof file !== 'object') return false;
  const mime = String(file.type || '').toLowerCase();
  return COMPRESSIBLE_IMAGE_MIMES.has(mime)
    && Number(file.size || 0) > minBytesToCompress
    && typeof createImageBitmapImpl === 'function';
}

/**
 * Downscales and re-encodes large still photos in the browser before upload so
 * multi-megabyte camera photos transfer quickly while preserving smaller originals.
 */
export async function compressImageForUpload(file, {
  maxDimension = DEFAULT_MAX_DIMENSION,
  minBytesToCompress = DEFAULT_MIN_BYTES,
  quality = DEFAULT_QUALITY,
  createImageBitmapImpl = globalThis.createImageBitmap,
  OffscreenCanvasImpl = globalThis.OffscreenCanvas,
  FileImpl = globalThis.File,
  doc = globalThis.document,
} = {}) {
  if (!shouldCompressImage(file, { minBytesToCompress, createImageBitmapImpl })) return { file };

  let bitmap = null;
  try {
    bitmap = await createImageBitmapImpl(file);
    const dims = fitDimensions(bitmap?.width, bitmap?.height, maxDimension);
    if (!dims) return { file };

    const encoded = await encodeCanvas(bitmap, dims.width, dims.height, quality, { OffscreenCanvasImpl, doc });
    if (!encoded || !encoded.blob || encoded.blob.size >= file.size) {
      return { file, width: bitmap.width, height: bitmap.height };
    }
    const nextName = replaceImageExtension(file.name, encoded.mime);
    const compressedFile = typeof FileImpl === 'function'
      ? new FileImpl([encoded.blob], nextName, { type: encoded.mime, lastModified: file.lastModified || Date.now() })
      : encoded.blob;
    return {
      file: compressedFile,
      width: dims.width,
      height: dims.height,
    };
  } catch {
    return { file };
  } finally {
    bitmap?.close?.();
  }
}

function imageProcessingError(code) {
  const error = new Error(code);
  error.code = code;
  return error;
}

/**
 * Feed images are public, so unlike chat attachments we cannot skip metadata
 * stripping for small files or animated containers. Re-encoding through a
 * canvas drops EXIF/GPS/XMP and every other source metadata block.
 * `still`, `animated`, or `unknown` when the container cannot be inspected.
 */
async function detectFeedImageAnimation(file, mime) {
  if (mime === 'image/jpeg') return 'still';
  const head = typeof file.slice === 'function' ? file.slice(0, 65536) : null;
  if (!head || typeof head.arrayBuffer !== 'function') return 'unknown';
  let bytes;
  try {
    bytes = new DataView(await head.arrayBuffer());
  } catch {
    return 'unknown';
  }
  if (mime === 'image/webp') {
    if (bytes.byteLength < 24) return 'still';
    // VP8X carries the animation flag in its first flags byte; simple VP8/VP8L
    // bitstreams are always single-frame.
    return bytes.getUint32(12) === 0x56503858 && Boolean(bytes.getUint8(20) & 2)
      ? 'animated'
      : 'still';
  }
  if (mime === 'image/png') {
    for (let i = 8; i + 8 <= bytes.byteLength; i += 12 + bytes.getUint32(i)) {
      const tag = bytes.getUint32(i + 4);
      if (tag === 0x6163544c) return 'animated'; // acTL before the first frame
      if (tag === 0x49444154) return 'still'; // IDAT without a prior acTL
    }
    return 'unknown';
  }
  return 'unknown';
}

/**
 * Re-encode a still feed image from decoded pixels before upload.
 *
 * Never returns the original file: an undecodable, animated, oversized, or
 * unavailable encoder fails closed so EXIF/GPS bytes can never slip through.
 * Output is validated for MIME and size against the feed limits.
 */
export async function reencodeImageForFeed(file, {
  maxBytes = MAX_FEED_IMAGE_BYTES,
  maxDimension = DEFAULT_MAX_DIMENSION,
  quality = DEFAULT_QUALITY,
  createImageBitmapImpl = globalThis.createImageBitmap,
  OffscreenCanvasImpl = globalThis.OffscreenCanvas,
  FileImpl = globalThis.File,
  doc = globalThis.document,
} = {}) {
  const mime = String(file?.type || '').toLowerCase();
  if (!file || typeof file !== 'object' || !STILL_IMAGE_MIMES.has(mime)) {
    throw imageProcessingError('IMAGE_SCRUB_FAILED');
  }
  if (!(Number(file.size) > 0)) throw imageProcessingError('IMAGE_SCRUB_FAILED');
  if (typeof createImageBitmapImpl !== 'function') {
    throw imageProcessingError('IMAGE_SCRUB_UNAVAILABLE');
  }
  const animation = await detectFeedImageAnimation(file, mime);
  if (animation === 'animated') throw imageProcessingError('IMAGE_ANIMATED_UNSUPPORTED');
  if (animation !== 'still') throw imageProcessingError('IMAGE_SCRUB_FAILED');

  let bitmap = null;
  try {
    bitmap = await createImageBitmapImpl(file, { imageOrientation: 'from-image' });
    const dims = fitDimensions(bitmap?.width, bitmap?.height, maxDimension);
    if (!dims) throw imageProcessingError('IMAGE_SCRUB_FAILED');
    const encoded = await encodeCanvas(bitmap, dims.width, dims.height, quality, {
      OffscreenCanvasImpl,
      doc,
    });
    if (!encoded || !encoded.blob) throw imageProcessingError('IMAGE_SCRUB_FAILED');
    const outSize = Number(encoded.blob.size);
    if (!(outSize > 0)) throw imageProcessingError('IMAGE_SCRUB_FAILED');
    if (outSize > maxBytes) throw imageProcessingError('IMAGE_SCRUB_TOO_LARGE');
    const outMime = String(encoded.blob.type || encoded.mime || '').toLowerCase();
    if (!STILL_IMAGE_MIMES.has(outMime)) throw imageProcessingError('IMAGE_SCRUB_FAILED');
    if (typeof FileImpl !== 'function') throw imageProcessingError('IMAGE_SCRUB_UNAVAILABLE');
    const nextName = replaceImageExtension(file.name, outMime);
    const outFile = new FileImpl([encoded.blob], nextName, {
      type: outMime,
      lastModified: file.lastModified || Date.now(),
    });
    if (!(Number(outFile?.size) > 0) || String(outFile?.type || '').toLowerCase() !== outMime) {
      throw imageProcessingError('IMAGE_SCRUB_FAILED');
    }
    return { file: outFile, width: dims.width, height: dims.height, mime: outMime };
  } catch (error) {
    if (error && typeof error === 'object' && String(error.code || '').startsWith('IMAGE_')) {
      throw error;
    }
    throw imageProcessingError('IMAGE_SCRUB_FAILED');
  } finally {
    bitmap?.close?.();
  }
}
