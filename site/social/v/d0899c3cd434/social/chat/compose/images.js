import { compressImageForUpload } from '../../social-image-compress.js';

// Keep animated uploads intact. WebP stores the animation flag in VP8X;
// APNG must declare acTL before the first image data chunk.
async function animated(file) {
  if (file.type === 'image/jpeg') return false;
  const bytes = new DataView(await file.slice(0, 65536).arrayBuffer());
  if (file.type === 'image/webp') {
    return bytes.getUint32(12) === 0x56503858 && Boolean(bytes.getUint8(20) & 2);
  }
  for (let i = 8; i + 8 <= bytes.byteLength; i += 12 + bytes.getUint32(i)) {
    const tag = bytes.getUint32(i + 4);
    if (tag === 0x6163544c) return true;
    if (tag === 0x49444154) return false;
  }
  return true; // Cannot rule out animation with a large metadata header.
}

export async function prepareChatImage(file) {
  if (!['image/jpeg', 'image/png', 'image/webp'].includes(file?.type)
      || typeof createImageBitmap !== 'function' || !file.size) return { file };
  try {
    if (await animated(file)) return { file };
    return await compressImageForUpload(file, { minBytesToCompress: 0 });
  } catch {
    return { file };
  }
}

// Re-encode even small avatars to avoid sharing the original name and metadata.
export async function prepareGroupAvatar(file) {
  if (!['image/jpeg', 'image/png', 'image/webp'].includes(file?.type)
      || typeof createImageBitmap !== 'function' || !file.size || file.size > 25 * 1024 * 1024) {
    throw new Error('Avatar decoding unavailable');
  }
  const bitmap = await createImageBitmap(file, { imageOrientation: 'from-image' });
  try {
    const scale = Math.min(1, 768 / Math.max(bitmap.width, bitmap.height));
    const canvas = document.createElement('canvas');
    canvas.width = Math.max(1, Math.round(bitmap.width * scale));
    canvas.height = Math.max(1, Math.round(bitmap.height * scale));
    const context = canvas.getContext('2d');
    context.imageSmoothingQuality = 'high';
    context.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
    const type = file.type === 'image/jpeg' ? 'image/jpeg' : 'image/png';
    const blob = await new Promise((resolve) => canvas.toBlob(resolve, type, 0.84));
    if (!blob?.size || blob.type !== type) throw new Error('Avatar encoding unavailable');
    return new File([blob], type === 'image/jpeg' ? 'group-avatar.jpg' : 'group-avatar.png', { type });
  } finally {
    bitmap.close();
  }
}
