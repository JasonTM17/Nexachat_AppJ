# Kiến trúc chat web và thông báo Android

Điểm vào của web là [social-chat.js](../../site/social/social-chat.js). Hàm `initSocialChat` tạo một bộ điều khiển cho mỗi phiên giao diện. Giữ ổn định các phương thức mà `social-app.js` sử dụng và hàm `parseCallSystemMessage` đã xuất.

| Thư mục trong [chat](../../site/social/chat/) | Trách nhiệm | Khi nào cần sửa |
| --- | --- | --- |
| `domain/` | Hàm thuần xử lý DTO tin nhắn, tệp đính kèm, thứ tự, mã hóa và gộp dữ liệu | Thay đổi quy tắc hiển thị, xử lý trùng ID hoặc MIME |
| [data](../../site/social/chat/data/repository.js) | Giao tiếp với client để lấy hộp thư, trang tin, mở trò chuyện và đánh dấu đã đọc | Điều chỉnh cách đối chiếu danh sách máy chủ với hội thoại vừa tạo |
| [navigation](../../site/social/chat/navigation/) | Chọn hội thoại, chuyển giữa Bảng tin và Tin nhắn, quản lý phiên | Đổi tài khoản, xử lý liên kết trực tiếp, rời tab và quay lại |
| `sync/` | Lịch sử và con trỏ từng cuộc trò chuyện, đồng bộ theo lô, STOMP, thăm dò HTTP, trạng thái hiện diện | Thay đổi cách nhận dữ liệu hoặc phục hồi kết nối |
| `ui/` | Liên kết phần tử DOM, tiêu đề, hộp thư, luồng tin nhắn, media, nhãn và định dạng | Thay đổi bố cục, hỗ trợ bàn phím hoặc dịch thuật |
| `compose/` | Bản nháp, tệp chờ gửi, sửa, thu hồi, phản ứng và chia sẻ vị trí | Thêm thao tác gửi hoặc trạng thái đang xử lý |
| `people/` | Tìm người, gợi ý, lời mời và chọn thành viên nhóm | Thêm hành động kết bạn hoặc quy tắc chọn người |

## Ranh giới và vòng đời

- [social-chat.js](../../site/social/social-chat.js) là nơi khởi tạo trạng thái dùng chung và nối các mô-đun. Giữ trạng thái theo từng lần gọi `initSocialChat` để tránh lẫn dữ liệu giữa các phiên. Sau khi chờ mạng, đối chiếu phiên và hội thoại hiện tại trước khi cập nhật giao diện.
- Thêm loại sự kiện STOMP tại [sync/events.js](../../site/social/chat/sync/events.js). Đặt quy tắc cập nhật tin trong [sync/messages.js](../../site/social/chat/sync/messages.js) khi đồng bộ bù cũng cần dùng chúng. Một tin có thể đến nhiều lần qua các kênh khác nhau nhưng chỉ được tính một lần.
- [sync/pages.js](../../site/social/chat/sync/pages.js) điều phối tải hộp thư và lịch sử. Một phản hồi hộp thư cũ có thể chưa có nhóm vừa tạo. Hãy giữ nhóm trong danh sách chờ cho đến khi máy chủ trả về cùng ID. Xem `reconcileInbox` trong [repository](../../site/social/chat/data/repository.js).
- [social-client.js](../../site/social/social-client.js) giữ giao tiếp HTTP, xác thực và ánh xạ đường dẫn. `history.js` quản lý bộ nhớ đệm trong phiên. Mã giao diện không tự gọi fetch hoặc đọc token. Các hợp đồng API được ghi ở [api-contract.md](api-contract.md).
- Khi dữ liệu không đổi, giữ tham chiếu danh sách. Chỉ nối thêm dòng nếu toàn bộ phần đầu còn nguyên và các tin đến từ đối phương. Tin sửa, tin thu hồi, thay đổi thứ tự và biên nhận của người gửi cần được đối chiếu lại.
- Lúc đổi tài khoản, [kết thúc phiên](../../site/social/chat/navigation/session.js) để xóa bản nháp, bộ nhớ đệm, trạng thái lần vẽ trước và URL tạm. Kiểm tra phiên trước khi áp dụng kết quả bất đồng bộ. Khi ẩn tab, [Ghi chú](../../site/social/social-notes.js) cần xóa nội dung riêng tư và giữ chiều cao khối trong lúc tải lại.
- Nếu thêm mô-đun tải ngay, khai báo `modulepreload` ở [index.html](../../site/social/index.html). Test đồ thị import kiểm tra cả đường dẫn tương đối trong thư mục con.
- Biệt danh liên hệ (chỉ chủ tài khoản thấy) được chuẩn hóa ở [domain/contacts.js](../../site/social/chat/domain/contacts.js) và quản lý theo phiên ở [data/contacts.js](../../site/social/chat/data/contacts.js), lưu qua `PATCH /chat/contacts/{userId}`. Mọi nhãn người dùng trong chat đi qua `presenter.displayNameFor` để Inbox, tiêu đề chat, tin nhắn nhóm, trích dẫn trả lời, biên nhận, đang nhập và hộp thoại Bạn bè đồng bộ cùng một biệt danh.

## Bảng tin và màu ứng dụng

- [social-app.js](../../site/social/social-app.js) ghép các bộ điều khiển trong [feed](../../site/social/feed/). Đặt logic soạn bài, bình luận, cảm xúc, hoạt động, media và bộ nhớ đệm media vào từng mô-đun tương ứng. Giữ thứ tự các tệp [styles](../../site/social/styles/) trong HTML khi thay đổi quy tắc CSS dùng chung.
- [home.js](../../site/social/home.js) xóa hàng dữ liệu riêng tư khi ẩn tab. Khung trạng thái giữ chỗ cả khi đang tải, trống hoặc gặp lỗi. Chạy `chat_native_tabs.py` sau khi thay đổi vòng đời hoặc kích thước khung.
- [app-color.js](../../site/assets/app-color.js) khôi phục `nexa.appColor` trước khi vẽ trang. Mặc định hồng tím (Plum), giữ nguyên màu riêng người dùng đã chọn. Trên Android, `ChatColor.DEFAULT` là màu dự phòng. Màu từng hội thoại được ưu tiên trong hội thoại đó.

## Tách trách nhiệm trong chat Android

Trong [feature/chat](../../android/app/src/main/java/com/nexachat/feature/chat/), `ChatFragment` nối vòng đời với các lớp giao diện. `ChatSearchBinder`, `PendingAttachmentBinder` và `ChatTranslationDialogs` xử lý hiển thị. `ChatCallRouter` quyết định đường dẫn gọi. `ChatViewModel` điều phối trạng thái, dùng `ChatSearchController` cho tìm kiếm, `ChatPages` cho phân trang và `ChatTranslations` cho dịch tin.

## Thêm tính năng

Với một thao tác mới trên tin nhắn, đưa quy tắc kiểm tra dữ liệu vào `domain`, phương thức gọi API vào client, trạng thái gửi và khôi phục lỗi vào `compose`, nút và nhãn vào `ui`. Chỉ nối callback trong facade. Thêm test đơn vị, test tích hợp trạng thái và kịch bản trình duyệt nếu ảnh hưởng bố cục. Xem [hướng dẫn chạy](../../tools/site-tests/README.md).

## Thông báo trên Android

[ActivityFragment](../../android/app/src/main/java/com/nexachat/feature/activity/ui/ActivityFragment.java) sở hữu giao diện, hộp thoại và điều hướng. Quan sát trạng thái theo `viewLifecycleOwner` để một phản hồi đến muộn không cập nhật cây giao diện đã bị hủy.

- [ActivityViewModel](../../android/app/src/main/java/com/nexachat/feature/activity/viewmodel/ActivityViewModel.java) giữ trạng thái qua các lần tạo lại giao diện, điều phối phân trang, đánh dấu đã đọc và phản hồi lời mời. Lần làm mới phải thay thế yêu cầu trang cũ để kết quả đến trễ không khôi phục lời mời đã xử lý.
- [ActivityRepository](../../android/app/src/main/java/com/nexachat/feature/activity/repository/ActivityRepository.java) là ranh giới giữa [DTO của Retrofit](../../android/app/src/main/java/com/nexachat/feature/activity/dto/ActivityDto.java) và các dòng bất biến `ActivityRow`. Khi thêm trường hiển thị, cập nhật ánh xạ và kiểm tra lại phép so sánh của adapter. Đừng sửa tại chỗ một dòng đã gửi cho `ListAdapter` vì nó cần cả bản cũ và bản mới để nhận biết thay đổi.
- Khi sửa cách tải dữ liệu hoặc phản hồi lời mời, bổ sung [kiểm thử Android](../../android/app/src/test/java/com/nexachat/feature/activity/). Giữ riêng kiểm thử đổi trạng thái và kiểm thử hợp đồng HTTP.

## Kết bạn và nhóm

- Trên web, [friends.js](../../site/social/chat/people/friends.js) quản lý gợi ý và lời mời. [group.js](../../site/social/chat/people/group.js) quản lý chọn thành viên và gửi yêu cầu tạo nhóm. Android dùng [CreateGroupViewModel](../../android/app/src/main/java/com/nexachat/feature/group/viewmodel/CreateGroupViewModel.java) cho màn hình tạo nhóm.
- Trên server, [gói friend](../../server/src/main/java/com/nexachat/friend/) tách Controller, Service, Repository và DTO. Quyền phản hồi, giới hạn gửi và tác động đến danh bạ thuộc về máy chủ. Hai người có thể thấy số điện thoại của nhau sau khi đồng ý, nên cần giữ thông báo về quyền riêng tư ở bước xác nhận. Xem [hợp đồng kết bạn](api-contract.md#friends).
