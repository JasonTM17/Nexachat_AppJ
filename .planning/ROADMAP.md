# Roadmap: NexaChat reliability and Bots + Slash Commands

## Overview

One milestone on the existing NexaChat application: verified AI query coordination and lifecycle fixes, built-in Bots and Slash Commands, and the planned BotFather/external-bot upgrade. Phase 2 implementation is complete; device acceptance remains pending. Phase 3 planning is approved; implementation has not started.

## Phases

- [x] **Phase 1: AI query lifecycle and race condition hardening** - Complete RAG and summary flows with safe per-query coordination and deterministic evidence. (completed 2026-11-21)
- [ ] **Phase 2: Bots and Slash Commands** - Built-in bots, installation, slash suggestions and durable replies implemented; device UAT pending.
- [x] **Phase 3: BotFather and external bot delivery** - Registration/tokens, configurable commands and external webhook/polling/replies. (completed 2026-12-23)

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
| 3. BotFather and external bot delivery | 19/19 | Awaiting device UAT | — |

## Phase 2 acceptance gate

Independent verification: `human_needed`, 11/12 truths; all six roadmap criteria verified. No source/wiring blocker. Two runtime test groups are persisted in `02-UAT.md`; keep the phase checkbox open until verification reruns as `passed`. Phase 1/2 plan execution is complete (8/8); Phase 2 acceptance remains pending while the requested Phase 3 upgrade proceeds.

### Phase 3: BotFather and external bot delivery

**Goal:** Owners can register and manage bots/commands/tokens, and external bots receive installed-chat commands through reliable webhook or polling and send correctly attributed durable replies.
**Requirements**: BF-01, BF-02, BF-03, BF-04, BF-05, BF-06, BF-07, BF-08, BF-09
**Depends on:** Phase 2 implementation (its device UAT remains tracked separately)
**Success Criteria:**

1. Owner registration, profile/command management, token rotation/revocation/deletion and owner/token security boundaries work end to end.
2. Dynamic catalog/installation/help/slash routing preserve built-ins and deliver exactly one durable external update per eligible source/bot.
3. Bounded exclusive polling with offset acknowledgement and secure retryable leased webhooks preserve queue/mode semantics through concurrent requests and failures.
4. Bot-API sendMessage uses existing message history/inbox/realtime ordering and idempotency, with current installation/privacy/encryption and credential guards.
5. Android My Bots and conversation discovery support the new workflows with confirmed scoped state, safe fresh-token handling and EN/VI copy.
6. Focused real-DB/transport/webhook/Android regression gates, runnable external bot examples and GSD/doc evidence cover the requested upgrade.

**Plans:** 19/19 plans complete

**Current scope:** Phase 3 plans 03-01..03-19 complete with focused gates (debug APK assembled; polling/webhook examples and docs verified). Independent verification is `human_needed` (12/13 must-haves; device/runtime truth uncertain); 4 manual checks are persisted in `03-UAT.md`. Phase 2 and Phase 3 device UAT remain pending.

| Feature group | Plans | Deliverable |
|---|---|---|
| Registry / owner / identity | 03-01–03-04 | Persistent bots, human/bot isolation, owner management, one-time tokens and commands |
| Routing / queue / polling / reply | 03-05–03-07 | Compatible discovery, atomic updates, exclusive polling and restricted durable replies |
| Webhook | 03-08–03-10 | Patched HTTP dependencies, public HTTPS, encrypted secrets and durable delivery |
| Android state | 03-11–03-13 | Exact APIs, scoped owner state, one-time events and complete installed metadata |
| Native UI | 03-14–03-17 | Receipt/security guards, My Bots, management, creation and chat discovery/slash |
| Integration / examples / docs | 03-18–03-19 | Meaningful races, runnable external clients, configuration and evidence |

**Planning artifacts:** [Research](phases/03-botfather-and-external-bot-delivery/03-RESEARCH.md), [API/schema contract](phases/03-botfather-and-external-bot-delivery/03-API-SPEC.md), [approved UI contract](phases/03-botfather-and-external-bot-delivery/03-UI-SPEC.md), [independent plan check](phases/03-botfather-and-external-bot-delivery/03-PLAN-CHECK.md).

Plans:

**Wave 1** *(depends on Phase 2 implementation)*

- [x] [03-01-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-01-PLAN.md) - Generic BOT model, SQL boundaries and registry metadata.

**Wave 2** *(blocked on Wave 1 completion)*

- [x] [03-02-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-02-PLAN.md) - Human authentication, recovery, devices and account mutations.

**Wave 3** *(blocked on Wave 2 completion)*

- [x] [03-03-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-03-PLAN.md) - Human profile/contact/block/direct/group/invite/message guards.

**Wave 4** *(blocked on Wave 3 completion)*

- [x] [03-04-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-04-PLAN.md) - Owner profiles/commands, one-time credentials and isolated Bot API getMe.

**Wave 5** *(blocked on Wave 4 completion)*

- [x] [03-05-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-05-PLAN.md) - Compatible discovery/install APIs and authoritative slash routing.

**Wave 6** *(blocked on Wave 5 completion)*

- [x] [03-06-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-06-PLAN.md) - Atomic update queue, current source admission and restricted replies.

**Wave 7** *(blocked on Wave 6 completion)*

- [x] [03-07-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-07-PLAN.md) - Exclusive polling, source materialization and Bot API command methods.

**Wave 8** *(blocked on Wave 7 completion)*

- [x] [03-08-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-08-PLAN.md) - Patched HTTP dependencies and bounded public HTTPS transport.

**Wave 9** *(blocked on Wave 8 completion)*

- [x] [03-09-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-09-PLAN.md) - Encrypted webhook secrets and owner/Bot API configuration.

**Wave 10** *(blocked on Wave 9 completion)*

- [x] [03-10-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-10-PLAN.md) - Durable webhook worker, retries, generations and concurrency gates.

**Wave 11** *(blocked on Wave 10 completion)*

- [x] [03-11-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-11-PLAN.md) - Android owner DTOs/API/repository and typed errors.

**Wave 12** *(blocked on Wave 11 completion)*

- [x] [03-12-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-12-PLAN.md) - Scoped owner state, command rules and transient credential/secret handling.

**Wave 13** *(blocked on Wave 12 completion)*

- [x] [03-13-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-13-PLAN.md) - Android discovery, complete installed metadata and local slash rules.

**Wave 14** *(blocked on Wave 13 completion)*

- [x] [03-14-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-14-PLAN.md) - Secure receipt/window/clipboard helpers and EN/VI resources.

**Wave 15** *(blocked on Wave 14 completion)*

- [x] [03-15-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-15-PLAN.md) - Native owner management and connected webhook secret editor.

**Wave 16** *(blocked on Wave 15 completion)*

- [x] [03-16-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-16-PLAN.md) - Profile/My Bots navigation, list and connected bot creation.

**Wave 17** *(blocked on Wave 16 completion)*

- [x] [03-17-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-17-PLAN.md) - Chat discovery/help/slash UI, both orientations and source/APK gates.

**Wave 18** *(blocked on Wave 17 completion)*

- [x] [03-18-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-18-PLAN.md) - Integrated cross-transport/lifecycle and Android scope regressions.

**Wave 19** *(blocked on Wave 18 completion)*

- [x] [03-19-PLAN.md](phases/03-botfather-and-external-bot-delivery/03-19-PLAN.md) - Durable polling/webhook examples, API/configuration/docs and evidence.
