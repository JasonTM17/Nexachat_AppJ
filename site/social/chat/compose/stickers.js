import { stickerAssetPath, stickerPacks, stickerIds } from '../domain/attachments.js';
import { emojiCategories, emojiName } from '../domain/emojis.js';
import { encodeSticker } from '../domain/shared-content.js';

const DEFAULT_MAX_MESSAGE_LENGTH = 10000;

function isHighSurrogate(code) {
  return code >= 0xd800 && code <= 0xdbff;
}

function isLowSurrogate(code) {
  return code >= 0xdc00 && code <= 0xdfff;
}

function maxMessageLength(input) {
  const fromProp = Number(input?.maxLength);
  if (Number.isFinite(fromProp) && fromProp > 0) return fromProp;
  const fromAttr = Number(input?.getAttribute?.('maxlength'));
  if (Number.isFinite(fromAttr) && fromAttr > 0) return fromAttr;
  return DEFAULT_MAX_MESSAGE_LENGTH;
}

// Insert a whole emoji at the caret/selection (fallback: end), replace any
// selection, respect maxlength without ever splitting a surrogate pair, and
// dispatch an input event so autosize, safety hints and draft persistence run.
// Returns false without changing the value when the whole emoji cannot fit.
export function insertEmojiIntoInput(input, emoji, doc) {
  if (!input || typeof emoji !== 'string' || !emoji || input.disabled) return false;
  const value = String(input.value ?? '');
  const length = value.length;
  let start = typeof input.selectionStart === 'number' ? input.selectionStart : length;
  let end = typeof input.selectionEnd === 'number' ? input.selectionEnd : start;
  start = Math.max(0, Math.min(start, length));
  end = Math.max(start, Math.min(end, length));
  // Boundaries inside a surrogate pair expand to cover the whole character.
  if (start > 0 && start < length && isHighSurrogate(value.charCodeAt(start - 1)) && isLowSurrogate(value.charCodeAt(start))) {
    start -= 1;
  }
  if (end > 0 && end < length && isHighSurrogate(value.charCodeAt(end - 1)) && isLowSurrogate(value.charCodeAt(end))) {
    end += 1;
  }
  const maxLength = maxMessageLength(input);
  const remaining = maxLength - (length - (end - start));
  if (remaining < emoji.length) return false;
  const next = value.slice(0, start) + emoji + value.slice(end);
  if (next.length > maxLength) return false;
  input.value = next;
  const caret = start + emoji.length;
  if (typeof input.setSelectionRange === 'function') {
    try {
      input.setSelectionRange(caret, caret);
    } catch {
      // Non-text input types may not expose a selection range.
    }
  } else {
    input.selectionStart = caret;
    input.selectionEnd = caret;
  }
  const EventCtor = doc?.defaultView?.Event || globalThis.Event;
  const event = typeof EventCtor === 'function'
    ? new EventCtor('input', { bubbles: true })
    : { type: 'input', bubbles: true };
  input.dispatchEvent(event);
  return true;
}

export function createStickerPicker({ doc, button, tr, send, input }) {
  if (!button) return { close() {}, translate() {} };
  const make = (tag, className) => {
    const node = doc.createElement(tag);
    node.className = className;
    if (tag === 'button') node.type = 'button';
    return node;
  };
  const dialog = make('dialog', 'chat-sticker-dialog');
  const header = make('header', 'chat-sticker-header');
  const title = make('h3', 'chat-sticker-title');
  const dismiss = make('button', 'button button-secondary');
  const packs = make('div', 'chat-sticker-packs');
  const emojiPanel = make('div', 'chat-emoji-panel');
  const categories = make('div', 'chat-emoji-categories');
  const emojiGrid = make('div', 'chat-emoji-grid');
  const choices = make('div', 'chat-sticker-choices');
  packs.setAttribute('role', 'group');
  categories.setAttribute('role', 'group');
  emojiGrid.setAttribute('role', 'group');
  emojiPanel.append(categories, emojiGrid);
  header.append(title, dismiss);
  dialog.append(header, packs, emojiPanel, choices);
  // Tab 0 is the emoji grid; tabs 1..stickerPacks.length are the sticker packs.
  let active = 0;
  let activeCategory = 0;
  let tabs = [];
  let categoryButtons = [];

  function close({ restoreFocus = false } = {}) {
    const wasOpen = Boolean(dialog.open);
    if (wasOpen) {
      if (dialog.close) dialog.close();
      else dialog.open = false;
    }
    button.setAttribute('aria-expanded', 'false');
    if (restoreFocus && wasOpen) button.focus?.({ preventScroll: true });
  }

  function tile(className, packId, stickerId, label) {
    const item = make('button', className);
    const img = make('img', 'chat-sticker-art');
    img.alt = label;
    img.src = stickerAssetPath({ packId, stickerId });
    item.title = label;
    item.setAttribute('aria-label', label);
    item.append(img);
    return item;
  }

  // labels.js exposes the vi/en translator only; the Vietnamese tab label has diacritics.
  function emojiLang() {
    return /[^\x00-\x7f]/.test(String(tr('emojiTab') || '')) ? 'vi' : 'en';
  }

  function categoryNames() {
    const lang = emojiLang();
    const labels = String(tr('emojiCategories') || '').split('|').map((name) => name.trim());
    const localized = labels.length === emojiCategories.length ? labels : [];
    return emojiCategories.map((category, index) => (
      localized[index] || category[lang] || category.en || category.vi || category.id
    ));
  }

  function renderEmojiGrid() {
    const lang = emojiLang();
    const index = Math.max(0, Math.min(activeCategory, emojiCategories.length - 1));
    activeCategory = index;
    const category = emojiCategories[index];
    if (!category) {
      emojiGrid.replaceChildren();
      return;
    }
    const label = categoryNames()[index];
    if (label) emojiGrid.setAttribute('aria-label', label);
    emojiGrid.replaceChildren(...category.emojis.map((entry) => {
      const choice = make('button', 'chat-emoji-choice');
      const label = emojiName(entry, lang);
      choice.textContent = entry.emoji;
      choice.dataset.emoji = entry.emoji;
      choice.title = label;
      choice.setAttribute('aria-label', label);
      choice.addEventListener('click', () => {
        if (!dialog.open || button.disabled) return;
        insertEmojiIntoInput(input, entry.emoji, doc);
      });
      return choice;
    }));
  }

  function renderCategories() {
    const names = categoryNames();
    categoryButtons = emojiCategories.map((category, index) => {
      const tab = make('button', 'chat-emoji-category');
      tab.dataset.emojiCategory = category.id;
      tab.textContent = category.icon || '🙂';
      tab.title = names[index];
      tab.setAttribute('aria-label', names[index]);
      tab.setAttribute('aria-pressed', String(index === activeCategory));
      tab.addEventListener('click', () => {
        if (!dialog.open) return;
        activeCategory = index;
        categoryButtons.forEach((item, i) => item.setAttribute('aria-pressed', String(i === index)));
        renderEmojiGrid();
        emojiGrid.scrollTop = 0;
      });
      return tab;
    });
    categories.replaceChildren(...categoryButtons);
  }

  function showPack(packIndex) {
    const packId = stickerPacks[packIndex];
    const tabIndex = packIndex + 1;
    const names = String(tr('stickerNames') || '').split('|');
    choices.replaceChildren(...stickerIds.map((stickerId, i) => {
      const choice = tile('chat-sticker-choice', packId, stickerId, names[i]);
      choice.addEventListener('click', () => {
        if (!dialog.open || button.disabled || active !== tabIndex) return;
        close();
        send(encodeSticker(packId, stickerId));
      });
      return choice;
    }));
    choices.scrollTop = 0;
  }

  function showTab(index) {
    active = Math.max(0, Math.min(index, stickerPacks.length));
    tabs.forEach((tab, i) => tab.setAttribute('aria-pressed', String(i === active)));
    const emojiActive = active === 0;
    emojiPanel.hidden = !emojiActive;
    choices.hidden = emojiActive;
    if (emojiActive) renderEmojiGrid();
    else showPack(active - 1);
  }

  function buildTabs() {
    const emojiTab = make('button', 'chat-emoji-tab');
    const emojiLabel = tr('emojiTab');
    emojiTab.title = emojiLabel;
    emojiTab.setAttribute('aria-label', emojiLabel);
    const icon = make('span', 'chat-emoji-tab-icon');
    icon.setAttribute('aria-hidden', 'true');
    icon.textContent = '😊';
    emojiTab.append(icon);
    emojiTab.addEventListener('click', () => {
      if (!dialog.open) return;
      showTab(0);
    });
    const packNames = String(tr('stickerPacks') || '').split('|');
    const packTabs = stickerPacks.map((packId, index) => {
      const pack = make('button', 'chat-sticker-pack');
      const img = make('img', 'chat-sticker-art');
      img.src = stickerAssetPath({ packId, stickerId: 'hi' });
      img.alt = packNames[index] || packId;
      pack.append(img);
      pack.title = packNames[index] || packId;
      pack.setAttribute('aria-label', packNames[index] || packId);
      pack.addEventListener('click', () => {
        if (!dialog.open) return;
        showTab(index + 1);
      });
      return pack;
    });
    tabs = [emojiTab, ...packTabs];
    packs.replaceChildren(...tabs);
  }

  function translate() {
    close();
    const label = tr('emojiAndStickers');
    title.textContent = label;
    button.title = label;
    button.setAttribute('aria-label', label);
    dialog.setAttribute('aria-label', label);
    packs.setAttribute('aria-label', label);
    categories.setAttribute('aria-label', tr('emojiCategoryLabel'));
    dismiss.textContent = tr('cancel');
  }

  button.addEventListener('click', () => {
    if (button.disabled || dialog.open) return;
    if (!dialog.isConnected) doc.body.append(dialog);
    buildTabs();
    renderCategories();
    showTab(active);
    button.setAttribute('aria-expanded', 'true');
    if (dialog.showModal) dialog.showModal();
    else dialog.open = true;
    tabs[active]?.focus?.({ preventScroll: true });
  });
  dismiss.addEventListener('click', () => close({ restoreFocus: true }));
  dialog.addEventListener('cancel', (event) => {
    event?.preventDefault?.();
    close({ restoreFocus: true });
  });
  dialog.addEventListener('click', (event) => {
    if (event.target !== dialog) return;
    const rect = dialog.getBoundingClientRect?.();
    if (!rect || typeof event.clientX !== 'number' || typeof event.clientY !== 'number') return;
    const outside = event.clientX < rect.left || event.clientX > rect.right
      || event.clientY < rect.top || event.clientY > rect.bottom;
    if (outside) close({ restoreFocus: true });
  });
  dialog.addEventListener('close', () => { if (!dialog.open) close(); });
  translate();
  return { close, translate };
}
