'use strict';

const LABELS = {
  en: {
    edit: 'Edit',
    view: 'View',
    window: 'Window',
    open: 'Open NexaChat',
    quit: 'Quit',
    undo: 'Undo',
    redo: 'Redo',
    cut: 'Cut',
    copy: 'Copy',
    paste: 'Paste',
    selectAll: 'Select All',
    reload: 'Reload',
    forceReload: 'Force Reload',
    resetZoom: 'Actual Size',
    zoomIn: 'Zoom In',
    zoomOut: 'Zoom Out',
    togglefullscreen: 'Toggle Full Screen',
    minimize: 'Minimize',
    zoom: 'Zoom',
    close: 'Close',
    wait: 'Wait',
    addToDictionary: 'Add to Dictionary',
    unresponsiveTitle: 'NexaChat is not responding',
    unresponsiveMessage: 'NexaChat is not responding. Reload the app or quit?',
  },
  vi: {
    edit: 'Chỉnh sửa',
    view: 'Xem',
    window: 'Cửa sổ',
    open: 'Mở NexaChat',
    quit: 'Thoát',
    undo: 'Hoàn tác',
    redo: 'Làm lại',
    cut: 'Cắt',
    copy: 'Sao chép',
    paste: 'Dán',
    selectAll: 'Chọn tất cả',
    reload: 'Tải lại',
    forceReload: 'Buộc tải lại',
    resetZoom: 'Kích thước thật',
    zoomIn: 'Phóng to',
    zoomOut: 'Thu nhỏ',
    togglefullscreen: 'Toàn màn hình',
    minimize: 'Thu nhỏ xuống thanh tác vụ',
    zoom: 'Phóng to cửa sổ',
    close: 'Đóng',
    wait: 'Chờ',
    addToDictionary: 'Thêm vào từ điển',
    unresponsiveTitle: 'NexaChat không phản hồi',
    unresponsiveMessage: 'NexaChat đang không phản hồi. Bạn muốn tải lại ứng dụng hay thoát?',
  },
};

function menuLabels(locale) {
  const language = String(locale || '').toLowerCase();
  return language.startsWith('vi') ? LABELS.vi : LABELS.en;
}

module.exports = { menuLabels };
