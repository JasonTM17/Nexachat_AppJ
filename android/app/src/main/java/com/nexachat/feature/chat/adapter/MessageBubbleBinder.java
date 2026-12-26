package com.nexachat.feature.chat.adapter;

import com.nexachat.feature.safety.ui.SafetyWarningView;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.UnderlineSpan;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewStub;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.IdRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import androidx.core.widget.TextViewCompat;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ViewModelStoreOwner;
import com.nexachat.res.QuantityStrings;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.signature.ObjectKey;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.progressindicator.CircularProgressIndicator;
import com.nexachat.R;
import com.nexachat.core.ui.support.PreviewText;
import com.nexachat.core.ui.components.AvatarColors;
import com.nexachat.core.ui.components.AvatarView;
import com.nexachat.feature.chat.model.SharedContent;
import com.nexachat.feature.chat.model.SharedContentUi;
import com.nexachat.feature.chat.sticker.model.StickerCatalog;
import com.nexachat.feature.chat.sticker.model.StickerPack;
import com.nexachat.feature.chat.system.SystemEventFormatter;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.media.AttachmentBlurHashRegistry;
import com.nexachat.core.media.BlurHashCache;
import com.nexachat.core.media.ImageAttachmentBinding;
import com.nexachat.core.media.VideoThumbnailLoader;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.MessageMention;
import com.nexachat.feature.chat.link.LinkPreviewRepository;
import com.nexachat.core.ui.policy.MessageUiRules;
import com.nexachat.core.ui.components.MessageGroupPosition;
import com.nexachat.core.ui.support.ReactionPicker;
import com.nexachat.data.model.ChatColor;
import com.nexachat.data.support.ContactDirectory;
import com.nexachat.data.support.GroupMember;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.model.DeliveryStatus;
import com.nexachat.data.support.ReactionChip;
import com.nexachat.feature.chat.model.ChatBubbleColors;
import com.nexachat.feature.chat.model.ChatBubbleRules;
import com.nexachat.feature.chat.model.GroupReceiptRules;
import com.nexachat.feature.chat.model.MentionPillColors;
import com.nexachat.feature.chat.model.ReceiptSummary;
import com.nexachat.feature.chat.ui.MessageActionListener;
import com.nexachat.feature.feed.model.ShortVideoLinks;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.function.Function;

/**
 * Binds a {@link MessageListItem} message row onto the B1 bubble layouts.
 */
public final class MessageBubbleBinder {

    private static final ImageAttachmentBinding<Drawable> IMAGE_BINDING =
            new ImageAttachmentBinding<>();
    /** Sender-name hues mirror the avatar palette (deep day ink, light night ink). */
    private static final int[] SENDER_NAME_COLORS = {
            R.color.sender_indigo,
            R.color.sender_blue,
            R.color.sender_cyan,
            R.color.sender_teal,
            R.color.sender_emerald,
            R.color.sender_amber,
            R.color.sender_rose,
            R.color.sender_purple
    };

    private final DateFormat timeFormat;
    @Nullable private String currentUserId;
    /** Outgoing bubble colour picked in Profile; plum until the view model pushes one. */
    @NonNull private ChatColor chatColor = ChatColor.DEFAULT;
    /** While non-zero, a conversation-level send pause is in force: rows the
     *  pause itself failed show this short reason instead of the retry label
     *  and taps do not retry; ordinary FAILED rows keep their own copy. */
    @StringRes private int pausedFailReasonRes;
    @Nullable private String peerSeenName;
    @Nullable private String peerSeenAvatarUrl;
    private final java.util.Map<String, GroupMember> groupMembers = new java.util.HashMap<>();
    @NonNull private ContactDirectory contactDirectory = ContactDirectory.empty();

    void setContactDirectory(@NonNull ContactDirectory directory) {
        contactDirectory = directory == null ? ContactDirectory.empty() : directory;
    }

    void setGroupMembers(@NonNull List<GroupMember> members) {
        groupMembers.clear();
        for (GroupMember member : members) groupMembers.put(member.getUserId(), member);
    }
    private boolean groupChat;
    private boolean wallpaperActive;
    private boolean e2eeEnabled;
    @Nullable
    private final Function<String, ChatMessage> resolveOriginal;
    @Nullable
    private final MessageActionListener actionListener;
    @Nullable
    private final LifecycleOwner voiceLifecycleOwner;
    @Nullable
    private final ViewModelStoreOwner voiceStoreOwner;
    private final MessageBubbleLayoutBinder layoutBinder = new MessageBubbleLayoutBinder();
    private final ChatRenderCache renderCache = new ChatRenderCache();

    ChatRenderCache renderCacheForTest() {
        return renderCache;
    }

    public MessageBubbleBinder(
            @NonNull DateFormat timeFormat,
            @Nullable Function<String, ChatMessage> resolveOriginal,
            @Nullable MessageActionListener actionListener
    ) {
        this(timeFormat, resolveOriginal, actionListener, null, null);
    }

    public MessageBubbleBinder(
            @NonNull DateFormat timeFormat,
            @Nullable Function<String, ChatMessage> resolveOriginal,
            @Nullable MessageActionListener actionListener,
            @Nullable LifecycleOwner voiceLifecycleOwner,
            @Nullable ViewModelStoreOwner voiceStoreOwner
    ) {
        this.timeFormat = timeFormat;
        this.resolveOriginal = resolveOriginal;
        this.actionListener = actionListener;
        this.voiceLifecycleOwner = voiceLifecycleOwner;
        this.voiceStoreOwner = voiceStoreOwner;
    }

    public void setCurrentUserId(@Nullable String userId) {
        currentUserId = userId;
        renderCache.invalidate();
    }

    /** Applies the user-selected outgoing bubble colour on the next bind. */
    public void setChatColor(@NonNull ChatColor color) {
        chatColor = color;
        renderCache.invalidate();
    }

    /** Tracks whether the chat currently displays a custom or preset wallpaper behind borderless rows. */
    public void setWallpaperActive(boolean active) { wallpaperActive = active; }

    /** Tracks the conversation E2EE state so pending outbox rows stay off third-party map tiles. */
    public void setE2eeEnabled(boolean enabled) { e2eeEnabled = enabled; }

    /** Sets the failure reason shown on FAILED rows while sends are paused, or 0. */
    public void setPausedFailReason(@StringRes int reasonRes) {
        pausedFailReasonRes = reasonRes;
    }

    public void setPeerSeenProfile(
            @Nullable String peerName, @Nullable String peerAvatarUrl, boolean isGroup) {
        this.peerSeenName = peerName;
        this.peerSeenAvatarUrl = peerAvatarUrl;
        this.groupChat = isGroup;
    }

    /** Replaces the per-message translation states bound on the next pass. */
    public void setTranslations(
            @NonNull java.util.Map<String, com.nexachat.feature.chat.viewmodel.TranslationUiState> next) {
        translations = next;
    }

    /** Retry callback for failed translations, keyed by message id. */
    public void setTranslationRetry(
            @Nullable Function<String, Boolean> onRetry) {
        translationRetry = onRetry;
    }

    /** Supplies the shared OpenGraph repository so plaintext bubbles can render link previews. */
    public void setLinkPreviewRepository(@Nullable LinkPreviewRepository repository) {
        linkPreviews.setRepository(repository);
    }

    @NonNull private java.util.Map<String, com.nexachat.feature.chat.viewmodel.TranslationUiState>
            translations = java.util.Map.of();
    private final java.util.Set<String> announcedTranslationIds = new java.util.HashSet<>();
    @Nullable private Function<String, Boolean> translationRetry;
    private final MessageLinkPreviewBinder linkPreviews =
            new MessageLinkPreviewBinder(this::sharedCardPalette, this::forwardMessageLongPress);

    /**
     * Renders the translation block under the message body. LOADING shows the
     * spinner, READY shows the secondary-styled translation with a
     * "Translated from X" caption, and ERROR shows a retryable error row.
     * The block hides entirely when no state is present.
     */
    private void bindTranslation(@NonNull View root, @NonNull ChatMessage message) {
        MessageRowViews views = MessageRowViews.of(root);
        View block = views.translationBlock;
        com.nexachat.feature.chat.viewmodel.TranslationUiState state = translations.get(message.getId());
        if (state == null || message.isDeleted() || message.isEncrypted()) {
            announcedTranslationIds.remove(message.getId());
            if (block != null) {
                block.setVisibility(View.GONE);
            }
            return;
        }
        if (block == null) {
            block = inflateStub(root, R.id.translationStub);
            if (block == null) {
                return;
            }
            views.bindTranslationBlock(block);
        }
        block.setVisibility(View.VISIBLE);
        TextView caption = views.translationCaption;
        View progress = views.translationProgress;
        TextView text = views.translationText;
        View errorRow = views.translationErrorRow;
        TextView errorText = views.translationErrorText;
        TextView retryText = views.translationRetry;
        ImageView icon = views.translationIcon;
        View divider = views.translationDivider;

        android.content.Context context = root.getContext();
        boolean isOutgoing = message.getMine();
        int secondaryColor;
        int primaryTextColor;
        int dividerColor;
        int errorColor;
        int retryColor;
        if (isOutgoing) {
            int onBubble = renderCache.colorResource(context, R.color.chat_bubble_outgoing_text);
            secondaryColor = ColorUtils.setAlphaComponent(onBubble, 204);
            primaryTextColor = onBubble;
            dividerColor = ColorUtils.setAlphaComponent(onBubble, 64);
            errorColor = onBubble;
            retryColor = onBubble;
        } else {
            secondaryColor = resolveThemeColor(context,
                    com.google.android.material.R.attr.colorOnSurfaceVariant);
            primaryTextColor = secondaryColor;
            dividerColor = resolveThemeColor(context,
                    com.google.android.material.R.attr.colorOutlineVariant);
            errorColor = resolveThemeColor(context,
                    androidx.appcompat.R.attr.colorError);
            retryColor = resolveThemeColor(context,
                    androidx.appcompat.R.attr.colorPrimary);
        }
        if (divider != null) divider.setBackgroundColor(dividerColor);
        if (icon != null) icon.setImageTintList(renderCache.colorStateList(secondaryColor));
        caption.setTextColor(secondaryColor);
        text.setTextColor(primaryTextColor);
        if (progress instanceof android.widget.ProgressBar progressBar) {
            progressBar.setIndeterminateTintList(renderCache.colorStateList(primaryTextColor));
        }
        errorText.setTextColor(errorColor);
        if (retryText != null) {
            retryText.setTextColor(retryColor);
        }

        switch (state.getStatus()) {
            case LOADING -> {
                announcedTranslationIds.remove(message.getId());
                caption.setText(R.string.translation_loading);
                progress.setVisibility(View.VISIBLE);
                text.setVisibility(View.GONE);
                errorRow.setVisibility(View.GONE);
                progress.setContentDescription(
                        context.getString(R.string.translation_loading));
            }
            case READY -> {
                boolean sameLanguage =
                        isSameLanguageTranslation(state.getSourceLang(), state.getTargetLang());
                String captionText = context.getString(
                        readyCaptionRes(state.getSourceLang(), state.getTargetLang()),
                        languageName(context,
                                sameLanguage ? state.getTargetLang() : state.getSourceLang()));
                caption.setText(captionText);
                progress.setVisibility(View.GONE);
                text.setVisibility(sameLanguage ? View.GONE : View.VISIBLE);
                if (!sameLanguage) {
                    text.setText(state.getText());
                }
                errorRow.setVisibility(View.GONE);
                if (announcedTranslationIds.add(message.getId())) {
                    block.announceForAccessibility(captionText);
                }
            }
            case ERROR -> {
                announcedTranslationIds.remove(message.getId());
                String errorCode = state.getErrorCode();
                boolean canRetry = isRetryableTranslationError(errorCode);
                caption.setText(R.string.translation_failed);
                progress.setVisibility(View.GONE);
                text.setVisibility(View.GONE);
                errorRow.setVisibility(View.VISIBLE);
                if (canRetry) {
                    errorText.setText(errorLabel(errorCode));
                } else if ("AI_CONSENT_REQUIRED".equals(errorCode)) {
                    errorText.setText(context.getString(R.string.translation_error_consent,
                            context.getString(R.string.settings_ai_summary_consent_title)));
                } else {
                    errorText.setText(permanentTranslationErrorRes(errorCode));
                }
                if (retryText != null) {
                    retryText.setVisibility(canRetry ? View.VISIBLE : View.GONE);
                }
                errorRow.setContentDescription(canRetry ? context.getString(
                        R.string.translation_failed_retry_cd) : null);
                errorRow.setOnClickListener(canRetry ? v -> {
                    if (translationRetry != null) {
                        translationRetry.apply(message.getId());
                    }
                } : null);
                errorRow.setClickable(canRetry);
                errorRow.setFocusable(canRetry);
                forwardMessageLongPress(errorRow, message);
            }
        }
    }

    /**
     * Same-language results carry the source text back verbatim, so the block
     * shows only the "already written in" caption without the duplicated text.
     */
    static boolean isSameLanguageTranslation(@Nullable String sourceLang,
            @NonNull String targetLang) {
        return sourceLang != null && sourceLang.equalsIgnoreCase(targetLang);
    }

    @StringRes
    static int readyCaptionRes(@Nullable String sourceLang, @NonNull String targetLang) {
        return isSameLanguageTranslation(sourceLang, targetLang)
                ? R.string.translation_same_language
                : R.string.translation_caption;
    }

    static boolean isRetryableTranslationError(@Nullable String code) {
        return !"AI_CONSENT_REQUIRED".equals(code)
                && !"AI_OPTED_OUT".equals(code)
                && !"E2EE_AI_UNAVAILABLE".equals(code)
                && !"TRANSLATION_UNSUPPORTED".equals(code);
    }

    @StringRes
    static int permanentTranslationErrorRes(@Nullable String code) {
        if ("AI_OPTED_OUT".equals(code)) return R.string.translation_error_opted_out;
        if ("E2EE_AI_UNAVAILABLE".equals(code)) return R.string.translation_error_e2ee_unavailable;
        if ("TRANSLATION_UNSUPPORTED".equals(code)) return R.string.translation_error_unsupported;
        return R.string.translation_error_generic;
    }

    private static int errorLabel(@Nullable String code) {
        if ("RATE_LIMITED".equals(code)) return R.string.translation_error_rate_limited;
        if ("TIMEOUT".equals(code)) return R.string.translation_error_timeout;
        if ("NETWORK".equals(code) || "NETWORK_ERROR".equals(code))
            return R.string.translation_error_offline;
        return R.string.translation_error_generic;
    }

    /** Human-readable language name for the caption, with a code fallback. */
    private static String languageName(@NonNull android.content.Context context,
            @Nullable String code) {
        if (code == null) return "";
        return switch (code) {
            case "vi" -> context.getString(R.string.lang_vi);
            case "en" -> context.getString(R.string.lang_en);
            case "zh" -> context.getString(R.string.lang_zh);
            case "ja" -> context.getString(R.string.lang_ja);
            case "ko" -> context.getString(R.string.lang_ko);
            case "fr" -> context.getString(R.string.lang_fr);
            case "de" -> context.getString(R.string.lang_de);
            case "es" -> context.getString(R.string.lang_es);
            case "th" -> context.getString(R.string.lang_th);
            case "id" -> context.getString(R.string.lang_id);
            case "ru" -> context.getString(R.string.lang_ru);
            case "ar" -> context.getString(R.string.lang_ar);
            case "pt" -> context.getString(R.string.lang_pt);
            case "hi" -> context.getString(R.string.lang_hi);
            default -> code;
        };
    }

    public void bindMessageRow(@NonNull View root, @NonNull MessageListItem item) {
        bindMessageRow(MessageRowViews.of(root), item);
    }

    void bindMessageRow(@NonNull MessageRowViews views, @NonNull MessageListItem item) {
        View root = views.root;
        ChatMessage message = item.getMessage();
        if (message == null || item.getGroupPosition() == null) {
            return;
        }
        View bubble = views.bubble;
        if (bubble == null) {
            return;
        }
        layoutBinder.bind(root);
        applyRowSpacing(root, item.getGroupPosition());
        boolean systemMessage = MessageViewTypeMapper.isSystemMessage(message);
        boolean readable = !systemMessage && "TEXT".equals(message.getType()) && !message.isDecryptFailed()
                && !MessageUiRules.isTombstone(message.isDeleted(), message.getDeletedAtEpochMs());
        SafetyWarningView.bind(views.safetyWarning, readable ? message.getContent() : null);
        if (!systemMessage) {
            applyBubbleContentFrame(root, bubble);
        } else {
            root.setMinimumHeight(0);
        }
        boolean mentionedMe = shouldHighlightMentionBubble(message, currentUserId);
        if (systemMessage) {
            bubble.setBackgroundResource(R.drawable.bg_date_separator);
            bubble.setElevation(0f);
            applyBubbleColors(root.getContext(), bubble, message, item.isPulsing());
        } else {
            applyBubbleSurface(views, root.getContext(), bubble, item.getGroupPosition(),
                    message, item.isPulsing(), mentionedMe);
        }
        root.setBackground(null);

        wireGestures(views, message);
        bindSenderIdentity(views, item, message);

        bindReplyQuote(root, message);
        bindPrimaryContent(views, message, item.getGroupPosition(), item.isPulsing());
        bindTranslation(root, message);
        linkPreviews.bind(root, message);
        applyMessageTextColors(root, message, item.isPulsing());
        applyMentionHighlights(root, message, mentionedMe);
        applyShortVideoLinkBody(views, message);
        boolean mediaOnly = isMediaOnlyFrame(views, message, mentionedMe);
        bindMetaRow(root, message, item.isSeenReceipt(), item.isDeliveredReceipt(), item.isPulsing(),
                item.isStarred(), item.getReceiptSummary(), mediaOnly);
        hideMetaIfSharedTimestamp(views, item);
        bindReactions(views, message);
        applyMediaOnlyFrame(bubble, mediaOnly);
        if (!systemMessage) {
            // System notices are plain labels, never focus targets; every other
            // row is a clickable container whose merged announcement TalkBack
            // already composes from the children — the row description pins the
            // same parts for the flat sweep dump (#254, the #260 row pattern).
            root.setContentDescription(rowAccessibilityDescription(root));
        } else {
            root.setContentDescription(null);
        }
    }

    /** Rebinds only the section affected by a diff or adapter-state payload. */
    void bindPartial(
            @NonNull MessageRowViews views,
            @NonNull MessageListItem item,
            @NonNull MessageRowPayload payload) {
        ChatMessage message = item.getMessage();
        if (message == null || item.getGroupPosition() == null || views.bubble == null) {
            bindMessageRow(views, item);
            return;
        }
        switch (payload) {
            case TRANSLATION -> bindTranslation(views.root, message);
            case REACTIONS -> {
                bindReactions(views, message);
                refreshRowDescription(views.root, message);
            }
            case META -> bindMetaOnly(views, item, message);
            case STATUS -> bindStatusChrome(views, item, message);
            case EDITED -> bindEditedOnly(views, item, message);
            case DELETED -> bindDeletedOnly(views, item, message);
            case SENDER -> bindSenderMetaOnly(views, item, message);
            case COLORS -> bindChatColorOnly(views, item, message);
            case MENTIONS -> bindMentionsOnly(views, item, message);
            case LOCATION_PRIVACY -> bindLocationPrivacyOnly(views, message);
        }
    }

    private void refreshRowDescription(@NonNull View root, @NonNull ChatMessage message) {
        if (MessageViewTypeMapper.isSystemMessage(message)) {
            root.setContentDescription(null);
        } else {
            root.setContentDescription(rowAccessibilityDescription(root));
        }
    }

    private void hideMetaIfSharedTimestamp(@NonNull MessageRowViews views, @NonNull MessageListItem item) {
        if (item.sharesNextTimestamp()) {
            View meta = views.bubbleMeta;
            if (meta != null) meta.setVisibility(View.GONE);
        }
    }

    private void bindMetaOnly(
            @NonNull MessageRowViews views,
            @NonNull MessageListItem item,
            @NonNull ChatMessage message) {
        boolean mentionedMe = shouldHighlightMentionBubble(message, currentUserId);
        boolean mediaOnly = isMediaOnlyFrame(views, message, mentionedMe);
        bindMetaRow(views.root, message, item.isSeenReceipt(), item.isDeliveredReceipt(),
                item.isPulsing(), item.isStarred(), item.getReceiptSummary(), mediaOnly);
        hideMetaIfSharedTimestamp(views, item);
        refreshRowDescription(views.root, message);
    }

    private void bindStatusChrome(
            @NonNull MessageRowViews views,
            @NonNull MessageListItem item,
            @NonNull ChatMessage message) {
        View root = views.root;
        View bubble = views.bubble;
        if (bubble == null) return;
        android.content.Context context = root.getContext();
        boolean mentionedMe = shouldHighlightMentionBubble(message, currentUserId);
        boolean systemMessage = MessageViewTypeMapper.isSystemMessage(message);
        if (systemMessage) {
            bubble.setElevation(0f);
            applyBubbleColors(context, bubble, message, item.isPulsing());
        } else {
            applyBubbleSurface(views, context, bubble, item.getGroupPosition(), message,
                    item.isPulsing(), mentionedMe);
        }
        boolean mediaOnly = isMediaOnlyFrame(views, message, mentionedMe);
        if (!systemMessage) {
            if (isBorderlessStickerRow(root, message)) {
                clearBorderlessFrame(bubble);
            } else {
                applyMediaOnlyFrame(bubble, mediaOnly);
            }
        }
        wireGestures(views, message);
        bindSenderName(views, item, message);
        bindMetaRow(root, message, item.isSeenReceipt(), item.isDeliveredReceipt(), item.isPulsing(),
                item.isStarred(), item.getReceiptSummary(), mediaOnly);
        hideMetaIfSharedTimestamp(views, item);
        applyMessageTextColors(root, message, item.isPulsing());
        applyMentionHighlights(root, message, mentionedMe);
        refreshRowDescription(root, message);
    }

    private void bindEditedOnly(
            @NonNull MessageRowViews views,
            @NonNull MessageListItem item,
            @NonNull ChatMessage message) {
        View root = views.root;
        View bubble = views.bubble;
        if (bubble == null) return;
        android.content.Context context = root.getContext();
        boolean systemMessage = MessageViewTypeMapper.isSystemMessage(message);
        boolean readable = !systemMessage && "TEXT".equals(message.getType()) && !message.isDecryptFailed()
                && !MessageUiRules.isTombstone(message.isDeleted(), message.getDeletedAtEpochMs());
        SafetyWarningView.bind(views.safetyWarning, readable ? message.getContent() : null);
        bindPrimaryContent(views, message, item.getGroupPosition(), item.isPulsing());
        boolean mentionedMe = shouldHighlightMentionBubble(message, currentUserId);
        if (!systemMessage) {
            applyBubbleSurface(views, context, bubble, item.getGroupPosition(), message,
                    item.isPulsing(), mentionedMe);
        }
        bindTranslation(root, message);
        linkPreviews.bind(root, message);
        applyMessageTextColors(root, message, item.isPulsing());
        applyMentionHighlights(root, message, mentionedMe);
        applyShortVideoLinkBody(views, message);
        boolean mediaOnly = isMediaOnlyFrame(views, message, mentionedMe);
        bindMetaRow(root, message, item.isSeenReceipt(), item.isDeliveredReceipt(), item.isPulsing(),
                item.isStarred(), item.getReceiptSummary(), mediaOnly);
        hideMetaIfSharedTimestamp(views, item);
        refreshRowDescription(root, message);
    }

    private void bindDeletedOnly(
            @NonNull MessageRowViews views,
            @NonNull MessageListItem item,
            @NonNull ChatMessage message) {
        View root = views.root;
        View bubble = views.bubble;
        if (bubble == null) return;
        android.content.Context context = root.getContext();
        if (!MessageViewTypeMapper.isSystemMessage(message)) {
            // A tombstone partial can follow a borderless sticker/media row, whose
            // bubble padding was zeroed; restore the standard content frame.
            applyBubbleContentFrame(root, bubble);
        }
        SafetyWarningView.bind(views.safetyWarning, null);
        bindReplyQuote(root, message);
        bindPrimaryContent(views, message, item.getGroupPosition(), item.isPulsing());
        boolean mentionedMe = shouldHighlightMentionBubble(message, currentUserId);
        applyBubbleSurface(views, context, bubble, item.getGroupPosition(), message,
                item.isPulsing(), mentionedMe);
        root.setBackground(null);
        wireGestures(views, message);
        bindTranslation(root, message);
        linkPreviews.bind(root, message);
        applyMessageTextColors(root, message, item.isPulsing());
        applyMentionHighlights(root, message, mentionedMe);
        applyShortVideoLinkBody(views, message);
        boolean mediaOnly = isMediaOnlyFrame(views, message, mentionedMe);
        bindMetaRow(root, message, item.isSeenReceipt(), item.isDeliveredReceipt(), item.isPulsing(),
                item.isStarred(), item.getReceiptSummary(), mediaOnly);
        hideMetaIfSharedTimestamp(views, item);
        bindReactions(views, message);
        applyMediaOnlyFrame(bubble, mediaOnly);
        refreshRowDescription(root, message);
    }

    private void bindSenderMetaOnly(
            @NonNull MessageRowViews views,
            @NonNull MessageListItem item,
            @NonNull ChatMessage message) {
        View root = views.root;
        View bubble = views.bubble;
        android.content.Context context = root.getContext();
        boolean mentionedMe = shouldHighlightMentionBubble(message, currentUserId);
        boolean systemMessage = MessageViewTypeMapper.isSystemMessage(message);
        // Group position can change on a SENDER payload (FIRST <-> MIDDLE <-> LAST),
        // so refresh row spacing, corner policy and bottom-aligned avatar together.
        applyRowSpacing(root, item.getGroupPosition());
        if (bubble != null && !systemMessage) {
            applyBubbleSurface(views, context, bubble, item.getGroupPosition(), message,
                    item.isPulsing(), mentionedMe);
        }
        bindSenderIdentity(views, item, message);
        boolean mediaOnly = isMediaOnlyFrame(views, message, mentionedMe);
        bindMetaRow(root, message, item.isSeenReceipt(), item.isDeliveredReceipt(),
                item.isPulsing(), item.isStarred(), item.getReceiptSummary(), mediaOnly);
        if (bubble != null && !systemMessage) {
            if (isBorderlessStickerRow(root, message)) {
                clearBorderlessFrame(bubble);
            } else {
                applyMediaOnlyFrame(bubble, mediaOnly);
            }
        }
        hideMetaIfSharedTimestamp(views, item);
        refreshRowDescription(root, message);
    }

    private void bindChatColorOnly(
            @NonNull MessageRowViews views,
            @NonNull MessageListItem item,
            @NonNull ChatMessage message) {
        View root = views.root;
        View bubble = views.bubble;
        android.content.Context context = root.getContext();
        boolean mentionedMe = shouldHighlightMentionBubble(message, currentUserId);
        if (bubble != null) {
            if (MessageViewTypeMapper.isSystemMessage(message)) {
                applyBubbleColors(context, bubble, message, item.isPulsing());
            } else {
                boolean mediaOnly = isMediaOnlyFrame(views, message, mentionedMe);
                applyBubbleSurface(views, context, bubble, item.getGroupPosition(), message,
                        item.isPulsing(), mentionedMe);
                if (isBorderlessStickerRow(root, message)) {
                    clearBorderlessFrame(bubble);
                } else {
                    applyMediaOnlyFrame(bubble, mediaOnly);
                }
            }
        }
        View replyInclude = views.replyQuote;
        if (replyInclude != null && replyInclude.getVisibility() == View.VISIBLE) {
            tintReplyQuote(root, replyInclude, message.getMine());
        }
        SharedContent.Shared shared = message.getContent() == null
                ? null : SharedContent.parse(message.getContent());
        if (shared instanceof SharedContent.Location location
                && views.sharedLocationCard != null
                && views.sharedLocationCard.getVisibility() == View.VISIBLE) {
            bindSharedLocationCard(views, views.sharedLocationCard, location, message);
        } else if (shared instanceof SharedContent.Contact contact
                && views.sharedContactCard != null
                && views.sharedContactCard.getVisibility() == View.VISIBLE) {
            bindSharedContactCard(views, views.sharedContactCard, contact, message);
        }
        View linkCard = root.findViewById(R.id.linkPreviewCard);
        if (linkCard != null && linkCard.getVisibility() == View.VISIBLE) {
            linkPreviews.bind(root, message);
        }
    }

    private void bindMentionsOnly(
            @NonNull MessageRowViews views,
            @NonNull MessageListItem item,
            @NonNull ChatMessage message) {
        View root = views.root;
        View bubble = views.bubble;
        android.content.Context context = root.getContext();
        boolean mentionedMe = shouldHighlightMentionBubble(message, currentUserId);
        if (bubble != null && !MessageViewTypeMapper.isSystemMessage(message)) {
            boolean mediaOnly = isMediaOnlyFrame(views, message, mentionedMe);
            applyBubbleSurface(views, context, bubble, item.getGroupPosition(), message,
                    item.isPulsing(), mentionedMe);
            if (isBorderlessStickerRow(root, message)) {
                clearBorderlessFrame(bubble);
            } else {
                applyMediaOnlyFrame(bubble, mediaOnly);
            }
        }
        applyMessageTextColors(root, message, item.isPulsing());
        applyMentionHighlights(root, message, mentionedMe);
        refreshRowDescription(root, message);
    }

    private void bindLocationPrivacyOnly(
            @NonNull MessageRowViews views,
            @NonNull ChatMessage message) {
        if (views.sharedLocationCard == null
                || views.sharedLocationCard.getVisibility() != View.VISIBLE) {
            return;
        }
        SharedContent.Shared shared = message.getContent() == null
                ? null : SharedContent.parse(message.getContent());
        if (shared instanceof SharedContent.Location location) {
            bindSharedLocationCard(views, views.sharedLocationCard, location, message);
        }
    }

    private void applyShortVideoLinkBody(
            @NonNull MessageRowViews views,
            @NonNull ChatMessage message) {
        if (ShortVideoLinks.messagePostId(message) != null) {
            TextView body = views.messageBody;
            if (body != null && body.getVisibility() == View.VISIBLE) {
                SpannableString link = new SpannableString(body.getText());
                link.setSpan(new UnderlineSpan(), 0, link.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                body.setText(link);
                body.setContentDescription(views.root.getContext().getString(R.string.short_video_open_from_chat));
            }
        }
    }

    @Nullable
    private String senderLabel(@Nullable String userId, @Nullable String fallback) {
        String label = contactDirectory.labelFor(userId, fallback);
        return TextUtils.isEmpty(label) ? fallback : label;
    }

    private void bindSenderIdentity(
            @NonNull MessageRowViews views,
            @NonNull MessageListItem item,
            @NonNull ChatMessage message) {
        GroupMember sender = groupMembers.get(message.getSenderId());
        String baseName = sender == null || sender.getDisplayName().isBlank()
                ? message.getSenderDisplayName() : sender.getDisplayName();
        String displayName = senderLabel(message.getSenderId(), baseName);
        AvatarView avatar = views.senderAvatar;
        if (avatar != null) {
            // Messenger-style grouping: the avatar rides at the bottom of the
            // last (or only) bubble in a sender run and hides on earlier ones.
            boolean show = ChatBubbleRules.showsSenderAvatar(item.getGroupPosition());
            avatar.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
            if (show) {
                avatar.setName(groupChat || TextUtils.isEmpty(peerSeenName) ? displayName : peerSeenName);
                avatar.setAvatarUrl(groupChat ? (sender == null ? null : sender.getAvatarUrl())
                        : peerSeenAvatarUrl);
            }
        }
        bindSenderName(views, item, message);
    }

    private void bindSenderName(
            @NonNull MessageRowViews views,
            @NonNull MessageListItem item,
            @NonNull ChatMessage message) {
        TextView senderName = views.senderName;
        if (senderName == null) return;
        GroupMember sender = groupMembers.get(message.getSenderId());
        String baseName = sender == null || sender.getDisplayName().isBlank()
                ? message.getSenderDisplayName() : sender.getDisplayName();
        String displayName = senderLabel(message.getSenderId(), baseName);
        if (item.shouldShowSenderName()
                && !TextUtils.isEmpty(displayName)) {
            senderName.setVisibility(View.VISIBLE);
            senderName.setText(displayName);
            int senderColor;
            if (item.isPulsing()) {
                senderColor = resolveThemeColor(
                        views.root.getContext(), com.google.android.material.R.attr.colorOnTertiaryContainer);
            } else {
                int colorIndex = ChatBubbleRules.resolveSenderPaletteIndex(message.getSenderId());
                senderColor = renderCache.colorResource(
                        views.root.getContext(), senderNameColorResourceAt(colorIndex));
            }
            senderName.setTextColor(senderColor);
        } else {
            senderName.setVisibility(View.GONE);
        }
    }

    private static boolean isKnownStickerMessage(@NonNull ChatMessage message) {
        return SharedContent.parse(message.getContent()) instanceof SharedContent.Sticker sticker
                && StickerCatalog.isKnown(sticker.getPackId(), sticker.getStickerId());
    }

    /**
     * One focus target per bubble row: the clickable row announces sender,
     * reply quote, primary content, then the meta row and reaction chips in
     * the order pinned for {@code messageList} rows by
     * docs/quality/a11y-critical-screens.md §4.3. Child views keep their own
     * labels; nothing merged here is lost, and a flat uiautomator dump reads
     * the same label TalkBack announces.
     */
    private String rowAccessibilityDescription(@NonNull View root) {
        List<String> parts = new ArrayList<>();
        addVisibleText(parts, root.findViewById(R.id.senderName));
        addVisibleDescription(parts, root.findViewById(R.id.replyQuote));
        addPrimaryContent(parts, root);
        addVisibleDescription(parts, metaChild(root, R.id.starIcon));
        addVisibleText(parts, metaChild(root, R.id.editedLabel));
        addVisibleText(parts, metaChild(root, R.id.timeLabel));
        addVisibleDescription(parts, metaChild(root, R.id.timerIcon));
        addVisibleDescription(parts, metaChild(root, R.id.sendingProgress));
        addVisibleDescription(parts, metaChild(root, R.id.deliveryIcon));
        addVisibleDescription(parts, metaChild(root, R.id.seenAvatar1));
        addVisibleText(parts, metaChild(root, R.id.deliveryStatusText));
        addVisibleText(parts, metaChild(root, R.id.groupReceiptText));
        addReactionDescriptions(parts, root);
        return String.join(", ", parts);
    }

    /** Meta-row children live inside the {@code bubbleMeta} include. */
    @Nullable
    private static View metaChild(@NonNull View root, @IdRes int id) {
        MessageRowViews views = MessageRowViews.of(root);
        if (id == R.id.starIcon) return views.starIcon;
        if (id == R.id.editedLabel) return views.editedLabel;
        if (id == R.id.timeLabel) return views.timeLabel;
        if (id == R.id.timerIcon) return views.timerIcon;
        if (id == R.id.sendingProgress) return views.sendingProgress;
        if (id == R.id.deliveryIcon) return views.deliveryIcon;
        if (id == R.id.seenAvatar1) return views.seenAvatar;
        if (id == R.id.deliveryStatusText) return views.deliveryStatusText;
        if (id == R.id.groupReceiptText) return views.groupReceiptText;
        View metaInclude = views.bubbleMeta;
        return metaInclude == null ? null : metaInclude.findViewById(id);
    }

    /**
     * The row's content label is its first visible content view — the bubble
     * body, a shared-card/file label, the system notice, or the media control.
     * Content views that are themselves click targets (attachment image, play
     * button) keep their own descriptions and are not duplicated here.
     */
    private static void addPrimaryContent(@NonNull List<String> parts, @NonNull View root) {
        MessageRowViews views = MessageRowViews.of(root);
        if (appendPrimaryContent(parts, views.messageBody)) return;
        if (appendPrimaryContent(parts, views.fileName)) return;
        if (appendPrimaryContent(parts, views.systemLabel)) return;
        if (appendPrimaryContent(parts, views.sharedLocationTitle)) return;
        if (appendPrimaryContent(parts, views.sharedContactName)) return;
        if (appendPrimaryContent(parts, views.stickerImage)) return;
        if (appendPrimaryContent(parts, root.findViewById(R.id.linkPreviewTitle))) return;
        if (appendPrimaryContent(parts, views.albumGrid)) return;
        if (appendPrimaryContent(parts, views.messageImage)) return;
        if (appendPrimaryContent(parts, views.playButton)) return;
        appendPrimaryContent(parts, root.findViewById(R.id.voicePlayButton));
    }

    private static boolean appendPrimaryContent(
            @NonNull List<String> parts, @Nullable View view) {
        if (view == null || view.getVisibility() != View.VISIBLE) {
            return false;
        }
        CharSequence description = view.getContentDescription();
        if (description != null && description.length() > 0) {
            parts.add(description.toString());
            return true;
        }
        if (view instanceof TextView text && text.getText().length() > 0) {
            parts.add(text.getText().toString());
            return true;
        }
        return false;
    }

    private static void addReactionDescriptions(@NonNull List<String> parts, @NonNull View root) {
        MessageRowViews views = MessageRowViews.of(root);
        View reactionsInclude = views.reactionsRow;
        if (reactionsInclude == null || reactionsInclude.getVisibility() != View.VISIBLE) {
            return;
        }
        ChipGroup group = views.reactionChipGroup;
        if (group == null) {
            return;
        }
        for (int index = 0; index < group.getChildCount(); index++) {
            addVisibleDescription(parts, group.getChildAt(index));
        }
    }

    private static void addVisibleText(@NonNull List<String> parts, @Nullable View view) {
        if (view == null || view.getVisibility() != View.VISIBLE
                || !(view instanceof TextView label)) {
            return;
        }
        CharSequence text = label.getText();
        if (text != null && text.length() > 0) {
            parts.add(text.toString());
        }
    }

    private static void addVisibleDescription(@NonNull List<String> parts, @Nullable View view) {
        if (view == null || view.getVisibility() != View.VISIBLE) {
            return;
        }
        CharSequence description = view.getContentDescription();
        if (description != null && description.length() > 0) {
            parts.add(description.toString());
        }
    }

    /**
     * A photo or video with no caption, quote or sender label is shown as the
     * rounded media itself: the coloured bubble frame and its padding would
     * only leave a plum border around the picture.
     */
    private boolean isMediaOnlyFrame(@NonNull MessageRowViews views, ChatMessage message, boolean mentionedMe) {
        if (mentionedMe) {
            return false; // keep the highlighted frame so the mention stays visible
        }
        if (MessageUiRules.isTombstone(message.isDeleted(), message.getDeletedAtEpochMs())
                || message.getAttachments().isEmpty()) {
            return false;
        }
        MessageContentKind kind = MessageViewTypeMapper.resolveContentKind(message);
        if (kind != MessageContentKind.IMAGE && kind != MessageContentKind.VIDEO) {
            return false;
        }
        return !isShown(views.replyQuote) && !isShown(views.senderName)
                && !isShown(views.messageBody);
    }

    private static void applyBubbleContentFrame(@NonNull View root, @NonNull View bubble) {
        root.setMinimumHeight(root.getResources().getDimensionPixelSize(R.dimen.min_touch_target));
        int horizontal = root.getResources().getDimensionPixelSize(R.dimen.bubble_content_inset);
        int vertical = root.getResources().getDimensionPixelSize(R.dimen.space_sm);
        bubble.setPadding(horizontal, vertical, horizontal, vertical);
    }

    private static void applyMediaOnlyFrame(View bubble, boolean mediaOnly) {
        if (!mediaOnly) {
            return;
        }
        clearBorderlessFrame(bubble);
    }

    /** Borderless media-only and sticker frames drop fill, gradient, outline, padding and elevation. */
    private static void clearBorderlessFrame(View bubble) {
        bubble.setBackground(null);
        bubble.setBackgroundTintList(null);
        bubble.setPadding(0, 0, 0, 0);
        bubble.setElevation(0f);
    }

    private static boolean isShown(@Nullable View view) {
        return view != null && view.getVisibility() == View.VISIBLE;
    }

    public void bindDateSeparator(@NonNull View root, @NonNull String label) {
        TextView dateLabel = root.findViewById(R.id.dateSeparatorLabel);
        if (dateLabel != null) {
            dateLabel.setText(label);
        }
    }

    public void bindUnreadDivider(@NonNull View root, int unreadCount) {
        TextView label = root.findViewById(R.id.unreadDividerLabel);
        View dividerRoot = root.findViewById(R.id.unreadDividerRoot);
        if (label != null) {
            label.setText(QuantityStrings.chatUnreadDivider(root.getResources(), unreadCount));
        }
        if (dividerRoot != null) {
            dividerRoot.setContentDescription(
                    QuantityStrings.chatUnreadDivider(root.getResources(), unreadCount));
        }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    @SuppressWarnings("deprecation")
    private void wireGestures(MessageRowViews views, ChatMessage message) {
        View root = views.root;
        views.updateReactionMessage(message);
        ReactionPicker.clear(root);
        ViewCompat.removeAccessibilityAction(root, AccessibilityNodeInfoCompat.ACTION_LONG_CLICK);
        if (MessageViewTypeMapper.isSystemMessage(message)) {
            root.setOnLongClickListener(null);
            root.setOnClickListener(null);
            root.setOnTouchListener(null);
            root.setLongClickable(false);
            root.setClickable(false);
            return;
        }
        boolean tombstone = MessageUiRules.isTombstone(message.isDeleted(), message.getDeletedAtEpochMs());
        boolean retry = ChatBubbleRules.isRetryAffordanceVisible(
                message, pausedFailReasonRes != 0);
        root.setOnLongClickListener(v -> {
            if (!tombstone && actionListener != null) {
                actionListener.onMessageLongPress(message.getId());
                return true;
            }
            return false;
        });
        if (actionListener != null && ChatBubbleRules.canDiscardRejectedAttachment(message)) {
            ViewCompat.replaceAccessibilityAction(root, AccessibilityActionCompat.ACTION_LONG_CLICK,
                    root.getResources().getString(R.string.action_unsent_attachment_options),
                    (view, arguments) -> view.performLongClick());
        }
        if (!tombstone && !retry && actionListener != null && !message.isDecryptFailed()
                && ChatBubbleRules.isMessageReplyable(message.getStatus())) {
            ReactionPicker picker = ReactionPicker.bind(root, views::isMyReaction,
                    emoji -> actionListener.onReactionTap(message.getId(), emoji),
                    () -> actionListener.onMessageLongPress(message.getId()));
            GestureDetector detector = new GestureDetector(
                    root.getContext(),
                    new GestureDetector.SimpleOnGestureListener() {
                        @Override
                        public boolean onDoubleTap(@NonNull MotionEvent e) {
                            actionListener.onReactionTap(message.getId(), "❤️");
                            return true;
                        }
                    });
            root.setOnTouchListener((v, event) -> {
                picker.onTouch(v, event);
                return detector.onTouchEvent(event);
            });
        } else {
            root.setOnTouchListener(null);
        }
        root.setOnClickListener(v -> {
            if (actionListener == null) {
                return;
            }
            if (retry) {
                String retryId = message.getClientMessageId() != null
                        ? message.getClientMessageId()
                        : message.getId();
                actionListener.onRetryTap(retryId);
            } else {
                actionListener.onMessageTap(message.getId());
            }
        });
    }

    /**
     * A clickable bubble child (media, file, link/location card, reply quote,
     * shared-contact button, translation retry, reaction chip or voice control)
     * is the touch target for its own gesture, so the row-level long-press
     * listener never sees it. Forward the long press on that child to the same
     * contextual picker or unsent-message sheet; the child keeps its ordinary tap behaviour, and a
     * consumed long press never also fires the click.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private void forwardMessageLongPress(@Nullable View target, @NonNull ChatMessage message) {
        if (target == null) {
            return;
        }
        if (actionListener == null
                || MessageUiRules.isTombstone(
                        message.isDeleted(), message.getDeletedAtEpochMs())) {
            target.setOnLongClickListener(null);
            target.setOnTouchListener(null);
            return;
        }
        target.setOnTouchListener(ReactionPicker::trackChildTouch);
        target.setOnLongClickListener(v -> {
            if (!ReactionPicker.openFromChild(v)) {
                actionListener.onMessageLongPress(message.getId());
            }
            return true;
        });
    }

    private void wireVoiceLongPress(@NonNull View root, @NonNull ChatMessage message) {
        forwardMessageLongPress(root.findViewById(R.id.voicePlayerRoot), message);
        forwardMessageLongPress(root.findViewById(R.id.voicePlayButton), message);
        forwardMessageLongPress(root.findViewById(R.id.voiceSpeedButton), message);
        forwardMessageLongPress(root.findViewById(R.id.voiceWaveform), message);
    }

    /**
     * Resolves the bubble container fill from the message state and the live
     * theme/chat palette. Never reads a view's previous tint: a fresh row has
     * none (which painted a transparent fill) and a recycled row still carries
     * the previous message's colour.
     */
    int resolveBubbleFillColor(
            @NonNull android.content.Context context,
            @NonNull ChatMessage message,
            boolean pulsing
    ) {
        if (pulsing) {
            return resolveThemeColor(context, com.google.android.material.R.attr.colorTertiaryContainer);
        }
        if (MessageViewTypeMapper.isSystemMessage(message)) {
            return resolveThemeColor(context, com.google.android.material.R.attr.colorSurfaceVariant);
        }
        if (MessageUiRules.isTombstone(message.isDeleted(), message.getDeletedAtEpochMs())) {
            return resolveThemeColor(context, com.google.android.material.R.attr.colorSurfaceContainerLow);
        }
        int colorInt;
        switch (ChatBubbleRules.resolveBubbleContainerRole(message.getStatus(), message.getMine())) {
            case ERROR:
                colorInt = renderCache.colorResource(context, R.color.colorErrorContainer);
                break;
            case MINE:
                colorInt = ChatBubbleColors.bubbleArgb(
                        chatColor, renderCache.isNight(context));
                break;
            case PEER:
            default:
                colorInt = renderCache.colorResource(context, R.color.bubble_other);
                break;
        }
        return colorInt;
    }

    /** Paints the bubble surface (gradient/solid/outline/elevation) and, when mentioned, its highlight tint. */
    private void applyBubbleSurface(
            @NonNull MessageRowViews views,
            android.content.Context context,
            @NonNull View bubble,
            @NonNull MessageGroupPosition position,
            @NonNull ChatMessage message,
            boolean pulsing,
            boolean mentionedMe
    ) {
        applyBubbleShape(views, context, bubble, position, message, pulsing);
        if (mentionedMe) {
            int rowHighlight = resolveThemeColor(context,
                    com.google.android.material.R.attr.colorSecondaryContainer);
            bubble.setBackgroundTintList(renderCache.colorStateList(rowHighlight));
        }
    }

    private void applyBubbleShape(
            @NonNull MessageRowViews views,
            android.content.Context context,
            View bubble,
            MessageGroupPosition position,
            @NonNull ChatMessage message,
            boolean pulsing
    ) {
        int strokeWidth = renderCache.dimensionPixelSize(context, R.dimen.control_stroke_width);
        float outerRadius = renderCache.dimension(context, R.dimen.corner_bubble_outer);
        float joinRadius = renderCache.dimension(context, R.dimen.corner_bubble_join);
        float tailRadius = renderCache.dimension(context, R.dimen.corner_bubble_tail);
        boolean mine = message.getMine();
        boolean tailOnRight = mine != (bubble.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL);
        float[] radii = renderCache.bubbleRadii(
                context, position, tailOnRight, outerRadius, joinRadius, tailRadius);
        GradientDrawable drawable = views.bubbleShape();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setCornerRadii(radii);
        boolean tombstone = MessageUiRules.isTombstone(message.isDeleted(), message.getDeletedAtEpochMs());
        if (tombstone) {
            drawable.setColor(resolveBubbleFillColor(context, message, false));
            drawable.setStroke(
                    strokeWidth,
                    resolveThemeColor(context, com.google.android.material.R.attr.colorOutlineVariant));
            bubble.setElevation(0f);
        } else if (ChatBubbleRules.usesOutgoingGradient(mine, message.getStatus(), pulsing, false)) {
            // Outgoing bubbles carry a two-stop gradient derived from ChatColor.
            // Never tint the shape here: an opaque tint would flatten the gradient.
            drawable.setColors(ChatBubbleColors.bubbleGradientArgb(chatColor, renderCache.isNight(context)));
            drawable.setOrientation(tailOnRight
                    ? GradientDrawable.Orientation.TL_BR
                    : GradientDrawable.Orientation.TR_BL);
            drawable.setStroke(0, 0);
            bubble.setElevation(renderCache.dimension(context, R.dimen.bubble_elevation_outgoing));
        } else {
            // Resolve the colour before painting the shape so fresh, recycled
            // and partial rows all start from an opaque resolved fill.
            drawable.setColor(resolveBubbleFillColor(context, message, pulsing));
            if (ChatBubbleRules.usesIncomingOutline(mine, message.getStatus(), pulsing, false)) {
                drawable.setStroke(
                        strokeWidth,
                        resolveThemeColor(context, com.google.android.material.R.attr.colorOutlineVariant));
            } else if (ChatBubbleRules.usesErrorOutline(message.getStatus(), pulsing, false)) {
                drawable.setStroke(
                        strokeWidth,
                        resolveThemeColor(context, androidx.appcompat.R.attr.colorError));
            } else {
                drawable.setStroke(0, 0);
            }
            bubble.setElevation(renderCache.dimension(context, R.dimen.bubble_elevation_incoming));
        }
        bubble.setBackground(drawable);
        applyBubbleColors(context, bubble, message, pulsing);
    }

    private void applyRowSpacing(View root, MessageGroupPosition position) {
        if (root instanceof ViewGroup group) {
            // Let the gentle bubble elevation draw its soft shadow outside the row bounds.
            group.setClipChildren(false);
            group.setClipToPadding(false);
        }
        float density = renderCache.density(root.getContext());
        int top = Math.round(ChatBubbleRules.bubbleRowPaddingTopDp(position) * density);
        int bottom = Math.round(ChatBubbleRules.bubbleRowPaddingBottomDp(position) * density);
        root.setPadding(root.getPaddingLeft(), top, root.getPaddingRight(), bottom);
    }

    private void applyBubbleColors(
            android.content.Context context,
            View bubble,
            ChatMessage message,
            boolean pulsing
    ) {
        boolean tombstone = MessageUiRules.isTombstone(message.isDeleted(), message.getDeletedAtEpochMs());
        if (!pulsing && !MessageViewTypeMapper.isSystemMessage(message) && tombstone) {
            // Tombstone fill and outline are painted on the shape itself; a tint
            // would mask the fill, so drop whatever a recycled row left behind.
            bubble.setBackgroundTintList(null);
            return;
        }
        if (ChatBubbleRules.usesOutgoingGradient(message.getMine(), message.getStatus(), pulsing, tombstone)) {
            // The shape itself carries the gradient; a solid tint would flatten it.
            bubble.setBackgroundTintList(null);
            return;
        }
        bubble.setBackgroundTintList(renderCache.colorStateList(
                resolveBubbleFillColor(context, message, pulsing)));
    }

    private static void applyBodyTypeface(@NonNull MessageRowViews views, @NonNull TextView body, int style) {
        Typeface resolved = body.getTypeface();
        body.setTypeface(views.italicTypefaceFor(resolved), style);
    }

    private int resolveThemeColor(android.content.Context context, int attr) {
        return renderCache.themeColor(context, attr);
    }

    static int senderNameColorResourceAt(int paletteIndex) {
        return SENDER_NAME_COLORS[Math.floorMod(paletteIndex, SENDER_NAME_COLORS.length)];
    }

    static double contrastRatio(int foregroundArgb, int backgroundArgb) {
        double foregroundLuminance = relativeLuminance(foregroundArgb);
        double backgroundLuminance = relativeLuminance(backgroundArgb);
        double lighter = Math.max(foregroundLuminance, backgroundLuminance);
        double darker = Math.min(foregroundLuminance, backgroundLuminance);
        return (lighter + 0.05d) / (darker + 0.05d);
    }

    private static double relativeLuminance(int argb) {
        double red = linearize((argb >> 16) & 0xFF);
        double green = linearize((argb >> 8) & 0xFF);
        double blue = linearize(argb & 0xFF);
        return 0.2126d * red + 0.7152d * green + 0.0722d * blue;
    }

    private static double linearize(int channel) {
        double srgb = channel / 255.0d;
        return srgb <= 0.04045d
                ? srgb / 12.92d
                : Math.pow((srgb + 0.055d) / 1.055d, 2.4d);
    }

    private void bindReplyQuote(View root, ChatMessage message) {
        MessageRowViews views = MessageRowViews.of(root);
        View replyInclude = views.replyQuote;
        if (replyInclude == null) {
            return;
        }
        boolean tombstone = MessageUiRules.isTombstone(message.isDeleted(), message.getDeletedAtEpochMs());
        String replyId = message.getReplyToId();
        if (tombstone || replyId == null) {
            replyInclude.setVisibility(View.GONE);
            ((View) replyInclude.getParent()).setMinimumWidth(0);
            return;
        }
        ChatMessage original = resolveOriginal != null ? resolveOriginal.apply(replyId) : null;
        String snippet = message.getReplyToSnippet();
        boolean originalTombstone = original != null
                && MessageUiRules.isTombstone(original.isDeleted(), original.getDeletedAtEpochMs());
        if (originalTombstone) {
            snippet = root.getContext().getString(R.string.message_deleted);
        } else if (message.isReplyToEncrypted()
                || (original != null && original.isDecryptFailed())) {
            snippet = root.getContext().getString(R.string.e2ee_message_placeholder);
        } else if (snippet == null && original != null) {
            snippet = original.getContent();
        }
        String sender = message.getReplyToSenderName();
        if (sender == null && original != null) {
            sender = original.getSenderDisplayName();
        }
        if (original != null) {
            String labeled = contactDirectory.labelFor(original.getSenderId(), sender);
            if (!TextUtils.isEmpty(labeled)) {
                sender = labeled;
            }
        }
        boolean resolved = original != null || snippet != null || sender != null;
        if (!resolved) {
            replyInclude.setVisibility(View.GONE);
            ((View) replyInclude.getParent()).setMinimumWidth(0);
            return;
        }
        replyInclude.setVisibility(View.VISIBLE);
        // match_parent links are re-measured EXACTLY to the bubble's width, so
        // a layout minWidth inside the quote can never widen a narrow bubble;
        // set it on the bubble itself while the quote is visible.
        View bubble = (View) replyInclude.getParent();
        int quoteMin = root.getResources().getDimensionPixelSize(R.dimen.bubble_quote_min_width);
        if (bubble.getMinimumWidth() != quoteMin) {
            bubble.setMinimumWidth(quoteMin);
        }
        tintReplyQuote(root, replyInclude, message.getMine());
        TextView author = views.replyAuthor;
        TextView snippetView = views.replySnippet;
        if (author != null) {
            author.setText(sender != null ? sender : "");
        }
        if (snippetView != null) {
            // The persisted snippet quotes the wire text verbatim; shared
            // tokens render as their human summary instead.
            PreviewText.QUOTE.collapse(snippetView);
            snippetView.setText(snippet == null
                    ? ""
                    : SharedContentUi.previewText(root.getContext(), snippet));
        }
        // The quote jumps to the original message, so it is its own click
        // target and needs its own name: "Reply to <author>: <snippet>"
        // (sweep evidence #254 — a clickable node with only child text).
        replyInclude.setContentDescription(root.getContext().getString(
                R.string.cd_reply_quote,
                sender != null ? sender : "",
                snippet == null ? "" : SharedContentUi.previewText(root.getContext(), snippet)));
        replyInclude.setOnClickListener(v -> {
            if (actionListener != null) {
                actionListener.onReplyQuoteTap(replyId);
            }
        });
        forwardMessageLongPress(replyInclude, message);
    }

    /**
     * Paints the embedded quote in the bubble's own family: outgoing rows draw
     * their tones from the selected chat color, incoming rows keep the theme
     * roles. The layer-list is mutated per row so a recycled view never leaks
     * the previous row's palette.
     */
    private void tintReplyQuote(@NonNull View root, @NonNull View replyInclude, boolean mine) {
        android.content.Context context = root.getContext();
        int[] palette = mine
                ? renderCache.outgoingQuotePalette(context, chatColor)
                : renderCache.peerPalette(context);
        int container = palette[0];
        int accent = palette[1];
        int content = palette[2];
        Drawable background = replyInclude.getBackground();
        if (background instanceof LayerDrawable) {
            LayerDrawable layers = (LayerDrawable) background.mutate();
            for (int i = 0; i < layers.getNumberOfLayers(); i++) {
                Drawable layer = layers.getDrawable(i);
                if (layer instanceof GradientDrawable) {
                    ((GradientDrawable) layer).setColor(i == 0 ? container : accent);
                }
            }
            replyInclude.setBackground(layers);
        }
        MessageRowViews views = MessageRowViews.of(root);
        TextView author = views.replyAuthor;
        TextView snippetView = views.replySnippet;
        if (author != null) {
            author.setTextColor(content);
        }
        if (snippetView != null) {
            snippetView.setTextColor(content);
        }
    }

    private void bindPrimaryContent(
            @NonNull MessageRowViews views,
            ChatMessage message,
            @NonNull MessageGroupPosition position,
            boolean pulsing) {
        View root = views.root;
        root.setTag(R.id.tag_sticker_fallback, Boolean.FALSE);
        TextView body = views.messageBody;
        ImageView image = views.messageImage;
        ImageButton play = views.playButton;
        TextView fileName = views.fileName;
        TextView systemLabel = views.systemLabel;

        if (image != null) {
            image.setClipToOutline(image.getBackground() != null);
            Glide.with(image).clear(image);
            image.setTag(null);
            image.setImageDrawable(null);
            image.setOnClickListener(null);
            image.setOnLongClickListener(null);
        }
        View albumGrid = views.albumGrid;
        clearAlbumGrid(views);
        View linkPreviewCard = root.findViewById(R.id.linkPreviewCard);
        View locationCard = views.sharedLocationCard;
        if (locationCard != null) {
            ImageView locationThumb = views.sharedLocationThumb;
            if (locationThumb != null) {
                locationThumb.setTag(null);
                locationThumb.setImageDrawable(null);
                locationThumb.setVisibility(View.GONE);
            }
        }
        View contactCard = views.sharedContactCard;
        View stickerView = views.stickerImage;
        View videoDurationBadge = views.videoDurationBadge;
        if (stickerView instanceof ImageView stickerImage) {
            Glide.with(stickerImage).clear(stickerImage);
            stickerImage.setTag(null);
            stickerImage.setImageDrawable(null);
        }
        hideAll(body, image, albumGrid, linkPreviewCard, play, fileName, systemLabel,
                locationCard, contactCard, stickerView, videoDurationBadge);
        if (VoiceBubbleBinder.bindIfVoice(
                root, message, voiceLifecycleOwner, voiceStoreOwner)) {
            wireVoiceLongPress(root, message);
            return;
        }

        boolean tombstone = MessageUiRules.isTombstone(message.isDeleted(), message.getDeletedAtEpochMs());
        MessageContentKind kind = MessageViewTypeMapper.resolveContentKind(message);

        if (tombstone) {
            View translationBlock = views.translationBlock;
            if (translationBlock != null) {
                translationBlock.setVisibility(View.GONE);
            }
            if (body != null) {
                body.setVisibility(View.VISIBLE);
                body.setText(R.string.message_deleted);
                applyBodyTypeface(views, body, Typeface.ITALIC);
                body.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_delete, 0, 0, 0);
                TextViewCompat.setCompoundDrawableTintList(body, renderCache.colorStateList(
                        resolveThemeColor(root.getContext(),
                                com.google.android.material.R.attr.colorOnSurfaceVariant)));
                body.setCompoundDrawablePadding(
                        root.getResources().getDimensionPixelSize(R.dimen.space_sm));
                body.setAlpha(0.7f);
                body.setMaxLines(2);
                body.setEllipsize(TextUtils.TruncateAt.END);
                body.setContentDescription(root.getContext().getString(R.string.message_deleted));
            }
            return;
        }

        if (body != null) {
            body.setTypeface(null, Typeface.NORMAL);
            body.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0);
            TextViewCompat.setCompoundDrawableTintList(body, null);
            body.setAlpha(1f);
            body.setMaxLines(Integer.MAX_VALUE);
            body.setEllipsize(null);
            body.setContentDescription(null);
        }

        if (kind == MessageContentKind.SYSTEM) {
            if (systemLabel != null) {
                systemLabel.setVisibility(View.VISIBLE);
                String raw = message.getContent() != null ? message.getContent() : "";
                // The time rides on the notice's own line so the chip stays one row tall.
                systemLabel.setText(root.getContext().getString(
                        R.string.system_notice_with_time,
                        SystemEventFormatter.format(root.getContext(), raw, message.getMine()),
                        timeFormat.format(new Date(message.getCreatedAtEpochMs()))));
            }
            return;
        }

        if (kind == MessageContentKind.IMAGE && !message.getAttachments().isEmpty()) {
            List<AttachmentDto> attachments = message.getAttachments();
            if (attachments.size() >= 2) {
                View grid = albumGrid != null ? albumGrid : inflateStub(root, R.id.albumGridStub);
                if (grid != null) {
                    if (views.albumGrid == null) views.bindAlbumGrid(grid);
                    if (image != null) {
                        image.setVisibility(View.GONE);
                    }
                    bindAlbumGrid(views, grid, message, attachments);
                    return;
                }
            }
            if (image != null) {
                image.setVisibility(View.VISIBLE);
                AttachmentDto attachment = attachments.get(0);
                bindAttachmentThumbnail(image, attachment);
                image.setOnClickListener(v -> openAttachment(message, attachment, true));
                forwardMessageLongPress(image, message);
                return;
            }
        }

        if ((kind == MessageContentKind.VIDEO || kind == MessageContentKind.AUDIO) && play != null) {
            play.setVisibility(View.VISIBLE);
            AttachmentDto attachment = message.getAttachments().isEmpty()
                    ? null
                    : message.getAttachments().get(0);
            play.setOnClickListener(v -> {
                if (attachment != null) {
                    openAttachment(message, attachment, kind == MessageContentKind.VIDEO);
                }
            });
            forwardMessageLongPress(play, message);
            if (image != null && kind == MessageContentKind.VIDEO) {
                image.setVisibility(View.VISIBLE);
                image.setImageResource(R.drawable.bg_media_video_placeholder);
                forwardMessageLongPress(image, message);
                String videoUrl = attachment == null ? null : attachment.contentUrl();
                // Server-supplied contentUrl is untrusted: only http(s) URLs on the
                // API origin survive absoluteMediaUrl (file:/content: are rejected),
                // and a null result keeps the static placeholder.
                String absolute = AppConfig.absoluteMediaUrl(videoUrl);
                if (absolute != null) {
                    image.setTag(absolute);
                    VideoThumbnailLoader.load(image, absolute);
                }
                TextView durationText = views.videoDurationText;
                String durationLabel = attachment == null
                        ? null
                        : MessageBubbleMetaRules.formatVideoDuration(attachment.getDurationMs());
                if (videoDurationBadge != null && durationText != null && durationLabel != null) {
                    durationText.setText(durationLabel);
                    videoDurationBadge.setVisibility(View.VISIBLE);
                }
            }
            return;
        }

        if (kind == MessageContentKind.FILE && fileName != null) {
            fileName.setVisibility(View.VISIBLE);
            AttachmentDto attachment = message.getAttachments().isEmpty()
                    ? null
                    : message.getAttachments().get(0);
            String label = attachment != null && attachment.getOriginalName() != null
                    ? attachment.getOriginalName()
                    : root.getContext().getString(R.string.cd_open_attachment);
            fileName.setSingleLine(false);
            fileName.setMaxLines(8);
            fileName.setEllipsize(null);
            fileName.setText(label);
            fileName.setOnClickListener(v -> {
                if (attachment != null) {
                    openAttachment(message, attachment, false);
                }
            });
            forwardMessageLongPress(fileName, message);
            return;
        }

        if (body != null) {
            body.setVisibility(View.VISIBLE);
            String raw = message.getContent() != null ? message.getContent() : message.getType();
            if (message.isDecryptFailed()) {
                body.setText(R.string.e2ee_message_undecryptable);
                applyBodyTypeface(views, body, Typeface.ITALIC);
                body.setCompoundDrawablesRelativeWithIntrinsicBounds(
                        R.drawable.ic_lock, 0, 0, 0);
                body.setCompoundDrawablePadding(
                        root.getResources().getDimensionPixelSize(R.dimen.space_xs));
                body.setContentDescription(
                        root.getContext().getString(R.string.e2ee_message_undecryptable));
                return;
            }
            SharedContent.Shared shared = raw == null ? null : SharedContent.parse(raw);
            if (shared instanceof SharedContent.Location location) {
                View card = locationCard != null ? locationCard : inflateStub(root, R.id.sharedLocationStub);
                if (card != null) {
                    if (views.sharedLocationCard == null) views.bindSharedLocationChildren(card);
                    body.setVisibility(View.GONE);
                    bindSharedLocationCard(views, card, location, message);
                    return;
                }
            } else if (shared instanceof SharedContent.Contact contact) {
                View card = contactCard != null ? contactCard : inflateStub(root, R.id.sharedContactStub);
                if (card != null) {
                    if (views.sharedContactCard == null) views.bindSharedContactChildren(card);
                    body.setVisibility(View.GONE);
                    bindSharedContactCard(views, card, contact, message);
                    return;
                }
            } else if (shared instanceof SharedContent.Sticker sticker) {
                if (StickerCatalog.isKnown(sticker.getPackId(), sticker.getStickerId())) {
                    View inflated = stickerView != null ? stickerView : inflateStub(root, R.id.sharedStickerStub);
                    if (inflated != null) {
                        views.stickerImage = inflated;
                        body.setVisibility(View.GONE);
                        bindSticker(views, root, body, inflated, message, sticker, position, pulsing);
                        return;
                    }
                } else {
                    // Well-formed token but not in the bundled catalog: show the
                    // human fallback, never the raw wire token.
                    showStickerFallback(root, message, position, pulsing, body, views.stickerImage);
                    return;
                }
            }
            if (raw != null && raw.startsWith("CALL|")) {
                body.setText(SystemEventFormatter.format(
                        root.getContext(), raw, message.getMine()));
            } else {
                body.setContentDescription(null);
                body.setText(raw != null ? raw : "");
            }
        }
    }

    /**
     * Shared-card palette in the reply-quote family: outgoing rows tint off
     * the selected bubble colour, incoming rows use the primary-container
     * roles, so the card stays tonal in every scheme and chat colour.
     */
    private int[] sharedCardPalette(@NonNull android.content.Context context, boolean mine) {
        return mine
                ? renderCache.outgoingQuotePalette(context, chatColor)
                : renderCache.peerPalette(context);
    }

    private void bindSharedLocationCard(
            @NonNull MessageRowViews views,
            @NonNull View card,
            @NonNull SharedContent.Location location,
            @NonNull ChatMessage message) {
        if (views.sharedLocationCard != card) {
            views.bindSharedLocationChildren(card);
        }
        View root = views.root;
        card.setVisibility(View.VISIBLE);
        android.content.Context context = root.getContext();
        int[] palette = sharedCardPalette(context, message.getMine());
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.RECTANGLE);
        background.setCornerRadius(
                renderCache.dimension(context, R.dimen.corner_xl));
        background.setColor(palette[0]);
        card.setBackground(background);
        ImageView icon = views.sharedLocationIcon;
        TextView title = views.sharedLocationTitle;
        TextView coords = views.sharedLocationCoords;
        if (icon != null) icon.setImageTintList(renderCache.colorStateList(palette[1]));
        String titleText = location.getLabel() != null
                ? location.getLabel()
                : context.getString(R.string.shared_location_title);
        if (title != null) {
            title.setText(titleText);
            title.setTextColor(palette[2]);
        }
        String coordinates = SharedContent.coordinates(location);
        if (coords != null) {
            coords.setText(coordinates);
            coords.setTextColor(palette[2]);
        }
        card.setContentDescription(titleText + ", " + coordinates);
        ImageView thumb = views.sharedLocationThumb;
        boolean encrypted = e2eeEnabled || message.isEncrypted();
        if (thumb != null) {
            if (!com.nexachat.feature.chat.map.model.LocationPrivacyRules
                    .shouldLoadNetworkTiles(e2eeEnabled, message.isEncrypted())) {
                // An E2EE coordinate must never reach OpenStreetMap from bubble rendering.
                thumb.setTag(null);
                thumb.setImageDrawable(null);
                thumb.setVisibility(View.GONE);
            } else {
                String messageKey = message.getId() != null
                        ? message.getId()
                        : (message.getClientMessageId() != null
                                ? message.getClientMessageId()
                                : String.valueOf(System.identityHashCode(message)));
                com.nexachat.feature.chat.map.service.LocationThumbnailLoader.bind(
                        thumb,
                        location.getLatitude(),
                        location.getLongitude(),
                        messageKey + "|" + location.getLatitude() + "," + location.getLongitude());
            }
        }
        View open = views.sharedLocationOpen;
        View.OnClickListener openListener = v -> {
            if (actionListener != null) {
                actionListener.onOpenMap(location, encrypted);
            }
        };
        card.setOnClickListener(openListener);
        if (open != null) {
            open.setOnClickListener(openListener);
            forwardMessageLongPress(open, message);
        }
        forwardMessageLongPress(card, message);
    }

    private void bindSharedContactCard(
            @NonNull MessageRowViews views,
            @NonNull View card,
            @NonNull SharedContent.Contact contact,
            @NonNull ChatMessage message) {
        if (views.sharedContactCard != card) {
            views.bindSharedContactChildren(card);
        }
        View root = views.root;
        card.setVisibility(View.VISIBLE);
        android.content.Context context = root.getContext();
        int[] palette = sharedCardPalette(context, message.getMine());
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.RECTANGLE);
        background.setCornerRadius(
                renderCache.dimension(context, R.dimen.corner_xl));
        background.setColor(palette[0]);
        card.setBackground(background);
        TextView avatar = views.sharedContactAvatar;
        TextView name = views.sharedContactName;
        TextView phone = views.sharedContactPhone;
        if (avatar != null) {
            avatar.setText(MessageUiRules.extractInitials(contact.getDisplayName()));
            avatar.setTextColor(AvatarColors.onContainerColor(context, contact.getDisplayName()));
            avatar.setBackgroundTintList(renderCache.colorStateList(
                    AvatarColors.containerColor(context, contact.getDisplayName())));
        }
        if (name != null) {
            name.setText(contact.getDisplayName());
            name.setTextColor(palette[2]);
        }
        if (phone != null) {
            phone.setText(contact.getPhone());
            phone.setTextColor(palette[2]);
        }
        card.setContentDescription(contact.getDisplayName() + ", " + contact.getPhone());
        View messageButton = views.sharedContactMessage;
        View addButton = views.sharedContactAdd;
        if (messageButton != null) {
            messageButton.setOnClickListener(v -> {
                if (actionListener != null) {
                    actionListener.onMessageContact(contact);
                }
            });
        }
        if (addButton != null) {
            addButton.setOnClickListener(v -> {
                if (actionListener != null) {
                    actionListener.onAddContact(contact);
                }
            });
        }
        forwardMessageLongPress(card, message);
        forwardMessageLongPress(messageButton, message);
        forwardMessageLongPress(addButton, message);
    }

    /**
     * Sticker messages render borderless: a 160dp square with the bubble frame
     * and padding removed, so the meta row (timestamp, delivery) sits below the
     * image instead of overlapping it. Reply quote, reactions and seen receipts
     * live outside the bubble and keep working. A missing asset degrades to the
     * localized "Sticker unavailable" card via the load listener.
     */
    private void bindSticker(
            @NonNull MessageRowViews views,
            @NonNull View root,
            @NonNull TextView body,
            @NonNull View stickerView,
            @NonNull ChatMessage message,
            @NonNull SharedContent.Sticker sticker,
            @NonNull MessageGroupPosition position,
            boolean pulsing) {
        root.setTag(R.id.tag_sticker_fallback, Boolean.FALSE);
        ImageView image = stickerView instanceof ImageView imageView
                ? imageView
                : stickerView.findViewById(R.id.stickerImage);
        if (image == null) {
            showStickerFallback(root, message, position, pulsing, body, stickerView);
            return;
        }
        views.stickerImage = stickerView;
        stickerView.setVisibility(View.VISIBLE);
        int size = Math.round(160f * image.getResources().getDisplayMetrics().density);
        // Resize in place: the inflater already gave the image the parent's
        // LayoutParams type, and replacing it with a bare ViewGroup.LayoutParams
        // makes the parent LinearLayout's measure pass throw ClassCastException.
        ViewGroup.LayoutParams stickerParams = image.getLayoutParams();
        stickerParams.width = size;
        stickerParams.height = size;
        image.setLayoutParams(stickerParams);
        View bubble = views.bubble;
        if (bubble != null) {
            clearBorderlessFrame(bubble);
        }
        android.content.Context context = root.getContext();
        StickerPack pack = StickerCatalog.findPack(sticker.getPackId());
        String packName = pack != null
                ? context.getString(pack.getNameRes())
                : sticker.getPackId();
        image.setContentDescription(
                context.getString(R.string.sticker_content_description, packName));
        String assetPath = StickerCatalog.stickerAssetPath(sticker.getPackId(), sticker.getStickerId());
        image.setTag(assetPath);
        image.setImageDrawable(null);
        Glide.with(image)
                .load(assetPath)
                .listener(new RequestListener<>() {
                    @Override
                    public boolean onLoadFailed(
                            @Nullable GlideException exception,
                            Object model,
                            @NonNull Target<Drawable> requestTarget,
                            boolean isFirstResource) {
                        if (!assetPath.equals(image.getTag())) {
                            return false; // a newer bind owns this view now
                        }
                        showStickerFallback(root, message, position, pulsing, body, stickerView);
                        return true;
                    }

                    @Override
                    public boolean onResourceReady(
                            @NonNull Drawable resource,
                            Object model,
                            @NonNull Target<Drawable> requestTarget,
                            @NonNull DataSource dataSource,
                            boolean isFirstResource) {
                        return !assetPath.equals(image.getTag());
                    }
                })
                .into(image);
    }

    /**
     * Hides the sticker image and shows the localized "Sticker unavailable" card
     * (neutral sticker glyph + label) on a real bubble frame - borderless sticker
     * padding/fill must not leave white outgoing text bare.
     */
    private void showStickerFallback(
            @NonNull View root,
            @NonNull ChatMessage message,
            @NonNull MessageGroupPosition position,
            boolean pulsing,
            @NonNull TextView body,
            @Nullable View stickerView) {
        root.setTag(R.id.tag_sticker_fallback, Boolean.TRUE);
        if (stickerView != null) {
            stickerView.setVisibility(View.GONE);
        }
        body.setVisibility(View.VISIBLE);
        body.setContentDescription(root.getContext().getString(R.string.sticker_fallback));
        body.setText(R.string.sticker_fallback);
        MessageRowViews views = MessageRowViews.of(root);
        View bubble = views.bubble != null ? views.bubble : root.findViewById(R.id.bubbleContainer);
        if (bubble != null && !MessageViewTypeMapper.isSystemMessage(message)) {
            applyBubbleContentFrame(root, bubble);
            boolean mentionedMe = shouldHighlightMentionBubble(message, currentUserId);
            applyBubbleSurface(views, root.getContext(), bubble, position, message,
                    pulsing, mentionedMe);
        }
        applyMessageTextColors(root, message, pulsing);
        // Friendly unavailable-sticker card: a neutral sticker glyph tinted with the
        // bubble's text color instead of raw bracketed placeholder copy.
        body.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_sticker_24, 0, 0, 0);
        TextViewCompat.setCompoundDrawableTintList(body, body.getTextColors());
        body.setCompoundDrawablePadding(
                root.getResources().getDimensionPixelSize(R.dimen.space_sm));
        restoreFallbackMetaColors(root, views, message, pulsing);
    }

    private void restoreFallbackMetaColors(
            @NonNull View root,
            @NonNull MessageRowViews views,
            @NonNull ChatMessage message,
            boolean pulsing) {
        if (views.bubbleMeta != null) {
            views.bubbleMeta.setBackground(null);
            views.bubbleMeta.setPadding(0, 0, 0, 0);
        }
        android.content.Context context = root.getContext();
        int metaColor;
        if (pulsing) {
            metaColor = resolveThemeColor(context,
                    com.google.android.material.R.attr.colorOnTertiaryContainer);
        } else if (message.getStatus() == DeliveryStatus.FAILED) {
            metaColor = resolveThemeColor(context, com.google.android.material.R.attr.colorOnErrorContainer);
        } else if (message.getMine()) {
            metaColor = renderCache.colorResource(context, R.color.chat_bubble_outgoing_text);
        } else {
            metaColor = resolveThemeColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant);
        }
        boolean quietOutgoing = message.getMine() && !pulsing
                && message.getStatus() != DeliveryStatus.FAILED && !message.isDeleted();
        float alpha = quietOutgoing ? ChatBubbleRules.outgoingMetaAlpha() : 1.0f;
        if (views.timeLabel != null) {
            views.timeLabel.setTextColor(metaColor);
            views.timeLabel.setAlpha(alpha);
        }
        if (views.editedLabel != null) {
            views.editedLabel.setTextColor(metaColor);
            views.editedLabel.setAlpha(alpha);
        }
        if (views.deliveryStatusText != null) {
            views.deliveryStatusText.setTextColor(metaColor);
        }
        if (views.deliveryIcon != null) {
            views.deliveryIcon.setImageTintList(renderCache.colorStateList(metaColor));
        }
        if (views.timerIcon != null) {
            views.timerIcon.setImageTintList(renderCache.colorStateList(metaColor));
        }
        if (views.starIcon != null) {
            views.starIcon.setImageTintList(renderCache.colorStateList(metaColor));
            views.starIcon.setAlpha(alpha);
        }
    }

    private static boolean isBorderlessStickerRow(
            @NonNull View root, @NonNull ChatMessage message) {
        return isKnownStickerMessage(message)
                && !Boolean.TRUE.equals(root.getTag(R.id.tag_sticker_fallback));
    }

    private void applyMentionHighlights(View root, ChatMessage message, boolean mentionedMe) {
        MessageRowViews views = MessageRowViews.of(root);
        TextView body = views.messageBody;
        String content = message.getContent();
        if (body == null || content == null || body.getVisibility() != View.VISIBLE
                || MessageViewTypeMapper.isSystemMessage(message) || message.isDeleted()
                || !body.getText().toString().contentEquals(content)) return;
        if (message.getMentions().isEmpty() && !message.isMentionAll()) {
            CharSequence current = body.getText();
            if (current instanceof Spanned spanned) {
                Object[] existing = spanned.getSpans(0, spanned.length(), Object.class);
                if (existing != null && existing.length > 0) {
                    body.setText(content);
                }
            }
            body.setContentDescription(null);
            return;
        }
        // Build from the plain content string so partial MENTIONS rebinds never carry
        // forward spans from an earlier render.
        SpannableString styled = new SpannableString(content);
        boolean outgoing = message.getMine();
        boolean night = ChatBubbleColors.isNight(root.getContext());
        android.content.Context context = root.getContext();
        float cornerRadius = root.getResources().getDimension(R.dimen.corner_md);
        float horizontalPad = root.getResources().getDimension(R.dimen.space_xs);
        float verticalInset = root.getResources().getDimension(R.dimen.space_xxs) * 0.5f;

        int selfPillBg = MentionPillColors.selfPillBackground(
                resolveThemeColor(context, androidx.appcompat.R.attr.colorPrimary));
        int selfPillFg = MentionPillColors.selfPillForeground(
                resolveThemeColor(context, com.google.android.material.R.attr.colorOnPrimary));
        int outgoingText = renderCache.colorResource(context, R.color.chat_bubble_outgoing_text);
        int outgoingPillBg = MentionPillColors.outgoingPillBackground(
                ChatBubbleColors.bubbleGradientStartArgb(chatColor, night), outgoingText);
        int incomingBubbleFill = mentionedMe
                ? resolveThemeColor(context, com.google.android.material.R.attr.colorSecondaryContainer)
                : renderCache.colorResource(context, R.color.bubble_other);
        int otherMentionFg = MentionPillColors.otherMentionText(
                resolveThemeColor(context, androidx.appcompat.R.attr.colorPrimary),
                resolveThemeColor(context, com.google.android.material.R.attr.colorOnSurface),
                incomingBubbleFill);

        for (MessageMention mention : message.getMentions()) {
            int start = mention.getOffset();
            int end = start + mention.getLength();
            if (!com.nexachat.feature.chat.model.MentionDraft.isValidRange(content, start, mention.getLength())
                    || end > styled.length()) continue;
            boolean own = currentUserId != null && currentUserId.equals(mention.getUserId());
            if (outgoing) {
                addBubblePill(styled, start, end, outgoingPillBg, outgoingText, true,
                        cornerRadius, horizontalPad, verticalInset);
            } else if (own) {
                addBubblePill(styled, start, end, selfPillBg, selfPillFg, true,
                        cornerRadius, horizontalPad, verticalInset);
            } else {
                addBubblePill(styled, start, end, 0, otherMentionFg, false,
                        cornerRadius, horizontalPad, verticalInset);
            }
        }
        if (message.isMentionAll()) {
            String token = com.nexachat.feature.chat.model.MentionDraft.ALL_TOKEN;
            int from = 0;
            int start;
            while ((start = content.indexOf(token, from)) >= 0
                    && start + token.length() <= styled.length()) {
                int end = start + token.length();
                if (outgoing) {
                    addBubblePill(styled, start, end, outgoingPillBg, outgoingText, true,
                            cornerRadius, horizontalPad, verticalInset);
                } else if (mentionedMe) {
                    addBubblePill(styled, start, end, selfPillBg, selfPillFg, true,
                            cornerRadius, horizontalPad, verticalInset);
                } else {
                    addBubblePill(styled, start, end, 0, otherMentionFg, false,
                            cornerRadius, horizontalPad, verticalInset);
                }
                from = end;
            }
        }
        body.setText(styled);
        if (!message.getMentions().isEmpty() || message.isMentionAll()) {
            int label = mentionedMe ? R.string.message_mentions_you : R.string.message_has_mentions;
            body.setContentDescription(content + ". " + root.getContext().getString(label));
        } else {
            body.setContentDescription(null);
        }
    }

    private static void addBubblePill(SpannableString text, int start, int end,
            int background, int foreground, boolean drawPill,
            float cornerRadius, float horizontalPad, float verticalInset) {
        text.setSpan(new RoundedMentionSpan(background, foreground, cornerRadius,
                        horizontalPad, verticalInset, drawPill),
                start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /** Only incoming messages mentioning me tint as "mentions you"; my own bubble keeps outgoing paint. */
    static boolean shouldHighlightMentionBubble(ChatMessage message, @Nullable String userId) {
        return !message.getMine() && isMentionedUser(message, userId);
    }

    private static boolean isMentionedUser(ChatMessage message, @Nullable String userId) {
        if (message.isMentionAll()) return true;
        if (userId == null) return false;
        for (MessageMention mention : message.getMentions()) {
            if (userId.equals(mention.getUserId())) return true;
        }
        return false;
    }

    private void applyMessageTextColors(View root, ChatMessage message, boolean pulsing) {
        int color;
        if (MessageViewTypeMapper.isSystemMessage(message)) {
            color = resolveThemeColor(root.getContext(), com.google.android.material.R.attr.colorOnSurfaceVariant);
        } else if (pulsing) {
            color = resolveThemeColor(root.getContext(), com.google.android.material.R.attr.colorOnTertiaryContainer);
        } else if (MessageUiRules.isTombstone(message.isDeleted(), message.getDeletedAtEpochMs())) {
            color = resolveThemeColor(root.getContext(), com.google.android.material.R.attr.colorOnSurfaceVariant);
        } else if (message.getStatus() == DeliveryStatus.FAILED) {
            color = resolveThemeColor(root.getContext(), com.google.android.material.R.attr.colorOnErrorContainer);
        } else if (message.getMine()) {
            color = renderCache.colorResource(root.getContext(), R.color.chat_bubble_outgoing_text);
        } else {
            color = resolveThemeColor(root.getContext(), com.google.android.material.R.attr.colorOnSurface);
        }

        MessageRowViews views = MessageRowViews.of(root);
        TextView body = views.messageBody;
        TextView fileName = views.fileName;
        TextView systemLabel = views.systemLabel;
        if (body != null) {
            body.setTextColor(color);
            if (message.isDecryptFailed()) {
                TextViewCompat.setCompoundDrawableTintList(body, renderCache.colorStateList(color));
            }
        }
        if (fileName != null) {
            boolean fileTile = fileName.getVisibility() == View.VISIBLE;
            if (fileTile) {
                fileName.setTextColor(resolveThemeColor(
                        root.getContext(), com.google.android.material.R.attr.colorOnSurface));
                TextViewCompat.setCompoundDrawableTintList(fileName, renderCache.colorStateList(resolveThemeColor(
                        root.getContext(), androidx.appcompat.R.attr.colorPrimary)));
            } else {
                fileName.setTextColor(color);
                TextViewCompat.setCompoundDrawableTintList(fileName, renderCache.colorStateList(color));
            }
        }
        if (systemLabel != null) {
            systemLabel.setTextColor(resolveThemeColor(
                    root.getContext(), com.google.android.material.R.attr.colorOnSurfaceVariant));
        }
    }

    private void openAttachment(ChatMessage message, AttachmentDto attachment, boolean media) {
        if (actionListener == null) {
            return;
        }
        if (media) {
            actionListener.onOpenMedia(message.getId(), attachment);
        } else {
            actionListener.onOpenFile(message.getId(), attachment);
        }
    }

    private static long bindImage(
            ImageView image,
            @Nullable String url,
            @Nullable Drawable placeholder,
            @Nullable String cacheSignature) {
        final long blurToken = BlurHashCache.beginRequest(image);
        ImageAttachmentBinding.Target<Drawable> target = new ImageAttachmentBinding.Target<>() {
            @Override
            public void clearRequest() {
                Glide.with(image).clear(image);
            }

            @Override
            public void setRequestToken(@NonNull Object requestToken) {
                image.setTag(requestToken);
            }

            @Nullable
            @Override
            public Object requestToken() {
                return image.getTag();
            }

            @Override
            public void showPlaceholder(@Nullable Drawable value) {
                image.setImageDrawable(value);
            }
        };
        IMAGE_BINDING.bind(url, placeholder, target, (remoteUrl, value, token, bindingTarget) -> {
            RequestListener<Drawable> listener = new RequestListener<>() {
                @Override
                public boolean onLoadFailed(
                        @Nullable GlideException exception,
                        Object model,
                        @NonNull Target<Drawable> requestTarget,
                        boolean firstResource) {
                    return !ImageAttachmentBinding.isCurrent(bindingTarget, token);
                }

                @Override
                public boolean onResourceReady(
                        @NonNull Drawable resource,
                        Object model,
                        @NonNull Target<Drawable> requestTarget,
                        @NonNull DataSource dataSource,
                        boolean firstResource) {
                    BlurHashCache.markFullResReady(image, blurToken);
                    return !ImageAttachmentBinding.isCurrent(bindingTarget, token);
                }
            };
            var request = Glide.with(image)
                    .load(remoteUrl)
                    .centerCrop()
                    // Decrypted chat media stays in memory only; Glide disk cache would
                    // persist plaintext attachment bytes (audit M-06).
                    .diskCacheStrategy(DiskCacheStrategy.NONE)
                    .listener(listener);
            if (cacheSignature != null && !cacheSignature.isBlank()) {
                request = request.signature(new ObjectKey(cacheSignature));
            }
            if (value != null) {
                request = request.placeholder(value);
            }
            request.into(image);
        });
        return blurToken;
    }

    private void bindMetaRow(
            View root,
            ChatMessage message,
            boolean seen,
            boolean delivered,
            boolean pulsing,
            boolean starred,
            @Nullable ReceiptSummary receiptSummary,
            boolean mediaOnly
    ) {
        MessageRowViews views = MessageRowViews.of(root);
        View metaInclude = views.bubbleMeta;
        if (metaInclude == null) {
            return;
        }
        if (MessageBubbleMetaRules.policyFor(message) == MessageBubbleMetaRules.MetaRowPolicy.HIDDEN) {
            metaInclude.setVisibility(View.GONE);
            return;
        }
        metaInclude.setVisibility(View.VISIBLE);
        boolean systemMessage = MessageViewTypeMapper.isSystemMessage(message);
        if (systemMessage) {
            metaInclude.setVisibility(View.GONE);
            return;
        }
        // Known stickers and media-only photo/video rows are borderless, so bubbleMeta sits
        // below the media without a bubble fill; adopt the translucent pill over wallpapers
        // and fall back to surface variant ink on the default theme.
        boolean stickerMessage = isBorderlessStickerRow(root, message);
        boolean borderlessRow = MessageBubbleMetaRules.isBorderlessRow(stickerMessage, mediaOnly);
        boolean pillMeta = MessageBubbleMetaRules.useMediaMetaPill(borderlessRow, wallpaperActive);
        float density = renderCache.density(root.getContext());
        if (pillMeta) {
            metaInclude.setBackgroundResource(R.drawable.bg_message_image_meta);
            int horizontalPadding = Math.round(8f * density);
            int verticalPadding = Math.round(4f * density);
            metaInclude.setPadding(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding);
        } else {
            metaInclude.setBackground(null);
            metaInclude.setPadding(0, 0, 0, 0);
        }
        TextView edited = views.editedLabel;
        TextView time = views.timeLabel;
        CircularProgressIndicator sending = views.sendingProgress;
        ImageView deliveredIcon = views.deliveryIcon;
        AvatarView seenAvatar = views.seenAvatar;
        TextView deliveryText = views.deliveryStatusText;
        TextView groupReceipt = views.groupReceiptText;
        ImageView timer = views.timerIcon;
        ImageView star = views.starIcon;

        boolean isMine = message.getMine();
        boolean mentionedMe = shouldHighlightMentionBubble(message, currentUserId);
        int metaColor;
        if (pillMeta) {
            metaColor = renderCache.colorResource(root.getContext(), R.color.nexa_on_media_meta);
        } else if (borderlessRow) {
            metaColor = resolveThemeColor(root.getContext(),
                    com.google.android.material.R.attr.colorOnSurfaceVariant);
        } else if (pulsing) {
            metaColor = resolveThemeColor(root.getContext(), com.google.android.material.R.attr.colorOnTertiaryContainer);
        } else if (MessageUiRules.isTombstone(message.isDeleted(), message.getDeletedAtEpochMs())) {
            metaColor = resolveThemeColor(root.getContext(), com.google.android.material.R.attr.colorOnSurfaceVariant);
        } else if (message.getStatus() == DeliveryStatus.FAILED) {
            metaColor = resolveThemeColor(root.getContext(), com.google.android.material.R.attr.colorOnErrorContainer);
        } else if (mentionedMe) {
            metaColor = resolveThemeColor(root.getContext(),
                    com.google.android.material.R.attr.colorOnSecondaryContainer);
        } else if (isMine) {
            metaColor = renderCache.colorResource(root.getContext(), R.color.chat_bubble_outgoing_text);
        } else {
            metaColor = resolveThemeColor(root.getContext(), com.google.android.material.R.attr.colorOnSurfaceVariant);
        }

        boolean tombstone = MessageUiRules.isTombstone(message.isDeleted(), message.getDeletedAtEpochMs());
        boolean quietOutgoingMeta = isMine
                && !borderlessRow
                && !pulsing
                && !mentionedMe
                && message.getStatus() != DeliveryStatus.FAILED
                && !tombstone;
        float metaLabelAlpha = quietOutgoingMeta ? ChatBubbleRules.outgoingMetaAlpha() : 1.0f;
        if (star != null) {
            star.setVisibility(starred && !tombstone ? View.VISIBLE : View.GONE);
            star.setImageTintList(renderCache.colorStateList(metaColor));
            star.setAlpha(metaLabelAlpha);
        }

        if (edited != null) {
            boolean showEdited = MessageUiRules.isEdited(
                    message.getEditedAtEpochMs(),
                    message.getDeletedAtEpochMs()
            );
            edited.setVisibility(showEdited ? View.VISIBLE : View.GONE);
            if (showEdited) {
                edited.setText(R.string.message_edited);
                edited.setTextColor(metaColor);
                edited.setAlpha(metaLabelAlpha);
            }
        }
        if (time != null) {
            time.setText(timeFormat.format(new Date(message.getCreatedAtEpochMs())));
            time.setTextColor(metaColor);
            time.setAlpha(metaLabelAlpha);
        }
        if (timer != null) {
            boolean expiring = message.isExpiring();
            timer.setVisibility(expiring ? View.VISIBLE : View.GONE);
            if (expiring) {
                timer.setImageTintList(renderCache.colorStateList(metaColor));
                timer.setAlpha(metaLabelAlpha);
                timer.setContentDescription(
                        root.getContext().getString(R.string.cd_disappearing_bubble));
            }
        }
        if (sending != null) {
            boolean sendingNow = isMine && message.getStatus() == DeliveryStatus.SENDING;
            sending.setVisibility(sendingNow ? View.VISIBLE : View.GONE);
            sending.setContentDescription(sendingNow
                    ? root.getContext().getString(R.string.cd_sending)
                    : null);
            if (isMine) {
                sending.setIndicatorColor(metaColor);
                sending.setAlpha(metaLabelAlpha);
            }
        }
        if (deliveredIcon != null) {
            deliveredIcon.setVisibility(View.GONE);
            deliveredIcon.setImageTintList(renderCache.colorStateList(metaColor));
            deliveredIcon.setAlpha(1.0f);
        }
        if (seenAvatar != null) {
            seenAvatar.setVisibility(View.GONE);
            seenAvatar.setContentDescription(null);
        }
        if (deliveryText != null) {
            deliveryText.setVisibility(View.GONE);
            deliveryText.setAlpha(1.0f);
        }
        if (groupReceipt != null) {
            groupReceipt.setVisibility(View.GONE);
            groupReceipt.setAlpha(1.0f);
            groupReceipt.setContentDescription(null);
        }

        if (!isMine || tombstone) {
            return;
        }

        if (message.getStatus() == DeliveryStatus.FAILED) {
            if (deliveryText != null) {
                deliveryText.setVisibility(View.VISIBLE);
                deliveryText.setText(ChatBubbleRules.failedRowLabelRes(message, pausedFailReasonRes));
                deliveryText.setTextColor(
                        renderCache.colorResource(root.getContext(), R.color.colorError)
                );
            }
            if (deliveredIcon != null) {
                deliveredIcon.setVisibility(View.GONE);
            }
        } else if (message.getStatus() == DeliveryStatus.SENDING) {
            if (deliveryText != null) deliveryText.setVisibility(View.GONE);
            if (deliveredIcon != null) deliveredIcon.setVisibility(View.GONE);
        } else if (receiptSummary != null) {
            // Group read receipt for the latest eligible own row: names replace
            // the generic tick/avatar and are announced through the row text.
            if (deliveryText != null) deliveryText.setVisibility(View.GONE);
            if (deliveredIcon != null) {
                deliveredIcon.setVisibility(View.GONE);
                deliveredIcon.setContentDescription(null);
            }
            if (seenAvatar != null) {
                seenAvatar.setVisibility(View.GONE);
                seenAvatar.setContentDescription(null);
            }
            int receiptTemplate = GroupReceiptRules.receiptTemplateRes(receiptSummary);
            if (groupReceipt != null && receiptTemplate != 0) {
                groupReceipt.setVisibility(View.VISIBLE);
                groupReceipt.setText(formatGroupReceipt(root.getContext(), receiptSummary, receiptTemplate));
                groupReceipt.setTextColor(metaColor);
                // Quiet outgoing receipts share the translucent meta ink with the
                // timestamp so the receipt reads as secondary metadata.
                groupReceipt.setAlpha(metaLabelAlpha);
            }
        } else if (message.getStatus() == DeliveryStatus.READ || seen) {
            if (deliveryText != null) deliveryText.setVisibility(View.GONE);
            boolean showMiniPeerAvatar = !groupChat
                    && seenAvatar != null
                    && peerSeenName != null
                    && !peerSeenName.isBlank();
            if (showMiniPeerAvatar) {
                if (deliveredIcon != null) {
                    deliveredIcon.setVisibility(View.GONE);
                }
                seenAvatar.setVisibility(View.VISIBLE);
                seenAvatar.setName(peerSeenName);
                seenAvatar.setAvatarUrl(peerSeenAvatarUrl);
                seenAvatar.setOnlineStatus(null);
                String peerName = peerSeenName.trim();
                seenAvatar.setContentDescription(peerName.isEmpty()
                        ? root.getContext().getString(R.string.cd_bubble_seen_by)
                        : root.getContext().getString(R.string.receipt_seen_by_name, peerName));
            } else if (deliveredIcon != null) {
                deliveredIcon.setVisibility(View.VISIBLE);
                deliveredIcon.setImageResource(R.drawable.ic_visibility);
                deliveredIcon.setImageTintList(renderCache.colorStateList(
                        renderCache.colorResource(root.getContext(), R.color.chat_bubble_read_tick)
                ));
                deliveredIcon.setAlpha(1.0f);
                deliveredIcon.setContentDescription(
                        root.getContext().getString(R.string.cd_read)
                );
            }
        } else if (message.getStatus() == DeliveryStatus.DELIVERED || delivered) {
            if (deliveryText != null) deliveryText.setVisibility(View.GONE);
            if (deliveredIcon != null) {
                deliveredIcon.setVisibility(View.VISIBLE);
                deliveredIcon.setImageResource(R.drawable.ic_check_double);
                deliveredIcon.setImageTintList(renderCache.colorStateList(metaColor));
                deliveredIcon.setAlpha(metaLabelAlpha);
                deliveredIcon.setContentDescription(
                        root.getContext().getString(R.string.msg_delivered)
                );
            }
        } else if (message.getStatus() == DeliveryStatus.SENT) {
            if (deliveryText != null) deliveryText.setVisibility(View.GONE);
            if (deliveredIcon != null) {
                deliveredIcon.setVisibility(View.VISIBLE);
                deliveredIcon.setImageResource(R.drawable.ic_check);
                deliveredIcon.setImageTintList(renderCache.colorStateList(metaColor));
                deliveredIcon.setAlpha(metaLabelAlpha);
                deliveredIcon.setContentDescription(
                        root.getContext().getString(R.string.cd_sent)
                );
            }
        }
    }

    @NonNull
    private static String formatGroupReceipt(
            @NonNull android.content.Context context,
            @NonNull ReceiptSummary summary,
            @StringRes int templateRes) {
        String seen = GroupReceiptRules.joinNames(summary.getSeenNames());
        String unseen = GroupReceiptRules.joinNames(summary.getUnseenNames());
        if (templateRes == R.string.receipt_seen_and_unseen) {
            return context.getString(templateRes, seen, unseen);
        }
        return context.getString(templateRes, seen.isEmpty() ? unseen : seen);
    }

    private void bindReactions(@NonNull MessageRowViews views, @NonNull ChatMessage message) {
        views.updateReactionMessage(message);
        View root = views.root;
        View reactionsInclude = views.reactionsRow;
        if (reactionsInclude == null) {
            return;
        }
        ChipGroup group = views.reactionChipGroup;
        if (group == null) {
            return;
        }
        group.removeAllViews();
        boolean tombstone = MessageUiRules.isTombstone(message.isDeleted(), message.getDeletedAtEpochMs());
        List<ReactionChip> reactions = message.getReactions();
        if (tombstone || reactions == null || reactions.isEmpty()) {
            reactionsInclude.setVisibility(View.GONE);
            return;
        }
        reactionsInclude.setVisibility(View.VISIBLE);
        for (ReactionChip chip : reactions) {
            Chip view = new Chip(root.getContext());
            boolean mineReaction = chip.getReactedByMe();
            view.setText(root.getResources().getString(
                    R.string.a11y_reaction_chip, chip.getEmoji(), chip.getCount()));
            if (mineReaction) {
                // "yours" is for screen readers only; sighted users read ownership from the chip colours.
                view.setContentDescription(root.getResources().getString(
                        R.string.a11y_reaction_chip_by_me, chip.getEmoji(), chip.getCount()));
            }
            view.setCheckable(false);
            view.setClickable(true);
            TextViewCompat.setTextAppearance(view, R.style.TextAppearance_NexaChat_LabelMedium);
            view.setChipCornerRadius(root.getResources().getDimension(R.dimen.corner_full));
            // Shrink the painted pill at normal type while keeping its 48dp touch target.
            float inset = root.getResources().getDimension(R.dimen.space_xs);
            view.setChipStartPadding(inset);
            view.setChipEndPadding(inset);
            view.setTextStartPadding(inset / 2f);
            view.setTextEndPadding(inset / 2f);
            view.setChipMinHeight(root.getResources().getDimension(
                    root.getResources().getConfiguration().fontScale >= 1.3f
                            ? R.dimen.chip_min_height : R.dimen.reaction_pill_height));
            view.setEnsureMinTouchTargetSize(true);
            view.setTextColor(resolveThemeColor(
                    root.getContext(),
                    mineReaction
                            ? com.google.android.material.R.attr.colorOnSecondaryContainer
                            : com.google.android.material.R.attr.colorOnSurfaceVariant));
            view.setChipStrokeWidth(root.getResources().getDisplayMetrics().density * 1.0f);
            view.setChipStrokeColor(renderCache.colorStateList(resolveThemeColor(
                    root.getContext(),
                    mineReaction
                            ? androidx.appcompat.R.attr.colorPrimary
                            : com.google.android.material.R.attr.colorOutlineVariant)));
            view.setElevation(root.getResources().getDisplayMetrics().density * 2.0f);
            view.setChipBackgroundColor(renderCache.colorStateList(resolveThemeColor(
                    root.getContext(),
                    mineReaction
                            ? com.google.android.material.R.attr.colorSecondaryContainer
                            : com.google.android.material.R.attr.colorSurfaceContainerLowest)));
            view.setOnClickListener(v -> {
                if (actionListener != null) {
                    actionListener.onReactionTap(message.getId(), chip.getEmoji());
                }
            });
            forwardMessageLongPress(view, message);
            group.addView(view);
        }
    }

    @Nullable
    static View inflateStub(@NonNull View root, @IdRes int id) {
        ViewStub stub = root.findViewById(id);
        return stub == null ? null : stub.inflate();
    }

    private void bindAttachmentThumbnail(@NonNull ImageView target, @NonNull AttachmentDto attachment) {
        String url = attachment.contentUrl();
        String hash = attachment.getBlurHash() != null
                ? attachment.getBlurHash()
                : AttachmentBlurHashRegistry.get(attachment.getId());
        Drawable placeholder = BlurHashCache.peek(hash);
        String remoteUrl = AppConfig.absoluteMediaUrl(url);
        String cacheKey = (attachment.getId() != null ? attachment.getId() : String.valueOf(remoteUrl))
                + "|" + (attachment.getSizeBytes() != null ? attachment.getSizeBytes() : 0L);
        long blurToken = bindImage(target, remoteUrl, placeholder, cacheKey);
        if (placeholder == null && hash != null) {
            BlurHashCache.loadWithKeyedToken(target, hash, blurToken);
        }
    }

    private void bindAlbumGrid(
            @NonNull MessageRowViews views,
            @NonNull View grid,
            @NonNull ChatMessage message,
            @NonNull List<AttachmentDto> attachments) {
        grid.setVisibility(View.VISIBLE);
        int total = attachments.size();
        grid.setContentDescription(grid.getResources().getString(R.string.cd_open_attachment));
        ImageView cell0 = views.albumImage0;
        ImageView cell1 = views.albumImage1;
        View bottomRow = views.albumBottomRow;
        ImageView cell2 = views.albumImage2;
        View cell3Container = views.albumCell3Container;
        ImageView cell3 = views.albumImage3;
        TextView moreOverlay = views.albumMoreOverlay;

        bindAlbumCell(cell0, message, attachments.get(0), 1, total);
        bindAlbumCell(cell1, message, attachments.get(1), 2, total);
        if (total >= 3 && bottomRow != null && cell2 != null) {
            bottomRow.setVisibility(View.VISIBLE);
            bindAlbumCell(cell2, message, attachments.get(2), 3, total);
            if (total >= 4 && cell3Container != null && cell3 != null) {
                cell3Container.setVisibility(View.VISIBLE);
                bindAlbumCell(cell3, message, attachments.get(3), 4, total);
                if (moreOverlay != null) {
                    if (total > 4) {
                        moreOverlay.setVisibility(View.VISIBLE);
                        moreOverlay.setText(grid.getResources().getString(
                                R.string.feed_album_more, total - 4));
                    } else {
                        moreOverlay.setVisibility(View.GONE);
                    }
                }
            } else {
                if (cell3Container != null) cell3Container.setVisibility(View.GONE);
                if (moreOverlay != null) moreOverlay.setVisibility(View.GONE);
            }
        } else {
            if (bottomRow != null) bottomRow.setVisibility(View.GONE);
            if (cell3Container != null) cell3Container.setVisibility(View.GONE);
            if (moreOverlay != null) moreOverlay.setVisibility(View.GONE);
        }
    }

    private void bindAlbumCell(
            @Nullable ImageView cell,
            @NonNull ChatMessage message,
            @NonNull AttachmentDto attachment,
            int position,
            int total) {
        if (cell == null) return;
        cell.setVisibility(View.VISIBLE);
        bindAttachmentThumbnail(cell, attachment);
        // Every cell opens a different photo, so the shared "Open attachment"
        // label would make them indistinguishable to TalkBack.
        cell.setContentDescription(cell.getResources().getString(
                R.string.cd_open_attachment_position, position, total));
        cell.setOnClickListener(v -> openAttachment(message, attachment, true));
        forwardMessageLongPress(cell, message);
    }

    private static void clearAlbumGrid(@NonNull MessageRowViews views) {
        ImageView[] cells = {
                views.albumImage0, views.albumImage1, views.albumImage2, views.albumImage3};
        for (ImageView cell : cells) {
            if (cell != null) {
                Glide.with(cell).clear(cell);
                cell.setTag(null);
                cell.setImageDrawable(null);
                cell.setOnClickListener(null);
                cell.setOnLongClickListener(null);
            }
        }
    }

    private static void hideAll(View... views) {
        for (View view : views) {
            if (view != null) {
                view.setVisibility(View.GONE);
            }
        }
    }
}
