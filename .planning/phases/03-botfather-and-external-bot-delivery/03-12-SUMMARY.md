---
phase: 03-botfather-and-external-bot-delivery
plan: "12"
subsystem: android-owner-state
tags: [android, viewmodel, scoped-state, commands-validation, fresh-token, webhook-secret, lifecycle-cleanup]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "11"
    provides: Cancellable owner JWT repository, exact owner DTOs/API and one-shot credential DTO
provides:
  - Scoped owner list/detail/delivery/mutation ViewModel with queued publication fences
  - Pure ordered 100-command validation with exact field paths and 512 KiB serialized UTF-8 preflight
  - Single-use in-RAM FreshTokenEvent bound to session, bot and operation
  - Owned transient WebhookSecretDraft with KEEP/REPLACE/CLEAR, explicit build and failure/lifecycle cleanup
  - Repository cancel/terminal clearing of callback, cleanup, call and webhook-secret references
affects: [03-13, 03-14, 03-15, 03-16, 03-18]
tech-stack:
  added: []
  patterns:
    - Separate list/detail/delivery/mutation generations and cancellation handles recheck session, bot and request scope before main-executor publication
    - Confirmed owner responses stay separate from non-secret profile/commands/delivery drafts; success updates confirmed state and invalidates older GETs
    - Command drafts validate atomically and measure actual Moshi serialized UTF-8 JSON bytes including escaping against 512 KiB
    - Fresh credentials are delivered synchronously only while foreground/current; consumed or cleared once and never stored in VM state
    - Webhook secrets live only in an owned char array and an explicit request; background/destroy/session/success/failure cancel calls and clear request/secret references
key-files:
  created:
    - android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsViewModel.java
    - android/app/src/main/java/com/nexachat/feature/bot/owner/BotCommandsEditorRules.java
    - android/app/src/main/java/com/nexachat/feature/bot/owner/FreshTokenEvent.java
    - android/app/src/main/java/com/nexachat/feature/bot/owner/WebhookSecretDraft.java
    - android/app/src/test/java/com/nexachat/feature/bot/owner/MyBotsViewModelTest.java
    - android/app/src/test/java/com/nexachat/feature/bot/owner/BotCommandsEditorRulesTest.java
    - android/app/src/test/java/com/nexachat/feature/bot/owner/FreshTokenEventTest.java
    - android/app/src/test/java/com/nexachat/feature/bot/owner/WebhookSecretDraftTest.java
  modified:
    - android/app/src/main/java/com/nexachat/feature/bot/owner/RetrofitMyBotsRepository.java
key-decisions:
  - Use separate generation counters and cancellation handles for list, detail, delivery status and mutation scopes; every callback rechecks session stamp, selected bot and request generation on the main executor before publishing.
  - Keep confirmed owner DTOs apart from non-secret profile/commands/delivery drafts; recoverable failures retain confirmed state and non-secret drafts, while mutation success updates confirmed state, list rows, metadata revision and invalidates older GET callbacks.
  - Deliver fresh credentials only to a foreground current listener synchronously; otherwise consume the token immediately so stale session/background callbacks cannot leak or replay it.
  - Store the webhook secret only in an owned char buffer or explicit WebhookRequest copy; build only on explicit save, scrub the buffer immediately, and clear request/callback/call references on terminal and lifecycle exits.
  - Keep metadata refresh signalling in VM state via metadataRevision/metadataChangedBotId for downstream conversation metadata refresh; no shared metadata store was added.
requirements-completed: [BF-02, BF-03, BF-06, BF-08, BF-09]
duration: ~12min
completed: 2026-12-23
---

# Phase 03 Plan 12: Android Scoped Owner State, Command Rules and Transient Secrets Summary

**Scoped owner ViewModel with stale-callback fences, atomic 100-command validation, single-use fresh token events and transient webhook-secret cleanup.**

## Performance

- **Duration:** ~12 min
- **Tasks:** 2/2 completed
- **Files modified:** 9 unique owned paths (8 created, 1 modified)

## Accomplishments

- Added `MyBotsViewModel` with scoped session/list/detail/delivery/mutation generations, cancellation handles and queued main-executor publication checks; old account, bot, GET, delivery and mutation callbacks are ignored even when cancellation is ignored.
- Kept confirmed owner responses separate from non-secret profile/commands/delivery drafts; recoverable failures preserve confirmed state and drafts, pending mutations disable conflicting actions, mutation success updates confirmed/list/draft/metadata state and invalidates older GETs, and owner changes advance `metadataRevision`/`metadataChangedBotId`.
- Added `BotCommandsEditorRules` for ordered ≤100 rows with ASCII unique names, 32/256/128 codepoint bounds, empty-list validity, exact indexed `commands[i].…` field paths, atomic rejection, actual Moshi UTF-8 byte measurement and 512 KiB bound including escaping/whitespace; includes suffix derivation from authoritative usage strings.
- Added `FreshTokenEvent` as a single-use in-RAM event bound to session/bot/operation with owned char buffer consumption, scrub on consume/dismiss/background/destroy/session change and redacted `toString`; no LiveData/SavedState/Bundle/preferences/Room/cache/log fields.
- Added `WebhookSecretDraft` with an owned transient char buffer, KEEP/REPLACE/CLEAR/first-REPLACE rules, explicit-save request building, repository save wrapper with cancellation fencing, and lifecycle/terminal cleanup that clears secret/request/callback references while leaving non-secret URL/mode/drop drafts to their owner.
- Hardened `RetrofitMyBotsRepository` terminal/cancel paths to null callback/cleanup/call references after terminal or cancellation, keep cancellation suppression and clear webhook request secrets synchronously.
- Added 41 focused JVM tests across `MyBotsViewModelTest`, `BotCommandsEditorRulesTest`, `FreshTokenEventTest` and `WebhookSecretDraftTest`, covering stale queued callbacks, separate generations, draft preservation, full-Unicode/escaped 100-command payloads, credential nonreplay and secret failure/lifecycle/repository cancellation cleanup.

## Task Commits

Each task was committed atomically on owned paths only:

1. **Task 1: Confirmed owner state and atomic command rules** - `42f7200ef` (feat)
2. **Task 2: Fresh token/secret draft nonreplay and cleanup** - `982a37c26` (feat)

_`03-12-SUMMARY.md` is committed separately with `docs(03-12): complete ... summary`. No STATE.md, ROADMAP.md, REQUIREMENTS.md, other plans or unrelated dirty baseline files were staged or committed._

## Files Created/Modified

- `android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsViewModel.java` - Scoped owner state, drafts, mutations, delivery refresh and credential delivery hooks.
- `android/app/src/main/java/com/nexachat/feature/bot/owner/BotCommandsEditorRules.java` - Pure ordered command validation, field paths and serialized UTF-8 body measurement.
- `android/app/src/main/java/com/nexachat/feature/bot/owner/FreshTokenEvent.java` - Single-use session/bot/operation-bound in-RAM credential event.
- `android/app/src/main/java/com/nexachat/feature/bot/owner/WebhookSecretDraft.java` - Owned transient webhook secret draft and explicit save/lifecycle cleanup.
- `android/app/src/main/java/com/nexachat/feature/bot/owner/RetrofitMyBotsRepository.java` - Hardened cancel/terminal reference and secret clearing.
- `android/app/src/test/java/com/nexachat/feature/bot/owner/MyBotsViewModelTest.java` - 22 scoped owner state tests.
- `android/app/src/test/java/com/nexachat/feature/bot/owner/BotCommandsEditorRulesTest.java` - 9 command validation/serialization tests.
- `android/app/src/test/java/com/nexachat/feature/bot/owner/FreshTokenEventTest.java` - 4 nonreplay/scope/lifecycle tests.
- `android/app/src/test/java/com/nexachat/feature/bot/owner/WebhookSecretDraftTest.java` - 6 secret rule/failure/lifecycle/cancel tests.

## Verification and Gate Evidence

Evidence root: `C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-12-01a29cc3`.

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 gate (attempt 1, failed compile, preserved) | `android/gradlew.bat -p android :app:testDebugUnitTest --tests com.nexachat.feature.bot.owner.MyBotsViewModelTest --tests com.nexachat.feature.bot.owner.BotCommandsEditorRulesTest :app:compileDebugJavaWithJavac --console=plain` | FAIL exit 1; `MutationRequest` could not extend final `Request` | `task1-gate-attempt1-command.txt`, `task1-gate-attempt1.log`, `task1-gate-attempt1-exit.txt` |
| Task 1 gate (attempt 2, failed test, preserved) | Same focused Task 1 gate | FAIL exit 1; stale credential after session gate was not consumed (31 tests, 1 failure) | `task1-gate-attempt2-command.txt`, `task1-gate-attempt2.log`, `task1-gate-attempt2-exit.txt`, `task1-gate-attempt2-MyBotsViewModelTest.xml`, `task1-gate-attempt2-BotCommandsEditorRulesTest.xml` |
| Task 1 gate (attempt 3, passing) | Same focused Task 1 gate | PASS exit 0; BUILD SUCCESSFUL; 31 tests, 0 failures, 0 errors, 0 skipped | `task1-gate-attempt3-command.txt`, `task1-gate-attempt3.log`, `task1-gate-attempt3-exit.txt`, `task1-gate-attempt3-MyBotsViewModelTest.xml`, `task1-gate-attempt3-BotCommandsEditorRulesTest.xml` |
| Task 1 diff check | Owned Task 1 paths (staged file check also passed before commit) | PASS exit 0 | `task1-diff-check.txt` |
| Task 2 gate (attempt 1, failed test, preserved) | `android/gradlew.bat -p android :app:testDebugUnitTest --tests com.nexachat.feature.bot.owner.FreshTokenEventTest --tests com.nexachat.feature.bot.owner.WebhookSecretDraftTest --tests com.nexachat.feature.bot.owner.MyBotsViewModelTest :app:compileDebugJavaWithJavac --console=plain` | FAIL exit 1; test expected wrong secret length (32 tests, 1 failure) | `task2-gate-attempt1-command.txt`, `task2-gate-attempt1.log`, `task2-gate-attempt1-exit.txt`, `task2-gate-attempt1-FreshTokenEventTest.xml`, `task2-gate-attempt1-WebhookSecretDraftTest.xml`, `task2-gate-attempt1-MyBotsViewModelTest.xml` |
| Task 2 gate (attempt 2, passing) | Same focused Task 2 gate | PASS exit 0; BUILD SUCCESSFUL; 32 tests, 0 failures, 0 errors, 0 skipped | `task2-gate-attempt2-command.txt`, `task2-gate-attempt2.log`, `task2-gate-attempt2-exit.txt`, `task2-gate-attempt2-FreshTokenEventTest.xml`, `task2-gate-attempt2-WebhookSecretDraftTest.xml`, `task2-gate-attempt2-MyBotsViewModelTest.xml` |
| Task 2 diff check | Owned Task 2 paths (staged `git diff --cached --check` also passed before commit) | PASS exit 0 | `task2-diff-check.txt` |

Passing focused coverage: `MyBotsViewModelTest` (22 tests), `BotCommandsEditorRulesTest` (9 tests), `FreshTokenEventTest` (4 tests), `WebhookSecretDraftTest` (6 tests). No broader suite expansion was run. Tests need no backend DB/device.

## Decisions Made

- Scope each asynchronous operation independently (list query/append generations, detail GET, delivery GET, mutation) and recheck session stamp, selected bot, request generation and pending mutation under lock after main-executor dispatch.
- Treat mutation uncertainty from network loss/408/5xx and reconciliation conflicts (`requiresReconcile`) as an explicit reconcile state; never auto-retry create/rotate/secret mutations, keep create operation id/username for explicit reconciliation, and allow retry only after a successful refresh clears the matching uncertainty.
- Represent commands as immutable `Row` records and convert confirmed authoritative `usage` back to optional suffix by stripping `/command@username`; validation is pure and atomic before any repository call.
- Keep fresh credentials out of state and deliver them to a foreground/current listener synchronously; any unconsumed or stale token is taken/consumed immediately.
- WebhookSecretDraft owns only the transient secret/action/request/call lifecycle; non-secret delivery draft remains in `MyBotsViewModel.DeliveryDraft` and survives recoverable failures.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Stale fresh credentials were not consumed when the session gate rejected publication**
- **Found during:** Task 1 gate attempt 2
- **Issue:** When a queued create/rotate callback arrived after a session change, `sessions.runIfCurrent` skipped the completion body, leaving the credential token unconsumed.
- **Fix:** Consume the fresh credential defensively whenever `runIfCurrent` returns false or the mutation is stale, while preserving one-shot delivery for current foreground callbacks.
- **Files modified:** `android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsViewModel.java`
- **Verification:** Task 1 gate attempt 3 and Task 2 gate attempt 2 pass.
- **Committed in:** `42f7200ef` (Task 1)

**2. [Rule 1 - Bug] Task 1 compile failed because `Request` was final**
- **Found during:** Task 1 gate attempt 1
- **Issue:** `MutationRequest` extended a final nested `Request` class.
- **Fix:** Removed the `final` modifier from the internal `Request` class.
- **Files modified:** `android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsViewModel.java`
- **Verification:** Task 1 gate attempt 2 compiled and ran tests.
- **Committed in:** `42f7200ef` (Task 1)

**3. [Rule 1 - Test correctness] Secret length assertion used the wrong expected count**
- **Found during:** Task 2 gate attempt 1
- **Issue:** Test expected 17 characters for `"valid_Secret-123"` but the valid secret has 16 characters.
- **Fix:** Corrected the test assertion to 16.
- **Files modified:** `android/app/src/test/java/com/nexachat/feature/bot/owner/WebhookSecretDraftTest.java`
- **Verification:** Task 2 gate attempt 2 passes 32/32 tests.
- **Committed in:** `982a37c26` (Task 2)

**4. [Rule 2 - Contract safety] Repository terminal/cancel paths retained callback/request closures**
- **Found during:** Task 2 implementation review
- **Issue:** The existing repository cancellation gate suppressed callbacks and cleared the request secret, but the gate could still hold the result/cleanup/call closures after terminal or cancellation.
- **Fix:** Restructured the internal gate to null result, cleanup and Retrofit call references on terminal/cancel, clearing webhook request secrets synchronously and preventing late callbacks from publishing.
- **Files modified:** `android/app/src/main/java/com/nexachat/feature/bot/owner/RetrofitMyBotsRepository.java`
- **Verification:** Task 2 focused gate passes including `repositoryCancelClear`.
- **Committed in:** `982a37c26` (Task 2)

---

**Total deviations:** 4 auto-fixed (2 Task 1 correctness/blocking issues, 1 test assertion, 1 Task 2 reference-cleanup hardening). No architectural change. No files outside the plan's `files_modified` list were added or modified.

## Issues Encountered

- Task 1 gate attempts 1-2 failed (compile `final Request`; stale credential consumption test) and were preserved separately; attempt 3 passed with 31 tests.
- Task 2 gate attempt 1 failed one test assertion (secret length) and was preserved separately; attempt 2 passed with 32 tests.
- No page-file/DOS memory error, no skipped tests, no weakened gates and no recovery run required.

## Threat/Security Evidence

- **T-03-12-1 (Information disclosure, secret draft/token) - mitigated:** `FreshTokenEventTest.receiptNonReplay`, `scopeMismatchScrubsEventSoStaleConsumersCannotReplay`, `backgroundDismissDestroyAndSessionScrubToken` and `uncertainOperationRequiresExplicitRotateNotReplay` prove single consumption, scope binding, scrub on all exits, no replay and redacted `toString` with a `char[]` token field. `WebhookSecretDraftTest.clearSecretOnFailedSavePreservesNonSecretDraft`, `backgroundDestroySessionScrubSecretAndCancelCallbacks`, `buildRequestOnlyOnExplicitSaveAndNoRefillStoredSecret`, `localValidationRejectsBeforeAnyRepositoryCall` and `repositoryCancelClear` prove owned char-buffer storage, explicit build, failure clearing with non-secret draft retained, call cancellation, reference clearing and no stored-secret refill.
- **T-03-12-2 (Spoofing, state) - mitigated:** `MyBotsViewModelTest.staleAccountCallbacksCannotOverwriteAfterSessionChange`, `oldBotDetailAndMutationCallbacksIgnoredAfterSelectingAnotherBot`, `queuedCallbacksCannotPublishAfterSessionBotChangeOrClear`, `mutationSuccessInvalidatesOlderDeliveryGetCallback`, `newerDeliveryGenerationWinsOverStaleStatusResponse`, `pendingMutationSerializesActionsAndDisablesDoubleTap`, `uncertainCreateKeepsOperationKeyBlocksDuplicateAndReconcilesFromList` and `rotateUncertainRequiresReconcileAndNeverAutoRetries` prove session/bot/GET/mutation fences and pending/uncertain admission.
- **T-03-12-3 (Tampering, commands) - mitigated:** `BotCommandsEditorRulesTest` proves exact indexed field paths, count/unique/name/description/suffix bounds, empty-list validity, atomic rejection with no request, 100 max supplementary literal commands and 100 fully escaped commands matching actual serialized UTF-8 bytes under the 512 KiB limit, plus oversized-body detection.
- **T-03-12-SC (Tampering, packages) - accepted:** No new dependency installed; only existing Gradle/Moshi/Retrofit/OkHttp/MockWebServer/JUnit stack used.
- **Preservation:** Unrelated dirty baseline files (`.env.example`, `.planning/config.json`, `README.vi.md`, Android E2EE sources/tests, EN/VI strings, `docker-compose.yml`, docs files, recovery sentinel) were not modified, staged or committed. No worktree, branch switch, deployment, push or real messages occurred.
- **Pending acceptance:** Phase 2 device UAT and Phase 3 device/runtime acceptance remain pending; this plan validated JVM source/state/protocol gates only.

## User Setup Required

None - no external service configuration or manual data change required.

## Next Phase Readiness

- Plan 03-13+ can consume `MyBotsViewModel` scoped state/drafts and metadata revision signal; plans 03-14/03-15/03-16 can consume `FreshTokenEvent` and `WebhookSecretDraft` primitives with their lifecycle cleanup contracts.
- Blocker/limit: device/emulator UAT, actual Android runtime secret-editor/window/clipboard behavior and remaining Phase 3 UI/integration work remain pending and were not simulated as passed.

## Self-Check: PASSED

- Created/modified files verified on disk:
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsViewModel.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/BotCommandsEditorRules.java` - FOUND
  - `android/app/src/test/java/com/nexachat/feature/bot/owner/MyBotsViewModelTest.java` - FOUND
  - `android/app/src/test/java/com/nexachat/feature/bot/owner/BotCommandsEditorRulesTest.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/FreshTokenEvent.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/WebhookSecretDraft.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/RetrofitMyBotsRepository.java` - FOUND
  - `android/app/src/test/java/com/nexachat/feature/bot/owner/FreshTokenEventTest.java` - FOUND
  - `android/app/src/test/java/com/nexachat/feature/bot/owner/WebhookSecretDraftTest.java` - FOUND
- Commits verified in git history:
  - `42f7200ef` - FOUND
  - `982a37c26` - FOUND
- Gates verified: Task 1 focused gate attempt 3 exit 0 with 31 tests/0 failures; Task 2 focused gate attempt 2 exit 0 with 32 tests/0 failures; `git diff --check` owned paths exit 0.
