import { assessSafety } from '../domain/safety.js';
import { isStructuredWireToken } from '../domain/shared-content.js';
import { isEncryptedConversation } from '../domain/messages.js';
import { createStickerPicker } from './stickers.js';
import { formatBytes } from '../domain/attachments.js';
import { expandShortcuts, matchShortcutAtCaret } from '../domain/emoji-shortcuts.js';

const TYPING_THROTTLE_MS = 2000;
const DRAFT_WRITE_THROTTLE_MS = 300;

const DRAFT_STORAGE_PREFIX = 'nexachat.chat.drafts.v1.';
const MAX_STORED_DRAFTS = 100;
const DEFAULT_MAX_MESSAGE_LENGTH = 10000;
const SHORTCUT_NAV_KEYS = new Set([
  'ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown', 'Home', 'End', 'PageUp', 'PageDown',
]);
// Auto-conversion only runs for a single whitespace delimiter inserted by an
// actual edit. Deletes, cuts, undo/redo and scripted value swaps never qualify.
const INSERT_INPUT_TYPES = new Set([
  'insertText', 'insertLineBreak', 'insertParagraph', 'insertFromPaste', 'insertFromDrop', 'insertReplacementText',
]);
const COMPOSITION_INPUT_TYPES = new Set(['insertCompositionText', 'insertFromComposition']);
const WHITESPACE_CHAR = /^\s$/;

// Desktop keyboards send with Enter (Shift+Enter breaks the line). Touch-first
// devices have no Shift+Enter chord, so their Enter key must insert a newline
// and the Send button sends; unknown pointer capabilities keep Enter sending.
export function enterSendsMessage(win) {
  let query = null;
  try { query = win?.matchMedia; } catch { query = null; }
  if (typeof query !== 'function') return true;
  try {
    if (query.call(win, '(hover: hover) and (pointer: fine)')?.matches) return true;
    return !query.call(win, '(pointer: coarse)')?.matches;
  } catch {
    return true;
  }
}

function isHighSurrogate(code) {
  return code >= 0xd800 && code <= 0xdbff;
}

function isLowSurrogate(code) {
  return code >= 0xdc00 && code <= 0xdfff;
}

function maxComposerLength(input) {
  const fromProp = Number(input?.maxLength);
  if (Number.isFinite(fromProp) && fromProp > 0) return fromProp;
  const fromAttr = Number(input?.getAttribute?.('maxlength'));
  if (Number.isFinite(fromAttr) && fromAttr > 0) return fromAttr;
  return DEFAULT_MAX_MESSAGE_LENGTH;
}

// Compact Zalo-style chip anchored above the composer row. The live region is
// created once with the editor and only toggled so announcements stay reliable.
function createEmojiShortcutBar(doc, form) {
  if (!doc || typeof doc.createElement !== 'function' || !form) return null;
  const make = (tag, className) => {
    const node = doc.createElement(tag);
    node.className = className;
    return node;
  };
  const bar = make('div', 'chat-emoji-suggestion');
  bar.setAttribute('role', 'status');
  bar.setAttribute('aria-live', 'polite');
  bar.setAttribute('aria-atomic', 'true');
  bar.hidden = true;
  const chip = make('button', 'chat-emoji-suggestion-chip');
  chip.type = 'button';
  chip.setAttribute('aria-keyshortcuts', 'Tab');
  const glyph = make('span', 'chat-emoji-suggestion-glyph');
  glyph.setAttribute('aria-hidden', 'true');
  const hint = make('span', 'chat-emoji-suggestion-hint');
  hint.setAttribute('aria-hidden', 'true');
  const shortcutText = make('span', 'chat-emoji-suggestion-shortcut');
  const arrow = make('span', 'chat-emoji-suggestion-arrow');
  arrow.textContent = '→';
  arrow.setAttribute('aria-hidden', 'true');
  const emojiText = make('span', 'chat-emoji-suggestion-emoji');
  hint.append(shortcutText, arrow, emojiText);
  const label = make('span', 'sr-only chat-emoji-suggestion-label');
  chip.append(glyph, hint, label);
  bar.append(chip);
  if (typeof form.insertBefore === 'function') form.insertBefore(bar, form.firstChild || null);
  else form.append?.(bar);
  return { bar, chip, glyph, shortcutText, emojiText, label };
}

function createSlashCommandBar(doc, form, tr) {
  if (!doc || typeof doc.createElement !== 'function' || !form) return null;
  const bar = doc.createElement('div');
  bar.id = 'chat-slash-bar';
  bar.className = 'chat-slash-bar';
  bar.setAttribute('role', 'listbox');
  bar.setAttribute('aria-label', tr('slashCommandsLabel'));
  bar.hidden = true;
  if (typeof form.insertBefore === 'function') form.insertBefore(bar, form.firstChild || null);
  else form.append?.(bar);
  return bar;
}

export function createEditor({
  storage, onSendingChange,
  els, doc, win, tr, showStatus, clearStatus, maxAttachmentBytes, submitting,
  getActiveId, isEnabled, getAccount, getConversations, onTyping, handleSubmitComposer, startLocationShare,
  getInstalledCommands,
}) {
  let lastTypingSentAt = 0;

  let contextMode = null; // null | { kind: 'reply' | 'edit', message }
  let pendingFile = null;
  let pendingFileRejection = null;
  let composerStatusKey = null;
  let composing = false;
  let dismissedShortcut = null;
  let activeShortcut = null;
  let slashMatches = [];
  let slashIndex = 0;
  let dismissedSlash = null;
  let composerState = null;
  let pendingBeforeInput = null;
  let pendingCompositionEdit = null;
  const drafts = new Map();
  const shortcutBar = createEmojiShortcutBar(doc, els.composerForm);
  const slashBar = createSlashCommandBar(doc, els.composerForm, tr);
  const stickers = createStickerPicker({
    doc, button: els.stickerBtn, tr, input: els.messageInput,
    send: (wire) => {
      // Sticker wire tokens are structured and must be sent verbatim.
      hideShortcutSuggestion({ resetDismissed: true });
      els.messageInput?.focus?.({ preventScroll: true });
      void handleSubmitComposer(null, wire);
    },
  });
  let draftStorage = null;
  try {
    draftStorage = storage || win?.localStorage || globalThis.localStorage || null;
  } catch {
    // Browser storage may be disabled. Keep drafts in memory in that case.
  }

  function draftStorageKeyFor(accountId) {
    return `${DRAFT_STORAGE_PREFIX}${accountId}`;
  }

  function readStoredDrafts() {
    if (!draftStorage || !getAccount()?.id) return {};
    try {
      const raw = draftStorage.getItem(draftStorageKeyFor(String(getAccount().id)));
      if (!raw) return {};
      const parsed = JSON.parse(raw);
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return {};
      const result = Object.create(null);
      for (const [convId, value] of Object.entries(parsed)) {
        if (typeof value === 'string' && value) result[convId] = value;
      }
      return result;
    } catch {
      return {};
    }
  }

  function readStoredDraft(convId) {
    if (!convId) return '';
    return readStoredDrafts()[convId] || '';
  }

  let scheduledDraft = null;
  let scheduledDraftTimer = null;

  function writeStoredDraft(convId, text, safetyWarning) {
    if (!draftStorage || !getAccount()?.id || !convId) return;
    const key = draftStorageKeyFor(String(getAccount().id));
    try {
      const stored = readStoredDrafts();
      // Never persist a flagged message or a partial secret left by an earlier input.
      const warning = safetyWarning === undefined
        ? assessSafety(text, tr('safetyLocale')) : safetyWarning;
      const clean = typeof text === 'string' && !warning
        ? text.slice(0, 10000) : '';
      if (clean) {
        delete stored[convId];
        stored[convId] = clean;
        const ids = Object.keys(stored);
        for (let i = 0; i < ids.length - MAX_STORED_DRAFTS; i += 1) delete stored[ids[i]];
      } else {
        delete stored[convId];
      }
      if (Object.keys(stored).length === 0) {
        draftStorage.removeItem(key);
      } else {
        draftStorage.setItem(key, JSON.stringify(stored));
      }
    } catch {
      // Storage can be unavailable (private mode or quota); memory drafts still work.
    }
  }

  function clearStoredDrafts(accountId) {
    cancelScheduledDraft();
    if (!draftStorage || !accountId) return;
    try {
      draftStorage.removeItem(draftStorageKeyFor(String(accountId)));
    } catch {
      // Ignore storage failures during sign-out.
    }
  }

  function activeDraftSnapshot(safetyWarning) {
    if (!getAccount()?.id || !getActiveId() || !els.messageInput) return null;
    const text = contextMode?.kind === 'edit'
      ? (contextMode.previousDraft ?? '')
      : (els.messageInput.value || '');
    return {
      convId: getActiveId(),
      text,
      warning: safetyWarning === undefined ? assessSafety(text, tr('safetyLocale')) : safetyWarning,
    };
  }

  function persistActiveDraft(safetyWarning) {
    const snapshot = activeDraftSnapshot(safetyWarning);
    if (snapshot) writeStoredDraft(snapshot.convId, snapshot.text, snapshot.warning);
  }

  function cancelScheduledDraft() {
    if (scheduledDraftTimer !== null) {
      const clearT = win?.clearTimeout || globalThis.clearTimeout;
      clearT?.call(win || globalThis, scheduledDraftTimer);
      scheduledDraftTimer = null;
    }
    scheduledDraft = null;
  }

  function flushScheduledDraft() {
    const pending = scheduledDraft;
    cancelScheduledDraft();
    if (pending) writeStoredDraft(pending.convId, pending.text, pending.warning);
  }

  // Typing only schedules one throttled localStorage write per window instead of
  // parsing and rewriting all stored drafts on every keystroke.
  function schedulePersistActiveDraft(safetyWarning) {
    const snapshot = activeDraftSnapshot(safetyWarning);
    if (!snapshot) return;
    scheduledDraft = snapshot;
    if (scheduledDraftTimer !== null) return;
    const setT = win?.setTimeout || globalThis.setTimeout;
    scheduledDraftTimer = setT.call(win || globalThis, () => {
      scheduledDraftTimer = null;
      const pending = scheduledDraft;
      scheduledDraft = null;
      if (pending) writeStoredDraft(pending.convId, pending.text, pending.warning);
    }, DRAFT_WRITE_THROTTLE_MS);
  }

  function restoreDraftForConversation(convId) {
    const memoryDraft = drafts.get(convId);
    if (memoryDraft) {
      return memoryDraft.text ? memoryDraft : { ...memoryDraft, text: readStoredDraft(convId) };
    }
    const storedText = readStoredDraft(convId);
    return storedText ? { text: storedText } : {};
  }

  function applyComposerAvailability() {
    const conv = getConversations().find((c) => c.id === getActiveId());
    const sending = submitting.has(getActiveId());
    const unavailable = !isEnabled() || !conv || isEncryptedConversation(conv);
    const locked = unavailable || sending;
    onSendingChange?.(sending);
    if (els.messageInput) {
      // Read-only keeps the caret target without any delayed focus call after a send.
      els.messageInput.disabled = unavailable;
      els.messageInput.readOnly = sending;
    }
    if (locked || unavailable) hideShortcutSuggestion({ resetDismissed: true });
    if (els.stickerBtn) els.stickerBtn.disabled = locked || contextMode?.kind === 'edit';
    if (els.stickerBtn?.disabled) stickers.close();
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
      resetShortcutInputTracking();
      resizeComposer();
    }
    contextMode = { kind: 'reply', message: msg };
    hideShortcutSuggestion();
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
      resetShortcutInputTracking();
      hideShortcutSuggestion();
      resizeComposer();
      els.messageInput.focus?.();
    }
  }

  function clearContextBar() {
    const previous = contextMode;
    contextMode = null;
    cancelScheduledDraft();
    if (previous?.kind === 'edit' && els.messageInput) {
      els.messageInput.value = previous.previousDraft || '';
      resetShortcutInputTracking();
      resizeComposer();
    }
    hideShortcutSuggestion();
    renderContextBar();
    persistActiveDraft();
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
    // Only buttons in the open message menu are reachable; sweeping every
    // closed row's actions would invalidate styles across the whole thread.
    for (const options of els.messagesList?.querySelectorAll('.chat-msg-options') || []) {
      if (!options.open) continue;
      for (const button of options.querySelectorAll('[data-compose-action]')) button.disabled = disabled;
    }
  }

  function getDraft(convId) {
    if (convId !== getActiveId()) return drafts.get(convId) || {};
    return {
      text: els.messageInput?.value || '', context: contextMode, file: pendingFile,
      fileRejection: pendingFileRejection, status: composerStatusKey,
    };
  }

  function setDraft(convId, draft = {}) {
    flushScheduledDraft();
    composing = false;
    pendingBeforeInput = null;
    pendingCompositionEdit = null;
    hideShortcutSuggestion({ resetDismissed: true });
    const text = draft.context?.kind === 'edit' ? draft.context.previousDraft : draft.text;
    if (convId) writeStoredDraft(convId, text || '');
    if (convId !== getActiveId()) {
      if (draft.text || draft.context || draft.file || draft.status) drafts.set(convId, draft);
      else drafts.delete(convId);
      return;
    }
    if (els.messageInput) els.messageInput.value = draft.text || '';
    syncComposerState();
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

  function updateSafety(safetyWarning) {
    if (!els.safetyHint) return;
    const warning = safetyWarning === undefined
      ? assessSafety(els.messageInput?.value, tr('safetyLocale')) : safetyWarning;
    const advice = warning?.advice || '';
    if (els.safetyHint.textContent !== advice) els.safetyHint.textContent = advice;
    els.safetyHint.hidden = !warning;
  }

  const nativeSizing = win?.CSS?.supports?.('field-sizing', 'content');

  function resizeComposer(safetyWarning) {
    updateSafety(safetyWarning);
    const input = els.messageInput;
    // Native sizing also follows wrap changes after zoom or viewport resize.
    if (!input?.style || nativeSizing) return;
    if (typeof input.scrollHeight !== 'number') return;
    if (!input.value) {
      if (input.style.height !== '') input.style.height = '';
      return;
    }
    const prevHeight = input.style.height;
    input.style.height = 'auto';
    const border = (input.offsetHeight || 0) - (input.clientHeight || 0);
    const nextHeight = `${Math.min(120, Math.max(44, input.scrollHeight + border))}px`;
    if (prevHeight !== nextHeight) {
      input.style.height = nextHeight;
    } else {
      input.style.height = prevHeight;
    }
  }

  function shortcutSignature(match) {
    return `${match.start}:${match.end}:${match.shortcut}`;
  }

  function hideShortcutSuggestion({ resetDismissed = false } = {}) {
    activeShortcut = null;
    if (shortcutBar?.bar) shortcutBar.bar.hidden = true;
    if (resetDismissed) dismissedShortcut = null;
  }

  function showShortcutSuggestion(match) {
    if (!shortcutBar?.bar) return;
    activeShortcut = match;
    const typed = match.token || match.shortcut;
    const label = tr('emojiShortcutInsert', { emoji: match.emoji, shortcut: typed });
    shortcutBar.glyph.textContent = match.emoji;
    shortcutBar.shortcutText.textContent = typed;
    shortcutBar.emojiText.textContent = match.emoji;
    shortcutBar.label.textContent = label;
    shortcutBar.chip.setAttribute('aria-label', label);
    shortcutBar.chip.title = label;
    shortcutBar.bar.hidden = false;
  }

  function composerAllowsShortcuts() {
    const input = els.messageInput;
    if (!input || input.disabled || input.readOnly) return false;
    if (!isEnabled() || !getAccount() || !getActiveId()) return false;
    const conv = getConversations().find((c) => c.id === getActiveId());
    if (!conv || isEncryptedConversation(conv)) return false;
    return !submitting.has(getActiveId());
  }

  function composerSelection(input, value) {
    const rawStart = input.selectionStart;
    const rawEnd = input.selectionEnd;
    const start = typeof rawStart === 'number' && Number.isFinite(rawStart)
      ? Math.max(0, Math.min(Math.trunc(rawStart), value.length))
      : value.length;
    const end = typeof rawEnd === 'number' && Number.isFinite(rawEnd)
      ? Math.max(0, Math.min(Math.trunc(rawEnd), value.length))
      : start;
    return { start, end };
  }

  function setComposerCaret(input, caret) {
    const position = Math.max(0, Math.min(Math.trunc(caret), String(input.value ?? '').length));
    if (typeof input.setSelectionRange === 'function') {
      try {
        input.setSelectionRange(position, position);
        return;
      } catch {
        // Some embedded views expose a stub without an editable range.
      }
    }
    input.selectionStart = position;
    input.selectionEnd = position;
  }

  function readComposerState(input) {
    if (!input) return null;
    const value = String(input.value ?? '');
    const selection = composerSelection(input, value);
    return { value, start: selection.start, end: selection.end };
  }

  function syncComposerState() {
    composerState = readComposerState(els.messageInput);
  }

  function resetShortcutInputTracking() {
    pendingBeforeInput = null;
    pendingCompositionEdit = null;
    syncComposerState();
  }

  // A pure insertion must start and end at the previous collapsed caret, with
  // the caret placed right after the inserted text. Deletions, cuts, undo
  // restores and whole-value replacements cannot satisfy this shape.
  function insertedWhitespaceDelimiter(before, after) {
    if (!before || !after) return '';
    if (before.start !== before.end || after.start !== after.end) return '';
    if (after.value.length <= before.value.length) return '';
    const caret = before.start;
    if (!Number.isInteger(caret) || caret < 0 || caret > before.value.length) return '';
    const prefix = before.value.slice(0, caret);
    const suffix = before.value.slice(caret);
    if (!after.value.startsWith(prefix) || !after.value.endsWith(suffix)) return '';
    const insertedEnd = after.value.length - suffix.length;
    if (insertedEnd <= caret) return '';
    const inserted = after.value.slice(caret, insertedEnd);
    if (!WHITESPACE_CHAR.test(inserted)) return '';
    if (after.start !== insertedEnd) return '';
    return inserted;
  }

  function hideSlashSuggestions({ resetDismissed = false } = {}) {
    slashMatches = [];
    slashIndex = 0;
    if (slashBar) {
      slashBar.hidden = true;
      slashBar.replaceChildren?.();
    }
    if (els.messageInput) {
      els.messageInput.removeAttribute?.('role');
      els.messageInput.removeAttribute?.('aria-expanded');
      els.messageInput.removeAttribute?.('aria-controls');
      els.messageInput.removeAttribute?.('aria-activedescendant');
    }
    if (resetDismissed) dismissedSlash = null;
  }

  function applySlashItem(item) {
    if (!item || !els.messageInput) return false;
    const text = `/${item.command}@${item.botUsername} `;
    return replaceComposerRange(0, String(els.messageInput.value ?? '').length, text, text.length);
  }

  function renderSlashSuggestions() {
    if (!slashBar || slashMatches.length === 0) {
      hideSlashSuggestions();
      return;
    }
    slashBar.replaceChildren();
    slashMatches.forEach((item, idx) => {
      const btn = doc.createElement('button');
      btn.id = `chat-slash-option-${idx}`;
      btn.type = 'button';
      btn.className = `chat-slash-option ${idx === slashIndex ? 'is-active' : ''}`;
      btn.setAttribute('role', 'option');
      btn.setAttribute('aria-selected', String(idx === slashIndex));
      const cmd = doc.createElement('span');
      cmd.className = 'chat-slash-cmd';
      cmd.textContent = `/${item.command}@${item.botUsername}${item.usageSuffix ? ` ${item.usageSuffix}` : ''}`;
      const desc = doc.createElement('span');
      desc.className = 'chat-slash-desc';
      desc.textContent = item.description || item.botName || '';
      btn.append(cmd, desc);
      btn.addEventListener('pointerdown', (e) => { e.preventDefault?.(); });
      btn.addEventListener('mousedown', (e) => { e.preventDefault?.(); });
      btn.addEventListener('click', (e) => {
        e.preventDefault?.();
        hideSlashSuggestions({ resetDismissed: true });
        applySlashItem(item);
        els.messageInput?.focus?.({ preventScroll: true });
      });
      slashBar.append(btn);
    });
    slashBar.hidden = false;
    if (els.messageInput) {
      els.messageInput.setAttribute?.('role', 'combobox');
      els.messageInput.setAttribute?.('aria-expanded', 'true');
      els.messageInput.setAttribute?.('aria-controls', slashBar.id || 'chat-slash-bar');
      els.messageInput.setAttribute?.('aria-activedescendant', `chat-slash-option-${slashIndex}`);
    }
  }

  function refreshSlashSuggestions() {
    const input = els.messageInput;
    if (!slashBar || !input || composing || typeof getInstalledCommands !== 'function'
        || contextMode?.kind === 'edit' || pendingFile || !composerAllowsShortcuts()) {
      hideSlashSuggestions();
      return;
    }
    const value = String(input.value ?? '');
    if (!value.startsWith('/') || /\s/.test(value)) {
      dismissedSlash = null;
      hideSlashSuggestions();
      return;
    }
    const selection = composerSelection(input, value);
    if (selection.start !== selection.end || selection.start !== value.length) {
      hideSlashSuggestions();
      return;
    }
    if (dismissedSlash === value) {
      hideSlashSuggestions();
      return;
    }
    const needle = value.slice(1).toLowerCase();
    const all = getInstalledCommands() || [];
    const matches = all.filter((item) => {
      const cmd = String(item.command || '').toLowerCase();
      const full = `${cmd}@${String(item.botUsername || '').toLowerCase()}`;
      return !needle || cmd.startsWith(needle) || full.startsWith(needle);
    }).slice(0, 8);
    if (matches.length === 0) {
      hideSlashSuggestions();
      return;
    }
    slashMatches = matches;
    slashIndex = Math.min(slashIndex, matches.length - 1);
    renderSlashSuggestions();
  }

  function refreshShortcutSuggestion() {
    refreshSlashSuggestions();
    const input = els.messageInput;
    if (!shortcutBar?.bar || !input || composing || !composerAllowsShortcuts()) {
      if (input?.disabled) dismissedShortcut = null;
      hideShortcutSuggestion();
      return;
    }
    const value = String(input.value ?? '');
    if (!value || isStructuredWireToken(value)) {
      dismissedShortcut = null;
      hideShortcutSuggestion();
      return;
    }
    const selection = composerSelection(input, value);
    if (selection.start !== selection.end) {
      hideShortcutSuggestion();
      return;
    }
    const match = matchShortcutAtCaret(value, selection.start);
    if (!match) {
      dismissedShortcut = null;
      hideShortcutSuggestion();
      return;
    }
    if (shortcutSignature(match) === dismissedShortcut) {
      activeShortcut = null;
      shortcutBar.bar.hidden = true;
      return;
    }
    dismissedShortcut = null;
    showShortcutSuggestion(match);
  }

  function dispatchComposerInput() {
    const input = els.messageInput;
    if (!input) return;
    const EventCtor = doc?.defaultView?.Event || globalThis.Event;
    const event = typeof EventCtor === 'function'
      ? new EventCtor('input', { bubbles: true })
      : { type: 'input', bubbles: true };
    input.dispatchEvent(event);
  }

  // Replace [start, end) with a full emoji. Never splits a surrogate pair and
  // leaves the value untouched when the replacement would exceed maxlength.
  function replaceComposerRange(start, end, replacement, caret) {
    const input = els.messageInput;
    if (!input || input.disabled || input.readOnly) return false;
    const value = String(input.value ?? '');
    if (!Number.isInteger(start) || !Number.isInteger(end)
        || start < 0 || end > value.length || start > end) return false;
    if (start > 0 && start < value.length
        && isHighSurrogate(value.charCodeAt(start - 1)) && isLowSurrogate(value.charCodeAt(start))) return false;
    if (end > 0 && end < value.length
        && isHighSurrogate(value.charCodeAt(end - 1)) && isLowSurrogate(value.charCodeAt(end))) return false;
    const next = value.slice(0, start) + replacement + value.slice(end);
    if (next.length > maxComposerLength(input)) return false;
    input.value = next;
    setComposerCaret(input, typeof caret === 'number' ? caret : start + replacement.length);
    resetShortcutInputTracking();
    hideShortcutSuggestion();
    dispatchComposerInput();
    return true;
  }

  function acceptShortcutSuggestion() {
    if (!activeShortcut || composing || !composerAllowsShortcuts()) return false;
    const match = activeShortcut;
    return replaceComposerRange(match.start, match.end, match.emoji, match.start + match.emoji.length);
  }

  // Zalo-style auto conversion: a delimiter typed right after a matched
  // shortcut (for example ":) ") swaps the shortcut for the emoji in place
  // while keeping the delimiter and caret after it.
  function autoConvertShortcutAtCaret() {
    const input = els.messageInput;
    if (!input || composing || !composerAllowsShortcuts()) return false;
    const value = String(input.value ?? '');
    if (!value || isStructuredWireToken(value)) return false;
    const selection = composerSelection(input, value);
    if (selection.start !== selection.end || selection.start <= 0) return false;
    const match = matchShortcutAtCaret(value, selection.start, { trailingDelimiter: true });
    if (!match || !match.delimiter) return false;
    // Escape keeps this exact token literal until the text is edited.
    if (shortcutSignature(match) === dismissedShortcut) return false;
    const nextCaret = selection.start + match.emoji.length - (match.end - match.start);
    return replaceComposerRange(match.start, match.end, match.emoji, nextCaret);
  }

  // Expand any shortcut still typed literally before the draft is submitted.
  // The input event updates safety hints, autosize and the stored draft first.
  function expandComposerShortcutsBeforeSubmit() {
    const input = els.messageInput;
    if (!input || composing || !composerAllowsShortcuts()) return false;
    const value = String(input.value ?? '');
    if (!value || isStructuredWireToken(value)) return false;
    const expanded = expandShortcuts(value);
    if (expanded === value) return false;
    if (expanded.length > maxComposerLength(input)) return false;
    input.value = expanded;
    setComposerCaret(input, expanded.length);
    resetShortcutInputTracking();
    hideShortcutSuggestion();
    dispatchComposerInput();
    return true;
  }

  function submitComposerFromEditor(event) {
    if (!composing) expandComposerShortcutsBeforeSubmit();
    flushScheduledDraft();
    hideShortcutSuggestion();
    return handleSubmitComposer(event);
  }

  function handleComposerInput(event) {
    const input = els.messageInput;
    const nextState = readComposerState(input);
    const beforeState = pendingBeforeInput || composerState;
    const pendingInputType = pendingBeforeInput?.inputType || '';
    pendingBeforeInput = null;
    const composingNow = composing || Boolean(event?.isComposing);
    if (composingNow) {
      if (nextState) pendingCompositionEdit = nextState;
      composerState = nextState;
    } else if (nextState) {
      const eventInputType = typeof event?.inputType === 'string' && event.inputType
        ? event.inputType : pendingInputType;
      const inserted = insertedWhitespaceDelimiter(beforeState, nextState);
      const eventData = typeof event?.data === 'string' ? event.data : null;
      const typedInsertion = Boolean(inserted && eventInputType && INSERT_INPUT_TYPES.has(eventInputType));
      const legacyInsertion = Boolean(inserted && !eventInputType && eventData === inserted);
      const compositionPending = pendingCompositionEdit;
      const compositionType = !eventInputType
        || COMPOSITION_INPUT_TYPES.has(eventInputType) || INSERT_INPUT_TYPES.has(eventInputType);
      const compositionCommit = !typedInsertion && !legacyInsertion && Boolean(compositionPending)
        && compositionType
        && (COMPOSITION_INPUT_TYPES.has(eventInputType) || (
          compositionPending.value === nextState.value
          && compositionPending.start === nextState.start
          && compositionPending.end === nextState.end
        ));
      composerState = nextState;
      pendingCompositionEdit = null;
      if ((typedInsertion || legacyInsertion || compositionCommit) && autoConvertShortcutAtCaret()) return;
    }
    const safetyWarning = assessSafety(input?.value, tr('safetyLocale'));
    resizeComposer(safetyWarning);
    if (composingNow) hideShortcutSuggestion();
    else refreshShortcutSuggestion();
    if (!isEnabled() || !getAccount() || !getActiveId()) return;
    const conv = getConversations().find((c) => c.id === getActiveId());
    if (!conv || isEncryptedConversation(conv)) return;
    schedulePersistActiveDraft(safetyWarning);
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

  // Older engines need a new measurement when an existing draft wraps differently.
  // Ignore changes to our own height so the observer cannot feed itself.
  if (!nativeSizing && els.messageInput && win?.ResizeObserver && win.getComputedStyle) {
    const input = els.messageInput;
    let lastWidth;
    let lastLine;
    new win.ResizeObserver(() => {
      const width = input.clientWidth;
      const line = win.getComputedStyle(input).lineHeight;
      if (width === lastWidth && line === lastLine) return;
      lastWidth = width;
      lastLine = line;
      if (width && input.value) resizeComposer();
    }).observe(input);
  }
  syncComposerState();
  els.messageInput?.addEventListener('beforeinput', (event) => {
    if (composing || event?.isComposing) return;
    const state = readComposerState(els.messageInput);
    if (!state) return;
    pendingBeforeInput = {
      inputType: typeof event?.inputType === 'string' ? event.inputType : '',
      ...state,
    };
  });
  els.messageInput?.addEventListener('input', handleComposerInput);
  els.messageInput?.addEventListener('compositionstart', () => {
    composing = true;
    pendingBeforeInput = null;
    pendingCompositionEdit = null;
    hideShortcutSuggestion();
  });
  els.messageInput?.addEventListener('compositionend', () => {
    composing = false;
    if (els.messageInput) {
      const state = readComposerState(els.messageInput);
      composerState = state;
      if (pendingCompositionEdit) pendingCompositionEdit = state;
    }
    refreshShortcutSuggestion();
  });
  els.messageInput?.addEventListener('keyup', (e) => {
    if (SHORTCUT_NAV_KEYS.has(e.key)) {
      syncComposerState();
      refreshShortcutSuggestion();
    }
  });
  els.messageInput?.addEventListener('click', () => {
    syncComposerState();
    refreshShortcutSuggestion();
  });
  els.messageInput?.addEventListener('focus', () => {
    syncComposerState();
    refreshShortcutSuggestion();
  });
  els.messageInput?.addEventListener('blur', (e) => {
    // Keyboard activation of the chip moves focus to it without dismissing it.
    if (e?.relatedTarget && e.relatedTarget === shortcutBar?.chip) return;
    flushScheduledDraft();
    hideShortcutSuggestion();
    hideSlashSuggestions();
  });
  doc?.addEventListener?.('visibilitychange', () => {
    if (doc.visibilityState === 'hidden') flushScheduledDraft();
  });
  els.messageInput?.addEventListener('select', () => {
    syncComposerState();
    refreshShortcutSuggestion();
  });
  els.messageInput?.addEventListener('keydown', (e) => {
    pendingBeforeInput = null;
    if (slashMatches.length > 0 && slashBar && !slashBar.hidden && !e.isComposing && !composing) {
      if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
        e.preventDefault?.();
        const delta = e.key === 'ArrowDown' ? 1 : -1;
        slashIndex = (slashIndex + delta + slashMatches.length) % slashMatches.length;
        renderSlashSuggestions();
        return;
      }
      if ((e.key === 'Tab' || (e.key === 'Enter' && !e.shiftKey))
          && !e.ctrlKey && !e.metaKey && !e.altKey) {
        e.preventDefault?.();
        const picked = slashMatches[slashIndex];
        hideSlashSuggestions({ resetDismissed: true });
        if (picked) applySlashItem(picked);
        return;
      }
      if (e.key === 'Escape') {
        e.preventDefault?.();
        dismissedSlash = String(els.messageInput.value ?? '');
        hideSlashSuggestions();
        return;
      }
    }
    if (e.key === 'Enter' && !e.shiftKey && !e.isComposing && !composing && enterSendsMessage(win)) {
      e.preventDefault?.();
      void submitComposerFromEditor(e);
      return;
    }
    if (e.key === 'Tab' && !e.shiftKey && !e.ctrlKey && !e.metaKey && !e.altKey && !e.isComposing && !composing) {
      if (activeShortcut && shortcutBar?.bar && !shortcutBar.bar.hidden) {
        e.preventDefault?.();
        acceptShortcutSuggestion();
      }
      return;
    }
    if (e.key === 'Escape' && activeShortcut) {
      e.preventDefault?.();
      dismissedShortcut = shortcutSignature(activeShortcut);
      hideShortcutSuggestion();
    }
  });
  els.composerForm?.addEventListener('submit', (e) => {
    if (doc.activeElement === els.sendBtn || doc.activeElement === doc.body) {
      els.messageInput?.focus?.({ preventScroll: true });
    }
    void submitComposerFromEditor(e);
  });
  const keepComposerFocus = (e) => { e.preventDefault?.(); };
  shortcutBar?.chip?.addEventListener('pointerdown', keepComposerFocus);
  shortcutBar?.chip?.addEventListener('mousedown', keepComposerFocus);
  shortcutBar?.chip?.addEventListener('blur', (e) => {
    if (e?.relatedTarget === els.messageInput) return;
    hideShortcutSuggestion();
  });
  shortcutBar?.chip?.addEventListener('click', (e) => {
    e.preventDefault?.();
    if (!acceptShortcutSuggestion()) return;
    els.messageInput?.focus?.({ preventScroll: true });
  });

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

  function closeComposerPopovers() {
    stickers.close();
    composing = false;
    pendingBeforeInput = null;
    pendingCompositionEdit = null;
    hideShortcutSuggestion({ resetDismissed: true });
    hideSlashSuggestions({ resetDismissed: true });
  }

  function insertDraftText(text) {
    const input = els.messageInput;
    if (!input || input.disabled || input.readOnly) return false;
    const value = String(text ?? '');
    if (value.length > maxComposerLength(input)) return false;
    input.value = value;
    setComposerCaret(input, value.length);
    resetShortcutInputTracking();
    hideShortcutSuggestion({ resetDismissed: true });
    hideSlashSuggestions({ resetDismissed: true });
    dispatchComposerInput();
    input.focus?.({ preventScroll: true });
    return true;
  }

  function translate() {
    stickers.translate();
    slashBar?.setAttribute?.('aria-label', tr('slashCommandsLabel'));
    composing = false;
    pendingBeforeInput = null;
    pendingCompositionEdit = null;
    hideShortcutSuggestion({ resetDismissed: true });
    hideSlashSuggestions({ resetDismissed: true });
    updateSafety();
    renderContextBar();
    renderAttachmentPreview();
    setComposerStatus(composerStatusKey);
  }

  function restoreDraft(id) {
    setDraft(id, restoreDraftForConversation(id));
    drafts.delete(id);
  }

  function clear() {
    closeComposerPopovers();
    drafts.clear();
    setDraft(null);
    lastTypingSentAt = 0;
  }

  return {
    closeStickers: closeComposerPopovers,
    clearStoredDrafts, flushDraft: flushScheduledDraft, startReply, startEdit, clearContextBar, toggleAttachMenu, applyComposerAvailability,
    setComposerStatus, setThreadStatus, setComposeActionsDisabled, getDraft, setDraft, restoreDraft,
    insertDraftText, refreshSlashSuggestions,
    context: () => contextMode, status: () => composerStatusKey, translate, clear,
  };
}
