import { SocialApiError } from '../../social-client.js';
import { isEncryptedConversation, isEncryptedMessage } from '../domain/messages.js';

const MAX_PINNED_PREVIEW_CHARS = 160;

export function createPins({
  state, client, els, tr, setTimer, clearTimer, history, threadLoads,
  loadThreadMessages, presenter, handleChatError, renderMessages,
}) {
  const { messagesByConv, hasOlderByConv, nextBeforeSeqByConv } = history;
  const { formatCallSystemText, humanizeSharedText } = presenter;
  let threadActionStatusKey = null;
  let threadActionStatusTimer = null;
  const pinsByConv = new Map();
  const pinIndexByConv = new Map();
  const pinLoadSeqByConv = new Map();
  const pinningMessageIds = new Set();

  function setThreadActionStatus(key = null) {
    threadActionStatusKey = key;
    if (threadActionStatusTimer !== null) {
      clearTimer(threadActionStatusTimer);
      threadActionStatusTimer = null;
    }
    const target = els.threadActionStatus;
    if (!target) return;
    if (!key) {
      target.textContent = '';
      target.hidden = true;
      target.classList.remove('is-error');
      target.classList.remove('info');
      target.setAttribute('role', 'status');
      return;
    }
    const failed = ['archiveFailed', 'unarchiveFailed', 'pinFailed', 'pinLimit', 'pinNotAdmin', 'groupPhotoError', 'groupStarError'].includes(key);
    const autoHide = ['archivedNotice', 'unarchivedNotice', 'pinnedMessageUnavailable', 'groupStarred', 'resultUnavailable'].includes(key);
    target.classList.toggle('is-error', failed);
    target.classList.toggle('info', !failed);
    target.setAttribute('role', failed ? 'alert' : 'status');
    target.hidden = false;
    target.textContent = tr(key);
    if (autoHide) {
      const epoch = state.sessionEpoch;
      threadActionStatusTimer = setTimer(() => {
        threadActionStatusTimer = null;
        if (epoch === state.sessionEpoch && threadActionStatusKey === key) setThreadActionStatus(null);
      }, 4000);
    }
  }

  function normalizePins(list) {
    const entries = Array.isArray(list) ? list : (Array.isArray(list?.items) ? list.items : []);
    return entries
      .filter((entry) => entry && typeof entry === 'object')
      .map((entry) => {
        const message = entry.message && typeof entry.message === 'object' ? entry.message : null;
        const messageId = entry.messageId || message?.id || entry.id || null;
        if (!messageId) return null;
        return {
          messageId,
          pinnedBy: entry.pinnedBy || null,
          pinnedAt: entry.pinnedAt || null,
          message,
        };
      })
      .filter(Boolean);
  }

  function pinMessageIdOf(pin) {
    return pin?.messageId || pin?.message?.id || null;
  }

  function isMessagePinned(convId, messageId) {
    if (!convId || !messageId) return false;
    return (pinsByConv.get(convId) || []).some((pin) => pinMessageIdOf(pin) === messageId);
  }

  function canPinInConversation(conv) {
    if (!conv) return false;
    if (conv.type !== 'GROUP') return true;
    if (!state.account) return false;
    const me = Array.isArray(conv.members)
      ? conv.members.find((member) => member && member.userId === state.account.id)
      : null;
    return me?.role === 'ADMIN';
  }

  function truncatePreview(text) {
    const compact = String(text || '').replace(/\s+/g, ' ').trim();
    if (compact.length <= MAX_PINNED_PREVIEW_CHARS) return compact;
    return `${compact.slice(0, MAX_PINNED_PREVIEW_CHARS - 1).trimEnd()}…`;
  }

  function pinnedMessageFor(convId, pin) {
    const messageId = pinMessageIdOf(pin);
    const local = messageId ? (messagesByConv.get(convId) || []).find((m) => m.id === messageId) : null;
    return { messageId, message: local || pin?.message || null };
  }

  function pinnedPreview(convId, pin) {
    const conv = state.conversations.find((c) => c.id === convId) || null;
    const { message } = pinnedMessageFor(convId, pin);
    if (!message) return tr('pinnedMessageUnavailable');
    if (message.deletedAt) return tr('recalledMessage');
    if (message.viewOnce || Date.parse(message.expiresAt) <= Date.now()) return tr('pinnedMessageUnavailable');
    if (isEncryptedConversation(conv) || isEncryptedMessage(message)) return tr('encryptedShort');
    const raw = typeof message.content === 'string' ? message.content.trim() : '';
    if (message.type === 'SYSTEM') {
      if (!raw) return tr('pinnedMessageUnavailable');
      return truncatePreview(raw.startsWith('CALL|') ? formatCallSystemText(raw) : raw);
    }
    if (raw) return truncatePreview(humanizeSharedText(raw));
    if (message.type === 'IMAGE') return tr('photoLabel');
    if (message.type === 'AUDIO') return tr('audioLabel');
    if (message.type === 'VIDEO') return tr('videoLabel');
    if (Array.isArray(message.attachments) && message.attachments.length > 0) return tr('attachmentLabel');
    return tr('pinnedMessageUnavailable');
  }

  function renderPinnedBanner() {
    const banner = els.pinnedBanner;
    if (!banner) return;
    const convId = state.activeConversationId;
    const convExists = Boolean(convId && state.conversations.some((conv) => conv.id === convId));
    const pins = convId ? (pinsByConv.get(convId) || []) : [];
    if (!convId || !convExists || !pins.length) {
      banner.hidden = true;
      banner.dataset.messageId = '';
      banner.removeAttribute('aria-label');
      banner.removeAttribute('title');
      if (els.pinnedBannerText) els.pinnedBannerText.textContent = '';
      if (els.pinnedBannerCount) {
        els.pinnedBannerCount.hidden = true;
        els.pinnedBannerCount.textContent = '';
      }
      return;
    }
    let index = pinIndexByConv.get(convId) || 0;
    if (!Number.isInteger(index) || index < 0 || index >= pins.length) index = 0;
    pinIndexByConv.set(convId, index);
    const pin = pins[index];
    const messageId = pinMessageIdOf(pin);
    const preview = pinnedPreview(convId, pin);
    const position = index + 1;
    const total = pins.length;
    const ariaLabel = total > 1
      ? tr('pinnedBannerAria', { position, total, preview })
      : tr('pinnedBannerSingleAria', { preview });
    banner.hidden = false;
    banner.dataset.messageId = messageId || '';
    banner.setAttribute('aria-label', ariaLabel);
    banner.title = ariaLabel;
    if (els.pinnedBannerTag) els.pinnedBannerTag.textContent = tr('pinnedBannerTag');
    if (els.pinnedBannerText) els.pinnedBannerText.textContent = preview;
    if (els.pinnedBannerCount) {
      els.pinnedBannerCount.hidden = total <= 1;
      els.pinnedBannerCount.textContent = total > 1 ? `${position}/${total}` : '';
    }
  }

  function applyPinChange(convId, messageId, pinned, message = null) {
    if (!convId || !messageId) return false;
    const current = pinsByConv.get(convId) || [];
    const exists = current.some((pin) => pinMessageIdOf(pin) === messageId);
    if (!pinned) {
      if (!exists) return false;
      pinLoadSeqByConv.set(convId, (pinLoadSeqByConv.get(convId) || 0) + 1);
      pinsByConv.set(convId, current.filter((pin) => pinMessageIdOf(pin) !== messageId));
      if ((pinIndexByConv.get(convId) || 0) >= pinsByConv.get(convId).length) {
        pinIndexByConv.set(convId, 0);
      }
      return true;
    }
    if (exists) return false;
    pinLoadSeqByConv.set(convId, (pinLoadSeqByConv.get(convId) || 0) + 1);
    const localMessage = message
      || (messagesByConv.get(convId) || []).find((m) => m.id === messageId)
      || null;
    pinsByConv.set(convId, [{
      messageId,
      pinnedBy: state.account?.id || null,
      pinnedAt: new Date().toISOString(),
      message: localMessage,
    }, ...current]);
    pinIndexByConv.set(convId, 0);
    return true;
  }

  async function loadConversationPins(convId) {
    if (!convId || !state.enabled || !state.account) return;
    if (typeof client?.listConversationPins !== 'function') {
      if (!pinsByConv.has(convId)) pinsByConv.set(convId, []);
      if (convId === state.activeConversationId) renderPinnedBanner();
      return;
    }
    const epoch = state.sessionEpoch;
    const seq = (pinLoadSeqByConv.get(convId) || 0) + 1;
    pinLoadSeqByConv.set(convId, seq);
    try {
      const data = await client.listConversationPins(convId);
      if (epoch !== state.sessionEpoch || pinLoadSeqByConv.get(convId) !== seq) return;
      pinsByConv.set(convId, normalizePins(data));
      if ((pinIndexByConv.get(convId) || 0) >= pinsByConv.get(convId).length) {
        pinIndexByConv.set(convId, 0);
      }
      if (convId === state.activeConversationId) {
        renderPinnedBanner();
        syncPinMenuButtons();
      }
    } catch (error) {
      if (epoch !== state.sessionEpoch || pinLoadSeqByConv.get(convId) !== seq) return;
      if (handleChatError(error)) return;
      if (!pinsByConv.has(convId)) pinsByConv.set(convId, []);
      if (convId === state.activeConversationId) {
        renderPinnedBanner();
        syncPinMenuButtons();
      }
    }
  }

  function syncPinMenuButtons() {
    const convId = state.activeConversationId;
    if (!convId) return;
    const conv = state.conversations.find((c) => c.id === convId);
    if (!conv || !canPinInConversation(conv)) return;
    for (const button of els.messagesList?.querySelectorAll?.('[data-pin-action-for]') || []) {
      const messageId = button.dataset.pinActionFor;
      const label = tr(isMessagePinned(convId, messageId) ? 'unpinAction' : 'pinAction');
      if (button.textContent !== label) button.textContent = label;
      button.disabled = pinningMessageIds.has(messageId);
    }
  }

  function applyPinUpdated(convId, payload) {
    const messageId = payload?.messageId || payload?.id || null;
    if (!convId || !messageId) return;
    const tracked = pinsByConv.has(convId);
    if (convId !== state.activeConversationId && !tracked) return;
    const pinned = payload?.pinned === true;
    const changed = applyPinChange(convId, messageId, pinned);
    if (convId === state.activeConversationId) {
      if (changed) {
        renderPinnedBanner();
        if (state.activeView === 'chat') renderMessages({ preserveScroll: true });
      }
      // Always reconcile after a PIN_UPDATED for the open conversation: a GET
      // that was already in flight when the event arrived may predate it and
      // must not restore stale pin state (unpin-before-initial-load race).
      void loadConversationPins(convId);
    } else if (changed || tracked) {
      void loadConversationPins(convId);
    }
  }

  function focusMessageMenuTrigger(messageId) {
    const row = [...(els.messagesList?.children || [])]
      .find((item) => item.dataset?.messageId === messageId);
    row?.querySelector?.('.chat-msg-more')?.focus?.();
  }

  async function togglePinMessage(msg) {
    const convId = state.activeConversationId;
    if (!state.enabled || !state.account || !convId || !msg?.id || pinningMessageIds.has(msg.id)) return;
    const conv = state.conversations.find((c) => c.id === convId);
    if (!conv || !canPinInConversation(conv)) return;
    if (typeof client?.pinConversationMessage !== 'function'
        || typeof client?.unpinConversationMessage !== 'function') {
      setThreadActionStatus('pinFailed');
      return;
    }
    const wasPinned = isMessagePinned(convId, msg.id);
    const epoch = state.sessionEpoch;
    pinningMessageIds.add(msg.id);
    setThreadActionStatus(null);
    try {
      if (wasPinned) await client.unpinConversationMessage(convId, msg.id);
      else await client.pinConversationMessage(convId, msg.id);
      if (epoch !== state.sessionEpoch) return;
      applyPinChange(convId, msg.id, !wasPinned, msg);
      if (convId === state.activeConversationId) {
        renderPinnedBanner();
        renderMessages({ preserveScroll: true });
        focusMessageMenuTrigger(msg.id);
        void loadConversationPins(convId);
      }
    } catch (error) {
      if (epoch !== state.sessionEpoch || handleChatError(error) || convId !== state.activeConversationId) return;
      const code = error instanceof SocialApiError ? error.payload?.error?.code : null;
      if (code === 'PIN_LIMIT') setThreadActionStatus('pinLimit');
      else if (code === 'NOT_ADMIN') setThreadActionStatus('pinNotAdmin');
      else setThreadActionStatus('pinFailed');
    } finally {
      if (epoch === state.sessionEpoch) {
        pinningMessageIds.delete(msg.id);
        if (convId === state.activeConversationId) syncPinMenuButtons();
      }
    }
  }

  async function jumpToPinnedMessage(convId, pin, unavailable = 'pinnedMessageUnavailable') {
    if (!convId || convId !== state.activeConversationId || !pin) return;
    const messageId = pinMessageIdOf(pin);
    if (!messageId) return;
    const findRow = () => [...(els.messagesList?.children || [])]
      .find((row) => row.dataset?.messageId === messageId) || null;
    let row = findRow();
    for (let page = 0; !row && page < 4 && state.activeConversationId === convId; page += 1) {
      if (threadLoads.has(convId) || !hasOlderByConv.get(convId)) break;
      const cursor = nextBeforeSeqByConv.get(convId);
      if (!Number.isFinite(cursor)) break;
      const loaded = await loadThreadMessages(convId, { beforeSeq: cursor });
      if (!loaded || state.activeConversationId !== convId) return;
      row = findRow();
    }
    if (!row) {
      setThreadActionStatus(unavailable);
      return;
    }
    row.tabIndex = -1;
    row.focus?.({ preventScroll: true });
    row.scrollIntoView?.({ block: 'center' });
  }

  async function activatePinnedBanner() {
    const convId = state.activeConversationId;
    if (!convId) return;
    const pins = pinsByConv.get(convId) || [];
    if (!pins.length) return;
    let index = pinIndexByConv.get(convId) || 0;
    if (!Number.isInteger(index) || index < 0 || index >= pins.length) index = 0;
    const pin = pins[index];
    if (pins.length > 1) {
      pinIndexByConv.set(convId, (index + 1) % pins.length);
      renderPinnedBanner();
    }
    await jumpToPinnedMessage(convId, pin);
  }

  function clear() {
    pinsByConv.clear();
    pinIndexByConv.clear();
    pinLoadSeqByConv.clear();
    pinningMessageIds.clear();
    setThreadActionStatus(null);
    renderPinnedBanner();
  }

  els.pinnedBanner?.addEventListener('click', () => void activatePinnedBanner());

  return {
    previews(id) {
      return (pinsByConv.get(id) || []).map(pin => ({
        messageId: pinMessageIdOf(pin), text: pinnedPreview(id, pin),
      }));
    },
    hasLoaded: (convId) => Boolean(convId && pinsByConv.has(convId)),
    canPinInConversation, isMessagePinned, pinningMessageIds, togglePinMessage,
    renderPinnedBanner, applyPinUpdated, jumpToPinnedMessage, setThreadActionStatus, loadConversationPins, clear,
    translate() { if (threadActionStatusKey) setThreadActionStatus(threadActionStatusKey); },
  };
}
