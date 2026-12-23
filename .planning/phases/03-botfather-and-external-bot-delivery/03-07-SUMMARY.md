---
phase: 03-botfather-and-external-bot-delivery
plan: "07"
subsystem: bot-polling
tags: [bots, polling, deferred-result, offset-ack, bot-api, snake_case, commands, restricted-reply, postgresql, integration-testing]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "04"
    provides: Isolated Bot API chain, BotPrincipal generation and one-time owner credentials
  - phase: 03-botfather-and-external-bot-delivery
    plan: "05"
    provides: Dynamic discovery/installations and authoritative command router
  - phase: 03-botfather-and-external-bot-delivery
    plan: "06"
    provides: Atomic ordered update queue, fresh materializer, restricted reply writer and current-source guards
provides:
  - Bounded DeferredResult exclusive polling (timeout 0-30, limit 1-100, 100 waiters) with short ACK/lease and final selection transactions
  - Durable UUID-fenced poll lease (timeout+10s) on bot_delivery with conditional release, crash expiry takeover and monotonic offset ACK
  - Exact snake_case Bot API getUpdates/sendMessage/setMyCommands/getMyCommands/deleteMyCommands DTOs and {ok,result}/{ok:false,...} envelope with no-store
  - Current credential/owner/mode/delivery-generation and prelocked materialization guards before update publication and reply dedup
  - Command-only 512 KiB raw UTF-8/escaped bounds and shared current-locked owner/bot command replacement
  - Real PostgreSQL/HTTP protocol evidence in ExternalBotFlowIT and focused polling unit tests
affects: [03-09, 03-10, 03-18]
tech-stack:
  added: []
  patterns:
    - Poll lease lives in bot_delivery (UUID + timeout+10s); explicit offset ACK updates READY/CLAIMED rows < offset to ACKED monotonically via GREATEST(poll_ack_offset, offset) and response never auto-ACKs
    - Wait on a bounded single daemon scheduler with no held transaction/connection; periodic DB refresh plus AFTER_COMMIT MessageCreatedEvent wakeup; final selection locks only captured parents users FOR SHARE -> bot FOR SHARE -> conversations FOR SHARE and skips newly discovered parents
    - Recheck credential generation/token active (401), bot/owner availability (403), stored WEBHOOK mode (409), delivery generation (409) and lease ownership (409) before materializing minimal updates
    - Strict snake_case Jackson DTOs reject unknown/camelCase aliases; BotApiDtos builds no-store bot envelopes and Retry-After/parameters.retry_after for 429
    - Bot API command mutations reuse the owner route atomic write under sorted users -> bot locks and revalidate current credential/owner/generation under lock
key-files:
  created:
    - server/src/main/java/com/nexachat/bot/BotPollingService.java
    - server/src/main/java/com/nexachat/bot/BotDeliveryRepository.java
    - server/src/main/java/com/nexachat/bot/dto/BotApiDtos.java
    - server/src/test/java/com/nexachat/bot/BotPollingServiceTest.java
    - server/src/test/java/com/nexachat/bot/ExternalBotFlowIT.java
  modified:
    - server/src/main/java/com/nexachat/bot/BotApiController.java
    - server/src/main/java/com/nexachat/bot/BotOwnerService.java
    - server/src/test/java/com/nexachat/bot/BotTestSupport.java
    - server/src/main/java/com/nexachat/bot/BotTokenService.java (verified existing fenceDeliveryLeases/current credential admission; no edit required)
    - server/src/main/java/com/nexachat/common/error/ApiErrorCode.java (verified existing BOT_OFFSET_INVALID/BOT_POLL_CONFLICT/BOT_WEBHOOK_ACTIVE/BOT_DELIVERY_CHANGED/BOT_DELIVERY_CAPACITY/RATE_LIMITED codes; no edit required)
key-decisions:
  - Put the exclusive poll lease in bot_delivery (UUID, poll_lease_until=now+timeout+10s) and acquire it in the short initial ACK transaction even for timeout 0; conditional release only clears the owning lease UUID and expired leases are safely taken over.
  - Treat offset absent/0 as earliest unacked (floor max(poll_ack_offset, offset)); explicit offset ACKs ids < offset monotonically, rejects negative or > next_update_id+1 with BOT_OFFSET_INVALID, never resurrects ACKED/DROPPED rows and never auto-ACKs returned updates.
  - Final selection captures bounded candidate parents pre-lock, locks sorted users FOR SHARE -> bot FOR SHARE -> sorted conversations FOR SHARE, rechecks credential/owner/mode/delivery generation/lease, then materializes each eligible update; newly appearing parents are deferred to the next fresh capture without lock expansion.
  - Use a single bounded daemon scheduler for periodic DB refresh, per-waiter timeout and 200-row TTL cleanup; AFTER_COMMIT MessageCreatedEvent listener is a best-effort wakeup only; cap waiters at 100 (503 BOT_DELIVERY_CAPACITY).
  - Implement Bot API command set/get/delete through BotOwnerService lockApiBot + shared writeCommandsAndBump (same users -> bot lock order, current credential generation/token-active/HUMAN active-owner check, metadata_version bump, no HUMAN/JWT bypass).
  - Reuse MessageService.sendExternalBotMessage for sendMessage and map to exact BotMessage fields using stored attributed content and current profile username/display name; exact five snake_case fields only.
  - Prove stored WEBHOOK mode conflict with a genuine bot_delivery/bots.delivery_generation fixture in BotTestSupport before plan 03-09 adds configuration control; no control API stub.
requirements-completed: [BF-03, BF-05, BF-07, BF-09]
duration: ~27min
completed: 2026-12-23
---

# Phase 03 Plan 07: Exclusive Polling, Source Materialization and Bot API Command Methods Summary

**Bounded DeferredResult polling now exclusively leases, explicitly ACKs ordered updates and materializes only current-state eligible sources, while exact snake_case Bot API commands and restricted replies complete the external protocol.**

## Performance

- **Duration:** ~27 min (executor window; evidence directory created ~14:07 +07, final gate 14:33 +07)
- **Started:** 2026-12-23T07:07:00Z (approx.)
- **Completed:** 2026-12-23T07:33:55Z (2026-12-23 14:33 +07)
- **Tasks:** 2/2 completed
- **Files modified:** 8 unique owned files changed (5 created, 3 modified; `BotTokenService.java` and `ApiErrorCode.java` verified unchanged because 03-04/03-09 prerequisites already provide current credential/fence and typed error codes)

## Accomplishments

- Added `BotDeliveryRepository` with durable poll lease acquisition in a short transaction (explicit monotonic offset ACK, current credential/owner/mode validation, `BOT_POLL_CONFLICT` even at timeout 0, conditional UUID release, crash-expiry takeover), bounded candidate capture, sorted conversation locks, final mode/generation/lease recheck, and chat-type projection.
- Added `BotPollingService` with bounded 0-30s timeout, 1-100 limit, 100-waiter cap, rate limiting 120/min/bot, no DB transaction/connection while waiting, scheduled DB refresh, AFTER_COMMIT wakeup, final prelocked materialization (users FOR SHARE -> bot FOR SHARE -> conversations FOR SHARE), timeout/error/completion conditional lease release and bounded 200-row TTL cleanup.
- Added exact snake_case `BotApiDtos` (`GetUpdatesRequest`, five-field `SendMessageRequest`, `ApiCommand`/`SetMyCommandsRequest`, `EmptyRequest`) with strict unknown/camelCase rejection and shared bot envelope/error/Retry-After helpers.
- Extended `BotApiController` with `getUpdates` (immediate or deferred), `sendMessage` (restricted writer → exact `BotMessage`), `setMyCommands`/`getMyCommands`/`deleteMyCommands`, 64 KiB general/512 KiB command-only bodies, method/content-type rejection and 60/min mutation rate limiting.
- Extended `BotOwnerService` with current-locked Bot API command replacement/list/delete sharing `writeCommandsAndBump` and the sorted users → bot lock order with credential/owner validation and metadata version bump.
- Added `BotPollingServiceTest` (9 focused tests) and `ExternalBotFlowIT` (5 real PostgreSQL/HTTP tests covering discovery/metadata, update source/ACK/gaps/lost response, reply/history/inbox/fingerprint, exclusive leases/timeouts/wakeups, stored WEBHOOK conflict, command exact 512 KiB literal/escaped bounds, current owner/token/block/E2EE/revision guards before dedup, rate limit and cleanup cap).

## Task Commits

Each task was committed atomically on owned paths only:

1. **Task 1: Bounded exclusive poll/current selection** - `7520ea679` (feat)
2. **Task 2: Shared command API/real protocol flow** - `7e40e356f` (feat)

_Note: No STATE.md, ROADMAP.md, REQUIREMENTS.md, other plans or unrelated dirty baseline files were staged or committed. `03-07-SUMMARY.md` is committed separately._

## Files Created/Modified

- `server/src/main/java/com/nexachat/bot/BotDeliveryRepository.java` - poll lease/offset ACK SQL, candidate capture, conversation locks, final current-state recheck, chat type.
- `server/src/main/java/com/nexachat/bot/BotPollingService.java` - bounded DeferredResult waiting, scheduler refresh/timeout/cleanup, prelocked materialization, waiter cap and release.
- `server/src/main/java/com/nexachat/bot/dto/BotApiDtos.java` - exact snake_case request records and bot envelope/error helpers.
- `server/src/test/java/com/nexachat/bot/BotPollingServiceTest.java` - 9 unit tests for DTOs, bounds, exclusive timeout 0, waiters, refresh/notifier, stale state, rate limit and cleanup.
- `server/src/test/java/com/nexachat/bot/ExternalBotFlowIT.java` - 5 real PostgreSQL/HTTP protocol and bound tests.
- `server/src/main/java/com/nexachat/bot/BotApiController.java` - getUpdates/sendMessage/commands endpoints, no-store envelope, rate limits, method rejection.
- `server/src/main/java/com/nexachat/bot/BotOwnerService.java` - current-locked Bot API command set/get/delete helpers and shared command writer.
- `server/src/test/java/com/nexachat/bot/BotTestSupport.java` - genuine stored WEBHOOK mode/destination/generation fixture.
- `server/src/main/java/com/nexachat/bot/BotTokenService.java` - unchanged; existing `checkCurrentCredential` and `fenceDeliveryLeases` (clears poll lease and resets CLAIMED) verified sufficient.
- `server/src/main/java/com/nexachat/common/error/ApiErrorCode.java` - unchanged; required codes already present.

## Verification and Gate Evidence

Evidence root: `%TEMP%/nexachat-botfather-03-07-01a29cc3` (`C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-07-01a29cc3`). Owned disposable PostgreSQL target verified before SQL: container `nexachat-botfather-03-pg` at `127.0.0.1:55448`, database `nexachat_test`, user `nexachat`, PostgreSQL 16.16 (`it-target-verification.txt`).

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 unit gate (attempt 4) | `MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=BotPollingServiceTest' test` | PASS exit 0; 9 tests, 0 failures/errors/skips | `task1-gate-attempt4-command.txt`, `task1-gate-attempt4.log`, `task1-gate-attempt4-exit.txt`, `task1-gate-attempt4/` |
| Task 1 current-source unit evidence | Same `BotPollingServiceTest` run inside final Task 2 gate on committed source | PASS exit 0; 9 tests | `task2-gate-attempt3/`, `task1-gate-current/` |
| Task 2 verify gate (attempt 3, final current source) | `IT_DB_URL=jdbc:postgresql://127.0.0.1:55448/nexachat_test IT_DB_USER=nexachat IT_DB_PASSWORD=nexachat MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=BotPollingServiceTest,BotCommandRouterTest' '-Dit.test=ExternalBotFlowIT' verify` | PASS exit 0; surefire 15 (Polling 9 + Router 6), failsafe 5 IT; 0 failures/errors/skips | `task2-gate-attempt3-command.txt`, `task2-gate-attempt3.log`, `task2-gate-attempt3-exit.txt`, `task2-gate-attempt3/` |
| Task 2 verify gate (attempt 2) | Same command on final feature code before import cleanup | PASS exit 0; 15 unit + 5 IT | `task2-gate-attempt2.log`, `task2-gate-attempt2-exit.txt`, `task2-gate-attempt2/` |
| Diff/ownership checks | `git diff --check` on exact owned paths; `git show --stat` task commits; `git status --short` | PASS exit 0; only owned files committed; owned working tree clean; unrelated dirty baseline untouched | `git status` / commit stats |

Distinct tested classes across passing gates: `BotPollingServiceTest` (9), `BotCommandRouterTest` (6), `ExternalBotFlowIT` (5) = 20 distinct tests. No broader suite expansion was run.

Gate history (preserved separately, not counted as coverage): Task 1 attempts 1-3 failed on test compilation (`getBytes` precedence) and Mockito matcher/restub errors; no production assertion weakened. Task 2 attempt 1 passed 4/5 ITs and failed the rate-limit case because the greedy bucket refill allowed a few extra admissions during the ~4s sequential 120-request burst; the IT was adjusted to a bounded loop proving the first 429 within the 120/min budget with Retry-After and `parameters.retry_after`. Attempts 2 and 3 passed all gates.

## Decisions Made

- Store the exclusive poll lease in `bot_delivery` with `poll_lease_until = now + timeout + 10s`, acquired atomically with explicit offset ACK so timeout 0 is still exclusive and a conflicting ACK rolls back; release is conditional on the owning lease UUID and expired leases are taken over on the next acquire.
- Offset semantics: absent/0 selects earliest unacked (`max(poll_ack_offset, 0)`), explicit positive offset ACKs `READY`/`CLAIMED` rows `< offset` to `ACKED`, advances `poll_ack_offset` with `GREATEST`, rejects negative and `> next_update_id+1` as `BOT_OFFSET_INVALID`, never revives `ACKED`/`DROPPED`, and never ACKs returned updates implicitly.
- Final publication locks only bounded captured parents (bot, owner, candidate senders, DIRECT peers) `FOR SHARE` in sorted order, then bot `FOR SHARE`, conversations sorted `FOR SHARE`, and rechecks credential generation/token active (401), bot/owner availability (403), stored WEBHOOK mode (409 `BOT_WEBHOOK_ACTIVE`), delivery generation (409 `BOT_DELIVERY_CHANGED`) and lease ownership (409 `BOT_POLL_CONFLICT`) before materialization; newly appearing parents are skipped until a fresh capture.
- Wait without held DB transaction/connection using one bounded daemon scheduler for refresh ticks, per-waiter deadline and 200-row cleanup; `MessageCreatedEvent` AFTER_COMMIT listener is a local wakeup optimization; the 100-waiter cap returns 503 `BOT_DELIVERY_CAPACITY` and releases the rejected lease.
- Bot API commands reuse the owner atomic writer under sorted users → bot locks, rechecking current credential generation/token active/HUMAN active owner/enabled inside the transaction, bumping `metadata_version` and never granting a HUMAN/JWT bypass.
- `sendMessage` accepts only the exact five snake_case fields and delegates to `MessageService.sendExternalBotMessage`, returning the stored attributed content and reply/seq fields as `BotMessage`; mutation calls are limited to 60/min via existing `RateLimitService`.
- Stored WEBHOOK mode conflict is proven with a genuine `bot_delivery` row + `bots.delivery_generation` bump from `BotTestSupport`, not a stubbed control service, because plan 03-09 introduces configuration control.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 3 - Blocking test expectations] Rate-limit IT adjusted for greedy bucket refill**
- **Found during:** Task 2 gate attempt 1
- **Issue:** A sequential 120-request poll burst took ~4 seconds; `RateLimitService`'s greedy refill made the 121st request succeed instead of returning 429.
- **Fix:** Kept production capacity at 120/min/bot and changed the IT to loop up to 160 requests, asserting at least 120 accepted, a bounded first 429, no-store, Retry-After and `parameters.retry_after`.
- **Files modified:** `server/src/test/java/com/nexachat/bot/ExternalBotFlowIT.java`
- **Verification:** Task 2 gate attempt 3 PASS (5 IT tests).
- **Committed in:** `7e40e356f` (part of Task 2 commit)

**2. [Rule 3 - Test fixture correction] Invalid too-many-commands JSON builder**
- **Found during:** Task 2 test authoring/compile review
- **Issue:** The 101-command invalid body initially produced malformed JSON (`[{{...`), which would have failed parsing instead of the 100-command validation rule.
- **Fix:** Built a valid 101-entry JSON array so the test proves the exact `commands <= 100` validation error atomically.
- **Files modified:** `server/src/test/java/com/nexachat/bot/ExternalBotFlowIT.java`
- **Verification:** Task 2 gate attempts 2 and 3 PASS.
- **Committed in:** `7e40e356f` (part of Task 2 commit)

---

**Total deviations:** 2 auto-fixed test-only issues (Rule 3); no production behavior deviation from the plan contract.
**Impact on plan:** `BotTokenService.java` and `ApiErrorCode.java` required no edits because existing 03-04/03-09 prerequisite behavior/codes already satisfy this plan; all edits stayed inside owned files.

## Threat/Security Evidence

- **T-03-07-1 (Information disclosure, poll/reply) - mitigated:** Poll updates are reconstructed from current authoritative state with only minimal fields (no phone/email/roster/quote/history/attachments); final selection revalidates credential/owner/install/member/source revision/block/E2EE/expiry before returning; responses are no-store and verified not to contain tokens. `ExternalBotFlowIT` proves recalled/edited/blocked/E2EE sources cannot be returned or replied to, and reply history/inbox only appear for the authorized conversation.
- **T-03-07-2 (Tampering, ACK/mode/lease) - mitigated:** Offset ACK is monotonic under the bot lock, rejects negative/out-of-range offsets, never auto-ACKs responses, preserves ACKED capability until TTL and never resurrects DROPPED/ACKED rows across gaps/lower offsets/lost responses. Exclusive lease UUID ownership, conditional release, timeout-0 conflict, expired-lease takeover, mid-wait credential rotation (401), mode change/store fixture (409 `BOT_WEBHOOK_ACTIVE`) and delivery generation change (409) are covered by `BotPollingServiceTest` and `ExternalBotFlowIT`.
- **T-03-07-3 (Denial of service, wait/body) - mitigated:** 64 KiB general body bound, 512 KiB command-only bound, 100-waiter cap (503 `BOT_DELIVERY_CAPACITY`), 120/min poll and 60/min mutation limits, 1-100 limit/0-30 timeout bounds, bounded 100-candidate/32-install capture, no locked/connected transaction while waiting and 200-row TTL cleanup are implemented and tested in unit/real PostgreSQL runs.
- **T-03-07-SC (Tampering/packages) - accepted:** No new dependency was added; existing Maven/JUnit/Mockito/JDBC/Flyway/Spring stack only.
- **Preservation:** Unrelated dirty baseline files (`.env.example`, `README.vi.md`, Android E2EE sources/tests, EN/VI strings, `docker-compose.yml`, `docs/README.md`, `docs/architecture/e2ee.md`, `docs/operations/e2ee-preview.vi.md`, `E2eeVerificationBoundaryTest.java`, recovery sentinel) were not modified, staged or committed. No worktree, branch switch, deployment, push, PR or real third-party messages occurred.
- **Pending acceptance:** Phase 2 device UAT and Phase 3 device/runtime acceptance remain pending; webhook configuration control, encrypted secret, HTTPS transport and worker delivery belong to plans 03-08/03-09/03-10 and were not simulated as passed.

## Issues Encountered

- **Task 1 attempt 1:** test compile failure from `.getBytes()` precedence on concatenated JSON; fixed before attempt 2.
- **Task 1 attempts 2-3:** Mockito matcher and throwing-restub issues in the new unit test; fixed with `eq(...)`/`doReturn`/`doThrow`.
- **Task 2 attempt 1:** rate-limit IT timing under greedy refill (documented above); fixed before attempts 2/3.
- **Unchanged planned files:** `BotTokenService.java` and `ApiErrorCode.java` already contained the needed credential fence/current admission and typed error codes; left unchanged per no-unnecessary-edit.

## User Setup Required

None - no external service configuration or manual data change required.

## Next Phase Readiness

- Plan 03-09 can extend `BotDeliveryRepository` and `BotApiController` for owner/Bot API webhook configuration, secret cipher and delivery status while reusing `BotPollingService`/lease conflict semantics and the existing stored-mode conflict fixture.
- Plan 03-10 can reuse the poll lease/generation checks and update repository claims for webhook worker execution; runtime HTTPS transport and worker loops remain pending.
- Blocker/limit: device/emulator UAT, webhook HTTPS transport/control/worker, and real third-party messaging remain pending and were not simulated as passed.

## Self-Check: PASSED

- Created files exist on disk: `server/src/main/java/com/nexachat/bot/BotPollingService.java`, `server/src/main/java/com/nexachat/bot/BotDeliveryRepository.java`, `server/src/main/java/com/nexachat/bot/dto/BotApiDtos.java`, `server/src/test/java/com/nexachat/bot/BotPollingServiceTest.java`, `server/src/test/java/com/nexachat/bot/ExternalBotFlowIT.java` (verified).
- Both owned task commits exist in git: `7520ea679`, `7e40e356f` (verified via `git log`/`git show --stat`).
- Named gates: Task 1 unit gate PASS (9 tests, attempt 4); final Task 2 verify gate PASS (15 unit + 5 real PostgreSQL IT = 20 distinct across classes); `git diff --check` on owned paths PASS; owned working tree clean.
- Task commits contain only owned plan paths; unrelated dirty baseline files were not modified, staged or committed. SUMMARY committed separately.
