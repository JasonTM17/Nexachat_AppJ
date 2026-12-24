import test from 'node:test';
import assert from 'node:assert/strict';
import { showChatToast, hideChatToast } from '../../site/social/chat/ui/toast.js';

function setup() {
  const toast = { textContent: '', hidden: true };
  const active = new Map();
  let next = 1;
  const setTimer = (fn, ms) => {
    const id = next++;
    active.set(id, { fn, ms });
    return id;
  };
  const clearTimer = (id) => { active.delete(id); };
  const fire = (id) => {
    const entry = active.get(id);
    active.delete(id);
    entry?.fn();
  };
  return { toast, active, setTimer, clearTimer, fire };
}

test('chat toast keeps one timer across call status and group-call notices', () => {
  const { toast, active, setTimer, clearTimer, fire } = setup();
  showChatToast(toast, 'first', { durationMs: 4000, setTimer, clearTimer });
  const firstTimer = [...active.keys()][0];
  showChatToast(toast, 'second', { durationMs: 3500, setTimer, clearTimer });
  assert.equal(active.has(firstTimer), false, 'older toast timer must be cleared');
  assert.equal(toast.textContent, 'second');
  const secondTimer = [...active.keys()][0];
  fire(firstTimer);
  assert.equal(toast.textContent, 'second', 'stale timer must not hide the newer notice');
  fire(secondTimer);
  assert.equal(toast.hidden, true);
  assert.equal(toast.textContent, '');
});

test('hiding a chat toast cancels its pending timer', () => {
  const { toast, active, setTimer, clearTimer } = setup();
  showChatToast(toast, 'notice', { setTimer, clearTimer });
  const timer = [...active.keys()][0];
  hideChatToast(toast, clearTimer);
  assert.equal(active.has(timer), false);
  assert.equal(toast.hidden, true);
  assert.equal(toast.textContent, '');
});
