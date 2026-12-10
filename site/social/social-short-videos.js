import { canonicalVideoRequestPath } from './social-media.js';

const idPattern = '[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}';
const postIdPattern = new RegExp(`^${idPattern}$`, 'i');
const clipPath = new RegExp(`^/social/clip/(${idPattern})/?$`, 'i');
const maxClipDuration = 90_000;
const swipeDistance = 55;

const labels = {
  vi: {
    title: 'Video ngắn', close: 'Đóng', next: 'Video tiếp theo', previous: 'Video trước', retry: 'Thử lại',
    swipeBoth: 'Vuốt lên hoặc xuống để đổi video.',
    swipeNext: 'Vuốt lên để xem video tiếp theo.',
    swipePrevious: 'Vuốt xuống để xem video trước.',
    share: 'Chia sẻ', original: 'Bài đăng gốc', loading: 'Đang tải video…', empty: 'Chưa có video ngắn.',
    unavailable: 'Video này không còn khả dụng.', failed: 'Chưa phát được video.',
    pageFailed: 'Chưa tải được danh sách video.',
    checkFailed: 'Chưa kiểm tra được video này.', end: 'Bạn đã xem đến cuối danh sách.',
    copied: 'Đã sao chép liên kết.', link: 'Liên kết video', playback: 'Trình phát video ngắn', details: 'Thông tin video',
    muteAction: 'Tắt tiếng', unmuteAction: 'Bật tiếng', soundOn: 'Đang bật', soundOff: 'Tắt tiếng',
    playAction: 'Phát video', pauseAction: 'Tạm dừng',
    heartAction: 'Thả tim video', unheartAction: 'Bỏ thích video',
  },
  en: {
    title: 'Short videos', close: 'Close', next: 'Next video', previous: 'Previous video', retry: 'Try again',
    swipeBoth: 'Swipe up or down to change videos.',
    swipeNext: 'Swipe up for the next video.',
    swipePrevious: 'Swipe down for the previous video.',
    share: 'Share', original: 'Original post', loading: 'Loading video…', empty: 'No short videos yet.',
    unavailable: 'This video is no longer available.', failed: 'Could not play this video.',
    pageFailed: 'Could not load the video list.',
    checkFailed: 'Could not check this video.', end: 'You have reached the end of the list.',
    copied: 'Link copied.', link: 'Video link', playback: 'Short-video player', details: 'Video details',
    muteAction: 'Mute audio', unmuteAction: 'Unmute audio', soundOn: 'Sound', soundOff: 'Muted',
    playAction: 'Play video', pauseAction: 'Pause video',
    heartAction: 'Like video', unheartAction: 'Unlike video',
  },
};

function setButtonLabel(button, text) {
  if (!button) return;
  const label = button.querySelector?.('.shorts-btn-label');
  if (label) label.textContent = text;
  else button.textContent = text;
}

function authorInitial(name) {
  const trimmed = typeof name === 'string' ? name.trim() : '';
  return trimmed ? trimmed.charAt(0).toUpperCase() : 'N';
}

function formatDuration(seconds) {
  if (!Number.isFinite(seconds) || seconds < 0) return '0:00';
  const whole = Math.floor(seconds);
  const mins = Math.floor(whole / 60);
  const secs = whole % 60;
  return `${mins}:${secs < 10 ? '0' : ''}${secs}`;
}

export function clipIdFromPath(pathname) {
  return typeof pathname === 'string' ? clipPath.exec(pathname)?.[1].toLowerCase() ?? null : null;
}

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

export function initShortVideos({ document, window, client, openOriginal, onError, beforeOpen, onReactionsChanged }) {
  const byId = (id) => document.getElementById(id);
  const entry = byId('shorts-button');
  const navEntry = byId('nav-tab-shorts');
  const dialog = byId('shorts-dialog');
  if (!entry || !dialog) return { setEnabled() {}, setLanguage() {}, clear() {} };
  const player = byId('shorts-player');
  const stage = byId('shorts-stage');
  const previous = byId('shorts-previous');
  const next = byId('shorts-next');
  const heartButton = byId('shorts-heart');
  const muteButton = byId('shorts-mute');
  const share = byId('shorts-share');
  const original = byId('shorts-original');
  const retry = byId('shorts-retry');
  const link = byId('shorts-link');
  const details = byId('shorts-details');
  const avatar = byId('shorts-avatar');
  const counter = byId('shorts-counter');
  const playIndicator = byId('shorts-play-indicator');
  const loadingRing = byId('shorts-loading-ring');
  const progressBar = byId('shorts-progress-bar');
  const progressFill = byId('shorts-progress-fill');
  const timeBadge = byId('shorts-time');
  const captionNode = byId('shorts-caption');
  const closeButton = byId('shorts-close');
  const hint = byId('shorts-swipe-hint');
  let language = 'vi';
  let enabled = false;
  let active = false;
  let opener = null;
  let deepLink = clipIdFromPath(window.location.pathname);
  let deepLinkAnchor = null;
  let alignedBuffer = [];
  let userMuted = true;
  let pending = null;
  let queuedDirection = 0;
  let objectUrl = null;
  let clipIds = [];
  const mediaHints = new Map();
  let visibleClip = null;
  let visibleReactions = [];
  let heartPending = false;
  let cursor = null;
  let canLoadMore = true;
  let index = -1;
  let retryAction = null;
  let message = '';
  let latestShareAttempt = null;
  let touchStart = null;

  let captionExpanded = false;

  function syncPlaybackUi() {
    const hasMedia = Boolean(visibleClip && objectUrl && !player.hidden);
    const paused = hasMedia && Boolean(player.paused);
    stage.setAttribute('data-paused', paused ? 'true' : 'false');
    playIndicator.hidden = !paused;
    loadingRing.hidden = !pending;
    if (!hasMedia) {
      progressBar.hidden = true;
      if (progressFill?.style) progressFill.style.width = '0%';
      progressBar.setAttribute('aria-valuenow', '0');
      timeBadge.textContent = '';
      timeBadge.hidden = true;
      return;
    }
    const duration = Number(player.duration);
    const current = Number(player.currentTime);
    if (Number.isFinite(duration) && duration > 0 && Number.isFinite(current)) {
      const pct = Math.max(0, Math.min(100, (current / duration) * 100));
      progressBar.hidden = false;
      progressBar.setAttribute('aria-valuenow', String(Math.round(pct)));
      if (progressFill?.style) progressFill.style.width = `${pct.toFixed(2)}%`;
      timeBadge.textContent = `${formatDuration(current)} / ${formatDuration(duration)}`;
      timeBadge.hidden = false;
    } else {
      progressBar.hidden = false;
      timeBadge.hidden = true;
    }
  }

  function render() {
    const words = labels[language];
    entry.textContent = words.title;
    entry.hidden = !enabled;
    byId('shorts-title').textContent = words.title;
    const clipName = visibleClip?.name ?? '';
    byId('shorts-author').textContent = clipName;
    avatar.textContent = authorInitial(clipName);
    captionNode.textContent = visibleClip?.caption ?? '';
    details.setAttribute('data-expanded', captionExpanded ? 'true' : 'false');
    details.hidden = !visibleClip || (!visibleClip.name && !visibleClip.caption);
    details.setAttribute('aria-label', words.details);
    const totalCount = clipIds.length;
    if (visibleClip && index >= 0 && totalCount > 0) {
      counter.textContent = `${index + 1} / ${totalCount}`;
      counter.hidden = false;
    } else {
      counter.textContent = '';
      counter.hidden = true;
    }
    const status = byId('shorts-status');
    status.textContent = words[message] || '';
    status.setAttribute('data-tone', ['loading', 'empty', 'end', 'copied'].includes(message) ? 'info' : 'error');
    status.setAttribute('data-kind', message || 'idle');
    stage.setAttribute('aria-busy', String(Boolean(pending)));
    player.setAttribute('aria-label', words.playback);
    const hasPrevious = index > 0;
    const hasNext = index + 1 < clipIds.length || canLoadMore;
    previous.setAttribute('aria-label', words.previous);
    previous.title = words.previous;
    next.setAttribute('aria-label', words.next);
    next.title = words.next;
    previous.disabled = !hasPrevious || Boolean(pending);
    next.disabled = !hasNext || Boolean(pending);
    hint.hidden = !visibleClip || (!hasPrevious && !hasNext);
    hint.textContent = hasNext && hasPrevious ? words.swipeBoth
      : hasNext ? words.swipeNext : words.swipePrevious;
    muteButton.setAttribute('data-muted', userMuted ? 'true' : 'false');
    muteButton.setAttribute('aria-label', userMuted ? words.unmuteAction : words.muteAction);
    muteButton.setAttribute('aria-pressed', String(!userMuted));
    setButtonLabel(muteButton, userMuted ? words.soundOff : words.soundOn);
    muteButton.disabled = !visibleClip || Boolean(pending);
    if (heartButton) {
      const heart = visibleReactions.find((r) => r && r.emoji === '❤️');
      const liked = Boolean(heart && heart.mine);
      const count = Number(heart?.count || 0);
      heartButton.disabled = !visibleClip || Boolean(pending) || heartPending;
      heartButton.classList?.toggle('is-liked', liked);
      heartButton.setAttribute('aria-pressed', String(liked));
      heartButton.setAttribute('aria-label', liked ? words.unheartAction : words.heartAction);
      setButtonLabel(heartButton, String(count));
    }
    const viewerSection = dialog.querySelector?.('.shorts-viewer');
    if (viewerSection) {
      viewerSection.setAttribute('data-empty', String(!visibleClip && !pending && message === 'empty'));
    }
    setButtonLabel(share, words.share);
    setButtonLabel(original, words.original);
    share.setAttribute('aria-label', words.share);
    original.setAttribute('aria-label', words.original);
    share.disabled = !visibleClip || Boolean(pending);
    original.disabled = !visibleClip || Boolean(pending);
    setButtonLabel(closeButton, words.close);
    closeButton.setAttribute('aria-label', words.close);
    closeButton.title = words.close;
    retry.textContent = words.retry;
    retry.hidden = !retryAction || Boolean(pending);
    link.setAttribute('aria-label', words.link);
    syncPlaybackUi();
  }

  function releaseVideo() {
    const previousUrl = objectUrl;
    objectUrl = null;
    player.hidden = true;
    if (previousUrl) {
      player.pause();
      player.removeAttribute('src');
      player.load();
      window.URL.revokeObjectURL(previousUrl);
    }
    syncPlaybackUi();
  }

  function clearClip() {
    releaseVideo();
    visibleClip = null;
    visibleReactions = [];
    heartPending = false;
    captionExpanded = false;
    details.scrollTop = 0;
    clearShare();
  }

  function clearShare() {
    latestShareAttempt = null;
    link.value = '';
    link.hidden = true;
  }

  function clear(returnFocus = false) {
    pending?.abort();
    pending = null;
    queuedDirection = 0;
    active = false;
    deepLinkAnchor = null;
    alignedBuffer = [];
    clipIds = [];
    mediaHints.clear();
    index = -1;
    cursor = null;
    canLoadMore = true;
    retryAction = null;
    message = '';
    touchStart = null;
    clearClip();
    if (dialog.open) dialog.close();
    if (returnFocus && enabled) {
      opener?.focus();
      if (document.activeElement !== opener) (opener === navEntry ? entry : navEntry)?.focus();
    }
    opener = null;
    render();
  }

  async function request(load, onSuccess, failureMessage, retryLoad) {
    if (!active || pending) return;
    const gate = new AbortController();
    pending = gate;
    retryAction = null;
    message = 'loading';
    render();
    try {
      const result = await load(gate.signal);
      if (pending !== gate || !active) return;
      pending = null;
      message = '';
      onSuccess(result);
    } catch (error) {
      if ((pending && pending !== gate) || !active || gate.signal.aborted) return;
      pending = null;
      if ([401, 403, 404].includes(error.status) || error.payload?.error?.code === 'SOCIAL_FEATURE_DISABLED') {
        clearClip();
        message = 'unavailable';
        retryAction = null;
      } else {
        message = failureMessage;
        retryAction = retryLoad;
      }
      onError(error);
    } finally {
      if (pending === gate) pending = null;
      render();
      if (!pending) {
        const direction = queuedDirection;
        queuedDirection = 0;
        if (!message && direction) step(direction);
      }
    }
  }

  async function loadClip(id, signal) {
    const post = client.request(`/posts/${id}`, { signal });
    const hint = mediaHints.get(id);
    const hintGate = hint ? new AbortController() : null;
    const abortHint = () => hintGate?.abort();
    let hintedMedia;
    if (hintGate) {
      signal.addEventListener('abort', abortHint, { once: true });
      hintedMedia = client.request(hint, { signal: hintGate.signal, asBlob: true });
      // A hinted media failure can arrive before the post says whether this path is current.
      void hintedMedia.catch(() => {});
    }
    try {
      const rawPost = await post;
      const clip = shortVideo(rawPost);
      if (signal.aborted || clip?.id !== id) return null;
      const reactions = Array.isArray(rawPost?.reactions) ? rawPost.reactions : [];
      if (clip.media === hint) return { clip, reactions, blob: await hintedMedia };

      mediaHints.delete(id);
      abortHint();
      const blob = await client.request(clip.media, { signal, asBlob: true });
      return { clip, reactions, blob };
    } finally {
      signal.removeEventListener('abort', abortHint);
      abortHint();
    }
  }

  function show(position) {
    clearShare();
    index = position;
    const id = clipIds[position];
    const reload = () => show(position);
    void request((signal) => loadClip(id, signal), (result) => {
      if (!result) {
        clearClip();
        message = 'unavailable';
        return;
      }
      const { clip, reactions, blob } = result;
      if (blob.type !== 'video/mp4' || blob.size < 1 || blob.size > 4 * 1024 * 1024) {
        message = 'failed';
        retryAction = reload;
        return;
      }
      const previousUrl = objectUrl;
      objectUrl = window.URL.createObjectURL(blob);
      visibleClip = clip;
      visibleReactions = Array.isArray(reactions) ? reactions : [];
      captionExpanded = false;
      details.scrollTop = 0;
      player.muted = userMuted;
      player.src = objectUrl;
      player.hidden = false;
      if (previousUrl) window.URL.revokeObjectURL(previousUrl);
      void player.play().catch(() => { syncPlaybackUi(); });
      syncPlaybackUi();
    }, 'failed', reload);
  }

  function confirmLastClip() {
    const clip = visibleClip;
    if (!clip) return;
    void request((signal) => client.request(`/posts/${clip.id}`, { signal }), (post) => {
      const current = shortVideo(post);
      if (current?.id !== clip.id || current.media !== clip.media) {
        clearClip();
        message = 'unavailable';
      } else if (!objectUrl) {
        message = 'failed';
        retryAction = () => show(index);
      } else {
        visibleClip = current;
        message = 'end';
      }
    }, 'checkFailed', confirmLastClip);
  }

  const MAX_EMPTY_PAGES = 5;

  function loadPage(stepDirection = 1, emptyPagesSkipped = 0) {
    const params = new URLSearchParams({ media: 'SHORT_VIDEO', limit: '12' });
    if (cursor) params.set('cursor', cursor);
    const position = clipIds.length;
    void request((signal) => client.request(`/posts?${params}`, { signal }), (page) => {
      const pageRows = [];
      for (const row of Array.isArray(page?.items) ? page.items : []) {
        const clip = shortVideo(row);
        if (clip && !pageRows.includes(clip.id)) {
          pageRows.push(clip.id);
          if (!mediaHints.has(clip.id)) mediaHints.set(clip.id, clip.media);
        }
      }
      const after = typeof page?.nextCursor === 'string' && page.nextCursor !== cursor ? page.nextCursor : null;
      cursor = after;
      canLoadMore = Boolean(after);

      if (deepLinkAnchor) {
        for (const id of pageRows) {
          if (!alignedBuffer.includes(id)) alignedBuffer.push(id);
        }
        const anchorIndex = alignedBuffer.indexOf(deepLinkAnchor);
        if (anchorIndex !== -1) {
          clipIds = alignedBuffer.slice();
          index = anchorIndex;
          deepLinkAnchor = null;
          alignedBuffer = [];
          const nextPos = index + stepDirection;
          if (nextPos >= 0 && nextPos < clipIds.length) show(nextPos);
          else if (stepDirection > 0 && canLoadMore) loadPage(1);
          else confirmLastClip();
          return;
        }
        if (canLoadMore && alignedBuffer.length < 60) {
          // Wait until the requested deep-link clip is located in chronological order before stepping.
          loadPage(stepDirection);
          return;
        }
        const fallbackAnchor = deepLinkAnchor;
        deepLinkAnchor = null;
        clipIds = [fallbackAnchor, ...alignedBuffer.filter((id) => id !== fallbackAnchor)];
        alignedBuffer = [];
        index = 0;
        const fallbackNext = index + stepDirection;
        if (fallbackNext >= 0 && fallbackNext < clipIds.length) show(fallbackNext);
        else confirmLastClip();
        return;
      }

      if (pageRows.length === 0 && canLoadMore && emptyPagesSkipped < MAX_EMPTY_PAGES) {
        loadPage(stepDirection, emptyPagesSkipped + 1);
        return;
      }

      for (const id of pageRows) {
        if (!clipIds.includes(id)) clipIds.push(id);
      }
      if (position < clipIds.length) {
        show(position);
      } else if (!canLoadMore && index >= 0) {
        if (visibleClip) confirmLastClip();
        else show(index);
      } else if (retryAction) {
        message = 'failed';
      } else if (!visibleClip) {
        message = 'empty';
      }
    }, 'pageFailed', () => loadPage(stepDirection, emptyPagesSkipped));
  }

  function open(postId = null, trigger = entry) {
    if (!enabled || active) return;
    beforeOpen();
    active = true;
    opener = trigger;
    dialog.showModal();
    closeButton.focus();
    if (!postId) {
      deepLinkAnchor = null;
      alignedBuffer = [];
      loadPage();
      return;
    }
    deepLinkAnchor = postId;
    alignedBuffer = [];
    clipIds = [postId];
    show(0);
  }

  function step(direction) {
    if (!active) return;
    if (pending) {
      // Keep one swipe or keyboard direction while the visible clip is being replaced.
      if (visibleClip) queuedDirection = direction;
      return;
    }
    const target = index + direction;
    if (deepLinkAnchor) {
      if (direction > 0 && canLoadMore) loadPage(direction);
      return;
    }
    if (target >= 0 && target < clipIds.length) show(target);
    else if (direction > 0 && canLoadMore) loadPage(direction);
  }

  function togglePlay() {
    if (!active || !objectUrl || pending || player.hidden) return;
    if (player.paused) {
      void player.play().catch(() => {});
    } else {
      player.pause();
    }
    syncPlaybackUi();
  }

  function toggleMute() {
    if (!active || !objectUrl || pending) return;
    userMuted = !userMuted;
    player.muted = userMuted;
    render();
  }

  entry.addEventListener('click', () => open());
  navEntry?.addEventListener('click', () => open(null, navEntry));
  closeButton.addEventListener('click', () => clear(true));
  previous.addEventListener('click', () => step(-1));
  next.addEventListener('click', () => step(1));
  muteButton.addEventListener('click', () => toggleMute());
  heartButton?.addEventListener('click', async () => {
    const clip = visibleClip;
    if (!clip || pending || heartPending || !active) return;
    const existing = visibleReactions.find((r) => r && r.emoji === '❤️');
    const liked = Boolean(existing && existing.mine);
    heartPending = true;
    render();
    try {
      const res = await client.request(`/posts/${encodeURIComponent(clip.id)}/reactions/${encodeURIComponent('❤️')}`, {
        method: liked ? 'DELETE' : 'PUT',
      });
      if (active && visibleClip?.id === clip.id && res && Array.isArray(res.reactions)) {
        visibleReactions = res.reactions;
        onReactionsChanged?.(clip.id, res.reactions);
      }
    } catch (error) {
      if (active) onError(error);
    } finally {
      heartPending = false;
      render();
    }
  });
  captionNode.addEventListener('click', () => {
    if (!visibleClip?.caption) return;
    captionExpanded = !captionExpanded;
    details.setAttribute('data-expanded', captionExpanded ? 'true' : 'false');
  });
  stage.addEventListener('click', (event) => {
    if (event.target?.closest?.('button, a, input, #shorts-progress-bar')) return;
    togglePlay();
  });
  progressBar.addEventListener('click', (event) => {
    event.stopPropagation?.();
    const duration = Number(player.duration);
    if (!Number.isFinite(duration) || duration <= 0) return;
    const rect = progressBar.getBoundingClientRect?.();
    if (!rect || rect.width <= 0) return;
    const ratio = Math.max(0, Math.min(1, (event.clientX - rect.left) / rect.width));
    player.currentTime = ratio * duration;
    syncPlaybackUi();
  });
  dialog.addEventListener('cancel', (event) => { event.preventDefault(); clear(true); });
  dialog.addEventListener('keydown', (event) => {
    if (event.key === 'm' || event.key === 'M') {
      if (event.target !== link) {
        event.preventDefault();
        toggleMute();
      }
      return;
    }
    if ((event.key === ' ' || event.key === 'k' || event.key === 'K')
        && !event.target?.closest?.('button, input, a')) {
      event.preventDefault();
      togglePlay();
      return;
    }
    if (event.target === player || event.target === link || event.target === details
        || !['ArrowUp', 'ArrowDown'].includes(event.key)) return;
    event.preventDefault();
    step(event.key === 'ArrowDown' ? 1 : -1);
  });
  // A second touch may land on the caption or controls outside the player.
  dialog.addEventListener('touchstart', (event) => {
    if (event.touches.length > 1) touchStart = null;
  }, { capture: true, passive: true });
  stage.addEventListener('touchstart', (event) => {
    const touch = event.touches.length === 1 ? event.touches[0] : null;
    touchStart = touch ? { id: touch.identifier, x: touch.clientX, y: touch.clientY } : null;
  }, { passive: true });
  stage.addEventListener('touchcancel', () => { touchStart = null; }, { passive: true });
  stage.addEventListener('touchend', (event) => {
    const start = touchStart;
    touchStart = null;
    if (!start || event.touches.length !== 0) return;
    const touch = Array.from(event.changedTouches).find((item) => item.identifier === start.id);
    if (!touch) return;
    const dx = touch.clientX - start.x;
    const dy = touch.clientY - start.y;
    if (Math.abs(dy) > swipeDistance && Math.abs(dy) > Math.abs(dx)) step(dy < 0 ? 1 : -1);
  }, { passive: true });
  player.addEventListener('volumechange', () => {
    if (active && objectUrl) {
      userMuted = player.muted;
      render();
    }
  });
  player.addEventListener('play', syncPlaybackUi);
  player.addEventListener('playing', syncPlaybackUi);
  player.addEventListener('pause', syncPlaybackUi);
  player.addEventListener('loadedmetadata', syncPlaybackUi);
  player.addEventListener('timeupdate', syncPlaybackUi);
  player.addEventListener('error', () => {
    if (!active || !objectUrl) return;
    releaseVideo();
    if (pending) return;
    message = 'failed';
    retryAction = () => show(index);
    render();
  });
  retry.addEventListener('click', () => retryAction?.());
  original.addEventListener('click', () => {
    const id = visibleClip?.id;
    if (id) { clear(true); openOriginal(id); }
  });
  share.addEventListener('click', async () => {
    const url = clipShareUrl(visibleClip?.id);
    if (!url) return;
    const attempt = Symbol();
    latestShareAttempt = attempt;
    const focusedElement = document.activeElement;
    try {
      if (window.navigator.share) await window.navigator.share({ url });
      else {
        await window.navigator.clipboard.writeText(url);
        if (latestShareAttempt === attempt) { message = 'copied'; render(); }
      }
    } catch (error) {
      if (latestShareAttempt !== attempt || error?.name === 'AbortError') return;
      link.value = url;
      link.hidden = false;
      if (document.activeElement === focusedElement) {
        link.focus();
        link.select();
      }
    }
  });

  return {
    setEnabled(value) {
      if (value === enabled) return;
      enabled = value;
      if (!enabled) {
        deepLink = clipIdFromPath(window.location.pathname);
        userMuted = true;
        clear();
      }
      render();
      if (enabled && deepLink) {
        const id = deepLink;
        deepLink = null;
        open(id);
      }
    },
    setLanguage(value) { language = value; render(); },
    pause() { if (player && !player.paused) player.pause?.(); },
    clear,
  };
}
