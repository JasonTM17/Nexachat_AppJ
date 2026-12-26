import { resolveCopy } from './i18n/registry.js';
import { SocialSessionError } from './social-client.js';

const copy = {
  vi: {
    title: 'Quyền riêng tư và thông báo', scope: 'Áp dụng trên mọi thiết bị của bạn.',
    privacy: 'Trò chuyện', presence: 'Trạng thái hoạt động',
    online: 'Cho người khác biết khi bạn trực tuyến.',
    seen: 'Hiển thị “Đã xem”', receipts: 'Khi tắt, bạn cũng không thấy ai đã đọc tin của mình.',
    push: 'Thông báo trên điện thoại', social: 'Hoạt động trên Social',
    activity: 'Nhận thông báo về lượt thích và bình luận.',
    streak: 'Nhắc giữ chuỗi', reminders: 'Nhắc bạn nhắn tin trước khi chuỗi trò chuyện kết thúc.',
    email: 'Thông báo qua email',
    emailHint: 'Nhận cập nhật ứng dụng và tin quan trọng qua email. Mã bảo mật vẫn luôn được gửi.',
    browser: 'Thông báo trên trình duyệt', browserEnable: 'Bật thông báo',
    browserDefault: 'Chưa bật trên trình duyệt này.',
    browserGranted: 'Đã bật trên trình duyệt này.',
    browserDenied: 'Trình duyệt đang chặn. Hãy cho phép trong cài đặt trang web.',
    browserUnsupported: 'Trình duyệt này không hỗ trợ thông báo.',
    browserRequesting: 'Đang xin quyền…',
    close: 'Đóng', cancel: 'Hủy', save: 'Lưu thay đổi', loading: 'Đang tải cài đặt…',
    saving: 'Đang lưu…', saved: 'Đã lưu thay đổi.', retry: 'Tải lại',
    failed: 'Chưa tải được cài đặt.', uncertain: 'Chưa xác nhận được thay đổi. Tải lại để kiểm tra.',
  },
  en: {
    title: 'Privacy and notifications', scope: 'These settings apply to your account on all devices.',
    privacy: 'Chat', presence: 'Show online status', online: 'Let others see when you are online.',
    seen: 'Read receipts', receipts: 'Turn this off to hide read receipts in both directions.',
    push: 'Mobile notifications', social: 'Social activity', activity: 'Get notified about likes and comments.',
    streak: 'Streak reminders', reminders: 'Get a reminder to send a message before a chat streak ends.',
    email: 'Email notifications',
    emailHint: 'Receive app updates and announcements by email. Security codes are always sent.',
    browser: 'Browser notifications', browserEnable: 'Enable notifications',
    browserDefault: 'Not enabled on this browser.',
    browserGranted: 'Enabled on this browser.',
    browserDenied: 'Blocked by the browser. Allow notifications in site settings.',
    browserUnsupported: 'This browser does not support notifications.',
    browserRequesting: 'Requesting permission…',
    close: 'Close', cancel: 'Cancel', save: 'Save changes', loading: 'Loading settings…',
    saving: 'Saving…', saved: 'Changes saved.', retry: 'Reload',
    failed: 'Could not load settings.', uncertain: 'Changes unconfirmed. Reload to check your settings.',
  },
};

export function initPreferences({ $, client, expireSession, win = globalThis.window }) {
  const get = key => $('prefs-' + key);
  const maybeGet = key => {
    try {
      return $('prefs-' + key);
    } catch {
      return null;
    }
  };
  const dialog = get('dialog');
  if (!dialog?.showModal) return null;
  const open = get('open');
  const close = get('close');
  const save = get('save');
  const browserLabel = maybeGet('browser');
  const browserState = maybeGet('browser-state');
  const browserEnable = maybeGet('browser-enable');
  const fields = ['showPresence', 'showSeen', 'socialNotifications', 'streakReminders', 'emailNotifications'];
  let text = copy.vi;
  let statusKey = '';
  let controller;
  let snapshot;
  let values;
  let saving = false;
  let browserBusy = false;
  let browserPermissionOverride = null;

  const browserPermissions = ['default', 'granted', 'denied'];

  function browserApi() {
    const Impl = win?.Notification;
    return typeof Impl === 'function' || (Impl && typeof Impl === 'object') ? Impl : null;
  }

  function browserPermission() {
    const Impl = browserApi();
    if (!Impl) return 'unsupported';
    const live = Impl.permission;
    if (browserPermissions.includes(live)) return live;
    const permission = browserPermissionOverride || live || 'default';
    return browserPermissions.includes(permission) ? permission : 'default';
  }

  function browserStatusKey(permission) {
    if (permission === 'unsupported') return 'browserUnsupported';
    if (permission === 'granted') return 'browserGranted';
    if (permission === 'denied') return 'browserDenied';
    return 'browserDefault';
  }

  function updateBrowser() {
    const permission = browserPermission();
    if (browserState) browserState.textContent = text[browserStatusKey(permission)];
    if (!browserEnable) return;
    const canRequest = permission === 'default'
      && typeof browserApi()?.requestPermission === 'function';
    browserEnable.hidden = !canRequest;
    browserEnable.disabled = !canRequest || browserBusy;
    browserEnable.textContent = browserBusy ? text.browserRequesting : text.browserEnable;
  }

  async function requestBrowserPermission() {
    const Impl = browserApi();
    if (browserBusy || !Impl || typeof Impl.requestPermission !== 'function') return;
    if (browserPermission() !== 'default') return;
    browserBusy = true;
    updateBrowser();
    try {
      const result = await Impl.requestPermission();
      browserPermissionOverride = browserPermissions.includes(result) ? result : null;
    } catch {
      browserPermissionOverride = null;
    }
    browserBusy = false;
    updateBrowser();
  }

  function translate(lang) {
    text = resolveCopy(copy, lang, 'preferences');
    get('label').textContent = text.title;
    for (const key of ['title', 'scope', 'privacy', 'presence', 'online', 'seen', 'receipts',
      'push', 'social', 'activity', 'streak', 'reminders', 'email', 'emailHint']) get(key).textContent = text[key];
    if (browserLabel) browserLabel.textContent = text.browser;
    updateBrowser();
    if (dialog.open) update(statusKey);
  }

  function changes() {
    return Object.fromEntries(fields.filter(key => get(key).checked !== values[key])
      .map(key => [key, get(key).checked]));
  }

  function update(status = '') {
    statusKey = status;
    const dirty = snapshot && Object.keys(changes()).length > 0;
    get('status').textContent = statusKey ? text[statusKey] : '';
    get('options').hidden = !snapshot;
    for (const key of fields) get(key).disabled = !snapshot || saving;
    save.disabled = Boolean(controller || (snapshot && !dirty));
    save.textContent = snapshot || controller ? text.save : text.retry;
    close.disabled = saving;
    close.textContent = dirty ? text.cancel : text.close;
  }

  function reset() {
    controller?.abort();
    controller = snapshot = values = null;
    saving = false;
    for (const key of fields) get(key).checked = false;
    update();
  }

  async function request() {
    if (controller || !dialog.open) return;
    const patch = snapshot && changes();
    if (patch && !Object.keys(patch).length) return;
    controller = new AbortController();
    const active = controller;
    const { signal } = active;
    const timeout = setTimeout(() => {
      if (controller !== active || !dialog.open) return;
      reset();
      update(patch ? 'uncertain' : 'failed');
      save.focus();
    }, 15000);
    saving = Boolean(patch);
    update(saving ? 'saving' : 'loading');
    try {
      const result = patch ? await snapshot.save(patch, { signal })
        : await client.getCommunicationSettings({ signal });
      if (signal.aborted || !dialog.open) return;
      if (!patch) snapshot = result;
      values = patch ? result : result.values;
      for (const key of fields) get(key).checked = values[key];
      controller = null;
      saving = false;
      update(patch ? 'saved' : '');
      if (patch) close.focus();
    } catch (error) {
      if (signal.aborted || !dialog.open) return;
      reset();
      if (error instanceof SocialSessionError) return expireSession();
      update(patch ? 'uncertain' : 'failed');
      save.focus();
    } finally {
      clearTimeout(timeout);
    }
  }

  open.addEventListener('click', () => {
    if (open.hidden || dialog.open) return;
    $('settings-disclosure').open = false;
    $('settings-trigger').focus();
    reset();
    dialog.showModal();
    updateBrowser();
    void request();
  });
  browserEnable?.addEventListener('click', () => { void requestBrowserPermission(); });
  for (const key of fields) get(key).addEventListener('change', () => update());
  save.addEventListener('click', request);
  close.addEventListener('click', () => dialog.close());
  dialog.addEventListener('cancel', event => { if (saving) event.preventDefault(); });
  dialog.addEventListener('close', () => { if (!dialog.open) reset(); });

  return {
    translate,
    setSignedIn(active) {
      reset();
      if (dialog.open) dialog.close();
      open.hidden = !active;
    },
  };
}
