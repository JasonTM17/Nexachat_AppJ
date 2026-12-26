import { resolveCopy } from '../../i18n/registry.js';
import { canEditAvatar, CHAT_COLORS } from '../data/preferences.js';
import { prepareGroupAvatar } from '../compose/images.js';

export const settingsCopy = {
  vi: {
    title: 'Tùy chọn trò chuyện', close: 'Đóng', color: 'Màu trò chuyện',
    colors: ['Mận', 'Chàm', 'Xanh dương', 'Xanh ngọc', 'Xanh lá', 'Hổ phách', 'Hồng', 'Xám'],
    reset: 'Theo màu ứng dụng', note: 'Chỉ áp dụng trên trình duyệt này.',
    avatar: 'Đổi ảnh nhóm', busy: 'Đang cập nhật ảnh nhóm…', done: 'Đã cập nhật ảnh nhóm.',
    invalid: 'Chọn ảnh JPG, PNG hoặc WebP tối đa 25 MB.', failed: 'Không thể đổi ảnh nhóm. Hãy thử lại.',
    remove: 'Xóa khỏi danh sách', cancel: 'Hủy', accept: 'Xóa',
    groupInfo: 'Thông tin & thành viên nhóm',
    bots: 'Bot & lệnh',
    confirm: 'Xóa khỏi danh sách trên trình duyệt này? Lịch sử trò chuyện vẫn được giữ. Bạn có thể tìm lại cuộc trò chuyện hoặc chờ tin nhắn mới.',
    blocked: 'Trình duyệt chưa cho phép lưu tùy chọn này.',
  },
  en: {
    title: 'Conversation options', close: 'Close', color: 'Chat color',
    colors: ['Plum', 'Indigo', 'Blue', 'Teal', 'Green', 'Amber', 'Rose', 'Slate'],
    reset: 'Use app color', note: 'Only on this browser.',
    avatar: 'Change group photo', busy: 'Updating group photo…', done: 'Group photo updated.',
    invalid: 'Choose a JPG, PNG or WebP up to 25 MB.', failed: 'Could not change the group photo. Try again.',
    remove: 'Remove from chat list', cancel: 'Cancel', accept: 'Remove',
    groupInfo: 'Group info & members',
    bots: 'Bots & commands',
    confirm: 'Remove from the list on this browser? Your history stays intact. Search for the chat to reopen it, or it will return on the next message.',
    blocked: 'This browser could not save the setting.',
  },
};

export function createConversationSettings({
  $, el, state, client, preferences, onAvatar, onRemove, onGroupInfo, onBots, handleChatError, submitting,
}) {
  const dialog = $('chat-settings');
  const open = $('chat-settings-open');
  const thread = $('chat-thread-active');
  if (!dialog || !open || !thread) return { sync() {}, close() {} };
  const current = () => state.conversations.find(c => c.id === state.activeConversationId);
  const labels = () => resolveCopy(settingsCopy, state.lang, 'conversationSettings');
  const groupInfoBtn = $('chat-settings-group-info');
  const groupInfoLabel = $('chat-settings-group-info-label');
  const botsBtn = $('chat-bots-btn');
  const botsLabel = $('chat-bots-btn-label');
  const avatar = $('chat-avatar-change');
  const picker = $('chat-avatar-file');
  const status = $('chat-settings-status');
  const note = $('chat-color-note');
  const remove = $('chat-remove');
  const confirm = $('chat-remove-confirm');
  const cancel = $('chat-remove-cancel');
  const accept = $('chat-remove-accept');
  let target = null;
  let picking = null;
  let upload = null;

  function message(text = '') {
    status.textContent = text;
    status.hidden = !text;
  }
  function close() {
    if (dialog.open) dialog.close();
    picking = target = null;
    picker.value = '';
  }
  function valid(conv) {
    return Boolean(conv && state.enabled && state.account && target && dialog.open
      && state.activeView === 'chat' && target.id === conv.id && target.epoch === state.sessionEpoch);
  }
  function askRemoval(show) {
    confirm.hidden = !show;
    $('chat-settings-options').hidden = show;
    message();
  }

  const choices = CHAT_COLORS.map((color, i) => {
    const button = el('button');
    button.type = 'button';
    button.dataset.swatch = color;
    button.addEventListener('click', () => {
      const conv = current();
      if (!valid(conv)) return;
      if (!preferences.setColor(conv.id, color)) return message(labels().blocked);
      message();
      sync();
    });
    $('chat-colors').append(button);
    return { color, i, button };
  });

  function syncSending(sending) {
    if (dialog.open) remove.disabled = accept.disabled = sending;
  }

  function sync() {
    const conv = current();
    const text = labels();
    if (!valid(conv)) close();
    const color = conv ? preferences.color(conv.id) : '';
    if (color) thread.dataset.swatch = color;
    else delete thread.dataset.swatch;
    open.hidden = !conv;
    open.title = text.title;
    open.setAttribute('aria-label', text.title);
    if (!dialog.open) return;
    $('chat-settings-title').textContent = text.title;
    $('chat-settings-close').setAttribute('aria-label', text.close);
    $('chat-color-title').textContent = text.color;
    $('chat-avatar-label').textContent = text.avatar;
    $('chat-remove-label').textContent = text.remove;
    $('chat-remove-info').textContent = text.confirm;
    cancel.textContent = text.cancel;
    accept.textContent = text.accept;
    avatar.hidden = !canEditAvatar(conv, state.account.id);
    avatar.disabled = Boolean(upload);
    if (groupInfoBtn) {
      groupInfoBtn.hidden = String(conv.type || '').toUpperCase() !== 'GROUP';
      if (groupInfoLabel) groupInfoLabel.textContent = text.groupInfo;
    }
    if (botsBtn) {
      botsBtn.hidden = false;
      botsBtn.title = text.bots;
      botsBtn.setAttribute('aria-label', text.bots);
      if (botsLabel) botsLabel.textContent = text.bots;
    }
    syncSending(submitting.has(conv.id));
    const wallpaper = $('chat-wallpaper-btn');
    wallpaper.querySelector('.chat-setting-label').textContent = wallpaper.title;
    for (const { color: key, i, button } of choices) {
      button.title = text.colors[i];
      button.setAttribute('aria-label', button.title);
      button.setAttribute('aria-pressed', String(key === color));
    }
    note.textContent = text.note;
    $('chat-color-reset').textContent = text.reset;
    $('chat-color-reset').hidden = !color;
  }

  open.addEventListener('click', () => {
    const conv = current();
    if (!conv || !state.enabled || !state.account) return;
    target = { id: conv.id, epoch: state.sessionEpoch };
    askRemoval(false);
    dialog.showModal();
    sync();
  });
  $('chat-color-reset').addEventListener('click', () => {
    if (!valid(current())) return;
    if (!preferences.setColor(target.id, '')) return message(labels().blocked);
    message();
    sync();
  });
  $('chat-settings-close').addEventListener('click', close);
  $('chat-archive-btn').addEventListener('click', close);
  $('chat-wallpaper-btn').addEventListener('click', close, true);
  groupInfoBtn?.addEventListener('click', () => {
    close();
    onGroupInfo?.();
  });
  botsBtn?.addEventListener('click', () => {
    close();
    onBots?.(open);
  });
  dialog.addEventListener('click', event => {
    if (event.target !== dialog) return;
    if (typeof dialog.getBoundingClientRect === 'function' && typeof event.clientX === 'number' && typeof event.clientY === 'number') {
      const rect = dialog.getBoundingClientRect();
      if (rect.width > 0 && rect.height > 0
          && event.clientX >= rect.left && event.clientX <= rect.right
          && event.clientY >= rect.top && event.clientY <= rect.bottom) {
        return;
      }
    }
    close();
  });
  remove.addEventListener('click', () => { askRemoval(true); cancel.focus(); });
  cancel.addEventListener('click', () => { askRemoval(false); remove.focus(); });
  accept.addEventListener('click', () => {
    const conv = current();
    if (!valid(conv) || confirm.hidden || submitting.has(conv.id)) return;
    if (!preferences.remove(conv)) return message(labels().blocked);
    close();
    onRemove(conv.id);
  });

  avatar.addEventListener('click', () => {
    if (!valid(current()) || !canEditAvatar(current(), state.account.id) || upload) return;
    picking = target;
    picker.click();
  });
  picker.addEventListener('change', async () => {
    const file = picker.files?.[0];
    picker.value = '';
    const request = picking;
    picking = null;
    if (!file || !request || request !== target || !valid(current()) || upload) return;
    if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type)
        || !file.size || file.size > 25 * 1024 * 1024) return message(labels().invalid);
    upload = request;
    avatar.disabled = true;
    message(labels().busy);
    try {
      const photo = await prepareGroupAvatar(file);
      if (target !== request || !valid(current()) || !canEditAvatar(current(), state.account.id)) return;
      const result = await client.uploadGroupAvatar(request.id, photo);
      if (request.epoch !== state.sessionEpoch) return;
      if (!result?.avatarUrl) throw new Error('Missing avatar');
      onAvatar(request.id, result.avatarUrl);
      if (request === target) message(labels().done);
    } catch (error) {
      if (request.epoch === state.sessionEpoch && !handleChatError(error) && request === target) {
        message(labels().failed);
      }
    } finally {
      if (upload === request) upload = null;
      avatar.disabled = Boolean(upload);
    }
  });
  return { sync, close, syncSending };
}
