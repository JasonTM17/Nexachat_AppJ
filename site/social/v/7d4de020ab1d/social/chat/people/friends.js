import { resolveCopy } from '../../i18n/registry.js';
import { fold } from '../../home.js';

const labels = {
  vi: {
    search: 'Tìm theo tên', matches: 'kết quả', noMatch: 'Không tìm thấy tên phù hợp.',
    suggestions: 'Gợi ý', incoming: 'Lời mời', outgoing: 'Đã gửi', friends: 'Bạn bè',
    request: 'Kết bạn', accept: 'Đồng ý', decline: 'Từ chối', cancel: 'Thu hồi', hide: 'Ẩn', chat: 'Nhắn tin',
    viewProfile: 'Xem hồ sơ {name}',
    alias: 'Biệt danh', aliasFor: 'Đặt biệt danh cho {name}',
    aliasHint: 'Chỉ bạn thấy · Để trống để xóa biệt danh',
    aliasSave: 'Lưu', aliasSaving: 'Đang lưu…', aliasCancel: 'Hủy',
    aliasSaved: 'Đã lưu biệt danh.', aliasFailed: 'Chưa lưu được biệt danh. Vui lòng thử lại.',
    hints: {
      suggestions: 'Những người đã tham gia NexaChat. Khi kết bạn, hai bạn sẽ có trong danh bạ của nhau và có thể thấy số điện thoại của nhau.',
      incoming: 'Khi đồng ý, hai bạn sẽ có trong danh bạ của nhau và có thể thấy số điện thoại của nhau.',
      outgoing: 'Lời mời đang chờ phản hồi. Sau khi thu hồi, bạn cần chờ 24 giờ để gửi lại.',
      friends: 'Chọn một người bạn để bắt đầu trò chuyện.',
    },
    empty: { suggestions: 'Chưa có gợi ý mới.', incoming: 'Không có lời mời nào.', outgoing: 'Không có lời mời đang chờ.', friends: 'Chưa có bạn bè.' },
    loading: 'Đang tải…', retry: 'Thử lại', close: 'Đóng', error: 'Chưa tải được danh sách bạn bè.',
    showSuggestions: 'Xem gợi ý kết bạn',
    failed: 'Chưa thể thực hiện. Vui lòng thử lại.', stale: 'Thông tin đã thay đổi. Hãy tải lại danh sách.',
    cooldown: 'Bạn đã đạt giới hạn gửi lời mời. Hãy thử lại sau.',
    done: { request: 'Đã gửi lời mời kết bạn.', accept: 'Đã kết bạn. Bạn có thể nhắn tin ngay.', decline: 'Đã từ chối lời mời.', cancel: 'Đã thu hồi lời mời.', hide: 'Đã ẩn gợi ý.' },
  },
  en: {
    search: 'Search by name', matches: 'results', noMatch: 'No matching names.',
    suggestions: 'Suggestions', incoming: 'Requests', outgoing: 'Sent', friends: 'Friends',
    request: 'Add friend', accept: 'Accept', decline: 'Decline', cancel: 'Cancel request', hide: 'Hide', chat: 'Message',
    viewProfile: 'View {name}\'s profile',
    alias: 'Alias', aliasFor: 'Set alias for {name}',
    aliasHint: 'Only you see this · Leave blank to clear',
    aliasSave: 'Save', aliasSaving: 'Saving…', aliasCancel: 'Cancel',
    aliasSaved: 'Alias saved.', aliasFailed: 'Could not save the alias. Please try again.',
    hints: {
      suggestions: 'People on NexaChat. Once you become friends, you will be in each other’s contacts and may see each other’s phone numbers.',
      incoming: 'Accepting adds you to each other’s contacts and may reveal your phone numbers to each other.',
      outgoing: 'Requests awaiting a reply. After cancelling, wait 24 hours before sending again.',
      friends: 'Choose a friend to start chatting.',
    },
    empty: { suggestions: 'No new suggestions.', incoming: 'No requests.', outgoing: 'No pending requests.', friends: 'No friends yet.' },
    loading: 'Loading…', retry: 'Retry', close: 'Close', error: 'Could not load friends.',
    showSuggestions: 'See friend suggestions',
    failed: 'Unable to finish. Please try again.', stale: 'Details changed. Reload the list.',
    cooldown: 'You have reached the request limit. Try again later.',
    done: { request: 'Friend request sent.', accept: 'You are now friends. Send a message to start chatting.', decline: 'Request declined.', cancel: 'Request cancelled.', hide: 'Suggestion hidden.' },
  },
};

const actions = {
  suggestions: ['request', 'hide'], incoming: ['accept', 'decline'],
  outgoing: ['cancel'], friends: ['chat'],
};

export function initFriends({
  $, el, avatar, client, getUser, onError, onChanged, openChat, openProfile,
  aliasFor, aliasOf, saveAlias, ensureContacts,
}) {
  const get = id => $('chat-friends-' + id);
  const dialog = get('dialog');
  const list = get('list');
  const filters = get('filters');
  const search = get('search');
  const results = get('results');

  function filterRows() {
    if (!search || !results || !data) return;
    const query = fold(search.value || '');
    let count = 0;
    for (const row of list.querySelectorAll('.friend-row')) {
      const searchable = row.dataset.search || fold(row.querySelector('.friend-name').textContent);
      row.hidden = !searchable.includes(query);
      if (!row.hidden) count++;
    }
    results.hidden = !query;
    results.textContent = count ? count + ' ' + copy.matches : copy.noMatch;
  }
  search?.addEventListener('input', filterRows);
  let copy = labels.vi;
  let tab = 'suggestions';
  let data = null;
  let busy = false;
  let generation = 0;
  let active = false;
  let landing = false;
  let activeAliasForm = null;

  function status(message = '', error = false) {
    const node = get('status');
    node.hidden = !message;
    node.classList.toggle('info', !error);
    node.textContent = message;
  }

  function button(text, style, run) {
    const btn = el('button', style, text);
    btn.type = 'button';
    btn.addEventListener('click', run);
    return btn;
  }

  function close() {
    if (!active) return;
    active = busy = landing = false;
    activeAliasForm = null;
    if (search) search.value = '';
    generation++;
    data = null;
    list.replaceChildren();
    filters.replaceChildren();
    dialog.close?.();
    dialog.removeAttribute('open');
  }

  function render(highlightId) {
    get('close').setAttribute('aria-label', copy.close);
    get('hint').textContent = copy.hints[tab];
    filters.replaceChildren();
    list.replaceChildren();
    for (const key of Object.keys(actions)) {
      const count = data?.[key].length || 0;
      const filter = button(copy[key] + (key === 'incoming' && count ? ' (' + count + ')' : ''), 'chat-filter-tab', () => {
        if (busy) return;
        tab = key;
        if (search) search.value = '';
        status();
        render();
        filters.querySelector('.is-active')?.focus();
      });
      filter.disabled = !data;
      filter.classList.toggle('is-active', tab === key);
      filter.setAttribute('aria-pressed', String(tab === key));
      filter.dataset.tab = key;
      filters.append(filter);
    }
    if (results) results.hidden = true;
    if (search) {
      search.hidden = !data?.[tab]?.length;
      search.placeholder = copy.search;
      search.setAttribute('aria-label', copy.search);
    }
    if (!data) return;
    const people = data[tab];
    if (!people.length) {
      const empty = el('div', 'friend-empty');
      empty.append(el('p', 'subtle', copy.empty[tab]));
      if (tab === 'friends') {
        const cta = button(copy.showSuggestions, 'button button-primary', () => {
          if (busy) return;
          tab = 'suggestions';
          if (search) search.value = '';
          status();
          render();
          filters.querySelector('.is-active')?.focus();
        });
        cta.dataset.action = 'show-suggestions';
        empty.append(cta);
      }
      list.append(empty);
    }
    const first = people.find(person => person.userId === highlightId);
    for (const person of first ? [first, ...people.filter(p => p !== first)] : people) {
      const row = el('div', 'friend-row');
      const realName = person.displayName || 'NexaChat';
      const name = (typeof aliasFor === 'function' ? aliasFor(person.userId, realName) : '') || realName;
      row.dataset.userId = person.userId;
      row.dataset.search = fold(`${realName} ${name}`);
      const openPersonProfile = trigger => {
        if (typeof openProfile === 'function') openProfile(person.userId, name, trigger);
      };
      const avatarButton = el('button', 'friend-avatar-btn');
      avatarButton.type = 'button';
      avatarButton.append(avatar(person, 'avatar-sm'));
      avatarButton.setAttribute('aria-label', copy.viewProfile.replace('{name}', () => name));
      avatarButton.addEventListener('click', () => openPersonProfile(avatarButton));
      const nameButton = el('button', 'friend-name friend-name-btn');
      nameButton.type = 'button';
      nameButton.textContent = name;
      nameButton.addEventListener('click', () => openPersonProfile(nameButton));
      row.append(avatarButton, nameButton);
      const buttons = el('div', 'friend-buttons');
      for (const [i, action] of actions[tab].entries()) {
        const btn = button(copy[action], 'button ' + (i ? 'button-secondary' : 'button-primary'), () => {
          if (busy || !active) return;
          if (action === 'chat') {
            close();
            void openChat(person.userId);
          } else void change(person.userId, action);
        });
        btn.dataset.action = action;
        btn.setAttribute('aria-label', copy[action] + ' · ' + name);
        buttons.append(btn);
      }
      if (tab === 'friends' && typeof saveAlias === 'function') {
        const aliasBtn = button(copy.alias, 'button button-secondary', () => {
          if (busy || !active) return;
          openAliasForm(row, person, name, aliasBtn);
        });
        aliasBtn.dataset.action = 'alias';
        aliasBtn.setAttribute('aria-label', copy.aliasFor.replace('{name}', () => name));
        buttons.append(aliasBtn);
      }
      row.append(buttons);
      list.append(row);
    }
    filterRows();
  }

  function openAliasForm(row, person, displayLabel, trigger) {
    if (row.querySelector('.friend-alias-form')) {
      return;
    }
    for (const existing of list.querySelectorAll('.friend-alias-form')) existing.remove();
    const form = el('div', 'friend-alias-form');
    const input = el('input', 'text-input friend-alias-input');
    input.type = 'text';
    input.maxLength = 60;
    input.autocomplete = 'off';
    input.value = typeof aliasOf === 'function' ? aliasOf(person.userId) : '';
    input.placeholder = copy.alias;
    input.setAttribute('aria-label', copy.aliasFor.replace('{name}', () => displayLabel));
    const saveBtn = button(copy.aliasSave, 'button button-primary', () => void submitAlias());
    saveBtn.type = 'button';
    const cancelBtn = button(copy.aliasCancel, 'button button-secondary', () => {
      form.remove();
      trigger?.focus?.();
    });
    cancelBtn.type = 'button';
    const hint = el('p', 'friend-alias-help', copy.aliasHint);
    const formStatus = el('p', 'friend-alias-status', '');
    formStatus.setAttribute('role', 'status');
    formStatus.hidden = true;
    form.append(input, saveBtn, cancelBtn, hint, formStatus);
    row.append(form);
    input.focus?.();
    activeAliasForm = {
      input, saveBtn, cancelBtn, hint, formStatus, displayLabel,
      isSaving: () => saving,
      dismiss: () => {
        if (saving) return;
        form.remove();
        activeAliasForm = null;
        trigger?.focus?.();
      },
    };
    input.addEventListener('keydown', (event) => {
      if (event.key === 'Enter' && !event.isComposing) {
        event.preventDefault();
        void submitAlias();
      } else if (event.key === 'Escape') {
        event.preventDefault();
        event.stopPropagation();
        activeAliasForm?.dismiss();
      }
    });

    let saving = false;
    async function submitAlias() {
      if (saving || !active) return;
      saving = true;
      saveBtn.disabled = true;
      cancelBtn.disabled = true;
      input.disabled = true;
      saveBtn.textContent = copy.aliasSaving;
      formStatus.setAttribute('role', 'status');
      formStatus.hidden = true;
      try {
        const raw = String(input.value || '').trim();
        const saved = await saveAlias(person.userId, raw || null);
        if (!active) return;
        person.aliasName = typeof saved?.aliasName === 'string' ? saved.aliasName.trim() : raw;
        if (typeof saved?.displayName === 'string' && saved.displayName.trim()) {
          person.displayName = saved.displayName.trim();
        }
        render();
        activeAliasForm = null;
        status(copy.aliasSaved);
        for (const candidate of list.querySelectorAll('.friend-row')) {
          if (candidate.dataset.userId === person.userId) {
            candidate.querySelector('[data-action="alias"]')?.focus?.();
            break;
          }
        }
      } catch (error) {
        if (!active) return;
        saving = false;
        saveBtn.disabled = false;
        cancelBtn.disabled = false;
        input.disabled = false;
        saveBtn.textContent = copy.aliasSave;
        if (!onError(error)) {
          formStatus.setAttribute('role', 'alert');
          formStatus.textContent = copy.aliasFailed;
          formStatus.hidden = false;
          input.focus?.();
        }
      }
    }
  }

  function retry(message) {
    if (search) search.hidden = true;
    if (results) results.hidden = true;
    status(message, true);
    const buttonRetry = button(copy.retry, 'button button-secondary', () => void load());
    list.replaceChildren(buttonRetry);
    buttonRetry.focus();
  }

  async function load(highlightId, success) {
    const token = ++generation;
    busy = true;
    data = null;
    render();
    status(success || copy.loading);
    try {
      const result = await client.getFriendOverview();
      if (token !== generation) return;
      const viewer = getUser();
      if (!viewer) return;
      data = Object.fromEntries(Object.keys(actions).map(key => [key,
        result[key].filter(person => person?.userId && person.userId !== viewer.id)]));
      if (landing) {
        landing = false;
        if (tab === 'friends' && !data.friends.length) tab = 'suggestions';
      }
      status(success);
      render(highlightId);
      if (success) filters.querySelector('.is-active')?.focus();
    } catch (error) {
      if (token === generation && !onError(error)) retry([success, copy.error].filter(Boolean).join(' '));
    } finally {
      if (token === generation) busy = false;
    }
  }

  async function change(userId, action) {
    const token = generation;
    busy = true;
    for (const btn of dialog.querySelectorAll('button')) if (btn !== get('close')) btn.disabled = true;
    status(copy.loading);
    try {
      await client.changeFriendship(userId, action);
      if (token !== generation) return;
      onChanged();
      if (action === 'accept') {
        tab = 'friends';
        if (search) search.value = '';
      }
      await load(userId, copy.done[action]);
    } catch (error) {
      if (token !== generation || onError(error)) return;
      busy = false;
      render();
      if ([404, 409].includes(error.status)) retry(copy.stale);
      else {
        status(error.status === 429 ? copy.cooldown : copy.failed, true);
        const row = Array.from(list.querySelectorAll('.friend-row')).find((item) => item.dataset?.userId === userId);
        const target = row?.querySelector?.(`[data-action="${action}"]`) || filters.querySelector('.is-active');
        target?.focus?.();
      }
    }
  }

  function open(section = 'suggestions', highlightId) {
    if (!dialog || !getUser() || active) return;
    active = true;
    landing = true;
    tab = section;
    if (typeof ensureContacts === 'function') ensureContacts();
    if (dialog.showModal) dialog.showModal();
    else dialog.setAttribute('open', '');
    void load(highlightId);
  }

  function contactsChanged() {
    if (active && !busy && !list.querySelector('.friend-alias-form')) render();
  }

  get('btn')?.addEventListener('click', () => open());
  get('close')?.addEventListener('click', close);
  dialog?.addEventListener('cancel', event => {
    event.preventDefault();
    if (activeAliasForm && list.querySelector('.friend-alias-form')) {
      activeAliasForm.dismiss();
      return;
    }
    close();
  });
  return {
    open, close, contactsChanged,
    setLanguage(lang) {
      copy = resolveCopy(labels, lang, 'friends');
      if (!active || busy) return;
      if (list.querySelector('.friend-alias-form')) {
        get('close').setAttribute('aria-label', copy.close);
        get('hint').textContent = copy.hints[tab];
        if (search) {
          search.placeholder = copy.search;
          search.setAttribute('aria-label', copy.search);
        }
        if (activeAliasForm) {
          activeAliasForm.input.placeholder = copy.alias;
          activeAliasForm.input.setAttribute('aria-label', copy.aliasFor.replace('{name}', () => activeAliasForm.displayLabel));
          activeAliasForm.saveBtn.textContent = activeAliasForm.isSaving() ? copy.aliasSaving : copy.aliasSave;
          activeAliasForm.cancelBtn.textContent = copy.aliasCancel;
          activeAliasForm.hint.textContent = copy.aliasHint;
        }
        return;
      }
      render();
    },
  };
}
