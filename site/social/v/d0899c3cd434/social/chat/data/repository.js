import { PAGE_LIMIT } from '../sync/history.js';
import { sortConversations } from '../domain/messages.js';

// The server may briefly omit a just-created conversation from the inbox.
export function reconcileInbox(rows, pending) {
  if (!Array.isArray(rows)) throw new TypeError('Invalid inbox response');
  const byId = new Map();
  for (const row of rows) {
    if (row?.id) byId.set(row.id, row);
  }
  for (const [id, row] of pending) {
    if (byId.has(id)) pending.delete(id);
    else byId.set(id, row);
  }
  return sortConversations([...byId.values()]);
}

// Keep transport DTO handling out of the navigation and view controllers.
export function createChatRepository(client) {
  return {
    list: (options) => client.listConversations(options),
    page: (id, beforeSeq) => client.listMessages(id, { beforeSeq, limit: PAGE_LIMIT }),
    openDirect: (id) => client.openDirectConversation(id),
    markRead: (id, seq) => client.markConversationRead(id, seq),
  };
}
