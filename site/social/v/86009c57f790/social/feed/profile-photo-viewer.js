import { resolveCopy } from '../i18n/registry.js';
// Fullscreen photo viewer for the author profile cover and avatar.
//
// The module owns the hero triggers inside #author-dialog and the dedicated
// #profile-photo-viewer dialog. It looks its nodes up by id so the author
// dialog does not need extra element wiring, and it watches the cover/avatar
// containers because both images arrive asynchronously as blob object URLs.
//
// Small avatar nodes load the 160w variant; when the viewer opens one, it
// shows that preview immediately and upgrades to the full-size original via
// the optional loadFullPhoto callback, keeping the preview if that fails.

import { avatarVariantPath } from '../social-media.js';

export const PROFILE_PHOTO_COPY = {
  vi: {
    close: 'Đóng',
    coverKind: 'Ảnh bìa',
    avatarKind: 'Ảnh đại diện',
    viewCover: 'Xem ảnh bìa của {name}',
    viewAvatar: 'Xem ảnh đại diện của {name}',
    coverAlt: 'Ảnh bìa của {name}',
    avatarAlt: 'Ảnh đại diện của {name}',
    prev: 'Ảnh trước',
    next: 'Ảnh sau',
    loading: 'Đang tải ảnh…',
    error: 'Không thể tải ảnh',
    fallbackName: 'Hồ sơ',
  },
  en: {
    close: 'Close',
    coverKind: 'Cover photo',
    avatarKind: 'Profile photo',
    viewCover: "View {name}'s cover photo",
    viewAvatar: "View {name}'s profile photo",
    coverAlt: "{name}'s cover photo",
    avatarAlt: "{name}'s profile photo",
    prev: 'Previous photo',
    next: 'Next photo',
    loading: 'Loading photo…',
    error: 'Could not load photo',
    fallbackName: 'Profile',
  },
};

const IDS = {
  authorDialog: 'author-dialog',
  authorTitle: 'author-dialog-title',
  cover: 'author-cover',
  coverTrigger: 'author-cover-trigger',
  avatar: 'author-dialog-avatar',
  avatarTrigger: 'author-avatar-trigger',
  viewer: 'profile-photo-viewer',
  caption: 'profile-photo-viewer-caption',
  counter: 'profile-photo-viewer-counter',
  close: 'profile-photo-viewer-close',
  stage: 'profile-photo-viewer-stage',
  frame: 'profile-photo-viewer-frame',
  img: 'profile-photo-viewer-img',
  loading: 'profile-photo-viewer-loading',
  loadingText: 'profile-photo-viewer-loading-text',
  fallback: 'profile-photo-viewer-fallback',
  fallbackAvatar: 'profile-photo-viewer-fallback-avatar',
  fallbackName: 'profile-photo-viewer-fallback-name',
  fallbackText: 'profile-photo-viewer-fallback-text',
  prev: 'profile-photo-viewer-prev',
  next: 'profile-photo-viewer-next',
};

export function profilePhotoCopy(language) {
  return resolveCopy(PROFILE_PHOTO_COPY, language, 'profilePhotoViewer');
}

function format(template, values) {
  return String(template).replace(/\{(\w+)\}/g, (_, key) => (key in values ? String(values[key]) : ''));
}

function imageSrc(img) {
  if (!img) return '';
  const src = img.getAttribute?.('src') || img.src || '';
  return typeof src === 'string' ? src.trim() : '';
}

export function profilePhotoInitials(name) {
  const words = String(name || '').trim().split(/\s+/).filter(Boolean);
  if (!words.length) return '?';
  return (words[0][0] + (words.length > 1 ? words[words.length - 1][0] : '')).toUpperCase();
}

function dialogIsOpen(dialog) {
  if (!dialog) return false;
  if (dialog.open === true) return true;
  return typeof dialog.hasAttribute === 'function' && dialog.hasAttribute('open');
}

function forceHideDialog(dialog) {
  if (!dialog) return;
  if (typeof dialog.close === 'function') {
    dialog.close();
    return;
  }
  dialog.open = false;
  dialog.removeAttribute?.('open');
}

export function createProfilePhotoViewer({ document: docArg, language, loadFullPhoto } = {}) {
  const doc = docArg || globalThis.document;
  const get = (id) => doc?.getElementById?.(id) || null;
  const els = {
    authorDialog: get(IDS.authorDialog),
    authorTitle: get(IDS.authorTitle),
    cover: get(IDS.cover),
    coverTrigger: get(IDS.coverTrigger),
    avatar: get(IDS.avatar),
    avatarTrigger: get(IDS.avatarTrigger),
    viewer: get(IDS.viewer),
    caption: get(IDS.caption),
    counter: get(IDS.counter),
    closeBtn: get(IDS.close),
    stage: get(IDS.stage),
    frame: get(IDS.frame),
    img: get(IDS.img),
    loading: get(IDS.loading),
    loadingText: get(IDS.loadingText),
    fallback: get(IDS.fallback),
    fallbackAvatar: get(IDS.fallbackAvatar),
    fallbackName: get(IDS.fallbackName),
    fallbackText: get(IDS.fallbackText),
    prev: get(IDS.prev),
    next: get(IDS.next),
  };

  let gallery = [];
  let index = 0;
  let galleryName = '';
  let returnFocus = null;
  let opened = false;
  let closingRestoreFocus = true;
  let destroyed = false;
  let photoLoadToken = 0;
  let photoPreviewSrc = '';

  function languageCode() {
    const value = typeof language === 'function' ? language() : language;
    if (value === 'en' || value === 'vi') return value;
    return doc?.documentElement?.lang === 'en' ? 'en' : 'vi';
  }

  function copy() {
    return profilePhotoCopy(languageCode());
  }

  function readName() {
    return String(els.authorTitle?.textContent || '').trim();
  }

  function readGallery() {
    const name = readName();
    const list = [];
    const coverImg = els.cover?.querySelector?.('img');
    const coverSrc = coverImg && !coverImg.hidden ? imageSrc(coverImg) : '';
    if (coverSrc) list.push({ kind: 'cover', src: coverSrc });
    const avatarImg = els.avatar?.querySelector?.('img');
    const avatarSrc = imageSrc(avatarImg);
    if (avatarSrc) {
      const avatarNode = avatarImg?.closest?.('.avatar-initial');
      const rawPath = avatarNode?.dataset?.avatarUrl || '';
      const fullPath = rawPath && avatarVariantPath(rawPath) !== rawPath ? rawPath : '';
      list.push({ kind: 'avatar', src: avatarSrc, ...(fullPath ? { fullPath } : {}) });
    }
    return { name, list };
  }

  function setClassLocked(locked) {
    const root = doc?.documentElement;
    if (root?.classList) root.classList.toggle('profile-photo-viewer-locked', Boolean(locked));
  }

  function applyTrigger(trigger, show, label) {
    if (!trigger) return;
    const nextHidden = !show;
    if (trigger.hidden !== nextHidden) trigger.hidden = nextHidden;
    if (trigger.getAttribute?.('aria-label') !== label) trigger.setAttribute?.('aria-label', label);
  }

  function itemText(item, listCopy) {
    const name = galleryName || listCopy.fallbackName;
    const isCover = item.kind === 'cover';
    return {
      caption: `${name} · ${isCover ? listCopy.coverKind : listCopy.avatarKind}`,
      alt: format(isCover ? listCopy.coverAlt : listCopy.avatarAlt, { name }),
    };
  }

  function paintItemText() {
    const item = gallery[index];
    if (!item) return;
    const listCopy = copy();
    const text = itemText(item, listCopy);
    if (els.caption) els.caption.textContent = text.caption;
    if (els.img && els.img.alt !== text.alt) els.img.alt = text.alt;
    const hasMany = gallery.length > 1;
    if (els.counter) {
      const counterText = hasMany ? `${index + 1}/${gallery.length}` : '';
      if (els.counter.textContent !== counterText) els.counter.textContent = counterText;
      els.counter.hidden = !hasMany;
    }
    if (els.prev) {
      els.prev.hidden = !hasMany;
      els.prev.setAttribute('aria-label', listCopy.prev);
    }
    if (els.next) {
      els.next.hidden = !hasMany;
      els.next.setAttribute('aria-label', listCopy.next);
    }
    if (els.closeBtn) els.closeBtn.setAttribute('aria-label', listCopy.close);
    if (els.loadingText) els.loadingText.textContent = listCopy.loading;
    const name = galleryName || listCopy.fallbackName;
    if (els.fallbackAvatar) els.fallbackAvatar.textContent = profilePhotoInitials(name);
    if (els.fallbackName) els.fallbackName.textContent = name;
    if (els.fallbackText) els.fallbackText.textContent = listCopy.error;
  }

  function showLoading() {
    if (els.loading) els.loading.hidden = false;
    if (els.fallback) els.fallback.hidden = true;
    if (els.img) els.img.hidden = true;
  }

  function showLoaded() {
    if (els.loading) els.loading.hidden = true;
    if (els.fallback) els.fallback.hidden = true;
    if (els.img) els.img.hidden = false;
  }

  function showError() {
    if (els.img) {
      els.img.hidden = true;
      els.img.removeAttribute?.('src');
    }
    if (els.loading) els.loading.hidden = true;
    if (els.fallback) els.fallback.hidden = false;
  }

  function upgradeToFullPhoto(item, token) {
    if (!item.fullPath || typeof loadFullPhoto !== 'function') return;
    Promise.resolve()
      .then(() => loadFullPhoto(item.fullPath))
      .then((fullUrl) => {
        if (token !== photoLoadToken || !opened || !els.img || typeof fullUrl !== 'string' || !fullUrl) return;
        const current = gallery[index];
        if (!current || current.src !== item.src) return;
        const shown = els.img.getAttribute?.('src') || '';
        if (shown === fullUrl) return;
        els.img.setAttribute?.('src', fullUrl);
      })
      .catch(() => {
        // Keep the already-visible variant preview when the full-size load fails.
      });
  }

  function renderItem() {
    const item = gallery[index];
    if (!item) return;
    paintItemText();
    showLoading();
    if (!els.img) {
      showError();
      return;
    }
    const token = ++photoLoadToken;
    photoPreviewSrc = item.src;
    els.img.hidden = true;
    els.img.removeAttribute?.('src');
    els.img.setAttribute?.('src', item.src);
    // A cached blob can already be decoded; the load event still fires but the
    // viewer should not flash its loading placeholder in the meantime.
    if (els.img.complete === true && els.img.naturalWidth > 0) showLoaded();
    upgradeToFullPhoto(item, token);
  }

  function finishClose({ restoreFocus: shouldRestore = true } = {}) {
    const wasOpen = opened;
    opened = false;
    photoLoadToken += 1;
    photoPreviewSrc = '';
    gallery = [];
    galleryName = '';
    index = 0;
    setClassLocked(false);
    if (els.img) {
      els.img.hidden = true;
      els.img.removeAttribute?.('src');
    }
    if (els.loading) els.loading.hidden = true;
    if (els.fallback) els.fallback.hidden = true;
    if (els.caption) els.caption.textContent = '';
    if (els.counter) {
      els.counter.textContent = '';
      els.counter.hidden = true;
    }
    if (els.prev) els.prev.hidden = true;
    if (els.next) els.next.hidden = true;
    const target = returnFocus;
    returnFocus = null;
    closingRestoreFocus = true;
    if (wasOpen && shouldRestore && target && target.isConnected !== false && typeof target.focus === 'function') {
      target.focus();
    }
  }

  function close({ restoreFocus = true } = {}) {
    if (!els.viewer) {
      finishClose({ restoreFocus });
      return;
    }
    if (!opened) {
      if (dialogIsOpen(els.viewer)) forceHideDialog(els.viewer);
      return;
    }
    closingRestoreFocus = restoreFocus;
    if (dialogIsOpen(els.viewer)) forceHideDialog(els.viewer);
    // Native close events may arrive asynchronously; finish now and let the
    // event listener ignore the already-closed state.
    if (opened) finishClose({ restoreFocus });
  }

  function open(kind, trigger) {
    if (destroyed || opened) return false;
    if (!dialogIsOpen(els.authorDialog)) return false;
    const { name, list } = readGallery();
    const start = list.findIndex((item) => item.kind === kind);
    if (start < 0) return false;
    gallery = list;
    galleryName = name;
    index = start;
    returnFocus = trigger
      || (kind === 'cover' ? els.coverTrigger : els.avatarTrigger)
      || doc?.activeElement
      || null;
    opened = true;
    setClassLocked(true);
    renderItem();
    if (els.viewer && !dialogIsOpen(els.viewer)) {
      if (typeof els.viewer.showModal === 'function') els.viewer.showModal();
      else {
        els.viewer.open = true;
        els.viewer.setAttribute?.('open', '');
      }
    }
    els.closeBtn?.focus?.();
    return true;
  }

  function step(delta) {
    if (!opened || gallery.length < 2) return;
    index = (index + delta + gallery.length) % gallery.length;
    renderItem();
  }

  function sync() {
    if (destroyed) return;
    const listCopy = copy();
    const profileOpen = dialogIsOpen(els.authorDialog);
    const { name, list } = readGallery();
    const displayName = name || listCopy.fallbackName;
    const hasCover = list.some((item) => item.kind === 'cover');
    const hasAvatar = list.some((item) => item.kind === 'avatar');
    applyTrigger(els.coverTrigger, profileOpen && hasCover, format(listCopy.viewCover, { name: displayName }));
    applyTrigger(els.avatarTrigger, profileOpen && hasAvatar, format(listCopy.viewAvatar, { name: displayName }));
    if (!profileOpen && opened) close({ restoreFocus: false });
  }

  function translate() {
    if (destroyed) return;
    sync();
    if (opened) paintItemText();
  }

  function onPrev() { step(-1); }
  function onNext() { step(1); }
  function onCloseClick() { close(); }
  function onImgLoad() { if (opened) showLoaded(); }
  function onImgError() {
    if (!opened) return;
    const shown = els.img?.getAttribute?.('src') || '';
    if (photoPreviewSrc && shown && shown !== photoPreviewSrc) {
      // Full-size upgrade failed: fall back to the variant preview instead of
      // replacing the visible photo with the error state.
      els.img.setAttribute?.('src', photoPreviewSrc);
      return;
    }
    showError();
  }

  function onViewerClick(event) {
    const target = event.target;
    if (target && (target === els.viewer || target === els.stage || target === els.frame)) close();
  }

  function onViewerKeydown(event) {
    if (event.key === 'Escape') {
      event.preventDefault?.();
      close();
      return;
    }
    if (!opened || gallery.length < 2) return;
    if (event.key === 'ArrowLeft') {
      event.preventDefault?.();
      step(-1);
    } else if (event.key === 'ArrowRight') {
      event.preventDefault?.();
      step(1);
    }
  }

  function onViewerCancel(event) {
    event.preventDefault?.();
    close();
  }

  function onViewerClose() {
    // Ignore a queued close event from an earlier session if the viewer was
    // reopened before the browser delivered it.
    if (opened && !dialogIsOpen(els.viewer)) finishClose({ restoreFocus: closingRestoreFocus });
  }

  els.coverTrigger?.addEventListener('click', () => open('cover', els.coverTrigger));
  els.avatarTrigger?.addEventListener('click', () => open('avatar', els.avatarTrigger));
  els.prev?.addEventListener('click', onPrev);
  els.next?.addEventListener('click', onNext);
  els.closeBtn?.addEventListener('click', onCloseClick);
  els.img?.addEventListener('load', onImgLoad);
  els.img?.addEventListener('error', onImgError);
  els.viewer?.addEventListener('click', onViewerClick);
  els.viewer?.addEventListener('keydown', onViewerKeydown);
  els.viewer?.addEventListener('cancel', onViewerCancel);
  els.viewer?.addEventListener('close', onViewerClose);

  const MutationObserverCtor = doc?.defaultView?.MutationObserver || globalThis.MutationObserver;
  let observer = null;
  if (!destroyed && typeof MutationObserverCtor === 'function') {
    observer = new MutationObserverCtor(() => {
      if (!destroyed) sync();
    });
    const mediaOptions = { subtree: true, childList: true, attributes: true, attributeFilter: ['src', 'hidden'] };
    if (els.cover) observer.observe(els.cover, mediaOptions);
    if (els.avatar) observer.observe(els.avatar, mediaOptions);
    if (els.authorDialog) observer.observe(els.authorDialog, { attributes: true, attributeFilter: ['open'] });
    if (els.authorTitle) observer.observe(els.authorTitle, { subtree: true, childList: true, characterData: true });
  }

  function destroy() {
    if (destroyed) return;
    close({ restoreFocus: false });
    destroyed = true;
    observer?.disconnect?.();
    observer = null;
  }

  return {
    sync,
    open,
    close,
    translate,
    step,
    destroy,
    isOpen: () => opened,
    currentIndex: () => index,
    items: () => gallery.map((item) => ({ ...item })),
  };
}
