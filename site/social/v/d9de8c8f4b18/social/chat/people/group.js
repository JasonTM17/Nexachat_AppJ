import { resolveCopy } from '../../i18n/registry.js';
// Keep the picker independent of the inbox, transport and conversation cache.
const labels = {
  vi: {
    close: 'Đóng', remove: 'Bỏ chọn', submit: 'Tạo nhóm', busy: 'Đang tạo…',
    uncertain: 'Chưa xác nhận được kết quả. Kiểm tra hộp thư trước khi thử lại.',
    limit: 'Nhóm vượt giới hạn thành viên.',
  },
  en: {
    close: 'Close', remove: 'Remove', submit: 'Create group', busy: 'Creating…',
    uncertain: 'Result unknown. Check your inbox before retrying.',
    limit: 'Group member limit exceeded.',
  },
};

export function initGroupPicker({ $, el, avatar, tr, client, getUser, onError, onCreated, refreshInbox, beforeOpen, setTimer, clearTimer }) {
  const get = key => $('chat-new-group-' + key);
  const dialog = get('dialog');
  const title = get('title-input');
  const search = get('search');
  const selected = new Map();
  let copy = labels.vi;
  let generation = 0;
  let timer = null;
  let active = false;
  let busy = false;
  let pending = null;
  let contacts = null;

  function status(text = '', error = false) {
    const node = get('status');
    node.hidden = !text;
    node.setAttribute('role', error ? 'alert' : 'status');
    node.classList.toggle('is-error', error);
    title.removeAttribute('aria-invalid');
    search.removeAttribute('aria-invalid');
    node.classList.toggle('info', !error);
    node.textContent = text;
  }

  function valid() {
    const name = title.value.trim();
    return name.length > 0 && name.length <= 80 && selected.size >= 2 && selected.size <= 200;
  }

  function controls() {
    const create = get('create');
    create.disabled = busy || !valid();
    create.setAttribute('aria-busy', String(busy));
    create.textContent = busy ? copy.busy : copy.submit;
    for (const node of [title, search, get('cancel')]) node.disabled = busy;
    get('close').disabled = false;
    for (const option of get('results').querySelectorAll('.chat-group-member-option')) {
      const chosen = selected.has(option.dataset.userId);
      option.disabled = busy || (!chosen && selected.size >= 200);
      option.classList.toggle('is-selected', chosen);
      option.setAttribute('aria-pressed', String(chosen));
      option.querySelector('.chat-group-member-check').textContent = chosen ? '✓' : '+';
    }
    for (const btn of get('selected').querySelectorAll('button')) btn.disabled = busy;
  }

  function renderSelection() {
    get('selected-count').textContent = selected.size
      ? tr('groupSelectedCount', { count: selected.size }) : tr('groupMembersHelp');
    const chips = get('selected');
    chips.replaceChildren();
    for (const [id, name] of selected) {
      const chip = el('span', 'chat-group-chip');
      chip.dataset.userId = id;
      const remove = el('button', 'chat-group-chip-remove', '×');
      remove.type = 'button';
      remove.setAttribute('aria-label', copy.remove + ' ' + name);
      remove.addEventListener('click', () => {
        if (busy) return;
        selected.delete(id);
        renderSelection();
        search.focus();
      });
      chip.append(el('span', 'chat-group-chip-name', name), remove);
      chips.append(chip);
    }
    controls();
  }

  async function load(query, token, restoreRetryFocus = false) {
    try {
      const res = await (query ? client.searchChatUsers(query) : contacts ?? client.listChatContacts());
      if (token !== generation || !active) return;
      if (!query) contacts = res;
      const seen = new Set([getUser()?.id]);
      const rows = [];
      for (const person of Array.isArray(res) ? res : res?.items || []) {
        const id = person?.contactUserId || person?.userId || person?.id;
        if (!id || seen.has(id)) continue;
        seen.add(id);
        const name = person.aliasName || person.displayName || person.phone || 'NexaChat';
        const row = el('button', 'chat-user-result chat-group-member-option');
        row.type = 'button';
        row.dataset.userId = id;
        const meta = el('span', 'chat-user-result-meta');
        meta.append(el('span', 'chat-user-result-name', name));
        if (person.phone) meta.append(el('span', 'chat-user-result-sub', person.phone));
        const check = el('span', 'chat-group-member-check');
        check.setAttribute('aria-hidden', 'true');
        row.append(avatar({ displayName: name, avatarUrl: person.avatarUrl }, 'avatar-sm'), meta, check);
        row.addEventListener('click', () => {
          if (busy || !active || row.disabled) return;
          if (selected.has(id)) selected.delete(id);
          else selected.set(id, name);
          status();
          renderSelection();
        });
        rows.push(row);
      }
      get('results').replaceChildren(...rows);
      status(rows.length ? '' : tr(query ? 'noSearchUsers' : 'noSuggestedContacts'));
      controls();
      if (restoreRetryFocus) (rows[0] || search)?.focus?.();
    } catch (error) {
      if (token !== generation || !active || onError(error)) return;
      status(tr(query ? 'searchUsersError' : 'contactsError'), true);
      const retry = el('button', 'button button-secondary', tr('tryAgain'));
      retry.type = 'button';
      retry.addEventListener('click', () => refresh(false, true));
      get('results').replaceChildren(retry);
      if (restoreRetryFocus) retry.focus?.();
    }
  }

  function refresh(debounce, restoreRetryFocus = false) {
    if (busy || !active) return;
    const token = ++generation;
    const query = search.value.trim();
    if (timer !== null) clearTimer(timer);
    get('results').replaceChildren();
    status(tr(query ? 'searchingUsers' : 'loadingContacts'));
    if (debounce) timer = setTimer(() => { timer = null; void load(query, token, restoreRetryFocus); }, 220);
    else void load(query, token, restoreRetryFocus);
  }

  function setLanguage(lang) {
    if (lang) copy = resolveCopy(labels, lang, 'group');
    if (!active) return;
    get('close').setAttribute('aria-label', copy.close);
    search.placeholder = tr('newSearchPlaceholder');
    search.setAttribute('aria-label', tr('newSearchLabel'));
    renderSelection();
  }

  function close() {
    if (!active) return;
    active = busy = false;
    generation++;
    if (timer !== null) clearTimer(timer);
    timer = null;
    contacts = null;
    selected.clear();
    search.value = title.value = '';
    get('results').replaceChildren();
    get('selected').replaceChildren();
    dialog.close?.();
    dialog.removeAttribute('open');
    if (!pending) get('btn').focus?.();
  }

  async function submit(event) {
    event.preventDefault();
    if (!active || busy || !getUser()) return;
    if (!valid()) {
      const name = title.value.trim();
      const titleError = !name || name.length > 80;
      const field = titleError ? title : search;
      status(tr(titleError ? (name ? 'groupTitleTooLong' : 'groupTitleRequired') : 'groupMembersRequired'), true);
      field.setAttribute('aria-invalid', 'true');
      field.focus();
      return;
    }
    const token = ++generation;
    if (timer !== null) clearTimer(timer);
    timer = null;
    busy = true;
    controls();
    status(copy.busy);
    let created;
    const request = new AbortController();
    pending = request;
    get('btn').disabled = true;
    const timeout = setTimer(() => request.abort(), 30000);
    try {
      created = await client.createGroupConversation(
        { title: title.value.trim(), memberIds: [...selected.keys()] }, { signal: request.signal });
      if (!created?.id) throw new Error('Missing group');
    } catch (error) {
      if (token !== generation || onError(error)) return;
      busy = false;
      controls();
      if (request.signal.aborted) {
        status(copy.uncertain, true);
        void refreshInbox();
      } else {
        status(error?.payload?.error?.details?.limit ? copy.limit : error?.status === 400 ? tr('groupCreateInvalid') : tr('groupCreateFailed'), true);
      }
      return;
    } finally {
      clearTimer(timeout);
      if (pending === request) {
        pending = null;
        get('btn').disabled = false;
        if (!active && getUser()) void refreshInbox();
      }
    }
    if (token !== generation || !active || !getUser()) return;
    // Creation returns ConversationResponse, which omits the inbox title.
    const group = { ...created, title: title.value.trim() };
    close();
    onCreated(group);
  }

  get('btn')?.addEventListener('click', () => {
    if (!dialog || active || pending || !getUser()) return;
    beforeOpen();
    active = true;
    setLanguage();
    if (dialog.showModal) dialog.showModal();
    else dialog.setAttribute('open', '');
    title.focus();
    refresh(false);
  });
  get('close')?.addEventListener('click', close);
  get('cancel')?.addEventListener('click', close);
  dialog?.addEventListener('cancel', event => {
    event.preventDefault();
    close();
  });
  title?.addEventListener('input', () => {
    if (title.hasAttribute('aria-invalid')) status();
    controls();
  });
  search?.addEventListener('input', () => refresh(true));
  search?.addEventListener('keydown', event => { if (event.key === 'Enter') event.preventDefault(); });
  get('form')?.addEventListener('submit', submit);
  function reset() {
    close();
    pending?.abort();
    pending = null;
    if (get('btn')) get('btn').disabled = false;
  }
  return { close, reset, setLanguage };
}
