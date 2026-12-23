---
phase: 03-botfather-and-external-bot-delivery
plan: "18"
subsystem: integrated-admission-lifecycle-owner-chat-regressions
tags: [bots, postgresql, concurrency, admission, lifecycle, poll, webhook, android, owner, chat, integration-testing]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "17"
    provides: Conversation Bots discovery/slash UI, resume/owner metadata wiring and current debug APK
  - phase: 03-botfather-and-external-bot-delivery
    plan: "10"
    provides: Durable fenced webhook worker, generation fences and synthetic HTTPS/DNS seams
  - phase: 03-botfather-and-external-bot-delivery
    plan: "06"
    provides: Canonical source admission, two-attempt dispatcher and restricted reply writer
provides:
  - Real PostgreSQL admission IT for dynamic install between capture/C across REST/STOMP and internal REQUIRED GroupService transactions
  - Real PostgreSQL owner profile write vs registry-waiting source lock-order proof and cross-chat commit-ordered offset ACK proof
  - Real PostgreSQL plus synthetic HTTPS lifecycle IT for ACKED-until-TTL, current replay guards and poll/webhook generation fences
  - Android owner/chat integration IT for metadata invalidation, resume suggestions, stale callbacks/receipts, explicit issuance recovery and secret-editor cleanup
affects: [03-19]
tech-stack:
  added: []
  patterns:
    - Real pg_backend_pid()/pg_blocking_pids() and bounded latches prove overlap, lock order and commit ordering without sleeps
    - Internal REQUIRED transactions keep source/fallback notice and GroupService membership writes atomic under outer commit/rollback
    - Synthetic untracked HTTPS/DNS seam only for webhook stale-2xx generation evidence
    - Deterministic JVM ViewModel/session/editor seams drive owner-chat cross-surface scopes without device assertions
key-files:
  created:
    - server/src/test/java/com/nexachat/bot/ExternalBotAdmissionIT.java
    - server/src/test/java/com/nexachat/bot/ExternalBotLifecycleIT.java
    - android/app/src/test/java/com/nexachat/feature/bot/owner/BotOwnerIntegrationTest.java
  modified: []
key-decisions:
  - Add only the remaining cross-surface admission/lifecycle/owner-chat cases; prior 03-04..17 tests remain the dedicated coverage for their original surfaces.
  - Use dynamic installation committed while a send waits on the conversation row to exercise the dispatcher's strict rollback + one fresh attempt and the internal SAFE_FALLBACK path.
  - Prove owner profile lock order by observing the source blocked on the registry bot row and the profile update blocked on the source's users FOR SHARE rows before the bot row.
  - Use a worker-held HTTP response followed by a mode/generation change to prove a stale 2xx ACK/drop predicate is zero while pending rows stay retained.
  - Drive chat suggestion refreshes from the real owner metadata revision + resume hooks, and drive secret cleanup through Controller/GuardSecretSession with real guard leases.
requirements-completed: [BF-01, BF-02, BF-03, BF-04, BF-05, BF-06, BF-07, BF-08, BF-09]
duration: ~20min
completed: 2026-12-23
---

# Phase 03 Plan 18: Integrated Cross-Transport/Lifecycle and Android Scope Regressions Summary

**Real PostgreSQL admission/lifecycle races and Android owner-chat scope integration prove the remaining cross-surface guarantees without production edits.**

## Performance

- **Duration:** ~20 min (executor window; evidence root created 2026-12-23T11:32Z / 18:32 +07, final gate 18:48 +07)
- **Completed:** 2026-12-23T11:49Z (2026-12-23 18:49 +07)
- **Tasks:** 2/2 completed
- **Files modified:** 3 unique owned paths (3 created, 0 modified; production untouched)

## Accomplishments

- Added `ExternalBotAdmissionIT` with 4 real PostgreSQL cases:
  - `dynamicInstallBetweenCaptureAndConversationLockRetriesRestAndStompOnce`: dynamic installation committed while a REST direct send and a STOMP group send wait on the conversation lock; both complete exactly once through the two-attempt dispatcher with only the targeted bot update.
  - `internalGroupServiceRequiredFallbackAndOuterRollbackStayAtomic`: an internal `TransactionTemplate` invokes `MessageService.send` (REQUIRED) plus `GroupService.addMembers`; an admission-set change commits the human source plus deterministic routing notice and membership atomically, while an outer rollback removes source/notice/membership/system line together.
  - `ownerProfileWriteTakesUserWriteParentsBeforeRegistryWithoutShareUpgrade`: the source holds users FOR SHARE and waits on the registry bot row; the owner profile write waits on the source's users FOR NO KEY UPDATE rows before the bot row, then both complete after release with the profile/name and metadata version committed in order.
  - `crossChatLowIdCommitBlocksHighCommitAndExplicitOffsetAcksPrefix`: a low-ID uncommitted update blocks a cross-chat high-ID commit; explicit offset ACK applies only ids below the offset, a lower offset cannot resurrect ACKED rows, and offset 3 consumes the returned prefix.
- Added `ExternalBotLifecycleIT` with 3 real PostgreSQL cases (plus synthetic HTTPS for publication):
  - `ackedCapabilityStaysReplayableUntilTtlThenExpiresAndCleansUp`: returned data is not auto-ACKed, explicit offset keeps the ACKED reply capability replayable/idempotent, and after update TTL the capability rejects exact replay and fresh replies then is removed by bounded cleanup while source/reply messages remain.
  - `reinstallRejoinOwnerRevokeAndSourceBlockE2eeFenceReplayBeforeDedup`: E2EE, both source block/unblock, direct reinstall, group leave/rejoin and owner token revoke fence exact replay and fresh Bot API replies before dedup; restored guards replay the stored message.
  - `pollWebhookGenerationRetainsDropsAndRejectsStale2xx`: poll offset ACK then webhook mode retains ACKED/pending rows; a worker-held HTTP request is reset on return to polling, its stale 2xx ACK/drop predicates are zero, the new poll generation returns retained rows, and explicit drop on webhook re-entry removes pending while preserving ACKED.
- Added Android `BotOwnerIntegrationTest` with 4 deterministic JVM cases:
  - `ownerSaveAndResumeDriveInstalledSuggestionsWithoutPerLetterTraffic`: owner profile/commands saves bump metadata revision, the ChatFragment-style observer coalesces into one follow-up chat refetch, stale selections are rejected, new installed command suggestions appear, slash keystrokes stay local and resume refetches once per resume.
  - `staleGetPageSessionAndReceiptCallbacksAreFencedAcrossSwitch`: stale detail GET after bot switch and stale pagination page after refresh are ignored; session switch clears both owner/chat scopes and ignores old rotate/chat callbacks; scoped fresh-token events consume once, reject/scrub wrong scopes and are cleared on session change.
  - `uncertainIssuanceNeedsExplicitRecoveryAndKeepsTokenScoped`: uncertain create/rotate retains operation ids, blocks duplicates until explicit list/detail reconcile and never auto-retries; an explicit new rotate uses a fresh operation and delivers one scoped receipt with no token in state/toString.
  - `secretFailedSaveAndBackgroundClearEditorDraftRequestAndLeases`: real `Controller`/`GuardSecretSession`/`WebhookSecretEditorGuard` flows clear editor/draft/request and own secure leases on failure and background, preserve overlapping leases and non-secret delivery drafts, keep uncertainty until reconcile and ignore late successes.

## Task Commits

Each task was committed atomically on owned paths only:

1. **Task 1: Cross-transport/lifecycle PostgreSQL ITs** - `ccb8c2d44` (test)
2. **Task 2: Owner/chat/secret Android scope IT** - `0a0d5dea9` (test)

_`03-18-SUMMARY.md` is committed separately with `docs(03-18): complete ... summary`. No production code, STATE.md, ROADMAP.md, REQUIREMENTS.md, other plans or unrelated dirty baseline files were staged or committed._

## Files Created/Modified

- `server/src/test/java/com/nexachat/bot/ExternalBotAdmissionIT.java` - 4 real PostgreSQL admission/lock-order/offset cases using latches and pg_blocking_pids.
- `server/src/test/java/com/nexachat/bot/ExternalBotLifecycleIT.java` - 3 real PostgreSQL (+ synthetic HTTPS) ACK/TTL, replay-guard and poll/webhook generation cases.
- `android/app/src/test/java/com/nexachat/feature/bot/owner/BotOwnerIntegrationTest.java` - 4 deterministic owner/chat/secret/receipt integration cases.

## Verification and Gate Evidence

Evidence root: `C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-18-01a29cc3`.

IT target verification before SQL: `nexachat_test|nexachat|PostgreSQL 16.16 ...` saved in `it-target-verification.txt`; owned container `nexachat-botfather-03-pg` at `127.0.0.1:55448` saved in `docker-ps.txt`.

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Test compile | `MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml -DskipTests test-compile` | PASS exit 0; 442 test sources compiled | `task1-testcompile-command.txt`, `task1-testcompile.log`, `task1-testcompile-exit.txt` |
| Task 1 gate 1 attempt 1 (failed, preserved) | `mvn ... -Dtest=BotCommandRouterTest -Dit.test=ExternalBotAdmissionIT verify` | FAIL exit 1; fixture used a username not ending in `bot` (400) and expected metadata_version before `setPingCommand` | `task1-gate1-attempt1-command.txt`, `task1-gate1-attempt1.log`, `task1-gate1-attempt1-exit.txt` |
| Task 1 gate 1 (passing, current source) | Same command with `IT_DB_URL=jdbc:postgresql://127.0.0.1:55448/nexachat_test IT_DB_USER=nexachat IT_DB_PASSWORD=nexachat` and bounded fork flags | PASS exit 0; surefire `BotCommandRouterTest` 6 + failsafe `ExternalBotAdmissionIT` 4; 0 failures/errors/skips | `task1-gate1-attempt2-command.txt`, `task1-gate1-attempt2.log`, `task1-gate1-attempt2-exit.txt`, `task1-gate1-attempt2/` (XML/TXT, `failsafe-summary.xml`) |
| Task 1 gate 2 (passing, current source) | `mvn ... -Dtest=BotPollingServiceTest -Dit.test=ExternalBotLifecycleIT verify` with same IT env/flags | PASS exit 0; surefire `BotPollingServiceTest` 9 + failsafe `ExternalBotLifecycleIT` 3; 0 failures/errors/skips | `task1-gate2-attempt1-command.txt`, `task1-gate2-attempt1.log`, `task1-gate2-attempt1-exit.txt`, `task1-gate2-attempt1/` (XML/TXT, `failsafe-summary.xml`) |
| Task 2 compile attempt 1 (failed, preserved) | `cmd //c "android\gradlew.bat -p android :app:testDebugUnitTest --tests com.nexachat.feature.bot.owner.BotOwnerIntegrationTest :app:compileDebugJavaWithJavac --console=plain"` | FAIL exit 1; `loadMore()` returns void in the test call | `task2-gradle-attempt1-command.txt`, `task2-gradle-attempt1.log`, `task2-gradle-attempt1-exit.txt` |
| Task 2 gate (passing, current source) | Same Gradle command after test fix | PASS exit 0; BUILD SUCCESSFUL in 26s; `BotOwnerIntegrationTest` 4 tests, 0 failures/errors/skips; `compileDebugJavaWithJavac` succeeded | `task2-gradle-attempt2-command.txt`, `task2-gradle-attempt2.log`, `task2-gradle-attempt2-exit.txt`, `task2-gradle-attempt2/` (XML/HTML report) |
| Diff/ownership checks | `git diff --cached --check` on each task's staged owned paths; final `git diff --check` on owned paths | PASS exit 0; only owned files committed; unrelated dirty baseline untouched | `task1-staged-diff-check.txt`, `task1-staged-diff-check-exit.txt`, `task2-staged-diff-check.txt`, `task2-staged-diff-check-exit.txt`, `final-owned-diff-check.txt`, `final-owned-diff-check-exit.txt` |

Distinct current test coverage across passing gates: `BotCommandRouterTest` 6, `ExternalBotAdmissionIT` 4, `BotPollingServiceTest` 9, `ExternalBotLifecycleIT` 3, `BotOwnerIntegrationTest` 4 = 26 distinct test invocations; no failures/errors/skips. Failed attempts are preserved separately and not counted as coverage; no broader suite expansion was run.

## Decisions Made

- Treat the plan's named cases as remaining cross-surface gaps: reuse existing dedicated tests for baseline behaviors and add only dynamic-install/required-group/internal lock-order, poll offset cross-chat, lifecycle TTL/replay/generation, and owner-chat/secret/receipt integration cases.
- Use actual committed PostgreSQL rows, `pg_backend_pid()`/`pg_blocking_pids()` and bounded latches for race schedules; only webhook receiver transport/DNS uses the existing test-owned synthetic seam.
- Keep the Android test on deterministic ViewModel/Controller/GuardSecretSession seams with synchronous executors and shared session stamp changes, mirroring ChatFragment's owner revision observer and BotManageFragment's guard cleanup wiring.
- Keep production code untouched; no concrete production defect was found.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 3 - Test fixture] Admission IT usernames must end with `bot` and metadata version starts at 2 after `setPingCommand`**
- **Found during:** Task 1 gate 1 attempt 1
- **Issue:** Two race fixtures created bots with usernames not ending in `bot`, returning 400 from the owner create API; the profile lock test expected metadata version 1 after the helper had already replaced commands.
- **Fix:** Renamed the dynamic-install fixtures to end with `bot` and asserted the pre-profile metadata version as 2 (3 after profile update).
- **Files modified:** `server/src/test/java/com/nexachat/bot/ExternalBotAdmissionIT.java`
- **Verification:** Task 1 gate 1 attempt 2 passed 4 IT tests; Task 1 gate 2 passed 3 IT tests.
- **Committed in:** `ccb8c2d44` (Task 1)

**2. [Rule 3 - Test compile] `MyBotsViewModel.loadMore()` returns void**
- **Found during:** Task 2 Gradle attempt 1
- **Issue:** The new integration test wrapped `owner.vm.loadMore()` in `assertTrue(...)`, but the API returns void.
- **Fix:** Invoked `loadMore()` directly and asserted the created page request from the fake repository.
- **Files modified:** `android/app/src/test/java/com/nexachat/feature/bot/owner/BotOwnerIntegrationTest.java`
- **Verification:** Task 2 gate attempt 2 passed `BotOwnerIntegrationTest` 4 tests and `compileDebugJavaWithJavac`.
- **Committed in:** `0a0d5dea9` (Task 2)

---

**Total deviations:** 2 test-fixture/test-compile auto-fixes; no production code or contract deviation. No new files outside the plan's `files_modified` list were added.

## Issues Encountered

- Task 1 gate 1 attempt 1 failed on fixture naming/metadata expectation; fixed and preserved separately before attempt 2 passed.
- Task 2 Gradle attempt 1 failed test compilation on the void `loadMore()` call; fixed before attempt 2 passed.
- No fork JVM crash, page-file/errno 1455, Gradle memory error, skipped/weakened test, or package-manager install occurred.
- No concrete production defect was discovered; production files were not modified.

## Threat/Security Evidence

- **T-03-18-1 (Information disclosure, privacy/current secrets) - mitigated:** `ExternalBotAdmissionIT` proves dynamic-install/retry source and update scope stay limited to the qualified bot and no duplicate cross-bot updates; `ExternalBotLifecycleIT` proves ACKED reply capability expires at TTL and E2EE/block/reinstall/rejoin/revoke guards run before dedup replay; `BotOwnerIntegrationTest` proves fresh-token events consume once, scrub on wrong scope/session, never enter state/`toString`, and failed/background secret saves clear editor/draft/request while non-secret drafts remain.
- **T-03-18-2 (Tampering, transaction/generation) - mitigated:** Real PostgreSQL latches prove two-attempt REST/STOMP retry, REQUIRED fallback/outer rollback atomicity, users-before-registry lock order without SHARE upgrade, cross-chat commit-ordered IDs with monotonic offset ACK, and poll/webhook generation fences where stale in-flight 2xx ACK/drop predicates are zero and explicit drops preserve ACKED rows.
- **T-03-18-3 (Repudiation, evidence) - mitigated:** Exact current-source surefire/failsafe/Gradle XML/TXT reports and commands/exits were saved per run under the evidence root; failed attempts and passing attempts are recorded separately and not inflated.
- **T-03-18-SC (Tampering, packages) - accepted:** No new dependencies installed; existing Maven/JUnit/Spring/Testcontainers-free PostgreSQL and Android JUnit/Moshi/OkHttp stack only.
- **Preservation:** Unrelated dirty baseline files (`.env.example`, `.planning/config.json`, `README.vi.md`, Android E2EE sources/tests, EN/VI strings, `docker-compose.yml`, `docs/README.md`, `docs/architecture/e2ee.md`, `docs/operations/e2ee-preview.vi.md`, `E2eeVerificationBoundaryTest.java`, recovery sentinel) were not modified, staged or committed. No worktree, branch switch, deployment, push or real messages occurred.
- **Pending acceptance:** Device/emulator runtime acceptance remains pending: Phase 3 device flows (light/night, portrait/landscape, IME/keyboard, 200% font, TalkBack/DPAD, state restoration, clipboard/background expiry, real backend flows) and both `02-UAT.md` groups remain pending. Source/JVM tests do not certify device/runtime behavior.

## User Setup Required

None - no external service configuration or manual data change required.

## Next Phase Readiness

- Plan 03-19 can rely on the integrated admission/lifecycle/owner-chat regression evidence and add runnable examples/docs without re-testing these closed surfaces.
- Blocker/limit: device runtime UAT and remaining Phase 3 docs/examples remain pending and were not simulated as passed.

## Self-Check: PASSED

- Created/modified files verified on disk:
  - `server/src/test/java/com/nexachat/bot/ExternalBotAdmissionIT.java` - FOUND
  - `server/src/test/java/com/nexachat/bot/ExternalBotLifecycleIT.java` - FOUND
  - `android/app/src/test/java/com/nexachat/feature/bot/owner/BotOwnerIntegrationTest.java` - FOUND
- Commits verified in git history:
  - `ccb8c2d44` - FOUND
  - `0a0d5dea9` - FOUND
- Gates verified: Task 1 gate 1 exit 0 (`BotCommandRouterTest` 6 + `ExternalBotAdmissionIT` 4); Task 1 gate 2 exit 0 (`BotPollingServiceTest` 9 + `ExternalBotLifecycleIT` 3); Task 2 Gradle gate exit 0 (`BotOwnerIntegrationTest` 4 + `compileDebugJavaWithJavac`); `git diff --cached --check` / final owned diff check exit 0.
