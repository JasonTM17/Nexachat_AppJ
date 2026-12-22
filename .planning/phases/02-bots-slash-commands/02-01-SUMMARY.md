---
phase: 02-bots-slash-commands
plan: "01"
subsystem: api
tags: [bots, slash-commands, spring, postgres, transactions]
requires:
  - phase: 01-ai-query-lifecycle-and-race-condition-hardening
    provides: Existing authenticated durable chat transport and regression infrastructure
provides:
  - Immutable helper_bot and dice_bot catalog with bounded deterministic handlers
  - Authenticated catalog and current-authorized conversation installation APIs
  - Distinct durable bot replies in the source transaction with normal ordering and broadcasts
affects: [02-02, 02-03, 02-04, message, conversation]
tech-stack:
  added: []
  patterns: [immutable catalog, private transactional reply writer, separate bot installation roster]
key-files:
  created:
    - server/src/main/resources/db/migration/V47__conversation_bots.sql
    - server/src/main/java/com/nexachat/bot/BotCatalog.java
    - server/src/main/java/com/nexachat/bot/BotCommands.java
    - server/src/main/java/com/nexachat/bot/BotService.java
    - server/src/main/java/com/nexachat/bot/BotController.java
    - server/src/test/java/com/nexachat/bot/BotCommandsTest.java
    - server/src/test/java/com/nexachat/bot/BotTestSupport.java
    - server/src/test/java/com/nexachat/bot/BotFlowIT.java
    - server/src/test/java/com/nexachat/message/BotMessageDispatchTest.java
  modified:
    - server/src/main/java/com/nexachat/message/MessageService.java
    - server/src/test/java/com/nexachat/testutil/ItPhoneRanges.java
key-decisions:
  - Dedicated suspended credential-free bot users remain outside conversation_members.
  - Every bot reply includes display name and @username so DIRECT bubbles retain visible attribution.
  - Bounded handlers execute before source commit; deterministic reply keys and created-only dispatch exclude replay/recursion.
  - V47 narrowly accommodates exactly two non-authenticating bot IDs in the existing sign-in-anchor constraint.
patterns-established:
  - Catalog metadata is shared by API and dispatch rather than duplicated per client.
  - Internal replies allocate the next change revision and use ordinary persistence/events without advancing human read or streak state.
requirements-completed: [BOT-01, BOT-02, BOT-03, BOT-04, BOT-06]
duration: ~35min
completed: 2026-12-22
---

# Phase 2 Plan 1: Built-in bot backend Summary

**Helper Bot and Dice Bot now have authenticated discovery/installation and distinct ordered replies committed atomically with slash command messages.**

## Accomplishments

- Four approved routes return the exact shared catalog/conversation DTOs. DIRECT members manage; current GROUP admins manage; outsiders and demoted admins are rejected. E2EE and blocked conversations expose an unavailable state and reject installation changes.
- `/start`, `/help`, `/echo`, `/time` and `/roll` support qualified targets, useful ambiguity/unknown-target guidance, Unicode argument preservation, source-time UTC and repeatable 2–100-sided rolls. Input/output stay bounded.
- Bots are separate installed senders, never a third DIRECT member. Replies carry source references, deterministic source/bot client keys, normal history/inbox pointers and AFTER_COMMIT message events. Replays do not execute again; no public caller can send as a built-in bot.
- Source sender and bot parents are locked before the conversation for command sends. Reply insertion neither advances a human read watermark nor credits a human streak; native inserts preserve the existing disappearing-message timer.

## Task Commits

1. **Catalog/schema/handlers:** `afcb48b4f` (RED tests), `4d592eceb` (implementation).
2. **Authorized discovery/installation:** `53dee18c5`.
3. **Transactional replies and dispatch evidence:** `6ba3a88ce`.

API-only test cases were staged with task 2; the additional reply cases were committed with task 3. Shared STATE/ROADMAP/REQUIREMENTS remain root-owned by explicit orchestrator instruction.

## Verification

**64 distinct tests passed, zero failures/errors/skips in the final reports:**

| Suite | Passing |
|---|---:|
| BotCommandsTest | 7 |
| BotMessageDispatchTest | 3 |
| MessageServiceTest | 33 |
| MessageBroadcastListenerTest | 8 |
| BotFlowIT | 8 |
| MessageTransportIdempotencyIT | 5 |

The combined command compiled 752 main and 420 test files, packaged the backend and ran the 51 unit and original 5 transport IT cases successfully:

`mvn -B -f server/pom.xml -Dtest=BotCommandsTest,BotMessageDispatchTest,MessageServiceTest,MessageBroadcastListenerTest -Dit.test=BotFlowIT,MessageTransportIdempotencyIT -DfailIfNoTests=false verify`

The first BotFlowIT pass failed seven cases before API execution because the existing fixture registry did not recognize the new test class. After adding the required registry entries, current ItPhoneRanges/BotFlowIT classes were compiled with Java 23 `javac --release 21` using the already-built Maven test classpath. The affected suite was rerun successfully without rebuilding unrelated sources:

`mvn -B -f server/pom.xml -Dit.test=BotFlowIT org.apache.maven.plugins:maven-failsafe-plugin:3.5.6:integration-test org.apache.maven.plugins:maven-failsafe-plugin:3.5.6:verify`

- BotFlowIT used the dedicated PostgreSQL 16 container `nexachat-gsd-bots-01a29cc3` at loopback port 55447/database `nexachat_gsd_bots`; V47 applied on an empty schema and JPA validation passed. Bot fixtures are reseeded after every existing `TRUNCATE users CASCADE`.
- Original MessageTransportIdempotencyIT used its own private auto-stopped PostgreSQL 16-alpine Testcontainers server. This proves REST dispatcher/STOMP handler retry behavior, not a WebSocket wire session.
- A rolled-back SQL `DO` check on the dedicated database proved ordinary credential-free users remain rejected and setting a password on a known bot remains rejected. The bot JWT rejection integration case proves even a test-minted signed token cannot authenticate a suspended built-in identity.
- `git diff --check -- server` passed. No TODO/placeholder/stub markers were introduced in the bot implementation.

## Deviations from Plan

1. **[Rule 2 — Required schema safety] Narrow sign-in-anchor accommodation.** V33 requires every active user to have a sign-in anchor. V47 replaces that constraint with an exception only for the two known suspended bot IDs and adds a constraint forbidding credentials on them. Older migrations and public authentication code are unchanged. The orchestrator approved this adjustment; migration, bot auth IT and rolled-back constraint checks passed. Commit: `4d592eceb`.
2. **[Rule 3 — Test infrastructure] Register new IT phone ranges.** FeatureItSupport requires each test class in ItPhoneRanges. Registered BotFlowIT as `+84713` and the next plan's BotConcurrencyIT as `+84714`, preserving unique existing ranges. The orchestrator approved the additional fixture file. Commit: `53dee18c5`; BotFlowIT rerun passed 8/8.
3. **[Execution pacing] Batched remaining verification.** Full recompilation costs several minutes; the orchestrator authorized one combined production gate and an affected-suite rerun. Initial command test RED was the expected missing implementation failure. Its initial over-limit boundary fixture was corrected to a valid 9,998-character command, and final seven command tests passed.

## Limits and Next Plan Readiness

- Existing SendMessageRequest has no forward-origin field and the backend has no separate forwarding endpoint. Android forwarding resends ordinary text. A newly resent plain slash text is therefore a new command under the existing API, including when copied/forwarded; no unsupported forward-origin exclusion is claimed. Edit, SYSTEM, encrypted, attachment, suppressed and replay paths are excluded.
- Plan 02-02 can implement the approved Android DTO/network/lifecycle contract. Plan 02-04 owns additional actual bot concurrency/removal schedules and final documentation.
- No deployment, external provider/webhook or manual user configuration was performed. Root owns disposal of its test container after final phase gates.

## Self-Check: PASSED

All nine created files and both modified files exist; all four implementation/test commit hashes are present in git; final reports show 64 distinct passing tests. No backend source changes remain uncommitted. No product stubs are present.
