import { initPreferences } from './preferences.js';
import { initAppearance } from './appearance.js';
import { bindReactionTray, dismissReactions, reactionName } from './reaction-tray.js';
import { createSocialClient, fetchSocialConfig, SocialApiError, SocialSessionError } from './social-client.js';
import { initHome } from './home.js';
import { authRetryAfterSeconds, initSocialAuth } from './social-auth.js';
import { officialDownloadUrl, resolveUpdateNotice, snoozeUpdateNotice } from './social-update.js';
import { createFeedMedia, displayName, postImageList, avatarPaletteIndex } from './feed/media.js';
import { createComments } from './feed/comments.js';
import { createPostReactions } from './feed/reactions.js';
import { createComposer } from './feed/composer.js';
import { createActivity } from './feed/activity.js';
import { createActivityBanner } from './feed/activity-banner.js';
import { formatAbsoluteTime, formatRelativeTime } from './relative-time.js';
import { shortVideo } from './short-video-meta.js';
import {
  IDLE_PREFETCH_FALLBACK_MS,
  IDLE_PREFETCH_SETTLE_MS,
  IDLE_PREFETCH_TIMEOUT_MS,
  PREFETCH_FEATURES,
  allowIntentPrefetch,
  readPrefetchSignals,
  resolvePrefetchPolicy,
} from './prefetch-policy.js';
import {
  LAZY_LANGUAGES,
  loadSocialLocale,
  normalizeLanguage,
  resolveCopy,
} from './i18n/registry.js';

export { avatarPaletteIndex };

const THEME_KEY = 'social.theme.v2';
const LEGACY_THEME_KEY = 'nexa.homeTheme';
const LANGUAGE_KEY = 'social.language';
const SITE_LANGUAGE_KEY = 'nexachat-lang';
// Boolean-only display hint ("1"): never an account id, name, token, or other
// personal data. It lets a returning member's reload paint the workspace
// skeleton while /session/restore is in flight instead of the welcome shell.
const SIGNED_IN_HINT_KEY = 'social.signedInHint';

const TEXT = {
  vi: {
    skip: 'Bỏ qua đến nội dung',
    title: 'NexaChat Social',
    signinTitle: 'Đăng nhập',
    identifier: 'Số điện thoại hoặc email đã xác minh',
    password: 'Mật khẩu',
    signinButton: 'Đăng nhập',
    messagePrivacy: 'Quyền riêng tư · Khi nào quản trị viên có thể xem tin nhắn?',
    signingIn: 'Đang đăng nhập…',
    signinFailed: 'Không đăng nhập được. Kiểm tra thông tin đăng nhập rồi thử lại.',
    restoringSession: 'Đang kiểm tra phiên đăng nhập…',
    signInConnection: 'Chưa kết nối được với NexaChat. Kiểm tra mạng rồi thử lại.',
    signInUnavailable: 'Hiện chưa đăng nhập được. Hãy thử lại sau.',
    signInRateLimited: 'Bạn đã thử đăng nhập quá nhiều lần. Hãy thử lại sau.',
    signInWait: 'Bạn đã thử đăng nhập quá nhiều lần. Hãy thử lại sau {seconds} giây.',
    signInLocked: 'Tài khoản tạm khóa đăng nhập do thử sai nhiều lần. Vui lòng thử lại sau.',
    accountSuspended: 'Tài khoản này đang bị tạm khóa.',
    resetSuccess: 'Đã đặt lại mật khẩu. Hãy đăng nhập bằng mật khẩu mới.',
    signinValidation: 'Nhập số điện thoại hoặc email và mật khẩu.',
    sessionTitle: 'Phiên đăng nhập',
    signedInAs: '{name}',
    signout: 'Đăng xuất',
    signingOut: 'Đang đăng xuất…',
    confirmSignOut: 'Đăng xuất khỏi tài khoản trên trình duyệt này?',
    signedOut: 'Đã đăng xuất trên trình duyệt này.',
    signoutUnconfirmed: 'Đã đăng xuất cục bộ, nhưng máy chủ chưa xác nhận thu hồi phiên.',
    composerTitle: 'Bạn đang nghĩ gì?',
    composerLabel: 'Nội dung bài viết',
    composerPlaceholder: 'Chia sẻ suy nghĩ hoặc cập nhật với cộng đồng…',
    mediaLabel: 'Ảnh hoặc video',
    mediaPicker: 'Đính kèm ảnh / video',
    mediaHelp: 'Ảnh JPEG, PNG, WebP tối đa 4 MiB hoặc video MP4 tối đa 25 MiB. Video cần chú thích. Clip dài tối đa 90 giây xuất hiện trong mục Video ngắn.',
    mediaHelpImagesOnly: 'JPEG, PNG, WebP tối đa 4 MiB. Ảnh có thể đăng một mình.',
    mediaVideoDisabled: 'Đăng video đang tạm tắt. Bạn vẫn có thể đăng ảnh.',
    unavailableTitle: 'Bảng tin tạm thời không khả dụng',
    socialDisabled: 'Bảng tin web đang tạm đóng. Vui lòng quay lại sau.',
    configUnavailable: 'Không tải được trạng thái bảng tin. Kiểm tra kết nối rồi tải lại trang.',
    mediaRemove: 'Gỡ tệp',
    mediaTypeError: 'Chỉ nhận ảnh JPEG, PNG, WebP hoặc video MP4.',
    mediaSizeError: 'Ảnh phải nhỏ hơn hoặc bằng 4 MiB.',
    mediaScrubFailed: 'Không xử lý được ảnh an toàn để đăng. Hãy chọn ảnh JPEG, PNG hoặc WebP khác.',
    mediaAnimatedUnsupported: 'Ảnh động chưa được hỗ trợ khi đăng ảnh. Hãy chọn ảnh tĩnh.',
    videoSizeError: 'Video MP4 phải nhỏ hơn hoặc bằng 25 MiB.',
    videoNeedsCaption: 'Video cần kèm nội dung chú thích trước khi đăng.',
    uploading: 'Đang tải lên…',
    uploadFailed: 'Không tải được tệp lên. Thử lại khi bạn sẵn sàng.',
    loadVideo: 'Tải video',
    moreCaption: 'Xem thêm', lessCaption: 'Thu gọn',
    videoLoading: 'Đang tải video…',
    videoUnavailable: 'Không tải được video.',
    videoPlaybackFailed: 'Chưa phát được video này. Hãy thử lại.',
    retryVideo: 'Thử lại',
    videoAlt: 'Video của bài viết',
    postButton: 'Đăng bài',
    posting: 'Đang đăng…',
    postPublished: 'Đã đăng bài.',
    postPublishedFiltered: 'Đã đăng bài. Bài mới chưa hiện do bộ lọc hiện tại.',
    postFailed: 'Không đăng được bài. Thử lại khi bạn sẵn sàng.',
    postEmpty: 'Viết nội dung trước khi đăng.',
    postTooLong: 'Bài viết không được vượt quá 1000 ký tự.',
    postAudience: 'Ai có thể xem?', postEveryone: 'Mọi người', postFriends: 'Bạn bè', postOnlyMe: 'Chỉ mình tôi',
    restrictedFailed: 'Chưa đăng được với người xem đã chọn. Bài viết không được chuyển sang công khai.',
    disclosure: 'Mặc định mọi người trên NexaChat có thể xem. Bạn bè là người đã lưu bạn và được bạn lưu. Bài viết không được mã hóa đầu cuối.',
    feedTitle: 'Bảng tin',
    refresh: 'Làm mới',
    loadMore: 'Tải thêm',
    loading: 'Đang tải…',
    empty: 'Chưa có bài viết nào. Hãy là người đầu tiên chia sẻ.',
    noSearchResults: 'Không tìm thấy bài viết phù hợp.',
    searchPlaceholder: 'Tìm bài viết',
    searchAria: 'Tìm kiếm bài viết',
    clearSearch: 'Xóa tìm kiếm',
    postLinkUnavailable: 'Bài viết trong liên kết không còn khả dụng.',
    authorFilterLabel: 'Đang lọc theo: {name}',
    clearAuthorFilter: 'Bỏ lọc tác giả',
    originalClipPost: 'Bài đăng gốc',
    exitOriginalClip: 'Quay lại bảng tin',
    feedError: 'Không tải được bảng tin. Thử lại sau.',
    commentsError: 'Không tải được bình luận.',
    retry: 'Thử lại',
    sessionExpired: 'Phiên đã hết hạn. Đăng nhập lại để tiếp tục.',
    like: 'Thích', liked: 'Đã thích',
    comments: '{count} bình luận',
    commentsOne: '1 bình luận',
    commentsZero: 'Bình luận',
    commentEmpty: 'Chưa có bình luận nào.',
    commentLabel: 'Viết bình luận',
    replyComment: 'Trả lời', replyTarget: 'Trả lời {name}', cancelReply: 'Hủy trả lời',
    commentPlaceholder: 'Viết bình luận…',
    commentButton: 'Gửi bình luận',
    commenting: 'Đang gửi…',
    commentPosted: 'Đã đăng bình luận.',
    commentFailed: 'Không gửi được bình luận.',
    commentUnconfirmed: 'Chưa xác nhận được bình luận. Hãy thử gửi lại.',
    commentRateLimited: 'Bạn đã gửi quá nhiều bình luận. Hãy thử lại sau.',
    commentUnconfirmedRateLimited: 'Chưa xác nhận được bình luận. Hãy chờ rồi thử gửi lại.',
    commentValidation: 'Viết bình luận trước khi gửi.',
    commentTooLong: 'Bình luận không được vượt quá 500 ký tự.',
    share: 'Chia sẻ',
    copied: 'Đã sao chép liên kết.',
    shareFailed: 'Chưa thể chia sẻ liên kết. Hãy thử lại.',
    edit: 'Sửa',
    save: 'Lưu',
    saving: 'Đang lưu…',
    edited: '(đã chỉnh sửa)',
    editFailed: 'Không lưu được chỉnh sửa.',
    editEmpty: 'Nội dung không được để trống.',
    delete: 'Xóa',
    report: 'Báo cáo',
    confirmDeletePost: 'Xóa bài viết này? Bài viết sẽ biến mất với mọi người.',
    confirmDeleteComment: 'Xóa bình luận này?',
    deleted: 'Đã xóa.',
    deleteFailed: 'Không xóa được.',
    reactionFailed: 'Không cập nhật được cảm xúc.',
    imageUnavailable: 'Không tải được ảnh.',
    imageAlt: 'Ảnh của bài viết',
    photoSetLabel: 'Ảnh của bài viết ({count} ảnh)',
    viewPhoto: 'Xem ảnh {index}/{count}',
    photoAlt: 'Ảnh {index}/{count} của bài viết',
    reportTitle: 'Báo cáo nội dung',
    reportReason: 'Lý do',
    reportDetailsLabel: 'Chi tiết bổ sung (không bắt buộc)',
    reportDetailsPlaceholder: 'Mô tả thêm ngữ cảnh nếu cần…',
    cancel: 'Hủy',
    close: 'Đóng',
    reportSubmit: 'Gửi báo cáo',
    reporting: 'Đang gửi báo cáo…',
    reportSent: 'Đã gửi báo cáo.',
    reportFailed: 'Không gửi được báo cáo.',
    reportUnavailable: 'Ghi chú đã hết hạn hoặc bạn không còn quyền xem.',
    reportNoteChanged: 'Ghi chú đã thay đổi. Hãy đóng báo cáo và mở lại ghi chú trước khi gửi.',
    reasonSpam: 'Spam',
    reasonHarassment: 'Quấy rối',
    reasonViolence: 'Bạo lực',
    reasonSexual: 'Nội dung khiêu dâm',
    reasonScam: 'Lừa đảo',
    reasonOther: 'Khác',
    authorPostCount: '{count} bài viết',
    authorPostCountOne: '1 bài viết',
    authorProfileError: 'Không tải được hồ sơ tác giả.',
    filterByAuthor: 'Xem bài viết của tác giả',
    authorPageTitle: 'Trang cá nhân',
    authorBack: 'Quay lại',
    followersLabel: 'Người theo dõi',
    followingLabel: 'Đang theo dõi',
    followBtn: 'Theo dõi',
    followingLabelBtn: 'Đang theo dõi',
    followActionFailed: 'Không cập nhật được trạng thái theo dõi.',
    friendAdd: 'Kết bạn',
    friendSentCancel: 'Đã gửi lời mời · Thu hồi',
    friendAccept: 'Chấp nhận',
    friendDecline: 'Từ chối',
    friendFriends: 'Bạn bè',
    friendFollowsYou: 'Theo dõi bạn',
    friendActionFailed: 'Không cập nhật được trạng thái kết bạn.',
    contactAliasLabel: 'Biệt danh',
    contactAliasPlaceholder: 'VD: Sếp, Anh Ba…',
    contactAliasSave: 'Lưu',
    contactAliasSaving: 'Đang lưu…',
    contactAliasSaved: 'Đã lưu biệt danh.',
    contactAliasFailed: 'Không lưu được biệt danh. Vui lòng thử lại.',
    profileTabsLabel: 'Nội dung trang cá nhân',
    profileTabPosts: 'Bài viết',
    profileTabShorts: 'Video ngắn',
    profilePostsEmpty: 'Chưa có bài viết nào.',
    profileShortsEmpty: 'Chưa có video ngắn nào.',
    profileContentError: 'Không tải được nội dung của người dùng.',
    followersEmpty: 'Chưa có người theo dõi nào.',
    followingEmpty: 'Chưa theo dõi ai.',
    connectionsError: 'Không tải được danh sách.',
    postLikesCount: '{count} cảm xúc',
    postCommentsCount: '{count} bình luận',
    profilePostBadge: 'Bài viết',
    themeToDark: 'Chuyển sang giao diện tối',
    themeToLight: 'Chuyển sang giao diện sáng',
    basicSettings: 'Cài đặt',
    basicSettingsTitle: 'Cài đặt',
    noticesTitle: 'Thông báo tài khoản',
    noticesClose: 'Đóng',
    noticesLoading: 'Đang tải thông báo…',
    noticesEmpty: 'Chưa có thông báo kiểm duyệt hoặc tài khoản nào.',
    noticesError: 'Không tải được thông báo tài khoản.',
    noticesMarkRead: 'Đánh dấu đã đọc',
    noticesUnreadBadge: 'Chưa đọc',
    settingsLanguage: 'Ngôn ngữ',
    settingsTheme: 'Giao diện',
    appColor: 'Màu chủ đạo',
    appColorPlum: 'Mận',
    appColorIndigo: 'Chàm',
    appColorBlue: 'Xanh dương',
    appColorTeal: 'Xanh ngọc',
    appColorGreen: 'Xanh lá',
    appColorAmber: 'Cam',
    appColorRose: 'Hồng',
    appColorSlate: 'Xám xanh',
    themeDark: 'Tối',
    themeLight: 'Sáng',
    navFeed: 'Bảng tin',
    navMessages: 'Tin nhắn',
    navShorts: 'Video ngắn',
    navFriends: 'Bạn bè', navProfile: 'Hồ sơ', navClips: 'Clip',
    navMainLabel: 'Điều hướng chính',
    headerActionsLabel: 'Cài đặt',
    chatWorkspaceLabel: 'Tin nhắn',
    chatInboxPaneLabel: 'Danh sách cuộc trò chuyện',
    filterAll: 'Tất cả',
    filterFollowing: 'Đang theo dõi',
    filterPhotos: 'Ảnh',
    filterVideos: 'Video',
    filterMine: 'Bài viết của tôi',
    filterFollowingEmpty: 'Chưa có bài viết nào từ người bạn đang theo dõi.',
    reactionPeople: 'Người đã thả {emoji}',
    reactionPeopleEmpty: 'Chưa có ai thả cảm xúc này.',
    reactionPeopleError: 'Không tải được danh sách người thả cảm xúc.',
    noFilteredResults: 'Không có bài viết nào trong mục này.',
    quickPhoto: 'Ảnh',
    quickVideo: 'Video',
    moreActions: 'Tùy chọn bài viết',
    videoBadge: 'Video · MP4',
    expandImage: 'Phóng to ảnh',
    filterGroupLabel: 'Lọc bài viết',
    lightboxLabel: 'Xem ảnh đầy đủ',
    closeModal: 'Đóng',
    activityTitle: 'Thông báo',
    activityUnreadLabel: 'Thông báo, {n} mục chưa đọc',
    activityMarkAllRead: 'Đánh dấu đã đọc',
    activityEmpty: 'Chưa có thông báo mới.',
    activityError: 'Chưa tải được thông báo.',
    activityReacted: '{name} đã thả cảm xúc vào bài viết của bạn',
    activityCommented: '{name} đã bình luận bài viết của bạn',
    activityRepliedNote: '{name} đã phản hồi ghi chú của bạn',
    activityAddedContact: '{name} đã thêm bạn vào danh bạ',
    activityFollowed: '{name} đã bắt đầu theo dõi bạn',
    justNow: 'Vừa xong',
    minutesAgo: '{count} phút trước',
    hoursAgo: '{count} giờ trước',
    daysAgo: '{count} ngày trước',
    messageAuthor: 'Nhắn tin',
    chatInboxHeading: 'Tin nhắn',
    chatThreadHeading: 'Trò chuyện',
    chatUnreadLabel: '{n} tin chưa đọc',
    chatNewChat: 'Nhắn mới',
    chatNewGroup: 'Nhóm mới',
    chatNewGroupTitle: 'Nhóm mới',
    chatNewGroupNameLabel: 'Tên nhóm',
    chatNewGroupMembersLabel: 'Thành viên',
    chatNewGroupCreate: 'Tạo nhóm',
    chatFriends: 'Bạn bè',
    friendSuggestions: 'Gợi ý kết bạn trên NexaChat',
    activityFriendRequest: '{name} đã gửi lời mời kết bạn',
    activityFriendAccepted: '{name} đã chấp nhận lời mời kết bạn',
    activityBannerViewRequest: 'Xem lời mời',
    activityBannerViewFriends: 'Xem bạn bè',
    chatFilterAll: 'Tất cả',
    chatFilterUnread: 'Chưa đọc',
    chatFilterArchived: 'Lưu trữ',
    chatFilterGroups: 'Nhóm',
    chatPinnedLabel: 'Đã ghim',
    chatArchiveBtn: 'Lưu trữ',
    chatCallAudioBtn: 'Gọi thoại',
    chatCallVideoBtn: 'Gọi video',
    chatGroupInfoBtn: 'Thông tin nhóm',
    chatLightboxDownload: 'Tải xuống',
    chatEmptyHeading: 'Chọn một cuộc trò chuyện',
    chatEmptyBody: 'Tin nhắn được đồng bộ tức thì với ứng dụng NexaChat trên điện thoại.',
    chatInboxEmptyTitle: 'Chưa có cuộc trò chuyện nào',
    chatInboxEmptyBody: 'Nhắn tin cho bạn bè để bắt đầu.',
    chatBackToInbox: 'Hộp thư',
    chatWallpaperBtn: 'Hình nền chat',
    wallpaperSampleIn: 'Cà phê nhé?',
    wallpaperSampleOut: 'Hẹn 9 giờ!',
    chatLoadOlder: 'Tải tin nhắn cũ hơn',
    chatAttach: 'Đính kèm',
    chatComposerLabel: 'Nhập tin nhắn',
    chatSend: 'Gửi',
    chatCancel: 'Hủy',
    chatRemoveAttachment: 'Gỡ tệp',
    chatAttachMenuFile: 'Tệp',
    chatAttachFile: 'Đính kèm tệp',
    chatAttachMenuLocation: 'Vị trí',
    locationDialogTitle: 'Gửi vị trí hiện tại',
    locationLabelHint: 'Nhãn (tùy chọn)',
    locationSendBtn: 'Gửi vị trí',
    deleteAccountLink: 'Xóa tài khoản',
    updateAvailableTitle: 'Đã có phiên bản NexaChat mới',
    updateAvailableBody: 'Phiên bản {latest} đã có trên trang web chính thức. Bản bạn đang dùng: {current}.',
    updateAvailableAction: 'Cập nhật trên trang web chính thức',
    updateAvailableLater: 'Để sau',
    locale: 'vi-VN',
  },
  en: {
    skip: 'Skip to content',
    title: 'NexaChat Social',
    signinTitle: 'Sign in',
    identifier: 'Phone number or verified email',
    password: 'Password',
    signinButton: 'Sign in',
    messagePrivacy: 'Privacy · When can an administrator read a message?',
    signingIn: 'Signing in…',
    signinFailed: 'Could not sign in. Check the account details and try again.',
    restoringSession: 'Checking your session…',
    signInConnection: 'Could not connect to NexaChat. Check your internet connection and try again.',
    signInUnavailable: 'Sign-in is currently unavailable. Try again later.',
    signInRateLimited: 'Too many sign-in attempts. Try again later.',
    signInWait: 'Too many sign-in attempts. Try again in {seconds} seconds.',
    signInLocked: 'Sign-in is temporarily locked after too many attempts. Try again later.',
    accountSuspended: 'This account is suspended.',
    resetSuccess: 'Password updated. Sign in with your new password.',
    signinValidation: 'Enter a phone number or email and the password.',
    sessionTitle: 'Signed-in session',
    signedInAs: '{name}',
    signout: 'Sign out',
    signingOut: 'Signing out…',
    confirmSignOut: 'Sign out of your account in this browser?',
    signedOut: 'Signed out in this browser.',
    signoutUnconfirmed: 'Signed out locally, but the server did not confirm session revocation.',
    composerTitle: 'What’s on your mind?',
    composerLabel: 'Post body',
    composerPlaceholder: 'Share a thought or update with the community…',
    mediaLabel: 'Photo or video',
    mediaPicker: 'Attach photo or video',
    mediaHelp: 'JPEG, PNG, or WebP images up to 4 MiB, or MP4 videos up to 25 MiB. Videos require a caption. Clips up to 90 seconds appear in Short videos.',
    mediaHelpImagesOnly: 'JPEG, PNG, or WebP up to 4 MiB. A photo can be posted alone.',
    mediaVideoDisabled: 'Video posting is temporarily off. You can still post photos.',
    unavailableTitle: 'Social is temporarily unavailable',
    socialDisabled: 'The web feed is currently turned off. Please check back later.',
    configUnavailable: 'Could not load the feed status. Check the connection and reload the page.',
    mediaRemove: 'Remove file',
    mediaTypeError: 'Only JPEG, PNG, WebP images or MP4 videos are accepted.',
    mediaSizeError: 'Image must be at most 4 MiB.',
    mediaScrubFailed: 'This image could not be processed safely for upload. Choose another JPEG, PNG, or WebP image.',
    mediaAnimatedUnsupported: 'Animated images are not supported for feed photos. Choose a still image.',
    videoSizeError: 'MP4 video must be at most 25 MiB.',
    videoNeedsCaption: 'A video needs a caption before posting.',
    uploading: 'Uploading…',
    uploadFailed: 'Could not upload the file. Try again when ready.',
    loadVideo: 'Load video',
    moreCaption: 'Show more', lessCaption: 'Show less',
    videoLoading: 'Loading video…',
    videoUnavailable: 'Could not load the video.',
    videoPlaybackFailed: 'Could not play this video. Try again.',
    retryVideo: 'Retry',
    videoAlt: 'Post video',
    postButton: 'Post',
    posting: 'Posting…',
    postPublished: 'Post published.',
    postPublishedFiltered: 'Post published. Clear active filters to see it in the feed.',
    postFailed: 'Could not create the post. Try again when ready.',
    postEmpty: 'Write something before posting.',
    postTooLong: 'Post cannot exceed 1000 characters.',
    postAudience: 'Who can see this?', postEveryone: 'Everyone', postFriends: 'Friends', postOnlyMe: 'Only me',
    restrictedFailed: 'Could not post for this audience. Your selection was not changed to public.',
    disclosure: 'Everyone on NexaChat can see posts by default. Friends are mutual contacts. Posts are not end-to-end encrypted.',
    feedTitle: 'Feed',
    refresh: 'Refresh',
    loadMore: 'Load more',
    loading: 'Loading…',
    empty: 'No posts yet. Be the first to share.',
    noSearchResults: 'No matching posts found.',
    searchPlaceholder: 'Search posts',
    searchAria: 'Search posts',
    clearSearch: 'Clear search',
    postLinkUnavailable: 'The linked post is no longer available.',
    authorFilterLabel: 'Filtering by: {name}',
    clearAuthorFilter: 'Clear author filter',
    originalClipPost: 'Original post',
    exitOriginalClip: 'Return to feed',
    feedError: 'Could not load the feed. Try again later.',
    commentsError: 'Could not load comments.',
    retry: 'Retry',
    sessionExpired: 'The session expired. Sign in again to continue.',
    like: 'Like', liked: 'Liked',
    comments: '{count} comments',
    commentsOne: '1 comment',
    commentsZero: 'Comments',
    commentEmpty: 'No comments yet.',
    commentLabel: 'Write a comment',
    replyComment: 'Reply', replyTarget: 'Replying to {name}', cancelReply: 'Cancel reply',
    commentPlaceholder: 'Write a comment…',
    commentButton: 'Send comment',
    commenting: 'Sending…',
    commentPosted: 'Comment posted.',
    commentFailed: 'Could not send the comment.',
    commentUnconfirmed: 'Could not confirm your comment. Try sending it again.',
    commentRateLimited: 'You sent too many comments. Try again later.',
    commentUnconfirmedRateLimited: 'Could not confirm your comment. Wait before trying again.',
    commentValidation: 'Write a comment before sending.',
    commentTooLong: 'Comment cannot exceed 500 characters.',
    share: 'Share',
    copied: 'Link copied.',
    shareFailed: 'Could not share the link. Please try again.',
    edit: 'Edit',
    save: 'Save',
    saving: 'Saving…',
    edited: '(edited)',
    editFailed: 'Could not save changes.',
    editEmpty: 'Content cannot be blank.',
    delete: 'Delete',
    report: 'Report',
    confirmDeletePost: 'Delete this post? It disappears for everyone.',
    confirmDeleteComment: 'Delete this comment?',
    deleted: 'Deleted.',
    deleteFailed: 'Could not delete.',
    reactionFailed: 'Could not update the reaction.',
    imageUnavailable: 'Could not load the image.',
    imageAlt: 'Post image',
    photoSetLabel: 'Post photos ({count})',
    viewPhoto: 'View photo {index} of {count}',
    photoAlt: 'Post photo {index} of {count}',
    reportTitle: 'Report content',
    reportReason: 'Reason',
    reportDetailsLabel: 'Additional details (optional)',
    reportDetailsPlaceholder: 'Add context if helpful…',
    cancel: 'Cancel',
    close: 'Close',
    reportSubmit: 'Send report',
    reporting: 'Sending report…',
    reportSent: 'Report sent.',
    reportFailed: 'Could not send the report.',
    reportUnavailable: 'This note expired or is no longer available to you.',
    reportNoteChanged: 'This note changed. Close this report and reopen the note before reporting.',
    reasonSpam: 'Spam',
    reasonHarassment: 'Harassment',
    reasonViolence: 'Violence',
    reasonSexual: 'Sexual content',
    reasonScam: 'Scam',
    reasonOther: 'Other',
    authorPostCount: '{count} posts',
    authorPostCountOne: '1 post',
    authorProfileError: 'Could not load author profile.',
    filterByAuthor: 'Filter by author',
    authorPageTitle: 'Profile',
    authorBack: 'Back',
    followersLabel: 'Followers',
    followingLabel: 'Following',
    followBtn: 'Follow',
    followingLabelBtn: 'Following',
    followActionFailed: 'Could not update follow status.',
    friendAdd: 'Add friend',
    friendSentCancel: 'Requested · Cancel',
    friendAccept: 'Accept',
    friendDecline: 'Decline',
    friendFriends: 'Friends',
    friendFollowsYou: 'Follows you',
    friendActionFailed: 'Could not update friend request.',
    contactAliasLabel: 'Nickname',
    contactAliasPlaceholder: 'e.g. Boss, Big Sis…',
    contactAliasSave: 'Save',
    contactAliasSaving: 'Saving…',
    contactAliasSaved: 'Nickname saved.',
    contactAliasFailed: 'Could not save nickname. Please try again.',
    profileTabsLabel: 'Profile content',
    profileTabPosts: 'Posts',
    profileTabShorts: 'Short videos',
    profilePostsEmpty: 'No posts yet.',
    profileShortsEmpty: 'No short videos yet.',
    profileContentError: 'Could not load user content.',
    followersEmpty: 'No followers yet.',
    followingEmpty: 'Not following anyone yet.',
    connectionsError: 'Could not load this list.',
    postLikesCount: '{count} reactions',
    postCommentsCount: '{count} comments',
    profilePostBadge: 'Post',
    themeToDark: 'Switch to dark theme',
    themeToLight: 'Switch to light theme',
    basicSettings: 'Settings',
    basicSettingsTitle: 'Settings',
    noticesTitle: 'Account notices',
    noticesClose: 'Close',
    noticesLoading: 'Loading notices…',
    noticesEmpty: 'No moderation or account notices yet.',
    noticesError: 'Could not load account notices.',
    noticesMarkRead: 'Mark as read',
    noticesUnreadBadge: 'Unread',
    settingsLanguage: 'Language',
    settingsTheme: 'Appearance',
    appColor: 'App color',
    appColorPlum: 'Plum',
    appColorIndigo: 'Indigo',
    appColorBlue: 'Blue',
    appColorTeal: 'Teal',
    appColorGreen: 'Green',
    appColorAmber: 'Amber',
    appColorRose: 'Rose',
    appColorSlate: 'Slate',
    themeDark: 'Dark',
    themeLight: 'Light',
    navFeed: 'Feed',
    navMessages: 'Chats',
    navShorts: 'Short videos',
    navFriends: 'Friends', navProfile: 'Profile', navClips: 'Clips',
    navMainLabel: 'Main navigation',
    headerActionsLabel: 'Settings',
    chatWorkspaceLabel: 'Chats',
    chatInboxPaneLabel: 'Conversations',
    filterAll: 'All',
    filterFollowing: 'Following',
    filterPhotos: 'Photos',
    filterVideos: 'Videos',
    filterMine: 'My posts',
    filterFollowingEmpty: 'No posts from people you follow yet.',
    reactionPeople: 'People who reacted with {emoji}',
    reactionPeopleEmpty: 'No one has used this reaction yet.',
    reactionPeopleError: 'Could not load people who reacted.',
    noFilteredResults: 'No posts match this tab yet.',
    quickPhoto: 'Photo',
    quickVideo: 'Video',
    moreActions: 'Post options',
    videoBadge: 'Video · MP4',
    expandImage: 'View photo',
    filterGroupLabel: 'Filter posts',
    lightboxLabel: 'Full-size photo view',
    closeModal: 'Close',
    activityTitle: 'Notifications',
    activityUnreadLabel: 'Notifications, {n} unread',
    activityMarkAllRead: 'Mark all read',
    activityEmpty: 'No notifications yet.',
    activityError: 'Could not load notifications.',
    activityReacted: '{name} reacted to your post',
    activityCommented: '{name} commented on your post',
    activityRepliedNote: '{name} replied to your note',
    activityAddedContact: '{name} added you as a contact',
    activityFollowed: '{name} started following you',
    justNow: 'Just now',
    minutesAgo: '{count}m ago',
    hoursAgo: '{count}h ago',
    daysAgo: '{count}d ago',
    messageAuthor: 'Message',
    chatInboxHeading: 'Messages',
    chatThreadHeading: 'Chat',
    chatUnreadLabel: '{n} unread messages',
    chatNewChat: 'New chat',
    chatNewGroup: 'New group',
    chatNewGroupTitle: 'New group',
    chatNewGroupNameLabel: 'Group name',
    chatNewGroupMembersLabel: 'Members',
    chatNewGroupCreate: 'Create group',
    chatFriends: 'Friends',
    friendSuggestions: 'Find friends on NexaChat',
    activityFriendRequest: '{name} sent you a friend request',
    activityFriendAccepted: '{name} accepted your friend request',
    activityBannerViewRequest: 'View request',
    activityBannerViewFriends: 'View friends',
    chatFilterAll: 'All',
    chatFilterUnread: 'Unread',
    chatFilterArchived: 'Archived',
    chatFilterGroups: 'Groups',
    chatPinnedLabel: 'Pinned',
    chatArchiveBtn: 'Archive',
    chatCallAudioBtn: 'Voice call',
    chatCallVideoBtn: 'Video call',
    chatGroupInfoBtn: 'Group info',
    chatLightboxDownload: 'Download',
    chatEmptyHeading: 'Select a conversation',
    chatEmptyBody: 'Messages stay synchronized live with your NexaChat mobile app.',
    chatInboxEmptyTitle: 'No conversations yet',
    chatInboxEmptyBody: 'Message a friend to get started.',
    chatBackToInbox: 'Inbox',
    chatWallpaperBtn: 'Chat wallpaper',
    wallpaperSampleIn: 'Coffee?',
    wallpaperSampleOut: 'See you at 9!',
    chatLoadOlder: 'Load older messages',
    chatAttach: 'Attach',
    chatComposerLabel: 'Write a message',
    chatSend: 'Send',
    chatCancel: 'Cancel',
    chatRemoveAttachment: 'Remove file',
    chatAttachMenuFile: 'File',
    chatAttachFile: 'Attach file',
    chatAttachMenuLocation: 'Location',
    locationDialogTitle: 'Send current location',
    locationLabelHint: 'Label (optional)',
    locationSendBtn: 'Send location',
    deleteAccountLink: 'Delete account',
    updateAvailableTitle: 'A new NexaChat version is available',
    updateAvailableBody: 'Version {latest} is now available on the official website. You are using {current}.',
    updateAvailableAction: 'Update on the official website',
    updateAvailableLater: 'Later',
    locale: 'en-US',
  },
};

let client = null;
let notesPanel = null;
let shortVideos = null;
let socialAuth = null;
let socialAccount = null;
let socialBots = null;
let appearance = null;
let preferences = null;
let noticesUi = null;
let socialChat = null;
let home = null;
let els = {};
let lang = 'vi';
let account = null;
let activeWorkspaceView = 'feed';
let chatUnreadCount = 0;
let chatUnreadSummarySeq = 0;
let pendingHashChat = null;
let posts = [];
let nextCursor = null;
let feedLoading = false;
let feedAutoLoadPaused = false;
let feedAutoLoadObserver = null;
let feedRendered = false;
let feedRequestSeq = 0;
let searchQuery = '';
let searchDebounceTimer = null;
let authorFilter = null;
let focusedPostId = null;
let pendingHashPostId = null;
let pendingHashPostSeq = 0;
let media;
let composer;
let activity;
let activityBanner;
let comments;
let reports;
let authors;
let reactions;

let cardStatuses = new Map();
let editingPosts = new Map();
let openMoreMenus = new Set();
let feedMediaFilter = 'all';

let activityTimer = null;
const NOTIFICATION_POLL_MS = 30000;
// While STOMP is live the 30 s foreground tick reconciles conversations and
// activity unread counts every 4 minutes instead of re-fetching both per tick.
const REALTIME_RECONCILE_TICKS = 8;
let notificationTick = 0;

let uiEpoch = 0;

// Runtime feature state. 'loading' is the boot value: every interactive
// panel stays hidden until the public config proves the surface enabled —
// an unreachable or malformed config fails closed to 'unavailable'.
let surfaceState = 'loading';
let featureConfig = null;
let updateNotice = null;
let configRequest = 0;
let pendingRestore = null;
let lastBootstrapVisualSignature = null;
// True only between startup and the first restore/config outcome when the
// signed-in hint was present; drives the no-private-data workspace skeleton
// and the matching pre-restore header chrome. Mirrors data-signed-in-hint.
let startupHintPending = false;
// The friends rail stays held until the sibling notes panel has hydrated once,
// so the notes card arriving never pushes the friends card down.
let railHydrationPending = false;
let railNotesSettled = false;
let railHomeSettled = false;
let railReleaseTimer = null;

let env = {};

// Heavy features (chat, Shorts, notes, account, author/report dialogs) are
// dynamic imports loaded on demand or on idle after the first feed paint, so
// the signed-out auth shell stays small. Each app initialization gets a fresh
// generation; late imports from an older document are discarded.
let feedContext = null;
let appOverrides = {};
let signedInOptions = {};
let lazyEpoch = 0;
let lazyCache = Object.create(null);
const lazyPending = new Set();
let idlePrefetchHandle = null;
let idlePrefetchUsesIdle = false;
let lazyPrefetched = false;
let idlePrefetchPolicy = null;
let intentPrefetchBindings = [];
let chatViewSeq = 0;
let chatAppliedViewSeq = 0;
let chatViewRequest = null;

// Feature CSS stays off the signed-out critical path. Each sheet keeps its
// original cascade position relative to the core stylesheets (anchor href), so
// both the static core order and the lazily injected order match.
const LAZY_STYLES = {
  shorts: [
    ['/social/v/ccb432b81848/social/styles/shorts.css', '/social/v/ccb432b81848/social/styles/feed.css'],
  ],
  chat: [
    ['/social/v/ccb432b81848/social/styles/thread.css', '/social/v/ccb432b81848/social/styles/compact.css'],
    ['/social/v/ccb432b81848/social/styles/emoji-picker.css', '/social/v/ccb432b81848/social/styles/media.css'],
    ['/social/v/ccb432b81848/social/styles/emoji-shortcuts.css', '/social/v/ccb432b81848/social/styles/media.css'],
    ['/social/v/ccb432b81848/social/styles/groups.css', '/social/v/ccb432b81848/social/home.css'],
    ['/social/v/ccb432b81848/social/group-info.css', '/social/v/ccb432b81848/assets/app-color.css'],
    ['/social/v/ccb432b81848/social/group-call.css', '/social/v/ccb432b81848/assets/app-color.css'],
    ['/social/v/ccb432b81848/social/chat-settings.css', null],
  ],
};
let stylePromises = Object.create(null);

function canAwaitStyleLoads() {
  return env.window?.document === env.document;
}

function ensureStyles(kind) {
  const specs = LAZY_STYLES[kind] || [];
  const doc = env.document;
  if (!specs.length || !doc?.createElement || typeof doc.querySelectorAll !== 'function') {
    return Promise.resolve();
  }
  const head = doc.head || doc.documentElement;
  if (!head) return Promise.resolve();
  const waits = [];
  for (const [href, anchor] of specs) {
    if (!stylePromises[href]) {
      const link = doc.createElement('link');
      link.setAttribute('rel', 'stylesheet');
      link.setAttribute('href', href);
      link.setAttribute('data-lazy-style', href);
      const loaded = new Promise((resolve) => {
        let done = false;
        let timer = null;
        const finish = () => {
          if (done) return;
          done = true;
          if (timer != null) clearTimeout(timer);
          resolve();
        };
        if (canAwaitStyleLoads()) {
          link.addEventListener('load', finish);
          link.addEventListener('error', finish);
          timer = setTimeout(finish, 4000);
        }
        const links = Array.from(doc.querySelectorAll('link'));
        const anchorEl = anchor ? links.find((el) => el.getAttribute?.('rel') === 'stylesheet'
          && el.getAttribute?.('href') === anchor) : null;
        if (anchorEl?.parentNode) anchorEl.parentNode.insertBefore(link, anchorEl);
        else head.appendChild(link);
        // The lightweight Node DOM shim has no resource loader; resolve at once
        // so feature tests exercise on-demand initialization without hanging.
        if (!canAwaitStyleLoads()) finish();
      });
      stylePromises[href] = loaded;
    }
    waits.push(stylePromises[href]);
  }
  return Promise.all(waits).then(() => undefined);
}

function $(id) {
  return env.document.getElementById(id);
}

function t(key, values = {}) {
  const dict = resolveCopy(TEXT, lang, 'app');
  let value = (dict && dict[key]) || TEXT.en[key] || TEXT.vi[key] || key;
  for (const [name, replacement] of Object.entries(values)) {
    value = value.replaceAll(`{${name}}`, String(replacement));
  }
  return value;
}

function setStatus(element, key, info = false, values = {}) {
  if (!element) {
    return;
  }
  element.removeAttribute('data-auth-status-key');
  element.removeAttribute('data-auth-status-values');
  element.dataset.statusKey = key || '';
  if (Object.keys(values).length) element.dataset.statusValues = JSON.stringify(values);
  else element.removeAttribute('data-status-values');
  element.textContent = key ? t(key, values) : '';
  element.classList.toggle('info', info);
}

function setCardStatus(postId, key, info = false) {
  if (!postId) {
    return;
  }
  if (key) {
    cardStatuses.set(postId, { key, info: Boolean(info) });
  } else {
    cardStatuses.delete(postId);
  }
  const card = findCardForPost(postId);
  const statusEl = card && card.querySelector('.post-card-status');
  if (statusEl) {
    setStatus(statusEl, key, Boolean(info));
  }
}

function postIdFromHash(hash) {
  const match = typeof hash === 'string'
    && hash.match(/^#post-([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$/i);
  return match ? match[1].toLowerCase() : null;
}

function chatTargetFromHash(hash) {
  if (typeof hash !== 'string') return null;
  if (hash === '#chat') return { open: true, conversationId: null };
  const match = hash.match(/^#chat\/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$/i);
  if (match) return { open: true, conversationId: match[1].toLowerCase() };
  return null;
}

function updateChatUnreadChrome(count) {
  chatUnreadCount = Math.max(0, Number(count || 0));
  const label = chatUnreadCount > 99 ? '99+' : String(chatUnreadCount);
  const hasUnread = chatUnreadCount > 0;
  home?.unread(chatUnreadCount);
  if (els.chatUnreadBadge) {
    els.chatUnreadBadge.textContent = label;
    els.chatUnreadBadge.hidden = !hasUnread;
    if (hasUnread) els.chatUnreadBadge.setAttribute('aria-label', t('chatUnreadLabel', { n: chatUnreadCount }));
    else els.chatUnreadBadge.removeAttribute('aria-label');
  }
  if (env?.document) {
    env.document.title = hasUnread ? `(${label}) ${t('title')}` : t('title');
  }
}

function chatConversationHidden(conv) {
  const userId = account?.id;
  const convId = conv?.id;
  if (!userId || !convId) return false;
  let raw = null;
  try {
    raw = env.localStorage?.getItem?.(`nexachat.chat.removed.v1.${userId}.${convId}`);
  } catch {
    raw = null;
  }
  if (raw == null || !/^\d+$/.test(raw)) return false;
  return (conv.lastMessage?.seq ?? 0) <= Number(raw);
}

// Lightweight badge summary for users who stay on the Feed without loading the
// Chat module: one small read on sign-in/focus and an occasional reconcile,
// never the Chat module graph or contacts. Once Chat is loaded it owns the
// badge through STOMP and computeTotalUnread().
async function refreshChatUnreadSummary() {
  if (!account || !client || surfaceState !== 'enabled' || socialChat) return;
  if (typeof client.listConversations !== 'function') return;
  const owner = client;
  const epoch = uiEpoch;
  const seq = ++chatUnreadSummarySeq;
  try {
    const data = await owner.listConversations({ limit: 50 });
    if (owner !== client || epoch !== uiEpoch || seq !== chatUnreadSummarySeq || socialChat) return;
    if (!Array.isArray(data)) return;
    let total = 0;
    for (const conv of data) {
      if (!conv || conv.muted || conv.archived || chatConversationHidden(conv)) continue;
      total += Math.max(0, Number(conv.unreadCount || 0));
    }
    updateChatUnreadChrome(total);
  } catch {
    // Best-effort summary; Chat hydration reports inbox errors once opened.
  }
}

function setLogoutLabel(labelText) {
  if (!els.logoutButton) return;
  const span = els.logoutButton.querySelector?.('.header-signout-label');
  if (span) {
    span.textContent = labelText;
    els.logoutButton.setAttribute('aria-label', labelText);
  } else {
    els.logoutButton.textContent = labelText;
  }
}

function createSvgIcon(pathD, className = 'action-pill-icon') {
  const svgNs = (typeof env.document?.querySelector === 'function'
    && env.document.querySelector('svg')?.namespaceURI) || null;
  if (!svgNs || typeof env.document?.createElementNS !== 'function') {
    return null;
  }
  const svg = env.document.createElementNS(svgNs, 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('aria-hidden', 'true');
  svg.setAttribute('focusable', 'false');
  svg.setAttribute('class', className);
  const path = env.document.createElementNS(svgNs, 'path');
  path.setAttribute('fill', 'currentColor');
  path.setAttribute('d', pathD);
  svg.append(path);
  return svg;
}

function focusEditReturnTarget(article) {
  const editBtn = article.querySelector('[data-action="edit"]');
  if (!editBtn) return;
  const dropdown = editBtn.closest?.('.post-more-dropdown');
  if (dropdown && dropdown.hidden && typeof env.window?.getComputedStyle === 'function') {
    article.querySelector('.post-more-trigger')?.focus?.();
  } else {
    editBtn.focus?.();
  }
}

function refreshVisibleRelativeTimes() {
  const nodes = typeof env.document.querySelectorAll === 'function'
    ? env.document.querySelectorAll('.post-time[datetime]') : [];
  for (const node of nodes || []) {
    const iso = node.getAttribute?.('datetime') || node.dateTime || '';
    if (!iso) continue;
    const next = formatRelativeTime(iso, lang);
    if (next && node.textContent !== next) node.textContent = next;
  }
}

function railHoldActive() {
  return railHydrationPending && Boolean(account) && surfaceState === 'enabled' && activeWorkspaceView === 'feed';
}

function syncRailHold() {
  const hold = railHoldActive();
  home?.holdRail?.(hold);
  if (hold) {
    if (railReleaseTimer == null && typeof env.window?.setTimeout === 'function') {
      // Bounded fallback: idle prefetch waits up to IDLE_PREFETCH_TIMEOUT_MS
      // (3 s) plus the first notes request, so 8 s covers a slow device while
      // guaranteeing the rail can never stay hidden on a failed prefetch.
      railReleaseTimer = env.window.setTimeout(() => {
        railReleaseTimer = null;
        if (railHoldActive()) releaseHomeRail();
      }, 8000) ?? null;
    }
  } else if (railReleaseTimer != null) {
    env.window?.clearTimeout?.(railReleaseTimer);
    railReleaseTimer = null;
  }
}

function releaseHomeRail() {
  railHydrationPending = false;
  syncRailHold();
}

function maybeReleaseHomeRail() {
  if (!railHydrationPending) return;
  if (railNotesSettled && railHomeSettled) releaseHomeRail();
}

function markHomeSettled() {
  railHomeSettled = true;
  maybeReleaseHomeRail();
}

function markNotesSettled() {
  railNotesSettled = true;
  maybeReleaseHomeRail();
}

function beginRailHydration() {
  railHydrationPending = true;
  railNotesSettled = false;
  railHomeSettled = false;
}

function resetRailHydration() {
  railHydrationPending = false;
  railNotesSettled = false;
  railHomeSettled = false;
  syncRailHold();
}

function checkNotifications(force = false) {
  if (env.document.hidden) return;
  notificationTick += 1;
  // Refresh relative times locally, including after a background tab resumes.
  refreshVisibleRelativeTimes();
  if (activeWorkspaceView === 'chat') socialChat?.refreshTimes?.();
  const realtimeLive = socialChat?.isRealtimeConnected?.() === true;
  const reconcile = force || !realtimeLive || notificationTick % REALTIME_RECONCILE_TICKS === 0;
  if (reconcile) {
    // Peer avatars can change server-side; refresh the inbox and open thread
    // header on the same visible tick. An intent-prefetched but never opened
    // chat module stays free of inbox requests.
    if (account && surfaceState === 'enabled'
        && (activeWorkspaceView === 'chat' || socialChat?.isInboxHydrated?.())) {
      void socialChat?.refreshInbox?.();
    }
    activity?.poll?.();
  }
  if (force) {
    void home?.refresh();
    void refreshChatUnreadSummary();
    refreshNotesPanel();
    return;
  }
  if (!realtimeLive) {
    // STOMP is not live: keep the original 30 s friends/notes cadence.
    void home?.refresh();
    if (notificationTick % 4 === 0) void refreshChatUnreadSummary();
    return;
  }
  // STOMP is live: coalesce the lightweight friends and notes refresh into
  // alternating 60 s ticks (one request per tick).
  if (notificationTick % 2 === 1) void home?.refresh();
  else refreshNotesPanel();
}

function setPlaceholderInert(element, placeholder) {
  if (!element?.setAttribute) return;
  if (placeholder) {
    element.setAttribute('inert', '');
    element.setAttribute('aria-hidden', 'true');
  } else {
    element.removeAttribute?.('inert');
    element.removeAttribute?.('aria-hidden');
  }
}

function applyWorkspaceViewChrome() {
  const member = surfaceState === 'enabled' && Boolean(account);
  // While the signed-in hint restore is in flight, keep the final header
  // navigation geometry in place (inert) and reserve the friends/notes rail.
  const hintPlaceholder = startupHintPending && !member && surfaceState !== 'disabled' && surfaceState !== 'unavailable';
  const isChat = member && activeWorkspaceView === 'chat';
  if (els.headerNavTabs) els.headerNavTabs.hidden = !member;
  setPlaceholderInert(els.headerNavTabs, hintPlaceholder);
  if (els.navTabFeed) {
    els.navTabFeed.classList.toggle('is-active', !isChat);
    els.navTabFeed.setAttribute('aria-pressed', String(!isChat));
  }
  if (els.navTabChat) {
    els.navTabChat.classList.toggle('is-active', isChat);
    els.navTabChat.setAttribute('aria-pressed', String(isChat));
  }
  if (els.navTabShorts) {
    const showShorts = (member || hintPlaceholder) && featureConfig?.shortVideosVisible !== false;
    els.navTabShorts.hidden = !showShorts;
  }
  if (els.workspace) {
    els.workspace.dataset.activeView = isChat ? 'chat' : 'feed';
  }
  if (els.feedControls) els.feedControls.hidden = !member || isChat;
  if (els.shortsButton) {
    // The feed heading shortcut must exist from the first signed-in frame;
    // waiting for the lazy Shorts module to unhide it shifted the mobile row.
    els.shortsButton.hidden = !(member && featureConfig?.shortVideosVisible !== false);
  }
  if (els.composer) els.composer.hidden = !member || isChat;
  if (els.contextPanel) els.contextPanel.hidden = !member || isChat;
  home?.setViewer(member ? account : null, !isChat);
  syncRailHold();
  if (els.workspaceStream) els.workspaceStream.hidden = !member || isChat;
  if (els.feedPanel) els.feedPanel.hidden = !member || isChat;
  syncFeedAutoLoadObserver();
}

function revealLinkedPost(postId) {
  if (!postId || !els.feedList) return false;
  const card = findCardForPost(postId);
  if (!card) return false;
  for (const prev of els.feedList.querySelectorAll('.post-card.is-linked-post')) {
    prev.classList.remove('is-linked-post');
  }
  card.classList.add('is-linked-post');
  if (typeof card.scrollIntoView === 'function') {
    const reduceMotion = env.window?.matchMedia?.('(prefers-reduced-motion: reduce)')?.matches === true;
    card.scrollIntoView({ behavior: reduceMotion ? 'auto' : 'smooth', block: 'center' });
  }
  return true;
}

function resetFiltersForPermalink() {
  let changed = false;
  if (focusedPostId) {
    focusedPostId = null;
    changed = true;
  }
  if (authorFilter) {
    authorFilter = null;
    changed = true;
  }
  if (searchQuery) {
    searchQuery = '';
    if (els.feedSearchInput) els.feedSearchInput.value = '';
    if (els.feedSearchClear) els.feedSearchClear.hidden = true;
    changed = true;
  }
  if (feedMediaFilter !== 'all') {
    setMediaFilter('all');
    changed = true;
  }
  if (changed) renderAuthorFilterChip();
  return changed;
}

async function resolvePendingHashPost() {
  const postId = pendingHashPostId;
  if (!postId || !account || !els.feedList) return;
  if (revealLinkedPost(postId)) {
    pendingHashPostId = null;
    clearPermalinkUnavailableStatus();
    return;
  }
  // The target may already be loaded but hidden by a client-side filter, a
  // search, an author scope, or the focused Shorts clip. Clearing those keeps
  // the loaded feed intact and makes the permalink card visible.
  if (posts.some((post) => post && post.id === postId)) {
    if (resetFiltersForPermalink()) {
      reconcileFeed();
      setStatus(els.feedStatus, visiblePostsStatusKey(), !visiblePostsCount());
    }
    if (revealLinkedPost(postId)) {
      pendingHashPostId = null;
      clearPermalinkUnavailableStatus();
      return;
    }
  }
  const epoch = uiEpoch;
  const seq = ++pendingHashPostSeq;
  try {
    // #post-<id> links can point outside the first page or a server-side
    // filter, so fetch the single post the same way focusedPostId does.
    const post = await client.request(`/posts/${encodeURIComponent(postId)}`);
    if (epoch !== uiEpoch || seq !== pendingHashPostSeq || pendingHashPostId !== postId || !account) return;
    if (!post || typeof post !== 'object' || post.id !== postId) {
      throw new SocialApiError(404, null);
    }
    if (featureConfig?.shortVideosVisible === false && shortVideo(post)) {
      pendingHashPostId = null;
      setStatus(els.feedStatus, 'postLinkUnavailable', true);
      return;
    }
    resetFiltersForPermalink();
    posts = posts.some((item) => item && item.id === postId)
      ? posts.map((item) => (item.id === postId ? post : item))
      : [post].concat(posts);
    pruneMedia();
    reconcileFeed();
    setStatus(els.feedStatus, visiblePostsStatusKey(), !visiblePostsCount());
    pendingHashPostId = null;
    revealLinkedPost(postId);
  } catch (error) {
    if (epoch !== uiEpoch || seq !== pendingHashPostSeq || pendingHashPostId !== postId) return;
    pendingHashPostId = null;
    if (error instanceof SocialSessionError) {
      expireSession();
      return;
    }
    if (error instanceof SocialApiError && (error.status === 403 || error.status === 404)) {
      setStatus(els.feedStatus, 'postLinkUnavailable', true);
      return;
    }
    await handleError(error, 'feedError', els.feedStatus);
  }
}

function clearPermalinkUnavailableStatus() {
  if (els.feedStatus?.dataset?.statusKey === 'postLinkUnavailable') {
    setStatus(els.feedStatus, visiblePostsStatusKey(), !visiblePostsCount());
  }
}

function clearLoginPassword() {
  els.loginPassword.value = '';
  els.loginPassword.removeAttribute('aria-invalid');
  els.loginIdentifier.removeAttribute('aria-invalid');
}

// Single arbiter of which coarse panels the surface state allows. When the
// surface is not enabled the interactive panels hide and the localized
// unavailable state shows instead; a published announcement stays visible
// either way, because it usually explains the state.
function applySurfaceState() {
  const enabled = surfaceState === 'enabled';
  const member = enabled && Boolean(account);
  const loading = surfaceState === 'loading';
  // Returning member with a startup hint: keep the welcome shell hidden and
  // show only the static workspace skeleton until restore resolves.
  const startupSkeleton = startupHintPending && !member;
  if (!member) activityBanner?.clear?.();
  notesPanel?.setEnabled(member);
  shortVideos?.setEnabled(member && featureConfig?.shortVideosVisible !== false);
  openPendingClipDeepLink();
  socialChat?.setEnabled(member);
  els.welcome.hidden = member || startupSkeleton;
  els.welcomeLoading.hidden = !loading || startupSkeleton;
  els.workspace.hidden = !member && !startupSkeleton;
  if (els.workspaceSkeleton) els.workspaceSkeleton.hidden = !startupSkeleton;
  els.unavailablePanel.hidden = enabled || loading;
  els.signedOut.hidden = !enabled || member;
  els.session.hidden = !member;
  // The real header session slot is shown (hidden + inert) during the hint so
  // its fixed width pins the actions in place before the member name exists.
  setPlaceholderInert(els.session, startupSkeleton);
  els.composer.hidden = !member;
  els.feedPanel.hidden = !member;
  applyWorkspaceViewChrome();
  if (!enabled) {
    if (!loading) clearLoginPassword();
    if (surfaceState === 'disabled') {
      editingPosts.clear();
      comments.cancelEdits();
    }
    setStatus(els.unavailableBody, surfaceState === 'disabled' ? 'socialDisabled'
      : surfaceState === 'unavailable' ? 'configUnavailable' : '');
    return;
  }
  setStatus(els.unavailableBody, '');
}

function renderAnnouncement() {
  const announcement = featureConfig && featureConfig.announcement;
  if (!announcement) {
    els.announcementCard.hidden = true;
    return;
  }
  els.announcementTitle.textContent = lang === 'en' ? announcement.titleEn : announcement.titleVi;
  els.announcementBody.textContent = lang === 'en' ? announcement.bodyEn : announcement.bodyVi;
  els.announcementCard.hidden = false;
}

function renderUpdateNotice() {
  const desktopVersion = env.window?.nexachatDesktop?.appVersion;
  // Only installed clients have an installer to update. Browsers load the hosted release.
  const notice = featureConfig && desktopVersion ? resolveUpdateNotice({
    appUpdate: featureConfig.appUpdate,
    desktopVersion,
    storage: env.localStorage,
  }) : null;
  updateNotice = notice;
  if (!els.updateBanner
      || !els.updateBannerTitle
      || !els.updateBannerBody
      || !els.updateBannerAction
      || !els.updateBannerLater) {
    return;
  }
  if (!notice) {
    els.updateBanner.hidden = true;
    return;
  }
  els.updateBannerTitle.textContent = t('updateAvailableTitle');
  els.updateBannerBody.textContent = t('updateAvailableBody', {
    latest: notice.latestVersionName,
    current: notice.currentVersion,
  });
  els.updateBannerAction.textContent = t('updateAvailableAction');
  els.updateBannerAction.href = officialDownloadUrl(lang);
  els.updateBannerLater.textContent = t('updateAvailableLater');
  els.updateBanner.hidden = false;
}

function dismissUpdateNotice() {
  if (updateNotice) {
    snoozeUpdateNotice(env.localStorage, updateNotice.latestVersionCode);
  }
  updateNotice = null;
  if (els.updateBanner) {
    els.updateBanner.hidden = true;
  }
}

function navigateToOfficialDownload() {
  const url = officialDownloadUrl(lang);
  try {
    if (typeof env.window?.location?.assign === 'function') {
      env.window.location.assign(url);
      return;
    }
    env.window?.open?.(url, '_blank', 'noopener');
  } catch {
    // The static href still points at the official page if navigation is unavailable.
  }
}

// New video uploads can be switched off independently: the picker then
// accepts images only and the help text says so. Existing feed videos keep
// playing regardless — the switch never gates reads.
function applyVideoGate() {
  const videoOff = Boolean(featureConfig) && !featureConfig.videoUploadsEnabled;
  const acceptValue = videoOff
    ? 'image/jpeg,image/png,image/webp'
    : 'image/jpeg,image/png,image/webp,video/mp4';
  els.postMedia.accept = acceptValue;
  els.postMedia.setAttribute?.('accept', acceptValue);
  els.mediaHelp.dataset.i18n = videoOff ? 'mediaHelpImagesOnly' : 'mediaHelp';
  if (els.composerQuickVideo) {
    els.composerQuickVideo.hidden = videoOff;
    els.composerQuickVideo.disabled = videoOff;
  }
}

function readSignedInHint() {
  try {
    return env.localStorage?.getItem(SIGNED_IN_HINT_KEY) === '1';
  } catch {
    return false;
  }
}

// Keep the pre-paint hint attribute on <html> until the first sign-in or a
// restore failure/config-disabled outcome. The CSS keyed on it only paints
// inert geometry (header slots and the workspace-shaped skeleton), so the
// signed-in workspace swap happens in a single frame without layout shift.
function setStartupHintPending(value) {
  startupHintPending = Boolean(value);
  if (startupHintPending) {
    env.document?.documentElement?.setAttribute?.('data-signed-in-hint', '');
  } else {
    env.document?.documentElement?.removeAttribute?.('data-signed-in-hint');
  }
}

function rememberSignedInHint() {
  try {
    if (env.localStorage?.getItem(SIGNED_IN_HINT_KEY) !== '1') {
      env.localStorage?.setItem(SIGNED_IN_HINT_KEY, '1');
    }
  } catch {
    // Storage can be unavailable in privacy mode; the hint is optional.
  }
}

function forgetSignedInHint() {
  try {
    env.localStorage?.removeItem?.(SIGNED_IN_HINT_KEY);
  } catch {
    // Ignore storage errors; the in-memory state still falls back to welcome.
  }
}

function readStoredTheme() {
  try {
    const canonical = env.localStorage && env.localStorage.getItem(THEME_KEY);
    if (canonical === 'dark' || canonical === 'light') return canonical;
    const legacy = env.localStorage && env.localStorage.getItem(LEGACY_THEME_KEY);
    if (legacy === 'dark' || legacy === 'light') {
      try { env.localStorage.setItem(THEME_KEY, legacy); } catch { /* Read-only storage still restores. */ }
      return legacy;
    }
  } catch {
    // Storage can be unavailable in privacy mode.
  }
  return null;
}

function systemTheme() {
  try {
    if (env.window?.matchMedia?.('(prefers-color-scheme: dark)')?.matches === true) {
      return 'dark';
    }
  } catch {
    // Unsupported media queries fall back to light.
  }
  return 'light';
}

function resolveTheme() {
  return readStoredTheme() || systemTheme();
}

function reportDesktopPreference(channel, value) {
  try {
    env.window?.nexachatDesktop?.[channel]?.(value);
  } catch {
    // The Desktop bridge is optional and must never block the UI.
  }
}

function isDarkActive() {
  return env.document.documentElement.getAttribute('data-theme') === 'dark';
}

function updateWelcomePreviewImage() {
  if (!els.welcomeSocialPreview) {
    return;
  }
  // A returning member's welcome shell stays hidden while restore is in
  // flight, so the lazy preview is not given a source until it can show.
  if (startupHintPending && !account) {
    return;
  }
  const localePart = lang === 'en' ? 'en' : 'vi';
  const themePart = isDarkActive() ? 'dark' : 'light';
  const base = `/social/v/ccb432b81848/assets/social-preview-${localePart}-${themePart}`;
  const nextSrc = `${base}.webp`;
  const nextSrcset = `${base}-640.webp 640w, ${base}-960.webp 960w, ${nextSrc} 1600w`;
  if (els.welcomeSocialPreview.getAttribute('src') !== nextSrc) {
    els.welcomeSocialPreview.setAttribute('src', nextSrc);
  }
  if (els.welcomeSocialPreview.getAttribute('srcset') !== nextSrcset) {
    els.welcomeSocialPreview.setAttribute('srcset', nextSrcset);
  }
  const nextAlt = localePart === 'en'
    ? 'NexaChat Social feed with the post composer, feed posts, 24-hour notes and Short videos'
    : 'Bảng tin NexaChat Social với trình soạn bài, bài viết, ghi chú 24 giờ và Video ngắn';
  if (els.welcomeSocialPreview.getAttribute('alt') !== nextAlt) {
    els.welcomeSocialPreview.setAttribute('alt', nextAlt);
  }
}

function updateThemeToggleUi() {
  if (!els.themeToggle) {
    return;
  }
  const dark = isDarkActive();
  els.themeToggle.setAttribute('aria-pressed', String(dark));
  const label = dark ? t('themeToLight') : t('themeToDark');
  els.themeToggle.setAttribute('aria-label', label);
  els.themeToggle.setAttribute('title', label);
  if (els.themeToggleLabel) {
    els.themeToggleLabel.textContent = dark ? t('themeDark') : t('themeLight');
  }
  if (els.themeIconMoon) {
    els.themeIconMoon.hidden = dark;
  }
  if (els.themeIconSun) {
    els.themeIconSun.hidden = !dark;
  }
  updateWelcomePreviewImage();
}

function applyInitialTheme() {
  env.document.documentElement.setAttribute('data-theme', resolveTheme());
  reportDesktopPreference('setTheme', readStoredTheme() || 'system');
  updateThemeToggleUi();
}

function toggleTheme() {
  const next = isDarkActive() ? 'light' : 'dark';
  try {
    if (env.localStorage) {
      env.localStorage.setItem(THEME_KEY, next);
    }
  } catch {
    // Ignore storage quota/privacy-mode errors; still update current view.
  }
  env.document.documentElement.setAttribute('data-theme', next);
  reportDesktopPreference('setTheme', next);
  updateThemeToggleUi();
}

// This is a display budget, not a network timeout. Aborting a cookie rotation
// could strand the browser with an already consumed refresh token.
const RESTORE_DISPLAY_BUDGET_MS = 1200;

async function restoreOnStartup() {
  const owner = client;
  const timer = setTimeout(() => {
    if (owner !== client || surfaceState !== 'loading' || !featureConfig?.webEnabled || account) return;
    // A returning member keeps the workspace skeleton until restore settles so
    // the welcome shell never paints and swaps out underneath the workspace.
    if (startupHintPending) return;
    surfaceState = 'enabled';
    applySurfaceState();
    applyLanguage();
    setStatus(els.loginStatus, 'restoringSession', true);
  }, RESTORE_DISPLAY_BUDGET_MS);
  try {
    return await owner.restoreSession().catch(() => null);
  } finally {
    clearTimeout(timer);
    if (owner === client && els.loginStatus.dataset.statusKey === 'restoringSession') {
      setStatus(els.loginStatus, '');
    }
  }
}

// A manual choice wins even before a Google popup returns or a pending
// foreground config finishes. Invalidate memory only, never revoke the cookie.
function discardStartupRestore() {
  if (!pendingRestore || account) return;
  pendingRestore = null;
  const hadHint = startupHintPending;
  setStartupHintPending(false);
  client.discardRestore();
  if (els.loginStatus.dataset.statusKey === 'restoringSession') setStatus(els.loginStatus, '');
  if (hadHint && !account) applySurfaceState();
}

async function bootstrapConfig({ attemptRestore = false } = {}) {
  // A Google OAuth popup callback window must not race its own session restore:
  // the opener owns the sign-in, so this window aborts config/restore work.
  if (typeof socialAuth?.isGooglePopupCallback === 'function' && socialAuth.isGooglePopupCallback()) {
    return;
  }
  const bootClient = client;
  const request = ++configRequest;
  const config = await fetchSocialConfig(env.fetch).catch(() => null);
  // An earlier refresh can finish after the current tab's config read.
  if (request !== configRequest || bootClient !== client) {
    return;
  }
  // Foreground checks must still honor kill switches and update prompts.
  // Avoid reapplying the entire signed-in UI when nothing changed.
  if (!attemptRestore && account && surfaceState === 'enabled'
      && (!config || JSON.stringify(config) === JSON.stringify(featureConfig))) {
    renderUpdateNotice();
    return;
  }
  const wasPaused = featureConfig?.shortVideosVisible === false;
  featureConfig = config;
  // Config can arrive before a pending restore settles; reflect its Shorts
  // switch in the inert hint navigation so the tab widths stay final.
  if (startupHintPending && !account) applyWorkspaceViewChrome();
  socialAuth?.syncGoogleVisibility();
  socialAccount?.syncGoogleVisibility();
  // A foreground config check may supersede the bootstrap request while the
  // rotating cookie is in flight. Only the newest config may consume the result.
  if (config?.webEnabled && !account && (surfaceState === 'loading' || pendingRestore)) {
    pendingRestore ??= restoreOnStartup();
    const current = pendingRestore;
    const restored = await current;
    if (request !== configRequest || bootClient !== client || pendingRestore !== current) return;
    pendingRestore = null;
    if (account) {
      setStartupHintPending(false);
      return;
    }
    if (restored?.user) {
      setStartupHintPending(false);
      surfaceState = 'enabled';
      await completeSignIn(restored, { justRegistered: false });
      return;
    }
    // Restore failed, expired (204/401/404), or returned no account: drop the
    // hint so the welcome/signed-out shell paints cleanly.
    setStartupHintPending(false);
    forgetSignedInHint();
    if (surfaceState === 'enabled') {
      applySurfaceState();
      applyLanguage();
      return;
    }
  } else if (!config?.webEnabled) {
    setStartupHintPending(false);
    forgetSignedInHint();
    discardStartupRestore();
  }
  if (config) {
    surfaceState = config.webEnabled ? 'enabled' : 'disabled';
  } else if (!(account && surfaceState === 'enabled')) {
    surfaceState = 'unavailable';
  }
  const nextSignature = JSON.stringify({
    surfaceState,
    member: surfaceState === 'enabled' && Boolean(account),
    webEnabled: Boolean(config?.webEnabled),
    shortVideosVisible: config?.shortVideosVisible !== false,
    videoUploadsEnabled: config?.videoUploadsEnabled !== false,
    announcementId: config?.announcement?.id || '',
    announcementVi: config?.announcement?.titleVi || '',
    announcementBodyVi: config?.announcement?.bodyVi || '',
    announcementEn: config?.announcement?.titleEn || '',
    announcementBodyEn: config?.announcement?.bodyEn || '',
    updateCode: Number(config?.appUpdate?.latestVersionCode || 0),
    updateName: String(config?.appUpdate?.latestVersionName || ''),
  });
  const unchangedOnRefresh = !attemptRestore && lastBootstrapVisualSignature === nextSignature;
  lastBootstrapVisualSignature = nextSignature;
  if (unchangedOnRefresh) {
    return;
  }
  applySurfaceState();
  if (account && config?.shortVideosVisible === false && !wasPaused) {
    posts = posts.filter((post) => !shortVideo(post));
    pruneMedia();
    reconcileFeed();
    authors?.hideShorts?.();
  } else if (account && config?.shortVideosVisible === true && wasPaused) {
    void loadFeed(true);
  }
  applyLanguage();
}

function applyLanguage() {
  dismissReactions(env.document);
  env.document.documentElement.lang = lang;
  reportDesktopPreference('setLanguage', lang);
  notesPanel?.setLanguage(lang);
  shortVideos?.setLanguage(lang);
  socialAuth?.applyLanguage(lang);
  socialAccount?.applyLanguage(lang);
  socialBots?.applyLanguage(lang);
  appearance?.translate(lang);
  preferences?.translate(lang);
  updateChatUnreadChrome(chatUnreadCount);
  applyVideoGate();
  for (const node of env.document.querySelectorAll('[data-i18n]')) {
    node.textContent = t(node.dataset.i18n);
  }
  for (const node of env.document.querySelectorAll('[data-i18n-placeholder]')) {
    node.setAttribute('placeholder', t(node.getAttribute('data-i18n-placeholder')));
  }
  for (const node of env.document.querySelectorAll('[data-i18n-aria-label]')) {
    node.setAttribute('aria-label', t(node.dataset.i18nAriaLabel));
  }
  media.refreshLanguageLabels(env.document);
  socialChat?.setLanguage(lang);
  home?.translate(lang);
  for (const node of env.document.querySelectorAll('[data-status-key]')) {
    const key = node.dataset.statusKey;
    const values = node.dataset.statusValues ? JSON.parse(node.dataset.statusValues) : {};
    node.textContent = key ? t(key, values) : '';
  }
  if (els.postBody) {
    els.postBody.placeholder = t('composerPlaceholder');
  }
  if (els.feedSearchInput) {
    els.feedSearchInput.placeholder = t('searchPlaceholder');
    els.feedSearchInput.setAttribute('aria-label', t('searchAria'));
  }
  if (els.feedSearchClear) {
    els.feedSearchClear.setAttribute('aria-label', t('clearSearch'));
  }
  if (els.authorFilterClear) {
    els.authorFilterClear.setAttribute('aria-label', t(focusedPostId ? 'exitOriginalClip' : 'clearAuthorFilter'));
  }
  if (els.reportDetails) {
    els.reportDetails.placeholder = t('reportDetailsPlaceholder');
  }
  els.homeLink.href = lang === 'vi' ? '/' : '/#lang-en';
  els.viButton.setAttribute('aria-pressed', String(lang === 'vi'));
  els.enButton.setAttribute('aria-pressed', String(lang === 'en'));
  for (const [code, btn] of [['ja', els.jaButton], ['ko', els.koButton], ['zh', els.zhButton], ['es', els.esButton]]) {
    btn?.setAttribute?.('aria-pressed', String(lang === code));
  }
  if (els.settingsTrigger) {
    els.settingsTrigger.setAttribute('aria-label', t('basicSettingsTitle'));
  }
  if (els.activityTrigger) {
    els.activityTrigger.setAttribute('aria-label', t('activityTitle'));
  }
  if (els.logoutButton) {
    els.logoutButton.setAttribute('aria-label', t('signout'));
  }
  if (els.settingsDeleteAccount) {
    els.settingsDeleteAccount.href = `/delete-account.html#lang-${lang}`;
    els.settingsDeleteAccount.textContent = t('deleteAccountLink');
  }
  if (els.mediaLightbox) {
    els.mediaLightbox.setAttribute('aria-label', t('lightboxLabel'));
  }
  if (els.mediaLightboxClose) {
    els.mediaLightboxClose.setAttribute('aria-label', t('closeModal'));
  }
  authors?.translate();
  updateThemeToggleUi();
  composer.updatePostCounter();
  reports?.updateCounter();
  renderAuthorFilterChip();
  if (account) {
    els.sessionUser.textContent = t('signedInAs', { name: displayName(account) });
  }
  reactions.translate();

  if (els.feedMediaFilters) {
    els.feedMediaFilters.setAttribute('aria-label', t('filterGroupLabel'));
    setMediaFilter(feedMediaFilter);
  }
  activity.render();
  activityBanner?.render?.();
  renderAnnouncement();
  renderUpdateNotice();
  reconcileFeed();
}

function languageFromHash(hash) {
  const match = /^#lang-(vi|en|ja|ko|zh|es)$/.exec(String(hash || ''));
  return match ? match[1] : null;
}

function preferredLanguage(hash, fallback = 'vi') {
  const explicit = languageFromHash(hash);
  if (explicit) return explicit;
  try {
    const stored = env.localStorage?.getItem(LANGUAGE_KEY) || env.localStorage?.getItem(SITE_LANGUAGE_KEY);
    if (stored) {
      const normalized = normalizeLanguage(stored, null);
      if (normalized) return normalized;
    }
  } catch {
    // Storage can be unavailable in privacy mode.
  }
  return fallback;
}

let langRequestSeq = 0;

function commitLanguage(next) {
  lang = normalizeLanguage(next, 'vi');
  try {
    env.localStorage?.setItem(LANGUAGE_KEY, lang);
    env.localStorage?.setItem(SITE_LANGUAGE_KEY, lang === 'vi' ? 'vi' : 'en');
  } catch {
    // Still update the current view when the preference cannot be saved.
  }
  const location = env.window?.location;
  if (location && (!location.hash || languageFromHash(location.hash))) {
    const hash = lang === 'vi' ? '' : `#lang-${lang}`;
    env.history?.replaceState?.(null, '', `${location.pathname}${location.search || ''}${hash}`);
  }
  applyLanguage();
  if (typeof client?.syncPreferredLanguage === 'function') {
    void client.syncPreferredLanguage(lang);
  }
}

function setLanguage(next) {
  const target = normalizeLanguage(next, 'vi');
  const seq = ++langRequestSeq;
  if (LAZY_LANGUAGES.has(target)) {
    void loadSocialLocale(target)
      .then(() => {
        if (seq !== langRequestSeq) return;
        commitLanguage(target);
      })
      .catch(() => {
        if (seq !== langRequestSeq) return;
        commitLanguage('en');
      });
    return;
  }
  commitLanguage(target);
}

function el(tag, className, text) {
  const node = env.document.createElement(tag);
  if (className) {
    node.className = className;
  }
  if (text !== undefined) {
    node.textContent = text;
  }
  return node;
}

function actionButton(text, className = '') {
  const node = el('button', `action-pill ${className}`.trim(), text);
  node.type = 'button';
  return node;
}

// The app knows which surfaces are still visible. The media controller
// manages the authenticated resources they need and revokes all others.
function pruneMedia() {
  const avatarPaths = [
    account?.avatarUrl, ...(authors?.avatarPaths?.() || []),
    ...reactions.avatarPaths(), ...(socialChat?.getActiveAvatarPaths?.() || []),
  ];
  for (const friend of home?.people() || []) avatarPaths.push(friend.avatarUrl);
  for (const post of posts) {
    avatarPaths.push(post.author?.avatarUrl);
    for (const path of comments.avatarPaths(post.id)) avatarPaths.push(path);
  }
  media.prune(posts, avatarPaths);
}

function updateUserIdentityChrome() {
  home?.profile(account);
  if (!account) {
    els.navProfileAvatar?.replaceChildren();
    if (els.sessionAvatar) {
      els.sessionAvatar.replaceChildren();
    }
    if (els.composerAvatar) {
      els.composerAvatar.replaceChildren();
    }
    return;
  }
  const name = displayName(account);
  els.navProfileAvatar?.replaceChildren(media.createAvatarNode(account, 'avatar-sm'));
  els.sessionUser.textContent = t('signedInAs', { name });
  if (els.sessionAvatar) {
    els.sessionAvatar.replaceChildren(media.createAvatarNode(account, 'avatar-sm'));
  }
  if (els.composerAvatar) {
    els.composerAvatar.replaceChildren(media.createAvatarNode(account));
  }
}

function setSignedIn(user, options = {}) {
  notesPanel?.setEnabled(false);
  shortVideos?.setEnabled(false);
  // A concurrent sign-in for another account must not leak the previous
  // session's feed/chat/account state into the new one.
  if (account) {
    clearSocialState();
  }
  uiEpoch += 1;
  account = user;
  if (account) bindIntentPrefetch();
  else unbindIntentPrefetch();
  if (account) beginRailHydration();
  else resetRailHydration();
  signedInOptions = options || {};
  setStartupHintPending(false);
  if (account) rememberSignedInHint();
  else forgetSignedInHint();
  applySurfaceState();
  appearance?.setViewer(user?.id ?? user?.userId);
  preferences?.setSignedIn(true);
  noticesUi?.setSignedIn(true);
  socialAccount?.setSignedIn(user, options);
  socialBots?.setSignedIn(user);
  // Signing in always starts on the Feed; drop a previous session's open Chat
  // view before hydrating so the new account does not fetch the inbox early.
  if (socialChat?.getActiveView?.() === 'chat') socialChat.setActiveView('feed');
  socialChat?.setSignedIn(user);
  els.refreshButton.hidden = false;
  updateUserIdentityChrome();
  els.loginIdentifier.value = '';
  clearLoginPassword();
  setStatus(els.loginStatus, '');
  setStatus(els.feedStatus, '');
  applyLanguage();
  void activity.refresh();
  void refreshChatUnreadSummary();
  notificationTick = 0;
  activityTimer = env.window?.setInterval?.(checkNotifications, NOTIFICATION_POLL_MS);
  if (pendingHashChat?.open) {
    const convId = pendingHashChat.conversationId || null;
    pendingHashChat = null;
    void requestChatView('chat', { initialConversationId: convId });
  } else if (socialChat?.getActiveView?.() === 'chat') {
    // A previous session's open thread must not reappear for the next account.
    void requestChatView('feed');
  }
}

function clearSocialState() {
  home?.setViewer(null);
  unbindIntentPrefetch();
  cancelIdlePrefetch();
  lazyPrefetched = false;
  idlePrefetchPolicy = null;
  resetRailHydration();
  notificationTick = 0;
  signedInOptions = {};
  chatViewRequest = null;
  chatAppliedViewSeq = chatViewSeq;
  dismissReactions(env.document);
  reactions.clear();

  uiEpoch += 1;
  account = null;
  setStartupHintPending(false);
  forgetSignedInHint();
  activeWorkspaceView = 'feed';
  pendingHashChat = null;
  preferences?.setSignedIn(false);
  noticesUi?.setSignedIn(false);
  appearance?.setViewer(null);
  socialAccount?.clear();
  socialBots?.clear();
  socialChat?.clear();
  socialAuth?.resetFormStates();
  posts = [];
  nextCursor = null;
  feedLoading = false;
  feedRendered = false;
  feedRequestSeq += 1;
  if (els.workspace) els.workspace.removeAttribute('data-feed-loading');
  searchQuery = '';
  if (searchDebounceTimer) {
    clearTimeout(searchDebounceTimer);
    searchDebounceTimer = null;
  }
  authorFilter = null;
  focusedPostId = null;
  pendingHashPostId = null;
  pendingHashPostSeq += 1;
  comments.clear();

  cardStatuses = new Map();
  editingPosts = new Map();
  openMoreMenus = new Set();
  feedMediaFilter = 'all';
  env.window?.clearInterval?.(activityTimer);
  activityTimer = null;
  activity.clear();
  activityBanner?.clear();

  if (typeof cancelPendingConfirmDialog === 'function') {
    cancelPendingConfirmDialog();
  }
  media.clear();
  composer.clear();

  if (els.feedSearchInput) {
    els.feedSearchInput.value = '';
  }
  if (els.feedSearchClear) {
    els.feedSearchClear.hidden = true;
  }
  renderAuthorFilterChip();
  updateUserIdentityChrome();
  els.feedList.replaceChildren();
  applySurfaceState();
  els.refreshButton.hidden = true;
  els.loadMoreButton.hidden = true;
  feedAutoLoadPaused = false;
  feedAutoLoadObserver?.disconnect?.();
  els.composerDetails.open = false;

  els.refreshButton.disabled = false;
  els.loadMoreButton.disabled = false;
  setStatus(els.feedStatus, '');
  setStatus(els.composerStatus, '');
  reports?.close();
  authors?.clear();
  if (els.loginIdentifier) {
    els.loginIdentifier.removeAttribute('aria-invalid');
  }
  if (els.loginPassword) {
    els.loginPassword.value = '';
    els.loginPassword.removeAttribute('aria-invalid');
  }

  applyLanguage();
}

function expireSession() {
  if (!account) {
    return;
  }
  clearSocialState();
  setStatus(els.loginStatus, 'sessionExpired');
}

async function handleError(error, fallbackKey, statusElement, options = {}) {
  if (error instanceof SocialSessionError) {
    expireSession();
    return;
  }
  if (error instanceof SocialApiError && error.payload && error.payload.error
      && error.payload.error.code === 'SOCIAL_FEATURE_DISABLED') {
    if (options.videoRelated) {
      const epoch = uiEpoch;
      await bootstrapConfig();
      if (epoch !== uiEpoch) {
        return;
      }
      if (surfaceState === 'enabled') {
        if (featureConfig && !featureConfig.videoUploadsEnabled) {
          if (typeof options.onVideoDisabled === 'function') {
            options.onVideoDisabled();
          }
          setStatus(statusElement, 'mediaVideoDisabled');
          return;
        }
        setStatus(statusElement, fallbackKey);
      }
      return;
    }
    featureConfig = null;
    surfaceState = 'disabled';
    setStartupHintPending(false);
    forgetSignedInHint();
    applySurfaceState();
    applyLanguage();
    // Re-read the current flags and supersede any config read started before
    // the request was refused so an older enabled response cannot reopen UI.
    void bootstrapConfig();
    return;
  }
  setStatus(statusElement, fallbackKey);
}

async function handleCardError(error, fallbackKey, postId) {
  await handleError(error, fallbackKey, els.feedStatus);
  if (account && surfaceState === 'enabled') {
    setCardStatus(postId, els.feedStatus.dataset.statusKey || fallbackKey, els.feedStatus.classList.contains('info'));
  }
}

function renderAuthorFilterChip() {
  if (!els.authorFilterChip || !els.authorFilterLabel) {
    return;
  }
  if (els.authorFilterClear) {
    els.authorFilterClear.setAttribute('aria-label', t(focusedPostId ? 'exitOriginalClip' : 'clearAuthorFilter'));
  }
  if (focusedPostId) {
    els.authorFilterChip.hidden = false;
    els.authorFilterLabel.textContent = t('originalClipPost');
    return;
  }
  if (!authorFilter) {
    els.authorFilterChip.hidden = true;
    els.authorFilterLabel.textContent = '';
    return;
  }
  els.authorFilterLabel.textContent = t('authorFilterLabel', { name: authorFilter.displayName });
  els.authorFilterChip.hidden = false;
}

function buildPostsPath(cursor) {
  const params = new URLSearchParams();
  params.set('limit', '20');
  if (cursor) {
    params.set('cursor', cursor);
  }
  if (feedMediaFilter === 'mine' && account?.id) {
    params.set('authorId', account.id);
  } else if (authorFilter && authorFilter.userId) {
    params.set('authorId', authorFilter.userId);
  }
  if (feedMediaFilter === 'following') {
    params.set('following', 'true');
  }
  if (searchQuery) {
    params.set('q', searchQuery);
  }
  return `/posts?${params.toString()}`;
}

function setMediaFilter(filter) {
  feedMediaFilter = filter;
  home?.mine(filter === 'mine');
  for (const pill of els.feedMediaFilters?.querySelectorAll('.feed-filter-pill') || []) {
    const selected = pill.dataset.filter === filter;
    pill.classList.toggle('is-active', selected);
    pill.setAttribute('aria-pressed', String(selected));
  }
}

function postMatchesMediaFilter(post) {
  if (!post) return false;
  if (focusedPostId && post.id === focusedPostId) return true;
  if (feedMediaFilter === 'following') return !post.mine;
  if (feedMediaFilter === 'photos') return postImageList(post).length > 0;
  if (feedMediaFilter === 'videos') return Boolean(post.video && post.video.url);
  if (feedMediaFilter === 'mine') return Boolean(post.mine);
  return true;
}

function emptyFeedStatusKey() {
  if (feedMediaFilter === 'following' && !posts.length && !searchQuery && !authorFilter) {
    return 'filterFollowingEmpty';
  }
  if (feedMediaFilter !== 'all' && posts.length) return 'noFilteredResults';
  return searchQuery || authorFilter ? 'noSearchResults' : 'empty';
}

function syncFeedAutoLoadObserver() {
  const Observer = env.window?.IntersectionObserver || globalThis.IntersectionObserver;
  const sentinel = els.loadMoreButton;
  if (!sentinel || typeof Observer !== 'function') return;
  if (!account || !nextCursor || feedAutoLoadPaused || els.feedPanel?.hidden) {
    feedAutoLoadObserver?.disconnect?.();
    return;
  }
  if (!feedAutoLoadObserver) {
    feedAutoLoadObserver = new Observer((entries) => {
      if (!Array.isArray(entries) || !entries.some((entry) => entry?.isIntersecting)) return;
      if (!account || !nextCursor || feedLoading || feedAutoLoadPaused || els.feedPanel?.hidden) return;
      void loadFeed(false);
    }, { root: null, rootMargin: '320px 0px', threshold: 0 });
  }
  feedAutoLoadObserver.unobserve?.(sentinel);
  feedAutoLoadObserver.observe?.(sentinel);
}

async function loadFeed(reset) {
  if (!account) {
    return;
  }
  if (!reset && feedLoading) {
    return;
  }
  const epoch = uiEpoch;
  const seq = ++feedRequestSeq;
  const loadMoreWasFocused = !reset && env.document?.activeElement === els.loadMoreButton;
  let firstNewPostId = null;
  reactions.clearRefresh();
  const countSequence = comments.nextSequence();
  feedLoading = true;
  if (reset) {
    nextCursor = null;
    feedAutoLoadPaused = false;
    els.loadMoreButton.hidden = true;
    feedAutoLoadObserver?.disconnect?.();
  }
  // Phones place notes/friends below the feed; keep that rail out of the
  // viewport while the first page is still loading so it never jumps below
  // the stream once posts render.
  if (els.workspace && !posts.length) els.workspace.setAttribute('data-feed-loading', 'true');
  els.refreshButton.disabled = true;
  // Keep the pagination button focusable while loading so keyboard users do
  // not lose their place; loadFeed(false) already guards duplicate clicks.
  if (!reset) {
    els.loadMoreButton.setAttribute('aria-busy', 'true');
    els.loadMoreButton.setAttribute('aria-disabled', 'true');
  }
  setStatus(els.feedStatus, 'loading', true);
  let settledOk = false;
  try {
    const cursor = reset ? null : nextCursor;
    const selected = focusedPostId;
    const page = selected
      ? { items: [await client.request(`/posts/${selected}`)], nextCursor: null }
      : await client.request(buildPostsPath(cursor));
    if (!account || epoch !== uiEpoch || seq !== feedRequestSeq) {
      return;
    }
    if (selected && page.items[0]?.id !== selected) {
      throw new SocialApiError(404, null);
    }
    const items = Array.isArray(page.items) ? page.items.filter((post) =>
      (featureConfig?.shortVideosVisible !== false || !shortVideo(post))
      && (reset || !posts.some((current) => current.id === post.id))) : [];
    for (const post of items) {
      // A Feed request already in flight can predate an acknowledged mutation.
      comments.acceptCommentCount(post, countSequence);
      reactions.restoreDuringRefresh(post);
    }
    const postItems = reset ? items : posts.concat(items);
    if (!reset && items.length) firstNewPostId = items[0].id;
    posts = postItems;
    nextCursor = page.nextCursor || null;
    pruneMedia();
    reconcileFeed();
    setStatus(els.feedStatus, visiblePostsStatusKey(), !visiblePostsCount());
    settledOk = true;
    if (reset) {
      feedRendered = true;
      void resolvePendingHashPost();
    }
  } catch (error) {
    if (epoch === uiEpoch && seq === feedRequestSeq) {
      if (!reset) feedAutoLoadPaused = true;
      if (focusedPostId && [403, 404].includes(error.status)) {
        clearFeedRows();
      }
      await handleError(error, 'feedError', els.feedStatus);
    }
  } finally {
    if (epoch === uiEpoch && seq === feedRequestSeq) {
      feedLoading = false;
      reactions.clearRefresh();
      els.refreshButton.disabled = false;
      els.loadMoreButton.disabled = false;
      els.loadMoreButton.removeAttribute('aria-busy');
      els.loadMoreButton.removeAttribute('aria-disabled');
      els.loadMoreButton.hidden = !nextCursor;
      syncFeedAutoLoadObserver();
      if (loadMoreWasFocused && !nextCursor && settledOk) {
        const firstNewCard = firstNewPostId ? findCardForPost(firstNewPostId) : null;
        const target = firstNewCard?.querySelector('.author-trigger')
          || firstNewCard?.querySelector('button') || els.feedTitle;
        target?.focus?.();
      }
      if (els.workspace) els.workspace.removeAttribute('data-feed-loading');
      if (reset && settledOk) scheduleIdlePrefetch();
    }
  }
}

function visiblePosts() {
  return posts.filter(postMatchesMediaFilter);
}

function visiblePostsCount() {
  return visiblePosts().length;
}

function visiblePostsStatusKey() {
  return visiblePostsCount() ? '' : emptyFeedStatusKey();
}

function reconcileFeed() {
  if (!account) {
    media.resetImageObserver();
    media.resetVideos();
    els.feedList.replaceChildren();
    els.loadMoreButton.hidden = true;
    return;
  }
  const filteredPosts = visiblePosts();
  const existingById = new Map();
  for (const child of Array.from(els.feedList.children)) {
    const id = child.dataset && child.dataset.postId;
    if (id) {
      existingById.set(id, child);
    }
  }
  const wantedIds = new Set(filteredPosts.map((post) => post.id));
  reactions.closeIfMissing(wantedIds);
  for (const [id, node] of existingById) {
    if (!wantedIds.has(id)) {
      dismissReactions(env.document, node);
      media.cancelPendingImage(node.querySelector('.post-image-wrap'));
      media.forgetVideo(node.querySelector('.post-video-wrap'));
      node.remove();
      existingById.delete(id);
    }
  }

  let cursorNode = els.feedList.firstElementChild;
  for (const post of filteredPosts) {
    let card = existingById.get(post.id);
    if (!card) {
      card = createPostCard(post);
    } else {
      syncPostCard(card, post);
    }
    if (card !== cursorNode) {
      els.feedList.insertBefore(card, cursorNode);
    } else {
      cursorNode = cursorNode.nextElementSibling;
    }
  }
  els.loadMoreButton.hidden = !nextCursor;
}

function findCardForPost(postId) {
  for (const child of els.feedList.children) {
    if (child.dataset && child.dataset.postId === postId) {
      return child;
    }
  }
  return null;
}

async function openShortVideoPost(postId) {
  const epoch = uiEpoch;
  if (activeWorkspaceView === 'chat') {
    void requestChatView('feed');
  }
  if (searchDebounceTimer) {
    clearTimeout(searchDebounceTimer);
    searchDebounceTimer = null;
  }
  // An explicit Shorts open supersedes any unresolved permalink target.
  pendingHashPostId = null;
  pendingHashPostSeq += 1;
  focusedPostId = postId;
  clearFeedRows();
  renderAuthorFilterChip();
  await loadFeed(true);
  if (!account || epoch !== uiEpoch || focusedPostId !== postId || activeWorkspaceView !== 'feed') return;
  const card = findCardForPost(postId);
  card?.scrollIntoView({ block: 'start' });
  card?.querySelector('button')?.focus({ preventScroll: true });
}

function clearFocusedPost() {
  if (!focusedPostId) return false;
  focusedPostId = null;
  clearFeedRows();
  return true;
}

function clearFeedRows() {
  posts = [];
  pruneMedia();
  reconcileFeed();
}

function buildAuthorHeader(author, createdAt, editedAt, includeMoreMenu = false) {
  const header = el('header', 'post-header');
  const trigger = el('button', 'author-trigger');
  trigger.type = 'button';
  trigger.append(media.createAvatarNode(author));
  const meta = el('div', 'author-meta');
  meta.append(el('span', 'author-name', displayName(author)));
  const metaLine = el('div', 'post-meta-line');
  const fullTime = formatTime(createdAt);
  const time = el('time', 'post-time', formatRelativeTime(createdAt, lang));
  time.dateTime = createdAt || '';
  time.setAttribute('datetime', createdAt || '');
  if (fullTime) {
    time.title = fullTime;
    time.setAttribute('title', fullTime);
  }
  const audience = el('span', 'post-audience-label');
  audience.hidden = true;
  metaLine.append(time);
  if (fullTime) metaLine.append(el('span', 'sr-only post-time-full', fullTime));
  metaLine.append(audience);
  const edited = el('span', 'edited-badge', t('edited'));
  edited.hidden = !editedAt;
  if (editedAt) {
    edited.title = formatTime(editedAt);
  }
  metaLine.append(edited);
  meta.append(metaLine);
  trigger.append(meta);
  if (author && author.id) {
    trigger.addEventListener('click', () => void openAuthorProfile(author.id, displayName(author), trigger));
  }
  header.append(trigger);
  if (includeMoreMenu) {
    const moreWrap = el('div', 'post-more-menu');
    const moreBtn = el('button', 'icon-text-button post-more-trigger');
    moreBtn.type = 'button';
    moreBtn.setAttribute('aria-haspopup', 'menu');
    moreBtn.setAttribute('aria-expanded', 'false');
    moreBtn.setAttribute('aria-label', t('moreActions'));
    const dotsSvg = createSvgIcon('M6 10a2 2 0 1 0 0 4 2 2 0 0 0 0-4zm6 0a2 2 0 1 0 0 4 2 2 0 0 0 0-4zm6 0a2 2 0 1 0 0 4 2 2 0 0 0 0-4z', 'post-more-icon');
    if (dotsSvg) {
      moreBtn.append(dotsSvg);
    } else {
      moreBtn.textContent = '⋯';
    }
    const dropdown = el('div', 'post-more-dropdown');
    dropdown.setAttribute('role', 'menu');
    dropdown.hidden = true;
    moreWrap.append(moreBtn, dropdown);
    header.append(moreWrap);
  }
  return header;
}

function createPostCard(post) {
  const article = el('article', 'card post-card');
  article.id = `post-${post.id}`;
  article.dataset.postId = post.id;

  const header = buildAuthorHeader(post.author, post.createdAt, post.editedAt, true);
  const moreBtn = header.querySelector('.post-more-trigger');
  const moreDropdown = header.querySelector('.post-more-dropdown');
  if (moreBtn && moreDropdown) {
    moreBtn.addEventListener('click', () => {
      const opening = !openMoreMenus.has(article._post.id);
      if (!opening) {
        openMoreMenus.delete(article._post.id);
      } else {
        openMoreMenus.clear();
        openMoreMenus.add(article._post.id);
      }
      reconcileFeed();
      if (opening) {
        moreDropdown.querySelector('button')?.focus?.();
      }
    });
    moreDropdown.addEventListener('keydown', (event) => {
      if (event.key !== 'Escape') return;
      event.preventDefault();
      openMoreMenus.delete(article._post.id);
      syncPostCard(article, article._post);
      moreBtn.focus?.();
    });
  }
  const bodyWrap = el('div', 'post-body-wrap');
  const imageWrap = el('div', 'post-image-wrap');
  const videoWrap = el('div', 'post-video-wrap');
  const actions = el('div', 'post-actions');
  const cardStatus = el('p', 'status-message post-card-status');
  cardStatus.setAttribute('role', 'status');
  const commentsRegion = comments.createRegion(post);

  article.append(header, bodyWrap, imageWrap, videoWrap, actions, cardStatus, commentsRegion);
  const like = actionButton('', 'post-like');
  like.dataset.action = 'like';
  const canReact = () => account && activeWorkspaceView === 'feed'
    && !reactions.writes.has(article._post.id) && !openMoreMenus.size && !editingPosts.has(article._post.id);
  function react(emoji, origin) {
    void reactions.toggle(article._post, emoji);
    // The first summary can push a tapped action underneath the floating navigation.
    if (origin === like) like.scrollIntoView?.({ block: 'nearest' });
  }
  like.addEventListener('click', () => {
    if (canReact()) react(like.dataset.emoji, like);
  });
  article._like = like;
  article._picker = bindReactionTray({
    doc: env.document, anchor: article, host: article, language: () => lang, trigger: like,
    enabled: canReact,
    reactions: () => article._post.reactions || [],
    choose: (emoji, active, origin) => react(emoji, origin),
  });
  syncPostCard(article, post);
  return article;
}

// Keep the clip near its author. Only shorten text if we can measure overflow.
function syncVideoCaption(wrap, body, post) {
  let toggle = wrap.querySelector('.post-caption-toggle');
  if (!toggle) {
    toggle = el('button', 'post-caption-toggle');
    toggle.type = 'button';
    toggle.hidden = true;
    body.id = 'video-caption-' + post.id;
    toggle.setAttribute('aria-controls', body.id);
    toggle.setAttribute('aria-expanded', 'false');
    body.dataset.collapsed = 'true';
    toggle.addEventListener('click', () => {
      const expanding = body.dataset.collapsed === 'true';
      body.dataset.collapsed = String(!expanding);
      toggle.setAttribute('aria-expanded', String(expanding));
      toggle.textContent = t(expanding ? 'lessCaption' : 'moreCaption');
      if (!expanding) toggle.scrollIntoView({ block: 'nearest' });
    });
    wrap.append(toggle);
    new ResizeObserver(() => {
      toggle.hidden = body.dataset.collapsed === 'true' && body.scrollHeight <= body.clientHeight + 1;
    }).observe(body);
  }
  toggle.textContent = t(body.dataset.collapsed === 'true' ? 'moreCaption' : 'lessCaption');
}

function syncLike(button, post) {
  const mine = post.reactions?.find(r => r.mine);
  const emoji = mine?.emoji || '👍';
  const label = emoji === '👍' ? t(mine ? 'liked' : 'like') : reactionName(emoji, lang);
  const pressed = String(Boolean(mine));
  if (button.dataset.emoji === emoji && button.getAttribute('aria-label') === label
      && button.getAttribute('aria-pressed') === pressed) return;
  button.dataset.emoji = emoji;
  button.setAttribute('aria-pressed', pressed);
  button.setAttribute('aria-label', label);
  const icon = emoji === '👍' ? createSvgIcon(
    'M7 10H3v11h4zm0 0 5-8c2 0 3 1.5 2.5 4L14 9h5a2 2 0 0 1 2 2.5l-1.8 7.8A2.2 2.2 0 0 1 17 21H7Z') : el('span', 'post-like-emoji', emoji);
  button.replaceChildren();
  if (icon) {
    icon.setAttribute('aria-hidden', 'true');
    button.append(icon);
  }
  if (label !== emoji) button.append(el('span', 'action-pill-label', label));
}

function syncPostCard(article, post) {
  if (article._post !== post || article._reactions !== post.reactions) article._picker.close();
  article._reactions = post.reactions;
  article._picker.describe();
  article._post = post;
  // 1. Header metadata (avatar, author name & edited badge)
  const triggerEl = article.querySelector('.post-header .author-trigger');
  media.syncAvatarNode(triggerEl, post.author);
  const nameEl = article.querySelector('.post-header .author-name');
  if (nameEl) {
    nameEl.textContent = displayName(post.author);
  }
  const audience = article.querySelector('.post-header .post-audience-label');
  if (audience) {
    const label = post.audience === 'FRIENDS' ? 'postFriends' : post.audience === 'ONLY_ME' ? 'postOnlyMe' : null;
    audience.hidden = !label;
    audience.textContent = label ? t(label) : '';
  }
  const timeEl = article.querySelector('.post-header .post-time');
  if (timeEl) {
    const fullTime = formatTime(post.createdAt);
    timeEl.textContent = formatRelativeTime(post.createdAt, lang);
    timeEl.dateTime = post.createdAt || '';
    timeEl.setAttribute('datetime', post.createdAt || '');
    const fullEl = article.querySelector('.post-header .post-time-full');
    if (fullTime) {
      timeEl.title = fullTime;
      timeEl.setAttribute('title', fullTime);
      if (fullEl) {
        fullEl.textContent = fullTime;
      } else if (timeEl.parentElement) {
        timeEl.parentElement.append(el('span', 'sr-only post-time-full', fullTime));
      }
    } else {
      timeEl.title = '';
      timeEl.removeAttribute('title');
      if (fullEl) fullEl.textContent = '';
    }
  }
  const editedEl = article.querySelector('.post-header .edited-badge');
  if (editedEl) {
    editedEl.hidden = !post.editedAt;
    editedEl.textContent = t('edited');
    if (post.editedAt) {
      editedEl.title = formatTime(post.editedAt);
    }
  }

  // 2. Body or inline post editor (preserve active inline edit textarea)
  const bodyWrap = article.querySelector('.post-body-wrap');
  const editState = editingPosts.get(post.id);
  if (editState) {
    let editForm = bodyWrap.querySelector('.inline-edit-form');
    if (!editForm) {
      editForm = createInlineEditForm({
        initialValue: editState.draft,
        maxLength: 1000,
        ariaLabel: t('composerLabel'),
        busy: editState.saving,
        errorKey: editState.error,
        onInput: (val) => {
          editState.draft = val;
        },
        onCancel: () => {
          const curPost = article._post || post;
          editingPosts.delete(curPost.id);
          syncPostCard(article, curPost);
          focusEditReturnTarget(article);
        },
        onSave: () => void savePostEdit(article._post || post, article),
      });
      bodyWrap.replaceChildren(editForm);
    } else {
      syncInlineEditForm(editForm, editState, 1000, t('composerLabel'));
    }
  } else if (post.body) {
    let bodyP = bodyWrap.querySelector('.post-body');
    const preview = Boolean(post.video) && typeof ResizeObserver === 'function';
    if (!bodyP || bodyP.textContent !== post.body || preview !== Boolean(bodyP.dataset.collapsed)) {
      bodyP = el('p', 'post-body', post.body);
      bodyWrap.replaceChildren(bodyP);
    }
    if (preview) syncVideoCaption(bodyWrap, bodyP, post);
  } else {
    bodyWrap.replaceChildren();
  }

  // 3. Keep the same media nodes when refreshing unchanged posts.
  media.syncPostMedia(article, post);

  // 4. Actions & Reactions
  const actions = article.querySelector('.post-actions');
  syncPostActions(actions, article, post);

  const cardStatus = article.querySelector('.post-card-status');
  if (cardStatus) {
    const saved = cardStatuses.get(post.id);
    setStatus(cardStatus, saved ? saved.key : '', Boolean(saved && saved.info));
  }

  // 5. Comments region (reconciled in place; never wipes draft/focus)
  const commentsRegion = article.querySelector('.comments-region');
  comments.syncRegion(commentsRegion, post);
}

function syncPostActions(actions, article, post) {
  const commentsOpen = comments.isOpen(post.id);
  const moreOpen = openMoreMenus.has(post.id);
  const moreBtn = article.querySelector('.post-more-trigger');
  const moreDropdown = article.querySelector('.post-more-dropdown');

  if (moreBtn) {
    moreBtn.setAttribute('aria-label', t('moreActions'));
    moreBtn.setAttribute('aria-expanded', String(moreOpen));
  }
  if (moreDropdown) {
    moreDropdown.hidden = !moreOpen;
  }

  let commentBtn = actions.querySelector('[data-action="comments"]');
  let reactionBar = actions.querySelector('.reaction-pills-group');
  let shareBtn = actions.querySelector('[data-action="share"]');
  let editBtn = article.querySelector('[data-action="edit"]');
  let deleteBtn = article.querySelector('[data-action="delete"]');
  let reportBtn = article.querySelector('[data-action="report"]');

  if (!commentBtn) {
    actions.replaceChildren();
    reactionBar = el('span', 'reaction-pills-group');

    const actionRow = el('div', 'post-actions-row');
    commentBtn = actionButton('');
    commentBtn.dataset.action = 'comments';
    const commentIcon = createSvgIcon('M3 4h18v13H8l-5 4V4Z');
    if (commentIcon) {
      commentBtn.append(commentIcon, el('span', 'action-pill-label', comments.label(post)));
    } else {
      commentBtn.textContent = comments.label(post);
    }
    commentBtn.addEventListener('click', () => void comments.toggle(article._post));

    shareBtn = actionButton('');
    shareBtn.dataset.action = 'share';
    const shareIcon = createSvgIcon('M21 3 3 10.5l7 3 3.5 7.5L21 3Zm0 0L10 13.5');
    if (shareIcon) {
      shareBtn.append(shareIcon, el('span', 'action-pill-label', t('share')));
    } else {
      shareBtn.textContent = t('share');
    }
    shareBtn.addEventListener('click', () => void sharePost(article._post, shareBtn));

    actionRow.append(article._like, commentBtn, shareBtn);
    actions.append(reactionBar, actionRow);

    const overflowContainer = moreDropdown || actions;
    if (post.mine) {
      editBtn = actionButton(t('edit'), 'post-more-item');
      editBtn.dataset.action = 'edit';
      if (moreDropdown) editBtn.setAttribute('role', 'menuitem');
      editBtn.addEventListener('click', () => {
        const cur = article._post;
        openMoreMenus.delete(cur.id);
        if (editingPosts.has(cur.id)) {
          editingPosts.delete(cur.id);
        } else {
          editingPosts.set(cur.id, { draft: cur.body || '', saving: false, error: '' });
        }
        syncPostCard(article, cur);
        const ta = article.querySelector('.post-body-wrap textarea');
        if (ta) {
          ta.focus();
        }
      });

      deleteBtn = actionButton(t('delete'), 'danger post-more-item');
      deleteBtn.dataset.action = 'delete';
      if (moreDropdown) deleteBtn.setAttribute('role', 'menuitem');
      deleteBtn.addEventListener('click', () => {
        const triggerFocus = deleteBtn.closest('.post-owner-actions')
          ? deleteBtn : article.querySelector('.post-more-trigger') || deleteBtn;
        openMoreMenus.delete(article._post.id);
        if (moreDropdown) moreDropdown.hidden = true;
        void deletePost(article._post, deleteBtn, triggerFocus);
      });
      overflowContainer.append(editBtn, deleteBtn);
      actions.append(el('div', 'post-owner-actions'));
    } else {
      reportBtn = actionButton(t('report'), 'post-more-item');
      reportBtn.dataset.action = 'report';
      if (moreDropdown) reportBtn.setAttribute('role', 'menuitem');
      reportBtn.addEventListener('click', () => {
        const triggerFocus = article.querySelector('.post-more-trigger') || reportBtn;
        openMoreMenus.delete(article._post.id);
        if (moreDropdown) moreDropdown.hidden = true;
        openReportDialog('POST', article._post.id, undefined, undefined, triggerFocus);
      });
      overflowContainer.append(reportBtn);
    }
  }

  article._like.disabled = editingPosts.has(post.id);
  syncLike(article._like, post);
  const commentText = comments.label(post);
  const commentLblSpan = commentBtn.querySelector?.('.action-pill-label');
  if (commentLblSpan) commentLblSpan.textContent = commentText;
  else commentBtn.textContent = commentText;
  commentBtn.setAttribute('aria-expanded', String(commentsOpen));

  const shareLabel = shareBtn.querySelector?.('.action-pill-label');
  if (shareLabel) shareLabel.textContent = t('share');
  else shareBtn.textContent = t('share');
  if (editBtn && deleteBtn && moreDropdown) {
    const quick = post.mine && feedMediaFilter === 'mine';
    const row = actions.querySelector('.post-owner-actions');
    row.hidden = !quick;
    moreBtn.hidden = quick;
    if (quick) {
      openMoreMenus.delete(post.id);
      moreDropdown.hidden = true;
    }
    const parent = quick ? row : moreDropdown;
    if (editBtn.parentElement !== parent) {
      for (const button of [editBtn, deleteBtn]) {
        if (quick) button.removeAttribute('role');
        else button.setAttribute('role', 'menuitem');
        parent.append(button);
      }
    }
  }
  if (editBtn) {
    editBtn.textContent = t('edit');
  }
  if (deleteBtn) {
    deleteBtn.textContent = t('delete');
  }
  if (reportBtn) {
    reportBtn.textContent = t('report');
  }

  reactions.syncPills(reactionBar, article, post);

}

function createInlineEditForm({ initialValue, maxLength, ariaLabel, busy, errorKey, onInput, onCancel, onSave }) {
  const form = el('div', 'inline-edit-form');
  const textarea = el('textarea', 'text-input inline-edit-input');
  textarea.maxLength = maxLength;
  textarea.rows = 3;
  textarea.value = initialValue;
  textarea.disabled = busy;
  if (ariaLabel) {
    textarea.setAttribute('aria-label', ariaLabel);
  }
  const counter = el('span', 'muted post-counter', `${initialValue.length}/${maxLength}`);
  textarea.addEventListener('input', () => {
    counter.textContent = `${textarea.value.length}/${maxLength}`;
    onInput(textarea.value);
  });
  const status = el('p', 'status-message');
  status.setAttribute('role', 'alert');
  setStatus(status, errorKey);

  const actionsRow = el('div', 'inline-edit-actions');
  const btnGroup = el('div', 'inline-edit-buttons');
  const cancelBtn = el('button', 'button button-secondary', t('cancel'));
  cancelBtn.type = 'button';
  cancelBtn.dataset.editAction = 'cancel';
  cancelBtn.disabled = busy;
  cancelBtn.addEventListener('click', onCancel);

  const saveBtn = el('button', 'button button-primary', busy ? t('saving') : t('save'));
  saveBtn.type = 'button';
  saveBtn.dataset.editAction = 'save';
  saveBtn.disabled = busy;
  saveBtn.addEventListener('click', onSave);

  btnGroup.append(cancelBtn, saveBtn);
  actionsRow.append(counter, btnGroup);
  form.append(textarea, status, actionsRow);
  return form;
}

function syncInlineEditForm(form, editState, maxLength, ariaLabel) {
  const textarea = form.querySelector('textarea');
  const counter = form.querySelector('.post-counter');
  const status = form.querySelector('.status-message');
  const cancelBtn = form.querySelector('[data-edit-action="cancel"]');
  const saveBtn = form.querySelector('[data-edit-action="save"]');
  if (textarea) {
    textarea.disabled = editState.saving;
    if (ariaLabel) {
      textarea.setAttribute('aria-label', ariaLabel);
    }
    if (textarea.value !== editState.draft && env.document.activeElement !== textarea) {
      textarea.value = editState.draft;
    }
  }
  if (counter && textarea) {
    counter.textContent = `${textarea.value.length}/${maxLength}`;
  }
  if (status) {
    setStatus(status, editState.error);
  }
  if (cancelBtn) {
    cancelBtn.textContent = t('cancel');
    cancelBtn.disabled = editState.saving;
  }
  if (saveBtn) {
    saveBtn.textContent = editState.saving ? t('saving') : t('save');
    saveBtn.disabled = editState.saving;
  }
}

async function savePostEdit(post, article) {
  const editState = editingPosts.get(post.id);
  if (!editState || editState.saving) {
    return;
  }
  const nextBody = editState.draft.trim();
  if (!nextBody) {
    editState.error = 'editEmpty';
    syncPostCard(article, post);
    const ta = article.querySelector('.post-body-wrap textarea');
    if (ta) {
      ta.focus();
    }
    return;
  }
  if (nextBody.length > 1000) {
    editState.error = 'postTooLong';
    syncPostCard(article, post);
    const ta = article.querySelector('.post-body-wrap textarea');
    if (ta) {
      ta.focus();
    }
    return;
  }
  const epoch = uiEpoch;
  editState.saving = true;
  editState.error = '';
  syncPostCard(article, post);
  try {
    const updated = await client.request(`/posts/${encodeURIComponent(post.id)}`, {
      method: 'PATCH',
      body: { body: nextBody },
    });
    if (epoch !== uiEpoch || !account) {
      return;
    }
    const targetPost = posts.find((item) => item.id === post.id) || post;
    Object.assign(targetPost, updated);
    editingPosts.delete(targetPost.id);
    syncPostCard(article, targetPost);
    focusEditReturnTarget(article);
  } catch (error) {
    if (epoch !== uiEpoch) {
      return;
    }
    editState.saving = false;
    if (error instanceof SocialSessionError) {
      expireSession();
      return;
    }
    if (error instanceof SocialApiError && error.payload?.error?.code === 'SOCIAL_FEATURE_DISABLED') {
      void handleError(error, 'editFailed', els.feedStatus);
      return;
    }
    editState.error = 'editFailed';
    syncPostCard(article, post);
  }
}

async function sharePost(post, button) {
  if (button.disabled) return;
  const url = `${env.window.location.origin || ''}/social/#post-${encodeURIComponent(post.id)}`;
  button.disabled = true;
  try {
    const nav = env.navigator;
    if (typeof nav?.share === 'function' && (!nav.canShare || nav.canShare({ url }))) {
      await nav.share({ url });
      setCardStatus(post.id, '');
    } else {
      await nav.clipboard.writeText(url);
      setCardStatus(post.id, 'copied', true);
    }
  } catch (error) {
    if (error?.name !== 'AbortError') setCardStatus(post.id, 'shareFailed');
  } finally {
    button.disabled = false;
  }
}

function formatTime(value) {
  return formatAbsoluteTime(value, lang);
}

let cancelPendingConfirmDialog = null;

function confirmAction(message, returnFocusOverride = null, options = {}) {
  const dlg = env.document?.getElementById?.('confirm-dialog');
  const msgEl = env.document?.getElementById?.('confirm-dialog-message');
  const okBtn = env.document?.getElementById?.('confirm-dialog-ok');
  const cancelBtn = env.document?.getElementById?.('confirm-dialog-cancel');
  if (!dlg || typeof dlg.showModal !== 'function' || !msgEl || !okBtn || !cancelBtn) {
    return env.window.confirm(message);
  }
  if (typeof cancelPendingConfirmDialog === 'function') {
    cancelPendingConfirmDialog();
  }
  const returnFocus = returnFocusOverride || env.document?.activeElement || null;
  msgEl.textContent = message;
  okBtn.textContent = options.confirmLabel || t('delete');
  okBtn.classList?.toggle('is-danger', options.tone === 'danger');
  cancelBtn.textContent = options.cancelLabel || t('cancel');
  return new Promise((resolve) => {
    let done = false;
    const finish = (result) => {
      if (done) return;
      done = true;
      if (cancelPendingConfirmDialog === onCancel) {
        cancelPendingConfirmDialog = null;
      }
      okBtn.removeEventListener?.('click', onOk);
      cancelBtn.removeEventListener?.('click', onCancel);
      dlg.removeEventListener?.('cancel', onCancel);
      dlg.removeEventListener?.('close', onCancel);
      if (dlg.open) dlg.close();
      if (!result && returnFocus && returnFocus.isConnected) {
        returnFocus.focus?.();
      }
      resolve(result);
    };
    const onOk = () => finish(true);
    const onCancel = () => finish(false);
    cancelPendingConfirmDialog = onCancel;
    okBtn.addEventListener('click', onOk);
    cancelBtn.addEventListener('click', onCancel);
    dlg.addEventListener('cancel', onCancel);
    dlg.addEventListener('close', onCancel);
    if (dlg.open) {
      finish(false);
      return;
    }
    dlg.showModal();
  });
}

async function deletePost(post, button, returnFocusTarget = null) {
  const epoch = uiEpoch;
  const confirmed = confirmAction(t('confirmDeletePost'), returnFocusTarget, { tone: 'danger' });
  if (confirmed && typeof confirmed.then === 'function' ? !(await confirmed) : !confirmed) {
    return;
  }
  if (epoch !== uiEpoch || !account) {
    return;
  }
  button.disabled = true;
  try {
    await client.request(`/posts/${encodeURIComponent(post.id)}`, { method: 'DELETE' });
    if (epoch === uiEpoch && account) {
      posts = posts.filter((item) => item.id !== post.id);
      editingPosts.delete(post.id);
      cardStatuses.delete(post.id);
      comments.clearStatus(post.id);
      pruneMedia();
      reconcileFeed();
      setStatus(els.feedStatus, posts.length ? 'deleted' : emptyFeedStatusKey(), true);
    }
  } catch (error) {
    if (epoch === uiEpoch) {
      await handleCardError(error, 'deleteFailed', post.id);
      button.disabled = false;
    }
  }
}

async function applyAuthorFilter(profile) {
  if (!profile || !profile.userId) {
    return;
  }
  if (activeWorkspaceView === 'chat') {
    void requestChatView('feed');
  }
  shortVideos?.clear?.(false);
  const leftFocusedPost = clearFocusedPost();
  if (feedMediaFilter === 'mine' || feedMediaFilter === 'following') setMediaFilter('all');
  const changed = leftFocusedPost || authorFilter?.userId !== profile.userId;
  if (changed && !leftFocusedPost) clearFeedRows();
  authorFilter = {
    userId: profile.userId,
    displayName: displayName(profile),
  };
  renderAuthorFilterChip();
  authors?.close?.();
  if (els.authorFilterChip && !els.authorFilterChip.hidden) els.authorFilterClear?.focus();
  await loadFeed(true);
  if (account && (!env.document.activeElement || !env.document.activeElement.isConnected)) {
    if (els.authorFilterClear && els.authorFilterChip && !els.authorFilterChip.hidden) {
      els.authorFilterClear.focus();
    } else if (els.feedSearchInput) {
      els.feedSearchInput.focus();
    }
  }
}

function onPostPublished(post) {
  clearLoginPassword();
  const isServerFiltered = Boolean(focusedPostId || authorFilter || searchQuery || feedMediaFilter === 'following');
  const isMediaFiltered = !postMatchesMediaFilter(post);
  const isHiddenShort = featureConfig?.shortVideosVisible === false && shortVideo(post);
  setStatus(
    els.composerStatus,
    (isServerFiltered || isMediaFiltered || isHiddenShort) ? 'postPublishedFiltered' : 'postPublished',
    true,
  );
  if (!isServerFiltered && !isHiddenShort) {
    posts = [post].concat(posts.filter((item) => item.id !== post.id));
    reconcileFeed();
    setStatus(els.feedStatus, visiblePostsStatusKey(), !visiblePostsCount());
  }
}

async function completeSignIn(payload, options = {}) {
  const focused = env.document.activeElement;
  const focusIsLeaving = !focused || focused === env.document.body || els.signedOut.contains(focused);
  setSignedIn(payload.user || null, options);
  if (focusIsLeaving && !els.workspace.hidden) {
    els.feedTitle.focus();
  }
  await loadFeed(true);
}

async function signIn(event) {
  event.preventDefault();
  const identifier = els.loginIdentifier.value.trim();
  const password = els.loginPassword.value;
  if (!identifier) {
    els.loginIdentifier.setAttribute('aria-invalid', 'true');
  } else {
    els.loginIdentifier.removeAttribute('aria-invalid');
  }
  if (!password) {
    els.loginPassword.setAttribute('aria-invalid', 'true');
  } else {
    els.loginPassword.removeAttribute('aria-invalid');
  }
  if (!identifier || !password) {
    setStatus(els.loginStatus, 'signinValidation');
    (!identifier ? els.loginIdentifier : els.loginPassword).focus();
    return;
  }
  discardStartupRestore();
  const focusedAtSubmit = env.document.activeElement;
  els.loginButton.disabled = true;
  els.loginButton.textContent = t('signingIn');
  setStatus(els.loginStatus, '');
  try {
    const payload = await client.login(identifier, password);
    els.loginPassword.value = '';
    els.loginIdentifier.removeAttribute('aria-invalid');
    els.loginPassword.removeAttribute('aria-invalid');
    await completeSignIn(payload, { justRegistered: false });
  } catch (error) {
    const errCode = error instanceof SocialApiError ? error.payload?.error?.code : null;
    if (errCode === 'SOCIAL_FEATURE_DISABLED') {
      await handleError(error, 'signinFailed', els.loginStatus);
      return;
    }
    if (!account) {
      if (errCode === 'SIGN_IN_LOCKED' || errCode === 'RATE_LIMITED' || error?.status === 429) {
        const seconds = authRetryAfterSeconds(error);
        const fallback = errCode === 'SIGN_IN_LOCKED' ? 'signInLocked' : 'signInRateLimited';
        setStatus(els.loginStatus, seconds ? 'signInWait' : fallback, false, seconds ? { seconds } : {});
      } else if (errCode === 'ACCOUNT_SUSPENDED') {
        setStatus(els.loginStatus, 'accountSuspended');
      } else if (errCode === 'INVALID_CREDENTIALS' || errCode === 'WRONG_PASSWORD') {
        setStatus(els.loginStatus, 'signinFailed');
      } else {
        setStatus(els.loginStatus, error instanceof TypeError ? 'signInConnection' : 'signInUnavailable');
      }
      const focusedNow = env.document.activeElement;
      if (focusedNow === focusedAtSubmit || focusedNow === env.document.body) {
        els.loginStatus.scrollIntoView?.({ block: 'nearest' });
      }
    }
  } finally {
    els.loginButton.disabled = false;
    els.loginButton.textContent = t('signinButton');
  }
}

let signOutPromptOpen = false;

// Every sign-out entry point (desktop header and the Account dialog) asks for
// confirmation first, so a stray tap can never end the session immediately.
async function requestSignOut(trigger = null) {
  if (signOutPromptOpen || !account) {
    return;
  }
  signOutPromptOpen = true;
  let confirmed = false;
  try {
    const returnFocus = trigger || env.document?.activeElement || null;
    const prompt = confirmAction(t('confirmSignOut'), returnFocus, { confirmLabel: t('signout') });
    confirmed = prompt && typeof prompt.then === 'function' ? await prompt : prompt;
  } finally {
    signOutPromptOpen = false;
  }
  if (!confirmed || !account) {
    return;
  }
  void signOut();
}

async function signOut() {
  els.logoutButton.disabled = true;
  setLogoutLabel(t('signingOut'));
  const revoke = client.logout();
  clearSocialState();
  if (!els.signedOut.hidden) {
    els.loginIdentifier.focus();
  }
  const result = await revoke;
  els.logoutButton.disabled = false;
  setLogoutLabel(t('signout'));
  if (!account) {
    setStatus(els.loginStatus, result.revoked ? 'signedOut' : 'signoutUnconfirmed', result.revoked);
  }
}

function handleSearchInput() {
  const next = els.feedSearchInput.value.trim();
  if (els.feedSearchClear) {
    els.feedSearchClear.hidden = !els.feedSearchInput.value;
  }
  if (searchDebounceTimer) {
    clearTimeout(searchDebounceTimer);
  }
  searchDebounceTimer = setTimeout(() => {
    searchDebounceTimer = null;
    applySearchQuery(next);
  }, 300);
}

function triggerImmediateSearch() {
  if (searchDebounceTimer) {
    clearTimeout(searchDebounceTimer);
    searchDebounceTimer = null;
  }
  const next = els.feedSearchInput.value.trim();
  if (els.feedSearchClear) {
    els.feedSearchClear.hidden = !els.feedSearchInput.value;
  }
  applySearchQuery(next);
}

function applySearchQuery(next) {
  if (!clearFocusedPost()) {
    if (searchQuery === next) return;
    clearFeedRows();
  }
  searchQuery = next;
  renderAuthorFilterChip();
  void loadFeed(true);
}

function clearSearch() {
  if (searchDebounceTimer) {
    clearTimeout(searchDebounceTimer);
    searchDebounceTimer = null;
  }
  els.feedSearchInput.value = '';
  if (els.feedSearchClear) {
    els.feedSearchClear.hidden = true;
  }
  els.feedSearchInput.focus();
  applySearchQuery('');
}

function getElements() {
  return {
    headerNavTabs: $('header-nav-tabs'),
    navTabFeed: $('nav-tab-feed'),
    navTabChat: $('nav-tab-chat'),
    navTabFriends: $('nav-tab-friends'),
    navTabShorts: $('nav-tab-shorts'),
    chatUnreadBadge: $('chat-unread-badge'),
    activityDisclosure: $('activity-disclosure'),
    activityTrigger: $('activity-trigger'),
    activityUnreadBadge: $('activity-unread-badge'),
    activityMarkRead: $('activity-mark-read'),
    activityStatus: $('activity-status'),
    activityList: $('activity-list'),
    activityBanner: $('activity-banner'),
    sessionUserPill: $('session-user-pill'),
    shortsButton: $('shorts-button'),
    feedControls: $('feed-controls'),
    feedMediaFilters: $('feed-media-filters'),
    composerQuickPhoto: $('composer-quick-photo'),
    composerQuickVideo: $('composer-quick-video'),
    mediaLightbox: $('media-lightbox'),
    mediaLightboxImg: $('media-lightbox-img'),
    mediaLightboxCaption: $('media-lightbox-caption'),
    mediaLightboxClose: $('media-lightbox-close'),
    authorDialogBio: $('author-dialog-bio'),
    authorDialogAliasForm: $('author-dialog-alias-form'),
    authorDialogAliasInput: $('author-dialog-alias'),
    authorDialogAliasSave: $('author-dialog-alias-save'),
    authorDialogAliasStatus: $('author-dialog-alias-status'),
    contextPanel: $('context-panel'),
    workspaceStream: $('workspace-stream'),
    authorDialogMessage: $('author-dialog-message'),
    settingsDisclosure: $('settings-disclosure'),
    settingsTrigger: $('settings-trigger'),
    settingsDeleteAccount: $('settings-delete-account'),
    viButton: $('lang-vi-button'),
    enButton: $('lang-en-button'),
    jaButton: $('lang-ja-button'),
    koButton: $('lang-ko-button'),
    zhButton: $('lang-zh-button'),
    esButton: $('lang-es-button'),
    themeToggle: $('theme-toggle'),
    themeToggleLabel: $('theme-toggle-label'),
    themeIconMoon: $('theme-icon-moon'),
    themeIconSun: $('theme-icon-sun'),
    homeLink: $('home-link'),
    welcomeSocialPreview: $('welcome-social-preview'),
    welcome: $('welcome'),
    welcomeLoading: $('social-loading'),
    workspaceSkeleton: $('workspace-skeleton'),
    workspace: $('workspace'),
    signedOut: $('signed-out-panel'),
    session: $('session-panel'),
    composer: $('composer-panel'),
    loginForm: $('login-form'),
    loginIdentifier: $('login-identifier'),
    loginPassword: $('login-password'),
    loginButton: $('login-button'),
    loginStatus: $('login-status'),
    sessionAvatar: $('session-avatar'),
    navProfileAvatar: $('nav-profile-avatar'),
    sessionUser: $('session-user'),
    logoutButton: $('logout-button'),
    composerAvatar: $('composer-avatar'),
    composerDetails: $('composer-details'),
    postBody: $('post-body'),
    postAudience: $('post-audience'),
    postMedia: $('post-media'),
    mediaSelected: $('media-selected'),
    mediaPreviewThumb: $('media-preview-thumb'),
    mediaName: $('media-name'),
    mediaSize: $('media-size'),
    mediaRemove: $('media-remove'),
    postCounter: $('post-counter'),
    postSubmit: $('post-submit'),
    composerStatus: $('composer-status'),
    refreshButton: $('refresh-button'),
    feedSearchInput: $('feed-search-input'),
    feedSearchClear: $('feed-search-clear'),
    authorFilterChip: $('author-filter-chip'),
    authorFilterLabel: $('author-filter-label'),
    authorFilterClear: $('author-filter-clear'),
    feedTitle: $('feed-title'),
    feedStatus: $('feed-status'),
    feedList: $('feed-list'),
    loadMoreButton: $('load-more-button'),
    reportDialog: $('report-dialog'),
    reportReason: $('report-reason'),
    reportDetails: $('report-details'),
    reportDetailsCounter: $('report-details-counter'),
    reportCancel: $('report-cancel'),
    reportSubmit: $('report-submit'),
    reportStatus: $('report-status'),
    peopleDialog: $('reaction-people'),
    peopleTitle: $('reaction-people-title'),
    peopleList: $('reaction-people-list'),
    peopleStatus: $('reaction-people-status'),
    peopleMore: $('reaction-people-more'),
    peopleClose: $('reaction-people-close'),
    authorDialog: $('author-dialog'),
    authorDialogBack: $('author-dialog-back'),
    authorDialogBarTitle: $('author-dialog-bar-title'),
    authorDialogAvatar: $('author-dialog-avatar'),
    authorDialogTitle: $('author-dialog-title'),
    authorDialogRelationBadge: $('author-dialog-relation-badge'),
    authorDialogCount: $('author-dialog-count'),
    authorStatFollowersBtn: $('author-stat-followers-btn'),
    authorStatFollowersValue: $('author-stat-followers-value'),
    authorStatFollowingBtn: $('author-stat-following-btn'),
    authorStatFollowingValue: $('author-stat-following-value'),
    authorDialogFollow: $('author-dialog-follow'),
    authorDialogFriend: $('author-dialog-friend'),
    authorDialogFriendDecline: $('author-dialog-friend-decline'),
    authorDialogStatus: $('author-dialog-status'),
    authorDialogClose: $('author-dialog-close'),
    authorDialogFilter: $('author-dialog-filter'),
    authorProfileMainView: $('author-profile-main-view'),
    authorProfileTabs: $('author-profile-tabs'),
    authorTabPosts: $('author-tab-posts'),
    authorTabShorts: $('author-tab-shorts'),
    authorProfileContentStatus: $('author-profile-content-status'),
    authorProfilePosts: $('author-profile-posts'),
    authorProfileShorts: $('author-profile-shorts'),
    authorProfileMore: $('author-profile-more'),
    authorConnectionsView: $('author-connections-view'),
    authorConnectionsStatus: $('author-connections-status'),
    authorConnectionsList: $('author-connections-list'),
    authorConnectionsMore: $('author-connections-more'),
    announcementCard: $('announcement-card'),
    announcementTitle: $('announcement-title'),
    announcementBody: $('announcement-body'),
    updateBanner: $('update-banner'),
    updateBannerTitle: $('update-banner-title'),
    updateBannerBody: $('update-banner-body'),
    updateBannerAction: $('update-banner-action'),
    updateBannerLater: $('update-banner-later'),
    unavailablePanel: $('unavailable-panel'),
    unavailableBody: $('unavailable-body'),
    mediaHelp: $('media-help'),
    feedPanel: $('feed-panel'),
  };
}

// The entry point owns navigation and session changes. Each controller owns
// its own transient state and reads current session/post identity on demand.
function initFeedControllers(overrides = {}) {
  const session = {
    epoch: () => uiEpoch,
    signedIn: () => Boolean(account),
    enabled: () => surfaceState === 'enabled',
    expire: expireSession,
  };
  const ui = { el, t, actionButton, setStatus, formatTime, handleError, createSvgIcon, language: () => lang };
  const cards = {
    findPost: id => posts.find(item => item.id === id),
    findCardForPost, syncPostCard, setCardStatus, handleCardError,
  };
  feedContext = { session, ui, cards };
  media = createFeedMedia({
    client, env, els, session, el, actionButton, createSvgIcon, t,
    hasPost: id => Boolean(cards.findPost(id)),
    onDoubleTap: post => reactions.heartOnPhoto(post),
  });
  comments = createComments({
    language: () => lang,
    client, session, ui, media, cards, confirmAction, openAuthorProfile, openReport: openReportDialog,
    createInlineEditForm, syncInlineEditForm, document: env.document,
    makeId: () => env.crypto.randomUUID(), feedStatus: els.feedStatus,
  });
  reactions = createPostReactions({
    client, session, els, ui, media, cards, pruneMedia, isRefreshing: () => feedLoading,
  });
  composer = createComposer({
    client, els, env, session, t, setStatus, handleError, onPublished: onPostPublished,
    videoEnabled: () => !featureConfig || featureConfig.videoUploadsEnabled,
    ...(typeof overrides.prepareImage === 'function' ? { prepareImage: overrides.prepareImage } : {}),
  });
  activityBanner?.clear();
  activityBanner = createActivityBanner({
    client, session, els, el, t,
    createAvatarNode: media.createAvatarNode,
    openFriends: (tab, actorId) => openChatFriends(tab, actorId),
    onMarkedRead: (id) => activity?.markItemRead?.(id),
  });
  activity = createActivity({
    client, session, els, el, t, setStatus, createAvatarNode: media.createAvatarNode,
    language: () => lang,
    openPost: openShortVideoPost, openAuthorProfile,
    openFriends: (tab, actorId) => openChatFriends(tab, actorId),
    openConversation: (convId) => openChatConversation(convId),
    onBannerActivity: (item) => activityBanner?.announce?.(item),
    isVisible: () => !env.document.hidden,
  });
}

// ---------------------------------------------------------------------------
// Lazy feature loading
// ---------------------------------------------------------------------------

function isMember() {
  return surfaceState === 'enabled' && Boolean(account);
}

function currentGoogleWebClientId() {
  return (featureConfig && featureConfig.googleWebClientId) || '';
}

function ensureLazy(key, loader) {
  const existing = lazyCache[key];
  if (existing) return existing;
  const epoch = lazyEpoch;
  const promise = Promise.resolve().then(() => loader(epoch));
  lazyCache[key] = promise;
  lazyPending.add(promise);
  promise.then(
    () => { lazyPending.delete(promise); },
    () => {
      lazyPending.delete(promise);
      if (lazyCache[key] === promise) delete lazyCache[key];
    },
  );
  return promise;
}

function isDocumentHidden() {
  const doc = env.document;
  if (!doc) return false;
  if (typeof doc.visibilityState === 'string') return doc.visibilityState === 'hidden';
  return doc.hidden === true;
}

function currentPrefetchSignals() {
  const win = env.window;
  return readPrefetchSignals({
    navigator: env.navigator || win?.navigator,
    document: env.document,
    matchMedia: typeof win?.matchMedia === 'function' ? (query) => win.matchMedia(query) : null,
  });
}

function currentPrefetchPolicy() {
  return resolvePrefetchPolicy(currentPrefetchSignals());
}

function activePrefetchScheduler() {
  const override = appOverrides.prefetchScheduler;
  if (override) return override;
  const win = env.window;
  return {
    setTimeout: (callback, delay) => (typeof win?.setTimeout === 'function'
      ? win.setTimeout(callback, delay) : setTimeout(callback, delay)),
    clearTimeout: (handle) => (typeof win?.clearTimeout === 'function'
      ? win.clearTimeout(handle) : clearTimeout(handle)),
    requestIdleCallback: typeof win?.requestIdleCallback === 'function'
      ? (callback, options) => win.requestIdleCallback(callback, options) : null,
    cancelIdleCallback: typeof win?.cancelIdleCallback === 'function'
      ? (handle) => win.cancelIdleCallback(handle) : null,
  };
}

function cancelIdlePrefetch() {
  if (idlePrefetchHandle == null) return;
  const handle = idlePrefetchHandle;
  const usesIdle = idlePrefetchUsesIdle;
  idlePrefetchHandle = null;
  idlePrefetchUsesIdle = false;
  const scheduler = activePrefetchScheduler();
  if (usesIdle && typeof scheduler.cancelIdleCallback === 'function') {
    scheduler.cancelIdleCallback(handle);
  } else {
    scheduler.clearTimeout(handle);
  }
}

function armIdlePrefetchWindow(epoch) {
  const scheduler = activePrefetchScheduler();
  const run = () => {
    idlePrefetchHandle = null;
    idlePrefetchUsesIdle = false;
    if (epoch !== lazyEpoch || !isMember() || isDocumentHidden()) return;
    const policy = currentPrefetchPolicy();
    idlePrefetchPolicy = policy;
    if (!policy.allowIdle) return;
    lazyPrefetched = true;
    prefetchLazyFeatures();
  };
  if (typeof scheduler.requestIdleCallback === 'function') {
    idlePrefetchUsesIdle = true;
    idlePrefetchHandle = scheduler.requestIdleCallback(run, { timeout: IDLE_PREFETCH_TIMEOUT_MS });
  } else {
    idlePrefetchUsesIdle = false;
    idlePrefetchHandle = scheduler.setTimeout(run, IDLE_PREFETCH_FALLBACK_MS);
  }
}

// Returning members get the feed first. The feature wave waits for the first
// feed page to settle, then for a genuine idle window, and its size follows
// the connection/device policy (see prefetch-policy.js). Hidden documents
// defer the wave until they become visible again.
function scheduleIdlePrefetch() {
  if (!feedRendered || idlePrefetchHandle != null || lazyPrefetched || !isMember()) return;
  const policy = currentPrefetchPolicy();
  idlePrefetchPolicy = policy;
  if (!policy.allowIdle) {
    // No idle wave on this connection/device: notes will not hydrate in the
    // background, so release the friends rail immediately.
    markNotesSettled();
    return;
  }
  const epoch = lazyEpoch;
  const scheduler = activePrefetchScheduler();
  const arm = () => {
    idlePrefetchHandle = null;
    if (epoch !== lazyEpoch || !isMember() || isDocumentHidden()) return;
    armIdlePrefetchWindow(epoch);
  };
  idlePrefetchUsesIdle = false;
  idlePrefetchHandle = scheduler.setTimeout(arm, IDLE_PREFETCH_SETTLE_MS);
}

function prefetchFeature(feature) {
  if (!isMember()) return;
  switch (feature) {
    case 'notes':
      void ensureNotes().catch(() => { markNotesSettled(); });
      break;
    case 'chat': void ensureChat().catch(() => {}); break;
    case 'shorts': void ensureShorts().catch(() => {}); break;
    case 'account': void ensureAccount().catch(() => {}); break;
    case 'authors': void ensureAuthorDialog().catch(() => {}); break;
    case 'reports': void ensureReports().catch(() => {}); break;
    case 'bots': void ensureBots().catch(() => {}); break;
    default: break;
  }
}

function prefetchLazyFeatures() {
  if (!isMember()) return;
  const features = idlePrefetchPolicy?.features || PREFETCH_FEATURES;
  if (!features.includes('notes')) markNotesSettled();
  for (const feature of features) prefetchFeature(feature);
}

const INTENT_PREFETCH_EVENTS = ['pointerenter', 'focus', 'touchstart'];

function intentPrefetchTargets() {
  return [
    [els.navTabChat, 'chat'],
    [els.navTabFriends, 'chat'],
    [$('activity-find-friends'), 'chat'],
    [els.navTabShorts, 'shorts'],
    [els.shortsButton, 'shorts'],
    [els.sessionUserPill, 'account'],
    [$('nav-tab-profile'), 'account'],
    [$('notes-panel'), 'notes'],
    [$('notes-compose'), 'notes'],
  ];
}

function prefetchOnIntent(feature) {
  if (!isMember()) return;
  if (!allowIntentPrefetch(currentPrefetchSignals())) return;
  prefetchFeature(feature);
}

function bindIntentPrefetch() {
  if (intentPrefetchBindings.length > 0) return;
  for (const [element, feature] of intentPrefetchTargets()) {
    if (!element || typeof element.addEventListener !== 'function') continue;
    for (const type of INTENT_PREFETCH_EVENTS) {
      const handler = () => prefetchOnIntent(feature);
      element.addEventListener(type, handler);
      intentPrefetchBindings.push({ element, type, handler });
    }
  }
}

function unbindIntentPrefetch() {
  if (intentPrefetchBindings.length === 0) return;
  const bindings = intentPrefetchBindings;
  intentPrefetchBindings = [];
  for (const { element, type, handler } of bindings) {
    element.removeEventListener?.(type, handler);
  }
}

// Resolves once queued idle prefetches and in-flight feature imports settle.
// While a settle/idle window is still pending it waits only the bounded turns.
// Browsers never need to call this; tests and diagnostics use it.
export async function whenSocialAppIdle() {
  for (let turn = 0; turn < 6; turn += 1) {
    await new Promise((resolve) => setTimeout(resolve, 0));
    if (lazyPending.size > 0) {
      await Promise.allSettled([...lazyPending]);
    }
    if (idlePrefetchHandle == null && lazyPending.size === 0) return;
  }
  while (lazyPending.size > 0) {
    await Promise.allSettled([...lazyPending]);
    await new Promise((resolve) => setTimeout(resolve, 0));
  }
}

function ensureNotes() {
  const pending = ensureLazy('notes', async (epoch) => {
    const { initSocialNotes } = await import('./social-notes.js');
    if (epoch !== lazyEpoch) return null;
    notesPanel = initSocialNotes({
      document: env.document,
      window: env.window,
      client,
      url: env.URL,
      makeAvatar: media.createAvatarNode,
      makeId: () => env.crypto.randomUUID(),
      sessionExpired: expireSession,
      socialDisabled: (error) => void handleError(error),
      reportNote: (id, version, onSent) => openReportDialog('NOTE', id, version, onSent),
      confirmAction,
      onHydrated: () => markNotesSettled(),
      autoRefreshPaused: () => socialChat?.isRealtimeConnected?.() === true,
    });
    notesPanel.setLanguage(lang);
    if (env.document.hidden) notesPanel.setForeground(false);
    notesPanel.setEnabled(isMember());
    return notesPanel;
  });
  pending?.catch?.(() => markNotesSettled());
  return pending;
}

function refreshNotesPanel() {
  if (notesPanel) {
    void notesPanel.refresh();
    return;
  }
  if (isMember()) void ensureNotes().catch(() => {});
}

function ensureShorts() {
  return ensureLazy('shorts', async (epoch) => {
    const [{ initShortVideos }] = await Promise.all([
      import('./social-short-videos.js'),
      ensureStyles('shorts'),
    ]);
    if (epoch !== lazyEpoch) return null;
    shortVideos = initShortVideos({
      document: env.document,
      window: env.window,
      client,
      viewerId: () => account?.id || null,
      createAvatarNode: media.createAvatarNode,
      openAuthorProfile: (authorId, name, triggerEl) => void openAuthorProfile(authorId, name, triggerEl),
      getAuthorFollowState: (authorId) => authors?.followState?.(authorId),
      onFollowChanged: (authorId, res) => authors?.followChanged?.(authorId, res),
      openOriginal: (postId) => void openShortVideoPost(postId),
      beforeOpen: () => {
        media.suspendPlayback();
        env.document.querySelectorAll('video').forEach((video) => {
          if (video.id !== 'chat-call-remote-video' && video.id !== 'chat-call-local-video') {
            video.pause?.();
          }
        });
      },
      reactionWrites: reactions.writes,
      onReactionsChanged: reactions.sync,
      onCommentsChanged: comments.onCommentsChanged,
      openReport: (commentId, trigger, onSent) => openReportDialog('COMMENT', commentId, undefined, onSent, trigger),
      confirmAction,
      onError: (error) => {
        if (error instanceof SocialSessionError || error?.payload?.error?.code === 'SOCIAL_FEATURE_DISABLED') {
          void handleError(error, 'feedError', els.feedStatus);
        }
      },
      // social-app owns the trigger buttons so a click can load this module on demand.
      autoBindTriggers: false,
    });
    shortVideos.setLanguage(lang);
    shortVideos.setEnabled(isMember() && featureConfig?.shortVideosVisible !== false);
    return shortVideos;
  });
}

let pendingClipDeepLinkOpened = false;

function pendingClipIdFromPath() {
  const path = String(env.window?.location?.pathname || '');
  const match = path.match(/^\/social\/clip\/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\/?$/i);
  return match ? match[1].toLowerCase() : null;
}

function openPendingClipDeepLink() {
  if (pendingClipDeepLinkOpened || !isMember() || featureConfig?.shortVideosVisible === false) return;
  const postId = pendingClipIdFromPath();
  if (!postId) return;
  // Shared /social/clip/<id> links must open explicitly after sign-in or
  // restore; idle prefetch is disabled on save-data/2G/low-memory devices.
  pendingClipDeepLinkOpened = true;
  openShortsDialog(postId, null);
}

function openShortsDialog(postId = null, trigger = null) {
  if (shortVideos) {
    shortVideos.openPost(postId, trigger || undefined);
    return;
  }
  const epoch = lazyEpoch;
  void ensureShorts().then((controller) => {
    if (!controller || epoch !== lazyEpoch) return;
    controller.openPost(postId, trigger || undefined);
  }).catch(() => {});
}

function ensureAccount() {
  return ensureLazy('account', async (epoch) => {
    const { initSocialAccount } = await import('./social-account.js');
    if (epoch !== lazyEpoch) return null;
    socialAccount = initSocialAccount({
      document: env.document,
      window: env.window,
      client,
      acquireGoogleIdToken: appOverrides.acquireGoogleIdToken,
      getGoogleWebClientId: currentGoogleWebClientId,
      createAvatarNode: media.createAvatarNode,
      onSessionExpired: expireSession,
      onOpenBots: (trigger) => openBotsDialog(trigger),
      onProfileUpdated: (profileData) => {
        if (account && profileData?.displayName) {
          account = { ...account, displayName: profileData.displayName,
            avatarUrl: profileData.avatarUrl ?? account.avatarUrl };
          if ('coverUrl' in profileData) appearance?.setCover('account-cover', profileData.coverUrl);
          updateUserIdentityChrome();
        }
      },
    });
    socialAccount.applyLanguage(lang);
    if (account) socialAccount.setSignedIn(account, signedInOptions);
    else socialAccount.clear();
    return socialAccount;
  });
}

function openAccountDialog(trigger) {
  if (socialAccount) {
    socialAccount.openDialog(trigger);
    return;
  }
  const epoch = lazyEpoch;
  void ensureAccount().then((controller) => {
    if (!controller || epoch !== lazyEpoch) return;
    controller.openDialog(trigger);
  }).catch(() => {});
}

function ensureBots() {
  return ensureLazy('bots', async (epoch) => {
    const { initSocialBots } = await import('./social-bots.js');
    if (epoch !== lazyEpoch) return null;
    socialBots = initSocialBots({
      document: env.document,
      window: env.window,
      client,
      onSessionExpired: expireSession,
    });
    socialBots?.applyLanguage(lang);
    if (account) socialBots?.setSignedIn(account);
    else socialBots?.clear();
    return socialBots;
  });
}

function openBotsDialog(trigger, opts) {
  if (socialBots) {
    socialBots.openDialog(trigger, opts);
    return;
  }
  const epoch = lazyEpoch;
  void ensureBots().then((controller) => {
    if (!controller || epoch !== lazyEpoch) return;
    controller.openDialog(trigger, opts);
  }).catch(() => {});
}

function ensureReports() {
  return ensureLazy('reports', async (epoch) => {
    const { createReportDialog } = await import('./feed/report-dialog.js');
    if (epoch !== lazyEpoch) return null;
    const { session } = feedContext;
    reports = createReportDialog({
      document: env.document, client, els, session, setStatus,
      refreshNotes: () => { if (notesPanel) return notesPanel.refresh(); },
    });
    reports.updateCounter();
    return reports;
  });
}

function openReportDialog(targetType, targetId, expectedNoteVersion, onSent, returnFocusOverride) {
  if (reports) {
    reports.open(targetType, targetId, expectedNoteVersion, onSent, returnFocusOverride);
    return;
  }
  const epoch = lazyEpoch;
  const focus = returnFocusOverride ?? env.document?.activeElement ?? null;
  void ensureReports().then((controller) => {
    if (!controller || epoch !== lazyEpoch) return;
    controller.open(targetType, targetId, expectedNoteVersion, onSent, focus);
  }).catch(() => {});
}

function ensureAuthorDialog() {
  return ensureLazy('authors', async (epoch) => {
    const [{ createAuthorDialog }] = await Promise.all([
      import('./feed/author-dialog.js'),
      ensureShorts().catch(() => null),
    ]);
    if (epoch !== lazyEpoch) return null;
    const { session, ui } = feedContext;
    authors = createAuthorDialog({
      document: env.document, client, els, session, ui,
      viewer: () => account,
      createAvatarNode: media.createAvatarNode,
      loadFullPhoto: media.loadFullPhoto,
      setCover: url => appearance?.setCover('author-cover', url),
      shorts: () => shortVideos,
      shortsEnabled: () => featureConfig?.shortVideosVisible !== false,
      openPost: openShortVideoPost, applyAuthorFilter,
      message: id => openChatDirectWithUser(id),
      membershipChanged: () => {
        home?.membershipChanged();
        void activity?.refresh?.();
      },
      contactAliasChanged: () => {
        socialChat?.invalidateContacts?.();
        void socialChat?.refreshInbox?.();
        home?.membershipChanged();
      },
      refreshFollowing: () => { if (feedMediaFilter === 'following') void loadFeed(true); },
    });
    authors.translate();
    return authors;
  });
}

function openAuthorProfile(userId, name, trigger) {
  if (authors) return authors.open(userId, name, trigger);
  const epoch = lazyEpoch;
  return ensureAuthorDialog().then((controller) => {
    if (!controller || epoch !== lazyEpoch) return undefined;
    return controller.open(userId, name, trigger);
  }).catch(() => undefined);
}

function applyChatViewState(view) {
  dismissReactions(env.document);
  activeWorkspaceView = view === 'chat' ? 'chat' : 'feed';
  applyWorkspaceViewChrome();
  if (activeWorkspaceView === 'feed' && env.window?.location?.hash?.startsWith('#chat')) {
    env.window.location.hash = '#lang-' + lang;
  }
}

function ensureChat() {
  return ensureLazy('chat', async (epoch) => {
    const [{ initSocialChat }] = await Promise.all([
      import('./social-chat.js'),
      ensureStyles('chat'),
    ]);
    if (epoch !== lazyEpoch) return null;
    const chat = initSocialChat({
      document: env.document,
      window: env.window,
      client,
      stompFactory: appOverrides.stompFactory,
      makeAvatar: media.createAvatarNode,
      makeId: () => env.crypto.randomUUID(),
      URLImpl: env.URL,
      FormDataImpl: env.FormData,
      WebSocketImpl: appOverrides.WebSocket || (env.window && env.window.WebSocket),
      onUnreadChange: updateChatUnreadChrome,
      confirmAction,
      onReportConversation: (id, onSent, trigger) => openReportDialog('CONVERSATION', id, undefined, onSent, trigger),
      openProfile: (id, name, trigger) => void openAuthorProfile(id, name, trigger),
      onFriendsChanged: () => {
        void activity.refresh();
        home?.membershipChanged();
      },
      onViewChange: (view) => applyChatViewState(view),
      onActivityEvent: (envelope) => activity?.handleActivityEvent?.(envelope),
      onSessionExpired: expireSession,
    });
    socialChat = chat;
    chat.setLanguage(lang);
    chat.setEnabled(isMember());
    if (account) chat.setSignedIn(account);
    if (env.document.hidden) chat.setForeground(false);
    const pending = chatViewRequest;
    if (pending && pending.seq > chatAppliedViewSeq) {
      chatAppliedViewSeq = pending.seq;
      if (chatViewRequest === pending) chatViewRequest = null;
      chat.setActiveView(pending.view, pending.options);
    }
    return chat;
  });
}

function requestChatView(view, options = {}) {
  const target = view === 'chat' ? 'chat' : 'feed';
  const seq = ++chatViewSeq;
  if (socialChat) {
    chatAppliedViewSeq = seq;
    chatViewRequest = null;
    socialChat.setActiveView(target, options);
    return Promise.resolve(socialChat);
  }
  chatViewRequest = { view: target, options, seq };
  applyChatViewState(target);
  const epoch = lazyEpoch;
  return ensureChat().then((chat) => {
    if (!chat || epoch !== lazyEpoch) return null;
    if (chatViewRequest && chatViewRequest.seq > chatAppliedViewSeq) {
      const pending = chatViewRequest;
      chatAppliedViewSeq = pending.seq;
      chatViewRequest = null;
      chat.setActiveView(pending.view, pending.options);
    }
    return chat;
  }).catch(() => null);
}

function openChatFriends(tab, actorId) {
  if (socialChat) {
    socialChat.openFriends(tab, actorId);
    return;
  }
  const epoch = lazyEpoch;
  void ensureChat().then((chat) => {
    if (!chat || epoch !== lazyEpoch) return;
    chat.openFriends(tab, actorId);
  }).catch(() => {});
}

function openChatDirectWithUser(userId) {
  if (socialChat) {
    socialChat.openDirectWithUser(userId);
    return;
  }
  const epoch = lazyEpoch;
  void ensureChat().then((chat) => {
    if (!chat || epoch !== lazyEpoch) return;
    chat.openDirectWithUser(userId);
  }).catch(() => {});
}

function openChatConversation(convId) {
  if (!convId) return Promise.resolve();
  return requestChatView('chat').then((chat) => {
    if (!chat || typeof chat.openConversation !== 'function') return undefined;
    return chat.openConversation(convId);
  }).catch(() => undefined);
}

export function initSocialApp(overrides = {}) {
  home?.setViewer(null);
  home = null;
  unbindIntentPrefetch();
  cancelIdlePrefetch();
  notesPanel?.setEnabled(false);
  shortVideos?.setEnabled(false);
  activityBanner?.clear();
  activityBanner = null;
  socialChat?.clear();
  activeWorkspaceView = 'feed';
  chatUnreadCount = 0;
  pendingHashChat = null;
  pendingRestore = null;
  preferences?.setSignedIn(false);
  authors?.clear();
  reports?.close();
  // Invalidate callbacks before binding a fresh client to a new document.
  uiEpoch += 1;
  env.window?.clearInterval?.(activityTimer);
  activityTimer = null;
  if (railReleaseTimer != null) {
    env.window?.clearTimeout?.(railReleaseTimer);
    railReleaseTimer = null;
  }
  railHydrationPending = false;
  railNotesSettled = false;
  railHomeSettled = false;
  notificationTick = 0;
  media?.clear();
  composer?.revokeSelectedPreview();
  // Drop lazy controllers and in-flight loads from the previous document.
  notesPanel = null;
  shortVideos = null;
  socialAccount = null;
  socialChat = null;
  authors = null;
  reports = null;
  feedContext = null;
  appOverrides = overrides;
  signedInOptions = {};
  lazyEpoch += 1;
  lazyCache = Object.create(null);
  lazyPending.clear();
  lazyPrefetched = false;
  idlePrefetchPolicy = null;
  stylePromises = Object.create(null);
  chatViewSeq = 0;
  chatAppliedViewSeq = 0;
  chatViewRequest = null;

  surfaceState = 'loading';
  featureConfig = null;
  updateNotice = null;
  account = null;
  env = {
    document: overrides.document || globalThis.document,
    window: overrides.window || globalThis.window,
    fetch: overrides.fetch || globalThis.fetch,
    localStorage: 'localStorage' in overrides ? overrides.localStorage : globalThis.localStorage,
    navigator: overrides.navigator || globalThis.navigator,
    history: overrides.history || (globalThis.window && globalThis.window.history),
    URL: overrides.URL || globalThis.URL,
    crypto: overrides.crypto || globalThis.crypto,
    FormData: overrides.FormData || globalThis.FormData,
  };

  client = createSocialClient(env.fetch);
  // Mirror the pre-paint boot guard into JS state; the attribute stays on
  // <html> until setSignedIn or a restore failure settles the shell so the
  // skeleton and workspace share one geometry across the swap.
  setStartupHintPending(readSignedInHint());
  els = getElements();
  initFeedControllers(overrides);
  const getGoogleWebClientId = () => currentGoogleWebClientId();
  socialAuth = initSocialAuth({
    document: env.document,
    window: env.window,
    client,
    acquireGoogleIdToken: overrides.acquireGoogleIdToken,
    getGoogleWebClientId,
    onAuthIntent: discardStartupRestore,
    onSignedIn: (payload, options) => completeSignIn(payload, options),
    onFeatureDisabled: (error, statusEl) => handleError(error, 'signinFailed', statusEl),
    getLoginStatusEl: () => els.loginStatus,
  });
  preferences = initPreferences({
    $,
    client,
    expireSession,
    win: env.window,
    getWebPushPublicKey: () => featureConfig?.webPushPublicKey || null,
  });
  const noticesBtn = env.document.getElementById('notices-open');
  const noticesBadge = env.document.getElementById('notices-badge');
  const noticesDialog = env.document.getElementById('notices-dialog');
  const noticesClose = env.document.getElementById('notices-close');
  const noticesStatus = env.document.getElementById('notices-status');
  const noticesList = env.document.getElementById('notices-list');
  const noticesTitleEl = env.document.getElementById('notices-title');

  function updateNoticesBadge(items) {
    if (!noticesBadge) return;
    const unread = Array.isArray(items) ? items.filter((item) => item && !item.readAt).length : 0;
    noticesBadge.textContent = unread > 99 ? '99+' : String(unread);
    noticesBadge.hidden = unread === 0;
  }

  function renderAccountNotices(items) {
    if (!noticesList) return;
    noticesList.textContent = '';
    if (!Array.isArray(items) || items.length === 0) {
      if (noticesStatus) {
        noticesStatus.textContent = t('noticesEmpty');
        noticesStatus.hidden = false;
      }
      return;
    }
    if (noticesStatus) noticesStatus.hidden = true;
    for (const item of items) {
      const card = env.document.createElement('article');
      card.className = item?.readAt ? 'activity-item' : 'activity-item is-unread';
      const body = env.document.createElement('p');
      body.textContent = String(item?.body || '');
      const meta = env.document.createElement('div');
      meta.className = 'activity-meta';
      const when = item?.createdAt ? new Date(item.createdAt).toLocaleString() : '';
      const timeEl = env.document.createElement('small');
      timeEl.textContent = when;
      meta.appendChild(timeEl);
      if (!item?.readAt) {
        const badge = env.document.createElement('span');
        badge.className = 'status-badge';
        badge.textContent = t('noticesUnreadBadge');
        meta.appendChild(badge);
        const btn = env.document.createElement('button');
        btn.type = 'button';
        btn.className = 'button button-secondary';
        btn.textContent = t('noticesMarkRead');
        btn.addEventListener('click', async () => {
          btn.disabled = true;
          try {
            await client.markAccountNoticeRead(item.id);
            item.readAt = new Date().toISOString();
            updateNoticesBadge(items);
            renderAccountNotices(items);
          } catch (error) {
            btn.disabled = false;
            if (error instanceof SocialSessionError) expireSession();
          }
        });
        meta.appendChild(btn);
      }
      card.appendChild(body);
      card.appendChild(meta);
      noticesList.appendChild(card);
    }
  }

  async function refreshAccountNotices({ silent = false } = {}) {
    if (!account || typeof client?.getAccountNotices !== 'function') return;
    if (!silent && noticesStatus) {
      noticesStatus.textContent = t('noticesLoading');
      noticesStatus.hidden = false;
    }
    try {
      const items = await client.getAccountNotices({ lang });
      updateNoticesBadge(items);
      if (!silent) renderAccountNotices(items);
    } catch (error) {
      if (error instanceof SocialSessionError) {
        expireSession();
        return;
      }
      if (!silent && noticesStatus) {
        noticesStatus.textContent = t('noticesError');
        noticesStatus.hidden = false;
      }
    }
  }

  noticesUi = {
    setSignedIn(active) {
      if (noticesBtn) noticesBtn.hidden = !active;
      if (!active) {
        if (noticesBadge) noticesBadge.hidden = true;
        if (noticesDialog?.open) noticesDialog.close();
        return;
      }
      void refreshAccountNotices({ silent: true });
    },
  };
  noticesBtn?.addEventListener('click', () => {
    if (!account || !noticesDialog?.showModal) return;
    if (els.settingsDisclosure) els.settingsDisclosure.open = false;
    noticesDialog.showModal();
    noticesTitleEl?.focus?.();
    void refreshAccountNotices({ silent: false });
  });
  noticesClose?.addEventListener('click', () => {
    noticesDialog?.close?.();
  });
  try {
    const serviceWorker = env.navigator?.serviceWorker;
    if (serviceWorker && typeof serviceWorker.register === 'function') {
      serviceWorker.register('/social/sw.js', { scope: '/social/' }).catch(() => {});
    }
    if (serviceWorker && typeof serviceWorker.addEventListener === 'function') {
      serviceWorker.addEventListener('message', (event) => {
        const data = event?.data;
        if (data?.type !== 'nexachat-notification-click' || !data.convId) return;
        const convId = String(data.convId);
        if (!account) {
          // The tab may still be signed out or restoring its session: keep the
          // target and open it after sign-in, like a #chat/<id> deep link.
          pendingHashChat = { open: true, conversationId: convId };
          return;
        }
        void requestChatView('chat', { initialConversationId: convId });
      });
    }
  } catch {
    // Service workers are optional outside secure browser contexts.
  }
  appearance = initAppearance({
    $, document: env.document, client, expire: expireSession,
    updateProfile: patch => socialAccount?.updatePhotos?.(patch),
    openProfile: (id, trigger) => void openAuthorProfile(id, account?.displayName || '', trigger),
  });

  lang = preferredLanguage(env.window?.location?.hash);
  account = null;
  posts = [];
  nextCursor = null;
  feedLoading = false;
  feedRendered = false;
  feedRequestSeq = 0;
  searchQuery = '';
  searchDebounceTimer = null;
  authorFilter = null;
  focusedPostId = null;
  pendingHashPostId = postIdFromHash(env.window && env.window.location && env.window.location.hash);
  pendingHashPostSeq += 1;
  pendingHashChat = chatTargetFromHash(env.window && env.window.location && env.window.location.hash);

  cardStatuses = new Map();
  editingPosts = new Map();
  openMoreMenus = new Set();
  feedMediaFilter = 'all';
  activity.render();

  if (typeof cancelPendingConfirmDialog === 'function') {
    cancelPendingConfirmDialog();
  }

  surfaceState = 'loading';
  featureConfig = null;
  updateNotice = null;
  configRequest = 0;

  els.viButton.addEventListener('click', () => setLanguage('vi'));
  els.enButton.addEventListener('click', () => setLanguage('en'));
  els.jaButton?.addEventListener?.('click', () => setLanguage('ja'));
  els.koButton?.addEventListener?.('click', () => setLanguage('ko'));
  els.zhButton?.addEventListener?.('click', () => setLanguage('zh'));
  els.esButton?.addEventListener?.('click', () => setLanguage('es'));
  if (LAZY_LANGUAGES.has(lang)) {
    const initialLang = lang;
    void loadSocialLocale(initialLang).then(() => {
      if (lang === initialLang) applyLanguage();
    }).catch(() => {
      if (lang === initialLang) commitLanguage('en');
    });
  }
  if (els.themeToggle) {
    els.themeToggle.addEventListener('click', toggleTheme);
    env.window?.addEventListener?.('storage', (event) => {
      if (event.key === THEME_KEY || event.key === LEGACY_THEME_KEY || event.key === null) applyInitialTheme();
    });
    try {
      env.window?.matchMedia?.('(prefers-color-scheme: dark)')?.addEventListener?.('change', () => {
        if (!readStoredTheme()) applyInitialTheme();
      });
    } catch {
      // Live OS theme updates are optional.
    }
  }
  if (els.settingsDisclosure && typeof els.settingsDisclosure.addEventListener === 'function') {
    els.settingsDisclosure.addEventListener('keydown', (event) => {
      if (event.key === 'Escape' && els.settingsDisclosure.open) {
        event.preventDefault();
        els.settingsDisclosure.open = false;
        els.settingsTrigger?.focus?.();
      }
    });
  }

  const homeChat = {
    setActiveView: (view, options) => { void requestChatView(view, options); },
    openDirectWithUser: (userId) => { openChatDirectWithUser(userId); },
    openFriends: (tab, actorId) => { openChatFriends(tab, actorId); },
  };
  home = initHome({
    $, el, doc: env.document, client, avatar: media.createAvatarNode,
    chat: homeChat, profile: trigger => openAccountDialog(trigger),
    bots: trigger => openBotsDialog(trigger), expireSession,
    onSettled: () => markHomeSettled(),
  });
  if (els.feedMediaFilters) {
    const filterButtons = Array.from(els.feedMediaFilters.querySelectorAll('.feed-filter-pill'));
    for (const btn of filterButtons) {
      btn.addEventListener('click', () => {
        if (!btn.dataset.filter) return;
        const nextFilter = btn.dataset.filter;
        const scopeKey = (value) => (value === 'mine' ? 'mine' : value === 'following' ? 'following' : 'all');
        const prevScope = scopeKey(feedMediaFilter);
        const changedScope = scopeKey(nextFilter) !== prevScope;
        const serverScoped = nextFilter === 'mine' || nextFilter === 'following';
        setMediaFilter(nextFilter);
        if (serverScoped) {
          authorFilter = null;
          clearFocusedPost();
          renderAuthorFilterChip();
        }
        if (changedScope && (nextFilter === 'following' || prevScope === 'following')) {
          clearFeedRows();
        } else {
          reconcileFeed();
        }
        if (nextFilter === 'mine' || changedScope) {
          // Show already loaded rows immediately, then page the whole author's
          // feed with a fresh cursor, even if no own post was in the viewport.
          void loadFeed(true);
        } else {
          setStatus(els.feedStatus, visiblePostsStatusKey(), !visiblePostsCount());
        }
      });
    }
  }
  const openComposerWithAccept = (accept) => {
    if (!els.composerDetails) return;
    els.composerDetails.open = true;
    if (els.postMedia) {
      els.postMedia.setAttribute('accept', accept);
      els.postMedia.click?.();
    }
    els.postBody?.focus?.();
  };
  els.composerQuickPhoto?.addEventListener('click', () => {
    openComposerWithAccept('image/jpeg,image/png,image/webp');
  });
  els.composerQuickVideo?.addEventListener('click', () => {
    if (featureConfig && !featureConfig.videoUploadsEnabled) return;
    openComposerWithAccept('video/mp4');
  });
  els.composerDetails?.querySelector?.('.media-picker-pill')?.addEventListener('click', () => {
    applyVideoGate();
  });

  if (env.document && typeof env.document.addEventListener === 'function') {
    env.document.addEventListener('click', (event) => {
      if (openMoreMenus.size > 0 && !event.target?.closest?.('.post-more-menu')) {
        const closedIds = [...openMoreMenus];
        openMoreMenus.clear();
        for (const postId of closedIds) {
          const card = findCardForPost(postId);
          if (card) syncPostCard(card, card._post);
        }
      }
      if (els.activityDisclosure && els.activityDisclosure.open
          && typeof els.activityDisclosure.contains === 'function'
          && !els.activityDisclosure.contains(event.target)) {
        els.activityDisclosure.open = false;
      }
      if (!els.settingsDisclosure || !els.settingsDisclosure.open) {
        return;
      }
      if (typeof els.settingsDisclosure.contains === 'function' && !els.settingsDisclosure.contains(event.target)) {
        els.settingsDisclosure.open = false;
      }
    });
  }
  if (env.window && typeof env.window.addEventListener === 'function') {
    env.window.addEventListener('hashchange', () => {
      const nextHash = env.window.location.hash;
      const hashChat = chatTargetFromHash(nextHash);
      if (hashChat) {
        if (account) {
          void requestChatView('chat', { initialConversationId: hashChat.conversationId });
        } else {
          pendingHashChat = hashChat;
        }
        return;
      }
      const hashPostId = postIdFromHash(nextHash);
      if (hashPostId) {
        pendingHashPostId = hashPostId;
        if (account && activeWorkspaceView === 'chat') {
          void requestChatView('feed');
        }
        if (account) {
          void resolvePendingHashPost();
        }
        return;
      }
      const next = preferredLanguage(nextHash, lang);
      if (next !== lang) {
        lang = next;
        applyLanguage();
      }
      if (account && activeWorkspaceView === 'chat'
          && !languageFromHash(nextHash) && nextHash !== '#chat' && nextHash !== '#main') {
        void requestChatView('feed');
      }
    });
    env.window.addEventListener('pagehide', () => {
      resumeInFlight = null;
      notesPanel?.setForeground(false);
      notesPanel?.clear();
      shortVideos?.clear();
      socialChat?.setForeground(false);
    });
    env.window.addEventListener('pageshow', (event) => {
      if (!event.persisted) return;
      clearLoginPassword();
      if (!env.document.hidden) void resumeWorkspace();
    });
  }
  $('activity-find-friends')?.addEventListener('click', () => {
    els.activityDisclosure.open = false;
    openChatFriends();
  });
  $('nav-tab-friends')?.addEventListener('click', () => openChatFriends('friends'));
  $('nav-tab-profile')?.addEventListener('click', (event) => {
    const trigger = event.currentTarget;
    openAccountDialog(trigger);
  });
  els.sessionUserPill?.addEventListener('click', () => {
    // initSocialAccount binds its own listener once loaded; until then this
    // fallback loads the module and opens the dialog for the same click.
    if (socialAccount) return;
    const trigger = els.sessionUserPill;
    void ensureAccount().then((controller) => {
      if (controller) controller.openDialog(trigger);
    }).catch(() => {});
  });
  els.navTabFeed?.addEventListener('click', () => {
    void requestChatView('feed');
  });
  els.navTabChat?.addEventListener('click', () => {
    void requestChatView('chat');
  });
  els.navTabShorts?.addEventListener('click', (event) => {
    const trigger = event.currentTarget || els.navTabShorts;
    openShortsDialog(null, trigger);
  });
  els.shortsButton?.addEventListener('click', () => {
    openShortsDialog(null, els.shortsButton);
  });
  els.loginForm.addEventListener('submit', (event) => void signIn(event));
  els.loginIdentifier.addEventListener('input', () => {
    els.loginIdentifier.removeAttribute('aria-invalid');
  });
  els.loginPassword.addEventListener('input', () => {
    els.loginPassword.removeAttribute('aria-invalid');
  });
  els.logoutButton.addEventListener('click', () => void requestSignOut(els.logoutButton));
  $('account-logout-button')?.addEventListener('click', () => void requestSignOut($('account-logout-button')));
  els.updateBannerLater?.addEventListener('click', dismissUpdateNotice);
  els.updateBannerAction?.addEventListener('click', (event) => {
    const bridge = env.window?.nexachatDesktop;
    if (!bridge || typeof bridge.openExternal !== 'function') {
      return;
    }
    event.preventDefault();
    try {
      void Promise.resolve(bridge.openExternal(officialDownloadUrl(lang)))
        .then((opened) => {
          if (opened === false) {
            navigateToOfficialDownload();
          }
        })
        .catch(navigateToOfficialDownload);
    } catch {
      navigateToOfficialDownload();
    }
  });

  els.refreshButton.addEventListener('click', () => {
    void loadFeed(true);
    refreshNotesPanel();
    void home?.refresh(true);
    void activity.refresh();
  });
  els.loadMoreButton.addEventListener('click', () => {
    feedAutoLoadPaused = false;
    void loadFeed(false);
  });
  if (els.feedSearchInput) {
    els.feedSearchInput.addEventListener('input', handleSearchInput);
    els.feedSearchInput.addEventListener('keydown', (event) => {
      if (event.key === 'Enter') {
        event.preventDefault();
        triggerImmediateSearch();
      }
    });
  }
  if (els.feedSearchClear) {
    els.feedSearchClear.addEventListener('click', clearSearch);
  }
  if (els.authorFilterClear) {
    els.authorFilterClear.addEventListener('click', () => {
      if (!clearFocusedPost()) {
        authorFilter = null;
        clearFeedRows();
      }
      renderAuthorFilterChip();
      if (els.authorFilterChip?.hidden) els.feedSearchInput?.focus();
      void loadFeed(true);
    });
  }
  // BFCache can fire pageshow and visibilitychange for one return. Share the
  // check only within that visible interval, never across a new background trip.
  let resumeInFlight = null;
  async function resumeWorkspace() {
    if (resumeInFlight) return;
    home?.resume();
    const current = bootstrapConfig();
    resumeInFlight = current;
    try {
      await current;
      if (resumeInFlight !== current) return;
    } finally {
      if (resumeInFlight === current) resumeInFlight = null;
    }
    // A restored page can return to the background while configuration loads.
    if (env.document.hidden) return;
    notesPanel?.setForeground(true);
    socialChat?.setForeground(true);
    scheduleIdlePrefetch();
    checkNotifications(true);
  }

  env.document.addEventListener('visibilitychange', () => {
    if (env.document.hidden) {
      resumeInFlight = null;
      cancelIdlePrefetch();
      home?.pause();
      notesPanel?.setForeground(false);
      shortVideos?.pause();
      socialChat?.setForeground(false);
    } else {
      void resumeWorkspace();
    }
  });

  applyInitialTheme();
  applySurfaceState();
  applyLanguage();
  setStatus(els.feedStatus, '');
  return bootstrapConfig({ attemptRestore: true });
}

if (typeof globalThis.document !== 'undefined' && globalThis.document.getElementById('login-form')) {
  void initSocialApp();
}
