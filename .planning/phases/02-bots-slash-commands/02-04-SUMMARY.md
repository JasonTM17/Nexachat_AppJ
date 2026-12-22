---
phase: 02-bots-slash-commands
plan: "04"
subsystem: testing
tags: [bots, slash-commands, postgres, concurrency, android, documentation]
requires:
  - phase: 02-01
    provides: Built-in catalog, durable transactional replies and bot authorization boundaries
  - phase: 02-02
    provides: Confirmed Android bot state and session-safe slash insertion rules
  - phase: 02-03
    provides: Bots management/help sheet and chat composer integration
provides:
  - Actual PostgreSQL mixed-transport retry, uninstall ordering and rollback regressions
  - Exact built-in usage, four-route API and additive extension documentation
  - Final scoped backend evidence and root-checkout Android tests/debug APK after review fix
affects: [chat, bots, api, android, verification]
tech-stack:
  added: []
  patterns: [observed PostgreSQL blockers, after-commit event assertions, bounded isolated test forks]
key-files:
  created:
    - server/src/test/java/com/nexachat/bot/BotConcurrencyIT.java
    - docs/architecture/bots-slash-commands.md
  modified:
    - docs/architecture/api-contract.md
    - docs/quality/testing.md
    - docs/README.md
key-decisions:
  - Observe both transport attempts waiting on a held sender row before release, rather than relying only on a start barrier.
  - Preserve normal main/resource compilation evidence and recover only the interrupted/current test suites with bounded separate JVM forks.
  - Keep the already dirty documentation index unstaged for root feature-only staging.
  - Rebuild the root Android APK after the pending-state review fix, while retaining prior broader composer-test evidence.
patterns-established:
  - Real transaction-held locks and pg_blocking_pids determine send/uninstall commit order without sleep-based races.
  - Reply assertions cover deterministic client key, consecutive change revisions, inbox pointer and human read watermark.
requirements-completed: [BOT-01, BOT-02, BOT-03, BOT-04, BOT-05, BOT-06, BOT-07]
duration: approximately 35min of retained verification; preparation before host handoff not timed
completed: 2026-12-22
---

# Phase 2 Plan 4: Bot integration, concurrency and usage contract Summary

**Built-in bot commands now have observed PostgreSQL retry/removal/rollback evidence, exact usage and extension docs, and a verified root Android debug APK after the sheet status fix.**

## Performance

- Tasks: 2/2. Product files changed: five, including the additive root-owned documentation index link.
- Retained verification window: approximately 2026-12-22T11:03:12Z to 2026-12-22T11:38Z. Preparation began before a host context handoff; its exact start was not retained.
- No production source, dependency, migration or shared planning metadata was changed by this plan executor.

## Accomplishments

- Added four actual PostgreSQL tests. Mixed REST/STOMP duplicate sends are both observed waiting on the sender's parent row, then released to compete. Exactly one source/reply pair remains, with source-before-reply ordinary creation events and no new execution on a later retry.
- Both send/uninstall orders use transaction-held locks and bounded waits. An uninstall that commits first prevents a waiting command's reply; a send that commits first retains its durable reply, including subsequent replay after uninstall. Rollback after source/reply insertion publishes neither event, stores neither row nor inbox pointer, and a same-key retry recovers.
- Pair assertions verify the distinct stable bot sender, deterministic reply client key, source relation, increasing sequence, consecutive source/reply change versions, final conversation revision/inbox sequence, unchanged two-human DIRECT roster and human read watermark stopping at the source.
- Documented both bots, qualified/ambiguous/unknown routing, input and roll bounds, UTC time, copied/forwarded slash behavior, encrypted/block/role limitations, the four routes/DTOs, transaction/read/streak semantics, Android session fences and every V47/V48 identity constraint required by an additive extension.
- Added runnable scoped checks and explicit device limitations. Root owns independent final review, goal verification and shared progress updates.

## Task Commits

1. **Task 1: Verify actual transaction and lifecycle races** — `a92cddbd` (`test`). Only `BotConcurrencyIT.java` was committed.
2. **Task 2: Document usage, API and extension contract** — `99783e75` (`docs`). Commits the guide, API inventory and testing section.

Neither task commit deleted tracked files. `docs/README.md` remains deliberately unstaged: its bot guide link must be selectively committed by root while preserving the user's E2EE preview link.

## Verification

### Backend: normal compilation followed by bounded recovery

The normal gate used Java 23, the repository Maven configuration and the dedicated PostgreSQL 16.16 database at `jdbc:postgresql://127.0.0.1:55447/nexachat_gsd_bots`:

```powershell
mvn -B -f server/pom.xml `
  '-Dtest=BotCommandsTest,BotMessageDispatchTest' `
  '-Dit.test=BotFlowIT,BotConcurrencyIT,MessageTransportIdempotencyIT' `
  '-DfailIfNoTests=false' verify
```

- Normal main/resource processing compiled the current 752 main sources in the initial attempt, copied the current resources, and normally compiled all 421 test sources after correcting the new test accessor.
- The corrected normal attempt passed 10 unit tests, the original four concurrency tests and 13 flow tests. It then failed because the third Spring test context exhausted JVM native memory while starting `MessageTransportIdempotencyIT`. This combined `verify` invocation did **not** finish successfully; no test assertion failure occurred before the JVM crash.
- Flyway validated all 46 migrations in the regular test database at schema V48. The transport suite's isolated database also applied all 46 migrations through V48 using current copied resources.
- After strengthening only the concurrency test's overlap/key/revision assertions, root authorized compiling that one current test with the generated Maven test classpath. No main source or resource changed, and no second full compilation was needed.

Recovery generated `server/target/bots-test-classpath.txt` with `dependency:build-classpath`, then used `javac --release 21 -parameters` with `target/classes`, `target/test-classes` and that dependency classpath to compile the current `BotConcurrencyIT.java`. The targeted gate ran from `server/`:

```powershell
$env:MAVEN_OPTS = '-Xmx256m'
mvn -B '-Dit.test=BotConcurrencyIT,MessageTransportIdempotencyIT' `
  '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' `
  '-DforkCount=1' '-DreuseForks=false' '-DfailIfNoTests=false' `
  failsafe:integration-test failsafe:verify
```

**Recovery BUILD SUCCESS in 2m 33s: nine tests, zero failures/errors/skips.** Final scoped evidence contains **32 distinct passing backend tests** across the completed suite results; duplicated reruns are not counted:

| Suite | Passing | Evidence |
|---|---:|---|
| BotCommandsTest | 7 | Normal current-source unit gate |
| BotMessageDispatchTest | 3 | Normal current-source unit gate |
| BotFlowIT | 13 | Normal current-source PostgreSQL gate |
| BotConcurrencyIT | 4 | Final strengthened current-test bounded recovery |
| MessageTransportIdempotencyIT | 5 | Bounded recovery, real REST dispatcher/STOMP handler |

These transport tests do not claim a live WebSocket wire session. Final reports are under `server/target/{surefire-reports,failsafe-reports}`. The normal attempt's XML and JVM native-memory crash/replay logs were preserved in `%TEMP%/nexachat-bots-final-normal-evidence-01a29cc3`; command logs are `%TEMP%/nexachat-bots-final-{verify,recovery}.log`. Generated classpath and build artifacts remain in ignored output directories.

Broader prior backend and relationship evidence is recorded in [02-01-SUMMARY.md](02-01-SUMMARY.md) and root's backend review records. Already-covered role, membership, encryption, block privacy, credential/roster and source-eligibility cases were not duplicated unnecessarily. The existing private bot writer's lack of human streak credit was also checked in source; the new pair tests independently assert human read behavior.

### Android: final root checkout after review fix

Root integrated `da5da350`, which distinguishes pending bot changes from missing admin permission. After the backend JVM exited, the final root-checkout command used Java 23 and `ANDROID_HOME=D:\Android\Sdk`:

```powershell
android/gradlew.bat -p android :app:testDebugUnitTest `
  --tests 'com.nexachat.feature.bot.*' :app:assembleDebug --console=plain
```

**BUILD SUCCESSFUL in 1m 22s; 21 tests, zero failures/errors/skips:** `BotsViewModelTest` 13 and `SlashCommandRulesTest` eight. Current main Java/Hilt and APK packaging ran with the integrated sheet fix. The usable root APK is `android/app/build/outputs/apk/debug/app-debug.apk`, 50,970,677 bytes, built 2026-12-22 at 18:36:51 +07:00.

The earlier 36-test feature/composer/menu gate and APK evidence remain in [02-03-SUMMARY.md](02-03-SUMMARY.md); unaffected composer/menu suites were not rerun. The state/session and real mention-range coverage is detailed in [02-02-SUMMARY.md](02-02-SUMMARY.md).

### Repository checks

- `check-api-contract.py`: 183 controller routes versus 183 contract entries; zero missing/stale.
- `check-android-strings.py`: PASS, no resource issues.
- `check-android-a11y.py`: zero errors; seven preexisting warnings outside Bots remain after baseline suppression.
- `check-markdown-links.py` over the guide, API contract, testing doc and documentation index: 79 relative links, zero broken links.
- `git diff --check` passed for changed documents. Current concurrency source compiled and its four tests passed before commit.

## Requirement Evidence

| Requirement | Evidence |
|---|---|
| BOT-01 | Authenticated catalog/metadata flow test; Android DTO/state and Bots sheet in plans 01–03 |
| BOT-02 | Idempotent installation/removal, current role/member/E2EE/block cases; both PostgreSQL uninstall schedules |
| BOT-03 | Seven pure command tests; qualified/ambiguous routing and bounded useful commands; slash rules and exact guide |
| BOT-04 | Durable attributed flow history; stable key/revisions/inbox/read assertions; mixed REST/STOMP and rollback tests |
| BOT-05 | Final 21 Android state/slash tests and root APK; prior 36-test UI/composer/menu evidence |
| BOT-06 | Flow authorization/privacy/identity cases, command/source exclusions, four real-DB schedules and session/queued callback regressions |
| BOT-07 | Root's bot-only EN/VI resource commit `0cd408be`; usage/API/extension/testing docs and this summary; final independent review/verification is root-owned |

This evidence table does not modify shared requirement completion status; root performs the final phase gate and metadata update.

## Decisions Made

- Use observed database blockers to prove both duplicate attempts actually overlap and to select installation commit order.
- Preserve normal current-main/current-resource evidence, then recover the interrupted suites with separate bounded forks and compile only the changed test, as directed by root.
- Keep the documentation index link available for root's selective staging rather than committing preexisting user edits.
- Run the final root APK build after the review fix; use prior broader composer evidence for unchanged code.

## Deviations from Plan

1. **Test-only TDD adjustment:** Task 1 carries `tdd="true"`, but production behavior already existed and was verified before this plan. This task adds regression evidence only, with no behavior-adding production source. An artificial failing RED/implementation cycle was not created. Existing implementation RED/GREEN evidence remains in prior plan summaries; phase `tdd_mode` is false.
2. **[Rule 3 - Blocking] Corrected the test result accessor:** The first compile used `.id()` on `MessageService.SendResult`; the actual API is `.message().id()`. Corrected this test-only accessor and asserted REST success as 200/201 for the competing duplicate send. The corrected normal compilation and final current-test gate passed. Commit: `a92cddbd`.
3. **[Rule 3 - Blocking] Recovered constrained-host native memory failure:** The normal combined gate exhausted JVM native memory starting its third Spring context. Root directed bounded separate forks, one-file current-test compilation and a targeted rerun. Nine recovery tests passed, including the previously interrupted transport suite. The documented command now includes these memory/fork bounds. No production configuration or dependency changed.

No architecture changes, package installation or authentication gate was required.

## Files Created/Modified

- `BotConcurrencyIT.java`: real PostgreSQL retry, commit-order, event, revision and rollback assertions.
- `docs/architecture/bots-slash-commands.md`: user flow, exact catalog/API, persistence/privacy/lifecycle and additive extension guide.
- `docs/architecture/api-contract.md`: feature row, V47/V48 inventory and four exact routes/DTOs.
- `docs/quality/testing.md`: bounded scoped commands, evidence semantics and device limits.
- `docs/README.md`: additive bot guide index link; deliberately uncommitted for root selective staging.

## Limits and Next Phase Readiness

- No connected device/emulator/AVD was available. Light/night appearance, runtime portrait/landscape and keyboard behavior, 200% text, TalkBack/DPAD and restored-sheet/enable/disable/help interaction remain unverified on a device. No screenshot/runtime interaction claim is made.
- Copied/forwarded plain slash text resent as a new message is a new command because the existing API has no forwarding-origin metadata. This limitation is documented; no unsupported exclusion is claimed.
- External webhooks, hosted third-party handlers and a public Telegram-compatible Bot API are deliberately outside the approved built-in feature scope.
- No unfinished product stubs were found in this plan's changes. Initial empty test recorder collections are populated by real after-commit events.
- No new endpoint, authentication mechanism, file-access surface or schema trust boundary was introduced by these test/documentation changes beyond the plan's existing database and documentation boundaries.
- User E2EE, environment, Docker, README.vi, strings and operations-document edits were preserved. Shared STATE/ROADMAP/REQUIREMENTS and review artifacts remain root-owned. Root also owns cleanup of the dedicated PostgreSQL container.
- All plan-owned committed files and the final root APK are ready for root's independent review and goal verification. The bot documentation index link still needs root feature-only staging.

## Self-Check: PASSED

All five declared product files, this summary and the final root APK exist. Both task commits (`a92cddbd`, `99783e75`), the integrated Android review fix (`da5da350`) and bot-only localization commit (`0cd408be`) exist in git. Final reports establish 32 distinct passing backend tests across the completed normal/recovery suite results and 21 passing root Android tests; duplicate reruns are excluded. Neither task commit deleted tracked files. Owned tests and three documentation files are committed; the documentation index is intentionally left to root. No shared planning state or user changes were staged.
