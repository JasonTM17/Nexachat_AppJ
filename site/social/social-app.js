import { initPreferences } from './preferences.js';
import { initAppearance } from './appearance.js';
import { bindReactionTray, dismissReactions, reactionName } from './reaction-tray.js';
import { createSocialClient, fetchSocialConfig, SocialApiError, SocialSessionError } from './social-client.js';
import { initHome } from './home.js';
import { initSocialNotes } from './social-notes.js';
import { initShortVideos, shortVideo } from './social-short-videos.js';
import { authRetryAfterSeconds, initSocialAuth } from './social-auth.js';
import { initSocialAccount } from './social-account.js';
import { initSocialChat } from './social-chat.js';
import { officialDownloadUrl, resolveUpdateNotice, snoozeUpdateNotice } from './social-update.js';
import { createFeedMedia, displayName, postImageList, avatarPaletteIndex } from './feed/media.js';
import { createComments } from './feed/comments.js';
import { createPostReactions } from './feed/reactions.js';
import { createComposer } from './feed/composer.js';
import { createActivity } from './feed/activity.js';

export { avatarPaletteIndex };

const THEME_KEY = 'social.theme.v2';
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
    disclosure: 'Mọi tài khoản NexaChat đều có thể xem bài viết. Bài viết không được mã hóa đầu cuối.',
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
    activityFollowed: '{name} đã bắt đầu theo dõi bạn',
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
    wallpaperSampleIn: 'Cà phê nhé?',
    wallpaperSampleOut: 'Hẹn 9 giờ!',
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
    disclosure: 'Every NexaChat account can see your post. Posts are not end-to-end encrypted.',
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
    activityFollowed: '{name} started following you',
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
    wallpaperSampleIn: 'Coffee?',
    wallpaperSampleOut: 'See you at 9!',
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

let client = null;
let notesPanel = null;
let shortVideos = null;
let socialAuth = null;
let socialAccount = null;
let appearance = null;
let preferences = null;
let socialChat = null;
let home = null;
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
let pendingHashPostSeq = 0;
let media;
let composer;
let activity;
let comments;
let reactions;

let cardStatuses = new Map();
let editingPosts = new Map();
let openMoreMenus = new Set();
let feedMediaFilter = 'all';

let activityTimer = null;

let reportTarget = null;
let reportReturnFocus = null;
let authorDialogReturnFocus = null;
let authorDialogProfile = null;
let authorDialogSeq = 0;
let authorRequest;

function authorRequestSignal() {
  const signals = [authorRequest?.signal, globalThis.AbortSignal?.timeout?.(12000)].filter(Boolean);
  return globalThis.AbortSignal?.any?.(signals) ?? signals[0];
}
let authorFollowCache = new Map();
let authorNavStack = [];
let authorDialogViewMode = 'main';
let authorProfileTab = 'posts';
let authorContentItems = [];
let authorContentNextCursor = null;
let authorContentSeq = 0;
let authorContentLoading = false;
let authorContentFailed = false;
let authorConnectionsItems = [];
let authorConnectionsNextCursor = null;
let authorConnectionsSeq = 0;
let authorConnectionsListGen = 0;
let authorConnectionsInFlight = new Set();
let authorConnectionsLoading = false;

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

function checkNotifications() {
  void home?.refresh();
  // Refresh relative times locally, including after a background tab resumes.
  if (!env.document.hidden && activeWorkspaceView === 'chat') socialChat?.refreshTimes?.();
  if (!env.document.hidden) activity.poll();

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
  home?.setViewer(member ? account : null, !isChat);
  if (els.workspaceStream) els.workspaceStream.hidden = !member || isChat;
  if (els.feedPanel) els.feedPanel.hidden = !member || isChat;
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
    card.scrollIntoView({ behavior: 'smooth', block: 'center' });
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

// This is a display budget, not a network timeout. Aborting a cookie rotation
// could strand the browser with an already consumed refresh token.
const RESTORE_DISPLAY_BUDGET_MS = 1200;

async function restoreOnStartup() {
  const owner = client;
  const timer = setTimeout(() => {
    if (owner !== client || surfaceState !== 'loading' || !featureConfig?.webEnabled || account) return;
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
  client.discardRestore();
  if (els.loginStatus.dataset.statusKey === 'restoringSession') setStatus(els.loginStatus, '');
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
    if (account) return;
    if (restored?.user) {
      surfaceState = 'enabled';
      await completeSignIn(restored, { justRegistered: false });
      return;
    }
    if (surfaceState === 'enabled') return;
  } else if (!config?.webEnabled) {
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
    if (authorDialogProfile?.userId && authorProfileTab === 'shorts') {
      void loadAuthorProfileContent(authorDialogProfile.userId, 'posts', true);
    }
  } else if (account && config?.shortVideosVisible === true && wasPaused) {
    void loadFeed(true);
  }
  applyLanguage();
}

function applyLanguage() {
  dismissReactions(env.document);
  env.document.documentElement.lang = lang;
  notesPanel.setLanguage(lang);
  shortVideos.setLanguage(lang);
  socialAuth?.applyLanguage(lang);
  socialAccount?.applyLanguage(lang);
  appearance?.translate(lang);
  preferences?.translate(lang);
  updateChatUnreadChrome(chatUnreadCount);
  applyVideoGate();
  for (const node of env.document.querySelectorAll('[data-i18n]')) {
    node.textContent = t(node.dataset.i18n);
  }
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
  if (els.authorDialogClose) {
    els.authorDialogClose.setAttribute('aria-label', t('closeModal'));
  }
  els.authorProfileTabs?.setAttribute('aria-label', t('profileTabsLabel'));
  if (authorDialogProfile) {
    renderAuthorProfileChrome();
    renderAuthorContent();
    if (authorDialogViewMode !== 'main') renderAuthorConnections();
  }
  updateThemeToggleUi();
  composer.updatePostCounter();
  updateReportDetailsCounter();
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

// The app knows which surfaces are still visible. The media controller
// manages the authenticated resources they need and revokes all others.
function pruneMedia() {
  const avatarPaths = [
    account?.avatarUrl, authorDialogProfile?.avatarUrl,
    ...reactions.avatarPaths(), ...(socialChat?.getActiveAvatarPaths?.() || []),
  ];
  for (const friend of home?.people() || []) avatarPaths.push(friend.avatarUrl);
  for (const person of authorConnectionsItems) avatarPaths.push(person?.avatarUrl);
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
  appearance?.setViewer(user?.id ?? user?.userId);
  preferences?.setSignedIn(true);
  socialAccount?.setSignedIn(user, options);
  socialChat?.setSignedIn(user);
  els.refreshButton.hidden = false;
  updateUserIdentityChrome();
  els.loginIdentifier.value = '';
  clearLoginPassword();
  setStatus(els.loginStatus, '');
  setStatus(els.feedStatus, '');
  applyLanguage();
  void activity.refresh();
  activityTimer = env.window?.setInterval?.(checkNotifications, 30000);
  if (pendingHashChat?.open) {
    const convId = pendingHashChat.conversationId || null;
    pendingHashChat = null;
    socialChat?.setActiveView('chat', { initialConversationId: convId });
  }
}

function clearSocialState() {
  home?.setViewer(null);
  dismissReactions(env.document);
  reactions.clear();

  uiEpoch += 1;
  account = null;
  activeWorkspaceView = 'feed';
  pendingHashChat = null;
  preferences?.setSignedIn(false);
  appearance?.setViewer(null);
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
  pendingHashPostSeq += 1;
  comments.clear();

  cardStatuses = new Map();
  editingPosts = new Map();
  openMoreMenus = new Set();
  feedMediaFilter = 'all';
  authorFollowCache.clear();
  authorNavStack = [];
  env.window?.clearInterval?.(activityTimer);
  activityTimer = null;
  activity.clear();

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
  els.composerDetails.open = false;

  els.refreshButton.disabled = false;
  els.loadMoreButton.disabled = false;
  setStatus(els.feedStatus, '');
  setStatus(els.composerStatus, '');
  closeReport();

  closeAuthorDialog();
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

async function loadFeed(reset) {
  if (!account) {
    return;
  }
  if (!reset && feedLoading) {
    return;
  }
  const epoch = uiEpoch;
  const seq = ++feedRequestSeq;
  reactions.clearRefresh();
  const countSequence = comments.nextSequence();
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
      comments.acceptCommentCount(post, countSequence);
      reactions.restoreDuringRefresh(post);
    }
    posts = reset ? items : posts.concat(items);
    nextCursor = page.nextCursor || null;
    pruneMedia();
    reconcileFeed();
    setStatus(els.feedStatus, visiblePostsStatusKey(), !visiblePostsCount());
    if (reset) {
      void resolvePendingHashPost();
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
      reactions.clearRefresh();
      els.refreshButton.disabled = false;
      els.loadMoreButton.disabled = false;
      els.loadMoreButton.hidden = !nextCursor;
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
    socialChat?.setActiveView('feed');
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
        openReport('POST', article._post.id, undefined, undefined, triggerFocus);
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
  const date = value ? new Date(value) : null;
  if (!date || Number.isNaN(date.valueOf())) {
    return '';
  }
  return new Intl.DateTimeFormat(t('locale'), { dateStyle: 'medium', timeStyle: 'short' }).format(date);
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

function setAuthorActionButtonLabel(button, labelText) {
  if (!button) return;
  const span = button.querySelector?.('.author-action-label');
  if (span) {
    span.textContent = labelText;
  } else {
    button.textContent = labelText;
  }
}

function setAuthorActionIcon(button, pathD) {
  const path = button?.querySelector?.('path');
  if (path && typeof path.setAttribute === 'function') {
    path.setAttribute('d', pathD);
  }
}

const PERSON_ADD_ICON_D = 'M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2M9 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM19 8v6M22 11h-6';
const PERSON_CHECK_ICON_D = 'M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2M9 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM16 11l2 2 4-4';
const PERSON_CLOCK_ICON_D = 'M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2M9 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM19 8v3l2 1.5';

function setAuthorDialogView(mode) {
  authorDialogViewMode = mode;
  if (els.authorProfileMainView) els.authorProfileMainView.hidden = mode !== 'main';
  if (els.authorConnectionsView) els.authorConnectionsView.hidden = mode === 'main';
  if (els.authorDialogBack) {
    const nextHidden = mode === 'main' && authorNavStack.length === 0;
    const losingFocus = nextHidden && !els.authorDialogBack.hidden
      && env.document?.activeElement === els.authorDialogBack;
    els.authorDialogBack.hidden = nextHidden;
    if (losingFocus) {
      const target = els.authorStatFollowersBtn && !els.authorStatFollowersBtn.hidden
        ? els.authorStatFollowersBtn
        : els.authorDialogClose;
      target?.focus?.();
    }
  }
  if (els.authorDialogBarTitle) {
    els.authorDialogBarTitle.textContent = mode === 'followers'
      ? t('followersLabel')
      : mode === 'following'
        ? t('followingLabel')
        : (authorDialogProfile ? displayName(authorDialogProfile) : t('authorPageTitle'));
  }
}

function renderAuthorProfileChrome() {
  const profile = authorDialogProfile;
  if (!profile) return;
  appearance?.setCover('author-cover', profile.coverUrl);
  const targetUserId = profile.userId;
  const isSelf = !targetUserId || targetUserId === account?.id || profile.friendshipStatus === 'SELF';
  const name = displayName(profile);
  const count = Number(profile.postCount || 0);
  els.authorDialogTitle.textContent = name;
  els.authorDialogCount.textContent = count === 1
    ? t('authorPostCountOne')
    : t('authorPostCount', { count });
  if (els.authorStatFollowersValue) {
    els.authorStatFollowersValue.textContent = String(Number(profile.followerCount ?? 0));
  }
  if (els.authorStatFollowingValue) {
    els.authorStatFollowingValue.textContent = String(Number(profile.followingCount ?? 0));
  }
  if (els.authorStatFollowersBtn) els.authorStatFollowersBtn.hidden = false;
  if (els.authorStatFollowingBtn) els.authorStatFollowingBtn.hidden = false;
  if (els.authorDialogBio) {
    const bio = typeof profile.bio === 'string' ? profile.bio.trim() : '';
    els.authorDialogBio.textContent = bio;
    els.authorDialogBio.hidden = !bio;
  }
  if (els.authorDialogRelationBadge) {
    const friendState = profile.friendshipStatus || 'NONE';
    const badgeText = !isSelf && friendState === 'FRIENDS'
      ? t('friendFriends')
      : (!isSelf && profile.followedBy ? t('friendFollowsYou') : '');
    els.authorDialogRelationBadge.textContent = badgeText;
    els.authorDialogRelationBadge.hidden = !badgeText;
  }
  if (els.authorDialogFollow) {
    const following = Boolean(profile.following);
    els.authorDialogFollow.hidden = isSelf;
    els.authorDialogFollow.disabled = false;
    setAuthorActionButtonLabel(els.authorDialogFollow, following ? t('followingLabelBtn') : t('followBtn'));
    setAuthorActionIcon(els.authorDialogFollow, following ? PERSON_CHECK_ICON_D : PERSON_ADD_ICON_D);
    els.authorDialogFollow.setAttribute('aria-pressed', String(following));
    els.authorDialogFollow.classList?.toggle('button-primary', !following);
    els.authorDialogFollow.classList?.toggle('button-secondary', following);
  }
  if (els.authorDialogFriend) {
    const friendState = profile.friendshipStatus || 'NONE';
    els.authorDialogFriend.hidden = isSelf;
    els.authorDialogFriend.disabled = friendState === 'FRIENDS';
    setAuthorActionButtonLabel(els.authorDialogFriend, friendState === 'OUTGOING_PENDING'
      ? t('friendSentCancel')
      : friendState === 'INCOMING_PENDING'
        ? t('friendAccept')
        : friendState === 'FRIENDS'
          ? t('friendFriends')
          : t('friendAdd'));
    setAuthorActionIcon(
      els.authorDialogFriend,
      friendState === 'FRIENDS' ? PERSON_CHECK_ICON_D
        : friendState === 'OUTGOING_PENDING' ? PERSON_CLOCK_ICON_D
          : PERSON_ADD_ICON_D,
    );
    els.authorDialogFriend.classList?.toggle('button-primary', friendState === 'INCOMING_PENDING');
    els.authorDialogFriend.classList?.toggle('button-secondary', friendState !== 'INCOMING_PENDING');
    if (els.authorDialogFriendDecline) {
      els.authorDialogFriendDecline.hidden = isSelf || friendState !== 'INCOMING_PENDING';
      els.authorDialogFriendDecline.disabled = false;
    }
  }
  if (els.authorDialogMessage) {
    els.authorDialogMessage.hidden = isSelf;
  }
  els.authorDialogFilter.hidden = false;
  const shortsEnabled = authorProfileShortsEnabled();
  if (!shortsEnabled && authorProfileTab === 'shorts') {
    authorProfileTab = 'posts';
  }
  if (els.authorProfileTabs) {
    els.authorProfileTabs.hidden = !shortsEnabled;
    els.authorProfileTabs.setAttribute('aria-label', t('profileTabsLabel'));
  }
  if (els.authorTabPosts) {
    const active = authorProfileTab === 'posts';
    els.authorTabPosts.classList?.toggle('is-active', active);
    els.authorTabPosts.setAttribute('aria-selected', String(active));
    els.authorTabPosts.tabIndex = active ? 0 : -1;
  }
  if (els.authorTabShorts) {
    const active = shortsEnabled && authorProfileTab === 'shorts';
    els.authorTabShorts.hidden = !shortsEnabled;
    els.authorTabShorts.classList?.toggle('is-active', active);
    els.authorTabShorts.setAttribute('aria-selected', String(active));
    els.authorTabShorts.tabIndex = active ? 0 : -1;
  }
  setAuthorDialogView(authorDialogViewMode);
}

function authorProfileShortsEnabled() {
  return !featureConfig || featureConfig.shortVideosVisible !== false;
}

function containsNode(container, node) {
  if (!container || !node) return false;
  if (typeof container.contains === 'function') return container.contains(node);
  const stack = [...(container.children || [])];
  while (stack.length) {
    const cur = stack.pop();
    if (cur === node) return true;
    if (cur?.children?.length) stack.push(...cur.children);
  }
  return false;
}

function isDomNodeConnected(node) {
  if (!node) return false;
  if (typeof node.isConnected === 'boolean') return node.isConnected;
  return node.parentElement !== null;
}

function resolveAuthorDialogReturnFocusTarget() {
  const shortsDialog = env.document?.getElementById?.('shorts-dialog');
  if (
    authorDialogReturnFocus
    && typeof authorDialogReturnFocus.focus === 'function'
    && isDomNodeConnected(authorDialogReturnFocus)
    && !containsNode(els.authorDialog, authorDialogReturnFocus)
    && !(shortsDialog && containsNode(shortsDialog, authorDialogReturnFocus))
  ) {
    return authorDialogReturnFocus;
  }
  if (els.navTabShorts && !els.navTabShorts.hidden && isDomNodeConnected(els.navTabShorts)) {
    return els.navTabShorts;
  }
  if (els.navTabFeed && !els.navTabFeed.hidden && isDomNodeConnected(els.navTabFeed)) {
    return els.navTabFeed;
  }
  return env.document?.getElementById?.('shorts-entry') || undefined;
}

function renderAuthorContent() {
  if (!els.authorProfilePosts || !els.authorProfileShorts) return;
  const shortsEnabled = authorProfileShortsEnabled();
  const isShorts = shortsEnabled && authorProfileTab === 'shorts';
  const visibleItems = shortsEnabled
    ? authorContentItems
    : authorContentItems.filter((post) => !shortVideo(post));
  els.authorProfilePosts.hidden = isShorts;
  els.authorProfileShorts.hidden = !isShorts;
  if (isShorts) {
    els.authorProfilePosts.replaceChildren();
    const tiles = [];
    for (const post of visibleItems) {
      const tile = el('button', 'author-short-tile');
      tile.type = 'button';
      const durMs = Number(post.video?.durationMs || 0);
      const secs = durMs > 0 ? Math.max(1, Math.round(durMs / 1000)) : 0;
      const badgeText = secs ? `${Math.floor(secs / 60)}:${String(secs % 60).padStart(2, '0')}` : t('profileTabShorts');
      tile.append(el('span', 'author-short-tile-badge', badgeText));
      const playChip = el('span', 'author-short-tile-play');
      playChip.setAttribute('aria-hidden', 'true');
      const playIcon = createSvgIcon('M8 5.14v13.72a1 1 0 0 0 1.52.85l10.6-6.86a1 1 0 0 0 0-1.7L9.52 4.29A1 1 0 0 0 8 5.14Z', 'author-short-play-icon');
      if (playIcon) playChip.append(playIcon);
      else playChip.textContent = '▶';
      tile.append(playChip);
      tile.append(el('span', 'author-short-tile-caption', post.body || displayName(post.author)));
      tile.addEventListener('click', () => {
        if (!authorProfileShortsEnabled()) return;
        const returnFocusTarget = resolveAuthorDialogReturnFocusTarget();
        closeAuthorDialog();
        shortVideos?.openPost?.(post.id, returnFocusTarget);
      });
      tiles.push(tile);
    }
    els.authorProfileShorts.replaceChildren(...tiles);
  } else {
    els.authorProfileShorts.replaceChildren();
    const cards = [];
    for (const post of visibleItems) {
      const itemBtn = el('button', 'author-post-card');
      itemBtn.type = 'button';
      const head = el('div', 'author-post-card-head');
      const kindBadge = el('span', 'author-post-type-chip');
      let typeLabel = t('profilePostBadge');
      let typeIconPath = 'M4 6h16v2H4zm0 5h16v2H4zm0 5h10v2H4z';
      if (shortVideo(post)) {
        typeLabel = t('profileTabShorts');
        typeIconPath = 'M17 10.5V7c0-.55-.45-1-1-1H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.55 0 1-.45 1-1v-3.5l4 4v-11l-4 4z';
      } else if (post.video?.url) {
        typeLabel = t('filterVideos');
        typeIconPath = 'M17 10.5V7c0-.55-.45-1-1-1H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.55 0 1-.45 1-1v-3.5l4 4v-11l-4 4z';
      } else if (postImageList(post).length) {
        typeLabel = t('filterPhotos');
        typeIconPath = 'M21 19V5c0-1.1-.9-2-2-2H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2zM8.5 13.5l2.5 3.01L14.5 12l4.5 6H5l3.5-4.5z';
      }
      const kindIcon = createSvgIcon(typeIconPath, 'author-post-chip-icon');
      if (kindIcon) kindBadge.append(kindIcon);
      kindBadge.append(el('span', '', typeLabel));
      head.append(kindBadge, el('span', 'author-post-card-time', formatTime(post.createdAt)));
      itemBtn.append(head);
      if (post.body) {
        itemBtn.append(el('p', 'author-post-card-body', post.body));
      }
      const totalReactions = Array.isArray(post.reactions)
        ? post.reactions.reduce((sum, r) => sum + Number(r.count || 0), 0)
        : 0;
      const commentCount = Number(post.commentCount || 0);
      const foot = el('div', 'author-post-card-foot');
      const likeChip = el('span', 'author-post-metric');
      likeChip.setAttribute('aria-label', t('postLikesCount', { count: totalReactions }));
      const heartSvg = createSvgIcon('M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z', 'author-post-metric-icon');
      if (heartSvg) likeChip.append(heartSvg);
      likeChip.append(el('span', '', String(totalReactions)));
      const commentChip = el('span', 'author-post-metric');
      commentChip.setAttribute('aria-label', t('postCommentsCount', { count: commentCount }));
      const commentSvg = createSvgIcon('M21 6h-2v9H6v2c0 .55.45 1 1 1h11l4 4V7c0-.55-.45-1-1-1zm-4 6V3c0-.55-.45-1-1-1H3c-.55 0-1 .45-1 1v14l4-4h10c.55 0 1-.45 1-1z', 'author-post-metric-icon');
      if (commentSvg) commentChip.append(commentSvg);
      commentChip.append(el('span', '', String(commentCount)));
      foot.append(likeChip, commentChip);
      itemBtn.append(foot);
      itemBtn.addEventListener('click', () => {
        if (authorProfileShortsEnabled() && shortVideo(post) && shortVideos?.openPost) {
          const returnFocusTarget = resolveAuthorDialogReturnFocusTarget();
          closeAuthorDialog();
          shortVideos.openPost(post.id, returnFocusTarget);
        } else {
          closeAuthorDialog();
          shortVideos?.clear?.(false);
          void openShortVideoPost(post.id);
        }
      });
      cards.push(itemBtn);
    }
    els.authorProfilePosts.replaceChildren(...cards);
  }
  if (els.authorProfileContentStatus) {
    if (authorContentLoading) {
      setStatus(els.authorProfileContentStatus, 'loading', true);
    } else if (authorContentFailed) {
      setStatus(els.authorProfileContentStatus, 'profileContentError');
    } else if (!visibleItems.length) {
      setStatus(els.authorProfileContentStatus, isShorts ? 'profileShortsEmpty' : 'profilePostsEmpty', true);
    } else {
      setStatus(els.authorProfileContentStatus, '');
    }
  }
  if (els.authorProfileMore) {
    els.authorProfileMore.textContent = t(authorContentFailed ? 'retry' : 'loadMore');
    els.authorProfileMore.hidden = (!authorContentFailed && !authorContentNextCursor) || authorContentLoading;
    els.authorProfileMore.disabled = authorContentLoading;
  }
}

function fetchAuthorPage(authorId, tab, cursor) {
  const params = new URLSearchParams({ limit: '12', authorId });
  if (tab === 'shorts') params.set('media', 'SHORT_VIDEO');
  if (cursor) params.set('cursor', cursor);
  return client.request(`/posts?${params.toString()}`, { signal: authorRequestSignal() });
}

async function loadAuthorProfileContent(authorId, tab, reset = true, initialPage = null) {
  if (!authorId || !account || !els.authorProfilePosts) return;
  const targetTab = (tab === 'shorts' && authorProfileShortsEnabled()) ? 'shorts' : 'posts';
  const epoch = uiEpoch;
  const dlgSeq = authorDialogSeq;
  const cSeq = ++authorContentSeq;
  authorProfileTab = targetTab;
  if (reset) {
    authorContentItems = [];
    authorContentNextCursor = null;
  }
  authorContentFailed = false;
  authorContentLoading = true;
  renderAuthorProfileChrome();
  renderAuthorContent();
  try {
    const page = await (initialPage || fetchAuthorPage(authorId, targetTab, authorContentNextCursor));
    if (epoch !== uiEpoch || dlgSeq !== authorDialogSeq || cSeq !== authorContentSeq || !account) return;
    const incoming = Array.isArray(page?.items) ? page.items : [];
    authorContentItems = reset
      ? incoming
      : authorContentItems.concat(incoming.filter((p) => p?.id && !authorContentItems.some((c) => c.id === p.id)));
    authorContentNextCursor = page?.nextCursor || null;
  } catch (error) {
    if (epoch !== uiEpoch || dlgSeq !== authorDialogSeq || cSeq !== authorContentSeq) return;
    if (error instanceof SocialSessionError) {
      closeAuthorDialog();
      expireSession();
      return;
    }
    authorContentLoading = false;
    authorContentFailed = true;
    renderAuthorContent();
    return;
  }
  authorContentLoading = false;
  renderAuthorContent();
}

function renderAuthorConnections() {
  if (!els.authorConnectionsList) return;
  const activeEl = env.document?.activeElement;
  const focusedFollowUserId = activeEl?.dataset?.followUserId && containsNode(els.authorConnectionsList, activeEl)
    ? activeEl.dataset.followUserId
    : null;
  let focusRestoreTarget = null;
  const rows = [];
  for (const person of authorConnectionsItems) {
    const row = el('div', 'author-connection-row');
    const mainBtn = el('button', 'author-connection-main');
    mainBtn.type = 'button';
    mainBtn.append(media.createAvatarNode(person, 'avatar-sm'));
    const meta = el('div', 'author-connection-meta');
    meta.append(el('strong', '', displayName(person)));
    if (person.bio) meta.append(el('span', '', person.bio));
    mainBtn.append(meta);
    mainBtn.addEventListener('click', () => {
      if (!person.userId) return;
      void openAuthorProfile(person.userId, displayName(person), mainBtn, { pushHistory: true });
    });
    row.append(mainBtn);
    if (person.userId && account?.id && person.userId !== account.id) {
      const busy = authorConnectionsInFlight.has(person.userId);
      const followBtn = el('button', `button ${person.following ? 'button-secondary' : 'button-primary'} author-connection-follow`);
      followBtn.type = 'button';
      followBtn.disabled = false;
      followBtn.dataset.followUserId = person.userId;
      followBtn.setAttribute('aria-busy', String(busy));
      followBtn.setAttribute('aria-pressed', String(Boolean(person.following)));
      followBtn.textContent = person.following ? t('followingLabelBtn') : t('followBtn');
      if (focusedFollowUserId && focusedFollowUserId === person.userId) {
        focusRestoreTarget = followBtn;
      }
      followBtn.addEventListener('click', () => {
        if (authorConnectionsInFlight.has(person.userId)) return;
        void (async () => {
          const epoch = uiEpoch;
          const dlgSeq = authorDialogSeq;
          const listGen = authorConnectionsListGen;
          const wasFollowing = Boolean(person.following);
          const next = !wasFollowing;
          authorConnectionsInFlight.add(person.userId);
          followBtn.setAttribute('aria-busy', 'true');
          setStatus(els.authorConnectionsStatus, '');
          try {
            const res = next
              ? await client.followAuthor(person.userId)
              : await client.unfollowAuthor(person.userId);
            if (epoch !== uiEpoch || dlgSeq !== authorDialogSeq || listGen !== authorConnectionsListGen || !account) return;
            const confirmed = typeof res?.following === 'boolean' ? res.following : next;
            person.following = confirmed;
            authorFollowCache.set(person.userId, confirmed);
            shortVideos?.syncAuthorFollow?.(person.userId, confirmed);
            if (wasFollowing !== confirmed && authorDialogProfile?.userId === account.id
                && typeof authorDialogProfile.followingCount === 'number') {
              authorDialogProfile.followingCount = Math.max(0, authorDialogProfile.followingCount + (confirmed ? 1 : -1));
              renderAuthorProfileChrome();
            }
            if (feedMediaFilter === 'following') void loadFeed(true);
            renderAuthorConnections();
          } catch (error) {
            if (epoch !== uiEpoch || dlgSeq !== authorDialogSeq || listGen !== authorConnectionsListGen) return;
            if (error instanceof SocialSessionError) {
              closeAuthorDialog();
              expireSession();
              return;
            }
            setStatus(els.authorConnectionsStatus, 'followActionFailed');
            renderAuthorConnections();
          } finally {
            if (listGen === authorConnectionsListGen) {
              authorConnectionsInFlight.delete(person.userId);
              if (epoch === uiEpoch && dlgSeq === authorDialogSeq && account) {
                renderAuthorConnections();
              }
            }
          }
        })();
      });
      row.append(followBtn);
    }
    rows.push(row);
  }
  els.authorConnectionsList.replaceChildren(...rows);
  if (focusRestoreTarget && isDomNodeConnected(focusRestoreTarget)) {
    focusRestoreTarget.focus?.();
  }
  if (els.authorConnectionsStatus) {
    if (authorConnectionsLoading) {
      setStatus(els.authorConnectionsStatus, 'loading', true);
    } else if (!authorConnectionsItems.length) {
      setStatus(els.authorConnectionsStatus,
        authorDialogViewMode === 'following' ? 'followingEmpty' : 'followersEmpty', true);
    } else {
      setStatus(els.authorConnectionsStatus, '');
    }
  }
  if (els.authorConnectionsMore) {
    els.authorConnectionsMore.hidden = !authorConnectionsNextCursor || authorConnectionsLoading;
    els.authorConnectionsMore.disabled = authorConnectionsLoading;
  }
}

async function loadAuthorConnections(kind, reset = true) {
  const targetUserId = authorDialogProfile?.userId;
  if (!targetUserId || !account || !els.authorConnectionsList) return;
  const epoch = uiEpoch;
  const dlgSeq = authorDialogSeq;
  const cSeq = ++authorConnectionsSeq;
  setAuthorDialogView(kind);
  if (reset) {
    authorConnectionsListGen += 1;
    authorConnectionsInFlight.clear();
    authorConnectionsItems = [];
    authorConnectionsNextCursor = null;
  }
  authorConnectionsLoading = true;
  renderAuthorConnections();
  try {
    const cursor = reset ? null : authorConnectionsNextCursor;
    const page = kind === 'following'
      ? await client.listAuthorFollowing(targetUserId, cursor)
      : await client.listAuthorFollowers(targetUserId, cursor);
    if (epoch !== uiEpoch || dlgSeq !== authorDialogSeq || cSeq !== authorConnectionsSeq || !account) return;
    const incoming = Array.isArray(page?.items) ? page.items : [];
    authorConnectionsItems = reset
      ? incoming
      : authorConnectionsItems.concat(incoming.filter((p) => p?.userId && !authorConnectionsItems.some((c) => c.userId === p.userId)));
    authorConnectionsNextCursor = page?.nextCursor || null;
  } catch (error) {
    if (epoch !== uiEpoch || dlgSeq !== authorDialogSeq || cSeq !== authorConnectionsSeq) return;
    if (error instanceof SocialSessionError) {
      closeAuthorDialog();
      expireSession();
      return;
    }
    authorConnectionsLoading = false;
    setStatus(els.authorConnectionsStatus, 'connectionsError');
    if (els.authorConnectionsMore) els.authorConnectionsMore.hidden = true;
    return;
  }
  authorConnectionsLoading = false;
  renderAuthorConnections();
}

async function toggleAuthorDialogFollow() {
  const profile = authorDialogProfile;
  const targetUserId = profile?.userId;
  if (!profile || !targetUserId || !account || targetUserId === account.id) return;
  const epoch = uiEpoch;
  const seq = authorDialogSeq;
  const nextFollow = !Boolean(profile.following);
  if (els.authorDialogFollow) els.authorDialogFollow.disabled = true;
  setStatus(els.authorDialogStatus, '');
  try {
    const res = nextFollow
      ? await client.followAuthor(targetUserId)
      : await client.unfollowAuthor(targetUserId);
    if (epoch !== uiEpoch || seq !== authorDialogSeq || !account) return;
    profile.following = typeof res?.following === 'boolean' ? res.following : nextFollow;
    if (typeof res?.followerCount === 'number') profile.followerCount = res.followerCount;
    if (typeof res?.followingCount === 'number') profile.followingCount = res.followingCount;
    authorFollowCache.set(targetUserId, Boolean(profile.following));
    shortVideos?.syncAuthorFollow?.(targetUserId, Boolean(profile.following));
    renderAuthorProfileChrome();
    if (feedMediaFilter === 'following') void loadFeed(true);
  } catch (error) {
    if (epoch !== uiEpoch || seq !== authorDialogSeq) return;
    if (error instanceof SocialSessionError) {
      closeAuthorDialog();
      expireSession();
      return;
    }
    if (els.authorDialogFollow) els.authorDialogFollow.disabled = false;
    setStatus(els.authorDialogStatus, 'followActionFailed');
  }
}

async function performAuthorFriendAction(action, nextStatus) {
  const profile = authorDialogProfile;
  const targetUserId = profile?.userId;
  if (!profile || !targetUserId || !account || targetUserId === account.id) return;
  const epoch = uiEpoch;
  const seq = authorDialogSeq;
  if (els.authorDialogFriend) els.authorDialogFriend.disabled = true;
  if (els.authorDialogFriendDecline) els.authorDialogFriendDecline.disabled = true;
  setStatus(els.authorDialogStatus, '');
  try {
    await client.changeFriendship(targetUserId, action);
    if (epoch !== uiEpoch || seq !== authorDialogSeq || !account) return;
    profile.friendshipStatus = nextStatus;
    renderAuthorProfileChrome();
    home?.membershipChanged();
    void activity?.refresh?.();
  } catch (error) {
    if (epoch !== uiEpoch || seq !== authorDialogSeq) return;
    if (error instanceof SocialSessionError) {
      closeAuthorDialog();
      expireSession();
      return;
    }
    renderAuthorProfileChrome();
    setStatus(els.authorDialogStatus, 'friendActionFailed');
  }
}

function resetAuthorDialogControls(fallbackName) {
  appearance?.setCover('author-cover', null);
  els.authorDialogAvatar.replaceChildren(media.createAvatarNode({ displayName: fallbackName }, 'avatar-lg'));
  els.authorDialogTitle.textContent = fallbackName;
  els.authorDialogCount.textContent = t('loading');
  if (els.authorDialogBio) {
    els.authorDialogBio.textContent = '';
    els.authorDialogBio.hidden = true;
  }
  if (els.authorDialogRelationBadge) {
    els.authorDialogRelationBadge.textContent = '';
    els.authorDialogRelationBadge.hidden = true;
  }
  if (els.authorStatFollowersBtn) els.authorStatFollowersBtn.hidden = true;
  if (els.authorStatFollowingBtn) els.authorStatFollowingBtn.hidden = true;
  if (els.authorDialogFollow) els.authorDialogFollow.hidden = true;
  if (els.authorDialogFriend) els.authorDialogFriend.hidden = true;
  if (els.authorDialogFriendDecline) els.authorDialogFriendDecline.hidden = true;
  els.authorDialogFilter.hidden = true;
  if (els.authorDialogMessage) els.authorDialogMessage.hidden = true;
  if (els.authorProfileTabs) els.authorProfileTabs.hidden = true;
  if (els.authorProfilePosts) els.authorProfilePosts.replaceChildren();
  if (els.authorProfileShorts) els.authorProfileShorts.replaceChildren();
  if (els.authorProfileContentStatus) setStatus(els.authorProfileContentStatus, '');
  if (els.authorProfileMore) els.authorProfileMore.hidden = true;
  if (els.authorConnectionsList) els.authorConnectionsList.replaceChildren();
  if (els.authorConnectionsMore) els.authorConnectionsMore.hidden = true;
  authorContentItems = [];
  authorContentNextCursor = null;
  authorContentLoading = false;
  authorContentFailed = false;
  authorConnectionsListGen += 1;
  authorConnectionsInFlight.clear();
  authorConnectionsItems = [];
  authorConnectionsNextCursor = null;
  authorConnectionsLoading = false;
  setAuthorDialogView('main');
  setStatus(els.authorDialogStatus, '');
}

async function openAuthorProfile(authorId, fallbackName, triggerEl, options = {}) {
  if (!account || !els.authorDialog) {
    return;
  }
  if (options.pushHistory && authorDialogProfile?.userId && authorDialogProfile.userId !== authorId) {
    authorNavStack.push({
      userId: authorDialogProfile.userId,
      displayName: displayName(authorDialogProfile),
      viewMode: authorDialogViewMode,
      tab: authorProfileTab,
    });
  } else if (!options.popHistory) {
    authorNavStack = [];
    authorDialogReturnFocus = triggerEl && typeof triggerEl.focus === 'function' ? triggerEl : null;
  }
  const epoch = uiEpoch;
  const seq = ++authorDialogSeq;
  authorContentSeq += 1;
  authorConnectionsSeq += 1;
  authorDialogProfile = null;
  authorProfileTab = (options.tab === 'shorts' && authorProfileShortsEnabled()) ? 'shorts' : 'posts';

  authorRequest?.abort();
  authorRequest = new AbortController();
  els.authorDialog.setAttribute('aria-busy', 'true');
  resetAuthorDialogControls(fallbackName);

  if (!els.authorDialog.open && typeof els.authorDialog.showModal === 'function') {
    els.authorDialog.showModal();
  } else {
    els.authorDialog.setAttribute('open', '');
  }
  els.authorDialogClose.focus();

  try {
    const request = client.request(`/authors/${encodeURIComponent(authorId)}`, { signal: authorRequestSignal() });
    // Fetch independently but render nothing until the matching profile is authorized.
    const initialTab = authorProfileTab;
    const initialPage = (!options.viewMode || options.viewMode === 'main') && els.authorProfilePosts
      ? fetchAuthorPage(authorId, initialTab) : null;
    initialPage?.catch(() => {}); // The dialog can be dismissed before this result is consumed.
    const profile = await request;
    if (epoch !== uiEpoch || seq !== authorDialogSeq || !account) {
      return;
    }
    if (!profile || (profile.userId && profile.userId !== authorId)) throw new Error('Invalid profile');
    els.authorDialog.removeAttribute('aria-busy');
    authorDialogProfile = profile;
    if (profile.userId && typeof profile.following === 'boolean') {
      authorFollowCache.set(profile.userId, profile.following);
      shortVideos?.syncAuthorFollow?.(profile.userId, profile.following);
    }
    els.authorDialogAvatar.replaceChildren(media.createAvatarNode(profile, 'avatar-lg'));
    renderAuthorProfileChrome();
    if (options.viewMode && options.viewMode !== 'main') {
      void loadAuthorConnections(options.viewMode, true);
    } else {
      void loadAuthorProfileContent(authorId, authorProfileTab, true,
        initialTab === authorProfileTab ? initialPage : null);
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
    authorRequest?.abort();
    els.authorDialog.removeAttribute('aria-busy');
    els.authorDialogCount.textContent = '';
    setStatus(els.authorDialogStatus, 'authorProfileError');
    const retry = actionButton(t('retry'));
    retry.addEventListener('click', () => {
      if (epoch === uiEpoch && seq === authorDialogSeq) {
        void openAuthorProfile(authorId, fallbackName, triggerEl, { ...options, pushHistory: false, popHistory: true });
      }
    });
    els.authorDialogStatus.append(retry);
  }
}

function resetAuthorDialogSessionState() {
  authorRequest?.abort();
  authorRequest = null;
  els.authorDialog?.removeAttribute('aria-busy');
  authorDialogSeq += 1;
  authorContentSeq += 1;
  authorConnectionsSeq += 1;
  authorConnectionsListGen += 1;
  authorConnectionsInFlight.clear();
  authorConnectionsItems = [];
  authorConnectionsNextCursor = null;
  authorConnectionsLoading = false;
  authorContentItems = [];
  authorContentNextCursor = null;
  authorContentLoading = false;
  authorContentFailed = false;
  authorDialogProfile = null;
  authorNavStack = [];
  els.authorProfilePosts?.replaceChildren();
  els.authorProfileShorts?.replaceChildren();
  els.authorConnectionsList?.replaceChildren();
}

function closeAuthorDialog() {
  resetAuthorDialogSessionState();
  if (els.authorDialog && (els.authorDialog.open || els.authorDialog.hasAttribute('open'))) {
    if (typeof els.authorDialog.close === 'function') {
      els.authorDialog.close();
    } else {
      els.authorDialog.removeAttribute('open');
    }
  }
  if (isDomNodeConnected(authorDialogReturnFocus)) {
    authorDialogReturnFocus.focus();
  }
  authorDialogReturnFocus = null;
}

async function applyAuthorFilter(profile) {
  if (!profile || !profile.userId) {
    return;
  }
  if (activeWorkspaceView === 'chat') {
    socialChat?.setActiveView?.('feed');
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
  closeAuthorDialog();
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
    navProfileAvatar: $('nav-profile-avatar'),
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
  const ui = { el, t, actionButton, setStatus, formatTime, handleError, createSvgIcon };
  const cards = {
    findPost: id => posts.find(item => item.id === id),
    findCardForPost, syncPostCard, setCardStatus, handleCardError,
  };
  media = createFeedMedia({
    client, env, els, session, el, actionButton, createSvgIcon, t,
    hasPost: id => Boolean(cards.findPost(id)),
    onDoubleTap: post => reactions.heartOnPhoto(post),
  });
  comments = createComments({
    language: () => lang,
    client, session, ui, media, cards, confirmAction, openAuthorProfile, openReport,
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
  activity = createActivity({
    client, session, els, el, t, setStatus, createAvatarNode: media.createAvatarNode,
    openPost: openShortVideoPost, openAuthorProfile,
    openFriends: (tab, actorId) => socialChat?.openFriends(tab, actorId),
  });
}

export function initSocialApp(overrides = {}) {
  home?.setViewer(null);
  home = null;
  notesPanel?.setEnabled(false);
  shortVideos?.setEnabled(false);
  socialChat?.clear();
  activeWorkspaceView = 'feed';
  chatUnreadCount = 0;
  pendingHashChat = null;
  pendingRestore = null;
  preferences?.setSignedIn(false);
  // Invalidate callbacks before binding a fresh client to a new document.
  uiEpoch += 1;
  env.window?.clearInterval?.(activityTimer);
  activityTimer = null;
  media?.clear();
  composer?.revokeSelectedPreview();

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
  els = getElements();
  initFeedControllers(overrides);
  notesPanel = initSocialNotes({
    document: env.document,
    window: env.window,
    client,
    url: env.URL,
    makeAvatar: media.createAvatarNode,
    makeId: () => env.crypto.randomUUID(),
    sessionExpired: expireSession,
    socialDisabled: (error) => void handleError(error),
    reportNote: (id, version, onSent) => openReport('NOTE', id, version, onSent),
  });
  shortVideos = initShortVideos({
    document: env.document,
    window: env.window,
    client,
    viewerId: () => account?.id || null,
    createAvatarNode: media.createAvatarNode,
    openAuthorProfile: (authorId, name, triggerEl) => void openAuthorProfile(authorId, name, triggerEl),
    getAuthorFollowState: async (authorId) => {
      if (!authorId || !account) return undefined;
      if (authorFollowCache.has(authorId)) return authorFollowCache.get(authorId);
      const epoch = uiEpoch;
      try {
        const profile = await client.request(`/authors/${encodeURIComponent(authorId)}`);
        if (epoch !== uiEpoch || !account) return undefined;
        const following = Boolean(profile?.following);
        authorFollowCache.set(authorId, following);
        return following;
      } catch {
        return undefined;
      }
    },
    onFollowChanged: (authorId, res) => {
      if (!authorId || typeof res?.following !== 'boolean') return;
      authorFollowCache.set(authorId, res.following);
      if (authorDialogProfile?.userId === authorId) {
        authorDialogProfile.following = res.following;
        if (typeof res.followerCount === 'number') authorDialogProfile.followerCount = res.followerCount;
        renderAuthorProfileChrome();
      }
      if (feedMediaFilter === 'following') void loadFeed(true);
    },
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
    onAuthIntent: discardStartupRestore,
    onSignedIn: (payload, options) => completeSignIn(payload, options),
    onFeatureDisabled: (error, statusEl) => handleError(error, 'signinFailed', statusEl),
    getLoginStatusEl: () => els.loginStatus,
  });
  preferences = initPreferences({ $, client, expireSession });
  appearance = initAppearance({
    $, document: env.document, client, expire: expireSession, updateProfile: patch => socialAccount.updatePhotos(patch),
    openProfile: (id, trigger) => void openAuthorProfile(id, account.displayName, trigger),
  });
  socialAccount = initSocialAccount({
    document: env.document,
    window: env.window,
    client,
    acquireGoogleIdToken: overrides.acquireGoogleIdToken,
    getGoogleWebClientId,
    createAvatarNode: media.createAvatarNode,
    onSessionExpired: expireSession,
    onProfileUpdated: (profileData) => {
      if (account && profileData?.displayName) {
        account = { ...account, displayName: profileData.displayName,
          avatarUrl: profileData.avatarUrl ?? account.avatarUrl };
        if ('coverUrl' in profileData) appearance?.setCover('account-cover', profileData.coverUrl);
        updateUserIdentityChrome();
      }
    },
  });
  socialChat = initSocialChat({
    document: env.document,
    window: env.window,
    client,
    stompFactory: overrides.stompFactory,
    makeAvatar: media.createAvatarNode,
    makeId: () => env.crypto.randomUUID(),
    URLImpl: env.URL,
    FormDataImpl: env.FormData,
    WebSocketImpl: overrides.WebSocket || (env.window && env.window.WebSocket),
    onUnreadChange: updateChatUnreadChrome,
    onReportConversation: (id, onSent, trigger) => openReport('CONVERSATION', id, undefined, onSent, trigger),
    onFriendsChanged: () => {
      void activity.refresh();
      home?.membershipChanged();
    },
    onViewChange: (view) => {
      dismissReactions(env.document);
      activeWorkspaceView = view;
      applyWorkspaceViewChrome();
      if (view === 'feed' && env.window?.location?.hash?.startsWith('#chat')) {
        env.window.location.hash = '#lang-' + lang;
      }
    },
    onSessionExpired: expireSession,
  });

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
  pendingHashPostSeq += 1;
  pendingHashChat = chatTargetFromHash(env.window && env.window.location && env.window.location.hash);

  cardStatuses = new Map();
  editingPosts = new Map();
  openMoreMenus = new Set();
  feedMediaFilter = 'all';
  authorFollowCache.clear();
  authorNavStack = [];
  activity.render();

  if (typeof cancelPendingConfirmDialog === 'function') {
    cancelPendingConfirmDialog();
  }

  reportTarget = null;
  reportReturnFocus = null;
  authorDialogReturnFocus = null;
  authorDialogProfile = null;
  authorDialogSeq = 0;

  surfaceState = 'loading';
  featureConfig = null;
  updateNotice = null;
  configRequest = 0;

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

  home = initHome({
    $, el, doc: env.document, client, avatar: media.createAvatarNode,
    chat: socialChat, profile: trigger => socialAccount?.openDialog(trigger), expireSession,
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
        if (account) {
          void resolvePendingHashPost();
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
      resumeInFlight = null;
      notesPanel.setForeground(false);
      notesPanel.clear();
      shortVideos.clear();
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

  els.refreshButton.addEventListener('click', () => {
    void loadFeed(true);
    void notesPanel.refresh();
    void home?.refresh(true);
    void activity.refresh();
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

  if (els.authorDialog) {
    els.authorDialogClose.addEventListener('click', closeAuthorDialog);
    els.authorDialogBack?.addEventListener('click', () => {
      if (authorDialogViewMode !== 'main') {
        setAuthorDialogView('main');
        if (!authorContentItems.length && !authorContentLoading && authorDialogProfile?.userId) {
          void loadAuthorProfileContent(authorDialogProfile.userId, authorProfileTab, true);
        }
        return;
      }
      const prev = authorNavStack.pop();
      if (prev) {
        void openAuthorProfile(prev.userId, prev.displayName, null, {
          popHistory: true,
          viewMode: prev.viewMode,
          tab: prev.tab,
        });
      }
    });
    els.authorDialogFollow?.addEventListener('click', () => void toggleAuthorDialogFollow());
    els.authorDialogFriend?.addEventListener('click', () => {
      const state = authorDialogProfile?.friendshipStatus || 'NONE';
      if (state === 'NONE') void performAuthorFriendAction('request', 'OUTGOING_PENDING');
      else if (state === 'OUTGOING_PENDING') void performAuthorFriendAction('cancel', 'NONE');
      else if (state === 'INCOMING_PENDING') void performAuthorFriendAction('accept', 'FRIENDS');
    });
    els.authorDialogFriendDecline?.addEventListener('click', () => {
      if (authorDialogProfile?.friendshipStatus === 'INCOMING_PENDING') {
        void performAuthorFriendAction('decline', 'NONE');
      }
    });
    els.authorStatFollowersBtn?.addEventListener('click', () => void loadAuthorConnections('followers', true));
    els.authorStatFollowingBtn?.addEventListener('click', () => void loadAuthorConnections('following', true));
    function switchAuthorProfileTab(tab) {
      if (!authorDialogProfile?.userId) return;
      if (tab === 'shorts' && !authorProfileShortsEnabled()) return;
      void loadAuthorProfileContent(authorDialogProfile.userId, tab, true);
    }
    els.authorTabPosts?.addEventListener('click', () => switchAuthorProfileTab('posts'));
    els.authorTabShorts?.addEventListener('click', () => switchAuthorProfileTab('shorts'));
    els.authorProfileTabs?.addEventListener('keydown', (event) => {
      if (!authorProfileShortsEnabled()) return;
      if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
      event.preventDefault();
      const targetTab = event.key === 'Home'
        ? 'posts'
        : event.key === 'End'
          ? 'shorts'
          : (authorProfileTab === 'posts' ? 'shorts' : 'posts');
      const nextBtn = targetTab === 'shorts' ? els.authorTabShorts : els.authorTabPosts;
      nextBtn?.focus?.();
      switchAuthorProfileTab(targetTab);
    });
    els.authorProfileMore?.addEventListener('click', () => {
      if (!authorDialogProfile?.userId || authorContentLoading) return;
      if (!authorContentFailed && !authorContentNextCursor) return;
      void loadAuthorProfileContent(authorDialogProfile.userId, authorProfileTab, !authorContentNextCursor);
    });
    els.authorConnectionsMore?.addEventListener('click', () => {
      if (authorDialogViewMode !== 'main') void loadAuthorConnections(authorDialogViewMode, false);
    });
    els.authorDialogMessage?.addEventListener('click', () => {
      const targetUserId = authorDialogProfile?.userId;
      closeAuthorDialog();
      shortVideos?.clear?.(false);
      if (targetUserId) {
        void socialChat?.openDirectWithUser(targetUserId);
      }
    });
    els.authorDialogFilter.addEventListener('click', () => void applyAuthorFilter(authorDialogProfile));
    els.authorDialog.addEventListener('cancel', () => {
      resetAuthorDialogSessionState();
    });
    els.authorDialog.addEventListener('close', () => {
      const stillOpen = typeof els.authorDialog.showModal === 'function'
        ? Boolean(els.authorDialog.open)
        : els.authorDialog.hasAttribute('open');
      if (stillOpen) return;
      resetAuthorDialogSessionState();
      if (isDomNodeConnected(authorDialogReturnFocus)) {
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
    notesPanel.setForeground(true);
    socialChat?.setForeground(true);
    checkNotifications();
  }

  env.document.addEventListener('visibilitychange', () => {
    if (env.document.hidden) {
      resumeInFlight = null;
      home?.pause();
      notesPanel.setForeground(false);
      shortVideos.pause();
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
