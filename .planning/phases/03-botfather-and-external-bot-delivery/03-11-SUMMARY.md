---
phase: 03-botfather-and-external-bot-delivery
plan: "11"
subsystem: android-owner-client
tags: [android, retrofit, moshi, owner-api, dto, cancellable-callback, typed-errors, transient-credential, no-auto-retry]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "10"
    provides: Durable webhook delivery/retry/current-generation owner contract
  - phase: 03-botfather-and-external-bot-delivery
    plan: "04"
    provides: Owner JWT API, one-time fresh credential and idempotency semantics
provides:
  - Exact camelCase owner Retrofit routes under /api/v1/bots/me with nullable boxed DTOs
  - Separate transient fresh credential DTO with redacted toString and one-shot token consume
  - Cancellable JWT owner repository with typed status/code/details/retry-after failures
  - Uncertain create/rotate reconciliation markers and no automatic mutation retry
  - Transient webhook secret clearing and focused MockWebServer protocol tests
affects: [03-12, 03-14, 03-15, 03-16]
tech-stack:
  added: []
  patterns:
    - Reflective Moshi owner beans use boxed nullable fields and verifiedCopy checks so missing/null contract fields are rejected before state publication
    - FreshBotCredentialDto is isolated from ordinary models, redacts toString and consumes the raw token once without repository caching
    - Cancellable Retrofit callbacks use a synchronized gate so cancelled calls cannot publish success/failure; webhook request secrets clear on completion/cancellation
    - Command body preflight measures serialized UTF-8 bytes (512 KiB) and field codepoints while other owner bodies stay at 64 KiB
    - Failure carries HTTP status, wire code, safe details map, retry-after and uncertain/reconcile flags without server message text
key-files:
  created:
    - android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsApi.java
    - android/app/src/main/java/com/nexachat/feature/bot/owner/OwnerBotDtos.java
    - android/app/src/main/java/com/nexachat/feature/bot/owner/FreshBotCredentialDto.java
    - android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsRepository.java
    - android/app/src/main/java/com/nexachat/feature/bot/owner/RetrofitMyBotsRepository.java
    - android/app/src/test/java/com/nexachat/feature/bot/owner/MyBotsRepositoryTest.java
  modified:
    - android/app/src/main/java/com/nexachat/feature/bot/BotModule.java
key-decisions:
  - Parse the owner error envelope directly in RetrofitMyBotsRepository to retain safe details (for example botId/field) while still using ApiCalls.parseFailure for retry-after and the existing Retrofit/OkHttp JWT/TokenRefresher stack.
  - Treat network loss/408/5xx on mutations as uncertain reconciliation failures and expose requiresReconcile for TOKEN_ALREADY_ISSUED/BOT_IDEMPOTENCY_CONFLICT; never auto-retry create or rotate.
  - Allow nullable owner description to match the current server schema while requiring intact page/profile/command/delivery structure on verified copies.
  - Keep NetworkModule BASIC logging and Authorization redaction untouched; no new dependency was added.
requirements-completed: [BF-01, BF-02, BF-03, BF-06, BF-08, BF-09]
duration: ~7min
completed: 2026-12-23
---

# Phase 03 Plan 11: Android Owner DTOs/API/Repository and Typed Errors Summary

**Exact camelCase owner API/DTOs with cancellable JWT repository, transient secrets/fresh credentials, typed failures and no automatic mutation retry.**

## Performance

- **Duration:** ~7 min
- **Started:** 2026-12-23T09:41:14Z
- **Completed:** 2026-12-23T09:48:05Z
- **Tasks:** 2/2 completed
- **Files modified:** 7 unique owned paths (6 created, 1 modified)

## Accomplishments

- Added `MyBotsApi` with exact owner JWT routes under `/api/v1/bots/me` for list/create/get/patch/commands/rotate/revoke/delete/webhook put/delete/delivery, including `Idempotency-Key`, cursor/limit and `dropPendingUpdates` query contracts.
- Added `OwnerBotDtos` reflective Moshi beans with exact camelCase fields, boxed nullable status/count/timestamp fields, verified copy checks, request beans, command/profile codepoint bounds and 64 KiB/512 KiB body constants.
- Added `FreshBotCredentialDto` as a separate transient credential type with redacted `toString`, one-shot `takeToken()` consumption and no cache/storage.
- Added `MyBotsRepository` with typed `Failure` (kind, HTTP status, wire code, safe details, retry-after, offline/uncertain/reconcile helpers) and cancellable callbacks.
- Added `RetrofitMyBotsRepository` using the existing Retrofit/TokenRefresher stack, synchronized cancellation gate, body-size/field preflight, safe error mapping, no automatic retry and webhook secret cleanup.
- Bound `MyBotsApi` and `MyBotsRepository` in `BotModule` using the existing Hilt singleton/Retrofit/Moshi seams; `NetworkModule` BASIC logging and Authorization redaction remain untouched.
- Added 15 focused JVM tests covering exact routes/bodies/headers, max-Unicode and fully escaped 100-command payloads, invalid/oversized local rejection, fresh credential consume/redaction, webhook secret clearing, typed 4xx/5xx failures, 409 details, uncertain create/rotate, offline read and cancellation suppression.

## Task Commits

Each task was committed atomically on owned paths only:

1. **Task 1: Exact verified owner DTO/API** - `f81e478c1` (feat)
2. **Task 2: Cancellable JWT repository/typed errors** - `86f6f725f` (feat)

_`03-11-SUMMARY.md` is committed separately with `docs(03-11): complete ... summary`. No STATE.md, ROADMAP.md, REQUIREMENTS.md, other plans or unrelated dirty baseline files were staged or committed._

## Files Created/Modified

- `android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsApi.java` - Exact owner Retrofit routes.
- `android/app/src/main/java/com/nexachat/feature/bot/owner/OwnerBotDtos.java` - Owner page/profile/delivery/commands/request beans, verification, field/byte contract helpers.
- `android/app/src/main/java/com/nexachat/feature/bot/owner/FreshBotCredentialDto.java` - Separate transient one-time credential parse/consume DTO with redacted `toString`.
- `android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsRepository.java` - Cancellable owner repository contract and safe typed `Failure`.
- `android/app/src/main/java/com/nexachat/feature/bot/owner/RetrofitMyBotsRepository.java` - Cancellation gate, body preflight, error details/retry-after mapping, no auto retry, secret clearing.
- `android/app/src/main/java/com/nexachat/feature/bot/BotModule.java` - Hilt providers for owner API and repository.
- `android/app/src/test/java/com/nexachat/feature/bot/owner/MyBotsRepositoryTest.java` - 15 MockWebServer protocol/error/cancellation tests.

## Verification and Gate Evidence

Evidence root: `C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-11-01a29cc3`.

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 verify gate (attempt 1, failed, preserved) | `android/gradlew.bat -p android :app:compileDebugJavaWithJavac --console=plain` | FAIL exit 1; `IOException` catch unreachable in Moshi `toJson` helper | `task1-compile-attempt1-command.txt`, `task1-compile-attempt1.log`, `task1-compile-attempt1-exit.txt` |
| Task 1 verify gate (attempt 2, current source) | `android/gradlew.bat -p android :app:compileDebugJavaWithJavac --console=plain` | PASS exit 0; BUILD SUCCESSFUL | `task1-compile-attempt2-command.txt`, `task1-compile-attempt2.log`, `task1-compile-attempt2-exit.txt` |
| Task 2 verify gate (attempt 1, failed, preserved) | `android/gradlew.bat -p android :app:testDebugUnitTest --tests "com.nexachat.feature.bot.owner.MyBotsRepositoryTest" :app:compileDebugJavaWithJavac --console=plain` | FAIL exit 1; test method name started with a digit | `task2-gate-attempt1-command.txt`, `task2-gate-attempt1.log`, `task2-gate-attempt1-exit.txt` |
| Task 2 verify gate (attempt 2, failed, preserved) | Same focused command with quoted filter | FAIL exit 1; Gradle reported no tests found for the quoted include through `cmd //c` | `task2-gate-attempt2-command.txt`, `task2-gate-attempt2.log`, `task2-gate-attempt2-exit.txt` |
| Task 2 verify gate (attempt 3, failed tests, preserved) | Same focused gate with `--info` and unquoted class filter | FAIL exit 1; 15 tests ran, 2 JSON key-order assertions failed (implementation correct; tests overly order-sensitive) | `task2-gate-attempt3-command.txt`, `task2-gate-attempt3.log`, `task2-gate-attempt3-exit.txt` |
| Task 2 verify gate (attempt 4, failed compile, preserved) | Focused gate with unquoted class filter | FAIL exit 1; test helper generic inference compile error | `task2-gate-attempt4-command.txt`, `task2-gate-attempt4.log`, `task2-gate-attempt4-exit.txt` |
| Task 2 verify gate (attempt 5, passing) | `android/gradlew.bat -p android :app:testDebugUnitTest --tests com.nexachat.feature.bot.owner.MyBotsRepositoryTest :app:compileDebugJavaWithJavac --console=plain` | PASS exit 0; BUILD SUCCESSFUL; 15 tests, 0 failures, 0 errors, 0 skipped | `task2-gate-attempt5-command.txt`, `task2-gate-attempt5.log`, `task2-gate-attempt5-exit.txt`, `task2-gate-attempt5-results.xml` |
| Diff check | `git diff --check` on exact owned paths | PASS exit 0 | `diff-check.txt` |

Passing test classes: `com.nexachat.feature.bot.owner.MyBotsRepositoryTest` (15 tests). No broader suite expansion was run. Tests need no backend DB/device.

## Decisions Made

- Retain safe error details by parsing the owner error envelope with Moshi, while still using `ApiCalls.parseFailure` for retry-after extraction and the existing Retrofit/OkHttp JWT/TokenRefresher client. `ApiCalls.Failure` itself does not expose details, so the repository uses its own synchronized cancellation gate and typed failure.
- Preflight serialized UTF-8 JSON bytes before sending: 512 KiB only for PUT commands, 64 KiB for create/patch/webhook; command field codepoints mirror current server validation while the server remains authoritative for uniqueness/quota.
- Treat mutation network loss/408/5xx as uncertain and require explicit reconciliation; `TOKEN_ALREADY_ISSUED` and `BOT_IDEMPOTENCY_CONFLICT` carry safe `botId`/field details with no server message text and no auto retry.
- Allow nullable owner description and delivery timestamps/error code per server schema while validating mode/url invariants and required profile/command fields.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 3 - Blocking compile] Unreachable `IOException` catch in Moshi encoding helper**
- **Found during:** Task 1 compile attempt 1
- **Issue:** `JsonAdapter.toJson` on Moshi 1.15 does not declare checked `IOException`, so multi-catch failed compilation.
- **Fix:** Catch `RuntimeException` only in the encoding helper.
- **Files modified:** `android/app/src/main/java/com/nexachat/feature/bot/owner/RetrofitMyBotsRepository.java`
- **Verification:** Task 1 compile attempt 2 and Task 2 gate pass.
- **Committed in:** `86f6f725f` (Task 2)

**2. [Rule 1 - Contract alignment] Owner description is nullable in the current server schema**
- **Found during:** Task 1 verification review against V49/`BotOwnerService`
- **Issue:** `bots.description` is nullable and create accepts `null`, so requiring non-null description in verified copies could reject a valid owner profile.
- **Fix:** OwnerBotDto verification allows nullable description while retaining required id/username/displayName/enabled/commands/version/credential/createdAt/delivery.
- **Files modified:** `android/app/src/main/java/com/nexachat/feature/bot/owner/OwnerBotDtos.java`
- **Verification:** Task 1 compile and Task 2 tests pass; amended into Task 1 commit.
- **Committed in:** `f81e478c1` (Task 1)

**3. [Rule 1 - Test correctness] JSON assertions assumed key order**
- **Found during:** Task 2 focused test attempt 3
- **Issue:** Reflective Moshi emits keys in a different order than declaration; JSON object key order is not part of the wire contract.
- **Fix:** Tests parse request bodies into maps and assert exact key set/values instead of raw string order.
- **Files modified:** `android/app/src/test/java/com/nexachat/feature/bot/owner/MyBotsRepositoryTest.java`
- **Verification:** Task 2 focused gate attempt 5 passes 15/15.
- **Committed in:** `86f6f725f` (Task 2)

**4. [Rule 1 - Test compile] Generic inference in test helper**
- **Found during:** Task 2 focused test attempt 4
- **Issue:** Direct chained `moshi.adapter(...)` inference produced `JsonAdapter<Object>` in the map helper.
- **Fix:** Declared `JsonAdapter<Map<String, Object>>` explicitly.
- **Files modified:** `android/app/src/test/java/com/nexachat/feature/bot/owner/MyBotsRepositoryTest.java`
- **Verification:** Task 2 focused gate attempt 5 passes.
- **Committed in:** `86f6f725f` (Task 2)

---

**Total deviations:** 4 auto-fixed (2 blocking compile/test issues, 2 contract/test correctness fixes). No architectural change. No new files outside the plan's `files_modified` list were added.

## Issues Encountered

- Task 1 compile attempt 1 failed on an unreachable checked exception catch; fixed before attempt 2 passed.
- Task 2 focused gate attempts 1-4 failed for test declaration/quoting/assertion/helper issues; preserved separately and not counted as passing coverage. Attempt 5 passed with 15 tests.
- No page-file/DOS memory error, no skipped tests, no weakened gates and no recovery run required.

## Threat/Security Evidence

- **T-03-11-1 (Information disclosure, DTO/requests) - mitigated:** `FreshBotCredentialDto` is separate, redacts `toString`, consumes the token once and the repository holds no token/credential/cache fields (test `ordinaryDtosAndRepositoryCarryNoCredentialState`); webhook request `toString` redacts `secretToken` and the reference clears on success, failure and cancellation (tests `webhookPutUsesExactBodyAndClearsSecretOnTerminal`, `cancelledCallbacksCannotPublishAndWebhookSecretClears`). Server error message text is never stored in `Failure`.
- **T-03-11-2 (Spoofing, callbacks) - mitigated:** Synchronized cancellation gate suppresses late success/failure publication; test proves cancelled delayed responses do not publish and webhook secrets clear.
- **T-03-11-3 (Tampering, requests) - mitigated:** Tests assert exact methods/routes/headers/body keys and exact serialized command payloads, including 100 max-Unicode commands and 100 fully escaped commands under 512 KiB; invalid/oversized requests reject before any network request.
- **T-03-11-SC (Tampering, packages) - accepted:** No new dependency installed; only existing Gradle/Moshi/Retrofit/OkHttp/MockWebServer stack used.
- **Preservation:** `NetworkModule` was not modified; BASIC logging and Authorization redaction remain. Unrelated dirty baseline files (`.env.example`, `.planning/config.json`, `README.vi.md`, Android E2EE sources/tests, EN/VI strings, `docker-compose.yml`, docs files, recovery sentinel) were not modified, staged or committed. No worktree, branch switch, deployment, push or real messages occurred.
- **Pending acceptance:** Phase 2 device UAT and Phase 3 device/runtime acceptance remain pending; this plan validated JVM source/protocol gates only.

## User Setup Required

None - no external service configuration or manual data change required.

## Next Phase Readiness

- Plan 03-12+ can consume `MyBotsRepository`, verified owner/delivery/command DTOs, typed `Failure` and the transient `FreshBotCredentialDto` contract.
- Blocker/limit: device/emulator UAT, actual Android runtime behavior and remaining Phase 3 UI/integration work remain pending and were not simulated as passed.

## Self-Check: PASSED

- Created/modified files verified on disk:
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsApi.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/OwnerBotDtos.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/FreshBotCredentialDto.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsRepository.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/RetrofitMyBotsRepository.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/BotModule.java` - FOUND
  - `android/app/src/test/java/com/nexachat/feature/bot/owner/MyBotsRepositoryTest.java` - FOUND
- Commits verified in git history:
  - `f81e478c1` - FOUND
  - `86f6f725f` - FOUND
- Gates verified: Task 1 compile attempt 2 exit 0; Task 2 focused gate attempt 5 exit 0 with 15 tests/0 failures; `git diff --check` owned paths exit 0.
