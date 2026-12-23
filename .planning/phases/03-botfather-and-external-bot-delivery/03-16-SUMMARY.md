---
phase: 03-botfather-and-external-bot-delivery
plan: "16"
subsystem: android-native-owner-entry-create
tags: [android, bot-owner, navigation, create-sheet, receipt, list, validation, strings]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "15"
    provides: Real botManageFragment destination and native three-tab owner screen
  - phase: 03-botfather-and-external-bot-delivery
    plan: "14"
    provides: FreshTokenEvent, BotTokenReceipt and complete EN/VI phase copy
  - phase: 03-botfather-and-external-bot-delivery
    plan: "12"
    provides: Scoped MyBotsViewModel list/create/uncertain state
provides:
  - Profile My Bots Account row before recovery email with real navigation
  - Native MyBots list with loading/empty/error/retry/load-more and UUID-only manage navigation
  - Native BotCreateBottomSheetFragment with ordered validated fields, counters and one-time receipt
  - Confirmed-list refresh after create success or uncertain reconciliation
affects: [03-17, 03-18]
tech-stack:
  added: []
  patterns:
    - Activity-scoped MyBotsViewModel shared by owner list and create sheet
    - UUID-only navigation from list rows to the existing real botManageFragment destination
    - Create sheet reads latest session/pending/uncertain state before enabling creation
    - Fresh token consumed once through FreshTokenEvent/BotTokenReceipt; no args/SavedState/token state
key-files:
  created:
    - android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsFragment.java
    - android/app/src/main/java/com/nexachat/feature/bot/owner/BotOwnerListAdapter.java
    - android/app/src/main/res/layout/fragment_my_bots.xml
    - android/app/src/main/res/layout/item_bot_owner.xml
    - android/app/src/main/java/com/nexachat/feature/bot/owner/BotCreateBottomSheetFragment.java
    - android/app/src/main/res/layout/sheet_bot_create.xml
  modified:
    - android/app/src/main/java/com/nexachat/feature/profile/ProfileFragment.java
    - android/app/src/main/res/layout/fragment_profile.xml
    - android/app/src/main/res/navigation/nav_main.xml
key-decisions:
  - Keep MyBots list and create sheet on the activity-scoped MyBotsViewModel so create state, pending admission and one-time credential delivery stay in one owner scope.
  - Navigate list rows directly to botManageFragment with only the bot UUID argument; no token arguments or callback shims.
  - Render Create disabled in the Task 1 intermediate commit with the existing localized label and no reference to the future sheet class/destination.
  - Let the owner list and sheet coordinate a single list refresh after create success or uncertain reconciliation without retrying the credential mutation.
  - Use existing 03-14 EN/VI keys only; no strings.xml edits were made.
requirements-completed: [BF-01, BF-02, BF-08, BF-09]
duration: ~20min
completed: 2026-12-23
---

# Phase 03 Plan 16: Profile My Bots Entry, Native Owner List and Connected Bot Creation Summary

**Profile entry, native owner list/manage navigation and connected create sheet consuming the fresh token once through the existing nonreplay receipt.**

## Performance

- **Duration:** ~20 min
- **Tasks:** 2/2 executed
- **Files modified:** 9 unique owned paths (6 created, 3 modified)

## Accomplishments

- Added `myBotsRow` as a `SettingsRowView` in the Account group immediately before `recoveryEmailRow`, with the localized My Bots title, vector leading icon, chevron, 16dp horizontal / 8dp vertical content padding and 64dp minimum height; existing profile rows and legacy behavior are unchanged.
- Added `myBotsFragment` and a native owner list (`MyBotsFragment`, `BotOwnerListAdapter`, `fragment_my_bots.xml`, `item_bot_owner.xml`) with loading, empty, initial/per-page error with retry, load-more and Create states. Rows display name, `@username`, token active/revoked and confirmed delivery mode, and navigate directly by UUID to the existing real `botManageFragment` destination.
- Kept Create disabled in Task 1 with the existing localized creation label and no reference to the not-yet-created sheet class or navigation destination.
- Created `BotCreateBottomSheetFragment` and `sheet_bot_create.xml` with ordered Username / Bot name / Description fields, Material counters for 32/60/512, the approved username helper, local server-matching validation (username 5–32 ending `bot`, name 1–60, description 0–512 code points) and field error focus.
- Added the real `botCreateBottomSheetFragment` dialog destination and `action_myBots_to_botCreate`, and enabled Create through current session/pending/uncertain admission. The sheet generates no secret/token arguments, uses the view model's create operation UUID, blocks double taps while pending, and surfaces localized failure/quota/username-taken copy.
- Wired the fresh credential through the existing `FreshTokenEvent` + `BotTokenReceipt` one-time channel. Receipts are cleared on dismiss/background/destroy/session change; closing or session changes cannot replay a consumed event. Creation never auto-retries; an uncertain create reconciles from a refreshed confirmed list and then directs explicit token rotation through the real owner management screen.
- Refreshed the confirmed owner list after create success and after uncertain-outcome reconciliation, with the list and sheet coordinating a single read.
- Added dirty-form close/back confirmation using the approved discard title/keep/discard strings and applied sheet IME/bottom insets, wrap-friendly layout, 48dp targets and localized copy only.

## Task Commits

Each task was committed atomically on owned paths only:

1. **Task 1: Profile entry and native owner list** - `085ffa128` (feat)
2. **Task 2: Native create sheet and one-time receipt flow** - `c5d4aef39` (feat)

_`03-16-SUMMARY.md` is committed separately with `docs(03-16): complete ... summary`. No STATE.md, ROADMAP.md, REQUIREMENTS.md, other plans, strings.xml or unrelated dirty baseline files were staged or committed._

## Files Created/Modified

- `android/app/src/main/java/com/nexachat/feature/profile/ProfileFragment.java` - Binds the My Bots row title/icon/padding/min-height and navigates to `myBotsFragment`.
- `android/app/src/main/res/layout/fragment_profile.xml` - Adds `myBotsRow` and divider before `recoveryEmailRow`.
- `android/app/src/main/res/navigation/nav_main.xml` - Adds `myBotsFragment`, `botCreateBottomSheetFragment` dialog destination and `action_myBots_to_botCreate`.
- `android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsFragment.java` - Owner list states, retry/load-more, UUID-only row navigation, Create admission/navigation and post-create reconciliation refresh.
- `android/app/src/main/java/com/nexachat/feature/bot/owner/BotOwnerListAdapter.java` - Native owner row binding for name, username, token state and delivery mode.
- `android/app/src/main/res/layout/fragment_my_bots.xml` - Toolbar, loading row, error/retry, list, empty state, load-more and Create CTA.
- `android/app/src/main/res/layout/item_bot_owner.xml` - Name 16sp and username/token/delivery 14sp row with a 64dp minimum target.
- `android/app/src/main/java/com/nexachat/feature/bot/owner/BotCreateBottomSheetFragment.java` - Native create form, admission, validation, one-time receipt, uncertain reconciliation and dirty-close handling.
- `android/app/src/main/res/layout/sheet_bot_create.xml` - Ordered form, counters/helper, message, refresh action, progress and footer Create/Close actions.

## Verification and Gate Evidence

Evidence root: `C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-16-01a29cc3`.

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 gate (attempt 1, passing) | `android/gradlew.bat -p android :app:compileDebugJavaWithJavac --console=plain` | PASS exit 0; BUILD SUCCESSFUL | `task1-gate-attempt1-command.txt`, `task1-gate-attempt1.log`, `task1-gate-attempt1-exit.txt` |
| Task 1 diff check | Owned Task 1 paths | PASS exit 0 | `task1-diff-check.txt`, `task1-diff-check-exit.txt` |
| Task 2 compile (attempt 1, passing) | `android/gradlew.bat -p android :app:compileDebugJavaWithJavac --console=plain` | PASS exit 0; BUILD SUCCESSFUL | `task2-gate-attempt1-compile-command.txt`, `task2-gate-attempt1-compile.log`, `task2-gate-attempt1-compile-exit.txt` |
| Task 2 compile (attempt 2, passing after refresh coordination edit) | Same compile gate | PASS exit 0; BUILD SUCCESSFUL | `task2-gate-attempt2-compile-command.txt`, `task2-gate-attempt2-compile.log`, `task2-gate-attempt2-compile-exit.txt` |
| Task 2 strings check (attempt 1, failed baseline, preserved) | `python tools/checks/check-android-strings.py` | FAIL exit 1; single finding `UNTRANSLATED_COPY values-vi/strings.xml: bot_delivery_mode_webhook still matches English: 'Webhook'` | `task2-gate-attempt1-strings-command.txt`, `task2-gate-attempt1-strings.log`, `task2-gate-attempt1-strings-exit.txt` |
| Task 2 strings check (attempt 2, same baseline finding, preserved) | Same strings check | FAIL exit 1; same single finding, no findings in any 03-16 layout/copy | `task2-gate-attempt2-strings-command.txt`, `task2-gate-attempt2-strings.log`, `task2-gate-attempt2-strings-exit.txt` |
| Task 2 diff check | Owned Task 2 paths | PASS exit 0 | `task2-diff-check.txt`, `task2-diff-check-exit.txt` |

## Deviations from Plan

### Auto-fixed Issues

None - no code defect was found during the declared compile gates. The Task 2 update that coordinates a single post-create list refresh between list and sheet was an implementation refinement before final compile evidence.

### Pre-existing Baseline Gate Finding (not modified under ownership)

- `python tools/checks/check-android-strings.py` exits 1 on `values-vi/strings.xml: bot_delivery_mode_webhook still matches English: 'Webhook'`.
- Provenance: the key was added by committed root staging `d56102453` in 03-14 and matches the approved UI-SPEC Vietnamese copy (`Webhook`); neither the string nor the checker allowlist is in this plan's `files_modified`/ownership.
- Per the mandatory ownership constraint, `values/strings.xml`, `values-vi/strings.xml` and `tools/checks/check-android-strings.py` were not modified. The checker reported zero issues in 03-16 layouts or copy; remaining work is a root-owned allowlist/copy decision for that approved loanword.
- **Root resolution:** commit `b5f1399a6` added `bot_delivery_mode_webhook` to `IDENTICAL_LOCALE_ALLOWLIST` in `tools/checks/check-android-strings.py` because the UI-SPEC explicitly approves the Vietnamese loanword `Webhook`. Re-running `python tools/checks/check-android-strings.py` now reports `PASS: no issues` (exit 0) and `--self-test` reports `SELF-TEST PASS`.

## Issues Encountered

- Task 2 compile passed on both attempts (exit 0).
- Task 2 strings check failed twice with exit 1 for the same pre-existing shared-file finding; both raw command/exit/log files are preserved. No test or gate was weakened or skipped, and no package-manager install occurred.
- No page-file/DOS memory error occurred.

## Threat/Security Evidence

- **T-03-16-1 (Information disclosure, create/receipt) - mitigated:** The create sheet passes no token/secret arguments through navigation; the VM operation UUID is used and the fresh credential is taken once into `FreshTokenEvent`/`BotTokenReceipt` for the exact session/bot/operation scope. The sheet clears its listener and receipt on close, background, destroy and session change, and never stores or logs raw tokens. List and sheet use the existing nonrestorable receipt contract from 03-14.
- **T-03-16-2 (Spoofing, actions) - mitigated:** Create is enabled only from current session active state, no pending mutation and no unresolved uncertain create; the button is disabled while list loading and double taps are blocked by both local awaiting state and the view model's pending guard. Row navigation carries only the canonical bot UUID and opens the real 03-15 management destination. Uncertain creates reconcile only via a list refresh; create is never auto-retried.
- **T-03-16-3 (Tampering, copy/forms) - mitigated:** Java/XML product copy uses existing EN/VI keys only; username/name/description validation mirrors server code-point bounds and suffix requirements; error fields focus the first invalid input. The strings checker found no hardcoded layout text, placeholder mismatch, plural mismatch or missing translation in 03-16 artifacts (only the pre-existing approved `Webhook` VI loanword finding).
- **T-03-16-SC (Tampering, packages) - accepted:** No new dependency installed; existing Android Material/AppCompat/RecyclerView stack only.
- **Preservation:** Unrelated dirty baseline files and all shared strings were not modified, staged or committed. No worktree, branch switch, deployment, push or real messages occurred.
- **Pending acceptance:** Device/emulator visual, light/night, IME/keyboard, orientation/font scaling, TalkBack/DPAD, secure receipt window/clipboard and real backend end-to-end UAT remain pending; this plan validated source/resource/compile gates only.

## User Setup Required

None - no external service configuration or manual data change required. Root decision needed for the pre-existing `values-vi/strings.xml` `bot_delivery_mode_webhook` allowlist/copy finding.

## Next Phase Readiness

- Profile → My Bots → real `botManageFragment` is wired with UUID-only arguments.
- My Bots → create sheet → one-time receipt and confirmed-list refresh is wired through the shared owner view model; 03-17 can build conversation discovery/slash work on top.
- Blocker: the declared strings check remains exit 1 solely on the pre-existing shared `values-vi` `Webhook` finding; device/emulator UAT remains pending.

## Self-Check: PASSED

- Created/modified files verified on disk:
  - `android/app/src/main/java/com/nexachat/feature/profile/ProfileFragment.java` - FOUND
  - `android/app/src/main/res/layout/fragment_profile.xml` - FOUND
  - `android/app/src/main/res/navigation/nav_main.xml` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsFragment.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/BotOwnerListAdapter.java` - FOUND
  - `android/app/src/main/res/layout/fragment_my_bots.xml` - FOUND
  - `android/app/src/main/res/layout/item_bot_owner.xml` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/BotCreateBottomSheetFragment.java` - FOUND
  - `android/app/src/main/res/layout/sheet_bot_create.xml` - FOUND
- Commits verified in git history:
  - `085ffa128` - FOUND
  - `c5d4aef39` - FOUND
- Gates verified: Task 1 compile exit 0; Task 2 compile attempt 2 exit 0; `git diff --check` on owned Task 1/Task 2 paths exit 0. Task 2 strings check attempts 1 and 2 exit 1 for the preserved pre-existing `values-vi/strings.xml` `bot_delivery_mode_webhook` finding only; 03-16 layouts/copy produced no findings.
