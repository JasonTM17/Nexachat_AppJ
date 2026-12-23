import { isEncryptedConversation, isEncryptedMessage } from '../domain/messages.js';

// Browsers need an explicit directory grant. It lives only for this sign-in,
// and only real-time inserts are eligible (never history, sync or replay).
const extension = new Map([
  ['image/jpeg', 'jpg'], ['image/png', 'png'], ['image/webp', 'webp'], ['image/gif', 'gif'],
]);
export function createGroupPhotos({ state, client, win, onError }) {
  const grants = new Map();
  function clear() { grants.clear(); }

  async function choose(id, mode, patch) {
    const epoch = state.sessionEpoch;
    const handle = mode === 'ALWAYS' && win?.showDirectoryPicker
      ? await win.showDirectoryPicker({ mode: 'readwrite' }) : null;
    if (epoch !== state.sessionEpoch || id !== state.activeConversationId) return;
    const result = await patch();
    if (state.sessionEpoch !== epoch || !result) return;
    if (handle && result.savePhotos === 'ALWAYS') grants.set(id, { handle, since: Date.now() });
    else grants.delete(id);
    return result;
  }

  async function incoming(id, msg) {
    const grant = grants.get(id);
    const conv = state.conversations.find((c) => c.id === id);
    if (!grant || !state.account || !state.enabled || msg?.conversationId !== id || conv?.type !== 'GROUP' || conv.disappearingSeconds > 0
        || isEncryptedConversation(conv) || msg.type !== 'IMAGE' || !msg.senderId
        || msg.senderId === state.account.id || msg.deletedAt || msg.encrypted || msg.viewOnce
        || msg.expiresAt || msg.disappearingSeconds > 0 || isEncryptedMessage(msg)
        || !(Date.parse(msg.createdAt) >= grant.since)) return;
    const images = (msg.attachments || []).filter((a) => a?.id && !a.viewOnce && !a.encrypted
      && !a.expiresAt && extension.has(a.mimeType) && a.sizeBytes <= 25 * 1024 * 1024);
    if (!images.length) return;
    const active = () => grants.get(id) === grant && state.enabled
      && state.conversations.some((c) => c.id === id && c.type === 'GROUP' && !c.disappearingSeconds && !isEncryptedConversation(c));
    try {
      // A switch on another device must take effect before writing the next file.
      const prefs = await client.request('/chat/conversations/' + encodeURIComponent(id) + '/group-info');
      if (!active()) return;
      if (prefs.savePhotos !== 'ALWAYS') { grants.delete(id); return; }
      for (const image of images) {
        if (!active()) return;
        const blob = await client.fetchChatAttachmentBlob(image.id);
        if (!active() || !extension.has(blob.type) || blob.size > 25 * 1024 * 1024) continue;
        const file = await grant.handle.getFileHandle(
          'NexaChat-' + win.crypto.randomUUID() + '.' + extension.get(blob.type), { create: true });
        if (!active()) return;
        const stream = await file.createWritable();
        try {
          if (active()) await stream.write(blob);
          if (active()) await stream.close();
          else await stream.abort();
        } catch (error) {
          await stream.abort().catch(() => {});
          throw error;
        }
      }
    } catch (error) {
      if (!active()) return;
      grants.delete(id);
      onError(error, id);
    }
  }
  return { choose, incoming, clear, has: id => grants.has(id) };
}
