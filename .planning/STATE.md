---
gsd_state_version: 1.0
milestone: v1.0
milestone_name: milestone
status: verifying
stopped_at: Completed 03-19-PLAN.md
last_updated: "2026-12-23T12:13:47.370Z"
last_activity: 2026-12-22 -- Phase 03 execution started
progress:
  total_phases: 3
  completed_phases: 1
  total_plans: 30
  completed_plans: 28
  percent: 33
---

# Project State

## Project Reference

See: .planning/PROJECT.md (updated 2026-12-22)

**Core value:** Correct current-query results from conversation-grounded AI under concurrency.
**Current focus:** Phase 03 — botfather-and-external-bot-delivery

## Current Position

Phase: 03 (botfather-and-external-bot-delivery) — VERIFYING
Plan: 19 of 19
Status: Independent verification human_needed — 12/13 truths; 4 UAT items pending in 03-UAT.md
Last activity: 2026-12-23 -- Phase 03 plans 03-01..03-19 executed with focused gates; verification human_needed

Plan execution: Phase 3 19/19 plans complete with focused gates (debug APK assembled; examples/docs verified).
Phase acceptance: Phase 1 verified; Phase 2 UAT pending; Phase 3 awaiting verification and device runtime UAT.

## Accumulated Context

### Decisions

- Preserve existing APIs/frameworks and fix evidenced query races.
- Bind RAG work/cache to admission, consent, transactional source revision and expiry; followers use a bounded interruptible deadline.
- Hold requester then conversation shared locks through sensitive JSON selection; perform HTTP I/O after transaction release.
- Bind external Summary work/cache to immutable complete exclusions and current consent.
- Fence Android Summary cache and UI publication with session/cache epochs and current-query generations.
- Use synthetic fake providers, queued executors and disposable databases for reproducible evidence.
- Deliver helper_bot and dice_bot with installed-only plain/qualified slash commands and useful guidance.
- Keep Phase 2 built-in bots credential-free and outside human membership; persist deterministic source/reply pairs through the normal chat transaction/events.
- Preserve caller-block visibility without disclosing peer blocks through Bots APIs.
- Use confirmed conversation/session state for Android management, suggestions and insertion; selection never auto-sends.
- Phase 3 explicitly adds owner registration/tokens, command configuration and external webhook/polling/replies; full Telegram wire compatibility and hosted third-party execution are not assumed.
- Phase 3 plans use persistent HUMAN/BOT identity, one-time hash-only credentials, compatible legacy catalog plus separate paginated discovery and complete installed metadata.
- Phase 3 source/update/reply authority uses sorted user parents → bot rows → conversation, commit-ordered per-bot IDs, current source capability guards and bounded proxied retries preserving internal REQUIRED transactions.
- Phase 3 webhook planning selects HttpClient5 5.6.6 / Core5 5.4.4 after read-only advisory disposition, pinned public HTTPS and stable encrypted secrets; compile/runtime validation remains future work.
- Phase 3 native owner UI uses nonreplaying token events and explicit secret-editor/window/clipboard lifecycle guards; command replacement alone permits 512KiB raw UTF8 JSON and 100 Unicode rows.
- [Phase 03]: Isolate /api/v1/bot-api on an @Order(1) chain accepting only X-NexaChat-Bot-Token, re-checking current digest/generation/owner state per request.
- [Phase 03]: Validate strict JSON constraints in a tree pass before DTO binding so depth/string/trailing violations report VALIDATION_FAILED ahead of unknown-field UNSUPPORTED_FIELD.
- [Phase 03]: Bind owner keyset cursor timestamps as OffsetDateTime UTC timestamptz because PostgreSQL JDBC cannot infer a type for java.time.Instant.
- [Phase 03]: Keep the legacy /api/v1/bots array shape while adding query-bound keyset /api/v1/bots/discover and complete installed metadata; cursor drift maps to 400 VALIDATION_FAILED.
- [Phase 03]: Authoritative slash routing resolves builtin/external/SYSTEM notice/none from current commands; ambiguity is deterministic and never fans out or impersonates.
- [Phase 03]: Source admission holds sorted HUMAN/bot/conversation locks through atomic message+update commits; restricted Bot API/STOMP replies revalidate current token/owner/installation/block/E2EE/revision before dedup.
- [Phase 03]: REST/STOMP sends go through a bounded two-attempt proxied dispatcher so a source race rolls back and retries without nested self-proxy or REQUIRES_NEW privilege.
- [Phase 03]: getUpdates acknowledges only explicit offsets with monotonic bounds, leases are exclusive per bot via generation-fenced claims, and sendMessage/commands reuse current token/owner/source capability guards.
- [Phase 03]: Webhook delivery pins all-answer public DNS resolution to the original host TLS identity with bounded per-attempt HTTP resources; httpclient5 5.6.6 / httpcore5 5.4.4 coordinated versions resolved.
- [Phase 03]: Webhook secrets use AES-GCM with a stable env key and bot+key-version AAD; owner trim/UUID gating precedes DNS/key checks and every mode/generation change fences leases while preserving pending unless explicitly dropped.
- [Phase 03]: Webhook workers claim one oldest update per bot under a generation-fenced lease, re-run current privacy admission after DNS before HTTP outside the transaction, and retry with bounded exponential backoff until TTL.
- [Phase 03]: Android owner API uses exact camelCase Retrofit DTOs, transient one-time FreshBotCredentialDto receipt, typed cancellable Failure results, and explicit-only reconcile for uncertain create/rotate.
- [Phase 03]: Owner ViewModel fences session/bot/request/delivery generations, validates 100 Unicode commands against serialized 512KiB UTF-8, and scrubs fresh tokens/webhook secret drafts on session, background, destroy, success or failure while retaining non-secret drafts.
- [Phase 03]: Android discovery keeps legacy bot fields while adding bounded paginated discovery, complete installed metadata independent of paging, query/session/version fences, and local slash revalidation without per-keystroke network.
- [Phase 03]: Fresh token receipt is foreground-only, non-restorable and consumes its event once; window guard refcounts FLAG_SECURE per window and clipboard guard expires only its own 120s sensitive clip; all phase EN/VI bot copy added selectively.
- [Phase 03]: Native owner management screen exposes Profile/Commands/Delivery with real owner APIs, 100 editable Unicode commands, confirmed drafts and a connected WebhookSecretEditorGuard disabling saved state/autofill/suggestions and scrubbing secret refs on every exit.
- [Phase 03]: Profile My Bots entry, native owner list and create bottom sheet reach the real management destination by UUID; fresh creation consumes the one-time receipt event and resolves the approved Vietnamese Webhook loanword in the checker allowlist.
- [Phase 03]: Conversation Bots sheet/discovery and slash composer use dynamic installed metadata with revalidation, both orientations pass the BotFather UI contract/strings/a11y gates, and a debug APK was assembled (49,048,232 bytes, sha256 6919ef36…).
- [Phase 03]: Integrated admission/lifecycle PostgreSQL tests and Android owner metadata/secret/recovery tests close remaining cross-surface races without production changes or duplicate coverage.
- [Phase 03]: Runnable stdlib polling/webhook examples pass 25 contract tests; API-contract/UI/strings/a11y gates and 145 Android tests + debug APK pass; API-contract checker now parses TRACE routes (267/267) and the strings checker allows the approved VI Webhook label.
- [Phase 03]: Independent verification is `human_needed` (12/13 must-haves; 9/9 requirements met by automated evidence); 4 device/runtime checks were persisted to `03-UAT.md` and the phase remains open until `verify-work 3` passes.

### Roadmap Evolution

- Phase 3 added: BotFather and external bot delivery (user-authorized upgrade).
- Phase 3 planning complete: 19 sequential plans in six logical groups, each two tasks and at most 14 files; all six review findings resolved.

### Pending Todos

Run the two device acceptance groups in `.planning/phases/02-bots-slash-commands/02-UAT.md` with `$gsd-verify-work 2` when a device/emulator is available.

Phase 3 plans 03-01..03-19 complete with focused gates; independent verification `human_needed` with 4 manual checks pending in `.planning/phases/03-botfather-and-external-bot-delivery/03-UAT.md` — run `$gsd-verify-work 3` when device/backend is available. Entry point: `.planning/phases/03-botfather-and-external-bot-delivery/03-PLANNING-SUMMARY.md`.

### Blockers/Concerns

- No connected Android device, emulator or AVD; no runtime layout/keyboard/font/TalkBack/DPAD/restoration certification.
- Independent original evidence confirms 176 tests; an additional 64 relationship tests retain prior reported status only. Earlier combined Maven native-memory failure recovered with bounded targeted forks; no full-lifecycle success claim.
- Owned Phase 2 PostgreSQL test container was removed after exact ID/name/task-label validation. Java 23, Gradle and Android SDK are verified; the Phase 2 debug APK is ready. Phase 3 uses the owned disposable PostgreSQL 16 container `nexachat-botfather-03-pg` at 127.0.0.1:55448 (`nexachat_test`); Phase 3 debug APK assembled (49,048,232 bytes, sha256 6919ef36…); Phase 3 device/runtime gates remain pending.
- `.env.example` bot webhook key documentation hunk is permission-blocked (`.env.*` denied in this session) and remains unapplied for the user/coordinator; docs record the key and behavior.
- Advisory code review `03-REVIEW.md`: 0 critical, 7 warnings, 3 info (WR-01 disabled bot routing candidate, WR-02 rotate background lost-token notice, WR-03 management read-only after uncertain mutation, WR-04 DNS inside config transaction, WR-05 single-thread poll refresh scheduling, WR-06 active receipt event scrub, WR-07 idempotency replay depends on current displayName); review-fix not run.
- Review-fix source is integrated, but automatic approval review rejected recursive temporary-directory cleanup twice (`blocked by policy`) after a Windows long-path failure. The deregistered directory, recovery branch and uncommitted sentinel are retained; no rejected deletion was circumvented.
- Eleven initial user file changes and both preexisting untracked E2EE files remain preserved and uncommitted.

## Session Continuity

Last session: 2026-12-23T12:13:47.281Z
Stopped at: Phase 03 plans complete; independent verification human_needed; 03-UAT.md pending
Resume file: None

## Performance Metrics

| Phase | Plan | Duration | Notes |
|-------|------|----------|-------|
| Phase 03 P04 | 5h43m | 2 tasks | 14 files |
| Phase 03 P05 | 25m | 2 tasks | 7 files |
| Phase 03 P06 | 35m | 2 tasks | 10 files |
| Phase 03 P07 | 40m | 2 tasks | 8 files |
| Phase 03 P08 | 31m | 2 tasks | 9 files |
| Phase 03 P09 | 35m | 2 tasks | 7 files |
| Phase 03 P10 | 13m | 2 tasks | 8 files |
| Phase 03 P11 | 9m | 2 tasks | 8 files |
| Phase 03 P12 | 15m | 2 tasks | 9 files |
| Phase 03 P13 | 8m | 2 tasks | 11 files |
| Phase 03 P14 | 13m | 2 tasks | 9 files |
| Phase 03 P15 | 14m | 2 tasks | 12 files |
| Phase 03 P16 | 9m | 2 tasks | 10 files |
| Phase 03 P17 | 28m | 2 tasks | 10 files + APK |
| Phase 03 P18 | 22m | 2 tasks | 3 files |
| Phase 03 P19 | 17m | 2 tasks | 12 files |
