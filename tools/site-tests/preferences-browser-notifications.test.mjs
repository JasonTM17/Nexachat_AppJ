import test from 'node:test';
import assert from 'node:assert/strict';
import { createDocument } from './dom-shim.mjs';
import { initPreferences, urlBase64ToUint8Array } from '../../site/social/preferences.js';

const FIELDS = ['showPresence', 'showSeen', 'socialNotifications', 'streakReminders', 'emailNotifications'];
const STATIC_IDS = ['scope', 'privacy', 'presence', 'online', 'seen', 'receipts',
  'push', 'social', 'activity', 'streak', 'reminders', 'email', 'emailHint', 'browser'];

function mount({ Notification }) {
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
  const browserState = make('small', 'prefs-browser-state', dialog);
  const browserEnable = make('button', 'prefs-browser-enable', dialog);
  browserEnable.hidden = true;
  make('p', 'prefs-status', dialog);
  const close = make('button', 'prefs-close', dialog);
  const save = make('button', 'prefs-save', dialog);
  save.disabled = true;
  dialog.open = false;
  dialog.showModal = () => { dialog.open = true; title.focus(); };
  dialog.close = () => {
    if (!dialog.open) return;
    dialog.open = false;
    dialog.dispatchEvent({ type: 'close' });
  };
  const values = { showPresence: true, showSeen: true, socialNotifications: false, streakReminders: false, emailNotifications: false };
  const client = {
    getCommunicationSettings: async () => ({ values, save: async patch => ({ ...values, ...patch }) }),
  };
  const preferences = initPreferences({
    $: byId, client, expireSession: () => {}, win: { Notification },
  });
  preferences.translate('vi');
  return { open, dialog, browserState, browserEnable, preferences };
}

test('browser notifications stay opt-in until the user grants permission', async () => {
  const shown = [];
  class FakeNotification {
    static permission = 'default';
    static async requestPermission() {
      FakeNotification.permission = 'granted';
      return 'granted';
    }
  }
  const ui = mount({ Notification: FakeNotification });
  ui.open.click();
  assert.equal(ui.browserEnable.hidden, false);
  assert.equal(ui.browserEnable.disabled, false);
  assert.match(ui.browserState.textContent, /Chưa bật/);

  ui.browserEnable.click();
  assert.match(ui.browserEnable.textContent, /Đang xin quyền/);
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(FakeNotification.permission, 'granted');
  assert.match(ui.browserState.textContent, /Đã bật/);
  assert.equal(ui.browserEnable.hidden, true);
  assert.equal(shown.length, 0);

  ui.preferences.translate('en');
  assert.match(ui.browserState.textContent, /Enabled on this browser/);
});

test('browser notification status explains denied and unsupported browsers', () => {
  class DeniedNotification { static permission = 'denied'; }
  const denied = mount({ Notification: DeniedNotification });
  denied.open.click();
  assert.match(denied.browserState.textContent, /đang chặn/);
  assert.equal(denied.browserEnable.hidden, true);

  const unsupported = mount({ Notification: undefined });
  unsupported.open.click();
  assert.match(unsupported.browserState.textContent, /không hỗ trợ/);
  assert.equal(unsupported.browserEnable.hidden, true);
});

test('urlBase64ToUint8Array decodes unpadded VAPID keys', () => {
  const bytes = urlBase64ToUint8Array('SGVsbG8td29ybGRf');
  assert.equal(Buffer.from(bytes).toString('utf8'), 'Hello-world_');
});
