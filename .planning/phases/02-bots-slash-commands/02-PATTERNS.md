# Phase 2: Patterns and source coverage

## Closest existing implementations

| New/changed responsibility | Existing analog | Required reuse |
|----------------------------|----------------|----------------|
| BotController + current management authorization | poll/PollController and conversation/GroupService | Existing JWT principal, ApiException and fresh role under conversation lock |
| BotService install/remove | GroupService/ConversationRepository/UserRepository | Applicable user parents before conversation, current membership/admin, parameterized writes |
| V47 installation/identity schema | Latest Flyway migrations, users and conversation FKs | Add next migration only; dedicated credential-free user IDs; no bot membership |
| MessageService bot reply | Existing send insert/change revision/last pointer/MessageCreatedEvent | Same transaction, normal durable TEXT, no public send as bot, no human watermark/streak |
| BotApi/repository/module | Android feature/poll equivalents | Exact Retrofit contract, cancellable callback boundary, Hilt singleton bindings |
| BotsViewModel | Existing feature ViewModels plus previous AI lifecycle fixes | Immutable confirmed state; generation + conversation/session fences including queued publication |
| BotsBottomSheetFragment | NexaBottomSheetFragment and LabelDialogFragment | Expanded themed sheet, view lifecycle, restored-safe result communication |
| Slash panel | ChatFragment member mention picker and both chat layouts | Independent panel with coordinated visibility, safe composer insertion and banners |
| BotFlowIT/BotConcurrencyIT | FeatureItSupport, MessageTransportIdempotencyIT, MessageCommitOrderIT | Explicit disposable IT_DB_URL, reseed bot users after truncate, bounded real DB concurrency |

## Ownership and execution

| Wave | Plan | Ownership |
|------|------|-----------|
| 1 | 02-01 | Backend catalog/schema/API/transactional replies and core tests |
| 2 | 02-02 | Android DTO/network/state/pure slash rules and behavior tests |
| 3 | 02-03 | Android sheet/composer/layout/resource wiring |
| 4 | 02-04 | Remaining race regressions and usage/API/testing docs |

All plans are autonomous and sequential (`use_worktrees=false`). The root owns shared PROJECT/STATE/ROADMAP/REQUIREMENTS progress, feature-only staging of already dirty EN/VI strings and docs/README, plan checks, code review and goal verification. Executors preserve other edits and commit exact owned changes only.

## Multi-source coverage audit

CONTEXT has plain decision bullets rather than D-NN identifiers; descriptions below provide traceability without inventing IDs. Deferred external webhooks/public Telegram API/providers are excluded.

| Source | ID/item | Plan | Status |
|--------|---------|------|--------|
| GOAL | Discover/enable bots, type/select commands, durable attributable chat replies | 02-01,02-02,02-03,02-04 | COVERED |
| REQ | BOT-01 authenticated catalog/profiles/commands | 02-01,02-02,02-03 | COVERED |
| REQ | BOT-02 authorized idempotent per-conversation management | 02-01,02-02,02-03,02-04 | COVERED |
| REQ | BOT-03 anchored/qualified/argument routing and guidance | 02-01,02-02,02-03 | COVERED |
| REQ | BOT-04 attributed durable/retry-safe normal replies | 02-01,02-03,02-04 | COVERED |
| REQ | BOT-05 reachable sheet/help/suggestions/loading/error/lifecycle | 02-02,02-03,02-04 | COVERED |
| REQ | BOT-06 permissions/E2EE/block/recursion/concurrency regressions | 02-01,02-02,02-04 | COVERED |
| REQ | BOT-07 bilingual resources/docs/GSD evidence | 02-03,02-04 and root gates | COVERED |
| RESEARCH | Exact four-route/DTO approved contract | 02-01,02-02,02-04 | COVERED |
| RESEARCH | helper_bot start/help/echo/time and dice_bot start/help/roll | 02-01,02-03,02-04 | COVERED |
| RESEARCH | Credential-free distinct bot identities outside human roster | 02-01,02-04 | COVERED |
| RESEARCH | Created-source same transaction, deterministic reply UUID, normal revision/inbox/events | 02-01,02-04 | COVERED |
| RESEARCH | No late bot-user lock, no read watermark/streak credit, disappearing timer compatibility | 02-01,02-04 | COVERED |
| RESEARCH | Current membership/role/block/E2EE, installed-only and eligible-source guards | 02-01,02-03,02-04 | COVERED |
| RESEARCH | Unknown/ambiguous guidance and bounded deterministic handlers | 02-01,02-02,02-04 | COVERED |
| RESEARCH | Real disposable PostgreSQL, V47 schema boot, identity reseed after truncate | 02-01,02-04 | COVERED |
| RESEARCH | Local authoritative suggestions, session/generation cancellation, normal offline send | 02-02,02-03 | COVERED |
| CONTEXT | Autonomous routine decisions with useful builtin extension contract | 02-01,02-04 | COVERED |
| CONTEXT | Slash syntax/arguments; ordinary text/attachment/encryption compatibility | 02-01,02-02,02-03,02-04 | COVERED |
| CONTEXT | Explicit installation, no unrelated history/provider reads | 02-01,02-04 | COVERED |
| CONTEXT | Existing group admin/direct member management and unavailable encrypted chats | 02-01,02-03,02-04 | COVERED |
| CONTEXT | Distinguishable durable replies and no concurrent retry duplicates/recursion | 02-01,02-04 | COVERED |
| CONTEXT | Chat Bots/help/panel; selection inserts and existing offline retry sends | 02-02,02-03 | COVERED |
| CONTEXT | vi/en current theme/lifecycle/cancellation and preserved user edits | 02-02,02-03,02-04 | COVERED |
| CONTEXT | Meaningful tests/build, independent check/review/verification, truthful device limits | 02-01,02-02,02-03,02-04 and root gates | COVERED |
| UI-SPEC | Current tokens, 16dp inset, 48dp controls, bounded wrapping qualified rows | 02-03 | COVERED |
| UI-SPEC | Confirmed install/read-only/unavailable/retry states, no auto-send, restored sheet | 02-02,02-03 | COVERED |
| UI-SPEC | DPAD/TalkBack/keyboard/orientation and explicit unavailable device limits | 02-03,02-04 | COVERED |

No required source item is omitted. Independent plan checker verifies this audit and all must-haves before execution.
