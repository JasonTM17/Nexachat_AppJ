# NexaChat reliability and Bots + Slash Commands

## What This Is

An existing Android Java chat application with a Spring Boot 3.5 / Java 21 backend and PostgreSQL. This GSD milestone verifies the existing conversation RAG and catch-up summary flows under concurrent requests and implements built-in Bots plus Slash Commands.

Phase 1 is complete: all seven requirements and twelve independent must-haves are verified, with 346 passing scoped tests and no open review findings.

## Core Value

Every AI query returns an answer grounded in the caller's current conversation context, and obsolete requests never overwrite current UI state or reuse invalid work.

## Requirements

### Validated

- Conversation-scoped hybrid RAG retrieval, citations, cache, consent and extractive fallback already exist.
- Structured catch-up summaries with scoped windows, provider routing, cache and consent already exist.
- Android Ask and Summary sheets, repositories and ViewModels already exist.
- Complete AI flow coverage and concrete backend/Android concurrency fixes are verified.
- Duplicate-query waiting is bounded; work and cache eligibility follow visibility, consent and source context.
- Synthetic tests verify cache freshness, HTTP authorization/serialization locks and queued/session UI publication.

- Built-in helper_bot/dice_bot catalog, authorized conversation installation, plain/qualified slash routing and durable attributed normal chat replies are implemented and independently verified.
- Android Bots management/help, suggestions, argument/mention-safe insertion and confirmed session/lifecycle state are implemented; EN/VI copy and usage/API/extension documentation are delivered.
- Independent original evidence confirms 176 scoped passing tests, including 67 prior-phase AI regressions; 64 additional relationship tests retain prior reported status. Debug APK builds successfully.

### Active

Phase 3 user upgrade: BotFather registration/owner tokens and lifecycle, persistent slash commands, external webhook/polling updates and normal durable bot replies, with Android owner management and runnable examples. Use autonomous GSD research/planning/execution.

Two Android device acceptance groups remain pending: Bots/help/slash rotation/restoration and runtime layout/accessibility. Independent Phase 2 verification is `human_needed`, 11/12 truths, with no source/wiring blocker. Per gsd-execute-phase, keep Phase 2 pending until device UAT and re-verification pass.

### Out of Scope

- New AI frameworks, deployment and paid provider smoke tests.
- Hosting bot developers' application code inside NexaChat and claiming full wire compatibility with every Telegram method remain outside scope. External webhook/polling/token/command support is explicitly requested and included in Phase 3.

## Context

User request (2026-12-22): "Sử dụng gsd workflow tự lên plan + research + thực thi để tạo tính năng hoàn thiện: Bots+ Slash Commands (tương tự telegram)". Phase 2 uses autonomous implementation choices and preserves the completed phase 1 evidence. The initial worktree has unrelated user edits in E2EE, strings and operational docs; only phase-owned changes may be committed.

User request (2026-11-21): "Hoàn thiện chức năng AI RAG tóm tắt bao phủ luồng, tối ưu race condition cho mỗi lần truy vấn. Dùng gsd workflow để thực thi."
Existing references: docs/architecture/rag.md, docs/architecture/ai-summary.md, docs/quality/testing.md.
Initial checkout: main, clean worktree. No existing .planning or AGENTS.md found.

## Constraints

- Preserve current API schemas and privacy, membership and E2EE guards.
- Use existing Java, Spring, Retrofit and LiveData patterns.
- Prefer deterministic latch-controlled race tests; use disposable integration databases.
- Run GSD research, planning, plan checking, execution, verification and record atomic local commits.

## Key Decisions

| Decision | Rationale | Outcome |
|----------|-----------|---------|
| One milestone on the existing codebase | Extend existing chat and preserve verified AI functionality | Phase 1 complete; Phase 2 four plans executed, device UAT pending |
| Offline synthetic verification | Reproducible tests without external message disclosure or provider charges | Delivered: 147 backend unit, 81 PostgreSQL/API and 118 Android JVM tests |

---
Last updated: 2026-12-22

## Phase 3 user request

The user explicitly requested bot registration/token issuance, configurable slash commands and webhook/polling so externally hosted bots can receive commands and reply. This supersedes the prior external-bot deferral. Preserve Phase 2's pending device UAT and all existing user edits while implementing the upgrade.
