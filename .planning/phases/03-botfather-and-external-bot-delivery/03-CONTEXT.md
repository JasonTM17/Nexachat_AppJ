# Phase 3: BotFather and external bot delivery — Context

**Mode:** Autonomous research → plan → execute → review → verification, continuing the user's original GSD request.
**User upgrade:** Register bots and issue owner tokens; configure slash commands; webhook and polling for external bots to receive commands and send replies.

## Scope and authorization

- This user request explicitly adds the external-bot features deferred by Phase 2. Preserve its built-in bots and chat integration while replacing its static identity/installation boundaries with a safe dynamic registry.
- Implement the three requested BotFather capabilities end to end in NexaChat. Use familiar getMe/getUpdates/setWebhook/deleteWebhook/getWebhookInfo/sendMessage/command-management semantics where useful. This is the NexaChat platform with its UUID chat/message identities; do not claim binary compatibility with every Telegram API method or reuse Telegram credentials.
- Deliver authenticated owner APIs and an Android My Bots/BotFather management flow for registration, profile/commands, token rotation/revocation and delivery configuration. Normal conversation Bots management and slash suggestions must discover/use registered bots and current command definitions.
- User authorization covers routine architecture/dependency choices, reversible local implementation, synthetic tests and disposable test infrastructure. No deployment, publishing, PR/push or messages to real third parties are requested.
- Phase 2's two device-UAT groups remain pending and must be retained. Their pending acceptance does not cancel this newly requested upgrade; Phase 3 depends on its implemented source/API, not a fabricated UAT pass.

## API compatibility resolution

Keep GET /api/v1/bots as BotDto[] and the ConversationBotsDto shape; retain uninstalled built-in profiles plus complete installed dynamic metadata. Add bounded paginated /api/v1/bots/discover for the new UI. Installed suggestions must never depend on a first discovery page. Owner bot display names use 1–60 characters, matching the existing users.display_name column; no human-profile schema widening is needed.

## Required behavior

1. Human authenticated owners register uniquely named bots and receive a high-entropy bot token once. Tokens authorize only the bot API; they cannot become human JWTs or access arbitrary user APIs. Hash stored tokens, prevent response/log/cache leaks, isolate owners, and support immediate future-request revocation/rotation and bot lifecycle cleanup.
2. Commands are authoritative persistent definitions with bounded count/name/description/usage and validation. Owners configure them; catalog/help/suggestions/routing consume the same current definitions. Built-in definitions/behavior remain available.
3. Eligible slash messages to installed external bots atomically create durable ordered update records with the source message. Do not perform outbound HTTP in the chat transaction. Retry/replay cannot create duplicate updates, and bot replies never recursively create updates.
4. Polling uses bounded long polling, stable monotonic update IDs, offset acknowledgement, limits and retention. Webhook and polling are exclusive per bot; concurrent consumers/mode changes have defined conflict semantics without losing acknowledged state or accepting stale claims.
5. Webhook configuration validates destinations and supports an authentication secret, status/pending/error information, removal and optional pending-update cleanup. Delivery uses bounded timeouts/concurrency, durable leases, retry/backoff and success acknowledgement; failures/restarts preserve unacknowledged updates. At-least-once delivery and consumer idempotency are documented.
6. Outbound webhook HTTP resists SSRF, private/link-local/metadata addresses, DNS rebinding and redirects; TLS verifies the configured public host. Do not introduce a production allow-private bypass. Keep webhook secrets out of logs/catalog; use a documented stable deployment encryption key if persisted recoverable credentials require one.
7. External sendMessage writes identifiable ordinary bot TEXT messages through the existing ordering/history/inbox/realtime transaction, with bounded content, idempotency and valid reply references. Enforce current installation, bot activity, conversation/E2EE/block/privacy and source eligibility; do not grant human membership/read/streak credit or arbitrary history access.
8. Pending updates and replies cannot disclose suppressed/encrypted/expired/recalled or otherwise ineligible content after a policy/install change. Define admission/claim/commit boundaries and prove concurrency schedules rather than claiming impossible recall of already delivered bytes.
9. Android preserves confirmed owner/conversation/session/request state, shows typed errors/loading/empty/retry, and reveals/copies fresh tokens without saving them to Room/preferences/restorable state or logging. Add only phase-owned EN/VI strings, current theme/touch targets and both orientation integration where changed.

## Research decisions to resolve

- Minimal stable owner/bot API routes, DTOs and error/credential envelopes; exact update and reply fields for external SDK examples.
- Dynamic identity schema/constraints/migrations and every existing auth/human-relationship/message caller that must stop relying on fixed built-in IDs.
- Command routing/ambiguity with mixed built-in/external installations and discovery bounds/search as the registry grows.
- Token mutation/send/poll/webhook lock order; queue retention and current-policy revalidation; mode switching/lease fencing and restart/retry behavior.
- Existing Java/Spring HTTP/crypto/scheduling primitives versus a small justified dependency for securely pinned HTTPS webhook delivery.
- Owner UI placement, command editor validation, one-time token handling and minimal additions to conversation bot discovery.

## Preservation and verification

- Branch: `codex/botfather-external-bots`, based on implemented Phase 2. Do not switch branches during planning/execution or rewrite prior phase records.
- Initial user changes remain in E2EE Java/tests, EN/VI strings, `.env.example`, Docker/README/docs plus two untracked E2EE files. Baselines are in `%TEMP%/nexachat-botfather-baseline-01a29cc3`; stage only phase-owned hunks in shared files. Root owns selective shared-file staging and shared GSD metadata.
- `workflow.use_worktrees=false`: executors run sequentially in the main checkout; do not create temporary worktrees. Prior cleanup was rejected by automatic approval review; preserve its recovery sentinel/branch/directory without retrying deletion.
- Verify owner isolation/credential boundaries, real PostgreSQL registration/install/update/send/retry/offset/mode/lease and policy races, webhook delivery/failure/retry with synthetic endpoints, URL/DNS/redirect guards and Android lifecycle/token/command behavior. Use bounded JVM forks from Phase 2 to avoid its native-memory exhaustion.
- Java 23, existing Maven/Gradle and `D:\Android\Sdk` are available. No device/emulator/AVD is currently connected; record runtime UI acceptance limits accurately without manufacturing a passed gate.
- Deliver runnable polling and webhook examples, API/configuration/extension/testing docs, research, checked plans, atomic commits, summaries, independent reviews and goal verification. Stop optional test expansion after meaningful scoped gates pass.
