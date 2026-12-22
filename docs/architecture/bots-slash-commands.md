# Bots + Slash Commands

NexaChat provides two built-in bots in ordinary direct and group conversations.
Users explicitly enable bots per chat; bots process slash commands rather than
reading chat history. The Android interface is available in English and Vietnamese.

## Use a bot

1. Open a chat, open its overflow menu and select **Bots**.
2. Select **Enable bot**. Direct-chat members can manage bots; group admins manage
   bots, while other group members can use enabled bots.
3. Type `/` in the composer and choose a command, or open the bot's **Commands**
   and select **Use command**. Selection fills the composer without sending.
4. Add arguments and send through the normal message/offline transport. The reply
   is a persisted chat message labeled with the bot's name and `@username`.

**Disable bot** is immediate and reversible. It prevents subsequent command
processing; previously committed replies remain in history. The slash panel has
separate no-enabled-bot and no-matching-command states with **Open Bots** actions.
Uninstalled or unavailable bots cannot insert commands from their help screen.

| Bot | Commands | Examples |
|---|---|---|
| `helper_bot` — Helper Bot | `start`, `help`, `echo`, `time` | `/help@helper_bot`, `/echo@helper_bot Xin chào`, `/time@helper_bot` |
| `dice_bot` — Dice Bot | `start`, `help`, `roll` | `/help@dice_bot`, `/roll@dice_bot`, `/roll@dice_bot 20` |

`/time` uses the source message's creation instant in UTC. `/roll` defaults to six
sides and accepts integer sides 2–100. Its result is derived from the source UUID,
so retrying the same message does not reroll. It is a convenience die, not a source
of cryptographic randomness. `/echo` preserves Unicode and argument whitespace.

## Routing and availability

- Commands occupy the first token at position zero: `/command` or
  `/command@bot arguments`. Names contain 1–32 letters, digits or underscores;
  matching is case insensitive. Input and replies use the existing 10,000-character limit.
- Only enabled bots are considered. One matching handler executes; an ambiguous
  `/help` with both bots enabled returns qualified choices. Unknown commands or
  an unknown/uninstalled target return help from an enabled bot. With no enabled
  bot, slash text remains an ordinary message.
- Ordinary/malformed text, attachment messages, encrypted content, edits, SYSTEM
  messages and retries do not trigger new bot execution. Bot replies never recurse.
  The existing API has no forwarding-origin field: copied/forwarded text resent as
  a new plain message follows the same command rules as newly typed text.
- Bots are unavailable in E2EE chats. A caller's own direct-chat block is exposed
  as `BLOCKED`. A peer's private block does not alter outward bot management state;
  the existing peer-suppressed send path prevents delivery and bot processing.
- Current membership/admin permission is enforced by the server. Loading,
  mutation, offline/error and retry states keep the last confirmed installation
  state; the client never optimistically enables a bot after a rejected request.

## REST API

All routes require the normal authenticated user JWT. Conversation routes require
current membership. PUT/DELETE are idempotent and return the complete confirmed
conversation state; group mutations additionally require current ADMIN role.

| Method and route | Response |
|---|---|
| `GET /api/v1/bots` | `BotDto[]`; global catalog, `installed=false` |
| `GET /api/v1/conversations/{conversationId}/bots` | `ConversationBotsDto` |
| `PUT /api/v1/conversations/{conversationId}/bots/{username}` | `ConversationBotsDto` after enabling |
| `DELETE /api/v1/conversations/{conversationId}/bots/{username}` | `ConversationBotsDto` after disabling |

```text
BotDto: {id, username, displayName, description, installed,
         commands: [{command, description, usage}]}
ConversationBotsDto: {bots: BotDto[], canManage, available, unavailableReason}
```

`bots` contains the full catalog with per-chat installation flags. An unavailable
state has `available=false`, `canManage=false` and reason `E2EE` or `BLOCKED`.
Existing typed errors include `NOT_MEMBER`, `NOT_ADMIN`, `E2EE_AI_UNAVAILABLE`,
`BLOCKED` and `VALIDATION_FAILED` for an unknown bot. Membership and authorization
remain authoritative even if a client holds an older state.

## Persistence and transaction contract

V47 seeds stable, suspended, credential-free bot identities and creates
`conversation_bots` keyed by `(conversation_id, bot_id)`. Its narrow user constraints
permit exactly these non-authenticating identities and forbid assigning them login
credentials. V48 prevents bot IDs from entering `conversation_members`; public
DIRECT/GROUP/invite relationship validation also rejects bot targets with typed
errors. Enabling a bot never changes the two-human DIRECT roster.

`MessageService.send` dispatches only newly inserted eligible human TEXT commands.
Bounded handlers run inside that source transaction. The private reply writer
derives a deterministic client UUID from source ID and bot ID, allocates the next
change revision, writes a TEXT reply referencing its source, advances the shared
inbox pointer and publishes the ordinary `MessageCreatedEvent` after commit.
Source and reply roll back together; retries acknowledge the stored source and
create no second reply. Received bot replies neither advance a human read watermark
nor earn human streak credit, and follow the normal disappearing-message timer.

User parents are locked before the conversation; command sends include the bot
parents in that order. Installation mutations and sends serialize through the
same conversation boundary. A removal that commits first prevents a waiting
command's reply; a command that commits first retains its already durable reply.

## Android lifecycle

`BotApi`/`RetrofitBotRepository` use the existing authenticated Retrofit and Moshi
configuration. `BotsViewModel` is shared by the chat and restorable child sheet.
It cancels superseded work and checks conversation, session and request generation
again when queued UI publication runs. Successful mutations replace the full
confirmed state and invalidate older GETs. TokenRefresher's persisted session
admission boundary clears old-account state.

`SlashCommandRules` filters installed metadata locally (no network per keystroke),
caps candidates at twelve and returns a qualified text replacement plus caret/range.
`MentionDraft.afterEdit` preserves mention offsets and arguments. Chat and sheet
both revalidate scope, enabled bot and supported command before insertion. Recording,
edit, attachment, block/E2EE and argument-caret states suppress suggestions. The
portrait/landscape panel uses accessible wrapping rows and a bounded viewport.

## Extend the built-ins

1. Add a stable UUID, username and command metadata to `BotCatalog`; add bounded
   deterministic handling in `BotCommands`. Keep API metadata and dispatch aligned.
2. Add an **additive** migration to seed the suspended credential-free identity
   and extend every explicit identity allow-list: the sign-in-anchor exception,
   no-credentials constraint, `conversation_bots_known_identity` and
   `conversation_members_no_builtin_bots`. Do not edit applied V47/V48 files.
3. Keep bot identities out of public human relationship writers and login flows.
   Add command boundary, API/credential/roster and actual PostgreSQL retry tests.
4. Android reads the new metadata automatically; add localized UI copy only when
   introducing a new user-facing state.

This feature hosts built-in handlers in NexaChat. Third-party webhooks, bot tokens,
external hosting and a public Telegram-compatible Bot API are outside this scope.

## Verification

See [testing.md](../quality/testing.md#bots--slash-commands) for runnable scoped
commands and evidence. GSD plans/summaries are in
`.planning/phases/02-bots-slash-commands/`. PostgreSQL tests use synthetic accounts
and a private disposable database. JVM/build evidence does not establish device
appearance or runtime keyboard, orientation, large-text, TalkBack/DPAD and restored
sheet interaction; no device/emulator was available for those checks.
