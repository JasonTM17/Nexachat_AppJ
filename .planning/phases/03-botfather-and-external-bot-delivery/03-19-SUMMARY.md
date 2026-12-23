---
phase: 03-botfather-and-external-bot-delivery
plan: "19"
subsystem: examples-docs-current-evidence
tags: [bots, bot-api, polling, webhook, examples, documentation, configuration, evidence, python]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "18"
    provides: Integrated admission/lifecycle/owner-chat regressions and preserved backend evidence
  - phase: 03-botfather-and-external-bot-delivery
    plan: "17"
    provides: Conversation discovery/slash UI contract and current debug APK
provides:
  - Runnable stdlib-only Bot API client, durable polling example, authenticated durable webhook receiver and 25 offline contract tests
  - Complete BotFather/external bot guide, additive dynamic slash/discovery docs and exact API route/DTO/error inventory
  - Scoped testing commands, honest current evidence, failure/recovery history and pending device/02-UAT limits
affects: [phase-03-closeout, root-selective-staging]
tech-stack:
  added: []
  patterns:
    - Python 3.12 stdlib-only examples with injected transports/loopback synthetic tests and SQLite durable state (WAL + FULL sync)
    - Returned-prefix offset ACK with terminal-row numeric gaps and explicit unprocessed-row blocking
    - Persisted stable client UUID/payload/completion before send and before next poll; duplicate-safe webhook queue before 2xx
    - Constant-time webhook secret digest comparison, strict JSON/update validation and bounded headers/body
key-files:
  created:
    - tools/bot-examples/bot_client.py
    - tools/bot-examples/polling_bot.py
    - tools/bot-examples/webhook_bot.py
    - tools/bot-examples/test_bot_examples.py
    - tools/bot-examples/README.md
    - docs/architecture/botfather-external-bots.md
  modified:
    - docs/architecture/bots-slash-commands.md
    - docs/architecture/api-contract.md
    - docs/quality/testing.md
    - docs/README.md (shared dirty; additive line only; NOT staged/committed)
    - docker-compose.yml (shared dirty; additive line only; NOT staged/committed)
    - .env.example (shared dirty; NOT modified — blocked by Read(.env.*) deny rule; exact hunk below for root)
key-decisions:
  - Keep examples stdlib-only and self-contained; no package installs or production dependencies.
  - Use SQLite per-bot state keyed by bot id with persisted stable reply UUIDs, payload, completion and offset; never ACK past an unprocessed returned row.
  - Validate webhook secret with SHA-256 digest constant-time compare and commit the row before 2xx; keep the plain-HTTP receiver behind a public HTTPS reverse proxy with no private/TLS bypass.
  - Document TRACE routes in api-contract.md even though the existing check-api-contract.py DOC_ROUTE regex omits TRACE; all nine TRACE entries remain the only checker-reported missing routes.
  - Do not edit tools/checks/check-api-contract.py (outside plan files_modified); report the exact one-line checker fix and leave the failure preserved honestly.
  - Preserve shared dirty user edits; make only additive docs/README.md and docker-compose.yml edits and leave them unstaged for root selective staging.
requirements-completed: [BF-01, BF-02, BF-03, BF-04, BF-05, BF-06, BF-07, BF-08, BF-09]
duration: ~13min
completed: 2026-12-23
---

# Phase 03 Plan 19: Runnable Polling/Webhook Examples, Exact API/Configuration Docs and Current Evidence Summary

**Stdlib-only polling/webhook examples with 25 passing contract tests and complete BotFather/API/testing documentation; one pre-existing API-contract checker TRACE gap and the protected `.env.example` edit are reported for root handling.**

## Performance

- **Duration:** ~13 min (evidence root created 2026-12-23T11:53:50Z; final commit at 2026-12-23T12:06:59Z)
- **Completed:** 2026-12-23T12:06:59Z
- **Tasks:** 2/2 committed (Task 2 docs committed; one named gate blocked as described below)

## Accomplishments

- Added `tools/bot-examples/bot_client.py`: Python 3.12 stdlib-only bounded POST client for all nine Bot API methods, exact snake_case bodies/UUIDs/int64, single `X-NexaChat-Bot-Token` header (no Authorization/query), HTTPS enforcement except loopback development, redirect refusal, system TLS verification, 64 KiB general / 512 KiB command-only body bounds, response bound and safe typed errors with token redaction.
- Added `tools/bot-examples/polling_bot.py`: SQLite durable `bot_state`/`updates` (`WAL`, `synchronous=FULL`) with stable instance UUID, persisted payload/client UUID/reply/completion, returned-prefix `max(completed returned ID)+1` offset ACK allowing terminal TTL/DROPPED numeric gaps, blocking before an unprocessed returned row even when a later row completed, lost-response/restart idempotent replay, bounded reply and mode/rate-limit/fatal handling.
- Added `tools/bot-examples/webhook_bot.py`: exact-path POST receiver with duplicate-safe single-secret header digest constant-time check, Content-Type/Length/chunked/header/body bounds (64 KiB), strict JSON duplicate/unknown/UUID validation, durable SQLite commit before 200, 503 on store failure, duplicate delivery 200 without a second row, separate background worker with persisted stable reply UUID and idempotent retries, no secret/token/body logging, and no private/TLS bypass.
- Added `tools/bot-examples/test_bot_examples.py` (25 passing tests) covering all methods/envelopes/mode errors/invalid secret/oversize/restart/lost response/duplicate/worker/log redaction, and `tools/bot-examples/README.md` with runnable env/setup/state/mode/dedup/security/HTTPS reverse-proxy commands (blank credential values only).
- Added `docs/architecture/botfather-external-bots.md` with owner lifecycle (create/commands/token 409 reconcile/rotate/revoke/delete), legacy catalog/complete Installed/discover, both camelCase/snake_case DTO envelopes and error inventory, V49 schema/triggers/locks, canonical user→bots→C order with two-attempt dispatcher/internal REQUIRED fallback, ACK/source replay guards/no human read credit, returned-prefix gaps/lease/exclusive modes, patched HttpClient5 5.6.6/core5 5.4.4 and pinned public-HTTPS transport, AES-GCM stable key/re-encrypt maintenance, 512 KiB vs 64 KiB raw UTF-8 bounds, configuration reference and Android consumption.
- Extended `docs/architecture/bots-slash-commands.md` additively for dynamic registry/commands/discovery/installed metadata while preserving built-ins; updated `docs/architecture/api-contract.md` with exact routes/DTOs/errors/V49 and all TRACE entries; updated `docs/quality/testing.md` with scoped commands/current evidence/recovery/pending device/02-UAT limits.
- Made only additive edits to shared dirty `docs/README.md` (guide link) and `docker-compose.yml` (`NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY` injection); verified existing dirty E2EE lines untouched. `.env.example` could not be edited (see blocker).

## Task Commits

1. **Task 1: Durable polling/webhook examples/contract tests** — `450222723` (feat)
2. **Task 2: Exact docs/config/current evidence** — `08a1c78bd` (docs)

_`03-19-SUMMARY.md` is committed separately. Shared dirty `docs/README.md` and `docker-compose.yml` were intentionally NOT staged/committed; `.env.example` was untouched. No STATE.md, ROADMAP.md, REQUIREMENTS.md, other plans or unrelated dirty baseline files were staged, reverted or committed._

## Files Created/Modified

- `tools/bot-examples/bot_client.py` — bounded stdlib Bot API client.
- `tools/bot-examples/polling_bot.py` — SQLite durable returned-prefix polling example.
- `tools/bot-examples/webhook_bot.py` — authenticated durable webhook receiver + worker.
- `tools/bot-examples/test_bot_examples.py` — 25 offline contract tests.
- `tools/bot-examples/README.md` — runnable examples/security/state/mode documentation.
- `docs/architecture/botfather-external-bots.md` — complete BotFather/external bot guide.
- `docs/architecture/bots-slash-commands.md` — additive dynamic registry/discovery/commands usage.
- `docs/architecture/api-contract.md` — exact new owner/Bot API route/DTO/error inventory.
- `docs/quality/testing.md` — scoped commands, current evidence, recovery and pending limits.
- `docs/README.md` — additive link row (shared dirty, unstaged).
- `docker-compose.yml` — additive key env injection (shared dirty, unstaged).
- `.env.example` — required blank key row not applied (blocked; exact hunk below).

## Exact Shared Dirty-File Additions for Root Selective Staging

### `docs/README.md` (line 12, inserted after bots-slash-commands row)

```diff
@@ -9,6 +9,7 @@ quick start remain in [README.md](../README.md).
 |---|---|
 | [architecture/architecture.md](architecture/architecture.md) | Modular monolith layout, Flyway migrations, sync cursors, and sequence diagrams. |
 | [architecture/bots-slash-commands.md](architecture/bots-slash-commands.md) | Built-in bot usage, installation and slash commands, durable replies and extension constraints. |
+| [architecture/botfather-external-bots.md](architecture/botfather-external-bots.md) | Owner-managed external bots, one-time tokens, exact Bot API, polling/webhook delivery, locks and configuration. |
 | [architecture/api-contract.md](architecture/api-contract.md) | REST `/api/v1` route inventory, feature matrix, and migration history. |
```

The pre-existing dirty line `| [operations/e2ee-preview.vi.md](operations/e2ee-preview.vi.md) | ... |` remains untouched.

### `docker-compose.yml` (line 36, inserted after `NEXACHAT_REFRESH_REPLAY_KEY`)

```diff
@@ -33,6 +33,8 @@ services:
       DATABASE_PASSWORD: ${DATABASE_PASSWORD:?Set DATABASE_PASSWORD in .env}
       JWT_SECRET: ${JWT_SECRET:?Set JWT_SECRET in .env}
       NEXACHAT_REFRESH_REPLAY_KEY: ${NEXACHAT_REFRESH_REPLAY_KEY:-}
+      NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY: ${NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY:-}
       NEXACHAT_E2EE_V1_ACTIVATION_ENABLED: ${NEXACHAT_E2EE_V1_ACTIVATION_ENABLED:-false}
       STORAGE_ROOT: ${STORAGE_ROOT:-/app/data/uploads}
```

The pre-existing dirty `NEXACHAT_E2EE_V1_ACTIVATION_ENABLED` line remains untouched.

### `.env.example` (NOT modified — exact hunk for root to apply additively)

The session's permission settings contain `Read(.env.*)` deny; both Read and
Edit were rejected as covered by that deny rule, so the file is unchanged and
all existing user edits remain untouched. Apply this block at the end (after
`NEXACHAT_GOOGLE_NONCE_TTL_SECONDS=300`, or after any later user lines):

```diff
@@
 NEXACHAT_GOOGLE_NONCE_TTL_SECONDS=300
+
+# External bots webhook secret encryption key: base64 of exactly 32 random bytes.
+# Leave blank to keep polling/replies usable with webhook configuration fail-closed;
+# a supplied malformed key fails startup. Never commit a real key.
+NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY=
```

Blank value only; no real key is present anywhere.

## Verification and Gate Evidence

Evidence root: `C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-19-01a29cc3`.

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 contract tests | `python -m unittest discover -s tools/bot-examples -p test_bot_examples.py -v` | PASS exit 0; 25 tests, 0 failures/errors/skips | `task1-unittest-command.txt`, `task1-unittest.log`, `task1-unittest-exit.txt` |
| Task 1 polling `--help` | `python tools/bot-examples/polling_bot.py --help` | PASS exit 0 | `task1-polling-help-*` |
| Task 1 webhook `--help` | `python tools/bot-examples/webhook_bot.py --help` | PASS exit 0 | `task1-webhook-help-*` |
| API contract | `python tools/checks/check-api-contract.py` | **BLOCKED exit 1**; 267 controller routes vs 258 contract entries, 0 stale, 9 missing — all nine `TRACE /api/v1/bot-api/*`. Checker `DOC_ROUTE` regex accepts GET/POST/PUT/PATCH/DELETE/HEAD/OPTIONS only, while `BotApiController.rejectMethod` maps `RequestMethod.TRACE`; no doc line can match. All nine TRACE lines are documented. | `task2-api-contract-command.txt`, `task2-api-contract.log`, `task2-api-contract-exit.txt`, `task2-api-contract-final.log` |
| Markdown links (final) | `python tools/checks/check-markdown-links.py` | PASS exit 0; 363 relative links in 180 files | `task2-markdown-links-final.log`, `task2-markdown-links-final-exit.txt` |
| Android strings | `python tools/checks/check-android-strings.py` | PASS exit 0; no issues in `android/app/src/main/res` | `task2-android-strings-*` |
| BotFather UI contract | `python tools/checks/check-botfather-ui-contract.py` | PASS exit 0; 765 checks | `task2-botfather-ui-*` |
| Android scoped JVM + APK | `cmd //c "android\gradlew.bat -p android :app:testDebugUnitTest --tests com.nexachat.feature.bot.* --tests com.nexachat.feature.bot.owner.* :app:assembleDebug --console=plain"` | PASS exit 0; BUILD SUCCESSFUL in 32s; 13 XML reports, 145 tests, 0 failures/0 errors/0 skipped; APK 49,048,232 bytes, SHA-256 `6919ef36df1f4138e5a36aa08f3d7d398b0c9d9491f4bb0bb59ff061235e4175` (packaging UP-TO-DATE, unchanged from 03-17) | `task2-gradle-command.txt`, `task2-gradle.log`, `task2-gradle-exit.txt`, `task2-gradle/` (XML + `apk-output-metadata.json`) |
| Diff/whitespace | `git diff --check` (final), owned staged checks, shared dirty paths | PASS exit 0; no whitespace errors; shared additions verified additive | `final-git-diff-check.txt`, `task1-staged-diff-check.txt`, `task2-staged-diff-check.txt` |

Environment verified: Python 3.12.5; JDK 23 (`java version "23"`); `server/pom.xml` `java.version=21`; owned PostgreSQL 16 container `nexachat-botfather-03-pg` on `127.0.0.1:55448` (from 03-18 evidence; no new SQL run in 03-19). Server IT reports from 03-01..18 remain preserved under prior evidence roots; 03-19 changed no server source and did not rerun/inflate them. No device/emulator was available.

## Deviations from Plan

### Blocking/Out-of-Ownership Issues

**1. API contract checker cannot represent TRACE routes**
- **Found during:** Task 2 static gate
- **Issue:** `tools/checks/check-api-contract.py` extracts `RequestMethod.TRACE` from `BotApiController.rejectMethod` but its `DOC_ROUTE` regex omits `TRACE`. Therefore every contract document necessarily reports the nine `TRACE /api/v1/bot-api/*` routes as missing (exit 1). All other 258 routes match with 0 stale.
- **Disposition:** Did not edit `tools/checks/check-api-contract.py` because it is outside 03-19's `files_modified` and the mandatory ownership rule. Documented all nine TRACE routes in `api-contract.md` and preserved the failure evidence. Exact minimal fix for root/next plan:

```diff
@@
-    r"`?\b(GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS)\s+"
+    r"`?\b(GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS|TRACE)\s+"
```

**2. `.env.example` edit blocked by permission deny rule**
- **Found during:** Task 2 shared-file edit
- **Issue:** `Read(.env.*)` deny rule rejects both Read and Edit on `.env.example`; the file was not modified and existing user edits are intact.
- **Fix:** Exact blank-key hunk provided above for root selective application/staging.

**3. `check-api-contract.py` failure is preserved and not counted as pass**
- The gate result is reported honestly; no checker/test was weakened, skipped or modified.

**Total deviations:** 2 environment/ownership blockers (no source/test weakening; one pre-existing checker regex defect). No architectural change.

## Issues Encountered

- First local development `unittest` run failed with 18 teardown `PermissionError` errors on Windows because SQLite connections were not explicitly closed; examples now use a context manager that closes every connection. That pre-evidence run was not counted as a gate; the recorded final run passed 25 tests.
- API contract checker TRACE gap and `.env.example` deny rule are recorded above with exact evidence/proposed fixes.
- No fork JVM crash, page-file/Gradle memory error, skipped/weakened test or package-manager install occurred.

## Threat/Security Evidence

- **T-03-19-1 (Spoofing, example receiver) — mitigated:** `webhook_bot.py` requires exactly one `X-NexaChat-Bot-Api-Secret-Token`, bounds header length and compares SHA-256 digests with `hmac.compare_digest`; tests cover missing/wrong/same-length/oversize/duplicate/absent rows and store-failure 503 before 2xx.
- **T-03-19-2 (Tampering, example ACK/reply) — mitigated:** 25 tests cover returned-prefix gaps `[2,4]` with omitted 1/3, `[2 fail,4 done]` blocking ACK, completed-prefix `[2 done,4 fail]` advancing only to 3, lost response/restart stable UUID/payload, duplicate delivery/worker dedup and persisted completion/offset before next request.
- **T-03-19-3 (Information disclosure, examples/docs) — mitigated:** no real tokens/keys in examples/docs (blank env placeholders and blank `.env.example` hunk only); token/secret never logged or in repr/errors; client enforces HTTPS/non-redirect/TLS; webhook receiver has no private/TLS bypass; logs assert no secret/token.
- **T-03-19-4 (Repudiation, evidence) — mitigated:** commands, exits, logs, copied XML/APK metadata and raw failed/blocked outputs are saved per run under the 03-19 evidence root; earlier failed attempts/blockers are preserved separately and not counted as passes.
- **T-03-19-SC (Tampering, packages) — accepted:** no new dependency installed; Python stdlib only and existing project toolchain.
- **Preservation:** Unrelated dirty baseline (`.env.example`, `.planning/config.json`, `README.vi.md`, Android E2EE sources/tests, EN/VI strings, `docker-compose.yml`, `docs/README.md`, `docs/architecture/e2ee.md`, `docs/operations/e2ee-preview.vi.md`, `E2eeVerificationBoundaryTest.java`, recovery sentinel) was preserved; only additive rows were made in `docs/README.md` and `docker-compose.yml` and they remain unstaged. No worktree, branch switch, deployment, push, PR or real messages occurred.
- **Pending acceptance:** Device/emulator runtime acceptance remains pending: Phase 3 device flows (EN/VI light/night, portrait/landscape, IME/keyboard, 200% font, TalkBack/DPAD, state restoration, clipboard/background expiry, real backend flows) and both `02-UAT.md` groups remain pending. Source/JVM/APK checks do not certify device behavior and no future review is claimed passed.

## User Setup Required

- **Root resolution (completed):** the `check-api-contract.py` `DOC_ROUTE` regex now includes `TRACE` (commit `f27f16e68`); re-running `python tools/checks/check-api-contract.py` passes with `checked 267 controller routes against 267 contract entries: 0 missing, 0 stale` (exit 0).
- **Root resolution (completed):** only the new bot hunks were selectively staged and committed in `586ba75ae` (`docs/README.md` architecture guide row and `docker-compose.yml` `NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY` injection). The pre-existing user E2EE rows (`operations/e2ee-preview.vi.md`, `NEXACHAT_E2EE_V1_ACTIVATION_ENABLED`) remain unstaged and uncommitted.
- **Root resolution (blocked by permission):** `.env.example` could not be read or edited because the session permission settings deny the `.env.*` path. The exact blank-key hunk above remains unapplied for the user/coordinator to add; the key and behavior are documented in the owned architecture/testing docs.

## Next Phase Readiness

- Runnable examples and all owned docs are committed; examples/static/Android/APK/API-contract gates pass.
- Open limit: `.env.example` blank-key hunk is permission-blocked and not applied; pending device/`02-UAT.md` runtime acceptance was not simulated as passed.

## Self-Check: PASSED

- Created/modified owned files verified on disk:
  - `tools/bot-examples/bot_client.py` - FOUND
  - `tools/bot-examples/polling_bot.py` - FOUND
  - `tools/bot-examples/webhook_bot.py` - FOUND
  - `tools/bot-examples/test_bot_examples.py` - FOUND
  - `tools/bot-examples/README.md` - FOUND
  - `docs/architecture/botfather-external-bots.md` - FOUND
  - `docs/architecture/bots-slash-commands.md` - FOUND
  - `docs/architecture/api-contract.md` - FOUND
  - `docs/quality/testing.md` - FOUND
- Shared additive edits verified present and unstaged: `docs/README.md` line 12, `docker-compose.yml` line 36; `.env.example` unchanged due to deny rule with exact hunk reported.
- Commits verified in git history:
  - `450222723` - FOUND
  - `08a1c78bd` - FOUND
- Gates verified: Task 1 examples 25 tests PASS; both `--help` PASS; markdown links 363 PASS; Android strings PASS; BotFather UI 765 PASS; Android scoped 145 tests + APK PASS; final `git diff --check` PASS. API contract blocked at 9 TRACE routes due to checker regex omission; failure preserved and exact checker fix reported (not counted as pass).
