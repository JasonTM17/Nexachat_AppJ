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
