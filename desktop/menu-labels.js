'use strict';

const LABELS = {
  en: {
    edit: 'Edit',
    view: 'View',
    window: 'Window',
    open: 'Open NexaChat',
    quit: 'Quit',
  },
  vi: {
    edit: 'Chỉnh sửa',
    view: 'Xem',
    window: 'Cửa sổ',
    open: 'Mở NexaChat',
    quit: 'Thoát',
  },
};

function menuLabels(locale) {
  const language = String(locale || '').toLowerCase();
  return language.startsWith('vi') ? LABELS.vi : LABELS.en;
}

module.exports = { menuLabels };
