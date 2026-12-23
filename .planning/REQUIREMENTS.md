# Requirements: NexaChat reliability and Bots + Slash Commands

**Defined:** 2026-11-21
**Core Value:** Correct current-query results from conversation-grounded AI under concurrency.

## v1 Requirements

### Backend query coordination

- [x] **AI-01**: Identical concurrent asks share expensive computation while different questions, languages, histories, consent epochs and membership visibility remain isolated.
- [x] **AI-02**: Waiting for an in-flight ask has one bounded deadline, interruption is respected, failures clean up, and later requests can recover.
- [x] **AI-03**: Conversation changes cannot cause a new query to join obsolete work or replay an answer from invalid cache context; existing consent and citation guards remain enforced.

### Android query lifecycle

- [x] **AI-04**: Ask callbacks from canceled, superseded or previous-conversation requests cannot mutate the active state or follow-up thread.
- [x] **AI-05**: Summary callbacks from canceled, superseded or previous-scope/conversation requests cannot mutate the active state.

### End-to-end verification

- [x] **AI-06**: Existing Ask and Summary success, cache, fallback, error, consent, E2EE and citation flows remain covered; deterministic regression tests reproduce and prevent newly identified races.
- [x] **AI-07**: Document the implemented concurrency contract and verification evidence, with GSD plan summaries and requirement traceability.

## Traceability

## Bots + Slash Commands

- [x] **BOT-01**: Authenticated users discover built-in bot profiles, descriptions and supported command definitions.
- [x] **BOT-02**: Conversation members can list installed bots; authorized managers install/remove bots idempotently, with membership and E2EE enforcement.
- [x] **BOT-03**: Plain-text commands support `/command` and `/command@bot arguments`, deterministic routing, bounded input and clear unknown/ambiguous command guidance.
- [x] **BOT-04**: Correctly attributed bot replies are durable normal chat messages with ordering, history, realtime/inbox delivery and no duplicate replies on transport retries.
- [ ] **BOT-05**: Android offers Bots management/help and filtered slash suggestions, inserts a selected command into the composer, and handles loading, empty, error and lifecycle states.
- [x] **BOT-06**: Permission, encryption, recursion, block and concurrency boundaries are covered with meaningful backend/PostgreSQL/Android regressions.
- [x] **BOT-07**: English/Vietnamese UI and usage/API/extension docs are delivered; GSD plans, summaries, review and verification evidence are complete.

| Requirement | Phase | Status |
|-------------|-------|--------|
| AI-01 | Phase 1 | Complete |
| AI-02 | Phase 1 | Complete |
| AI-03 | Phase 1 | Complete |
| AI-04 | Phase 1 | Complete |
| AI-05 | Phase 1 | Complete |
| AI-06 | Phase 1 | Complete |
| AI-07 | Phase 1 | Complete |
| BOT-01 | Phase 2 | Complete (verified) |
| BOT-02 | Phase 2 | Complete (verified) |
| BOT-03 | Phase 2 | Complete (verified) |
| BOT-04 | Phase 2 | Complete (verified) |
| BOT-05 | Phase 2 | Implemented; device UAT pending |
| BOT-06 | Phase 2 | Complete (verified) |
| BOT-07 | Phase 2 | Complete (verified) |

Phase 2 implementation and automated evidence are complete. Independent verification satisfies six requirements; BOT-05 runtime acceptance remains pending in `02-UAT.md`. The phase is not marked complete.

## BotFather and external bot delivery

- [x] **BF-01**: Human owners register uniquely named dynamic bots with persistent profiles and receive high-entropy one-time bot credentials; owner access is isolated.
- [x] **BF-02**: Bot tokens are hashed, bot-API-only and non-cacheable; owners rotate/revoke tokens and remove bots with current-credential and lifecycle enforcement.
- [x] **BF-03**: Owners configure validated persistent slash commands; dynamic catalog/help/suggestions/routing use the same current definitions and preserve built-ins.
- [x] **BF-04**: Eligible installed-bot commands atomically enqueue durable ordered updates with source messages; retries/recursion/visibility changes are enforced.
- [x] **BF-05**: External bots poll with bounded timeout/limits, monotonic IDs, offset acknowledgement and exclusive-consumer/mode semantics.
- [x] **BF-06**: Webhook configuration/status/removal and optional queue cleanup work; durable fenced leases, retries/backoff and bounded secure public HTTPS delivery handle failures/restarts.
- [x] **BF-07**: Bot sendMessage creates attributed durable normal chat replies with idempotency, valid references, current installation/privacy/E2EE guards and no human roster/read/streak privileges.
- [x] **BF-08**: Android My Bots manages registration, fresh token handling, commands and delivery; conversation discovery/help/slash uses dynamic metadata with EN/VI and lifecycle fences.
- [x] **BF-09**: Focused unit/PostgreSQL/webhook/Android regression gates, runnable external polling/webhook examples, API/configuration/testing docs and complete GSD evidence are delivered.

| Requirement | Phase | Status |
|-------------|-------|--------|
| BF-01 | Phase 3 | Complete (automated verified; device UAT pending) |
| BF-02 | Phase 3 | Complete (automated verified; device UAT pending) |
| BF-03 | Phase 3 | Complete (automated verified; device UAT pending) |
| BF-04 | Phase 3 | Complete (automated verified; device UAT pending) |
| BF-05 | Phase 3 | Complete (automated verified; device UAT pending) |
| BF-06 | Phase 3 | Complete (automated verified; device UAT pending) |
| BF-07 | Phase 3 | Complete (automated verified; device UAT pending) |
| BF-08 | Phase 3 | Complete (automated verified; device UAT pending) |
| BF-09 | Phase 3 | Complete (automated verified; device UAT pending) |

Phase 3 execution covers all nine BF requirements across 19 sequential plans / 38 tasks. Independent verification (`03-VERIFICATION.md`) is `human_needed`: 12/13 must-haves verified, 9/9 requirements satisfied by automated evidence, one device/runtime truth uncertain. Human checks are persisted in `03-UAT.md` (4 items pending); the phase is not marked complete until verify-work passes. The `.env.example` key hunk remains permission-blocked and unapplied; docs record the key and behavior.
