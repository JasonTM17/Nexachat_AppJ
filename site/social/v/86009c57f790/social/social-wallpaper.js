import { resolveCopy } from './i18n/registry.js';
const PHOTO_PREFIX = 'photo:';
const MAX_DIM_UI = 80;
const PHOTO_CACHE_LIMIT = 12;

export const WALLPAPER_PRESETS = Object.freeze([
  { key: 'aurora', vi: 'Cực quang', en: 'Aurora' },
  { key: 'sunset', vi: 'Hoàng hôn', en: 'Sunset' },
  { key: 'lavender', vi: 'Oải hương', en: 'Lavender' },
  { key: 'mint', vi: 'Bạc hà', en: 'Mint' },
  { key: 'peach', vi: 'Đào dịu', en: 'Peach' },
  { key: 'ocean', vi: 'Đại dương', en: 'Ocean' },
  { key: 'midnight', vi: 'Nửa đêm', en: 'Midnight' },
  { key: 'dune', vi: 'Cồn cát', en: 'Dune' },
]);

const PRESET_SET = new Set(WALLPAPER_PRESETS.map((p) => p.key));

const COPY = {
  vi: {
    apply: 'Áp dụng cho mọi người',
    button: 'Hình nền chat',
    close: 'Đóng',
    title: 'Hình nền cuộc trò chuyện',
    subtitle: 'Đồng bộ với mọi thành viên trong cuộc trò chuyện.',
    defaultName: 'Mặc định',
    dimLabel: 'Độ tối nền',
    uploadBtn: 'Tải ảnh lên',
    resetBtn: 'Mặc định',
    saving: 'Đang lưu…',
    saveError: 'Không thể cập nhật hình nền.',
    invalidFile: 'Chọn ảnh PNG, JPG hoặc WEBP (tối đa 5 MB).',
  },
  en: {
    apply: 'Apply for everyone',
    button: 'Chat wallpaper',
    close: 'Close',
    title: 'Conversation wallpaper',
    subtitle: 'Shared with everyone in this conversation.',
    defaultName: 'Default',
    dimLabel: 'Backdrop dim',
    uploadBtn: 'Upload photo',
    resetBtn: 'Reset',
    saving: 'Saving…',
    saveError: 'Could not update wallpaper.',
    invalidFile: 'Choose a PNG, JPG, or WEBP image (max 5 MB).',
  },
};

export function isPhotoKey(key) {
  return Boolean(photoVersion(key));
}

export function photoVersion(key) {
  if (typeof key !== 'string' || !key.startsWith(PHOTO_PREFIX)) return null;
  const token = key.slice(PHOTO_PREFIX.length).trim();
  return token || null;
}

export function normalizeDimStep(dim) {
  const numeric = Number.isFinite(Number(dim)) ? Number(dim) : 0;
  const clamped = Math.max(0, Math.min(MAX_DIM_UI, numeric));
  return Math.round(clamped / 10) * 10;
}

export function initChatWallpaper({
  doc,
  win = globalThis.window,
  client,
  currentConv,
  onConvPatched,
  onError,
} = {}) {
  const $ = (id) => (doc ? doc.getElementById(id) : null);
  const els = {
    apply: $('chat-wallpaper-apply'),
    preview: $('chat-wallpaper-preview'),
    previewPhoto: $('chat-wallpaper-preview-photo'),
    previewDim: $('chat-wallpaper-preview-dim'),
    openBtn: $('chat-wallpaper-btn'),
    stage: $('chat-messages-stage'),
    layer: $('chat-wallpaper-layer'),
    img: $('chat-wallpaper-img'),
    scrim: $('chat-wallpaper-scrim'),
    dialog: $('chat-wallpaper-dialog'),
    closeBtn: $('chat-wallpaper-close'),
    title: $('chat-wallpaper-title'),
    subtitle: $('chat-wallpaper-subtitle'),
    swatches: $('chat-wallpaper-swatches'),
    dimLabel: $('chat-wallpaper-dim-label'),
    dimValue: $('chat-wallpaper-dim-value'),
    dimSlider: $('chat-wallpaper-dim'),
    fileInput: $('chat-wallpaper-file'),
    uploadBtn: $('chat-wallpaper-upload-btn'),
    resetBtn: $('chat-wallpaper-reset-btn'),
    status: $('chat-wallpaper-status'),
  };

  let draft;
  let previewUrl;
  let generation = 0;
  let lang = 'vi';
  let busy = false;
  let statusMsg = '';
  let photoSeq = 0;
  let currentConvKey = '';
  const photoCache = new Map();
  let swatchBuilt = false;
  const swatchButtons = [];

  const t = (key) => resolveCopy(COPY, lang, 'wallpaper')[key] || COPY.en[key] || COPY.vi[key] || key;

  function revokeAllPhotos() {
    const revoke = win?.URL?.revokeObjectURL || globalThis.URL?.revokeObjectURL;
    if (typeof revoke === 'function') {
      for (const url of photoCache.values()) {
        try { revoke(url); } catch { /* noop */ }
      }
    }
    photoCache.clear();
  }

  function rememberPhoto(cacheKey, url) {
    if (photoCache.has(cacheKey)) {
      photoCache.delete(cacheKey);
    }
    photoCache.set(cacheKey, url);
    if (photoCache.size > PHOTO_CACHE_LIMIT) {
      const oldestKey = photoCache.keys().next().value;
      const oldestUrl = photoCache.get(oldestKey);
      photoCache.delete(oldestKey);
      const revoke = win?.URL?.revokeObjectURL || globalThis.URL?.revokeObjectURL;
      if (typeof revoke === 'function' && oldestUrl) {
        try { revoke(oldestUrl); } catch { /* noop */ }
      }
    }
  }

  function ensureSwatches() {
    if (swatchBuilt || !els.swatches || !doc) return;
    swatchBuilt = true;
    const choices = [{ key: null, dataset: 'default' }, ...WALLPAPER_PRESETS.map((p) => ({ key: p.key, dataset: p.key }))];
    for (const item of choices) {
      const btn = doc.createElement('button');
      btn.type = 'button';
      btn.className = 'chat-wallpaper-swatch';
      btn.setAttribute('data-preset', item.dataset);
      btn.setAttribute('aria-pressed', 'false');
      btn.addEventListener('click', () => {
        preview(item.key, null, item.key ? Number(els.dimSlider?.value || 0) : 0);
      });
      swatchButtons.push({ btn, key: item.key });
      els.swatches.append(btn);
    }
    syncSwatchLabels();
  }

  function syncSwatchLabels() {
    for (const entry of swatchButtons) {
      let label;
      if (entry.key == null) {
        label = t('defaultName');
      } else {
        const preset = WALLPAPER_PRESETS.find((p) => p.key === entry.key);
        label = preset ? (preset[lang] || preset.en) : entry.key;
      }
      entry.btn.setAttribute('aria-label', label);
      entry.btn.title = label;
    }
  }

  function discard() {
    if (previewUrl) win.URL.revokeObjectURL(previewUrl);
    previewUrl = null;
    draft = null;
    if (els.previewPhoto) {
      els.previewPhoto.hidden = true;
      els.previewPhoto.removeAttribute('src');
    }
  }

  function preview(key, file, dim) {
    const conv = currentConv?.();
    if (!conv || busy) return;
    discard();
    statusMsg = '';
    draft = { id: conv.id, key, file, dim };
    if (file) previewUrl = win.URL.createObjectURL(file);
    renderDialogState(conv);
  }

  function renderDialogState(conv) {
    ensureSwatches();
    if (draft && draft.id !== conv?.id) discard();
    const activeKey = draft ? draft.key : conv?.wallpaperKey || null;
    const hasCustomPhoto = Boolean(draft?.file) || isPhotoKey(activeKey);
    const hasPreset = PRESET_SET.has(activeKey);
    const isActive = hasCustomPhoto || hasPreset;
    const dimStep = isActive ? normalizeDimStep(draft?.dim ?? conv?.wallpaperDim ?? 0) : 0;
    if (els.apply) {
      els.apply.textContent = t('apply');
      els.apply.disabled = busy || !draft;
      if (hasPreset) els.preview.setAttribute('data-preset', activeKey);
      else els.preview.removeAttribute('data-preset');
      const url = previewUrl || (hasCustomPhoto && !els.img?.hidden ? els.img?.src : null);
      els.previewPhoto.hidden = !url;
      if (url) els.previewPhoto.src = url;
      els.previewDim.setAttribute('data-dim', String(dimStep));
    }

    if (els.title) els.title.textContent = t('title');
    if (els.subtitle) els.subtitle.textContent = t('subtitle');
    if (els.dimLabel) els.dimLabel.textContent = t('dimLabel');
    if (els.dimValue) els.dimValue.textContent = `${dimStep}%`;
    if (els.dimSlider) {
      els.dimSlider.value = String(dimStep);
      els.dimSlider.disabled = busy || !isActive;
    }
    if (els.uploadBtn) {
      els.uploadBtn.textContent = t('uploadBtn');
      els.uploadBtn.disabled = busy || !conv;
    }
    if (els.resetBtn) {
      els.resetBtn.textContent = t('resetBtn');
      els.resetBtn.disabled = busy || !isActive;
    }
    for (const entry of swatchButtons) {
      const selected = !hasCustomPhoto && ((entry.key == null && !isActive) || entry.key === activeKey);
      entry.btn.classList.toggle('is-selected', selected);
      entry.btn.setAttribute('aria-pressed', selected ? 'true' : 'false');
      entry.btn.disabled = busy || !conv;
    }
    if (els.status) {
      els.status.textContent = busy ? t('saving') : statusMsg;
      els.status.hidden = !els.status.textContent;
    }
  }

  function renderStage(conv) {
    const key = conv?.wallpaperKey || null;
    const dim = Number.isFinite(Number(conv?.wallpaperDim)) ? Number(conv.wallpaperDim) : 0;
    const isPhoto = isPhotoKey(key);
    const isPreset = PRESET_SET.has(key);
    const hasWallpaper = Boolean(conv && (isPhoto || isPreset));
    currentConvKey = conv ? `${conv.id}|${key || ''}|${dim}` : '';

    if (els.stage) {
      els.stage.classList.toggle('has-wallpaper', hasWallpaper);
    }
    if (!hasWallpaper) {
      photoSeq += 1;
      if (els.layer) {
        els.layer.removeAttribute('data-preset');
        els.layer.removeAttribute('data-mode');
      }
      if (els.img) {
        els.img.removeAttribute('src');
        els.img.hidden = true;
      }
      if (els.scrim) {
        els.scrim.setAttribute('data-dim', '0');
      }
      return;
    }

    const minDim = isPhoto ? Math.max(20, normalizeDimStep(dim)) : normalizeDimStep(dim);
    if (els.scrim) {
      els.scrim.setAttribute('data-dim', String(minDim));
    }
    if (isPreset) {
      photoSeq += 1;
      if (els.layer) {
        els.layer.setAttribute('data-preset', key);
        els.layer.setAttribute('data-mode', 'preset');
      }
      if (els.img) {
        els.img.removeAttribute('src');
        els.img.hidden = true;
      }
      return;
    }

    if (els.layer) {
      els.layer.removeAttribute('data-preset');
      els.layer.setAttribute('data-mode', 'photo');
    }
    const version = photoVersion(key);
    const cacheKey = `${conv.id}:${version}`;
    const cached = photoCache.get(cacheKey);
    if (cached) {
      if (els.img) {
        els.img.src = cached;
        els.img.hidden = false;
      }
      return;
    }
    if (els.img) {
      els.img.hidden = true;
    }
    if (typeof client?.fetchConversationWallpaperBlob !== 'function') return;
    const seq = ++photoSeq;
    const expectedConvKey = currentConvKey;
    void client.fetchConversationWallpaperBlob(conv.id, version).then((blob) => {
      if (seq !== photoSeq || expectedConvKey !== currentConvKey) return;
      const createUrl = win?.URL?.createObjectURL || globalThis.URL?.createObjectURL;
      if (typeof createUrl !== 'function' || !blob) return;
      const objectUrl = createUrl(blob);
      rememberPhoto(cacheKey, objectUrl);
      if (els.img) {
        els.img.src = objectUrl;
        els.img.hidden = false;
        if (els.dialog?.open && !draft) renderDialogState(currentConv?.());
      }
    }).catch(() => {
      if (seq !== photoSeq || expectedConvKey !== currentConvKey) return;
      if (els.img) els.img.hidden = true;
    });
  }

  function apply(conv) {
    renderStage(conv);
    if (els.dialog?.open || els.dialog?.hasAttribute?.('open')) {
      renderDialogState(conv);
    }
  }

  async function handleSetKey(key, dim) {
    const conv = currentConv?.();
    if (!conv || busy || typeof client?.setConversationWallpaper !== 'function') return;
    const clampedDim = Math.max(0, Math.min(MAX_DIM_UI, Math.round(Number(dim) || 0)));
    const token = generation;
    busy = true;
    statusMsg = '';
    renderDialogState(conv);
    try {
      await client.setConversationWallpaper(conv.id, { key, dim: clampedDim });
      if (token !== generation) return;
      onConvPatched?.(conv.id, key, clampedDim);
    } catch (err) {
      if (token !== generation) return;
      statusMsg = onError?.(err) ? '' : t('saveError');
    } finally {
      if (token !== generation) return;
      busy = false;
      renderStage(currentConv?.());
      renderDialogState(currentConv?.());
    }
  }

  async function handleReset() {
    const conv = currentConv?.();
    if (!conv || busy || typeof client?.clearConversationWallpaper !== 'function') return;
    const token = generation;
    busy = true;
    statusMsg = '';
    renderDialogState(conv);
    try {
      await client.clearConversationWallpaper(conv.id);
      if (token !== generation) return;
      onConvPatched?.(conv.id, null, 0);
    } catch (err) {
      if (token !== generation) return;
      statusMsg = onError?.(err) ? '' : t('saveError');
    } finally {
      if (token !== generation) return;
      busy = false;
      renderStage(currentConv?.());
      renderDialogState(currentConv?.());
    }
  }

  async function handleFileSelected(file) {
    const conv = currentConv?.();
    if (!conv || !file || busy || typeof client?.uploadConversationWallpaperPhoto !== 'function') return;
    const allowedMime = new Set(['image/png', 'image/jpeg', 'image/webp']);
    if (!allowedMime.has(file.type) || file.size > 5 * 1024 * 1024) {
      statusMsg = t('invalidFile');
      renderDialogState(conv);
      return;
    }
    const dim = normalizeDimStep(draft?.dim ?? conv.wallpaperDim ?? 20);
    const token = generation;
    busy = true;
    statusMsg = '';
    renderDialogState(conv);
    try {
      const res = await client.uploadConversationWallpaperPhoto(conv.id, file, dim);
      if (token !== generation) return;
      onConvPatched?.(conv.id, res?.wallpaperKey || null, Number(res?.wallpaperDim || dim));
    } catch (err) {
      if (token !== generation) return;
      statusMsg = onError?.(err) ? '' : t('saveError');
    } finally {
      if (token !== generation) return;
      busy = false;
      if (els.fileInput) els.fileInput.value = '';
      renderStage(currentConv?.());
      renderDialogState(currentConv?.());
    }
  }

  function open() {
    const conv = currentConv?.();
    if (!conv || !els.dialog) return;
    discard();
    statusMsg = '';
    renderDialogState(conv);
    if (typeof els.dialog.showModal === 'function') {
      if (!els.dialog.open) els.dialog.showModal();
    } else {
      els.dialog.setAttribute('open', '');
    }
  }

  function close() {
    discard();
    if (!els.dialog) return;
    if (typeof els.dialog.close === 'function') {
      if (els.dialog.open) els.dialog.close();
    } else {
      els.dialog.removeAttribute('open');
    }
  }

  let labelsSynced = false;
  function sync(nextLang) {
    const langChanged = Boolean(nextLang) && nextLang !== lang;
    if (nextLang) lang = nextLang;
    // Header renders run on every message/presence event; only rewrite the
    // dialog chrome on a language change, first sync, or while it is open.
    if (labelsSynced && !langChanged && !els.dialog?.open) return;
    labelsSynced = true;
    if (els.openBtn) {
      const label = t('button');
      els.openBtn.setAttribute('aria-label', label);
      els.openBtn.title = label;
    }
    if (els.closeBtn) {
      const label = t('close');
      els.closeBtn.setAttribute('aria-label', label);
      els.closeBtn.title = label;
    }
    syncSwatchLabels();
    renderDialogState(currentConv?.());
  }

  function clear() {
    generation++;
    close();
    busy = false;
    statusMsg = '';
    photoSeq += 1;
    revokeAllPhotos();
    renderStage(null);
  }

  els.openBtn?.addEventListener('click', () => open());
  els.closeBtn?.addEventListener('click', () => close());
  els.dialog?.addEventListener('click', (event) => {
    if (event.target === els.dialog) close();
  });
  els.dimSlider?.addEventListener('input', () => {
    const val = normalizeDimStep(els.dimSlider.value);
    if (els.dimValue) els.dimValue.textContent = `${val}%`;
    els.previewDim?.setAttribute('data-dim', String(val));
  });
  els.dimSlider?.addEventListener('change', () => {
    const conv = currentConv?.();
    if (!conv || busy) return;
    const dim = normalizeDimStep(els.dimSlider.value);
    if (draft) draft.dim = dim;
    else if (conv.wallpaperKey) preview(conv.wallpaperKey, null, dim);
    renderDialogState(conv);
  });
  els.uploadBtn?.addEventListener('click', () => els.fileInput?.click());
  els.fileInput?.addEventListener('change', () => {
    const file = els.fileInput?.files?.[0];
    if (!file || busy) return;
    els.fileInput.value = '';
    if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type) || !file.size || file.size > 5 * 1024 * 1024) {
      discard();
      statusMsg = t('invalidFile');
      renderDialogState(currentConv?.());
      return;
    }
    preview(null, file, Math.max(20, normalizeDimStep(els.dimSlider?.value || 20)));
  });
  els.resetBtn?.addEventListener('click', () => preview(null, null, 0));
  els.dialog?.addEventListener('cancel', discard);
  els.apply?.addEventListener('click', async () => {
    if (busy || !draft || draft.id !== currentConv?.()?.id) return;
    const next = draft;
    if (next.file) await handleFileSelected(next.file);
    else if (next.key) await handleSetKey(next.key, next.dim);
    else await handleReset();
    if (draft === next && !statusMsg) close();
  });

  return {
    apply,
    open,
    close,
    sync,
    clear,
  };
}
