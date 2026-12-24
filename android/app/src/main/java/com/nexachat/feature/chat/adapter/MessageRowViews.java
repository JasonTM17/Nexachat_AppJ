package com.nexachat.feature.chat.adapter;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.progressindicator.CircularProgressIndicator;
import com.nexachat.R;
import com.nexachat.core.ui.components.AvatarView;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.support.ReactionChip;
import java.util.List;
/**
 * Per-row cache of bubble child view references. A RecyclerView holder keeps
 * one instance (also tagged on the root for partial binds), so rebinds do not
 * walk the include/stub hierarchy with findViewById. Lazy ViewStub children
 * are attached when inflated.
 */
final class MessageRowViews {

    final View root;
    @Nullable final View bubble;
    @Nullable final TextView safetyWarning;
    @Nullable final AvatarView senderAvatar;
    @Nullable final TextView senderName;
    @Nullable final View replyQuote;
    @Nullable TextView replyAuthor;
    @Nullable TextView replySnippet;
    @Nullable final TextView messageBody;
    @Nullable final ImageView messageImage;
    @Nullable final ImageButton playButton;
    @Nullable final TextView fileName;
    @Nullable final TextView systemLabel;
    @Nullable final View videoDurationBadge;
    @Nullable final TextView videoDurationText;
    @Nullable final View reactionsRow;
    @Nullable final ChipGroup reactionChipGroup;
    @Nullable final View bubbleMeta;
    @Nullable final TextView editedLabel;
    @Nullable final TextView timeLabel;
    @Nullable final TextView deliveryStatusText;
    @Nullable final TextView groupReceiptText;
    @Nullable final CircularProgressIndicator sendingProgress;
    @Nullable final ImageView deliveryIcon;
    @Nullable final ImageView timerIcon;
    @Nullable final ImageView starIcon;
    @Nullable final AvatarView seenAvatar;

    @Nullable View translationBlock;
    @Nullable TextView translationCaption;
    @Nullable View translationProgress;
    @Nullable TextView translationText;
    @Nullable View translationErrorRow;
    @Nullable TextView translationErrorText;
    @Nullable TextView translationRetry;
    @Nullable ImageView translationIcon;
    @Nullable View translationDivider;

    @Nullable View sharedLocationCard;
    @Nullable ImageView sharedLocationIcon;
    @Nullable TextView sharedLocationTitle;
    @Nullable TextView sharedLocationCoords;
    @Nullable ImageView sharedLocationThumb;
    @Nullable View sharedLocationOpen;

    @Nullable View sharedContactCard;
    @Nullable TextView sharedContactAvatar;
    @Nullable TextView sharedContactName;
    @Nullable TextView sharedContactPhone;
    @Nullable View sharedContactMessage;
    @Nullable View sharedContactAdd;

    @Nullable View stickerImage;

    @Nullable View albumGrid;
    @Nullable ImageView albumImage0;
    @Nullable ImageView albumImage1;
    @Nullable ImageView albumImage2;
    @Nullable ImageView albumImage3;
    @Nullable View albumBottomRow;
    @Nullable View albumCell3Container;
    @Nullable TextView albumMoreOverlay;

    @Nullable private GradientDrawable bubbleShape;
    @Nullable private Typeface italicBase;
    @Nullable private Typeface italicTypeface;
    private boolean italicCached;
    @Nullable private ChatMessage reactionMessage;

    private MessageRowViews(@NonNull View root) {
        this.root = root;
        bubble = root.findViewById(R.id.bubbleContainer);
        safetyWarning = text(root, R.id.messageSafetyWarning);
        View avatar = root.findViewById(R.id.senderAvatar);
        senderAvatar = avatar instanceof AvatarView value ? value : null;
        senderName = text(root, R.id.senderName);
        replyQuote = root.findViewById(R.id.replyQuote);
        if (replyQuote != null) {
            replyAuthor = text(replyQuote, R.id.replyAuthor);
            replySnippet = text(replyQuote, R.id.replySnippet);
        }
        messageBody = text(root, R.id.messageBody);
        messageImage = image(root, R.id.messageImage);
        View play = root.findViewById(R.id.playButton);
        playButton = play instanceof ImageButton value ? value : null;
        fileName = text(root, R.id.fileName);
        systemLabel = text(root, R.id.systemLabel);
        videoDurationBadge = root.findViewById(R.id.videoDurationBadge);
        videoDurationText = text(root, R.id.videoDurationText);
        reactionsRow = root.findViewById(R.id.reactionsRow);
        if (reactionsRow instanceof ChipGroup group) {
            reactionChipGroup = group;
        } else {
            View nested = reactionsRow == null ? null : reactionsRow.findViewById(R.id.reactionChipGroup);
            reactionChipGroup = nested instanceof ChipGroup group ? group : null;
        }
        bubbleMeta = root.findViewById(R.id.bubbleMeta);
        if (bubbleMeta != null) {
            editedLabel = text(bubbleMeta, R.id.editedLabel);
            timeLabel = text(bubbleMeta, R.id.timeLabel);
            deliveryStatusText = text(bubbleMeta, R.id.deliveryStatusText);
            groupReceiptText = text(bubbleMeta, R.id.groupReceiptText);
            View sending = bubbleMeta.findViewById(R.id.sendingProgress);
            sendingProgress = sending instanceof CircularProgressIndicator value ? value : null;
            deliveryIcon = image(bubbleMeta, R.id.deliveryIcon);
            timerIcon = image(bubbleMeta, R.id.timerIcon);
            starIcon = image(bubbleMeta, R.id.starIcon);
            View seen = bubbleMeta.findViewById(R.id.seenAvatar1);
            seenAvatar = seen instanceof AvatarView value ? value : null;
        } else {
            editedLabel = null;
            timeLabel = null;
            deliveryStatusText = null;
            groupReceiptText = null;
            sendingProgress = null;
            deliveryIcon = null;
            timerIcon = null;
            starIcon = null;
            seenAvatar = null;
        }
        View translation = root.findViewById(R.id.translationBlock);
        if (translation != null) {
            bindTranslationBlock(translation);
        }
        View location = root.findViewById(R.id.sharedLocationCard);
        if (location != null) {
            bindSharedLocationChildren(location);
        }
        View contact = root.findViewById(R.id.sharedContactCard);
        if (contact != null) {
            bindSharedContactChildren(contact);
        }
        stickerImage = root.findViewById(R.id.stickerImage);
        View album = root.findViewById(R.id.albumGrid);
        if (album != null) {
            bindAlbumGrid(album);
        }
    }

    @NonNull
    static MessageRowViews of(@NonNull View root) {
        Object tag = root.getTag(R.id.tag_message_row_views);
        if (tag instanceof MessageRowViews views) {
            return views;
        }
        MessageRowViews created = new MessageRowViews(root);
        root.setTag(R.id.tag_message_row_views, created);
        return created;
    }

    void bindTranslationBlock(@NonNull View block) {
        translationBlock = block;
        translationCaption = text(block, R.id.translationCaption);
        translationProgress = block.findViewById(R.id.translationProgress);
        translationText = text(block, R.id.translationText);
        translationErrorRow = block.findViewById(R.id.translationErrorRow);
        translationErrorText = text(block, R.id.translationErrorText);
        translationRetry = text(block, R.id.translationRetry);
        translationIcon = image(block, R.id.translationIcon);
        translationDivider = block.findViewById(R.id.translationDivider);
    }

    void bindSharedLocationChildren(@NonNull View card) {
        sharedLocationCard = card;
        sharedLocationIcon = image(card, R.id.sharedLocationIcon);
        sharedLocationTitle = text(card, R.id.sharedLocationTitle);
        sharedLocationCoords = text(card, R.id.sharedLocationCoords);
        sharedLocationThumb = image(card, R.id.sharedLocationThumb);
        sharedLocationOpen = card.findViewById(R.id.sharedLocationOpen);
    }

    void bindSharedContactChildren(@NonNull View card) {
        sharedContactCard = card;
        sharedContactAvatar = text(card, R.id.sharedContactAvatar);
        sharedContactName = text(card, R.id.sharedContactName);
        sharedContactPhone = text(card, R.id.sharedContactPhone);
        sharedContactMessage = card.findViewById(R.id.sharedContactMessage);
        sharedContactAdd = card.findViewById(R.id.sharedContactAdd);
    }

    void bindAlbumGrid(@NonNull View grid) {
        albumGrid = grid;
        albumImage0 = image(grid, R.id.albumImage0);
        albumImage1 = image(grid, R.id.albumImage1);
        albumImage2 = image(grid, R.id.albumImage2);
        albumImage3 = image(grid, R.id.albumImage3);
        albumBottomRow = grid.findViewById(R.id.albumBottomRow);
        albumCell3Container = grid.findViewById(R.id.albumCell3Container);
        albumMoreOverlay = text(grid, R.id.albumMoreOverlay);
    }

    /** Per-row bubble shape drawable: reused across binds, never shared across rows. */
    @NonNull
    GradientDrawable bubbleShape() {
        if (bubbleShape == null) {
            bubbleShape = new GradientDrawable();
        }
        return bubbleShape;
    }

    /** Keeps the row's reaction picker predicate in sync with every bind/partial rebind. */
    void updateReactionMessage(@Nullable ChatMessage message) {
        reactionMessage = message;
    }

    /** True when the latest bound message carries the viewer's own reaction for {@code emoji}. */
    boolean isMyReaction(@NonNull String emoji) {
        ChatMessage message = reactionMessage;
        List<ReactionChip> reactions = message == null ? null : message.getReactions();
        if (reactions == null) {
            return false;
        }
        for (ReactionChip reaction : reactions) {
            if (reaction.getReactedByMe() && emoji.equals(reaction.getEmoji())) {
                return true;
            }
        }
        return false;
    }

    /** Per-row italic typeface cache keyed by the TextView's current base typeface. */
    @NonNull
    Typeface italicTypefaceFor(@Nullable Typeface base) {
        if (italicCached && (base == italicTypeface || base == italicBase)) {
            return italicTypeface;
        }
        italicBase = base;
        italicTypeface = Typeface.create(base, Typeface.ITALIC);
        italicCached = true;
        return italicTypeface;
    }

    @Nullable
    private static TextView text(@NonNull View parent, int id) {
        View view = parent.findViewById(id);
        return view instanceof TextView value ? value : null;
    }

    @Nullable
    private static ImageView image(@NonNull View parent, int id) {
        View view = parent.findViewById(id);
        return view instanceof ImageView value ? value : null;
    }
}
