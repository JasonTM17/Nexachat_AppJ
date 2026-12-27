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
    quietHours: 'Giờ im lặng',
    quietHoursHint: 'Tạm dừng thông báo tin nhắn và hoạt động theo khung giờ. Cuộc gọi vẫn đổ chuông.',
    quietHoursStartLabel: 'Bắt đầu',
    quietHoursEndLabel: 'Kết thúc',
    pushMuteLabel: 'Tắt nhanh thông báo',
    muteOff: 'Không tắt',
    mute1h: 'Trong 1 giờ',
    mute8h: 'Trong 8 giờ',
    mute24h: 'Trong 24 giờ',
    muteActivePrefix: 'Đang tạm tắt đến ',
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
    quietHours: 'Quiet hours',
    quietHoursHint: 'Silence message and activity pushes during your schedule. Calls still ring.',
    quietHoursStartLabel: 'Start',
    quietHoursEndLabel: 'End',
    pushMuteLabel: 'Quick mute',
    muteOff: 'Off',
    mute1h: 'For 1 hour',
    mute8h: 'For 8 hours',
    mute24h: 'For 24 hours',
    muteActivePrefix: 'Muted until ',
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

function minuteToTime(minute) {
  const clamped = Number.isInteger(minute) ? Math.max(0, Math.min(1439, minute)) : 0;
  const hh = String(Math.floor(clamped / 60)).padStart(2, '0');
  const mm = String(clamped % 60).padStart(2, '0');
  return `${hh}:${mm}`;
}

function timeToMinute(raw, fallback) {
  if (typeof raw !== 'string') return fallback;
  const match = /^(\d{1,2}):(\d{2})$/.exec(raw.trim());
  if (!match) return fallback;
  const hh = Number(match[1]);
  const mm = Number(match[2]);
  if (hh < 0 || hh > 23 || mm < 0 || mm > 59) return fallback;
  return hh * 60 + mm;
}

function localTimezone() {
  try {
    return Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
  } catch {
    return 'UTC';
  }
}

function muteHours(choice) {
  if (choice === '1h') return 1;
  if (choice === '8h') return 8;
  if (choice === '24h') return 24;
  return 0;
}

export function urlBase64ToUint8Array(base64String) {
  const padding = '='.repeat((4 - (base64String.length % 4)) % 4);
  const base64 = (base64String + padding).replace(/-/g, '+').replace(/_/g, '/');
  const raw = atob(base64);
  const out = new Uint8Array(raw.length);
  for (let i = 0; i < raw.length; i += 1) out[i] = raw.charCodeAt(i);
  return out;
}

function arrayBufferToBase64Url(buffer) {
  const bytes = new Uint8Array(buffer);
  let binary = '';
  for (let i = 0; i < bytes.length; i += 1) binary += String.fromCharCode(bytes[i]);
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/g, '');
}

export function initPreferences({
  $,
  client,
  expireSession,
  win = globalThis.window,
  getWebPushPublicKey = () => null,
}) {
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
  const quietSwitch = maybeGet('quietHoursEnabled');
  const quietRange = maybeGet('quietHoursRange');
  const quietStart = maybeGet('quietHoursStart');
  const quietEnd = maybeGet('quietHoursEnd');
  const pushMuteSelect = maybeGet('pushMute');
  const pushMuteState = maybeGet('pushMuteState');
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

  function updateMuteHint() {
    if (!pushMuteState) return;
    const mutedUntil = values?.pushMutedUntil;
    if (typeof mutedUntil === 'string' && Date.parse(mutedUntil) > Date.now()) {
      const date = new Date(mutedUntil);
      const hh = String(date.getHours()).padStart(2, '0');
      const mm = String(date.getMinutes()).padStart(2, '0');
      pushMuteState.textContent = `${text.muteActivePrefix}${hh}:${mm}`;
    } else {
      pushMuteState.textContent = '';
    }
  }

  async function syncWebPushSubscription() {
    if (browserPermission() !== 'granted') return;
    if (typeof client?.subscribeWebPush !== 'function') return;
    const vapidKey = String(getWebPushPublicKey?.() || '').trim();
    if (!vapidKey) return;
    const sw = win?.navigator?.serviceWorker;
    if (!sw?.ready) return;
    try {
      const registration = await sw.ready;
      if (!registration?.pushManager) return;
      let subscription = await registration.pushManager.getSubscription();
      if (!subscription) {
        subscription = await registration.pushManager.subscribe({
          userVisibleOnly: true,
          applicationServerKey: urlBase64ToUint8Array(vapidKey),
        });
      }
      const p256dhBuf = subscription?.getKey?.('p256dh');
      const authBuf = subscription?.getKey?.('auth');
      if (!subscription?.endpoint || !p256dhBuf || !authBuf) return;
      await client.subscribeWebPush({
        endpoint: subscription.endpoint,
        p256dh: arrayBufferToBase64Url(p256dhBuf),
        auth: arrayBufferToBase64Url(authBuf),
      });
    } catch {
      // Push subscription is best-effort; permission status UI stays accurate.
    }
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
      if (browserPermissionOverride === 'granted') {
        void syncWebPushSubscription();
      }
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
    for (const key of ['quietHours', 'quietHoursHint', 'quietHoursStartLabel', 'quietHoursEndLabel',
      'pushMuteLabel', 'muteOff', 'mute1h', 'mute8h', 'mute24h']) {
      const el = maybeGet(key);
      if (el && text[key]) el.textContent = text[key];
    }
    updateMuteHint();
    if (browserLabel) browserLabel.textContent = text.browser;
    updateBrowser();
    if (dialog.open) update(statusKey);
  }

  function changes() {
    const patch = Object.fromEntries(fields.filter(key => get(key).checked !== values[key])
      .map(key => [key, get(key).checked]));
    if (quietSwitch && typeof values.quietHoursEnabled === 'boolean') {
      const nextEnabled = Boolean(quietSwitch.checked);
      const nextStart = quietStart ? timeToMinute(quietStart.value, values.quietHoursStartMinute ?? 1380) : (values.quietHoursStartMinute ?? 1380);
      const nextEnd = quietEnd ? timeToMinute(quietEnd.value, values.quietHoursEndMinute ?? 420) : (values.quietHoursEndMinute ?? 420);
      if (nextEnabled !== values.quietHoursEnabled) {
        patch.quietHoursEnabled = nextEnabled;
        patch.quietHoursTimezone = localTimezone();
      }
      if (nextStart !== (values.quietHoursStartMinute ?? 1380)) {
        patch.quietHoursStartMinute = nextStart;
        patch.quietHoursTimezone = localTimezone();
      }
      if (nextEnd !== (values.quietHoursEndMinute ?? 420)) {
        patch.quietHoursEndMinute = nextEnd;
        patch.quietHoursTimezone = localTimezone();
      }
    }
    if (pushMuteSelect) {
      const choice = pushMuteSelect.value || 'off';
      const activeMute = typeof values.pushMutedUntil === 'string' && Date.parse(values.pushMutedUntil) > Date.now();
      if (choice === 'off' && activeMute) {
        patch.clearPushMute = true;
      } else if (muteHours(choice) > 0) {
        patch.pushMutedUntil = new Date(Date.now() + muteHours(choice) * 3600 * 1000).toISOString();
      }
    }
    return patch;
  }

  function syncControlsFromValues() {
    for (const key of fields) get(key).checked = Boolean(values?.[key]);
    if (quietSwitch) {
      const enabled = Boolean(values?.quietHoursEnabled);
      quietSwitch.checked = enabled;
      if (quietRange) quietRange.hidden = !enabled;
    }
    if (quietStart) quietStart.value = minuteToTime(values?.quietHoursStartMinute ?? 1380);
    if (quietEnd) quietEnd.value = minuteToTime(values?.quietHoursEndMinute ?? 420);
    if (pushMuteSelect) pushMuteSelect.value = 'off';
    updateMuteHint();
  }

  function update(status = '') {
    statusKey = status;
    const dirty = snapshot && Object.keys(changes()).length > 0;
    get('status').textContent = statusKey ? text[statusKey] : '';
    get('options').hidden = !snapshot;
    for (const key of fields) get(key).disabled = !snapshot || saving;
    if (quietSwitch) quietSwitch.disabled = !snapshot || saving;
    if (quietStart) quietStart.disabled = !snapshot || saving;
    if (quietEnd) quietEnd.disabled = !snapshot || saving;
    if (pushMuteSelect) pushMuteSelect.disabled = !snapshot || saving;
    if (quietRange && quietSwitch) quietRange.hidden = !quietSwitch.checked;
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
    if (quietSwitch) quietSwitch.checked = false;
    if (quietRange) quietRange.hidden = true;
    if (quietStart) quietStart.value = '23:00';
    if (quietEnd) quietEnd.value = '07:00';
    if (pushMuteSelect) pushMuteSelect.value = 'off';
    if (pushMuteState) pushMuteState.textContent = '';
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
      syncControlsFromValues();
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
  quietSwitch?.addEventListener('change', () => update());
  quietStart?.addEventListener('change', () => update());
  quietEnd?.addEventListener('change', () => update());
  pushMuteSelect?.addEventListener('change', () => update());
  save.addEventListener('click', request);
  close.addEventListener('click', () => dialog.close());
  dialog.addEventListener('cancel', event => { if (saving) event.preventDefault(); });
  dialog.addEventListener('close', () => { if (!dialog.open) reset(); });

  return {
    translate,
    syncWebPushSubscription,
    setSignedIn(active) {
      reset();
      if (dialog.open) dialog.close();
      open.hidden = !active;
      if (active && browserPermission() === 'granted') {
        void syncWebPushSubscription();
      }
    },
  };
}
