import { resolveCopy } from './i18n/registry.js';
import { createBackground } from './personal-background.js';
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
    removeHint: 'Ảnh bìa sẽ được gỡ khỏi hồ sơ công khai. Hình nền cá nhân vẫn giữ nguyên.',
    account: 'Đồng bộ trên các thiết bị của tôi',
    private: 'Chỉ bạn thấy. Khi áp dụng, nền này sẽ được lưu vào tài khoản riêng của bạn.',
    stopSync: 'Áp dụng để xóa nền đồng bộ trên mọi thiết bị và chỉ lưu lựa chọn ở trình duyệt này.',
    resetSync: 'Áp dụng để gỡ nền đồng bộ trên mọi thiết bị và đặt lại nền của trình duyệt này.',
    localOnly: 'Chưa kết nối được tài khoản. Bạn vẫn có thể lưu nền trên trình duyệt này.',
    conflict: 'Nền vừa thay đổi trên thiết bị khác. Đóng rồi mở lại để xem trước khi lưu.',
    smaller: 'Ảnh quá lớn để đồng bộ. Chọn ảnh khác hoặc lưu trên trình duyệt này.',
    personal: 'Chỉ bạn thấy trên trình duyệt này. Nền chat dùng chung được đổi trong Tùy chọn trò chuyện.',
    public: 'Ảnh công khai. Người xem hồ sơ của bạn trên NexaChat sẽ thấy ảnh này.',
  },
  en: {
    avatar: 'Change profile photo', cover: 'Change cover', background: 'Social wallpaper',
    profile: 'View public profile', save: 'Apply', publish: 'Save public photo', saving: 'Saving…',
    cancel: 'Cancel', choose: 'Choose photo', reset: 'Default', remove: 'Remove cover', position: 'Photo position',
    format: 'JPG, PNG, WebP · Up to 5 MB', invalid: 'Invalid or oversized image. Choose another photo.',
    failed: 'Could not save changes. Please try again.', resetHint: 'Save to restore the default background.',
    removeHint: 'Your cover will be removed from your public profile. Your personal wallpaper will stay the same.',
    account: 'Sync across my devices',
    private: 'Only you can see this. Applying saves this wallpaper to your private account.',
    stopSync: 'Apply to remove the synced wallpaper on all devices and keep this choice in this browser only.',
    resetSync: 'Apply to remove the synced wallpaper on all devices and reset this browser’s background.',
    localOnly: 'Account unavailable. You can still save a background in this browser.',
    conflict: 'Your wallpaper changed elsewhere. Close and reopen to review it before saving.',
    smaller: 'Photo too large to sync. Choose another or save it in this browser.',
    personal: 'Only you see this in this browser. Change the shared chat wallpaper in Conversation settings.',
    public: 'Public photo. People who view your NexaChat profile will see this image.',
  },
};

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
  return new Promise((resolve, reject) => {
    function render(quality) {
      canvas.toBlob(blob => {
        if (kind === 'background' && blob?.size > 512 * 1024 && quality > .6) {
          render(quality - .12);
        } else if (blob && blob.size <= 2 * 1024 * 1024) resolve(blob);
        else reject(new Error('image'));
      }, 'image/jpeg', quality);
    }
    render(.9);
  });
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
  const account = $('look-sync');
  let background;
  let conflict = false;
  let checking = false;
  let decoding = false;
  let invalidImage = false;
  function refreshBackground(force) {
    const target = background;
    if (!target || busy) return;
    return target.refresh(force).catch(error => {
      if (target === background && error instanceof SocialSessionError) expire();
    });
  }
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden && !dialog.open) void refreshBackground(false);
  });
  const t = key => resolveCopy(copy, language, 'appearance')[key];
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
    decoding = false;
    invalidImage = false;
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
    $('look-sync-row').hidden = !personal;
    const scope = !personal ? 'public' : !background?.available ? 'localOnly'
      : background.synced && selection === null ? 'resetSync'
      : account.checked ? 'private' : background.synced ? 'stopSync' : 'personal';
    $('look-scope').textContent = t(scope);
    reset.textContent = t(personal ? 'reset' : 'remove');
    save.textContent = t(busy ? 'saving' : personal ? 'save' : selection === null ? 'remove' : 'publish');
    for (const button of dialog.querySelectorAll('button,input')) button.disabled = busy;
    account.disabled = busy || checking || decoding || !background?.available || selection === null;
    save.disabled = busy || decoding || conflict || (personal && checking) || selection === undefined;
  }

  function choose(value) {
    if (busy) return;
    clearDraft();
    selection = value;
    paint(preview, value);
    for (const btn of presets.children) btn.setAttribute('aria-pressed', String(value === btn.dataset.preset));
    if (value === null) status.textContent = t(kind === 'cover' ? 'removeHint' : 'resetHint');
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
    checking = conflict = false;
    if (kind === 'background') {
      checking = true;
      const owner = background;
      account.checked = owner.synced;
      refreshBackground(true).finally(() => {
        if (background !== owner || !dialog.open || kind !== 'background') return;
        checking = false;
        account.checked = owner.synced;
        if (selection === undefined && !bitmap) paint(preview, owner.current);
        for (const btn of presets.children) btn.setAttribute('aria-pressed',
          String((selection === undefined ? owner.current : selection) === btn.dataset.preset));
        sync();
      });
    }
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
    decoding = true;
    account.disabled = true;
    save.disabled = true;
    selection = undefined;
    try {
      const result = await crop(bitmap, kind, position.valueAsNumber / 100);
      if (token !== revision) return;
      selection = result;
      paint(preview, result);
      decoding = false;
      if (invalidImage) {
        invalidImage = false;
        status.textContent = '';
      }
      sync();
    } catch {
      if (token !== revision) return;
      decoding = false;
      invalidImage = true;
      status.textContent = t('invalid');
      sync();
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
      decoding = true;
      account.disabled = true;
      const image = await createImageBitmap(file);
      if (token !== revision) { image.close(); return; }
      bitmap = image;
      position.value = '50';
      $('look-adjust').hidden = false;
      await renderCrop();
    } catch {
      if (token !== revision) return;
      decoding = false;
      invalidImage = true;
      status.textContent = t('invalid');
      sync();
    }
  });
  account.addEventListener('change', () => {
    if (!decoding && selection === undefined && background.current) choose(background.current);
    else sync();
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
        await background.save(selection, account.checked);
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
      else if (kind === 'background' && error.status === 409) {
        conflict = true;
        status.textContent = t('conflict');
      } else status.textContent = t(error instanceof RangeError || error.status === 413 ? 'smaller' : 'failed');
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
      background?.dispose();
      background = id ? createBackground(client, id, value => paint(layer, value)) : null;
      const token = session;
      busy = false;
      dialog.close();
      clearDraft();
      paint(layer, null);
      setCover('account-cover', null);
      setCover('author-cover', null);
      $('background-open').hidden = !id;
      background?.start().catch(error => {
        if (token === session && error instanceof SocialSessionError) expire();
      });
    },
  };
}
