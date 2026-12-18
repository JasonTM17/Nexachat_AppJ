import { safeAvatarFilePath } from './social-media.js';
import { WALLPAPER_PRESETS } from './social-wallpaper.js';
import { SocialSessionError } from './social-client.js';

const copy = {
  vi: {
    avatar: 'Đổi ảnh đại diện', cover: 'Đổi ảnh bìa', background: 'Hình nền Social',
    profile: 'Xem hồ sơ công khai', save: 'Áp dụng', publish: 'Lưu ảnh công khai', saving: 'Đang lưu…',
    cancel: 'Hủy', choose: 'Chọn ảnh', reset: 'Mặc định', remove: 'Gỡ ảnh bìa', position: 'Vị trí ảnh',
    format: 'JPG, PNG, WebP · Tối đa 5 MB', invalid: 'Ảnh không hợp lệ hoặc quá lớn. Hãy chọn ảnh khác.',
    failed: 'Không lưu được thay đổi. Vui lòng thử lại.', resetHint: 'Lưu để trở về nền mặc định.',
    personal: 'Chỉ bạn thấy trên trình duyệt này. Nền chat dùng chung được đổi trong Tùy chọn trò chuyện.',
    public: 'Ảnh công khai. Người xem hồ sơ của bạn trên NexaChat sẽ thấy ảnh này.',
  },
  en: {
    avatar: 'Change profile photo', cover: 'Change cover', background: 'Social wallpaper',
    profile: 'View public profile', save: 'Apply', publish: 'Save public photo', saving: 'Saving…',
    cancel: 'Cancel', choose: 'Choose photo', reset: 'Default', remove: 'Remove cover', position: 'Photo position',
    format: 'JPG, PNG, WebP · Up to 5 MB', invalid: 'Invalid or oversized image. Choose another photo.',
    failed: 'Could not save changes. Please try again.', resetHint: 'Save to restore the default background.',
    personal: 'Only you see this in this browser. Change the shared chat wallpaper in Conversation settings.',
    public: 'Public photo. People who view your NexaChat profile will see this image.',
  },
};

// Only personal backgrounds are kept locally. Store blobs directly, never data URLs in localStorage.
async function personalBackground(userId, value) {
  const db = await new Promise((resolve, reject) => {
    const request = indexedDB.open('nexa.appearance', 1);
    request.onupgradeneeded = () => request.result.createObjectStore('wallpapers');
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
  try {
    return await new Promise((resolve, reject) => {
      const tx = db.transaction('wallpapers', value === undefined ? 'readonly' : 'readwrite');
      const store = tx.objectStore('wallpapers');
      const op = value === undefined ? store.get(userId) : value ? store.put(value, userId) : store.delete(userId);
      tx.oncomplete = () => resolve(op.result);
      tx.onabort = () => reject(tx.error);
    });
  } finally { db.close(); }
}

function crop(bitmap, kind, position) {
  const canvas = document.createElement('canvas');
  const ratio = kind === 'cover' ? 3 : kind === 'avatar' ? 1 : innerWidth / innerHeight;
  const w = Math.min(bitmap.width, bitmap.height * ratio);
  const h = Math.min(bitmap.height, bitmap.width / ratio);
  const scale = Math.min(1, (kind === 'avatar' ? 640 : 1600) / Math.max(w, h));
  canvas.width = Math.max(1, Math.round(w * scale));
  canvas.height = Math.max(1, Math.round(h * scale));
  const ctx = canvas.getContext('2d', { alpha: false });
  ctx.fillStyle = '#fff';
  ctx.fillRect(0, 0, canvas.width, canvas.height);
  ctx.drawImage(bitmap, (bitmap.width - w) * position, (bitmap.height - h) * position,
    w, h, 0, 0, canvas.width, canvas.height);
  return new Promise((resolve, reject) => canvas.toBlob(
    blob => blob && blob.size <= 2 * 1024 * 1024 ? resolve(blob) : reject(new Error('image')),
    'image/jpeg', .9));
}

export function initAppearance({ $, document, client, updateProfile, openProfile, expire }) {
  const dialog = $('look-dialog');
  if (!dialog?.showModal || !$('look-preview')?.querySelector('img')) return null;
  const preview = $('look-preview');
  const layer = $('personal-wallpaper');
  const input = $('look-file');
  const position = $('look-position');
  const save = $('look-save');
  const reset = $('look-reset');
  const status = $('look-status');
  const presets = $('look-presets');
  let language = 'vi';
  let userId;
  let hasCover = false;
  let kind;
  let bitmap;
  let selection;
  let busy = false;
  let revision = 0;
  let session = 0;
  let backgroundVersion = 0;
  const t = key => copy[language][key];
  const urls = new Map();

  function paint(node, value) {
    const img = node.querySelector('img');
    const blob = value instanceof Blob;
    const preset = WALLPAPER_PRESETS.find(p => p.key === value);
    if (urls.has(node)) URL.revokeObjectURL(urls.get(node));
    urls.delete(node);
    img.removeAttribute('src');
    img.hidden = !blob;
    if (blob) {
      urls.set(node, URL.createObjectURL(value));
      img.src = urls.get(node);
    }
    if (preset) node.dataset.preset = preset.key;
    else delete node.dataset.preset;
    if (node === layer) layer.hidden = !(preset || blob);
  }

  async function setCover(id, url) {
    const node = $(id);
    // A failed file read does not mean the server stopped publishing the cover.
    if (id === 'account-cover') hasCover = Boolean(url);
    const path = safeAvatarFilePath(url);
    if (path && node.dataset.path === path) return;
    node.dataset.path = path || '';
    paint(node, null);
    if (!path || !userId) return;
    const token = session;
    try {
      const blob = await client.requestFile(path);
      if (session === token && node.dataset.path === path && blob.type.startsWith('image/')) paint(node, blob);
    } catch (error) {
      if (session !== token || node.dataset.path !== path) return;
      delete node.dataset.path;
      if (error instanceof SocialSessionError) expire();
    }
  }

  function clearDraft() {
    revision++;
    bitmap?.close();
    bitmap = null;
    input.value = '';
    selection = undefined;
    status.textContent = '';
    save.disabled = true;
    $('look-adjust').hidden = true;
    paint(preview, null);
    for (const btn of presets.children) btn.setAttribute('aria-pressed', 'false');
  }

  function sync() {
    const personal = kind === 'background';
    $('look-title').textContent = t(kind);
    $('look-scope').textContent = t(personal ? 'personal' : 'public');
    reset.textContent = t(personal ? 'reset' : 'remove');
    save.textContent = t(busy ? 'saving' : personal ? 'save' : selection === null ? 'remove' : 'publish');
    for (const button of dialog.querySelectorAll('button,input')) button.disabled = busy;
    save.disabled = busy || selection === undefined;
  }

  function choose(value) {
    if (busy) return;
    clearDraft();
    selection = value;
    paint(preview, value);
    for (const btn of presets.children) btn.setAttribute('aria-pressed', String(value === btn.dataset.preset));
    if (!value) status.textContent = t('resetHint');
    sync();
  }

  for (const preset of WALLPAPER_PRESETS) {
    const btn = document.createElement('button');
    btn.className = 'chat-wallpaper-swatch';
    btn.type = 'button';
    btn.dataset.preset = preset.key;
    btn.addEventListener('click', () => choose(preset.key));
    presets.append(btn);
  }

  function open(next) {
    if (!userId || busy) return;
    clearDraft();
    kind = next;
    dialog.dataset.kind = kind;
    presets.hidden = kind !== 'background';
    reset.hidden = kind === 'avatar' || (kind === 'cover' && !hasCover);
    const original = kind === 'cover' ? $('account-cover') : kind === 'background' ? layer : null;
    if (original) {
      const key = original.dataset.preset;
      if (key) {
        paint(preview, key);
        for (const btn of presets.children) btn.setAttribute('aria-pressed', String(key === btn.dataset.preset));
      } else if (urls.has(original)) {
        const img = preview.querySelector('img');
        img.src = urls.get(original);
        img.hidden = false;
      }
    }
    sync();
    dialog.showModal();
  }

  async function renderCrop() {
    if (!bitmap || busy) return;
    const token = ++revision;
    save.disabled = true;
    selection = undefined;
    try {
      const result = await crop(bitmap, kind, position.valueAsNumber / 100);
      if (token !== revision) return;
      selection = result;
      paint(preview, result);
      sync();
    } catch {
      if (token === revision) status.textContent = t('invalid');
    }
  }

  input.addEventListener('change', async () => {
    const file = input.files[0];
    if (!file || busy) return;
    clearDraft();
    const token = revision;
    try {
      if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type) || file.size > 5 * 1024 * 1024) {
        throw new Error('invalid');
      }
      const image = await createImageBitmap(file);
      if (token !== revision) { image.close(); return; }
      bitmap = image;
      position.value = '50';
      $('look-adjust').hidden = false;
      await renderCrop();
    } catch {
      if (token === revision) status.textContent = t('invalid');
    }
  });
  position.addEventListener('input', renderCrop);
  $('look-choose').addEventListener('click', () => input.click());
  reset.addEventListener('click', () => choose(null));
  save.addEventListener('click', async () => {
    if (!userId || busy || selection === undefined) return;
    const token = session;
    busy = true;
    sync();
    try {
      if (kind === 'background') {
        backgroundVersion++;
        await personalBackground(userId, selection);
        if (token === session) paint(layer, selection);
      } else {
        const key = kind === 'cover' ? 'coverUrl' : 'avatarUrl';
        const form = new FormData();
        if (selection) form.append('file', selection, kind + '.jpg');
        const result = await client.request('/account/' + kind,
          selection ? { method: 'POST', body: form } : { method: 'DELETE' });
        if (token !== session) return;
        const path = selection ? safeAvatarFilePath(result?.[key]) : null;
        if (selection && !path) throw new Error('image');
        updateProfile({ [key]: path });
      }
      if (token === session) dialog.close();
    } catch (error) {
      if (token !== session) return;
      if (error instanceof SocialSessionError) expire();
      else status.textContent = t('failed');
    } finally {
      if (token === session) { busy = false; sync(); }
    }
  });

  $('avatar-open').onclick = () => open('avatar');
  $('cover-open').onclick = () => open('cover');
  $('account-background').onclick = () => open('background');
  $('background-open').onclick = () => open('background');
  $('public-preview').onclick = event => openProfile(userId, event.currentTarget);
  $('look-close').onclick = () => dialog.close();
  dialog.addEventListener('cancel', event => { if (busy) event.preventDefault(); });
  dialog.addEventListener('click', event => { if (!busy && event.target === dialog) dialog.close(); });
  dialog.addEventListener('close', clearDraft);

  return {
    setCover,
    translate(lang) {
      language = lang === 'en' ? 'en' : 'vi';
      for (const el of document.querySelectorAll('[data-look]')) el.textContent = t(el.dataset.look);
      for (const [index, btn] of Array.from(presets.children).entries()) {
        btn.title = WALLPAPER_PRESETS[index][language];
        btn.setAttribute('aria-label', btn.title);
      }
      if (dialog.open) sync();
    },
    setViewer(id) {
      session++;
      userId = id;
      const token = ++backgroundVersion;
      busy = false;
      dialog.close();
      clearDraft();
      paint(layer, null);
      setCover('account-cover', null);
      setCover('author-cover', null);
      $('background-open').hidden = !id;
      if (id) void personalBackground(id).then(value => {
        if (token === backgroundVersion) paint(layer, value);
      }).catch(() => { /* Keep the default if private storage is unavailable. */ });
    },
  };
}
