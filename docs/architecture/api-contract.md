# NexaChat REST API Contract

> Endpoint catalog for the current REST contract. Routes below are derived from
> controllers under `server/src/main/java/com/nexachat/`; run
> `python tools/checks/check-api-contract.py` to fail when a controller route is
> missing from this file (or a documented route no longer exists).
> The WebSocket / STOMP contract is documented in [`docs/architecture/websocket-protocol.md`](websocket-protocol.md).
> Conversation RAG is detailed in [`docs/architecture/rag.md`](rag.md) (server API and Android Ask screen available).

## Domain index

| Domain / Resource | Base path | Key capabilities |
|---|---|---|
| [Auth & Users](#auth--apiv1auth) | `/api/v1/auth`, `/api/v1/users` | Register, login, token refresh, password, profile, settings, device token |
| [Friends](#friends) | `/api/v1/friends` | Suggestions, requests, accepted contacts and notifications |
| [Contacts](#contacts--apiv1contacts) | `/api/v1/contacts` | Contact directory, search by phone, contact alias names |
| [24-hour Notes](#24-hour-notes) | `/api/v1/notes`, `/api/social/v1/notes` | Reciprocal friends, directional close friends, expiry and private chat replies |
| [Conversations & Messages](#conversations--apiv1conversations) | `/api/v1/conversations` | 1-1 chat, message sending, editing, soft-deletion, trigram search, read marks, per-member mute/archive/pin, seen privacy, per-conversation AI opt-out |
| [Conversation archive](#conversation-archive--apiv1conversationsidarchive) | `/api/v1/conversations/{id}/archive` | Member-scoped storage browser: media, files and links, filtered and keyset-paged |
| [Groups](#groups--apiv1conversations-type-group) | `/api/v1/conversations/group` | Group creation, member addition/removal, admin roles, title/avatar updates |
| [Group Invite Links](#group-invite-links--apiv1conversationsidinvite-link-and-apiv1invite-links) | `/api/v1/conversations/{id}/invite-link`, `/api/v1/invite-links` | High-entropy hashed invite link tokens, admin approval toggle, member preview & join, approval queue |
| [Reminders](#reminders--apiv1conversationsidreminders) | `/api/v1/conversations/{id}/reminders` | Shared "Nhắc hẹn" board, repeat rules, durable FCM fan-out |
| [Scheduled messages](#scheduled-messages--apiv1conversationsidscheduled-messages) | `/api/v1/conversations/{id}/scheduled-messages` | Author-scoped future TEXT sends, durable claim/lease dispatch |
| [Group polls](#group-polls--apiv1conversationsidpolls) | `/api/v1/conversations/{id}/polls` | Poll creation, voting, results, close/delete, versioned change feed |
| [Attachments](#attachments--apiv1attachments) | `/api/v1/attachments` | Multipart upload with magic-byte sniff, BlurHash, and metadata |
| [Interactions (Reactions & Pins)](#interactions--reactions-apiv1messages-pins-apiv1conversationsidpins) | `/api/v1/messages`, `/api/v1/conversations` | Idempotent emoji reactions (POST/PUT/DELETE) and pinned messages |
| [Files](#files--apiv1files) | `/api/v1/files` | Streaming media download with HTTP Range support (`bytes=a-b`) |
| [Delta Sync](#delta-sync--apiv1sync) | `/api/v1/sync` | Keyset watermark resync for offline recovery, reaction event audit stream |
| [Calls](#calls--apiv1calls-and-apiv1conversations) | `/api/v1/calls` | ICE configuration, direct call history, and WebRTC signaling integration |
| [Conversation Summary](#conversation-summary-api) | `/api/v1/conversations/{id}/summary` | Consent-gated catch-up summary (local extractive & OpenAI-compatible LLM) |
| [Conversation Ask (RAG)](#conversation-ask-api-rag) | `/api/v1/conversations/{id}/ask` | Hybrid retrieval-augmented chat QA with citation validation and local lexical fallback |
| [Bots and slash commands](#bots-and-slash-commands) | `/api/v1/bots`, `/api/v1/conversations/{id}/bots` | Built-in and external bot catalog/discovery, per-chat installation, authoritative commands and durable command replies |
| [BotFather owner API](#botfather-owner-api--apiv1botsme) | `/api/v1/bots/me` | Owner-managed bot profiles, commands, one-time tokens, rotate/revoke/delete and delivery control |
| [Bot API](#bot-api--apiv1bot-api) | `/api/v1/bot-api` | Isolated bot-token `getMe`/`getUpdates`/`sendMessage`/command/webhook POST methods |
| [Streaks](#streaks---apiv1streaks-and-apiv1conversationsidstreak) | `/api/v1/streaks`, `/api/v1/conversations/{id}/streak` | Direct-chat streaks, per-user check-in streak, opt-in daily reminder push |
| [Public feed](#public-feed--apiv1feed) | `/api/v1/feed` | Plaintext public posts, image upload, comments, emoji reactions, feed reporting |
| [Admin feed moderation](#admin-feed-moderation--apiv1adminfeed) | `/api/v1/admin/feed` | Report queue, assignments and moderation for posts, comments and 24-hour Notes |
| [Firebase realtime bridge](#firebase-realtime-bridge-opt-in) | `/api/v1/realtime` | Opt-in Firebase custom token, bridge lease renewal and revocation |
| [WebSocket / STOMP](#websocket--stomp) | `/ws` | Realtime messaging, delivery/read receipts, typing, and presence |

## Feature matrix

Server version = Flyway migration that introduced the feature. "Android UI"
means the shipped app has a user-facing control; "server only" means the
Android client can consume the API but no dedicated screen is merged into
`main` yet.

| Feature | Server version | Android UI | Tests |
|---|---|---|---|
| Per-member conversation mute/archive | V12 | Shipped — inbox long-press and chat overflow (`ConversationPreferenceMenu`, `MutePresets`) | `ConversationMuteArchiveControllerTest`, `ConversationMuteArchiveServiceTest`, `ConversationMuteArchiveFlowIT`, Android `MutePresetsTest`, `ConversationSummaryMuteTest` |
| Mark as unread | No migration (rewinds caller `lastReadSeq`) | Shipped — inbox long-press mark unread/read; local composer drafts show `Draft:` inbox preview | `ConversationMuteArchiveControllerTest`, `ConversationMuteArchiveServiceTest`, Android `ConversationRepositoryTest`, `InboxViewModelTest`, `ComposerDraftRepositoryTest` |
| Per-conversation AI opt-out | V13 | Shipped — chat `aiOptOut` switch | `ConversationAiOptOutIT`, `SummaryOptOutIT`, `SummaryCacheWinnerOptOutTest`, `AskOptOutUncitedCacheIT`, `AiOptOutContractTest` |
| Shared recurring reminders | V14 | Shipped — `feature/reminder` board | `ReminderControllerTest`, `ReminderFlowIT`, `ReminderSchedulerIT`, `ReminderRepeatTest`, `FcmReminderPushSenderTest`, Android `ReminderViewModelTest`, `ReminderRepositoryTest`, `ReminderTimeTest` |
| Group polls | V15 | Shipped — `feature/poll` board | `PollFlowTest`, `PollRateLimiterTest`, `PollTest`, Android `PollViewModelTest`, `PollRepositoryTest`, `PollDraftTest`, `PollTimeTest` |
| Conversation pin + reciprocal seen privacy | V16 | Shipped — inbox pin/unpin (`ConversationPreferenceMenu`) and profile `showSeen` toggle | `ConversationPinServiceTest`, `ConversationPinSeenFlowIT`, `UserSettingsFlowIT`, `UserSettingsServiceTest`, `StompSeenPrivacyOutboundInterceptorTest`, `V16MigrationTest`, Android `InboxViewModelTest`, `ChatBubbleRulesTest` |
| Group mentions and `@all` | V17 | Shipped — mention picker, highlight spans, `@all` for admins | `MessageMentionFlowIT`, `V17MigrationTest`, Android `MentionPickerRulesTest`, `MentionDraftTest` |
| Private conversation labels | V18 | Shipped — `feature/label` dialog and assignment | `LabelFlowIT`, `V18MigrationTest`, Android `LabelViewModelTest`, `LabelRulesTest` |
| Delta-sync partial indexes | V19 | n/a (server-side) | `V19MigrationTest`, `SyncControllerTest` |
| Group invite links and join requests | V20 | Shipped — `feature/invite` manage and join screens | `InviteServiceTest`, `InviteTokenTest`, `InviteRateLimiterTest`, `GroupInviteFlowIT`, `InviteEventListenerTest`, Android `InviteJoinViewModelTest`, `InviteManageViewModelTest`, `InviteLinkParserTest`, `InviteLinkConfigurationTest`, `InvitePrivacyTest`, `RetrofitInviteRepositoryTest` |
| Refresh-token replay recovery | V25 | n/a (server-side) | `RefreshRotationReplayIT`, `RefreshReplayCipherTest`, `RefreshReplayCleanupTest`, `RefreshReplayStartupWarningTest` |
| Account deletion (tombstone) | V26 | Shipped — profile delete-account and the web deletion page | `AccountDeletionFlowIT`, `AccountDeletionD4RegressionIT`, `AccountDeletionFirebaseProjectionIT`, Android `DeleteAccountViewModelTest` |
| Recovery email + OTP | V27 | Shipped — forgot-password, recovery-email and deletion OTP screens | `AccountRecoveryFlowTest`, `AccountRecoverySecurityTest`, `AccountRecoverySchedulingTest`, Android `RecoveryEmailFormViewModelTest`, `ForgotPasswordViewModelTest` |
| Google sign-in and linked identities | V28 | Shipped — Credential Manager sign-in and Settings → linked accounts (hidden without `-PgoogleWebClientId=`) | `GoogleSignInIT`, `GoogleSignInDisabledIT`, `GoogleIdTokenVerifierTest`, `GoogleSignInConfigurationTest`, Android `GoogleSignInFlowTest`, `LinkedAccountsViewModelTest` |
| Delta sync v2 (change cursors) | V32 | Shipped — Android negotiates `syncVersion=2` per conversation watermark | `SyncCursorCompatibilityIT`, `SyncCursorMigrationIT`, `SyncCursorRollbackIT`, `SyncMembershipCursorIT`, `SyncMutationPagingIT`, `SyncDeltaMessageGapIT`, Android `SyncEngineV2Test`, `SyncAndOutboxRegressionTest` |
| Direct-chat E2EE (v1/v2, runtime-policy enabled) | V34, V84, V93, V102 | Shipped - `feature/encryption` device/safety screens; V102 default runtime policy enables activation, requires signed v2, shows the Android settings UI and allows 20 devices; env/compiled flags remain off as fallbacks | `E2eeFlowIT`, `E2eeConversationServiceTest`, `E2eeActivationPolicyIT`, `E2eePropertiesTest`, `FlywayFreshSchemaIT`, Android `E2eeCryptoTest`, `E2eeSessionTest`, `EncryptionViewModelTest`, `EncryptionReleasePolicyTest` |
| Author message recall window | No migration (V21 reserved, unused) | Shipped — chat overflow recall with `RECALL_WINDOW_EXPIRED` handling | `MessageRecallPropertiesTest`, `MessageFeatureFlowIT`, Android `ChatInteractionsViews` / `ChatViewModel` recall flow |
| Muted-conversation push policy | No migration | n/a | `FcmPushServiceTest`, `SystemMessageTest` |
| User blocking, abuse reports, starred messages | V38 | Shipped — profile/chat overflow block + report entries, blocked-users and starred-messages screens, message action-sheet star/report | `UserBlockServiceTest`, `DirectBlockSendTest`, `ReportServiceTest`, `StarServiceTest`, `V38MigrationTest`, `StompConversationMembershipOutboundInterceptorTest` block-gate cases |
| Disappearing messages | V39 | Shipped — chat overflow timer presets, `expiresAt` bubbles | `DisappearingMessagesIT`, Android disappearing-message suite |
| Video calls | V40 | Shipped — camera toggle on call screen | call-screen suite |
| Signup email OTP | V41 | Shipped — signup verification code screen | signup OTP flow tests |
| Chat streaks and check-in streak | V42 | Shipped — inbox streak badges, settings `streakReminders` toggle | `StreakFlowIT`, `StreakRulesTest`, `StreakServiceTest`, Android streak suites |
| Public feed | V43 | Shipped — feed tab, composer, comments, reactions, report action; admin `/feed` moderation page | `FeedFlowIT`, `FeedAdminFlowIT`, `FeedRetentionIT`, admin-web `feed.test.tsx` |
| Social runtime controls and live announcement CMS | V50 | n/a — admin `/social` console plus `/social/` web surface | `SocialSettingsFlowIT`, admin-web `social-settings.spec.ts`, site-tests `social-config.test.mjs` |
| User bio and conversation wallpaper | V57 | Shipped — Android/Web profile bio, Android synced chat wallpaper presets | `ConversationWallpaperServiceTest`, Android `WallpaperCatalogTest` |
| Durable rate and quota counters | V58 | n/a (server-side) | n/a (server-side durable `rate_quota_counters`) |
| Feed, token and message performance indexes | V59 | n/a (server-side) | n/a (indexes only) |
| RAG context watermark and hybrid FTS index | V60–V61 | n/a (server-side) | n/a (server-side RAG retrieval) |
| Activity Center, opt-in Social pushes, multi-photo feed, Notes photo stories | V62 | Shipped — Android rich-media authoring and activity; Web composes text/single-image/single-video feed posts and text Notes (including `CLOSE_FRIENDS`), and renders multi-photo feed posts and photo Notes read-only (see `docs/quality/known-limitations.md`) | `ActivityServiceTest`, `ActivityAndNotesMediaIT` |
| Pending presigned-upload reservations | V63 | n/a (server-side) | `AttachmentPendingPresignStoreTest` |
| Retention storage-delete cleanup queue | V64 | n/a (server-side) | `RetentionFeedCleanerTest`, `RetentionJobsIT`, `FeedRetentionIT` |
| Retention storage-delete retry fairness | V65 | n/a (server-side) | `RetentionJobsIT`, `RetentionDryRunTest` |
| Shared two-sided conversation wallpaper | V66 | Shipped — synced preset & custom photo upload on Android and Web Social | `ConversationWallpaperServiceTest`, `ConversationWallpaperFlowIT`, Web `social-wallpaper.test.mjs` |
| One reaction per user per public feed post | V67 | Shipped — `PUT` sets/replaces the caller's single emoji, `DELETE` removes the matching active emoji; legacy multi-reaction rows deduped before the unique `(post_id, user_id)` constraint | `FeedFlowIT`, `FeedServiceReactOrderTest` |
| Pairwise friend requests and suggestions | V68 | Shipped - Android `People` screen (`feature/people`) consumes `GET /api/v1/friends/overview` with Suggestions, Requests, Sent and Friends tabs plus request/accept/decline/cancel/hide/message actions, local folded search, stale/cooldown/error states, and entry points from Contacts and Activity. User detail/search results offer a pairwise `Add friend` request alongside Add contact; Activity Center still accepts/declines `FRIEND_REQUEST` alerts and the author profile sheet sends requests and reflects `friendshipStatus`. Web ships the same full suggestions/request/accept/decline/cancel/hide UI | `FriendFlowIT`, `AuthorizationRouteMatrixIT`, Android `FriendsRepositoryTest`, `PeopleViewModelTest`, `PeopleSearchTest`, `PeopleLayoutContractTest` |
| Private safety signals | V69 | Server-side high-risk signal references | `AlertPipelineIT` |
| Group info & call session signaling | V70 | Shipped — Web and Android group-info settings plus group-call join/poll/signal/leave and member-scoped `active` room discovery (`{active, participants, video}`; `group-info` also exposes `callActive`/`callVideo`). Android `GroupCallActivity` hosts the shared signaling screen; no ringing, invite events, host controls or call history | `GroupInfoIT`, `GroupCallActiveIT`, `CallFlowIT`, `GroupCallRateLimitIT`, `CallGroupExclusionIT`, `AuthorizationRouteMatrixIT`, `MembershipGuardMatrixIT`, Android `ChatCallRouterTest`, site-tests `group-call.test.mjs` |
| Account sign-in audit trail | V71 | Shipped — ADMIN-only login history and shared-IP checks | `AdminLoginAuditIT`, `AccountDeletionScrubIT` |
| Directional user follows & profile connections | V72 | Web + server; Android partial — Web ships follow/unfollow, followers/following lists, the following feed/Shorts filter and `USER_FOLLOWED` alerts. Android has no follow/unfollow, followers/following or `following=true` API/UI; it only renders `USER_FOLLOWED` activity alerts and the author profile sheet (whose "Add Friend" calls `POST /contacts`) | `FollowFlowIT`, `FollowServiceTest`, `AccountDeletionScrubIT` |
| Coalesced Social Activity notifications and stale-target cleanup | V74 | n/a (server-side) — existing Android and Web Activity Center consumes the same API; no new client control | `ActivityAndNotesMediaIT`, `FollowServiceTest`, `NotesFlowIT` |
| Bots and slash commands | V98–V99 | Shipped — chat Bots sheet, installation/help and qualified composer suggestions | `BotCommandsTest`, `BotFlowIT`, `BotConcurrencyIT`, Android `BotsViewModelTest`, `SlashCommandRulesTest` |
| Dynamic external bots / BotFather | V100 | Shipped — Profile → My Bots create/list/manage, command editor, delivery/webhook secret editor; conversation Installed/Discover; discovery and installed metadata refetch on owner save/resume | `BotOwnerServiceTest`, `BotTokenSecurityTest`, `BotOwnerFlowIT`, `BotDiscoveryIT`, `BotPollingServiceTest`, `ExternalBotConcurrencyIT`, `ExternalBotFlowIT`, `ExternalBotAdmissionIT`, `ExternalBotLifecycleIT`, `BotWebhookControlIT`, `BotWebhookDeliveryIT`, `BotWebhookConcurrencyIT`, `BotCommandRouterTest`, Android `BotsViewModelTest`, `MyBots*`, `BotCommandsEditorRulesTest`, `BotTokenReceiptTest`, `BotOwnerIntegrationTest` |
| External Bot API and runnable examples | V100 | n/a (external client; owner UI above) | `tools/bot-examples/test_bot_examples.py`, `ExternalBotFlowIT`, `ExternalBotLifecycleIT` |

## Migration history

| Version | File | Intent |
|---|---|---|
| V1 | `V1__init.sql` | Core schema: users, contacts, conversations, members, messages; `pgcrypto` + `pg_trgm`. |
| V2 | `V2__attachments.sql` | Upload-first attachments: `message_attachments.owner_id`, nullable `message_id`, bind at send. |
| V3 | `V3__interactions.sql` | Emoji reactions and pinned messages. |
| V4 | `V4__presence.sql` | `unaccent` extension, `users.last_seen_at`, `users.show_presence`, literal message search. |
| V5 | `V5__calls.sql` | `call_records` for 1-to-1 voice calls. |
| V6 | `V6__conversation_summaries.sql` | `users.ai_summary_consent`, `message_summaries` cache. |
| V7 | `V7__p0_receipts_sync_fcm.sql` | Delivery watermark, delta-sync covering index, `user_device_tokens`. |
| V8 | `V8__attachment_blurhash_search_trigram.sql` | `attachments.blur_hash`, composite GIN trigram message-search index. |
| V9 | `V9__conversation_rag.sql` | RAG embeddings, ask cache and request limits. |
| V10 | `V10__reaction_events_idempotency_device_tokens.sql` | Append-only `reaction_events`, `request_idempotency`, device-token uniqueness. |
| V11 | `V11__user_access_token_cutoff.sql` | `users.tokens_valid_after` access-token revocation cutoff. |
| V12 | `V12__conversation_member_mute_archive.sql` | Per-member `muted` / `muted_until` / `archived`. |
| V13 | `V13__conversation_ai_opt_outs.sql` | Per-conversation AI opt-out rows. |
| V14 | `V14__conversation_reminders.sql` | Shared reminders with repeat rules and delivery claims. |
| V15 | `V15__group_polls.sql` | Group polls, options, votes and the `poll_version_seq` change feed. |
| V16 | `V16__conversation_pin_seen_privacy.sql` | Per-member conversation pin and `users.show_seen`. |
| V17 | `V17__message_mentions.sql` | Structured message mentions and `messages.mention_all`. |
| V18 | `V18__conversation_labels.sql` | Private labels and per-conversation assignments. |
| V19 | `V19__query_performance_indexes.sql` | Partial indexes for delta-sync edited/deleted scans. |
| V20 | `V20__group_invite_links.sql` | Group invite links, join requests and invite bans. |
| V21 | — | Reserved for the recall-window worker; no schema change was required, so no V21 file exists. |
| V22 | `V22__retention_cleanup_indexes.sql` | Partial indexes to keep `RetentionJobRunner` batch discovery bounded (tokens, invite links, polls, attachments, tombstones, reaction events). |
| V23 | — | Intentionally unused/reserved; no file exists. |
| V24 | `V24__hot_path_perf.sql` | Drops the unused `idx_conv_inbox` index; no table or column change. |
| V25 | `V25__refresh_rotation_replay.sql` | Adds encrypted keyed-refresh response replay metadata and bounded cleanup support. |
| V26 | `V26__user_account_deletion.sql` | Adds account tombstoning and phone reuse after deletion. |
| V27 | `V27__account_recovery_email_otp.sql` | Adds owner-only recovery email fields, verified-email uniqueness, and purpose-bound OTP storage. |
| V28 | `V28__google_signin.sql` | `user_identities` (one external identity per provider per user, `ON DELETE CASCADE`) and hashed single-use `google_signin_nonces`. |
| V29 | `V29__user_ai_summary_consent_epoch.sql` | `users.ai_summary_consent_epoch` consent generation counter read with `ai_summary_consent` to scope cached AI artifacts. |
| V30 | `V30__refresh_token_user_index.sql` | Full `(user_id, id)` refresh-token index for user-scoped reads that must include revoked rows. |
| V31 | `V31__reminder_claim_lease_wakeup_index.sql` | Partial index on claimed, unfired reminders for the scheduler's earliest wakeup lookup. |
| V32 | `V32__message_change_cursors.sql` | Per-conversation `change_version` / `sync_generation` columns powering negotiated sync v2 (`syncVersion=2` + `changeCursor`). |
| V33 | `V33__google_signup.sql` | Nullable `password_hash`; active users must have phone, password, or verified email. |
| V34 | `V34__e2ee_direct_chats.sql` | `e2ee_devices` public-key registry, `conversations.e2ee_enabled` (DIRECT only) and message ciphertext/envelope columns. |
| V35 | `V35__backfill_unversioned_messages.sql` | Backfills `change_version` on rows inserted outside the sync-v2 contract and raises each conversation's cursor. |
| V36 | `V36__admin_console.sql` | Staff roles, `admin_audit_log`, admin moderation tables. |
| V37 | `V37__message_translation.sql` | Message-translation cache and consent bookkeeping. |
| V38 | `V38__safety_block_report_stars.sql` | `user_blocks` directed edges, `reports` abuse filings with OPEN-dedupe, per-user `message_stars`, and `messages.peer_suppressed` for accepted-but-never-delivered sends. |
| V39 | `V39__disappearing_messages.sql` | Per-conversation disappearing-message timers and `messages.expires_at`. |
| V40 | `V40__call_media_type.sql` | `call_records.media_type` (`AUDIO` default, `AUDIO`/`VIDEO` check) for video-call history. |
| V41 | `V41__signup_email_otps.sql` | Signup verification OTP storage for email-confirmed registration. |
| V42 | `V42__chat_streaks.sql` | `conversation_streaks` (one row per DIRECT pair) and `user_streaks` (app check-in streak) with weekly grace day and reminder bookkeeping. |
| V43 | `V43__public_feed.sql` | `public_posts`, `public_comments`, `public_post_reactions`, `public_images`; extends `reports.target_type` with `POST`/`COMMENT`. |
| V44 | `V44__streak_contiguous_run_floors.sql` | Per-side contiguous-run floor columns (`low_cont`/`high_cont`, `open_cont`/`sent_cont`) on the streak tables so late-arriving records can still complete a streak day. |
| V45 | `V45__repair_applied_migration_drift.sql` | Forward repair of in-place edits to already-applied V36 (widen `admin_audit_log.target_id`, `alert_rules` name/description) and V28 (google nonce owner/binding columns); idempotent, and the V27→V28 rename is a manual `flyway repair` case documented in deploy-render.md. |
| V46 | `V46__scheduled_messages.sql` | `scheduled_messages` author queue (PENDING/SENT/CANCELED/FAILED, claim lease, retry backoff) with the `(sender_id, client_message_id)` idempotency key. |
| V47 | `V47__rag_context_revision.sql` | `conversations.ai_context_version` plus `rag_ask_cache.context_version`, with a message-change trigger and expiry index so derived RAG answers are replayable only against the exact source context. |
| V48 | `V48__message_embeddings_model_key.sql` | Widens `message_embeddings` to primary key `(message_id, model)` so local and external embedding identities can coexist for the same source message instead of overwriting each other. |
| V49 | `V49__access_token_version.sql` | Adds a per-user version for access-token revocation. |
| V50 | `V50__social_feature_controls.sql` | Singleton Social runtime switches and bilingual draft/published announcement state with revision-based optimistic concurrency. |
| V51 | `V51__feed_edit_and_search.sql` | Adds nullable `edited_at` columns on `public_posts` and `public_comments` and the `public.f_unaccent(body) gin_trgm_ops` index for accent- and case-insensitive feed search. |
| V52 | `V52__ephemeral_notes.sql` | Adds expiring account notes and close-friend selections tied to mutual contacts. |
| V53 | `V53__notes_everyone_audience.sql` | Adds `EVERYONE` to the account-note audience constraint. |
| V54 | `V54__feed_video_duration.sql` | Stores verified MP4 durations. Older assets can have a null duration. |
| V55 | `V55__social_moderation.sql` | Adds note moderation and revision-bound report evidence, report assignment, Shorts visibility controls, and report classification. |
| V56 | `V56__rag_shared_text_context.sql` | Tracks the source revision for shared text used by Hỏi AI and excludes sender-only text from that revision. |
| V57 | `V57__user_bio_conversation_wallpaper.sql` | Adds public `users.bio` (≤280 chars) and per-member `wallpaper_key`/`wallpaper_dim`. |
| V58 | `V58__rate_quota_counters.sql` | Durable hour/day rate and quota counters (`rate_quota_counters`) surviving restarts and LRU idle eviction. |
| V59 | `V59__perf_indexes.sql` | Additive performance indexes for feed image visibility, device-token lookup, Notes timeline and message reply/date lookups. |
| V60 | `V60__rag_context_watermark.sql` | Splits the AI context mutation epoch (`ai_context_version`) from the append-only watermark (`ai_context_seq`) and updates `rag_ask_cache`. |
| V61 | `V61__rag_fts_hybrid.sql` | Partial GIN index on `to_tsvector('simple', public.f_unaccent(content))` for conversation RAG hybrid retrieval and archive search. |
| V62 | `V62__activity_notifications_rich_media.sql` | Adds Social Activity Center storage, opt-in Social notifications, multi-photo feed posts and Notes photo stories. |
| V63 | `V63__pending_presigned_uploads.sql` | Persistent reservations for direct-to-S3 presigned uploads until finalize or expiry sweep. |
| V64 | `V64__pending_storage_deletions.sql` | Durable queue of storage keys whose owning retention row was deleted; objects are removed after commit and retried on failure. |
| V65 | `V65__pending_storage_deletion_retry_backoff.sql` | Adds `attempts` and `next_attempt_at` to `pending_storage_deletions` so repeated storage failures back off (capped at one day) instead of starving newer pending deletes; the first retry remains immediately eligible. |
| V66 | `V66__shared_conversation_wallpaper.sql` | Adds shared `conversations.wallpaper_key`, `conversations.wallpaper_dim`, and `conversations.wallpaper_image_key` columns (backfilled from `conversation_members`) so chat wallpapers sync to both sides including uploaded custom photos. |
| V67 | `V67__single_public_post_reaction_per_user.sql` | Collapses legacy multi-reaction rows to the newest emoji per `(post_id, user_id)` and adds a unique constraint so each user holds at most one reaction per feed post. |
| V68 | `V68__friend_requests.sql` | Adds pairwise requests, hidden suggestions and two activity kinds. |
| V69 | `V69__private_safety_signals.sql` | Adds high-risk signal references. |
| V70 | `V70__group_info_and_call_sessions.sql` | Adds group info settings and call session records. |
| V71 | `V71__account_login_events.sql` | Adds `account_login_events` sign-in audit table and indexes. |
| V72 | `V72__user_follows.sql` | Adds directional `user_follows` edges, indexes, and `USER_FOLLOWED` in `activity_notifications`. |
| V73 | `V73__e2ee_v2_signing.sql` | Adds per-device Ed25519 signing keys, `conversations.e2ee_version` (`1` or `2`), and the `E2EE_V2` ciphertext constraints. |
| V74 | `V74__activity_coalesce_and_cleanup.sql` | Preserves existing rows. Partial unique indexes coalesce future activity without overwriting superseded history. |
| V75 | `V75__presigned_upload_replay.sql` | Adds nullable unique upload IDs to chat and feed media. Each finalization attempt uses a fresh storage key. |
| V76 | `V76__profile_cover.sql` | Adds nullable `users.cover_url` for an optional public profile image. |
| V77 | `V77__personal_wallpaper.sql` | One private wallpaper per account. Reset erases content and retains only the account key and a fresh revision to reject stale uploads. |
| V78 | `V78__comment_replies_and_reactions.sql` | Optional parent reference with deletion setting it to null. At most one reaction per account and comment. |
| V79 | `V79__rag_media_context_revision.sql` | Extends the RAG context watermark trigger to indexed media (`IMAGE`/`VIDEO`/`AUDIO`/`FILE`) and bumps conversations holding eligible media once so pre-migration cached answers and history receipts cannot replay. |
| V80 | `V80__post_audience.sql` | Adds `public_posts.audience` (`EVERYONE`/`FRIENDS`/`ONLY_ME`, default `EVERYONE`) for post-audience visibility. |
| V81 | `V81__content_safety_signals.sql` | Reference-only `content_safety_signals` for public posts/comments (unique `(source_type, source_id)`, 7-day alert window indexes) and widens `public_comment_reactions.emoji` from six fixed emojis to any 1–16 character normalized emoji. |
| V82 | `V82__rag_index_query_alignment.sql` | Adds `idx_messages_conv_expires_active` for conversation-scoped disappearing-message expiry, drops the superseded `idx_msg_ai_context_expiry`, and adds `idx_messages_rag_media_scope` for media and structured-text payloads in RAG retrieval. |
| V83 | `V83__app_update_announcement.sql` | Adds the singleton `app_update_announcements` table so release-announcement FCM pushes only advance to a strictly higher version code and stay idempotent across restarts. |
| V84 | `V84__e2ee_admin_settings.sql` | Adds runtime admin-controlled E2EE policy settings (`e2ee_settings`, revisioned, default `max_active_devices=10`) with NULL activation/UI values inheriting env defaults. |
| V85 | `V85__admin_investigation_indexes.sql` | Adds additive admin investigation indexes on messages, reports, users and conversation_members for audit/report triage and search. |
| V86 | `V86__rag_backfill_checkpoint.sql` | Adds `rag_backfill_state` and a partial edited-at index so RAG embedding backfill resumes from a stored checkpoint instead of rescanning newest-first. |
| V87 | `V87__scope_rag_edited_index.sql` | Recreates `idx_messages_edited_at_id` with the RAG-eligible predicate (not deleted, text/media types) so per-conversation edited-delta queries keep the V19 planner path. |
| V88 | `V88__admin_report_workflow.sql` | Adds report resolution provenance (`resolved_by`/`resolved_at`/`resolution_reason`), an optimistic `resolution_revision`, an `updated_at` watermark and a per-report `report_events` timeline; `account_notes` gains hide provenance (`hidden_by`/`hidden_reason`). |
| V89 | `V89__admin_alert_triage_queue.sql` | Adds `message_alerts.resolution_reason` and optimistic `assignment_revision`, with assignee/unassigned/date-range indexes for the unified moderation queue. |
| V90 | `V90__admin_roles_mfa.sql` | Widens `users.role` to `USER`/`MODERATOR`/`ADMIN`/`AUDITOR`/`SUPPORT`; adds `admin_mfa_credentials` (encrypted TOTP secret), single-use `admin_mfa_recovery_codes`, and short-lived hashed `admin_step_up_tokens` bound to actor, purpose, access-token version and session. |
| V91 | `V91__admin_audit_governance.sql` | Adds a tamper-evident `admin_audit_log` hash chain (`prev_hash`/`row_hash`), asynchronous audit export jobs, saved audit filters, retention/archive governance and archive snapshot tables, and admin broadcast history. |
| V92 | `V92__admin_ops_settings.sql` | Adds the revisioned `admin_runtime_settings` key/value table for Ops/Release dashboard overrides (alert pipeline and expected release); absent rows inherit environment defaults. |
| V93 | `V93__e2ee_fleet_operations.sql` | Adds device revocation provenance (`e2ee_devices.revoked_by`, `revoke_reason`), `e2ee_settings.updated_reason`, the global roster index, and append-only `e2ee_policy_history` (revision, actor, before/after JSONB, reason, timestamp) for E2EE fleet operations. |
| V94 | `V94__admin_passkeys.sql` | Staff passkeys (WebAuthn): `admin_webauthn_credentials` (base64url credential id unique, raw COSE public key, sign counter, transports, optional AAGUID/label, soft revocation) and single-use `admin_webauthn_challenges` (`REGISTER`/`STEP_UP`, bound to actor, session and step-up purpose, 5-minute TTL). |
| V95 | `V95__app_update_email_announcements.sql` | Extends `app_update_announcements` with an atomic multi-instance email lease and high-water marker so each strictly higher release is emailed once; adds aggregate `mail_broadcast_log` delivery history. |
| V96 | `V96__structured_moderation_notices.sql` | Adds `user_notices.category` (`LEGACY` default, `ACCOUNT`/`MESSAGE`), optional `user_message` (blank rejected), and checks that legacy rows carry no custom message. |
| V97 | `V97__app_update_live_metadata.sql` | Persists webhook-published Android app-update live metadata (version, APK URL, SHA-256, release notes) on `app_update_announcements`. |
| V98 | `V98__conversation_bots.sql` | Suspended credential-free built-in bot identities, narrow credential constraints and per-conversation bot installation. |
| V99 | `V99__bot_membership_boundary.sql` | Durable exclusion of built-in bot identities from the human membership roster. |
| V100 | `V100__dynamic_bot_registry.sql` | `users.account_kind` HUMAN/BOT, dynamic `bots`/`bot_commands` registry, installation/membership epochs, durable `bot_updates`/`bot_dispatch_config`/`bot_credential_operations` and generic BOT-reference triggers. |
| V101 | `V101__admin_bot_governance.sql` | Adds `bots.admin_disabled_at`, `admin_disabled_by`, `admin_disabled_reason` and a consistency check so an ADMIN quarantine is distinct from the owner's enabled switch and cannot be cleared by the owner. |
| V102 | `V102__e2ee_full_policy_defaults.sql` | Enables the complete E2EE runtime policy by default in `e2ee_settings`: new activations allowed, signed v2 required, Android settings UI shown, and up to 20 active devices per user; admins can still override or disable it. |
| V103 | `V103__archive_query_indexes.sql` | Adds additive archive-query indexes aligned with media, file and link scans: `idx_msg_conv_archive_seq`, `idx_att_msg_id` and partial `idx_msg_conv_archive_links_seq`. |
| V104 | `V104__runtime_hotpath_indexes.sql` | Adds additive partial indexes for live call reconciliation and bot webhook head capture: `idx_call_records_live_state`, `idx_bot_updates_live_head` and `idx_bot_dispatch_config_webhook_active`. |
| V105 | `V105__drop_redundant_indexes.sql` | Drops nine redundant btree indexes covered by wider, unique or constraint-backed indexes: `idx_att_msg`, `idx_members_user`, `message_alerts_created_idx`, `idx_group_invite_links_token_hash`, `idx_public_post_images_image`, `idx_public_comments_author`, `idx_rag_ask_cache_conversation`, `idx_user_identities_user` and `idx_bots_username_id` (keeps `idx_user_device_tokens_token`). |
| V106 | `V106__user_email_notifications_opt_in.sql` | Adds `users.email_notifications_enabled BOOLEAN NOT NULL DEFAULT FALSE` so app release, admin announcement, and welcome emails are strictly opt-in (user-initiated security/OTP emails always send). |
| V107 | `V107__notification_controls_locale_and_indexes.sql` | Adds `users` quiet hours (`quiet_hours_enabled`, `quiet_hours_start_minute`, `quiet_hours_end_minute`, `quiet_hours_timezone`), quick push mute (`push_muted_until`), synced `preferred_language`, and four partial indexes (`idx_refresh_tokens_replay_scrub`, `idx_users_email_notifications_opt_in`, `idx_bots_external_active_webhook`, `idx_users_active_human_phone`). |
| V108 | `V108__web_push_subscriptions.sql` | Adds `web_push_subscriptions` table (`endpoint`, `p256dh`, `auth_secret`, `user_agent`, timestamps) with unique `(user_id, endpoint)` and lookup indexes for RFC 8291/8292 browser Web Push (VAPID). |

## Bots and slash commands

See [Bots + Slash Commands](bots-slash-commands.md) for built-in usage,
dynamic discovery/commands and routing, and
[BotFather and external bot delivery](botfather-external-bots.md) for the full
owner/Bot API, schema, locks, delivery transport and configuration contract. All
routes in this section use the regular human JWT; conversation reads require
membership, and group mutations require current ADMIN role. Direct members can
manage bots. Encrypted chats and the caller's own block are unavailable; a
peer's private block is not disclosed.

| Endpoint | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /api/v1/bots` | user | — | `200` `BotDto[]` (≤50; available built-ins first, then `(username,id)`) | 401 |
| `GET /api/v1/bots/discover` | user | Query `q?` (username prefix 0–32), `limit?` (1–50, default 20), `cursor?` (opaque, bound to normalized `q`) | `200` `BotPage{items,nextCursor}` keyset `(username,id)` | 400 `VALIDATION_FAILED` · 401 |
| `GET /api/v1/conversations/{conversationId}/bots` | member | — | `200` `ConversationBotsDto` (complete confirmed installed + uninstalled built-in profiles) | 401/403 · 404 |
| `PUT /api/v1/conversations/{conversationId}/bots/{username}` | member; group ADMIN | — | `200` `ConversationBotsDto` (idempotent enable; ≤32 installs) | 401/403 · 404 · `VALIDATION_FAILED` 400 · `E2EE_AI_UNAVAILABLE` / `BLOCKED` |
| `DELETE /api/v1/conversations/{conversationId}/bots/{username}` | member; group ADMIN | — | `200` `ConversationBotsDto` (idempotent disable; unavailable rows removable) | 401/403 · 404 · `VALIDATION_FAILED` 400 · `E2EE_AI_UNAVAILABLE` / `BLOCKED` |

`BotDto = {id, username, displayName, description, installed, kind, enabled,
metadataVersion, commands}` where commands contain `{command, description,
usage}`; `kind` is `BUILTIN`/`EXTERNAL`. `BotPage = {items, nextCursor}`.
`ConversationBotsDto = {bots, canManage, available, unavailableReason}` contains
the complete confirmed installed set plus uninstalled built-in profiles, not a
first discovery page. Discovery pages never replace installed state or slash
suggestions. No new send endpoint is added: slash commands use the existing
REST/STOMP message transports, and external replies use the Bot API below.
External bots, command definitions and updates live in Flyway V100 (see
[migration history](#migration-history)).

## BotFather owner API — `/api/v1/bots/me`

Human-JWT, camelCase DTOs, no-store responses. The current active HUMAN owner is
re-checked under locks; other-owner, built-in or deleted bots return `404
BOT_NOT_FOUND`. Only create/rotate return a raw token (`FreshBotCredential`),
once, with `Idempotency-Key` UUID; replaying the same operation+fingerprint
returns `409 TOKEN_ALREADY_ISSUED` with safe `details.botId`, a mismatched
operation/fingerprint returns `409 BOT_IDEMPOTENCY_CONFLICT`, and lost receipts
are reconciled by fetch plus an explicit new rotate. General bodies are bounded
to 64 KiB; only `PUT /api/v1/bots/me/{id}/commands` accepts 512 KiB raw UTF-8 JSON
(including whitespace/escapes). Token format is `nxb_<UUID>.<base64url-secret>`
(SHA-256 stored, constant-time; no cache/JWT fallback). Delete revokes/fences,
drops pending updates and clears webhook config/secret while keeping
users/history/username. Rotate/revoke/delete increment credential/delivery
generations and fence leases; revoke preserves pending.

| Endpoint | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /api/v1/bots/me` | owner JWT | Query `limit?` (1–50, default 20), `cursor?` | `200` `OwnerBotPage{items,nextCursor}` keyset `(createdAt,id)` | 400 `VALIDATION_FAILED` · 401 |
| `POST /api/v1/bots/me` | owner JWT | `{username, displayName, description}` + `Idempotency-Key: <uuid>` | `201` `FreshBotCredential{bot,token,credentialGeneration}` | 400 · `409 BOT_USERNAME_TAKEN` · `409 TOKEN_ALREADY_ISSUED` · `409 BOT_IDEMPOTENCY_CONFLICT` · 429 |
| `GET /api/v1/bots/me/{id}` | owner JWT | — | `200` `OwnerBotDto` | 401 · `404 BOT_NOT_FOUND` |
| `PATCH /api/v1/bots/me/{id}` | owner JWT | `{displayName?, description?, enabled?}` | `200` `OwnerBotDto` | 400 · 401 · `404 BOT_NOT_FOUND` |
| `PUT /api/v1/bots/me/{id}/commands` | owner JWT | `{commands:[{command, description, usageSuffix?}]}` (≤100; raw body ≤512 KiB) | `200` `CommandsDto{commands,metadataVersion}` (atomic replace) | 400 · 401 · 404 · 413 `PAYLOAD_TOO_LARGE` |
| `POST /api/v1/bots/me/{id}/token/rotate` | owner JWT | — + `Idempotency-Key: <uuid>` | `200` `FreshBotCredential` | 400 · 401 · 404 · `409 TOKEN_ALREADY_ISSUED` · `409 BOT_IDEMPOTENCY_CONFLICT` |
| `DELETE /api/v1/bots/me/{id}/token` | owner JWT | — | `200` `OwnerBotDto` (`credentialActive=false`) | 401 · `404 BOT_NOT_FOUND` |
| `DELETE /api/v1/bots/me/{id}` | owner JWT | — | `204` empty | 401 · `404 BOT_NOT_FOUND` |
| `PUT /api/v1/bots/me/{id}/webhook` | owner JWT | `{url, secretAction: KEEP\|REPLACE\|CLEAR, secretToken?, dropPendingUpdates=false}` | `200` `DeliveryDto` | 400 · 401 · 404 · `503 BOT_WEBHOOK_KEY_MISSING` |
| `DELETE /api/v1/bots/me/{id}/webhook` | owner JWT | Query `dropPendingUpdates?` | `200` `DeliveryDto` (`mode=POLLING`) | 401 · 404 |
| `GET /api/v1/bots/me/{id}/delivery` | owner JWT | — | `200` `DeliveryDto` (real READY/CLAIMED counts; safe error code) | 401 · 404 |
| `POST /api/v1/bots/me/{id}/webhook/test` | owner JWT | — | `200` `WebhookTestResultDto{reachable,statusCode,errorCode,durationMs,testedAt}` (signed `ping`; no queue/status mutation; 10/min per bot) | 400 · 401 · `403 BOT_UNAVAILABLE` · 404 · 429 · `503 BOT_WEBHOOK_KEY_MISSING` |

`OwnerBotDto = {id, username, displayName, description, enabled, commands,
metadataVersion, credentialActive, credentialGeneration, createdAt, delivery,
adminDisabled, adminDisabledReason}`;
`DeliveryDto = {mode, url, secretConfigured, pendingUpdateCount,
inFlightCount, lastSuccessAt, lastErrorAt, lastErrorCode, nextRetryAt,
generation}`. `WebhookTestResultDto = {reachable, statusCode, errorCode,
durationMs, testedAt}`. `OwnerBotPage = {items, nextCursor}`. Owner quota is 20
non-deleted bots; username `^[a-z][a-z0-9_]{4,31}$` ending `bot`, immutable and
unique including tombstones; `displayName` 1–60 (non-blank); `description` 0–512; command
`^[a-z0-9_]{1,32}$`, description 1–256, `usageSuffix` ≤128, ≤100 unique rows.

## Bot API — `/api/v1/bot-api`

Isolated `@Order(1)` security chain authenticated **only** by exactly one
`X-NexaChat-Bot-Token` header. `Authorization`, duplicate token headers and
query/path credential keys are rejected with `401 BOT_TOKEN_INVALID`; the
principal carries only `(botId, credentialGeneration)` and has no human
JWT/STOMP privileges. Every method is POST JSON; all success/error responses
are no-store. Envelopes: success `{ok:true,result}`; failure
`{ok:false,error_code:HTTP,code,description,parameters?}` with the actual HTTP
status and bounded `Retry-After`/`parameters.retry_after` for 429. `Update` and
`BotMessage` are snake_case; int64 fields are JSON integers (JS clients use
lossless parsing/`BigInt`). Unknown/camelCase/Telegram-only fields return
`400 UNSUPPORTED_FIELD`; general bodies are ≤64 KiB and only `setMyCommands`
accepts raw serialized UTF-8 JSON ≤512 KiB (524,288 bytes) before parsing.

| Endpoint | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `POST /api/v1/bot-api/getMe` | bot token | `{}` | `200` `{id,username,display_name,is_bot:true,commands}` | 400 · 401 · 403 |
| `POST /api/v1/bot-api/getUpdates` | bot token | `{offset?, limit? 1..100 default 100, timeout? 0..30 default 0}` | `200` `Update[]` ascending | 400 `BOT_OFFSET_INVALID` · 401 · 403 · 409 `BOT_WEBHOOK_ACTIVE` / `BOT_POLL_CONFLICT` / `BOT_DELIVERY_CHANGED` · 429 · 503 `BOT_DELIVERY_CAPACITY` |
| `POST /api/v1/bot-api/sendMessage` | bot token | `{chat_id, text, source_update_id, reply_to_message_id, client_message_id}` (UUIDs/int64/text) | `200` `BotMessage` | 400 · 401 · 403 `BOT_UNAVAILABLE`/`BOT_CHAT_UNAVAILABLE` · 404 `BOT_SOURCE_NOT_FOUND` · 409 `BOT_IDEMPOTENCY_CONFLICT` · 429 |
| `POST /api/v1/bot-api/setMyCommands` | bot token | `{commands:[{command,description,usage_suffix?}]}` (raw ≤512 KiB) | `200` `true` | 400 · 401 · 403 · 413 · 429 |
| `POST /api/v1/bot-api/getMyCommands` | bot token | `{}` | `200` `[{command,description,usage_suffix}]` | 400 · 401 · 403 |
| `POST /api/v1/bot-api/deleteMyCommands` | bot token | `{}` | `200` `true` | 400 · 401 · 403 · 429 |
| `POST /api/v1/bot-api/setWebhook` | bot token | `{url, secret_token?, drop_pending_updates?}` | `200` `true` | 400 · 401 · 403 · 409 · 429 · 503 `BOT_WEBHOOK_KEY_MISSING` |
| `POST /api/v1/bot-api/deleteWebhook` | bot token | `{drop_pending_updates?}` | `200` `true` | 400 · 401 · 403 · 409 · 429 |
| `POST /api/v1/bot-api/getWebhookInfo` | bot token | `{}` | `200` `{url,pending_update_count,max_connections:1,last_error_date?,last_error_message?,secret_configured,generation}` | 400 · 401 · 403 |

Every Bot API path is POST-only. Non-POST methods other than `TRACE` return the
bot envelope `405 METHOD_NOT_ALLOWED`:

| Path | Rejected methods |
|---|---|
| `/api/v1/bot-api/getMe` | `GET /api/v1/bot-api/getMe`, `HEAD /api/v1/bot-api/getMe`, `PUT /api/v1/bot-api/getMe`, `PATCH /api/v1/bot-api/getMe`, `DELETE /api/v1/bot-api/getMe`, `OPTIONS /api/v1/bot-api/getMe`, `TRACE /api/v1/bot-api/getMe` |
| `/api/v1/bot-api/getUpdates` | `GET /api/v1/bot-api/getUpdates`, `HEAD /api/v1/bot-api/getUpdates`, `PUT /api/v1/bot-api/getUpdates`, `PATCH /api/v1/bot-api/getUpdates`, `DELETE /api/v1/bot-api/getUpdates`, `OPTIONS /api/v1/bot-api/getUpdates`, `TRACE /api/v1/bot-api/getUpdates` |
| `/api/v1/bot-api/sendMessage` | `GET /api/v1/bot-api/sendMessage`, `HEAD /api/v1/bot-api/sendMessage`, `PUT /api/v1/bot-api/sendMessage`, `PATCH /api/v1/bot-api/sendMessage`, `DELETE /api/v1/bot-api/sendMessage`, `OPTIONS /api/v1/bot-api/sendMessage`, `TRACE /api/v1/bot-api/sendMessage` |
| `/api/v1/bot-api/setMyCommands` | `GET /api/v1/bot-api/setMyCommands`, `HEAD /api/v1/bot-api/setMyCommands`, `PUT /api/v1/bot-api/setMyCommands`, `PATCH /api/v1/bot-api/setMyCommands`, `DELETE /api/v1/bot-api/setMyCommands`, `OPTIONS /api/v1/bot-api/setMyCommands`, `TRACE /api/v1/bot-api/setMyCommands` |
| `/api/v1/bot-api/getMyCommands` | `GET /api/v1/bot-api/getMyCommands`, `HEAD /api/v1/bot-api/getMyCommands`, `PUT /api/v1/bot-api/getMyCommands`, `PATCH /api/v1/bot-api/getMyCommands`, `DELETE /api/v1/bot-api/getMyCommands`, `OPTIONS /api/v1/bot-api/getMyCommands`, `TRACE /api/v1/bot-api/getMyCommands` |
| `/api/v1/bot-api/deleteMyCommands` | `GET /api/v1/bot-api/deleteMyCommands`, `HEAD /api/v1/bot-api/deleteMyCommands`, `PUT /api/v1/bot-api/deleteMyCommands`, `PATCH /api/v1/bot-api/deleteMyCommands`, `DELETE /api/v1/bot-api/deleteMyCommands`, `OPTIONS /api/v1/bot-api/deleteMyCommands`, `TRACE /api/v1/bot-api/deleteMyCommands` |
| `/api/v1/bot-api/setWebhook` | `GET /api/v1/bot-api/setWebhook`, `HEAD /api/v1/bot-api/setWebhook`, `PUT /api/v1/bot-api/setWebhook`, `PATCH /api/v1/bot-api/setWebhook`, `DELETE /api/v1/bot-api/setWebhook`, `OPTIONS /api/v1/bot-api/setWebhook`, `TRACE /api/v1/bot-api/setWebhook` |
| `/api/v1/bot-api/deleteWebhook` | `GET /api/v1/bot-api/deleteWebhook`, `HEAD /api/v1/bot-api/deleteWebhook`, `PUT /api/v1/bot-api/deleteWebhook`, `PATCH /api/v1/bot-api/deleteWebhook`, `DELETE /api/v1/bot-api/deleteWebhook`, `OPTIONS /api/v1/bot-api/deleteWebhook`, `TRACE /api/v1/bot-api/deleteWebhook` |
| `/api/v1/bot-api/getWebhookInfo` | `GET /api/v1/bot-api/getWebhookInfo`, `HEAD /api/v1/bot-api/getWebhookInfo`, `PUT /api/v1/bot-api/getWebhookInfo`, `PATCH /api/v1/bot-api/getWebhookInfo`, `DELETE /api/v1/bot-api/getWebhookInfo`, `OPTIONS /api/v1/bot-api/getWebhookInfo`, `TRACE /api/v1/bot-api/getWebhookInfo` |

`TRACE` is rejected on every Bot API path with `400` by Spring Security's
`StrictHttpFirewall` before the bot chain or controller runs (no bot envelope):

```text
TRACE /api/v1/bot-api/getMe
TRACE /api/v1/bot-api/getUpdates
TRACE /api/v1/bot-api/sendMessage
TRACE /api/v1/bot-api/setMyCommands
TRACE /api/v1/bot-api/getMyCommands
TRACE /api/v1/bot-api/deleteMyCommands
TRACE /api/v1/bot-api/setWebhook
TRACE /api/v1/bot-api/deleteWebhook
TRACE /api/v1/bot-api/getWebhookInfo
```

Polling offset ACK, returned-prefix gap semantics, webhook URL/DNS/TLS policy,
encrypted secrets, retry/lease/generation rules and the stable key are documented
in [botfather-external-bots.md](botfather-external-bots.md). The Bot API is
NexaChat-specific, not a complete Telegram API; unsupported fields are rejected
rather than silently ignored.
## Operational notes

### Configuration keys and defaults

| Key | Default | Meaning |
|---|---|---|
| `nexachat.message.recall-window` | `PT24H` | Author recall window; inclusive boundary; valid `PT1M`–`P7D`; a current group admin bypasses it. |
| `nexachat.auth.refresh-replay.key` (`NEXACHAT_REFRESH_REPLAY_KEY`) | empty | Optional Base64 encoding of exactly 32 random bytes; enables encrypted response recovery for matching keyed refresh retries during the fixed 30-second window. |
| `nexachat.auth.sign-in-budget.max-failures` (`NEXACHAT_AUTH_SIGN_IN_BUDGET_MAX_FAILURES`) | `10` | Failed sign-in attempts one account admits per window on `POST /auth/login` before `429 SIGN_IN_LOCKED`; the budget is shared across both identifier paths of the account and resets on a successful sign-in. Values below 1 fail startup. |
| `nexachat.auth.sign-in-budget.window-seconds` (`NEXACHAT_AUTH_SIGN_IN_BUDGET_WINDOW_SECONDS`) | `900` | Refill window for the per-account budget; after a drain one attempt is re-admitted every `window/max-failures`. |
| `nexachat.google.signin.enabled` (`NEXACHAT_GOOGLE_SIGNIN_ENABLED`) | `false` | Enables the Google Identity endpoints; every one answers 404 while off. |
| `nexachat.google.signin.web-client-id` (`NEXACHAT_GOOGLE_WEB_CLIENT_ID`) | empty | Required when the feature is on; the expected `aud` of the ID token and the client ID the Android app passes to Credential Manager. |
| `nexachat.google.signin.android-client-ids` (`NEXACHAT_GOOGLE_ANDROID_CLIENT_IDS`) | empty | Required when Google sign-in is enabled; comma-separated Android OAuth client IDs trusted as the ID token's `azp`. |
| `nexachat.google.signin.issuer` (`NEXACHAT_GOOGLE_SIGNIN_ISSUER`) | `accounts.google.com,https://accounts.google.com` | Comma-separated exact allowed ID-token `iss` claims; replaces the default list, and blank/empty configuration fails startup. |
| `nexachat.google.signin.jwks-uri` (`NEXACHAT_GOOGLE_JWKS_URI`) | `https://www.googleapis.com/oauth2/v3/certs` | Google's rotating public keys; override only for tests. |
| `nexachat.google.signin.nonce-ttl-seconds` (`NEXACHAT_GOOGLE_NONCE_TTL_SECONDS`) | `300` | Single-use nonce lifetime. |
| `nexachat.google.signin.signup-enabled` (`NEXACHAT_GOOGLE_SIGNUP_ENABLED`) | `false` | When true with Google sign-in enabled, an unknown `sub` on `POST /auth/google` creates a new account (`201` + `newAccount:true`). |
| `nexachat.google.signin.web-signin-enabled` (`NEXACHAT_GOOGLE_WEB_SIGNIN_ENABLED`) | `false` | Separate owner opt-in for exposing the browser Social client ID as `googleWebClientId` on `GET /api/social/v1/config`; only effective when Google sign-in, web Social and a web client ID are enabled/configured. |
| `nexachat.sync.max-reaction-updates` | `200` | Reaction events scanned per conversation per delta request. |
| `nexachat.sync.reaction-retention-days` | `30` | Reaction-event purge window; an older `since` forces `reactionsFullRefresh`. |
| `nexachat.reminders.enabled` | `true` | Enables the due-time reminder poll (`ReminderScheduler`); the purge job is configured separately under `nexachat.retention.jobs`. |
| `nexachat.reminders.poll-interval-ms` | `1000` | Reminder poll cadence. |
| `nexachat.reminders.initial-delay-ms` | `5000` | First poll delay after startup. |
| `nexachat.reminders.batch-size` | `10` | Due reminders claimed per poll. |
| `nexachat.reminders.claim-lease-seconds` | `600` | Claim lease; a crashed claim becomes due again after this. |
| `nexachat.retention.jobs.reminders.retention-days` | `30` | Completed one-off reminders are purged after this many days; the job is opt-in (`nexachat.retention.jobs.reminders.enabled`, default `false`). |
| `nexachat.reminders.push-timeout-ms` | `10000` | Reminder FCM fan-out timeout. |
| `nexachat.scheduled.enabled` | `true` | Enables the scheduled-message dispatcher (`ScheduledMessageScheduler`). |
| `nexachat.scheduled.poll-ms` | `15000` | Maximum idle between due-row scans; the timer wakes earlier at the next due/lease-expiry/retry instant. |
| `nexachat.scheduled.batch-size` | `20` | Due rows claimed per scan. |
| `nexachat.scheduled.claim-lease-seconds` | `60` | Claim lease; a crashed claim becomes dispatchable again after this. The same value bounds the DELETE cancel guard. |
| `nexachat.scheduled.drain-budget-ms` | `30000` | Per-tick budget for draining due batches before yielding. |
| `nexachat.scheduled.worker-threads` | `4` | Per-row send+mark worker pool size. |
| `nexachat.group.max-members` | `100` | Group capacity enforced on invite joins and approvals (minimum 2). |
| `nexachat.rate-limit.labels.writes-per-minute` | `30` | Shared label create/patch/delete/assign/unassign budget. |
| `nexachat.rate-limit.polls.create-per-minute` | `10` | Poll creation budget. |
| `nexachat.rate-limit.polls.votes-per-minute` | `120` | Vote/retract budget. |
| `nexachat.rate-limit.polls.manage-per-minute` | `30` | Close/delete budget. |
| `nexachat.rate-limit.invite.resolve-per-minute` | `60` | Invite preview budget, per user and per client IP. |
| `nexachat.rate-limit.invite.join-per-minute` | `20` | Invite join budget, per user and per client IP. |
| `nexachat.rate-limit.reminders.create-per-minute` | `30` | Reminder creation budget. |
| `nexachat.rate-limit.scheduled.create-per-minute` | `30` | Scheduled-message creation budget. |
| `nexachat.rate-limit.messages.edit-delete-per-minute` | `30` | Shared message edit/delete budget. |
| `nexachat.rate-limit.messages.conversation-mutation-per-minute` | `10` | Per-user budget for conversation creation (direct/group)/rename, disappearing-timer toggles, the E2EE toggle and `PUT`/`DELETE …/ai-opt-out`. |
| `nexachat.rate-limit.messages.conversation-membership-per-minute` | `30` | Per-user budget for group membership mutations (add, remove, leave) and join-request approve/reject. |
| `nexachat.rate-limit.group-call.join-per-minute` | `10` | Per-user budget for `POST …/group-call/join`. |
| `nexachat.rate-limit.group-call.poll-per-minute` | `120` | Per-user budget for `POST …/group-call/poll` (the web client polls every 1–2 s). |
| `nexachat.rate-limit.group-call.active-per-minute` | `120` | Per-user budget for `GET …/group-call/active` discovery (separate from the in-call `poll` bucket). |
| `nexachat.rate-limit.group-call.signal-per-minute` | `300` | Per-user budget for `POST …/group-call/signal` (covers a full six-seat mesh setup, mute/camera toggles and an immediate reconnect/second call within a minute). |
| `nexachat.rate-limit.group-call.signal-pair-per-minute` | `90` | Per-sender, per-recipient budget for `POST …/group-call/signal`. |
| `nexachat.rate-limit.group-call.leave-per-minute` | `60` | Per-user budget for `POST …/group-call/leave`. |
| `nexachat.rate-limit.messages.streak-check-in-per-minute` | `10` | Per-user budget for `POST /streaks/check-in`. |
| `nexachat.rate-limit.messages.search-per-minute` | `60` | Message search budget. |
| `nexachat.rate-limit.messages.scheduled-send-per-minute` | `60` | Per-sender smoothing for scheduled-message dispatch; a denied attempt releases the claim for the bucket's retry-after. |
| `nexachat.rate-limit.stomp.messages-per-window` | `30` | STOMP message sends per `window-seconds` (10). |
| `nexachat.rate-limit.stomp.typing-per-window` | `60` | STOMP typing frames per `typing-window-seconds` (10). |
| `nexachat.rate-limit.stomp.acks-per-window` | `120` | STOMP delivery/read ack frames per `ack-window-seconds` (10). |
| `nexachat.streaks.enabled` | `true` | Master switch for recording streak progress from sends and check-ins. |
| `nexachat.streaks.reminders-enabled` | `true` | Runs the daily `STREAK_REMINDER` push job (`StreakReminderJob`). |
| `nexachat.streaks.zone` | `UTC` | IANA zone streak days are measured in; invalid ids fail startup. |
| `nexachat.streaks.reminder-hour` | `20` | Local hour (0–23, in the streak zone) the daily reminder push goes out at. |
| `nexachat.streaks.reminder-min-count` | `3` | Smallest chain length that triggers a reminder push. |
| `nexachat.retention.jobs.public-feed.enabled` | `false` | Opt-in hard-purge job for soft-deleted feed content and unbound images. |
| `nexachat.retention.jobs.public-feed.retention-days` | `30` | Soft-deleted posts/comments are purged after this many days. |
| `nexachat.retention.jobs.public-feed.unbound-hours` | `24` | Uploaded feed images never bound to a post are purged after this many hours. |
| `NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY` | empty | Base64 of exactly 32 random bytes for AES-GCM webhook secret encryption; the same key on all replicas. Blank keeps polling/replies usable while webhook config returns `503 BOT_WEBHOOK_KEY_MISSING` and the worker fails closed; malformed supplied key fails startup. Never commit a real key. |
| `nexachat.bot.delivery.dns.*` | threads 2, queue 16, timeout 2000 ms, max-answers 8 | Bounded public DNS resolution limits for webhook destinations. |
| `nexachat.bot.delivery.http.*` | pool 1s, connect 2s, TLS 2s, read 4s, total 10s, concurrency 4, request 64 KiB, response 4 KiB, headers 16 KiB/64/8 KiB | Per-attempt outbound webhook limits. |
| `nexachat.bot.delivery.worker.*` | lease 30s, retry-max 300s, ttl 24h, cleanup 200 | Webhook worker lease/retry/TTL/cleanup bounds. |
| `nexachat.bot.delivery.encryption.key-version` | `1` | AAD key version bound to encrypted webhook secrets. |
| `nexachat.bot.poll.refresh-ms` / `cleanup-ms` | `500` / `60000` | Polling refresh and bounded TTL cleanup cadence. |

These keys are Spring properties; override them with the matching
`NEXACHAT_*` environment variable (relaxed binding) or a profile-specific
`application.yml`. The full operator table — `DATABASE_*`, `JWT_SECRET`,
`FCM_*`, summary/RAG and management settings — is in
[`docs/operations/operations.md`](../operations/operations.md#configuration).

### Feature defaults and ceilings

- **Mute:** `mutedUntil` must be in the future and at most 365 days out;
  `forever` is the explicit escape hatch. Mute expiry is lazy.
- **Conversation pin:** at most 5 pinned conversations per user; re-pinning an
  already pinned conversation is idempotent.
- **Labels:** at most 10 labels per user, 30 Unicode characters each, 3 labels
  per conversation.
- **Polls:** 2–10 options, question 1–200 chars, option 1–100 chars, optional
  expiry up to 30 days.
- **Reminders:** title 1–200 chars, `remindAt` up to 365 days ahead, at most 50
  active reminders per conversation.
- **Invite links:** 256-bit token, SHA-256 hashed storage, optional expiry up to
  30 days, optional `maxUses`, one active link per group.
- **Message pins:** at most 3 pinned messages per conversation, group-admin
  gated.
- **Recall:** 24-hour default window, inclusive boundary; a current group admin
  may recall any group message regardless of age.
- **BotFather/external bots:** owner quota 20 bots; conversation install cap 32;
  discovery `q` 0–32 chars and limit 1–50 (default 20); command defs ≤100 per bot
  (`^[a-z0-9_]{1,32}$`, description 1–256 codepoints, suffix ≤128); update queue
  cap 10,000/bot; TTL `min(source expiry, 24h)`; poll waiters 100; webhook one
  in-flight/bot, global 4. Owner/bot general JSON body ≤64 KiB; command-only
  `setMyCommands`/`PUT commands` raw UTF-8 JSON ≤512 KiB including whitespace
  and escapes. Bot `sendMessage` text is 1–4096 Unicode codepoints and
  attributed content ≤10,000 UTF-16 units. Webhook URLs ≤2048 chars on HTTPS
  443/8443; webhook secret `[A-Za-z0-9_-]{1,256}`.

## Conventions

- **Base URL:** `http://localhost:8080` · **Path prefix:** `/api/v1`
- **Auth:** JWT access token in the `Authorization: Bearer <accessToken>`
  header. Public (no token): `POST /auth/register`, `POST /auth/register/email-code`,
  `POST /auth/register/email`, `POST /auth/login`,
  `POST /auth/refresh`, `POST /auth/password-reset/request`,
  `POST /auth/password-reset/confirm`, `POST /account-deletion/request`,
  `POST /account-deletion/confirm`, `POST /auth/google`,
  `POST /auth/google/nonce` (Google sign-in; 404 while disabled),
  `/actuator/health`, and the `/ws` handshake (the JWT travels in the STOMP
  CONNECT frame there instead).
- **Tokens:** access TTL 900 s (`accessTokenExpiresIn`); refresh TTL 14 days;
  refresh tokens rotate on use; replaying a spent rotated token revokes the
  token family, while replaying a token revoked without a successor (logout,
  logout-all, password change/reset) only returns `TOKEN_REUSED`;
  `PATCH /auth/password` revokes other sessions by design.
- **Content type:** `application/json` unless noted (user/group avatars and
  attachments use `multipart/form-data`). Timestamps are ISO-8601 UTC (`Instant`).
- **Bot API auth/envelope exception:** `/api/v1/bot-api/**` uses its own
  isolated security chain with exactly one `X-NexaChat-Bot-Token` header (no
  Bearer JWT) and the bot envelope `{ok:true,result}` /
  `{ok:false,error_code,code,description,parameters?}`; every method is POST
  snake_case. See [Bot API](#bot-api--apiv1bot-api).
- **Error envelope** (all non-2xx responses):

  ```json
  {
    "error": {
      "code": "RATE_LIMITED",
      "message": "Rate limit exceeded, try again later",
      "details": { "retryAfterSeconds": 12 }
    }
  }
  ```

  `details` is omitted when empty. Codes come from
  `common/error/ApiErrorCode.java`, including `CALL_NOT_FOUND` (404) and
  `CALL_STATE_INVALID` (409), which are shared by the direct-call and
  group-call routes. `TOO_FEW_MESSAGES` on the conversation summary route is an
  endpoint-specific code documented in its section.

### Error code reference

| Code | HTTP | Meaning |
|---|---|---|
| `VALIDATION_FAILED` | 400 | Body failed bean validation or a service rule |
| `INVALID_CREDENTIALS` | 401 | Unknown email or phone, or wrong password, on login |
| `TOKEN_EXPIRED` | 401 | Access/refresh token past its TTL |
| `TOKEN_INVALID` | 401 | Malformed, unknown or revoked token |
| `TOKEN_REUSED` | 401 | Spent refresh token presented again under strict reuse rules (family revoked) |
| `REFRESH_RECOVERY_UNAVAILABLE` | 409 | Keyed retry cannot recover the original response; this error does not itself revoke the refresh family |
| `REFRESH_SERVICE_UNAVAILABLE` | 503 | Replay-response encryption failed during rotation |
| `UNAUTHORIZED` | 401 | Missing/invalid Bearer token |
| `INVALID_OR_EXPIRED_CODE` | 400 | Recovery code is wrong, expired, consumed, or unavailable. Also returned when a passwordless account asks `POST /users/me/deletion-code` without a verified email (`EMAIL_NOT_VERIFIED` is not a code) |
| `WRONG_PASSWORD` | 401 | `oldPassword` did not match on password change, the re-auth password did not match on link/unlink, the password did not match on `DELETE /users/me`, or the current password was missing/wrong on `PUT /users/me/email` |
| `GOOGLE_SIGN_IN_FAILED` | 401 | The Google ID token failed signature/issuer/audience/expiry/nonce verification |
| `GOOGLE_ACCOUNT_NOT_LINKED` | 404 | The Google account is not linked to a NexaChat account |
| `GOOGLE_ACCOUNT_ALREADY_LINKED` | 409 | That Google account (or another one for this user) is already linked |
| `LAST_SIGN_IN_METHOD` | 409 | Unlinking would leave the account with no password to sign in with |
| `GOOGLE_EMAIL_IN_USE` | 409 | Google sign-up refused because that verified email already belongs to another active account |
| `NO_PASSWORD_SET` | 409 | Password change refused because the account has no password hash |
| `PASSWORD_REQUIRED` | 409 | `POST /users/me/deletion-code` refused because the account has a password hash |
| `REAUTH_REQUIRED` | 403 | `PUT /users/me/email` refused because a passwordless account lacks a valid proof from its linked Google identity. No code is sent |
| `FORBIDDEN` | 403 | Authenticated but not allowed |
| `ACCOUNT_SUSPENDED` | 403 | Sign-in (password or Google) attempted on a suspended account |
| `PHONE_EXISTS` | 409 | Register: phone already registered |
| `EMAIL_ALREADY_IN_USE` | 409 | Recovery email is already verified on another active account |
| `MAIL_UNAVAILABLE` | 503 | No configured mail provider is available for an authenticated email operation |
| `USER_NOT_FOUND` | 404 | Target user does not exist |
| `NOTICE_NOT_FOUND` | 404 | Unknown moderation notice on `POST /users/me/notices/{noticeId}/read` |
| `ALREADY_CONTACT` | 409 | Contact already present |
| `FRIEND_REQUEST_PENDING` | 409 | Friend-request send refused because the target already has a pending request to the caller; the caller must accept or decline it instead |
| `CONVERSATION_NOT_FOUND` | 404 | Conversation id does not exist |
| `NOT_MEMBER` | 403 | Caller is not a member of the conversation |
| `NOT_ADMIN` | 403 | Required role check failed: group-admin action (member ops, group pin, poll close/delete, `mentionAll`) or admin-console role gate (non-ADMIN staff, stale/demoted staff, or read-only staff on an operator/ADMIN route) |
| `NOT_A_GROUP` | 400 | Operation requires a GROUP conversation (poll, invite link, mention) |
| `POLL_NOT_FOUND` | 404 | Poll missing, deleted, or belongs to another conversation |
| `POLL_CLOSED` | 409 | Vote/retract attempted after explicit close or expiry |
| `NOT_MESSAGE_AUTHOR` | 403 | Caller is not the message author |
| `MESSAGE_NOT_FOUND` | 404 | Message missing or belongs to another conversation |
| `POST_NOT_FOUND` | 404 | Feed post missing, hidden/deleted for the caller, or reported target absent |
| `COMMENT_NOT_FOUND` | 404 | Feed comment missing, hidden/deleted for the caller, or reported target absent |
| `INVALID_TIME_ZONE` | 400 | `timeZone` on the summary request is not a valid IANA id or offset |
| `MESSAGE_DELETED` | 409 | Deleted message cannot be edited, reacted to, or pinned |
| `RECALL_WINDOW_EXPIRED` | 409 | The author tried to recall a live message after the recall window |
| `FILE_NOT_FOUND` | 404 | Stored file / attachment key missing |
| `ATTACHMENT_NOT_FOUND` | 404 | Attachment record does not exist |
| `PIN_LIMIT` | 409 | Conversation already has the maximum 3 pinned messages |
| `CONVERSATION_PIN_LIMIT` | 409 | User already pinned the maximum 5 conversations |
| `BLOCKED` | 403 | The caller blocked the target — sending a direct message, calling, or approving that user's join request requires unblocking first. The blocked side never receives this code |
| `IDEMPOTENCY_KEY_REUSED` | 409 | Same `Idempotency-Key` reused for a different endpoint or payload |
| `MIME_NOT_ALLOWED` | 415 | Uploaded bytes failed the magic-byte sniff |
| `FILE_TOO_LARGE` | 413 | Upload exceeds the configured max size |
| `PAYLOAD_TOO_LARGE` | 413 | JSON request body exceeds `nexachat.security.max-json-body-bytes` (default 1 MiB); owner/bot JSON bodies use the stricter 64 KiB / 512 KiB command-only bounds |
| `UNSUPPORTED_FIELD` | 400 | Strict owner/bot JSON contained an unknown field (including camelCase aliases in Bot API requests) |
| `BOT_NOT_FOUND` | 404 | Owner bot id is absent, other-owner, built-in or deleted |
| `BOT_USERNAME_TAKEN` | 409 | Bot username is already used (including tombstones) |
| `TOKEN_ALREADY_ISSUED` | 409 | Same create/rotate operation id and fingerprint already issued a one-time token; reconcile and rotate explicitly |
| `BOT_IDEMPOTENCY_CONFLICT` | 409 | Same idempotency key reused for a different operation/fingerprint or the same `client_message_id` with different reply content |
| `BOT_TOKEN_INVALID` | 401 | Missing/malformed/revoked/stale bot token or invalid Bot API credential placement (generic) |
| `BOT_UNAVAILABLE` | 403 | Bot disabled/deleted, owner inactive or suspended |
| `BOT_SOURCE_NOT_FOUND` | 404 | Bot update/source is absent, recalled, edited, expired or otherwise ineligible |
| `BOT_CHAT_UNAVAILABLE` | 403 | Conversation/E2EE/block/install is not available for this bot update (no peer-block detail) |
| `BOT_OFFSET_INVALID` | 400 | `getUpdates` offset is negative or greater than `next_update_id + 1` |
| `BOT_WEBHOOK_ACTIVE` | 409 | Polling requested while the bot is in WEBHOOK mode |
| `BOT_POLL_CONFLICT` | 409 | Another poll lease is active for this bot |
| `BOT_DELIVERY_CHANGED` | 409 | Delivery configuration/generation changed under an in-flight poll or claim |
| `BOT_QUEUE_FULL` | 429 | Bot update queue reached the 10,000 pending cap |
| `BOT_WEBHOOK_KEY_MISSING` | 503 | Webhook encryption key is not configured; webhook config/delivery fails closed |
| `BOT_DELIVERY_CAPACITY` | 503 | Bounded poll waiter/delivery capacity is exhausted |
| `RATE_LIMITED` | 429 | Per-user/IP rate limit exceeded |
| `SIGN_IN_LOCKED` | 429 | The account's shared failed-sign-in budget is exhausted (`details.retryAfterSeconds`, `details.scope=account`); only possible for an account that exists |
| `CALL_NOT_FOUND` | 404 | Direct-call id unknown or expired, or a group-call session/signal target is missing, expired, foreign or (for signaling) blocked |
| `CALL_STATE_INVALID` | 409 | Direct-call frame incompatible with the current call state, or a group-call join refused because the caller is busy, the room already holds six active sessions, or the visible-peer count disagrees with the active-session count |
| `E2EE_DEVICE_CONFLICT` | 409 | Device id reused with a different key/owner, or the id was revoked |
| `E2EE_DEVICE_LIMIT` | 409 | User already has 10 active devices |
| `E2EE_UNSUPPORTED_CONVERSATION` | 409 | E2EE state read/toggle attempted on a non-DIRECT conversation |
| `E2EE_PEER_NOT_READY` | 409 | Enabling E2EE, or a new encrypted send, while any current member has zero active E2EE devices; the send is refused before persistence or push |
| `E2EE_V1_ACTIVATION_DISABLED` | 409 | New E2EE activation while the experimental rollout flag is off — only false→true; reads and disabling stay allowed |
| `E2EE_V2_REQUIRED` | 409 | Admin policy requires signed E2EE v2 for new activations, and either a member device lacks an Ed25519 signing key or the chat has legacy v1 history |
| `E2EE_SETTINGS_CONFLICT` | 409 | Stale `expectedRevision` on `PATCH /api/v1/admin/e2ee/settings` |
| `SCHEDULED_LIMIT` | 409 | Sender already has 50 PENDING scheduled messages in the conversation (`details.limit = 50`) |
| `SCHEDULED_INVALID` | 409 | Scheduled-message `clientMessageId` replayed after the row reached a terminal state (`details.status`) |
| `DISPATCHING` | 409 | Scheduled message cannot be canceled — a dispatch claim is in flight or the row already terminated (`details.status`) |
| `E2EE_REQUIRED` | 409 | Plaintext write refused in an `e2ee_enabled` conversation: a send without `encryption` (`E2EE_V1` for version 1, `E2EE_V2` for version 2), or create/update of a reminder or scheduled message |
| `E2EE_NOT_ENABLED` | 409 | `encryption` sent to a conversation that is not `e2ee_enabled` |
| `E2EE_STALE_DEVICES` | 409 | The envelope set differs from the active devices of all current members (missing, extra, revoked or unknown deviceId), or a v2 send lacks signing keys — client refetches `GET /conversations/{id}/e2ee` and retries |
| `E2EE_MEDIA_UNSUPPORTED` | 409 | Non-TEXT message in an `e2ee_enabled` conversation |
| `E2EE_EDIT_UNSUPPORTED` | 409 | Edit attempted on an encrypted message |
| `E2EE_AI_UNAVAILABLE` | 409 | Summary/ask/translate invoked on an `e2ee_enabled` conversation |
| `AI_CONSENT_REQUIRED` | 403 | AI feature invoked without the caller's external-AI consent |
| `AI_OPTED_OUT` | 403 | The target message's sender opted out of AI in that conversation |
| `TRANSLATION_UNSUPPORTED` | 400 | Unsupported target language or non-translatable message shape |
| `TRANSLATION_UNAVAILABLE` | 503 | No translation provider available or provider output rejected |
| `ALERT_RULE_NOT_FOUND` | 404 | Admin alert rule id does not exist |
| `RULE_IN_USE` | 409 | Admin rule deletion refused while the rule is still referenced by alerts |
| `SOCIAL_FEATURE_DISABLED` | 403 | Web Social is disabled on a canonical `/api/social/v1/**` route, or a new video upload/bind is attempted while video uploads are disabled |
| `SOCIAL_SETTINGS_CONFLICT` | 409 | Admin social settings mutation carried a stale `expectedRevision`; no state change or success audit row is written |
| `ADMIN_OPS_SETTINGS_CONFLICT` | 409 | Stale `expectedRevision` on an ops runtime-settings update or reset (or a concurrent change); no state change and the conflict attempt is audited |
| `STEP_UP_REQUIRED` | 428 | Required `X-Admin-Step-Up` token missing, expired, consumed, or mismatched on actor, purpose, token version or session |
| `NOT_FOUND` | 404 | Unknown path |
| `METHOD_NOT_ALLOWED` | 405 | Wrong HTTP method for the path |
| `UNSUPPORTED_MEDIA_TYPE` | 415 | Request `Content-Type` not accepted |
| `INTERNAL_ERROR` | 500 | Unhandled server failure |

### Global error behavior

- `400 VALIDATION_FAILED` from bean validation carries field errors in
  `details` as a field-to-message map (e.g.
  `{"password": "size must be between 8 and 72"}`). Service-rule violations
  carry a human-readable `message`, usually without details.
- `401 UNAUTHORIZED` / `TOKEN_EXPIRED` / `TOKEN_INVALID` are produced by the
  security layer (`JwtAuthFilter` + `AuthSecurityErrorHandler`) before the
  controller runs; `403 FORBIDDEN` is the authenticated-but-not-allowed case.
- `413 PAYLOAD_TOO_LARGE` rejects a non-multipart JSON body above
  `nexachat.security.max-json-body-bytes` (default 1 MiB) before
  authentication. Multipart uploads are exempt and use the 25 MB multipart
  ceiling; an over-size upload is `413 FILE_TOO_LARGE`.
- `429 RATE_LIMITED` buckets are per user when authenticated, otherwise per
  client IP. Rate-limit refusals that return a retry hint carry
  `details.retryAfterSeconds` and mirror it into the `Retry-After` header —
  Friend cooldown/capacity, group-call rate-limit and mailbox-full, reminder
  creation, login-audit and report limits, for example. Some capacity refusals
  (admin message-monitor limits, admin alert-reveal limits, live-location
  start/update, pending-upload and unattached-media ceilings) return
  `429 RATE_LIMITED` without `details.retryAfterSeconds` or `Retry-After`; a
  route row states a retry hint only where the endpoint supplies one.
- `429 SIGN_IN_LOCKED` carries `details.retryAfterSeconds` and
  `details.scope=account`: the one shared failed-sign-in budget for that
  account (both identifier paths, any source address) is exhausted. Below the
  threshold every failed login stays uniform `401 INVALID_CREDENTIALS`; only
  the exhausted state discloses that the account exists. Both 429 codes mirror
  `retryAfterSeconds` into the HTTP `Retry-After` header.
- Unknown paths return `404 NOT_FOUND`; a wrong method on an existing path
  returns `405 METHOD_NOT_ALLOWED`; a bad `Content-Type` returns
  `415 UNSUPPORTED_MEDIA_TYPE`.
- Every non-2xx response uses the envelope above — there is no HTML error page
  under `/api/v1/**` — except the empty-body `416` for an unsatisfiable
  `Range` on `GET /files/**`.

### Idempotency and retries

- `POST /conversations/direct` is idempotent by design: `201` on first create,
  `200` with the same body afterwards. It shares the per-user 10/min
  conversation-mutation bucket with group creation and conversation rename, so
  excess requests return `429 RATE_LIMITED` with `details.retryAfterSeconds`.
- `POST /conversations/{conversationId}/wallpaper/photo` has a 10/min per-user
  upload bucket (`429 RATE_LIMITED` with `details.retryAfterSeconds`); reading
  the photo with `GET` stays unlimited. Replaced custom wallpaper objects are
  deleted after commit, with `pending_storage_deletions` as the retry fallback.
- `POST /conversations/{id}/messages` is idempotent per `clientMessageId`:
  retrying the same key returns and re-broadcasts the stored message instead of
  duplicating it; receivers deduplicate by message id.
- REST message sends are limited to 30 requests per 10 seconds per authenticated
  user by default; excess requests return `429 RATE_LIMITED` with
  `details.retryAfterSeconds` (configured by the STOMP message-window properties).
- `POST /contacts`, `PATCH /contacts/{id}`, `DELETE /contacts/{id}`,
  `POST /conversations/{id}/read` and `POST /conversations/{id}/delivered` are
  safe to retry.
- The mutating reaction endpoints (`POST /messages/{messageId}/reactions`,
  `PUT /messages/{messageId}/reactions/{emoji}` and
  `DELETE /messages/{messageId}/reactions/{emoji}`) and pin endpoints
  (`POST /conversations/{id}/pins`, `DELETE /conversations/{id}/pins/{messageId}`)
  accept an optional `Idempotency-Key` header (a UUID). The first request with a
  given `(user, key)` runs the operation and caches the outcome; a repeat with
  the same key, endpoint and payload returns the original result without
  running it again. Reusing a key for a different endpoint or payload is a
  client bug and returns `409 IDEMPOTENCY_KEY_REUSED`. Concurrent requests
  with the same key serialize on a database reservation, so only one request
  runs the mutation. Rows are kept until the opt-in retention job
  `nexachat.retention.jobs.idempotency` removes those older than
  `ttl-hours` (default 24, job disabled by default); until then a repeat is
  answered from the stored row. Absent header = no replay protection (the
  toggle endpoint still toggles on every call).
- `POST /conversations/{id}/reminders` uses the same header and cache: a
  replay returns `200` with the original reminder, while the first create
  returns `201`. A key reused for a different reminder payload is
  `409 IDEMPOTENCY_KEY_REUSED`.
- `POST /auth/refresh` accepts an optional canonical UUIDv4 `Idempotency-Key`.
  With a valid `NEXACHAT_REFRESH_REPLAY_KEY`, a matching retry of a committed
  rotation returns the original response during the fixed 30-second recovery
  window. Headerless refreshes keep legacy strict rotation: replaying a spent
  refresh token returns `401 TOKEN_REUSED` and revokes the refresh family plus
  its existing access tokens. If the replay key is missing or malformed, keyed
  requests also use that strict behavior; the first rotation succeeds without
  recovery metadata, and retrying its spent predecessor returns
  `401 TOKEN_REUSED`. Production readiness reports `refreshReplay` as `DOWN`
  while the key is unavailable, but the application continues serving legacy
  refresh behavior. `409 REFRESH_RECOVERY_UNAVAILABLE` means a keyed replay
  cannot return the original response and does not itself revoke the family.

## Response wire formats

JSON examples of the shapes referenced in the tables. Optional null fields are
omitted where noted; tombstone message content and preview content are explicit
JSON `null` values.

```json
{
  "user": {
    "id": "11111111-1111-4111-8111-111111111111",
    "phone": "+84900000001",
    "displayName": "An",
    "avatarUrl": "/api/v1/files/avatars/example.png"
  },
  "accessToken": "eyJhbGciOi...",
  "accessTokenExpiresIn": 900,
  "refreshToken": "d3f1... (opaque, DB-backed)",
  "recallWindowSeconds": 86400,
  "groupAdminMayRecallAfterWindow": true
}
```

`AuthResponse` is `{user: UserResponse, accessToken, accessTokenExpiresIn, refreshToken, recallWindowSeconds, groupAdminMayRecallAfterWindow}`. The last two fields are additive on register, login, and refresh responses. `recallWindowSeconds` reports the effective `nexachat.message.recall-window` setting (default 86400); `groupAdminMayRecallAfterWindow` reports whether current group admins may moderate messages after that window.
`UserResponse` = `{id, phone, displayName, bio?, avatarUrl}`; `ContactResponse` adds
`contactUserId`, `aliasName`, `avatarUrl` and `createdAt`.

```json
{
  "id": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
  "type": "DIRECT",
  "members": [
    { "userId": "22222222-2222-4222-8222-222222222222",
      "displayName": "Binh" }
  ],
  "createdAt": "2026-11-04T09:00:00Z",
  "aiOptOut": false
}
```

`GET /conversations` returns an array of inbox entries:

```json
{
  "id": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
  "type": "DIRECT",
  "title": "Binh",
  "avatarUrl": null,
  "members": [
    { "userId": "22222222-2222-4222-8222-222222222222",
      "displayName": "Binh", "avatarUrl": null,
      "role": "MEMBER" }
  ],
  "lastMessage": {
    "seq": 6, "type": "TEXT", "contentSnippet": "Được, bao mình.",
    "senderId": "22222222-2222-4222-8222-222222222222",
    "createdAt": "2026-11-04T09:05:00Z"
  },
  "unreadCount": 2,
  "lastReadSeq": 4,
  "muted": false,
  "archived": false,
  "aiOptOut": false,
  "pinned": false,
  "labels": [],
  "streakCount": 4,
  "streakAtRisk": true
}
```

`streakCount` is the direct chat's current streak (0 when there is none or it
has lapsed); `streakAtRisk` is true while the streak is alive but today's
exchange is not complete yet. Both are computed in the server's streak zone.

`MessageResponse` as returned by send and history (optional null fields omitted;
`content` is explicit `null` on a deleted-message tombstone):

```json
{
  "id": "00000000-0000-4000-8000-000000000007",
  "conversationId": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
  "seq": 7,
  "senderId": "11111111-1111-4111-8111-111111111111",
  "senderDisplayName": "Demo",
  "type": "TEXT",
  "content": "Hello from REST",
  "clientMessageId": "3f2b8c1e-9a4d-4e6f-8b7c-1d2e3f4a5b6c",
  "attachments": [],
  "reactions": [],
  "createdAt": "2026-11-04T09:10:00Z",
  "mentions": [],
  "mentionAll": false
}
```

Each item of `attachments` is an `AttachmentResponse` =
`{id, url, originalName, mimeType, sizeBytes, width?, height?, durationMs?}`.

## Auth — `/api/v1/auth`

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `POST /auth/register` | Public | `{phone, password, displayName}` — password 8+ chars and ≤72 UTF-8 bytes, no NUL; displayName ≤60 | `201` `AuthResponse` | `VALIDATION_FAILED` 400 · `PHONE_EXISTS` 409 · `RATE_LIMITED` 429 |
| `POST /auth/login` | Public | `{phone, password}` or `{identifier, password}` (`identifier`: a verified email or a phone number) | `200` `AuthResponse` | `VALIDATION_FAILED` 400 · `INVALID_CREDENTIALS` 401 · `RATE_LIMITED` 429 · `SIGN_IN_LOCKED` 429 (per-account failed-sign-in budget) |
| `POST /auth/refresh` | Public | `{refreshToken}`; optional canonical UUIDv4 `Idempotency-Key` | `200` `AuthResponse` (new token pair or original response replay) | `VALIDATION_FAILED` 400 · `TOKEN_INVALID` / `TOKEN_REUSED` 401 · `REFRESH_RECOVERY_UNAVAILABLE` 409 · `REFRESH_SERVICE_UNAVAILABLE` 503 · `RATE_LIMITED` 429 |
| `POST /auth/logout` | Bearer | `{refreshToken}` | `204` empty | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 |
| `POST /auth/logout-all` | Bearer | — | `204` empty | `UNAUTHORIZED` 401 |
| `PATCH /auth/password` | Bearer | `{oldPassword, newPassword, refreshToken?, e2eeDeviceId?}` — pass `refreshToken` to keep that session alive; `e2eeDeviceId` (this installation's registered device UUID) keeps only the named active key of this account (client-selected, not bound to the refresh token) and revokes its other keys; absent revokes every E2EE device | `204` empty | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `WRONG_PASSWORD` 401 · `NO_PASSWORD_SET` 409 (Google-only accounts) · `USER_NOT_FOUND` 404 · `RATE_LIMITED` 429 (10/5 min per user, shared with `DELETE /users/me`) |
| `POST /auth/register/email-code` | Public | `{email}` — normalized to lowercase and trimmed | `202` `{}` uniformly whether or not the address already belongs to a verified account; mails a six-digit code valid for 10 minutes to eligible addresses, one per address per 60 seconds | `VALIDATION_FAILED` 400 · `MAIL_UNAVAILABLE` 503 · `RATE_LIMITED` 429 |
| `POST /auth/register/email` | Public | `{email, code, password, displayName}` — same password and name rules as `/auth/register` | `201` `AuthResponse`; the account has a verified email and no phone | `INVALID_OR_EXPIRED_CODE` 400 · `VALIDATION_FAILED` 400 · `RATE_LIMITED` 429 |
| `POST /auth/password-reset/request` | Public | `{email}` for an account with a verified email, or `{phone}` | `202` `{}` for every value; sends a code only to an account with a verified recovery email | `RATE_LIMITED` 429 |
| `POST /auth/password-reset/confirm` | Public | `{email or phone, code, newPassword}` — `newPassword` 8+ characters and ≤72 UTF-8 bytes, no NUL (`PasswordPolicy` + bean validation); revokes every session and every E2EE device of the account | `204` empty | `INVALID_OR_EXPIRED_CODE` 400 · `VALIDATION_FAILED` 400 · `RATE_LIMITED` 429 |
| `POST /auth/google/nonce` | Public | — | `200` `{nonce, expiresInSeconds}` | `NOT_FOUND` 404 when Google sign-in is disabled · `RATE_LIMITED` 429 (30/5 min per IP, only while enabled) |
| `POST /auth/google` | Public | `{idToken, nonce}` | `200` `AuthResponse` when the `sub` is already linked; `201` `AuthResponse` with `newAccount:true` when signup created the account | `VALIDATION_FAILED` 400 · `GOOGLE_SIGN_IN_FAILED` 401 · `GOOGLE_ACCOUNT_NOT_LINKED` 404 (unknown `sub` while signup is off) · `GOOGLE_EMAIL_IN_USE` 409 · `RATE_LIMITED` 429 |
| `GET /auth/identities` | Bearer | — | `200` `{identities: [{provider, email, linkedAt}]}` | `UNAUTHORIZED` 401 · `NOT_FOUND` 404 when disabled |
| `POST /auth/identities/google/nonce` | Bearer | Omit body or send `{}` for account linking. Send `{recoveryEmail}` for recovery email verification. | `200` `{nonce, expiresInSeconds}` (bound to the caller, access token and purpose, including the destination for email changes) | `UNAUTHORIZED` 401 · `NOT_FOUND` 404 when disabled · `RATE_LIMITED` 429 |
| `POST /auth/identities/google` | Bearer | `{idToken, nonce, password}` — password re-authenticates the owner | `204` empty (idempotent for the same Google account) | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `WRONG_PASSWORD` 401 · `GOOGLE_SIGN_IN_FAILED` 401 · `GOOGLE_ACCOUNT_ALREADY_LINKED` 409 · `RATE_LIMITED` 429 |
| `DELETE /auth/identities/google` | Bearer | `{password}` | `204` empty | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `WRONG_PASSWORD` 401 · `LAST_SIGN_IN_METHOD` 409 · `RATE_LIMITED` 429 (10/5 min per user) · `NOT_FOUND` 404 when the feature is disabled or no Google account is linked |

**Sign in with Google (V28).** Disabled unless
`nexachat.google.signin.enabled=true` (`NEXACHAT_GOOGLE_SIGNIN_ENABLED`); while
disabled every endpoint above answers `404 NOT_FOUND` and the Android build with
no `-PgoogleWebClientId=` hides the buttons. The flow is: request a nonce, let
Credential Manager return a Google ID token carrying that nonce, exchange it for
a normal access/refresh pair. The server verifies the signature against Google's
JWKS, `iss` (`accounts.google.com` or `https://accounts.google.com`), `aud` (the
configured web client ID), `exp` (60 s skew) and the single-use nonce; then it
maps the immutable `sub` claim to `user_identities`. The token must carry exactly
one audience (the configured web client ID), a trustworthy `azp` when present, and
an `iat` no more than 60 s in the future. An unlinked Google account returns `404 GOOGLE_ACCOUNT_NOT_LINKED` while
`nexachat.google.signin.signup-enabled` is false. When signup is enabled, an
unknown `sub` with a verified email may create a phone-less account (`201`,
`newAccount:true`); if that email already belongs to another active verified
user the call returns `409 GOOGLE_EMAIL_IN_USE`. Email is never used to match
an existing account. Linking requires the account password and refuses to move a
Google account already linked to another user (`409`); unlinking also requires
the password and is refused with `409 LAST_SIGN_IN_METHOD` when the account has
no password left. Nonces are stored as SHA-256 hex and bound to their purpose
(`signin` or `link`). A link nonce is also bound to its requesting account and
the unique access-token `jti` used to request it; only the SHA-256 hash of the
`jti` is stored. Access tokens without a `jti` remain valid for normal APIs but
must be refreshed before starting a Google link flow. A refresh during linking
requires restarting that flow with a fresh nonce. Nonces are consumed by one
conditional `UPDATE` in its own transaction, so a failed sign-in cannot release
a nonce for replay.

The HTTPS Admin web client requests `X-NexaChat-Admin-Session: protected` on login.
The server issues a host-only, HttpOnly, Secure, SameSite=Strict session cookie
scoped to `/api/v1/auth` and returns `sessionProof` in place of `refreshToken`.
Refresh and logout require both the cookie and the per-tab proof sent as
`cookie.<proof>` in the existing refreshToken field. Each login gets a distinct
cookie name and expires the earlier cookies presented at login. A delayed
refresh or logout can only update its original cookie name. Only the three session routes
accept credentialed CORS from exact configured Admin origins. Native clients and
existing token-based sessions retain the following response shape.

`AuthResponse` = `{user: UserResponse, accessToken, accessTokenExpiresIn, refreshToken, recallWindowSeconds, groupAdminMayRecallAfterWindow, newAccount?}` (`newAccount` only on `201` from Google sign-up).
`UserResponse` = `{id, phone?, displayName, bio?, avatarUrl, passwordSet}` (`phone` omitted when null; `bio` omitted when unset; `passwordSet` is true when a password hash exists). Rate limits: per client
IP, register and login 10 req / 5 min and refresh 30 req / 5 min; the Google
nonce endpoint allows 30 req / 5 min and Google sign-in 20 req / 5 min; register
and login are additionally limited per phone number to 20 req / 5 min. Link and
unlink are limited per user to 10 req / 5 min. An expired refresh token answers
`401 TOKEN_INVALID` (not `TOKEN_EXPIRED`, which is reserved for access tokens)
and, like a reused token, commits family revocation and an access-token cutoff
that signs the account out of all sessions.

**Password limits:** new passwords (register, email register, change-password and
password-reset confirm) must be at least 8 characters and must be a secret bcrypt can
hash in full (at most 72 UTF-8 bytes, no NUL); violations are `400 VALIDATION_FAILED`
and a rejected reset password never consumes the reset code. Login treats an over-long
or NUL-containing candidate as `401 INVALID_CREDENTIALS` without comparing it to the
account hash (it still pays one dummy bcrypt compare for timing).

**Access-token claims:** access tokens are HS256 JWTs with `iss=nexachat` and
`aud=nexachat-api`; a token missing either claim is rejected as `401 TOKEN_INVALID`.

**Token revocation (Flyway V11 and V49)**

Logout, logout-all, password change, password reset, and account deletion advance the user's access-token version, update the cutoff and evict the local validity cache. Access JWTs must carry the current signed version and have an `iat` after the cutoff. Tokens issued before V49 remain eligible under the previous cutoff rule until the account's first revocation. REST rejects revoked tokens with `401 TOKEN_INVALID`. STOMP rejects the CONNECT handshake and closes revoked local sessions.

**Account deletion (Flyway V26):** `DELETE /users/me` confirms with `password` when a password hash exists and with `code` from `POST /users/me/deletion-code` when it does not, then tombstones the row (`users.deleted_at`), clears the phone for re-registration, replaces the password hash, clears the recovery email and all `email_otps` rows, removes contacts/device tokens/private labels/pending group-join requests and any linked Google identity plus its account-owned link nonces, scrubs AI consent, per-user request limits and per-conversation ask/summary caches, and deletes unbound uploads, the avatar and the profile cover after commit. It removes the user from every group (if the deleting user is the only admin while other members remain, the earliest remaining member by `joined_at` — tie-break by user id — is promoted to admin in the same transaction before the leave; when they are the last member, the group is left empty like self-leave), keeps direct conversations and sent messages for the peer, and returns a neutral public profile (`displayName` = `Deleted account`, `phone` omitted, `deleted: true` on `UserResponse` and `ConversationMemberView`). A retry with the same access token after success returns `401 TOKEN_INVALID` (the token is rejected before the handler runs). Self-leave (`POST …/leave`) keeps blocking a sole admin with other members present.

## Users — `/api/v1/users`

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /users/me` | Bearer | — | `200` `MyProfileResponse` = `{id, phone, displayName, bio, avatarUrl, coverUrl, email, emailVerified, passwordSet}` | `UNAUTHORIZED` 401 |
| `PATCH /users/me` | Bearer | `{displayName?, bio?}` — absent/null keeps the current value; `displayName` blank is rejected and ≤60 chars; `bio` ≤280 chars, present blank clears it | `200` `UserResponse` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 |
| `DELETE /users/me` | Bearer | `{password?, code?}` — an account with a password hash requires `password` (`code` is ignored); an account without a password hash requires `code` | `204` empty | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `WRONG_PASSWORD` 401 · `INVALID_OR_EXPIRED_CODE` 400 · `TOKEN_INVALID` 401 (retry with the same access token after a successful delete) · `RATE_LIMITED` 429 (10/5 min per user, shared with `PATCH /auth/password`) · `USER_NOT_FOUND` 404 (only when the handler runs for an already-deleted row without a rejected token) |
| `POST /users/me/deletion-code` | Bearer | no body | `202` empty; sends a `DELETE_ACCOUNT` code to the caller's own verified email | `UNAUTHORIZED` 401 · `PASSWORD_REQUIRED` 409 · `INVALID_OR_EXPIRED_CODE` 400 (no verified email) · `MAIL_UNAVAILABLE` 503 · `RATE_LIMITED` 429 (60s resend cooldown, 10/5 min per user, 5/5 min per email, 30/5 min per IP) |
| `PUT /users/me/phone` | Bearer | `{phone, password?}` — local or international format, stored as E.164; not verified by SMS; `password` is required to replace an already linked phone | `200` `MyProfileResponse` | `VALIDATION_FAILED` 400 · `WRONG_PASSWORD` 401 · `PHONE_EXISTS` 409 · `RATE_LIMITED` 429 (30/5 min per IP + 10/5 min per user credential-confirm) |
| `DELETE /users/me/phone` | Bearer | `{password?}` — required when a password hash exists; a verified email must remain | `200` `MyProfileResponse` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `WRONG_PASSWORD` 401 · `LAST_SIGN_IN_METHOD` 409 · `RATE_LIMITED` 429 (30/5 min per IP + 10/5 min per user credential-confirm) |
| `PUT /users/me/email` | Bearer | `{email, password}` or `{email, googleIdToken, googleNonce}` for a Google-only account — `email` normalized to lowercase and trimmed; `password` is the caller's current password and is required for any account with a password hash (missing/wrong → `WRONG_PASSWORD`); sends a verification code to the new address | `202` empty; address ownership is checked asynchronously before a code is sent | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `WRONG_PASSWORD` 401 · `REAUTH_REQUIRED` 403 (missing or invalid Google proof) · `MAIL_UNAVAILABLE` 503 · `RATE_LIMITED` 429 (30/5 min per IP + 10/5 min per user credential-confirm; 60s resend cooldown, 10/5 min per account, 5/5 min per destination email) |
| `POST /users/me/email/verify` | Bearer | `{code}` — six-digit code | `200` `{email, verified:true}` | `INVALID_OR_EXPIRED_CODE` 400 · `EMAIL_ALREADY_IN_USE` 409 |
| `DELETE /users/me/email` | Bearer | `{password?}` — required when a password hash exists; a phone must remain | `204` empty | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `WRONG_PASSWORD` 401 · `LAST_SIGN_IN_METHOD` 409 · `RATE_LIMITED` 429 (30/5 min per IP + 10/5 min per user credential-confirm) |
| `GET /users/search` | Bearer | Query `?phone=` (exact E.164 lookup), `?email=` (exact verified-email lookup, caller excluded), **or** `?q=` (displayName prefix, caller excluded) — exactly one required | `200` `UserResponse[]` — 0–1 for phone/email, ≤20 for `q`; `phone`/`avatarUrl` omitted on a block edge | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `RATE_LIMITED` 429 (30/min per user) |
| `GET /users/{userId}` | Bearer | — | `200` `UserResponse` (`phone` omitted unless the contact relationship is mutual and no block edge exists; a block edge hides `phone` and `avatarUrl`) | `UNAUTHORIZED` 401 · `USER_NOT_FOUND` 404 |
| `POST /api/v1/presence/active-conversation` | Bearer | `{conversationId?}` — marks account chat focus. Android receives data-only message pushes and suppresses system alerts only for the open foreground conversation, matching the same-chat suppression on other platforms | `204` empty | `UNAUTHORIZED` 401 |
| `DELETE /api/v1/presence/active-conversation` | Bearer | — | `204` empty | `UNAUTHORIZED` 401 |
| `POST /users/me/cover` | Bearer | One multipart `file`, JPEG up to 2 MiB and 1600 × 640 px. The server re-encodes it without source metadata. | `200` `{coverUrl}` | `400`, `401`, `413`, `415`, `429` |
| `DELETE /users/me/cover` | Bearer | Remove the caller's cover only | `204` | `401`, `429` |
| `GET /users/me/wallpaper` | Bearer | Private Social appearance for the current account only (V77). No public file URL. | `200` private, no-store, nullable `revision`, `preset`, `photo` | `401` |
| `PUT /users/me/wallpaper` | Bearer | Supply the last revision (UUID or null for first save) and either a chat palette preset key or a base64 JPEG (512 KiB, ≤1600 px per edge). Neither removes the synced choice. | `200` same shape with fresh revision, or a revision only after removal to reject old uploads | `400`, `401`, `403`, `409` stale revision, `413`, `429` |
| `POST /users/me/avatar` | Bearer | `multipart/form-data` field `file`; image magic bytes only | `200` `{avatarUrl}` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `MIME_NOT_ALLOWED` 415 · `FILE_TOO_LARGE` 413 · `RATE_LIMITED` 429 (upload admission, shared with attachments and group avatars) |
| `POST /users/device-token` | Bearer | `{token, platform?, deviceLabel?}` (alias: `/devices/token`) — token ≤512 chars, platform `ANDROID` or `IOS` (omitted or unrecognized defaults to `ANDROID`), label ≤100 chars; uniqueness is `(user, token)`, so one physical device may hold a row per account | `200` `DeviceTokenResponse` `{id, token, platform, deviceLabel, updatedAt}` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 |
| `DELETE /users/device-token` | Bearer | Query `?token=` or body `{token}` (alias: `/devices/token`) | `204` empty | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 |

The alias routes `POST /devices/token` and `DELETE /devices/token` run the same handlers as the `/users/device-token` rows above, with identical bodies and responses.

`UserResponse` is `{id, phone, displayName, bio, avatarUrl, deleted, passwordSet}` (`bio` omitted when unset). `passwordSet` is true when a password hash exists. Recovery email fields are returned only by the authenticated owner's `GET /users/me`; they are not included in search or other users' views. `GET /users/me` returns `MyProfileResponse`, which also carries `passwordSet`. `GET /users/search?phone=` returns `phone`; display-name (`?q=`) hits omit `phone` unless the relationship is mutual. `GET /users/search?email=` never includes the caller and never returns raw email (same `UserResponse` shape as phone hits); its `phone` follows the same contact rule. A block edge in either direction always hides `phone` and `avatarUrl` on every search lookup, `GET /users/{id}` and contact responses, even when a contact row remains.

### Public account deletion recovery

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `POST /account-deletion/request` | Public | `{phone}` | `202` `{}` for every phone; sends a code only to an active account with a verified recovery email | `RATE_LIMITED` 429 |
| `POST /account-deletion/confirm` | Public | `{phone, code}` | `204` empty; deletes through the same service as `DELETE /users/me` | `INVALID_OR_EXPIRED_CODE` 400 · `RATE_LIMITED` 429 |

`POST /users/me/deletion-code` is the authenticated path for an account with no password hash. It uses the same six-digit `DELETE_ACCOUNT` code, 10-minute TTL, five-attempt cap, single use, and 60-second resend cooldown. A password hash gets `409 PASSWORD_REQUIRED` and the code is not sent. Limits are 10 requests / 5 minutes per user, 5 / 5 minutes per email address, and 30 / 5 minutes per IP.

**Recovery-email change requires re-authentication.** `PUT /users/me/email` checks the current credential before sending mail. An account with a password hash must send `password`; a missing or wrong value is `401 WRONG_PASSWORD` and creates no `email_otps` row, sends no mail and leaves the stored address untouched. Google-only accounts request a single-use challenge from `POST /auth/identities/google/nonce` with `{recoveryEmail}`. The server binds it to the user, access-token ID and normalized destination. Send the fresh ID token and nonce with the email. The verified subject must still match the linked Google identity when the code is issued. An empty nonce request retains the original Google linking flow. The verified address changes only when `POST /users/me/email/verify` consumes the new `VERIFY_EMAIL` code, so a pending code never alters the old address and codes of another purpose (such as `RESET_PASSWORD`) are not accepted. The password hash is re-checked under the user lock when the deferred code is issued, so a password change after the request prevents the old password from authorizing a code.

Within their rate-limit allowance, password-reset and account-deletion request responses are identical for existing, unknown, deleted, and no-verified-email accounts. Phone lookup and OTP issuance run on a bounded background executor so response timing does not depend on account or email state. OTPs are six digits, expire after 10 minutes, allow at most five wrong attempts, and have a 60-second resend cooldown per user and purpose. A newly issued code invalidates prior unconsumed codes of that purpose. Stored codes are HMAC-SHA256 digests; verification uses a constant-time comparison. Public endpoints have independent 30/5-minute IP buckets; request routes also allow 10/5 minutes and confirmation routes 20/5 minutes per normalized phone. Only the two account-deletion routes above accept browser CORS from exact origins in `NEXACHAT_CORS_ALLOWED_ORIGINS`; password-reset and authenticated routes do not enable CORS.

## Friends

The authenticated web client maps `/api/social/v1/chat/friends/*` to
`/api/v1/friends/*`. The caller comes from the bearer principal. Writes use an
empty body. The path always identifies the other person.

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /api/v1/friends/active` | Bearer | — | `200` `{online, incomingCount, offline}`. `online` and `offline` partition up to 500 presence-sharing mutual friends (`show_presence=true`), ordered by display name then id, by whether they have a live session on this node; each entry is `{userId, displayName, avatarUrl?}`. `incomingCount` is the number of visible pending incoming requests, capped at 100. No last seen or contact details. Blocked, deleted and suspended peers are excluded. | `UNAUTHORIZED` 401 |
| `GET /api/v1/friends/overview` | Bearer | — | `200` `{suggestions, incoming, outgoing, friends}` — each entry is `{userId, displayName, avatarUrl?}`. `suggestions` lists every eligible active account with no cap, ordered by the viewer's existing one-way contacts first, then display name and id. `incoming`, `outgoing` and `friends` are capped at 100, 100 and 500 respectively. Blocked, deleted and suspended peers are excluded from every list; `suggestions`, `incoming` and `outgoing` also exclude mutual contacts, while `friends` lists those mutual contacts. `suggestions` also excludes the caller, peers hidden by the viewer (`POST /api/v1/friends/{userId}/hide`), and pairs with a pending request in either direction or a request closed within the last 24 hours (they return after the cooldown expires). | `UNAUTHORIZED` 401 |
| `POST /api/v1/friends/{userId}/request` | Bearer | — | `204`, records one `FRIEND_REQUEST` notification. Retrying while the caller's own request is still pending returns `204` without another notification. | `VALIDATION_FAILED` 400 (self) · `UNAUTHORIZED` 401 · `USER_NOT_FOUND` 404 (missing, deleted, suspended, or blocked either way) · `ALREADY_CONTACT` 409 (already mutual contacts) · `FRIEND_REQUEST_PENDING` 409 (the target already has a pending request to the caller) · `RATE_LIMITED` 429 with `details.retryAfterSeconds` and `Retry-After` (24-hour cooldown after a closed request between the pair, 20 new requests per 24 hours, or 100 outstanding outgoing requests) |
| `POST /api/v1/friends/{userId}/accept` | Bearer, recipient of the pending request | — | `204`. Creates reciprocal contacts, preserves existing aliases and notifies the sender with `FRIEND_ACCEPTED`. Idempotent: when the pair is already mutual contacts, a retry returns `204` without a second notification. | `VALIDATION_FAILED` 400 (self) · `UNAUTHORIZED` 401 · `USER_NOT_FOUND` 404 (missing, deleted, suspended, or blocked either way) · `NOT_FOUND` 404 (no pending request from `userId` to the caller and the pair is not already mutual) |
| `POST /api/v1/friends/{userId}/decline` | Bearer, recipient of the pending request | — | `204`. Closes the request without creating contacts. Repeating after the request is already closed is an idempotent `204`. | `VALIDATION_FAILED` 400 (self) · `UNAUTHORIZED` 401 · `USER_NOT_FOUND` 404 (missing, deleted, suspended, or blocked either way) · `NOT_FOUND` 404 (no pending or already-closed request from `userId` to the caller) |
| `POST /api/v1/friends/{userId}/cancel` | Bearer, sender of the pending request | — | `204`. Closes the caller's outgoing request. Repeating after the request is already closed is an idempotent `204`. | `VALIDATION_FAILED` 400 (self) · `UNAUTHORIZED` 401 · `USER_NOT_FOUND` 404 (missing, deleted, suspended, or blocked either way) · `NOT_FOUND` 404 (no pending or already-closed request from the caller to `userId`) |
| `POST /api/v1/friends/{userId}/hide` | Bearer | — | `204`, hides the suggestion for this viewer only (idempotent). | `VALIDATION_FAILED` 400 (self) · `UNAUTHORIZED` 401 · `USER_NOT_FOUND` 404 (missing, deleted, suspended, or blocked either way) |

Suggestions list every eligible registered account — there is no row cap and no
UUID-neighbourhood sample — ordered by the viewer's existing one-way contacts
first, then display name and id. They omit email, phone, presence and last seen.
Excluded from suggestions are the caller, blocked pairs in either direction,
deleted or suspended accounts, mutual friends, peers hidden by the viewer,
pairs with a pending request in either direction, and pairs with a request
closed within the last 24 hours (they return to suggestions after the 24-hour
cooldown expires).
An accepted friendship uses the existing address book. Both people may then
see each other's phone numbers and access friends-only Notes. Existing contact
and direct chat APIs remain available independently.

A send to a pair with an incoming pending request returns
`409 FRIEND_REQUEST_PENDING` rather than auto-accepting. The `request` route is
idempotent only while the caller's own outgoing request is still pending; it is
not a way to resend after a close. `accept`, `decline` and `cancel` are
idempotent once their target state holds: a retry after acceptance returns `204`
when the pair is already mutual contacts (without a second `FRIEND_ACCEPTED`),
and repeating `decline`/`cancel` on an already-closed request returns `204`. A
missing or wrong-direction request still returns `404 NOT_FOUND`. Closing a
request removes its outstanding notification and starts the 24-hour cooldown
between that pair. Limits return `429 RATE_LIMITED` with
`details.retryAfterSeconds` and `Retry-After`: the seconds left in the cooldown,
the seconds until the oldest counted request leaves the rolling 24-hour window,
or a conservative 24-hour hint for the 100-outstanding cap. Web checks unread
counts while visible every 30 seconds and on resume.

## Contacts — `/api/v1/contacts`

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /contacts` | Bearer | — | `200` `ContactResponse[]` | `UNAUTHORIZED` 401 |
| `POST /contacts` | Bearer | `{phone}`, `{email}`, or `{userId}` — exactly one; phone accepts local/international format; email is trimmed, lowercased, and must match an active user with verified email; `userId` is the QR/feed/profile add path | `201` `ContactResponse` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `USER_NOT_FOUND` 404 (unknown target, or target has blocked the caller) · `BLOCKED` 403 (caller has blocked the target) · `ALREADY_CONTACT` 409 · `RATE_LIMITED` 429 (30/min) |
| `PATCH /contacts/{userId}` | Bearer | `{aliasName?}` — ≤60 chars; JSON `null` clears the alias | `200` `ContactResponse` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `USER_NOT_FOUND` 404 |
| `DELETE /contacts/{userId}` | Bearer | — | `204` empty (idempotent: deleting a non-contact is still 204) | `UNAUTHORIZED` 401 |

`ContactResponse` = `{contactUserId, phone, displayName, aliasName, avatarUrl, createdAt}`;
`aliasName` is the owner's override, `null` means render `displayName`.
Adding a contact is unilateral (the target is not asked to accept) and is
rejected when a block edge exists in either direction: the caller's own block
answers `403 BLOCKED` (the same typed refusal as `POST /conversations/direct`),
while a target who blocked the caller gets the path-specific `404 USER_NOT_FOUND`
wording (identical to an unknown phone, email or `userId`). A one-way add by UUID or email leaves the phone hidden.
Contact lists, alias changes, profiles and name or email searches require mutual
contact entries to show a phone. An exact lookup or add by phone can echo the
number the caller supplied. Direct conversations and group membership stay open. The Android
deep-link path confirms before adding. Blocking does not remove an existing
contact row, but it hides that row's `phone` and `avatarUrl` on the contacts
list, alias response, public profile and search in both directions until
unblocked.

## E2EE — `/api/v1/e2ee` and `/api/v1/conversations/{id}/e2ee`

End-to-end encrypted direct chats (v1 and sender-signed v2, see
`docs/architecture/e2ee.md` for the trust model and crypto). Devices publish an
X25519 public key (and optional Ed25519 `signingPublicKey`) per installation;
a DIRECT conversation opts in via a member-only toggle once every member owns
at least one active device. Encrypted messages carry either
`encryption: "E2EE_V1"` + `e2ee1:` content or, for a version-2 conversation,
`encryption: "E2EE_V2"` + `e2ee2:` content, plus an `e2eeEnvelopes` array of
`{deviceId, wrappedKey}` entries (base64url, ≤128 chars, unique deviceIds that
must all be ACTIVE devices of current members) and echo both fields back on
every `MessageResponse` surface. Ciphertext `content` may be up to 41,000
characters, the wire ceiling for a 10,000-character plaintext after
base64url/X25519/AES-GCM overhead (the v2 signed wrapper's extra 112 bytes
still fits); plaintext sends keep the 10,000-character cap.

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /api/v1/e2ee/policy` | Bearer | — | `200` `{activationEnabled, requireV2, settingsUiEnabled, maxActiveDevices, serverManagedActivation}` — read-only live E2EE rollout policy for client UI gating; `settingsUiEnabled` is nullable (`null` = inherit client default, `true` = show, `false` = hide) | `UNAUTHORIZED` 401 |
| `PUT /api/v1/e2ee/devices/{deviceId}` | Bearer | `{publicKey, signingPublicKey?}` — each base64url no-padding, decodes to 32 bytes | `200` `{deviceId, publicKey, createdAt, signingPublicKey?}`; idempotent for the same id+owner+keys while active. An active device may add a signing key once; adding a different signing key is `E2EE_DEVICE_CONFLICT`. | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `E2EE_DEVICE_CONFLICT` 409 · `E2EE_DEVICE_LIMIT` 409 (configurable `1..20`, default `10` active devices) · `RATE_LIMITED` 429 |
| `DELETE /api/v1/e2ee/devices/{deviceId}` | Bearer (own device) | — | `204` for an authenticated request with a valid UUID. Revokes an active registration owned by the caller. Other IDs are a no-op. Sessions remain active. | `UNAUTHORIZED` 401 |
| `GET /conversations/{conversationId}/e2ee` | Bearer member, DIRECT only | — | `200` `{enabled, devices: [{userId, deviceId, publicKey, signingPublicKey?}], experimentalV1ActivationAllowed, version}` — active devices of all current members, the rollout capability (`false` while new activation is gated off), and the new-send protocol (`1` or `2`) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `E2EE_UNSUPPORTED_CONVERSATION` 409 |
| `PUT /conversations/{conversationId}/e2ee` | Bearer member, DIRECT only | `{enabled}` boolean | `200` same shape as GET; no-op when unchanged (no SYSTEM line). A fresh activation selects `version: 2` when every active member device has a signing key and the conversation has no `E2EE_V1` rows, otherwise `1`; existing v1 history keeps a conversation on v1. | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `E2EE_UNSUPPORTED_CONVERSATION` 409 · `E2EE_PEER_NOT_READY` 409 · `E2EE_V1_ACTIVATION_DISABLED` 409 (only false→true while `nexachat.e2ee.v1-activation-enabled=false`) · `RATE_LIMITED` 429 (shared 10/min conversation-mutation bucket) |

Toggling posts a `SYSTEM` line ("\<name\> turned on/off end-to-end encryption")
and broadcasts the regular `CONVERSATION_UPDATED` snapshot. Logout-all and
account deletion revoke every device of the user. The ordinary logout endpoint
revokes session credentials. Before calling it, Android separately attempts
`DELETE /api/v1/e2ee/devices/{deviceId}` for the current installation while the
access token is still valid. Logout proceeds even if that request fails, so the
device may remain active on the server.

Encrypted sends additionally obey: TEXT only (`E2EE_MEDIA_UNSUPPORTED`);
`encryption` must match the conversation version — `E2EE_V1`/`e2ee1:` for v1,
`E2EE_V2`/`e2ee2:` for v2 (`E2EE_REQUIRED` when absent in an enabled chat,
`E2EE_NOT_ENABLED` in a plaintext chat, `VALIDATION_FAILED` for a mismatched
prefix/scheme or any other scheme); no mentions; 1-40 unique envelopes (two direct-chat members × the configurable per-user device cap of up to 20). Every
current member must own at least one active E2EE device: a new send while any
member has zero active devices fails with `409 E2EE_PEER_NOT_READY` before the
row is stored, the change version is allocated, or any push is emitted. The
envelope device set must equal the active devices of all current members
(`E2EE_STALE_DEVICES` for a missing or extra deviceId, and at v2 every active
device must also carry a signing key). The server validates the scheme/prefix
but Ed25519 verification and sender-key pinning are performed by clients (see
`e2ee.md`). An idempotent replay of an already-stored `clientMessageId` still
returns the stored row unchanged. Edits of encrypted messages return
`E2EE_EDIT_UNSUPPORTED`; delete/recall is unchanged. Summary and ask return
`E2EE_AI_UNAVAILABLE` on `e2ee_enabled` conversations, and encrypted rows are
excluded from message/archive search, summary windows, and RAG indexing.
`InboxEntry` gains `e2eeEnabled` and `lastMessageEncrypted` (the last-message
snippet is `null` for encrypted rows); `ReplyRefResponse` gains `encrypted`
with `content: null` for encrypted quote targets.

Reminder creation and editing are plaintext surfaces: in an `e2ee_enabled`
conversation, `POST /conversations/{id}/reminders` and
`PATCH /conversations/{id}/reminders/{reminderId}` return `409 E2EE_REQUIRED`.
Existing reminders created before encryption was enabled remain listable and
deletable (their stored plaintext titles stay visible to members, and their
pointer-only scheduled delivery is unchanged).

## Conversations — `/api/v1/conversations`

Author message recall uses the server-side `nexachat.message.recall-window`
setting, defaulting to 24 hours and bounded from 1 minute through 7 days
(`PT1M`–`P7D`; the boundary is inclusive, so a recall exactly at
`createdAt + recallWindow` still succeeds). The effective seconds and
`groupAdminMayRecallAfterWindow` policy are returned in register, login, and
refresh `AuthResponse` payloads; `recallWindowSeconds` reports the configured
window so clients can hide unavailable actions without assuming the default.
A current group admin may recall any group message regardless of age — the
window applies to the author only. Recalling an already-recalled message is a
`204` no-op. Android uses a local "Delete for me" action after an author's
window expires; this hides the message from that signed-in device without
sending the server recall request. A group admin's "Admin delete" action still
uses the server-authorized message DELETE.

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `POST /conversations/direct` | Bearer | `{phone}` **or** `{userId}` — exactly one (XOR); `phone` ≤32 chars | `201` created / `200` existing — same `ConversationResponse` either way (idempotent) | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `USER_NOT_FOUND` 404 · `RATE_LIMITED` 429 (10/min per user, shared with conversation creation/rename) |
| `GET /conversations` | Bearer | Optional `limit?` (1–200; defaults to 50 on the first page and 200 with a cursor), stable opaque `cursor?`, `archived?`, and caller-owned `labelId?`; repeat `limit`, `archived` and `labelId` on each cursor page. If `X-Next-Cursor` is returned, pass it as `cursor` for the next page; omitted parameters do not request an unbounded list | `200` `InboxEntry[]`, pinned conversations first, then `lastMessageSeq DESC` (no-message chats last), each with the caller's `labels: [uuid]`; a non-final page carries `X-Next-Cursor` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 |
| `GET /conversations/{conversationId}/messages` | Bearer | Query `beforeSeq?`, `afterSeq?` (mutually exclusive), `limit?` (default 30, clamped to 1–100) | `200` `MessagePageResponse` — `beforeSeq` newest-first; `afterSeq` oldest-first | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `POST /conversations/{conversationId}/messages` | Bearer | `{clientMessageId, type, content?, replyToId?, attachmentIds?, mentions?, mentionAll?}` — content ≤10,000 characters; at most 10 attachment IDs and 20 mentions; E2EE sends add `encryption` and `e2eeEnvelopes` | `201` created / `200` dedup hit — `MessageResponse` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 · `CONVERSATION_NOT_FOUND` 404 · `MESSAGE_NOT_FOUND` 404 · `FILE_NOT_FOUND` 404 · `E2EE_REQUIRED` 409 · `E2EE_NOT_ENABLED` 409 · `E2EE_MEDIA_UNSUPPORTED` 409 · `E2EE_PEER_NOT_READY` 409 · `E2EE_STALE_DEVICES` 409 |
| `PATCH /conversations/{conversationId}/messages/{messageId}` | Bearer, message author | `{content, mentions?, mentionAll?}` — trimmed, non-blank, ≤10,000 chars; TEXT only | `200` current `MessageResponse`; unchanged content and mention state is a no-op | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 · `NOT_MESSAGE_AUTHOR` 403 · `MESSAGE_NOT_FOUND` 404 · `MESSAGE_DELETED` 409 · `E2EE_EDIT_UNSUPPORTED` 409 · `RATE_LIMITED` 429 (30/min per user, shared with delete) |
| `DELETE /conversations/{conversationId}/messages/{messageId}` | Bearer, message author; a current group admin may moderate any group message | — | `204` (idempotent recall; author may recall through the inclusive `createdAt + recallWindow` boundary; tombstone retains seq, clears content and mentions, hides attachments, and removes reactions and pin; attachment reads return `ATTACHMENT_NOT_FOUND`) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_MESSAGE_AUTHOR` 403 · `MESSAGE_NOT_FOUND` 404 · `RECALL_WINDOW_EXPIRED` 409 · `RATE_LIMITED` 429 (30/min per user, shared with edit) |
| `GET /conversations/{conversationId}/messages/search` | Bearer member | `q` (trimmed, 2–100 chars), optional `limit` (1–50, default 20), `beforeSeq?` | `200` `MessagePageResponse`, newest-first; literal, case- and accent-insensitive TEXT substring match | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `RATE_LIMITED` 429 (60/min per user) |
| `POST /conversations/{conversationId}/read` | Bearer | `{upToSeq}` — non-negative seq no greater than the highest seq visible to the caller; replaying the caller's existing watermark is allowed; watermark is monotonic | `204` empty (also advances the delivered watermark to the same seq; broadcasts the persisted `MESSAGE_READ` watermark unless the caller has `showSeen=false`) | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `POST /conversations/{conversationId}/delivered` | Bearer member | `{upToSeq}` — non-negative seq no greater than the highest seq visible to the caller; replaying the caller's existing watermark is allowed; watermark is monotonic; same payload/service as the STOMP `.../delivered` frame | `204` empty (broadcasts the persisted `MESSAGE_DELIVERED` watermark) | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `PUT /conversations/{conversationId}/mute` | Bearer member | `{mutedUntil?, forever?}` — exactly one of `mutedUntil` (ISO-8601 UTC instant, strictly in the future, at most 365 days from now) or `forever: true` | `204` empty (idempotent; the mute is stored for the caller only) | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `DELETE /conversations/{conversationId}/mute` | Bearer member | — | `204` empty (idempotent no-op when already unmuted) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `PUT /conversations/{conversationId}/archive` | Bearer member | — | `204` empty (idempotent; hidden from the default inbox) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `DELETE /conversations/{conversationId}/archive` | Bearer member | — | `204` empty (idempotent no-op when not archived) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `PUT /conversations/{conversationId}/unread` | Bearer member | — | `204` empty (idempotent; rewinds only the caller's `lastReadSeq` to `lastMessageSeq - 1` when fully read; peers are not notified) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `PUT /conversations/{conversationId}/pin` | Bearer member | — | `204` empty (idempotent; pinned conversations sort first in the caller's inbox; ≤5 pinned conversations per user) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `CONVERSATION_PIN_LIMIT` 409 |
| `DELETE /conversations/{conversationId}/pin` | Bearer member | — | `204` empty (idempotent no-op when not pinned) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `PUT /conversations/{conversationId}/wallpaper` | Bearer member | `{key, dim}` (`WallpaperRequest`) | `204` empty (shared 2-sided preset or dim update; broadcasts `WALLPAPER_UPDATED`) | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `FORBIDDEN`/`BLOCKED` 403 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `POST /conversations/{conversationId}/wallpaper/photo` | Bearer member | Multipart `file` still image + optional query `dim` (`0..100`) | `200` `WallpaperResponse` (`{wallpaperKey: "photo:...", wallpaperDim}`; broadcasts `WALLPAPER_UPDATED`) | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `FILE_TOO_LARGE` 413 · `MIME_NOT_ALLOWED` 415 · `RATE_LIMITED` 429 (10/min per user) |
| `GET /conversations/{conversationId}/wallpaper/photo` | Bearer member | Optional query `v` (version token) | `200` still image bytes (private cache when `v` matches) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `FILE_NOT_FOUND` 404 |
| `DELETE /conversations/{conversationId}/wallpaper` | Bearer member | — | `204` empty (clears shared wallpaper and enqueues custom photo cleanup) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `PUT /conversations/{conversationId}/ai-opt-out` | Bearer member | — | `200` `{conversationId, aiOptOut: true}` (idempotent; sets the caller's own opt-out for this conversation) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `RATE_LIMITED` 429 (10/min per user) |
| `DELETE /conversations/{conversationId}/ai-opt-out` | Bearer member | — | `200` `{conversationId, aiOptOut: false}` (idempotent) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `RATE_LIMITED` 429 (10/min per user) |
| `GET /conversations/{conversationId}/ai-opt-out` | Bearer member | — | `200` `{conversationId, aiOptOut: <bool>}` — the caller's own state only | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |

## Message translation — `/api/v1`

RAG-grounded translation of conversation text; see
[`ai-translation.md`](ai-translation.md) for the full pipeline. Every route
requires conversation membership, refuses E2EE conversations/messages and
senders who opted out of AI, and only charges the per-user minute/day
budget when a provider call actually happens (cache hits and same-language
short-circuits are free). Supported `targetLang` values: `vi`, `en`, `zh`,
`ja`, `ko`, `fr`, `de`, `es`, `th`, `id`, `ru`, `ar`, `pt`, `hi` (aliases
and BCP-47 forms are normalized).

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `POST /messages/{messageId}/translate` | Bearer member | `{targetLang}` | `200` `{text, sourceLang, targetLang, cached, model}`; `cached: true` on cache hits | `VALIDATION_FAILED` 400 · `TRANSLATION_UNSUPPORTED` 400 · `UNAUTHORIZED` 401 · `AI_OPTED_OUT` 403 · `AI_CONSENT_REQUIRED` 403 · `MESSAGE_NOT_FOUND` 404 (unknown message, or caller outside the conversation - probe-safe) · `MESSAGE_DELETED` 409 · `E2EE_AI_UNAVAILABLE` 409 · `RATE_LIMITED` 429 · `TRANSLATION_UNAVAILABLE` 503 |
| `POST /conversations/{conversationId}/translate-batch` | Bearer member | `{messageIds, targetLang}` - ≤20 ids | `200` `{results: [{messageId, text?, sourceLang?, targetLang, cached?, model?, error?}], partial}` - one item per distinct requested id in first-seen request order (duplicate ids are deduplicated); per-item refusals and failures carry a stable error code in `error` instead of failing the batch. `partial: true` when the deadline cut processing short; ids not processed are returned with `error: "TRANSLATION_UNAVAILABLE"` and no provider call | `VALIDATION_FAILED` 400 · `TRANSLATION_UNSUPPORTED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `E2EE_AI_UNAVAILABLE` 409 |
| `GET /conversations/{conversationId}/translation-glossary` | Bearer member | — | `200` `{conversationId, terms: [{term, replacement?}]}` | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `PUT /conversations/{conversationId}/translation-glossary` | Bearer member | `{terms: [{term, replacement?}]}` — ≤50 terms, each ≤100 chars; `replacement` absent means "keep verbatim"; case-insensitive dedupe, last wins | `200` stored glossary | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `GET /conversations/{conversationId}/translate-prefs` | Bearer member | — | `200` `{conversationId, autoTranslate, targetLang}` | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `PUT /conversations/{conversationId}/translate-prefs` | Bearer member | `{autoTranslate, targetLang}` — full replace; null/blank `targetLang` clears the conversation override | `200` stored prefs | `VALIDATION_FAILED` 400 · `TRANSLATION_UNSUPPORTED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |

## Disappearing messages — `/api/v1/conversations`

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `PUT /conversations/{conversationId}/disappearing` | Bearer member (direct) or group admin | `{seconds}` — one of `0` (off), `3600`, `86400`, `604800`, `2592000`, `7776000` | `200` `ConversationUpdatePayload` carrying `disappearingSeconds`; setting the current value is a no-op | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 (group, non-admin) · `CONVERSATION_NOT_FOUND` 404 |

New messages in a conversation with a timer carry `expiresAt`; changing the timer writes a system message and never affects messages already sent. Sync deltas and inbox entries expose the timer as `disappearingSeconds` (`0` = off).

## Conversation labels — `/api/v1/labels`

Labels are private per-user preferences. Names are trimmed, 1–30 Unicode
characters, and case-insensitively unique per user; each user may create at
most 10. `colorId` is one of `INDIGO`, `BLUE`, `CYAN`, `TEAL`, `EMERALD`,
`AMBER`, `ROSE`, or `PURPLE`. Each caller can assign up to 3 of their labels
to each conversation they belong to. Assignment, removal and label deletion
are idempotent; deleting a label or leaving/being removed from a conversation
clears its assignments. All writes share a 30-per-minute per-user rate limit.

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /labels` | Bearer | — | `200` caller's labels ordered by name | `UNAUTHORIZED` 401 |
| `POST /labels` | Bearer | `{name, colorId}` | `201` `LabelResponse` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `RATE_LIMITED` 429 |
| `PATCH /labels/{labelId}` | Bearer, label owner | Optional `{name?, colorId?}`; omitted fields stay unchanged | `200` `LabelResponse` | `VALIDATION_FAILED` 400 · `NOT_FOUND` 404 · `UNAUTHORIZED` 401 · `RATE_LIMITED` 429 |
| `DELETE /labels/{labelId}` | Bearer | — | `204` (idempotent; deletes caller's label and assignments) | `UNAUTHORIZED` 401 · `RATE_LIMITED` 429 |
| `PUT /conversations/{conversationId}/labels/{labelId}` | Bearer member and label owner | — | `204` (idempotent; at most 3 labels per conversation for the caller) | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `NOT_FOUND` 404 · `RATE_LIMITED` 429 |
| `DELETE /conversations/{conversationId}/labels/{labelId}` | Bearer member and label owner | — | `204` (idempotent) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `NOT_FOUND` 404 · `RATE_LIMITED` 429 |
Message `mentions` are optional request objects `{userId, offset, length}`.
They are accepted only on `TEXT` messages in a `GROUP`; each target must be a
current member, target IDs must be unique, and at most 20 mentions are allowed.
`offset` and `length` count UTF-16 code units in the stored content (send keeps
the submitted text; edit trims leading and trailing whitespace before storing);
the range must be non-empty, in bounds, non-overlapping, and cannot split a
Unicode surrogate pair. Mention metadata is structured only: the server does
not infer mentions from `@` text. `mentionAll: true` is a separate group-message
flag, permitted only for current admins (`NOT_ADMIN` 403); it does not expand
into a `mentions` array. The existing per-user message send limit also covers
`mentionAll` (30 sends per 10 seconds by default); it has no separate quota.
`MessageResponse` always includes `mentions` (empty when absent) and
`mentionAll` (false when absent).
On edit, omitted `mentions` and `mentionAll` fields preserve their stored state,
with one content-change rule: when the normalized content changes, `mentions` is
omitted, and at least one stored mention targets a current member, the edit is
refused with `400 VALIDATION_FAILED` (`mentions must be resent when editing
content with member mentions`) because the stored UTF-16 offsets point into the
old text; the client must resend complete mention ranges for the new content.
If every stored mention targets a member who has since left, the content-only
edit is allowed and those old mentions are stripped. A supplied `mentions`
array replaces the stored set and is validated against the new normalized
content; `mentions: []` clears explicit targets and `mentionAll: false` clears
the group flag. Echoing an old mention entry (same user, offset and length) for
a member who has since left is stripped rather than rejected, while any new or
changed range for a non-member is `VALIDATION_FAILED`; stored departed-member
mentions are likewise stripped whenever an edit revalidates them. Deleting a
message clears both forms of mention data.
History, search, delta sync and STOMP message frames expose these fields only to
current conversation members. Archive items and AI opt-out state responses do
not include structured mention metadata.

Mute, archive, pin and **mark as unread** are **per-member preferences**: they are stored on the
caller's `conversation_members` row and are never visible to, or affect, any
other member. `PUT /conversations/{id}/unread` rewinds only the caller's
`lastReadSeq` to `lastMessageSeq - 1` when the conversation is fully read, so
`unreadCount` becomes at least 1. It does **not** broadcast `MESSAGE_READ` —
peer ticks stay as they were. An already-unread or empty conversation is an
idempotent `204`. Clearing the badge without opening the chat uses the existing
`POST /conversations/{id}/read` with `upToSeq` equal to the latest sequence. Pinned conversations sort ahead of the activity order (pinned
rows first, then `lastMessageSeq DESC` within each group); the pin ceiling is
five conversations per user and applies only to NEW pins, so re-pinning an
already pinned conversation is an idempotent `204` even at the ceiling.
A muted conversation suppresses the recipient's `NEW_MESSAGE` data push (see
[Push notifications](../operations/operations.md#push-notifications-fcm)); the conversation
still receives messages, read/delivery receipts and live WebSocket events, and
`unreadCount` keeps advancing. **Push rule:** every `NEW_MESSAGE` push is gated
by admission (only members admitted at the message's `createdAt` are
candidates) and by mute, including `SYSTEM` messages (group membership and
title notices). A
muted member still receives a `NEW_MESSAGE` push when the message explicitly
mentions that member or has `mentionAll: true` (those push pointers carry
`mentioned: "true"`), or when the `SYSTEM` event's subject is that member —
they were removed from the group or their role changed — so nobody is removed
or demoted silently. A removed member's mute row is deleted with their
membership, so the removal notice reaches them even if they had muted the
conversation. Avatar-only changes broadcast `CONVERSATION_UPDATED` and post no
SYSTEM message, so they produce no `NEW_MESSAGE` push to gate. `CALL_INVITE`
pushes always go out (a call must ring). Mute expiry is lazy: a `mutedUntil`
instant in the past is treated as not muted, so no cleanup job is required.
Archiving only changes inbox visibility — the default
`GET /conversations` (and every request that omits `archived`) excludes archived
rows, while `archived=true` returns only archived rows.

**Client convention — Zalo-style mute presets.** The preset choices
"1 hour", "4 hours", "until 8:00 AM" and "until turned back on" are computed on
the client into the `PUT /mute` body: the first three become a `mutedUntil`
instant (the next local 08:00 for "until 8:00 AM", converted to UTC) and
"until turned back on" becomes `{forever: true}`. The server stores only the
resulting instant or flag — it never interprets preset labels — and the same
365-day bound and future-instant validation apply. `DELETE /mute` is the client's
"turn back on" action.

`PATCH` broadcasts `MESSAGE_UPDATED` after commit when normalized content or
mention metadata changes. An identical content and mention state is a successful
no-op and produces no update event.
If the changed message is the conversation's last message, the existing
`CONVERSATION_UPDATED` inbox push also asks clients to refresh the snippet.
`DELETE` retains the row and sequence, sets `deletedAt`, clears content, and
removes mention rows, reaction rows and any pin. It does
not purge attachment metadata or stored file bytes; deleted-message attachment
URLs are no longer readable. History returns a tombstone with `content: null`,
`attachments: []`, `reactions: []`, `mentions: []`, and `mentionAll: false`. A
deleted last message remains the inbox `lastMessage`, with `deletedAt` and
`contentSnippet: null`; clients render
their localized deleted-message label. Reply previews keep their id/sender,
with `content: null` and `deleted: true`.

Search uses PostgreSQL `unaccent` + `ILIKE` with escaped `%`, `_`, and `\` so
those characters are literal. Flyway V4 installs `unaccent`; filtering and
newest-first pagination are scoped and ordered for the existing
`idx_msg_conv_seq` index. Flyway V8 adds a composite GIN trigram index on
`(conversation_id, unaccent(content))` so the substring predicate is indexable
on large conversations; PostgreSQL's cost planner may still prefer a table
scan on small datasets.

`GET /users/me/settings` returns `{showPresence: boolean, showSeen: boolean, aiSummaryConsent: boolean, translateTargetLang: string|null, streakReminders: boolean, socialNotifications: boolean, emailNotifications: boolean, quietHoursEnabled: boolean, quietHoursStartMinute: int, quietHoursEndMinute: int, quietHoursTimezone: string, pushMutedUntil: Instant|null, preferredLanguage: string|null}`.
`showSeen` and `showPresence` default to `true`, `aiSummaryConsent` defaults to
`false`, and `streakReminders`, `socialNotifications`, `emailNotifications`, and `quietHoursEnabled` all default to `false` (quiet hours window defaults to `1380`–`420` UTC, i.e. 23:00–07:00). `PATCH /users/me/settings`
accepts any of the fields independently (plus `clearPushMute: boolean` to clear `pushMutedUntil`); an omitted field remains unchanged,
and an empty object is rejected. `pushMutedUntil` cannot exceed 30 days from now; `preferredLanguage` accepts `vi`, `en`, `ja`, `ko`, `zh` (normalizing `zh-CN`/`zh-Hans` to `zh`), `es`, or blank to clear. `streakReminders` opts the account in or out
of the daily `STREAK_REMINDER` push (see [Streaks](#streaks---apiv1streaks-and-apiv1conversationsidstreak)).
`socialNotifications` opts the account into pointer-only `SOCIAL_ACTIVITY` FCM
pushes for reactions, comments, note replies, follows and contact-added
notices; `FRIEND_REQUEST` and `FRIEND_ACCEPTED` pushes are always sent
regardless of this switch (subject to a registered device token and OS
notification permission), so a pending friend request is never silent.

`showSeen=false` is the Zalo-style reciprocal "hidden seen" state: the caller's
`MESSAGE_READ` receipts are not broadcast and the caller does not receive other
members' `MESSAGE_READ` receipts. The caller's own `lastReadSeq` and
`unreadCount` still advance exactly as before, and `MESSAGE_DELIVERED` receipts
are unaffected. This is enforced server-side in both directions; see
[`docs/architecture/websocket-protocol.md`](websocket-protocol.md#6-delivery-guarantees).
Provider selection uses persisted `users.ai_summary_consent`, and the LLM
adapter rechecks consent immediately before an outbound request, so revoking
consent after selection prevents that request. The account-level consent is
combined with the per-conversation opt-out (`PUT/DELETE
/conversations/{id}/ai-opt-out`): an opted-out member's messages are excluded
from external AI input in that conversation even when another member consented.
Inbox entries for DIRECT conversations may include
`peerPresence: {online, lastSeenAt}`; group and hidden-peer values are omitted.
Presence changes are described in the WebSocket section and are in-memory on a
single backend node.

`UserResponse` = `{id, phone?, displayName, bio?, avatarUrl?, deleted}`; when `deleted` is true, `phone` is omitted and clients should localize the label from the flag instead of matching `displayName` text.

`ConversationResponse` = `{id, type, members: [{userId, displayName, deleted}], createdAt, aiOptOut}`.
`LabelResponse` = `{id, name, colorId, createdAt, updatedAt}`.
`InboxEntry` = `{id, type, title, avatarUrl, members: [{userId, displayName, avatarUrl, role, lastReadSeq?, lastDeliveredSeq?}], lastMessage?{seq, type, contentSnippet, senderId, createdAt, deletedAt}, unreadCount, lastReadSeq, muted, mutedUntil?, archived, pinned, pinnedAt?, labels: [uuid], aiOptOut, peerPresence?{online, lastSeenAt}, peerReadSeq, peerDeliveredSeq}`; `members[].lastReadSeq` and `members[].lastDeliveredSeq` are viewer-scoped per-member watermarks, omitted (null) when not visible: the caller's own entry and blocked members (either direction) omit both; `lastDeliveredSeq` is visible to peers regardless of `showSeen`; `lastReadSeq` is visible only when both the caller's and the member's `showSeen` are true. A visible watermark of `0` is always emitted as `0` (e.g. the member has read nothing yet), never omitted, so clients can exclude hidden members from both seen and not-seen lists. `peerReadSeq`/`peerDeliveredSeq` remain the max visible peer watermarks. `unreadCount` counts live messages with `seq > lastReadSeq` created at or after the caller's admission (`conversation_members.joined_at`) and excludes soft-deleted rows; `labels` contains only the authenticated caller's label IDs and is always an array. `lastMessage` is admission-scoped too: it is omitted when the conversation-wide newest row predates the caller's admission, while the row still ranks by that activity. Null `contentSnippet` marks a deleted last message. `muted`/`archived`/`pinned` are the **caller's own** per-member flags and are always present; `mutedUntil` is the caller's mute expiry (ISO-8601 UTC) and is omitted when the mute is forever or the conversation is not muted; `pinnedAt` is the start of the caller's current pin (ISO-8601 UTC) and is omitted when the conversation is not pinned. Null optional values may be omitted. Conversation member objects in `ConversationResponse`, `InboxEntry` and `CONVERSATION_UPDATED` (`ConversationUpdatePayload.members`: `{userId, displayName, avatarUrl, role, joinedAt}`) never include `phone`.
`aiOptOut` is the caller's own per-conversation AI opt-out state; another member's choice is never included. The same state is available directly from `GET /conversations/{id}/ai-opt-out`.
`MessagePageResponse` = `{items: MessageResponse[], nextBeforeSeq, hasMore}`; echo `nextBeforeSeq` as `beforeSeq` for the next older page only for `beforeSeq` history/search paging. `afterSeq` pages are oldest-first and set `nextBeforeSeq` to null.
`MessageResponse` = `{id, conversationId, seq, senderId, senderDisplayName, type, content, clientMessageId, replyToId, replyTo?, reactions[], attachments[], mentions[], mentionAll, createdAt, editedAt, deletedAt}` (`reactions`, `attachments` and `mentions` are always arrays — empty when unused — and `mentionAll` is false when unused; optional null fields are omitted; deleted `content` is explicit `null`).
`replyTo` preview = `{id, senderId, senderDisplayName, type, content, deleted}`; `reactions[]` = `{emoji, count, byMe}`. `replyTo` is admission-scoped: it is omitted when the viewer was not admitted at the quoted message's `createdAt` — `replyToId` still carries the reference so clients can show that a reply exists.
`SendMessageRequest.type` accepts `TEXT`, `IMAGE`, `VIDEO`, `AUDIO`, `FILE`; `SYSTEM` is server-only. `TEXT` requires non-blank `content` and must not carry `attachmentIds`; each media type requires 1–10 attachment IDs whose sniffed MIME matches the declared family (`IMAGE` = `image/*`, `VIDEO` = `video/*`, `AUDIO` = `audio/*`, `FILE` = any allowed type). Re-sending the same `clientMessageId` in the same conversation returns and re-broadcasts the stored row without inserting a second message; receivers deduplicate by message id. Reusing it in a different conversation is `VALIDATION_FAILED`.
Inbox pagination uses query parameters `limit` and `cursor`. With no parameters, the complete list and byte-compatible response body are unchanged. A `limit` page is clamped to 1–100 items; `X-Next-Cursor` contains the next opaque keyset cursor only when another page exists. A cursor without a limit returns all remaining entries. Ordering and cursors are conversation-wide activity order (`pinned` first, then `lastMessageSeq DESC`), not admission-scoped: a member admitted at T still pages past rows whose newest activity they cannot read — the admission scope applies to content (preview, unread count), not to ordering.

### Shared location and contact tokens

Location and contact sharing are client-side conventions layered on ordinary
`TEXT` messages — no server, schema or E2EE envelope changes. The message
`content` carries a versioned token; receivers parse it and render a card,
senders confirm the payload before it is sent, and malformed payloads degrade
to raw text. Tokens are single-occurrence: a payload must match the grammar
exactly to be treated as structured content.

**Location** — one line:

```
nexachat:loc:v1 <lat>,<lon>[ <label>]
```

- `lat`/`lon` are decimal degrees with up to 6 fractional digits; `lat` is in
  `[-90, 90]`, `lon` in `[-180, 180]`; `NaN`/infinity are rejected.
- `label` is optional free text: trimmed, at most 80 characters, with control
  characters, bidi controls, BOM and line/paragraph separators stripped.

**Contact** — exactly three lines:

```
nexachat:contact:v1
<display name>
<phone>
```

- `display name` is sanitized like the location label, at most 80 characters.
- `phone` is E.164: a `+` followed by 1–15 digits.

Behavior: tokens flow through the normal send, sync, offline-outbox, search
and notification paths as plain text. E2EE conversations encrypt the token
like any other text. Receivers that cannot parse a token (truncated, extra
lines, out-of-range, bad characters) render the raw text instead of a card.
Senders sanitize labels/names on encode and re-validate on render.

## Maps proxy — `/api/v1/maps`

Read-only OSM tile and Nominatim proxy. Disabled by default
(`nexachat.maps.enabled`); when disabled every route answers `404` so the
surface is indistinguishable from absent. Every route requires a Bearer session
and a per-user rate limit, and the proxy sends an identifying User-Agent.

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /api/v1/maps/tiles/{z}/{x}/{y}.png` | Bearer | `z∈[0,19]`, `x/y∈[0,2^z)` | `200` `image/png` (public, max-age) | `400` invalid · `404` disabled/missing · `502/504` upstream |
| `GET /api/v1/maps/search` | Bearer | query `q` ≤200 chars, `limit` 1..10 | `200` `{results:[{name,displayName,lat,lon,address}]}` | `400` · `404` disabled · `429` |
| `GET /api/v1/maps/reverse` | Bearer | query `lat∈[-90,90]`, `lon∈[-180,180]` | `200` `{address}` (≤80 chars) | `400` · `404` · `429` |

## Live location — `/api/v1/conversations/{id}/location-live`

Ephemeral live-position sessions. Disabled by default
(`nexachat.location-live.enabled`) and rejected on E2EE conversations, because a
live position cannot ride the TEXT-only encrypted path. State is in-memory, so a
restart ends every active session; TTL is clamped to the disappearing timer.

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `POST /api/v1/conversations/{id}/location-live/start` | Bearer member | `{durationSeconds∈{900,3600,28800},lat,lon}` | `200` payload | `400` disabled/E2EE/limit · `403` `NOT_MEMBER` · `BLOCKED` |
| `POST /api/v1/conversations/{id}/location-live/update` | Bearer owner | `{sessionId,lat,lon}` | `200` payload | `400` · `429` too soon |
| `POST /api/v1/conversations/{id}/location-live/stop` | Bearer owner | `{sessionId}` | `200` `{stopped:true}` | `400` |

Live frames broadcast as `LOCATION_LIVE_UPDATED` on the conversation topic with
`{sessionId,userId,lat,lon,expiresAt,status}`. E2EE conversations refuse live
sessions (the encrypted path is TEXT-only) and the state is re-checked on every
update; the outbound V38 block gate stops a blocked peer from receiving frames.
Session TTL is clamped to the conversation disappearing timer. Web clients load
tiles as authenticated blobs (a raw `<img>` cannot send the bearer token) and
fall back to the plain location card when the proxy is disabled.

## Conversation archive — `/api/v1/conversations/{id}/archive`

The conversation storage browser ("Kho lưu trữ"): media, documents and shared
links for one conversation. Read-only, member-only, newest first.

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /conversations/{conversationId}/archive` | Bearer member | Query `type=MEDIA\|FILE\|LINK` (required), optional `senderId=<uuid>`, `from=<ISO-8601>`, `to=<ISO-8601>`, `limit=<1..50, default 30>`, `cursor=<opaque>` | `200` `ArchiveResponse` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |

Items are ordered by the message's global `seq` descending. `from`/`to` are
inclusive and filter on the message creation instant; `from` later than `to`
is `400`. `senderId` filters on the message author. `cursor` is an opaque,
signed keyset position: a malformed, altered or cross-conversation/cross-tab
value is `400`; it is never used for authorization, so membership is
re-checked on every request. New messages inserted while a client is paging
have a higher `seq` and therefore never shift, duplicate or skip an older
page. `nextCursor` is `null` on the last page.

Tab semantics:

- `MEDIA` returns `IMAGE` and `VIDEO` attachments (the `kind` of each item);
  voice notes (`messages.type = 'AUDIO'`) are excluded from both tabs.
- `FILE` returns every other attachment. One item is emitted per attachment,
  so a message with two files yields two items.
- `LINK` returns http(s) URLs parsed from live `TEXT` messages only — at most
  10 unique URLs per message, in first-occurrence order, with sentence
  punctuation and unbalanced closing brackets trimmed. `javascript:` and
  `data:` are never emitted. The server does not fetch URLs or build previews.
- Messages with `deletedAt` set (tombstones) are excluded from every tab.

`ArchiveResponse` = `{items: ArchiveItem[], nextCursor}`.

```json
{
  "items": [
    {
      "messageId": "00000000-0000-4000-8000-000000000007",
      "seq": 7,
      "senderId": "11111111-1111-4111-8111-111111111111",
      "createdAt": "2026-11-04T09:10:00Z",
      "kind": "IMAGE",
      "attachment": {
        "id": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
        "fileName": "photo.png",
        "mimeType": "image/png",
        "sizeBytes": 20480,
        "durationMs": null,
        "blurHash": "LEHV6nWB2yk8pyo0adR*.7kCMdnj",
        "width": 1080,
        "height": 1920
      },
      "link": null
    },
    {
      "messageId": "00000000-0000-4000-8000-000000000006",
      "seq": 6,
      "senderId": "22222222-2222-4222-8222-222222222222",
      "createdAt": "2026-11-04T09:05:00Z",
      "kind": "LINK",
      "attachment": null,
      "link": { "url": "https://example.com/article" }
    }
  ],
  "nextCursor": "eyJ2Ijoi..."
}
```

`ArchiveItem` carries exactly one of `attachment`/`link`; the other is an
explicit JSON `null`. `ArchiveAttachmentView` =
`{id, fileName, mimeType, sizeBytes, durationMs, blurHash, width, height}`;
`durationMs`, `blurHash`, `width` and `height` are `null` when not known.
`ArchiveLinkView` = `{url}`.

## Groups — `/api/v1/conversations` (type `GROUP`)

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `POST /conversations/group` | Bearer | `{title, memberIds[]}` — non-blank title ≤80 chars; at least two distinct other members after deduplication and excluding the creator (three members total at creation) | `201` `ConversationResponse` (creator = ADMIN) | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `USER_NOT_FOUND` 404 |
| `PATCH /conversations/{conversationId}` | Bearer ADMIN | `{title?, avatarUrl?}` — at least one field; `title` non-blank ≤80 chars; `avatarUrl` ≤255 chars and must resolve to a relative `/api/v1/files/` path (an absolute URL on this origin is normalized); empty `avatarUrl` clears it | `200` `ConversationUpdatePayload` (broadcasts `CONVERSATION_UPDATED`; title changes also post a SYSTEM message) | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `POST /conversations/{conversationId}/members` | Bearer ADMIN | `{userIds[]}` — non-empty; ids already in the group are skipped (idempotent) | `204` (SYSTEM `MEMBER_ADDED` message broadcast) | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 · `USER_NOT_FOUND` 404 |
| `DELETE /conversations/{conversationId}/members/{userId}` | Bearer ADMIN, or the member removing themselves | — | `204` (SYSTEM `MEMBER_REMOVED`, or `MEMBER_LEFT` for self-removal; the last admin cannot be removed/leave while other members remain) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 · `VALIDATION_FAILED` 400 |
| `POST /conversations/{conversationId}/leave` | Bearer member | — | `204` (SYSTEM `MEMBER_LEFT` broadcast; the last admin is blocked while other members remain) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `VALIDATION_FAILED` 400 |
| `POST /conversations/{conversationId}/avatar` | Bearer ADMIN | `multipart/form-data` field `file`; image magic bytes only, stored under `avatars/` | `200` `{avatarUrl}` (a relative `/api/v1/files/` path; broadcasts `CONVERSATION_UPDATED`) | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 · `FILE_TOO_LARGE` 413 · `MIME_NOT_ALLOWED` 415 · `RATE_LIMITED` 429 (upload admission) |

Group `avatarUrl` values are stored only as relative `/api/v1/files/` paths: an
absolute `http(s)` URL whose path is already under that prefix is rewritten to
the relative form, and any other host, scheme, user-info, `..` or `\` is
`400 VALIDATION_FAILED` (`AvatarUrlPolicy.java`).

## Group Invite Links — `/api/v1/conversations/{id}/invite-link` and `/api/v1/invite-links`

Group invite links (Zalo "link nhóm / duyệt thành viên") allow group administrators
to create, rotate, and revoke high-entropy invite link tokens (stored securely
as SHA-256 hashes, raw tokens never logged or stored plaintext). Group admins can
toggle whether joining requires administrator approval. Authenticated users can resolve
safe previews without leaking member lists, join directly if approval is off, or
submit a join request if approval is on.

**Invite URL format.** The server returns the raw token once (on create/rotate);
the client builds the shareable URL. `debug` and `localSmoke` builds use
`nexachat://join/<token>` (Android intent filter `android:scheme="nexachat"`,
`android:host="join"`). The `release` build registers a verified App Links
filter and shares `https://<host>/join/<token>`, where the host defaults to
`nexachat.io.vn` and is overridden by the Gradle property
`inviteLinkHttpsHost` (DNS host only); the custom scheme is still accepted on
every build. The token is 43 URL-safe base64 characters (256 bits of entropy).

### Endpoints

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `POST /conversations/{conversationId}/invite-link` | Bearer ADMIN | `{expiresAt?, maxUses?, requiresApproval?}` — optional `expiresAt` (ISO-8601, future ≤30 days); optional `maxUses` (≥1); optional `requiresApproval` (boolean, default `false`) | `201` `InviteLinkResponse` (includes raw `token` for initial copy; rotates any existing active link) | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 · `NOT_A_GROUP` 400 · `CONVERSATION_NOT_FOUND` 404 |
| `GET /conversations/{conversationId}/invite-link` | Bearer ADMIN | — | `200` `InviteLinkResponse` (metadata only; `token` is `null` because it is stored hashed) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 · `NOT_A_GROUP` 400 · `NOT_FOUND` 404 (if no active link) |
| `PATCH /conversations/{conversationId}/invite-link` | Bearer ADMIN | `{requiresApproval}` | `200` `InviteLinkResponse` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 · `NOT_A_GROUP` 400 · `NOT_FOUND` 404 |
| `DELETE /conversations/{conversationId}/invite-link` | Bearer ADMIN | — | `204` No Content (revokes active link) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 · `NOT_A_GROUP` 400 |
| `GET /invite-links/{token}` | Bearer | — | `200` `InvitePreviewResponse` `{conversationId, title, avatarUrl, memberCount, requiresApproval, isMember}` (never member lists) | `UNAUTHORIZED` 401 · `NOT_FOUND` 404 (uniform 404 for unknown/expired/revoked/used-up links) · `RATE_LIMITED` 429 |
| `POST /invite-links/{token}/join` | Bearer | — | `200` `{status:"JOINED"\|"ALREADY_MEMBER", conversationId}` or `201` `{status:"PENDING", conversationId, requestId}` | `VALIDATION_FAILED` 400 (e.g. member cap) · `UNAUTHORIZED` 401 · `FORBIDDEN` 403 (banned/removed user or rejected request) · `NOT_FOUND` 404 (uniform 404) · `RATE_LIMITED` 429 |
| `GET /conversations/{conversationId}/join-requests` | Bearer ADMIN | Optional `?status=PENDING\|APPROVED\|REJECTED` · optional `?limit=` (1–100, default 100; results ordered newest first) | `200` `JoinRequestResponse[]` (at most `limit` rows) | `VALIDATION_FAILED` 400 (`limit` &lt; 1) · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 · `NOT_A_GROUP` 400 · `CONVERSATION_NOT_FOUND` 404 |
| `GET /conversations/{conversationId}/join-requests/me` | Bearer | — | `200` `JoinRequestResponse` (caller's own latest request) | `UNAUTHORIZED` 401 · `NOT_A_GROUP` 400 · `NOT_FOUND` 404 · `CONVERSATION_NOT_FOUND` 404 |
| `POST /conversations/{conversationId}/join-requests/{requestId}/approve` | Bearer ADMIN | — | `200` `JoinRequestResponse` (adds member, posts SYSTEM message, updates `status="APPROVED"`; idempotent) | `VALIDATION_FAILED` 400 (e.g. member cap or already rejected) · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 · `NOT_A_GROUP` 400 · `NOT_FOUND` 404 (used-up invite link with no valid replacement link) · `RATE_LIMITED` 429 (shared 30/min conversation-membership bucket) |
| `POST /conversations/{conversationId}/join-requests/{requestId}/reject` | Bearer ADMIN | — | `200` `JoinRequestResponse` (`status="REJECTED"`; idempotent) | `VALIDATION_FAILED` 400 (e.g. already approved) · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 · `NOT_A_GROUP` 400 · `NOT_FOUND` 404 · `RATE_LIMITED` 429 (shared 30/min conversation-membership bucket) |

`InviteLinkResponse` = `{id, conversationId, token, requiresApproval, expiresAt?, maxUses?, useCount, createdAt}`.
`token` is the raw secret and is populated only on create/rotate; every later
read returns `token: null` because only the SHA-256 hash is stored.
`JoinRequestResponse` = `{id, conversationId, user: {id, displayName, avatarUrl}, status, createdAt, reviewedAt?, reviewedBy?}`;
`status` is `PENDING`, `APPROVED` or `REJECTED`.
`JoinResponse` = `{status, conversationId, requestId, created}`; `status` is
`JOINED`, `ALREADY_MEMBER` or `PENDING`; `requestId` is `null` outside a
`PENDING` outcome (the field is always serialized), and `created` distinguishes
a new `PENDING` request (`201`) from an existing one (`200`).

### Invariants & Security Rules

- **Direct Conversations:** Direct chats cannot have invite links. Any attempt returns `400 NOT_A_GROUP`.
- **Hashed Storage & Entropy:** Tokens contain 256 bits of entropy (URL-safe base64, 43 chars) and are stored hashed with SHA-256 (`token_hash VARCHAR(64) UNIQUE`). The raw token is returned only once when created/rotated and is never logged or exposed in later GET endpoints. Constant-time comparison (`MessageDigest.isEqual`) is used for hash verification.
- **Uniform 404:** Non-existent, expired, revoked, and used-up links return a uniform `404 NOT_FOUND` with `"Invite link not found or inactive"` without leaking whether the link previously existed or what group it belonged to.
- **Safe Preview:** `GET /invite-links/{token}` returns only `conversationId`, `title`, `avatarUrl`, `memberCount`, `requiresApproval`, and `isMember`. Member rosters are never exposed.
- **Banned/Removed Users:** If a member was removed by an admin (`MEMBER_REMOVED`), they are recorded in `group_invite_bans` and cannot rejoin via the same invite link (`403 FORBIDDEN`) unless an admin explicitly re-invites them (`POST /conversations/{id}/members`).
- **Member Cap & Concurrency:** Groups enforce a maximum member capacity (`nexachat.group.max-members`, default 100). Joins and approvals serialize on the conversation row with `SELECT ... FOR UPDATE` so racing joiners cannot exceed the cap. Exceeding the cap returns `400 VALIDATION_FAILED` with `details.limit`.
- **Concurrent link changes.** If revocation, rotation or expiry wins while an approval waits for the review locks, that approval returns `404 NOT_FOUND`. No membership or use is added. The request stays pending for a fresh admin decision.
- **Pending Approvals Across Link Life:** A `PENDING` request stays approvable if its invite link is rotated, revoked, or expires while it waits: the approval is still counted against that link's `maxUses`. When the original link is already used up, the approval is charged to the group's current valid link instead — so rotating/creating a new link lets the admin admit the remaining pending requests — and with no valid replacement link the approval returns `404 NOT_FOUND` ("Invite link is used up; create a new invite link to approve pending requests") while the request stays `PENDING`. `maxUses` is never waived.
- **Rate Limiting:** Link preview and join actions are rate limited per user (default 60 resolves/min, 20 joins/min) and per client IP bucket to prevent token brute-forcing (`429 RATE_LIMITED`).
- **Idempotency:** Repeated join requests while already a member return `200 ALREADY_MEMBER`; repeated join requests while approval is pending return `200 PENDING` with the existing request ID without duplicating rows. Repeated approval or rejection by admin is an idempotent 200 no-op.


## Reminders — `/api/v1/conversations/{id}/reminders`

The shared "Nhắc hẹn" board for a DIRECT or GROUP conversation: any member
creates a reminder, every member sees it, and its creator or a GROUP admin
edits/deletes it. A durable database-backed scheduler fires at `remindAt`,
pushes an FCM data message to every current member, then advances a repeating
reminder.

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /conversations/{conversationId}/reminders` | Bearer member | — | `200` `ReminderResponse[]`, `remindAt` ascending (future active rows only); existing rows stay listable when the conversation is `e2ee_enabled` | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `POST /conversations/{conversationId}/reminders` | Bearer member | `{title, remindAt, repeat?}` — title trimmed 1–200 chars; `remindAt` future and ≤365 days ahead; `repeat` `NONE\|DAILY\|WEEKLY\|MONTHLY` (default `NONE`); optional `Idempotency-Key` (UUID) | `201` created / `200` idempotent replay — `ReminderResponse` | `VALIDATION_FAILED` 400 (including the 50-active ceiling) · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `E2EE_REQUIRED` 409 (conversation is `e2ee_enabled`) · `IDEMPOTENCY_KEY_REUSED` 409 · `RATE_LIMITED` 429 (30/min per user) |
| `PATCH /conversations/{conversationId}/reminders/{reminderId}` | Bearer; creator or GROUP admin | `{title?, remindAt?, repeat?}` — at least one field; each supplied field follows the create rules | `200` `ReminderResponse` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 (GROUP) · `FORBIDDEN` 403 (DIRECT) · `CONVERSATION_NOT_FOUND` 404 · `NOT_FOUND` 404 · `E2EE_REQUIRED` 409 (conversation is `e2ee_enabled`) |
| `DELETE /conversations/{conversationId}/reminders/{reminderId}` | Bearer; creator or GROUP admin | — | `204` empty; also allowed for existing rows when the conversation is `e2ee_enabled` | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 (GROUP) · `FORBIDDEN` 403 (DIRECT) · `CONVERSATION_NOT_FOUND` 404 · `NOT_FOUND` 404 |

`ReminderResponse`:

```json
{
  "id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
  "conversationId": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
  "title": "Họp team",
  "remindAt": "2026-12-01T02:00:00Z",
  "repeat": "WEEKLY",
  "createdBy": "22222222-2222-4222-8222-222222222222",
  "createdByName": "Binh",
  "canEdit": true,
  "createdAt": "2026-11-09T09:00:00Z",
  "updatedAt": "2026-11-09T09:00:00Z"
}
```

- `remindAt` is the next occurrence the server will fire. `repeat` is the
  rule; `NONE` reminders disappear from the board after firing, while
  repeating reminders advance to their next future occurrence.
- `canEdit` is computed for the caller: true for the creator, or for a GROUP
  admin. A DIRECT non-creator cannot edit; a GROUP plain member cannot edit
  another member's reminder.
- Only future, active reminders are listed. A conversation may hold at most
  50 active reminders; the 51st create is `400 VALIDATION_FAILED` with
  `details.limit = 50`. Completed one-off rows are excluded from the count and
  purged after 30 days.
- An unknown conversation is `404 CONVERSATION_NOT_FOUND`; a non-member is
  `403 NOT_MEMBER` on every verb. A missing, deleted, or already-fired
  reminder id is `404 NOT_FOUND`.
- Reminder titles are plaintext. In an `e2ee_enabled` conversation, `POST` and
  `PATCH` are refused with `409 E2EE_REQUIRED` (new plaintext reminders and
  edits are not stored); `GET` and `DELETE` stay available for rows created
  before encryption was enabled. Those older rows keep their plaintext titles
  visible to members and keep their pointer-only scheduled delivery.
- `POST` accepts an optional `Idempotency-Key` (UUID, 24-hour cache). The first
  request returns `201`; a replay of the same endpoint and payload returns
  `200` with the original reminder without creating a second row. Reusing the
  key with a different payload is `409 IDEMPOTENCY_KEY_REUSED`. A replay
  returns the original reminder even if its `remindAt` has since passed.
- Creation is rate-limited per user (30 requests per minute by default);
  excess requests are `429 RATE_LIMITED` with `details.retryAfterSeconds`.
- The server scheduler is restart- and multi-instance-safe: it claims due rows
  with `FOR UPDATE SKIP LOCKED` plus a lease, sends the push, then advances or
  completes the row under a row lock. A missed repeating occurrence after
  downtime produces one catch-up push, not one per missed interval. A crash
  between push acceptance and the advance commit can duplicate a push; the
  claim lease makes the reminder retry instead of dropping it.
- At `remindAt` the server sends a data-only FCM push to every current member's
  registered device tokens (shared device tokens are de-duplicated):

```json
{
  "type": "REMINDER",
  "reminderId": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
  "conversationId": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
  "repeat": "WEEKLY"
}
```

No reminder title, schedule, or chat content travels through FCM—only pointer
ids (plus `repeat` for client routing). The reminder board has no WebSocket
event; clients refresh `GET /conversations/{id}/reminders` when the board opens
and when a `REMINDER` push arrives. Conversation mute does not filter reminder
pushes: every current member with a registered device token receives the
pointer (shared tokens de-duplicated), online or not.

## Group information and calls

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /conversations/{conversationId}/group-info` | Current group member | — | `200` `{description, savePhotos, mediaCount, starredCount, scheduledCount, callParticipants, callActive, callVideo}`. `callActive` is `callParticipants > 0`; `callVideo` is true when any live session visible to the caller is a video call. | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 (non-member or unknown conversation) · `NOT_A_GROUP` 400 (member of a DIRECT conversation) |
| `PATCH /conversations/{conversationId}/group-info` | Current group member; ADMIN for `description` | `{description?, savePhotos?}` — at least one; `description` ≤512 chars after trim, no NUL; `savePhotos` is `DEFAULT`, `ALWAYS` or `NEVER` | `200` same overview as GET | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 (non-member or unknown conversation) · `NOT_A_GROUP` 400 (member of a DIRECT conversation) · `NOT_ADMIN` 403 (non-admin changes `description`) |
| `GET /conversations/{conversationId}/group-call/active` | Current group member | — | `200` `{active, participants, video}` with `Cache-Control: no-store, private`. `participants` is the live room size visible to the caller (0-6); `video` is true when any visible live session is a video call; `active` is `participants > 0`. | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 (non-member, unknown or DIRECT conversation) · `RATE_LIMITED` 429 (`active` budget; `details.retryAfterSeconds` + `Retry-After`) |
| `POST /conversations/{conversationId}/group-call/join` | Current group member | `{video}` boolean | `200` `{sessionId, peers, iceServers}`. `peers` are the visible active peers `{sessionId, displayName, video}`, excluding the caller, deleted or suspended users and either-direction blocks. Joining is idempotent: a retry while the caller already holds the session in this room returns the same `sessionId` and peers with a renewed lease. | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CALL_STATE_INVALID` 409 (caller already in a direct call or holds a group-call lease in another room, or the room already holds six active sessions — blocked members' seats still count) · `RATE_LIMITED` 429 (`join` budget; `details.retryAfterSeconds` + `Retry-After`) |
| `POST /conversations/{conversationId}/group-call/poll` | Current group member, own session | `{sessionId, after?}` — `after` is ≥0 and defaults to 0 when omitted | `200` `{peers, signals}`. Refreshes the caller's 25-second lease, deletes the caller's signals with `seq <= after`, and returns the visible `peers` plus up to 64 unexpired signals with `seq > after` (`{seq, from, payload}`; `from` is the sending session id). Signals from expired, removed, deleted, suspended or blocked senders are filtered in SQL before the 64-row `LIMIT`, so dead senders cannot hide live ones. | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CALL_NOT_FOUND` 404 (missing, expired, foreign or other-user session) · `RATE_LIMITED` 429 (`poll` budget; `details.retryAfterSeconds` + `Retry-After`) |
| `POST /conversations/{conversationId}/group-call/signal` | Current group member; caller and recipient sessions active in this room; neither user blocks the other | `{sessionId, to, payload}` — `sessionId` is the caller's session, `to` the recipient's session; `payload` is 1–65,536 characters, non-blank and contains no NUL | `204` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CALL_NOT_FOUND` 404 (invalid, expired, foreign, blocked, suspended/deleted-owner or non-peer session) · `RATE_LIMITED` 429 with `details.retryAfterSeconds` and `Retry-After` (per-user or per-pair signal budget, or the recipient mailbox already holds 128 unexpired signals, would exceed 1 MiB / 1,048,576 UTF-8 payload bytes in total, or would exceed this sender's 32-message / 256 KiB share) |
| `POST /conversations/{conversationId}/group-call/leave` | Current group member | `{sessionId}` | `204`. Deletes only the caller's own session; a repeat or unknown session is still `204`. | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `RATE_LIMITED` 429 (`leave` budget; `details.retryAfterSeconds` + `Retry-After`) |

Descriptions allow 512 characters and are trimmed. Photo settings `DEFAULT`,
`ALWAYS` and `NEVER` are private to the member. `mediaCount` counts eligible
`image/*` and `video/*` attachments only, matching the archive `type=MEDIA`
view; `FILE` and `AUDIO` attachments live in the archive Files tab instead.
`starredCount` and `scheduledCount` are scoped to the caller, and
`callParticipants` counts the unexpired group-call sessions in the group that
are visible to the caller (blocked pairs excluded, caller included when
present); `callActive` is `callParticipants > 0` and `callVideo` reports
whether any of those visible sessions is a video call. The live-room rule is
identical for `group-info` and `GET ./group-call/active`: a session counts only
while `expires_at > now()` and its owner is neither deleted (`deleted_at` null)
nor suspended (`suspended_at` null); either-direction blocks between the caller
and the session owner hide that session from this caller; the caller's own
session is always visible to the caller. The same owner-state rule applies
throughout signaling: `peers`, queued `poll` signals and `signal` relay
source/recipient resolution also exclude sessions owned by deleted or suspended
accounts. `group-call/active` returns
`{active, participants, video}` where `participants` is that visible session
count (1-6 when active, including the caller when seated) and `video` is the
`bool_or` of the visible sessions' `video` flags; the response is per-viewer
and carries `Cache-Control: no-store, private`. Unknown, DIRECT and non-member
conversations all return `403 NOT_MEMBER`, consistent with the signaling
routes. Missing membership, or an unknown conversation, returns
`403 NOT_MEMBER` for `group-info` too; a member reading or patching `group-info`
on a DIRECT conversation gets `400 NOT_A_GROUP`.

Group calls are ephemeral WebRTC signaling only. `join` acquires one 25-second
lease per account (a user can hold a lease in only one room at a time); `poll`
renews it, while `signal` and `group-info` never do. Joining is idempotent:
retrying while the caller already holds an active session in the same room
returns that same `sessionId` and peers (`200`) with a renewed lease, so a lost
response never strands a client without a session; a lease held in another room
is still `409 CALL_STATE_INVALID`. Rooms admit six active sessions in total, so
a caller sees at most five visible peers. Blocked, deleted or suspended owners'
unexpired rows still count toward the six-seat cap; only a genuinely full room
returns 409 (hidden blocked peers no longer hide a free seat). Signals expire 30
seconds after insert and are also acknowledged explicitly by `poll` (`after`);
`leave` deletes the caller's session and cascades the signals it sent or
received. Expired sessions and signals are invisible immediately and are swept
by a scheduled cleanup (default every 30 seconds). Removing a member deletes
their session through the membership foreign key and publishes the resulting
room state (`ended` when the removed member held the last live seat).
Suspending or deleting an
account also hides its unexpired sessions immediately from `peers`, queued
`poll` signals, `signal` relay targets and idempotent-join lookup as well as
from `active`/`group-info`; because suspended or deleted accounts cannot
authenticate, they cannot renew or join and their rows expire within the
25-second lease.

Direct calls and group calls are mutually exclusive. A user holding a group-call
lease cannot send a direct `INVITE` (`409 CALL_STATE_INVALID`) or `ACCEPT` one
(`409 CALL_STATE_INVALID`, leaving the ringing call to time out); a direct
`INVITE` to a group-call participant ends as `ENDED(BUSY)` with a `CALL_BUSY`
event, the same as a callee busy on another direct call. A user in a direct call
(ringing or active) still cannot join a group call (`409`).

There is no server-side ringing or invite event, no host controls (server-side
mute, kick, raise hand, or room ownership), no recording, and no group-call
history endpoint; clients discover participants by polling and through
`GET ./group-call/active` (`{active, participants, video}`) and
`group-info.callParticipants`/`callActive`/`callVideo`. Discovery polling while
idle has its own `active` bucket so it does not consume an in-call
participant's `poll` lease. The `signal` payload cap is 65,536 characters.

Group-call endpoints are rate limited per user per minute: `join` 10, `poll`
120, `active` 120, `signal` 300, `leave` 60; `signal` additionally has a 90/min
budget per sender→recipient pair. The larger signal budgets cover a full mesh
setup (~16 signals per peer pair: offer/answer, media flags, ICE candidates),
mute/camera toggles and an immediate reconnect or second call within the same
minute; stored volume stays bounded by the mailbox quotas below. A recipient
mailbox holds at most 128 unexpired messages / 1 MiB of UTF-8 payload bytes,
and one sender may occupy at most 32 messages / 256 KiB of it, so a single
member cannot fill a peer's mailbox. Rate-limit and
mailbox-full refusals are `429 RATE_LIMITED` with `details.retryAfterSeconds`
and `Retry-After`; a mailbox-full hint is the time until the next queued signal
expires. `poll` filters signals from expired, removed, deleted or blocked
senders in SQL before the 64-signal `LIMIT`, so dead senders cannot hide live
signals.

## Scheduled messages — `/api/v1/conversations/{id}/scheduled-messages`

An author-scoped queue: a member schedules a TEXT message for later, the
server sends it through the ordinary message path at `sendAt` (never early;
an instance that was asleep sends late on its next wake). Only the author
sees their scheduled rows — other members learn nothing until the message
lands as a normal `MESSAGE_CREATED`.

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /conversations/{conversationId}/scheduled-messages` | Bearer member | — | `200` `ScheduledMessageResponse[]`, `sendAt` ascending — the caller's PENDING + FAILED + SENT (last 24h) rows | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `POST /conversations/{conversationId}/scheduled-messages` | Bearer member | `{clientMessageId, body, sendAt}` — body is the TEXT content contract (1–10,000 chars, no NUL); `sendAt` is clamped to `[now+60s, now+365d]` and the response echoes the clamped value | `201` created / `200` idempotent replay of a still-PENDING row — `ScheduledMessageResponse` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `E2EE_REQUIRED` 409 · `SCHEDULED_LIMIT` 409 · `SCHEDULED_INVALID` 409 · `RATE_LIMITED` 429 (30/min per user) |
| `DELETE /conversations/{conversationId}/scheduled-messages/{scheduledId}` | Bearer member, author of the row | — | `204` empty | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_FOUND` 404 · `DISPATCHING` 409 (`details.status`) |
| `PATCH /conversations/{conversationId}/scheduled-messages/{scheduledId}` | Bearer member, author of the row | `{body?, sendAt?}` — at least one required; same TEXT contract and `sendAt` clamping as create; a changed `sendAt` clears `next_attempt_at` | `200` `ScheduledMessageResponse` — the updated row | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_FOUND` 404 · `E2EE_REQUIRED` 409 · `DISPATCHING` 409 (`details.status`) |

`ScheduledMessageResponse`:

```json
{
  "id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
  "conversationId": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
  "clientMessageId": "cccccccc-cccc-4ccc-8ccc-cccccccccccc",
  "body": "Nhắc bạn họp lúc 9h",
  "sendAt": "2026-12-01T02:00:00Z",
  "status": "PENDING",
  "failureCode": null,
  "sentMessageId": null,
  "createdAt": "2026-11-23T09:00:00Z",
  "updatedAt": "2026-11-23T09:00:00Z"
}
```

- `clientMessageId` is both the POST idempotency key (unique per sender) and
  the `clientMessageId` the dispatched message carries — a replayed POST and a
  retried dispatch resolve to the same message row either way. Replaying a key
  whose row already terminated is `409 SCHEDULED_INVALID` with
  `details.status`; the same key reused in a different conversation is
  `400 VALIDATION_FAILED`, mirroring the send contract.
- `body` is only populated while the row is PENDING; every terminal transition
  scrubs it server-side. A SENT row's content lives in the message
  `sentMessageId` points at. `failureCode` is set on FAILED rows (and on an
  administrative CANCELED): `NOT_MEMBER`, `E2EE_REQUIRED`, `E2EE_NOT_ENABLED`,
  `E2EE_MEDIA_UNSUPPORTED`, `VALIDATION_FAILED`, `SCHEDULED_LIMIT`,
  `ACCOUNT_DELETED`, or `FAILED_RETRY_EXHAUSTED` (dead-lettered 24h after
  `sendAt` when every retry was refused).
- At most 50 PENDING rows per sender per conversation; the 51st create is
  `409 SCHEDULED_LIMIT`. Scheduling into an E2EE-enabled conversation is
  `409 E2EE_REQUIRED`, the same refusal the send path uses.
- DELETE succeeds only while the row is PENDING and unclaimed (or its dispatch
  claim lease already expired). A row mid-dispatch answers
  `409 DISPATCHING`; a row already terminal also answers `409 DISPATCHING`
  with `details.status`. A row that is not the caller's is `404 NOT_FOUND`.
- The dispatcher claims due rows with `FOR UPDATE SKIP LOCKED` plus a lease,
  sends on a small worker pool, and marks the outcome in a second transaction
  — the claim scan never holds locks into a send. A retryable failure
  (suspended sender, transient error) releases the claim for an exponential
  backoff capped at 10 minutes; a row still undelivered at `sendAt + 24h` is
  dead-lettered `FAILED_RETRY_EXHAUSTED`. Account deletion cancels pending
  rows immediately (`failure_code = ACCOUNT_DELETED`); a sender who left the
  conversation or was deleted before the row dispatched fails at send time
  (`NOT_MEMBER`, `ACCOUNT_DELETED`).
- Terminal transitions push a `SCHEDULED_MESSAGE_UPDATED` frame to the
  author's `/user/queue/inbox` so all of the author's devices converge
  (clients learn about FAILED sends without polling):

```json
{
  "eventType": "SCHEDULED_MESSAGE_UPDATED",
  "conversationId": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
  "serverTs": "2026-11-23T09:00:00Z",
  "payload": {
    "scheduledId": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
    "clientMessageId": "cccccccc-cccc-4ccc-8ccc-cccccccccccc",
    "status": "FAILED",
    "failureCode": "NOT_MEMBER",
    "sendAt": "2026-12-01T02:00:00Z",
    "sentMessageId": null
  }
}
```

## Group polls — `/api/v1/conversations/{id}/polls`
Polls exist only in GROUP conversations. Any current member may create and
vote; the poll creator or a group ADMIN may close or delete. A former member's
votes stay counted but that user cannot vote again, because membership is
rechecked on every request. A DIRECT conversation returns `400 NOT_A_GROUP`;
a non-member of any conversation returns `403 NOT_MEMBER` before the type is
checked. Every poll surface is scoped to the caller's admission
(`conversation_members.joined_at`, the same boundary message history
applies): a member admitted after a poll was created cannot read, vote,
retract, close or delete it — every per-poll route answers
`404 POLL_NOT_FOUND`, indistinguishable from an unknown id even for a group
ADMIN — `GET /polls` and `GET /polls/changes` omit pre-admission polls,
tombstones included, and a `before` cursor naming one is `VALIDATION_FAILED`
like any invalid cursor. Voter lists are unaffected: a late joiner's vote on
an admitted poll is shown to admitted members under the usual anonymity
rules.

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `POST /conversations/{id}/polls` | Bearer member | `{question, options[], multipleChoice?, anonymous?, closesAt?}` — question 1–200 chars; 2–10 unique options, each 1–100 chars; optional expiry in the future and at most 30 days out | `201` `PollResponse` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `NOT_A_GROUP` 400 · `RATE_LIMITED` 429 (10/min per user) |
| `GET /conversations/{id}/polls` | Bearer member | `limit?` (1–100, default 50), `before?` (id of the previous page's last item) | `200` `PollPageResponse`, newest first | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `NOT_A_GROUP` 400 |
| `GET /conversations/{id}/polls/changes` | Bearer member | `since?` (last applied `version`, default 0), `limit?` (1–200, default 100) | `200` `PollChangesResponse`, ascending `version` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `NOT_A_GROUP` 400 |
| `GET /conversations/{id}/polls/{pollId}` | Bearer member | — | `200` `PollResponse` | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `NOT_A_GROUP` 400 · `POLL_NOT_FOUND` 404 |
| `PUT /conversations/{id}/polls/{pollId}/vote` | Bearer member | `{optionIds[]}` — the complete selection: exactly 1 for single-choice, 1–10 for multiple-choice; duplicates ignored | `200` `PollResponse` (idempotent replacement) | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `POLL_NOT_FOUND` 404 · `NOT_A_GROUP` 400 · `POLL_CLOSED` 409 · `RATE_LIMITED` 429 (120/min per user) |
| `DELETE /conversations/{id}/polls/{pollId}/vote` | Bearer member | — | `200` `PollResponse` (idempotent retract) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `POLL_NOT_FOUND` 404 · `NOT_A_GROUP` 400 · `POLL_CLOSED` 409 · `RATE_LIMITED` 429 (120/min per user, shared with vote) |
| `POST /conversations/{id}/polls/{pollId}/close` | Bearer creator or group ADMIN | — | `200` `PollResponse`; repeat close is a no-op | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 · `CONVERSATION_NOT_FOUND` 404 · `POLL_NOT_FOUND` 404 · `NOT_A_GROUP` 400 · `RATE_LIMITED` 429 (30/min per user) |
| `DELETE /conversations/{id}/polls/{pollId}` | Bearer creator or group ADMIN | — | `204` empty; repeat delete is a no-op | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 · `CONVERSATION_NOT_FOUND` 404 · `POLL_NOT_FOUND` 404 · `NOT_A_GROUP` 400 · `RATE_LIMITED` 429 (30/min per user, shared with close) |
`PollResponse` = `{id, conversationId, createdBy, question, multipleChoice, anonymous, status, closesAt?, closedAt?, closedBy?, createdAt, version, voterCount, options[], myOptionIds[]}`.
- `status` is `OPEN` or `CLOSED`. It is `CLOSED` when `closedAt` is set or
  `closesAt` has been reached; the expiry boundary is inclusive (a poll whose
  `closesAt` equals the current instant is already closed).
- `options[]` = `{id, position, label, voteCount, voterIds?}`. `voterIds` is
  present only on a non-anonymous poll, sorted by UUID string; on an anonymous
  poll it is omitted for everyone, including the creator. `voteCount` always
  equals `voterIds.size()` when the list is present.
- `myOptionIds` is always the caller's own current selection (empty when none)
  and never exposes another member's identity.
- `voterCount` is the number of distinct users who voted; in a multiple-choice
  poll it can be smaller than the sum of option `voteCount`s.
- `version` is a server-assigned monotonic revision. It changes on create,
  a real vote/retract change, the first close, and the first delete. A no-op
  replay keeps the same version, which makes retries safe. Poll writes are
  serialized per conversation, so revision order matches commit order; the
  change feed is a compacted current-state feed, meaning several changes to
  one poll between two reads are collapsed into its latest revision.
- `PollPageResponse` = `{items: PollResponse[], nextBefore?}`; `nextBefore` is
  the id to echo as `before` for the next older page and is omitted on the
  last page.
- `PollChangesResponse` = `{items: [{pollId, version, deleted, poll?}], nextSince, hasMore}`.
  The feed includes deleted polls as `{pollId, version, deleted:true}` with no
  `poll` body. Echo `nextSince` on the next call. This endpoint is the
  realtime substitute for polls: the frozen `ws/WsEventType` enum has no poll
  event, so a client that wants a live board polls this feed and merges by
  `pollId`/`version`.
- Deletion is a tombstone: the poll disappears from `GET /polls`, detail
  returns `404 POLL_NOT_FOUND`, and the change feed still reports it once.
- Votes are concurrency-safe: every write locks the poll row and replaces the
  caller's selection atomically; the `(poll_id, option_id, user_id)` primary
  key makes a duplicate vote impossible. A vote that exactly matches the
  stored selection succeeds without changing `version`, even after close, so
  an offline outbox replay cannot fail on a state it already applied.
- `Idempotency-Key` is not needed for vote/retract/close/delete: their verbs
  are already idempotent. Poll creation has no dedup key.

## Attachments — `/api/v1/attachments`

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `POST /attachments` | Bearer | `multipart/form-data`, field `file` plus optional `width`, `height`, `duration` and `blurHash` — upload-first: the attachment is bound to a message later via `SendMessageRequest.attachmentIds` | `201` `AttachmentResponse` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `FILE_TOO_LARGE` 413 · `MIME_NOT_ALLOWED` 415 · `RATE_LIMITED` 429 (upload admission saturated — `Retry-After` header plus `error.details.retryAfterSeconds`) |
| `POST /attachments/presign` | Bearer | `{originalName?, mimeType, sizeBytes, width?, height?, duration?, blurHash?}` — returns `{directUploadSupported, uploadId?, uploadUrl?, method?, requiredHeaders?, uploadToken?, expiresAt?}` | `200` `PresignUploadResponse` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `FILE_TOO_LARGE` 413 · `MIME_NOT_ALLOWED` 415 · `RATE_LIMITED` 429 |
| `POST /attachments/{id}/finalize` | Bearer | `{uploadToken}` — HEAD + bounded range magic-byte verification over presigned S3 object; binds unbound `message_attachments` row | `200` `AttachmentResponse` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `FILE_NOT_FOUND` 404 · `FILE_TOO_LARGE` 413 · `MIME_NOT_ALLOWED` 415 · `RATE_LIMITED` 429 |
| `POST /attachments/{id}/copy` | Bearer: attachment owner or bound conversation member | — (server-side object clone for media forwarding; rejects E2EE messages) | `201` `AttachmentResponse` | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `ATTACHMENT_NOT_FOUND` 404 · `E2EE_MEDIA_UNSUPPORTED` 409 · `RATE_LIMITED` 429 |
| `GET /attachments/{id}/content` | Bearer: the attachment owner, or a member of the bound conversation; a recalled message's attachment is gone | — | `200` raw bytes, server-sniffed `Content-Type`, inline `Content-Disposition`, `X-Content-Type-Options: nosniff` | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `ATTACHMENT_NOT_FOUND` 404 · `FILE_NOT_FOUND` 404 |

`AttachmentResponse` = `{id, url, originalName, mimeType, sizeBytes, width?, height?, durationMs?, blurHash?}`. Internal owner/message/storage fields and creation time are not exposed in this DTO. `blurHash` is the optional BlurHash placeholder for image attachments; it is `null` (omitted on the wire) for non-image and legacy rows.
Uploads buffer the whole file on the heap, so the server admits at most `nexachat.uploads.max-concurrent` (default 16) whole-file buffers at once; this gate is shared by attachment, user-avatar and group-avatar uploads. A caller that cannot get a slot within `nexachat.uploads.acquire-timeout-ms` (default 1000) receives `429 RATE_LIMITED` with a `Retry-After` header and `error.details.retryAfterSeconds`; the client should retry the upload. Memory-constrained deployments lower `max-concurrent` (Render Free: 2).
Upload validation reads magic bytes, not the client-declared MIME; text uploads (`text/plain`, `text/markdown`, `text/csv`) must decode as UTF-8, and leading HTML/SVG/XML markup is rejected as `415 MIME_NOT_ALLOWED` (`StorageContentPolicy`). `blurHash` is accepted only on image uploads and must be 6–64 characters from the BlurHash base83 alphabet; anything else is `400 VALIDATION_FAILED`.

ISO-BMFF (`ftyp`) files are classified by their tracks, not the brand alone: Android's `MediaRecorder` writes voice notes as `.m4a` under a generic `isom`/`mp42` brand, so a brand-only check would report `video/mp4`. The sniffer walks the boxes and reads each `trak/mdia/hdlr` handler — only `soun` tracks yield `audio/mp4`, any `vide` track yields `video/mp4`. A missing, truncated, or malformed `moov` falls back to the brand (`m4a` → `audio/mp4`, `isom`/`mp41`/`mp42` → `video/mp4`, anything else is rejected). The walk is bounded (box count, no per-box allocation) and never throws on hostile boxes.

## Interactions — reactions `/api/v1/messages`, pins `/api/v1/conversations/{id}/pins`

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `POST /messages/{messageId}/reactions` | Bearer member | `{emoji}` (≤16 code points, normalized to NFC) — **toggle**: same (user, emoji) removes | `204` (broadcasts `REACTION_UPDATED`) | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `MESSAGE_NOT_FOUND` 404 · `MESSAGE_DELETED` 409 · `IDEMPOTENCY_KEY_REUSED` 409 |
| `PUT /messages/{messageId}/reactions/{emoji}` | Bearer member | emoji in the path (≤16 code points, NFC) — **idempotent add** | `204` (broadcasts `REACTION_UPDATED`) | same as POST |
| `DELETE /messages/{messageId}/reactions/{emoji}` | Bearer member | emoji in the path — **idempotent remove** | `204` (broadcasts `REACTION_UPDATED`) | same as POST |
| `GET /conversations/{conversationId}/pins` | Bearer member | — | `200` `PinnedMessageView[]` newest-first | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |
| `POST /conversations/{conversationId}/pins` | Bearer member; **GROUP: ADMIN only** | `{messageId}` — same conversation, not deleted | `204` (broadcasts `PIN_UPDATED`; ≤3 per conversation, idempotent re-pin) | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 · `MESSAGE_NOT_FOUND` 404 · `MESSAGE_DELETED` 409 · `PIN_LIMIT` 409 · `IDEMPOTENCY_KEY_REUSED` 409 |
| `DELETE /conversations/{conversationId}/pins/{messageId}` | same as POST | — | `204` (broadcasts `PIN_UPDATED {pinned:false}`; idempotent no-op) | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `NOT_ADMIN` 403 · `MESSAGE_NOT_FOUND` 404 · `IDEMPOTENCY_KEY_REUSED` 409 |

`PinnedMessageView` = `{messageId, pinnedBy, pinnedAt, message: MessageResponse}`.
Pin limit serializes under a `FOR UPDATE` lock on the conversation row.
`PUT`/`DELETE` reactions are the safe verbs for an offline outbox retry: a
replayed add/remove never inverts state. The `Idempotency-Key` header applies
to all five mutating endpoints (see [Idempotency and retries](#idempotency-and-retries)).

## Safety — blocks `/api/v1/users`, reports `/api/v1/reports`, stars `/api/v1/messages`

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `POST /users/{id}/block` | Bearer | — | `204` empty — idempotent | `VALIDATION_FAILED` 400 (self) · `UNAUTHORIZED` 401 · `USER_NOT_FOUND` 404 (missing or deleted target) |
| `DELETE /users/{id}/block` | Bearer | — | `204` empty — idempotent | `UNAUTHORIZED` 401 |
| `GET /users/{id}/block` | Bearer | — | `200` `{"blocked": bool}` — per-peer probe for the chat composer | `UNAUTHORIZED` 401 |
| `GET /users/blocked` | Bearer | `?limit=` (≤100, default 50), `?cursor=` | `200` `BlockedPageResponse {items: BlockedUserView[], nextCursor}` newest first | `VALIDATION_FAILED` 400 (bad cursor) · `UNAUTHORIZED` 401 |
| `POST /reports` | Bearer | `{targetType: USER\|MESSAGE\|CONVERSATION\|POST\|COMMENT\|NOTE, targetId, reason: SPAM\|HARASSMENT\|VIOLENCE\|SEXUAL\|SCAM\|OTHER, details? ≤500, messageSnapshot? ≤500, expectedNoteVersion?}` | `201` `ReportResponse` on a new filing or `200` for a duplicate OPEN report | `VALIDATION_FAILED` 400 (also user self-report) · `UNAUTHORIZED` 401 · `USER_NOT_FOUND` 404 · `MESSAGE_NOT_FOUND` 404 · `CONVERSATION_NOT_FOUND` 404 · `POST_NOT_FOUND` 404 · `COMMENT_NOT_FOUND` 404 · `NOTE_UNAVAILABLE` 404 · `NOTE_CONFLICT` 409 · `NOT_MEMBER` 403 · `RATE_LIMITED` 429 (20/hour per user, `Retry-After` set) |
| `GET /reports/mine` | Bearer | `?limit=` (≤100, default 50), `?cursor=` | `200` `ReportPageResponse {items: ReportResponse[], nextCursor}` newest first | `VALIDATION_FAILED` 400 (bad cursor) · `UNAUTHORIZED` 401 |
| `PUT /messages/{id}/star` | Bearer member | — | `204` empty — idempotent | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 (not a member, or message predates admission) · `MESSAGE_NOT_FOUND` 404 |
| `DELETE /messages/{id}/star` | Bearer | — | `204` empty — idempotent | `UNAUTHORIZED` 401 |
| `GET /messages/starred` | Bearer | optional `conversationId` filters before pagination, `?limit=` (≤100, default 50), `?cursor=` | `200` `StarredPageResponse {items: StarredMessageView[], nextCursor}` newest star first | `VALIDATION_FAILED` 400 (bad cursor) · `UNAUTHORIZED` 401 |

`BlockedUserView` = `{userId, displayName, avatarUrl, blockedAt}` (never includes `phone`).
`ReportResponse` = `{id, targetType, targetId, reason, details, messageSnapshot, status, createdAt}`; `status` ∈ `OPEN | REVIEWED | DISMISSED`.
A `NOTE` report requires a live Note the reporter can currently see and belongs
to another account. Send the `reportVersion` UUID from that visible Note as
`expectedNoteVersion`. A changed version returns `NOTE_CONFLICT`. The server
captures its text, author and revision for staff and deduplicates per revision.
`messageSnapshot` is null in the reporter response, including duplicates and the
reporter's own report history. See [24-hour Notes](notes.md).
`StarredMessageView` = `{starredAt, message: MessageResponse}`.

Blocking is directed and invisible to the blocked side: nothing notifies them, and enforcement reads the `user_blocks` edges at each fan-out point — direct sends from a blocked user are accepted but stored `peer_suppressed` (the row never reaches the peer, never advances the shared inbox pointer, and unblocking does not retro-deliver it), calls refuse either direction, group creation/member adds/invite joins skip or refuse silently, presence and typing hide in both directions, push fan-out drops members who blocked the sender, and avatars are nulled on contact/inbox/member surfaces. A block edge also hides `phone` and `avatarUrl` on contacts, public profile and search, closes add-contact (typed `BLOCKED` for the caller's own block; uniform `USER_NOT_FOUND` for the other side), and the blocked list omits `phone`; conversation member payloads never carry a phone number at all. A `MESSAGE` report on a peer-suppressed row is `MESSAGE_NOT_FOUND` to anyone but its sender. For a plaintext message the server copies ≤500 chars of content as the evidence snapshot and ignores `messageSnapshot`; for an E2EE message the reporter's `messageSnapshot` is stored and flagged reporter-provided. Stars are per-user (unlike pins) and re-check membership at both write and read time — leaving a conversation hides its starred rows without deleting the stars.

`maxSeq` and receipt validation ignore peer-suppressed rows for every caller except their sender, so the user who blocked the sender cannot mark a suppressed row as read or delivered. Membership-admission rules are unchanged and are not part of this bound. `seq` and `changeVersion` remain conversation-global: a suppressed row can leave a sequence gap, and V2 `changeUpperBound` can advance as an empty gap interval without delivering that row.

## Files — `/api/v1/files`

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /files/**` | Bearer | Storage key is the path after `/api/v1/files/` (the `avatarUrl` returned by upload), validated before lookup in the configured storage provider. Optional `Range: bytes=a-b` / `bytes=a-` / `bytes=-n` | `200` raw bytes (no `Range`) or `206 Partial Content` (honoured `Range`); `Accept-Ranges: bytes`, server-sniffed `Content-Type` (octet-stream fallback), `Content-Disposition: inline`, `X-Content-Type-Options: nosniff`; `416` (empty body) with `Content-Range: bytes */size` for an unsatisfiable/malformed range | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 (an attachment key of a conversation the caller left) · `ATTACHMENT_NOT_FOUND` 404 (recalled message's attachment) · `FILE_NOT_FOUND` 404 · `INTERNAL_ERROR` 500 |

The serving sniff reads a bounded 64 KiB leading window and, only when it holds an ISO-BMFF `ftyp` whose kind is still undecided, a bounded 64 KiB trailing window, so a `moov`-at-end voice note is served as `audio/mp4`. Both windows are capped and the body is streamed; a large file is never buffered whole.

For server-generated avatar keys (`avatars/<uuid>.<ext>`), the GET route accepts
an optional allowlisted `w` query parameter (`96`, `160`, `320`; other values
return `VALIDATION_FAILED` 400). JPEG/PNG sources wider than the target are
resized to JPEG (PNG alpha flattened onto white) with strong variant ETag,
`If-None-Match` → `304`, `Cache-Control: private, max-age=604800, immutable`,
a bounded per-JVM LRU/single-flight cache with a fair global render bound
(2 concurrent renders by default; 1 on Render) and heap-aware cache budgets,
and transparent fallback to the full-size response for WebP, corrupt, narrow
or legacy keys. Authorization and
path checks run before any variant cache/storage access; Range requests still
serve the full-size object and non-avatar keys ignore `w`. Small web avatar
surfaces request `?w=160`; profile photo viewers and covers keep the original.

Generic uploads go through `POST /api/v1/attachments` above (upload-first,
bound to a message on send); this endpoint serves every stored object —
attachment keys are checked against the caller's conversation membership.

Files are streamed, never buffered whole. Only the first range of a
multi-range request is honoured (RFC 9110 permits a server to ignore the
rest); `HEAD` behaves like `GET` without a body.

## Delta sync — `/api/v1/sync`

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `POST /sync` | Bearer | `{watermarks: [{conversationId, lastSeq, reactionCursor?, changeCursor?, generation?}], limitPerConv?, since?, syncVersion?}` — 1–100 watermarks; legacy `limitPerConv` clamped to 1–100 (default 50); negotiated v2 change pages clamp to 1–50; `since` is the client's last sync instant | `200` `SyncResponse` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 |

`POST /chat/sync` is an alias of `POST /sync`: same handler, body and response.

The legacy `SyncResponse` is `{deltas: [{conversationId, newMessages, editedMessages, deletedMessageIds, reactionUpdates, maxSeq, hasMore, reactionCursor?, reactionsFullRefresh, muted, mutedUntil?, archived, pinned, pinnedAt?}], serverTime}`. An unnegotiated request, a request missing a per-conversation change cursor, or a request received while `nexachat.sync.change-cursors-enabled=false` keeps this legacy shape. The root `syncVersion` must be `1` or `2` when supplied.

V2 is negotiated only when the request has `syncVersion: 2`, every watermark supplies `changeCursor`, and the switch is enabled (default `true`). The response adds root `syncVersion: 2` and, on every authorized delta, `changes`, `changeCursor`, `changeUpperBound`, `changeHasMore`, `reset`, and `generation`. Each `changes` item is the current message row, including a tombstone for a recalled message, and carries `changeVersion` and `generation`. The legacy new/edited/deleted arrays remain present and empty in v2. `muted`/`archived`/`pinned` are the **caller's own** per-member flags and are always present; `mutedUntil` is the caller's mute expiry (ISO-8601 UTC), omitted when the mute is forever or the conversation is not muted; `pinnedAt` is omitted when the conversation is not pinned. The flags are carried on every delta so a second device learns a mute/archive/pin change made elsewhere without a separate inbox fetch.

For each authorized v2 watermark, the server captures the conversation's current change high-water `H` and generation `G` in one membership-filtered scalar read. The message page selects `changeCursor < changeVersion <= H`, ordered by `(changeVersion, id)`, and fetches at most `limitPerConv + 1` rows after clamping the request to 1–50. It returns at most that clamped `limitPerConv`. If the lookahead row exists, `changeHasMore=true` and `changeCursor` is the last returned row's revision; otherwise `changeHasMore=false` and `changeCursor=H`, including an empty gap interval. `changeUpperBound` is `H`. `hasMore` also covers the independent reaction event page.

In v2, `maxSeq` is the maximum message sequence visible to the caller from the same read as `H` and `G`, or zero when no message is visible. `H` and `G` remain conversation-global. A message committed after that read is eligible on a later change-cursor request.

The first reconciliation uses `changeCursor: 0` and omits `generation`. A cursor ahead of `H`, a positive cursor with no generation, or any generation mismatch returns a reset-only delta: `reset=true`, the current `generation` and `changeUpperBound`, `changeCursor: 0`, empty change and reaction payloads, and `hasMore=false`. The client restarts reconciliation from cursor zero with the returned generation. The switch is `nexachat.sync.change-cursors-enabled` (`NEXACHAT_SYNC_CHANGE_CURSORS_ENABLED`); disabling it makes even a v2 request use the legacy response path without v2 fields. `MESSAGE_CREATED` and `MESSAGE_UPDATED` carry `changeVersion` and `generation` on `MessageResponse`. `MESSAGE_DELETED` carries the same pair with `messageId` and `deletedAt` so a versioned client can apply the tombstone.

The V31/V32 forward-recovery drill builds the frozen V31 artifact from the phase base SHA, starts V32 and V31 against one temporary database, injects a pre-commit rebuild failure, then proves generation reset and reconciliation (gated by `NEXACHAT_ROLLBACK_DRILL=1` in the server integration suite). The drill creates and drops only uniquely named test databases on the PostgreSQL server selected by `IT_DB_URL`; it does not target a hosted database.

Watermarks for unknown conversations, or conversations the caller is not (or no longer) a member of, are omitted from `deltas` without an error. `editedMessages`, `deletedMessageIds` and `reactionUpdates` are populated only when `since` is supplied; a request without `since` returns `newMessages` only. `maxSeq` is the highest sequence visible to the caller even when `hasMore=true`; peer-suppressed rows count only for their sender, and zero means no message is visible.

In the legacy response, `hasMore` also covers an overflowing edit or recall
stream. Those rows are ordered by their change timestamp and bounded by
`limitPerConv`, with every row tied at the last included timestamp returned
together. If an edit or recall stream is truncated, response-wide `serverTime`
is capped to the earliest included page boundary across the requested
conversations and streams. The next legacy request can echo that value as
`since`; an untruncated response keeps its existing request-time `serverTime`.
V2 cursor paging and response fields are unchanged.

Supported by server index `idx_messages_delta_sync` on `(conversation_id, seq) INCLUDE (edited_at, deleted_at)` (Flyway V7). Flyway V19 adds the partial indexes `idx_messages_conv_edited` on `(conversation_id, edited_at) WHERE edited_at IS NOT NULL` and `idx_messages_conv_deleted` on `(conversation_id, deleted_at) WHERE deleted_at IS NOT NULL`, so the per-conversation edited/deleted scans do not fall back to a full scan of the conversation's messages.

`reactionUpdates` is derived from the append-only `reaction_events` table, so a
removal is reported even though it deletes the `message_reactions` row. The
page is bounded by `nexachat.sync.max-reaction-updates` (default 200 events,
therefore at most 200 message ids). When the page is full, `hasMore=true` and
`reactionCursor` carries the last event id consumed; the client echoes it as
the watermark's `reactionCursor` on the next request so the follow-up page
and keeps the same `since`. The first page filters events by `created_at > since`;
follow-up pages use the cursor alone so new events committed during pagination
remain visible. Reaction writers and delta readers serialize on a transaction-
scoped conversation lock, which allocates event ids in commit order and prevents
a late commit from landing below an already-issued cursor. If `since` is older
than `nexachat.sync.reaction-retention-days` (default 30), the events needed
for a partial delta may have been purged, so the delta sets
`reactionsFullRefresh=true` and the client must reload reactions from history
instead of applying the (empty) partial page.

## Calls — `/api/v1/calls` and `/api/v1/conversations`

1-to-1 voice and video calls use an authenticated STOMP signaling channel plus
three REST helpers. Call state and busy reservations live in an in-memory
registry on the current server node; PostgreSQL stores terminal history
(`call_records`, Flyway V5, media kind added by V40). Only **DIRECT**
conversations with exactly two members can place calls; group calls are out of
scope. Signaling never carries media bytes — WebRTC media is negotiated
client-side after acceptance.

The full lifecycle diagram, STOMP payload shapes, timeouts, limitations and E2E
verification live in [`docs/architecture/calls.md`](calls.md). This section lists every route
and the error surfaces verified from `CallRestController`, `CallController`,
`CallService`, and `CallFlowIT` / `CallTimeoutSchedulerGraceTest`.

### REST routes

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /calls/ice-config` | Bearer | — | `200` `CallIceConfig` — `{iceServers:[{urls:string[]}], ttlSeconds}` (`ttlSeconds` is `3600`; URLs come from `nexachat.calls.ice-servers`, comma-separated) | `UNAUTHORIZED` 401 |
| `GET /calls/{callId}/offer` | Bearer; caller or callee of the live call | Path `callId` (UUID) | `200` `CallOfferResponse` — `{callId, sdp:{type, description}, iceConfig}` | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CALL_NOT_FOUND` 404 (`GlobalExceptionHandler` maps `CallException`) |
| `GET /conversations/{conversationId}/calls` | Bearer member of a **DIRECT** conversation | Query `limit?` (default `20`, valid 1–100; a value outside the range is `400`), optional opaque `cursor?` (keyset on `startedAt` + `callId`) | `200` `CallHistoryPage` — `{items: CallHistoryItem[], nextCursor?}` | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 · `VALIDATION_FAILED` 400 (non-direct conversation, bad `limit`, or malformed `cursor`) |

`CallHistoryItem` =
`{callId, callerId, calleeId, state, endReason?, startedAt, answeredAt?, endedAt?, durationSeconds?, mediaType}`.
`state` is `RINGING`, `ACTIVE`, or `ENDED`. `endReason` is one of
`COMPLETED`, `REJECTED`, `CANCELLED`, `MISSED`, `BUSY`, or `FAILED` when the
call has ended; otherwise it is omitted/null. `mediaType` is `AUDIO` or
`VIDEO` (rows written before V40 report `AUDIO`). Items are newest-first by
`startedAt`; `nextCursor` is null on the last page.

Each terminal call also writes one `SYSTEM` chat message
`CALL|<END_REASON>|<durationSeconds>|<callerUserId>`; video calls append a
fifth part `|VIDEO`. Clients released before video calls render a five-part
row as a failed call (chat line and inbox preview only); older rows may omit
the caller id; see [`docs/architecture/calls.md`](calls.md#design-note).

**Fast-path offer (`GET /calls/{callId}/offer`).** The registry may hold one
SDP offer per ringing/active `callId` for REST retrieval (intended for FCM wake /
slow STOMP). The service returns the stored `sdp` plus the same
`iceConfig` as `GET /calls/ice-config` when the authenticated user is a
participant (`CallRegistry.find` + `peerOf`) and an offer is present
(`CallRegistry.findOffer`). If the call or offer is missing, or the user is not a
participant, `CallService` throws `CallException`
(`CALL_NOT_FOUND` or `NOT_MEMBER`). `GlobalExceptionHandler` maps those codes to
`404` / `403` on REST (`NOT_MEMBER` uses the shared `ApiErrorCode`; call-specific
codes keep their STOMP string names in the JSON `error.code`).
`CallService.validateEnvelope` allows a STOMP `INVITE` to carry an SDP
`offer` (`type` `offer`, non-blank `description` ≤ 16 KiB UTF-8); the invite
handler stores it via `registry.saveOffer` (`CallService.java:131-133`,
`470-489`) so the push-wake fast path above can serve it. The callee still
answers with an `SDP` frame after `ACCEPT`.

### STOMP signaling

| Destination | Auth | Payload | Success | Errors |
|---|---|---|---|---|
| `SEND /app/calls/{conversationId}/signal` | Bearer STOMP session; conversation member for DIRECT 1:1 | JSON `CallSignal` — `{type, callId, sdp?, candidate?, mediaType?, e2ee?}` (`type`: `INVITE`, `ACCEPT`, `REJECT`, `CANCEL`, `END`, `SDP`, `ICE`; `mediaType`: `AUDIO`, `VIDEO`; `e2ee`: optional INVITE offer `{v:1, modes, pub, required}` or ACCEPT choice `{v:1, mode, pub}`) | `204` implicit (no STOMP reply body); server events on `/user/queue/calls` | `/user/queue/errors` → `{code, clientMessageId?}` — see call codes below |
| `SUBSCRIBE /user/queue/calls` | Same session | — | Server push `CallEvent` JSON | Non-members are rejected by the STOMP interceptor before the controller (`NOT_MEMBER`) |

`CallSignal` rules (enforced before the state machine runs):

- Every frame requires `type` and `callId`.
- `INVITE` may carry `mediaType` (`AUDIO` or `VIDEO`); an absent value means
  `AUDIO` so pre-mediaType clients keep working. Any other value fails
  `VALIDATION_FAILED`; `mediaType` is rejected on non-INVITE frames.
- `INVITE` must not include `candidate`; it may carry an `sdp` offer (see above).
- `SDP` carries `sdp` only (`type` `offer` or `answer`, `description` ≤ 16 KiB UTF-8).
- `ICE` carries `candidate` only (`candidate` ≤ 1 KiB UTF-8; `sdpMid` ≤ 256 chars; `sdpMLineIndex` ≥ 0 when set).
- Other control frames (`ACCEPT`, `REJECT`, `CANCEL`, `END`) must not include SDP/ICE.
- `e2ee` is optional and allowed only on `INVITE` and `ACCEPT`: INVITE requires
  `v=1`, 1–4 unique `modes` from `web-v1`/`android-v1`, a canonical 65-byte
  base64url P-256 `pub` (`0x04` prefix), and optional boolean `required`;
  ACCEPT requires `v=1`, a `mode` offered on the INVITE, and `pub` (no
  `modes`/`required`). In text-E2EE conversations the server forces
  `required=true` and rejects an INVITE without `e2ee`; a required offer's
  ACCEPT without matching `e2ee` fails `CALL_STATE_INVALID` while the call stays
  `RINGING`. The normalized offer/choice is relayed in `payload.e2ee` of
  `CALL_INVITE`/`CALL_ACCEPTED` (see [calls.md](calls.md#call-e2ee-v1)).

Server `CallEvent` envelopes and terminal `reason` / `durationSeconds` fields are
specified in [`docs/architecture/calls.md`](calls.md#stomp-frames).

### Call state machine (signaling)

| Current state | Client `type` | Actor | Result |
|---|---|---|---|
| No call | `INVITE` | Caller (not busy) | `RINGING`; callee gets `CALL_INVITE`; record persisted |
| No call | `INVITE` | Caller while callee busy | Terminal `ENDED(BUSY)`; caller gets `CALL_BUSY` only |
| `RINGING` | `ACCEPT` | Callee | `ACTIVE`; both get `CALL_ACCEPTED` |
| `RINGING` | `REJECT` | Callee | `ENDED(REJECTED)` |
| `RINGING` | `CANCEL` | Caller | `ENDED(CANCELLED)` |
| `RINGING` | (timeout) | Server | `ENDED(MISSED)`; `CALL_TIMEOUT` to both |
| `RINGING` | `SDP` / `ICE` / `END` | Either | `CALL_STATE_INVALID` |
| `ACTIVE` | `SDP` / `ICE` | Participant | Relayed as `CALL_SDP` / `CALL_ICE` to peer |
| `ACTIVE` | `END` | Either participant | `ENDED(COMPLETED)` |
| `ACTIVE` | Last STOMP session lost | Server (after grace) | `ENDED(FAILED)` |
| `ENDED` / unknown `callId` | Any | — | `CALL_NOT_FOUND` |

Concurrent control and registry mutations serialize on a fair per-node lock;
SDP/ICE relay holds a read lock for the same transaction span (see limitations in
[`docs/architecture/calls.md`](calls.md)).

### STOMP error codes (`/user/queue/errors`)

`CALL_NOT_FOUND` (404) and `CALL_STATE_INVALID` (409) are entries in
`ApiErrorCode` and are shared with the group-call REST routes; the other three
reuse the shared names. All are returned as `WsErrorResponse.code` from
`CallController` / validation:

| Code | When |
|---|---|
| `VALIDATION_FAILED` | Malformed envelope, oversized SDP/ICE, non-direct call, or unexpected handler failure |
| `NOT_MEMBER` | Missing STOMP principal or caller not in the DIRECT conversation |
| `RATE_LIMITED` | Per-user call rate bucket exceeded |
| `CALL_NOT_FOUND` | Unknown or expired `callId` |
| `CALL_STATE_INVALID` | Frame incompatible with current call state (for example `SDP` while still ringing), or a required-E2EE call invited/answered without a matching `e2ee` handshake |

Default rate limits (`RateLimitService`, per user per minute): **20** `INVITE`,
**300** combined `SDP`+`ICE` (`call:invite:` / `call:media:` keys).

### Timeouts and configuration

| Key | Default | Behavior |
|---|---|---|
| `nexachat.calls.ring-timeout-ms` | `45000` | Ring duration before server emits `CALL_TIMEOUT` / `MISSED` |
| `nexachat.calls.disconnect-grace-ms` | `15000` | Grace after last STOMP disconnect on an `ACTIVE` call before `FAILED` |
| `nexachat.calls.ice-servers` | `stun:stun.l.google.com:19302` | Comma-separated STUN/TURN URLs returned from `ice-config` and offer |

Terminal registry entries are evicted from memory five minutes after `endedAt`;
offers are removed with the session (`CallRegistry`).

### Tests

| Area | Tests |
|---|---|
| REST history + ice-config | `CallFlowIT` |
| REST offer (unit) | `CallTimeoutSchedulerGraceTest#fastPathSdpRetrieval*` |
| STOMP state machine + errors | `CallFlowIT`, `CallControllerTest`, `CallServiceTest`, `CallStateMachineTest` |

## Conversation summary API

The server exposes `POST /api/v1/conversations/{conversationId}/summary` and
`POST /api/v1/conversations/{conversationId}/summary/local`. The local route
always uses the built-in extractive engine, including requests with `refresh: true`
on accounts that allow AI. Both routes use the same request and
response shapes, consent rules and provider behavior are specified in
[`docs/architecture/ai-summary.md`](ai-summary.md). The server requires conversation membership
and at least five usable messages. The response includes `contextOmitted`, a
neutral flag that is `true` only when the external LLM produced the summary and
some messages were excluded because their authors opted out in that
conversation; the local engine may still use those messages.

When a cached answer is replayed, the response carries the stored row's
`generatedBy`, `model`, `provider` and `fallbackReason` — the labels of the
engine that actually produced it, not of the request that triggered the replay.
A stored provider-failure fallback is replayed only briefly (the circuit-breaker
window) and never bypasses `refresh: true`. A non-member receives
`404 CONVERSATION_NOT_FOUND` under the default
`nexachat.hardening.p6.normalize-not-member-oracle=true` (otherwise
`403 NOT_MEMBER`); an unknown conversation is also `404 CONVERSATION_NOT_FOUND`.

The request body is `{scope, limit?, language?, refresh?, timeZone?}`:

- `scope` — required, one of `UNREAD` (new messages since the caller's read
  pointer), `LAST_N` (the newest `limit` messages), or `TODAY` (messages from
  the caller's local calendar day).
- `limit` — required for `LAST_N`, 5–500 (`VALIDATION_FAILED` otherwise).
- `language` — `AUTO` (default) or an explicit output language.
- `refresh` — default `false`; `true` bypasses the cached summary.
- `timeZone` — IANA id or UTC offset; only decides which local day `TODAY`
  covers. Absent defaults to `Asia/Ho_Chi_Minh` and the response's
  `period.timeZoneDefaulted` is `true`. An invalid value is rejected with
  `INVALID_TIME_ZONE` (400). The response `period` echoes
  `{date, timeZone, start, end, timeZoneDefaulted}`.

## Conversation ask API (RAG)

`POST /api/v1/conversations/{conversationId}/ask` (Bearer, conversation member)
answers a question about the caller's own conversation. The design, privacy
rules and cost controls are specified in [`docs/architecture/rag.md`](rag.md). The server API
and Android Ask screen are available.

Request:

```json
{
  "question": "When is the server migration?",
  "language": "AUTO",
  "verifiedPriorTurns": [
    {
      "question": "What did we decide?",
      "answer": "Ship on Friday.",
      "receipt": "opaque-server-receipt"
    }
  ]
}
```

`question` is trimmed, 1–500 characters; `language` is `AUTO|VI|EN`
(default `AUTO`, detected from the question). `verifiedPriorTurns` accepts up
to three prior `{question, answer, receipt}` entries. A receipt must cover the
exact question and answer and be valid for the caller's current conversation
context. The server accepts the legacy `priorTurns` field for compatibility
and disregards its unverified content. Retrieval uses the current question.
Verified history may resolve follow-up references. Requests using verified
history bypass the shared answer cache.

Response `200` (new fields are additive; older clients may ignore them):

```json
{
  "answer": "The server migration is scheduled for March 14 at 02:00.",
  "citations": [
    {
      "messageId": "uuid",
      "seq": 12,
      "snippet": "The server migration is ...",
      "role": "PRIMARY"
    }
  ],
  "mode": "EXTRACTIVE",
  "contextOmitted": false,
  "usage": { "llmCalls": 0, "inputChars": 0, "cached": false, "provider": null },
  "notFoundReason": null,
  "degradationReason": null,
  "retryable": false,
  "retryAfterSeconds": null,
  "provenance": {
    "originMode": "EXTRACTIVE",
    "generationProvider": null,
    "cacheType": null,
    "degradationReason": null,
    "llmAttempted": false
  },
  "evidenceOmitted": false,
  "retrievalAffected": false,
  "sensitiveContentRedacted": false,
  "extraction": {
    "kind": "EVIDENCE_SPAN",
    "messageId": "uuid",
    "startOffset": 4,
    "endOffset": 61,
    "truncated": false,
    "valueType": null
  },
  "suggestedQuestions": [
    "Còn địa điểm thì sao?",
    "Còn thời gian thì sao?",
    "Ai phụ trách việc này?"
  ],
  "clarificationHint": null
}
```

`mode` is `CACHE` (question cache hit), `NOT_FOUND` (no answer can be served),
`EXTRACTIVE` (a precise local evidence span or exact value answers a lookup-like
question) or `LLM` (retrieved, budgeted context). `answer` is `null` for
`NOT_FOUND`; `citations` is never null and every serialized citation belongs to
the conversation. Citation `role` is additive and distinguishes ranked primary
evidence (`PRIMARY`) from reply/neighbor context (`CONTEXT`) when the server
knows the distinction; older cached rows may omit it. Snippets are centered on
the question/evidence rather than blindly using the start of a long message.
`usage` reports the number of successful LLM answer generations, the message
characters sent to the LLM, whether the answer came from the cache, and
`provider` (`primary` or `fallback` for a cloud `LLM` answer, otherwise null).
A failed provider attempt is preserved in `provenance.llmAttempted` rather than
being misreported as a successful generation.

For `NOT_FOUND`, `notFoundReason` is one of `NO_EVIDENCE`, `LOW_SCORE`,
`PROMPT_INJECTION`, `CONSENT_REQUIRED`, `CONTEXT_SUPPRESSED`, `PROVIDER_ERROR`,
`BULKHEAD_REJECTED`, `TIMEOUT`, `SINGLE_FLIGHT_TIMEOUT`, `CONTEXT_CHANGED` or
`RAG_DISABLED`. `PROMPT_INJECTION` means the question explicitly tried to
override the assistant's rules or extract its hidden instructions; it is
non-retryable and no provider call is made. `NO_EVIDENCE` and `LOW_SCORE` are
evidence-based non-answer outcomes. Provider,
capacity, deadline and context-race outcomes are degradations rather than proof
that no evidence exists; they set `retryable` and, for short transient waits, a
small `retryAfterSeconds` hint. `TIMEOUT` means the server's end-to-end ask
budget (default 110 seconds, below the Android 130-second read timeout) was
consumed. `SINGLE_FLIGHT_TIMEOUT` means a concurrent identical computation did
not finish inside the remaining budget. `CONTEXT_CHANGED` means the source
context moved while the answer was being computed or serialized; it is retryable
and must not be interpreted as absence of evidence. `CONSENT_REQUIRED` means
consent changed or is absent and the answer was suppressed without exposing its
content. `llmAttempted` inside `provenance` preserves whether an LLM tier was
actually attempted.

`degradationReason` is normally null. It is set on a degraded successful
answer, currently when provider failure, consent absence, bulkhead capacity or
context suppression was independently answered by a high-confidence extractive
factoid. `provenance` records the original generation mode (`originMode`), the
generation provider (`primary`, `fallback` or `local` when known), the cache
type for cache replay (`exact` or `semantic`), the degradation reason and
whether an LLM was attempted. Cache hits replay the original provenance plus
the cache type; cache rows written before this field existed infer conservative
provenance from their stored mode. `sensitiveContentRedacted` is true when the
server had to remove or transform sensitive/generated material (for example a
URL or redaction placeholder) before serving it.

`suggestedQuestions` and `clarificationHint` are additive, optional guidance
fields ignored by older clients; both are always present in new responses
(`suggestedQuestions` is an array, `clarificationHint` is null on answers).
`suggestedQuestions` contains at most three short (≤120 characters) follow-up
or rephrasing prompts localized to the response language (`VI` or `EN`). They
come only from fixed localized templates chosen by response mode and reason,
never from message bodies, excluded or opted-out messages, or deleted content.
On `ANSWER`-shaped modes (`LLM`, `EXTRACTIVE`, `CACHE`) the prompts are safe
follow-ups such as asking for the time, location or owner; `clarificationHint`
is null. On `NOT_FOUND`, `clarificationHint` briefly explains the failure
class (missing evidence, temporary provider failure, retry/busy state, changed
context, consent, suppressed context, blocked injection or disabled feature)
and suggests how to rephrase or focus the question; it is localized and never
just "Hãy hỏi cụ thể hơn". Every citation (`LLM`, `EXTRACTIVE` and `CACHE`)
carries non-blank `snippet` (a localized placeholder when a message has no
preview), `role` (`PRIMARY` or `CONTEXT`), `senderName` and `sentAt`, and the
cache payload preserves those fields.

`contextOmitted` remains the neutral broad flag: `true` when at least one
eligible message in the conversation is currently excluded from retrieval
because its author opted out; it never identifies the member. The additive
`evidenceOmitted` is narrower and is true only when relevant evidence for this
question overlapped opted-out content. `retrievalAffected` is true when that
omission may have affected retrieval for this ask. `extraction` is additive
metadata for extractive answers: span or exact-value kind, source message id,
source offsets, truncation state and exact value type when applicable.

Errors use the standard envelope: `400 VALIDATION_FAILED`,
`404 CONVERSATION_NOT_FOUND` (unknown conversation, or a non-member under the
default `nexachat.hardening.p6.normalize-not-member-oracle=true`; with that
flag off a non-member gets `403 NOT_MEMBER`), `429 RATE_LIMITED` (ask bucket:
20/minute and 200/day per user). A 429 includes `details.retryAfterSeconds`,
`details.window` (`MINUTE` or `DAY`) and `details.limit`; the same positive
retry value is also mirrored in the `Retry-After` header. Provider failures
degrade to typed `NOT_FOUND` or an explicitly marked extractive degradation;
the endpoint never answers `503` for a provider problem.

`POST /api/v1/conversations/{conversationId}/ask/history/validate` (Bearer,
conversation member) checks Ask receipts before a client restores older
turns or opens their sources. An answer may include an opaque optional
`historyReceipt`. Send `{"receipts":["opaque-server-receipt"]}` with one to
eight nonblank receipts of up to 2,048 characters each. The response is
`200` with `Cache-Control: no-store` and
`{"valid":[true,false],"reasons":["VALID","REVOKED"]}`, one verdict and one
reason per receipt in request order. `reasons` is `VALID` for a valid receipt,
`STALE` for an authentic receipt whose context mutation epoch moved on or that
expired, and `REVOKED` for an identity or consent mismatch, an undecodable or
forged token, or changed content from a cited speaker. Appending a new shared
message does not invalidate a receipt; source mutations do. Validation omits
answer text and citations. A non-member receives `403 NOT_MEMBER`, an unknown
conversation `404 CONVERSATION_NOT_FOUND`, and other invalid requests use the
standard error envelope.

`GET /api/v1/rag/stats` (Bearer) returns aggregate RAG counters only:
`{requests, cacheHits, notFound, extractive, llmCalls, llmFallbackCalls,
llmFailures, inputChars, meanInputChars, embeddingCalls, embeddingFailures,
indexedMessages, promptInjectionBlocked, queryExpansionCalls,
queryExpansionFailures}` plus the provider-first counters. No message text,
questions or vectors are exposed.
**Authorization:** This endpoint is operator telemetry restricted to administrator
phone numbers configured in `NEXACHAT_ADMIN_PHONES`. Non-admin authenticated
callers receive `403 FORBIDDEN` (`code: FORBIDDEN`). When `NEXACHAT_ADMIN_PHONES`
is empty or unset, the endpoint is denied to all users.

## Admin console — `/api/v1/admin`

The staff console surface (`admin-web/`). Every route requires a Bearer access
token whose principal holds a staff role (`ADMIN`, `MODERATOR`, `AUDITOR` or
`SUPPORT`); `ADMIN`/`MODERATOR` write gates, `ADMIN`-only investigations,
role-mutating routes (`/users/{}/role`, `/rules` writes), plaintext alert
reveal, message monitoring, login history, per-account activity, session
inspection/revocation, and all `/e2ee/**` and `/social/settings*` routes are
enforced in the filter chain and services as described in
[admin-console.md](admin-console.md). Self-service MFA, passkey and step-up
routes are available to all four staff roles. Suspended accounts are rejected
by the JWT filter before routing. Sensitive mutations take a `reason` (min
length enforced) and are written to `admin_audit_log`. Alert-based content
reveal is disabled by default, requires an active `ADMIN`, and is rate-limited
per account in legacy mode. The server skips E2EE messages and messages from
senders who opted out of AI in that conversation.

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /api/v1/admin/me` | staff | — | `200` `{userId, role, displayName}` | 401/403 |
| `GET /api/v1/admin/overview` | staff | `?days=` (`7\|30\|90`, other values fall back to 7; cache keyed per window, 30 s TTL) | `200` KPIs + daily series `{kpis, days, series, generatedAt}`; `kpis.queue` `{depth, dropped, scanned, alertsCreated, enabled, dryRun}` reports effective runtime alert-pipeline `enabled`/`dryRun` (env fallback); `kpis.contentSafetyQueue` `{depth, dropped, scanned, signalsChanged, failures, enabled, dryRun}` (flags still mirror `AdminProperties`); additive workload counters `openSafetyReports` (OPEN `USER`/`MESSAGE`/`CONVERSATION` reports), `openFeedReports` (OPEN `POST`/`COMMENT`/`NOTE` reports), `overdueReports` (all OPEN reports older than 24 h), `activeContentSignals` (≤7-day content signals whose live source is visible), `activeSafetySignals` (eligible ≤7-day message signals matching current edit) | 401/403 |
| `GET /api/v1/admin/system/health` | staff | - | `200` `no-store` `{status, checkedAt, uptimeSeconds, app{name,version,build}, storage{provider,status,detail,usableMiB}, alertQueue{depth,dropped,scanned,alertsCreated,optOutSkips,failures,enabled,dryRun}, contentSafetyQueue{depth,dropped,scanned,signalsChanged,failures,enabled,dryRun}, services[{name,status,detail}]}`; `alertQueue.enabled`/`dryRun` report the effective runtime alert-pipeline override (env fallback), while `contentSafetyQueue.enabled`/`dryRun` mirror `AdminProperties` only; `services` includes `alert-pipeline` and `content-safety-pipeline` (`DEGRADED` when disabled, dropped > 0 or failures > 0); remote object storage (`s3`/`azure`) reports `UNPROBED` instead of probing local disk | 401/403 |
| `GET /api/v1/admin/rag/stats` | staff | — | `200` RAG counter snapshot (requests, cache, LLM, embeddings, `llmBulkheadRejections`) | 401/403 |
| `GET /api/v1/admin/users` | staff | `?search=&role=&status=&createdFrom=&createdTo=&page=&size=` | `200` page of user summaries | 401/403 |
| `GET /api/v1/admin/users/deleted` | staff | `?limit=` | `200` list of deleted accounts | 401/403 |
| `GET /api/v1/admin/users/{userId}` | staff | — | `200` user detail + counters | 401/403 · `USER_NOT_FOUND` 404 |
| `GET /api/v1/admin/users/{userId}/notices` | staff | `?page=&size=&lang=` (default 0/25; `size<=0` defaults to 25, max 100; optional `lang=en\|vi`, invalid value `400 VALIDATION_FAILED`) | `200` page of staff moderation notices `{id, kind, body, alertId, createdBy, createdByName, createdAt, readAt, category, custom}`, `Cache-Control: no-store`; includes soft-deleted accounts; `body` rendered in explicit `lang`, else the target account's `translate_target_lang`, else English; `category` is `LEGACY`/`ACCOUNT`/`MESSAGE` (`LEGACY` returns the stored body verbatim, structured rows use neutral EN/VI templates or the custom message); `custom` is true when an operator-authored `user_message` exists; structured V96 rows never embed the internal audit reason, while legacy rows are returned verbatim and may still contain a pre-V96 historical reason (V96 neither backfills nor redacts existing rows) | 400 `VALIDATION_FAILED` · 401/403 · `USER_NOT_FOUND` 404 |
| `POST /api/v1/admin/users/{userId}/devices` | ADMIN (live role re-check) | `{purpose: FRAUD\|IMPERSONATION\|HARASSMENT\|SECURITY}` | `200` `no-store` JSON array (max 100) of push-notification device registrations `{id, platform, deviceLabel, createdAt, updatedAt, lastUsedAt}` ordered by most recent use; FCM registration tokens are never returned or accepted; target existence is checked (includes soft-deleted rows); audited `USER_DEVICES_VIEW` (`target_type=USER`, `reason=purpose`, empty detail); 30/min per actor (durable quota) | 400 `VALIDATION_FAILED` · 401/403 · `USER_NOT_FOUND` 404 · 429 `RATE_LIMITED` (`details.retryAfterSeconds`) |
| `POST /api/v1/admin/users/{userId}/devices/{deviceId}/revoke` | ADMIN (live role re-check) | `{purpose: FRAUD\|IMPERSONATION\|HARASSMENT\|SECURITY, reason}` (reason 1-500 chars after trim, no NUL) | `204` empty; deletes only that device registration owned by the target account (row id, never a token); audited `USER_DEVICE_REVOKE` (`target_type=USER`, `reason` in audit, detail `{deviceId, platform, purpose}`); 10/min per actor (durable quota); all `/api/v1/admin/**` responses are `no-store` | 400 `VALIDATION_FAILED` · 401/403 · `USER_NOT_FOUND` 404 (unknown/deleted user) · `NOT_FOUND` 404 (unknown or foreign device) · 429 `RATE_LIMITED` (`details.retryAfterSeconds`) |
| `POST /api/v1/admin/users/{userId}/messages` | ADMIN | `{purpose, before?}` | `200` metadata only, up to 25 sent messages newest first and `hasMore`. Use the last `seq` string as the exclusive cursor. | 400 · 401/403 · 429 |
| `POST /api/v1/admin/users/{userId}/messages/{messageId}/reveal` | ADMIN | `{purpose, reason}` | `200` single eligible text `{content, expiresAt?}` after audit | 400 · 401/403 · 429 |
| `POST /api/v1/admin/users/{userId}/login-history` | ADMIN | `{purpose, days, page}` | `200` `{items, hasMore}` with event ID, time, method, registration flag and nullable IP | 400 · 401/403 · 429 (`RATE_LIMITED` with `details.retryAfterSeconds` and `Retry-After`) |
| `POST /api/v1/admin/users/{userId}/login-history/{eventId}/shared-ip` | ADMIN | `{purpose, days, page}` | `200` `{items, hasMore}` with other accounts sharing that event's IP, counts and first/last activity | 400 · 401/403 · 429 (`RATE_LIMITED` with `details.retryAfterSeconds` and `Retry-After`) |
| `GET /api/v1/admin/users/{userId}/activity` | ADMIN | `?purpose=FRAUD\|IMPERSONATION\|HARASSMENT\|SECURITY&kind=&page=&size=` — `purpose` required; `kind` optional `ALL\|POST\|COMMENT\|MESSAGE\|FRIEND_REQUEST\|REPORT\|SAFETY_SIGNAL` (default `ALL`); `page` default 0 (negative clamps to 0); `size` default 25 clamped 1–50 | `200` `{items, page, size, total}`, `Cache-Control: no-store`; newest-first `ActivityItem` `{id, kind, createdAt, state, text, meta}`; audited `USER_ACTIVITY_VIEW` each successful read; 30/min per actor | `VALIDATION_FAILED` 400 (missing/invalid purpose or kind) · `UNAUTHORIZED` 401 · `FORBIDDEN` 403 (ordinary user) · `NOT_ADMIN` 403 (moderator or stale admin) · `USER_NOT_FOUND` 404 · `RATE_LIMITED` 429 |
| `POST /api/v1/admin/users/{userId}/sessions` | ADMIN | `{purpose: FRAUD\|IMPERSONATION\|HARASSMENT\|SECURITY}` | `200` list of up to 100 active refresh-token sessions `{id, deviceLabel, createdAt, expiresAt}` (metadata only; `Cache-Control: no-store`), audited `USER_SESSIONS_VIEW`; 30/min per actor | 400 · 401/403 · `USER_NOT_FOUND` 404 · `RATE_LIMITED` 429 |
| `POST /api/v1/admin/users/{userId}/sessions/{sessionId}/revoke` | ADMIN | `{purpose, reason}` (reason 1-500 chars) | `204` empty; follows any rotated `replaced_by` chain to the live tip, revokes that refresh token and stamps the access-token cutoff so access ends immediately (other sessions refresh transparently); audited `USER_SESSION_REVOKE`; 10/min per actor | 400 · 401/403 · 404 (`NOT_FOUND` session, `USER_NOT_FOUND` target) · `RATE_LIMITED` 429 |
| `POST /api/v1/admin/users/{userId}/suspend` | staff | `{reason}` | `204` empty; revokes sessions; an ADMIN actor suspending a non-deleted staff account (role other than `USER`, not self) must also present `X-Admin-Step-Up` for purpose `USER_SUSPEND` | 401/403 · 404 · `FORBIDDEN` 403 (self or higher role) · `LAST_ADMIN` 409 · `STEP_UP_REQUIRED` 428 |
| `POST /api/v1/admin/users/{userId}/unsuspend` | staff | `{reason?}` | `204` empty | 401/403 · 404 |
| `POST /api/v1/admin/users/{userId}/revoke-sessions` | staff | `{reason?}` | `204` empty; stamps token cutoff | 401/403 · 404 |
| `POST /api/v1/admin/users/{userId}/actions` | staff | `{reason, alertId?, category?: ACCOUNT\|MESSAGE, message?}` (a warning notice; `reason` 1-500 chars audit-only; `category` defaults to `MESSAGE` when `alertId` is present and `ACCOUNT` otherwise; `message` optional 1-500 chars after trim, no NUL; `alertId` must belong to the target account's alerts) | `200` `{id, kind:"WARNING", body, createdAt, category, custom}` rendered in the target account's preferred language (`custom:true` when `message` was supplied; new-warning default bodies are neutral EN/VI templates that never include the audit reason; pre-V96 rows remain verbatim); audited `USER_WARN` (reason plus `noticeId`, `alertId`, `category` detail) | 400 `VALIDATION_FAILED` · 401/403 · `USER_NOT_FOUND` 404 |
| `PATCH /api/v1/admin/users/{userId}/role` | ADMIN | `{role, reason}` | `200` user detail | 401/403 · `LAST_ADMIN` 409 · `FORBIDDEN` 403 (self) |
| `GET /api/v1/admin/alerts` | staff | `?status=&category=&severity=&assignee=ME\|UNASSIGNED\|<uuid>&from=&to=&page=&size=` | `200` legacy alert page + up to 50 high-risk `safetySignals` for ADMIN (category, reference only, 7 days) + up to 50 `contentSignals` for ADMIN (public feed post/comment signals with author name and snippet); `assignee` filters server-side and affects `total`/`hasMore` | 400 · 401/403 |
| `GET /api/v1/admin/alerts/{alertId}` | staff | — | `200` alert detail + notes | 401/403 · `ALERT_NOT_FOUND` 404 |
| `PATCH /api/v1/admin/alerts/{alertId}` | staff | `{status?, assigneeId?, reason?}` | `200` updated alert | 401/403 · 404 |
| `POST /api/v1/admin/alerts/{alertId}/notes` | staff | `{body}` | `201` appended note | 401/403 · 404 |
| `POST /api/v1/admin/alerts/{alertId}/actions` | staff | `{action, reason}` | `200` workflow action | 401/403 · 404 |
| `POST /api/v1/admin/alerts/{alertId}/reveal` | ADMIN | `{reason}` | Disabled by default. Legacy mode returns `200` message content + context; live ADMIN re-check; audited `ALERT_REVEAL` | 401/403 (`NOT_ADMIN` for moderators or stale admins) · 404 · `RATE_LIMITED` 429 |
| `POST /api/v1/admin/alerts/bulk-dismiss` | staff | `{ids[], reason}` | `200` `{dismissed}` | 401/403 |
| `GET /api/v1/admin/rules` | staff | — | `200` rule list | 401/403 |
| `POST /api/v1/admin/rules` | ADMIN | `{name, category, severity, patternType, pattern, locale?, description?, enabled?}` | `201` rule | 401/403 · `VALIDATION_FAILED` 400 |
| `PATCH /api/v1/admin/rules/{ruleId}` | ADMIN | partial update; custom rules accept `name`, `category`, `severity`, `patternType`, `pattern`, `locale`, `description`, `enabled`, `reason` (pattern re-validated for the effective type; `pattern` required when leaving `CARD`; blank `locale` resets to `any`, blank `description` clears). Built-in rules accept only `severity` and `enabled` | `200` rule | 401/403 · 404 · `VALIDATION_FAILED` 400 |
| `DELETE /api/v1/admin/rules/{ruleId}` | ADMIN | optional `{"reason"}` (≤500 chars, JSON; kept with no body or `"reason": null`). The reason is audited into both the `RULE_DELETE` record and the implicit `RULE_UPDATE` record of a built-in toggle | `204`; built-ins disable instead | 401/403 · 404 · `VALIDATION_FAILED` 400 (over-long reason) · malformed JSON 400 · body present with non-JSON content type `UNSUPPORTED_MEDIA_TYPE` 415 |
| `POST /api/v1/admin/rules/test` | staff | `{patternType, pattern, sampleText}` | `200` `{matched, matches[]}` | 401/403 · 400 |
| `GET /api/v1/admin/audit` | staff | `?actorId=&action=&targetType=&targetId=&ip=&from=&to=&page=&size=` (`ip` exact match; `from`/`to` ISO-8601 instants; `size<=0` defaults to 25, max 100; `targetType` matched case-insensitively) | `200` audit page; each entry includes `actorName` (nullable display name snapshot) and `ip` | 400 `VALIDATION_FAILED` · 401/403 |
| `GET /api/v1/admin/audit/export` | ADMIN (live DB role re-check) | same filters as the audit list (`actorId`, `action`, `targetType`, `targetId`, `ip`, `from`, `to`); no `page`/`size` | `200` `text/csv; charset=utf-8`, `Cache-Control: no-store`, `Content-Disposition: attachment; filename="admin-audit-<UTC timestamp>.csv"`; newest-first, at most 5000 rows; columns `id, createdAt, actorId, actorName, actorRole, action, targetType, targetId, reason, ip, detail` (detail JSON; RFC 4180 escaping and spreadsheet formula neutralization with a leading apostrophe); each export appends one `AUDIT_EXPORT` audit row (filters + `rowCount`, not included in the CSV) and is limited to 10/min per actor | 400 `VALIDATION_FAILED` · 401/403 (`FORBIDDEN` user, `NOT_ADMIN` moderator/stale admin) · 429 `RATE_LIMITED` (with `details.retryAfterSeconds` and `Retry-After`) |
| `GET /api/v1/admin/reports` | staff | `?status=&targetType=&assignee=&overdue=false&slaHours=24&page=&size=` - safety targets only (`USER`, `MESSAGE`, `CONVERSATION`); `assignee=ME\|UNASSIGNED\|<uuid>`; `overdue=true` keeps OPEN reports older than `slaHours` (1-720, default 24); `size<=0` defaults to 25, max 100; `Cache-Control: no-store` | `200` `AdminReportPage` `{items, page, size, total, hasMore, summary}`; items include `snapshotReporterProvided`, target state, assignment + revision, `resolvedBy/resolvedByName/resolvedAt/resolutionReason/resolutionRevision/updatedAt`, `overdue`, `slaDueAt`; `summary` has queue-wide `{open, reviewed, dismissed, overdue, unassigned, total, slaHours}` ignoring status/assignee/overdue filters | 400 `VALIDATION_FAILED` · 401/403 |
| `GET /api/v1/admin/reports/assignees` | staff | - | `200` `[{userId, displayName, role}]`, active staff | 401/403 |
| `PATCH /api/v1/admin/reports/{reportId}/assignment` | staff | `{assigneeId, expectedRevision}`, explicit `null` releases; MODERATOR may claim unassigned or release own; audited `SAFETY_REPORT_ASSIGN` | `204` empty | 400 · 401/403 · 404 · `REPORT_ASSIGNMENT_CONFLICT` 409 |
| `POST /api/v1/admin/reports/{reportId}/resolve` | staff | `{status: REVIEWED\|DISMISSED, reason?, expectedRevision?, expectedStatus?}` - reason required for `DISMISSED`; `expectedRevision` checks `resolutionRevision` (0 when OPEN); audited `SAFETY_REPORT_RESOLVE` with previousStatus/previousRevision/resolution metadata and appends a `RESOLVED` `report_events` row | `204` empty | 400 `VALIDATION_FAILED` · 401/403 · 404 · `REPORT_RESOLUTION_CONFLICT` 409 (already resolved or stale revision/status) |
| `GET /api/v1/admin/reports/{reportId}/timeline` | staff | - | `200` `{events[{id, kind, actorId, actorName, body, detail, createdAt}], notes[{id, actorId, actorName, body, createdAt}]}`, `Cache-Control: no-store`; non-safety report id = 404 | 401/403 · 404 |
| `POST /api/v1/admin/reports/{reportId}/notes` | staff | `{body}` required nonblank 2000 chars; audited `SAFETY_REPORT_NOTE` | `201` created note, `no-store` | 400 `VALIDATION_FAILED` · 401/403 · 404 |
| `POST /api/v1/admin/reports/bulk/assign` | staff | `{reportIds[1..50], assigneeId?, release?, expectedRevision?}` - omitted assigneeId claims for caller; `release:true` clears (cannot combine with assigneeId); MODERATOR rules enforced per target | `200` `{succeeded, failed, results[{reportId, success, outcome, errorCode, message}]}`; per-target conflicts do not fail the batch; each success audited `SAFETY_REPORT_ASSIGN` | 400 `VALIDATION_FAILED` (empty/duplicate/>50 ids or invalid assignee) · 401/403 |
| `POST /api/v1/admin/reports/bulk/resolve` | staff | `{reportIds[1..50], status, reason?, expectedRevision?, expectedStatus?}` - same validation as single resolve | `200` per-target `ReportBulkResult` (`RESOLVED`/`CONFLICT`/`NOT_FOUND`); each success audited `SAFETY_REPORT_RESOLVE` and appends timeline event | 400 `VALIDATION_FAILED` · 401/403 |
| `POST /api/v1/admin/reports/{reportId}/evidence` | ADMIN (live re-check) | `{purpose: FRAUD\|IMPERSONATION\|HARASSMENT\|SECURITY, reason}` (reason 1-500 chars) | `200` `{reportId, messageId, senderId, conversationId, purpose, content, expiresAt}` only for `MESSAGE` reports passing every message-monitor disclosure guard; `Cache-Control: no-store`; audited `REPORT_EVIDENCE_VIEW` before return; 10/min per actor (reuses `nexachat.admin.reveal.per-minute`) | 400 `VALIDATION_FAILED` · 401/403 (`NOT_ADMIN` for moderator/stale admin; `FORBIDDEN` unavailable/unsupported target) · 404 `NOT_FOUND` · 429 `RATE_LIMITED`; denied attempts audited `REPORT_EVIDENCE_VIEW_DENIED` |
| `GET /api/v1/admin/feed/reports` | staff | `?status=&content=&assignee=&overdue=false&slaHours=24&page=&size=` - same SLA/summary semantics; `Cache-Control: no-store` | `200` `AdminReportPage` of `AdminFeedReportResponse` including resolution metadata, `overdue`/`slaDueAt`, and target hide provenance (`hiddenBy/hiddenByName/hiddenAt/hiddenReason`) | 400 · 401/403 |
| `GET /api/v1/admin/feed/assignees` | staff | - | `200` `[{userId, displayName, role}]`, active staff | 401/403 |
| `PATCH /api/v1/admin/feed/reports/{reportId}/assignment` | staff | `{assigneeId, expectedRevision}`, explicit `null` releases | `204` empty | 400 · 401/403 · 404 · `REPORT_ASSIGNMENT_CONFLICT` 409 |
| `GET /api/v1/admin/feed/reports/{reportId}/timeline` | staff | - | `200` same timeline shape, `no-store`; non-feed report id = 404 | 401/403 · 404 |
| `POST /api/v1/admin/feed/reports/{reportId}/notes` | staff | `{body}` required nonblank 2000 chars; audited `FEED_REPORT_NOTE` | `201` created note, `no-store` | 400 `VALIDATION_FAILED` · 401/403 · 404 |
| `POST /api/v1/admin/feed/reports/bulk/assign` | staff | `{reportIds[1..50], assigneeId?, release?, expectedRevision?}` | `200` per-target `ReportBulkResult`; audited `FEED_REPORT_ASSIGN` per success | 400 · 401/403 |
| `POST /api/v1/admin/feed/reports/bulk/resolve` | staff | `{reportIds[1..50], status, reason?, expectedRevision?, expectedStatus?}` - reason still required per NOTE target (missing reason is that target's validation failure) | `200` per-target `ReportBulkResult`; audited `FEED_REPORT_RESOLVE` + timeline event per success | 400 · 401/403 |
| `POST /api/v1/admin/feed/posts/{id}/hide` | staff | `{reason}` ≤500 | `204` empty | 401/403 · 404 |
| `POST /api/v1/admin/feed/posts/{id}/unhide` | staff | optional `{reason}` (≤500 chars, no NUL) | `204` empty; on actual change (hidden → visible) writes audit `FEED_POST_UNHIDE` and, for a live nonblank body, publishes a `ContentSafetyEvent` in the transaction so the after-commit listener re-enqueues that post and up to the newest 200 live nonblank comments of the restored post for a best-effort content-safety rescan; unhiding an already-visible post is a no-op (no audit, no rescan); a blank/image-only post is audited and enqueues nothing | 400 `VALIDATION_FAILED` · 401/403 · `POST_NOT_FOUND` 404 |
| `POST /api/v1/admin/feed/comments/{id}/hide` | staff | `{reason}` ≤500 | `204` empty | 401/403 · 404 |
| `POST /api/v1/admin/feed/comments/{id}/unhide` | staff | optional `{reason}` (≤500 chars, no NUL) | `204` empty; restores the comment, increments the parent post's `comment_count`, and on actual change writes audit `FEED_COMMENT_UNHIDE` plus a `ContentSafetyEvent` for a live nonblank body so the after-commit listener re-enqueues that comment for a best-effort content-safety rescan; an already-visible or author-deleted comment is a no-op (no audit, no rescan); unknown id is 404 | 400 `VALIDATION_FAILED` · 401/403 · `COMMENT_NOT_FOUND` 404 |
| `POST /api/v1/admin/feed/reports/{reportId}/note/hide` | staff | `{reason}` ≤500; persists `hidden_at/hidden_by/hidden_reason` on `account_notes` | `204` empty | 400 · 401/403 · 404 · `NOTE_CONFLICT` 409 |
| `POST /api/v1/admin/feed/reports/{reportId}/note/unhide` | staff | `{reason}` ≤500; clears note hide provenance | `204` empty | 400 · 401/403 · 404 · `NOTE_CONFLICT` 409 |
| `POST /api/v1/admin/feed/reports/{id}/resolve` | staff | `{status: REVIEWED\|DISMISSED, reason?, expectedRevision?, expectedStatus?}`, reason required for a Note report; audited `FEED_REPORT_RESOLVE` + `RESOLVED` timeline event | `204` empty | 401/403 · 404 · `VALIDATION_FAILED` 400 · `REPORT_RESOLUTION_CONFLICT` 409 |
| `POST /api/v1/admin/feed/reports/{id}/video` | staff | — | `200` `video/mp4` bytes, `no-store` private, audited `FEED_REPORT_VIDEO_VIEW` | 401/403 · `FILE_NOT_FOUND` 404 (no eligible video, or post deleted) · `RATE_LIMITED` 429 (20/min) |
| `GET /api/v1/admin/social/settings` | ADMIN | — | `200` `SocialAdminState` | 401/403 |
| `PATCH /api/v1/admin/social/settings/flags` | ADMIN | `{expectedRevision, webEnabled, videoUploadsEnabled, shortVideosVisible?}` | `200` `SocialAdminState`, revision incremented, audited `SOCIAL_FLAGS_UPDATE` | 401/403 · `SOCIAL_SETTINGS_CONFLICT` 409 · `VALIDATION_FAILED` 400 |
| `PUT /api/v1/admin/social/settings/announcement/draft` | ADMIN | `{expectedRevision, titleVi, bodyVi, titleEn, bodyEn}` — title ≤100 chars, body ≤500 chars, both languages required | `200` `SocialAdminState`, revision incremented, audited `SOCIAL_CMS_DRAFT_SAVE` | 401/403 · `SOCIAL_SETTINGS_CONFLICT` 409 · `VALIDATION_FAILED` 400 |
| `POST /api/v1/admin/social/settings/announcement/publish` | ADMIN | `{expectedRevision, sendEmail?, emailCategory?}` — `sendEmail` defaults to `true` (dispatches async bilingual email to active verified-email users after commit); `emailCategory` ∈ `IMPORTANT\|APP_UPDATE\|SECURITY` (inferred from title when omitted) | `200` `SocialAdminState`, revision incremented, audited `SOCIAL_CMS_PUBLISH` | 401/403 · `SOCIAL_SETTINGS_CONFLICT` 409 · `VALIDATION_FAILED` 400 (no saved draft or unsupported `emailCategory`) |
| `POST /api/v1/admin/social/settings/announcement/unpublish` | ADMIN | `{expectedRevision}` | `200` `SocialAdminState`, revision incremented, audited `SOCIAL_CMS_UNPUBLISH` | 401/403 · `SOCIAL_SETTINGS_CONFLICT` 409 · `VALIDATION_FAILED` 400 |
| `GET /api/v1/admin/social/settings/email-broadcasts` | ADMIN | `?limit=` (default 10, clamped 1..20) | `200` `EmailBroadcastStatus` — mail availability, auto-release flag, eligible verified-email count, last auto-emailed version, current `AppUpdateInfo`, and recent aggregate `mail_broadcast_log` rows (no PII) | 401/403 |
| `POST /api/v1/admin/social/settings/email-broadcasts/test` | ADMIN | `{category?, useDraft?}` — sends one preview email strictly to the caller's own verified email | `200` `{sent, category}`, logged `TEST_SEND`, audited `SOCIAL_EMAIL_TEST_SEND` | 401/403 · `VALIDATION_FAILED` 400 (mail unavailable, unverified admin email, missing draft/appUpdate, or unsupported category) |
| `POST /api/v1/admin/social/settings/email-broadcasts/release` | ADMIN | `{force?}` — requires step-up (`SOCIAL_SETTINGS`); dispatches async `APP_UPDATE` emails for the configured `AppUpdateInfo` | `202` `{accepted: true, versionCode, versionName, alreadyAnnounced}` or `200` `{accepted: false, ..., alreadyAnnounced: true}` when already emailed and `!force`; audited `SOCIAL_RELEASE_EMAIL_TRIGGER` | 401/403 · `STEP_UP_REQUIRED` 428 · `VALIDATION_FAILED` 400 (mail unavailable or no active app update) |
| `GET /api/v1/admin/e2ee` | ADMIN | - | `200` `{settings, overview}` - live E2EE policy (including provenance `updatedBy`, `updatedAt`, `updatedReason`) plus aggregate metadata counters including `overCapUsers` (users with more active devices than `maxActiveDevices`); live-admin `FOR SHARE` check; no private keys or message content | 401/403 |
| `PATCH /api/v1/admin/e2ee/settings` | ADMIN | `{expectedRevision, activationEnabled?, requireV2, settingsUiEnabled?, maxActiveDevices, reason}` - `settingsUiEnabled` is tri-state (`null` = inherit client default, `true` = show, `false` = hide); `activationEnabled` `null` inherits the env default; `maxActiveDevices` 1..20, `reason` ≤500 | `200` `{settings, overview}`, revision incremented, `updatedReason` persisted, one `e2ee_policy_history` row inserted, audited `E2EE_SETTINGS_UPDATE`; live-admin `FOR SHARE` check | 401/403 · `E2EE_SETTINGS_CONFLICT` 409 · `VALIDATION_FAILED` 400 |
| `GET /api/v1/admin/e2ee/policy/history` | ADMIN | `?page=&size=` - `size<=0` defaults to 25, max 100 | `200` `no-store` newest-first page of `{id, revision, actorId, actorName, actorRole, before, after, reason, createdAt}`; `before`/`after` are policy JSONB snapshots; never key material or message content | 401/403 |
| `GET /api/v1/admin/e2ee/conversations` | ADMIN | `?page=&size=&state=ENABLED\|DISABLED\|ALL&version=1\|2&q=` - `state` defaults to `ENABLED`; `DISABLED` returns chats with `e2ee_enabled=false` that still hold encrypted message history; `q` ≤100 chars matches conversation UUID text or member display name case-insensitively (LIKE-escaped); `size<=0` defaults to 25, max 100 | `200` page of encrypted conversation metadata (members, enabled flag, version, encrypted count, timestamps - no message bodies or keys) | 401/403 · `VALIDATION_FAILED` 400 |
| `GET /api/v1/admin/e2ee/conversations/{conversationId}` | ADMIN | - | `200` `no-store` safe conversation detail: `{conversationId, type, title, e2eeEnabled, e2eeVersion, memberCount, members: [{userId, displayName, activeDeviceCount, revokedDeviceCount, hasActiveDevice, allActiveSupportV2, devices: [{id, fingerprint, signingKeyFingerprint, supportsV2, createdAt, revokedAt, revokedBy, revokeReason}]}], deviceSummary, revocationSummary, encryptedMessageCount, createdAt, lastMessageAt}`; public fingerprints only, never key bytes, envelopes, ciphertext or plaintext; unknown id returns `CONVERSATION_NOT_FOUND` | 401/403 · `CONVERSATION_NOT_FOUND` 404 |
| `GET /api/v1/admin/e2ee/devices` | ADMIN | `?status=ACTIVE\|REVOKED\|ALL&supportsV2=true\|false&userId=<uuid>&deviceId=<uuid>&q=&page=&size=` - `status` defaults to `ACTIVE`; `q` ≤100 chars matches device UUID, owner UUID or owner display name case-insensitively (LIKE-escaped); `size<=0` defaults to 25, max 100 | `200` `no-store` page of global public device metadata `{id, userId, userName, fingerprint, signingKeyFingerprint, supportsV2, createdAt, revokedAt, revokedBy, revokeReason}`; active first then newest; never private keys | 401/403 · `VALIDATION_FAILED` 400 |
| `GET /api/v1/admin/e2ee/over-cap` | ADMIN | `?page=&size=&q=` - lists users whose active device count exceeds the effective `maxActiveDevices`; `q` ≤100 chars matches user UUID or display name; `size<=0` defaults to 25, max 100 | `200` `no-store` `{maxActiveDevices, items: [{userId, userName, activeDeviceCount, overBy, devices: [{id, fingerprint, signingKeyFingerprint, supportsV2, createdAt}]}], page, size, total, hasMore}`; safe identifiers/fingerprints only | 401/403 · `VALIDATION_FAILED` 400 |
| `POST /api/v1/admin/e2ee/conversations/{conversationId}/disable` | ADMIN | `{reason}` ≤500 | `204` empty; disables E2EE for future sends, posts SYSTEM line, broadcasts snapshot, keeps old ciphertext encrypted, audited `E2EE_CONVERSATION_DISABLE`; live-admin `FOR SHARE` check | 401/403 · 404 · `E2EE_UNSUPPORTED_CONVERSATION` 409 · `VALIDATION_FAILED` 400 |
| `GET /api/v1/admin/e2ee/users/{userId}/devices` | ADMIN | - | `200` list of user public E2EE device key metadata, SHA-256 fingerprints and revocation provenance (`revokedAt`, `revokedBy`, `revokeReason`; never private keys) | 401/403 · 404 |
| `POST /api/v1/admin/e2ee/devices/{deviceId}/revoke` | ADMIN | `{reason}` ≤500 (blank/NUL rejected) | `204` empty; soft-revokes device key, persists `revoked_at`/`revoked_by`/`revoke_reason` on first revoke, idempotent replay keeps original provenance, audited `E2EE_DEVICE_REVOKE`; live-admin `FOR SHARE` check | 401/403 · 404 · `VALIDATION_FAILED` 400 |
| `POST /api/v1/admin/e2ee/users/{userId}/revoke-all` | ADMIN | `{reason}` ≤500 (blank/NUL rejected) | `200` `no-store` `{userId, revokedCount, revokedDeviceIds, revokedAt}`; locks user row then revokes every active device with per-device `revoked_by`/`revoke_reason`, audited `E2EE_USER_DEVICES_REVOKE`; repeated call returns `revokedCount=0`; live-admin `FOR SHARE` check | 401/403 · `USER_NOT_FOUND` 404 · `VALIDATION_FAILED` 400 |
| `GET /api/v1/admin/bots` | ADMIN (live check) | `?q=&kind=BUILTIN\|EXTERNAL&status=ACTIVE\|DISABLED\|ADMIN_DISABLED\|DELETED&delivery=POLLING\|WEBHOOK\|ERROR&page=0&size=25` — `q` ≤64 chars matches username, bot/owner display name, owner email or exact bot UUID; `size<1` defaults to 25, max 100 | `200` `no-store` `{items, page, size, total, hasMore, summary}`; items expose safe registry metadata, owner id/name/email, real command/install counts, credential active/generation and delivery health (`mode`, `webhookEndpoint` with scheme/host/port/path only, secretConfigured, pending/in-flight counts, last success/error/retry, generation); never token hashes, webhook secrets, URL query/userinfo or message content; `summary` counts built-in/external, enabled/disabled/admin-blocked/deleted, webhook/polling, pending/in-flight updates and delivery errors | 400 `VALIDATION_FAILED` · 401/403 (`NOT_ADMIN` for non-ADMIN staff) |
| `GET /api/v1/admin/bots/{botId}` | ADMIN (live check) | - | `200` `no-store` `{bot, adminDisabledBy, adminDisabledByName, metadataVersion, commands[{command, description, usageSuffix, position}]}`; safe detail view | 401/403 · `BOT_NOT_FOUND` 404 |
| `POST /api/v1/admin/bots/{botId}/disable` | ADMIN (live check) + step-up `BOT_GOVERNANCE` | `{reason}` 1–500 chars after trim, no NUL | `200` `no-store` detail; EXTERNAL and non-deleted only; sets `enabled=false` and administrative block provenance, increments metadata/delivery generations, fences leases and marks pending READY/CLAIMED updates `DROPPED` (`ADMIN_DISABLED`); owner can no longer re-enable the bot; audited `BOT_DISABLE` (`target_type=BOT`, detail `{username, ownerId, pendingDropped}`); repeated disable is an idempotent no-op without a second audit row | 400 `VALIDATION_FAILED` (built-in/invalid reason) · 401/403 · `BOT_NOT_FOUND` 404 · `STEP_UP_REQUIRED` 428 |
| `POST /api/v1/admin/bots/{botId}/enable` | ADMIN (live check) + step-up `BOT_GOVERNANCE` | `{reason}` 1–500 chars after trim, no NUL | `200` `no-store` detail; clears the administrative block and sets `enabled=true`, increments metadata/delivery generations and fences leases; an owner-paused bot without an administrative block is returned unchanged as an idempotent no-op; audited `BOT_ENABLE` (`target_type=BOT`, detail `{username, ownerId}`) only on change | 400 `VALIDATION_FAILED` · 401/403 · `BOT_NOT_FOUND` 404 · `STEP_UP_REQUIRED` 428 |
| `POST /api/v1/admin/bots/{botId}/revoke-credentials` | ADMIN (live check) + step-up `BOT_GOVERNANCE` | `{reason}` 1–500 chars after trim, no NUL | `200` `no-store` detail; clears `token_hash`, increments credential/delivery generations, fences leases and marks pending READY/CLAIMED updates `DROPPED` (`ADMIN_CREDENTIAL_REVOKE`); bot API rejects the old token and the owner must rotate credentials to reconnect; audited `BOT_CREDENTIAL_REVOKE` (`target_type=BOT`, detail `{username, ownerId, credentialGeneration, pendingDropped}`); already-revoked credentials are an idempotent no-op without a second audit row | 400 `VALIDATION_FAILED` · 401/403 · `BOT_NOT_FOUND` 404 · `STEP_UP_REQUIRED` 428 |

| `GET /api/v1/meta/runtime` | public (no-store) | - | `200` `{releaseSha, version, builtAt}` sanitized deployment identity for ops peer probes; never hostnames, paths, env values or credentials | - |
| `GET /api/v1/mail/unsubscribe` | public (no-store) | `?token=<signed>&lang?` | `200` localized HTML confirmation form (never mutates state on GET; safe for mail link scanners); `Referrer-Policy: no-referrer` | 400 HTML (invalid/expired token) |
| `POST /api/v1/mail/unsubscribe` | public (no-store) | `token` (query or form, RFC 8058 `List-Unsubscribe=One-Click`) + `lang?` | `200` localized HTML confirmation; idempotently sets `users.email_notifications_enabled = false` (security/OTP emails remain unaffected) | 400 HTML (invalid/expired token) |
| `POST /api/v1/web-push/subscriptions` | bearer | `{ endpoint, p256dh, auth }` (HTTPS allowlisted browser push host, P-256 uncompressed key, 16-byte auth secret) | `204` upserts browser Web Push subscription and caps per-user subscriptions at 10 | 401, 400 `VALIDATION_FAILED` |
| `DELETE /api/v1/web-push/subscriptions` | bearer | `?endpoint=<url>` | `204` deletes the caller's Web Push subscription (idempotent) | 401, 400 `VALIDATION_FAILED` |
| `GET /api/v1/admin/ops/status` | staff | - | `200` `no-store` `{checkedAt, release, expectedRelease, flyway, database, appUpdate, alertPipeline, alertPipelineQueue, contentSafetyQueue{depth, dropped, scanned, signalsChanged, failures, enabled, dryRun}, peers[{name, role, url, status, runtime, tls, webReleaseVersion, appUpdate, matchesExpected, detail}], backup, driftFlags, healthy}`; bounded peer probes (Azure primary/Render backup/Vercel site) cached 30 s; `driftFlags` includes `deploy_drift`, `version_drift`, `peer_down`, `cert_expiring`, `backup_stale`, `restore_drill_missing`, `restore_drill_stale`, `alert_pipeline_disabled`, `alert_pipeline_dry_run`, `alert_queue_dropped`, `alert_queue_failures`, `content_safety_queue_dropped`, `content_safety_queue_failures`, `flyway_failed`, `database_down`; `healthy` is true only when `driftFlags` is empty | 401/403 |
| `GET /api/v1/admin/ops/alert-pipeline` | ADMIN (live) | - | `200` `no-store` effective `{enabled, dryRun, referenceOnly, revision, source, overrides{enabled, dryRun, referenceOnly}, defaults{enabled, dryRun, referenceOnly}, updatedBy, updatedAt}`; `source` is `runtime` with revision ≥ 1 when stored, else `defaults` with revision 0, null overrides and null provenance | 401/403 |
| `PUT /api/v1/admin/ops/alert-pipeline` | ADMIN (live) | `{enabled, dryRun, referenceOnly, expectedRevision, reason}` (all required; `expectedRevision >= 0`; reason 1-500 chars trimmed, no NUL) | `200` `no-store` updated settings (`source:"runtime"`, revision = `expectedRevision + 1`, updatedBy actor, updatedAt now); audited `ADMIN_OPS_ALERT_PIPELINE_UPDATE` (before/after flags, newRevision; reason audit-only); `expectedRevision=0` inserts revision 1, `>0` updates only at that revision; hot-applies immediately on the handling instance and within ~2 s elsewhere; conflicts audit an attempt (`outcome:"conflict"`) | 400 `VALIDATION_FAILED` · 401/403 · 409 `ADMIN_OPS_SETTINGS_CONFLICT` |
| `DELETE /api/v1/admin/ops/alert-pipeline` | ADMIN (live) | `{expectedRevision, reason}` (both required; `expectedRevision >= 0`; reason 1-500 chars trimmed, no NUL) | `200` `no-store` resets the stored override so every instance inherits `AdminProperties`: returns the defaults view (`source:"defaults"`, `revision:0`, overrides all null, `updatedBy`/`updatedAt` null) and resets the local hot cache immediately; a stale `expectedRevision` returns `409 ADMIN_OPS_SETTINGS_CONFLICT` with an attempt audit; when no override exists (`revision` already 0) returns the same defaults view as an idempotent no-op with no audit row; successful deletion audited `ADMIN_OPS_ALERT_PIPELINE_RESET` (before flags/revision, `afterSource:"defaults"`, `newRevision:0`) | 400 `VALIDATION_FAILED` · 401/403 · 409 `ADMIN_OPS_SETTINGS_CONFLICT` |
| `GET /api/v1/admin/ops/release-expectation` | staff | - | `200` `no-store` `{sha, version, tag, revision, source, updatedBy, updatedAt}`; no stored override derives from this instance's own release metadata (`source:"own_instance"`, `revision:0`, `tag:null`) | 401/403 |
| `PUT /api/v1/admin/ops/release-expectation` | ADMIN (live) | `{sha?, version?, tag?, expectedRevision, reason}` (`expectedRevision >= 0`; reason required 1-500 chars trimmed; at least one of `sha`/`version`/`tag` nonblank; `sha` 7-64 hex normalized lowercase; `version`/`tag` 1-64 chars of letters, digits, `. _ + -`) | `200` `no-store` updated expectation (`source:"runtime"`, revision = `expectedRevision + 1`, updatedBy actor, updatedAt now); audited `ADMIN_OPS_RELEASE_EXPECTATION_UPDATE` (before/after sha/version/tag, newRevision; reason audit-only); conflicts audit an attempt (`outcome:"conflict"`) | 400 `VALIDATION_FAILED` · 401/403 · 409 `ADMIN_OPS_SETTINGS_CONFLICT` |
| `DELETE /api/v1/admin/ops/release-expectation` | ADMIN (live) | `{expectedRevision, reason}` (both required; `expectedRevision >= 0`; reason 1-500 chars trimmed, no NUL) | `200` `no-store` resets the stored override to this instance's own release metadata: returns `{sha, version, tag, revision:0, source:"own_instance", updatedBy:null, updatedAt:null}`; stale `expectedRevision` returns `409 ADMIN_OPS_SETTINGS_CONFLICT` with an attempt audit; absent override (`revision` already 0) is an idempotent no-op returning the same view with no audit row; successful deletion audited `ADMIN_OPS_RELEASE_EXPECTATION_RESET` (before sha/version/tag/revision, `afterSource:"own_instance"`, `newRevision:0`) | 400 `VALIDATION_FAILED` · 401/403 · 409 `ADMIN_OPS_SETTINGS_CONFLICT` |
| `POST /api/v1/admin/step-up` | staff | `{purpose: ROLE_CHANGE\|USER_SUSPEND\|E2EE_ADMIN\|SOCIAL_SETTINGS\|CONTENT_REVEAL\|BOT_GOVERNANCE, password, totpCode?, recoveryCode?}` | `200` `{token, expiresAt, purpose, mfaRequired}`; opaque single-use token TTL 5m bound to actor/purpose/token version/session; sent as `X-Admin-Step-Up`; audited `STEP_UP_ISSUED`; durable 60/5m issue budget | 400 `VALIDATION_FAILED`/`MFA_CODE_INVALID`/`WRONG_PASSWORD`  401/403/428 `STEP_UP_REQUIRED`  429 |
| `GET /api/v1/admin/mfa/status` | staff | - | `200` `{enrolled, confirmed, recoveryCodesRemaining, passkeyCount}` | 401/403 |
| `POST /api/v1/admin/mfa/status` | staff | - | `200` same status shape (alias) | 401/403 |
| `POST /api/v1/admin/mfa/totp/setup` | staff | - | `200` `no-store` `{secret, otpauthUri}`; pending TOTP credential (secret encrypted at rest) | 401/403  409 `MFA_ALREADY_ENABLED` |
| `POST /api/v1/admin/mfa/totp/confirm` | staff | `{code}` | `200` `{recoveryCodes:[10]}` shown once; confirmation audited | 400 `MFA_CODE_INVALID`  401/403  409 |
| `POST /api/v1/admin/mfa/totp/disable` | staff | `{password, totpCode?\|recoveryCode?}` | `204` empty; requires current password plus valid TOTP or recovery code; audited | 400 `VALIDATION_FAILED`/`MFA_CODE_INVALID`/`WRONG_PASSWORD`  401/403 |
| `POST /api/v1/admin/users/bulk` | ADMIN/MODERATOR (role rules per target) | `{action: SUSPEND\|UNSUSPEND\|WARN\|REVOKE_SESSIONS, userIds[1..50], reason?, category?, message?}` (`reason` 1-500 chars required for `SUSPEND`/`WARN`, optional max 500 for others; `category` `ACCOUNT\|MESSAGE` default `ACCOUNT` and optional `message` 1-500 chars after trim apply only to `WARN` and are rejected with `400 VALIDATION_FAILED` for other actions) | `200` `{bulkId, action, total, succeeded, failed, results[{userId, success, code, message, noticeId?}]}` (`noticeId` on successful `WARN`); per-target audit rows share `bulkId` (WARN detail adds `noticeId` and `category`); an ADMIN `SUSPEND` batch containing any non-deleted staff target requires `X-Admin-Step-Up` purpose `USER_SUSPEND`; 10/min per actor (durable) | 400 `VALIDATION_FAILED` · 401/403 · 428 `STEP_UP_REQUIRED` · 429 `RATE_LIMITED` |
| `GET /api/v1/admin/users/{userId}/deletion-status` | ADMIN | `?purpose?` | `200` `no-store` deletion verification checks (deleted flag, profile scrub, residual row counts); audited | 400  401/403  404 |
| `POST /api/v1/admin/users/{userId}/data-export` | ADMIN | `{reason, purpose?}` | `200` `no-store` safe data-subject bundle (profile, counts, notices, feed/conversation metadata; excludes message bodies, E2EE secrets, auth credentials, push tokens); audited | 400  401/403  404  429 |
| `POST /api/v1/admin/notifications/test-push` | ADMIN | `{userId, title<=80, body<=200, reason}` | `200` `{historyId, status, deviceCount, acceptedCount, createdAt}`; sends test FCM only; history row + audit; durable 5/min actor / 3/min target | 400  401/403  404  429 |
| `GET /api/v1/admin/notifications/history` | ADMIN | `?userId=&status=&limit=` | `200` `no-store` list of broadcast/test-push history rows (tokens never stored) | 401/403 |
| `GET /api/v1/admin/retention/preview` | ADMIN (live) | `?purpose?` (optional 1-200 chars after trim, no NUL) | `200` `no-store` read-only `{generatedAt, readOnly, note, totalEligible, jobs[{job, table, enabled, eligibleRows, error}]}` using existing retention predicates; audited `RETENTION_PREVIEW` (`target_type=RETENTION`, detail `{totalEligible, jobs}`); 30/min per actor (durable) | 400 `VALIDATION_FAILED` · 401/403 · 429 `RATE_LIMITED` (`details.retryAfterSeconds`) |
| `GET /api/v1/admin/retention/status` | ADMIN (live) | `?purpose?` (optional 1-200 chars after trim, no NUL) | `200` `no-store` read-only `{generatedAt, enabled, dryRun, batchSize, intervalMs, statementTimeoutMs, transactionTimeoutSeconds, totalJobs, enabledJobs, metricsScope, jobs[{job, table, enabled, parameters, runs, dryRuns, failures, rowsDeleted, rowsObserved, filesDeleted, errors}]}`; configuration plus per-job counters since this process started (never cluster-wide; `metricsScope` states the caveat and that run counters include `RETENTION_PREVIEW` dry-run observations; counters are not reset per read); never runs a job predicate or deletes rows; audited `RETENTION_STATUS_VIEW` (`target_type=RETENTION`, `reason=purpose`, detail `{enabled, dryRun, enabledJobs, totalJobs}`); 60/min per actor (durable) | 400 `VALIDATION_FAILED` · 401/403 · 429 `RATE_LIMITED` (`details.retryAfterSeconds`) |
| `GET /api/v1/admin/alerts/assignees` | staff | - | `200` `[{userId, displayName, role}]`, active ADMIN/MODERATOR staff | 401/403 |
| `PATCH /api/v1/admin/alerts/{alertId}/assignment` | ADMIN/MODERATOR | `{assigneeId?: uuid\|null, expectedRevision, reason?}` | `204` empty; optimistic revision guard, assign/unassign, audited `ALERT_ASSIGN` | 400  401/403  404  409 `REPORT_ASSIGNMENT_CONFLICT` |
| `GET /api/v1/admin/moderation/queue` | staff | `?source=&sources=&status=&assignee=ME\|UNASSIGNED\|<uuid>&from=&to=&overdue=&slaHours=24&page=&size=` | `200` `no-store` unified page over `SAFETY_REPORT`, `FEED_REPORT`, `ALERT`, `CONTENT_SAFETY` with metadata-only summaries, deep-link ids, assignee, overdue | 400  401/403 |
| `GET /api/v1/admin/safety-signals` | ADMIN | `?category=&from=&to=&page=&size=` — `category` optional `AlertCategory` (case-insensitive); `from`/`to` optional ISO-8601 instants bounding `createdAt` inclusively; `page` default 0 (negative clamps to 0); `size` default 25 (`size<1` defaults to 25, max 100) | `200` `no-store` `{items[{reference, category, createdAt, expiresAt}], page, size, total, hasMore}`; newest-first (created_at DESC, reference DESC) reference-only active message safety signals from the last 7 days matching the current message edit and eligible message (non-deleted, not suppressed, unencrypted, TEXT, non-expired, non-E2EE conversation, no sender AI opt-out); never returns message id, sender, conversation id or content; `expiresAt` is `createdAt + 7 days`; not audited | 400 `VALIDATION_FAILED` (unknown category or malformed timestamp) · 401 · 403 (`FORBIDDEN` non-staff, `NOT_ADMIN` MODERATOR/AUDITOR/SUPPORT) |
| `POST /api/v1/admin/content-safety/rescan` | ADMIN/MODERATOR (live role re-check) | `{targetType: POST\|COMMENT\|MESSAGE, targetId, reason}` (reason 1-500 chars trimmed, no NUL; `NOTE` and unknown types rejected) | `202` `{status:"ACCEPTED", targetType, targetId}`; queues the existing bounded rescan pipeline (`POST`/`COMMENT` → `ContentSafetyScanQueue`; `MESSAGE` → `AlertScanQueue` with rescan); durable quota 30/min per actor; audited `CONTENT_SAFETY_RESCAN` (`target_type` = target type, `target_id`, reason, detail `{targetType}`) | 400 `VALIDATION_FAILED` (bad/unsupported type, invalid reason, ineligible hidden/deleted/blank/E2EE/opted-out target, or `nexachat.admin.alerts.enabled=false`) · 401 · 403 (`NOT_ADMIN` AUDITOR/SUPPORT or stale staff role; `FORBIDDEN` ordinary user or suspended actor) · 404 `POST_NOT_FOUND`/`COMMENT_NOT_FOUND`/`MESSAGE_NOT_FOUND` · 429 `RATE_LIMITED` (durable quota with `retryAfterSeconds`, or busy queue without it) |
| `GET /api/v1/admin/audit` | staff + required `purpose` | `?purpose=&actorId=&action=&targetType=&targetId=&ip=&from=&to=&cursor=&afterId=&page=&size=`; `purpose` 1..200 nonblank; keyset `cursor`/`afterId` or offset fallback; rate limited 60/min durable | `200` `no-store` `{items, page, size, total, hasMore, nextCursor, nextAfterId}`; each entry includes actorName/ip; throttled `AUDIT_READ` row per actor/purpose/filter/minute | 400 `VALIDATION_FAILED`  401/403  429 |
| `GET /api/v1/admin/audit/export` | ADMIN (live DB role check) + required `purpose` | same filters as audit list + required `purpose` | `200` CSV (`text/csv; charset=utf-8`, `no-store`, newest-first max 5000 rows, RFC 4180 + formula neutralization); audited `AUDIT_EXPORT`; 10/min durable | 400  401/403  429 |
| `POST /api/v1/admin/audit/exports` | ADMIN (live DB role check) | `{purpose, actorId?, action?, targetType?, targetId?, ip?, from?, to?, maxRows?}` | `202` `Location: /api/v1/admin/audit/exports/{id}` async export job (`maxRows<=100000`, 64 MiB cap, 24h expiry); audited | 400  401/403  409 `CONFLICT`?  429 |
| `GET /api/v1/admin/audit/exports` | ADMIN | - | `200` `no-store` own recent export jobs with progress/status/rowCount/expiry/error | 401/403 |
| `GET /api/v1/admin/audit/exports/{exportId}` | ADMIN | - | `200` `no-store` own job status | 401/403  404 |
| `GET /api/v1/admin/audit/exports/{exportId}/download` | ADMIN | - | `200` `text/csv` `no-store` ready export content; audited `AUDIT_EXPORT_DOWNLOAD` | 401/403  404  409 job not ready/expired  429 |
| `GET /api/v1/admin/audit/views` | staff | - | `200` `no-store` own saved audit views | 401/403 |
| `POST /api/v1/admin/audit/views` | staff | `{name<=100, filters}` | `201` created view; duplicate name 409 `CONFLICT`; audited | 400  401/403  409 |
| `PUT /api/v1/admin/audit/views/{viewId}` | staff | `{name, filters}` | `200` updated own view; audited | 400  401/403  404  409 |
| `DELETE /api/v1/admin/audit/views/{viewId}` | staff | - | `204` deleted own view; audited | 401/403  404 |
| `GET /api/v1/admin/audit/governance` | staff | - | `200` retention/archive policy `{retentionDays, archiveEnabled, archiveAfterDays, revision, updatedBy, updatedAt}` | 401/403 |
| `PUT /api/v1/admin/audit/governance` | ADMIN | `{retentionDays, archiveEnabled, archiveAfterDays, expectedRevision, reason}` | `200` updated policy with optimistic revision; audited | 400  401/403  409 `CONFLICT` |
| `POST /api/v1/admin/audit/archive/preview` | ADMIN | `{reason}` | `200` archive preview counts/min-max ids/cutoff; audited; read-only | 400  401/403  409 archive disabled |
| `POST /api/v1/admin/audit/archive` | ADMIN | `{reason, maxRows?}` | `200` attested JSONL archive batch `{batchId, rowCount, fromId, toId, manifestHash, createdAt, note}`; source audit rows remain immutable/never deleted by app; audited | 400  401/403  409 archive disabled |
| `GET /api/v1/admin/audit/archive/batches` | staff | `?limit=` | `200` archive batch metadata list | 401/403 |
| `GET /api/v1/admin/audit/chain/verify` | ADMIN | `?fromId=&toId=&purpose` | `200` `{valid, checked, fromId, toId, breakId, reason}` hash-chain verification | 400  401/403 |

### Bot governance (V101)

`GET /api/v1/admin/bots` and `GET /api/v1/admin/bots/{botId}` are ADMIN-only
oversight views over the V100 bot registry. They report real command, install and
delivery counters and reduce webhook URLs to scheme/host/port/path so query
tokens, fragments and userinfo never leave the server. Mutations
(`POST /api/v1/admin/bots/{botId}/disable|enable|revoke-credentials`) require a
single-use step-up token for purpose `BOT_GOVERNANCE`, re-check the live ADMIN
role under lock in canonical users-then-bot order, and write the audit row in
the same transaction. An administrative disable is stored separately from the
owner's enabled switch: `PATCH /api/v1/bots/me/{id}` with `enabled=true` answers
`403 BOT_UNAVAILABLE` until an ADMIN enables the bot again. Both disable and
credential revocation fence delivery leases first and then settle every pending
`READY`/`CLAIMED` update as `DROPPED`, so no queued update survives the action.
Revoking credentials keeps the owner record; the owner can recover only through
an explicit token rotation.

### Staff MFA, step-up and passkeys (V90/V94)

Self-service staff MFA, passkey (WebAuthn) management and step-up token
issuance are available to every active staff role (`ADMIN`, `MODERATOR`,
`AUDITOR`, `SUPPORT`) and return `Cache-Control: no-store`. Passwords, TOTP
secrets, recovery codes, challenges, public keys and step-up tokens are never
written to audit rows or logs. Binary WebAuthn fields in requests/responses use
canonical **base64url without padding** (input decoder also tolerates optional
trailing `=`).

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /api/v1/admin/mfa/status` | staff | — | `200` `{enrolled, confirmed, recoveryCodesRemaining, passkeyCount}` (`enrolled`/`confirmed` describe TOTP; `passkeyCount` counts active passkeys) | 401/403 |
| `POST /api/v1/admin/mfa/status` | staff | — | same as `GET` (clients avoiding cached GETs) | 401/403 |
| `POST /api/v1/admin/mfa/totp/setup` | staff | `{}` | `200` `{secret, otpauthUri}`; refused with `409 MFA_ALREADY_ENABLED` once confirmed | 401/403 · `MFA_ALREADY_ENABLED` 409 |
| `POST /api/v1/admin/mfa/totp/confirm` | staff | `{code}` | `200` `{recoveryCodes[10]}`; audited `MFA_TOTP_CONFIRM` | 400 `MFA_CODE_INVALID` · 401/403 · `MFA_ALREADY_ENABLED` 409 · `MFA_NOT_ENROLLED` 409 · `RATE_LIMITED` 429 |
| `POST /api/v1/admin/mfa/totp/disable` | staff | `{password, totpCode?, recoveryCode?}` | `204`; deletes TOTP/recovery rows and outstanding step-up tokens; audited `MFA_TOTP_DISABLE` | 400 `MFA_CODE_INVALID` · 401 `WRONG_PASSWORD` · 401/403 · `MFA_NOT_ENROLLED` 409 · `PASSWORD_REQUIRED` 409 · `RATE_LIMITED` 429 |
| `POST /api/v1/admin/mfa/passkeys/registration/options` | staff | no body required (body ignored) | `200` WebAuthn `PublicKeyCredentialCreationOptions`: `{challenge, rp:{id,name}, user:{id,name,displayName}, pubKeyCredParams:[{type:"public-key",alg:-7},{type:"public-key",alg:-257}], timeout, attestation:"none", authenticatorSelection:{residentKey:"preferred",userVerification:"required"}, excludeCredentials:[{type:"public-key",id,transports?}]}`; `user.id` is base64url of the 16-byte user UUID, `rp.id` is `nexachat.admin.passkey.rp-id` (or the first allowed admin origin host / `nexachat.io.vn`), `challenge` is 43-char base64url bound to actor + session (`REGISTER`, 5-minute TTL) | 401/403 · `RATE_LIMITED` 429 |
| `POST /api/v1/admin/mfa/passkeys/registration/verify` | staff | `{label?, credential:{id, rawId, type:"public-key", response:{clientDataJSON, attestationObject, transports?}}}` — `label` stripped, ≤100 chars, NUL rejected; `transports` subset of `usb,nfc,ble,hybrid,internal`; `id`/`rawId` must decode to the same credential id | `200` `{id, credentialId, label, transports, createdAt, lastUsedAt, signCount, aaguid}`; verifies `webauthn.create`, challenge (atomically consumed), allowed admin origin, `fmt="none"` with empty `attStmt`, RP ID hash, UP+UV+AT flags, credential id and ES256/RS256 COSE key; audits `MFA_PASSKEY_REGISTERED` (row id, transports, algorithm, `reactivated`; no key/challenge bytes) | 400 `VALIDATION_FAILED` (any verification failure; audited as `MFA_PASSKEY_REGISTER` with `detail.outcome`) · 401/403 · `CONFLICT` 409 (credential already active) · `RATE_LIMITED` 429 |
| `GET /api/v1/admin/mfa/passkeys` | staff | — | `200` `{items:[{id, credentialId, label, transports, createdAt, lastUsedAt, signCount, aaguid}]}` active passkeys of the caller, safe metadata only | 401/403 |
| `DELETE /api/v1/admin/mfa/passkeys/{id}` | staff | `{password}` | `204`; soft-revokes the caller's active passkey (`revoked_at`, `revoked_by`), audited `MFA_PASSKEY_REVOKED` with `{passkeyId}`; a later fresh registration ceremony for the same credential id owned by the same actor re-activates the row | 400 `VALIDATION_FAILED` · 401 `WRONG_PASSWORD` · 401/403 · `NOT_FOUND` 404 (unknown id or another actor's passkey) · `PASSWORD_REQUIRED` 409 · `RATE_LIMITED` 429 |
| `POST /api/v1/admin/step-up` | staff | `{purpose, password, totpCode?, recoveryCode?}` — `purpose` one of `ROLE_CHANGE`, `USER_SUSPEND`, `E2EE_ADMIN`, `SOCIAL_SETTINGS`, `CONTENT_REVEAL` | `200` `{token, expiresAt, purpose, mfaRequired, method:"password"}`; when TOTP is confirmed a TOTP or recovery code is required; 5-minute single-use token stored as SHA-256 hash bound to actor + purpose + access-token version + session (`jti`/`iat`); audited `STEP_UP_ISSUED` | 400 `MFA_CODE_INVALID` · 400 `VALIDATION_FAILED` · 401 `WRONG_PASSWORD` · 401/403 · `PASSWORD_REQUIRED` 409 · `STEP_UP_REQUIRED` 428 · `RATE_LIMITED` 429 |
| `POST /api/v1/admin/step-up/passkey/options` | staff | `{purpose}` | `200` WebAuthn `PublicKeyCredentialRequestOptions`: `{challenge, rpId, timeout, userVerification:"required", allowCredentials:[{type:"public-key",id,transports?}]}`; challenge bound to actor + purpose + session (`STEP_UP`, 5-minute TTL) | 400 `VALIDATION_FAILED` · 401/403 · `MFA_NOT_ENROLLED` 409 (no active passkey; audited `STEP_UP_FAILED` reason `passkey-not-enrolled`) · `STEP_UP_REQUIRED` 428 · `RATE_LIMITED` 429 |
| `POST /api/v1/admin/step-up/passkey/verify` | staff | `{purpose, credential:{id, rawId, type:"public-key", response:{clientDataJSON, authenticatorData, signature, userHandle?}}}` | `200` same `StepUpResponse` as the password path with `method:"passkey"`, `mfaRequired:true`; verifies `webauthn.get`, atomically consumed actor+purpose+session challenge, allowed origin, RP ID hash, UP+UV flags, ES256 (DER or raw 64-byte `r\|\|s`) / RS256 signature, optional `userHandle` = base64url user UUID, and signature-counter advancement; updates `sign_count`/`last_used_at`; audits `STEP_UP_ISSUED` and failures `STEP_UP_FAILED` | 400 `MFA_CODE_INVALID` (assertion/challenge/origin/flags/signature/counter/unknown credential) · 400 `VALIDATION_FAILED` · 401/403 · `STEP_UP_REQUIRED` 428 · `RATE_LIMITED` 429 |

Passkey step-up is an alternative fresh-authentication path: the caller already
holds an authenticated short-lived staff JWT and proves possession of an
enrolled authenticator with user verification (biometric/PIN), so no password
is required on that path. The password path is unchanged: TOTP-confirmed staff
still need a TOTP or recovery code there, while staff with only a passkey (no
confirmed TOTP) may use either the passkey path or the password-only path. The
`X-Admin-Step-Up` token from either path is interchangeable and single-use.
Step-up tokens are consumed on redemption. Endpoints validate request syntax
and cheap, non-sensitive preconditions (missing target, stale
`expectedRevision`, missing draft or unsupported `emailCategory`, self and
last-admin guards) before redeeming `X-Admin-Step-Up`, so those refusals do not
consume the token. Content-disclosure guards (E2EE, sender opt-out,
reference-only mode, message eligibility, reveal rate budget) run after
redemption and intentionally leave the token consumed, so a refused reveal
probe cannot be replayed against another target.
Registration/revocation operations use the durable `admin:passkey:<actor>`
budget (30 per 5 minutes); step-up options/verify share the existing
`admin:step-up:<actor>` budget (60 per 5 minutes).

Message monitoring is a separate ADMIN investigation tool. The list and reveal require
`FRAUD`, `IMPERSONATION`, `HARASSMENT` or `SECURITY`. Both use `Cache-Control: no-store`.
The list returns `items` with `id, seq, conversationId, conversationType, type, createdAt, editedAt, state`.
States are `AVAILABLE`, `REMOVED`, `ENCRYPTED`, `EXPIRED` and `PROTECTED`.
A reveal takes a nonblank reason of at most 500 characters and rechecks the sender and eligibility.
See [monitoring controls](admin-console.md#account-message-monitoring).

Both login audit queries require an active ADMIN and record the purpose of access.
Choose `FRAUD`, `IMPERSONATION`, `HARASSMENT` or `SECURITY`, specify 1–30 days
and use zero-based pages (0–10000, 10 items each). Responses use `Cache-Control: no-store`.
The comparison accepts an event ID from the selected user's history. An unavailable
event, missing IP or event outside the window returns an empty page. A shared IP
alone does not establish abuse.

`SocialAdminState` =
`{revision, webEnabled, videoUploadsEnabled, shortVideosVisible, draft, published, publishedAt}`;
`draft` and `published` are either `null` or
`{titleVi, bodyVi, titleEn, bodyEn}`. Unlike the moderator-shared feed
moderation routes, every social settings route — including the read — requires
`ADMIN`. A stale `expectedRevision` returns `409 SOCIAL_SETTINGS_CONFLICT`
without overwriting state, publishing content, or writing a success audit row;
the successful mutation and its audit write commit or roll back together.
Omitting `shortVideosVisible` preserves the existing value.

The alert page includes `safetySignals` and `contentSignals` alongside the
historical `items`. Only ADMIN receives either list; MODERATOR receives empty
arrays. Each `safetySignals` entry is exactly `{category, reference}` with an
opaque message UUID that cannot be used as an alert ID. The latest eligible
message signals are independent of the legacy page and filters. Detection runs
asynchronously on a bounded queue and may drop work under load.

`contentSignals` covers plaintext public feed posts and comments scanned after
commit on create/edit through a bounded best-effort queue (`ContentSafetyScanQueue`,
drop-and-count backpressure; respects `nexachat.admin.alerts.enabled` and
`dry-run`). A qualifying non-generic HIGH/CRITICAL rule or a high local RAG
warning produces one category; otherwise no signal is stored. Each entry is
`{reference, category, createdAt, sourceType, sourceId, userId, userName,
snippet}` for the latest 50 signals from the past 7 days whose source
`POST`/`COMMENT` row still exists and is not deleted or hidden;
`snippet` is a whitespace-collapsed ≤140-character slice of that public body.
`content_safety_signals` stores no content, and author delete/staff hide removes
the signal (hidden/deleted sources are also excluded by the read predicate).
Staff unhide that actually restores a live nonblank post or comment publishes
a `ContentSafetyEvent` inside the transaction, so the after-commit listener
re-enqueues that source for a best-effort rescan (the signal removed at hide
time can be recreated; a no-op or blank/image-only unhide emits nothing; a
restored live post also re-enqueues up to its newest 200 live nonblank
comments, skipping hidden, deleted, and blank comments).
`POST /api/v1/admin/content-safety/rescan` lets `ADMIN`/`MODERATOR` manually
queue a rescan for an eligible `POST`, `COMMENT` or `MESSAGE` (durable 30/min
per-actor quota, audited `CONTENT_SAFETY_RESCAN`).
Message `safetySignals` keep the exact two-field contract above and are also
readable by `ADMIN` through the paged, filterable, reference-only
`GET /api/v1/admin/safety-signals` route.

[Reference-only mode](admin-console.md#private-safety-signals) is the default.
It disables message content reveal and leaves historical triage records intact.

### User activity history

`GET /api/v1/admin/users/{userId}/activity` is ADMIN-only and re-checks the live
admin role and token validity on every read (same fresh-authority gate as
message monitoring). The target account must exist in `users` (soft-deleted
accounts are readable; missing returns `USER_NOT_FOUND`). `purpose` is required
(`FRAUD`, `IMPERSONATION`, `HARASSMENT` or `SECURITY`) and `kind` optionally
filters `ALL`, `POST`, `COMMENT`, `MESSAGE`, `FRIEND_REQUEST`, `REPORT` or
`SAFETY_SIGNAL`. Response is `{items, page, size, total}` with
`Cache-Control: no-store`; `items` is newest-first by `createdAt` then
`kind`/`id`.

Every item is `{id, kind, createdAt, state, text, meta}`:

| Kind | id / createdAt | state | text / meta |
|---|---|---|---|
| `POST` | post id / `public_posts.created_at` | `DELETED`, `HIDDEN` or `VISIBLE` | whitespace-collapsed ≤140-char body or null; `{postId, audience, commentCount, hasImage}` |
| `COMMENT` | comment id / `public_comments.created_at` | `DELETED`, `HIDDEN` or `VISIBLE` | whitespace-collapsed ≤140-char body or null; `{commentId, postId}` |
| `MESSAGE` | message id / `messages.created_at` | `REMOVED`, `EXPIRED`, `ENCRYPTED`, `PROTECTED` or `AVAILABLE` (same state rule as message monitoring) | `text` is always null (never message bodies or ciphertext); `{messageId, conversationId, conversationType, type, seq, editedAt}`. Encrypted/E2EE rows appear as `ENCRYPTED` so metadata is visible without content. `SYSTEM` rows are excluded. |
| `FRIEND_REQUEST` | peer user id / `friend_requests.created_at` | `ACCEPTED` when reciprocal contacts exist, else `PENDING` while open, else `CLOSED` | `text` null; `{peerId, peerName, direction: SENT\|RECEIVED, status}` (`peerName` is `Deleted account` for a deleted peer) |
| `REPORT` | report id / `reports.created_at` | report status (`OPEN`, `REVIEWED`, `DISMISSED`) | reporter `details` snippet or null; `{reportId, targetType, targetId, reason, direction: FILED\|AGAINST}` for reports filed by the user or targeting them as `USER` |
| `SAFETY_SIGNAL` (message) | signal reference / `safety_signals.created_at` | `ACTIVE` when younger than 7 days and matching the message's current edit, else `STALE` | `text` null; `{reference, category, sourceType: MESSAGE, sourceId, conversationId}` |
| `SAFETY_SIGNAL` (content) | signal reference / `content_safety_signals.created_at` | `ACTIVE` when the public source is visible, else `HIDDEN`, `DELETED` or `STALE` | public source ≤140-char snippet or null; `{reference, category, sourceType: POST\|COMMENT, sourceId, snippet}` |

Reads are limited to 30/minute per actor. Every successful read appends one
`admin_audit_log` row: `action=USER_ACTIVITY_VIEW`, `target_type=USER`,
`target_id={userId}`, `reason={purpose}`, detail `{page, kind}` (no content
snippets or message bodies). Denied or invalid requests are not audited.

In `admin_audit_log`, `target_id` carries the
audited subject — a single id for row-scoped actions, the comma-joined alert
id list for `ALERT_BULK_DISMISS`.

Users see moderation notices at `GET /api/v1/users/me/notices` (Bearer, `200`
JSON array of the newest 100 notices `{id, kind, body, alertId, createdAt,
readAt, category, custom}`) and acknowledge with `POST
/api/v1/users/me/notices/{noticeId}/read` (Bearer, `204`, idempotent for an
already-read own notice; unknown/foreign id `404 NOTICE_NOT_FOUND`).

Notice bodies are rendered at read time (V96): `category` is `LEGACY`,
`ACCOUNT` or `MESSAGE`. Structured rows (`ACCOUNT`/`MESSAGE`) use neutral
Vietnamese or English templates unless an operator-authored `user_message`
exists (`custom:true`), in which case that message is returned verbatim; these
V96 warnings keep the internal audit `reason` out of the notice body. Legacy
rows (`LEGACY`, `custom:false`) return their stored body unchanged; V96
classifies all pre-existing notices as `LEGACY` without backfill or redaction,
so legacy warning bodies may still contain the historical audit-reason text.
Language precedence is an explicit `?lang=en|vi` query parameter (invalid value → `400
VALIDATION_FAILED`), then the request's `Accept-Language` header (first
supported `en`/`vi` tag with quality > 0), then the caller's
`translate_target_lang` preference, then English; only `en` and `vi` templates
exist, so other languages fall through to English. Staff reads at `GET
/api/v1/admin/users/{userId}/notices` accept the same `?lang=` parameter and
otherwise use the target account's preference; both endpoints return the same
`category`/`custom` fields.

## Internal app-update webhook - `/api/v1/internal/app-update/publish`

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `POST /api/v1/internal/app-update/publish` | HMAC-SHA256 webhook (`X-NexaChat-Timestamp` + `X-NexaChat-Signature: sha256=...`, no Bearer) | JSON release metadata `{latestVersionCode, latestVersionName, minSupportedVersionCode?, releasedAt?, gracePeriodDays?, apkUrl, sha256, releaseNotes?}` | `200` `{accepted, updated, latestVersionCode, latestVersionName, fcmTriggered, emailTriggered}`; persists live metadata, then asynchronously triggers FCM and email announcements | `400 VALIDATION_FAILED`/`INVALID_PAYLOAD` · `401 INVALID_TIMESTAMP`/`INVALID_SIGNATURE` · `409` rejected version/URL/sha (body `accepted:false`, `reason`) · `503 WEBHOOK_NOT_CONFIGURED` when no secret is configured |

## Streaks - `/api/v1/streaks` and `/api/v1/conversations/{id}/streak`

A streak counts consecutive days a DIRECT pair both sent at least one message,
or the days an individual user opened the app and sent something. Day
boundaries are measured in the server's streak zone
(`nexachat.streaks.zone`, default `UTC`) — not per user, since there is no
per-user time zone. One automatic grace day ("freeze") per rolling week keeps a
chain alive when a single day is missed. `nexachat.streaks.enabled=false`
stops recording progress; reads still return the last stored state.

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /api/v1/streaks/me` | Bearer | — | `200` `StreakSummaryResponse` — the caller's app-wide check-in streak | `UNAUTHORIZED` 401 |
| `POST /api/v1/streaks/check-in` | Bearer | — | `200` `StreakSummaryResponse` — records today's app open | `UNAUTHORIZED` 401 |
| `GET /api/v1/conversations/{conversationId}/streak` | Bearer member of the DIRECT chat | — | `200` `StreakResponse` | `UNAUTHORIZED` 401 · `NOT_MEMBER` 403 · `CONVERSATION_NOT_FOUND` 404 |

`StreakResponse` = `{count, bestCount, startedOn, lastDay, day, atRisk, freezeAvailable, milestone, mySentToday?, peerSentToday?, openedToday?, sentToday?}`.
`mySentToday`/`peerSentToday` appear only on a conversation streak;
`openedToday`/`sentToday` only on the user check-in streak (`StreakSummaryResponse`).
`atRisk` is true while the streak is alive but today's exchange is not complete
yet — the same flag the inbox exposes per entry as `streakAtRisk`.

`nexachat.streaks.reminders-enabled` (default `true`) runs `StreakReminderJob`,
which sends a `STREAK_REMINDER` push once per day at
`nexachat.streaks.reminder-hour` (default `20`, in the streak zone) to accounts
whose live chain is at least `nexachat.streaks.reminder-min-count` (default `3`)
and who opted in via the `streakReminders` user setting. See
[`docs/architecture/streaks.md`](streaks.md).

## Public feed — `/api/v1/feed`

A plaintext public feed (not E2EE, visible to every authenticated account — this
is by design): posts with optional images, comments, and per-user emoji
reactions. Authors may delete their own posts/comments (soft delete); staff
hide/unhide content from the admin console (see [Admin feed
moderation](#admin-feed-moderation--apiv1adminfeed)). All listing endpoints
keyset-paginate newest first.

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /api/v1/feed/posts` | Bearer | `?limit=` `?cursor=` `?authorId=` `?q=` (trimmed, ≤64 chars, no NUL) `?media=SHORT_VIDEO` `?following=true` | `200` `PostPageResponse` `{items, nextCursor}` | `UNAUTHORIZED` 401 · `VALIDATION_FAILED` 400 (bad cursor, `q` >64 chars, or `q` containing NUL) |
| `POST /api/v1/feed/posts` | Bearer | `{body?, imageId?, imageIds?, videoId?, clientPostId}` — `clientPostId` required; `body` required unless an image is set (≤1000 chars); `imageIds` accepts ≤10 images after order-preserving de-duplication; the legacy single-image alias `imageId` may accompany `imageIds` only when it equals the first element (a conflict is `400 VALIDATION_FAILED`) and may be sent alone; a `videoId` post requires a non-blank caption and cannot carry images | `201` `PostResponse` created; `200` `PostResponse` on a `clientPostId` replay (returns the stored row) | `VALIDATION_FAILED` 400 · `POST_NOT_FOUND` 404 (replayed deleted/hidden post) · `RATE_LIMITED` 429 (3/min, 30/day) |
| `POST /api/v1/feed/posts/restricted` | Bearer | Same post fields with explicit `audience` of `FRIENDS` or `ONLY_ME`. Never fall back to public POST. | `201` or `200` on matching replay, `PostResponse` with audience | `VALIDATION_FAILED` · `SOCIAL_FEATURE_DISABLED` · 429 |
| `GET /api/v1/feed/posts/{postId}` | Bearer | — | `200` `PostResponse` | `POST_NOT_FOUND` 404 |
| `PATCH /api/v1/feed/posts/{postId}` | Bearer author | `{body}` — non-blank, ≤1000 chars | `200` `PostResponse` (with `editedAt`) | `POST_NOT_FOUND` 404 · `FORBIDDEN` 403 · `VALIDATION_FAILED` 400 · `RATE_LIMITED` 429 (30/min shared edit bucket) |
| `DELETE /api/v1/feed/posts/{postId}` | Bearer author | — | `204` empty | `POST_NOT_FOUND` 404 · `FORBIDDEN` 403 |
| `GET /api/v1/feed/authors/{authorId}` | Bearer | — | `200` `AuthorProfileResponse` `{userId, displayName, avatarUrl, bio, postCount, followerCount, followingCount, following, followedBy, friendshipStatus, coverUrl}` | `USER_NOT_FOUND` 404 (missing, deleted, or blocked in either direction) |
| `PUT /api/v1/feed/authors/{authorId}/follow` | Bearer | — | `200` `FollowStatusResponse` `{following, followerCount, followingCount}` (idempotent; a new follow records `USER_FOLLOWED` subject to the 10-minute per-pair notification cooldown described under [Activity Center](#activity-center--link-previews)) | `VALIDATION_FAILED` 400 (self-follow) · `USER_NOT_FOUND` 404 · `RATE_LIMITED` 429 (60/min) |
| `DELETE /api/v1/feed/authors/{authorId}/follow` | Bearer | — | `200` `FollowStatusResponse` `{following, followerCount, followingCount}` (idempotent) | `VALIDATION_FAILED` 400 (self-unfollow) · `USER_NOT_FOUND` 404 · `RATE_LIMITED` 429 (60/min) |
| `GET /api/v1/feed/authors/{authorId}/followers` | Bearer | `?limit=` `?cursor=` | `200` `FollowListResponse` `{items, nextCursor}` (block-aware keyset page of visible followers) | `USER_NOT_FOUND` 404 · `VALIDATION_FAILED` 400 |
| `GET /api/v1/feed/authors/{authorId}/following` | Bearer | `?limit=` `?cursor=` | `200` `FollowListResponse` `{items, nextCursor}` (block-aware keyset page of visible accounts followed by `authorId`) | `USER_NOT_FOUND` 404 · `VALIDATION_FAILED` 400 |
| `GET /api/v1/feed/posts/{postId}/reactions/{emoji}` | Bearer | optional `limit` (default 20, max 50), `cursor` (UUID) | `200` `{items: AuthorResponse[], nextCursor: UUID or null}` per emoji, excluding blocked, suspended and deleted users like the counts | `POST_NOT_FOUND` 404 |
| `PUT /api/v1/feed/posts/{postId}/reactions/{emoji}` | Bearer | — | `200` `ReactionListResponse` (post's reaction aggregate; sets the caller's single reaction, replacing a different previous emoji; idempotent when the same emoji is already active) | `POST_NOT_FOUND` 404 · `VALIDATION_FAILED` 400 (invalid emoji) · `RATE_LIMITED` 429 (60/min) |
| `DELETE /api/v1/feed/posts/{postId}/reactions/{emoji}` | Bearer | — | `200` `ReactionListResponse` (removes the matching active reaction; no-op when absent) | `POST_NOT_FOUND` 404 |
| `GET /api/v1/feed/posts/{postId}/comments` | Bearer | `?limit=` `?cursor=` | `200` `CommentPageResponse` `{items, nextCursor}` | `POST_NOT_FOUND` 404 · `VALIDATION_FAILED` 400 |
| `POST /api/v1/feed/posts/{postId}/comments` | Bearer | V78 allows a visible parent in the same post. Responses add filtered `reactions`, `parentCommentId` and `parentAuthorName`. Hidden parent details are omitted. `{body, clientCommentId, parentCommentId?}` — body and clientCommentId required; `body` ≤500 chars | `201` `CommentResponse` created; `200` `CommentResponse` on a `clientCommentId` replay | `POST_NOT_FOUND` 404 · `COMMENT_NOT_FOUND` 404 (replayed deleted/hidden/cross-post comment) · `VALIDATION_FAILED` 400 · `RATE_LIMITED` 429 (10/min, 200/day) |
| `PATCH /api/v1/feed/comments/{commentId}` | Bearer author | `{body}` — non-blank, ≤500 chars | `200` `CommentResponse` (with `editedAt`) | `COMMENT_NOT_FOUND` 404 (including hidden/deleted/blocked parent post) · `FORBIDDEN` 403 · `VALIDATION_FAILED` 400 · `RATE_LIMITED` 429 (30/min shared edit bucket) |
| `PUT /api/v1/feed/comments/{commentId}/reactions/{emoji}` | Bearer | any normalized emoji (trimmed, NFC, 1–16 code points), one per caller; selecting a different emoji replaces the previous one (V81 removed the six-emoji whitelist) | `200` ReactionListResponse | `VALIDATION_FAILED` 400 (blank/overlong emoji) · 401 · `COMMENT_NOT_FOUND` 404 · `RATE_LIMITED` 429 |
| `DELETE /api/v1/feed/comments/{commentId}/reactions/{emoji}` | Bearer | Remove only the matching emoji | `200` ReactionListResponse | 400, 401, 404, 429 |

| `DELETE /api/v1/feed/comments/{commentId}` | Bearer author | — | `204` empty | `COMMENT_NOT_FOUND` 404 · `FORBIDDEN` 403 |
| `POST /api/v1/feed/images` | Bearer | `multipart/form-data` single `file` part, `width?`, `height?` | `201` `FeedImageResponse` `{imageId, url, width, height, mimeType}` | `VALIDATION_FAILED` 400 (missing/duplicate `file` part, negative or >16384 dimensions) · `MIME_NOT_ALLOWED` 415 · `FILE_TOO_LARGE` 413 (over 25 MiB) · `RATE_LIMITED` 429 (10/min, 100/day, ≤20 unbound) |
| `GET /api/v1/feed/images/{imageId}` | Bearer | — | `200` image bytes (bound assets denied if post hidden/deleted) | `FILE_NOT_FOUND` 404 |
| `POST /api/v1/feed/videos` | Bearer | `multipart/form-data` single `file` part | `201` `FeedVideoResponse` `{videoId, url, mimeType}` | `VALIDATION_FAILED` 400 (missing/duplicate `file` part) · `MIME_NOT_ALLOWED` 415 (box tree proves no MP4 video track) · `FILE_TOO_LARGE` 413 (over 25 MiB) · `RATE_LIMITED` 429 (shared with image uploads) |
| `POST /api/v1/feed/media/presign` | Bearer | `{mimeType, sizeBytes, width?, height?}` | `200` `PresignUploadResponse` | `VALIDATION_FAILED` 400 · `SOCIAL_FEATURE_DISABLED` 403 (video disabled) · `FILE_TOO_LARGE` 413 · `MIME_NOT_ALLOWED` 415 · `RATE_LIMITED` 429 |
| `POST /api/v1/feed/media/{mediaId}/finalize` | Bearer | `{uploadToken}` | `200` `FeedMediaFinalizeResponse` | `VALIDATION_FAILED` 400 · `SOCIAL_FEATURE_DISABLED` 403 · `FILE_NOT_FOUND` 404 · `FILE_TOO_LARGE` 413 · `MIME_NOT_ALLOWED` 415 · `RATE_LIMITED` 429 |
| `GET /api/v1/feed/videos/{videoId}` | Bearer | optional `Range: bytes=…`, `If-None-Match` | `200` `video/mp4` bytes (`Accept-Ranges: bytes`, `Cache-Control: private, max-age=604800, immutable`, `ETag`) or `206` Partial Content with `Content-Range`; `304` Not Modified for a matching `If-None-Match` on a non-range request | `FILE_NOT_FOUND` 404 (bound assets denied if post hidden/deleted) · `RANGE_NOT_SATISFIABLE` 416 |

`PostResponse` = `{id, author:{id, displayName, avatarUrl}, body, image:{url, width, height, mimeType}?, images?:[{url, width, height, mimeType}], video:{url, mimeType}?, createdAt, editedAt, commentCount, reactions:[{emoji, count, mine}], mine}` —
`body` is null on an image-only post, `image` is null on a text-only or video
one and holds the primary/first image otherwise, `images` is present only when
the post has 2+ images (carousel, in upload order) and is omitted otherwise,
`editedAt` null until edited; the additive `video` field is present only on
video posts (omitted otherwise).
`commentCount` counts the post's visible comments (not deleted, not hidden);
staff hide/unhide moves it. `CommentResponse` = `{id, postId, author:{id, displayName, avatarUrl}, body, createdAt, editedAt, mine, parentCommentId?, parentAuthorName?, reactions}`.
`AuthorProfileResponse` = `{userId, displayName, avatarUrl, bio, postCount, followerCount, followingCount, following, followedBy, friendshipStatus, coverUrl}` where `bio` is `null` when unset, `postCount` counts the author's live (non-deleted, non-hidden) posts, `followerCount`/`followingCount` count active unblocked edges, `following`/`followedBy` report the directional follow relationship with the caller, and `friendshipStatus` is one of `SELF`, `FRIENDS`, `OUTGOING_PENDING`, `INCOMING_PENDING`, or `NONE`.
Hidden and soft-deleted rows are excluded from every list/read predicate;
`POST_NOT_FOUND`/`COMMENT_NOT_FOUND` is returned for them. Upload-first images
bind to a post via `imageIds` (up to 10 per post; single-image clients may send
`imageId`) and multi-photo posts return `images` alongside the primary `image`;
unbound images are purged after
`nexachat.retention.jobs.public-feed.unbound-hours` (default `24`) once the
retention sweep is enabled — it is off by default.

Feed posts and comments are reportable targets (`POST /reports` with
`targetType: POST|COMMENT`, see [Safety](#safety--blocks-apiv1users-reports-apiv1reports-stars-apiv1messages));
the server snapshots the target body (≤500 chars) as the evidence
`messageSnapshot` (`null` on an image-only post). See [`docs/architecture/public-feed.md`](public-feed.md).

### Canonical social mapping — `/api/social/v1`

Every public-feed route above is also exposed under the canonical
`/api/social/v1` prefix with an identical contract (same controller, auth,
validation, rate limits, and response shapes); the full mapping and the
same-origin proxy boundary are specified in
[`docs/architecture/social-api.md`](social-api.md). One additional public
bootstrap route exists only under the canonical prefix:

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `GET /api/social/v1/config` | public | — | `200` `{webEnabled, videoUploadsEnabled, shortVideosVisible, announcement, googleWebClientId, mapsEnabled, appUpdate}` with `Cache-Control: no-store`; `announcement` is `null` or `{titleVi, bodyVi, titleEn, bodyEn}`; `googleWebClientId` is `null` unless web Social, Google sign-in and `web-signin-enabled` are all on and a client ID is configured; `mapsEnabled` is true only with web Social and maps enabled; `appUpdate` is `null` or `{latestVersionCode, latestVersionName, minSupportedVersionCode, releasedAt, gracePeriodDays, apkUrl, sha256, releaseNotes}` | — |
| `POST /api/social/v1/session/login` | public | `LoginRequest` | `200` `AuthResponse` + `Set-Cookie: nexachat_social_rt` (`HttpOnly`, `SameSite=Strict`, `Path=/api/social/v1/session`) | as `/api/v1/auth/login` · `SOCIAL_FEATURE_DISABLED` 403 |
| `POST /api/social/v1/session/register` | public | `RegisterRequest` | `201` `AuthResponse` + `Set-Cookie: nexachat_social_rt` | as `/api/v1/auth/register` · `SOCIAL_FEATURE_DISABLED` 403 |
| `POST /api/social/v1/session/register/email` | public | `EmailRegisterRequest` | `201` `AuthResponse` + `Set-Cookie: nexachat_social_rt` | as `/api/v1/auth/register/email` · `SOCIAL_FEATURE_DISABLED` 403 |
| `POST /api/social/v1/session/google` | public | `GoogleSignInRequest` | `200`/`201` `AuthResponse` + `Set-Cookie: nexachat_social_rt` | as `/api/v1/auth/google` · `SOCIAL_FEATURE_DISABLED` 403 |
| `POST /api/social/v1/session/refresh` | public | `RefreshRequest?` or `nexachat_social_rt` cookie (`X-NexaChat-Social-Client: web`) | `200` `AuthResponse` + rotated `Set-Cookie` | as `/api/v1/auth/refresh` · `VALIDATION_FAILED` 400 · `SOCIAL_FEATURE_DISABLED` 403 |
| `POST /api/social/v1/session/restore` | public + `X-NexaChat-Social-Client: web` | `nexachat_social_rt` cookie | `200` `AuthResponse` + rotated `Set-Cookie` or `204` empty (clears stale cookie) | `FORBIDDEN` 403 · `SOCIAL_FEATURE_DISABLED` 403 |
| `POST /api/social/v1/session/logout` | Bearer | `LogoutRequest` or `nexachat_social_rt` cookie with `X-NexaChat-Social-Client: web` | `204` empty after revoking an owned refresh lineage. Clears the cookie when it contains the presented refresh token. | `UNAUTHORIZED` 401 when the refresh lineage cannot be confirmed. `TOKEN_EXPIRED` 401 may clear the legacy web cookie without server revocation. |

A protected browser session is an opt-in variant of these Social session routes.
The default-on issuance switch and both request headers apply only to fresh
authentication. The protected cookie is the refresh credential for refresh,
restore and logout. Responses on that path omit `refreshToken` from JSON, and
require the Social client marker and HTTPS. See the [protected session contract](social-api.md#protected-browser-sessions).
The protected response returns a per-session proof in `X-NexaChat-Social-Logout-Proof`.
Protected refresh and logout require that proof together with the protected
cookie. Logout revokes the corresponding refresh lineage even after the access
token expires.

Runtime gates are server-enforced rather than client-only. When the web Social
switch is off, every `/api/social/v1/**` route except the public config route
returns `403 SOCIAL_FEATURE_DISABLED`; the legacy `/api/v1/feed/**` routes used
by Android are not changed by that switch. When the video switch is off,
`POST /api/v1/feed/videos`, `POST /api/social/v1/videos`, and post creation
with a `videoId` on either alias return `403 SOCIAL_FEATURE_DISABLED`; existing
videos remain readable under the normal feed visibility rules, and staff
moderation (including the audited report-video preview) is unaffected.

| Method & path | Auth | Success | Errors |
|---|---|---|---|
| `GET /api/social/v1/posts` | Bearer | `200` `PostPageResponse` | as `/api/v1/feed/posts` |
| `POST /api/social/v1/posts` | Bearer | `201`/`200` `PostResponse` | as `/api/v1/feed/posts` |
| `POST /api/social/v1/posts/restricted` | Bearer | `201`/`200` `PostResponse` | As `/api/v1/feed/posts/restricted`, including errors. |
| `GET /api/social/v1/posts/{postId}` | Bearer | `200` `PostResponse` | as `/api/v1/feed/posts/{postId}` |
| `PATCH /api/social/v1/posts/{postId}` | Bearer author | `200` `PostResponse` | as `/api/v1/feed/posts/{postId}` |
| `DELETE /api/social/v1/posts/{postId}` | Bearer author | `204` empty | as `/api/v1/feed/posts/{postId}` |
| `GET /api/social/v1/authors/{authorId}` | Bearer | `200` `AuthorProfileResponse` | as `/api/v1/feed/authors/{authorId}` |
| `PUT /api/social/v1/authors/{authorId}/follow` | Bearer | `200` `FollowStatusResponse` | as `/api/v1/feed/authors/{authorId}/follow` |
| `DELETE /api/social/v1/authors/{authorId}/follow` | Bearer | `200` `FollowStatusResponse` | as `/api/v1/feed/authors/{authorId}/follow` |
| `GET /api/social/v1/authors/{authorId}/followers` | Bearer | `200` `FollowListResponse` | as `/api/v1/feed/authors/{authorId}/followers` |
| `GET /api/social/v1/authors/{authorId}/following` | Bearer | `200` `FollowListResponse` | as `/api/v1/feed/authors/{authorId}/following` |
| `GET /api/social/v1/posts/{postId}/reactions/{emoji}` | Bearer | `200` `ReactionPeopleResponse` | as `/api/v1/feed` reactions |
| `PUT /api/social/v1/posts/{postId}/reactions/{emoji}` | Bearer | `200` `ReactionListResponse` | as `/api/v1/feed` reactions |
| `DELETE /api/social/v1/posts/{postId}/reactions/{emoji}` | Bearer | `200` `ReactionListResponse` | as `/api/v1/feed` reactions |
| `GET /api/social/v1/posts/{postId}/comments` | Bearer | `200` `CommentPageResponse` | as `/api/v1/feed` comments |
| `POST /api/social/v1/posts/{postId}/comments` | Bearer | `201`/`200` `CommentResponse` | as `/api/v1/feed` comments |
| `PATCH /api/social/v1/comments/{commentId}` | Bearer author | `200` `CommentResponse` | as `/api/v1/feed/comments/{commentId}` |
| `PUT /api/social/v1/comments/{commentId}/reactions/{emoji}` | Bearer | `200` ReactionListResponse | Same as native comment reactions |
| `DELETE /api/social/v1/comments/{commentId}/reactions/{emoji}` | Bearer | `200` ReactionListResponse | Same as native comment reactions |
| `DELETE /api/social/v1/comments/{commentId}` | Bearer author | `204` empty | as `/api/v1/feed/comments/{commentId}` |
| `POST /api/social/v1/images` | Bearer | `201` `FeedImageResponse` | as `/api/v1/feed/images` |
| `GET /api/social/v1/images/{imageId}` | Bearer | `200` image bytes | as `/api/v1/feed/images/{imageId}` |
| `POST /api/social/v1/videos` | Bearer | `201` `FeedVideoResponse` | as `/api/v1/feed/videos` |
| `POST /api/social/v1/media/presign` | Bearer | `200` `PresignUploadResponse` | as `/api/v1/feed/media/presign` |
| `POST /api/social/v1/media/{mediaId}/finalize` | Bearer | `200` `FeedMediaFinalizeResponse` | as `/api/v1/feed/media/{mediaId}/finalize` |
| `GET /api/social/v1/videos/{videoId}` | Bearer | `200`/`206` `video/mp4` bytes | as `/api/v1/feed/videos/{videoId}` |


## Admin feed moderation — `/api/v1/admin/feed`

The staff moderation queue for feed reports, used by `admin-web/`'s `/feed`
page. All routes require `ADMIN` or `MODERATOR` like every `/api/v1/admin`
route (see [Admin console](#admin-console--apiv1admin) for the role model); the
routes are listed in that table. `AdminFeedReportResponse` =
`{id, targetType: POST|COMMENT|NOTE, targetId, reason, details, messageSnapshot, status, createdAt, reporterId, reporterName, authorId, authorName, targetBody, targetDeleted, targetHidden, targetCreatedAt, targetHasVideo, shortVideo, targetChanged, assigneeId, assigneeName, assignmentRevision}`
paged as `{items, page, size, total, hasMore}`. `content` accepts `ALL`,
`POST`, `COMMENT`, `NOTE`, or `SHORT_VIDEO`. Omitting it returns posts and
comments for compatibility with older consoles. `SHORT_VIDEO` includes reports
on clip posts and their comments. `assignee` accepts `ME`, `UNASSIGNED`, or
an account UUID. On open reports an admin may assign any active staff member
or release the assignment. Moderators may claim an unassigned report and
release their own. Every change checks `assignmentRevision` and is audited.

Note hide and restore operate on the reported revision of a still-active Note.
`targetChanged` means the current text was edited and the snapshot can only be
reviewed and resolved. Hide, restore and resolution of Note reports require an
audit reason. Resolution can set `REVIEWED` or `DISMISSED`.

## Firebase realtime bridge (opt-in)

The three `/api/v1/realtime` routes exist only when
`nexachat.firebase.realtime-enabled=true` (`FIREBASE_REALTIME_ENABLED`) **and**
`FIREBASE_DATABASE_URL` is set to a valid HTTPS Realtime Database URL (an
invalid value fails startup). While the feature is off, the controller bean is
absent and every path answers `404 NOT_FOUND` like any unknown route. All three
require a Bearer access token and answer `Cache-Control: no-store`; they never
carry message bodies through Firebase. STOMP remains the default realtime
transport; the RTDB data model, rules and rollout gates live in
[`docs/architecture/firebase-realtime.md`](firebase-realtime.md).

| Method & path | Auth | Request | Success | Errors |
|---|---|---|---|---|
| `POST /realtime/firebase-token` | Bearer | Empty body | `200` `{customToken, databaseUrl, bridgeId, leaseUntil, transport:"FIREBASE"}` | `UNAUTHORIZED` 401 · `TOKEN_EXPIRED` 401 · `TOKEN_INVALID` 401 |
| `POST /realtime/firebase-lease` | Bearer | `{bridgeId, conversationIds[]}` — 1–30 current memberships, unique ids | `200` `{leaseUntil, transport:"FIREBASE"}` | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `TOKEN_EXPIRED` 401 · `TOKEN_INVALID` 401 (revoked/expired bridge) · `NOT_MEMBER` 403 (a conversation id is no longer a membership) |
| `DELETE /realtime/firebase-session/{bridgeId}` | Bearer | — | `204` empty (revokes only that bridge) | `VALIDATION_FAILED` 400 · `UNAUTHORIZED` 401 · `TOKEN_EXPIRED` 401 · `TOKEN_INVALID` 401 |

A bridge lease (`leaseUntil`) is at most 120 seconds and never outlives the
access token. Renewal is refused after logout, password change, account
deletion or removal from a listed conversation, so a revoked session cannot
keep reading presence or typing state.

## WebSocket / STOMP

Realtime transport is STOMP 1.2 over `ws://localhost:8080/ws` (WSS in
production). Authentication uses the **CONNECT frame header**
`Authorization:Bearer <accessToken>` — no space after the colon because the
server does not trim native STOMP header values; never put the token in the URL.

Application destinations mirror the REST surface and share the same service
layer (`MessageService.send` / `markRead`), so validation and authorization rules
above apply unchanged:

- Send message: `SEND /app/conversations/{id}/messages`
- Typing signal: `SEND /app/conversations/{id}/typing`
- Delivery receipt: `SEND /app/conversations/{id}/delivered` (or `/app/chat.delivery.ack`)
- Read receipt: `SEND /app/conversations/{id}/read` (or `/app/chat.read.ack`) — broadcast as `MESSAGE_READ` only when the reader shares seen; hidden recipients do not receive peers' receipts (see the settings section)
- The chat-level receipt aliases carry `conversationId` in their payload. The server verifies current membership in that conversation before dispatch; a missing or malformed ID continues to payload conversion/validation and cannot advance a watermark.
- Call signaling: `SEND /app/calls/{id}/signal` (details in [`docs/architecture/calls.md`](calls.md))
- Events: `SUBSCRIBE /topic/conversations.{id}` and `/user/queue/inbox`; a client subscribed to both receives every `MESSAGE_CREATED` twice and deduplicates by message id (see the dual-subscription dedupe contract in that file's §4 Destinations)
- Errors: `SUBSCRIBE /user/queue/errors` → `{code, clientMessageId?}`; a rate-limited message frame returns `{"code":"RATE_LIMITED","clientMessageId":"<uuid>"}`, while a rate-limited typing frame omits `clientMessageId`.

Message SEND is limited to 30 per 10 seconds per authenticated user by default (`nexachat.rate-limit.stomp.messages-per-window`, `nexachat.rate-limit.stomp.window-seconds`). Typing SEND is separately limited to 60 per 10 seconds (`nexachat.rate-limit.stomp.typing-per-window`, `nexachat.rate-limit.stomp.typing-window-seconds`). Excess frames are dropped and return `RATE_LIMITED` on `/user/queue/errors` without closing the session.

The full destination table, event envelope and frame contracts live in
[`docs/architecture/websocket-protocol.md`](websocket-protocol.md) — see its §4 Destinations
and §5 Event envelope. This file intentionally does not duplicate them.

## 24-hour Notes

Both authenticated aliases use the same [Notes policy and payloads](notes.md).

| Android route | Web Social route | Purpose |
|---|---|---|
| `GET /api/v1/notes` | `GET /api/social/v1/notes` | Own note, visible friends' notes and server time |
| `PUT /api/v1/notes/me` | `PUT /api/social/v1/notes/me` | Publish or update the caller's note |
| `POST /api/v1/notes/me/image` | `POST /api/social/v1/notes/me/image` | Attach or replace photo background on active note |
| `DELETE /api/v1/notes/me/image` | `DELETE /api/social/v1/notes/me/image` | Remove photo background from active note |
| `GET /api/v1/notes/{noteId}/image` | `GET /api/social/v1/notes/{noteId}/image` | Stream note background image for authorized viewers (optional allowlisted `w` variant) |
| `DELETE /api/v1/notes/{noteId}` | `DELETE /api/social/v1/notes/{noteId}` | Remove the caller's note |
| `GET /api/v1/notes/close-friends` | `GET /api/social/v1/notes/close-friends` | Reciprocal contacts and the caller's selections |
| `PUT /api/v1/notes/close-friends/{userId}` | `PUT /api/social/v1/notes/close-friends/{userId}` | Select a close friend |
| `DELETE /api/v1/notes/close-friends/{userId}` | `DELETE /api/social/v1/notes/close-friends/{userId}` | Remove a close friend selection |
| `POST /api/v1/notes/{noteId}/reply` | `POST /api/social/v1/notes/{noteId}/reply` | Send a private text reply |

`GET /api/v1/notes/{noteId}/image` (and the `/api/social/v1/...` alias) accepts an
optional allowlisted `w` query parameter (`320`, `640`, or `960`) alongside the
cache-busting `v=<revision>` value. Absent or blank `w` streams the stored image
unchanged. A supported JPEG/PNG source wider than `w` returns a resized RGB JPEG
(aspect ratio preserved, never upscaled, metadata stripped) with a strong variant
`ETag` (`"<storageKey>-w<width>-v<encoderVersion>"`); a matching `If-None-Match`
returns `304` with the same validator and headers and no body. Variant responses
keep `Cache-Control: no-store`, `X-Content-Type-Options: nosniff`, and
`Content-Disposition: inline`. Any other `w` value returns `400 VALIDATION_FAILED`
listing the allowed widths. Authentication and note visibility are resolved on
every request before validator, cache, or render work; WebP, corrupt, unsupported,
narrow, or unencodable sources transparently fall back to the existing full-size
stream.

## Activity Center & Link Previews

| Android route | Web Social route | Auth & Behavior |
|---|---|---|
| `GET /api/v1/activity` | `GET /api/social/v1/activity` | Bearer keyset page of social activity notifications. Query `limit?` (default 30, clamped 1–50) and opaque `cursor?`; `200` `{items, nextCursor, unreadCount}`, newest first. Each item is `{id, kind, actorId, actorName, actorAvatarUrl?, targetId, secondaryId?, snippet?, read, createdAt}` and `kind` is `POST_REACTION`, `POST_COMMENT`, `NOTE_REPLY`, `CONTACT_ADDED`, `FRIEND_REQUEST`, `FRIEND_ACCEPTED` or `USER_FOLLOWED`. Stale targets and invisible actors are filtered from both `items` and `unreadCount`; an invalid cursor is `400 VALIDATION_FAILED`. Responses are `Cache-Control: no-store`. |
| `GET /api/v1/activity/unread-count` | `GET /api/social/v1/activity/unread-count` | Bearer `{count}` unread social notifications, using the same visibility filters as the list. |
| `POST /api/v1/activity/read` | `POST /api/social/v1/activity/read` | Bearer `{ids?}` (≤200 UUIDs) marks the specified notifications read, or all unread notifications when `ids` is absent/empty, and returns the updated `{count}`. |
| `POST /api/v1/links/preview` | — | Bearer SSRF-safe OpenGraph metadata unfurl (`{url}` → `{url, title, description, siteName, imageUrl}`) |

### Activity coalescing and stale-target cleanup (V74)

V74 preserves all earlier IDs, timestamps and read states. Only the newest
reaction or follow for each key participates in the upserts described below.
Older rows remain subject to the same visibility and removal rules.

`POST_REACTION`, `USER_FOLLOWED` and `NOTE_REPLY` are coalesced; `POST_COMMENT`,
`CONTACT_ADDED`, `FRIEND_REQUEST` and `FRIEND_ACCEPTED` are inserted per event.
Self-actions and either-direction blocked pairs are not recorded.

- `POST_REACTION` — one row per `(recipient = post author, actor, target = post)`.
  The snippet always follows the latest emoji. The row's `createdAt` and unread
  state refresh, and a new event/push is published, only when the existing row
  is at least **5 minutes** old; inside that window the snippet updates in place
  and the row keeps its `createdAt` and read state. Removing the reaction
  deletes the row, so a later re-add starts a fresh row (and push).
- `USER_FOLLOWED` — one row per follower/followee pair (`targetId` is the
  follower). It refreshes and pushes at most once per **10 minutes**.
  Unfollowing or blocking deletes the row; follow → unfollow → follow is
  additionally gated per pair by a 10-minute
  `feed:follow:notify:<follower>:<followee>` budget, so the follow edge still
  succeeds while the notification is suppressed inside the window.
- `NOTE_REPLY` — one row per `(recipient = note author, actor, target =
  conversation, secondaryId = note id)`. The snippet is the latest reply
  (whitespace-collapsed, ≤140 characters, UTF-16-safe ellipsis). A reply is
  recorded only when the message is newly created; an idempotent
  `clientMessageId` replay records nothing. It refreshes and pushes at most once
  per **5 minutes**.

The coalescing upserts keep the existing row `id`; `ActivityCreatedEvent`
(which drives the `/user/queue/activity` `ACTIVITY_CREATED` STOMP frame and the
pointer-only `SOCIAL_ACTIVITY` FCM push) reuses that id and is emitted only for
an insert or a post-cooldown refresh. A refresh moves `createdAt` to now,
clears `read`, and moves the row to the top of the keyset order.

### Realtime activity events and push policy

After the recording transaction commits, the recipient's own STOMP sessions
subscribed to `/user/queue/activity` receive one `ACTIVITY_CREATED` envelope
(`conversationId` is null):

```json
{
  "eventType": "ACTIVITY_CREATED",
  "conversationId": null,
  "serverTs": "2026-12-19T09:30:00.123Z",
  "payload": {
    "id": "<activity notification id>",
    "kind": "FRIEND_REQUEST",
    "actorId": "<actor uuid>",
    "actorName": "An",
    "actorAvatarUrl": "/api/v1/files/avatars/<actor uuid>/avatar.png",
    "targetId": "<target uuid>",
    "createdAt": "2026-12-19T09:30:00.120Z"
  }
}
```

`payload` mirrors an `ActivityItem` without `read`, `snippet` or
`secondaryId`; `actorAvatarUrl` is a relative URL and is omitted when unset
(clients treat missing/null alike); actor name/avatar are resolved from the
actor user row and phone/email are never included. The frame is sent only to
the recipient (never broadcast on a conversation topic, never to another
user), and is suppressed when the recipient or actor is missing, deleted or
suspended, when a block exists in either direction, or for self-activity.
Clients dedupe by `payload.id`; `FRIEND_REQUEST` and `FRIEND_ACCEPTED` are the
relationship-critical kinds used for visible friend-request notifications.

FCM `SOCIAL_ACTIVITY` push policy: `FRIEND_REQUEST` and `FRIEND_ACCEPTED` are
relationship-critical and always dispatch to the recipient's currently owned
device tokens at `HIGH` priority, even when `socialNotifications` is `false`
(deleted/suspended recipients and stale/shared-owner tokens are still skipped,
and delivery still depends on the device having a registered token and OS
notification permission). Other kinds (`POST_REACTION`, `POST_COMMENT`,
`NOTE_REPLY`, `CONTACT_ADDED`, `USER_FOLLOWED`) keep the opt-in
`socialNotifications` gate and use `NORMAL` priority. All social activity
pushes keep the 86,400-second TTL and carry only pointer fields (`type`,
`recipientId`, `notificationId`, `kind`, `targetId`, `actorName`).

Cleanup is both eager and defensive:

- Removing the matching reaction deletes its `POST_REACTION` row; deleting or
  hiding a post deletes its `POST_REACTION` and `POST_COMMENT` rows; deleting or
  hiding a comment deletes its `POST_COMMENT` row. Unhiding does not recreate a
  removed notification.
- Deleting or moderation-hiding a note deletes its `NOTE_REPLY` rows; the notes
  expiry job removes reply activity for expired or hidden notes before purging
  them. `unreadCount` and list queries also apply the target predicate below, so
  stale rows are invisible even before a cleanup run.
- Unfollowing or blocking removes `USER_FOLLOWED` rows (blocking removes both
  directions); closing a friend request removes its `FRIEND_REQUEST` row;
  account deletion removes activity rows where the account is recipient or
  actor.

`GET /activity` and `GET /activity/unread-count` only count rows whose actor is
not deleted or suspended and has no block with the recipient, and whose target
is still live: the post for `POST_REACTION`; the post and comment for
`POST_COMMENT`; a non-expired, non-hidden note authored by the recipient for
`NOTE_REPLY`; an existing follow edge for `USER_FOLLOWED`. `CONTACT_ADDED`,
`FRIEND_REQUEST` and `FRIEND_ACCEPTED` have no target predicate.

**Legacy note replies** stored a message ID in `secondary_id`. V74 preserves
these records and marks them as superseded. They are excluded from `items`,
`unreadCount`, note cleanup and per-note upserts even if a message ID
happens to equal a note ID.

Regression coverage: `ActivityAndNotesMediaIT`, `FollowServiceTest`,
`NotesFlowIT`, `ActivityServiceTest`, `ActivityBroadcastListenerTest`,
`ActivityFlowIT`, `NotificationEventListenerTest`, `FcmPushServiceTest`.
