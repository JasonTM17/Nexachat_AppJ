package com.nexachat.feature.inbox.adapter;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.R;
import com.nexachat.call.ui.CallLogResourceResolver;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.data.support.ContactDirectory;
import com.nexachat.feature.chat.model.SharedContentUi;
import com.nexachat.feature.chat.system.SystemEventFormatter;
import com.nexachat.feature.inbox.model.CallPreviewDirection;
import com.nexachat.feature.inbox.model.InboxPreviewKind;

/**
 * Resolves preview text for Android inbox rows.
 */
public final class ConversationPreviewHelper {

    private ConversationPreviewHelper() {
    }

    @NonNull
    public static String previewText(
            @NonNull Context context,
            @NonNull ConversationSummary conversation,
            @Nullable String currentUserId
    ) {
        return previewText(context, conversation, currentUserId, null);
    }

    @NonNull
    public static String previewText(
            @NonNull Context context,
            @NonNull ConversationSummary conversation,
            @Nullable String currentUserId,
            @Nullable String composerDraft
    ) {
        return previewText(context, conversation, currentUserId, composerDraft,
                ContactDirectory.empty());
    }

    @NonNull
    public static String previewText(
            @NonNull Context context,
            @NonNull ConversationSummary conversation,
            @Nullable String currentUserId,
            @Nullable String composerDraft,
            @NonNull ContactDirectory directory
    ) {
        if (composerDraft != null && !composerDraft.isBlank()) {
            return context.getString(
                    R.string.inbox_preview_draft, clipDraft(composerDraft));
        }
        if (conversation.getLastMessageDeleted()) {
            return context.getString(R.string.message_deleted);
        }
        if (conversation.isLastMessageEncrypted()) {
            return context.getString(R.string.e2ee_message_placeholder);
        }
        String raw = conversation.getLastMessageContent();
        InboxPreviewKind typeKind = kindFromType(conversation.getLastMessageType());
        if (raw == null || raw.isBlank()) {
            // Media uploaded by older/third-party clients can arrive without
            // a caption or filename. The persisted type is still actionable;
            // hiding the preview would also make the unread badge float over
            // the timestamp because the row's preview line is GONE.
            String typedPreview = previewLabel(context, typeKind);
            return typedPreview.isEmpty()
                    ? "" : withSenderPrefix(context, conversation, typedPreview, currentUserId,
                            directory);
        }
        InboxPreviewKind kind = InboxPreviewKind.fromContent(raw);
        if (kind == InboxPreviewKind.CALL) {
            CallLogResourceResolver.ResolvedCallLog callLog = CallLogResourceResolver.fromSystemMessage(
                    raw,
                    CallPreviewDirection.isOutgoing(raw, currentUserId)
            );
            return withSenderPrefix(
                    context,
                    conversation,
                    context.getString(callLog.getResourceId(), callLog.getArguments()),
                    currentUserId,
                    directory);
        }
        if ("SYSTEM".equals(conversation.getLastMessageType())) {
            // Server event lines arrive in English; localize them instead of
            // showing raw text or a redundant "Sender: Sender did X" prefix.
            return SystemEventFormatter.format(context, raw, false).toString();
        }
        if (typeKind != null) {
            kind = typeKind;
        }
        String preview = previewLabel(context, kind);
        if (preview.isEmpty()) {
            // Shared location/contact arrive as text tokens; the row shows
            // their localized summary, never the wire format.
            preview = SharedContentUi.previewText(context, raw);
        }
        return withSenderPrefix(context, conversation, preview, currentUserId, directory);
    }

    @NonNull
    private static String previewLabel(@NonNull Context context, @Nullable InboxPreviewKind kind) {
        if (kind == InboxPreviewKind.PHOTO) {
            return context.getString(R.string.inbox_preview_photo);
        }
        if (kind == InboxPreviewKind.VOICE) {
            return context.getString(R.string.inbox_preview_voice);
        }
        if (kind == InboxPreviewKind.FILE) {
            return context.getString(R.string.inbox_preview_file);
        }
        return "";
    }

    /** True when the conversation's last message is a missed-call log line. */
    public static boolean isMissedCall(
            @NonNull ConversationSummary conversation,
            @Nullable String currentUserId
    ) {
        if (conversation.getLastMessageDeleted() || conversation.isLastMessageEncrypted()) {
            return false;
        }
        String raw = conversation.getLastMessageContent();
        if (raw == null || InboxPreviewKind.fromContent(raw) != InboxPreviewKind.CALL) {
            return false;
        }
        return CallLogResourceResolver.fromSystemMessage(
                raw, CallPreviewDirection.isOutgoing(raw, currentUserId)).isMissed();
    }

    @NonNull
    public static InboxPreviewKind previewKind(@NonNull ConversationSummary conversation) {
        if (conversation.getLastMessageDeleted()) {
            return InboxPreviewKind.TEXT;
        }
        InboxPreviewKind contentKind = InboxPreviewKind.fromContent(conversation.getLastMessageContent());
        if (contentKind == InboxPreviewKind.CALL) {
            return contentKind;
        }
        InboxPreviewKind typeKind = kindFromType(conversation.getLastMessageType());
        return typeKind != null ? typeKind : contentKind;
    }

    /**
     * Maps a persisted server message type to a preview kind. Returns null when
     * the type is absent or carries no media meaning ({@code TEXT}, unknown);
     * {@code SYSTEM} is handled separately by the formatter branch.
     */
    @Nullable
    private static InboxPreviewKind kindFromType(@Nullable String type) {
        if (type == null) {
            return null;
        }
        switch (type) {
            case "IMAGE":
            case "VIDEO":
                return InboxPreviewKind.PHOTO;
            case "AUDIO":
                return InboxPreviewKind.VOICE;
            case "FILE":
                return InboxPreviewKind.FILE;
            default:
                return null;
        }
    }

    @NonNull
    static String clipDraft(@NonNull String draft) {
        String clipped = draft.trim().replaceAll("\\s+", " ");
        return clipped.length() > 80 ? clipped.substring(0, 80) : clipped;
    }

    @NonNull
    private static String withGroupSender(
            @NonNull ConversationSummary conversation,
            @NonNull String preview,
            @NonNull ContactDirectory directory) {
        String sender = conversation.getLastMessageSenderName();
        if (!conversation.isGroup() || sender == null || sender.isBlank() || preview.isBlank()) {
            return preview;
        }
        String label = directory.labelFor(conversation.getLastMessageSenderId(), sender);
        return (label.isBlank() ? sender : label) + ": " + preview;
    }

    /**
     * Applies the caller's own {@code You:}/{@code Bạn:} prefix (matching Web)
     * when the last message is theirs, otherwise keeps the group sender label
     * for other members. Direct peers stay unprefixed like Web.
     */
    @NonNull
    private static String withSenderPrefix(
            @NonNull Context context,
            @NonNull ConversationSummary conversation,
            @NonNull String preview,
            @Nullable String currentUserId,
            @NonNull ContactDirectory directory) {
        if (preview.isBlank()) {
            return preview;
        }
        if (isOwnLastMessage(conversation, currentUserId)) {
            return context.getString(R.string.inbox_preview_you, preview);
        }
        return withGroupSender(conversation, preview, directory);
    }

    private static boolean isOwnLastMessage(
            @NonNull ConversationSummary conversation,
            @Nullable String currentUserId) {
        if (currentUserId == null || currentUserId.isBlank()) {
            return false;
        }
        String senderId = conversation.getLastMessageSenderId();
        return senderId != null && currentUserId.equals(senderId);
    }

    @NonNull
    public static String displayTitle(@NonNull Context context, @NonNull ConversationSummary conversation) {
        return displayTitle(context, conversation, ContactDirectory.empty());
    }

    @NonNull
    public static String displayTitle(
            @NonNull Context context,
            @NonNull ConversationSummary conversation,
            @NonNull ContactDirectory directory) {
        String name = conversation.isGroup()
                ? conversation.getDisplayName()
                : directory.labelFor(conversation.getOtherUserId(), conversation.getDisplayName());
        if (name == null || name.isBlank()) {
            return context.getString(R.string.chat_title);
        }
        return name;
    }
}
