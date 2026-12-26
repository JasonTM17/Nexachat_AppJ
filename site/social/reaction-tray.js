import { resolveCopy } from './i18n/registry.js';
import { emojis, emojiName } from './chat/domain/emojis.js';

const EMOJIS = ['👍', '❤️', '😂', '😮', '😢', '🙏'];
const EMOJI_KEYS = EMOJIS.map((emoji) => emoji.replace(/\uFE0F/g, ''));
const CATALOG_BY_KEY = new Map(emojis.map((entry) => [entry.emoji.replace(/\uFE0F/g, ''), entry]));
const MORE_COLUMNS = 6;
const labels = {
  vi: {
    title: 'Chọn cảm xúc', add: 'Thả cảm xúc', remove: 'Bỏ cảm xúc',
    more: 'Thêm cảm xúc', back: 'Quay lại',
    names: ['Thích', 'Yêu thích', 'Cười', 'Ngạc nhiên', 'Buồn', 'Cảm ơn'],
    hint: 'Di chuột, nhấn giữ hoặc nhấn phím mũi tên xuống để chọn cảm xúc.',
  },
  en: {
    title: 'Choose a reaction', add: 'React with', remove: 'Remove reaction',
    more: 'More reactions', back: 'Back',
    names: ['Like', 'Love', 'Laugh', 'Surprised', 'Sad', 'Thanks'],
    hint: 'Hover, hold or press Down Arrow to choose a reaction.',
  },
};

export function reactionName(emoji, language) {
  const lang = language === 'en' ? 'en' : 'vi';
  const key = typeof emoji === 'string' ? emoji.replace(/\uFE0F/g, '') : '';
  const index = EMOJI_KEYS.indexOf(key);
  if (index >= 0) return labels[lang].names[index];
  const entry = CATALOG_BY_KEY.get(key);
  return entry ? emojiName(entry, lang) : emoji;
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

function hasClass(node, name) {
  if (!node) return false;
  if (node.classList?.contains) return node.classList.contains(name);
  return String(node.className || '').split(/\s+/).includes(name);
}

function setClass(node, name, on) {
  if (!node) return;
  if (node.classList) {
    if (on) node.classList.add(name);
    else node.classList.remove(name);
    return;
  }
  const parts = String(node.className || '').split(/\s+/).filter(Boolean);
  const index = parts.indexOf(name);
  if (on && index < 0) parts.push(name);
  if (!on && index >= 0) parts.splice(index, 1);
  node.className = parts.join(' ');
}

function setChildren(parent, nodes) {
  if (typeof parent.replaceChildren === 'function') {
    parent.replaceChildren(...nodes);
    return;
  }
  if (Array.isArray(parent.children)) {
    parent.children = [];
    parent.append?.(...nodes);
    return;
  }
  for (const child of Array.from(parent.children || [])) child.remove?.();
  parent.append(...nodes);
}

// The popup is absolutely positioned in its host, so showing it never
// changes scroll height or replaces a playing video, draft or message row.
function position(tray, anchor, host, pane, point, alignStart) {
  if (!anchor.getBoundingClientRect) return;
  const doc = anchor.ownerDocument;
  const frame = pane?.getBoundingClientRect();
  const header = !pane && doc.querySelector('.social-header')?.getBoundingClientRect();
  const inset = 4;
  const left = (frame?.left || 0) + inset;
  const right = left + (pane || doc.documentElement).clientWidth - inset * 2;
  const top = (frame?.top ?? Math.max(0, header?.bottom || 0)) + 6;
  const bottom = (frame ? frame.top + pane.clientHeight : doc.documentElement.clientHeight) - 6;
  const rect = anchor.getBoundingClientRect();
  const origin = host.getBoundingClientRect();
  const clamp = (n, min, max) => Math.max(min, Math.min(max, n));
  const maxHeight = Math.max(0, bottom - top);
  if (hasClass(tray, 'is-expanded')) tray.style.maxHeight = maxHeight + 'px';
  else tray.style.maxHeight = '';
  tray.style.maxWidth = Math.max(0, right - left) + 'px';
  const width = tray.offsetWidth;
  const height = tray.offsetHeight;
  const x = alignStart ? rect.left + width / 2 : point?.clientX ?? (rect.left + rect.right) / 2;
  const y = clamp(point?.clientY ?? (rect.top + rect.bottom) / 2, top, bottom);
  // Keep the message's more-actions trigger usable even on a narrow screen.
  const outside = pane && host !== pane &&
    Math.max(rect.top - top, bottom - rect.bottom) >= height + 5;
  const above = (outside ? rect.top - 5 : Math.max(rect.top - 5, y - 48)) - height;
  const below = outside ? rect.bottom + 5 : Math.min(rect.bottom + 5, y + 48);
  const placeAbove = above >= top || (below + height > bottom && y > (top + bottom) / 2);
  tray.style.left = clamp(x - width / 2, left, Math.max(left, right - width)) - origin.left - (host.clientLeft || 0) + host.scrollLeft + 'px';
  tray.style.top = clamp(placeAbove ? above : below, top, Math.max(top, bottom - height)) - origin.top - (host.clientTop || 0) + host.scrollTop + 'px';
  setClass(tray, 'below', !placeAbove);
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
  let moreButton;
  let press;
  let target;
  let suppressClick = false;
  let origin = anchor;
  let restoring = false;
  let expanded = false;
  let activePoint = null;
  let mineAtOpen = new Set();
  let rendering = false;
  const words = () => resolveCopy(labels, language(), 'reactionTray');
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
    setClass(target, 'is-target', false);
    target = option;
    setClass(target, 'is-target', true);
  }
  function close(restore = false) {
    clearTimeout(timer);
    if (press?.held) setClass(anchor, 'reaction-hold', false);
    press = null;
    highlight(null);
    if (session.current === picker) session.current = null;
    const refocus = restore && owns(doc.activeElement);
    tray?.remove();
    tray = null;
    moreButton = null;
    expanded = false;
    activePoint = null;
    mineAtOpen = new Set();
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

  function reposition() {
    if (!tray) return;
    position(tray, origin, host, pane, origin === trigger ? null : activePoint, origin === trigger);
  }

  function expandedEmojis() {
    const seen = new Set();
    const list = [];
    for (const entry of emojis) {
      if (seen.has(entry.emoji)) continue;
      seen.add(entry.emoji);
      list.push(entry.emoji);
    }
    for (const emoji of [...EMOJIS, ...mineAtOpen]) {
      if (seen.has(emoji)) continue;
      seen.add(emoji);
      list.push(emoji);
    }
    return list;
  }

  function focusDefault(openedTray) {
    if (expanded) {
      const extra = openedTray.querySelector?.('.reaction-extra-option');
      (extra || moreButton || openedTray.children?.[0])?.focus?.({ preventScroll: true });
      return;
    }
    const buttons = Array.from(openedTray.children || []);
    const active = buttons.find((button) => button.dataset?.emoji && mineAtOpen.has(button.dataset.emoji));
    (active || buttons[0])?.focus({ preventScroll: true });
  }

  function createMoreButton(openedTray) {
    const button = doc.createElement('button');
    button.type = 'button';
    button.className = 'reaction-more-option reaction-emoji-option';
    button.dataset.action = 'more-reactions';
    button.textContent = '...';
    button.setAttribute('aria-label', words().more);
    button.title = words().more;
    button.setAttribute('aria-haspopup', 'true');
    button.setAttribute('aria-expanded', 'false');
    button.addEventListener('click', (event) => {
      event?.stopPropagation?.();
      if (tray !== openedTray || !openedTray.contains?.(button) || !enabled()) return;
      if (expanded) {
        expanded = false;
        renderCompact(openedTray, 'more');
      } else {
        expanded = true;
        renderExpanded(openedTray);
      }
    });
    return button;
  }

  function renderCompact(openedTray, focus = null) {
    const options = new Set([...EMOJIS, ...mineAtOpen]);
    const nodes = [];
    for (const emoji of options) {
      const active = mineAtOpen.has(emoji);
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
        if (tray !== openedTray || !openedTray.contains?.(button) || !enabled()) return;
        close(true);
        choose(emoji, active, origin);
      });
      nodes.push(button);
    }
    if (!moreButton) moreButton = createMoreButton(openedTray);
    moreButton.setAttribute('aria-expanded', 'false');
    nodes.push(moreButton);
    setClass(openedTray, 'is-expanded', false);
    openedTray.dataset.mode = 'compact';
    openedTray.setAttribute('aria-label', words().title);
    rendering = true;
    setChildren(openedTray, nodes);
    reposition();
    if (focus === 'more') moreButton.focus({ preventScroll: true });
    rendering = false;
  }

  function renderExpanded(openedTray) {
    if (!moreButton) moreButton = createMoreButton(openedTray);
    rendering = true;
    moreButton.setAttribute('aria-expanded', 'true');
    const head = doc.createElement('div');
    head.className = 'reaction-more-head';
    const back = doc.createElement('button');
    back.type = 'button';
    back.className = 'reaction-back-option';
    back.dataset.action = 'back-reactions';
    back.textContent = words().back;
    back.setAttribute('aria-label', words().back);
    back.title = words().back;
    back.addEventListener('click', (event) => {
      event?.stopPropagation?.();
      if (tray !== openedTray || !openedTray.contains?.(back) || !enabled()) return;
      expanded = false;
      renderCompact(openedTray, 'more');
    });
    const heading = doc.createElement('span');
    heading.className = 'reaction-more-title';
    heading.textContent = words().more;
    head.append(back, heading, moreButton);
    const grid = doc.createElement('div');
    grid.className = 'reaction-more-grid';
    grid.setAttribute('role', 'group');
    grid.setAttribute('aria-label', words().more);
    for (const emoji of expandedEmojis()) {
      const active = mineAtOpen.has(emoji);
      const name = reactionName(emoji, language());
      const button = doc.createElement('button');
      button.type = 'button';
      button.className = 'reaction-emoji-option reaction-extra-option';
      button.dataset.emoji = emoji;
      button.textContent = emoji;
      button.setAttribute('aria-pressed', String(active));
      button.setAttribute('aria-label', (active ? words().remove : words().add) + ' ' + name);
      button.addEventListener('click', () => {
        if (tray !== openedTray || !openedTray.contains?.(button) || !enabled()) return;
        close(true);
        choose(emoji, active, origin);
      });
      grid.append(button);
    }
    setClass(openedTray, 'is-expanded', true);
    openedTray.dataset.mode = 'expanded';
    openedTray.setAttribute('aria-label', words().title);
    setChildren(openedTray, [head, grid]);
    reposition();
    const firstExtra = grid.querySelector?.('.reaction-extra-option') || grid.children?.[0];
    (firstExtra || moreButton).focus({ preventScroll: true });
    rendering = false;
  }

  function visibleButtons() {
    if (!tray?.querySelectorAll) return [];
    return Array.from(tray.querySelectorAll('button')).filter((button) =>
      !button.disabled && !button.hidden && !button.closest?.('[hidden]'));
  }

  function gridColumns(extras) {
    const first = extras[0];
    if (first && Number.isFinite(first.offsetTop)) {
      let count = 0;
      for (const button of extras) {
        if (button.offsetTop === first.offsetTop) count += 1;
        else break;
      }
      if (count > 0 && count <= 8) return count;
    }
    return MORE_COLUMNS;
  }

  function handleKeydown(event) {
    const key = event.key;
    if (key === 'Escape') {
      event.preventDefault?.();
      event.stopPropagation?.();
      close(true);
      return;
    }
    if (!['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown'].includes(key)) return;
    const buttons = visibleButtons();
    if (!buttons.length) return;
    const index = buttons.indexOf(doc.activeElement);
    if (index < 0) return;
    event.preventDefault?.();
    event.stopPropagation?.();
    const move = (next) => next?.focus({ preventScroll: true });
    if (!expanded) {
      const step = key === 'ArrowLeft' || key === 'ArrowUp' ? -1 : 1;
      move(buttons[(index + step + buttons.length) % buttons.length]);
      return;
    }
    if (key === 'ArrowLeft' || key === 'ArrowRight') {
      const step = key === 'ArrowLeft' ? -1 : 1;
      move(buttons[(index + step + buttons.length) % buttons.length]);
      return;
    }
    const extras = buttons.filter((button) => hasClass(button, 'reaction-extra-option'));
    const gridIndex = extras.indexOf(doc.activeElement);
    if (gridIndex < 0) {
      const target = key === 'ArrowDown' ? extras[0] : (extras[extras.length - 1] || buttons[0]);
      move(target);
      return;
    }
    const columns = gridColumns(extras);
    if (key === 'ArrowUp') {
      const next = gridIndex - columns;
      move(next >= 0 ? extras[next] : buttons[0]);
    } else {
      const next = gridIndex + columns;
      const target = next < extras.length
        ? extras[next]
        : extras[Math.min(extras.length - 1, gridIndex + (extras.length - 1 - gridIndex) % columns)];
      move(target);
    }
  }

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
    activePoint = point || null;
    trigger?.setAttribute('aria-expanded', 'true');
    mineAtOpen = new Set(reactions().filter(r => r?.mine || r?.byMe).map(r => r.emoji));
    if (!tray) {
      // Only the owner can undo a reaction outside the suggested set.
      expanded = false;
      tray = doc.createElement('div');
      tray.className = 'reaction-picker-tray';
      tray.dataset.mode = 'compact';
      tray.setAttribute('role', 'group');
      tray.setAttribute('aria-label', words().title);
      tray.addEventListener('pointerenter', () => clearTimeout(timer));
      tray.addEventListener('pointerleave', leave);
      tray.addEventListener('focusout', (event) => {
        if (!rendering && event.relatedTarget && !owns(event.relatedTarget)) close();
      });
      tray.addEventListener('keydown', handleKeydown);
      host.append(tray);
      renderCompact(tray);
      if (!point) focusDefault(tray);
    } else {
      reposition();
      if (!point) focusDefault(tray);
    }
  }

  function ignored(event) {
    if (fromTrigger(event)) return false;
    const control = event.target?.closest?.('.reaction-picker-tray, .post-header, .post-actions, .comments-region, .inline-edit-form, a, input, textarea, audio, video[controls], #shorts-progress-bar, button');
    // Native video controls report the video as their target. Leave the
    // bottom strip to playback and seeking; ordinary taps stay native too.
    if (hasClass(control, 'chat-msg-video')) {
      return event.clientY >= control.getBoundingClientRect().bottom - 56;
    }
    return control && !hasClass(control, 'post-image-trigger')
      && !hasClass(control, 'chat-image-trigger');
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
        setClass(anchor, 'reaction-hold', true);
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
    if (press?.held) setClass(anchor, 'reaction-hold', false);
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
