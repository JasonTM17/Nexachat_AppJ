import { fold } from '../../home.js';

const labels = {
  vi: {
    search: 'Tìm theo tên', matches: 'kết quả', noMatch: 'Không tìm thấy tên phù hợp.',
    suggestions: 'Gợi ý', incoming: 'Lời mời', outgoing: 'Đã gửi', friends: 'Bạn bè',
    request: 'Kết bạn', accept: 'Đồng ý', decline: 'Từ chối', cancel: 'Thu hồi', hide: 'Ẩn', chat: 'Nhắn tin',
    viewProfile: 'Xem hồ sơ {name}',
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

export function initFriends({ $, el, avatar, client, getUser, onError, onChanged, openChat, openProfile }) {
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
      row.hidden = !fold(row.querySelector('.friend-name').textContent).includes(query);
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
      const name = person.displayName || 'NexaChat';
      row.dataset.userId = person.userId;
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
      row.append(buttons);
      list.append(row);
    }
    filterRows();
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
      else status(error.status === 429 ? copy.cooldown : copy.failed, true);
    }
  }

  function open(section = 'suggestions', highlightId) {
    if (!dialog || !getUser() || active) return;
    active = true;
    landing = true;
    tab = section;
    if (dialog.showModal) dialog.showModal();
    else dialog.setAttribute('open', '');
    void load(highlightId);
  }

  get('btn')?.addEventListener('click', () => open());
  get('close')?.addEventListener('click', close);
  dialog?.addEventListener('cancel', event => { event.preventDefault(); close(); });
  return {
    open, close,
    setLanguage(lang) {
      copy = labels[lang];
      if (active && !busy) render();
    },
  };
}
