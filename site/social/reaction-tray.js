const EMOJIS = ['👍', '❤️', '😂', '😮', '😢', '🙏'];
const labels = {
  vi: {
    title: 'Chọn cảm xúc', add: 'Thả cảm xúc', remove: 'Bỏ cảm xúc',
    names: ['Thích', 'Yêu thích', 'Cười', 'Ngạc nhiên', 'Buồn', 'Cảm ơn'],
    hint: 'Di chuột, nhấn giữ hoặc nhấn phím mũi tên xuống để chọn cảm xúc.',
  },
  en: {
    title: 'Choose a reaction', add: 'React with', remove: 'Remove reaction',
    names: ['Like', 'Love', 'Laugh', 'Surprised', 'Sad', 'Thanks'],
    hint: 'Hover, hold or press Down Arrow to choose a reaction.',
  },
};

export function reactionName(emoji, language) {
  return (labels[language] || labels.vi).names[EMOJIS.indexOf(emoji)] || emoji;
}

// A single transient picker per document, including a pending hover/hold.
// Dismissal listeners are shared, not installed for each message in a thread.
const sessions = new WeakMap();

function sessionFor(doc) {
  if (sessions.has(doc)) return sessions.get(doc);
  const session = { current: null };
  sessions.set(doc, session);
  const dismiss = () => session.current?.close();
  doc.addEventListener?.('click', (event) => {
    if (!session.current?.owns(event.target)) dismiss();
  });
  doc.addEventListener?.('keydown', (event) => {
    if (event.key !== 'Escape' || !session.current?.visible()) return;
    event.preventDefault();
    event.stopPropagation();
    session.current.close(true);
  }, true);
  doc.addEventListener?.('scroll', () => {
    // Programmatic focus may queue a scroll event before the picker opens.
    if (session.current?.moved()) dismiss();
  }, true);
  doc.defaultView?.addEventListener('resize', dismiss);
  doc.defaultView?.addEventListener('blur', dismiss);
  return session;
}

export function dismissReactions(doc, container) {
  const current = sessions.get(doc)?.current;
  if (current && (!container || current.host === container || container.contains?.(current.host))) current.close();
}

// The popup is absolutely positioned in its host, so showing it never
// changes scroll height or replaces a playing video, draft or message row.
function position(tray, anchor, host, pane, point, alignStart) {
  if (!anchor.getBoundingClientRect) return;
  const doc = anchor.ownerDocument;
  const frame = pane?.getBoundingClientRect();
  const header = !pane && doc.querySelector('.social-header')?.getBoundingClientRect();
  const left = (frame?.left || 0) + 6;
  const right = left + (pane || doc.documentElement).clientWidth - 12;
  const top = (frame?.top ?? Math.max(0, header?.bottom || 0)) + 6;
  const bottom = (frame ? frame.top + pane.clientHeight : doc.documentElement.clientHeight) - 6;
  const rect = anchor.getBoundingClientRect();
  const origin = host.getBoundingClientRect();
  const clamp = (n, min, max) => Math.max(min, Math.min(max, n));
  tray.style.maxWidth = Math.max(0, right - left) + 'px';
  const x = alignStart ? rect.left + tray.offsetWidth / 2 : point?.clientX ?? (rect.left + rect.right) / 2;
  const y = clamp(point?.clientY ?? (rect.top + rect.bottom) / 2, top, bottom);
  // Keep the message's more-actions trigger usable even on a narrow screen.
  const outside = pane && host !== pane &&
    Math.max(rect.top - top, bottom - rect.bottom) >= tray.offsetHeight + 5;
  const above = (outside ? rect.top - 5 : Math.max(rect.top - 5, y - 48)) - tray.offsetHeight;
  const below = outside ? rect.bottom + 5 : Math.min(rect.bottom + 5, y + 48);
  const placeAbove = above >= top || (below + tray.offsetHeight > bottom && y > (top + bottom) / 2);
  tray.style.left = clamp(x - tray.offsetWidth / 2, left, right - tray.offsetWidth) - origin.left - host.clientLeft + host.scrollLeft + 'px';
  tray.style.top = clamp(placeAbove ? above : below, top, bottom - tray.offsetHeight) - origin.top - host.clientTop + host.scrollTop + 'px';
  tray.classList.toggle('below', !placeAbove);
}

export function bindReactionTray({ quickLike, ...options }) {
  const main = bindAnchor(options);
  if (!quickLike) return main;
  // The button and content share one document picker. A hold consumes the
  // synthetic click, while a short tap uses the same write as the thumbs-up.
  const quick = bindAnchor({ ...options, anchor: quickLike, trigger: quickLike });
  quickLike.addEventListener('click', () => {
    if (quickLike.disabled || (options.enabled && !options.enabled())) return;
    quick.close();
    const mine = options.reactions?.().find((r) => r && r.mine);
    options.choose(mine?.emoji || '👍');
  });
  return {
    close() { main.close(); quick.close(); },
    describe() { main.describe(); quick.describe(); },
  };
}

function bindAnchor({
  doc, anchor, host, pane, language, reactions, choose, enabled = () => true, onOpen, trigger,
}) {
  const session = sessionFor(doc);
  let timer;
  let tray;
  let press;
  let target;
  let suppressClick = false;
  let origin = anchor;
  let restoring = false;
  const words = () => labels[language()] || labels.vi;
  const owns = (node) => Boolean(tray && (node === tray || tray.contains?.(node)));
  const viewport = pane || doc.scrollingElement;
  let scrollTop;
  const picker = {
    host, close, owns, visible: () => Boolean(tray),
    moved: () => viewport?.scrollTop !== scrollTop,
  };
  const hint = anchor.getAttribute('aria-description');
  function describe() {
    anchor.setAttribute('aria-description', [hint, words().hint].filter(Boolean).join('. '));
    trigger?.setAttribute('aria-description', words().hint);
  }
  anchor.tabIndex = 0;
  anchor.setAttribute('aria-keyshortcuts', 'ArrowDown');
  trigger?.setAttribute('aria-keyshortcuts', 'ArrowDown');
  trigger?.setAttribute('aria-expanded', 'false');
  describe();

  function highlight(option) {
    target?.classList.remove('is-target');
    target = option;
    target?.classList.add('is-target');
  }
  function close(restore = false) {
    clearTimeout(timer);
    if (press?.held) anchor.classList.remove('reaction-hold');
    press = null;
    highlight(null);
    if (session.current === picker) session.current = null;
    const refocus = restore && owns(doc.activeElement);
    tray?.remove();
    tray = null;
    trigger?.setAttribute('aria-expanded', 'false');
    if (refocus) {
      restoring = true;
      origin.focus({ preventScroll: true });
      restoring = false;
    }
  }
  function schedule(callback, delay) {
    if (session.current !== picker) session.current?.close();
    session.current = picker;
    scrollTop = viewport?.scrollTop;
    clearTimeout(timer);
    timer = setTimeout(callback, delay);
  }
  function leave(event) {
    if (!tray && !press) clearTimeout(timer);
    if (event.pointerType !== 'mouse' || press || session.current !== picker) return;
    if (!tray) close();
    else if (!owns(doc.activeElement)) schedule(close, 240);
  }
  const fromTrigger = event => trigger && (event?.target === trigger || trigger.contains?.(event?.target));
  function open(point, source = fromTrigger(point) ? trigger : anchor) {
    if (!enabled() || anchor.isConnected === false || doc.getSelection?.()?.toString()
        || (anchor.getClientRects && !anchor.getClientRects().length)) {
      close();
      return;
    }
    if (session.current !== picker) session.current?.close();
    session.current = picker;
    scrollTop = viewport?.scrollTop;
    clearTimeout(timer);
    onOpen?.();
    origin = source;
    trigger?.setAttribute('aria-expanded', 'true');
    const mine = new Set(reactions().filter(r => r?.mine || r?.byMe).map(r => r.emoji));
    if (!tray) {
      tray = doc.createElement('div');
      tray.className = 'reaction-picker-tray';
      tray.setAttribute('role', 'group');
      tray.setAttribute('aria-label', words().title);
      // Only the owner can undo a reaction outside the suggested set.
      const openedTray = tray;
      const options = new Set([...EMOJIS, ...mine]);
      for (const emoji of options) {
        const active = mine.has(emoji);
        const button = doc.createElement('button');
        button.type = 'button';
        button.className = 'reaction-emoji-option';
        button.dataset.emoji = emoji;
        button.textContent = emoji;
        button.setAttribute('aria-pressed', String(active));
        const name = reactionName(emoji, language());
        if (trigger) button.dataset.label = name;
        button.setAttribute('aria-label', (active ? words().remove : words().add) + ' ' + (trigger ? name : emoji));
        button.addEventListener('click', () => {
          if (tray !== openedTray || !enabled()) return;
          close(true);
          choose(emoji, active, origin);
        });
        tray.append(button);
      }
      tray.addEventListener('pointerenter', () => clearTimeout(timer));
      tray.addEventListener('pointerleave', leave);
      tray.addEventListener('focusout', (event) => {
        if (event.relatedTarget && !owns(event.relatedTarget)) close();
      });
      tray.addEventListener('keydown', (event) => {
        if (event.key === 'Escape') {
          event.preventDefault();
          close(true);
        } else if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
          event.preventDefault();
          const buttons = Array.from(tray.children);
          const index = buttons.indexOf(doc.activeElement);
          const delta = event.key === 'ArrowLeft' ? -1 : 1;
          buttons[(index + delta + buttons.length) % buttons.length].focus({ preventScroll: true });
        }
      });
      host.append(tray);
    }
    position(tray, origin, host, pane, origin === trigger ? null : point, origin === trigger);
    if (!point) {
      const buttons = Array.from(tray.children);
      (buttons.find(b => mine.has(b.dataset.emoji)) || buttons[0]).focus({ preventScroll: true });
    }
  }

  function ignored(event) {
    if (fromTrigger(event)) return false;
    const control = event.target?.closest?.('.reaction-picker-tray, .post-header, .post-actions, .comments-region, .inline-edit-form, a, input, textarea, audio, video[controls], #shorts-progress-bar, button');
    // Native video controls report the video as their target. Leave the
    // bottom strip to playback and seeking; ordinary taps stay native too.
    if (control?.classList.contains('chat-msg-video')) {
      return event.clientY >= control.getBoundingClientRect().bottom - 56;
    }
    return control && !control.classList.contains('post-image-trigger')
      && !control.classList.contains('chat-image-trigger');
  }
  trigger?.addEventListener('focus', () => {
    if (!restoring && trigger.matches?.(':focus-visible')) open({}, trigger);
  });
  trigger?.addEventListener('blur', event => {
    if (origin === trigger && event.relatedTarget && !owns(event.relatedTarget)) close();
  });
  anchor.addEventListener('keydown', event => {
    if (event.target && event.target !== anchor && event.target !== trigger) return;
    if (event.key !== 'ArrowDown' || event.repeat || !enabled()) return;
    event.preventDefault();
    event.stopPropagation?.();
    open(null, fromTrigger(event) ? trigger : anchor);
  });
  anchor.addEventListener('pointerleave', leave);
  anchor.addEventListener('pointerdown', event => {
    suppressClick = false;
    if (owns(event.target)) return;
    close();
    if (event.button !== 0 || event.isPrimary === false || event.pointerType === 'mouse' || ignored(event)) return;
    press = { id: event.pointerId, x: event.clientX, y: event.clientY };
    schedule(() => {
      // A blocked picker (e.g. text selection) must never turn a hold into a tap.
      if (fromTrigger(event) && press) suppressClick = true;
      open(event);
      if (press && tray) {
        press.held = true;
        anchor.classList.add('reaction-hold');
        suppressClick = true;
      }
    }, 420);
  });
  function optionAt(event) {
    const option = doc.elementFromPoint?.(event.clientX, event.clientY)?.closest?.('.reaction-emoji-option');
    return owns(option) ? option : null;
  }
  anchor.addEventListener('pointermove', event => {
    if (event.pointerType === 'mouse' && !event.buttons) {
      if (owns(event.target)) return;
      if (ignored(event)) return leave(event);
      clearTimeout(timer);
      if (tray && fromTrigger(event) && origin !== trigger) open(event);
      if (!tray && !session.current?.owns(doc.activeElement)) {
        // Crossing a neighbouring bubble on the way to the picker must not
        // dismiss it. Wait until the pointer rests before changing hosts.
        if (session.current?.visible()) timer = setTimeout(() => open(event), 300);
        else schedule(() => open(event), 300);
      }
    }
    if (!press || press.id !== event.pointerId) return;
    if (Math.hypot(event.clientX - press.x, event.clientY - press.y) > 10) {
      if (!press.held) return close();
      press.moved = true;
    }
    if (press.held) highlight(optionAt(event));
  });
  anchor.addEventListener('pointercancel', () => { if (press) close(); });
  anchor.addEventListener('pointerup', event => {
    if (!press || press.id !== event.pointerId) return;
    const { held, moved } = press;
    if (press?.held) anchor.classList.remove('reaction-hold');
    press = null;
    highlight(null);
    if (!held) return close();
    const option = optionAt(event);
    if (option) option.click();
    else if (moved) close();
  });
  anchor.addEventListener('touchmove', event => {
    if (press?.held && event.cancelable) event.preventDefault();
  }, { passive: false });
  anchor.addEventListener('selectstart', event => {
    if (press?.held) event.preventDefault();
  });
  anchor.addEventListener('contextmenu', event => {
    if (press?.held) event.preventDefault();
  });
  anchor.addEventListener('click', event => {
    if (suppressClick && event.detail && !owns(event.target)) {
      event.preventDefault();
      event.stopPropagation();
      suppressClick = false;
    }
  }, true);
  return { close, describe };
}
