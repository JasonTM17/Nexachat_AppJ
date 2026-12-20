import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createGroupCallBanner } from '../../site/social/chat/ui/group-call-banner.js';
import {
  GROUP_CALL_POLL_MS, GROUP_CALL_RECONCILE_MS, parseActiveInfo, parseGroupInfo, sameGroupCall,
} from '../../site/social/chat/ui/group-call-active.js';
import { translate } from '../../site/social/chat/ui/labels.js';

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
  const classes = new Set();
  const listeners = new Map();
  const node = {
    tagName: tag.toUpperCase(), hidden: false, textContent: '', attributes: {},
    classList: {
      toggle(name, force) {
        const want = force === undefined ? !classes.has(name) : Boolean(force);
        if (want) classes.add(name);
        else classes.delete(name);
        return want;
      },
      contains(name) { return classes.has(name); },
    },
    setAttribute(name, value) { this.attributes[name] = String(value); },
    getAttribute(name) { return this.attributes[name] ?? null; },
    addEventListener(type, fn) { if (!listeners.has(type)) listeners.set(type, []); listeners.get(type).push(fn); },
    dispatch(type, event = {}) { for (const fn of listeners.get(type) || []) fn(event); },
    click() { this.dispatch('click'); },
  };
  return node;
}

function makeEnv({
  lang = 'vi', active = { active: true, participants: 3, video: true }, handler,
  realtime = false, realtimeCallback = true,
} = {}) {
  const clock = createClock();
  let realtimeConnected = Boolean(realtime);
  const state = {
    lang, enabled: true, account: { id: 'me' }, activeView: 'chat', activeConversationId: 'g',
    sessionEpoch: 1, pageForeground: true,
    conversations: [
      { id: 'g', type: 'GROUP', title: 'Team', members: [{ userId: 'me' }] },
      { id: 'dm', type: 'DIRECT', members: [] },
    ],
  };
  const doc = {
    hidden: false, listeners: new Map(),
    addEventListener(type, fn) { if (!this.listeners.has(type)) this.listeners.set(type, []); this.listeners.get(type).push(fn); },
    removeEventListener() {},
    fire(type) { for (const fn of this.listeners.get(type) || []) fn({ type }); },
  };
  const win = {
    listeners: new Map(),
    addEventListener(type, fn) { if (!this.listeners.has(type)) this.listeners.set(type, []); this.listeners.get(type).push(fn); },
    removeEventListener() {},
    fire(type) { for (const fn of this.listeners.get(type) || []) fn({ type }); },
  };
  const els = {
    groupCallBanner: makeNode('div'),
    groupCallBannerText: makeNode('span'),
    groupCallJoinAudio: makeNode('button'),
    groupCallJoinVideo: makeNode('button'),
  };
  const textWrites = [];
  let liveTextValue = '';
  Object.defineProperty(els.groupCallBannerText, 'textContent', {
    get() { return liveTextValue; },
    set(value) { liveTextValue = String(value); textWrites.push(liveTextValue); },
  });
  const requests = [];
  const joined = [];
  let inRoom = false;
  let threadVisible = true;
  const client = {
    async request(path) {
      requests.push(path);
      if (handler) {
        const result = await handler(path, requests);
        if (result !== undefined) return result;
      }
      if (path.endsWith('/group-call/active')) return active;
      if (path.endsWith('/group-info')) return { callParticipants: 0 };
      throw new Error('unexpected path ' + path);
    },
  };
  const banner = createGroupCallBanner({
    state, doc, win, els, client, tr: (key, vars) => translate(state.lang, key, vars),
    onJoin: (convId, video) => joined.push([convId, video]),
    isInRoom: convId => inRoom && convId === state.activeConversationId,
    isThreadVisible: () => threadVisible,
    onError: () => false,
    ...(realtimeCallback ? { isRealtimeConnected: () => realtimeConnected } : {}),
    setTimer: (fn, ms) => clock.setTimeout(fn, ms),
    clearTimer: id => clock.clearTimeout(id),
  });
  return {
    clock, state, doc, win, els, requests, joined, banner, textWrites,
    setInRoom(value) { inRoom = value; },
    setThreadVisible(value) { threadVisible = value; },
    setRealtime(value) { realtimeConnected = Boolean(value); },
  };
}

test('active call helper parsers tolerate old servers and inconsistent payloads', () => {
  assert.equal(parseActiveInfo({}), null);
  assert.equal(parseActiveInfo(null), null);
  assert.equal(parseActiveInfo({ active: false, participants: 2, video: true }).active, false);
  assert.deepEqual(parseActiveInfo({ active: true, participants: '2', video: 1 }), { active: true, participants: 2, video: true });
  assert.deepEqual(parseActiveInfo({ active: true, participants: 0 }), { active: false, participants: 0, video: false });
  assert.deepEqual(parseGroupInfo({ callParticipants: 3 }), { active: true, participants: 3, video: false });
  assert.deepEqual(parseGroupInfo({ callParticipants: 2, callVideo: true }), { active: true, participants: 2, video: true });
  assert.deepEqual(parseGroupInfo({ callParticipants: 0, callActive: false }), { active: false, participants: 0, video: false });
  assert.deepEqual(parseGroupInfo(null), { active: false, participants: 0, video: false });
  assert.equal(sameGroupCall({ active: true, participants: 2, video: true }, { active: true, participants: 2, video: true }), true);
  assert.equal(sameGroupCall({ active: true, participants: 2, video: true }, { active: true, participants: 2, video: false }), false);
});

test('banner polls /active, renders Vietnamese labels, and buttons pass explicit video flags', async () => {
  const env = makeEnv({ lang: 'vi' });
  assert.equal(env.els.groupCallBanner.hidden, true);
  env.banner.sync();
  await flush();
  assert.deepEqual(env.requests, ['/chat/conversations/g/group-call/active']);
  assert.equal(env.els.groupCallBanner.hidden, false);
  assert.equal(env.els.groupCallBannerText.textContent, 'Cuộc gọi nhóm đang diễn ra · 3 người');
  assert.equal(env.els.groupCallJoinAudio.textContent, 'Tham gia thoại');
  assert.equal(env.els.groupCallJoinVideo.textContent, 'Tham gia video');
  // Active media chooses the primary action; both choices stay explicit.
  assert.equal(env.els.groupCallJoinVideo.classList.contains('is-primary'), true);
  assert.equal(env.els.groupCallJoinAudio.classList.contains('is-primary'), false);
  assert.equal(env.els.groupCallJoinVideo.attributes['aria-label'], 'Tham gia video');
  env.els.groupCallJoinAudio.click();
  env.els.groupCallJoinVideo.click();
  assert.deepEqual(env.joined, [['g', false], ['g', true]]);
  // Polling cadence is 3s; sync while scheduled does not refetch.
  env.banner.sync();
  assert.equal(env.requests.length, 1);
  assert.equal(env.clock.nextDelay, 3000);
  await env.clock.advance(2999);
  assert.equal(env.requests.length, 1);
  await env.clock.advance(1);
  assert.equal(env.requests.length, 2);
  env.banner.clear();
  assert.equal(env.els.groupCallBanner.hidden, true);
  assert.equal(env.clock.pending, 0);
});

test('banner live-region text is only written when the announced state changes', async () => {
  let response = { active: true, participants: 3, video: true };
  const env = makeEnv({ lang: 'vi', handler: path => (path.endsWith('/active') ? response : undefined) });
  env.banner.sync();
  await flush();
  assert.equal(env.textWrites.length, 1);
  assert.equal(env.els.groupCallBannerText.textContent, 'Cuộc gọi nhóm đang diễn ra · 3 người');
  // Repeated polls with the same count/media keep running and visible without touching the live region.
  await env.clock.advance(3000);
  await env.clock.advance(3000);
  assert.equal(env.requests.length, 3);
  assert.equal(env.els.groupCallBanner.hidden, false);
  assert.equal(env.textWrites.length, 1, 'unchanged polls must not rewrite aria-live text');
  // Media-only change refreshes button dominance while the announced sentence stays untouched.
  response = { active: true, participants: 3, video: false };
  await env.clock.advance(3000);
  assert.equal(env.requests.length, 4);
  assert.equal(env.textWrites.length, 1);
  assert.equal(env.els.groupCallJoinAudio.classList.contains('is-primary'), true);
  assert.equal(env.els.groupCallJoinVideo.classList.contains('is-secondary'), true);
  // Count change rewrites the live region once.
  response = { active: true, participants: 4, video: false };
  await env.clock.advance(3000);
  assert.equal(env.textWrites.length, 2);
  assert.equal(env.els.groupCallBannerText.textContent, 'Cuộc gọi nhóm đang diễn ra · 4 người');
  // Language switch re-renders the text once even though the count is unchanged.
  env.state.lang = 'en';
  env.banner.sync();
  assert.equal(env.textWrites.length, 3);
  assert.equal(env.els.groupCallBannerText.textContent, 'Group call in progress · 4 in call');
  await env.clock.advance(3000);
  assert.equal(env.textWrites.length, 3);
  // Hiding and reappearing with the same text restores visibility and announces once.
  response = { active: false, participants: 0, video: false };
  await env.clock.advance(3000);
  assert.equal(env.els.groupCallBanner.hidden, true);
  response = { active: true, participants: 4, video: false };
  await env.clock.advance(3000);
  assert.equal(env.els.groupCallBanner.hidden, false);
  assert.equal(env.textWrites.length, 4, 'a new active call announces once with the same count');
  // A focus refresh and further unchanged polls remain silent.
  env.banner.sync();
  await env.clock.advance(3000);
  assert.equal(env.textWrites.length, 4);
  assert.equal(env.els.groupCallBannerText.textContent, 'Group call in progress · 4 in call');
  env.banner.clear();
});

test('hiding the banner through !canPoll paths resets the live region so returning announces once', async () => {
  const response = { active: true, participants: 2, video: false };
  const env = makeEnv({ lang: 'vi', handler: path => (path.endsWith('/active') ? response : undefined) });
  env.banner.sync();
  await flush();
  assert.equal(env.els.groupCallBanner.hidden, false);
  assert.equal(env.textWrites.length, 1);

  // 1) Narrow inbox view: sync() takes the !canPoll() hide path.
  env.setThreadVisible(false);
  env.banner.sync();
  assert.equal(env.els.groupCallBanner.hidden, true);
  assert.equal(env.clock.pending, 0);
  env.setThreadVisible(true);
  env.banner.sync();
  await flush();
  assert.equal(env.els.groupCallBanner.hidden, false);
  assert.equal(env.textWrites.length, 2, 'returning from a hidden thread re-announces once');
  assert.equal(env.els.groupCallBannerText.textContent, 'Cuộc gọi nhóm đang diễn ra · 2 người');
  await env.clock.advance(3000);
  await env.clock.advance(3000);
  assert.equal(env.textWrites.length, 2, 'unchanged polls stay silent');

  // 2) Hidden tab: visibilitychange -> sync() takes the !canPoll() hide path.
  env.doc.hidden = true;
  env.doc.fire('visibilitychange');
  assert.equal(env.els.groupCallBanner.hidden, true);
  env.doc.hidden = false;
  env.doc.fire('visibilitychange');
  await flush();
  assert.equal(env.els.groupCallBanner.hidden, false);
  assert.equal(env.textWrites.length, 3, 'returning from a hidden tab re-announces once');

  // 3) Background app: window focus -> refresh() takes the !canPoll() hide path.
  env.state.pageForeground = false;
  env.win.fire('focus');
  assert.equal(env.els.groupCallBanner.hidden, true);
  env.state.pageForeground = true;
  env.win.fire('focus');
  await flush();
  assert.equal(env.els.groupCallBanner.hidden, false);
  assert.equal(env.textWrites.length, 4, 'returning from a background refresh re-announces once');

  // 4) Switching chats: sync() hides (no group) and returning re-announces.
  env.state.activeConversationId = 'dm';
  env.banner.sync();
  assert.equal(env.els.groupCallBanner.hidden, true);
  env.state.activeConversationId = 'g';
  env.banner.sync();
  await flush();
  assert.equal(env.els.groupCallBanner.hidden, false);
  assert.equal(env.textWrites.length, 5, 'returning from another chat re-announces once');
  await env.clock.advance(3000);
  assert.equal(env.textWrites.length, 5);
  env.banner.clear();
  assert.equal(env.els.groupCallBanner.hidden, true);
});

test('banner switches primary action for audio calls and updates count, then hides when the call ends', async () => {
  let response = { active: true, participants: 2, video: false };
  const env = makeEnv({ handler: path => (path.endsWith('/active') ? response : undefined) });
  env.banner.sync();
  await flush();
  assert.equal(env.els.groupCallBannerText.textContent, 'Cuộc gọi nhóm đang diễn ra · 2 người');
  assert.equal(env.els.groupCallJoinAudio.classList.contains('is-primary'), true);
  assert.equal(env.els.groupCallJoinVideo.classList.contains('is-secondary'), true);
  response = { active: true, participants: 4, video: true };
  await env.clock.advance(3000);
  assert.equal(env.els.groupCallBannerText.textContent, 'Cuộc gọi nhóm đang diễn ra · 4 người');
  assert.equal(env.els.groupCallJoinVideo.classList.contains('is-primary'), true);
  response = { active: false, participants: 0, video: false };
  await env.clock.advance(3000);
  assert.equal(env.els.groupCallBanner.hidden, true);
  assert.equal(env.clock.nextDelay, 3000, 'keeps polling while the group chat stays open');
  await env.clock.advance(3000);
  assert.equal(env.requests.length, 4);
});

test('banner uses English labels and re-renders on language change without refetching', async () => {
  const env = makeEnv({ lang: 'en' });
  env.banner.sync();
  await flush();
  assert.equal(env.els.groupCallBannerText.textContent, 'Group call in progress · 3 in call');
  assert.equal(env.els.groupCallJoinAudio.textContent, 'Join voice');
  assert.equal(env.els.groupCallJoinVideo.textContent, 'Join video');
  env.banner.sync();
  assert.equal(env.requests.length, 1);
});

test('banner pauses while hidden, blurred, off-chat, in inbox thread view, or switched to a direct chat', async () => {
  let calls = { active: true, participants: 2, video: false };
  const env = makeEnv({ handler: path => (path.endsWith('/active') ? calls : undefined) });
  env.banner.sync();
  await flush();
  assert.equal(env.requests.length, 1);
  assert.equal(env.els.groupCallBanner.hidden, false);

  // Tab hidden: stop timer, hide banner, no polling while hidden.
  env.doc.hidden = true;
  env.doc.fire('visibilitychange');
  assert.equal(env.clock.pending, 0);
  assert.equal(env.els.groupCallBanner.hidden, true);
  await env.clock.advance(10000);
  assert.equal(env.requests.length, 1);
  // Visible again: immediate refresh.
  env.doc.hidden = false;
  env.doc.fire('visibilitychange');
  await flush();
  assert.equal(env.requests.length, 2);
  assert.equal(env.els.groupCallBanner.hidden, false);

  // App foreground false: window focus must not poll until foreground returns.
  env.state.pageForeground = false;
  env.win.fire('focus');
  await flush();
  assert.equal(env.requests.length, 2);
  env.state.pageForeground = true;
  env.win.fire('focus');
  await flush();
  assert.equal(env.requests.length, 3);

  // Narrow inbox view (thread not visible).
  env.setThreadVisible(false);
  env.banner.sync();
  assert.equal(env.els.groupCallBanner.hidden, true);
  assert.equal(env.clock.pending, 0);
  await env.clock.advance(10000);
  assert.equal(env.requests.length, 3);
  env.setThreadVisible(true);
  env.banner.sync();
  await flush();
  assert.equal(env.requests.length, 4);

  // Switching to a direct conversation clears the banner and stops polling.
  env.state.activeConversationId = 'dm';
  env.banner.sync();
  assert.equal(env.els.groupCallBanner.hidden, true);
  assert.equal(env.clock.pending, 0);
  await env.clock.advance(10000);
  assert.equal(env.requests.length, 4);

  // Switching to the feed stops polling too.
  env.state.activeConversationId = 'g';
  env.state.activeView = 'feed';
  env.banner.sync();
  assert.equal(env.clock.pending, 0);
  await env.clock.advance(10000);
  assert.equal(env.requests.length, 4);

  // Back on the group chat: polls again immediately.
  env.state.activeView = 'chat';
  env.banner.sync();
  await flush();
  assert.equal(env.requests.length, 5);
  assert.equal(env.els.groupCallBanner.hidden, false);
});

test('banner falls back to /group-info when /active is missing or returns an old shape', async () => {
  let activeError = { status: 404 };
  let info = { callParticipants: 2, callVideo: true };
  const env = makeEnv({
    handler: path => {
      if (path.endsWith('/active')) {
        if (activeError) throw activeError;
        return { active: false };
      }
      return info;
    },
  });
  env.banner.sync();
  await flush();
  assert.deepEqual(env.requests, [
    '/chat/conversations/g/group-call/active',
    '/chat/conversations/g/group-info',
  ]);
  assert.equal(env.els.groupCallBanner.hidden, false);
  assert.equal(env.els.groupCallBannerText.textContent, 'Cuộc gọi nhóm đang diễn ra · 2 người');
  assert.equal(env.els.groupCallJoinVideo.classList.contains('is-primary'), true);
  info = { callParticipants: 0 };
  await env.clock.advance(3000);
  assert.equal(env.requests.at(-1), '/chat/conversations/g/group-info');
  assert.equal(env.els.groupCallBanner.hidden, true);

  // Active endpoint returns the old empty object shape -> same fallback without spamming /active.
  const legacy = makeEnv({
    handler: path => {
      if (path.endsWith('/active')) return {};
      if (path.endsWith('/group-info')) return { callParticipants: 1 };
      return undefined;
    },
  });
  legacy.banner.sync();
  await flush();
  assert.deepEqual(legacy.requests, [
    '/chat/conversations/g/group-call/active',
    '/chat/conversations/g/group-info',
  ]);
  assert.equal(legacy.els.groupCallBanner.hidden, false);
  assert.equal(legacy.els.groupCallJoinAudio.classList.contains('is-primary'), true);
  await legacy.clock.advance(3000);
  assert.equal(legacy.requests.at(-1), '/chat/conversations/g/group-info');
});

test('banner suppresses itself while the local user is in the room and returns after the call ends', async () => {
  let active = { active: true, participants: 2, video: true };
  const env = makeEnv({ handler: path => (path.endsWith('/active') ? active : undefined) });
  env.setInRoom(true);
  env.banner.sync();
  await flush();
  assert.equal(env.requests.length, 0);
  assert.equal(env.els.groupCallBanner.hidden, true);
  assert.equal(env.clock.pending, 0);

  // Leaving the call calls refresh() (via groupInfo onCallChange).
  env.setInRoom(false);
  active = { active: true, participants: 1, video: false };
  env.banner.refresh();
  await flush();
  assert.equal(env.requests.length, 1);
  assert.equal(env.els.groupCallBanner.hidden, false);
  assert.equal(env.els.groupCallBannerText.textContent, 'Cuộc gọi nhóm đang diễn ra · 1 người');

  env.setInRoom(true);
  env.banner.refresh();
  await flush();
  assert.equal(env.els.groupCallBanner.hidden, true);
  assert.equal(env.clock.pending, 0);
});

test('banner keeps last state on transient poll errors and still clears on logout', async () => {
  let fail = false;
  const env = makeEnv({
    handler: path => {
      if (path.endsWith('/active')) {
        if (fail) throw { status: 503 };
        return { active: true, participants: 2, video: false };
      }
      return undefined;
    },
  });
  env.banner.sync();
  await flush();
  assert.equal(env.els.groupCallBanner.hidden, false);
  fail = true;
  await env.clock.advance(3000);
  assert.equal(env.els.groupCallBanner.hidden, false, 'transient failure keeps the known state');
  assert.equal(env.clock.nextDelay, 3000);
  env.banner.clear();
  assert.equal(env.els.groupCallBanner.hidden, true);
  assert.equal(env.clock.pending, 0);
  await env.clock.advance(9000);
  assert.equal(env.requests.length, 2);
});

test('applyRealtime updates banner immediately and hides on ended without polling', async () => {
  const env = makeEnv({ active: { active: false, participants: 0, video: false } });
  env.banner.applyRealtime('g', { active: true, participants: 2, video: true, ended: false });
  assert.equal(env.els.groupCallBanner.hidden, false);
  assert.equal(env.els.groupCallBannerText.textContent, 'Cuộc gọi nhóm đang diễn ra · 2 người');
  assert.equal(env.els.groupCallJoinVideo.classList.contains('is-primary'), true);

  env.banner.applyRealtime('other', { active: false, participants: 0, video: false, ended: true });
  assert.equal(env.els.groupCallBanner.hidden, false, 'other conversation does not affect banner');

  env.banner.applyRealtime('g', { active: false, participants: 0, video: false, ended: true });
  assert.equal(env.els.groupCallBanner.hidden, true);
});

test('reconcile interval is 30s while the fallback poll stays 3s', () => {
  assert.equal(GROUP_CALL_POLL_MS, 3000);
  assert.equal(GROUP_CALL_RECONCILE_MS, 30000);
});

test('banner reconciles every 30s while realtime is connected and still applies events immediately', async () => {
  const env = makeEnv({ realtime: true });
  env.banner.sync();
  await flush();
  assert.equal(env.requests.length, 1);
  assert.equal(env.els.groupCallBanner.hidden, false);
  assert.equal(env.clock.nextDelay, GROUP_CALL_RECONCILE_MS);
  await env.clock.advance(29999);
  assert.equal(env.requests.length, 1, 'the 3s poll is suspended while STOMP is live');
  await env.clock.advance(1);
  assert.equal(env.requests.length, 2, 'a missed event is reconciled within 30s');
  assert.equal(env.clock.nextDelay, 30000);

  // GROUP_CALL_UPDATED payloads update the banner immediately without waiting for the timer.
  env.banner.applyRealtime('g', { active: true, participants: 2, video: false, ended: false });
  assert.equal(env.els.groupCallBanner.hidden, false);
  assert.equal(env.els.groupCallBannerText.textContent, 'Cuộc gọi nhóm đang diễn ra · 2 người');
  assert.equal(env.els.groupCallJoinAudio.classList.contains('is-primary'), true);
  assert.equal(env.requests.length, 2, 'applyRealtime does not call the server');
  env.banner.applyRealtime('g', { active: false, participants: 0, video: false, ended: true });
  assert.equal(env.els.groupCallBanner.hidden, true);
  assert.equal(env.clock.nextDelay, 30000, 'the reconciliation timer keeps running after an ended event');

  // Focus still refreshes immediately while connected, then reconciles slowly.
  env.win.fire('focus');
  await flush();
  assert.equal(env.requests.length, 3);
  assert.equal(env.clock.nextDelay, 30000);
  env.banner.clear();
  assert.equal(env.clock.pending, 0);
});

test('banner keeps the 3s fallback poll when realtime is disconnected or the callback is absent', async () => {
  const offline = makeEnv({ realtime: false });
  offline.banner.sync();
  await flush();
  assert.equal(offline.clock.nextDelay, GROUP_CALL_POLL_MS);
  await offline.clock.advance(2999);
  assert.equal(offline.requests.length, 1);
  await offline.clock.advance(1);
  assert.equal(offline.requests.length, 2);
  assert.equal(offline.clock.nextDelay, 3000);
  offline.banner.clear();

  const noCallback = makeEnv({ realtimeCallback: false });
  noCallback.banner.sync();
  await flush();
  assert.equal(noCallback.clock.nextDelay, 3000);
  await noCallback.clock.advance(3000);
  assert.equal(noCallback.requests.length, 2);
  assert.equal(noCallback.clock.nextDelay, 3000);
  noCallback.banner.clear();
});

test('banner adapts when realtime disconnects or reconnects', async () => {
  const env = makeEnv({ realtime: false, active: { active: true, participants: 2, video: false } });
  env.banner.sync();
  await flush();
  assert.equal(env.requests.length, 1);
  assert.equal(env.clock.nextDelay, 3000);

  // Reconnect: refresh immediately once, then reconcile every 30s.
  env.setRealtime(true);
  env.banner.realtimeChanged();
  await flush();
  assert.equal(env.requests.length, 2);
  assert.equal(env.clock.nextDelay, 30000);

  // Disconnect: the pending 30s reconciliation is replaced by the 3s fallback.
  env.setRealtime(false);
  env.banner.realtimeChanged();
  await flush();
  assert.equal(env.requests.length, 2, 'disconnect waits for the next poll instead of calling immediately');
  assert.equal(env.clock.nextDelay, 3000);
  await env.clock.advance(2999);
  assert.equal(env.requests.length, 2);
  await env.clock.advance(1);
  assert.equal(env.requests.length, 3);

  // Reconnect while a 3s poll is scheduled: immediate refresh then 30s cadence.
  env.setRealtime(true);
  env.banner.realtimeChanged();
  await flush();
  assert.equal(env.requests.length, 4);
  assert.equal(env.clock.nextDelay, 30000);

  // A repeated notification without a state change does not add requests.
  env.banner.realtimeChanged();
  await flush();
  assert.equal(env.requests.length, 4);
  assert.equal(env.clock.nextDelay, 30000);

  // Transition while the thread is hidden updates state without polling; showing it uses 30s.
  env.setRealtime(false);
  env.banner.realtimeChanged();
  assert.equal(env.clock.nextDelay, 3000);
  env.setThreadVisible(false);
  env.banner.sync();
  assert.equal(env.clock.pending, 0);
  env.setRealtime(true);
  env.banner.realtimeChanged();
  await flush();
  assert.equal(env.requests.length, 4, 'hidden thread does not refresh on reconnect');
  env.setThreadVisible(true);
  env.banner.sync();
  await flush();
  assert.equal(env.requests.length, 5);
  assert.equal(env.clock.nextDelay, 30000);
  env.banner.clear();
  assert.equal(env.clock.pending, 0);
});

test('social-chat wires the banner to STOMP connection state and reconnect transitions', () => {
  const source = readFileSync(new URL('../../site/social/social-chat.js', import.meta.url), 'utf8');
  const bannerCall = source.slice(source.indexOf('createGroupCallBanner({'), source.indexOf('createGroupCallAlert({'));
  assert.ok(bannerCall.includes('isRealtimeConnected: connection.connected'), 'banner receives connection.connected');
  const syncBadge = source.slice(source.indexOf('function updateSyncBadge('), source.indexOf('const repository = createChatRepository'));
  assert.ok(syncBadge.includes('groupCallBanner?.realtimeChanged?.()'), 'STOMP state changes notify the banner');
  assert.ok(syncBadge.indexOf('groupCallBanner?.realtimeChanged?.()') < syncBadge.indexOf('if (!els.syncStatus) return;'),
    'banner notification runs even when the sync badge element is absent');
});
