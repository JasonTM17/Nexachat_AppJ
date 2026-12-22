---
gsd_state_version: 1.0
milestone: v1.0
milestone_name: milestone
status: planning
stopped_at: Researching Phase 3 BotFather and external bot delivery; Phase 2 UAT retained.
last_updated: "2026-12-22T15:17:13.122Z"
last_activity: User requested registration/tokens, configurable commands and external webhook/polling/replies; Phase 3 added.
progress:
  total_phases: 3
  completed_phases: 1
  total_plans: 8
  completed_plans: 8
  percent: 100
---

# Project State

## Project Reference

See: .planning/PROJECT.md (updated 2026-12-22)

**Core value:** Correct current-query results from conversation-grounded AI under concurrency.
**Current focus:** Phase 3 - BotFather and external bot delivery research/planning. Phase 1 is complete; Phase 2 implementation is complete with device UAT pending.

## Current Position

Phase: 3 of 3
Plan: Not planned yet
Status: Researching the requested external-bot upgrade; Phase 2 `human_needed` acceptance is preserved.
Last activity: Backend/Android implementation, fixes, independent reviews, documentation and scoped gates complete. Six roadmap criteria verified; runtime layout/restoration/accessibility needs acceptance.

Plan execution: [==========] 100% (8/8 milestone plans).
Phase acceptance: 1/3 verified; Phase 2 UAT pending and Phase 3 researching.

## Accumulated Context

### Decisions

- Preserve existing APIs/frameworks and fix evidenced query races.
- Bind RAG work/cache to admission, consent, transactional source revision and expiry; followers use a bounded interruptible deadline.
- Hold requester then conversation shared locks through sensitive JSON selection; perform HTTP I/O after transaction release.
- Bind external Summary work/cache to immutable complete exclusions and current consent.
- Fence Android Summary cache and UI publication with session/cache epochs and current-query generations.
- Use synthetic fake providers, queued executors and disposable databases for reproducible evidence.
- Deliver helper_bot and dice_bot with installed-only plain/qualified slash commands and useful guidance.
- Keep bots credential-free and outside human membership; persist deterministic source/reply pairs through the normal chat transaction/events.
- Preserve caller-block visibility without disclosing peer blocks through Bots APIs.
- Use confirmed conversation/session state for Android management, suggestions and insertion; selection never auto-sends.
- Phase 3 explicitly adds owner registration/tokens, command configuration and external webhook/polling/replies; full Telegram wire compatibility and hosted third-party execution are not assumed.

### Roadmap Evolution

- Phase 3 added: BotFather and external bot delivery (user-authorized upgrade).

### Pending Todos

Run the two device acceptance groups in `.planning/phases/02-bots-slash-commands/02-UAT.md` with `$gsd-verify-work 2` when a device/emulator is available.

### Blockers/Concerns

- No connected Android device, emulator or AVD; no runtime layout/keyboard/font/TalkBack/DPAD/restoration certification.
- Independent original evidence confirms 176 tests; an additional 64 relationship tests retain prior reported status only. Earlier combined Maven native-memory failure recovered with bounded targeted forks; no full-lifecycle success claim.
- Owned PostgreSQL test container was removed after exact ID/name/task-label validation. Java 23, Gradle and Android SDK are verified; the debug APK is ready.
- Review-fix source is integrated, but automatic approval review rejected recursive temporary-directory cleanup twice (`blocked by policy`) after a Windows long-path failure. The deregistered directory, recovery branch and uncommitted sentinel are retained; no rejected deletion was circumvented.
- Eleven initial user file changes and both preexisting untracked E2EE files remain preserved and uncommitted.

## Session Continuity

Last session: 2026-12-22 (UTC)
Stopped at: Phase 3 research/planning; preserve Phase 2 device UAT.
Resume file: .planning/phases/03-botfather-and-external-bot-delivery/03-CONTEXT.md
