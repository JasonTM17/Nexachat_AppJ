import { assessSafety } from '../domain/safety.js';
import { parseShared, isStructuredWireToken } from '../domain/shared-content.js';
import { messageTimeline, createMessageTimeDisclosure } from './message-time.js';
import { isEncryptedConversation, isEncryptedMessage, normalizeReactions, sameValue } from '../domain/messages.js';
import { attachmentMediaKind, isRedundantAttachmentFilename, stickerAssetPath } from '../domain/attachments.js';
import { buildReceiptDescriptor } from '../domain/receipts.js';
import { bindReactionTray, dismissReactions } from '../../reaction-tray.js';
import { symbol, svgNamespace } from '../people/group-info-copy.js';

export function createThreadView({
  pins, starMessage, avatarNodeFor, onCallBack,
  doc, els, tr, el, getState, presenter, history, media, threadLoads, failedHistory,
  readReceiptByConv, deliveredReceiptByConv, submitting, openConversation,
  startReply, startEdit, toggleReaction, recallMessage,
}) {
  const { canPinInConversation, isMessagePinned, pinningMessageIds, togglePinMessage } = pins;
  const { humanizeSharedText, formatCallSystemText, describeCallSystemMessage } = presenter;
  const displayNameFor = (userId, fallback) => (
    typeof presenter.displayNameFor === 'function'
      ? presenter.displayNameFor(userId, fallback)
      : fallback
  );
  const { messagesByConv, hasOlderByConv } = history;
  const { buildAttachmentView, buildLocationView } = media;
  const disclosure = createMessageTimeDisclosure({ doc, el });
  let paintedMessages = null;
  const renderedThreads = new Set();
  // Row elements of the painted thread keyed by message id, so reaction, edit
  // and recall events can patch a single row instead of rebuilding the list.
  let rowCache = new Map();
  let rowCacheConvId = null;
  let openOptionsMessageId = null;
  let activeOptions = null;

  // Measure the visible scroll pane, not the row's position in the history.
  // The last visible item may still have hundreds of messages below it.
  function placeOptions(options) {
    const pane = els.messagesScroll;
    if (!options?.open || !options.isConnected || !pane?.getBoundingClientRect) return;
    const trigger = options.querySelector('.chat-msg-more').getBoundingClientRect();
    const row = options.parentElement;
    const box = row.getBoundingClientRect();
    const frame = pane.getBoundingClientRect();
    if (!frame.height || !frame.width) return;
    if (trigger.bottom <= frame.top || trigger.top >= frame.bottom) {
      closeMessageOptions(options);
      return;
    }
    const popup = options.querySelector('.chat-msg-actions');
    const margin = 6;
    const left = frame.left + margin;
    const right = frame.left + pane.clientWidth - margin;
    const top = frame.top + margin;
    const bottom = frame.top + pane.clientHeight - margin;
    const alignEnd = row.classList.contains('is-own');
    const offset = alignEnd ? trigger.left - margin - popup.offsetWidth : trigger.right + margin;
    const beside = offset >= left && offset + popup.offsetWidth <= right;
    const x = beside ? offset : Math.max(left, Math.min(right - popup.offsetWidth, alignEnd
      ? trigger.right - popup.offsetWidth : trigger.left));
    const above = trigger.top - top - margin;
    const below = bottom - trigger.bottom - margin;
    const maxHeight = beside || Math.max(above, below) < 96 ? bottom - top : Math.max(above, below);
    popup.style.maxHeight = Math.max(0, maxHeight) + 'px';
    const y = !beside && above > below ? trigger.top - margin - popup.offsetHeight
      : beside ? trigger.top : trigger.bottom + margin;
    popup.style.left = (x - box.left) + 'px';
    popup.style.top = (Math.max(top, Math.min(bottom - popup.offsetHeight, y)) - box.top) + 'px';
    popup.style.visibility = 'visible';
    activeOptions = options;
  }
  let repositionRaf = null;
  const cancelReposition = () => {
    if (repositionRaf !== null) {
      doc?.defaultView?.cancelAnimationFrame?.(repositionRaf);
      repositionRaf = null;
    }
  };
  const reposition = () => {
    if (!activeOptions) return;
    const raf = doc?.defaultView?.requestAnimationFrame;
    if (typeof raf !== 'function') {
      placeOptions(activeOptions);
      return;
    }
    if (repositionRaf !== null) return;
    repositionRaf = raf(() => {
      repositionRaf = null;
      if (activeOptions) placeOptions(activeOptions);
    });
  };
  els.messagesScroll?.addEventListener('scroll', reposition, { passive: true });
  doc?.defaultView?.addEventListener('resize', reposition);

  function stickerView(shared, quoted = false) {
    const wrap = el('span', quoted ? 'chat-quote-snippet' : 'chat-msg-text', tr('stickerPlaceholder'));
    const path = stickerAssetPath(shared);
    if (!path) return wrap;
    const image = el('img', 'chat-msg-sticker');
    image.alt = `${tr('stickerPlaceholder')} ${shared.stickerId}`;
    image.width = image.height = quoted ? 48 : 160;
    image.loading = 'lazy';
    image.addEventListener('error', () => { wrap.textContent = tr('stickerPlaceholder'); });
    image.src = path;
    wrap.replaceChildren(image);
    return wrap;
  }

  function quotePreview(reply) {
    const label = (key) => el('span', 'chat-quote-snippet', tr(key));
    if (reply.deleted || reply.deletedAt) return label('recalledMessage');
    if (reply.encrypted || isEncryptedMessage(reply)) return label('encryptedShort');
    // ReplyRefResponse has content; older previews used contentSnippet.
    const raw = reply.content === undefined ? reply.contentSnippet : reply.content;
    const text = typeof raw === 'string' ? raw.trim() : '';
    if (text) {
      const shared = parseShared(text);
      if (shared?.kind === 'sticker') return stickerView(shared, true);
      return el('span', 'chat-quote-snippet', humanizeSharedText(text));
    }
    if (reply.type === 'IMAGE') return label('photoLabel');
    if (reply.type === 'VIDEO') return label('videoLabel');
    if (reply.type === 'AUDIO') return label('audioLabel');
    return label('attachmentLabel');
  }

  function closeMessageOptions(opt) {
    if (!opt) return;
    if (opt === activeOptions) {
      activeOptions = null;
      cancelReposition();
    }
    opt.open = false;
  }

  doc?.addEventListener?.('click', (event) => {
    if (openOptionsMessageId && !event.target?.closest?.('.chat-msg-options')) {
      closeReaction();
      for (const opt of els.messagesList?.querySelectorAll?.('.chat-msg-options') || []) {
        if (opt.open) closeMessageOptions(opt);
      }
    }
  });

  function buildCallIcon(isVideo) {
    if (typeof doc?.createElementNS !== 'function') {
      const fallback = el('span', 'chat-call-card-glyph', isVideo ? '▶' : '☎');
      fallback.setAttribute('aria-hidden', 'true');
      return fallback;
    }
    return symbol(doc, isVideo ? 'video' : 'audio');
  }

  function buildCallStatusGlyph(outcome, direction) {
    if (typeof doc?.createElementNS !== 'function') return null;
    const ns = svgNamespace();
    const svg = doc.createElementNS(ns, 'svg');
    for (const [k, v] of Object.entries({
      viewBox: '0 0 16 16', 'aria-hidden': 'true', fill: 'none', stroke: 'currentColor',
      'stroke-width': '2', 'stroke-linecap': 'round', 'stroke-linejoin': 'round',
      class: 'chat-call-card-status-svg',
    })) svg.setAttribute(k, v);
    const p = doc.createElementNS(ns, 'path');
    if (outcome === 'missed') {
      p.setAttribute('d', 'M3 4l5 5 5-5M13 9V4H8');
    } else if (outcome === 'declined' || outcome === 'busy') {
      p.setAttribute('d', 'M4 4l8 8M12 4l-8 8');
    } else if (outcome === 'cancelled') {
      p.setAttribute('d', 'M4 8h8');
    } else if (outcome === 'failed') {
      p.setAttribute('d', 'M8 3.5v5.5M8 12v.5');
    } else if (direction === 'outgoing') {
      p.setAttribute('d', 'M4 12L12 4M7 4h5v5');
    } else if (direction === 'incoming') {
      p.setAttribute('d', 'M12 4L4 12M4 7v5h5');
    } else {
      p.setAttribute('d', 'M3.5 8.5l3 3 6-6');
    }
    svg.append(p);
    return svg;
  }

  function buildCallSystemRow(msg, conv, account) {
    const isGroup = String(conv?.type || '').toUpperCase() === 'GROUP';
    const isOwn = Boolean(account && msg.senderId === account.id);
    const info = typeof describeCallSystemMessage === 'function'
      ? describeCallSystemMessage(msg.content || '', { isOwn, isGroup })
      : null;
    if (!info) {
      const sysRow = el('div', 'chat-msg-system', formatCallSystemText(msg.content || ''));
      sysRow.dataset.messageId = msg.id;
      return sysRow;
    }
    const card = el('div', `chat-msg-system chat-msg-call is-${info.outcome} is-${info.media} is-${info.direction}`);
    card.dataset.messageId = msg.id;
    card.dataset.callOutcome = info.outcome;
    card.dataset.callMedia = info.media;
    card.dataset.callDirection = info.direction;
    card.setAttribute('role', 'group');
    const summaryText = info.statusLabel
      ? `${info.label} · ${info.statusLabel}`
      : (info.durationLabel ? `${info.label} · ${tr('callDurationMeta', { duration: info.durationLabel })}` : info.label);
    card.setAttribute('aria-label', summaryText);

    const badge = el('span', 'chat-call-card-icon');
    badge.setAttribute('aria-hidden', 'true');
    badge.append(buildCallIcon(info.isVideo));
    const statusGlyph = buildCallStatusGlyph(info.outcome, info.direction);
    if (statusGlyph) {
      const pip = el('span', 'chat-call-card-pip');
      pip.append(statusGlyph);
      badge.append(pip);
    }

    const body = el('div', 'chat-call-card-body');
    body.append(el('span', 'chat-call-card-title', info.label));
    const metaText = info.statusLabel
      || (info.durationLabel ? tr('callDurationMeta', { duration: info.durationLabel }) : '');
    if (metaText) {
      const meta = el('span', 'chat-call-card-meta');
      const dot = el('span', 'chat-call-card-dot');
      dot.setAttribute('aria-hidden', 'true');
      meta.append(dot, el('span', 'chat-call-card-meta-text', metaText));
      body.append(meta);
    }
    card.append(badge, body);

    if (typeof onCallBack === 'function' && conv && (isGroup || !isEncryptedConversation(conv))) {
      const btn = el('button', 'chat-call-card-action');
      btn.type = 'button';
      btn.dataset.chatAction = 'call-back';
      btn.setAttribute('aria-label', `${tr('callBack')} · ${summaryText}`);
      if (typeof doc?.createElementNS === 'function') {
        const actionIcon = buildCallIcon(info.isVideo);
        actionIcon.classList?.add?.('chat-call-card-action-icon');
        btn.append(actionIcon);
      }
      btn.append(el('span', '', tr('callBack')));
      btn.addEventListener('click', () => {
        onCallBack(conv, info.isVideo);
      });
      card.append(btn);
    }
    return card;
  }

  function emptyThreadState() {
    const empty = el('div', 'chat-empty-state');
    empty.setAttribute('role', 'status');
    const icon = el('span', 'chat-empty-icon');
    icon.setAttribute('aria-hidden', 'true');
    empty.append(
      icon,
      el('p', 'chat-empty-title', tr('noMessagesTitle')),
      el('p', 'chat-empty-subtitle', tr('noMessagesSubtitle')),
    );
    return empty;
  }

  function receiptTextFor(conv, msgSeq, convReadSeq, convDeliveredSeq) {
    const { account } = getState();
    const descriptor = buildReceiptDescriptor({
      conv,
      accountId: account?.id,
      msgSeq,
      convReadSeq,
      convDeliveredSeq,
      memberFallback: tr('memberFallback'),
      nameFor: displayNameFor,
    });
    return descriptor ? tr(descriptor.key, descriptor.vars) : '';
  }

  function updateLastOwnReceiptInPlace(convId) {
    const { activeConversationId, account, conv } = getState();
    if (!els.messagesList || convId !== activeConversationId) return;
    const msgs = messagesByConv.get(convId) || [];
    const lastOwnMsg = [...msgs].reverse().find((m) => account && m.senderId === account.id && Number.isFinite(m.seq));
    if (!lastOwnMsg) return;
    const row = Array.from(els.messagesList.children || []).find((item) => item.dataset?.messageId === lastOwnMsg.id);
    const receiptEl = row?.querySelector?.('.chat-msg-receipt');
    if (!receiptEl) {
      renderMessages({ preserveScroll: true });
      return;
    }
    const convReadSeq = Math.max(readReceiptByConv.get(convId) || 0);
    const convDeliveredSeq = Math.max(deliveredReceiptByConv.get(convId) || 0);
    const text = receiptTextFor(conv, lastOwnMsg.seq, convReadSeq, convDeliveredSeq);
    receiptEl.textContent = text;
    receiptEl.setAttribute('title', text);
  }

  // Remember which message control had keyboard focus before a full
  // re-render replaces the list, then restore that exact control afterwards.
  function captureThreadFocus() {
    const active = doc?.activeElement;
    if (!active || typeof active.closest !== 'function' || !els.messagesList) return null;
    const historyRetry = active.closest('.chat-history-retry');
    if (historyRetry && els.messagesList.contains?.(historyRetry)) {
      return { type: 'history-retry' };
    }
    const callAction = active.closest('.chat-call-card-action');
    if (callAction) {
      const sysRow = callAction.closest('.chat-msg-system');
      if (sysRow?.dataset?.messageId && els.messagesList.contains?.(sysRow)) {
        return { type: 'call-card-action', messageId: sysRow.dataset.messageId };
      }
    }
    const row = active.closest('.chat-msg-row');
    const messageId = row?.dataset?.messageId;
    const rows = Array.from(els.messagesList.querySelectorAll?.('.chat-msg-row') || []);
    if (!row || !messageId || !rows.includes(row)) return null;
    const rowIndex = rows.indexOf(row);
    const indexWithin = (selector, node) => Math.max(0, Array.from(row.querySelectorAll?.(selector) || []).indexOf(node));
    const reactionPill = active.closest('.chat-reaction-pill');
    if (reactionPill) {
      return { messageId, rowIndex, type: 'reaction', emoji: reactionPill.dataset?.emoji || '' };
    }
    if (active.closest('.chat-msg-options summary')) return { messageId, rowIndex, type: 'menu-trigger' };
    const action = active.closest('.chat-msg-actions button');
    if (action) {
      return { messageId, rowIndex, type: 'menu-action', action: action.dataset?.chatAction || '' };
    }
    const attErrorBtn = active.closest('.chat-attachment-error button');
    if (attErrorBtn) {
      return { messageId, rowIndex, type: 'attachment-error', index: indexWithin('.chat-attachment-error button', attErrorBtn) };
    }
    const imageTrigger = active.closest('.chat-image-trigger');
    if (imageTrigger) {
      return { messageId, rowIndex, type: 'image-trigger', index: indexWithin('.chat-image-trigger', imageTrigger) };
    }
    const fileDownload = active.closest('.chat-file-download');
    if (fileDownload) {
      return { messageId, rowIndex, type: 'file-download', index: indexWithin('.chat-file-download', fileDownload) };
    }
    const audioEl = active.closest('.chat-msg-audio');
    if (audioEl) {
      return { messageId, rowIndex, type: 'audio', index: indexWithin('.chat-msg-audio', audioEl) };
    }
    const videoEl = active.closest('.chat-msg-video');
    if (videoEl) {
      return { messageId, rowIndex, type: 'video', index: indexWithin('.chat-msg-video', videoEl) };
    }
    const locationOpen = active.closest('.chat-location-open');
    if (locationOpen) {
      return { messageId, rowIndex, type: 'location-open', index: indexWithin('.chat-location-open', locationOpen) };
    }
    if (active.closest('.chat-msg-bubble')) return { messageId, rowIndex, type: 'bubble' };
    if (active.closest('.reaction-picker-tray')) return { messageId, rowIndex, type: 'bubble' };
    return null;
  }

  function restoreThreadFocus(token) {
    if (!token || !els.messagesList) return;
    if (token.type === 'history-retry') {
      const retry = els.messagesList.querySelector?.('.chat-history-retry') || null;
      const target = retry || els.messageInput || null;
      if (target && typeof target.focus === 'function') target.focus({ preventScroll: true });
      return;
    }
    if (token.type === 'call-card-action') {
      const sysRows = Array.from(els.messagesList.querySelectorAll?.('.chat-msg-system') || []);
      const sysRow = sysRows.find((node) => node.dataset?.messageId === token.messageId);
      const target = sysRow?.querySelector?.('.chat-call-card-action') || els.messageInput || null;
      if (target && typeof target.focus === 'function') target.focus({ preventScroll: true });
      return;
    }
    const rows = Array.from(els.messagesList.querySelectorAll?.('.chat-msg-row') || []);
    const row = rows.find((node) => node.dataset?.messageId === token.messageId);
    const pickIndexed = (selector, idx = 0) => {
      const items = Array.from(row.querySelectorAll?.(selector) || []);
      return items[idx] || items[0] || null;
    };
    let target = null;
    if (row) {
      if (token.type === 'reaction') {
        target = Array.from(row.querySelectorAll?.('.chat-reaction-pill') || [])
          .find((pill) => (pill.dataset?.emoji || '') === token.emoji) || null;
      } else if (token.type === 'menu-trigger') {
        target = row.querySelector?.('.chat-msg-more') || null;
      } else if (token.type === 'menu-action' && token.action) {
        target = Array.from(row.querySelectorAll?.('.chat-msg-action') || [])
          .find((button) => button.dataset?.chatAction === token.action) || null;
      } else if (token.type === 'image-trigger') {
        target = pickIndexed('.chat-image-trigger', token.index);
      } else if (token.type === 'attachment-error') {
        target = pickIndexed('.chat-attachment-error button', token.index)
          || pickIndexed('.chat-image-trigger, .chat-msg-audio, .chat-msg-video', token.index);
      } else if (token.type === 'file-download') {
        target = pickIndexed('.chat-file-download', token.index);
      } else if (token.type === 'audio') {
        target = pickIndexed('.chat-msg-audio', token.index);
      } else if (token.type === 'video') {
        target = pickIndexed('.chat-msg-video', token.index);
      } else if (token.type === 'location-open') {
        target = pickIndexed('.chat-location-open', token.index);
      }
    }
    if (!target) {
      const fallbackRow = row || rows[Math.max(0, Math.min(rows.length - 1, Number.isInteger(token.rowIndex) ? token.rowIndex : 0))];
      if (fallbackRow) {
        const bubble = fallbackRow.querySelector?.('.chat-msg-bubble');
        const focusableBubble = bubble && (bubble.tabIndex >= 0 || bubble.getAttribute?.('tabindex') === '0')
          ? bubble : null;
        target = focusableBubble || fallbackRow.querySelector?.('.chat-msg-more') || null;
      }
    }
    if (!target) return;
    const options = target.closest?.('.chat-msg-options');
    if (options?.open) {
      activeOptions = options;
      placeOptions(options);
    }
    if (typeof target.focus === 'function') target.focus({ preventScroll: true });
  }

  function insertAfter(parent, node, ref) {
    if (!parent) return;
    const children = parent.children || [];
    let index = -1;
    for (let i = 0; i < children.length; i += 1) {
      if (children[i] === ref) { index = i; break; }
    }
    parent.insertBefore(node, index >= 0 ? (children[index + 1] || null) : null);
  }

  function rowIsLive(row) {
    return Boolean(row && els.messagesList && row.parentElement === els.messagesList);
  }

  function buildQuoteNode(reply) {
    const quote = el('div', 'chat-msg-quote');
    const replyAuthor = reply.senderId
      ? displayNameFor(reply.senderId, reply.senderDisplayName || '')
      : (reply.senderDisplayName || '');
    quote.append(el('span', 'chat-quote-author', replyAuthor || 'NexaChat'));
    quote.append(quotePreview(reply));
    return quote;
  }

  function buildBubble(msg) {
    const bubble = el('div', 'chat-msg-bubble');
    if (msg.optimistic) bubble.classList.add('is-optimistic');
    if (msg.deletedAt) bubble.classList.add('is-recalled');
    if (msg.deletedAt) {
      bubble.append(el('p', 'chat-msg-text is-muted', tr('recalledMessage')));
    } else if (isEncryptedMessage(msg)) {
      bubble.append(el('p', 'chat-msg-text is-muted', tr('encryptedShort')));
    } else {
      const hideRedundantText = isRedundantAttachmentFilename(msg);
      const hasVisibleContent = Boolean(msg.content && !hideRedundantText);
      if (hasVisibleContent) {
        const shared = parseShared(msg.content);
        if (shared && shared.kind === 'location') {
          bubble.append(buildLocationView(shared));
        } else if (shared && shared.kind === 'sticker') {
          const sticker = stickerView(shared);
          if (!msg.replyTo && !msg.attachments?.length && sticker.children.length) {
            bubble.classList.add('is-media-only');
          }
          bubble.append(sticker);
        } else if (shared && shared.kind === 'contact') {
          const contactCard = el('div', 'chat-msg-contact');
          contactCard.append(el('p', 'chat-msg-text', `${tr('contactPrefix')}${shared.displayName}`));
          contactCard.append(el('span', 'chat-msg-contact-phone', shared.phone));
          bubble.append(contactCard);
        } else if (shared) {
          bubble.append(el('p', 'chat-msg-text', humanizeSharedText(msg.content)));
        } else {
          bubble.append(el('p', 'chat-msg-text', msg.content));
          if (msg.type === 'TEXT') {
            const warning = assessSafety(msg.content, tr('safetyLocale'));
            if (warning) bubble.append(el('p', 'chat-safety', warning.advice));
          }
        }
      }
      if (Array.isArray(msg.attachments) && msg.attachments.length > 0) {
        const visualOnly = !msg.replyTo && !hasVisibleContent
          && msg.attachments.every((a) => {
            const k = attachmentMediaKind(a);
            return k === 'IMAGE' || k === 'VIDEO';
          });
        if (visualOnly) bubble.classList.add('is-media-only');
        const imageAtts = msg.attachments.filter((a) => attachmentMediaKind(a) === 'IMAGE');
        if (imageAtts.length >= 2) {
          const grid = el('div', 'chat-msg-media-grid');
          for (const att of imageAtts) {
            grid.append(buildAttachmentView(att));
          }
          bubble.append(grid);
          for (const att of msg.attachments) {
            if (attachmentMediaKind(att) !== 'IMAGE') {
              bubble.append(buildAttachmentView(att));
            }
          }
        } else {
          for (const att of msg.attachments) {
            bubble.append(buildAttachmentView(att));
          }
        }
      }
      if (msg.optimistic && msg.uploadingAttachment) {
        const pending = el('div', 'chat-msg-uploading');
        pending.setAttribute('role', 'status');
        const spinner = el('span', 'chat-msg-uploading-spinner');
        spinner.setAttribute('aria-hidden', 'true');
        const fileName = typeof msg.uploadingAttachment.name === 'string'
          ? msg.uploadingAttachment.name.trim() : '';
        pending.append(spinner, el('span', 'chat-msg-uploading-name',
          fileName ? tr('uploadingFile', { name: fileName }) : tr('uploadingAttachment')));
        bubble.setAttribute('aria-busy', 'true');
        bubble.append(pending);
      }
    }
    return bubble;
  }

  function freshMessage(anchoredConvId, fallback) {
    const list = messagesByConv.get(anchoredConvId);
    return list?.find((m) => m.id === fallback.id) || fallback;
  }

  function buildReactionStrip(msg, conv, account, anchoredConvId) {
    const reactions = normalizeReactions(msg.reactions, account?.id);
    const canReact = !msg.deletedAt && !msg.optimistic && !isEncryptedConversation(conv);
    if (!(reactions.length > 0 && canReact)) return null;
    const tray = el('div', 'chat-reactions-bar');
    for (const r of reactions) {
      const pill = el('button', `chat-reaction-pill ${r.byMe ? 'is-mine' : ''}`);
      const label = el('span');
      label.append(el('span', '', r.emoji), el('span', '', String(r.count)));
      pill.append(label);
      pill.type = 'button';
      pill.dataset.emoji = r.emoji;
      pill.setAttribute('aria-pressed', String(Boolean(r.byMe)));
      pill.setAttribute('aria-label', `${tr('reactWithEmoji', { emoji: r.emoji })} (${r.count})`);
      pill.addEventListener('click', () => {
        const current = freshMessage(anchoredConvId, msg);
        const activity = normalizeReactions(current.reactions, getState().account?.id).find((x) => x.emoji === r.emoji);
        void toggleReaction(current, r.emoji, activity ? activity.byMe : r.byMe);
      });
      tray.append(pill);
    }
    return tray;
  }

  function captureRowFocus(row) {
    const active = doc?.activeElement;
    if (!active || !row) return null;
    const owner = typeof active.closest === 'function' ? active.closest('.chat-msg-row') : null;
    if (owner !== row) return null;
    return captureThreadFocus();
  }

  function beginRowMutation() {
    const scrollBox = els.messagesScroll || els.messagesList;
    return {
      scrollBox,
      prevScrollTop: scrollBox?.scrollTop || 0,
      prevScrollHeight: scrollBox?.scrollHeight || 0,
    };
  }

  function finishRowMutation(scroll) {
    const { scrollBox, prevScrollTop, prevScrollHeight } = scroll || {};
    if (!scrollBox || typeof scrollBox.scrollTop !== 'number') return;
    const nextHeight = scrollBox.scrollHeight || 0;
    if (nextHeight !== prevScrollHeight) {
      scrollBox.scrollTop = prevScrollTop + Math.max(0, nextHeight - prevScrollHeight);
    }
  }

  function liveThreadContext(convId) {
    const { activeConversationId, account, lang, conv } = getState();
    if (!els.messagesList || !activeConversationId || convId !== activeConversationId) return null;
    if (rowCacheConvId !== activeConversationId) return null;
    const msgs = messagesByConv.get(activeConversationId) || [];
    return { activeConversationId, account, lang, conv, msgs };
  }

  function updateReactionRow(convId, messageId) {
    const ctx = liveThreadContext(convId);
    if (!ctx) return false;
    const entry = rowCache.get(messageId);
    if (!entry || !rowIsLive(entry.row)) return false;
    const msg = ctx.msgs.find((m) => m.id === messageId);
    if (!msg || msg.type === 'SYSTEM' || msg.deletedAt || msg.optimistic) return false;
    const row = entry.row;
    const focusToken = captureRowFocus(row);
    const scroll = beginRowMutation();
    pins.renderPinnedBanner();
    const existing = row.querySelector?.('.chat-reactions-bar') || null;
    const nextTray = buildReactionStrip(msg, ctx.conv, ctx.account, ctx.activeConversationId);
    if (existing) {
      if (nextTray) row.insertBefore(nextTray, existing);
      existing.remove();
    } else if (nextTray) {
      const options = row.querySelector?.('.chat-msg-options');
      if (options) row.insertBefore(nextTray, options);
      else row.append(nextTray);
    }
    entry.msg = msg;
    paintedMessages = ctx.msgs;
    media.evictOldestAttachmentUrls();
    finishRowMutation(scroll);
    restoreThreadFocus(focusToken);
    return true;
  }

  function editEquivalent(previous, next) {
    const strip = (m) => {
      const out = {};
      for (const [key, value] of Object.entries(m || {})) {
        if (key === 'content' || key === 'editedAt' || key === 'updatedAt') continue;
        if ((key === 'optimistic' || key === 'failed') && !value) continue;
        out[key] = value;
      }
      return out;
    };
    return sameValue(strip(previous), strip(next));
  }

  function updateEditedRow(convId, messageId) {
    const ctx = liveThreadContext(convId);
    if (!ctx) return false;
    const entry = rowCache.get(messageId);
    if (!entry || !rowIsLive(entry.row)) return false;
    const msg = ctx.msgs.find((m) => m.id === messageId);
    const prev = entry.msg;
    if (!msg || !prev || msg.type === 'SYSTEM' || msg.id !== prev.id) return false;
    if (!editEquivalent(prev, msg)) return false;
    if (msg.deletedAt || msg.optimistic || isEncryptedMessage(msg) || isEncryptedMessage(prev)) return false;
    if (msg.type !== 'TEXT' || prev.type !== 'TEXT') return false;
    const content = typeof msg.content === 'string' ? msg.content : '';
    const prevContent = typeof prev.content === 'string' ? prev.content : '';
    if (prevContent === content && prev.editedAt === msg.editedAt) {
      // Only non-rendered fields (e.g. updatedAt) changed.
      entry.msg = msg;
      paintedMessages = ctx.msgs;
      return true;
    }
    if (!content || !prevContent) return false;
    if (parseShared(content) || parseShared(prevContent)
      || isStructuredWireToken(content) || isStructuredWireToken(prevContent)) return false;
    if ((msg.attachments?.length || 0) > 0 || (prev.attachments?.length || 0) > 0) return false;
    if (isRedundantAttachmentFilename(msg) || isRedundantAttachmentFilename(prev)) return false;
    const row = entry.row;
    const bubble = row.querySelector?.('.chat-msg-bubble');
    if (!bubble) return false;
    const textEl = bubble.querySelector?.('.chat-msg-text');
    if (!textEl || textEl.classList.contains('is-muted')) return false;
    if (bubble.querySelector?.('.chat-msg-media-grid, .chat-msg-attachment, .chat-msg-sticker, .chat-msg-contact, .chat-msg-uploading')) return false;

    const focusToken = captureRowFocus(row);
    const scroll = beginRowMutation();
    pins.renderPinnedBanner();
    textEl.textContent = content;
    const warning = assessSafety(content, tr('safetyLocale'));
    const existingSafety = bubble.querySelector?.('.chat-safety');
    if (warning) {
      if (existingSafety) existingSafety.textContent = warning.advice;
      else bubble.append(el('p', 'chat-safety', warning.advice));
    } else if (existingSafety) {
      existingSafety.remove();
    }
    let meta = row.querySelector?.('.chat-msg-meta');
    if (msg.editedAt) {
      if (!meta) {
        meta = el('div', 'chat-msg-meta');
        insertAfter(row, meta, bubble);
        disclosure.bind(bubble, meta, entry.stamp || {});
      }
      if (!meta.querySelector?.('.chat-msg-edited')) {
        const marker = el('span', 'chat-msg-edited', tr('editedTag'));
        const time = meta.querySelector?.('.chat-msg-time');
        const ref = time ? (meta.children?.[1] || null) : (meta.children?.[0] || null);
        meta.insertBefore(marker, ref);
      }
    } else if (meta) {
      meta.querySelector?.('.chat-msg-edited')?.remove();
    }
    entry.msg = msg;
    paintedMessages = ctx.msgs;
    media.evictOldestAttachmentUrls();
    finishRowMutation(scroll);
    restoreThreadFocus(focusToken);
    return true;
  }

  function replaceRecalledRow(convId, messageId) {
    const ctx = liveThreadContext(convId);
    if (!ctx) return false;
    const { activeConversationId, account, conv, msgs } = ctx;
    const msg = msgs.find((m) => m.id === messageId) || null;
    if (msg && (msg.type === 'SYSTEM' || !msg.deletedAt)) return false;
    const quoting = msgs.filter((m) => m.id !== messageId && m.replyTo?.id === messageId && m.type !== 'SYSTEM');
    const target = msg ? rowCache.get(messageId) : null;
    if (msg && (!target || !rowIsLive(target.row))) return false;
    if (msg && !target.row.querySelector?.('.chat-msg-bubble')) return false;
    const quoteEntries = [];
    for (const q of quoting) {
      const qe = rowCache.get(q.id);
      if (!qe || !rowIsLive(qe.row)) return false;
      quoteEntries.push([q, qe]);
    }
    if (!msg && !quoting.length) return true;

    const focusToken = target ? captureRowFocus(target.row) : null;
    const scroll = beginRowMutation();
    pins.renderPinnedBanner();
    if (target) {
      const row = target.row;
      if (activeOptions && activeOptions.closest?.('.chat-msg-row') === row) {
        activeOptions = null;
        cancelReposition();
      }
      for (const opt of [...(row.querySelectorAll?.('.chat-msg-options') || [])]) {
        if (opt.open) closeMessageOptions(opt);
      }
      if (openOptionsMessageId === messageId) openOptionsMessageId = null;
      dismissReactions(doc, row);
      disclosure.close();
      const oldQuote = row.querySelector?.('.chat-msg-quote');
      const oldBubble = row.querySelector?.('.chat-msg-bubble');
      const oldMeta = row.querySelector?.('.chat-msg-meta');
      const oldTray = row.querySelector?.('.chat-reactions-bar');
      const bubble = buildBubble(msg);
      const meta = el('div', 'chat-msg-meta');
      disclosure.bind(bubble, meta, target.stamp || {});
      if (msg.editedAt && !msg.deletedAt) {
        meta.append(el('span', 'chat-msg-edited', tr('editedTag')));
      }
      const own = Boolean(account && msg.senderId === account.id);
      const lastOwnMsg = [...msgs].reverse().find((m) => account && m.senderId === account.id && Number.isFinite(m.seq));
      if (own && lastOwnMsg && lastOwnMsg.id === msg.id && Number.isFinite(msg.seq)) {
        const text = receiptTextFor(
          conv, msg.seq,
          Math.max(readReceiptByConv.get(activeConversationId) || 0),
          Math.max(deliveredReceiptByConv.get(activeConversationId) || 0),
        );
        if (text) {
          const receipt = el('span', 'chat-msg-receipt', text);
          receipt.setAttribute('title', text);
          meta.append(receipt);
        }
      }
      row.insertBefore(bubble, oldBubble);
      oldBubble.remove();
      oldQuote?.remove();
      oldTray?.remove();
      oldMeta?.remove();
      for (const opt of [...(row.querySelectorAll?.('.chat-msg-options') || [])]) opt.remove();
      if (meta.children.length) insertAfter(row, meta, bubble);
      target.msg = msg;
    }
    for (const [q, qe] of quoteEntries) {
      const oldQuote = qe.row.querySelector?.('.chat-msg-quote');
      if (oldQuote) {
        const nextQuote = buildQuoteNode(q.replyTo);
        qe.row.insertBefore(nextQuote, oldQuote);
        oldQuote.remove();
      }
      qe.msg = q;
    }
    paintedMessages = msgs;
    media.evictOldestAttachmentUrls();
    finishRowMutation(scroll);
    restoreThreadFocus(focusToken);
    return true;
  }

  function renderMessages({ preserveScroll = false, incoming = false } = {}) {
    pins.renderPinnedBanner();
    const { activeConversationId, account, lang, conv } = getState();
    if (!els.messagesList || !activeConversationId) return;
    const msgs = messagesByConv.get(activeConversationId) || [];
    // Only append a strictly new peer suffix. Edits, own receipts, reordered
    // pages and UI changes still need the full renderer.
    const offset = paintedMessages?.length || 0;
    const appendOnly = incoming && offset > 0 && msgs.length > offset
      && !failedHistory.has(activeConversationId)
      && paintedMessages.every((m, i) => msgs[i] === m)
      && msgs.slice(offset).every((m) => m.senderId !== account?.id);
    paintedMessages = msgs;

    if (els.loadOlderBtn) {
      els.loadOlderBtn.hidden = !hasOlderByConv.get(activeConversationId);
    }

    const scrollBox = els.messagesScroll || els.messagesList;
    const prevScrollHeight = scrollBox.scrollHeight || 0;
    const prevScrollTop = scrollBox.scrollTop || 0;
    const clientHeight = scrollBox.clientHeight || 0;
    const wasNearBottom = clientHeight === 0 || (prevScrollHeight - prevScrollTop - clientHeight) < 80;
    const firstPaint = !renderedThreads.has(activeConversationId);
    renderedThreads.add(activeConversationId);

    const focusToken = !appendOnly ? captureThreadFocus() : null;
    if (!appendOnly) {
      dismissReactions(doc, els.messagesList);
      disclosure.close();
      activeOptions = null;
      media.beginRender();
    }
    const nodes = [];
    if (failedHistory.has(activeConversationId)) {
      const convId = activeConversationId;
      const retry = el('button', 'button button-secondary chat-load-older chat-history-retry', tr('retryHistory'));
      retry.type = 'button';
      retry.addEventListener('click', () => {
        if (getState().activeConversationId === convId && !threadLoads.has(convId)) void openConversation(convId);
      });
      nodes.push(el('p', 'status-message', tr('historyError')), retry);
    }
    if (!msgs.length) {
      els.messagesList.replaceChildren(...nodes);
      rowCache = new Map();
      rowCacheConvId = activeConversationId;
      media.evictOldestAttachmentUrls();
      if (!failedHistory.has(activeConversationId)) {
        els.messagesList.append(emptyThreadState());
      }
      if (focusToken?.type === 'history-retry') {
        restoreThreadFocus(focusToken);
      } else if (focusToken) {
        els.messageInput?.focus?.();
      }
      return;
    }

    const lastOwnMsg = [...msgs].reverse().find((m) => account && m.senderId === account.id && Number.isFinite(m.seq));
    const convReadSeq = Math.max(readReceiptByConv.get(activeConversationId) || 0);
    const convDeliveredSeq = Math.max(deliveredReceiptByConv.get(activeConversationId) || 0);
    const composingLocked = submitting.has(activeConversationId);
    const start = appendOnly ? offset : 0;
    const timestampFor = messageTimeline(lang, msgs, start, el);
    const members = conv?.type === 'GROUP'
      ? new Map((conv.members || []).map(member => [member.userId, member])) : null;
    const nextRows = appendOnly ? rowCache : new Map();

    for (let i = start; i < msgs.length; i++) {
      const msg = msgs[i];
      const stamp = timestampFor(msg);
      if (stamp.marker) nodes.push(stamp.marker);
      if (msg.type === 'SYSTEM') {
        nodes.push(buildCallSystemRow(msg, conv, account));
        continue;
      }

      const own = Boolean(account && msg.senderId === account.id);
      const row = el('article', `chat-msg-row ${own ? 'is-own' : 'is-peer'}`);
      row.dataset.messageId = msg.id;

      const previous = msgs[i - 1];
      const follows = stamp.adjacent && !stamp.marker && !msg.replyTo && msg.senderId && msg.senderId === previous?.senderId
        && previous.type !== 'SYSTEM';
      if (follows) row.classList.add('is-continuation');

      if (!own && conv?.type === 'DIRECT') {
        row.classList.add('is-direct-peer');
        // Move the existing avatar to the last bubble of the run on live append.
        const previousRow = follows && (nodes.at(-1) || els.messagesList.lastElementChild);
        const existing = previousRow?.querySelector?.('.chat-msg-avatar');
        const target = presenter.conversationAvatarTarget(conv);
        row.append(existing || avatarNodeFor({
          displayName: target.displayName
            || displayNameFor(msg.senderId, msg.senderDisplayName),
          avatarUrl: target.avatarUrl || msg.senderAvatarUrl,
        }, 'chat-msg-avatar'));
      }

      if (!own && members) {
        row.classList.add('is-group');
        if (!follows) {
          const member = members.get(msg.senderId);
          const baseName = member?.displayName || msg.senderDisplayName || tr('memberFallback');
          const displayName = displayNameFor(msg.senderId, baseName) || baseName;
          const avatarUrl = member?.avatarUrl || msg.senderAvatarUrl;
          row.append(avatarNodeFor({ displayName, avatarUrl }, 'chat-msg-avatar'));
          row.append(el('span', 'chat-msg-sender', displayName));
        }
      }

      if (!msg.deletedAt && !isEncryptedMessage(msg) && msg.replyTo) {
        row.append(buildQuoteNode(msg.replyTo));
      }
      const bubble = buildBubble(msg);

      const meta = el('div', 'chat-msg-meta');
      disclosure.bind(bubble, meta, stamp);
      if (msg.editedAt && !msg.deletedAt) {
        meta.append(el('span', 'chat-msg-edited', tr('editedTag')));
      }
      if (own && lastOwnMsg && lastOwnMsg.id === msg.id && Number.isFinite(msg.seq)) {
        const text = receiptTextFor(conv, msg.seq, convReadSeq, convDeliveredSeq);
        if (text) {
          const receipt = el('span', 'chat-msg-receipt', text);
          receipt.setAttribute('title', text);
          meta.append(receipt);
        }
      }
      row.append(bubble);
      if (meta.children.length) row.append(meta);

      const tray = buildReactionStrip(msg, conv, account, activeConversationId);
      if (tray) row.append(tray);
      const canReact = !msg.deletedAt && !msg.optimistic && !isEncryptedConversation(conv);

      if (canReact) {
        bindReactionTray({
          doc, anchor: bubble, host: row, pane: els.messagesScroll, language: () => lang,
          enabled: () => !openOptionsMessageId && getState().activeConversationId === activeConversationId,
          reactions: () => normalizeReactions(freshMessage(activeConversationId, msg).reactions, getState().account?.id),
          choose: (emoji) => {
            const current = freshMessage(activeConversationId, msg);
            const activity = normalizeReactions(current.reactions, getState().account?.id).find((x) => x.emoji === emoji);
            void toggleReaction(current, emoji, Boolean(activity?.byMe));
          },
        });
        const options = el('details', 'chat-msg-options');
        const trigger = el('summary', 'chat-msg-more', '•••');
        trigger.setAttribute('aria-label', tr('messageActions'));
        trigger.title = tr('messageActions');
        options.open = openOptionsMessageId === msg.id;
        const actions = el('div', 'chat-msg-actions');
        if (stamp.iso) {
          const sentAt = el('time', 'chat-action-time', stamp.label);
          sentAt.dateTime = stamp.iso;
          actions.append(sentAt);
        }
        options.append(trigger, actions);
        options.addEventListener('toggle', () => {
          if (!options.isConnected) return;
          if (!options.open) {
            if (activeOptions === options) activeOptions = null;
            if (openOptionsMessageId === msg.id) openOptionsMessageId = null;
            return;
          }
          openOptionsMessageId = msg.id;
          const locked = submitting.has(activeConversationId);
          for (const button of options.querySelectorAll('[data-compose-action]')) button.disabled = locked;
          placeOptions(options);
          for (const other of els.messagesList.querySelectorAll('.chat-msg-options')) {
            if (other !== options) other.open = false;
          }
        });
        options.addEventListener('keydown', (event) => {
          if (event.key === 'Escape' && options.open) {
            event.preventDefault();
            openOptionsMessageId = null;
            closeMessageOptions(options);
            trigger.focus();
          }
        });
        const replyBtn = el('button', 'chat-msg-action', tr('replyAction'));
        replyBtn.type = 'button';
        replyBtn.dataset.chatAction = 'reply';
        replyBtn.setAttribute('data-compose-action', '');
        replyBtn.disabled = composingLocked;
        replyBtn.addEventListener('click', () => {
          if (replyBtn.disabled) return;
          openOptionsMessageId = null;
          options.open = false;
          startReply(msg);
        });
        actions.append(replyBtn);

        if (conv?.type === 'GROUP' && starMessage && !isEncryptedMessage(msg) && !msg.viewOnce) {
          const starBtn = el('button', 'chat-msg-action', tr('starAction'));
          starBtn.type = 'button';
          starBtn.dataset.chatAction = 'star';
          starBtn.addEventListener('click', () => {
            openOptionsMessageId = null;
            options.open = false;
            void starMessage(msg);
          });
          actions.append(starBtn);
        }

        if (canPinInConversation(conv)) {
          const pinned = isMessagePinned(activeConversationId, msg.id);
          const pinBtn = el('button', 'chat-msg-action', tr(pinned ? 'unpinAction' : 'pinAction'));
          pinBtn.type = 'button';
          pinBtn.dataset.pinActionFor = msg.id;
          pinBtn.dataset.chatAction = 'pin';
          pinBtn.disabled = pinningMessageIds.has(msg.id);
          pinBtn.addEventListener('click', () => {
            openOptionsMessageId = null;
            options.open = false;
            void togglePinMessage(msg);
          });
          actions.append(pinBtn);
        }

        if (own && msg.type === 'TEXT' && !isEncryptedMessage(msg) && !isStructuredWireToken(msg.content)) {
          const editBtn = el('button', 'chat-msg-action', tr('editAction'));
          editBtn.type = 'button';
          editBtn.dataset.chatAction = 'edit';
          editBtn.setAttribute('data-compose-action', '');
          editBtn.disabled = composingLocked;
          editBtn.addEventListener('click', () => {
            if (editBtn.disabled) return;
            openOptionsMessageId = null;
            options.open = false;
            startEdit(msg);
          });
          actions.append(editBtn);
        }
        if (own) {
          const recallBtn = el('button', 'chat-msg-action is-danger', tr('recallAction'));
          recallBtn.type = 'button';
          recallBtn.dataset.chatAction = 'recall';
          recallBtn.addEventListener('click', () => {
            openOptionsMessageId = null;
            options.open = false;
            void recallMessage(msg);
          });
          actions.append(recallBtn);
        }
        row.append(options);
      }

      nextRows.set(msg.id, { row, msg, stamp });
      nodes.push(row);
    }

    if (appendOnly) els.messagesList.append(...nodes);
    else {
      els.messagesList.replaceChildren(...nodes);
      restoreThreadFocus(focusToken);
    }
    rowCache = nextRows;
    rowCacheConvId = activeConversationId;
    media.evictOldestAttachmentUrls();
    if (preserveScroll) {
      const nextHeight = scrollBox.scrollHeight || 0;
      scrollBox.scrollTop = prevScrollTop + Math.max(0, nextHeight - prevScrollHeight);
    } else if ((wasNearBottom || firstPaint) && typeof scrollBox.scrollHeight === 'number') {
      scrollBox.scrollTop = scrollBox.scrollHeight;
    } else if (typeof scrollBox.scrollTop === 'number') {
      scrollBox.scrollTop = prevScrollTop;
    }
  }

  function closeReaction() {
    dismissReactions(doc, els.messagesList);
    if (activeOptions) closeMessageOptions(activeOptions);
    openOptionsMessageId = null;
  }

  function clear() {
    disclosure.close();
    closeReaction();
    renderedThreads.clear();
    paintedMessages = null;
    rowCache = new Map();
    rowCacheConvId = null;
  }

  function dispose() {
    cancelReposition();
    els.messagesScroll?.removeEventListener?.('scroll', reposition);
    doc?.defaultView?.removeEventListener?.('resize', reposition);
    clear();
  }

  return {
    renderMessages, updateLastOwnReceiptInPlace, closeReaction, clear, dispose,
    updateReactionRow, updateEditedRow, replaceRecalledRow,
    rowElementFor: (messageId) => rowCache.get(messageId)?.row || null,
    isPainted: (messages) => paintedMessages === messages,
  };
}
