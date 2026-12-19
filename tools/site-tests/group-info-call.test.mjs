import test from 'node:test';
import assert from 'node:assert/strict';
import { createGroupInfo } from '../../site/social/chat/people/group-info.js';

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
} = {}) {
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
  const calls = { started: [], closed: [], releaseEnded: [], changes: 0, busy: [], statuses: [] };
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
    startGroupCall,
    renderInbox() {}, renderThreadHeader() {}, refreshInbox: async () => {}, notifyUnreadCount() {},
    wallpaper: { open() {} }, media: {}, pins: { previews: () => [], setThreadActionStatus: key => calls.statuses.push(key) },
    makeId: () => 'id-1',
    onLeave() {},
    onCallChange: () => { calls.changes += 1; },
  });
  return {
    clock, dialog, identity, doc, win, state, client, requests, calls, groupInfo,
    setActive: value => { activeResponse = value; },
    setInfo: value => { infoResponse = { mediaCount: 2, starredCount: 1, scheduledCount: 0, savePhotos: 'DEFAULT', ...value }; },
    setCallActive: value => { callActive = value; },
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

test('busy call conflict blocks joining and surfaces the busy status', async () => {
  const env = makeEnv({ active: { active: true, participants: 2, video: true }, callActive: true });
  await openInfo(env);
  byClass(env.dialog, 'gi-primary')[0].click();
  assert.equal(env.calls.started.length, 0);
  assert.deepEqual(env.calls.statuses, ['groupCallBusy']);
  const status = byClass(env.dialog, 'gi-status')[0];
  assert.equal(status.textContent, 'Hãy kết thúc cuộc gọi hiện tại trước.');
  env.groupInfo.close();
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
