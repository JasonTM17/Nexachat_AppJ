---
phase: 03-botfather-and-external-bot-delivery
plan: "04"
subsystem: bot-registry
tags: [bots, owner-api, one-time-token, bot-api, security-chain, no-store, strict-json, keyset-pagination, postgresql, integration-testing]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "01"
    provides: V49 dynamic bots/commands/delivery/credential-operation schema and BOT account_kind
  - phase: 03-botfather-and-external-bot-delivery
    plan: "02"
    provides: HUMAN-only JWT/STOMP admission and human credential guards
  - phase: 03-botfather-and-external-bot-delivery
    plan: "03"
    provides: HUMAN/BOT relationship and send boundary guards
provides:
  - Owner-scoped bot create/list/get/patch/commands/rotate/revoke/delete API with strict JSON and raw UTF-8 byte bounds
  - SHA-256 one-time bot token issuance with operation-UUID fingerprint replay conflict and current credential generation fencing
  - Isolated X-NexaChat-Bot-Token-only /api/v1/bot-api chain with fresh digest/generation admission and HEADER-only getMe
  - No-store security headers on both /api/v1/bots/me and /api/v1/bot-api success/error responses
  - Unit evidence in BotOwnerServiceTest and BotTokenSecurityTest plus real PostgreSQL BotOwnerFlowIT
affects: [03-05, 03-06, 03-07, 03-09, 03-11]
tech-stack:
  added: []
  patterns:
    - Return raw bot credentials only in FreshBotCredential; persist only SHA-256 digests and operation fingerprints
    - Isolate Bot API through an @Order(1) security chain whose filter has disabled servlet auto-registration
    - Validate strict JSON constraints in a tree pass before strict DTO binding; count raw UTF-8 bytes before parsing
    - Bind owner keyset cursor timestamps as OffsetDateTime UTC against timestamptz columns
key-files:
  created:
    - server/src/main/java/com/nexachat/bot/security/BotPrincipal.java
    - server/src/main/java/com/nexachat/bot/security/BotTokenAuthFilter.java
    - server/src/main/java/com/nexachat/bot/BotApiController.java
    - server/src/test/java/com/nexachat/bot/BotTokenSecurityTest.java
    - server/src/test/java/com/nexachat/bot/BotOwnerFlowIT.java
  modified:
    - server/src/main/java/com/nexachat/bot/BotRegistryRepository.java
    - server/src/main/java/com/nexachat/bot/BotOwnerService.java
    - server/src/main/java/com/nexachat/bot/BotOwnerController.java
    - server/src/main/java/com/nexachat/bot/BotTokenService.java
    - server/src/main/java/com/nexachat/bot/dto/BotOwnerDtos.java
    - server/src/main/java/com/nexachat/common/error/ApiErrorCode.java
    - server/src/test/java/com/nexachat/bot/BotOwnerServiceTest.java
    - server/src/main/java/com/nexachat/config/SecurityConfig.java
    - server/src/main/java/com/nexachat/config/SecurityHeadersFilter.java
key-decisions:
  - Keep the bot API on its own @Order(1) chain with disabled FilterRegistrationBean so X-NexaChat-Bot-Token is the only accepted credential and the filter never runs as an unregistered global filter.
  - Re-check the current bot token digest, credential generation and owner active state on every Bot API request; invalid/missing tokens share generic 401 BOT_TOKEN_INVALID while unavailable bots return 403 BOT_UNAVAILABLE.
  - Pre-validate bounded JSON constraints with a tree parse before DTO binding so depth/string/trailing violations report VALIDATION_FAILED ahead of unknown-field UNSUPPORTED_FIELD for flat payloads.
  - Bind owner keyset pagination cursors as OffsetDateTime UTC timestamptz values because PostgreSQL JDBC cannot infer a type for java.time.Instant.
  - Keep the invalid-username test fixture intentionally suffix-less ("second") so validation rejection before any second bot row is proven without colliding with valid usernames.
requirements-completed: [BF-01, BF-02, BF-03, BF-09]
duration: 5h43m
completed: 2026-12-23
---

# Phase 03 Plan 04: Owner API, One-Time Token and Isolated getMe Summary

**Owner-scoped bot profiles, atomic commands and one-time SHA-256 credentials are served with strict body bounds, and a separate header-only Bot API chain delivers current-state getMe with no-store security boundaries.**

## Performance

- **Duration:** 5h43m (includes interruption and resume waits)
- **Started:** 2026-12-22T23:39:00Z
- **Completed:** 2026-12-23T05:22:00Z (2026-12-23 +07)
- **Tasks:** 2/2 completed
- **Files modified:** 14 unique owned files (5 created, 9 modified; 2 task-1 files also revised for task-2 gate fixes)

## Accomplishments

- Owner API under `/api/v1/bots/me` supports create/list/get/patch/commands/rotate/revoke/delete with current HUMAN owner checks, owner isolation, quota 20, unique username, one-time credential issuance and current credential/delivery generation fencing.
- Strict JSON parsing rejects unknown fields (`UNSUPPORTED_FIELD`), malformed/duplicate/trailing/deep/oversized values (`VALIDATION_FAILED`) and raw UTF-8 bodies over 64 KiB general or 512 KiB command-only limits (`PAYLOAD_TOO_LARGE`) before mutations.
- Persisted commands accept exactly 100 Unicode rows with literal and fully escaped JSON, replace atomically and bump `metadataVersion`; invalid replacements leave existing commands untouched.
- Added `BotPrincipal`, `BotTokenAuthFilter` and `BotApiController` for the isolated `/api/v1/bot-api` chain: header-only `X-NexaChat-Bot-Token`, no human JWT/STOMP privileges, fresh current credential admission and real POST `getMe` with current owner/bot state.
- Added `BotTokenSecurityTest` (7 unit tests) and `BotOwnerFlowIT` (6 real PostgreSQL tests); `BotOwnerServiceTest` retains 10 unit tests.

## Task Commits

Each task was committed atomically on owned paths only:

1. **Task 1: Owner profile/commands/credential lifecycle** - `558395449` (feat)
2. **Task 2: Header-only getMe/current owner real-DB** - `4f7aa2b1d` (feat)

_Note: Task commits touched only owned plan paths; no shared dirty files or unrelated untracked files were staged. SUMMARY.md and tracking metadata were committed separately after the task commits: `912125962` (summary) and `a08f8c723` (STATE/ROADMAP/REQUIREMENTS)._

## Files Created/Modified

- `server/src/main/java/com/nexachat/bot/BotRegistryRepository.java` - Owner keyset pagination, profile/discovery/installed/delivery projections; task-2 fix binds cursor timestamps as OffsetDateTime UTC.
- `server/src/main/java/com/nexachat/bot/BotOwnerService.java` - Owner-scoped profile, atomic command replacement, token rotate/revoke/delete fencing, replay conflicts and current Bot API availability guard.
- `server/src/main/java/com/nexachat/bot/BotOwnerController.java` - Owner JWT routes with idempotency header parsing and raw byte body bounds.
- `server/src/main/java/com/nexachat/bot/BotTokenService.java` - Opaque 32-byte token generation, SHA-256 digests, constant-time matching, fingerprinting and current credential admission.
- `server/src/main/java/com/nexachat/bot/dto/BotOwnerDtos.java` - Stable DTOs, bounded body reader, strict mapper and tree-first strict JSON parsing.
- `server/src/main/java/com/nexachat/common/error/ApiErrorCode.java` - Bot owner/token error codes and HTTP status mapping.
- `server/src/test/java/com/nexachat/bot/BotOwnerServiceTest.java` - 10 unit tests for token/fingerprint semantics, validation bounds, strict JSON and DTO redaction.
- `server/src/main/java/com/nexachat/bot/security/BotPrincipal.java` - Isolated bot principal carrying botId and credentialGeneration only.
- `server/src/main/java/com/nexachat/bot/security/BotTokenAuthFilter.java` - Header-only bot admission, query/Authorization rejection, fresh credential check and body budget enforcement.
- `server/src/main/java/com/nexachat/bot/BotApiController.java` - POST getMe with strict empty-object parsing and current-state projection.
- `server/src/main/java/com/nexachat/config/SecurityConfig.java` - Ordered isolated bot chain at @Order(1), human chain at @Order(2) and disabled bot filter auto-registration.
- `server/src/main/java/com/nexachat/config/SecurityHeadersFilter.java` - no-store on both bot-sensitive prefixes plus existing auth prefix.
- `server/src/test/java/com/nexachat/bot/BotTokenSecurityTest.java` - 7 unit tests for filter admission, body budgets, digest rotation and no-store headers.
- `server/src/test/java/com/nexachat/bot/BotOwnerFlowIT.java` - 6 real PostgreSQL ITs for create/replay/isolation/quota/concurrency/commands/pagination/lifecycle/getMe boundaries.

## Verification and Gate Evidence

Evidence root: `%TEMP%/nexachat-botfather-03-04-01a29cc3` (`C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-04-01a29cc3`). Owned disposable PostgreSQL target verified before SQL: container `nexachat-botfather-03-pg` at `127.0.0.1:55448`, database `nexachat_test`, PostgreSQL 16.16 (`it-target-verification.txt`).

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 unit gate | `MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=BotOwnerServiceTest' test` | PASS exit 0; 10 tests, 0 failures/errors/skips (attempt 3) | `task1-gate-attempt3.log`, `task1-gate-attempt3-exit.txt`, `task1-gate-attempt3-command.txt`, `task1-gate-attempt3/` |
| Task 2 combined verify gate | `IT_DB_URL=jdbc:postgresql://127.0.0.1:55448/nexachat_test IT_DB_USER=nexachat IT_DB_PASSWORD=nexachat MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=BotOwnerServiceTest,BotTokenSecurityTest' '-Dit.test=BotOwnerFlowIT' verify` | PASS exit 0; surefire 17 (Owner 10 + Token 7), failsafe 6 IT; 0 failures/errors/skips (attempt 6) | `task2-gate-attempt6.log`, `task2-gate-attempt6-exit.txt`, `task2-gate-attempt6-command.txt`, `task2-gate-attempt6/` (XML + TXT reports, `verification-checks.txt`) |
| Diff/ownership checks | `git diff --check` on all owned modified/new paths (including staged new files); `git status --short` on owned paths; DB stray `second_bot` query | PASS exit 0; no whitespace errors; owned tree committed cleanly; 0 stray `second_bot` rows | `task2-gate-attempt6/verification-checks.txt` |

Distinct tested classes across the final gates: `BotOwnerServiceTest` (10), `BotTokenSecurityTest` (7), `BotOwnerFlowIT` (6) = 23 distinct tests. Earlier failed attempts are preserved separately and not counted as new coverage. No broader suite expansion was run, per plan.

Gate history (preserved evidence, not counted as coverage): task 1 attempts 0-2 failed compile; task 2 attempts 1-5 failed for the reasons in Issues Encountered; attempt 6 is the passing gate.

## Decisions Made

- Keep the bot API on its own `@Order(1)` security chain with a disabled `FilterRegistrationBean` so `X-NexaChat-Bot-Token` is the only accepted credential and the filter never runs as an unregistered global filter.
- Re-check current bot token digest, credential generation and owner active state on every Bot API request; invalid/missing tokens share generic 401 `BOT_TOKEN_INVALID`, while unavailable bots/owners return 403 `BOT_UNAVAILABLE`.
- Pre-validate bounded JSON constraints with a tree parse before strict DTO binding so depth/string/trailing violations report `VALIDATION_FAILED` before unknown-field `UNSUPPORTED_FIELD`; flat unknown fields still report `UNSUPPORTED_FIELD`.
- Bind owner keyset cursor timestamps as `OffsetDateTime` UTC against `timestamptz` columns because PostgreSQL JDBC cannot infer a SQL type for `java.time.Instant`.
- Use an intentionally invalid username (`second`, missing the `bot` suffix) in the IT validation fixture to prove rejection before any second bot row is created.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Spring could not choose BotTokenService's constructor**
- **Found during:** Task 2 (first Spring IT attempt)
- **Issue:** Context initialization failed with `No default constructor found` because `BotTokenService` exposes both `(JdbcTemplate)` and `(JdbcTemplate, SecureRandom)` constructors without an injection marker.
- **Fix:** Added `@Autowired` to the public `(JdbcTemplate)` constructor.
- **Files modified:** `server/src/main/java/com/nexachat/bot/BotTokenService.java`
- **Verification:** Spring context boots in `BotOwnerFlowIT`; all gate classes pass.
- **Committed in:** `4f7aa2b1d` (part of Task 2 commit)

**2. [Rule 1 - Bug] Deep JSON nested under an unknown field reported UNSUPPORTED_FIELD instead of VALIDATION_FAILED**
- **Found during:** Task 2 gate attempt 4 (`getMeIsHeaderOnlyBodyBoundedAndTracksCurrentOwnerAndBotState`)
- **Issue:** Strict DTO binding rejected unknown property `data` before evaluating the nesting-depth constraint, returning `UNSUPPORTED_FIELD`.
- **Fix:** `BotOwnerDtos.parseStrict` now validates JSON constraints in a tree pass before strict DTO binding; flat unknown fields still map to `UNSUPPORTED_FIELD`, while syntax/depth/duplicate/trailing violations map to `VALIDATION_FAILED`.
- **Files modified:** `server/src/main/java/com/nexachat/bot/dto/BotOwnerDtos.java`
- **Verification:** Task-2 verify gate attempt 6 PASS; `BotOwnerServiceTest` strict JSON tests and `BotOwnerFlowIT` getMe deep/unknown/trailing cases pass.
- **Committed in:** `4f7aa2b1d` (part of Task 2 commit)

**3. [Rule 1 - Bug] Owner keyset pagination failed with BadSqlGrammarException**
- **Found during:** Task 2 gate attempt 4 (`profileCommandsMetadataAndPaginationAreAtomicAndBounded`)
- **Issue:** `BotRegistryRepository.listOwned` passed a `java.time.Instant` directly to JDBC for the `(created_at, id) > (?, ?)` tuple comparison.
- **Fix:** Bind `OffsetDateTime.ofInstant(afterCreatedAt, ZoneOffset.UTC)` for the `timestamptz` column.
- **Files modified:** `server/src/main/java/com/nexachat/bot/BotRegistryRepository.java`
- **Verification:** Task-2 verify gate attempt 6 PASS; owner cursor page 2 returns 200 with the expected remaining bot.
- **Committed in:** `4f7aa2b1d` (part of Task 2 commit)

**4. [Rule 1 - Bug] Invalid-username fixture used a spec-valid username**
- **Found during:** Task 2 gate attempt 4 (`createStoresDigestReturnsTokenOnceAndReplaysConflict`)
- **Issue:** The fixture posted `second_bot`, which is a valid username per `^[a-z][a-z0-9_]{4,31}$` plus `bot` suffix, so create returned 201 instead of the intended 400.
- **Fix:** Changed the invalid fixture to `second` (no `bot` suffix) and asserted `VALIDATION_FAILED`, preserving the no-second-row intent.
- **Files modified:** `server/src/test/java/com/nexachat/bot/BotOwnerFlowIT.java`
- **Verification:** Task-2 verify gate attempt 6 PASS; DB check confirms no stray `second_bot` rows.
- **Committed in:** `4f7aa2b1d` (part of Task 2 commit)

---

**Total deviations:** 4 auto-fixed (all Rule 1 bugs found by the declared gates)
**Impact on plan:** All fixes were required for correct strict JSON precedence, pagination, Spring wiring and accurate test intent. No scope creep; all edits stayed inside plan-owned files.

## Threat/Security Evidence

- **T-03-04-1 (Spoofing/Elevation, owner/token) - mitigated:** `BotTokenAuthFilter` and `SecurityConfig` isolate `/api/v1/bot-api`, reject Authorization/query/duplicate headers, install an authority-free `BotPrincipal` distinct from `JwtPrincipal`, and re-check the current digest/generation/owner state. `BotTokenSecurityTest` and `BotOwnerFlowIT` prove human JWT, bot token on HUMAN routes, bot token on STOMP and old credentials after rotate/revoke/delete are rejected.
- **T-03-04-2 (Information disclosure, receipt) - mitigated:** Raw tokens appear only in the one-time `FreshBotCredential` response with redacted `toString()`; storage is 32-byte SHA-256 digest; replays return 409 `TOKEN_ALREADY_ISSUED` with safe `botId` and no token; `SecurityHeadersFilter` pins `Cache-Control: no-store` and `nosniff` on both bot prefixes for success and error responses.
- **T-03-04-3 (Tampering/Denial of service, commands/quota) - mitigated:** Raw UTF-8 byte budgets (64 KiB general, 512 KiB command-only containing `setMyCommands`) are enforced before parsing; strict JSON depth/string/duplicate/trailing checks apply; max 100 Unicode commands and 100 escaped rows are proven with real rows; invalid replacement leaves current commands and metadata version untouched; owner quota 20 enforced.
- **T-03-04-SC (Tampering/packages) - accepted:** No new dependency was added; existing Maven/JUnit/JDBC/Jackson/Flyway stack only.
- **Preservation:** Pre-existing dirty E2EE Android/test files, EN/VI strings, `.env.example`, `docker-compose.yml`, `docs/README.md`, `README.vi.md`, `docs/architecture/e2ee.md`, `docs/operations/e2ee-preview.vi.md` and prior untracked files were not modified or staged. No E2EE source edits were made.
- **Pending acceptance:** Phase 2 device UAT and Phase 3 device/runtime checks remain pending; no Android device/emulator/AVD, webhook HTTPS transport, deployment, push/PR or real third-party messages were exercised.

## Issues Encountered

- **Task 1 early gate attempts 0-2:** failed on compile errors (`BotOwnerDtos` unreported `IOException`, then `BotOwnerServiceTest` String/byte[] mismatch); fixed before the task-1 commit, and attempt 3 passed all 10 tests.
- **Task 2 attempt 1:** `BotOwnerFlowIT` missed the `BotOwnerDtos` import (compile error); added before retry.
- **Task 2 attempt 2:** Spring `BotTokenService` constructor ambiguity (`No default constructor found`); resolved by the `@Autowired` fix above.
- **Task 2 attempt 3:** forked test JVM crashed under Windows memory pressure (exit code `-1073741502`) with the idle Gradle daemon running; retried without altering test flags or skipping tests.
- **Task 2 attempts 4-5:** attempt 4 exposed the three IT failures documented in Deviations; attempt 5 failed with `No tests matching pattern` while the VSCode Java language server was concurrently recompiling `server/target/test-classes`; after the compile settled, attempt 6 passed the full gate.

## User Setup Required

None - no external service configuration or manual data change required.

## Next Phase Readiness

- Plan 03-05 can build discovery/install and authoritative slash routing on the owner registry, command DTO projections and isolated Bot API chain.
- Plans 03-06/03-07/03-09 should reuse `BotOwnerDtos.readBoundedBody`/`parseStrict` and current-generation `BotPrincipal` admission for queue, polling and webhook work.
- Blocker/limit: device/runtime acceptance and webhook HTTPS transport remain pending; no deployment, push or real outbound messaging occurred.

## Self-Check: PASSED

- Created files exist on disk: `server/src/main/java/com/nexachat/bot/security/BotPrincipal.java`, `server/src/main/java/com/nexachat/bot/security/BotTokenAuthFilter.java`, `server/src/main/java/com/nexachat/bot/BotApiController.java`, `server/src/test/java/com/nexachat/bot/BotTokenSecurityTest.java`, `server/src/test/java/com/nexachat/bot/BotOwnerFlowIT.java` (verified).
- Both owned task commits exist in git: `558395449`, `4f7aa2b1d` (verified via `git log`/`git show --stat`).
- Named gates: Task 1 unit gate PASS (10 tests), Task 2 combined verify gate PASS (17 unit + 6 IT = 23 distinct tests); `git diff --check` on owned paths PASS; DB stray check 0.
- Task commits `558395449` and `4f7aa2b1d` contain only owned plan paths; unrelated dirty baseline files were not modified, staged or committed. SUMMARY (`912125962`) and tracking metadata (`a08f8c723`) were committed separately per the resumed task instruction.
