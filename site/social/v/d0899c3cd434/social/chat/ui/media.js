import { coordinates, formatCoordinate } from '../../social-location.js';
import { tileFor } from '../../social-map.js';
import { attachmentMediaKind, resolveAttachmentPath, formatBytes } from '../domain/attachments.js';

const LOCATION_TILE_CACHE_LIMIT = 40;
const ATTACHMENT_URL_CACHE_LIMIT = 48;

export function createMediaView({
  doc, win, client, URLImpl, setTimer, els, el, tr, getEpoch, showStatus, handleChatError,
}) {
  const attachmentUrls = new Map(); // attachmentPath -> { promise, objectUrl }
  const displayedAttachmentPaths = new Set();
  const objectUrls = new Set();
  const locationTileBlobs = new Map(); // "z/x/y" -> Promise<Blob>
  const locationObjectUrls = new Set();
  const pendingMediaLoads = new WeakMap(); // Element -> () => void
  const mediaObservers = new Map(); // rootElement | VIEWPORT_ROOT -> Map<rootMargin, IntersectionObserver>
  const VIEWPORT_ROOT = Symbol('viewport-root');
  let locationRenderSeq = 0;
  let lightboxState = null;
  let lightboxLoadSeq = 0;
  let lightboxReturnFocus = null;
  let lightboxReturnMeta = null;

  function disconnectMediaObservers() {
    for (const byMargin of mediaObservers.values()) {
      for (const observer of byMargin.values()) {
        observer.disconnect();
      }
      byMargin.clear();
    }
    mediaObservers.clear();
  }

  function observeMediaLoad(targetEl, rootMargin, startLoad, scrollRoot = undefined) {
    const IO = win?.IntersectionObserver || globalThis.IntersectionObserver;
    if (typeof IO !== 'function') {
      startLoad();
      return;
    }
    const rootCandidate = scrollRoot === undefined ? els.messagesScroll : scrollRoot;
    const root = rootCandidate && typeof rootCandidate.nodeType === 'number' ? rootCandidate : null;
    const rootKey = root || VIEWPORT_ROOT;
    let byMargin = mediaObservers.get(rootKey);
    if (!byMargin) {
      byMargin = new Map();
      mediaObservers.set(rootKey, byMargin);
    }
    let observer = byMargin.get(rootMargin);
    if (!observer) {
      observer = new IO((entries, obs) => {
        for (const entry of entries) {
          if (!entry.isIntersecting) continue;
          const load = pendingMediaLoads.get(entry.target);
          pendingMediaLoads.delete(entry.target);
          obs.unobserve(entry.target);
          if (load) load();
        }
      }, { root, rootMargin });
      byMargin.set(rootMargin, observer);
    }
    pendingMediaLoads.set(targetEl, startLoad);
    observer.observe(targetEl);
  }

  function bindMediaBlob(path, mediaEl, wrap, rootMargin, { eager = false, scrollRoot = undefined, restoreEl = mediaEl } = {}) {
    const cached = attachmentUrls.get(path);
    if (cached?.objectUrl) {
      displayedAttachmentPaths.add(path);
      touchAttachmentUrl(path, cached);
      mediaEl.src = cached.objectUrl;
      return;
    }
    if (eager) {
      void populateAuthenticatedImage(path, mediaEl, wrap, { restoreEl });
      return;
    }
    observeMediaLoad(wrap, rootMargin, () => {
      void populateAuthenticatedImage(path, mediaEl, wrap, { restoreEl });
    }, scrollRoot);
  }

  function revokeLocationUrls() {
    for (const url of locationObjectUrls) {
      try {
        URLImpl?.revokeObjectURL?.(url);
      } catch {
        // Ignore mock URL errors.
      }
    }
    locationObjectUrls.clear();
  }

  function revokeAttachmentUrls() {
    disconnectMediaObservers();
    locationRenderSeq += 1;
    revokeLocationUrls();
    locationTileBlobs.clear();
    for (const url of objectUrls) {
      try {
        URLImpl?.revokeObjectURL?.(url);
      } catch {
        // Ignore mock URL errors.
      }
    }
    objectUrls.clear();
    attachmentUrls.clear();
    displayedAttachmentPaths.clear();
  }

  function touchAttachmentUrl(path, entry) {
    attachmentUrls.delete(path);
    attachmentUrls.set(path, entry);
  }

  function evictOldestAttachmentUrls() {
    if (attachmentUrls.size <= ATTACHMENT_URL_CACHE_LIMIT) return;
    for (const [key, entry] of attachmentUrls) {
      if (attachmentUrls.size <= ATTACHMENT_URL_CACHE_LIMIT) break;
      if (!entry.objectUrl || displayedAttachmentPaths.has(key)) continue;
      attachmentUrls.delete(key);
      if (objectUrls.delete(entry.objectUrl)) {
        try {
          URLImpl?.revokeObjectURL?.(entry.objectUrl);
        } catch {
          // Ignore mock URL errors.
        }
      }
    }
  }

  function translate() {
    els.imageLightbox?.setAttribute('aria-label', tr('lightboxLabel'));
  }

  function resetLightboxChrome() {
    if (els.imageLightboxImg) els.imageLightboxImg.removeAttribute('src');
    if (els.imageLightboxCaption) els.imageLightboxCaption.textContent = '';
    if (els.imageLightboxStatus) {
      els.imageLightboxStatus.replaceChildren?.();
      els.imageLightboxStatus.textContent = '';
      els.imageLightboxStatus.hidden = true;
    }
  }

  function restoreLightboxFocus() {
    const target = lightboxReturnFocus;
    const meta = lightboxReturnMeta;
    lightboxReturnFocus = null;
    lightboxReturnMeta = null;
    if (target && target.isConnected && typeof target.focus === 'function') {
      target.focus({ preventScroll: true });
      return;
    }
    if (meta?.messageId && els.messagesList) {
      const rows = Array.from(els.messagesList.querySelectorAll?.('.chat-msg-row') || []);
      const row = rows.find((node) => node.dataset?.messageId === meta.messageId);
      if (row) {
        const triggers = Array.from(row.querySelectorAll?.('.chat-image-trigger') || []);
        const replacement = triggers[meta.attachmentIndex] || triggers[0];
        if (replacement && typeof replacement.focus === 'function') {
          replacement.focus({ preventScroll: true });
          return;
        }
      }
    }
    if (target || meta) {
      els.messageInput?.focus?.({ preventScroll: true });
    }
  }

  function showLightboxError(path, att, token, hadFocus = false) {
    if (!els.imageLightboxStatus || lightboxState?.token !== token || lightboxState?.path !== path) return;
    if (els.imageLightboxImg) els.imageLightboxImg.removeAttribute('src');
    const shouldFocus = Boolean(hadFocus) || Boolean(els.imageLightboxStatus.contains?.(doc?.activeElement));
    const msg = el('span', '', tr('mediaLoadFailed'));
    const retryBtn = el('button', 'button button-secondary', tr('tryAgain'));
    retryBtn.type = 'button';
    retryBtn.addEventListener('click', () => {
      const retryHadFocus = Boolean(els.imageLightboxStatus?.contains?.(doc?.activeElement));
      loadLightboxImage(path, att, token, retryHadFocus);
    });
    if (typeof els.imageLightboxStatus.replaceChildren === 'function') {
      els.imageLightboxStatus.replaceChildren(msg, retryBtn);
    } else {
      els.imageLightboxStatus.textContent = tr('mediaLoadFailed');
    }
    els.imageLightboxStatus.hidden = false;
    if (shouldFocus) retryBtn.focus?.({ preventScroll: true });
  }

  function loadLightboxImage(path, att, token, hadFocus = false) {
    if (els.imageLightboxStatus) {
      els.imageLightboxStatus.replaceChildren?.();
      els.imageLightboxStatus.textContent = '';
      els.imageLightboxStatus.hidden = true;
    }
    const isCurrent = () => (
      lightboxState?.token === token
      && lightboxState?.path === path
      && Boolean(els.imageLightbox?.open || els.imageLightbox?.hasAttribute?.('open'))
    );
    const entry = attachmentUrls.get(path);
    if (entry?.objectUrl) {
      els.imageLightboxImg.src = entry.objectUrl;
      if (hadFocus) els.imageLightboxClose?.focus?.({ preventScroll: true });
      return;
    }
    els.imageLightboxImg.removeAttribute('src');
    void populateAuthenticatedImage(path, els.imageLightboxImg, null, {
      isCurrent,
      onSuccess: () => {
        if (hadFocus && isCurrent()) els.imageLightboxClose?.focus?.({ preventScroll: true });
      },
      onError: () => showLightboxError(path, att, token, hadFocus),
    });
  }

  function closeImageLightbox() {
    lightboxLoadSeq += 1;
    lightboxState = null;
    resetLightboxChrome();
    if (els.imageLightbox?.open) {
      els.imageLightbox.close?.();
    }
    restoreLightboxFocus();
  }

  function openImageLightbox(path, att, triggerEl = null) {
    if (!path || !els.imageLightbox || !els.imageLightboxImg) return;
    const label = att?.originalName || tr('viewImage');
    const opener = triggerEl || doc?.activeElement || null;
    const row = opener?.closest?.('.chat-msg-row');
    const triggers = row ? Array.from(row.querySelectorAll?.('.chat-image-trigger') || []) : [];
    lightboxReturnFocus = opener;
    lightboxReturnMeta = row?.dataset?.messageId
      ? { messageId: row.dataset.messageId, attachmentIndex: Math.max(0, triggers.indexOf(opener)) }
      : null;
    const token = ++lightboxLoadSeq;
    lightboxState = { path, filename: att?.originalName || 'image', token };
    els.imageLightboxImg.alt = label;
    if (els.imageLightboxCaption) els.imageLightboxCaption.textContent = label;
    if (els.imageLightboxDownload) els.imageLightboxDownload.textContent = tr('lightboxDownload');
    els.imageLightboxClose?.setAttribute('aria-label', tr('lightboxClose'));
    translate();
    if (typeof els.imageLightbox.showModal === 'function') {
      if (!els.imageLightbox.open) els.imageLightbox.showModal();
    } else {
      els.imageLightbox.setAttribute('open', '');
    }
    loadLightboxImage(path, att, token);
  }

  async function populateAuthenticatedImage(path, mediaEl, containerEl = null, {
    restoreEl = null, hadFocus = false, isCurrent = null, onSuccess = null, onError = null,
  } = {}) {
    // Pin during render, before the blob resolves and before the element has a src.
    displayedAttachmentPaths.add(path);
    const epoch = getEpoch();
    const restoreNode = restoreEl || mediaEl;
    let entry = attachmentUrls.get(path);
    try {
      if (entry) {
        touchAttachmentUrl(path, entry);
      } else {
        entry = { promise: null, objectUrl: null };
        entry.promise = client.fetchChatAttachmentBlob(path)
          .then((blob) => {
            if (attachmentUrls.get(path) !== entry) {
              throw new Error('stale attachment');
            }
            const objUrl = URLImpl.createObjectURL(blob);
            objectUrls.add(objUrl);
            entry.objectUrl = objUrl;
            evictOldestAttachmentUrls();
            return objUrl;
          })
          .catch((err) => {
            if (attachmentUrls.get(path) === entry) {
              attachmentUrls.delete(path);
            }
            throw err;
          });
        attachmentUrls.set(path, entry);
      }
      // Even a cache hit must yield until renderMessages attaches the new row.
      const url = await entry.promise;
      if (epoch !== getEpoch() || (isCurrent && !isCurrent()) || !mediaEl.isConnected || !url) return;
      mediaEl.src = url;
      if (hadFocus && restoreNode?.isConnected && typeof restoreNode.focus === 'function') {
        restoreNode.focus({ preventScroll: true });
      }
      onSuccess?.();
    } catch (error) {
      if (epoch !== getEpoch()) return;
      if (handleChatError(error)) return;
      if (isCurrent && !isCurrent()) return;
      if (typeof onError === 'function') {
        onError(error);
        return;
      }
      if (containerEl && containerEl.isConnected) {
        const shouldRestoreFocus = Boolean(hadFocus) || Boolean(containerEl.contains?.(doc?.activeElement));
        const fallback = el('div', 'chat-attachment-error');
        fallback.setAttribute('role', 'status');
        fallback.append(el('span', '', tr('mediaLoadFailed')));
        const retryBtn = el('button', 'button button-secondary', tr('tryAgain'));
        retryBtn.type = 'button';
        retryBtn.addEventListener('click', () => {
          const retryHadFocus = Boolean(containerEl.contains?.(doc?.activeElement));
          containerEl.replaceChildren(restoreNode);
          if (retryHadFocus && typeof restoreNode.focus === 'function') {
            restoreNode.focus({ preventScroll: true });
          }
          void populateAuthenticatedImage(path, mediaEl, containerEl, {
            restoreEl: restoreNode, hadFocus: retryHadFocus, isCurrent, onSuccess, onError,
          });
        });
        fallback.append(retryBtn);
        containerEl.replaceChildren(fallback);
        if (shouldRestoreFocus) retryBtn.focus?.({ preventScroll: true });
      }
    }
  }

  async function downloadAuthenticatedFile(path, filename, statusTarget = els.composerStatus, triggerBtn = null) {
    if (triggerBtn && triggerBtn.getAttribute?.('aria-busy') === 'true') return;
    const epoch = getEpoch();
    if (triggerBtn) {
      triggerBtn.disabled = true;
      triggerBtn.setAttribute?.('aria-busy', 'true');
    }
    try {
      const blob = await client.fetchChatAttachmentBlob(path);
      if (epoch !== getEpoch()) return;
      if (statusTarget && statusTarget === els.imageLightboxStatus) {
        statusTarget.textContent = '';
        statusTarget.hidden = true;
      }
      const url = URLImpl.createObjectURL(blob);
      objectUrls.add(url);
      const link = doc.createElement('a');
      link.href = url;
      link.download = filename || 'attachment';
      doc.body.appendChild(link);
      link.click?.();
      link.remove();
      setTimer(() => {
        if (objectUrls.delete(url)) {
          URLImpl?.revokeObjectURL?.(url);
        }
      }, 60_000);
    } catch (error) {
      if (epoch === getEpoch() && !handleChatError(error)) {
        showStatus(statusTarget || els.composerStatus, tr('downloadFailed'));
      }
    } finally {
      if (triggerBtn) {
        triggerBtn.disabled = false;
        triggerBtn.setAttribute?.('aria-busy', 'false');
      }
    }
  }

  function buildAttachmentView(att, { eager = false, scrollRoot = undefined } = {}) {
    const kind = attachmentMediaKind(att);
    const path = resolveAttachmentPath(att?.id) || resolveAttachmentPath(att?.url);
    const wrap = el('div', `chat-msg-attachment is-${kind.toLowerCase()}`);
    if (kind === 'IMAGE' && path) {
      const img = el('img', 'chat-msg-image');
      img.alt = att.originalName || tr('attachmentImageAlt');
      img.loading = eager ? 'eager' : 'lazy';
      img.decoding = 'async';
      if (Number.isInteger(att.width) && att.width > 0) img.setAttribute('width', String(att.width));
      if (Number.isInteger(att.height) && att.height > 0) img.setAttribute('height', String(att.height));
      const trigger = el('button', 'chat-image-trigger');
      trigger.type = 'button';
      trigger.setAttribute('aria-label', tr('openImageLightbox'));
      trigger.append(img);
      trigger.addEventListener('click', () => openImageLightbox(path, att, trigger));
      wrap.append(trigger);
      bindMediaBlob(path, img, wrap, '320px 0px', { eager, scrollRoot, restoreEl: trigger });
      return wrap;
    }
    if (kind === 'AUDIO' && path) {
      const audio = el('audio', 'chat-msg-audio');
      audio.controls = true;
      audio.preload = 'metadata';
      audio.setAttribute('aria-label', att.originalName || tr('audioLabel'));
      wrap.append(audio);
      bindMediaBlob(path, audio, wrap, '120px 0px', { eager, scrollRoot, restoreEl: audio });
      return wrap;
    }
    if (kind === 'VIDEO' && path) {
      const video = el('video', 'chat-msg-video');
      video.controls = true;
      video.playsInline = true;
      video.preload = 'metadata';
      video.setAttribute('aria-label', att.originalName || tr('videoLabel'));
      wrap.append(video);
      bindMediaBlob(path, video, wrap, '120px 0px', { eager, scrollRoot, restoreEl: video });
      return wrap;
    }
    const label = att.originalName || tr('attachmentLabel');
    const sizeLabel = att.sizeBytes ? ` (${formatBytes(att.sizeBytes)})` : '';
    const btn = el('button', 'button button-secondary chat-file-download', `${tr('downloadFile', { name: label })}${sizeLabel}`);
    btn.type = 'button';
    btn.addEventListener('click', () => {
      if (path) void downloadAuthenticatedFile(path, att.originalName || 'file', els.composerStatus, btn);
    });
    wrap.append(btn);
    return wrap;
  }

  function openSharedMap(shared) {
    const lat = formatCoordinate(shared.latitude);
    const lon = formatCoordinate(shared.longitude);
    const url = `https://www.openstreetmap.org/?mlat=${lat}&mlon=${lon}#map=16/${lat}/${lon}`;
    const opener = typeof win?.open === 'function'
      ? win.open.bind(win)
      : (typeof window !== 'undefined' && typeof window.open === 'function' ? window.open.bind(window) : null);
    if (opener) {
      opener(url, '_blank', 'noopener');
    }
  }

  function buildLocationView(shared) {
    const wrap = el('div', 'chat-msg-location-card');
    wrap.setAttribute('role', 'group');
    wrap.setAttribute('aria-label', `${shared.label || tr('locationTitle')}: ${coordinates(shared)}`);
    const head = el('div', 'chat-msg-location-head');
    head.append(el('span', 'chat-msg-location-title', shared.label || tr('locationTitle')));
    head.append(el('span', 'chat-msg-location-coords', coordinates(shared)));
    wrap.append(head);
    const btn = el('button', 'button button-secondary chat-location-open', tr('openMap'));
    btn.type = 'button';
    btn.addEventListener('click', () => openSharedMap(shared));
    wrap.append(btn);
    populateLocationThumb(wrap, shared);
    return wrap;
  }

  function fetchCachedTileBlob(z, x, y) {
    const key = `${z}/${x}/${y}`;
    const existing = locationTileBlobs.get(key);
    if (existing) {
      // Refresh LRU position.
      locationTileBlobs.delete(key);
      locationTileBlobs.set(key, existing);
      return existing;
    }
    const promise = Promise.resolve()
      .then(() => client.fetchMapTileBlob(z, x, y))
      .catch((err) => {
        if (locationTileBlobs.get(key) === promise) {
          locationTileBlobs.delete(key);
        }
        throw err;
      });
    locationTileBlobs.set(key, promise);
    if (locationTileBlobs.size > LOCATION_TILE_CACHE_LIMIT) {
      const oldestKey = locationTileBlobs.keys().next().value;
      if (oldestKey !== undefined) locationTileBlobs.delete(oldestKey);
    }
    return promise;
  }

  // Renders a static tile thumbnail with a pin at the point, fetched through the
  // authenticated proxy (a raw <img> cannot carry the bearer token). On failure
  // or a disabled proxy (404) the thumbnail is removed and the card stays.
  function populateLocationThumb(card, shared, renderEpoch = locationRenderSeq) {
    if (!client || typeof client.fetchMapTileBlob !== 'function') return;
    const epoch = getEpoch();
    const z = 16;
    const t = tileFor(shared.latitude, shared.longitude, z);
    const thumb = el('div', 'chat-msg-location-thumb');
    thumb.setAttribute('aria-hidden', 'true');
    if (typeof card.insertBefore === 'function') {
      card.insertBefore(thumb, card.firstChild);
    } else if (typeof card.prepend === 'function') {
      card.prepend(thumb);
    } else {
      card.append(thumb);
    }
    let cancelled = false;
    const isStale = () => cancelled || epoch !== getEpoch() || renderEpoch !== locationRenderSeq || !card.isConnected;
    fetchCachedTileBlob(z, t.xtile, t.ytile)
      .then((blob) => {
        if (isStale() || !blob) {
          cancelled = true;
          return;
        }
        const url = URLImpl.createObjectURL(blob);
        locationObjectUrls.add(url);
        const img = el('img', 'chat-msg-location-tile');
        img.alt = '';
        img.src = url;
        const pin = el('span', 'chat-msg-location-pin');
        pin.style.left = `${(t.px / 256) * 100}%`;
        pin.style.top = `${(t.py / 256) * 100}%`;
        thumb.append(img, pin);
      })
      .catch(() => {
        if (!isStale()) thumb.remove();
      });
  }

  els.imageLightboxClose?.addEventListener('click', () => closeImageLightbox());
  els.imageLightboxDownload?.addEventListener('click', () => {
    if (lightboxState?.path) {
      void downloadAuthenticatedFile(
        lightboxState.path,
        lightboxState.filename || 'image',
        els.imageLightboxStatus || els.composerStatus,
        els.imageLightboxDownload,
      );
    }
  });
  els.imageLightbox?.addEventListener('click', (e) => {
    if (e.target === els.imageLightbox) closeImageLightbox();
  });
  els.imageLightbox?.addEventListener('close', () => {
    lightboxLoadSeq += 1;
    lightboxState = null;
    resetLightboxChrome();
    restoreLightboxFocus();
  });

  function beginRender() {
    disconnectMediaObservers();
    locationRenderSeq += 1;
    revokeLocationUrls();
    displayedAttachmentPaths.clear();
  }

  translate();
  return {
    beginRender, buildAttachmentView, buildLocationView, evictOldestAttachmentUrls,
    closeImageLightbox, revokeAttachmentUrls, translate,
  };
}
