import { SocialApiError } from '../../social-client.js';
import { isEncryptedConversation, normalizeReactions } from '../domain/messages.js';
import { prepareChatImage } from './images.js';
import { messageTypeForMime } from '../domain/attachments.js';

export function createMessageActions({
  client, makeId, getAccount, isEnabled, getEpoch, getConversations, getActiveId,
  messagesByConv, submitting, tr, handleChatError, applyIncomingMessage, applyDeletedMessage,
  applyComposerAvailability, renderMessages, updateReactionRow, setComposerStatus, setThreadStatus,
  setComposeActionsDisabled, getDraft, setDraft,
  promptNotificationPermission = () => {},
}) {
  async function toggleReaction(msg, emoji, currentlyByMe) {
    const convId = getActiveId();
    if (!convId || !msg?.id) return;
    const epoch = getEpoch();
    setComposerStatus();
    try {
      await client.setMessageReaction(msg.id, emoji, !currentlyByMe);
      if (epoch !== getEpoch()) return;
      const list = messagesByConv.get(convId) || [];
      messagesByConv.set(convId, list.map((m) => {
        if (m.id !== msg.id) return m;
        const current = normalizeReactions(m.reactions, getAccount()?.id);
        const existingReaction = current.find((r) => r.emoji === emoji);
        if (Boolean(existingReaction?.byMe) === !currentlyByMe) return m;
        let next;
        if (currentlyByMe) {
          next = current
            .map((r) => (r.emoji === emoji ? { ...r, count: r.count - 1, byMe: false } : r))
            .filter((r) => r.count > 0);
        } else {
          const found = current.find((r) => r.emoji === emoji);
          if (found) {
            next = current.map((r) => (r.emoji === emoji ? { ...r, count: r.count + 1, byMe: true } : r));
          } else {
            next = [...current, { emoji, count: 1, byMe: true }];
          }
        }
        return { ...m, reactions: next };
      }));
      if (convId === getActiveId() && !updateReactionRow?.(convId, msg.id)) {
        renderMessages({ preserveScroll: true });
      }
    } catch (error) {
      if (epoch === getEpoch() && !handleChatError(error)) {
        setThreadStatus(convId, 'reactFailed');
      }
    }
  }

  async function recallMessage(msg) {
    const convId = getActiveId();
    if (!convId || !msg?.id) return;
    const epoch = getEpoch();
    setComposerStatus();
    try {
      await client.deleteMessage(convId, msg.id);
      if (epoch === getEpoch()) {
        applyDeletedMessage(convId, { messageId: msg.id, seq: msg.seq });
      }
    } catch (error) {
      if (epoch === getEpoch() && !handleChatError(error)) {
        setThreadStatus(convId, error instanceof SocialApiError
          && error.payload?.error?.code === 'RECALL_WINDOW_EXPIRED' ? 'recallExpired' : 'recallFailed');
      }
    }
  }

  // One idempotency key per pending send: a retry of the same content reuses
  // the key so the server deduplicates an ambiguous failure (e.g. a lost 201),
  // while editing the draft or confirming success starts a fresh message id.
  const pendingSends = new Map();

  async function handleSubmitComposer(event, sticker = null) {
    event?.preventDefault?.();
    const convId = getActiveId();
    if (!isEnabled() || !getAccount() || !convId || submitting.has(convId)) return;
    const conv = getConversations().find((c) => c.id === convId);
    if (!conv || isEncryptedConversation(conv)) return;

    const epoch = getEpoch();
    const draft = getDraft(convId);
    const editing = draft.context?.kind === 'edit';
    if (sticker && editing) return;
    if (!sticker && draft.fileRejection && !editing) return;
    const text = sticker || draft.text.trim();
    if (!text && (editing || !draft.file)) {
      setComposerStatus('emptyDraftError');
      return;
    }
    promptNotificationPermission();

    submitting.add(convId);
    applyComposerAvailability();
    setComposeActionsDisabled(true);
    setComposerStatus();
    let optimisticId;
    let uploadingAttachment = false;
    let clientMessageId = null;
    let replyToId = null;
    try {
      if (editing) {
        const updated = await client.editMessage(convId, draft.context.message.id, text);
        if (epoch !== getEpoch()) return;
        if (updated) applyIncomingMessage(convId, updated, false);
        const current = getDraft(convId);
        if (current.context === draft.context && current.text === draft.text) {
          setDraft(convId, {
            text: current.context?.previousDraft || '',
            file: current.file,
            fileRejection: current.fileRejection,
          });
        }
        return;
      }

      const file = sticker ? null : draft.file;
      replyToId = draft.context?.kind === 'reply' ? draft.context.message.id : null;
      const pending = pendingSends.get(convId);
      const reusable = pending && pending.epoch === epoch && pending.text === text
        && pending.replyToId === replyToId && pending.file === file;
      clientMessageId = reusable ? pending.clientMessageId : makeId();
      pendingSends.set(convId, { clientMessageId, epoch, text, replyToId, file });
      optimisticId = `optimistic-${clientMessageId}`;
      let type = file ? messageTypeForMime(file.type) : 'TEXT';
      const optimisticMsg = {
        id: optimisticId,
        conversationId: convId,
        senderId: getAccount().id,
        senderDisplayName: getAccount().displayName || tr('youFallback'),
        type,
        content: text,
        clientMessageId,
        replyToId,
        attachments: [],
        uploadingAttachment: file
          ? { name: file.name || '', mimeType: file.type || '', sizeBytes: Number(file.size) || 0 }
          : null,
        reactions: [],
        createdAt: new Date().toISOString(),
        optimistic: true,
      };
      messagesByConv.set(convId, [...(messagesByConv.get(convId) || []), optimisticMsg]);
      renderMessages();
      if (!sticker) setDraft(convId);
      const attachmentIds = [];
      if (file) {
        uploadingAttachment = true;
        const prepared = file.type?.startsWith('image/') && typeof createImageBitmap === 'function'
          ? await prepareChatImage(file) : { file };
        if (epoch !== getEpoch()) return;
        const uploaded = (prepared.width && prepared.height)
          ? await client.uploadChatAttachment(prepared.file, { width: prepared.width, height: prepared.height })
          : await client.uploadChatAttachment(prepared.file);
        uploadingAttachment = false;
        if (epoch !== getEpoch()) return;
        if (uploaded?.id) attachmentIds.push(uploaded.id);
        type = messageTypeForMime(uploaded?.mimeType || prepared.file.type || file.type);
      }
      const sent = await client.sendMessage(convId, {
        type,
        content: text || file?.name || '',
        clientMessageId,
        replyToId: replyToId || undefined,
        attachmentIds: attachmentIds.length ? attachmentIds : undefined,
      });
      if (pendingSends.get(convId)?.clientMessageId === clientMessageId) pendingSends.delete(convId);
      if (epoch !== getEpoch()) return;
      if (sent) applyIncomingMessage(convId, sent, false);
      if (sticker && replyToId && getDraft(convId).context === draft.context) {
        setDraft(convId, { ...getDraft(convId), context: null });
      }
    } catch (error) {
      if (epoch !== getEpoch() || handleChatError(error)) return;
      const list = messagesByConv.get(convId) || [];
      if (optimisticId) {
        messagesByConv.set(convId, list.filter((m) => m.id !== optimisticId));
        if (getActiveId() === convId) renderMessages({ preserveScroll: true });
      }
      // Realtime may already have confirmed the message whose HTTP response
      // was lost; never restore a contradicting failed draft in that case.
      const confirmed = Boolean(clientMessageId)
        && list.some((m) => !m.optimistic && m.clientMessageId === clientMessageId);
      if (confirmed) {
        if (pendingSends.get(convId)?.clientMessageId === clientMessageId) pendingSends.delete(convId);
        if (sticker && replyToId && getDraft(convId).context === draft.context) {
          setDraft(convId, { ...getDraft(convId), context: null });
        }
        return;
      }
      const current = getDraft(convId);
      const restore = editing || current.text || current.context || current.file ? current : draft;
      let fileRejection = null;
      if (uploadingAttachment && error instanceof SocialApiError && restore.file === draft.file) {
        if (error.status === 413) fileRejection = 'uploadTooLarge';
        if (error.payload?.error?.code === 'MIME_NOT_ALLOWED') fileRejection = 'uploadTypeNotSupported';
      }
      const failureStatus = editing ? 'editFailed' : 'sendFailed';
      setDraft(convId, {
        ...restore,
        fileRejection: fileRejection || restore.fileRejection,
        status: fileRejection ? null : failureStatus,
      });
    } finally {
      if (epoch === getEpoch()) {
        submitting.delete(convId);
        if (getActiveId() === convId) {
          applyComposerAvailability();
          setComposeActionsDisabled(false);
        }
      }
    }
  }

  return { toggleReaction, recallMessage, handleSubmitComposer };
}
