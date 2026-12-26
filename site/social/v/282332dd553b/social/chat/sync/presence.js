const PRESENCE_DEBOUNCE_MS = 500;
const PRESENCE_HEARTBEAT_MS = 60000;

export function createPresence({ client, setTimer, clearTimer, getEpoch, isActive }) {
  let timer = null;
  let activePresenceConvId = null;
  function clearPresenceTimers() {
    if (timer !== null) {
      clearTimer(timer);
      timer = null;
    }
  }

  function clearActivePresence({ keepalive = false } = {}) {
    clearPresenceTimers();
    const prev = activePresenceConvId;
    activePresenceConvId = null;
    if (prev && typeof client?.clearActiveConversationPresence === 'function') {
      void Promise.resolve(client.clearActiveConversationPresence({ keepalive })).catch(() => {});
    }
  }

  function report(convId, epoch, delay) {
    timer = setTimer(() => {
      timer = null;
      if (epoch !== getEpoch() || !isActive(convId)) return;
      activePresenceConvId = convId;
      void Promise.resolve(client.setActiveConversationPresence(convId)).catch(() => {});
      report(convId, epoch, PRESENCE_HEARTBEAT_MS);
    }, delay);
  }

  function reportActivePresence(convId) {
    if (typeof client?.setActiveConversationPresence !== 'function') return;
    if (!isActive(convId)) return clearActivePresence();
    clearPresenceTimers();
    report(convId, getEpoch(), PRESENCE_DEBOUNCE_MS);
  }

  return { reportActivePresence, clearActivePresence };
}
