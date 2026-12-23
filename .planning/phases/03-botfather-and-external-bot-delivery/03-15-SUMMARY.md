---
phase: 03-botfather-and-external-bot-delivery
plan: "15"
subsystem: android-native-owner-management
tags: [android, bot-owner, commands-editor, delivery, webhook-secret, window-guard, lifecycle, navigation, layouts]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "14"
    provides: TokenWindowGuard, transient secure receipt and complete EN/VI phase copy
  - phase: 03-botfather-and-external-bot-delivery
    plan: "12"
    provides: Scoped owner ViewModel, command validation, WebhookSecretDraft and transient secret cleanup
provides:
  - Real botManageFragment destination with UUID-only botId argument
  - Native three-tab Profile/Commands/Delivery owner screen driven by confirmed/draft scoped state
  - Ordered native 100-row command editor adapter with field-path errors and restore
  - Explicit WebhookSecretEditorGuard with lease-before-bind, no-restore/no-autofill flags and all-exit cleanup
  - Guard integration seam wired into the reachable delivery editor and covered by UI action tests
affects: [03-16, 03-17, 03-18]
tech-stack:
  added: []
  patterns:
    - Navigation destination takes only a validated canonical UUID string argument and opens the scoped owner view model
    - Native controller seam reads latest confirmed/draft/pending/uncertain state before every action and surfaces exact localized copy
    - Destructive token/delete, empty command save, clear-secret and drop-pending actions require explicit confirmation before a repository call
    - Webhook secret editor holds an owned FLAG_SECURE lease before configuring/binding the field and cleans editor/draft/request refs on every exit
    - GuardSecretSession is the single seam used by both the reachable fragment and JVM integration tests
key-files:
  created:
    - android/app/src/main/java/com/nexachat/feature/bot/owner/BotManageFragment.java
    - android/app/src/main/java/com/nexachat/feature/bot/owner/BotCommandEditorAdapter.java
    - android/app/src/main/java/com/nexachat/feature/bot/owner/WebhookSecretEditorGuard.java
    - android/app/src/main/res/layout/fragment_bot_manage.xml
    - android/app/src/main/res/layout/view_bot_owner_profile.xml
    - android/app/src/main/res/layout/view_bot_owner_commands.xml
    - android/app/src/main/res/layout/view_bot_owner_delivery.xml
    - android/app/src/main/res/layout/item_bot_command_editor.xml
    - android/app/src/test/java/com/nexachat/feature/bot/owner/BotOwnerUiActionsTest.java
    - android/app/src/test/java/com/nexachat/feature/bot/owner/WebhookSecretEditorGuardTest.java
  modified:
    - android/app/src/main/res/navigation/nav_main.xml
key-decisions:
  - Keep the three-tab editor in one independently reachable botManageFragment destination with only a canonical UUID botId argument; Profile/MyBots entry wiring stays in 03-16.
  - Expose a pure Controller/SecretEditorSession seam inside BotManageFragment so JVM tests exercise the same current-state admission, confirmations and cleanup paths as the Android fragment.
  - Task 1 binds TokenWindowGuard and WebhookSecretDraft directly; Task 2 replaces that wiring with WebhookSecretEditorGuard and GuardSecretSession without leaving the direct path reachable.
  - Disable field and container restoration/autofill in both XML and code (saveEnabled=false, freezesText=false, setSaveFromParentEnabled(false), NO_EXCLUDE_DESCENDANTS, no autofill hints, password/no-suggestions, no personalized learning).
  - On any secret save success/failure or tab/background/destroy/session exit, clear editor text, transient draft and request references and release the owned secure lease while preserving non-secret delivery drafts.
requirements-completed: [BF-01, BF-02, BF-03, BF-06, BF-08, BF-09]
duration: ~40min
completed: 2026-12-23
---

# Phase 03 Plan 15: Native Owner Management and Connected Webhook Secret Editor Summary

**independently reachable three-tab owner screen with ordered 100-command editor, confirmed/draft delivery actions and explicit lease-before-bind webhook secret guard.**

## Performance

- **Duration:** ~40 min
- **Tasks:** 2/2 completed
- **Files modified:** 11 unique owned paths (10 created, 1 modified)

## Accomplishments

- Added real `botManageFragment` navigation destination with `botId` UUID string argument and `BotManageFragment` heading/tabs/scroll/single primary Save per tab.
- Implemented native Profile tab: immutable username field, editable name/description, enabled switch, token Active/Revoked status, Rotate/Revoke/Delete confirmations and no token reveal.
- Implemented Commands tab with `BotCommandEditorAdapter` native editable ordered rows (name/description/optional usage suffix), 100-row limit, add/remove/restore draft, atomic whole-list save, empty-list confirmation and exact indexed field-path errors.
- Implemented Delivery tab with Polling/Webhook draft mode selection, public HTTPS URL helper/validation, KEEP/REPLACE/CLEAR secret choices, first-webhook REPLACE requirement, drop-pending checkbox with save confirmation, confirmed mode/status with nullable "Not yet"/safe error mapping, Refresh status and no raw server text.
- Added `WebhookSecretEditorGuard`: owned secure lease before field bind, save/freeze/parent-restore/autofill/suggestions/personalized-learning disabled on field and container, transient `WebhookSecretDraft` ownership, and editor/draft/request cleanup plus lease release on success, failure, tab exit, background, destroy and session invalidation.
- Wired the reachable delivery editor through `GuardSecretSession` (Task 2 replaces Task 1 direct primitives) and extended `BotOwnerUiActionsTest` to prove guard admission and failure/background/session cleanup on actual delivery actions.
- Added 12 Task 1 UI action tests (extended to 13 in Task 2) and 6 explicit secret guard tests, plus XML/source contracts for navigation, layouts, flags, localized copy and lifecycle wiring.

## Task Commits

Each task was committed atomically on owned paths only:

1. **Task 1: Real three-tab owner management** - `87c701ff8` (feat)
2. **Task 2: Explicit webhook secret editor guard and wiring** - `12d767f36` (feat)

_`03-15-SUMMARY.md` is committed separately with `docs(03-15): complete ... summary`. No STATE.md, ROADMAP.md, REQUIREMENTS.md, other plans, strings.xml or unrelated dirty baseline files were staged or committed._

## Files Created/Modified

- `android/app/src/main/java/com/nexachat/feature/bot/owner/BotManageFragment.java` - Three-tab fragment host, pure Controller/SecretEditorSession seams, confirmations, delivery status and GuardSecretSession wiring.
- `android/app/src/main/java/com/nexachat/feature/bot/owner/BotCommandEditorAdapter.java` - Ordered editable command row adapter with field-path error binding.
- `android/app/src/main/res/layout/fragment_bot_manage.xml` - Toolbar heading, 48dp tabs, scroll content, loading/error/retry, message and primary Save.
- `android/app/src/main/res/layout/view_bot_owner_profile.xml` - Read-only username, name/description, enabled switch and token/danger actions.
- `android/app/src/main/res/layout/view_bot_owner_commands.xml` - Command helper/count/empty list, RecyclerView, Add and Restore actions.
- `android/app/src/main/res/layout/view_bot_owner_delivery.xml` - Mode/URL/secret choices/drop/status/Refresh and protected secret field/container flags.
- `android/app/src/main/res/layout/item_bot_command_editor.xml` - Native name/description/usage suffix fields and Remove command action.
- `android/app/src/main/res/navigation/nav_main.xml` - Real `botManageFragment` destination with UUID-only `botId` argument.
- `android/app/src/test/java/com/nexachat/feature/bot/owner/BotOwnerUiActionsTest.java` - 13 UI action/current/pending/confirm/empty/drop/recovery/guard-seam/source-layout tests.
- `android/app/src/main/java/com/nexachat/feature/bot/owner/WebhookSecretEditorGuard.java` - Explicit secret field/container safety, owned secure lease and all-exit cleanup.
- `android/app/src/test/java/com/nexachat/feature/bot/owner/WebhookSecretEditorGuardTest.java` - 6 named flag/window/failure/background-destroy-session/overlap/wiring tests.

## Verification and Gate Evidence

Evidence root: `C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-15-01a29cc3`.

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 gate (attempt 1, failed compile, preserved) | `android/gradlew.bat -p android :app:testDebugUnitTest --tests com.nexachat.feature.bot.owner.BotOwnerUiActionsTest --tests com.nexachat.feature.bot.owner.MyBotsViewModelTest :app:compileDebugJavaWithJavac --console=plain` | FAIL exit 1; ternary `TextView.setText` int/CharSequence mismatch | `task1-gate-attempt1-command.txt`, `task1-gate-attempt1.log`, `task1-gate-attempt1-exit.txt` |
| Task 1 gate (attempt 2, no tests matched, preserved) | Same focused Task 1 gate (quotes passed literally through cmd) | FAIL exit 1; Gradle reported no tests found for quoted filters | `task1-gate-attempt2-command.txt`, `task1-gate-attempt2.log`, `task1-gate-attempt2-exit.txt` |
| Task 1 gate (attempt 3, failed tests, preserved) | Same focused Task 1 gate | FAIL exit 1; 34 tests, 9 failures (test fixture did not observe pending transition before callback) | `task1-gate-attempt3-command.txt`, `task1-gate-attempt3.log`, `task1-gate-attempt3-exit.txt` |
| Task 1 gate (attempt 4, passing) | Same focused Task 1 gate | PASS exit 0; BUILD SUCCESSFUL; 34 tests (12 + 22), 0 failures, 0 errors, 0 skipped | `task1-gate-attempt4-command.txt`, `task1-gate-attempt4.log`, `task1-gate-attempt4-exit.txt`, `task1-gate-attempt4-BotOwnerUiActionsTest.xml`, `task1-gate-attempt4-MyBotsViewModelTest.xml`, `task1-gate-attempt4-report.html` |
| Task 1 diff check | Owned Task 1 paths | PASS exit 0 | `task1-diff-check.txt` |
| Task 2 gate (attempt 1, failed compile, preserved) | `android/gradlew.bat -p android :app:testDebugUnitTest --tests com.nexachat.feature.bot.owner.WebhookSecretEditorGuardTest --tests com.nexachat.feature.bot.owner.WebhookSecretDraftTest --tests com.nexachat.feature.bot.owner.TokenWindowGuardTest :app:compileDebugJavaWithJavac --console=plain` | FAIL exit 1; missing `WebhookRequest` import in guard | `task2-gate-attempt1-command.txt`, `task2-gate-attempt1.log`, `task2-gate-attempt1-exit.txt` |
| Task 2 gate (attempt 2, failed test, preserved) | Same focused Task 2 gate | FAIL exit 1; 21 tests, 1 failure (`WebhookSecretEditorGuardTest` source assertion expected old lease assignment wording) | `task2-gate-attempt2-command.txt`, `task2-gate-attempt2.log`, `task2-gate-attempt2-exit.txt` |
| Task 2 gate (attempt 3, passing, fresh) | Same focused Task 2 gate | PASS exit 0; BUILD SUCCESSFUL; 21 tests (6 + 6 + 9), 0 failures, 0 errors, 0 skipped | `task2-gate-attempt3-command.txt`, `task2-gate-attempt3.log`, `task2-gate-attempt3-exit.txt` |
| Task 2 UI regression/seam (attempt 1, passing) | `android/gradlew.bat -p android :app:testDebugUnitTest --tests com.nexachat.feature.bot.owner.BotOwnerUiActionsTest --console=plain` | PASS exit 0; BUILD SUCCESSFUL; 13 tests, 0 failures, 0 errors, 0 skipped | `task2-ui-regression-attempt1-command.txt`, `task2-ui-regression-attempt1.log`, `task2-ui-regression-attempt1-exit.txt`, `task2-ui-regression-attempt1-BotOwnerUiActionsTest.xml` |
| Task 2 gate (attempt 4, passing from cache, full XML preserved) | Same focused Task 2 gate | PASS exit 0; BUILD SUCCESSFUL; 21 tests (6 + 6 + 9), 0 failures, 0 errors, 0 skipped | `task2-gate-attempt4-command.txt`, `task2-gate-attempt4.log`, `task2-gate-attempt4-exit.txt`, `task2-gate-attempt4-WebhookSecretEditorGuardTest.xml`, `task2-gate-attempt4-WebhookSecretDraftTest.xml`, `task2-gate-attempt4-TokenWindowGuardTest.xml`, `task2-gate-attempt4-report.html` |
| Task 2 diff check | Owned Task 2 paths | PASS exit 0 | `task2-diff-check.txt`, `task2-own-diff-check.txt` |

Passing focused coverage: `BotOwnerUiActionsTest` (13), `MyBotsViewModelTest` (22), `WebhookSecretEditorGuardTest` (6), `WebhookSecretDraftTest` (6), `TokenWindowGuardTest` (9). No broader suite expansion was run. Tests need no backend DB/device. No page-file/DOS memory error occurred.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Task 1 ternary `TextView.setText` had incompatible int/CharSequence branches**
- **Found during:** Task 1 gate attempt 1
- **Issue:** Conditional expression mixed string resource id and `CharSequence`, so Java could not select `setText` overload.
- **Fix:** Replaced with a `setCountValue(int, Long)` helper and a `String.valueOf` branch.
- **Files modified:** `android/app/src/main/java/com/nexachat/feature/bot/owner/BotManageFragment.java`
- **Verification:** Task 1 gate attempt 4 compiles and passes.
- **Committed in:** `87c701ff8` (Task 1)

**2. [Rule 1 - Test correctness] UI action tests did not observe pending transition before callbacks**
- **Found during:** Task 1 gate attempt 3
- **Issue:** The controller detects mutation completion from pending→confirmed transitions; tests invoked repository callbacks without first syncing pending state, so success/failure messages stayed empty.
- **Fix:** Added fixture sync after mutation start before each simulated callback (and corrected `Failure.local` null-field usage and `TabItem` XML tag lookup). Product behavior unchanged.
- **Files modified:** `android/app/src/test/java/com/nexachat/feature/bot/owner/BotOwnerUiActionsTest.java`
- **Verification:** Task 1 gate attempt 4 passes 34 tests.
- **Committed in:** `87c701ff8` (Task 1)

**3. [Rule 1 - Test correctness] Guard test source assertion expected a different lease assignment line**
- **Found during:** Task 2 gate attempt 2
- **Issue:** Test asserted `TokenWindowGuard.Lease acquired = windowGuard.acquire(window)` while the guard has `acquired = windowGuard.acquire(window)` after interface-typed declaration.
- **Fix:** Updated the source assertion to the actual secure acquire statement; guard implementation already acquired before field configuration.
- **Files modified:** `android/app/src/test/java/com/nexachat/feature/bot/owner/WebhookSecretEditorGuardTest.java`
- **Verification:** Task 2 gate attempt 3 and attempt 4 pass 21 tests.
- **Committed in:** `12d767f36` (Task 2)

**4. [Rule 2 - Contract safety] Delivery secret container explicitly disables saved state**
- **Found during:** Task 2 layout hardening
- **Issue:** Plan requires field+container no saved/restore state; Task 1 layout only disabled field `saveEnabled` in XML (container was handled in code).
- **Fix:** Added `android:saveEnabled="false"` on `botDeliverySecretLayout` alongside `importantForAutofill="noExcludeDescendants"`; guard also calls `setSaveFromParentEnabled(false)` on both field and container.
- **Files modified:** `android/app/src/main/res/layout/view_bot_owner_delivery.xml`
- **Verification:** Guard test `disablesSecretSavedStateAndAutofill` and Task 2 gate pass.
- **Committed in:** `12d767f36` (Task 2)

---

**Total deviations:** 4 auto-fixed (3 test/compile fixes, 1 additive layout safety flag). No architectural change. No files outside the plan's `files_modified` list were added or modified.

## Issues Encountered

- Task 1 gate attempts 1–3 failed and were preserved (compile mismatch, literal quoted filter, test transition sync); attempt 4 passed 34 tests.
- Task 2 gate attempts 1–2 failed and were preserved (missing import, source assertion wording); attempt 3 passed 21 tests fresh; attempt 4 re-ran the same declared gate and preserved full XML/report (from cache). The attempt 2 XML report was overwritten by the following rerun; its raw command/exit/log remain saved. Attempt 3 XML/report were likewise overwritten by the UI regression run; attempt 4 provides full XML/report.
- `BotOwnerUiActionsTest` regression run passed 13 tests after guard wiring (includes guard seam integration).
- No skipped tests, no weakened gates, no package-manager installs and no recovery run required.

## Threat/Security Evidence

- **T-03-15-1 (Information disclosure, secret editor) - mitigated:** `WebhookSecretEditorGuardTest.disablesSecretSavedStateAndAutofill` proves field/container saveEnabled/freezesText/saveFromParent/importantForAutofill/autofill hints/inputType/imeOptions and XML contract; `ownsSecureWindowWhileVisible` proves secure lease before first bind and release/restore; `clearsSecretOnFailurePreservesNonSecretDraft` proves failure clears editor/draft/request refs, redacts `toString`, preserves non-secret delivery draft and requires REPLACE re-entry; `clearsBackgroundDestroySession` proves cleanup on background/destroy/tab/session; `overlappingWindowOwners` proves refcount preservation. `BotOwnerUiActionsTest.guardSeamAcquiresOnDeliveryEntryAndCleansOnFailureBackgroundSession` proves the reachable fragment seam uses the guard and cleans up on failure/background/session. Source contract tests ensure no `setText` refill, logging, raw exception text, Snackbar/Toast, SavedState or token reveal.
- **T-03-15-2 (Tampering, draft/actions) - mitigated:** `BotOwnerUiActionsTest.commandRemoveRestoreAndFieldPathErrorsAreAtomic`, `emptyCommandsRequireConfirmationAndOrderedFullSave`, `failedSecretSavePreservesNonSecretDraftAndRequiresReentry`, `clearSecretAndDropPendingRequireConfirmation`, `pollingSaveConfirmsDropOnlyAndUsesDeleteWebhookOnce` prove atomic ordered command/list save, field-path errors, confirmation gates, no partial requests and failure draft preservation.
- **T-03-15-3 (Spoofing, scope/current state) - mitigated:** `BotOwnerUiActionsTest.currentConfirmedStateAndProfileSaveUseActualApi`, `pendingMutationBlocksConflictingActions`, `destructiveTokenAndDeleteActionsRequireConfirmation`, `recoveryUncertainBlocksActionsUntilRefreshAndShowsExactCopy`, `dirtyBackRequiresDiscardConfirmationWithoutAutoSave` and XML nav test prove canonical UUID-only navigation args, latest confirmed/pending/uncertain admission, stale/uncertain blocking and one-shot token receipt sink scoping.
- **T-03-15-SC (Tampering, packages) - accepted:** No new dependency installed; existing Gradle/Android/Material/AppCompat/RecyclerView/JUnit stack only.
- **Preservation:** Unrelated dirty baseline files (`.env.example`, `.planning/config.json`, `README.vi.md`, Android E2EE sources/tests, `values/strings.xml`, `values-vi/strings.xml`, `docker-compose.yml`, docs files, `docs/operations/e2ee-preview.vi.md`, E2EE boundary test, recovery sentinel) were not modified, staged or committed. `strings.xml` EN/VI were not modified; only existing 03-14 keys were referenced and verified. No worktree, branch switch, deployment, push or real messages occurred.
- **Pending acceptance:** Phase 2 device UAT and Phase 3 device/runtime acceptance (light/night, IME, orientation/font scaling, TalkBack/DPAD, real secret field restoration/OEM capture, actual window lease behavior) remain pending; this plan validated JVM source/state/window/layout gates only.

## User Setup Required

None - no external service configuration or manual data change required.

## Next Phase Readiness

- Plan 03-16 can wire `myBotsRow`/My Bots entry to `botManageFragment` with a UUID `botId` argument; the destination is already independently reachable.
- `WebhookSecretEditorGuard` and `GuardSecretSession` are ready for source checker integration; source/XML/JVM seams exist for 03-17 contract checks.
- Blocker/limit: device/emulator UAT and remaining Phase 3 UI/integration work remain pending and were not simulated as passed.

## Self-Check: PASSED

- Created/modified files verified on disk:
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/BotManageFragment.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/BotCommandEditorAdapter.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/owner/WebhookSecretEditorGuard.java` - FOUND
  - `android/app/src/main/res/layout/fragment_bot_manage.xml` - FOUND
  - `android/app/src/main/res/layout/view_bot_owner_profile.xml` - FOUND
  - `android/app/src/main/res/layout/view_bot_owner_commands.xml` - FOUND
  - `android/app/src/main/res/layout/view_bot_owner_delivery.xml` - FOUND
  - `android/app/src/main/res/layout/item_bot_command_editor.xml` - FOUND
  - `android/app/src/main/res/navigation/nav_main.xml` - FOUND
  - `android/app/src/test/java/com/nexachat/feature/bot/owner/BotOwnerUiActionsTest.java` - FOUND
  - `android/app/src/test/java/com/nexachat/feature/bot/owner/WebhookSecretEditorGuardTest.java` - FOUND
- Commits verified in git history:
  - `87c701ff8` - FOUND
  - `12d767f36` - FOUND
- Gates verified: Task 1 focused gate attempt 4 exit 0 with 34 tests/0 failures; Task 2 focused gate attempt 3 exit 0 and attempt 4 exit 0 with 21 tests/0 failures; `BotOwnerUiActionsTest` Task 2 regression/seam attempt 1 exit 0 with 13 tests/0 failures; `git diff --check` on owned paths exit 0.
