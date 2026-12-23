# Admin console

The server and `admin-web` support legacy alert triage (V36), private safety signals (V69), public-content safety signals (V81), a staff queue for account/message/conversation abuse reports and per-account activity history.

## What it does

A separate staff console for system and account management:

- **Accounts** — list/search/filter users, detail counters, suspend/unsuspend (suspension revokes access and refresh tokens and locks REST + WebSocket use), revoke sessions, role changes, staff warnings delivered as in-app notices (V96 structured `ACCOUNT`/`MESSAGE` context with an optional operator-authored user-facing message and EN/VI rendering; new structured warnings never disclose the internal audit reason, while pre-V96 `LEGACY` rows remain verbatim and may still contain it), a staff-visible notice history with read state and `?lang=` rendering, ADMIN-only purpose-bound push-notification device inspection and single-device revocation, and ADMIN-only active-session inspection with single-session sign-out.
- **Bots** — ADMIN-only registry oversight at `admin-web` `/bots` over the V100 bot platform (`/api/v1/admin/bots`): searchable/filterable list with real summary counters (built-in/external, enabled/paused/admin-blocked/deleted, webhook/polling, pending/in-flight updates, delivery errors), a deep-linkable detail drawer with owner link, command roster, install count, credential state and delivery health, and step-up-protected controls to disable a bot, clear an administrative block, or revoke bot credentials. Webhook endpoints are reduced to scheme/host/port/path and token hashes, webhook secrets and message bodies never leave the server. Mutations lock actor and bot in canonical order, fence leases, drop pending updates, write immutable audit rows (`BOT_DISABLE`, `BOT_ENABLE`, `BOT_CREDENTIAL_REVOKE`, target `BOT`) and require step-up purpose `BOT_GOVERNANCE`. An administrative block is stored separately from the owner's enabled switch, so the owner cannot re-enable the bot until an ADMIN clears it; owners can recover a credential revocation only through explicit token rotation. Built-in bots are read-only.
- **Alerts** — high-risk signals for administrators, plus a separate staff queue for historical alerts with assignment, resolution, bulk dismissal and notes. ADMIN also sees reference-only message signals and public-feed content signals (author, category, source and bounded snippet) and can page/filter the eligible message signals at `GET /api/v1/admin/safety-signals` (`category`, `from`, `to`, `page`, `size`), which returns only `{reference, category, createdAt, expiresAt}` and never a message id, sender or content. Plaintext alert reveal is ADMIN-only in legacy mode.
- **Reports** — staff queue for `USER`, `MESSAGE` and `CONVERSATION` abuse reports (`/api/v1/admin/reports`) with status, target-type, assignee (`ME`, `UNASSIGNED`, staff id), `overdue`/`slaHours` filters and a queue summary (`open/reviewed/dismissed/overdue/unassigned/total`), E2EE reporter-provided snapshot labelling, deep links to user investigation, assignment/release with optimistic revision checks (`SAFETY_REPORT_ASSIGN`; moderators claim unassigned reports or release their own), resolution provenance + per-report timeline/staff notes, per-target bulk claim/assign/resolve, and audited resolution (`SAFETY_REPORT_RESOLVE`; dismissing requires a reason; a second resolve or stale `expectedRevision`/`expectedStatus` returns `409 REPORT_RESOLUTION_CONFLICT`). ADMIN-only `POST /api/v1/admin/reports/{reportId}/evidence` discloses plaintext only for eligible `MESSAGE` reports under the same live-admin, E2EE, opt-out, recall/expiry/suppression guards and 10/min rate budget as message monitoring; every view and denial is audited. Feed targets stay on the **Feed** queue. Responses are `no-store` because message reports may carry evidence text.
- **Feed** — report queue with the same overdue/SLA summary, resolution provenance/revision checks, timeline/notes and bulk actions; assignment, hide/unhide for posts, comments and 24-hour notes with `hiddenBy/hiddenReason` provenance surfaced in the queue, and audited video preview. Unhide that restores a live nonblank post or comment re-enqueues that source for content-safety scanning (see below).
- **Social** — ADMIN-only runtime switches (web feed, video uploads, short videos) and the bilingual live-announcement CMS with revision checks.
- **E2EE** — ADMIN-only rollout policy with an over-cap users notice (`overCapUsers`), aggregate device/conversation counters, conversation metadata filters (enabled/disabled-with-history/all, v1/v2, UUID or member-name search), an audited policy revision history with before/after snapshots and `updatedReason` provenance, encrypted-conversation disablement with a mandatory reason, a `no-store` conversation detail drawer (member/device status and revocation summary; fingerprints only), a paginated `no-store` global device roster (status, v2 support, user ID/device ID/query filters, `revokedBy`/`revokeReason` provenance, public fingerprints only, links to `/users?userId=…`), an over-cap user list, per-user public device-key metadata, idempotent single-device revocation from the roster (provenance-preserving), and user-level revoke-all with a mandatory reason and summary audit row.
- **Rules** — built-in and custom detection rules (KEYWORD, REGEX, payment-CARD detector), enable/severity editing, live pattern test.
- **Audit** — append-only `admin_audit_log` browsable by actor, action, target type, target id, exact actor IP and time range (from/to); rows resolve the actor display name when the account still exists, and target type matches case-insensitively across legacy `user`/`USER` rows. The quick-action picker mirrors the server action catalog. An **Export CSV** action (ADMIN only) downloads the same filtered view newest-first, capped at 5000 rows, with RFC 4180 escaping and formula-injection neutralization; each export sets `Cache-Control: no-store` and appends one `AUDIT_EXPORT` row with the filters and row count (10 exports/minute per actor).
- **System** — KPIs (signups, DAU/WAU, messages, calls, DB/uploads size, 5xx rate, plus additive moderation counters `openSafetyReports`, `openFeedReports`, `overdueReports`, `activeContentSignals`, `activeSafetySignals`), 7/30/90-day series selected in the UI (server cache keyed per window, 30 s TTL), service health, effective alert/content-safety queue status, provider-aware storage status, app version/build, the full RAG counter snapshot (tokens, latency, chunks, guardrails, provider-first outcomes), read-only retention preview and retention status, and the Ops/Release dashboard (runtime alert-pipeline and release-expectation overrides with reset, content-safety queue counters and drift flags). Remote `s3`/`azure` storage reports `UNPROBED` rather than claiming local disk health.

Four staff roles (V90): `ADMIN` (all mutations and investigations), `MODERATOR` (reads, triage, and suspend, revoke sessions or warn on plain accounts), `AUDITOR` (read-only console GETs) and `SUPPORT` (read-only plus alert notes and session revocation for plain `USER` accounts). Operator-seeded accounts holding a configured `nexachat.security.admin-phones` number are promoted to `ADMIN` at startup (`AdminRoleBootstrap`); unverified self-registration and phone linking refuse configured operator numbers, and configured verified emails promote at session issue. Promotion is never auto-revoked by config removal. Self-service MFA, passkey and step-up routes are available to all four staff roles — see [Staff MFA, step-up and passkeys](#staff-mfa-step-up-and-passkeys-v90v94).

## Architecture

```mermaid
flowchart LR
    subgraph admin-web
      UI[admin-web SPA]
    end
    subgraph server
      AC[Admin controllers<br/>/api/v1/admin/**]
      GUARD[AdminGuard]
      AUD[(admin_audit_log<br/>append-only)]
      LSN[AlertScanListener]
      Q[AlertScanQueue<br/>bounded]
      SVC[AlertScanService]
      SCN[SensitiveMessageScanner]
      AR[(alert_rules)]
      AL[(message_alerts)]
      RAG[SafetyRagService]
      SS[(safety_signals)]
      OOR[ConversationAiOptOuts]
      FC[FeedService commit]
      CSL[ContentSafetyScanListener]
      CQ[ContentSafetyScanQueue bounded]
      CSV[ContentSafetyScanService]
      CS[(content_safety_signals)]
    end
    MP[MessageService<br/>commit] -- MessageCreatedEvent --> LSN
    LSN -->|eligible plaintext| Q --> SVC --> SCN
    SCN --> AR
    SVC --> RAG
    SVC -->|high risk| SS
    SVC -.legacy mode.-> AL
    FC -- ContentSafetyEvent --> CSL
    CSL -->|nonblank body| CQ --> CSV --> SCN
    CSV --> RAG
    CSV -->|high risk| CS
    UI -->|Bearer JWT| AC --> GUARD
    AC --> AUD
    SVC --> OOR
    AC -->|ADMIN only| SS
    AC -->|ADMIN only| CS
    AC -->|legacy triage| AL
    AC -.re-check opt-out.-> OOR
```

## Private safety signals

Web and Android check drafts and displayed text locally. The clients combine matching Vietnamese or English guidance from [the shared corpus](../../tools/safety/guidance.json). To update it, run `python tools/safety/sync_guidance.py` from the repository root and verify with `--check`.

After a send or edit commits, the server checks eligible text on a bounded, best-effort queue. A full queue drops work. Dry runs write no signal. `SafetyRagService` ranks matching examples with local lexical embeddings. The advice comes from approved text, with no external model call. Generic built-in scam, credential or identity keywords alone do not qualify. Combined evidence, a validated card pattern or a qualifying high or critical rule can trigger a signal. Warnings can miss risks or flag legitimate messages.

The visible Alerts page polls every 60 seconds. Only `ADMIN` sees the latest 50 eligible signals from the past seven days. Each exposes a category and a random reference. The reference cannot open a detail view or reveal a message. This list is independent of legacy filters and pagination. The alert page response carries an explicit `legacyRevealEnabled` flag (`!nexachat.admin.alerts.reference-only`); the console gates the legacy reveal action on that capability, not on whether the signals list is present. `ADMIN` also reads the same eligible signals through `GET /api/v1/admin/safety-signals`: optional `category`, inclusive `from`/`to` instants and `page`/`size` (negative page clamps to 0; `size<1` defaults to 25, max 100), newest first, returning `{items, page, size, total, hasMore}` with `items` limited to `{reference, category, createdAt, expiresAt}` (`expiresAt = createdAt + 7 days`), `no-store`. Invalid category or malformed timestamp is `400 VALIDATION_FAILED`; non-ADMIN staff get `403 NOT_ADMIN` and it is not audited.

## Public content safety signals (V81)

Plaintext public post and comment bodies are also scanned after create/edit commits. Blank or image-only posts enqueue nothing. The `FeedService` write publishes an in-process `ContentSafetyEvent`; an `AFTER_COMMIT` listener offers it to a bounded best-effort `ContentSafetyScanQueue` (drops are counted under backpressure; one scheduled drain batch per tick). The service respects `nexachat.admin.alerts.enabled` and `dry-run` at drain time, so either flag suppresses writes/removals without touching stored rows.

Scanning uses the same `SensitiveMessageScanner` rules as message safety and the local `SafetyRagService.assess(content, true)` warning ranker. Category selection matches reference-only message policy: a qualifying non-generic HIGH/CRITICAL rule (custom rules, CARD detector, or non-generic category) wins, otherwise a high RAG warning category; no category means no signal. One row per public source is upserted into `content_safety_signals` only when the live `public_posts`/`public_comments` row still exists with the exact scanned body and is not deleted or hidden. No public content is stored in the signals table.

Only `ADMIN` receives `contentSignals` on `GET /api/v1/admin/alerts`: latest 50 signals from the past 7 days whose source is still visible (a comment also requires its parent post visible), joined to the author display name and a whitespace-collapsed ≤140-character public snippet. `MODERATOR` receives an empty list. Author delete and staff hide remove the source's signal immediately (and a hidden/deleted post removes its comments' signals); hidden/deleted sources are excluded by the alert read predicate even if a row survives a race. Staff unhide that actually restores a live nonblank post or comment publishes the same `ContentSafetyEvent` inside the transaction, so the after-commit listener re-enqueues that source for a best-effort rescan and a signal removed at hide time can be recreated; an unhide that changes nothing (already visible) writes no audit row or scan, and a blank/image-only post is audited but enqueues no scan. `ADMIN`/`MODERATOR` can also queue a manual rescan with `POST /api/v1/admin/content-safety/rescan` (`{targetType: POST|COMMENT|MESSAGE, targetId, reason}`; `NOTE` unsupported): the live role is re-checked under lock, each actor has a durable 30/min quota, accepted requests queue `ContentSafetyScanQueue` (post/comment) or `AlertScanQueue` with `rescan=true` (message) and are audited as `CONTENT_SAFETY_RESCAN`; ineligible, hidden, deleted, blank, E2EE/opted-out or scanning-disabled targets return `400 VALIDATION_FAILED`, missing targets `404` (`POST_NOT_FOUND`/`COMMENT_NOT_FOUND`/`MESSAGE_NOT_FOUND`), a full queue `429 RATE_LIMITED`. Rows older than seven days are purged by the repository cleanup. Scans are best-effort and local-only: they can drop under load, miss scams, flag legitimate text, and never inspect images, videos or E2EE message bodies. Each content signal exposes an **Open author** link to `/users?userId=<userId>` and an audited **Hide post/Hide comment** action (required reason, existing feed hide endpoints). The overview KPIs surface `openSafetyReports`, `openFeedReports`, `overdueReports`, `activeContentSignals` (≤7-day signals whose live source is visible) and `activeSafetySignals` (eligible ≤7-day message signals matching the current edit).

## Trust boundaries

- **Authorization** — every `/api/v1/admin/**` route requires an authenticated staff principal (`ADMIN`, `MODERATOR`, `AUDITOR` or `SUPPORT`); admin requests bypass the JWT validity cache and read the live account role/status from the database, so demotion or suspension applies immediately on every node. `ADMIN`/`MODERATOR` write gates, `ADMIN`-only destructive/staff-target mutations, and the ADMIN-only read/investigation surfaces (message monitoring, login history, per-account activity, user sessions, alert plaintext reveal, `/e2ee/**`, `/social/settings*`) are enforced in the filter chain and services; self-service MFA, passkey and step-up routes are open to all four staff roles. Ordinary users get the standard 403 envelope.
- **Suspension** — enforced at JWT filter (access tokens), refresh, STOMP connect/per-action, and `MessageService.send`; suspension revokes refresh tokens plus `users.tokens_valid_after` and evicts the validity cache via `AccessTokensRevokedEvent`.
- **Self/peer guards** — staff cannot suspend or demote themselves, cannot act on the last live ADMIN, and moderators cannot touch staff accounts. Suspending any non-deleted staff account is ADMIN-only and requires `X-Admin-Step-Up` for purpose `USER_SUSPEND` on both single-target suspend and a bulk `SUSPEND` batch containing a staff target (missing, expired or mismatched token → `428 STEP_UP_REQUIRED`); suspending plain `USER` accounts needs no step-up.
- **E2EE** — the server skips messages carrying an `encryption` payload. The signal repository also excludes E2EE conversations. Public feed content is plaintext by design and scanned only on its own tables; it never joins message tables.
- **AI opt-out** — the server checks sender opt-out before scanning, writing and listing. Opt-out removes the sender’s signals in that conversation. Reads exclude outdated edits, recalled, suppressed and expired messages.
- **Comment reactions** — V81 drops the six-emoji comment-reaction check so post and comment reactions share `ReactionEmoji.normalize` (trimmed, NFC, 1–16 code points).
- **Alert reveal** — `nexachat.admin.alerts.reference-only` defaults to true. The alert API refuses content reveal even for historical alerts. Existing redacted snippets may remain in the legacy queue. The list response sets `legacyRevealEnabled=false` in this mode so the console hides the reveal action. Disabling this setting restores the legacy scan and audited reveal workflow (`legacyRevealEnabled=true`) and changes the privacy contract. The controller applies the staff gate and `AlertService.reveal` enforces the live `ADMIN` role/suspension/deletion check before any content query; a `MODERATOR` (or stale admin) receives `403 NOT_ADMIN` and the refusal is audited as `ALERT_REVEAL`. The console also hides the reveal control from moderators.
- **User sessions** — `POST /api/v1/admin/users/{userId}/sessions` and `POST .../sessions/{sessionId}/revoke` are ADMIN-only, purpose-bound, rate-limited (30 list / 10 revoke per minute per actor) and audited (`USER_SESSIONS_VIEW`, `USER_SESSION_REVOKE`). Responses carry `Cache-Control: no-store` and only public refresh-token metadata (`id`, `deviceLabel`, timestamps); token hashes and replay material never leave the database. Revoking one session follows any rotated `replaced_by` lineage to the live refresh-token tip, marks it dead and stamps the owner's access-token cutoff for immediate effect; other devices refresh their access token transparently.
- **Moderation notices (V96)** — `GET /api/v1/admin/users/{userId}/notices` is staff-visible (both roles issue warnings), `no-store`, bounded (default 25, max 100), accepts `lang=en|vi`, and includes read state; soft-deleted accounts remain readable for accountability. Notices expose `category` (`LEGACY`, `ACCOUNT` or `MESSAGE`) and `custom`; structured rows render neutral EN/VI templates unless an operator-authored `user_message` (1–500 chars after trim, no NUL) exists, while legacy rows always return their stored body verbatim. Structured V96 warnings keep the internal warning reason audit-only, never in the notice body; V96 preserves all pre-existing rows as `LEGACY` without automatic backfill or redaction, so legacy bodies may still contain the historical reason text. Warnings accept optional `category` (default `MESSAGE` when bound to an `alertId`, else `ACCOUNT`) and `message`; bulk `WARN` accepts the same fields and rejects them for other bulk actions. Language precedence for reads is explicit `?lang=` > `Accept-Language` (first supported `en`/`vi` tag with quality > 0) > account `translate_target_lang` > English.
- **Push-notification devices** — `POST /api/v1/admin/users/{userId}/devices` lists up to 100 registrations (`id, platform, deviceLabel, createdAt, updatedAt, lastUsedAt`; most recently used first) and `POST .../devices/{deviceId}/revoke` removes one registration owned by the target account. Both are ADMIN-only with a live role re-check, purpose-bound (`FRAUD`, `IMPERSONATION`, `HARASSMENT`, `SECURITY`), durable rate-limited (30 list / 10 revoke per minute per actor), and `no-store`. FCM registration tokens are never selected, returned or accepted. Audit rows are `USER_DEVICES_VIEW` (empty detail, reason = purpose) and `USER_DEVICE_REVOKE` (`deviceId`, `platform`, `purpose`, reason in audit); revoke requires a 1–500 character reason without NUL, returns `USER_NOT_FOUND` for an unknown/deleted target and `NOT_FOUND` for an unknown or foreign device.
- **Bot governance (V101)** — every `/api/v1/admin/bots/**` route requires a live `ADMIN` under lock (`FOR SHARE` actor check) and responses are `no-store`; only `ADMIN` passes (other staff get `403 NOT_ADMIN`, ordinary users/guests are rejected earlier). `GET` list supports `q`, `kind`, `status`, `delivery`, `page`, `size` (default 25, max 100) with invalid filters returning `400 VALIDATION_FAILED`. `disable`/`enable`/`revoke-credentials` require `X-Admin-Step-Up` purpose `BOT_GOVERNANCE` (missing/expired/mismatched token → `428 STEP_UP_REQUIRED`). Disable and credential revocation bump delivery generations, fence poll/claim leases via `BotTokenService.fenceDeliveryLeases`, and mark all pending `READY`/`CLAIMED` updates `DROPPED` in the same transaction; enable bumps generations and fences leases but does not force-enable an owner-paused bot without a block. Owner `PATCH /api/v1/bots/me/{id}` with `enabled=true` fails `403 BOT_UNAVAILABLE` while an administrative block is present. Disable/revoke/enable are idempotent when already in the target state (no duplicate audit row). Audit detail stores username, owner id, pending-dropped count and (for revocation) the new credential generation only.
- **Audit** — successful mutations record inside the same transaction, so a failed audit write rolls the action back with it; denied attempts record via `REQUIRES_NEW`; DB triggers make the table append-only. Rule create/update rows store the effective definition (`name`, `category`, `severity`, `patternType`, `pattern`, `locale`, `description`, `enabled`) in `detail`; bulk dismiss stores the comma-joined alert id list in `target_id`. Serialization failure of `detail` fails closed instead of storing `{}`. `GET /api/v1/admin/audit/export` requires an active ADMIN (controller guard plus live DB role check), rate-limited 10/min per actor, `no-store`, bounded to 5000 newest rows, records `AUDIT_EXPORT` (`target_type=AUDIT`, detail = filters + `rowCount`, IP from the admin client-IP resolver) in the same transaction, and neutralizes spreadsheet formula triggers including after leading whitespace; the export row is excluded from the CSV rows it records.

## Staff MFA, step-up and passkeys (V90/V94)

- **Roles** — `ADMIN`, `MODERATOR`, `AUDITOR` and `SUPPORT` may all read their own MFA status, enroll/list/revoke their own TOTP or passkeys, and obtain step-up tokens. Destructive console actions keep their existing role and `X-Admin-Step-Up` requirements.
- **TOTP and recovery codes** — unchanged: setup returns the secret once, confirmation returns ten single-use recovery codes, disable requires the current password plus a TOTP/recovery code, and secrets are AES-GCM encrypted at rest (`AdminMfaCrypto`). `GET/POST /api/v1/admin/mfa/status` is additive: `{enrolled, confirmed, recoveryCodesRemaining, passkeyCount}`; `enrolled`/`confirmed` still describe TOTP only.
- **Passkey enrollment (V94)** — `POST /api/v1/admin/mfa/passkeys/registration/options` returns WebAuthn creation options (`ES256` and `RS256`, `attestation:"none"`, `residentKey:"preferred"`, `userVerification:"required"`) and stores a five-minute single-use `REGISTER` challenge bound to the actor and access-token session (`jti:` or `iat:`). `POST .../registration/verify` consumes the challenge atomically in its own transaction, then verifies `clientDataJSON` (`webauthn.create`, challenge, exact origin in `nexachat.admin.allowed-origins`, `crossOrigin != true`), the CBOR attestation object (`fmt="none"`, empty `attStmt` only), authenticator data (RP ID hash, UP+UV+AT flags, credential id, raw COSE key) and an ES256 (P-256) or RS256 (2048–4096-bit) public key. Only the raw COSE key, credential id (base64url unique), counter, transports, optional AAGUID/label and timestamps are stored; audit `MFA_PASSKEY_REGISTERED` carries no public key or challenge bytes. Duplicate active credential ids return `409 CONFLICT`.
- **Passkey management** — `GET /api/v1/admin/mfa/passkeys` returns only safe metadata for the caller's active passkeys. `DELETE /api/v1/admin/mfa/passkeys/{id}` requires the current account password (a stolen session alone cannot remove a factor), soft-revokes the row (`revoked_at`, `revoked_by`) and audits `MFA_PASSKEY_REVOKED`; unknown or foreign ids return `404 NOT_FOUND`. A fresh registration ceremony for the same revoked credential id owned by the same actor re-activates the row.
- **Passkey step-up** — `POST /api/v1/admin/step-up/passkey/options` returns assertion options (`allowCredentials` of active passkeys, `userVerification:"required"`) with a five-minute `STEP_UP` challenge bound to actor + step-up purpose + session; staff without an active passkey receive `409 MFA_NOT_ENROLLED`. `POST /api/v1/admin/step-up/passkey/verify` verifies `webauthn.get`, origin, RP ID hash, UP+UV flags, the stored COSE key signature (ES256 accepts ASN.1 DER and raw 64-byte `r||s`; RS256 uses PKCS#1 v1.5) and the signature counter (when either stored or presented counter is non-zero the new value must strictly increase; `0 → 0` is allowed for authenticators without counters). On success it updates `sign_count`/`last_used_at` and issues the same opaque single-use five-minute `X-Admin-Step-Up` token as the password path (`method:"passkey"`, `mfaRequired:true`), stored hashed and bound to actor + purpose + access-token version + session; failures audit `STEP_UP_FAILED` with a short reason and answer `400 MFA_CODE_INVALID`.
- **Why passkey step-up needs no password** — the caller already holds a short-lived authenticated staff JWT, and a WebAuthn assertion with UP+UV proves possession of an enrolled authenticator plus biometric/PIN verification bound to the configured RP ID and admin origin. That is at least as strong as a fresh second factor and does not replay a password. The password path is unchanged: when TOTP is confirmed it still requires a TOTP or recovery code; a passkey-only staff member (no confirmed TOTP) may use either the passkey path or the password-only path.
- **Configuration** — origin validation uses `nexachat.admin.allowed-origins` (`NEXACHAT_ADMIN_ALLOWED_ORIGINS`); the admin console origin must be listed or every ceremony fails with `invalid-origin`. `nexachat.admin.passkey.rp-id` (`NEXACHAT_ADMIN_PASSKEY_RP_ID`) defaults to the host of the first allowed origin, falling back to `nexachat.io.vn`; `rp-name` (`NEXACHAT_ADMIN_PASSKEY_RP_NAME`, default `NexaChat Admin`) and `timeout-ms` (`NEXACHAT_ADMIN_PASSKEY_TIMEOUT_MS`, default 300000, clamped 10s–10min) are optional. For a separate admin console host (for example `admin.nexachat.io.vn` calling an API on another host) set `rp-id` explicitly to a registrable suffix of the console origin (for example `nexachat.io.vn`).
- **Rate limiting and audit** — registration options/verify and revoke consume the durable `admin:passkey:<actor>` budget (30 per 5 minutes); step-up options/verify share `admin:step-up:<actor>` (60 per 5 minutes). Failure audits use `MFA_PASSKEY_REGISTER` / `MFA_PASSKEY_REVOKE` (`detail.outcome`) and `STEP_UP_FAILED` (`detail.reason`), never containing passwords, challenges, public keys or signatures.
- **Admin-web UI** - the Security page lists enrolled passkeys with safe metadata, enrolls via browser WebAuthn, removes with password confirmation, and shows TOTP/passkey status; the step-up prompt offers "Use passkey" when the browser supports WebAuthn and the account has an enrolled passkey, keeping password + TOTP/recovery as the default fallback.
- **Limits** - attestation statements are deliberately not verified (`fmt="none"` only); passkeys are a step-up/MFA factor, not a passwordless login method; live browser/Windows Hello/Android verification is not proven by JVM or admin-web unit tests (tests mock WebAuthn and use generated EC P-256 and RSA keys/constructed payloads).

## Ops runtime settings, status and retention inspection

- **Alert pipeline** — `GET|PUT|DELETE /api/v1/admin/ops/alert-pipeline` are ADMIN-only (including `GET`) with a live active-admin check on writes and `no-store`. `GET` returns effective `{enabled, dryRun, referenceOnly, revision, source, overrides{enabled, dryRun, referenceOnly}, defaults{enabled, dryRun, referenceOnly}, updatedBy, updatedAt}` (`source:"runtime"` with revision ≥ 1, or `"defaults"` with revision 0, null overrides and null provenance). `PUT` body `{enabled, dryRun, referenceOnly, expectedRevision, reason}` (all required, `expectedRevision >= 0`, reason 1–500 chars): `expectedRevision=0` inserts revision 1, a positive value updates only at that revision; success audits `ADMIN_OPS_ALERT_PIPELINE_UPDATE` with before/after flags and new revision, hot-applies immediately locally and within ~2 s on other instances, while stale revisions return `409 ADMIN_OPS_SETTINGS_CONFLICT` and audit a conflict attempt (`outcome:"conflict"`). `DELETE` body `{expectedRevision, reason}` deletes the override so every instance inherits `AdminProperties`: stale revision → `409 ADMIN_OPS_SETTINGS_CONFLICT` plus attempt audit; absent override (`revision` already 0) is an idempotent 200 defaults view with no new audit row; a real delete audits `ADMIN_OPS_ALERT_PIPELINE_RESET` (before flags/revision, `afterSource:"defaults"`, `newRevision:0`). If the DB read fails, the hot path keeps the last known value (or `AdminProperties` defaults before any read) rather than re-enabling a disabled pipeline.
- **Release expectation** — `GET /api/v1/admin/ops/release-expectation` is staff-readable; `PUT`/`DELETE` are ADMIN-only with a live check and `no-store`. View `{sha, version, tag, revision, source, updatedBy, updatedAt}`; with no stored override it derives from this instance's own release (`source:"own_instance"`, revision 0, `tag:null`). `PUT` accepts `{sha?, version?, tag?, expectedRevision, reason}`: at least one of `sha` (7–64 hex, normalized lowercase), `version` or `tag` (1–64 chars of letters, digits, `. _ + -`) is required; stale revision → `409 ADMIN_OPS_SETTINGS_CONFLICT` plus attempt audit; success audits `ADMIN_OPS_RELEASE_EXPECTATION_UPDATE`. `DELETE` body `{expectedRevision, reason}` restores own-instance comparison: stale revision conflicts with an attempt audit, absent override is an idempotent 200 no-op with no audit row, and a real delete audits `ADMIN_OPS_RELEASE_EXPECTATION_RESET`.
- **Effective flags, status and health** — `/api/v1/admin/system/health` `alertQueue.enabled`/`dryRun` and `/api/v1/admin/overview` `kpis.queue.enabled`/`dryRun` report the effective runtime alert-pipeline settings (DB override with env fallback). `contentSafetyQueue.enabled`/`dryRun` in both payloads still mirror `AdminProperties` only because `ContentSafetyScanQueue` does not read the runtime override. `GET /api/v1/admin/ops/status` (staff, `no-store`) adds `contentSafetyQueue{depth, dropped, scanned, signalsChanged, failures, enabled, dryRun}` and four queue drift flags: `alert_queue_dropped`, `alert_queue_failures`, `content_safety_queue_dropped`, `content_safety_queue_failures`, alongside the release/peer/TLS/backup/alert/flyway/database flags (`healthy` is true only when `driftFlags` is empty).
- **Retention inspection** — `GET /api/v1/admin/retention/preview` (ADMIN-only live check, `no-store`, 30/min per actor, audited `RETENTION_PREVIEW`) counts eligible rows with existing retention predicates without deleting. `GET /api/v1/admin/retention/status?purpose=` (ADMIN-only live check, `no-store`, 60/min per actor, audited `RETENTION_STATUS_VIEW`) returns read-only configuration plus per-job counters `{generatedAt, enabled, dryRun, batchSize, intervalMs, statementTimeoutMs, transactionTimeoutSeconds, totalJobs, enabledJobs, metricsScope, jobs[{job, table, enabled, parameters, runs, dryRuns, failures, rowsDeleted, rowsObserved, filesDeleted, errors}]}`. Counters are process-local since process start (not cluster-wide), are not reset per read, and run counts include `RETENTION_PREVIEW` dry-run observations, as stated in `metricsScope`; neither route executes a job predicate or deletes rows.

## Frontend

`admin-web/` — Vite + React + TypeScript, hand-written CSS (Tonal Plum tokens, seed `#733F68`), light/dark themes, EN/VI strings, session tokens in `sessionStorage` with single-flight refresh on 401. React's default escaping renders all user-controlled content (snippets, names, patterns) as text. The committed production bundle lives in `site/admin/`. Rebuild it from `admin-web/` with `npm ci` and `bash scripts/build-site-bundle.sh`. The admin-only `/bots` page registers in the shared navigation, command palette (`bot:<uuid>` and bare UUID candidates), and URL state (`q`, `kind`, `status`, `delivery`, `page`, `bot`), with a 30-second visible-tab refresh, detail drawer, localized confirm dialogs and automatic `BOT_GOVERNANCE` step-up prompts.

## Schema

V94 adds `admin_webauthn_credentials` (soft-revocable staff passkeys with unique base64url credential id, raw COSE public key, signature counter, transports, optional AAGUID/label and partial active-user index) and `admin_webauthn_challenges` (`REGISTER`/`STEP_UP` single-use challenges bound to actor + step-up purpose + session binding with expiry cleanup indexes). V90 adds the staff role check (`ADMIN`/`MODERATOR`/`AUDITOR`/`SUPPORT`), `admin_mfa_credentials`, `admin_mfa_recovery_codes` and `admin_step_up_tokens`. V88 adds report resolution provenance (`resolved_by`, `resolved_at`, `resolution_reason`, `resolution_revision`, `updated_at`) and `report_events` (per-report timeline/staff notes, indexed `(report_id, id)`), plus `account_notes.hidden_by`/`hidden_reason` for note hide attribution. V86 adds `rag_backfill_state` (persisted RAG backfill checkpoints); V87 scopes the partial `messages(edited_at DESC, id DESC)` index to eligible non-deleted message types. V85 adds investigation indexes: `messages (sender_id, seq DESC)` (partial on non-SYSTEM rows), `messages (sender_id, created_at DESC, id DESC)`, `reports (target_type, status, created_at DESC, id DESC)`, `reports (target_type, target_id, created_at DESC, id DESC)`, `users (LOWER(display_name) text_pattern_ops)`, `users (last_seen_at) WHERE deleted_at IS NULL`, and `conversation_members (user_id, archived, pinned DESC)`.

V69 adds `safety_signals`. An internal message key and edit timestamp allow deduplication and stale revision checks. Retries cannot extend visibility. The table stores no message text. An hourly cleanup removes signals aged seven days or more.

V81 adds `content_safety_signals` (`reference` UUID primary key generated by the application, `source_type` POST/COMMENT, `source_id`, `user_id` FK cascading on user deletion, `category` up to 40 chars, `created_at`, unique `(source_type, source_id)`, and recent/user indexes). It stores no content; reads join the live public source for snippets and visibility. It also replaces the fixed six-emoji check on `public_comment_reactions.emoji` with a 1–16 character length check.

V101 adds `bots.admin_disabled_at`, `bots.admin_disabled_by` (FK `users(id)`) and `bots.admin_disabled_reason` (`VARCHAR(500)`) with an all-or-none check constraint and a partial index on blocked bots. This keeps administrative quarantine separate from the owner-controlled `enabled` flag; owner `PATCH /api/v1/bots/me/{id}` with `enabled=true` returns `403 BOT_UNAVAILABLE` while blocked. `AdminBotService` drops the owner's pending bot updates under the bot row lock and stores only safe delivery metadata (no token hashes, secrets, query strings or message content).

V96 adds `user_notices.category` (`VARCHAR(16)`, default `LEGACY`, check in `LEGACY`/`ACCOUNT`/`MESSAGE`) and optional `user_message` (`VARCHAR(500)`, nonblank when present, forbidden on `LEGACY` rows so legacy stored bodies stay verbatim; existing rows become `LEGACY` and are not backfilled or redacted).

V36 introduced `users.role`, `users.suspended_at`, `users.suspended_reason`, `users.suspended_by` + `admin_audit_log` (immutable triggers), `alert_rules` (a seeded set of built-in rules), `message_alerts`, `alert_notes`, `user_notices`. Retention purge `AlertRetentionPurge` is opt-in (`nexachat.admin.alerts.retention.enabled`) and supports dry-run.

## Investigation helpers in the user drawer

The Users drawer keeps a consistent investigation order: staff-visible moderation
notices, then ADMIN-only login history, active sessions, sent-message metadata,
activity history, and E2EE device keys (active, non-deleted accounts only for
login/session/message/E2EE panels). Soft-deleted accounts keep their notice and
activity history.

- **Active sessions** show the device label, creation time and expiry of active
  refresh tokens after the operator chooses a purpose. "Sign out session" requires
  a reason, ends that session and stamps the access-token cutoff so the device
  loses access immediately; other sessions continue by refreshing normally.
- **Warnings and notices** show each staff warning's body, sender and read state
  so operators can confirm delivery and avoid duplicate warnings.

## Safety report assignment

`GET /api/v1/admin/reports` accepts `assignee=ME|UNASSIGNED|<uuid>`, and
`GET /api/v1/admin/reports/assignees` lists active staff. `PATCH
/api/v1/admin/reports/{reportId}/assignment` takes `{assigneeId, expectedRevision}`
and mirrors the Feed queue: ADMIN may assign any active staff member or release;
MODERATOR may claim an unassigned report or release their own. A closed report or
stale revision returns `409 REPORT_ASSIGNMENT_CONFLICT`; invalid assignees return
`400 VALIDATION_FAILED`; the update and `SAFETY_REPORT_ASSIGN` audit row commit
together. The UI highlights open reports that have been waiting a day or more
(high emphasis from three days).

## Account message monitoring

In Users, select an account, choose the reason for the investigation and start monitoring.
Only an active ADMIN can inspect sent-message metadata. The latest 25 rows refresh every
10 seconds while visible. Older pages use a stable sequence cursor and pause polling.
The timeline excludes system events. It never includes message bodies, file URLs or keys.

A separate single-message request checks the live administrator role and the selected sender.
The administrator enters a specific reason each time. Do not put message content or personal
details in the reason because staff can read the audit log. Opening a body requires a successful
audit write. The audit does not copy message bodies.

| Audit action | What it records |
| --- | --- |
| `MESSAGE_TIMELINE` | A metadata page read for the selected sender, including automatic refreshes. |
| `MESSAGE_REVEAL` | A successful reveal or a refusal at the eligibility or reveal quota check. Inspect `detail.denied` to distinguish refusals. |
| `MESSAGE_TIMELINE_DENIED`, `MESSAGE_REVEAL_DENIED` | An authenticated request rejected earlier, such as an ordinary user's request or a reveal with no reason. The detail includes the HTTP status, selected `userId` and a denial category. The submitted body and free-form reason are discarded. |

The server limits each actor to 30 list requests per minute per instance and
`nexachat.admin.reveal.per-minute` single-message requests (default 10).
The two early denial actions share a separate allowance of 30 records per
actor per minute per instance. Additional attempts stay blocked but can be
absent from the log. Anonymous requests have no authenticated actor and
produce no account-linked entry.

The IP belongs to the requesting administrator or other caller. The monitor
uses `ClientIpResolver.loginClientIp` and leaves the IP empty if a trusted
proxy cannot identify the caller unambiguously. Check the
[Render proxy configuration](../operations/deploy-render.md#8-client-ip-behind-renders-proxy)
before using an IP to correlate requests.

The viewer excludes encrypted conversations and encrypted rows even after encryption is disabled,
non-text, suppressed, expired and recalled messages, deleted senders, and senders opted out
of analysis in the conversation. The UI hides the text after at most 30 seconds or on backgrounding.
The Alerts reference-only setting continues to govern the alert API. Anonymous safety signals
still cannot be used to fetch a message. Publish the bilingual privacy notice before enabling these routes.

## User activity history

`GET /api/v1/admin/users/{userId}/activity` is an ADMIN-only investigation timeline across
an account's public posts and comments, message metadata (including encrypted rows),
friend requests, reports filed by or targeting the user, and reference-only safety signals.

- **Authorization** — re-checks the live `ADMIN` role, suspension/deletion state, token cutoff
  and access-token version on every read, mirroring message monitoring. `MODERATOR` gets
  `403 NOT_ADMIN`; ordinary accounts are rejected by the staff filter; anonymous callers get 401.
  The target user must exist (`USER_NOT_FOUND` 404); soft-deleted accounts remain readable.
- **Parameters** — `purpose` is required and must be `FRAUD`, `IMPERSONATION`, `HARASSMENT` or
  `SECURITY`; `kind` optionally filters `ALL`, `POST`, `COMMENT`, `MESSAGE`, `FRIEND_REQUEST`,
  `REPORT` or `SAFETY_SIGNAL`; `page` defaults to 0 (negative clamps to 0); `size` defaults to
  25 and clamps to 1–50. Invalid purpose/kind returns `400 VALIDATION_FAILED`.
- **Privacy** — message items never include body, preview, attachment or key material; `text`
  is always null and encrypted/E2EE rows appear as `ENCRYPTED`, available plaintext as
  `AVAILABLE`, non-text/suppressed/opted-out as `PROTECTED`, expired as `EXPIRED`, recalled as
  `REMOVED`. Message signals are reference-only (`{reference, category, sourceType, sourceId,
  conversationId}`), never content. Public content signals include only the visible public
  post/comment snippet with `ACTIVE`/`HIDDEN`/`DELETED`/`STALE` state.
- **Response** — `{items, page, size, total}` with `Cache-Control: no-store`, newest-first by
  `createdAt` then kind/id. Each item is `{id, kind, createdAt, state, text, meta}`. Full per-kind
  fields are in [the API contract](api-contract.md#user-activity-history).
- **Limits and audit** — 30 reads per minute per actor. Every successful read appends one
  `USER_ACTIVITY_VIEW` audit row (`target_type=USER`, `target_id={userId}`, `reason={purpose}`,
  detail `{page, kind}` only, no content). Invalid, denied and rate-limited requests are not
  audited as views.

Staff unhide of a hidden post or comment writes `FEED_POST_UNHIDE` / `FEED_COMMENT_UNHIDE` and, when a live nonblank body is restored, publishes a `ContentSafetyEvent` inside the transaction so the after-commit listener re-enqueues that source for a best-effort content-safety rescan (a signal removed at hide time can be recreated); a restored live post also re-enqueues up to its newest 200 live nonblank comments (hidden, deleted, and blank comments are skipped). An unhide that changes nothing (already visible) writes no audit row or scan; a restored blank/image-only post is audited but enqueues no scan. Signal retention is seven days for the alert list; activity history shows surviving signal rows with their freshness/visibility state until cleanup.
