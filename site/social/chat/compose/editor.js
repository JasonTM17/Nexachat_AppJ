import { assessSafety } from '../domain/safety.js';
import { isStructuredWireToken } from '../../social-location.js';
import { isEncryptedConversation } from '../domain/messages.js';
import { formatBytes } from '../domain/attachments.js';

const TYPING_THROTTLE_MS = 2000;

export function createEditor({
  els, doc, win, tr, showStatus, clearStatus, maxAttachmentBytes, submitting,
  getActiveId, isEnabled, getAccount, getConversations, onTyping, handleSubmitComposer, startLocationShare,
}) {
  let lastTypingSentAt = 0;

  let contextMode = null; // null | { kind: 'reply' | 'edit', message }
  let pendingFile = null;
  let pendingFileRejection = null;
  let composerStatusKey = null;
  const drafts = new Map();
  function applyComposerAvailability() {
    const conv = getConversations().find((c) => c.id === getActiveId());
    const sending = submitting.has(getActiveId());
    const locked = !isEnabled() || !conv || isEncryptedConversation(conv) || sending;
    if (els.messageInput) els.messageInput.disabled = locked;
    if (els.fileInput) els.fileInput.disabled = locked;
    if (els.sendBtn) {
      els.sendBtn.disabled = locked || Boolean(pendingFileRejection && contextMode?.kind !== 'edit');
      const label = els.sendBtn.querySelector('.sr-only') || els.sendBtn;
      label.textContent = sending ? tr('sending') : tr('send');
      els.sendBtn.setAttribute('aria-busy', String(sending));
    }
    if (els.attachMenuBtn) els.attachMenuBtn.disabled = locked;
  }

  function startReply(msg) {
    if (submitting.has(getActiveId())) return;
    if (contextMode?.kind === 'edit' && els.messageInput) {
      els.messageInput.value = contextMode.previousDraft || '';
      resizeComposer();
    }
    contextMode = { kind: 'reply', message: msg };
    renderContextBar();
    els.messageInput?.focus?.();
  }

  function startEdit(msg) {
    if (submitting.has(getActiveId()) || !msg || isStructuredWireToken(msg.content)) return;
    const prevDraft = contextMode?.kind === 'edit'
      ? (contextMode.previousDraft ?? '')
      : (els.messageInput?.value || '');
    contextMode = { kind: 'edit', message: msg, previousDraft: prevDraft };
    renderContextBar();
    if (els.messageInput) {
      els.messageInput.value = msg.content || '';
      resizeComposer();
      els.messageInput.focus?.();
    }
  }

  function clearContextBar() {
    const previous = contextMode;
    contextMode = null;
    if (previous?.kind === 'edit' && els.messageInput) {
      els.messageInput.value = previous.previousDraft || '';
      resizeComposer();
    }
    renderContextBar();
    if (previous) {
      els.messageInput?.focus?.();
    }
  }

  function renderContextBar() {
    applyComposerAvailability();
    if (els.contextBar) els.contextBar.hidden = !contextMode;
    if (!els.contextLabel) return;
    if (!contextMode) {
      els.contextLabel.textContent = '';
    } else if (contextMode.kind === 'edit') {
      els.contextLabel.textContent = tr('editingMessage');
    } else {
      els.contextLabel.textContent = tr('replyingTo', { name: contextMode.message.senderDisplayName || 'NexaChat' });
    }
  }

  function clearPendingAttachment() {
    pendingFile = null;
    pendingFileRejection = null;
    if (els.fileInput) els.fileInput.value = '';
    renderAttachmentPreview();
  }

  function renderAttachmentPreview() {
    if (els.attachmentPreview) els.attachmentPreview.hidden = !pendingFile;
    if (els.attachmentName) {
      els.attachmentName.textContent = pendingFile ? `${pendingFile.name} (${formatBytes(pendingFile.size)})` : '';
    }
    if (els.attachmentStatus) {
      const feedback = pendingFileRejection ? tr(pendingFileRejection) : '';
      if (els.attachmentStatus.textContent !== feedback) els.attachmentStatus.textContent = feedback;
    }
    applyComposerAvailability();
  }

  function setComposerStatus(key = null) {
    composerStatusKey = key;
    if (key) showStatus(els.composerStatus, tr(key));
    else clearStatus(els.composerStatus);
  }

  function setThreadStatus(convId, key) {
    if (convId === getActiveId()) setComposerStatus(key);
    else setDraft(convId, { ...getDraft(convId), status: key });
  }

  function setComposeActionsDisabled(disabled) {
    els.messagesList?.querySelectorAll('[data-compose-action]').forEach((button) => { button.disabled = disabled; });
  }

  function getDraft(convId) {
    if (convId !== getActiveId()) return drafts.get(convId) || {};
    return {
      text: els.messageInput?.value || '', context: contextMode, file: pendingFile,
      fileRejection: pendingFileRejection, status: composerStatusKey,
    };
  }

  function setDraft(convId, draft = {}) {
    if (convId !== getActiveId()) {
      if (draft.text || draft.context || draft.file || draft.status) drafts.set(convId, draft);
      else drafts.delete(convId);
      return;
    }
    if (els.messageInput) els.messageInput.value = draft.text || '';
    resizeComposer();
    contextMode = draft.context || null;
    pendingFile = draft.file || null;
    pendingFileRejection = pendingFile ? draft.fileRejection || null : null;
    if (els.fileInput) els.fileInput.value = '';
    renderContextBar();
    renderAttachmentPreview();
    setComposerStatus(draft.status);
  }

  function toggleAttachMenu(force, { restoreFocus = false } = {}) {
    if (!els.attachMenu) return;
    const next = typeof force === 'boolean' ? force : els.attachMenu.hidden;
    els.attachMenu.hidden = !next;
    els.attachMenuBtn?.setAttribute('aria-expanded', next ? 'true' : 'false');
    if (next) {
      els.attachMenuFile?.focus?.();
    } else if (restoreFocus) {
      els.attachMenuBtn?.focus?.();
    }
  }

  function updateSafety() {
    if (!els.safetyHint) return;
    const warning = assessSafety(els.messageInput?.value, tr('safetyLocale'));
    const advice = warning?.advice || '';
    if (els.safetyHint.textContent !== advice) els.safetyHint.textContent = advice;
    els.safetyHint.hidden = !warning;
  }

  function resizeComposer() {
    updateSafety();
    const input = els.messageInput;
    if (!input?.style || typeof input.scrollHeight !== 'number') return;
    if (!input.value) {
      if (input.style.height !== '') input.style.height = '';
      return;
    }
    const prevHeight = input.style.height;
    input.style.height = 'auto';
    const nextHeight = `${Math.min(120, Math.max(44, input.scrollHeight))}px`;
    if (prevHeight !== nextHeight) {
      input.style.height = nextHeight;
    } else {
      input.style.height = prevHeight;
    }
  }

  function handleComposerInput() {
    resizeComposer();
    if (!isEnabled() || !getAccount() || !getActiveId()) return;
    const conv = getConversations().find((c) => c.id === getActiveId());
    if (!conv || isEncryptedConversation(conv)) return;
    const now = Date.now();
    if (now - lastTypingSentAt >= TYPING_THROTTLE_MS) {
      lastTypingSentAt = now;
      onTyping(getActiveId());
    }
  }

  els.contextCancel?.addEventListener('click', clearContextBar);
  els.fileInput?.addEventListener('change', () => {
    const file = els.fileInput.files?.[0] || null;
    setComposerStatus();
    if (!file) {
      clearPendingAttachment();
      return;
    }
    if (Number(file.size || 0) > maxAttachmentBytes) {
      clearPendingAttachment();
      setComposerStatus('fileTooLarge');
      return;
    }
    pendingFile = file;
    pendingFileRejection = null;
    renderAttachmentPreview();
  });
  els.attachmentRemove?.addEventListener('click', () => {
    const wasFocused = doc.activeElement === els.attachmentRemove;
    clearPendingAttachment();
    if (wasFocused) els.messageInput?.focus?.();
  });
  // The keyboard and a growing draft shrink the message pane. Follow only a pinned thread.
  if (els.messagesScroll && win?.ResizeObserver) {
    const pane = els.messagesScroll;
    let previousHeight = 0;
    new win.ResizeObserver(() => {
      const height = pane.clientHeight;
      if (height > 0 && height < previousHeight
          && pane.scrollHeight - pane.scrollTop - previousHeight <= 2) {
        pane.scrollTop = pane.scrollHeight;
      }
      previousHeight = height;
    }).observe(pane);
  }

  els.messageInput?.addEventListener('input', handleComposerInput);
  els.messageInput?.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
      e.preventDefault?.();
      void handleSubmitComposer(e);
    }
  });
  els.composerForm?.addEventListener('submit', (e) => void handleSubmitComposer(e));

  els.attachMenuBtn?.addEventListener('click', () => toggleAttachMenu());
  els.attachMenuFile?.addEventListener('click', () => { toggleAttachMenu(false); els.fileInput?.click(); });
  els.attachMenuLocation?.addEventListener('click', () => { toggleAttachMenu(false); startLocationShare(); });
  els.attachMenu?.addEventListener('keydown', (e) => {
    if (e.key === 'Escape') {
      e.preventDefault?.();
      toggleAttachMenu(false, { restoreFocus: true });
      return;
    }
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault?.();
      const target = doc.activeElement === els.attachMenuFile ? els.attachMenuLocation : els.attachMenuFile;
      target?.focus?.();
    }
  });
  doc?.addEventListener?.('click', (e) => {
    if (els.attachMenu && !els.attachMenu.hidden && !e.target?.closest?.('#chat-attach-menu, #chat-attach-menu-btn')) {
      toggleAttachMenu(false);
    }
  });
  doc?.addEventListener?.('keydown', (e) => {
    if (e.key === 'Escape' && els.attachMenu && !els.attachMenu.hidden) {
      toggleAttachMenu(false, { restoreFocus: true });
    }
  });

  function translate() {
    updateSafety();
    renderContextBar();
    renderAttachmentPreview();
    setComposerStatus(composerStatusKey);
  }

  function restoreDraft(id) {
    setDraft(id, drafts.get(id));
    drafts.delete(id);
  }

  function clear() {
    drafts.clear();
    setDraft(null);
    lastTypingSentAt = 0;
  }

  return {
    startReply, startEdit, clearContextBar, toggleAttachMenu, applyComposerAvailability,
    setComposerStatus, setThreadStatus, setComposeActionsDisabled, getDraft, setDraft, restoreDraft,
    context: () => contextMode, status: () => composerStatusKey, translate, clear,
  };
}
