package com.nexachat.feature.inbox.adapter;

import android.content.Context;
import android.content.res.ColorStateList;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.widget.TextViewCompat;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.R;
import com.nexachat.core.ui.components.AvatarView;
import com.nexachat.core.ui.components.ChatUiRules;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.data.support.ContactDirectory;
import com.nexachat.feature.inbox.model.CallPreviewIcon;
import com.nexachat.feature.inbox.model.InboxBadgeRules;
import com.nexachat.feature.inbox.model.InboxRowPreviewRules;
import com.nexachat.feature.inbox.model.InboxRowTypography;
import com.nexachat.feature.inbox.model.InboxPreviewKind;
import com.nexachat.feature.label.model.ConversationLabel;
import com.nexachat.feature.label.model.LabelChipColors;
import com.nexachat.feature.streak.ui.StreakBadge;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Inbox conversation rows with unread badge and relative timestamps.
 */
public final class ConversationListAdapter extends ListAdapter<ConversationSummary, ConversationListAdapter.Holder> {

    private static final Object DRAFT_PAYLOAD = new Object();
    private static final Object GROUP_CALL_PAYLOAD = new Object();
    private static final Object LABELS_PAYLOAD = new Object();
    private static final Object ALIAS_PAYLOAD = new Object();

    public interface Listener {
        void onConversationClick(@NonNull String conversationId);
        void onConversationLongClick(@NonNull ConversationSummary conversation);
    }

    private final Listener listener;
    private List<ConversationLabel> labelDefinitions = List.of();
    @NonNull
    private Map<String, String> composerDrafts = Map.of();
    @NonNull
    private Map<String, com.nexachat.feature.groupcall.dto.GroupCallActiveDto> activeGroupCalls = Map.of();
    @NonNull
    private ContactDirectory contactDirectory = ContactDirectory.empty();
    @Nullable
    private final String currentUserId;
    @NonNull
    private final String justNowLabel;
    @NonNull
    private final String yesterdayLabel;

    public ConversationListAdapter(
            @NonNull Listener listener,
            @Nullable String currentUserId,
            @NonNull String justNowLabel,
            @NonNull String yesterdayLabel
    ) {
        super(DIFF);
        this.listener = listener;
        this.currentUserId = currentUserId;
        this.justNowLabel = justNowLabel;
        this.yesterdayLabel = yesterdayLabel;
    }

    private static final DiffUtil.ItemCallback<ConversationSummary> DIFF =
            new DiffUtil.ItemCallback<ConversationSummary>() {
                @Override
                public boolean areItemsTheSame(
                        @NonNull ConversationSummary oldItem,
                        @NonNull ConversationSummary newItem
                ) {
                    return oldItem.getId().equals(newItem.getId());
                }

                @Override
                public boolean areContentsTheSame(
                        @NonNull ConversationSummary oldItem,
                        @NonNull ConversationSummary newItem
                ) {
                    return oldItem.equals(newItem);
                }
            };

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_inbox_conversation, parent, false);
        return new Holder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        ConversationSummary conversation = getItem(position);
        holder.bind(conversation, currentUserId, justNowLabel, yesterdayLabel, listener,
                labelDefinitions, composerDrafts.get(conversation.getId()),
                activeGroupCalls.get(conversation.getId()), contactDirectory);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position, @NonNull List<Object> payloads) {
        ConversationSummary conversation = getItem(position);
        if (conversation == holder.boundConversation && !payloads.isEmpty()
                && payloads.stream().allMatch(payload -> payload == DRAFT_PAYLOAD)) {
            holder.bindDraft(conversation, currentUserId, composerDrafts.get(conversation.getId()));
            return;
        }
        if (conversation == holder.boundConversation && !payloads.isEmpty()
                && payloads.stream().allMatch(payload -> payload == GROUP_CALL_PAYLOAD)) {
            holder.bindGroupCallBadge(conversation, activeGroupCalls.get(conversation.getId()));
            return;
        }
        if (conversation == holder.boundConversation && !payloads.isEmpty()
                && payloads.stream().allMatch(payload -> payload == LABELS_PAYLOAD)) {
            holder.bindLabelsOnly(conversation, labelDefinitions);
            return;
        }
        if (conversation == holder.boundConversation && !payloads.isEmpty()
                && payloads.stream().allMatch(payload -> payload == ALIAS_PAYLOAD)) {
            holder.bindAliasOnly(conversation, contactDirectory);
            return;
        }
        onBindViewHolder(holder, position);
    }

    @Override
    public void onViewRecycled(@NonNull Holder holder) {
        holder.clearMuteExpiry();
        super.onViewRecycled(holder);
    }

    public void setLabelDefinitions(@NonNull List<ConversationLabel> labels) {
        if (labelDefinitions.equals(labels)) return;
        labelDefinitions = List.copyOf(labels);
        notifyItemRangeChanged(0, getItemCount(), LABELS_PAYLOAD);
    }

    public void setActiveGroupCalls(
            @NonNull Map<String, com.nexachat.feature.groupcall.dto.GroupCallActiveDto> calls) {
        Map<String, com.nexachat.feature.groupcall.dto.GroupCallActiveDto> next = Map.copyOf(calls);
        Map<String, com.nexachat.feature.groupcall.dto.GroupCallActiveDto> previous = activeGroupCalls;
        activeGroupCalls = next;
        List<ConversationSummary> conversations = getCurrentList();
        for (int position = 0; position < conversations.size(); position++) {
            String conversationId = conversations.get(position).getId();
            var prev = previous.get(conversationId);
            var curr = next.get(conversationId);
            boolean same = (prev == null && curr == null)
                    || (prev != null && curr != null
                            && prev.isActive() == curr.isActive()
                            && prev.getParticipants() == curr.getParticipants()
                            && prev.isVideo() == curr.isVideo());
            if (!same) {
                notifyItemChanged(position, GROUP_CALL_PAYLOAD);
            }
        }
    }

    /** Applies the owner's private contact aliases and rebinds visible labels. */
    public void setContactDirectory(@NonNull ContactDirectory directory) {
        ContactDirectory next = directory == null ? ContactDirectory.empty() : directory;
        if (contactDirectory.equals(next)) {
            return;
        }
        contactDirectory = next;
        notifyItemRangeChanged(0, getItemCount(), ALIAS_PAYLOAD);
    }

    public void setComposerDrafts(@NonNull Map<String, String> drafts) {
        Map<String, String> next = Map.copyOf(drafts);
        if (composerDrafts.equals(next)) {
            return;
        }
        Map<String, String> previous = composerDrafts;
        composerDrafts = next;
        List<ConversationSummary> conversations = getCurrentList();
        for (int position = 0; position < conversations.size(); position++) {
            String conversationId = conversations.get(position).getId();
            if (!Objects.equals(previous.get(conversationId), next.get(conversationId))) {
                notifyItemChanged(position, DRAFT_PAYLOAD);
            }
        }
    }

    static final class Holder extends RecyclerView.ViewHolder {
        private final AvatarView avatar;
        private final TextView title;
        private final TextView time;
        private final TextView preview;
        private final ImageView previewTypeIcon;
        private final ImageView pinIndicator;
        private final TextView unreadBadge;
        private final ImageView muteIcon;
        private final StreakBadge streakBadge;
        @Nullable private final TextView groupCallBadge;
        private final ChipGroup labelChips;
        @Nullable private ConversationSummary boundConversation;
        @Nullable private Runnable muteExpiryRefresh;
        @NonNull private ContactDirectory contactDirectory = ContactDirectory.empty();

        Holder(@NonNull View itemView) {
            super(itemView);
            avatar = itemView.findViewById(R.id.avatar);
            title = itemView.findViewById(R.id.title);
            time = itemView.findViewById(R.id.time);
            preview = itemView.findViewById(R.id.preview);
            previewTypeIcon = itemView.findViewById(R.id.previewTypeIcon);
            pinIndicator = itemView.findViewById(R.id.pinIndicator);
            unreadBadge = itemView.findViewById(R.id.unreadBadge);
            muteIcon = itemView.findViewById(R.id.muteIcon);
            streakBadge = itemView.findViewById(R.id.streakBadge);
            groupCallBadge = itemView.findViewById(R.id.groupCallBadge);
            labelChips = itemView.findViewById(R.id.labelChips);
        }

        void bind(
                @NonNull ConversationSummary conversation,
                @Nullable String currentUserId,
                @NonNull String justNowLabel,
                @NonNull String yesterdayLabel,
                @NonNull Listener listener,
                @NonNull List<ConversationLabel> labelDefinitions,
                @Nullable String composerDraft,
                @Nullable com.nexachat.feature.groupcall.dto.GroupCallActiveDto activeGroupCall,
                @NonNull ContactDirectory contactDirectory
        ) {
            clearMuteExpiry();
            boundConversation = conversation;
            this.contactDirectory = contactDirectory;
            String displayTitle = ConversationPreviewHelper.displayTitle(
                    itemView.getContext(), conversation, contactDirectory);
            title.setText(displayTitle);
            float fontScale = itemView.getResources().getConfiguration().fontScale;
            title.setMaxLines(fontScale >= 1.3f ? 2 : 1);
            preview.setMaxLines(fontScale >= 1.3f ? 2 : 1);
            avatar.setName(displayTitle);
            avatar.setAvatarUrl(conversation.getDisplayAvatar());
            Boolean onlineStatus = InboxBadgeRules.resolveOnlineStatus(conversation);
            avatar.setOnlineStatus(onlineStatus);
            applyTitlePresenceDescription(displayTitle, onlineStatus);

            boolean unread = conversation.getUnreadCount() > 0;
            InboxRowTypography.applyUnreadWeight(title, unread);
            bindPreview(conversation, currentUserId, composerDraft);

            Long at = conversation.getLastMessageAtEpochMs();
            if (at != null) {
                time.setVisibility(View.VISIBLE);
                time.setText(ChatUiRules.resolveRelativeTimeLabel(
                        at,
                        System.currentTimeMillis(),
                        justNowLabel,
                        yesterdayLabel
                ));
                int timeColor = resolveThemeColor(
                        itemView.getContext(),
                        unread ? androidx.appcompat.R.attr.colorPrimary : com.google.android.material.R.attr.colorOnSurfaceVariant
                );
                time.setTextColor(timeColor);
                InboxRowTypography.applyUnreadWeight(time, unread);
            } else {
                time.setVisibility(View.GONE);
            }

            if (unread) {
                int count = conversation.getUnreadCount();
                unreadBadge.setVisibility(View.VISIBLE);
                unreadBadge.setText(InboxBadgeRules.formatUnreadCount(count));
                unreadBadge.setContentDescription(itemView.getResources().getQuantityString(
                        R.plurals.inbox_unread_messages, count, count));
            } else {
                unreadBadge.setVisibility(View.GONE);
                unreadBadge.setContentDescription(null);
            }

            if (pinIndicator != null) {
                pinIndicator.setVisibility(conversation.isPinned() ? View.VISIBLE : View.GONE);
            }
            if (streakBadge != null) {
                streakBadge.setStreak(conversation.getStreakCount(), conversation.isStreakAtRisk());
            }
            applyGroupCallBadge(conversation, activeGroupCall);
            bindMuteIndicator(conversation);
            applyTitleVerticalAlignment();
            bindLabelChips(conversation, labelDefinitions);

            itemView.setContentDescription(rowAccessibilityDescription());
            itemView.setOnClickListener(v -> listener.onConversationClick(conversation.getId()));
            itemView.setOnLongClickListener(v -> {
                listener.onConversationLongClick(conversation);
                return true;
            });
        }

        void bindLabelsOnly(
                @NonNull ConversationSummary conversation,
                @NonNull List<ConversationLabel> labelDefinitions) {
            boundConversation = conversation;
            bindLabelChips(conversation, labelDefinitions);
            itemView.setContentDescription(rowAccessibilityDescription());
        }

        void bindAliasOnly(
                @NonNull ConversationSummary conversation,
                @NonNull ContactDirectory contactDirectory) {
            boundConversation = conversation;
            this.contactDirectory = contactDirectory;
            String displayTitle = ConversationPreviewHelper.displayTitle(
                    itemView.getContext(), conversation, contactDirectory);
            title.setText(displayTitle);
            avatar.setName(displayTitle);
            applyTitlePresenceDescription(displayTitle, InboxBadgeRules.resolveOnlineStatus(conversation));
            itemView.setContentDescription(rowAccessibilityDescription());
        }

        private void bindLabelChips(
                @NonNull ConversationSummary conversation,
                @NonNull List<ConversationLabel> labelDefinitions) {
            if (labelChips == null) return;
            labelChips.removeAllViews();
            boolean night = (itemView.getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            float density = itemView.getResources().getDisplayMetrics().density;
            for (String labelId : conversation.getLabelIds()) {
                ConversationLabel label = labelDefinitions.stream()
                        .filter(item -> item.getId().equals(labelId))
                        .findFirst()
                        .orElse(null);
                if (label == null) continue;
                int labelArgb = label.getColor().getBackgroundColor();
                Chip chip = new Chip(itemView.getContext());
                TextViewCompat.setTextAppearance(chip, R.style.TextAppearance_NexaChat_LabelSmall);
                chip.setText(label.getName());
                chip.setTextColor(LabelChipColors.textArgb(labelArgb, night));
                chip.setChipBackgroundColor(ColorStateList.valueOf(
                        LabelChipColors.backgroundArgb(labelArgb, night)));
                chip.setChipStrokeWidth(0f);
                chip.setChipCornerRadius(12f * density);
                chip.setEnsureMinTouchTargetSize(false);
                chip.setChipMinHeight(24f * density);
                chip.setChipStartPadding(8f * density);
                chip.setChipEndPadding(8f * density);
                chip.setTextStartPadding(0f);
                chip.setTextEndPadding(0f);
                chip.setClickable(false);
                chip.setCheckable(false);
                chip.setFocusable(false);
                chip.setContentDescription(itemView.getContext().getString(
                        R.string.label_chip_description, label.getName()));
                labelChips.addView(chip, new ChipGroup.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            labelChips.setVisibility(labelChips.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        }

        void bindGroupCallBadge(
                @NonNull ConversationSummary conversation,
                @Nullable com.nexachat.feature.groupcall.dto.GroupCallActiveDto activeGroupCall) {
            boundConversation = conversation;
            applyGroupCallBadge(conversation, activeGroupCall);
            applyTitleVerticalAlignment();
            itemView.setContentDescription(rowAccessibilityDescription());
        }

        private void applyGroupCallBadge(
                @NonNull ConversationSummary conversation,
                @Nullable com.nexachat.feature.groupcall.dto.GroupCallActiveDto activeGroupCall) {
            if (groupCallBadge == null) return;
            boolean show = conversation.isGroup()
                    && activeGroupCall != null
                    && activeGroupCall.isActive()
                    && activeGroupCall.getParticipants() > 0;
            if (!show) {
                groupCallBadge.setVisibility(View.GONE);
                groupCallBadge.setContentDescription(null);
                return;
            }
            int count = activeGroupCall.getParticipants();
            groupCallBadge.setVisibility(View.VISIBLE);
            groupCallBadge.setText(itemView.getResources().getQuantityString(
                    R.plurals.group_call_inbox_badge, count, count));
            groupCallBadge.setContentDescription(itemView.getResources().getQuantityString(
                    activeGroupCall.isVideo()
                            ? R.plurals.group_call_inbox_cd_video
                            : R.plurals.group_call_inbox_cd_voice,
                    count, count));
        }

        void bindDraft(
                @NonNull ConversationSummary conversation,
                @Nullable String currentUserId,
                @Nullable String composerDraft
        ) {
            clearMuteExpiry();
            boundConversation = conversation;
            bindPreview(conversation, currentUserId, composerDraft);
            bindMuteIndicator(conversation);
            applyTitleVerticalAlignment();
            itemView.setContentDescription(rowAccessibilityDescription());
        }

        private void bindPreview(
                @NonNull ConversationSummary conversation,
                @Nullable String currentUserId,
                @Nullable String composerDraft
        ) {
            boolean unread = conversation.getUnreadCount() > 0;
            boolean deletedPreview = conversation.getLastMessageDeleted();
            boolean hasDraft = composerDraft != null && !composerDraft.isBlank();
            String previewText = ConversationPreviewHelper.previewText(
                    itemView.getContext(),
                    conversation,
                    currentUserId,
                    hasDraft ? composerDraft : null,
                    contactDirectory
            );
            boolean hasPreviewLine = InboxRowPreviewRules.hasPreviewLine(previewText);
            if (hasPreviewLine) {
                preview.setVisibility(View.VISIBLE);
                preview.setText(previewText);
            } else {
                preview.setVisibility(View.GONE);
                preview.setText("");
            }
            InboxRowTypography.applyPreviewStyle(preview, unread, deletedPreview, hasDraft);
            boolean missedCall = ConversationPreviewHelper.isMissedCall(conversation, currentUserId);
            int previewColor = resolveThemeColor(
                    itemView.getContext(),
                    hasDraft
                            ? androidx.appcompat.R.attr.colorPrimary
                            : missedCall
                                    ? androidx.appcompat.R.attr.colorError
                                    : unread && !deletedPreview
                                            ? com.google.android.material.R.attr.colorOnSurface
                                            : com.google.android.material.R.attr.colorOnSurfaceVariant
            );
            preview.setTextColor(previewColor);
            InboxPreviewKind previewKind = ConversationPreviewHelper.previewKind(conversation);
            int previewIcon = 0;
            if (conversation.isLastMessageEncrypted()) {
                previewIcon = R.drawable.ic_lock;
            } else if (previewKind == InboxPreviewKind.PHOTO) {
                previewIcon = R.drawable.ic_image;
            } else if (previewKind == InboxPreviewKind.VOICE) {
                previewIcon = R.drawable.ic_mic;
            } else if (previewKind == InboxPreviewKind.FILE) {
                previewIcon = R.drawable.ic_description;
            } else if (previewKind == InboxPreviewKind.CALL) {
                previewIcon = CallPreviewIcon.forCall(
                        conversation.getLastMessageContent(), missedCall);
            }
            if (!hasPreviewLine || previewIcon == 0 || hasDraft) {
                previewTypeIcon.setVisibility(View.GONE);
            } else {
                previewTypeIcon.setImageResource(previewIcon);
                previewTypeIcon.setImageTintList(android.content.res.ColorStateList.valueOf(previewColor));
                previewTypeIcon.setVisibility(View.VISIBLE);
            }
        }

        /**
         * One focus target per row: the clickable row announces its own merged
         * content — title, time, preview, unread count, then the conditional
         * badge and label descriptions — in the order pinned for
         * {@code conversationList} rows by
         * docs/quality/a11y-critical-screens.md §4.2. Child views keep their
         * own labels but stop being announced separately once the row carries
         * one, so nothing the merged children said is lost.
         */
        private String rowAccessibilityDescription() {
            List<String> parts = new ArrayList<>();
            CharSequence titleDesc = title.getContentDescription();
            parts.add(titleDesc != null ? titleDesc.toString() : title.getText().toString());
            addVisibleText(parts, time);
            addVisibleText(parts, preview);
            addVisibleDescription(parts, unreadBadge);
            addVisibleDescription(parts, groupCallBadge);
            addVisibleDescription(parts, streakBadge);
            addVisibleDescription(parts, pinIndicator);
            addVisibleDescription(parts, muteIcon);
            if (labelChips != null) {
                for (int index = 0; index < labelChips.getChildCount(); index++) {
                    addVisibleDescription(parts, labelChips.getChildAt(index));
                }
            }
            return String.join(", ", parts);
        }

        private static void addVisibleText(List<String> parts, @Nullable TextView view) {
            if (view == null || view.getVisibility() != View.VISIBLE) {
                return;
            }
            CharSequence text = view.getText();
            if (text != null && text.length() > 0) {
                parts.add(text.toString());
            }
        }

        private static void addVisibleDescription(List<String> parts, @Nullable View view) {
            if (view == null || view.getVisibility() != View.VISIBLE) {
                return;
            }
            CharSequence description = view.getContentDescription();
            if (description != null && description.length() > 0) {
                parts.add(description.toString());
            }
        }

        private void applyTitlePresenceDescription(
                @NonNull String displayTitle,
                @Nullable Boolean onlineStatus
        ) {
            if (onlineStatus == null) {
                title.setContentDescription(null);
                return;
            }
            int presenceRes = Boolean.TRUE.equals(onlineStatus)
                    ? R.string.cd_online_status
                    : R.string.presence_offline;
            title.setContentDescription(
                    displayTitle + ", " + itemView.getContext().getString(presenceRes));
        }

        private void applyTitleVerticalAlignment() {
            boolean hasPreviewLine = preview.getVisibility() == View.VISIBLE;
            boolean hasTrailingBadges = (unreadBadge != null && unreadBadge.getVisibility() == View.VISIBLE)
                    || (groupCallBadge != null && groupCallBadge.getVisibility() == View.VISIBLE)
                    || (pinIndicator != null && pinIndicator.getVisibility() == View.VISIBLE)
                    || (muteIcon != null && muteIcon.getVisibility() == View.VISIBLE)
                    || (streakBadge != null && streakBadge.getVisibility() == View.VISIBLE);
            ConstraintLayout.LayoutParams titleParams = (ConstraintLayout.LayoutParams) title.getLayoutParams();
            titleParams.topToTop = R.id.avatar;
            if (hasPreviewLine || hasTrailingBadges) {
                titleParams.bottomToBottom = ConstraintLayout.LayoutParams.UNSET;
            } else {
                titleParams.bottomToBottom = R.id.avatar;
            }
            title.setLayoutParams(titleParams);
        }

        private void bindMuteIndicator(@NonNull ConversationSummary conversation) {
            if (muteIcon == null) return;
            long now = System.currentTimeMillis();
            muteIcon.setVisibility(conversation.isMutedAt(now) ? View.VISIBLE : View.GONE);
            long refreshDelay = MuteIndicatorRules.refreshDelayMillis(
                    conversation.isMuted(), conversation.getMutedUntilEpochMs(), now);
            if (refreshDelay <= 0L) return;

            Runnable refresh = new Runnable() {
                @Override public void run() {
                    // A holder detached without recycle (scrap/cache) must not
                    // keep reposting refreshes against its stale conversation.
                    if (boundConversation != conversation
                            || !itemView.isAttachedToWindow()) return;
                    muteExpiryRefresh = null;
                    bindMuteIndicator(conversation);
                    // The mute badge folds into the row description, so an
                    // expired mute must drop out of it in the same refresh.
                    itemView.setContentDescription(rowAccessibilityDescription());
                }
            };
            muteExpiryRefresh = refresh;
            itemView.postDelayed(refresh, refreshDelay);
        }

        void clearMuteExpiry() {
            if (muteExpiryRefresh != null) {
                itemView.removeCallbacks(muteExpiryRefresh);
                muteExpiryRefresh = null;
            }
            boundConversation = null;
        }

        private static int resolveThemeColor(@NonNull Context context, int attr) {
            TypedValue value = new TypedValue();
            if (!context.getTheme().resolveAttribute(attr, value, true)) {
                return 0;
            }
            if (value.resourceId != 0) {
                return ContextCompat.getColor(context, value.resourceId);
            }
            return value.data;
        }
    }
}
