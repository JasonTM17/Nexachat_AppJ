---
phase: 03-botfather-and-external-bot-delivery
plan: "09"
subsystem: bot-webhook-config-control
tags: [bots, webhook, aes-gcm, owner-api, bot-api, generation-fence, retain-drop, synthetic-dns]
requires:
  - phase: 03-botfather-and-external-bot-delivery
    plan: "08"
    provides: Validated public HTTPS destination policy, bounded delivery properties and synthetic DNS/HTTPS seams
  - phase: 03-botfather-and-external-bot-delivery
    plan: "07"
    provides: Durable bot delivery/update rows, exclusive poll leases, current credential/mode/generation checks
provides:
  - Stable AES-256-GCM encrypted webhook secret with 12-byte nonce, 128-bit tag and bot+keyVersion AAD
  - Shared current owner/Bot API webhook control service with fresh delivery-generation fences and retain/drop semantics
  - Owner PUT/DELETE webhook + GET delivery routes and Bot API setWebhook/deleteWebhook/getWebhookInfo POST methods
  - Real PostgreSQL/HTTP control IT proving encryption, isolation, token fences, exclusive polling, drop semantics, bounds and safe status
affects: [03-10, 03-15]
tech-stack:
  added: []
  patterns:
    - Webhook configuration validates canonical HTTPS/IDN hosts through the public destination policy on every change while performing no HTTP request
    - Owner secretAction semantics KEEP/REPLACE/CLEAR with first-configuration secret required; Bot API omitted secret means KEEP, provided valid secret replaces, empty URL deletes
    - Every configuration/delete mutation bumps authoritative bots.delivery_generation, clears poll leases, resets unacknowledged CLAIMED rows to READY and preserves ACKED/pending rows unless explicit dropPendingUpdates/drop_pending_updates is true
    - Synthetic policy DNS seam in the IT replaces only resolution; production destination/address validation continues to run
    - Missing encryption key fails webhook configuration with 503 BOT_WEBHOOK_KEY_MISSING while polling, replies and safe status stay usable
key-files:
  created:
    - server/src/test/java/com/nexachat/bot/BotWebhookControlIT.java
  modified:
    - server/src/main/java/com/nexachat/bot/delivery/WebhookSecretCipher.java
    - server/src/main/java/com/nexachat/bot/delivery/BotWebhookService.java
    - server/src/main/java/com/nexachat/bot/BotDeliveryRepository.java
    - server/src/main/java/com/nexachat/bot/BotOwnerController.java
    - server/src/main/java/com/nexachat/bot/BotApiController.java
    - server/src/main/java/com/nexachat/bot/dto/BotApiDtos.java
    - server/src/main/java/com/nexachat/bot/dto/BotOwnerDtos.java
key-decisions:
  - Keep the stable deployment key semantics with no random/JWT/plaintext fallback; missing key allows polling/replies while all webhook configuration returns 503 BOT_WEBHOOK_KEY_MISSING.
  - Enforce webhook control through one shared service under users -> bots -> bot_delivery locks, comparing the current credential/delivery generation and preserving ACKED rows unless an explicit drop flag is sent.
  - Reject non-owned/builtin/deleted bot ids with BOT_NOT_FOUND before key or DNS validation so owner isolation leaks neither key state nor lookup side effects.
  - Use the production WebhookDestinationPolicy with a synthetic DNS lookup bean in the IT rather than a policy mock or worker stub; configuration proves zero HTTP side effects.
  - Keep general owner/bot JSON bound at 64 KiB for all webhook configuration/source requests while preserving the distinct 512 KiB command-only bound.
requirements-completed: [BF-02, BF-05, BF-06, BF-09]
duration: ~62min
completed: 2026-12-23
---

# Phase 03 Plan 09: Encrypted Webhook Secrets and Owner/Bot API Configuration Summary

**AES-256-GCM webhook secrets and current owner/Bot API mode control backed by generation fences, retain/drop semantics and real PostgreSQL control IT evidence.**

## Performance

- **Duration:** ~62 min (resumed executor window; evidence root created 2026-12-23T08:22:23Z, final gate 2026-12-23T09:23:40Z)
- **Started:** 2026-12-23T08:22:23Z (approx.)
- **Completed:** 2026-12-23T09:23:52Z (2026-12-23 16:23:52 +07)
- **Tasks:** 2/2 completed
- **Files modified:** 12 unique owned paths referenced by the plan (Task 1: 4 committed files; Task 2: 6 committed files; BotUpdateRepository/BotTokenService/ApiErrorCode already supplied required behavior with no edit needed)

## Accomplishments

- Added `WebhookSecretCipher` using a stable 32-byte base64 key, fresh 12-byte nonce, 128-bit GCM tag and AAD binding `(botId, keyVersion)`; malformed supplied keys fail startup, missing keys fail closed and secrets/ciphertext are redacted from DTO/log output.
- Added `BotWebhookService` with owner and Bot API set/delete/info control, current principal/credential/owner checks, canonical public HTTPS destination validation, encrypted secret actions, generation bumps, lease fencing and explicit retain/drop behavior.
- Added owner `PUT/DELETE /api/v1/bots/me/{id}/webhook` and `GET /api/v1/bots/me/{id}/delivery`, plus Bot API `POST setWebhook/deleteWebhook/getWebhookInfo` with exact snake_case fields and POST-only method rejection.
- Extended `BotDeliveryRepository` with locked webhook config read/write SQL, generation bump, keep/clear/delete secret transitions and poll lease fencing.
- Added real `BotWebhookControlIT` (5 tests) using synthetic DNS policy resolution and real PostgreSQL: owner isolation, token rotate/revoke/delete fences, encrypted secret keep/replace/clear, Bot API empty-URL delete, exclusive poll invalidation, stale generation `finalCheck`, mode changes, explicit drop reasons and ACKED preservation, 64 KiB vs 512 KiB bounds, invalid destination reasons, safe status projection and missing-key 503 while poll/send still work.

## Task Commits

Each task was committed atomically on owned paths only:

1. **Task 1: AES-GCM/current config-generation repository** - `3f1e91b21` (feat)
2. **Task 2: Exact owner/Bot API control** - `8f94a511e` (feat)

_Note: `03-09-SUMMARY.md` is committed separately. No STATE.md, ROADMAP.md, REQUIREMENTS.md, other plans or unrelated dirty baseline files were staged or committed._

## Files Created/Modified

- `server/src/main/java/com/nexachat/bot/delivery/WebhookSecretCipher.java` - Stable AES-GCM secret encryption/decryption with key/AAD/nonce rules and redacted output (Task 1).
- `server/src/main/java/com/nexachat/bot/delivery/BotWebhookService.java` - Shared owner/Bot API webhook control, validation, locked secret actions, generation/lease fences and safe status projection (Task 1; ownership-first ordering and input `toString` redaction in Task 2).
- `server/src/main/java/com/nexachat/bot/BotDeliveryRepository.java` - Locked webhook config SQL, secret write/keep/clear, polling clear and generation bump (Task 1).
- `server/src/test/java/com/nexachat/bot/delivery/WebhookSecretCipherTest.java` - 6 crypto/key/AAD/corruption/redaction tests (Task 1).
- `server/src/main/java/com/nexachat/bot/BotOwnerController.java` - Owner PUT/DELETE webhook and GET delivery routes (Task 2).
- `server/src/main/java/com/nexachat/bot/BotApiController.java` - Bot API setWebhook/deleteWebhook/getWebhookInfo methods and method rejection paths (Task 2).
- `server/src/main/java/com/nexachat/bot/dto/BotApiDtos.java` - Snake_case setWebhook/deleteWebhook records with redacted `toString` (Task 2).
- `server/src/main/java/com/nexachat/bot/dto/BotOwnerDtos.java` - Owner WebhookRequest record with redacted `toString` (Task 2).
- `server/src/test/java/com/nexachat/bot/BotWebhookControlIT.java` - 5 real PostgreSQL/HTTP control and status tests with synthetic DNS policy seam (Task 2).

## Verification and Gate Evidence

Evidence root: `C:\Users\ADMIN\AppData\Local\Temp\nexachat-botfather-03-09-01a29cc3`.

IT target verification before SQL: `nexachat_test|nexachat|PostgreSQL 16.16 ...` saved in `task2-it-target-verification.txt` (owned container `127.0.0.1:55448`).

| Gate | Command / target | Result | Evidence |
|---|---|---|---|
| Task 1 gate (already completed, verified) | `MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=WebhookSecretCipherTest,BotPollingServiceTest' test` | PASS exit 0; 15 tests (9 + 6), 0 failures/errors/skips | `task1-gate-attempt1-command.txt`, `task1-gate-attempt1.log`, `task1-gate-attempt1-exit.txt`, `task1-gate-attempt1/` |
| Task 2 verify gate | `IT_DB_URL=jdbc:postgresql://127.0.0.1:55448/nexachat_test IT_DB_USER=nexachat IT_DB_PASSWORD=nexachat MAVEN_OPTS='-Xmx1024m -XX:ActiveProcessorCount=2' mvn -B -f server/pom.xml '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-Dtest=WebhookSecretCipherTest,BotPollingServiceTest' '-Dit.test=BotWebhookControlIT' verify` | PASS exit 0; surefire 15 tests (9 + 6) + failsafe 5 IT tests, 0 failures/errors/skips | `task2-gate-attempt1-command.txt`, `task2-gate-attempt1.log`, `task2-gate-attempt1-exit.txt`, `task2-gate-attempt1/` |
| Diff/ownership checks | `git diff --check` on exact owned paths; `git show --stat` task commits; `git status --porcelain -- server/` | PASS exit 0; only owned files committed; unrelated dirty baseline untouched | commit `8f94a511e` stats |

Distinct tested classes across Task 2 passing gate: `WebhookSecretCipherTest` (6), `BotPollingServiceTest` (9), `BotWebhookControlIT` (5) = 20 distinct tests. No broader suite expansion was run.

Gate history: Task 2 attempt 1 passed outright; no failed Task 2 attempts. Task 1 attempt 1 evidence preserved from the prior executor run (15 tests).

## Decisions Made

- Keep the destination policy fully public for production; the IT's synthetic DNS bean uses the package-private `WebhookDestinationPolicy(DnsLookup, int)` seam so only lookup answers are synthetic and URL/host/address validation remains real. No worker stub and no HTTP receiver were used.
- Check bot ownership before encryption-key or DNS validation on owner webhook configuration, so a non-owner/fixed builtin id gets 404 without learning key availability or triggering DNS lookups.
- Redact secret fields in both public request records and internal `OwnerWebhookInput`/`BotWebhookInput` `toString` implementations; errors only expose bounded validation codes/reasons.
- Reuse the existing safe error codes (`BOT_WEBHOOK_KEY_MISSING`, `BOT_WEBHOOK_ACTIVE`, `BOT_POLL_CONFLICT`, `BOT_DELIVERY_CHANGED`, `BOT_DELIVERY_CAPACITY`, `VALIDATION_FAILED` with `reason`); `ApiErrorCode.java` already contained all required codes, so no code enum edit was necessary.
- Keep webhook routes on the existing 64 KiB general body checks (`BotTokenAuthFilter` + controller bounded read) while `setMyCommands` retains its 512 KiB command-only budget; `BotWebhookControlIT` asserts both boundaries.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 2 - Security hardening] Owner ownership check moved ahead of key/DNS validation**
- **Found during:** Task 2 review of the resumed working tree
- **Issue:** `setOwnerWebhook` validated secretAction/URL/DNS/key before verifying that the owner owns an active EXTERNAL bot, allowing non-owners to distinguish 503 key state and trigger DNS lookups for a bot they do not own.
- **Fix:** Moved `requireOwnedBotExists(ownerId, botId)` ahead of secret/URL/key validation while keeping the locked bot recheck; `BotWebhookControlIT` asserts 404 BOT_NOT_FOUND and zero synthetic DNS lookups for other-owner, builtin and random bot ids.
- **Files modified:** `server/src/main/java/com/nexachat/bot/delivery/BotWebhookService.java`
- **Verification:** Task 2 gate attempt 1 passed (20 distinct tests).
- **Committed in:** `8f94a511e` (part of Task 2 commit)

**2. [Rule 2 - Information disclosure hardening] Internal webhook input records now redact secrets**
- **Found during:** Task 2 review of secret/log redaction requirements
- **Issue:** `OwnerWebhookInput` and `BotWebhookInput` auto-generated `toString()` could expose raw secret tokens if accidentally logged or captured.
- **Fix:** Added `toString()` overrides that emit `<redacted>` for supplied secrets, matching the public request DTOs.
- **Files modified:** `server/src/main/java/com/nexachat/bot/delivery/BotWebhookService.java`
- **Verification:** Task 2 gate attempt 1 passed; DTO/error/log redaction assertions pass.
- **Committed in:** `8f94a511e` (part of Task 2 commit)

**3. [Rule 3 - Plan file scope] Plan-listed files needing no change**
- **Found during:** Task 1/Task 2 completion review
- **Issue:** `BotUpdateRepository.java`, `BotTokenService.java` and `ApiErrorCode.java` are in the plan's `files_modified` list, but the required drop/reset/lease-fence methods and safe webhook error codes already existed and satisfied acceptance.
- **Fix:** Left them unchanged (no duplicate or speculative edits); Task 2 uses `BotWebhookService` + existing repository/token methods and existing error codes.
- **Files modified:** none for these three paths.
- **Verification:** Task 2 gate attempt 1 passed all control IT assertions.
- **Committed in:** n/a (no source change)

---

**Total deviations:** 3 (2 auto-fixed security/redaction issues, 1 scope note); no contract or behavior deviation from the plan. No new files outside the plan's `files_modified` list were added.

## Issues Encountered

- Resumed Task 2 had the four controller/DTO edits uncommitted and no `BotWebhookControlIT`; completed the IT and verified the uncommitted changes against the API spec before committing. The working tree's `WebhookSecretCipher`/`BotDeliveryRepository`/`BotWebhookService` from Task 1 were already committed at `3f1e91b21`; the only Task 1-adjacent Task 2 edit was the ownership-order/redaction hardening above.
- No fork JVM memory/page-file failures and no failed Task 2 gate attempts occurred.

## Threat/Security Evidence

- **T-03-09-1 (Information disclosure, secret/status) - mitigated:** `WebhookSecretCipherTest` proves stable 32-byte key, fresh 12-byte nonces, 128-bit tags, AAD binding botId+keyVersion, fail-closed wrong-key/corruption/missing-key and redacted output. `BotWebhookControlIT` proves raw secret never appears in owner/Bot API responses, error bodies, logs, DTO `toString()`, or the `bot_delivery` row; ciphertext decrypts back only for the owning bot/key; status exposes only safe error codes and real counts, never ciphertext or receiver bodies.
- **T-03-09-2 (Tampering, mode/gen) - mitigated:** Every configuration/delete through owner or Bot API bumps `bots.delivery_generation`, clears poll leases and resets unacknowledged `CLAIMED` updates to `READY`; `BotWebhookControlIT` proves stale `finalCheck` calls fail with `BOT_WEBHOOK_ACTIVE` in webhook mode and `BOT_DELIVERY_CHANGED` after returning to polling, `ACKED` rows survive, and pending rows are dropped only with explicit owner `dropPendingUpdates=true` or Bot API `drop_pending_updates=true` (with `webhook_config`/`webhook_deleted` reasons).
- **T-03-09-3 (Spoofing/Elevation, control) - mitigated:** `BotWebhookControlIT` proves cross-owner 404 isolation, builtin/deleted/random bot rejection, human JWT vs bot token chain separation, old token rejection after rotate, revoked/deleted token rejection, and missing-key 503 while polling/replies continue to work. Destination validation rejects HTTP, localhost and unresolvable hosts with bounded safe reasons; configuration performs no HTTP side effect (no status/attempt rows written, synthetic DNS only).
- **T-03-09-SC (Tampering, packages) - accepted:** No new dependency was installed; `server/pom.xml` untouched in this plan.
- **Bounds:** `BotWebhookControlIT` asserts webhook/owner requests of exactly 64 KiB pass and 64 KiB+1 fail with 413 `PAYLOAD_TOO_LARGE` on both owner and Bot API surfaces, while command-only `setMyCommands` still accepts a 100,000-byte body.
- **Preservation:** Unrelated dirty baseline files (`.env.example`, `.planning/config.json`, `README.vi.md`, Android E2EE sources/tests, EN/VI strings, `docker-compose.yml`, `docs/README.md`, `docs/architecture/e2ee.md`, `docs/operations/e2ee-preview.vi.md`, `E2eeVerificationBoundaryTest.java`, recovery sentinel) were not modified, staged or committed. No worktree, branch switch, deployment, push, PR or real third-party webhook messages occurred.
- **Pending acceptance:** Phase 2 device UAT and Phase 3 device/runtime acceptance remain pending; durable webhook worker/retry/privacy races (03-10), real external receiver delivery/runtime behavior and Android management remain pending and were not simulated as passed.

## Self-Check: PASSED

- Created/modified files verified on disk:
  - `server/src/test/java/com/nexachat/bot/BotWebhookControlIT.java` — FOUND
  - `server/src/main/java/com/nexachat/bot/BotOwnerController.java` — FOUND
  - `server/src/main/java/com/nexachat/bot/BotApiController.java` — FOUND
  - `server/src/main/java/com/nexachat/bot/dto/BotOwnerDtos.java` — FOUND
  - `server/src/main/java/com/nexachat/bot/dto/BotApiDtos.java` — FOUND
  - `server/src/main/java/com/nexachat/bot/delivery/BotWebhookService.java` — FOUND
- Commits verified in git history:
  - `3f1e91b21` — FOUND
  - `8f94a511e` — FOUND
- Task 2 gate exit evidence: `task2-gate-attempt1-exit.txt` = `0`, log ends `BUILD SUCCESS`.
