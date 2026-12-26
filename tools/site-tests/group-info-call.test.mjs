import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createGroupInfo } from '../../site/social/chat/people/group-info.js';
import { GROUP_CALL_POLL_MS, GROUP_CALL_RECONCILE_MS, parseRealtimeCall } from '../../site/social/chat/ui/group-call-active.js';

const flush = async () => {
  for (let i = 0; i < 6; i += 1) await new Promise(done => setImmediate(done));
};

function createClock() {
  let now = 0;
  let nextId = 1;
  const jobs = new Map();
  return {
    setTimeout(fn, delay) {
      const id = nextId++;
      jobs.set(id, { at: now + Math.max(0, Number(delay) || 0), fn });
      return id;
    },
    clearTimeout(id) { jobs.delete(id); },
    get pending() { return jobs.size; },
    get nextDelay() {
      let min = Infinity;
      for (const job of jobs.values()) min = Math.min(min, job.at - now);
      return min;
    },
    async advance(ms) {
      const target = now + ms;
      for (;;) {
        let chosen = null;
        for (const [id, job] of jobs) {
          if (job.at <= target && (!chosen || job.at < chosen.job.at || (job.at === chosen.job.at && id < chosen.id))) {
            chosen = { id, job };
          }
        }
        if (!chosen) break;
        jobs.delete(chosen.id);
        now = chosen.job.at;
        chosen.job.fn();
        await flush();
      }
      now = target;
      await flush();
    },
  };
}

function makeNode(tag = 'div') {
  const listeners = new Map();
  const classes = new Set();
  const node = {
    tagName: tag.toUpperCase(), id: '', className: '', textContent: '', hidden: false, disabled: false,
    open: false, scrollTop: 0, dataset: {}, attributes: {}, children: [], value: '',
    classList: {
      add(name) { classes.add(name); node.className = [...classes].join(' '); },
      toggle(name, force) {
        const want = force === undefined ? !classes.has(name) : Boolean(force);
        if (want) classes.add(name);
        else classes.delete(name);
        node.className = [...classes].join(' ');
        return want;
      },
      contains(name) { return classes.has(name); },
    },
    append(...items) { this.children.push(...items); this.lastElementChild = items.at(-1); },
    replaceChildren(...items) { this.children = [...items]; this.lastElementChild = items.at(-1); },
    setAttribute(name, value) { this.attributes[name] = String(value); if (name === 'id') this.id = String(value); },
    removeAttribute() {},
    addEventListener(type, fn) { if (!listeners.has(type)) listeners.set(type, []); listeners.get(type).push(fn); },
    dispatch(type, event = {}) { for (const fn of listeners.get(type) || []) fn({ type, ...event }); },
    click() {
      if (this.disabled) return;
      this.dispatch('click');
    },
    focus() { this.focused = true; },
    showModal() { this.open = true; },
    close() { this.open = false; },
  };
  return node;
}

function walk(node, visit) {
  visit(node);
  for (const child of node.children || []) walk(child, visit);
}

function findAll(root, predicate) {
  const found = [];
  walk(root, node => { if (predicate(node)) found.push(node); });
  return found;
}

function byClass(root, cls) {
  return findAll(root, node => String(node.className || '').split(/\s+/).includes(cls));
}

function makeEnv({
  lang = 'vi', active, info = {}, activeError, callActive = false, callThrows, deferEnded = false,
  realtime = false, realtimeCallback = true, lazyStart = false,
} = {}) {
  let realtimeConnected = realtime;
  const clock = createClock();
  const dialog = makeNode('dialog');
  const identity = makeNode('div');
  const doc = {
    hidden: false, listeners: new Map(),
    getElementById(id) {
      if (id === 'chat-group-info') return dialog;
      if (id === 'chat-thread-identity') return identity;
      return null;
    },
    createElement: tag => makeNode(tag),
    createElementNS: (ns, tag) => makeNode(tag),
    addEventListener(type, fn) { if (!this.listeners.has(type)) this.listeners.set(type, []); this.listeners.get(type).push(fn); },
    removeEventListener(type, fn) {
      const list = this.listeners.get(type);
      if (!list) return;
      const index = list.indexOf(fn);
      if (index >= 0) list.splice(index, 1);
    },
    fire(type, event = {}) { for (const fn of [...(this.listeners.get(type) || [])]) fn({ type, ...event }); },
  };
  const win = {
    listeners: new Map(),
    setTimeout: (fn, ms) => clock.setTimeout(fn, ms),
    clearTimeout: id => clock.clearTimeout(id),
    addEventListener(type, fn) { if (!this.listeners.has(type)) this.listeners.set(type, []); this.listeners.get(type).push(fn); },
    removeEventListener(type, fn) {
      const list = this.listeners.get(type);
      if (!list) return;
      const index = list.indexOf(fn);
      if (index >= 0) list.splice(index, 1);
    },
    fire(type, event = {}) { for (const fn of [...(this.listeners.get(type) || [])]) fn({ type, ...event }); },
    confirm: () => true,
  };
  const state = {
    lang, enabled: true, account: { id: 'me' }, activeConversationId: 'g', sessionEpoch: 1,
    conversations: [{
      id: 'g', type: 'GROUP', title: 'Nhóm cuối tuần', muted: false, disappearingSeconds: 0,
      members: [
        { userId: 'me', displayName: 'Minh Anh', role: 'ADMIN' },
        { userId: 'a', displayName: 'Ngọc Lan', role: 'MEMBER' },
      ],
    }],
  };
  const requests = [];
  let activeResponse = active;
  let infoResponse = { mediaCount: 2, starredCount: 1, scheduledCount: 0, savePhotos: 'DEFAULT', ...info };
  const client = {
    async request(path, options = {}) {
      requests.push({ path, method: options.method || 'GET', body: options.body });
      if (path.endsWith('/group-call/active')) {
        if (activeError) throw activeError;
        return typeof activeResponse === 'function' ? activeResponse() : activeResponse;
      }
      if (path.endsWith('/group-info')) {
        return typeof infoResponse === 'function' ? infoResponse() : infoResponse;
      }
      return {};
    },
  };
  const calls = { started: [], closed: [], releaseEnded: [], changes: 0, busy: [], statuses: [], onCallBusy: [] };
  const startGroupCall = options => {
    calls.started.push(options);
    let closed = false;
    const close = () => {
      if (closed) return;
      closed = true;
      calls.closed.push(options);
      // group-call.js closes the dialog immediately and notifies onEnded once
      // the leave request settles.
      options.onClose?.();
      if (deferEnded) calls.releaseEnded.push(() => options.onEnded?.());
      else options.onEnded?.();
    };
    return close;
  };
  let pendingStart = null;
  const startGroupCallLazy = options => {
    calls.started.push(options);
    return new Promise((resolve, reject) => { pendingStart = { options, resolve, reject }; });
  };
  const makeClose = options => {
    let closed = false;
    return () => {
      if (closed) return;
      closed = true;
      calls.closed.push(options);
      options.onClose?.();
      options.onEnded?.();
    };
  };
  const groupInfo = createGroupInfo({
    state, doc, win, client,
    el: (tag, cls, text = '') => {
      const node = makeNode(tag);
      node.className = cls;
      node.textContent = text;
      return node;
    },
    els: { threadAvatar: null },
    presenter: {
      conversationTitle: conv => conv.title,
      conversationAvatarTarget: conv => conv,
    },
    avatarNodeFor: target => {
      const node = makeNode('span');
      node.textContent = target.displayName || target.title || '';
      return node;
    },
    onError: () => false,
    callController: { hasActiveCall: () => callActive },
    startGroupCall: lazyStart ? startGroupCallLazy : startGroupCall,
    renderInbox() {}, renderThreadHeader() {}, refreshInbox: async () => {}, notifyUnreadCount() {},
    wallpaper: { open() {} }, media: {}, pins: { previews: () => [], setThreadActionStatus: key => calls.statuses.push(key) },
    makeId: () => 'id-1',
    onLeave() {},
    onCallChange: () => { calls.changes += 1; },
    onCallBusy: conversationId => calls.onCallBusy.push(conversationId),
    ...(realtimeCallback ? { isRealtimeConnected: () => realtimeConnected } : {}),
  });
  return {
    clock, dialog, identity, doc, win, state, client, requests, calls, groupInfo,
    resolveStart: () => { const close = makeClose(pendingStart.options); pendingStart.resolve(close); return close; },
    rejectStart: error => pendingStart.reject(error),
    setActive: value => { activeResponse = value; },
    setInfo: value => { infoResponse = { mediaCount: 2, starredCount: 1, scheduledCount: 0, savePhotos: 'DEFAULT', ...value }; },
    setCallActive: value => { callActive = value; },
    setRealtime: value => { realtimeConnected = value; },
  };
}

function openInfo(env) {
  env.groupInfo.open();
  return flush();
}

function clickFirst(root, predicate) {
  const node = findAll(root, predicate)[0];
  assert.ok(node, 'expected clickable node');
  node.click();
  return node;
}

test('active video call renders a visible action block and primary join passes video true', async () => {
  const env = makeEnv({ lang: 'vi', active: { active: true, participants: 2, video: true } });
  await openInfo(env);
  assert.equal(env.dialog.open, true);
  const slot = byClass(env.dialog, 'gi-call-slot')[0];
  assert.ok(slot);
  assert.equal(slot.hidden, false);
  const card = byClass(env.dialog, 'gi-call')[0];
  assert.ok(card);
  const text = findAll(card, node => !!node.textContent).map(node => node.textContent).join(' | ');
  assert.match(text, /Cuộc gọi nhóm đang diễn ra/);
  assert.match(text, /2 người đang tham gia/);
  assert.match(text, /Có video/);
  const primary = byClass(card, 'gi-primary')[0];
  const secondary = byClass(card, 'gi-secondary')[0];
  assert.equal(primary.textContent, 'Tham gia video');
  assert.equal(primary.dataset.callJoin, 'video');
  assert.equal(secondary.textContent, 'Tham gia thoại');
  assert.equal(secondary.dataset.callJoin, 'audio');
  assert.equal(env.calls.started.length, 0);
  primary.click();
  assert.equal(env.calls.started.length, 1);
  assert.equal(env.calls.started[0].video, true);
  assert.equal(env.calls.started[0].conversationId, 'g');
  assert.equal(env.calls.started[0].groupName, 'Nhóm cuối tuần');
  assert.equal(env.calls.started[0].lang, 'vi');
  assert.equal(env.groupInfo.isInCall('g'), true);
  assert.equal(env.dialog.open, false, 'group info closes when the call starts');
  assert.ok(env.calls.changes >= 1);
  // Ending the call clears the room ownership and notifies the banner to refresh.
  env.groupInfo.clear();
  assert.equal(env.groupInfo.isInCall('g'), false);
});

test('audio call joins voice by default while keeping an explicit video choice', async () => {
  const env = makeEnv({ lang: 'en', active: { active: true, participants: 1, video: false } });
  await openInfo(env);
  const card = byClass(env.dialog, 'gi-call')[0];
  const text = findAll(card, node => !!node.textContent).map(node => node.textContent).join(' | ');
  assert.match(text, /Group call in progress/);
  assert.match(text, /1 in the call/);
  assert.match(text, /Voice only/);
  const primary = byClass(card, 'gi-primary')[0];
  const secondary = byClass(card, 'gi-secondary')[0];
  assert.equal(primary.textContent, 'Join voice');
  assert.equal(primary.dataset.callJoin, 'audio');
  assert.equal(secondary.textContent, 'Join video');
  secondary.click();
  assert.equal(env.calls.started.at(-1).video, true);
  assert.equal(env.calls.started.at(-1).lang, 'en');
});

test('group info polls every 3s while open and stops on close, navigation, or logout', async () => {
  const env = makeEnv({ lang: 'vi', active: { active: true, participants: 2, video: true } });
  await openInfo(env);
  assert.equal(env.clock.nextDelay, 3000);
  const initialRequests = env.requests.length;
  env.setActive({ active: true, participants: 3, video: false });
  await env.clock.advance(2999);
  assert.equal(env.requests.length, initialRequests);
  assert.match(byClass(env.dialog, 'gi-call')[0].children[1].textContent, /2 người/);
  await env.clock.advance(1);
  assert.equal(env.requests.length, initialRequests + 1);
  const card = byClass(env.dialog, 'gi-call')[0];
  assert.match(card.children[1].textContent, /3 người đang tham gia · Chỉ thoại/);
  assert.equal(byClass(card, 'gi-primary')[0].textContent, 'Tham gia thoại');
  assert.equal(byClass(card, 'gi-primary')[0].dataset.callJoin, 'audio');
  // Ending the call removes the block but keeps the rest of the dialog.
  env.setActive({ active: false, participants: 0, video: false });
  await env.clock.advance(3000);
  assert.equal(byClass(env.dialog, 'gi-call').length, 0);
  assert.equal(byClass(env.dialog, 'gi-call-slot')[0].hidden, true);
  assert.equal(byClass(env.dialog, 'gi-tile').length, 4);
  // Visibility hidden pauses polling; focus refreshes immediately and resumes.
  env.doc.hidden = true;
  env.doc.fire('visibilitychange');
  assert.equal(env.clock.pending, 0);
  const pausedAt = env.requests.length;
  await env.clock.advance(9000);
  assert.equal(env.requests.length, pausedAt);
  env.doc.hidden = false;
  env.setActive({ active: true, participants: 2, video: true });
  env.win.fire('focus');
  await flush();
  assert.equal(env.requests.length, pausedAt + 1);
  assert.equal(byClass(env.dialog, 'gi-call').length, 1);
  assert.equal(env.clock.nextDelay, 3000);
  // Closing the dialog stops the loop and removes listeners.
  env.groupInfo.close();
  assert.equal(env.clock.pending, 0);
  assert.equal((env.doc.listeners.get('visibilitychange') || []).length, 0);
  assert.equal((env.win.listeners.get('focus') || []).length, 0);
  await env.clock.advance(10000);
  assert.equal(env.requests.length, pausedAt + 1);
});

test('navigating to a subpage stops the active-call poll; returning home restarts it', async () => {
  const env = makeEnv({ active: { active: true, participants: 1, video: false } });
  await openInfo(env);
  const before = env.requests.length;
  clickFirst(env.dialog, node => String(node.className).split(/\s+/).includes('gi-desc'));
  await flush();
  assert.equal(env.clock.pending, 0);
  await env.clock.advance(10000);
  assert.equal(env.requests.length, before);
  // Back from the description page re-renders home and resumes polling.
  clickFirst(env.dialog, node => String(node.className).split(/\s+/).includes('gi-round'));
  await flush();
  assert.ok(env.requests.length > before);
  assert.ok(env.clock.nextDelay <= 3000);
  env.groupInfo.close();
  assert.equal(env.clock.pending, 0);
});

test('old server fallback uses /group-info callParticipants and polls group-info instead', async () => {
  let info = { callParticipants: 2, callVideo: false };
  const env = makeEnv({
    lang: 'en',
    activeError: { status: 404 },
    info: { callParticipants: 2 },
    infoFn: null,
  });
  // Replace client response so polling sees mutable group-info payloads.
  env.setInfo = value => { info = value; };
  env.client.request = async path => {
    env.requests.push({ path, method: 'GET' });
    if (path.endsWith('/group-call/active')) throw { status: 404 };
    return info;
  };
  await openInfo(env);
  assert.equal(env.requests.filter(r => r.path.endsWith('/group-call/active')).length, 1);
  const card = byClass(env.dialog, 'gi-call')[0];
  assert.ok(card);
  assert.match(card.children[1].textContent, /2 in the call · Voice only/);
  assert.equal(byClass(card, 'gi-primary')[0].textContent, 'Join voice');
  const before = env.requests.length;
  info = { callParticipants: 3, callVideo: true };
  await env.clock.advance(3000);
  assert.equal(env.requests.length, before + 1);
  assert.equal(env.requests.at(-1).path, '/chat/conversations/g/group-info');
  const updated = byClass(env.dialog, 'gi-call')[0];
  assert.match(updated.children[1].textContent, /3 in the call · Video/);
  assert.equal(byClass(updated, 'gi-primary')[0].textContent, 'Join video');
  assert.equal(byClass(updated, 'gi-primary')[0].dataset.callJoin, 'video');
  env.groupInfo.close();
  assert.equal(env.clock.pending, 0);
});

test('an old server whose /active returns an empty object falls back to group-info fields', async () => {
  const env = makeEnv({ lang: 'vi', active: {}, info: { callParticipants: 1 } });
  await openInfo(env);
  const card = byClass(env.dialog, 'gi-call')[0];
  assert.ok(card);
  assert.match(card.children[1].textContent, /1 người đang tham gia/);
  assert.equal(byClass(card, 'gi-primary')[0].textContent, 'Tham gia thoại');
  const activeCalls = env.requests.filter(r => r.path.endsWith('/group-call/active')).length;
  assert.equal(activeCalls, 1);
  env.setInfo({ callParticipants: 0 });
  await env.clock.advance(3000);
  assert.equal(env.requests.filter(r => r.path.endsWith('/group-call/active')).length, activeCalls);
  assert.equal(env.requests.at(-1).path, '/chat/conversations/g/group-info');
  assert.equal(byClass(env.dialog, 'gi-call').length, 0);
  env.groupInfo.close();
});

test('busy call conflict blocks joining, returns false, and surfaces the busy status', async () => {
  const env = makeEnv({ active: { active: true, participants: 2, video: true }, callActive: true });
  await openInfo(env);
  byClass(env.dialog, 'gi-primary')[0].click();
  assert.equal(env.calls.started.length, 0);
  assert.deepEqual(env.calls.statuses, ['groupCallBusy']);
  assert.deepEqual(env.calls.onCallBusy, ['g'], 'callers outside the dialog receive busy feedback');
  const status = byClass(env.dialog, 'gi-status')[0];
  assert.equal(status.textContent, 'Hãy kết thúc cuộc gọi hiện tại trước.');
  env.groupInfo.close();
  env.setCallActive(true);
  assert.equal(env.groupInfo.startCall(true, 'g', 'Nhóm cuối tuần'), false,
    'a blocked join reports false so the alert can stay visible');
  assert.equal(env.calls.onCallBusy.length, 2);
});

test('reopening group info while already in this room offers return instead of a second join', async () => {
  const env = makeEnv({ active: { active: true, participants: 2, video: true }, info: {} });
  await openInfo(env);
  byClass(env.dialog, 'gi-primary')[0].click();
  assert.equal(env.calls.started.length, 1);
  // Simulate the call dialog still being open and the user reopening group info.
  env.groupInfo.open();
  await flush();
  const card = byClass(env.dialog, 'gi-call')[0];
  assert.ok(card);
  assert.equal(byClass(card, 'gi-primary')[0].textContent, 'Đang trong cuộc gọi · Quay lại');
  const startsBefore = env.calls.started.length;
  byClass(card, 'gi-primary')[0].click();
  assert.equal(env.calls.started.length, startsBefore);
  assert.equal(env.dialog.open, false);
  // Logout / clear closes the active call and releases room ownership.
  const changesBefore = env.calls.changes;
  env.groupInfo.clear();
  assert.equal(env.calls.closed.length, 1);
  assert.equal(env.groupInfo.isInCall('g'), false);
  assert.equal(env.calls.changes, changesBefore, 'clear suppresses banner refresh during logout');
  assert.equal(env.clock.pending, 0);
});

test('closing the call dialog before leave settles still refreshes the banner once onEnded', async () => {
  const env = makeEnv({ active: { active: true, participants: 2, video: true } });
  await openInfo(env);
  byClass(env.dialog, 'gi-primary')[0].click();
  assert.equal(env.groupInfo.isInCall('g'), true);
  const changesAfterStart = env.calls.changes;
  const options = env.calls.started[0];
  options.onClose();
  assert.equal(env.groupInfo.isInCall('g'), false);
  assert.equal(env.calls.changes, changesAfterStart, 'dialog close alone does not refresh before leave settles');
  options.onEnded();
  assert.equal(env.calls.changes, changesAfterStart + 1, 'onEnded refreshes the banner once');
  options.onEnded();
  assert.equal(env.calls.changes, changesAfterStart + 1);
});

test('a superseded call ending late cannot clear a newer call for the same conversation', async () => {
  const env = makeEnv({ active: { active: true, participants: 2, video: true }, deferEnded: true });
  await openInfo(env);
  byClass(env.dialog, 'gi-primary')[0].click();
  assert.equal(env.calls.started.length, 1);
  assert.equal(env.groupInfo.isInCall('g'), true);
  const changesAfterStart = env.calls.changes;
  // Replace call A with call B for the same conversation before A's leave settles.
  env.groupInfo.startCall(true);
  assert.equal(env.calls.started.length, 2);
  assert.equal(env.groupInfo.isInCall('g'), true);
  assert.equal(env.calls.releaseEnded.length, 1);
  const changesAfterReplace = env.calls.changes;
  assert.ok(changesAfterReplace > changesAfterStart);
  // Call A's deferred onEnded arrives while B owns the room.
  env.calls.releaseEnded[0]();
  assert.equal(env.groupInfo.isInCall('g'), true, 'old onEnded must not clear the newer active call');
  assert.equal(env.calls.changes, changesAfterReplace, 'old onEnded must not refresh the banner while B is active');
  // B ends normally: its onClose releases ownership; its onEnded refreshes once.
  env.groupInfo.clear();
  assert.equal(env.groupInfo.isInCall('g'), false);
  const changesAfterClear = env.calls.changes;
  env.calls.releaseEnded[1]();
  assert.equal(env.calls.changes, changesAfterClear + 1, 'newer call end still notifies once');
  env.calls.releaseEnded[1]();
  assert.equal(env.calls.changes, changesAfterClear + 1);
});

test('realtime payload parser clamps participants and hides ended or empty calls', () => {
  assert.deepEqual(parseRealtimeCall({ active: true, participants: 3, video: true }), { active: true, participants: 3, video: true });
  assert.deepEqual(parseRealtimeCall({ active: true, participants: '2.9', video: 1 }), { active: true, participants: 2, video: true });
  assert.deepEqual(parseRealtimeCall({ active: true, participants: 2, video: true, ended: true }), { active: false, participants: 0, video: false });
  assert.deepEqual(parseRealtimeCall({ active: true, participants: 0, video: true }), { active: false, participants: 0, video: false });
  assert.deepEqual(parseRealtimeCall({ active: false, participants: 4, video: true }), { active: false, participants: 0, video: false });
  assert.deepEqual(parseRealtimeCall(null), { active: false, participants: 0, video: false });
  assert.equal(GROUP_CALL_POLL_MS, 3000);
  assert.equal(GROUP_CALL_RECONCILE_MS, 30000);
});

test('group info reconciles /active every 30s while STOMP is connected and applies GROUP_CALL_UPDATED immediately', async () => {
  const env = makeEnv({ lang: 'vi', realtime: true, active: { active: true, participants: 2, video: true } });
  await openInfo(env);
  assert.equal(env.requests.length, 2, 'initial /group-info + /active');
  assert.equal(env.clock.pending, 1, 'a single reconciliation timer');
  assert.equal(env.clock.nextDelay, GROUP_CALL_RECONCILE_MS);

  const initial = env.requests.length;
  await env.clock.advance(29999);
  assert.equal(env.requests.length, initial, 'the 3s poll is suspended while STOMP is live');
  await env.clock.advance(1);
  assert.equal(env.requests.length, initial + 1);
  assert.equal(env.requests.at(-1).path, '/chat/conversations/g/group-call/active');
  assert.equal(env.clock.nextDelay, GROUP_CALL_RECONCILE_MS);
  assert.equal(env.clock.pending, 1);

  // A GROUP_CALL_UPDATED event updates participants, media and join buttons
  // immediately without any server request or timer churn.
  const beforeEvent = env.requests.length;
  assert.equal(env.groupInfo.applyRealtime('g', { active: true, participants: 4, video: false, ended: false }), true);
  assert.equal(env.requests.length, beforeEvent, 'realtime update does not call the server');
  let card = byClass(env.dialog, 'gi-call')[0];
  assert.ok(card);
  assert.match(card.children[1].textContent, /4 người đang tham gia · Chỉ thoại/);
  assert.equal(byClass(card, 'gi-primary')[0].textContent, 'Tham gia thoại');
  assert.equal(byClass(card, 'gi-primary')[0].dataset.callJoin, 'audio');
  assert.equal(byClass(card, 'gi-secondary')[0].dataset.callJoin, 'video');
  assert.equal(env.clock.nextDelay, GROUP_CALL_RECONCILE_MS);
  assert.equal(env.clock.pending, 1);

  // Events for another conversation are ignored.
  assert.equal(env.groupInfo.applyRealtime('other', { active: false, participants: 0, video: false, ended: true }), false);
  assert.equal(byClass(env.dialog, 'gi-call').length, 1);

  // Video update switches the primary join action to video.
  assert.equal(env.groupInfo.applyRealtime('g', { active: true, participants: 3, video: true }), true);
  card = byClass(env.dialog, 'gi-call')[0];
  assert.match(card.children[1].textContent, /3 người đang tham gia · Có video/);
  assert.equal(byClass(card, 'gi-primary')[0].textContent, 'Tham gia video');
  assert.equal(byClass(card, 'gi-primary')[0].dataset.callJoin, 'video');

  // Ended or empty events hide the call block without waiting for the poll.
  assert.equal(env.groupInfo.applyRealtime('g', { active: true, participants: 2, video: true, ended: true }), true);
  assert.equal(byClass(env.dialog, 'gi-call').length, 0);
  assert.equal(byClass(env.dialog, 'gi-call-slot')[0].hidden, true);
  assert.equal(env.groupInfo.applyRealtime('g', { active: true, participants: 0, video: true }), true);
  assert.equal(byClass(env.dialog, 'gi-call').length, 0);
  assert.equal(env.clock.nextDelay, GROUP_CALL_RECONCILE_MS, 'reconciliation continues after ended events');
  assert.equal(env.requests.length, beforeEvent, 'all realtime updates were server-free');

  // Joining from a realtime-updated card still honors the explicit media choice.
  assert.equal(env.groupInfo.applyRealtime('g', { active: true, participants: 1, video: true }), true);
  card = byClass(env.dialog, 'gi-call')[0];
  byClass(card, 'gi-secondary')[0].click();
  assert.equal(env.calls.started.length, 1);
  assert.equal(env.calls.started[0].video, false);
  assert.equal(env.dialog.open, false);
  assert.equal(env.clock.pending, 0);
  assert.equal(env.groupInfo.applyRealtime('g', { active: true, participants: 1, video: true }), false,
    'closed dialog ignores later realtime events');
});

test('group info keeps the 3s poll fallback when realtime is disconnected or the callback is absent', async () => {
  const offline = makeEnv({ realtime: false, active: { active: true, participants: 2, video: false } });
  await openInfo(offline);
  assert.equal(offline.requests.length, 2);
  assert.equal(offline.clock.nextDelay, GROUP_CALL_POLL_MS);
  await offline.clock.advance(2999);
  assert.equal(offline.requests.length, 2);
  await offline.clock.advance(1);
  assert.equal(offline.requests.length, 3);
  assert.equal(offline.clock.nextDelay, GROUP_CALL_POLL_MS);
  offline.groupInfo.close();
  assert.equal(offline.clock.pending, 0);

  const noCallback = makeEnv({ realtimeCallback: false, active: { active: true, participants: 1, video: false } });
  await openInfo(noCallback);
  assert.equal(noCallback.clock.nextDelay, GROUP_CALL_POLL_MS);
  await noCallback.clock.advance(3000);
  assert.equal(noCallback.requests.length, 3);
  assert.equal(noCallback.clock.nextDelay, GROUP_CALL_POLL_MS);
  noCallback.groupInfo.close();
  assert.equal(noCallback.clock.pending, 0);
});

test('group info adapts polling when realtime connects, disconnects, hides and closes', async () => {
  const env = makeEnv({ realtime: false, active: { active: true, participants: 2, video: false } });
  await openInfo(env);
  assert.equal(env.requests.length, 2);
  assert.equal(env.clock.nextDelay, GROUP_CALL_POLL_MS);

  // Reconnect: refresh once immediately to catch missed events, then reconcile every 30s.
  env.setRealtime(true);
  env.groupInfo.realtimeChanged();
  await flush();
  assert.equal(env.requests.length, 3);
  assert.equal(env.clock.nextDelay, GROUP_CALL_RECONCILE_MS);
  assert.equal(env.clock.pending, 1);
  env.groupInfo.realtimeChanged();
  await flush();
  assert.equal(env.requests.length, 3, 'repeated notifications without a state change are no-ops');
  assert.equal(env.clock.nextDelay, GROUP_CALL_RECONCILE_MS);

  // Disconnect: the pending 30s reconciliation becomes the 3s fallback without an extra request.
  env.setRealtime(false);
  env.groupInfo.realtimeChanged();
  await flush();
  assert.equal(env.requests.length, 3);
  assert.equal(env.clock.nextDelay, GROUP_CALL_POLL_MS);
  await env.clock.advance(3000);
  assert.equal(env.requests.length, 4);
  assert.equal(env.clock.nextDelay, GROUP_CALL_POLL_MS);

  // Reconnect while a 3s poll is scheduled: immediate refresh then 30s cadence.
  env.setRealtime(true);
  env.groupInfo.realtimeChanged();
  await flush();
  assert.equal(env.requests.length, 5);
  assert.equal(env.clock.nextDelay, GROUP_CALL_RECONCILE_MS);

  // Background hidden pauses timers; realtime transitions while hidden neither poll nor schedule.
  env.doc.hidden = true;
  env.doc.fire('visibilitychange');
  assert.equal(env.clock.pending, 0);
  env.setRealtime(false);
  env.groupInfo.realtimeChanged();
  assert.equal(env.clock.pending, 0);
  env.setRealtime(true);
  env.groupInfo.realtimeChanged();
  await flush();
  assert.equal(env.requests.length, 5, 'hidden dialog does not refresh on realtime transitions');
  assert.equal(env.clock.pending, 0);
  await env.clock.advance(60000);
  assert.equal(env.requests.length, 5);

  // Visible again: focus refreshes once and resumes the current cadence.
  env.doc.hidden = false;
  env.win.fire('focus');
  await flush();
  assert.equal(env.requests.length, 6);
  assert.equal(env.clock.nextDelay, GROUP_CALL_RECONCILE_MS);
  assert.equal(env.clock.pending, 1);

  // Close stops timers/listeners and makes realtime hooks inert.
  env.groupInfo.close();
  assert.equal(env.clock.pending, 0);
  assert.equal((env.doc.listeners.get('visibilitychange') || []).length, 0);
  assert.equal((env.win.listeners.get('focus') || []).length, 0);
  const closedAt = env.requests.length;
  assert.equal(env.groupInfo.applyRealtime('g', { active: true, participants: 3, video: true }), false);
  env.setRealtime(false);
  env.groupInfo.realtimeChanged();
  await flush();
  assert.equal(env.requests.length, closedAt);
  assert.equal(env.clock.pending, 0);
});

test('logout clear stops the realtime-aware guard and ignores later events', async () => {
  const env = makeEnv({ realtime: true, active: { active: true, participants: 2, video: true } });
  await openInfo(env);
  assert.equal(env.clock.nextDelay, GROUP_CALL_RECONCILE_MS);
  env.groupInfo.clear();
  assert.equal(env.clock.pending, 0);
  assert.equal((env.doc.listeners.get('visibilitychange') || []).length, 0);
  assert.equal((env.win.listeners.get('focus') || []).length, 0);
  const clearedAt = env.requests.length;
  assert.equal(env.groupInfo.applyRealtime('g', { active: false, participants: 0, video: false, ended: true }), false);
  env.setRealtime(false);
  env.groupInfo.realtimeChanged();
  await flush();
  assert.equal(env.requests.length, clearedAt);
  await env.clock.advance(60000);
  assert.equal(env.requests.length, clearedAt);
  assert.equal(env.clock.pending, 0);
});

test('subpages pause the realtime guard and returning home resumes 30s reconciliation', async () => {
  const env = makeEnv({ realtime: true, active: { active: true, participants: 1, video: false } });
  await openInfo(env);
  assert.equal(env.clock.nextDelay, GROUP_CALL_RECONCILE_MS);
  clickFirst(env.dialog, node => String(node.className).split(/\s+/).includes('gi-desc'));
  await flush();
  assert.equal(env.clock.pending, 0);
  assert.equal(env.groupInfo.applyRealtime('g', { active: true, participants: 4, video: true }), false);
  const before = env.requests.length;
  await env.clock.advance(60000);
  assert.equal(env.requests.length, before);
  // Back from the description page re-renders home and resumes slow reconciliation.
  clickFirst(env.dialog, node => String(node.className).split(/\s+/).includes('gi-round'));
  await flush();
  assert.ok(env.requests.length > before);
  assert.equal(env.clock.nextDelay, GROUP_CALL_RECONCILE_MS);
  assert.equal(env.clock.pending, 1);
  env.groupInfo.close();
  assert.equal(env.clock.pending, 0);
});

test('old server fallback still polls /group-info every 30s while realtime is connected and applies realtime updates', async () => {
  let info = { callParticipants: 2, callVideo: false };
  const env = makeEnv({ lang: 'en', realtime: true, activeError: { status: 404 } });
  env.client.request = async path => {
    env.requests.push({ path, method: 'GET' });
    if (path.endsWith('/group-call/active')) throw { status: 404 };
    return info;
  };
  await openInfo(env);
  assert.equal(env.requests.filter(r => r.path.endsWith('/group-call/active')).length, 1);
  assert.equal(env.clock.nextDelay, GROUP_CALL_RECONCILE_MS);
  assert.match(byClass(env.dialog, 'gi-call')[0].children[1].textContent, /2 in the call · Voice only/);
  await env.clock.advance(29999);
  assert.equal(env.requests.length, 2);
  await env.clock.advance(1);
  assert.equal(env.requests.length, 3);
  assert.equal(env.requests.at(-1).path, '/chat/conversations/g/group-info');
  assert.equal(env.requests.filter(r => r.path.endsWith('/group-call/active')).length, 1, 'does not retry /active');
  assert.equal(env.clock.nextDelay, GROUP_CALL_RECONCILE_MS);

  // Realtime events still update the card immediately between slow fallback polls.
  assert.equal(env.groupInfo.applyRealtime('g', { active: true, participants: 4, video: true }), true);
  assert.match(byClass(env.dialog, 'gi-call')[0].children[1].textContent, /4 in the call · Video/);
  assert.equal(env.clock.nextDelay, GROUP_CALL_RECONCILE_MS);

  // The next /group-info reconciliation reflects the old server's call fields.
  info = { callParticipants: 3, callVideo: false };
  await env.clock.advance(30000);
  assert.equal(env.requests.at(-1).path, '/chat/conversations/g/group-info');
  assert.match(byClass(env.dialog, 'gi-call')[0].children[1].textContent, /3 in the call · Voice only/);
  env.groupInfo.close();
  assert.equal(env.clock.pending, 0);
});

test('a stale /active response cannot overwrite a newer realtime GROUP_CALL_UPDATED state', async () => {
  const env = makeEnv({ realtime: true, active: { active: true, participants: 2, video: true } });
  await openInfo(env);
  let resolvePoll;
  env.setActive(() => new Promise(resolve => { resolvePoll = resolve; }));
  env.win.fire('focus');
  await flush();
  assert.ok(resolvePoll, 'focus refresh is in flight');
  assert.equal(env.groupInfo.applyRealtime('g', { active: true, participants: 5, video: false }), true);
  assert.match(byClass(env.dialog, 'gi-call')[0].children[1].textContent, /5 người đang tham gia · Chỉ thoại/);
  // The older poll resolves after the realtime event with stale 2-person video state.
  resolvePoll({ active: true, participants: 2, video: true });
  await flush();
  const card = byClass(env.dialog, 'gi-call')[0];
  assert.match(card.children[1].textContent, /5 người đang tham gia · Chỉ thoại/);
  assert.equal(card.children[1].textContent.includes('Có video'), false);
  assert.equal(env.clock.nextDelay, GROUP_CALL_RECONCILE_MS);
  assert.equal(env.clock.pending, 1, 'stale response does not create a duplicate timer');
  env.groupInfo.close();
  assert.equal(env.clock.pending, 0);
});

test('lazy group-call module load owns the room slot, cancels cleanly, and releases on failure', async () => {
  // 1) Resolve: the slot is owned immediately, then the real close takes over.
  const env = makeEnv({ lazyStart: true });
  await openInfo(env);
  assert.equal(env.groupInfo.startCall(true), true);
  assert.equal(env.calls.started.length, 1, 'the lazy group-call loader starts on first join');
  assert.equal(env.groupInfo.isInCall('g'), true, 'the room slot is owned while the module loads');
  const changesWhileLoading = env.calls.changes;
  env.resolveStart();
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(env.groupInfo.isInCall('g'), true);
  assert.equal(env.calls.closed.length, 0, 'resolving the loader keeps the room open');
  assert.equal(env.calls.changes > changesWhileLoading, true, 'room ownership is re-announced after load');
  env.groupInfo.clear();
  assert.equal(env.calls.closed.length, 1, 'clear closes the room after the loader resolves');
  assert.equal(env.groupInfo.isInCall('g'), false);

  // 2) Cancel before the chunk resolves: the late room closes immediately.
  const cancelled = makeEnv({ lazyStart: true });
  await openInfo(cancelled);
  assert.equal(cancelled.groupInfo.startCall(true), true);
  assert.equal(cancelled.groupInfo.isInCall('g'), true);
  cancelled.groupInfo.clear();
  assert.equal(cancelled.groupInfo.isInCall('g'), false, 'cancelling while loading releases the slot');
  cancelled.resolveStart();
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(cancelled.calls.closed.length, 1, 'a room created after cancellation is closed immediately');
  assert.equal(cancelled.groupInfo.isInCall('g'), false);

  // 3) Loader rejection: the slot is released so a later join can try again.
  const failed = makeEnv({ lazyStart: true });
  await openInfo(failed);
  assert.equal(failed.groupInfo.startCall(true), true);
  assert.equal(failed.groupInfo.isInCall('g'), true);
  const changesBeforeReject = failed.calls.changes;
  failed.rejectStart(new Error('offline'));
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(failed.groupInfo.isInCall('g'), false, 'a failed load releases the room slot');
  assert.equal(failed.calls.changes > changesBeforeReject, true);
  assert.equal(failed.groupInfo.startCall(true), true);
  assert.equal(failed.calls.started.length, 2, 'after a failed load a new join can start again');
});

test('social-chat wires group info to STOMP state and GROUP_CALL_UPDATED events', () => {
  const source = readFileSync(new URL('../../site/social/social-chat.js', import.meta.url), 'utf8');
  const groupInfoCall = source.slice(source.indexOf('createGroupInfo({'), source.indexOf('groupCallBanner = createGroupCallBanner({'));
  assert.ok(groupInfoCall.includes('isRealtimeConnected: connection.connected'), 'group info receives connection.connected');
  const syncBadge = source.slice(source.indexOf('function updateSyncBadge('), source.indexOf('const repository = createChatRepository'));
  assert.ok(syncBadge.includes('groupInfo?.realtimeChanged?.()'), 'STOMP state changes notify group info');
  assert.ok(syncBadge.indexOf('groupInfo?.realtimeChanged?.()') < syncBadge.indexOf('if (!els.syncStatus) return;'),
    'group info notification runs even when the sync badge element is absent');
  const onCallUpdated = source.slice(source.indexOf('onGroupCallUpdated:'), source.indexOf('const pages = createPageController'));
  assert.ok(onCallUpdated.includes('groupInfo?.applyRealtime?.(convId, payload)'),
    'GROUP_CALL_UPDATED is forwarded to the open group-info dialog');
  assert.ok(groupInfoCall.includes('onCallBusy: showGroupCallBusy'), 'busy joins surface feedback in the active view');
  const alertWiring = source.slice(source.indexOf('groupCallAlert = createGroupCallAlert({'), source.indexOf('const header = createThreadHeader('));
  assert.ok(alertWiring.includes('onJoin: (conversationId, video, groupName) => groupInfo.startCall(video, conversationId, groupName)'),
    'the alert keeps its card when startCall refuses the join');
  const busyHelper = source.slice(source.indexOf('function showGroupCallBusy()'), source.indexOf('const groupInfo = createGroupInfo({'));
  assert.ok(busyHelper.includes("state.activeView === 'chat'") && busyHelper.includes('els.feedStatus')
    && busyHelper.includes('els.inboxStatus') && busyHelper.includes('showStatus(target, tr(\'groupCallBusy\'))'),
    'busy feedback targets the visible Feed/Inbox status when the thread status is hidden');
});
