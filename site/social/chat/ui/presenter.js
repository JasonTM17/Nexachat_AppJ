import { parseShared, previewText } from '../../social-location.js';
import { safeTimestampMs } from '../domain/messages.js';

export function parseCallSystemMessage(raw) {
  if (typeof raw !== 'string' || !raw.startsWith('CALL|')) return null;
  const [, endReason = '', durationRaw = '0', callerUserId = '', mediaFlag = ''] = raw.split('|');
  const parsedDuration = Number(durationRaw);
  const durationSec = Number.isFinite(parsedDuration) && parsedDuration >= 0 ? parsedDuration : 0;
  return {
    endReason: String(endReason || '').toUpperCase(),
    durationSec,
    callerUserId: String(callerUserId || ''),
    isVideo: String(mediaFlag || '').toUpperCase() === 'VIDEO',
  };
}

export function formatCallDurationLabel(durationSec) {
  const safe = Number.isFinite(durationSec) && durationSec > 0 ? Math.floor(durationSec) : 0;
  const h = Math.floor(safe / 3600);
  const m = Math.floor((safe % 3600) / 60);
  const s = safe % 60;
  if (h > 0) return `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
  return `${m}:${String(s).padStart(2, '0')}`;
}

export function createPresenter({ tr, getAccount, aliasFor }) {
  function displayNameFor(userId, fallback = '') {
    const base = typeof fallback === 'string' ? fallback : '';
    const label = typeof aliasFor === 'function' ? aliasFor(userId, base) : base;
    return typeof label === 'string' && label.trim() ? label : base;
  }

  function formatRelativeTime(iso) {
    const ms = safeTimestampMs(iso);
    if (!ms) return '';
    const diffSec = Math.max(0, Math.floor((Date.now() - ms) / 1000));
    if (diffSec < 60) return tr('justNow');
    const diffMin = Math.floor(diffSec / 60);
    if (diffMin < 60) return tr('minutesAgo', { count: diffMin });
    const diffHour = Math.floor(diffMin / 60);
    if (diffHour < 24) return tr('hoursAgo', { count: diffHour });
    const diffDay = Math.floor(diffHour / 24);
    return tr('daysAgo', { count: diffDay });
  }

  function peerMemberFor(conv) {
    if (!conv || !Array.isArray(conv.members)) return null;
    if (conv.type === 'DIRECT') {
      return conv.members.find((m) => m && m.userId !== getAccount()?.id) || conv.members[0] || null;
    }
    return null;
  }

  function conversationTitle(conv) {
    if (!conv) return 'NexaChat';
    if (conv.title && conv.title.trim()) return conv.title.trim();
    const peer = peerMemberFor(conv);
    return displayNameFor(peer?.userId, peer?.displayName) || 'NexaChat';
  }

  function conversationAvatarTarget(conv, fallbackName = 'NexaChat') {
    const peer = peerMemberFor(conv);
    const name = (conv?.title && conv.title.trim())
      || displayNameFor(peer?.userId, peer?.displayName)
      || '';
    return {
      displayName: name || fallbackName,
      avatarUrl: conv?.avatarUrl || peer?.avatarUrl || null,
    };
  }

  function describeCallSystemMessage(raw, { isOwn = false, isGroup = false } = {}) {
    const parsed = parseCallSystemMessage(raw);
    if (!parsed) return null;
    const suffix = parsed.isVideo ? 'Video' : 'Audio';
    const media = parsed.isVideo ? 'video' : 'audio';
    const durationLabel = parsed.durationSec > 0 ? formatCallDurationLabel(parsed.durationSec) : '';
    if (parsed.endReason === 'MISSED' || parsed.endReason === 'NO_ANSWER') {
      const label = tr(`callMissed${suffix}`);
      return { media, isVideo: parsed.isVideo, outcome: 'missed', direction: isGroup ? 'group' : (isOwn ? 'outgoing' : 'incoming'), label, durationLabel: '', text: label };
    }
    if (parsed.endReason === 'DECLINED' || parsed.endReason === 'REJECTED' || parsed.endReason === 'BUSY') {
      const label = tr(`callDeclined${suffix}`);
      return { media, isVideo: parsed.isVideo, outcome: 'declined', direction: isGroup ? 'group' : (isOwn ? 'outgoing' : 'incoming'), label, durationLabel: '', text: label };
    }
    if (parsed.endReason === 'CANCELLED' || parsed.endReason === 'CANCELED') {
      const label = tr(`callCancelled${suffix}`);
      return { media, isVideo: parsed.isVideo, outcome: 'cancelled', direction: isGroup ? 'group' : (isOwn ? 'outgoing' : 'incoming'), label, durationLabel: '', text: label };
    }
    const direction = isGroup ? 'group' : (isOwn ? 'outgoing' : 'incoming');
    const label = isGroup
      ? tr(`callGroup${suffix}`)
      : tr(isOwn ? `callOutgoing${suffix}` : `callIncoming${suffix}`);
    return {
      media,
      isVideo: parsed.isVideo,
      outcome: 'completed',
      direction,
      label,
      durationLabel,
      text: durationLabel ? `${label} · ${durationLabel}` : label,
    };
  }

  function formatCallSystemText(raw) {
    const parsed = parseCallSystemMessage(raw);
    if (!parsed) return raw;
    const suffix = parsed.isVideo ? 'Video' : 'Audio';
    if (parsed.endReason === 'MISSED' || parsed.endReason === 'NO_ANSWER') {
      return tr(`callMissed${suffix}`);
    }
    if (parsed.endReason === 'DECLINED' || parsed.endReason === 'REJECTED' || parsed.endReason === 'BUSY') {
      return tr(`callDeclined${suffix}`);
    }
    if (parsed.endReason === 'CANCELLED' || parsed.endReason === 'CANCELED') {
      return tr(`callCancelled${suffix}`);
    }
    const kind = tr(parsed.isVideo ? 'callVideo' : 'callAudio');
    if (parsed.durationSec > 0) {
      return `${kind} · ${formatCallDurationLabel(parsed.durationSec)}`;
    }
    return kind;
  }

  function snippetForConversation(conv) {
    if (!conv) return '';
    if (conv.lastMessageEncrypted) {
      return tr('e2eeSnippet');
    }
    const lm = conv.lastMessage;
    if (!lm) return '';
    if (lm.deletedAt) return tr('recalledMessage');
    const prefix = getAccount() && lm.senderId === getAccount().id ? tr('youPrefix') : '';
    if (lm.contentSnippet && lm.contentSnippet.trim()) {
      const rawSnippet = lm.contentSnippet.trim();
      const text = rawSnippet.startsWith('CALL|') ? formatCallSystemText(rawSnippet) : humanizeSharedText(rawSnippet);
      return `${prefix}${text}`;
    }
    if (lm.type === 'IMAGE') return `${prefix}${tr('photoLabel')}`;
    if (lm.type === 'AUDIO') return `${prefix}${tr('audioLabel')}`;
    if (lm.type === 'VIDEO') return `${prefix}${tr('videoLabel')}`;
    return `${prefix}${tr('attachmentLabel')}`;
  }

  function humanizeSharedText(raw) {
    const shared = parseShared(raw);
    if (!shared) return raw;
    return previewText(shared, {
      locationFallback: tr('locationTitle'),
      stickerLabel: tr('stickerPlaceholder'),
      contactPrefix: tr('contactPrefix'),
    });
  }

  return {
    memberFallback: () => tr('memberFallback'),
    displayNameFor,
    peerMemberFor, conversationTitle, conversationAvatarTarget, formatRelativeTime,
    formatCallSystemText, describeCallSystemMessage, snippetForConversation, humanizeSharedText,
  };
}
