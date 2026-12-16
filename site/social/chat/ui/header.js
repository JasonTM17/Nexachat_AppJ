import { isEncryptedConversation } from '../domain/messages.js';

export function createThreadHeader({
  els, tr, ask, wallpaper, avatarNodeFor, presenter, typingByConv, liveLocationByConv, getState,
}) {
  const { conversationTitle, conversationAvatarTarget } = presenter;
  let lastHeaderAvatarKey = '';

  function renderThreadHeader() {
    const { account, enabled, lang, activeConversationId, conversations } = getState();
    ask.sync(lang);
    const conv = conversations.find((c) => c.id === activeConversationId);
    if (els.wallpaperBtn) {
      els.wallpaperBtn.hidden = !Boolean(enabled && account && conv);
    }
    wallpaper.sync(lang);
    wallpaper.apply(conv || null);
    if (!conv) return;
    if (els.threadAvatar) {
      const target = conversationAvatarTarget(conv);
      const avatarKey = `${conv.id}|${target.displayName || ''}|${target.avatarUrl || ''}`;
      if (avatarKey !== lastHeaderAvatarKey) {
        lastHeaderAvatarKey = avatarKey;
        els.threadAvatar.replaceChildren(avatarNodeFor(target, 'avatar-sm'));
      }
    }
    if (els.threadTitle) {
      els.threadTitle.textContent = conversationTitle(conv);
    }
    const encrypted = isEncryptedConversation(conv);
    const kind = String(conv.type || '').toUpperCase();
    const isGroup = kind === 'GROUP';
    const isDirect = kind === 'DIRECT';
    const canCall = Boolean(enabled && account && (isDirect || isGroup) && !encrypted);
    if (els.callAudioBtn) {
      els.callAudioBtn.hidden = !canCall;
      const audioLabel = tr('callAudioBtn');
      els.callAudioBtn.setAttribute('aria-label', audioLabel);
      els.callAudioBtn.title = audioLabel;
    }
    if (els.callVideoBtn) {
      els.callVideoBtn.hidden = !canCall;
      const videoLabel = tr('callVideoBtn');
      els.callVideoBtn.setAttribute('aria-label', videoLabel);
      els.callVideoBtn.title = videoLabel;
    }
    if (els.groupInfoBtn) {
      els.groupInfoBtn.hidden = !(enabled && account && isGroup);
      const infoLabel = tr('groupInfoBtn');
      els.groupInfoBtn.setAttribute('aria-label', infoLabel);
      els.groupInfoBtn.title = infoLabel;
    }
    if (els.e2eeBadge) {
      els.e2eeBadge.hidden = !encrypted;
    }
    if (els.e2eeNotice) {
      els.e2eeNotice.hidden = !encrypted;
      if (encrypted) els.e2eeNotice.textContent = tr('e2eeNotice');
    }
    if (els.threadStatus) {
      const typing = typingByConv.get(conv.id);
      const liveLoc = liveLocationByConv.get(conv.id);
      const liveExpired = liveLoc?.expiresAt && Number.isFinite(Date.parse(liveLoc.expiresAt))
        && Date.parse(liveLoc.expiresAt) <= Date.now();
      if (liveExpired) {
        liveLocationByConv.delete(conv.id);
      }
      if (typing) {
        els.threadStatus.textContent = tr(typing.members.size > 1 ? 'typingTogether' : 'typing', { name: typing.name });
        els.threadStatus.dataset.online = '1';
      } else if (liveLoc && !liveExpired && liveLoc.status === 'ACTIVE') {
        els.threadStatus.textContent = tr('liveLocationActive');
        els.threadStatus.dataset.online = '1';
      } else if (conv.type === 'DIRECT') {
        const online = Boolean(conv.peerPresence?.online);
        els.threadStatus.textContent = online ? tr('online') : tr('offline');
        els.threadStatus.dataset.online = online ? '1' : '0';
      } else {
        const count = Array.isArray(conv.members) ? conv.members.length : 0;
        els.threadStatus.textContent = tr('groupSubtitle', { count });
        els.threadStatus.dataset.online = '0';
      }
    }
  }

  return { renderThreadHeader, clear() { lastHeaderAvatarKey = ''; } };
}
