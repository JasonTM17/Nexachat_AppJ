# BotFather and external bot delivery

NexaChat's Phase 3 upgrade adds owner-managed **external bots**, one-time bot
credentials, authoritative slash commands, durable update delivery through
exclusive polling or authenticated webhooks, and a restricted bot reply path.
It preserves the two built-in bots (`helper_bot`, `dice_bot`) from Phase 2.

This is a NexaChat-specific Bot API with UUID chat/message identities and
snake_case bot methods. It is **not** binary-compatible with every Telegram Bot
API method, does not reuse Telegram credentials and does not host third-party
bot code inside NexaChat. Run bots externally with the
[runnable examples](../../tools/bot-examples/README.md).

Related references:

- [Bots + Slash Commands](bots-slash-commands.md) — conversation usage, built-in
  behavior and dynamic registry/discovery integration.
- [REST API contract](api-contract.md) — complete route inventory and error codes.
- [Webhook dependency disposition](../quality/bot-webhook-dependency.md) —
  patched Apache HttpClient5/core5 artifacts and advisory record.
- [Testing](../quality/testing.md#phase-3-botfather-and-external-bot-delivery) —
  scoped commands, evidence and pending runtime acceptance.

## Administrative oversight (V101)

ADMIN staff govern external bots through `/api/v1/admin/bots` and the admin-web
`/bots` page. Reads expose registry metadata, owner link, real command/install
counts and safe delivery health (webhook endpoints lose query/fragment/userinfo;
token hashes and secrets never leave the server). `disable`, `enable` and
`revoke-credentials` require step-up purpose `BOT_GOVERNANCE`, re-check the live
ADMIN role under lock, fence delivery leases and (for disable/revoke) drop every
pending `READY`/`CLAIMED` update. An administrative block lives in
`bots.admin_disabled_at/by/reason`, separate from the owner's `enabled` switch:
owner `PATCH /api/v1/bots/me/{id}` with `enabled=true` returns
`403 BOT_UNAVAILABLE` until an ADMIN clears the block. Credential revocation
clears `token_hash` and increments credential/delivery generations; the owner
recovers only by rotating the token. Built-in bots are read-only and all
governance mutations are audited (`BOT_DISABLE`, `BOT_ENABLE`,
`BOT_CREDENTIAL_REVOKE`).

## Trust boundaries and actors

| Boundary | Principal | Notes |
|---|---|---|
| Owner management (`/api/v1/bots/me`) | Human JWT | Current active HUMAN owner; owner isolation; no-store responses. |
| Bot API (`/api/v1/bot-api`) | Bot token header only | `X-NexaChat-Bot-Token`; isolated `@Order(1)` security chain; no human JWT/STOMP privileges. |
| Conversation registration/discovery (`/api/v1/bots`, `/api/v1/conversations/{id}/bots`) | Human JWT | Existing membership/role/E2EE/own-block rules plus discovery/install quotas. |
| Outbound webhook delivery | Server → public HTTPS receiver | Public destination only; receiver authenticates `X-NexaChat-Bot-Api-Secret-Token`. |

The bot identity is a **BOT account** (`users.account_kind = 'BOT'`), suspended
and credential-free: it has no phone, email, password, verified email, human
membership, contact/block relationship, device token or E2EE device. It cannot
become a human JWT principal. `account_kind` is immutable after insert and the
V100 triggers enforce those rules.

## Data model (Flyway V100)

`V100__dynamic_bot_registry.sql` creates the complete real schema; later plans do
not project tables that do not exist. V98/V99 remain immutable.

| Object | Contract |
|---|---|
| `users.account_kind` | `HUMAN`/`BOT` NOT NULL default `HUMAN`; immutable; built-ins backfilled to `BOT`. BOT rows require suspension and carry no human credentials/privileges; `role='USER'`, presence/seen false. |
| `bots` | UUID PK/FK `users(id)`, `owner_id` HUMAN nullable only for BUILTIN, `kind` BUILTIN/EXTERNAL, normalized `username` unique including tombstones (`^[a-z][a-z0-9_]{4,31}$` and ending `bot`), `description` ≤512, `enabled`, `deleted_at`, `metadata_version`, `token_hash` 32 bytes or NULL, `credential_generation`, `delivery_generation`, `next_update_id` default 0, `poll_ack_offset` default 0, `created_at`. |
| `bot_commands` | PK `(bot_id, command)`, unique `position` per bot, command `^[a-z0-9_]{1,32}$`, description 1–256, `usage_suffix` ≤128, at most 100 rows per bot; server derives `/command@username` + suffix. Built-in command rows are seeded exactly as `BotCatalog` defines. |
| `conversation_bots` | FK to `bots`; `installation_epoch` UUID regenerated on install/reinstall; max 32 installs per conversation under the conversation lock; unavailable/deleted bots remain removable. |
| `conversation_members` | `membership_epoch` UUID regenerated on insert/rejoin; BOT rows are rejected by trigger. |
| `bot_updates` | PK `(bot_id, update_id)`, unique `(bot_id, source_message_id)`; stores source/chat/sender references, `source_revision`, `installation_epoch`, `requester_membership_epoch`, state `READY`/`CLAIMED`/`ACKED`/`DROPPED`, attempts/next-attempt, lease/claim generation, drop reason, `created_at`/`expires_at`. It stores references/revisions/epochs only, never message plaintext snapshots. |
| `bot_dispatch_config` | One row per bot/FK: `mode` `POLLING`/`WEBHOOK`, poll lease UUID/until, `webhook_url` ≤2048, AES-GCM ciphertext/nonce/key-version, last success/error/safe code/next retry. Authoritative delivery generation lives on `bots`. |
| `bot_credential_operations` | `(owner_id, operation_id UUID)` PK, operation `CREATE`/`ROTATE`, 32-byte request fingerprint, bot id/generation; no raw token is stored. |

Indexes cover owner `(created_at,id)`, username keyset, command order, installs
by bot/chat, update `(bot,state,id)`, READY next-attempt, update expiry and
source lookup. Sorted `FOR SHARE` triggers guard credential/roster/contact/block/
installation references; the database locks referenced user parents in UUID
order before cross-table validation. PostgreSQL cross-table rules are triggers,
not fake CHECK constraints.

Tombstoning keeps `users`/history/username; delete revokes credentials, fences
delivery generations, drops pending rows and clears webhook secret/config
without deleting messages or parent FKs. Credits, device/session/contact/human
roster tables never accept BOT accounts.

## Ownership and canonical lock order

**Canonical order:**

`users (sorted UUID) → sender/client advisory (if send) → bot rows (sorted UUID)
→ conversations (sorted UUID) → messages → updates`

- Lock the bot row **before** the conversation (`C`), increment
  `next_update_id` only after current conversation/source admission, and keep
  the bot lock through source commit. This prevents a late low-ID update from
  committing after a higher ID.
- Readers lock users `FOR SHARE`; block/unblock writers use sorted
  `FOR NO KEY UPDATE`, which conflicts with `FOR SHARE` readers. `FOR KEY SHARE`
  alone is insufficient.
- Owner profile/name updates take appropriate user write parents before bot
  locks; no `SHARE → UPDATE` upgrade after a bot lock.
- Source/poll/materializer capture bounded parent + bot sets **before** locks.
  After the conversation lock they compare current installed sets/epochs; a
  missing parent or newly installed bot rolls back admission rather than locking
  a newly discovered parent after `C`.
- `MessageSendDispatcher.send(UUID, UUID, SendMessageRequest)` runs outside a
  transaction. Attempt 1 calls the proxied `@Transactional
  MessageService.sendStrictAdmission`; an admission-set mismatch rolls back and
  attempt 2 calls the proxied existing `@Transactional send` with a fresh capture.
  Both share one private send core; at most two total attempts. REST and STOMP
  use this dispatcher.
- Internal `GroupService`/`REQUIRED` callers keep `REQUIRED` atomicity: a normal
  human source plus deterministic unavailable-routing `SYSTEM` notice commits
  atomically on an admission-set mismatch; there is no `REQUIRES_NEW` or
  self-proxy retry.
- V100 generic triggers lock their referenced `users` parents sorted `FOR SHARE`
  in the same statement as the kind check.

## Owner API — human JWT, camelCase

Prefix `/api/v1/bots/me`. Every call re-checks the current active HUMAN owner;
other-owner, built-in or deleted bots return `404 BOT_NOT_FOUND`. Responses are
no-store through `SecurityHeadersFilter`; only create/rotate return a raw token,
and only in the first successful operation response.

| Method and route | Request | Success | Principal errors |
|---|---|---|---|
| `GET /api/v1/bots/me?limit=20&cursor=` | `limit` 1–50 (default 20), opaque keyset cursor | `200` `OwnerBotPage{items,nextCursor}` | `400 VALIDATION_FAILED` |
| `POST /api/v1/bots/me` | `{username, displayName, description}` + `Idempotency-Key: <uuid>` | `201` `FreshBotCredential{bot,token,credentialGeneration}` | `400 VALIDATION_FAILED`, `409 BOT_USERNAME_TAKEN`, `409 TOKEN_ALREADY_ISSUED`, `409 BOT_IDEMPOTENCY_CONFLICT` |
| `GET /api/v1/bots/me/{id}` | — | `200` `OwnerBotDto` | `404 BOT_NOT_FOUND` |
| `PATCH /api/v1/bots/me/{id}` | `{displayName?, description?, enabled?}` | `200` `OwnerBotDto` | `400 VALIDATION_FAILED`, `404 BOT_NOT_FOUND` |
| `PUT /api/v1/bots/me/{id}/commands` | `{commands:[{command,description,usageSuffix?}]}` | `200` `CommandsDto{commands,metadataVersion}` (atomic replace) | `400 VALIDATION_FAILED`, `404 BOT_NOT_FOUND` |
| `POST /api/v1/bots/me/{id}/token/rotate` | — + `Idempotency-Key: <uuid>` | `200` `FreshBotCredential` | `409 TOKEN_ALREADY_ISSUED`, `409 BOT_IDEMPOTENCY_CONFLICT` |
| `DELETE /api/v1/bots/me/{id}/token` | — | `200` `OwnerBotDto` (`credentialActive=false`) | `404 BOT_NOT_FOUND` |
| `DELETE /api/v1/bots/me/{id}` | — | `204` empty | `404 BOT_NOT_FOUND` |
| `PUT /api/v1/bots/me/{id}/webhook` | `{url, secretAction: KEEP\|REPLACE\|CLEAR, secretToken?, dropPendingUpdates=false}` | `200` `DeliveryDto` | `400 VALIDATION_FAILED`, `503 BOT_WEBHOOK_KEY_MISSING` |
| `DELETE /api/v1/bots/me/{id}/webhook?dropPendingUpdates=false` | — | `200` `DeliveryDto` (`mode=POLLING`) | `404 BOT_NOT_FOUND` |
| `GET /api/v1/bots/me/{id}/delivery` | — | `200` `DeliveryDto` | `404 BOT_NOT_FOUND` |

Validation and limits:

- Username `^[a-z][a-z0-9_]{4,31}$`, normalized lowercase, immutable, must end
  in `bot`; uniqueness includes tombstones. `displayName` 1–60; `description`
  0–512. Owner quota: 20 non-deleted owned bots under the owner write lock.
- `OwnerBotDto = {id, username, displayName, description, enabled, commands,
  metadataVersion, credentialActive, credentialGeneration, createdAt, delivery,
  adminDisabled, adminDisabledReason}`.
  Commands are `{command, description, usage}` (owner camelCase DTO);
  storage limits are command `^[a-z0-9_]{1,32}$`, description 1–256,
  `usageSuffix` ≤128 codepoints, ≤100 unique commands. Replacing commands is
  atomic and bumps `metadataVersion`; invalid replacements leave the old set.
- `DeliveryDto = {mode, url, secretConfigured, pendingUpdateCount,
  inFlightCount, lastSuccessAt, lastErrorAt, lastErrorCode, nextRetryAt,
  generation}`. Counts come from real READY/CLAIMED rows within TTL (not
  ACKED/DROPPED); in-flight means a valid lease. In POLLING mode `url=null`;
  time/error fields are nullable. Only safe error codes are exposed — never a
  receiver body, secret, hash or ciphertext.
- General owner/bot JSON bodies are bounded to **64 KiB** raw bytes. Only
  `PUT /api/v1/bots/me/{id}/commands` and Bot API `setMyCommands` accept a raw
  serialized UTF-8 JSON body up to **512 KiB** (524,288 bytes), counting
  whitespace and escapes before parsing. The 512 KiB bound covers 100
  worst-case escaped supplementary-codepoint rows; 256 KiB would not. Parser
  depth 16, string length 16,384, number length 64, name length 64, duplicate
  key detection and trailing-token rejection are enforced. Oversize returns
  `413 PAYLOAD_TOO_LARGE`; unknown fields return `400 UNSUPPORTED_FIELD`;
  malformed/constraint violations return `400 VALIDATION_FAILED`.

### One-time token and mutation reconciliation

- Format: `nxb_<UUID>.<base64url-secret>`, 32-byte `SecureRandom` secret.
  Only SHA-256 of the full token is stored; comparison is constant-time over a
  fixed 32 bytes. There is no credential cache, JWT or password fallback.
- The raw token appears only in the first `201`/`200` `FreshBotCredential`
  response with `Cache-Control: no-store`. Do not log, store in local
  persistence or retry a create/rotate blindly.
- Create/rotate require a fresh `Idempotency-Key` UUID. Replaying the **same**
  operation id and matching request fingerprint returns `409 TOKEN_ALREADY_ISSUED`
  with safe `details.botId`; a different operation or fingerprint returns
  `409 BOT_IDEMPOTENCY_CONFLICT`. A lost receipt is reconciled by fetching the
  bot (`GET /me/{id}` or page list) and performing an **explicit** new rotate
  with a new operation key; there is no auto-retry of a mutation.
- Rotate/revoke/delete re-check the current token and generation under locks and
  increment credential and/or delivery generations, fencing poll leases and
  in-flight claims. Revoke preserves pending updates; delete drops pending and
  clears webhook config/secret.
- The owner Bot API `setMyCommands`/`getMyCommands`/`deleteMyCommands` operate
  on the same persistent command table as the owner API, under the same
  users → bot lock order and current credential/owner checks.

## Catalog, discovery and installed metadata

- **Legacy catalog** `GET /api/v1/bots` stays `BotDto[]` capped at 50. Available
  built-ins come first (`helper_bot`, `dice_bot` in built-in id order), then
  other bots ordered by `(username,id)`. `BotDto = {id, username, displayName,
  description, installed, commands}`; additive `kind`, `enabled` and
  `metadataVersion` fields are present.
- **Discovery** `GET /api/v1/bots/discover?q=&limit=20&cursor=` returns
  `BotPage{items,nextCursor}`. `q` is a 0–32 character username prefix
  (trimmed/lowercased, escaped `LIKE`); `limit` 1–50 (default 20); keyset
  `(username,id)`. Cursors are opaque and bound to the normalized `q`; a
  malformed or mismatched cursor is `400 VALIDATION_FAILED`.
- **Conversation bots** `GET /api/v1/conversations/{id}/bots` returns
  `ConversationBotsDto{bots,canManage,available,unavailableReason}` where
  `bots` is the complete confirmed installed set (≤32 dynamic plus uninstalled
  built-in profiles) with current commands and metadata. Installed rows for
  unavailable/deleted bots remain removable. Boundary fields are additive
  (`kind`, `enabled`, `metadataVersion`) while the legacy fields stay.
- `PUT`/`DELETE /api/v1/conversations/{id}/bots/{username}` keep existing
  manager/member/E2EE/own-block semantics and return the complete confirmed set.
  Install checks current role/group-admin, E2EE, caller's own block and the
  32-bot quota under sorted users → bots → conversation locks; reinstall creates
  a fresh `installation_epoch`. Unavailable statuses stay `E2EE` or `BLOCKED`.
- Discovery pages never replace installed state or slash suggestions. Installed
  help/suggestions are derived from complete confirmed installed metadata.
- Owner command/profile saves bump metadata revision; Android refetches on
  resume and when that revision changes. Slash typing stays local — no network
  request per letter. Peer blocks remain concealed: the caller's own block is
  surfaced as `BLOCKED`, while a peer's private block only suppresses delivery
  internally.

## Bot API — isolated principal, POST snake_case

Base prefix `/api/v1/bot-api`. Every method is **POST** with
`Content-Type: application/json`. Credential header: exactly one
`X-NexaChat-Bot-Token`. Requests containing `Authorization`, a duplicate token
header, or query/path credential keys (`token`, `access_token`, `bot_token`,
`api_token`, `secret_token`) are rejected with `401 BOT_TOKEN_INVALID`. The
isolated `@Order(1)` chain does not carry human JWT authority; the default human
chain starts at `@Order(2)` and the JWT filter skips this prefix. Bot
authentication is re-checked per request against the current token digest,
credential generation and owner state (no cache).

| POST method | Input | `result` |
|---|---|---|
| `POST /api/v1/bot-api/getMe` | `{}` | `{id, username, display_name, is_bot:true, commands}` |
| `POST /api/v1/bot-api/getUpdates` | `{offset?, limit? 1..100 default 100, timeout? 0..30 default 0}` | `Update[]` ascending |
| `POST /api/v1/bot-api/sendMessage` | `{chat_id:UUID, text, source_update_id:int64, reply_to_message_id:UUID, client_message_id:UUID}` | `BotMessage` |
| `POST /api/v1/bot-api/setMyCommands` | `{commands:[{command,description,usage_suffix?}]}` | `true` |
| `POST /api/v1/bot-api/getMyCommands` | `{}` | `[{command,description,usage_suffix}]` |
| `POST /api/v1/bot-api/deleteMyCommands` | `{}` | `true` |
| `POST /api/v1/bot-api/setWebhook` | `{url, secret_token?, drop_pending_updates?}` | `true` |
| `POST /api/v1/bot-api/deleteWebhook` | `{drop_pending_updates?}` | `true` |
| `POST /api/v1/bot-api/getWebhookInfo` | `{}` | `{url, pending_update_count, max_connections:1, last_error_date?, last_error_message?, secret_configured, generation}` |

Every Bot API path rejects non-POST methods (`GET`, `HEAD`, `PUT`, `PATCH`,
`DELETE`, `OPTIONS`) with the Bot API error envelope `405 METHOD_NOT_ALLOWED`;
`TRACE` is rejected with `400` by Spring Security's `StrictHttpFirewall` before
the bot chain runs. Unknown fields (including camelCase aliases and
Telegram-only fields such as `parse_mode`, `entities`, `scope`,
`language_code`, `allowed_updates`, custom certificates or IP overrides) are
rejected as `400 UNSUPPORTED_FIELD`; GET/form/multipart/media are not
supported (`400 VALIDATION_FAILED` for non-JSON content; `415
UNSUPPORTED_MEDIA_TYPE` where applicable). Strict parsing applies to all
methods, including `{}`-only methods.

### Envelopes, DTOs and integer handling

- Success: `{ "ok": true, "result": <result> }` with `Cache-Control: no-store`.
- Failure: `{ "ok": false, "error_code": <HTTP status>, "code": <code>,
  "description": <safe text>, "parameters"?: {...} }` with the actual HTTP
  status and `Cache-Control: no-store`. Rate-limit/queue-full errors include
  `parameters.retry_after` and the HTTP `Retry-After` header (bounded seconds).
  All success/error paths are no-store; headers, bodies, logs and APM never
  contain secrets or tokens.
- `Update = {update_id, message:{message_id, chat:{id,type:direct|group},
  from:{id,display_name}, date:UnixSeconds, text, command?:{name,
  target_username, arguments}}}`. It never contains phone, email, roster,
  quoted history or attachments.
- `BotMessage = {message_id, chat:{id,type}, from:{id,is_bot:true,username,
  display_name}, date, text, reply_to_message_id, seq}`.
- `int64` fields are JSON integers (Java `Long`/Python `int`). JavaScript
  clients must use a lossless parser or `BigInt` strategy rather than native
  `Number` for large update ids.
- Snake_case bot DTOs (above) are distinct from camelCase owner DTOs
  (`OwnerBotDto`, `DeliveryDto`, `CommandsDto`). Do not reuse one casing for the
  other.

Error inventory (bot envelope unless noted):

| Status | Codes |
|---|---|
| 400 | `VALIDATION_FAILED`, `UNSUPPORTED_FIELD`, `BOT_OFFSET_INVALID` |
| 401 | `BOT_TOKEN_INVALID` (missing, malformed, revoked, stale generation or wrong path/header all share the generic response) |
| 403 | `BOT_UNAVAILABLE`, `BOT_CHAT_UNAVAILABLE` (no peer-block detail) |
| 404 | `BOT_NOT_FOUND` (owner API), `BOT_SOURCE_NOT_FOUND` |
| 405 | `METHOD_NOT_ALLOWED` |
| 409 | `BOT_USERNAME_TAKEN`, `TOKEN_ALREADY_ISSUED`, `BOT_IDEMPOTENCY_CONFLICT`, `BOT_WEBHOOK_ACTIVE`, `BOT_POLL_CONFLICT`, `BOT_DELIVERY_CHANGED` |
| 413 | `PAYLOAD_TOO_LARGE` (owner/bot request body over its byte bound) |
| 415 | `UNSUPPORTED_MEDIA_TYPE` |
| 429 | `RATE_LIMITED`, `BOT_QUEUE_FULL` with safe `retry_after`/`Retry-After` |
| 503 | `BOT_WEBHOOK_KEY_MISSING`, `BOT_DELIVERY_CAPACITY` |

Owner API errors use the existing `{error:{code,message,details?}}` envelope
(e.g. `400 VALIDATION_FAILED`, `401 UNAUTHORIZED`, `404 BOT_NOT_FOUND`,
`409 BOT_USERNAME_TAKEN`/`TOKEN_ALREADY_ISSUED`/`BOT_IDEMPOTENCY_CONFLICT`,
`413 PAYLOAD_TOO_LARGE`, `429 RATE_LIMITED`, `503 BOT_WEBHOOK_KEY_MISSING`).
The `TOKEN_ALREADY_ISSUED` detail carries `botId`; quota errors carry
`field/reason/limit` details instead of inventing a UI-only wire code.

## Commands, routing, admission and restricted replies

- Commands are authoritative persistent rows: owners and Bot API commands mutate
  the same table; catalog/help/suggestions/routing read current definitions.
  Built-in behavior and seeded command metadata remain; pure built-in routing
  follows the existing `BotCommands` path.
- Source/update creation is atomic with an eligible human plain `TEXT` send;
  there is no HTTP or `AFTER_COMMIT` enqueue. Only newly created eligible human
  messages queue. Each external qualified command is captured even if its
  advertised command metadata is empty or unknown. Ambiguous mixed/external
  routing writes a deterministic `SYSTEM` notice with actor/source/key instead
  of impersonating an external bot; bot replies never recursively create
  updates.
- Queue bounds: 10,000 pending updates per bot; when full the human source is
  preserved and a deterministic busy notice is written. TTL is
  `min(source expiry, 24h)`; cleanup removes at most 200 expired rows per
  tick. `ACKED` rows retain their reply capability until TTL; `DROPPED` rows
  cannot reply.
- Fresh admission validates the current credential generation/token, owner
  active, bot enabled/not deleted, `installation_epoch`, source revision/plain
  eligibility/not suppressed/recalled/deleted/expired, original requester
  `membership_epoch`, DIRECT both-direction blocks, and E2EE off. Reinstall or
  leave/rejoin cannot resurrect an old capability.
- `sendMessage` runs those current guards **before** dedup replay. It requires
  exact bot/chat/source/reply references, `text` 1–4096 Unicode codepoints and
  attributed content ≤10,000 UTF-16 units. The same `client_message_id` with a
  different fingerprint is `409 BOT_IDEMPOTENCY_CONFLICT`; an identical retry
  returns the stored message. The restricted writer shares the normal
  seq/`change_version`/history/inbox/disappearing-timer/`AFTER_COMMIT` event
  path but grants a bot no human roster/read/streak/presence credit and does not
  create recursive updates.
- Delivery policy changes (block, revoke, token rotate, mode change) committed
  before fresh publication admission prevent newly queued/claimed publication.
  Already-admitted bytes may still arrive after a later revoke/recall; delivery
  cannot retract bytes already on the wire.

## Polling contract

`POST /api/v1/bot-api/getUpdates` is bounded long polling:

- Timeout 0–30 seconds (`DeferredResult` carries explicit `(timeout + 5s)` timeout
  with an empty `200` fallback so Spring async timeout never returns `503`),
  limit 1–100, up to 100 waiting pollers per instance
  (`503 BOT_DELIVERY_CAPACITY` beyond that), rate 120 admissions per minute per
  bot. Waiting uses a bounded single daemon scheduler with **no** database
  connection, transaction or row lock held while waiting.
- Permanently ineligible `READY` rows (`BOT_SOURCE_NOT_FOUND` /
  `BOT_CHAT_UNAVAILABLE`) are dropped during selection (`source_ineligible` /
  `chat_unavailable`) so they never head-of-line starve newer updates, while
  transient `BOT_TOKEN_INVALID` / `BOT_UNAVAILABLE` errors remain pending.
- Exclusive durable poll lease: UUID plus generation in `bot_dispatch_config`, held for
  `timeout + 10s` even when timeout is 0. A second poller gets
  `409 BOT_POLL_CONFLICT`; the lease is released conditionally on that UUID on
  cancel/error/completion and an expired lease is safely reclaimed. A periodic
  database refresh handles restarts/other replicas; the local
  `MessageCreatedEvent` listener is only a best-effort wakeup.
- Offset semantics: omitted or `0` selects the earliest unacknowledged; an
  explicit positive offset ACKs rows `< offset` monotonically and never
  resurrects ACKED/DROPPED rows. A negative offset or an offset greater than
  `next_update_id + 1` returns `400 BOT_OFFSET_INVALID`. Returned updates are
  never implicitly ACKed; returned data stays replayable until a later explicit
  offset or TTL expiry. Lower offsets never move the ACK backwards.
- Selection re-validates current credential/owner/mode/generation/lease before
  publication, then locks only captured parents (`users FOR SHARE → bot FOR
  SHARE → conversations FOR SHARE`) and materializes minimal updates from
  current state. A mode change returns `409 BOT_WEBHOOK_ACTIVE`/generation
  conflict; a stale token returns `401`.
- **Returned-prefix ACK contract** (the runnable example implements this):

  After each ordered `getUpdates` result, process and persist completion for the
  returned **ascending prefix**, then set the next offset to the maximum
  completed returned `update_id + 1`. Numeric gaps are allowed because the
  server omits terminal `ACKED`/`DROPPED`/expired rows: a returned batch `[2, 4]`
  with 1 and 3 omitted can complete to offset `5`. If 2 fails and 4 completes,
  persist 4's completion but never ACK 4 — the next offset stays before 2; if 2
  completes and 4 fails, advance only to `3`. Persist completion, stable reply
  UUID/payload and next offset before the next request. A lost reply response
  or restart retries the same `client_message_id` and payload, so the API
  returns the stored reply without duplicating it.

## Webhook configuration and delivery

### Configuration and exclusive modes

Polling and webhook modes are exclusive per bot (`bot_dispatch_config.mode`). Switching
to WEBHOOK requires a valid public HTTPS URL and a configured secret; first
configuration requires a secret. Owner `PUT` uses `secretAction`
`KEEP`/`REPLACE`/`CLEAR`: `REPLACE` requires a valid `secretToken`, `KEEP`/
`CLEAR` must omit it. Bot API `setWebhook` omits `secret_token` to keep, supplies
a valid value to replace, or sends an empty `url` to delete the webhook and
return to POLLING. Secret format: `[A-Za-z0-9_-]{1,256}`. Outbound deliveries send:
- `X-NexaChat-Bot-Api-Secret-Token` (raw secret for backwards compatibility)
- `X-NexaChat-Webhook-Event` (`update` or `ping`)
- `X-NexaChat-Bot-Id` (bot UUID)
- `X-NexaChat-Webhook-Delivery` (fresh delivery UUID per attempt)
- `X-NexaChat-Webhook-Attempt` (1-indexed attempt count)
- `X-NexaChat-Webhook-Timestamp` (Unix seconds)
- `X-NexaChat-Webhook-Signature-256` (`sha256=<hex>` HMAC-SHA256 over `"<timestamp>.<rawBody>"`)

Using `secretAction: "CLEAR"` keeps the bot in `WEBHOOK` mode, **pauses delivery
(fail-closed)**, and retains pending updates until a new secret is set or the
bot switches back to `POLLING`. Owners can trigger a signed `ping` check with
`POST /api/v1/bots/me/{id}/webhook/test` (10/min per owner+bot, no DB
transaction during HTTPS, no queue or status mutation).

Every configuration/delete mutation bumps the authoritative
`bots.delivery_generation`, clears poll leases, resets unacknowledged `CLAIMED`
rows to `READY`, clears stale error status columns (and clears `last_success_at`
when returning to `POLLING`), resets retry backoff on pending `READY` rows so a
repaired webhook retries immediately, and fences in-flight leases/generations. Pending rows are
preserved unless `drop_pending_updates`/`dropPendingUpdates=true`, which drops
them with the safe reason. `409 BOT_DELIVERY_CHANGED` reports a stale
generation/config; `409 BOT_WEBHOOK_ACTIVE` blocks polling while webhook mode is
active. `getWebhookInfo` returns the URL (empty in polling), real pending count,
`max_connections:1`, last safe error fields, `secret_configured` and
`generation`, never secret material.

### Stable encryption key

- Webhook secrets are stored as AES-GCM ciphertext with a fresh 12-byte nonce,
  128-bit tag, and AAD binding `(botId, keyVersion)`. Key material is a
  **32-byte base64** key supplied by the environment variable
  `NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY`; the same key must be configured on
  every replica. There is no sample key in the repository and no random, JWT or
  plaintext fallback.
- An unset/blank key keeps polling, replies and safe status usable, while
  webhook configuration returns `503 BOT_WEBHOOK_KEY_MISSING` and the webhook
  worker fails closed (claims no rows; pending retained). A supplied malformed
  key or wrong decoded length fails startup. A wrong runtime key cannot decrypt
  stored secrets; delivery fails closed and retries with a safe code.
- Key rotation/re-encryption is an operator maintenance procedure: schedule a
  worker pause, deploy the new stable 32-byte key to all replicas, then
  re-encrypt or replace each bot's webhook secret (for example by
  `secretAction=REPLACE`/`setWebhook` with the secret) before resuming
  delivery. There is no implicit re-encryption of old ciphertext; keep
  `keyVersion` consistent with the deployment. Never print the key or include
  it in logs/status; `toString` redacts it.

### Destination policy (SSRF and DNS)

- URL ≤2048 characters; public HTTPS only on ports 443 or 8443; canonical IDN
  ASCII hostname; reject userinfo, query, fragment, IP literals, numeric or
  obfuscated hosts, local/special hostnames.
- DNS lookup: 2 cooperative threads, bounded queue, 2-second deadline, at most
  8 answers; timeout/overflow/interrupt fails closed without spawning
  unbounded threads. Reject the destination if **any** answer is
  private/link-local/loopback/multicast/reserved/documentation/shared/benchmark/
  special, including IPv4-mapped, NAT64/transition, Teredo and 6to4 forms.
  Freeze the validated addresses into a pinned resolver.
- Preserve the original host URI, Host header, TLS SNI and certificate
  hostname verification (`TLS 1.2/1.3`, default hostname verifier). No
  redirects, environment/system proxy routing, cookies, compression, automatic
  transport retries, shared connection pool, trust-all or production
  private-address override. No redirect following; no trusting a second DNS
  answer after validation.

### Bounded transport and dependencies

- Resolved dependencies: `org.apache.httpcomponents.client5:httpclient5:5.6.6`
  with `httpcore5` and `httpcore5-h2` **5.4.4**, explicitly coordinated in
  `server/pom.xml` while keeping Spring Boot unchanged. Advisory disposition
  (CVE-2026-64607, CVE-2026-71290, CVE-2026-54399 fixed-version notes, OSV
  query caveat and retained slopcheck warning) is recorded in
  [bot-webhook-dependency.md](../quality/bot-webhook-dependency.md); it is an
  advisory record, not a future-runtime proof.
- Per-attempt bounds: pool 1s, connect 2s, TLS handshake 2s, read 4s, total
  10s; request 64 KiB, response 4 KiB; headers 16 KiB / 64 entries / 8 KiB line;
  global concurrency 4; watchdog cancellation closes in-flight requests.
  Receiver bodies and secrets are never returned or logged; only bounded safe
  codes/status are exposed.

### Worker semantics, retries and at-least-once

- One in-flight update per bot, global concurrency `nexachat.bot.delivery.http.global-concurrency`
  (default 4; Render Free uses 2), fair head ordering by
  `COALESCE(lease_until, next_attempt_at), update_id, bot_id`, oldest `READY`
  head only (never skip a younger row past a backoff head). Expired TTL cleanup
  still executes even when `NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY` is blank. Claim is bot-level
  `FOR NO KEY UPDATE SKIP LOCKED` plus head `FOR UPDATE`; lease 30 seconds.
  Active leases are respected; an expired `CLAIMED` lease is reclaimed with a
  new lease UUID and incremented claim generation.
- Flow: capture bounded parents → claim → bounded DNS preparation outside any
  transaction → fresh locked publication admission (current owner/token,
  mode/config/secret/generation/lease/source/install/membership/block/E2EE and
  revision/expiry) → JSON serialize/decrypt → HTTP outside a transaction → ACK
  only on 2xx with exact lease UUID + claim generation + delivery generation
  predicates. A stale 2xx or failure cannot change a newer generation.
- Delivery is **at-least-once**. Retry delay is
  `min(300s, 2^min(attempt,8))` plus bounded jitter; HTTP 429 `Retry-After` is
  honored and capped at the retry maximum (≤300s); retries continue until TTL
  with no silent give-up. Missing key/secret, suspended owner, revoked token or
  POLLING mode are eligibility exclusions that retain pending rows; policy/source
  failures committed before admission drop with a fenced safe reason. Receivers
  must durably deduplicate by `(bot_id, update_id)`.
- Already admitted bytes may reach the receiver after a later policy change;
  delivery admission cannot retract bytes in flight. The Auth/credential fence
  still rejects stale reply attempts.

## Configuration reference

| Setting | Default | Meaning |
|---|---|---|
| `NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY` | blank | Base64 of exactly 32 random bytes for webhook secret AES-GCM; same on all replicas; blank allows poll/reply and fails webhook config closed; malformed supplied key fails startup; never commit a real value. |
| `nexachat.bot.delivery.dns.threads` | `2` | Bounded DNS worker threads (1–2). |
| `nexachat.bot.delivery.dns.queue-capacity` | `16` | DNS lookup queue (1–64). |
| `nexachat.bot.delivery.dns.timeout-ms` | `2000` | DNS deadline (100–5000 ms). |
| `nexachat.bot.delivery.dns.max-answers` | `8` | Maximum answers checked (1–8). |
| `nexachat.bot.delivery.http.*` | see above | Validated pool/connect/TLS/read/total deadlines, concurrency 4, request 64 KiB, response 4 KiB, header caps. |
| `nexachat.bot.delivery.worker.lease-seconds` | `30` | Webhook claim lease (5–120s). |
| `nexachat.bot.delivery.worker.retry-max-seconds` | `300` | Retry/Retry-After cap (1–300s). |
| `nexachat.bot.delivery.worker.ttl-hours` | `24` | Update retention ceiling (1–24h). |
| `nexachat.bot.delivery.worker.cleanup-limit` | `200` | Expired rows cleaned per tick (1–200). |
| `nexachat.bot.delivery.encryption.key-version` | `1` | AAD key version (positive); keep aligned with deployment. |
| `nexachat.bot.poll.refresh-ms` / `cleanup-ms` | `500` / `60000` | Poll refresh and bounded TTL cleanup cadence. |

`NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY` is documented with a blank value in
`.env.example`, configured with `sync: false` in `render.yaml` (never
`generateValue: true`, because Render shares PostgreSQL with the primary Azure
API and all replicas must share one identical key), and injected into the `app`
service in `docker-compose.yml`
(`NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY: ${NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY:-}`);
the shared compose/env files are staged selectively by the root workflow. Do
not place real keys in documentation, examples, images or git history.
`application-render.yml` tunes Render Free with `nexachat.bot.poll.refresh-ms: 1000`,
`cleanup-ms: 300000`, `nexachat.bot.delivery.http.global-concurrency: 2`, and
`nexachat.bot.delivery.worker.tick-ms: 1500`.

## Android consumption contract

The Android owner namespace is `com.nexachat.feature.bot.owner` using the normal
owner-JWT Retrofit/Hilt stack:
`MyBotsApi`/`OwnerBotDtos`/`MyBotsRepository`/`RetrofitMyBotsRepository`/
`MyBotsViewModel`/`BotCommandsEditorRules`. `GET /api/v1/bots/me` pages,
create/rotate one-time `FreshBotCredential`, 100-row native command editing and
delivery/secret configuration follow the camelCase owner routes above.

- `FreshTokenEvent` is consumed once in RAM; raw tokens are never saved to
  SavedState/Bundle/Room/preferences/cache/logs/`toString`. The receipt uses
  secure-window leases and `saveEnabled=false`/`freezesText=false`; sensitive
  clipboard is best-effort and cleared at 120s only when still owned.
- Webhook secret editing uses `saveEnabled=false`, no autofill/personalized
  suggestions, a parent save-from restore opt-out and leased secure visibility;
  editor/draft/request/listener references clear on background/tab-exit/
  destroy/session/success/**failure**, while non-secret URL/mode/profile/commands
  drafts remain. Invalid or uncertain create/rotate shows explicit
  reconcile/retry state; no automatic mutation retry.
- Conversation discovery/installed metadata: Installed uses confirmed installed
  metadata only; Discover pages are separate and merged by UUID; owner
  metadata revision and host resume invalidate/refetch complete metadata;
  slash commands are filtered locally (no per-keystroke traffic) and selection
  never auto-sends or auto-enables. Exact EN/VI copy/tokens and UI layout
  contracts are defined in `03-UI-SPEC.md` and enforced by
  `tools/checks/check-botfather-ui-contract.py`.

## Examples and verification

- Runnable examples and state/mode/dedup/security usage:
  [tools/bot-examples/README.md](../../tools/bot-examples/README.md).
- Scoped commands, current evidence, failure/recovery history and pending
  device/02-UAT limits: [testing.md](../quality/testing.md#phase-3-botfather-and-external-bot-delivery).
- Static contract gates: `check-api-contract.py`, `check-markdown-links.py`,
  `check-android-strings.py`, `check-botfather-ui-contract.py`; scoped
  server/Android tests and current debug APK are recorded in the Phase 3 GSD
  summaries under `.planning/phases/03-botfather-and-external-bot-delivery/`.
- Runtime acceptance limits stay pending: device/emulator flows (light/night,
  portrait/landscape, IME/keyboard, 200% font, TalkBack/DPAD, state restoration,
  clipboard/background expiry and real backend flows) and both Phase 2
  `02-UAT.md` groups have no device pass; JVM/APK/source checks do not certify
  device behavior. No deployment, real messages, push or PR was performed.
