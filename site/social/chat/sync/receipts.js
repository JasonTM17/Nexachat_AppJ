export function createReceipts({
  state, repository, handleChatError, connection, notifyUnreadCount, renderInbox,
}) {
  async function acknowledgeRead(convId, seq) {
    if (!convId || !Number.isFinite(seq) || seq <= 0) return;
    const epoch = state.sessionEpoch;
    connection.sendRead(convId, seq);
    try {
      await repository.markRead(convId, seq);
      if (epoch !== state.sessionEpoch) return;
      const conv = state.conversations.find((c) => c.id === convId);
      if (conv && conv.unreadCount > 0 && (conv.lastMessage?.seq ?? 0) <= seq) {
        conv.unreadCount = 0;
        conv.lastReadSeq = Math.max(Number(conv.lastReadSeq || 0), seq);
        notifyUnreadCount();
        renderInbox();
      }
    } catch (error) {
      if (epoch === state.sessionEpoch) {
        handleChatError(error);
      }
    }
  }

  return { acknowledgeRead };
}
