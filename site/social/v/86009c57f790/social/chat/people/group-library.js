import { isEncryptedMessage } from '../domain/messages.js';

function dateLabel(value, locale) {
  return new Date(value).toLocaleString(locale, { dateStyle: 'short', timeStyle: 'short' });
}

function safeLink(value) {
  try {
    const url = new URL(value);
    if (['https:', 'http:'].includes(url.protocol) && !url.username && !url.password) return url.href;
  } catch { /* Skip malformed or unsupported links. */ }
  return null;
}

export function showGroupArchive({ body, run, request, t, el, button, block, media, locale, jump }) {
  const options = el('div', 'gi-switch');
  const results = el('div', 'gi-results');
  const more = button(t('more'), () => load(selected, next));
  more.hidden = true;
  let selected, next;
  function load(kind, cursor) {
    const params = new URLSearchParams({ type: kind, limit: 20 });
    if (cursor) params.set('cursor', cursor);
    void run(() => request('/archive?' + params), data => {
      selected = kind;
      for (const btn of options.children) btn.setAttribute('aria-pressed', String(btn.dataset.kind === kind));
      if (!cursor) results.replaceChildren();
      for (const item of data.items) {
        const a = item.attachment;
        const url = safeLink(item.link?.url);
        let preview;
        if (a?.id && !a.encrypted && !a.viewOnce) {
          preview = media.buildAttachmentView({ ...a, originalName: a.fileName || a.originalName }, { eager: true });
        } else if (url) {
          preview = el('a', 'gi-link', url);
          preview.href = url;
          preview.target = '_blank';
          preview.rel = 'noopener noreferrer';
        } else continue;
        results.append(block(preview, button(dateLabel(item.createdAt, locale) + ' ›',
          () => jump(item.messageId), 'gi-inline')));
      }
      next = data.nextCursor;
      more.hidden = !next;
      if (!results.children.length && !next) results.append(el('p', 'gi-help', t('emptyMedia')));
    });
  }
  for (const kind of ['MEDIA', 'LINK', 'FILE']) {
    const btn = button(t(kind), () => load(kind));
    btn.dataset.kind = kind;
    options.append(btn);
  }
  body.append(options, results, more);
  load('MEDIA');
}

export function showGroupMessages(page, starred = false) {
  const { id, run, request, body, button, block, el, presenter, t, locale, jump, segment } = page;
  const results = el('div', 'gi-results');
  let next, query;
  const more = button(t('more'), () => load(query, next));
  more.hidden = true;
  const empty = () => {
    if (!results.children.length && !next) results.append(el('p', 'gi-help', t(starred ? 'emptyStars' : 'empty')));
  };
  function load(q, cursor) {
    const params = new URLSearchParams({ limit: 20 });
    params.set(starred ? 'conversationId' : 'q', starred ? id : q);
    if (cursor) params.set(starred ? 'cursor' : 'beforeSeq', cursor);
    void run(() => request((starred ? '/chat/messages/starred?' : '/messages/search?') + params), data => {
      if (!cursor) results.replaceChildren();
      query = q;
      for (const item of data.items) {
        const msg = starred ? item.message : item;
        if (msg?.conversationId !== id || msg.deletedAt || msg.viewOnce || isEncryptedMessage(msg)
          || Date.parse(msg.expiresAt) <= Date.now()) continue;
        const text = msg.content ? presenter.humanizeSharedText(msg.content)
          : msg.attachments?.[0]?.originalName || t('media');
        const preview = button('', () => jump(msg.id), 'gi-preview');
        preview.append(el('small', '', [msg.senderDisplayName, dateLabel(msg.createdAt, locale)].filter(Boolean).join(' · ')),
          el('span', '', text));
        const card = block(preview);
        if (starred) card.append(button(t('unstar'), () => {
          void run(() => request('/chat/messages/' + segment(msg.id) + '/star', 'DELETE'),
            () => { card.remove(); empty(); });
        }, 'gi-inline'));
        results.append(card);
      }
      next = starred ? data.nextCursor : (data.hasMore && data.nextBeforeSeq);
      more.hidden = !next;
      empty();
    });
  }
  if (starred) load();
  else {
    const input = el('input', 'text-input');
    input.type = 'search';
    input.placeholder = t('keywords');
    input.setAttribute('aria-label', t('keywords'));
    input.maxLength = 100;
    const search = button(t('search'), () => load(input.value.trim()), 'gi-btn gi-primary');
    search.disabled = true;
    input.addEventListener('input', () => { search.disabled = input.value.trim().length < 2; });
    input.addEventListener('keydown', e => { if (e.key === 'Enter') search.click(); });
    body.append(input, search);
    input.focus();
  }
  body.append(results, more);
}

function localTime(timestamp) {
  const date = new Date(timestamp);
  return new Date(date.getTime() - date.getTimezoneOffset() * 60000).toISOString().slice(0, 16);
}

export function showSchedules({ win, confirm, id, run, request, body, button, block, el, t, locale, makeId, segment, status }) {
  const path = '/scheduled-messages';
  const ask = typeof confirm === 'function' ? confirm : async (message) => Boolean(win?.confirm?.(message));
  const results = el('div', 'gi-results');
  const input = el('textarea', 'text-input');
  input.rows = 3;
  input.placeholder = t('body');
  input.setAttribute('aria-label', t('body'));
  input.maxLength = 10000;
  const time = el('input', 'text-input');
  time.id = 'gi-schedule-time';
  time.type = 'datetime-local';
  const timeLabel = el('label', '', t('sendAt'));
  timeLabel.htmlFor = time.id;
  timeLabel.style.fontWeight = '600';
  const reset = button(t('cancelEdit'), () => edit(null));
  const submit = button('', save, 'gi-btn gi-primary');
  let editing, key;
  function edit(item) {
    editing = item?.id;
    key = editing ? null : makeId();
    input.value = item?.body || '';
    time.value = localTime(item?.sendAt || Date.now() + 3600000);
    submit.textContent = t(editing ? 'save' : 'schedule');
    reset.hidden = !editing;
    if (editing) input.focus();
  }
  function save() {
    const text = input.value.trim();
    if (!text) {
      status.textContent = t('bodyRequired');
      input.focus();
      return;
    }
    const date = new Date(time.value);
    const wait = date.getTime() - Date.now();
    if (!(wait >= 60000 && wait <= 365 * 86400000)) {
      status.textContent = t('scheduleHelp');
      time.focus();
      return;
    }
    const payload = { body: text, sendAt: date.toISOString() };
    void run(() => editing
      ? request(path + '/' + segment(editing), 'PATCH', payload)
      : request(path, 'POST', { ...payload, clientMessageId: key }),
    () => { edit(null); load(); });
  }
  function load() {
    void run(() => request(path), items => {
      results.replaceChildren();
      for (const item of items) {
        if (item.conversationId !== id || !['PENDING', 'FAILED', 'SENT'].includes(item.status)) continue;
        const card = block(el('small', 'gi-help', t(item.status) + ' · ' + dateLabel(item.sendAt, locale)),
          el('p', 'gi-scheduled', item.body));
        if (item.status === 'PENDING') card.append(button(t('edit'), () => edit(item), 'gi-inline'),
          button(t('cancel'), async (trigger) => {
            if (!(await ask(t('cancelConfirm'), trigger, { confirmLabel: t('cancel'), tone: 'danger' }))) return;
            void run(() => request(path + '/' + segment(item.id), 'DELETE'), () => {
              if (editing === item.id) edit(null);
              load();
            });
          }, 'gi-inline gi-danger'));
        results.append(card);
      }
      if (!results.children.length) results.append(el('p', 'gi-help', t('emptyScheduled')));
    });
  }
  body.append(input, timeLabel, time, el('p', 'gi-help', t('scheduleHelp')), submit, reset, results);
  edit(null);
  load();
}
