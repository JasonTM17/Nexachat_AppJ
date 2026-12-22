---
phase: 03-botfather-and-external-bot-delivery
plan: "03"
subsystem: relationships
tags: [bots, human-guard, account-kind, contacts, blocks, group-membership, invites, message-send, postgresql, integration-testing]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "01"
    provides: V49 users.account_kind, User.AccountKind/isBot, HUMAN-scoped UserRepository wrappers and relationship SQL triggers
  - phase: 03-botfather-and-external-bot-delivery
    plan: "02"
    provides: HUMAN-only JWT/STOMP admission and credential guards
provides:
  - Shared ActiveUserSupport HUMAN guard rejecting BOT while preserving suspended-HUMAN profile/relationship policy
  - BOT guards in UserService profile/search, ContactService owner/target, UserBlockService block/unblock and inherited UserSettings mutations
  - Dynamic account_kind guards in DirectConversationCreator, GroupService, InviteService and MessageService.send replacing static built-in id checks
  - Unit guard evidence in BotHumanRelationshipGuardTest and real PostgreSQL relationship/profile/roster/invite/send evidence in BotHumanRelationshipsIT
affects: [03-06, 03-18]
tech-stack:
  added: []
  patterns:
    - Reject BOT targets/callers through current users.account_kind plus explicit isBot checks, never static built-in UUID lists
    - Keep suspended-HUMAN relationship policy intact by checking deletion and account kind only, not suspension
    - Reject BOT before relationship, membership, contact, block, settings or message mutations while keeping HUMAN paths unchanged
key-files:
  created:
    - server/src/test/java/com/nexachat/bot/BotHumanRelationshipGuardTest.java
    - server/src/test/java/com/nexachat/bot/BotHumanRelationshipsIT.java
  modified:
    - server/src/main/java/com/nexachat/user/ActiveUserSupport.java
    - server/src/main/java/com/nexachat/user/UserService.java
    - server/src/main/java/com/nexachat/contact/ContactService.java
    - server/src/main/java/com/nexachat/user/UserBlockService.java
    - server/src/main/java/com/nexachat/conversation/DirectConversationCreator.java
    - server/src/main/java/com/nexachat/conversation/GroupService.java
    - server/src/main/java/com/nexachat/invite/InviteService.java
    - server/src/main/java/com/nexachat/message/MessageService.java
key-decisions:
  - Reject BOT with USER_NOT_FOUND in profile/contact/block/group/invite writers, and keep ACCOUNT_SUSPENDED for BOT MessageService.send callers to preserve the existing built-in send contract.
  - Check deletion and account_kind only so suspended HUMAN contacts, blocks, direct/group relationships, invite joins and settings mutations remain supported.
  - Defer sorted FOR NO KEY UPDATE block/unblock lock upgrades to plan 03-06 as directed by the Task 1 action; this plan adds the HUMAN caller/target validation only.
  - Keep the static built-in check only as a fallback for legacy MessageService unit-test constructors without a UserRepository; production wiring uses current account_kind.
requirements-completed: [BF-01, BF-02, BF-09]
duration: 37min
completed: 2026-12-23
---

# Phase 03 Plan 03: Human Relationship, Profile and Send Boundary Summary

**BOT identities are rejected from HUMAN profile, search, contact, block, settings, direct, group, invite and send writers through current account_kind guards, while suspended-HUMAN relationships and built-in bot reply/history behavior remain proven against real PostgreSQL.**

## Performance

- **Duration:** 37 min
- **Started:** 2026-12-22T22:15:02Z
- **Completed:** 2026-12-22T22:52:14Z (2026-12-23 +07)
- **Tasks:** 2/2 completed
- **Files modified:** 10 owned files (2 created, 8 modified)

## Accomplishments

- `ActiveUserSupport` now rejects BOT identities in the shared active-user helper and exposes a current-kind `requireHumanAccount` check, while suspended HUMAN accounts keep existing relationship policy.
- `UserService`, `ContactService` and `UserBlockService` reject BOT callers/targets before profile, contact or block writes; human search excludes BOT results and preserves BOT history sender hydration.
- `DirectConversationCreator`, `GroupService`, `InviteService` and `MessageService.send` use dynamic `users.account_kind`/`isBot()` guards instead of static built-in UUID checks, rejecting BOT direct, group, roster, invite and send callers/targets.
- Added `BotHumanRelationshipGuardTest` (8 unit guards) and `BotHumanRelationshipsIT` (4 real PostgreSQL tests) covering dynamic BOT, built-in bots, suspended HUMAN peers/members and real SQL trigger enforcement.

## Task Commits

Each task was committed atomically on owned paths only:

1. **Task 1: Profile/contact/block/shared active** - `94f4019a7` (feat)
2. **Task 2: Direct/group/invite/message callers** - `411047a2d` (feat)

_Note: No STATE.md, ROADMAP.md, REQUIREMENTS.md, shared dirty files or unrelated untracked files were staged or committed. No STATE/ROADMAP/REQUIREMENTS update is included in these executor commits; root owns shared metadata. SUMMARY.md is committed separately._

## Files Created/Modified

- `server/src/main/java/com/nexachat/user/ActiveUserSupport.java` - Shared HUMAN guard rejecting deleted/BOT users and current-kind helper.
- `server/src/main/java/com/nexachat/user/UserService.java` - Rejects BOT profile reads/mutations and BOT search callers; filters BOT search results.
- `server/src/main/java/com/nexachat/contact/ContactService.java` - Rejects BOT owners/targets for add-by-phone/email, alias update and delete.
- `server/src/main/java/com/nexachat/user/UserBlockService.java` - Rejects BOT caller/target for block and unblock; keeps suspended-HUMAN block policy.
- `server/src/test/java/com/nexachat/bot/BotHumanRelationshipGuardTest.java` - 8 focused unit guards for profile/contact/block/settings/search and suspended HUMAN retention.
- `server/src/main/java/com/nexachat/conversation/DirectConversationCreator.java` - Replaces static bot UUID check with `User.isBot()`.
- `server/src/main/java/com/nexachat/conversation/GroupService.java` - Guards create/add/invite/remove/leave callers and targets with current kind checks.
- `server/src/main/java/com/nexachat/invite/InviteService.java` - Rejects BOT users in shared active-user locking for join/approval/link writers.
- `server/src/main/java/com/nexachat/message/MessageService.java` - Rejects current BOT senders before message mutation with ACCOUNT_SUSPENDED.
- `server/src/test/java/com/nexachat/bot/BotHumanRelationshipsIT.java` - 4 real PostgreSQL ITs for profile/contact/block/settings/search, direct/group/invite/roster, send and built-in reply/history.

## Verification and Gate Evidence

Evidence root: `%TEMP%/nexachat-botfather-03-03-01a29cc3` (`C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-03-01a29cc3`). Owned disposable PostgreSQL target verified before SQL: container `nexachat-botfather-03-pg` at `127.0.0.1:55448`, database `nexachat_test`, PostgreSQL 16.16 (`it-target-verification.txt`).

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 unit gate | `MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=BotHumanRelationshipGuardTest' test` | PASS exit 0; 8 tests, 0 failures/errors/skips | `task1-gate.log`, `task1-gate-exit.txt`, `task1-gate-command.txt`, `task1-gate/` (XML + TXT reports) |
| Task 2 combined verify gate | `IT_DB_URL=jdbc:postgresql://127.0.0.1:55448/nexachat_test IT_DB_USER=nexachat IT_DB_PASSWORD=nexachat MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=BotHumanRelationshipGuardTest,BotMessageDispatchTest' '-Dit.test=BotHumanRelationshipsIT' verify` | PASS exit 0; surefire 11 (Guard 8 + Dispatch 3), failsafe 4 IT; 0 failures/errors/skips | `task2-gate.log`, `task2-gate-exit.txt`, `task2-gate-command.txt`, `task2-gate/` (XML + TXT reports) |
| Diff/ownership checks | `git diff --check` on all 10 owned paths (working tree and `ff3c958b2..HEAD`); `git status --short -- <owned>`; metadata path diff check | PASS exit 0; no whitespace errors; owned tree clean; STATE/ROADMAP/REQUIREMENTS untouched | `verification-checks.txt`; `git show --stat` for both commits |

Distinct tested classes across the gates: `BotHumanRelationshipGuardTest` (8), `BotMessageDispatchTest` (3), `BotHumanRelationshipsIT` (4) = 15 distinct tests. Task 2 reruns the 8 Task 1 unit tests and is not counted as new coverage. No old tests or rerun counts were inflated. No broader suite expansion was run, per plan.

## Decisions Made

- Use `USER_NOT_FOUND` for BOT rejection in profile/contact/block/group/invite writers (matching the frontend BOT-hidden convention), while keeping `ACCOUNT_SUSPENDED` for `MessageService.send` to preserve the existing built-in caller contract.
- Preserve suspended-HUMAN relationships by checking deletion and `account_kind` only; verified contact, block, direct, group roster, invite join and settings paths with suspended HUMANS in `BotHumanRelationshipsIT`.
- Per the Task 1 action, defer sorted `FOR NO KEY UPDATE` block/unblock publication lock upgrades to plan 03-06; this plan adds HUMAN caller/target validation for both block and unblock.
- Keep the legacy static built-in check fallback in `MessageService.send` only when the `UserRepository` is absent (existing unit-test constructors); Spring production wiring checks current `users.account_kind`.

## Deviations from Plan

None - plan executed exactly as written.

## Threat/Security Evidence

- **T-03-03-1 (Elevation/Spoofing, relationships/send) - mitigated:** `ActiveUserSupport`, `UserService`, `ContactService`, `UserBlockService`, `DirectConversationCreator`, `GroupService`, `InviteService` and `MessageService.send` reject BOT callers/targets. `BotHumanRelationshipsIT` proves dynamic and built-in BOT direct/group/invite/roster/send attempts return typed failures and write no relationship, membership, join-request, contact, block or message rows.
- **T-03-03-2 (Tampering, policy) - mitigated:** suspended-HUMAN contacts, blocks, direct conversations, group creation/roster membership, invite join and settings mutations still succeed against real PostgreSQL; built-in helper reply creation and BOT history sender hydration (`Helper Bot`) remain intact; suspended HUMAN send remains `ACCOUNT_SUSPENDED`. `BotHumanRelationshipGuardTest` proves suspended-HUMAN unit policy alongside BOT rejection.
- **T-03-03-3 (Information disclosure, search) - mitigated:** `UserService.search` rejects BOT callers and filters BOT matches; repository HUMAN-scoped lookups provide the DB boundary, and `BotHumanRelationshipsIT` verifies HTTP `/api/v1/users/search?q=Guard` returns only the human match while history retains the built-in BOT sender display name.
- **T-03-03-SC (Tampering/packages) - accepted:** No new dependency was added; existing Maven/JUnit/JDBC/Flyway stack only.
- **Preservation:** Pre-existing dirty E2EE Android/test files, EN/VI strings, `.env.example`, `docker-compose.yml`, `docs/README.md`, `README.vi.md`, `docs/architecture/e2ee.md` and prior untracked files were not modified or staged. No E2EE source edits were made.
- **Pending acceptance:** Phase 2 device UAT groups and Phase 3 device/runtime checks remain pending; no Android device/emulator/AVD, webhook HTTPS transport, deployment, push/PR or real third-party messages were exercised.

## Issues Encountered

None; both declared gates passed on their first attempts.

## User Setup Required

None - no external service configuration or manual data change required.

## Next Phase Readiness

- Plan 03-06 can upgrade block/unblock publication locks to sorted `FOR NO KEY UPDATE` and add restricted external bot writer/source admission on top of these HUMAN/BOT guards.
- Plan 03-04 can add the isolated `/api/v1/bot-api` chain knowing BOT rows are rejected from all HUMAN relationship/profile/send paths.
- Blocker/limit: device/runtime acceptance and webhook HTTPS transport remain pending; no deployment, push or real outbound messaging occurred.

## Self-Check: PASSED

- Created files exist on disk: `server/src/test/java/com/nexachat/bot/BotHumanRelationshipGuardTest.java`, `server/src/test/java/com/nexachat/bot/BotHumanRelationshipsIT.java` (verified).
- Both owned task commits exist in git: `94f4019a7`, `411047a2d` (verified via `git log`/`git show --stat`).
- Named gates: Task 1 unit gate PASS (8 tests), Task 2 combined verify gate PASS (11 unit + 4 IT = 15 distinct tests); `git diff --check` on owned paths PASS.
- No STATE.md, ROADMAP.md, REQUIREMENTS.md, shared metadata or unrelated dirty files were staged or committed by this executor.
