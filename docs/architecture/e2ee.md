# End-to-end encryption (v1)

E2EE v1 is an optional preview for text messages in one-to-one Android chats.
Android encrypts text on the sending device and decrypts it on devices with
a matching key. The server stores public device keys, opaque ciphertext,
wrapped content keys, and message metadata.

## Trust model

- v1 protects stored traffic against *passive* database exposure: rows hold
  `e2ee1:` ciphertext and wrapped content keys, so reading the database alone
  does not reveal plaintext. The scheme has **no independent cryptographic
  audit or production certification**.
- Before verification, Android can encrypt to the device directory supplied by
  the authenticated server. A malicious server could present the same
  substituted roster to both members and produce matching codes. Sender
  attribution also relies on the server. Sender signatures and ratcheting are
  outside the scope of v1.
- Users can compare the safety code through a separate trusted channel and
  confirm it in Android. The `NC1` code is the SHA-256 digest of a canonical
  binary transcript containing the conversation ID and both members' device
  rosters, sorted by user ID and then by device ID. It includes each device's
  key algorithm and X25519 public key. Confirmation rereads the directory
  and pins the exact displayed transcript and digest locally for that
  account and conversation.
- After verification, an unavailable or invalid device roster pauses encrypted
  sending until a valid roster matching the confirmed keys is read. When Android
  records a different set of keys, sending stays paused until the user verifies
  the new roster, even if the old roster returns. With a stored trust record,
  Android also refuses to send plaintext if the conversation's E2EE flag is off.
  Signing out or clearing local account data removes the local trust record.
- Device identity is per installation: an X25519 key pair whose private half
  never leaves the client (Android seals it with the Keystore-backed
  `AesGcmTokenCipher`; it is wiped on sign-out). `e2ee_devices` only stores
  `public_key` (32 bytes) plus `revoked_at`.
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

## Server surface

Experimental status: v1 is a rollout-gated preview, not a certified feature.
`nexachat.e2ee.v1-activation-enabled`
(`NEXACHAT_E2EE_V1_ACTIVATION_ENABLED`, default `false`) controls whether a
conversation may newly turn encryption on. The gate is deliberately narrow:
it rejects only false→true transitions with `E2EE_V1_ACTIVATION_DISABLED`
before any readiness check or write. Already enabled conversations can
still send and read encrypted messages subject to the device and keyset
checks. Users can turn encryption off, and existing ciphertext remains
encrypted. Device registration stays available. On Android, the compiled
`BuildConfig.E2EE_V1_ACTIVATION_ALLOWED` must also be true: it compiles
`false` in every variant by default, with an explicit opt-in for
`debug`/`localSmoke` via `-Pe2eeV1ActivationEnabled=true`, and stays
`false` in release even when the property is passed.

- `PUT /api/v1/e2ee/devices/{deviceId}` — idempotent registration of a
  base64url 32-byte public key; 409 `E2EE_DEVICE_CONFLICT` on id/owner/key
  mismatch or reuse of a revoked id; 409 `E2EE_DEVICE_LIMIT` beyond 10 active
devices; rate limited. `DELETE` revokes (own device only, idempotent).
Logout-all, password reset and account deletion revoke every device of the
user. Password change keeps only the installation identified by the optional
`e2eeDeviceId` (every other active device key is revoked) and revokes every
device when that id is absent; the Android client sends its current device id.
- `GET|PUT /api/v1/conversations/{id}/e2ee` — DIRECT only. GET returns
  `{enabled, devices, experimentalV1ActivationAllowed}` (active devices of
  all members, plus the server rollout capability). PUT toggles; enabling
  requires every member to own an active device (`E2EE_PEER_NOT_READY`), is
  a no-op when unchanged, and otherwise posts a SYSTEM line plus the
  regular `CONVERSATION_UPDATED` snapshot. New false→true activation is
  additionally gated by the experimental rollout flag and returns 409
  `E2EE_V1_ACTIVATION_DISABLED` while it is off; turning encryption off
  never consults the gate. A committed false→true switch also ends every
  active live-location session in that conversation (the usual `STOPPED`
  frame is broadcast after commit); live location cannot start or update
  while E2EE is on.
- `POST /conversations/{id}/messages` with `encryption: "E2EE_V1"` and
  `e2eeEnvelopes` (1–20 unique entries). The envelope device set must EQUAL
  the active devices of all current members — including every device of the
  sender, which wraps a content key for itself — else `E2EE_STALE_DEVICES`.
  `content` is opaque ciphertext and may be up to 41,000 characters: the
  wire ceiling for a 10,000-character plaintext (at most 30,000 UTF-8 bytes)
  after the `e2ee1:` prefix, base64url expansion and 60-byte header/GCM tag.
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
  mentions. Idempotent replay returns the stored row unchanged.
- `MessageResponse` carries `encryption` and `e2eeEnvelopes` on every read
  surface (history, sync delta, realtime broadcast, send result).
- `InboxEntry` carries `e2eeEnabled` and `lastMessageEncrypted` (snippet
  suppressed); `ReplyRefResponse` carries `encrypted` with `content: null`.

## What the server deliberately does not see

Encrypted rows are excluded from message search, archive extraction, inbox
snippets, and quote/pin previews. Ask, Summary, and Translation reject
conversations with E2EE enabled. Encrypted messages also stay out of their
inputs after the conversation flag is turned off. Push
payloads contain only ids and the sender name — never ciphertext or
plaintext. Server logs mask `content` fields regardless.

## Limits (v1)

- No forward secrecy or double ratchet: a leaked device private key exposes
  messages addressed to it.
- No encrypted media: attachments, voice, and polls are refused while E2EE is
  on.
- No history for devices added later; no key backup.
- No encrypted edits (`E2EE_EDIT_UNSUPPORTED`); delete/recall still works.
- DIRECT conversations only; groups are rejected
  (`E2EE_UNSUPPORTED_CONVERSATION`, enforced by a DB CHECK).
