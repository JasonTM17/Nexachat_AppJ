const COMPRESSIBLE_IMAGE_MIMES = new Set(['image/jpeg', 'image/png', 'image/webp']);
const DEFAULT_MAX_DIMENSION = 1920;
const DEFAULT_MIN_BYTES = 200 * 1024;
const DEFAULT_QUALITY = 0.82;

function replaceImageExtension(filename, targetMime) {
  const ext = targetMime === 'image/webp' ? '.webp' : '.jpg';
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
