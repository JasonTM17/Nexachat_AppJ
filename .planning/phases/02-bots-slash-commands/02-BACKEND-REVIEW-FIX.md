---
phase: 02-bots-slash-commands
fixed_at: 2026-12-22
review_path: .planning/phases/02-bots-slash-commands/02-BACKEND-REVIEW.md
iteration: 1
findings_in_scope: 2
fixed: 2
skipped: 0
status: all_fixed
---

# Phase 2: Backend Review Fix Report

Both backend blockers are fixed with current-source Java compilation and actual PostgreSQL/API regressions. Source changes are isolated from the active Android work and unrelated user changes.

## Fixed Issues

### CR-01: Conceal the peer's private block

**Files:** `BotService.java`, `BotFlowIT.java`.

**Commit:** `ccfdde07c`.

**Fixer logic status:** fixed: independently verified in the clean 02-BACKEND-REVIEW.md re-review. Automated behavior evidence is recorded below.

The outward GET/PUT/DELETE availability check receives the caller and reports BLOCKED only for a block the caller created. Internal command processing continues to check either direction, and MessageService's peer-suppressed gate remains intact. A regression compares the exact GET, PUT and DELETE response DTOs before/after the peer blocks the caller, checks caller-created block rejection, and verifies a suppressed command creates neither reply nor shared inbox pointer.

**Verification:** Targeted 3-case BotFlowIT PostgreSQL/API gate passed with zero failures/errors/skips. The same cases are included in the final 13-case suite below; counts are not additive.

### CR-02: Exclude bot identities from human membership writers

**Files:** `DirectConversationCreator.java`, `GroupService.java`, new `V48__bot_membership_boundary.sql`, `BotFlowIT.java`.

**Commit:** `f88b1c2bf`.

**Fixer logic status:** fixed: independently verified in the clean 02-BACKEND-REVIEW.md re-review. Automated behavior evidence is recorded below.

Shared DIRECT/GROUP relationship validation rejects known built-in bot identities with existing USER_NOT_FOUND errors. Group validation covers creation, direct admin add and the shared invite writer. Additive V48 excludes both catalog bot IDs from `conversation_members` at the database boundary; applied V47 is unchanged. API cases exercise both bots through DIRECT creation, GROUP creation and member-add, assert no bot roster or ghost conversation rows, prove the SQL CHECK rejects a bypass insert, and retain the existing suspended-human relationship policy.

## Verification Evidence

- **13 BotFlowIT cases passed**, zero failures/errors/skips, using the dedicated PostgreSQL 16.16 database at `127.0.0.1:55447/nexachat_gsd_bots`.
- **64 existing relationship unit cases passed**, zero failures/errors/skips: ConversationServiceTest, DirectConversationCreatorTest and GroupServiceTest.
- Current changed Java sources compiled with JDK 23 `javac --release 21 -parameters` against cached previously verified Maven classes/dependencies; current BotFlowIT compiled against these classes. V48 was copied into the isolated test resource tree and applied/validated by Flyway/JPA during actual application boot.
- IT command: `mvn -B -f server/pom.xml -Dit.test=BotFlowIT org.apache.maven.plugins:maven-failsafe-plugin:3.5.6:integration-test org.apache.maven.plugins:maven-failsafe-plugin:3.5.6:verify`.
- Unit command: `mvn -B -f server/pom.xml -Dtest=ConversationServiceTest,DirectConversationCreatorTest,GroupServiceTest surefire:test`.
- `git diff --check` passed before both atomic commits.
- Initial classpath resolution required quoting dotted Maven properties in PowerShell. An initial targeted compile omitted Maven's parameter-name metadata and caused Spring constructor bean-name resolution to fail; recompiling with `-parameters` fixed the test-runtime metadata. Neither issue required production source changes, and final reports are green.

## Integration and Limits

Worktree: `C:\Users\ADMIN\AppData\Local\Temp\nexachat-bots-reviewfix-01a29cc3`; fix branch: `codex/bots-review-fix-01a29cc3`. The active main branch may have advanced during Android work; the parent orchestrator is authorized to cherry-pick the two fix commits if the mandatory fast-forward cleanup cannot apply. The fix report is left uncommitted for the orchestrator. No user changes, shared planning metadata, old migration or production database were altered.

No findings were skipped. These logic fixes have direct automated API/SQL behavior evidence. The fixer role flags logic-condition changes for review beyond syntax checking; independent re-review remains the orchestrator's gate.
