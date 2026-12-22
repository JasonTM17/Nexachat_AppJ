# Roadmap: NexaChat reliability and Bots + Slash Commands

## Overview

One milestone on the existing NexaChat application: verified AI query coordination and lifecycle fixes, followed by built-in Bots and Slash Commands. Phase 2 implementation is complete; device acceptance remains pending.

## Phases

- [x] **Phase 1: AI query lifecycle and race condition hardening** - Complete RAG and summary flows with safe per-query coordination and deterministic evidence. (completed 2026-11-21)
- [ ] **Phase 2: Bots and Slash Commands** - Built-in bots, installation, slash suggestions and durable replies implemented; device UAT pending.

## Phase Details

### Phase 1: AI query lifecycle and race condition hardening

**Goal**: Current AI queries complete reliably without obsolete in-flight work, invalid cache context or late Android callbacks affecting their results.
**Depends on**: Nothing (existing functionality)
**Requirements**: AI-01, AI-02, AI-03, AI-04, AI-05, AI-06, AI-07
**Success Criteria** (what must be TRUE):

1. Identical concurrent asks avoid duplicate provider work; visibility and context changes isolate queries.
2. A stalled or failed ask leader cannot indefinitely park followers; cancellation and subsequent recovery work.
3. Cache invalidation and consent/citation safeguards survive concurrent context mutations.
4. Android Ask and Summary ignore obsolete callbacks and preserve only the current query's state.
5. Focused backend, Android and integration tests verify the existing AI flows plus identified races; documentation records evidence.

**Plans**: 4 plans

Plans:

- [x] 01-01-PLAN.md - Transactional RAG context revision, bounded followers and PostgreSQL race regressions.
- [x] 01-02-PLAN.md - Android Summary cache/lifecycle and Ask queued callback guarantees.
- [x] 01-04-PLAN.md - Cached external Summary consent and current opt-out replay guards.
- [x] 01-03-PLAN.md - Integrated AI flow verification, documentation and GSD evidence.

### Phase 2: Bots and Slash Commands

**Goal**: Members can discover and enable useful bots in a conversation, choose or type slash commands, and receive correctly attributed durable replies through the existing chat transport.
**Depends on**: Phase 1 (existing application)
**Requirements**: BOT-01, BOT-02, BOT-03, BOT-04, BOT-05, BOT-06, BOT-07
**Success Criteria** (what must be TRUE):

1. An authenticated catalog exposes built-in bot profiles and their supported commands; authorized users can install and remove bots per conversation.
2. Plain text `/command` and `/command@bot arguments` route only to installed bots; unsupported or ambiguous commands produce useful guidance without breaking ordinary messages.
3. Bot replies persist as identifiable chat messages with normal ordering, history, inbox and realtime delivery; retries produce one reply and bots never process bot replies recursively.
4. Android provides a Bots entry, installation controls, command help and filtered suggestions when typing `/`; choosing a suggestion fills the composer and preserves arguments.
5. Membership, group management roles, blocks, encrypted conversations, disabled bots and concurrent retries are enforced with regression evidence and Vietnamese/English strings.
6. Backend tests, disposable PostgreSQL integration tests and Android build/JVM tests pass; usage and extension documentation and GSD summaries are recorded.

**Plans**: 4 sequential plans

- [x] 02-01-PLAN.md - Backend catalog, permissions, migration and transactional replies.
- [x] 02-02-PLAN.md - Android API, lifecycle state and slash command rules.
- [x] 02-03-PLAN.md - Bots sheet, composer suggestions and bilingual UI.
- [x] 02-04-PLAN.md - Integrated race regressions, documentation and evidence.

## Progress

| Phase | Plans Complete | Status | Completed |
|-------|----------------|--------|-----------|
| 1. AI query lifecycle and race condition hardening | 4/4 | Complete    | 2026-11-21 |
| 2. Bots and Slash Commands | 4/4 | Awaiting device UAT | — |

## Phase 2 acceptance gate

Independent verification: `human_needed`, 11/12 truths; all six roadmap criteria verified. No source/wiring blocker. Two runtime test groups are persisted in `02-UAT.md`; keep the phase checkbox open until verification reruns as `passed`. Plan execution is complete (8/8 across both phases); verified phases remain 1/2.
