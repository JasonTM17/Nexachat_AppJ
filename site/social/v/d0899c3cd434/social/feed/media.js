import { SocialSessionError } from '../social-client.js';
import {
  ALLOWED_IMAGE_MIME_TYPES, ALLOWED_VIDEO_MIME_TYPES,
  addVideoBackdrop, avatarVariantPath, canonicalImageRequestPath, canonicalVideoRequestPath, safeAvatarFilePath,
} from '../social-media.js';
import { createMediaCache } from './media-cache.js';
import { readFeedVideoPolicy } from '../media-data-policy.js';

const MAX_FEED_IMAGES = 10;

// Feed cards draw photos at ~344 CSS px (688 device px at DPR 2); the 640w
// variant is pixel-sufficient there while lightbox opens the full original.
export const FEED_IMAGE_VARIANT_WIDTH = 640;
const CANONICAL_IMAGE_PATH_RE = /^\/images\/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

export function feedImageVariantPath(canonicalPath) {
  return typeof canonicalPath === 'string' && CANONICAL_IMAGE_PATH_RE.test(canonicalPath)
    ? `${canonicalPath}?w=${FEED_IMAGE_VARIANT_WIDTH}`
    : null;
}

export function displayName(userOrAuthor) {
  return (userOrAuthor && userOrAuthor.displayName) || 'NexaChat';
}

function initials(name) {
  const words = String(name || '').trim().split(/\s+/).filter(Boolean);
  if (!words.length) {
    return '?';
  }
  return (words[0][0] + (words.length > 1 ? words[words.length - 1][0] : '')).toUpperCase();
}

/**
 * Exact JS port of Android AvatarPalette.avatarPaletteIndex(name) (0..7).
 */
export function avatarPaletteIndex(name) {
  const trimmed = String(name || '').trim();
  if (!trimmed) {
    return 0;
  }
  const normalized = trimmed.toLowerCase();
  let hash = 0;
  for (let i = 0; i < normalized.length; i += 1) {
    hash = (Math.imul(hash, 31) + normalized.charCodeAt(i)) | 0;
  }
  return (hash & 0x7fffffff) % 8;
}

// The server sends `images` for 2+ photo posts and keeps `image` as the
// primary still for older payloads/clients. Only a 2+ list is rendered as a
// gallery; a lone still always takes the existing single-image path.
export function postImageList(post) {
  if (!post) return [];
  const carousel = Array.isArray(post.images) ? post.images : [];
  const validCarousel = carousel
    .filter((image) => image && typeof image.url === 'string' && canonicalImageRequestPath(image.url))
    .slice(0, MAX_FEED_IMAGES);
  if (validCarousel.length > 1) return validCarousel;
  if (post.image && typeof post.image.url === 'string' && canonicalImageRequestPath(post.image.url)) {
    return [post.image];
  }
  return validCarousel;
}

function postImageSignature(images) {
  return images.map((image) => image.url).join(' ');
}

export function createFeedMedia({
  client, env, els, session, el, actionButton, createSvgIcon, t, hasPost, onDoubleTap,
}) {
  const fetchPostBlob = (path, signal) => client.request(path, { asBlob: true, signal });
  const acceptsImage = type => ALLOWED_IMAGE_MIME_TYPES.has(type);
  const avatars = createMediaCache({
    fetchBlob: path => client.requestFile(path), accepts: acceptsImage, url: env.URL,
  });
  // Profile photo viewer upgrades from the small variant preview to the full
  // original on demand; bounded to the currently viewed path and cleared with
  // the rest of the session media cache.
  const fullPhotos = createMediaCache({
    fetchBlob: path => client.requestFile(path), accepts: acceptsImage, url: env.URL,
  });
  const imageCache = createMediaCache({
    fetchBlob: fetchPostBlob, accepts: acceptsImage, url: env.URL, timeoutMs: 30000,
  });
  // Full-size originals load only when the lightbox opens and are bounded to
  // the currently viewed photo; card/gallery caches keep the 640w variant.
  const lightboxImageCache = createMediaCache({
    fetchBlob: fetchPostBlob, accepts: acceptsImage, url: env.URL, timeoutMs: 30000,
  });
  const videos = createMediaCache({
    fetchBlob: fetchPostBlob,
    accepts: type => ALLOWED_VIDEO_MIME_TYPES.has(String(type || '').split(';')[0].trim().toLowerCase()),
    url: env.URL,
  });
  // Fetch just before entry. Playback is selected separately, so a prefetched
  // clip cannot start behind the current one, in a hidden tab or under Shorts.
  const loadTokens = new WeakMap();
  const near = new Set();
  const visible = new Map();
  const observed = new Map();
  let activeVideo = null;
  // Keep intent on the post wrapper when rotation or large type moves it
  // outside the preload margin and the decoder node is later recreated.
  const manuallyPaused = new WeakSet();

  function currentVideoPolicy() {
    return readFeedVideoPolicy({
      navigator: env.navigator || env.window?.navigator,
      matchMedia: typeof env.window?.matchMedia === 'function' ? (query) => env.window.matchMedia(query) : null,
    });
  }

  function suspendPlayback() {
    if (!activeVideo) return;
    if (activeVideo.paused && activeVideo.parentElement) manuallyPaused.add(activeVideo.parentElement);
    activeVideo.pause();
    activeVideo = null;
  }
  const Observer = env.window?.IntersectionObserver;
  const preload = Observer && new Observer(entries => {
    for (const entry of entries) {
      const wrap = entry.target;
      const post = observed.get(wrap);
      if (!post || !wrap.isConnected) continue;
      if (entry.isIntersecting) {
        near.add(wrap);
        // The poster card stays mounted until the clip is attached, so
        // constrained or reduced-motion visitors keep an explicit Load control.
        if (wrap.querySelector('.video-poster-card') && !wrap.dataset.videoLoading
            && currentVideoPolicy().autoLoad) {
          void loadVideo(post, wrap);
        }
      } else if (near.delete(wrap)) {
        // Bound retained blobs on long feeds. Restore the poster and retry UI.
        if (!wrap.querySelector('.video-error')) releaseVideo(wrap, post);
      }
    }
  }, { rootMargin: '360px 0px' });
  const playback = Observer && new Observer(entries => {
    for (const entry of entries) {
      if (!observed.has(entry.target)) continue;
      if (entry.intersectionRatio >= 0.5) visible.set(entry.target, entry.intersectionRatio);
      else visible.delete(entry.target);
    }
    selectVideo();
  }, { threshold: [0, 0.5, 0.65, 0.8, 0.95, 1] });

  function selectVideo() {
    let next = null;
    let best = 0;
    if (!env.document.hidden && !env.document.querySelector?.('dialog[open]')) {
      for (const [wrap, ratio] of visible) {
        const video = wrap.querySelector('video.post-video');
        if (wrap.isConnected && video && ratio > best) {
          next = video;
          best = ratio;
        }
      }
    }
    // A manual pause on the selected clip survives scroll ticks and post updates.
    if (activeVideo === next) return;
    suspendPlayback();
    activeVideo = next;
    if (next && !manuallyPaused.has(next.parentElement) && currentVideoPolicy().autoPlay) {
      next.muted = true;
      void next.play().catch(() => { /* Native controls remain available. */ });
    }
  }

  function releaseVideo(wrap, post = null, { restorePoster = true } = {}) {
    visible.delete(wrap);
    loadTokens.delete(wrap);
    const video = wrap.querySelector('video.post-video');
    if (video && video === activeVideo) suspendPlayback();
    else video?.pause();
    const id = canonicalVideoRequestPath(wrap.dataset.mediaUrl);
    if (id && ![...near].some(other => other.dataset.mediaUrl === wrap.dataset.mediaUrl)) videos.evict(id);
    wrap.dataset.videoLoading = '';
    wrap.replaceChildren();
    wrap.style.aspectRatio = '';
    if (restorePoster && post) renderVideoPoster(post, wrap);
  }

  function forgetVideo(wrap) {
    const post = observed.get(wrap);
    if (!observed.delete(wrap)) return;
    preload.unobserve(wrap);
    playback.unobserve(wrap);
    near.delete(wrap);
    releaseVideo(wrap, post, { restorePoster: false });
    manuallyPaused.delete(wrap);
  }

  function resetVideos() {
    for (const wrap of observed.keys()) forgetVideo(wrap);
  }

  if (playback) {
    env.document.addEventListener('visibilitychange', selectVideo);
    const dialogObserver = new env.window.MutationObserver(selectVideo);
    for (const dialog of env.document.querySelectorAll('dialog')) {
      dialogObserver.observe(dialog, { attributes: true, attributeFilter: ['open'] });
    }
  }
  const pendingImages = new Map();
  const readyImages = new Set();
  const saveData = env.window?.navigator?.connection?.saveData;
  const maxImageLoads = saveData ? 2 : 4;
  let activeImages = 0;
  const pendingImageClickTimers = new Set();
  let imageObserver = null;
  let lightboxReturnFocus = null;
  let lightboxToken = 0;

  function clear() {
    resetVideos();
    resetImageObserver();
    closeMediaLightbox();
    for (const timerId of pendingImageClickTimers) clearTimeout(timerId);
    pendingImageClickTimers.clear();
    imageCache.clear();
    lightboxImageCache.clear();
    videos.clear();
    avatars.clear();
    fullPhotos.clear();
  }

  function prune(posts, avatarPaths) {
    const wantedImages = new Set();
    const wantedVideos = new Set();
    for (const post of posts) {
      for (const image of postImageList(post)) {
        const variantPath = feedImageVariantPath(canonicalImageRequestPath(image.url));
        if (variantPath) wantedImages.add(variantPath);
      }
      if (post.video) wantedVideos.add(canonicalVideoRequestPath(post.video.url));
    }
    imageCache.retain(wantedImages);
    videos.retain(wantedVideos);
    avatars.retain(new Set(avatarPaths.map(path => avatarVariantPath(path)).filter(Boolean)));
  }

  function isLightboxOpen() {
    return Boolean(els.mediaLightbox
      && (els.mediaLightbox.open || els.mediaLightbox.hasAttribute?.('open')));
  }

  function loadLightboxFullSize(imagePath, token) {
    const epoch = session.epoch();
    lightboxImageCache.retain(new Set([imagePath]));
    const cached = lightboxImageCache.peek(imagePath);
    const pending = cached ? Promise.resolve(cached) : lightboxImageCache.load(imagePath);
    void pending.then((objectUrl) => {
      if (token !== lightboxToken || epoch !== session.epoch() || !els.mediaLightboxImg
          || !isLightboxOpen() || lightboxImageCache.peek(imagePath) !== objectUrl) {
        return;
      }
      els.mediaLightboxImg.src = objectUrl;
    }).catch((error) => {
      if (error instanceof SocialSessionError && epoch === session.epoch()) {
        session.expire();
      }
      // Keep the visible card variant when the full-size original cannot load.
    });
  }

  function openMediaLightbox(imageSrc, caption, triggerEl, fullImagePath = null) {
    if (!els.mediaLightbox || !els.mediaLightboxImg || !imageSrc) return;
    lightboxReturnFocus = triggerEl || env.document?.activeElement || null;
    lightboxToken += 1;
    const token = lightboxToken;
    els.mediaLightboxImg.src = imageSrc;
    els.mediaLightboxImg.alt = caption || t('imageAlt');
    if (els.mediaLightboxCaption) {
      els.mediaLightboxCaption.textContent = caption || '';
      els.mediaLightboxCaption.hidden = !caption;
    }
    if (typeof els.mediaLightbox.showModal === 'function') {
      if (!els.mediaLightbox.open) els.mediaLightbox.showModal();
    } else {
      els.mediaLightbox.open = true;
      els.mediaLightbox.setAttribute('open', '');
    }
    els.mediaLightboxClose?.focus?.();
    if (typeof fullImagePath === 'string' && CANONICAL_IMAGE_PATH_RE.test(fullImagePath)) {
      loadLightboxFullSize(fullImagePath, token);
    }
  }

  function closeMediaLightbox() {
    lightboxToken += 1;
    if (!els.mediaLightbox) return;
    if (els.mediaLightbox.open || els.mediaLightbox.hasAttribute('open')) {
      if (typeof els.mediaLightbox.close === 'function') {
        els.mediaLightbox.close();
      } else {
        els.mediaLightbox.open = false;
        els.mediaLightbox.removeAttribute('open');
      }
    }
    if (els.mediaLightboxImg) els.mediaLightboxImg.removeAttribute('src');
    if (lightboxReturnFocus && lightboxReturnFocus.isConnected) {
      lightboxReturnFocus.focus?.();
    }
    lightboxReturnFocus = null;
  }

  function triggerHeartBurst(container) {
    if (!container || typeof env.document?.createElement !== 'function') return;
    const existing = container.querySelector('.post-heart-burst');
    if (existing) existing.remove();
    const burst = el('span', 'post-heart-burst', '❤️');
    burst.setAttribute('aria-hidden', 'true');
    container.append(burst);
    setTimeout(() => {
      if (burst.isConnected) burst.remove();
    }, 650);
  }

  function syncAvatarNode(trigger, author, sizeClass = '') {
    if (!trigger) {
      return;
    }
    const existing = trigger.querySelector('.avatar-initial');
    const nextUrl = safeAvatarFilePath(author && author.avatarUrl) || '';
    const nextName = displayName(author);
    if (existing && (existing.dataset.avatarUrl || '') === nextUrl && (existing.dataset.avatarName || '') === nextName) {
      if (!nextUrl || existing.querySelector('img.avatar-img')) {
        return;
      }
      const variantPath = avatarVariantPath(nextUrl);
      if (variantPath && avatars.has(variantPath) && !avatars.peek(variantPath)) return;
      void loadAvatarIntoNode(nextUrl, existing);
      return;
    }
    const replacement = createAvatarNode(author, sizeClass);
    if (existing && existing.parentElement) {
      existing.parentElement.insertBefore(replacement, existing);
      existing.remove();
    } else {
      trigger.insertBefore(replacement, trigger.firstElementChild);
    }
  }

  function createAvatarNode(userOrAuthor, sizeClass = '') {
    const name = displayName(userOrAuthor);
    const tone = avatarPaletteIndex(name);
    const node = el('span', `avatar-initial avatar-tone-${tone} ${sizeClass}`.trim(), initials(name));
    node.setAttribute('aria-hidden', 'true');
    node.dataset.avatarName = name;
    const safePath = safeAvatarFilePath(userOrAuthor && userOrAuthor.avatarUrl);
    if (safePath) {
      node.dataset.avatarUrl = safePath;
      void loadAvatarIntoNode(safePath, node);
    }
    return node;
  }

  /**
   * Fetches the full-size original for the profile photo viewer (which opens
   * from a 160w avatar thumbnail) and bounds the cache to that one path.
   */
  function loadFullPhoto(filePath) {
    const safePath = safeAvatarFilePath(filePath);
    if (!safePath) {
      return Promise.reject(new TypeError('Unsupported photo path'));
    }
    const epoch = session.epoch();
    fullPhotos.retain(new Set([safePath]));
    const cached = fullPhotos.peek(safePath);
    const pending = cached ? Promise.resolve(cached) : fullPhotos.load(safePath);
    return pending.catch((error) => {
      if (error instanceof SocialSessionError && epoch === session.epoch()) {
        session.expire();
      }
      throw error;
    });
  }

  async function loadAvatarIntoNode(safePath, container) {
    const epoch = session.epoch();
    if (!client || typeof client.requestFile !== 'function') {
      return;
    }
    const requestPath = avatarVariantPath(safePath);
    if (!requestPath) {
      return;
    }
    try {
      const cached = avatars.peek(requestPath);
      const objectUrl = cached || await avatars.load(requestPath);
      if (epoch !== session.epoch() || (!cached && !container.isConnected)
          || container.dataset.avatarUrl !== safePath || avatars.peek(requestPath) !== objectUrl) {
        return;
      }
      const existingImg = container.querySelector('img.avatar-img');
      if (existingImg) {
        if (existingImg.src === objectUrl) {
          return;
        }
        existingImg.remove();
      }
      const img = el('img', 'avatar-img');
      img.src = objectUrl;
      img.alt = '';
      img.addEventListener('error', () => {
        img.remove();
      });
      container.append(img);
    } catch (error) {
      if (error instanceof SocialSessionError && epoch === session.epoch()) {
        session.expire();
      }
      // Keep initials fallback silently on missing/unproxied/failed avatars.
    }
  }

  function resetImageObserver() {
    imageObserver?.disconnect();
    imageObserver = null;
    pendingImages.clear();
    readyImages.clear();
  }

  function cancelPendingImage(container) {
    readyImages.delete(container);
    if (pendingImages.delete(container)) {
      imageObserver.unobserve(container);
    }
    for (const target of [...pendingImages.keys()]) {
      if (container !== target && container.contains?.(target)) {
        readyImages.delete(target);
        pendingImages.delete(target);
        imageObserver?.unobserve(target);
      }
    }
  }

  // Let queued album tiles leave the viewport without starting a download.
  function drainImages() {
    for (const target of readyImages) {
      if (activeImages >= maxImageLoads) break;
      const load = pendingImages.get(target);
      readyImages.delete(target);
      pendingImages.delete(target);
      imageObserver.unobserve(target);
      if (!load || !target.isConnected) continue;
      activeImages++;
      load().finally(() => {
        activeImages--;
        drainImages();
      });
    }
  }

  function queueImage(container, load) {
    if (typeof load !== 'function') {
      return;
    }
    const Observer = env.window?.IntersectionObserver;
    if (typeof Observer !== 'function') {
      load();
      return;
    }
    // Start about one screen ahead, or only on entry in data saver mode.
    if (!imageObserver) {
      imageObserver = new Observer((entries, observer) => {
        if (observer !== imageObserver) return;
        for (const entry of entries) {
          if (!pendingImages.has(entry.target)) continue;
          if (entry.isIntersecting) readyImages.add(entry.target);
          else readyImages.delete(entry.target);
        }
        drainImages();
      }, { rootMargin: saveData ? '0px' : '800px 0px' });
    }
    pendingImages.set(container, load);
    imageObserver.observe(container);
  }

  function bindPostImageTrigger(trigger, post, objectUrl, burstContainer, fullImagePath = null) {
    let clickTimer = null;
    trigger.addEventListener('click', () => {
      if (clickTimer) return;
      const clickEpoch = session.epoch();
      const timerId = setTimeout(() => {
        clickTimer = null;
        pendingImageClickTimers.delete(timerId);
        if (clickEpoch !== session.epoch() || !session.signedIn() || !trigger.isConnected) return;
        openMediaLightbox(objectUrl, post.body || '', trigger, fullImagePath);
      }, 150);
      clickTimer = timerId;
      pendingImageClickTimers.add(timerId);
    });
    trigger.addEventListener('dblclick', (event) => {
      event.preventDefault();
      if (clickTimer) {
        clearTimeout(clickTimer);
        pendingImageClickTimers.delete(clickTimer);
        clickTimer = null;
      }
      const card = burstContainer && burstContainer.closest ? burstContainer.closest('.post-card') : null;
      const curPost = (card && card._post) || post;
      if (onDoubleTap(curPost)) triggerHeartBurst(burstContainer);
    });
  }

  function prepareImage(container, media) {
    const { width, height } = media;
    container.style.aspectRatio = Number.isInteger(width) && width > 0
      && Number.isInteger(height) && height > 0 ? width + ' / ' + height : '4 / 3';
    container.dataset.imageError = '';
    container.setAttribute('aria-busy', 'true');
    container.setAttribute('aria-label', t('loading'));
    container.replaceChildren();
  }

  function failImage(post, container, media, hadFocus = false) {
    const shouldFocus = Boolean(hadFocus) || Boolean(container.contains?.(env.document.activeElement));
    container.removeAttribute('aria-busy');
    container.removeAttribute('aria-label');
    container.dataset.imageError = '1';
    container.style.aspectRatio = '';
    const message = el('span', 'image-error-message', t('imageUnavailable'));
    container.replaceChildren(message);
    if (!canonicalImageRequestPath(media.url)) return;
    const retry = el('button', 'button button-secondary image-retry-button', t('retry'));
    retry.type = 'button';
    retry.addEventListener('click', () => {
      if (!retry.isConnected || container.dataset.mediaUrl !== media.url) return;
      const retryHadFocus = Boolean(container.contains?.(env.document.activeElement));
      prepareImage(container, media);
      void loadImage(post, container, media, true, retryHadFocus);
    });
    container.append(retry);
    if (shouldFocus) retry.focus?.({ preventScroll: true });
  }

  async function decodedPhoto(cacheKey, media) {
    const objectUrl = await imageCache.load(cacheKey);
    const image = el('img', 'post-image');
    image.decoding = 'async';
    if (Number.isInteger(media.width) && media.width > 0) image.width = media.width;
    if (Number.isInteger(media.height) && media.height > 0) image.height = media.height;
    image.src = objectUrl;
    try {
      // The observer already gates the request. Decode before replacing the skeleton.
      await image.decode?.();
    } catch (error) {
      if (imageCache.peek(cacheKey) === objectUrl) imageCache.evict(cacheKey);
      throw error;
    }
    return { image, objectUrl };
  }

  async function loadImage(post, container, media, retrying = false, hadFocus = false) {
    const epoch = session.epoch();
    const mediaUrl = media.url;
    const id = canonicalImageRequestPath(mediaUrl);
    const cacheKey = feedImageVariantPath(id);
    if (!cacheKey) {
      failImage(post, container, media, hadFocus);
      return;
    }
    try {
      const { image, objectUrl } = await decodedPhoto(cacheKey, media);
      if (epoch !== session.epoch() || !container.isConnected || container.dataset.mediaUrl !== mediaUrl
          || !hasPost(post.id) || imageCache.peek(cacheKey) !== objectUrl) {
        return;
      }
      image.alt = t('imageAlt');
      container.removeAttribute('aria-busy');
      container.removeAttribute('aria-label');
      const trigger = el('button', 'post-image-trigger');
      trigger.type = 'button';
      trigger.setAttribute('aria-label', t('expandImage'));
      const expandBadge = el('span', 'post-image-expand');
      expandBadge.setAttribute('aria-hidden', 'true');
      const expandIcon = createSvgIcon('M7 14H5v5h5v-2H7v-3zm-2-4h2V7h3V5H5v5zm12 7h-3v2h5v-5h-2v3zM14 5v2h3v3h2V5h-5z', 'post-expand-icon');
      if (expandIcon) expandBadge.append(expandIcon);
      bindPostImageTrigger(trigger, post, objectUrl, container, id);
      trigger.append(image);
      container.append(trigger);
      if (hadFocus || (retrying && env.document.activeElement === env.document.body)) trigger.focus({ preventScroll: true });
      if (expandIcon) container.append(expandBadge);
    } catch (error) {
      if (error instanceof SocialSessionError) {
        if (epoch === session.epoch()) {
          session.expire();
        }
        return;
      }
      if (epoch === session.epoch() && container.isConnected && container.dataset.mediaUrl === mediaUrl) {
        failImage(post, container, media, hadFocus);
      }
    }
  }

  function fillImageSetTile(post, imageWrap, tile, img, index, count, objectUrl, fullImagePath, hadFocus = false) {
    const label = t('photoAlt', { index: index + 1, count });
    tile.disabled = false;
    tile.removeAttribute?.('aria-disabled');
    tile.classList.remove('is-loading', 'is-error');
    tile.classList.add('is-loaded');
    tile.removeAttribute('aria-busy');
    tile.dataset.imageError = '';
    img.alt = label;
    bindPostImageTrigger(tile, post, objectUrl, imageWrap, fullImagePath);
    tile.replaceChildren(img);
    tile.setAttribute('aria-label', t('viewPhoto', { index: index + 1, count }));
    tile.setAttribute('aria-haspopup', 'dialog');
    if (hadFocus && tile.isConnected) tile.focus?.({ preventScroll: true });
  }

  function failImageSetTile(tile, index, count, hasRetry = false, hadFocus = false) {
    const label = t('photoAlt', { index: index + 1, count });
    tile.disabled = !hasRetry;
    tile.removeAttribute?.('aria-disabled');
    tile.classList.remove('is-loading');
    tile.classList.add('is-error');
    tile.removeAttribute('aria-busy');
    tile.dataset.imageError = '1';
    tile.textContent = t('imageUnavailable');
    tile.setAttribute('aria-label', hasRetry ? `${label}, ${t('imageUnavailable')} ${t('retry')}` : `${label}, ${t('imageUnavailable')}`);
    if (hasRetry && hadFocus && tile.isConnected) tile.focus?.({ preventScroll: true });
  }

  async function loadImageSetTile(post, imageWrap, tile, image, index, count, signature, hadFocus = false) {
    const epoch = session.epoch();
    const id = canonicalImageRequestPath(image && image.url);
    const cacheKey = feedImageVariantPath(id);
    const mediaUrl = image && image.url;
    if (!cacheKey) {
      failImageSetTile(tile, index, count, false, hadFocus);
      return;
    }
    try {
      const photo = await decodedPhoto(cacheKey, image);
      const { objectUrl } = photo;
      if (epoch !== session.epoch() || !tile.isConnected || !imageWrap.isConnected
          || imageWrap.dataset.mediaUrl !== signature || tile.dataset.mediaUrl !== mediaUrl
          || !hasPost(post.id) || imageCache.peek(cacheKey) !== objectUrl) {
        return;
      }
      fillImageSetTile(post, imageWrap, tile, photo.image, index, count, objectUrl, id, hadFocus);
    } catch (error) {
      if (error instanceof SocialSessionError) {
        if (epoch === session.epoch()) {
          session.expire();
        }
        return;
      }
      if (epoch === session.epoch() && tile.isConnected && imageWrap.isConnected
          && imageWrap.dataset.mediaUrl === signature && tile.dataset.mediaUrl === mediaUrl) {
        failImageSetTile(tile, index, count, true, hadFocus);
      }
    }
  }

  function queueImageSet(post, imageWrap, images) {
    const signature = postImageSignature(images);
    const grid = el('div', 'post-image-grid');
    grid.dataset.photoCount = String(images.length);
    grid.dataset.columns = images.length > 2 ? '3' : '2';
    grid.setAttribute('role', 'group');
    grid.setAttribute('aria-label', t('photoSetLabel', { count: images.length }));
    const tiles = images.map((image, index) => {
      const tile = el('button', 'post-image-trigger post-image-tile is-loading');
      tile.type = 'button';
      tile.dataset.imageIndex = String(index);
      tile.dataset.mediaUrl = image.url;
      tile.disabled = true;
      tile.setAttribute('aria-busy', 'true');
      tile.setAttribute('aria-label', t('viewPhoto', { index: index + 1, count: images.length }));
      tile.addEventListener('click', () => {
        if (tile.dataset.imageError !== '1' || tile.getAttribute('aria-busy') === 'true') return;
        const retryHadFocus = env.document.activeElement === tile || Boolean(tile.contains?.(env.document.activeElement));
        tile.classList.remove('is-error');
        tile.classList.add('is-loading');
        tile.dataset.imageError = '';
        tile.setAttribute('aria-busy', 'true');
        tile.setAttribute('aria-disabled', 'true');
        tile.setAttribute('aria-label', t('loading'));
        tile.textContent = '';
        void loadImageSetTile(post, imageWrap, tile, image, index, images.length, signature, retryHadFocus);
      });
      grid.append(tile);
      return tile;
    });
    imageWrap.replaceChildren(grid);
    tiles.forEach((tile, index) => {
      const image = images[index];
      queueImage(tile, () => loadImageSetTile(post, imageWrap, tile, image, index, images.length, signature));
    });
  }

  function syncImageSetLabels(imageWrap, images) {
    const grid = imageWrap.querySelector('.post-image-grid');
    if (!grid) {
      if (imageWrap.dataset.imageError === '1') {
        imageWrap.style.aspectRatio = '';
        imageWrap.textContent = t('imageUnavailable');
      } else if (imageWrap.textContent) {
        imageWrap.textContent = t('loading');
      }
      return;
    }
    grid.setAttribute('aria-label', t('photoSetLabel', { count: images.length }));
    for (const tile of Array.from(grid.children)) {
      const index = Number(tile.dataset.imageIndex);
      if (!Number.isInteger(index) || index < 0 || index >= images.length) continue;
      const label = t('photoAlt', { index: index + 1, count: images.length });
      if (tile.dataset.imageError === '1') {
        tile.textContent = t('imageUnavailable');
        tile.setAttribute('aria-label', !tile.disabled ? `${label}, ${t('imageUnavailable')} ${t('retry')}` : `${label}, ${t('imageUnavailable')}`);
        continue;
      }
      const img = tile.querySelector('img.post-image');
      if (img) img.alt = label;
      tile.setAttribute('aria-label', t('viewPhoto', { index: index + 1, count: images.length }));
    }
  }

  function renderVideoPoster(post, container) {
    const stage = el('div', 'video-poster-card');
    const badge = el('span', 'video-poster-badge', t('videoBadge'));
    const playGlyph = el('span', 'video-poster-play');
    playGlyph.setAttribute('aria-hidden', 'true');
    const playSvg = createSvgIcon('M8 5.14v13.72a1 1 0 0 0 1.52.85l10.6-6.86a1 1 0 0 0 0-1.7L9.52 4.29A1 1 0 0 0 8 5.14Z', 'video-poster-play-icon');
    if (playSvg) playGlyph.append(playSvg);
    const loadButton = actionButton(t('loadVideo'), 'video-load-button');
    loadButton.type = 'button';
    loadButton.addEventListener('click', (event) => {
      event.stopPropagation?.();
      void loadVideo(post, container);
    });
    stage.addEventListener('click', (event) => {
      if (event.target === loadButton) return;
      loadButton.click();
    });
    stage.append(badge, playGlyph, loadButton);
    container.append(stage);
  }

  function renderVideoArea(post, container) {
    container.replaceChildren();
    container.dataset.videoLoading = '';
    container.style.aspectRatio = '';
    const id = canonicalVideoRequestPath(post.video && post.video.url);
    // Always keep a visible poster/Load control, including when automatic
    // loading is skipped by the connection/motion policy.
    renderVideoPoster(post, container);
    if (preload && id) {
      observed.set(container, post);
      preload.observe(container);
      playback.observe(container);
    }
    const cached = id ? videos.peek(id) : null;
    if (cached) {
      appendVideoElement(container, cached, post);
    }
  }

  function appendVideoElement(container, objectUrl, post) {
    container.dataset.videoLoading = '';
    const video = env.document.createElement('video');
    video.className = 'post-video';
    video.controls = true;
    video.muted = true;
    video.loop = true;
    addVideoBackdrop(video);
    video.addEventListener('play', () => {
      if (!playback || !video.isConnected || video.paused) return;
      manuallyPaused.delete(container);
      if (activeVideo !== video) suspendPlayback();
      activeVideo = video;
    });
    video.playsInline = true;
    video.preload = 'auto';
    video.src = objectUrl;
    video.setAttribute('aria-label', t('videoAlt'));
    video.addEventListener('loadedmetadata', () => {
      if (video.videoWidth && video.videoHeight && video.isConnected) {
        container.style.aspectRatio = video.videoWidth + ' / ' + video.videoHeight;
      }
    });
    video.addEventListener('error', () => {
      if (!container.isConnected || !video.isConnected || video.src !== objectUrl) {
        return;
      }
      showVideoFailure(container, post, () => {
        if (!container.isConnected) {
          return;
        }
        const card = container.closest('.post-card');
        const curPost = (card && card._post) || post;
        const vidId = canonicalVideoRequestPath(curPost.video && curPost.video.url);
        if (vidId) videos.evict(vidId);
        void loadVideo(curPost, container);
      }, true);
    });
    container.replaceChildren(video);
    if (playback) selectVideo();
  }

  function showVideoFailure(container, post, retry, playbackFailed, initialHadFocus = false) {
    const hadFocus = Boolean(initialHadFocus) || container.contains(env.document.activeElement);
    container.dataset.videoLoading = '';
    container.replaceChildren();
    const errorKey = playbackFailed ? 'videoPlaybackFailed' : 'videoUnavailable';
    const message = el('p', 'video-error', t(errorKey));
    message.dataset.videoErrorKey = errorKey;
    message.setAttribute('role', 'status');
    const retryButton = el('button', 'button button-secondary video-retry-button', t('retryVideo'));
    retryButton.type = 'button';
    retryButton.addEventListener('click', () => retry());
    container.append(message, retryButton);
    if (hadFocus) {
      retryButton.focus();
    }
  }

  async function loadVideo(post, container) {
    const hadFocus = container.contains(env.document.activeElement);
    const epoch = session.epoch();
    const id = canonicalVideoRequestPath(post.video && post.video.url);
    if (!id) {
      showVideoFailure(container, post, () => void loadVideo(post, container), false, hadFocus);
      return;
    }
    const token = Symbol();
    loadTokens.set(container, token);
    container.dataset.videoLoading = '1';
    const loading = el('div', 'video-loading', t('videoLoading'));
    loading.setAttribute('role', 'status');
    container.replaceChildren(loading);
    try {
      const objectUrl = videos.peek(id) || await videos.load(id);
      if (loadTokens.get(container) !== token || epoch !== session.epoch()
          || !hasPost(post.id) || videos.peek(id) !== objectUrl
          || !container.isConnected || container.dataset.mediaUrl !== post.video.url) {
        return;
      }
      const shouldFocus = hadFocus || container.contains(env.document.activeElement);
      appendVideoElement(container, objectUrl, post);
      if (shouldFocus) {
        const video = container.querySelector('video');
        if (video) {
          video.focus();
        }
      }
    } catch (error) {
      if (error instanceof SocialSessionError) {
        if (epoch === session.epoch()) {
          session.expire();
        }
        return;
      }
      if (loadTokens.get(container) === token && epoch === session.epoch()
          && container.isConnected && container.dataset.mediaUrl === post.video.url) {
        showVideoFailure(container, post, () => void loadVideo(post, container), false, hadFocus);
      }
    }
  }

  function syncPostMedia(article, post) {
    // 3. Images (single image preserved if URL unchanged; 2+ photos use a gallery)
    const imageWrap = article.querySelector('.post-image-wrap');
    const images = postImageList(post);
    const imageSet = images.length > 1;
    const singleImage = imageSet ? null : (images[0] || post.image || null);
    const nextImgKey = imageSet ? postImageSignature(images) : ((singleImage && singleImage.url) || '');
    if (nextImgKey) {
      imageWrap.hidden = false;
      imageWrap.classList.toggle('post-image-set', imageSet);
      if (imageWrap.dataset.mediaUrl !== nextImgKey) {
        cancelPendingImage(imageWrap);
        imageWrap.dataset.mediaUrl = nextImgKey;
        imageWrap.dataset.imageError = '';
        imageWrap.removeAttribute('aria-busy');
        imageWrap.removeAttribute('aria-label');
        if (imageSet) {
          imageWrap.style.aspectRatio = '';
          queueImageSet(post, imageWrap, images);
        } else {
          prepareImage(imageWrap, singleImage);
          queueImage(imageWrap, () => loadImage(post, imageWrap, singleImage));
        }
      } else if (imageSet) {
        syncImageSetLabels(imageWrap, images);
      } else {
        const imgEl = imageWrap.querySelector('img.post-image');
        if (imgEl) {
          imgEl.alt = t('imageAlt');
          const triggerEl = imageWrap.querySelector('.post-image-trigger');
          if (triggerEl) triggerEl.setAttribute('aria-label', t('expandImage'));
        } else if (imageWrap.dataset.imageError === '1') {
          imageWrap.querySelector('.image-error-message').textContent = t('imageUnavailable');
          const retry = imageWrap.querySelector('.image-retry-button');
          if (retry) retry.textContent = t('retry');
        } else {
          imageWrap.setAttribute('aria-label', t('loading'));
        }
      }
    } else {
      cancelPendingImage(imageWrap);
      imageWrap.hidden = true;
      imageWrap.removeAttribute('aria-busy');
      imageWrap.removeAttribute('aria-label');
      imageWrap.classList.remove('post-image-set');
      imageWrap.dataset.mediaUrl = '';
      imageWrap.dataset.imageError = '';
      imageWrap.style.aspectRatio = '';
      imageWrap.replaceChildren();
    }

    // 4. Video (preserved if URL unchanged — never interrupts playback)
    const videoWrap = article.querySelector('.post-video-wrap');
    const nextVidUrl = (post.video && post.video.url) || '';
    if (nextVidUrl) {
      videoWrap.hidden = false;
      if (videoWrap.dataset.mediaUrl !== nextVidUrl) {
        forgetVideo(videoWrap);
        videoWrap.dataset.mediaUrl = nextVidUrl;
        renderVideoArea(post, videoWrap);
      } else {
        const loadBtn = videoWrap.querySelector('.video-load-button');
        if (loadBtn) {
          loadBtn.textContent = t('loadVideo');
        }
        const badge = videoWrap.querySelector('.video-poster-badge');
        if (badge) {
          badge.textContent = t('videoBadge');
        }
        const errMsg = videoWrap.querySelector('.video-error');
        if (errMsg && errMsg.dataset.videoErrorKey) {
          errMsg.textContent = t(errMsg.dataset.videoErrorKey);
        }
        const retryBtn = videoWrap.querySelector('.video-retry-button');
        if (retryBtn) {
          retryBtn.textContent = t('retryVideo');
        }
        const videoEl = videoWrap.querySelector('video.post-video');
        if (videoEl) {
          videoEl.setAttribute('aria-label', t('videoAlt'));
        } else if (videoWrap.dataset.videoLoading === '1') {
          videoWrap.querySelector('.video-loading').textContent = t('videoLoading');
        }
      }
    } else {
      forgetVideo(videoWrap);
      videoWrap.hidden = true;
      videoWrap.dataset.mediaUrl = '';
      videoWrap.dataset.videoLoading = '';
      videoWrap.replaceChildren();
    }
  }

  function refreshLanguageLabels(root = env.document) {
    if (!root || typeof root.querySelectorAll !== 'function') return;
    for (const grid of root.querySelectorAll('.post-image-grid')) {
      const tiles = grid.querySelectorAll('.post-image-tile');
      const count = Number(grid.dataset.photoCount) || tiles.length;
      if (!count) continue;
      grid.setAttribute('aria-label', t('photoSetLabel', { count }));
      for (const tile of tiles) {
        const index = Number(tile.dataset.imageIndex);
        if (!Number.isInteger(index) || index < 0 || index >= count) continue;
        const img = tile.querySelector('img.post-image');
        if (tile.dataset.imageError === '1') {
          const label = t('photoAlt', { index: index + 1, count });
          tile.setAttribute('aria-label', !tile.disabled ? `${label}, ${t('imageUnavailable')} ${t('retry')}` : `${label}, ${t('imageUnavailable')}`);
          continue;
        }
        const label = t('photoAlt', { index: index + 1, count });
        if (img) img.alt = label;
        tile.setAttribute('aria-label', t('viewPhoto', { index: index + 1, count }));
      }
    }
    for (const trigger of root.querySelectorAll('.post-image-trigger')) {
      if (trigger.closest?.('.post-image-grid')) continue;
      trigger.setAttribute('aria-label', t('expandImage'));
      const img = trigger.querySelector('img.post-image');
      if (img) img.alt = t('imageAlt');
    }
    for (const video of root.querySelectorAll('video.post-video')) {
      video.setAttribute('aria-label', t('videoAlt'));
    }
  }

  if (els.mediaLightbox) {
    els.mediaLightboxClose?.addEventListener('click', closeMediaLightbox);
    els.mediaLightbox.addEventListener('click', (event) => {
      if (event.target === els.mediaLightbox) closeMediaLightbox();
    });
    els.mediaLightbox.addEventListener('cancel', (event) => {
      event.preventDefault();
      closeMediaLightbox();
    });
  }

  return {
    clear, prune, resetVideos, forgetVideo, suspendPlayback, createAvatarNode, syncAvatarNode, loadFullPhoto, syncPostMedia, cancelPendingImage, resetImageObserver,
    refreshLanguageLabels,
  };
}
