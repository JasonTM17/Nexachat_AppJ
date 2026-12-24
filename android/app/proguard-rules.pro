# ==============================================================================
# NexaChat Release ProGuard / R8 Hardening Rules
# ==============================================================================

# ------------------------------------------------------------------------------
# 1. Attributes & Annotations
# ------------------------------------------------------------------------------
-keepattributes Signature, InnerClasses, EnclosingMethod
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations, AnnotationDefault
# F-08: strip SourceFile/LineNumberTable from release artifacts instead of keeping them.
# Release crash symbolication uses the R8 mapping file (mapping.txt), not in-app attributes.
-keepattributes !SourceFile,!LineNumberTable

# Support AndroidX @Keep annotation
-keep @androidx.annotation.Keep class * { *; }
-keepclasseswithmembers class * {
    @androidx.annotation.Keep <methods>;
}
-keepclasseswithmembers class * {
    @androidx.annotation.Keep <fields>;
}
-keepclasseswithmembers class * {
    @androidx.annotation.Keep <init>(...);
}

# ------------------------------------------------------------------------------
# 2. Moshi DTOs, Adapters, and Reflective JSON Beans
# Moshi binds these beans by reflection (fields + no-arg constructor).
# Unannotated fields match JSON keys by their exact JVM field names.
# R8 must preserve class names, fields, constructors, and generic signatures.
# ------------------------------------------------------------------------------
-keep class com.nexachat.core.network.dto.** { *; }
-keep class com.nexachat.core.network.stomp.dto.** { *; }
-keep class com.nexachat.core.network.api.DeviceTokenApi$* { *; }
-keep class com.nexachat.summary.** { *; }
-keep class com.nexachat.feature.ask.dto.AskRequest { *; }
-keep class com.nexachat.feature.ask.dto.AskPriorTurn { *; }
-keep class com.nexachat.feature.ask.dto.AskVerifiedPriorTurn { *; }
-keep class com.nexachat.feature.ask.dto.AskHistoryValidation { *; }
-keep class com.nexachat.feature.ask.dto.AskHistoryValidation$Request { *; }
-keep class com.nexachat.feature.ask.dto.AskResponse { *; }
-keep class com.nexachat.feature.ask.dto.AskCitation { *; }
-keep class com.nexachat.feature.ask.dto.AskUsage { *; }
-keep class com.nexachat.feature.ask.dto.AskProvenance { *; }
# Feature wire beans are not in core.network.dto. R8 full mode otherwise
# deletes response types and the fields Moshi binds by name.
-keep class com.nexachat.feature.reminder.dto.ReminderDto { *; }
-keep class com.nexachat.feature.reminder.dto.ReminderRequest { *; }
-keep class com.nexachat.feature.scheduled.dto.ScheduledMessageDto { *; }
-keep class com.nexachat.feature.scheduled.dto.ScheduledMessageRequest { *; }
-keep class com.nexachat.feature.scheduled.dto.ScheduledMessageUpdateRequest { *; }
-keep class com.nexachat.feature.poll.dto.PollDto { *; }
-keep class com.nexachat.feature.poll.dto.PollOptionDto { *; }
-keep class com.nexachat.feature.poll.dto.PollPageDto { *; }
-keep class com.nexachat.feature.poll.dto.PollChangesDto { *; }
-keep class com.nexachat.feature.poll.dto.PollChangesDto$ChangeDto { *; }
-keep class com.nexachat.feature.poll.dto.CreatePollRequest { *; }
-keep class com.nexachat.feature.poll.dto.VoteRequest { *; }
# Ephemeral live-location wire beans: Moshi binds these by field name.
-keep class com.nexachat.feature.chat.live.dto.LiveLocationDto { *; }
-keep class com.nexachat.feature.chat.live.dto.LiveLocationStartRequest { *; }
-keep class com.nexachat.feature.chat.live.dto.LiveLocationUpdateRequest { *; }
-keep class com.nexachat.feature.chat.live.dto.LiveLocationStopDto { *; }
-keep class com.nexachat.feature.chat.live.dto.LiveLocationStopRequest { *; }
# Geocoder proxy wire beans: same reflective-Moshi requirement.
-keep class com.nexachat.feature.chat.map.dto.MapPlaceDto { *; }
-keep class com.nexachat.feature.chat.map.dto.MapSearchResponse { *; }
-keep class com.nexachat.feature.chat.map.dto.MapReverseResponse { *; }
-keep class com.nexachat.feature.label.dto.LabelDto { *; }
-keep class com.nexachat.feature.label.dto.LabelWriteRequest { *; }
-keep class com.nexachat.feature.invite.dto.InviteLinkRequest { *; }
-keep class com.nexachat.feature.invite.dto.InviteLinkResponse { *; }
-keep class com.nexachat.feature.invite.dto.InviteApprovalRequest { *; }
-keep class com.nexachat.feature.invite.dto.InvitePreviewResponse { *; }
-keep class com.nexachat.feature.invite.dto.JoinResponse { *; }
-keep class com.nexachat.feature.invite.dto.JoinRequestResponse { *; }
-keep class com.nexachat.feature.invite.dto.JoinRequestResponse$UserSummary { *; }
-keep class com.nexachat.feature.archive.dto.ArchivePage { *; }
-keep class com.nexachat.feature.archive.dto.ArchivePage$Item { *; }
-keep class com.nexachat.feature.archive.dto.ArchivePage$Attachment { *; }
-keep class com.nexachat.feature.archive.dto.ArchivePage$Link { *; }
-keep class com.nexachat.feature.safety.dto.BlockStatusDto { *; }
-keep class com.nexachat.feature.safety.dto.BlockedPageDto { *; }
-keep class com.nexachat.feature.safety.dto.BlockedUserDto { *; }
-keep class com.nexachat.feature.safety.dto.ReportDto { *; }
-keep class com.nexachat.feature.safety.dto.ReportPageDto { *; }
-keep class com.nexachat.feature.safety.dto.ReportRequest { *; }
-keep class com.nexachat.feature.safety.dto.StarredMessageDto { *; }
-keep class com.nexachat.feature.safety.dto.StarredPageDto { *; }
-keep class com.nexachat.feature.feed.dto.FeedAuthorDto { *; }
-keep class com.nexachat.feature.feed.dto.FeedAuthorProfileDto { *; }
-keep class com.nexachat.feature.feed.dto.FeedImageRefDto { *; }
-keep class com.nexachat.feature.feed.dto.FeedVideoRefDto { *; }
-keep class com.nexachat.feature.feed.dto.FeedReactionDto { *; }
-keep class com.nexachat.feature.feed.dto.FeedReactionPeopleDto { *; }
-keep class com.nexachat.feature.group.dto.GroupInfoDto { *; }
-keep class com.nexachat.feature.groupcall.dto.GroupCallActiveDto { *; }
-keep class com.nexachat.feature.feed.dto.FeedPostDto { *; }
-keep class com.nexachat.feature.feed.dto.FeedPostPageDto { *; }
-keep class com.nexachat.feature.feed.dto.FeedCommentDto { *; }
-keep class com.nexachat.feature.feed.dto.FeedCommentPageDto { *; }
-keep class com.nexachat.feature.feed.dto.FeedReactionsDto { *; }
-keep class com.nexachat.feature.feed.dto.FeedImageUploadDto { *; }
-keep class com.nexachat.feature.feed.dto.FeedVideoUploadDto { *; }
-keep class com.nexachat.core.network.dto.PresignUploadRequest { *; }
-keep class com.nexachat.core.network.dto.PresignUploadResponse { *; }
-keep class com.nexachat.core.network.dto.FinalizeUploadRequest { *; }
-keep class com.nexachat.core.network.dto.FeedMediaFinalizeDto { *; }
-keep class com.nexachat.feature.feed.dto.FeedSocialConfigDto { *; }
-keep class com.nexachat.feature.feed.dto.FeedSocialConfigDto$AppUpdateDto { *; }
-keep class com.nexachat.feature.feed.dto.FeedCreatePostRequest { *; }
-keep class com.nexachat.feature.feed.dto.FeedEditPostRequest { *; }
-keep class com.nexachat.feature.feed.dto.FeedCreateCommentRequest { *; }
-keep class com.nexachat.feature.feed.dto.FeedEditCommentRequest { *; }
-keep class com.nexachat.feature.notes.api.NotesApi$* { *; }
-keep class com.nexachat.feature.notices.dto.NoticeDto { *; }
-keep class com.nexachat.feature.activity.dto.ActivityDto { *; }
-keep class com.nexachat.feature.activity.dto.ActivityDto$* { *; }
-keep class com.nexachat.feature.streak.dto.StreakDto { *; }
# Bot and BotFather wire beans: Moshi binds these by field name.
-keep class com.nexachat.feature.bot.dto.BotDto { *; }
-keep class com.nexachat.feature.bot.dto.BotDto$Command { *; }
-keep class com.nexachat.feature.bot.dto.BotPageDto { *; }
-keep class com.nexachat.feature.bot.dto.ConversationBotsDto { *; }
-keep class com.nexachat.feature.bot.owner.dto.FreshBotCredentialDto { *; }
-keep class com.nexachat.feature.bot.owner.dto.OwnerBotDtos$CreateBotRequest { *; }
-keep class com.nexachat.feature.bot.owner.dto.OwnerBotDtos$PatchBotRequest { *; }
-keep class com.nexachat.feature.bot.owner.dto.OwnerBotDtos$CommandRequest { *; }
-keep class com.nexachat.feature.bot.owner.dto.OwnerBotDtos$CommandsRequest { *; }
-keep class com.nexachat.feature.bot.owner.dto.OwnerBotDtos$WebhookRequest { *; }
-keep class com.nexachat.feature.bot.owner.dto.OwnerBotDtos$CommandDto { *; }
-keep class com.nexachat.feature.bot.owner.dto.OwnerBotDtos$DeliveryDto { *; }
-keep class com.nexachat.feature.bot.owner.dto.OwnerBotDtos$OwnerBotDto { *; }
-keep class com.nexachat.feature.bot.owner.dto.OwnerBotDtos$OwnerBotPageDto { *; }
-keep class com.nexachat.feature.bot.owner.dto.OwnerBotDtos$CommandsDto { *; }
-keep class com.nexachat.call.model.CallFrameCodec$* { *; }
-keepclassmembers class * {
    @com.squareup.moshi.Json <fields>;
}

# ------------------------------------------------------------------------------
# 3. Retrofit Interfaces
# Service methods are discovered dynamically at runtime via reflection
# on HTTP method annotations and parameter types.
# ------------------------------------------------------------------------------
-keep interface com.nexachat.core.network.*Api { *; }
-keep interface com.nexachat.call.repository.CallRepository$Api { *; }
-keep interface com.nexachat.summary.*Api { *; }
-keep interface com.nexachat.feature.archive.api.ArchiveApi { *; }
-keep interface com.nexachat.feature.ask.api.AskApi { *; }
-keep interface com.nexachat.**.*Api { *; }
-keepclassmembers,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}

# ------------------------------------------------------------------------------
# 4. Room Database, Entities, and DAOs
# Room relies on reflective instantiation and schema type matching.
# ------------------------------------------------------------------------------
-keep class * extends androidx.room.RoomDatabase
-keep class * extends androidx.room.migration.Migration { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class com.nexachat.core.database.** { *; }
-dontwarn androidx.room.paging.**

# ------------------------------------------------------------------------------
# 5. Hilt / Dependency Injection
# Entry point interfaces accessed via EntryPointAccessors at runtime.
# ------------------------------------------------------------------------------
-keep class com.nexachat.NexaChatApp { *; }
-keep @dagger.hilt.EntryPoint interface * { *; }
-keep @dagger.hilt.InstallIn class * { *; }
-keep @dagger.hilt.android.EarlyEntryPoint interface * { *; }

# ------------------------------------------------------------------------------
# 6. WorkManager Workers
# Workers are instantiated reflectively via WorkerFactory using (Context, WorkerParameters).
# ------------------------------------------------------------------------------
-keep public class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.nexachat.data.sync.OutboxSyncWorker { *; }
-keep class com.nexachat.notification.service.DeviceTokenSyncWorker { *; }

# ------------------------------------------------------------------------------
# 7. Media3 / ExoPlayer
# ExoPlayer dynamically instantiates renderers, extractors, and decoders.
# ------------------------------------------------------------------------------
-keep class androidx.media3.exoplayer.** { *; }
-keep class androidx.media3.extractor.** { *; }
-dontwarn androidx.media3.**

# ------------------------------------------------------------------------------
# 8. Glide Image Loader Modules
# Glide discovers AppGlideModule and GeneratedAppGlideModuleImpl via reflection.
# ------------------------------------------------------------------------------
-keep public class * extends com.bumptech.glide.module.AppGlideModule {
    public <init>(...);
}
-keep public class * extends com.bumptech.glide.module.LibraryGlideModule {
    public <init>(...);
}
-keep class com.bumptech.glide.GeneratedAppGlideModuleImpl { *; }
-keep @com.bumptech.glide.annotation.GlideModule class * { *; }
-keep class com.nexachat.core.media.MediaGlideModule { *; }
-dontwarn com.bumptech.glide.**

# ------------------------------------------------------------------------------
# 9. Stream WebRTC Native / JNI Bridge
# Native WebRTC shared libraries bind directly to JNI entry points by class name.
# ------------------------------------------------------------------------------
-keep class org.webrtc.** { *; }
-keepclasseswithmembers class org.webrtc.** {
    native <methods>;
}

# ------------------------------------------------------------------------------
# 10. Firebase Messaging Service
# Instantiated reflectively by Google Play services framework.
# ------------------------------------------------------------------------------
-keep class com.nexachat.notification.service.NexaFirebaseMessagingService {
    public <init>();
}
-keep class * extends com.google.firebase.messaging.FirebaseMessagingService {
    public <init>();
}

# ------------------------------------------------------------------------------
# 11. General Java/Android Invariants: Enums, Parcelable, JNI Methods
# ------------------------------------------------------------------------------
# Enum values() and valueOf(String) called reflectively
-keepclassmembers enum * {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Android stores Parcelable class names in parcel data, so keep class identity
# along with the CREATOR used to reconstruct each value.
-keep class * implements android.os.Parcelable {
    public static final ** CREATOR;
}

# General native JNI methods
-keepclasseswithmembernames class * {
    native <methods>;
}

# ------------------------------------------------------------------------------
# 12. CoordinatorLayout Behaviors
# app:layout_behavior names a Behavior subclass inside an attribute string.
# AAPT keeps classes named by layout element tags and nav destinations but not
# class names carried in attribute values; the class only survives today via
# the implicit default constructor keep. CoordinatorLayout.LayoutParams.
# parseBehavior inflates it reflectively through (Context, AttributeSet), so
# keep every Behavior with that constructor or release inflation crashes.
# ------------------------------------------------------------------------------
-keep class * extends androidx.coordinatorlayout.widget.CoordinatorLayout$Behavior {
    public <init>(android.content.Context, android.util.AttributeSet);
}

# ------------------------------------------------------------------------------
# 13. Credential Manager and Google ID token (no app-level keep required)
# credentials-1.6.0 ships an intentionally empty consumer rule (shrink-safe),
# credentials-play-services-auth keeps CredentialProviderPlayServicesImpl, and
# AGP keeps every class named by the merged manifest: the credential provider
# holder service, the hidden activities, and Firebase's components. The
# googleid AAR has no reflective lookup: GoogleIdTokenCredential is built from
# Bundle string keys, and its type constant is compared as a string.
# tools/checks/check-release-r8-mapping.py asserts the manifest/meta-data class names
# and the Google ID token type constant in the packaged release APK.
# ------------------------------------------------------------------------------
