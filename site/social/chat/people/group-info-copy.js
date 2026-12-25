const UI = {
  title: ['Thông tin nhóm', 'Group info'], edit: ['Sửa', 'Edit'], close: ['Đóng', 'Close'],
  back: ['Quay lại', 'Back'], audio: ['Gọi thoại', 'Audio'], video: ['Video', 'Video'],
  add: ['Thêm', 'Add'], addMember: ['Thêm thành viên', 'Add members'], search: ['Tìm kiếm', 'Search'],
  description: ['Mô tả nhóm', 'Group description'], writeDescription: ['Thêm mô tả nhóm', 'Add group description'],
  media: ['Ảnh, liên kết và tệp', 'Media, links and docs'], starred: ['Tin nhắn gắn sao', 'Starred'],
  pins: ['Tin nhắn đã ghim', 'Pinned messages'], findMember: ['Tìm thành viên', 'Find a member'],
  noMember: ['Không tìm thấy thành viên. Thử một tên khác.', 'No members found. Try another name.'],
  scheduled: ['Tin nhắn hẹn giờ', 'Scheduled messages'], notifications: ['Thông báo', 'Notifications'],
  theme: ['Hình nền trò chuyện', 'Chat wallpaper'], photos: ['Lưu ảnh', 'Save to Photos'],
  timer: ['Tin nhắn tự biến mất', 'Disappearing messages'], all: ['Tất cả', 'All'], muted: ['Đã tắt', 'Muted'],
  none: ['Không có', 'None'], members: ['Thành viên', 'Members'], member: ['thành viên', 'members'],
  save: ['Lưu', 'Save'], name: ['Tên nhóm', 'Group name'], avatar: ['Đổi ảnh nhóm', 'Change group photo'],
  invalidAvatar: ['Chọn ảnh JPG, PNG hoặc WebP tối đa 25 MB.', 'Choose a JPG, PNG or WebP up to 25 MB.'],
  error: ['Không thể hoàn tất. Vui lòng thử lại.', 'Could not complete this action. Try again.'],
  adminOnly: ['Chỉ quản trị viên mới có thể thay đổi.', 'Only admins can make changes.'],
  admin: ['Quản trị viên', 'Admin'], loading: ['Đang tải…', 'Loading…'], retry: ['Thử lại', 'Retry'],
  more: ['Xem thêm', 'Show more'], leave: ['Rời nhóm', 'Leave group'], remove: ['Xóa khỏi nhóm', 'Remove from group'],
  leaveConfirm: ['Rời nhóm? Bạn sẽ không nhận được tin nhắn mới từ nhóm này.', 'Leave this group? You will stop receiving new messages from it.'], removeConfirm: ['Xóa thành viên này khỏi nhóm?', 'Remove this member?'],
  onlyAdmin: ['Quản trị viên cuối cùng không thể rời nhóm khi còn thành viên.', 'The last admin cannot leave while other members remain.'],
  keywords: ['Từ khóa trong tin nhắn', 'Search messages'], people: ['Tên, email hoặc số điện thoại', 'Name, email or phone'],
  empty: ['Không có kết quả', 'No results'], emptyMedia: ['Chưa có nội dung', 'Nothing shared yet'],
  emptyScheduled: ['Chưa có tin nhắn hẹn giờ', 'No scheduled messages yet'],
  cancelEdit: ['Hủy sửa', 'Cancel edit'],
  bodyRequired: ['Vui lòng nhập nội dung tin nhắn.', 'Please enter a message.'],
  emptyStars: ['Dùng menu trên tin nhắn để gắn sao.', 'Use the message menu to star a message.'],
  MEDIA: ['Ảnh và video', 'Media'], FILE: ['Tài liệu', 'Docs'], LINK: ['Liên kết', 'Links'],
  unstar: ['Bỏ gắn sao', 'Unstar'],
  hour: ['1 giờ', '1 hour'], day: ['1 ngày', '1 day'], week: ['7 ngày', '7 days'],
  month: ['30 ngày', '30 days'], quarter: ['90 ngày', '90 days'], off: ['Tắt', 'Off'],
  forever: ['Tắt đến khi bật lại', 'Mute until turned back on'], muteFor: ['Tắt trong', 'Mute for'],
  timerNote: ['Áp dụng cho tin nhắn mới của tất cả thành viên.', 'Applies to new messages for everyone.'],
  DEFAULT: ['Mặc định', 'Default'], NEVER: ['Không bao giờ', 'Never'], ALWAYS: ['Luôn lưu', 'Always'],
  folder: ['Chọn thư mục', 'Choose folder'], photosNote: ['Chỉ lưu ảnh mới nhận khi đang đăng nhập và đã chọn thư mục trên thiết bị này. Không lưu ảnh tự biến mất.', 'Save new incoming photos only while signed in with a folder selected on this device. Disappearing photos are excluded.'],
  unsupported: ['Trình duyệt này chỉ hỗ trợ tải ảnh thủ công từ kho ảnh. Lựa chọn vẫn áp dụng trên thiết bị hỗ trợ.', 'This browser supports manual downloads from Media only. Your preference still applies on supported devices.'],
  schedule: ['Hẹn giờ gửi', 'Schedule'], body: ['Nội dung tin nhắn', 'Message'], sendAt: ['Ngày và giờ gửi', 'Send date and time'],
  PENDING: ['Đang chờ', 'Pending'], SENT: ['Đã gửi', 'Sent'], FAILED: ['Không gửi được', 'Failed'],
  cancel: ['Hủy hẹn giờ', 'Cancel message'], cancelConfirm: ['Hủy gửi tin nhắn này?', 'Cancel this scheduled message?'],
  scheduleHelp: ['Chọn giờ gửi từ 1 phút đến 365 ngày tới.', 'Pick a time between one minute and 365 days from now.'],
  active: ['Đang gọi', 'In call'], busy: ['Hãy kết thúc cuộc gọi hiện tại trước.', 'End your current call first.'],
  join: ['Tham gia', 'Join'], moreGroup: ['Nhóm', 'Group'], descriptionEmpty: ['Chưa có mô tả', 'No description yet'],
  joinAudio: ['Tham gia thoại', 'Join voice'], joinVideo: ['Tham gia video', 'Join video'],
  inCall: ['Cuộc gọi nhóm đang diễn ra', 'Group call in progress'],
  callPeople: ['{count} người đang tham gia', '{count} in the call'],
  callMediaVideo: ['Có video', 'Video'], callMediaAudio: ['Chỉ thoại', 'Voice only'],
  inCallReturn: ['Đang trong cuộc gọi · Quay lại', 'In this call · Return'],
};

export const groupText = (lang, key) => UI[key][lang === 'en' ? 1 : 0];

const paths = {
  back: 'M15 5l-7 7 7 7',
  next: 'M9 5l7 7-7 7',
  audio: 'M3 4q0-1 1-1h4l2 5-3 2q2 5 7 7l2-3 5 2v4q0 1-1 1C11 21 3 13 3 4Z',
  video: 'M5 6h9q2 0 2 2v8q0 2-2 2H5q-2 0-2-2V8q0-2 2-2Zm11 4 5-3v10l-5-3',
  add: 'M13 7a4 4 0 1 1-8 0 4 4 0 0 1 8 0ZM2 20v-2q0-4 7-4t7 4v2M19 8v6m-3-3h6',
  search: 'M17 10a7 7 0 1 1-14 0 7 7 0 0 1 14 0Zm-2 5 6 6',
  media: 'M5 4h14q2 0 2 2v12q0 2-2 2H5q-2 0-2-2V6q0-2 2-2ZM3 16l5-5 5 5 3-3 5 5M15 9a1 1 0 1 1-2 0 1 1 0 0 1 2 0Z',
  block: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0ZM6 6l12 12',
  trash: 'M3 6h18M9 6V3h6v3M5 6l1 15h12l1-15M10 10v7m4-7v7',
  report: 'M5 21V4q3-2 7 0t7 0v10q-3 2-7 0t-7 0',
  archive: 'M3 4h18v5H3ZM5 9v11h14V9M10 13h4',
  mute: 'M3 3l18 18M6 7q-1 1-1 4t-2 6h13M10 20q2 3 4 0M10 4q9-1 9 8l1 2',
  pins: 'M9 3h11l-1 2-2 1-1 6 2 2v2H6v-2l3-2 2-6-2-1V3ZM11 16l-3 6',
  starred: 'M12 2l3 6.5 7 1-5 5 1.2 7L12 18l-6.2 3.5 1.2-7-5-5 7-1Z',
  scheduled: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0ZM12 7v5l3 2',
  notifications: 'M5 10a7 7 0 0 1 14 0q0 5 2 7H3q2-2 2-7ZM10 20q2 3 4 0',
  theme: 'M6 3.5h12a3 3 0 0 1 3 3v11a3 3 0 0 1-3 3H6a3 3 0 0 1-3-3v-11a3 3 0 0 1 3-3ZM3 16l4-4 4 4 5-6 5 5M10 8.5a1.5 1.5 0 1 1-3 0 1.5 1.5 0 0 1 3 0Z',
  photos: 'M4 11v7q0 2 2 2h12q2 0 2-2v-7M12 3v12m-4-4 4 4 4-4',
  timer: 'M12 3a9 9 0 1 1-9 9M12 7v5l3 2M4 8l.2-.5M7 4l.5-.2',
  members: 'M13 8a4 4 0 1 1-8 0 4 4 0 0 1 8 0ZM2 20v-2q0-4 7-4t7 4v2M17 5a4 4 0 0 1 0 7m1 3q4 .6 4 5',
  check: 'M4 12l5 5L20 6',
};

export function symbol(doc, name) {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = doc.createElementNS(ns, 'svg');
  for (const [key, value] of Object.entries({
    viewBox: '0 0 24 24', 'aria-hidden': 'true', fill: 'none', stroke: 'currentColor',
    'stroke-width': '1.8', 'stroke-linecap': 'round', 'stroke-linejoin': 'round',
  })) svg.setAttribute(key, value);
  const path = doc.createElementNS(ns, 'path');
  path.setAttribute('d', paths[name]);
  svg.append(path);
  return svg;
}

export function svgNamespace() {
  const ns = 'http://www.w3.org/2000/svg';
  return ns;
}
