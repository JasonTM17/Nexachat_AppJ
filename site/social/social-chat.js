import { SocialApiError, SocialSessionError } from './social-client.js';
import { initChatAsk } from './social-ask.js';
import { initChatWallpaper } from './social-wallpaper.js';
import { initSocialCall } from './social-call.js';
import { createStompClient, resolveDefaultStompUrl } from './social-stomp.js';
import { parseShared, encodeLocation, previewText, coordinates, formatCoordinate, isStructuredWireToken } from './social-location.js';
import { tileFor } from './social-map.js';

const REACTION_EMOJIS = ['👍', '❤️', '😂', '😮', '😢', '🙏'];
const SYNC_POLL_INTERVAL_MS = 8000;
const SYNC_BATCH_LIMIT = 100;
const TYPING_THROTTLE_MS = 2000;
const TYPING_EXPIRE_MS = 4500;
const PAGE_LIMIT = 40;
const MAX_CHAT_ATTACHMENT_BYTES = 25 * 1024 * 1024;
const DRAFT_STORAGE_PREFIX = 'nexachat.chat.drafts.v1.';
const MAX_STORED_DRAFTS = 100;
const MAX_PINNED_PREVIEW_CHARS = 160;
const PRESENCE_DEBOUNCE_MS = 500;
const PRESENCE_HEARTBEAT_MS = 60000;
const LOCATION_TILE_CACHE_LIMIT = 40;
const ATTACHMENT_URL_CACHE_LIMIT = 48;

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

const UUID_RE = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const IMAGE_MIME_TYPES = new Set(['image/jpeg', 'image/png', 'image/webp', 'image/gif']);

function messageTypeForMime(mimeType) {
  const mime = String(mimeType || '').toLowerCase();
  if (mime.startsWith('image/')) return 'IMAGE';
  if (mime.startsWith('video/')) return 'VIDEO';
  if (mime.startsWith('audio/')) return 'AUDIO';
  return 'FILE';
}

const LABELS = {
  vi: {
    inboxHeading: 'Tin nhắn',
    newChat: 'Nhắn mới',
    newGroup: 'Nhóm mới',
    cancel: 'Hủy',
    filterAll: 'Tất cả',
    filterUnread: 'Chưa đọc',
    filterArchived: 'Lưu trữ',
    filterGroups: 'Nhóm',
    filterLabel: 'Lọc tin nhắn',
    searchLabel: 'Tìm cuộc trò chuyện',
    newSearchLabel: 'Tìm người theo tên hoặc số điện thoại',
    searchPlaceholder: 'Tìm cuộc trò chuyện…',
    newSearchPlaceholder: 'Tìm người theo tên hoặc số…',
    loadingInbox: 'Đang tải hộp thư…',
    inboxEmpty: 'Chưa có cuộc trò chuyện nào. Chọn Nhắn mới để bắt đầu.',
    inboxNoMatches: 'Không có cuộc trò chuyện phù hợp với tìm kiếm.',
    unreadEmpty: 'Không có tin nhắn chưa đọc.',
    archivedEmpty: 'Chưa có lưu trữ.',
    groupsEmpty: 'Chưa có nhóm nào.',
    inboxError: 'Không thể tải danh sách tin nhắn.',
    inboxRefreshError: 'Chưa cập nhật được hộp thư. Bạn vẫn có thể mở các cuộc trò chuyện đã tải.',
    archivedLoadError: 'Không tải được hội thoại đã lưu trữ.',
    archivedRefreshError: 'Chưa cập nhật được hội thoại đã lưu trữ.',
    tryAgain: 'Thử lại',
    contactsHeading: 'Danh bạ gợi ý',
    noSearchUsers: 'Không tìm thấy người dùng phù hợp.',
    noSuggestedContacts: 'Chưa có liên hệ gợi ý. Bạn có thể tìm theo tên hoặc số điện thoại.',
    searchUsersError: 'Chưa tìm kiếm được người dùng.',
    contactsError: 'Chưa tải được danh bạ gợi ý.',
    searchingUsers: 'Đang tìm người dùng…',
    loadingContacts: 'Đang tải danh bạ gợi ý…',
    backToInbox: 'Hộp thư',
    emptyThreadHeading: 'Chọn một cuộc trò chuyện',
    emptyThreadBody: 'Tin nhắn được đồng bộ tức thì với ứng dụng NexaChat trên điện thoại.',
    loadOlder: 'Tải tin nhắn cũ hơn',
    loadingMessages: 'Đang tải tin nhắn…',
    newMessage: 'Tin nhắn mới',
    historyError: 'Không thể tải tin nhắn.',
    retryHistory: 'Tải lại tin nhắn',
    noMessages: 'Chưa có tin nhắn. Hãy gửi lời chào!',
    composerLabel: 'Nhập tin nhắn',
    composerPlaceholder: 'Nhập tin nhắn…',
    memberFallback: 'Thành viên',
    youFallback: 'Bạn',
    mediaLoadFailed: 'Không thể tải tệp phương tiện.',
    reactWithEmoji: 'Thả cảm xúc {emoji}',
    reactionPickerLabel: 'Chọn cảm xúc',
    send: 'Gửi',
    sending: 'Đang gửi…',
    attachFile: 'Đính kèm',
    removeAttachment: 'Gỡ tệp',
    cancelContext: 'Hủy',
    replyingTo: 'Đang trả lời {name}',
    editingMessage: 'Đang sửa tin nhắn',
    replyAction: 'Trả lời',
    messageActions: 'Tùy chọn tin nhắn',
    editAction: 'Sửa',
    recallAction: 'Thu hồi',
    reactAction: 'Thả cảm xúc',
    downloadFile: 'Tải xuống {name}',
    viewImage: 'Ảnh đính kèm',
    openImageLightbox: 'Xem ảnh phóng to',
    lightboxDownload: 'Tải xuống',
    lightboxClose: 'Đóng',
    callAudioBtn: 'Gọi thoại',
    callVideoBtn: 'Gọi video',
    attachmentImageAlt: 'Ảnh trong tin nhắn',
    recalledMessage: 'Tin nhắn đã được thu hồi',
    callAudio: 'Cuộc gọi thoại',
    callVideo: 'Cuộc gọi video',
    callMissedAudio: 'Cuộc gọi thoại nhỡ',
    callMissedVideo: 'Cuộc gọi video nhỡ',
    callDeclinedAudio: 'Cuộc gọi thoại bị từ chối',
    callDeclinedVideo: 'Cuộc gọi video bị từ chối',
    callCancelledAudio: 'Cuộc gọi thoại đã hủy',
    callCancelledVideo: 'Cuộc gọi video đã hủy',
    stickerPlaceholder: '[Nhãn dán]',
    contactPrefix: 'Liên hệ: ',
    liveLocationActive: 'Đang chia sẻ vị trí trực tiếp',
    editedTag: 'đã sửa',
    readTag: 'Đã xem',
    deliveredTag: 'Đã nhận',
    sentTag: 'Đã gửi',
    online: 'Đang hoạt động',
    offline: 'Ngoại tuyến',
    typing: '{name} đang nhập…',
    groupSubtitle: '{count} thành viên',
    syncLive: 'Trực tuyến',
    syncConnecting: 'Đang kết nối…',
    syncFallback: 'Đang đồng bộ nền',
    e2eeBadge: 'E2EE',
    e2eeNotice: 'Cuộc trò chuyện này bật mã hóa đầu cuối (E2EE). Để bảo vệ khóa riêng tư, bạn chỉ có thể đọc thông tin đồng bộ cơ bản trên web và nhắn tin đầy đủ trên ứng dụng Android.',
    e2eeSnippet: 'Tin nhắn được mã hóa đầu cuối',
    emptyDraftError: 'Hãy nhập tin nhắn hoặc chọn tệp để gửi.',
    fileTooLarge: 'Giới hạn mỗi tệp trên web là 25 MB. Hãy chọn tệp nhỏ hơn.',
    uploadTooLarge: 'Tệp quá lớn để gửi. Hãy chọn tệp nhỏ hơn hoặc gỡ tệp.',
    uploadTypeNotSupported: 'Định dạng tệp này chưa được hỗ trợ. Hãy chọn tệp khác hoặc gỡ tệp.',
    sendFailed: 'Chưa gửi được tin nhắn. Hãy thử lại.',
    editFailed: 'Chưa cập nhật được tin nhắn.',
    recallFailed: 'Chưa thu hồi được tin nhắn.',
    recallExpired: 'Tin nhắn này đã quá thời hạn thu hồi.',
    reactFailed: 'Chưa cập nhật được cảm xúc.',
    pinFailed: 'Chưa cập nhật được ghim. Hãy thử lại.',
    pinLimit: 'Chỉ ghim được tối đa 3 tin nhắn.',
    pinNotAdmin: 'Chỉ quản trị viên nhóm mới ghim được tin nhắn.',
    pinnedMessageUnavailable: 'Không tìm thấy tin nhắn đã ghim.',
    openDmFailed: 'Không thể mở cuộc trò chuyện với người dùng này.',
    downloadFailed: 'Không thể tải tệp xuống.',
    pinnedTag: 'Ghim',
    pinAction: 'Ghim tin nhắn',
    unpinAction: 'Bỏ ghim tin nhắn',
    pinnedBannerTag: 'Đã ghim',
    pinnedBannerAria: 'Đã ghim {position}/{total}: {preview}',
    pinnedBannerSingleAria: 'Đã ghim: {preview}',
    archiveAction: 'Lưu trữ',
    unarchiveAction: 'Bỏ lưu trữ',
    archiveFailed: 'Chưa lưu trữ được cuộc trò chuyện. Hãy thử lại.',
    unarchiveFailed: 'Chưa bỏ lưu trữ được cuộc trò chuyện. Hãy thử lại.',
    archivedNotice: 'Đã lưu trữ cuộc trò chuyện.',
    unarchivedNotice: 'Đã bỏ lưu trữ cuộc trò chuyện.',
    closeDialog: 'Đóng',
    groupNameLabel: 'Tên nhóm',
    groupMembersLabel: 'Thành viên',
    groupMembersHelp: 'Chọn ít nhất 2 người.',
    groupSelectedCount: 'Đã chọn {count} người',
    groupRemoveMember: 'Bỏ chọn {name}',
    groupCreate: 'Tạo nhóm',
    groupCreateSending: 'Đang tạo nhóm…',
    groupTitleRequired: 'Hãy nhập tên nhóm.',
    groupTitleTooLong: 'Tên nhóm tối đa 80 ký tự.',
    groupMembersRequired: 'Chọn ít nhất 2 thành viên khác.',
    groupCreateInvalid: 'Kiểm tra tên nhóm và thành viên rồi thử lại.',
    groupCreateFailed: 'Không tạo được nhóm. Hãy thử lại.',
    youPrefix: 'Bạn: ',
    attachmentLabel: 'Tệp đính kèm',
    photoLabel: 'Hình ảnh',
    audioLabel: 'Tin nhắn thoại',
    videoLabel: 'Video',
    encryptedShort: 'Tin nhắn mã hóa',
    justNow: 'Vừa xong',
    minutesAgo: '{count} phút',
    hoursAgo: '{count} giờ',
    daysAgo: '{count} ngày',
    locationTitle: 'Vị trí',
    openMap: 'Mở bản đồ',
    attachMenuLabel: 'Đính kèm',
    attachMenuFile: 'Tệp',
    attachMenuLocation: 'Vị trí',
    locationConfirmTitle: 'Gửi vị trí hiện tại',
    locationLabelHint: 'Nhãn (tùy chọn)',
    locationFetching: 'Đang xác định vị trí…',
    locationDenied: 'Bạn đã chặn quyền vị trí. Hãy bật trong cài đặt trình duyệt.',
    locationUnavailable: 'Không xác định được vị trí của bạn.',
    locationUnsupported: 'Trình duyệt không hỗ trợ định vị.',
    locationSend: 'Gửi vị trí',
    locationCancel: 'Hủy',
  },
  en: {
    inboxHeading: 'Messages',
    newChat: 'New chat',
    newGroup: 'New group',
    cancel: 'Cancel',
    filterAll: 'All',
    filterUnread: 'Unread',
    filterArchived: 'Archived',
    filterGroups: 'Groups',
    filterLabel: 'Filter messages',
    searchLabel: 'Search conversations',
    newSearchLabel: 'Find people by name or phone number',
    searchPlaceholder: 'Search conversations…',
    newSearchPlaceholder: 'Find someone by name or phone…',
    loadingInbox: 'Loading conversations…',
    inboxEmpty: 'No conversations yet. Choose New chat to start one.',
    inboxNoMatches: 'No conversations match your search.',
    unreadEmpty: 'No unread messages.',
    archivedEmpty: 'No archived chats.',
    groupsEmpty: 'No group chats.',
    inboxError: 'Could not load conversations.',
    inboxRefreshError: 'Could not refresh your inbox. You can still open conversations already loaded.',
    archivedLoadError: 'Could not load archived conversations.',
    archivedRefreshError: 'Could not refresh archived conversations.',
    tryAgain: 'Try again',
    contactsHeading: 'Suggested contacts',
    noSearchUsers: 'No matching users found.',
    noSuggestedContacts: 'No suggested contacts yet. You can search by name or phone number.',
    searchUsersError: 'Could not search for people.',
    contactsError: 'Could not load suggested contacts.',
    searchingUsers: 'Searching for people…',
    loadingContacts: 'Loading suggested contacts…',
    backToInbox: 'Inbox',
    emptyThreadHeading: 'Select a conversation',
    emptyThreadBody: 'Messages stay synchronized live with your NexaChat mobile app.',
    loadOlder: 'Load older messages',
    loadingMessages: 'Loading messages…',
    newMessage: 'New message',
    historyError: 'Could not load messages.',
    retryHistory: 'Retry loading messages',
    noMessages: 'No messages yet. Say hello!',
    composerLabel: 'Write a message',
    composerPlaceholder: 'Write a message…',
    memberFallback: 'Member',
    youFallback: 'You',
    mediaLoadFailed: 'Could not load media.',
    reactWithEmoji: 'React with {emoji}',
    reactionPickerLabel: 'Choose a reaction',
    send: 'Send',
    sending: 'Sending…',
    attachFile: 'Attach',
    removeAttachment: 'Remove file',
    cancelContext: 'Cancel',
    replyingTo: 'Replying to {name}',
    editingMessage: 'Editing message',
    replyAction: 'Reply',
    messageActions: 'Message options',
    editAction: 'Edit',
    recallAction: 'Recall',
    reactAction: 'React',
    downloadFile: 'Download {name}',
    viewImage: 'Attached image',
    openImageLightbox: 'View full image',
    lightboxDownload: 'Download',
    lightboxClose: 'Close',
    callAudioBtn: 'Voice call',
    callVideoBtn: 'Video call',
    attachmentImageAlt: 'Image attachment',
    recalledMessage: 'Message recalled',
    callAudio: 'Voice call',
    callVideo: 'Video call',
    callMissedAudio: 'Missed voice call',
    callMissedVideo: 'Missed video call',
    callDeclinedAudio: 'Declined voice call',
    callDeclinedVideo: 'Declined video call',
    callCancelledAudio: 'Cancelled voice call',
    callCancelledVideo: 'Cancelled video call',
    stickerPlaceholder: '[Sticker]',
    contactPrefix: 'Contact: ',
    liveLocationActive: 'Sharing live location',
    editedTag: 'edited',
    readTag: 'Seen',
    deliveredTag: 'Delivered',
    sentTag: 'Sent',
    online: 'Active now',
    offline: 'Offline',
    typing: '{name} is typing…',
    groupSubtitle: '{count} members',
    syncLive: 'Live',
    syncConnecting: 'Connecting…',
    syncFallback: 'Sync fallback',
    e2eeBadge: 'E2EE',
    e2eeNotice: 'This conversation uses end-to-end encryption (E2EE). Web Messenger stays read-only to protect your device keys; send encrypted messages from the Android app.',
    e2eeSnippet: 'End-to-end encrypted message',
    emptyDraftError: 'Enter a message or attach a file before sending.',
    fileTooLarge: 'The web upload limit is 25 MB per file. Choose a smaller file.',
    uploadTooLarge: 'This file is too large to send. Choose a smaller file or remove it.',
    uploadTypeNotSupported: 'This file type is not supported. Choose a different file or remove it.',
    sendFailed: 'Could not send message. Please try again.',
    editFailed: 'Could not update message.',
    recallFailed: 'Could not recall message.',
    recallExpired: 'The time limit for recalling this message has passed.',
    reactFailed: 'Could not toggle reaction.',
    pinFailed: 'Could not update the pin. Please try again.',
    pinLimit: 'You can pin at most 3 messages.',
    pinNotAdmin: 'Only group admins can pin messages.',
    pinnedMessageUnavailable: 'Pinned message is not available.',
    openDmFailed: 'Could not open direct conversation.',
    downloadFailed: 'Could not download file.',
    pinnedTag: 'Pinned',
    pinAction: 'Pin message',
    unpinAction: 'Unpin message',
    pinnedBannerTag: 'Pinned',
    pinnedBannerAria: 'Pinned {position} of {total}: {preview}',
    pinnedBannerSingleAria: 'Pinned: {preview}',
    archiveAction: 'Archive',
    unarchiveAction: 'Unarchive',
    archiveFailed: 'Could not archive the conversation. Please try again.',
    unarchiveFailed: 'Could not unarchive the conversation. Please try again.',
    archivedNotice: 'Conversation archived.',
    unarchivedNotice: 'Conversation unarchived.',
    closeDialog: 'Close',
    groupNameLabel: 'Group name',
    groupMembersLabel: 'Members',
    groupMembersHelp: 'Choose at least 2 people.',
    groupSelectedCount: '{count} selected',
    groupRemoveMember: 'Remove {name}',
    groupCreate: 'Create group',
    groupCreateSending: 'Creating group…',
    groupTitleRequired: 'Enter a group name.',
    groupTitleTooLong: 'Group name must be 80 characters or fewer.',
    groupMembersRequired: 'Choose at least 2 other members.',
    groupCreateInvalid: 'Check the group name and members and try again.',
    groupCreateFailed: 'Could not create the group. Please try again.',
    youPrefix: 'You: ',
    attachmentLabel: 'Attachment',
    photoLabel: 'Photo',
    audioLabel: 'Voice message',
    videoLabel: 'Video',
    encryptedShort: 'Encrypted message',
    justNow: 'Just now',
    minutesAgo: '{count}m',
    hoursAgo: '{count}h',
    daysAgo: '{count}d',
    locationTitle: 'Location',
    openMap: 'Open map',
    attachMenuLabel: 'Attach',
    attachMenuFile: 'File',
    attachMenuLocation: 'Location',
    locationConfirmTitle: 'Send current location',
    locationLabelHint: 'Label (optional)',
    locationFetching: 'Locating…',
    locationDenied: 'You blocked location access. Enable it in browser settings.',
    locationUnavailable: 'Could not determine your location.',
    locationUnsupported: 'This browser does not support geolocation.',
    locationSend: 'Send location',
    locationCancel: 'Cancel',
  },
};

function formatTemplate(template, vars = {}) {
  return String(template || '').replace(/\{(\w+)\}/g, (_, key) => (
    vars[key] === undefined || vars[key] === null ? '' : String(vars[key])
  ));
}

function safeTimestampMs(isoOrNum) {
  if (typeof isoOrNum === 'number' && Number.isFinite(isoOrNum)) {
    return isoOrNum;
  }
  const parsed = Date.parse(isoOrNum);
  return Number.isFinite(parsed) ? parsed : 0;
}

function sortConversations(items) {
  return [...items].sort((a, b) => {
    const aPinned = Boolean(a.pinned);
    const bPinned = Boolean(b.pinned);
    if (aPinned !== bPinned) {
      return aPinned ? -1 : 1;
    }
    if (aPinned && bPinned) {
      const pDiff = safeTimestampMs(b.pinnedAt) - safeTimestampMs(a.pinnedAt);
      if (pDiff !== 0) return pDiff;
    }
    const aTime = safeTimestampMs(a.lastMessage?.createdAt || a.pinnedAt || 0);
    const bTime = safeTimestampMs(b.lastMessage?.createdAt || b.pinnedAt || 0);
    return bTime - aTime;
  });
}

function sortMessages(messages) {
  return [...messages].sort((a, b) => {
    const aSeq = Number.isFinite(a.seq) ? a.seq : Number.MAX_SAFE_INTEGER;
    const bSeq = Number.isFinite(b.seq) ? b.seq : Number.MAX_SAFE_INTEGER;
    if (aSeq !== bSeq) return aSeq - bSeq;
    const tDiff = safeTimestampMs(a.createdAt) - safeTimestampMs(b.createdAt);
    if (tDiff !== 0) return tDiff;
    return String(a.id || '').localeCompare(String(b.id || ''));
  });
}

function isEncryptedConversation(conv) {
  return Boolean(conv && (conv.e2eeEnabled === true || conv.encryption));
}

function isEncryptedMessage(msg) {
  return Boolean(msg && (msg.encryption || (Array.isArray(msg.e2eeEnvelopes) && msg.e2eeEnvelopes.length > 0)));
}

const IMAGE_EXT_RE = /\.(?:jpe?g|png|webp|gif|avif|bmp)$/;
const VIDEO_EXT_RE = /\.(?:mp4|webm|mov|m4v)$/;
const AUDIO_EXT_RE = /\.(?:mp3|ogg|oga|m4a|wav|aac|opus)$/;

function attachmentMediaKind(att) {
  const mime = String(att?.mimeType || '').toLowerCase();
  const name = String(att?.originalName || '').toLowerCase();
  if (IMAGE_MIME_TYPES.has(mime) || mime.startsWith('image/') || IMAGE_EXT_RE.test(name)) return 'IMAGE';
  if (mime.startsWith('video/') || VIDEO_EXT_RE.test(name)) return 'VIDEO';
  if (mime.startsWith('audio/') || AUDIO_EXT_RE.test(name)) return 'AUDIO';
  return 'FILE';
}

function filenameStem(name) {
  const lower = String(name || '').trim().toLowerCase();
  const dot = lower.lastIndexOf('.');
  return dot > 0 ? lower.slice(0, dot) : lower;
}

function isRedundantAttachmentFilename(msg) {
  if (!msg || typeof msg.content !== 'string' || !Array.isArray(msg.attachments) || msg.attachments.length === 0) {
    return false;
  }
  const text = msg.content.trim();
  if (!text || /\s/.test(text) || isStructuredWireToken(text)) {
    return false;
  }
  const textLower = text.toLowerCase();
  const textStem = filenameStem(textLower);
  const textIsMediaName = IMAGE_EXT_RE.test(textLower) || VIDEO_EXT_RE.test(textLower) || AUDIO_EXT_RE.test(textLower);
  return msg.attachments.some((att) => {
    const attName = String(att?.originalName || '').trim().toLowerCase();
    if (!attName) return false;
    if (textLower === attName) return true;
    const attKind = attachmentMediaKind(att);
    return textIsMediaName && attKind !== 'FILE' && textStem && textStem === filenameStem(attName);
  });
}

function resolveAttachmentPath(url) {
  const raw = String(url || '').trim();
  if (!raw) return null;
  if (raw.startsWith('/api/v1/attachments/')) {
    return raw.replace('/api/v1/attachments/', '/api/social/v1/chat/attachments/').replace(/\/content$/, '');
  }
  if (raw.startsWith('/api/social/v1/chat/attachments/')) {
    return raw.replace(/\/content$/, '');
  }
  if (UUID_RE.test(raw)) {
    return `/api/social/v1/chat/attachments/${raw}`;
  }
  return null;
}

function normalizeReactions(rawReactions, currentUserId) {
  if (!Array.isArray(rawReactions)) return [];
  return rawReactions
    .filter((entry) => entry && typeof entry.emoji === 'string' && Number(entry.count) > 0)
    .map((entry) => {
      const userIds = Array.isArray(entry.userIds) ? entry.userIds : null;
      const byMe = typeof entry.byMe === 'boolean'
        ? entry.byMe
        : Boolean(currentUserId && userIds && userIds.includes(currentUserId));
      return {
        emoji: entry.emoji,
        count: Number(entry.count),
        byMe,
      };
    });
}

function formatBytes(size) {
  const bytes = Number(size || 0);
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

export function initSocialChat({
  document: doc,
  window: win,
  client,
  stompFactory = createStompClient,
  makeAvatar,
  makeId = () => (globalThis.crypto?.randomUUID ? globalThis.crypto.randomUUID() : `msg-${Date.now()}-${Math.random().toString(16).slice(2)}`),
  onUnreadChange = () => {},
  onViewChange = () => {},
  onSessionExpired = () => {},
  URLImpl = (win && win.URL) || globalThis.URL,
  FormDataImpl = (win && win.FormData) || globalThis.FormData,
  WebSocketImpl = (win && win.WebSocket) || globalThis.WebSocket,
  setTimer = (fn, ms) => setTimeout(fn, ms),
  clearTimer = (id) => clearTimeout(id),
  setIntervalFn = (fn, ms) => setInterval(fn, ms),
  clearIntervalFn = (id) => clearInterval(id),
  PeerConnectionImpl,
  mediaDevices,
  AudioContextImpl,
  maxAttachmentBytes = MAX_CHAT_ATTACHMENT_BYTES,
  storage = null,
} = {}) {
  let lang = 'vi';
  let account = null;
  let enabled = false;
  let activeView = 'feed'; // 'feed' | 'chat'
  let mobileView = 'inbox';
  let pageForeground = true;
  let sessionEpoch = 0;

  let conversations = [];
  let activeConversationId = null;
  let threadSelection = 0;
  let locationRequestSeq = 0;
  let filterMode = 'all'; // 'all' | 'unread' | 'archived' | 'groups'
  let searchTerm = '';
  let archivedConversationsLoaded = false;
  let archivedConversationsLoading = false;
  let archivedConversationsFailed = false;
  let archivedFetchPromise = null;
  let messagesByConv = new Map();
  let hasOlderByConv = new Map();
  const nextBeforeSeqByConv = new Map();
  const threadLoads = new Map();
  const failedHistory = new Set();
  const renderedThreads = new Set();
  const staleRenderedThreads = new Set();
  let inboxLoaded = false;
  let loadingInbox = false;
  let inboxRefreshPromise = null;
  let inboxLoadFailed = false;
  const pendingOpenedConvs = new Map();
  let lastSyncIso = null;
  let deltaSyncPromise = null;

  let syncStatus = 'connecting'; // 'live' | 'connecting' | 'fallback'
  let stompClient = null;
  let syncPollTimer = null;
  let subscribedTopicId = null;
  let lastAuthRefreshAttemptAt = 0;
  let typingByConv = new Map(); // convId -> { name, timerId }
  let readReceiptByConv = new Map(); // convId -> maxSeq
  let deliveredReceiptByConv = new Map(); // convId -> maxSeq
  let lastTypingSentAt = 0;
  const pinsByConv = new Map(); // convId -> [{ messageId, pinnedBy, pinnedAt, message }]
  const pinIndexByConv = new Map(); // convId -> banner position
  const pinLoadSeqByConv = new Map(); // convId -> latest load token
  const pinningMessageIds = new Set();
  const archivingConversations = new Set();
  let threadActionStatusKey = null;
  let threadActionStatusTimer = null;

  let contextMode = null; // null | { kind: 'reply' | 'edit', message }
  let pendingFile = null;
  let pendingFileRejection = null;
  let composerStatusKey = null;
  const drafts = new Map();
  const submitting = new Set();
  let openOptionsMessageId = null;
  let openReactionMessageId = null;
  let newDmOpen = false;
  let newDmTimer = null;
  let newDmSeq = 0;
  let newDmContacts = null;
  let newDmStatusKey = null;
  let newGroupOpen = false;
  let groupSubmitting = false;
  let groupSelectedMembers = new Map(); // userId -> person
  let groupContacts = null;
  let groupSearchSeq = 0;
  let groupSearchTimer = null;
  let groupStatusKey = null;
  let groupStatusError = false;

  let draftStorage = null;
  try {
    draftStorage = storage || win?.localStorage || globalThis.localStorage || null;
  } catch {
    draftStorage = null;
  }

  const attachmentUrls = new Map(); // attachmentPath -> { promise, objectUrl }
  const displayedAttachmentPaths = new Set();
  const objectUrls = new Set();
  const locationTileBlobs = new Map(); // "z/x/y" -> Promise<Blob>
  const locationObjectUrls = new Set();
  let locationRenderSeq = 0;
  const liveLocationByConv = new Map(); // convId -> { sessionId, userId, lat, lon, expiresAt, status }
  let presenceDebounceTimer = null;
  let presenceHeartbeatTimer = null;
  let activePresenceConvId = null;
  let lastHeaderAvatarKey = '';
  let lightboxState = null;

  const $ = (id) => (doc ? doc.getElementById(id) : null);

  const els = {
    workspaceSection: $('messenger-workspace'),
    inboxPane: $('chat-inbox-pane'),
    threadPane: $('chat-thread-pane'),
    newBtn: $('chat-new-btn'),
    syncStatus: $('chat-sync-status'),
    filterTabs: $('chat-filter-tabs'),
    filterAll: $('chat-filter-all'),
    filterUnread: $('chat-filter-unread'),
    filterArchived: $('chat-filter-archived'),
    filterGroups: $('chat-filter-groups'),
    newGroupBtn: $('chat-new-group-btn'),
    newGroupDialog: $('chat-new-group-dialog'),
    newGroupForm: $('chat-new-group-form'),
    newGroupClose: $('chat-new-group-close'),
    newGroupTitleInput: $('chat-new-group-title-input'),
    newGroupSelected: $('chat-new-group-selected'),
    newGroupSelectedCount: $('chat-new-group-selected-count'),
    newGroupSearchInput: $('chat-new-group-search'),
    newGroupResults: $('chat-new-group-results'),
    newGroupStatus: $('chat-new-group-status'),
    newGroupCancel: $('chat-new-group-cancel'),
    newGroupCreate: $('chat-new-group-create'),
    searchInput: $('chat-search-input'),
    newPanel: $('chat-new-panel'),
    newSearchInput: $('chat-new-search-input'),
    newResults: $('chat-new-results'),
    inboxStatus: $('chat-inbox-status'),
    inboxRetry: $('chat-inbox-retry'),
    inboxList: $('chat-inbox-list'),
    threadEmpty: $('chat-thread-empty'),
    threadActive: $('chat-thread-active'),
    backBtn: $('chat-back-btn'),
    threadAvatar: $('chat-thread-avatar'),
    threadTitle: $('chat-thread-title'),
    threadStatus: $('chat-thread-status'),
    e2eeBadge: $('chat-e2ee-badge'),
    callAudioBtn: $('chat-call-audio-btn'),
    callVideoBtn: $('chat-call-video-btn'),
    archiveBtn: $('chat-archive-btn'),
    pinnedBanner: $('chat-pinned-banner'),
    pinnedBannerTag: $('chat-pinned-banner-tag'),
    pinnedBannerText: $('chat-pinned-banner-text'),
    pinnedBannerCount: $('chat-pinned-banner-count'),
    threadActionStatus: $('chat-thread-action-status'),
    wallpaperBtn: $('chat-wallpaper-btn'),
    imageLightbox: $('chat-image-lightbox'),
    imageLightboxImg: $('chat-image-lightbox-img'),
    imageLightboxCaption: $('chat-image-lightbox-caption'),
    imageLightboxDownload: $('chat-image-lightbox-download'),
    imageLightboxClose: $('chat-image-lightbox-close'),
    loadOlderBtn: $('chat-load-older'),
    messagesScroll: $('chat-messages-scroll'),
    messagesList: $('chat-messages-list'),
    newMessageStatus: $('chat-new-message-status'),
    e2eeNotice: $('chat-e2ee-notice'),
    contextBar: $('chat-context-bar'),
    contextLabel: $('chat-context-label'),
    contextCancel: $('chat-context-cancel'),
    attachmentPreview: $('chat-attachment-preview'),
    attachmentStatus: $('chat-attachment-status'),
    attachmentName: $('chat-attachment-name'),
    attachmentRemove: $('chat-attachment-remove'),
    composerForm: $('chat-composer-form'),
    fileInput: $('chat-file-input'),
    messageInput: $('chat-message-input'),
    sendBtn: $('chat-send-btn'),
    composerStatus: $('chat-composer-status'),
    attachMenuBtn: $('chat-attach-menu-btn'),
    attachMenu: $('chat-attach-menu'),
    locationDialog: $('chat-location-dialog'),
    locationCoords: $('chat-location-coords'),
    locationLabelInput: $('chat-location-label'),
    locationSendBtn: $('chat-location-send'),
    locationCancelBtn: $('chat-location-cancel'),
    attachMenuFile: $('chat-attach-menu-file'),
    attachMenuLocation: $('chat-attach-menu-location'),
  };

  const ask = initChatAsk({
    doc, client, onError: handleChatError,
    currentChat() {
      if (!isThreadVisible()) return null;
      const conv = conversations.find((c) => c.id === activeConversationId);
      if (!conv || isEncryptedConversation(conv) || failedHistory.has(conv.id)) return null;
      const list = messagesByConv.get(conv.id) || [];
      let hasAttachments = false;
      let hasLinks = false;
      for (const m of list) {
        if (!m || m.deletedAt) continue;
        if (Array.isArray(m.attachments) && m.attachments.length > 0) hasAttachments = true;
        if (typeof m.content === 'string' && /https?:\/\//i.test(m.content)) hasLinks = true;
        if (hasAttachments && hasLinks) break;
      }
      return {
        id: conv.id,
        title: conversationTitle(conv),
        isGroup: conv.type === 'GROUP',
        hasAttachments,
        hasLinks,
        optedOut: Boolean(conv.aiOptOut),
      };
    },
    canLoadSource(seq) {
      const cursor = nextBeforeSeqByConv.get(activeConversationId);
      return Number.isSafeInteger(seq) && seq > 0 && seq < cursor && hasOlderByConv.get(activeConversationId);
    },
    async loadSource(seq, isCurrent) {
      const id = activeConversationId;
      // Keep pages contiguous so scrolling back from the source never skips messages.
      // A very old citation can be reached with another explicit click.
      for (let page = 0; page < 3 && isCurrent() && id === activeConversationId; page++) {
        const cursor = nextBeforeSeqByConv.get(id);
        if (!hasOlderByConv.get(id) || !(seq < cursor) || threadLoads.has(id)) break;
        if (!await loadThreadMessages(id, { beforeSeq: cursor, fromAsk: true })) return false;
        if (!(nextBeforeSeqByConv.get(id) < cursor)) break;
      }
      return true;
    },
    sourceUnavailable(id) {
      const msg = messagesByConv.get(activeConversationId)?.find((m) => m.id === id);
      return Boolean(msg && (msg.deletedAt || isEncryptedMessage(msg)));
    },
    sourceRow(id) {
      const msg = messagesByConv.get(activeConversationId)?.find((m) => m.id === id);
      if (!msg || msg.deletedAt || isEncryptedMessage(msg)) return null;
      return [...els.messagesList.children].find((row) => row.dataset.messageId === id);
    },
  });

  const callController = initSocialCall({
    doc,
    win,
    client,
    getAccount: () => account,
    getConversation: (convId) => conversations.find((c) => c.id === convId) || null,
    getPeerDisplay: (conv) => conversationAvatarTarget(conv, ''),
    makeAvatar: avatarNodeFor,
    sendSignal: (convId, signal) => Boolean(stompClient?.sendCallSignal?.(convId, signal)),
    isStompConnected: () => Boolean(stompClient?.isConnected?.()),
    onCallEnded: (convId) => {
      if (convId && convId === activeConversationId && !threadLoads.has(convId)) {
        void loadThreadMessages(convId);
      } else {
        void runDeltaSync();
      }
      void refreshInbox();
    },
    getLang: () => lang,
    PeerConnectionImpl,
    mediaDevices,
    AudioContextImpl,
    randomUUID: () => makeId(),
    setTimer,
    clearTimer,
    setIntervalFn,
    clearIntervalFn,
  });

  const wallpaper = initChatWallpaper({
    doc,
    win,
    client,
    currentConv: () => conversations.find((c) => c.id === activeConversationId) || null,
    onConvPatched: (convId, wallpaperKey, wallpaperDim) => {
      conversations = conversations.map((c) => (
        c.id === convId ? { ...c, wallpaperKey, wallpaperDim } : c
      ));
    },
    onError: handleChatError,
  });

  function tr(key, vars) {
    const dict = LABELS[lang] || LABELS.vi;
    return formatTemplate(dict[key] || LABELS.en[key] || key, vars);
  }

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
      return conv.members.find((m) => m && m.userId !== account?.id) || conv.members[0] || null;
    }
    return null;
  }

  function conversationTitle(conv) {
    if (!conv) return 'NexaChat';
    if (conv.title && conv.title.trim()) return conv.title.trim();
    const peer = peerMemberFor(conv);
    return (peer && peer.displayName) || 'NexaChat';
  }

  function conversationAvatarTarget(conv, fallbackName = 'NexaChat') {
    const peer = peerMemberFor(conv);
    const name = (conv?.title && conv.title.trim()) || (peer && peer.displayName) || '';
    return {
      displayName: name || fallbackName,
      avatarUrl: conv?.avatarUrl || peer?.avatarUrl || null,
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
      const m = Math.floor(parsed.durationSec / 60);
      const s = Math.floor(parsed.durationSec % 60);
      return `${kind} · ${m}:${String(s).padStart(2, '0')}`;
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
    const prefix = account && lm.senderId === account.id ? tr('youPrefix') : '';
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

  function computeTotalUnread() {
    let total = 0;
    for (const conv of conversations) {
      if (!conv.muted && !conv.archived) {
        total += Math.max(0, Number(conv.unreadCount || 0));
      }
    }
    return total;
  }

  function notifyUnreadCount() {
    const total = computeTotalUnread();
    onUnreadChange(total);
    try {
      win?.nexachatDesktop?.setUnreadCount?.(total);
    } catch {
      // Ignore desktop bridge errors in standalone browser context.
    }
  }

  function handleChatError(error) {
    if (error instanceof SocialSessionError) {
      onSessionExpired();
      return true;
    }
    return false;
  }

  function revokeLocationUrls() {
    for (const url of locationObjectUrls) {
      try {
        URLImpl?.revokeObjectURL?.(url);
      } catch {
        // Ignore mock URL errors.
      }
    }
    locationObjectUrls.clear();
  }

  function revokeAttachmentUrls() {
    revokeLocationUrls();
    locationTileBlobs.clear();
    for (const url of objectUrls) {
      try {
        URLImpl?.revokeObjectURL?.(url);
      } catch {
        // Ignore mock URL errors.
      }
    }
    objectUrls.clear();
    attachmentUrls.clear();
    displayedAttachmentPaths.clear();
  }

  function clearPresenceTimers() {
    if (presenceDebounceTimer !== null) {
      clearTimer(presenceDebounceTimer);
      presenceDebounceTimer = null;
    }
    if (presenceHeartbeatTimer !== null) {
      clearTimer(presenceHeartbeatTimer);
      presenceHeartbeatTimer = null;
    }
  }

  function clearActivePresence({ keepalive = false } = {}) {
    clearPresenceTimers();
    const prev = activePresenceConvId;
    activePresenceConvId = null;
    if (prev && typeof client?.clearActiveConversationPresence === 'function') {
      void Promise.resolve(client.clearActiveConversationPresence({ keepalive })).catch(() => {});
    }
  }

  function schedulePresenceHeartbeat(convId, epoch) {
    if (presenceHeartbeatTimer !== null) {
      clearTimer(presenceHeartbeatTimer);
      presenceHeartbeatTimer = null;
    }
    if (!enabled || !account || epoch !== sessionEpoch || !convId || activePresenceConvId !== convId) return;
    if (!pageForeground || doc?.hidden === true || activeView !== 'chat' || mobileView !== 'thread') return;
    presenceHeartbeatTimer = setTimer(() => {
      presenceHeartbeatTimer = null;
      if (!enabled || !account || epoch !== sessionEpoch || activeConversationId !== convId) return;
      if (!pageForeground || doc?.hidden === true || activeView !== 'chat' || mobileView !== 'thread') return;
      void Promise.resolve(client?.setActiveConversationPresence?.(convId)).catch(() => {});
      schedulePresenceHeartbeat(convId, epoch);
    }, PRESENCE_HEARTBEAT_MS);
  }

  function reportActivePresence(convId) {
    if (typeof client?.setActiveConversationPresence !== 'function') return;
    if (!enabled || !account || !convId || !pageForeground || doc?.hidden === true
        || activeView !== 'chat' || mobileView !== 'thread') {
      clearActivePresence();
      return;
    }
    clearPresenceTimers();
    const epoch = sessionEpoch;
    presenceDebounceTimer = setTimer(() => {
      presenceDebounceTimer = null;
      if (!enabled || !account || epoch !== sessionEpoch || activeConversationId !== convId) return;
      if (!pageForeground || doc?.hidden === true || activeView !== 'chat' || mobileView !== 'thread') return;
      activePresenceConvId = convId;
      void Promise.resolve(client.setActiveConversationPresence(convId)).catch(() => {});
      schedulePresenceHeartbeat(convId, epoch);
    }, PRESENCE_DEBOUNCE_MS);
  }

  function updateSyncBadge() {
    if (!els.syncStatus) return;
    const key = syncStatus === 'live' ? 'syncLive'
      : syncStatus === 'fallback' ? 'syncFallback'
        : 'syncConnecting';
    els.syncStatus.textContent = tr(key);
    els.syncStatus.dataset.syncState = syncStatus;
  }

  function setActiveMobileView(view) {
    if (view !== 'thread') {
      ask.close();
      wallpaper.close();
      closeLocationDialog();
    }
    mobileView = view;
    if (!els.workspaceSection) return;
    els.workspaceSection.dataset.chatView = view;
  }

  function isNarrowViewport() {
    return Boolean(win?.matchMedia?.('(max-width: 860px)')?.matches);
  }

  function stopSyncPoll() {
    if (syncPollTimer !== null) {
      clearTimer(syncPollTimer);
      syncPollTimer = null;
    }
  }

  function scheduleSyncPoll() {
    stopSyncPoll();
    if (!enabled || !account || activeView !== 'chat') return;
    if (stompClient && stompClient.isConnected()) return;
    syncPollTimer = setTimer(() => {
      syncPollTimer = null;
      // The poll only runs while STOMP is down (fallback), so also refresh the
      // inbox: runDeltaSync alone cannot discover brand-new conversations when
      // the local conversation list is still empty.
      if (enabled && account && activeConversationId) {
        void loadConversationPins(activeConversationId);
      }
      void Promise.all([runDeltaSync(), refreshInbox()]).finally(() => {
        if (enabled && account && activeView === 'chat' && (!stompClient || !stompClient.isConnected())) {
          scheduleSyncPoll();
        }
      });
    }, SYNC_POLL_INTERVAL_MS);
  }

  function disconnectStomp() {
    subscribedTopicId = null;
    if (stompClient) {
      stompClient.disconnect();
      stompClient = null;
    }
    stopSyncPoll();
  }

  function ensureStompConnected() {
    if (!enabled || !account) return;
    if (stompClient) {
      if (activeConversationId && subscribedTopicId !== activeConversationId) {
        if (subscribedTopicId) {
          stompClient.unsubscribeConversation(subscribedTopicId);
        }
        subscribedTopicId = activeConversationId;
        stompClient.subscribeConversation(activeConversationId);
      }
      return;
    }
    if (typeof stompFactory !== 'function') return;
    syncStatus = 'connecting';
    updateSyncBadge();
    const wsUrl = resolveDefaultStompUrl(doc, win?.location);
    stompClient = stompFactory({
      url: wsUrl,
      getAccessToken: () => client.getAccessToken?.(),
      WebSocketImpl,
      onConnected: () => {
        syncStatus = 'live';
        updateSyncBadge();
        stopSyncPoll();
        if (activeConversationId) {
          subscribedTopicId = activeConversationId;
          stompClient?.subscribeConversation(activeConversationId);
          void loadConversationPins(activeConversationId);
        }
        void runDeltaSync();
      },
      onDisconnected: () => {
        syncStatus = 'fallback';
        subscribedTopicId = null;
        updateSyncBadge();
        // Calling refreshInbox() on disconnect also lets the HTTP client refresh an expired JWT before the next STOMP CONNECT.
        void refreshInbox();
        scheduleSyncPoll();
      },
      onConnectError: () => {
        syncStatus = 'fallback';
        subscribedTopicId = null;
        updateSyncBadge();
        scheduleSyncPoll();
        const now = Date.now();
        if (now - lastAuthRefreshAttemptAt >= 10000) {
          lastAuthRefreshAttemptAt = now;
          void refreshInbox();
        }
      },
      onInboxEvent: (envelope) => handleEnvelope(envelope),
      onTopicEvent: (envelope) => handleEnvelope(envelope),
      onPresenceEvent: (envelope) => handleEnvelope(envelope),
      onCallEvent: (event) => callController.handleCallEvent(event),
      onErrorEvent: (errorFrame) => callController.handleErrorEvent(errorFrame),
    });
    const started = stompClient.connect();
    if (!started) {
      syncStatus = 'fallback';
      updateSyncBadge();
      scheduleSyncPoll();
    }
  }

  function clearTypingState(convId) {
    const existing = typingByConv.get(convId);
    if (existing && existing.timerId !== null) {
      clearTimer(existing.timerId);
    }
    typingByConv.delete(convId);
  }

  function handleEnvelope(envelope) {
    if (!enabled || !account || !envelope || !envelope.eventType) return;
    const convId = envelope.conversationId;
    const payload = envelope.payload || {};
    switch (envelope.eventType) {
      case 'MESSAGE_CREATED': {
        const inserted = applyIncomingMessage(convId, payload, true);
        if (inserted) {
          announceNewMessage(convId, payload);
        }
        break;
      }
      case 'MESSAGE_UPDATED':
        applyIncomingMessage(convId, payload, false);
        break;
      case 'MESSAGE_DELETED':
        applyDeletedMessage(convId, payload);
        break;
      case 'REACTION_UPDATED':
        applyReactionUpdate(convId, payload);
        break;
      case 'PIN_UPDATED':
        applyPinUpdated(convId, payload);
        break;
      case 'MESSAGE_READ':
        if (payload.userId && payload.userId !== account.id && Number.isFinite(payload.upToSeq)) {
          const prev = readReceiptByConv.get(convId) || 0;
          if (payload.upToSeq > prev) {
            readReceiptByConv.set(convId, payload.upToSeq);
            if (convId === activeConversationId) updateLastOwnReceiptInPlace(convId);
          }
        } else if (payload.userId === account.id && Number.isFinite(payload.upToSeq)) {
          const idx = conversations.findIndex((c) => c.id === convId);
          if (idx !== -1 && Number(conversations[idx].unreadCount || 0) > 0
              && (!conversations[idx].lastMessage?.seq || conversations[idx].lastMessage.seq <= payload.upToSeq)) {
            const copy = [...conversations];
            copy[idx] = {
              ...copy[idx],
              unreadCount: 0,
              lastReadSeq: Math.max(Number(copy[idx].lastReadSeq || 0), payload.upToSeq),
            };
            conversations = copy;
            notifyUnreadCount();
            renderInbox();
          }
        }
        break;
      case 'MESSAGE_DELIVERED':
        if (payload.userId && payload.userId !== account.id && Number.isFinite(payload.upToSeq)) {
          const prev = deliveredReceiptByConv.get(convId) || 0;
          if (payload.upToSeq > prev) {
            deliveredReceiptByConv.set(convId, payload.upToSeq);
            if (convId === activeConversationId) updateLastOwnReceiptInPlace(convId);
          }
        }
        break;
      case 'USER_TYPING':
        if (payload.userId && payload.userId !== account.id && convId) {
          clearTypingState(convId);
          if (payload.typing === false) {
            if (convId === activeConversationId) renderThreadHeader();
            break;
          }
          const conv = conversations.find((c) => c.id === convId);
          const member = conv?.members?.find((m) => m.userId === payload.userId);
          const typerName = payload.displayName || member?.displayName || conversationTitle(conv);
          const timerId = setTimer(() => {
            typingByConv.delete(convId);
            if (convId === activeConversationId) renderThreadHeader();
          }, TYPING_EXPIRE_MS);
          typingByConv.set(convId, { name: typerName, timerId });
          if (convId === activeConversationId) renderThreadHeader();
        }
        break;
      case 'USER_ONLINE':
      case 'USER_OFFLINE': {
        const targetUserId = payload.userId;
        const online = envelope.eventType === 'USER_ONLINE';
        const lastSeenAt = payload.lastSeenAt || envelope.serverTs || new Date().toISOString();
        let changed = false;
        conversations = conversations.map((conv) => {
          const peer = peerMemberFor(conv);
          if (conv.type === 'DIRECT' && peer && peer.userId === targetUserId) {
            changed = true;
            return { ...conv, peerPresence: { online, lastSeenAt } };
          }
          return conv;
        });
        if (changed) {
          renderInbox();
          renderThreadHeader();
        }
        break;
      }
      case 'CONVERSATION_UPDATED':
        if (convId && (payload.change === 'WALLPAPER_UPDATED' || 'wallpaperKey' in payload)) {
          const nextKey = payload.wallpaperKey ?? null;
          const nextDim = Number.isFinite(Number(payload.wallpaperDim))
            ? Number(payload.wallpaperDim)
            : 0;
          conversations = conversations.map((conv) => (
            conv.id === convId ? { ...conv, wallpaperKey: nextKey, wallpaperDim: nextDim } : conv
          ));
          if (convId === activeConversationId) {
            renderThreadHeader();
          }
        }
        void refreshInbox();
        break;
      case 'LOCATION_LIVE_UPDATED':
        if (convId) {
          const status = String(payload.status || 'ACTIVE').toUpperCase();
          if (status === 'ACTIVE') {
            liveLocationByConv.set(convId, {
              sessionId: payload.sessionId || null,
              userId: payload.userId || null,
              lat: payload.lat,
              lon: payload.lon,
              expiresAt: payload.expiresAt || null,
              status,
            });
          } else {
            liveLocationByConv.delete(convId);
          }
          if (convId === activeConversationId) renderThreadHeader();
        }
        break;
      default:
        break;
    }
  }

  function mergeMessageIntoList(convId, message) {
    if (!convId || !message || !message.id) return { inserted: false };
    const list = messagesByConv.get(convId) || [];
    const byId = list.findIndex((m) => m.id === message.id);
    const byClient = byId === -1 && message.clientMessageId
      ? list.findIndex((m) => m.clientMessageId && m.clientMessageId === message.clientMessageId)
      : -1;
    const idx = byId !== -1 ? byId : byClient;
    let next;
    let inserted = false;
    if (idx !== -1) {
      next = [...list];
      if (convId === activeConversationId && (message.deletedAt || message.content !== list[idx].content)) {
        ask.invalidate(message.id);
      }
      next[idx] = { ...list[idx], ...message, optimistic: false, failed: false };
      next = sortMessages(next);
    } else {
      inserted = true;
      next = sortMessages([...list, { ...message, optimistic: false, failed: false }]);
    }
    messagesByConv.set(convId, next);
    if (convId !== activeConversationId || !isThreadVisible()) {
      staleRenderedThreads.add(convId);
    }
    return { inserted };
  }

  function applyIncomingMessage(convId, message, isNew) {
    if (!convId || !message || !message.id) return false;
    clearTypingState(convId);
    const { inserted } = mergeMessageIntoList(convId, message);
    // A second delivery of the same MESSAGE_CREATED (queue + topic) must not
    // re-render, re-count unread, or send a duplicate read acknowledgement.
    if (isNew && !inserted) return false;

    const isOwn = account && message.senderId === account.id;
    const threadOpen = activeView === 'chat' && mobileView === 'thread' && activeConversationId === convId;
    const viewingThisThread = threadOpen && pageForeground && doc.hidden !== true;
    const convIdx = conversations.findIndex((c) => c.id === convId);
    if (convIdx !== -1) {
      const conv = conversations[convIdx];
      const nextUnread = viewingThisThread || isOwn
        ? 0
        : (isNew && inserted)
          ? Math.max(0, Number(conv.unreadCount || 0)) + 1
          : Number(conv.unreadCount || 0);
      const prevSeq = conv.lastMessage?.seq || 0;
      const shouldReplaceLast = !conv.lastMessage || !Number.isFinite(message.seq) || message.seq >= prevSeq;
      const updated = {
        ...conv,
        unreadCount: nextUnread,
        lastMessage: shouldReplaceLast
          ? {
              seq: message.seq,
              type: message.type,
              contentSnippet: message.content || '',
              senderId: message.senderId,
              createdAt: message.createdAt,
              deletedAt: message.deletedAt || null,
            }
          : conv.lastMessage,
        lastMessageEncrypted: shouldReplaceLast ? isEncryptedMessage(message) : conv.lastMessageEncrypted,
      };
      const copy = [...conversations];
      copy[convIdx] = updated;
      conversations = sortConversations(copy);
      notifyUnreadCount();
      renderInbox();
    } else if (isNew) {
      void refreshInbox();
    }

    if (threadOpen) {
      renderThreadHeader();
      renderMessages({ preserveScroll: !isNew });
      if (viewingThisThread && !isOwn && Number.isFinite(message.seq)) {
        void acknowledgeRead(convId, message.seq);
      } else if (!viewingThisThread && !isOwn && Number.isFinite(message.seq)) {
        stompClient?.sendDelivered?.(convId, message.seq);
      }
    } else if (!isOwn && Number.isFinite(message.seq)) {
      stompClient?.sendDelivered?.(convId, message.seq);
    }
    return inserted;
  }

  function applyDeletedMessage(convId, payload) {
    const messageId = payload.messageId || payload.id;
    if (!convId || !messageId) return { resolvedSeq: false };
    if (convId === activeConversationId) ask.invalidate(messageId);
    const deletedAt = payload.deletedAt || new Date().toISOString();
    const list = messagesByConv.get(convId);
    const existing = list ? list.find((m) => m.id === messageId) : null;
    const targetSeq = Number.isFinite(payload.seq) ? payload.seq : existing?.seq;
    if (list) {
      messagesByConv.set(convId, list.map((m) => (
        m.id === messageId
          ? { ...m, deletedAt, content: '', attachments: [], reactions: [] }
          : m
      )));
    }
    const conv = conversations.find((c) => c.id === convId);
    if (conv && conv.lastMessage && Number.isFinite(targetSeq) && conv.lastMessage.seq === targetSeq) {
      conv.lastMessage = { ...conv.lastMessage, deletedAt, contentSnippet: '' };
      renderInbox();
    }
    if (convId === activeConversationId) {
      if (contextMode?.message?.id === messageId) {
        clearContextBar();
      }
      renderMessages({ preserveScroll: true });
    }
    return { resolvedSeq: Number.isFinite(targetSeq) };
  }

  function maybeNotifyDesktop(convId, message) {
    const NotificationImpl = win?.Notification;
    if (!NotificationImpl || NotificationImpl.permission !== 'granted') return;
    const conv = conversations.find((c) => c.id === convId);
    if (conv?.muted) return;
    const hidden = doc?.hidden === true || !pageForeground || activeView !== 'chat' || convId !== activeConversationId;
    if (!hidden) return;
    try {
      const title = conversationTitle(conv);
      const rawBody = isEncryptedMessage(message)
        ? tr('e2eeSnippet')
        : (message?.content ? humanizeSharedText(message.content) : tr('newMessage'));
      new NotificationImpl(title, { body: rawBody, tag: `nexachat-${convId}` });
    } catch {
      // Ignore Notification constructor failures in constrained environments.
    }
  }

  function announceNewMessage(convId, message) {
    const senderId = message?.senderId ?? message?.sender?.id;
    if (senderId && senderId === account?.id) return;
    maybeNotifyDesktop(convId, message);
    if (!els.newMessageStatus || convId !== activeConversationId) return;
    els.newMessageStatus.textContent = '';
    const scheduleFrame = typeof win?.requestAnimationFrame === 'function'
      ? (fn) => win.requestAnimationFrame(fn)
      : (typeof requestAnimationFrame === 'function' ? requestAnimationFrame : (fn) => fn());
    scheduleFrame(() => {
      if (els.newMessageStatus) els.newMessageStatus.textContent = tr('newMessage');
    });
  }

  function applyReactionUpdate(convId, payload) {
    const messageId = payload.messageId;
    if (!convId || !messageId) return;
    const list = messagesByConv.get(convId);
    if (!list) return;
    const normalized = normalizeReactions(payload.reactions, account?.id);
    messagesByConv.set(convId, list.map((m) => (
      m.id === messageId ? { ...m, reactions: normalized } : m
    )));
    if (convId === activeConversationId) renderMessages({ preserveScroll: true });
  }

  async function acknowledgeRead(convId, seq) {
    if (!convId || !Number.isFinite(seq) || seq <= 0) return;
    const epoch = sessionEpoch;
    stompClient?.sendRead?.(convId, seq);
    try {
      await client.markConversationRead(convId, seq);
      if (epoch !== sessionEpoch) return;
      const conv = conversations.find((c) => c.id === convId);
      if (conv && conv.unreadCount > 0) {
        conv.unreadCount = 0;
        conv.lastReadSeq = Math.max(Number(conv.lastReadSeq || 0), seq);
        notifyUnreadCount();
        renderInbox();
      }
    } catch (error) {
      if (epoch === sessionEpoch) {
        handleChatError(error);
      }
    }
  }

  // Prefer the canonical #578 peer watermarks and keep the legacy names as a
  // rollback fallback for older server payloads.
  function applyPeerReceipts(list) {
    for (const conv of list || []) {
      if (!conv?.id) continue;
      const readSeq = Number.isFinite(conv.peerReadSeq)
        ? conv.peerReadSeq
        : (Number.isFinite(conv.peerLastReadSeq) ? conv.peerLastReadSeq : null);
      if (readSeq !== null) {
        const prev = readReceiptByConv.get(conv.id) || 0;
        if (readSeq > prev) readReceiptByConv.set(conv.id, readSeq);
      }
      const deliveredSeq = Number.isFinite(conv.peerDeliveredSeq)
        ? conv.peerDeliveredSeq
        : (Number.isFinite(conv.peerLastDeliveredSeq) ? conv.peerLastDeliveredSeq : null);
      if (deliveredSeq !== null) {
        const prev = deliveredReceiptByConv.get(conv.id) || 0;
        if (deliveredSeq > prev) deliveredReceiptByConv.set(conv.id, deliveredSeq);
      }
    }
  }

  async function loadArchivedConversations({ force = false } = {}) {
    if (!enabled || !account) return Promise.resolve();
    if (archivedFetchPromise) return archivedFetchPromise;
    if (archivedConversationsLoaded && !force) return Promise.resolve();
    const epoch = sessionEpoch;
    archivedConversationsLoading = true;
    archivedConversationsFailed = false;
    renderInbox();
    const run = (async () => {
      try {
        const data = await client.listConversations({ archived: true });
        if (epoch !== sessionEpoch || !account) return;
        const archived = (Array.isArray(data) ? data : [])
          .filter((conv) => conv?.id)
          .map((conv) => ({ ...conv, archived: true }));
        const archivedIds = new Set(archived.map((conv) => conv.id));
        const nextById = new Map();
        for (const conv of conversations) {
          if (!conv?.archived && !archivedIds.has(conv.id)) nextById.set(conv.id, conv);
        }
        for (const conv of archived) nextById.set(conv.id, conv);
        for (const [pendingId, pendingConv] of pendingOpenedConvs.entries()) {
          if (archivedIds.has(pendingId)) {
            pendingOpenedConvs.delete(pendingId);
          } else if (pendingConv && !nextById.has(pendingId)) {
            nextById.set(pendingId, pendingConv);
          }
        }
        const activeWasResolved = Boolean(activeConversationId
          && conversations.some((conv) => conv.id === activeConversationId));
        conversations = sortConversations([...nextById.values()]);
        applyPeerReceipts(archived);
        archivedConversationsLoaded = true;
        archivedConversationsFailed = false;
        notifyUnreadCount();
        if (activeConversationId) {
          renderThreadHeader();
          applyComposerAvailability();
          const activeIsResolved = conversations.some((conv) => conv.id === activeConversationId);
          if (!activeWasResolved && activeIsResolved) renderMessages({ preserveScroll: true });
        }
      } catch (error) {
        if (epoch !== sessionEpoch) return;
        if (!handleChatError(error)) archivedConversationsFailed = true;
      } finally {
        if (archivedFetchPromise === run) archivedFetchPromise = null;
        if (epoch === sessionEpoch) {
          archivedConversationsLoading = false;
          renderInbox();
        }
      }
    })();
    archivedFetchPromise = run;
    return run;
  }

  function refreshInbox() {
    if (!enabled || !account) return Promise.resolve();
    if (inboxRefreshPromise) return inboxRefreshPromise;
    const epoch = sessionEpoch;
    loadingInbox = true;
    if (!inboxLoaded || inboxLoadFailed) renderInboxStatus();
    const run = (async () => {
      try {
        const data = await client.listConversations();
        if (epoch !== sessionEpoch || !account) return;
        const rawList = Array.isArray(data) ? data : [];
        let archivedList = null;
        if (archivedConversationsLoaded) {
          try {
            const archivedData = await client.listConversations({ archived: true });
            if (epoch !== sessionEpoch || !account) return;
            archivedList = Array.isArray(archivedData) ? archivedData : [];
            archivedConversationsFailed = false;
          } catch (archivedError) {
            if (epoch !== sessionEpoch || !account) return;
            if (handleChatError(archivedError)) return;
            archivedConversationsFailed = true;
          }
        }
        const byId = new Map();
        for (const conv of conversations) {
          if (conv?.archived) byId.set(conv.id, conv);
        }
        for (const conv of rawList) {
          if (conv?.id) byId.set(conv.id, conv);
        }
        if (archivedList) {
          for (const [id, conv] of [...byId]) {
            if (conv.archived) byId.delete(id);
          }
          for (const conv of archivedList) {
            if (conv?.id) byId.set(conv.id, { ...conv, archived: true });
          }
        }
        for (const [pendingId, pendingConv] of pendingOpenedConvs.entries()) {
          if (byId.has(pendingId)) {
            pendingOpenedConvs.delete(pendingId);
          } else if (pendingConv) {
            byId.set(pendingId, pendingConv);
          }
        }
        conversations = sortConversations([...byId.values()]);
        applyPeerReceipts(conversations);
        inboxLoaded = true;
        inboxLoadFailed = false;
        notifyUnreadCount();
        if (activeConversationId) {
          renderThreadHeader();
          applyComposerAvailability();
        }
      } catch (error) {
        if (epoch !== sessionEpoch) return;
        if (!handleChatError(error)) inboxLoadFailed = true;
      } finally {
        if (inboxRefreshPromise === run) {
          inboxRefreshPromise = null;
        }
        if (epoch === sessionEpoch) {
          loadingInbox = false;
          renderInbox();
        }
      }
    })();
    inboxRefreshPromise = run;
    return run;
  }

  function runDeltaSync() {
    if (!enabled || !account || !inboxLoaded || !conversations.length) return Promise.resolve();
    if (!deltaSyncPromise) {
      const request = syncDeltas().finally(() => {
        if (deltaSyncPromise === request) deltaSyncPromise = null;
      });
      deltaSyncPromise = request;
    }
    return deltaSyncPromise;
  }

  async function syncDeltas() {
    const epoch = sessionEpoch;
    const watermarks = [];
    for (const conv of conversations) {
      if (!conv?.id) continue;
      const cached = messagesByConv.get(conv.id) || [];
      const maxLocalSeq = cached.reduce((acc, m) => (Number.isFinite(m.seq) && m.seq > acc ? m.seq : acc), 0);
      watermarks.push({
        conversationId: conv.id,
        lastSeq: Math.max(maxLocalSeq, Number(conv.lastMessage?.seq || 0)),
      });
    }
    if (!watermarks.length) return;
    try {
      const since = lastSyncIso || undefined;
      const deltas = [];
      let nextSyncIso;
      // Every batch uses the same starting time. Do not advance it unless all batches succeed.
      for (let i = 0; i < watermarks.length; i += SYNC_BATCH_LIMIT) {
        const res = await client.syncChatDelta({
          since,
          watermarks: watermarks.slice(i, i + SYNC_BATCH_LIMIT),
        });
        if (epoch !== sessionEpoch || !enabled || !account || !Array.isArray(res?.deltas)) return;
        deltas.push(...res.deltas);
        if (i === 0) nextSyncIso = res.serverTime;
      }
      // Later batches may include changes after the first batch's snapshot.
      if (nextSyncIso) lastSyncIso = nextSyncIso;
      let threadDirty = false;
      let inboxDirty = false;
      let prefDirty = false;
      let maxNewActiveSeq = 0;
      const syncActiveConvId = activeConversationId;
      const conversationsById = new Map(conversations.map((conv) => [conv.id, conv]));
      for (const delta of deltas) {
        const cid = delta.conversationId;
        if (!cid) continue;
        const conv = conversationsById.get(cid);
        if (conv && (typeof delta.muted === 'boolean' || typeof delta.archived === 'boolean' || typeof delta.pinned === 'boolean')) {
          if (typeof delta.muted === 'boolean') conv.muted = delta.muted;
          if (delta.mutedUntil !== undefined) conv.mutedUntil = delta.mutedUntil;
          if (typeof delta.archived === 'boolean') conv.archived = delta.archived;
          if (typeof delta.pinned === 'boolean') conv.pinned = delta.pinned;
          if (delta.pinnedAt !== undefined) conv.pinnedAt = delta.pinnedAt;
          prefDirty = true;
        }
        if (Array.isArray(delta.newMessages)) {
          for (const msg of delta.newMessages) {
            const { inserted } = mergeMessageIntoList(cid, msg);
            if (cid === syncActiveConvId) {
              threadDirty = true;
              if (msg?.senderId !== account.id && Number.isFinite(msg?.seq) && msg.seq > maxNewActiveSeq) {
                maxNewActiveSeq = msg.seq;
              }
            }
            if (inserted) inboxDirty = true;
          }
        }
        if (Array.isArray(delta.editedMessages)) {
          for (const msg of delta.editedMessages) {
            mergeMessageIntoList(cid, msg);
            if (cid === syncActiveConvId) threadDirty = true;
          }
        }
        if (Array.isArray(delta.changes)) {
          for (const msg of delta.changes) {
            if (msg?.deletedAt) {
              applyDeletedMessage(cid, { messageId: msg.id, deletedAt: msg.deletedAt, seq: msg.seq });
            } else {
              mergeMessageIntoList(cid, msg);
              if (cid === syncActiveConvId && msg?.senderId !== account.id && Number.isFinite(msg?.seq) && msg.seq > maxNewActiveSeq) {
                maxNewActiveSeq = msg.seq;
              }
            }
            if (cid === syncActiveConvId) threadDirty = true;
            inboxDirty = true;
          }
        }
        if (Array.isArray(delta.deletedMessageIds)) {
          for (const mid of delta.deletedMessageIds) {
            const { resolvedSeq } = applyDeletedMessage(cid, { messageId: mid });
            if (!resolvedSeq) inboxDirty = true;
            if (cid === syncActiveConvId) threadDirty = true;
          }
        }
        if (Array.isArray(delta.reactionUpdates)) {
          for (const r of delta.reactionUpdates) {
            applyReactionUpdate(cid, r);
            if (cid === syncActiveConvId) threadDirty = true;
          }
        }
      }
      if (prefDirty && !inboxDirty) {
        conversations = sortConversations(conversations);
        notifyUnreadCount();
        renderInbox();
      }
      if (inboxDirty) {
        await refreshInbox();
      }
      if (threadDirty && epoch === sessionEpoch && activeConversationId === syncActiveConvId) {
        renderMessages();
      }
      if (
        maxNewActiveSeq > 0
        && epoch === sessionEpoch
        && activeConversationId === syncActiveConvId
        && activeView === 'chat'
        && mobileView === 'thread'
        && pageForeground
        && doc.hidden !== true
      ) {
        void acknowledgeRead(syncActiveConvId, maxNewActiveSeq);
      }
    } catch (error) {
      if (epoch !== sessionEpoch) return;
      handleChatError(error);
    }
  }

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
    const failed = ['archiveFailed', 'unarchiveFailed', 'pinFailed', 'pinLimit', 'pinNotAdmin'].includes(key);
    const autoHide = ['archivedNotice', 'unarchivedNotice', 'pinnedMessageUnavailable'].includes(key);
    target.classList.toggle('is-error', failed);
    target.classList.toggle('info', !failed);
    target.setAttribute('role', failed ? 'alert' : 'status');
    target.hidden = false;
    target.textContent = tr(key);
    if (autoHide) {
      const epoch = sessionEpoch;
      threadActionStatusTimer = setTimer(() => {
        threadActionStatusTimer = null;
        if (epoch === sessionEpoch && threadActionStatusKey === key) setThreadActionStatus(null);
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
    if (!account) return false;
    const me = Array.isArray(conv.members)
      ? conv.members.find((member) => member && member.userId === account.id)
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
    const conv = conversations.find((c) => c.id === convId) || null;
    const { message } = pinnedMessageFor(convId, pin);
    if (!message) return tr('pinnedMessageUnavailable');
    if (message.deletedAt) return tr('recalledMessage');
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
    const convId = activeConversationId;
    const convExists = Boolean(convId && conversations.some((conv) => conv.id === convId));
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
      pinnedBy: account?.id || null,
      pinnedAt: new Date().toISOString(),
      message: localMessage,
    }, ...current]);
    pinIndexByConv.set(convId, 0);
    return true;
  }

  async function loadConversationPins(convId) {
    if (!convId || !enabled || !account) return;
    if (typeof client?.listConversationPins !== 'function') {
      if (!pinsByConv.has(convId)) pinsByConv.set(convId, []);
      if (convId === activeConversationId) renderPinnedBanner();
      return;
    }
    const epoch = sessionEpoch;
    const seq = (pinLoadSeqByConv.get(convId) || 0) + 1;
    pinLoadSeqByConv.set(convId, seq);
    try {
      const data = await client.listConversationPins(convId);
      if (epoch !== sessionEpoch || pinLoadSeqByConv.get(convId) !== seq) return;
      pinsByConv.set(convId, normalizePins(data));
      if ((pinIndexByConv.get(convId) || 0) >= pinsByConv.get(convId).length) {
        pinIndexByConv.set(convId, 0);
      }
      if (convId === activeConversationId) {
        renderPinnedBanner();
        syncPinMenuButtons();
      }
    } catch (error) {
      if (epoch !== sessionEpoch || pinLoadSeqByConv.get(convId) !== seq) return;
      if (handleChatError(error)) return;
      if (!pinsByConv.has(convId)) pinsByConv.set(convId, []);
      if (convId === activeConversationId) {
        renderPinnedBanner();
        syncPinMenuButtons();
      }
    }
  }

  function syncPinMenuButtons() {
    const convId = activeConversationId;
    if (!convId) return;
    const conv = conversations.find((c) => c.id === convId);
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
    if (convId !== activeConversationId && !tracked) return;
    const pinned = payload?.pinned === true;
    const changed = applyPinChange(convId, messageId, pinned);
    if (convId === activeConversationId) {
      if (changed) {
        renderPinnedBanner();
        if (activeView === 'chat') renderMessages({ preserveScroll: true });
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
    const convId = activeConversationId;
    if (!enabled || !account || !convId || !msg?.id || pinningMessageIds.has(msg.id)) return;
    const conv = conversations.find((c) => c.id === convId);
    if (!conv || !canPinInConversation(conv)) return;
    if (typeof client?.pinConversationMessage !== 'function'
        || typeof client?.unpinConversationMessage !== 'function') {
      setThreadActionStatus('pinFailed');
      return;
    }
    const wasPinned = isMessagePinned(convId, msg.id);
    const epoch = sessionEpoch;
    pinningMessageIds.add(msg.id);
    setThreadActionStatus(null);
    try {
      if (wasPinned) await client.unpinConversationMessage(convId, msg.id);
      else await client.pinConversationMessage(convId, msg.id);
      if (epoch !== sessionEpoch) return;
      applyPinChange(convId, msg.id, !wasPinned, msg);
      if (convId === activeConversationId) {
        renderPinnedBanner();
        renderMessages({ preserveScroll: true });
        focusMessageMenuTrigger(msg.id);
        void loadConversationPins(convId);
      }
    } catch (error) {
      if (epoch !== sessionEpoch || handleChatError(error)) return;
      const code = error instanceof SocialApiError ? error.payload?.error?.code : null;
      if (code === 'PIN_LIMIT') setThreadActionStatus('pinLimit');
      else if (code === 'NOT_ADMIN') setThreadActionStatus('pinNotAdmin');
      else setThreadActionStatus('pinFailed');
    } finally {
      pinningMessageIds.delete(msg.id);
    }
  }

  async function jumpToPinnedMessage(convId, pin) {
    if (!convId || convId !== activeConversationId || !pin) return;
    const messageId = pinMessageIdOf(pin);
    if (!messageId) return;
    const findRow = () => [...(els.messagesList?.children || [])]
      .find((row) => row.dataset?.messageId === messageId) || null;
    let row = findRow();
    for (let page = 0; !row && page < 4 && activeConversationId === convId; page += 1) {
      if (threadLoads.has(convId) || !hasOlderByConv.get(convId)) break;
      const cursor = nextBeforeSeqByConv.get(convId);
      if (!Number.isFinite(cursor)) break;
      const loaded = await loadThreadMessages(convId, { beforeSeq: cursor });
      if (!loaded || activeConversationId !== convId) return;
      row = findRow();
    }
    if (!row) {
      setThreadActionStatus('pinnedMessageUnavailable');
      return;
    }
    row.tabIndex = -1;
    row.focus?.({ preventScroll: true });
    row.scrollIntoView?.({ block: 'center' });
  }

  async function activatePinnedBanner() {
    const convId = activeConversationId;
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

  function applyArchiveButtonState(conv, busy = false) {
    const btn = els.archiveBtn;
    if (!btn) return;
    const visible = Boolean(enabled && account && conv);
    btn.hidden = !visible;
    if (!visible) return;
    const archived = Boolean(conv.archived);
    const label = tr(archived ? 'unarchiveAction' : 'archiveAction');
    btn.dataset.archived = String(archived);
    btn.setAttribute('aria-label', label);
    btn.title = label;
    const sr = btn.querySelector?.('.sr-only');
    if (sr) sr.textContent = label;
    btn.disabled = Boolean(busy);
  }

  async function toggleArchiveConversation(convId) {
    const conv = conversations.find((c) => c.id === convId);
    if (!enabled || !account || !conv || archivingConversations.has(convId)) return;
    if (typeof client?.setConversationArchived !== 'function') {
      setThreadActionStatus(conv.archived ? 'unarchiveFailed' : 'archiveFailed');
      return;
    }
    const nextArchived = !conv.archived;
    const epoch = sessionEpoch;
    archivingConversations.add(convId);
    applyArchiveButtonState(conv, true);
    setThreadActionStatus(null);
    try {
      await client.setConversationArchived(convId, nextArchived);
      if (epoch !== sessionEpoch) return;
      conversations = conversations.map((item) => (
        item.id === convId ? { ...item, archived: nextArchived } : item
      ));
      notifyUnreadCount();
      renderInbox();
      if (convId === activeConversationId) {
        renderThreadHeader();
        setThreadActionStatus(nextArchived ? 'archivedNotice' : 'unarchivedNotice');
      }
      if (archivedConversationsLoaded) void refreshInbox();
    } catch (error) {
      if (epoch === sessionEpoch && !handleChatError(error)) {
        setThreadActionStatus(nextArchived ? 'archiveFailed' : 'unarchiveFailed');
      }
    } finally {
      archivingConversations.delete(convId);
      if (epoch === sessionEpoch && convId === activeConversationId) {
        const current = conversations.find((c) => c.id === convId) || null;
        applyArchiveButtonState(current, false);
        renderThreadHeader();
      }
    }
  }

  async function openConversation(convId) {
    if (!convId || !enabled || !account) return;
    toggleAttachMenu(false);
    const epoch = sessionEpoch;
    const selection = ++threadSelection;
    const targetHash = `#chat/${encodeURIComponent(convId)}`;
    if (convId === activeConversationId && mobileView === 'thread' && hasOlderByConv.has(convId)
        && !threadLoads.has(convId) && !failedHistory.has(convId) && win?.location?.hash === targetHash) {
      void loadConversationPins(convId);
      if (els.messageInput && !els.messageInput.disabled) {
        els.messageInput.focus?.();
      }
      return;
    }
    const prevId = activeConversationId;
    setActiveMobileView('thread');
    if (els.threadEmpty) els.threadEmpty.hidden = true;
    if (els.threadActive) els.threadActive.hidden = false;
    if (prevId !== convId) {
      ask.close();
      wallpaper.close();
      closeLocationDialog();
      setThreadActionStatus(null);
      const previousDraft = getDraft(prevId);
      activeConversationId = convId;
      if (prevId) setDraft(prevId, previousDraft);
      setDraft(convId, restoreDraftForConversation(convId));
      drafts.delete(convId);
      pinIndexByConv.delete(convId);
    }
    openOptionsMessageId = null;
    openReactionMessageId = null;

    if (stompClient && stompClient.isConnected()) {
      if (prevId && prevId !== convId) {
        stompClient.unsubscribeConversation(prevId);
      }
      subscribedTopicId = convId;
      stompClient.subscribeConversation(convId);
    }

    renderInbox();
    renderThreadHeader();
    applyComposerAvailability();
    void loadConversationPins(convId);
    const loaded = await loadThreadMessages(convId);
    if (epoch !== sessionEpoch || selection !== threadSelection || !enabled) return;
    ask.sync(lang);
    const conv = conversations.find((c) => c.id === convId);
    const msgs = messagesByConv.get(convId) || [];
    const maxSeq = Math.max(
      Number(conv?.lastMessage?.seq || 0),
      ...msgs.map((m) => (Number.isFinite(m.seq) ? m.seq : 0)),
    );
    if (loaded && maxSeq > 0) {
      void acknowledgeRead(convId, maxSeq);
    }
    if (win?.location && win.location.hash !== targetHash) {
      win.location.hash = targetHash;
    }
    reportActivePresence(convId);
    if (loaded && els.messageInput && !els.messageInput.disabled) {
      els.messageInput.focus?.();
    }
  }

  async function loadThreadMessages(convId, { beforeSeq = null, fromAsk = false } = {}) {
    if (!convId || !enabled || !account) return false;
    const epoch = sessionEpoch;
    const request = Symbol();
    threadLoads.set(convId, request);
    if (!beforeSeq) {
      failedHistory.delete(convId);
      if (els.loadOlderBtn) els.loadOlderBtn.hidden = true;
      const existingCached = messagesByConv.get(convId) || [];
      if (existingCached.length === 0) {
        const loadingEl = el('p', 'status-message info', tr('loadingMessages'));
        loadingEl.setAttribute('role', 'status');
        els.messagesList?.replaceChildren(loadingEl);
      } else if (convId === activeConversationId) {
        renderMessages();
      }
    }
    try {
      const page = await client.listMessages(convId, { beforeSeq, limit: PAGE_LIMIT });
      if (epoch !== sessionEpoch || threadLoads.get(convId) !== request) return false;
      const items = Array.isArray(page)
        ? page
        : (Array.isArray(page?.items) ? page.items : []);
      const pageHasMore = typeof page?.hasMore === 'boolean'
        ? page.hasMore
        : items.length >= PAGE_LIMIT;
      const existing = messagesByConv.get(convId) || [];
      const existingSeqs = existing.filter((m) => Number.isFinite(m.seq) && !m.optimistic).map((m) => m.seq);
      const incomingSeqs = items.filter((m) => Number.isFinite(m.seq)).map((m) => m.seq);
      const hasGap = !beforeSeq && pageHasMore && existingSeqs.length > 0 && incomingSeqs.length > 0
        && Math.min(...incomingSeqs) > Math.max(...existingSeqs) + 1;
      const incomingClientIds = new Set(items.map((m) => m?.clientMessageId).filter(Boolean));
      const mergedMap = new Map();
      for (const m of existing) {
        if (hasGap && !m.optimistic) {
          continue;
        }
        if (m.optimistic && m.clientMessageId && incomingClientIds.has(m.clientMessageId)) {
          continue;
        }
        mergedMap.set(m.id, m);
      }
      for (const m of items) mergedMap.set(m.id, { ...m, optimistic: false, failed: false });
      const sorted = sortMessages([...mergedMap.values()]);
      messagesByConv.set(convId, sorted);

      const alreadyHadOlderState = hasOlderByConv.has(convId);
      const prevHasOlder = hasOlderByConv.get(convId);
      const prevCursor = nextBeforeSeqByConv.get(convId);

      const oldestInSorted = sorted.find((m) => Number.isFinite(m.seq))?.seq ?? null;
      const nextCursor = page && page.nextBeforeSeq !== undefined && page.nextBeforeSeq !== null
        ? page.nextBeforeSeq
        : oldestInSorted;

      if (beforeSeq || hasGap || !alreadyHadOlderState || existing.length === 0) {
        hasOlderByConv.set(convId, pageHasMore);
        nextBeforeSeqByConv.set(convId, nextCursor);
      } else {
        hasOlderByConv.set(convId, Boolean(prevHasOlder && pageHasMore));
        const preservedCursor = Number.isFinite(prevCursor) && Number.isFinite(nextCursor)
          ? Math.min(prevCursor, nextCursor)
          : (prevCursor ?? nextCursor);
        nextBeforeSeqByConv.set(convId, preservedCursor);
      }

      if (convId === activeConversationId) {
        ask.checkSources();
        renderMessages({ preserveScroll: Boolean(beforeSeq) });
      }
      return true;
    } catch (error) {
      if (epoch !== sessionEpoch || threadLoads.get(convId) !== request) return false;
      if (handleChatError(error)) return false;
      if (!beforeSeq) {
        failedHistory.add(convId);
        if (convId === activeConversationId) renderMessages();
      } else if (!fromAsk && convId === activeConversationId) {
        setComposerStatus('historyError');
      }
      return false;
    } finally {
      if (threadLoads.get(convId) === request) threadLoads.delete(convId);
    }
  }

  function focusInbox(conversationId) {
    const row = Array.from(els.inboxList?.children || [])
      .find((item) => item.dataset.conversationId === conversationId);
    (row || els.searchInput)?.focus();
  }

  function syncFilterTabs() {
    for (const [node, mode] of [
      [els.filterAll, 'all'],
      [els.filterUnread, 'unread'],
      [els.filterArchived, 'archived'],
      [els.filterGroups, 'groups'],
    ]) {
      if (!node) continue;
      node.classList.toggle('is-active', filterMode === mode);
      node.setAttribute('aria-pressed', String(filterMode === mode));
    }
  }

  function setFilterMode(mode) {
    filterMode = ['all', 'unread', 'archived', 'groups'].includes(mode) ? mode : 'all';
    if (filterMode === 'archived' && !archivedConversationsLoaded && !archivedConversationsLoading
        && enabled && account) {
      void loadArchivedConversations();
      return;
    }
    renderInbox();
  }

  function renderInboxStatus(visible = false) {
    const showArchived = filterMode === 'archived';
    const archivedBusy = showArchived && archivedConversationsLoading && !archivedConversationsLoaded;
    const archivedError = showArchived && archivedConversationsFailed && !archivedConversationsLoading;
    let retry = false;
    let text = '';
    let info = false;
    if (loadingInbox && (!inboxLoaded || inboxLoadFailed)) {
      text = tr('loadingInbox');
      info = true;
    } else if (inboxLoadFailed) {
      text = tr(conversations.length ? 'inboxRefreshError' : 'inboxError');
      retry = !loadingInbox;
    } else if (archivedBusy) {
      text = tr('loadingInbox');
      info = true;
    } else if (archivedError) {
      text = tr(archivedConversationsLoaded ? 'archivedRefreshError' : 'archivedLoadError');
      retry = true;
    } else if (inboxLoaded && !visible) {
      const key = searchTerm.trim() ? 'inboxNoMatches'
        : filterMode === 'unread' ? 'unreadEmpty'
          : filterMode === 'archived' ? 'archivedEmpty'
            : filterMode === 'groups' ? 'groupsEmpty' : 'inboxEmpty';
      text = tr(key);
      info = true;
    }
    if (els.inboxRetry) {
      els.inboxRetry.hidden = !retry;
      els.inboxRetry.textContent = tr('tryAgain');
    }
    if (text) {
      showStatus(els.inboxStatus, text, info);
    } else {
      clearStatus(els.inboxStatus);
    }
  }

  function renderInbox() {
    if (!els.inboxList) return;
    const focusedConversationId = doc.activeElement?.dataset?.conversationId;
    els.inboxList.replaceChildren();

    syncFilterTabs();

    const q = searchTerm.trim().toLowerCase();
    const visible = conversations.filter((conv) => {
      if (filterMode === 'archived') {
        if (!conv.archived) return false;
      } else {
        if (conv.archived) return false;
        if (filterMode === 'unread' && !(Number(conv.unreadCount || 0) > 0)) return false;
        if (filterMode === 'groups' && conv.type !== 'GROUP') return false;
      }
      if (q) {
        const title = conversationTitle(conv).toLowerCase();
        const snippet = snippetForConversation(conv).toLowerCase();
        if (!title.includes(q) && !snippet.includes(q)) return false;
      }
      return true;
    });

    renderInboxStatus(visible.length > 0);
    if (!visible.length) {
      if (focusedConversationId) focusInbox(focusedConversationId);
      return;
    }
    for (const conv of visible) {
      const btn = el('button', 'chat-inbox-row');
      btn.type = 'button';
      btn.dataset.conversationId = conv.id;
      const isSelected = conv.id === activeConversationId;
      if (isSelected) btn.classList.add('is-active');
      if (Number(conv.unreadCount || 0) > 0) btn.classList.add('has-unread');
      btn.setAttribute('aria-current', isSelected ? 'true' : 'false');

      const avatarWrap = el('span', 'chat-row-avatar-wrap');
      avatarWrap.append(avatarNodeFor(conversationAvatarTarget(conv), 'avatar-sm'));
      if (conv.type === 'DIRECT' && conv.peerPresence?.online) {
        const dot = el('span', 'chat-presence-dot');
        dot.setAttribute('aria-hidden', 'true');
        avatarWrap.append(dot);
      }

      const main = el('span', 'chat-row-main');
      const top = el('span', 'chat-row-top');
      const titleEl = el('span', 'chat-row-title', conversationTitle(conv));
      top.append(titleEl);
      if (conv.pinned) {
        top.append(el('span', 'chat-pin-tag', tr('pinnedTag')));
      }
      const timeText = conv.lastMessage?.createdAt ? formatRelativeTime(conv.lastMessage.createdAt) : '';
      if (timeText) {
        top.append(el('span', 'chat-row-time', timeText));
      }

      const bottom = el('span', 'chat-row-bottom');
      bottom.append(el('span', 'chat-row-snippet', snippetForConversation(conv)));
      const unread = Math.max(0, Number(conv.unreadCount || 0));
      if (unread > 0) {
        bottom.append(el('span', 'chat-unread-pill', unread > 99 ? '99+' : String(unread)));
      }

      main.append(top, bottom);
      btn.append(avatarWrap, main);
      btn.addEventListener('click', () => void openConversation(conv.id));
      els.inboxList.append(btn);
    }
    if (focusedConversationId) focusInbox(focusedConversationId);
  }

  function renderThreadHeader() {
    ask.sync(lang);
    const conv = conversations.find((c) => c.id === activeConversationId);
    if (els.wallpaperBtn) {
      els.wallpaperBtn.hidden = !Boolean(enabled && account && conv);
    }
    wallpaper.sync(lang);
    wallpaper.apply(conv || null);
    applyArchiveButtonState(conv || null, Boolean(conv && archivingConversations.has(conv.id)));
    renderPinnedBanner();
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
    const canCall = Boolean(enabled && account && conv.type === 'DIRECT' && !encrypted);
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
        els.threadStatus.textContent = tr('typing', { name: typing.name });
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

  function applyComposerAvailability() {
    const conv = conversations.find((c) => c.id === activeConversationId);
    const sending = submitting.has(activeConversationId);
    const locked = !enabled || !conv || isEncryptedConversation(conv) || sending;
    if (els.messageInput) els.messageInput.disabled = locked;
    if (els.fileInput) els.fileInput.disabled = locked;
    if (els.sendBtn) {
      els.sendBtn.disabled = locked || Boolean(pendingFileRejection && contextMode?.kind !== 'edit');
      const label = els.sendBtn.querySelector('.sr-only') || els.sendBtn;
      label.textContent = sending ? tr('sending') : tr('send');
      els.sendBtn.setAttribute('aria-busy', String(sending));
    }
    if (els.attachMenuBtn) els.attachMenuBtn.disabled = locked;
  }

  function touchAttachmentUrl(path, entry) {
    attachmentUrls.delete(path);
    attachmentUrls.set(path, entry);
  }

  function evictOldestAttachmentUrls() {
    if (attachmentUrls.size <= ATTACHMENT_URL_CACHE_LIMIT) return;
    for (const [key, entry] of attachmentUrls) {
      if (attachmentUrls.size <= ATTACHMENT_URL_CACHE_LIMIT) break;
      if (!entry.objectUrl || displayedAttachmentPaths.has(key)) continue;
      attachmentUrls.delete(key);
      if (objectUrls.delete(entry.objectUrl)) {
        try {
          URLImpl?.revokeObjectURL?.(entry.objectUrl);
        } catch {
          // Ignore mock URL errors.
        }
      }
    }
  }

  function closeImageLightbox() {
    lightboxState = null;
    if (els.imageLightboxImg) els.imageLightboxImg.removeAttribute('src');
    if (els.imageLightboxCaption) els.imageLightboxCaption.textContent = '';
    if (els.imageLightbox?.open) {
      els.imageLightbox.close?.();
    }
  }

  function openImageLightbox(path, att) {
    if (!path || !els.imageLightbox || !els.imageLightboxImg) return;
    const label = att?.originalName || tr('viewImage');
    lightboxState = { path, filename: att?.originalName || 'image' };
    els.imageLightboxImg.alt = label;
    if (els.imageLightboxCaption) els.imageLightboxCaption.textContent = label;
    if (els.imageLightboxDownload) els.imageLightboxDownload.textContent = tr('lightboxDownload');
    els.imageLightboxClose?.setAttribute('aria-label', tr('lightboxClose'));
    const entry = attachmentUrls.get(path);
    if (entry?.objectUrl) {
      els.imageLightboxImg.src = entry.objectUrl;
    } else {
      els.imageLightboxImg.removeAttribute('src');
      void populateAuthenticatedImage(path, els.imageLightboxImg);
    }
    if (typeof els.imageLightbox.showModal === 'function') {
      if (!els.imageLightbox.open) els.imageLightbox.showModal();
    } else {
      els.imageLightbox.setAttribute('open', '');
    }
  }

  function updateLastOwnReceiptInPlace(convId) {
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

  async function populateAuthenticatedImage(path, mediaEl, containerEl = null) {
    // Pin during render, before the blob resolves and before the element has a src.
    displayedAttachmentPaths.add(path);
    const epoch = sessionEpoch;
    let entry = attachmentUrls.get(path);
    try {
      if (entry) {
        touchAttachmentUrl(path, entry);
        if (entry.objectUrl) {
          if (epoch === sessionEpoch && mediaEl.isConnected) {
            mediaEl.src = entry.objectUrl;
          }
          return;
        }
      } else {
        entry = { promise: null, objectUrl: null };
        entry.promise = client.fetchChatAttachmentBlob(path)
          .then((blob) => {
            if (attachmentUrls.get(path) !== entry) {
              throw new Error('stale attachment');
            }
            const objUrl = URLImpl.createObjectURL(blob);
            objectUrls.add(objUrl);
            entry.objectUrl = objUrl;
            evictOldestAttachmentUrls();
            return objUrl;
          })
          .catch((err) => {
            if (attachmentUrls.get(path) === entry) {
              attachmentUrls.delete(path);
            }
            throw err;
          });
        attachmentUrls.set(path, entry);
      }
      // Even a cache hit must yield until renderMessages attaches the new row.
      const url = await entry.promise;
      if (epoch === sessionEpoch && mediaEl.isConnected && url) {
        mediaEl.src = url;
      }
    } catch (error) {
      if (epoch !== sessionEpoch) return;
      if (handleChatError(error)) return;
      if (containerEl && containerEl.isConnected) {
        const fallback = el('div', 'chat-attachment-error');
        fallback.setAttribute('role', 'status');
        fallback.append(el('span', '', tr('mediaLoadFailed')));
        const retryBtn = el('button', 'button button-secondary', tr('tryAgain'));
        retryBtn.type = 'button';
        retryBtn.addEventListener('click', () => {
          containerEl.replaceChildren(mediaEl);
          void populateAuthenticatedImage(path, mediaEl, containerEl);
        });
        fallback.append(retryBtn);
        containerEl.replaceChildren(fallback);
      }
    }
  }

  async function downloadAuthenticatedFile(path, filename) {
    const epoch = sessionEpoch;
    try {
      const blob = await client.fetchChatAttachmentBlob(path);
      if (epoch !== sessionEpoch) return;
      const url = URLImpl.createObjectURL(blob);
      objectUrls.add(url);
      const link = doc.createElement('a');
      link.href = url;
      link.download = filename || 'attachment';
      doc.body.appendChild(link);
      link.click?.();
      link.remove();
      setTimer(() => {
        if (objectUrls.delete(url)) {
          URLImpl?.revokeObjectURL?.(url);
        }
      }, 60_000);
    } catch (error) {
      if (epoch === sessionEpoch && !handleChatError(error)) {
        showStatus(els.composerStatus, tr('downloadFailed'));
      }
    }
  }

  function buildAttachmentView(att) {
    const kind = attachmentMediaKind(att);
    const path = resolveAttachmentPath(att?.id) || resolveAttachmentPath(att?.url);
    const wrap = el('div', `chat-msg-attachment is-${kind.toLowerCase()}`);
    if (kind === 'IMAGE' && path) {
      const img = el('img', 'chat-msg-image');
      img.alt = att.originalName || tr('attachmentImageAlt');
      img.loading = 'lazy';
      if (Number.isInteger(att.width) && att.width > 0) img.setAttribute('width', String(att.width));
      if (Number.isInteger(att.height) && att.height > 0) img.setAttribute('height', String(att.height));
      const trigger = el('button', 'chat-image-trigger');
      trigger.type = 'button';
      trigger.setAttribute('aria-label', tr('openImageLightbox'));
      trigger.append(img);
      trigger.addEventListener('click', () => openImageLightbox(path, att));
      wrap.append(trigger);
      const cached = attachmentUrls.get(path);
      if (cached?.objectUrl) {
        displayedAttachmentPaths.add(path);
        touchAttachmentUrl(path, cached);
        img.src = cached.objectUrl;
      } else {
        void populateAuthenticatedImage(path, img, wrap);
      }
      return wrap;
    }
    if (kind === 'AUDIO' && path) {
      const audio = el('audio', 'chat-msg-audio');
      audio.controls = true;
      audio.preload = 'metadata';
      wrap.append(audio);
      void populateAuthenticatedImage(path, audio, wrap);
      return wrap;
    }
    if (kind === 'VIDEO' && path) {
      const video = el('video', 'chat-msg-video');
      video.controls = true;
      video.playsInline = true;
      video.preload = 'metadata';
      wrap.append(video);
      void populateAuthenticatedImage(path, video, wrap);
      return wrap;
    }
    const label = att.originalName || tr('attachmentLabel');
    const sizeLabel = att.sizeBytes ? ` (${formatBytes(att.sizeBytes)})` : '';
    const btn = el('button', 'button button-secondary chat-file-download', `${tr('downloadFile', { name: label })}${sizeLabel}`);
    btn.type = 'button';
    btn.addEventListener('click', () => {
      if (path) void downloadAuthenticatedFile(path, att.originalName || 'file');
    });
    wrap.append(btn);
    return wrap;
  }

  function openSharedMap(shared) {
    const lat = formatCoordinate(shared.latitude);
    const lon = formatCoordinate(shared.longitude);
    const url = `https://www.openstreetmap.org/?mlat=${lat}&mlon=${lon}#map=16/${lat}/${lon}`;
    const opener = typeof win?.open === 'function'
      ? win.open.bind(win)
      : (typeof window !== 'undefined' && typeof window.open === 'function' ? window.open.bind(window) : null);
    if (opener) {
      opener(url, '_blank', 'noopener');
    }
  }

  function buildLocationView(shared) {
    const wrap = el('div', 'chat-msg-location-card');
    wrap.setAttribute('role', 'group');
    wrap.setAttribute('aria-label', `${shared.label || tr('locationTitle')}: ${coordinates(shared)}`);
    const head = el('div', 'chat-msg-location-head');
    head.append(el('span', 'chat-msg-location-title', shared.label || tr('locationTitle')));
    head.append(el('span', 'chat-msg-location-coords', coordinates(shared)));
    wrap.append(head);
    const btn = el('button', 'button button-secondary chat-location-open', tr('openMap'));
    btn.type = 'button';
    btn.addEventListener('click', () => openSharedMap(shared));
    wrap.append(btn);
    populateLocationThumb(wrap, shared);
    return wrap;
  }

  function fetchCachedTileBlob(z, x, y) {
    const key = `${z}/${x}/${y}`;
    const existing = locationTileBlobs.get(key);
    if (existing) {
      // Refresh LRU position.
      locationTileBlobs.delete(key);
      locationTileBlobs.set(key, existing);
      return existing;
    }
    const promise = Promise.resolve()
      .then(() => client.fetchMapTileBlob(z, x, y))
      .catch((err) => {
        if (locationTileBlobs.get(key) === promise) {
          locationTileBlobs.delete(key);
        }
        throw err;
      });
    locationTileBlobs.set(key, promise);
    if (locationTileBlobs.size > LOCATION_TILE_CACHE_LIMIT) {
      const oldestKey = locationTileBlobs.keys().next().value;
      if (oldestKey !== undefined) locationTileBlobs.delete(oldestKey);
    }
    return promise;
  }

  // Renders a static tile thumbnail with a pin at the point, fetched through the
  // authenticated proxy (a raw <img> cannot carry the bearer token). On failure
  // or a disabled proxy (404) the thumbnail is removed and the card stays.
  function populateLocationThumb(card, shared, renderEpoch = locationRenderSeq) {
    if (!client || typeof client.fetchMapTileBlob !== 'function') return;
    const epoch = sessionEpoch;
    const z = 16;
    const t = tileFor(shared.latitude, shared.longitude, z);
    const thumb = el('div', 'chat-msg-location-thumb');
    thumb.setAttribute('aria-hidden', 'true');
    if (typeof card.insertBefore === 'function') {
      card.insertBefore(thumb, card.firstChild);
    } else if (typeof card.prepend === 'function') {
      card.prepend(thumb);
    } else {
      card.append(thumb);
    }
    let cancelled = false;
    const isStale = () => cancelled || epoch !== sessionEpoch || renderEpoch !== locationRenderSeq || !card.isConnected;
    fetchCachedTileBlob(z, t.xtile, t.ytile)
      .then((blob) => {
        if (isStale() || !blob) {
          cancelled = true;
          return;
        }
        const url = URLImpl.createObjectURL(blob);
        locationObjectUrls.add(url);
        const img = el('img', 'chat-msg-location-tile');
        img.alt = '';
        img.src = url;
        const pin = el('span', 'chat-msg-location-pin');
        pin.style.left = `${(t.px / 256) * 100}%`;
        pin.style.top = `${(t.py / 256) * 100}%`;
        thumb.append(img, pin);
      })
      .catch(() => {
        if (!isStale()) thumb.remove();
      });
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

  function closeMessageOptions(opt) {
    if (!opt) return;
    opt.open = false;
    opt.querySelector('.chat-reaction-picker')?.remove();
    const act = opt.querySelector('.chat-msg-actions');
    if (act) act.hidden = false;
    opt.querySelector('[data-react-trigger-for]')?.setAttribute('aria-expanded', 'false');
  }

  function renderMessages({ preserveScroll = false } = {}) {
    if (!els.messagesList || !activeConversationId) return;
    const conv = conversations.find((c) => c.id === activeConversationId);
    const msgs = messagesByConv.get(activeConversationId) || [];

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
    staleRenderedThreads.delete(activeConversationId);

    locationRenderSeq += 1;
    revokeLocationUrls();
    displayedAttachmentPaths.clear();
    const nodes = [];
    if (failedHistory.has(activeConversationId)) {
      const convId = activeConversationId;
      const retry = el('button', 'button button-secondary chat-load-older chat-history-retry', tr('retryHistory'));
      retry.type = 'button';
      retry.addEventListener('click', () => {
        if (activeConversationId === convId && !threadLoads.has(convId)) void openConversation(convId);
      });
      nodes.push(el('p', 'status-message', tr('historyError')), retry);
    }
    if (!msgs.length) {
      els.messagesList.replaceChildren(...nodes);
      evictOldestAttachmentUrls();
      if (!failedHistory.has(activeConversationId)) {
        const emptyEl = el('p', 'status-message info', tr('noMessages'));
        emptyEl.setAttribute('role', 'status');
        els.messagesList.append(emptyEl);
      }
      renderPinnedBanner();
      return;
    }

    const lastOwnMsg = [...msgs].reverse().find((m) => account && m.senderId === account.id && Number.isFinite(m.seq));
    const convReadSeq = Math.max(readReceiptByConv.get(activeConversationId) || 0);
    const convDeliveredSeq = Math.max(deliveredReceiptByConv.get(activeConversationId) || 0);
    const composingLocked = submitting.has(activeConversationId);
    const locale = lang === 'vi' ? 'vi-VN' : 'en-US';
    const dayFormat = new Intl.DateTimeFormat(locale, { dateStyle: 'medium' });
    const timeFormat = new Intl.DateTimeFormat(locale, { timeStyle: 'short' });
    let previousDay = '';

    for (const msg of msgs) {
      const timestamp = safeTimestampMs(msg.createdAt);
      if (timestamp) {
        const day = dayFormat.format(timestamp);
        if (day !== previousDay) {
          nodes.push(el('div', 'chat-day', day));
          previousDay = day;
        }
      }
      if (msg.type === 'SYSTEM') {
        const sysRow = el('div', 'chat-msg-system', formatCallSystemText(msg.content || ''));
        sysRow.dataset.messageId = msg.id;
        nodes.push(sysRow);
        continue;
      }

      const own = Boolean(account && msg.senderId === account.id);
      const row = el('article', `chat-msg-row ${own ? 'is-own' : 'is-peer'}`);
      row.dataset.messageId = msg.id;

      if (!own && conv?.type === 'GROUP') {
        row.append(el('span', 'chat-msg-sender', msg.senderDisplayName || tr('memberFallback')));
      }

      const bubble = el('div', 'chat-msg-bubble');
      if (msg.optimistic) bubble.classList.add('is-optimistic');
      if (msg.deletedAt) bubble.classList.add('is-recalled');

      if (!msg.deletedAt && msg.replyTo) {
        const quote = el('div', 'chat-msg-quote');
        quote.append(el('span', 'chat-quote-author', msg.replyTo.senderDisplayName || 'NexaChat'));
        const qText = msg.replyTo.deletedAt
          ? tr('recalledMessage')
          : (msg.replyTo.contentSnippet ? humanizeSharedText(msg.replyTo.contentSnippet.trim()) : tr('attachmentLabel'));
        quote.append(el('span', 'chat-quote-snippet', qText));
        bubble.append(quote);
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
            const stickerBadge = el('p', 'chat-msg-text chat-msg-sticker', tr('stickerPlaceholder'));
            stickerBadge.dataset.stickerPack = shared.packId;
            stickerBadge.dataset.stickerId = shared.stickerId;
            stickerBadge.setAttribute('aria-label', `${tr('stickerPlaceholder')} (${shared.packId}/${shared.stickerId})`);
            bubble.append(stickerBadge);
          } else if (shared && shared.kind === 'contact') {
            const contactCard = el('div', 'chat-msg-contact');
            contactCard.append(el('p', 'chat-msg-text', `${tr('contactPrefix')}${shared.displayName}`));
            contactCard.append(el('span', 'chat-msg-contact-phone', shared.phone));
            bubble.append(contactCard);
          } else if (shared) {
            bubble.append(el('p', 'chat-msg-text', humanizeSharedText(msg.content)));
          } else {
            bubble.append(el('p', 'chat-msg-text', msg.content));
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
      if (timestamp) {
        const time = el('time', 'chat-msg-time', timeFormat.format(timestamp));
        time.dateTime = new Date(timestamp).toISOString();
        meta.append(time);
      }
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
        options.append(trigger, actions);
        options.addEventListener('toggle', () => {
          if (!options.isConnected) return;
          if (!options.open) {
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
            targetRow?.querySelector?.('.chat-reaction-choice')?.focus?.();
          } else {
            targetRow?.querySelector?.('.chat-msg-more')?.focus?.();
          }
        });
        actions.append(reactBtn);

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
              void toggleReaction(msg, emoji, mine);
            });
            picker.append(eBtn);
          }
          options.append(picker);
        }
      }

      nodes.push(row);
    }

    els.messagesList.replaceChildren(...nodes);
    evictOldestAttachmentUrls();
    renderPinnedBanner();
    if (preserveScroll) {
      const nextHeight = scrollBox.scrollHeight || 0;
      scrollBox.scrollTop = prevScrollTop + Math.max(0, nextHeight - prevScrollHeight);
    } else if ((wasNearBottom || firstPaint) && typeof scrollBox.scrollHeight === 'number') {
      scrollBox.scrollTop = scrollBox.scrollHeight;
    } else if (typeof scrollBox.scrollTop === 'number') {
      scrollBox.scrollTop = prevScrollTop;
    }
  }

  function startReply(msg) {
    if (submitting.has(activeConversationId)) return;
    if (contextMode?.kind === 'edit' && els.messageInput) {
      els.messageInput.value = contextMode.previousDraft || '';
      resizeComposer();
    }
    contextMode = { kind: 'reply', message: msg };
    renderContextBar();
    els.messageInput?.focus?.();
  }

  function startEdit(msg) {
    if (submitting.has(activeConversationId) || !msg || isStructuredWireToken(msg.content)) return;
    const prevDraft = contextMode?.kind === 'edit'
      ? (contextMode.previousDraft ?? '')
      : (els.messageInput?.value || '');
    contextMode = { kind: 'edit', message: msg, previousDraft: prevDraft };
    renderContextBar();
    if (els.messageInput) {
      els.messageInput.value = msg.content || '';
      resizeComposer();
      els.messageInput.focus?.();
    }
  }

  function clearContextBar() {
    const previous = contextMode;
    contextMode = null;
    if (previous?.kind === 'edit' && els.messageInput) {
      els.messageInput.value = previous.previousDraft || '';
      resizeComposer();
    }
    renderContextBar();
    persistActiveDraft();
    if (previous) {
      els.messageInput?.focus?.();
    }
  }

  function renderContextBar() {
    applyComposerAvailability();
    if (els.contextBar) els.contextBar.hidden = !contextMode;
    if (!els.contextLabel) return;
    if (!contextMode) {
      els.contextLabel.textContent = '';
    } else if (contextMode.kind === 'edit') {
      els.contextLabel.textContent = tr('editingMessage');
    } else {
      els.contextLabel.textContent = tr('replyingTo', { name: contextMode.message.senderDisplayName || 'NexaChat' });
    }
  }

  function clearPendingAttachment() {
    pendingFile = null;
    pendingFileRejection = null;
    if (els.fileInput) els.fileInput.value = '';
    renderAttachmentPreview();
  }

  function renderAttachmentPreview() {
    if (els.attachmentPreview) els.attachmentPreview.hidden = !pendingFile;
    if (els.attachmentName) {
      els.attachmentName.textContent = pendingFile ? `${pendingFile.name} (${formatBytes(pendingFile.size)})` : '';
    }
    if (els.attachmentStatus) {
      const feedback = pendingFileRejection ? tr(pendingFileRejection) : '';
      if (els.attachmentStatus.textContent !== feedback) els.attachmentStatus.textContent = feedback;
    }
    applyComposerAvailability();
  }

  function setComposerStatus(key = null) {
    composerStatusKey = key;
    if (key) showStatus(els.composerStatus, tr(key));
    else clearStatus(els.composerStatus);
  }

  function setThreadStatus(convId, key) {
    if (convId === activeConversationId) setComposerStatus(key);
    else setDraft(convId, { ...(drafts.get(convId) || restoreDraftForConversation(convId)), status: key });
  }

  function setComposeActionsDisabled(disabled) {
    els.messagesList?.querySelectorAll('[data-compose-action]').forEach((button) => { button.disabled = disabled; });
  }

  function draftStorageKeyFor(accountId) {
    return `${DRAFT_STORAGE_PREFIX}${accountId}`;
  }

  function readStoredDrafts() {
    if (!draftStorage || !account?.id) return {};
    try {
      const raw = draftStorage.getItem(draftStorageKeyFor(String(account.id)));
      if (!raw) return {};
      const parsed = JSON.parse(raw);
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return {};
      const result = {};
      for (const [convId, value] of Object.entries(parsed)) {
        if (typeof value === 'string' && value) result[convId] = value;
      }
      return result;
    } catch {
      return {};
    }
  }

  function readStoredDraft(convId) {
    if (!convId) return '';
    return readStoredDrafts()[convId] || '';
  }

  function writeStoredDraft(convId, text) {
    if (!draftStorage || !account?.id || !convId) return;
    const key = draftStorageKeyFor(String(account.id));
    try {
      const stored = readStoredDrafts();
      const clean = typeof text === 'string' ? text.slice(0, 10000) : '';
      if (clean) {
        delete stored[convId];
        stored[convId] = clean;
        const ids = Object.keys(stored);
        for (let i = 0; i < ids.length - MAX_STORED_DRAFTS; i += 1) delete stored[ids[i]];
      } else {
        delete stored[convId];
      }
      if (Object.keys(stored).length === 0) {
        draftStorage.removeItem(key);
      } else {
        draftStorage.setItem(key, JSON.stringify(stored));
      }
    } catch {
      // Storage can be unavailable (private mode or quota); memory drafts still work.
    }
  }

  function clearStoredDrafts(accountId) {
    if (!draftStorage || !accountId) return;
    try {
      draftStorage.removeItem(draftStorageKeyFor(String(accountId)));
    } catch {
      // Ignore storage failures during sign-out.
    }
  }

  function persistActiveDraft() {
    if (!account?.id || !activeConversationId || !els.messageInput) return;
    const text = contextMode?.kind === 'edit'
      ? (contextMode.previousDraft ?? '')
      : (els.messageInput.value || '');
    writeStoredDraft(activeConversationId, text);
  }

  function getDraft(convId) {
    if (convId !== activeConversationId) return drafts.get(convId) || {};
    return {
      text: els.messageInput?.value || '', context: contextMode, file: pendingFile,
      fileRejection: pendingFileRejection, status: composerStatusKey,
    };
  }

  function restoreDraftForConversation(convId) {
    const memoryDraft = drafts.get(convId);
    if (memoryDraft) {
      return memoryDraft.text ? memoryDraft : { ...memoryDraft, text: readStoredDraft(convId) };
    }
    const storedText = readStoredDraft(convId);
    return storedText ? { text: storedText } : {};
  }

  function setDraft(convId, draft = {}) {
    if (convId !== activeConversationId) {
      if (draft.text || draft.context || draft.file || draft.status) drafts.set(convId, draft);
      else drafts.delete(convId);
      const storedText = draft.context?.kind === 'edit'
        ? (draft.context.previousDraft ?? '')
        : (draft.text || '');
      if (convId) writeStoredDraft(convId, storedText);
      return;
    }
    if (els.messageInput) els.messageInput.value = draft.text || '';
    resizeComposer();
    contextMode = draft.context || null;
    pendingFile = draft.file || null;
    pendingFileRejection = pendingFile ? draft.fileRejection || null : null;
    if (els.fileInput) els.fileInput.value = '';
    renderContextBar();
    renderAttachmentPreview();
    setComposerStatus(draft.status);
    if (activeConversationId) {
      const stored = contextMode?.kind === 'edit'
        ? (contextMode.previousDraft ?? '')
        : (draft.text || '');
      writeStoredDraft(activeConversationId, stored);
    }
  }

  async function toggleReaction(msg, emoji, currentlyByMe) {
    const convId = activeConversationId;
    if (!convId || !msg?.id) return;
    const epoch = sessionEpoch;
    setComposerStatus();
    try {
      await client.setMessageReaction(msg.id, emoji, !currentlyByMe);
      if (epoch !== sessionEpoch) return;
      const list = messagesByConv.get(convId) || [];
      messagesByConv.set(convId, list.map((m) => {
        if (m.id !== msg.id) return m;
        const current = normalizeReactions(m.reactions, account?.id);
        const existingReaction = current.find((r) => r.emoji === emoji);
        if (Boolean(existingReaction?.byMe) === !currentlyByMe) return m;
        let next;
        if (currentlyByMe) {
          next = current
            .map((r) => (r.emoji === emoji ? { ...r, count: r.count - 1, byMe: false } : r))
            .filter((r) => r.count > 0);
        } else {
          const found = current.find((r) => r.emoji === emoji);
          if (found) {
            next = current.map((r) => (r.emoji === emoji ? { ...r, count: r.count + 1, byMe: true } : r));
          } else {
            next = [...current, { emoji, count: 1, byMe: true }];
          }
        }
        return { ...m, reactions: next };
      }));
      if (convId === activeConversationId) renderMessages({ preserveScroll: true });
    } catch (error) {
      if (epoch === sessionEpoch && !handleChatError(error)) {
        setThreadStatus(convId, 'reactFailed');
      }
    }
  }

  async function recallMessage(msg) {
    const convId = activeConversationId;
    if (!convId || !msg?.id) return;
    const epoch = sessionEpoch;
    setComposerStatus();
    try {
      await client.deleteMessage(convId, msg.id);
      if (epoch === sessionEpoch) {
        applyDeletedMessage(convId, { messageId: msg.id, seq: msg.seq });
      }
    } catch (error) {
      if (epoch === sessionEpoch && !handleChatError(error)) {
        setThreadStatus(convId, error instanceof SocialApiError
          && error.payload?.error?.code === 'RECALL_WINDOW_EXPIRED' ? 'recallExpired' : 'recallFailed');
      }
    }
  }

  async function handleSubmitComposer(event) {
    event?.preventDefault?.();
    const convId = activeConversationId;
    if (!enabled || !account || !convId || submitting.has(convId)) return;
    const conv = conversations.find((c) => c.id === convId);
    if (!conv || isEncryptedConversation(conv)) return;

    const epoch = sessionEpoch;
    const draft = getDraft(convId);
    const text = draft.text.trim();
    const editing = draft.context?.kind === 'edit';
    if (draft.fileRejection && !editing) return;
    if (!text && (editing || !draft.file)) {
      setComposerStatus('emptyDraftError');
      return;
    }

    submitting.add(convId);
    applyComposerAvailability();
    setComposeActionsDisabled(true);
    setComposerStatus();
    let optimisticId;
    let uploadingAttachment = false;
    try {
      if (editing) {
        const updated = await client.editMessage(convId, draft.context.message.id, text);
        if (epoch !== sessionEpoch) return;
        if (updated) applyIncomingMessage(convId, updated, false);
        const current = getDraft(convId);
        if (current.context === draft.context && current.text === draft.text) {
          setDraft(convId, {
            text: current.context?.previousDraft || '',
            file: current.file,
            fileRejection: current.fileRejection,
          });
        }
        return;
      }

      const file = draft.file;
      const replyToId = draft.context?.kind === 'reply' ? draft.context.message.id : null;
      const clientMessageId = makeId();
      optimisticId = `optimistic-${clientMessageId}`;
      let type = file ? messageTypeForMime(file.type) : 'TEXT';
      const optimisticMsg = {
        id: optimisticId,
        conversationId: convId,
        senderId: account.id,
        senderDisplayName: account.displayName || tr('youFallback'),
        type,
        content: text,
        clientMessageId,
        replyToId,
        attachments: [],
        reactions: [],
        createdAt: new Date().toISOString(),
        optimistic: true,
      };
      messagesByConv.set(convId, [...(messagesByConv.get(convId) || []), optimisticMsg]);
      renderMessages();
      setDraft(convId);
      const attachmentIds = [];
      if (file) {
        uploadingAttachment = true;
        const uploaded = await client.uploadChatAttachment(file);
        uploadingAttachment = false;
        if (epoch !== sessionEpoch) return;
        if (uploaded?.id) attachmentIds.push(uploaded.id);
        type = messageTypeForMime(uploaded?.mimeType || file.type);
      }
      const sent = await client.sendMessage(convId, {
        type,
        content: text || file?.name || '',
        clientMessageId,
        replyToId: replyToId || undefined,
        attachmentIds: attachmentIds.length ? attachmentIds : undefined,
      });
      if (epoch === sessionEpoch && sent) applyIncomingMessage(convId, sent, false);
    } catch (error) {
      if (epoch !== sessionEpoch || handleChatError(error)) return;
      if (optimisticId) {
        const list = messagesByConv.get(convId) || [];
        messagesByConv.set(convId, list.filter((m) => m.id !== optimisticId));
        if (activeConversationId === convId) renderMessages({ preserveScroll: true });
      }
      const current = getDraft(convId);
      const restore = editing || current.text || current.context || current.file ? current : draft;
      let fileRejection = null;
      if (uploadingAttachment && error instanceof SocialApiError && restore.file === draft.file) {
        if (error.status === 413) fileRejection = 'uploadTooLarge';
        if (error.payload?.error?.code === 'MIME_NOT_ALLOWED') fileRejection = 'uploadTypeNotSupported';
      }
      const failureStatus = editing ? 'editFailed' : 'sendFailed';
      setDraft(convId, {
        ...restore,
        fileRejection: fileRejection || restore.fileRejection,
        status: fileRejection ? null : failureStatus,
      });
    } finally {
      if (epoch === sessionEpoch) {
        submitting.delete(convId);
        if (activeConversationId === convId) {
          applyComposerAvailability();
          setComposeActionsDisabled(false);
        }
      }
    }
  }

  function isThreadVisible() {
    return enabled && account && activeView === 'chat' && activeConversationId
      && (mobileView === 'thread' || !isNarrowViewport());
  }

  function isCurrentLocationRequest(request) {
    return isThreadVisible()
      && request.epoch === sessionEpoch && request.seq === locationRequestSeq
      && request.convId === activeConversationId;
  }

  async function sendLocation({ convId, latitude, longitude }, label) {
    if (!enabled || !account || convId !== activeConversationId || submitting.has(convId)) return;
    const conv = conversations.find((c) => c.id === convId);
    if (!conv || isEncryptedConversation(conv)) return;
    const epoch = sessionEpoch;
    const wire = encodeLocation(latitude, longitude, label);
    const replyToId = contextMode && contextMode.kind === 'reply' ? contextMode.message.id : null;
    const clientMessageId = makeId();
    const optimisticId = `optimistic-${clientMessageId}`;
    const optimisticMsg = {
      id: optimisticId,
      conversationId: convId,
      senderId: account.id,
      senderDisplayName: account.displayName || tr('youFallback'),
      type: 'TEXT',
      content: wire,
      clientMessageId,
      replyToId,
      attachments: [],
      reactions: [],
      createdAt: new Date().toISOString(),
      optimistic: true,
    };
    submitting.add(convId);
    applyComposerAvailability();
    setComposeActionsDisabled(true);
    messagesByConv.set(convId, [...(messagesByConv.get(convId) || []), optimisticMsg]);
    renderMessages();
    if (replyToId && typeof clearContextBar === 'function') clearContextBar();
    try {
      const sent = await client.sendMessage(convId, { type: 'TEXT', content: wire, clientMessageId, replyToId: replyToId || undefined });
      if (epoch === sessionEpoch && sent) applyIncomingMessage(convId, sent, false);
    } catch (error) {
      if (epoch !== sessionEpoch || handleChatError(error)) return;
      const list = messagesByConv.get(convId) || [];
      messagesByConv.set(convId, list.filter((m) => m.id !== optimisticId));
      if (activeConversationId === convId) renderMessages({ preserveScroll: true });
      setThreadStatus(convId, 'sendFailed');
    } finally {
      if (epoch === sessionEpoch) {
        submitting.delete(convId);
        if (activeConversationId === convId) {
          applyComposerAvailability();
          setComposeActionsDisabled(false);
        }
      }
    }
  }

  function resetLocationFields() {
    if (els.locationDialog) els.locationDialog.__pendingLocation = null;
    if (els.locationCoords) els.locationCoords.textContent = '';
    if (els.locationLabelInput) els.locationLabelInput.value = '';
  }

  function closeLocationDialog() {
    locationRequestSeq += 1;
    if (composerStatusKey === 'locationFetching') setComposerStatus();
    resetLocationFields();
    if (els.locationDialog?.open) els.locationDialog.close?.();
  }

  function openLocationDialog(request, latitude, longitude) {
    if (typeof els.locationDialog?.showModal !== 'function') {
      setComposerStatus('locationUnsupported');
      return;
    }
    if (els.locationCoords) els.locationCoords.textContent = `${formatCoordinate(latitude)}, ${formatCoordinate(longitude)}`;
    if (els.locationLabelInput) els.locationLabelInput.value = '';
    els.locationDialog.__pendingLocation = { ...request, latitude, longitude };
    els.locationDialog.showModal();
    (els.locationLabelInput || els.locationCancelBtn)?.focus?.();
  }

  function startLocationShare() {
    if (!isThreadVisible()) return;
    closeLocationDialog();
    setComposerStatus();
    const conv = conversations.find((c) => c.id === activeConversationId);
    if (!conv || isEncryptedConversation(conv)) return;
    const geo = typeof navigator !== 'undefined' && navigator.geolocation;
    if (!geo || typeof geo.getCurrentPosition !== 'function') {
      setComposerStatus('locationUnsupported');
      return;
    }
    const request = { epoch: sessionEpoch, seq: locationRequestSeq, convId: activeConversationId };
    setComposerStatus('locationFetching');
    geo.getCurrentPosition(
      (pos) => {
        if (!isCurrentLocationRequest(request)) return;
        setComposerStatus();
        const c = pos && pos.coords;
        if (!c || !Number.isFinite(c.latitude) || !Number.isFinite(c.longitude)) {
          setComposerStatus('locationUnavailable');
          return;
        }
        openLocationDialog(request, c.latitude, c.longitude);
      },
      (err) => {
        if (!isCurrentLocationRequest(request)) return;
        setComposerStatus(err && err.code === 1 ? 'locationDenied' : 'locationUnavailable');
      },
      { timeout: 10000, maximumAge: 60000 },
    );
  }

  function toggleAttachMenu(force, { restoreFocus = false } = {}) {
    if (!els.attachMenu) return;
    const next = typeof force === 'boolean' ? force : els.attachMenu.hidden;
    els.attachMenu.hidden = !next;
    els.attachMenuBtn?.setAttribute('aria-expanded', next ? 'true' : 'false');
    if (next) {
      els.attachMenuFile?.focus?.();
    } else if (restoreFocus) {
      els.attachMenuBtn?.focus?.();
    }
  }

  function resizeComposer() {
    const input = els.messageInput;
    if (!input?.style || typeof input.scrollHeight !== 'number') return;
    if (!input.value) {
      if (input.style.height !== '') input.style.height = '';
      return;
    }
    const prevHeight = input.style.height;
    input.style.height = 'auto';
    const nextHeight = `${Math.min(120, Math.max(44, input.scrollHeight))}px`;
    if (prevHeight !== nextHeight) {
      input.style.height = nextHeight;
    } else {
      input.style.height = prevHeight;
    }
  }

  function handleComposerInput() {
    resizeComposer();
    persistActiveDraft();
    if (!enabled || !account || !activeConversationId) return;
    const conv = conversations.find((c) => c.id === activeConversationId);
    if (!conv || isEncryptedConversation(conv)) return;
    const now = Date.now();
    if (now - lastTypingSentAt >= TYPING_THROTTLE_MS) {
      lastTypingSentAt = now;
      stompClient?.sendTyping?.(activeConversationId, true);
    }
  }

  async function fetchDirectoryPeople(query, isStale) {
    const q = String(query || '').trim();
    let people;
    if (q) {
      const res = await client.searchChatUsers(q);
      people = Array.isArray(res) ? res : (res?.items || []);
    } else {
      if (!newDmContacts) {
        const res = await client.listChatContacts();
        if (isStale()) return null;
        newDmContacts = Array.isArray(res) ? res : (res?.items || []);
      }
      people = newDmContacts;
    }
    if (isStale()) return null;
    return people.filter((p) => {
      const uid = p && (p.contactUserId || p.userId || p.id);
      return Boolean(uid) && uid !== account?.id;
    });
  }

  function renderDirectoryStatus(container, key, onRetry) {
    if (!container) return;
    container.replaceChildren();
    const failed = key === 'searchUsersError' || key === 'contactsError';
    const status = el('p', failed ? 'status-message' : 'status-message info', tr(key));
    status.setAttribute('role', failed ? 'alert' : 'status');
    container.append(status);
    if (!failed) return;
    const retry = el('button', 'button button-secondary chat-contact-retry', tr('tryAgain'));
    retry.type = 'button';
    retry.addEventListener('click', onRetry);
    container.append(retry);
  }

  function renderNewDmStatus(key) {
    newDmStatusKey = key;
    renderDirectoryStatus(els.newResults, key, () => {
      els.newSearchInput?.focus?.();
      void renderNewDmResults(els.newSearchInput?.value || '');
    });
  }

  async function renderNewDmResults(query) {
    if (!els.newResults) return;
    const epoch = sessionEpoch;
    const seq = ++newDmSeq;
    const q = String(query || '').trim();
    renderNewDmStatus(q ? 'searchingUsers' : 'loadingContacts');
    try {
      const filtered = await fetchDirectoryPeople(
        q,
        () => !newDmOpen || epoch !== sessionEpoch || seq !== newDmSeq,
      );
      if (!filtered) return;
      newDmStatusKey = null;
      els.newResults.replaceChildren();
      if (!filtered.length) {
        renderNewDmStatus(q ? 'noSearchUsers' : 'noSuggestedContacts');
        return;
      }
      for (const person of filtered) {
        const uid = person.contactUserId || person.userId || person.id;
        const name = person.aliasName || person.displayName || person.phone || 'NexaChat';
        const row = el('button', 'chat-user-result');
        row.type = 'button';
        row.append(avatarNodeFor({ displayName: name, avatarUrl: person.avatarUrl }, 'avatar-sm'));
        const info = el('span', 'chat-user-result-meta');
        info.append(el('span', 'chat-user-result-name', name));
        if (person.phone) {
          info.append(el('span', 'chat-user-result-sub', person.phone));
        }
        row.append(info);
        row.addEventListener('click', () => {
          toggleNewDmPanel(false);
          void openDirectWithUser(uid);
        });
        els.newResults.append(row);
      }
    } catch (error) {
      if (newDmOpen && epoch === sessionEpoch && seq === newDmSeq && !handleChatError(error)) {
        renderNewDmStatus(q ? 'searchUsersError' : 'contactsError');
      }
    }
  }

  function toggleNewDmPanel(forceOpen) {
    newDmOpen = typeof forceOpen === 'boolean' ? forceOpen : !newDmOpen;
    if (els.newPanel) els.newPanel.hidden = !newDmOpen;
    if (els.newBtn) {
      els.newBtn.textContent = tr(newDmOpen ? 'cancel' : 'newChat');
      els.newBtn.setAttribute('aria-expanded', String(newDmOpen));
    }
    if (newDmOpen) {
      closeNewGroupDialog();
      if (els.newSearchInput) {
        els.newSearchInput.value = '';
        els.newSearchInput.focus?.();
      }
      void renderNewDmResults('');
    } else {
      newDmSeq += 1;
      newDmStatusKey = null;
      if (newDmTimer !== null) {
        clearTimer(newDmTimer);
        newDmTimer = null;
      }
      els.newResults?.replaceChildren();
    }
  }

  function resetNewGroupState() {
    groupSubmitting = false;
    groupSelectedMembers = new Map();
    groupStatusKey = null;
    groupStatusError = false;
    groupSearchSeq += 1;
    if (groupSearchTimer !== null) {
      clearTimer(groupSearchTimer);
      groupSearchTimer = null;
    }
    if (els.newGroupTitleInput) {
      els.newGroupTitleInput.value = '';
      els.newGroupTitleInput.removeAttribute('aria-invalid');
      els.newGroupTitleInput.disabled = false;
    }
    if (els.newGroupSearchInput) {
      els.newGroupSearchInput.value = '';
      els.newGroupSearchInput.removeAttribute('aria-invalid');
      els.newGroupSearchInput.disabled = false;
    }
    renderNewGroupStatus(null);
    renderNewGroupSelected();
    els.newGroupResults?.replaceChildren();
    updateNewGroupSubmitState();
  }

  function renderNewGroupStatus(key = null, { error = false } = {}) {
    groupStatusKey = key;
    groupStatusError = Boolean(error);
    const target = els.newGroupStatus;
    if (!target) return;
    if (!key) {
      target.textContent = '';
      target.hidden = true;
      target.classList.remove('is-error');
      target.classList.remove('info');
      target.setAttribute('role', 'status');
      return;
    }
    target.classList.toggle('is-error', Boolean(error));
    target.classList.toggle('info', !error);
    target.setAttribute('role', error ? 'alert' : 'status');
    target.hidden = false;
    target.textContent = tr(key);
  }

  function renderNewGroupSelected() {
    const count = groupSelectedMembers.size;
    if (els.newGroupSelectedCount) {
      els.newGroupSelectedCount.textContent = count
        ? tr('groupSelectedCount', { count })
        : tr('groupMembersHelp');
      els.newGroupSelectedCount.dataset.count = String(count);
    }
    const wrap = els.newGroupSelected;
    if (!wrap) return;
    wrap.replaceChildren();
    for (const [userId, person] of groupSelectedMembers.entries()) {
      const name = person.aliasName || person.displayName || person.phone || 'NexaChat';
      const chip = el('span', 'chat-group-chip');
      chip.dataset.userId = userId;
      chip.append(el('span', 'chat-group-chip-name', name));
      const remove = el('button', 'chat-group-chip-remove', '×');
      remove.type = 'button';
      const removeLabel = tr('groupRemoveMember', { name });
      remove.setAttribute('aria-label', removeLabel);
      remove.title = removeLabel;
      remove.disabled = groupSubmitting;
      remove.addEventListener('click', () => {
        if (groupSubmitting) return;
        groupSelectedMembers.delete(userId);
        if (groupStatusKey === 'groupMembersRequired') renderNewGroupStatus(null);
        renderNewGroupSelected();
        syncGroupOptionStates();
        updateNewGroupSubmitState();
        els.newGroupSearchInput?.focus?.();
      });
      chip.append(remove);
      wrap.append(chip);
    }
  }

  function syncGroupOptionStates() {
    const options = els.newGroupResults?.querySelectorAll?.('.chat-group-member-option') || [];
    for (const option of options) {
      const selected = groupSelectedMembers.has(option.dataset.userId);
      option.classList.toggle('is-selected', selected);
      option.setAttribute('aria-pressed', String(selected));
      const check = option.querySelector?.('.chat-group-member-check');
      if (check) check.textContent = selected ? '✓' : '';
    }
  }

  function updateNewGroupSubmitState() {
    const btn = els.newGroupCreate;
    if (!btn) return;
    const label = btn.querySelector?.('.chat-new-group-create-label') || btn;
    const text = tr(groupSubmitting ? 'groupCreateSending' : 'groupCreate');
    if (label.textContent !== text) label.textContent = text;
    btn.disabled = groupSubmitting;
    btn.setAttribute('aria-busy', String(groupSubmitting));
    if (els.newGroupCancel) els.newGroupCancel.disabled = groupSubmitting;
    if (els.newGroupClose) els.newGroupClose.disabled = groupSubmitting;
    if (els.newGroupTitleInput) els.newGroupTitleInput.disabled = groupSubmitting;
    if (els.newGroupSearchInput) els.newGroupSearchInput.disabled = groupSubmitting;
    for (const option of els.newGroupResults?.querySelectorAll?.('.chat-group-member-option') || []) {
      option.disabled = groupSubmitting;
    }
    for (const remove of els.newGroupSelected?.querySelectorAll?.('.chat-group-chip-remove') || []) {
      remove.disabled = groupSubmitting;
    }
  }

  function syncNewGroupLanguage() {
    if (els.newGroupClose) {
      const closeLabel = tr('closeDialog');
      els.newGroupClose.setAttribute('aria-label', closeLabel);
      els.newGroupClose.title = closeLabel;
    }
    if (els.newGroupSearchInput) {
      els.newGroupSearchInput.placeholder = tr('newSearchPlaceholder');
      els.newGroupSearchInput.setAttribute('aria-label', tr('newSearchLabel'));
    }
    updateNewGroupSubmitState();
    renderNewGroupSelected();
    if (groupStatusKey) renderNewGroupStatus(groupStatusKey, { error: groupStatusError });
  }

  function toggleGroupMember(person) {
    if (groupSubmitting || !person) return;
    const uid = person.contactUserId || person.userId || person.id;
    if (!uid || uid === account?.id) return;
    if (groupSelectedMembers.has(uid)) groupSelectedMembers.delete(uid);
    else groupSelectedMembers.set(uid, person);
    if (groupStatusKey === 'groupMembersRequired') renderNewGroupStatus(null);
    renderNewGroupSelected();
    syncGroupOptionStates();
    updateNewGroupSubmitState();
  }

  async function renderGroupResults(query = '') {
    if (!els.newGroupResults || !enabled || !account) return;
    const epoch = sessionEpoch;
    const seq = ++groupSearchSeq;
    const q = String(query || '').trim();
    if (groupStatusKey !== 'groupMembersRequired' || q) {
      renderNewGroupStatus(q ? 'searchingUsers' : 'loadingContacts');
    }
    try {
      let people;
      if (q) {
        const res = await client.searchChatUsers(q);
        people = Array.isArray(res) ? res : (res?.items || []);
      } else {
        if (!groupContacts) {
          const res = await client.listChatContacts();
          if (epoch !== sessionEpoch || seq !== groupSearchSeq) return;
          groupContacts = Array.isArray(res) ? res : (res?.items || []);
        }
        people = groupContacts;
      }
      if (!newGroupOpen || epoch !== sessionEpoch || seq !== groupSearchSeq) return;
      if (groupStatusKey !== 'groupMembersRequired') renderNewGroupStatus(null);
      els.newGroupResults.replaceChildren();
      const filtered = (Array.isArray(people) ? people : []).filter((person) => {
        const uid = person && (person.contactUserId || person.userId || person.id);
        return Boolean(uid) && uid !== account?.id;
      });
      if (!filtered.length) {
        renderNewGroupStatus(q ? 'noSearchUsers' : 'noSuggestedContacts');
        return;
      }
      for (const person of filtered) {
        const uid = person.contactUserId || person.userId || person.id;
        const name = person.aliasName || person.displayName || person.phone || 'NexaChat';
        const selected = groupSelectedMembers.has(uid);
        const row = el('button', `chat-user-result chat-group-member-option ${selected ? 'is-selected' : ''}`.trim());
        row.type = 'button';
        row.dataset.userId = uid;
        row.setAttribute('aria-pressed', String(selected));
        row.disabled = groupSubmitting;
        row.append(avatarNodeFor({ displayName: name, avatarUrl: person.avatarUrl }, 'avatar-sm'));
        const info = el('span', 'chat-user-result-meta');
        info.append(el('span', 'chat-user-result-name', name));
        if (person.phone) info.append(el('span', 'chat-user-result-sub', person.phone));
        row.append(info);
        const check = el('span', 'chat-group-member-check', selected ? '✓' : '');
        check.setAttribute('aria-hidden', 'true');
        row.append(check);
        row.addEventListener('click', () => toggleGroupMember(person));
        els.newGroupResults.append(row);
      }
    } catch (error) {
      if (newGroupOpen && epoch === sessionEpoch && seq === groupSearchSeq && !handleChatError(error)) {
        els.newGroupResults?.replaceChildren();
        renderNewGroupStatus(q ? 'searchUsersError' : 'contactsError', { error: true });
      }
    }
  }

  function openNewGroupDialog() {
    if (!enabled || !account || !els.newGroupDialog || newGroupOpen) return;
    if (newDmOpen) toggleNewDmPanel(false);
    newGroupOpen = true;
    resetNewGroupState();
    syncNewGroupLanguage();
    if (typeof els.newGroupDialog.showModal === 'function') {
      if (!els.newGroupDialog.open) els.newGroupDialog.showModal();
    } else {
      els.newGroupDialog.setAttribute('open', '');
    }
    els.newGroupTitleInput?.focus?.();
    void renderGroupResults('');
  }

  function finishNewGroupDialogClose({ restoreFocus = false } = {}) {
    newGroupOpen = false;
    groupSubmitting = false;
    groupSearchSeq += 1;
    if (groupSearchTimer !== null) {
      clearTimer(groupSearchTimer);
      groupSearchTimer = null;
    }
    if (restoreFocus) els.newGroupBtn?.focus?.();
  }

  function closeNewGroupDialog({ restoreFocus = false } = {}) {
    const wasOpen = newGroupOpen;
    if (!els.newGroupDialog) {
      finishNewGroupDialogClose({ restoreFocus: restoreFocus && wasOpen });
      return;
    }
    const isOpen = Boolean(els.newGroupDialog.open) || els.newGroupDialog.hasAttribute?.('open');
    if (isOpen) {
      if (typeof els.newGroupDialog.close === 'function') els.newGroupDialog.close();
      else els.newGroupDialog.removeAttribute('open');
    }
    finishNewGroupDialogClose({ restoreFocus: restoreFocus && wasOpen });
  }

  async function submitNewGroup(event) {
    event?.preventDefault?.();
    if (!enabled || !account || groupSubmitting || !newGroupOpen) return;
    const titleInput = els.newGroupTitleInput;
    const title = titleInput?.value?.trim() || '';
    const memberIds = [...groupSelectedMembers.keys()];
    titleInput?.removeAttribute('aria-invalid');
    els.newGroupSearchInput?.removeAttribute('aria-invalid');
    let validationKey = null;
    if (!title) {
      validationKey = 'groupTitleRequired';
      titleInput?.setAttribute('aria-invalid', 'true');
      titleInput?.focus?.();
    } else if (title.length > 80) {
      validationKey = 'groupTitleTooLong';
      titleInput?.setAttribute('aria-invalid', 'true');
      titleInput?.focus?.();
    } else if (memberIds.length < 2) {
      validationKey = 'groupMembersRequired';
      els.newGroupSearchInput?.setAttribute('aria-invalid', 'true');
      els.newGroupSearchInput?.focus?.();
    }
    if (validationKey) {
      renderNewGroupStatus(validationKey, { error: true });
      return;
    }
    if (typeof client?.createGroupConversation !== 'function') {
      renderNewGroupStatus('groupCreateFailed', { error: true });
      return;
    }
    const epoch = sessionEpoch;
    groupSubmitting = true;
    renderNewGroupStatus('groupCreateSending');
    updateNewGroupSubmitState();
    try {
      const created = await client.createGroupConversation({ title, memberIds });
      if (epoch !== sessionEpoch) return;
      if (!created?.id) throw new Error('Group response missing id');
      const selectedPeople = memberIds.map((id) => groupSelectedMembers.get(id)).filter(Boolean);
      const fallbackMembers = [
        { userId: account.id, displayName: account.displayName || tr('youFallback'), role: 'ADMIN' },
        ...selectedPeople.map((person) => ({
          userId: person.contactUserId || person.userId || person.id,
          displayName: person.aliasName || person.displayName || person.phone || 'NexaChat',
          role: 'MEMBER',
        })),
      ];
      const rawMembers = Array.isArray(created.members) && created.members.length
        ? created.members
        : fallbackMembers;
      const members = rawMembers.map((member) => {
        const userId = member.userId || member.id || '';
        return {
          ...member,
          userId,
          displayName: member.displayName || member.aliasName || member.phone || 'NexaChat',
          role: member.role || (userId === account.id ? 'ADMIN' : 'MEMBER'),
        };
      });
      const merged = {
        ...created,
        type: created.type || 'GROUP',
        title: created.title || title,
        archived: false,
        unreadCount: 0,
        members,
      };
      const existing = conversations.find((conv) => conv.id === merged.id);
      const next = existing ? { ...existing, ...merged } : merged;
      pendingOpenedConvs.set(merged.id, next);
      conversations = sortConversations([...conversations.filter((conv) => conv.id !== merged.id), next]);
      inboxLoaded = true;
      filterMode = 'all';
      searchTerm = '';
      if (els.searchInput) els.searchInput.value = '';
      renderInbox();
      closeNewGroupDialog();
      if (activeView !== 'chat') setActiveView('chat');
      await openConversation(merged.id);
      void refreshInbox();
    } catch (error) {
      if (epoch !== sessionEpoch) return;
      if (handleChatError(error)) return;
      const code = error instanceof SocialApiError ? error.payload?.error?.code : null;
      renderNewGroupStatus(code === 'VALIDATION_FAILED' || error instanceof TypeError
        ? 'groupCreateInvalid'
        : 'groupCreateFailed', { error: true });
    } finally {
      if (epoch === sessionEpoch) {
        groupSubmitting = false;
        updateNewGroupSubmitState();
      }
    }
  }

  async function openDirectWithUser(userId) {
    if (!enabled || !account || !userId) return;
    setActiveView('chat');
    const epoch = sessionEpoch;
    const selection = ++threadSelection;
    try {
      const conv = await client.openDirectConversation(userId);
      if (epoch !== sessionEpoch || selection !== threadSelection || !conv?.id) return;
      const existing = conversations.find((c) => c.id === conv.id);
      const merged = existing ? { ...existing, ...conv } : conv;
      const others = conversations.filter((c) => c.id !== conv.id);
      pendingOpenedConvs.set(conv.id, merged);
      conversations = sortConversations([merged, ...others]);
      inboxLoaded = true;
      renderInbox();
      await openConversation(conv.id);
    } catch (error) {
      if (epoch === sessionEpoch && selection === threadSelection && !handleChatError(error)) {
        showStatus(els.inboxStatus, tr('openDmFailed'));
      }
    }
  }

  // A cold reload or shared link to an archived conversation arrives before
  // the default inbox has ever fetched archived rows. Resolve on demand so the
  // header, archive control, pin banner and composer see the real conversation.
  async function resolveConversationForOpen(convId) {
    if (!convId || !enabled || !account) return;
    if (conversations.some((conv) => conv.id === convId)) return;
    if (typeof client?.listConversations !== 'function') return;
    await loadArchivedConversations({ force: true });
  }

  function setActiveView(view, { initialConversationId = null } = {}) {
    const previousView = activeView;
    activeView = view === 'chat' ? 'chat' : 'feed';
    if (activeView !== 'chat') {
      ask.close();
      wallpaper.close();
      toggleAttachMenu(false);
      toggleNewDmPanel(false);
      closeLocationDialog();
      openOptionsMessageId = null;
      openReactionMessageId = null;
      threadSelection += 1;
      clearActivePresence();
      closeNewGroupDialog();
      setThreadActionStatus(null);
    }
    if (els.workspaceSection) {
      els.workspaceSection.hidden = !(enabled && Boolean(account) && activeView === 'chat');
    }
    onViewChange(activeView);
    if (!enabled || !account) return;

    if (activeView === 'chat') {
      ensureStompConnected();
      if (filterMode === 'archived' && !archivedConversationsLoaded && !archivedConversationsLoading) {
        void loadArchivedConversations();
      }
      if (!initialConversationId && previousView === 'chat' && mobileView === 'thread') {
        // Re-clicking Messages only collapses the thread on a narrow (phone)
        // viewport; on desktop the open thread, read acks and optimistic
        // sends must keep working.
        if (isNarrowViewport()) {
          threadSelection += 1;
          clearActivePresence();
          setActiveMobileView('inbox');
          if (typeof win?.location?.hash === 'string' && win.location.hash.startsWith('#chat/')) {
            win?.history?.replaceState?.(win.history.state, '', '#chat');
          }
        }
      }
      const openTarget = initialConversationId && (previousView !== 'chat'
        || activeConversationId !== initialConversationId || mobileView !== 'thread');
      if (openTarget) {
        const epoch = sessionEpoch;
        const selection = ++threadSelection;
        void (async () => {
          if (!inboxLoaded) await refreshInbox();
          if (epoch !== sessionEpoch || selection !== threadSelection || !enabled || !account) return;
          await resolveConversationForOpen(initialConversationId);
          if (epoch !== sessionEpoch || selection !== threadSelection || !enabled || !account) return;
          await openConversation(initialConversationId);
        })();
      } else if (!inboxLoaded) {
        void refreshInbox();
      } else {
        if (previousView !== 'chat' && activeConversationId && mobileView === 'thread') {
          renderThreadHeader();
          if (!els.messagesList || els.messagesList.children.length === 0 || staleRenderedThreads.has(activeConversationId)) {
            renderMessages();
          }
          void loadConversationPins(activeConversationId);
          reportActivePresence(activeConversationId);
          const msgs = messagesByConv.get(activeConversationId) || [];
          const maxSeq = msgs.reduce((max, m) => (Number.isFinite(m.seq) && m.seq > max ? m.seq : max), 0);
          if (maxSeq > 0) void acknowledgeRead(activeConversationId, maxSeq);
          const convIdx = conversations.findIndex((c) => c.id === activeConversationId);
          if (convIdx !== -1 && Number(conversations[convIdx].unreadCount || 0) > 0) {
            const copy = [...conversations];
            copy[convIdx] = { ...copy[convIdx], unreadCount: 0 };
            conversations = copy;
            notifyUnreadCount();
            renderInbox();
          }
        }
        if (!initialConversationId) {
          void runDeltaSync();
        }
      }
      if (!stompClient || !stompClient.isConnected()) {
        scheduleSyncPoll();
      }
    } else {
      stopSyncPoll();
    }
  }

  function setSignedIn(user) {
    if (!user) {
      clear();
      return;
    }
    if (account && account.id !== user.id) clear();
    if (!account) sessionEpoch += 1;
    account = user;
    // clear() detaches the pagehide listener; make sure a fresh sign-in
    // re-attaches it exactly once.
    attachPageHideListener();
    if (els.workspaceSection) els.workspaceSection.hidden = !(enabled && activeView === 'chat');
    inboxLoaded = false;
    inboxLoadFailed = false;
    newDmContacts = null;
    if (enabled) {
      void refreshInbox();
      ensureStompConnected();
    }
  }

  function setEnabled(nextEnabled) {
    enabled = Boolean(nextEnabled);
    ask.sync(lang);
    wallpaper.sync(lang);
    if (!enabled) {
      closeLocationDialog();
      closeImageLightbox();
      closeNewGroupDialog();
      setThreadActionStatus(null);
      callController.clear();
      wallpaper.clear();
      threadSelection += 1;
      disconnectStomp();
      if (els.workspaceSection) els.workspaceSection.hidden = true;
      return;
    }
    if (els.workspaceSection) {
      els.workspaceSection.hidden = !(account && activeView === 'chat');
    }
    if (account && !inboxLoaded) {
      void refreshInbox();
    }
    if (account) {
      ensureStompConnected();
    }
  }

  function clear() {
    ask.close();
    wallpaper.clear();
    toggleAttachMenu(false);
    closeLocationDialog();
    closeImageLightbox();
    closeNewGroupDialog();
    setThreadActionStatus(null);
    callController.clear();
    lastHeaderAvatarKey = '';
    locationRenderSeq += 1;
    clearActivePresence();
    liveLocationByConv.clear();
    const draftAccountId = account?.id || null;
    if (win?.removeEventListener && pageHideHandler) {
      win.removeEventListener('pagehide', pageHideHandler);
    }
    sessionEpoch += 1;
    account = null;
    conversations = [];
    activeConversationId = null;
    threadSelection += 1;
    setActiveMobileView('inbox');
    inboxLoaded = false;
    loadingInbox = false;
    inboxRefreshPromise = null;
    inboxLoadFailed = false;
    archivedConversationsLoaded = false;
    archivedConversationsLoading = false;
    archivedConversationsFailed = false;
    archivedFetchPromise = null;
    pendingOpenedConvs.clear();
    threadLoads.clear();
    failedHistory.clear();
    renderedThreads.clear();
    staleRenderedThreads.clear();
    searchTerm = '';
    filterMode = 'all';
    if (els.searchInput) els.searchInput.value = '';
    syncFilterTabs();
    clearStoredDrafts(draftAccountId);
    drafts.clear();
    submitting.clear();
    newDmContacts = null;
    groupContacts = null;
    groupSelectedMembers = new Map();
    groupStatusKey = null;
    groupStatusError = false;
    groupSubmitting = false;
    lastSyncIso = null;
    deltaSyncPromise = null;
    lastAuthRefreshAttemptAt = 0;
    messagesByConv.clear();
    hasOlderByConv.clear();
    nextBeforeSeqByConv.clear();
    readReceiptByConv.clear();
    deliveredReceiptByConv.clear();
    pinsByConv.clear();
    pinIndexByConv.clear();
    pinLoadSeqByConv.clear();
    pinningMessageIds.clear();
    archivingConversations.clear();
    for (const key of [...typingByConv.keys()]) clearTypingState(key);
    if (newDmTimer !== null) {
      clearTimer(newDmTimer);
      newDmTimer = null;
    }
    disconnectStomp();
    revokeAttachmentUrls();
    setDraft(null);
    openOptionsMessageId = null;
    openReactionMessageId = null;
    toggleNewDmPanel(false);
    resetNewGroupState();
    renderPinnedBanner();
    applyArchiveButtonState(null);
    if (els.newSearchInput) els.newSearchInput.value = '';
    if (els.threadTitle) els.threadTitle.textContent = '';
    if (els.threadStatus) {
      els.threadStatus.textContent = '';
      delete els.threadStatus.dataset.online;
    }
    els.threadAvatar?.replaceChildren();
    if (els.inboxList) els.inboxList.replaceChildren();
    if (els.messagesList) els.messagesList.replaceChildren();
    if (els.threadActive) els.threadActive.hidden = true;
    if (els.threadEmpty) els.threadEmpty.hidden = false;
    if (els.workspaceSection) els.workspaceSection.hidden = true;
    clearStatus(els.inboxStatus);
    if (els.inboxRetry) els.inboxRetry.hidden = true;
    notifyUnreadCount();
  }

  function setLanguage(nextLang) {
    lang = nextLang === 'en' ? 'en' : 'vi';
    ask.sync(lang);
    wallpaper.sync(lang);
    callController.syncLanguage();
    updateSyncBadge();
    els.filterTabs?.setAttribute('aria-label', tr('filterLabel'));
    if (els.filterAll) els.filterAll.textContent = tr('filterAll');
    if (els.filterUnread) els.filterUnread.textContent = tr('filterUnread');
    if (els.filterArchived) els.filterArchived.textContent = tr('filterArchived');
    if (els.filterGroups) els.filterGroups.textContent = tr('filterGroups');
    if (els.newGroupBtn) els.newGroupBtn.textContent = tr('newGroup');
    syncNewGroupLanguage();
    if (threadActionStatusKey) setThreadActionStatus(threadActionStatusKey);
    if (els.searchInput) {
      els.searchInput.placeholder = tr('searchPlaceholder');
      els.searchInput.setAttribute('aria-label', tr('searchLabel'));
    }
    if (els.newSearchInput) {
      els.newSearchInput.placeholder = tr('newSearchPlaceholder');
      els.newSearchInput.setAttribute('aria-label', tr('newSearchLabel'));
    }
    if (els.messageInput) {
      els.messageInput.placeholder = tr('composerPlaceholder');
      els.messageInput.setAttribute('aria-label', tr('composerLabel'));
    }
    if (els.newBtn) {
      els.newBtn.textContent = tr(newDmOpen ? 'cancel' : 'newChat');
      els.newBtn.setAttribute('aria-expanded', String(newDmOpen));
    }
    if (newDmOpen && newDmStatusKey) renderNewDmStatus(newDmStatusKey);
    renderContextBar();
    renderAttachmentPreview();
    setComposerStatus(composerStatusKey);
    if (els.workspaceSection && !els.workspaceSection.hidden) {
      renderInbox();
      if (activeConversationId) {
        renderThreadHeader();
        renderMessages({ preserveScroll: true });
      }
    }
  }

  function setForeground(isForeground) {
    pageForeground = Boolean(isForeground);
    if (!enabled || !account) return;
    if (!pageForeground) {
      stopSyncPoll();
      clearActivePresence();
      return;
    }
    if (activeView === 'chat') {
      ensureStompConnected();
      if (mobileView === 'thread' && activeConversationId && doc.hidden !== true) {
        void loadConversationPins(activeConversationId);
        reportActivePresence(activeConversationId);
        const idx = conversations.findIndex((c) => c.id === activeConversationId);
        if (idx !== -1 && Number(conversations[idx].unreadCount || 0) > 0) {
          const msgs = messagesByConv.get(activeConversationId) || [];
          const latestSeq = msgs.reduce((max, m) => (Number.isFinite(m.seq) && m.seq > max ? m.seq : max), 0);
          const copy = [...conversations];
          copy[idx] = { ...copy[idx], unreadCount: 0 };
          conversations = copy;
          notifyUnreadCount();
          renderInbox();
          if (latestSeq > 0) void acknowledgeRead(activeConversationId, latestSeq);
        }
      }
      void runDeltaSync();
    } else {
      void refreshInbox();
    }
  }

  // Wire DOM event listeners.
  els.filterAll?.addEventListener('click', () => {
    setFilterMode('all');
  });
  els.filterUnread?.addEventListener('click', () => {
    setFilterMode('unread');
  });
  els.filterArchived?.addEventListener('click', () => {
    setFilterMode('archived');
  });
  els.filterGroups?.addEventListener('click', () => {
    setFilterMode('groups');
  });
  els.searchInput?.addEventListener('input', () => {
    searchTerm = els.searchInput.value || '';
    renderInbox();
  });
  els.newBtn?.addEventListener('click', () => toggleNewDmPanel());
  els.newGroupBtn?.addEventListener('click', () => openNewGroupDialog());
  els.newGroupClose?.addEventListener('click', () => {
    if (!groupSubmitting) closeNewGroupDialog({ restoreFocus: true });
  });
  els.newGroupCancel?.addEventListener('click', () => {
    if (!groupSubmitting) closeNewGroupDialog({ restoreFocus: true });
  });
  els.newGroupDialog?.addEventListener('click', (event) => {
    if (groupSubmitting) return;
    if (event.target === els.newGroupDialog) closeNewGroupDialog({ restoreFocus: true });
  });
  els.newGroupDialog?.addEventListener('cancel', (event) => {
    event.preventDefault?.();
    if (groupSubmitting) return;
    closeNewGroupDialog({ restoreFocus: true });
  });
  els.newGroupDialog?.addEventListener('close', () => finishNewGroupDialogClose());
  els.newGroupForm?.addEventListener('submit', (event) => void submitNewGroup(event));
  els.newGroupTitleInput?.addEventListener('input', () => {
    els.newGroupTitleInput.removeAttribute('aria-invalid');
    if (groupStatusKey === 'groupTitleRequired' || groupStatusKey === 'groupTitleTooLong') {
      renderNewGroupStatus(null);
    }
  });
  els.newGroupSearchInput?.addEventListener('input', () => {
    const q = els.newGroupSearchInput.value || '';
    els.newGroupSearchInput.removeAttribute('aria-invalid');
    groupSearchSeq += 1;
    renderNewGroupStatus(q.trim() ? 'searchingUsers' : 'loadingContacts');
    if (groupSearchTimer !== null) clearTimer(groupSearchTimer);
    groupSearchTimer = setTimer(() => {
      groupSearchTimer = null;
      void renderGroupResults(q);
    }, 220);
  });
  els.newGroupSearchInput?.addEventListener('keydown', (event) => {
    if (event.key === 'Enter') event.preventDefault?.();
  });
  els.newSearchInput?.addEventListener('input', () => {
    const q = els.newSearchInput.value || '';
    newDmSeq += 1;
    renderNewDmStatus(q.trim() ? 'searchingUsers' : 'loadingContacts');
    if (newDmTimer !== null) clearTimer(newDmTimer);
    newDmTimer = setTimer(() => {
      newDmTimer = null;
      void renderNewDmResults(q);
    }, 220);
  });
  els.inboxRetry?.addEventListener('click', () => {
    els.searchInput?.focus?.();
    if (filterMode === 'archived' && archivedConversationsFailed && !inboxLoadFailed) {
      void loadArchivedConversations({ force: true });
    } else {
      void refreshInbox();
    }
  });
  els.backBtn?.addEventListener('click', () => {
    threadSelection += 1;
    setActiveMobileView('inbox');
    clearActivePresence();
    if (win?.location?.hash !== '#chat') {
      win?.history?.replaceState?.(win.history.state, '', '#chat');
    }
    focusInbox(activeConversationId);
  });
  els.loadOlderBtn?.addEventListener('click', () => {
    if (!activeConversationId || threadLoads.has(activeConversationId)) return;
    const cursor = nextBeforeSeqByConv.get(activeConversationId);
    const list = messagesByConv.get(activeConversationId) || [];
    const firstSeq = Number.isFinite(cursor) ? cursor : list.find((m) => Number.isFinite(m.seq))?.seq;
    if (firstSeq) {
      void loadThreadMessages(activeConversationId, { beforeSeq: firstSeq });
    }
  });
  els.contextCancel?.addEventListener('click', clearContextBar);
  els.fileInput?.addEventListener('change', () => {
    const file = els.fileInput.files?.[0] || null;
    setComposerStatus();
    if (!file) {
      clearPendingAttachment();
      return;
    }
    if (Number(file.size || 0) > maxAttachmentBytes) {
      clearPendingAttachment();
      setComposerStatus('fileTooLarge');
      return;
    }
    pendingFile = file;
    pendingFileRejection = null;
    renderAttachmentPreview();
  });
  els.attachmentRemove?.addEventListener('click', () => {
    const wasFocused = doc.activeElement === els.attachmentRemove;
    clearPendingAttachment();
    if (wasFocused) els.messageInput?.focus?.();
  });
  // The keyboard and a growing draft shrink the message pane. Follow only a pinned thread.
  if (els.messagesScroll && win?.ResizeObserver) {
    const pane = els.messagesScroll;
    let previousHeight = 0;
    new win.ResizeObserver(() => {
      const height = pane.clientHeight;
      if (height > 0 && height < previousHeight
          && pane.scrollHeight - pane.scrollTop - previousHeight <= 2) {
        pane.scrollTop = pane.scrollHeight;
      }
      previousHeight = height;
    }).observe(pane);
  }

  els.messageInput?.addEventListener('input', handleComposerInput);
  els.messageInput?.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
      e.preventDefault?.();
      void handleSubmitComposer(e);
    }
  });
  els.composerForm?.addEventListener('submit', (e) => void handleSubmitComposer(e));

  els.attachMenuBtn?.addEventListener('click', () => toggleAttachMenu());
  els.attachMenuFile?.addEventListener('click', () => { toggleAttachMenu(false); els.fileInput?.click(); });
  els.attachMenuLocation?.addEventListener('click', () => { toggleAttachMenu(false); startLocationShare(); });
  els.attachMenu?.addEventListener('keydown', (e) => {
    if (e.key === 'Escape') {
      e.preventDefault?.();
      toggleAttachMenu(false, { restoreFocus: true });
      return;
    }
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault?.();
      const target = doc.activeElement === els.attachMenuFile ? els.attachMenuLocation : els.attachMenuFile;
      target?.focus?.();
    }
  });
  doc?.addEventListener?.('click', (e) => {
    if (els.attachMenu && !els.attachMenu.hidden && !e.target?.closest?.('#chat-attach-menu, #chat-attach-menu-btn')) {
      toggleAttachMenu(false);
    }
    if ((openOptionsMessageId || openReactionMessageId) && !e.target?.closest?.('.chat-msg-options')) {
      openOptionsMessageId = null;
      openReactionMessageId = null;
      for (const openOpt of els.messagesList?.querySelectorAll?.('.chat-msg-options') || []) {
        if (openOpt.open) closeMessageOptions(openOpt);
      }
    }
  });
  doc?.addEventListener?.('keydown', (e) => {
    if (e.key === 'Escape' && els.attachMenu && !els.attachMenu.hidden) {
      toggleAttachMenu(false, { restoreFocus: true });
    }
  });
  els.locationDialog?.addEventListener('close', () => {
    if (els.locationDialog.open) return;
    resetLocationFields();
    if (isThreadVisible() && els.attachMenuBtn && !els.attachMenuBtn.disabled) {
      els.attachMenuBtn.focus?.();
    }
  });
  els.locationSendBtn?.addEventListener('click', () => {
    const pending = els.locationDialog?.__pendingLocation;
    if (!pending || !els.locationDialog.open || !isCurrentLocationRequest(pending)) return;
    const label = els.locationLabelInput?.value || null;
    closeLocationDialog();
    void sendLocation(pending, label);
  });
  els.locationCancelBtn?.addEventListener('click', () => {
    closeLocationDialog();
  });
  els.callAudioBtn?.addEventListener('click', () => {
    if (activeConversationId) void callController.startCall(activeConversationId, 'AUDIO');
  });
  els.callVideoBtn?.addEventListener('click', () => {
    if (activeConversationId) void callController.startCall(activeConversationId, 'VIDEO');
  });
  els.archiveBtn?.addEventListener('click', () => {
    if (activeConversationId) void toggleArchiveConversation(activeConversationId);
  });
  els.pinnedBanner?.addEventListener('click', () => void activatePinnedBanner());
  els.imageLightboxClose?.addEventListener('click', () => closeImageLightbox());
  els.imageLightboxDownload?.addEventListener('click', () => {
    if (lightboxState?.path) {
      void downloadAuthenticatedFile(lightboxState.path, lightboxState.filename || 'image');
    }
  });
  els.imageLightbox?.addEventListener('click', (e) => {
    if (e.target === els.imageLightbox) closeImageLightbox();
  });
  els.imageLightbox?.addEventListener('close', () => {
    lightboxState = null;
    if (els.imageLightboxImg) els.imageLightboxImg.removeAttribute('src');
  });

  updateSyncBadge();

  function getActiveAvatarPaths() {
    const paths = new Set();
    for (const conv of conversations) {
      if (conv?.avatarUrl) paths.add(conv.avatarUrl);
      const peer = peerMemberFor(conv);
      if (peer?.avatarUrl) paths.add(peer.avatarUrl);
      for (const m of (conv?.members || [])) {
        if (m?.avatarUrl) paths.add(m.avatarUrl);
      }
    }
    for (const list of messagesByConv.values()) {
      for (const msg of list) {
        if (msg?.senderAvatarUrl) paths.add(msg.senderAvatarUrl);
      }
    }
    if (Array.isArray(newDmContacts)) {
      for (const c of newDmContacts) {
        if (c?.avatarUrl) paths.add(c.avatarUrl);
      }
    }
    return [...paths];
  }

  const pageHideHandler = () => {
    ask.close();
    wallpaper.close();
    closeImageLightbox();
    callController.handlePageHide();
    clearActivePresence({ keepalive: true });
  };
  // Idempotent: re-attaching after a clear() must not stack duplicate listeners.
  function attachPageHideListener() {
    if (!win?.addEventListener || !pageHideHandler) return;
    win.removeEventListener?.('pagehide', pageHideHandler);
    win.addEventListener('pagehide', pageHideHandler);
  }
  attachPageHideListener();

  async function requestNotificationPermission() {
    const NotificationImpl = win?.Notification;
    if (!NotificationImpl || typeof NotificationImpl.requestPermission !== 'function') {
      return 'denied';
    }
    try {
      return await NotificationImpl.requestPermission();
    } catch {
      return 'denied';
    }
  }

  return {
    setSignedIn,
    setEnabled,
    setLanguage,
    setForeground,
    setActiveView,
    getActiveView: () => activeView,
    getUnreadCount: () => computeTotalUnread(),
    getActiveAvatarPaths,
    openConversation,
    openDirectWithUser,
    refreshInbox,
    runDeltaSync,
    requestNotificationPermission,
    clear,
  };
}
