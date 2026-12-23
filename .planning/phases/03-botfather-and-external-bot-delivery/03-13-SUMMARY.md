---
phase: 03-botfather-and-external-bot-delivery
plan: "13"
subsystem: android-discovery-slash-state
tags: [android, discovery, pagination, metadata-version, viewmodel, slash-commands, lifecycle]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "12"
    provides: Scoped owner state, metadata revision signal and current conversation bot state
provides:
  - Separate discovery API/repository contracts with bounded verified BotPageDto and typed failures
  - Additive verified BotDto kind/enabled/metadataVersion with immutable verified copies
  - Complete ConversationBotsDto installed metadata validation (max 32 installed plus built-ins)
  - Discovery q/cursor/session/generation fences, UUID merge, load-more retry and bounded debounce
  - Owner metadata/resume refetch fences rejecting older GETs and lower metadata versions
  - Local slash suggestions and selection/insertion revalidation from latest installed metadata
affects: [03-14, 03-15, 03-16, 03-17, 03-18]
tech-stack:
  added: []
  patterns:
    - Legacy GET /api/v1/bots array stays unchanged while /api/v1/bots/discover returns bounded pages with query-bound cursors
    - Confirmed complete installed conversation state stays separate from discovery q/page/cursor/loading/error state
    - Every async callback rechecks session stamp, conversation/query/cursor, generation and completion state before publishing
    - Discovery pages merge by UUID preserving server order; mutation responses overlay row status by UUID without replacing installed state with discovery pages
    - Per-bot metadata versions reject stale lower-version complete responses; owner metadata and lifecycle resume trigger at most one refresh
    - Slash suggestions and selection insertion revalidate latest UUID/username/install/enabled/command metadata locally without sending or enabling
key-files:
  created:
    - android/app/src/main/java/com/nexachat/feature/bot/BotPageDto.java
  modified:
    - android/app/src/main/java/com/nexachat/feature/bot/BotApi.java
    - android/app/src/main/java/com/nexachat/feature/bot/BotDto.java
    - android/app/src/main/java/com/nexachat/feature/bot/ConversationBotsDto.java
    - android/app/src/main/java/com/nexachat/feature/bot/BotRepository.java
    - android/app/src/main/java/com/nexachat/feature/bot/RetrofitBotRepository.java
    - android/app/src/main/java/com/nexachat/feature/bot/BotsViewModel.java
    - android/app/src/main/java/com/nexachat/feature/bot/SlashCommandRules.java
    - android/app/src/test/java/com/nexachat/feature/bot/BotsViewModelTest.java
    - android/app/src/test/java/com/nexachat/feature/bot/SlashCommandRulesTest.java
key-decisions:
  - Keep the legacy catalog array and ConversationBotsDto wire fields compatible; add discovery as a separate verified route and DTO.
  - Verify BotDto additive kind/enabled/metadataVersion in immutable copies; the legacy constructor projects built-in metadata v1 for existing callers/tests.
  - Validate discovery pages at <=50 items and base64url cursors <=512 chars with no-progress cursor/empty-page rejection.
  - Track discovery requests separately from conversation reads/mutations with independent generation and cancellation; query drafts reset page state without network traffic.
  - Use explicit submit plus 300ms coalescing debounce with an injectable scheduler; never request discovery per slash keystroke.
  - Track per-bot metadata versions across complete responses so lower versions cannot undo confirmed state; owner metadata changes and resume refetch at most once.
  - Revalidate command selection by generation and latest confirmed metadata at selection and insertion; insertion only returns text, never sends or enables.
requirements-completed: [BF-03, BF-08, BF-09]
duration: ~18min
completed: 2026-12-23
---

# Phase 03 Plan 13: Android Discovery, Complete Installed Metadata and Local Slash Rules Summary

**Separate bounded discovery pages with complete installed slash metadata, version/query/session fences and local selection revalidation.**

## Performance

- **Duration:** ~18 min
- **Tasks:** 2/2 completed
- **Files modified:** 10 unique owned paths (1 created, 9 modified)

## Accomplishments

- Added `GET api/v1/bots/discover` with normalized `q`, bounded `limit` 1–50 and nullable cursor; added `BotPageDto`, verified page bounds (<=50 items, unique UUIDs, base64url cursor <=512, no-progress rejection) and `DiscoveryCallback`.
- Extended `BotDto` additively with `kind`/`enabled`/`metadataVersion`, kept the legacy source-compatible constructor, validated immutable copies and added immutable `withInstalled` copies.
- Kept `ConversationBotsDto` wire shape unchanged while verifying complete installed metadata (unique IDs/usernames, max 32 installed, built-in profiles retained) and added UUID lookup/installed helpers.
- Hardened `RetrofitBotRepository` with a typed, terminal-clearing cancellation gate for query/page calls, discovery input validation, page verification and typed failure mapping with no raw server message exposure.
- Kept `BotsViewModel` confirmed complete installed state separate from discovery query/items/cursor/loading/errors; added query reset, stale query/page/session/generation invalidation, UUID merge, load-more retry on exact cursor, no-progress rejection and bounded 300ms debounce/explicit submit.
- Added owner metadata change and lifecycle resume refetch seams that coalesce to at most one refresh, plus per-bot metadata version fencing that rejects older GET/lower-version responses.
- Added `selectCommand`/`insertSelected`/`currentCommandCandidate` and `SlashCommandRules.currentCandidate`/`revalidate`/`insertIfCurrent` to revalidate latest UUID/install/enabled/command metadata at selection and insertion while preserving arguments and mention/reply draft context; never sends or enables.
- Added 39 focused JVM tests across `BotsViewModelTest` (27) and `SlashCommandRulesTest` (12), covering discovery separation, 50-item page with 32 installed metadata, debounce coalescing, stale query/page/session/save callbacks, UUID merge/load-more retry, lower-version rejection, owner/resume refetch, install completeness, stale selections, repository route/verification/cancellation and local revalidation.

## Task Commits

Each task was committed atomically on owned paths only:

1. **Task 1: Add separate verified discovery contracts** - `570334678` (feat)
2. **Task 2: Fence discovery state and revalidate local slash rules** - `76e443c07` (feat)

_`03-13-SUMMARY.md` is committed separately with `docs(03-13): complete ... summary`. No STATE.md, ROADMAP.md, REQUIREMENTS.md, other plans or unrelated dirty baseline files were staged or committed._

## Files Created/Modified

- `android/app/src/main/java/com/nexachat/feature/bot/BotApi.java` - Separate discover route plus legacy catalog/conversation routes.
- `android/app/src/main/java/com/nexachat/feature/bot/BotDto.java` - Additive verified kind/enabled/metadataVersion and immutable copies.
- `android/app/src/main/java/com/nexachat/feature/bot/BotPageDto.java` - Verified bounded page and cursor.
- `android/app/src/main/java/com/nexachat/feature/bot/ConversationBotsDto.java` - Complete installed metadata validation and UUID helpers.
- `android/app/src/main/java/com/nexachat/feature/bot/BotRepository.java` - Separate discovery callback/call boundary.
- `android/app/src/main/java/com/nexachat/feature/bot/RetrofitBotRepository.java` - Verified discovery route, typed errors and cancellation cleanup.
- `android/app/src/main/java/com/nexachat/feature/bot/BotsViewModel.java` - Separate installed/discovery state, fences, metadata versions, refetch hooks and selection revalidation.
- `android/app/src/main/java/com/nexachat/feature/bot/SlashCommandRules.java` - Local enabled/install filtering, latest candidate revalidation and insertion rules.
- `android/app/src/test/java/com/nexachat/feature/bot/BotsViewModelTest.java` - 27 discovery/fence/selection/repository tests.
- `android/app/src/test/java/com/nexachat/feature/bot/SlashCommandRulesTest.java` - 12 local metadata/argument/mention/revalidation tests.

## Verification and Gate Evidence

Evidence root: `C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-13-01a29cc3`.

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 gate (attempt 1, passing) | `android/gradlew.bat -p android :app:compileDebugJavaWithJavac --console=plain` | PASS exit 0; BUILD SUCCESSFUL | `task1-gate-attempt1-command.txt`, `task1-gate-attempt1.log`, `task1-gate-attempt1-exit.txt` |
| Task 1 diff check | Owned Task 1 paths | PASS exit 0 | `task1-diff-check.txt` |
| Task 2 gate (attempt 1, failed test, preserved) | `android/gradlew.bat -p android :app:testDebugUnitTest --tests 'com.nexachat.feature.bot.BotsViewModelTest' --tests 'com.nexachat.feature.bot.SlashCommandRulesTest' :app:compileDebugJavaWithJavac --console=plain` | FAIL exit 1; 38 tests, 1 failure (`staleSelectionRejectedAfterUnavailableOrCommandRemoval` fixture had bot uninstalled) | `task2-gate-attempt1-command.txt`, `task2-gate-attempt1.log`, `task2-gate-attempt1-exit.txt`, `task2-gate-attempt1-BotsViewModelTest.xml`, `task2-gate-attempt1-SlashCommandRulesTest.xml`, `task2-gate-attempt1-report.html` |
| Task 2 gate (attempt 2, passing) | Same focused Task 2 gate | PASS exit 0; BUILD SUCCESSFUL; 38 tests (26 + 12), 0 failures, 0 errors, 0 skipped | `task2-gate-attempt2-command.txt`, `task2-gate-attempt2.log`, `task2-gate-attempt2-exit.txt`, `task2-gate-attempt2-BotsViewModelTest.xml`, `task2-gate-attempt2-SlashCommandRulesTest.xml`, `task2-gate-attempt2-report.html` |
| Task 2 gate (attempt 3, passing after added stale-save test) | Same focused Task 2 gate | PASS exit 0; BUILD SUCCESSFUL; 39 tests (27 + 12), 0 failures, 0 errors, 0 skipped | `task2-gate-attempt3-command.txt`, `task2-gate-attempt3.log`, `task2-gate-attempt3-exit.txt`, `task2-gate-attempt3-BotsViewModelTest.xml`, `task2-gate-attempt3-SlashCommandRulesTest.xml`, `task2-gate-attempt3-report.html` |
| Task 2 diff check | Owned Task 2 paths (staged check passed before commit) | PASS exit 0 | `task2-diff-check.txt` |

Passing focused coverage: `BotsViewModelTest` (27 tests), `SlashCommandRulesTest` (12 tests). No broader suite expansion was run. Tests need no backend DB/device.

## Decisions Made

- Keep legacy `/api/v1/bots` array and `ConversationBotsDto` wire fields compatible; discovery is a separate `/api/v1/bots/discover` contract with its own callback and verification.
- Treat `BotDto` legacy constructor projections as built-in metadata v1 while requiring additive kind/enabled/metadataVersion on verified network copies.
- Bind discovery pages to normalized query and cursor state with separate request generation; query draft changes reset items/cursor and cancel in-flight discovery without issuing network requests.
- Merge discovery pages by stable UUID while preserving order, overlay confirmed installed status by UUID, and keep confirmed installed state authoritative over discovery pages.
- Reject complete conversation responses containing any lower per-bot metadata version than already confirmed; owner metadata notifications and resume triggers coalesce to at most one refresh.
- Selection carries a generation fence and is revalidated against latest confirmed identity/install/enabled/commands at insertion; insertion never mutates conversation state or sends/enables anything.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Test correctness] Task 2 selection fixture used an uninstalled bot**
- **Found during:** Task 2 gate attempt 1
- **Issue:** `staleSelectionRejectedAfterUnavailableOrCommandRemoval` started from `loaded()`, whose fixture bot was uninstalled, so suggestions were correctly empty and `get(0)` threw.
- **Fix:** Initialized the test with an installed confirmed bot before selecting; product behavior was already correct.
- **Files modified:** `android/app/src/test/java/com/nexachat/feature/bot/BotsViewModelTest.java`
- **Verification:** Task 2 gate attempts 2 and 3 pass.
- **Committed in:** `76e443c07` (Task 2)

---

**Total deviations:** 1 auto-fixed test setup issue. No architectural change. No files outside the plan's `files_modified` list were added or modified.

## Issues Encountered

- Task 2 gate attempt 1 failed one test setup assertion and was preserved separately; attempt 2 passed 38 tests, attempt 3 passed 39 tests after adding stale-save/discovery coverage.
- No page-file/DOS memory error, no skipped tests, no weakened gates and no recovery run required.

## Threat/Security Evidence

- **T-03-13-1 (Spoofing, stale scope) - mitigated:** `BotsViewModelTest.discoveryQueryResetCursorAndStaleQueryOrPageCallbacksIgnored`, `discoverySessionChangeAndClearCancelAndFenceCallbacks`, `ownerMetadataChangeAndResumeRefetchOnceAndLowerVersionCannotUndo`, `staleSaveAndDiscoveryCallbacksCannotUndoRefreshedMetadata`, existing `oldConversationCallbacks`, `newSessionClearsData...` and `queuedSuccess...` prove query/cursor/session/generation fences and cancellation even when cancellation is ignored.
- **T-03-13-2 (Tampering, metadata/insertion) - mitigated:** `BotsViewModelTest.staleSelectionCannotInsertAndMetadataChangePreservesDraft`, `staleSelectionRejectedAfterUnavailableOrCommandRemoval`, `installResponseIsCompleteAndMergesDiscoveryRowsByUuid`, `SlashCommandRulesTest.suggestionsIncludeInstalledMetadataBeyondFirstFiftyBots`, `disabledAndUninstalledBotsAreNeverSuggestedOrRevalidated`, `revalidationUsesLatestIdentityInstallAndCommands` and `insertIfCurrentPreservesArgumentsMentionsAndIneligibility` prove latest complete installed metadata and selection/insertion revalidation without auto-send/enable.
- **T-03-13-3 (Denial of service, requests) - mitigated:** `discoveryDebounceCoalescesAndExplicitSubmitFetchesOnce` proves no per-keystroke network and 300ms coalescing; `discoveryPageIsSeparateFromCompleteInstalledSuggestionsBeyondFirstPage` proves local slash keystroke traffic; `BotPageDto` verification and `RetrofitBotRepository` reject >50 items, malformed/oversized cursors, invalid limits/queries and repeated cursors; `retrofitDiscoveryRouteParsesVerifiedMetadataAndLegacyCatalog` and `retrofitDiscoveryCancellationSuppressesLateCallbacks` cover route/verification/typed errors/cancellation.
- **T-03-13-SC (Tampering, packages) - accepted:** No new dependency installed; existing Gradle/Retrofit/OkHttp/Moshi/MockWebServer/JUnit stack used.
- **Preservation:** Unrelated dirty baseline files (`.env.example`, `.planning/config.json`, `README.vi.md`, Android E2EE sources/tests, EN/VI strings, `docker-compose.yml`, docs files, recovery sentinel) were not modified, staged or committed. No worktree, branch switch, deployment, push or real messages occurred.
- **Pending acceptance:** Phase 2 device UAT and Phase 3 device/runtime acceptance remain pending; this plan validated JVM source/state/protocol gates only.

## User Setup Required

None - no external service configuration or manual data change required.

## Next Phase Readiness

- Plans 03-14+ can consume the discovery contracts/ViewModel and local slash revalidation primitives; `MyBotsViewModel` metadata revision can be connected to `BotsViewModel.notifyOwnerMetadataChanged` and lifecycle resume to `onHostResume`/`onHostPause` during integration.
- Blocker/limit: device/emulator UAT, actual Android runtime discovery sheet/lifecycle binding and remaining Phase 3 UI/integration work remain pending and were not simulated as passed.

## Self-Check: PASSED

- Created/modified files verified on disk and in commits:
  - `android/app/src/main/java/com/nexachat/feature/bot/BotApi.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/BotDto.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/ConversationBotsDto.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/BotPageDto.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/BotRepository.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/RetrofitBotRepository.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/BotsViewModel.java` - FOUND
  - `android/app/src/main/java/com/nexachat/feature/bot/SlashCommandRules.java` - FOUND
  - `android/app/src/test/java/com/nexachat/feature/bot/BotsViewModelTest.java` - FOUND
  - `android/app/src/test/java/com/nexachat/feature/bot/SlashCommandRulesTest.java` - FOUND
- Commits verified in git history:
  - `570334678` - FOUND
  - `76e443c07` - FOUND
- Gates verified: Task 1 compile exit 0; Task 2 focused gate attempt 3 exit 0 with 39 tests/0 failures; `git diff --check` owned paths exit 0.
