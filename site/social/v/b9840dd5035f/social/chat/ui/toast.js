// One owner for the shared chat/call toast so direct-call status and group-call
// notices cannot clear each other's timer.
const activeTimers = new WeakMap();

export function showChatToast(toast, text, { durationMs = 3500, setTimer, clearTimer } = {}) {
  if (!toast) return;
  const previous = activeTimers.get(toast);
  if (previous) previous.clearTimer(previous.id);
  toast.textContent = text || '';
  toast.hidden = !text;
  if (!text) {
    activeTimers.delete(toast);
    return;
  }
  const id = setTimer(() => {
    const current = activeTimers.get(toast);
    if (current && current.id === id) activeTimers.delete(toast);
    toast.textContent = '';
    toast.hidden = true;
  }, durationMs);
  activeTimers.set(toast, { id, clearTimer });
}

export function hideChatToast(toast, clearTimer) {
  if (!toast) return;
  const previous = activeTimers.get(toast);
  if (previous) previous.clearTimer(previous.id);
  activeTimers.delete(toast);
  toast.textContent = '';
  toast.hidden = true;
}
