import { SocialSessionError } from '../social-client.js';
import {
  ALLOWED_IMAGE_MIME_TYPES, ALLOWED_VIDEO_MIME_TYPES,
  addVideoBackdrop, canonicalImageRequestPath, canonicalVideoRequestPath, safeAvatarFilePath,
} from '../social-media.js';
import { createMediaCache } from './media-cache.js';

const MAX_FEED_IMAGES = 10;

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
  const imageCache = createMediaCache({
    fetchBlob: fetchPostBlob, accepts: acceptsImage, url: env.URL,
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
        if (!wrap.firstElementChild && !wrap.dataset.videoLoading) void loadVideo(post, wrap);
      } else if (near.delete(wrap)) {
        // Bound retained blobs on long feeds. Preserve the reserved space and retry UI.
        if (!wrap.querySelector('.video-error')) releaseVideo(wrap);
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
    if (next && !manuallyPaused.has(next.parentElement)) {
      next.muted = true;
      void next.play().catch(() => { /* Native controls remain available. */ });
    }
  }

  function releaseVideo(wrap) {
    visible.delete(wrap);
    loadTokens.delete(wrap);
    const video = wrap.querySelector('video.post-video');
    if (video && video === activeVideo) suspendPlayback();
    else video?.pause();
    const id = canonicalVideoRequestPath(wrap.dataset.mediaUrl);
    if (id && ![...near].some(other => other.dataset.mediaUrl === wrap.dataset.mediaUrl)) videos.evict(id);
    wrap.dataset.videoLoading = '';
    wrap.replaceChildren();
  }

  function forgetVideo(wrap) {
    if (!observed.delete(wrap)) return;
    preload.unobserve(wrap);
    playback.unobserve(wrap);
    near.delete(wrap);
    releaseVideo(wrap);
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
  const pendingImageClickTimers = new Set();
  let imageObserver = null;
  let lightboxReturnFocus = null;

  function clear() {
    resetVideos();
    resetImageObserver();
    closeMediaLightbox();
    for (const timerId of pendingImageClickTimers) clearTimeout(timerId);
    pendingImageClickTimers.clear();
    imageCache.clear();
    videos.clear();
    avatars.clear();
  }

  function prune(posts, avatarPaths) {
    const wantedImages = new Set();
    const wantedVideos = new Set();
    for (const post of posts) {
      for (const image of postImageList(post)) wantedImages.add(canonicalImageRequestPath(image.url));
      if (post.video) wantedVideos.add(canonicalVideoRequestPath(post.video.url));
    }
    imageCache.retain(wantedImages);
    videos.retain(wantedVideos);
    avatars.retain(new Set(avatarPaths.map(safeAvatarFilePath).filter(Boolean)));
  }

  function openMediaLightbox(imageSrc, caption, triggerEl) {
    if (!els.mediaLightbox || !els.mediaLightboxImg || !imageSrc) return;
    lightboxReturnFocus = triggerEl || env.document?.activeElement || null;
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
  }

  function closeMediaLightbox() {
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
      if (avatars.has(nextUrl) && !avatars.peek(nextUrl)) return;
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

  async function loadAvatarIntoNode(filePath, container) {
    const epoch = session.epoch();
    if (!client || typeof client.requestFile !== 'function') {
      return;
    }
    try {
      const cached = avatars.peek(filePath);
      const objectUrl = cached || await avatars.load(filePath);
      if (epoch !== session.epoch() || (!cached && !container.isConnected)
          || container.dataset.avatarUrl !== filePath || avatars.peek(filePath) !== objectUrl) {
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
  }

  function cancelPendingImage(container) {
    if (pendingImages.delete(container)) {
      imageObserver.unobserve(container);
    }
    for (const target of [...pendingImages.keys()]) {
      if (container !== target && container.contains?.(target)) {
        pendingImages.delete(target);
        imageObserver?.unobserve(target);
      }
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
    // Native image lazy loading starts after the authenticated blob request.
    if (!imageObserver) {
      imageObserver = new Observer((entries, observer) => {
        if (observer !== imageObserver) return;
        for (const entry of entries) {
          if (!entry.isIntersecting) continue;
          const pending = pendingImages.get(entry.target);
          cancelPendingImage(entry.target);
          if (pending && entry.target.isConnected) {
            pending();
          }
        }
      }, { rootMargin: '320px 0px' });
    }
    pendingImages.set(container, load);
    imageObserver.observe(container);
  }

  function bindPostImageTrigger(trigger, post, objectUrl, burstContainer) {
    let clickTimer = null;
    trigger.addEventListener('click', () => {
      if (clickTimer) return;
      const clickEpoch = session.epoch();
      const timerId = setTimeout(() => {
        clickTimer = null;
        pendingImageClickTimers.delete(timerId);
        if (clickEpoch !== session.epoch() || !session.signedIn() || !trigger.isConnected) return;
        openMediaLightbox(objectUrl, post.body || '', trigger);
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

  async function loadImage(post, container, media = post.image) {
    const epoch = session.epoch();
    const mediaUrl = media && media.url;
    const id = canonicalImageRequestPath(mediaUrl);
    if (!id) {
      container.dataset.imageError = '1';
      container.textContent = t('imageUnavailable');
      return;
    }
    container.dataset.imageError = '';
    try {
      const objectUrl = await imageCache.load(id);
      if (epoch !== session.epoch() || !container.isConnected || container.dataset.mediaUrl !== mediaUrl
          || !hasPost(post.id) || imageCache.peek(id) !== objectUrl) {
        return;
      }
      container.dataset.imageError = '';
      container.textContent = '';
      const trigger = el('button', 'post-image-trigger');
      trigger.type = 'button';
      trigger.setAttribute('aria-label', t('expandImage'));
      const image = el('img', 'post-image');
      image.src = objectUrl;
      image.alt = t('imageAlt');
      image.loading = 'lazy';
      if (media && media.width) {
        image.width = media.width;
      }
      if (media && media.height) {
        image.height = media.height;
      }
      const expandBadge = el('span', 'post-image-expand');
      expandBadge.setAttribute('aria-hidden', 'true');
      const expandIcon = createSvgIcon('M7 14H5v5h5v-2H7v-3zm-2-4h2V7h3V5H5v5zm12 7h-3v2h5v-5h-2v3zM14 5v2h3v3h2V5h-5z', 'post-expand-icon');
      if (expandIcon) expandBadge.append(expandIcon);
      bindPostImageTrigger(trigger, post, objectUrl, container);
      trigger.append(image);
      container.append(trigger);
      if (expandIcon) container.append(expandBadge);
    } catch (error) {
      if (error instanceof SocialSessionError) {
        if (epoch === session.epoch()) {
          session.expire();
        }
        return;
      }
      if (epoch === session.epoch() && container.isConnected && container.dataset.mediaUrl === mediaUrl) {
        container.dataset.imageError = '1';
        container.style.aspectRatio = '';
        container.textContent = t('imageUnavailable');
      }
    }
  }

  function fillImageSetTile(post, imageWrap, tile, image, index, count, objectUrl) {
    const label = t('photoAlt', { index: index + 1, count });
    tile.disabled = false;
    tile.classList.remove('is-loading');
    tile.classList.add('is-loaded');
    tile.removeAttribute('aria-busy');
    tile.dataset.imageError = '';
    const img = el('img', 'post-image');
    img.src = objectUrl;
    img.alt = label;
    img.loading = 'lazy';
    if (Number.isInteger(image.width) && image.width > 0) {
      img.width = image.width;
    }
    if (Number.isInteger(image.height) && image.height > 0) {
      img.height = image.height;
    }
    bindPostImageTrigger(tile, post, objectUrl, imageWrap);
    tile.replaceChildren(img);
    tile.setAttribute('aria-label', t('viewPhoto', { index: index + 1, count }));
    tile.setAttribute('aria-haspopup', 'dialog');
  }

  function failImageSetTile(tile, index, count) {
    const label = t('photoAlt', { index: index + 1, count });
    tile.disabled = true;
    tile.classList.remove('is-loading');
    tile.classList.add('is-error');
    tile.removeAttribute('aria-busy');
    tile.dataset.imageError = '1';
    tile.textContent = t('imageUnavailable');
    tile.setAttribute('aria-label', `${label}, ${t('imageUnavailable')}`);
  }

  async function loadImageSetTile(post, imageWrap, tile, image, index, count, signature) {
    const epoch = session.epoch();
    const id = canonicalImageRequestPath(image && image.url);
    const mediaUrl = image && image.url;
    if (!id) {
      failImageSetTile(tile, index, count);
      return;
    }
    try {
      const objectUrl = await imageCache.load(id);
      if (epoch !== session.epoch() || !tile.isConnected || !imageWrap.isConnected
          || imageWrap.dataset.mediaUrl !== signature || tile.dataset.mediaUrl !== mediaUrl
          || !hasPost(post.id) || imageCache.peek(id) !== objectUrl) {
        return;
      }
      fillImageSetTile(post, imageWrap, tile, image, index, count, objectUrl);
    } catch (error) {
      if (error instanceof SocialSessionError) {
        if (epoch === session.epoch()) {
          session.expire();
        }
        return;
      }
      if (epoch === session.epoch() && tile.isConnected && imageWrap.isConnected
          && imageWrap.dataset.mediaUrl === signature && tile.dataset.mediaUrl === mediaUrl) {
        failImageSetTile(tile, index, count);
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
      grid.append(tile);
      return tile;
    });
    imageWrap.replaceChildren(grid);
    tiles.forEach((tile, index) => {
      const image = images[index];
      queueImage(tile, () => void loadImageSetTile(post, imageWrap, tile, image, index, images.length, signature));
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
        tile.setAttribute('aria-label', `${label}, ${t('imageUnavailable')}`);
        continue;
      }
      const img = tile.querySelector('img.post-image');
      if (img) img.alt = label;
      tile.setAttribute('aria-label', t('viewPhoto', { index: index + 1, count: images.length }));
    }
  }

  function renderVideoArea(post, container) {
    container.replaceChildren();
    container.dataset.videoLoading = '';
    container.style.aspectRatio = '';
    const id = canonicalVideoRequestPath(post.video && post.video.url);
    if (preload && id) {
      observed.set(container, post);
      preload.observe(container);
      playback.observe(container);
      return;
    }
    const cached = videos.peek(id);
    if (cached) {
      appendVideoElement(container, cached, post);
      return;
    }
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

  function showVideoFailure(container, post, retry, playbackFailed) {
    const hadFocus = container.contains(env.document.activeElement);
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
    const epoch = session.epoch();
    const id = canonicalVideoRequestPath(post.video && post.video.url);
    if (!id) {
      showVideoFailure(container, post, () => void loadVideo(post, container), false);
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
      const hadFocus = container.contains(env.document.activeElement);
      appendVideoElement(container, objectUrl, post);
      if (hadFocus) {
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
        showVideoFailure(container, post, () => void loadVideo(post, container), false);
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
        if (imageSet) {
          imageWrap.style.aspectRatio = '';
          queueImageSet(post, imageWrap, images);
        } else {
          const { width, height } = singleImage;
          imageWrap.style.aspectRatio = Number.isInteger(width) && width > 0
            && Number.isInteger(height) && height > 0 ? `${width} / ${height}` : '';
          imageWrap.textContent = t('loading');
          queueImage(imageWrap, () => void loadImage(post, imageWrap, singleImage));
        }
      } else if (imageSet) {
        syncImageSetLabels(imageWrap, images);
      } else {
        const imgEl = imageWrap.querySelector('img.post-image');
        if (imgEl) {
          imgEl.alt = t('imageAlt');
        } else if (imageWrap.dataset.imageError === '1') {
          imageWrap.style.aspectRatio = '';
          imageWrap.textContent = t('imageUnavailable');
        } else if (imageWrap.textContent) {
          imageWrap.textContent = t('loading');
        }
      }
    } else {
      cancelPendingImage(imageWrap);
      imageWrap.hidden = true;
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
    clear, prune, resetVideos, forgetVideo, suspendPlayback, createAvatarNode, syncAvatarNode, syncPostMedia, cancelPendingImage, resetImageObserver,
  };
}
