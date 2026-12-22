---
phase: 02-bots-slash-commands
reviewed: 2026-12-22T11:46:46Z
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
  warning: 0
  info: 0
  total: 0
status: clean
---

# Phase 2: Android Code Review Report

**Reviewed:** 2026-12-22T11:46:46Z
**Depth:** standard
**Files Reviewed:** 17
**Status:** clean

## Summary

Reviewed Android plans 02/03: bot API contracts, verified metadata, repository callbacks, conversation/session state, slash matching and insertion, sheet lifecycle, the added ChatFragment integration, both layout variants, additive `bot_*` English/Vietnamese resources, and the two new bot test suites. Scope was supplied by the parent workflow; unrelated preexisting edits were excluded.

The original pending-operation status warning is resolved by commit `da5da350`. Independent follow-up review traced the actual status selector and state metadata; no active Android findings remain. The latest follow-up also reviewed only the root-supplied UI changes against `75a61c52`, within the initial 17-file scope. The previously reported backend blockers were separately fixed and re-reviewed in `02-BACKEND-REVIEW.md`; that report has zero active findings and is not repeated here.

## Narrative Findings (AI reviewer)

### Follow-up Verification — WR-01 Resolved

The revised selector in fix commit `da5da350` at `BotsBottomSheetFragment.java:175-183` keeps error, missing-catalog and availability checks first, returns `bot_loading` for a pending mutation or refresh, and uses `confirmed.canManage()` for permission copy. `State.canManage()` still controls action readiness and mutation admission; the fix does not enable actions during a pending request. The latest UI changes preserve these checks at lines 193-202.

| Confirmed metadata and state | Revised status | Action admission |
|---|---|---|
| Authorized DIRECT or GROUP, pending mutation, available, no error | `bot_loading` | `State.canManage()` is false because a mutation is pending |
| Authorized DIRECT or GROUP, refreshing, available, no error | `bot_loading` | Sheet controls remain disabled while loading |
| Authorized DIRECT or GROUP, idle, available, no error | Existing installed/empty catalog hint | Existing authorized admission |
| Real non-admin GROUP, idle, available, no error | `bot_read_only` | Confirmed permission keeps management closed |
| Real non-admin GROUP, refreshing | `bot_loading`, then `bot_read_only` after completion | Confirmed permission keeps management closed |
| Error or unavailable conversation | Existing error/unavailability message | Existing availability and permission fences |

The original warning is resolved by direct method/state analysis, not by assuming the build covers the private status selector. `02-REVIEW-FIX.md` additionally records successful compilation, 21 existing bot JVM tests and APK generation in an isolated checkout; no tests were rerun in this follow-up. Device verification remains unavailable. Cleanup residue documented by the fixer is a workflow matter outside this production finding.

### Follow-up Verification — Final UI Changes

Reviewed the requested working-source diff against `75a61c52`: sheet typography, padding, persistent intro, metadata and status colors, neutral-button color states, success announcement, both slash-panel backgrounds, and the additive `bot_catalog_empty` resources. No new actionable defect was confirmed.

- `BotsBottomSheetFragment.java:117-120` makes confirmed data unavailable for a foreign conversation/session scope and clears `previousState` in that case. The success path at lines 166-172 therefore requires both the current render and the prior pending mutation to match the sheet's fixed scope.
- Success requires a prior pending mutation, a current idle state with no error and available confirmed data, and a matching bot whose confirmed installation flag equals the requested flag. Loading, failed mutations and unavailable states cannot announce success. Existing ViewModel request/session fences remain unchanged.
- `previousState` is advanced before checking for success. Repeated help renders or repeated idle renders cannot replay an announcement. It is reset on view destruction at line 257, so restored completed state has no prior pending state to announce; a restored sheet that observes a real pending operation may announce its later successful completion.
- The selector's `0` means no additional status beyond the persistent intro. Render checks that value before calling `getString` and hides the status view at lines 110-112, avoiding an invalid resource lookup. Error, unavailable, pending, empty catalog, read-only and no-installed branches still return real resources. English and Vietnamese both define `bot_catalog_empty`.
- The latest focused test/build gate is still running under the parent workflow at this review timestamp. Strings and accessibility checks are reported as passing with zero errors. This reviewer did not rerun checks, edit source or commit changes; runtime accessibility announcement behavior still requires a device.

### Resolved Review History

#### WR-01 — WARNING (RESOLVED): Pending bot changes are presented as missing admin permission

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

_Reviewed: 2026-12-22T11:46:46Z_
_Reviewer: gsd-code-reviewer_
_Depth: standard_
