import { createSocialClient, fetchSocialConfig, SocialApiError, SocialSessionError } from './social-client.js';
import { initSocialNotes } from './social-notes.js';
import { initShortVideos, shortVideo } from './social-short-videos.js';
import { authRetryAfterSeconds, initSocialAuth } from './social-auth.js';
import { initSocialAccount } from './social-account.js';
import { initSocialChat } from './social-chat.js';
import { officialDownloadUrl, resolveUpdateNotice, snoozeUpdateNotice } from './social-update.js';
import {
  ALLOWED_IMAGE_MIME_TYPES,
  ALLOWED_VIDEO_MIME_TYPES,
  canonicalImageRequestPath,
  canonicalVideoRequestPath,
  imageUuid,
  isMediaId,
  safeAvatarFilePath,
  videoUuid,
} from './social-media.js';

const HEART = '❤️';
const LIKE = '👍';
const REACTION_META = Object.freeze({
  [LIKE]: { labelKey: 'reactionLike', tone: 'like' },
  [HEART]: { labelKey: 'reactionLove', tone: 'love' },
  '😂': { labelKey: 'reactionHaha', tone: 'haha' },
  '😮': { labelKey: 'reactionWow', tone: 'wow' },
  '😢': { labelKey: 'reactionSad', tone: 'sad' },
  '🙏': { labelKey: 'reactionThanks', tone: 'thanks' },
});
const REACTION_EMOJIS = Object.keys(REACTION_META);
const MAX_FEED_IMAGES = 10;
const THEME_KEY = 'social.theme';
const LANGUAGE_KEY = 'social.language';
const SITE_LANGUAGE_KEY = 'nexachat-lang';

const TEXT = {
  vi: {
    skip: 'Bỏ qua đến nội dung',
    title: 'NexaChat Social',
    signinTitle: 'Đăng nhập',
    identifier: 'Số điện thoại hoặc email đã xác minh',
    password: 'Mật khẩu',
    signinButton: 'Đăng nhập',
    signingIn: 'Đang đăng nhập…',
    signinFailed: 'Không đăng nhập được. Kiểm tra thông tin đăng nhập rồi thử lại.',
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
    signedOut: 'Đã đăng xuất trên trình duyệt này.',
    signoutUnconfirmed: 'Đã đăng xuất cục bộ, nhưng máy chủ chưa xác nhận thu hồi phiên.',
    composerTitle: 'Viết bài',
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
    videoSizeError: 'Video MP4 phải nhỏ hơn hoặc bằng 25 MiB.',
    videoNeedsCaption: 'Video cần kèm nội dung chú thích trước khi đăng.',
    uploading: 'Đang tải lên…',
    uploadFailed: 'Không tải được tệp lên. Thử lại khi bạn sẵn sàng.',
    loadVideo: 'Tải video',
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
    disclosure: 'Mọi tài khoản NexaChat đều có thể xem bài viết. Bài viết không được mã hóa đầu cuối.',
    feedTitle: 'Bảng tin',
    refresh: 'Làm mới',
    loadMore: 'Tải thêm',
    loading: 'Đang tải…',
    empty: 'Chưa có bài viết nào. Hãy là người đầu tiên chia sẻ.',
    noSearchResults: 'Không tìm thấy bài viết phù hợp.',
    searchPlaceholder: 'Tìm bài viết theo từ khóa…',
    searchAria: 'Tìm kiếm bài viết',
    clearSearch: 'Xóa tìm kiếm',
    authorFilterLabel: 'Đang lọc theo: {name}',
    clearAuthorFilter: 'Bỏ lọc tác giả',
    originalClipPost: 'Bài đăng gốc',
    exitOriginalClip: 'Quay lại bảng tin',
    feedError: 'Không tải được bảng tin. Thử lại sau.',
    commentsError: 'Không tải được bình luận.',
    retry: 'Thử lại',
    sessionExpired: 'Phiên đã hết hạn. Đăng nhập lại để tiếp tục.',
    comments: '{count} bình luận',
    commentsOne: '1 bình luận',
    commentsZero: 'Bình luận',
    commentEmpty: 'Chưa có bình luận nào.',
    commentLabel: 'Viết bình luận',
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
    like: 'Thích',
    reactionLike: 'Thích',
    reactionLove: 'Yêu thích',
    reactionHaha: 'Haha',
    reactionWow: 'Wow',
    reactionSad: 'Buồn',
    reactionThanks: 'Biết ơn',
    removeReaction: 'Bỏ cảm xúc {emoji}',
    reactionHint: 'Nhấn giữ rồi rê để chọn cảm xúc, hoặc dùng phím mũi tên xuống.',
    addReaction: 'Chọn cảm xúc',
    reactWith: 'Thả cảm xúc {emoji}',
    copy: 'Sao chép',
    copied: 'Đã sao chép.',
    copyFailed: 'Không sao chép được.',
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
    themeToDark: 'Chuyển sang giao diện tối',
    themeToLight: 'Chuyển sang giao diện sáng',
    basicSettings: 'Cài đặt',
    basicSettingsTitle: 'Cài đặt',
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
    filterAll: 'Tất cả',
    filterPhotos: 'Ảnh',
    filterVideos: 'Video',
    filterMine: 'Bài viết của tôi',
    reactionPeople: 'Người đã thả {emoji}',
    reactionPeopleEmpty: 'Chưa có ai thả cảm xúc này.',
    reactionPeopleError: 'Không tải được danh sách người thả cảm xúc.',
    noFilteredResults: 'Không có bài viết nào trong mục này.',
    quickPhoto: 'Ảnh',
    quickVideo: 'Video ngắn',
    moreActions: 'Tùy chọn bài viết',
    videoBadge: 'Video · MP4',
    expandImage: 'Phóng to ảnh',
    filterGroupLabel: 'Lọc bài viết',
    lightboxLabel: 'Xem ảnh đầy đủ',
    closeModal: 'Đóng',
    activityTitle: 'Thông báo',
    activityMarkAllRead: 'Đánh dấu đã đọc',
    activityEmpty: 'Chưa có thông báo mới.',
    activityError: 'Chưa tải được thông báo.',
    activityReacted: '{name} đã thả cảm xúc vào bài viết của bạn',
    activityCommented: '{name} đã bình luận bài viết của bạn',
    activityRepliedNote: '{name} đã phản hồi ghi chú của bạn',
    activityAddedContact: '{name} đã thêm bạn vào danh bạ',
    justNow: 'Vừa xong',
    minutesAgo: '{count} phút trước',
    hoursAgo: '{count} giờ trước',
    daysAgo: '{count} ngày trước',
    messageAuthor: 'Nhắn tin',
    chatInboxHeading: 'Tin nhắn',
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
    chatFilterAll: 'Tất cả',
    chatFilterUnread: 'Chưa đọc',
    chatFilterArchived: 'Lưu trữ',
    chatFilterGroups: 'Nhóm',
    chatPinnedLabel: 'Đã ghim',
    chatArchiveBtn: 'Lưu trữ',
    chatCallAudioBtn: 'Gọi thoại',
    chatCallVideoBtn: 'Gọi video',
    chatLightboxDownload: 'Tải xuống',
    chatEmptyHeading: 'Chọn một cuộc trò chuyện',
    chatEmptyBody: 'Tin nhắn được đồng bộ tức thì với ứng dụng NexaChat trên điện thoại.',
    chatBackToInbox: 'Hộp thư',
    chatWallpaperBtn: 'Hình nền chat',
    chatLoadOlder: 'Tải tin nhắn cũ hơn',
    chatAttach: 'Đính kèm',
    chatComposerLabel: 'Nhập tin nhắn',
    chatSend: 'Gửi',
    chatCancel: 'Hủy',
    chatRemoveAttachment: 'Gỡ tệp',
    chatAttachMenuFile: 'Tệp',
    chatAttachMenuLocation: 'Vị trí',
    locationDialogTitle: 'Gửi vị trí hiện tại',
    locationLabelHint: 'Nhãn (tùy chọn)',
    locationSendBtn: 'Gửi vị trí',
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
    signingIn: 'Signing in…',
    signinFailed: 'Could not sign in. Check the account details and try again.',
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
    signedOut: 'Signed out in this browser.',
    signoutUnconfirmed: 'Signed out locally, but the server did not confirm session revocation.',
    composerTitle: 'Write a post',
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
    videoSizeError: 'MP4 video must be at most 25 MiB.',
    videoNeedsCaption: 'A video needs a caption before posting.',
    uploading: 'Uploading…',
    uploadFailed: 'Could not upload the file. Try again when ready.',
    loadVideo: 'Load video',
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
    disclosure: 'Every NexaChat account can see your post. Posts are not end-to-end encrypted.',
    feedTitle: 'Feed',
    refresh: 'Refresh',
    loadMore: 'Load more',
    loading: 'Loading…',
    empty: 'No posts yet. Be the first to share.',
    noSearchResults: 'No matching posts found.',
    searchPlaceholder: 'Search posts by keyword…',
    searchAria: 'Search posts',
    clearSearch: 'Clear search',
    authorFilterLabel: 'Filtering by: {name}',
    clearAuthorFilter: 'Clear author filter',
    originalClipPost: 'Original post',
    exitOriginalClip: 'Return to feed',
    feedError: 'Could not load the feed. Try again later.',
    commentsError: 'Could not load comments.',
    retry: 'Retry',
    sessionExpired: 'The session expired. Sign in again to continue.',
    comments: '{count} comments',
    commentsOne: '1 comment',
    commentsZero: 'Comments',
    commentEmpty: 'No comments yet.',
    commentLabel: 'Write a comment',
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
    like: 'Like',
    reactionLike: 'Like',
    reactionLove: 'Love',
    reactionHaha: 'Haha',
    reactionWow: 'Wow',
    reactionSad: 'Sad',
    reactionThanks: 'Thanks',
    removeReaction: 'Remove reaction {emoji}',
    reactionHint: 'Hold and slide to choose a reaction, or press Down Arrow.',
    addReaction: 'Add reaction',
    reactWith: 'React with {emoji}',
    copy: 'Copy',
    copied: 'Copied.',
    copyFailed: 'Could not copy.',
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
    themeToDark: 'Switch to dark theme',
    themeToLight: 'Switch to light theme',
    basicSettings: 'Settings',
    basicSettingsTitle: 'Settings',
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
    navMessages: 'Messages',
    navShorts: 'Short videos',
    navFriends: 'Friends', navProfile: 'Profile', navClips: 'Clips',
    filterAll: 'All',
    filterPhotos: 'Photos',
    filterVideos: 'Videos',
    filterMine: 'My posts',
    reactionPeople: 'People who reacted with {emoji}',
    reactionPeopleEmpty: 'No one has used this reaction yet.',
    reactionPeopleError: 'Could not load people who reacted.',
    noFilteredResults: 'No posts match this tab yet.',
    quickPhoto: 'Photo',
    quickVideo: 'Short video',
    moreActions: 'Post options',
    videoBadge: 'Video · MP4',
    expandImage: 'View photo',
    filterGroupLabel: 'Filter posts',
    lightboxLabel: 'Full-size photo view',
    closeModal: 'Close',
    activityTitle: 'Notifications',
    activityMarkAllRead: 'Mark all read',
    activityEmpty: 'No notifications yet.',
    activityError: 'Could not load notifications.',
    activityReacted: '{name} reacted to your post',
    activityCommented: '{name} commented on your post',
    activityRepliedNote: '{name} replied to your note',
    activityAddedContact: '{name} added you as a contact',
    justNow: 'Just now',
    minutesAgo: '{count}m ago',
    hoursAgo: '{count}h ago',
    daysAgo: '{count}d ago',
    messageAuthor: 'Message',
    chatInboxHeading: 'Messages',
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
    chatFilterAll: 'All',
    chatFilterUnread: 'Unread',
    chatFilterArchived: 'Archived',
    chatFilterGroups: 'Groups',
    chatPinnedLabel: 'Pinned',
    chatArchiveBtn: 'Archive',
    chatCallAudioBtn: 'Voice call',
    chatCallVideoBtn: 'Video call',
    chatLightboxDownload: 'Download',
    chatEmptyHeading: 'Select a conversation',
    chatEmptyBody: 'Messages stay synchronized live with your NexaChat mobile app.',
    chatBackToInbox: 'Inbox',
    chatWallpaperBtn: 'Chat wallpaper',
    chatLoadOlder: 'Load older messages',
    chatAttach: 'Attach',
    chatComposerLabel: 'Write a message',
    chatSend: 'Send',
    chatCancel: 'Cancel',
    chatRemoveAttachment: 'Remove file',
    chatAttachMenuFile: 'File',
    chatAttachMenuLocation: 'Location',
    locationDialogTitle: 'Send current location',
    locationLabelHint: 'Label (optional)',
    locationSendBtn: 'Send location',
    updateAvailableTitle: 'A new NexaChat version is available',
    updateAvailableBody: 'Version {latest} is now available on the official website. You are using {current}.',
    updateAvailableAction: 'Update on the official website',
    updateAvailableLater: 'Later',
    locale: 'en-US',
  },
};

const MAX_IMAGE_BYTES = 4 * 1024 * 1024;
const MAX_VIDEO_BYTES = 25 * 1024 * 1024;
const ACCEPTED_MEDIA_TYPES = new Set(['image/jpeg', 'image/png', 'image/webp', 'video/mp4']);

let client = null;
let notesPanel = null;
let shortVideos = null;
let socialAuth = null;
let socialAccount = null;
let socialChat = null;
let els = {};
let lang = 'vi';
let account = null;
let activeWorkspaceView = 'feed';
let chatUnreadCount = 0;
let pendingHashChat = null;
let posts = [];
let nextCursor = null;
let feedLoading = false;
let feedRequestSeq = 0;
let searchQuery = '';
let searchDebounceTimer = null;
let authorFilter = null;
let focusedPostId = null;
let pendingHashPostId = null;
let commentsState = new Map();
let commentCountSequence = 0;
let commentDrafts = new Map();
let cardStatuses = new Map();
let commentFormStatuses = new Map();
let editingPosts = new Map();
let editingComments = new Map();
let openReactionPickers = new Set();
let postReactionSeq = new Map();
let openMoreMenus = new Set();
let feedMediaFilter = 'all';
let lightboxReturnFocus = null;
let activityAvailable = null;
let activityUnreadCount = 0;
let activityItems = [];
let activityRequestSeq = 0;
let activityTimer = null;
let imageCache = new Map();
const pendingImages = new Map();
let imageObserver = null;
let videoCache = new Map();
let avatarCache = new Map();
let selectedFile = null;
let selectedPreviewUrl = null;
let pendingUpload = null;
let reportTarget = null;
let reportReturnFocus = null;
let authorDialogReturnFocus = null;
let authorDialogProfile = null;
let authorDialogSeq = 0;
let reactionPeople = null;
let uiEpoch = 0;
// Image-click timers that are still waiting out their 150ms lightbox delay.
// They are tracked globally so a sign-in/out (clearSocialState) can cancel them.
const pendingImageClickTimers = new Set();
// Runtime feature state. 'loading' is the boot value: every interactive
// panel stays hidden until the public config proves the surface enabled —
// an unreachable or malformed config fails closed to 'unavailable'.
let surfaceState = 'loading';
let featureConfig = null;
let updateNotice = null;
let configRequest = 0;
let initialRestoreAttempted = false;
let lastBootstrapVisualSignature = null;
let postDraft = null;
let env = {};

function $(id) {
  return env.document.getElementById(id);
}

function t(key, values = {}) {
  let value = (TEXT[lang] && TEXT[lang][key]) || TEXT.vi[key] || key;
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

function setCommentFormStatus(postId, key, info = false) {
  if (!postId) {
    return;
  }
  if (key) {
    commentFormStatuses.set(postId, { key, info: Boolean(info) });
  } else {
    commentFormStatuses.delete(postId);
  }
  const card = findCardForPost(postId);
  const statusEl = card && card.querySelector('.comment-form-status');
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
  if (els.chatUnreadBadge) {
    els.chatUnreadBadge.textContent = label;
    els.chatUnreadBadge.hidden = !hasUnread;
  }
  if (env?.document) {
    env.document.title = hasUnread ? `(${label}) ${t('title')}` : t('title');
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

function openMediaLightbox(imageSrc, caption, triggerEl) {
  if (!els.mediaLightbox || !els.mediaLightboxImg || !imageSrc) return;
  lightboxReturnFocus = triggerEl || env.document?.activeElement || null;
  els.mediaLightboxImg.src = imageSrc;
  els.mediaLightboxImg.alt = caption || t('imageAlt');
  if (els.mediaLightboxCaption) {
    els.mediaLightboxCaption.textContent = caption || '';
    els.mediaLightboxCaption.hidden = !caption;
  }
  if (typeof els.mediaLightbox.showModal === 'function') {
    if (!els.mediaLightbox.open) els.mediaLightbox.showModal();
  } else {
    els.mediaLightbox.open = true;
    els.mediaLightbox.setAttribute('open', '');
  }
  els.mediaLightboxClose?.focus?.();
}

function closeMediaLightbox() {
  if (!els.mediaLightbox) return;
  if (els.mediaLightbox.open || els.mediaLightbox.hasAttribute('open')) {
    if (typeof els.mediaLightbox.close === 'function') {
      els.mediaLightbox.close();
    } else {
      els.mediaLightbox.open = false;
      els.mediaLightbox.removeAttribute('open');
    }
  }
  if (els.mediaLightboxImg) els.mediaLightboxImg.removeAttribute('src');
  if (lightboxReturnFocus && lightboxReturnFocus.isConnected) {
    lightboxReturnFocus.focus?.();
  }
  lightboxReturnFocus = null;
}

function triggerHeartBurst(container) {
  if (!container || typeof env.document?.createElement !== 'function') return;
  const existing = container.querySelector('.post-heart-burst');
  if (existing) existing.remove();
  const burst = el('span', 'post-heart-burst', '❤️');
  burst.setAttribute('aria-hidden', 'true');
  container.append(burst);
  setTimeout(() => {
    if (burst.isConnected) burst.remove();
  }, 650);
}

function formatRelativeActivityTime(iso) {
  const date = iso ? new Date(iso) : null;
  if (!date || Number.isNaN(date.valueOf())) return '';
  const diffSec = Math.max(0, Math.floor((Date.now() - date.valueOf()) / 1000));
  if (diffSec < 60) return t('justNow');
  const diffMin = Math.floor(diffSec / 60);
  if (diffMin < 60) return t('minutesAgo', { count: diffMin });
  const diffHour = Math.floor(diffMin / 60);
  if (diffHour < 24) return t('hoursAgo', { count: diffHour });
  return t('daysAgo', { count: Math.floor(diffHour / 24) });
}

function renderActivityChrome() {
  const visible = Boolean(account && surfaceState === 'enabled' && activityAvailable === true);
  if (els.activityDisclosure) {
    els.activityDisclosure.hidden = !visible;
    if (!visible) els.activityDisclosure.open = false;
  }
  if (els.activityUnreadBadge) {
    const count = Math.max(0, Number(activityUnreadCount || 0));
    els.activityUnreadBadge.textContent = count > 99 ? '99+' : String(count);
    els.activityUnreadBadge.hidden = count === 0;
  }
  if (els.activityMarkRead) {
    els.activityMarkRead.hidden = !activityItems.some((item) => item && !item.read);
  }
  if (!els.activityList) return;
  els.activityList.replaceChildren();
  if (!activityItems.length) return;
  for (const item of activityItems) {
    const row = el('button', `activity-item${item.read ? '' : ' is-unread'}`);
    row.type = 'button';
    row.append(createAvatarNode({ displayName: item.actorName, avatarUrl: item.actorAvatarUrl }, 'avatar-sm'));
    const body = el('div', 'activity-item-body');
    const name = item.actorName || 'NexaChat';
    const textKey = item.kind === 'FRIEND_REQUEST' ? 'activityFriendRequest'
      : item.kind === 'FRIEND_ACCEPTED' ? 'activityFriendAccepted'
      : item.kind === 'POST_COMMENT' ? 'activityCommented'
      : item.kind === 'NOTE_REPLY' ? 'activityRepliedNote'
        : item.kind === 'CONTACT_ADDED' ? 'activityAddedContact'
          : 'activityReacted';
    body.append(el('span', 'activity-item-text', t(textKey, { name })));
    if (item.snippet) {
      body.append(el('span', 'activity-item-snippet', item.snippet));
    }
    const meta = formatRelativeActivityTime(item.createdAt);
    if (meta) body.append(el('span', 'activity-item-time', meta));
    row.append(body);
    row.addEventListener('click', () => {
      if (els.activityDisclosure) els.activityDisclosure.open = false;
      if (!item.read && item.id && typeof client.markActivityRead === 'function') {
        item.read = true;
        activityUnreadCount = Math.max(0, activityUnreadCount - 1);
        renderActivityChrome();
        void client.markActivityRead([item.id]).catch(() => {});
      }
      if (item.targetId && (item.kind === 'POST_REACTION' || item.kind === 'POST_COMMENT')) {
        void openShortVideoPost(item.targetId);
      } else if (item.kind === 'FRIEND_REQUEST' || item.kind === 'FRIEND_ACCEPTED') {
        socialChat?.openFriends(item.kind === 'FRIEND_REQUEST' ? 'incoming' : 'friends', item.actorId);
      } else if (item.actorId) {
        void openAuthorProfile(item.actorId, name, els.activityTrigger);
      }
    });
    els.activityList.append(row);
  }
}

function checkNotifications() {
  // Refresh relative times locally, including after a background tab resumes.
  if (!env.document.hidden && activeWorkspaceView === 'chat') socialChat?.refreshTimes?.();
  if (!env.document.hidden && !els.activityDisclosure?.open && activityAvailable !== false) {
    void refreshActivitySummary();
  }
}

async function refreshActivitySummary() {
  if (!account || surfaceState !== 'enabled' || typeof client?.getActivityUnreadCount !== 'function') {
    return;
  }
  const epoch = uiEpoch;
  const seq = ++activityRequestSeq;
  try {
    const res = await client.getActivityUnreadCount();
    if (epoch !== uiEpoch || seq !== activityRequestSeq || !account) return;
    activityAvailable = true;
    activityUnreadCount = Number(res?.count || 0);
    renderActivityChrome();
  } catch (error) {
    if (epoch !== uiEpoch || seq !== activityRequestSeq) return;
    if (error?.status === 404 || error?.status === 403 || error?.status === 501) {
      activityAvailable = false;
      renderActivityChrome();
    }
  }
}

async function loadActivityList() {
  if (!account || typeof client?.listActivity !== 'function') return;
  const epoch = uiEpoch;
  const seq = ++activityRequestSeq;
  setStatus(els.activityStatus, 'loading', true);
  try {
    const page = await client.listActivity({ limit: 20 });
    if (epoch !== uiEpoch || seq !== activityRequestSeq || !account) return;
    activityAvailable = true;
    activityItems = Array.isArray(page?.items) ? page.items : [];
    if (page?.unreadCount !== undefined) {
      activityUnreadCount = Number(page.unreadCount || 0);
    }
    setStatus(els.activityStatus, activityItems.length ? '' : 'activityEmpty', !activityItems.length);
    renderActivityChrome();
  } catch (error) {
    if (epoch !== uiEpoch || seq !== activityRequestSeq) return;
    if (error instanceof SocialSessionError) {
      expireSession();
      return;
    }
    if (error?.status === 404 || error?.status === 403 || error?.status === 501) {
      activityAvailable = false;
      renderActivityChrome();
      return;
    }
    setStatus(els.activityStatus, 'activityError');
  }
}

function applyWorkspaceViewChrome() {
  const member = surfaceState === 'enabled' && Boolean(account);
  const isChat = member && activeWorkspaceView === 'chat';
  if (els.headerNavTabs) els.headerNavTabs.hidden = !member;
  if (els.navTabFeed) {
    els.navTabFeed.classList.toggle('is-active', !isChat);
    els.navTabFeed.setAttribute('aria-pressed', String(!isChat));
  }
  if (els.navTabChat) {
    els.navTabChat.classList.toggle('is-active', isChat);
    els.navTabChat.setAttribute('aria-pressed', String(isChat));
  }
  if (els.navTabShorts) {
    els.navTabShorts.hidden = !(member && featureConfig?.shortVideosVisible !== false);
  }
  if (els.workspace) {
    els.workspace.dataset.activeView = isChat ? 'chat' : 'feed';
  }
  if (els.feedControls) els.feedControls.hidden = !member || isChat;
  if (els.composer) els.composer.hidden = !member || isChat;
  if (els.contextPanel) els.contextPanel.hidden = !member || isChat;
  if (els.workspaceStream) els.workspaceStream.hidden = !member || isChat;
  if (els.feedPanel) els.feedPanel.hidden = !member || isChat;
}

function scrollToLinkedPost() {
  if (!pendingHashPostId || !els.feedList) {
    return;
  }
  const card = findCardForPost(pendingHashPostId);
  if (!card) {
    return;
  }
  for (const prev of els.feedList.querySelectorAll('.post-card.is-linked-post')) {
    prev.classList.remove('is-linked-post');
  }
  card.classList.add('is-linked-post');
  pendingHashPostId = null;
  if (typeof card.scrollIntoView === 'function') {
    card.scrollIntoView({ behavior: 'smooth', block: 'center' });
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
  notesPanel.setEnabled(member);
  shortVideos.setEnabled(member && featureConfig?.shortVideosVisible !== false);
  socialChat?.setEnabled(member);
  els.welcome.hidden = member;
  els.welcomeLoading.hidden = !loading;
  els.workspace.hidden = !member;
  els.unavailablePanel.hidden = enabled || loading;
  els.signedOut.hidden = !enabled || member;
  els.session.hidden = !member;
  els.composer.hidden = !member;
  els.feedPanel.hidden = !member;
  applyWorkspaceViewChrome();
  if (!enabled) {
    if (!loading) clearLoginPassword();
    if (surfaceState === 'disabled') {
      editingPosts.clear();
      editingComments.clear();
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

function readStoredTheme() {
  try {
    const stored = env.localStorage && env.localStorage.getItem(THEME_KEY);
    return stored === 'dark' || stored === 'light' ? stored : null;
  } catch {
    return null;
  }
}

function isDarkActive() {
  return env.document.documentElement.getAttribute('data-theme') === 'dark';
}

function updateWelcomePreviewImage() {
  if (!els.welcomeSocialPreview) {
    return;
  }
  const localePart = lang === 'en' ? 'en' : 'vi';
  const themePart = isDarkActive() ? 'dark' : 'light';
  const nextSrc = `/assets/social-preview-${localePart}-${themePart}.webp`;
  if (els.welcomeSocialPreview.getAttribute('src') !== nextSrc) {
    els.welcomeSocialPreview.setAttribute('src', nextSrc);
  }
  const nextAlt = localePart === 'en'
    ? 'NexaChat Social feed preview'
    : 'Xem trước bảng tin NexaChat Social';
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
  env.document.documentElement.setAttribute('data-theme', readStoredTheme() || 'light');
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
  updateThemeToggleUi();
}

async function bootstrapConfig({ attemptRestore = false } = {}) {
  // A Google OAuth popup callback window must not race its own session restore:
  // the opener owns the sign-in, so this window aborts config/restore work.
  if (typeof socialAuth?.isGooglePopupCallback === 'function' && socialAuth.isGooglePopupCallback()) {
    return;
  }
  const request = ++configRequest;
  const config = await fetchSocialConfig(env.fetch).catch(() => null);
  // An earlier refresh can finish after the current tab's config read.
  if (request !== configRequest) {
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
  socialAuth?.syncGoogleVisibility();
  socialAccount?.syncGoogleVisibility();
  if (config && config.webEnabled && attemptRestore && !initialRestoreAttempted && !account) {
    initialRestoreAttempted = true;
    const restored = await client.restoreSession().catch(() => null);
    if (request !== configRequest) {
      return;
    }
    surfaceState = 'enabled';
    if (restored && restored.user && !account) {
      await completeSignIn(restored, { justRegistered: false });
      return;
    }
    applySurfaceState();
    applyLanguage();
    return;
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
  } else if (account && config?.shortVideosVisible === true && wasPaused) {
    void loadFeed(true);
  }
  applyLanguage();
}

function applyLanguage() {
  env.document.documentElement.lang = lang;
  notesPanel.setLanguage(lang);
  shortVideos.setLanguage(lang);
  socialAuth?.applyLanguage(lang);
  socialAccount?.applyLanguage(lang);
  updateChatUnreadChrome(chatUnreadCount);
  applyVideoGate();
  for (const node of env.document.querySelectorAll('[data-i18n]')) {
    node.textContent = t(node.dataset.i18n);
  }
  socialChat?.setLanguage(lang);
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
  els.homeLink.href = lang === 'en' ? '/#lang-en' : '/';
  els.viButton.setAttribute('aria-pressed', String(lang === 'vi'));
  els.enButton.setAttribute('aria-pressed', String(lang === 'en'));
  if (els.settingsTrigger) {
    els.settingsTrigger.setAttribute('aria-label', t('basicSettingsTitle'));
  }
  if (els.activityTrigger) {
    els.activityTrigger.setAttribute('aria-label', t('activityTitle'));
  }
  if (els.logoutButton) {
    els.logoutButton.setAttribute('aria-label', t('signout'));
  }
  if (els.mediaLightbox) {
    els.mediaLightbox.setAttribute('aria-label', t('lightboxLabel'));
  }
  if (els.mediaLightboxClose) {
    els.mediaLightboxClose.setAttribute('aria-label', t('closeModal'));
  }
  updateThemeToggleUi();
  updatePostCounter();
  updateReportDetailsCounter();
  renderAuthorFilterChip();
  if (account) {
    els.sessionUser.textContent = t('signedInAs', { name: displayName(account) });
  }
  if (reactionPeople) {
    els.peopleTitle.textContent = t('reactionPeople', { emoji: reactionPeople.emoji });
    els.peopleMore.textContent = t(els.peopleStatus.dataset.statusKey === 'reactionPeopleError' ? 'retry' : 'loadMore');
  }
  if (els.feedMediaFilters) {
    els.feedMediaFilters.setAttribute('aria-label', t('filterGroupLabel'));
    setMediaFilter(feedMediaFilter);
  }
  renderActivityChrome();
  renderAnnouncement();
  renderUpdateNotice();
  reconcileFeed();
}

function languageFromHash(hash) {
  if (hash === '#lang-en') return 'en';
  if (hash === '#lang-vi') return 'vi';
  return null;
}

function preferredLanguage(hash) {
  const explicit = languageFromHash(hash);
  if (explicit) return explicit;
  try {
    const stored = env.localStorage?.getItem(LANGUAGE_KEY) || env.localStorage?.getItem(SITE_LANGUAGE_KEY);
    if (stored === 'en') return 'en';
  } catch {
    // Storage can be unavailable in privacy mode.
  }
  return 'vi';
}

function setLanguage(next) {
  lang = next === 'en' ? 'en' : 'vi';
  try {
    env.localStorage?.setItem(LANGUAGE_KEY, lang);
    env.localStorage?.setItem(SITE_LANGUAGE_KEY, lang);
  } catch {
    // Still update the current view when the preference cannot be saved.
  }
  const location = env.window?.location;
  if (location && (!location.hash || languageFromHash(location.hash))) {
    const hash = lang === 'en' ? '#lang-en' : '';
    env.history?.replaceState?.(null, '', `${location.pathname}${location.search || ''}${hash}`);
  }
  applyLanguage();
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

function displayName(userOrAuthor) {
  return (userOrAuthor && userOrAuthor.displayName) || 'NexaChat';
}

function initials(name) {
  const words = String(name || '').trim().split(/\s+/).filter(Boolean);
  if (!words.length) {
    return '?';
  }
  return (words[0][0] + (words.length > 1 ? words[words.length - 1][0] : '')).toUpperCase();
}

/**
 * Exact JS port of Android AvatarPalette.avatarPaletteIndex(name) (0..7).
 */
export function avatarPaletteIndex(name) {
  const trimmed = String(name || '').trim();
  if (!trimmed) {
    return 0;
  }
  const normalized = trimmed.toLowerCase();
  let hash = 0;
  for (let i = 0; i < normalized.length; i += 1) {
    hash = (Math.imul(hash, 31) + normalized.charCodeAt(i)) | 0;
  }
  return (hash & 0x7fffffff) % 8;
}

function syncAvatarNode(trigger, author, sizeClass = '') {
  if (!trigger) {
    return;
  }
  const existing = trigger.querySelector('.avatar-initial');
  const nextUrl = safeAvatarFilePath(author && author.avatarUrl) || '';
  const nextName = displayName(author);
  if (existing && (existing.dataset.avatarUrl || '') === nextUrl && (existing.dataset.avatarName || '') === nextName) {
    if (!nextUrl || existing.querySelector('img.avatar-img')) {
      return;
    }
    const cached = avatarCache.get(nextUrl);
    if (cached && cached.promise && !cached.objectUrl) {
      return;
    }
    void loadAvatarIntoNode(nextUrl, existing);
    return;
  }
  const replacement = createAvatarNode(author, sizeClass);
  if (existing && existing.parentElement) {
    existing.parentElement.insertBefore(replacement, existing);
    existing.remove();
  } else {
    trigger.insertBefore(replacement, trigger.firstElementChild);
  }
}

function createAvatarNode(userOrAuthor, sizeClass = '') {
  const name = displayName(userOrAuthor);
  const tone = avatarPaletteIndex(name);
  const node = el('span', `avatar-initial avatar-tone-${tone} ${sizeClass}`.trim(), initials(name));
  node.setAttribute('aria-hidden', 'true');
  node.dataset.avatarName = name;
  const safePath = safeAvatarFilePath(userOrAuthor && userOrAuthor.avatarUrl);
  if (safePath) {
    node.dataset.avatarUrl = safePath;
    void loadAvatarIntoNode(safePath, node);
  }
  return node;
}

async function loadAvatarIntoNode(filePath, container) {
  const epoch = uiEpoch;
  if (!client || typeof client.requestFile !== 'function') {
    return;
  }
  const entry = avatarCache.get(filePath);
  try {
    let objectUrl = entry && entry.objectUrl;
    let awaited = false;
    if (!objectUrl) {
      awaited = true;
      if (entry && entry.promise) {
        objectUrl = await entry.promise;
      } else {
        const nextEntry = { promise: null, objectUrl: null };
        nextEntry.promise = client.requestFile(filePath)
          .then((blob) => {
            if (!blob || !ALLOWED_IMAGE_MIME_TYPES.has(blob.type)) {
              throw new Error('unsupported avatar type');
            }
            if (avatarCache.get(filePath) !== nextEntry) {
              throw new Error('stale avatar request');
            }
            nextEntry.objectUrl = env.URL.createObjectURL(blob);
            return nextEntry.objectUrl;
          })
          .catch((error) => {
            if (avatarCache.get(filePath) === nextEntry) {
              avatarCache.delete(filePath);
            }
            throw error;
          });
        avatarCache.set(filePath, nextEntry);
        objectUrl = await nextEntry.promise;
      }
    }
    if (epoch !== uiEpoch || (awaited && !container.isConnected) || container.dataset.avatarUrl !== filePath || !objectUrl) {
      return;
    }
    const existingImg = container.querySelector('img.avatar-img');
    if (existingImg) {
      if (existingImg.src === objectUrl) {
        return;
      }
      existingImg.remove();
    }
    const img = el('img', 'avatar-img');
    img.src = objectUrl;
    img.alt = '';
    img.addEventListener('error', () => {
      img.remove();
    });
    container.append(img);
  } catch (error) {
    if (error instanceof SocialSessionError && epoch === uiEpoch) {
      expireSession();
    }
    // Keep initials fallback silently on missing/unproxied/failed avatars.
  }
}

function revokeAllObjectUrls() {
  resetImageObserver();
  for (const cache of [imageCache, videoCache, avatarCache]) {
    for (const entry of cache.values()) {
      if (entry.objectUrl) {
        env.URL.revokeObjectURL(entry.objectUrl);
      }
    }
  }
  imageCache = new Map();
  videoCache = new Map();
  avatarCache = new Map();
}

// The server sends `images` for 2+ photo posts and keeps `image` as the
// primary still for older payloads/clients. Only a 2+ list is rendered as a
// gallery; a lone still always takes the existing single-image path.
function postImageList(post) {
  if (!post) return [];
  const carousel = Array.isArray(post.images) ? post.images : [];
  const validCarousel = carousel
    .filter((image) => image && typeof image.url === 'string' && imageUuid(image.url))
    .slice(0, MAX_FEED_IMAGES);
  if (validCarousel.length > 1) return validCarousel;
  if (post.image && typeof post.image.url === 'string' && imageUuid(post.image.url)) {
    return [post.image];
  }
  return validCarousel;
}

function postImageSignature(images) {
  return images.map((image) => image.url).join(' ');
}

function pruneMedia() {
  const wantedImages = new Set();
  for (const post of posts) {
    for (const image of postImageList(post)) {
      const id = imageUuid(image.url);
      if (id) wantedImages.add(id);
    }
  }
  for (const [id, entry] of imageCache) {
    if (!wantedImages.has(id)) {
      if (entry.objectUrl) {
        env.URL.revokeObjectURL(entry.objectUrl);
      }
      imageCache.delete(id);
    }
  }
  const wantedVideos = new Set(posts.map((post) => videoUuid(post.video && post.video.url)).filter(Boolean));
  for (const [id, entry] of videoCache) {
    if (!wantedVideos.has(id)) {
      if (entry.objectUrl) {
        env.URL.revokeObjectURL(entry.objectUrl);
      }
      videoCache.delete(id);
    }
  }
  const wantedAvatars = new Set();
  const accountAvatar = safeAvatarFilePath(account && account.avatarUrl);
  if (accountAvatar) {
    wantedAvatars.add(accountAvatar);
  }
  for (const post of posts) {
    const pAvatar = safeAvatarFilePath(post.author && post.author.avatarUrl);
    if (pAvatar) {
      wantedAvatars.add(pAvatar);
    }
    const cState = commentsState.get(post.id);
    if (cState && Array.isArray(cState.items)) {
      for (const comment of cState.items) {
        const cAvatar = safeAvatarFilePath(comment.author && comment.author.avatarUrl);
        if (cAvatar) {
          wantedAvatars.add(cAvatar);
        }
      }
    }
  }
  for (const path of reactionPeople?.avatars || []) wantedAvatars.add(path);
  const dialogAvatar = safeAvatarFilePath(authorDialogProfile && authorDialogProfile.avatarUrl);
  if (dialogAvatar) {
    wantedAvatars.add(dialogAvatar);
  }
  for (const chatAvatar of socialChat?.getActiveAvatarPaths?.() || []) {
    const safe = safeAvatarFilePath(chatAvatar);
    if (safe) {
      wantedAvatars.add(safe);
    }
  }
  for (const [path, entry] of avatarCache) {
    if (!wantedAvatars.has(path)) {
      if (entry.objectUrl) {
        env.URL.revokeObjectURL(entry.objectUrl);
      }
      avatarCache.delete(path);
    }
  }
}

function resetImageObserver() {
  imageObserver?.disconnect();
  imageObserver = null;
  pendingImages.clear();
}

function cancelPendingImage(container) {
  if (pendingImages.delete(container)) {
    imageObserver.unobserve(container);
  }
  for (const target of [...pendingImages.keys()]) {
    if (container !== target && container.contains?.(target)) {
      pendingImages.delete(target);
      imageObserver?.unobserve(target);
    }
  }
}

function queueImage(container, load) {
  if (typeof load !== 'function') {
    return;
  }
  const Observer = env.window?.IntersectionObserver;
  if (typeof Observer !== 'function') {
    load();
    return;
  }
  // Native image lazy loading starts after the authenticated blob request.
  if (!imageObserver) {
    imageObserver = new Observer((entries, observer) => {
      if (observer !== imageObserver) return;
      for (const entry of entries) {
        if (!entry.isIntersecting) continue;
        const pending = pendingImages.get(entry.target);
        cancelPendingImage(entry.target);
        if (pending && entry.target.isConnected) {
          pending();
        }
      }
    }, { rootMargin: '320px 0px' });
  }
  pendingImages.set(container, load);
  imageObserver.observe(container);
}

async function loadImageObjectUrl(image) {
  const id = imageUuid(image && image.url);
  if (!id) {
    throw new Error('invalid image url');
  }
  const cached = imageCache.get(id);
  if (cached && cached.objectUrl) {
    return cached.objectUrl;
  }
  const promise = cached && cached.promise;
  if (promise) {
    return promise;
  }
  const entry = { promise: null, objectUrl: null };
  entry.promise = client.request(canonicalImageRequestPath(image.url), { asBlob: true })
    .then((blob) => {
      if (!ALLOWED_IMAGE_MIME_TYPES.has(blob.type)) {
        throw new Error('unsupported image type');
      }
      if (imageCache.get(id) !== entry) {
        throw new Error('stale image request');
      }
      entry.objectUrl = env.URL.createObjectURL(blob);
      return entry.objectUrl;
    })
    .catch((error) => {
      if (imageCache.get(id) === entry) {
        imageCache.delete(id);
      }
      throw error;
    });
  imageCache.set(id, entry);
  return entry.promise;
}

function bindPostImageTrigger(trigger, post, objectUrl, burstContainer) {
  let clickTimer = null;
  trigger.addEventListener('click', () => {
    if (clickTimer) return;
    const clickEpoch = uiEpoch;
    const timerId = setTimeout(() => {
      clickTimer = null;
      pendingImageClickTimers.delete(timerId);
      if (clickEpoch !== uiEpoch || !account || !trigger.isConnected) return;
      openMediaLightbox(objectUrl, post.body || '', trigger);
    }, 150);
    clickTimer = timerId;
    pendingImageClickTimers.add(timerId);
  });
  trigger.addEventListener('dblclick', (event) => {
    event.preventDefault();
    if (clickTimer) {
      clearTimeout(clickTimer);
      pendingImageClickTimers.delete(clickTimer);
      clickTimer = null;
    }
    const card = burstContainer && burstContainer.closest ? burstContainer.closest('.post-card') : null;
    const curPost = (card && card._post) || post;
    triggerHeartBurst(burstContainer);
    const heart = heartSummary(curPost);
    if (!heart || !heart.mine) {
      void toggleReaction(curPost, HEART, null);
    }
  });
}

async function loadImage(post, container, media = post.image) {
  const epoch = uiEpoch;
  const mediaUrl = media && media.url;
  const id = imageUuid(mediaUrl);
  if (!id) {
    container.dataset.imageError = '1';
    container.textContent = t('imageUnavailable');
    return;
  }
  container.dataset.imageError = '';
  try {
    const objectUrl = await loadImageObjectUrl(media);
    if (epoch !== uiEpoch || !container.isConnected || container.dataset.mediaUrl !== mediaUrl
        || !posts.some((item) => item.id === post.id) || imageCache.get(id)?.objectUrl !== objectUrl) {
      return;
    }
    container.dataset.imageError = '';
    container.textContent = '';
    const trigger = el('button', 'post-image-trigger');
    trigger.type = 'button';
    trigger.setAttribute('aria-label', t('expandImage'));
    const image = el('img', 'post-image');
    image.src = objectUrl;
    image.alt = t('imageAlt');
    image.loading = 'lazy';
    if (media && media.width) {
      image.width = media.width;
    }
    if (media && media.height) {
      image.height = media.height;
    }
    const expandBadge = el('span', 'post-image-expand');
    expandBadge.setAttribute('aria-hidden', 'true');
    const expandIcon = createSvgIcon('M7 14H5v5h5v-2H7v-3zm-2-4h2V7h3V5H5v5zm12 7h-3v2h5v-5h-2v3zM14 5v2h3v3h2V5h-5z', 'post-expand-icon');
    if (expandIcon) expandBadge.append(expandIcon);
    bindPostImageTrigger(trigger, post, objectUrl, container);
    trigger.append(image);
    container.append(trigger);
    if (expandIcon) container.append(expandBadge);
  } catch (error) {
    if (error instanceof SocialSessionError) {
      if (epoch === uiEpoch) {
        expireSession();
      }
      return;
    }
    if (epoch === uiEpoch && container.isConnected && container.dataset.mediaUrl === mediaUrl) {
      container.dataset.imageError = '1';
      container.style.aspectRatio = '';
      container.textContent = t('imageUnavailable');
    }
  }
}

function fillImageSetTile(post, imageWrap, tile, image, index, count, objectUrl) {
  const label = t('photoAlt', { index: index + 1, count });
  tile.disabled = false;
  tile.classList.remove('is-loading');
  tile.classList.add('is-loaded');
  tile.removeAttribute('aria-busy');
  tile.dataset.imageError = '';
  const img = el('img', 'post-image');
  img.src = objectUrl;
  img.alt = label;
  img.loading = 'lazy';
  if (Number.isInteger(image.width) && image.width > 0) {
    img.width = image.width;
  }
  if (Number.isInteger(image.height) && image.height > 0) {
    img.height = image.height;
  }
  bindPostImageTrigger(tile, post, objectUrl, imageWrap);
  tile.replaceChildren(img);
  tile.setAttribute('aria-label', t('viewPhoto', { index: index + 1, count }));
  tile.setAttribute('aria-haspopup', 'dialog');
}

function failImageSetTile(tile, index, count) {
  const label = t('photoAlt', { index: index + 1, count });
  tile.disabled = true;
  tile.classList.remove('is-loading');
  tile.classList.add('is-error');
  tile.removeAttribute('aria-busy');
  tile.dataset.imageError = '1';
  tile.textContent = t('imageUnavailable');
  tile.setAttribute('aria-label', `${label}, ${t('imageUnavailable')}`);
}

async function loadImageSetTile(post, imageWrap, tile, image, index, count, signature) {
  const epoch = uiEpoch;
  const id = imageUuid(image && image.url);
  const mediaUrl = image && image.url;
  if (!id) {
    failImageSetTile(tile, index, count);
    return;
  }
  try {
    const objectUrl = await loadImageObjectUrl(image);
    if (epoch !== uiEpoch || !tile.isConnected || !imageWrap.isConnected
        || imageWrap.dataset.mediaUrl !== signature || tile.dataset.mediaUrl !== mediaUrl
        || !posts.some((item) => item.id === post.id) || imageCache.get(id)?.objectUrl !== objectUrl) {
      return;
    }
    fillImageSetTile(post, imageWrap, tile, image, index, count, objectUrl);
  } catch (error) {
    if (error instanceof SocialSessionError) {
      if (epoch === uiEpoch) {
        expireSession();
      }
      return;
    }
    if (epoch === uiEpoch && tile.isConnected && imageWrap.isConnected
        && imageWrap.dataset.mediaUrl === signature && tile.dataset.mediaUrl === mediaUrl) {
      failImageSetTile(tile, index, count);
    }
  }
}

function queueImageSet(post, imageWrap, images) {
  const signature = postImageSignature(images);
  const grid = el('div', 'post-image-grid');
  grid.dataset.photoCount = String(images.length);
  grid.dataset.columns = images.length > 2 ? '3' : '2';
  grid.setAttribute('role', 'group');
  grid.setAttribute('aria-label', t('photoSetLabel', { count: images.length }));
  const tiles = images.map((image, index) => {
    const tile = el('button', 'post-image-trigger post-image-tile is-loading');
    tile.type = 'button';
    tile.dataset.imageIndex = String(index);
    tile.dataset.mediaUrl = image.url;
    tile.disabled = true;
    tile.setAttribute('aria-busy', 'true');
    tile.setAttribute('aria-label', t('viewPhoto', { index: index + 1, count: images.length }));
    grid.append(tile);
    return tile;
  });
  imageWrap.replaceChildren(grid);
  tiles.forEach((tile, index) => {
    const image = images[index];
    queueImage(tile, () => void loadImageSetTile(post, imageWrap, tile, image, index, images.length, signature));
  });
}

function syncImageSetLabels(imageWrap, images) {
  const grid = imageWrap.querySelector('.post-image-grid');
  if (!grid) {
    if (imageWrap.dataset.imageError === '1') {
      imageWrap.style.aspectRatio = '';
      imageWrap.textContent = t('imageUnavailable');
    } else if (imageWrap.textContent) {
      imageWrap.textContent = t('loading');
    }
    return;
  }
  grid.setAttribute('aria-label', t('photoSetLabel', { count: images.length }));
  for (const tile of Array.from(grid.children)) {
    const index = Number(tile.dataset.imageIndex);
    if (!Number.isInteger(index) || index < 0 || index >= images.length) continue;
    const label = t('photoAlt', { index: index + 1, count: images.length });
    if (tile.dataset.imageError === '1') {
      tile.textContent = t('imageUnavailable');
      tile.setAttribute('aria-label', `${label}, ${t('imageUnavailable')}`);
      continue;
    }
    const img = tile.querySelector('img.post-image');
    if (img) img.alt = label;
    tile.setAttribute('aria-label', t('viewPhoto', { index: index + 1, count: images.length }));
  }
}

function renderVideoArea(post, container) {
  container.replaceChildren();
  container.dataset.videoLoading = '';
  const id = videoUuid(post.video && post.video.url);
  const cached = id ? videoCache.get(id) : null;
  if (cached && cached.objectUrl) {
    appendVideoElement(container, cached.objectUrl, post);
    return;
  }
  const stage = el('div', 'video-poster-card');
  const badge = el('span', 'video-poster-badge', t('videoBadge'));
  const playGlyph = el('span', 'video-poster-play');
  playGlyph.setAttribute('aria-hidden', 'true');
  const playSvg = createSvgIcon('M8 5.14v13.72a1 1 0 0 0 1.52.85l10.6-6.86a1 1 0 0 0 0-1.7L9.52 4.29A1 1 0 0 0 8 5.14Z', 'video-poster-play-icon');
  if (playSvg) playGlyph.append(playSvg);
  const loadButton = actionButton(t('loadVideo'), 'video-load-button');
  loadButton.type = 'button';
  loadButton.addEventListener('click', (event) => {
    event.stopPropagation?.();
    void loadVideo(post, container);
  });
  stage.addEventListener('click', (event) => {
    if (event.target === loadButton) return;
    loadButton.click();
  });
  stage.append(badge, playGlyph, loadButton);
  container.append(stage);
}

function appendVideoElement(container, objectUrl, post) {
  container.dataset.videoLoading = '';
  const video = env.document.createElement('video');
  video.className = 'post-video';
  video.controls = true;
  video.playsInline = true;
  video.preload = 'auto';
  video.src = objectUrl;
  video.setAttribute('aria-label', t('videoAlt'));
  video.addEventListener('error', () => {
    if (!container.isConnected || video.src !== objectUrl) {
      return;
    }
    showVideoFailure(container, post, () => {
      if (!container.isConnected) {
        return;
      }
      const card = container.closest('.post-card');
      const curPost = (card && card._post) || post;
      const vidId = videoUuid(curPost.video && curPost.video.url);
      if (vidId) {
        const cached = videoCache.get(vidId);
        if (cached) {
          if (cached.objectUrl) {
            env.URL.revokeObjectURL(cached.objectUrl);
          }
          videoCache.delete(vidId);
        }
      }
      void loadVideo(curPost, container);
    }, true);
  });
  container.replaceChildren(video);
}

function showVideoFailure(container, post, retry, playbackFailed) {
  const hadFocus = container.contains(env.document.activeElement);
  container.dataset.videoLoading = '';
  container.replaceChildren();
  const errorKey = playbackFailed ? 'videoPlaybackFailed' : 'videoUnavailable';
  const message = el('p', 'video-error', t(errorKey));
  message.dataset.videoErrorKey = errorKey;
  const retryButton = el('button', 'button button-secondary video-retry-button', t('retryVideo'));
  retryButton.type = 'button';
  retryButton.addEventListener('click', () => retry());
  container.append(message, retryButton);
  if (hadFocus) {
    retryButton.focus();
  }
}

async function loadVideo(post, container) {
  const epoch = uiEpoch;
  const id = videoUuid(post.video && post.video.url);
  if (!id) {
    showVideoFailure(container, post, () => void loadVideo(post, container), false);
    return;
  }
  container.dataset.videoLoading = '1';
  container.textContent = t('videoLoading');
  const cached = videoCache.get(id);
  try {
    let objectUrl = cached && cached.objectUrl;
    if (!objectUrl) {
      const promise = cached && cached.promise;
      if (promise) {
        objectUrl = await promise;
      } else {
        const entry = { promise: null, objectUrl: null };
        entry.promise = client.request(canonicalVideoRequestPath(post.video.url), { asBlob: true })
          .then((blob) => {
            const mimeType = String(blob.type || '').split(';')[0].trim().toLowerCase();
            if (!ALLOWED_VIDEO_MIME_TYPES.has(mimeType)) {
              throw new Error('unsupported video type');
            }
            if (videoCache.get(id) !== entry) {
              throw new Error('stale video request');
            }
            entry.objectUrl = env.URL.createObjectURL(blob);
            return entry.objectUrl;
          })
          .catch((error) => {
            if (videoCache.get(id) === entry) {
              videoCache.delete(id);
            }
            throw error;
          });
        videoCache.set(id, entry);
        objectUrl = await entry.promise;
      }
    }
    if (!posts.some((item) => item.id === post.id) || videoCache.get(id)?.objectUrl !== objectUrl || !container.isConnected) {
      return;
    }
    const hadFocus = container.contains(env.document.activeElement);
    appendVideoElement(container, objectUrl, post);
    if (hadFocus) {
      const video = container.querySelector('video');
      if (video) {
        video.focus();
      }
    }
  } catch (error) {
    if (error instanceof SocialSessionError) {
      if (epoch === uiEpoch) {
        expireSession();
      }
      return;
    }
    if (epoch === uiEpoch && container.isConnected) {
      showVideoFailure(container, post, () => void loadVideo(post, container), false);
    }
  }
}

function updateUserIdentityChrome() {
  if (!account) {
    if (els.sessionAvatar) {
      els.sessionAvatar.replaceChildren();
    }
    if (els.composerAvatar) {
      els.composerAvatar.replaceChildren();
    }
    return;
  }
  const name = displayName(account);
  els.sessionUser.textContent = t('signedInAs', { name });
  if (els.sessionAvatar) {
    els.sessionAvatar.replaceChildren(createAvatarNode(account, 'avatar-sm'));
  }
  if (els.composerAvatar) {
    els.composerAvatar.replaceChildren(createAvatarNode(account));
  }
}

function setSignedIn(user, options = {}) {
  notesPanel.setEnabled(false);
  shortVideos.setEnabled(false);
  // A concurrent sign-in for another account must not leak the previous
  // session's feed/chat/account state into the new one.
  if (account) {
    clearSocialState();
  }
  uiEpoch += 1;
  account = user;
  applySurfaceState();
  socialAccount?.setSignedIn(user, options);
  socialChat?.setSignedIn(user);
  els.refreshButton.hidden = false;
  updateUserIdentityChrome();
  els.loginIdentifier.value = '';
  clearLoginPassword();
  setStatus(els.loginStatus, '');
  setStatus(els.feedStatus, '');
  applyLanguage();
  void refreshActivitySummary();
  activityTimer = env.window?.setInterval?.(checkNotifications, 30000);
  if (pendingHashChat?.open) {
    const convId = pendingHashChat.conversationId || null;
    pendingHashChat = null;
    socialChat?.setActiveView('chat', { initialConversationId: convId });
  }
}

function clearSocialState() {
  uiEpoch += 1;
  account = null;
  activeWorkspaceView = 'feed';
  pendingHashChat = null;
  socialAccount?.clear();
  socialChat?.clear();
  socialAuth?.resetFormStates();
  posts = [];
  nextCursor = null;
  feedLoading = false;
  feedRequestSeq += 1;
  searchQuery = '';
  if (searchDebounceTimer) {
    clearTimeout(searchDebounceTimer);
    searchDebounceTimer = null;
  }
  authorFilter = null;
  focusedPostId = null;
  pendingHashPostId = null;
  commentsState = new Map();
  commentDrafts = new Map();
  cardStatuses = new Map();
  commentFormStatuses = new Map();
  editingPosts = new Map();
  editingComments = new Map();
  openReactionPickers = new Set();
  postReactionSeq = new Map();
  openMoreMenus = new Set();
  feedMediaFilter = 'all';
  env.window?.clearInterval?.(activityTimer);
  activityTimer = null;
  activityAvailable = null;
  activityUnreadCount = 0;
  activityItems = [];
  activityRequestSeq += 1;
  closeMediaLightbox();
  for (const timerId of [...pendingImageClickTimers]) {
    clearTimeout(timerId);
  }
  pendingImageClickTimers.clear();
  renderActivityChrome();
  if (typeof cancelPendingConfirmDialog === 'function') {
    cancelPendingConfirmDialog();
  }
  postDraft = { id: env.crypto.randomUUID(), submittedBody: null, file: null };
  revokeAllObjectUrls();
  clearMediaSelection();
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
  els.composerDetails.open = false;
  els.postBody.value = '';
  els.postBody.disabled = false;
  els.postMedia.disabled = false;
  els.mediaRemove.disabled = false;
  els.postSubmit.disabled = false;
  els.postSubmit.textContent = t('postButton');
  els.refreshButton.disabled = false;
  els.loadMoreButton.disabled = false;
  setStatus(els.feedStatus, '');
  setStatus(els.composerStatus, '');
  closeReport();
  closeReactionPeople();
  closeAuthorDialog();
  if (els.loginIdentifier) {
    els.loginIdentifier.removeAttribute('aria-invalid');
  }
  if (els.loginPassword) {
    els.loginPassword.value = '';
    els.loginPassword.removeAttribute('aria-invalid');
  }
  updatePostCounter();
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

function updatePostCounter() {
  if (els.postCounter && els.postBody) {
    els.postCounter.textContent = `${els.postBody.value.length}/1000`;
  }
}

function updateReportDetailsCounter() {
  if (els.reportDetailsCounter && els.reportDetails) {
    els.reportDetailsCounter.textContent = `${els.reportDetails.value.length}/500`;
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
  if (searchQuery) {
    params.set('q', searchQuery);
  }
  return `/posts?${params.toString()}`;
}

function setMediaFilter(filter) {
  feedMediaFilter = filter;
  for (const pill of els.feedMediaFilters?.querySelectorAll('.feed-filter-pill') || []) {
    const selected = pill.dataset.filter === filter;
    pill.classList.toggle('is-active', selected);
    pill.setAttribute('aria-pressed', String(selected));
  }
}

function postMatchesMediaFilter(post) {
  if (!post) return false;
  if (focusedPostId && post.id === focusedPostId) return true;
  if (feedMediaFilter === 'photos') return postImageList(post).length > 0;
  if (feedMediaFilter === 'videos') return Boolean(post.video && post.video.url);
  if (feedMediaFilter === 'mine') return Boolean(post.mine);
  return true;
}

function emptyFeedStatusKey() {
  if (feedMediaFilter !== 'all' && posts.length) return 'noFilteredResults';
  return searchQuery || authorFilter ? 'noSearchResults' : 'empty';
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
  const countSequence = ++commentCountSequence;
  feedLoading = true;
  if (reset) {
    nextCursor = null;
    els.loadMoreButton.hidden = true;
  }
  els.refreshButton.disabled = true;
  els.loadMoreButton.disabled = true;
  setStatus(els.feedStatus, 'loading', true);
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
      acceptCommentCount(post, countSequence);
    }
    posts = reset ? items : posts.concat(items);
    nextCursor = page.nextCursor || null;
    pruneMedia();
    reconcileFeed();
    setStatus(els.feedStatus, visiblePostsStatusKey(), !visiblePostsCount());
    if (reset) {
      scrollToLinkedPost();
    }
  } catch (error) {
    if (epoch === uiEpoch && seq === feedRequestSeq) {
      if (focusedPostId && [403, 404].includes(error.status)) {
        clearFeedRows();
      }
      await handleError(error, 'feedError', els.feedStatus);
    }
  } finally {
    if (epoch === uiEpoch && seq === feedRequestSeq) {
      feedLoading = false;
      els.refreshButton.disabled = false;
      els.loadMoreButton.disabled = false;
      els.loadMoreButton.hidden = !nextCursor;
    }
  }
}

function heartSummary(post) {
  return (post.reactions || []).find((reaction) => reaction.emoji === HEART) || null;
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
    resetImageObserver();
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
  if (reactionPeople && !wantedIds.has(reactionPeople.postId)) closeReactionPeople();
  for (const [id, node] of existingById) {
    if (!wantedIds.has(id)) {
      cancelPendingImage(node.querySelector('.post-image-wrap'));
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
    socialChat?.setActiveView('feed');
  }
  if (searchDebounceTimer) {
    clearTimeout(searchDebounceTimer);
    searchDebounceTimer = null;
  }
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
  trigger.append(createAvatarNode(author));
  const meta = el('div', 'author-meta');
  meta.append(el('span', 'author-name', displayName(author)));
  const metaLine = el('div', 'post-meta-line');
  const time = el('time', 'post-time', formatTime(createdAt));
  time.dateTime = createdAt || '';
  metaLine.append(time);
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
        openReactionPickers.clear();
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
  const comments = createCommentsRegion(post);

  article.append(header, bodyWrap, imageWrap, videoWrap, actions, cardStatus, comments);
  syncPostCard(article, post);
  return article;
}

function syncPostCard(article, post) {
  article._post = post;
  // 1. Header metadata (avatar, author name & edited badge)
  const triggerEl = article.querySelector('.post-header .author-trigger');
  syncAvatarNode(triggerEl, post.author);
  const nameEl = article.querySelector('.post-header .author-name');
  if (nameEl) {
    nameEl.textContent = displayName(post.author);
  }
  const timeEl = article.querySelector('.post-header .post-time');
  if (timeEl) {
    timeEl.textContent = formatTime(post.createdAt);
    timeEl.dateTime = post.createdAt || '';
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
    if (!bodyP) {
      bodyP = el('p', 'post-body');
      bodyWrap.replaceChildren(bodyP);
    }
    if (bodyP.textContent !== post.body) {
      bodyP.textContent = post.body;
    }
  } else {
    bodyWrap.replaceChildren();
  }

  // 3. Images (single image preserved if URL unchanged; 2+ photos use a gallery)
  const imageWrap = article.querySelector('.post-image-wrap');
  const images = postImageList(post);
  const imageSet = images.length > 1;
  const singleImage = imageSet ? null : (images[0] || post.image || null);
  const nextImgKey = imageSet ? postImageSignature(images) : ((singleImage && singleImage.url) || '');
  if (nextImgKey) {
    imageWrap.hidden = false;
    imageWrap.classList.toggle('post-image-set', imageSet);
    if (imageWrap.dataset.mediaUrl !== nextImgKey) {
      cancelPendingImage(imageWrap);
      imageWrap.dataset.mediaUrl = nextImgKey;
      imageWrap.dataset.imageError = '';
      if (imageSet) {
        imageWrap.style.aspectRatio = '';
        queueImageSet(post, imageWrap, images);
      } else {
        const { width, height } = singleImage;
        imageWrap.style.aspectRatio = Number.isInteger(width) && width > 0
          && Number.isInteger(height) && height > 0 ? `${width} / ${height}` : '';
        imageWrap.textContent = t('loading');
        queueImage(imageWrap, () => void loadImage(post, imageWrap, singleImage));
      }
    } else if (imageSet) {
      syncImageSetLabels(imageWrap, images);
    } else {
      const imgEl = imageWrap.querySelector('img.post-image');
      if (imgEl) {
        imgEl.alt = t('imageAlt');
      } else if (imageWrap.dataset.imageError === '1') {
        imageWrap.style.aspectRatio = '';
        imageWrap.textContent = t('imageUnavailable');
      } else if (imageWrap.textContent) {
        imageWrap.textContent = t('loading');
      }
    }
  } else {
    cancelPendingImage(imageWrap);
    imageWrap.hidden = true;
    imageWrap.classList.remove('post-image-set');
    imageWrap.dataset.mediaUrl = '';
    imageWrap.dataset.imageError = '';
    imageWrap.style.aspectRatio = '';
    imageWrap.replaceChildren();
  }

  // 4. Video (preserved if URL unchanged — never interrupts playback)
  const videoWrap = article.querySelector('.post-video-wrap');
  const nextVidUrl = (post.video && post.video.url) || '';
  if (nextVidUrl) {
    videoWrap.hidden = false;
    if (videoWrap.dataset.mediaUrl !== nextVidUrl) {
      videoWrap.dataset.mediaUrl = nextVidUrl;
      renderVideoArea(post, videoWrap);
    } else {
      const loadBtn = videoWrap.querySelector('.video-load-button');
      if (loadBtn) {
        loadBtn.textContent = t('loadVideo');
      }
      const badge = videoWrap.querySelector('.video-poster-badge');
      if (badge) {
        badge.textContent = t('videoBadge');
      }
      const errMsg = videoWrap.querySelector('.video-error');
      if (errMsg && errMsg.dataset.videoErrorKey) {
        errMsg.textContent = t(errMsg.dataset.videoErrorKey);
      }
      const retryBtn = videoWrap.querySelector('.video-retry-button');
      if (retryBtn) {
        retryBtn.textContent = t('retryVideo');
      }
      const videoEl = videoWrap.querySelector('video.post-video');
      if (videoEl) {
        videoEl.setAttribute('aria-label', t('videoAlt'));
      } else if (videoWrap.dataset.videoLoading === '1') {
        videoWrap.textContent = t('videoLoading');
      }
    }
  } else {
    videoWrap.hidden = true;
    videoWrap.dataset.mediaUrl = '';
    videoWrap.dataset.videoLoading = '';
    videoWrap.replaceChildren();
  }

  // 5. Actions & Reactions
  const actions = article.querySelector('.post-actions');
  syncPostActions(actions, article, post);

  const cardStatus = article.querySelector('.post-card-status');
  if (cardStatus) {
    const saved = cardStatuses.get(post.id);
    setStatus(cardStatus, saved ? saved.key : '', Boolean(saved && saved.info));
  }

  // 6. Reaction picker tray
  const pickerTray = article.querySelector('.reaction-picker-tray');
  syncReactionPickerTray(pickerTray, article, post);

  // 7. Comments region (reconciled in place; never wipes draft/focus)
  const commentsRegion = article.querySelector('.comments-region');
  syncCommentsRegion(commentsRegion, post);
}

function bindPostLike(article, group, like, tray) {
  let timer;
  let press;
  let suppressClick = false;
  let target = null;

  function highlight(option) {
    if (target === option) return;
    target?.classList.remove('is-target');
    target = option;
    target?.classList.add('is-target');
  }

  function optionAt(event) {
    const hit = env.document.elementFromPoint?.(event.clientX, event.clientY);
    const option = hit?.closest?.('.reaction-emoji-option');
    return option && tray.contains(option) && !tray.hidden ? option : null;
  }

  function close() {
    highlight(null);
    clearTimeout(timer);
    press = null;
    openReactionPickers.delete(article._post.id);
    tray.hidden = true;
    like.setAttribute('aria-expanded', 'false');
  }
  function open() {
    clearTimeout(timer);
    if (!article.isConnected || like.disabled) return;
    const post = article._post;
    const previous = new Set([...openReactionPickers, ...openMoreMenus]);
    openReactionPickers.clear();
    openMoreMenus.clear();
    for (const id of previous) {
      const card = findCardForPost(id);
      if (card) syncPostCard(card, card._post);
    }
    openReactionPickers.add(post.id);
    syncReactionPickerTray(tray, article, post);
    like.setAttribute('aria-expanded', 'true');
    const bounds = like.getBoundingClientRect?.();
    const header = env.document.querySelector('.social-header')?.getBoundingClientRect?.();
    tray.classList.toggle('below', Boolean(bounds && bounds.top < (header?.bottom || 80) + tray.offsetHeight + 12));
  }

  like.addEventListener('pointerenter', (event) => {
    if (event.pointerType !== 'mouse') return;
    clearTimeout(timer);
    if (tray.hidden) timer = setTimeout(open, 180);
  });
  tray.addEventListener('pointerenter', () => clearTimeout(timer));
  group.addEventListener('pointerleave', (event) => {
    if (event.pointerType !== 'mouse' || press) return;
    clearTimeout(timer);
    if (!tray.hidden && !tray.contains(env.document.activeElement)) timer = setTimeout(close, 220);
  });
  like.addEventListener('pointerdown', (event) => {
    if (event.button !== 0 || event.isPrimary === false) return;
    clearTimeout(timer);
    suppressClick = false;
    like.setPointerCapture?.(event.pointerId);
    press = { id: event.pointerId, x: event.clientX, y: event.clientY, held: false, moved: false };
    timer = setTimeout(() => {
      if (!press) return;
      press.held = true;
      suppressClick = true;
      open();
    }, 450);
  });
  // Keep ordinary scrolling until the hold has opened the tray. Pointer capture
  // keeps the same stream on the button as the finger moves across options.
  like.addEventListener('touchmove', (event) => {
    if (press?.held && event.cancelable) event.preventDefault();
  }, { passive: false });
  like.addEventListener('pointermove', (event) => {
    if (!press || press.id !== event.pointerId) return;
    if (Math.hypot(event.clientX - press.x, event.clientY - press.y) > 10) {
      press.moved = true;
      suppressClick = true;
      if (!press.held && event.pointerType === 'mouse' && !tray.hidden) {
        clearTimeout(timer);
        press.held = true;
      }
      if (!press.held) {
        press = null;
        clearTimeout(timer);
        return;
      }
    }
    if (press.held) highlight(optionAt(event));
  });
  function endPress(event) {
    if (!press || press.id !== event.pointerId) return;
    const { held, moved } = press;
    press = null;
    clearTimeout(timer);
    highlight(null);
    if (event.type !== 'pointerup') {
      suppressClick = true;
      close();
      return;
    }
    if (!held) return;
    const option = optionAt(event);
    if (option) option.click();
    else if (moved) close();
  }
  like.addEventListener('pointerup', endPress);
  like.addEventListener('pointercancel', endPress);
  like.addEventListener('lostpointercapture', endPress);
  like.addEventListener('contextmenu', (event) => {
    if (press || event.pointerType === 'touch') event.preventDefault();
  });
  like.addEventListener('click', (event) => {
    // A touch release can synthesize a click even after a long press.
    if (suppressClick && event.detail !== 0) {
      suppressClick = false;
      return;
    }
    close();
    void toggleReaction(article._post, like.dataset.emoji, like);
  });
  like.addEventListener('keydown', (event) => {
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      open();
      tray.firstElementChild?.focus();
    } else if (event.key === 'Escape') {
      close();
    }
  });
  tray.addEventListener('keydown', (event) => {
    if (event.key === 'Escape') {
      event.preventDefault();
      close();
      like.focus();
    } else if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
      event.preventDefault();
      const options = Array.from(tray.children);
      const index = options.indexOf(env.document.activeElement);
      const delta = event.key === 'ArrowLeft' ? -1 : 1;
      options[(index + delta + options.length) % options.length].focus();
    }
  });
  group.addEventListener('focusout', (event) => {
    if (event.relatedTarget && !group.contains(event.relatedTarget)) close();
  });
}

function syncPostActions(actions, article, post) {
  const primary = (post.reactions || []).find((reaction) => reaction.mine);
  const commentsOpen = Boolean(commentState(post.id).open);
  const pickerOpen = openReactionPickers.has(post.id);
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

  let likeBtn = actions.querySelector('[data-action="like"]');
  let commentBtn = actions.querySelector('[data-action="comments"]');
  let reactionBar = actions.querySelector('.reaction-pills-group');
  let copyBtn = actions.querySelector('[data-action="copy"]');
  let editBtn = article.querySelector('[data-action="edit"]');
  let deleteBtn = article.querySelector('[data-action="delete"]');
  let reportBtn = article.querySelector('[data-action="report"]');

  if (!likeBtn) {
    actions.replaceChildren();
    reactionBar = el('span', 'reaction-pills-group');

    const actionRow = el('div', 'post-actions-row');
    const reactGroup = el('div', 'post-react-group');

    likeBtn = actionButton('');
    likeBtn.dataset.action = 'like';
    likeBtn.setAttribute('aria-keyshortcuts', 'ArrowDown ArrowUp');
    const thumb = createSvgIcon('M8 10v11H4a1 1 0 0 1-1-1v-9a1 1 0 0 1 1-1h4l5-8c2 0 3 1.5 2.5 4L15 9h4a2 2 0 0 1 2 2.5l-1.5 7.2A3 3 0 0 1 16.5 21H8');
    if (thumb) likeBtn.append(thumb);
    likeBtn.append(el('span', 'action-pill-label', t('like')));
    const tray = el('div', 'reaction-picker-tray');
    tray.setAttribute('role', 'group');
    tray.hidden = true;
    reactGroup.append(likeBtn, tray);
    bindPostLike(article, reactGroup, likeBtn, tray);

    commentBtn = actionButton('');
    commentBtn.dataset.action = 'comments';
    const commentIcon = createSvgIcon('M21 6h-2v9H6v2c0 .55.45 1 1 1h11l4 4V7c0-.55-.45-1-1-1zm-4 6V3c0-.55-.45-1-1-1H3c-.55 0-1 .45-1 1v14l4-4h10c.55 0 1-.45 1-1z');
    if (commentIcon) {
      commentBtn.append(commentIcon, el('span', 'action-pill-label', commentLabel(post)));
    } else {
      commentBtn.textContent = commentLabel(post);
    }
    commentBtn.addEventListener('click', () => void toggleComments(article._post));

    copyBtn = actionButton('');
    copyBtn.dataset.action = 'copy';
    const copyIcon = createSvgIcon('M18 16.08c-.76 0-1.44.3-1.96.77L8.91 12.7c.05-.23.09-.46.09-.7s-.04-.47-.09-.7l7.05-4.11c.54.5 1.25.81 2.04.81 1.66 0 3-1.34 3-3s-1.34-3-3-3-3 1.34-3 3c0 .24.04.47.09.7L8.04 9.81C7.5 9.31 6.79 9 6 9c-1.66 0-3 1.34-3 3s1.34 3 3 3c.79 0 1.5-.31 2.04-.81l7.12 4.16c-.05.21-.08.43-.08.65 0 1.61 1.31 2.92 2.92 2.92s2.92-1.31 2.92-2.92-1.31-2.92-2.92-2.92z');
    if (copyIcon) {
      copyBtn.append(copyIcon, el('span', 'action-pill-label', t('copy')));
    } else {
      copyBtn.textContent = t('copy');
    }
    copyBtn.addEventListener('click', () => void copyPost(article._post));

    actionRow.append(reactGroup, commentBtn, copyBtn);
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
        openReport('POST', article._post.id, undefined, undefined, triggerFocus);
      });
      overflowContainer.append(reportBtn);
    }
  }

  const activeEmoji = primary?.emoji || '';
  const emoji = activeEmoji || LIKE;
  const reactionMeta = activeEmoji ? REACTION_META[activeEmoji] : null;
  likeBtn.dataset.emoji = emoji;
  if (reactionMeta) {
    likeBtn.dataset.reactionTone = reactionMeta.tone;
  } else {
    likeBtn.dataset.reactionTone = '';
    likeBtn.removeAttribute?.('data-reaction-tone');
  }
  const thumb = likeBtn.querySelector('.action-pill-icon');
  if (thumb) thumb.style.display = emoji === LIKE ? '' : 'none';
  const labelText = reactionMeta
    ? (activeEmoji === LIKE ? t(reactionMeta.labelKey) : `${activeEmoji} ${t(reactionMeta.labelKey)}`)
    : t('like');
  likeBtn.querySelector('.action-pill-label').textContent = labelText;
  likeBtn.classList.toggle('active', Boolean(primary));
  likeBtn.setAttribute('aria-label', primary ? t('removeReaction', { emoji }) : t('like'));
  likeBtn.setAttribute('aria-description', t('reactionHint'));
  likeBtn.setAttribute('aria-pressed', String(Boolean(primary)));
  likeBtn.setAttribute('aria-expanded', String(pickerOpen));
  likeBtn.disabled = false;

  const commentText = commentLabel(post);
  const commentLblSpan = commentBtn.querySelector?.('.action-pill-label');
  if (commentLblSpan) commentLblSpan.textContent = commentText;
  else commentBtn.textContent = commentText;
  commentBtn.setAttribute('aria-expanded', String(commentsOpen));

  const copyLblSpan = copyBtn.querySelector?.('.action-pill-label');
  if (copyLblSpan) copyLblSpan.textContent = t('copy');
  else copyBtn.textContent = t('copy');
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

  const countedReactions = (post.reactions || []).filter((r) => r.count > 0);
  const existingPills = new Map();
  for (const pill of Array.from(reactionBar.children)) {
    if (pill.dataset && pill.dataset.emoji) {
      existingPills.set(pill.dataset.emoji, pill);
    }
  }
  const wantedEmojis = new Set(countedReactions.map((r) => r.emoji));
  for (const [emoji, pill] of existingPills) {
    if (!wantedEmojis.has(emoji)) {
      pill.remove();
      existingPills.delete(emoji);
    }
  }
  let cursorPill = reactionBar.firstElementChild;
  for (const reaction of countedReactions) {
    let pill = existingPills.get(reaction.emoji);
    if (!pill) {
      pill = el('button', 'reaction-pill');
      pill.type = 'button';
      pill.dataset.emoji = reaction.emoji;
      const emojiVal = reaction.emoji;
      pill.addEventListener('click', () => openReactionPeople(article._post.id, emojiVal, pill));
    }
    const reactionText = `${reaction.emoji} ${reaction.count}`;
    pill.textContent = reactionText;
    pill.classList.toggle('active', Boolean(reaction.mine));
    pill.setAttribute('aria-haspopup', 'dialog');
    const reactionAction = t('reactionPeople', { emoji: reaction.emoji });
    pill.setAttribute('aria-label', `${reactionText}, ${reactionAction}`);
    pill.disabled = false;
    if (pill !== cursorPill) {
      reactionBar.insertBefore(pill, cursorPill);
    } else {
      cursorPill = cursorPill.nextElementSibling;
    }
  }
}

function syncReactionPickerTray(tray, article, post) {
  const open = openReactionPickers.has(post.id);
  tray.hidden = !open;
  if (!open) {
    return;
  }
  const reactionsByEmoji = new Map((post.reactions || []).map((r) => [r.emoji, r]));
  tray.setAttribute('aria-label', t('addReaction'));
  if (tray.children.length !== REACTION_EMOJIS.length) {
    tray.replaceChildren();
    for (const emoji of REACTION_EMOJIS) {
      const btn = el('button', 'reaction-emoji-option', emoji);
      btn.type = 'button';
      btn.dataset.emoji = emoji;
      btn.addEventListener('click', () => {
        const curPost = article._post || post;
        const active = env.document?.activeElement;
        const trayHadFocus = Boolean(active && (active === btn || tray.contains?.(active)));
        openReactionPickers.delete(curPost.id);
        tray.hidden = true;
        const like = article.querySelector('[data-action="like"]');
        like.setAttribute('aria-expanded', 'false');
        if (trayHadFocus) like.focus();
        void toggleReaction(curPost, emoji, null);
      });
      tray.append(btn);
    }
  }
  for (const btn of Array.from(tray.children)) {
    const emoji = btn.dataset.emoji;
    const summary = reactionsByEmoji.get(emoji);
    const mine = Boolean(summary && summary.mine);
    const meta = REACTION_META[emoji];
    const reactionName = meta ? t(meta.labelKey) : emoji;
    btn.disabled = false;
    btn.classList.toggle('active', mine);
    btn.setAttribute('aria-pressed', String(mine));
    btn.setAttribute('aria-label', t('reactWith', { emoji: `${emoji} ${reactionName}` }));
    btn.title = reactionName;
  }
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

async function copyPost(post) {
  const permalink = `${env.window.location.origin || ''}${env.window.location.pathname || '/social/'}#post-${post.id}`;
  const textToCopy = (post.body && post.body.trim()) ? post.body.trim() : permalink;
  try {
    if (env.navigator && env.navigator.clipboard && typeof env.navigator.clipboard.writeText === 'function') {
      await env.navigator.clipboard.writeText(textToCopy);
      setCardStatus(post.id, 'copied', true);
      setStatus(els.feedStatus, 'copied', true);
    } else {
      setCardStatus(post.id, 'copyFailed');
      setStatus(els.feedStatus, 'copyFailed');
    }
  } catch {
    setCardStatus(post.id, 'copyFailed');
    setStatus(els.feedStatus, 'copyFailed');
  }
}

function formatTime(value) {
  const date = value ? new Date(value) : null;
  if (!date || Number.isNaN(date.valueOf())) {
    return '';
  }
  return new Intl.DateTimeFormat(t('locale'), { dateStyle: 'medium', timeStyle: 'short' }).format(date);
}

function commentLabel(post) {
  if (!post.commentCount) {
    return t('commentsZero');
  }
  return post.commentCount === 1 ? t('commentsOne') : t('comments', { count: post.commentCount });
}

function commentState(postId) {
  if (!commentsState.has(postId)) {
    commentsState.set(postId, {
      open: false, loaded: false, loading: false, items: [], confirmed: new Map(), nextCursor: null, error: '',
      deletedDuringLoad: null, count: null,
    });
  }
  return commentsState.get(postId);
}

function acceptCommentCount(post, sequence, value = post.commentCount) {
  const state = commentsState.get(post.id);
  if (state?.count && state.count.sequence > sequence) {
    post.commentCount = state.count.value;
    return;
  }
  post.commentCount = value;
  if (state) state.count = { sequence, value };
}

function syncCommentCountAfterMutation(post, state, previousCount, delta) {
  const current = posts.find((item) => item.id === post.id) || post;
  const canAdjust = current === post && state.count === previousCount.snapshot && post.commentCount === previousCount.value;
  const change = canAdjust ? delta : 0;
  const count = Math.max((current.commentCount || 0) + change, state.items.length + state.confirmed.size);
  const sequence = ++commentCountSequence;
  acceptCommentCount(current, sequence, count);
  const card = findCardForPost(current.id);
  if (card) syncPostCard(card, current);
  void reconcileCommentCount(current.id, state, sequence);
}

async function reconcileCommentCount(postId, state, sequence) {
  const epoch = uiEpoch;
  try {
    const fresh = await client.request(`/posts/${encodeURIComponent(postId)}`);
    if (epoch !== uiEpoch || !account || commentsState.get(postId) !== state || state.count?.sequence !== sequence
        || fresh?.id !== postId || !Number.isInteger(fresh.commentCount) || fresh.commentCount < 0) return;
    const current = posts.find((post) => post.id === postId);
    if (!current) return;
    acceptCommentCount(current, sequence, fresh.commentCount);
    const card = findCardForPost(postId);
    if (card) syncPostCard(card, current);
  } catch {
    // A metadata read does not change whether the write was acknowledged.
  }
}

function commentDraft(postId) {
  if (!commentDrafts.has(postId)) {
    commentDrafts.set(postId, {
      body: '', submittedBody: null, clientCommentId: env.crypto.randomUUID(), sending: false, unconfirmed: false,
    });
  }
  return commentDrafts.get(postId);
}

function openReactionPeople(postId, emoji, trigger) {
  if (!account || !els.peopleDialog) return;
  reactionPeople = { postId, emoji, trigger, avatars: new Set(), cursor: null, loading: false };
  els.peopleTitle.textContent = t('reactionPeople', { emoji });
  els.peopleList.replaceChildren();
  els.peopleList.scrollTop = 0;
  els.peopleMore.hidden = true;
  if (typeof els.peopleDialog.showModal === 'function') {
    els.peopleDialog.showModal();
  } else {
    els.peopleDialog.setAttribute('open', '');
  }
  els.peopleClose.focus();
  void loadReactionPeople();
}

function closeReactionPeople() {
  if (!reactionPeople) return;
  const { trigger } = reactionPeople;
  reactionPeople = null;
  if (els.peopleDialog.open && typeof els.peopleDialog.close === 'function') {
    els.peopleDialog.close();
  } else {
    els.peopleDialog.removeAttribute('open');
  }
  els.peopleList.replaceChildren();
  if (trigger.isConnected) trigger.focus();
  pruneMedia();
}

async function loadReactionPeople() {
  const target = reactionPeople;
  if (!target || target.loading || !account) return;
  const epoch = uiEpoch;
  target.loading = true;
  els.peopleMore.disabled = true;
  setStatus(els.peopleStatus, 'loading', true);
  const query = new URLSearchParams({ limit: '20' });
  if (target.cursor) query.set('cursor', target.cursor);
  const path = `/posts/${encodeURIComponent(target.postId)}/reactions/${encodeURIComponent(target.emoji)}`;
  try {
    const page = await client.request(`${path}?${query}`);
    if (epoch !== uiEpoch || target !== reactionPeople || !account) return;
    for (const person of page.items) {
      const row = el('li', 'reaction-person');
      const avatar = safeAvatarFilePath(person.avatarUrl);
      if (avatar) target.avatars.add(avatar);
      row.append(createAvatarNode(person, 'avatar-sm'), el('span', '', displayName(person)));
      els.peopleList.append(row);
    }
    target.cursor = page.nextCursor;
    setStatus(els.peopleStatus, els.peopleList.children.length ? '' : 'reactionPeopleEmpty', true);
    els.peopleMore.textContent = t('loadMore');
    els.peopleMore.hidden = !target.cursor;
  } catch (error) {
    if (epoch !== uiEpoch || target !== reactionPeople) return;
    if (error instanceof SocialSessionError) {
      expireSession();
      return;
    }
    if ([403, 404].includes(error.status)) {
      els.peopleList.replaceChildren();
      target.cursor = null;
    }
    setStatus(els.peopleStatus, 'reactionPeopleError');
    els.peopleMore.textContent = t('retry');
    els.peopleMore.hidden = false;
  } finally {
    if (target === reactionPeople) {
      target.loading = false;
      els.peopleMore.disabled = false;
    }
  }
}

function buildOptimisticReactions(reactions, emoji, remove) {
  const next = [];
  let matchedTarget = false;
  for (const item of reactions || []) {
    if (!item || !item.emoji) continue;
    let count = Number(item.count || 0);
    let mine = Boolean(item.mine);
    if (remove) {
      if (item.emoji === emoji) {
        if (mine) count = Math.max(0, count - 1);
        mine = false;
        matchedTarget = true;
      }
    } else if (item.emoji === emoji) {
      if (!mine) count += 1;
      mine = true;
      matchedTarget = true;
    } else if (mine) {
      count = Math.max(0, count - 1);
      mine = false;
    }
    if (count > 0) {
      next.push({ ...item, count, mine });
    }
  }
  if (!remove && !matchedTarget) {
    next.push({ emoji, count: 1, mine: true });
  }
  return next;
}

async function toggleReaction(post, emoji, _button) {
  if (!account) {
    return;
  }
  const epoch = uiEpoch;
  const targetPost = posts.find((item) => item.id === post.id) || post;
  const seq = (postReactionSeq.get(post.id) || 0) + 1;
  postReactionSeq.set(post.id, seq);
  const existing = (targetPost.reactions || []).find((r) => r.emoji === emoji);
  const active = Boolean(existing && existing.mine);
  const previousReactions = (targetPost.reactions || []).map((r) => ({ ...r }));
  targetPost.reactions = buildOptimisticReactions(targetPost.reactions, emoji, active);
  setCardStatus(post.id, '');
  const optimisticCard = findCardForPost(post.id);
  if (optimisticCard) {
    syncPostCard(optimisticCard, targetPost);
  }
  try {
    const result = await client.request(`/posts/${encodeURIComponent(post.id)}/reactions/${encodeURIComponent(emoji)}`, {
      method: active ? 'DELETE' : 'PUT',
    });
    if (epoch === uiEpoch && account && postReactionSeq.get(post.id) === seq) {
      const latestPost = posts.find((item) => item.id === post.id) || targetPost;
      latestPost.reactions = result.reactions || [];
      setCardStatus(post.id, '');
      const card = findCardForPost(post.id);
      if (card) {
        syncPostCard(card, latestPost);
      }
    }
  } catch (error) {
    if (epoch === uiEpoch) {
      if (postReactionSeq.get(post.id) === seq) {
        const latestPost = posts.find((item) => item.id === post.id) || targetPost;
        latestPost.reactions = previousReactions;
      }
      await handleCardError(error, 'reactionFailed', post.id);
      const card = findCardForPost(post.id);
      if (card && account) {
        syncPostCard(card, posts.find((item) => item.id === post.id) || targetPost);
      }
    }
  }
}

let cancelPendingConfirmDialog = null;

function confirmAction(message, returnFocusOverride = null) {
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
  const confirmed = confirmAction(t('confirmDeletePost'), returnFocusTarget);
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
      commentFormStatuses.delete(post.id);
      openReactionPickers.delete(post.id);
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

async function toggleComments(post) {
  const state = commentState(post.id);
  state.open = !state.open;
  const card = findCardForPost(post.id);
  if (card) {
    syncPostCard(card, post);
  }
  if (state.open && !state.loaded && !state.loading) {
    await loadComments(post, true);
  }
}

async function loadComments(post, reset) {
  const state = commentState(post.id);
  if (state.loading) {
    return;
  }
  const epoch = uiEpoch;
  const deletedDuringLoad = new Set();
  state.loading = true;
  state.deletedDuringLoad = deletedDuringLoad;
  state.error = '';
  const cardBefore = findCardForPost(post.id);
  if (cardBefore) {
    syncCommentsRegion(cardBefore.querySelector('.comments-region'), cardBefore._post);
  }
  try {
    const cursor = reset ? null : state.nextCursor;
    const suffix = cursor ? `&cursor=${encodeURIComponent(cursor)}` : '';
    const page = await client.request(`/posts/${encodeURIComponent(post.id)}/comments?limit=20${suffix}`);
    if (epoch !== uiEpoch || !account) {
      return;
    }
    const items = Array.isArray(page.items) ? page.items.filter((item) => !deletedDuringLoad.has(item.id)) : [];
    state.items = reset ? items : state.items.concat(items.filter((item) => !state.items.some((comment) => comment.id === item.id)));
    items.forEach((item) => state.confirmed.delete(item.id));
    state.nextCursor = page.nextCursor || null;
    state.loaded = true;
  } catch (error) {
    if (epoch !== uiEpoch) {
      return;
    }
    if (error instanceof SocialSessionError) {
      expireSession();
      return;
    }
    if (error instanceof SocialApiError && error.payload?.error?.code === 'SOCIAL_FEATURE_DISABLED') {
      handleError(error, 'commentsError', els.feedStatus);
      return;
    }
    state.error = 'commentsError';
  } finally {
    state.loading = false;
    state.deletedDuringLoad = null;
    if (epoch === uiEpoch && account) {
      const cardAfter = findCardForPost(post.id);
      if (cardAfter) {
        syncCommentsRegion(cardAfter.querySelector('.comments-region'), cardAfter._post);
      }
    }
  }
}

function createCommentsRegion(post) {
  const region = el('section', 'comments-region');
  region.hidden = !commentState(post.id).open;

  const errorBanner = el('div', 'comments-error-banner');
  errorBanner.setAttribute('role', 'alert');
  errorBanner.hidden = true;
  const errorText = el('span', 'comments-error-text');
  const retryBtn = el('button', 'button button-secondary comments-retry-button', t('retry'));
  retryBtn.type = 'button';
  retryBtn.addEventListener('click', () => {
    const curPost = region.closest('.post-card')._post;
    const st = commentState(curPost.id);
    st.error = '';
    void loadComments(curPost, !st.loaded);
  });
  errorBanner.append(errorText, retryBtn);

  const list = el('div', 'comment-list');
  const emptyNotice = el('p', 'muted comments-status-text');
  emptyNotice.hidden = true;

  const moreBtn = actionButton(t('loadMore'), 'comments-load-more');
  moreBtn.hidden = true;
  moreBtn.addEventListener('click', () => {
    const curPost = region.closest('.post-card')._post;
    void loadComments(curPost, false);
  });

  const draft = commentDraft(post.id);
  const composerWrap = el('div', 'comment-composer');
  const label = el('label', 'field-label', t('commentLabel'));
  const inputId = `comment-input-${post.id}`;
  label.htmlFor = inputId;
  const input = el('textarea', 'text-input comment-input');
  input.id = inputId;
  input.maxLength = 500;
  input.rows = 2;
  input.placeholder = t('commentPlaceholder');
  input.value = draft.body;
  const row = el('div', 'comment-form-row');
  const counter = el('span', 'muted comment-counter', `${draft.body.length}/500`);
  input.addEventListener('input', () => {
    const curDraft = commentDraft(post.id);
    curDraft.body = input.value;
    counter.textContent = `${input.value.length}/500`;
    input.removeAttribute('aria-invalid');
    setCommentFormStatus(post.id, '');
  });
  const send = el('button', 'button button-primary', t('commentButton'));
  send.type = 'button';
  send.addEventListener('click', () => {
    const curPost = region.closest('.post-card')._post;
    void submitComment(curPost, input, send);
  });
  const formStatus = el('p', 'status-message comment-form-status');
  formStatus.setAttribute('role', 'status');
  row.append(counter, send);
  composerWrap.append(label, input, row, formStatus);

  region.append(errorBanner, list, emptyNotice, moreBtn, composerWrap);
  return region;
}

function syncCommentsRegion(region, post) {
  if (!region) {
    return;
  }
  const state = commentState(post.id);
  region.hidden = !state.open;
  if (!state.open) {
    return;
  }

  const errorBanner = region.querySelector('.comments-error-banner');
  const errorText = region.querySelector('.comments-error-text');
  const retryBtn = region.querySelector('.comments-retry-button');
  if (state.error) {
    errorBanner.hidden = false;
    errorText.textContent = t(state.error);
    retryBtn.textContent = t('retry');
  } else {
    errorBanner.hidden = true;
    errorText.textContent = '';
  }

  const list = region.querySelector('.comment-list');
  const emptyNotice = region.querySelector('.comments-status-text');
  const visibleComments = state.items.concat([...state.confirmed.values()]);
  if (state.loading && !visibleComments.length) {
    list.replaceChildren();
    emptyNotice.hidden = false;
    emptyNotice.textContent = t('loading');
  } else if (!visibleComments.length) {
    list.replaceChildren();
    emptyNotice.hidden = Boolean(state.error);
    emptyNotice.textContent = state.error ? '' : t('commentEmpty');
  } else {
    emptyNotice.hidden = true;
    reconcileCommentList(list, post, visibleComments);
  }

  const moreBtn = region.querySelector('.comments-load-more');
  moreBtn.hidden = !state.nextCursor;
  moreBtn.disabled = state.loading;
  moreBtn.textContent = t('loadMore');

  const draft = commentDraft(post.id);
  const label = region.querySelector('.comment-composer .field-label');
  const input = region.querySelector('.comment-input');
  const counter = region.querySelector('.comment-counter');
  const send = region.querySelector('.comment-composer .button-primary');
  if (label) {
    label.textContent = t('commentLabel');
  }
  if (input) {
    input.placeholder = t('commentPlaceholder');
    input.disabled = draft.sending;
    if (input.value !== draft.body && env.document.activeElement !== input) {
      input.value = draft.body;
    }
  }
  const formStatus = region.querySelector('.comment-form-status');
  if (formStatus) {
    const saved = commentFormStatuses.get(post.id);
    const key = saved?.key || '';
    const info = Boolean(saved?.info);
    if (formStatus.dataset.statusKey !== key || formStatus.classList.contains('info') !== info) {
      setStatus(formStatus, key, info);
    }
  }
  if (counter && input) {
    counter.textContent = `${input.value.length}/500`;
  }
  if (send) {
    send.disabled = draft.sending;
    send.textContent = draft.sending ? t('commenting') : t('commentButton');
  }
}

function reconcileCommentList(list, post, items) {
  const existingById = new Map();
  for (const child of Array.from(list.children)) {
    if (child.dataset && child.dataset.commentId) {
      existingById.set(child.dataset.commentId, child);
    }
  }
  const wanted = new Set(items.map((c) => c.id));
  for (const [id, node] of existingById) {
    if (!wanted.has(id)) {
      node.remove();
      existingById.delete(id);
    }
  }
  let cursor = list.firstElementChild;
  for (const comment of items) {
    let card = existingById.get(comment.id);
    if (!card) {
      card = createCommentCard(post, comment);
    } else {
      syncCommentCard(card, post, comment);
    }
    if (card !== cursor) {
      list.insertBefore(card, cursor);
    } else {
      cursor = cursor.nextElementSibling;
    }
  }
}

function createCommentCard(post, comment) {
  const card = el('article', 'comment-card');
  card.dataset.commentId = comment.id;

  const header = el('header', 'post-header');
  const trigger = el('button', 'author-trigger');
  trigger.type = 'button';
  trigger.append(createAvatarNode(comment.author, 'avatar-sm'));
  const meta = el('div', 'author-meta');
  meta.append(el('span', 'author-name', displayName(comment.author)));
  const metaLine = el('div', 'post-meta-line');
  const time = el('time', 'post-time', formatTime(comment.createdAt));
  time.dateTime = comment.createdAt || '';
  metaLine.append(time);
  const edited = el('span', 'edited-badge', t('edited'));
  edited.hidden = !comment.editedAt;
  metaLine.append(edited);
  meta.append(metaLine);
  trigger.append(meta);
  if (comment.author && comment.author.id) {
    trigger.addEventListener('click', () => void openAuthorProfile(comment.author.id, displayName(comment.author), trigger));
  }
  header.append(trigger);

  const bodyWrap = el('div', 'comment-body-wrap');
  const actions = el('div', 'comment-actions');
  card.append(header, bodyWrap, actions);
  syncCommentCard(card, post, comment);
  return card;
}

function syncCommentCard(card, post, comment) {
  card._post = post;
  card._comment = comment;

  const triggerEl = card.querySelector('.author-trigger');
  syncAvatarNode(triggerEl, comment.author, 'avatar-sm');
  const nameEl = card.querySelector('.author-name');
  if (nameEl) {
    nameEl.textContent = displayName(comment.author);
  }
  const timeEl = card.querySelector('.post-time');
  if (timeEl) {
    timeEl.textContent = formatTime(comment.createdAt);
    timeEl.dateTime = comment.createdAt || '';
  }
  const editedEl = card.querySelector('.edited-badge');
  if (editedEl) {
    editedEl.hidden = !comment.editedAt;
    editedEl.textContent = t('edited');
    if (comment.editedAt) {
      editedEl.title = formatTime(comment.editedAt);
    }
  }

  const bodyWrap = card.querySelector('.comment-body-wrap');
  const editState = editingComments.get(comment.id);
  if (editState) {
    let editForm = bodyWrap.querySelector('.inline-edit-form');
    if (!editForm) {
      editForm = createInlineEditForm({
        initialValue: editState.draft,
        maxLength: 500,
        ariaLabel: t('commentLabel'),
        busy: editState.saving,
        errorKey: editState.error,
        onInput: (val) => {
          editState.draft = val;
        },
        onCancel: () => {
          const curPost = card._post || post;
          const curComment = card._comment || comment;
          editingComments.delete(curComment.id);
          syncCommentCard(card, curPost, curComment);
          const editBtn = card.querySelector('[data-action="edit-comment"]');
          if (editBtn) {
            editBtn.focus();
          }
        },
        onSave: () => void saveCommentEdit(card._post || post, card._comment || comment, card),
      });
      bodyWrap.replaceChildren(editForm);
    } else {
      syncInlineEditForm(editForm, editState, 500, t('commentLabel'));
    }
  } else {
    let p = bodyWrap.querySelector('.comment-body');
    if (!p) {
      p = el('p', 'comment-body');
      bodyWrap.replaceChildren(p);
    }
    if (p.textContent !== (comment.body || '')) {
      p.textContent = comment.body || '';
    }
  }

  const actions = card.querySelector('.comment-actions');
  if (!actions.children.length) {
    if (comment.mine) {
      const editButton = actionButton(t('edit'));
      editButton.dataset.action = 'edit-comment';
      editButton.addEventListener('click', () => {
        const cur = card._comment;
        if (editingComments.has(cur.id)) {
          editingComments.delete(cur.id);
        } else {
          editingComments.set(cur.id, { draft: cur.body || '', saving: false, error: '' });
        }
        syncCommentCard(card, card._post, cur);
        const ta = card.querySelector('.comment-body-wrap textarea');
        if (ta) {
          ta.focus();
        }
      });
      const deleteButton = actionButton(t('delete'), 'danger');
      deleteButton.dataset.action = 'delete-comment';
      deleteButton.addEventListener('click', () => void deleteComment(card._post, card._comment, deleteButton));
      actions.append(editButton, deleteButton);
    } else {
      const reportButton = actionButton(t('report'));
      reportButton.dataset.action = 'report-comment';
      reportButton.addEventListener('click', () => openReport('COMMENT', card._comment.id));
      actions.append(reportButton);
    }
  } else {
    const editBtn = actions.querySelector('[data-action="edit-comment"]');
    const deleteBtn = actions.querySelector('[data-action="delete-comment"]');
    const reportBtn = actions.querySelector('[data-action="report-comment"]');
    if (editBtn) editBtn.textContent = t('edit');
    if (deleteBtn) deleteBtn.textContent = t('delete');
    if (reportBtn) reportBtn.textContent = t('report');
  }
}

async function saveCommentEdit(post, comment, card) {
  const editState = editingComments.get(comment.id);
  if (!editState || editState.saving) {
    return;
  }
  const nextBody = editState.draft.trim();
  if (!nextBody) {
    editState.error = 'editEmpty';
    syncCommentCard(card, post, comment);
    const ta = card.querySelector('.comment-body-wrap textarea');
    if (ta) {
      ta.focus();
    }
    return;
  }
  if (nextBody.length > 500) {
    editState.error = 'commentTooLong';
    syncCommentCard(card, post, comment);
    const ta = card.querySelector('.comment-body-wrap textarea');
    if (ta) {
      ta.focus();
    }
    return;
  }
  const epoch = uiEpoch;
  editState.saving = true;
  editState.error = '';
  syncCommentCard(card, post, comment);
  try {
    const updated = await client.request(`/comments/${encodeURIComponent(comment.id)}`, {
      method: 'PATCH',
      body: { body: nextBody },
    });
    if (epoch !== uiEpoch || !account) {
      return;
    }
    Object.assign(comment, updated);
    editingComments.delete(comment.id);
    syncCommentCard(card, post, comment);
    const editBtn = card.querySelector('[data-action="edit-comment"]');
    if (editBtn) {
      editBtn.focus();
    }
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
    syncCommentCard(card, post, comment);
  }
}

async function submitComment(post, input, button) {
  const draft = commentDraft(post.id);
  const body = input.value.trim();
  if (!body) {
    input.setAttribute('aria-invalid', 'true');
    setCommentFormStatus(post.id, 'commentValidation');
    input.focus();
    return;
  }
  if (body.length > 500) {
    input.setAttribute('aria-invalid', 'true');
    setCommentFormStatus(post.id, 'commentTooLong');
    input.focus();
    return;
  }
  input.removeAttribute('aria-invalid');
  setCommentFormStatus(post.id, '');
  if (draft.submittedBody !== null && draft.submittedBody !== body) {
    draft.clientCommentId = env.crypto.randomUUID();
    draft.unconfirmed = false;
  }
  draft.submittedBody = body;
  const epoch = uiEpoch;
  const state = commentState(post.id);
  const previousCount = { snapshot: state.count, value: post.commentCount };
  draft.sending = true;
  button.disabled = true;
  input.disabled = true;
  button.textContent = t('commenting');
  let acknowledgement;
  try {
    acknowledgement = await client.request(`/posts/${encodeURIComponent(post.id)}/comments`, {
      method: 'POST',
      body: { body, clientCommentId: draft.clientCommentId },
      withStatus: true,
    });
  } catch (error) {
    draft.sending = false;
    if (epoch === uiEpoch) {
      await handleError(error, 'commentFailed');
      if (epoch === uiEpoch && account && surfaceState === 'enabled') {
        const rejected = error instanceof SocialApiError && error.status >= 400 && error.status < 500;
        const rateLimited = rejected && error.status === 429;
        if (!rejected) draft.unconfirmed = true;
        const notice = rateLimited
          ? (draft.unconfirmed ? 'commentUnconfirmedRateLimited' : 'commentRateLimited')
          : (rejected ? 'commentFailed' : 'commentUnconfirmed');
        setCommentFormStatus(post.id, notice);
        const card = findCardForPost(post.id);
        if (card) {
          syncCommentsRegion(card.querySelector('.comments-region'), card._post);
        }
      }
    }
    return;
  }
  if (epoch !== uiEpoch || !account) {
    return;
  }

  // The POST confirms publication independently of any comments page read.
  input.value = '';
  commentDrafts.delete(post.id);
  setCommentFormStatus(post.id, 'commentPosted', true);
  const { payload: posted, status } = acknowledgement;
  if (posted?.id && !state.items.some((item) => item.id === posted.id) && !state.confirmed.has(posted.id)) {
    state.confirmed.set(posted.id, posted);
  }
  syncCommentCountAfterMutation(post, state, previousCount, status === 201 ? 1 : 0);
  if (!state.loaded && !state.loading && state.open) {
    void loadComments(posts.find((item) => item.id === post.id) || post, true);
  }
}

async function deleteComment(post, comment, button) {
  const epoch = uiEpoch;
  const confirmed = confirmAction(t('confirmDeleteComment'));
  if (confirmed && typeof confirmed.then === 'function' ? !(await confirmed) : !confirmed) {
    return;
  }
  if (epoch !== uiEpoch || !account) {
    return;
  }
  const state = commentState(post.id);
  const previousCount = { snapshot: state.count, value: post.commentCount };
  button.disabled = true;
  try {
    await client.request(`/comments/${encodeURIComponent(comment.id)}`, { method: 'DELETE' });
    if (epoch === uiEpoch && account) {
      state.deletedDuringLoad?.add(comment.id);
      state.items = state.items.filter((item) => item.id !== comment.id);
      state.confirmed.delete(comment.id);
      editingComments.delete(comment.id);
      setCardStatus(post.id, '');
      syncCommentCountAfterMutation(post, state, previousCount, -1);
    }
  } catch (error) {
    if (epoch === uiEpoch) {
      await handleCardError(error, 'deleteFailed', post.id);
      button.disabled = false;
    }
  }
}

function openReport(targetType, targetId, expectedNoteVersion, onSent, returnFocusOverride = null) {
  reportTarget = { targetType, targetId, expectedNoteVersion, onSent };
  reportReturnFocus = returnFocusOverride
    || (env.document.activeElement && typeof env.document.activeElement.focus === 'function'
      ? env.document.activeElement
      : null);
  setStatus(els.reportStatus, '');
  els.reportSubmit.disabled = false;
  els.reportReason.value = 'SPAM';
  if (els.reportDetails) {
    els.reportDetails.value = '';
    updateReportDetailsCounter();
  }
  if (!els.reportDialog.open && typeof els.reportDialog.showModal === 'function') {
    els.reportDialog.showModal();
  } else {
    els.reportDialog.setAttribute('open', '');
  }
  els.reportReason.focus();
}

function restoreReportFocus() {
  if (reportReturnFocus && reportReturnFocus.isConnected) {
    reportReturnFocus.focus();
  }
  reportReturnFocus = null;
}

function closeReport() {
  reportTarget = null;
  if (els.reportDialog && (els.reportDialog.open || els.reportDialog.hasAttribute('open'))) {
    if (typeof els.reportDialog.close === 'function') {
      els.reportDialog.close();
    } else {
      els.reportDialog.removeAttribute('open');
    }
  }
  restoreReportFocus();
}

async function submitReport() {
  if (!reportTarget) {
    return;
  }
  const target = reportTarget;
  const epoch = uiEpoch;
  els.reportSubmit.disabled = true;
  setStatus(els.reportStatus, 'reporting', true);
  const detailsText = els.reportDetails ? els.reportDetails.value.trim() : '';
  const body = {
    targetType: target.targetType,
    targetId: target.targetId,
    reason: els.reportReason.value,
  };
  if (target.expectedNoteVersion) body.expectedNoteVersion = target.expectedNoteVersion;
  if (detailsText) {
    body.details = detailsText;
  }
  try {
    await client.request('/reports', {
      method: 'POST',
      body,
    });
    if (epoch !== uiEpoch || !account || reportTarget !== target) return;
    closeReport();
    if (target.onSent) {
      target.onSent();
    } else {
      setStatus(els.feedStatus, 'reportSent', true);
    }
  } catch (error) {
    if (epoch !== uiEpoch || reportTarget !== target) {
      return;
    }
    els.reportSubmit.disabled = false;
    if (error instanceof SocialSessionError) {
      closeReport();
      expireSession();
    } else if (target.targetType === 'NOTE' && (error.status === 404 || error.payload?.error?.code === 'NOTE_CONFLICT')) {
      els.reportSubmit.disabled = true;
      setStatus(els.reportStatus, error.status === 404 ? 'reportUnavailable' : 'reportNoteChanged');
      void notesPanel.refresh();
    } else {
      setStatus(els.reportStatus, 'reportFailed');
    }
  }
}

async function openAuthorProfile(authorId, fallbackName, triggerEl) {
  if (!account || !els.authorDialog) {
    return;
  }
  const epoch = uiEpoch;
  const seq = ++authorDialogSeq;
  authorDialogProfile = null;
  authorDialogReturnFocus = triggerEl && typeof triggerEl.focus === 'function' ? triggerEl : null;

  els.authorDialogAvatar.replaceChildren(createAvatarNode({ displayName: fallbackName }, 'avatar-lg'));
  els.authorDialogTitle.textContent = fallbackName;
  els.authorDialogCount.textContent = t('loading');
  if (els.authorDialogBio) {
    els.authorDialogBio.textContent = '';
    els.authorDialogBio.hidden = true;
  }
  els.authorDialogFilter.hidden = true;
  if (els.authorDialogMessage) {
    els.authorDialogMessage.hidden = true;
  }
  setStatus(els.authorDialogStatus, '');

  if (!els.authorDialog.open && typeof els.authorDialog.showModal === 'function') {
    els.authorDialog.showModal();
  } else {
    els.authorDialog.setAttribute('open', '');
  }
  els.authorDialogClose.focus();

  try {
    const profile = await client.request(`/authors/${encodeURIComponent(authorId)}`);
    if (epoch !== uiEpoch || seq !== authorDialogSeq || !account) {
      return;
    }
    authorDialogProfile = profile;
    const name = displayName(profile);
    els.authorDialogAvatar.replaceChildren(createAvatarNode(profile, 'avatar-lg'));
    els.authorDialogTitle.textContent = name;
    const count = Number(profile.postCount || 0);
    els.authorDialogCount.textContent = count === 1
      ? t('authorPostCountOne')
      : t('authorPostCount', { count });
    if (els.authorDialogBio) {
      const bio = typeof profile.bio === 'string' ? profile.bio.trim() : '';
      els.authorDialogBio.textContent = bio;
      els.authorDialogBio.hidden = !bio;
    }
    els.authorDialogFilter.hidden = false;
    if (els.authorDialogMessage) {
      const targetUserId = profile.userId || authorId;
      els.authorDialogMessage.hidden = !targetUserId || targetUserId === account.id;
    }
  } catch (error) {
    if (epoch !== uiEpoch || seq !== authorDialogSeq) {
      return;
    }
    if (error instanceof SocialSessionError) {
      closeAuthorDialog();
      expireSession();
      return;
    }
    els.authorDialogCount.textContent = '';
    setStatus(els.authorDialogStatus, 'authorProfileError');
  }
}

function closeAuthorDialog() {
  authorDialogSeq += 1;
  authorDialogProfile = null;
  if (els.authorDialog && (els.authorDialog.open || els.authorDialog.hasAttribute('open'))) {
    if (typeof els.authorDialog.close === 'function') {
      els.authorDialog.close();
    } else {
      els.authorDialog.removeAttribute('open');
    }
  }
  if (authorDialogReturnFocus && authorDialogReturnFocus.isConnected) {
    authorDialogReturnFocus.focus();
  }
  authorDialogReturnFocus = null;
}

async function applyAuthorFilter(profile) {
  if (!profile || !profile.userId) {
    return;
  }
  const leftFocusedPost = clearFocusedPost();
  if (feedMediaFilter === 'mine') setMediaFilter('all');
  const changed = leftFocusedPost || authorFilter?.userId !== profile.userId;
  if (changed && !leftFocusedPost) clearFeedRows();
  authorFilter = {
    userId: profile.userId,
    displayName: displayName(profile),
  };
  renderAuthorFilterChip();
  closeAuthorDialog();
  if (changed) els.authorFilterClear?.focus();
  await loadFeed(true);
  if (account && (!env.document.activeElement || !env.document.activeElement.isConnected)) {
    if (els.authorFilterClear && els.authorFilterChip && !els.authorFilterChip.hidden) {
      els.authorFilterClear.focus();
    } else if (els.feedSearchInput) {
      els.feedSearchInput.focus();
    }
  }
}

function formatBytes(size) {
  if (!Number.isFinite(size) || size <= 0) {
    return '';
  }
  if (size < 1024) {
    return `${size} B`;
  }
  if (size < 1024 * 1024) {
    return `${(size / 1024).toFixed(1)} KiB`;
  }
  return `${(size / (1024 * 1024)).toFixed(2)} MiB`;
}

function revokeSelectedPreview() {
  if (selectedPreviewUrl) {
    env.URL.revokeObjectURL(selectedPreviewUrl);
    selectedPreviewUrl = null;
  }
  if (els.mediaPreviewThumb) {
    els.mediaPreviewThumb.replaceChildren();
  }
}

function updateMediaSelection() {
  const file = els.postMedia.files && els.postMedia.files[0] ? els.postMedia.files[0] : null;
  selectedFile = null;
  pendingUpload = null;
  revokeSelectedPreview();
  els.mediaSelected.hidden = true;
  els.mediaName.textContent = '';
  if (els.mediaSize) {
    els.mediaSize.textContent = '';
  }
  if (!file) {
    return;
  }
  if (!ACCEPTED_MEDIA_TYPES.has(file.type)) {
    els.postMedia.value = '';
    setStatus(els.composerStatus, 'mediaTypeError');
    return;
  }
  const isVideo = file.type === 'video/mp4';
  if (isVideo && featureConfig && !featureConfig.videoUploadsEnabled) {
    els.postMedia.value = '';
    setStatus(els.composerStatus, 'mediaVideoDisabled');
    return;
  }
  if (file.size > (isVideo ? MAX_VIDEO_BYTES : MAX_IMAGE_BYTES)) {
    els.postMedia.value = '';
    setStatus(els.composerStatus, isVideo ? 'videoSizeError' : 'mediaSizeError');
    return;
  }
  selectedFile = file;
  els.mediaName.textContent = file.name || file.type;
  if (els.mediaSize) {
    els.mediaSize.textContent = formatBytes(file.size);
  }
  if (els.mediaPreviewThumb && env.URL && typeof env.URL.createObjectURL === 'function') {
    try {
      selectedPreviewUrl = env.URL.createObjectURL(file);
      if (file.type === 'video/mp4') {
        const vid = env.document.createElement('video');
        vid.src = selectedPreviewUrl;
        vid.muted = true;
        vid.playsInline = true;
        els.mediaPreviewThumb.append(vid);
      } else {
        const img = env.document.createElement('img');
        img.src = selectedPreviewUrl;
        img.alt = '';
        els.mediaPreviewThumb.append(img);
      }
    } catch {
      // Ignore object URL errors in non-browser environments.
    }
  }
  els.mediaSelected.hidden = false;
  setStatus(els.composerStatus, '');
}

function clearMediaSelection() {
  selectedFile = null;
  pendingUpload = null;
  revokeSelectedPreview();
  if (els.postMedia) {
    els.postMedia.value = '';
  }
  if (els.mediaSelected) {
    els.mediaSelected.hidden = true;
  }
  if (els.mediaName) {
    els.mediaName.textContent = '';
  }
  if (els.mediaSize) {
    els.mediaSize.textContent = '';
  }
}

async function submitPost() {
  const body = els.postBody.value.trim();
  const file = selectedFile;
  const fileIsVideo = Boolean(file && file.type === 'video/mp4');
  if (!body && !file) {
    setStatus(els.composerStatus, 'postEmpty');
    els.postBody.focus();
    return;
  }
  if (body.length > 1000) {
    setStatus(els.composerStatus, 'postTooLong');
    els.postBody.focus();
    return;
  }
  if (fileIsVideo && !body) {
    setStatus(els.composerStatus, 'videoNeedsCaption');
    els.postBody.focus();
    return;
  }
  // The post key survives an uncertain retry of the same caption and file;
  // it rotates as soon as either one actually changes.
  if (postDraft.submittedBody !== null && (postDraft.submittedBody !== body || postDraft.file !== file)) {
    postDraft = { id: env.crypto.randomUUID(), submittedBody: null, file: null };
  }
  postDraft.submittedBody = body;
  postDraft.file = file;
  const epoch = uiEpoch;
  let phase = 'upload';
  els.postSubmit.disabled = true;
  els.postBody.disabled = true;
  els.postMedia.disabled = true;
  els.mediaRemove.disabled = true;
  els.postSubmit.textContent = t('posting');
  try {
    let asset = null;
    if (file) {
      if (!(pendingUpload && pendingUpload.file === file && pendingUpload.assetId)) {
        setStatus(els.composerStatus, 'uploading', true);
        const form = new env.FormData();
        form.append('file', file, file.name || (fileIsVideo ? 'video.mp4' : 'image'));
        const uploaded = await client.request(fileIsVideo ? '/videos' : '/images', {
          method: 'POST',
          body: form,
        });
        if (epoch !== uiEpoch || !account) {
          return;
        }
        const assetId = uploaded && uploaded[fileIsVideo ? 'videoId' : 'imageId'];
        if (!isMediaId(assetId)) {
          throw new Error('Upload response did not contain a media ID');
        }
        // The upload is confirmed: a later publish retry reuses this asset
        // instead of uploading the same bytes again.
        pendingUpload = { file, video: fileIsVideo, assetId };
      }
      asset = pendingUpload;
    }
    phase = 'post';
    setStatus(els.composerStatus, 'posting', true);
    const payload = { body: body || null, clientPostId: postDraft.id };
    if (asset && asset.assetId) {
      if (asset.video) {
        payload.videoId = asset.assetId;
      } else {
        payload.imageId = asset.assetId;
      }
    }
    const post = await client.request('/posts', {
      method: 'POST',
      body: payload,
    });
    if (epoch !== uiEpoch || !account) {
      return;
    }
    postDraft = { id: env.crypto.randomUUID(), submittedBody: null, file: null };
    els.postBody.value = '';
    clearMediaSelection();
    if (els.loginIdentifier) {
    els.loginIdentifier.removeAttribute('aria-invalid');
  }
  if (els.loginPassword) {
    els.loginPassword.value = '';
    els.loginPassword.removeAttribute('aria-invalid');
  }
  updatePostCounter();
    const isServerFiltered = Boolean(focusedPostId || authorFilter || searchQuery);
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
  } catch (error) {
    if (epoch === uiEpoch) {
      const videoRelated = fileIsVideo || Boolean(pendingUpload && pendingUpload.video);
      await handleError(error, phase === 'upload' ? 'uploadFailed' : 'postFailed', els.composerStatus, {
        videoRelated,
        onVideoDisabled: () => {
          clearMediaSelection();
          postDraft = { id: env.crypto.randomUUID(), submittedBody: null, file: null };
        },
      });
    }
  } finally {
    if (epoch === uiEpoch) {
      els.postSubmit.disabled = false;
      els.postBody.disabled = false;
      els.postMedia.disabled = false;
      els.mediaRemove.disabled = false;
      els.postSubmit.textContent = t('postButton');
    }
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

export function initSocialApp(overrides = {}) {
  notesPanel?.setEnabled(false);
  shortVideos?.setEnabled(false);
  socialChat?.clear();
  activeWorkspaceView = 'feed';
  chatUnreadCount = 0;
  pendingHashChat = null;
  initialRestoreAttempted = false;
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
  notesPanel = initSocialNotes({
    document: env.document,
    window: env.window,
    client,
    url: env.URL,
    makeAvatar: createAvatarNode,
    makeId: () => env.crypto.randomUUID(),
    sessionExpired: expireSession,
    socialDisabled: (error) => void handleError(error),
    reportNote: (id, version, onSent) => openReport('NOTE', id, version, onSent),
  });
  shortVideos = initShortVideos({
    document: env.document,
    window: env.window,
    client,
    openOriginal: (postId) => void openShortVideoPost(postId),
    beforeOpen: () => env.document.querySelectorAll('video').forEach((video) => {
      if (video.id !== 'chat-call-remote-video' && video.id !== 'chat-call-local-video') {
        video.pause?.();
      }
    }),
    onReactionsChanged: (postId, reactions) => {
      const target = posts.find((item) => item.id === postId);
      if (target) {
        target.reactions = reactions;
        const card = findCardForPost(postId);
        if (card) syncPostCard(card, target);
      }
    },
    onCommentsChanged: (postId, nextCount) => {
      const target = posts.find((item) => item.id === postId);
      if (target && Number.isInteger(nextCount) && nextCount >= 0) {
        const state = commentState(postId);
        acceptCommentCount(target, ++commentCountSequence, nextCount);
        state.loaded = false;
        const card = findCardForPost(postId);
        if (card) syncPostCard(card, target);
      }
    },
    onError: (error) => {
      if (error instanceof SocialSessionError || error?.payload?.error?.code === 'SOCIAL_FEATURE_DISABLED') {
        void handleError(error, 'feedError', els.feedStatus);
      }
    },
  });
  const getGoogleWebClientId = () => (featureConfig && featureConfig.googleWebClientId) || '';
  socialAuth = initSocialAuth({
    document: env.document,
    window: env.window,
    client,
    acquireGoogleIdToken: overrides.acquireGoogleIdToken,
    getGoogleWebClientId,
    onSignedIn: (payload, options) => completeSignIn(payload, options),
    onFeatureDisabled: (error, statusEl) => handleError(error, 'signinFailed', statusEl),
    getLoginStatusEl: () => els.loginStatus,
  });
  socialAccount = initSocialAccount({
    document: env.document,
    window: env.window,
    client,
    acquireGoogleIdToken: overrides.acquireGoogleIdToken,
    getGoogleWebClientId,
    createAvatarNode,
    onSessionExpired: expireSession,
    onProfileUpdated: (profileData) => {
      if (account && profileData?.displayName) {
        account = { ...account, displayName: profileData.displayName };
        updateUserIdentityChrome();
      }
    },
  });
  socialChat = initSocialChat({
    document: env.document,
    window: env.window,
    client,
    stompFactory: overrides.stompFactory,
    makeAvatar: createAvatarNode,
    makeId: () => env.crypto.randomUUID(),
    URLImpl: env.URL,
    FormDataImpl: env.FormData,
    WebSocketImpl: overrides.WebSocket || (env.window && env.window.WebSocket),
    onUnreadChange: updateChatUnreadChrome,
    onReportConversation: (id, onSent, trigger) => openReport('CONVERSATION', id, undefined, onSent, trigger),
    onFriendsChanged: refreshActivitySummary,
    onViewChange: (view) => {
      activeWorkspaceView = view;
      applyWorkspaceViewChrome();
      if (view === 'feed' && env.window?.location?.hash?.startsWith('#chat')) {
        env.window.location.hash = '#lang-' + lang;
      }
    },
    onSessionExpired: expireSession,
  });
  els = {
    headerNavTabs: $('header-nav-tabs'),
    navTabFeed: $('nav-tab-feed'),
    navTabChat: $('nav-tab-chat'),
    navTabShorts: $('nav-tab-shorts'),
    chatUnreadBadge: $('chat-unread-badge'),
    activityDisclosure: $('activity-disclosure'),
    activityTrigger: $('activity-trigger'),
    activityUnreadBadge: $('activity-unread-badge'),
    activityMarkRead: $('activity-mark-read'),
    activityStatus: $('activity-status'),
    activityList: $('activity-list'),
    feedControls: $('feed-controls'),
    feedMediaFilters: $('feed-media-filters'),
    composerQuickPhoto: $('composer-quick-photo'),
    composerQuickVideo: $('composer-quick-video'),
    mediaLightbox: $('media-lightbox'),
    mediaLightboxImg: $('media-lightbox-img'),
    mediaLightboxCaption: $('media-lightbox-caption'),
    mediaLightboxClose: $('media-lightbox-close'),
    authorDialogBio: $('author-dialog-bio'),
    contextPanel: $('context-panel'),
    workspaceStream: $('workspace-stream'),
    authorDialogMessage: $('author-dialog-message'),
    settingsDisclosure: $('settings-disclosure'),
    settingsTrigger: $('settings-trigger'),
    viButton: $('lang-vi-button'),
    enButton: $('lang-en-button'),
    themeToggle: $('theme-toggle'),
    themeToggleLabel: $('theme-toggle-label'),
    themeIconMoon: $('theme-icon-moon'),
    themeIconSun: $('theme-icon-sun'),
    homeLink: $('home-link'),
    welcomeSocialPreview: $('welcome-social-preview'),
    welcome: $('welcome'),
    welcomeLoading: $('social-loading'),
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
    sessionUser: $('session-user'),
    logoutButton: $('logout-button'),
    composerAvatar: $('composer-avatar'),
    composerDetails: $('composer-details'),
    postBody: $('post-body'),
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
    authorDialogAvatar: $('author-dialog-avatar'),
    authorDialogTitle: $('author-dialog-title'),
    authorDialogCount: $('author-dialog-count'),
    authorDialogStatus: $('author-dialog-status'),
    authorDialogClose: $('author-dialog-close'),
    authorDialogFilter: $('author-dialog-filter'),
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

  lang = preferredLanguage(env.window?.location?.hash);
  account = null;
  posts = [];
  nextCursor = null;
  feedLoading = false;
  feedRequestSeq = 0;
  searchQuery = '';
  searchDebounceTimer = null;
  authorFilter = null;
  focusedPostId = null;
  pendingHashPostId = postIdFromHash(env.window && env.window.location && env.window.location.hash);
  pendingHashChat = chatTargetFromHash(env.window && env.window.location && env.window.location.hash);
  commentsState = new Map();
  commentCountSequence = 0;
  commentDrafts = new Map();
  cardStatuses = new Map();
  commentFormStatuses = new Map();
  editingPosts = new Map();
  editingComments = new Map();
  openReactionPickers = new Set();
  postReactionSeq = new Map();
  openMoreMenus = new Set();
  feedMediaFilter = 'all';
  activityAvailable = null;
  activityUnreadCount = 0;
  activityItems = [];
  activityRequestSeq += 1;
  closeMediaLightbox();
  renderActivityChrome();
  if (typeof cancelPendingConfirmDialog === 'function') {
    cancelPendingConfirmDialog();
  }
  resetImageObserver();
  imageCache = new Map();
  videoCache = new Map();
  avatarCache = new Map();
  selectedFile = null;
  selectedPreviewUrl = null;
  pendingUpload = null;
  reportTarget = null;
  reportReturnFocus = null;
  authorDialogReturnFocus = null;
  authorDialogProfile = null;
  authorDialogSeq = 0;
  reactionPeople = null;
  uiEpoch = 0;
  surfaceState = 'loading';
  featureConfig = null;
  updateNotice = null;
  configRequest = 0;
  postDraft = { id: env.crypto.randomUUID(), submittedBody: null, file: null };

  els.viButton.addEventListener('click', () => setLanguage('vi'));
  els.enButton.addEventListener('click', () => setLanguage('en'));
  if (els.themeToggle) {
    els.themeToggle.addEventListener('click', toggleTheme);
    env.window?.addEventListener?.('storage', (event) => {
      if (event.key === THEME_KEY || event.key === null) applyInitialTheme();
    });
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
  if (els.activityDisclosure && typeof els.activityDisclosure.addEventListener === 'function') {
    els.activityDisclosure.addEventListener('toggle', () => {
      if (els.activityDisclosure.open) {
        void loadActivityList();
      }
    });
    els.activityDisclosure.addEventListener('keydown', (event) => {
      if (event.key === 'Escape' && els.activityDisclosure.open) {
        event.preventDefault();
        els.activityDisclosure.open = false;
        els.activityTrigger?.focus?.();
      }
    });
  }
  els.activityMarkRead?.addEventListener('click', () => {
    if (!activityItems.length || typeof client.markActivityRead !== 'function') return;
    activityItems = activityItems.map((item) => ({ ...item, read: true }));
    activityUnreadCount = 0;
    renderActivityChrome();
    void client.markActivityRead(null).catch(() => {});
  });
  if (els.feedMediaFilters) {
    const filterButtons = Array.from(els.feedMediaFilters.querySelectorAll('.feed-filter-pill'));
    for (const btn of filterButtons) {
      btn.addEventListener('click', () => {
        if (!btn.dataset.filter) return;
        const mine = btn.dataset.filter === 'mine';
        const changedScope = mine !== (feedMediaFilter === 'mine');
        setMediaFilter(btn.dataset.filter);
        if (mine) {
          authorFilter = null;
          clearFocusedPost();
          renderAuthorFilterChip();
        }
        reconcileFeed();
        if (mine || changedScope) {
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
  if (els.mediaLightbox) {
    els.mediaLightboxClose?.addEventListener('click', closeMediaLightbox);
    els.mediaLightbox.addEventListener('click', (event) => {
      if (event.target === els.mediaLightbox) closeMediaLightbox();
    });
    els.mediaLightbox.addEventListener('cancel', (event) => {
      event.preventDefault();
      closeMediaLightbox();
    });
  }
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
      if (openReactionPickers.size > 0 && !event.target?.closest?.('.post-react-group')) {
        const closedIds = [...openReactionPickers];
        openReactionPickers.clear();
        for (const postId of closedIds) {
          const card = findCardForPost(postId);
          if (card) {
            syncPostCard(card, card._post);
          }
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
          socialChat?.setActiveView('chat', { initialConversationId: hashChat.conversationId });
        } else {
          pendingHashChat = hashChat;
        }
        return;
      }
      const hashPostId = postIdFromHash(nextHash);
      if (hashPostId) {
        pendingHashPostId = hashPostId;
        if (account && activeWorkspaceView === 'chat') {
          socialChat?.setActiveView('feed');
        }
        if (account && posts.length) {
          scrollToLinkedPost();
        }
        return;
      }
      const next = preferredLanguage(nextHash);
      if (next !== lang) {
        lang = next;
        applyLanguage();
      }
      if (account && activeWorkspaceView === 'chat' && nextHash !== '#chat' && nextHash !== '#main') {
        socialChat?.setActiveView('feed');
      }
    });
    env.window.addEventListener('pagehide', () => {
      notesPanel.setForeground(false);
      notesPanel.clear();
      shortVideos.clear();
      socialChat?.setForeground(false);
    });
    env.window.addEventListener('pageshow', (event) => {
      if (!event.persisted) return;
      clearLoginPassword();
      if (!env.document.hidden) {
        void bootstrapConfig().then(() => {
          notesPanel.setForeground(true);
          socialChat?.setForeground(true);
          checkNotifications();
        });
      }
    });
  }
  $('activity-find-friends')?.addEventListener('click', () => {
    els.activityDisclosure.open = false;
    socialChat?.openFriends();
  });
  $('nav-tab-friends')?.addEventListener('click', () => socialChat?.openFriends('friends'));
  $('nav-tab-profile')?.addEventListener('click', event => socialAccount?.openDialog(event.currentTarget));
  els.navTabFeed?.addEventListener('click', () => {
    socialChat?.setActiveView('feed');
  });
  els.navTabChat?.addEventListener('click', () => {
    socialChat?.setActiveView('chat');
  });
  els.loginForm.addEventListener('submit', (event) => void signIn(event));
  els.loginIdentifier.addEventListener('input', () => {
    els.loginIdentifier.removeAttribute('aria-invalid');
  });
  els.loginPassword.addEventListener('input', () => {
    els.loginPassword.removeAttribute('aria-invalid');
  });
  els.logoutButton.addEventListener('click', () => void signOut());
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
  els.postBody.addEventListener('input', () => {
    updatePostCounter();
    if (els.composerStatus.dataset.statusKey === 'postPublished'
        || els.composerStatus.dataset.statusKey === 'postPublishedFiltered') {
      setStatus(els.composerStatus, '');
    }
  });
  els.postMedia.addEventListener('change', updateMediaSelection);
  els.mediaRemove.addEventListener('click', () => {
    clearMediaSelection();
    setStatus(els.composerStatus, '');
  });
  els.postSubmit.addEventListener('click', () => void submitPost());
  els.refreshButton.addEventListener('click', () => {
    void loadFeed(true);
    void notesPanel.refresh();
    void refreshActivitySummary();
  });
  els.loadMoreButton.addEventListener('click', () => void loadFeed(false));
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
  if (els.reportDetails) {
    els.reportDetails.addEventListener('input', updateReportDetailsCounter);
  }
  els.reportCancel.addEventListener('click', closeReport);
  els.reportSubmit.addEventListener('click', () => void submitReport());
  els.reportDialog.addEventListener('cancel', () => {
    reportTarget = null;
  });
  els.reportDialog.addEventListener('close', () => {
    reportTarget = null;
    restoreReportFocus();
  });
  els.reportDialog.addEventListener('keydown', (event) => {
    if (event.key === 'Escape' && typeof els.reportDialog.showModal !== 'function') {
      event.preventDefault();
      closeReport();
    }
  });
  els.peopleClose?.addEventListener('click', closeReactionPeople);
  els.peopleMore?.addEventListener('click', () => void loadReactionPeople());
  els.peopleDialog?.addEventListener('keydown', (event) => {
    if (event.key === 'Escape' && typeof els.peopleDialog.showModal !== 'function') {
      event.preventDefault();
      closeReactionPeople();
    }
  });
  els.peopleDialog?.addEventListener('close', () => {
    if (!els.peopleDialog.open) closeReactionPeople();
  });
  if (els.authorDialog) {
    els.authorDialogClose.addEventListener('click', closeAuthorDialog);
    els.authorDialogMessage?.addEventListener('click', () => {
      const targetUserId = authorDialogProfile?.userId;
      closeAuthorDialog();
      if (targetUserId) {
        void socialChat?.openDirectWithUser(targetUserId);
      }
    });
    els.authorDialogFilter.addEventListener('click', () => void applyAuthorFilter(authorDialogProfile));
    els.authorDialog.addEventListener('cancel', () => {
      authorDialogSeq += 1;
      authorDialogProfile = null;
    });
    els.authorDialog.addEventListener('close', () => {
      authorDialogSeq += 1;
      authorDialogProfile = null;
      if (authorDialogReturnFocus && authorDialogReturnFocus.isConnected) {
        authorDialogReturnFocus.focus();
      }
      authorDialogReturnFocus = null;
    });
    els.authorDialog.addEventListener('keydown', (event) => {
      if (event.key === 'Escape' && typeof els.authorDialog.showModal !== 'function') {
        event.preventDefault();
        closeAuthorDialog();
      }
    });
  }

  env.document.addEventListener('visibilitychange', () => {
    if (env.document.hidden) {
      notesPanel.setForeground(false);
      shortVideos.pause();
      socialChat?.setForeground(false);
    } else {
      void bootstrapConfig().then(() => {
        if (!env.document.hidden) {
          notesPanel.setForeground(true);
          socialChat?.setForeground(true);
          checkNotifications();
        }
      });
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
