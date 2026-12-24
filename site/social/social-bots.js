import { SocialApiError, SocialSessionError } from './social-client.js';
import { svgNamespace } from './chat/people/group-info-copy.js';

export const MAX_BOTS_PER_OWNER = 20;
export const MAX_COMMANDS = 100;
export const MAX_DISPLAY_NAME_LENGTH = 60;
export const MAX_DESCRIPTION_LENGTH = 512;
export const MAX_COMMAND_DESCRIPTION_LENGTH = 256;
export const MAX_USAGE_SUFFIX_LENGTH = 128;

const USERNAME_PATTERN = /^[a-z][a-z0-9_]{4,31}$/;
const COMMAND_PATTERN = /^[a-z0-9_]{1,32}$/;
const WEBHOOK_SECRET_PATTERN = /^[A-Za-z0-9_-]{1,256}$/;
const SVG_NS = svgNamespace();

const COPY = {
  vi: {
    dialogTitle: 'Bot của tôi',
    dialogSubtitle: 'Tạo bot, quản lý token, danh sách lệnh và webhook.',
    quota: '{count} / {limit} bot',
    close: 'Đóng',
    back: 'Quay lại',
    backToList: 'Bot của tôi',
    createBtn: 'Tạo bot',
    createFirstBtn: 'Tạo bot đầu tiên',
    createTitle: 'Tạo bot mới',
    createSubtitle: 'Bot dùng token riêng để nhận và trả lời lệnh trong cuộc trò chuyện.',
    createSubmit: 'Tạo bot',
    creating: 'Đang tạo…',
    loadingList: 'Đang tải danh sách bot…',
    loadingDetail: 'Đang tải thông tin bot…',
    loadingDelivery: 'Đang tải trạng thái nhận lệnh…',
    loadError: 'Không tải được danh sách bot. Kiểm tra kết nối rồi thử lại.',
    detailError: 'Không tải được thông tin bot. Quay lại danh sách rồi thử lại.',
    retry: 'Thử lại',
    refresh: 'Làm mới',
    loadMore: 'Xem thêm',
    emptyHeading: 'Chưa có bot nào',
    emptyBody: 'Tạo bot để nhận lệnh tự động từ các cuộc trò chuyện đã bật bot.',
    statusEnabled: 'Đang bật',
    statusDisabled: 'Đã tắt',
    tokenActive: 'Token hoạt động',
    tokenRevoked: 'Chưa có token',
    modePolling: 'Polling',
    modeWebhook: 'Webhook',
    commandCount: '{count} lệnh',
    commandCountZero: 'Chưa có lệnh',
    manageAria: 'Quản lý bot {name}',
    fieldUsername: 'Tên người dùng',
    usernamePlaceholder: 'tro_ly_nhom_bot',
    usernameHelper: '5–32 ký tự: chữ thường (a–z), số, dấu gạch dưới. Bắt đầu bằng chữ cái và kết thúc bằng "bot". Không thể đổi sau khi tạo.',
    usernamePreview: 'Mã định danh: @{value}',
    fieldName: 'Tên bot',
    namePlaceholder: 'Trợ lý nhóm',
    fieldDescription: 'Mô tả',
    descriptionPlaceholder: 'Mô tả ngắn về chức năng của bot (tùy chọn)…',
    fieldEnabled: 'Bật bot',
    enabledHelper: 'Khi tắt, bot sẽ tạm ngừng nhận và gửi tin nhắn qua Bot API.',
    tabProfile: 'Hồ sơ',
    tabCommands: 'Các lệnh',
    tabDelivery: 'Nhận lệnh',
    tabsLabel: 'Mục quản lý bot',
    saveProfile: 'Lưu hồ sơ',
    saving: 'Đang lưu…',
    profileSaved: 'Đã lưu hồ sơ bot.',
    botCreated: 'Đã tạo bot thành công.',
    tokenReceiptTitle: 'Token truy cập mới (chỉ hiện 1 lần)',
    tokenReceiptWarning: 'Sao chép ngay và cất giữ cẩn thận. Sau khi đóng thông báo này, NexaChat không hiển thị lại token cũ — bạn chỉ có thể đổi token mới.',
    tokenShow: 'Hiện',
    tokenHide: 'Ẩn',
    tokenCopy: 'Sao chép token',
    tokenCopied: 'Đã sao chép token!',
    tokenCopyFailed: 'Không tự sao chép được. Hãy nhấn Hiện và chọn để chép thủ công.',
    tokenDone: 'Tôi đã lưu token',
    tokenSection: 'Token truy cập',
    tokenGeneration: 'Thế hệ token: #{gen}',
    tokenRotate: 'Đổi token',
    tokenRevoke: 'Thu hồi token',
    tokenRotateConfirmTitle: 'Đổi token truy cập?',
    tokenRotateConfirmBody: 'Token hiện tại sẽ ngừng hoạt động ngay lập tức. Hãy sao chép token mới khi nó xuất hiện.',
    tokenRevokeConfirmTitle: 'Thu hồi token truy cập?',
    tokenRevokeConfirmBody: 'Bot sẽ ngừng gửi và nhận tin nhắn cho đến khi bạn đổi token mới. Các cập nhật đang chờ vẫn được giữ lại.',
    tokenRevokedSuccess: 'Đã thu hồi token truy cập.',
    tokenRotatedSuccess: 'Đã tạo token mới.',
    dangerTitle: 'Vùng nguy hiểm',
    dangerBody: 'Xóa bot sẽ xóa vĩnh viễn danh sách chờ và cấu hình webhook. Hành động này không thể hoàn tác.',
    deleteBot: 'Xóa bot',
    deleteConfirmTitle: 'Xóa bot @{username}?',
    deleteConfirmBody: 'Bot sẽ bị vô hiệu hóa ngay, token bị thu hồi và toàn bộ cập nhật đang chờ sẽ bị xóa.',
    confirmAction: 'Xác nhận',
    cancelAction: 'Hủy',
    commandsIntro: 'Định nghĩa tối đa 100 lệnh để người dùng chọn nhanh khi gõ dấu / trong cuộc trò chuyện.',
    commandsCountLabel: '{count} / {limit} lệnh',
    commandAdd: 'Thêm lệnh',
    commandRemove: 'Xóa',
    commandRestore: 'Khôi phục lệnh vừa xóa',
    commandRemovedNotice: 'Đã gỡ lệnh /{cmd} khỏi bản nháp.',
    commandFieldName: 'Tên lệnh',
    commandFieldNamePlaceholder: 'help',
    commandFieldDesc: 'Mô tả',
    commandFieldDescPlaceholder: 'Hiển thị hướng dẫn sử dụng',
    commandFieldSuffix: 'Tham số gợi ý (tùy chọn)',
    commandFieldSuffixPlaceholder: '[từ khóa]',
    commandHelper: 'Dùng chữ thường, số và dấu gạch dưới; không nhập dấu / hoặc @.',
    commandsEmpty: 'Chưa có lệnh nào. Thêm lệnh mới hoặc lưu danh sách trống.',
    saveCommands: 'Lưu danh sách lệnh',
    commandsSaved: 'Đã lưu danh sách lệnh.',
    emptyCommandsConfirmTitle: 'Xóa toàn bộ lệnh?',
    emptyCommandsConfirmBody: 'Danh sách lệnh đang trống. Lưu lại sẽ gỡ mọi lệnh hiện có của bot.',
    deliveryStatusTitle: 'Trạng thái nhận lệnh',
    deliveryMode: 'Chế độ',
    deliveryPending: 'Đang chờ',
    deliveryInFlight: 'Đang gửi',
    deliverySecret: 'Secret',
    deliverySecretConfigured: 'Đã cấu hình',
    deliverySecretNone: 'Chưa cấu hình',
    deliveryLastSuccess: 'Thành công gần nhất',
    deliveryLastError: 'Lỗi gần nhất',
    deliveryNextRetry: 'Thử lại tiếp theo',
    deliveryNotYet: 'Chưa có',
    deliveryWebhookUrlLabel: 'Webhook URL',
    deliveryWebhookUrlPlaceholder: 'HTTPS URL — /nexachat/webhook',
    deliveryWebhookUrlHelper: 'Phải là địa chỉ HTTPS công khai và không chứa mật khẩu trong URL.',
    deliverySecretActionLabel: 'Thao tác với webhook secret',
    deliverySecretKeep: 'Giữ secret hiện tại',
    deliverySecretReplace: 'Đặt secret mới',
    deliverySecretClear: 'Xóa secret',
    deliverySecretInputLabel: 'Webhook secret mới',
    deliverySecretInputPlaceholder: '1–256 ký tự: chữ, số, _ hoặc -',
    deliveryDropPending: 'Bỏ qua các cập nhật đang chờ',
    deliverySaveWebhook: 'Lưu webhook',
    deliveryRemoveWebhook: 'Gỡ webhook (về Polling)',
    deliverySaved: 'Đã lưu cấu hình nhận lệnh.',
    deliveryClearSecretConfirmTitle: 'Xóa webhook secret?',
    deliveryClearSecretConfirmBody: 'Máy chủ nhận webhook của bạn sẽ không còn nhận được header xác thực secret nữa.',
    deliveryDropPendingConfirmTitle: 'Bỏ qua cập nhật đang chờ?',
    deliveryDropPendingConfirmBody: 'Các cập nhật chưa giao sẽ bị xóa và không thể khôi phục.',
    deliveryRemoveWebhookConfirmTitle: 'Gỡ webhook và quay về Polling?',
    deliveryRemoveWebhookConfirmBody: 'Bot sẽ chuyển sang chế độ Polling và ngừng nhận yêu cầu đẩy qua HTTPS.',
    errValidation: 'Vui lòng kiểm tra lại các trường được đánh dấu.',
    errUsername: 'Tên người dùng phải dài 5–32 ký tự, chỉ gồm a–z, 0–9, _, bắt đầu bằng chữ cái và kết thúc bằng "bot".',
    errName: 'Tên bot phải từ 1 đến 60 ký tự.',
    errDescription: 'Mô tả tối đa 512 ký tự.',
    errUsernameTaken: 'Tên người dùng này đã được dùng. Hãy chọn tên khác.',
    errQuota: 'Bạn đã đạt giới hạn tối đa 20 bot cho mỗi tài khoản.',
    errCommandName: 'Dùng 1–32 ký tự: chữ thường, số, dấu gạch dưới (không có /).',
    errCommandDuplicate: 'Tên lệnh không được trùng nhau.',
    errCommandDesc: 'Mô tả lệnh phải từ 1 đến 256 ký tự.',
    errCommandSuffix: 'Tham số gợi ý tối đa 128 ký tự.',
    errCommandLimit: 'Tối đa 100 lệnh cho mỗi bot.',
    errWebhookUrl: 'Webhook URL phải là địa chỉ HTTPS công khai hợp lệ.',
    errWebhookSecret: 'Secret chỉ gồm 1–256 ký tự: chữ cái, số, "_" hoặc "-".',
    errWebhookConflict: 'Cấu hình nhận lệnh đã thay đổi. Hãy làm mới trạng thái rồi thử lại.',
    errWebhookUnavailable: 'Dịch vụ cấu hình webhook tạm thời không khả dụng. Vui lòng thử lại sau.',
    errBotUnavailable: 'Bot này hiện không khả dụng hoặc đã bị tạm khóa bởi quản trị viên.',
    errSaveFailed: 'Không lưu được thay đổi. Kiểm tra kết nối rồi thử lại.',
    errCreateUncertain: 'Yêu cầu có thể đã hoàn tất nhưng chưa nhận được phản hồi token. Hãy làm mới danh sách để kiểm tra — nếu bot đã được tạo, hãy vào Hồ sơ để đổi token mới.',
    errRotateUncertain: 'Yêu cầu đổi token có thể đã hoàn tất nhưng chưa nhận được token mới. Hãy làm mới thông tin bot rồi thử lại nếu cần.',
    errTokenLost: 'Token này không thể hiển thị lại. Hãy đổi token để tạo mã mới.',
  },
  en: {
    dialogTitle: 'My bots',
    dialogSubtitle: 'Create bots, manage tokens, slash commands, and webhooks.',
    quota: '{count} / {limit} bots',
    close: 'Close',
    back: 'Back',
    backToList: 'My bots',
    createBtn: 'Create bot',
    createFirstBtn: 'Create your first bot',
    createTitle: 'Create a new bot',
    createSubtitle: 'Bots use their own token to receive and reply to commands in chats.',
    createSubmit: 'Create bot',
    creating: 'Creating…',
    loadingList: 'Loading your bots…',
    loadingDetail: 'Loading bot details…',
    loadingDelivery: 'Loading delivery status…',
    loadError: 'Could not load your bots. Check your connection and try again.',
    detailError: 'Could not load bot details. Go back to the list and try again.',
    retry: 'Try again',
    refresh: 'Refresh',
    loadMore: 'Show more',
    emptyHeading: 'No bots yet',
    emptyBody: 'Create a bot to handle commands from conversations where bots are enabled.',
    statusEnabled: 'Enabled',
    statusDisabled: 'Disabled',
    tokenActive: 'Active token',
    tokenRevoked: 'No active token',
    modePolling: 'Polling',
    modeWebhook: 'Webhook',
    commandCount: '{count} commands',
    commandCountZero: 'No commands',
    manageAria: 'Manage bot {name}',
    fieldUsername: 'Username',
    usernamePlaceholder: 'team_helper_bot',
    usernameHelper: '5–32 characters: lowercase letters (a–z), digits, underscores. Must start with a letter and end with "bot". Cannot be changed later.',
    usernamePreview: 'Handle: @{value}',
    fieldName: 'Bot name',
    namePlaceholder: 'Team Helper',
    fieldDescription: 'Description',
    descriptionPlaceholder: 'Short description of what your bot does (optional)…',
    fieldEnabled: 'Enable bot',
    enabledHelper: 'When disabled, the bot stops receiving and sending messages via the Bot API.',
    tabProfile: 'Profile',
    tabCommands: 'Commands',
    tabDelivery: 'Delivery',
    tabsLabel: 'Bot management sections',
    saveProfile: 'Save profile',
    saving: 'Saving…',
    profileSaved: 'Bot profile saved.',
    botCreated: 'Bot created.',
    tokenReceiptTitle: 'New access token (shown once)',
    tokenReceiptWarning: 'Copy and store it safely now. After you dismiss this notice, NexaChat cannot show it again — you can only rotate for a new token.',
    tokenShow: 'Show',
    tokenHide: 'Hide',
    tokenCopy: 'Copy token',
    tokenCopied: 'Token copied!',
    tokenCopyFailed: 'Could not copy automatically. Reveal the token and copy it manually.',
    tokenDone: 'I saved the token',
    tokenSection: 'Access token',
    tokenGeneration: 'Token generation: #{gen}',
    tokenRotate: 'Rotate token',
    tokenRevoke: 'Revoke token',
    tokenRotateConfirmTitle: 'Rotate access token?',
    tokenRotateConfirmBody: 'The current token stops working immediately. Copy the new token when it appears.',
    tokenRevokeConfirmTitle: 'Revoke access token?',
    tokenRevokeConfirmBody: 'Your bot will stop sending and receiving messages until you rotate its token. Pending updates are kept.',
    tokenRevokedSuccess: 'Access token revoked.',
    tokenRotatedSuccess: 'New token generated.',
    dangerTitle: 'Danger zone',
    dangerBody: 'Deleting this bot permanently clears pending updates and webhook settings. This cannot be undone.',
    deleteBot: 'Delete bot',
    deleteConfirmTitle: 'Delete @{username}?',
    deleteConfirmBody: 'The bot will be disabled immediately, its token revoked, and all pending updates cleared.',
    confirmAction: 'Confirm',
    cancelAction: 'Cancel',
    commandsIntro: 'Define up to 100 commands so members can pick them quickly when typing / in chat.',
    commandsCountLabel: '{count} / {limit} commands',
    commandAdd: 'Add command',
    commandRemove: 'Remove',
    commandRestore: 'Restore removed command',
    commandRemovedNotice: 'Removed /{cmd} from draft.',
    commandFieldName: 'Command',
    commandFieldNamePlaceholder: 'help',
    commandFieldDesc: 'Description',
    commandFieldDescPlaceholder: 'Show usage instructions',
    commandFieldSuffix: 'Usage hint (optional)',
    commandFieldSuffixPlaceholder: '[query]',
    commandHelper: 'Use lowercase letters, digits, and underscores; omit / and @.',
    commandsEmpty: 'No commands yet. Add a command or save an empty list.',
    saveCommands: 'Save commands',
    commandsSaved: 'Commands saved.',
    emptyCommandsConfirmTitle: 'Clear all commands?',
    emptyCommandsConfirmBody: 'Your command list is empty. Saving will remove all existing commands for this bot.',
    deliveryStatusTitle: 'Delivery status',
    deliveryMode: 'Mode',
    deliveryPending: 'Pending updates',
    deliveryInFlight: 'In flight',
    deliverySecret: 'Secret',
    deliverySecretConfigured: 'Configured',
    deliverySecretNone: 'Not configured',
    deliveryLastSuccess: 'Last success',
    deliveryLastError: 'Last error',
    deliveryNextRetry: 'Next retry',
    deliveryNotYet: 'Not yet',
    deliveryWebhookUrlLabel: 'Webhook URL',
    deliveryWebhookUrlPlaceholder: 'HTTPS URL — /nexachat/webhook',
    deliveryWebhookUrlHelper: 'Use a publicly reachable HTTPS address without embedded credentials.',
    deliverySecretActionLabel: 'Webhook secret action',
    deliverySecretKeep: 'Keep current secret',
    deliverySecretReplace: 'Set new secret',
    deliverySecretClear: 'Clear secret',
    deliverySecretInputLabel: 'New webhook secret',
    deliverySecretInputPlaceholder: '1–256 chars: letters, digits, _ or -',
    deliveryDropPending: 'Drop pending updates',
    deliverySaveWebhook: 'Save webhook',
    deliveryRemoveWebhook: 'Remove webhook (use Polling)',
    deliverySaved: 'Delivery settings saved.',
    deliveryClearSecretConfirmTitle: 'Clear webhook secret?',
    deliveryClearSecretConfirmBody: 'Your webhook receiver will no longer receive the authentication secret header.',
    deliveryDropPendingConfirmTitle: 'Drop pending updates?',
    deliveryDropPendingConfirmBody: 'Queued updates will be deleted and cannot be recovered.',
    deliveryRemoveWebhookConfirmTitle: 'Remove webhook and switch to Polling?',
    deliveryRemoveWebhookConfirmBody: 'The bot will switch to Polling and stop receiving HTTPS push deliveries.',
    errValidation: 'Please check the highlighted fields and try again.',
    errUsername: 'Username must be 5–32 chars (a–z, 0–9, _), start with a letter, and end with "bot".',
    errName: 'Bot name must be 1 to 60 characters.',
    errDescription: 'Description must be at most 512 characters.',
    errUsernameTaken: 'This username is already taken. Choose another one.',
    errQuota: 'You can own up to 20 bots per account.',
    errCommandName: 'Use 1–32 lowercase letters, digits, or underscores (without /).',
    errCommandDuplicate: 'Command names must be unique.',
    errCommandDesc: 'Command description must be 1 to 256 characters.',
    errCommandSuffix: 'Usage hint must be at most 128 characters.',
    errCommandLimit: 'Up to 100 commands per bot.',
    errWebhookUrl: 'Webhook URL must be a valid public HTTPS address.',
    errWebhookSecret: 'Secret must be 1–256 chars: letters, digits, "_" or "-".',
    errWebhookConflict: 'Delivery settings changed. Refresh status and try again.',
    errWebhookUnavailable: 'Webhook setup is temporarily unavailable. Please try again later.',
    errBotUnavailable: 'This bot is unavailable or disabled by an administrator.',
    errSaveFailed: 'Could not save changes. Check your connection and try again.',
    errCreateUncertain: 'The request may have completed without returning the token. Refresh the list to check — if the bot appears, open Profile to rotate its token.',
    errRotateUncertain: 'Token rotation may have completed without returning the new token. Refresh the bot details and rotate again if needed.',
    errTokenLost: 'This token cannot be shown again. Rotate the token to issue a new one.',
  },
};

export function codePointCount(value) {
  if (value === null || value === undefined) return -1;
  return Array.from(String(value)).length;
}

function containsNul(value) {
  return typeof value === 'string' && value.includes('\0');
}

export function isValidBotUsername(username) {
  return typeof username === 'string'
    && username.endsWith('bot')
    && USERNAME_PATTERN.test(username);
}

export function isValidBotDisplayName(displayName) {
  if (typeof displayName !== 'string' || containsNul(displayName)) return false;
  const len = codePointCount(displayName);
  return len >= 1 && len <= MAX_DISPLAY_NAME_LENGTH;
}

export function isValidBotDescription(description) {
  if (description === null || description === undefined || description === '') return true;
  if (typeof description !== 'string' || containsNul(description)) return false;
  return codePointCount(description) <= MAX_DESCRIPTION_LENGTH;
}

export function isValidWebhookSecret(secret) {
  return typeof secret === 'string' && WEBHOOK_SECRET_PATTERN.test(secret);
}

export function isValidWebhookUrl(raw) {
  if (typeof raw !== 'string') return false;
  const trimmed = raw.trim();
  if (!trimmed || /\s/.test(trimmed)) return false;
  let parsed;
  try {
    parsed = new URL(trimmed);
  } catch {
    return false;
  }
  if (parsed.protocol !== 'https:' || !parsed.hostname) return false;
  if (parsed.username || parsed.password) return false;
  return true;
}

export function validateBotCommandRows(rows) {
  if (!Array.isArray(rows)) {
    return { valid: false, limitError: false, errors: [], payload: [] };
  }
  if (rows.length > MAX_COMMANDS) {
    return { valid: false, limitError: true, errors: [], payload: [] };
  }
  const seen = new Set();
  const errors = [];
  const payload = [];
  let valid = true;
  for (let i = 0; i < rows.length; i += 1) {
    const row = rows[i] || {};
    const cmd = typeof row.command === 'string' ? row.command.trim() : '';
    const desc = typeof row.description === 'string' ? row.description.trim() : '';
    const suffix = typeof row.usageSuffix === 'string' ? row.usageSuffix : '';
    const rowErr = {};
    if (!COMMAND_PATTERN.test(cmd)) {
      rowErr.command = 'errCommandName';
      valid = false;
    } else if (seen.has(cmd)) {
      rowErr.command = 'errCommandDuplicate';
      valid = false;
    } else {
      seen.add(cmd);
    }
    const descLen = codePointCount(desc);
    if (descLen < 1 || descLen > MAX_COMMAND_DESCRIPTION_LENGTH || containsNul(desc)) {
      rowErr.description = 'errCommandDesc';
      valid = false;
    }
    if (codePointCount(suffix) > MAX_USAGE_SUFFIX_LENGTH || containsNul(suffix)) {
      rowErr.usageSuffix = 'errCommandSuffix';
      valid = false;
    }
    errors.push(rowErr);
    payload.push({
      command: cmd,
      description: desc,
      usageSuffix: suffix.trim() ? suffix.trim() : '',
    });
  }
  return { valid, limitError: false, errors, payload };
}

function formatText(dict, key, vars = {}) {
  let out = dict[key] || key;
  for (const [k, v] of Object.entries(vars)) {
    out = out.replaceAll(`{${k}}`, String(v));
  }
  return out;
}

function svgIcon(doc, paths, className = 'bots-icon') {
  const svg = doc.createElementNS(SVG_NS, 'svg');
  for (const [k, v] of Object.entries({
    viewBox: '0 0 24 24',
    fill: 'none',
    stroke: 'currentColor',
    'stroke-width': '1.85',
    'stroke-linecap': 'round',
    'stroke-linejoin': 'round',
    'aria-hidden': 'true',
    focusable: 'false',
    class: className,
  })) {
    svg.setAttribute(k, v);
  }
  for (const d of Array.isArray(paths) ? paths : [paths]) {
    const path = doc.createElementNS(SVG_NS, 'path');
    path.setAttribute('d', d);
    svg.append(path);
  }
  return svg;
}

const ICONS = {
  bot: ['M12 3v3', 'M8 9h8a4 4 0 0 1 4 4v4a3 3 0 0 1-3 3H7a3 3 0 0 1-3-3v-4a4 4 0 0 1 4-4Z', 'M9 14h.01M15 14h.01', 'M2 14h2M20 14h2'],
  plus: ['M12 5v14M5 12h14'],
  back: ['M15 18l-6-6 6-6'],
  close: ['M18 6L6 18M6 6l12 12'],
  chevronRight: ['M9 6l6 6-6 6'],
  key: ['M21 2l-2 2m-7.6 7.6a5.5 5.5 0 1 1-7.8 7.8 5.5 5.5 0 0 1 7.8-7.8Zm0 0L15.5 7.5m0 0 3 3L22 7l-3-3'],
  copy: ['M9 9h10v10H9z', 'M5 15H4a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1h10a1 1 0 0 1 1 1v1'],
  eye: ['M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7-10-7-10-7Z', 'M12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6Z'],
  eyeOff: ['M3 3l18 18', 'M10.6 10.6a2 2 0 0 0 2.8 2.8', 'M9.9 5.1A10.4 10.4 0 0 1 12 5c6.5 0 10 7 10 7a17.6 17.6 0 0 1-3.2 4.3M6.6 6.6C4 8.4 2 12 2 12s3.5 7 10 7a10 10 0 0 0 4.2-.9'],
  refresh: ['M20 12a8 8 0 1 1-2.3-5.6L20 8.8', 'M20 4v4.8h-4.8'],
  trash: ['M3 6h18M8 6V4h8v2M6 6l1 14h10l1-14M10 11v6M14 11v6'],
  alert: ['M12 9v4M12 17h.01', 'M10.3 3.9L1.8 18a2 2 0 0 0 1.7 3h17a2 2 0 0 0 1.7-3L13.7 3.9a2 2 0 0 0-3.4 0Z'],
  check: ['M5 12.5l4.5 4.5L19 7.5'],
};

function randomUuid() {
  if (globalThis.crypto && typeof globalThis.crypto.randomUUID === 'function') {
    return globalThis.crypto.randomUUID();
  }
  return '00000000-0000-4000-8000-' + Math.random().toString(16).slice(2, 14).padEnd(12, '0');
}

function botInitial(bot) {
  const source = (bot?.displayName || bot?.username || 'B').trim();
  const ch = Array.from(source)[0];
  return ch ? ch.toUpperCase() : 'B';
}

function errorCodeOf(error) {
  return error?.payload?.error?.code || '';
}

function errorFieldOf(error) {
  return error?.payload?.error?.details?.field || '';
}

function errorReasonOf(error) {
  return error?.payload?.error?.details?.reason || '';
}

function isUncertainError(error) {
  if (error instanceof SocialSessionError) return false;
  if (!(error instanceof SocialApiError)) return true;
  return error.status === 0 || error.status >= 500;
}

export function initSocialBots({ document: doc, window: win, client, onSessionExpired }) {
  const dialog = doc.getElementById('bots-dialog');
  const root = doc.getElementById('bots-dialog-content');
  if (!dialog || !root) return null;

  let lang = 'vi';
  let user = null;
  let sessionEpoch = 0;
  let view = 'list'; // 'list' | 'create' | 'manage'
  let activeTab = 'profile'; // 'profile' | 'commands' | 'delivery'
  let returnFocus = null;

  // List state
  let bots = [];
  let nextCursor = null;
  let listLoading = false;
  let listError = '';

  // Create state
  let createForm = { username: '', displayName: '', description: '' };
  let createErrors = {};
  let createMessage = { key: '', kind: '' };
  let createPending = false;
  let createUncertain = false;

  // Manage state
  let selectedBot = null;
  let detailLoading = false;
  let detailError = '';
  let profileDraft = null;
  let profileErrors = {};
  let commandsDraft = [];
  let lastRemovedCommand = null;
  let commandsErrors = [];
  let commandsLimitError = false;
  let deliveryData = null;
  let deliveryLoading = false;
  let deliveryDraft = { url: '', secretAction: 'KEEP', secretToken: '', dropPendingUpdates: false };
  let deliveryErrors = {};
  let manageMessage = { key: '', kind: '', vars: {} };
  let mutationPending = false;
  let rotateUncertain = false;
  // Each manage tab keeps its own draft; a refresh or profile save must not
  // replace edits the owner already made in another section.
  let profileDirty = false;
  let commandsDirty = false;
  let deliveryDirty = false;
  // Stable control key focused after a full re-render (tabs, confirmations).
  let pendingFocusKey = null;

  // One-time credential receipt — held strictly in memory until dismissed/closed.
  let tokenReceipt = null; // { botId, token, generation, revealed, copyStatus: '' | 'copied' | 'failed' }
  let pendingConfirm = null; // { type: 'rotate' | 'revoke' | 'delete' | 'emptyCommands' | 'clearSecret' | 'dropPending' | 'removeWebhook' }
  let activeRequestSeq = 0;

  const t = (key, vars) => formatText(COPY[lang] || COPY.vi, key, vars);

  function h(tag, className, text) {
    const node = doc.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined && text !== null) node.textContent = String(text);
    return node;
  }

  function clearSecrets() {
    tokenReceipt = null;
    deliveryDraft.secretToken = '';
    const secretInputs = root.querySelectorAll?.('input[data-secret-input="true"]') || [];
    for (const input of secretInputs) input.value = '';
    const tokenInputs = root.querySelectorAll?.('input[data-token-input="true"]') || [];
    for (const input of tokenInputs) input.value = '';
  }

  function resetAllState() {
    activeRequestSeq += 1;
    clearSecrets();
    view = 'list';
    activeTab = 'profile';
    bots = [];
    nextCursor = null;
    listLoading = false;
    listError = '';
    createForm = { username: '', displayName: '', description: '' };
    createErrors = {};
    createMessage = { key: '', kind: '' };
    createPending = false;
    createUncertain = false;
    selectedBot = null;
    detailLoading = false;
    detailError = '';
    profileDraft = null;
    profileErrors = {};
    commandsDraft = [];
    lastRemovedCommand = null;
    commandsErrors = [];
    commandsLimitError = false;
    deliveryData = null;
    deliveryLoading = false;
    deliveryDraft = { url: '', secretAction: 'KEEP', secretToken: '', dropPendingUpdates: false };
    deliveryErrors = {};
    manageMessage = { key: '', kind: '', vars: {} };
    mutationPending = false;
    rotateUncertain = false;
    pendingConfirm = null;
    profileDirty = false;
    commandsDirty = false;
    deliveryDirty = false;
    pendingFocusKey = null;
  }

  function handleSessionError(error, epoch) {
    if (error instanceof SocialSessionError) {
      if (epoch === sessionEpoch) {
        closeDialog();
        onSessionExpired?.();
      }
      return true;
    }
    return false;
  }

  function mapOwnerError(error, fallbackKey = 'errSaveFailed') {
    const code = errorCodeOf(error);
    const field = errorFieldOf(error);
    const reason = errorReasonOf(error);
    if (code === 'BOT_USERNAME_TAKEN') return { key: 'errUsernameTaken', field: 'username' };
    if (code === 'BOT_UNAVAILABLE') return { key: 'errBotUnavailable' };
    if (code === 'BOT_NOT_FOUND') return { key: 'detailError' };
    if (code === 'WEBHOOK_DELIVERY_CONFLICT' || error?.status === 409) {
      return { key: code === 'BOT_USERNAME_TAKEN' ? 'errUsernameTaken' : 'errWebhookConflict' };
    }
    if (error?.status === 503) return { key: 'errWebhookUnavailable' };
    if (reason === 'quota') return { key: 'errQuota' };
    if (code === 'VALIDATION_FAILED') {
      if (field === 'username') return { key: 'errUsername', field: 'username' };
      if (field === 'displayName') return { key: 'errName', field: 'displayName' };
      if (field === 'description') return { key: 'errDescription', field: 'description' };
      if (field === 'url') return { key: 'errWebhookUrl', field: 'url' };
      if (field === 'secretToken') return { key: 'errWebhookSecret', field: 'secretToken' };
      return { key: 'errValidation', field };
    }
    return { key: fallbackKey };
  }

  function formatTimestamp(iso) {
    if (!iso) return t('deliveryNotYet');
    const date = new Date(iso);
    if (Number.isNaN(date.getTime())) return t('deliveryNotYet');
    try {
      return new Intl.DateTimeFormat(lang === 'en' ? 'en-US' : 'vi-VN', {
        dateStyle: 'short',
        timeStyle: 'short',
      }).format(date);
    } catch {
      return date.toLocaleString();
    }
  }

  function syncProfileFromBot(bot) {
    profileDraft = {
      displayName: bot?.displayName || '',
      description: bot?.description || '',
      enabled: Boolean(bot?.enabled),
    };
    profileErrors = {};
    profileDirty = false;
  }

  function syncCommandsFromBot(bot) {
    commandsDraft = Array.isArray(bot?.commands)
      ? bot.commands.map((cmd) => ({
          command: cmd?.command || '',
          description: cmd?.description || '',
          usageSuffix: cmd?.usageSuffix || cmd?.usage || '',
        }))
      : [];
    lastRemovedCommand = null;
    commandsErrors = [];
    commandsLimitError = false;
    commandsDirty = false;
  }

  function syncDraftsFromBot(bot) {
    syncProfileFromBot(bot);
    syncCommandsFromBot(bot);
    syncDeliveryFromDto(bot?.delivery || null);
  }

  function syncDeliveryFromDto(delivery) {
    deliveryData = delivery;
    const configured = Boolean(delivery?.secretConfigured);
    deliveryDraft = {
      url: delivery?.url || '',
      secretAction: configured ? 'KEEP' : 'REPLACE',
      secretToken: '',
      dropPendingUpdates: false,
    };
    deliveryErrors = {};
    deliveryDirty = false;
  }

  async function loadList(reset = true) {
    if (!user || listLoading) return;
    const epoch = sessionEpoch;
    const seq = ++activeRequestSeq;
    listLoading = true;
    listError = '';
    if (reset) nextCursor = null;
    render();
    try {
      const page = await client.listMyBots({
        limit: MAX_BOTS_PER_OWNER,
        cursor: reset ? null : nextCursor,
      });
      if (epoch !== sessionEpoch || seq !== activeRequestSeq) return;
      const items = Array.isArray(page?.items) ? page.items : [];
      bots = reset ? items : [...bots, ...items.filter((b) => !bots.some((prev) => prev.id === b.id))];
      nextCursor = page?.nextCursor || null;
      if (createUncertain && !reset) createUncertain = false;
    } catch (error) {
      if (epoch !== sessionEpoch || seq !== activeRequestSeq) return;
      if (handleSessionError(error, epoch)) return;
      listError = 'loadError';
    } finally {
      if (epoch === sessionEpoch && seq === activeRequestSeq) {
        listLoading = false;
        const active = doc.activeElement;
        if (!active || active === doc.body || active === doc.documentElement || active === dialog) {
          pendingFocusKey = 'refresh-list';
        }
        render();
      }
    }
  }

  async function openBotManage(botId, { preserveReceipt = false } = {}) {
    if (!user || !botId) return;
    const epoch = sessionEpoch;
    const seq = ++activeRequestSeq;
    if (!preserveReceipt) clearSecrets();
    pendingConfirm = null;
    manageMessage = preserveReceipt ? manageMessage : { key: '', kind: '', vars: {} };
    rotateUncertain = false;
    view = 'manage';
    activeTab = 'profile';
    detailLoading = true;
    detailError = '';
    profileDirty = false;
    commandsDirty = false;
    deliveryDirty = false;
    const cached = bots.find((b) => b.id === botId) || null;
    selectedBot = cached;
    if (cached) syncDraftsFromBot(cached);
    pendingFocusKey = 'back';
    render();
    try {
      const fresh = await client.getMyBot(botId);
      if (epoch !== sessionEpoch || seq !== activeRequestSeq) return;
      selectedBot = fresh;
      upsertBotInList(fresh);
      if (!profileDirty) syncProfileFromBot(fresh);
      if (!commandsDirty) syncCommandsFromBot(fresh);
      if (!deliveryDirty) syncDeliveryFromDto(fresh.delivery || null);
    } catch (error) {
      if (epoch !== sessionEpoch || seq !== activeRequestSeq) return;
      if (handleSessionError(error, epoch)) return;
      if (!selectedBot) detailError = 'detailError';
      else manageMessage = { key: mapOwnerError(error, 'detailError').key, kind: 'error', vars: {} };
    } finally {
      if (epoch === sessionEpoch && seq === activeRequestSeq) {
        detailLoading = false;
        render();
      }
    }
  }

  async function refreshDelivery() {
    if (!user || !selectedBot || deliveryLoading) return;
    const epoch = sessionEpoch;
    const botId = selectedBot.id;
    deliveryLoading = true;
    render();
    try {
      const dto = await client.getMyBotDelivery(botId);
      if (epoch !== sessionEpoch || selectedBot?.id !== botId) return;
      selectedBot = { ...selectedBot, delivery: dto };
      upsertBotInList(selectedBot);
      if (deliveryDirty) deliveryData = dto;
      else syncDeliveryFromDto(dto);
    } catch (error) {
      if (epoch !== sessionEpoch || selectedBot?.id !== botId) return;
      if (handleSessionError(error, epoch)) return;
      manageMessage = { key: mapOwnerError(error, 'errSaveFailed').key, kind: 'error', vars: {} };
    } finally {
      if (epoch === sessionEpoch && selectedBot?.id === botId) {
        deliveryLoading = false;
        render();
      }
    }
  }

  function upsertBotInList(bot) {
    if (!bot?.id) return;
    const idx = bots.findIndex((item) => item.id === bot.id);
    if (idx >= 0) {
      bots = [...bots.slice(0, idx), bot, ...bots.slice(idx + 1)];
    } else {
      bots = [bot, ...bots];
    }
  }

  async function submitCreate(event) {
    event?.preventDefault?.();
    if (!user || createPending || createUncertain) return;
    const username = createForm.username.trim();
    const displayName = createForm.displayName.trim();
    const description = createForm.description;
    const errs = {};
    if (!isValidBotUsername(username)) errs.username = 'errUsername';
    if (!isValidBotDisplayName(displayName)) errs.displayName = 'errName';
    if (!isValidBotDescription(description)) errs.description = 'errDescription';
    createErrors = errs;
    if (Object.keys(errs).length > 0) {
      createMessage = { key: 'errValidation', kind: 'error' };
      render();
      const firstInvalid = root.querySelector('[aria-invalid="true"]');
      firstInvalid?.focus?.();
      return;
    }

    const epoch = sessionEpoch;
    const operationId = randomUuid();
    createPending = true;
    createMessage = { key: '', kind: '' };
    render();
    try {
      const created = await client.createMyBot({
        username,
        displayName,
        description: description.trim() ? description : undefined,
        idempotencyKey: operationId,
      });
      if (epoch !== sessionEpoch) return;
      const bot = created?.bot || null;
      const token = typeof created?.token === 'string' ? created.token : '';
      const gen = created?.credentialGeneration ?? bot?.credentialGeneration ?? 1;
      createForm = { username: '', displayName: '', description: '' };
      createErrors = {};
      if (bot) upsertBotInList(bot);
      selectedBot = bot;
      if (bot) syncDraftsFromBot(bot);
      if (token && bot?.id) {
        tokenReceipt = {
          botId: bot.id,
          token,
          generation: gen,
          revealed: false,
          copyStatus: '',
        };
        manageMessage = { key: 'botCreated', kind: 'success', vars: {} };
      } else {
        manageMessage = { key: 'errTokenLost', kind: 'error', vars: {} };
      }
      view = 'manage';
      activeTab = 'profile';
      pendingFocusKey = tokenReceipt ? 'token-copy' : 'back';
      render();
    } catch (error) {
      if (epoch !== sessionEpoch) return;
      if (handleSessionError(error, epoch)) return;
      if (isUncertainError(error)) {
        createUncertain = true;
        createMessage = { key: 'errCreateUncertain', kind: 'error' };
      } else {
        const mapped = mapOwnerError(error);
        if (mapped.field) createErrors = { [mapped.field]: mapped.key };
        createMessage = { key: mapped.key, kind: 'error' };
        if (mapped.field === 'username') pendingFocusKey = 'create-username';
        else if (mapped.field === 'displayName') pendingFocusKey = 'create-name';
        else if (mapped.field === 'description') pendingFocusKey = 'create-description';
      }
    } finally {
      if (epoch === sessionEpoch) {
        createPending = false;
        render();
      }
    }
  }

  async function submitProfile(event) {
    event?.preventDefault?.();
    if (!user || !selectedBot || mutationPending) return;
    const displayName = (profileDraft?.displayName || '').trim();
    const description = profileDraft?.description || '';
    const errs = {};
    if (!isValidBotDisplayName(displayName)) errs.displayName = 'errName';
    if (!isValidBotDescription(description)) errs.description = 'errDescription';
    profileErrors = errs;
    if (Object.keys(errs).length > 0) {
      manageMessage = { key: 'errValidation', kind: 'error', vars: {} };
      render();
      return;
    }
    const epoch = sessionEpoch;
    const botId = selectedBot.id;
    mutationPending = true;
    manageMessage = { key: '', kind: '', vars: {} };
    render();
    try {
      const updated = await client.updateMyBot(botId, {
        displayName,
        description,
        enabled: Boolean(profileDraft?.enabled),
      });
      if (epoch !== sessionEpoch || selectedBot?.id !== botId) return;
      selectedBot = updated;
      upsertBotInList(updated);
      // Saving the profile must not discard unsaved command or delivery drafts.
      syncProfileFromBot(updated);
      manageMessage = { key: 'profileSaved', kind: 'success', vars: {} };
      pendingFocusKey = 'profile-save';
    } catch (error) {
      if (epoch !== sessionEpoch || selectedBot?.id !== botId) return;
      if (handleSessionError(error, epoch)) return;
      const mapped = mapOwnerError(error);
      if (mapped.field) profileErrors = { [mapped.field]: mapped.key };
      manageMessage = { key: mapped.key, kind: 'error', vars: {} };
      pendingFocusKey = 'profile-save';
    } finally {
      if (epoch === sessionEpoch) {
        mutationPending = false;
        render();
      }
    }
  }

  async function executeRotateToken() {
    if (!user || !selectedBot || mutationPending || rotateUncertain) return;
    const epoch = sessionEpoch;
    const botId = selectedBot.id;
    pendingConfirm = null;
    mutationPending = true;
    manageMessage = { key: '', kind: '', vars: {} };
    render();
    try {
      const rotated = await client.rotateMyBotToken(botId, randomUuid());
      if (epoch !== sessionEpoch || selectedBot?.id !== botId) return;
      const bot = rotated?.bot || selectedBot;
      const token = typeof rotated?.token === 'string' ? rotated.token : '';
      const gen = rotated?.credentialGeneration ?? bot?.credentialGeneration ?? 1;
      selectedBot = bot;
      upsertBotInList(bot);
      if (token) {
        tokenReceipt = {
          botId: bot.id,
          token,
          generation: gen,
          revealed: false,
          copyStatus: '',
        };
        manageMessage = { key: 'tokenRotatedSuccess', kind: 'success', vars: {} };
      } else {
        manageMessage = { key: 'errTokenLost', kind: 'error', vars: {} };
      }
      pendingFocusKey = tokenReceipt ? 'token-copy' : 'rotate-token';
    } catch (error) {
      if (epoch !== sessionEpoch || selectedBot?.id !== botId) return;
      if (handleSessionError(error, epoch)) return;
      if (isUncertainError(error)) {
        rotateUncertain = true;
        manageMessage = { key: 'errRotateUncertain', kind: 'error', vars: {} };
        pendingFocusKey = 'refresh-bot';
      } else {
        manageMessage = { key: mapOwnerError(error).key, kind: 'error', vars: {} };
        pendingFocusKey = 'rotate-token';
      }
    } finally {
      if (epoch === sessionEpoch) {
        mutationPending = false;
        render();
      }
    }
  }

  async function executeRevokeToken() {
    if (!user || !selectedBot || mutationPending) return;
    const epoch = sessionEpoch;
    const botId = selectedBot.id;
    pendingConfirm = null;
    mutationPending = true;
    manageMessage = { key: '', kind: '', vars: {} };
    render();
    try {
      const updated = await client.revokeMyBotToken(botId);
      if (epoch !== sessionEpoch || selectedBot?.id !== botId) return;
      clearSecrets();
      selectedBot = updated;
      upsertBotInList(updated);
      manageMessage = { key: 'tokenRevokedSuccess', kind: 'success', vars: {} };
      pendingFocusKey = 'rotate-token';
    } catch (error) {
      if (epoch !== sessionEpoch || selectedBot?.id !== botId) return;
      if (handleSessionError(error, epoch)) return;
      manageMessage = { key: mapOwnerError(error).key, kind: 'error', vars: {} };
      pendingFocusKey = 'revoke-token';
    } finally {
      if (epoch === sessionEpoch) {
        mutationPending = false;
        render();
      }
    }
  }

  async function executeDeleteBot() {
    if (!user || !selectedBot || mutationPending) return;
    const epoch = sessionEpoch;
    const botId = selectedBot.id;
    pendingConfirm = null;
    mutationPending = true;
    render();
    try {
      await client.deleteMyBot(botId);
      if (epoch !== sessionEpoch) return;
      clearSecrets();
      bots = bots.filter((item) => item.id !== botId);
      selectedBot = null;
      view = 'list';
      activeTab = 'profile';
      profileDirty = false;
      commandsDirty = false;
      deliveryDirty = false;
      manageMessage = { key: '', kind: '', vars: {} };
      pendingFocusKey = 'create-open';
    } catch (error) {
      if (epoch !== sessionEpoch) return;
      if (handleSessionError(error, epoch)) return;
      manageMessage = { key: mapOwnerError(error).key, kind: 'error', vars: {} };
    } finally {
      if (epoch === sessionEpoch) {
        mutationPending = false;
        render();
      }
    }
  }

  async function saveCommandsNow() {
    if (!user || !selectedBot || mutationPending) return;
    const validation = validateBotCommandRows(commandsDraft);
    commandsErrors = validation.errors;
    commandsLimitError = validation.limitError;
    if (!validation.valid) {
      manageMessage = { key: validation.limitError ? 'errCommandLimit' : 'errValidation', kind: 'error', vars: {} };
      render();
      return;
    }
    const epoch = sessionEpoch;
    const botId = selectedBot.id;
    pendingConfirm = null;
    mutationPending = true;
    manageMessage = { key: '', kind: '', vars: {} };
    render();
    try {
      const updated = await client.replaceMyBotCommands(botId, validation.payload);
      if (epoch !== sessionEpoch || selectedBot?.id !== botId) return;
      const newCommands = Array.isArray(updated?.commands) ? updated.commands : [];
      selectedBot = {
        ...selectedBot,
        commands: newCommands,
        metadataVersion: updated?.metadataVersion ?? selectedBot.metadataVersion,
      };
      upsertBotInList(selectedBot);
      commandsDraft = newCommands.map((cmd) => ({
        command: cmd?.command || '',
        description: cmd?.description || '',
        usageSuffix: cmd?.usageSuffix || cmd?.usage || '',
      }));
      commandsErrors = [];
      lastRemovedCommand = null;
      commandsDirty = false;
      manageMessage = { key: 'commandsSaved', kind: 'success', vars: {} };
      pendingFocusKey = 'commands-save';
    } catch (error) {
      if (epoch !== sessionEpoch || selectedBot?.id !== botId) return;
      if (handleSessionError(error, epoch)) return;
      manageMessage = { key: mapOwnerError(error).key, kind: 'error', vars: {} };
      pendingFocusKey = 'commands-save';
    } finally {
      if (epoch === sessionEpoch) {
        mutationPending = false;
        render();
      }
    }
  }

  function submitCommands(event) {
    event?.preventDefault?.();
    if (!user || !selectedBot || mutationPending) return;
    if (commandsDraft.length === 0) {
      pendingConfirm = { type: 'emptyCommands', returnKey: 'commands-save' };
      pendingFocusKey = 'confirm-cancel';
      render();
      return;
    }
    void saveCommandsNow();
  }

  async function saveWebhookNow() {
    if (!user || !selectedBot || mutationPending) return;
    const url = deliveryDraft.url.trim();
    // The server requires a secret on first configuration, so KEEP/CLEAR are
    // only valid once one is already configured.
    const configured = Boolean(deliveryData?.secretConfigured ?? selectedBot?.delivery?.secretConfigured);
    const action = configured ? deliveryDraft.secretAction : 'REPLACE';
    const secret = deliveryDraft.secretToken;
    const dropPendingUpdates = Boolean(deliveryDraft.dropPendingUpdates);
    const errs = {};
    if (!isValidWebhookUrl(url)) errs.url = 'errWebhookUrl';
    if (action === 'REPLACE' && !isValidWebhookSecret(secret)) {
      errs.secretToken = 'errWebhookSecret';
    }
    deliveryErrors = errs;
    if (Object.keys(errs).length > 0) {
      manageMessage = { key: 'errValidation', kind: 'error', vars: {} };
      render();
      return;
    }
    const epoch = sessionEpoch;
    const botId = selectedBot.id;
    const body = { url, secretAction: action, dropPendingUpdates };
    if (action === 'REPLACE') body.secretToken = secret;
    pendingConfirm = null;
    mutationPending = true;
    manageMessage = { key: '', kind: '', vars: {} };
    render();
    try {
      const dto = await client.putMyBotWebhook(botId, body);
      if (epoch !== sessionEpoch || selectedBot?.id !== botId) return;
      deliveryDraft.secretToken = '';
      selectedBot = { ...selectedBot, delivery: dto };
      upsertBotInList(selectedBot);
      syncDeliveryFromDto(dto);
      manageMessage = { key: 'deliverySaved', kind: 'success', vars: {} };
      pendingFocusKey = 'save-webhook';
    } catch (error) {
      if (epoch !== sessionEpoch || selectedBot?.id !== botId) return;
      if (handleSessionError(error, epoch)) return;
      const mapped = mapOwnerError(error);
      if (mapped.field) deliveryErrors = { [mapped.field]: mapped.key };
      manageMessage = { key: mapped.key, kind: 'error', vars: {} };
      pendingFocusKey = mapped.field === 'secretToken' ? 'webhook-secret' : 'webhook-url';
    } finally {
      if (epoch === sessionEpoch) {
        deliveryDraft.secretToken = '';
        mutationPending = false;
        render();
      }
    }
  }

  function submitWebhook(event) {
    event?.preventDefault?.();
    if (!user || !selectedBot || mutationPending) return;
    const configured = Boolean(deliveryData?.secretConfigured ?? selectedBot?.delivery?.secretConfigured);
    const needsClear = configured && deliveryDraft.secretAction === 'CLEAR';
    const needsDrop = Boolean(deliveryDraft.dropPendingUpdates);
    if (needsClear) {
      pendingConfirm = { type: 'clearSecret', next: needsDrop ? 'dropPending' : null, returnKey: 'save-webhook' };
      pendingFocusKey = 'confirm-cancel';
      render();
      return;
    }
    if (needsDrop) {
      pendingConfirm = { type: 'dropPending', returnKey: 'save-webhook' };
      pendingFocusKey = 'confirm-cancel';
      render();
      return;
    }
    void saveWebhookNow();
  }

  async function executeRemoveWebhook() {
    if (!user || !selectedBot || mutationPending) return;
    const epoch = sessionEpoch;
    const botId = selectedBot.id;
    pendingConfirm = null;
    mutationPending = true;
    manageMessage = { key: '', kind: '', vars: {} };
    render();
    try {
      const dto = await client.deleteMyBotWebhook(botId, Boolean(deliveryDraft.dropPendingUpdates));
      if (epoch !== sessionEpoch || selectedBot?.id !== botId) return;
      clearSecrets();
      selectedBot = { ...selectedBot, delivery: dto };
      upsertBotInList(selectedBot);
      syncDeliveryFromDto(dto);
      manageMessage = { key: 'deliverySaved', kind: 'success', vars: {} };
      pendingFocusKey = 'save-webhook';
    } catch (error) {
      if (epoch !== sessionEpoch || selectedBot?.id !== botId) return;
      if (handleSessionError(error, epoch)) return;
      manageMessage = { key: mapOwnerError(error).key, kind: 'error', vars: {} };
      pendingFocusKey = 'save-webhook';
    } finally {
      if (epoch === sessionEpoch) {
        mutationPending = false;
        render();
      }
    }
  }

  async function copyTokenReceipt() {
    if (!tokenReceipt?.token) return;
    const receipt = tokenReceipt;
    try {
      if (win?.navigator?.clipboard?.writeText) {
        await win.navigator.clipboard.writeText(receipt.token);
        // A receipt dismissed or replaced while the clipboard call was in
        // flight must never inherit the stale result.
        if (tokenReceipt === receipt) {
          receipt.copyStatus = 'copied';
          render();
        }
        return;
      }
    } catch {
      // Fallback below.
    }
    if (tokenReceipt !== receipt) return;
    receipt.revealed = true;
    receipt.copyStatus = 'failed';
    // Render once before selecting so the recreated input keeps focus and selection.
    render();
    const visible = root.querySelector('input[data-token-input="true"]');
    visible?.focus?.();
    visible?.select?.();
  }

  function renderHeader(titleText, subtitleText, { showBack = false, onBack = null, rightNode = null } = {}) {
    const header = h('header', 'bots-dialog-head');
    const lead = h('div', 'bots-head-lead');
    if (showBack) {
      const backBtn = h('button', 'bots-icon-btn');
      backBtn.type = 'button';
      backBtn.setAttribute('aria-label', t('backToList'));
      backBtn.setAttribute('data-focus-key', 'back');
      backBtn.append(svgIcon(doc, ICONS.back));
      backBtn.addEventListener('click', () => onBack?.());
      lead.append(backBtn);
    } else {
      const mark = h('span', 'bots-brand-mark');
      mark.setAttribute('aria-hidden', 'true');
      mark.append(svgIcon(doc, ICONS.bot));
      lead.append(mark);
    }
    const copyWrap = h('div', 'bots-head-copy');
    const title = h('h2', 'bots-dialog-title', titleText);
    title.id = 'bots-dialog-title';
    copyWrap.append(title);
    if (subtitleText) copyWrap.append(h('p', 'bots-dialog-sub', subtitleText));
    lead.append(copyWrap);

    const actions = h('div', 'bots-head-actions');
    if (rightNode) actions.append(rightNode);
    const closeBtn = h('button', 'bots-icon-btn');
    closeBtn.type = 'button';
    closeBtn.setAttribute('aria-label', t('close'));
    closeBtn.setAttribute('data-focus-key', 'close');
    closeBtn.append(svgIcon(doc, ICONS.close));
    closeBtn.addEventListener('click', () => closeDialog());
    actions.append(closeBtn);

    header.append(lead, actions);
    return header;
  }

  function renderStatusBanner(msg) {
    if (!msg?.key) return null;
    const banner = h('p', `bots-banner ${msg.kind === 'success' ? 'is-success' : 'is-error'}`, t(msg.key, msg.vars));
    banner.setAttribute('role', msg.kind === 'success' ? 'status' : 'alert');
    return banner;
  }

  function renderTokenReceiptCard() {
    if (!tokenReceipt || !selectedBot || tokenReceipt.botId !== selectedBot.id) return null;
    const card = h('section', 'bots-token-receipt');
    card.setAttribute('role', 'region');
    card.setAttribute('aria-label', t('tokenReceiptTitle'));

    const top = h('div', 'bots-token-receipt-head');
    top.append(svgIcon(doc, ICONS.alert, 'bots-icon bots-warn-icon'), h('strong', '', t('tokenReceiptTitle')));
    card.append(top);
    card.append(h('p', 'bots-token-receipt-note', t('tokenReceiptWarning')));

    const inputRow = h('div', 'bots-token-row');
    const input = h('input', 'text-input bots-token-input');
    input.type = tokenReceipt.revealed ? 'text' : 'password';
    input.readOnly = true;
    input.value = tokenReceipt.token;
    input.setAttribute('data-token-input', 'true');
    input.setAttribute('aria-label', t('tokenReceiptTitle'));
    input.setAttribute('autocomplete', 'off');
    input.setAttribute('spellcheck', 'false');

    const toggleBtn = h('button', 'button button-secondary bots-btn-sm');
    toggleBtn.type = 'button';
    toggleBtn.setAttribute('data-focus-key', 'token-toggle');
    toggleBtn.append(svgIcon(doc, tokenReceipt.revealed ? ICONS.eyeOff : ICONS.eye, 'bots-btn-icon'), h('span', '', t(tokenReceipt.revealed ? 'tokenHide' : 'tokenShow')));
    toggleBtn.addEventListener('click', () => {
      if (!tokenReceipt) return;
      tokenReceipt.revealed = !tokenReceipt.revealed;
      render();
    });
    inputRow.append(input, toggleBtn);
    card.append(inputRow);

    const actions = h('div', 'bots-token-actions');
    const copyBtn = h('button', 'button button-primary bots-btn-sm');
    copyBtn.type = 'button';
    copyBtn.setAttribute('data-focus-key', 'token-copy');
    copyBtn.append(svgIcon(doc, tokenReceipt.copyStatus === 'copied' ? ICONS.check : ICONS.copy, 'bots-btn-icon'), h('span', '', t(tokenReceipt.copyStatus === 'copied' ? 'tokenCopied' : 'tokenCopy')));
    copyBtn.addEventListener('click', () => void copyTokenReceipt());

    const doneBtn = h('button', 'button button-secondary bots-btn-sm', t('tokenDone'));
    doneBtn.type = 'button';
    doneBtn.setAttribute('data-focus-key', 'token-done');
    doneBtn.addEventListener('click', () => {
      clearSecrets();
      pendingFocusKey = 'tab-profile';
      render();
    });
    actions.append(copyBtn, doneBtn);
    card.append(actions);

    if (tokenReceipt.copyStatus === 'failed') {
      card.append(h('p', 'bots-field-error', t('tokenCopyFailed')));
    }
    return card;
  }

  function renderConfirmPanel() {
    if (!pendingConfirm) return null;
    const map = {
      rotate: { title: 'tokenRotateConfirmTitle', body: 'tokenRotateConfirmBody', danger: false, run: () => void executeRotateToken() },
      revoke: { title: 'tokenRevokeConfirmTitle', body: 'tokenRevokeConfirmBody', danger: true, run: () => void executeRevokeToken() },
      delete: { title: 'deleteConfirmTitle', body: 'deleteConfirmBody', danger: true, vars: { username: selectedBot?.username || '' }, run: () => void executeDeleteBot() },
      emptyCommands: { title: 'emptyCommandsConfirmTitle', body: 'emptyCommandsConfirmBody', danger: false, run: () => void saveCommandsNow() },
      clearSecret: {
        title: 'deliveryClearSecretConfirmTitle',
        body: 'deliveryClearSecretConfirmBody',
        danger: true,
        run: () => {
          if (pendingConfirm?.next === 'dropPending') {
            pendingConfirm = { type: 'dropPending', returnKey: 'save-webhook' };
            pendingFocusKey = 'confirm-cancel';
            render();
            return;
          }
          void saveWebhookNow();
        },
      },
      dropPending: { title: 'deliveryDropPendingConfirmTitle', body: 'deliveryDropPendingConfirmBody', danger: true, run: () => void saveWebhookNow() },
      removeWebhook: { title: 'deliveryRemoveWebhookConfirmTitle', body: 'deliveryRemoveWebhookConfirmBody', danger: true, run: () => void executeRemoveWebhook() },
    };
    const cfg = map[pendingConfirm.type];
    if (!cfg) return null;

    const panel = h('section', `bots-confirm-panel ${cfg.danger ? 'is-danger' : ''}`);
    panel.setAttribute('role', 'alertdialog');
    panel.setAttribute('aria-label', t(cfg.title, cfg.vars));
    panel.append(h('strong', 'bots-confirm-title', t(cfg.title, cfg.vars)));
    panel.append(h('p', 'bots-confirm-body', t(cfg.body, cfg.vars)));
    const row = h('div', 'bots-confirm-actions');
    const cancel = h('button', 'button button-secondary bots-btn-sm', t('cancelAction'));
    cancel.type = 'button';
    cancel.setAttribute('data-focus-key', 'confirm-cancel');
    cancel.addEventListener('click', () => {
      const returnKey = pendingConfirm?.returnKey || null;
      pendingConfirm = null;
      pendingFocusKey = returnKey;
      render();
    });
    const confirm = h('button', `button bots-btn-sm ${cfg.danger ? 'bots-btn-danger' : 'button-primary'}`, t('confirmAction'));
    confirm.type = 'button';
    confirm.setAttribute('data-focus-key', 'confirm-ok');
    confirm.disabled = mutationPending;
    confirm.addEventListener('click', cfg.run);
    row.append(cancel, confirm);
    panel.append(row);
    return panel;
  }

  function renderBotBadge(text, variant = 'neutral') {
    return h('span', `bots-pill is-${variant}`, text);
  }

  function renderListView() {
    const createCta = h('button', 'button button-primary bots-btn-sm');
    createCta.type = 'button';
    createCta.id = 'bots-create-open';
    createCta.setAttribute('data-focus-key', 'create-open');
    createCta.disabled = listLoading || bots.length >= MAX_BOTS_PER_OWNER;
    createCta.append(svgIcon(doc, ICONS.plus, 'bots-btn-icon'), h('span', '', t('createBtn')));
    createCta.addEventListener('click', () => {
      createErrors = {};
      createMessage = { key: '', kind: '' };
      createUncertain = false;
      view = 'create';
      pendingFocusKey = 'create-username';
      render();
      root.querySelector('#bots-create-username')?.focus?.();
    });

    root.append(renderHeader(
      t('dialogTitle'),
      t('dialogSubtitle'),
      { rightNode: createCta },
    ));

    const body = h('div', 'bots-body');
    const metaRow = h('div', 'bots-list-meta');
    metaRow.append(renderBotBadge(t('quota', { count: bots.length, limit: MAX_BOTS_PER_OWNER }), 'accent'));
    const refreshBtn = h('button', 'bots-link-btn');
    refreshBtn.type = 'button';
    refreshBtn.setAttribute('data-focus-key', 'refresh-list');
    refreshBtn.disabled = listLoading;
    refreshBtn.append(svgIcon(doc, ICONS.refresh, 'bots-btn-icon'), h('span', '', t('refresh')));
    refreshBtn.addEventListener('click', () => {
      pendingFocusKey = 'refresh-list';
      void loadList(true);
    });
    metaRow.append(refreshBtn);
    body.append(metaRow);

    if (listLoading && bots.length === 0) {
      const loading = h('div', 'bots-skeleton-list');
      loading.setAttribute('role', 'status');
      loading.setAttribute('aria-label', t('loadingList'));
      for (let i = 0; i < 3; i += 1) {
        const card = h('div', 'bots-skeleton-card');
        card.append(h('span', 'bots-skeleton-avatar'), h('span', 'bots-skeleton-lines'));
        loading.append(card);
      }
      body.append(loading);
    } else if (listError && bots.length === 0) {
      const errBox = h('div', 'bots-empty-card is-error');
      errBox.append(svgIcon(doc, ICONS.alert, 'bots-empty-icon'), h('p', 'bots-empty-body', t(listError)));
      const retry = h('button', 'button button-secondary bots-btn-sm', t('retry'));
      retry.type = 'button';
      retry.setAttribute('data-focus-key', 'refresh-list');
      retry.addEventListener('click', () => {
        pendingFocusKey = 'refresh-list';
        void loadList(true);
      });
      errBox.append(retry);
      body.append(errBox);
    } else if (bots.length === 0) {
      const empty = h('div', 'bots-empty-card');
      const iconWrap = h('span', 'bots-empty-icon-wrap');
      iconWrap.setAttribute('aria-hidden', 'true');
      iconWrap.append(svgIcon(doc, ICONS.bot, 'bots-empty-icon'));
      empty.append(
        iconWrap,
        h('h3', 'bots-empty-title', t('emptyHeading')),
        h('p', 'bots-empty-body', t('emptyBody')),
      );
      const cta = h('button', 'button button-primary');
      cta.type = 'button';
      cta.append(svgIcon(doc, ICONS.plus, 'bots-btn-icon'), h('span', '', t('createFirstBtn')));
      cta.addEventListener('click', () => {
        createErrors = {};
        createMessage = { key: '', kind: '' };
        createUncertain = false;
        view = 'create';
        pendingFocusKey = 'create-username';
        render();
        root.querySelector('#bots-create-username')?.focus?.();
      });
      empty.append(cta);
      body.append(empty);
    } else {
      if (listError) {
        body.append(renderStatusBanner({ key: listError, kind: 'error' }));
      }
      const list = h('div', 'bots-card-list');
      for (const bot of bots) {
        const card = h('button', 'bots-item-card');
        card.type = 'button';
        card.setAttribute('aria-label', t('manageAria', { name: bot.displayName || bot.username }));
        if (bot.id) card.setAttribute('data-focus-key', `bot-${bot.id}`);
        const avatar = h('span', 'bots-item-avatar', botInitial(bot));
        avatar.setAttribute('aria-hidden', 'true');
        const info = h('span', 'bots-item-info');
        const titleRow = h('span', 'bots-item-title-row');
        titleRow.append(h('strong', 'bots-item-name', bot.displayName || bot.username));
        titleRow.append(h('span', 'bots-item-handle', `@${bot.username}`));
        const badges = h('span', 'bots-item-badges');
        badges.append(renderBotBadge(t(bot.enabled ? 'statusEnabled' : 'statusDisabled'), bot.enabled ? 'success' : 'muted'));
        badges.append(renderBotBadge(t(bot.credentialActive ? 'tokenActive' : 'tokenRevoked'), bot.credentialActive ? 'accent' : 'warn'));
        const mode = String(bot.delivery?.mode || 'POLLING').toUpperCase() === 'WEBHOOK' ? 'modeWebhook' : 'modePolling';
        badges.append(renderBotBadge(t(mode), 'neutral'));
        const cmdCount = Array.isArray(bot.commands) ? bot.commands.length : 0;
        badges.append(renderBotBadge(cmdCount > 0 ? t('commandCount', { count: cmdCount }) : t('commandCountZero'), 'neutral'));
        info.append(titleRow, badges);
        const chev = svgIcon(doc, ICONS.chevronRight, 'bots-item-chevron');
        card.append(avatar, info, chev);
        card.addEventListener('click', () => void openBotManage(bot.id));
        list.append(card);
      }
      body.append(list);

      if (nextCursor) {
        const more = h('button', 'button button-secondary bots-load-more', t('loadMore'));
        more.type = 'button';
        more.setAttribute('data-focus-key', 'load-more');
        more.disabled = listLoading;
        more.addEventListener('click', () => {
          pendingFocusKey = 'load-more';
          void loadList(false);
        });
        body.append(more);
      }
    }

    root.append(body);
  }

  function renderCreateView() {
    root.append(renderHeader(
      t('createTitle'),
      t('createSubtitle'),
      {
        showBack: true,
        onBack: () => {
          view = 'list';
          pendingConfirm = null;
          pendingFocusKey = 'create-open';
          render();
        },
      },
    ));

    const form = h('form', 'bots-body bots-form');
    form.noValidate = true;
    form.addEventListener('submit', (event) => void submitCreate(event));

    const banner = renderStatusBanner(createMessage);
    if (banner) form.append(banner);

    // Username
    const uGroup = h('div', 'bots-field');
    const uLabel = h('label', 'bots-label', t('fieldUsername'));
    uLabel.htmlFor = 'bots-create-username';
    const uWrap = h('div', 'bots-prefix-input');
    uWrap.append(h('span', 'bots-input-prefix', '@'));
    const uInput = h('input', 'text-input');
    uInput.id = 'bots-create-username';
    uInput.setAttribute('data-focus-key', 'create-username');
    uInput.type = 'text';
    uInput.maxLength = 32;
    uInput.autocomplete = 'off';
    uInput.spellcheck = false;
    uInput.placeholder = t('usernamePlaceholder');
    uInput.value = createForm.username;
    uInput.disabled = createPending || createUncertain;
    if (createErrors.username) uInput.setAttribute('aria-invalid', 'true');
    const uPreview = h('span', 'bots-helper', createForm.username.trim()
      ? t('usernamePreview', { value: createForm.username.trim() })
      : t('usernameHelper'));
    uInput.addEventListener('input', () => {
      createForm.username = uInput.value;
      if (createErrors.username) delete createErrors.username;
      uPreview.textContent = createForm.username.trim()
        ? t('usernamePreview', { value: createForm.username.trim() })
        : t('usernameHelper');
      uInput.removeAttribute('aria-invalid');
    });
    uWrap.append(uInput);
    uGroup.append(uLabel, uWrap, createErrors.username ? h('p', 'bots-field-error', t(createErrors.username)) : uPreview);
    if (createErrors.username) uGroup.append(h('p', 'bots-helper', t('usernameHelper')));
    form.append(uGroup);

    // Display name
    const nGroup = h('div', 'bots-field');
    const nLabelRow = h('div', 'bots-label-row');
    const nLabel = h('label', 'bots-label', t('fieldName'));
    nLabel.htmlFor = 'bots-create-name';
    const nCount = h('span', 'bots-counter', `${codePointCount(createForm.displayName)}/${MAX_DISPLAY_NAME_LENGTH}`);
    nLabelRow.append(nLabel, nCount);
    const nInput = h('input', 'text-input');
    nInput.id = 'bots-create-name';
    nInput.setAttribute('data-focus-key', 'create-name');
    nInput.type = 'text';
    nInput.maxLength = 80;
    nInput.placeholder = t('namePlaceholder');
    nInput.value = createForm.displayName;
    nInput.disabled = createPending || createUncertain;
    if (createErrors.displayName) nInput.setAttribute('aria-invalid', 'true');
    nInput.addEventListener('input', () => {
      createForm.displayName = nInput.value;
      nCount.textContent = `${codePointCount(createForm.displayName)}/${MAX_DISPLAY_NAME_LENGTH}`;
      if (createErrors.displayName) {
        delete createErrors.displayName;
        nInput.removeAttribute('aria-invalid');
      }
    });
    nGroup.append(nLabelRow, nInput);
    if (createErrors.displayName) nGroup.append(h('p', 'bots-field-error', t(createErrors.displayName)));
    form.append(nGroup);

    // Description
    const dGroup = h('div', 'bots-field');
    const dLabelRow = h('div', 'bots-label-row');
    const dLabel = h('label', 'bots-label', t('fieldDescription'));
    dLabel.htmlFor = 'bots-create-description';
    const dCount = h('span', 'bots-counter', `${codePointCount(createForm.description)}/${MAX_DESCRIPTION_LENGTH}`);
    dLabelRow.append(dLabel, dCount);
    const dInput = h('textarea', 'text-input bots-textarea');
    dInput.id = 'bots-create-description';
    dInput.setAttribute('data-focus-key', 'create-description');
    dInput.rows = 3;
    dInput.maxLength = 600;
    dInput.placeholder = t('descriptionPlaceholder');
    dInput.value = createForm.description;
    dInput.disabled = createPending || createUncertain;
    if (createErrors.description) dInput.setAttribute('aria-invalid', 'true');
    dInput.addEventListener('input', () => {
      createForm.description = dInput.value;
      dCount.textContent = `${codePointCount(createForm.description)}/${MAX_DESCRIPTION_LENGTH}`;
      if (createErrors.description) {
        delete createErrors.description;
        dInput.removeAttribute('aria-invalid');
      }
    });
    dGroup.append(dLabelRow, dInput);
    if (createErrors.description) dGroup.append(h('p', 'bots-field-error', t(createErrors.description)));
    form.append(dGroup);

    const footer = h('div', 'bots-form-actions');
    if (createUncertain) {
      const checkBtn = h('button', 'button button-secondary', t('refresh'));
      checkBtn.type = 'button';
      checkBtn.setAttribute('data-focus-key', 'create-check');
      checkBtn.addEventListener('click', () => {
        createUncertain = false;
        createMessage = { key: '', kind: '' };
        view = 'list';
        pendingFocusKey = 'refresh-list';
        void loadList(true);
      });
      footer.append(checkBtn);
    } else {
      const cancel = h('button', 'button button-secondary', t('cancelAction'));
      cancel.type = 'button';
      cancel.disabled = createPending;
      cancel.addEventListener('click', () => {
        view = 'list';
        pendingFocusKey = 'create-open';
        render();
      });
      const submit = h('button', 'button button-primary', t(createPending ? 'creating' : 'createSubmit'));
      submit.type = 'submit';
      submit.id = 'bots-create-submit';
      submit.setAttribute('data-focus-key', 'create-submit');
      submit.disabled = createPending;
      footer.append(cancel, submit);
    }
    form.append(footer);
    root.append(form);
  }

  function renderProfileTab(container) {
    const bot = selectedBot;
    if (!bot || !profileDraft) return;
    const form = h('form', 'bots-form');
    form.noValidate = true;
    form.addEventListener('submit', (event) => void submitProfile(event));

    // Name
    const nGroup = h('div', 'bots-field');
    const nLabelRow = h('div', 'bots-label-row');
    const nLabel = h('label', 'bots-label', t('fieldName'));
    nLabel.htmlFor = 'bots-edit-name';
    const nCount = h('span', 'bots-counter', `${codePointCount(profileDraft.displayName)}/${MAX_DISPLAY_NAME_LENGTH}`);
    nLabelRow.append(nLabel, nCount);
    const nInput = h('input', 'text-input');
    nInput.id = 'bots-edit-name';
    nInput.type = 'text';
    nInput.maxLength = 80;
    nInput.value = profileDraft.displayName;
    nInput.disabled = mutationPending;
    nInput.addEventListener('input', () => {
      profileDraft.displayName = nInput.value;
      profileDirty = true;
      nCount.textContent = `${codePointCount(profileDraft.displayName)}/${MAX_DISPLAY_NAME_LENGTH}`;
    });
    nGroup.append(nLabelRow, nInput);
    if (profileErrors.displayName) nGroup.append(h('p', 'bots-field-error', t(profileErrors.displayName)));
    form.append(nGroup);

    // Description
    const dGroup = h('div', 'bots-field');
    const dLabelRow = h('div', 'bots-label-row');
    const dLabel = h('label', 'bots-label', t('fieldDescription'));
    dLabel.htmlFor = 'bots-edit-description';
    const dCount = h('span', 'bots-counter', `${codePointCount(profileDraft.description)}/${MAX_DESCRIPTION_LENGTH}`);
    dLabelRow.append(dLabel, dCount);
    const dInput = h('textarea', 'text-input bots-textarea');
    dInput.id = 'bots-edit-description';
    dInput.rows = 3;
    dInput.maxLength = 600;
    dInput.value = profileDraft.description;
    dInput.disabled = mutationPending;
    dInput.addEventListener('input', () => {
      profileDraft.description = dInput.value;
      profileDirty = true;
      dCount.textContent = `${codePointCount(profileDraft.description)}/${MAX_DESCRIPTION_LENGTH}`;
    });
    dGroup.append(dLabelRow, dInput);
    if (profileErrors.description) dGroup.append(h('p', 'bots-field-error', t(profileErrors.description)));
    form.append(dGroup);

    // Enabled switch
    const switchRow = h('label', 'bots-switch-row');
    const switchText = h('span', 'bots-switch-copy');
    switchText.append(h('strong', '', t('fieldEnabled')), h('small', '', t('enabledHelper')));
    const toggle = h('input', 'bots-switch');
    toggle.type = 'checkbox';
    toggle.checked = Boolean(profileDraft.enabled);
    toggle.disabled = mutationPending;
    toggle.addEventListener('change', () => {
      profileDraft.enabled = toggle.checked;
      profileDirty = true;
    });
    switchRow.append(switchText, toggle);
    form.append(switchRow);

    const saveRow = h('div', 'bots-form-actions');
    const saveBtn = h('button', 'button button-primary bots-btn-sm', t(mutationPending ? 'saving' : 'saveProfile'));
    saveBtn.type = 'submit';
    saveBtn.setAttribute('data-focus-key', 'profile-save');
    saveBtn.disabled = mutationPending;
    saveRow.append(saveBtn);
    form.append(saveRow);
    container.append(form);

    // Token management card
    const tokenCard = h('section', 'bots-section-card');
    const tokenHead = h('div', 'bots-section-head');
    tokenHead.append(svgIcon(doc, ICONS.key, 'bots-icon'), h('strong', '', t('tokenSection')));
    tokenHead.append(renderBotBadge(t(bot.credentialActive ? 'tokenActive' : 'tokenRevoked'), bot.credentialActive ? 'accent' : 'warn'));
    tokenCard.append(tokenHead);
    tokenCard.append(h('p', 'bots-helper', t('tokenGeneration', { gen: bot.credentialGeneration ?? 0 })));
    const tokenActions = h('div', 'bots-inline-actions');
    const rotateBtn = h('button', 'button button-secondary bots-btn-sm', t('tokenRotate'));
    rotateBtn.type = 'button';
    rotateBtn.setAttribute('data-focus-key', 'rotate-token');
    rotateBtn.disabled = mutationPending || rotateUncertain;
    rotateBtn.addEventListener('click', () => {
      pendingConfirm = { type: 'rotate', returnKey: 'rotate-token' };
      pendingFocusKey = 'confirm-cancel';
      render();
    });
    tokenActions.append(rotateBtn);
    if (bot.credentialActive) {
      const revokeBtn = h('button', 'button bots-btn-sm bots-btn-danger-outline', t('tokenRevoke'));
      revokeBtn.type = 'button';
      revokeBtn.setAttribute('data-focus-key', 'revoke-token');
      revokeBtn.disabled = mutationPending;
      revokeBtn.addEventListener('click', () => {
        pendingConfirm = { type: 'revoke', returnKey: 'revoke-token' };
        pendingFocusKey = 'confirm-cancel';
        render();
      });
      tokenActions.append(revokeBtn);
    }
    if (rotateUncertain) {
      const refreshBot = h('button', 'button button-secondary bots-btn-sm', t('refresh'));
      refreshBot.type = 'button';
      refreshBot.setAttribute('data-focus-key', 'refresh-bot');
      refreshBot.addEventListener('click', () => void openBotManage(bot.id));
      tokenActions.append(refreshBot);
    }
    tokenCard.append(tokenActions);
    container.append(tokenCard);

    // Danger zone
    const dangerCard = h('section', 'bots-section-card is-danger');
    dangerCard.append(h('strong', 'bots-danger-title', t('dangerTitle')));
    dangerCard.append(h('p', 'bots-helper', t('dangerBody')));
    const deleteBtn = h('button', 'button bots-btn-sm bots-btn-danger');
    deleteBtn.type = 'button';
    deleteBtn.setAttribute('data-focus-key', 'delete-bot');
    deleteBtn.disabled = mutationPending;
    deleteBtn.append(svgIcon(doc, ICONS.trash, 'bots-btn-icon'), h('span', '', t('deleteBot')));
    deleteBtn.addEventListener('click', () => {
      pendingConfirm = { type: 'delete', returnKey: 'delete-bot' };
      pendingFocusKey = 'confirm-cancel';
      render();
    });
    dangerCard.append(deleteBtn);
    container.append(dangerCard);
  }

  function renderCommandsTab(container) {
    const form = h('form', 'bots-form');
    form.noValidate = true;
    form.addEventListener('submit', (event) => void submitCommands(event));

    const top = h('div', 'bots-list-meta');
    top.append(renderBotBadge(t('commandsCountLabel', { count: commandsDraft.length, limit: MAX_COMMANDS }), 'accent'));
    const addBtn = h('button', 'button button-secondary bots-btn-sm');
    addBtn.type = 'button';
    addBtn.setAttribute('data-focus-key', 'command-add');
    addBtn.disabled = mutationPending || commandsDraft.length >= MAX_COMMANDS;
    addBtn.append(svgIcon(doc, ICONS.plus, 'bots-btn-icon'), h('span', '', t('commandAdd')));
    addBtn.addEventListener('click', () => {
      commandsDraft = [...commandsDraft, { command: '', description: '', usageSuffix: '' }];
      commandsDirty = true;
      pendingFocusKey = 'command-add';
      render();
      const inputs = root.querySelectorAll('.bots-cmd-name-input');
      inputs[inputs.length - 1]?.focus?.();
    });
    top.append(addBtn);
    form.append(top);
    form.append(h('p', 'bots-helper', t('commandsIntro')));

    if (lastRemovedCommand) {
      const undoBar = h('div', 'bots-undo-bar');
      undoBar.append(h('span', '', t('commandRemovedNotice', { cmd: lastRemovedCommand.row.command || '?' })));
      const undoBtn = h('button', 'bots-link-btn', t('commandRestore'));
      undoBtn.type = 'button';
      undoBtn.addEventListener('click', () => {
        const next = [...commandsDraft];
        next.splice(Math.min(lastRemovedCommand.index, next.length), 0, lastRemovedCommand.row);
        commandsDraft = next;
        commandsDirty = true;
        lastRemovedCommand = null;
        pendingFocusKey = 'command-add';
        render();
      });
      undoBar.append(undoBtn);
      form.append(undoBar);
    }

    if (commandsLimitError) {
      form.append(h('p', 'bots-field-error', t('errCommandLimit')));
    }

    if (commandsDraft.length === 0) {
      form.append(h('p', 'bots-commands-empty', t('commandsEmpty')));
    } else {
      const list = h('div', 'bots-cmd-list');
      commandsDraft.forEach((row, idx) => {
        const rowErr = commandsErrors[idx] || {};
        const card = h('div', 'bots-cmd-card');
        const head = h('div', 'bots-cmd-head');
        const cmdWrap = h('div', 'bots-prefix-input');
        cmdWrap.append(h('span', 'bots-input-prefix', '/'));
        const cmdInput = h('input', 'text-input bots-cmd-name-input');
        cmdInput.type = 'text';
        cmdInput.maxLength = 32;
        cmdInput.autocomplete = 'off';
        cmdInput.spellcheck = false;
        cmdInput.placeholder = t('commandFieldNamePlaceholder');
        cmdInput.value = row.command;
        cmdInput.disabled = mutationPending;
        cmdInput.setAttribute('aria-label', `${t('commandFieldName')} ${idx + 1}`);
        if (rowErr.command) cmdInput.setAttribute('aria-invalid', 'true');
        cmdInput.addEventListener('input', () => {
          row.command = cmdInput.value;
          commandsDirty = true;
        });
        cmdWrap.append(cmdInput);

        const removeBtn = h('button', 'bots-icon-btn is-danger');
        removeBtn.type = 'button';
        removeBtn.disabled = mutationPending;
        removeBtn.setAttribute('aria-label', t('commandRemove'));
        removeBtn.append(svgIcon(doc, ICONS.trash));
        removeBtn.addEventListener('click', () => {
          lastRemovedCommand = { row: { ...row }, index: idx };
          commandsDraft = commandsDraft.filter((_, i) => i !== idx);
          commandsErrors = [];
          commandsDirty = true;
          pendingFocusKey = 'command-add';
          render();
        });
        head.append(cmdWrap, removeBtn);
        card.append(head);
        if (rowErr.command) card.append(h('p', 'bots-field-error', t(rowErr.command)));

        const descInput = h('input', 'text-input');
        descInput.type = 'text';
        descInput.maxLength = 280;
        descInput.placeholder = t('commandFieldDescPlaceholder');
        descInput.value = row.description;
        descInput.disabled = mutationPending;
        descInput.setAttribute('aria-label', `${t('commandFieldDesc')} ${idx + 1}`);
        if (rowErr.description) descInput.setAttribute('aria-invalid', 'true');
        descInput.addEventListener('input', () => {
          row.description = descInput.value;
          commandsDirty = true;
        });
        card.append(descInput);
        if (rowErr.description) card.append(h('p', 'bots-field-error', t(rowErr.description)));

        const suffixInput = h('input', 'text-input');
        suffixInput.type = 'text';
        suffixInput.maxLength = 150;
        suffixInput.placeholder = t('commandFieldSuffixPlaceholder');
        suffixInput.value = row.usageSuffix;
        suffixInput.disabled = mutationPending;
        suffixInput.setAttribute('aria-label', `${t('commandFieldSuffix')} ${idx + 1}`);
        if (rowErr.usageSuffix) suffixInput.setAttribute('aria-invalid', 'true');
        suffixInput.addEventListener('input', () => {
          row.usageSuffix = suffixInput.value;
          commandsDirty = true;
        });
        card.append(suffixInput);
        if (rowErr.usageSuffix) card.append(h('p', 'bots-field-error', t(rowErr.usageSuffix)));

        list.append(card);
      });
      form.append(list);
    }

    form.append(h('p', 'bots-helper', t('commandHelper')));
    const actions = h('div', 'bots-form-actions');
    const saveBtn = h('button', 'button button-primary bots-btn-sm', t(mutationPending ? 'saving' : 'saveCommands'));
    saveBtn.type = 'submit';
    saveBtn.setAttribute('data-focus-key', 'commands-save');
    saveBtn.disabled = mutationPending;
    actions.append(saveBtn);
    form.append(actions);
    container.append(form);
  }

  function renderDeliveryTab(container) {
    const info = deliveryData || selectedBot?.delivery || { mode: 'POLLING', secretConfigured: false, pendingUpdateCount: 0, inFlightCount: 0 };
    const isWebhook = String(info.mode || 'POLLING').toUpperCase() === 'WEBHOOK';
    const secretConfigured = Boolean(info.secretConfigured);
    // First-time webhook setup requires a secret, so KEEP/CLEAR are only offered
    // when one is already configured (the server rejects them otherwise).
    const secretAction = secretConfigured ? deliveryDraft.secretAction : 'REPLACE';

    const statusCard = h('section', 'bots-section-card');
    const statusHead = h('div', 'bots-section-head');
    statusHead.append(h('strong', '', t('deliveryStatusTitle')));
    const refreshBtn = h('button', 'bots-link-btn');
    refreshBtn.type = 'button';
    refreshBtn.setAttribute('data-focus-key', 'refresh-delivery');
    refreshBtn.disabled = deliveryLoading;
    refreshBtn.append(svgIcon(doc, ICONS.refresh, 'bots-btn-icon'), h('span', '', t('refresh')));
    refreshBtn.addEventListener('click', () => {
      pendingFocusKey = 'refresh-delivery';
      void refreshDelivery();
    });
    statusHead.append(refreshBtn);
    statusCard.append(statusHead);

    const grid = h('dl', 'bots-stat-grid');
    const stats = [
      ['deliveryMode', t(isWebhook ? 'modeWebhook' : 'modePolling')],
      ['deliveryPending', String(info.pendingUpdateCount ?? 0)],
      ['deliveryInFlight', String(info.inFlightCount ?? 0)],
      ['deliverySecret', t(info.secretConfigured ? 'deliverySecretConfigured' : 'deliverySecretNone')],
      ['deliveryLastSuccess', formatTimestamp(info.lastSuccessAt)],
      ['deliveryLastError', info.lastErrorAt ? `${formatTimestamp(info.lastErrorAt)}${info.lastErrorCode ? ` (${info.lastErrorCode})` : ''}` : t('deliveryNotYet')],
      ['deliveryNextRetry', formatTimestamp(info.nextRetryAt)],
    ];
    for (const [labelKey, val] of stats) {
      const item = h('div', 'bots-stat-item');
      item.append(h('dt', '', t(labelKey)), h('dd', '', val));
      grid.append(item);
    }
    statusCard.append(grid);
    container.append(statusCard);

    const form = h('form', 'bots-form');
    form.noValidate = true;
    form.addEventListener('submit', (event) => void submitWebhook(event));

    const urlGroup = h('div', 'bots-field');
    const urlLabel = h('label', 'bots-label', t('deliveryWebhookUrlLabel'));
    urlLabel.htmlFor = 'bots-webhook-url';
    const urlInput = h('input', 'text-input');
    urlInput.id = 'bots-webhook-url';
    urlInput.setAttribute('data-focus-key', 'webhook-url');
    urlInput.type = 'url';
    urlInput.autocomplete = 'off';
    urlInput.placeholder = t('deliveryWebhookUrlPlaceholder');
    urlInput.value = deliveryDraft.url;
    urlInput.disabled = mutationPending;
    if (deliveryErrors.url) urlInput.setAttribute('aria-invalid', 'true');
    urlInput.addEventListener('input', () => {
      deliveryDraft.url = urlInput.value;
      deliveryDirty = true;
    });
    urlGroup.append(urlLabel, urlInput, h('p', 'bots-helper', t('deliveryWebhookUrlHelper')));
    if (deliveryErrors.url) urlGroup.append(h('p', 'bots-field-error', t(deliveryErrors.url)));
    form.append(urlGroup);

    const fs = h('fieldset', 'bots-fieldset');
    fs.append(h('legend', 'bots-label', t('deliverySecretActionLabel')));
    const options = h('div', 'bots-radio-row');
    const choices = secretConfigured
      ? [['KEEP', 'deliverySecretKeep'], ['REPLACE', 'deliverySecretReplace'], ['CLEAR', 'deliverySecretClear']]
      : [['REPLACE', 'deliverySecretReplace']];
    for (const [value, key] of choices) {
      const lbl = h('label', `bots-radio-pill ${secretAction === value ? 'is-active' : ''}`);
      const radio = h('input');
      radio.type = 'radio';
      radio.name = 'bots-secret-action';
      radio.value = value;
      radio.setAttribute('data-focus-key', `secret-${value}`);
      radio.checked = secretAction === value;
      radio.disabled = mutationPending;
      radio.addEventListener('change', () => {
        if (!radio.checked) return;
        deliveryDraft.secretAction = value;
        deliveryDirty = true;
        if (value !== 'REPLACE') deliveryDraft.secretToken = '';
        render();
      });
      lbl.append(radio, h('span', '', t(key)));
      options.append(lbl);
    }
    fs.append(options);
    form.append(fs);

    if (secretAction === 'REPLACE') {
      const sGroup = h('div', 'bots-field');
      const sLabel = h('label', 'bots-label', t('deliverySecretInputLabel'));
      sLabel.htmlFor = 'bots-webhook-secret';
      const sInput = h('input', 'text-input');
      sInput.id = 'bots-webhook-secret';
      sInput.setAttribute('data-focus-key', 'webhook-secret');
      sInput.type = 'password';
      sInput.autocomplete = 'new-password';
      sInput.spellcheck = false;
      sInput.maxLength = 256;
      sInput.setAttribute('data-secret-input', 'true');
      sInput.placeholder = t('deliverySecretInputPlaceholder');
      sInput.value = deliveryDraft.secretToken;
      sInput.disabled = mutationPending;
      if (deliveryErrors.secretToken) sInput.setAttribute('aria-invalid', 'true');
      sInput.addEventListener('input', () => {
        deliveryDraft.secretToken = sInput.value;
        deliveryDirty = true;
      });
      sGroup.append(sLabel, sInput);
      if (deliveryErrors.secretToken) sGroup.append(h('p', 'bots-field-error', t(deliveryErrors.secretToken)));
      form.append(sGroup);
    }

    const dropRow = h('label', 'bots-check-row');
    const dropCheck = h('input');
    dropCheck.type = 'checkbox';
    dropCheck.checked = Boolean(deliveryDraft.dropPendingUpdates);
    dropCheck.disabled = mutationPending;
    dropCheck.addEventListener('change', () => {
      deliveryDraft.dropPendingUpdates = dropCheck.checked;
      deliveryDirty = true;
    });
    dropRow.append(dropCheck, h('span', '', t('deliveryDropPending')));
    form.append(dropRow);

    const actions = h('div', 'bots-form-actions');
    if (isWebhook) {
      const removeBtn = h('button', 'button bots-btn-sm bots-btn-danger-outline', t('deliveryRemoveWebhook'));
      removeBtn.type = 'button';
      removeBtn.setAttribute('data-focus-key', 'remove-webhook');
      removeBtn.disabled = mutationPending;
      removeBtn.addEventListener('click', () => {
        pendingConfirm = { type: 'removeWebhook', returnKey: 'remove-webhook' };
        pendingFocusKey = 'confirm-cancel';
        render();
      });
      actions.append(removeBtn);
    }
    const saveBtn = h('button', 'button button-primary bots-btn-sm', t(mutationPending ? 'saving' : 'deliverySaveWebhook'));
    saveBtn.type = 'submit';
    saveBtn.setAttribute('data-focus-key', 'save-webhook');
    saveBtn.disabled = mutationPending;
    actions.append(saveBtn);
    form.append(actions);
    container.append(form);
  }

  function renderManageView() {
    const bot = selectedBot;
    root.append(renderHeader(
      bot?.displayName || t('dialogTitle'),
      bot?.username ? `@${bot.username}` : t('loadingDetail'),
      {
        showBack: true,
        onBack: () => {
          clearSecrets();
          pendingConfirm = null;
          rotateUncertain = false;
          view = 'list';
          pendingFocusKey = bot?.id ? `bot-${bot.id}` : 'close';
          render();
        },
      },
    ));

    const body = h('div', 'bots-body');
    const banner = renderStatusBanner(manageMessage);
    if (banner) body.append(banner);
    const receiptCard = renderTokenReceiptCard();
    if (receiptCard) body.append(receiptCard);
    const confirmCard = renderConfirmPanel();
    if (confirmCard) body.append(confirmCard);

    if (detailLoading && !bot) {
      const loading = h('p', 'bots-helper', t('loadingDetail'));
      loading.setAttribute('role', 'status');
      body.append(loading);
      root.append(body);
      return;
    }
    if (detailError && !bot) {
      const errBox = h('div', 'bots-empty-card is-error');
      errBox.append(svgIcon(doc, ICONS.alert, 'bots-empty-icon'), h('p', 'bots-empty-body', t(detailError)));
      body.append(errBox);
      root.append(body);
      return;
    }

    const tabs = h('div', 'bots-tabs');
    tabs.setAttribute('role', 'tablist');
    tabs.setAttribute('aria-label', t('tabsLabel'));
    const tabItems = [
      ['profile', 'tabProfile'],
      ['commands', 'tabCommands'],
      ['delivery', 'tabDelivery'],
    ];
    tabItems.forEach(([tabId, labelKey], index) => {
      const btn = h('button', `bots-tab ${activeTab === tabId ? 'is-active' : ''}`, t(labelKey));
      btn.type = 'button';
      btn.setAttribute('role', 'tab');
      btn.setAttribute('data-focus-key', `tab-${tabId}`);
      btn.setAttribute('aria-selected', String(activeTab === tabId));
      btn.tabIndex = activeTab === tabId ? 0 : -1;
      btn.addEventListener('click', () => {
        if (activeTab === tabId) return;
        if (activeTab === 'delivery') deliveryDraft.secretToken = '';
        pendingConfirm = null;
        activeTab = tabId;
        pendingFocusKey = `tab-${tabId}`;
        render();
        if (tabId === 'delivery' && selectedBot) void refreshDelivery();
      });
      btn.addEventListener('keydown', (event) => {
        if (!['ArrowRight', 'ArrowLeft', 'Home', 'End'].includes(event.key)) return;
        event.preventDefault();
        const delta = event.key === 'ArrowRight' ? 1 : -1;
        const nextIdx = event.key === 'Home' ? 0
          : event.key === 'End' ? tabItems.length - 1
            : (index + delta + tabItems.length) % tabItems.length;
        const nextId = tabItems[nextIdx][0];
        if (nextId === activeTab) return;
        if (activeTab === 'delivery') deliveryDraft.secretToken = '';
        pendingConfirm = null;
        activeTab = nextId;
        pendingFocusKey = `tab-${nextId}`;
        render();
        if (nextId === 'delivery' && selectedBot) void refreshDelivery();
        root.querySelectorAll('[role="tab"]')[nextIdx]?.focus?.();
      });
      tabs.append(btn);
    });
    body.append(tabs);

    const panel = h('div', 'bots-tab-panel');
    panel.setAttribute('role', 'tabpanel');
    if (activeTab === 'profile') renderProfileTab(panel);
    else if (activeTab === 'commands') renderCommandsTab(panel);
    else renderDeliveryTab(panel);
    body.append(panel);

    root.append(body);
  }

  function render() {
    // Rebuilding the dialog must not drop keyboard focus to <body>: remember
    // the focused control's stable key (or an explicit post-action target)
    // and move focus to its replacement.
    const active = doc.activeElement;
    const activeKey = active && root.contains?.(active) ? active.getAttribute?.('data-focus-key') : null;
    const wantedKey = pendingFocusKey || activeKey;
    pendingFocusKey = null;
    root.replaceChildren();
    if (view === 'create') renderCreateView();
    else if (view === 'manage') renderManageView();
    else renderListView();
    if (wantedKey) {
      const target = root.querySelector?.(`[data-focus-key="${wantedKey}"]`);
      if (target && !target.disabled && typeof target.focus === 'function') target.focus();
    }
  }

  function openDialog(trigger = null, { initialView = 'list' } = {}) {
    if (!user) return;
    returnFocus = trigger || doc.activeElement || null;
    clearSecrets();
    pendingConfirm = null;
    pendingFocusKey = null;
    view = initialView === 'create' ? 'create' : 'list';
    render();
    if (!dialog.open && typeof dialog.showModal === 'function') {
      dialog.showModal();
    } else if (!dialog.open) {
      dialog.open = true;
    }
    if (view === 'create') root.querySelector('#bots-create-username')?.focus?.();
    if (view === 'list') void loadList(true);
  }

  function closeDialog() {
    clearSecrets();
    pendingConfirm = null;
    pendingFocusKey = null;
    if (dialog.open) {
      if (typeof dialog.close === 'function') dialog.close();
      else dialog.open = false;
    }
    const target = returnFocus;
    returnFocus = null;
    target?.focus?.({ preventScroll: true });
  }

  function setSignedIn(nextUser) {
    const nextId = nextUser?.id || nextUser?.userId || null;
    const prevId = user?.id || user?.userId || null;
    if (prevId !== nextId) {
      sessionEpoch += 1;
      resetAllState();
      if (dialog.open) closeDialog();
    }
    user = nextUser || null;
  }

  function clear() {
    sessionEpoch += 1;
    user = null;
    resetAllState();
    if (dialog.open) {
      if (typeof dialog.close === 'function') dialog.close();
      else dialog.open = false;
    }
  }

  function applyLanguage(nextLang) {
    lang = nextLang === 'en' ? 'en' : 'vi';
    if (dialog.open) render();
  }

  dialog.addEventListener('cancel', (event) => {
    event.preventDefault();
    if (pendingConfirm) {
      pendingConfirm = null;
      render();
      return;
    }
    closeDialog();
  });

  dialog.addEventListener('click', (event) => {
    if (event.target === dialog) {
      if (pendingConfirm) {
        pendingConfirm = null;
        render();
        return;
      }
      closeDialog();
    }
  });

  return {
    setSignedIn,
    clear,
    openDialog,
    closeDialog,
    applyLanguage,
  };
}
