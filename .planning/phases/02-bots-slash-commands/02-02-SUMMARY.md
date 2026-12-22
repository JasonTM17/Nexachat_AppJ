---
phase: 02-bots-slash-commands
plan: "02"
subsystem: ui
tags: [android, bots, retrofit, moshi, lifecycle, slash-commands]
requires:
  - phase: 02-01
    provides: Authenticated bot catalog and conversation installation API
provides:
  - Exact Retrofit contracts and verified immutable bot metadata
  - Shared conversation bot state fenced by requests and session admission
  - Installed-only slash matching and argument/mention-preserving insertion
affects: [02-03, 02-04, chat]
tech-stack:
  added: []
  patterns: [reflective Moshi beans, injectable callback boundary, session-fenced LiveData publication]
key-files:
  created:
    - android/app/src/main/java/com/nexachat/feature/bot/BotApi.java
    - android/app/src/main/java/com/nexachat/feature/bot/BotDto.java
    - android/app/src/main/java/com/nexachat/feature/bot/ConversationBotsDto.java
    - android/app/src/main/java/com/nexachat/feature/bot/BotRepository.java
    - android/app/src/main/java/com/nexachat/feature/bot/RetrofitBotRepository.java
    - android/app/src/main/java/com/nexachat/feature/bot/BotModule.java
    - android/app/src/main/java/com/nexachat/feature/bot/BotsViewModel.java
    - android/app/src/main/java/com/nexachat/feature/bot/SlashCommandRules.java
    - android/app/src/test/java/com/nexachat/feature/bot/BotsViewModelTest.java
    - android/app/src/test/java/com/nexachat/feature/bot/SlashCommandRulesTest.java
  modified: []
key-decisions:
  - Match existing reflective Moshi beans rather than introducing another JSON converter.
  - Use TokenRefresher persisted session signals and atomic admission checks through a nested injectable source.
  - Retain confirmed catalog on failures while permission failures close use or management actions.
  - Return explicit text replacement ranges so existing MentionDraft owns mention offset adaptation.
patterns-established:
  - Check current request and session again inside the queued main-thread publication.
  - Separate eligible slash query detection from matches for Open Bots empty states.
requirements-completed: [BOT-01, BOT-02, BOT-03, BOT-05, BOT-06]
duration: 81min including host interruption
completed: 2026-12-22
---

# Phase 2 Plan 2: Android bot contracts, state and slash rules Summary

**Android now consumes the bot API with cancellable confirmed state, session-safe publication and qualified slash insertion that preserves arguments and real mention ranges.**

## Performance

- Started: 2026-12-22T09:08:43Z (first task compile log).
- Completed: 2026-12-22T10:29:29Z.
- Tasks: 3/3. Files created: 10.
- The elapsed duration includes a host turn interruption. Tasks 1/2 were resumed from their committed evidence; they were not re-executed.

## Accomplishments

- BotApi matches the four approved routes. DTOs follow existing Moshi reflective-bean conventions, validate successful response bodies and copy command/catalog lists before publication. Network cancellation is serialized with callback delivery; errors remain typed and raw server messages never become UI copy.
- BotsViewModel retains the last confirmed catalog during refresh/failure, never changes installation flags optimistically, serializes pending mutations, cancels replaced work and ignores old conversation/session/request callbacks. Fake repositories deliberately ignore cancellation in tests. Both queued response publication and queued loading/reset snapshots are fenced.
- Production observes the existing TokenRefresher session signals, backed by the persisted TokenStore epoch, and uses runIfSessionCurrent for atomic active-session publication. It avoids a blocking TokenStore bootstrap read on the main thread. Closing and new-session signals clear confirmed data and cancel old requests.
- Slash rules use server command definitions, filter command/target prefixes case-insensitively in stable catalog order, include only installed/available bots and cap candidates at twelve. Query detection remains true for no-installed/no-match states. Edit, recording, attachment, blocked, encrypted and argument-caret states suppress suggestions.
- Insertion qualifies the token, includes one trailing space, preserves Unicode arguments and additional whitespace, and returns the replacement range/caret for MentionDraft.afterEdit. Command help can prefix an ordinary draft as arguments. Text stays within the existing 10,000-character ceiling; no send operation is introduced.

## Task Commits

1. Exact API/DTO/repository: `8b4023ddc`.
2. State/session behavior: `31b87508b` (RED), `7e94b3df8` (implementation and verified 13 tests).
3. Slash behavior: `3bf72692e` (RED), `22edfd39` (implementation).

## Verification

**21 tests passed, zero failures/errors/skips in the final combined reports:**

| Suite | Passing | Concrete evidence |
|---|---:|---|
| BotsViewModelTest | 13 | Load/refresh/retry, old GET versus mutation, canceled callbacks, session changes/closing, queued publication, cleared model, role/E2EE failures |
| SlashCommandRulesTest | 8 | Installed catalog matching, empty/Open Bots query, eligibility, malformed tokens/caret, cap/order, Unicode insertion, real MentionDraft offsets, ordinary draft help insertion |

Task 1 compile passed with Java 23, Gradle 8.14.3 and `ANDROID_HOME=D:\Android\Sdk`:

`android\gradlew.bat -p android :app:compileDebugJavaWithJavac --console=plain`

Task 2 RED and task 3 RED each failed for the expected absent implementation class. After implementation, the final command rebuilt current Java/Hilt and test classes and passed:

`android\gradlew.bat -p android :app:testDebugUnitTest --tests 'com.nexachat.feature.bot.SlashCommandRulesTest' --tests 'com.nexachat.feature.bot.BotsViewModelTest' --console=plain`

Final build: successful in 1m 18s. Reports: `android/app/build/test-results/testDebugUnitTest/TEST-com.nexachat.feature.bot.{BotsViewModelTest,SlashCommandRulesTest}.xml`.

`git diff --check` passed for the feature source/tests. No TODO, FIXME, placeholder or unfinished feature markers were introduced. Existing Gradle/SDK/deprecated API warnings were not changed.

## Interfaces for Plan 02-03

- Hilt parent-chat ViewModel: `initialize(conversationId)`, `refresh()`, `retry()`, `setInstalled(username, installed)`, `getUiState()`, `getCurrentState()`.
- State: `getConversationId()`, `getSessionEpoch()`, `getConfirmed()`, `isLoading()`, `isMutating()`, `getPendingUsername()`, `isPendingInstalled()`, `getError()`, `isAvailable()`, `canManage()`. Use State availability/management methods to respect a new permission error while retaining the catalog for display.
- DTOs: BotDto getters for id/username/displayName/description/commands and `isInstalled()`; nested `BotDto.Command` getters for command/description/usage. ConversationBotsDto exposes `getBots()`, `findBot(username)`, `isAvailable()`, `canManage()`, `getUnavailableReason()`.
- `SlashCommandRules.Eligibility(editing, recording, attachment, blocked, encrypted)`.
- `suggestions(text, caret, confirmedDto, eligibility)` and `isSlashQuery(text, caret, eligibility)`; separately gate by State.isAvailable(). Empty eligible matches can offer Open Bots.
- `candidate(bot, command)` supplies help metadata. Candidate getters: qualified command, description, bot name, username, usage, bot id.
- `insert(text, candidate)` returns nullable Insertion. Getters: text, caret position, replacement start/end/length. Feed the range to `MentionDraft.afterEdit` before setting composer text; null means the input/output length or metadata is invalid. No insertion method sends.

## Deviations from Plan

1. **Session integration clarification:** TokenStore exposes a snapshot read rather than a session-change stream. The existing TokenRefresher session signals and atomic admission API already represent the persisted TokenStore boundary, so the nested test-injectable source uses those without modifying shared session code. This follows the plan's injectable session-source option and adds no framework or auth behavior.
2. **[Rule 1 — Correctness] Exact typed failure/role handling:** Mapped the actual `E2EE_AI_UNAVAILABLE` code and made a NOT_ADMIN response close further management while retaining bot use availability. Two explicit tests pass in the 13-test state suite. Commit: `7e94b3df8`.
3. **Host interruption recovery:** Resumed from visible commits and the already-confirmed task 3 RED failure. No duplicate Gradle process or task 1/2 execution was started.

## Limits and Next Plan Readiness

- Plan 02-03 owns the sheet, chat menu, slash panel, fragment results and bilingual strings. These are intentionally not modified in this data/state plan.
- No APK/device interaction claim is made here. Current code compiles and JVM behavior tests pass; final UI APK and device limits belong to the following plans.
- Shared STATE/ROADMAP/REQUIREMENTS are root-owned by explicit orchestrator instruction. No user E2EE, resource, layout or operational-doc changes were staged.
- No external service setup, package installation, known product stub or additional threat surface beyond the approved API/session boundaries was introduced.

## Self-Check: PASSED

All ten declared created files exist, all five task/test commit hashes are visible in git, and both final report files show 21 passing tests. All plan-owned source/tests are committed; only this summary is staged by the close-out commit.
