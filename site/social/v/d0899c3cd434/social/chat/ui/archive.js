export function createArchive({
  state, client, tr, els, notifyUnreadCount, renderInbox, renderThreadHeader,
  refreshInbox, handleChatError, setThreadActionStatus,
}) {
  const archivingConversations = new Set();

  function applyArchiveButtonState(conv, busy = false) {
    const btn = els.archiveBtn;
    if (!btn) return;
    const visible = Boolean(state.enabled && state.account && conv);
    btn.hidden = !visible;
    if (!visible) return;
    const archived = Boolean(conv.archived);
    const label = tr(archived ? 'unarchiveAction' : 'archiveAction');
    btn.dataset.archived = String(archived);
    btn.setAttribute('aria-label', label);
    btn.title = label;
    const sr = btn.querySelector?.('.chat-setting-label') || btn.querySelector?.('.sr-only');
    if (sr) sr.textContent = label;
    btn.disabled = Boolean(busy);
  }

  async function toggleArchiveConversation(convId) {
    const conv = state.conversations.find((c) => c.id === convId);
    if (!state.enabled || !state.account || !conv || archivingConversations.has(convId)) return;
    if (typeof client?.setConversationArchived !== 'function') {
      setThreadActionStatus(conv.archived ? 'unarchiveFailed' : 'archiveFailed');
      return;
    }
    const nextArchived = !conv.archived;
    const epoch = state.sessionEpoch;
    archivingConversations.add(convId);
    applyArchiveButtonState(conv, true);
    setThreadActionStatus(null);
    try {
      await client.setConversationArchived(convId, nextArchived);
      if (epoch !== state.sessionEpoch) return;
      state.conversations = state.conversations.map((item) => (
        item.id === convId ? { ...item, archived: nextArchived } : item
      ));
      notifyUnreadCount();
      renderInbox();
      if (convId === state.activeConversationId) {
        renderThreadHeader();
        setThreadActionStatus(nextArchived ? 'archivedNotice' : 'unarchivedNotice');
      }
      if (state.archivedConversationsLoaded) void refreshInbox();
    } catch (error) {
      if (epoch === state.sessionEpoch && !handleChatError(error) && convId === state.activeConversationId) {
        setThreadActionStatus(nextArchived ? 'archiveFailed' : 'unarchiveFailed');
      }
    } finally {
      if (epoch === state.sessionEpoch) archivingConversations.delete(convId);
      if (epoch === state.sessionEpoch && convId === state.activeConversationId) {
        const current = state.conversations.find((c) => c.id === convId) || null;
        applyArchiveButtonState(current, false);
        renderThreadHeader();
      }
    }
  }

  function sync() {
    const conv = state.conversations.find((c) => c.id === state.activeConversationId);
    applyArchiveButtonState(conv, archivingConversations.has(conv?.id));
  }

  return { sync, toggleArchiveConversation, clear() { archivingConversations.clear(); sync(); } };
}
