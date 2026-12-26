import { canonicalVideoRequestPath } from './social-media.js';

const idPattern = '[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}';
const postIdPattern = new RegExp(`^${idPattern}$`, 'i');
const maxClipDuration = 90_000;

export function clipShareUrl(postId) {
  return typeof postId === 'string' && postIdPattern.test(postId)
    ? `https://nexachat.io.vn/social/clip/${postId.toLowerCase()}` : null;
}

export function shortVideo(post) {
  const duration = post?.video?.durationMs;
  const media = post?.video?.mimeType === 'video/mp4' && canonicalVideoRequestPath(post.video.url);
  return clipShareUrl(post?.id) && Number.isInteger(duration) && duration > 0 && duration <= maxClipDuration
    && media ? { id: post.id.toLowerCase(), media, name: post.author?.displayName || '', caption: post.body || '' } : null;
}
