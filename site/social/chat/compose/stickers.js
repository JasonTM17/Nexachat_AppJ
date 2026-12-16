import { stickerAssetPath, stickerPacks, stickerIds } from '../domain/attachments.js';
import { encodeSticker } from '../../social-location.js';

export function createStickerPicker({ doc, button, tr, send }) {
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
  const choices = make('div', 'chat-sticker-choices');
  header.append(title, dismiss);
  dialog.append(header, packs, choices);
  let active = 0;

  function close() {
    if (dialog.open) {
      if (dialog.close) dialog.close();
      else dialog.open = false;
    }
    button.setAttribute('aria-expanded', 'false');
  }

  function tile(className, packId, stickerId, label) {
    const item = make('button', className);
    const img = make('img', 'chat-sticker-art');
    img.alt = label;
    img.src = stickerAssetPath({ packId, stickerId });
    item.title = label;
    item.append(img);
    return item;
  }

  function showPack(index) {
    active = index;
    const packId = stickerPacks[index];
    Array.from(packs.children).forEach((pack, i) => pack.setAttribute('aria-pressed', String(i === index)));
    const names = tr('stickerNames').split('|');
    choices.replaceChildren(...stickerIds.map((stickerId, i) => {
      const choice = tile('chat-sticker-choice', packId, stickerId, names[i]);
      choice.addEventListener('click', () => {
        if (!dialog.open || button.disabled || active !== index) return;
        close();
        send(encodeSticker(packId, stickerId));
      });
      return choice;
    }));
    choices.scrollTop = 0;
  }

  function translate() {
    close();
    title.textContent = button.title = tr('stickers');
    button.setAttribute('aria-label', button.title);
    dialog.setAttribute('aria-label', button.title);
    dismiss.textContent = tr('cancel');
  }

  button.addEventListener('click', () => {
    if (button.disabled || dialog.open) return;
    if (!dialog.isConnected) doc.body.append(dialog);
    const names = tr('stickerPacks').split('|');
    packs.replaceChildren(...stickerPacks.map((packId, i) => {
      const pack = tile('chat-sticker-pack', packId, 'hi', names[i]);
      pack.addEventListener('click', () => showPack(i));
      return pack;
    }));
    showPack(active);
    button.setAttribute('aria-expanded', 'true');
    if (dialog.showModal) dialog.showModal();
    else dialog.open = true;
    packs.children[active]?.focus?.();
  });
  dismiss.addEventListener('click', close);
  dialog.addEventListener('close', () => { if (!dialog.open) close(); });
  translate();
  return { close, translate };
}
