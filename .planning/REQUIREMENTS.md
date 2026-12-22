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
