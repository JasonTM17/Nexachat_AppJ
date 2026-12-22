---
phase: 03-botfather-and-external-bot-delivery
status: ready_to_execute
scope: planning_only
approved_at: 2026-12-22T18:47:43Z
plans: 19
tasks: 38
requirements_covered: 9
implementation_started: false
---

# BotFather và external bots — Planning đã duyệt

Đã hoàn tất GSD research → UI/API contract → plan → independent check. Yêu cầu hiện tại là **chỉ planning**; chưa coding, chạy ứng dụng, build, test ứng dụng hay tạo dịch vụ/container cho Phase 3.

## Phạm vi tính năng

- Chủ bot đăng ký, quản lý hồ sơ, nhận token một lần, xoay/thu hồi token và xóa bot.
- Cấu hình tối đa 100 slash commands; catalog, help và suggestions dùng metadata hiện hành, giữ tương thích built-ins.
- Bot bên ngoài nhận update qua polling hoặc webhook và gửi phản hồi bền vững qua Bot API, với idempotency và quyền nguồn còn hiệu lực.
- Android có My Bots, tạo/quản lý Profile–Commands–Delivery, token receipt và discovery trong chat.

NexaChat dùng UUID và tập phương thức đã định nghĩa trong API-SPEC; không tuyên bố tương thích đầy đủ toàn bộ Telegram Bot API.

## Kế hoạch thực thi tương lai

19 waves tuần tự; mỗi plan có 2 tasks, sở hữu 3–14 files, read_first, acceptance criteria, verification và threat model.

| Nhóm | Plans | Nội dung |
|---|---|---|
| Registry / owner / identity | [01](03-01-PLAN.md)–[04](03-04-PLAN.md) | Schema, HUMAN/BOT guards, owner API, credentials và commands |
| Routing / queue / polling / reply | [05](03-05-PLAN.md)–[07](03-07-PLAN.md) | Discovery/install, atomic ordered updates, polling và restricted replies |
| Webhook | [08](03-08-PLAN.md)–[10](03-10-PLAN.md) | Public HTTPS, encryption, configuration, worker và retry/lease generations |
| Android state | [11](03-11-PLAN.md)–[13](03-13-PLAN.md) | API/repository, scoped owner state, token/secret events và installed metadata |
| Native UI | [14](03-14-PLAN.md)–[17](03-17-PLAN.md) | Receipt/window/clipboard, management, My Bots/create và chat slash UI |
| Integration / examples / docs | [18](03-18-PLAN.md)–[19](03-19-PLAN.md) | Races, external clients, cấu hình/API docs và evidence |

## Hợp đồng đã chốt

- [API-SPEC](03-API-SPEC.md) là hợp đồng schema/DTO/routes/locking hiện hành; [RESEARCH](03-RESEARCH.md) ghi nguồn và quyết định đã resolved; [PATTERNS](03-PATTERNS.md) chỉ ra analog trong code hiện tại.
- [UI-SPEC](03-UI-SPEC.md) và [UI-CHECK](03-UI-CHECK.md) đã duyệt giao diện native, EN/VI, token receipt và webhook secret editor.
- Token chỉ qua `X-NexaChat-Bot-Token`; owner APIs và human JWT/STOMP tách quyền. Mất response cấp token cần reconcile và thao tác rotate rõ ràng.
- Polling ACK theo completed ascending returned prefix, cho phép khoảng trống ID terminal; webhook/polling dùng mode và generation fences.
- Dependency dự kiến: HttpClient5 5.6.6 / Core5 5.4.4 theo advisory disposition. Compile và synthetic HTTPS vẫn là cổng chưa chạy.
- Thay danh sách commands cho phép riêng 512KiB raw serialized UTF8 JSON để chứa 100 dòng Unicode kể cả fully escaped JSON. Giới hạn request/source/webhook thông thường được giữ riêng.

## Kiểm định planning

| Cổng | Kết quả |
|---|---|
| Frontmatter / task structure | 19/19 valid; 38 tasks có đầy đủ read_first/acceptance/verification |
| Independent plan checker | Iteration 3 PASSED; 0 blockers, 0 warnings; [lịch sử review](03-PLAN-CHECK.md) |
| Requirements BF-01…BF-09 | 9/9 covered; deterministic post-planning gap analysis không có mục thiếu |
| Decision-ID gate | Skipped: CONTEXT không có trackable D-NN IDs; checker vẫn đối chiếu quyết định nội dung |
| User edits | Hash của 13 file baseline không đổi; giữ nguyên các thay đổi có sẵn |

Phase 3 chưa triển khai (0/19 plans). Phase 1/2 đã thực thi 8 plans; tổng milestone hiện là 27 plans. Phase 2 vẫn giữ hai nhóm device UAT pending. Các cổng DB/transport/Android/device trong plans là kiểm chứng cho đợt thực thi tương lai, không phải test đã pass trong phiên planning này.
