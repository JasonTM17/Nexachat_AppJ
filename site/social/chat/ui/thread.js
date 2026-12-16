import { assessSafety } from '../domain/safety.js';
import { parseShared, isStructuredWireToken } from '../../social-location.js';
import { messageTimeline, createMessageTimeDisclosure } from './message-time.js';
import { isEncryptedConversation, isEncryptedMessage, normalizeReactions } from '../domain/messages.js';
import { attachmentMediaKind, isRedundantAttachmentFilename, stickerAssetPath } from '../domain/attachments.js';

const REACTION_EMOJIS = ['👍', '❤️', '😂', '😮', '😢', '🙏'];

export function createThreadView({
  pins, starMessage, avatarNodeFor,
  doc, els, tr, el, getState, presenter, history, media, threadLoads, failedHistory,
  readReceiptByConv, deliveredReceiptByConv, submitting, openConversation,
  startReply, startEdit, toggleReaction, recallMessage,
}) {
  const { canPinInConversation, isMessagePinned, pinningMessageIds, togglePinMessage } = pins;
  const { humanizeSharedText, formatCallSystemText } = presenter;
  const { messagesByConv, hasOlderByConv } = history;
  const { buildAttachmentView, buildLocationView } = media;
  const disclosure = createMessageTimeDisclosure({ doc, el });
  let paintedMessages = null;
  const renderedThreads = new Set();
  let openOptionsMessageId = null;
  let openReactionMessageId = null;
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
    const popup = options.querySelector('.chat-reaction-picker') || options.querySelector('.chat-msg-actions');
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
  const reposition = () => { if (activeOptions) placeOptions(activeOptions); };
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
    if (opt === activeOptions) activeOptions = null;
    opt.open = false;
    opt.querySelector('.chat-reaction-picker')?.remove();
    const act = opt.querySelector('.chat-msg-actions');
    if (act) act.hidden = false;
    opt.querySelector('[data-react-trigger-for]')?.setAttribute('aria-expanded', 'false');
  }

  doc?.addEventListener?.('click', (event) => {
    if ((openOptionsMessageId || openReactionMessageId) && !event.target?.closest?.('.chat-msg-options')) {
      closeReaction();
      for (const opt of els.messagesList?.querySelectorAll?.('.chat-msg-options') || []) {
        if (opt.open) closeMessageOptions(opt);
      }
    }
  });

  function updateLastOwnReceiptInPlace(convId) {
    const { activeConversationId, account } = getState();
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
    const receiptKey = lastOwnMsg.seq <= convReadSeq ? 'readTag'
      : lastOwnMsg.seq <= convDeliveredSeq ? 'deliveredTag'
        : 'sentTag';
    receiptEl.textContent = tr(receiptKey);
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

    if (!appendOnly) {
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
      media.evictOldestAttachmentUrls();
      if (!failedHistory.has(activeConversationId)) {
        const emptyEl = el('p', 'status-message info', tr('noMessages'));
        emptyEl.setAttribute('role', 'status');
        els.messagesList.append(emptyEl);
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

    for (let i = start; i < msgs.length; i++) {
      const msg = msgs[i];
      const stamp = timestampFor(msg);
      if (stamp.marker) nodes.push(stamp.marker);
      if (msg.type === 'SYSTEM') {
        const sysRow = el('div', 'chat-msg-system', formatCallSystemText(msg.content || ''));
        sysRow.dataset.messageId = msg.id;
        nodes.push(sysRow);
        continue;
      }

      const own = Boolean(account && msg.senderId === account.id);
      const row = el('article', `chat-msg-row ${own ? 'is-own' : 'is-peer'}`);
      row.dataset.messageId = msg.id;

      const previous = msgs[i - 1];
      const follows = stamp.adjacent && !stamp.marker && !msg.replyTo && msg.senderId && msg.senderId === previous?.senderId
        && previous.type !== 'SYSTEM';
      if (follows) row.classList.add('is-continuation');

      if (!own && members) {
        row.classList.add('is-group');
        if (!follows) {
          const member = members.get(msg.senderId);
          const displayName = member?.displayName || msg.senderDisplayName || tr('memberFallback');
          const avatarUrl = member?.avatarUrl || msg.senderAvatarUrl;
          row.append(avatarNodeFor({ displayName, avatarUrl }, 'chat-msg-avatar'));
          row.append(el('span', 'chat-msg-sender', displayName));
        }
      }

      const bubble = el('div', 'chat-msg-bubble');
      if (msg.optimistic) bubble.classList.add('is-optimistic');
      if (msg.deletedAt) bubble.classList.add('is-recalled');

      if (!msg.deletedAt && !isEncryptedMessage(msg) && msg.replyTo) {
        const quote = el('div', 'chat-msg-quote');
        quote.append(el('span', 'chat-quote-author', msg.replyTo.senderDisplayName || 'NexaChat'));
        quote.append(quotePreview(msg.replyTo));
        row.append(quote);
      }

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
      }

      const meta = el('div', 'chat-msg-meta');
      disclosure.bind(bubble, meta, stamp);
      if (msg.editedAt && !msg.deletedAt) {
        meta.append(el('span', 'chat-msg-edited', tr('editedTag')));
      }
      if (own && lastOwnMsg && lastOwnMsg.id === msg.id && Number.isFinite(msg.seq)) {
        const receiptKey = msg.seq <= convReadSeq ? 'readTag'
          : msg.seq <= convDeliveredSeq ? 'deliveredTag'
            : 'sentTag';
        meta.append(el('span', 'chat-msg-receipt', tr(receiptKey)));
      }
      row.append(bubble);
      if (meta.children.length) row.append(meta);

      const reactions = normalizeReactions(msg.reactions, account?.id);
      if (reactions.length > 0 && !msg.deletedAt) {
        const tray = el('div', 'chat-reactions-bar');
        for (const r of reactions) {
          const pill = el('button', `chat-reaction-pill ${r.byMe ? 'is-mine' : ''}`, `${r.emoji} ${r.count}`);
          pill.type = 'button';
          pill.setAttribute('aria-pressed', String(Boolean(r.byMe)));
          pill.setAttribute('aria-label', `${tr('reactWithEmoji', { emoji: r.emoji })} (${r.count})`);
          pill.addEventListener('click', () => void toggleReaction(msg, r.emoji, r.byMe));
          tray.append(pill);
        }
        row.append(tray);
      }

      if (!msg.deletedAt && !msg.optimistic && !isEncryptedConversation(conv)) {
        const options = el('details', 'chat-msg-options');
        const trigger = el('summary', 'chat-msg-more', '•••');
        trigger.setAttribute('aria-label', tr('messageActions'));
        trigger.title = tr('messageActions');
        const showingReactions = openReactionMessageId === msg.id;
        options.open = openOptionsMessageId === msg.id || showingReactions;
        const actions = el('div', 'chat-msg-actions');
        actions.hidden = showingReactions;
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
            if (openReactionMessageId === msg.id) {
              openReactionMessageId = null;
              options.querySelector('.chat-reaction-picker')?.remove();
              actions.hidden = false;
              reactBtn.setAttribute('aria-expanded', 'false');
            }
            return;
          }
          openOptionsMessageId = msg.id;
          placeOptions(options);
          for (const other of els.messagesList.querySelectorAll('.chat-msg-options')) {
            if (other !== options) other.open = false;
          }
        });
        options.addEventListener('keydown', (event) => {
          if (event.key === 'Escape' && options.open) {
            event.preventDefault();
            openOptionsMessageId = null;
            openReactionMessageId = null;
            closeMessageOptions(options);
            trigger.focus();
          }
        });
        const replyBtn = el('button', 'chat-msg-action', tr('replyAction'));
        replyBtn.type = 'button';
        replyBtn.setAttribute('data-compose-action', '');
        replyBtn.disabled = composingLocked;
        replyBtn.addEventListener('click', () => {
          openOptionsMessageId = null;
          openReactionMessageId = null;
          options.open = false;
          startReply(msg);
        });
        actions.append(replyBtn);

        const reactBtn = el('button', 'chat-msg-action', tr('reactAction'));
        reactBtn.type = 'button';
        reactBtn.dataset.reactTriggerFor = msg.id;
        reactBtn.setAttribute('aria-expanded', String(showingReactions));
        reactBtn.addEventListener('click', (event) => {
          event?.stopPropagation?.();
          const opening = openReactionMessageId !== msg.id;
          openReactionMessageId = opening ? msg.id : null;
          openOptionsMessageId = opening ? msg.id : null;
          renderMessages({ preserveScroll: true });
          const targetRow = Array.from(els.messagesList?.children || [])
            .find((item) => item.dataset?.messageId === msg.id);
          if (opening) {
            placeOptions(targetRow?.querySelector?.('.chat-msg-options'));
            targetRow?.querySelector?.('.chat-reaction-choice')?.focus?.({ preventScroll: true });
          } else {
            targetRow?.querySelector?.('.chat-msg-more')?.focus?.();
          }
        });
        actions.append(reactBtn);

        if (conv?.type === 'GROUP' && starMessage && !isEncryptedMessage(msg) && !msg.viewOnce) {
          const starBtn = el('button', 'chat-msg-action', tr('starAction'));
          starBtn.type = 'button';
          starBtn.addEventListener('click', () => {
            openOptionsMessageId = null;
            openReactionMessageId = null;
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
          pinBtn.disabled = pinningMessageIds.has(msg.id);
          pinBtn.addEventListener('click', () => {
            openOptionsMessageId = null;
            openReactionMessageId = null;
            options.open = false;
            void togglePinMessage(msg);
          });
          actions.append(pinBtn);
        }

        if (own && msg.type === 'TEXT' && !isEncryptedMessage(msg) && !isStructuredWireToken(msg.content)) {
          const editBtn = el('button', 'chat-msg-action', tr('editAction'));
          editBtn.type = 'button';
          editBtn.setAttribute('data-compose-action', '');
          editBtn.disabled = composingLocked;
          editBtn.addEventListener('click', () => {
            openOptionsMessageId = null;
            openReactionMessageId = null;
            options.open = false;
            startEdit(msg);
          });
          actions.append(editBtn);
        }
        if (own) {
          const recallBtn = el('button', 'chat-msg-action is-danger', tr('recallAction'));
          recallBtn.type = 'button';
          recallBtn.addEventListener('click', () => {
            openOptionsMessageId = null;
            openReactionMessageId = null;
            options.open = false;
            void recallMessage(msg);
          });
          actions.append(recallBtn);
        }
        row.append(options);

        if (showingReactions) {
          const picker = el('div', 'chat-reaction-picker');
          picker.setAttribute('role', 'group');
          picker.setAttribute('aria-label', tr('reactionPickerLabel'));
          picker.addEventListener('keydown', (event) => {
            if (event.key === 'Escape') {
              event.preventDefault();
              openReactionMessageId = null;
              openOptionsMessageId = null;
              renderMessages({ preserveScroll: true });
              const targetRow = Array.from(els.messagesList?.children || [])
                .find((item) => item.dataset?.messageId === msg.id);
              targetRow?.querySelector?.('.chat-msg-more')?.focus?.();
            }
          });
          for (const emoji of REACTION_EMOJIS) {
            const mine = reactions.some((r) => r.emoji === emoji && r.byMe);
            const eBtn = el('button', `chat-reaction-choice ${mine ? 'is-mine' : ''}`, emoji);
            eBtn.type = 'button';
            eBtn.setAttribute('aria-pressed', String(mine));
            eBtn.setAttribute('aria-label', tr('reactWithEmoji', { emoji }));
            eBtn.addEventListener('click', () => {
              openReactionMessageId = null;
              openOptionsMessageId = null;
              closeMessageOptions(options);
              void toggleReaction(msg, emoji, mine);
            });
            picker.append(eBtn);
          }
          options.append(picker);
        }
      }

      nodes.push(row);
    }

    if (appendOnly) els.messagesList.append(...nodes);
    else els.messagesList.replaceChildren(...nodes);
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
    if (activeOptions) closeMessageOptions(activeOptions);
    openOptionsMessageId = null;
    openReactionMessageId = null;
  }

  function clear() {
    disclosure.close();
    closeReaction();
    renderedThreads.clear();
    paintedMessages = null;
  }

  return {
    renderMessages, updateLastOwnReceiptInPlace, closeReaction, clear,
    isPainted: (messages) => paintedMessages === messages,
  };
}
