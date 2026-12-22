---
phase: 02-bots-slash-commands
reviewed: 2026-12-22
depth: standard
files_reviewed: 11
files_reviewed_list:
  - server/src/main/java/com/nexachat/bot/BotCatalog.java
  - server/src/main/java/com/nexachat/bot/BotCommands.java
  - server/src/main/java/com/nexachat/bot/BotService.java
  - server/src/main/java/com/nexachat/bot/BotController.java
  - server/src/main/resources/db/migration/V47__conversation_bots.sql
  - server/src/main/java/com/nexachat/message/MessageService.java
  - server/src/test/java/com/nexachat/bot/BotCommandsTest.java
  - server/src/test/java/com/nexachat/bot/BotFlowIT.java
  - server/src/test/java/com/nexachat/bot/BotTestSupport.java
  - server/src/test/java/com/nexachat/message/BotMessageDispatchTest.java
  - server/src/test/java/com/nexachat/testutil/ItPhoneRanges.java
findings:
  critical: 2
  warning: 0
  info: 0
  total: 2
status: issues_found
---

# Phase 2: Backend Code Review

## Summary

Reviewed the completed backend slice against diff base `4f51889da`, including its message persistence, relationship creation and block-policy call chains. Two blockers remain. Existing passing tests do not cover either route below. Review was read-only; no tests were rerun and no source was modified.

## Narrative Findings (AI reviewer)

### CR-01 — BLOCKER: Bots API discloses a peer's private block

**File:** `server/src/main/java/com/nexachat/bot/BotService.java:84` (used by state at lines 71–75 and mutations at lines 53–57).

**Issue:** `unavailable()` checks `existsBetweenEitherDirection`. If Bob blocks Alice, Alice can call `GET /conversations/{id}/bots` and receives `available=false`, `canManage=false`, `unavailableReason=BLOCKED`; PUT/DELETE also return the typed BLOCKED error. Alice learns Bob's otherwise concealed action immediately, even without sending a message. The preexisting policy in `MessageService.send` at lines 366–381 explicitly tells the caller only about their own block and stores peer-blocked sends as `peer_suppressed`, without a block signal. This new API bypasses that privacy boundary.

**Fix:** Separate outward caller-scoped availability from internal dispatch eligibility. For list/PUT/DELETE, pass the caller into the state check, derive the other DIRECT member and expose BLOCKED only when `existsByBlocker_IdAndBlocked_Id(caller, peer)` is true. A peer-to-caller block must not change the outward state or management response. Keep both-direction suppression for internal command processing, and retain MessageService's `peerSuppressed` dispatch gate. Add an API regression comparing Alice's GET/PUT/DELETE before and after Bob blocks Alice, plus the existing own-block and no-reply assertions. The current BotFlowIT blocked-state case at lines 52–54 exercises only Alice's own block and should remain valid.

### CR-02 — BLOCKER: Built-in users can enter the human membership roster through existing endpoints

**File:** `server/src/main/resources/db/migration/V47__conversation_bots.sql:13` (seed identities), `server/src/main/resources/db/migration/V47__conversation_bots.sql:17` (installation schema lacks a membership exclusion).

**Issue:** The new built-in users have `deleted_at=NULL`. Their suspension prevents authentication, but the existing human relationship writers define an active target by deletion state only: `UserRepository.findActiveUsersByIdsForUpdate` at line 101, `DirectConversationCreator.requireActiveUser` at lines 68–72, and `GroupService.lockActiveUsers` at lines 769–784. Bot IDs are exposed by the catalog. An authenticated caller can therefore submit a bot ID to `POST /conversations/direct`, GROUP creation, or admin member-add and obtain a real `conversation_members` row for the bot. This violates the implemented invariant that bots live only in `conversation_bots`, introduces a nonparticipating member into DIRECT/streak/device-roster semantics, and can leave a group with a credential-free bot as its only remaining member/admin. The existing test proves only that installation does not change a preexisting two-human DIRECT roster; it does not exercise these public relationship paths.

**Fix:** Prevent known built-in IDs from entering `conversation_members` through every writer. A narrow V47 CHECK excluding the two known IDs gives a durable final guard; also reject/filter known bot targets in the shared relationship validation so public endpoints return a deliberate typed error instead of a database 500. Add actual API cases for DIRECT creation, GROUP creation and member-add with catalog bot IDs and assert no bot membership row is created. Keep normal suspended-human policies unchanged.

## Scope Notes

- The original transaction, source-only dispatch, deterministic reply keys, ordinary creation events and human read-watermark behavior were traced; no additional actionable defect was found in those paths.
- The documented absence of forwarding metadata is not a finding; this review does not require a new payload contract.
- Android and phase-04 changes are outside this backend slice and require their later review.

_Reviewer: gsd-code-reviewer; standard depth. No source changes or commits._
