---
status: testing
phase: 03-botfather-and-external-bot-delivery
source: [03-VERIFICATION.md]
started: 2026-12-23T12:35:00Z
updated: 2026-12-23T12:35:00Z
---

## Current Test

number: 1
name: Chạy luồng Owner BotFather trên thiết bị/emulator thật
expected: |
  Danh sách/chi tiết chỉ hiện dữ liệu xác nhận; token chỉ hiện một lần ở foreground, copy/rời màn hình/xoay vòng/background đều xóa token và báo lost khi cần; command 100 dòng full-Unicode lưu đúng; delivery/webhook và secret editor an toàn; recover được sau lỗi/uncertain; không lộ token/secret trong log, state hay ảnh chụp nền.
awaiting: user response

## Tests

### 1. Chạy luồng Owner BotFather trên thiết bị/emulator thật: My Bots → tạo bot → token receipt (copy/đóng/expiry), quản lý Profile/Commands/Delivery, rotate/revoke/delete, webhook secret editor, trạng thái uncertain/recovery.
expected: Danh sách/chi tiết chỉ hiện dữ liệu xác nhận; token chỉ hiện một lần ở foreground, copy/rời màn hình/xoay vòng/background đều xóa token và báo lost khi cần; command 100 dòng full-Unicode lưu đúng; delivery/webhook và secret editor an toàn; recover được sau lỗi/uncertain; không lộ token/secret trong log, state hay ảnh chụp nền.
why_human: JVM/XML/static contract và APK chứng minh logic/wiring, nhưng không chạy FragmentManager, IME, window flags, clipboard thật, lifecycle rotation/process death hay backend thật. Không có device/emulator/AVD trong workspace.
result: [pending]

### 2. Chạy Kết nối khám phá Bot trong cuộc trò chuyện trên thiết bị thật ở portrait và landscape: Installed/Discover, tìm/paging, help đầy đủ, Enable/Disable, slash panel và chèn lệnh vào composer.
expected: Installed dùng metadata xác nhận đầy đủ; Discover phân trang đúng; quyền ADMIN/E2EE/block/limit 32 và trạng thái busy/empty/error hiển thị đúng; slash panel giữ trên composer ở cả hai chiều, chọn không tự gửi/không tự enable; giữ argument, mention, reply; light/night, 200% font, IME, TalkBack/DPAD và restoration không làm mất/che điều khiển.
why_human: Cùng lý do trên: không thể chứng minh fit layout, focus, announcement, keyboard/IME, font scale, xoay màn hình hay restore bằng JVM/XML/static check.
result: [pending]

### 3. Chạy external bot thật (polling_bot.py và webhook_bot.py) với một backend thật đã cấu hình NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY và receiver HTTPS công khai; kiểm tra gửi lệnh, nhận update, retry/restart, đổi mode, ACK offset.
expected: Bot nhận đúng update của các chat đã cài; gửi reply được gắn tên bot và lưu bình thường; polling ACK offset đúng; webhook ký secret header, retry/backoff, không giao trùng sau restart; đổi mode/webhook không làm mất/ACK sai update; DNS/TLS/redirect bị chặn đúng.
why_human: Toàn bộ transport/DNS/TLS/worker mới được kiểm chứng bằng PostgreSQL thật cộng seam HTTP/HTTPS/DNS tổng hợp. Workspace chưa có deployment, receiver HTTPS công khai, push hay tin nhắn bên thứ ba thật.
result: [pending]

### 4. Hoàn tất Phase 2 02-UAT.md (2 test đang pending) trên thiết bị thật.
expected: Bots/help/slash flow + sheet restoration và runtime layout/accessibility của Phase 2 đạt như mô tả trong 02-UAT.md.
why_human: 02-UAT.md ghi rõ status testing, passed 0, pending 2; Phase 3 không được coi là đã đóng các mục Phase 2 này.
result: [pending]

## Summary

total: 4
passed: 0
issues: 0
pending: 4
skipped: 0
blocked: 0

## Gaps
