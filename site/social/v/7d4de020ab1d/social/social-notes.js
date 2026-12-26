import { resolveCopy } from './i18n/registry.js';
import { SocialSessionError } from './social-client.js';
import { ALLOWED_IMAGE_MIME_TYPES } from './social-media.js';

const noteLimit = 80;
const noteCodeUnitLimit = 1024;
const replyLimit = 10_000;
const refreshInterval = 30_000;
const requestTimeout = 15_000;
const oneHour = 3_600_000;
const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const noteImageWidths = new Set([320, 640, 960]);
const noteCardImageWidth = 320;
const noteDialogImageWidth = 640;
const noteImageUrlPattern = /^\/api\/(?:v1|social\/v1)\/notes\/([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})\/image$/i;
const noteImageBasePattern = /^\/notes\/([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})\/image(?:\?v=(\d+))?$/;
const segmenter = typeof Intl.Segmenter === 'function'
  ? new Intl.Segmenter(undefined, { granularity: 'grapheme' })
  : null;

const labels = {
  vi: {
    heading: 'Ghi chú 24 giờ', write: 'Viết ghi chú', edit: 'Sửa ghi chú',
    everyone: 'Mọi người', friends: 'Bạn bè', closeFriends: 'Bạn thân',
    loading: 'Đang tải ghi chú…', empty: 'Chưa có ghi chú đang hoạt động.',
    loadError: 'Chưa tải được ghi chú. Hãy thử lại.', retry: 'Thử lại',
    replyTo: 'Trả lời riêng cho {name}', viewFrom: 'Xem ghi chú của {name}', yourNote: 'Ghi chú của bạn',
    noteText: 'Nội dung ghi chú', audience: 'Ai có thể xem?', replyText: 'Tin nhắn',
    remaining: 'Còn {value} giờ', oneLine: 'Nhập ghi chú trên một dòng.',
    noteLimit: 'Tối đa 80 ký tự.', published: 'Ghi chú đã được lưu.',
    friendsAudience: 'Những người lưu bạn trong danh bạ và được bạn lưu lại.',
    everyoneAudience: 'Người dùng NexaChat đã đăng nhập có thể xem ghi chú này.',
    closeFriendsAudience: 'Những người bạn đã đánh dấu là Bạn thân trong ứng dụng NexaChat.',
    legacyAudience: 'Ghi chú này vẫn dành cho Bạn thân. Hãy chọn người xem để lưu.',
    newExpiry: 'Ghi chú tự hết hạn sau 24 giờ.', keepExpiry: 'Bản sửa giữ thời hạn ban đầu.',
    replyHint: 'Tin nhắn được gửi riêng cho tác giả trong chat NexaChat.',
    viewHint: 'Chỉ bạn bè đã lưu nhau trong danh bạ mới có thể trả lời riêng.',
    save: 'Lưu ghi chú', send: 'Gửi riêng', cancel: 'Hủy', close: 'Đóng', remove: 'Gỡ ghi chú',
    confirmRemove: 'Gỡ ghi chú này?',
    removed: 'Đã gỡ ghi chú.', sent: 'Đã gửi trong chat riêng với {name}.',
    unavailable: 'Ghi chú đã hết hạn hoặc bạn không còn quyền xem.',
    conflict: 'Ghi chú đã thay đổi. Hãy mở lại ghi chú trước khi sửa.',
    retryLoad: 'Cần kiểm tra lại ghi chú trước khi tiếp tục.',
    encrypted: 'Cuộc trò chuyện này yêu cầu mã hóa đầu cuối. Hãy mở app Android để gửi.',
    tooMany: 'Vui lòng đợi một chút rồi thử lại.',
    saveError: 'Chưa xác nhận được thay đổi. Hãy thử lại.',
    replyError: 'Chưa xác nhận được tin nhắn. Hãy thử lại.',
    report: 'Báo cáo ghi chú', reported: 'Đã gửi báo cáo.',
    moderated: 'Ghi chú của bạn đã bị ẩn sau khi kiểm duyệt. Bạn có thể gỡ ghi chú này.',
  },
  en: {
    heading: '24-hour notes', write: 'Write a note', edit: 'Edit note',
    everyone: 'Everyone', friends: 'Friends', closeFriends: 'Close friends',
    loading: 'Loading notes…', empty: 'No active notes yet.',
    loadError: 'Could not load notes. Try again.', retry: 'Try again',
    replyTo: 'Reply privately to {name}', viewFrom: 'View note from {name}', yourNote: 'Your note',
    noteText: 'Note text', audience: 'Who can see this?', replyText: 'Message',
    remaining: '{value}h left', oneLine: 'Write your note on one line.',
    noteLimit: 'Up to 80 characters.', published: 'Note saved.',
    friendsAudience: 'People who have added you and whom you have added to contacts.',
    everyoneAudience: 'Signed-in NexaChat users can see this note.',
    closeFriendsAudience: 'People you marked as close friends in the NexaChat app.',
    legacyAudience: 'This note is still shared with Close friends. Choose an audience to save.',
    newExpiry: 'Your note expires after 24 hours.', keepExpiry: 'An edit keeps the original expiry.',
    replyHint: 'Your message goes to the author in a private NexaChat chat.',
    viewHint: 'Only friends who have added each other can reply privately.',
    save: 'Save note', send: 'Send privately', cancel: 'Cancel', close: 'Close', remove: 'Remove note',
    confirmRemove: 'Remove this note?',
    removed: 'Note removed.', sent: 'Sent in a private chat with {name}.',
    unavailable: 'This note expired or is no longer available to you.',
    conflict: 'The note changed. Open it again before editing.',
    retryLoad: 'Refresh notes before you continue.',
    encrypted: 'This chat requires end-to-end encryption. Open the Android app to send.',
    tooMany: 'Wait a moment and try again.',
    saveError: 'Could not confirm the change. Try again.',
    replyError: 'Could not confirm delivery. Try again.',
    report: 'Report note', reported: 'Report sent.',
    moderated: 'Your note is hidden after moderation. You can remove it.',
  },
};

export function countNoteCharacters(text) {
  return segmenter ? [...segmenter.segment(text)].length : Array.from(String(text ?? '')).length;
}

// Note photos are served by an authenticated endpoint. Only the canonical
// same-origin path for this note is accepted; callers fetch it as a blob and
// render an object URL instead of putting the URL in an <img src>. The
// optional `?w=` width is stripped from the stable base path and re-applied
// per display slot (card vs dialog) by noteImageVariantPath; `?v=` is kept.
function readNoteImageQuery(query) {
  const params = new Map();
  if (!query) return params;
  for (const part of query.split('&')) {
    const pair = part.split('=');
    if (pair.length !== 2) return null;
    const [key, value] = pair;
    if ((key !== 'v' && key !== 'w') || !/^\d+$/.test(value) || params.has(key)) return null;
    params.set(key, value);
  }
  return params;
}

function parseNoteImageUrl(imageUrl, noteId) {
  if (typeof imageUrl !== 'string' || typeof noteId !== 'string' || !uuid.test(noteId)) {
    return null;
  }
  const queryIndex = imageUrl.indexOf('?');
  const path = queryIndex < 0 ? imageUrl : imageUrl.slice(0, queryIndex);
  const query = queryIndex < 0 ? '' : imageUrl.slice(queryIndex + 1);
  const match = noteImageUrlPattern.exec(path);
  if (!match || match[1].toLowerCase() !== noteId.toLowerCase()) {
    return null;
  }
  const params = readNoteImageQuery(query);
  if (!params) return null;
  return {
    noteId: noteId.toLowerCase(),
    version: params.get('v') ?? null,
    width: params.get('w') ?? null,
  };
}

export function noteImageRequestPath(imageUrl, noteId) {
  const parsed = parseNoteImageUrl(imageUrl, noteId);
  if (!parsed) return null;
  return '/notes/' + encodeURIComponent(parsed.noteId) + '/image'
    + (parsed.version ? '?v=' + parsed.version : '');
}

export function noteImageVariantPath(imagePath, width) {
  if (typeof imagePath !== 'string' || !noteImageWidths.has(width)) {
    return null;
  }
  const match = noteImageBasePattern.exec(imagePath);
  if (!match) return null;
  return imagePath + (match[2] ? '&' : '?') + 'w=' + width;
}

export function readNotesSnapshot(payload, requestStartedAt, now) {
  const serverNow = Date.parse(payload?.serverNow);
  if (!Number.isFinite(serverNow) || !Array.isArray(payload?.notes)) {
    throw new TypeError('Invalid Notes snapshot');
  }
  const readNote = (note, own) => {
    if (!uuid.test(note?.id) || typeof note.text !== 'string'
        || typeof note.displayName !== 'string') {
      return null;
    }
    // Use request-start time so a slow response never extends access.
    const deadline = requestStartedAt + (Date.parse(note.expiresAt) - serverNow);
    if (!Number.isFinite(deadline) || deadline <= now) return null;
    if (!own && note.moderationHidden === true) return null;
    const audience = own ? note.audience : undefined;
    if (own && !['EVERYONE', 'FRIENDS', 'CLOSE_FRIENDS'].includes(audience)) return null;
    const revision = own ? note.revision : undefined;
    if (own && (!Number.isSafeInteger(revision) || revision < 1)) return null;
    const imagePath = noteImageRequestPath(note.imageUrl, note.id);
    return { id: note.id, text: note.text, displayName: note.displayName,
      avatarUrl: typeof note.avatarUrl === 'string' && note.avatarUrl ? note.avatarUrl : null,
      imagePath, deadline, audience, revision,
      canReply: !own && note.canReply === true, moderationHidden: own && note.moderationHidden === true,
      reportVersion: !own && typeof note.reportVersion === 'string' && uuid.test(note.reportVersion)
        ? note.reportVersion : null };
  };
  return {
    own: readNote(payload.own, true),
    notes: payload.notes.map((note) => readNote(note, false)).filter(Boolean),
  };
}

function errorCode(error) {
  return error?.payload?.error?.code;
}

// The only source of peers' note content is the current session's last
// authorized snapshot and its expiry on the browser's monotonic clock.
export function initSocialNotes({ document, window, client, makeAvatar, makeId, sessionExpired,
  socialDisabled, reportNote, url, confirmAction, onHydrated = null, autoRefreshPaused = null }) {
  const byId = (id) => document.getElementById(id);
  const panel = byId('notes-panel');
  const list = byId('notes-list');
  const status = byId('notes-status');
  const compose = byId('notes-compose');
  const retry = byId('notes-retry');
  const dialog = byId('note-dialog');
  const dialogStatus = byId('note-dialog-status');
  const reload = byId('note-reload');
  const input = byId('note-input');
  const quote = byId('note-quote');
  const audience = byId('note-audience');
  const cancel = byId('note-cancel');
  const remove = byId('note-remove');
  const report = byId('note-report');
  const submit = byId('note-submit');
  const now = () => performance.now();
  const URLImpl = url || window?.URL || globalThis.URL;
  const canRenderPhotos = typeof URLImpl?.createObjectURL === 'function';
  let lang = 'vi';
  let enabled = false;
  let foreground = !document.hidden;
  let state = 'loading';
  let hydratedNotified = false;
  let notice = null;
  let own = null;
  let notes = [];
  let expiryTimer = null;
  let refreshTimer = null;
  let pendingRead = null;
  let draft = null;
  let photoEpoch = 0;
  let photoObserver = null;
  let quotePhotoPath = '';
  let quotePhotoUpgradeFailed = '';
  const photoCache = new Map();
  const pendingPhotos = new Map();

  function t(key, values = {}) {
    const dict = resolveCopy(labels, lang, 'notes');
  let result = dict?.[key] ?? labels.en?.[key] ?? labels.vi?.[key] ?? key;
    for (const [name, value] of Object.entries(values)) {
      result = result.replaceAll('{' + name + '}', () => String(value));
    }
    return result;
  }

  function message(element, key, info = false, values) {
    element.textContent = key ? t(key, values) : '';
    element.classList.toggle('info', info);
  }

  function node(tag, className, text) {
    const element = document.createElement(tag);
    if (className) element.className = className;
    if (text !== undefined) element.textContent = text;
    return element;
  }

  function live(note) {
    return note && note.deadline > now();
  }

  // The composer select lives in static markup; adding Close friends here
  // keeps the content lane's diff out of index.html. The server contract
  // already accepts CLOSE_FRIENDS in SaveRequest.audience.
  let closeFriendsOption = byId('note-close-friends-option');
  if (!closeFriendsOption) {
    closeFriendsOption = node('option');
    closeFriendsOption.value = 'CLOSE_FRIENDS';
    closeFriendsOption.id = 'note-close-friends-option';
    audience.append(closeFriendsOption);
  }

  function resetPhotoQueue() {
    photoObserver?.disconnect();
    photoObserver = null;
    pendingPhotos.clear();
  }

  function clearQuotePhoto() {
    quotePhotoPath = '';
    quotePhotoUpgradeFailed = '';
    quote.classList.remove('has-photo');
    quote.removeAttribute('data-image-path');
    quote.removeAttribute('data-image-error');
  }

  function revokeNotePhotos() {
    photoEpoch += 1;
    resetPhotoQueue();
    for (const entry of photoCache.values()) {
      if (entry.objectUrl) URLImpl?.revokeObjectURL?.(entry.objectUrl);
    }
    photoCache.clear();
  }

  function pruneNotePhotos() {
    if (!photoCache.size) return;
    const wanted = new Set();
    if (live(own) && own.imagePath) wanted.add(own.imagePath);
    for (const note of notes) {
      if (live(note) && note.imagePath) wanted.add(note.imagePath);
    }
    if (quotePhotoPath) wanted.add(quotePhotoPath);
    for (const [requestPath, entry] of photoCache) {
      // Keep every cached width for a still-wanted note image (card 320 and
      // dialog 640) and revoke entries for replaced or expired images.
      if (wanted.has(entry.basePath)) continue;
      if (entry.objectUrl) URLImpl?.revokeObjectURL?.(entry.objectUrl);
      photoCache.delete(requestPath);
    }
  }

  function acquireNotePhoto(basePath, width) {
    const requestPath = noteImageVariantPath(basePath, width);
    if (!requestPath || !canRenderPhotos) return null;
    const existing = photoCache.get(requestPath);
    if (existing) return existing;
    const epoch = photoEpoch;
    const entry = { basePath, requestPath, promise: null, objectUrl: null };
    entry.promise = client.request(requestPath, { asBlob: true })
      .then((blob) => {
        if (epoch !== photoEpoch) throw new Error('stale note photo');
        if (!ALLOWED_IMAGE_MIME_TYPES.has(blob.type)) throw new Error('unsupported note image type');
        if (photoCache.get(requestPath) !== entry) throw new Error('stale note photo request');
        entry.objectUrl = URLImpl.createObjectURL(blob);
        return entry.objectUrl;
      })
      .catch((error) => {
        if (photoCache.get(requestPath) === entry) photoCache.delete(requestPath);
        throw error;
      });
    photoCache.set(requestPath, entry);
    return entry;
  }

  async function runNotePhotoLoad(slot, basePath, width, onLoad, onFail) {
    const epoch = photoEpoch;
    const entry = acquireNotePhoto(basePath, width);
    if (!entry) return;
    try {
      const objectUrl = entry.objectUrl || (entry.promise ? await entry.promise : null);
      if (!objectUrl || epoch !== photoEpoch || !slot.isConnected || slot.dataset.imagePath !== basePath) {
        return;
      }
      onLoad(objectUrl);
    } catch (error) {
      if (epoch !== photoEpoch || !slot.isConnected || slot.dataset.imagePath !== basePath) return;
      if (handleAuthError(error)) return;
      onFail(error);
    }
  }

  function queueNotePhoto(slot, note, width, onLoad, onFail) {
    const path = note?.imagePath;
    if (!path || !canRenderPhotos || !live(note)) return;
    const requestPath = noteImageVariantPath(path, width);
    if (!requestPath) return;
    slot.dataset.imagePath = path;
    const cached = photoCache.get(requestPath);
    if (cached && cached.objectUrl) {
      onLoad(cached.objectUrl);
      return;
    }
    const start = () => void runNotePhotoLoad(slot, path, width, onLoad, onFail);
    const Observer = window?.IntersectionObserver;
    if (typeof Observer !== 'function') {
      start();
      return;
    }
    if (!photoObserver) {
      photoObserver = new Observer((entries, observer) => {
        if (observer !== photoObserver) return;
        for (const entry of entries) {
          if (!entry.isIntersecting) continue;
          const pending = pendingPhotos.get(entry.target);
          pendingPhotos.delete(entry.target);
          observer.unobserve(entry.target);
          if (pending && entry.target.isConnected) pending();
        }
      }, { rootMargin: '160px 0px' });
    }
    pendingPhotos.set(slot, start);
    photoObserver.observe(slot);
  }

  function renderQuote(viewed) {
    if (!viewed) {
      clearQuotePhoto();
      quote.textContent = '';
      return;
    }
    const path = viewed.imagePath && canRenderPhotos ? viewed.imagePath : '';
    if (!path) {
      clearQuotePhoto();
      quote.textContent = viewed.text;
      return;
    }
    if (quotePhotoPath !== path) quotePhotoUpgradeFailed = '';
    quotePhotoPath = path;
    if (quote.dataset.imageError === path) {
      quote.classList.remove('has-photo');
      quote.textContent = viewed.text;
      return;
    }
    const text = node('span', 'note-quote-text', viewed.text);
    const layer = node('span', 'note-photo-layer');
    layer.setAttribute('aria-hidden', 'true');
    const img = node('img', 'note-photo');
    img.alt = '';
    img.decoding = 'async';
    img.addEventListener('error', () => {
      quote.dataset.imageError = path;
      layer.remove();
      quote.classList.remove('has-photo');
    });
    layer.append(img);
    quote.classList.add('has-photo');
    quote.dataset.imagePath = path;
    quote.replaceChildren(layer, text);
    const smallRequest = noteImageVariantPath(path, noteCardImageWidth);
    const cachedSmall = smallRequest ? photoCache.get(smallRequest) : null;
    if (cachedSmall && cachedSmall.objectUrl) {
      // The quote reuses the card's cached small variant immediately, then
      // the dialog preview upgrades to the larger variant in the background.
      img.src = cachedSmall.objectUrl;
      if (!quotePhotoUpgradeFailed) {
        void runNotePhotoLoad(quote, path, noteDialogImageWidth, (objectUrl) => {
          if (quote.dataset.imagePath !== path || !layer.isConnected) return;
          img.src = objectUrl;
        }, () => {
          if (quote.dataset.imagePath !== path) return;
          quotePhotoUpgradeFailed = path;
        });
      }
      return;
    }
    const largeRequest = noteImageVariantPath(path, noteDialogImageWidth);
    const cachedLarge = largeRequest ? photoCache.get(largeRequest) : null;
    if (cachedLarge && cachedLarge.objectUrl) {
      img.src = cachedLarge.objectUrl;
      return;
    }
    void runNotePhotoLoad(quote, path, noteDialogImageWidth, (objectUrl) => {
      if (quote.dataset.imagePath !== path) return;
      img.src = objectUrl;
    }, () => {
      if (quote.dataset.imagePath !== path) return;
      quote.dataset.imageError = path;
      layer.remove();
      quote.classList.remove('has-photo');
    });
  }

  function noteCard(note, isOwn) {
    const button = node('button', isOwn ? 'note-card note-card-own' : 'note-card');
    button.type = 'button';
    button.dataset.noteId = note.id;
    const name = isOwn ? t('yourNote') : note.displayName;
    const avatar = makeAvatar({
      displayName: note.displayName,
      avatarUrl: note.avatarUrl || null,
    }, 'avatar-sm');
    avatar.setAttribute('aria-hidden', 'true');
    const detail = node('span', 'note-person-detail');
    const remaining = t('remaining', { value: Math.ceil((note.deadline - now()) / oneHour) });
    const audienceKey = note.audience === 'EVERYONE' ? 'everyone'
      : note.audience === 'CLOSE_FRIENDS' ? 'closeFriends' : 'friends';
    const metadata = isOwn ? t(audienceKey) + ' · ' + remaining : remaining;
    detail.append(node('strong', '', name), node('span', 'muted note-meta', metadata));
    const person = node('span', 'note-person');
    person.append(avatar, detail);
    let photoTask = null;
    if (note.imagePath && canRenderPhotos && live(note)) {
      const layer = node('span', 'note-photo-layer');
      layer.setAttribute('aria-hidden', 'true');
      const img = node('img', 'note-photo');
      img.alt = '';
      img.decoding = 'async';
      img.loading = 'lazy';
      img.addEventListener('error', () => {
        layer.remove();
        button.classList.remove('has-photo');
      });
      layer.append(img);
      button.append(layer);
      photoTask = {
        slot: layer,
        note,
        activate(objectUrl) {
          img.src = objectUrl;
          button.classList.add('has-photo');
        },
        fail() {
          layer.remove();
          button.classList.remove('has-photo');
        },
      };
    }
    const action = isOwn ? t('edit') : t(note.canReply ? 'replyTo' : 'viewFrom', { name });
    button.append(person, node('span', 'note-body', note.text), node('span', 'sr-only', action));
    button.addEventListener('click', () => {
      if (live(note)) open(isOwn ? 'edit' : note.canReply ? 'reply' : 'view', note);
      else expireNotes();
    });
    return { card: button, photoTask };
  }

  function render() {
    // Keep the previous footprint while a fresh snapshot is pending. Never
    // retain private card contents just to keep the feed from moving.
    panel.hidden = !enabled || state === 'disabled' || (!foreground && !panel.style?.blockSize);
    const ready = !panel.hidden && state === 'ready';
    const focusedId = document.activeElement?.dataset?.noteId;
    const scroll = list.scrollLeft;
    resetPhotoQueue();
    pruneNotePhotos();
    const cards = [];
    const photoTasks = [];
    const addCard = (note, isOwn) => {
      const { card, photoTask } = noteCard(note, isOwn);
      cards.push(card);
      if (photoTask) photoTasks.push(photoTask);
    };
    if (ready) {
      if (live(own)) addCard(own, true);
      for (const note of notes.filter(live)) addCard(note, false);
    }
    list.replaceChildren(...cards);
    for (const task of photoTasks) {
      queueNotePhoto(task.slot, task.note, noteCardImageWidth, task.activate, task.fail);
    }
    byId('notes-heading').textContent = t('heading');
    compose.textContent = t(live(own) ? 'edit' : 'write');
    compose.disabled = !ready;
    retry.textContent = t('retry');
    retry.hidden = panel.hidden || state !== 'error';
    if (panel.hidden) {
      message(status);
    } else if (notice) {
      message(status, notice.key, true, notice.values);
    } else {
      const stateLabels = { error: 'loadError', loading: 'loading' };
      message(status, stateLabels[state] || (cards.length === 0 ? 'empty' : ''), state !== 'error');
    }
    // Restore scrolling only after clearing the loading label. A forced
    // layout with both the cards and status can introduce a page scrollbar.
    if (panel.style && (!enabled || state !== 'loading')) panel.style.blockSize = '';
    list.scrollLeft = scroll;
    if (focusedId && ready && !draft) {
      (cards.find((card) => card.dataset.noteId === focusedId) || compose).focus();
    }
    renderDialog();
  }

  function expireNotes() {
    if (!live(own)) own = null;
    notes = notes.filter(live);
    render();
    scheduleExpiry();
  }

  function scheduleExpiry() {
    clearTimeout(expiryTimer);
    const deadline = Math.min(own?.deadline ?? Infinity, ...notes.map((note) => note.deadline));
    if (enabled && foreground && Number.isFinite(deadline)) {
      expiryTimer = setTimeout(expireNotes, Math.max(1, deadline - now()));
    }
  }

  function cancelReads() {
    pendingRead?.abort();
    pendingRead = null;
    clearTimeout(refreshTimer);
    clearTimeout(expiryTimer);
  }

  function handleAuthError(error) {
    if (error instanceof SocialSessionError) {
      sessionExpired();
      return true;
    }
    if (errorCode(error) === 'SOCIAL_FEATURE_DISABLED') {
      socialDisabled(error);
      return true;
    }
    return false;
  }

  function scheduleAutoRefresh() {
    clearTimeout(refreshTimer);
    refreshTimer = setTimeout(() => {
      refreshTimer = null;
      notice = null;
      // While STOMP is live the foreground notification tick owns the slower
      // notes reconciliation; keep the timer armed as a cheap check so a
      // dropped realtime connection restores the 30 s cadence by itself.
      if (typeof autoRefreshPaused === 'function' && autoRefreshPaused()) {
        scheduleAutoRefresh();
        return;
      }
      void refresh();
    }, refreshInterval);
  }

  function notifyHydrated() {
    if (hydratedNotified) return;
    hydratedNotified = true;
    onHydrated?.(state);
  }

  async function refresh() {
    if (!enabled || !foreground) return;
    pendingRead?.abort();
    const request = new AbortController();
    pendingRead = request;
    clearTimeout(refreshTimer);
    const started = now();
    const timeout = setTimeout(() => request.abort(), requestTimeout);
    try {
      const response = await client.request('/notes', { signal: request.signal });
      if (pendingRead !== request) return;
      ({ own, notes } = readNotesSnapshot(response, started, now()));
      state = 'ready';
      scheduleExpiry();
      scheduleAutoRefresh();
    } catch (error) {
      if (pendingRead !== request || handleAuthError(error)) return;
      notice = null;
      state = error.status === 404 || errorCode(error) === 'NOTES_DISABLED' ? 'disabled' : 'error';
      if (state === 'disabled') {
        own = null;
        notes = [];
        dismiss(false);
      }
    } finally {
      clearTimeout(timeout);
      if (pendingRead === request) {
        pendingRead = null;
        render();
        notifyHydrated();
      }
    }
  }

  function currentNote() {
    if (state === 'ready' && foreground && draft && draft.mode !== 'edit' && !draft.denied) {
      return notes.find((note) => note.id === draft.noteId && live(note)) || null;
    }
    return null;
  }

  function currentReply() {
    const note = currentNote();
    return draft?.mode === 'reply' && note?.canReply ? note : null;
  }

  function renderDialog() {
    if (!draft) return;
    const { mode, noteId, busy } = draft;
    const isReply = mode === 'reply';
    const isView = mode === 'view';
    const reply = currentReply();
    const viewed = isView ? currentNote() : reply;
    const inaccessible = mode !== 'edit' && (draft.denied || (state === 'ready' && foreground && !viewed));
    const staleEdit = mode === 'edit' && (draft.denied
      || (state === 'ready' && noteId !== (live(own) ? own.id : null)));
    const hiddenOwn = mode === 'edit' && noteId === own?.id && own.moderationHidden;
    const writable = enabled && foreground && state === 'ready' && !inaccessible && !staleEdit;
    let validation = '';
    if (mode === 'edit') {
      if (/[\r\n\u000b\u000c\u0085\u2028\u2029]/.test(input.value)) validation = 'oneLine';
      else if (countNoteCharacters(input.value.trim()) > noteLimit) validation = 'noteLimit';
    }
    const title = mode === 'edit' ? t(noteId ? 'edit' : 'write')
      : viewed ? t(isReply ? 'replyTo' : 'viewFrom', { name: viewed.displayName }) : t('heading');
    byId('note-dialog-title').textContent = title;
    byId('note-input-label').textContent = t(isReply ? 'replyText' : 'noteText');
    byId('note-audience-label').textContent = t('audience');
    byId('note-friends-option').textContent = t('friends');
    byId('note-everyone-option').textContent = t('everyone');
    if (closeFriendsOption) closeFriendsOption.textContent = t('closeFriends');
    const audienceKey = audience.value === 'FRIENDS' ? 'friendsAudience'
      : audience.value === 'EVERYONE' ? 'everyoneAudience'
        : audience.value === 'CLOSE_FRIENDS' ? 'closeFriendsAudience' : 'legacyAudience';
    byId('note-audience-hint').textContent = t(audienceKey);
    const hint = isView ? 'viewHint' : isReply ? 'replyHint' : noteId ? 'keepExpiry' : 'newExpiry';
    byId('note-hint').textContent = t(hint);
    const count = mode === 'edit' ? countNoteCharacters(input.value.trim()) : null;
    byId('note-counter').textContent = mode === 'edit'
      ? (count === null ? t('noteLimit') : count + ' / ' + noteLimit) : '';
    input.setAttribute('aria-invalid', String(Boolean(validation)));
    input.maxLength = isReply ? replyLimit : noteCodeUnitLimit;
    input.disabled = busy || hiddenOwn;
    audience.disabled = busy || hiddenOwn;
    quote.hidden = !viewed;
    renderQuote(inaccessible ? null : viewed);
    byId('note-text-fields').hidden = isView || hiddenOwn;
    byId('note-audience-fields').hidden = mode !== 'edit' || hiddenOwn;
    submit.hidden = isView || hiddenOwn;
    submit.textContent = t(isReply ? 'send' : 'save');
    submit.disabled = isView || hiddenOwn || !writable || busy || draft.encrypted || (mode === 'edit' && !audience.value)
      || !input.value.trim() || Boolean(validation);
    remove.hidden = mode !== 'edit' || !noteId;
    remove.textContent = t('remove');
    remove.disabled = !writable || busy;
    report.hidden = mode === 'edit' || !viewed?.reportVersion;
    report.disabled = !writable || busy || !viewed?.reportVersion;
    report.textContent = t('report');
    cancel.textContent = t(isView ? 'close' : 'cancel');
    cancel.disabled = busy;
    reload.textContent = t('retry');
    reload.hidden = state !== 'error' || !foreground;
    reload.disabled = busy || pendingRead !== null;
    const fallback = inaccessible ? 'unavailable' : staleEdit ? 'conflict'
      : hiddenOwn ? 'moderated' : !writable ? 'retryLoad' : '';
    message(dialogStatus, validation || draft.message || fallback, draft.message === 'reported' && !fallback);
  }

  function open(mode, note = null) {
    if (!enabled || !foreground || state !== 'ready' || draft) return;
    const trigger = document.activeElement;
    const triggerNoteId = trigger?.dataset?.noteId;
    draft = {
      mode, noteId: note?.id ?? null, expectedRevision: note?.revision, trigger: triggerNoteId ? null : trigger, triggerNoteId,
      busy: false, denied: false, encrypted: false, message: '', submittedText: null, clientMessageId: null,
      request: null,
    };
    input.value = mode === 'edit' ? note?.text ?? '' : '';
    audience.value = note?.audience || 'FRIENDS';
    renderDialog();
    dialog.showModal();
    if (mode === 'view' || note?.moderationHidden) {
      cancel.focus();
    } else {
      input.focus();
    }
  }

  function dismiss(restoreFocus) {
    if (!draft) return;
    const { trigger, triggerNoteId } = draft;
    draft.request?.abort();
    draft = null;
    input.value = '';
    quote.textContent = '';
    clearQuotePhoto();
    byId('note-dialog-title').textContent = '';
    message(dialogStatus);
    if (dialog.open) dialog.close();
    if (restoreFocus && enabled && foreground && !panel.hidden) {
      const card = Array.from(list.children).find((item) => item.dataset.noteId === triggerNoteId);
      const focus = card || (trigger?.isConnected ? trigger : compose);
      focus.focus();
    }
  }

  async function act(current, operation, onSuccess, onError) {
    if (draft !== current || current.busy) return;
    const focus = document.activeElement;
    const request = new AbortController();
    const timeout = setTimeout(() => request.abort(), requestTimeout);
    current.request = request;
    current.busy = true;
    current.message = '';
    renderDialog();
    try {
      const payload = await operation(request.signal);
      if (draft === current) onSuccess(payload);
    } catch (error) {
      if (draft === current && !handleAuthError(error)) onError(error);
    } finally {
      clearTimeout(timeout);
      if (draft === current) {
        current.request = null;
        current.busy = false;
        renderDialog();
        if (focus && dialog.contains(focus) && !focus.disabled) focus.focus();
      }
    }
  }

  function complete(key, values) {
    notice = { key, values };
    dismiss(true);
    render();
    void refresh();
  }

  function rejectNote(current, error, fallback) {
    if (current.mode === 'reply' && error.status === 404) {
      current.denied = true;
      current.message = 'unavailable';
      notes = notes.filter((note) => note.id !== current.noteId);
      render();
      void refresh();
    } else if (errorCode(error) === 'E2EE_REQUIRED') {
      current.encrypted = true;
      current.message = 'encrypted';
    } else if (current.mode === 'edit' && (error.status === 409 || error.status === 404)) {
      current.denied = true;
      current.message = 'conflict';
      void refresh();
    } else {
      current.message = error.status === 429 ? 'tooMany' : fallback;
    }
  }

  function save(event) {
    event.preventDefault();
    const current = draft;
    if (!current || current.busy || submit.disabled) return;
    const value = input.value.trim();
    if (current.mode === 'reply') {
      const reply = currentReply();
      if (!reply) {
        renderDialog();
        return;
      }
      // An ambiguous failure must retry the exact same message ID and text.
      if (current.submittedText !== value) {
        current.submittedText = value;
        current.clientMessageId = makeId();
      }
      void act(current, (signal) => client.request('/notes/' + reply.id + '/reply', {
        method: 'POST', body: { clientMessageId: current.clientMessageId, text: value }, signal,
      }), (result) => {
        if (!uuid.test(result?.conversationId) || !uuid.test(result?.messageId)) {
          throw new TypeError('Invalid private reply confirmation');
        }
        complete('sent', { name: reply.displayName });
      }, (error) => rejectNote(current, error, 'replyError'));
    } else if (current.mode === 'edit') {
      const body = { noteId: current.noteId, expectedRevision: current.expectedRevision,
        text: value, audience: audience.value };
      void act(current, (signal) => client.request('/notes/me', { method: 'PUT', body, signal }),
        () => complete('published'), (error) => rejectNote(current, error, 'saveError'));
    }
  }

  function performRemoveNote(current) {
    if (draft !== current) return;
    void act(current, (signal) => client.request('/notes/' + current.noteId, { method: 'DELETE', signal }),
      () => {
        own = null;
        complete('removed');
      }, (error) => rejectNote(current, error, 'saveError'));
  }

  function removeNote() {
    const current = draft;
    if (!current || remove.disabled) return;
    const message = t('confirmRemove');
    if (typeof confirmAction === 'function') {
      const outcome = confirmAction(message, remove, { confirmLabel: t('remove'), cancelLabel: t('cancel'), tone: 'danger' });
      if (outcome && typeof outcome.then === 'function') {
        void outcome.then((confirmed) => { if (confirmed) performRemoveNote(current); });
      } else if (outcome) {
        performRemoveNote(current);
      }
      return;
    }
    if (window.confirm(message)) performRemoveNote(current);
  }

  function reportCurrentNote() {
    const current = draft;
    const note = currentNote();
    if (!current || !note || report.disabled) return;
    reportNote(note.id, note.reportVersion, () => {
      if (draft === current) {
        current.message = 'reported';
        renderDialog();
      }
    });
  }

  function clear() {
    if (panel.style) panel.style.blockSize = '';
    cancelReads();
    dismiss(false);
    revokeNotePhotos();
    clearQuotePhoto();
    own = null;
    notes = [];
    notice = null;
    state = 'loading';
    hydratedNotified = false;
    render();
  }

  function setEnabled(next) {
    if (enabled === next) return;
    enabled = next;
    clear();
    if (enabled) void refresh();
  }

  function setForeground(next) {
    if (foreground === next) return;
    foreground = next;
    if (!foreground) {
      const height = panel.getBoundingClientRect?.().height;
      if (panel.style && height > 0) panel.style.blockSize = height + 'px';
      cancelReads();
      revokeNotePhotos();
      clearQuotePhoto();
      own = null;
      notes = [];
      notice = null;
      if (state !== 'disabled') state = 'loading';
      render();
    } else if (enabled) {
      render();
      void refresh();
    }
  }

  retry.addEventListener('click', () => void refresh());
  reload.addEventListener('click', () => void refresh());
  compose.addEventListener('click', () => open('edit', live(own) ? own : null));
  byId('note-form').addEventListener('submit', save);
  input.addEventListener('input', renderDialog);
  audience.addEventListener('change', renderDialog);
  remove.addEventListener('click', removeNote);
  report.addEventListener('click', reportCurrentNote);
  cancel.addEventListener('click', () => dismiss(true));
  dialog.addEventListener('cancel', (event) => {
    event.preventDefault();
    if (!draft?.busy) dismiss(true);
  });
  dialog.addEventListener('close', () => {
    if (!dialog.open) dismiss(true);
  });

  return {
    setEnabled,
    setForeground,
    refresh,
    clear,
    setLanguage(language) {
      if (language === lang) return;
      lang = language;
      render();
    },
  };
}
