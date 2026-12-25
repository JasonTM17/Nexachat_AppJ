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

test('mobile inbox after backing out of a thread still receives floating notifications', () => {
  const state = {
    enabled: true, sessionEpoch: 2, account: { id: 'me' }, conversations: [{ id: 'one' }],
    activeView: 'chat', activeConversationId: 'one', mobileView: 'inbox', pageForeground: true,
  };
  const shown = [];
  class Notification {
    static permission = 'granted';
    constructor(title, options) { shown.push({ title, options }); }
  }
  const notifications = createNotifications({
    state,
    win: { Notification, focus: () => {} },
    doc: { hidden: false },
    els: {},
    presenter: { conversationTitle: () => 'Chat', humanizeSharedText: text => text },
    setActiveView: () => {},
    isThreadVisible: () => false,
  });
  notifications.announceNewMessage('one', { senderId: 'peer', content: 'inbox alert' });
  assert.equal(shown.length, 1);
  assert.equal(shown[0].options.body, 'inbox alert');

  state.mobileView = 'thread';
  const visible = createNotifications({
    state,
    win: { Notification, focus: () => {} },
    doc: { hidden: false },
    els: {},
    presenter: { conversationTitle: () => 'Chat', humanizeSharedText: text => text },
    setActiveView: () => {},
    isThreadVisible: () => true,
  });
  visible.announceNewMessage('one', { senderId: 'peer', content: 'open thread' });
  assert.equal(shown.length, 1, 'the visible open thread stays silent');
});

test('notifications re-alert repeat messages and report/request browser permission', async () => {
  const state = {
    enabled: true, sessionEpoch: 3, account: { id: 'me' }, conversations: [{ id: 'one' }],
    activeView: 'feed', pageForeground: false,
  };
  const shown = [];
  class Notification {
    static permission = 'default';
    static async requestPermission() {
      Notification.permission = 'granted';
      return 'granted';
    }
    constructor(title, options) { shown.push({ title, options }); }
  }
  const notifications = createNotifications({
    state, win: { Notification, focus: () => {} }, doc: {}, els: {},
    presenter: { conversationTitle: () => 'Chat', humanizeSharedText: text => text },
    setActiveView: () => {},
  });
  assert.equal(notifications.notificationPermission(), 'default');
  assert.equal(await notifications.requestNotificationPermission(), 'granted');
  assert.equal(notifications.notificationPermission(), 'granted');
  notifications.announceNewMessage('one', { senderId: 'peer', content: 'again' });
  assert.equal(shown.length, 1);
  assert.equal(shown[0].options.tag, 'nexachat-one');
  assert.equal(shown[0].options.renotify, true, 'repeat messages in one chat must re-alert');
});

test('first send asks for browser notification permission at most once per browser', async () => {
  const state = {
    enabled: true, sessionEpoch: 1, account: { id: 'me' }, conversations: [{ id: 'one' }],
    activeView: 'chat', pageForeground: true,
  };
  let asks = 0;
  const store = new Map();
  class Notification {
    static permission = 'default';
    static requestPermission() {
      asks += 1;
      return Promise.resolve('default');
    }
  }
  const notifications = createNotifications({
    state,
    win: {
      Notification,
      localStorage: {
        getItem: key => store.get(key) ?? null,
        setItem: (key, value) => store.set(key, value),
      },
    },
    doc: {}, els: {},
    presenter: { conversationTitle: () => 'Chat', humanizeSharedText: text => text },
    setActiveView: () => {},
  });
  notifications.promptNotificationPermissionOnce();
  notifications.promptNotificationPermissionOnce();
  assert.equal(asks, 1);
  assert.equal(store.get('nexachat-notify-prompted'), '1');

  // A fresh page load with the stored flag does not prompt again.
  const second = createNotifications({
    state,
    win: { Notification, localStorage: { getItem: key => store.get(key) ?? null, setItem: () => {} } },
    doc: {}, els: {},
    presenter: { conversationTitle: () => 'Chat', humanizeSharedText: text => text },
    setActiveView: () => {},
  });
  second.promptNotificationPermissionOnce();
  assert.equal(asks, 1);
});

test('notifications fall back to the service worker when the constructor is unavailable', async () => {
  const state = {
    enabled: true, sessionEpoch: 4, account: { id: 'me' }, conversations: [{ id: 'one' }],
    activeView: 'feed', pageForeground: false,
  };
  const shown = [];
  class Notification {
    static permission = 'granted';
    constructor() { throw new TypeError('Illegal constructor'); }
  }
  const notifications = createNotifications({
    state,
    win: {
      Notification,
      navigator: {
        serviceWorker: {
          ready: Promise.resolve({
            showNotification: (title, options) => { shown.push({ title, options }); },
          }),
        },
      },
    },
    doc: {}, els: {},
    presenter: { conversationTitle: () => 'Chat', humanizeSharedText: text => text },
    setActiveView: () => {},
  });
  notifications.announceNewMessage('one', { senderId: 'peer', content: 'hai' });
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(shown.length, 1);
  assert.equal(shown[0].options.renotify, true);
  assert.deepEqual(shown[0].options.data, { convId: 'one', epoch: 4 });
});
