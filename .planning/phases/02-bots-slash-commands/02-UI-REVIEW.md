# Phase 2 — UI Review

**Ngày đánh giá lại:** 2026-12-22
**Mã được đánh giá:** bản UI cuối sau commit `62584975`
**Phạm vi:** Android Bots + Slash Commands, kế hoạch 02/03
**Chuẩn đối chiếu:** `02-UI-SPEC.md` và sáu trụ cột. Sign-off trong UI-SPEC vẫn **pending**; báo cáo này không xác nhận phê duyệt chính thức của checker.
**Ảnh chụp:** Không có. Đây là đánh giá mã nguồn Android; không có thiết bị, emulator hoặc AVD. Kiểm tra web dev-server không áp dụng.
**Kết luận:** Các phát hiện cần sửa của lần đánh giá trước đã được xử lý. Không phát hiện BLOCKER cụ thể. Còn ba WARNING nhỏ về lựa chọn thiết kế so với hợp đồng, không phải lỗi chức năng đã chứng minh.

## Pillar Scores

| Trụ cột | Điểm | Bằng chứng chính |
|---------|------|-----------------|
| 1. Copywriting | 4/4 | Nhãn EN/VI, Close Bots, danh mục trống và hướng dẫn thử lại rõ ràng. |
| 2. Visuals | 4/4 | Tiêu đề, mô tả cố định, tên bot và trạng thái cài đặt có phân cấp trong mã. |
| 3. Color | 3/4 | Màu lỗi/nút trung tính/panel đã sửa; mô tả thường vẫn dùng màu phụ. |
| 4. Typography | 3/4 | Tiêu đề đúng 20sp/500; mô tả dùng 14sp thay vì 16sp theo hợp đồng. |
| 5. Spacing | 3/4 | Token và mục tiêu 48dp đúng; lề ngang sheet 24dp thay vì 16dp. |
| 6. Experience Design | 4/4 | Trạng thái xác nhận, giới hạn phạm vi, Use gating và thông báo chuyển trạng thái thành công có triển khai. |

**Tổng: 21/24.** Điểm phản ánh mã hiện tại và các khác biệt nhỏ nêu dưới đây; không phải chứng nhận hình ảnh hay khả năng tiếp cận trên thiết bị.

## Top 3 Priority Fixes

Không còn hạng mục bắt buộc sửa trước khi hoàn tất tính năng. Ba lựa chọn nhỏ để khớp UI-SPEC sát hơn:

1. **Cỡ mô tả:** đổi mô tả bot/lệnh từ BodyMedium sang BodyLarge để đạt 16sp/24sp theo hợp đồng.
2. **Màu mô tả:** gán `colorOnSurface` cho mô tả thường; giữ `colorOnSurfaceVariant` cho username, usage, trạng thái và giải thích quyền.
3. **Lề ngang sheet:** dùng `space_md` (16dp) ở trái/phải; giữ `space_lg` (24dp) ở trên/dưới. Cũng có thể cập nhật hợp đồng nếu chủ đích là lề rộng hơn.

## Detailed Findings

Đường dẫn Java ngắn dưới đây nằm trong `android/app/src/main/java/com/nexachat/feature/`; tài nguyên nằm trong `android/app/src/main/res/`.

### Pillar 1: Copywriting (4/4)

Không còn phát hiện hoạt động ở trụ cột này. `bot/BotsBottomSheetFragment.java:68` sử dụng nhãn tiếp cận riêng; `values/strings.xml:849` và `values-vi/strings.xml:841` là “Close Bots”/“Đóng Bot”. Danh mục trống có cả giải thích và thử lại sau (`values/strings.xml:848`, `values-vi/strings.xml:840`), được chọn trước nhánh chưa cài bot (`BotsBottomSheetFragment.java:200`).

Các nhãn Enable/Disable/Commands/Use/Open Bots và trạng thái cài đặt có EN/VI. Fallback lỗi có kiểu vẫn gộp tải/cập nhật nhưng câu hiện tại rõ ràng: “Could not load or update bots. Try again.” (`values/strings.xml:845`); bản VI tương ứng ở `:837`. Việc gộp này và các câu diễn đạt khác bảng copy là lựa chọn nhỏ, không còn lỗi chỉ dẫn thao tác. Mô tả server không bắt buộc dịch theo điều khoản localization tùy chọn của UI-SPEC.

### Pillar 2: Visuals (4/4)

Không còn phát hiện hoạt động. `BotsBottomSheetFragment.java:64-76` có HeadlineSmall, heading tiếp cận và mô tả cố định riêng với trạng thái tải/lỗi. Tên bot là heading và trạng thái cài đặt bằng văn bản (`:126-130`), không chỉ bằng màu. Danh mục cuộn riêng dưới header, không tạo màn hình điều hướng mới.

Cả hai layout có cùng binding IDs và panel nằm ngoài danh sách tin nhắn, trên attachment/composer. Những điều này chứng minh cấu trúc; cân bằng thị giác, clipping và vị trí thực tế chưa được quan sát bằng ảnh.

### Pillar 3: Color (3/4)

**WARNING nhỏ K-current:** mô tả bot và lệnh (`BotsBottomSheetFragment.java:131,157`) dùng BodyMedium; helper tại `:223-227` vì vậy gán `colorOnSurfaceVariant`. UI-SPEC chỉ định `colorOnSurface` cho mô tả thường. Đây là khác biệt vai trò màu, không phải bằng chứng tương phản không đạt. Sửa bằng vai trò màu riêng cho description.

Các lỗi màu trước đã xử lý: trạng thái lỗi dùng `colorError`, trạng thái thường dùng on-surface-variant (`:114-116`); tên/heading dùng on-surface; nút trung tính có ColorStateList on-surface và màu disabled pha theo theme (`:237-247`). Ripple và MaterialButton hiện có được giữ. Hai slash panel dùng `colorSurfaceContainer` (`layout/fragment_chat.xml:189`, `layout-land/fragment_chat.xml:182`). Adapter giữ accent ở qualified token và màu phụ ở dòng metadata (`bot/SlashCommandAdapter.java:62-66`). Không thêm palette hard-coded. Tỷ lệ diện tích 60/30/10 chưa đo được.

### Pillar 4: Typography (3/4)

**WARNING nhỏ T-current:** mô tả bot/lệnh tại `BotsBottomSheetFragment.java:131,157` dùng BodyMedium 14sp/20sp; UI-SPEC yêu cầu BodyLarge 16sp/24sp. Không có bằng chứng nội dung bị mất; đây là khác biệt token. Đổi hai appearance để khớp hợp đồng.

Tiêu đề đã dùng HeadlineSmall (`:64`), được định nghĩa 20sp/28sp/500 trong `values-v28/type.xml:19-26`. Các role mới dùng bộ 14/16/20sp và trọng lượng 400/500; fallback bold API 26–27 là hành vi kế thừa được hợp đồng cho phép. Text/row dùng wrap-content. Kiểm tra 200% font trên thiết bị vẫn pending.

### Pillar 5: Spacing (3/4)

**WARNING nhỏ S-current:** `BotsBottomSheetFragment.java:58-59` áp dụng `space_lg` cho cả bốn cạnh. Trên/dưới 24dp đã sửa đúng; trái/phải theo hợp đồng là `space_md` 16dp. Lựa chọn 24dp có thể hợp lý nhưng chưa khớp UI-SPEC; không suy diễn rằng layout bị hỏng.

Các khoảng cách còn lại dùng token 4/8/16/24dp. Slash row có lề ngang 16dp, lề dọc 8dp, minimum 64dp và chiều cao wrap-content (`SlashCommandAdapter.java:44-50`). Nút sheet ép hai API minimum-height 48dp (`BotsBottomSheetFragment.java:239-240`); Open Bots có 48dp ở cả XML. Insets keyboard/navigation vẫn qua scaffold. Kích thước vùng chạm và fit thực tế chưa đo trên thiết bị.

### Pillar 6: Experience Design (4/4)

Không còn phát hiện chức năng hoạt động trong phạm vi đánh giá mã. Thông báo thành công hiện ở `BotsBottomSheetFragment.java:167-174`: yêu cầu trạng thái trước đang mutation, trạng thái sau idle/không lỗi/available, cùng conversation/session, bot được tìm thấy và cờ installed xác nhận đúng yêu cầu. `previousState` được cập nhật trước kiểm tra (`:119-120`), xóa khi scope sai và reset khi hủy view (`:258`). Vì vậy render idle/help lặp lại hoặc khôi phục trạng thái đã hoàn tất không tự phát lại thông báo. Thông báo dùng tên bot và nhãn installed/not-installed đã dịch; khác câu “Bot enabled/disabled” nhưng vẫn truyền đạt kết quả xác nhận. TalkBack thực tế chưa kiểm tra.

Nhánh danh mục trống nay có giải thích đúng (`:200`). Đây vốn là gap phòng vệ: backend hiện luôn có hai bot, không phải lỗi chức năng đang tái hiện.

Các kiểm tra cần thiết vẫn có trong nguồn: hai nhánh slash chưa cài/không khớp đều hiển thị Open Bots (`chat/ChatFragment.java:618-629`, listener `:538`); menu gọi cùng sheet (`:2191,2217`). Use bị disabled cho uninstalled/unavailable và được kiểm tra lại trước fragment result (`BotsBottomSheetFragment.java:152-160,178-190`); chat kiểm tra độc lập conversation/session/metadata (`ChatFragment.java:540-555,643-651`). Insertion giữ argument/mention/draft và focus, không gọi send (`:653-675`). Observer/result gắn với view lifecycle; listener/adapter được dọn tại `:3012-3018`. ViewModel vẫn có request-generation/session fences, dữ liệu confirmed, loading/error/retry. Lỗi status permission cũ đã sửa và latest code review độc lập clean.

## Lịch sử phát hiện đã giải quyết

| Phát hiện ban đầu | Trạng thái hiện tại |
|------------------|---------------------|
| C1: Close thiếu nhãn Bots | Đã sửa bằng resource EN/VI riêng. |
| C2/E2: thiếu trạng thái catalog trống; fallback lặp từ | Đã sửa catalog empty + later và câu retry; fallback gộp thao tác vẫn rõ. |
| V1: hướng dẫn biến mất khi status thay đổi | Đã sửa bằng mô tả cố định riêng. |
| K1: mọi text/lỗi bị ép màu primary body | Đã sửa phân vai trạng thái/heading; còn khác biệt nhỏ màu description nêu trên. |
| K2: Close/help/disable mang accent | Đã sửa ColorStateList trung tính/disabled theo theme. |
| K3: slash dùng surface thay vì container | Đã sửa cả hai layout. |
| T1: heading 18sp/600 | Đã sửa HeadlineSmall 20sp/500. |
| S1: thiếu khoảng thở trên/dưới 24dp | Đã sửa; còn khác biệt nhỏ lề ngang. |
| E1: thiếu thông báo thành công rõ ràng | Đã sửa chuyển trạng thái xác nhận, đúng scope và không replay idle. |

Điểm lần trước 16/24 được thay bằng điểm hiện tại 21/24; không giữ các lỗi đã giải quyết như lỗi đang hoạt động.

## Bằng chứng thực thi và giới hạn

- Đã đọc `02-FINAL-GATES.md`: APK hiện tại **50,971,645 bytes**; 36 test Android Bots/chat + 41 regression AI = **77 test Android**, tất cả scoped xanh. Backend có 137 test feature và 26 regression AI; tổng 240 test scoped distinct, không đếm rerun và không khẳng định toàn bộ repository suite passed.
- Latest `02-REVIEW.md` clean; báo cáo này đối chiếu độc lập mã UI và không coi build/test là chứng minh hình ảnh. Không chạy lại build/test hoặc cài package.
- Không có thiết bị/emulator/AVD hay ảnh chụp. Light/night, portrait/landscape thực tế, keyboard/IME, 200% font, TalkBack/DPAD và restoration/clicks trên thiết bị vẫn **pending/unknown**. Không chứng nhận runtime accessibility.
- Registry audit không áp dụng: không `components.json`, UI-SPEC không khai báo third-party blocks; dùng native Android/Material hiện có.
- Chỉ cập nhật báo cáo này. Không sửa source/test/metadata, không commit. Không có Read/Write tool chuyên biệt được expose; dùng đọc qua command và tạo file qua patch có sẵn.

## Files Audited

- `.planning/phases/02-bots-slash-commands/02-{CONTEXT,UI-SPEC,02-PLAN,03-PLAN,02-SUMMARY,03-SUMMARY,REVIEW,REVIEW-FIX,FINAL-GATES}.md`
- `android/app/src/main/java/com/nexachat/feature/bot/{BotsBottomSheetFragment,SlashCommandAdapter,BotsViewModel,ConversationBotsDto}.java`
- Các phần Bots/menu/composer/lifecycle trong `android/app/src/main/java/com/nexachat/feature/chat/ChatFragment.java`
- `android/app/src/main/res/{layout,layout-land}/fragment_chat.xml`
- Khối `bot_*` trong `android/app/src/main/res/{values,values-vi}/strings.xml`
- `android/app/src/main/res/values/{type,styles_nexachat,dimens_nexachat}.xml`, `values-v28/type.xml`, `color/nexa_outlined_button_text.xml`
- `android/app/src/main/java/com/nexachat/feature/ui/NexaBottomSheetFragment.java`
