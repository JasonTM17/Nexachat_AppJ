# Phase 2 — Final gates

Recorded 2026-12-22 on `codex/bots-slash-commands` after all four execution summaries.

## Final source and APK

- `62584975`: sheet heading, introduction, semantic colors, spacing, empty catalog, localized close label and confirmed scoped mutation announcement; both slash surfaces use `colorSurfaceContainer`.
- `abc491df`: selectively committed the Bots guide link. User E2EE strings and documentation changes remain unstaged.
- Independent latest code review is clean. The UI re-audit and goal verification report provide their own conclusions; this file records executable evidence.
- Java 23 and `ANDROID_HOME=D:\Android\Sdk`; final `:app:assembleDebug` completed successfully in 1m 13s after the last source/resource edits. APK: `android/app/build/outputs/apk/debug/app-debug.apk`, 50,971,645 bytes, built 2026-12-22 18:51:17 +07:00.
- Build logs: `%TEMP%/nexachat-bots-ui-contract-final.log` (36 tests plus APK) and `%TEMP%/nexachat-bots-ui-copy-final.log` (last localized close/empty copy and current APK).

## Current Android feature and prior-phase regression gate

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-23'
$env:ANDROID_HOME='D:\Android\Sdk'
android/gradlew.bat -p android :app:testDebugUnitTest `
  --tests 'com.nexachat.feature.bot.*' `
  --tests 'com.nexachat.feature.chat.ChatComposer*' `
  --tests 'com.nexachat.feature.chat.ChatMenuPolicyTest' `
  --tests 'com.nexachat.feature.ask.AskViewModelTest' `
  --tests 'com.nexachat.summary.SummaryViewModelTest' --console=plain
```

**BUILD SUCCESSFUL in 1m 12s; 77 tests, zero failures/errors/skips.**

| Suite | Tests | Scope |
|-------|------:|-------|
| BotsViewModelTest | 13 | Bots state/session/publication |
| SlashCommandRulesTest | 8 | Matching/insertion/mention offsets |
| ChatComposerEditPresentationTest | 2 | Existing composer integration |
| ChatComposerLayoutContractTest | 3 | Portrait/landscape contract |
| ChatMenuPolicyTest | 10 | Chat menu behavior |
| AskViewModelTest | 14 | Phase 1 regression |
| SummaryViewModelTest | 27 | Phase 1 regression |

XML: `android/app/build/test-results/testDebugUnitTest/TEST-*.xml`. Log: `%TEMP%/nexachat-bots-ai-android-regression-final.log`. The 36 feature tests repeat earlier passing gates and are counted once.

## Prior-phase backend regression gate

The normal final integration attempt already compiled current main/test sources and resources through V48, as recorded in `02-04-SUMMARY.md`. Main backend source/resources did not change afterward. This targeted regression gate reused those current compiled classes and the owned PostgreSQL 16.16 database; it did not repeat compilation or claim a new full Maven lifecycle pass.

From `server/`, set Java 23, `MAVEN_OPTS=-Xmx256m` and the owned `IT_DB_*` variables, then:

```powershell
mvn -B '-Dtest=AskServiceStampedeTest,SummaryCacheWinnerOptOutTest' `
  '-Dit.test=RagContextRaceIT' `
  '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' `
  '-DforkCount=1' '-DreuseForks=false' '-DfailIfNoTests=false' `
  surefire:test failsafe:integration-test failsafe:verify
```

**BUILD SUCCESS in 2m 21s; 26 tests, zero failures/errors/skips:** AskServiceStampedeTest 13, SummaryCacheWinnerOptOutTest 6, RagContextRaceIT 7. Reports: `server/target/{surefire-reports,failsafe-reports}`. Log: `%TEMP%/nexachat-bots-ai-regression-final.log`.

## Combined scoped evidence

Phase 2 earlier backend gates establish 137 distinct passing tests: command rules 7, dispatch 3, MessageService 33, broadcast 8, BotFlowIT 13, relationship suites 64, BotConcurrencyIT 4, transport idempotency 5. Plan summaries and backend review reports preserve their source/gate evidence. The final integration subset is 32 of these tests.

The executor/review records report **173 distinct Bots/chat tests** (137 backend + 36 Android), plus **67 current prior-phase AI regression tests** (26 backend + 41 Android), totaling **240**. The independent goal verifier confirmed original XML/log evidence for **176** (73 backend feature + 26 backend AI + 77 Android); original evidence for the additional 64 relationship tests is no longer present in the inspected task directories. Those 64 retain prior reported status and are not included in the independent total. Reruns are excluded; the entire repository suite is not claimed green.

## Fast repository gates

- API contract: 183 controller routes / 183 entries, zero missing/stale.
- EN/VI strings: PASS.
- Static Android accessibility: zero errors, seven preexisting warnings outside Bots after baseline suppression.
- Documentation: 79 relative links across guide/API/testing/index, zero broken links.
- `git diff --check`: PASS.
- GSD schema drift: `drift_detected=false`, `blocking=false`.
- GSD codebase drift: skipped with `no-structure-md`, nonblocking by workflow contract.

## Limits and recovery

- No connected Android device, emulator or AVD. Runtime keyboard/portrait/landscape/light/night/200%-font/TalkBack/DPAD and restored-sheet interaction checks remain pending; no screenshot or device certification is claimed.
- The earlier combined Maven verify attempt hit native-memory exhaustion starting its third Spring context. Documented bounded recovery passed the interrupted concurrency/transport suites; this final AI gate also passed within the same bounds.
- External bot webhooks/hosting/public Telegram Bot API remain outside the approved built-in scope. Forwarded/copied slash text resent as a new message is processed as a new command because forwarding-origin metadata does not exist.
- Review-fix code is integrated. Windows long-path cleanup failed; automatic approval review rejected recursive deletion twice with `blocked by policy`. The deregistered temporary directory and `gsd-reviewfix/02-73bf6fb4` recovery branch remain, tracked by the uncommitted recovery sentinel. No rejected deletion was retried through another mechanism.
- Final goal verification: `human_needed`, 11/12 truths, six roadmap criteria verified, no source/wiring blocker. Two device UAT groups are persisted in `02-UAT.md`; phase completion remains pending per `gsd-execute-phase`.
- Root verified the exact test-container ID/name and `codex.task=01a29cc3-bots` label, then removed only that container. Exact-name inspection confirms it is absent; unrelated services/worktrees remain.
- Baseline comparisons confirm all 11 preexisting user file changes are preserved: four full-content comparisons after removing only bot additions, plus seven unchanged user patch sections. The two preexisting untracked E2EE test/guide files remain uncommitted.
- Progress records distinguish all eight milestone plans executed from one of two phases verified; Phase 2 awaits device UAT. The recovery sentinel and temporary review-fix branch/directory remain outside feature commits.
