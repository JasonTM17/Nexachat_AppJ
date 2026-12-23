---
phase: 03-botfather-and-external-bot-delivery
verified: 2026-12-23T12:33:04Z
status: human_needed
score: 12/13 must-haves verified
requirements_verified: 9/9 automated; BF-08 device/runtime acceptance pending
overrides_applied: 0
review_status: 03-REVIEW.md advisory — 0 critical, 7 warnings, 3 info; review-fix not run
human_verification:
  - test: "Chạy luồng Owner BotFather trên thiết bị/emulator thật: My Bots → tạo bot → token receipt (copy/đóng/expiry), quản lý Profile/Commands/Delivery, rotate/revoke/delete, webhook secret editor, trạng thái uncertain/recovery."
    expected: "Danh sách/chi tiết chỉ hiện dữ liệu xác nhận; token chỉ hiện một lần ở foreground, copy/rời màn hình/xoay vòng/background đều xóa token và báo lost khi cần; command 100 dòng full-Unicode lưu đúng; delivery/webhook và secret editor an toàn; recover được sau lỗi/uncertain; không lộ token/secret trong log, state hay ảnh chụp nền."
    why_human: "JVM/XML/static contract và APK chứng minh logic/wiring, nhưng không chạy FragmentManager, IME, window flags, clipboard thật, lifecycle rotation/process death hay backend thật. Không có device/emulator/AVD trong workspace."
  - test: "Chạy Kết nối khám phá Bot trong cuộc trò chuyện trên thiết bị thật ở portrait và landscape: Installed/Discover, tìm/paging, help đầy đủ, Enable/Disable, slash panel và chèn lệnh vào composer."
    expected: "Installed dùng metadata xác nhận đầy đủ; Discover phân trang đúng; quyền ADMIN/E2EE/block/limit 32 và trạng thái busy/empty/error hiển thị đúng; slash panel giữ trên composer ở cả hai chiều, chọn không tự gửi/không tự enable; giữ argument, mention, reply; light/night, 200% font, IME, TalkBack/DPAD và restoration không làm mất/che điều khiển."
    why_human: "Cùng lý do trên: không thể chứng minh fit layout, focus, announcement, keyboard/IME, font scale, xoay màn hình hay restore bằng JVM/XML/static check."
  - test: "Chạy external bot thật (polling_bot.py và webhook_bot.py) với một backend thật đã cấu hình NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY và receiver HTTPS công khai; kiểm tra gửi lệnh, nhận update, retry/restart, đổi mode, ACK offset."
    expected: "Bot nhận đúng update của các chat đã cài; gửi reply được gắn tên bot và lưu bình thường; polling ACK offset đúng; webhook ký secret header, retry/backoff, không giao trùng sau restart; đổi mode/webhook không làm mất/ACK sai update; DNS/TLS/redirect bị chặn đúng."
    why_human: "Toàn bộ transport/DNS/TLS/worker mới được kiểm chứng bằng PostgreSQL thật cộng seam HTTP/HTTPS/DNS tổng hợp. Workspace chưa có deployment, receiver HTTPS công khai, push hay tin nhắn bên thứ ba thật."
  - test: "Hoàn tất Phase 2 02-UAT.md (2 test đang pending) trên thiết bị thật."
    expected: "Bots/help/slash flow + sheet restoration và runtime layout/accessibility của Phase 2 đạt như mô tả trong 02-UAT.md."
    why_human: "02-UAT.md ghi rõ status testing, passed 0, pending 2; Phase 3 không được coi là đã đóng các mục Phase 2 này."
---

# Phase 3: BotFather và external bot delivery — Verification Report

**Phase Goal:** Owners can register and manage bots/commands/tokens, and external bots receive installed-chat commands through reliable webhook or polling and send correctly attributed durable replies.

**Verified:** 2026-12-23T12:33:04Z
**Status:** human_needed
**Re-verification:** Không — kiểm chứng độc lập lần đầu (chưa từng có `03-VERIFICATION.md`).

## Phương pháp và phạm vi

Đọc 19 PLAN/SUMMARY (03-01..03-19), CONTEXT, API-SPEC, UI-SPEC, PLAN-CHECK, RESEARCH, `03-REVIEW.md`, REQUIREMENTS/ROADMAP/STATE, các verification Phase 1 và Phase 2, rồi đối chiếu trực tiếp với source, migration V49, test, script kiểm tra, examples, docs, commit history (`e752ef51c..3ff1a88dc`, 84 commit) và evidence roots `C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-01..19-01a29cc3` cùng logs phase gates `...-03-phase-gates`.

Không sửa source/test, không commit, không chạy lại suite rộng và không mô phỏng thiết bị. Không có `03-VERIFICATION.md` trước đó; không có AGENTS.md/skill project cục bộ; không có `overrides`, `gaps` hay probe script được khai báo (`scripts/*/tests/probe-*.sh` không tồn tại). Phase không dùng MVP mode.

Nguồn truth gồm 6 success criteria của ROADMAP (nguyên văn dưới đây) hợp nhất với must-have truths trong frontmatter các PLAN. Không có PLAN truth nào làm giảm phạm vi roadmap. Không có phase sau Phase 3 để chuyển gap sang `deferred`; các mục 02-UAT là acceptance của Phase 2, được ghi nhận riêng chứ không phải deferred item của Phase 3.

## Goal Achievement

### Observable Truths

| # | Truth và nguồn hợp đồng | Status | Evidence |
|---|---|---|---|
| 1 | SC1: Owner đăng ký, quản lý profile/commands, xoay vòng/thu hồi/xóa token và ranh giới bảo mật owner/token hoạt động end to end. | ✓ VERIFIED | `V49__dynamic_bot_registry.sql:90-177,245-290` tạo `bots`/`bot_commands`/`bot_delivery`/`bot_credential_operations`/`bot_updates` thật với CHECK/UNIQUE/FK. `BotOwnerService.java:96-344` khóa users sorted → bot, kiểm tra owner HUMAN active, quota 20 bot, username unique, command replace atomic (`metadata_version`), rotate/revoke/delete tăng credential/delivery generation và fence lease; `BotOwnerController.java:54-158` đủ 11 route dưới `/api/v1/bots/me` với Idempotency-Key cho create/rotate. `BotOwnerFlowIT` 6 case, `BotOwnerServiceTest` 10, `BotTokenSecurityTest` 7 đều xanh trong evidence root 03-04. |
| 2 | SC2: Catalog/installation/help/slash động giữ built-ins và giao đúng một durable external update cho mỗi source/bot hợp lệ. | ✓ VERIFIED | `BotRegistryRepository.java:137-260` trả catalog built-in trước, trang discover bound, và installed snapshot đầy đủ (không phụ thuộc paging); `BotService.java:70-230` giữ legacy catalog, thêm `/discover`, install/remove idempotent với quyền/role/E2EE/block/quota 32. `BotCommandRouter.java:88-156` deterministic, ưu tiên builtin, qualified external route kể cả command list rỗng, notice chọn bot ổn định. `MessageService.java:395-460,620-640` chỉ enqueue cho source created eligible và `bot_updates` có UNIQUE `(bot_id, source_message_id)` nên retry không tạo update thứ hai. `BotDiscoveryIT` 4, `BotCommandRouterTest` 6, `BotMessageDispatchTest` 11, `ExternalBotConcurrencyIT` 5 xanh (root 03-05..06). Lưu ý WR-01: bot external đã disable vẫn tham gia tập ứng viên routing trước khi bị `NOT_ELIGIBLE` ở enqueue (xem Anti-Patterns). |
| 3 | 03-01..03: Danh tính HUMAN/BOT bền vững và schema chặn bot khỏi credential/roster/contact/block/installation của người; metadata/lịch sử built-in tương thích. | ✓ VERIFIED | `V49:17-87` thêm `users.account_kind` immutable (`users_account_kind_guard`), BOT bắt buộc suspended và credential-free; trigger `guard_human_user_reference`/`guard_human_owner_reference`/`guard_human_conversation_member`/`guard_human_relationship`/`guard_bot_registry_row`/`guard_conversation_bot_installation` (`V49:296-492`) khóa parent sorted `FOR SHARE`; seed helper_bot/dice_bot + 7 command khớp `BotCatalog`. `BotIdentityIT` 6, `BotHumanAuthIT` 3, `BotHumanCredentialGuardTest` 13, `BotHumanRelationshipGuardTest` 8, `BotHumanRelationshipsIT` 4 xanh (root 03-01..03); phase regression block/guard 17/17 xanh. |
| 4 | 03-04: Bot token high-entropy, chỉ lưu SHA-256, constant-time, header-only, không cache và recheck DB mỗi request; owner isolation, `getMe` là cổng Bot API duy nhất cho token. | ✓ VERIFIED | `BotTokenService.java:94-214`: `nxb_<botUuid>.<32 random bytes>`, digest 32 byte, `MessageDigest.isEqual`, `checkCurrentCredential` query DB mỗi lần (kind/EXTERNAL, enabled, deleted, owner HUMAN active, credential_generation). `BotTokenAuthFilter.java:59-118` từ chối `Authorization`/query token/duplicate header, giới hạn 64 KiB/512 KiB, trả no-store; `SecurityConfig.java:87-127` chain `@Order(1)` riêng cho `/api/v1/bot-api`, tắt auto-registration; `SecurityHeadersFilter.java:19-47` `Cache-Control: no-store` cho `/api/v1/bots/me` và `/api/v1/bot-api`. `BotTokenSecurityTest` 7 + `BotOwnerFlowIT` getMe/rotate/revoke cases xanh. |
| 5 | 03-06: Source/admission enqueue update durable, commit-ordered; retry/recursion/revocation/visibility/TTL/queue full được thực thi. | ✓ VERIFIED | `MessageService.java:331-460` dùng `sendStrictAdmission` + `MessageSendDispatcher` (tối đa 2 attempt, rollback khi tập cài đặt đổi); `BotSourceAdmission` capture/lock parent sorted và `validateReplyCapability`; `BotUpdateRepository.java:106-260,327-500` khóa bot `FOR NO KEY UPDATE` trước conversation để tăng `next_update_id` đúng commit order, lưu reference/revision/epoch (không plaintext), TTL mới nhất 24h, không enqueue lại source bot (recursion). `ExternalBotConcurrencyIT` 5 (gồm cross-chat commit ordering, rollback tái dùng ID, TTL/queue đầy) + `ExternalBotAdmissionIT` 4 xanh (root 03-06, 03-18). |
| 6 | SC3/BF-05: Polling bounded/exclusive với offset ACK, lease UUID, monotonic IDs và mode semantics qua request đồng thời/failure. | ✓ VERIFIED | `BotPollingService.java:139-330`: limit 1–100, timeout 0–30s, rate 120/phút, max 100 waiter, waiter không giữ DB connection khi chờ; `BotDeliveryRepository.java:122-228,466-517` áp offset ACK monotonic (không hồi sinh ACKED), acquire lease `timeout+10s`, `finalCheck` khóa credential/owner/mode/generation/lease và từ chối 409 khi lease/generation cũ. `ExternalBotLifecycleIT` 3, `ExternalBotFlowIT` 5 (gồm offset gap, exclusive lease, webhook mode waiters, body bounds), `BotPollingServiceTest` 9 xanh. Ghi chú vận hành WR-05: scheduler refresh dùng một thread nên có head-of-line risk khi tải lớn. |
| 7 | SC3/BF-06 (03-08..10): Cấu hình/status/xóa webhook, encrypted secret, destination HTTPS công khai pin DNS, worker durable fenced lease retry/backoff qua restart/failure. | ✓ VERIFIED | `BotWebhookService.java:107-240` set/delete/get cho owner và Bot API với `DROP/KEEP/REPLACE/CLEAR`, `dropPendingUpdates`, trả status thật không lộ secret; `WebhookSecretCipher.java:89-180` AES-256-GCM nonce 12 byte, TAG 128, AAD botId+keyVersion, fail-closed khi thiếu key; `WebhookDestinationPolicy.java:166-474` chỉ HTTPS công khai, port 443/8443, chặn IP/userinfo/query/fragment/local/private/mixed answers với DNS bounded 2 thread/2s/8 answer; `PinnedWebhookTransport.java:119-184,565-569` pin IP, giữ Host/SNI, `DefaultHostnameVerifier`, không redirect/retry/proxy; `BotWebhookWorker.java:154-405` global concurrency 4, one oldest per bot, lease 30s, claim generation, retry backoff/Retry-After cap 300s, HTTP ngoài transaction, ACK chỉ khi 2xx với lease/claim/delivery generation hiện tại. `WebhookSecretCipherTest` 6, `WebhookDestinationPolicyTest` 17, `PinnedWebhookTransportTest` 12, `BotWebhookControlIT` 5, `BotWebhookDeliveryIT` 9, `BotWebhookConcurrencyIT` 13 xanh (root 03-08..10). Lưu ý WR-04 (DNS trong transaction lúc cấu hình) và giới hạn runtime: HTTP/HTTPS thật chỉ được kiểm chứng bằng seam tổng hợp, cần Human Verification 3. |
| 8 | SC4/BF-07: Bot API `sendMessage` tạo reply durable bình thường có attribution, idempotency, reference hợp lệ, guard installation/privacy/E2EE/credential hiện tại trước dedup và không có quyền roster/read/streak human. | ✓ VERIFIED | `BotApiController.java:112-151` xác thực đủ trường và giới hạn mutation 60/phút rồi gọi `MessageService.sendExternalBotMessage`; `MessageService.java:542-612` validate text 1–4096, capture/lock parents, `validateReplyCapability` (credential generation, chat/source/reply, installation/membership epoch, revision, recall, expiry, DIRECT block, E2EE) trước dedup, trả `IDEMPOTENCY_KEY_REUSED` khi khác payload, replay cùng message_id khi trùng; `insertRestrictedMessage` ghi TEXT bình thường với seq/changeVersion/history/inbox/event nhưng không credit human member/read/streak và không enqueue lại. `ExternalBotFlowIT` reply guards, `ExternalBotConcurrencyIT` reply writer cases, `ExternalBotLifecycleIT` TTL/revoke/block/E2EE/rejoin fence xanh. Lưu ý WR-07: replay cùng `client_message_id` có thể báo reuse nếu displayName bot đổi giữa hai lần gọi (xem Anti-Patterns). |
| 9 | BF-08 (state, 03-11..13): Android dùng đúng protocol owner (camelCase routes/DTO/typed error), state owner scoped với generation/session fence, rule 100 command full-Unicode, fresh token/webhook secret transient, discovery tách khỏi installed metadata, local slash revalidation. | ✓ VERIFIED | `MyBotsApi.java:18-63` đúng 11 route; `OwnerBotDtos.java`/`FreshBotCredentialDto.java` copy/validate; `RetrofitMyBotsRepository.java` có cancellation/typed error; `MyBotsViewModel.java:171-214,1569-2050` tách list/detail/delivery/mutation generation + SessionStamp, clear mọi scope khi đổi session/host destroy; `FreshTokenEvent.java:1-134` take một lần + scrub trên background/dismiss/destroy/session; `WebhookSecretDraft.java` sở hữu char[] và scrub; `BotCommandsEditorRules.java` giới hạn 100 dòng Unicode; `BotsViewModel.java`/`SlashCommandRules.java` tách discovery khỏi confirmed installed và tính candidate local theo scope. Tests: `MyBotsRepositoryTest` 15, `MyBotsViewModelTest` 22, `BotCommandsEditorRulesTest` 9, `FreshTokenEventTest` 4, `WebhookSecretDraftTest` 6, `BotsViewModelTest` 27, `SlashCommandRulesTest` 12 xanh (03-17 XML; 03-11..13 roots). |
| 10 | BF-08 (native UI, 03-14..17): My Bots entry/list/create, màn quản lý 3 tab, native receipt + window/clipboard/secret-editor guard, chat discovery/help/slash ở hai chiều, EN/VI và navigation được nối thật. | ✓ VERIFIED (source/JVM/static) | `ProfileFragment.java:136-148` + `fragment_profile.xml:810` mở `MyBotsFragment`; `nav_main.xml:80-103` khai báo `myBotsFragment`, `botCreateBottomSheetFragment`, `botManageFragment(botId)`; `MyBotsFragment.java:52-170` list/create/load-more/retry/navigate; `BotCreateBottomSheetFragment.java:197-251` tạo bot + `FreshTokenEvent`/`BotTokenReceipt`; `BotManageFragment.java:1059-1265` nối controller tabs/commands/delivery/rotate/revoke/delete; `TokenWindowGuard.java` refcount `FLAG_SECURE`; `TokenClipboardGuard.java:31,87-155` sensitive clip + hạn 120s + chỉ xóa clip do mình sở hữu; `WebhookSecretEditorGuard.java`/`WebhookSecretDraft.java`; `BotsBottomSheetFragment.java:77-300` Installed/Discover và help; `ChatFragment.java:535-675,2960-2975` slash adapter/insertion + resume/metadata refetch; layout portrait/landscape có cùng binding IDs và slash list 192dp. EN/VI `bot_*`/`bot_token_*`/`bot_delivery_*` tồn tại; `check-android-strings.py`, `check-botfather-ui-contract.py` (765 checks) PASS; 03-17 XML 146 tests/0 lỗi, 03-19 145 tests/0 lỗi. Chưa chứng minh runtime thiết bị (Truth 12). Lưu ý WR-02/WR-03/WR-06. |
| 11 | SC6/BF-09: Gate unit/PostgreSQL/webhook/Android tập trung, examples chạy được, docs API/config/testing và GSD evidence đầy đủ; regression prior phase giữ nguyên. | ✓ VERIFIED (có cảnh báo tài liệu) | Evidence roots 03-01..19 có command/exit/log/XML; phase-level regression logs: server 116/116 PASS, block/guard 17/17 PASS, Android prior 56/56 PASS (`...-03-phase-gates`). 03-19 examples: `tools/bot-examples/{bot_client,polling_bot,webhook_bot,test_bot_examples}.py` 25 tests PASS (tôi chạy lại); `docs/architecture/botfather-external-bots.md`, `bots-slash-commands.md`, `api-contract.md`, `docs/quality/testing.md`, `bot-webhook-dependency.md`, `tools/bot-examples/README.md`, 19 SUMMARY + REVIEW tồn tại và khớp phần lớn source; APK debug hiện tại 49,048,232 byte, SHA-256 `6919ef36df1f4138e5a36aa08f3d7d398b0c9d9491f4bb0bb59ff061235e4175` khớp metadata 03-17/03-19. Cảnh báo tài liệu: bảng traceability BF trong `REQUIREMENTS.md` còn ghi “Planned; implementation pending”; `testing.md` còn ghi API checker “BLOCKED” dù checker đã sửa và PASS 267/267; docs nói key có trong `.env.example` nhưng hunk bị permission-block chưa áp; link checker báo 6 link “broken” nằm trong khối diff của `03-19-SUMMARY.md`, không phải đích docs thật (xem Anti-Patterns). |
| 12 | Device/runtime acceptance của UI owner/chat: light/night, portrait/landscape, IME, 200% font, TalkBack/DPAD, state restoration, clipboard/background expiry và luồng backend thật (owner create/rotate, discovery/installed refresh, poll/webhook delivery, block/E2EE/unavailable). | ? UNCERTAIN — WARNING | Source/XML/JVM/static gate đạt (Truth 10) nhưng không có device/emulator/AVD; `docs/quality/testing.md:100-120` và 03-17/03-19 SUMMARY ghi rõ các mục này pending, không được coi là pass. Không có screenshot, chứng nhận hay tin nhắn/push/deployment thật. Cần Human Verification 1–3; đây là thiếu bằng chứng runtime, không phải thiếu source/wiring. |
| 13 | Regression Phase 1/2 không bị phá bởi Phase 3. | ✓ VERIFIED | Phase gates chạy lại sau Phase 3: server prior suites 116/116 (BotCommands, BotMessageDispatch, MessageService, MessageBroadcastListener, AskServiceStampede, SummaryCacheWinnerOptOut, SummaryService), block/guard 17/17, Android prior 56/56 (AskViewModel 14, SummaryViewModel 27, ChatComposerEdit 2, ChatComposerLayout 3, ChatMenuPolicy 10). `02-UAT.md` vẫn pending 2 test Phase 2 (không phải regression mới; không được đóng thay). |

**Score:** 12/13 truths verified. Không có truth FAILED/BLOCKER; một truth (device runtime) UNCERTAIN — WARNING cần kiểm tra người dùng. Không có override, deferred item hay gap blocker.

### Deferred Items

Không có. Phase 3 là phase cuối trong milestone và không có phase sau để hoãn mục nào. `02-UAT.md` là acceptance của Phase 2, được ghi riêng ở Human Verification 4 chứ không phải deferred item của Phase 3.

### Required Artifacts

| Artifact | Expected | Status | Details |
|---|---|---|---|
| `server/src/main/resources/db/migration/V49__dynamic_bot_registry.sql` | Schema đầy đủ + guard SQL | ✓ VERIFIED | 492 dòng; `account_kind` immutable, `bots`, `bot_commands` seed built-in, epochs, `bot_delivery`, `bot_updates`, `bot_credential_operations`, 8 trigger guard sorted `FOR SHARE`; `check-migrations-immutable.py` PASS trong gate 03-01. |
| `server/src/main/java/com/nexachat/bot/BotOwnerService.java` | Owner lifecycle atomic | ✓ VERIFIED | Create/update/commands/rotate/revoke/delete/với lock order users→bot, owner isolation, generation fences; được `BotOwnerController` và `BotApiController` gọi thật. |
| `server/src/main/java/com/nexachat/bot/BotTokenService.java` | Token/digest/admission | ✓ VERIFIED | 32-byte random, SHA-256, constant-time, DB fresh check; không cache, không đọc token hash trong projection. |
| `server/src/main/java/com/nexachat/bot/security/BotTokenAuthFilter.java` | Isolated bot principal | ✓ VERIFIED | Header-only, reject Authorization/query/duplicate, body bound, no-store; gắn vào chain `@Order(1)` riêng. |
| `server/src/main/java/com/nexachat/bot/BotRegistryRepository.java` | Projection SQL thật | ✓ VERIFIED | Catalog/discover/installed/commands/delivery counts từ bảng thật; không zero/status giả. |
| `server/src/main/java/com/nexachat/bot/BotCommandRouter.java` | Routing hiện tại/deterministic | ✓ VERIFIED | Dùng installed snapshot + authoritative commands; built-in fallback; notice có key xác định; caveat WR-01. |
| `server/src/main/java/com/nexachat/bot/BotSourceAdmission.java` | Captured parents/guards | ✓ VERIFIED | Capture bounded, lock sorted, revalidate epochs/revision/blocks/E2EE; dùng bởi send/poll/webhook. |
| `server/src/main/java/com/nexachat/bot/BotUpdateRepository.java` | Queue/capability ordered | ✓ VERIFIED | Commit-ordered `next_update_id`, unique source, ACK/retry/drop/cleanup/pending; dùng bởi polling và worker. |
| `server/src/main/java/com/nexachat/bot/BotPollingService.java` + `BotDeliveryRepository.java` | Polling exclusive/bounded | ✓ VERIFIED | Lease UUID, offset ACK, waiters bounded, refresh DB; `finalCheck` đầy đủ; xem WR-05. |
| `server/src/main/java/com/nexachat/bot/delivery/BotWebhookService.java` | Owner/Bot webhook control | ✓ VERIFIED | Config/status/delete/secret action/drop pending/generation bump; không trả secret. |
| `server/src/main/java/com/nexachat/bot/delivery/WebhookSecretCipher.java` | Secret AES-GCM | ✓ VERIFIED | AES-256-GCM, nonce 12, key version AAD botId; fail-closed; `WebhookSecretCipherTest` 6. |
| `server/src/main/java/com/nexachat/bot/delivery/WebhookDestinationPolicy.java` + `PinnedWebhookTransport.java` | Public HTTPS + pinning | ✓ VERIFIED | Chặn private/reserved/IP/local, DNS bounded, pin IP + verify original host, no redirect/proxy; tests 17 + 12. |
| `server/src/main/java/com/nexachat/bot/delivery/BotWebhookWorker.java` | Durable fenced worker | ✓ VERIFIED | Order, lease/generation, backoff, restart retention, privacy admission sau DNS; tests delivery 9 + concurrency 13. |
| `server/src/main/java/com/nexachat/message/MessageService.java` | Restricted reply writer | ✓ VERIFIED | `sendExternalBotMessage` guard trước dedup, reply bình thường không credit human; caveat WR-07. |
| `server/src/main/java/com/nexachat/bot/BotApiController.java` | Bot API exact contract | ✓ VERIFIED | 9 method snake_case, body bound, mutation rate limit, TRACE method reject; API checker 267/267. |
| `android/app/src/main/java/com/nexachat/feature/bot/owner/{MyBotsApi,OwnerBotDtos,RetrofitMyBotsRepository,MyBotsViewModel}.java` | Owner API/state | ✓ VERIFIED | Route/DTO khớp server; scoped generation/session; typed cancel/error; tests 15 + 22 xanh. |
| `android/app/src/main/java/com/nexachat/feature/bot/owner/{FreshTokenEvent,BotTokenReceipt,TokenWindowGuard,TokenClipboardGuard,WebhookSecretDraft,WebhookSecretEditorGuard}.java` | Transient secret/token guards | ✓ VERIFIED | Consume-once, FLAG_SECURE refcount, sensitive clipboard 120s, scrub mọi exit; tests 4+10+9+8+6+6; caveat WR-02/WR-06. |
| `android/app/src/main/java/com/nexachat/feature/bot/owner/{MyBotsFragment,BotCreateBottomSheetFragment,BotManageFragment,BotCommandEditorAdapter,BotOwnerListAdapter}.java` | Native owner UI | ✓ VERIFIED (source/JVM) | Nối navigation, list/create/manage 3 tab, receipt; runtime thiết bị pending (Truth 12). |
| `android/app/src/main/java/com/nexachat/feature/bot/{BotsBottomSheetFragment,BotsViewModel,RetrofitBotRepository,SlashCommandRules,SlashCommandAdapter}.java` + `ChatFragment.java` | Discovery/help/slash UI | ✓ VERIFIED (source/JVM) | Installed/Discover tách biệt, slash local + insertion; 03-17 XML 146 tests; runtime thiết bị pending. |
| `android/app/src/main/res/{layout,layout-land}/*` + `values/strings.xml` + `values-vi/strings.xml` | UI contract + EN/VI | ✓ VERIFIED | UI contract 765 checks PASS; Android strings PASS; bố cục hai chiều cùng IDs/binding. |
| `tools/bot-examples/{bot_client,polling_bot,webhook_bot,test_bot_examples}.py` + `README.md` | Runnable examples | ✓ VERIFIED | Stdlib-only, SQLite durable, returned-prefix ACK, receiver trước 2xx; 25 tests PASS (chạy lại hôm nay). |
| `docs/architecture/{botfather-external-bots,bots-slash-commands,api-contract}.md`, `docs/quality/{testing,bot-webhook-dependency}.md` | Docs API/config/testing | ✓ VERIFIED (cảnh báo) | Nội dung khớp source phần lớn; còn 3 điểm stale/low-accuracy nêu ở Anti-Patterns. |
| `tools/checks/check-botfather-ui-contract.py`, `check-api-contract.py`, `check-android-strings.py` | Static gates | ✓ VERIFIED | Chạy lại hôm nay đều exit 0; API 267/267, UI 765 checks. |
| `.env.example` | Ghi key webhook mẫu | ⚠️ PARTIAL | Hunk blank `NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY=` bị `Read(.env.*)` deny nên chưa áp; key/behavior đã ghi trong architecture doc + docker-compose committed. Không phải must-have artifact, xem WARNING. |

### Key Link Verification

| From | To | Via | Status | Details |
|---|---|---|---|---|
| `BotOwnerController` | `BotOwnerService` | JWT principal + `@AuthenticationPrincipal` | ✓ WIRED | Mọi route gọi service với ownerId; service recheck active HUMAN dưới lock. |
| `BotOwnerController` | `BotWebhookService` | owner webhook routes | ✓ WIRED | PUT/DELETE/GET delivery gọi service thật; không stub. |
| `BotTokenAuthFilter` | `BotTokenService` | `checkCurrentCredential` | ✓ WIRED | Filter trong chain bot-api gọi DB mỗi request; test 401/403 no-store. |
| `BotApiController` | `BotPollingService` | `startPoll` | ✓ WIRED | `getUpdates` trả Immediate hoặc DeferredResult thật từ service. |
| `BotApiController` | `MessageService` | `sendExternalBotMessage` | ✓ WIRED | `sendMessage` tạo reply thật qua restricted writer; response dựng từ `MessageResponse` + profile hiện tại. |
| `MessageService` | `BotUpdateRepository` | `enqueueExternalUpdate` → `enqueue` | ✓ WIRED | Chỉ gọi khi source tạo mới, route External và capture eligible; atomic trong transaction gửi. |
| `MessageService` | `BotSourceAdmission` | capture/validate/lock | ✓ WIRED | Dùng ở send, poll materialize và webhook admission; epoch/revision/block/E2EE thật. |
| `BotPollingService` | `BotDeliveryRepository` + `BotUpdateMaterializer` | lease/finalCheck/materialize | ✓ WIRED | Lease/offset/candidate/materialize thật; `BotPollingServiceTest` + `ExternalBotFlowIT` chứng minh. |
| `BotWebhookWorker` | `WebhookDestinationPolicy` → `PinnedWebhookTransport` → `WebhookSecretCipher` | DNS ngoài tx → admission → decrypt → HTTPS | ✓ WIRED | `processBot` gọi tuần tự thật; `BotWebhookDeliveryIT`/`ConcurrencyIT` quan sát HTTP seam, lease fence, retry. |
| `BotWebhookWorker` | `BotUpdateRepository` + `BotDeliveryRepository` | `ack`/`retry`/`dropClaimed` + `markSuccess`/`markFailure` | ✓ WIRED | Fenced bởi leaseId/claimGeneration/deliveryGeneration; stale 2xx trả 0 hàng. |
| `BotModule` / `MyBotsApi` / `RetrofitMyBotsRepository` | `MyBotsViewModel` | Hilt Retrofit owner JWT | ✓ WIRED | Repository gọi 11 route; VM dùng handle/cancellation; tests repository 15 + VM 22. |
| `ProfileFragment` → `MyBotsFragment` → `BotManageFragment` | `MyBotsViewModel` | navigation + controller/ViewModel | ✓ WIRED | `fragment_profile.xml` row, `nav_main.xml` destination + `botId`; `BotManageFragment` nối controller thật. |
| `BotCreateBottomSheetFragment` / `BotManageFragment` | `FreshTokenEvent` → `BotTokenReceipt` | receipt channel + scope/session | ✓ WIRED | Cả hai nơi gọi `show` với scope/session/foreground; cleanup on background/destroy/session. |
| `ChatFragment` | `BotsBottomSheetFragment` / `BotsViewModel` / `SlashCommandRules` | listener + observer + local rules | ✓ WIRED | Kết quả sheet revalidate conversation/session/username, insertion không auto-send; resume/owner metadata refetch. |
| `tools/bot-examples/*` | Bot API routes | `X-NexaChat-Bot-Token`, HTTPS loopback opt-in | ✓ WIRED | `bot_client.py` gọi 9 method đúng path/body; `polling_bot.py` ACK prefix; `webhook_bot.py` commit-before-2xx; 25 tests. |
| `docs/*` | source/routes | static checks | ✓ WIRED | `check-api-contract.py` 267/267; `check-android-strings.py` PASS; UI contract 765 PASS. |

### Data-Flow Trace (Level 4)

| Artifact | Data Variable | Source | Produces Real Data | Status |
|---|---|---|---|---|
| `MyBotsFragment` / `BotManageFragment` | list/detail/delivery state | `MyBotsViewModel` → `RetrofitMyBotsRepository` → `/api/v1/bots/me` → `BotOwnerService`/`BotWebhookService` SQL | Có; query thật `bots`/`bot_commands`/`bot_delivery`/`bot_updates` | ✓ FLOWING |
| `BotsBottomSheetFragment` | installed/confirmed + discovery pages | `BotsViewModel` → `RetrofitBotRepository` → `BotService`/`BotRegistryRepository` SQL | Có; installed snapshot và `discover` keyset thật, không dùng discover thay installed | ✓ FLOWING |
| `ChatFragment` slash panel | candidates | `BotsViewModel.confirmed` + `SlashCommandRules.suggestions` | Có; command definitions từ `bot_commands` server, revalidate scope | ✓ FLOWING |
| Bot API `getUpdates` | updates list | `BotApiController` → `BotPollingService` → `BotDeliveryRepository`/`BotUpdateRepository`/`BotUpdateMaterializer` → message rows | Có; materialize từ dữ liệu message hiện tại, không snapshot plaintext | ✓ FLOWING |
| Bot API `sendMessage` | message response | `MessageService.sendExternalBotMessage` → `BotSourceAdmission.validateReplyCapability` → `messages` insert/read-back + event | Có; reply persisted, broadcast event + history/inbox bình thường | ✓ FLOWING |
| Webhook worker | HTTP body | `captureDueWebhookHeads` → `claimOldestWebhook` → `admitWebhook` → `WebhookSecretCipher.decrypt` → `PinnedWebhookTransport` | Có; update payload từ materializer hiện tại; secret header thật | ✓ FLOWING |
| `BotTokenReceipt` | token text/action | `FreshTokenEvent` (RAM) → secure window + clipboard guard | Có; token thật từ response create/rotate một lần; không lưu bền | ✓ FLOWING |
| `docs/quality/testing.md` | evidence table | Evidence roots + summaries | Có; đa số khớp, 3 mục stale nêu dưới | ⚠️ PARTIAL (doc drift) |

### Behavioral Spot-Checks

Chạy lại hôm nay, chỉ đọc/nhanh, không khởi động service, không sửa state:

| Behavior | Command | Result | Status |
|---|---|---|---|
| BotFather UI source contract | `python tools/checks/check-botfather-ui-contract.py` | PASS: 765 checks, exit 0 | ✓ PASS |
| API route/DTO contract | `python tools/checks/check-api-contract.py` | checked 267 controller routes vs 267 entries: 0 missing, 0 stale, exit 0 | ✓ PASS |
| Android strings parity/format | `python tools/checks/check-android-strings.py` | PASS: no issues in `android\app\src\main\res`, exit 0 | ✓ PASS |
| Runnable bot examples contract | `python -m pytest tools/bot-examples/test_bot_examples.py -q` | 25 passed, 27 subtests passed, exit 0 | ✓ PASS |
| Markdown links | `python tools/checks/check-markdown-links.py` | FAIL exit 1: 6 broken, tất cả trong khối diff của `03-19-SUMMARY.md` (`architecture/*`, `../README.md`, `operations/e2ee-preview.vi.md`), không phải link docs thật; 369 link/183 file | ⚠️ WARNING |
| debug APK identity | `sha256sum android/app/build/outputs/apk/debug/app-debug.apk` | 49,048,232 bytes; SHA-256 `6919ef36df1f4138e5a36aa08f3d7d398b0c9d9491f4bb0bb59ff061235e4175` khớp 03-17/03-19 metadata | ✓ PASS |
| Phase regression server | log `regression-server-prior.log` | 116 tests, 0 failures/errors/skipped; BUILD SUCCESS | ✓ PASS |
| Phase regression block/guard | log `regression-block-guard.log` | 17 tests, 0 failures/errors/skipped; BUILD SUCCESS | ✓ PASS |
| Phase regression Android | log `regression-android-prior.log` + 5 XML | 56 tests, 0 failures/errors/skipped; BUILD SUCCESSFUL | ✓ PASS |
| 03-17 Android focused XML | sum `TEST-*.xml` root 03-17 | 14 class, 146 tests, 0 failures/errors/skipped | ✓ PASS |
| 03-18 integrated XML | `task1-gate1-attempt2`, `task1-gate2-attempt1`, `task2-gradle-attempt2` | ExternalBotAdmissionIT 4, ExternalBotLifecycleIT 3, BotOwnerIntegrationTest 4, 0 failures/errors/skipped | ✓ PASS |

Không chạy lại Maven/PostgreSQL/Android suite rộng để tránh trùng lặp và lạm phát số liệu; các kết quả server focused nêu trong Truths lấy từ evidence roots/log của từng plan và phase gates đã lưu.

### Probe Execution

N/A — không có probe script nào được PLAN/SUMMARY khai báo và không tồn tại `scripts/*/tests/probe-*.sh` trong repo.

### Requirements Coverage

Đối chiếu frontmatter `requirements:` của cả 19 PLAN với `.planning/REQUIREMENTS.md`. Cả 9 ID đều được ít nhất một PLAN tham chiếu (BF-01: 9 plan, BF-02: 13, BF-03: 11, BF-04: 4, BF-05: 5, BF-06: 8, BF-07: 4, BF-08: 9, BF-09: 19) và được đánh dấu `[x]` trong REQUIREMENTS. Không có requirement bị orphan.

| Requirement | Source Plan | Description | Status | Evidence |
|---|---|---|---|---|
| BF-01 | 03-01..04, 11, 15, 16, 18, 19 | Owner đăng ký bot unique, profile bền vững, credential một lần, owner isolation | ✓ SATISFIED | T1, T3, T4, T10; `BotOwnerService.createBot`, V49, `BotOwnerFlowIT` create/isolation. |
| BF-02 | 03-01..04, 09, 10, 11, 12, 14..19 | Token hash, bot-API-only, no-cache; rotate/revoke/delete với current credential/lifecycle | ✓ SATISFIED | T1, T4, T7, T10; `BotTokenService`, `BotTokenAuthFilter`, rotate/revoke/delete fences; caveat WR-02/WR-06 Android receipt edge. |
| BF-03 | 03-01, 04, 05, 07, 11, 12, 15, 17..19 | Command validated/bền vững; catalog/help/suggestions/routing dùng cùng definition, giữ built-in | ✓ SATISFIED | T2, T3, T10; V49 `bot_commands`, `BotRegistryRepository.commands`, router, UI discovery/slash; caveat WR-01 disabled-bot routing. |
| BF-04 | 03-05, 06, 18, 19 | Command eligible enqueue update durable/ordered; retry/recursion/visibility | ✓ SATISFIED | T2, T5; `MessageService` dispatch, `BotUpdateRepository.enqueue`, `ExternalBotConcurrencyIT`/`AdmissionIT`. |
| BF-05 | 03-07, 09, 10, 18, 19 | Poll bounded, monotonic ID, offset ACK, exclusive/mode | ✓ SATISFIED | T6; `BotPollingService`, `BotDeliveryRepository.acquirePollLease/finalCheck`; caveat WR-05 scheduler scale. |
| BF-06 | 03-08..10, 18, 19 | Webhook config/status/removal + cleanup; fenced lease, retry/backoff, HTTPS công khai bounded | ✓ SATISFIED | T7; service/cipher/policy/transport/worker + 6 test classes; caveat WR-04 DNS in tx; real deployment chuyển Human Verification 3. |
| BF-07 | 03-06, 07, 18, 19 | `sendMessage` reply attributed durable, idempotency, reference, installation/privacy/E2EE/credential guard, không quyền human | ✓ SATISFIED | T8; `MessageService.sendExternalBotMessage`, `insertRestrictedMessage`, reply guard ITs; caveat WR-07 renamed-bot replay. |
| BF-08 | 03-11..18, 19 | Android My Bots owner/token/commands/delivery; discovery/help/slash metadata động EN/VI + lifecycle fence | ? NEEDS HUMAN (automated satisfied) | T9, T10 VERIFIED; T12 device/runtime UNCERTAIN — cần Human Verification 1–2. |
| BF-09 | Tất cả 19 plan | Gate unit/PostgreSQL/webhook/Android, examples chạy được, docs API/config/testing, GSD evidence đầy đủ | ✓ SATISFIED (cảnh báo) | T11, T13; evidence roots, 25 example tests, phase gates, docs/summaries/REVIEW; cảnh báo doc drift và `.env.example` blocked. |

### Anti-Patterns Found

Không có `TBD`/`FIXME`/`XXX` trong các file Phase 3 thay đổi (quét toàn bộ `git diff --name-only e752ef51c..HEAD`); không có `@Disabled`/`@Ignore`/`assumeTrue` trong 38 file test Phase 3; không thấy stub rỗng/return hardcoded trong các artifact chính (các nhánh rỗng hợp lệ là empty-state UI và test seam).

| File / vị trí | Pattern | Severity | Impact |
|---|---|---|---|
| `server/src/main/java/com/nexachat/bot/BotCommandRouter.java:88-96` (kèm `BotService.java:256-280`) | WR-01: router không lọc `enabled`; bot external disabled vẫn vào candidate/ambiguity, sau đó bị `NOT_ELIGIBLE` và tạo SYSTEM notice thay vì fallback built-in | ⚠️ WARNING (advisory, chưa fix) | Edge routing/UX sai cho bot đã disable; không phá enqueue/durability. |
| `android/.../owner/BotManageFragment.java:299-304,420-457` + `MyBotsViewModel.java:265-296,1398-1405` | WR-02: rotate hoàn tất khi app background xóa token nhưng không hiện `bot_token_lost` | ⚠️ WARNING | Owner có thể mất token mới mà không được cảnh báo; token cũ đã bị thu hồi. |
| `android/.../owner/BotManageFragment.java:194-204,1541-1544,1573-1576,...` | WR-03: sau mutation uncertain, các control bị disable và nút Retry không hiện vì `confirmed != null`; phải chọn bot khác rồi quay lại | ⚠️ WARNING | Recovery UX khó; không có đường refresh trực tiếp ở màn quản lý. |
| `server/.../delivery/BotWebhookService.java:106-127,149-180` | WR-04: `resolveWebhookUrl()` (DNS bounded tới 2s) chạy trong `@Transactional` khi set webhook | ⚠️ WARNING | Giữ JDBC connection/transaction lâu, cạn pool dưới tải. |
| `server/.../bot/BotPollingService.java:130-137,246-309` + `BotDeliveryRepository.java:27,197-204` | WR-05: scheduler refresh đơn luồng xử lý toàn bộ waiter/DB tuần tự | ⚠️ WARNING | Head-of-line blocking, lease `timeout+10s` có thể gây 409 dưới tải chậm. |
| `android/.../owner/BotTokenReceipt.java:96-104` | WR-06: khi `active` trả `false` mà không `event.dismiss()`/loss notice | ⚠️ WARNING | Edge ca token còn trong RAM tới GC và owner mất token không cảnh báo. |
| `server/.../message/MessageService.java:570-606` | WR-07: idempotency replay so sánh nội dung chứa `displayName` hiện tại của bot | ⚠️ WARNING | Rename bot giữa lần gửi và retry cùng `client_message_id` gây `IDEMPOTENCY_KEY_REUSED` dù payload giống. |
| `server/.../delivery/BotWebhookService.java` GET, `BotOwnerService.java` GET | IN-01: đọc thuần vẫn lấy `FOR SHARE` lock | ℹ️ INFO | Có thể chặn mutation đồng thời không cần thiết. |
| `server/.../bot/BotUpdateRepository.java:236-250` vs V49 `expires_at > created_at` | IN-02: `sourceExpiresAt <= now()` có thể vi phạm CHECK khi nguồn hết hạn cùng transaction | ℹ️ INFO | Edge trả 500 thay vì ineligible. |
| `BotUpdateRepository`, `BotService.replyFor`, `WebhookDestinationPolicy:130-133` | IN-03: code/unused branch còn sót | ℹ️ INFO | Dọn dẹp; không ảnh hưởng hành vi. |
| `.planning/REQUIREMENTS.md:69-79` | Bảng traceability BF vẫn ghi “Planned; implementation pending” dù checkbox `[x]` và ROADMAP ghi complete | ⚠️ WARNING (doc drift) | Dễ gây hiểu sai trạng thái; cần cập nhật bảng. |
| `docs/quality/testing.md:70` | Ghi `check-api-contract.py` “BLOCKED exit 1” là trạng thái hiện tại, trong khi commit `f27f16e68` đã sửa regex TRACE và checker PASS 267/267 (tôi chạy lại) | ⚠️ WARNING (doc stale) | Evidence table lỗi thời, chưa ghi rõ blocker đã giải quyết. |
| `docs/architecture/botfather-external-bots.md:471-472` | Nói key được ghi blank trong `.env.example`, nhưng hunk chưa được áp do deny rule `.env.*` | ⚠️ WARNING (doc inaccurate) | Tài liệu khẳng định file chưa thực sự chứa key; cần áp hunk ở quyền root hoặc sửa câu chữ. |
| `03-19-SUMMARY.md` diff block (6 dòng) | Link checker báo 6 relative link “broken” vì quét link trong khối diff của SUMMARY, không phải link docs thật | ⚠️ WARNING (checker/doc artifact) | Có thể cải thiện checker hoặc tránh markdown-link syntax trong diff snippet. |
| `docs/quality/testing.md:100-120` + 03-17/03-19 SUMMARY | Ghi rõ device/runtime acceptance pending | ⚠️ WARNING (human) | Phải giữ pending, không chuyển thành pass khi chưa có thiết bị. |

### Human Verification Required

#### 1. Owner BotFather native flow trên thiết bị

**Test:** Trên device/emulator thật, đi từ Profile → My Bots → Create bot; thử token receipt (copy, đóng, rời màn hình, xoay màn hình, background, hết 120s); mở bot detail và thử Profile/Commands (100 dòng Unicode)/Delivery, rotate/revoke/delete, webhook secret editor; thử trạng thái lỗi/uncertain rồi refresh/reconcile.
**Expected:** Danh sách/chi tiết hiển thị dữ liệu xác nhận; token chỉ hiện một lần ở foreground, copy/rời màn hình/background đều scrub và có thông báo lost khi cần; command dài/Unicode lưu đúng; delivery lưu/xóa an toàn; secret không xuất hiện lại; recover được sau lỗi/uncertain; không lộ token/secret trong log, state hay ảnh chụp nền; đúng light/night, 200% font, IME, TalkBack/DPAD.
**Why human:** JVM/static/APK không chạy FragmentManager, window flags, clipboard thật, lifecycle/process death hay backend thật; không có device/emulator/AVD.

#### 2. Conversation discovery/help/slash trên thiết bị ở hai chiều

**Test:** Trên DIRECT và GROUP, mở Bots sheet → Installed/Discover, tìm/paging, Enable/Disable, Commands/help; gõ `/` và chọn suggestion; thử arguments Unicode, mention, reply draft, rotate màn hình, background/resume, đổi conversation/session; kiểm tra trạng thái ADMIN/non-ADMIN, E2EE, block, bot disabled/unavailable, quota 32.
**Expected:** Installed dùng metadata xác nhận đầy đủ; Discover phân trang không thay installed; chọn lệnh chỉ điền composer, không tự gửi/enable; giữ argument/mention/reply; slash panel nằm trên composer ở cả portrait/landscape; focus trở về composer, TalkBack/DPAD thao tác được; state cũ không rò sang chat/session mới.
**Why human:** Không thể chứng minh fit layout, keyboard/IME, font scale, focus/announcement hay restoration bằng JVM/XML/static check.

#### 3. External bot thật với deployment/receiver HTTPS

**Test:** Chạy `polling_bot.py` và `webhook_bot.py` với backend thật có `NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY` hợp lệ và HTTPS receiver công khai; gửi lệnh từ chat đã cài, nhận update, gửi reply, thử retry/restart, đổi polling↔webhook, offset ACK, receiver lỗi/redirect/TLS/DNS.
**Expected:** Nhận đúng update của chat đã cài; reply được gắn tên bot và lưu/hiển thị bình thường; polling ACK offset đúng; webhook gửi secret header, retry/backoff, không giao trùng sau restart; đổi mode không mất/ACK sai update; destination không công khai/redirect bị chặn.
**Why human:** Workspace chưa có deployment thật, receiver HTTPS công khai, DNS/TLS ngoài, push hay tin nhắn bên thứ ba; hiện chỉ có PostgreSQL thật + seam tổng hợp.

#### 4. Phase 2 device acceptance (`02-UAT.md`)

**Test:** Hoàn tất 2 test đang pending trong `.planning/phases/02-bots-slash-commands/02-UAT.md`.
**Expected:** Bots/help/slash flow + restored sheet và runtime layout/accessibility của Phase 2 đạt như mô tả.
**Why human:** `02-UAT.md` status `testing`, passed 0, pending 2; Phase 3 không được tính là đã đóng các mục này.

### Gaps Summary

Không có BLOCKER hay truth FAILED. Toàn bộ code/SQL/test/docs logistics của Phase 3 tồn tại, được nối thật và có evidence focused gates + phase-level regression xanh. Có một truth UNCERTAIN (device/runtime acceptance) nên `status: human_needed`: chưa có thiết bị/emulator/AVD, chưa chạy deployment/receiver HTTPS thật, và `02-UAT.md` của Phase 2 vẫn pending. Ngoài ra còn 7 cảnh báo hành vi/khôi phục từ `03-REVIEW.md` (0 critical; review-fix chưa chạy) và 4 điểm tài liệu/config drift nhỏ (REQUIREMENTS traceability, testing.md stale BLOCKED, câu chữ `.env.example`, link checker trong SUMMARY). Các điểm này không làm phase goal thất bại nhưng nên được xử lý trước khi coi là hoàn tất vận hành.

---

_Verified: 2026-12-23T12:33:04Z_
_Verifier: Claude (gsd-verifier)_
