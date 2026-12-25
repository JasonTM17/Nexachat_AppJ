package com.nexachat.notification.service;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.service.notification.StatusBarNotification;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.Person;
import androidx.core.app.RemoteInput;
import androidx.core.content.ContextCompat;
import androidx.core.content.LocusIdCompat;
import androidx.core.graphics.drawable.IconCompat;
import com.nexachat.R;
import com.nexachat.core.config.HardeningFlags;
import com.nexachat.core.database.dao.ConversationDao;
import com.nexachat.core.database.entity.ConversationEntity;
import com.nexachat.core.database.dao.MessageDao;
import com.nexachat.core.database.entity.MessageEntity;
import com.nexachat.feature.shortcut.ConversationShortcuts;
import dagger.hilt.android.qualifiers.ApplicationContext;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.notification.policy.NotificationChannelLabels;
import com.nexachat.notification.policy.NotificationWorkRequest;
import com.nexachat.notification.receiver.QuickReplyReceiver;
import com.nexachat.notification.ui.ChatBubbleActivity;
import com.nexachat.notification.ui.NotificationOpenActivity;
/**
 * Posts per-conversation alerts upgraded with {@link NotificationCompat.MessagingStyle}, inline
 * {@link RemoteInput} quick reply, long-lived dynamic shortcuts, and Android Chat Bubbles
 * (API 30–36), while keeping lockscreen {@code setPublicVersion} content privacy-safe.
 */
@Singleton
public final class MessageNotifications {
    public static final String LEGACY_CHANNEL_ID = "messages";
    public static final String CHANNEL_MESSAGES_V2 = "messages_v2";
    private static final int MAX_MESSAGING_STYLE_TURNS = 8;

    private final Context context;
    @Nullable private final ConversationDao conversationDao;
    @Nullable private final MessageDao messageDao;
    @Nullable private final ConversationShortcuts shortcuts;

    @VisibleForTesting
    public MessageNotifications(@NonNull Context context) {
        this(context, null, null, null);
    }

    @Inject
    public MessageNotifications(
            @ApplicationContext @NonNull Context context,
            @Nullable ConversationDao conversationDao,
            @Nullable MessageDao messageDao,
            @Nullable ConversationShortcuts shortcuts) {
        this.context = context.getApplicationContext();
        this.conversationDao = conversationDao;
        this.messageDao = messageDao;
        this.shortcuts = shortcuts;
    }

    private String activeChannelId() {
        return HardeningFlags.messagesChannelV2Enabled() ? CHANNEL_MESSAGES_V2 : LEGACY_CHANNEL_ID;
    }

    public boolean isEnabled() {
        Context localized = localized();
        ensureChannel(localized);
        if (!NotificationManagerCompat.from(localized).areNotificationsEnabled()) return false;
        if (Build.VERSION.SDK_INT >= 33
                && ContextCompat.checkSelfPermission(localized, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        NotificationManager manager = localized.getSystemService(NotificationManager.class);
        NotificationChannel channel = manager == null ? null : manager.getNotificationChannel(activeChannelId());
        return channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    public boolean show(@NonNull NotificationWorkRequest request) {
        if (!isEnabled()) return false;
        return postConversationNotification(request, null);
    }

    /** Appends the user's inline quick reply to the active notification to clear the spinner cleanly. */
    public void updateAfterQuickReply(
            @NonNull NotificationWorkRequest request, @NonNull String sentReplyText) {
        if (!isEnabled() || sentReplyText.isBlank()) {
            return;
        }
        postConversationNotification(request, sentReplyText);
    }

    /** Rebuilds the notification without appending a reply the outbox rejected or paused. */
    public void refreshAfterQuickReplyFailure(@NonNull NotificationWorkRequest request) {
        if (!isEnabled()) {
            return;
        }
        postConversationNotification(request, null);
    }

    private boolean postConversationNotification(
            @NonNull NotificationWorkRequest request, @Nullable String appendedSelfReply) {
        Context localized = localized();
        int notificationId = notificationId(request.getRecipientId(), request.getConversationId());
        ConversationEntity conversation = conversationDao == null
                ? null : conversationDao.byIdSync(request.getConversationId());
        List<MessageEntity> recentTurns = loadRecentTurns(
                request, conversation, appendedSelfReply);

        String title = resolveConversationTitle(localized, conversation);
        boolean isGroup = isGroupConversation(conversation);
        String avatarUrl = resolveConversationAvatar(conversation);
        IconCompat peerIcon = shortcuts != null
                ? shortcuts.pushConversationShortcutSync(
                        request.getRecipientId(),
                        request.getSessionEpoch(),
                        request.getConversationId(),
                        title,
                        avatarUrl,
                        isGroup)
                : IconCompat.createWithResource(
                        localized, isGroup ? R.drawable.ic_people : R.drawable.ic_person_outline);

        Notification notification = buildMessageNotification(
                localized,
                request,
                conversation,
                recentTurns,
                peerIcon,
                notificationId,
                appendedSelfReply,
                Build.VERSION.SDK_INT,
                HardeningFlags.bubblesEnabled());
        // Shortcut avatar loading can block while an activity starts. Keep inline
        // reply acknowledgement working on the notification the user acted on.
        try {
            NotificationManagerCompat.from(localized).notify(notificationId, notification);
            return true;
        } catch (SecurityException permissionRevoked) {
            return false;
        } catch (IllegalArgumentException bubbleRejected) {
            if (!HardeningFlags.bubblesEnabled()) {
                return false;
            }
            Notification fallback = buildMessageNotification(
                    localized,
                    request,
                    conversation,
                    recentTurns,
                    peerIcon,
                    notificationId,
                    appendedSelfReply,
                    Build.VERSION.SDK_INT,
                    false);
            try {
                NotificationManagerCompat.from(localized).notify(notificationId, fallback);
                return true;
            } catch (SecurityException | IllegalArgumentException failed) {
                return false;
            }
        }
    }

    private List<MessageEntity> loadRecentTurns(
            @NonNull NotificationWorkRequest request,
            @Nullable ConversationEntity conversation,
            @Nullable String appendedSelfReply) {
        if (messageDao == null) {
            return List.of();
        }
        long watermark = recentTurnsWatermark(
                request.getSequence(),
                conversation == null ? 0L : conversation.getLastMessageSeq(),
                appendedSelfReply != null);
        List<MessageEntity> descending = messageDao.recentVisibleInTransaction(
                request.getConversationId(), watermark, MAX_MESSAGING_STYLE_TURNS);
        if (descending == null || descending.isEmpty()) {
            return List.of();
        }
        List<MessageEntity> chronological = new ArrayList<>(descending);
        Collections.reverse(chronological);
        return chronological;
    }

    /**
     * Quick-reply acknowledgements rebuild from the notification's original
     * sequence, but must not drop messages that arrived while the reply was in
     * flight; use the newer conversation watermark for that rebuild only.
     */
    static long recentTurnsWatermark(
            long requestSequence, long conversationLastSequence, boolean appendedReply) {
        long base = requestSequence > 0L ? requestSequence : Long.MAX_VALUE;
        return appendedReply && conversationLastSequence > base
                ? conversationLastSequence : base;
    }

    @VisibleForTesting
    @NonNull
    public Notification buildMessageNotification(
            @NonNull NotificationWorkRequest request,
            @Nullable ConversationEntity conversation,
            @NonNull List<MessageEntity> chronologicalTurns,
            @NonNull IconCompat bubbleIcon,
            int notificationId,
            @Nullable String appendedSelfReply,
            int sdkInt,
            boolean bubblesFlagEnabled) {
        return buildMessageNotification(
                localized(), request, conversation, chronologicalTurns, bubbleIcon,
                notificationId, appendedSelfReply, sdkInt, bubblesFlagEnabled);
    }

    @NonNull
    private Notification buildMessageNotification(
            @NonNull Context context,
            @NonNull NotificationWorkRequest request,
            @Nullable ConversationEntity conversation,
            @NonNull List<MessageEntity> chronologicalTurns,
            @NonNull IconCompat bubbleIcon,
            int notificationId,
            @Nullable String appendedSelfReply,
            int sdkInt,
            boolean bubblesFlagEnabled) {
        String conversationTitle = resolveConversationTitle(context, conversation);
        boolean isGroup = isGroupConversation(conversation);
        String channelId = activeChannelId();

        Person mePerson = new Person.Builder()
                .setKey(request.getRecipientId())
                .setName(context.getString(R.string.notification_person_me))
                .build();
        NotificationCompat.MessagingStyle style = new NotificationCompat.MessagingStyle(mePerson)
                .setConversationTitle(conversationTitle)
                .setGroupConversation(isGroup);

        if (chronologicalTurns.isEmpty()) {
            Person peer = new Person.Builder()
                    .setKey("conv:" + request.getConversationId())
                    .setName(conversationTitle)
                    .setIcon(bubbleIcon)
                    .build();
            style.addMessage(
                    context.getString(R.string.message_notification_generic),
                    System.currentTimeMillis(),
                    peer);
        } else {
            for (MessageEntity turn : chronologicalTurns) {
                boolean mine = request.getRecipientId().equals(turn.getSenderId());
                Person author = mine ? mePerson : senderPerson(turn, conversationTitle, isGroup, bubbleIcon);
                style.addMessage(formatSnippet(context, turn), Math.max(0L, turn.getCreatedAt()), author);
            }
        }
        if (appendedSelfReply != null && !appendedSelfReply.isBlank()) {
            style.addMessage(appendedSelfReply, System.currentTimeMillis(), mePerson);
        }

        Notification publicGeneric = new NotificationCompat.Builder(context, channelId)
                .setSmallIcon(R.drawable.ic_chat_bubble_outline)
                .setContentTitle(context.getString(R.string.message_notification_title))
                .setContentText(context.getString(R.string.message_notification_generic))
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .build();

        RemoteInput remoteInput = new RemoteInput.Builder(QuickReplyReceiver.KEY_TEXT_REPLY)
                .setLabel(context.getString(R.string.notification_reply_hint))
                .build();
        NotificationCompat.Action quickReplyAction = new NotificationCompat.Action.Builder(
                R.drawable.ic_send,
                context.getString(R.string.notification_reply),
                quickReplyPendingIntent(request, notificationId, sdkInt))
                .addRemoteInput(remoteInput)
                .setAllowGeneratedReplies(true)
                .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                .build();

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, channelId)
                .setSmallIcon(R.drawable.ic_chat_bubble_outline)
                .setStyle(style)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicGeneric)
                .setOnlyAlertOnce(appendedSelfReply != null)
                .setAutoCancel(true)
                .setShortcutId(ConversationShortcuts.shortcutId(request.getConversationId()))
                .setLocusId(new LocusIdCompat(request.getConversationId()))
                .setContentIntent(contentIntent(request, notificationId, sdkInt))
                .addAction(quickReplyAction);

        if (isBubbleEligible(sdkInt, bubblesFlagEnabled)) {
            PendingIntent bubbleIntent = bubblePendingIntent(request, notificationId, sdkInt);
            NotificationCompat.BubbleMetadata bubble =
                    new NotificationCompat.BubbleMetadata.Builder(bubbleIntent, bubbleIcon)
                            .setDesiredHeightResId(R.dimen.bubble_desired_height)
                            .setAutoExpandBubble(false)
                            .setSuppressNotification(false)
                            .build();
            builder.setBubbleMetadata(bubble);
        }

        return builder.build();
    }

    private Person senderPerson(
            @NonNull MessageEntity turn,
            @NonNull String conversationTitle,
            boolean isGroup,
            @NonNull IconCompat conversationIcon) {
        String name = turn.getSenderDisplayName() != null && !turn.getSenderDisplayName().isBlank()
                ? turn.getSenderDisplayName()
                : conversationTitle;
        Person.Builder builder = new Person.Builder()
                .setKey(turn.getSenderId())
                .setName(name);
        if (!isGroup) {
            builder.setIcon(conversationIcon);
        }
        return builder.build();
    }

    private static boolean isGroupConversation(@Nullable ConversationEntity conversation) {
        return conversation != null && "GROUP".equalsIgnoreCase(conversation.getType());
    }

    @Nullable
    private static String resolveConversationAvatar(@Nullable ConversationEntity conversation) {
        if (conversation == null) {
            return null;
        }
        return conversation.getAvatarUrl() != null
                ? conversation.getAvatarUrl()
                : conversation.getOtherUserAvatar();
    }

    private String resolveConversationTitle(
            @NonNull Context context, @Nullable ConversationEntity conversation) {
        if (conversation == null) {
            return context.getString(R.string.message_notification_title);
        }
        String display = conversation.getTitle();
        if (display == null || display.isBlank()) {
            display = conversation.getOtherUserName();
        }
        return display == null || display.isBlank()
                ? context.getString(R.string.message_notification_title)
                : display;
    }

    private CharSequence formatSnippet(
            @NonNull Context context, @NonNull MessageEntity message) {
        if (message.isEncrypted() && message.isDecryptFailed()) {
            return context.getString(R.string.notification_snippet_encrypted);
        }
        String type = message.getType();
        if ("IMAGE".equalsIgnoreCase(type)) {
            return context.getString(R.string.notification_snippet_photo);
        }
        if ("VIDEO".equalsIgnoreCase(type)) {
            return context.getString(R.string.notification_snippet_video);
        }
        if ("VOICE".equalsIgnoreCase(type) || "AUDIO".equalsIgnoreCase(type)) {
            return context.getString(R.string.notification_snippet_voice);
        }
        if ("FILE".equalsIgnoreCase(type)) {
            return context.getString(R.string.notification_snippet_file);
        }
        String content = message.getContent();
        return content == null || content.isBlank()
                ? context.getString(R.string.message_notification_generic)
                : content;
    }

    public static int notificationId(String recipientId, String conversationId) {
        return stableId("message:" + recipientId + ":" + conversationId);
    }

    @VisibleForTesting
    public static int interactivePendingIntentFlags(int sdkInt) {
        return sdkInt >= Build.VERSION_CODES.S
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
    }

    @VisibleForTesting
    public static int staticPendingIntentFlags(int sdkInt) {
        return PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
    }

    /**
     * Android 12+ rejects BubbleMetadata PendingIntents marked FLAG_IMMUTABLE with
     * IllegalArgumentException ("PendingIntents attached to bubbles must be mutable").
     * The wrapped Intent targets the non-exported ChatBubbleActivity explicitly.
     */
    @VisibleForTesting
    public static int bubblePendingIntentFlags(int sdkInt) {
        return interactivePendingIntentFlags(sdkInt);
    }

    @VisibleForTesting
    public static boolean isBubbleEligible(int sdkInt, boolean bubblesFlagEnabled) {
        return bubblesFlagEnabled && sdkInt >= Build.VERSION_CODES.R;
    }

    public void dismissForSessionEnd() {
        dismissChannel(context, CHANNEL_MESSAGES_V2);
        dismissChannel(context, LEGACY_CHANNEL_ID);
    }

    public static void dismissChannel(Context context, String channelId) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        try {
            StatusBarNotification[] alerts = manager.getActiveNotifications();
            if (alerts == null) return;
            for (StatusBarNotification alert : alerts) {
                if (channelId.equals(alert.getNotification().getChannelId())) {
                    manager.cancel(alert.getTag(), alert.getId());
                }
            }
        } catch (SecurityException unavailable) {
        }
    }

    private PendingIntent contentIntent(
            NotificationWorkRequest request, int requestCode, int sdkInt) {
        Intent intent = new Intent(context, NotificationOpenActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        request.putInIntent(intent);
        return PendingIntent.getActivity(
                context, requestCode, intent, staticPendingIntentFlags(sdkInt));
    }

    private PendingIntent quickReplyPendingIntent(
            NotificationWorkRequest request, int requestCode, int sdkInt) {
        Intent intent = new Intent(context, QuickReplyReceiver.class)
                .setAction(QuickReplyReceiver.ACTION_QUICK_REPLY);
        request.putInIntent(intent);
        return PendingIntent.getBroadcast(
                context, requestCode ^ 0x10203, intent, interactivePendingIntentFlags(sdkInt));
    }

    private PendingIntent bubblePendingIntent(
            NotificationWorkRequest request, int requestCode, int sdkInt) {
        Intent intent = new Intent(context, ChatBubbleActivity.class)
                .setAction(Intent.ACTION_VIEW);
        request.putInIntent(intent);
        return PendingIntent.getActivity(
                context, requestCode ^ 0x40506, intent, bubblePendingIntentFlags(sdkInt));
    }

    public static int stableId(String value) {
        int result = value.hashCode() & 0x7fffffff;
        return result == 0 ? 1 : result;
    }

    private void ensureChannel(@NonNull Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        if (!HardeningFlags.messagesChannelV2Enabled()) {
            ensureLegacyChannel(context, manager, LEGACY_CHANNEL_ID);
            return;
        }
        migrateLegacyChannel(context, manager, CHANNEL_MESSAGES_V2, LEGACY_CHANNEL_ID);
    }

    private static void ensureLegacyChannel(
            @NonNull Context context, @NonNull NotificationManager manager,
            @NonNull String channelId) {
        if (manager.getNotificationChannel(channelId) != null) return;
        NotificationChannel channel = new NotificationChannel(
                channelId,
                context.getString(R.string.message_notification_channel),
                NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription(context.getString(R.string.message_notification_channel_description));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            channel.setAllowBubbles(true);
        }
        manager.createNotificationChannel(channel);
    }

    /**
     * Creates {@code channelId} once, preserving legacy channel choices
     * (silent/low, custom sound, vibration, lockscreen visibility, badge,
     * bubbles) instead of overriding them with loud defaults, then removes the
     * legacy channel. Exposed package-private with explicit ids so instrumented
     * tests can exercise the real Android channel store without colliding with
     * tombstoned production channels.
     */
    @VisibleForTesting
    static void migrateLegacyChannel(
            @NonNull Context context, @NonNull NotificationManager manager,
            @NonNull String channelId, @NonNull String legacyId) {
        NotificationChannel existingV2 = manager.getNotificationChannel(channelId);
        NotificationChannel legacy = manager.getNotificationChannel(legacyId);
        if (existingV2 == null) {
            int importance = legacy == null
                    ? NotificationManager.IMPORTANCE_HIGH
                    : legacy.getImportance();
            NotificationChannel v2 = new NotificationChannel(
                    channelId,
                    context.getString(R.string.message_notification_channel),
                    importance);
            v2.setDescription(context.getString(R.string.message_notification_channel_description));
            if (legacy == null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    v2.setAllowBubbles(true);
                }
                v2.enableVibration(true);
            } else {
                android.net.Uri sound = legacy.getSound();
                android.media.AudioAttributes attributes = legacy.getAudioAttributes();
                if (sound == null) {
                    v2.setSound(null, null);
                } else if (attributes != null) {
                    v2.setSound(sound, attributes);
                }
                v2.enableVibration(legacy.shouldVibrate());
                long[] pattern = legacy.getVibrationPattern();
                if (pattern != null) v2.setVibrationPattern(pattern);
                v2.setLockscreenVisibility(legacy.getLockscreenVisibility());
                v2.setShowBadge(legacy.canShowBadge());
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    v2.setAllowBubbles(Build.VERSION.SDK_INT != Build.VERSION_CODES.Q
                            || legacy.canBubble());
                }
            }
            manager.createNotificationChannel(v2);
        } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && !existingV2.canBubble()) {
            // Android 10 honours the app-set bubble flag; API 30+ governs bubbles
            // from system settings and ignores re-setting allowBubbles.
            existingV2.setAllowBubbles(true);
            manager.createNotificationChannel(existingV2);
        }
        if (legacy != null) {
            manager.deleteNotificationChannel(legacyId);
        }
    }

    @NonNull
    private Context localized() {
        return NotificationChannelLabels.localizedContext(context);
    }
}
