import { resolveCopy } from './i18n/registry.js';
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
    quotaReachedHelper: 'Đã đạt giới hạn {limit} bot. Xóa bớt một bot để tạo bot mới.',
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
    deliveryIssueBadge: 'Lỗi gửi',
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
    deliverySecretClear: 'Xóa secret (tạm dừng)',
    deliverySecretInputLabel: 'Webhook secret mới',
    deliverySecretInputPlaceholder: '1–256 ký tự: chữ, số, _ hoặc -',
    deliveryDropPending: 'Bỏ qua các cập nhật đang chờ',
    deliverySaveWebhook: 'Lưu webhook',
    deliveryRemoveWebhook: 'Gỡ webhook (về Polling)',
    deliveryTestWebhook: 'Kiểm tra webhook',
    deliveryTestingWebhook: 'Đang kiểm tra…',
    deliveryTestOk: 'Kết nối thành công (HTTP {status} · {ms} ms)',
    deliveryTestFail: 'Không thể kết nối tới webhook ({detail})',
    deliveryTestFailStatus: 'HTTP {status} · {detail} · {ms} ms',
    deliveryTestNote: 'Gửi sự kiện ping có chữ ký HMAC-SHA256 mà không ảnh hưởng hàng đợi hay trạng thái giao tin.',
    deliveryGeneration: 'Thế hệ cấu hình',
    deliveryPausedNoSecret: 'Webhook đang tạm dừng vì chưa có secret. Hãy đặt secret mới để tiếp tục nhận cập nhật, hoặc chuyển về Polling. Các cập nhật đang chờ vẫn được giữ lại.',
    deliverySaved: 'Đã lưu cấu hình nhận lệnh.',
    deliveryClearSecretConfirmTitle: 'Xóa webhook secret và tạm dừng?',
    deliveryClearSecretConfirmBody: 'Bot vẫn ở chế độ Webhook nhưng hệ thống sẽ ngừng gửi yêu cầu (fail-closed) và giữ nguyên các cập nhật đang chờ cho đến khi bạn đặt secret mới hoặc chuyển về Polling.',
    deliveryDropPendingConfirmTitle: 'Bỏ qua cập nhật đang chờ?',
    deliveryDropPendingConfirmBody: 'Các cập nhật chưa giao sẽ bị xóa và không thể khôi phục.',
    deliveryRemoveWebhookConfirmTitle: 'Gỡ webhook và quay về Polling?',
    deliveryRemoveWebhookConfirmBody: 'Bot sẽ chuyển sang chế độ Polling và ngừng nhận yêu cầu đẩy qua HTTPS.',
    deliveryRemoveWebhookDropConfirmBody: 'Bot sẽ chuyển sang chế độ Polling, ngừng nhận yêu cầu đẩy qua HTTPS và XÓA toàn bộ cập nhật đang chờ.',
    botDeletedSuccess: 'Đã xóa bot thành công.',
    adminDisabledBanner: 'Bot đã bị quản trị viên tạm khóa và không thể tự bật lại.',
    adminDisabledReason: 'Lý do: {reason}',
    errValidation: 'Vui lòng kiểm tra lại các trường được đánh dấu.',
    errUsername: 'Tên người dùng phải dài 5–32 ký tự, chỉ gồm a–z, 0–9, _, bắt đầu bằng chữ cái và kết thúc bằng "bot".',
    errName: 'Tên bot phải từ 1 đến 60 ký tự và không chỉ gồm khoảng trắng.',
    errDescription: 'Mô tả tối đa 512 ký tự.',
    errUsernameTaken: 'Tên người dùng này đã được dùng. Hãy chọn tên khác.',
    errQuota: 'Bạn đã đạt giới hạn tối đa 20 bot cho mỗi tài khoản.',
    errCommandName: 'Dùng 1–32 ký tự: chữ thường, số, dấu gạch dưới (không có /).',
    errCommandDuplicate: 'Tên lệnh không được trùng nhau.',
    errCommandDesc: 'Mô tả lệnh phải từ 1 đến 256 ký tự.',
    errCommandSuffix: 'Tham số gợi ý tối đa 128 ký tự.',
    errCommandLimit: 'Tối đa 100 lệnh cho mỗi bot.',
    errWebhookUrl: 'Webhook URL phải là địa chỉ HTTPS công khai hợp lệ (cổng 443/8443, không query/fragment/IP).',
    errWebhookUrlTooLong: 'Webhook URL tối đa 2048 ký tự.',
    errWebhookUrlScheme: 'Webhook URL bắt buộc dùng giao thức HTTPS.',
    errWebhookUrlUserinfo: 'Webhook URL không được chứa tên đăng nhập hoặc mật khẩu.',
    errWebhookUrlQuery: 'Webhook URL không được chứa tham số query (?...).',
    errWebhookUrlFragment: 'Webhook URL không được chứa dấu #fragment.',
    errWebhookUrlPort: 'Chỉ cho phép cổng 443 hoặc 8443 cho webhook URL.',
    errWebhookUrlPrivate: 'Webhook URL phải trỏ tới tên miền công khai (không dùng IP, localhost hoặc mạng nội bộ).',
    errWebhookDns: 'Không phân giải được DNS cho tên miền webhook.',
    errWebhookSecret: 'Secret chỉ gồm 1–256 ký tự: chữ cái, số, "_" hoặc "-".',
    errWebhookConflict: 'Cấu hình nhận lệnh đã thay đổi. Hãy làm mới trạng thái rồi thử lại.',
    errWebhookKeyMissing: 'Máy chủ chưa cấu hình khóa mã hóa webhook. Bạn vẫn có thể dùng chế độ Polling.',
    errWebhookUnavailable: 'Dịch vụ cấu hình webhook tạm thời không khả dụng. Vui lòng thử lại sau.',
    errRateLimited: 'Bạn thao tác quá nhanh. Vui lòng chờ một lát rồi thử lại.',
    errPayloadTooLarge: 'Dữ liệu gửi lên vượt quá dung lượng cho phép.',
    errIdempotencyConflict: 'Khóa yêu cầu bị xung đột. Hãy làm mới trang và thử lại.',
    errTokenAlreadyIssued: 'Token cho yêu cầu này đã được cấp trước đó và không thể hiển thị lại. Hãy vào Hồ sơ để đổi token mới.',
    errBotUnavailable: 'Bot này hiện không khả dụng hoặc đã bị tạm khóa bởi quản trị viên.',
    errSaveFailed: 'Không lưu được thay đổi. Kiểm tra kết nối rồi thử lại.',
    errCreateUncertain: 'Yêu cầu có thể đã hoàn tất nhưng chưa nhận được phản hồi token. Hãy làm mới danh sách để kiểm tra — nếu bot đã được tạo, hãy vào Hồ sơ để đổi token mới.',
    errRotateUncertain: 'Yêu cầu đổi token có thể đã hoàn tất nhưng chưa nhận được token mới. Hãy làm mới thông tin bot rồi thử lại nếu cần.',
    errTokenLost: 'Token này không thể hiển thị lại. Hãy đổi token để tạo mã mới.',
    lastErrDns: 'Không phân giải được tên miền (DNS)',
    lastErrTls: 'Lỗi xác thực chứng chỉ TLS/SSL',
    lastErrTimeout: 'Hết thời gian phản hồi từ máy chủ bot',
    lastErrRedirect: 'Máy chủ bot chuyển hướng (redirect không được phép)',
    lastErrRateLimit: 'Máy chủ bot trả về 429 (giới hạn tốc độ)',
    lastErrNonPublic: 'Tên miền trỏ về địa chỉ IP không công khai',
    lastErrHttp: 'Máy chủ bot trả về lỗi HTTP không phải 2xx',
    lastErrSecret: 'Không giải mã được webhook secret trên máy chủ',
    lastErrConnect: 'Không thể kết nối TCP tới máy chủ bot',
    lastErrUnknown: 'Lỗi gửi webhook không xác định',
  },
  en: {
    dialogTitle: 'My bots',
    dialogSubtitle: 'Create bots, manage tokens, slash commands, and webhooks.',
    quota: '{count} / {limit} bots',
    quotaReachedHelper: 'You have reached the {limit}-bot limit. Delete a bot to create a new one.',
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
    deliveryIssueBadge: 'Delivery issue',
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
    deliverySecretClear: 'Clear secret (pause)',
    deliverySecretInputLabel: 'New webhook secret',
    deliverySecretInputPlaceholder: '1–256 chars: letters, digits, _ or -',
    deliveryDropPending: 'Drop pending updates',
    deliverySaveWebhook: 'Save webhook',
    deliveryRemoveWebhook: 'Remove webhook (use Polling)',
    deliveryTestWebhook: 'Test webhook',
    deliveryTestingWebhook: 'Testing…',
    deliveryTestOk: 'Reachable (HTTP {status} · {ms} ms)',
    deliveryTestFail: 'Webhook could not be reached ({detail})',
    deliveryTestFailStatus: 'HTTP {status} · {detail} · {ms} ms',
    deliveryTestNote: 'Sends a signed HMAC-SHA256 ping event without changing the queue or delivery status.',
    deliveryGeneration: 'Config generation',
    deliveryPausedNoSecret: 'Webhook delivery is paused because no secret is configured. Set a new secret to resume, or switch back to Polling. Pending updates remain queued.',
    deliverySaved: 'Delivery settings saved.',
    deliveryClearSecretConfirmTitle: 'Clear webhook secret and pause?',
    deliveryClearSecretConfirmBody: 'The bot stays in Webhook mode, but delivery pauses (fail-closed) and pending updates remain queued until you set a new secret or switch back to Polling.',
    deliveryDropPendingConfirmTitle: 'Drop pending updates?',
    deliveryDropPendingConfirmBody: 'Queued updates will be deleted and cannot be recovered.',
    deliveryRemoveWebhookConfirmTitle: 'Remove webhook and switch to Polling?',
    deliveryRemoveWebhookConfirmBody: 'The bot will switch to Polling and stop receiving HTTPS push deliveries.',
    deliveryRemoveWebhookDropConfirmBody: 'The bot will switch to Polling, stop receiving HTTPS push deliveries, and DELETE all pending updates.',
    botDeletedSuccess: 'Bot deleted.',
    adminDisabledBanner: 'This bot was disabled by an administrator and cannot be re-enabled by the owner.',
    adminDisabledReason: 'Reason: {reason}',
    errValidation: 'Please check the highlighted fields and try again.',
    errUsername: 'Username must be 5–32 chars (a–z, 0–9, _), start with a letter, and end with "bot".',
    errName: 'Bot name must be 1 to 60 characters and cannot be blank.',
    errDescription: 'Description must be at most 512 characters.',
    errUsernameTaken: 'This username is already taken. Choose another one.',
    errQuota: 'You can own up to 20 bots per account.',
    errCommandName: 'Use 1–32 lowercase letters, digits, or underscores (without /).',
    errCommandDuplicate: 'Command names must be unique.',
    errCommandDesc: 'Command description must be 1 to 256 characters.',
    errCommandSuffix: 'Usage hint must be at most 128 characters.',
    errCommandLimit: 'Up to 100 commands per bot.',
    errWebhookUrl: 'Webhook URL must be a valid public HTTPS address (port 443/8443, no query/fragment/IP).',
    errWebhookUrlTooLong: 'Webhook URL must be at most 2048 characters.',
    errWebhookUrlScheme: 'Webhook URL must use HTTPS.',
    errWebhookUrlUserinfo: 'Webhook URL must not include embedded credentials.',
    errWebhookUrlQuery: 'Webhook URL must not contain a query string (?...).',
    errWebhookUrlFragment: 'Webhook URL must not contain a #fragment.',
    errWebhookUrlPort: 'Only ports 443 and 8443 are allowed for webhooks.',
    errWebhookUrlPrivate: 'Webhook URL must use a public domain (IP literals, localhost, and private domains are blocked).',
    errWebhookDns: 'Could not resolve DNS for the webhook hostname.',
    errWebhookSecret: 'Secret must be 1–256 chars: letters, digits, "_" or "-".',
    errWebhookConflict: 'Delivery settings changed. Refresh status and try again.',
    errWebhookKeyMissing: 'Webhook encryption is not configured on this server. You can continue using Polling.',
    errWebhookUnavailable: 'Webhook setup is temporarily unavailable. Please try again later.',
    errRateLimited: 'Too many requests. Please wait a moment and try again.',
    errPayloadTooLarge: 'Request payload is too large.',
    errIdempotencyConflict: 'Idempotency key conflict. Refresh and try again.',
    errTokenAlreadyIssued: 'A token was already issued for this request and cannot be shown again. Rotate the token in Profile.',
    errBotUnavailable: 'This bot is unavailable or disabled by an administrator.',
    errSaveFailed: 'Could not save changes. Check your connection and try again.',
    errCreateUncertain: 'The request may have completed without returning the token. Refresh the list to check — if the bot appears, open Profile to rotate its token.',
    errRotateUncertain: 'Token rotation may have completed without returning the new token. Refresh the bot details and rotate again if needed.',
    errTokenLost: 'This token cannot be shown again. Rotate the token to issue a new one.',
    lastErrDns: 'DNS lookup failed',
    lastErrTls: 'TLS/SSL certificate verification failed',
    lastErrTimeout: 'Bot receiver timed out',
    lastErrRedirect: 'Receiver redirected (redirects are blocked)',
    lastErrRateLimit: 'Receiver returned HTTP 429 (rate limited)',
    lastErrNonPublic: 'Hostname resolved to a non-public address',
    lastErrHttp: 'Receiver returned a non-2xx HTTP status',
    lastErrSecret: 'Could not decrypt webhook secret on server',
    lastErrConnect: 'Could not establish TCP connection to receiver',
    lastErrUnknown: 'Unknown webhook delivery error',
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

const RESERVED_WEBHOOK_SUFFIXES = [
  'localhost', 'local', 'internal', 'invalid', 'test', 'example', 'home.arpa', 'onion',
];
const NUMERIC_WEBHOOK_HOST = /^[0-9.]+$/;
const HEX_WEBHOOK_LABEL = /^0x[0-9a-f]+$/i;

export function isValidBotDisplayName(displayName) {
  if (typeof displayName !== 'string' || containsNul(displayName) || !displayName.trim()) return false;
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
  if (!trimmed || trimmed.length > 2048 || /[\s\x00-\x1f\x7f]/.test(trimmed)) return false;
  if (trimmed.includes('?') || trimmed.includes('#')) return false;
  let parsed;
  try {
    parsed = new URL(trimmed);
  } catch {
    return false;
  }
  if (parsed.protocol !== 'https:' || !parsed.hostname) return false;
  if (parsed.username || parsed.password || parsed.search || parsed.hash) return false;
  if (parsed.port && parsed.port !== '443' && parsed.port !== '8443') return false;
  const host = parsed.hostname.toLowerCase().replace(/\.$/, '');
  if (!host || !host.includes('.') || host.includes('[') || host.includes(':')) return false;
  if (NUMERIC_WEBHOOK_HOST.test(host)) return false;
  const labels = host.split('.');
  if (labels.some((label) => !label || HEX_WEBHOOK_LABEL.test(label))) return false;
  if (RESERVED_WEBHOOK_SUFFIXES.some((suffix) => host === suffix || host.endsWith(`.${suffix}`))) {
    return false;
  }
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
  let listMessage = { key: '', kind: '', vars: {} };

  // Create state
  let createForm = { username: '', displayName: '', description: '' };
  let createErrors = {};
  let createMessage = { key: '', kind: '' };
  let createPending = false;
  let createUncertain = false;

  // Manage state
  let selectedBot = null;
  let lastManageBotId = null;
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
  let webhookTesting = false;
  let webhookTestResult = null;
  let webhookTestSeq = 0;
  let deliveryUrlDirty = false;
  let deliverySecretRevealed = false;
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
  // Each async lane owns its token and loading flag: superseding a request in
  // one lane must invalidate its stale response without leaving another lane's
  // control disabled until reload.
  let listSeq = 0;
  let detailSeq = 0;
  let deliverySeq = 0;

  const t = (key, vars) => formatText(resolveCopy(COPY, lang, 'bots'), key, vars);

  function h(tag, className, text) {
    const node = doc.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined && text !== null) node.textContent = String(text);
    return node;
  }

  function clearSecrets() {
    tokenReceipt = null;
    deliveryDraft.secretToken = '';
    deliverySecretRevealed = false;
    const secretInputs = root.querySelectorAll?.('input[data-secret-input="true"]') || [];
    for (const input of secretInputs) input.value = '';
    const tokenInputs = root.querySelectorAll?.('input[data-token-input="true"]') || [];
    for (const input of tokenInputs) input.value = '';
  }

  function cancelPendingRequests() {
    listSeq += 1;
    detailSeq += 1;
    deliverySeq += 1;
    listLoading = false;
    detailLoading = false;
    deliveryLoading = false;
  }

  function resetAllState() {
    cancelPendingRequests();
    clearSecrets();
    view = 'list';
    activeTab = 'profile';
    bots = [];
    nextCursor = null;
    listError = '';
    listMessage = { key: '', kind: '', vars: {} };
    createForm = { username: '', displayName: '', description: '' };
    createErrors = {};
    createMessage = { key: '', kind: '' };
    createPending = false;
    createUncertain = false;
    selectedBot = null;
    lastManageBotId = null;
    detailError = '';
    profileDraft = null;
    profileErrors = {};
    commandsDraft = [];
    lastRemovedCommand = null;
    commandsErrors = [];
    commandsLimitError = false;
    deliveryData = null;
    webhookTesting = false;
    webhookTestResult = null;
    webhookTestSeq += 1;
    deliveryUrlDirty = false;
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

  function mapDestinationReasonKey(reason) {
    switch (reason) {
      case 'URL_TOO_LONG': return 'errWebhookUrlTooLong';
      case 'INVALID_SCHEME': return 'errWebhookUrlScheme';
      case 'USERINFO_NOT_ALLOWED': return 'errWebhookUrlUserinfo';
      case 'QUERY_NOT_ALLOWED': return 'errWebhookUrlQuery';
      case 'FRAGMENT_NOT_ALLOWED': return 'errWebhookUrlFragment';
      case 'INVALID_PORT': return 'errWebhookUrlPort';
      case 'IP_NOT_ALLOWED':
      case 'LOCAL_HOST_NOT_ALLOWED':
      case 'NON_PUBLIC_ADDRESS':
        return 'errWebhookUrlPrivate';
      case 'DNS_FAILED':
      case 'DNS_TIMEOUT':
      case 'DNS_CAPACITY':
      case 'DNS_ANSWER_LIMIT':
        return 'errWebhookDns';
      default:
        return 'errWebhookUrl';
    }
  }

  function describeDeliveryErrorCode(code) {
    const raw = String(code || '').toUpperCase();
    if (!raw) return '';
    if (raw === 'DNS_FAILED' || raw === 'DNS_TIMEOUT' || raw === 'DNS_CAPACITY' || raw === 'DNS_ANSWER_LIMIT') {
      return t('lastErrDns');
    }
    if (raw === 'TLS_FAILED') return t('lastErrTls');
    if (raw === 'TIMEOUT') return t('lastErrTimeout');
    if (raw === 'REDIRECT_BLOCKED') return t('lastErrRedirect');
    if (raw === 'RATE_LIMITED') return t('lastErrRateLimit');
    if (raw === 'NON_PUBLIC_ADDRESS' || raw === 'IP_NOT_ALLOWED' || raw === 'LOCAL_HOST_NOT_ALLOWED') {
      return t('lastErrNonPublic');
    }
    if (raw === 'HTTP_ERROR' || raw.startsWith('HTTP_')) return t('lastErrHttp');
    if (raw === 'SECRET_UNAVAILABLE') return t('lastErrSecret');
    if (raw === 'CONNECT_FAILED' || raw === 'CONNECTION_FAILED' || raw === 'NETWORK_ERROR') {
      return t('lastErrConnect');
    }
    return t('lastErrUnknown');
  }

  function mapOwnerError(error, fallbackKey = 'errSaveFailed') {
    const code = errorCodeOf(error);
    const field = errorFieldOf(error);
    const reason = errorReasonOf(error);
    if (code === 'BOT_USERNAME_TAKEN') return { key: 'errUsernameTaken', field: 'username' };
    if (code === 'BOT_UNAVAILABLE') return { key: 'errBotUnavailable' };
    if (code === 'BOT_NOT_FOUND') return { key: 'detailError' };
    if (code === 'BOT_WEBHOOK_KEY_MISSING') return { key: 'errWebhookKeyMissing' };
    if (code === 'BOT_IDEMPOTENCY_CONFLICT') return { key: 'errIdempotencyConflict' };
    if (code === 'TOKEN_ALREADY_ISSUED') return { key: 'errTokenAlreadyIssued' };
    if (code === 'RATE_LIMITED' || error?.status === 429) return { key: 'errRateLimited' };
    if (code === 'PAYLOAD_TOO_LARGE' || error?.status === 413) return { key: 'errPayloadTooLarge' };
    if (code === 'BOT_DELIVERY_CHANGED' || code === 'BOT_WEBHOOK_ACTIVE' || code === 'BOT_POLL_CONFLICT' || error?.status === 409) {
      return { key: 'errWebhookConflict' };
    }
    if (error?.status === 503) return { key: 'errWebhookUnavailable' };
    if (reason === 'quota') return { key: 'errQuota' };
    if (code === 'VALIDATION_FAILED') {
      if (field === 'username') return { key: 'errUsername', field: 'username' };
      if (field === 'displayName') return { key: 'errName', field: 'displayName' };
      if (field === 'description') return { key: 'errDescription', field: 'description' };
      if (field === 'url') return { key: mapDestinationReasonKey(reason), field: 'url' };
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

  function syncDeliveryFromDto(delivery, { preserveDraft = false } = {}) {
    const prev = deliveryData;
    deliveryData = delivery;
    const configured = Boolean(delivery?.secretConfigured);
    const hasUrl = Boolean(delivery?.url);
    const isWebhook = String(delivery?.mode || 'POLLING').toUpperCase() === 'WEBHOOK';
    if (preserveDraft) {
      if (!isWebhook || !configured || (prev && prev.generation !== delivery?.generation)) {
        webhookTestSeq += 1;
        webhookTesting = false;
        webhookTestResult = null;
      }
      const nextAction = !configured && deliveryDraft.secretAction !== 'REPLACE'
        ? 'REPLACE'
        : (deliveryDraft.secretAction || (hasUrl && configured ? 'KEEP' : 'REPLACE'));
      deliveryDraft = {
        ...deliveryDraft,
        url: deliveryUrlDirty ? deliveryDraft.url : (delivery?.url || ''),
        secretAction: nextAction,
      };
      return;
    }
    deliveryUrlDirty = false;
    webhookTestSeq += 1;
    webhookTesting = false;
    deliveryDraft = {
      url: delivery?.url || '',
      secretAction: configured ? 'KEEP' : 'REPLACE',
      secretToken: '',
      dropPendingUpdates: false,
    };
    deliveryErrors = {};
    deliveryDirty = false;
    webhookTestResult = null;
  }

  async function loadList(reset = true) {
    if (!user || listLoading) return;
    const epoch = sessionEpoch;
    const seq = ++listSeq;
    listLoading = true;
    listError = '';
    if (reset) nextCursor = null;
    render();
    try {
      const page = await client.listMyBots({
        limit: MAX_BOTS_PER_OWNER,
        cursor: reset ? null : nextCursor,
      });
      if (epoch !== sessionEpoch || seq !== listSeq) return;
      const items = Array.isArray(page?.items) ? page.items : [];
      bots = reset ? items : [...bots, ...items.filter((b) => !bots.some((prev) => prev.id === b.id))];
      nextCursor = page?.nextCursor || null;
      if (createUncertain && reset) createUncertain = false;
    } catch (error) {
      if (epoch !== sessionEpoch || seq !== listSeq) return;
      if (handleSessionError(error, epoch)) return;
      listError = 'loadError';
    } finally {
      if (epoch === sessionEpoch && seq === listSeq) {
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
    // Opening a bot supersedes an in-flight list refresh and any delivery
    // refresh from the previously selected bot. Invalidate both lanes and drop
    // their loading flags so returning to the list or opening another bot is
    // never blocked by a request whose response will be discarded.
    listSeq += 1;
    listLoading = false;
    deliverySeq += 1;
    deliveryLoading = false;
    const seq = ++detailSeq;
    if (!preserveReceipt) clearSecrets();
    webhookTestSeq += 1;
    webhookTesting = false;
    webhookTestResult = null;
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
    lastManageBotId = botId;
    selectedBot = cached;
    if (cached) syncDraftsFromBot(cached);
    pendingFocusKey = 'back';
    render();
    try {
      const fresh = await client.getMyBot(botId);
      if (epoch !== sessionEpoch || seq !== detailSeq) return;
      selectedBot = fresh;
      upsertBotInList(fresh);
      if (!profileDirty) syncProfileFromBot(fresh);
      if (!commandsDirty) syncCommandsFromBot(fresh);
      if (!deliveryDirty) syncDeliveryFromDto(fresh.delivery || null);
    } catch (error) {
      if (epoch !== sessionEpoch || seq !== detailSeq) return;
      if (handleSessionError(error, epoch)) return;
      if (!selectedBot) detailError = 'detailError';
      else manageMessage = { key: mapOwnerError(error, 'detailError').key, kind: 'error', vars: {} };
    } finally {
      if (epoch === sessionEpoch && seq === detailSeq) {
        detailLoading = false;
        render();
      }
    }
  }

  async function refreshDelivery() {
    if (!user || !selectedBot || deliveryLoading) return;
    const epoch = sessionEpoch;
    const botId = selectedBot.id;
    const seq = ++deliverySeq;
    deliveryLoading = true;
    render();
    try {
      const dto = await client.getMyBotDelivery(botId);
      if (epoch !== sessionEpoch || seq !== deliverySeq || selectedBot?.id !== botId) return;
      selectedBot = { ...selectedBot, delivery: dto };
      upsertBotInList(selectedBot);
      syncDeliveryFromDto(dto, { preserveDraft: deliveryDirty });
    } catch (error) {
      if (epoch !== sessionEpoch || seq !== deliverySeq || selectedBot?.id !== botId) return;
      if (handleSessionError(error, epoch)) return;
      manageMessage = { key: mapOwnerError(error, 'errSaveFailed').key, kind: 'error', vars: {} };
    } finally {
      if (epoch === sessionEpoch && seq === deliverySeq) {
        deliveryLoading = false;
        if (selectedBot?.id === botId) render();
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
      listMessage = { key: 'botDeletedSuccess', kind: 'success', vars: {} };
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
      pendingFocusKey = errs.url ? 'webhook-url' : 'webhook-secret';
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

  async function executeTestWebhook() {
    if (!user || !selectedBot || webhookTesting || mutationPending) return;
    const epoch = sessionEpoch;
    const botId = selectedBot.id;
    const testSeq = ++webhookTestSeq;
    const testBtnWasFocused = doc.activeElement?.getAttribute?.('data-focus-key') === 'test-webhook'
      || doc.activeElement?.id === 'bots-webhook-test-btn';
    webhookTesting = true;
    webhookTestResult = null;
    manageMessage = { key: '', kind: '', vars: {} };
    render();
    try {
      const result = await client.testMyBotWebhook(botId);
      if (epoch !== sessionEpoch || selectedBot?.id !== botId || testSeq !== webhookTestSeq) return;
      webhookTestResult = result;
    } catch (error) {
      if (epoch !== sessionEpoch || selectedBot?.id !== botId || testSeq !== webhookTestSeq) return;
      if (handleSessionError(error, epoch)) return;
      manageMessage = { key: mapOwnerError(error).key, kind: 'error', vars: {} };
    } finally {
      if (epoch === sessionEpoch && selectedBot?.id === botId && testSeq === webhookTestSeq) {
        webhookTesting = false;
        const active = doc.activeElement;
        if (testBtnWasFocused && (!active || active === doc.body || active === doc.documentElement || active === dialog)) {
          pendingFocusKey = 'test-webhook';
        }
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
      removeWebhook: {
        title: 'deliveryRemoveWebhookConfirmTitle',
        body: deliveryDraft.dropPendingUpdates
          ? 'deliveryRemoveWebhookDropConfirmBody'
          : 'deliveryRemoveWebhookConfirmBody',
        danger: true,
        run: () => void executeRemoveWebhook(),
      },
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

  // An owner with several bots should spot a failing webhook from the list
  // instead of opening each bot's Delivery tab: the latest attempt failed when
  // lastErrorAt is newer than lastSuccessAt (or nothing ever succeeded).
  function deliveryHasIssue(bot) {
    const delivery = bot?.delivery;
    if (!delivery || bot.adminDisabled) return false;
    const errorAt = Date.parse(delivery.lastErrorAt || '');
    if (!Number.isFinite(errorAt)) return false;
    const successAt = Date.parse(delivery.lastSuccessAt || '');
    return !Number.isFinite(successAt) || errorAt > successAt;
  }

  function renderListView() {
    const atBotLimit = bots.length >= MAX_BOTS_PER_OWNER;
    const createCta = h('button', 'button button-primary bots-btn-sm');
    createCta.type = 'button';
    createCta.id = 'bots-create-open';
    createCta.setAttribute('data-focus-key', 'create-open');
    createCta.disabled = listLoading || atBotLimit;
    // A disabled button is skipped by keyboard focus, so the limit reason must
    // also be visible inline next to the quota badge, not only in an aria attr.
    if (atBotLimit) createCta.setAttribute('aria-describedby', 'bots-quota-helper');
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
    const listBanner = renderStatusBanner(listMessage);
    if (listBanner) body.append(listBanner);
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
    if (atBotLimit) {
      const quotaHelper = h('p', 'bots-helper', t('quotaReachedHelper', { limit: MAX_BOTS_PER_OWNER }));
      quotaHelper.id = 'bots-quota-helper';
      body.append(quotaHelper);
    }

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
        const deliveryIssue = deliveryHasIssue(bot);
        const card = h('button', 'bots-item-card');
        card.type = 'button';
        card.setAttribute('aria-label', t('manageAria', { name: bot.displayName || bot.username })
          + (deliveryIssue ? ' · ' + t('deliveryIssueBadge') : ''));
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
        if (deliveryIssue) badges.append(renderBotBadge(t('deliveryIssueBadge'), 'warn'));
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

    if (bot.adminDisabled) {
      const warn = h('div', 'bots-banner is-warn');
      warn.setAttribute('role', 'alert');
      warn.append(h('strong', '', t('adminDisabledBanner')));
      if (bot.adminDisabledReason) {
        warn.append(h('p', 'bots-banner-detail', t('adminDisabledReason', { reason: bot.adminDisabledReason })));
      }
      container.append(warn);
    }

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
    if (profileErrors.displayName) nInput.setAttribute('aria-invalid', 'true');
    const nErr = profileErrors.displayName ? h('p', 'bots-field-error', t(profileErrors.displayName)) : null;
    nInput.addEventListener('input', () => {
      profileDraft.displayName = nInput.value;
      profileDirty = true;
      nCount.textContent = `${codePointCount(profileDraft.displayName)}/${MAX_DISPLAY_NAME_LENGTH}`;
      if (profileErrors.displayName) {
        delete profileErrors.displayName;
        nInput.removeAttribute('aria-invalid');
        nErr?.remove?.();
      }
    });
    nGroup.append(nLabelRow, nInput);
    if (nErr) nGroup.append(nErr);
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
    if (profileErrors.description) dInput.setAttribute('aria-invalid', 'true');
    const dErr = profileErrors.description ? h('p', 'bots-field-error', t(profileErrors.description)) : null;
    dInput.addEventListener('input', () => {
      profileDraft.description = dInput.value;
      profileDirty = true;
      dCount.textContent = `${codePointCount(profileDraft.description)}/${MAX_DESCRIPTION_LENGTH}`;
      if (profileErrors.description) {
        delete profileErrors.description;
        dInput.removeAttribute('aria-invalid');
        dErr?.remove?.();
      }
    });
    dGroup.append(dLabelRow, dInput);
    if (dErr) dGroup.append(dErr);
    form.append(dGroup);

    // Enabled switch
    const switchRow = h('label', 'bots-switch-row');
    const switchText = h('span', 'bots-switch-copy');
    switchText.append(h('strong', '', t('fieldEnabled')), h('small', '', t('enabledHelper')));
    const toggle = h('input', 'bots-switch');
    toggle.type = 'checkbox';
    toggle.checked = Boolean(profileDraft.enabled);
    toggle.disabled = mutationPending || Boolean(bot.adminDisabled);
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
        const cmdErrEl = rowErr.command ? h('p', 'bots-field-error', t(rowErr.command)) : null;
        cmdInput.addEventListener('input', () => {
          row.command = cmdInput.value;
          commandsDirty = true;
          if (rowErr.command) {
            delete rowErr.command;
            cmdInput.removeAttribute('aria-invalid');
            cmdErrEl?.remove?.();
          }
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
        if (cmdErrEl) card.append(cmdErrEl);

        const descInput = h('input', 'text-input');
        descInput.type = 'text';
        descInput.maxLength = 280;
        descInput.placeholder = t('commandFieldDescPlaceholder');
        descInput.value = row.description;
        descInput.disabled = mutationPending;
        descInput.setAttribute('aria-label', `${t('commandFieldDesc')} ${idx + 1}`);
        if (rowErr.description) descInput.setAttribute('aria-invalid', 'true');
        const descErrEl = rowErr.description ? h('p', 'bots-field-error', t(rowErr.description)) : null;
        descInput.addEventListener('input', () => {
          row.description = descInput.value;
          commandsDirty = true;
          if (rowErr.description) {
            delete rowErr.description;
            descInput.removeAttribute('aria-invalid');
            descErrEl?.remove?.();
          }
        });
        card.append(descInput);
        if (descErrEl) card.append(descErrEl);

        const suffixInput = h('input', 'text-input');
        suffixInput.type = 'text';
        suffixInput.maxLength = 150;
        suffixInput.placeholder = t('commandFieldSuffixPlaceholder');
        suffixInput.value = row.usageSuffix;
        suffixInput.disabled = mutationPending;
        suffixInput.setAttribute('aria-label', `${t('commandFieldSuffix')} ${idx + 1}`);
        if (rowErr.usageSuffix) suffixInput.setAttribute('aria-invalid', 'true');
        const suffixErrEl = rowErr.usageSuffix ? h('p', 'bots-field-error', t(rowErr.usageSuffix)) : null;
        suffixInput.addEventListener('input', () => {
          row.usageSuffix = suffixInput.value;
          commandsDirty = true;
          if (rowErr.usageSuffix) {
            delete rowErr.usageSuffix;
            suffixInput.removeAttribute('aria-invalid');
            suffixErrEl?.remove?.();
          }
        });
        card.append(suffixInput);
        if (suffixErrEl) card.append(suffixErrEl);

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
    const isPausedNoSecret = isWebhook && !secretConfigured;

    if (isPausedNoSecret) {
      const warn = h('p', 'bots-banner is-warn', t('deliveryPausedNoSecret'));
      warn.setAttribute('role', 'alert');
      container.append(warn);
    }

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

    const lastErrText = info.lastErrorAt
      ? `${formatTimestamp(info.lastErrorAt)}${info.lastErrorCode ? ` — ${describeDeliveryErrorCode(info.lastErrorCode)} (${info.lastErrorCode})` : ''}`
      : t('deliveryNotYet');
    const grid = h('dl', 'bots-stat-grid');
    const stats = [
      ['deliveryMode', t(isWebhook ? 'modeWebhook' : 'modePolling')],
      ['deliveryPending', String(info.pendingUpdateCount ?? 0)],
      ['deliveryInFlight', String(info.inFlightCount ?? 0)],
      ['deliverySecret', t(info.secretConfigured ? 'deliverySecretConfigured' : 'deliverySecretNone')],
      ['deliveryGeneration', `#${info.generation ?? 0}`],
      ['deliveryLastSuccess', formatTimestamp(info.lastSuccessAt)],
      ['deliveryLastError', lastErrText],
      ['deliveryNextRetry', formatTimestamp(info.nextRetryAt)],
    ];
    for (const [labelKey, val] of stats) {
      const item = h('div', 'bots-stat-item');
      item.append(h('dt', '', t(labelKey)), h('dd', '', val));
      grid.append(item);
    }
    statusCard.append(grid);

    if (isWebhook && info.secretConfigured && !selectedBot?.adminDisabled) {
      const testRow = h('div', 'bots-test-row');
      const testBtn = h('button', 'button button-secondary bots-btn-sm', t(webhookTesting ? 'deliveryTestingWebhook' : 'deliveryTestWebhook'));
      testBtn.type = 'button';
      testBtn.id = 'bots-webhook-test-btn';
      testBtn.setAttribute('data-focus-key', 'test-webhook');
      testBtn.disabled = webhookTesting || mutationPending;
      testBtn.addEventListener('click', () => void executeTestWebhook());
      testRow.append(testBtn, h('span', 'bots-helper', t('deliveryTestNote')));
      statusCard.append(testRow);
    }

    let testResultEl = null;
    if (webhookTestResult) {
      const ok = Boolean(webhookTestResult.reachable);
      const ms = webhookTestResult.durationMs ?? 0;
      const detail = describeDeliveryErrorCode(webhookTestResult.errorCode) || t('lastErrUnknown');
      const label = ok
        ? t('deliveryTestOk', { status: webhookTestResult.statusCode, ms })
        : (webhookTestResult.statusCode
            ? t('deliveryTestFailStatus', { status: webhookTestResult.statusCode, detail, ms })
            : t('deliveryTestFail', { detail }));
      testResultEl = h('p', `bots-test-result ${ok ? 'is-ok' : 'is-fail'}`, label);
      testResultEl.setAttribute('role', ok ? 'status' : 'alert');
      statusCard.append(testResultEl);
    }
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
    const urlErrEl = deliveryErrors.url ? h('p', 'bots-field-error', t(deliveryErrors.url)) : null;
    urlInput.addEventListener('input', () => {
      deliveryDraft.url = urlInput.value;
      deliveryDirty = true;
      deliveryUrlDirty = true;
      if (webhookTestResult) {
        webhookTestResult = null;
        testResultEl?.remove?.();
        testResultEl = null;
      }
      if (deliveryErrors.url) {
        delete deliveryErrors.url;
        urlInput.removeAttribute('aria-invalid');
        urlErrEl?.remove?.();
      }
    });
    urlGroup.append(urlLabel, urlInput, h('p', 'bots-helper', t('deliveryWebhookUrlHelper')));
    if (urlErrEl) urlGroup.append(urlErrEl);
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
        if (value !== 'REPLACE') {
          deliveryDraft.secretToken = '';
          deliverySecretRevealed = false;
        }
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
      const sRow = h('div', 'bots-secret-row');
      const sInput = h('input', 'text-input');
      sInput.id = 'bots-webhook-secret';
      sInput.setAttribute('data-focus-key', 'webhook-secret');
      sInput.type = deliverySecretRevealed ? 'text' : 'password';
      sInput.autocomplete = 'new-password';
      sInput.spellcheck = false;
      sInput.maxLength = 256;
      sInput.setAttribute('data-secret-input', 'true');
      sInput.placeholder = t('deliverySecretInputPlaceholder');
      sInput.value = deliveryDraft.secretToken;
      sInput.disabled = mutationPending;
      if (deliveryErrors.secretToken) sInput.setAttribute('aria-invalid', 'true');
      const sErrEl = deliveryErrors.secretToken ? h('p', 'bots-field-error', t(deliveryErrors.secretToken)) : null;
      sInput.addEventListener('input', () => {
        deliveryDraft.secretToken = sInput.value;
        deliveryDirty = true;
        if (deliveryErrors.secretToken) {
          delete deliveryErrors.secretToken;
          sInput.removeAttribute('aria-invalid');
          sErrEl?.remove?.();
        }
      });
      const toggleBtn = h('button', 'button button-secondary bots-btn-sm');
      toggleBtn.type = 'button';
      toggleBtn.setAttribute('aria-label', t(deliverySecretRevealed ? 'tokenHide' : 'tokenShow'));
      toggleBtn.append(svgIcon(doc, deliverySecretRevealed ? ICONS.eyeOff : ICONS.eye, 'bots-btn-icon'), h('span', '', t(deliverySecretRevealed ? 'tokenHide' : 'tokenShow')));
      toggleBtn.addEventListener('click', () => {
        deliverySecretRevealed = !deliverySecretRevealed;
        render();
      });
      sRow.append(sInput, toggleBtn);
      sGroup.append(sLabel, sRow);
      if (sErrEl) sGroup.append(sErrEl);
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
          // Leaving the manage view abandons its detail and delivery requests;
          // late responses must not repaint the list or keep loading flags set.
          detailSeq += 1;
          detailLoading = false;
          deliverySeq += 1;
          deliveryLoading = false;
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
      if (lastManageBotId) {
        const retryBtn = h('button', 'button button-secondary bots-btn-sm', t('retry'));
        retryBtn.type = 'button';
        retryBtn.setAttribute('data-focus-key', 'retry-detail');
        retryBtn.addEventListener('click', () => void openBotManage(lastManageBotId));
        errBox.append(retryBtn);
      }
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
    cancelPendingRequests();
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
    cancelPendingRequests();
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

  doc.addEventListener?.('visibilitychange', () => {
    if (doc.hidden) {
      const hadSecret = Boolean(tokenReceipt || deliveryDraft.secretToken);
      if (hadSecret) {
        clearSecrets();
        if (dialog.open) render();
      }
    }
  });

  dialog.addEventListener('cancel', (event) => {
    event.preventDefault();
    if (pendingConfirm) {
      pendingFocusKey = pendingConfirm.returnKey || null;
      pendingConfirm = null;
      render();
      return;
    }
    closeDialog();
  });

  dialog.addEventListener('click', (event) => {
    if (event.target === dialog) {
      if (pendingConfirm) {
        pendingFocusKey = pendingConfirm.returnKey || null;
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
