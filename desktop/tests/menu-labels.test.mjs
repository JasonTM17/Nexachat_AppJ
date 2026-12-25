import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import test from 'node:test';

const require = createRequire(import.meta.url);
const { menuLabels } = require('../menu-labels.js');

test('Vietnamese locales receive Vietnamese menu labels', () => {
  for (const locale of ['vi', 'vi-VN', 'VI-vn']) {
    const labels = menuLabels(locale);
    assert.equal(labels.edit, 'Chỉnh sửa');
    assert.equal(labels.view, 'Xem');
    assert.equal(labels.window, 'Cửa sổ');
    assert.equal(labels.open, 'Mở NexaChat');
    assert.equal(labels.quit, 'Thoát');
    assert.equal(labels.reload, 'Tải lại');
    assert.equal(labels.close, 'Đóng');
    assert.equal(labels.wait, 'Chờ');
    assert.equal(labels.unresponsiveTitle, 'NexaChat không phản hồi');
  }
});

test('English and Vietnamese label tables keep full key parity with non-empty copy', () => {
  const en = menuLabels('en');
  const vi = menuLabels('vi');
  assert.deepEqual(Object.keys(vi).sort(), Object.keys(en).sort());
  for (const key of Object.keys(en)) {
    assert.equal(typeof en[key], 'string', `en.${key}`);
    assert.ok(en[key].trim().length > 0, `en.${key} is empty`);
    assert.equal(typeof vi[key], 'string', `vi.${key}`);
    assert.ok(vi[key].trim().length > 0, `vi.${key} is empty`);
  }
  for (const key of ['openLink', 'copyLink', 'about', 'hide', 'hideOthers', 'unhide', 'front', 'maximize', 'restore', 'unreadOne', 'unreadMany']) {
    assert.ok(key in en, `missing en.${key}`);
    assert.ok(key in vi, `missing vi.${key}`);
  }
  assert.equal(vi.openLink, 'Mở liên kết');
  assert.equal(vi.copyLink, 'Sao chép địa chỉ liên kết');
});

test('other or missing locales fall back to English labels', () => {
  for (const locale of ['en-US', 'fr-FR', '', null, undefined]) {
    const labels = menuLabels(locale);
    assert.equal(labels.edit, 'Edit');
    assert.equal(labels.view, 'View');
    assert.equal(labels.window, 'Window');
    assert.equal(labels.open, 'Open NexaChat');
    assert.equal(labels.quit, 'Quit');
    assert.equal(labels.reload, 'Reload');
    assert.equal(labels.close, 'Close');
    assert.equal(labels.wait, 'Wait');
    assert.equal(labels.unresponsiveTitle, 'NexaChat is not responding');
  }
});
