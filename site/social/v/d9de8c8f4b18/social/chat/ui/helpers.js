export function createChatUi({
  doc, makeAvatar,
}) {
  function el(tag, className, text) {
    const node = doc.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined) node.textContent = text;
    return node;
  }

  function avatarNodeFor(userLike, sizeClass = '') {
    if (typeof makeAvatar === 'function') {
      return makeAvatar(userLike, sizeClass);
    }
    const name = (userLike && userLike.displayName) || 'NexaChat';
    const node = el('span', `avatar-initial ${sizeClass}`.trim(), name.slice(0, 2).toUpperCase());
    return node;
  }

  function clearStatus(target) {
    if (!target) return;
    target.textContent = '';
    target.hidden = true;
  }

  function showStatus(target, text, informational = false) {
    if (!target) return;
    target.classList.toggle('info', informational);
    target.textContent = text || '';
    target.hidden = !text;
  }

  return { el, avatarNodeFor, clearStatus, showStatus };
}
