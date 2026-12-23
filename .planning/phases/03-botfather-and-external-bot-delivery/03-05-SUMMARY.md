---
phase: 03-botfather-and-external-bot-delivery
plan: "05"
subsystem: bot-routing
tags: [bots, discovery, keyset-cursor, conversation-installations, quota, locks, slash-routing, builtin-compat, system-notice, postgresql, integration-testing]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "01"
    provides: V49 dynamic bots/commands/installations schema, repository projections, discover keyset/query cursor and available builtin predicates
  - phase: 03-botfather-and-external-bot-delivery
    plan: "03"
    provides: HUMAN/BOT relationship and send boundary guards
  - phase: 03-botfather-and-external-bot-delivery
    plan: "04"
    provides: Owner API/current commands, isolated Bot API chain and current generation projections
provides:
  - Backward-compatible GET /api/v1/bots BotDto[] capped at 50 with available built-ins first and current DB commands
  - Additive GET /api/v1/bots/discover BotPage with bounded limit, escaped username prefix, keyset(username,id) and query-bound cursor validation
  - Complete ConversationBotsDto with dynamic installed metadata (kind/enabled/metadataVersion/commands), unavailable removable rows and uninstalled built-in profiles
  - Install/remove with sorted users->bots->conversation lock order, current role/E2EE/own-block/quota checks and fresh installation_epoch semantics
  - Deterministic BotCommandRouter over current installed profiles/commands: builtin/external/SYSTEM Notice/none, qualified external metadata bypass, no impersonation/fanout/recursion
affects: [03-06, 03-07, 03-13, 03-17, 03-18]
tech-stack:
  added: []
  patterns:
    - Keep legacy /bots ordering by built-in id (helper_bot then dice_bot) while /discover orders strictly by (username,id)
    - Bind discovery cursors to trimmed/lowercased q and map translated repository validation errors to 400 VALIDATION_FAILED
    - Lock sorted users FOR SHARE, then sorted bot rows FOR SHARE, then conversation FOR UPDATE before current install validation
    - Route pure built-in installs through the existing BotCommands handler/guidance path; use deterministic SYSTEM notices only when external bots participate in ambiguity or guidance
key-files:
  created:
    - server/src/main/java/com/nexachat/bot/BotCommandRouter.java
    - server/src/test/java/com/nexachat/bot/BotDiscoveryIT.java
    - server/src/test/java/com/nexachat/bot/BotCommandRouterTest.java
  modified:
    - server/src/main/java/com/nexachat/bot/BotRegistryRepository.java
    - server/src/main/java/com/nexachat/bot/BotService.java
    - server/src/main/java/com/nexachat/bot/BotController.java
    - server/src/main/java/com/nexachat/bot/BotCommands.java
key-decisions:
  - Preserve legacy /api/v1/bots helper_bot-then-dice_bot order by built-in id while ordering externals by (username,id); /discover remains strict (username,id) including built-ins.
  - Translate Spring @Repository-translated InvalidDataAccessApiUsageException from cursor validation back to 400 VALIDATION_FAILED instead of leaking a 500.
  - Bound install/remove with sorted users FOR SHARE, sorted bots FOR SHARE and conversation FOR UPDATE; reject new installs above 32 while allowing removal of unavailable installed rows.
  - Delegate built-in-only routing to the legacy BotCommands path byte-for-byte; mixed/external ambiguity and external-only guidance return a deterministic SYSTEM Notice carrying actorId, sourceMessageId and a content/source-derived UUID key.
  - Expose BotService.route for plan 03-06 queue consumption; replyFor retains only the built-in reply path with no queue stub.
requirements-completed: [BF-03, BF-04, BF-09]
duration: 24min
completed: 2026-12-23
---

# Phase 03 Plan 05: Compatible Discovery/Install APIs and Authoritative Slash Routing Summary

**Bounded query-bound discovery and complete dynamic conversation installations complement a deterministic slash router that preserves built-in handlers and turns mixed/external ambiguity into deterministic SYSTEM notices.**

## Performance

- **Duration:** ~24 min (executor window)
- **Started:** 2026-12-23T05:52:00Z (approx.; first gate 13:07 +07)
- **Completed:** 2026-12-23T06:16:27Z (2026-12-23 13:16 +07)
- **Tasks:** 2/2 completed
- **Files modified:** 7 unique owned files (3 created, 4 modified; BotService revised across both tasks)

## Accomplishments

- Kept `GET /api/v1/bots` as `BotDto[]` capped at 50 with available built-ins guaranteed first and current DB command definitions; added `GET /api/v1/bots/discover` (`q`, `limit`, `cursor`) with escaped LIKE prefix matching, 1–50 limit, default 20, strict `(username,id)` keyset paging and cursors bound to normalized `q`.
- `ConversationBotsDto` now returns the complete installed set (including unavailable installed rows) plus available uninstalled built-in profiles, with additive `kind`, `enabled` and `metadataVersion` and current commands; discovery pages never replace installed state.
- Install/remove uses sorted users → sorted bot rows → conversation locks, current role/group-admin/E2EE/own-block/quota checks, 32-install cap under the conversation lock, fresh `installation_epoch` on reinstall, idempotent duplicate install and removable unavailable bots while keeping peer blocks concealed.
- Added `BotCommandRouter` and `BotService.route` over current installed profiles/commands: qualified external commands dispatch despite empty/unknown advertised command lists, unqualified commands require exactly one match, mixed/external ambiguity emits a deterministic SYSTEM Notice (actor, source reference, key), and built-in-only behavior/guidance, parser bounds, Unicode arguments and no-recursion remain preserved.
- Added `BotDiscoveryIT` (4 real PostgreSQL tests) and `BotCommandRouterTest` (6 focused routing tests); retained `BotCommandsTest` (7).

## Task Commits

Each task was committed atomically on owned paths only:

1. **Task 1: Compatible catalog/discovery/install API** - `371360679` (feat)
2. **Task 2: Authoritative routing/builtin compatibility** - `98c45106f` (feat)

_Note: No STATE.md, ROADMAP.md, REQUIREMENTS.md, shared metadata or unrelated dirty files were staged or committed. SUMMARY.md is committed separately._

## Files Created/Modified

- `server/src/main/java/com/nexachat/bot/BotRegistryRepository.java` - Available built-in query/ordering, available-by-id lookup, sorted bot row lock and bounded discovery cursor decode.
- `server/src/main/java/com/nexachat/bot/BotService.java` - Bounded compatible catalog/discover page, complete conversation state, sorted multi-table install/remove locking with quota/epochs, and `route`/built-in `replyFor`.
- `server/src/main/java/com/nexachat/bot/BotController.java` - Additive authenticated `/api/v1/bots/discover` route.
- `server/src/main/java/com/nexachat/bot/BotCommands.java` - Shared bounded parser/formatting helpers while preserving legacy respond behavior.
- `server/src/main/java/com/nexachat/bot/BotCommandRouter.java` - Deterministic current-metadata router with Builtin/External/Notice/None results and SYSTEM notice keying.
- `server/src/test/java/com/nexachat/bot/BotDiscoveryIT.java` - Real PostgreSQL evidence for >50 discovery paging, escaped prefix/query-bound cursors, built-in guarantees, complete installed metadata, role/quota/epoch/own-block/E2EE and unavailable removal.
- `server/src/test/java/com/nexachat/bot/BotCommandRouterTest.java` - Routing tests for qualified unknown/empty external metadata, unique/ambiguous matches, mixed vs built-in ambiguity, notices, built-in handlers/current metadata, parser bounds, Unicode and no recursion.

## Verification and Gate Evidence

Evidence root: `%TEMP%/nexachat-botfather-03-05-01a29cc3` (`C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-05-01a29cc3`). Owned disposable PostgreSQL target verified before SQL: container `nexachat-botfather-03-pg` at `127.0.0.1:55448`, database `nexachat_test`, PostgreSQL 16.16 (`it-target-verification.txt`).

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 verify gate | `IT_DB_URL=jdbc:postgresql://127.0.0.1:55448/nexachat_test IT_DB_USER=nexachat IT_DB_PASSWORD=nexachat MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=BotCommandsTest' '-Dit.test=BotDiscoveryIT' verify` | PASS exit 0; surefire 7, failsafe 4; 0 failures/errors/skips (attempt 3) | `task1-gate-attempt3.log`, `task1-gate-attempt3-exit.txt`, `task1-gate-attempt3-command.txt`, `task1-gate-attempt3/` |
| Task 2 unit gate | `MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=BotCommandRouterTest,BotCommandsTest' test` | PASS exit 0; 13 tests (Router 6 + Commands 7), 0 failures/errors/skips (attempt 2) | `task2-gate-attempt2.log`, `task2-gate-attempt2-exit.txt`, `task2-gate-attempt2-command.txt`, `task2-gate-attempt2/` |
| Diff/ownership checks | `git diff --check` on owned paths; `git status --short` on owned paths; `git show --stat` task commits | PASS exit 0; no whitespace errors; only owned paths staged; dirty baseline untouched | `verification` recorded in executor run; task commits `371360679`, `98c45106f` |

Distinct tested classes across passing gates: `BotCommandsTest` (7), `BotDiscoveryIT` (4), `BotCommandRouterTest` (6) = 17 distinct tests. Task 1/Task 2 reruns of `BotCommandsTest` are not counted as new coverage. No broader suite expansion was run, per plan.

Gate history (preserved separately, not counted as coverage): Task 1 attempt 1 failed one discovery assertion (500 instead of 400); attempt 2 was a diagnostic rerun exposing the translated repository exception; attempt 3 passed. Task 2 attempt 1 failed test compilation (wrong list element type); attempt 2 passed.

## Decisions Made

- Keep legacy `/api/v1/bots` built-in order `helper_bot` then `dice_bot` (built-in id ascending) while sorting external profiles by `(username,id)`; `/discover` stays strictly `(username,id)` including built-ins, matching the existing discovery contract.
- Catch Spring's translated `InvalidDataAccessApiUsageException` in `BotService.discover` and convert cursor/query validation failures to `400 VALIDATION_FAILED` rather than allowing the `@Repository` proxy translation to become a 500.
- Lock sorted users `FOR SHARE`, then sorted bot rows `FOR SHARE`, then the conversation `FOR UPDATE` for install/remove; reject new installs when 32 rows are already installed and reject unavailable installs, while allowing removal of unavailable installed bots.
- Delegate built-in-only routing to the existing `BotCommands.respond` path so handler/guidance output stays byte-compatible; once any external is installed, mixed/external ambiguity becomes a SYSTEM Notice (and external-only unknown target/command guidance is a SYSTEM Notice) with deterministic actor/source/key.
- Expose `BotService.route` for future queue consumption while keeping `replyFor` on the built-in reply path only; no queue stub was added.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Repository exception translation turned discovery cursor mismatch into HTTP 500**
- **Found during:** Task 1 gate attempt 1 (`BotDiscoveryIT.discoveryPaginatesBeyondFirstFiftyWithEscapedPrefixAndQueryBoundCursor`)
- **Issue:** `BotRegistryRepository` is a Spring `@Repository`; its `IllegalArgumentException` for a query-mismatched cursor was translated to `InvalidDataAccessApiUsageException`, bypassing the `IllegalArgumentException` catch in `BotService.discover` and returning 500.
- **Fix:** Catch `InvalidDataAccessApiUsageException` whose cause is `IllegalArgumentException` in `BotService.discover` and rethrow as `VALIDATION_FAILED`; preserve other data-access failures.
- **Files modified:** `server/src/main/java/com/nexachat/bot/BotService.java`
- **Verification:** Task 1 gate attempt 3 PASS; cursor mismatch, malformed and oversized cursors all return 400.
- **Committed in:** `371360679` (part of Task 1 commit)

---

**Total deviations:** 1 auto-fixed (1 Rule 1 bug)
**Impact on plan:** Required for correct bounded-cursor error semantics; all edits stayed within plan-owned files. No scope creep.

## Threat/Security Evidence

- **T-03-05-1 (Information disclosure, catalog) - mitigated:** `/bots` and `/discover` only return the current available predicate (active BOT, enabled/not deleted, active HUMAN owner for external); conversation state uses outward own-block only and peer blocks remain invisible, proven in `BotDiscoveryIT` (own-block/peer-block/outward response equality).
- **T-03-05-2 (Spoofing/Tampering, routing) - mitigated:** `BotCommandRouterTest` proves built-in-only behavior delegates to the legacy handler, mixed/external ambiguity returns a SYSTEM Notice with source actor/reference/deterministic key and never impersonates a bot, bot-origin sources return `None`, and external dispatch cannot fan out.
- **T-03-05-3 (Denial of service, lists) - mitigated:** `BotDiscoveryIT` proves 50-item catalog cap with built-in guarantee, 1–50 discovery limits (default 20), escaped LIKE prefix, bounded cursor/query validation, complete installs independent of discovery pages and 32-install quota under conversation lock.
- **T-03-05-SC (Tampering/packages) - accepted:** No new dependency was added; existing Maven/JUnit/JDBC/Flyway/Jackson/Spring stack only.
- **Preservation:** Pre-existing dirty E2EE Android/test files, EN/VI strings, `.env.example`, `docker-compose.yml`, `docs/README.md`, `README.vi.md`, `docs/architecture/e2ee.md`, `docs/operations/e2ee-preview.vi.md` and prior untracked files were not modified or staged. No E2EE source edits were made.
- **Pending acceptance:** Phase 2 device UAT and Phase 3 device/runtime checks remain pending; no Android device/emulator/AVD, webhook HTTPS transport, deployment, push/PR or real third-party messages were exercised.

## Issues Encountered

- **Task 1 attempt 1:** discovery cursor mismatch returned 500 (documented above as a Rule 1 fix).
- **Task 1 attempt 2:** diagnostic rerun used a temporary exception trace in the owned service; the trace identified Spring's repository exception translation, then the temporary code was replaced by the proper catch before the passing gate.
- **Task 2 attempt 1:** test fixture passed `BotCatalog.Bot` instead of `BotCommandRouter.InstalledBot` to `List.of` (compile error); corrected before the passing attempt 2.

## User Setup Required

None - no external service configuration or manual data change required.

## Next Phase Readiness

- Plan 03-06 can consume `BotService.route` / `BotCommandRouter.RouteResult.External` and deterministic `Notice` for the queue/materializer and SYSTEM notice rows, while `replyFor` keeps the built-in reply path working.
- Plan 03-07 can reuse the current command metadata projections for Bot API command management; plan 03-13/17 can rely on the compatible `/bots`, `/bots/discover` and complete installed metadata shapes.
- Blocker/limit: device/runtime acceptance and webhook HTTPS transport remain pending; no deployment, push or real outbound messaging occurred.

## Self-Check: PASSED

- Created files exist on disk: `server/src/main/java/com/nexachat/bot/BotCommandRouter.java`, `server/src/test/java/com/nexachat/bot/BotDiscoveryIT.java`, `server/src/test/java/com/nexachat/bot/BotCommandRouterTest.java` (verified).
- Both owned task commits exist in git: `371360679`, `98c45106f` (verified via `git log`/`git show --stat`).
- Named gates: Task 1 verify gate PASS (7 unit + 4 IT), Task 2 unit gate PASS (6 router + 7 commands = 13; 17 distinct across gates); `git diff --check` on owned paths PASS.
- Task commits contain only owned plan paths; unrelated dirty baseline files were not modified, staged or committed. SUMMARY.md committed separately.
