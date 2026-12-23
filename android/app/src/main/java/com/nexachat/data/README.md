# data — `package com.nexachat.data`

Repository implementations bridging `core/network` + `core/database` for ViewModels.
Room is the render source; network results are written through it.

- `AuthRepository` — login/register, Google sign-in, token lifecycle via `TokenStore`
- `ContactsRepository` — contacts, user search, add-by-phone, direct conversations
- `ConversationRepository` — inbox conversation list and group management
- `MessageRepository` — WS + REST + Room merge; send pipeline
  (outbox row as SENDING → STOMP SEND → ack via `clientMessageId`; REST fallback uses the
  same ack path; rejections become FAILED, transport failures stay SENDING for retry)
- `AttachmentRepository` — multipart upload with progress and authenticated downloads
- `SyncEngine` / `SyncV2Consumer` / `SyncPageStore` / `MessageStateApplier` — delta sync
  from conversation watermarks, applied in Room transactions
- `OutboxSyncWorker` / `OfflineOutboxScheduler` / `OfflineOutboxModule` — WorkManager
  retries for queued sends and offline actions
- `PresenceRepository`, `SettingsRepository`, `RecoveryEmailRepository`,
  `PasswordResetRepository` — presence, theme and privacy settings, recovery-email and
  password-reset OTP APIs
- `AccountDataCleaner`, `LocalConversationCleaner`, `SessionOperationTracker` — local data
  cleanup and cancellation of account-scoped work at session boundaries
- Models such as `ChatMessage`, `ConversationSummary`, `Contact`, `GroupDetail`

## Repository / DIP convention

Two repository styles coexist on purpose. Match the existing pattern for the slice you touch
and do not add a third one.

1. **Feature-slice repositories = interface + `Retrofit*` implementation.** Used in feature
   packages when the slice already has (or needs) a test fake or a second consumer:
   `FeedRepository` / `RetrofitFeedRepository`, `PollRepository`, `ReminderRepository`,
   `ScheduledMessageRepository`, `SafetyRepository`, `InviteRepository`, `LabelRepository`,
   `NoticesRepository`, `ArchiveRepository`, `StreakRepository`, `MapsRepository`,
   `LiveLocationRepository`. The interface lives in the feature package, the implementation
   is `@Singleton`, and the feature `@Module` binds it with `@Binds`.
2. **Shared stateful repositories stay concrete classes.** `data/*` repositories
   (`MessageRepository`, `ConversationRepository`, `AttachmentRepository`, `AuthRepository`,
   `ContactsRepository`, `SettingsRepository`, `PresenceRepository`, `TranslationRepository`,
   `ComposerDraftRepository`, `PersonalWallpaperRepository`, `RecoveryEmailRepository`,
   `PasswordResetRepository`) and feature-root singles such as `ActivityRepository`,
   `NotesRepository`, `GroupInfoRepository`, `AskRepository`, `LinkPreviewRepository`,
   `SummaryRepository`, `AiConsentRepository`, `CallRepository`, `FriendsRepository` are `@Singleton` classes
   injected directly. Do not add ceremonial interfaces across all repositories; extract a
   narrow interface only when a real fake, second implementation, or separate consumer needs it.

### Rules for new code

- **Layering / DIP:** `Fragment` / `Activity` / `DialogFragment` / sheet -> ViewModel -> repository.
  UI classes render ViewModel state and forward events; they must not `@Inject` repositories,
  DAOs, Retrofit APIs, stores, `OkHttpClient`, `TokenStore`, or core network/realtime singletons.
  `ArchitectureLayeringGuardTest` enforces this with a shrink-only allowlist of legacy fields
  (never add an entry).
- **Wire DTO boundary:** wire beans (`com.nexachat.core.network.dto.*`,
  `core/network/stomp/dto/`, feature `dto/` packages such as `feature/feed/dto/`) are
  Retrofit/Moshi shapes. Map them to feature/domain models inside the repository or mapper
  (`MessageEntityMapper`, `ChatMessageMapper`, `FeedRepository.Post`) so DTOs never become UI
  or ViewModel state. ViewModels must not import `com.nexachat.core.network.dto.*`; the same
  guard test freezes the existing legacy ViewModels shrink-only.
- **Folders / SOLID:** keep screens and ViewModels in the feature root; introduce subpackages
  when a slice grows (`feature/chat/adapter|live|voice|map|ui`, `feature/feed/dto`). Extract
  per-screen helpers into controllers/coordinators (see `ChatFragment` + `Chat*Controller`)
  instead of growing one class; keep one reason to change per class and prefer composition
  over deep inheritance. No UseCase/Interactor layer, Kotlin rewrite, or MVI framework.
- **Wire-model keep rules:** a new reflective Moshi bean in a new package needs a
  `-keep class ... { *; }` rule in `android/app/proguard-rules.pro`;
  `ReflectiveDtoKeepCoverageTest` fails without it. Update
  `tools/checks/check-release-r8-mapping.py` when moving or adding release wire models.
