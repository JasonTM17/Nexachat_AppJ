import assert from 'node:assert/strict';
import test from 'node:test';
import { createDocument } from './dom-shim.mjs';
import { initPreferences } from '../../site/social/preferences.js';

/**
 * Focused regression for the preferences dialog while the site language changes.
 *
 * The dialog is rendered with the in-repo DOM shim plus a small <dialog>
 * polyfill. The fake client exposes deferred GET/PATCH responses so every test
 * can switch the language while a load or save is still in flight.
 */

const FIELDS = ['showPresence', 'showSeen', 'socialNotifications', 'streakReminders', 'emailNotifications'];
const STATIC_IDS = ['scope', 'privacy', 'presence', 'online', 'seen', 'receipts',
  'push', 'social', 'activity', 'streak', 'reminders', 'email', 'emailHint'];

const COPY = {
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
    close: 'Close', cancel: 'Cancel', save: 'Save changes', loading: 'Loading settings…',
    saving: 'Saving…', saved: 'Changes saved.', retry: 'Reload',
    failed: 'Could not load settings.', uncertain: 'Changes unconfirmed. Reload to check your settings.',
  },
};

function settings() {
  return { showPresence: true, showSeen: true, socialNotifications: false, streakReminders: false, emailNotifications: false };
}

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((res, rej) => { resolve = res; reject = rej; });
  return { promise, resolve, reject };
}

const flush = () => new Promise((resolve) => setImmediate(resolve));

function createServer(initial = settings()) {
  const state = { ...initial };
  const calls = { get: 0, save: [] };
  const pending = { get: [], save: [] };
  const rules = { holdGet: false, holdSave: false, failGet: false, failSave: false };
  const client = {
    getCommunicationSettings({ signal } = {}) {
      calls.get += 1;
      if (rules.failGet) {
        rules.failGet = false;
        return Promise.reject(new Error('offline'));
      }
      let gate = null;
      if (rules.holdGet) {
        rules.holdGet = false;
        gate = deferred();
        pending.get.push(gate);
      }
      const values = { ...state };
      return (gate ? gate.promise : Promise.resolve()).then(() => {
        if (signal?.aborted) throw new Error('aborted');
        return {
          values,
          save(patch, { signal: saveSignal } = {}) {
            calls.save.push({ ...patch });
            if (rules.failSave) {
              rules.failSave = false;
              return Promise.reject(new Error('offline'));
            }
            let saveGate = null;
            if (rules.holdSave) {
              rules.holdSave = false;
              saveGate = deferred();
              pending.save.push(saveGate);
            }
            return (saveGate ? saveGate.promise : Promise.resolve()).then(() => {
              if (saveSignal?.aborted) throw new Error('aborted');
              Object.assign(state, patch);
              return { ...state };
            });
          },
        };
      });
    },
  };
  return { state, calls, pending, rules, client };
}

function mount(server) {
  const document = createDocument();
  const byId = (id) => {
    const node = document.getElementById(id);
    if (!node) throw new Error(`missing prefs element #${id}`);
    return node;
  };
  const make = (tag, id, parent = document.body) => {
    const node = document.createElement(tag);
    node.textContent = '';
    if (id) node.setAttribute('id', id);
    parent.appendChild(node);
    return node;
  };

  const disclosure = make('details', 'settings-disclosure');
  disclosure.open = false;
  make('summary', 'settings-trigger', disclosure);
  const open = make('button', 'prefs-open', disclosure);
  make('span', 'prefs-label', open);

  const dialog = make('dialog', 'prefs-dialog');
  const title = make('h2', 'prefs-title', dialog);
  for (const key of STATIC_IDS) make('span', 'prefs-' + key, dialog);
  const options = make('div', 'prefs-options', dialog);
  options.hidden = true;
  const fields = {};
  for (const key of FIELDS) fields[key] = make('input', 'prefs-' + key, options);
  const status = make('p', 'prefs-status', dialog);
  const close = make('button', 'prefs-close', dialog);
  const save = make('button', 'prefs-save', dialog);
  save.disabled = true;

  dialog.open = false;
  dialog.showModal = () => {
    dialog.open = true;
    title.focus();
  };
  dialog.close = () => {
    if (!dialog.open) return;
    dialog.open = false;
    dialog.dispatchEvent({ type: 'close' });
  };

  let expired = 0;
  const preferences = initPreferences({
    $: byId,
    client: server.client,
    expireSession: () => { expired += 1; },
  });
  assert.ok(preferences, 'preferences module must initialise for the dialog');

  return {
    document, byId, preferences, dialog, title, open, close, save, status, options, fields,
    expired: () => expired,
  };
}

function cleanup(t, server) {
  t.after(async () => {
    for (const gate of [...server.pending.get, ...server.pending.save]) gate.resolve();
    await flush();
  });
}

test('preferences: language switch re-renders labels and buttons while preserving a dirty edit and focus', async (t) => {
  const server = createServer();
  cleanup(t, server);
  const ui = mount(server);
  ui.preferences.translate('vi');
  ui.open.click();
  await flush();

  assert.equal(ui.dialog.open, true);
  assert.equal(ui.options.hidden, false);
  assert.equal(ui.fields.showSeen.checked, true);
  assert.equal(ui.save.disabled, true);
  assert.equal(ui.save.textContent, COPY.vi.save);
  assert.equal(ui.close.textContent, COPY.vi.close);
  assert.equal(ui.status.textContent, '');

  const seen = ui.fields.showSeen;
  seen.focus();
  seen.checked = false;
  seen.dispatchEvent({ type: 'change' });
  assert.equal(ui.save.disabled, false);
  assert.equal(ui.close.textContent, COPY.vi.cancel);

  ui.preferences.translate('en');

  assert.equal(ui.title.textContent, COPY.en.title);
  assert.equal(ui.byId('prefs-label').textContent, COPY.en.title);
  for (const key of STATIC_IDS) assert.equal(ui.byId('prefs-' + key).textContent, COPY.en[key], key);
  assert.equal(ui.save.textContent, COPY.en.save);
  assert.equal(ui.close.textContent, COPY.en.cancel);
  assert.equal(ui.status.textContent, '');
  assert.equal(ui.dialog.open, true, 'language switch must not close the dialog');
  assert.equal(seen.checked, false, 'unsaved checkbox edit must survive the language switch');
  assert.equal(ui.document.activeElement, seen, 'focus must stay on the unsaved control');
  assert.equal(server.calls.get, 1, 'translation must not issue another load');
  assert.equal(server.calls.save.length, 0, 'translation must not save');

  ui.preferences.translate('vi');
  assert.equal(ui.title.textContent, COPY.vi.title);
  assert.equal(ui.save.textContent, COPY.vi.save);
  assert.equal(ui.close.textContent, COPY.vi.cancel);
  assert.equal(seen.checked, false);
  assert.equal(ui.document.activeElement, seen);
  assert.equal(ui.dialog.open, true);
});

test('preferences: language switch during the load keeps the request and focus, and completion uses the new language', async (t) => {
  const server = createServer();
  cleanup(t, server);
  server.rules.holdGet = true;
  const ui = mount(server);
  ui.preferences.translate('vi');
  ui.open.click();

  assert.equal(ui.dialog.open, true);
  assert.equal(ui.status.textContent, COPY.vi.loading);
  assert.equal(ui.save.textContent, COPY.vi.save);
  assert.equal(ui.save.disabled, true);
  assert.equal(ui.close.textContent, COPY.vi.close);
  assert.equal(ui.document.activeElement, ui.title, 'dialog autofocus lands on the title');
  assert.equal(ui.options.hidden, true);

  ui.preferences.translate('en');
  assert.equal(ui.title.textContent, COPY.en.title);
  assert.equal(ui.status.textContent, COPY.en.loading, 'loading status must follow the new language');
  assert.equal(ui.save.textContent, COPY.en.save);
  assert.equal(ui.close.textContent, COPY.en.close);
  assert.equal(ui.dialog.open, true);
  assert.equal(ui.document.activeElement, ui.title, 'focus must survive translating the loading dialog');
  assert.equal(server.calls.get, 1, 'in-flight load must not be restarted');
  assert.equal(server.pending.get.length, 1);

  server.pending.get.shift().resolve();
  await flush();
  assert.equal(ui.status.textContent, '', 'load completion clears the loading message');
  assert.equal(ui.options.hidden, false);
  assert.equal(ui.fields.showSeen.checked, true);
  assert.equal(ui.fields.showSeen.disabled, false);
  assert.equal(ui.save.disabled, true);
  assert.equal(ui.close.textContent, COPY.en.close);
  assert.equal(ui.dialog.open, true);
  assert.equal(server.calls.get, 1);

  ui.close.click();
  assert.equal(ui.dialog.open, false);

  // The dialog reopens in the language that was active when it was closed.
  server.rules.failGet = true;
  ui.open.click();
  await flush();
  assert.equal(ui.status.textContent, COPY.en.failed);
  assert.equal(ui.save.textContent, COPY.en.retry);
  assert.equal(ui.save.disabled, false);
  assert.equal(ui.options.hidden, true);
  assert.equal(ui.document.activeElement, ui.save, 'failed load focuses the retry button');
  assert.equal(ui.dialog.open, true);
  assert.equal(server.calls.get, 2);

  ui.preferences.translate('vi');
  assert.equal(ui.status.textContent, COPY.vi.failed, 'error text must be re-rendered, not cleared');
  assert.equal(ui.save.textContent, COPY.vi.retry, 'retry label must follow the new language');
  assert.equal(ui.document.activeElement, ui.save, 'focus must survive translating the error state');
  assert.equal(ui.dialog.open, true);
  assert.equal(server.calls.get, 2);
});

test('preferences: language switch during an in-flight save updates pending text and completion uses the new language', async (t) => {
  const server = createServer();
  cleanup(t, server);
  const ui = mount(server);
  ui.preferences.translate('vi');
  ui.open.click();
  await flush();

  const seen = ui.fields.showSeen;
  seen.focus();
  seen.checked = false;
  seen.dispatchEvent({ type: 'change' });
  server.rules.holdSave = true;
  ui.save.click();

  assert.deepEqual(server.calls.save, [{ showSeen: false }]);
  assert.equal(ui.status.textContent, COPY.vi.saving);
  assert.equal(ui.save.textContent, COPY.vi.save);
  assert.equal(ui.save.disabled, true);
  assert.equal(ui.close.textContent, COPY.vi.cancel);
  assert.equal(ui.close.disabled, true);
  assert.equal(ui.dialog.open, true);

  ui.preferences.translate('en');
  assert.equal(ui.status.textContent, COPY.en.saving, 'pending save status must follow the new language');
  assert.equal(ui.save.textContent, COPY.en.save);
  assert.equal(ui.close.textContent, COPY.en.cancel);
  assert.equal(ui.close.disabled, true);
  assert.equal(ui.dialog.open, true);
  assert.equal(seen.checked, false, 'unsaved edit stays visible while the save is in flight');
  assert.equal(server.calls.save.length, 1, 'translation must not duplicate the save');

  server.pending.save.shift().resolve();
  await flush();
  assert.deepEqual(server.calls.save, [{ showSeen: false }]);
  assert.equal(server.state.showSeen, false);
  assert.equal(ui.status.textContent, COPY.en.saved, 'completion status must be in the new language');
  assert.equal(ui.save.textContent, COPY.en.save);
  assert.equal(ui.save.disabled, true);
  assert.equal(ui.close.textContent, COPY.en.close);
  assert.equal(ui.close.disabled, false);
  assert.equal(ui.document.activeElement, ui.close, 'successful save moves focus to close');
  assert.equal(ui.dialog.open, true);
  assert.equal(seen.checked, false);
  assert.equal(seen.disabled, false);

  ui.preferences.translate('vi');
  assert.equal(ui.status.textContent, COPY.vi.saved, 'saved status must re-render instead of clearing');
  assert.equal(ui.save.textContent, COPY.vi.save);
  assert.equal(ui.close.textContent, COPY.vi.close);
  assert.equal(ui.document.activeElement, ui.close);
  assert.equal(ui.dialog.open, true);

  ui.close.click();
  assert.equal(ui.dialog.open, false);
  assert.equal(ui.status.textContent, '');
});

test('preferences: save failure keeps the uncertain status and retry label in the current language', async (t) => {
  const server = createServer();
  cleanup(t, server);
  const ui = mount(server);
  ui.preferences.translate('vi');
  ui.open.click();
  await flush();

  const streak = ui.fields.streakReminders;
  streak.checked = true;
  streak.dispatchEvent({ type: 'change' });
  server.rules.holdSave = true;
  ui.save.click();

  assert.equal(ui.status.textContent, COPY.vi.saving);
  ui.preferences.translate('en');
  assert.equal(ui.status.textContent, COPY.en.saving);
  assert.equal(ui.save.textContent, COPY.en.save);
  assert.equal(ui.close.textContent, COPY.en.cancel);

  server.pending.save.shift().reject(new Error('offline'));
  await flush();
  assert.equal(ui.status.textContent, COPY.en.uncertain, 'failure status must be in the new language');
  assert.equal(ui.save.textContent, COPY.en.retry);
  assert.equal(ui.save.disabled, false);
  assert.equal(ui.close.textContent, COPY.en.close);
  assert.equal(ui.options.hidden, true);
  assert.equal(ui.document.activeElement, ui.save, 'failed save focuses reload');
  assert.equal(ui.dialog.open, true);
  assert.equal(server.calls.save.length, 1);

  ui.preferences.translate('vi');
  assert.equal(ui.status.textContent, COPY.vi.uncertain, 'error text must re-render, not clear');
  assert.equal(ui.save.textContent, COPY.vi.retry);
  assert.equal(ui.close.textContent, COPY.vi.close);
  assert.equal(ui.document.activeElement, ui.save);
  assert.equal(ui.dialog.open, true);
  assert.equal(ui.expired(), 0);
});
