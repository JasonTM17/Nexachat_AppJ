# End-to-end encryption (v1 and signed v2)

E2EE is an optional preview for text messages in one-to-one Android chats.
Android encrypts text on the sending device and decrypts it on devices with
a matching key. The server stores public device keys, opaque ciphertext,
wrapped content keys, and message metadata. **v2** adds sender-authenticated
`E2EE_V2` messages signed with a per-device Ed25519 key; **v1** remains the
legacy scheme and has no sender authentication.

## Trust model

- v1 protects stored traffic against *passive* database exposure: rows hold
  `e2ee1:` ciphertext and wrapped content keys, so reading the database alone
  does not reveal plaintext. The scheme has **no independent cryptographic
  audit or production certification**.
- Before verification, Android can encrypt to the device directory supplied by
  the authenticated server. A malicious server could present the same
  substituted roster to both members and produce matching codes. In v1,
  sender attribution also relies on the server; v1 has no sender signatures.
  v2 signs messages (below), but a malicious server can still substitute a
  roster before the user verifies, so until verification v2 is still TOFU.
- Users can compare the safety code through a separate trusted channel and
  confirm it in Android. The `NC1` code is the SHA-256 digest of a canonical
  binary transcript containing the conversation ID and both members' device
  rosters, sorted by user ID and then by device ID. It includes each device's
  key algorithm and X25519 public key. For a v2 conversation the transcript
  header is `NexaChat/keyset-check/2` and each device also contributes its
  32-byte Ed25519 signing public key; v1 conversations keep the `/1` transcript.
  Confirmation rereads the directory and pins the exact displayed transcript
  and digest locally for that account and conversation.
- v2 sender verification: every `E2EE_V2` message embeds the sender's device
  id, signing public key and Ed25519 signature. The signature covers the
  conversation id, sender user id, sender device id, client message id,
  ciphertext wire and the canonical envelope set. The recipient verifies it
  before decrypting. When the conversation's verified transcript is a v2
  transcript, the sender device/signing key must match that pinned transcript;
  a legacy `e2ee1:` message is then rejected as a downgrade. Before a v2
  transcript is verified, the embedded signing key is accepted TOFU (same
  trust level as v1). Any missing/invalid signature or mismatched pinned key
  produces the normal "can't decrypt" placeholder — never plaintext/ciphertext
  fallback.
- After verification, an unavailable or invalid device roster pauses encrypted
  sending until a valid roster matching the confirmed keys is read. When Android
  records a different set of keys, sending stays paused until the user verifies
  the new roster, even if the old roster returns. With a stored trust record,
  Android also refuses to send plaintext if the conversation's E2EE flag is off.
  Signing out or clearing local account data removes the local trust record.
- Device identity is per installation: an X25519 key pair whose private half
  never leaves the client (Android seals it with the Keystore-backed
  `AesGcmTokenCipher`; it is wiped on sign-out). `e2ee_devices` only stores
  `public_key` (32 bytes), optional `signing_public_key` (Ed25519, 32 bytes)
  plus `revoked_at`. Existing installations mint their signing pair lazily
  without rotating the X25519 identity; registering the signing key under an
  active device id is allowed once, a different signing key conflicts.
- The Android Encryption screen lists the conversation's active devices and
  offers **Remove** for the signed-in account's other installations
  (`DELETE /api/v1/e2ee/devices/{deviceId}`). This only revokes the existing
  key registration. A signed-in device can register a fresh key automatically.
  For a lost device, use **Sign out all devices**. On ordinary Android sign-out,
  the app wipes its local key and attempts to revoke the current registration.
  A changed roster changes the NC1 transcript, so previously verified peers
  must compare the code again before sending resumes.

## Crypto scheme (client-side, Tink `subtle`)

Per message:

1. `contentKey` = 32 random bytes; `nonce` = 12 random bytes.
2. `ct` = AES-256-GCM(contentKey, nonce, utf8(text), aad) where
   `aad = "nexachat-e2ee-v1|" + conversationId + "|" + senderId + "|" + clientMessageId`.
3. `eph` = fresh X25519 pair. For each active member device `d` (including the
   sender's own devices):
   `kek = HKDF-SHA256(X25519(eph.priv, d.pub), salt = utf8(clientMessageId),
   info = "nexachat-e2ee-v1-kek|" + d.deviceId, len = 32)` and
   `wrapped = AES-256-GCM(kek, random nonce, contentKey, aad)` → `nonce || ct`.
4. Wire `content` = `"e2ee1:" + base64url-nopad(eph.pub(32) || nonce(12) || ct)`.
5. `e2eeEnvelopes` = `[{deviceId, wrappedKey: base64url-nopad(nonce||ct)}]`.

Decrypt: find the envelope for your own deviceId, derive `kek` from your
private key and `eph.pub`, unwrap the content key, decrypt. Any failure
renders a "can't decrypt" placeholder — never a crash, never a plaintext
fallback.

### E2EE v2 (signed wrapper around the v1 content)

`E2EE_V2` keeps the v1 encryption above. Let `rawWire = eph.pub(32) || nonce(12) || ct`
and let `envelopes` be the same wrapped-key entries (1-40, bounded by
`2 x maxActiveDevices`). The sender also has
an Ed25519 signing pair; `senderDeviceId` is its UUID, `signingPub` the 32-byte
public key and `signature` 64 bytes. Wire:

1. `canonical = "nexachat-e2ee-v2|" + conversationId + "|" + senderId + "|" +
   senderDeviceId + "|" + clientMessageId + "|" + base64url(rawWire) + "|" +
   base64url(SHA-256(sorted lines "lowercaseDeviceId:wrappedKey" joined by \n))`
2. `signature = Ed25519.Sign(signingPrivate, utf8(canonical))`
3. `content = "e2ee2:" + base64url-nopad(rawWire || senderDeviceId(16) ||
   signingPub(32) || signature(64))`; request `encryption = "E2EE_V2"`.

The receiver splits the 112-byte tail, verifies the signature over the
reconstructed canonical input, then rebuilds the v1 wire `"e2ee1:" +
base64url(rawWire)` and decrypts. `rawWire` is unchanged, so the v1 AAD/HKDF
rules still bind conversation, sender and client message id. The wire ceiling
is still 41,000 characters: for the worst-case 10,000-character plaintext,
30,060 raw bytes + 112 tail bytes encode to 40,236 characters.

## Server surface

Experimental status: v1 is a DIRECT-only rollout-gated preview, not a certified feature.
`nexachat.e2ee.v1-activation-enabled`
(`NEXACHAT_E2EE_V1_ACTIVATION_ENABLED`, default `false`) is the fallback gate
used when no explicit runtime policy override exists. The gate is deliberately
narrow: it rejects only false→true transitions with
`E2EE_V1_ACTIVATION_DISABLED` before any readiness check or write. Already
enabled conversations can still send and read encrypted messages subject to
the device and keyset checks. Users can turn encryption off, and existing
ciphertext remains encrypted. Device registration stays available.

The shipped runtime policy (Flyway `V102__e2ee_full_policy_defaults.sql`) turns
the complete admin control plane ON by default: new activations are forced ON
(`activation_enabled=true`), new activations require signed E2EE v2
(`require_v2=true`), the Android encryption settings UI is shown
(`settings_ui_enabled=true`), and the per-user active device limit is the
maximum of 20. That explicit DB override is authoritative and is honored by
clients through `GET /api/v1/e2ee/policy` and
`GET /api/v1/conversations/{id}/e2ee` — including release Android builds whose
compiled `BuildConfig.E2EE_V1_ACTIVATION_ALLOWED` and
`BuildConfig.E2EE_SETTINGS_UI_ENABLED` remain `false` as defense-in-depth
fallbacks (`-Pe2eeV1ActivationEnabled=true` still only opts `debug`/`localSmoke`
in when the server policy is absent). The compiled project property defaults to
`false` in every variant, with release always staying `false` even when the
property is passed. Admins can still change or emergency-disable policy through
the audited endpoints below.

### Runtime admin control plane (zero backdoor)

Admins can manage E2EE rollout without restarting the server via `/e2ee` in
`admin-web` (backed by Flyway `V84__e2ee_admin_settings.sql`, singleton
`e2ee_settings` row):

- **Policy (`PATCH /api/v1/admin/e2ee/settings`):** optimistic-concurrency
  updates with mandatory audit reason (`E2EE_SETTINGS_UPDATE`, conflicts return
  `E2EE_SETTINGS_CONFLICT` 409 and record an audit attempt):
  - `activationEnabled` (`null` = inherit env `nexachat.e2ee.v1-activation-enabled`,
    `true` = force ON, `false` = force OFF).
  - `requireV2` (blocks legacy v1 fallback on new activations with
    `E2EE_V2_REQUIRED` 409).
  - `settingsUiEnabled` (`null` = inherit client default, `true` = show UI,
    `false` = hide UI; read by clients via `GET /api/v1/e2ee/policy`). The
    policy endpoint returns the tri-state override as-is: `null` is not
    collapsed to `false`, so clients without a compiled default stay hidden
    while clients with a compiled default can inherit it. The admin snapshot
    keeps an effective boolean (`false` while inherit) plus
    `settingsUiOverride` for the raw tri-state.
  - `maxActiveDevices` (`1..20`, default `10`).

Admin policy changes are not retroactive: `requireV2` gates new activations and
does not reject sends in conversations already enabled at v1, and lowering
`maxActiveDevices` only blocks new device registrations (existing active devices
remain valid until revoked). The combined device roster of a direct chat may
contain up to 2 × `maxActiveDevices` envelopes (maximum 40). Every successful
policy update inserts an append-only `e2ee_policy_history` row (V93) with
revision, actor, reason and before/after JSONB snapshots, and persists
`updated_reason` alongside `updated_by`/`updated_at`; operators read the
newest-first history via `GET /api/v1/admin/e2ee/policy/history` (`no-store`,
paginated).
- **Visibility & emergency controls:** aggregate device/conversation counts
  (`GET /api/v1/admin/e2ee`), encrypted conversation metadata and emergency
  disablement (`GET /api/v1/admin/e2ee/conversations`,
  `POST /api/v1/admin/e2ee/conversations/{conversationId}/disable` — audited as
  `E2EE_CONVERSATION_DISABLE`, historical ciphertext remains encrypted),
  a `no-store` conversation detail drawer
  (`GET /api/v1/admin/e2ee/conversations/{conversationId}`: type, title,
  member/device status, fingerprint-only device metadata and revocation
  summary; never keys, envelopes or plaintext), and public key SHA-256
  fingerprints / device revocation
  (`GET /api/v1/admin/e2ee/users/{userId}/devices`,
  `GET /api/v1/admin/e2ee/devices?status=&supportsV2=&userId=&deviceId=&q=`,
  `POST /api/v1/admin/e2ee/devices/{deviceId}/revoke` — audited as
  `E2EE_DEVICE_REVOKE`, first revoke persists `revoked_by`/`revoke_reason`, and
  `POST /api/v1/admin/e2ee/users/{userId}/revoke-all` — audited as
  `E2EE_USER_DEVICES_REVOKE`, revokes all active devices under the canonical
  user-then-devices lock order and returns `revokedCount`/`revokedDeviceIds`).
  `GET /api/v1/admin/e2ee/over-cap` lists users above the effective
  `maxActiveDevices` cap with safe device fingerprints. All E2EE admin
  mutations and reads recheck a live active `ADMIN` role under `FOR SHARE`;
  device revocation is idempotent and never overwrites the original
  `revoked_at`/`revoked_by`/`revoke_reason`.
- **No private keys or decryption:** the server and admin console never store,
  expose, or decrypt message content or device private keys.
- **Release build compatibility:** `BuildConfig.E2EE_V1_ACTIVATION_ALLOWED` and
  `BuildConfig.E2EE_SETTINGS_UI_ENABLED` stay `false` in release builds
  (preserving `EncryptionReleasePolicyTest`). Compatible apps read
  `GET /api/v1/e2ee/policy` and honor explicit server-managed activation
  overrides (`serverManagedActivation=true`) and UI visibility flags. Because
  V102 sets `activation_enabled=true` and `settings_ui_enabled=true` in the
  runtime policy, release builds get the full E2EE settings UI and activation
  capability by default without weakening the compiled release guards.

- `PUT /api/v1/e2ee/devices/{deviceId}` — idempotent registration of a
  base64url 32-byte public key and optional `signingPublicKey` (base64url
  32-byte Ed25519 public key); response and roster carry `signingPublicKey`
  when present. An active device may add its signing key once (same X25519
  key); a different signing key is a 409 `E2EE_DEVICE_CONFLICT` (rotation needs
  a fresh device id). 409 `E2EE_DEVICE_CONFLICT` on id/owner/key mismatch or
  reuse of a revoked id; 409 `E2EE_DEVICE_LIMIT` beyond `maxActiveDevices` (default 10);
  rate limited. `DELETE` revokes (own device only, idempotent).
Logout-all, password reset and account deletion revoke every device of the
user. Password change keeps only the installation identified by the optional
`e2eeDeviceId` (every other active device key is revoked) and revokes every
device when that id is absent; the Android client sends its current device id.
- `GET|PUT /api/v1/conversations/{id}/e2ee` — DIRECT only. GET returns
  `{enabled, devices, experimentalV1ActivationAllowed, version}` (active
  devices of all members with `signingPublicKey` when present, the server
  rollout capability and the new-send protocol version: `1` or `2`). PUT
  toggles; a fresh activation selects `version: 2` only when every active
  member device has a signing key AND the conversation has no `E2EE_V1` rows;
  otherwise it stays `version: 1`. An already-enabled conversation is a no-op,
  so upgrading means turning E2EE off and on again; a conversation with legacy
  v1 rows stays v1 (start a fresh chat for signed v2). Enabling
  requires every member to own an active device (`E2EE_PEER_NOT_READY`), is
  a no-op when unchanged, and otherwise posts a SYSTEM line plus the
  regular `CONVERSATION_UPDATED` snapshot. New false→true activation is
  additionally gated by the experimental rollout flag and returns 409
  `E2EE_V1_ACTIVATION_DISABLED` while it is off; turning encryption off
  never consults the gate. A committed false→true switch also ends every
  active live-location session in that conversation (the usual `STOPPED`
  frame is broadcast after commit); live location cannot start or update
  while E2EE is on.
- `POST /conversations/{id}/messages` with `encryption: "E2EE_V1"` +
  `e2ee1:` content (v1 conversation) or `encryption: "E2EE_V2"` + `e2ee2:`
  content (v2 conversation), and `e2eeEnvelopes` (1-40 unique entries). A v2
  conversation rejects `E2EE_V1`, and a v1 conversation rejects `E2EE_V2`; the
  server requires signing keys for all active devices at v2 activation and
  on each v2 send. Recall and expiry clear the ciphertext while keeping the
  encryption marker on the deleted row. The
  envelope device set must EQUAL
  the active devices of all current members — including every device of the
  sender, which wraps a content key for itself — else `E2EE_STALE_DEVICES`.
  A new send also requires every current member to own at least one active
  device: if any member has zero, it fails with `409 E2EE_PEER_NOT_READY`
  before the row is stored or pushed. An idempotent replay of an already-stored
  `clientMessageId` still returns the stored row unchanged.
  `content` is opaque ciphertext and may be up to 41,000 characters: the
  wire ceiling for a 10,000-character plaintext (at most 30,000 UTF-8 bytes)
  after the `e2ee1:` prefix, base64url expansion and 60-byte header/GCM tag;
  the v2 wrapper's 112-byte tail still fits under 41,000.
  Plaintext sends keep the 10,000-character cap.
  Before the conversation row lock, an encrypted send into a DIRECT
  conversation takes `FOR NO KEY UPDATE` on every member's `users` row in
  UUID order — the same lock registration holds for its whole transaction
  (`FOR KEY SHARE` cannot substitute: PostgreSQL does not conflict it with
  `FOR NO KEY UPDATE`). An encrypted-flagged send into a GROUP takes only
  the sender-row lock before the same validation rejects it, so a large
  member list cannot be turned into a lock-amplification. A device
  enrolled concurrently therefore either commits before the send's locks
  (and must be covered) or waits for the send to finish; a client on a
  stale snapshot refetches the directory and re-encrypts on this error. Enabled conversations require the field
  (`E2EE_REQUIRED`), accept TEXT only (`E2EE_MEDIA_UNSUPPORTED`), and reject
  mentions. Reminder creation and edits in an `e2ee_enabled` conversation return
  `409 E2EE_REQUIRED`; listing and deleting reminders created before encryption
  was enabled remain available (their plaintext titles stay readable).
- `MessageResponse` carries `encryption` and `e2eeEnvelopes` on every read
  surface (history, sync delta, realtime broadcast, send result).
- The server validates the v2 scheme and `e2ee2:` prefix but deliberately does
  not perform Ed25519 verification in this phase: signatures and the embedded
  sender device/key are verified end-to-end by clients. The server checks
  scheme/envelope/device-set rules; the envelope covers the complete active
  device roster exactly as in v1.
- `InboxEntry` carries `e2eeEnabled` and `lastMessageEncrypted` (snippet
  suppressed); `ReplyRefResponse` carries `encrypted` with `content: null`.

## What the server deliberately does not see

Encrypted rows are excluded from message search, archive extraction, inbox
snippets, and quote/pin previews. Ask, Summary, and Translation reject
conversations with E2EE enabled. Encrypted messages also stay out of their
inputs after the conversation flag is turned off. Push
payloads contain only ids and the sender name — never ciphertext or
plaintext. Server logs mask `content` fields regardless.

## Limits (v1 and signed v2)

- No forward secrecy or double ratchet: a leaked device private key exposes
  messages addressed to it.
- Sender authentication (v2) only: no ratchet/forward secrecy or
  post-compromise security yet.
- v2 is TOFU before verification; a malicious server can still substitute a
  roster before both sides verify. Once a v2 transcript is pinned, forged
  signatures and `e2ee1:` downgrade rows fail closed. Plaintext rows or a
  malicious UI-level downgrade remain outside this layer's scope; the server
  still enforces E2EE for honest deployments.
- The server does not independently verify Ed25519 signatures; tests cover
  client verification. Existing v1 conversations cannot upgrade in place if
  they already contain `E2EE_V1` rows — start a new direct chat for v2.
- Once a conversation is v2, every active member device must keep a signing
  key. Registering a v1-only device (or one without a signing key) later makes
  v2 sends fail closed (`E2EE_STALE_DEVICES` / `E2EE_KEYSET_INVALID`) until that
  device is updated or removed. QR payloads remain reserved/v1-only; v2 uses
  the `NC1` safety code over the `/2` transcript.
- No encrypted media: attachments, voice, and polls are refused while E2EE is
  on.
- No history for devices added later; no key backup.
- No encrypted edits (`E2EE_EDIT_UNSUPPORTED`); delete/recall still works.
- DIRECT conversations only; groups are rejected
  (`E2EE_UNSUPPORTED_CONVERSATION`, enforced by a DB CHECK).
- Calls in an E2EE conversation require the separate Call E2EE v1 handshake
  (ephemeral per-call P-256 keys, not the text-chat device keys); the server
  rejects an unencrypted INVITE/ACCEPT there. See
  [calls.md](calls.md#call-e2ee-v1) for modes, trust model, and fallbacks.
