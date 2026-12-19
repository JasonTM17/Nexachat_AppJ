# NexaChat WebSocket / STOMP Protocol

> Realtime contract between the Android client and the Spring Boot backend;
> REST covers auth, search, attachments and resync. Version 1.0 — 2026-11-05.

## 1. Endpoint and transport

- Endpoint: `ws://host/ws` (WSS in production, `wss://host/ws`), standard
  HTTP upgrade; handshake allowed origins are restricted to `NEXACHAT_CORS_ALLOWED_ORIGINS`
  (empty by default; wildcard `*` is rejected at boot); no session cookie and no query-string token.
- Transport: raw WebSocket speaking STOMP 1.2 frames.
- Frame size: inbound STOMP frames are capped at 64 KiB
  (`StompSessionRegistry.MAX_MESSAGE_BYTES`, applied as the WebSocket transport
  message-size limit). An oversized frame is closed by the WebSocket transport
  before a handler sees it; the session is not expected to receive an STOMP
  `ERROR` frame.
- **No SockJS.** The only client is the native Android app (OkHttp
  WebSocket + STOMP frames). SockJS exists to give browsers a fallback when
  WebSocket is blocked; with no browser client there is no fallback to
  maintain, so `/ws/websocket` is not exposed and both sides stay simpler.

## 2. Authentication — CONNECT frame

The access token is sent once, in the `Authorization` header of the CONNECT
frame:

```text
CONNECT
accept-version:1.2
Authorization:Bearer <access-token>
heart-beat:10000,10000

^@
```

Why a header and not `?token=` on the URL:

- URLs are written to proxy, ingress and application access logs and also
  land in history, analytics and screenshots — a long-lived token leak.
- The header stays inside the CONNECT frame, so reconnects never reuse a
  logged URL.

The server validates the JWT in the inbound channel interceptor before it
processes CONNECT (or the STOMP 1.2 `STOMP` command), checking signature,
issuer `nexachat`, audience `nexachat-api`, expiry, the access-token version
(`users.access_token_version`, Flyway V49), and the cutoff
(`users.tokens_valid_after`, Flyway V11). An invalid, expired or revoked token
causes the handshake to close the socket, and
the server does not guarantee an `ERROR` frame; the client may see the CONNECT
acknowledgement timeout instead. A raw socket that has not completed an
authenticated handshake within 10 s is also closed. One account may hold at
most 32 authenticated sockets per server node; a further CONNECT is rejected
and closed (`StompSessionRegistry`). Before every socket attempt, `RealtimeSession` checks the
stored access-token expiry and calls the shared, mutex-protected
`TokenRefresher.refreshIfNeeded()` when it has expired. The authenticated user
is bound to the session so `/user/**` destinations resolve.

After logout, logout-all, or password change commits, the server closes that
user's existing STOMP sessions. Presence follows the socket disconnect and
goes offline when the last session closes. The server also checks expiry and
the revocation cutoff on every later SEND and SUBSCRIBE, so a session cannot
continue using a token revoked after CONNECT.

**Header whitespace quirk:** the interceptor reads the native
`Authorization` value without trimming it, then requires the value to start
with `Bearer `. Send the STOMP header as `Authorization:Bearer <access-token>`
with no space after the colon. A header serialized as
`Authorization: Bearer <access-token>` is rejected because that leading value
space remains and the socket is closed. A rejected CONNECT has no guaranteed
`ERROR` frame.

## 3. Heartbeat

`heart-beat:10000,10000` means the client sends a STOMP heartbeat every 10 s
and expects one from the server every 10 s.

- Either side closes the socket when heartbeats stop; a dead connection
  (device asleep, NAT timeout, silent loss) is detected in ~30 s (three missed
  10 s intervals — `StompClient.DEAD_AFTER_MS = 30_000`) — fast enough for the
  demo and unread cleanup.
- Heartbeats are transport liveness only; they carry no app data.

## 4. Destinations

| Direction | Destination | Frame | Body |
|---|---|---|---|
| C→S | `/app/conversations/{id}/messages` | SEND | `{clientMessageId,type,content,replyToId?,attachmentIds[],mentions?,mentionAll?}` |
| C→S | `/app/conversations/{id}/typing` | SEND | `{}` |
| C→S | `/app/conversations/{id}/read` | SEND | `{upToSeq}` |
| C→S | `/app/conversations/{id}/delivered` | SEND | `{upToSeq}` (delivery watermark ack) |
| C→S | `/app/chat.delivery.ack` | SEND | `{conversationId,upToSeq}` (delivery ack alias) |
| C→S | `/app/chat.read.ack` | SEND | `{conversationId,upToSeq}` (read ack alias) |
| C→S | `/app/calls/{conversationId}/signal` | SEND | call signal JSON; see [`docs/architecture/calls.md`](calls.md) |
| S→C | `/topic/conversations.{id}` | SUBSCRIBE | event envelope (§5); authorized by membership |
| S→C | `/user/queue/inbox` | SUBSCRIBE | event envelope |
| S→C | `/user/queue/errors` | SUBSCRIBE | `{code,clientMessageId?}` |
| S→C | `/user/queue/presence` | SUBSCRIBE | `USER_ONLINE` / `USER_OFFLINE` envelope |
| S→C | `/user/queue/calls` | SUBSCRIBE | `CallEvent` JSON; see [`docs/architecture/calls.md`](calls.md) |
| S→C | `/user/queue/activity` | SUBSCRIBE | `ACTIVITY_CREATED` envelope for the recipient's social activity |

Both chat-level acknowledgement aliases are authorized against the payload's
`conversationId` before dispatch. The connection user must still be a current
member of that conversation; absent or malformed IDs reach payload
conversion/validation and cannot advance a watermark.

Notes:

- `{id}` is the conversation UUID; the topic uses a dot
  (`/topic/conversations.42…`), not a slash.
- All bodies are `application/json`. Binary media goes via REST and is
  referenced by `attachmentIds`; nothing binary goes over STOMP.
- `/user/queue/*` is a per-connection user queue from the CONNECT principal;
  it is not shared between devices.
- Supported user-queue subscriptions are exactly `/user/queue/inbox`,
  `/user/queue/errors`, `/user/queue/presence`, `/user/queue/calls`, and
  `/user/queue/activity`; each resolves only to the authenticated user's own
  sessions.
- SEND is rate-limited per user: 30 `messages` / 10 s and 60 `typing` / 10 s,
  configured by `nexachat.rate-limit.stomp.*`. An over-budget frame is dropped
  and reported on `/user/queue/errors` as
  `{"code":"RATE_LIMITED","clientMessageId":"<uuid>"}` (typing omits the id);
  the session is not closed.
- `content` is capped at 10,000 characters (`SendMessageRequest` `@Size` +
  `MessageService.MAX_CONTENT_LENGTH`); a longer body is `VALIDATION_FAILED`
  before any insert.
- `mentions` uses `{userId,offset,length}` ranges into stored content, measured
  in UTF-16 code units (send keeps submitted text; edit trims its content before
  storing). Ranges must be non-empty, in bounds,
  non-overlapping, avoid splitting surrogate pairs, and target distinct current
  members of a `GROUP`; only TEXT messages accept mention metadata, with at most
  20 targets. `mentionAll:true` is a separate group-only flag for current
  admins. The existing REST and STOMP per-user message limits (30 sends / 10 s
  by default on each transport) also apply to `mentionAll` sends; there is no
  separate allowance.

### Dual-subscription fan-out and dedupe

`/topic/conversations.{id}` and `/user/queue/inbox` overlap on purpose: the
topic serves whoever has the conversation open, and the inbox queue keeps
badges and the conversation list current for members who are not looking at the
room (`MessageBroadcastListener.java:47-59`: members "that are not subscribed to
the conversation topic still get `/user/queue/inbox` so their unread badge
updates"). A client subscribed to both destinations therefore receives two
frames for the events below — this is the contract, not a defect.

| eventType | `/topic/conversations.{id}` | `/user/queue/inbox` |
|---|---|---|
| `MESSAGE_CREATED` | yes, one frame | yes, one frame per member admitted at the message's `createdAt` (`MessageBroadcastListener.java:77-82`) |
| `CONVERSATION_UPDATED` | yes | yes, to every current member plus `extraAudienceUserIds()`, so a removed member's inbox still drops the room (`ConversationBroadcastListener.java:22-26,52-54`) |
| `MESSAGE_UPDATED`, `MESSAGE_DELETED`, `MESSAGE_READ`, `MESSAGE_DELIVERED` | yes | no (`MessageBroadcastListener.java:97-127`) |
| `REACTION_UPDATED`, `PIN_UPDATED` | yes | no — topic-only by design, because neither changes an unread badge (`InteractionBroadcastListener.java:20-22`) |
| `USER_TYPING` | yes | no (`WsMessageController.java:83`) |
| `USER_ONLINE`, `USER_OFFLINE` | no | no — `/user/queue/presence` only |
| `ACTIVITY_CREATED` | no | no — `/user/queue/activity` only, to the recipient's own sessions |
| errors, call signaling | no | no — `/user/queue/errors`, `/user/queue/calls` |

**The frame carries no message identity.** The envelope is
`{eventType, conversationId, serverTs, payload}` (`EventEnvelope.java:16-23`),
and `EventEnvelope.of` stamps `serverTs` with a fresh `Instant.now()` per call.
The two copies of one message always agree on `payload` and may differ on
`serverTs`; a recipient outside the quoted message's admission window also gets
an inbox `payload` stripped of the `replyTo` preview while the topic copy keeps
it (§5 Member admission scope). Nothing in the STOMP frame — headers included —
identifies the message except `payload`.

**Dedupe rule.** Two copies MUST collapse into one row. Key on `payload.id` (the
message id) and write through an idempotent upsert, which is what the Android
client does: "Realtime events are written through and deduplicated by message id
and `clientMessageId`, so an event is never rendered independently of Room"
(`MessageRepository.java:88-91`). The sender's `SENDING` → `SENT` flip is keyed
on `clientMessageId` (§6 Idempotency) and is equally idempotent under the second
copy. Do not dedupe on `serverTs`, on frame arrival order, or by remembering
recent frame instances in memory — a reconnect and the resync that follows it
re-deliver the same events with new timestamps.

```text
                MESSAGE_CREATED (AFTER_COMMIT, row already committed)
                                   │
                                   ▼
                        MessageBroadcastListener
                          │                    │
     convertAndSend ──────┘                    └────── convertAndSendToUser
     (one frame)                                      (one frame per admitted member)
          │                                                       │
          ▼                                                       ▼
 /topic/conversations.{c}                              /user/queue/inbox
          │                                                       │
 outbound membership + admission + privacy check                  │
          │                                                       │
          └──────────────► member device, subscribed to both ◄────┘
                                   │
                     same payload.id, serverTs may differ
                                   ▼
                    upsert by message id → one row, one render
```

**Edge cases.**

- **Socket lost between the two SUBSCRIBE frames.** The two subscriptions are
  independent; a client that completed the topic SUBSCRIBE and lost the socket
  before the inbox SUBSCRIBE receives the topic copy only, and the reverse also
  happens. Either state is correct — the second destination is an extra surface,
  never the delivery guarantee. The topic half additionally requires membership
  when it is subscribed (`StompAuthChannelInterceptor.java:84-86,503`) and is
  re-checked on every delivery, because the simple broker shares a topic
  subscription across sessions and cannot filter recipients when membership
  changes (`StompConversationMembershipOutboundInterceptor.java:24-28`); the
  inbox half is an allowlisted own queue (`StompAuthChannelInterceptor.java:100-101`)
  and keeps arriving to a member who was removed from the conversation.
- **Reconnect.** Both destinations must be re-subscribed after CONNECT; the
  broker keeps no subscription state across a socket
  (`resubscribeWanted()`, `RealtimeSession.java:677-683`). The gap — including
  a half that was never subscribed — is closed by `afterSeq` resync or
  `POST /api/v1/sync`, not by the surviving destination.
- **Out-of-order delivery.** The two copies can arrive in either order relative
  to each other and interleaved with other events; since they carry the same
  `payload.id` and `payload.seq` the arrival order does not matter. Render by
  `seq` (§6 Ordering), never by arrival time.
- **More than two frames per message.** A retried SEND re-broadcasts
  `MESSAGE_CREATED` for the deduplicated row (§6 Idempotency), so one logical
  message can produce three or more frames across both destinations. Same rule:
  upsert by `payload.id`.
- **Admission asymmetry.** The inbox push goes only to members admitted at the
  message's `createdAt`, and topic deliveries pass the same creation-time filter
  (§5 Member admission scope), so a member admitted later receives neither copy
  of a historical message from this fan-out — history comes from REST.

REST resync (`POST /api/v1/sync`,
`GET /api/v1/conversations/{id}/messages?afterSeq=`) is documented in
[`docs/architecture/api-contract.md`](api-contract.md); this file stays the
frame contract.

## 5. Event envelope

Conversation and presence events use the following envelope (call signaling
uses a separate `CallEvent` payload on `/user/queue/calls`; see
[`docs/architecture/calls.md`](calls.md)):

```json
{"eventType": "MESSAGE_CREATED", "conversationId": "42…", "serverTs": "2026-11-04T10:31:05.123Z", "payload": {}}
```

| eventType | payload summary |
|---|---|
| `MESSAGE_CREATED` | Full `MessageResponse` payload (including `id`, `conversationId`, `seq`, `senderId`, `type`, content/tombstone fields, `mentions`, `mentionAll`, and timestamps) |
| `MESSAGE_UPDATED` | full `MessageResponse` with edited `content`/`editedAt` and revalidated mention metadata |
| `MESSAGE_DELETED` | `{messageId, deletedAt, changeVersion, generation, messageCreatedAt}`; clients apply a tombstone and clear cached content and attachments; deleted content is never rebroadcast. `changeVersion` and `generation` are omitted together when the frame is unversioned |
| `MESSAGE_DELIVERED` | `{userId, upToSeq}`; conversation id is in the envelope; indicates member has received up to `upToSeq` (renders 2 gray ticks on sender) |
| `MESSAGE_READ` | `{userId, upToSeq}`; conversation id is in the envelope; indicates member has read up to `upToSeq` (renders 2 blue ticks on sender). Not broadcast when the reader has `showSeen=false`, and not delivered to a recipient whose own `showSeen=false` (reciprocal) |
| `REACTION_UPDATED` | `{messageId, reactions:[{emoji, count, userIds}], messageCreatedAt}`; complete post-toggle reaction state for that message |
| `PIN_UPDATED` | `{messageId, pinned, messageCreatedAt}`; conversation id is in the envelope |
| `USER_TYPING` | `{userId}`; conversation id is in the envelope and the Android client expires the indicator after a local 5 s TTL |
| `CONVERSATION_UPDATED` | `{conversationId, title, avatarUrl, change, members[]}` state snapshot; `change` is `CREATED`, `MEMBERS_ADDED`, `MEMBER_JOINED`, `MEMBER_REMOVED`, `MEMBER_LEFT` or `UPDATED`, and `members[]` are full member rows (`{userId, displayName, avatarUrl, role, joinedAt}`; never `phone`); also refreshes inbox snippets when the last message is edited or deleted |
| `USER_ONLINE` | `{userId, online:true, lastSeenAt:null}`; `conversationId` is null |
| `USER_OFFLINE` | `{userId, online:false, lastSeenAt}`; `conversationId` is null |
| `LOCATION_LIVE_UPDATED` | `{sessionId, userId, lat, lon, expiresAt, status}` broadcast on the conversation topic for live-location sharing; E2EE conversations refuse live sessions, updates are re-checked for membership/expiry and the outbound block gate applies (see [api-contract.md](api-contract.md#live-location--apiv1conversationsidlocation-live)) |
| `SCHEDULED_MESSAGE_UPDATED` | `{scheduledId, clientMessageId, status, failureCode, sendAt, sentMessageId}` sent to the author's `/user/queue/inbox` on terminal transitions so all devices converge (see [api-contract.md](api-contract.md#scheduled-messages--apiv1conversationsidscheduled-messages)) |
| `ACTIVITY_CREATED` | `{id, kind, actorId, actorName, actorAvatarUrl?, targetId, createdAt}` sent only to the recipient's `/user/queue/activity` after commit (`conversationId` is null). Mirrors an `ActivityItem` without `read`, `snippet` or `secondaryId`; `kind` is `POST_REACTION`, `POST_COMMENT`, `NOTE_REPLY`, `CONTACT_ADDED`, `FRIEND_REQUEST`, `FRIEND_ACCEPTED` or `USER_FOLLOWED`; `actorAvatarUrl` is a relative URL and is omitted when unset (clients treat missing/null alike); phone and email are never included. Not sent when the actor or recipient is missing, deleted or suspended, when a block exists in either direction, or for self-activity. `FRIEND_REQUEST` and `FRIEND_ACCEPTED` are the relationship-critical kinds clients surface as visible friend-request notifications; dedupe by `payload.id` and refresh from `GET /api/v1/activity` if needed |

Group polls emit no frame — the frozen vocabulary has no poll event. Clients
track them through `GET /polls/changes`, which applies the member-admission
scope of the poll REST surface, so a member admitted after a poll was
created can never observe it.

Presence is counted per authenticated STOMP session in memory. Only a user's
DIRECT-conversation peers receive that user's state, and only while the subject
has `show_presence=true`; group members do not receive presence. If an online
user hides their own presence, peers receive `USER_OFFLINE` with
`lastSeenAt:null`; showing it again while online sends `USER_ONLINE`. Hidden
users are omitted from peer inboxes, and disconnecting while hidden sends no
duplicate event. This setting is one-way: it does not hide peers' presence from
that user. The last disconnect persists
`users.last_seen_at`; offline delivery is delayed up to five seconds, so a
reconnect in that window cancels the transient offline event. This registry
and Spring `SimpleBroker` are single-node only; multiple backend instances
would need shared presence state and a broker relay.

**Member admission scope.** A member only receives frames about messages
created at or after their current admission (`conversation_members.joined_at`;
rejoining starts a new boundary). Per-message frames — `MESSAGE_CREATED`,
`MESSAGE_UPDATED`, `MESSAGE_DELETED`, `PIN_UPDATED`, `REACTION_UPDATED` — are
delivered per recipient only when the named message's `createdAt` meets that
member's admission; interaction frames carry `messageCreatedAt` so the check
applies to the target message, not the event time. A frame that cannot carry a
readable creation time fails closed and is dropped. The same boundary strips
the `replyTo` preview per recipient when the quoted message predates their
admission (`replyToId` stays so clients can render the reply affordance), and
`NEW_MESSAGE` pushes go only to members admitted at the message's `createdAt`.

Malformed STOMP payload conversion or bean-validation failures are sent to
`/user/queue/errors` as `{"code":"VALIDATION_FAILED"}`. Unexpected handler
exceptions use `{"code":"INTERNAL_ERROR"}`. These error responses omit
`clientMessageId`, because an invalid body may not have been parsed far enough
to read it. This behavior is implemented by `WsMessageController`'s generic
messaging exception handler.

`serverTs` is server time; clients use it for display and, with
`payload.seq`, as the resync watermark.

## 6. Delivery guarantees

**Persist before broadcast.** The server commits the message row and updates
`conversations.last_message_id` / `last_message_seq` in one transaction, then
publishes the event. A received `MESSAGE_CREATED` therefore guarantees the
row is already queryable via REST.

**Resync after reconnect.** The client fetches
`GET /api/v1/conversations/{id}/messages?afterSeq=<lastSeq>` and then relies on
the live stream, closing the gap for events missed while offline.

**Idempotency.** `clientMessageId` is a sender-generated UUID, unique per
`(sender_id, client_message_id)`. A retried SEND hits `ON CONFLICT DO NOTHING`
and returns the existing row, so no duplicate is created — and the server
**re-broadcasts** `MESSAGE_CREATED` for the deduplicated row, because that
frame is the retrying sender's SENT acknowledgment. Receivers deduplicate by
message id, so the re-broadcast is harmless (`MessageService.send`).
The sender flips its optimistic Room row from `SENDING` to `SENT` by matching
`clientMessageId`. Reusing the key in a *different* conversation is
`VALIDATION_FAILED`, not a silent cross-room dedup.

**Ordering.** Render and diff by monotonic `seq` (BIGSERIAL), never by arrival
time or `serverTs`; a delayed lower-`seq` event still inserts in position.

**Duplicate deliveries are by design.** A client subscribed to both
`/topic/conversations.{id}` and its own `/user/queue/inbox` receives every
`MESSAGE_CREATED` and `CONVERSATION_UPDATED` twice, over two independent
fan-out paths. The copies agree on `payload` (`id`, `seq`, `clientMessageId`)
and may disagree on `serverTs`; deduplicate on `payload.id` in the write path
and key the sender ack on `clientMessageId`. Neither the envelope nor the frame
headers carry a frame id to compare (§4 Dual-subscription fan-out and dedupe).

**Two-tick receipts and read watermarks.** Reception is acknowledged via
`/app/conversations/{id}/delivered` (or `/app/chat.delivery.ack`; REST fallback
`POST /api/v1/conversations/{id}/delivered` with `{upToSeq}`), advancing
`conversation_members.last_delivered_seq` and broadcasting `MESSAGE_DELIVERED`.
Reading is acknowledged via `/app/conversations/{id}/read` (or `/app/chat.read.ack`),
advancing `last_read_seq` and broadcasting `MESSAGE_READ`; a read ack also
advances `last_delivered_seq` to the same `upToSeq`. Watermarks are
monotonic and cannot exceed the conversation's latest `seq`. In 1-1 chat,
`messageSeq <= peerDeliveredSeq` renders 2 gray ticks (delivered);
`messageSeq <= peerReadSeq` renders 2 blue ticks (seen/read) (`ChatBubbleRules.java`).

**Message recall and tombstones.** `MESSAGE_DELETED` contains the message
id, deletion time, and, for a versioned recall, `changeVersion` and `generation`.
Clients must clear cached message content, mentions, and
attachments and render the tombstone; an inbox refresh or other data-only update
must not restore content for a deleted message. Reconnect delta sync reports
deleted message ids so clients can apply the same tombstone when they missed the
event. The existing data-only `NEW_MESSAGE` FCM pointer is not retracted after
delivery and contains no message content; opening it must sync with the server
before rendering the message.

**Seen privacy (`users.show_seen`, Flyway V16).** The switch is reciprocal and
server-enforced: when the reader has `showSeen=false`, `MESSAGE_READ` is not
broadcast at all; when a recipient has `showSeen=false`, the outbound channel
drops other members' `MESSAGE_READ` frames before they reach that session. The
reader's own `last_read_seq` and unread badge still advance exactly as before,
and `MESSAGE_DELIVERED` is never suppressed. Consequently a hidden user cannot
see peers' blue ticks and peers cannot see theirs; changing the setting back to
`true` resumes receipts for subsequent reads. The topic destination, envelope
and payload shape do not change.

**Resync and delta sync after reconnect.** The client can catch up either by
single conversation via `GET /api/v1/conversations/{id}/messages?afterSeq=<lastSeq>`
or holistically across all conversations via `POST /api/v1/sync` (`SyncEngine.java`),
which returns new messages, edits, tombstones, and reaction deltas in one bundle.

**Reconnect backoff.** On socket loss the client retries with delays
`1s, 2s, 4s, 8s, 16s` plus ±20% jitter, at most 5 attempts
(`ReconnectPolicy.MAX_ATTEMPTS`). After the budget is spent the loop parks and
REST remains the send path; it is re-armed by a validated network regain, app
foreground, a user action (`ensureConnected`), and — while the app is
foregrounded with a valid session — a bounded backoff timer (5 s doubling to
60 s max). Backgrounded, only the explicit triggers apply. A successful
CONNECT resets the counter.

## 7. Authorization (two layers)

1. **CONNECT = authentication.** The JWT proves who the user is; a rejected
   token means no session and no `CONNECTED` acknowledgement. Clients should
   refresh from the stored refresh token after local access-token expiry.
2. **SUBSCRIBE / SEND = authorization.** Every subscription to
   `/topic/conversations.{id}`, SENDs to `/app/conversations/{id}/…`, and
   call signaling for a conversation are checked against its members. The
   interceptor drops denied frames; clients must not rely on receiving an
   `ERROR` frame for a non-member denial. The check runs in a channel
   interceptor, not only in the UI.

`typing` and `read` frames are membership-checked too.

## 8. Broker topology

The server uses Spring's `SimpleBroker`: one in-JVM pub/sub broker, no
external dependency — enough for the demo and a single-instance deployment,
but not horizontally scalable (events reach only sessions on the same JVM).
When multi-instance is needed, replace it with a broker relay
(RabbitMQ/ActiveMQ); the frame contract above does not change.

On graceful shutdown (`server.shutdown=graceful`), the server closes every
tracked socket with WebSocket status `GOING_AWAY` before the process exits, so
clients take the reconnect path instead of treating the drop as a silent loss
(`StompSessionRegistry.shutdown`).

## 9. Example frames

### 9.1 CONNECT success

```text
CONNECT
accept-version:1.2
Authorization:Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMTEx...
heart-beat:10000,10000

^@
```

```text
CONNECTED
version:1.2
heart-beat:10000,10000
user-name:11111111-1111-4111-8111-111111111111

^@
```

### 9.2 SEND → broadcast round trip

```text
SEND
destination:/app/conversations/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa/messages
content-type:application/json

{"clientMessageId":"f0000000-0000-4000-8000-000000000007","type":"TEXT","content":"Bình ơi, họp lúc 3 giờ chiều đúng không?","replyToId":null,"attachmentIds":[]}
^@
```

```text
MESSAGE
destination:/topic/conversations.aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa
content-type:application/json
subscription:sub-1

{"eventType":"MESSAGE_CREATED","conversationId":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa","serverTs":"2026-11-04T10:31:05.123Z","payload":{"id":"00000000-0000-4000-8000-000000000007","seq":7,"senderId":"11111111-1111-4111-8111-111111111111","clientMessageId":"f0000000-0000-4000-8000-000000000007","type":"TEXT","content":"Bình ơi, họp lúc 3 giờ chiều đúng không?","replyToId":null,"createdAt":"2026-11-04T10:31:05.118Z","mentions":[],"mentionAll":false}}
^@
```

The sender matches `clientMessageId` → `SENT`; the recipient renders at `payload.seq`.
