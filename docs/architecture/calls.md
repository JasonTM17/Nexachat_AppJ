# Voice and video calls

## Design note

Calls use the existing authenticated STOMP connection and the single-node
SimpleBroker. An in-memory registry owns each call's transitions and per-user
busy reservation; PostgreSQL stores the call history through the additive
`V5__calls.sql` migration. A ringing invite expires after 45 seconds.
Disconnecting a participant's last STOMP session ends that participant's call.
The broker's 10 s STOMP heartbeat keeps an idle ringing caller's socket alive,
and the ring timer re-arms itself if it fires a moment before the deadline.
Registry changes roll back with failed persistence transactions; terminal registry entries are evicted on the next access after five minutes.

Calls are voice or video: the `INVITE` frame's optional `mediaType` field
(`AUDIO`/`VIDEO`) selects the kind and is carried through the registry, the
`CALL_INVITE` event, FCM `callType` push data, `call_records.media_type`
(Flyway V40), and the terminal system message. Clients that omit `mediaType`
are placed in audio calls exactly as before; any other value fails
`VALIDATION_FAILED`. Video media is negotiated client-side: the Android engine
adds a camera video track and surfaces local preview plus remote video, while
the signaling contract is unchanged apart from the media marker.

`CALL_INVITE` also carries the caller's `callerDisplayName` and
`callerAvatarUrl` (read through the user repository) and the conversation's
authoritative `e2eeEnabled` flag. The server still rings E2EE conversations:
Android may call there with unencrypted media by design, so the call gate is a
web-client policy rather than a server refusal. A web session ignores an E2EE
invite: it creates no incoming-call UI, does not accept, and sends no
REJECT/END/CANCEL, so an Android session on the same account can still answer
and the caller's ring continues until answer or timeout. The web client may
show the existing informational Android-only notice. Older Android parsers
ignore these additive fields.

The web client fetches the authenticated ICE configuration for every peer
connection and fails the call closed when the request fails or returns no
usable server; it has no hard-coded public STUN fallback. After acceptance,
either web endpoint ends the call and stops local tracks when no remote
description or connected media path is established within 25 seconds. While a
call is still ringing, the web callee fetches the stored INVITE offer before
sending `ACCEPT`, because the server only serves that offer in `RINGING`.

Each terminal call writes one `SYSTEM` conversation message through the server's
existing system-message path. Its `content` is the stable, non-localized value
`CALL|<END_REASON>|<durationSeconds>|<callerUserId>` (for example,
`CALL|COMPLETED|18|<callerUserId>` or `CALL|MISSED|0|<callerUserId>`); video
calls append `|VIDEO` as a fifth part. Clients released before video calls do
not understand a five-part token: they show such a row as a failed call and
read its direction wrongly in the inbox preview. This only happens when an
updated client calls a client that has not updated yet, and it affects the
chat line only; signaling and the voice fallback are unaffected. The
caller remains the system message sender. Android renders the token as a
localized call-log line and compares the caller ID with the signed-in user to
choose outgoing or incoming wording. Older three-part rows have no caller ID:
a completed row uses a direction-neutral label, and the other outcomes do not
encode direction. The server does not store localized copy. The
winning terminal transition owns the history and message write, so concurrent
terminal frames cannot create extra system lines.

## Lifecycle

```text
Caller                 Server                         Callee
  | SEND INVITE           |                              |
  |---------------------->| reserve both users; persist  |
  |                       |-- CALL_INVITE -------------->|
  |                       |                              |
  |                       |<------------- SEND ACCEPT ---|
  |<-- CALL_ACCEPTED -----|---- CALL_ACCEPTED ---------->|
  |<================ SDP / ICE relay ===================>|
  | SEND END              |                              |
  |---------------------->| persist terminal row + line  |
  |<-- CALL_ENDED --------|--------- CALL_ENDED -------->|
```

The server authorizes the conversation and caller before reserving a call. It
authorizes the call ID and participant again for every control or media frame.
The callee can accept or reject while ringing; only the caller can cancel a
ringing call. Either participant can end an active call. SDP and ICE are
relayed verbatim only after acceptance.

| State | Accepted client frame | Result |
|---|---|---|
| No call | `INVITE` | Create `RINGING`, reserve caller and callee, notify callee |
| `RINGING` | Callee `ACCEPT` | `ACTIVE`, notify both participants |
| `RINGING` | Callee `REJECT` | `ENDED(REJECTED)` |
| `RINGING` | Caller `CANCEL` | `ENDED(CANCELLED)` |
| `RINGING` | 45-second timeout | `ENDED(MISSED)`, emit `CALL_TIMEOUT` |
| `RINGING` | `SDP`, `ICE`, or `END` | Reject as `CALL_STATE_INVALID` |
| `ACTIVE` | Either participant `SDP` or `ICE` | Relay to the other participant |
| `ACTIVE` | Either participant `END` | `ENDED(COMPLETED)` |
| `ACTIVE` | Either participant's last STOMP session closes | `ENDED(FAILED)` |
| `ENDED` or unknown ID | Any frame | Reject as `CALL_NOT_FOUND` |

A second invite to a callee already in another call creates a terminal `BUSY`
record, sends `CALL_BUSY` only to the caller, and does not notify the callee.
A caller whose own call is still `RINGING` cannot start another call (the
45-second timeout frees it). A caller whose earlier call is `ACTIVE` is, by
definition, no longer in it, because a client holds one call at a time; this
covers media setup that failed without either side sending `END`. The new
`INVITE` therefore first ends that call as `ENDED(FAILED)` exactly as a
disconnect would: both reservations are released, the record and history line
are written, and the other participant receives `CALL_ENDED`. The supersede and
the new call share one transaction and roll back together. A callee in a
different `ACTIVE` call still answers `BUSY`. Each transition and per-user
reservation is guarded atomically by the in-memory registry.

## STOMP frames

Client frames are JSON sent to
`/app/calls/{conversationId}/signal`:

```json
{
  "type": "INVITE|ACCEPT|REJECT|CANCEL|END|SDP|ICE",
  "callId": "<uuid>",
  "sdp": {"type": "offer|answer", "description": "..."},
  "candidate": {"sdpMid": "audio", "sdpMLineIndex": 0, "candidate": "..."},
  "mediaType": "AUDIO|VIDEO"
}
```

Control frames carry only `type` and `callId`, plus `mediaType` on `INVITE`
when the caller requests a video call (absent = audio). `INVITE` may also
carry `sdp` — an `offer` validated like a relayed `SDP` frame — which the
server stores for the push-wake fast path (`GET /calls/{callId}/offer`); the
callee still answers with an `SDP` frame after `ACCEPT`. `SDP` carries `sdp`
only; `ICE` carries `candidate` only. The caller generates the UUID on
`INVITE` and reuses it for the rest of the call.

Server events are delivered to the authenticated participant's own
`/user/queue/calls` subscription:

```json
{
  "eventType": "CALL_INVITE|CALL_ACCEPTED|CALL_REJECTED|CALL_CANCELLED|CALL_ENDED|CALL_BUSY|CALL_TIMEOUT|CALL_SDP|CALL_ICE",
  "callId": "<uuid>",
  "conversationId": "<uuid>",
  "fromUserId": "<uuid>",
  "serverTs": "<ISO-8601 instant>",
  "e2eeEnabled": false,
  "callerDisplayName": "Quyen Ngoc",
  "callerAvatarUrl": "https://…/avatar.png",
  "payload": {
    "type": "INVITE|ACCEPT|REJECT|CANCEL|END|SDP|ICE",
    "callId": "<uuid>",
    "sdp": null,
    "candidate": null,
    "reason": "COMPLETED|REJECTED|CANCELLED|MISSED|BUSY|FAILED",
    "durationSeconds": 0
  }
}
```

Fields that do not apply to an event are null/omitted according to the server's
Jackson configuration. `e2eeEnabled`, `callerDisplayName`, and
`callerAvatarUrl` are populated on `CALL_INVITE`; other events leave them
null. End reasons and duration appear on terminal events.
Malformed frames and call failures use the existing
`/user/queue/errors` envelope, correlated to the rejected signal —
for example
`{"code":"CALL_NOT_FOUND","callId":"…","conversationId":"…"}`.
Errors include `VALIDATION_FAILED`, `NOT_MEMBER`, `BLOCKED`, `RATE_LIMITED`,
`CALL_NOT_FOUND`, and `CALL_STATE_INVALID`. A non-member's call SEND is denied
by the STOMP authorization interceptor before it reaches the controller.

## REST API and persistence

- `GET /api/v1/calls/ice-config` returns
  `{"iceServers":[{"urls":["stun:stun.l.google.com:19302"]}],"ttlSeconds":3600}`
  by default. The route requires authentication.
- `GET /api/v1/calls/{callId}/offer` returns the in-memory caller SDP offer and
  the same ICE configuration as `ice-config` for fast-path retrieval while a call
  is still in the registry (for example after an FCM `CALL_INVITE` wake). The
  caller and callee may call it; other users receive a domain failure.
  Web callees fetch it before sending `ACCEPT`, because accepting moves the
  registry state to `ACTIVE` and the route then returns `CALL_NOT_FOUND`.
  Success body: `{callId, sdp: {type, description}, iceConfig}` (`CallOfferResponse`).
  The offer is served only while the registry still holds it for that `callId`;
  after terminal eviction or when no offer was stored, the route fails with the
  same domain error as a missing call. `CallException` is mapped in
  `GlobalExceptionHandler` (`server/src/main/java/com/nexachat/common/error/GlobalExceptionHandler.java:46-61`),
  so domain failures return structured error envelopes with standard codes:
  `CALL_NOT_FOUND` (404), `NOT_MEMBER` (403), `CALL_STATE_INVALID` (409),
  `VALIDATION_FAILED` (400), and `RATE_LIMITED` (429).
- `GET /api/v1/conversations/{id}/calls?limit=20&cursor=` returns
  `{items:[...],nextCursor}` for a conversation member. Each item includes
  `callId`, `callerId`, `calleeId`, `state`, `endReason`, `startedAt`,
  `answeredAt`, `endedAt`, and `durationSeconds`. `limit` is 1–100; the opaque
  URL-safe cursor pages by `startedAt` and `callId`.
- `call_records` stores one row per generated call ID. Terminal rows and the
  call-log `SYSTEM` message are committed in the same transaction.

## Limits and configuration

| Setting | Default | Behavior |
|---|---|---|
| `nexachat.calls.ring-timeout-ms` | `45000` | Ring duration before `MISSED` |
| `nexachat.calls.disconnect-grace-ms` | `15000` | Delay before an `ACTIVE` call ends after the participant's last STOMP session drops |
| `nexachat.calls.ice-servers` | `stun:stun.l.google.com:19302` | Comma-separated ICE URLs, returned as one ICE server |
| INVITE rate | 20 per user per minute | Uses the existing `RateLimitService` |
| SDP and ICE rate | 300 combined per user per minute | Uses the existing `RateLimitService` |
| SDP description | 16 KB of UTF-8 | Larger descriptions return `VALIDATION_FAILED` |
| ICE candidate | 1 KB of UTF-8 | Larger candidates return `VALIDATION_FAILED` |

Only DIRECT conversations with exactly two members can call. Audio media is
negotiated by the Android client; signaling does not carry audio bytes.

## Limitations

- Call state and STOMP delivery use the single-node in-memory registry and
  SimpleBroker. Multiple server instances need shared call coordination and a
  broker relay.
- Call-control mutations share one fair lock until their database transaction
  completes. SDP and ICE relays hold the matching read lock for that same span,
  so a slow commit can delay media frames for other calls. That serialization
  fits this single-node demo; it is not a throughput claim.
- A failed timeout or last-session disconnect history write is retried five
  times with exponential backoff (1s, 2s, 4s, 8s, 16s) and then stopped. A
  disconnect retry also stops if that user is online again. A lasting database
  outage can leave the in-memory call reserved without a history row until
  restart.
- The default ICE configuration has public STUN only and no TURN. Strict NAT
  or mobile networks may not establish media; a shared LAN/Wi-Fi path is the
  expected demo environment.
- Android gathers ICE candidates throughout the call so either device can
  signal fresh candidates when its network changes. Only the original offerer
  initiates an ICE restart when its signaling connection reopens.
  Losing validated connectivity cancels the old STOMP socket, and the call
  buffers candidates while signaling reconnects.
- Android allows up to 30 seconds after signaling drops on an active call and
  15 seconds during initial setup. The server independently allows 15 seconds
  after it sees the user's last signaling session disconnect by default.
- Once media connects, Android allows up to 30 seconds from the first ICE
  disruption for it to recover. A native `FAILED` or `CHECKING` state during
  renegotiation keeps the same deadline. Successful ICE recovery cancels it.
- Video media (camera capture, local preview, remote rendering, camera
  toggle/switch) is implemented in the Android engine and UI; it has not been
  verified between two real Android devices. The signaling-to-media path
  itself is verified between two real WebRTC endpoints by
  `tools/e2e/calls/call_media_e2e.py` (aiortc peers over the live STOMP
  signaling, asserting bidirectional decoded audio/video frames, including
  the INVITE-embedded offer fetched over `GET /calls/{id}/offer`). Answering
  a video offer without camera permission falls back to a voice-only accept.
  Group calls are out of scope for this 1:1 call document; their signaling-only
  contract is in
  [`api-contract.md`](api-contract.md#group-information-and-calls).
- Call delivery while closed: token registration and server high-priority
  FCM dispatch exist with OAuth2 service-account authentication
  (`DefaultFcmPushService`, `NotificationEventListener`). A closed or
  recents-swiped Android app receives `CALL_INVITE`, rings for the full
  server-issued `ringExpiresAt` window, and receives `CALL_ENDED` terminal
  pushes (`ACCEPTED`, `MISSED`, `CANCELLED`, `REJECTED`, `COMPLETED`, `FAILED`;
  `BUSY` invitations never ring and are not pushed) so another device answering
  or a caller cancelling dismisses the ring and a timeout can still post the
  missed-call alert. On Android 14+ the incoming call uses the platform
  `CallStyle` ring only when full-screen-intent access is granted; when access
  is denied the app falls back to a plain high-priority `CATEGORY_CALL`
  notification with Accept/Decline actions (never crashing or silently
  dropping the alert). A push-woken answer parks `ACCEPT` briefly while its
  STOMP reconnect completes. However, live push delivery still requires an
  external Firebase project and credentials (`FCM_SERVICE_ACCOUNT_JSON` on the
  server and `google-services.json` on Android, none bundled in the repository).
  Without external Firebase credentials configured, an offline or backgrounded
  callee receives no over-the-air ring notification; the ring expires as a
  missed call after the 45-second timeout and leaves a history row plus a
  localized chat line. Android force-stop (Settings > Force stop) prevents FCM
  wakeup until the user opens the app again.
- If Android notification permission is denied, an incoming call alert cannot
  be posted while NexaChat is backgrounded; a direct activity launch may also
  be blocked by Android, so the incoming call may expire as missed. When
  full-screen-intent access is denied on Android 14+, the fallback notification
  still alerts when notification permission and the Calls channel are enabled,
  but cannot open the full-screen ringing UI from the background.
- Presence privacy settings do not affect calling. A user who hides presence
  can still place and receive calls.
- Web calls are not offered in E2EE conversations; a web session ignores an
  E2EE `CALL_INVITE` without ringing, accepting, or sending a terminal signal,
  and may show the Android-only notice. This leaves the ringing call available
  to an Android session on the same account. The server does not block those
  calls because Android E2EE calls use unencrypted media by design.
- The audio path has not been verified between two real devices: the live E2E
  and on-device verification exercised signaling, SDP/ICE relay, mute/speaker
  routing and teardown, but not an audio stream between two WebRTC endpoints.
- New inbox call previews compare the token's caller ID with the signed-in
  user. Older three-part `CALL|...` rows lack a caller ID. A completed row uses
  a direction-neutral label; the other outcomes do not encode direction.

## Verification

- `python tools/e2e/calls/call_e2e.py` passes against a live server: invite →
  accept → SDP/ICE relay → end, busy, reject, cancel, and the production 45 s
  ring timeout. The run asserts the timeout is not early and that the caller
  received server heartbeats while ringing.
- Android call screens are captured on an API 35 emulator in
  `docs/media/screens/09-outgoing-call-dark-en.png` and
  `docs/media/screens/11-call-failure-dark-en.png` (indexed in `docs/media/README.md`).
