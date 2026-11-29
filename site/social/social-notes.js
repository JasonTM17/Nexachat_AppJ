import { SocialSessionError } from './social-client.js';

const noteLimit = 80;
const noteCodeUnitLimit = 1024;
const replyLimit = 10_000;
const refreshInterval = 30_000;
const requestTimeout = 15_000;
const oneHour = 3_600_000;
const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const segmenter = typeof Intl.Segmenter === 'function'
  ? new Intl.Segmenter(undefined, { granularity: 'grapheme' })
  : null;

const labels = {
  vi: {
    heading: 'Ghi chú 24 giờ', write: 'Viết ghi chú', edit: 'Sửa ghi chú',
    manage: 'Quản lý Bạn thân', friends: 'Bạn bè', closeFriends: 'Bạn thân',
    loading: 'Đang tải ghi chú…', empty: 'Chưa có ghi chú đang hoạt động.',
    loadError: 'Chưa tải được ghi chú. Hãy thử lại.', retry: 'Thử lại',
    replyTo: 'Trả lời riêng cho {name}', yourNote: 'Ghi chú của bạn',
    noteText: 'Nội dung ghi chú', audience: 'Ai có thể xem?', replyText: 'Tin nhắn',
    remaining: 'Còn {value} giờ', oneLine: 'Nhập ghi chú trên một dòng.',
    noteLimit: 'Tối đa 80 ký tự.', published: 'Ghi chú đã được lưu.',
    friendsAudience: 'Những người lưu bạn trong danh bạ và được bạn lưu lại.',
    closeAudience: 'Những người bạn đã chọn trong danh sách Bạn thân.',
    newExpiry: 'Ghi chú tự hết hạn sau 24 giờ.', keepExpiry: 'Bản sửa giữ thời hạn ban đầu.',
    closeHint: 'Chọn người bạn muốn đưa vào danh sách Bạn thân.',
    noCloseChoices: 'Chưa có bạn bè kết nối hai chiều.',
    replyHint: 'Tin nhắn được gửi riêng cho tác giả trong chat NexaChat.',
    save: 'Lưu ghi chú', send: 'Gửi riêng', cancel: 'Hủy', close: 'Đóng', remove: 'Gỡ ghi chú',
    confirmRemove: 'Gỡ ghi chú này?', savedChange: 'Đã cập nhật danh sách Bạn thân.',
    removed: 'Đã gỡ ghi chú.', sent: 'Đã gửi trong chat riêng với {name}.',
    unavailable: 'Ghi chú đã hết hạn hoặc bạn không còn quyền xem.',
    conflict: 'Ghi chú đã thay đổi. Hãy mở lại ghi chú trước khi sửa.',
    retryLoad: 'Cần kiểm tra lại ghi chú trước khi tiếp tục.',
    encrypted: 'Cuộc trò chuyện này yêu cầu mã hóa đầu cuối. Hãy mở app Android để gửi.',
    tooMany: 'Vui lòng đợi một chút rồi thử lại.',
    saveError: 'Chưa xác nhận được thay đổi. Hãy thử lại.',
    replyError: 'Chưa xác nhận được tin nhắn. Hãy thử lại.',
    friendsError: 'Chưa tải được danh sách Bạn thân. Hãy thử lại.',
  },
  en: {
    heading: '24-hour notes', write: 'Write a note', edit: 'Edit note',
    manage: 'Manage Close friends', friends: 'Friends', closeFriends: 'Close friends',
    loading: 'Loading notes…', empty: 'No active notes yet.',
    loadError: 'Could not load notes. Try again.', retry: 'Try again',
    replyTo: 'Reply privately to {name}', yourNote: 'Your note',
    noteText: 'Note text', audience: 'Who can see this?', replyText: 'Message',
    remaining: '{value}h left', oneLine: 'Write your note on one line.',
    noteLimit: 'Up to 80 characters.', published: 'Note saved.',
    friendsAudience: 'People who have added you and whom you have added to contacts.',
    closeAudience: 'People you selected for your Close friends list.',
    newExpiry: 'Your note expires after 24 hours.', keepExpiry: 'An edit keeps the original expiry.',
    closeHint: 'Choose who belongs in your Close friends list.',
    noCloseChoices: 'You have no mutual contacts yet.',
    replyHint: 'Your message goes to the author in a private NexaChat chat.',
    save: 'Save note', send: 'Send privately', cancel: 'Cancel', close: 'Close', remove: 'Remove note',
    confirmRemove: 'Remove this note?', savedChange: 'Close friends updated.',
    removed: 'Note removed.', sent: 'Sent in a private chat with {name}.',
    unavailable: 'This note expired or is no longer available to you.',
    conflict: 'The note changed. Open it again before editing.',
    retryLoad: 'Refresh notes before you continue.',
    encrypted: 'This chat requires end-to-end encryption. Open the Android app to send.',
    tooMany: 'Wait a moment and try again.',
    saveError: 'Could not confirm the change. Try again.',
    replyError: 'Could not confirm delivery. Try again.',
    friendsError: 'Could not load your Close friends. Try again.',
  },
};

export function countNoteCharacters(text) {
  return segmenter ? [...segmenter.segment(text)].length : null;
}

export function readNotesSnapshot(payload, requestStartedAt, now) {
  const serverNow = Date.parse(payload?.serverNow);
  if (!Number.isFinite(serverNow) || !Array.isArray(payload?.notes)) {
    throw new TypeError('Invalid Notes snapshot');
  }
  const readNote = (note, own) => {
    if (!uuid.test(note?.id) || typeof note.text !== 'string'
        || typeof note.displayName !== 'string') {
      return null;
    }
    // Use request-start time so a slow response never extends access.
    const deadline = requestStartedAt + (Date.parse(note.expiresAt) - serverNow);
    if (!Number.isFinite(deadline) || deadline <= now) return null;
    const audience = own ? note.audience : undefined;
    if (own && audience !== 'FRIENDS' && audience !== 'CLOSE_FRIENDS') return null;
    const revision = own ? note.revision : undefined;
    if (own && (!Number.isSafeInteger(revision) || revision < 1)) return null;
    return { id: note.id, text: note.text, displayName: note.displayName, deadline, audience, revision };
  };
  return {
    own: readNote(payload.own, true),
    notes: payload.notes.map((note) => readNote(note, false)).filter(Boolean),
  };
}

function errorCode(error) {
  return error?.payload?.error?.code;
}

// The only source of peers' note content is the current session's last
// authorized snapshot and its expiry on the browser's monotonic clock.
export function initSocialNotes({ document, window, client, makeAvatar, makeId, sessionExpired, socialDisabled }) {
  const byId = (id) => document.getElementById(id);
  const panel = byId('notes-panel');
  const list = byId('notes-list');
  const status = byId('notes-status');
  const compose = byId('notes-compose');
  const friends = byId('notes-friends');
  const retry = byId('notes-retry');
  const dialog = byId('note-dialog');
  const dialogStatus = byId('note-dialog-status');
  const reload = byId('note-reload');
  const input = byId('note-input');
  const quote = byId('note-quote');
  const audience = byId('note-audience');
  const friendList = byId('note-friend-list');
  const cancel = byId('note-cancel');
  const remove = byId('note-remove');
  const submit = byId('note-submit');
  const now = () => performance.now();
  let lang = 'vi';
  let enabled = false;
  let foreground = !document.hidden;
  let state = 'loading';
  let notice = null;
  let own = null;
  let notes = [];
  let expiryTimer = null;
  let refreshTimer = null;
  let pendingRead = null;
  let draft = null;

  function t(key, values = {}) {
    let result = labels[lang][key];
    for (const [name, value] of Object.entries(values)) {
      result = result.replaceAll('{' + name + '}', () => String(value));
    }
    return result;
  }

  function message(element, key, info = false, values) {
    element.textContent = key ? t(key, values) : '';
    element.classList.toggle('info', info);
  }

  function node(tag, className, text) {
    const element = document.createElement(tag);
    if (className) element.className = className;
    if (text !== undefined) element.textContent = text;
    return element;
  }

  function live(note) {
    return note && note.deadline > now();
  }

  function noteCard(note, isOwn) {
    const button = node('button', isOwn ? 'note-card note-card-own' : 'note-card');
    button.type = 'button';
    button.dataset.noteId = note.id;
    const name = isOwn ? t('yourNote') : note.displayName;
    const avatar = makeAvatar({ displayName: note.displayName }, 'avatar-sm');
    avatar.setAttribute('aria-hidden', 'true');
    const detail = node('span', 'note-person-detail');
    const remaining = t('remaining', { value: Math.ceil((note.deadline - now()) / oneHour) });
    const audienceLabel = t(note.audience === 'CLOSE_FRIENDS' ? 'closeFriends' : 'friends');
    detail.append(node('strong', '', name),
      node('span', 'muted note-meta', isOwn ? audienceLabel + ' · ' + remaining : remaining));
    const person = node('span', 'note-person');
    person.append(avatar, detail);
    button.append(person, node('span', 'note-body', note.text));
    button.setAttribute('aria-label', (isOwn ? t('edit') : t('replyTo', { name })) + '. ' + note.text);
    button.addEventListener('click', () => {
      if (live(note)) open(isOwn ? 'edit' : 'reply', note);
      else expireNotes();
    });
    return button;
  }

  function render() {
    panel.hidden = !enabled || !foreground || state === 'disabled';
    const ready = !panel.hidden && state === 'ready';
    const focusedId = document.activeElement?.dataset?.noteId;
    const scroll = list.scrollLeft;
    const cards = [];
    if (ready) {
      if (live(own)) cards.push(noteCard(own, true));
      for (const note of notes.filter(live)) cards.push(noteCard(note, false));
    }
    list.replaceChildren(...cards);
    list.scrollLeft = scroll;
    byId('notes-heading').textContent = t('heading');
    compose.textContent = t(live(own) ? 'edit' : 'write');
    friends.textContent = t('manage');
    compose.disabled = !ready;
    friends.disabled = !ready;
    retry.textContent = t('retry');
    retry.hidden = panel.hidden || state !== 'error';
    if (panel.hidden) {
      message(status);
    } else if (notice) {
      message(status, notice.key, true, notice.values);
    } else {
      const stateLabels = { error: 'loadError', loading: 'loading' };
      message(status, stateLabels[state] || (cards.length === 0 ? 'empty' : ''), state !== 'error');
    }
    if (focusedId && ready && !draft) {
      (cards.find((card) => card.dataset.noteId === focusedId) || compose).focus();
    }
    renderDialog();
  }

  function expireNotes() {
    if (!live(own)) own = null;
    notes = notes.filter(live);
    render();
    scheduleExpiry();
  }

  function scheduleExpiry() {
    clearTimeout(expiryTimer);
    const deadline = Math.min(own?.deadline ?? Infinity, ...notes.map((note) => note.deadline));
    if (enabled && foreground && Number.isFinite(deadline)) {
      expiryTimer = setTimeout(expireNotes, Math.max(1, deadline - now()));
    }
  }

  function cancelReads() {
    pendingRead?.abort();
    pendingRead = null;
    clearTimeout(refreshTimer);
    clearTimeout(expiryTimer);
  }

  function handleAuthError(error) {
    if (error instanceof SocialSessionError) {
      sessionExpired();
      return true;
    }
    if (errorCode(error) === 'SOCIAL_FEATURE_DISABLED') {
      socialDisabled(error);
      return true;
    }
    return false;
  }

  async function refresh() {
    if (!enabled || !foreground) return;
    pendingRead?.abort();
    const request = new AbortController();
    pendingRead = request;
    clearTimeout(refreshTimer);
    const started = now();
    const timeout = setTimeout(() => request.abort(), requestTimeout);
    try {
      const response = await client.request('/notes', { signal: request.signal });
      if (pendingRead !== request) return;
      ({ own, notes } = readNotesSnapshot(response, started, now()));
      state = 'ready';
      scheduleExpiry();
      refreshTimer = setTimeout(() => {
        notice = null;
        void refresh();
      }, refreshInterval);
    } catch (error) {
      if (pendingRead !== request || handleAuthError(error)) return;
      own = null;
      notes = [];
      notice = null;
      state = error.status === 404 || errorCode(error) === 'NOTES_DISABLED' ? 'disabled' : 'error';
      if (state === 'disabled') dismiss(false);
    } finally {
      clearTimeout(timeout);
      if (pendingRead === request) {
        pendingRead = null;
        render();
      }
    }
  }

  function currentReply() {
    if (state === 'ready' && foreground && draft?.mode === 'reply' && !draft.denied) {
      return notes.find((note) => note.id === draft.noteId && live(note)) || null;
    }
    return null;
  }

  function renderDialog() {
    if (!draft) return;
    const { mode, noteId, busy } = draft;
    const isReply = mode === 'reply';
    const isFriends = mode === 'friends';
    const reply = currentReply();
    const inaccessible = isReply && (draft.denied || (state === 'ready' && foreground && !reply));
    const staleEdit = mode === 'edit' && (draft.denied
      || (state === 'ready' && noteId !== (live(own) ? own.id : null)));
    const writable = enabled && foreground && state === 'ready' && !inaccessible && !staleEdit;
    let validation = '';
    if (mode === 'edit') {
      if (/[\r\n\u000b\u000c\u0085\u2028\u2029]/.test(input.value)) validation = 'oneLine';
      else if (countNoteCharacters(input.value.trim()) > noteLimit) validation = 'noteLimit';
    }
    const title = isFriends ? t('manage') : isReply
      ? (reply ? t('replyTo', { name: reply.displayName }) : t('replyText')) : t(noteId ? 'edit' : 'write');
    byId('note-dialog-title').textContent = title;
    byId('note-input-label').textContent = t(isReply ? 'replyText' : 'noteText');
    byId('note-audience-label').textContent = t('audience');
    byId('note-friends-option').textContent = t('friends');
    byId('note-close-option').textContent = t('closeFriends');
    const audienceKey = audience.value === 'CLOSE_FRIENDS' ? 'closeAudience' : 'friendsAudience';
    byId('note-audience-hint').textContent = t(audienceKey);
    const hint = isFriends ? 'closeHint' : isReply ? 'replyHint' : noteId ? 'keepExpiry' : 'newExpiry';
    byId('note-hint').textContent = t(hint);
    const count = mode === 'edit' ? countNoteCharacters(input.value.trim()) : null;
    byId('note-counter').textContent = mode === 'edit'
      ? (count === null ? t('noteLimit') : count + ' / ' + noteLimit) : '';
    input.setAttribute('aria-invalid', String(Boolean(validation)));
    input.maxLength = isReply ? replyLimit : noteCodeUnitLimit;
    input.disabled = busy;
    audience.disabled = busy;
    quote.hidden = !reply;
    quote.textContent = reply?.text || '';
    byId('note-text-fields').hidden = isFriends;
    byId('note-audience-fields').hidden = mode !== 'edit';
    friendList.hidden = !isFriends;
    submit.hidden = isFriends;
    submit.textContent = t(isReply ? 'send' : 'save');
    submit.disabled = isFriends || !writable || busy || draft.encrypted
      || !input.value.trim() || Boolean(validation);
    remove.hidden = mode !== 'edit' || !noteId;
    remove.textContent = t('remove');
    remove.disabled = !writable || busy;
    cancel.textContent = t(isFriends ? 'close' : 'cancel');
    cancel.disabled = busy;
    reload.textContent = t('retry');
    reload.hidden = isFriends || state !== 'error' || !foreground;
    reload.disabled = busy || pendingRead !== null;
    if (isFriends) {
      for (const control of friendList.querySelectorAll('input, button')) {
        control.disabled = busy || !foreground;
      }
    }
    const fallback = inaccessible ? 'unavailable' : staleEdit ? 'conflict'
      : !writable && !isFriends ? 'retryLoad' : '';
    message(dialogStatus, validation || draft.message || fallback, draft.message === 'savedChange');
  }

  function open(mode, note = null) {
    if (!enabled || !foreground || state !== 'ready' || draft) return;
    const trigger = document.activeElement;
    const triggerNoteId = trigger?.dataset?.noteId;
    draft = {
      mode, noteId: note?.id ?? null, expectedRevision: note?.revision, trigger: triggerNoteId ? null : trigger, triggerNoteId,
      busy: false, denied: false, encrypted: false, message: '', submittedText: null, clientMessageId: null,
      request: null, friendRows: null,
    };
    input.value = mode === 'edit' ? note?.text ?? '' : '';
    audience.value = note?.audience || 'FRIENDS';
    renderDialog();
    dialog.showModal();
    if (mode === 'friends') {
      cancel.focus();
      void loadFriends(draft);
    } else {
      input.focus();
    }
  }

  function dismiss(restoreFocus) {
    if (!draft) return;
    const { trigger, triggerNoteId } = draft;
    draft.request?.abort();
    draft = null;
    input.value = '';
    quote.textContent = '';
    byId('note-dialog-title').textContent = '';
    friendList.replaceChildren();
    message(dialogStatus);
    if (dialog.open) dialog.close();
    if (restoreFocus && enabled && foreground && !panel.hidden) {
      const card = Array.from(list.children).find((item) => item.dataset.noteId === triggerNoteId);
      const focus = card || (trigger?.isConnected ? trigger : compose);
      focus.focus();
    }
  }

  async function act(current, operation, onSuccess, onError) {
    if (draft !== current || current.busy) return;
    const focus = document.activeElement;
    const request = new AbortController();
    const timeout = setTimeout(() => request.abort(), requestTimeout);
    current.request = request;
    current.busy = true;
    current.message = '';
    renderDialog();
    try {
      const payload = await operation(request.signal);
      if (draft === current) onSuccess(payload);
    } catch (error) {
      if (draft === current && !handleAuthError(error)) onError(error);
    } finally {
      clearTimeout(timeout);
      if (draft === current) {
        current.request = null;
        current.busy = false;
        renderDialog();
        if (focus && dialog.contains(focus) && !focus.disabled) focus.focus();
      }
    }
  }

  function complete(key, values) {
    notice = { key, values };
    dismiss(true);
    render();
    void refresh();
  }

  function rejectNote(current, error, fallback) {
    if (current.mode === 'reply' && error.status === 404) {
      current.denied = true;
      current.message = 'unavailable';
      notes = notes.filter((note) => note.id !== current.noteId);
      render();
      void refresh();
    } else if (errorCode(error) === 'E2EE_REQUIRED') {
      current.encrypted = true;
      current.message = 'encrypted';
    } else if (current.mode === 'edit' && (error.status === 409 || error.status === 404)) {
      current.denied = true;
      current.message = 'conflict';
      void refresh();
    } else {
      current.message = error.status === 429 ? 'tooMany' : fallback;
    }
  }

  function save(event) {
    event.preventDefault();
    const current = draft;
    if (!current || current.busy || submit.disabled) return;
    const value = input.value.trim();
    if (current.mode === 'reply') {
      const reply = currentReply();
      if (!reply) {
        renderDialog();
        return;
      }
      // An ambiguous failure must retry the exact same message ID and text.
      if (current.submittedText !== value) {
        current.submittedText = value;
        current.clientMessageId = makeId();
      }
      void act(current, (signal) => client.request('/notes/' + reply.id + '/reply', {
        method: 'POST', body: { clientMessageId: current.clientMessageId, text: value }, signal,
      }), (result) => {
        if (!uuid.test(result?.conversationId) || !uuid.test(result?.messageId)) {
          throw new TypeError('Invalid private reply confirmation');
        }
        complete('sent', { name: reply.displayName });
      }, (error) => rejectNote(current, error, 'replyError'));
    } else if (current.mode === 'edit') {
      const body = { noteId: current.noteId, expectedRevision: current.expectedRevision,
        text: value, audience: audience.value };
      void act(current, (signal) => client.request('/notes/me', { method: 'PUT', body, signal }),
        () => complete('published'), (error) => rejectNote(current, error, 'saveError'));
    }
  }

  function removeNote() {
    const current = draft;
    if (!current || remove.disabled || !window.confirm(t('confirmRemove'))) return;
    void act(current, (signal) => client.request('/notes/' + current.noteId, { method: 'DELETE', signal }),
      () => {
        own = null;
        complete('removed');
      }, (error) => rejectNote(current, error, 'saveError'));
  }

  function renderFriends(current) {
    friendList.replaceChildren();
    if (current.friendRows === null) {
      const button = node('button', 'button button-secondary', t('retry'));
      button.type = 'button';
      button.addEventListener('click', () => void loadFriends(current));
      friendList.append(button);
      return;
    }
    if (current.friendRows.length === 0) {
      friendList.append(node('p', 'muted note-no-friends', t('noCloseChoices')));
      return;
    }
    for (const friend of current.friendRows) {
      const row = node('label', 'note-friend');
      const checkbox = node('input');
      checkbox.type = 'checkbox';
      checkbox.checked = friend.selected;
      checkbox.addEventListener('change', () => {
        const choose = checkbox.checked;
        void act(current, (signal) => client.request('/notes/close-friends/' + friend.userId, {
          method: choose ? 'PUT' : 'DELETE', signal,
        }), () => {
          friend.selected = choose;
          current.message = 'savedChange';
        }, (error) => {
          checkbox.checked = friend.selected;
          current.message = error.status === 429 ? 'tooMany' : 'saveError';
        });
      });
      row.append(checkbox, node('span', '', friend.displayName));
      friendList.append(row);
    }
  }

  async function loadFriends(current) {
    await act(current, (signal) => client.request('/notes/close-friends', { signal }), (result) => {
      if (!Array.isArray(result)) throw new TypeError('Invalid Close friends list');
      current.friendRows = result.filter((row) => uuid.test(row?.userId)
        && typeof row.displayName === 'string' && typeof row.selected === 'boolean');
      renderFriends(current);
    }, () => {
      current.message = 'friendsError';
      renderFriends(current);
    });
  }

  function clear() {
    cancelReads();
    dismiss(false);
    own = null;
    notes = [];
    notice = null;
    state = 'loading';
    render();
  }

  function setEnabled(next) {
    if (enabled === next) return;
    enabled = next;
    clear();
    if (enabled) void refresh();
  }

  function setForeground(next) {
    if (foreground === next) return;
    foreground = next;
    if (!foreground) {
      cancelReads();
      own = null;
      notes = [];
      notice = null;
      state = 'loading';
      render();
    } else if (enabled) {
      render();
      void refresh();
    }
  }

  retry.addEventListener('click', () => void refresh());
  reload.addEventListener('click', () => void refresh());
  compose.addEventListener('click', () => open('edit', live(own) ? own : null));
  friends.addEventListener('click', () => open('friends'));
  byId('note-form').addEventListener('submit', save);
  input.addEventListener('input', renderDialog);
  audience.addEventListener('change', renderDialog);
  remove.addEventListener('click', removeNote);
  cancel.addEventListener('click', () => dismiss(true));
  dialog.addEventListener('cancel', (event) => {
    event.preventDefault();
    if (!draft?.busy) dismiss(true);
  });
  dialog.addEventListener('close', () => {
    if (!dialog.open) dismiss(true);
  });

  return {
    setEnabled,
    setForeground,
    refresh,
    clear,
    setLanguage(language) {
      if (language === lang) return;
      lang = language;
      if (draft?.mode === 'friends' && !draft.busy) renderFriends(draft);
      render();
    },
  };
}
