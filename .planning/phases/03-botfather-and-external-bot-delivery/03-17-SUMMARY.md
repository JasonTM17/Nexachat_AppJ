---
phase: 03-botfather-and-external-bot-delivery
plan: "17"
subsystem: android-conversation-discovery-slash-ui
tags: [android, conversation-bots, discovery, slash-commands, layouts, source-contract, apk]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "16"
    provides: Native owner list/create and profile My Bots navigation
  - phase: 03-botfather-and-external-bot-delivery
    plan: "13"
    provides: Separate discovery state, complete installed metadata and local slash revalidation
  - phase: 03-botfather-and-external-bot-delivery
    plan: "14"
    provides: Secure token receipt, window/clipboard guards and all EN/VI phase copy
provides:
  - Declared-XML conversation Bots sheet with Installed/Discover tabs, prefix search paging and complete command help
  - Declared-XML slash rows and both-orientation slash panel bounded to three 64dp rows (192dp) with viewport/IME clamping
  - Revalidated sheet emit and composer insertion with resume/owner metadata refetch and no auto-send/enable
  - Static BotFather UI contract gate covering navigation, copy, XML wiring, receipt/secret flags and no token logs
  - Current debug APK built from the reviewed source
affects: [03-18, 03-19]
tech-stack:
  added: []
  patterns:
    - Sheet, bot rows and slash rows inflated from declared XML bindings while preserving scoped callbacks
    - Installed tab filters confirmed installed metadata; Discover paging stays separate and merged by UUID
    - Discovery-only installs fall back to an injected repository mutation scoped by conversation/session and invalidate confirmed state once
    - Result emit and composer insertion both revalidate latest identity/install/commands through BotsViewModel
    - Static source contract script encodes approved copy, tokens, storage flags and cleanup ordering without claiming runtime certification
key-files:
  created:
    - android/app/src/main/res/layout/sheet_bots.xml
    - android/app/src/main/res/layout/item_bot.xml
    - android/app/src/main/res/layout/item_slash_command.xml
    - tools/checks/check-botfather-ui-contract.py
  modified:
    - android/app/src/main/java/com/nexachat/feature/bot/BotsBottomSheetFragment.java
    - android/app/src/main/java/com/nexachat/feature/bot/SlashCommandAdapter.java
    - android/app/src/main/java/com/nexachat/feature/chat/ChatFragment.java
    - android/app/src/main/res/layout/fragment_chat.xml
    - android/app/src/main/res/layout-land/fragment_chat.xml
key-decisions:
  - Keep the existing conversation_bots child tag and CONVERSATION/SESSION/USERNAME/COMMAND result keys unchanged.
  - Render Installed from confirmed installed metadata only and Discover from independent bounded pages; never derive suggestions from discovery pages.
  - Add a scoped repository fallback for enabling a discovered bot that is not yet in the confirmed conversation DTO, then invalidate through BotsViewModel so confirmed state refreshes once.
  - Wire resume refetch through BotsViewModel.onHostResume/onHostPause and owner metadata through an observed MyBotsViewModel revision instead of per-keystroke slash traffic.
  - Revalidate both at sheet emit and composer insertion through selectCommand/insertSelected; insertion never sends or enables.
  - Keep both chat layouts' slash list at a 192dp default with viewport/IME clamping in code and scrollable candidate rows.
requirements-completed: [BF-03, BF-08, BF-09]
duration: ~40min
completed: 2026-12-23
---

# Phase 03 Plan 17: Conversation Discovery/Help/Slash UI and Both-Orientation Source Gate Summary

**Declared-XML conversation Bots discovery/help UI, revalidated composer insertion and a static BotFather UI contract gate with a current debug APK.**

## Performance

- **Duration:** ~40 min
- **Tasks:** 2/2 executed
- **Files modified:** 9 unique owned paths (4 created, 5 modified)

## Accomplishments

- Replaced the programmatic Bots sheet root and rows with declared XML: `sheet_bots.xml` (handle, fixed header/close, catalog hint, Installed/Discover tabs, Discover username-prefix input, scope/status live regions, progress, retry, bounded list, empty state, load more) and `item_bot.xml` (name, `@username`, status, description, Enable/Disable, Commands and help container). Preserved the `conversation_bots` tag, parent fragment result keys and scoped callback fences.
- Implemented Installed/Discover behavior: Installed filters confirmed `isInstalled` rows; Discover loads only through explicit submit or the 300ms coalescing debounce, keeps pages independent, shows searching/no-matches/catalog-empty/first-page error/retry/load-more retry, and merges row status by UUID. Added a scoped repository fallback for enabling a discovered bot absent from the confirmed conversation DTO, then invalidates confirmed state once.
- Completed current installed help from the complete confirmed command list (beyond any first discovery page): usage, description and Use command only when available/installed/enabled and not busy; Enable/Disable respect role/E2EE/unavailable/session states and the 32-bot limit; empty command lists create no fake command.
- Rewired `SlashCommandAdapter` to inflate `item_slash_command.xml` (64dp minimum row, 16dp/8dp padding, primary qualified token, decorative children, 48dp semantics), keeping the 12-candidate cap, content description, Enter/DPAD selection and focus-first behavior.
- Updated `ChatFragment` to refetch once on host resume (`onHostResume`/`onHostPause`), observe owner metadata revision changes (`notifyOwnerMetadataChanged`), validate the sheet result conversation/session and revalidate both selection emit and composer insertion through `BotsViewModel.selectCommand`/`insertSelected`. Mention draft, arguments and reply draft are preserved; insertion never auto-sends or auto-enables, and slash keystrokes stay local.
- Updated both portrait and landscape chat layouts so `botSlashPanel`, `botSlashList`, `botSlashEmpty` and `openBotsButton` remain constrained above the composer chain, with a 192dp default three-row scrollable list clamped to the viewport/IME and 48dp open-bots target.
- Added `tools/checks/check-botfather-ui-contract.py`, a stdlib-only static gate covering approved navigation, exact EN/VI copy and placeholders, declared-XML binding wiring, row/panel tokens, receipt/secret-editor storage and autofill/suggestion flags, secure-lease ordering, all-exit cleanup wiring and absence of token logging.

## Task Commits

Each task was committed atomically on owned paths only:

1. **Task 1: Current Bots/discovery/help/composer** - `ab7ae5659` (feat)
2. **Task 2: Both orientations/source contract/APK** - `55e3164ca` (feat)

_`03-17-SUMMARY.md` is committed separately with `docs(03-17): complete ... summary`. No STATE.md, ROADMAP.md, REQUIREMENTS.md, other plans, strings.xml or unrelated dirty baseline files were staged or committed._

## Files Created/Modified

- `android/app/src/main/res/layout/sheet_bots.xml` - Installed/Discover sheet layout with fixed header, tabs, search, states and bounded list.
- `android/app/src/main/res/layout/item_bot.xml` - Bot row with status, description, Enable/Disable, Commands and collapsible help container.
- `android/app/src/main/res/layout/item_slash_command.xml` - 64dp qualified command row with primary token and decorative description.
- `android/app/src/main/java/com/nexachat/feature/bot/BotsBottomSheetFragment.java` - XML-wired Installed/Discover flow, discovery-only scoped mutation fallback, current help, revalidated selection.
- `android/app/src/main/java/com/nexachat/feature/bot/SlashCommandAdapter.java` - XML-inflated command rows with existing keyboard/selection semantics.
- `android/app/src/main/java/com/nexachat/feature/chat/ChatFragment.java` - Resume/owner metadata invalidation, revalidated result insertion and 192dp viewport-clamped slash panel.
- `android/app/src/main/res/layout/fragment_chat.xml` - Portrait slash list default height, scrollability and viewport chain preserved.
- `android/app/src/main/res/layout-land/fragment_chat.xml` - Landscape slash list default height, scrollability and viewport chain preserved.
- `tools/checks/check-botfather-ui-contract.py` - Static navigation, copy, XML wiring, receipt/secret flags and no-token-log gate.

## Verification and Gate Evidence

Evidence root: `C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-17-01a29cc3`.

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 invocation (attempt 1, wrong CLI resolved) | `android/gradlew.bat -p android :app:compileDebugJavaWithJavac --console=plain` via `cmd //c` | FAIL exit 2; `cmd` resolved `android/gradlew.bat` to an unrelated `android` CLI on PATH, not Gradle | `task1-gate-attempt1-command.txt`, `task1-gate-attempt1.log`, `task1-gate-attempt1-exit.txt` |
| Task 1 compile (attempt 2, failed compile, preserved) | `cmd //c "android\gradlew.bat -p android :app:compileDebugJavaWithJavac --console=plain"` | FAIL exit 1; single compile error `Discovery.hasNextCursor()` does not exist (method is `hasMore()`) | `task1-gate-attempt2-command.txt`, `task1-gate-attempt2.log`, `task1-gate-attempt2-exit.txt` |
| Task 1 compile (attempt 3, passing) | Same corrected Gradle invocation | PASS exit 0; BUILD SUCCESSFUL | `task1-gate-attempt3-command.txt`, `task1-gate-attempt3.log`, `task1-gate-attempt3-exit.txt` |
| Task 1 diff check | Owned Task 1 paths (staged) | PASS exit 0 | `task1-diff-check.txt`, `task1-diff-check-exit.txt` |
| Task 2 contract checker (attempt 1) | `python tools/checks/check-botfather-ui-contract.py` | PASS exit 0; `PASS: BotFather UI contract (765 checks)` | `task2-botfather-ui-contract-command.txt`, `task2-botfather-ui-contract.log`, `task2-botfather-ui-contract-exit.txt` |
| Task 2 strings checker | `python tools/checks/check-android-strings.py` | PASS exit 0; `PASS: no issues in android\app\src\main\res` | `task2-android-strings-command.txt`, `task2-android-strings.log`, `task2-android-strings-exit.txt` |
| Task 2 a11y checker | `python tools/checks/check-android-a11y.py` | PASS exit 0; existing baseline warnings only, no new error findings | `task2-android-a11y-command.txt`, `task2-android-a11y.log`, `task2-android-a11y-exit.txt` |
| Task 2 focused JVM + APK (attempt 1, passing) | `cmd //c "android\gradlew.bat -p android :app:testDebugUnitTest --tests com.nexachat.feature.bot.* --tests com.nexachat.feature.bot.owner.* --tests com.nexachat.feature.chat.ChatComposer* :app:assembleDebug --console=plain"` | PASS exit 0; BUILD SUCCESSFUL in 8m 48s; 146 tests, 0 failures, 0 errors, 0 skipped | `task2-gradle-attempt1-command.txt`, `task2-gradle-attempt1.log`, `task2-gradle-attempt1-exit.txt`, 14 `TEST-*.xml`, `task2-gradle-attempt1-report.html` |
| Task 2 diff checks | Owned Task 2 paths (working + staged) | PASS exit 0 | `task2-diff-check-attempt1.txt`, `task2-diff-check-attempt1-exit.txt`, `task2-staged-diff-check.txt`, `task2-staged-diff-check-exit.txt` |

Focused JVM coverage in the passing run: `BotsViewModelTest` (27), `SlashCommandRulesTest` (12), `BotCommandsEditorRulesTest` (9), `BotOwnerUiActionsTest` (13), `BotTokenReceiptTest` (10), `FreshTokenEventTest` (4), `MyBotsRepositoryTest` (15), `MyBotsViewModelTest` (22), `TokenClipboardGuardTest` (8), `TokenWindowGuardTest` (9), `WebhookSecretDraftTest` (6), `WebhookSecretEditorGuardTest` (6), `ChatComposerEditPresentationTest` (2), `ChatComposerLayoutContractTest` (3). Total 146 tests, 0 failures, 0 errors, 0 skipped.

Current APK: `D:/@University/Nexachat_AppJ/android/app/build/outputs/apk/debug/app-debug.apk` (49,048,232 bytes, built 2026-12-23 18:24:44 +07:00), SHA-256 `6919ef36df1f4138e5a36aa08f3d7d398b0c9d9491f4bb0bb59ff061235e4175`; metadata saved in `apk-metadata.txt`, `apk-sha256.txt` and `apk-output-metadata.json`.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Compile error] Missing `Discovery.hasNextCursor()` in Task 1 sheet**
- **Found during:** Task 1 compile attempt 2
- **Issue:** `BotsBottomSheetFragment` called `discovery.hasNextCursor()`, but the existing `BotsViewModel.Discovery` API exposes `hasMore()`.
- **Fix:** Replaced with `discovery.hasMore()`.
- **Files modified:** `android/app/src/main/java/com/nexachat/feature/bot/BotsBottomSheetFragment.java`
- **Verification:** Task 1 compile attempt 3 passes exit 0; Task 2 focused tests/APK pass.
- **Committed in:** `ab7ae5659` (Task 1)

**2. [Rule 2 - Missing critical functionality] Discover-only bot enable path**
- **Found during:** Task 1 implementation of the approved Installed/Discover contract
- **Issue:** `BotsViewModel.setInstalled` intentionally rejects usernames not present in the confirmed conversation DTO, while `/api/v1/bots/discover` returns external bots that are not yet confirmed; the UI must still let the owner enable a discovered bot.
- **Fix:** Within the owned sheet only, enable/disable of known bots continues through `BotsViewModel.setInstalled`; a discovered bot absent from confirmed state uses an injected `BotRepository.setInstalled` mutation fenced by conversation/session, with pending/error/retry state, server-confirmed response check and one invalidation through `notifyOwnerMetadataChanged` to refetch confirmed state. No optimistic enable and no change to `BotsViewModel`.
- **Files modified:** `android/app/src/main/java/com/nexachat/feature/bot/BotsBottomSheetFragment.java`
- **Verification:** Task 1 compile passes; Task 2 UI contract checker and focused owner/bot JVM tests pass.
- **Committed in:** `ab7ae5659` (Task 1)

**3. [Rule 3 - Tooling invocation] Gradle batch invocation in Git Bash**
- **Found during:** Task 1 gate attempt 1
- **Issue:** Passing `android/gradlew.bat` through `cmd //c` resolved to an unrelated `android` CLI on PATH and exited 2 without running Gradle.
- **Fix:** Invoked `cmd //c "android\gradlew.bat ..."` consistently for all Gradle gates; preserved the failed invocation log separately as attempt 1.
- **Verification:** Task 1 attempt 3 and Task 2 focused gate both ran Gradle 8.14.3 on JDK 23 and exited 0.
- **Committed in:** no source change (invocation-only).

---

**Total deviations:** 1 compile fix, 1 scoped discovery-enable fallback needed for the approved Discover contract, 1 tooling invocation correction. No architectural change outside owned files.

## Issues Encountered

- Task 1 gate attempt 1 invoked an unrelated `android` CLI; its raw log is preserved separately.
- Task 1 gate attempt 2 failed compilation on `Discovery.hasNextCursor()`; fixed and attempt 3 passed.
- Task 2 focused JVM/APK gate passed on attempt 1 (146 tests, 0 failures) with no memory/page-file error, no skipped/weakened tests and no package-manager installs.
- `values/strings.xml` and `values-vi/strings.xml` were not modified; all phase copy already existed from 03-14 and passes both the strings checker and the new contract checker.

## Threat/Security Evidence

- **T-03-17-1 (Spoofing, stale scope) - mitigated:** `BotsBottomSheetFragment` checks `currentScope` (conversation id + session epoch) for state, result emit, local discovery mutation callbacks and selection; `ChatFragment` validates the result conversation/session keys and revalidates through `BotsViewModel.selectCommand`/`insertSelected` (which fence generation/scope/session). Resume and owner metadata refetch coalesce through `onHostResume` and `notifyOwnerMetadataChanged`; discovery draft/query/cursor/session fences remain in `BotsViewModel` and are covered by `BotsViewModelTest` (27 passing).
- **T-03-17-2 (Information disclosure, secret views) - mitigated:** `check-botfather-ui-contract.py` verifies the receipt consumes `FreshTokenEvent` once only while foreground/session-active, acquires the owned secure lease before `setToken`, scrubs/releases on every exit, never persists to SavedState/preferences/args/extras, and never logs; `TokenClipboardGuard` keeps the 120s deadline and sensitive hint; `WebhookSecretEditorGuard` and `view_bot_owner_delivery.xml` keep `saveEnabled=false`, `freezesText=false`, parent-restore disabled, `noExcludeDescendants` autofill, empty hints, password/no-suggestions input and `flagNoPersonalizedLearning`, with lease-before-config and finally-release cleanup on success/failure/tab/background/destroy/session. Phase-owned Java contains no `Log`, stdout or stack-trace output.
- **T-03-17-3 (Tampering, selection) - mitigated:** Sheet emit uses `viewModel.selectCommand` revalidation (latest UUID/username/install/enabled/command) and never calls `setInstalled`; composer insertion revalidates through `selectCommand` + `insertSelected`, preserves the insertion replacement range for mention/argument draft and never calls `viewModel.send` or `performClick`. UI contract checker asserts these source properties and the existing 146 focused tests pass.
- **T-03-17-SC (Tampering, packages) - accepted:** No new dependency installed; existing Android/Material/Retrofit/Moshi/RecyclerView/JUnit stack and Python stdlib only.
- **Preservation:** Unrelated dirty baseline files (`.env.example`, `.planning/config.json`, `README.vi.md`, Android E2EE sources/tests, EN/VI strings, `docker-compose.yml`, docs files, `docs/operations/e2ee-preview.vi.md`, recovery sentinel) were not modified, staged or committed. No worktree, branch switch, deployment, push or real messages occurred.
- **Pending acceptance:** Device/emulator runtime review remains pending for light/night, portrait/landscape, IME/keyboard, 200% font, TalkBack/DPAD, state restoration, secret clipboard/background/expiry and real backend flows; both `02-UAT.md` groups remain pending. Source checks and the debug APK do not certify device/runtime behaviour.

## User Setup Required

None - no external service configuration or manual data change required.

## Next Phase Readiness

- Plans 03-18/03-19 can consume the wired conversation Bots sheet, slash rows and composer insertion; the static UI contract gate and current debug APK are in place for integration/examples evidence.
- Blocker/limit: device/emulator runtime UAT and remaining Phase 3 integration/docs work remain pending and were not simulated as passed.

## Self-Check: PASSED

- Created/modified files verified on disk:
  - `android/app/src/main/java/com/nexachat/feature/bot/BotsBottomSheetFragment.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/SlashCommandAdapter.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/chat/ChatFragment.java` - FOUND
  - `android/app/src/main/res/layout/sheet_bots.xml` - FOUND
  - `android/app/src/main/res/layout/item_bot.xml` - FOUND
  - `android/app/src/main/res/layout/item_slash_command.xml` - FOUND
  - `android/app/src/main/res/layout/fragment_chat.xml` - FOUND
  - `android/app/src/main/res/layout-land/fragment_chat.xml` - FOUND
  - `tools/checks/check-botfather-ui-contract.py` - FOUND
- Commits verified in git history:
  - `ab7ae5659` - FOUND
  - `55e3164ca` - FOUND
- Gates verified: Task 1 compile attempt 3 exit 0; Task 2 focused JVM/APK gate exit 0 with 146 tests/0 failures/0 errors/0 skipped; BotFather UI contract exit 0 (765 checks); strings checker exit 0; a11y checker exit 0; `git diff --check` on owned Task 1 and Task 2 paths exit 0.
