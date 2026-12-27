# Changelog

All notable changes to NexaChat are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/); releases use
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [1.2.128] - 2026-12-27

- **Web Social Shorts UI fix & infinite-scroll auto-load**:
  - **Shorts CSS syntax & cascade fix (`site/social/styles/shorts.css`)**: removed the dangling comma before `@media (pointer: coarse)` introduced in `90261badfb8e` that discarded `.shorts-actions .button` base styles; neutralized `.button-secondary` / `:root[data-theme="dark"] .button-secondary` overrides inside `#shorts-dialog` so right-rail buttons have zero outer rectangular outline boxes, prev/next chevrons stay crisp and legible in both Light and Dark mode (including disabled `↑`), and multi-word labels (`Bật tiếng`, `Chia sẻ`, `Bài đăng gốc`) fit cleanly in an `80px` rail.
  - **Automatic infinite scroll (`social-app.js`, `feed/author-dialog.js`, `clip-comments.js`, `styles/feed.css`)**: added `IntersectionObserver`-backed auto-loading on the main Social Feed (`320px` rootMargin), author profile posts/shorts/connections (`200px`), and Shorts comments drawer (`160px`). Failed auto-loads pause cleanly so users can retry manually via the button without request loops; keyboard focus behavior and accessibility remain intact.

## [1.2.127] - 2026-12-26

- **Native Web Push (`V108`), 6-language moderation notices on Web/Desktop, Desktop SHA-256 update verifier, 3-shard CI & ops tooling**:
  - **Web Push (RFC 8291 `aes128gcm` + RFC 8292 VAPID, `V108`)**: added pure Java 21 JDK implementation (`WebPushCrypto`, `WebPushEndpointValidator` with strict browser push host allowlist, `WebPushService`, `WebPushController`, `JdkHttpWebPushGateway`, `V108__web_push_subscriptions.sql`). Exposed optional `webPushPublicKey` on `GET /api/social/v1/config` (gracefully omitted when VAPID keys are unset) and dispatched Web Push notifications in `NotificationEventListener` strictly after `NotificationQuietPolicy` quiet-hours/mute filtering. Added `push` event handling in `site/social/sw.js` and automatic `PushManager` subscription sync in `site/social/preferences.js`.
  - **6-Language Moderation Notices on Web & Desktop**: extended `AdminUserNoticeText` to `vi`, `en`, `ja`, `ko`, `zh`, and `es`, updated `UserNoticeController` to prefer `users.preferred_language`, added explicit Vercel proxy rewrites for `/api/social/v1/account/notices` and `/read` (plus `/web-push`), and added a localized **Account notices** button, unread badge, and modal dialog in Web Social / Desktop (`site/social/index.html`, `social-client.js`, `social-app.js`, `i18n/{ja,ko,zh,es}.js`).
  - **Desktop SHA-256 Verified Update Checker (`desktop/updater.js`)**: added pure Node built-in update checker enforcing an HTTPS GitHub host allowlist, fail-closed `.sha256` pairing, streaming `.part` download with cleanup on checksum mismatch, 24h throttled silent startup check for packaged builds, and 6-language menu/tray/dialog copy (`desktop/menu-labels.js`, `desktop/main.js`, `desktop/preload.js`).
  - **CI 3-Shard Parallelism & Ops Tooling**: split `.github/workflows/ci.yml` `server-test` into `server-unit` + 3 parallel `server-it` matrix shards + `server-test` aggregate gate. Added optional `OPS_ALERT_WEBHOOK_URL` webhook delivery (failure & recovery) to `.github/workflows/keep-warm.yml`. Added read-only `tools/ops/vm-health-audit.sh` (with `--self-test`). Updated `docs/architecture/api-contract.md`, `docs/architecture/architecture.md`, `docs/operations/production-runbook.md`, `docs/quality/known-limitations.md`, `README.md`, `README.vi.md`, and `CONTRIBUTING.md`.

## [1.2.126] - 2026-12-26

- **Quiet hours, quick push mute, RFC 8058 1-click unsubscribe, 6-language localized emails & production DB/pool tuning (`V107`)**:
  - **Database & Pool Tuning (`V107__notification_controls_locale_and_indexes.sql`, `application-prod.yml`)**: added `users` columns `quiet_hours_enabled`, `quiet_hours_start_minute`, `quiet_hours_end_minute`, `quiet_hours_timezone`, `push_muted_until`, and `preferred_language` with check constraints (`0..1439`). Added four additive partial indexes targeting slow queries observed in production (`idx_refresh_tokens_replay_scrub`, `idx_users_email_notifications_opt_in`, `idx_bots_external_active_webhook`, `idx_users_active_human_phone`). Lowered Hikari `keepalive-time` from `300000` to `120000` ms to prevent idle Postgres socket drops.
  - **Server Push Silencing (`NotificationQuietPolicy`)**: enforced quiet hours (including overnight windows and timezone handling) and quick push mute across `NEW_MESSAGE`, `SOCIAL_ACTIVITY`, and `STREAK_REMINDER` pushes while keeping calls and group-removal safety notices deliverable.
  - **RFC 8058 1-Click Unsubscribe & 6-Language Emails**: added stateless HMAC-SHA256 `EmailUnsubscribeTokenService` and public `GET/POST /api/v1/mail/unsubscribe` (`GET` never mutates; `POST` disables non-essential email notifications idempotently; `Cache-Control: no-store`, `Referrer-Policy: no-referrer`). Attached `List-Unsubscribe` + `List-Unsubscribe-Post: List-Unsubscribe=One-Click` headers in `ResendMailSender` and `SmtpMailSender` for welcome and announcement mail only (never OTP). Added single-language chrome in `vi`, `en`, `ja`, `ko`, `zh-CN`, and `es` to `AnnouncementMailContent` (preserving bilingual VI+EN fallback when unset) and localized unsubscribe footers to `WelcomeMailContent` and `AnnouncementMailContent`.
  - **Web Social & Android (6 languages)**: added Quiet hours toggle + schedule picker, Quick mute (`Off` / `1h` / `8h` / `24h`), and automatic `preferredLanguage` sync when switching languages on both Web Social and Android (`fragment_profile.xml`, `ProfileFragment`, `LanguageSettingsFragment`, `StreakSettingsViewModel`, `SettingsRepository`, `preferences.js`, `social-client.js`, `social-app.js`).

## [1.2.125] - 2026-12-26

- **Opt-in email notifications (OFF by default for all users, `V106`)**:
  - **Database & Server (`V106__user_email_notifications_opt_in.sql`)**: added `users.email_notifications_enabled BOOLEAN NOT NULL DEFAULT FALSE` so all existing and new accounts are opted out until explicitly enabled. Updated `GET/PATCH /api/v1/users/me/settings` with `emailNotifications`, filtered `findActiveVerifiedEmailRecipients()` and `countActiveVerifiedEmailRecipients()` to require `emailNotificationsEnabled = true`, and gated `GoogleWelcomeEmailListener` on the same opt-in flag. User-initiated security/OTP emails (verification, signup, recovery) always send.
  - **Android (6 languages)**: added an **Email notifications** switch right under Social activity notifications in Profile/Settings (`fragment_profile.xml`, `ProfileFragment`, `StreakSettingsViewModel`, `SettingsRepository`, `UserSettingsDto`, `UpdateUserSettingsRequest`) with strings across `en`, `vi`, `ja`, `ko`, `zh-rCN`, and `es`.
  - **Web Social (6 languages)**: added an **Email notifications** toggle inside *Privacy and notifications* (`site/social/index.html`, `preferences.js`, `social-client.js`, and lazy locale bundles `ja`/`ko`/`zh`/`es`) with unit and browser test coverage.
  - **Admin Console (6 languages)**: updated email broadcast copy and recipient count labels across all 6 locales to clearly reflect opted-in recipients only, and rebuilt `site/admin/`.

## [1.2.124] - 2026-12-26

- **Android design QA consolidation (`fix/design-androidqafix-261225`)**:
  - Aligned the 8 group sender-name colors with the avatar palette (`sender_indigo`..`sender_purple`, referencing `@color/avatar_*_on` / `@color/avatar_*_on_dark`) and updated `MessageBubbleSenderPaletteTest`, `ContrastUnitTest`, and `design-v2-contrast-pairs.json`.
  - Refined outgoing group receipt metadata styling (`bubbleMetaStatusRow`, `metaLabelAlpha`, `maxLines="3"`, `ellipsize="end"`, `@dimen/space_xxs` top spacing) and kept `item_bot.xml` padding refinements from `main`.
  - Standardized the skeleton avatar placeholder to `@dimen/avatar_sm` (`40dp` oval) using `bg_skeleton_avatar`, and added `AppPaletteSwatchTest` and `QuietConfidenceDesignContractTest` coverage alongside all existing `FinalPolishLayoutContractTest` and `QuietConfidenceRound2ContractTest` checks.
- **Android defensive lifecycle guard**:
  - Added `!isHidden()` to `ShortVideoFragment.canResumePlaybackInPlace()` with contract test coverage in `ShortVideoResumeInPlaceContractTest` so hidden fragments never resume playback off-screen if hosted in show/hide containers.
- **Admin Web 6-language polish**:
  - Updated `'lang.loadFailed'` across all 6 locales (`en`, `vi`, `ja`, `ko`, `zh`, `es`) and `tests/e2e/i18n-lazy.spec.ts` to use a language-neutral fallback error message instead of naming Vietnamese, and rebuilt `site/admin/`.

## [1.2.123] - 2026-12-26

- **6-language localization (`vi`, `en`, `ja`, `ko`, `zh`/`zh-CN`, `es`)**:
  - **Android**: added `ja`, `ko`, `zh-rCN`, and `es` string resources (24 XML files per locale), updated `LanguageOption`, `LanguageLabels`, `LanguageSettingsFragment`, and `locales_config.xml`, extended `check-android-strings.py` for CJK plural forms, reordered positional placeholders, and Spanish cognates, and narrowed `InterFontSubsetContractTest` to exclude only CJK system-fallback Unicode blocks while keeping Latin/Vietnamese/Spanish/UI symbol coverage enforced.
  - **Web Social (`site/social/`)**: added lazy-loaded `i18n/registry.js` and 4 locale bundles (`ja.js` `83.1 KiB`, `ko.js` `75.8 KiB`, `es.js` `70.4 KiB`, `zh.js` `62.4 KiB`, 22 namespaces / 1,341 string keys each), wired `resolveCopy` across all dictionary modules, added language switcher buttons and `modulepreload` for `i18n/registry.js`, and added `tools/site-tests/social-i18n.test.mjs`.
  - **Admin Web (`admin-web/` → `site/admin/`)**: generalized the lazy locale loader for `vi`, `ja`, `ko`, `zh`, and `es` with full key/placeholder parity across all 1,518 keys (`index-DEmWnIhv.js` reduced to `152.4 KiB`, down 67.3% from `466.0 KiB` in `v1.2.121`; lazy locale chunks `zh` `69.3 KiB`, `es` `77.7 KiB`, `ko` `78.9 KiB`, `vi` `83.2 KiB`, `ja` `85.4 KiB`).
  - **Desktop**: expanded `preferences.js`, `menu-labels.js`, `offline.js`, `offline-init.js`, and `google-oauth.js` to support all 6 languages.
  - **Server transactional email**: added `ja`, `ko`, `zh`, and `es` templates for OTP and Welcome emails (`OtpMailContent`, `WelcomeMailContent`) with unit tests.
  - **Public site fallback**: updated `site/lang.js` so `ja`/`ko`/`zh`/`es` values in `localStorage['social.language']` display English on the bilingual public site without overwriting the user's Social preference.
- **10-lane performance, reliability & database cleanup wave**:
  - **Database (`V105__drop_redundant_indexes.sql`)**: dropped 9 redundant btree indexes already covered by wider/unique constraints while keeping covering indexes and `idx_user_device_tokens_token`; updated migration docs and tests to `V1–V105`.
  - **Server ops & scheduling**: isolated `AdminAuditExportJob` onto a dedicated single-thread scheduler with a 2 s poll budget and lower memory footprint (default `16 MiB` / Render `8 MiB`, `25,000` rows, allocation-free UTF-8 byte counting, single String bind); added early-stop eviction in `RateLimitService.evictExpired`; tuned idle poller defaults (audit export `5 s → 30 s`, bot webhook worker `250 ms → 1000 ms`).
  - **Server media & RAG**: reduced media authorization queries, bounded variant rendering, extended immutable cache TTLs, trimmed RAG retrieval cliffs, and consolidated message page sidecar reads.
  - **Web Social & Chat**: fingerprinted Social assets for immutable `/social/v/<hash>/` caching, eliminated signed-in reload CLS, trimmed idle prefetch, slowed live polling, updated chat rows in place, and lazy-loaded chat feature modules.
  - **Android**: gated polling on STOMP, resumed Shorts in place, trimmed startup/chat requests, and subsetted the packaged Inter variable font for Latin + Vietnamese.
  - **CI & ops**: added container layer caching, workflow hardening, log rotation, and JVM/DB alert definitions.

## [1.2.122] - 2026-12-26

- **Database hotpath indexes (`V104__runtime_hotpath_indexes.sql`)**:
  - Added partial index `idx_call_records_live_state` on
    `call_records (state)` for `RINGING`/`ACTIVE` startup reconciliation.
  - Added partial indexes `idx_bot_updates_live_head` on
    `bot_updates (bot_id, update_id)` (`READY`/`CLAIMED`) and
    `idx_bot_dispatch_config_webhook_active` on `bot_dispatch_config (bot_id)`
    to speed up `BotDeliveryRepository.captureDueWebhookHeads`.
- **Production server runtime & build identity**:
  - Added env-overridable Tomcat thread-pool bounds to `application-prod.yml`
    (`max=64`, `min-spare=4`, `accept-count=100`, `max-connections=1024`;
    Render profile keeps its smaller `20`/`2` override).
  - Added `server/RELEASE_VERSION` fallback and baked `/app/build-built-at`
    timestamp in `server/Dockerfile` (after AppCDS) so direct Docker builds
    such as Render report accurate `version` and `builtAt` on
    `/api/v1/meta/runtime` (build-args and runtime env vars still override).
    Enforced by `tools/checks/test_dockerfile_build_metadata.py`.
- **Admin Web bundle caching**:
  - Split React (`vendor-react`) and React Router (`vendor-router`) into
    dedicated vendor chunks in `admin-web/vite.config.ts` and rebuilt
    `site/admin/` (entry `index-*.js` reduced from `466.0 KiB` to `233.0 KiB`).
- **Azure VM operations**:
  - Added `tools/ops/prune-azure-images.sh` and documented safe image
    retention cleanup preserving running containers, `nexachat-app:azure-prod`,
    and the latest rollback tag (`KEEP_PRE=1`).

## [1.2.121] - 2026-12-26

- **End-to-end encrypted calls (Call E2EE v1)**:
  - **Server**: added call E2EE handshake signaling and accept-time enforcement,
    re-checking required call E2EE policy when a call is accepted.
  - **Web & Desktop**: added end-to-end encryption for 1-to-1 and group calls,
    hardened group call key timing, and surfaced verification codes.
  - **Android**: added native call E2EE, failed closed for E2EE chats, and
    deferred push-accept handling until the encrypted session is ready.
  - **Docs**: documented Call E2EE v1 protocol, trust model, and limits aligned
    with review hardening.
- **Visual design refresh across all 5 surfaces**:
  - **Android**: refreshed the visual system with neutral porcelain/graphite
    surfaces and refined chat bubbles; extended it to feed, contacts, bots,
    sheets, and calls; resolved design QA items for separate group receipt
    rows, accessible dark chat-color swatches, sender-name hues, skeleton
    avatar ring, and BotFather item padding.
  - **Web Social & Messenger**: refreshed Social and Messenger with the neutral
    design system, unified motion, focus rings, and state feedback, plus QA
    fixes on Social and the download page.
  - **Admin Console**: refreshed console design system and login, fixed audit
    squeeze, overview KPI hierarchy, narrow-desktop tables, and audit IPv6
    wrapping in card mode.
  - **Public site & Desktop offline**: refreshed public site and Desktop
    offline design and updated light/dark hero, auth, and summary showcase
    preview captures.
  - **E2E tests**: aligned design-token contract checks with the refreshed
    neutral palette.
- **Observability & container release identity**:
  - **Container / CI**: `server/Dockerfile` accepts build-time
    `NEXACHAT_BUILD_SHA`, `NEXACHAT_BUILD_VERSION`, and
    `NEXACHAT_BUILD_BUILT_AT` arguments in the final stage (after AppCDS so
    layer caches stay warm); `.github/workflows/ci.yml`'s `publish-container`
    job populates them along with matching OCI image labels so
    `/api/v1/meta/runtime` reports real release identity (overridable at
    runtime). Guarded by `tools/checks/test_dockerfile_build_metadata.py`.
  - **Server realtime telemetry**: `StompSessionRegistry` registers
    `nexachat.ws.sessions.active` and `nexachat.ws.sessions.max` gauges,
    increments `nexachat.ws.sessions.rejected` (`reason=total_limit|per_user_limit`),
    and emits PII-free warning logs on admission rejection. Added
    `nexachat-realtime` alert rules to `tools/observability/prometheus-alerts.yml`.
- **Cross-surface audit, reliability & lint hardening**:
  - **Server**: isolated announcement mail sending, ordered step-up checks,
    locked admin roles, canonicalized idempotency handling, fixed scheduler
    pool usage, and isolated scheduler pool-lock and user-activity rate-limit
    integration tests from background pool traffic and minute boundaries.
  - **Android**: added night accent roles, cleared queued drafts, mirrored call
    theme, handled `LabelEditorDialogFragment` dismissal via `onDismiss()`,
    held `FeedMediaCache` prefetch context via `WeakReference`, gated
    `GroupCallForegroundService` FGS type flags at API 30, retained
    `GroupCallAlertLedger`/`SocialActivityAlertLedger` RxJava `Disposable`s,
    and tightened auth/token cache epoch tests.
  - **Web Social**: unstuck bot loading lanes, drained delta sync cursors,
    fixed notification clicks, and repaired anchor deep links.
  - **Admin Web**: preserved sessions across token refresh, guarded unsaved
    changes (closing quick-Back and typing races), merged Ops conflicts, and
    fixed admin UX bugs.
  - **Docs, Ops & CI**: synced migration history, made the release notification
    webhook retryable, fixed documentation paths/gates, and repaired the
    desktop package test.

## [1.2.120] - 2026-12-25

- **Performance & reliability**:
  - **Server**: merged `AdminOverviewService` `users` and `reports` count
    queries with `COUNT(*) FILTER (...)` (4 fewer SQL round-trips per cache
    miss) and cached `pg_database_size` + `uploadsBytes` totals for 5 minutes.
  - **Android**: added `MANAGE_MODE_PAYLOAD`, `LABELS_PAYLOAD`, and
    `ALIAS_PAYLOAD` partial-bind updates to `PostAdapter` and
    `ConversationListAdapter`, migrated `SlashCommandAdapter` and
    `BotOwnerListAdapter` to `DiffUtil`, and reused a single main-thread
    `Handler` in `VideoThumbnailLoader`.
  - **Web Social**: coalesced chat action-menu scroll/resize repositioning with
    `requestAnimationFrame` and added a `dispose()` lifecycle hook in
    `thread.js`.
  - **Ops & CI**: added subprocess timeouts to `tools/backup/backup.py` and
    `restore.py`, explicit `timeout-minutes` to `android-release.yml` (45),
    `desktop-release.yml` (45/15) and `publish-release.yml` (20), and joined
    wrapped Markdown bullets in `notify_app_update_webhook.py`.
- **UI/UX, accessibility & no-SMS clarity across all 5 surfaces**:
  - **Shared theme**: darkened day-mode `teal` (`#00695c`), `green`
    (`#236b27`), and `slate` (`#455a64`) fills for AA contrast across web and
    Android.
  - **Web Social & Public site**: explicit VI/EN notices that phone
    registration and password reset do not send SMS (plus post-signup recovery
    email reminder for phone accounts); responsive landing hero `srcset`,
    hash-free invite language switch, download retry focus/checksum copy/44px
    utility links, CLS fixes, bot quota/narrow layouts, AA contrast fixes,
    `320×568` Settings popover bounds, `Enter`/`Escape` alias forms,
    `group-info` language sync, report submit guard, and Desktop theme sync.
  - **Admin Web**: collapsed mobile filters, compact actions, folded
    low-priority table columns, card checkbox layout, unified drawer toasts,
    `SlaHoursInput` validation, unsaved-change warnings (`SocialPage`,
    `E2eePage`, `RulesPage`, `OpsPage`), `<form>` submit on `RulesPage`, and
    localized units (`ms`/`h`/`d`), moderation kinds, push statuses, and bulk
    outcomes/error codes.
  - **Android**: darkened call contrast, dark chrome bars on media viewer and
    camera capture, transparent stroke-only QR reticle, scrollable portrait
    feed empty/error states, visible skeleton rows, large-type invite header
    stacking, chat loading/overflow polish, narrow layouts for camera/bot
    tabs/group detail, and normalized VI strings (`Xóa`/`Hủy`, `…`).
  - **Desktop**: pre-paint offline theme/lang init (`offline-init.js`),
    localized offline controls, HTTP `410` OAuth copy, macOS close menu and
    fullscreen hide handling, and `ready-to-show` window reveal.

## [1.2.119] - 2026-12-25

- **Android notification & call reliability**:
  - Harden FCM device-token lifecycle: logout waits briefly for a
    bearer-valid unregister before revocation, shared-device newest-owner
    logout clears stale legacy account rows, token sync requires an active
    session, refreshes a rotated Firebase token, fails fast without Google
    Play Services, retries only transient HTTP failures with a larger budget
    and a 6-hour reconciliation, encrypts the pending-unregister owner, keeps
    cross-account pending rows intact, and skips doomed unregisters during
    account deletion.
  - Android 14+ incoming calls fall back to a plain high-priority Call
    notification with Accept/Decline actions when full-screen-intent access is
    denied instead of being rejected by the OS; the call observer cannot crash
    on a rejected post. Notification health now requires HIGH importance for
    message, calls and group-call incoming channels and checks missed-call
    channels.
  - Add a best-effort local STOMP message-notification bridge for builds or
    devices without FCM/Google Play Services while the process and socket are
    alive, sharing the deferred worker, occurrence ledger and foreground-chat
    suppression with FCM.
  - Render administrator test pushes on Android, stop muted social channels
    from consuming the friend-request in-app ledger, replace repeating
    reminder notifications in place, keep messages that arrive during a
    quick-reply acknowledgement and clear the reply spinner when admission
    fails, and fall back to app-details settings when a notification-settings
    intent is unavailable.
- **Server FCM & reminders**: unstructured/proxy 404 responses keep device
  tokens, `401` refresh uses a conditional token refresh, time-critical call
  pushes stop retrying past their expiry deadline, reminder ownership resolves
  across all accounts, permanently rejected reminder payloads no longer starve
  newer reminders, after-commit notification listener failures are isolated
  from committed requests, and admin test pushes filter by current device
  owner with `recipientId`, unregistered-token cleanup and pre-dispatch
  deadline.

## [1.2.118] - 2026-12-25

- **Production performance**: enabled `stomp-batch` (`enforce`) on the primary
  Azure profile to eliminate per-subscriber outbound DB N+1 queries and duplicate
  JSON parses, enabled `deduplicate-watermarks`, added Hikari keepalive and
  Hibernate JDBC batching / `in_clause_parameter_padding`, added `V103` archive
  partial/tie-breaker indexes, eliminated bot command N+1 queries and double
  webhook DNS lookups, split the Admin Web bundle with `React.lazy` (**736.5 kB
  → 412.2 kB** entry), and preloaded `/social/` webfonts with async chat image
  decoding.
- **Security, reliability and bug fixes across all 5 surfaces**:
  - **Desktop**: fail-closed permission origin validation (including
    `embeddingOrigin`), `will-frame-navigate` / `will-attach-webview` guards,
    stricter IPC frame checks, `cancelActive()` return state, window-replacement
    races, OAuth payload/settlement guards, `'system'` theme handling, atomic
    preferences write, responsive `AbortSignal`, tray/second-instance focus,
    offline accessibility/debounce and non-macOS Maximize/Restore labels.
  - **Admin Web**: drawer navigation/Back races (including `BotsPage` confirm
    dialog cleanup), clipboard secret cleanup in `finally`, localized `OpsPage`
    enums/tones and post-save refresh, URL UUID checks (`E2eePage`,
    `AuditPage`), non-ADMIN palette gating, `AuditPanels` sequence guards,
    `ReportCasePanel` note preservation, `ReportVideoPreview` localized error
    mapping, responsive grid reflow and route-level code splitting.
  - **Web Social & Public site**: chat attachment retry keeps lightbox trigger
    and focus, feed media/video/shorts retry focus and retryable album tiles,
    eager Group Info archive loading, lightbox race/error handling,
    conversation-bots focus/retry/i18n/ARIA, slash-command combobox ARIA,
    HTTP-date `Retry-After`, mobile inbox last-open conversation alert, and
    expanded UX/legal/accessibility polish from the 2026-12-25 polish wave.
  - **Server**: bounded retries for transient FCM OAuth token failures
    (including 401 token refresh), direct vs group call mutual exclusion, sorted
    E2EE peer locks, step-up pre-validation before token consumption, unified
    `assignee` filter parsing, DNS outside `@Transactional`, quota ordering
    fixes, `SecretAction.CLEAR` state guard, `DeviceTokenService` lock and
    `Locale.ROOT`, `unhidePost` soft-delete guard and live-role audit recording.
  - **Android**: closed-app durable deferred notification work with dedupe and
    12-attempt cap, backgrounded-chat unread preservation and initial-open read
    receipt guard, per-account/conversation sequence monotonicity and bounded
    cold-conversation hydration, OS-result permission cooldown and Inbox
    notifications-off notice, `messages_v2` channel migration preserving legacy
    settings, quiet-channel health warnings, serialized shortcut writes,
    `ShortVideoFragment.confirmLastClip` guard, `InboxViewModel` disposal guard,
    `ChatEditController` stale/mention fixes, draft-safe send clear,
    `IncomingCallActivity` started-state ringtone check, `loadAiOptOut` saving
    guard, `LabelDialogFragment` state restore, bounded `QuickReplyReceiver`
    timeouts, archive download guard, `PopupMenu` cleanup, lifecycle fixes, and
    2026-12-25 UI/UX polish.

## [1.2.117] - 2026-12-25

- **Desktop release build**: made the application menu/tray language test
  platform-independent by looking up the localized Edit/View menus instead of
  assuming menu index 0, so the macOS release job passes. Includes all v1.2.116
  floating-notification and owner-bot webhook changes.

## [1.2.116] - 2026-12-24

- **Floating notifications (Web/Desktop and Android)**: browser notification
  permission controls and first-send prompt, `renotify` for repeat messages,
  delta-sync notification coverage, Service Worker fallback/click routing,
  shared call-toast timer and safe-area placement; Android now suppresses
  alerts only for the open conversation, retries failed posts, and stops
  rewriting bubble channel settings on API 30+.
- **Owner-created bots and webhooks**: HMAC-SHA256 signed deliveries and
  rate-limited test ping, backoff/error reset on config changes, HTTP-date
  `Retry-After`, WEBHOOK-only error summaries, `adminDisabled` owner fields,
  aligned URL validation and safe error mapping, paused-without-secret state,
  Web and Android webhook test UI, Web conversation-bots panel, and the shared
  `NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY` configuration/docs/examples.
- **Admin Web**: paused webhook state on the bot detail and WEBHOOK-only error
  indicator; rebuilt `site/admin/` with the production API URL.

## [1.2.115] - 2026-12-24

- **Android message notifications & Chat Bubbles fix**: restored `FLAG_MUTABLE`
  for `BubbleMetadata` `PendingIntent` on API 31+ (explicit, non-exported
  `ChatBubbleActivity` target) — fixes Android 12–16 rejecting every message
  notification with `IllegalArgumentException: PendingIntents attached to
  bubbles must be mutable` (regression from `#618` / `08839834e`) and keeps a
  non-bubble fallback if the OS ever rejects bubble metadata. Also added an
  Android 15 instrumented regression test verifying live notification posting
  with bubbles enabled.
- **Repository architecture**: completed the layered-subpackage refactor across
  all server and Android modules (`3bd8c8acb`, `274e48814`; CI 10/10 green).

## [1.2.114] - 2026-12-24

- **Android UI/UX & map polish**: refined map zoom controls, pan lock, viewer
  header, and picker dropdown with corner tokens and bounded ripples; allowed
  bot rows and token actions to wrap cleanly at large font sizes.
- **Web Chat, My Bots & large-text accessibility**: added Web **My Bots** UI,
  removed duplicate bots dialog markup and aligned the close control on the
  header row, wrapped Account bot buttons, inbox shortcuts, and Shorts tabs at
  200% text scale, revealed the New chat heading after opening from a scrolled
  inbox, kept comment actions clear of the mobile dock on focus scroll, refined
  call-ended cards and scrollbars, and kept mobile panels spacious and feed
  actions readable.
- **Admin Web & public site**: added rounded pill scrollbars in `admin-web`
  (rebuilt `site/admin/`), stabilized mobile screenshot cards and large-text
  controls on the landing site, and covered bots proxy rewrites in
  `site/check.py` self-tests.
- **Dependencies & CI reliability**: bumped `hono` to `4.13.28` in
  `tools/firebase-rules`, routed owner bot proxy paths in the E2E harness, and
  drained the group-call close `leave` request before reusing the mock server
  in Android tests.

## [1.2.113] - 2026-12-24

- **App-wide color vector contract fix (Android)**: kept `ic_logo_mark.xml`
  on `@color/nexa_logo_mark` per `LauncherVectorContractTest` (all 6 layouts
  already tint it white via `@color/nexa_logo_on_brand` over the dynamic
  `bg_brand_logo` `?attr/nexaAccentFill` plate).
- Includes all **v1.2.111–v1.2.112** changes (visual 4×2 app-color picker,
  dynamic empty-chat/control/call-activity theming, and Create Bot double-IME
  padding fix).

## [1.2.112] - 2026-12-24

- **Create Bot sheet keyboard fix (Android)**: replaced `applySheetInsets`
  (which double-padded the keyboard height on top of `SOFT_INPUT_ADJUST_RESIZE`
  and collapsed the form fields off-screen) with
  `ImeInsets.applySystemBarBottomPadding`, matching every other form bottom
  sheet. Added `BotCreateBottomSheetFragment` to
  `FormSheetKeyboardContractTest`.
- Includes all **v1.2.111** changes (visual 4×2 app-color picker and dynamic
  accent theming across logo, empty chat illustration, controls, and call
  activities).

## [1.2.111] - 2026-12-24

- **Android app-wide color picker (web parity)**: upgraded **Profile → App color**
  into an inline 4×2 visual swatch grid (`bg_app_color_tile`, circular 32dp
  swatches with checkmarks, localized labels, active tonal highlight and border,
  and full accessibility descriptions) matching the web picker.
- **Complete app-wide accent theming**: `ic_logo_mark.xml` and
  `ic_empty_chat.xml` now follow `?attr/colorPrimary` /
  `?attr/colorPrimaryContainer` instead of hardcoded plum (launcher artwork
  remains brand plum); `ThemeOverlay.NexaChat.Accent` now sets
  `colorControlActivated`; `CallActivity`, `IncomingCallActivity`, and
  `GroupCallActivity` now apply `AppPalette` on launch. Added
  `ProfileAppColorLayoutContractTest`.

## [1.2.110] - 2026-12-24

- **Contact aliases (Android and web chat)**: added a shared contact directory
  and alias editor so private owner aliases stay synchronized across Inbox,
  direct chat header, group senders, reply quotes, read receipts, typing
  indicators, Active Now strip, Friends, and Author Profile sheets (with
  dedicated unit and contract tests). Reuses the canonical
  `updateChatContactAlias` client helper and syncs `site/check.py` with the
  nested `/api/social/v1/chat/contacts/:path*` rewrite.
- **Group calls and call cards**: the server now posts a
  `CALL|COMPLETED|0|<user>[|VIDEO]` system message when the last live
  participant leaves a group call; web chat adds call-back triggers, group-call
  ended toasts, and post-call thread/inbox refresh with refined call-card
  styles.
- **Notifications and deep links**: social activity FCM pushes include
  `actorId` so clients can match the target row even if the notification id is
  unavailable or rotated, and Android dispatches pending social-activity launch
  targets after leaving the splash screen.
- **Landing page polish**: eliminated initial landing page font and header
  layout shift across static public pages.
- **Release automation**: configured the HMAC-SHA256 release webhook secrets on
  GitHub Actions and production API so unified releases push live update
  metadata immediately upon publication.

## [1.2.109] - 2026-12-24

- **Bots and external bot platform**: built-in `helper_bot` / `dice_bot` slash
  commands in direct and group chats, bot discovery and installation, owner
  "My Bots" management with one-time credentials and rotation, authoritative
  command definitions, exclusive polling or signed webhook delivery, restricted
  bot replies, a header-token Bot API with runnable examples, and migrations
  V98–V100 for the dynamic registry and delivery queue.
- **Admin Bot Governance (ADMIN-only)**: new `/bots` console page and
  `/api/v1/admin/bots/**` endpoints with real summary counters, search and
  filters, deep-linkable detail drawer, command roster, install counts and safe
  delivery health (webhook URL query/fragment/userinfo stripped; token hashes
  and secrets never returned). `disable`, `enable` and `revoke-credentials`
  require step-up purpose `BOT_GOVERNANCE`, re-check the live ADMIN role under
  lock, fence delivery leases, drop pending updates for disable/revocation, and
  write immutable audit rows (`BOT_DISABLE`, `BOT_ENABLE`,
  `BOT_CREDENTIAL_REVOKE`). Migration V101 separates the administrative block
  from the owner's enabled switch so an owner cannot re-enable a blocked bot.
- **Admin Web**: command palette lookup for bots (`bot:<uuid>` or bare UUID),
  audit quick actions and target type for bot governance, a responsive 5×2 bot
  KPI layout, and a compact mobile header identity row; EN/VI, light/dark and
  accessibility verified with axe on 1440px and 320px viewports.
- **Contact aliases**: aliases stay in sync across inbox, direct chat, friends,
  author profile sheets and the web client through the server-side contact
  alias resolver and Android/web contact directories, with dedicated alias
  editing UI and integration coverage.
- **Group video calls (web and Android)**: remote and self video render in full
  frame without crop or zoom (`contain`), camera capture raised to 1280×720 at
  24–30fps with a 2 Mbps sender bitrate, answer-driven ICE restart with offer
  generation gating and faster recovery polling, and stale-signal guards;
  Android ignores a stale group-call `leave` after failed recovery instead of
  closing the call screen.
- **Android and Web polish**: chat overflow quick actions anchor to the bottom
  of the options sheet; nested contact routes are proxied in the social E2E
  test server.
- **Release automation**: the app-update webhook route is registered in the API
  contract and the authorization route matrix probe reflects its fail-closed
  unconfigured response.
- **Concurrency and test stability**: ordinary message sends keep the
  `FOR KEY SHARE` sender lock so an in-flight attachment send completes while
  account deletion skips its claimed upload (slash-command admission still uses
  `FOR SHARE` to order against block/unblock), the membership guard matrix
  now covers the conversation bot routes, and the Android Friends repository
  session-boundary test waits for asynchronous cancellation across the Rx IO
  scheduler.

See [the release notes](docs/release-notes/v1.2.109.md).

## [1.2.108] - 2026-12-23

- Android bottom navigation dock: inset the active tab pill so it no longer
  clips flat at the top and bottom edges, add a subtle 1dp hairline border to
  the floating dock, and refine icon/avatar sizing (`24dp` / `26dp`).
- Backend & GitHub Actions release pipeline: add an HMAC-SHA256 authenticated
  `POST /api/v1/internal/app-update/publish` webhook backed by Postgres live
  metadata (`V97`), automatically notifying the backend after
  `Publish Unified Release` so devices receive update notices without manual
  env edits or restarts.

See [the release notes](docs/release-notes/v1.2.108.md).

## [1.2.107] - 2026-12-23

- Android chat toolbar: keep voice call, video call, and AI Ask buttons visible
  for both direct and group chats across phone widths (AI Ask remains hidden on
  E2EE chats).
- Android feed & post detail: auto-play video posts when opening or resuming
  post detail, and hide the center pause overlay while video is playing.

See [the release notes](docs/release-notes/v1.2.107.md).

## [1.2.106] - 2026-12-23

- Ask AI reliability and layout:
  - Android: the Ask sheet measures the real window and IME insets so its
    composer stays above the keyboard on edge-to-edge Android 15+ and resized
    windows; the header shows the conversation or group name, starter prompts
    use a wrapping 2x2 card grid, Cancel replaces Send in place while loading,
    and the answer and source surfaces use refreshed tonal styling.
  - Web: the Ask composer stays editable while an answer loads and keeps focus
    so the mobile keyboard does not close; the dialog follows the visual
    viewport above the keyboard and the chat-name header wraps.
- Chat options and scheduled messaging on Android:
  - The overflow menu is now a grouped bottom sheet with quick actions, tonal
    icon sections, a destructive privacy section and scheduled-message rows
    first, preserving the existing policy actions and order.
  - Scheduled sending is discoverable from a dedicated composer clock button
    for sendable drafts, with Tonight, Tomorrow morning and Tomorrow night
    presets, a card-based editor, tonal status pills and clearer list hints.
- Admin management, moderation and cross-platform UI sweep:
  - Server: structured moderation notices with optional category and custom
    user-facing text localized in Vietnamese and English, account device listing
    and revocation, effective ops state and retention-status admin views,
    expanded safety signals and moderation triage metrics, alert runtime cache
    published only after commit, live comment rescan when a post is unhidden,
    and the expanded authz route matrix with migration V96.
  - Admin Web: notice context, push device controls, ops resets, retention
    status and safety signals; account email surfaced in user tools; blocked
    queue recovery; audit quick-action presets and target types; localized
    formatters and accessible mobile tables and bulk checkboxes.
  - Web/Social, Desktop, Android and public site: Ask verified prior turns are
    cleared when discarding an answer; keyboard focus and async feedback fixes
    in social chat, comments and shorts; desktop recovery navigation and badge
    UX; Android resizing-sheet IME padding, rotation, repeat-tap, locale and
    state-saved attachment handoff fixes; public-site form, language and
    contrast fixes.

See [the release notes](docs/release-notes/v1.2.106.md).

## [1.2.105] - 2026-12-23

- Performance hardening across server, web and Android:
  - Server: conversation-scoped RAG lexical attachment lookup, exact-cache
    replay before question embedding, batched transactional QuotaStore flushes
    with lock-free persisted-count loads, index-friendly admin overview date
    bounds, compiled-rule cache in the sensitive-message scanner, concurrent
    test-push delivery with a shared deadline, release-email claim lease
    renewal, throttled audit-export housekeeping and precompiled path
    normalization.
  - Web/Desktop: throttled chat draft persistence with a single safety
    assessment per input, cached chat time/relative formatters and chrome
    refresh guards, unchanged Activity list reuse, and skipped no-op desktop
    unread badge updates.
  - Android: reused feed reaction pills and guarded layout updates, cached
    relative-time formatters and inbox typefaces, fewer active-now lookups and
    allocation-free inbox swipe drawing.
  - Admin Web: cached Intl formatters for tables and charts, plus usable mobile
    tables and accessible bulk checkboxes.

See [the release notes](docs/release-notes/v1.2.105.md).

## [1.2.104] - 2026-12-23

- Ask AI (RAG) polish:
  - Server resolves colloquial Vietnamese named-speaker questions, speaker
    topic questions, media lookups, leading day-part clock phrases in grounding
    and underscore-preserving answer text.
  - Web Ask follow-ups send up to three verified prior turns, clear stale
    answers on abstain/error, disable suggestion chips while pending, show
    cached-answer provenance and enlarge inline citation hit targets.
  - Android retry after failed regenerate replaces the answer in place, ignores
    blank IME submit, avoids announcing a cancelled request's old answer,
    deduplicates abstain guidance and clarifies the close label.
- UI/UX fixes:
  - Android camera permission recovery action, QR rotation recovery, stable
    invite approval switch while saving, tappable People rows during actions,
    softened mention/label colors and card hierarchy, Activity Center read
    states, repeat-tap navigation guards and RTL contact header padding.
  - Web full-screen group calls with in-call audio settings; feed/comment
    relative time refresh; Activity Center read distinction and note threads.
  - Admin Web release-email status sequencing/retry, explicit force-resend
    confirmation for already-emailed versions, localized evidence purpose and
    console-format expiry timestamps, plus aligned e2e/unit tests.

See [the release notes](docs/release-notes/v1.2.104.md).

## [1.2.103] - 2026-12-23

- Background call and message notifications when the Android app is closed or
  swiped from recents: full ring window for push-woken calls, terminal
  `CALL_ENDED` pushes (cancel/missed/accepted-elsewhere), incoming-call
  notification idempotency and cold-start retention, bounded STOMP reconnect
  window for a push-woken answer, and durable WorkManager message hydration
  with retry for new conversations.
- Follow-up closed-app reliability hardening:
  - Android: inline FCM message delivery with WorkManager fallback, inbox
    hydration for never-cached conversations plus history fetch of the pointed
    message, CallStyle incoming-call notifications with ring-window timeout and
    insistently looping ringtone, periodic + foreground FCM device-token
    reconciliation, and in-app notification/call reliability controls for
    notifications, Android 14+ full-screen call access, battery optimization
    and channel health (with a first-grant full-screen call prompt and EN/VI
    copy).
  - Server: UTF-8 truncation of `senderName` in `NEW_MESSAGE` pointers so long
    display names stay under the 512-byte client guard, explicit rejected /
    transport-failed FCM logging without registration tokens, and suppression
    of duplicate `NEW_MESSAGE` pushes for `CALL|...` system rows.
- Deep follow-up scan of closed-app delivery and call UX:
  - Message hydration no longer double-counts unread messages already covered by
    the inbox watermark, and notification tap keeps a bounded 2-second server
    refresh before opening cached membership offline or on a cold server.
  - Incoming calls survive a transient STOMP drop during the ring window,
    another device answering via STOMP `CALL_ACCEPTED` stops the local ring, the
    ringing and active-call screens stay awake, and the ringtone has a 6-second
    playback watchdog with safe teardown.
  - A cold/restored incoming-call activity dismisses the persisted notification
    (single ringtone), incoming-call notifications carry their call identity so
    a fresh process cannot clear a newer ring on an unrelated terminal push, and
    the Android 14+ full-screen call prompt also runs for existing installs with
    notifications already granted (tracked on view teardown).
  - Stale-epoch admission no longer triggers sync/inbox hydration, and a stale
    chat fragment pause no longer cancels the newer conversation's focus refresh.
- Admin console program (V88-V94):
  - Reports & cases: resolution metadata (`resolved_by/at/reason/revision`) with
    409 conflict guards, timeline + staff notes, SLA/overdue summary and bulk
    claim/assign/resolve for safety and feed queues, ADMIN-only audited MESSAGE
    evidence view, and note moderation provenance.
  - Alerts & moderation: alert assignee picker/unassign with revision guard,
    required status-change reasons, date filters, note author names, unified
    moderation queue (safety/feed reports, alerts, content-safety signals) and
    content-safety rescan.
  - Security & roles: `AUDITOR` (read-only) and `SUPPORT` (read-only, alert
    notes, plain-user session revoke) roles, live-actor `FOR SHARE` checks on
    admin mutations, durable `QuotaStore` limits for admin budgets, single-use
    step-up re-auth (`X-Admin-Step-Up`, password + TOTP/recovery or WebAuthn
    passkey), TOTP MFA with one-time recovery codes, and WebAuthn passkey
    enrollment/step-up.
  - Admin web: URL-backed filters/tabs/drawers across queues, Ctrl/Cmd+K command
    palette, focus/visibility authority refresh, cross-tab role/logout sync,
    idle lock and session countdown, case/moderation/ops consoles, E2EE fleet
    roster/over-cap/detail/policy history, bulk account moderation, audit
    compliance tools, data-subject tools and passkey/MFA security page.
  - Ops & audit: release/ops dashboard with peer/tier probes, backup/restore
    freshness, drift flags and runtime alert-pipeline settings; audit purpose +
    cursor pagination, async exports, saved views, governance/attestation
    archive and hash-chain verification; user data export, deletion status
    verification, test push history and retention preview dry-run.
  - Ops docs/tooling: Azure PostgreSQL 18.7 operational docs, Render readiness
    guidance, trusted-proxy tightening, VM env drift audit tool and backup
    freshness/restore-drill verification tooling.
- Platform residuals: Android feed/search and chat jump reliability, bubble-mode
  affordances, unread badge accessibility, notification-permission cooldown
  sharing, responsive archive grid, lifecycle-safe QR decode, post-comment
  feedback; web short-lived revalidation for unversioned assets and group-call
  busy feedback.
- Group read receipts: message bubbles show per-member read watermarks and
  read summaries, Inbox sync carries the new receipt fields, and Web Social
  chat renders matching receipt labels and updates.
- Transactional email: welcome email after Google OAuth account creation and
  announcement email broadcasts for important notices and app updates, with
  category selection and per-release deduplication.

See [the release notes](docs/release-notes/v1.2.103.md).

## [1.2.102] - 2026-12-22

- Android friend-making, chat bubble and accessibility polish:
  - Chat bubbles and menus: incoming-only mention highlight (own `@all`
    bubbles keep normal outgoing fill), framed `[Sticker]` fallback for
    unknown stickers with borderless valid stickers preserved across partial
    binds, wider `matchConstraintMaxWidth` bubble cap for large system font
    sizes, wrapping message-action captions without truncation, diff updates
    for encryption/disappearing changes, bubble-mode menu filtering and a
    `Schedule send` action placed above the fold for non-E2EE chats, and
    unread-summary dismissal watermark persisted across recreation.
  - Friends, contacts, labels and invites: 48dp letter-rail cells, per-name
    TalkBack labels on invite join Approve/Reject rows with unknown-name
    fallback, invite status/error region above the link card, safe dismissal
    of expiry/max-uses/revoke dialogs on rotation and post-show destructive
    styling, label creation/edit dialogs kept open on async server rejection
    (duplicate name) with field error and typed name retained until success,
    in-place checkbox assignment updates that preserve focus, wallpaper preset
    selection state descriptions, fading edge and working `Dim` slider on
    non-default presets, and clean My QR / Scan QR sheets.
  - Share sheet and accessibility: Share-to-chat and forward-to-chat sheets
    capped at 80% screen height with flex lists above the IME and no double-lift
    keyboard padding (forward search no longer collapses the target list when
    the keyboard opens);
    bottom-nav unread badge announces count without literal `"null"`, voice
    speed button announces its current speed, waveform supports TalkBack
    click/scroll/progress actions, send button exposes tooltip and
    long-click action, locale-aware relative timestamps, Back consumed while
    an incoming call is ringing, clearer `ACCOUNT_SUSPENDED` handling without
    forced token-refresh logout loops, and snackbars anchored above the
    create-group FAB.
- Full-product UX, server, admin and web hardening:
  - Admin safety report triage queue (`GET /api/v1/admin/reports` and
    `POST /api/v1/admin/reports/{reportId}/resolve` for staff, `no-store`)
    with Admin Web Reports page, richer Audit/IP filters, alert legacy
    reveal capability, Overview 7/30/90-day range and User drawer fixes.
  - Schedule draft guard: block saving a schedule-send draft while editing
    an existing message and bound future clock-skew drift in scheduling.
  - Server boot fix: run Flyway timeout `init-sqls` as one semicolon-delimited
    statement so Spring Boot's space-joined `initSql` is valid on `prod` startup
    (covered by a real PostgreSQL `FlywayAutoConfiguration` test).
  - Server hardening: Flyway `V85__admin_investigation_indexes.sql` and
    `V86__rag_backfill_checkpoint.sql` additive migrations, envelope size cap,
    `HandlerMethodValidationException` handling,
    `CallException` `Retry-After`, RAG metrics counters, translation cache
    and translation limit retention jobs, route-authz matrix and
    `RetentionJobsIT` coverage registration, plus cross-client UI/UX fixes on
    Web Social, delete-account/download/join pages, Admin dialogs and
    Desktop Google OAuth/offline lifecycle.

- Full-product audit hardening (2026-12-22):
  - Server: Flyway `V85` investigation indexes, `V86` RAG backfill
    checkpoints (`rag_backfill_state`), and `V87` scoped partial edited
    index; RAG backfill
    resumes persisted sweep/incremental/edited passes instead of rescanning
    from newest each tick; `prod` Hikari statement/lock timeouts and dedicated
    Flyway connection; E2EE envelope cap 40; `CallException` 429
    `Retry-After`/details; `HandlerMethodValidationException` 400; translation
    cache/limit retention jobs plus post-save refusal cache cleanup and
    viewer-scoped admission checks; `legacyRevealEnabled` on alert pages;
    case-insensitive audit target-type filter; `/api/v1/admin/reports` safety
    report queue (`USER`/`MESSAGE`/`CONVERSATION`, audited resolution).
  - Admin Web (`/admin`): Reports page with deep links; content-signal
    Open author/Hide actions; audit target-type/from/to filters + IP column;
    Overview 7/30/90-day selector + per-window cache + content-safety queue;
    per-user session revocation, rate-limited user notices with history,
    and report triage workflow controls;
    full 27-counter RAG panel; System health app version, provider-aware
    storage, alert/content-safety queue panels; deleted-account activity
    history, optional revoke/unsuspend reasons, admin-demotion danger confirm,
    `?userId=` deep link; E2EE `settingsUiEnabled` tri-state; rebuilt bundle.
  - Android: singleTop deep-link reuse + notification singleTop; guarded
    image-picker launches; paged jump diff-commit race fix; `pinsFlow`
    short-circuit when empty; mention span cache; People info dialog
    lifecycle; ChatBubble saved-state retry; async notification-channel label
    refresh; inbox local-hidden filtering moved out of render.
  - Web/Desktop: unified `social.theme.v2` theme key with legacy migration
    and OS dark fallback; media data policy gates Shorts adjacency prefetch
    and feed video auto-load/autoplay for saveData/slow network/low memory/
    reduced motion; landing hero srcset/sizes + eager LCP preview; reaction
    pill WCAG AA contrast; chat/shorts/time accessible names; password byte
    copy; prefetch policy conservative for unknown coarse-pointer devices;
    desktop window bounds/preferences persistence and language-aware offline
    page.
  - Ops/docs: `docs/operations/deploy-azure.md`, primary/backup topology
    updates, backup/restore drill checklist, observability/proxy-trust notes,
    RAG eval safety/citation fixtures and offline scorer.
  - Follow-up hardening: REST E2EE send DTO accepts the documented 40-envelope
    ceiling (MVC tests for 40 accepted / 41 rejected); missing `/admin/assets/*`
    requests return 404 instead of the SPA HTML shell; Android feed video
    autoplay re-evaluates on entry/resume/list commit while respecting manual
    pause and ProfileEditSheet drops duplicate insets; Compose forwards the
    translation-retention keys and migration docs cover V83-V87.

See [the release notes](docs/release-notes/v1.2.102.md).

## [1.2.101] - 2026-12-22

- Runtime E2EE (v1 & Ed25519-signed v2) and ADMIN-only control plane:
  - Server adds Flyway `V84__e2ee_admin_settings.sql`, `E2eeSettingsService`
    (with optimistic concurrency and mandatory audit reasons), read-only
    `GET /api/v1/e2ee/policy`, 6 ADMIN-only `/api/v1/admin/e2ee/**` routes,
    `requireV2` enforcement (`E2EE_V2_REQUIRED`), configurable 1–20 device cap,
    batched conversation member lookups, and
    `MessageService.postAdminSystemMessage(...)` for non-member emergency
    disablement. Zero backdoors: no private keys or decrypted content exposed.
  - Admin Web (`/admin`) adds the ADMIN-only `/e2ee` page, User Detail E2EE
    public-key fingerprint metadata and revocation, Overview E2EE summary card,
    and Audit quick action presets with `?action=` deep-linking in EN/VI.
  - Android reads `GET /api/v1/e2ee/policy` (30s TTL, fail-closed) to gate
    the Encryption menu item and lock icon while keeping `release`
    `BuildConfig` flags `false`, shows `v2 signed` / `v1 legacy` badges and
    short SHA-256 fingerprints per device, and localizes `E2EE_V2_REQUIRED`.
- Includes Android Friends & Contacts polish (responsive filter chips, stable
  alias editing, and accurate friendship state on friend-request actions) and
  all `v1.2.100` instant update notifications.

See [the release notes](docs/release-notes/v1.2.101.md).

## [1.2.100] - 2026-12-22

- Instant release notifications:
  - Server adds Flyway `V83__app_update_announcement.sql` (`app_update_announcements`
    singleton marker), FCM topic data push support (`FcmGateway`,
    `GoogleHttpFcmGateway`, `MockFcmGateway`), and `AppUpdateReleaseAnnouncer`
    to broadcast a compact pointer-only `APP_UPDATE_AVAILABLE` push to topic
    `app_updates` once per strictly higher `latestVersionCode` when FCM is
    enabled.
  - Android reduces the foreground update check cooldown from 6 hours to 1
    minute, subscribes asynchronously to `app_updates` when Firebase is
    configured, posts a localized `app_updates` system notification (with
    per-version deduplication and `POST_NOTIFICATIONS` checks), refreshes
    authoritative metadata from `GET /api/social/v1/config` immediately on push
    receipt, and opens the update dialog directly when tapping the notification
    (even if a previous banner was snoozed).
- Includes all v1.2.99 changes: Android Friends landscape/shape polish, Spring
  Boot 4.0.11 (Tomcat 11.0.30) and desktop dependency overrides.

See [the release notes](docs/release-notes/v1.2.100.md).

## [1.2.99] - 2026-12-22

- Android friends polish on top of v1.2.98: the Friends screen now keeps
  search results and row actions visible in landscape and short viewports
  (width-aware layout dimensions), and friend-row buttons inherit the shared
  app button shape.
- The People list refreshes after adding a friend from the author profile
  sheet, so the Sent list updates without reopening the screen.
- The add-contact format error scrolls into view above the keyboard while the
  Search and Cancel actions stay reachable.
- Stabilized the GroupCallChannel reply timeout for slower CI runners.
- Includes all v1.2.98 changes: Android People/Friends parity with Add friend,
  UI/UX fixes, Spring Boot 4.0.11 (Tomcat 11.0.30) and desktop dependency
  overrides. Verified with Android unit/lint/compile gates, emulator runtime
  verification with disposable accounts cleaned up, dependency scans and CI.

See [the release notes](docs/release-notes/v1.2.99.md).

## [1.2.98] - 2026-12-22

- Android gains web parity for people suggestions: a new Friends/People screen
  (`feature/people`) backed by `GET /api/v1/friends/overview` with Suggestions,
  Requests (count badge), Sent and Friends tabs; Add friend, Hide, Accept,
  Decline, Cancel request and Message actions; local diacritic-folded name
  search; loading, empty, retry, stale (404/409) and cooldown (429) states;
  session-epoch-bound requests; EN/VI copy; and a11y-labelled rows. It is
  reachable from a new Contacts "Friend suggestions" entry and an Activity
  "Find friends on NexaChat" button.
- Android user details now offer a `Kết bạn` / Add friend request action next
  to Message and Add contact, with inline sent/error/cooldown feedback; the
  add-contact dialog validates phone/email input with a specific format error.
- UI/UX fixes from static and emulator audits: voice-recording cancel hint no
  longer clips; bottom navigation gets a distinct high-contrast selected pill
  and icon tint; Inbox and Contacts keep usable list viewports in landscape
  (compact Inbox header, scrollable Contacts side pane); Inbox unread counts no
  longer double during initial history replay; Inbox search hint stays
  single-line; Inbox title avoids trailing badges at large fonts; chat header
  keeps more room for short names below 400dp (video call in overflow) and
  announces title + subtitle to TalkBack; long failed-message metadata wraps;
  Activity rows merge body, time and unread state for a11y; friend-request
  dialog uses binary Accept/Decline without a duplicate Cancel; My QR sheet
  buttons stack so labels never truncate; QR/profile edit/posting/camera
  dialogs and controls get IME, insets, permission-settings, state-restoration,
  disabled-state and localized framework-copy fixes; group add-member sheet
  shows inline loading/error; create-group empty state offers Find people;
  feed skeleton announces loading; group info uses "On" instead of "All".
- Desktop dependency hygiene: npm overrides pin `plist` 5.0.1 and
  `app-builder-lib`'s `semver` 7.8.6 so `npm audit --audit-level=high` reports
  zero vulnerabilities and CI dependency-audit stays green.
- Server dependency hygiene: Spring Boot 4.0.11 upgrades embedded Tomcat to
  11.0.30 (fixes GHSA-hjgg-fgrg-v37h), Spring Framework 7.0.12 and Spring
  Security 7.0.10; the dependency CVE gate reports no un-reviewed advisories.
- Verified with new People repository/ViewModel/search/layout tests, UI/UX
  regression contracts, Android unit/lint gates, server dependency scan, CI
  release checks, and emulator runtime verification on an isolated AVD with
  disposable synthetic accounts cleaned up (see plan report).

See [the release notes](docs/release-notes/v1.2.98.md).

## [1.2.97] - 2026-12-21

- Android chat bubbles are redesigned with a polished Messenger-style
  silhouette and grouping: 22dp outer radius, 10dp merged corners between
  consecutive messages from the same sender and an 8dp tucked tail corner on
  the last/only bubble, tighter 1+1dp spacing inside a sender run and 5+5dp
  between groups, mirrored for RTL.
- Outgoing bubbles render a two-stop gradient derived from the selected
  ChatColor for day and night (lighter top-start capped so every stop keeps
  white text at >=4.5:1 contrast, deeper bottom-end) with subtle 2dp elevation;
  incoming bubbles use the soft surface with a 1dp tonal outline and 1dp
  elevation. Error, pulsing, mention-highlight and tombstone states remain
  distinct and contrast-safe.
- Messenger-style identity: incoming sender avatars now sit at the bottom of
  the last (or only) bubble in a sender group (sender names remain above the
  first), direct chats stay clean, and messages inside a group read as one
  continuous bubble run.
- Bubble details polished: subtle in-bubble metadata/receipts (14dp icons,
  80% white tint on outgoing, tonal tint on incoming), floating reaction pills
  overlapping the bubble edge with 4dp elevation, rounded 14dp translucent
  reply quote with accent bar, 20dp rounded borderless media/album grids, and
  coherent voice/file/sticker/tombstone/error styling. All full and partial
  rebinds, E2EE/decrypt placeholders, reply/edit/recall, a11y descriptions,
  touch targets, large fonts and dark mode are preserved.
- Verified with expanded unit/contract/contrast tests (all 8 ChatColors in day
  and night, gradient stop contrast, corner/tail/RTL policy, avatar grouping,
  meta tint, partial rebinds, borderless media) and emulator screenshots in
  light/dark, direct/group, reply/reaction/media and 1.5x font.

See [the release notes](docs/release-notes/v1.2.97.md).

## [1.2.96] - 2026-12-21

- Android runtime fixes from the full bug-hunt scan:
  - Chat bubble backgrounds now resolve their opaque fill color from the live
    message/theme state before shape/tint, restoring readable outgoing and
    incoming bubbles in light and dark themes (including partial rebinds,
    tombstones and borderless media rows).
  - First group call no longer blocks the window on cold WebView/Chromium
    initialization: `GroupCallActivity` draws a localized loading screen first
    and creates the WebView after the first frame/focus settles, while a
    one-shot best-effort WebView warmup runs in idle/background time after the
    host screen is interactive. Origin lock/CSP/permissions remain unchanged.
  - Feed landscape uses a dedicated split layout with a pinned toolbar,
    scrollable controls pane and weighted list so posts never collapse to zero
    height; `ErrorStateView` scrolls to keep Retry reachable on short windows.
  - Shorts landscape is usable: the dock stays hidden, feed tabs move inline
    when space allows, video/side details/actions/scrubber fit the window and a
    toolbar back button returns to the previous screen.
  - Post composer media actions wrap onto multiple rows at 1.5×/2× font scale
    without clipping Add video/Camera; offline Shorts comment sends show an
    inline error banner above the composer while preserving the draft and
    retrying with the same client id.
  - Shorts deep-link state no longer forces For You over retained Following
    clips after back-stack view recreation/rotation; reaction picker uses the
    latest reactions after REACTIONS partial rebinds; tombstone rows restore
    standard padding; group-call notification channels refresh their labels on
    language changes.
- Web fixes: chat message and Shorts comment retries reuse their pending
  client id across ambiguous failures (no duplicate messages/comments); stale
  Shorts comment resets merge locally confirmed comments; malformed 200 join
  responses during group-call recovery are validated inside the retry path;
  added missing `chatGroupInfoBtn` translations and wired the Friends intent
  prefetch target.
- Server fixes: Notes uploads hold one `UploadAdmission` permit (service
  layer only); `If-None-Match: *` no longer returns a fabricated variant ETag
  before rendering for notes/avatar/feed variants (exact-tag fast 304 stays,
  wildcard 304 only after a renderable variant is resolved); block/unblock
  endpoints are rate-limited to 60/minute per user before any state change.
- Documentation aligned with current migrations (V1–V82 with V80/V82 rows),
  flavored Gradle test/lint tasks, Admin Console stack versions, Room v24,
  Android notices, Play Data Safety permissions and Azure-primary storage /
  backup limitations; e2e README Room version corrected.

See [the release notes](docs/release-notes/v1.2.96.md).

## [1.2.95] - 2026-12-21

- Android group-call ongoing notifications now follow the effective media:
  when a video call falls back to voice on a camera-less device, the
  ForegroundService notification and Return intent switch to the audio title
  and `video=false` with the same notification id, without restarting the
  service. The ongoing notification requests immediate foreground-service
  display and Android 16+ promoted-ongoing Live Update treatment with a short
  critical text ("Call"/"Gọi") and `POST_PROMOTED_NOTIFICATIONS`, while keeping
  the silent low-importance channel.
- Android post composer previews now decode a bounded, aspect-preserving image:
  dimensions and EXIF orientation are read header-only off the main thread and
  Glide loads an `.override()` target capped at the screen width and 320dp tall
  preview (with a 2× target-area downsample cap). A 12MP 4000×3000 photo no
  longer decodes near full size (~40MB peak → ~3MB); very tall images are
  capped around ~10MB. Preview height adapts per photo and keeps the existing
  rounded clip, carousel, remove and edit behavior.
- Android release APK/AAB now package a compiled baseline profile and startup
  profile (99 class + 298 method baseline rules; 288 startup rules verified
  against the DEX and enforced by a contract test) so ProfileInstaller/ART can
  optimize startup and first-screen code paths. Cold-start benefit is not
  claimed from emulator measurements; validates on physical arm64 devices.

See [the release notes](docs/release-notes/v1.2.95.md).

## [1.2.94] - 2026-12-21

- Group-call lease recovery now retries through longer network outages instead
  of ending the call when the automatic rejoin fails while the device is still
  offline. It keeps showing Reconnecting, retries with bounded backoff (up to
  about a minute from the last lease renewal), skips the Android active probe
  after the first attempt so the bridge channel can retry join, retries
  immediately when the browser/app comes back online or visible, and resumes
  polling/capture with a fresh session once the network returns.

See [the release notes](docs/release-notes/v1.2.94.md).

## [1.2.93] - 2026-12-21

- Group calls are more resilient on flaky networks and Android: Android rooms
  now use the same active-room probe and bounded automatic rejoin as web when
  the 25-second lease is lost (for example after a network stall longer than
  the lease watchdog) instead of ending the call. Online/visible resume wakes a
  stalled poll immediately, ICE disconnection/failure triggers bounded ICE
  restarts (including an answerer restart request for asymmetric failures),
  invalid single ICE candidates are isolated, and the initial join retries
  transient failures once.
- Joining a group video call on a device without a usable camera now falls back
  to a voice call with a clear localized notice while still receiving remote
  video, instead of failing with only a Close button. Android forwards the
  effective join video flag to the server, audio mute no longer lets a
  transient remote video-track mute hide the video tile, and full signal
  queues still deliver the latest mute/camera state.
- Server group-call fixes: idempotent join no longer returns a session deleted
  by a concurrent leave/cleanup, leave serializes on the same conversation lock
  used by join/member changes to avoid contradictory room-state events, and
  removing a seated member now publishes the updated/ended group-call event.
- Android group-call host hardening: session-bound `active` probe and armed
  recovery join, idempotent room disposal, safe unknown-room notification
  leave teardown, and debug-only WebView remote debugging/console forwarding
  for diagnosis.

See [the release notes](docs/release-notes/v1.2.93.md).

## [1.2.92] - 2026-12-21

- Android Shorts comments open in an in-place TikTok-style dark bottom sheet
  over the playing video: paginated comments, add/reply/react, edit/delete own
  comments, report, author profiles, live count synced to the Shorts rail,
  keyboard-aware composer, draft/edit restore across rotation, and back closes
  the sheet before leaving Shorts. Compact, landscape and large-font fallbacks
  are supported and localized.
- Android Shorts adds a centered TikTok-style Following | For you segmented
  control. Following loads short videos from followed authors with pagination,
  stale-response guards, localized empty/error/rate-limit states and a Watch
  For You action, and remembers the selected tab across rotation.
- Android bounds Glide's memory cache and bitmap pool from the process heap
  class instead of screen-derived defaults, lowering retained decoded-image
  memory on low-RAM, FHD+ and QHD+ devices while keeping disk caching,
  authenticated loading and no-store rules unchanged.
- Notes images support authenticated resized variants (`?w=320|640|960`) with
  strong ETags, conditional 304 responses, bounded in-memory caching and
  best-effort full-size fallback. Web Notes cards and quotes load the 320px
  variant and dialog previews upgrade to 640px, cutting note photo bytes by
  roughly 60-90% on typical uploads.
- Web post-login feature prefetch is now polite: it waits for the first feed
  page to settle and an idle window, scales the warmed feature set by
  connection/device tier (skipping on save-data, reduced-data, offline, 2g or
  1 GB devices and omitting the heavy Chat graph on 3g/2 GB devices), defers
  while hidden, and warms a feature on hover/focus/touch intent.

See [the release notes](docs/release-notes/v1.2.92.md).

## [1.2.91] - 2026-12-20

- Web Shorts keeps the previous/next navigation rail in its original vertical
  placement and 44px size beside the comments panel when comments are open.
- Android Shorts is redesigned as a TikTok-style immersive feed: edge-to-edge
  video with the app dock hidden while viewing (restored on leave), glass back,
  title and mute controls, white-ring avatar, TikTok-style heart/like with
  reaction picker and counts, comments, labeled Share/Original actions, author
  and caption with Show more, a thin draggable progress line, and double-tap
  heart burst. Compact, landscape and large-font fallbacks remain usable and
  localized; a landscape layout crash was fixed.
- Android Shorts swiping is smoother: pooled ExoPlayer instances are recycled
  and reused instead of rebuilt during swipes, preload settle time is shortened,
  and pager caching/overscroll are tuned.

See [the release notes](docs/release-notes/v1.2.91.md).

## [1.2.90] - 2026-12-20

- Web `/social` now lazy-loads heavy features (Chat, Shorts, Notes, Account,
  author and report dialogs) and their feature CSS on demand or after sign-in
  idle, cutting the signed-out initial module graph from 86 to 22 modules and
  roughly two-thirds of JS transfer.
- Small avatars load resized 160w JPEG thumbnails from the new allowlisted
  avatar variant endpoint while profile photo viewers and covers keep the full
  original.
- Sign-in uses BCrypt cost 10 (~4× faster verification) with transparent
  rehash-on-login for existing cost-12 password hashes.
- Android cold start defers non-critical channel labels, map config, call
  signaling, ephemeral subscriptions and Room/SQLCipher opening off the main
  path; Feed/Chat adapters cache bindings/views/theme colors and apply partial
  payload updates with exact expiry timers instead of periodic whole-list remaps.
- Server inbox hydration collapsed from 12 serial queries to at most 5; group
  call poll runs as one SQL statement with conditional lease renewal and
  `/active` as one read-only statement.

See [the release notes](docs/release-notes/v1.2.90.md).

## [1.2.89] - 2026-12-20

- Web reloads are smoother: signed-in reloads paint a private-data-free workspace
  skeleton from a boolean hint, the signed-out welcome layout is reserved, static
  assets use stale-while-revalidate caching, the welcome preview has responsive
  640w/960w variants, and the chat empty-state icon no longer triggers a CSP mask
  error.
- Feed cards load 640w JPEG variants from the new allowlisted image sizing
  endpoint while the lightbox keeps the full-size original; Shorts load only the
  active clip first and prefetch adjacent clips after playback starts.
- Group-info call cards update immediately over STOMP and poll less while
  connected; call setup coalesces ICE candidates so typical setup sends one
  candidate batch; Android caches the access token in memory and applies the same
  realtime-aware call polling cadence.
- Ask AI caches unanswerable outcomes for a short, revision-bound TTL, matches
  normalized summary paraphrases under the lexical provider, and uses a faster
  cache-hit path with combined rate-limit and response-scope queries.

See [the release notes](docs/release-notes/v1.2.89.md).

## [1.2.88] - 2026-12-20

- Restore browser caching for authenticated media and avatars so repeated
  feed views reuse cached bytes instead of re-downloading them, and load only
  the active language hero on the landing page.
- Faster API health checks and RAG retrieval: cache the Flyway readiness
  result briefly, add immutable avatar ETags/cache headers, and align full-text,
  lexical and context-snapshot queries with PostgreSQL partial/GIN indexes.
- Group calls send batched ICE candidates from the start and reconcile the
  active-call banner over STOMP while connected, cutting signaling requests and
  idle polling.
- Android release artifacts ship arm64-v8a only, shrinking the direct release
  APK by about 15 MB while debug builds keep x86_64 for emulators and tests.

See [the release notes](docs/release-notes/v1.2.88.md).

## [1.2.87] - 2026-12-20

- Ask AI handles natural Vietnamese questions (including unaccented, mistyped,
  glued and follow-up wording), grounds times and amounts faithfully, answers
  summaries and action lists with grounded bullet points, and returns localized
  clarification hints and follow-up suggestions.
- Group voice and video calls are discoverable from the group chat and group
  info with video-aware joining, resilient signaling and polling, and Android
  keeps active calls alive in the background or with the screen locked.
- Android Ask AI shows structured answers, provenance badges, richer sources,
  follow-up chips and clearer recovery; profile photos respect system bars and
  several profile, Activity, Shorts, group-info and timestamp polish issues are
  fixed.
- Web gets refreshed sign-in previews, confirmed sign-out from the account
  dialog, a cleaner empty chat inbox and new-chat flow, safer emoji
  auto-convert, Shorts comment reporting and richer Ask AI answers.
- Seeded feed and Shorts media were regenerated without missing-glyph boxes,
  friend suggestions no longer include staff or leftover test accounts, and new
  RAG depth and Android layering guard tests protect future changes.

See [the release notes](docs/release-notes/v1.2.87.md).

## [1.2.86] - 2026-12-19

- Improve Vietnamese conversation search for questions about places and
  who performed an action. Distinguish missing evidence from failed AI calls.
- Keep background indexing local and clarify how external AI handles
  questions, summaries and translation.
- Android restores the previous answer when regeneration is cancelled,
  ties summaries to the active session and handles partial translations.
- Desktop and web respect the retry delay and keep pending privacy changes
  from being submitted twice.

See [the release notes](docs/release-notes/v1.2.86.md).

## [1.2.85] - 2026-12-19

- Faster message loading across server, web, and Android:
  - Server skips redundant conversation and membership scans during sync,
    history, search, read/delivery receipts, pin lists, and attachment
    downloads; batches V1 sync advisory locks and mutation/reaction probes;
    and reuses caller visibility from already-loaded inbox members.
  - Web lazy-loads off-screen chat images, audio, and video via
    `IntersectionObserver`, skips redundant pin reloads during live STOMP
    delta sync, fetches active and archived inbox lists concurrently, and
    aligns sync batch caps to 50.
  - Android aligns sync watermark batch caps to 50 and refreshes conversation
    pins in parallel when opening a thread.
- Render deployment Blueprint updated to reflect shared Azure Blob Storage
  configuration (`deploy-render.md`, `render.yaml`).

See [the release notes](docs/release-notes/v1.2.85.md).

## [1.2.84] - 2026-12-19

- Choose who can see each new feed post: Everyone, Friends (mutual contacts)
  or Only me. Requires API migration V80. Web and Android show audience
  labels and keep restricted publishing off the public route.
- Android adds a staff notices reader with an unread badge and mark-read,
  sends real friend requests from author profiles, shows a redesigned profile
  with a single accessible toggle target per setting row, and keeps pinned
  messages and Shorts author names readable at large text sizes.
- Chat reaction buttons have larger touch targets and clearer state labels;
  web feed photos load with reserved space, decode-before-swap and retry;
  account identity rows expose sign-in methods clearly.
- Security and reliability: rate-limit wallpaper photo uploads, direct chat
  creation and AI opt-out writes; gate the desktop OAuth loopback relay and
  Android Activity Center launch extras; owners can retract their own
  comments and reactions after losing audience; staff notice acknowledgement
  returns 204. Ask AI now advances its context watermark for RAG-indexed media
  messages (`IMAGE`/`VIDEO`/`AUDIO`/`FILE`), invalidates caches and history
  receipts for pre-existing media conversations (Flyway V79), and reports
  `contextOmitted` for opted-out members whose eligible messages are media.
- Admin audit refresh keeps loaded rows and shows an inline retry; desktop
  offline recovery stops reporting "Still offline" while a retry is in flight;
  Social settings link to account deletion.

See [the release notes](docs/release-notes/v1.2.84.md).

## [1.2.83] - 2026-12-18

- Start Social and Android in light mode after upgrade, keep later theme choices
  and simplify the composer. Share a post link from the web feed.
- Reply and react to comments on both clients. Manage public covers from Android
  and opt into private wallpaper sync. Requires API migrations V77 and V78.
- Preserve focus and scroll position when returning to Social in Chrome.

See [the release notes](docs/release-notes/v1.2.83.md).


- Record authenticated message-monitor rejections before a reveal or timeline
  succeeds. Use verified client IPs for monitoring and recognize the Render
  IPv6 loopback proxy when resolving the Cloudflare client address.

- Block AI crawlers at the Vercel edge (AI Bots managed ruleset) and advertise
  the opt-out in robots.txt, `X-Robots-Tag` and `Content-Signal` headers.
- Add AI-agent policy files (`ai.txt`, `llms.txt`, RFC 9116 `security.txt` and
  its root copy), extend `robots.txt` to coding and crawling agents, serve all
  policy text as `text/plain`, and enforce a Vercel Firewall custom rule that
  denies additional AI agent, coding-assistant and AI-crawler user agents.
- Deepen AI-agent deflection and anti-scanning hardening: bilingual Markdown
  policies (`ai-policy.md`, `security.md`), the `__usage_ai-training` robots
  preference token, disallowed trap paths, edge denial of common
  vulnerability-scanner paths (plus internal `/check.py`), per-IP rate
  limiting on session endpoints, `noindex` on admin/invite/API routes, and
  `site/.vercelignore` so internal tooling such as `check.py` is no longer
  deployed publicly.
- Ask AI blocks explicit prompt-injection questions with
  `notFoundReason=PROMPT_INJECTION` before calling the provider, rejects
  system-prompt/delimiter echoes, and counts blocked attempts in RAG stats.
- Ask AI adds retrieval-only LLM query expansion for long conversations and
  same-language prefilter misses, recovering distant facts asked in another
  language or with different words while keeping the original question.
- Ask AI gives broad recap/summary questions a larger context budget, skips
  expansion for receipt-verified follow-up rewrites, and searches expanded
  queries with a widened lexical term limit.

## [1.2.82] - 2026-12-17

- Match Android Shorts captions to Social web with a two-line preview and
  inline Show more. Tap the caption to expand or collapse it. A new clip
  starts collapsed, while reaction updates preserve the current reading position.

See [the release notes](docs/release-notes/v1.2.82.md).

## [1.2.81] - 2026-12-17

- Default Android and mobile Social to a white canvas. Preserve saved appearance preferences.
- Restore Like on feed posts. Tap to react or remove your choice, hover or hold
  to pick another reaction, or press Down Arrow on the web.
- Show offline friends below active friends on Social home with shared search
  and the same presence visibility rules for both groups.
- Match Android launcher and splash artwork to the NexaChat speech bubble.
- Improve the admin overview, navigation and narrow-screen layouts.
- Close the account panel on backdrop clicks and keep unsaved public profile
  text in memory for the current session.

See [the release notes](docs/release-notes/v1.2.81.md).

## [1.2.80] - 2026-12-17

- Enlarge the NexaChat monogram on a flat speech bubble in the selected accent.
- Mobile web and Android now use a compact floating navigation bar with equal
  touch targets, a highlighted current tab and a circular profile avatar.
  All five destinations, localized accessibility names and unread counts remain.

See [the release notes](docs/release-notes/v1.2.80.md).

## [1.2.79] - 2026-12-17

- Keep the pink plum default on web and Android. Apply saved accents to the logo, send buttons and unread badges.
- Keep the feed in place on narrow screens while active friends refresh after a tab switch.
  Improve navigation, search and composer spacing at large font sizes.
- Post MP4 videos up to 25 MiB on Android and the web. Start group calls directly
  from chat and see Ask AI prompts tailored to the conversation.
- Separate feed controllers, Social stylesheets and Android chat search, calls,
  attachments and translations. Let language choices wrap at large font sizes.

- Ask AI: cross-lingual questions answer in the question's language; recaps,
  action-item questions and natural member-name questions reach the provider;
  paraphrased lookups with a strong majority term overlap are no longer
  rejected by the provider-first prefilter.
- Ask AI: hard follow-ups such as "Mọi người đã thống nhất được những gì?" and
  "Chuyến đi Đà Lạt kéo dài mấy ngày?" now reach the LLM; member names written
  in a question map to the prompt's sender labels so questions about a specific
  person can be answered, and clock times keep their source-hour number so a
  faithful translation is not rejected by numeric grounding.

See [the release notes](docs/release-notes/v1.2.79.md).

## [1.2.78] - 2026-12-16

- Choose reactions from a floating emoji row on messages and posts.
  Hover on the web or press and hold on a touchscreen. Counts appear
  only after someone reacts.

See [the release notes](docs/release-notes/v1.2.78.md).

## [1.2.77] - 2026-12-16

- Open group info on Android or Social to start or join an audio or video room,
  browse shared content and manage notifications, themes and photo saving.
- Search the inbox, hold a conversation for actions, and use the new five-tab
  navigation. Profile settings are grouped by task.
- The default palette uses softer plum and pink tones. Custom colors remain available.

- Chat options on Android and web include per-device colors, wallpaper,
  group photos for admins and confirmed removal from the local inbox.
- Group chat shows the sender's photo and identifies who is typing.
  Large photos are resized before upload where supported.
- Web chat uses the available screen, starts in light mode, keeps the
  composer focused after sending and includes a sticker picker.
- Android suppresses system message and social notifications while a
  screen is visible. Background devices can receive data notifications
  independently of another device's chat focus.

See [the release notes](docs/release-notes/v1.2.77.md).

## [1.2.75] - 2026-12-16

- Android reuses the running app when you open a message notification.
  Web notifications open the conversation in the current session.
- On Android and web, hold and slide to choose a reaction or tap a count
  to see who reacted. **My posts** adds search, edit and delete shortcuts.
- Rounded chat bubbles on both platforms. Web chat displays Android
  stickers and separates quoted messages from replies.
- Tap the flame in an Android direct chat to manage streak reminders.

See [the release notes](docs/release-notes/v1.2.75.md).

## [1.2.74] - 2026-12-16

- Added eight per-device color presets in web Settings and Android Profile.
  They adapt to light and dark modes and preserve custom chat colors.
- Web and Android warn locally about possible scams and exposed credentials or
  identity details. V69 adds a separate high-risk list for administrators.
  New signals expose only the risk category and a random reference by default.
- Web Social now suggests people to connect with and lets you manage invitations,
  hide suggestions and start chats from Friends. Android users can accept or
  decline requests from Activity. Acceptance adds both people to each other's
  contacts and can make their phone numbers visible to each other.
- Added friend request and acceptance notifications, request limits and the
  V68 database migration for invitations and hidden suggestions.
- Improved Web Social tab returns, group creation and narrow layouts for
  feed filters, account details and registration.
- Improved Android group selection, large-text sign-in and Short Videos layouts,
  contact heading accessibility and update cancellation when leaving a screen.
- Separated web chat event handling, data loading and navigation. Android
  Activity now keeps pagination and invitation state in a ViewModel and maps
  transport data to immutable rows in a repository.

See [the release notes](docs/release-notes/v1.2.74.md).

## [1.2.73] - 2026-12-16

- Web Social UX polish (#581):
  - Converted message action menus and reaction pickers into zero-footprint floating
    popovers (opening upward on bottom rows, hiding actions while picking emojis,
    and cleaning up state on outside click or Escape).
  - Stabilized tab switches and foreground resumes by reserving scrollbar gutter,
    skipping redundant config DOM re-renders on `visibilitychange`, and only
    re-rendering message threads returning from Feed when STOMP or delta sync marked
    them dirty.
  - Tailored Ask AI suggestion chips for direct chats (media/links/latest peer
    activity) versus group discussions.
  - Added a Create Group flow (`#chat-group-btn` / `#chat-group-panel`) wired to
    `POST /chat/conversations/group` with member search, chips, validation, and
    auto-open.
- Android UX and real-time sync fixes (#577, #578, #580):
  - Kept the Inbox empty state visible below the collapsing `AppBarLayout` header
    and filtered tabs (#580).
  - Improved two-device real-time sync consistency and inbox row behavior (#578).
  - Fixed Android conversation settings layouts and large-font empty states (#577).

See [the release notes](docs/release-notes/v1.2.73.md).

## [1.2.72] - 2026-12-15

- Added shared two-sided conversation wallpapers: presets and custom photos with
  background dimming, synchronized live across Android, Web Social and Desktop;
  retention cleanup and backups cover wallpaper images.
- Android: improved media, sticker and Ask accessibility and gestures; protected
  post and note drafts with discard/remove confirmations; kept uploads and photo
  selections consistent; fixed login field reveal and language-dependent
  timestamps. Multi-photo feed carousels now survive reactions and comments, and
  Short Videos restores loaded clips after rotation.
- Web Social and Desktop show a notice when a newer release is available,
  linking to the official download page; dismissing it snoozes that release for
  24 hours.
- Hardened calls and privacy: web call sessions ignore E2EE invites, caller
  identity and setup deadlines are enforced, missing call configuration fails
  closed, camera swaps stay within their call, and large-group speaker matching
  distinguishes similar names. Enabling E2EE now ends active live-location
  sessions.
- Admin sign-out now revokes rotated refresh tokens even when the tab closes.
- Rebalanced the Render JVM memory split to 50% heap / 192m metaspace after production `OutOfMemoryError: Metaspace` restarts on 2026-12-15; documented the Render exit codes, monitoring and larger-plan path.

See [the release notes](docs/release-notes/v1.2.72.md).

## [1.2.71] - 2026-12-15

- Fixed Android startup with databases encrypted by early development builds. Preserve the existing file and local drafts when upgrading.
- Improved Android sign-in feedback, large-text layouts and summary navigation. Long scheduled messages can be expanded in place.
- Ask AI on web and desktop can load older sources without losing a draft. Answers clear when history shows a recalled source, and sign-out clears private chat details.
- Fixed rejected summaries when the AI returned extra valid list items. Kept encrypted locations private after chat encryption is switched off.
- Tightened Google sign-in checks for admin access, added rate limits and upgraded the server to Spring Boot 4 with no remaining Maven advisory exceptions.

See [the release notes](docs/release-notes/v1.2.71.md).

## [1.2.70] - 2026-12-14

- Added conversation-scoped Ask AI in Web Social and Desktop with per-message source cards, jump-to-message focus, and live invalidation on message edits or deletions.
- Added an in-sheet summary language picker (`Auto`, `English`, `Vietnamese`), wrapping scope chips, and one-tap recent-20 fallback on Android, and kept the newest Ask AI answer visible above long citation lists.
- Strengthened server cross-language summary prompts so requested output languages are honored reliably.
- Added direct x64 Windows/Linux installer buttons on `/download.html` and improved mobile Admin Console active-tab reveal, 200%-text RAG counter wrapping, and skip-link placement.

See [the release notes](docs/release-notes/v1.2.70.md).

## [1.2.69] - 2026-12-14

- On Android, translating a message that is already in your chosen language now says so instead of repeating the same text.
- Summaries requested in a language different from the chat are written by AI in that language when AI is enabled; local summaries report the language of the quoted lines.
- The Admin Console navigation shows every page on phones, and the console opens in Vietnamese when the browser uses Vietnamese.

See [the release notes](docs/release-notes/v1.2.69.md).

## [1.2.68] - 2026-12-14

- Fixed a group chat issue where Ask AI could reuse another member’s answer and address the wrong person as “you”.
- Improved retrieval of older messages when the question and chat use different languages.
- On Android, kept the latest Ask AI source in view when typing a follow-up and clarified outgoing video calls on screen and in notifications.
- Refined Android message spacing, large-text chat headers, profile actions and password reset instructions.

See [the release notes](docs/release-notes/v1.2.68.md).

## [1.2.67] - 2026-12-14

- Ask AI can now cite individual messages when the same person sends several in a row, including older messages in long chats.
- On Android, opening an Ask AI citation leaves room above the original message so the toolbar doesn't hide its first line.
- Updated OpenTelemetry on the server and the tools used to build the Admin Console, package the desktop app and test Firebase rules. The Firebase rules tests now require Node.js 22 or later.

See [the release notes](docs/release-notes/v1.2.67.md).

## [1.2.66] - 2026-12-13

- Ask AI names people in answers instead of anonymized sender labels.
- Tidied Android chat, attachments, notes and Ask AI sources on small screens and with large text.
- Kept NexaChat Social settings and notification panels on screen on phones, and clarified password and empty-inbox text.
- Patched vulnerable server dependencies.

See [the release notes](docs/release-notes/v1.2.66.md).

## [1.2.65] - 2026-12-13

- Made Ask AI templates editable on Android and improved the layout on small screens with large text.
- Improved Vietnamese answers about event locations and task assignments.
- Fixed a connection issue that could delay new messages after switching Android accounts.

See [the release notes](docs/release-notes/v1.2.65.md).

## [1.2.64] - 2026-12-13

- Simplified mobile web conversations and kept drafts, media and location confirmations tied to the correct thread.
- Fixed Android live sharing and QR navigation during interruption, account recovery and call cleanup.

See [the release notes](docs/release-notes/v1.2.64.md).

## [1.2.63] - 2026-12-12

- Eliminated a presigned-upload finalization race and prevented account-deletion lock-order deadlocks; moved note storage I/O and BCrypt hashing outside DB transactions and bounded `LinkPreviewService` TCP/TLS deadlines.
- Hardened Android splash/bubble deep-link routing, Camera2/OpenGL teardown, live-location serialization, and session-fenced preference queues.
- Guarded duplicate email-link and location-dialog state in Web Social, resolved Electron permission origins strictly, and updated backup/CI hygiene gates.

See [the release notes](docs/release-notes/v1.2.63.md).

## [1.2.62] - 2026-12-12

- Enforced fail-closed `/api/v1/files/**` authorization, verified-email-only admin elevation, ReDoS-safe alert regexes, and group admission fences across message edits/deletes.
- Isolated Android conversation caches and background services by account session and routed signed-out `/user/` QR deep links cleanly through login.
- Cleared prior session state on Web Social account switches and skipped session restore in Google OAuth popups.

See [the release notes](docs/release-notes/v1.2.62.md).

## [1.2.61] - 2026-12-12

- Enforced 48dp touch targets on Android feed reaction pills and ensured TalkBack labels stay synchronized on the feed activity bell.

See [the release notes](docs/release-notes/v1.2.61.md).

## [1.2.60] - 2026-12-11

- Eliminated N+1 per-conversation query fan-out on multi-watermark `POST /api/v1/sync` and blocked raw `notes/*` paths on `/api/v1/files/**` with `403`.
- Scoped bilingual copy on `site/404.html` via `html[data-lang]`.

See [the release notes](docs/release-notes/v1.2.60.md).

## [1.2.59] - 2026-12-11

- Extended rate limiting across attachment, feed, link preview, and Firebase routes, tightened input validation, and sorted multi-image lock acquisition order in `FeedService`.
- Hardened Android view teardown safety, added sheet insets/retry states, and prevented action-button clipping on `320dp` screens.
- Guarded Shorts keyboard shortcuts, restored focus on post action dialogs, and wrapped narrow-viewport Web Social headers cleanly.

See [the release notes](docs/release-notes/v1.2.59.md).

## [1.2.58] - 2026-12-11

- Added `RagReranker`, full-candidate BM25 scoring, fallback LLM cascade, and BCP-47 tag parsing in `SummaryLanguage`.
- Normalized Android Ask AI language requests to `"AUTO"` and added Regenerate and Helpful/Not helpful feedback actions.
- Fixed `#lang-en` footer link visibility in `site/style.css` and `Escape` handling in Web Social Shorts comments.

See [the release notes](docs/release-notes/v1.2.58.md).

## [1.2.57] - 2026-12-11

- Updated `RetentionFeedCleaner` for carousel attachments, improved LLM `json_object` fallback formatting, and bounded `ActivityController.markRead`.
- Improved Android in-app APK downloads, MIME inference fallbacks, and Shorts author chat navigation.

See [the release notes](docs/release-notes/v1.2.57.md).

## [1.2.56] - 2026-12-11

- Fixed Public Feed toolbar activity bell tinting and stacked Shorts right-rail actions cleanly on Android.

See [the release notes](docs/release-notes/v1.2.56.md).

## [1.2.55] - 2026-12-10

- Preserved EXIF orientation for Android chat wallpapers and refined image/video bubble timestamps and duration badges.
- Redesigned Web Social navigation (desktop underline tabs + mobile bottom bar), feed filters, and TikTok-style Shorts player.
- Enforced structured output schemas for LLM conversation summaries.

See [the release notes](docs/release-notes/v1.2.55.md).

## [1.2.54] - 2026-12-10

- Shipped Activity Center, 24-hour Note Stories with `CLOSE_FRIENDS` support, multi-photo feed carousels, 10-photo chat albums, 720p video compression, stickers, and chat bubbles.
- Upgraded Ask AI with hybrid FTS + vector RRF retrieval, sender/time citations, and authenticated WebRTC TURN support.

See [the release notes](docs/release-notes/v1.2.54.md).

## [1.2.53] - 2026-12-09

- Added Zalo-style location sharing across Android, Web, and Desktop with OpenStreetMap picker, static map thumbnails, and ephemeral live-location sharing.
- Added authenticated OSM tile/Nominatim proxies and memory-only live-location fan-out on the server.

See [the release notes](docs/release-notes/v1.2.53.md).

## [1.2.52] - 2026-12-07

See [the release notes](docs/release-notes/v1.2.52.md).

## [1.2.51] - 2026-12-07

See [the release notes](docs/release-notes/v1.2.51.md).

## [1.2.50] - 2026-12-06

See [the release notes](docs/release-notes/v1.2.50.md).

## [1.2.49] - 2026-12-05

See [the release notes](docs/release-notes/v1.2.49.md).

## [1.2.48] - 2026-12-05

See [the release notes](docs/release-notes/v1.2.48.md).

## [1.2.47] - 2026-12-05

See [the release notes](docs/release-notes/v1.2.47.md).

### Fixed

- AI summary, Ask and translation re-check the requester's current access, block
  edges and source permissions before reusing cached context; peer-suppressed
  messages no longer reach AI surfaces.
- Google sign-in requires a valid token expiry and re-checks the active identity;
  session refresh is fenced by the active session.
- Admin proxy CSP and the Ask API contract are aligned.
- Android and desktop show clearer recovery states: the desktop app recovers from
  renderer crashes, and its offline page follows the system light or dark theme.
- The download page opens NexaChat Web App from its primary action on iPhone
  and iPad.
- Social sign-up tabs work with arrow keys. Switching languages keeps the
  current form draft and preserves shared links.
- Social sign-in errors are translated instead of showing raw message keys, and
  the Notes panel no longer blanks when a label is missing.
- Android leaves rejected messages available for an explicit retry and waits
  for a WebSocket response before attempting fallback delivery.
- Android requests session revocation before clearing local credentials on
  sign-out.
- Android Feed can render the first reaction without closing, and Short
  videos honor a reverse swipe while the next clip is loading.
- Android containers no longer announce a generic description over their
  children, and the app appears in the system per-app language settings (en/vi).
- Android settings rows keep a single-line title and value at large text sizes.
- Render auto-deploy is disabled and the service health check uses readiness;
  the keep-warm workflow pings readiness through the public domain.

## [1.2.46] - 2026-12-03

See [the release notes](docs/release-notes/v1.2.46.md).

### Changed

- Improved the Android video call screen with clearer waiting and unavailable
  video states, visible controls while reconnecting, and accessible microphone,
  speaker, and camera states.

### Fixed

- The first tap or Enter press that reveals hidden call controls leaves the
  call settings intact. A focused control remains available for keyboard use.

## [1.2.45] - 2026-12-02

See [the release notes](docs/release-notes/v1.2.45.md).

### Added

- Synced Web Messenger with STOMP 1.2 real-time events, polling fallback,
  typing indicators, read/delivered receipts, reactions, replies, edits, recalls,
  and authenticated image, audio, video, and file attachments inside
  `site/social/`.
- Electron desktop application (`desktop/`) for macOS, Windows, and Linux with
  origin/permission restrictions, system tray, unread badge sync, and strict
  offline recovery.
- Standalone iOS Web App (PWA) manifest and icons plus OS-aware platform
  detection and verified checksum downloads on the download page.

### Fixed

- Web Messenger wire contracts for sync watermarks, user search (`email`,
  `phone`, `q`), paginated message history, suggested contacts, per-thread draft
  and composer state isolation, optimistic message deduplication, history cursor
  preservation, and STOMP handshake error recovery.
- Desktop Electron preload execution under `sandbox: true`, exact local offline
  URL verification, dynamic Messenger labels across language switches, and
  Render WebSocket CORS origin fallback.
- Android lifecycle, FCM wake-lock, `AiConsentRepository` active-call visibility
  sync, and readable login/register labels at large font sizes.
- Desktop release workflow concurrency, version alignment from release tags, and
  draft staging so public releases always include signed Android APK assets.

## [1.2.44] - 2026-12-02

See [the release notes](docs/release-notes/v1.2.44.md).

### Added

- Web Social registration by email OTP or phone, forgotten-password recovery,
  phone/email/Google linking, account settings, and a QR pairing card.
- Persistent web Social sessions through an HttpOnly refresh cookie.
- Development OpenAPI/Swagger endpoints (disabled in production).

### Fixed

- A password change no longer signs out the sessions it kept when another
  device retries an already revoked refresh token.
- Cookie session rotation is serialized across browser tabs.
- Disabled Google endpoints answer 404 before request validation.
- Web Google sign-in is hidden and gated until the OAuth client is configured.
- Social touch targets are at least 48px.
- Android chat header, inbox compose-button clearance, large-text settings row,
  multi-line note editor, and untruncated compact buttons.
- Firebase lease sweep failure logging and Render sweep cadence.


## [1.2.43] - 2026-12-01

See [the release notes](docs/release-notes/v1.2.43.md).

### Changed

- Android keeps the chat title, subtitle, and avatar stable during updates that
  leave the header content unchanged.
- The website and Web Admin load the font subsets used by the current language,
  reducing the initial font download on Vietnamese screens.
- Message sync v2 reads the conversation cursor bounds and highest message
  sequence in the same database snapshot, removing a separate query per
  conversation.

## [1.2.42] - 2026-11-30

See [the release notes](docs/release-notes/v1.2.42.md).

### Changed

- Android Short videos use a full-width portrait player with vertical swipe
  navigation, tap-to-pause and a caption overlay.
- The website introduces the Android APK and Web Social separately. Social
  and Admin use clearer typography and controls at narrow widths.

## [1.2.41] - 2026-11-30

See [the release notes](docs/release-notes/v1.2.41.md).

### Fixed

- Android Social shows the empty search result directly below the search field,
  including while the keyboard is open. Clearing the query restores the feed.
- The Social search field, typed query, and clear button stay visible on
  Android 8.0.
- The Find people shortcut in Inbox stays visible on Android 8.0.

## [1.2.40] - 2026-11-30

See [the release notes](docs/release-notes/v1.2.40.md).

### Changed

- Android creates a shared location or contact card when the matching message
  content is shown.
- Web Social groups feed search, filters, and access to Short videos. Android
  keeps long Short videos captions scrollable at large text sizes.

### Fixed

- Web Social clears outdated results when the feed filter changes.
- The Web Short videos viewer keeps the current clip and its playback position
  when loading the next clip fails and offers Retry.

## [1.2.39] - 2026-11-30

See [the release notes](docs/release-notes/v1.2.39.md).

### Changed

- Opening an Android conversation reuses the initial Inbox refresh.
- Android creates a message's translation panel when there is translation state to show.
- Sync reuses reaction locks already held for conversations that are up to date.

## [1.2.38] - 2026-11-29

See [the release notes](docs/release-notes/v1.2.38.md).

### Added

- Report a visible 24-hour Note from Android Inbox, Android Social or Web Social.
- Web Admin can filter and assign short-video reports, moderate reported Notes,
  and pause short-video visibility independently of video uploads.

### Changed

- Editing an Android chat draft updates the affected Inbox preview.
- Web Social fetches images near the visible area and reserves space for
  images with known dimensions.
- Sync v2 skips the message read for an up-to-date cursor and still checks
  for reaction updates.

## [1.2.37] - 2026-11-29

See [the release notes](docs/release-notes/v1.2.37.md).

### Added

- Watch eligible MP4 videos up to 90 seconds and 4 MiB in Short videos on
  Android and Web Social. On Android, share a clip as a chat draft or open
  its original Social post. Videos become unavailable when deleted or when
  viewing access is lost.

### Changed

- Web Admin shows VI and EN directly and keeps the sign-in fields intact
  when switching languages.

## [1.2.36] - 2026-11-29

See [the release notes](docs/release-notes/v1.2.36.md).

### Added

- Write one 24-hour Note for Everyone or Friends in Android Inbox,
  Android Social and Web Social. Eligible viewers can reply in private chat.

## [1.2.35] - 2026-11-29

See [the release notes](docs/release-notes/v1.2.35.md).

### Fixed

- The Android group invite screen hides the preview card until group details
  are available. The sign-in instruction uses the normal guidance color and
  the app automatically returns to the same invitation after sign-in.

## [1.2.33] - 2026-11-28

See [the release notes](docs/release-notes/v1.2.33.md).

### Fixed

- Web Admin preserves unsaved Social announcement fields and switches when a
  version conflict is followed by repeated reload failures. After a successful
  Retry, untouched fields pick up the server values and actions use the latest
  settings revision.

## [1.2.32] - 2026-11-28

See [the release notes](docs/release-notes/v1.2.32.md).

### Added

- Social posts and comments can now be edited by their authors, displaying an
  `(edited)` indicator (`editedAt`), alongside accent- and case-insensitive
  keyword search, author profile views and post filtering, a multi-emoji
  reaction picker, optional report details, and author avatars.
- Social video and attachment endpoints support HTTP `Range` byte-range
  streaming (`206 Partial Content` / `416 Range Not Satisfiable`), and the web
  proxy forwards same-origin author profile and file requests with `no-store`
  cache protection.
- Web Social and new video uploads remain disabled by default until enabled by
  an administrator.

### Changed

- Unified the Tonal Plum light and dark palette, typography, and component
  styling across Android Feed, Social Web, Join, and Admin Web, including a
  light/dark theme toggle on Social Web and targeted updates that preserve
  video playback and comment drafts.

### Fixed

- Ask handles conversational Vietnamese questions about what a named person
  said, where or when something happened, and how many items are needed. It can
  use times and counts written in words.
- Tapping a citation opens the original message. Ask abstains when a fact is
  missing or contradictory, or when its only source was recalled or excluded
  from AI processing.
- Admin Web hides the `/social` settings navigation from moderators with a
  localized admin-only notice, retains unsaved draft changes per field on
  settings version conflicts, shows inline title/body validation errors, and
  fixes reported-video preview playback.
- Backend API endpoints reject NUL bytes cleanly with `400 VALIDATION_FAILED`,
  release database connections before streaming feed media from object storage,
  set explicit `Cache-Control: no-store, private` headers on `/api/v1/files/**`,
  and block non-sender reads of attachments on peer-suppressed messages.

## [1.2.31] - 2026-11-28

See [the Android release notes](docs/release-notes/v1.2.31.md).

### Fixed

- Ask answers Vietnamese place questions about a named person's own statement
  and opens the original message.
- Ask can use a confirmed reservation that gives the event date. It keeps
  abstaining when the mentioned date belongs to the booking itself or the
  available information is incomplete or contradictory.

## [1.2.30] - 2026-11-28

See [the Android release notes](docs/release-notes/v1.2.30.md).

### Fixed

- Ask grounds answers in source messages and abstains when conflicting facts
  remain unresolved. Citations still open the original message.
- Summary honors the explicit Local mode and preserves it when refreshing or
  changing the time range.
- Manual message translation allows more time for a slow response and shows a
  timeout message that allows retrying.
- Web Admin fits the moderation feed on narrow screens, restores keyboard focus
  when dialogs close, and clears incomplete sign-in sessions when staff
  verification fails.

## [1.2.29] - 2026-11-27

See [the Android release notes](docs/release-notes/v1.2.29.md).

### Changed

- In an active video call, the peer name, duration, and action row hide together
  after a short pause. The first tap brings them back. Reconnection keeps the
  actions available, including Hang up.
- The video action row has a dedicated front/rear camera button next to the
  camera on/off button. The preview mirrors the front camera and shows the
  rear camera in its natural orientation.

## [1.2.28] - 2026-11-27

Android release focused on call recovery, offline chat, and navigating to
message sources. See [the release notes](docs/release-notes/v1.2.28.md).

### Changed

- The peer name and video call duration appear at the top of the screen,
  leaving the center clear for video.

### Fixed

- Android restores incoming video rendering in one-to-one calls and recovers
  remote video when connectivity returns.
- Chat preserves pending attachments and drafts across app restarts. It sends
  queued attachments in order after reconnecting and clears the history retry
  banner once history loads successfully.
- Ask and Summary citations navigate to the source message, with accessibility
  focus restored after the jump. The inbox fits larger text.
- The server rejects revoked access tokens across REST and realtime and checks
  current conversation membership before sending push notifications. New
  regression coverage checks member-only attachment downloads.

## [1.2.26] - 2026-11-25

Android release focused on immersive in-call controls. See
[docs/release-notes/v1.2.26.md](docs/release-notes/v1.2.26.md).

### Added
- Android: during live video calls the control row auto-hides after a few
  seconds without touches and any tap reveals it again — the immersive
  WhatsApp/Google Meet/FaceTime pattern. The revealing tap never triggers a
  hidden button, controls use INVISIBLE rather than GONE so the layout never
  jumps, and voice calls plus ringing/terminal phases always keep controls.


## [1.2.25] - 2026-11-25

Android + server release focused on 1-to-1 voice/video calling. See
[docs/release-notes/v1.2.25.md](docs/release-notes/v1.2.25.md).

### Changed
- Android: in-call controls are now circular icon-only buttons in the style of
  WhatsApp/Google Meet/FaceTime — no more labels breaking on narrow screens;
  accessibility descriptions unchanged.
- Android: the reconnecting state renders a live "Reconnecting…" model with
  full controls (EN/VI) instead of a false terminal "Ended" screen, and
  back-press no longer finishes a live call.

### Fixed
- Server + Android: server call-error frames now carry call attribution
  end-to-end — mid-call blocks end the media session instead of hanging it,
  and rejected INVITEs no longer ring into phantom sessions.
- Android: only the original offerer restarts ICE after a simultaneous
  reconnect, removing the SDP glare that tore down healthy calls.
- Android: a signaling drop during CONNECTING shares the reconnect grace
  instead of killing the call; stranded media starts are re-driven on resume
  and media that connected during the blip resumes straight into ACTIVE.
- Android: answering video as voice-only stops the caller's capture and
  preview, and re-enabling the camera on a dead video m-line no longer shows
  a lying camera-on state.
- Server: a startup reconciler closes call rows orphaned by a restart into
  constraint-valid terminal states, filtered by boot time.

## [1.2.24] - 2026-11-25

Server + Android + admin-web release. See
[docs/release-notes/v1.2.24.md](docs/release-notes/v1.2.24.md).

### Added
- Android: a one-line provenance note under the summary header explains how a
  summary was produced — saved copy, backup model, external AI off or
  unavailable, or messages omitted by sender opt-out (EN/VI).
- Server: additive typed Ask outcome metadata — `notFoundReason`,
  `degradationReason`, `retryable`, `retryAfterSeconds`, provenance and
  extraction details; deep-history evidence loads through bounded sequence
  windows.
- Admin web: RAG health panel on the System page backed by the new
  admin-guarded `GET /api/v1/admin/rag/stats`; SVG navigation icons, a shared
  theme toggle, skip-to-content link, per-page blurbs and operator display
  name (EN/VI).
- Site: stable `nexachat-latest.apk` download asset with checksum, guarded by
  a `site/check.py` regression gate.

### Fixed
- Server: compositional RAG lookup questions require term evidence for every
  essential component, closing wrong-answer holes such as
  "satellite deployment window" while legitimate scoped multi-message
  synthesis still answers.
- Server: end-to-end Ask deadline returns retryable TIMEOUT instead of false
  NOT_FOUND; the post-edit/recall context race recomputes once or reports
  CONTEXT_CHANGED; extractive answers are minimal spans with citation
  precision improvements.
- Server: AI summary consent is re-read immediately before every outbound
  call — retries, cloud fallback and the local-server model — so a mid-flight
  revocation cancels the next call without counting as a provider failure.
- Server: sharper summary prompts — settled-vs-open overviews, non-repeating
  key points, stricter decision/action-item/question criteria and more
  natural Vietnamese output.
- Android: Ask threads stop re-inflating per keystroke and survive sheet
  dismissal in-session; the Local chip no longer revokes account-wide AI
  consent; consent-save failures surface a snackbar; action-item checkbox
  state survives rebinds/rotation; out-of-window citations jump via
  seq-aware paging.
- Admin web: operations remediation — working deep links, honest 5xx labels,
  polling queues with manual refresh, correct modal focus trapping, mobile
  table columns, confirm-on-unhide, success toasts and contextual empty
  states.
- Site: bilingual pages render one language at a time; web account deletion
  splits independent VI/EN forms.

## [1.2.23] - 2026-11-25

Server + Android release. See
[docs/release-notes/v1.2.23.md](docs/release-notes/v1.2.23.md).

### Added
- Android: Ask citation jumps can load a bounded history window around a cited
  message `seq`, making deep evidence reachable in long conversations without
  linear paging.

### Fixed
- Server: external embedding consent is re-checked immediately before vendor
  calls; revoked consent falls back to internal lexical embeddings.
- Server: non-interrogative narrow prompts require retrieval evidence before
  answering, preventing unsupported inference from imperative/declarative
  prompts.
- Server: concurrent LLM answer generation is fairly bounded with configurable
  concurrency/wait settings and a separate rejection metric.
- Tests: multilingual negative RAG benchmark catches hallucination and
  unsupported-answer regressions.
- Ops: `keep-warm.yml` passes `GH_REPO` to `gh issue` commands so production
  alert automation can open/close issues reliably.

## [1.2.22] - 2026-11-25

Server + Android release. See
[docs/release-notes/v1.2.22.md](docs/release-notes/v1.2.22.md).

### Added
- Server: lookup answerability evidence gate (`lexical-answer-min-coverage`
  and `vector-answer-threshold`) requires lexical term coverage or calibrated
  vector support before lookup questions reach extractive or LLM answering.
- Server: OpenAI-compatible array input and Gemini `batchEmbedContents`
  batching with shape fallback, outage non-multiplication, and bounded
  external lazy indexing (`external-lazy-limit`, default 32) keyed per
  `(message_id, model)` (migration `V48`).

### Fixed
- Server: immediate `message_embeddings` purge across all models when a
  message is recalled, expires, or is edited; valid LLM abstentions are
  treated as healthy output instead of triggering retryable fallback.
- Android: clarify Ask offline/E2EE failure copy; deduplicate Ask status
  message mapping; guard `WebRtcMediaEngine.switchCamera()` and marshal
  `onCameraUnavailable` onto the main thread (`postToMain`); label
  whole-row settings switch containers including `amoledBlackRow` (`#254`,
  56/56 `accessibility-sweep` pass on API 36).
- Docs & ops: Harden `keep-warm.yml` (`set -euo pipefail` + auto-close
  recovery), trim redundant `/admin` Vercel headers, align `render.yaml`,
  runbooks, and `V48` schema references.

## [1.2.21] - 2026-11-24

Server + Android release. See
[docs/release-notes/v1.2.21.md](docs/release-notes/v1.2.21.md).

### Added
- Server: AI answers are bound to a conversation context revision
  (`ai_context_version`, migration `V47`); message writes, opt-outs and
  e2ee changes invalidate stale Ask/Summary cache entries, and
  consent/exclusion reads serialize under `FOR SHARE`.

### Performance
- Server: ~35% lower median realtime latency — cached per-frame token
  validity probe (authoritative revocation fence unchanged), dedicated
  STOMP executor pools, one JSON parse per delivered frame, batched FCM
  token loading, and `UPDATE...RETURNING` change-version allocation.

### Fixed
- Android: mute-forever toast shows the correct label.
- Server: retention tombstone purge and account-deletion AI scrub lock
  conversations parent-first, removing a V47 deadlock pairing.

## [1.2.20] - 2026-11-23

Android-only patch release. See
[docs/release-notes/v1.2.20.md](docs/release-notes/v1.2.20.md).

### Fixed
- Android: inbox clears stale conversation rows inside the same identity
  change, so a partial wipe can no longer publish the previous account's
  conversations under the new session's launcher shortcuts.

## [1.2.19] - 2026-11-23

Server + Android release. See
[docs/release-notes/v1.2.19.md](docs/release-notes/v1.2.19.md).

### Added
- Server + Android: edit a pending scheduled message's text or send time
  (`PATCH /api/v1/conversations/{id}/scheduled-messages/{scheduledId}`),
  author-scoped and guarded by the same claim lease as cancel; an
  expired-lease edit also releases the stale claim.
- Android: launcher shortcuts for up to 4 top conversations (pinned first),
  re-validated on open and cleared on session end.
- Android: optional pure-black (AMOLED) dark theme.

### Fixed
- Android: keyboard/D-pad/TalkBack traversal reaches every inbox header
  control, including from a collapsed header.

## [1.2.18] - 2026-11-23

Server + Android release. See
[docs/release-notes/v1.2.18.md](docs/release-notes/v1.2.18.md).

### Added
- Server + Android: scheduled messages — long-press Send to schedule a
  text draft for later (60 s minimum lead, up to 365 days); the chat menu's
  "Scheduled messages" sheet lists pending and failed sends and cancels
  pending rows. Server dispatches through the ordinary send path with a
  claim/lease queue, per-sender throttle, 50-pending cap per conversation
  and clear failure codes; scheduling is refused in E2EE chats.
- Android: the inbox header collapses as the conversation list scrolls on
  short screens and re-expands on a downward scroll, filter selection, or
  a header control regaining focus.
- CI: each GitHub release now attaches a signed `app-release.aab` plus
  checksum for the Play upload alongside the APK.

### Fixed
- Server: session revocation no longer retries forever for users without a
  Firebase Auth record (`user-not-found` is now terminal, ending a ~48/hour
  production warning loop).
- E2E a11y oracle: controls flush with a screen or scrollable edge are no
  longer misreported as clipped small touch targets; only a containing
  scrollable marks an axis clipped, preserved axes stay reported, and
  skipped findings remain auditable in journey evidence.

## [1.2.17] - 2026-11-23

Server + Android release. See
[docs/release-notes/v1.2.17.md](docs/release-notes/v1.2.17.md).

### Added
- Android: "Ask this chat" sits on the conversation toolbar (hidden for
  end-to-end encrypted chats); the Ask sheet offers starter questions and
  keeps the Q&A thread so a follow-up does not wipe the previous answer. The
  server accepts optional `priorTurns` context and skips the semantic cache
  for follow-ups.
- Android: unsent composer text is kept as a draft (Room v22) and the inbox
  shows a `Draft:` preview until it is sent.
- Mark a conversation as unread or read from the inbox long-press menu; the
  server rewinds only your own read position and does not broadcast a read
  receipt.
- Android: every empty state has a title plus a next-step hint; login and
  register show the product tagline.
- Server: a shared per-account failed-sign-in budget (`429 SIGN_IN_LOCKED`
  with `retryAfterSeconds`, `NEXACHAT_AUTH_SIGN_IN_BUDGET_*`, defaults 10
  failures per 900 s).

### Changed
- Android: below 360dp the chat toolbar moves video calls into the overflow
  menu, inbox filter chips wrap to a second row and the contacts letter rail
  hides; the inbox menu offers Feed and Starred messages; the Active-now strip
  hides when nobody is online.
- Android: deleted messages render as outlined, italic tombstones and are
  announced by screen readers; replies to a deleted message quote the deleted
  label.
- Sync: v2 change pages grow to 200 rows for continuation pages (server
  `SYNC_V2_CHANGE_PAGE_MAX` 50 → 200; older clients are unaffected).

### Fixed
- Android: the inbox header (toolbar, search pill, Active-now strip and
  filter chips) now scrolls away with the conversation list and returns on
  scroll up, so short screens show more than a few rows; it still expands
  when a filter is picked or a conversation is restored to the top.
- Server: a sign-in that lands in the same second as "sign out everywhere"
  or a refresh-reuse revocation no longer receives an access token that is
  already revoked; parsed access tokens are validated against the same clock
  that minted them.
- Android: live messages, send acknowledgements and chat screens no longer
  stall while a fresh install runs its first sync drain.
- Android: a conversation missing from one sync page no longer has its local
  history wiped; a conversation removed mid-page is skipped instead of
  restarting the whole drain, and inbox prunes wait for an active drain.
- Android: a stale-session empty sync page is now ignored like a non-empty
  one, and a sent message can no longer reappear as a draft.
- Android: the Undo and Retry actions on inbox, chat and feed snackbars are
  no longer hidden behind the floating action button, so Undo after
  archiving a conversation is tappable again.
- Android: the Dark theme chip on the profile screen is no longer cut off
  when the system font size is set large; the theme chips now wrap to a
  second line.
- Android: choosing "Not now" on the AI summary consent prompt no longer
  reopens the prompt immediately, retrying a failed question keeps any new
  text you already typed, the sheet scrolls to show each new answer, and
  the question-length counter is announced by screen readers.
- Android: a half-written message is saved as a draft as soon as you leave
  a chat instead of only when the screen fully closes, so switching away
  quickly no longer loses it.
- Android: the unread badge can no longer go negative or lose newly arrived
  messages when marking a conversation read or unread fails at the same
  moment a message arrives.
- Android: the avatar in a chat header is easier to tap: its touch area is
  now at least 48dp while the picture stays the same size.
- Android: Undo after archiving a conversation brings the conversation back
  to the inbox right away instead of waiting for the next refresh.
- Android: snackbars with an Undo action stay on screen longer, so the Undo
  button is reachable before the message disappears.

## [1.2.16] - 2026-11-21

Server + Android release. See
[docs/release-notes/v1.2.16.md](docs/release-notes/v1.2.16.md).

### Added
- Website: a new bilingual landing page for nexachat.io.vn with the main
  features, app screenshots and a download button.
- Choose what a conversation summary covers: unread messages, the last 20, 50 or
  100 messages, or today. Today follows the device time zone and covers exactly
  the local calendar day.
- The summary names the scope, the day and zone it covers, and whether the local
  engine or the external AI wrote it.
- Chat streaks: a direct-chat streak counts the days both members messaged,
  and a per-user check-in streak counts days the app was opened and used.
  Streaks survive one missed day per week and can send an opt-in daily reminder
  push (`streakReminders` setting). The inbox shows the current count and an
  at-risk flag; days are measured in the server's configured streak zone.
- Public feed: a plaintext feed of posts with optional images, comments and
  emoji reactions visible to every signed-in account. Authors can delete their
  own posts and comments; posts and comments can be reported for abuse.
- Admin console: a `/feed` moderation page lists feed reports and lets staff
  hide/unhide posts and comments (reason required) and resolve reports as
  reviewed or dismissed.
- Live E2E journeys for feed moderation, AI privacy (RAG ask/opt-out/translate),
  groups privacy (rejoin visibility, disappearing, blocks, E2EE devices) and
  admin console/streaks, with a sequential runner.
- Device E2E harness: stable emulator journeys for sign-in, send/receive,
  call injection, polls/reminders, archive/labels and an offline-sync journey
  covering queued sends surviving process death, reconnect delta sync,
  large-inbox paging, edit/recall/reaction reconcile and account switching;
  plus disposable-stack (`--dstack`) mail/OTP and account-deletion journeys
  and an accessibility sweep oracle.
- `ai_privacy_e2e` gains refund-on-provider-failure and revoke-mid-batch
  scenarios, and a real rollback IT (`TranslateTxRollbackIT`) proves the
  translate transaction boundary on Postgres.

### Changed
- Admin console: light and dark themes apply on every page including sign-in,
  tables stay usable on a phone (low-priority columns hide, actions stay
  reachable), controls are at least 44 px tall, filters have visible labels,
  empty and error states offer a next step, and a degraded service shows as
  degraded instead of down.
- A scope with fewer than five messages reports how many it found and offers
  another scope instead of quietly widening the range.
- Cached summaries are keyed by scope, count, day, zone and AI consent, and a
  cached result is replayed only while its citations still resolve.

### Fixed
- Conversation summaries now re-check AI consent once more right before the
  external AI call, so a consent withdrawn while the request was in flight —
  or while waiting on an identical in-flight summary — is never sent to the
  provider; the request quietly falls back to the built-in engine instead.
  A summary the built-in engine wrote is also no longer rejected when consent
  changed during generation, since nothing left the server.
- Unsuspending an account takes effect immediately: a fresh sign-in is no
  longer rejected as suspended for up to a minute while a cached copy of the
  suspended state lingered.
- Calling someone again after an earlier call whose media setup failed no longer
  answers busy: the server ends that stale call and starts the new one.
- Android: when a call fails or times out on your phone (media setup failure,
  ring timeout, lost connection), the server is now told, so the other side
  stops ringing or is hung up instead of waiting for the server timeout.
- Android: if the incoming-call screen has to close early while the call is
  still ringing, the incoming-call notification stays visible instead of the
  phone ringing with nothing on screen.
- Android: asking for a summary in an end-to-end encrypted chat now says that
  summaries are not available there instead of showing a generic error, and the
  unread-messages banner no longer offers a summary in those chats.
- Android: if the server does not recognise the device time zone, the summary is
  requested once more with the server's default zone instead of failing, and a
  summary the server resolved in its own zone is kept when the sheet is reopened
  instead of being requested again every time.
- Summary requests made at the same time for the same window no longer each
  call the external AI; a summary that fell back to the built-in engine is
  reused briefly instead of retrying the external AI on every tap.
- Android: the caller's call screen no longer closes a second or two after
  opening when you call again after an earlier call ended; the previous
  call's finished state is ignored instead of closing the new call's screen.
- Android: a brand-new feed post or comment reads "Just now" instead of
  "0 minutes ago", a post without comments reads "No comments" instead of
  "0 comments", and the streak milestone sheet no longer leaves a strip of
  the underlying screen showing behind the navigation bar.
- Feed image uploads are now limited per account (10 per minute, 100 per day)
  and a backlog of more than 20 unused uploads is refused instead of piling up.
- A post that only carries an image can be reported; the report queue no
  longer treats it as missing content.
- Retrying a feed post request with the same client id returns the stored
  post even when it carries an image, and a post can no longer go live
  without the picture it referenced.
- One user can place at most eight different emoji on a feed post; repeating
  an emoji already placed stays free.
- Deleting the account also removes its unused feed image uploads and their
  stored files.
- The streak card now correctly shows when a grace day would still save a
  missed day, and the check-in streak read keeps working if its bookkeeping
  write fails.
- A streak no longer loses a day when one member's send crosses local
  midnight and is stored ahead of the other member's message from the day
  before — days now complete from both members' recorded runs even when the
  records arrive out of order, while days only one member skipped still
  never count.
- Deleting someone else's feed post or comment after they blocked you answers
  not-found instead of revealing the post exists.
- Feed image uploads with negative or implausibly large dimensions are
  rejected.
- Streak reminders are skipped, not lost, when every device token on the
  account now belongs to a newer sign-in; the reminder still goes out on a
  later day once the user has a token of their own.
- Rejected feed requests no longer use up the posting, commenting or
  reaction allowance: an invalid post, comment or reaction does not count
  against the per-minute limit.
- Hiding or showing a comment from the admin console now moves the post's
  comment count, and hiding a comment its author already deleted no longer
  counts it twice.
- Reporting a comment on a post you cannot see — deleted, hidden, or whose
  author deleted their account or blocked you — is refused with not-found
  instead of being accepted.
- Retention removes feed images that no post references anymore, deleting
  the stored file before its database row and keeping the row until the
  file is actually gone.
- Android: upgrading an existing install to the at-rest-encrypted database
  no longer leaves the app unable to open its history. The plaintext file is
  now converted through a staging file created up front (the library cannot
  attach a database file that does not exist yet), the export and schema
  pragmas run through the query path the library accepts, and the Room open
  uses the same raw-key form the migration attaches with — verified on a
  real device, including a plaintext database carrying rows.
- Android: the Ask sheet reads "Some messages in this chat were not
  included." when the server leaves eligible messages out of the context
  behind an answer or a not-found result.
- Admin console: on the feed moderation page, a report's expanded details
  collapse when the status filter or page changes instead of staying open
  on the reloaded list.
- Android: an inbox conversation no longer disappears with its messages,
  pins and cursors when an archive lands while the inbox is syncing; the
  single-page reconcile now confirms the prune through the delta endpoint
  before deleting local rows.
- Translation tokens are refunded when a consumed token buys no translation —
  provider chain failure, rejected output, or a consent revoke winning the
  post-generation race — on the single and batch lanes alike; batch consent
  is re-read per item so a mid-batch revoke stops later items reaching the
  provider; and a blank provider response counts as a circuit-breaker
  failure instead of a success and is never cached.
- The group member cap is now enforced on the creation path too, matching
  join/invite; invite approval keeps its row lock, proven by a concurrent
  approval race IT and cap±1 boundary tests across all four entry paths.
- Android: chat row rendering is memoized with day-bucket inputs and STOMP
  liveness is kept in the foreground, so long sessions stop re-rendering
  whole frames and socket deaths surface within seconds.
- Android: racing inbox refreshes can no longer latch pagination off, and
  the profile screen binds to the shared activity-scoped state.
- Admin console: list and detail fetches ignore out-of-order responses, and
  dismissing a drawer cancels its in-flight detail fetch.

## [1.2.15] - 2026-11-17

Android APK release; no server changes. See
[docs/release-notes/v1.2.15.md](docs/release-notes/v1.2.15.md).

### Changed
- Sign-in, account creation and the Profile phone dialog accept a Vietnamese
  national number such as `0905 123 456` and send it as `+84905123456`.
  Other leading-zero numbers still need the international `+` form.

## [1.2.14] - 2026-11-17

Android APK release with a server update that is already deployed: sign up and
sign in with an email address, an optional phone number, and rebranded
security-code emails. See
[docs/release-notes/v1.2.14.md](docs/release-notes/v1.2.14.md).

### Added
- Register and sign in with an email address: a code mailed to the address proves
  ownership before the account is created, and the account needs no phone number.
- Reset a password with the account's verified email.
- Add or remove an optional phone number on an account
  (`PUT`/`DELETE /users/me/phone`); the number is not verified by SMS.
- `NEXACHAT_ADMIN_EMAILS` grants admin access to verified emails, like
  `NEXACHAT_ADMIN_PHONES` does for phone numbers.

### Changed
- Security-code emails use a branded responsive layout and are written in one
  language, chosen from the request's `Accept-Language` (Vietnamese or English).
- Resend delivery retries once after a rate limit, server error or network
  failure, sends an idempotency key per code, and logs the failure status.

## [1.2.13] - 2026-11-17

Android APK release that finishes the video calls from `v1.2.12`; no server
changes. See [docs/release-notes/v1.2.13.md](docs/release-notes/v1.2.13.md).

### Changed
- The call screen shows the other person's avatar when their camera stops
  sending video and when no frame has arrived yet, and shows the video
  again when frames resume.
- A missed video call has its own icon in the conversation list.
- The star on own messages is dimmed to match the timestamp.
- Dialogs on the call screens use a dark surface with legible text and actions.
- The hang up button is centered below the call controls.
- A peer that sends only black frames is shown as the avatar.
- Answering a video call as voice no longer receives the caller's video.

### Known issues
- If the caller's network drops while a call rings, the app reports the failure
  at once and the callee's phone can keep ringing for up to 45 seconds.

## [1.2.12] - 2026-11-17

Android APK release with a server update: video calls and a polish of how
calls and starred messages show up in chat. See
[docs/release-notes/v1.2.12.md](docs/release-notes/v1.2.12.md).

### Added
- Video calls with camera on/off, front/back camera switch and an
  answer-as-voice fallback; the camera permission is requested only for a
  video call and no camera hardware is required (`V40` `call_media_type`,
  call signaling carries `mediaType`).
- Video call rows in the chat and the conversation list.

### Changed
- Call notices in a chat show their time on the same line as the label.
- Starred messages show a star beside the time and refresh as soon as they
  are starred or unstarred.

### Known issues
- Clients older than `v1.2.12` show a video call row as a failed call (chat
  line and inbox preview only); the call connects as a voice call.

## [1.2.11] - 2026-11-17

Android APK release with a server update: message translation, block and
report, starred messages, disappearing messages, location and contact sharing,
an admin console and a broad interface polish pass. See
[docs/release-notes/v1.2.11.md](docs/release-notes/v1.2.11.md).

### Added
- Message translation with a view-original toggle; encrypted and shared
  content is never translated.
- User blocking, message and conversation reports, and starred messages.
- Disappearing messages with a per-conversation timer (`V39`,
  `PUT /api/v1/conversations/{id}/disappearing`).
- Share a location or a contact card from the attach sheet.
- Admin console for designated administrators (`NEXACHAT_ADMIN_PHONES`).

### Changed
- Android interface polish across dialogs, sheets, chat, account settings and
  the conversation list.

### Fixed
- Messages no longer stick in the sending state on a slow acknowledgement.

## [1.2.10] - 2026-11-16

Android APK release with bug fixes and interface refinements; no server
changes, so the APK works with the deployed server. `v1.2.9` crashed when
rotating to landscape with a chat open — fixed here. See
[docs/release-notes/v1.2.10.md](docs/release-notes/v1.2.10.md).

### Added
- Android contacts: a rounded search pill opens the existing search, tonal
  Add contact and Create group cards replace the floating button, contacts
  group under initial-letter headers (Vietnamese diacritics fold to the base
  letter) and rows show the phone number when present; user search gets the
  same pill with a clear button and a tonal results band.
- Android group detail: tonal quick-action tiles for Add member (admins
  only, replacing the in-card button) and Mute/Unmute with the existing
  presets and an Undo snackbar.
- Android message action sheet: two-line rows with a one-line description
  for Reply, Copy, Forward, Pin/Unpin, Edit and the delete variants; a
  trailing arrow on the sign-in, register and complete-profile primary
  buttons.
- Android: tonal reaction chips inside message bubbles — no outline, and
  the reacted state uses the secondary container.

### Fixed
- Android chat: the `v1.2.9` landscape-rotation crash is fixed; voice
  recording starts off the main thread so mic taps no longer ANR, an early
  release or failed take shows the hold-to-record hint, TalkBack gets a send
  action for the pending voice message and voice-message permission copy;
  outbound realtime frames wait for CONNECTED and superseded sockets are
  retired; eight distinct sender-name colors in group chats; in-chat search
  results anchor to the top; profile dialogs rise above the keyboard.
- Android attachments and labels: the picker accepts only server-allowed
  types and shows the real upload error; label save, edit and delete
  failures are reported instead of silent, and a delete before the first
  list load no longer fails every retry; the Google link/unlink password
  dialog resizes above the keyboard.
- Android inbox: removal from a group now shows a snackbar naming the
  group — held until the inbox subscribes, delivered for removals confirmed
  while offline, and silent for a voluntary leave.
- Android E2EE: an invalid-keyset send pause re-checks against a fresh
  member list — a definite verdict clears it while unusable or inconclusive
  rosters stay paused (fail closed); healed non-direct rosters release the
  marker the same way the send path decides; the encryption screen shows
  "Changed" when a member rotates keys after verification.

### Tools
- The demo seed now makes all four demo accounts mutual contacts, so the
  add-member picker and Contacts work between any pair; demo data only.

## [1.2.9] - 2026-11-16

Android APK release with a new look. `v1.2.8` shipped server-only — its APK
build failed the release signing gate — so this APK also carries the `v1.2.8`
client changes plus everything merged since. The matching server revision
applies Flyway V35 and issues Google sign-in nonces in one round trip; the
APK does not require it. See
[docs/release-notes/v1.2.9.md](docs/release-notes/v1.2.9.md).

### Added
- Android: Tonal Plum design — light and dark palettes, the Inter typeface,
  tonal cards and chips, filled text fields, 48dp buttons and circular
  settings tiles across the inbox, profile, settings, group, auth, sheets,
  chat and contacts screens.
- Android: device-keyset verification for experimental E2EE direct chats —
  an NC1 security code, local Verified/Changed trust state and a
  paused-sending notice; sends pause when the keyset changes or the member
  list is unreadable, and a verified conversation refuses to fall back to
  plaintext when the server turns encryption off.

### Changed
- Android: faster Google sign-in — the nonce is prefetched while the auth
  screen is idle, a recent wake-gate probe is reused, and the server issues
  the nonce and cleans expired rows in one statement.
- Android sign-in: international phone numbers are accepted without a
  leading `+`; the sign-in/create-account switch announces the selected mode
  to screen readers and keeps the selected pill fully rounded; outlined and
  text buttons get their press feedback back; the app name is no longer
  announced twice; forgot-password uses the auth design tokens; Google
  sign-in reports the actual failure reason — server disabled, no Google
  account on the device, developer configuration or network — and a
  cancelled prompt stays silent.
- Android session: sign-out clears the previous account's cached profile
  and drops profile results that land after sign-out, so the next account
  never sees the old name or avatar.

### Fixed
- Site: `assetlinks.json` declares the release signing certificate first, so
  `https://nexachat.io.vn/join/…` invite links verify for the published APKs;
  the upload certificate stays as a second entry.
- Android chat: archiving from a chat returns to the inbox with an Undo
  action whose restore is confirmed; a mic tap that cannot start recording
  shows the hold-to-record hint; failed rows whose retry is suppressed
  during a send pause no longer show a Retry label; the chat header stays
  compact — search, group info and summary remain in the overflow menu and
  the AI opt-out row no longer adds an unlabeled TalkBack stop.
- Android contacts, profile and invite: contact dialog errors are announced
  in the error color and IME Done saves the alias; contact and search
  subtitles wrap to two lines at large font; the avatar camera badge is
  reachable by keyboard and D-pad; invite-join failures render in the error
  color and the normal color returns on success.
- Android group: the add-member sheet explains an empty list and offers the
  invite link; the remove-member icon is neutral and member names are no
  longer bold.
- Android inbox: at large font scales the filter chips wrap onto rows and
  the Active now header stacks under its title, so every chip stays
  reachable; archived groups open group info.
- Android profile and chat: the change-password dialog paints its title,
  labelled fields and buttons again and keeps a persistent inline error on
  failure instead of closing; the Forward icon in the message action sheet
  is a forward arrow instead of a play triangle.
- Server: Flyway V35 backfills messages stored without a `change_version`
  (demo-seeded conversations could render empty on sync clients); both
  statements are no-ops on healthy databases, and the demo seed now writes
  proper revisions. No new environment variable.
- Server: the Google nonce insert and expired-row cleanup run as one
  statement; hashing, TTL and single-use are unchanged.

### Removed
- Android: the unreachable `ChatPlaceholderFragment` and its string.

## [1.2.8] - 2026-11-15

Sign-in, polish, membership-scope and experimental E2EE release. Flyway V34
adds the E2EE device registry and conversation flag; deploy the server before
publishing the APK — the `v1.2.7` app also works with the new server. See
[docs/release-notes/v1.2.8.md](docs/release-notes/v1.2.8.md).

### Added
- Sign in with a verified email or a phone number (server and Android).
- Server: configurable accepted Google ID-token issuers; defaults are
  unchanged.
- Server and Android: end-to-end encryption for direct chats (v1), an
  experimental rollout-gated preview that is off by default on the server
  (`NEXACHAT_E2EE_V1_ACTIVATION_ENABLED=false`) and in release Android builds.
  Device key API (`PUT|DELETE /api/v1/e2ee/devices/{id}`), per-conversation
  opt-in (`GET|PUT /api/v1/conversations/{id}/e2ee`), encrypted TEXT sends
  whose envelope device set must equal the active devices of all members
  (`encryption: "E2EE_V1"` + `e2eeEnvelopes`), `e2eeEnabled`/
  `lastMessageEncrypted`/`encrypted` read-surface flags, and exclusion of
  encrypted rows from search, archive, summary, RAG, previews, and push
  payloads. See `docs/architecture/e2ee.md` for the trust model and v1
  limits.

### Fixed
- Server: history, forward resync, search, pins, archive, attachments,
  realtime delivery, AI summary, AI ask, shared AI answers and live quote
  previews are scoped to the member's admission time; replies to messages
  from before admission are rejected.
- Server: inbox last-message preview and unread count, REST reply previews,
  realtime pin, reaction and recall frames, push notifications and group
  polls are scoped the same way; those realtime frames carry a new optional
  `messageCreatedAt` field that older clients ignore.
- Server: credential ownership is rechecked under the user lock and password
  work is equalized.
- Server: the default primary summary model points to the configured Gemini
  endpoint.
- Android: failed Inbox refreshes retain cached threads and show a visible
  Retry. Empty filters show recovery instead of an unconfirmed empty state.
- Android: Inbox loading continues while a server refresh is in flight,
  including when cached rows change.
- Android: rapid group-header taps open one group-details screen.
- Android: the decorative recording indicator is excluded from accessibility
  focus.
- Android: readable chat bubbles and reply quotes; group header shows the
  member count and opens group info.
- Android: settings rows wrap long titles, the Language row shows the current
  language, and privacy switches save from any input.
- Android: AI summary and ask requests wait up to 130 seconds.
- Android: own avatar on a restored session, View all alignment, wrapping
  Active now names, visible reaction text and inbox divider spacing.
- Android: realtime user queues stay subscribed after sign-out and sign-in; a
  stale sign-in response after a newer session is dropped.

### Security
- Server: Postgres constraint-violation DETAIL values, which can carry emails
  and phone numbers, are kept out of logs in every profile; integrity
  violation paths log only the constraint name.

### Removed
- The synthetic P0 e2e fixture runner.

## [1.2.7] - 2026-11-14

Realtime liveness and server authorization release. No migration, no new
environment variable; the server part is already deployed and the `v1.2.6` app
works with it.

### Fixed
- Android: a silent half-open realtime socket is detected within 15 seconds while
  the app is in the foreground (was about 40 seconds); background is unchanged.
- Android: message action labels wrap at large font scale.
- Server: group member additions recheck the caller's current role.
- Server: revoked, rotated or expired invites no longer admit; join retries are
  idempotent.
- Server: sync only returns messages, reactions and quotes from the caller's
  current membership period.

### Tests
- Deterministic epoch-advance test no longer depends on thread scheduling state.

## [1.2.6] - 2026-11-14

Stability and polish release: scrolling, keyboard and large-font fixes across
the Android app, a calmer reconnect loop, a lossless legacy sync, and a tidier
repository layout. The server changes take effect with the matching server
deploy; the `v1.2.6` app also works with the previous server. No migration, no
new required environment variable. See
[docs/release-notes/v1.2.6.md](docs/release-notes/v1.2.6.md).

### Android

**Fixed**

- Chat keeps the reader's exact scroll offset when messages, reactions or read
  receipts arrive, or when an older page loads, instead of snapping the first
  visible row to the top.
- Inbox no longer re-anchors the list when an update leaves the rows unchanged.
- The add-member sheet of a group bounds its list and keeps the confirm button
  visible; other form sheets and password dialogs stay above the keyboard.
- Reminder and poll snackbars appear above the add button; invite actions and
  long titles wrap at large font sizes; the media viewer back control stays
  readable over light photos.
- The realtime retry loop stays parked while the network is online but the server
  is unreachable, instead of retrying again immediately.

**Added**

- **Active Now** inbox rail with smoother structural updates and a brighter
  online presence dot on avatars.

**Changed**

- Chat history is mapped once per open conversation, reducing duplicate Room work.
- Legacy sync keeps an opaque cursor across batches.

### Server

- Scheduled retention sweeps take a cluster advisory lock so only one instance
  runs a destructive sweep at a time.
- Legacy v1 sync stays lossless when edits and recalls overflow the page limit;
  `serverTime` is capped at the earliest truncated boundary.
- Access-token validity cache expiry uses an injectable clock.

### Documentation and tooling

- Documentation is grouped by audience under `docs/architecture/`,
  `docs/operations/`, `docs/release/`, `docs/quality/` and `docs/archive/`;
  tools live under `tools/checks/`, `tools/release/`, `tools/ops/` and
  `tools/demo/`.
- GitHub issue and pull request templates; CI runs hermetic tooling tests, pulls
  the Testcontainers database image, and checks Android accessibility.
## [1.2.5] - 2026-11-13

Fix release after a full review of the Android app, server, website and docs.
The `v1.2.5` app works with the running `v1.2.1` server; the server fixes below
take effect only after the owner approves a redeploy. No migration, no new
required environment variable. See
[docs/release-notes/v1.2.5.md](docs/release-notes/v1.2.5.md).

### Android

**Fixed**

- Photo avatars stay circular, the camera badge no longer covers initials, and
  the inbox has no stray gap; names wrap at large font scale; online status is
  read with the name.
- Chat: operation-specific Retry on the inline error, TalkBack announcements for
  errors, sending, reactions and read receipts, a failed edit keeps its draft,
  attachment and voice sends quote the reply target, and a permanently denied
  microphone offers app settings.
- Unread badges keep messages newer than the read receipt, synced messages are
  not double-counted with the outbox, and leaving a group no longer clears other
  conversations from the inbox.
- Groups: the only admin is told why leaving is unavailable; leaving a group that
  was opened directly returns to a single inbox.
- Account: sign-out on other devices reports when it cannot be confirmed,
  accounts without a password no longer offer Change password, deletion codes
  can be resent, and message notifications are dismissed when the session ends.
- Sign-in: login and register replace each other on the back stack, and an
  invite is kept through Google onboarding and rotation.
- Discovery, invite loading, polls and reminders, archive, summary actions and
  the media viewer show readable errors with a retry.

### Server

**Fixed** (effective after the next server deploy)

- Group authority is revalidated after locking and join-request decisions are
  atomic; null sync watermarks are rejected; the last account sign-in method
  cannot be removed.
- Reminders keep their occurrence after a retryable push failure; backups refuse
  completed destinations, publish from a fresh staging directory and include
  query-string avatar references.
- The scheduled embedding backfill stays on the local provider (no message text
  leaves the server without consent); calls to deleted accounts are rejected.
- Docker Compose forwards the documented server feature settings.

### Website

**Fixed**

- Account guidance matches Google sign-up and password-free deletion; Vietnamese
  and English jump links and a working install path on the download and invite
  pages.

### Documentation and tooling

- Historical audit evidence is bannered, E2E evidence is labelled honestly,
  contributor and operator docs are aligned, a tools index was added, and CI now
  runs the offline tool unit tests and the Android accessibility check.

## [1.2.4] - 2026-11-13

Android-only release after `v1.2.3`: calmer plum palette and a second UI polish
pass. The server stays at `v1.2.1`; no migration, no new environment variable.
See [docs/release-notes/v1.2.4.md](docs/release-notes/v1.2.4.md).

### Android

**Changed**

- Colours follow the Stitch plum: filled controls (floating button, checked
  chips, unread badge, send button, camera badge) keep the same plum with white
  text in light and dark mode instead of a pale pink fill at night; surfaces and
  dividers are quieter; the dark accent for text and icons is softer.
- Avatars use three plum tones instead of eight unrelated pastels; sender names
  in group chats use six distinct colours and no longer reuse the error red.
- Inbox: one compact filter row (labels only when they exist), your own name and
  photo in the top bar, an Active Now rail that lists only people who are online,
  and no blank preview line for conversations without a message.
- Chat: the inline error has its own surface; the message field has a comfortable
  inset.
- Profile: the theme is shown once, on the three chips; a long display name is
  centred; the toolbar title uses the shared title style.

## [1.2.3] - 2026-11-13

Android-only release after `v1.2.2`: whole-app UI pass and accessibility fixes.
The server stays at `v1.2.1`; no migration, no new environment variable. See
[docs/release-notes/v1.2.3.md](docs/release-notes/v1.2.3.md).

### Android

**Changed**

- Inbox, chat toolbar/composer/search/banners, message bubbles, contacts and
  search, group detail, profile, action and forward sheets, media viewer (dark
  stage) and summary sheet use shared shapes, spacing and colours; the inbox
  gains a Contacts button and a non-extending new-chat button.
- Register validates the display name like Complete profile.

**Fixed**

- Voice recording is operable with TalkBack (click to start/send, Cancel action).
- Chat history load failure offers Retry; in-chat search shows loading, empty and
  error states.
- Shared loading, empty and error views announce state changes; invite screens
  announce status; remove-member and summary action checkboxes have names.
- Summary Copy and Share are disabled when the summary failed.
- Profile load failure offers Retry; camera badge contrast in dark mode.
- Login/Register tab switch is single-top; the loading overlay no longer names
  Google for phone sign-in; Complete profile shows the overlay while saving;
  the delete-account confirm button no longer flashes before the profile loads.
- Group member selection is rebound correctly on scroll.
- Chat title no longer overlaps the header avatar (title margin was applied in pixels).
## [1.2.2] - 2026-11-13

Android-only release after `v1.2.1`: restyled sign-in, register, complete-profile,
sign-in-methods and delete-account screens. The server stays at `v1.2.1`; no
migration, no new environment variable. See
[docs/release-notes/v1.2.2.md](docs/release-notes/v1.2.2.md).

### Android

**Changed**

- Login and Register share a segmented Sign in / Create account switch, leading
  field icons, a shared error card and 8dp spacing.
- The Google button shows the standard four-colour Google "G" instead of a
  brand-tinted mark; the "or" divider hides together with the button.
- Complete-profile, sign-in-methods card and delete-account screens use the
  same field and error styles.

**Fixed**

- Delete account waits for the profile before choosing the password or email-code
  flow, and offers Retry when the profile cannot load.
- A cancelled Google chooser while linking no longer shows an error.
- A missing Google Play services shows a specific message.
- Wording: "link Google in Profile" instead of "Settings"; Vietnamese Google
  sign-in error reads naturally.
- Docs: OAuth setup lists `com.nexachat.debug` for debug and `com.nexachat` for
  release builds.

## [1.2.1] - 2026-11-13

Patch release after `v1.2.0`: a Google-only account can delete itself with an
email code. No new migration. Deploy the server before distributing the APK.
See [docs/release-notes/v1.2.1.md](docs/release-notes/v1.2.1.md).

### Server

**Added**

- `POST /users/me/deletion-code` (authenticated, `202`) emails a 6-digit code
  (10 min, 5 attempts, single use, 60 s cooldown) to the verified email of a
  passwordless account; `409 PASSWORD_REQUIRED` for accounts with a password.
- `DELETE /users/me` accepts `{password?, code?}`.
- `GET /users/me` returns `passwordSet`.

### Android

**Fixed**

- Account deletion works for Google-only accounts through the email code flow.

### Known limitations

- A Google-only account cannot add a phone number or set a password.
- Message summaries are not purged when a message is recalled.

## [1.2.0] - 2026-11-13

Minor release after `v1.1.2`: sign up and sign in with Google, bounded sync v2
(Flyway V32 + Room 14), paired backup tooling, durable notifications, and the
v2 visual refresh. Deploy the server before distributing the APK.
See [docs/release-notes/v1.2.0.md](docs/release-notes/v1.2.0.md).

### Server

**Added**

- `POST /auth/google` creates an account for an unknown Google `sub` (`201`,
  `newAccount: true`) when `NEXACHAT_GOOGLE_SIGNUP_ENABLED=true`. The account
  is never matched by email; creation needs a verified Google email; a taken
  email answers `409 GOOGLE_EMAIL_IN_USE`. Flyway **V33** makes `password_hash`
  nullable and requires an active user to have a phone, a password, or a
  verified email.
- Contacts by email: `POST /contacts {email}` and `GET /users/search?email=`
  (exact match, verified and active users only).
- Flyway **V32** and negotiated sync v2 on `POST /sync` (`syncVersion: 2`,
  `changeCursor`, `changes`, `reset`, `generation`); legacy fields stay for v1.1
  clients. `NEXACHAT_SYNC_CHANGE_CURSORS_ENABLED` (default `true`): set `false` to disable it.
- Paired PostgreSQL + object capture/restore CLI under `tools/backup/`.
- Recipient-bound FCM payloads and one push per physical device.
- Prometheus storage meters (`nexachat.storage.*`) with bounded labels.

**Changed**

- `PATCH /auth/password` answers `409 NO_PASSWORD_SET` for Google-only users.
- Writers take advisory locks in a stable order; object bytes are stored before
  the database bind transaction and removed when it rolls back.

**Fixed**

- Prometheus scrape `ClassCastException` on a tagged timer.
- Backup `pg_dump` streaming and PG18 GUC handling.

### Android

**Added**

- Continue with Google on the register and login screens, a complete-profile
  screen after a new Google account, and a sign-in methods card in Profile.
- Room **14** sync checkpoints and atomic v2 page apply with legacy fallback.
- Message and reminder notifications through durable `WorkManager` work.
- v2 semantic color, type, shape, and spacing tokens; shared bubble, composer,
  and state components.

**Fixed**

- Reproduced UI defects (summary chips, unread badge, IME insets, group detail
  states) and the label dialog double observer.
- Sync recovery: duplicate ACK handling, reaction ordering, tracking release.

### Documentation

- Added `docs/operations/backup-recovery.md`, `docs/operations/free-tier-observability.md`,
  `docs/architecture/android-sync.md`; manual Render deploy sequence with per-key env updates.

### Security

- Google accounts are keyed by `sub`, never linked by email.
- Backup tools read secrets from env or `*_FILE`, never argv.
- Reminder push payloads carry an opaque `occurrence` instead of `remindAt`.

### Known limitations

- A Google-only account cannot add a phone, set a password, or delete itself in
  this release: in-app deletion needs a password and the email-code deletion
  flow looks accounts up by phone.
- Message summaries are not purged when a message is recalled.

## [1.1.2] - 2026-11-12

Logo-only release: the Note mark replaces the legacy logo on the Android
launcher, splash, sign-in, notifications, and the public website. No in-app
palette, typography, or layout refresh.
See [docs/release-notes/v1.1.2.md](docs/release-notes/v1.1.2.md).

### Android

**Changed**

- Adaptive launcher layers, in-app auth/splash mark, and call notification
  silhouette use the Note vector geometry with dedicated logo color tokens.

### Website

**Changed**

- Favicon, Open Graph image, and `docs/media/logo/` masters carry the Note
  mark; static site accents align with the web Note palette.

## [1.1.1] - 2026-11-12

Patch after `v1.1.0` (server deploy on Render plus a signed Android APK).
See [docs/release-notes/v1.1.1.md](docs/release-notes/v1.1.1.md).

### Server

**Changed**

- Runtime image builds and ships an AppCDS archive; production `JAVA_OPTS`
  on Render load it via `-XX:SharedArchiveFile=/app/application.jsa`
  (`fa6864e9`).

**Fixed**

- Prometheus meters keep tag keys consistent across registrations
  (`6da7a292`).
- Logback defines appenders only inside active Spring profiles, removing
  duplicate-appender warnings at startup (`1acc4135`).
- Multipart upload scratch is created and probed at boot when
  `NEXACHAT_MULTIPART_TEMP_DIR` is set (`fff743ea`).
- S3 storage client call, attempt, connection and socket deadlines are read
  from configuration with validated defaults (`fbcacae5`).

### Android

**Fixed**

- Delta sync runs on realtime reconnect so messages missed in non-active
  conversations appear after network recovery (`09de3ccb`).
- Incoming WebRTC calls restore from the notification after process death
  (`cac1ddd3`).

### Documentation

**Changed**

- Operations and deploy guides describe the live Supabase storage topology,
  direct Neon endpoint, multipart scratch path, JVM/AppCDS measurements and
  S3 timeout configuration (`50e73120`, `ad063364`, `846e5431`, `d72396d6`,
  `fa85c8ec`, `b4729b67`, `b4e113c3`).
- Known-limitations retention wording matches shipped configuration
  (`cab7a54c`).

## [1.1.0] - 2026-11-11

First public Android release (`v1.1.0`), distributed as a signed APK via
GitHub Releases and `site/download.html`.

### Server

**Added**

- Presence (`V4__presence.sql`), message edit/delete/search, user settings,
  1-to-1 call signaling and call history (`V5__calls.sql`), conversation
  summaries (`V6__conversation_summaries.sql`), receipts and delta sync
  (`V7__p0_receipts_sync_fcm.sql`).
- Attachment BlurHash and trigram message search
  (`V8__attachment_blurhash_search_trigram.sql`); HTTP byte-range attachment
  downloads; conversation RAG with the
  `POST /api/v1/conversations/{id}/ask` endpoint (`V9__conversation_rag.sql`).
- Reaction events, request idempotency and user device tokens
  (`V10__reaction_events_idempotency_device_tokens.sql`).
- Access-token revocation cutoff (`V11__user_access_token_cutoff.sql`) on
  logout, logout-all and password change.
- Per-member mute/archive (`V12`), per-conversation AI opt-out (`V13`),
  recurring reminders (`V14`), group polls (`V15`), per-member pin and seen
  privacy (`V16`), group mentions and `mentionAll` (`V17`), private labels
  (`V18`), and group invite links with join requests and approval (`V20`).
- Conversation archive browsing for media, files and links; reaction delta
  cursors; durable reminder claims; versioned poll change feed; retention
  cleanup jobs and indexes (`V22`).
- Self-service account deletion and tombstoning (`V26__user_account_deletion.sql`)
  via `DELETE /api/v1/users/me`, releasing the phone number for re-registration,
  invalidating active sessions, promoting group admin successors, and anonymizing PII.
- Email OTP account recovery and password reset (`V27__account_recovery_email_otp.sql`).
- Google Sign-In with link-first account association, single-use link nonces,
  and ID token verification against Google JWKS (`V28__google_signin.sql`).
- AI summary consent epoch (`V29__user_ai_summary_consent_epoch.sql`) immediately
  invalidating cached answers and in-flight responses on consent revocation.
- Opt-in Firebase auth bridge and server-side authorization mirroring to Firebase
  RTDB (`control/presencePrivacyVersion` v2).
- WebRTC 1-to-1 call status projection to Firebase RTDB (`callStatus/<callId>`)
  with lease expiration.
- Avatar orphan sweep coordinator (`AvatarOrphanSweepCoordinator`) for scheduled
  cleanup of unreferenced avatar objects with fail-closed safety.
- FCM HTTP v1 delivery with an OAuth2 service-account flow, token caching,
  bounded retries and a mock gateway for local/test runs.
- Conversation summary engines: local extractive, OpenAI-compatible cloud
  provider (Gemini), optional fallback provider and a local Ollama/vLLM tier.
  The extractive tier makes no external call; the cloud and server-model tiers
  require the requesting user's consent and honor each participant's
  per-conversation opt-out. An author's account-level `aiSummaryConsent` is not
  checked for summaries requested by someone else.
- RAG retrieval with hybrid BM25/vector ranking, reciprocal-rank fusion, MMR
  diversification, answer caching and admin-only aggregate telemetry.
- Actuator health groups, metrics, Prometheus exposure, JSON logging, request
  IDs, slow-repository warnings and bounded job metrics.
- Security controls: CORS allow-list, security headers, JSON and chunked-body
  size limits, credential and feature rate limits, trusted-proxy CIDRs,
  admin-phone gating for non-health actuator endpoints, and STOMP SEND/ACK
  rate limits.
- Keyset inbox pagination, batched member-flag reads for delta sync, partial
  delta-sync indexes (`V19`), and removal of an unused inbox index (`V24`).

**Changed**

- Server runs on Java 21, Spring Boot 3.4 and PostgreSQL 16 with Flyway
  validation and `ddl-auto: validate`.
- Uploads keep a 25 MB ceiling; text messages are capped at 10,000
  characters; recalls default to a 24-hour author window.
- FCM, summary providers, RAG embeddings and retention jobs are opt-in and
  default to local or disabled behaviour.
- Refresh token owner lookups re-indexed via composite index on
  `(user_id, id, revoked_at)` (`V30__refresh_token_user_index.sql`), replacing
  the partial index.

**Fixed**

- Soft-deleted messages no longer inflate inbox unread counts.
- Inbox and delta sync handle membership loss, deleted last messages, page
  limits, server time and inaccessible conversations consistently.
- Reaction and pin idempotency reserve keys before mutating state; reaction
  delta cursors serialize correctly.
- Call ring timers re-arm, call state rolls back when history persistence
  fails, and live presence is withdrawn when visibility is revoked.
- Group avatars stay on the application origin; invite approval and rotation
  races are serialized; FCM payloads exclude message content and device
  tokens.
- Message recall removes mentions, reactions and pins, hides the message from
  search and archive, and purges the conversation's cached RAG answers;
  editing a message purges cached answers and its stored embedding.
- Attachment uploads reject active markup disguised as text and case-variant
  storage keys; oversized bodies are rejected before buffering.
- Lock ordering and deadlock prevention: acquired Firebase bridge locks in stripe
  order, kept RAG backfill and avatar orphan sweep advisory locks on dedicated
  pooled connections, and serialized account deletion with attachment uploads.
- STOMP token revocation serialized with outbound message delivery to prevent
  frame leaks to revoked sessions.
- In-flight ask request stampede coalesced; prompt JSON encoding secured against
  injection; Unicode phone number redaction in summary and RAG pipelines.
- Auto-configured HTTP client pinned to JDK HttpClient without unbounded background
  retry.
- Rate-limit IT isolation using injected time sources to eliminate integration
  test flakiness.
- Avatar reference queries and summary deletion races protected against concurrent
  account deletions.

**Security**

- Production startup rejects the repository development JWT secret, weak
  secrets lacking at least eight distinct characters, and access tokens
  without the expected issuer/audience.
- Password registration rejects values whose UTF-8 form exceeds the bcrypt
  input limit.
- STOMP CONNECT requires a valid token; subscriptions and receipt ACKs are
  membership-checked; expired sessions stop receiving frames.
- Attachment downloads stay member-scoped and carry `nosniff`;
  `Content-Disposition` is explicit.
- Persistent administrative kill switch for Firebase realtime bridge
  (`control/bridgeDisabled`).
- Hardened email OTP verification: rate-limited requests, single-use tokens,
  automatic purge during account deletion, and invalidation of pending OTPs.
- Ephemeral presence privacy rules in Firebase RTDB (presence v2 direct and group
  reader edge scoping).
- Google JWKS fetch bounded with an absolute deadline.

### Android

**Added**

- Complete Java 21 client on XML Views, Material 3, Hilt, RxJava 3 and Room
  v13 (exported schemas 6-13, explicit migrations).
- Auth, contacts, direct and group chat, group administration, media
  attachments, voice notes, edit/delete/recall, search, replies, reactions,
  pins, forwarding, mentions, labels, mute/archive, reminders, polls, invite
  links, archive browsing and seen-privacy settings.
- Google Sign-In with Credential Manager / Google ID, link-first account binding
  in Profile Settings, and link-scoped nonce validation.
- Forgot password and account recovery flow with email OTP.
- Recovery email settings in Profile (add, verify, delete).
- In-app self-service account deletion flow with confirmation and session cleanup.
- Opt-in Firebase realtime presence, typing indicators, and call status display
  on the active call screen.
- Offline-first messaging: Room outbox with optimistic sends, durable
  reaction/pin actions, delta sync with tombstones and gap handling, and
  WorkManager draining.
- Realtime STOMP client with reconnect backoff, parked retry, foreground and
  network-regain re-arm, typing indicators and delivery/read receipts.
- WebRTC 1-to-1 audio calls: signaling, ICE configuration, call history,
  foreground service, incoming/outgoing/dark call screens, call log and
  network-roaming recovery.
- Conversation summaries and "Ask this chat" UI, including consent controls
  and source citations.
- FCM token registration and sync wake-up handling; App Links filter with
  `autoVerify` for `https://nexachat.io.vn/join/<token>` plus the
  `nexachat://` fallback. The Play signing SHA-256 must still be appended to
  `assetlinks.json` before Play-distributed installs verify.
- Media pipeline: image compression with EXIF orientation and GPS scrubbing,
  BlurHash placeholders, authenticated Glide disk cache and range-backed
  media viewing.
- EN/VI string parity, per-app locale switching, light/dark/system themes,
  large-font and accessibility fixes, rotation and process-death restore.
- Material 3 and Midnight Obsidian/Electric Violet visual refresh, launcher
  icon, adaptive branding and updated screenshots.

**Changed**

- Release builds enable R8 full mode and resource shrinking, with keep rules
  for Moshi DTOs, Retrofit interfaces, Room migrations, Hilt, WorkManager,
  Media3, Glide, WebRTC, Firebase RTDB models, call status, presence v2, and
  Google ID DTOs.
- Release networking rejects cleartext; debug and `localSmoke` variants keep
  LAN exceptions. Backups are disabled and release logging excludes tokens
  and payload bodies.
- Release versioning uses `MAJOR.MINOR.PATCH` tags and
  `versionCode = MAJOR * 1,000,000 + MINOR * 1,000 + PATCH`.
- Accessibility & UI polish: live region announcements on error banners, IME
  action handling, improved 4.5:1 button contrast, and Vietnamese translation
  parity across auth and settings screens.

**Fixed**

- Token refresh is single-flight and fenced by a session epoch; transient or
  throttled refreshes no longer sign the user out.
- Realtime session epoch fences: serialized connect/disconnect, attempt-scoped
  socket cleanup, and invalidation of disposed STOMP callbacks to eliminate stale
  token and session leaks.
- Authentication secrets: cleared and redacted in-memory passwords and tokens;
  excluded passwords from saved instance state.
- Refresh token terminal recovery: routed expired or unrecoverable refresh attempts
  cleanly to the sign-in screen.
- Offline outbox rows are owner-scoped and survive account cache clears; the
  same account keeps queued messages while another account cannot see them.
- Inbox first-page refresh no longer drops conversations created while a
  request is in flight, and terminal delivery clears the in-flight guard.
- Reconnect loops re-arm after network regain and foregrounding instead of
  parking permanently.
- Chat scroll-follow, unread banners, landscape layout, mention picker,
  call-screen restoration, bubble contrast and large-font rendering behave
  consistently.
- Release R8 keeps reflective summary, call, poll, label, invite, reminder
  and archive models; release-only `ClassCastException` paths were removed.
- Count strings use `getQuantityString`; EN/VI placeholders and apostrophes
  are checked.

### Site

**Added**

- Static landing site for `nexachat.io.vn` with bilingual content, 404 page,
  robots/sitemap, favicon and a `/join/*` fallback page that opens the app or
  shows install instructions.
- APK download page (`site/download.html`) with direct release downloads, system
  requirements (Android 8.0+), SHA-256 verification instructions, and sitemap entry.
- Web-based account deletion flow (`site/delete-account.html`) for lost-device
  recovery via email OTP, validated against API contracts.
- Terms of Service (`site/terms.html`), updated Privacy Policy (`site/privacy.html`),
  and JSON-LD structured metadata aligned with Play Store Data Safety declarations.
- JavaScript unit tests (`test/site-delete-account-js`) and CI validation for
  deletion form behaviour, WCAG AA contrast, and CSP compliance.
- `/.well-known/assetlinks.json` with the upload-key SHA-256 fingerprint and
  the `com.nexachat` package name.
- Vercel configuration for security headers (CSP, HSTS, `nosniff`,
  `Referrer-Policy`, `X-Frame-Options`), assetlinks `Content-Type`, `www`
  redirect, `/join/*` rewrite and an `ignoreCommand` that builds safely when
  `VERCEL_GIT_PREVIOUS_SHA` is missing.
- `site/check.py` validation for JSON, assetlinks, headers, token rules,
  external requests and inline script/style.
- Domain tooling (`tools/domain/check-domain.sh`) for DNS, TLS and App Links
  verification, plus the domain/App Links runbook.

**Fixed**

- Vercel `ignoreCommand` fixed to prevent Git fatal exit 128 on shallow clones
  and kept within Vercel's 256-character schema limit.

### Operations and tooling

**Added**

- Signed APK release workflow (`.github/workflows/android-release.yml`) triggered
  on version tags (`v*`) to build, sign, checksum, and publish releases to GitHub
  Releases.
- CI API contract check (`tools/checks/check-api-contract.py`) integrated into
  `repo-hygiene` with self-test verification.
- Offline Firebase RTDB rules contract verification in CI.
- Multi-stage `server/Dockerfile` with pinned base-image digests, non-root
  `nexachat` user, layered Spring Boot extraction, health check and JVM
  `MaxRAMPercentage`/`ExitOnOutOfMemoryError` flags.
- Full-stack `docker-compose.yml` with PostgreSQL 16, health-gated startup,
  persistent volumes and retention/FCM/summary environment passthrough.
- CI jobs for Maven verify with PostgreSQL 16, Android unit tests/lint/debug
  assembly, repository hygiene (Markdown links, site, string checks,
  actionlint, shell syntax), secret scanning and GHCR server-image publishing
  on `main`.
- Release tooling: `tools/release/sign-release.sh` (HTTPS URL guard, version
  derivation, zipalign, apksigner verification), PowerShell twin,
  `tools/release/release-version.sh`, `tools/release/release-url-guard.sh` and
  `tools/checks/check-release-r8-mapping.py`.
- Backup/restore scripts, LAN demo bootstrap scripts, seed script and
  end-to-end drivers under `tools/e2e/`.

**Changed**

- Production profile validates required datasource, JWT and storage values,
  validates Flyway checksums, disables open-in-view, caps Hikari at 10
  connections per instance, enables compression and exposes only health by
  default.
- Schedulers use database claims or advisory locks and bounded batches so
  multiple instances do not duplicate work.
- Deployment configuration forwarded Firebase realtime settings, service-account
  key mounts, and avatar orphan sweep settings to Docker Compose and deployment
  templates.

**Fixed**

- Container health checks target liveness; readiness includes database,
  Flyway and disk space.
- Compose forwards retention variables; the server image runs as UID/GID
  10001 and stops on OOM.
- Release signing rejects non-HTTPS API URLs except an explicit local smoke
  build; version tests reject malformed or out-of-range tags.

### Documentation

**Added**

- Release notes for v1.1.0 (`docs/release-notes/v1.1.0.md`) in Vietnamese and English.
- Firebase rollout guide (`docs/firebase-rollout.md`) and updated realtime
  architecture (`docs/architecture/firebase-realtime.md`) covering presence privacy v2,
  call status paths, and safe rollout order.
- Play Store Data Safety mapping (`docs/release/play-store-data-safety.md`) updated for
  Firebase RTDB ephemeral transport, recovery email, and account deletion.
- Architecture, REST API contract, STOMP protocol, security, operations,
  testing, calls, AI summary, RAG, known-limitations and design-system
  documentation.
- Domain/App Links runbook, media screenshot index, release signing guide and
  contribution guide.

**Changed**

- README, architecture, API contract, protocol, security, operations and
  testing pages reconciled with the shipped Java 21 Android client, Flyway
  V1-V20/V22/V24–V30, Room v13 and the current security controls.
- Documentation now records FCM delivery, live LLM/embedding calls, call
  audio and device-only test scopes that were not verified in CI.

## [1.0.0] - 2026-11-04

First tagged release (`v1.0.0`).

### Server

- Registration/login with E.164 phone numbers, bcrypt cost 12, JWT access
  tokens with rotating refresh tokens and reuse detection, logout,
  logout-all and password change.
- Contacts, phone search, direct and group conversations, group roles,
  system messages and group avatars.
- STOMP realtime chat, offline outbox, delivery/read receipts and typing
  indicators.
- Media upload/download with magic-byte sniffing, a 25 MB cap and
  member-checked access.
- Reply quotes, emoji reactions and pinned messages.
- Multi-stage Docker image, Compose stack and LAN demo scripts.

### Android

- Phone registration/login, contacts, direct and group chat, offline send,
  read receipts and media messages.
- EN/VI locale switching, light/dark themes, rotation-safe state and
  Material 3 screens.
- Reply, reactions, pins, attachment viewer and sharing.

### Operations

- CI for server tests, Android unit tests/lint and committed-secret scanning.
- Signed APK pipeline and local upload-keystore setup.

### Documentation

- Architecture diagrams, REST/STOMP contracts, security notes, operations
  guide and UI design documentation.

[Unreleased]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.72...HEAD
[1.2.72]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.71...v1.2.72
[1.2.71]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.70...v1.2.71
[1.2.70]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.69...v1.2.70
[1.2.69]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.68...v1.2.69
[1.2.68]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.67...v1.2.68
[1.2.67]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.66...v1.2.67
[1.2.41]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.40...v1.2.41
[1.2.40]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.39...v1.2.40
[1.2.39]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.38...v1.2.39
[1.2.38]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.37...v1.2.38
[1.2.32]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.31...v1.2.32
[1.2.31]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.30...v1.2.31
[1.2.30]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.29...v1.2.30
[1.2.29]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.26...v1.2.29
[1.2.28]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.26...v1.2.28
[1.2.15]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.14...v1.2.15
[1.2.14]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.13...v1.2.14
[1.2.13]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.12...v1.2.13
[1.2.12]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.11...v1.2.12
[1.2.11]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.10...v1.2.11
[1.2.10]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.9...v1.2.10
[1.2.9]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.8...v1.2.9
[1.2.8]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.2.7...v1.2.8
[1.1.1]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.1.0...v1.1.1
[1.1.0]: https://github.com/JasonTM17/Nexachat_AppJ/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/JasonTM17/Nexachat_AppJ/releases/tag/v1.0.0
