import test from 'node:test';
import assert from 'node:assert/strict';
import { createNotifications } from '../../site/social/chat/ui/notifications.js';

test('notification click focuses existing window and rejects stale sessions or removed conversations', () => {
  const state = {
    enabled: true, sessionEpoch: 1, account: { id: 'me' }, conversations: [{ id: 'one' }],
    activeView: 'feed', pageForeground: false,
  };
  const actions = [];
  const shown = [];
  class Notification {
    static permission = 'granted';
    constructor() { shown.push(this); }
  }
  const notifications = createNotifications({
    state, win: { Notification, focus: () => actions.push('focus') }, doc: {}, els: {},
    presenter: { conversationTitle: () => 'Chat', humanizeSharedText: text => text },
    setActiveView: (view, options) => actions.push([view, options]),
  });
  const announce = () => notifications.announceNewMessage('one', { senderId: 'peer', content: 'hi' });
  announce();
  shown[0].onclick();
  assert.deepEqual(actions, ['focus', ['chat', { initialConversationId: 'one' }]]);
  state.mobileView = 'thread';
  state.activeConversationId = 'one';
  announce();
  shown[1].onclick();
  assert.deepEqual(actions.slice(2), ['focus', ['chat', {}]], 'feed resumes the cached thread');
  announce();
  state.sessionEpoch++;
  shown[2].onclick();
  announce();
  state.conversations = [];
  shown[3].onclick();
  assert.equal(actions.length, 4);
});
