export const CHAT_COLORS = ['plum', 'indigo', 'blue', 'teal', 'green', 'amber', 'rose', 'slate'];

export function canEditAvatar(conv, userId) {
  return Boolean(userId && conv?.type === 'GROUP' && Array.isArray(conv.members)
    && conv.members.some(m => m?.userId === userId && m.role === 'ADMIN'));
}

// Keep only display settings and the last sequence seen. A newer message
// brings a removed conversation back, independently on each device.
export function conversationPreferences(storage, accountId) {
  function key(kind, id) {
    const user = accountId();
    return user && id ? `nexachat.chat.${kind}.v1.${user}.${id}` : null;
  }
  function read(kind, id) {
    const k = key(kind, id);
    try { return k && storage?.getItem(k); } catch { return null; }
  }
  function write(kind, id, value) {
    const k = key(kind, id);
    if (!k || !storage) return false;
    try {
      if (value === '') storage.removeItem(k);
      else storage.setItem(k, String(value));
      return true;
    } catch { return false; }
  }
  const restore = id => write('removed', id, '');
  function hidden(conv) {
    const seq = read('removed', conv.id);
    if (seq == null || !/^\d+$/.test(seq)) return false;
    if ((conv.lastMessage?.seq ?? 0) <= Number(seq)) return true;
    restore(conv.id);
    return false;
  }
  function color(id) {
    const value = read('color', id);
    return CHAT_COLORS.includes(value) ? value : '';
  }
  return {
    hidden, restore, color,
    remove: conv => write('removed', conv.id, conv.lastMessage?.seq ?? 0),
    setColor: (id, value) => (value === '' || CHAT_COLORS.includes(value)) && write('color', id, value),
  };
}
