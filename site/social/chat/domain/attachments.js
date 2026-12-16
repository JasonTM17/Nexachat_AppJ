import { isStructuredWireToken } from '../../social-location.js';

const UUID_RE = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const IMAGE_MIME_TYPES = new Set(['image/jpeg', 'image/png', 'image/webp', 'image/gif']);

// Mirror Android's StickerCatalog. Never build a request for an unlisted wire token.
const STICKER_PACKS = new Set([
  'gc-meo-may', 'gc-gau-bong', 'gc-cun-con', 'gc-tho-ngoc', 'gc-vit-vang', 'gc-capybara',
]);
const STICKER_IDS = new Set([
  'hi', 'love', 'haha', 'wow', 'sad', 'cry', 'angry', 'shy',
  'ok', 'yes', 'no', 'think', 'sleep', 'party', 'thanks', 'bye',
]);

export const stickerPacks = Object.freeze([...STICKER_PACKS]);
export const stickerIds = Object.freeze([...STICKER_IDS]);

export function stickerAssetPath({ packId, stickerId }) {
  if (!STICKER_PACKS.has(packId) || !STICKER_IDS.has(stickerId)) return null;
  return `/social/chat/stickers/${packId}/${stickerId}.webp`;
}

export function messageTypeForMime(mimeType) {
  const mime = String(mimeType || '').toLowerCase();
  if (mime.startsWith('image/')) return 'IMAGE';
  if (mime.startsWith('video/')) return 'VIDEO';
  if (mime.startsWith('audio/')) return 'AUDIO';
  return 'FILE';
}

const IMAGE_EXT_RE = /\.(?:jpe?g|png|webp|gif|avif|bmp)$/;
const VIDEO_EXT_RE = /\.(?:mp4|webm|mov|m4v)$/;
const AUDIO_EXT_RE = /\.(?:mp3|ogg|oga|m4a|wav|aac|opus)$/;

export function attachmentMediaKind(att) {
  const mime = String(att?.mimeType || '').toLowerCase();
  const name = String(att?.originalName || '').toLowerCase();
  if (IMAGE_MIME_TYPES.has(mime) || mime.startsWith('image/') || IMAGE_EXT_RE.test(name)) return 'IMAGE';
  if (mime.startsWith('video/') || VIDEO_EXT_RE.test(name)) return 'VIDEO';
  if (mime.startsWith('audio/') || AUDIO_EXT_RE.test(name)) return 'AUDIO';
  return 'FILE';
}

function filenameStem(name) {
  const lower = String(name || '').trim().toLowerCase();
  const dot = lower.lastIndexOf('.');
  return dot > 0 ? lower.slice(0, dot) : lower;
}

export function isRedundantAttachmentFilename(msg) {
  if (!msg || typeof msg.content !== 'string' || !Array.isArray(msg.attachments) || msg.attachments.length === 0) {
    return false;
  }
  const text = msg.content.trim();
  if (!text || /\s/.test(text) || isStructuredWireToken(text)) {
    return false;
  }
  const textLower = text.toLowerCase();
  const textStem = filenameStem(textLower);
  const textIsMediaName = IMAGE_EXT_RE.test(textLower) || VIDEO_EXT_RE.test(textLower) || AUDIO_EXT_RE.test(textLower);
  return msg.attachments.some((att) => {
    const attName = String(att?.originalName || '').trim().toLowerCase();
    if (!attName) return false;
    if (textLower === attName) return true;
    const attKind = attachmentMediaKind(att);
    return textIsMediaName && attKind !== 'FILE' && textStem && textStem === filenameStem(attName);
  });
}

export function resolveAttachmentPath(url) {
  const raw = String(url || '').trim();
  if (!raw) return null;
  // Older image payloads can carry a storage URL without a separate id.
  // Only extract the UUID. The same authenticated client still fetches the bytes.
  const legacy = raw.match(/^\/api\/v1\/files\/attachments\/([^/]+)$/);
  if (legacy && UUID_RE.test(legacy[1])) return `/api/social/v1/chat/attachments/${legacy[1]}`;
  if (raw.startsWith('/api/v1/attachments/')) {
    return raw.replace('/api/v1/attachments/', '/api/social/v1/chat/attachments/').replace(/\/content$/, '');
  }
  if (raw.startsWith('/api/social/v1/chat/attachments/')) {
    return raw.replace(/\/content$/, '');
  }
  if (UUID_RE.test(raw)) {
    return `/api/social/v1/chat/attachments/${raw}`;
  }
  return null;
}

export function formatBytes(size) {
  const bytes = Number(size || 0);
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}
