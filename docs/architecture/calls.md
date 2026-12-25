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
authoritative `e2eeEnabled` flag. Calls in text-E2EE conversations are now
end-to-end encrypted at the media layer: the server requires an `e2ee` INVITE
offer in an E2EE conversation and requires a matching `e2ee` ACCEPT before the
call can become `ACTIVE` (see [Call E2EE v1](#call-e2ee-v1)). A client that
cannot satisfy the handshake ignores the invite locally: it creates no
incoming-call UI, does not accept, and sends no REJECT/END/CANCEL, so another
session/device of the same account can still answer and the caller's ring
continues until answer or timeout. Older parsers ignore the additive `e2ee`
fields.

The web client fetches the authenticated ICE configuration for every peer
connection and fails the call closed when the request fails or returns no
usable server; it has no hard-coded public STUN fallback. After acceptance,
either web endpoint ends the call and stops local tracks when no remote
description or connected media path is established within 25 seconds. While a
call is still ringing, the web callee fetches the stored INVITE offer before
sending `ACCEPT`, because the server only serves that offer in `RINGING`.

## Call E2EE v1

Calls keep mandatory WebRTC DTLS-SRTP and add an application-layer, per-call
encryption layer between the two endpoints. All key material is ephemeral and
memory-only: nothing is persisted or registered.

### Handshake and negotiation

- Optional `e2ee` object on `INVITE` / `ACCEPT`:
  - `INVITE`: `{ "v": 1, "modes": ["web-v1", "android-v1"], "pub": "<P-256>", "required": true|false }`
  - `ACCEPT`: `{ "v": 1, "mode": "web-v1"|"android-v1", "pub": "<P-256>" }`
  - `pub` is a base64url-no-padding 65-byte uncompressed P-256 point (`0x04 || X || Y`).
- The server validates shape/key (allowed modes `web-v1`, `android-v1`), stores
  the INVITE offer with the call, relays it in `payload.e2ee` of `CALL_INVITE`,
  and requires an ACCEPT `mode` drawn from the offered `modes`. It relays the
  chosen ACCEPT object in `payload.e2ee` of `CALL_ACCEPTED` to both sides.
- In a text-E2EE conversation the server forces `required=true` and rejects an
  INVITE without `e2ee`; an ACCEPT without a matching `e2ee` is rejected with
  `CALL_STATE_INVALID` (the call stays `RINGING`). The server re-reads the
  conversation's E2EE flag at ACCEPT, so enabling E2EE while a call is still
  ringing also blocks a plaintext answer. In normal conversations an ACCEPT
  without `e2ee` is a transport-secure (DTLS-SRTP) fallback; a call already
  ACTIVE when E2EE is switched on is not upgraded mid-call.
- An `e2ee` field on `SDP`, `ICE`, `REJECT`, `CANCEL`, or `END` fails
  `VALIDATION_FAILED`; invalid keys, versions, duplicate/unknown modes, or an
  unoffered ACCEPT mode also fail `VALIDATION_FAILED`.
- `web-v1` is used by Web Messenger 1:1 calls and every leg of the Web/WebView
  group-call mesh; `android-v1` is used by Android native 1:1 calls. A Web ↔
  Android native 1:1 call has no common frame format and runs transport-secure
  only outside E2EE conversations (inside one it fails closed). Each client
  shows an E2EE badge/SAS only when its own expected leg negotiated E2EE.
- Rollout order: deploy the server first, then Web/Android clients. The server
  is authoritative for required E2EE. Updated Web and Android clients also fail
  closed locally in E2EE conversations (Web from the cached/conversation flag;
  Android passes the chat's E2EE state on outgoing calls and decodes
  `e2eeEnabled` on `CALL_INVITE`, deferring a push-woken ACCEPT until the
  invite reveals the offer). An older server that predates this feature cannot
  enforce required E2EE and may omit the flag, so it is unsupported; clients
  fall back to transport security only in normal conversations when the peer
  omits `e2ee`.

### Key schedule

- Label `nexachat-call-e2ee-v1`; scope:
  - 1:1: `1:1|<conversationId>|<callId>` with `a` = caller, `b` = callee.
  - group leg: `group|<conversationId>|<lowerSessionId>|<higherSessionId>` with
    `a` = lower session id, `b` = higher.
- `transcript = label + "|" + mode + "|" + scope + "|a:" + pubA + "|b:" + pubB`
- `okm = HKDF-SHA256(ikm = ECDH(priv, peerPub), salt = utf8(label), info = utf8(transcript + "|keys"), 64 bytes)`;
  `keyAtoB = okm[0..32]`, `keyBtoA = okm[32..64]`. A sends with `keyAtoB` and
  receives with `keyBtoA`; B the reverse.
- SAS = uppercase hex of `HKDF-SHA256(ikm, salt, utf8(transcript + "|sas"), 4 bytes)`
  formatted `XXXX-XXXX`; both sides display the same code.
- The JS and Java implementations are pinned to the same cross-language ECDH/HKDF
  vector (`F609-E467` / fixed keys) in `tools/site-tests/call-e2ee.test.mjs` and
  the Android `CallE2ee` unit test.

### `web-v1` encoded-frame format (Chrome/WebView Encoded Transform)

- Sender and receiver transforms use `RTCRtpSender/Receiver.createEncodedStreams()`;
  receivers are bound before `setRemoteDescription` because Chrome rejects later
  attachment. Transceivers are restricted (`setCodecPreferences`) to VP8(+RTX)
  video and Opus audio so the clear codec-header length is known; failure to
  restrict fails the call closed.
- Empty/DTX frames pass through unchanged. Other frames:
  `prefix || 0x01 || nonce[12] || AES-256-GCM(key, nonce, body, aad)` where
  `prefix` is the clear codec header (VP8 keyframe 10 bytes, VP8 delta 3 bytes,
  Opus TOC 1 byte) kept in place for depacketization, `body` is the remaining
  payload, and
  `aad = utf8("nexachat-call-e2ee-frame-v1") || 0x00 || kind(1 audio, 2 video) || uint64be(timestamp) || prefixLen(1) || prefix`.
- Nonce = 3 random bytes || kind marker (1 audio, 2 video) || 8-byte strictly
  increasing frame counter, unique per sender transform and distinct between
  audio/video senders sharing a leg key. Ciphertext/tag replaces the body; any malformed/truncated frame,
  unknown version, AAD mismatch, or authentication failure is dropped, never
  passed through. Prefix bytes are authenticated but not encrypted (they expose
  codec framing metadata only, not media content).
- Ciphers are per track and directional (`sendKey` / `receiveKey`).
- Group call mesh: each session/rejoin generates one ephemeral identity; peers
  exchange a symmetric `e2ee` hello as the first queued signal per peer and
  derive pairwise keys once both public keys are present. The same offer is
  repeated on every later signal while the leg has not fallen back, so a lost
  or throttled hello POST is recovered from the next flags/description/candidate
  batch without downgrading either side. New peers start with locked ciphers
  (frames dropped in both directions) and unlock atomically. The legacy grace
  timer (5 s) is armed only when a peer actually sends its first non-hello
  signal; a silent/slow E2EE joiner therefore stays locked (never asymmetrically
  falls back) until it speaks. A peer that sends no valid hello within 5 s of
  its first signal falls back to transport-only for that leg and stops
  advertising E2EE; a valid hello that cannot be derived fails closed (ciphers
  stay locked and the leg is marked failed rather than downgraded). Legacy peers
  without the hello keep working and ignore the additive field. Before applying
  a remote offer, any offer m-line kind without a local transceiver gets a
  pre-bound receive-only receiver (Chrome-matched through a transient local
  dummy track added then removed, with `addTransceiver('video', {direction:
  'recvonly'})` as fallback) so an audio-only answerer can decrypt remote
  video; any non-inactive receiving transceiver that still appears unbound is
  dropped fail-closed and never attached to the tile. ICE restarts reuse the
  leg keys/ciphers; a lease-recovery rejoin replaces the session id and
  identity so fresh pairwise keys are derived. The room badge reads
  `Mã hóa đầu cuối` only when every live peer leg is E2EE-active and falls back
  to `Mã hóa vận chuyển` (or `Không thể mã hóa đầu cuối`) when any leg is
  transport-only or failed. Each active remote tile shows its pairwise SAS pill
  (`XXXX-XXXX`, accessible label `Mã xác minh` / `Verification code`); the pill
  is hidden while pending, on transport fallback, and on failure. Users compare
  the matching pills on both sides, just like the 1:1 code.
- 1:1 lifecycle: the caller includes an `e2ee` offer on `INVITE`; the callee
  includes the selected `e2ee` on `ACCEPT`; the caller validates it on
  `CALL_ACCEPTED`. Deriving keys before PeerConnection setup lets both sides
  install transforms before any media flows. A required handshake failure ends
  the call with `e2eeFailed` and sends `END`; malformed or mismatched ACCEPT is
  never downgraded.

### `android-v1` (native FrameCryptor)

- Android native 1:1 calls use `org.webrtc.FrameCryptor` (AES-GCM, per-call key
  provider, `android-v1` directional keys: `"local"` participant holds the send
  key, `"remote"` the receive key) with the same key schedule. Every local RTP
  sender and every receiving RTP receiver gets a cryptor before it can carry
  media; key install or cryptor creation failure ends the call closed, and
  frames arriving before a cryptor is ready are discarded. The key provider
  uses a static, no-ratchet ring (`ratchetWindowSize=0`, failure tolerance 10):
  a bad or missing key drops frames instead of rotating or desynchronizing the
  per-call key. The bundled
  `stream-webrtc-android` 1.3.10 build cannot combine
  `CryptoOptions.setRequireFrameEncryption(true)` with FrameCryptor video
  receive (the legacy buffered decryptor drops every frame; verified in the
  emulator instrumented test), so the engine enforces fail-closed by always
  attaching cryptors and failing the call on any setup error instead of relying
  on that flag. No private keys or SAS values are logged; the SAS is shown only
  in the call UI badge. A push-woken Android ACCEPT is deferred (up to the
  normal 10 s accept-delivery window) until the STOMP `CALL_INVITE` arrives so it
  can carry the e2ee answer instead of silently falling back; outgoing calls
  launched from an E2EE chat pass `required=true` in the offer, and an invite
  whose event carries `e2eeEnabled=true` requires E2EE even if the offer flag is
  missing, failing closed with `E2EE_FAILED` when it cannot be honored.

### Trust model and limitations

- **TOFU with visible SAS.** The authenticated signaling server relays ephemeral
  public keys. Without an out-of-band identity binding, a malicious signaling
  server could substitute its own keys on both sides; comparing the displayed SAS
  over a trusted channel detects that substitution. The SAS is 32 bits
  (`XXXX-XXXX`), so an unverified comparison has a 2^-32 false-accept chance if
  a user guesses; both Web and Android 1:1 calls and every active group-call
  tile display it. This is not an independent cryptographic audit or production
  certification.
- The application layer protects media payloads from a compromised TURN relay or
  a signaling server that only observes traffic; call metadata (participants,
  timing, IP addresses, RTP headers) is not hidden.
- Authentication failures drop the affected frame/track and never emit plaintext;
  they do not renegotiate or change an active E2EE badge, so a persistent key
  mismatch appears as missing media rather than a downgrade. The frame layer has
  no separate anti-replay window and relies on DTLS-SRTP/RTP ordering; a
  malicious peer replaying its own captured frames inside the same call is not
  prevented by this layer.
- Web ↔ Android native 1:1 calls cannot negotiate a common mode yet and are
  transport-only outside E2EE conversations; in E2EE conversations they fail
  closed. A callee that cannot satisfy the handshake ignores the invite locally
  (so another device of the account can answer), which means the caller may wait
  until the normal ring timeout rather than seeing an E2EE-specific rejection.
  Group calls remain Web/WebView-only in this increment.
- Group E2EE is pairwise per mesh leg (not a group sender-key scheme). A peer
  leg that receives no hello within 5 s falls back to transport encryption for an
  older client and is marked `Mã hóa vận chuyển`; a leg that accepted a valid
  hello and then fails derivation stays locked/failed. An unbound receiving
  transceiver that cannot be pre-bound is dropped rather than rendered in clear.
  WebView 124/APK asset hosting is covered by packaging/allowlist contract tests
  and a Chrome APK-CSP fixture, not by a real-device WebView E2EE browser run.
- Android native E2EE depends on the bundled `stream-webrtc-android` native
  FrameCryptor; the instrumented emulator test covers that integration, not every
  device/ROM.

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
  "mediaType": "AUDIO|VIDEO",
  "e2ee": {"v": 1, "modes": ["web-v1"], "pub": "<base64url 65-byte P-256>", "required": false}
}
```

Control frames carry only `type` and `callId`, plus `mediaType` on `INVITE`
when the caller requests a video call (absent = audio). `e2ee` is optional and
allowed only on `INVITE` (offer with `modes`/`pub`/`required`) and `ACCEPT`
(answer with `mode`/`pub`), as described under [Call E2EE v1](#call-e2ee-v1).
`INVITE` may also carry `sdp` — an `offer` validated like a relayed `SDP`
frame — which the server stores for the push-wake fast path
(`GET /calls/{callId}/offer`); the callee still answers with an `SDP` frame
after `ACCEPT`. `SDP` carries `sdp` only; `ICE` carries `candidate` only. The
caller generates the UUID on `INVITE` and reuses it for the rest of the call.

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
`callerAvatarUrl` are populated on `CALL_INVITE`; `payload.e2ee` carries the
normalized INVITE offer on `CALL_INVITE` and the accepted `{v, mode, pub}` on
`CALL_ACCEPTED` (omitted on other events). End reasons and duration appear on
terminal events.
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
- Calls in text-E2EE conversations require Call E2EE v1 and the server enforces
  the handshake. A session without a compatible mode or runtime support ignores
  the invite locally (no ring, no terminal signal) so another device of the same
  account can still answer; older clients and Web ↔ Android native 1:1 pairs
  cannot complete those calls until they share a mode. Normal conversations
  fall back to transport-security only when ACCEPT omits `e2ee`. See
  [Call E2EE v1](#call-e2ee-v1) for the trust model and per-mode limits.
- The audio path has not been verified between two real devices: the live E2E
  and on-device verification exercised signaling, SDP/ICE relay, mute/speaker
  routing and teardown, but not an audio stream between two WebRTC endpoints.
- New inbox call previews compare the token's caller ID with the signed-in
  user. Older three-part `CALL|...` rows lack a caller ID. A completed row uses
  a direction-neutral label; the other outcomes do not encode direction.

## Verification

- Call E2EE web: `node --test tools/site-tests/call-e2ee.test.mjs` (crypto,
  offer/accept validation, fixed JS/Java vector, frame wire/AAD/tamper/drop
  tests, codec restrictions) and `tools/site-tests/social-call.test.mjs`
  (caller/callee handshake, badge/SAS, fallback, fail-closed paths).
  `python tools/site-tests/call_e2ee_browser.py --channel chrome` runs two real
  Chromium peers through a required-E2EE relay, asserts matching SAS, VP8+Opus
  SDP, wire-frame version/ciphertext checks at the Encoded Transform boundary,
  and decoded remote media; `social_call_browser.py` covers the legacy-peer
  fallback.
- Call E2EE group mesh: `group-call-e2ee.test.mjs` (handshake/hello-first,
  locked ciphers, timeout fallback, invalid vs failing hello, rejoin rotation,
  ICE restart reuse, codec prefs, audio-only pre-bind) and
  `group-call-e2ee-browser.py` (3 real Chromium peers incl. an audio-only
  APK-CSP answerer; pairwise SAS, encrypted wire frames, no plaintext leak,
  decoded remote cameras; legacy fallback after ~5 s with audio resuming only
  after passthrough). `group-call-browser.py` keeps the existing 3-peer layout,
  audio-panel, camera/mute/exit and responsive grid matrix passing with E2EE
  active.
- Call E2EE server: `CallE2eeSignalingTest`, `CallRegistryTest`,
  `CallServiceTest`, `CallControllerTest` cover offer/accept relay, required
  enforcement, malformed frames, and cleanup.
- Call E2EE Android: JVM `CallE2eeTest` (including the pinned JS/Java
  `web-v1` vector `F609-E467`), `CallManagerE2eeTest`, `CallFrameCodecTest`,
  `CallSessionTest`, badge/UI contract tests, and
  `WebRtcPeerConfigurationTest`; emulator `FrameCryptorNativeInstrumentedTest`
  (10 cases: two-way/one-way frame decode, wrong/missing send/receive key drops
  every frame, static no-ratchet key recovery) and
  `CallE2eeBadgeInstrumentedTest` (large-text badge layouts).
- `python tools/e2e/calls/call_e2e.py` passes against a live server: invite →
  accept → SDP/ICE relay → end, busy, reject, cancel, and the production 45 s
  ring timeout. The run asserts the timeout is not early and that the caller
  received server heartbeats while ringing.
- Android call screens are captured on an API 35 emulator in
  `docs/media/screens/09-outgoing-call-dark-en.png` and
  `docs/media/screens/11-call-failure-dark-en.png` (indexed in `docs/media/README.md`).
