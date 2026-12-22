---
phase: 02-bots-slash-commands
reviewed: 2026-12-22T11:05:27Z
depth: standard
files_reviewed: 17
files_reviewed_list:
  - android/app/src/main/java/com/nexachat/feature/bot/BotApi.java
  - android/app/src/main/java/com/nexachat/feature/bot/BotDto.java
  - android/app/src/main/java/com/nexachat/feature/bot/ConversationBotsDto.java
  - android/app/src/main/java/com/nexachat/feature/bot/BotRepository.java
  - android/app/src/main/java/com/nexachat/feature/bot/RetrofitBotRepository.java
  - android/app/src/main/java/com/nexachat/feature/bot/BotModule.java
  - android/app/src/main/java/com/nexachat/feature/bot/BotsViewModel.java
  - android/app/src/main/java/com/nexachat/feature/bot/SlashCommandRules.java
  - android/app/src/main/java/com/nexachat/feature/bot/BotsBottomSheetFragment.java
  - android/app/src/main/java/com/nexachat/feature/bot/SlashCommandAdapter.java
  - android/app/src/main/java/com/nexachat/feature/chat/ChatFragment.java
  - android/app/src/main/res/layout/fragment_chat.xml
  - android/app/src/main/res/layout-land/fragment_chat.xml
  - android/app/src/main/res/values/strings.xml
  - android/app/src/main/res/values-vi/strings.xml
  - android/app/src/test/java/com/nexachat/feature/bot/BotsViewModelTest.java
  - android/app/src/test/java/com/nexachat/feature/bot/SlashCommandRulesTest.java
findings:
  critical: 0
  warning: 1
  info: 0
  total: 1
status: issues_found
---

# Phase 2: Android Code Review Report

**Reviewed:** 2026-12-22T11:05:27Z
**Depth:** standard
**Files Reviewed:** 17
**Status:** issues_found

## Summary

Reviewed Android plans 02/03: bot API contracts, verified metadata, repository callbacks, conversation/session state, slash matching and insertion, sheet lifecycle, the added ChatFragment integration, both layout variants, additive `bot_*` English/Vietnamese resources, and the two new bot test suites. Scope was supplied by the parent workflow; unrelated preexisting edits were excluded.

One actionable warning was found in pending-operation status copy. No Android blocker was confirmed. The previously reported backend blockers were separately fixed and re-reviewed in `02-BACKEND-REVIEW.md`; that report has zero active findings and is not repeated here.

## Narrative Findings (AI reviewer)

### Warnings

#### WR-01 — WARNING: Pending bot changes are presented as missing admin permission

**File:** `D:/@University/Nexachat_AppJ/android/app/src/main/java/com/nexachat/feature/bot/BotsBottomSheetFragment.java:180`

**Related:** `D:/@University/Nexachat_AppJ/android/app/src/main/java/com/nexachat/feature/bot/BotsViewModel.java:40`; `D:/@University/Nexachat_AppJ/android/app/src/main/res/values/strings.xml:838`; `D:/@University/Nexachat_AppJ/android/app/src/main/res/values-vi/strings.xml:830`.

**Issue:** `statusMessage()` maps every false `State.canManage()` result to `bot_read_only`. That method also becomes false whenever `pendingUsername` is non-null, independently of the server-confirmed role. On any enable/disable request, `start()` clears the error and publishes a pending snapshot with the confirmed catalog retained. The sheet consequently replaces its status with “Only group admins can enable or disable bots” while the authorized manager's request is in progress. This also happens in DIRECT chats, where the group-admin explanation does not apply. Because the status is a polite accessibility live region, the false permission explanation can be announced as well as displayed. It returns to the normal hint after completion, but misrepresents a normal pending operation as a permission failure.

**Fix:** Separate permission copy from action readiness. After the existing error/availability checks, prioritize `isMutating()`/`isLoading()` with a truthful pending status; then derive the read-only message from `state.getConfirmed().canManage()`. Keep `State.canManage()` for disabling controls and admitting mutations. A small status-selection regression should cover an authorized pending mutation and a real non-admin state; include DIRECT and GROUP confirmed metadata.

## Review Evidence and Limits

- Read the production feature files and traced the added chat composer/menu/result paths into `MentionDraft.afterEdit` and the existing session-admission boundary. Request identity, queued publication, stale conversation/session results, confirmed installation flags and command metadata were checked. No additional evidenced defect was found in those paths.
- Read both new test suites for reliability and coverage relevant to the implementation. The parent reports 36 passing focused Android JVM tests and a successful debug APK build; this reviewer did not rerun tests or treat those gates as proof of UI correctness.
- No connected device, emulator or AVD is available. Runtime portrait/landscape interaction, keyboard placement, large text, TalkBack/DPAD and sheet restoration remain unverified on a device. No screenshots or runtime claims are made.
- No structural-finding payload was supplied. Review was read-only; only this report was created, with no source edits or commits.

---

_Reviewed: 2026-12-22T11:05:27Z_
_Reviewer: gsd-code-reviewer_
_Depth: standard_
