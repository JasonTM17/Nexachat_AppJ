import { canonicalVideoRequestPath } from './social-media.js';

const idPattern = '[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}';
const postIdPattern = new RegExp(`^${idPattern}$`, 'i');
const clipPath = new RegExp(`^/social/clip/(${idPattern})/?$`, 'i');
const maxClipDuration = 90_000;

const labels = {
  vi: {
    title: 'Video ngắn', close: 'Đóng', next: 'Tiếp theo', previous: 'Trước đó', retry: 'Thử lại',
    share: 'Chia sẻ', original: 'Bài đăng gốc', loading: 'Đang tải video…', empty: 'Chưa có video ngắn.',
    unavailable: 'Video này không còn khả dụng.', failed: 'Chưa phát được video.',
    pageFailed: 'Chưa tải được danh sách video.',
    checkFailed: 'Chưa kiểm tra được video này.', end: 'Bạn đã xem đến cuối danh sách.',
    copied: 'Đã sao chép liên kết.', link: 'Liên kết video', playback: 'Trình phát video ngắn', details: 'Thông tin video',
  },
  en: {
    title: 'Short videos', close: 'Close', next: 'Next', previous: 'Previous', retry: 'Try again',
    share: 'Share', original: 'Original post', loading: 'Loading video…', empty: 'No short videos yet.',
    unavailable: 'This video is no longer available.', failed: 'Could not play this video.',
    pageFailed: 'Could not load the video list.',
    checkFailed: 'Could not check this video.', end: 'You have reached the end of the list.',
    copied: 'Link copied.', link: 'Video link', playback: 'Short-video player', details: 'Video details',
  },
};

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

export function initShortVideos({ document, window, client, openOriginal, onError, beforeOpen }) {
  const byId = (id) => document.getElementById(id);
  const entry = byId('shorts-button');
  const dialog = byId('shorts-dialog');
  if (!entry || !dialog) return { setEnabled() {}, setLanguage() {}, clear() {} };
  const player = byId('shorts-player');
  const previous = byId('shorts-previous');
  const next = byId('shorts-next');
  const share = byId('shorts-share');
  const original = byId('shorts-original');
  const retry = byId('shorts-retry');
  const link = byId('shorts-link');
  const details = byId('shorts-details');
  const closeButton = byId('shorts-close');
  let language = 'vi';
  let enabled = false;
  let active = false;
  let deepLink = clipIdFromPath(window.location.pathname);
  let pending = null;
  let objectUrl = null;
  let clipIds = [];
  let visibleClip = null;
  let cursor = null;
  let canLoadMore = true;
  let index = -1;
  let retryAction = null;
  let message = '';
  let touchStart = null;

  function render() {
    const words = labels[language];
    entry.textContent = words.title;
    entry.hidden = !enabled;
    byId('shorts-title').textContent = words.title;
    byId('shorts-author').textContent = visibleClip?.name ?? '';
    byId('shorts-caption').textContent = visibleClip?.caption ?? '';
    details.hidden = !visibleClip || (!visibleClip.name && !visibleClip.caption);
    details.setAttribute('aria-label', words.details);
    const status = byId('shorts-status');
    status.textContent = words[message] || '';
    status.setAttribute('data-tone', ['loading', 'empty', 'end', 'copied'].includes(message) ? 'info' : 'error');
    player.setAttribute('aria-label', words.playback);
    previous.textContent = words.previous;
    next.textContent = words.next;
    previous.disabled = index <= 0 || Boolean(pending);
    next.disabled = Boolean(pending) || (index + 1 >= clipIds.length && !canLoadMore);
    share.textContent = words.share;
    original.textContent = words.original;
    share.disabled = !visibleClip || Boolean(pending);
    original.disabled = !visibleClip || Boolean(pending);
    closeButton.textContent = words.close;
    retry.textContent = words.retry;
    retry.hidden = !retryAction || Boolean(pending);
    link.setAttribute('aria-label', words.link);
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
  }

  function clearClip() {
    releaseVideo();
    visibleClip = null;
    details.scrollTop = 0;
    link.value = '';
    link.hidden = true;
  }

  function clear(returnFocus = false) {
    pending?.abort();
    pending = null;
    active = false;
    clipIds = [];
    index = -1;
    cursor = null;
    canLoadMore = true;
    retryAction = null;
    message = '';
    clearClip();
    if (dialog.open) dialog.close();
    if (returnFocus && enabled) entry.focus();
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
    }
  }

  function show(position) {
    clearClip();
    index = position;
    const id = clipIds[position];
    const reload = () => show(position);
    void request(async (signal) => {
      const post = await client.request(`/posts/${id}`, { signal });
      const clip = shortVideo(post);
      if (clip?.id !== id || signal.aborted) return null;
      const blob = await client.request(clip.media, { signal, asBlob: true });
      return { clip, blob };
    }, (result) => {
      if (!result) {
        message = 'unavailable';
        return;
      }
      const { clip, blob } = result;
      if (blob.type !== 'video/mp4' || blob.size < 1 || blob.size > 4 * 1024 * 1024) {
        message = 'failed';
        retryAction = reload;
        return;
      }
      objectUrl = window.URL.createObjectURL(blob);
      visibleClip = clip;
      player.muted = true;
      player.src = objectUrl;
      player.hidden = false;
      void player.play().catch(() => {}); // Native controls remain usable if autoplay is blocked.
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

  function loadPage() {
    const params = new URLSearchParams({ media: 'SHORT_VIDEO', limit: '12' });
    if (cursor) params.set('cursor', cursor);
    const position = clipIds.length;
    void request((signal) => client.request(`/posts?${params}`, { signal }), (page) => {
      for (const row of Array.isArray(page?.items) ? page.items : []) {
        const clip = shortVideo(row);
        if (clip && !clipIds.includes(clip.id)) clipIds.push(clip.id);
      }
      const after = typeof page?.nextCursor === 'string' && page.nextCursor !== cursor ? page.nextCursor : null;
      cursor = after;
      canLoadMore = Boolean(after);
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
    }, 'pageFailed', loadPage);
  }

  function open(postId = null) {
    if (!enabled || active) return;
    beforeOpen();
    active = true;
    dialog.showModal();
    closeButton.focus();
    if (!postId) {
      loadPage();
      return;
    }
    clipIds = [postId];
    show(0);
  }

  function step(direction) {
    if (!active || pending) return;
    const target = index + direction;
    if (target >= 0 && target < clipIds.length) show(target);
    else if (direction > 0 && canLoadMore) loadPage();
  }

  entry.addEventListener('click', () => open());
  closeButton.addEventListener('click', () => clear(true));
  previous.addEventListener('click', () => step(-1));
  next.addEventListener('click', () => step(1));
  dialog.addEventListener('cancel', (event) => { event.preventDefault(); clear(true); });
  dialog.addEventListener('keydown', (event) => {
    if (event.target === player || event.target === link || event.target === details
        || !['ArrowUp', 'ArrowDown'].includes(event.key)) return;
    event.preventDefault();
    step(event.key === 'ArrowDown' ? 1 : -1);
  });
  const stage = byId('shorts-stage');
  stage.addEventListener('touchstart', (event) => { touchStart = event.touches[0]?.clientY ?? null; }, { passive: true });
  stage.addEventListener('touchend', (event) => {
    const offset = touchStart === null ? 0 : touchStart - (event.changedTouches[0]?.clientY ?? touchStart);
    touchStart = null;
    if (Math.abs(offset) > 55) step(offset > 0 ? 1 : -1);
  }, { passive: true });
  player.addEventListener('error', () => {
    if (!active || !objectUrl) return;
    releaseVideo();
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
    try {
      if (window.navigator.share) await window.navigator.share({ url });
      else {
        await window.navigator.clipboard.writeText(url);
        if (visibleClip && clipShareUrl(visibleClip.id) === url) { message = 'copied'; render(); }
      }
    } catch (error) {
      if (visibleClip && clipShareUrl(visibleClip.id) === url && error.name !== 'AbortError') {
        link.value = url;
        link.hidden = false;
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
    clear,
  };
}
