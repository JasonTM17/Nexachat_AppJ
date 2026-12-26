import { resolveCopy } from './i18n/registry.js';
import { bindReactionTray } from './reaction-tray.js';
import { addVideoBackdrop } from './social-media.js';
import { clipShareUrl, shortVideo } from './short-video-meta.js';
import { readClipPrefetchPolicy } from './media-data-policy.js';

export { clipShareUrl, shortVideo };

const idPattern = '[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}';
const clipPath = new RegExp(`^/social/clip/(${idPattern})/?$`, 'i');
const swipeDistance = 44;
// Keep only the active clip plus its two adjacent clips (previous/next) in memory.
const maxClipCacheEntries = 3;
const maxClipBlobBytes = 25 * 1024 * 1024;
// Adjacent clips warm only after the active clip starts playing, then after a short idle gap.
const prefetchIdleDelayMs = 200;

const labels = {
  vi: {
    title: 'Video ngắn', close: 'Đóng', next: 'Video tiếp theo', previous: 'Video trước', retry: 'Thử lại',
    forYou: 'Dành cho bạn', followingTab: 'Đang theo dõi', feedTabs: 'Nguồn video ngắn',
    swipeBoth: 'Vuốt lên hoặc xuống để đổi video.',
    swipeNext: 'Vuốt lên để xem video tiếp theo.',
    swipePrevious: 'Vuốt xuống để xem video trước.',
    share: 'Chia sẻ', original: 'Bài đăng gốc', loading: 'Đang tải video…', empty: 'Chưa có video ngắn.',
    emptyFollowing: 'Chưa có video ngắn từ người bạn đang theo dõi.',
    unavailable: 'Video này không còn khả dụng.', failed: 'Chưa phát được video.',
    pageFailed: 'Chưa tải được danh sách video.',
    checkFailed: 'Chưa kiểm tra được video này.', end: 'Bạn đã xem đến cuối danh sách.',
    copied: 'Đã sao chép liên kết.', link: 'Liên kết video', playback: 'Trình phát video ngắn', details: 'Thông tin video',
    muteAction: 'Tắt tiếng', unmuteAction: 'Bật tiếng', more: 'Xem thêm', less: 'Thu gọn',
    like: 'Thích', liked: 'Đã thích',
    follow: 'Theo dõi', following: 'Đang theo dõi',
    followFailed: 'Không cập nhật được trạng thái theo dõi.',
    reactionFailed: 'Không cập nhật được cảm xúc.',
    viewProfile: 'Xem trang cá nhân của {name}',
    playAction: 'Phát video', pauseAction: 'Tạm dừng', seek: 'Tua video',
    openComments: 'Mở bình luận', closeComments: 'Đóng bình luận',
    commentsHeading: 'Bình luận', commentsLoading: 'Đang tải bình luận…',
    commentsEmpty: 'Chưa có bình luận nào. Hãy bình luận đầu tiên!',
    commentsFailed: 'Chưa tải được bình luận.', commentsLoadMore: 'Tải thêm',
    commentPlaceholder: 'Viết bình luận…', commentSend: 'Gửi', commentSending: 'Đang gửi…',
    commentSendFailed: 'Không gửi được bình luận.',
    deleteComment: 'Xóa', commentDeleteFailed: 'Không xóa được bình luận.',
    confirmDeleteComment: 'Xóa bình luận này?',
  },
  en: {
    title: 'Short videos', close: 'Close', next: 'Next video', previous: 'Previous video', retry: 'Try again',
    forYou: 'For you', followingTab: 'Following', feedTabs: 'Short video feed',
    swipeBoth: 'Swipe up or down to change videos.',
    swipeNext: 'Swipe up for the next video.',
    swipePrevious: 'Swipe down for the previous video.',
    share: 'Share', original: 'Original post', loading: 'Loading video…', empty: 'No short videos yet.',
    emptyFollowing: 'No short videos from people you follow yet.',
    unavailable: 'This video is no longer available.', failed: 'Could not play this video.',
    pageFailed: 'Could not load the video list.',
    checkFailed: 'Could not check this video.', end: 'You have reached the end of the list.',
    copied: 'Link copied.', link: 'Video link', playback: 'Short-video player', details: 'Video details',
    muteAction: 'Mute audio', unmuteAction: 'Unmute audio', more: 'Show more', less: 'Show less',
    like: 'Like', liked: 'Liked',
    follow: 'Follow', following: 'Following',
    followFailed: 'Could not update follow status.',
    reactionFailed: 'Could not update reaction.',
    viewProfile: 'View profile for {name}',
    playAction: 'Play video', pauseAction: 'Pause video', seek: 'Seek video',
    openComments: 'Open comments', closeComments: 'Close comments',
    commentsHeading: 'Comments', commentsLoading: 'Loading comments…',
    commentsEmpty: 'No comments yet. Be the first to reply!',
    commentsFailed: 'Could not load comments.', commentsLoadMore: 'Load more',
    commentPlaceholder: 'Write a comment…', commentSend: 'Send', commentSending: 'Sending…',
    commentSendFailed: 'Could not send the comment.',
    deleteComment: 'Delete', commentDeleteFailed: 'Could not delete the comment.',
    confirmDeleteComment: 'Delete this comment?',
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

function abortedRequest() {
  const error = new Error('Aborted');
  error.name = 'AbortError';
  return error;
}

function isUnavailableError(error) {
  return Boolean(error?.unavailable) || [401, 403, 404].includes(error?.status)
    || error?.payload?.error?.code === 'SOCIAL_FEATURE_DISABLED';
}

export function clipIdFromPath(pathname) {
  return typeof pathname === 'string' ? clipPath.exec(pathname)?.[1].toLowerCase() ?? null : null;
}

export function initShortVideos({
  document, window, client, openOriginal, onError, beforeOpen, onReactionsChanged, onCommentsChanged,
  openAuthorProfile, openReport, createAvatarNode, viewerId, getAuthorFollowState, onFollowChanged,
  reactionWrites = new Map(), autoBindTriggers = true, confirmAction,
}) {
  const byId = (id) => document.getElementById(id);
  const entry = byId('shorts-button');
  const navEntry = byId('nav-tab-shorts');
  const dialog = byId('shorts-dialog');
  if (!entry || !dialog) return { setEnabled() {}, setLanguage() {}, clear() {}, openPost() {}, syncAuthorFollow() {} };
  const player = byId('shorts-player');
  const clearBackdrop = addVideoBackdrop(player);
  const stage = byId('shorts-stage');
  const previous = byId('shorts-previous');
  const next = byId('shorts-next');
  const summary = byId('shorts-reactions');
  const burstNode = byId('shorts-burst');
  const likeButton = byId('shorts-like');
  const likeIcon = byId('shorts-like-icon');
  const likeEmoji = byId('shorts-like-emoji');
  const muteButton = byId('shorts-mute');
  const share = byId('shorts-share');
  const original = byId('shorts-original');
  const retry = byId('shorts-retry');
  const link = byId('shorts-link');
  const details = byId('shorts-details');
  const authorButton = byId('shorts-author-button');
  const avatar = byId('shorts-avatar');
  const followButton = byId('shorts-follow');
  const counter = byId('shorts-counter');
  const feedTabs = byId('shorts-feed-tabs');
  const tabForYou = byId('shorts-tab-foryou');
  const tabFollowing = byId('shorts-tab-following');
  const playIndicator = byId('shorts-play-indicator');
  const loadingRing = byId('shorts-loading-ring');
  const progressBar = byId('shorts-progress-bar');
  const progressFill = byId('shorts-progress-fill');
  const timeBadge = byId('shorts-time');
  const captionNode = byId('shorts-caption');
  const captionToggle = byId('shorts-caption-toggle');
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
  let feedMode = 'all';
  let pending = null;
  let pendingIndex = null;
  let queuedDirection = 0;
  let objectUrl = null;
  let clipIds = [];
  // Bounded media pool: id -> { status, controller, promise, detail, blob, objectUrl }.
  // An entry is fetched once, activated without re-downloading, and revoked on eviction.
  const clipCache = new Map();
  let cacheClock = 0;
  let measuredCaptionKey = '';
  const mediaHints = new Map();
  const followStates = new Map();
  const followInFlight = new Set();
  const followFetchInFlight = new Set();
  let sessionGen = 0;
  let visibleClip = null;
  let visibleAuthor = null;
  let visibleReactions = [];
  let clipGeneration = 0;
  let cursor = null;
  let canLoadMore = true;
  let index = -1;
  let retryAction = null;
  let retryRestoreFocus = false;
  let message = '';
  let latestShareAttempt = null;
  let touchStart = null;
  let lastTapAt = 0;
  let burstTimer = null;
  let prefetchTimer = null;
  let prefetchReady = false;

  let captionExpanded = false;

  // Clip comments (and the reaction helpers it imports) load lazily on the
  // first open of the comments drawer; browsing Shorts never pulls the module.
  let clipComments = null;
  let clipCommentsLoad = null;
  let visibleCommentCount = 0;
  const commentsButton = byId('shorts-comments');
  const commentsDrawer = byId('shorts-comments-drawer');
  function renderCommentsButton() {
    const words = resolveCopy(labels, language, 'shortVideos');
    if (!clipComments) {
      // Drawer chrome stays closed until the lazy controller loads.
      dialog.setAttribute?.('data-comments-open', 'false');
      if (commentsDrawer) commentsDrawer.hidden = true;
    }
    if (!commentsButton) return;
    const open = Boolean(clipComments?.isOpen());
    commentsButton.disabled = !visibleClip || Boolean(pending);
    commentsButton.classList?.toggle('is-active', open && Boolean(visibleClip));
    commentsButton.setAttribute('aria-expanded', String(open && Boolean(visibleClip)));
    commentsButton.setAttribute('aria-label', open ? words.closeComments : words.openComments);
    setButtonLabel(commentsButton, String(visibleCommentCount));
  }
  function ensureClipComments() {
    if (clipComments) return Promise.resolve(clipComments);
    if (!clipCommentsLoad) {
      clipCommentsLoad = import('./clip-comments.js').then(({ createClipComments }) => {
        if (!clipComments) {
          clipComments = createClipComments({
            byId, document, window, dialog, client, renderAvatarInto, setButtonLabel, onError, onCommentsChanged, confirmAction,
            language: () => language, copy: () => resolveCopy(labels, language, 'shortVideos'),
            currentClip: () => visibleClip, generation: () => clipGeneration,
            isActive: () => active, isPending: () => Boolean(pending), render,
            openAuthorProfile: openAuthorProfile && ((...args) => {
              if (player && !player.paused) player.pause?.();
              syncPlaybackUi();
              return openAuthorProfile(...args);
            }),
            openReport: typeof openReport === 'function'
              ? (commentId, trigger, onSent) => {
                  if (!active || !visibleClip || !commentId) return undefined;
                  return openReport(commentId, trigger, onSent);
                }
              : undefined,
          });
          clipComments.setClip(visibleCommentCount);
          clipComments.render();
        }
        return clipComments;
      }).catch((error) => {
        clipCommentsLoad = null;
        throw error;
      });
    }
    return clipCommentsLoad;
  }
  const comments = {
    isOpen: () => Boolean(clipComments?.isOpen()),
    ownsTarget: target => Boolean(clipComments?.ownsTarget(target)),
    render() {
      if (clipComments) clipComments.render();
      else renderCommentsButton();
    },
    translate() {
      if (clipComments) clipComments.translate();
      else renderCommentsButton();
    },
    close() { clipComments?.close(); },
    clear() {
      visibleCommentCount = 0;
      if (clipComments) clipComments.clear();
      else renderCommentsButton();
    },
    setClip(count) {
      visibleCommentCount = Number.isInteger(count) && count >= 0 ? count : 0;
      if (clipComments) clipComments.setClip(count);
      else renderCommentsButton();
    },
    discardDraft() {
      if (clipComments) {
        clipComments.discardDraft();
        return;
      }
      const input = byId('shorts-comment-input');
      if (input) input.value = '';
    },
  };
  commentsButton?.addEventListener('click', () => {
    if (clipComments) return;
    void ensureClipComments().then((impl) => {
      impl.render();
      if (!impl.isOpen()) {
        const EventCtor = window?.Event || globalThis.Event;
        commentsButton.dispatchEvent(new EventCtor('click', { bubbles: true }));
      }
    }).catch((error) => { onError?.(error); });
  });

  function renderAvatarInto(container, authorObj, sizeClass = '') {
    if (!container) return;
    const name = authorObj?.displayName || '';
    if (typeof createAvatarNode === 'function' && typeof container.replaceChildren === 'function') {
      if (container.dataset && container.dataset.renderedName === name && container.dataset.renderedUrl === (authorObj?.avatarUrl || '')) {
        return;
      }
      container.replaceChildren(createAvatarNode(authorObj || { displayName: name }, sizeClass));
      if (container.dataset) {
        container.dataset.renderedName = name;
        container.dataset.renderedUrl = authorObj?.avatarUrl || '';
      }
      return;
    }
    container.textContent = authorInitial(name);
  }

  function triggerHeartBurst() {
    if (!burstNode) return;
    if (burstTimer) window.clearTimeout?.(burstTimer);
    burstNode.hidden = true;
    void burstNode.offsetWidth;
    burstNode.hidden = false;
    burstTimer = window.setTimeout?.(() => {
      burstNode.hidden = true;
      burstTimer = null;
    }, 640);
  }

  function canToggleFollow() {
    const me = typeof viewerId === 'function' ? viewerId() : null;
    return Boolean(active && visibleClip && visibleAuthor?.id && me && visibleAuthor.id !== me);
  }

  function ensureAuthorFollowHydrated(authorId) {
    const me = typeof viewerId === 'function' ? viewerId() : null;
    if (!authorId || !me || authorId === me || typeof getAuthorFollowState !== 'function') return;
    if (followStates.has(authorId) || followFetchInFlight.has(authorId)) return;
    const gen = sessionGen;
    followFetchInFlight.add(authorId);
    void Promise.resolve(getAuthorFollowState(authorId))
      .then((following) => {
        if (gen !== sessionGen || !enabled) return;
        if (typeof following === 'boolean' && !followStates.has(authorId)) {
          followStates.set(authorId, following);
          if (active && visibleAuthor?.id === authorId) render();
        }
      })
      .catch(() => {})
      .finally(() => {
        if (gen === sessionGen) followFetchInFlight.delete(authorId);
      });
  }

  function syncPlaybackUi() {
    const hasMedia = Boolean(visibleClip && objectUrl && !player.hidden);
    const paused = hasMedia && Boolean(player.paused);
    stage.setAttribute('data-paused', paused ? 'true' : 'false');
    playIndicator.hidden = !paused || Boolean(pending);
    stage.setAttribute('aria-label', paused ? resolveCopy(labels, language, 'shortVideos').playAction : resolveCopy(labels, language, 'shortVideos').pauseAction);
    progressBar.setAttribute('aria-label', resolveCopy(labels, language, 'shortVideos').seek);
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
      progressBar.setAttribute('aria-valuetext', timeBadge.textContent);
    } else {
      progressBar.hidden = false;
      timeBadge.hidden = true;
    }
  }

  function render() {
    const words = resolveCopy(labels, language, 'shortVideos');
    entry.textContent = words.title;
    entry.hidden = !enabled;
    byId('shorts-title').textContent = words.title;
    if (feedTabs) feedTabs.setAttribute('aria-label', words.feedTabs);
    if (tabForYou) {
      tabForYou.textContent = words.forYou;
      tabForYou.classList?.toggle('is-active', feedMode === 'all');
      tabForYou.setAttribute('aria-selected', String(feedMode === 'all'));
    }
    if (tabFollowing) {
      tabFollowing.textContent = words.followingTab;
      tabFollowing.classList?.toggle('is-active', feedMode === 'following');
      tabFollowing.setAttribute('aria-selected', String(feedMode === 'following'));
    }
    const clipName = visibleClip?.name ?? '';
    byId('shorts-author').textContent = clipName;
    renderAvatarInto(avatar, visibleAuthor || { displayName: clipName });
    if (authorButton) {
      const profileAble = Boolean(visibleAuthor?.id && typeof openAuthorProfile === 'function');
      authorButton.disabled = !profileAble;
      authorButton.setAttribute('aria-label', clipName ? words.viewProfile.replace('{name}', () => clipName) : words.details);
    }
    if (followButton) {
      const showFollow = canToggleFollow();
      const followingAuthor = Boolean(visibleAuthor?.id && followStates.get(visibleAuthor.id));
      const followBusy = Boolean(visibleAuthor?.id && followInFlight.has(visibleAuthor.id));
      followButton.hidden = !showFollow;
      followButton.disabled = !showFollow || Boolean(pending);
      followButton.setAttribute('aria-busy', String(followBusy));
      followButton.setAttribute('aria-pressed', String(followingAuthor));
      followButton.textContent = followingAuthor ? words.following : words.follow;
    }
    const caption = visibleClip?.caption ?? '';
    if (captionNode.textContent !== caption) captionNode.textContent = caption;
    const hasCaption = Boolean(visibleClip?.caption);
    captionNode.hidden = !hasCaption;
    syncCaption();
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
    status.setAttribute('data-tone', ['loading', 'empty', 'emptyFollowing', 'end', 'copied'].includes(message) ? 'info' : 'error');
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
    setButtonLabel(muteButton, userMuted ? words.unmuteAction : words.muteAction);
    muteButton.disabled = !visibleClip || Boolean(pending);
    const counts = visibleReactions.filter(r => r?.count > 0);
    const totalReactions = counts.reduce((sum, r) => sum + Number(r.count || 0), 0);
    const myReaction = counts.find(r => r.mine) || visibleReactions.find(r => r?.mine);
    const liked = Boolean(myReaction);
    const reactBusy = Boolean(visibleClip && reactionWrites.has(visibleClip.id));
    likeButton.disabled = !visibleClip || Boolean(pending) || comments.isOpen();
    likeButton.setAttribute('aria-busy', String(reactBusy));
    likeButton.setAttribute('aria-pressed', String(liked));
    likeButton.setAttribute('aria-label', liked ? words.liked : words.like);
    likeButton.setAttribute('data-emoji', myReaction?.emoji || '👍');
    if (likeIcon && likeEmoji) {
      if (myReaction?.emoji && myReaction.emoji !== '👍') {
        likeIcon.hidden = true;
        likeIcon.setAttribute?.('hidden', '');
        likeEmoji.hidden = false;
        likeEmoji.textContent = myReaction.emoji;
      } else {
        likeIcon.hidden = false;
        likeIcon.removeAttribute?.('hidden');
        likeEmoji.hidden = true;
        likeEmoji.textContent = '';
      }
    }
    setButtonLabel(likeButton, totalReactions > 0 ? String(totalReactions) : words.like);
    summary.hidden = !counts.length || !visibleClip;
    summary.textContent = counts.map(r => r.emoji + ' ' + r.count).join('  ');
    summary.classList?.toggle('is-mine', Boolean(myReaction));
    comments.render();
    const viewerSection = dialog.querySelector?.('.shorts-viewer');
    if (viewerSection) {
      viewerSection.setAttribute('data-empty', String(!visibleClip && !pending && (message === 'empty' || message === 'emptyFollowing')));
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
    if (retryRestoreFocus && !pending) {
      retryRestoreFocus = false;
      const activeEl = document.activeElement;
      const lostFocus = !activeEl || activeEl === document.body || activeEl === document.documentElement
        || activeEl === retry || !dialog.contains?.(activeEl);
      if (lostFocus) {
        if (!retry.hidden) retry.focus?.();
        else if (visibleClip && stage?.tabIndex >= 0) stage.focus?.();
        else closeButton?.focus?.();
      }
    }
  }

  function dropEntry(id) {
    const entry = clipCache.get(id);
    if (!entry) return;
    clipCache.delete(id);
    if (entry.status === 'loading') entry.status = 'cancelled';
    if (entry.controller && !entry.controller.signal.aborted) entry.controller.abort();
    if (entry.objectUrl) {
      const url = entry.objectUrl;
      entry.objectUrl = null;
      window.URL.revokeObjectURL(url);
    }
    entry.blob = null;
  }

  function clearClipCache() {
    for (const id of [...clipCache.keys()]) dropEntry(id);
  }

  function abortPending() {
    const gate = pending;
    pending = null;
    pendingIndex = null;
    if (gate) gate.abort();
  }

  function releaseVideo({ keepEntry = false } = {}) {
    resetPrefetch();
    const activeId = visibleClip?.id;
    const hadUrl = Boolean(objectUrl);
    objectUrl = null;
    player.hidden = true;
    player.setAttribute?.('preload', 'none');
    clearBackdrop();
    if (hadUrl) {
      player.pause?.();
      player.removeAttribute?.('src');
      player.load?.();
    }
    if (activeId && !keepEntry) dropEntry(activeId);
    syncPlaybackUi();
  }

  function clearClip() {
    picker.close();
    if (burstTimer) {
      window.clearTimeout?.(burstTimer);
      burstTimer = null;
    }
    if (burstNode) burstNode.hidden = true;
    releaseVideo();
    clearClipCache();
    visibleClip = null;
    visibleAuthor = null;
    visibleReactions = [];
    comments.clear();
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
    abortPending();
    queuedDirection = 0;
    active = false;
    resumeOnReturn = false;
    clipGeneration += 1;
    comments.discardDraft();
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

  function touchEntry(entry) {
    clipCache.delete(entry.id);
    clipCache.set(entry.id, entry);
    entry.usedAt = ++cacheClock;
  }

  function clipPrefetchPolicy() {
    return readClipPrefetchPolicy({
      navigator: window.navigator,
      matchMedia: typeof window.matchMedia === 'function' ? (query) => window.matchMedia(query) : null,
    });
  }

  function prefetchTargets() {
    if (!visibleClip || index < 0) return [];
    // Constrained networks, low-memory devices and reduced-motion visitors
    // load clips only when the viewer lands on them.
    if (!clipPrefetchPolicy().allow) return [];
    const targets = [];
    for (const direction of [1, -1]) {
      const position = index + direction;
      if (position >= 0 && position < clipIds.length && clipIds[position] !== visibleClip.id) {
        targets.push(clipIds[position]);
      }
    }
    return targets;
  }

  function pruneClipCache() {
    const keep = new Set();
    const visibleId = visibleClip?.id;
    if (visibleId) keep.add(visibleId);
    const targetId = pendingIndex !== null && pendingIndex >= 0 ? clipIds[pendingIndex] : null;
    if (targetId) keep.add(targetId);
    for (const direction of [1, -1]) {
      const position = index + direction;
      if (position >= 0 && position < clipIds.length) keep.add(clipIds[position]);
    }
    for (const id of [...clipCache.keys()]) {
      if (!keep.has(id)) dropEntry(id);
    }
    while (clipCache.size > maxClipCacheEntries) {
      const victim = [...clipCache.values()].find(entry => entry.id !== visibleId && entry.id !== targetId);
      if (!victim) break;
      dropEntry(victim.id);
    }
  }

  function setPrefetchTimer(callback, delay) {
    if (typeof window.setTimeout === 'function') return window.setTimeout(callback, delay);
    return setTimeout(callback, delay);
  }

  function clearPrefetchTimer(timer) {
    if (typeof window.clearTimeout === 'function') window.clearTimeout(timer);
    else clearTimeout(timer);
  }

  function cancelPrefetchTimer() {
    if (prefetchTimer === null) return;
    clearPrefetchTimer(prefetchTimer);
    prefetchTimer = null;
  }

  function resetPrefetch() {
    cancelPrefetchTimer();
    prefetchReady = false;
  }

  function warmAdjacentClips() {
    if (!active || !visibleClip || pending || document.hidden) return;
    if (!clipPrefetchPolicy().allow) return;
    pruneClipCache();
    for (const id of prefetchTargets()) {
      if (clipCache.has(id) || clipCache.size >= maxClipCacheEntries) continue;
      const entry = {
        id, status: 'loading', controller: null, promise: null, detail: null, blob: null, objectUrl: null, usedAt: 0,
      };
      clipCache.set(id, entry);
      touchEntry(entry);
      startEntryLoad(entry);
    }
  }

  function schedulePrefetch() {
    if (prefetchTimer !== null || !prefetchReady) return;
    if (!active || !visibleClip || pending || document.hidden) return;
    if (!clipPrefetchPolicy().allow) return;
    const timer = setPrefetchTimer(() => {
      if (prefetchTimer !== timer) return;
      prefetchTimer = null;
      if (!prefetchReady) return;
      warmAdjacentClips();
    }, prefetchIdleDelayMs);
    prefetchTimer = timer;
  }

  function noteClipReady() {
    if (!active || !visibleClip || !objectUrl || pending) return;
    prefetchReady = true;
    schedulePrefetch();
  }

  function createClipEntry(id) {
    const entry = {
      id, status: 'loading', controller: null, promise: null, detail: null, blob: null, objectUrl: null, usedAt: 0,
    };
    clipCache.set(id, entry);
    touchEntry(entry);
    startEntryLoad(entry);
    return entry;
  }

  function startEntryLoad(entry) {
    const controller = new AbortController();
    const signal = controller.signal;
    entry.controller = controller;
    entry.status = 'loading';
    const id = entry.id;
    const hint = mediaHints.get(id) || null;
    const hintGate = hint ? new AbortController() : null;
    const abortHint = () => hintGate?.abort();
    let hintedMedia;
    if (hintGate) {
      signal.addEventListener('abort', abortHint, { once: true });
      hintedMedia = client.request(hint, { signal: hintGate.signal, asBlob: true });
      // A hinted media failure can arrive before the post says whether this path is current.
      void hintedMedia.catch(() => {});
    }
    entry.promise = (async () => {
      try {
        const rawPost = await client.request(`/posts/${id}`, { signal });
        if (signal.aborted) throw abortedRequest();
        const clip = shortVideo(rawPost);
        if (!clip || clip.id !== id) {
          throw Object.assign(new Error('clip unavailable'), { unavailable: true, silent: true });
        }
        const author = rawPost?.author ? {
          id: rawPost.author.id || null,
          displayName: rawPost.author.displayName || clip.name || '',
          avatarUrl: rawPost.author.avatarUrl || null,
        } : null;
        const reactions = Array.isArray(rawPost?.reactions) ? rawPost.reactions : [];
        const commentCount = Number(rawPost?.commentCount || 0);
        let blob;
        if (clip.media === hint) {
          blob = await hintedMedia;
        } else {
          mediaHints.delete(id);
          abortHint();
          blob = await client.request(clip.media, { signal, asBlob: true });
        }
        if (signal.aborted) throw abortedRequest();
        const mimeType = String(blob?.type || '').split(';')[0].trim().toLowerCase();
        if (mimeType !== 'video/mp4' || blob.size < 1 || blob.size > maxClipBlobBytes) {
          throw Object.assign(new Error('invalid clip media'), { invalidMedia: true });
        }
        entry.detail = { clip, author, reactions, commentCount };
        entry.blob = blob;
        entry.status = 'ready';
        return entry;
      } catch (error) {
        if (clipCache.get(id) === entry) clipCache.delete(id);
        if (entry.status === 'loading') entry.status = 'failed';
        throw error;
      } finally {
        signal.removeEventListener('abort', abortHint);
        abortHint();
      }
    })();
    entry.promise.catch(() => {});
  }

  function activateEntry(entry) {
    resetPrefetch();
    const { clip, author, reactions, commentCount } = entry.detail;
    if (!entry.objectUrl) {
      entry.objectUrl = window.URL.createObjectURL(entry.blob);
      entry.blob = null;
    }
    const targetUrl = entry.objectUrl;
    const switchingSource = player.src !== targetUrl;
    if (objectUrl && switchingSource) player.pause?.();
    objectUrl = targetUrl;
    visibleClip = clip;
    visibleAuthor = author;
    visibleReactions = Array.isArray(reactions) ? reactions : [];
    if (author?.id) ensureAuthorFollowHydrated(author.id);
    comments.setClip(commentCount);
    captionExpanded = false;
    details.scrollTop = 0;
    player.muted = userMuted;
    player.preload = 'auto';
    player.setAttribute?.('preload', 'auto');
    if (switchingSource) {
      clearBackdrop();
      player.src = targetUrl;
    }
    player.hidden = false;
    touchEntry(entry);
    pruneClipCache();
    if (!document.hidden) playVisibleClip();
    else resumeOnReturn = true;
    render();
  }

  function show(position) {
    picker.close();
    // Every clip switch starts a new generation: in-flight reaction/comment
    // requests from the previous clip must not touch the new one, and a
    // half-typed comment draft must not carry over.
    clipGeneration += 1;
    comments.discardDraft();
    clearShare();
    const id = clipIds[position];
    index = position;
    const reload = () => show(position);
    // A new target always supersedes the previous in-flight load.
    abortPending();
    if (!id) return;
    retryAction = null;
    let entry = clipCache.get(id);
    if (entry?.status === 'ready') {
      message = '';
      activateEntry(entry);
      return;
    }
    if (!entry || entry.status !== 'loading') {
      if (entry) clipCache.delete(id);
      entry = createClipEntry(id);
    }
    touchEntry(entry);
    const gate = {
      signal: entry.controller.signal,
      abort() {
        if (clipCache.get(entry.id) === entry) dropEntry(entry.id);
        else if (entry.status === 'loading') {
          entry.status = 'cancelled';
          if (entry.controller && !entry.controller.signal.aborted) entry.controller.abort();
        }
      },
    };
    pending = gate;
    pendingIndex = position;
    message = 'loading';
    pruneClipCache();
    render();
    let activated = false;
    entry.promise.then(() => {
      if (pending !== gate || !active) return;
      pending = null;
      pendingIndex = null;
      message = '';
      activated = true;
      activateEntry(entry);
    }, (error) => {
      if (pending !== gate || !active || gate.signal.aborted) return;
      pending = null;
      pendingIndex = null;
      if (isUnavailableError(error)) {
        clearClip();
        message = 'unavailable';
        retryAction = null;
        if (!error?.silent) onError(error);
      } else if (error?.invalidMedia) {
        message = 'failed';
        retryAction = reload;
      } else {
        message = 'failed';
        retryAction = reload;
        onError(error);
      }
    }).finally(() => {
      if (pending === gate) {
        pending = null;
        pendingIndex = null;
      }
      if (!activated) render();
      if (!pending) {
        const direction = queuedDirection;
        queuedDirection = 0;
        if (!message && direction) step(direction);
      }
    });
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
        const cached = clipCache.get(clip.id);
        if (cached?.detail) cached.detail.clip = current;
        if (post?.author) {
          visibleAuthor = {
            id: post.author.id || visibleAuthor?.id || null,
            displayName: post.author.displayName || current.name || '',
            avatarUrl: post.author.avatarUrl ?? visibleAuthor?.avatarUrl ?? null,
          };
          if (cached?.detail) cached.detail.author = visibleAuthor;
        }
        message = 'end';
      }
    }, 'checkFailed', confirmLastClip);
  }

  const MAX_EMPTY_PAGES = 5;

  function loadPage(stepDirection = 1, emptyPagesSkipped = 0) {
    const params = new URLSearchParams({ media: 'SHORT_VIDEO', limit: '12' });
    if (feedMode === 'following') params.set('following', 'true');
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
        message = feedMode === 'following' ? 'emptyFollowing' : 'empty';
      }
    }, 'pageFailed', () => loadPage(stepDirection, emptyPagesSkipped));
  }

  function open(postId = null, trigger = entry) {
    wheelAt = -Infinity;
    if (!enabled) return;
    if (active) {
      if (postId && clipIdFromPath(`/social/clip/${postId}`)) {
        const normalized = postId.toLowerCase();
        abortPending();
        queuedDirection = 0;
        const existingIndex = clipIds.indexOf(normalized);
        if (existingIndex !== -1) {
          if (existingIndex !== index) show(existingIndex);
        } else {
          deepLinkAnchor = normalized;
          alignedBuffer = [];
          clipIds = [normalized];
          cursor = null;
          canLoadMore = true;
          show(0);
        }
      }
      return;
    }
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
    deepLinkAnchor = postId.toLowerCase();
    alignedBuffer = [];
    clipIds = [deepLinkAnchor];
    show(0);
  }

  function switchFeedMode(nextMode) {
    if (!active || feedMode === nextMode) return;
    abortPending();
    queuedDirection = 0;
    feedMode = nextMode;
    deepLinkAnchor = null;
    alignedBuffer = [];
    clipIds = [];
    mediaHints.clear();
    index = -1;
    cursor = null;
    canLoadMore = true;
    retryAction = null;
    message = '';
    clearClip();
    loadPage();
  }

  function step(direction) {
    if (!active) return;
    if (pending) {
      if (pendingIndex !== null && !deepLinkAnchor) {
        // Advance from the in-flight target so rapid swipes stay responsive:
        // the stale load is aborted and only the latest target is fetched.
        const target = pendingIndex + direction;
        if (target >= 0 && target < clipIds.length) {
          show(target);
        } else if (direction > 0 && target >= clipIds.length && canLoadMore) {
          abortPending();
          loadPage(1);
        }
        return;
      }
      // Page loads keep one queued swipe for when the next page arrives.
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

  let resumeOnReturn = false;

  async function playVisibleClip() {
    if (document.hidden) {
      resumeOnReturn = true;
      return;
    }
    const url = objectUrl;
    try {
      await player.play();
      if (active && objectUrl === url) noteClipReady();
    } catch (error) {
      // Browsers may block sound on the next clip after an asynchronous fetch.
      if (active && objectUrl === url && !document.hidden && !player.muted && error?.name === 'NotAllowedError') {
        userMuted = player.muted = true;
        render();
        try {
          await player.play();
          if (active && objectUrl === url) noteClipReady();
        } catch {
          syncPlaybackUi();
        }
      } else {
        syncPlaybackUi();
      }
    }
  }

  document.addEventListener?.('visibilitychange', () => {
    if (!active || !objectUrl) return;
    if (document.hidden) {
      cancelPrefetchTimer();
      resumeOnReturn = !player.paused;
      player.pause();
    } else {
      schedulePrefetch();
      if (resumeOnReturn) {
        resumeOnReturn = false;
        void playVisibleClip();
      }
    }
  });

  function togglePlay() {
    if (!active || !objectUrl || pending || player.hidden) return;
    if (player.paused) {
      playVisibleClip();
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

  function toggleFollowAuthor() {
    if (!canToggleFollow()) return;
    const targetId = visibleAuthor.id;
    if (followInFlight.has(targetId)) return;
    const gen = sessionGen;
    const requestGen = clipGeneration;
    const nextFollow = !Boolean(followStates.get(targetId));
    if (message === 'followFailed' || message === 'reactionFailed') message = '';
    followInFlight.add(targetId);
    render();
    return (async () => {
      try {
        const res = await client.request(`/authors/${encodeURIComponent(targetId)}/follow`, {
          method: nextFollow ? 'PUT' : 'DELETE',
        });
        if (gen !== sessionGen || !enabled) return;
        const confirmed = typeof res?.following === 'boolean' ? res.following : nextFollow;
        followStates.set(targetId, confirmed);
        onFollowChanged?.(targetId, res || { following: confirmed });
      } catch (error) {
        if (gen === sessionGen && active) {
          if (requestGen === clipGeneration && visibleAuthor?.id === targetId
              && error?.status !== 401 && error?.payload?.error?.code !== 'SOCIAL_FEATURE_DISABLED') {
            message = 'followFailed';
          }
          onError(error);
        }
      } finally {
        if (gen === sessionGen) {
          followInFlight.delete(targetId);
          if (active) render();
        }
      }
    })();
  }

  if (autoBindTriggers) {
    entry.addEventListener('click', () => open());
    navEntry?.addEventListener('click', () => open(null, navEntry));
  }
  closeButton.addEventListener('click', () => clear(true));
  previous.addEventListener('click', () => step(-1));
  next.addEventListener('click', () => step(1));
  muteButton.addEventListener('click', () => toggleMute());
  tabForYou?.addEventListener('click', () => switchFeedMode('all'));
  tabFollowing?.addEventListener('click', () => switchFeedMode('following'));
  feedTabs?.addEventListener('keydown', (event) => {
    if (!active || !['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
    event.preventDefault();
    const nextMode = event.key === 'Home'
      ? 'all'
      : event.key === 'End'
        ? 'following'
        : (feedMode === 'all' ? 'following' : 'all');
    const nextTab = nextMode === 'following' ? tabFollowing : tabForYou;
    nextTab?.focus?.();
    switchFeedMode(nextMode);
  });
  authorButton?.addEventListener('click', () => {
    if (!active || !visibleAuthor?.id || typeof openAuthorProfile !== 'function') return;
    if (player && !player.paused) player.pause?.();
    syncPlaybackUi();
    void openAuthorProfile(visibleAuthor.id, visibleAuthor.displayName || visibleClip?.name || '', authorButton);
  });
  followButton?.addEventListener('click', () => void toggleFollowAuthor());
  const picker = bindReactionTray({
    quickLike: likeButton, doc: document, anchor: stage, host: dialog, pane: dialog, language: () => language,
    enabled: () => active && visibleClip && !pending && !reactionWrites.has(visibleClip.id) && !comments.isOpen(),
    reactions: () => visibleReactions,
    onOpen: () => { touchStart = null; },
    choose: (emoji) => void reactToClip(emoji),
  });

  async function reactToClip(emoji, { addOnly = false } = {}) {
    const clip = visibleClip;
    if (!clip || pending || reactionWrites.has(clip.id) || !active) return;
    const reqSessionGen = sessionGen;
    const requestGen = clipGeneration;
    const existing = visibleReactions.find((r) => r && r.emoji === emoji);
    const liked = Boolean(existing && existing.mine);
    if (addOnly && liked) return;
    if (message === 'followFailed' || message === 'reactionFailed') message = '';
    const token = Symbol();
    reactionWrites.set(clip.id, token);
    render();
    try {
      const res = await client.request(`/posts/${encodeURIComponent(clip.id)}/reactions/${encodeURIComponent(emoji)}`, {
        method: liked ? 'DELETE' : 'PUT',
      });
      if (reqSessionGen === sessionGen && enabled && res && Array.isArray(res.reactions)) {
        onReactionsChanged?.(clip.id, res.reactions);
        const cached = clipCache.get(clip.id);
        if (cached?.detail) cached.detail.reactions = res.reactions;
        if (active && requestGen === clipGeneration && visibleClip?.id === clip.id) {
          visibleReactions = res.reactions;
        }
      }
    } catch (error) {
      if (reqSessionGen === sessionGen && active) {
        if (requestGen === clipGeneration && visibleClip?.id === clip.id
            && error?.status !== 401 && error?.payload?.error?.code !== 'SOCIAL_FEATURE_DISABLED') {
          message = 'reactionFailed';
        }
        onError(error);
      }
    } finally {
      if (reactionWrites.get(clip.id) === token) reactionWrites.delete(clip.id);
      if (reqSessionGen === sessionGen && active) render();
    }
  }
  function syncCaption(force = false) {
    // Reading scrollHeight forces layout. Re-measure only when the caption,
    // expansion state or language changes, or a resize asks for a fresh pass.
    const key = `${language}\u0000${captionExpanded}\u0000${visibleClip?.caption ?? ''}`;
    if (!force && key === measuredCaptionKey) return;
    measuredCaptionKey = key;
    details.setAttribute('data-expanded', String(captionExpanded));
    captionToggle.setAttribute('aria-expanded', String(captionExpanded));
    captionToggle.textContent = captionExpanded ? resolveCopy(labels, language, 'shortVideos').less : resolveCopy(labels, language, 'shortVideos').more;
    // Measure both full lines before reserving space for the localized action.
    captionNode.removeAttribute?.('data-more');
    captionToggle.hidden = !visibleClip?.caption ||
      (!captionExpanded && captionNode.scrollHeight <= captionNode.clientHeight + 1);
    if (!captionExpanded && !captionToggle.hidden) captionNode.setAttribute('data-more', captionToggle.textContent);
    if (captionToggle.hidden) {
      captionNode.removeAttribute?.('role');
      captionNode.removeAttribute?.('aria-expanded');
      captionNode.removeAttribute?.('tabindex');
      details.removeAttribute?.('tabindex');
    } else {
      captionNode.setAttribute('role', 'button');
      captionNode.setAttribute('aria-expanded', String(captionExpanded));
      captionNode.setAttribute('tabindex', '0');
      details.setAttribute('tabindex', '0');
    }
    if (!captionExpanded) captionNode.scrollTop = 0;
  }
  if (typeof ResizeObserver === 'function') new ResizeObserver(() => syncCaption(true)).observe(captionNode);
  const toggleCaption = () => {
    if (!visibleClip?.caption || captionToggle.hidden) return;
    captionExpanded = !captionExpanded;
    syncCaption(true);
  };
  captionToggle.addEventListener('click', (event) => {
    event?.stopPropagation?.();
    toggleCaption();
  });
  captionNode.addEventListener('click', (event) => {
    event?.stopPropagation?.();
    toggleCaption();
  });
  captionNode.addEventListener('keydown', (event) => {
    if (event.key !== 'Enter' && event.key !== ' ') return;
    event.preventDefault();
    event.stopPropagation?.();
    toggleCaption();
  });
  details.addEventListener('keydown', (event) => {
    if (event.target !== details || !visibleClip?.caption) return;
    if (event.key !== 'Enter' && event.key !== ' ') return;
    event.preventDefault();
    event.stopPropagation?.();
    toggleCaption();
  });
  stage.addEventListener('click', (event) => {
    if (event.target?.closest?.('button, a, input, #shorts-progress-bar')) return;
    togglePlay();
  });
  stage.addEventListener('dblclick', (event) => {
    if (event.target?.closest?.('button, a, input, #shorts-progress-bar')) return;
    if (!active || !objectUrl || pending || player.hidden || !visibleClip) return;
    triggerHeartBurst();
    void reactToClip('❤️', { addOnly: true });
  });
  // A trackpad gesture emits many wheel events. Advance once until inertia settles.
  let wheelAt = -Infinity;
  let wheelDistance = 0;
  let wheelConsumed = false;
  stage.addEventListener('wheel', (event) => {
    if (!active || comments.isOpen() || event.ctrlKey || Math.abs(event.deltaX) >= Math.abs(event.deltaY)) return;
    if (event.target?.closest?.('#shorts-details') && captionExpanded && details.scrollHeight > details.clientHeight + 2) return;
    event.preventDefault();
    const elapsed = event.timeStamp - wheelAt;
    // Ignore the inertia tail but let a deliberate reverse gesture take effect.
    const reversed = Math.sign(event.deltaY) !== Math.sign(wheelDistance);
    if (elapsed > 180 || (reversed && (elapsed > 60 || Math.abs(event.deltaY) >= 45))) {
      wheelDistance = 0;
      wheelConsumed = false;
    }
    wheelAt = event.timeStamp;
    wheelDistance += event.deltaY * (event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? 100 : 1);
    if (!wheelConsumed && Math.abs(wheelDistance) >= 40) {
      wheelConsumed = true;
      step(Math.sign(wheelDistance));
    }
  }, { passive: false });

  function seek(event) {
    if (pending || !objectUrl) return;
    const duration = Number(player.duration);
    if (!Number.isFinite(duration) || duration <= 0) return;
    const rect = progressBar.getBoundingClientRect?.();
    if (!rect || rect.width <= 0) return;
    const ratio = Math.max(0, Math.min(1, (event.clientX - rect.left) / rect.width));
    player.currentTime = ratio * duration;
    syncPlaybackUi();
  }
  progressBar.addEventListener('click', (event) => {
    event.stopPropagation?.();
    seek(event);
  });
  progressBar.addEventListener('pointerdown', (event) => {
    if (!event.isPrimary || event.button !== 0) return;
    event.stopPropagation?.();
    progressBar.setAttribute('data-scrubbing', 'true');
    progressBar.setPointerCapture?.(event.pointerId);
    seek(event);
  });
  progressBar.addEventListener('pointermove', (event) => {
    if (progressBar.hasPointerCapture?.(event.pointerId)) seek(event);
  });
  const endScrub = () => progressBar.setAttribute('data-scrubbing', 'false');
  progressBar.addEventListener('pointerup', endScrub);
  progressBar.addEventListener('pointercancel', endScrub);
  progressBar.addEventListener('keydown', (event) => {
    if (!objectUrl || pending || !Number.isFinite(player.duration)) return;
    const positions = {
      ArrowLeft: player.currentTime - 5, ArrowDown: player.currentTime - 5,
      ArrowRight: player.currentTime + 5, ArrowUp: player.currentTime + 5,
      Home: 0, End: player.duration,
    };
    if (!Object.hasOwn(positions, event.key)) return;
    event.preventDefault();
    event.stopPropagation();
    player.currentTime = Math.min(player.duration, Math.max(0, positions[event.key]));
    syncPlaybackUi();
  });
  dialog.addEventListener('cancel', (event) => {
    event.preventDefault();
    if (comments.isOpen() && visibleClip) {
      comments.close();
      return;
    }
    clear(true);
  });
  dialog.addEventListener('keydown', (event) => {
    // After repeated Escape presses the browser may deliver a non-cancelable
    // dialog cancel. Handle the nested sheet first and leave Back to cancel.
    if (event.key === 'Escape' && !event.isComposing && (comments.isOpen() || event.repeat)) {
      event.preventDefault();
      event.stopPropagation();
      if (comments.isOpen()) comments.close();
      return;
    }
    const inCommentsOrInput = Boolean(
      event.target?.closest?.('input, textarea, select, [contenteditable], #shorts-comments-drawer')
      || ['INPUT', 'TEXTAREA', 'SELECT'].includes(event.target?.tagName)
      || comments.ownsTarget(event.target),
    );
    if (event.key === 'm' || event.key === 'M') {
      if (!inCommentsOrInput && event.target !== link) {
        event.preventDefault();
        toggleMute();
      }
      return;
    }
    if ((event.key === ' ' || event.key === 'k' || event.key === 'K')
        && !event.target?.closest?.('button, input, textarea, select, a, #shorts-caption, #shorts-details')) {
      event.preventDefault();
      togglePlay();
      return;
    }
    if (inCommentsOrInput || event.target === player || event.target === link || event.target === details
        || !['ArrowUp', 'ArrowDown'].includes(event.key)) return;
    event.preventDefault();
    // Auto-repeat must not skip several clips unpredictably while keys are held.
    if (event.repeat) return;
    step(event.key === 'ArrowDown' ? 1 : -1);
  });
  // A second touch may land on the caption or controls outside the player.
  dialog.addEventListener('touchstart', (event) => {
    if (event.touches.length > 1) touchStart = null;
  }, { capture: true, passive: true });
  stage.addEventListener('touchstart', (event) => {
    if (event.target?.closest?.('#shorts-progress-bar')) {
      touchStart = null;
      return;
    }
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
    if (Math.abs(dy) > swipeDistance && Math.abs(dy) > Math.abs(dx)) {
      lastTapAt = 0;
      step(dy < 0 ? 1 : -1);
      return;
    }
    if (Math.abs(dx) < 12 && Math.abs(dy) < 12 && !event.target?.closest?.('button, a, input, #shorts-progress-bar')) {
      const now = Date.now();
      if (now - lastTapAt <= 280) {
        lastTapAt = 0;
        if (active && objectUrl && !pending && !player.hidden && visibleClip) {
          triggerHeartBurst();
          void reactToClip('❤️', { addOnly: true });
        }
      } else {
        lastTapAt = now;
      }
    }
  }, { passive: true });
  player.addEventListener('volumechange', () => {
    if (active && objectUrl) {
      userMuted = player.muted;
      render();
    }
  });
  player.addEventListener('play', syncPlaybackUi);
  player.addEventListener('playing', () => { syncPlaybackUi(); noteClipReady(); });
  player.addEventListener('pause', syncPlaybackUi);
  player.addEventListener('loadeddata', () => { syncPlaybackUi(); noteClipReady(); });
  player.addEventListener('canplay', () => { syncPlaybackUi(); noteClipReady(); });
  player.addEventListener('loadedmetadata', syncPlaybackUi);
  player.addEventListener('timeupdate', syncPlaybackUi);
  player.addEventListener('error', () => {
    if (!active || !objectUrl) return;
    const playerHadFocus = document.activeElement === player || Boolean(stage?.contains?.(document.activeElement));
    releaseVideo();
    if (pending) return;
    message = 'failed';
    retryAction = () => show(index);
    if (playerHadFocus) retryRestoreFocus = true;
    render();
  });
  retry.addEventListener('click', () => {
    if (!retryAction) return;
    const hadFocus = document.activeElement === retry;
    if (hadFocus) {
      retryRestoreFocus = true;
      closeButton?.focus?.();
    }
    retryAction();
  });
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
      if (!value) {
        sessionGen += 1;
        followStates.clear();
        followInFlight.clear();
        followFetchInFlight.clear();
      }
      if (value === enabled) return;
      enabled = value;
      if (!enabled) {
        deepLink = clipIdFromPath(window.location.pathname);
        userMuted = true;
        feedMode = 'all';
        clear();
      }
      render();
      if (enabled && deepLink) {
        const id = deepLink;
        deepLink = null;
        open(id);
      }
    },
    setLanguage(value) {
      language = value;
      picker.close();
      picker.describe();
      comments.translate();
      render();
    },
    pause() { if (player && !player.paused) player.pause?.(); },
    openPost: open,
    syncAuthorFollow(authorId, following) {
      if (!enabled || !authorId || typeof following !== 'boolean') return;
      followStates.set(authorId, following);
      if (active && visibleAuthor?.id === authorId) render();
    },
    clear,
  };
}
