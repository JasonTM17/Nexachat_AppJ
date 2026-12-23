import test from 'node:test';
import assert from 'node:assert/strict';
import { createGroupCallAlert } from '../../site/social/chat/ui/group-call-alert.js';
import { createChatEvents } from '../../site/social/chat/sync/events.js';
import { translate } from '../../site/social/chat/ui/labels.js';

function makeNode(tag = 'div', className = '', textContent = '') {
  const classes = new Set(String(className).split(/\s+/).filter(Boolean));
  const listeners = new Map();
  const node = {
    tagName: String(tag).toUpperCase(),
    className: String(className),
    textContent: String(textContent),
    dataset: {},
    attributes: {},
    children: [],
    classList: {
      add(name) { classes.add(name); },
      remove(name) { classes.delete(name); },
      contains(name) { return classes.has(name); },
      toggle(name, force) {
        const want = force === undefined ? !classes.has(name) : Boolean(force);
        if (want) classes.add(name);
        else classes.delete(name);
        return want;
      },
    },
    append(...items) { this.children.push(...items); },
    replaceChildren(...items) { this.children = [...items]; },
    setAttribute(name, value) { this.attributes[name] = String(value); },
    getAttribute(name) { return this.attributes[name] ?? null; },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    dispatch(type, event = {}) {
      for (const fn of listeners.get(type) || []) fn(event);
    },
    click() { this.dispatch('click'); },
    contains(target) {
      if (target === node) return true;
      return node.children.some(child => typeof child.contains === 'function' && child.contains(target));
    },
  };
  return node;
}

function makeEnv({ lang = 'en', activeView = 'feed', activeConversationId = null } = {}) {
  const state = {
    lang, enabled: true, account: { id: 'me' }, activeView, activeConversationId,
    conversations: [{ id: 'g1', type: 'GROUP', title: 'Design Team', activeCallParticipants: 0, activeCallVideo: false }],
  };
  const host = makeNode('div');
  const joined = [];
  const timers = new Map();
  let nextTimer = 1;
  let inRoom = false;
  let viewing = false;
  const tr = (key, vars) => translate(state.lang, key, vars);
  const alert = createGroupCallAlert({
    state,
    els: { groupCallAlert: host },
    el: (tag, cls, text) => makeNode(tag, cls, text),
    tr,
    onJoin: (convId, video) => joined.push({ convId, video }),
    isInRoom: () => inRoom,
    isViewingConversation: () => viewing,
    setTimer: (fn) => { const id = nextTimer++; timers.set(id, fn); return id; },
    clearTimer: (id) => { timers.delete(id); },
  });
  return {
    state, host, joined, alert, timers,
    setInRoom: v => { inRoom = v; },
    setViewing: v => { viewing = v; },
    fireTimers() {
      for (const [id, fn] of [...timers]) { timers.delete(id); fn(); }
    },
  };
}

test('shows alert on Feed with Join voice and Join video actions and handles click', () => {
  const env = makeEnv({ lang: 'en', activeView: 'feed' });
  const shown = env.alert.handleUpdate('g1', {
    active: true, participants: 1, video: true, started: true, ended: false,
    starterUserId: 'alice', starterName: 'Alice', groupName: 'Design Team', startedAtMs: 1000,
  });
  assert.equal(shown, true);
  assert.equal(env.alert.isVisible(), true);
  const card = env.host.children[0];
  assert.equal(card.dataset.conversationId, 'g1');
  const copy = card.children[1].children[0].textContent;
  assert.equal(copy, 'Alice started a video call in Design Team');
  const actions = card.children[2].children;
  const voiceBtn = actions[0];
  const videoBtn = actions[1];
  assert.equal(voiceBtn.textContent, 'Join voice');
  assert.equal(videoBtn.textContent, 'Join video');
  assert.equal(videoBtn.classList.contains('is-primary'), true);
  assert.equal(voiceBtn.classList.contains('is-secondary'), true);

  videoBtn.click();
  assert.equal(env.alert.isVisible(), false);
  assert.deepEqual(env.joined, [{ convId: 'g1', video: true }]);
});

test('keeps the alert visible with a busy status when joining is blocked by an active call', () => {
  const host = makeNode('div');
  const el = (tag, cls, text = '') => makeNode(tag, cls, text);
  let joinResult = false;
  const alert = createGroupCallAlert({
    state: { lang: 'en', enabled: true, account: { id: 'me' }, conversations: [] },
    els: { groupCallAlert: host },
    el,
    tr: (key, vars) => translate('en', key, vars),
    onJoin: () => joinResult,
    isInRoom: () => false,
    isViewingConversation: () => false,
  });
  assert.equal(alert.handleUpdate('g1', {
    active: true, participants: 1, video: true, started: true, ended: false,
    starterUserId: 'alice', starterName: 'Alice', groupName: 'Design Team', startedAtMs: 1000,
  }), true);
  const card = host.children[0];
  const videoBtn = card.children[2].children[1];
  const statusEl = card.children[1].children[1];
  assert.equal(statusEl.hidden, true);

  videoBtn.click();
  assert.equal(alert.isVisible(), true, 'blocked join must not dismiss the alert silently');
  assert.equal(statusEl.hidden, false);
  assert.equal(statusEl.textContent, 'End your current call first.');
  assert.equal(statusEl.getAttribute('role'), 'status');

  joinResult = true;
  videoBtn.click();
  assert.equal(alert.isVisible(), false, 'an accepted join still dismisses the alert');
  assert.equal(host.children.length, 0);
});

test('suppresses alert for starter, active room, open target conversation, and duplicates', () => {
  const env = makeEnv();
  const base = {
    active: true, participants: 1, video: false, started: true, ended: false,
    starterUserId: 'alice', starterName: 'Alice', groupName: 'Design Team', startedAtMs: 2000,
  };
  assert.equal(env.alert.handleUpdate('g1', { ...base, starterUserId: 'me' }), false);
  env.setInRoom(true);
  assert.equal(env.alert.handleUpdate('g1', base), false);
  env.setInRoom(false);
  env.setViewing(true);
  assert.equal(env.alert.handleUpdate('g1', base), false);
  env.setViewing(false);
  assert.equal(env.alert.handleUpdate('g1', base), true);
  assert.equal(env.alert.handleUpdate('g1', base), false, 'duplicate start is ignored');
});

test('ended event dismisses visible alert and language switch re-renders copy', () => {
  const env = makeEnv({ lang: 'vi' });
  env.alert.handleUpdate('g1', {
    active: true, participants: 1, video: false, started: true, ended: false,
    starterUserId: 'alice', starterName: 'An', groupName: 'Nhóm A', startedAtMs: 3000,
  });
  const card = env.host.children[0];
  assert.equal(card.children[1].children[0].textContent, 'An bắt đầu cuộc gọi thoại trong Nhóm A');
  env.state.lang = 'en';
  env.alert.render();
  assert.equal(card.children[1].children[0].textContent, 'An started a voice call in Nhóm A');

  env.alert.handleUpdate('g1', { active: false, participants: 0, video: false, started: false, ended: true });
  assert.equal(env.alert.isVisible(), false);
  assert.equal(env.host.children.length, 0);
});

test('events.js updates conversation activeCall fields and notifies callback on GROUP_CALL_UPDATED', () => {
  const state = {
    enabled: true, account: { id: 'me' }, activeConversationId: 'g1',
    conversations: [{ id: 'g1', type: 'GROUP', title: 'Team', activeCallParticipants: 0, activeCallVideo: false }],
  };
  let rendered = 0;
  const received = [];
  const { handleEnvelope } = createChatEvents({
    state, typingByConv: new Map(), readReceiptByConv: new Map(), deliveredReceiptByConv: new Map(),
    liveLocationByConv: new Map(), setTimer: () => 0, clearTimer: () => {},
    presenter: { peerMemberFor: () => null, conversationTitle: () => 'Team', memberFallback: () => 'Member' },
    thread: { updateLastOwnReceiptInPlace: () => {} },
    renderInbox: () => { rendered += 1; },
    renderThreadHeader: () => {}, notifyUnreadCount: () => {}, announceNewMessage: () => {},
    refreshInbox: () => {}, applyIncomingMessage: () => false, applyDeletedMessage: () => {},
    applyReactionUpdate: () => {},
    onGroupCallUpdated: (id, payload) => received.push({ id, payload }),
  });

  handleEnvelope({
    eventType: 'GROUP_CALL_UPDATED', conversationId: 'g1',
    payload: { active: true, participants: 2, video: true, started: true, ended: false },
  });
  assert.equal(state.conversations[0].activeCallParticipants, 2);
  assert.equal(state.conversations[0].activeCallVideo, true);
  assert.equal(rendered, 1);
  assert.equal(received.length, 1);

  handleEnvelope({
    eventType: 'GROUP_CALL_UPDATED', conversationId: 'g1',
    payload: { active: false, participants: 0, video: false, started: false, ended: true },
  });
  assert.equal(state.conversations[0].activeCallParticipants, 0);
  assert.equal(state.conversations[0].activeCallVideo, false);
  assert.equal(rendered, 2);
});
