---
phase: 03-botfather-and-external-bot-delivery
plan: "01"
subsystem: database
tags: [postgresql, flyway, jdbc, bots, account-kind, sql-triggers, integration-testing]
requires:
  - phase: 02-bots-slash-commands
    provides: V47/V48 built-in bot identities and installation roster, BotCatalog/BotService/FeatureItSupport, Flyway/JDBC test infrastructure
provides:
  - Complete V49 schema for dynamic bots, commands, delivery config, ordered update queue and credential operations
  - Immutable HUMAN/BOT users.account_kind with generic SQL guards for credentials, roster, contacts, blocks and installations
  - Installation/membership epochs and sorted SHARE / NO KEY UPDATE user lock helpers
  - BotRegistryRepository projections with real delivery counts and secret-free status
  - Fresh and V48 upgrade migration plus direct-SQL guard evidence in BotIdentityIT
affects: [03-02, 03-03, 03-04, 03-05, 03-06, 03-07, 03-09, 03-10, 03-18]
tech-stack:
  added: []
  patterns:
    - Immutable users.account_kind with SQL triggers locking parent users FOR SHARE in sorted UUID order before cross-table checks
    - V49 all-schema-first migration with built-in seed preserving VARCHAR(60)/history and existing command metadata
    - JDBC registry projections that derive status only from real READY/CLAIMED TTL rows and active leases
    - Default-method HUMAN-scoped repository wrappers preserving existing method signatures and BOT history hydration
key-files:
  created:
    - server/src/main/resources/db/migration/V49__dynamic_bot_registry.sql
    - server/src/main/java/com/nexachat/bot/BotRegistryRepository.java
    - server/src/test/java/com/nexachat/bot/BotIdentityIT.java
  modified:
    - server/src/main/java/com/nexachat/user/User.java
    - server/src/main/java/com/nexachat/user/UserRepository.java
    - server/src/main/java/com/nexachat/bot/BotCatalog.java
    - server/src/test/java/com/nexachat/bot/BotTestSupport.java
    - server/src/test/java/com/nexachat/testutil/ItPhoneRanges.java
key-decisions:
  - Generalize V47/V48 two-UUID bot checks into immutable users.account_kind plus triggers that lock parent users FOR SHARE in sorted order; keep the V48 roster constraint token in the trigger error message for existing Phase 2 test compatibility.
  - Expose real delivery status only from READY/CLAIMED rows within TTL and CLAIMED rows with a live lease; read delivery generation only from bots.delivery_generation and never project hashes or secret material.
  - Keep the legacy BotDto constructor and built-in handlers while adding kind/enabled/metadataVersion additively.
  - Keep UserRepository method signatures as default HUMAN-scoped wrappers so existing callers/Mockito tests remain compatible while BOT history hydration uses untouched JPA finders.
requirements-completed: [BF-01, BF-02, BF-03, BF-09]
duration: ~48min
completed: 2026-12-23
---

# Phase 3 Plan 1: Dynamic Bot Registry Schema and Identity Evidence Summary

**V49 provides the complete dynamic bot registry, durable delivery/update schema, immutable HUMAN/BOT identity and generic SQL guards, with real PostgreSQL fresh/V48-upgrade identity evidence.**

## Performance

- **Duration:** ~48 min
- **Started:** 2026-12-22T20:05:00Z (evidence directory created ~03:05 +07)
- **Completed:** 2026-12-22T20:53:25Z
- **Tasks:** 2/2 completed
- **Files modified:** 8 owned files (3 created, 5 modified)

## Accomplishments

- Created `V49__dynamic_bot_registry.sql` with `users.account_kind`, `bots`, `bot_commands`, `bot_delivery`, `bot_updates`, `bot_credential_operations`, `conversation_bots.installation_epoch`, `conversation_members.membership_epoch`, built-in seed metadata and all declared indexes.
- Enforced credential-free BOT identity and human-only roster/contact/block/installation relationships with generic SQL triggers whose parents are locked `FOR SHARE` in sorted UUID order; preserved HUMAN sign-in-anchor and suspended-HUMAN policy.
- Added `User.AccountKind`/`isBot()`/`createBot`, HUMAN-scoped repository lookups/auth validity/search wrappers, `lockForShareSorted` and `lockForNoKeyUpdateSorted`, while keeping BOT history sender hydration untouched.
- Added `BotRegistryRepository` projections for profiles, commands, installed snapshots/parent IDs, discover keyset cursor, and real current-delivery counts/status with no secret material.
- Updated `BotCatalog` additively, reseeded built-ins via the registry after IT user truncation, registered all 12 final Phase 3 IT phone ranges, and proved fresh/V48 upgrade, direct SQL guards, epochs, tombstone FKs and real queue counts in `BotIdentityIT`.

## Task Commits

Each task was committed atomically on owned paths only:

1. **Task 1: Generic BOT model/SQL boundary** - `ebd82120b` (feat)
2. **Task 2: Registry metadata and actual identity evidence** - `de7ef81dd` (feat)

_Note: Task 1 was amended before Task 2 to include the roster compatibility token in the V49 trigger message; no STATE/ROADMAP/REQUIREMENTS or unrelated dirty files were committed._

## Files Created/Modified

- `server/src/main/resources/db/migration/V49__dynamic_bot_registry.sql` - Complete dynamic registry/delivery/queue schema, built-in seed and generic BOT SQL defenses.
- `server/src/main/java/com/nexachat/user/User.java` - `AccountKind`, immutable `account_kind` mapping, `isBot()` and `createBot`.
- `server/src/main/java/com/nexachat/user/UserRepository.java` - HUMAN-scoped phone/email/search/auth-validity wrappers, account-kind lookup and sorted SHARE/NO KEY UPDATE locks.
- `server/src/main/java/com/nexachat/bot/BotRegistryRepository.java` - JDBC registry/command/installed/delivery projections and built-in seeding.
- `server/src/main/java/com/nexachat/bot/BotCatalog.java` - Additive `BotDto` kind/enabled/metadataVersion with compatible constructor and usage-suffix helper.
- `server/src/test/java/com/nexachat/bot/BotTestSupport.java` - Re-seeds built-in users, bots, commands and delivery rows after `TRUNCATE users CASCADE`.
- `server/src/test/java/com/nexachat/testutil/ItPhoneRanges.java` - Registered exact final Phase 3 IT class ranges (`+84720`..`+84731`).
- `server/src/test/java/com/nexachat/bot/BotIdentityIT.java` - Fresh/V48 migration, active guard/mode/epoch seed and real PostgreSQL guard/history/projection evidence.

## Verification and Gate Evidence

Evidence root: `%TEMP%/nexachat-botfather-03-01-01a29cc3` (`C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-01-01a29cc3`).

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 compile | `MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml -DskipTests clean compile` | PASS exit 0; 752 source files compiled | `task1-clean-compile.log`, `task1-clean-compile-exit.txt`, `task1-clean-compile-command.txt` |
| Migration immutability | `python tools/checks/check-migrations-immutable.py` | PASS exit 0 before and after commit | `task1-migration-check.log`, `task1-migration-check-final.log` |
| IT target verification | `nexachat-botfather-03-pg` at `127.0.0.1:55448`, PostgreSQL 16.16, database `nexachat_test`, 0 tables before first Flyway run | PASS; owned disposable target only | `it-target-verification.txt` |
| Task 2 gate attempt 1 | `IT_DB_URL=jdbc:postgresql://127.0.0.1:55448/nexachat_test` `IT_DB_USER=nexachat` `IT_DB_PASSWORD=nexachat` `MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2'` `mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=BotCommandsTest' '-Dit.test=BotIdentityIT' verify` | FAIL exit 1 (recorded separately): `BotCommandsTest` 7/7; `BotIdentityIT` 3/6 failed in new test fixtures (`createGroup` requires another member; group SYSTEM message counted) | `task2-gate.log`, `task2-gate-exit.txt`, `task2-gate-attempt1/` |
| Task 2 gate attempt 2 (final) | Same command after fixture correction | PASS exit 0; `BotCommandsTest` 7/7, `BotIdentityIT` 6/6; 13 distinct tests, 0 failures/errors/skips | `task2-gate-attempt2.log`, `task2-gate-attempt2-exit.txt`, `task2-gate-attempt2/` |
| Diff checks | `git diff --check` on owned paths and `git diff --check origin/main...HEAD -- <owned paths>` | PASS exit 0 | console output; no whitespace errors |

Only fresh `nexachat_test` remains in the owned container after ITs; scratch and per-test `PostgresTestDatabase` databases were cleaned up.

## Decisions Made

- Generalize V47/V48 static two-builtin checks to immutable `users.account_kind` and generic triggers; trigger parents are locked `FOR SHARE` sorted by UUID before cross-table validation.
- Keep `BotDto` additive while preserving existing six-argument construction and built-in handler metadata so Phase 2 clients/tests remain compatible.
- Keep existing `UserRepository` method signatures (default HUMAN-scoped wrappers) and leave JPA `findById`/history sender joins untouched.
- Deliver real queue counts only from `READY`/`CLAIMED` rows within TTL and active leases; registry projections never select token hashes, ciphertext, nonces or webhook secrets.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Compatibility] Preserve V48 roster constraint token in V49 trigger error**
- **Found during:** Task 2 integration review
- **Issue:** Existing Phase 2 `BotFlowIT.databaseAlsoRejectsBuiltinBotRosterRows` asserts `conversation_members_no_builtin_bots` in the database error, but V49 replaces the V48 static CHECK with a generic BOT trigger.
- **Fix:** Included the legacy constraint token in the V49 trigger exception message while keeping the generic BOT-account rejection.
- **Files modified:** `server/src/main/resources/db/migration/V49__dynamic_bot_registry.sql`
- **Verification:** Task 2 final migration/IT gate PASS; migration immutability check PASS.
- **Committed in:** `ebd82120b` (Task 1 commit amended before Task 2 commit)

### Test-fixture corrections (no production scope change)

**2. [Rule 3 - Blocking test fixture] Group creation requires another member and emits a SYSTEM message**
- **Found during:** Task 2 gate attempt 1
- **Issue:** `createGroup` with only the creator returns 400 (`Group needs at least one other member`), and group creation inserts a `SYSTEM` message so a raw message count was one higher than the two inserted TEXT messages.
- **Fix:** Added a human member to the two affected fixtures and counted `type = 'TEXT'` messages for the history assertion.
- **Files modified:** `server/src/test/java/com/nexachat/bot/BotIdentityIT.java`
- **Verification:** Task 2 final gate PASS 13/13.
- **Committed in:** `de7ef81dd` (Task 2 commit)

---

**Total deviations:** 2 auto-fixed (1 compatibility bug, 1 blocking test fixture)
**Impact on plan:** No production behavior or scope expansion; compatibility fix preserves an existing Phase 2 test expectation and fixture correction only aligns tests with existing group rules.

## Threat/Security Evidence

- **T-03-01-1 (Spoofing/Elevation) — mitigated:** `users.account_kind` is immutable after insert and BOT rows are constrained/triggered to carry no phone/email/password/verified-email or elevated role; `BotIdentityIT` proves direct SQL credential writes (`refresh_tokens`, `email_otps`, `user_identities`, `user_device_tokens`, `e2ee_devices`) and roster/contact/block/installation writes fail, while suspended-HUMAN relationships still work.
- **T-03-01-2 (Tampering/Information disclosure) — mitigated:** Built-in seed metadata/commands equal `BotCatalog`; registry DTO projections never select `token_hash` or webhook secret ciphertext/nonce; delivery exposes only `secretConfigured`; history sender hydration remains intact after tombstone.
- **T-03-01-3 (Denial of service) — mitigated:** Discovery query/limit/cursor bounds and declared keyset/state/expiry/source indexes; READY/CLAIMED counts are bounded SQL aggregates over TTL/lease predicates, with real empty/sample counts verified.
- **T-03-01-SC (Tampering/packages) — accepted:** No new dependency was added; existing Maven/JUnit/Flyway/JDBC stack and Python stdlib only.
- **Pending acceptance:** No Android device/emulator/AVD runtime UAT, webhook HTTPS transport, or post-Phase-03 runtime certification was performed; keep both Phase 2 UAT groups and Phase 3 runtime checks pending.

## Issues Encountered

- Initial Task 2 gate attempt failed only on three newly added IT fixture expectations (group membership/system message counting); corrected and re-run successfully without changing production code. The failure and recovery are recorded separately in attempt1/attempt2 evidence, and test counts are not inflated across reruns.

## User Setup Required

None - no external service configuration or manual data change required.

## Next Phase Readiness

- Plan 03-02 can build on `UserRepository.findHumanAuthValidityById`, `findAccountKindById`, HUMAN-scoped lookups and `User.AccountKind` for JWT/STOMP/credential guards.
- Plan 03-03/03-06 can use `lockForShareSorted` / `lockForNoKeyUpdateSorted` and the V49 installation/membership epochs.
- Plan 03-04/03-05 can use `BotRegistryRepository` profiles, commands, installed snapshots and delivery projections with real V49 tables.
- Blocker/limit: device runtime acceptance remains pending; no deployment, push, or real outbound messages occurred.

## Self-Check: PASSED

- Created files exist: `V49__dynamic_bot_registry.sql`, `BotRegistryRepository.java`, `BotIdentityIT.java` (verified on disk).
- Both owned task commits exist in git: `ebd82120b`, `de7ef81dd`.
- Named gates: Task 1 compile + migration immutability PASS; Task 2 final gate PASS (7 unit + 6 IT = 13 distinct tests); `git diff --check` on owned paths PASS.
- No STATE.md, ROADMAP.md, REQUIREMENTS.md or unrelated dirty files were staged or committed; SUMMARY.md is the only metadata file authored by this plan.
