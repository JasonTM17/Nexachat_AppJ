import { isEncryptedConversation, isEncryptedMessage } from '../domain/messages.js';
import { prepareGroupAvatar } from '../compose/images.js';
import { groupText, symbol } from './group-info-copy.js';
import { createGroupPhotos } from './group-photos.js';
import { showGroupArchive, showGroupMessages, showSchedules } from './group-library.js';
import {
  GROUP_CALL_POLL_MS, GROUP_CALL_RECONCILE_MS, EMPTY_GROUP_CALL,
  parseActiveInfo, parseGroupInfo, parseRealtimeCall,
} from '../ui/group-call-active.js';

const durations = [[0, 'off'], [3600, 'hour'], [86400, 'day'], [604800, 'week'], [2592000, 'month'], [7776000, 'quarter']];
const segment = value => {
  if (typeof value !== 'string' || !/^[\w-]+$/.test(value)) throw new TypeError('Invalid identifier');
  return encodeURIComponent(value);
};

export function createGroupInfo({
  state, doc, win, client, el, els, presenter, avatarNodeFor, onError, callController, startGroupCall,
  renderInbox, renderThreadHeader, refreshInbox, notifyUnreadCount, wallpaper, media, pins, makeId, onLeave,
  onCallChange, onCallEnded, isRealtimeConnected, onCallBusy, confirm,
}) {
  const dialog = doc?.getElementById('chat-group-info');
  const identity = doc?.getElementById('chat-thread-identity');
  const t = key => groupText(state.lang, key);
  const ask = typeof confirm === 'function' ? confirm : async (message) => Boolean(win?.confirm?.(message));
  const group = () => state.conversations.find(c => c.id === state.activeConversationId && String(c.type || '').toUpperCase() === 'GROUP');
  const admin = () => group()?.members?.some(m => m.userId === state.account?.id && m.role === 'ADMIN');
  const icon = key => symbol(doc, key);
  let current = null;
  let currentPage = null;
  let endCall;
  let generation = 0;
  let status;
  let busy = false;
  let info;
  let stopCallPoll = null;
  let realtimeGuard = null;
  let activeEndpoint = true;
  let activeCallId = null;
  let activeCallToken = null;
  let callSequence = 0;
  let clearing = false;
  const photos = createGroupPhotos({
    state, client, win, onError(error, id) {
      if (!onError(error) && state.activeConversationId === id) pins.setThreadActionStatus('groupPhotoError');
    },
  });

  function notifyCallChange() {
    if (!clearing && state.enabled && state.account) onCallChange?.();
  }

  function realtimeConnected() {
    try { return Boolean(isRealtimeConnected?.()); } catch { return false; }
  }
  function pollDelay() {
    return realtimeConnected() ? GROUP_CALL_RECONCILE_MS : GROUP_CALL_POLL_MS;
  }

  function close() {
    stopCallPoll?.();
    stopCallPoll = null;
    generation += 1;
    current = null;
    currentPage = null;
    info = null;
    if (dialog?.open) dialog.close();
    dialog?.replaceChildren();
  }

  function clear() {
    clearing = true;
    close();
    endCall?.();
    endCall = null;
    activeCallId = null;
    activeCallToken = null;
    activeEndpoint = true;
    clearing = false;
    photos.clear();
  }

  function sync() {
    const conv = group();
    if (current && current !== conv?.id) close();
    if (!identity) return;
    if (conv && state.enabled && state.account) {
      identity.setAttribute('role', 'button');
      identity.setAttribute('aria-label', t('title') + ' · ' + presenter.conversationTitle(conv));
      identity.setAttribute('aria-haspopup', 'dialog');
      identity.title = t('title');
      identity.tabIndex = 0;
    } else {
      for (const attr of ['role', 'aria-label', 'aria-haspopup', 'title', 'tabindex']) identity.removeAttribute(attr);
    }
  }

  function button(text, action, cls = 'gi-btn') {
    const btn = el('button', cls, text);
    btn.type = 'button';
    btn.addEventListener('click', () => { if (!btn.disabled) action(btn); });
    return btn;
  }

  function block(...nodes) {
    const card = el('div', 'gi-block');
    card.append(...nodes);
    return card;
  }

  function row(key, value, action) {
    const btn = button('', action, 'gi-row');
    btn.dataset.groupAction = key;
    btn.append(icon(key), el('span', 'gi-label', t(key)));
    if (value !== '') btn.append(el('span', 'gi-value', String(value)));
    const next = icon('next');
    next.classList.add('gi-next');
    btn.append(next);
    return btn;
  }

  function page(key, back = home, rerender = null) {
    stopCallPoll?.();
    stopCallPoll = null;
    const token = ++generation;
    const id = current;
    const epoch = state.sessionEpoch;
    busy = false;
    const alive = () => token === generation && current === id && state.sessionEpoch === epoch
      && state.enabled && state.account && group()?.id === id;
    const header = el('header', 'gi-head');
    const backBtn = button('', back, 'gi-round');
    backBtn.setAttribute('aria-label', t(key === 'title' ? 'close' : 'back'));
    backBtn.append(icon('back'));
    const heading = el('h2', 'gi-heading', t(key));
    heading.id = 'gi-title';
    heading.tabIndex = -1;
    const actions = el('div', 'gi-end');
    header.append(backBtn, heading, actions);
    const body = el('div', 'gi-body');
    status = el('p', 'gi-status');
    status.setAttribute('role', 'status');
    dialog.replaceChildren(header, status, body);
    dialog.scrollTop = 0;
    currentPage = { key, heading, backBtn, rerender };
    heading.focus?.();
    const base = '/chat/conversations/' + segment(id);
    const request = (path, method = 'GET', data) => {
      if (!alive()) throw new Error('Stale group');
      return client.request(path.startsWith('/chat/messages/') ? path : base + path, { method, body: data });
    };
    async function run(work, success) {
      if (!alive() || busy) return;
      busy = true;
      status.textContent = t('loading');
      try {
        const result = await work();
        if (!alive()) return;
        status.textContent = '';
        busy = false;
        success?.(result);
      } catch (error) {
        if (!alive() || onError(error)) return;
        busy = false;
        status.textContent = error?.name === 'AbortError' ? '' : t('error');
      }
    }
    function patchConv(data) {
      if (!alive()) return;
      state.conversations = state.conversations.map(c => c.id === id ? { ...c, ...data } : c);
      renderInbox();
      renderThreadHeader();
      notifyUnreadCount();
    }
    return {
      id, body, actions, status, request, run, patchConv, alive, t, el, button, block,
      win, confirm: ask, segment, presenter, media, makeId, locale: state.lang === 'en' ? 'en-US' : 'vi-VN',
      jump(messageId) { if (alive()) { close(); void pins.jumpToPinnedMessage(id, { messageId }, 'resultUnavailable'); } },
    };
  }

  function startCall(video, targetConversationId, fallbackGroupName = '') {
    const conv = targetConversationId
      ? state.conversations.find(entry => entry.id === targetConversationId
          && String(entry.type || '').toUpperCase() === 'GROUP')
      : group();
    const conversationId = conv?.id || (targetConversationId ? String(targetConversationId) : '');
    if (!conversationId || !state.enabled || !state.account) return false;
    if (callController.hasActiveCall()) {
      pins.setThreadActionStatus('groupCallBusy');
      if (status) status.textContent = t('busy');
      // Callers outside the open dialog/thread (e.g. the global group-call
      // alert) need visible feedback instead of a silent dismissal.
      onCallBusy?.(conversationId);
      return false;
    }
    endCall?.();
    const callToken = ++callSequence;
    const callStartedAtMs = Date.now();
    let callOver = false;
    let endNotified = false;
    let callClose;
    let callLoading = false;
    const finish = notify => {
      callOver = true;
      // A replaced call's leave can settle after a newer call (even in the
      // same conversation) has already taken the room slot. Only the call
      // that still owns endCall/activeCallToken may clear room ownership.
      const current = callClose !== undefined && endCall === callClose;
      if (current) endCall = null;
      if (current && activeCallToken === callToken) {
        activeCallId = null;
        activeCallToken = null;
      }
      if (notify && !endNotified) {
        endNotified = true;
        // A superseded call settling late must not refresh the banner while
        // its replacement is still active.
        if (activeCallId === null) notifyCallChange();
        if (!clearing && state.enabled && state.account) {
          const durationSec = Math.max(0, Math.floor((Date.now() - callStartedAtMs) / 1000));
          onCallEnded?.(conversationId, durationSec);
        }
      }
    };
    const started = startGroupCall({
      conversationId, video: Boolean(video), client, doc, win, lang: state.lang,
      groupName: conv ? presenter.conversationTitle(conv) : (fallbackGroupName || ''),
      onEnded: () => finish(true),
      onClose: () => finish(false),
    });
    if (started && typeof started.then === 'function') {
      // The room module loads lazily on first use: own the slot while it loads
      // so the banner/alert hide immediately and a second join is refused.
      callLoading = true;
      activeCallId = conversationId;
      activeCallToken = callToken;
      endCall = () => {
        if (!callLoading) {
          callClose?.();
          return;
        }
        callLoading = false;
        callOver = true;
        if (activeCallToken === callToken) {
          activeCallId = null;
          activeCallToken = null;
        }
        notifyCallChange();
      };
      notifyCallChange();
      close();
      started.then((closeRoom) => {
        if (!callLoading || callToken !== callSequence) {
          if (closeRoom) closeRoom();
          return;
        }
        callLoading = false;
        callClose = closeRoom;
        if (callOver || !closeRoom) {
          if (activeCallToken === callToken) {
            activeCallId = null;
            activeCallToken = null;
          }
          finish(false);
          notifyCallChange();
          return;
        }
        endCall = closeRoom;
        if (activeCallToken === callToken) activeCallId = conversationId;
        notifyCallChange();
      }, (error) => {
        if (!callLoading || callToken !== callSequence) return;
        callLoading = false;
        callOver = true;
        if (activeCallToken === callToken) {
          activeCallId = null;
          activeCallToken = null;
        }
        notifyCallChange();
        onError?.(error);
      });
      return true;
    }
    callClose = started;
    endCall = callClose;
    if (!callOver) {
      activeCallId = conversationId;
      activeCallToken = callToken;
    }
    notifyCallChange();
    close();
    return true;
  }

  function home() {
    const conv = group();
    if (!current || current !== conv?.id) return close();
    const view = page('title', close);
    const { actions, body, request, run, alive } = view;
    const mayEdit = admin();
    const count = conv.members?.length ?? 0;
    info = null;
    const profile = el('div', 'gi-profile');
    profile.append(avatarNodeFor(presenter.conversationAvatarTarget(conv), 'gi-avatar'),
      el('h3', '', presenter.conversationTitle(conv)),
      button(t('moreGroup') + ' · ' + count + ' ' + t('member'), showMembers, 'gi-subtitle'));
    const quick = el('div', 'gi-quick');
    const call = video => startCall(video);
    const shortcuts = [
      ['audio', () => call(false)], ['video', () => call(true)],
      [mayEdit ? 'add' : 'members', mayEdit ? showAdd : showMembers], ['search', showSearch],
    ];
    for (const [key, action] of shortcuts) {
      const btn = button('', action, 'gi-tile');
      btn.dataset.groupAction = key;
      btn.append(icon(key), el('span', '', t(key)));
      quick.append(btn);
    }
    const content = el('div', 'gi-settings');
    body.append(profile, quick, content);
    let callSlot = null;
    const fromInfo = data => (data && typeof data === 'object' ? parseGroupInfo(data) : { ...EMPTY_GROUP_CALL });
    function callButton(kind, video, primary) {
      const btn = button(t(video ? 'joinVideo' : 'joinAudio'), () => startCall(video),
        'gi-btn ' + (primary ? 'gi-primary' : 'gi-secondary'));
      btn.dataset.callJoin = kind;
      return btn;
    }
    function renderCall(call) {
      if (!callSlot) return;
      callSlot.replaceChildren();
      const active = Boolean(call?.active && call.participants > 0);
      callSlot.hidden = !active;
      if (!active) return;
      const card = el('div', 'gi-call');
      card.setAttribute('role', 'group');
      card.setAttribute('aria-label', t('inCall'));
      const head = el('div', 'gi-call-head');
      const dot = el('span', 'gi-call-dot');
      dot.setAttribute('aria-hidden', 'true');
      head.append(dot, el('span', 'gi-call-title', t('inCall')));
      const meta = el('p', 'gi-call-meta',
        t('callPeople').replace('{count}', String(call.participants)) + ' · '
        + (call.video ? t('callMediaVideo') : t('callMediaAudio')));
      card.append(head, meta);
      const row = el('div', 'gi-call-actions');
      if (activeCallId === view.id) {
        row.append(button(t('inCallReturn'), close, 'gi-btn gi-primary'));
      } else if (call.video) {
        row.append(callButton('video', true, true), callButton('audio', false, false));
      } else {
        row.append(callButton('audio', false, true), callButton('video', true, false));
      }
      card.append(row);
      callSlot.append(card);
    }
    function render(data) {
      info = data;
      if (mayEdit) actions.append(button(t('edit'), showEdit, 'gi-round'));
      content.replaceChildren();
      callSlot = el('div', 'gi-call-slot');
      callSlot.hidden = true;
      content.append(callSlot);
      const desc = data.description || t(mayEdit ? 'writeDescription' : 'descriptionEmpty');
      content.append(mayEdit ? button(desc, showDescription, 'gi-desc') : el('div', 'gi-desc', desc));
      const countLabel = n => n ? String(n) : t('none');
      const timer = durations.find(([seconds]) => seconds === conv.disappearingSeconds)?.[1] || 'off';
      const pinned = pins.previews(conv.id);
      content.append(block(
        row('media', countLabel(data.mediaCount), showMedia),
        row('starred', countLabel(data.starredCount), showStarred),
        ...(pinned.length ? [row('pins', pinned.length, showPins)] : []),
        row('scheduled', countLabel(data.scheduledCount), showScheduledPage),
      ), block(
        row('notifications', t(conv.muted ? 'muted' : 'all'), showMute),
        row('theme', '', () => { close(); wallpaper.open(); }),
        row('photos', t(data.savePhotos || 'DEFAULT'), showPhotos),
      ), block(row('timer', t(timer), showTimer)), block(row('members', count, showMembers)),
      button(t('leave'), leave, 'gi-btn gi-danger'));
    }
    function readActive(data) {
      const fallback = fromInfo(data);
      if (!activeEndpoint || typeof client?.request !== 'function') return Promise.resolve(fallback);
      return request('/group-call/active').then(payload => {
        const parsed = parseActiveInfo(payload);
        if (parsed) return parsed;
        activeEndpoint = false;
        return fallback;
      }, error => {
        if (!alive()) return fallback;
        if (error?.status === 401) throw error;
        if (error?.status === 404 || error?.status === 405 || error?.status === 501) activeEndpoint = false;
        return fallback;
      });
    }
    function startGuard(call) {
      renderCall(call);
      let disposed = false;
      let timer = null;
      let seq = 0;
      let supported = activeEndpoint;
      let realtimeState = realtimeConnected();
      const setT = (fn, ms) => (typeof win?.setTimeout === 'function' ? win.setTimeout(fn, ms) : setTimeout(fn, ms));
      const clearT = id => (typeof win?.clearTimeout === 'function' ? win.clearTimeout(id) : clearTimeout(id));
      const live = () => !disposed && alive() && dialog?.open === true;
      function clearTimer() {
        if (timer !== null) { clearT(timer); timer = null; }
      }
      async function refresh() {
        if (!live()) return;
        const mine = ++seq;
        let next = null;
        try {
          if (supported) {
            let payload;
            let failed = false;
            try {
              payload = await request('/group-call/active');
            } catch (error) {
              if (!live() || mine !== seq) return;
              if (error?.status === 401) { onError?.(error); return; }
              if (error?.status === 404 || error?.status === 405 || error?.status === 501) {
                supported = false;
                activeEndpoint = false;
              } else if (error?.status === 403) {
                next = { ...EMPTY_GROUP_CALL };
              } else {
                failed = true;
              }
            }
            if (failed) return;
            if (next === null && supported) {
              const parsed = parseActiveInfo(payload);
              if (parsed) next = parsed;
              else { supported = false; activeEndpoint = false; }
            }
          }
          if (next === null && !supported) {
            const data = await request('/group-info');
            if (!live() || mine !== seq) return;
            if (data && typeof data === 'object') info = data;
            next = fromInfo(data);
          }
        } catch (error) {
          if (!live() || mine !== seq) return;
          if (error?.status === 401) onError?.(error);
          return;
        }
        if (!live() || mine !== seq || next === null) return;
        renderCall(next);
      }
      function schedule(delay = pollDelay()) {
        if (!live() || timer !== null || doc?.hidden === true) return;
        timer = setT(() => {
          timer = null;
          if (!live() || doc?.hidden === true) return;
          void refresh().finally(() => { if (live() && doc?.hidden !== true) schedule(); });
        }, delay);
      }
      function wake() {
        if (!live()) return;
        if (dialog?.open !== true || doc?.hidden === true) { clearTimer(); return; }
        clearTimer();
        void refresh().finally(() => schedule());
      }
      // GROUP_CALL_UPDATED is authoritative while STOMP is connected: update
      // the call card immediately and discard any older in-flight poll result.
      function applyRealtime(convId, payload) {
        if (!live() || !convId || convId !== view.id || !payload || typeof payload !== 'object') return false;
        seq += 1;
        renderCall(parseRealtimeCall(payload));
        return true;
      }
      // Reconnect catches up missed events once then reconciles slowly; losing
      // realtime replaces a pending 30s reconciliation with the 3s fallback.
      function realtimeChanged() {
        const connected = realtimeConnected();
        if (connected === realtimeState) return;
        realtimeState = connected;
        if (!live() || doc?.hidden === true) return;
        if (connected) {
          clearTimer();
          void refresh().finally(() => schedule());
        } else if (timer !== null) {
          clearTimer();
          schedule();
        }
      }
      const guard = { apply: applyRealtime, changed: realtimeChanged };
      realtimeGuard = guard;
      stopCallPoll = () => {
        disposed = true;
        seq += 1;
        clearTimer();
        if (realtimeGuard === guard) realtimeGuard = null;
        doc?.removeEventListener?.('visibilitychange', wake);
        win?.removeEventListener?.('focus', wake);
      };
      doc?.addEventListener?.('visibilitychange', wake);
      win?.addEventListener?.('focus', wake);
      schedule();
    }
    const retry = button(t('retry'), home);
    retry.hidden = true;
    body.append(retry);
    void run(async () => {
      const data = await request('/group-info');
      const call = await readActive(data);
      return { data, call };
    }, ({ data, call }) => {
      render(data);
      startGuard(call);
    }).then(() => { retry.hidden = !status?.textContent; });
  }

  function open() {
    if (!dialog || !state.enabled || !state.account || !group()) return;
    current = group().id;
    home();
    if (!dialog.open) dialog.showModal();
  }

  function showSearch() { showGroupMessages(page('search', home, showSearch)); }
  function showMedia() { showGroupArchive(page('media', home, showMedia)); }
  function showStarred() { showGroupMessages(page('starred', home, showStarred), true); }
  function showScheduledPage() { showSchedules(page('scheduled', home, showScheduledPage)); }

  function showEdit() {
    if (!admin()) return home();
    const { body, run, request, patchConv, alive } = page('edit');
    const name = el('input', 'text-input');
    name.value = presenter.conversationTitle(group());
    name.maxLength = 80;
    name.setAttribute('aria-label', t('name'));
    const avatar = el('input', 'text-input');
    avatar.type = 'file';
    avatar.accept = 'image/jpeg,image/png,image/webp';
    avatar.setAttribute('aria-label', t('avatar'));
    avatar.addEventListener('change', () => {
      const file = avatar.files[0];
      avatar.value = '';
      if (!file || !admin()) return;
      if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type)
          || !file.size || file.size > 25 * 1024 * 1024) {
        status.textContent = t('invalidAvatar');
        return;
      }
      void run(async () => {
        const photo = await prepareGroupAvatar(file);
        if (!alive() || !admin()) throw new Error('Group permissions changed');
        const form = new win.FormData();
        form.append('file', photo);
        return request('/avatar', 'POST', form);
      }, ({ avatarUrl }) => { patchConv({ avatarUrl }); home(); });
    });
    body.append(el('strong', '', t('name')), name, button(t('save'), () => {
      if (!name.value.trim() || !admin()) { name.focus(); return; }
      const title = name.value.trim();
      void run(() => request('', 'PATCH', { title }), () => { patchConv({ title }); home(); });
    }, 'gi-btn gi-primary'), el('strong', '', t('avatar')), avatar,
    button(t('description'), showDescription));
  }

  function showDescription() {
    if (!admin()) return home();
    const { body, run, request } = page('description');
    const input = el('textarea', 'text-input');
    input.setAttribute('aria-label', t('description'));
    input.maxLength = 512;
    input.rows = 6;
    input.value = info.description || '';
    body.append(input, button(t('save'), () => {
      if (admin()) void run(() => request('/group-info', 'PATCH', { description: input.value.trim() }), home);
    }, 'gi-btn gi-primary'));
    input.focus();
  }

  function showMute() {
    const { body, run, request, patchConv } = page('notifications', home, showMute);
    const conv = group();
    for (const [seconds, key] of [[0, 'all'], [3600, 'hour'], [86400, 'day'], [604800, 'week'], [-1, 'forever']]) {
      const label = seconds > 0 ? t('muteFor') + ' ' + t(key) : t(key);
      const btn = button(label, () => {
        const until = seconds > 0 ? new Date(Date.now() + seconds * 1000).toISOString() : null;
        void run(() => seconds ? request('/mute', 'PUT', until ? { mutedUntil: until } : { forever: true })
          : request('/mute', 'DELETE'), () => { patchConv({ muted: !!seconds, mutedUntil: until }); home(); });
      });
      if (seconds === 0 && !conv.muted || seconds === -1 && conv.muted && !conv.mutedUntil) btn.append(icon('check'));
      body.append(btn);
    }
    if (conv.muted && conv.mutedUntil) {
      body.append(el('p', 'gi-help', t('muted') + ' · ' + new Date(conv.mutedUntil).toLocaleString(state.lang === 'en' ? 'en-US' : 'vi-VN')));
    }
  }

  function showTimer() {
    const { body, run, request, patchConv } = page('timer', home, showTimer);
    const canChange = admin();
    body.append(el('p', 'gi-help', t(canChange ? 'timerNote' : 'adminOnly')));
    for (const [seconds, key] of durations) {
      const btn = button(t(key), () => {
        if (admin()) void run(() => request('/disappearing', 'PUT', { seconds }),
          () => { patchConv({ disappearingSeconds: seconds }); home(); });
      });
      btn.disabled = !canChange;
      if ((group().disappearingSeconds || 0) === seconds) btn.append(icon('check'));
      body.append(btn);
    }
  }

  function showPhotos() {
    const { id, body, run, request } = page('photos', home, showPhotos);
    const supported = Boolean(win?.showDirectoryPicker);
    body.append(el('p', 'gi-help', t(supported ? 'photosNote' : 'unsupported')));
    for (const mode of ['DEFAULT', 'ALWAYS', 'NEVER']) {
      const select = mode === 'ALWAYS' && supported;
      const btn = button(t(mode) + (select ? ' · ' + t('folder') : ''), () => {
        void run(() => photos.choose(id, mode,
          () => request('/group-info', 'PATCH', { savePhotos: mode })), home);
      });
      if (info.savePhotos === mode && (!select || photos.has(id))) btn.append(icon('check'));
      body.append(btn);
    }
  }

  function showPins() {
    const { body, jump, id } = page('pins', home, showPins);
    const messages = pins.previews(id);
    if (!messages.length) body.append(el('p', 'gi-help', t('emptyMedia')));
    for (const pin of messages) {
      body.append(block(button(pin.text, () => jump(pin.messageId), 'gi-preview')));
    }
  }

  function showMembers() {
    const { body, run, request, patchConv } = page('members', home, showMembers);
    if (admin()) body.append(button(t('addMember'), showAdd, 'gi-btn gi-primary'));
    const input = el('input', 'text-input');
    input.type = 'search';
    input.placeholder = t('findMember');
    input.setAttribute('aria-label', t('findMember'));
    const list = el('div', 'gi-block gi-members');
    const summary = el('p', 'gi-help');
    summary.setAttribute('role', 'status');
    body.append(input, summary, list);
    const members = group().members || [];
    const fold = text => text.toLowerCase().normalize('NFD').replace(/\p{M}/gu, '').replace(/đ/g, 'd');
    function filter() {
      const term = fold(input.value.trim());
      let count = 0;
      for (const item of list.children) {
        item.hidden = !fold(item.querySelector('.gi-label').textContent).includes(term);
        if (!item.hidden) count++;
      }
      summary.textContent = count ? count + ' ' + t('member') : t('noMember');
      list.hidden = !count;
    }
    for (const member of members) {
      const item = el('div', 'gi-person');
      const memberName = (typeof presenter.displayNameFor === 'function'
        ? presenter.displayNameFor(member.userId, member.displayName) : '') || member.displayName;
      item.append(avatarNodeFor({ ...member, displayName: memberName }, 'avatar-sm'),
        el('span', 'gi-label', memberName));
      if (member.role === 'ADMIN') item.append(el('small', '', t('admin')));
      if (admin() && member.userId !== state.account.id) {
        item.append(button(t('remove'), async (trigger) => {
          if (!admin()) return;
          if (!(await ask(t('removeConfirm'), trigger, { tone: 'danger' })) || !admin()) return;
          void run(() => request('/members/' + segment(member.userId), 'DELETE'), () => {
            patchConv({ members: group().members.filter(m => m.userId !== member.userId) });
            void refreshInbox();
            showMembers();
          });
        }, 'gi-inline gi-danger'));
      }
      list.append(item);
    }
    input.addEventListener('input', filter);
    filter();
  }

  function showAdd() {
    if (!admin()) return home();
    const { body, run, request, patchConv } = page('addMember', home, showAdd);
    const input = el('input', 'text-input');
    input.placeholder = t('people');
    input.setAttribute('aria-label', t('people'));
    const results = el('div', 'gi-results');
    function search() {
      const q = input.value.trim();
      void run(() => q ? client.searchChatUsers(q) : client.listChatContacts(), data => {
        const ids = new Set(group().members.map(m => m.userId));
        results.replaceChildren();
        for (const person of Array.isArray(data) ? data : data?.items || []) {
          const id = person.contactUserId || person.userId || person.id;
          if (!id || ids.has(id)) continue;
          ids.add(id);
          const name = person.aliasName || person.displayName || person.phone;
          const btn = button('', () => {
            if (!admin()) return;
            void run(() => request('/members', 'POST', { userIds: [id] }), () => {
              patchConv({ members: [...group().members.filter(m => m.userId !== id),
                { userId: id, displayName: name, avatarUrl: person.avatarUrl, role: 'MEMBER' }] });
              void refreshInbox();
              showMembers();
            });
          }, 'gi-person');
          btn.append(avatarNodeFor(person, 'avatar-sm'), el('span', 'gi-label', name), el('span', '', t('add')));
          results.append(btn);
        }
        if (!results.children.length) results.append(el('p', 'gi-help', t('empty')));
      });
    }
    input.addEventListener('keydown', event => { if (event.key === 'Enter') search(); });
    body.append(input, button(t('search'), search, 'gi-btn gi-primary'), results);
    search();
    input.focus();
  }

  async function leave(trigger) {
    if (busy) return;
    const conv = group();
    if (!conv) return;
    if (admin() && conv.members.length > 1 && conv.members.filter(m => m.role === 'ADMIN').length === 1) {
      status.textContent = t('onlyAdmin');
      return;
    }
    const id = current;
    const token = generation;
    if (!(await ask(t('leaveConfirm'), trigger, { confirmLabel: t('leave'), tone: 'danger' }))) return;
    // The dialog may have closed or switched conversations while the confirm was open.
    if (busy || generation !== token || current !== id || !group()) return;
    busy = true;
    client.request('/chat/conversations/' + segment(id) + '/leave', { method: 'POST' }).then(() => {
      if (generation !== token) return;
      close();
      onLeave?.(id);
      void refreshInbox();
    }).catch(error => {
      if (generation === token && !onError(error)) { busy = false; status.textContent = t('error'); }
    });
  }

  async function star(msg) {
    const id = group()?.id;
    if (!id || msg?.conversationId !== id || msg.viewOnce || isEncryptedConversation(group()) || isEncryptedMessage(msg) || msg.deletedAt) return;
    const epoch = state.sessionEpoch;
    try {
      await client.request('/chat/messages/' + segment(msg.id) + '/star', { method: 'PUT' });
      if (epoch === state.sessionEpoch && id === group()?.id) pins.setThreadActionStatus('groupStarred');
    } catch (err) {
      if (epoch === state.sessionEpoch && id === group()?.id && !onError(err)) pins.setThreadActionStatus('groupStarError');
    }
  }

  identity?.addEventListener('click', open);
  identity?.addEventListener('keydown', event => {
    if (group() && (event.key === 'Enter' || event.key === ' ')) { event.preventDefault(); open(); }
  });
  els.threadAvatar?.addEventListener('click', open);
  dialog?.addEventListener('cancel', () => close());
  dialog?.addEventListener('click', event => { if (event.target === dialog) close(); });
  function syncLanguage() {
    sync();
    if (!dialog?.open || !current) return;
    if (currentPage?.key === 'title') {
      home();
      return;
    }
    if (typeof currentPage?.rerender === 'function' && !busy) {
      currentPage.rerender();
      return;
    }
    if (currentPage?.heading) currentPage.heading.textContent = t(currentPage.key);
    if (currentPage?.backBtn) currentPage.backBtn.setAttribute('aria-label', t('back'));
  }

  return {
    open, close, clear, sync, syncLanguage, star, startCall, incoming: photos.incoming,
    isInCall: conversationId => Boolean(conversationId && activeCallId === conversationId),
    applyRealtime: (convId, payload) => Boolean(realtimeGuard?.apply(convId, payload)),
    realtimeChanged: () => { realtimeGuard?.changed(); },
  };
}
