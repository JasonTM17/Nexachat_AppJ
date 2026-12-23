---
phase: 03-botfather-and-external-bot-delivery
plan: "10"
subsystem: bot-webhook-durable-worker
tags: [bots, webhook, durable-worker, lease-generation, fenced-ack, retry-backoff, retry-after, privacy-races, postgres-latches, synthetic-https]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "09"
    provides: Encrypted webhook secret, owner/Bot API configuration control, current generation fences and retain/drop semantics
  - phase: 03-botfather-and-external-bot-delivery
    plan: "08"
    provides: Pinned public HTTPS transport, destination policy, bounded DNS/HTTP properties and test-only synthetic seams
  - phase: 03-botfather-and-external-bot-delivery
    plan: "07"
    provides: Durable bot_updates queue rows, ordered update IDs, poll/materializer pattern and current source capability checks
provides:
  - Bounded four-slot ordered webhook worker with one in-flight update per bot, SKIP LOCKED oldest-head claims, 30s lease UUID/generation fencing and no younger-row skipping
  - Fresh locked webhook publication admission after DNS preparation with current owner/token/config/secret/generation/source/install/member/privacy guards and no parent expansion
  - Fenced 2xx ACK, fenced retry/status/backoff, 429 Retry-After cap, TTL cleanup, restart lease reclamation and stale-2xx isolation from new generations
  - Synthetic trusted HTTPS/DNS worker ITs and real PostgreSQL race ITs proving privacy-before-admission, admitted-bytes limitation, stale ACK predicate 0 and real lock blocking
affects: [03-15, 03-18, 03-19]
tech-stack:
  added: []
  patterns:
    - Worker tick captures only the oldest live pending head per eligible WEBHOOK bot; claim uses bot-level FOR NO KEY UPDATE SKIP LOCKED and FOR UPDATE head selection so competing instances skip locked bots and never jump a backoff head
    - DNS preparation runs outside all transactions; fresh locked admission then locks captured sorted users -> bot -> delivery -> conversation FOR SHARE, fences exact lease/claim/delivery/credential generations, and verifies current WEBHOOK mode, URL and encrypted secret material
    - ACK, retry, drop and status updates share one transaction with exact lease UUID + claim generation + delivery generation predicates; stale 2xx or failures leave newer generations untouched
    - Retry delay is min(300, 2^min(attempt,8)) plus bounded jitter; 429 Retry-After is honored and capped at the retry maximum (<=300s); updates remain retried until TTL with no silent give-up
    - Synthetic HTTPS server + generated truststore + loopback address mapping + controllable DNS lookup/gate are test-only seams; no production private-destination or trust-all bypass exists
key-files:
  created:
    - server/src/main/java/com/nexachat/bot/delivery/BotWebhookWorker.java
    - server/src/test/java/com/nexachat/bot/BotWebhookDeliveryIT.java
    - server/src/test/java/com/nexachat/bot/BotWebhookConcurrencyIT.java
  modified:
    - server/src/main/java/com/nexachat/bot/BotUpdateMaterializer.java
    - server/src/main/java/com/nexachat/bot/BotUpdateRepository.java
    - server/src/main/java/com/nexachat/bot/BotDeliveryRepository.java
    - server/src/test/java/com/nexachat/bot/BotTestSupport.java
key-decisions:
  - Keep the worker stateless across restarts: all ordering/lease/generation state lives in bot_updates/bot_delivery; an active lease is respected and only an expired CLAIMED lease is reclaimed with a new UUID and incremented claim generation.
  - Suppress publication bytes when privacy/source/chat policy is committed before fresh locked admission (fenced DROPPED reasons chat_unavailable/source_ineligible), while admitted bytes are not retracted and only current lease/claim/delivery generation can ACK a 2xx.
  - Treat missing encryption key as fail-closed at tick time (no claim, pending retained); missing secret, suspended owner, revoked token and POLLING mode are eligibility exclusions that never claim or drop pending updates.
  - Auto-schedule the worker in production while suppressing implicit background ticks under the integration-test profile so existing and new ITs drive real PostgreSQL latches deterministically via runOnce().
  - Use real PostgreSQL locks/pg_session_activity blockers plus bounded test latches (DNS lookup gate, held HTTPS response) rather than arbitrary sleeps to create races.
requirements-completed: [BF-02, BF-05, BF-06, BF-09]
duration: ~14min
completed: 2026-12-23
---

# Phase 03 Plan 10: Durable Webhook Worker, Retries, Generations and Concurrency Gates Summary

**Durable four-slot fenced webhook worker with oldest-head leases, fresh locked privacy admission, bounded backoff/Retry-After retries and real PostgreSQL race evidence.**

## Performance

- **Duration:** ~14 min
- **Started:** 2026-12-23T09:23:00Z (approx)
- **Completed:** 2026-12-23T09:38:00Z (approx; 2026-12-23 16:38 +07)
- **Tasks:** 2/2 completed
- **Files modified:** 7 unique owned paths (3 created, 4 modified)

## Accomplishments

- Added `BotWebhookWorker` with a bounded four-thread delivery pool/semaphore, single oldest in-flight update per bot, DNS preparation outside transactions, fresh locked admission, HTTP total timeout reuse from the 03-08 transport, and fenced ACK/retry/drop/status updates.
- Extended `BotUpdateRepository` with ordered `claimOldestWebhook` (bot reservation `SKIP LOCKED`, oldest live pending head only, active lease respected, expired lease reclaimed with new lease UUID/claim generation/attempt increment) and fenced `dropClaimed`.
- Extended `BotDeliveryRepository` with due-head capture, locked current webhook publication material checks, and generation-fenced success/failure status updates.
- Extended `BotUpdateMaterializer` with bounded parent capture plus fresh locked webhook admission (`captureWebhookParents`/`admitWebhook`) fencing exact lease/claim/credential/delivery generations, current owner/token/config/secret/source/install/member/E2EE/block state, and capturing no new parents after DNS.
- Added `BotTestSupport` synthetic test-only HTTPS/DNS seams (generated keytool truststore, JDK `HttpsServer` on loopback, synthetic public DNS map, controllable DNS gate/held HTTP response, scripted statuses) and shared real-API fixtures.
- Added `BotWebhookDeliveryIT` (9 tests) covering exact Update/secret header/body/current status/ACKed capability, 500 backoff + same update identity, 429 Retry-After capped at 300s, redirect, DNS failure, TLS mismatch, timeout, restart lease preservation/reclaim + stale old lease predicates, and polling/missing-secret/missing-key/suspended-owner fail-closed eligibility.
- Added `BotWebhookConcurrencyIT` (13 tests) covering E2EE, uninstall, source revision/delete, membership epoch, config change, drop, token rotate/revoke, owner suspension, bot delete races before admission; admitted-bytes config change with stale 2xx predicate 0, new-generation ordered delivery and duplicate update identity; E2EE after admission not retracted; and a real PostgreSQL parent-row blocker pausing materialization.

## Task Commits

Each task was committed atomically on owned paths only:

1. **Task 1: Ordered durable worker/fenced ACK** - `1541a0877` (feat)
2. **Task 2: Synthetic HTTPS/actual PostgreSQL worker races** - `4092be60e` (feat)

_`03-10-SUMMARY.md` is committed separately with `docs(03-10): complete ... summary`. No STATE.md, ROADMAP.md, REQUIREMENTS.md, other plans or unrelated dirty baseline files were staged or committed._

## Files Created/Modified

- `server/src/main/java/com/nexachat/bot/delivery/BotWebhookWorker.java` - Bounded ordered worker, DNS prep, admission switch, decrypt/payload/HTTP, fenced ACK/retry/drop and backoff/Retry-After logic.
- `server/src/main/java/com/nexachat/bot/BotUpdateMaterializer.java` - Bounded webhook parent capture and fresh locked publication admission with lease/claim/generation/config eligibility fences.
- `server/src/main/java/com/nexachat/bot/BotUpdateRepository.java` - `claimOldestWebhook` ordered SKIP LOCKED head claim and fenced `dropClaimed`.
- `server/src/main/java/com/nexachat/bot/BotDeliveryRepository.java` - Due-webhook-head capture, locked webhook publication config, fenced success/failure status SQL.
- `server/src/test/java/com/nexachat/bot/BotTestSupport.java` - Test-only synthetic HTTPS/DNS receiver, truststore/address mapping seams and shared owner/Bot API fixtures.
- `server/src/test/java/com/nexachat/bot/BotWebhookDeliveryIT.java` - 9 synthetic HTTPS delivery/retry/restart/eligibility tests.
- `server/src/test/java/com/nexachat/bot/BotWebhookConcurrencyIT.java` - 13 real PostgreSQL + latch/blocker race tests.

## Verification and Gate Evidence

Evidence root: `C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-10-01a29cc3`.

IT target verification before SQL: `nexachat_test|nexachat|PostgreSQL 16.16 ...` saved in `task2-it-target-verification.txt` (owned container `nexachat-botfather-03-pg` on `127.0.0.1:55448`; `docker-ps.txt` recorded read-only).

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 verify gate (attempt 2, current source) | `MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml -DskipTests compile` | PASS exit 0; BUILD SUCCESS | `task1-compile-attempt2-command.txt`, `task1-compile-attempt2.log`, `task1-compile-attempt2-exit.txt` |
| Task 1 attempt 1 (failed, preserved) | Same compile command | FAIL exit 1; missing `Optional` import in `BotDeliveryRepository` | `task1-compile-attempt1-command.txt`, `task1-compile-attempt1.log`, `task1-compile-attempt1-exit.txt` |
| Task 2 test compile (attempt 2) | `MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml -DskipTests test-compile` | PASS exit 0; BUILD SUCCESS | `task2-testcompile-attempt2-command.txt`, `task2-testcompile-attempt2.log`, `task2-testcompile-attempt2-exit.txt` |
| Task 2 test compile attempt 1 (failed, preserved) | Same test-compile command | FAIL exit 1; helper name collisions with existing private IT methods | `task2-testcompile-attempt1-command.txt`, `task2-testcompile-attempt1.log`, `task2-testcompile-attempt1-exit.txt` |
| Task 2 verify gate 1 | `IT_DB_URL=jdbc:postgresql://127.0.0.1:55448/nexachat_test IT_DB_USER=nexachat IT_DB_PASSWORD=nexachat MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=PinnedWebhookTransportTest,WebhookSecretCipherTest' '-Dit.test=BotWebhookDeliveryIT' verify` | PASS exit 0; surefire 12 + 6 tests, failsafe 9 IT tests; 0 failures/errors/skips | `task2-gate1-attempt1-command.txt`, `task2-gate1-attempt1.log`, `task2-gate1-attempt1-exit.txt`, `task2-gate1-attempt1/` |
| Task 2 verify gate 2 | `IT_DB_URL=jdbc:postgresql://127.0.0.1:55448/nexachat_test IT_DB_USER=nexachat IT_DB_PASSWORD=nexachat MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=WebhookSecretCipherTest' '-Dit.test=BotWebhookConcurrencyIT' verify` | PASS exit 0; surefire 6 tests, failsafe 13 IT tests; 0 failures/errors/skips | `task2-gate2-attempt1-command.txt`, `task2-gate2-attempt1.log`, `task2-gate2-attempt1-exit.txt`, `task2-gate2-attempt1/` |
| Diff/ownership checks | `git diff --check` on exact owned paths; `git show --stat` task commits; `git status --short -- server/` | PASS; only owned files committed; unrelated dirty baseline untouched | task commit stats |

Distinct tested classes across passing gates: `PinnedWebhookTransportTest` (12), `WebhookSecretCipherTest` (6), `BotWebhookDeliveryIT` (9), `BotWebhookConcurrencyIT` (13) = 40 distinct test invocations, no failures. Gate 1 passed first attempt; Gate 2 passed first attempt. No broader suite expansion was run.

## Decisions Made

- Keep ordering/lease state only in PostgreSQL: `claimOldestWebhook` locks only the bot row `FOR NO KEY UPDATE SKIP LOCKED` and the oldest live pending row `FOR UPDATE`; a younger row is never claimed while the head is in backoff or has an active lease.
- Suppress bytes for policy/source/chat changes committed before locked admission using fenced DROPPED reasons, but allow already-admitted bytes to complete; stale ACK/retry predicates are 0 on lease/claim/delivery generation mismatch, leaving reset READY rows for the next generation.
- Treat missing deployment encryption key as worker fail-closed at tick time (no claim, pending retained); missing secret, revoked token, suspended owner, POLLING mode are eligibility exclusions rather than destructive drops.
- Auto-schedule the worker in production, but suppress implicit background ticks when the Spring `it` profile is active so real PostgreSQL latch/blocker ITs and existing webhook-control ITs drive `runOnce()` deterministically without background interference.
- Keep synthetic HTTPS/DNS seams test-only in `BotTestSupport.SyntheticWebhookConfiguration` (primary policy/transport beans built through package-private constructors via reflection); production configuration has no private-destination or trust-all toggle.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 3 - Blocking compile] Missing `Optional` import in `BotDeliveryRepository`**
- **Found during:** Task 1 compile attempt 1
- **Issue:** New `currentWebhookForPublication` and `captureDueWebhookHeads` used `Optional` without importing it on Java 21 compilation.
- **Fix:** Added `import java.util.Optional;`.
- **Files modified:** `server/src/main/java/com/nexachat/bot/BotDeliveryRepository.java`
- **Verification:** Task 1 compile attempt 2 passed BUILD SUCCESS; Task 2 gates passed.
- **Committed in:** `1541a0877` (Task 1 commit)

**2. [Rule 3 - Blocking test compile] Shared helper names collided with existing private IT methods**
- **Found during:** Task 2 test-compile attempt 1
- **Issue:** `BotTestSupport`'s protected `createExternalBot`/`updateState` were overridden with weaker private access in `BotHumanRelationshipsIT`, `BotWebhookControlIT` and `ExternalBotFlowIT`.
- **Fix:** Renamed shared helpers to `createOwnedExternalBot` and `botUpdateState` and updated the new ITs.
- **Files modified:** `server/src/test/java/com/nexachat/bot/BotTestSupport.java`, `BotWebhookDeliveryIT.java`, `BotWebhookConcurrencyIT.java`
- **Verification:** Task 2 test-compile attempt 2 passed; both verify gates passed.
- **Committed in:** `4092be60e` (Task 2 commit)

**3. [Rule 2 - Test determinism] Background worker scheduling suppressed under IT profile**
- **Found during:** Task 1 design review against existing `BotWebhookControlIT` (which configures real WEBHOOK mode with pending READY rows and key set)
- **Issue:** An always-on background tick would race existing webhook-control assertions and new latch-controlled race ITs; production scheduling is still required.
- **Fix:** `BotWebhookWorker` auto-schedules by default in production, but skips implicit scheduling when the active Spring profile is `it`; new ITs call `runOnce()` explicitly. No worker logic, lease/eligibility behavior or retry path differs under tests.
- **Files modified:** `server/src/main/java/com/nexachat/bot/delivery/BotWebhookWorker.java`
- **Verification:** Both Task 2 gates pass deterministically; existing ITs compile unchanged.
- **Committed in:** `1541a0877` (Task 1 commit)

---

**Total deviations:** 3 auto-fixed (2 blocking compile issues, 1 test determinism guard); no contract or behavior deviation from the plan. No new files outside the plan's `files_modified` list were added.

## Issues Encountered

- Task 1 compile attempt 1 failed on the missing `Optional` import; fixed before attempt 2 passed. Evidence preserved separately and not counted as passing coverage.
- Task 2 test-compile attempt 1 failed on inherited private helper name collisions; fixed before attempt 2 compiled and both gates passed.
- No fork JVM crash, no page-file/DOS errno 1455, no failed verify gate attempts, and no retained failure requiring recovery.

## Threat/Security Evidence

- **T-03-10-1 (Information disclosure, publication) - mitigated:** `BotWebhookConcurrencyIT` proves E2EE, uninstall, source deletion/revision, membership epoch, config change, drop, token rotate/revoke, owner suspension and bot delete committed before admission suppress HTTP bytes; `BotWebhookDeliveryIT` proves missing secret/key, POLLING mode and suspended owner never claim/deliver. Admitted-bytes limitation is separately proven: E2EE or config committed after the receiver accepted bytes cannot retract them, and only current lease/claim/delivery generation can ACK.
- **T-03-10-2 (Tampering, ACK/retry) - mitigated:** `claimOldestWebhook` issues a fresh lease UUID and incremented claim generation; `ack`, `retry` and `dropClaimed` predicate on state + lease UUID + claim generation + current delivery generation. `BotWebhookConcurrencyIT.admittedBytesWithConfigChangeBefore2xx...` proves an old in-flight 2xx ACK returns 0 and leaves new-generation head/next update READY for ordered redelivery; `BotWebhookDeliveryIT.restart...` proves active leases are preserved, expired leases reclaimed and old lease ack/retry/drop all return 0.
- **T-03-10-3 (Denial of service, worker) - mitigated:** Worker delivery pool/semaphore bounded to global 4 with one in-flight per bot; oldest-head-only prevents younger bypass; HTTP/timeout/redirect/DNS/TLS failures use safe bounded codes with fenced status and backoff `min(300, 2^min(attempt,8))+jitter`, 429 Retry-After capped at 300s, updates retried until TTL with no silent give-up; `realPostgresParentLockBlocksMaterializationUntilReleased` proves materialization waits on a real PostgreSQL row lock and proceeds on release.
- **T-03-10-SC (Tampering, packages) - accepted:** No new dependency installed; `server/pom.xml` untouched in this plan.
- **Secret/body logging:** Worker logs only failure class names or safe outcome status/codes; transport capture assertions verify exact secret header and payload without storing provider body in status. Delivery status persists only safe error codes/counts/timestamps.
- **Preservation:** Unrelated dirty baseline files (`.env.example`, `.planning/config.json`, `README.vi.md`, Android E2EE sources/tests, EN/VI strings, `docker-compose.yml`, `docs/README.md`, `docs/architecture/e2ee.md`, `docs/operations/e2ee-preview.vi.md`, `E2eeVerificationBoundaryTest.java`, recovery sentinel) were not modified, staged or committed. No worktree, branch switch, deployment, push, PR or real third-party webhook messages occurred.
- **Pending acceptance:** Phase 2 device UAT and Phase 3 device/runtime acceptance remain pending; real external receiver delivery/runtime behavior, Android management and runnable examples/docs remain pending and were not simulated as passed.

## User Setup Required

None - no external service configuration or manual data change required. The optional `NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY` env remains the fail-closed worker/config enablement requirement; worker scheduling can be disabled with `nexachat.bot.delivery.worker.enabled=false`.

## Next Phase Readiness

- Plan 03-11+ can rely on durable webhook delivery/retry/ACK semantics and current generation fences; `BotWebhookWorker` uses the existing `PinnedWebhookTransport` and `BotDeliveryProperties` worker bounds.
- Blocker/limit: device/emulator UAT, real external receiver runtime behavior, runnable examples/documentation and Android management remain pending and were not simulated as passed.

## Self-Check: PASSED

- Created/modified files verified on disk:
  - `server/src/main/java/com/nexachat/bot/delivery/BotWebhookWorker.java` - FOUND
  - `server/src/main/java/com/nexachat/bot/BotUpdateMaterializer.java` - FOUND
  - `server/src/main/java/com/nexachat/bot/BotUpdateRepository.java` - FOUND
  - `server/src/main/java/com/nexachat/bot/BotDeliveryRepository.java` - FOUND
  - `server/src/test/java/com/nexachat/bot/BotTestSupport.java` - FOUND
  - `server/src/test/java/com/nexachat/bot/BotWebhookDeliveryIT.java` - FOUND
  - `server/src/test/java/com/nexachat/bot/BotWebhookConcurrencyIT.java` - FOUND
- Commits verified in git history:
  - `1541a0877` - FOUND
  - `4092be60e` - FOUND
- Gates verified: Task 1 compile exit 0; Task 2 gate 1 exit 0 (12+6+9 tests); Task 2 gate 2 exit 0 (6+13 tests); `git diff --check` owned paths exit 0.
