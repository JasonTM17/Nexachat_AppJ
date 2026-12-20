const UUID_PATH = '[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}';
const LEGACY_IMAGE_RE = new RegExp(`^/api/v1/feed/images/(${UUID_PATH})$`);
const CANONICAL_IMAGE_RE = new RegExp(`^/api/social/v1/images/(${UUID_PATH})$`);
const CANONICAL_VIDEO_RE = new RegExp(`^/api/social/v1/videos/(${UUID_PATH})$`);
const LEGACY_VIDEO_RE = new RegExp(`^/api/v1/feed/videos/(${UUID_PATH})$`);
const AVATAR_FILE_RE = /^\/api\/v1\/files\/[A-Za-z0-9._/-]+$/;
const AVATAR_VARIANT_FILE_RE = new RegExp(`^/api/v1/files/avatars/${UUID_PATH}\\.(?:jpg|jpeg|png)$`);

export const AVATAR_VARIANT_WIDTH = 160;
const AVATAR_VARIANT_WIDTHS = new Set([96, 160, 320]);

const MEDIA_UUID_RE = new RegExp(`^${UUID_PATH}$`);

export function isMediaId(value) {
  return typeof value === 'string' && MEDIA_UUID_RE.test(value);
}

export const ALLOWED_IMAGE_MIME_TYPES = new Set(['image/jpeg', 'image/png', 'image/webp']);
export const ALLOWED_VIDEO_MIME_TYPES = new Set(['video/mp4']);

export function canonicalImageRequestPath(url) {
  if (typeof url !== 'string') {
    return null;
  }
  const match = LEGACY_IMAGE_RE.exec(url) || CANONICAL_IMAGE_RE.exec(url);
  return match ? `/images/${encodeURIComponent(match[1].toLowerCase())}` : null;
}

export function canonicalVideoRequestPath(url) {
  if (typeof url !== 'string') {
    return null;
  }
  const match = CANONICAL_VIDEO_RE.exec(url) || LEGACY_VIDEO_RE.exec(url);
  return match ? `/videos/${encodeURIComponent(match[1].toLowerCase())}` : null;
}

export function safeAvatarFilePath(url) {
  if (typeof url !== 'string') {
    return null;
  }
  const trimmed = url.trim();
  if (!trimmed || trimmed.includes('..') || trimmed.includes('//') || trimmed.includes('\\') || /\s/.test(trimmed)) {
    return null;
  }
  return AVATAR_FILE_RE.test(trimmed) ? trimmed : null;
}

/**
 * Request path for small avatar rendering: server-generated avatar keys
 * (`/api/v1/files/avatars/<uuid>.<ext>`) get the allowlisted thumbnail width
 * appended; other safe file URLs (covers, attachments, legacy avatar names)
 * are returned unchanged and unsafe URLs return null.
 */
export function avatarVariantPath(url, width = AVATAR_VARIANT_WIDTH) {
  const safe = safeAvatarFilePath(url);
  if (!safe) {
    return null;
  }
  if (!AVATAR_VARIANT_FILE_RE.test(safe)) {
    return safe;
  }
  const resolvedWidth = Number.isInteger(width) && AVATAR_VARIANT_WIDTHS.has(width)
    ? width
    : AVATAR_VARIANT_WIDTH;
  return `${safe}?w=${resolvedWidth}`;
}

export function imageUuid(url) {
  const path = canonicalImageRequestPath(url);
  if (!path) {
    return null;
  }
  return decodeURIComponent(path.slice('/images/'.length));
}

export function videoUuid(url) {
  const path = canonicalVideoRequestPath(url);
  if (!path) {
    return null;
  }
  return decodeURIComponent(path.slice('/videos/'.length));
}

// A tiny still fills unused space around portrait or landscape clips. Never duplicate
// playback, retain a frame after source changes, or send pixels off the device.
export function addVideoBackdrop(video) {
  const clear = () => video.parentElement?.querySelector('.video-backdrop')?.remove();
  video.addEventListener('emptied', clear);
  video.addEventListener('loadeddata', () => {
    clear();
    if (!video.isConnected || !video.videoWidth || !video.videoHeight) return;
    const canvas = video.ownerDocument.createElement('canvas');
    canvas.className = 'video-backdrop';
    canvas.setAttribute('aria-hidden', 'true');
    canvas.width = 40;
    canvas.height = 40;
    const context = canvas.getContext('2d', { alpha: false });
    if (!context) return;
    context.drawImage(video, 0, 0, 40, 40);
    video.before(canvas);
  });
  return clear;
}
