# Phase 2: Bots and Slash Commands - Context

**Status:** Ready for research and planning
**Mode:** Autonomous, explicitly requested by user

## Phase Boundary

Deliver complete built-in bot use in existing direct/group chats and a Telegram-style slash command experience. Include authenticated discovery, per-conversation enable/disable, command help/suggestions, useful deterministic commands and durable chat replies. Use existing Java/Spring/PostgreSQL and Android Java/Retrofit/LiveData architecture.

## Decisions

- The user delegates research, planning and implementation; routine product choices are autonomous.
- Ship a usable built-in utility bot (start/help, echo, UTC time, bounded roll or equivalent useful commands) with a catalog/handler extension pattern; exact useful catalog is determined in research.
- Support `/command` and `/command@bot arguments` at the start of plain-text messages. Keep ordinary texts, attachments and encryption transport intact. Define unknown and ambiguous command feedback.
- Bot processing is scoped to explicitly enabled conversations and commands; bots do not read unrelated history or invoke an AI provider.
- Group bot management follows existing administrator rules; direct-chat enabling is member authorized. Encrypted chat processing is unavailable and clearly explained.
- Replies are distinguishable as bots, durable and compatible with normal history/realtime/inbox. Concurrent REST/WS retries must not duplicate bot execution/replies or recurse.
- Android exposes Bots from chat, displays catalog/installed state/help, and shows filtered slash suggestions above the composer. Selection inserts text; sending continues through existing offline/retry message transport.
- Use Vietnamese/English resources, current theme components and view lifecycle/cancellation conventions.
- No external arbitrary webhooks or public bot credential API in this phase; document built-in extension hooks and feature scope accurately.

## Existing Context

- Phase 1 GSD milestone is complete and retained; this work is phase 2.
- Existing unrelated E2EE changes and bilingual string edits must be preserved, including in commits. Stage only exact phase changes in shared modified files.
- Research must identify actual message idempotency/revision/broadcast boundaries and real disposable database test setup.

## Verification

Map BOT-01 through BOT-07 to implementation and meaningful tests. Run focused backend unit and PostgreSQL integration tests, Android JVM tests and APK build. Perform independent plan checking, code review and goal verification; report remaining device verification limits truthfully.
