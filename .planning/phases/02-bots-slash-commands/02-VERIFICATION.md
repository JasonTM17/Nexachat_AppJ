---
phase: 02-bots-slash-commands
verified: 2026-12-22T12:08:00Z
status: human_needed
score: 11/12 must-haves verified
requirements_verified: 6/7 automated; BOT-05 needs runtime acceptance
overrides_applied: 0
human_verification:
  - test: "Hoàn tất luồng Bots/help/slash và khôi phục sheet trên Android thật, ở portrait và landscape."
    expected: "Enable/disable cập nhật trạng thái xác nhận; help/suggestion giữ argument, mention và reply; lựa chọn không tự gửi; sau Send có một phản hồi mang tên bot; rotation/restoration không chèn lệnh vào phạm vi cũ hoặc che composer."
    why_human: "02-03 PLAN có must-have về safe layout/state và restored sheets. JVM, XML và APK chứng minh cấu trúc/logic nhưng không chạy FragmentManager, IME và thao tác view thực tế; không có device/emulator/AVD."
  - test: "Kiểm tra keyboard, 200% font, light/night và TalkBack/DPAD trên các bề mặt Bots."
    expected: "Close, Enable/Disable, Commands, Use, Open Bots và Send luôn thao tác được; text không bị mất; focus trở về composer; tên lệnh đầy đủ và kết quả mutation được thông báo đúng một lần."
    why_human: "Programmatic views và static a11y scan không chứng minh kích thước vùng chạm, clipping, focus hoặc announcement lúc chạy. Đây là kiểm tra chất lượng UI được PLAN/UI-SPEC nêu rõ."
---

# Phase 2: Bots and Slash Commands — Verification Report

**Phase Goal:** Members can discover and enable useful bots in a conversation, choose or type slash commands, and receive correctly attributed durable replies through the existing chat transport.

**Verified:** 2026-12-22T12:08:00Z
**Status:** human_needed
**Re-verification:** No — kiểm chứng độc lập lần đầu.

## Phương pháp và phạm vi

Đọc STATE, PROJECT, REQUIREMENTS, ROADMAP, CONTEXT, RESEARCH, UI-SPEC, đúng bốn PLAN/SUMMARY, backend/Android review và fix reports, UI re-audit, FINAL-GATES và verification Phase 1. Không có verification Phase 2 trước đó, AGENTS.md hay thư mục skill cục bộ. Không có override. Phase không dùng MVP mode.

Giữ nguyên sáu success criteria của ROADMAP; hợp nhất các PLAN truth trùng ý và giữ sáu chi tiết bổ sung bên dưới. Kiểm tra mã thực tế, caller, SQL, test assertions, XML và log gốc; SUMMARY chỉ dùng để tìm hiện vật. `gsd-tools query roadmap.get-phase 2 --raw` trả về nguyên văn phần roadmap, vì vậy sáu criteria được lấy trực tiếp từ ROADMAP. `roadmap.analyze` xác nhận không có phase sau Phase 2 để chuyển gap sang deferred.

Không sửa source/test/shared metadata, không commit, không khởi động service hay chạy lại suite rộng. Chạy lại các check nhanh chỉ đọc và một tiến trình JShell gọi engine đã biên dịch. Read/Write tool chuyên biệt không được expose; đọc bằng command và tạo riêng báo cáo bằng patch.

## Goal Achievement

### Observable Truths

| # | Truth và nguồn hợp đồng | Status | Evidence |
|---|---|---|---|
| 1 | An authenticated catalog exposes built-in bot profiles and their supported commands; authorized users can install and remove bots per conversation. SC1; 02-01 truth 1; 02-03 truth 1. | VERIFIED | `BotController.java:16-35` yêu cầu principal trên cả bốn route. `BotService.java:39-67` đọc role hiện tại, khóa user trước conversation, kiểm tra ADMIN/E2EE/own-block và INSERT ON CONFLICT/DELETE. `BotCatalog` có hai profile và bảy command definitions thật. `BotFlowIT` kiểm tra JWT, outsider, role, idempotency và DTO qua MockMvc/PostgreSQL. |
| 2 | Plain text `/command` and `/command@bot arguments` route only to installed bots; unsupported or ambiguous commands produce useful guidance without breaking ordinary messages. SC2; 02-01 truth 2. | VERIFIED | `BotCommands.java:13-62` parse anchored 1–32 ký tự, giới hạn 10,000, normalize Locale.ROOT, chỉ xét installed input; một handler hoặc một guidance. `BotService.java:108-111` lấy installation thật từ SQL rồi lọc catalog. Bảy unit cases và JShell độc lập chứng minh echo/UTC/ambiguity/no-installed; ordinary/malformed text giữ nguyên. |
| 3 | Bot replies persist as identifiable chat messages with normal ordering, history, inbox and realtime delivery; retries produce one reply and bots never process bot replies recursively. SC3; 02-01 truths 3–4. | VERIFIED | `MessageService.java:356-363` replay trước dispatch; `:441-446` chỉ dispatch created eligible source; `:452-463` private reply writer có key từ source+bot, TEXT, replyTo, revision, pointer và ordinary event. `MessageBroadcastListener.java:55-94` AFTER_COMMIT gửi topic/inbox. `BotConcurrencyIT` quan sát hai REST/STOMP SQL waiters, kiểm tra đúng hai row/event, key/revisions/read watermark và rollback. Bot caller bị từ chối ở `MessageService.java:302-304`; không có event listener gọi bot engine. |
| 4 | Android provides a Bots entry, installation controls, command help and filtered suggestions when typing `/`; choosing a suggestion fills the composer and preserves arguments. SC4; 02-02 truth 3; 02-03 truth 2. | VERIFIED | `ChatFragment.java:532-558,618-629,643-675,2191-2218` nối menu/Open Bots/sheet/results/suggestions/insertion. `BotsBottomSheetFragment.java:132-160,178-190` có management và help gating. `SlashCommandRules.java:47-95` dùng definitions server, installed/available, target prefix và explicit replacement range. Tám rule tests kiểm tra text output và `MentionDraft.afterEdit`, không chỉ grep. |
| 5 | Membership, group management roles, blocks, encrypted conversations, disabled bots and concurrent retries are enforced with regression evidence and Vietnamese/English strings. SC5; 02-03 truth 3; 02-04 truth 2. | VERIFIED | Membership/ADMIN đọc lại sau conversation lock; caller-block và internal either-direction block tách riêng (`BotService.java:78-98`). E2EE/suppressed/expired/attachment/bot sources bị gate (`MessageService.java:443-446`). `BotFlowIT` có 13 API/SQL cases, gồm peer-block privacy và bot roster bypass. `BotConcurrencyIT` có retry và hai uninstall orders. EN/VI `bot_*` tồn tại, checker chạy độc lập PASS. |
| 6 | Backend tests, disposable PostgreSQL integration tests and Android build/JVM tests pass; usage and extension documentation and GSD summaries are recorded. SC6; 02-04 truths 3–4. | VERIFIED | XML/log gốc độc lập xác nhận 73 backend feature + 26 AI regression + 77 Android = 176 scoped tests, không failure/error/skip. API/strings/links/a11y checks chạy lại đạt. APK hiện tại 50,971,645 bytes; log assembleDebug cuối BUILD SUCCESSFUL. Bốn SUMMARY, review/fix/UI/final reports và guide/API/testing/index hiện hữu, nội dung khớp source. Combined Maven verify đã thất bại vì native memory; bounded recovery thành công được phân biệt rõ bên dưới. |
| 7 | Bots cannot sign in, alter the human membership roster, process encrypted or blocked traffic, or advance a human read watermark across a received reply. 02-01 truth 5, chi tiết thêm. | VERIFIED | V47 tạo suspended credential-free identities và no-credentials constraint; V48 cấm hai IDs trong conversation_members; DIRECT/GROUP shared validators dùng `BotCatalog.isBot`. Auth filter từ chối suspended token; `BotFlowIT` thử JWT bot và mọi public roster path. Private writer không gọi read/streak; source chỉ advance tới source seq. BotConcurrencyIT assert read seq < reply seq và hai human members. SELECT độc lập xác nhận V47/V48 và bốn constraints đã validated. |
| 8 | Bot management and slash suggestions use the server's catalog and confirmed installation/permission state. 02-02 truth 1, chi tiết thêm. | VERIFIED | Hilt `BotModule` tạo BotApi từ Retrofit hiện hữu và repository thật. `RetrofitBotRepository` gọi GET/PUT/DELETE, verify/copy DTO; `BotsViewModel.complete` chỉ thay confirmed khi success. Sheet và chat đọc cùng parent-scoped ViewModel, không có hardcoded installed catalog. Source đến SQL được trace ở Level 4. |
| 9 | Loading, refresh, mutation, failure and retry preserve the last confirmed state and cannot be overwritten by an obsolete callback. 02-02 truth 2, chi tiết thêm. | VERIFIED | `BotsViewModel.java:116-172` serialize mutation/request identity và preserve confirmed khi failure; `:196-204` fence queued snapshots bằng version/session. Fake callbacks cố ý bỏ qua cancel; 13 ViewModel tests kiểm tra late GET vs mutation, retry, queued load/reset/success, NOT_ADMIN và E2EE. Sheet pending copy dùng loading trước confirmed role (`BotsBottomSheetFragment.java:194-204`), không còn thông báo sai quyền. |
| 10 | Switching conversation or session and canceling requests prevents old bot state from reaching the current chat. 02-02 truth 4, chi tiết thêm. | VERIFIED | `BotsViewModel.java:87-106,158-172,175-204,211-236,257-272` clear/cancel và kiểm tra generation/conversation/session trong queued publication, dùng TokenRefresher atomic admission. Chat result listener kiểm tra conversation/session/installation/command và private insertion kiểm tra lại identity. Fake queued/session-closing tests assert state thật; sheet view observer gắn view lifecycle. |
| 11 | Commands use the existing offline send path, with visible bot attribution in received replies and no interference with mentions, replies or attachments. 02-03 truth 4, chi tiết thêm. | VERIFIED | Selection chỉ chỉnh composer/MentionDraft và focus (`ChatFragment.java:643-675`), không gọi send. `viewModel.send()` vẫn nằm ở handler Send/IME hiện hữu. Slash @token đóng human mention picker (`:690-701`); eligibility đóng edit/recording/attachment/E2EE/block. Bot reply là TEXT qua normal history/Room/adapter, mang display name và prefix `Helper Bot (@helper_bot)` hoặc `Dice Bot (@dice_bot)` nên DIRECT vẫn nhận diện được. Tests assert argument/mention ranges và history senderDisplayName. |
| 12 | Portrait/landscape, restored sheets and view destruction retain safe layout/state; new controls use current theme, bilingual copy and accessible targets. 02-03 truth 5, chi tiết thêm. | UNCERTAIN — WARNING | Hai layout có cùng IDs và constraint chain; sheet dùng saved arguments/expanded state/shared ViewModel; listener/adapter bị tháo ở `ChatFragment.java:3012-3025`, view refs clear ở sheet `:256-260`; 48dp/64dp targets và semantic theme có trong source. APK/JVM/static scan đạt nhưng không chạy Android views/FragmentManager/IME: fit, focus, restoration và runtime accessibility chưa có bằng chứng thiết bị. Cần mục Human Verification 1–2, không phải thiếu source/wiring. |

**Score:** 11/12 truths verified. Không có truth FAILED/BLOCKER; một truth UNCERTAIN cần quyết định/kiểm tra người dùng. Không có override hoặc deferred item.

### Required Artifacts

L1/L2 helper trả 20/20 artifacts pass qua bốn PLAN (6+5+5+4); kiểm tra thủ công thêm L3 và L4. L1/L2 tự động không được dùng làm bằng chứng wiring.

| Artifact | Expected | Status | Details |
|---|---|---|---|
| `server/src/main/resources/db/migration/V47__conversation_bots.sql` | Stable sender/installation schema | VERIFIED | Narrow credential constraints, two seeds, foreign keys và composite PK; Flyway V47 thành công. |
| `server/src/main/resources/db/migration/V48__bot_membership_boundary.sql` | Human roster boundary | VERIFIED | CHECK loại hai IDs; SQL bypass test và SELECT convalidated=true. |
| `server/src/main/java/com/nexachat/bot/BotCatalog.java` | Immutable profiles/commands | VERIFIED | API và command router dùng cùng definitions; không orphaned. |
| `server/src/main/java/com/nexachat/bot/BotCommands.java` | Parser, routing, useful handlers | VERIFIED | Engine thật được BotService gọi; echo/help/start/time/roll có output bounded, deterministic. |
| `server/src/main/java/com/nexachat/bot/BotService.java` | Current authorization and installation | VERIFIED | Controller gọi service; SQL parametrized cho state/mutation; MessageService gọi MANDATORY replyFor. |
| `server/src/main/java/com/nexachat/bot/BotController.java` | Authenticated four-route API | VERIFIED | Route/principal/DTO khớp API contract và Android Retrofit. |
| `server/src/main/java/com/nexachat/message/MessageService.java` | Atomic normal reply pipeline | VERIFIED | BotService được Spring inject; private writer dùng normal repository/pointer/event và source transaction. |
| `server/src/test/java/com/nexachat/bot/BotFlowIT.java` | Actual DB/API behavior | VERIFIED | 13 cases qua MockMvc/SQL, current XML zero failures/errors/skips. |
| `server/src/test/java/com/nexachat/bot/BotConcurrencyIT.java` | Real concurrent schedules | VERIFIED | Four actual PostgreSQL tests quan sát pg_blocking_pids, committed rows/events/key/revisions. |
| `android/app/src/main/java/com/nexachat/feature/bot/BotApi.java` | Four Retrofit routes | VERIFIED | Repository/Hilt dùng interface thật; JSON fields khớp server. |
| `android/app/src/main/java/com/nexachat/feature/bot/{BotDto,ConversationBotsDto,BotRepository,RetrofitBotRepository,BotModule}.java` | Validated data/repository/DI | VERIFIED | DTO invalid fail closed; immutable copies; real network calls và injected repository. |
| `android/app/src/main/java/com/nexachat/feature/bot/BotsViewModel.java` | Confirmed scoped state | VERIFIED | Chat/sheet cùng dùng; cancellation/session/generation/queued publication có thực thi và tests. |
| `android/app/src/main/java/com/nexachat/feature/bot/SlashCommandRules.java` | Filter/insertion | VERIFIED | Chat và help gọi; installed-only/available, max12, bounded replacement/caret. |
| `android/app/src/test/java/com/nexachat/feature/bot/BotsViewModelTest.java` | Lifecycle/race behaviors | VERIFIED | 13 tests fake callbacks/queued executor, current XML green. |
| `android/app/src/test/java/com/nexachat/feature/bot/SlashCommandRulesTest.java` | Input/output and mentions | VERIFIED | Eight tests, actual MentionDraft offsets/output/eligibility, current XML green. |
| `android/app/src/main/java/com/nexachat/feature/bot/BotsBottomSheetFragment.java` | Discover/manage/help | VERIFIED | Dynamic confirmed catalog render, real mutation and guarded fragment result; runtime acceptance pending. |
| `android/app/src/main/java/com/nexachat/feature/bot/SlashCommandAdapter.java` | Qualified wrapping rows | VERIFIED | Chat constructs/submits adapter; callback edits composer; 64dp/wrap/focus/Enter; runtime acceptance pending. |
| `android/app/src/main/java/com/nexachat/feature/chat/ChatFragment.java` | Reachable flow and lifecycle | VERIFIED | configureBots/menu/Open Bots/observer/results/send pipeline all connected. |
| `android/app/src/main/res/{layout,layout-land}/fragment_chat.xml` | Matching slash panel | VERIFIED | Same binding IDs, mention→slash→attachment stack, bounded list and 48dp Open Bots; fit needs device. |
| `android/app/src/main/res/{values,values-vi}/strings.xml` | Bilingual feature copy | VERIFIED | Additive bot_* keys referenced by feature; independent parity check PASS. |
| `docs/architecture/bots-slash-commands.md` | Usage/security/extension | VERIFIED | Qualified examples/two bots/constraints/limits match source; reachable from index/API/testing. |
| `docs/architecture/api-contract.md` | Exact API inventory | VERIFIED | Four routes and DTOs; independent checker 183/183, no missing/stale. |
| `docs/quality/testing.md` | Runnable scoped commands | VERIFIED | Bounded Maven/Gradle commands and actual DB/device limits; linked guide. |
| `docs/README.md` | Guide index | VERIFIED | Real guide link present, feature-only link commit abc491df exists; user edits preserved. |

### Key Link Verification

| From | To | Via | Status | Details |
|---|---|---|---|---|
| BotController | BotService | authenticated principal | WIRED | All four endpoint methods call service with caller; current role rechecked on mutations. |
| MessageService | BotService | created eligible human source | WIRED | Spring setter injection and guarded `replyFor` inside @Transactional send. |
| MessageService | MessageCreatedEvent/listener | normal reply insert/revision/pointer | WIRED | Event registered after source; listener AFTER_COMMIT fans topic and per-user inbox. |
| BotModule | RetrofitBotRepository | authenticated Retrofit/Hilt | WIRED | provideBotApi/provideBotRepository are real @Provides @Singleton methods. |
| BotsViewModel | BotRepository | cancellable scoped load/mutation | WIRED | load/setInstalled callbacks update confirmed; cancel/session/queue checks are substantive. |
| SlashCommandRules | ConversationBotsDto | available/installed metadata | WIRED | Helper's case-sensitive pattern `installed` falsely returned 2/3 for plan02. Actual `state.isAvailable()`, `state.getBots()` and `bot.isInstalled()` at rules :48-59 prove connection; tests verify excluded uninstalled candidates. No override needed. |
| ChatFragment | BotsBottomSheetFragment | overflow/Open Bots/results | WIRED | Both entry points call showBots; lifecycle listener validates result scope/metadata. |
| ChatFragment | BotsViewModel | view lifecycle shared observer | WIRED | initialize/current state/observer drive panel; sheet gets parent ViewModel. |
| ChatFragment | SlashCommandRules | text/caret/eligibility/replacement | WIRED | TextWatcher/mention refresh and removed pre-draw listener; insertion updates draft/mentions. |
| BotConcurrencyIT | MessageService | real REST/STOMP transactions | WIRED | MockMvc REST dispatcher and actual STOMP controller hit same send; SQL overlap observed. |
| api-contract.md | BotController | API checker | WIRED | Independent 183 route/contract parity. |
| docs/README.md | bots-slash-commands.md | architecture index | WIRED | Link checker verifies real target; guide contains implementation contract. |

Manual Level 3 confirms **12/12 links WIRED**, including the helper false negative. No NOT_WIRED/PARTIAL connection.

### Data-Flow Trace (Level 4)

| Artifact | Data Variable | Source | Produces Real Data | Status |
|---|---|---|---|---|
| BotsBottomSheetFragment | state.confirmed.bots/installed/canManage | parent BotsViewModel → RetrofitBotRepository → conversation GET/PUT/DELETE → BotService SQL | Yes; metadata + actual conversation_bots/current role | FLOWING |
| ChatFragment slash panel | candidates/latest.confirmed | Same confirmed DTO → SlashCommandRules → adapter.submit | Yes; installed state and actual server command definitions; no empty hardcoded props | FLOWING |
| SlashCommandAdapter | items | ChatFragment computed candidates | Yes; List.of initial state is overwritten on submit, valid empty branches have Open Bots | FLOWING |
| Chat incoming bot reply | durable MessageResponse content/sender/replyTo/seq | private reply writer → messages → history/event/inbox → existing chat transport | Yes; ordinary TEXT persisted with distinct bot UUID/name/prefix | FLOWING |
| Catalog API | BotDto profiles/commands | BotCatalog immutable definitions | Yes; deliberate real built-in product catalog, not a fake response placeholder | FLOWING |

Không có HOLLOW_PROP, STATIC fallback thay thế dữ liệu thật, DISCONNECTED hay ORPHANED artifact.

### Behavioral Spot-Checks

Chạy một tiến trình `C:/Program Files/Java/jdk-23/bin/jshell.exe --feedback concise --class-path server/target/classes`, đưa ba assertions vào stdin; hoàn tất **7.96 giây**, exit 0, không exception. Không ghi file/service/state ứng dụng.

| Behavior | Command/assertion | Result | Status |
|---|---|---|---|
| Qualified echo + visible authorship | BotCommands.respond(fixedUUID,fixedInstant,"/echo@helper_bot Xin chào",BotCatalog.all()) exact output | PASS_ECHO_ATTRIBUTION | PASS |
| Time uses immutable source | respond(...,"/time",...).content contains fixed 2026-12-22T10:20:30Z | PASS_IMMUTABLE_TIME | PASS |
| Ambiguous help / no-installed routing | Both catalog guidance contains qualified dice help; empty installed list returns empty | PASS_ROUTING_BOUNDARIES | PASS |
| Active schema boundaries | `docker exec nexachat-gsd-bots-01a29cc3 psql ... -c SELECT...` | V47/V48 success=true; four identity/roster constraints validated=true; 1.68s | PASS |

### Probe Execution

Không có probe shell được PLAN/SUMMARY khai báo, không có thư mục scripts/probe-*.sh và đây không phải migration-tooling phase yêu cầu probe contract. **SKIPPED — no declared shell probes.** Các PASS ở trên do verifier chạy engine thật, không lấy từ narration. Không thay thế một probe đã được khai báo.

### Bằng chứng kiểm thử và build

Đọc XML gốc trong `server/target/{surefire-reports,failsafe-reports}` và `android/app/build/test-results/testDebugUnitTest`; đối chiếu test source và log `%TEMP%/nexachat-bots-{final-verify,final-recovery,ai-regression-final,ai-android-regression-final,ui-copy-final}.log`.

| Suite | Tests được xác minh độc lập | Evidence |
|---|---:|---|
| BotCommandsTest / BotMessageDispatchTest | 7 / 3 | Current Surefire XML và normal compile gate log |
| MessageServiceTest / MessageBroadcastListenerTest | 33 / 8 | XML gốc còn trong target; read/streak/send/broadcast source đã trace |
| BotFlowIT / BotConcurrencyIT / MessageTransportIdempotencyIT | 13 / 4 / 5 | Current Failsafe XML và normal/recovery log; real PostgreSQL |
| AskServiceStampedeTest / SummaryCacheWinnerOptOutTest / RagContextRaceIT | 13 / 6 / 7 | Current XML và bounded final regression log BUILD SUCCESS |
| BotsViewModelTest / SlashCommandRulesTest | 13 / 8 | Current Android XML |
| ChatComposerEditPresentationTest / ChatComposerLayoutContractTest / ChatMenuPolicyTest | 2 / 3 / 10 | Current Android XML; structural test không chứng minh runtime rendering |
| AskViewModelTest / SummaryViewModelTest | 14 / 27 | Current Android XML, final regression BUILD SUCCESSFUL |
| **Tổng độc lập** | **176** | **73 backend feature + 26 backend AI + 36 Android feature + 41 Android AI; zero failures/errors/skips, không đếm rerun** |

Các review/fix records báo cáo thêm **64 relationship unit tests** (ConversationServiceTest, DirectConversationCreatorTest, GroupServiceTest). Không tìm thấy XML/log gốc riêng của gate đó sau lookup hẹp ở task-prefix TEMP/root target; class files hiện hữu không đủ chứng minh pass. Vì vậy **240 là tổng đã được executor/review báo cáo; 176 là tổng verifier xác nhận độc lập**, không dùng SUMMARY để nâng con số. 73 backend feature đã xác nhận vẫn có meaningful API/SQL/transport/permission coverage đầy đủ cho phase.

Normal Maven gate biên dịch current main/resources và 421 test files, chạy green bot units/flow trước khi native-memory exhaustion ở context thứ ba; log kết thúc **BUILD FAILURE**. Không tuyên bố combined lifecycle passed. Bounded recovery độc lập theo log/XML chạy bốn concurrency + năm transport cases **BUILD SUCCESS**; AI bounded regression cũng BUILD SUCCESS. SELECT verifier xác nhận V47/V48 đang applied/validated. Không có assertion failure còn tồn tại trong các suite scoped đã hoàn thành.

APK `android/app/build/outputs/apk/debug/app-debug.apk` có **50,971,645 bytes**, LastWriteTimeUtc **2026-12-22T11:51:17Z**. Log cuối `nexachat-bots-ui-copy-final.log` ghi **BUILD SUCCESSFUL in 1m 13s**, sau source/resource commit 62584975. APK existence/log không được coi là bằng chứng device interaction.

Fast checks verifier tự chạy đều exit 0: API **183/183**, strings **PASS**, docs **79 relative links / 0 broken**, diff-check **PASS**, a11y **0 ERROR / 7 new baseline-relative warnings outside Bots**. GSD drift records là nonblocking; không dùng chúng làm bằng chứng đạt goal.

### Requirements Coverage

| Requirement | Source Plan | Description | Status | Evidence |
|---|---|---|---|---|
| BOT-01 | 01,02,03,04 | Authenticated profiles/descriptions/commands | SATISFIED | Truths 1,8; actual controller/catalog/DTO/repository/sheet and catalog JWT test. |
| BOT-02 | 01,02,03,04 | Member list; authorized idempotent install/remove; membership/E2EE | SATISFIED | Truths 1,5,7,8; current role and SQL PK/locks; API and uninstall schedules. |
| BOT-03 | 01,02,03,04 | Plain/qualified slash routing, bounds and guidance | SATISFIED | Truths 2,4,11; real parser/filter/insertion and independent output spot-checks. |
| BOT-04 | 01,03,04 | Attributed durable ordered history/realtime/inbox; retry once | SATISFIED | Truths 3,7,11; row/key/revision/history/read/event assertions; AFTER_COMMIT listener. |
| BOT-05 | 02,03,04 | Android management/help/filter/insert/states/lifecycle | NEEDS HUMAN — WARNING | Source/rules/state/wiring implemented and automated truths 4,8–11 verified. 02-03 safe layout/restored-sheet/accessibility truth 12 needs real Android acceptance. |
| BOT-06 | 01,02,04 | Permission/encryption/recursion/block/concurrency regressions | SATISFIED | 73 independently confirmed backend feature + 21 bot Android cases; actual DB schedules, bot JWT/roster/private-block and queued session tests. |
| BOT-07 | 03,04 | EN/VI, usage/API/extension docs and GSD evidence | SATISFIED | Bilingual checker and source refs; guide/docs/index/API check; four exact summaries, independent reviews/fixes/UI/gates and this verification. Limits/provenance explicit. |

Tất cả BOT-01…BOT-07 trong REQUIREMENTS đều có ít nhất một PLAN khai báo. Không có requirement ORPHANED. Pending checkbox/STATE/ROADMAP progress là metadata chưa được orchestrator cập nhật, không phải bằng chứng implementation thiếu.

### Anti-Patterns Found

Scan 36 phase-modified source/test/resource/doc files từ `git diff --name-only 4f51889da HEAD`, cộng kiểm tra các empty/null branch trong bot packages. Không có TBD/FIXME/XXX chưa gắn issue, TODO/HACK unfinished behavior, empty handler hay console-only implementation. Những null/empty DTO defaults, missing/invalid query branches và adapter initial state là fail-closed/valid initialization, được real API/submission paths thay thế.

| File | Line | Pattern | Severity | Impact |
|---|---|---|---|---|
| BotsBottomSheetFragment.java | 131,157,223-227 | Description dùng BodyMedium/secondary text thay cho BodyLarge/on-surface UI-SPEC | WARNING nhỏ | Khác token thiết kế; không có bằng chứng mất nội dung/chức năng. UI re-audit ghi 21/24. |
| BotsBottomSheetFragment.java | 58-59 | Lề ngang sheet 24dp thay cho 16dp | WARNING nhỏ | Khác hợp đồng spacing; source vẫn dùng resource token. Runtime fit chưa được chứng nhận. |
| 02-UI-SPEC.md | Checker Sign-Off | Formal UI checker approval còn pending | INFO | Không khai báo là gate chức năng trong roadmap/PLAN; không coi re-audit là formal sign-off. |
| Existing chat/resources/docs | Various | placeholder/search/encrypted/deleted message terms | INFO | Product hint/redacted preview có chủ đích, không phải bot stub. |
| Existing XML outside Bots | Static scan | Seven maxLines warnings relative to baseline | INFO | Không thuộc surfaces Bots; scan hiện tại không có ERROR. |

Disconfirmation xác minh ba khả năng sai: (1) signed bot JWT/roster endpoints — actual API/SQL tests cùng V48 chặn; (2) duplicate source/reply chỉ có mocked tests — real PostgreSQL waiter/rollback/history assertions tồn tại; (3) old GET/session có thể thắng queued UI — fake ignored-cancel/queued/session-closing tests kiểm tra state và source có atomic fence.

Một test dễ bị diễn giải quá mức là `ChatComposerLayoutContractTest`: nó parse XML constraints, không thao tác view, vì vậy không dùng để đóng truth 12. Một đường lỗi chưa có isolated end-to-end fault injection riêng là DB failure ngay trong private bot reply insert/read-back; source transaction sẽ rollback và actual rollback test chứng minh pair/event atomicity, nhưng không tuyên bố đã inject từng JDBC failure. Đây là giới hạn coverage, không thiếu must-have. Không dùng prior-review clean hoặc task completion để tự động PASS.

### Human Verification Required

#### 1. Luồng thực tế và restored sheet — đóng truth 12 / BOT-05

**Test:** Trên device/emulator, trong DIRECT và GROUP, mở More → Bots, enable helper/dice, mở Commands → Use, nhập `/` và lọc target. Chèn vào draft có Unicode argument, mention và reply; gửi bằng Send hiện hữu. Disable, thử no-installed/no-match/Open Bots; đổi orientation và khôi phục sheet/draft, đổi conversation hoặc session. Kiểm tra thêm group member/E2EE/unavailable state.

**Expected:** Chỉ confirmed installation cập nhật UI; chọn không tự gửi; arguments/mentions/reply không hỏng; một durable reply có tên bot sau Send; disabled help không chèn; rotation/restoration không duplicate selection hoặc dùng phạm vi cũ; composer/controls không bị panel che ở hai orientation.

**Why human:** Functional wiring/data/state có bằng chứng source và JVM; toàn bộ Android view/FragmentManager/IME user flow chưa chạy do không có device/emulator/AVD. Must-have 02-03 nêu safe layout/state, không thể chứng minh fit/restoration interaction bằng compile hay grep.

#### 2. Bố cục và accessibility lúc chạy

**Test:** Giữ keyboard mở, bật font 200%, light/night; thao tác Close/Retry/Enable/Disable/Commands/Use/Open Bots bằng TalkBack và DPAD/Enter, rồi chọn một slash row.

**Expected:** Text/controls không clipping hoặc mất thao tác; focus và keyboard trở về composer; đầy đủ qualified command được đọc một lần; successful mutation announcement không phát lại khi render idle/help hoặc rotate; vùng chạm đủ dùng.

**Why human:** Programmatic view sizing/scroll/focus/announcement không có runtime evidence; static accessibility scan kiểm tra một phần XML. UI-SPEC cho phép ghi pending khi thiếu thiết bị; báo cáo giữ pending này và không cáo buộc source thiếu.

### Gaps Summary và quyết định gate

Không có blocking implementation gap, MISSING/STUB/HOLLOW artifact hoặc NOT_WIRED link. Tính năng built-in đáp ứng sáu roadmap criteria bằng code và executable evidence; một PLAN truth về runtime safe layout/restored sheets/accessibility còn UNCERTAIN. Theo decision tree verifier, **human_needed** có ưu tiên so với passed khi Human Verification Required không trống. Orchestrator cần giữ gate người dùng cho hai kiểm tra trên; chưa được ghi toàn phase passed hay device certification.

External webhooks/hosting/public Telegram Bot API nằm ngoài scope đã định trong CONTEXT/PROJECT; không phải missing requirement. Copied/forwarded plain slash resent là lệnh mới vì API không có origin metadata, đã được docs nêu chính xác. Không có phase sau để defer vấn đề. Không triển khai production/push/PR. Test-container cleanup, shared completion metadata và residue từ worktree cleanup bị automatic approval review chặn thuộc orchestrator; verifier không sửa/xóa chúng.

---

_Verified: 2026-12-22T12:08:00Z_
_Verifier: gsd-verifier_
