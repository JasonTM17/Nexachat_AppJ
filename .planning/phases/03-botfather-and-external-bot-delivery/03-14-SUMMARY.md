---
phase: 03-botfather-and-external-bot-delivery
plan: "14"
subsystem: android-secure-token-receipt
tags: [android, fresh-token, flag-secure, clipboard, material-dialog, lifecycle, resources]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "12"
    provides: Single-use scoped FreshTokenEvent
provides:
  - Shared TokenWindowGuard per-window refcounted FLAG_SECURE leases preserving original bit
  - Owned TokenClipboardGuard sensitive 120s clipboard cleanup with nonce/fingerprint ownership
  - Foreground-only non-restorable Material BotTokenReceipt controller and layout
  - Complete phase-owned EN/VI bot_owner/bot_discovery/bot_delivery/bot_token copy
affects: [03-15, 03-16, 03-17, 03-18]
tech-stack:
  added: []
  patterns:
    - Per-window secure leases capture the original FLAG_SECURE bit once and restore only that bit on the last owned release
    - Clipboard ownership uses an in-memory opaque nonce label plus SHA-256 fingerprint with a 120s last-copy deadline and best-effort cleanup
    - Receipt consumes an in-memory FreshTokenEvent once for exact session/bot/operation while foreground; all exits clear text/listeners/lease
    - JVM-safe seams keep Android window/clipboard/dialog adapters thin while tests bind the real guard states
key-files:
  created:
    - android/app/src/main/java/com/nexachat/feature/bot/owner/TokenWindowGuard.java
    - android/app/src/main/java/com/nexachat/feature/bot/owner/TokenClipboardGuard.java
    - android/app/src/test/java/com/nexachat/feature/bot/owner/TokenWindowGuardTest.java
    - android/app/src/test/java/com/nexachat/feature/bot/owner/TokenClipboardGuardTest.java
    - android/app/src/main/java/com/nexachat/feature/bot/owner/BotTokenReceipt.java
    - android/app/src/main/res/layout/dialog_bot_token.xml
    - android/app/src/test/java/com/nexachat/feature/bot/owner/BotTokenReceiptTest.java
  modified:
    - android/app/src/main/res/values/strings.xml
    - android/app/src/main/res/values-vi/strings.xml
key-decisions:
  - Share one TokenWindowGuard registry keyed per window; overlapping owners share a refcount and only the last release restores the original secure bit without touching other flags.
  - Treat clipboard cleanup as owned-only: match both the opaque nonce label and SHA-256 text fingerprint before clearing; ordinary dismiss/background leaves the clip for external paste.
  - Keep clipboard expiry in RAM only (no persisted cleanup state); unreadable clips retain pending expiry for resume retry and session changes drop unreadable ownership best-effort.
  - Model the receipt as a plain foreground-only controller plus a Material host seam; tokens are consumed once, wiped from char buffers, never stored in fields/logs/toString, and loss requires explicit rotate.
  - Add all phase-owned EN/VI resource keys now while leaving the two dirty string files unstaged for root selective staging.
requirements-completed: [BF-02, BF-08, BF-09]
duration: ~22min
completed: 2026-12-23
---

# Phase 03 Plan 14: Secure Fresh-Token Receipt, Window and Clipboard Helpers Summary

**Shared owned FLAG_SECURE leases, sensitive 120s owned clipboard, and a foreground-only non-restorable Material token receipt with complete EN/VI phase copy.**

## Performance

- **Duration:** ~22 min
- **Tasks:** 2/2 completed
- **Files modified:** 9 unique owned paths (7 created, 2 shared string files modified but intentionally unstaged)

## Accomplishments

- Added `TokenWindowGuard` with per-window owned leases: captures the original `FLAG_SECURE` bit once, re-applies the bit on overlapping acquire, and restores only the owned bit on the last release while preserving all other window flags. Includes `shared()` and Android `forWindow()` adapter.
- Added `TokenClipboardGuard` with sensitive clipboard writes (framework `EXTRA_IS_SENSITIVE` on API 33+, literal `android.content.extra.IS_SENSITIVE` on older), opaque nonce label plus SHA-256 fingerprint, 120s last-copy deadline, owned-only cleanup, external-paste preservation, and RAM-only state.
- Added `BotTokenReceipt` foreground-only Material controller consuming a scoped `FreshTokenEvent` once, acquiring the secure lease before binding, and clearing text/listeners/refs/lease on dismiss/background/destroy/session change. Copy routes through `TokenClipboardGuard` and validates the bound scope/foreground/session.
- Added `dialog_bot_token.xml` with wrapping/selectable non-saving token text, no ellipsis, no autofill, disabled container save-from-parent in code, and localized copy/close controls.
- Added 95 phase-owned EN/VI resource keys (`bot_owner_*`, `bot_discovery_*`, `bot_delivery_*`, `bot_token_*`) from `03-UI-SPEC.md` to both dirty string files without modifying existing lines.
- Added focused JVM tests covering overlapping window owners/preexisting secure/window isolation, clipboard deadline/last-copy/per-API hint/external paste/changed user clip/unreadable resume/session cleanup, receipt nonreplay/foreground/invalid scope/secure-before-bind/all exits/copy scoping/loss rotation, plus layout and EN/VI source contract checks.

## Task Commits

Each task was committed atomically on owned paths only (shared EN/VI strings excluded and left unstaged for root selective staging):

1. **Task 1: Add owned secure window and clipboard guards** - `7ed2459be` (feat)
2. **Task 2: Add foreground-only secure token receipt** - `5511d75fa` (feat)

_`03-14-SUMMARY.md` is committed separately with `docs(03-14): complete ... summary`. No STATE.md, ROADMAP.md, REQUIREMENTS.md, other plans, or unrelated dirty baseline files were staged or committed. `values/strings.xml` and `values-vi/strings.xml` were not staged or committed by this executor._

**Root selective staging:** `d56102453` committed only the added bot string lines (95 keys per file) in `values/strings.xml` and `values-vi/strings.xml`; the pre-existing user E2EE lines remain unstaged and uncommitted.

## Files Created/Modified

- `android/app/src/main/java/com/nexachat/feature/bot/owner/TokenWindowGuard.java` - Per-window owned secure lease refcount and Android window adapter.
- `android/app/src/main/java/com/nexachat/feature/bot/owner/TokenClipboardGuard.java` - Sensitive owned 120s clipboard lifetime and Android clipboard adapter.
- `android/app/src/test/java/com/nexachat/feature/bot/owner/TokenWindowGuardTest.java` - 9 ownership/overlap/preexisting/restoration tests.
- `android/app/src/test/java/com/nexachat/feature/bot/owner/TokenClipboardGuardTest.java` - 8 deadline/ownership/external-paste/changed-clip/no-persist tests.
- `android/app/src/main/java/com/nexachat/feature/bot/owner/BotTokenReceipt.java` - Foreground-only non-restorable Material receipt controller and host.
- `android/app/src/main/res/layout/dialog_bot_token.xml` - Non-saving wrapping/selectable token layout with localized copy/close controls.
- `android/app/src/test/java/com/nexachat/feature/bot/owner/BotTokenReceiptTest.java` - 10 nonreplay/foreground/flags/cleanup/scope/loss/layout/resource tests.
- `android/app/src/main/res/values/strings.xml` - Additive exact EN phase copy (95 keys); unstaged/uncommitted, E2EE edits preserved.
- `android/app/src/main/res/values-vi/strings.xml` - Additive exact VI phase copy (95 keys); unstaged/uncommitted, E2EE edits preserved.

## Verification and Gate Evidence

Evidence root: `C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-14-01a29cc3`.

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 gate (attempt 1, failed test, preserved) | `android/gradlew.bat -p android :app:testDebugUnitTest --tests 'com.nexachat.feature.bot.owner.TokenWindowGuardTest' --tests 'com.nexachat.feature.bot.owner.TokenClipboardGuardTest' :app:compileDebugJavaWithJavac --console=plain` | FAIL exit 1; 17 tests, 1 failure (`TokenClipboardGuardTest` clock not advanced past refreshed deadline) | `task1-gate-attempt1-command.txt`, `task1-gate-attempt1.log`, `task1-gate-attempt1-exit.txt`, `task1-gate-attempt1-TokenWindowGuardTest.xml`, `task1-gate-attempt1-TokenClipboardGuardTest.xml` |
| Task 1 gate (attempt 2, passing) | Same focused Task 1 gate | PASS exit 0; BUILD SUCCESSFUL; 17 tests (9 + 8), 0 failures, 0 errors, 0 skipped | `task1-gate-attempt2-command.txt`, `task1-gate-attempt2.log`, `task1-gate-attempt2-exit.txt`, `task1-gate-attempt2-TokenWindowGuardTest.xml`, `task1-gate-attempt2-TokenClipboardGuardTest.xml`, `task1-gate-attempt2-report.html` |
| Task 1 diff check | Owned Task 1 paths | PASS exit 0 | `task1-diff-check.txt` |
| Task 2 gate (attempt 1, failed resource link, preserved) | `android/gradlew.bat -p android :app:testDebugUnitTest --tests 'com.nexachat.feature.bot.owner.BotTokenReceiptTest' --tests 'com.nexachat.feature.bot.owner.TokenWindowGuardTest' :app:compileDebugJavaWithJavac --console=plain` | FAIL exit 1; `android:saveFromParentEnabled` not a valid XML attribute | `task2-gate-attempt1-command.txt`, `task2-gate-attempt1.log`, `task2-gate-attempt1-exit.txt`, `task2-gate-attempt1-report.html` |
| Task 2 gate (attempt 2, failed tests, preserved) | Same focused Task 2 gate | FAIL exit 1; 19 tests, 2 failures (source check matched Javadoc `SavedState`; XML parse not namespace-aware) | `task2-gate-attempt2-command.txt`, `task2-gate-attempt2.log`, `task2-gate-attempt2-exit.txt`, `task2-gate-attempt2-BotTokenReceiptTest.xml`, `task2-gate-attempt2-TokenWindowGuardTest.xml`, `task2-gate-attempt2-report.html` |
| Task 2 gate (attempt 3, passing) | Same focused Task 2 gate | PASS exit 0; BUILD SUCCESSFUL; 19 tests (10 + 9), 0 failures, 0 errors, 0 skipped | `task2-gate-attempt3-command.txt`, `task2-gate-attempt3.log`, `task2-gate-attempt3-exit.txt`, `task2-gate-attempt3-BotTokenReceiptTest.xml`, `task2-gate-attempt3-TokenWindowGuardTest.xml`, `task2-gate-attempt3-report.html` |
| Task 2 diff check | Owned Task 2 paths + EN/VI strings + staged check | PASS exit 0 | `task2-diff-check.txt`, `task2-own-diff-check.txt`, `task2-staged-diff-check.txt`, `strings-e2ee-lines.txt`, `strings-added-keys.txt` |

Passing focused coverage: `TokenWindowGuardTest` (9), `TokenClipboardGuardTest` (8), `BotTokenReceiptTest` (10). No broader suite expansion was run. Tests need no backend DB/device. No page-file/DOS memory error occurred.

## Shared String Resource Integration (EN/VI)

- Added the exact phase-owned copy keys from `03-UI-SPEC.md` to both `values/strings.xml` and `values-vi/strings.xml`: 95 keys each, all additive (`98` insertions per file = comment + 95 strings + the 2 pre-existing user E2EE additions).
- The two pre-existing user E2EE lines in each file (`e2ee_error_keyset_invalid`, `e2ee_error_stale_devices`) remain byte-for-byte untouched; `git diff` for those paths shows only additions and exactly 4 E2EE addition lines total across both files (`strings-e2ee-lines.txt`).
- Exact added keys (identical list in EN and VI; saved in `strings-added-keys.txt`):

```
bot_owner_title bot_owner_create bot_owner_field_username bot_owner_field_name bot_owner_field_description bot_owner_username_helper bot_owner_empty_heading bot_owner_empty_body bot_owner_tab_profile bot_owner_tab_commands bot_owner_tab_delivery bot_owner_save_profile bot_owner_save_commands bot_owner_save_delivery bot_owner_command_add bot_owner_command_remove bot_owner_command_usage_suffix bot_owner_command_removed bot_owner_command_restore bot_owner_commands_empty bot_owner_command_helper bot_owner_validation_failed bot_owner_username_taken bot_owner_command_duplicate bot_owner_limit_bots bot_owner_limit_chat_bots bot_owner_loading_list bot_owner_loading_detail bot_owner_load_error bot_owner_save_error bot_owner_bot_unavailable bot_owner_bot_created bot_owner_profile_saved bot_owner_commands_saved bot_owner_close_create bot_owner_delete bot_owner_delete_confirm bot_owner_commands_clear_confirm bot_owner_discard_title bot_owner_discard_keep bot_owner_discard_confirm bot_token_active bot_token_revoked bot_token_title bot_token_body bot_token_copy bot_token_close bot_token_copied bot_token_uncertain bot_token_lost bot_token_rotate bot_token_revoke bot_token_rotate_confirm bot_token_revoke_confirm bot_delivery_loading_status bot_delivery_saved bot_delivery_mode_polling bot_delivery_mode_webhook bot_delivery_mode_helper bot_delivery_url_label bot_delivery_url_helper bot_delivery_secret_keep bot_delivery_secret_replace bot_delivery_secret_clear bot_delivery_secret_configured bot_delivery_secret_not_configured bot_delivery_secret_first_helper bot_delivery_secret_clear_confirm bot_delivery_drop_pending bot_delivery_drop_pending_confirm bot_delivery_pending_updates bot_delivery_in_flight bot_delivery_last_success bot_delivery_last_error bot_delivery_next_retry bot_delivery_not_yet bot_delivery_refresh bot_delivery_retry bot_delivery_keep_settings bot_delivery_conflict bot_delivery_url_error bot_delivery_error bot_delivery_service_unavailable bot_discovery_tab_installed bot_discovery_tab_discover bot_discovery_search_hint bot_discovery_load_more bot_discovery_retry_load_more bot_discovery_searching bot_discovery_no_matches bot_discovery_catalog_empty bot_discovery_installed_empty bot_discovery_unavailable_e2ee bot_discovery_admin_only bot_discovery_session_changed
```

- **Both string files were left unstaged and uncommitted by this executor**; root owns selective staging of only the new bot strings.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Test correctness] Task 1 clipboard deadline test did not advance clock past refreshed deadline**
- **Found during:** Task 1 gate attempt 1
- **Issue:** In `newerUserClipIsNeverClearedOnExpiryOrSessionChange`, after a second copy refreshed the 120s deadline, the test set the clock only slightly past the previous deadline, so expiry was not due and owned state correctly remained; line 170 asserted otherwise.
- **Fix:** Advanced the test clock by `EXPIRY_MS` from the copy time before asserting non-ownership.
- **Files modified:** `android/app/src/test/java/com/nexachat/feature/bot/owner/TokenClipboardGuardTest.java`
- **Verification:** Task 1 gate attempt 2 passes 17/17 tests.
- **Committed in:** `7ed2459be` (Task 1)

**2. [Rule 1 - Resource validity] `android:saveFromParentEnabled` is not an XML attribute**
- **Found during:** Task 2 gate attempt 1
- **Issue:** Android resource linking rejected `android:saveFromParentEnabled` in `dialog_bot_token.xml`; it is a View method, not an XML attribute.
- **Fix:** Removed the invalid attribute from the layout and kept `content.setSaveFromParentEnabled(false)` plus token-view `setSaveFromParentEnabled(false)` in `AndroidHost`; adjusted the layout contract test accordingly.
- **Files modified:** `android/app/src/main/res/layout/dialog_bot_token.xml`, `android/app/src/test/java/com/nexachat/feature/bot/owner/BotTokenReceiptTest.java`
- **Verification:** Task 2 gate attempt 3 compiles and passes 19/19 tests; source test verifies `setSaveFromParentEnabled(false)`.
- **Committed in:** `5511d75fa` (Task 2)

**3. [Rule 1 - Test correctness] Source and XML contract assertions had two fixture issues**
- **Found during:** Task 2 gate attempt 2
- **Issue:** The source assertion `SavedState` matched the controller Javadoc stating no SavedState is stored; XML `getAttributeNS` returned empty because the parser was not namespace-aware.
- **Fix:** Asserted against `SavedStateHandle`/`onSaveInstanceState` absence instead, and enabled namespace-aware XML parsing.
- **Files modified:** `android/app/src/test/java/com/nexachat/feature/bot/owner/BotTokenReceiptTest.java`
- **Verification:** Task 2 gate attempt 3 passes 19/19 tests.
- **Committed in:** `5511d75fa` (Task 2)

---

**Total deviations:** 3 auto-fixed (1 Task 1 test setup, 1 Task 2 invalid XML attribute, 1 Task 2 test fixture). No architectural change. No files outside the plan's `files_modified` list were added or modified.

## Issues Encountered

- Task 1 gate attempt 1 failed one test setup assertion and was preserved; attempt 2 passed 17 tests.
- Task 2 gate attempt 1 failed resource linking and was preserved; attempt 2 failed two contract-test assertions and was preserved; attempt 3 passed 19 tests.
- No skipped tests, no weakened gates, no package-manager installs and no recovery run required.

## Threat/Security Evidence

- **T-03-14-1 (Information disclosure, receipt/window/clipboard) - mitigated:** `BotTokenReceiptTest.receiptConsumesExactScopeEventOnceAndCannotReplay`, `foregroundAndActiveSessionAreRequiredAndScrubEvent`, `invalidScopeDropsEventWithoutShowingTokenOrLease`, `secureLeaseIsAppliedBeforeBindAndRestoredOnEveryExit`, `copyUsesHelperScopedValidationAndLeavesClipForExternalPaste`, `noPersistedTokenOrRestorableArgsAndResourcesAreUsed`, `layoutDisablesRestorationAutofillAndEllipsisWithResourceText` and `localizedResourcesContainExactReceiptCopyAndPhasePrefixes` prove consume-once foreground-only token display, secure-before-bind, cleanup on every exit, non-restorable/no-autofill layout, non-secret localized copy, and no token logging/Snackbar/toString/SavedState storage. `TokenClipboardGuardTest.copyIsSensitiveWithOpaqueNonceOnApi33AndLiteralOlder`, `deadlineIs120SecondsFromLastCopyAndClearsOnlyOwnedClip`, `dismissAndBackgroundLeaveClipForExternalPaste`, `newerUserClipIsNeverClearedOnExpiryOrSessionChange`, `unreadableClipOnExpiryRetriesOnResume`, `sessionChangeClearsOwnedClipAndDropsUnreadableState` and `noPersistedStateOrTokenStorage` prove sensitive hint, opaque nonce/fingerprint ownership, 120s deadline, external-paste preservation, user-clip safety, resume cleanup, and no persisted cleanup/token state.
- **T-03-14-2 (Spoofing, scope) - mitigated:** exact subject/session/bot/operation matching is enforced before consume in `BotTokenReceiptTest.receiptConsumesExactScopeEventOnceAndCannotReplay`, `foregroundAndActiveSessionAreRequiredAndScrubEvent` and `invalidScopeDropsEventWithoutShowingTokenOrLease`; scoped copy validation is covered by `copyUsesHelperScopedValidationAndLeavesClipForExternalPaste`. Loss requires explicit rotate (`lossRequiresExplicitRotate...` behavior proven inside the nonreplay test).
- **T-03-14-3 (Tampering, flags/clipboard) - mitigated:** `TokenWindowGuardTest.overlappingOwnersCannotClearSecurePrematurely`, `acquireSetsSecureBeforeRestoringOnlyTheOwnedBit`, `preexistingSecureBitIsPreservedAfterLastRelease`, `releaseRestoresPreexistingSecureBitIfClearedWhileLeased`, `windowsAreTrackedIndependently`, `doubleReleaseAndStaleLeaseAreNoOps`, `overlappingAcquireReappliesSecureIfExternallyCleared` and `BotTokenReceiptTest.preexistingSecureAndOverlappingOwnerLeaseArePreserved` prove refcounted owned secure restoration and preservation of existing secure/other flags. `TokenClipboardGuardTest.newerUserClipIsNeverClearedOnExpiryOrSessionChange`, `sessionChangeClearsOwnedClipAndDropsUnreadableState` and `emptyTokenAndWriteFailureNeverOwnClip` prove newer user clips and failed writes are handled without clearing unrelated content.
- **T-03-14-SC (Tampering, packages) - accepted:** No new dependency installed; existing Gradle/Android/Material/AppCompat/JUnit stack only.
- **Preservation:** Unrelated dirty baseline files (`.env.example`, `.planning/config.json`, `README.vi.md`, Android E2EE sources/tests, `docker-compose.yml`, docs files, `docs/operations/e2ee-preview.vi.md`, recovery sentinel) were not modified, staged or committed. No worktree, branch switch, deployment, push or real messages occurred. EN/VI strings were modified only additively and left unstaged.
- **Pending acceptance:** Phase 2 device UAT and Phase 3 device/runtime acceptance (light/night, IME, orientation, TalkBack/DPAD, external clipboard paste/expiry, OEM capture behavior) remain pending; this plan validated JVM source/state/ownership gates only.

## User Setup Required

None - no external service configuration or manual data change required. Root must selectively stage only the new bot string lines in `values/strings.xml` and `values-vi/strings.xml`.

## Next Phase Readiness

- Plans 03-15+ can use `TokenWindowGuard.shared()` / `forWindow(Window)` and `TokenWindowGuard.acquire(...)` for the secret editor; `BotTokenReceipt` exposes `create(Context)` and `create(Context, TokenWindowGuard, TokenClipboardGuard)` for owner UI wiring, with lifecycle hooks for dismiss/background/destroy/session/resume.
- The 95 `bot_owner_*`/`bot_discovery_*`/`bot_delivery_*`/`bot_token_*` keys are ready for 03-15/16/17 layouts/controllers; all product text should reference these keys.
- Blocker/limit: device/emulator UAT, real Android runtime clipboard/dialog behavior and remaining Phase 3 UI/integration work remain pending and were not simulated as passed.

## Self-Check: PASSED

- Created/modified files verified on disk:
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/TokenWindowGuard.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/TokenClipboardGuard.java` - FOUND
  - `android/app/src/test/java/com/nexachat/feature/bot/owner/TokenWindowGuardTest.java` - FOUND
  - `android/app/src/test/java/com/nexachat/feature/bot/owner/TokenClipboardGuardTest.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/BotTokenReceipt.java` - FOUND
  - `android/app/src/main/res/layout/dialog_bot_token.xml` - FOUND
  - `android/app/src/test/java/com/nexachat/feature/bot/owner/BotTokenReceiptTest.java` - FOUND
  - `android/app/src/main/res/values/strings.xml` - FOUND (unstaged, 95 keys added)
  - `android/app/src/main/res/values-vi/strings.xml` - FOUND (unstaged, 95 keys added)
- Commits verified in git history:
  - `7ed2459be` - FOUND
  - `5511d75fa` - FOUND
- Gates verified: Task 1 focused gate attempt 2 exit 0 with 17 tests/0 failures; Task 2 focused gate attempt 3 exit 0 with 19 tests/0 failures; `git diff --check` owned paths (including strings) exit 0; EN/VI strings not staged/committed and only additive E2EE lines unchanged.
