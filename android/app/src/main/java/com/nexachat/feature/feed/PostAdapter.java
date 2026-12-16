package com.nexachat.feature.feed;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;
import android.text.format.DateUtils;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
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
import com.nexachat.core.ui.ReactionSet;
import com.nexachat.core.ui.components.AvatarView;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Public feed rows: author header, edited badge, optional image or Media3 video player,
 * reaction pills, and comment count.
 */
public final class PostAdapter extends ListAdapter<FeedRepository.Post, PostAdapter.Holder> {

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

    void setManagingOwnPosts(boolean managing) {
        if (managingOwnPosts == managing) return;
        managingOwnPosts = managing;
        notifyItemRangeChanged(0, getItemCount());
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
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        FeedRepository.Post post = getItem(position);
        Context context = holder.itemView.getContext();
        String author = post.author().displayName() == null ? "" : post.author().displayName();
        holder.author.setText(author);
        holder.avatar.setName(author);
        holder.avatar.setAvatarUrl(post.author().avatarUrl());
        holder.avatar.setOnlineStatus(null);
        holder.time.setText(relativeTime(context, post.createdAt()));
        boolean edited = post.editedAt() != null && !post.editedAt().isBlank();
        holder.edited.setVisibility(edited ? View.VISIBLE : View.GONE);

        String body = post.body();
        boolean hasBody = body != null && !body.isBlank();
        holder.body.setVisibility(hasBody ? View.VISIBLE : View.GONE);
        if (hasBody) {
            holder.body.setText(body);
        }

        bindImages(holder, post);
        bindVideo(videoController, holder, post);
        wireMediaDoubleTap(holder, post);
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
        boolean manage = managingOwnPosts && post.mine();
        holder.quickEdit.setVisibility(manage ? View.VISIBLE : View.GONE);
        holder.quickDelete.setVisibility(manage ? View.VISIBLE : View.GONE);
        holder.quickEdit.setOnClickListener(manage ? v -> listener.onEditPost(post) : null);
        holder.quickDelete.setOnClickListener(manage ? v -> listener.onDeletePost(post) : null);
        bindLike(holder, post);
        holder.menu.setOnClickListener(anchor -> listener.onPostMenu(post, anchor));
    }

    private void bindLike(Holder holder, FeedRepository.Post post) {
        holder.dismissPicker();
        String primary = post.reactions().stream().filter(FeedRepository.Reaction::mine)
                .map(FeedRepository.Reaction::emoji).findFirst().orElse("👍");
        boolean liked = FeedReactionPicker.mine(post.reactions(), primary);
        holder.react.setSelected(liked);
        Context context = holder.react.getContext();
        int index = ReactionSet.indexOf(primary);
        if ("👍".equals(primary)) {
            holder.react.setText(liked ? R.string.feed_liked : R.string.reaction_like);
            holder.react.setIconResource(liked ? R.drawable.ic_feed_liked : R.drawable.ic_thumb_up_outline);
            holder.react.setContentDescription(context.getString(
                    liked ? R.string.feed_unlike_cd : R.string.feed_like_cd));
        } else {
            holder.react.setIcon(null);
            String label = index < 0 ? primary : context.getString(ReactionSet.label(index));
            holder.react.setText(index < 0 ? primary : android.text.TextUtils.concat(primary, " ", label));
            holder.react.setContentDescription(context.getString(R.string.feed_remove_reaction, label));
        }
        holder.react.setOnClickListener(ignored -> listener.onReactionTap(post, primary));
        holder.picker = new FeedReactionPicker.Slide(holder.react);
        holder.react.setOnTouchListener(holder.picker);
        holder.react.setOnLongClickListener(anchor -> {
            holder.picker.open(post.reactions(), emoji -> listener.onReactionTap(post, emoji));
            return true;
        });
    }

    @Override
    public void onViewDetachedFromWindow(@NonNull Holder holder) {
        holder.dismissPicker();
        if (videoController != null) {
            videoController.onRecycled(holder, holder.videoPlayer);
        } else {
            holder.videoPlayer.setPlayer(null);
        }
        super.onViewDetachedFromWindow(holder);
    }

    @Override
    public void onViewRecycled(@NonNull Holder holder) {
        holder.dismissPicker();
        // No Glide.clear() here: clearing on recycle cancels nothing that the next
        // bind does not replace, and it dropped the memory-cached bitmap so a scroll
        // back re-decoded the same image. bindImage() rebinds or hides the target on
        // every bind, so a stale row image cannot survive.
        if (holder.pageChangeCallback != null) {
            holder.imagePager.unregisterOnPageChangeCallback(holder.pageChangeCallback);
            holder.pageChangeCallback = null;
        }
        holder.imagePager.setAdapter(null);
        if (videoController != null) {
            videoController.onRecycled(holder, holder.videoPlayer);
        } else {
            holder.videoPlayer.setPlayer(null);
        }
        super.onViewRecycled(holder);
    }

    private void wireMediaDoubleTap(@NonNull Holder holder, @NonNull FeedRepository.Post post) {
        if (holder.imageFrame.getVisibility() == View.VISIBLE && holder.image.getVisibility() == View.VISIBLE) {
            attachDoubleTapLike(holder.image, holder.imageHeart, post, () -> listener.onOpenPhoto(post, 0));
        } else {
            holder.image.setOnTouchListener(null);
        }
        if (holder.videoContainer.getVisibility() == View.VISIBLE) {
            attachDoubleTapLike(holder.videoContainer, holder.videoHeart, post, null);
        } else {
            holder.videoContainer.setOnTouchListener(null);
        }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private void attachDoubleTapLike(
            @NonNull View target,
            @NonNull ImageView heart,
            @NonNull FeedRepository.Post post,
            @Nullable Runnable onSingleTap) {
        GestureDetector detector = new GestureDetector(
                target.getContext(),
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDown(@NonNull MotionEvent e) {
                        return true;
                    }

                    @Override
                    public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                        if (onSingleTap != null) {
                            onSingleTap.run();
                            return true;
                        }
                        target.performClick();
                        return true;
                    }

                    @Override
                    public boolean onDoubleTap(@NonNull MotionEvent e) {
                        triggerHeartReaction(heart, post);
                        return true;
                    }
                });
        target.setOnTouchListener((v, event) -> detector.onTouchEvent(event));
    }

    private void triggerHeartReaction(@NonNull ImageView heart, @NonNull FeedRepository.Post post) {
        heart.animate().cancel();
        heart.setScaleX(0.4f);
        heart.setScaleY(0.4f);
        heart.setAlpha(0f);
        heart.animate().alpha(0.95f).scaleX(1.15f).scaleY(1.15f).setDuration(180L)
                .withEndAction(() -> heart.animate().alpha(0f).scaleX(1.35f)
                        .scaleY(1.35f).setStartDelay(220L).setDuration(220L).start())
                .start();
        boolean alreadyLiked = false;
        for (FeedRepository.Reaction r : post.reactions()) {
            if ("❤️".equals(r.emoji()) && r.mine()) {
                alreadyLiked = true;
                break;
            }
        }
        if (!alreadyLiked) {
            listener.onReactionTap(post, "❤️");
        }
    }

    private void bindImages(@NonNull Holder holder, @NonNull FeedRepository.Post post) {
        List<FeedRepository.Image> resolved = post.resolvedImages();
        if (holder.pageChangeCallback != null) {
            holder.imagePager.unregisterOnPageChangeCallback(holder.pageChangeCallback);
            holder.pageChangeCallback = null;
        }
        if (resolved.isEmpty()) {
            Glide.with(holder.image).clear(holder.image);
            holder.imagePager.setAdapter(null);
            holder.imagePager.setVisibility(View.GONE);
            holder.imageCountBadge.setVisibility(View.GONE);
            holder.image.setVisibility(View.GONE);
            holder.imageFrame.setVisibility(View.GONE);
            return;
        }
        if (resolved.size() == 1) {
            holder.imagePager.setAdapter(null);
            holder.imagePager.setVisibility(View.GONE);
            holder.imageCountBadge.setVisibility(View.GONE);
            holder.image.setVisibility(View.VISIBLE);
            bindImage(holder.imageFrame, holder.image, resolved.get(0), post.id());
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
        pagerAdapter.submitImages(resolved, new PostMediaPagerAdapter.InteractionListener() {
            @Override
            public void onPhotoTap(int position) {
                listener.onOpenPhoto(post, Math.max(0, position));
            }

            @Override
            public void onPhotoDoubleTap() {
                triggerHeartReaction(holder.imageHeart, post);
            }
        });
        int restoredIndex = Math.max(0, Math.min(
                carouselPositions.getOrDefault(post.id(), 0), resolved.size() - 1));
        holder.imagePager.setCurrentItem(restoredIndex, false);
        holder.imagePager.setClipToOutline(true);
        holder.imageCountBadge.setVisibility(View.VISIBLE);
        holder.imageCountBadge.setText(holder.itemView.getContext()
                .getString(R.string.feed_carousel_counter, restoredIndex + 1, resolved.size()));
        holder.pageChangeCallback = new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                carouselPositions.put(post.id(), position);
                if (holder.imageCountBadge != null) {
                    holder.imageCountBadge.setText(holder.itemView.getContext().getString(
                            R.string.feed_carousel_counter, position + 1, resolved.size()));
                }
            }
        };
        holder.imagePager.registerOnPageChangeCallback(holder.pageChangeCallback);
    }

    private static void bindImage(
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
                .listener(new RequestListener<Drawable>() {
                    @Override
                    public boolean onLoadFailed(
                            @Nullable GlideException error,
                            Object model,
                            Target<Drawable> target,
                            boolean isFirstResource) {
                        // A failed fetch would otherwise leave a blank coloured block
                        // the height of the image area; collapse the row instead.
                        imageFrame.setVisibility(View.GONE);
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
                })
                .into(image);
    }

    static void bindVideo(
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

    private void bindReactions(@NonNull Holder holder, @NonNull FeedRepository.Post post) {
        holder.reactions.removeAllViews();
        List<FeedRepository.Reaction> reactions = post.reactions();
        if (reactions.isEmpty()) {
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
        rowParams.topMargin = Math.max(
                0, context.getResources().getDimensionPixelSize(R.dimen.space_sm) - inset);
        holder.reactionStrip.setLayoutParams(rowParams);
        int horizontal = context.getResources().getDimensionPixelSize(R.dimen.space_sm);
        int mineColor = MaterialColors.getColor(
                holder.itemView, com.google.android.material.R.attr.colorOnPrimaryContainer);
        int otherColor = MaterialColors.getColor(
                holder.itemView, com.google.android.material.R.attr.colorOnSurfaceVariant);
        for (int i = 0; i < reactions.size(); i++) {
            FeedRepository.Reaction reaction = reactions.get(i);
            TextView pill = new TextView(context);
            pill.setText(context.getString(
                    R.string.feed_reaction_pill, reaction.emoji(), reaction.count()));
            pill.setContentDescription(context.getResources().getQuantityString(
                    R.plurals.feed_reaction_count_cd,
                    reaction.count(), reaction.emoji(), reaction.count()));
            TextViewCompat.setTextAppearance(pill, R.style.TextAppearance_NexaChat_LabelMedium);
            pill.setTextColor(reaction.mine() ? mineColor : otherColor);
            pill.setGravity(Gravity.CENTER);
            // The vertical inset alone left short labels under 48dp wide at high density.
            pill.setMinWidth(touchTarget);
            pill.setMinHeight(touchTarget);
            Drawable look = ContextCompat.getDrawable(context, reaction.mine()
                    ? R.drawable.bg_feed_reaction_pill_mine
                    : R.drawable.bg_feed_reaction_pill);
            pill.setBackground(new InsetDrawable(look, 0, inset, 0, inset));
            // After the background: an inset drawable reports padding that setBackground applies.
            pill.setPadding(horizontal, inset, horizontal, inset);
            pill.setOnClickListener(ignored -> listener.onReactionPeople(post, reaction.emoji()));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                params.setMarginStart(gap);
            }
            holder.reactions.addView(pill, params);
        }
    }

    private static CharSequence relativeTime(Context context, @Nullable String createdAt) {
        long epochMs = FeedTimeRules.epochMillis(createdAt);
        if (epochMs <= 0L) {
            return "";
        }
        if (FeedTimeRules.isJustNow(epochMs, System.currentTimeMillis())) {
            return context.getString(R.string.time_just_now);
        }
        return DateUtils.getRelativeTimeSpanString(
                epochMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS);
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final View authorHeader;
        final AvatarView avatar;
        final TextView author;
        final TextView time;
        final TextView edited;
        final TextView body;
        final View imageFrame;
        final ImageView image;
        final ViewPager2 imagePager;
        final TextView imageCountBadge;
        @Nullable ViewPager2.OnPageChangeCallback pageChangeCallback;
        final ImageView imageHeart;
        final FrameLayout videoContainer;
        final ImageView videoHeart;
        final PlayerView videoPlayer;
        final ProgressBar videoBuffering;
        final ImageButton videoPlayPause;
        final ImageButton videoMute;
        final View videoError;
        final MaterialButton videoRetry;
        final View reactionStrip;
        final LinearLayout reactions;
        final MaterialButton react;
        final MaterialButton comments;
        final MaterialButton share;
        final ImageButton quickEdit;
        final ImageButton quickDelete;
        final ImageButton menu;
        @Nullable FeedReactionPicker.Slide picker;

        void dismissPicker() {
            if (picker != null) {
                picker.dismiss();
            }
        }

        Holder(@NonNull View itemView) {
            super(itemView);
            authorHeader = itemView.findViewById(R.id.postAuthorHeader);
            avatar = itemView.findViewById(R.id.postAvatar);
            author = itemView.findViewById(R.id.postAuthor);
            time = itemView.findViewById(R.id.postTime);
            edited = itemView.findViewById(R.id.postEdited);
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
            react = itemView.findViewById(R.id.postReact);
            comments = itemView.findViewById(R.id.postComments);
            share = itemView.findViewById(R.id.postShare);
            quickEdit = itemView.findViewById(R.id.postQuickEdit);
            quickDelete = itemView.findViewById(R.id.postQuickDelete);
            menu = itemView.findViewById(R.id.postMenu);
        }
    }
}
