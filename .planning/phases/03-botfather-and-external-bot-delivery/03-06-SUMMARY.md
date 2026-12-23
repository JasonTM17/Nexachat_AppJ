---
phase: 03-botfather-and-external-bot-delivery
plan: "06"
subsystem: bot-dispatch
tags: [bots, atomic-queue, source-admission, restricted-reply, locks, postgresql, concurrency, integration-testing]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "01"
    provides: V49 bots/conversation_bots/conversation_members/bot_updates schema, epochs, sorted SHARE/NO KEY UPDATE user helpers
  - phase: 03-botfather-and-external-bot-delivery
    plan: "03"
    provides: HUMAN/BOT relationship and send boundary guards
  - phase: 03-botfather-and-external-bot-delivery
    plan: "04"
    provides: Owner/current token generation, isolated Bot API chain and current-generation admission
  - phase: 03-botfather-and-external-bot-delivery
    plan: "05"
    provides: BotService.route/BotCommandRouter Builtin/External/Notice/None and conversation installation epochs
provides:
  - Canonical bounded source capture and sorted users FOR SHARE -> advisory -> external bot rows FOR NO KEY UPDATE -> conversation -> messages -> updates transaction flow
  - Commit-ordered per-bot durable bot_updates allocation with unique source binding, revision/epoch/TTL/min(source,24h), 10,000 pending cap and fenced claim/ACK/retry/reset/drop/TTL cleanup
  - Restricted sendExternalBotMessage and shared built-in/notice normal writer that validate current token/owner/source/install/member/block/E2EE/revision/expiry before dedup replay
  - Outside-transaction two-attempt MessageSendDispatcher used by REST and STOMP with strict rollback retry and safe source+deterministic SYSTEM fallback
  - Fresh publication materializer and real PostgreSQL concurrency/privacy evidence in ExternalBotConcurrencyIT
affects: [03-07, 03-09, 03-10, 03-18]
tech-stack:
  added: []
  patterns:
    - Capture bounded parent/bot sets before locks and compare current installation epochs after the conversation lock; never lock a newly discovered bot after C
    - Lock only external installed bot rows FOR NO KEY UPDATE before C so per-bot counter allocation cannot publish a lower ID after a higher committed ID
    - Store source references/revision/installation+requester epochs only in bot_updates; reconstruct minimal update fields from current state at publication
    - Reuse one private restricted normal writer for built-in replies, deterministic SYSTEM notices and current external replies without human read/streak/roster credit or recursive routing
    - Model leaf errors as a typed RuntimeException from strict admission so the outside-transaction dispatcher rolls back and performs exactly one fresh attempt
key-files:
  created:
    - server/src/main/java/com/nexachat/bot/BotSourceAdmission.java
    - server/src/main/java/com/nexachat/bot/BotUpdateRepository.java
    - server/src/main/java/com/nexachat/bot/BotUpdateMaterializer.java
    - server/src/main/java/com/nexachat/message/MessageSendDispatcher.java
    - server/src/test/java/com/nexachat/bot/ExternalBotConcurrencyIT.java
  modified:
    - server/src/main/java/com/nexachat/message/MessageService.java
    - server/src/main/java/com/nexachat/user/UserBlockService.java
    - server/src/test/java/com/nexachat/message/BotMessageDispatchTest.java
    - server/src/main/java/com/nexachat/message/MessageController.java
    - server/src/main/java/com/nexachat/ws/WsMessageController.java
    - server/src/main/java/com/nexachat/user/UserRepository.java (verified existing sorted SHARE/NO KEY UPDATE helpers from 03-01; no edit required)
key-decisions:
  - Capture installed bot users/owners/DIRECT peers and external bot IDs before locks; lock sorted users FOR SHARE, sender/client advisory, sorted external bots FOR NO KEY UPDATE, then conversation FOR UPDATE and revalidate the installed set/epochs without parent expansion.
  - Keep built-in-only conversations off the external bot row write lock so install/remove races still serialize on the conversation lock while external per-bot counters serialize through the held bot row lock.
  - Upgrade both block and unblock writers to sorted users FOR NO KEY UPDATE before human validation so source/publication/reply FOR SHARE readers conflict with committed block state.
  - Run all sendExternalBotMessage current guards (token generation/token-active, active HUMAN owner, bot enabled/not deleted, exact chat/source/reply, installation epoch, requester membership epoch, source revision/plain/unsuppressed/not recalled/unexpired, DIRECT blocks, E2EE off) before dedup; fingerprint mismatch returns 409 IDEMPOTENCY_KEY_REUSED.
  - Treat DROPPED or expired rows as invalid while retaining ACKED capabilities until TTL; queue full preserves the human source and writes a deterministic SYSTEM busy notice without incrementing next_update_id.
  - Use a separate Spring bean MessageSendDispatcher with no transaction: attempt 1 calls proxied sendStrictAdmission and rolls back on AdmissionSetChangedException; attempt 2 calls existing proxied send with fresh capture and safe fallback. Internal REQUIRED callers keep calling send directly.
requirements-completed: [BF-04, BF-07, BF-09]
duration: ~38min
completed: 2026-12-23
---

# Phase 03 Plan 06: Atomic Update Queue, Current Source Admission and Restricted Replies Summary

**Bounded canonical locks now persist commit-ordered per-bot updates atomically with eligible human sources, while fresh current-state capability admission gates restricted replies and preserves normal message semantics.**

## Performance

- **Duration:** ~38 min (executor window; first gate 13:41 +07, final gate 13:50 +07)
- **Started:** 2026-12-23T06:23:00Z (approx.; evidence directory created ~13:23 +07)
- **Completed:** 2026-12-23T06:53:30Z (2026-12-23 13:53 +07)
- **Tasks:** 2/2 completed
- **Files modified:** 10 unique owned files touched (5 created, 5 modified; `UserRepository.java` verified unchanged because plan 03-01 already provided the sorted SHARE/NO KEY UPDATE helpers, now reused)

## Accomplishments

- Added `BotSourceAdmission` with bounded non-locking parent/bot capture, sorted `users FOR SHARE` -> advisory -> external `bots FOR NO KEY UPDATE` -> conversation lock order, post-C installed-set/epoch revalidation that never expands parents, current membership epoch capture, and fresh reply/materializer capability validation.
- Added `BotUpdateRepository` with atomic source/update enqueue, unique `(bot_id, source_message_id)`, per-bot monotonic `next_update_id` under the held bot lock, TTL `min(source expiry, 24h)`, 10,000 pending cap, and fenced claim/ACK/retry/reset/drop/200-row TTL cleanup operations.
- Refactored `MessageService` into private shared send core with `send` (REQUIRED safe fallback for internal callers and attempt 2) and `sendStrictAdmission` (rollback retry attempt 1); external routes enqueue in the same source transaction, mixed/external notices and queue/install fallbacks write deterministic SYSTEM rows with actor/source/key, and created-only guards prevent replay/reply recursion.
- Added restricted `sendExternalBotMessage` plus shared built-in/notice normal writer: current token generation/owner/bot/source/chat/reply/install/membership/block/E2EE/revision/expiry guards run before dedup; intentional `IDEMPOTENCY_KEY_REUSED` 409; ACKED retained to TTL, DROPPED invalid; normal seq/changeVersion/history/inbox/timer/AFTER_COMMIT preserved with no bot roster/read/streak/presence credit.
- Upgraded `UserBlockService.block/unblock` to sorted `FOR NO KEY UPDATE` before human validation, closing the block/unblock fence against `FOR SHARE` readers.
- Added `BotUpdateMaterializer` for fresh minimal-update reconstruction under bounded parent/bot/conversation shared locks without locked-set expansion.
- Added `MessageSendDispatcher` and routed REST (`MessageController`) and STOMP (`WsMessageController`) sends through it with exactly two total attempts and no self-proxy/ThreadLocal/REQUIRES_NEW/public privilege flag; preserved legacy constructor compatibility for existing tests.
- Rewrote `BotMessageDispatchTest` (11 focused tests) and added real PostgreSQL `ExternalBotConcurrencyIT` (5 tests) covering commit ordering, rollback reuse, installed-set retry/fallback, source privacy before dedup, blocks, reinstall/leave-rejoin epochs, E2EE, owner/token fences, TTL, queue cap, events/inbox/read and no recursion.

## Task Commits

Each task was committed atomically on owned paths only:

1. **Task 1: Atomic queue/privacy/restricted writer** - `311cd4e4d` (feat)
2. **Task 2: Proxy dispatcher and actual overlap** - `f2fec85be` (feat)

_Note: No STATE.md, ROADMAP.md, REQUIREMENTS.md, other plans or unrelated dirty baseline files were staged or committed. `03-06-SUMMARY.md` is committed separately._

## Files Created/Modified

- `server/src/main/java/com/nexachat/bot/BotSourceAdmission.java` - bounded source/reply parent capture, sorted locks, installed-set revalidation, current membership epoch and fresh reply capability guards.
- `server/src/main/java/com/nexachat/bot/BotUpdateRepository.java` - atomic enqueue/counter allocation, queue cap/TTL, fenced claim/ACK/retry/reset/drop/cleanup and update lookup.
- `server/src/main/java/com/nexachat/bot/BotUpdateMaterializer.java` - fresh publication admission and minimal Update reconstruction without lock expansion.
- `server/src/main/java/com/nexachat/message/MessageService.java` - strict/safe send core, external enqueue/routing fallback notices, `ExternalBotSend`, `sendExternalBotMessage`, shared restricted writer.
- `server/src/main/java/com/nexachat/user/UserBlockService.java` - block and unblock sorted `FOR NO KEY UPDATE` fences before human validation.
- `server/src/test/java/com/nexachat/message/BotMessageDispatchTest.java` - 11 unit tests for created-only routing, shared writer semantics, notices, restricted reply guards before dedup, dispatcher attempts and REST/STOMP dispatcher use.
- `server/src/main/java/com/nexachat/message/MessageSendDispatcher.java` - outside-transaction two-attempt proxy dispatcher.
- `server/src/main/java/com/nexachat/message/MessageController.java` - REST send through `MessageSendDispatcher`.
- `server/src/main/java/com/nexachat/ws/WsMessageController.java` - STOMP send through `MessageSendDispatcher`.
- `server/src/test/java/com/nexachat/bot/ExternalBotConcurrencyIT.java` - 5 real PostgreSQL concurrency/privacy/TTL/cap ITs with latches and `pg_blocking_pids`.
- `server/src/main/java/com/nexachat/user/UserRepository.java` - unchanged; reused existing `lockForShareSorted` / `lockForNoKeyUpdateSorted` helpers from plan 03-01.

## Verification and Gate Evidence

Evidence root: `%TEMP%/nexachat-botfather-03-06-01a29cc3` (`C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-06-01a29cc3`). Owned disposable PostgreSQL target verified before SQL: container `nexachat-botfather-03-pg` at `127.0.0.1:55448`, database `nexachat_test`, user `nexachat`, PostgreSQL 16.16 (`it-target-verification.txt`).

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 verify gate (attempt 1) | `MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=BotMessageDispatchTest,BotCommandRouterTest' test` | PASS exit 0; 17 tests (Router 6 + Dispatch 11), 0 failures/errors/skips | `task1-gate-attempt1-command.txt`, `task1-gate-attempt1.log`, `task1-gate-attempt1-exit.txt` |
| Task 1 current-source verify gate (attempt 2, after Task 2 code committed) | Same command | PASS exit 0; 17 tests, 0 failures/errors/skips | `task1-gate-attempt2-command.txt`, `task1-gate-attempt2.log`, `task1-gate-attempt2-exit.txt`, `task1-gate-attempt2/` (clean XML/TXT) |
| Task 2 verify gate (attempt 3, final) | `IT_DB_URL=jdbc:postgresql://127.0.0.1:55448/nexachat_test IT_DB_USER=nexachat IT_DB_PASSWORD=nexachat MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=BotMessageDispatchTest,BotCommandRouterTest' '-Dit.test=ExternalBotConcurrencyIT' verify` | PASS exit 0; surefire 17 (Router 6 + Dispatch 11), failsafe 5 IT; 0 failures/errors/skips | `task2-gate-attempt3-command.txt`, `task2-gate-attempt3.log`, `task2-gate-attempt3-exit.txt`, `task2-gate-attempt3/` (clean XML/TXT + `failsafe-summary.xml`) |
| Diff/ownership checks | `git diff --check` on exact owned paths; `git show --name-only` task commits; `git status --short -- <owned>` | PASS exit 0; only owned files staged/committed; owned working tree clean; unrelated dirty baseline untouched | `verification-checks.txt` |

Distinct tested classes across passing gates: `BotCommandRouterTest` (6), `BotMessageDispatchTest` (11), `ExternalBotConcurrencyIT` (5) = 22 distinct tests. Task 1 attempts rerun the same 17 unit tests and are not counted as new coverage; no broader suite expansion was run.

Gate history (preserved separately, not counted as coverage): Task 2 attempt 1 failed exit 1 on the IT fixture setting `bot_updates.expires_at` before `created_at` (check constraint `bot_updates_expiry_after_created`); attempt 2 failed exit 1 because `claimNext` correctly returned the oldest READY update from an earlier scenario in the same test. Both were test-fixture isolation/setup fixes; no production assertion was weakened. Attempt 3 passed all gates.

## Decisions Made

- Use bounded capture plus post-conversation-lock installed-set/epoch revalidation; strict admission throws `AdmissionSetChangedException` for full proxy rollback and the dispatcher retries once, while safe `send` commits the human source plus a deterministic fallback SYSTEM notice if the set changed again.
- Lock external installed bot rows `FOR NO KEY UPDATE` before the conversation lock for per-bot counter ordering and install/owner serialization; keep built-in-only routing off that write lock while preserving conversation-lock serialization.
- Perform current source/reply capability admission from fresh SQL under parent/bot/conversation locks, mapping bot availability/token generation to `BOT_UNAVAILABLE`/`BOT_TOKEN_INVALID`, chat/install/block/E2EE to `BOT_CHAT_UNAVAILABLE`, and source revision/expiry/recall/membership/DROPPED to `BOT_SOURCE_NOT_FOUND`.
- Attribute external replies as `displayName (@username)\n` plus bounded plain text, dedup by bot/client UUID after guards with fingerprint mismatch `IDEMPOTENCY_KEY_REUSED` 409, and reuse the same restricted writer for built-in replies and deterministic SYSTEM notices without human read/streak credit or recursive update enqueue.
- Route REST and STOMP through a separate outside-transaction dispatcher bean with exactly two proxy attempts; existing constructor compatibility is kept for isolated unit tests while Spring injects the dispatcher.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 3 - Blocking test fixture] Expired-update fixture violated `bot_updates_expiry_after_created`**
- **Found during:** Task 2 gate attempt 1
- **Issue:** Setting only `expires_at = now() - interval '1 second'` violated the V49 check constraint because `created_at` was later than `expires_at`.
- **Fix:** Moved both `created_at` and `expires_at` into the past (`created_at = now() - 2 days`, `expires_at = now() - 1 day`) so the row is a valid expired row.
- **Files modified:** `server/src/test/java/com/nexachat/bot/ExternalBotConcurrencyIT.java`
- **Verification:** Task 2 attempt 3 PASS.
- **Committed in:** `f2fec85be` (part of Task 2 commit)

**2. [Rule 3 - Blocking test fixture] ACK test claimed an older scenario's READY update**
- **Found during:** Task 2 gate attempt 2
- **Issue:** `claimNext` correctly returned the oldest READY update left by earlier scenarios in the same test, so the ACK capability assertion targeted the wrong update ID.
- **Fix:** Isolated the ACK scenario by dropping prior READY fixtures before dispatching the update under test.
- **Files modified:** `server/src/test/java/com/nexachat/bot/ExternalBotConcurrencyIT.java`
- **Verification:** Task 2 attempt 3 PASS.
- **Committed in:** `f2fec85be` (part of Task 2 commit)

---

**Total deviations:** 2 auto-fixed test-fixture issues (Rule 3); no production behavior deviation.
**Impact on plan:** Required for accurate real-DB evidence; all edits stayed inside owned plan files. `UserRepository.java` needed no edit because its sorted lock helpers already existed from plan 03-01.

## Threat/Security Evidence

- **T-03-06-1 (Information disclosure, source) - mitigated:** `bot_updates` stores only source references, revision, installation/requester membership epochs and TTL (no plaintext snapshot/HTTP/after-commit enqueue). Fresh admission checks current source revision/plain/unsuppressed/not recalled/unexpired, current membership epoch, installation epoch, DIRECT both-direction blocks and E2EE off in `ExternalBotConcurrencyIT` (edit, recall, source expiry, update TTL, reinstall, leave-rejoin, both block directions, E2EE, owner suspension/disable); `materializer` revalidates the same fresh state.
- **T-03-06-2 (Tampering, IDs/replay) - mitigated:** Per-bot `next_update_id` allocation under the held bot row lock proves T1/T2 cross-chat commit ordering and rollback ID reuse without gaps (`ExternalBotConcurrencyIT.concurrentCrossChatSourcesAllocateCommitOrderedIdsAndRollbackReusesUnpublishedId`); installed-set change races prove strict rollback/retry and safe fallback (`dispatcherRetriesOnceOnInstalledSetChangeWhileSafeSendFallsBackToNotice`); fenced claim/ACK/retry predicates reject stale leases/generations.
- **T-03-06-3 (Elevation/Spoofing, reply) - mitigated:** `sendExternalBotMessage` validates current token generation/token-active, active HUMAN owner, bot available, exact chat/source/reply references, installation/membership epochs, source eligibility and blocks/E2EE before dedup, and never accepts human-send JSON for bots. `BotMessageDispatchTest` proves guard-before-dedup and no human read/streak/queue recursion; `ExternalBotConcurrencyIT` proves a matching dedup replay still fails after guard invalidation (owner suspend, disable, rotate/revoke, recall, etc.).
- **T-03-06-4 (Denial of service, admission) - mitigated:** Bounded capture locks at most 32 installed bots and their users/owners, external bot IDs only, one direct peer and sender; at most two total dispatcher attempts; `ExternalBotConcurrencyIT.sourceAndUpdateTtlFollowTheShorterBoundAndFullQueuePreservesSourceWithBusyNotice` proves TTL `min(source,24h)` and 10,000-pending queue cap preserving source with busy SYSTEM notice and no counter increment.
- **T-03-06-SC (Tampering/packages) - accepted:** No new dependency was added; existing Maven/JUnit/Mockito/JDBC/Flyway/Spring stack only.
- **Preservation:** Pre-existing dirty E2EE/Android/test files, EN/VI strings, `.env.example`, `README.vi.md`, `docker-compose.yml`, `docs/README.md`, `docs/architecture/e2ee.md`, `docs/operations/e2ee-preview.vi.md`, `E2eeVerificationBoundaryTest.java` and the recovery sentinel were not modified, staged or committed. No real HTTP/webhook transport, deployment, push/PR or third-party messages occurred; no HTTP runs inside the source transaction.
- **Pending acceptance:** Phase 2 device UAT and Phase 3 device/runtime acceptance remain pending; no Android device/emulator/AVD, webhook HTTPS transport, real polling/webhook worker or real third-party bot messaging was exercised.

## Issues Encountered

- **Task 2 attempt 1:** test fixture violated `bot_updates_expiry_after_created`; fixed by moving `created_at` and `expires_at` into the past together.
- **Task 2 attempt 2:** `claimNext` returned the oldest READY row from earlier scenarios; fixed by isolating READY rows before the ACK scenario.
- **Legacy unit expectations outside owned scope:** `server/src/test/java/com/nexachat/user/UserBlockServiceTest.java` and `server/src/test/java/com/nexachat/bot/BotHumanRelationshipGuardTest.java` still assert the pre-03-06 `lockForKeyShareSorted` block/unblock call (3-03 deferred this upgrade). They were not modified per plan ownership and were not part of the declared 03-06 gates; a follow-up tracked update will be needed when those suites run. The named 03-06 gates pass and real DB block semantics are proven in `ExternalBotConcurrencyIT`. **Root resolution:** commit `d28c0adfa` updated those two assertions to `lockForNoKeyUpdateSorted`; bounded regression run `UserBlockServiceTest,BotHumanRelationshipGuardTest` passes 17 tests (8 + 9) with exit 0.
- **Task 1 evidence rerun:** Task 1 unit gate was re-run after Task 2 code landed (attempt 2) to keep clean reports for the current committed source; the earlier passing attempt log/exit is preserved and the same 17 tests are not double-counted.

## User Setup Required

None - no external service configuration or manual data change required.

## Next Phase Readiness

- Plan 03-07 can consume `BotUpdateRepository.claimNext/ack/retry/drop`, `BotUpdateMaterializer.materialize` for minimal fresh poll updates, and `MessageService.sendExternalBotMessage`/`ExternalBotSend` for the Bot API `sendMessage` endpoint; current token generation comes from `BotPrincipal` and is fenced inside the reply transaction.
- Plans 03-09/03-10 can reuse `BotUpdateRepository` fenced lease/retry/drop/cleanup methods and `BotUpdateMaterializer` for fresh webhook publication admission after DNS; `BOT_DELIVERY_CHANGED`/mode/generation checks belong in those plans.
- Blocker/limit: webhook HTTPS transport, poll/webhook worker loops, Android runtime/device UAT and real third-party messaging remain pending and were not simulated as passed.

## Self-Check: PASSED

- Created files exist on disk: `server/src/main/java/com/nexachat/bot/BotSourceAdmission.java`, `server/src/main/java/com/nexachat/bot/BotUpdateRepository.java`, `server/src/main/java/com/nexachat/bot/BotUpdateMaterializer.java`, `server/src/main/java/com/nexachat/message/MessageSendDispatcher.java`, `server/src/test/java/com/nexachat/bot/ExternalBotConcurrencyIT.java` (verified).
- Both owned task commits exist in git: `311cd4e4d`, `f2fec85be` (verified via `git log`/`git show --name-only`).
- Named gates: Task 1 unit gate PASS (17 tests, attempts 1 and 2), Task 2 verify gate PASS (17 unit + 5 real PostgreSQL IT = 22 distinct across gates); `git diff --check` on owned paths PASS; owned working tree clean.
- Task commits contain only owned plan paths; unrelated dirty baseline files were not modified, staged or committed. SUMMARY committed separately.
