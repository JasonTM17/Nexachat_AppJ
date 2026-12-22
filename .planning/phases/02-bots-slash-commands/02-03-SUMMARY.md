---
phase: 02-bots-slash-commands
plan: "03"
subsystem: ui
tags: [android, bots, slash-commands, material, viewbinding, accessibility]
requires:
  - phase: 02-02
    provides: Confirmed conversation bot state, qualified slash matching and safe insertion ranges
provides:
  - Restorable Bots catalog, installation controls and command help sheet
  - Chat overflow entry and current-conversation/session command insertion
  - Accessible slash suggestions and Open Bots empty states in both orientations
affects: [02-04, chat, android]
tech-stack:
  added: []
  patterns: [parent-scoped ViewModel, lifecycle-bound fragment results, bounded wrapping command rows]
key-files:
  created:
    - android/app/src/main/java/com/nexachat/feature/bot/BotsBottomSheetFragment.java
    - android/app/src/main/java/com/nexachat/feature/bot/SlashCommandAdapter.java
  modified:
    - android/app/src/main/java/com/nexachat/feature/chat/ChatFragment.java
    - android/app/src/main/res/layout/fragment_chat.xml
    - android/app/src/main/res/layout-land/fragment_chat.xml
    - android/app/src/main/res/values/strings.xml
    - android/app/src/main/res/values-vi/strings.xml
key-decisions:
  - Share the parent ChatFragment BotsViewModel with a restorable child sheet.
  - Revalidate confirmed installed bot metadata and current conversation/session before composer insertion.
  - Keep slash selection on MentionDraft and the existing draft/send path without automatically sending.
  - Leave both preexisting dirty strings files unstaged for the root's bot-only resource commit.
patterns-established:
  - Distinguish no-installed and no-match states while keeping Open Bots reachable.
  - Refresh slash viewport and eligibility on pre-draw changes and remove the listener on view destruction.
requirements-completed: [BOT-01, BOT-02, BOT-03, BOT-04, BOT-05, BOT-07]
duration: approximately 16min from retained UI compile evidence
completed: 2026-12-22
---

# Phase 2 Plan 3: Bots sheet and chat slash UI Summary

**Android chat now exposes bot management and command help, with qualified slash suggestions that fill the current composer while preserving arguments, mentions and normal offline sending.**

## Performance

- Earliest retained UI compile evidence: 2026-12-22T10:37:09Z. Execution continued across a host context handoff without repeating Task 1.
- Completed: 2026-12-22, after the final successful focused tests and APK build.
- Tasks: 2/2. Product files created/modified: 7.

## Accomplishments

- BotsBottomSheetFragment uses the existing expanded Material sheet scaffold and shared parent-chat BotsViewModel. It displays catalog names, installation state, enable/disable, expandable command usage, loading, errors/retry, read-only groups, blocked and E2EE limitations. Close/help remain reachable during pending requests. View references are released when destroyed.
- Use command is disabled for uninstalled or unavailable bots with an explanation. The click path rechecks scope, availability, pending state, installation and command support before emitting a conversation/session-tagged fragment result. It never enables a bot implicitly or sends a message.
- Bots is available in chat overflow, including encrypted chats. Restored child-sheet results are handled by a view-lifecycle listener and checked against the current conversation, session and confirmed command metadata again before insertion.
- Both chat layouts add the same slash panel between the mention picker and pending attachment/composer stack. Existing message-list, empty-state and scroll-down anchors continue through the mention picker. Eligible empty queries distinguish no installed bots from no matching commands, with a 48dp Open Bots action using the same sheet-opening method as the menu.
- SlashCommandAdapter renders at most twelve qualified commands in wrapping themed rows with 16dp horizontal padding, 64dp minimum height, full-row accessibility labels, DPAD focus and Enter selection. The viewport defaults to at most three rows and is capped to the visible window. Caret, local eligibility and keyboard viewport changes refresh the panel; listeners/adapters are detached on destruction.
- The slash token's @bot suffix suppresses ordinary member mentions. Selection uses SlashCommandRules.insert and MentionDraft.afterEdit, preserves existing arguments and mention offsets, restores composer focus/caret and keyboard, and keeps the existing ChatViewModel/MessageRepository send path unchanged. Backend-persisted bot replies remain on the existing incoming-message path with backend attribution.

## Task Commits

1. **Task 1: Bots discovery, installation and help sheet** — `86324812` (`feat`).
2. **Task 2: Chat menu, slash panel and safe insertion** — `a30a3297` (`feat`).

Both task commits contain only owned Java/layout files. No tracked files were deleted.

## Verification

The final command used the installed Java 23 and Android SDK at `D:\Android\Sdk`:

`android\gradlew.bat -p android :app:testDebugUnitTest --tests 'com.nexachat.feature.bot.*' --tests 'com.nexachat.feature.chat.ChatComposer*' --tests 'com.nexachat.feature.chat.ChatMenuPolicyTest' :app:assembleDebug --console=plain`

**BUILD SUCCESSFUL in 1m; 36 tests, zero failures, errors or skips:**

| Suite | Passing |
|---|---:|
| BotsViewModelTest | 13 |
| SlashCommandRulesTest | 8 |
| ChatComposerEditPresentationTest | 2 |
| ChatComposerLayoutContractTest | 3 |
| ChatMenuPolicyTest | 10 |

- Reports: `android/app/build/test-results/testDebugUnitTest/TEST-*.xml`.
- Debug APK exists at `android/app/build/outputs/apk/debug/app-debug.apk`.
- Main Java/Hilt and both layout binding variants compiled in the final build. Task 1's standalone Java/Hilt compilation also passed.
- `python tools/checks/check-android-strings.py`: PASS, no resource issues.
- `python tools/checks/check-android-a11y.py`: zero errors; seven preexisting warnings outside this plan's layouts remain. The new chat layout controls have no reported findings.
- `git diff --check` passed for task-owned source/layout changes.
- Source review confirmed both Open Bots branches and disabled/revalidated command-help selection. JVM suites verify underlying matching, eligibility, session fences, insertion and real mention offsets; they do not replace device UI interaction tests.

## Resource Staging and Ownership

Only additive `bot_*` resources were added to English and Vietnamese strings. Existing E2EE content was preserved. Both files were deliberately left unstaged/uncommitted for the root orchestrator to stage only the bot additions, as explicitly required by this plan. The root must complete that resource commit for the full feature to remain buildable from git alone.

Shared STATE, ROADMAP and REQUIREMENTS updates are root-owned by orchestration instruction and were not edited here. No user E2EE, environment, operations documentation or other agent changes were staged.

## Decisions Made

- Use the existing sheet/ViewModel/fragment-result conventions so restoration needs no transient callbacks.
- Recheck installation and scope at both sheet emission and chat insertion boundaries, including confirmed bot identity/command support.
- Adapt existing MentionDraft metadata before publishing the new composer draft, and never introduce an alternate command send API.
- Track eligibility and visible window changes in the same removed-on-destroy pre-draw listener used for caret changes.

## Deviations from Plan

No architectural or scope deviations. During implementation review, the draft guard was kept around the actual text/caret replacement before publishing the draft, following existing mention insertion conventions. The listener also handles local recording eligibility and keyboard resize even when the caret stays fixed. Both are correctness details of the planned composer/lifecycle integration and are included in `a30a3297`.

## Issues and Verification Limits

- There is no connected device or emulator/AVD in the provided environment. Light/night appearance, portrait/landscape runtime interaction, keyboard placement, 200% text, TalkBack/DPAD, sheet restoration and enable/disable/help clicks remain unverified on a device. No screenshots or runtime interaction claims are made.
- Existing Gradle/deprecated API warnings and unrelated accessibility warnings remain out of scope. No package installation, authentication gate or external setup was required.
- Stub scan found no unfinished product placeholders, TODO/FIXME markers, unwired mock data or intentional product stubs in the new feature. Initial empty adapter/status values are populated by confirmed ViewModel rendering.
- No new endpoint, authentication mechanism, file-access surface or schema change was introduced beyond this plan's existing API/result boundaries.

## Next Phase Readiness

Plan 02-04 can review the complete Android/backend integration and documented device limits after the root commits bot-only strings. The Android source/layout work and focused JVM/build gates are complete.

## Self-Check: PASSED

All seven declared product files, this summary and the debug APK exist. Both task commit objects (`86324812`, `a30a3297`) exist. Final XML reports contain 36 passing tests and zero failures/errors/skips. Owned Java/layout files are clean after their commits; only the deliberately root-owned bot resource additions remain in the preexisting dirty strings files.
