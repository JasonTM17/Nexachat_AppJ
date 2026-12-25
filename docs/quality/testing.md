# Testing

## UI regression checks

Record the Git revision, browser or device build, locale, theme, viewport, text
scale, and the fixture or test environment. Capture the failure before changing
the implementation. Keep the same conditions for the retest, including any
delayed response or interrupted action that triggered the bug.

| Surface | Cases to exercise | Test entry point |
| --- | --- | --- |
| Public site | Compare the download action on Android, iPhone/iPad and desktop. Supply metadata with both macOS architectures, a legacy installer, and an unavailable release response. In account deletion, simulate a delayed code request, a rejected code, rate limiting, and a confirmation timeout. Check both locales, accessible focus, retained input, and the need to confirm again when deletion is unresolved. | [Static site checks](../../site/check.py), [site behavior tests](../../tools/site-tests/package.json) |
| Social and Messenger | Check sign-in validation and recovery with different account inputs, Back from a thread with a retained draft, and late responses after leaving a view. From both Feed and Messenger, open and close Shorts, then follow a clip to its original post. Verify the resulting URL, visible view and keyboard focus. | [Site behavior tests](../../tools/site-tests/package.json), [Social browser suite](../../tools/e2e/social_suite/tier4_browser_e2e.py) |
| Admin | Submit invalid credentials with the keyboard in a disposable fixture. Check the error announcement and the next usable focus target. For layout changes, also exercise staff-only routes on a test deployment with a scoped account. | [Admin scripts](../../admin-web/package.json), [Admin Playwright configuration](../../admin-web/playwright.config.ts) |
| Android | Exercise the Shorts empty, missing and retry states and check the available gesture and accessibility directions. In a custom Inbox label, pull to refresh while membership changes, then check retained rows on a temporary failure and switching labels while the request is pending. Use the device journeys and signed-device release checks for physical camera, mic, rotation and upgrade evidence. | [Android Feed JVM tests](../../android/app/src/test/java/com/nexachat/feature/feed/), [Label JVM tests](../../android/app/src/test/java/com/nexachat/feature/label/), [device journeys](#device-journeys-emulator), [release checklist](../release/release-checklist.md) |

Use both Chromium and WebKit for web changes that affect focus, layout or
touch behavior. Include Vietnamese and English, light and dark themes, a desktop
viewport, and a narrow case at 320 CSS px with 200% text. Confirm input labels
and visible focus, and test that a menu or dialog returns focus when closed.

Check that the message describes what happened and that the next action is
available where the message appears. For a rejected attachment, keep the
draft, offer the choice to replace or remove the file, and test those actions
with the keyboard. For comment publication, distinguish a confirmed write, a
write whose status is unknown, and a failed read. Retry an unconfirmed submission
with the original request identifier. For Android contacts, change the lookup
while it is pending and reopen the dialog before a confirmed add completes.
Check that only the current result can be selected and the old add cannot
change the new dialog.

For Web Shorts, use a fixture with a long caption, delayed clip responses and
a video that fails once. Check that the last displayed title and frame stay
visible while the next clip loads. Swipe twice quickly, then close while a clip
is pending and confirm that the late result cannot change the view. At 200%
text in a short landscape viewport, scroll to the end of the caption, reach
Retry and dismiss the viewer with the keyboard. Confirm that focus returns to
the original control and that a larger landscape viewport retains the two
columns.
For Android, record width in dp and the applied font scale.

Run the relevant checks from the repository root:

```powershell
npm --prefix tools/site-tests test
python -B site/check.py
python -B tools/checks/check-markdown-links.py
```

Use throwaway fixture accounts or intercepted requests for deletion, password
reset, account linking and authenticated actions. Report fixture behavior,
live public smoke, authenticated end-to-end behavior and physical-device
evidence with their respective environments. When a production check is in
scope, verify the deployed revision or served bytes before citing the result.
Attach sanitized screenshots and the specific assertion or user action for each
defect to the audit report.

### Physical-device checks

Record each device model and OS, the app version and artifact SHA-256, the
browser version when applicable, and the test backend revision. Use disposable
test accounts and clips. Record the install and the in-app journeys separately.

| Journey | Actions and expected result | Evidence |
| --- | --- | --- |
| Android installation | Follow the signed-device release checklist. Update a phone that already has the current public version. Open the app, confirm the version, and verify the existing account and its conversations still load. | Version before and after the update, APK digest, and install/open result. [Release checklist](../release/release-checklist.md#4-production-release-sequence) |
| Android call | Complete a video call between two phones. Check fresh camera frames and intelligible audio in both directions, switch front and rear cameras, rotate one phone, and confirm both views recover after changing networks. Hang up on each end in separate calls. Repeat the call controls with TalkBack. | Device and network pair, permission choices, time to first fresh audio/video on each phone, recovery outcome, and TalkBack announcement and focus order. [Call architecture](../architecture/calls.md) |
| Android Shorts | Open a fixed clip set. Swipe forward, back, and in quick succession. Leave and reopen the viewer. Repeat on Wi-Fi and mobile data, including a clip that fails once and can be retried. The visible clip, audio, and navigation position stay in sync. Only the visible clip plays. | Clip set, start delays, stalls, dropped or repeated transitions, and UI frame measurements where available. Use the same phone, clips, and network profile when comparing two builds. |
| Android Inbox | Select a custom label. Change membership from a second session, pull to refresh, and confirm the rows and unread badge reflect that change. Repeat with a temporary connection loss, then switch labels while a refresh is in flight. | Visible rows for each label before and after refresh, error/retry state, and the label and rows left on screen when the pending refresh completes. |
| Android attachment recovery | Use a disposable conversation and a test server that rejects a staged upload with `FILE_TOO_LARGE` or `MIME_NOT_ALLOWED`. Reopen the conversation. Read the reason and open **Remove unsent file** with TalkBack. Cancel once, confirm once, and send a replacement file. Repeat with a temporary connection failure to exercise retry. | The rejected row survives reopening and cancellation. Confirmation removes only that unsent row. Verify the original file still opens and the replacement sends. |
| Android Ask and Summary | Return a 429 with a known wait from the test backend. Try the Ask keyboard Send action during the wait and check that the draft and keyboard stay in place. Reopen Summary with a valid cached result, then resume a stale Today result during a wait. | Retry is available after the wait and sends only on a deliberate action. Check the cache, dates, focus and TalkBack announcements before and after expiry. |
| iPhone Safari | Open the download page and tap **Mở NexaChat Web App**. Verify Social opens in the selected language. Exercise sign-in and recovery, Back from Messenger, and Shorts close with Safari text enlargement and VoiceOver. | iPhone model and iOS version, tap destination, observed focus and VoiceOver announcements, and screenshots for the language and text size tested. |

## Phase 3: BotFather and external bot delivery

Phase 3 adds the owner BotFather API, the isolated Bot API, authoritative
commands, exclusive polling/webhooks, encrypted webhook secrets and the Android
My Bots/conversation discovery flow. Plan 03-19 changes examples, docs and
configuration only; it adds no production code. Use JDK 23 with server target
21, the existing Maven/Gradle stack and the owned disposable PostgreSQL 16 test
instance on `127.0.0.1:55448` (`nexachat_test`/`nexachat`; never a production
database). Preserve Maven heap bounds: `MAVEN_OPTS='-Xmx1024m
-XX:ActiveProcessorCount=2'`, test fork
`-DargLine='-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2'`,
`-DforkCount=1 -DreuseForks=false`; split Spring context batches and avoid
stacking a third native-heavy context. Stop idle daemons on page-file/memory
errors and retry; never skip or weaken a test.

### Scoped commands

```bash
# Runnable examples (stdlib only; loopback/injected transports, no real bot)
python -m unittest discover -s tools/bot-examples -p test_bot_examples.py -v
python tools/bot-examples/polling_bot.py --help
python tools/bot-examples/webhook_bot.py --help

# Static contracts
python tools/checks/check-api-contract.py
python tools/checks/check-markdown-links.py
python tools/checks/check-android-strings.py
python tools/checks/check-botfather-ui-contract.py

# Android focused JVM + debug APK (Git Bash; run via cmd //c on Windows)
cmd //c "android\gradlew.bat -p android :app:testDebugUnitTest --tests com.nexachat.feature.bot.* --tests com.nexachat.feature.bot.owner.* :app:assembleDebug --console=plain"

# Server unit/integration gates (set IT_DB_URL/user/password to the owned test DB)
MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml \
  '-Dtest=BotCommandsTest,BotCommandRouterTest,BotPollingServiceTest,BotOwnerServiceTest,BotTokenSecurityTest,BotMessageDispatchTest' \
  '-Dit.test=BotOwnerFlowIT,BotDiscoveryIT,ExternalBotFlowIT,ExternalBotConcurrencyIT,ExternalBotAdmissionIT,ExternalBotLifecycleIT,BotWebhookControlIT,BotWebhookDeliveryIT,BotWebhookConcurrencyIT' \
  '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' \
  '-DforkCount=1' '-DreuseForks=false' verify
```

The examples cover every Bot API method/path/header/body, exact envelopes,
mode errors, invalid secrets, header/body bounds, returned-prefix terminal
gaps, unprocessed-row ACK blocking, lost response, restart replay, durable
webhook before 2xx, duplicate delivery, background worker dedup and
secret/token log redaction. Server tests cover current PostgreSQL races and
policy/lifecycle behavior (see
[botfather-external-bots.md](../architecture/botfather-external-bots.md)).
The server command above is the documented scoped suite; 03-19 did not rerun
the server ITs because it changes no server source (current preserved backend
reports remain under their `nexachat-botfather-03-01..18` evidence roots).
Android tests cover discovery/installed/slash state, owner token/secret
receipt/editor guards, repository/view-model scopes and owner/chat integration.

### Current evidence (2026-12-23)

Evidence root for 03-19:
`C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-19-01a29cc3`.
Raw commands, exit codes, logs and copied XML/APK metadata are stored per run.

| Gate | Result | Evidence |
|---|---|---|
| `tools/bot-examples` contract tests | PASS exit 0; 25 tests, 0 failures/errors/skips | `task1-unittest-command.txt`, `task1-unittest.log`, `task1-unittest-exit.txt` |
| `polling_bot.py --help`, `webhook_bot.py --help` | PASS exit 0 both | `task1-polling-help-*`, `task1-webhook-help-*` |
| `check-markdown-links.py` | PASS exit 0; 363 relative links in 180 Markdown files (final run) | `task2-markdown-links-final.log`, `task2-markdown-links-final-exit.txt` |
| `check-android-strings.py` | PASS exit 0; no issues in `android/app/src/main/res` | `task2-android-strings-*` |
| `check-botfather-ui-contract.py` | PASS exit 0; 765 checks | `task2-botfather-ui-*` |
| Android focused JVM + debug APK | PASS exit 0; BUILD SUCCESSFUL in 32s; 13 XML reports, 145 tests, 0 failures/0 errors/0 skipped; APK 49,048,232 bytes, SHA-256 `6919ef36df1f4138e5a36aa08f3d7d398b0c9d9491f4bb0bb59ff061235e4175` (unchanged; Gradle reported packaging UP-TO-DATE) | `task2-gradle-command.txt`, `task2-gradle.log`, `task2-gradle-exit.txt`, `task2-gradle/` (XML + `apk-output-metadata.json`) |
| `check-api-contract.py` | PASS exit 0 (after root fix `f27f16e68` added `TRACE` to `DOC_ROUTE`): checked 267 controller routes against 267 contract entries, 0 missing, 0 stale. The earlier BLOCKED exit 1 (9 TRACE routes) and exact fix are preserved in `task2-api-contract-*`. | `task2-api-contract-command.txt`, `task2-api-contract.log`, `task2-api-contract-exit.txt` |

Android passing classes (13): `BotsViewModelTest` 27,
`SlashCommandRulesTest` 12, `BotCommandsEditorRulesTest` 9,
`BotOwnerIntegrationTest` 4, `BotOwnerUiActionsTest` 13, `BotTokenReceiptTest`
10, `FreshTokenEventTest` 4, `MyBotsRepositoryTest` 15, `MyBotsViewModelTest`
22, `TokenClipboardGuardTest` 8, `TokenWindowGuardTest` 9,
`WebhookSecretDraftTest` 6, `WebhookSecretEditorGuardTest` 6 = 145 tests.
The debug APK is `D:/@University/Nexachat_AppJ/android/app/build/outputs/apk/debug/app-debug.apk`.

### Failure and recovery history

- **03-19 development fix (not counted as coverage):** the first local
  `unittest` development run failed with 18 teardown errors because SQLite
  connections were not explicitly closed and held temp files on Windows. The
  examples now close every connection in a context manager; the recorded final
  gate passed 25 tests. The pre-evidence failed run was not preserved as a gate.
- **03-19 API contract blocker (preserved):** see the table above; the failure
  log is saved separately and not counted as a pass.
- **Prior server/Android recovery (preserved under earlier roots):** 03-18
  admission IT attempt 1 failed on a fixture username not ending in `bot` plus
  metadata-version expectation; 03-18 Gradle attempt 1 failed test compilation
  because `MyBotsViewModel.loadMore()` returns void; 03-17 Gradle attempts
  included a wrong CLI resolution and `Discovery.hasNextCursor()` compile fix;
  earlier plans recorded their own failed attempts separately. Those failures
  were fixed in tests/fixtures only and are not counted as extra coverage or as
  passed gates.
- No fork JVM crash, page-file/Gradle memory error, skipped/weakened test or
  package-manager install occurred in 03-19.

### Pending runtime/device limits

Both `02-UAT.md` groups remain **pending**, not passed. No device/emulator/AVD
is available in this workspace. The following Phase 3 device flows are also
pending runtime acceptance and are not certified by source checks, JVM tests or
the debug APK:

- EN/VI and light/night appearance, portrait and landscape layout;
- IME/keyboard placement, 200% font scale and long/Unicode message text;
- TalkBack/DPAD focus, selection, announcements and touch-target behavior;
- state restoration across rotation/process death, session switching and
  backgrounding;
- token receipt/clipboard 120s cleanup, window/secret-editor background
  scrubbing and no-restore/no-log behavior on a device;
- real backend flows: owner create/rotate/reconcile, discovery/installed
  metadata refresh, poll and webhook delivery, block/E2EE/unavailable states.

No screenshots, certification, deployment, push, PR or real messages were
produced. Device acceptance must remain pending until a real device/emulator
run records results; do not treat this document or the APK as a device pass or
claim a future code review passed.

## Bots + Slash Commands

The feature uses synthetic users and the disposable PostgreSQL integration-test
setup below. Set `IT_DB_URL`, `IT_DB_USER` and `IT_DB_PASSWORD` to a private test
database: feature fixtures truncate user data. Use Java 21+ and the installed
Android SDK; no bot provider or external webhook is needed.

```powershell
$env:MAVEN_OPTS = '-Xmx256m'
mvn -B -f server/pom.xml `
  '-Dtest=BotCommandsTest,BotMessageDispatchTest' `
  '-Dit.test=BotFlowIT,BotConcurrencyIT,MessageTransportIdempotencyIT' `
  '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' `
  '-DforkCount=1' '-DreuseForks=false' `
  '-DfailIfNoTests=false' verify

android\gradlew.bat -p android :app:testDebugUnitTest `
  --tests 'com.nexachat.feature.bot.*' `
  --tests 'com.nexachat.feature.chat.ChatComposer*' `
  --tests 'com.nexachat.feature.chat.ChatMenuPolicyTest' :app:assembleDebug

python tools/checks/check-api-contract.py
python tools/checks/check-android-strings.py
python tools/checks/check-android-a11y.py
```

`BotFlowIT` covers exact API/role/E2EE/block behavior, concealed peer blocks,
credential-free identities, human-roster exclusion, durable reply history and
read watermarks. `BotConcurrencyIT` observes actual PostgreSQL blocking to verify
mixed REST/STOMP retry, both send/uninstall commit orders and rollback recovery.
The transport tests invoke the real REST dispatcher and STOMP handler; they do
not claim a WebSocket wire session. `BotsViewModelTest` deliberately delivers late
and queued fake callbacks; `SlashCommandRulesTest` checks qualified insertion,
Unicode arguments and actual mention-range adaptation.

The debug APK is `android/app/build/outputs/apk/debug/app-debug.apk`. JVM/build and
source evidence do not establish device light/night appearance, keyboard placement,
orientation/large-text behavior, TalkBack/DPAD or restored-sheet clicks. Those
checks remain unverified when no device/emulator is available. See the
[feature guide](../architecture/bots-slash-commands.md) and GSD plan summaries in
`.planning/phases/02-bots-slash-commands/` for implementation and gate evidence.

## Server tests

Server tests need JDK 21 or newer, Maven, and a reachable PostgreSQL instance.
Create a private, disposable database first, then point `IT_DB_URL` at it:

```powershell
psql -h localhost -p 5433 -U nexachat -d postgres -c 'CREATE DATABASE nexachat_test OWNER nexachat;'
$env:IT_DB_URL = 'jdbc:postgresql://localhost:5433/nexachat_test'
$env:IT_DB_USER = 'nexachat'
$env:IT_DB_PASSWORD = '<local database password>'
mvn -q -f server/pom.xml verify
```

`IT_DB_URL` must include the base database name. The test role also needs
permission to create and drop databases on the same PostgreSQL server: migration
tests and `PollFlowTest` create uniquely named scratch databases and remove them
when their test scope ends. The base database is used by the other integration
suites and can be reused for consecutive runs.

`mvn test` runs unit tests and the real-PostgreSQL `PollFlowTest`. `mvn verify`
also runs the `*IT` suites through Maven Failsafe. Maven test forks load their
fixed server settings from `src/test/resources/hermetic-test.properties`; the
`it` profile records the same defaults in `application-it.yml`. FCM is disabled,
RAG uses the lexical provider with blank API keys, and summary LLM providers are
disabled, regardless of exported developer environment values. Only `IT_DB_URL`,
`IT_DB_USER`, and `IT_DB_PASSWORD` select the test database connection.

For concurrent full-suite runs on one PostgreSQL server, create a different
private base database for each run and give each run its own `IT_DB_URL`. The
scratch databases used by migration and poll tests remain unique within and
across runs. If both Maven processes use this checkout, also pass a different
`-Dnexachat.test.build-directory=target/<run-name>` to each command so their
compiled classes and reports stay separate.

### RAG and Summary evaluation

Run the lexical RAG benchmark and representative development slice with the
offline Summary gold set. The fixtures use synthetic conversations. Provider
transport tests use loopback HTTP servers and record outbound attempts.

```powershell
mvn -o -B -f server/pom.xml '-Dtest=RagBenchmarkEvaluationTest,RagRepresentativeSliceEvaluationTest,GoldSetEvaluationTest' test
```

Record the commit, profile, manifest hashes and the positive and negative
denominators. Track supported answers, citation validity and whether an
unanswerable question reaches the simulated provider. Use the separate RAG
holdout gate once for the frozen candidate, and keep its fixture and thresholds
unchanged. For quality on a deployed provider, run a separate environment check
with synthetic input and record the provider, model, elapsed time and fallback
behavior. [RAG evaluation runner](../../tools/rag-eval/README.md).

For provider policy changes, use a loopback fixture to change requester consent
or an included author's conversation opt-out after the first response. Assert
which requests the fixture actually receives during retry and fallback. Include a
policy check that uses up the request budget and a real transport timeout, then
compare their provider-failure counters. For changes to Summary extraction,
include messages with similar wording and different dates, amounts or room
numbers. Verify that selected statements retain their original citations.

### Public feed, streak and summary-scope tests

Server suites for the three features live next to their packages. The `*Test`
classes are pure unit tests and need no database; the `*IT` classes extend
`FeatureItSupport` and need the PostgreSQL setup above.

| Area | Unit (`mvn test`) | Integration (`mvn verify`, Failsafe `*IT`) |
| --- | --- | --- |
| Public feed | `server/src/test/java/com/nexachat/feed/service/FeedServiceTest.java`, `FeedCursorTest.java` | `FeedFlowIT`, `FeedAdminFlowIT` (moderation and audit rows), `FeedRetentionIT` (purge job) |
| Streaks | `server/src/test/java/com/nexachat/streak/support/StreakRulesTest.java`, `StreakServiceTest.java` | `StreakFlowIT` |
| Summary scope | `server/src/test/java/com/nexachat/summary/support/SummaryPeriodsTest.java`, `SummaryRequestTest.java`, `SummaryServiceTest.java` | `SummaryScopeApiIT`, `SummaryApiIT` |

```powershell
# Unit tests only, no database
mvn -q -f server/pom.xml test -Dtest='StreakRulesTest,StreakServiceTest,FeedServiceTest,FeedCursorTest,SummaryPeriodsTest,SummaryRequestTest,SummaryServiceTest'

# Integration tests (IT_DB_URL, IT_DB_USER, IT_DB_PASSWORD set as above);
# -Dit.test selects the Failsafe classes, -Dtest keeps Surefire to the listed unit classes
mvn -q -f server/pom.xml verify -Dtest='FeedServiceTest' -Dsurefire.failIfNoSpecifiedTests=false `
  -Dit.test='FeedFlowIT,FeedAdminFlowIT,FeedRetentionIT,StreakFlowIT,SummaryScopeApiIT,SummaryApiIT'
```

Android JVM tests for the same features are under
`android/app/src/test/java/com/nexachat/feature/feed/`,
`android/app/src/test/java/com/nexachat/feature/streak/` and
`android/app/src/test/java/com/nexachat/summary/` (scope, header text and
citation chips also in `feature/summary/`):

```bash
cd android && ./gradlew :app:testDirectDebugUnitTest \
  --tests 'com.nexachat.feature.feed.*' \
  --tests 'com.nexachat.feature.streak.*' \
  --tests 'com.nexachat.summary.*' \
  --tests 'com.nexachat.feature.summary.*'
```

Use `:app:testPlayDebugUnitTest` for the Play flavor; both flavors compile the
same shared unit tests.

The admin console `/feed` moderation page is covered by
`admin-web/tests/unit/feed.test.tsx` (Vitest):

```bash
cd admin-web && npm ci && npm test
```

These suites use fakes and a local PostgreSQL; they do not prove the feed on a
deployed backend, the streak reminder push through real FCM, or a device run.

### Sync cursor rollback drill (opt-in)

`SyncCursorRollbackIT` is skipped in ordinary `mvn verify` runs. Enable it only
when rehearsing sync v2 forward recovery on a disposable PostgreSQL server:

```powershell
$env:NEXACHAT_ROLLBACK_DRILL = '1'
$env:V31_SERVER_JAR = '<path to frozen V31 server jar>'
$env:V31_SOURCE_SHA = '9216773920fc59684564170eebde13b33ca7fbc1'
```

With `NEXACHAT_ROLLBACK_DRILL=1`, a missing or invalid `V31_SERVER_JAR` or
`V31_SOURCE_SHA` still fails the test (fail-closed). Contract
context lives in [docs/architecture/api-contract.md](../architecture/api-contract.md) (sync v2 rollback section).

## Firebase rules tests

The optional Firebase Realtime Database candidate has an offline rules contract
matrix. It needs Node.js 20 or newer and Java 21; the first run installs npm
dependencies and downloads the pinned database emulator JAR, and later runs
need no network or Google credentials. The suite uses the fixed demo project
`demo-nexachat-presence`, the database emulator on `127.0.0.1:19007` and the
emulator hub on `127.0.0.1:19008`.

```bash
cd tools/firebase-rules
npm ci
npm test
```

A failed assertion makes `firebase emulators:exec` exit non-zero. The isolated
CI job `firebase-rules` runs the same command. Scope, data model and the
residual trust boundaries are documented in
[docs/architecture/firebase-realtime.md](../architecture/firebase-realtime.md).

## Live end-to-end scripts

These Python runners (and their thin shell wrappers) are the supported live E2E
evidence against a running backend. They hit real HTTP and, where noted, STOMP
WebSocket endpoints (`docs/architecture/api-contract.md`, `docs/architecture/websocket-protocol.md`).

| Script | Role |
| --- | --- |
| `tools/e2e/smoke_api.py` | REST smoke: auth, send/history, edit/delete, search, settings |
| `tools/e2e/stomp_e2e.py` | STOMP message lifecycle, presence, rate limits |
| `tools/e2e/p0/p0_live.py` | P0 receipts, delta sync, idempotency, FCM token, auth envelopes |
| `tools/e2e/new_features/features_live.py` | Archive, polls, reminders, labels, pins, invite links, recall |
| `tools/e2e/final/final_live.py` | Disposable-stack invite, retention, recall cache checks |
| `tools/e2e/final/final_extended.py` | Extended STOMP/REST matrix on the `nexachat_e2e_grok2` stack |
| `tools/e2e/summary/summary_e2e.py` | AI summary API against a live backend |
| `tools/e2e/calls/call_e2e.py` | Call signaling journey |
| `tools/e2e/journeys/run_journeys.py` | Sequential runner for the `journeys/*_e2e.py` journey suites (feed moderation, AI privacy, groups privacy, admin/streaks) |

`tools/e2e/final/final_live.py` covers the checks that need a disposable stack:
parallel joins at `maxUses`, revoke during a join, approval limits, recall
purging the ask cache, and a spoofed `X-Forwarded-For` that must not reset the
per-IP invite preview bucket (a `429 RATE_LIMITED` has to appear within 80
requests; Bucket4j refills greedily, so the first 60 need not all succeed).
The opt-in retention seed/observe phases use the same stack.
`tools/e2e/final/final_extended.py` adds
idempotent send, recall/edit cache invalidation, STOMP receipt and removed-member
handling, labels/pin/mute/archive isolation, mentions, reminders, polls, a
500-message delta gap, 20-client fan-out, and an app-container restart. The
extended script needs `websocket-client`; both scripts need Docker and a DB
container whose name starts with `nexachat_e2e_grok2` (the scripts refuse the
demo containers).

Pass the stack coordinates with `--base-url`, `--db-container`, `--db-user` and
`--db-name`; `final_extended.py` also takes `--app-container` for the
`MockFcmGateway` push counts and `--only` for a subset of scenarios. See
`python tools/e2e/final/<script>.py --help` for the required environment,
including the literal `FCM_ENABLED=false`, retention settings and admin phone.

## Device journeys (emulator)

`tools/e2e/device/stable_journeys.py` drives the debug APK on a reserved
emulator (`--serial emulator-5554` only; it refuses other serials and any
production base URL) and writes per-attempt evidence — screenshots, UI trees,
logcat, REST/STOMP transcripts — to an `--evidence-dir` outside the repo.
Rows the harness can drive today (capability disposition from
`python tools/e2e/device/stable_journeys.py --list`; the `--dstack` mail
rows follow the table):

| Row | Asserts |
| --- | --- |
| `auth-login` | Seeded sign-in reaches the inbox |
| `chat-send-receive` | Device send renders; peer sees it via REST/STOMP |
| `chat-interactions` | Long-press sheet interactions verified on device + peer REST/STOMP: react, reply, edit, recall, forward, read receipt |
| `calls-injected-notification` | Dead-process injected `CALL_INVITE` surfaces the heads-up notification (API 34+ cannot full-screen or launch the call activity in background) and declines through the real `CallForegroundService` path; no phantom server call-history row |
| `injected-notifications` | Injected `NEW_MESSAGE`/`REMINDER` posts shade notifications without leaking the payload body |
| `summary-ask` | Local summary + Ask sheet: citation chip jump, EXTRACTIVE answer quoting a seeded fact, sources chip lands on the cited message, peer CACHE replay, ai-opt-out contextOmitted round-trip |
| `archive-preferences` | Media/files/links tabs + paging + sender filter; archive undo snackbar; mute/pin/label/seen/presence flags caller-only, peer-clean, survive pull-to-refresh |
| `groups-contacts` | Contacts list = GET /contacts; UI group create/rename/add/remove; invite link + on-device approval queue; deep-link return; revoke; leave; banned member denied |
| `labels-lifecycle` | Label create/assign/filter/unfilter/delete via UI = REST; rotation + force-stop keep exactly one dialog surface; reopen refetches (#181); runtime chips must be clickable |
| `polls-reminders` | Group board Polls + Reminders tabs: poll create/vote/change/close agree with peer REST (`version`, `voterCount`, `myOptionIds`, `/polls/changes` monotonic, closed-poll vote refused); reminder create/edit/delete agree with REST; `reminder_clock` pulls the persisted one-off due under the real scheduler and the board drops it; a near-term `remindAt` PATCH lets the production sweep fire a DAILY row whose next occurrence shows on the board. Needs `NEXACHAT_E2E_REMINDER_DB` when the stack's database is not `nexachat` |
| `offline-sync` | Cuts wifi/data, queues two texts + a 👍 through the real UI, survives force-stop offline, then flushes exactly once per `clientMessageId` (REST + optional `docker exec` DB count via `NEXACHAT_E2E_DB_CONTAINER`/`NEXACHAT_E2E_DB_NAME`, default `nexachat-db-1`/`nexachat`). Seeds 105 disposable groups so the paged inbox walk reaches the deepest-seeded row `sj-os-<tag>-001`, proving >100 conversations sit in Room, then reconciles 30 edits + 30 recalls + a marker in the second 100-watermark `POST /api/v1/sync` batch across a cold restart (OkHttp logcat lines prove the multi-batch fan-out). Ends with a real profile sign-out/login A→B→A: B cannot see the An/Chi-only fixture and A's inbox reconverges. Room itself is not queried — `nexachat.db` is SQLCipher and the device image has no `sqlite3`, so local truth is asserted through the UI render |
| `accessibility-sweep` | Walks the `CRITICAL_SCREENS` inventory (inbox, direct chat, group chat, archive, settings, labels, contacts) under every EN/VI × light/dark × 100%/200% variant, runs the `a11y_oracle` checks on each dumped UI tree (a screenshot-only cell is never a pass; oracle-less cells report `BLOCKED_CAPABILITY`), and restores locale, night mode, font scale, TalkBack and animator state in `finally` |

Blocked rows and their missing drivers: `media` (reusable picker/media
fixture and byte-hash oracle, in progress), `calls-signaling` (a maintained
call UI driver), `room-13-14-upgrade` and `v111-rc-upgrade` (the RC build —
the Android database is Room schema v24 now, so the verified v1.1.0/v1.1.1
fixtures are not an upgrade pair), and `auth-session-lifecycle`, whose REST
token lifecycle and barrier-tunnel paused-frame check run while its
register-UI and password-change-UI scenarios lack drivers (REST slice in
progress). `--list` prints the static gap for the first four; the auth row
reports its undriven scenarios at run time.

Board state on `emulator-5554` (2026-11-21): `auth-login`,
`chat-send-receive`, `chat-interactions`, `offline-sync`,
`injected-notifications`, `archive-preferences` and `labels-lifecycle` are
`PASS` (offline-sync is the full journey); `account-deletion` is wired
through `--dstack`, its in-app UI slice gated on the disposable stack owning
the app's compile-time port; `accessibility-sweep` has no clean pass yet —
its first campaign was invalidated by three harness bugs whose fixes wait on
the `fix/a11y-sweep-tok-callable` merge while the recapture runs; and
`polls-reminders` classifies `reminder_clock` failures via typed errors
(#248) with no clean board pass recorded in this refresh.

2026-11-21 follow-up on `offline-sync`: five consecutive runs reached the
final assertion and failed identically —
`FAIL_PRODUCT: the reconciled tail edit was not rendered`. Root cause was
traced to the harness, not the product: after the 95-message recall burst
the seeded DM's inbox row can render `This message was deleted` as its
title (the documented transient where a row title shows last-message
content), which the exact-match row lookup never accepted, so the wait
loop never re-tapped into the chat. The same loop also only scanned the
rendered inbox viewport — the DM can sit >100 seeded groups deep after the
post-restart re-sort. Both gaps were fixed in #285 (tombstone aliases at
the reopen sites + bounded inbox sweep); a clean board pass on the patched
harness is pending — the day's remaining runs were consumed by
uiautomator-daemon wedges on the emulator (`FAIL_HARNESS_OR_ENVIRONMENT`,
cleared by `pkill -f uiautomator`), so the row's PASS above still refers
to the earlier full-journey pass, not a post-#285 verification.

API 36 notes: runtime
notification permission must be granted after each `pm clear`, `cmd
notification cancel` no longer exists (cleanup goes through the DUMP-gated
debug receiver), and `am broadcast` arrives with an unattributed sender uid.

`--dstack` wires the mail rows to a disposable backend provisioned by
`tools/e2e/disposable_stack.py`: `otp-forgot-password` runs its full
request/wrong/expired/reused/resend flow to PASS on the private stack (OTP
expiry is proven by rewinding `expires_at` in the disposable database), and
`account-deletion` additionally drives the in-app UI slice (sign-in,
wrong-password refusal, OTP confirm, deleted-account cache, phone reuse on
device) when the stack owns the app's compile-time port — run the row alone
with the shared local server stopped so the pinned stack can serve the app.
Otherwise the row still proves the REST/OTP deletion and reports the explicit
gap; the peer's UI render of the tombstoned author stays unproven on a single
device. Without `--dstack` both rows refuse before Mailpit or a database is
touched.

## Local development with Mailpit (Email OTP & Account Deletion)

For testing recovery-email verification (`PUT /api/v1/users/me/email` +
`POST /api/v1/users/me/email/verify`), password reset
(`POST /api/v1/auth/password-reset/request` + `/confirm`), and self-service
account deletion (`POST /api/v1/account-deletion/request` + `/confirm`)
without external email service credentials, use [Mailpit](https://github.com/axllent/mailpit)
as a local SMTP sink:

```bash
# Run Mailpit in Docker (SMTP on 1025, web UI on 8025)
docker run -d --name mailpit -p 127.0.0.1:1025:1025 -p 127.0.0.1:8025:8025 axllent/mailpit:v1.35.1
```

In `.env` (or environment variables for Spring Boot):
```properties
NEXACHAT_MAIL_PROVIDER=smtp
MAIL_SMTP_HOST=localhost
MAIL_SMTP_PORT=1025
MAIL_SMTP_USERNAME=
MAIL_SMTP_PASSWORD=
MAIL_FROM=noreply@nexachat.io.vn
```

Open `http://localhost:8025` in your browser to view incoming 6-digit OTP codes and test
the verification and confirmation flows.

## Android testing & Release R8 verification

```bash
# JVM unit tests (JUnit 4, Mockito, XML parsing) for both distribution flavors
cd android && ./gradlew testDirectDebugUnitTest testPlayDebugUnitTest

# Lint check for both debug flavors
cd android && ./gradlew lintDirectDebug lintPlayDebug

# Build unsigned release APK to produce ProGuard/R8 mapping files
cd android && ./gradlew :app:assembleRelease -PskipSigning

# Verify R8 keep rules preserved reflection-dependent classes
python tools/checks/check-release-r8-mapping.py
```

`tools/checks/check-release-r8-mapping.py` inspects `mapping.txt` and `usage.txt` to verify
that ProGuard/R8 did not rename or remove reflection-dependent wire models
(Retrofit APIs, Moshi/Gson DTOs, Room DAOs/migrations, Google ID token credentials,
and WorkManager workers). See [docs/release/release-checklist.md](../release/release-checklist.md).

String parity:

```bash
python tools/checks/check-android-strings.py --self-test
python tools/checks/check-android-strings.py
```

The JVM suite, including `ContrastUnitTest`, checks resource XML and computed
contrast. It does not pass a device, TalkBack, 200% font, or light/dark
capture matrix. Saved HTML screenshots are references, not a native pass.
Release R8 mapping stays a separate command and is not implied by
`testDirectDebugUnitTest` or `testPlayDebugUnitTest`.

## Static site validation & JavaScript unit tests

```bash
# Node-free validation of site HTML, security headers, assetlinks, and ignoreCommand
python site/check.py

# Headless unit tests for site/delete-account.js (DOM shim + Node native test runner)
cd tools/site-tests && npm test
```

- `site/check.py`: Validates HTML formatting, Digital Asset Links (`.well-known/assetlinks.json`)
  SHA-256 fingerprint syntax, Vercel security headers (`vercel.json`), invite token parsing,
  and Vercel `ignoreCommand` execution logic.
- `tools/site-tests`: Runs 23 automated tests against `site/delete-account.js` covering
  form validation, OTP step transitions, rate-limit messages (429), error states, and URL
  parameter safety (ensuring phone and OTP credentials are never exposed in query strings).
  See [tools/site-tests/README.md](../../tools/site-tests/README.md).

## Markdown link verification

```bash
python tools/checks/check-markdown-links.py
```

Validates that all relative Markdown links in repository documentation resolve to real files
and anchors, preventing documentation drift.
