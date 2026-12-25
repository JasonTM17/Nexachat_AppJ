package com.nexachat.feature.feed.adapter;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.widget.TextViewCompat;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.signature.ObjectKey;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.nexachat.R;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.ui.support.ReactionPicker;
import com.nexachat.core.ui.support.ReactionSet;
import com.nexachat.core.ui.components.AvatarView;
import com.nexachat.core.ui.components.RelativeTimeText;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import com.nexachat.feature.feed.model.FeedAudienceRules;
import com.nexachat.feature.feed.model.FeedRules;
import com.nexachat.feature.feed.model.FeedTimeRules;
import com.nexachat.feature.feed.repository.FeedRepository;
import com.nexachat.feature.feed.service.FeedVideoController;
/**
 * Public feed rows: author header, edited badge, optional image or Media3 video player,
 * reaction pills, and comment count.
 */
public final class PostAdapter extends ListAdapter<FeedRepository.Post, PostAdapter.Holder> {

    private static final Object MANAGE_MODE_PAYLOAD = new Object();

    /** What the list does when a row, author, reaction, or menu is tapped. */
    public interface Listener {
        void onOpenPost(@NonNull FeedRepository.Post post);

        void onPostMenu(@NonNull FeedRepository.Post post, @NonNull View anchor);

        void onReactionTap(@NonNull FeedRepository.Post post, @NonNull String emoji);

        void onReactionPeople(@NonNull FeedRepository.Post post, @NonNull String emoji);

        default void onEditPost(@NonNull FeedRepository.Post post) { }

        default void onDeletePost(@NonNull FeedRepository.Post post) { }

        default void onShareToChat(@NonNull FeedRepository.Post post) { }

        default void onOpenAuthor(@NonNull FeedRepository.Author author, boolean isMine) { }

        default void onOpenPhoto(@NonNull FeedRepository.Post post, int index) {
            onOpenPost(post);
        }
    }

    private static final DiffUtil.ItemCallback<FeedRepository.Post> DIFF =
            new DiffUtil.ItemCallback<>() {
                @Override
                public boolean areItemsTheSame(
                        @NonNull FeedRepository.Post oldItem,
                        @NonNull FeedRepository.Post newItem) {
                    return oldItem.id().equals(newItem.id());
                }

                @Override
                public boolean areContentsTheSame(
                        @NonNull FeedRepository.Post oldItem,
                        @NonNull FeedRepository.Post newItem) {
                    return oldItem.equals(newItem);
                }
            };

    private boolean managingOwnPosts;

    public void setManagingOwnPosts(boolean managing) {
        if (managingOwnPosts == managing) return;
        managingOwnPosts = managing;
        notifyItemRangeChanged(0, getItemCount(), MANAGE_MODE_PAYLOAD);
    }

    private final Listener listener;
    @Nullable private final FeedVideoController videoController;
    private final Map<String, Integer> carouselPositions = new HashMap<>();

    public PostAdapter(@NonNull Listener listener) {
        this(listener, null);
    }

    public PostAdapter(
            @NonNull Listener listener, @Nullable FeedVideoController videoController) {
        super(DIFF);
        this.listener = listener;
        this.videoController = videoController;
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View row = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_feed_post, parent, false);
        return new Holder(row);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position, @NonNull List<Object> payloads) {
        FeedRepository.Post post = getItem(position);
        if (holder.boundPost != null && holder.boundPost.id().equals(post.id())
                && !payloads.isEmpty()
                && payloads.stream().allMatch(payload -> payload == MANAGE_MODE_PAYLOAD)) {
            holder.boundPost = post;
            bindManageActions(holder, post);
            return;
        }
        onBindViewHolder(holder, position);
    }

    private void bindManageActions(@NonNull Holder holder, @NonNull FeedRepository.Post post) {
        boolean manage = managingOwnPosts && post.mine();
        holder.quickEdit.setVisibility(manage ? View.VISIBLE : View.GONE);
        holder.quickDelete.setVisibility(manage ? View.VISIBLE : View.GONE);
        holder.quickEdit.setOnClickListener(manage ? v -> listener.onEditPost(post) : null);
        holder.quickDelete.setOnClickListener(manage ? v -> listener.onDeletePost(post) : null);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        FeedRepository.Post post = getItem(position);
        holder.owner = this;
        holder.boundPost = post;
        Context context = holder.itemView.getContext();
        String author = post.author().displayName() == null ? "" : post.author().displayName();
        holder.author.setText(author);
        holder.avatar.setName(author);
        holder.avatar.setAvatarUrl(post.author().avatarUrl());
        holder.avatar.setOnlineStatus(null);
        holder.time.setText(relativeTime(context, post.createdAt()));
        boolean edited = post.editedAt() != null && !post.editedAt().isBlank();
        holder.edited.setVisibility(edited ? View.VISIBLE : View.GONE);
        bindAudience(holder.audience, post.audience());

        String body = post.body();
        boolean hasBody = body != null && !body.isBlank();
        holder.body.setVisibility(hasBody ? View.VISIBLE : View.GONE);
        if (hasBody) {
            holder.body.setText(body);
        }

        ReactionPicker picker = ensureReactionPicker(holder);
        picker.offerRemoval(FeedRules.removalOnlyEmoji(post.reactions()));
        picker.bindLongPress(holder.authorHeader);
        picker.bindLongPress(holder.like);
        bindLike(holder.like, post);
        bindImages(holder, post, picker);
        bindVideo(videoController, holder, post);
        if (holder.videoContainer.getVisibility() == View.VISIBLE) {
            picker.bindLongPress(holder.videoPlayPause);
            picker.bindMedia(holder.videoContainer, holder.videoDoubleTap);
        }
        bindReactions(holder, post);

        holder.comments.setText(post.commentCount() == 0
                ? context.getString(R.string.feed_comment_count_zero)
                : context.getResources().getQuantityString(R.plurals.feed_comment_count,
                        post.commentCount(), post.commentCount()));
        holder.comments.setOnClickListener(ignored -> listener.onOpenPost(post));
        holder.share.setOnClickListener(ignored -> listener.onShareToChat(post));
        holder.itemView.setOnClickListener(ignored -> listener.onOpenPost(post));
        holder.authorHeader.setOnClickListener(
                ignored -> listener.onOpenAuthor(post.author(), post.mine()));
        bindManageActions(holder, post);
        holder.menu.setOnClickListener(anchor -> listener.onPostMenu(post, anchor));
    }

    @Override
    public void onViewDetachedFromWindow(@NonNull Holder holder) {
        if (videoController != null) {
            videoController.onRecycled(holder, holder.videoPlayer);
        } else {
            holder.videoPlayer.setPlayer(null);
        }
        super.onViewDetachedFromWindow(holder);
    }

    @Override
    public void onViewRecycled(@NonNull Holder holder) {
        ReactionPicker.clear(holder.itemView);
        holder.reactionPicker = null;
        holder.like.setOnClickListener(null);
        // No Glide.clear() here: clearing on recycle cancels nothing that the next
        // bind does not replace, and it dropped the memory-cached bitmap so a scroll
        // back re-decoded the same image. bindImage() rebinds or hides the target on
        // every bind, so a stale row image cannot survive.
        if (holder.pageChangeCallback != null && holder.pageCallbackRegistered) {
            holder.imagePager.unregisterOnPageChangeCallback(holder.pageChangeCallback);
            holder.pageCallbackRegistered = false;
        }
        holder.imagePager.setAdapter(null);
        holder.mediaBound = false;
        holder.mediaPostId = null;
        holder.mediaImages = List.of();
        holder.mediaImageCount = 0;
        holder.boundPost = null;
        if (videoController != null) {
            videoController.onRecycled(holder, holder.videoPlayer);
        } else {
            holder.videoPlayer.setPlayer(null);
        }
        super.onViewRecycled(holder);
    }

    private ReactionPicker ensureReactionPicker(@NonNull Holder holder) {
        ReactionPicker existing = holder.reactionPicker;
        if (existing != null) {
            return existing;
        }
        // One picker per holder, with callbacks that resolve the holder's current post,
        // so rebinding a row does not replace the picker and invalidate child media
        // touch listeners bound to it.
        ReactionPicker picker = ReactionPicker.bind(holder.itemView,
                emoji -> {
                    FeedRepository.Post current = holder.boundPost;
                    return current != null && FeedRules.hasReaction(current.reactions(), emoji);
                },
                emoji -> {
                    FeedRepository.Post current = holder.boundPost;
                    if (current != null) listener.onReactionTap(current, emoji);
                }, null);
        holder.reactionPicker = picker;
        return picker;
    }

    private void triggerHeartReaction(@NonNull ImageView heart, @NonNull FeedRepository.Post post) {
        heart.animate().cancel();
        if (ValueAnimator.areAnimatorsEnabled()) {
            heart.setScaleX(0.4f);
            heart.setScaleY(0.4f);
            heart.setAlpha(0f);
            heart.animate().alpha(0.95f).scaleX(1.15f).scaleY(1.15f).setDuration(180L)
                    .withEndAction(() -> heart.animate().alpha(0f).scaleX(1.35f)
                            .scaleY(1.35f).setStartDelay(220L).setDuration(220L).start())
                    .start();
        } else {
            heart.setAlpha(0f);
        }
        if (!FeedRules.hasReaction(post.reactions(), "❤️")) {
            listener.onReactionTap(post, "❤️");
        }
    }

    private void bindImages(@NonNull Holder holder, @NonNull FeedRepository.Post post,
                            @NonNull ReactionPicker picker) {
        List<FeedRepository.Image> resolved = post.resolvedImages();
        if (sameMediaBinding(holder.mediaBound, holder.mediaPostId, holder.mediaImages,
                post.id(), resolved)) {
            // Same post identity and same media URLs: the pager adapter, page callback,
            // current page and single-image request are still valid for this holder.
            return;
        }
        if (holder.pageCallbackRegistered) {
            if (holder.pageChangeCallback != null) {
                holder.imagePager.unregisterOnPageChangeCallback(holder.pageChangeCallback);
            }
            holder.pageCallbackRegistered = false;
        }
        if (resolved.isEmpty()) {
            Glide.with(holder.image).clear(holder.image);
            holder.imagePager.setAdapter(null);
            holder.imagePager.setVisibility(View.GONE);
            holder.imageCountBadge.setVisibility(View.GONE);
            holder.image.setVisibility(View.GONE);
            holder.imageFrame.setVisibility(View.GONE);
            markMediaBound(holder, post, resolved, 0);
            return;
        }
        if (resolved.size() == 1) {
            holder.imagePager.setAdapter(null);
            holder.imagePager.setVisibility(View.GONE);
            holder.imageCountBadge.setVisibility(View.GONE);
            holder.image.setVisibility(View.VISIBLE);
            bindImage(holder, holder.imageFrame, holder.image, resolved.get(0), post.id());
            picker.bindMedia(holder.image, holder.imageDoubleTap);
            markMediaBound(holder, post, resolved, 1);
            return;
        }
        Glide.with(holder.image).clear(holder.image);
        holder.image.setVisibility(View.GONE);
        holder.imageFrame.setVisibility(View.VISIBLE);
        holder.imagePager.setVisibility(View.VISIBLE);
        final PostMediaPagerAdapter pagerAdapter;
        if (holder.imagePager.getAdapter() instanceof PostMediaPagerAdapter existing) {
            pagerAdapter = existing;
        } else {
            pagerAdapter = new PostMediaPagerAdapter();
            holder.imagePager.setAdapter(pagerAdapter);
        }
        pagerAdapter.submitImages(resolved, picker, holder.pagerInteractionListener);
        int restoredIndex = Math.max(0, Math.min(
                carouselPositions.getOrDefault(post.id(), 0), resolved.size() - 1));
        if (holder.imagePager.getCurrentItem() != restoredIndex) {
            holder.imagePager.setCurrentItem(restoredIndex, false);
        }
        holder.imagePager.setClipToOutline(true);
        holder.imageCountBadge.setVisibility(View.VISIBLE);
        holder.imageCountBadge.setText(holder.itemView.getContext()
                .getString(R.string.feed_carousel_counter, restoredIndex + 1, resolved.size()));
        if (holder.pageChangeCallback != null && !holder.pageCallbackRegistered) {
            holder.imagePager.registerOnPageChangeCallback(holder.pageChangeCallback);
            holder.pageCallbackRegistered = true;
        }
        markMediaBound(holder, post, resolved, resolved.size());
    }

    public static boolean sameMediaBinding(
            boolean mediaBound,
            @Nullable String mediaPostId,
            @NonNull List<FeedRepository.Image> mediaImages,
            @NonNull String postId,
            @NonNull List<FeedRepository.Image> resolved) {
        return mediaBound
                && Objects.equals(mediaPostId, postId)
                && mediaImages.equals(resolved);
    }

    private static void markMediaBound(
            @NonNull Holder holder,
            @NonNull FeedRepository.Post post,
            @NonNull List<FeedRepository.Image> resolved,
            int imageCount) {
        holder.mediaBound = true;
        holder.mediaPostId = post.id();
        holder.mediaImages = List.copyOf(resolved);
        holder.mediaImageCount = imageCount;
    }

    private static void bindImage(
            @NonNull Holder holder,
            @NonNull View imageFrame,
            @NonNull ImageView image,
            @Nullable FeedRepository.Image model,
            @NonNull String postId) {
        String absolute = model == null ? null : AppConfig.absoluteMediaUrl(model.url());
        if (absolute == null) {
            // No url, or an absolute URL off the API origin: nothing to load.
            Glide.with(image).clear(image);
            imageFrame.setVisibility(View.GONE);
            return;
        }
        image.setClipToOutline(true);
        imageFrame.setVisibility(View.VISIBLE);
        Glide.with(image)
                .load(absolute)
                .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
                // Post id plus the API-origin image URL: stable across binds, distinct
                // per post, and free of any bearer token.
                .signature(new ObjectKey(postId + "|" + absolute))
                .centerCrop()
                .listener(holder.imageLoadListener)
                .into(image);
    }

    public static void bindVideo(
            @Nullable FeedVideoController videoController,
            @NonNull Holder holder,
            @NonNull FeedRepository.Post post) {
        FeedRepository.Video video = post.video();
        String absolute = video == null ? null : AppConfig.absoluteMediaUrl(video.url());
        if (absolute == null || videoController == null) {
            if (videoController != null) {
                videoController.onRecycled(holder, holder.videoPlayer);
            } else {
                holder.videoPlayer.setPlayer(null);
            }
            holder.videoContainer.setVisibility(View.GONE);
            return;
        }
        holder.videoContainer.setVisibility(View.VISIBLE);
        videoController.bind(
                holder,
                post.id(),
                absolute,
                holder.videoContainer,
                holder.videoPlayer,
                holder.videoPlayPause,
                holder.videoMute,
                holder.videoBuffering,
                holder.videoError,
                holder.videoRetry);
    }

    private void bindLike(@NonNull MaterialButton button, @NonNull FeedRepository.Post post) {
        Context context = button.getContext();
        String mine = null;
        for (FeedRepository.Reaction reaction : post.reactions()) {
            if (reaction.mine()) {
                mine = reaction.emoji();
                break;
            }
        }
        // A short tap removes the current choice, including a legacy emoji.
        String emoji = mine == null ? "👍" : mine;
        int index = ReactionSet.indexOf(emoji);
        String label = index < 0 ? emoji : context.getString(ReactionSet.label(index));
        boolean thumb = "👍".equals(emoji);
        button.setSelected(mine != null);
        int thumbIcon = mine == null ? R.drawable.ic_thumb_up_outline : R.drawable.ic_feed_liked;
        button.setIconResource(thumb ? thumbIcon : 0);
        button.setText(thumb || index < 0 ? label : context.getString(R.string.feed_reaction_action, emoji, label));
        button.setContentDescription(mine == null ? label : context.getString(R.string.feed_remove_reaction, label));
        // UX-06: the liked state follows the theme primary like Comment/Send and the
        // reaction pills (the old hardcoded blue clashed with dark mode and non-Plum accents).
        int textAttr = mine == null ? com.google.android.material.R.attr.colorOnSurfaceVariant
                : androidx.appcompat.R.attr.colorPrimary;
        int color = MaterialColors.getColor(button, textAttr);
        button.setIconTint(ColorStateList.valueOf(color));
        button.setTextColor(color);
        button.setOnClickListener(ignored -> listener.onReactionTap(post, emoji));
    }

    private void bindReactions(@NonNull Holder holder, @NonNull FeedRepository.Post post) {
        List<FeedRepository.Reaction> reactions = post.reactions();
        if (reactions.isEmpty()) {
            if (holder.reactions.getChildCount() > 0) holder.reactions.removeAllViews();
            holder.reactionStrip.setVisibility(View.GONE);
            return;
        }
        holder.reactionStrip.setVisibility(View.VISIBLE);
        Context context = holder.itemView.getContext();
        int gap = context.getResources().getDimensionPixelSize(R.dimen.space_xs);
        int pillHeight = context.getResources()
                .getDimensionPixelSize(R.dimen.feed_reaction_pill_min_height);
        int touchTarget = context.getResources().getDimensionPixelSize(R.dimen.min_touch_target);
        int inset = FeedRules.reactionPillInset(touchTarget, pillHeight);
        // The tap area grows by the inset above the pill; take it from the row margin so the pill stays put.
        ViewGroup.MarginLayoutParams rowParams =
                (ViewGroup.MarginLayoutParams) holder.reactionStrip.getLayoutParams();
        int topMargin = Math.max(
                0, context.getResources().getDimensionPixelSize(R.dimen.space_sm) - inset);
        if (rowParams.topMargin != topMargin) {
            rowParams.topMargin = topMargin;
            holder.reactionStrip.setLayoutParams(rowParams);
        }
        int horizontal = context.getResources().getDimensionPixelSize(R.dimen.space_sm);
        int mineColor = MaterialColors.getColor(
                holder.itemView, com.google.android.material.R.attr.colorOnPrimaryContainer);
        int otherColor = MaterialColors.getColor(
                holder.itemView, com.google.android.material.R.attr.colorOnSurfaceVariant);
        // Reuse existing pill views across rebinds; only create/remove when the count changes.
        for (int i = 0; i < reactions.size(); i++) {
            FeedRepository.Reaction reaction = reactions.get(i);
            TextView pill;
            if (i < holder.reactions.getChildCount()) {
                pill = (TextView) holder.reactions.getChildAt(i);
            } else {
                pill = new TextView(context);
                pill.setGravity(Gravity.CENTER);
                // The vertical inset alone left short labels under 48dp wide at high density.
                pill.setMinWidth(touchTarget);
                pill.setMinHeight(touchTarget);
                pill.setPadding(horizontal, inset, horizontal, inset);
                TextViewCompat.setTextAppearance(pill, R.style.TextAppearance_NexaChat_LabelMedium);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) params.setMarginStart(gap);
                holder.reactions.addView(pill, params);
                pill.setTag(null);
            }
            pill.setText(context.getString(
                    R.string.feed_reaction_pill, reaction.emoji(), reaction.count()));
            pill.setContentDescription(context.getResources().getQuantityString(
                    R.plurals.feed_reaction_count_cd,
                    reaction.count(), reaction.emoji(), reaction.count()));
            pill.setTextColor(reaction.mine() ? mineColor : otherColor);
            String styleKey = (reaction.mine() ? "mine|" : "other|") + inset;
            if (!styleKey.equals(pill.getTag())) {
                Drawable look = ContextCompat.getDrawable(context, reaction.mine()
                        ? R.drawable.bg_feed_reaction_pill_mine
                        : R.drawable.bg_feed_reaction_pill);
                pill.setBackground(new InsetDrawable(look, 0, inset, 0, inset));
                // After the background: an inset drawable reports padding that setBackground applies.
                pill.setPadding(horizontal, inset, horizontal, inset);
                pill.setTag(styleKey);
            }
            pill.setOnClickListener(ignored -> listener.onReactionPeople(post, reaction.emoji()));
        }
        while (holder.reactions.getChildCount() > reactions.size()) {
            holder.reactions.removeViewAt(holder.reactions.getChildCount() - 1);
        }
    }

    /** Shows the restricted-audience label on its own secondary line, or hides the badge. */
    public static void bindAudience(@NonNull TextView badge, @Nullable String audience) {
        int label = FeedAudienceRules.labelRes(audience);
        if (label == 0) {
            badge.setVisibility(View.GONE);
            return;
        }
        badge.setText(label);
        badge.setVisibility(View.VISIBLE);
    }

    private static CharSequence relativeTime(Context context, @Nullable String createdAt) {
        return RelativeTimeText.format(context, FeedTimeRules.epochMillis(createdAt));
    }

    public static final class Holder extends RecyclerView.ViewHolder {
        public final View authorHeader;
        public final AvatarView avatar;
        public final TextView author;
        public final TextView time;
        public final TextView edited;
        public final TextView audience;
        public final TextView body;
        public final View imageFrame;
        public final ImageView image;
        public final ViewPager2 imagePager;
        public final TextView imageCountBadge;
        @Nullable public final ViewPager2.OnPageChangeCallback pageChangeCallback;
        public boolean pageCallbackRegistered;
        public final ImageView imageHeart;
        public final FrameLayout videoContainer;
        public final ImageView videoHeart;
        public final PlayerView videoPlayer;
        public final ProgressBar videoBuffering;
        public final ImageButton videoPlayPause;
        public final ImageButton videoMute;
        public final View videoError;
        public final MaterialButton videoRetry;
        public final View reactionStrip;
        public final LinearLayout reactions;
        public final MaterialButton like;
        public final MaterialButton comments;
        public final MaterialButton share;
        public final ImageButton quickEdit;
        public final ImageButton quickDelete;
        public final ImageButton menu;
        @Nullable public PostAdapter owner;
        @Nullable public FeedRepository.Post boundPost;
        @Nullable public ReactionPicker reactionPicker;
        public boolean mediaBound;
        @Nullable public String mediaPostId;
        @NonNull public List<FeedRepository.Image> mediaImages = List.of();
        public int mediaImageCount;
        public final RequestListener<Drawable> imageLoadListener;
        public final View.OnClickListener imageClickListener;
        public final Runnable imageDoubleTap;
        public final Runnable videoDoubleTap;
        public final PostMediaPagerAdapter.InteractionListener pagerInteractionListener;

        public Holder(@NonNull View itemView) {
            super(itemView);
            authorHeader = itemView.findViewById(R.id.postAuthorHeader);
            avatar = itemView.findViewById(R.id.postAvatar);
            author = itemView.findViewById(R.id.postAuthor);
            time = itemView.findViewById(R.id.postTime);
            edited = itemView.findViewById(R.id.postEdited);
            audience = itemView.findViewById(R.id.postAudience);
            body = itemView.findViewById(R.id.postBody);
            imageFrame = itemView.findViewById(R.id.postImageFrame);
            image = itemView.findViewById(R.id.postImage);
            imagePager = itemView.findViewById(R.id.postImagePager);
            imageCountBadge = itemView.findViewById(R.id.postImageCountBadge);
            imageHeart = itemView.findViewById(R.id.postImageHeart);
            videoContainer = itemView.findViewById(R.id.postVideoContainer);
            videoHeart = itemView.findViewById(R.id.postVideoHeart);
            videoPlayer = itemView.findViewById(R.id.postVideoPlayer);
            videoBuffering = itemView.findViewById(R.id.postVideoBuffering);
            videoPlayPause = itemView.findViewById(R.id.postVideoPlayPause);
            videoMute = itemView.findViewById(R.id.postVideoMute);
            videoError = itemView.findViewById(R.id.postVideoError);
            videoRetry = itemView.findViewById(R.id.postVideoRetry);
            reactionStrip = itemView.findViewById(R.id.postReactionStrip);
            reactions = itemView.findViewById(R.id.postReactions);
            like = itemView.findViewById(R.id.postLike);
            comments = itemView.findViewById(R.id.postComments);
            share = itemView.findViewById(R.id.postShare);
            quickEdit = itemView.findViewById(R.id.postQuickEdit);
            quickDelete = itemView.findViewById(R.id.postQuickDelete);
            menu = itemView.findViewById(R.id.postMenu);
            imageLoadListener = new RequestListener<>() {
                @Override
                public boolean onLoadFailed(
                        @Nullable GlideException error,
                        Object model,
                        Target<Drawable> target,
                        boolean isFirstResource) {
                    // A failed fetch would otherwise leave a blank coloured block
                    // the height of the image area; collapse the row instead.
                    if (imageFrame != null) imageFrame.setVisibility(View.GONE);
                    return false;
                }

                @Override
                public boolean onResourceReady(
                        Drawable resource,
                        Object model,
                        Target<Drawable> target,
                        DataSource dataSource,
                        boolean isFirstResource) {
                    return false;
                }
            };
            imageClickListener = v -> {
                PostAdapter adapter = owner;
                FeedRepository.Post post = boundPost;
                if (adapter != null && post != null) adapter.listener.onOpenPhoto(post, 0);
            };
            imageDoubleTap = () -> {
                PostAdapter adapter = owner;
                FeedRepository.Post post = boundPost;
                if (adapter != null && post != null && imageHeart != null) {
                    adapter.triggerHeartReaction(imageHeart, post);
                }
            };
            videoDoubleTap = () -> {
                PostAdapter adapter = owner;
                FeedRepository.Post post = boundPost;
                if (adapter != null && post != null && videoHeart != null) {
                    adapter.triggerHeartReaction(videoHeart, post);
                }
            };
            pagerInteractionListener = new PostMediaPagerAdapter.InteractionListener() {
                @Override
                public void onPhotoTap(int position) {
                    PostAdapter adapter = owner;
                    FeedRepository.Post post = boundPost;
                    if (adapter != null && post != null) {
                        adapter.listener.onOpenPhoto(post, Math.max(0, position));
                    }
                }

                @Override
                public void onPhotoDoubleTap() {
                    PostAdapter adapter = owner;
                    FeedRepository.Post post = boundPost;
                    if (adapter != null && post != null && imageHeart != null) {
                        adapter.triggerHeartReaction(imageHeart, post);
                    }
                }
            };
            if (image != null) image.setOnClickListener(imageClickListener);
            if (imagePager != null) {
                pageChangeCallback = new ViewPager2.OnPageChangeCallback() {
                    @Override
                    public void onPageSelected(int position) {
                        PostAdapter adapter = owner;
                        FeedRepository.Post post = boundPost;
                        if (adapter != null && post != null) {
                            adapter.carouselPositions.put(post.id(), position);
                        }
                        if (imageCountBadge != null && mediaImageCount > 0) {
                            imageCountBadge.setText(imageCountBadge.getContext().getString(
                                    R.string.feed_carousel_counter, position + 1, mediaImageCount));
                        }
                    }
                };
            } else {
                pageChangeCallback = null;
            }
        }
    }
}
