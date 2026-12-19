package com.nexachat.feature.feed;

import static com.nexachat.feature.feed.ShortVideoLinks.ARG_POST_ID;
import static com.nexachat.feature.feed.ShortVideoLinks.ARG_RETURN_POST_ID;
import static com.nexachat.feature.feed.ShortVideoLinks.ARG_SHARE_LINK;

import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.SeekBar;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.annotation.StringRes;
import androidx.appcompat.widget.TooltipCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.navigation.NavController;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.common.Result;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.ui.BottomNavPolicy;
import com.nexachat.data.ContactsRepository;
import com.nexachat.data.ConversationRepository;
import com.nexachat.data.ConversationSummary;
import com.nexachat.databinding.FragmentShortVideoBinding;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.inject.Inject;
import okhttp3.OkHttpClient;

/** Plays one published clip at a time and refreshes access whenever a clip is opened. */
@AndroidEntryPoint
@OptIn(markerClass = UnstableApi.class)
public final class ShortVideoFragment extends Fragment {
    private static final int PAGE_SIZE = 12;
    private static final int PAGE_LOAD_AHEAD = 3;
    private static final String ARG_MUTED = "clipMuted";
    private static final int COMPACT_WIDTH_DP = 360;
    private static final int COMPACT_HEIGHT_DP = 440;
    private static final float LARGE_FONT_SCALE = 1.5f;

    @Inject FeedRepository repository;
    @Inject TokenStore tokenStore;
    @Inject OkHttpClient client;
    @Inject ConversationRepository conversationRepository;
    @Inject ContactsRepository contactsRepository;

    private final CompositeDisposable requests = new CompositeDisposable();
    private final SerialDisposable selectionRequest = new SerialDisposable();
    private final Handler scrubberHandler = new Handler(Looper.getMainLooper());
    private ClipHistory history;
    private FragmentShortVideoBinding binding;
    @Nullable private ShortVideoPlayerPool pool;
    private ShortVideoPagerAdapter pagerAdapter;
    private final Set<String> reactionsInFlight = new HashSet<>();
    private final List<FeedRepository.Post> loadedPosts = new ArrayList<>();
    @Nullable private ShareToChatBottomSheet shareSheet;
    private boolean loadingShareChats;
    private boolean scrubbing;
    private boolean openedViaDeepLink;
    private String selected;
    private FeedRepository.Post waitingForMedia;
    private FeedRepository.Post visible;
    @Nullable private FeedRepository.Post renderedChrome;
    private int index = -1;
    private int lastScrubberProgress = -1;
    private boolean loading;
    private boolean pagingPrevious;
    private boolean pagingNext;
    private int pagingHint = -1;
    private boolean pagingHintVisible;
    @Nullable private String avatarPrefetchUrl;
    private final Runnable scrubberTick = new Runnable() {
        @Override
        public void run() {
            if (binding == null || pool == null || !isResumed()) {
                return;
            }
            if (!scrubbing) {
                long duration = pool.getDurationMs();
                long pos = pool.getCurrentPositionMs();
                if (duration > 0L) {
                    int max = binding.clipScrubber.getMax();
                    int progress = (int) Math.min(max, Math.round((pos * (double) max) / duration));
                    if (progress != lastScrubberProgress) {
                        lastScrubberProgress = progress;
                        binding.clipScrubber.setProgress(progress);
                    }
                }
            }
            scrubberHandler.postDelayed(this, 250L);
        }
    };
    private final Runnable avatarPrefetch = new Runnable() {
        @Override
        public void run() {
            if (binding == null || avatarPrefetchUrl == null || getContext() == null) return;
            String url = avatarPrefetchUrl;
            avatarPrefetchUrl = null;
            try {
                Glide.with(requireContext().getApplicationContext())
                        .load(url)
                        .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
                        .preload();
            } catch (RuntimeException ignored) {
                // Best-effort warm-up; the avatar still loads when its clip becomes active.
            }
        }
    };
    private boolean validatingSelection;
    private long selectionGeneration;
    private boolean signedIn;
    private boolean immersiveMode;

    public ShortVideoFragment() {
        super(R.layout.fragment_short_video);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        binding = FragmentShortVideoBinding.bind(view);
        resetViewCaches();
        ViewModelProvider models = new ViewModelProvider(this);
        history = models.get(ClipHistory.class);
        if (state != null) {
            history.muted = state.getBoolean(ARG_MUTED, history.muted);
        }
        pool = new ShortVideoPlayerPool(requireContext(), client, binding.clipMute,
                new ShortVideoPlayerPool.Listener() {
                    @Override public void onMediaReady(@NonNull String postId) {
                        handleMediaReady(postId);
                    }

                    @Override public void onMediaError(@NonNull String postId, boolean accessDenied) {
                        handleMediaError(postId, accessDenied);
                    }

                    @Override public void onMuteChanged(boolean muted) {
                        history.muted = muted;
                    }
                });
        pool.setLooping(true);
        pool.setMuted(history.muted);
        pool.setTapToPauseSurface(binding.clipStage);
        loadedPosts.clear();
        loadedPosts.addAll(history.posts);
        String initial = state == null ? selected : state.getString(ARG_POST_ID);
        if (initial == null && getArguments() != null) initial = getArguments().getString(ARG_POST_ID);
        openedViaDeepLink = initial != null && !initial.isBlank();
        selected = ShortVideoLinks.normalizePostId(initial);
        if (initial != null && selected == null) {
            history.rejectInvalidLink();
        }
        if (selected != null) {
            if (history.ids.isEmpty()) history.ids.add(selected);
            int restoredIndex = findLoadedPostIndex(selected);
            index = restoredIndex >= 0 ? restoredIndex : history.ids.indexOf(selected);
        }
        arrangeBody();
        setupReelsPager();
        binding.clipStage.setPagerNavigation(this::stepClip);
        setupRightRailAndScrubber();
        if (!BottomNavPolicy.shouldShowToolbarUpNavigation(R.id.shortVideoFragment, openedViaDeepLink)) {
            binding.clipToolbar.setNavigationIcon(null);
            binding.clipToolbar.setNavigationContentDescription(null);
        } else {
            binding.clipToolbar.setNavigationOnClickListener(ignored -> {
                if (!nav().navigateUp()) nav().navigate(R.id.inboxFragment);
            });
        }
        binding.clipShare.setOnClickListener(ignored -> share());
        binding.clipOriginal.setOnClickListener(ignored -> {
            FeedRepository.Post post = visible;
            if (post == null) return;
            openPostDetail(post.id());
        });
        clearClip(R.string.short_video_loading);
    }

    private void resetViewCaches() {
        visible = null;
        renderedChrome = null;
        waitingForMedia = null;
        scrubbing = false;
        lastScrubberProgress = -1;
        pagingPrevious = false;
        pagingNext = false;
        pagingHint = -1;
        pagingHintVisible = false;
        avatarPrefetchUrl = null;
    }

    private void setupReelsPager() {
        pagerAdapter = new ShortVideoPagerAdapter(pool, binding.clipMute, this::toggleReelReaction);
        pagerAdapter.setImmersiveMode(immersiveMode);
        binding.clipPager.setOrientation(ViewPager2.ORIENTATION_VERTICAL);
        binding.clipPager.setOffscreenPageLimit(1);
        binding.clipPager.setAdapter(pagerAdapter);
        tunePagerRecyclerView();
        binding.clipPager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                if (binding == null || pool == null || position < 0 || position >= loadedPosts.size()) {
                    return;
                }
                index = position;
                FeedRepository.Post post = loadedPosts.get(position);
                selected = post.id();
                waitingForMedia = null;
                String url = post.video() == null ? null : AppConfig.absoluteMediaUrl(post.video().url());
                if (url == null) {
                    showUnavailableSelection();
                    return;
                }
                cancelAvatarPrefetch();
                applyActiveSelection(post, position, url);
                if (position >= loadedPosts.size() - PAGE_LOAD_AHEAD && history.canLoadMore && !loading) {
                    loadPage();
                }
            }

            @Override
            public void onPageScrollStateChanged(int state) {
                if (state == ViewPager2.SCROLL_STATE_DRAGGING && pool != null) {
                    // A drag means the next swipe target matters now: run any debounced preload.
                    pool.flushPendingPreload();
                }
            }
        });
    }

    /** Keeps page views laid out without change animations so swipes/settle do no extra rebinds. */
    private void tunePagerRecyclerView() {
        View child = binding.clipPager.getChildAt(0);
        if (child instanceof RecyclerView recycler) {
            recycler.setHasFixedSize(true);
            recycler.setItemAnimator(null);
            recycler.setItemViewCacheSize(ShortsPlayerPoolPolicy.MAX_PLAYERS);
        }
    }

    private void setupRightRailAndScrubber() {
        binding.clipReactionCount.setOnClickListener(anchor -> {
            if (visible == null || visible.reactions().isEmpty()) return;
            FeedRepository.Post post = visible;
            if (post.reactions().size() == 1) {
                ReactionPeopleSheet.show(getChildFragmentManager(), post.id(), post.reactions().get(0).emoji());
                return;
            }
            PopupMenu menu = new PopupMenu(requireContext(), anchor);
            for (FeedRepository.Reaction reaction : post.reactions()) {
                menu.getMenu().add(getString(R.string.feed_reaction_pill, reaction.emoji(), reaction.count()))
                        .setOnMenuItemClickListener(item -> {
                            ReactionPeopleSheet.show(getChildFragmentManager(), post.id(), reaction.emoji());
                            return true;
                        });
            }
            menu.show();
        });
        binding.clipCommentButton.setOnClickListener(ignored -> {
            if (visible != null) {
                openPostDetail(visible.id());
            }
        });
        binding.clipAuthorAvatar.setOnClickListener(ignored -> {
            if (visible != null && visible.author() != null
                    && visible.author().id() != null && !visible.author().id().isBlank()
                    && getChildFragmentManager().findFragmentByTag(AuthorProfileSheetFragment.TAG) == null
                    && !getChildFragmentManager().isStateSaved()) {
                FeedRepository.Author author = visible.author();
                AuthorProfileSheetFragment.newInstance(
                                author.id(),
                                author.displayName(),
                                author.avatarUrl(),
                                visible.mine(),
                                false)
                        .show(getChildFragmentManager(), AuthorProfileSheetFragment.TAG);
            }
        });
        binding.clipScrubber.setMax(1000);
        binding.clipScrubber.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser && pool != null) {
                    long duration = pool.getDurationMs();
                    if (duration > 0L) {
                        pool.seekToPositionMs((duration * progress) / seekBar.getMax());
                    }
                }
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) { scrubbing = true; }
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                scrubbing = false;
                lastScrubberProgress = -1;
            }
        });
    }

    private void openPostDetail(@NonNull String postId) {
        Bundle args = new Bundle();
        args.putString("postId", postId);
        nav().navigate(R.id.postDetailFragment, args);
    }

    /**
     * Warms the clip two pages ahead (its prefix in the shared media cache) and the next author's
     * avatar after a short quiet period. The adjacent players themselves are primed by the pool.
     */
    private void scheduleUpcomingPrefetch(int position) {
        if (getContext() == null || pool == null) return;
        cancelAvatarPrefetch();
        for (int lookahead : ShortsPlayerPoolPolicy.prefetchWindow(position, loadedPosts.size())) {
            FeedRepository.Post upcoming = loadedPosts.get(lookahead);
            FeedRepository.Video video = upcoming.video();
            String url = video == null ? null : AppConfig.absoluteMediaUrl(video.url());
            if (url != null) {
                FeedMediaCache.prefetchPrefixAsync(requireContext(), client, url);
            }
        }
        int next = position + 1;
        if (next >= loadedPosts.size()) return;
        FeedRepository.Author author = loadedPosts.get(next).author();
        String avatar = author == null ? null : AppConfig.absoluteMediaUrl(author.avatarUrl());
        if (avatar == null || avatar.isBlank()) return;
        avatarPrefetchUrl = avatar;
        scrubberHandler.postDelayed(avatarPrefetch, ShortsPlayerPoolPolicy.AVATAR_PREFETCH_DELAY_MS);
    }

    private void cancelAvatarPrefetch() {
        scrubberHandler.removeCallbacks(avatarPrefetch);
        avatarPrefetchUrl = null;
    }

    private void toggleReelReaction(@NonNull FeedRepository.Post post, @NonNull String emoji) {
        if (visible == null || !visible.id().equals(post.id())
                || !FeedRules.canToggleReaction(visible.reactions(), emoji) || !reactionsInFlight.add(post.id())) return;
        boolean targetAdd = !FeedRules.hasReaction(visible.reactions(), emoji);
        requests.add(repository.setReaction(post.id(), emoji, targetAdd)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .doFinally(() -> reactionsInFlight.remove(post.id()))
                .subscribe(updatedReactions -> {
                    int idx = findLoadedPostIndex(post.id());
                    if (idx >= 0) {
                        FeedRepository.Post refreshed = loadedPosts.get(idx).withReactions(updatedReactions);
                        loadedPosts.set(idx, refreshed);
                        rememberLoadedPosts();
                        if (pagerAdapter != null) {
                            pagerAdapter.submitList(new ArrayList<>(loadedPosts));
                        }
                        if (visible != null && visible.id().equals(post.id())) {
                            revealClip(refreshed);
                        }
                    }
                }, ignored -> {
                    if (binding != null && visible != null && visible.id().equals(post.id())) {
                        Snackbar.make(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
                    }
                }));
    }

    private int findLoadedPostIndex(@NonNull String postId) {
        for (int i = 0; i < loadedPosts.size(); i++) {
            if (loadedPosts.get(i).id().equals(postId)) {
                return i;
            }
        }
        return -1;
    }

    private void rememberLoadedPosts() {
        history.posts.clear();
        history.posts.addAll(loadedPosts);
    }

    private void arrangeBody() {
        immersiveMode = false;
        Configuration config = getResources().getConfiguration();
        boolean narrow = config.screenWidthDp < COMPACT_WIDTH_DP;
        boolean shortWindow = config.screenHeightDp < COMPACT_HEIGHT_DP;
        boolean largeText = config.fontScale >= LARGE_FONT_SCALE;
        boolean landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE;
        if (largeText || landscape) {
            stackClipActions();
        }
        if (ShortVideoLayoutPolicy.useOverlay(config.screenWidthDp, config.screenHeightDp,
                config.fontScale, landscape)) {
            arrangeImmersiveBody();
        } else if (landscape && !largeText && !(shortWindow && narrow)) {
            arrangeLandscapeSplitBody();
        } else {
            arrangeScrollableBody(config.screenHeightDp, largeText);
        }
    }

    private void arrangeLandscapeSplitBody() {
        binding.clipBody.setOrientation(LinearLayout.HORIZONTAL);
        arrangeLandscapeColumn(binding.clipStage, 1.3f);
        ScrollView sideScroll = replaceInParentWithScrollView(
                binding.clipBody, binding.clipSide, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        sideScroll.setFillViewport(true);
        configureClipSideDetailsPreview();
    }

    private void arrangeImmersiveBody() {
        immersiveMode = true;
        LinearLayout root = (LinearLayout) binding.getRoot();
        binding.clipBody.removeView(binding.clipStage);
        binding.clipBody.removeView(binding.clipSide);
        root.removeView(binding.clipBody);
        root.removeView(binding.clipHeader);

        int match = ViewGroup.LayoutParams.MATCH_PARENT;
        int wrap = ViewGroup.LayoutParams.WRAP_CONTENT;
        FrameLayout canvas = new FrameLayout(requireContext());
        root.addView(canvas, new LinearLayout.LayoutParams(match, match));
        canvas.addView(binding.clipStage, new FrameLayout.LayoutParams(match, match));
        canvas.addView(binding.clipSide, new FrameLayout.LayoutParams(match, wrap, Gravity.BOTTOM));
        canvas.addView(binding.clipHeader, new FrameLayout.LayoutParams(match, wrap, Gravity.TOP));

        binding.clipStage.setBackgroundColor(requireContext().getColor(R.color.nexa_short_video_surface));
        binding.clipHeader.setBackgroundResource(R.drawable.bg_short_video_top_fade);
        arrangeOverlayActions();
        arrangeCompactRow(binding.clipDetails, wrap);
        binding.clipDetails.setHeightLimit(
                getResources().getDimensionPixelSize(R.dimen.short_video_overlay_caption_max_height));
        binding.clipDetails.setNestedScrollingEnabled(true);
        applyOverlayInsets(canvas, binding.clipHeader, binding.clipSide);
    }

    private void arrangeOverlayActions() {
        int target = getResources().getDimensionPixelSize(R.dimen.min_touch_target);
        int gap = getResources().getDimensionPixelSize(R.dimen.space_sm);
        int edge = getResources().getDimensionPixelSize(R.dimen.space_md);
        binding.clipChrome.removeView(binding.clipActions);
        binding.clipSide.removeView(binding.clipChrome);

        LinearLayout row = new LinearLayout(requireContext());
        row.setGravity(Gravity.BOTTOM);
        row.setBaselineAligned(false);
        binding.clipSide.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(binding.clipChrome, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Stack engagement buttons above Share/Original in one vertical rail so compact viewports never overlap.
        LinearLayout rightColumn = new LinearLayout(requireContext());
        rightColumn.setOrientation(LinearLayout.VERTICAL);
        rightColumn.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams railColumn = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        railColumn.setMarginEnd(edge);
        railColumn.bottomMargin = gap;
        row.addView(rightColumn, railColumn);

        ViewParent railParent = binding.clipRightRail.getParent();
        if (railParent instanceof ViewGroup parentGroup) {
            parentGroup.removeView(binding.clipRightRail);
        }
        LinearLayout.LayoutParams engagementLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        engagementLp.bottomMargin = gap;
        rightColumn.addView(binding.clipRightRail, engagementLp);

        binding.clipActions.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams actionRail = new LinearLayout.LayoutParams(
                target, ViewGroup.LayoutParams.WRAP_CONTENT);
        rightColumn.addView(binding.clipActions, actionRail);
        styleOverlayAction(binding.clipShare, target, gap, R.drawable.ic_send, R.color.nexa_short_video_share);
        styleOverlayAction(binding.clipOriginal, target, 0, R.drawable.ic_description, R.color.nexa_short_video_overlay);
    }

    private void styleOverlayAction(MaterialButton action, int target, int gap, int icon, int tint) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(target, target);
        params.bottomMargin = gap;
        action.setLayoutParams(params);
        CharSequence label = action.getText();
        action.setContentDescription(label);
        TooltipCompat.setTooltipText(action, label);
        action.setText(null);
        action.setIconResource(icon);
        action.setIconPadding(0);
        action.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        action.setIconSize(getResources().getDimensionPixelSize(R.dimen.space_lg));
        action.setIconTint(ColorStateList.valueOf(requireContext().getColor(R.color.nexa_on_media_meta)));
        action.setInsetTop(0);
        action.setInsetBottom(0);
        action.setPadding(0, 0, 0, 0);
        action.setCornerRadius(target / 2);
        action.setBackgroundTintList(ColorStateList.valueOf(requireContext().getColor(tint)));
        action.setRippleColor(ColorStateList.valueOf(requireContext().getColor(R.color.nexa_short_video_control_ripple)));
    }

    private void arrangeScrollableBody(int heightDp, boolean largeText) {
        LinearLayout root = (LinearLayout) binding.getRoot();
        replaceInParentWithScrollView(root, binding.clipBody, binding.clipBody.getLayoutParams());

        float density = getResources().getDisplayMetrics().density;
        float mediaHeight = largeText ? Math.min(180f, heightDp / 3.4f) : heightDp / 2f;
        arrangeCompactRow(binding.clipStage, Math.round(Math.max(largeText ? 156f : 96f, mediaHeight) * density));
        configureClipSideDetailsPreview();
    }

    /** Configures clipSide + clipDetails preview height so details scroll cleanly within bounds. */
    private void configureClipSideDetailsPreview() {
        arrangeCompactRow(binding.clipDetails, ViewGroup.LayoutParams.WRAP_CONTENT);
        binding.clipDetails.setTextPreviewHeight(binding.clipAuthor, binding.clipCaption);
        binding.clipDetails.setNestedScrollingEnabled(true);
        arrangeCompactRow(binding.clipSide, ViewGroup.LayoutParams.WRAP_CONTENT);
        arrangeCompactRow(binding.clipChrome, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /** Wraps target inside a vertical ScrollView in parent using slotParams. */
    private ScrollView replaceInParentWithScrollView(
            ViewGroup parent, View target, ViewGroup.LayoutParams slotParams) {
        int position = parent.indexOfChild(target);
        ScrollView viewport = new ScrollView(requireContext());
        viewport.setFillViewport(true);
        parent.removeViewAt(position);
        parent.addView(viewport, position, slotParams);
        viewport.addView(target, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return viewport;
    }

    /** Keeps controls inside the safe area while media extends behind the system bars. */
    private static void applyOverlayInsets(View host, View topOverlay, View bottomOverlay) {
        final int topBaseLeft = topOverlay.getPaddingLeft();
        final int topBaseTop = topOverlay.getPaddingTop();
        final int topBaseRight = topOverlay.getPaddingRight();
        final int topBaseBottom = topOverlay.getPaddingBottom();
        final int bottomBaseLeft = bottomOverlay.getPaddingLeft();
        final int bottomBaseTop = bottomOverlay.getPaddingTop();
        final int bottomBaseRight = bottomOverlay.getPaddingRight();
        final int bottomBaseBottom = bottomOverlay.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(host, (view, windowInsets) -> {
            Insets safe = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout()
                    | WindowInsetsCompat.Type.systemBars());
            topOverlay.setPadding(
                    topBaseLeft + safe.left,
                    topBaseTop + safe.top,
                    topBaseRight + safe.right,
                    topBaseBottom);
            bottomOverlay.setPadding(
                    bottomBaseLeft + safe.left,
                    bottomBaseTop,
                    bottomBaseRight + safe.right,
                    bottomBaseBottom + safe.bottom);
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(host);
    }

    private static void arrangeCompactRow(View view, int height) {
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) view.getLayoutParams();
        params.height = height;
        params.weight = 0f;
        view.setLayoutParams(params);
    }

    private void stackClipActions() {
        binding.clipActions.setOrientation(LinearLayout.VERTICAL);
        binding.clipShare.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams originalLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        originalLp.topMargin = getResources().getDimensionPixelSize(R.dimen.space_sm);
        binding.clipOriginal.setLayoutParams(originalLp);
    }

    private static void arrangeLandscapeColumn(View view, float weight) {
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) view.getLayoutParams();
        params.width = 0;
        params.height = ViewGroup.LayoutParams.MATCH_PARENT;
        params.weight = weight;
        view.setLayoutParams(params);
    }

    @Override public void onResume() {
        super.onResume();
        load();
    }

    /** Exposes the clip the viewer is currently on (including swiped clips) for session restore. */
    @Nullable
    public String currentPostId() {
        return visible != null ? visible.id() : selected;
    }

    private void handleMediaReady(@NonNull String postId) {
        if (binding == null || pool == null) return;
        FeedRepository.Post post = waitingForMedia != null && postId.equals(waitingForMedia.id())
                ? waitingForMedia : findLoadedPost(postId);
        if (post == null || !post.id().equals(selected)) return;
        if (waitingForMedia != null && postId.equals(waitingForMedia.id())) {
            waitingForMedia = null;
        }
        revealClip(post);
    }

    private void handleMediaError(@NonNull String postId, boolean accessDenied) {
        if (binding == null || validatingSelection || pool == null
                || !postId.equalsIgnoreCase(selected)
                || (waitingForMedia == null && visible == null)) return;
        if (accessDenied) {
            showUnavailableSelection();
        } else {
            clearClipMetadata();
            showSelectionRetry();
        }
    }

    @Nullable
    private FeedRepository.Post findLoadedPost(@NonNull String postId) {
        for (FeedRepository.Post candidate : loadedPosts) {
            if (candidate.id().equals(postId)) return candidate;
        }
        return null;
    }

    @Override public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (hidden && pool != null) {
            pool.pauseBackground();
            scrubberHandler.removeCallbacks(scrubberTick);
            cancelAvatarPrefetch();
        }
    }

    @Override public void onPause() {
        scrubberHandler.removeCallbacks(scrubberTick);
        cancelAvatarPrefetch();
        cancelSelectionValidation();
        requests.clear();
        loading = false;
        loadingShareChats = false;
        signedIn = false;
        if (shareSheet != null) {
            shareSheet.dismissAllowingStateLoss();
            shareSheet = null;
        }
        clearClip(R.string.short_video_loading);
        super.onPause();
    }

    @Override public void onDestroyView() {
        scrubberHandler.removeCallbacks(scrubberTick);
        scrubberHandler.removeCallbacks(avatarPrefetch);
        avatarPrefetchUrl = null;
        cancelSelectionValidation();
        requests.clear();
        if (binding != null && binding.clipPager != null) {
            binding.clipPager.setAdapter(null);
        }
        pagerAdapter = null;
        if (pool != null) {
            pool.release();
            pool = null;
        }
        loadedPosts.clear();
        visible = null;
        renderedChrome = null;
        waitingForMedia = null;
        immersiveMode = false;
        binding = null;
        super.onDestroyView();
    }

    @Override public void onSaveInstanceState(@NonNull Bundle state) {
        state.putString(ARG_POST_ID, selected);
        if (history != null) {
            state.putBoolean(ARG_MUTED, history.muted);
        }
        super.onSaveInstanceState(state);
    }

    private void load() {
        loading = true;
        signedIn = false;
        clearClip(R.string.short_video_loading);
        requests.add(tokenStore.readTokens().map(tokens -> true).defaultIfEmpty(false)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(hasSession -> {
                    loading = false;
                    signedIn = hasSession;
                    if (!signedIn) {
                        requireSignIn();
                    } else if (selected != null) {
                        validateSelected();
                    } else if (history.canLoadMore) {
                        loadPage();
                    } else {
                        clearClip(history.exhaustedStatus());
                    }
                }, this::requestFailed));
    }

    private boolean canMove(int direction) {
        if (!signedIn || loading) return false;
        if (!validatingSelection) return hasNeighbor(direction);
        // A pending detail can be replaced by a known clip, but cannot start pagination.
        int target = index + direction;
        return target >= 0 && target < history.ids.size();
    }

    private boolean hasNeighbor(int direction) {
        return direction < 0 ? index > 0 : index + 1 < loadedPosts.size() || history.canLoadMore;
    }

    /** Accessibility/keyboard step: moves the pager exactly one clip (instant under reduced motion). */
    private void stepClip(int direction) {
        if (binding == null || pool == null || !isResumed() || !canMove(direction)) return;
        int target = ShortsPlayerPoolPolicy.stepTarget(index, direction, loadedPosts.size());
        if (target >= 0 && target < loadedPosts.size()) {
            binding.clipPager.setCurrentItem(target, ValueAnimator.areAnimatorsEnabled());
        } else if (direction > 0 && history.canLoadMore) {
            loadPage();
        }
    }

    private void loadPage() {
        if (binding == null || loading || !history.canLoadMore) return;
        loading = true;
        String cursor = history.nextCursor;
        if (binding.clipStage.getVisibility() != View.VISIBLE) clearClip(R.string.short_video_loading);
        else showPagingStatus(R.string.short_video_loading);
        requests.add(repository.listShortVideos(PAGE_SIZE, cursor)
                .subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                .subscribe(page -> {
                    loading = false;
                    history.recordPage(cursor, page.nextCursor());
                    int firstNew = loadedPosts.size();
                    for (FeedRepository.Post post : page.items()) {
                        String id = ShortVideoLinks.normalizePostId(post.id());
                        if (ShortVideoLinks.eligible(post) && !history.ids.contains(id)) {
                            history.ids.add(id);
                            loadedPosts.add(post);
                        } else if (ShortVideoLinks.eligible(post) && findLoadedPostIndex(post.id()) < 0) {
                            loadedPosts.add(post);
                        }
                    }
                    rememberLoadedPosts();
                    if (!loadedPosts.isEmpty() && pagerAdapter != null) {
                        pagerAdapter.submitList(new ArrayList<>(loadedPosts));
                    }
                    boolean selectedNew = false;
                    if (firstNew < loadedPosts.size() && index < 0) {
                        index = firstNew;
                        selected = loadedPosts.get(index).id();
                        showClip(loadedPosts.get(index));
                        selectedNew = true;
                    } else if (!history.canLoadMore && selected != null) {
                        if (visible != null) confirmLastClip();
                        else if (binding.clipStage.getVisibility() != View.VISIBLE) validateSelected();
                        else showPagingStatus(R.string.short_video_end);
                    } else if (binding.clipStage.getVisibility() != View.VISIBLE) {
                        clearClip(R.string.short_video_empty);
                    } else {
                        showPagingStatus(0);
                    }
                    // New pages may extend the preload window one clip further; refresh it.
                    if (!selectedNew && index >= 0) refreshPlaybackWindow();
                }, error -> requestFailed(error, this::loadPage, true)));
    }

    private void confirmLastClip() {
        FeedRepository.Post playing = visible;
        if (playing == null) return;
        loading = true;
        showPagingStatus(R.string.short_video_loading);
        requests.add(repository.getPost(playing.id()).subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(post -> {
                    loading = false;
                    if (!ShortVideoLinks.eligible(post) || !playing.id().equalsIgnoreCase(post.id())
                            || !playing.video().url().equals(post.video().url())) {
                        showUnavailableSelection();
                    } else if (visible != null) {
                        revealClip(post);
                        showPagingStatus(R.string.short_video_end);
                    } else {
                        renderPaging();
                    }
                }, error -> {
                    loading = false;
                    if (isSelectionUnavailable(error)) showUnavailableSelection();
                    else requestFailed(error, this::confirmLastClip, true);
                }));
    }

    private void validateSelected() {
        String id = selected;
        if (id == null || loading || !signedIn) return;
        cancelSelectionValidation();
        long generation = selectionGeneration;
        validatingSelection = true;
        boolean keepStage = binding.clipStage.getVisibility() == View.VISIBLE;
        if (keepStage) {
            showSelectionLoading();
        } else {
            clearClip(R.string.short_video_loading);
        }
        selectionRequest.set(repository.getPost(id).subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(post -> {
                    if (!isCurrentSelection(generation, id)) return;
                    validatingSelection = false;
                    if (!id.equalsIgnoreCase(post.id()) || !ShortVideoLinks.eligible(post)) {
                        showUnavailableSelection();
                        return;
                    }
                    showClip(post);
                    // A deep-linked clip lands here alone; keep paging in the background
                    // so vertical swipe continues past the first clip. The deep-linked
                    // clip stays at index 0 and later pages only append distinct posts.
                    if (history.canLoadMore && !loading) {
                        loadPage();
                    }
                }, error -> {
                    if (!isCurrentSelection(generation, id)) return;
                    validatingSelection = false;
                    if (isSelectionUnavailable(error)) {
                        showUnavailableSelection();
                    } else if (keepStage && !(error instanceof FeedApiException failure && failure.getStatus() == 401)) {
                        showSelectionRetry();
                    } else {
                        requestFailed(error);
                    }
                }));
    }

    private boolean isCurrentSelection(long generation, String id) {
        return binding != null && signedIn && validatingSelection
                && selectionGeneration == generation && id.equals(selected);
    }

    private void cancelSelectionValidation() {
        selectionGeneration++;
        validatingSelection = false;
        selectionRequest.set(null);
    }

    private static boolean isSelectionUnavailable(Throwable error) {
        return error instanceof FeedApiException failure && failure.getStatus() != 401
                && (failure.isGone() || failure.getStatus() == 403);
    }

    // Keep the TextureView attached between validated clips. Stop and forget the previous
    // media and actions before waiting for fresh access to the target clip.
    private void showSelectionLoading() {
        clearClipMetadata();
        binding.clipTransitionCover.setVisibility(View.VISIBLE);
        binding.clipPlayer.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        if (pool != null) pool.prepareForNextShort();
        binding.clipStage.setOnClickListener(null);
        binding.clipStage.setClickable(false);
        binding.clipStage.setContentDescription(getString(R.string.short_video_loading));
        binding.clipStatusContainer.setVisibility(View.GONE);
        binding.clipPlayPause.setVisibility(View.GONE);
        binding.clipMute.setVisibility(View.GONE);
        binding.clipPlaybackError.setVisibility(View.GONE);
        binding.clipReload.setVisibility(View.GONE);
        binding.clipBuffering.setVisibility(View.VISIBLE);
        renderPaging();
    }

    private void showSelectionRetry() {
        binding.clipTransitionCover.setVisibility(View.VISIBLE);
        binding.clipBuffering.setVisibility(View.GONE);
        binding.clipPlayPause.setVisibility(View.GONE);
        binding.clipMute.setVisibility(View.GONE);
        binding.clipStatusContainer.setVisibility(View.GONE);
        binding.clipPlaybackError.setVisibility(View.VISIBLE);
        binding.clipPlaybackRetry.setOnClickListener(ignored -> validateSelected());
        binding.clipStage.setContentDescription(getString(R.string.short_video_player));
        binding.clipStage.setOnClickListener(null);
        binding.clipStage.setClickable(false);
        renderPaging();
    }

    private void showUnavailableSelection() {
        if (!hasNeighbor(-1) && !hasNeighbor(1)) {
            clearClip(R.string.short_video_unavailable);
            return;
        }
        if (binding.clipStage.getVisibility() != View.VISIBLE) setEmptyStageMode(false);
        showSelectionLoading();
        binding.clipBuffering.setVisibility(View.GONE);
        binding.clipStage.setContentDescription(getString(R.string.short_video_unavailable));
        showStatus(R.string.short_video_unavailable);
    }

    private void showClip(FeedRepository.Post post) {
        if (binding == null) return;
        String absolute = AppConfig.absoluteMediaUrl(post.video().url());
        if (absolute == null) {
            showUnavailableSelection();
            return;
        }
        int existingIdx = findLoadedPostIndex(post.id());
        if (existingIdx < 0) {
            loadedPosts.add(post);
            existingIdx = loadedPosts.size() - 1;
        } else {
            loadedPosts.set(existingIdx, post);
        }
        rememberLoadedPosts();
        if (binding.clipStage.getVisibility() != View.VISIBLE) setEmptyStageMode(false);
        waitingForMedia = post;
        index = existingIdx;
        selected = post.id();
        if (pagerAdapter != null) {
            final int targetIdx = existingIdx;
            pagerAdapter.submitList(new ArrayList<>(loadedPosts), () -> {
                if (binding == null || pagerAdapter == null) return;
                if (binding.clipPager.getCurrentItem() != targetIdx) {
                    binding.clipPager.setCurrentItem(targetIdx, false);
                }
            });
        }
        applyActiveSelection(post, existingIdx, absolute);
        scrubberHandler.removeCallbacks(scrubberTick);
        scrubberHandler.post(scrubberTick);
        renderPaging();
    }

    /**
     * Activates a clip without rebinding or re-inflating pager pages: the adapter only learns the
     * active id (for resize/listener wiring) and the pool attaches/reuses the pooled player.
     */
    private void applyActiveSelection(
            @NonNull FeedRepository.Post post, int position, @NonNull String absoluteUrl) {
        if (binding == null || pool == null) return;
        List<String> orderedIds = new ArrayList<>(loadedPosts.size());
        Map<String, String> urls = new HashMap<>();
        collectWindow(orderedIds, urls);
        List<String> keepIds = ShortsPlayerPoolPolicy.retentionIds(position, orderedIds);
        // Pool first (attaches the active player to its page slot), then adapter listener/resize.
        pool.onActiveChanged(post.id(), absoluteUrl, keepIds, urls);
        if (pagerAdapter != null) pagerAdapter.setActivePostId(post.id());
        revealClip(post);
        scheduleUpcomingPrefetch(position);
    }

    /** Re-evaluates the preload window after new pages extend the list (no chrome work). */
    private void refreshPlaybackWindow() {
        if (binding == null || pool == null || index < 0 || index >= loadedPosts.size()) return;
        FeedRepository.Post post = loadedPosts.get(index);
        if (!post.id().equals(selected) || post.video() == null) return;
        String url = AppConfig.absoluteMediaUrl(post.video().url());
        if (url == null) return;
        List<String> orderedIds = new ArrayList<>(loadedPosts.size());
        Map<String, String> urls = new HashMap<>();
        collectWindow(orderedIds, urls);
        List<String> keepIds = ShortsPlayerPoolPolicy.retentionIds(index, orderedIds);
        pool.onActiveChanged(post.id(), url, keepIds, urls);
    }

    private void collectWindow(List<String> orderedIds, Map<String, String> urls) {
        for (FeedRepository.Post item : loadedPosts) {
            String media = item.video() == null ? null : AppConfig.absoluteMediaUrl(item.video().url());
            orderedIds.add(media == null ? null : item.id());
            if (media != null) urls.put(item.id(), media);
        }
    }

    private void revealClip(FeedRepository.Post post) {
        if (binding == null || post == null) return;
        fitImmersiveVideo();
        visible = post;
        boolean chromeCurrent = post.equals(renderedChrome)
                && binding.clipTransitionCover.getVisibility() != View.VISIBLE
                && binding.clipActions.getVisibility() == View.VISIBLE
                && binding.clipStatusContainer.getVisibility() != View.VISIBLE
                && binding.clipPlaybackError.getVisibility() != View.VISIBLE;
        if (chromeCurrent) {
            return;
        }
        renderedChrome = post;
        String author = post.author().displayName();
        binding.clipAuthor.setText(author);
        binding.clipAuthor.setVisibility(author == null || author.isBlank() ? View.GONE : View.VISIBLE);
        binding.clipCaption.bind(post.id(), post.body(), binding.clipDetails);
        binding.clipStatusContainer.setVisibility(View.GONE);
        binding.clipPlaybackError.setVisibility(View.GONE);
        binding.clipMute.setVisibility(View.VISIBLE);
        binding.clipRightRail.setVisibility(View.VISIBLE);
        binding.clipScrubber.setVisibility(View.VISIBLE);
        binding.clipAuthorAvatar.setName(author == null ? "" : author);
        binding.clipAuthorAvatar.setAvatarUrl(post.author().avatarUrl());
        binding.clipAuthorAvatar.setOnlineStatus(null);
        int total = 0;
        FeedRepository.Reaction featured = null;
        for (FeedRepository.Reaction reaction : post.reactions()) {
            total += reaction.count();
            if (featured == null || reaction.mine() || (!featured.mine() && reaction.count() > featured.count())) {
                featured = reaction;
            }
        }
        binding.clipReactionCount.setVisibility(total > 0 ? View.VISIBLE : View.GONE);
        if (featured != null) {
            binding.clipReactionCount.setText(getString(R.string.feed_reaction_pill, featured.emoji(), total));
            binding.clipReactionCount.setContentDescription(getString(R.string.video_reactions_cd, total));
        }
        binding.clipCommentCount.setText(getString(R.string.display_count, post.commentCount()));
        binding.clipTransitionCover.setVisibility(View.GONE);
        binding.clipActions.setVisibility(View.VISIBLE);
        binding.clipShare.setEnabled(true);
        binding.clipOriginal.setEnabled(true);
        renderPaging();
    }

    private void fitImmersiveVideo() {
        // The pooled player is attached to the active pager page's PlayerView, not to
        // binding.clipPlayer, so the resize must be delegated to the adapter.
        if (pagerAdapter != null) {
            pagerAdapter.fitActiveVideo();
        }
    }

    private void clearClip(int message) {
        if (binding == null) return;
        clearClipMetadata();
        cancelAvatarPrefetch();
        lastScrubberProgress = -1;
        if (pool != null) pool.reset();
        setEmptyStageMode(true);
        binding.clipStage.setOnClickListener(null);
        binding.clipStage.setClickable(false);
        binding.clipStage.setContentDescription(getString(R.string.short_video_player));
        showStatus(message);
        binding.clipPlayPause.setVisibility(View.GONE);
        binding.clipMute.setVisibility(View.GONE);
        binding.clipRightRail.setVisibility(View.GONE);
        binding.clipScrubber.setVisibility(View.GONE);
        binding.clipBuffering.setVisibility(View.GONE);
        binding.clipPlaybackError.setVisibility(View.GONE);
        binding.clipPlayer.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        binding.clipTransitionCover.setVisibility(View.GONE);
        binding.clipReload.setVisibility(View.GONE);
        renderPaging();
    }

    private void clearClipMetadata() {
        waitingForMedia = null;
        visible = null;
        renderedChrome = null;
        binding.clipDetails.scrollTo(0, 0);
        binding.clipAuthor.setText(null);
        binding.clipAuthor.setVisibility(View.GONE);
        binding.clipCaption.bind(null, null, binding.clipDetails);
        binding.clipActions.setVisibility(View.GONE);
        binding.clipShare.setEnabled(false);
        binding.clipOriginal.setEnabled(false);
    }

    private void setEmptyStageMode(boolean empty) {
        binding.clipStage.setVisibility(empty ? View.GONE : View.VISIBLE);
        binding.clipDetails.setVisibility(empty ? View.GONE : View.VISIBLE);
        if (!empty) {
            binding.clipEmptyIcon.setVisibility(View.GONE);
            binding.clipStatusProgress.setVisibility(View.GONE);
        }
        binding.clipStatus.setGravity(empty ? Gravity.CENTER : Gravity.START);
        if (immersiveMode) {
            ViewGroup.LayoutParams raw = binding.clipSide.getLayoutParams();
            if (raw instanceof FrameLayout.LayoutParams params) {
                params.gravity = empty ? Gravity.CENTER : Gravity.BOTTOM;
                binding.clipSide.setLayoutParams(params);
            }
            binding.clipSide.setBackgroundResource(empty ? 0 : R.drawable.bg_short_video_caption_scrim);
        } else {
            binding.clipChrome.setGravity(empty ? Gravity.CENTER : Gravity.TOP);
        }
    }

    private void renderPaging() {
        if (binding == null) return;
        boolean previous = canMove(-1);
        boolean next = canMove(1);
        if (previous != pagingPrevious || next != pagingNext) {
            pagingPrevious = previous;
            pagingNext = next;
            binding.clipStage.setDirections(previous, next);
        }
        int hint = swipeHint(binding.clipStage.getVisibility() == View.VISIBLE, previous, next);
        if (hint != pagingHint) {
            pagingHint = hint;
            if (hint != 0) binding.clipSwipeHint.setText(hint);
        }
        boolean showHint = hint != 0 && (!immersiveMode || visible == null);
        if (showHint != pagingHintVisible) {
            pagingHintVisible = showHint;
            binding.clipSwipeHint.setVisibility(showHint ? View.VISIBLE : View.GONE);
        }
    }

    @StringRes
    static int swipeHint(boolean stageVisible, boolean previous, boolean next) {
        if (!stageVisible || (!previous && !next)) return 0;
        if (previous && next) return R.string.short_video_swipe_hint;
        return next ? R.string.short_video_swipe_next : R.string.short_video_swipe_previous;
    }

    private void showStatus(int message) {
        binding.clipStatus.setText(message);
        binding.clipStatusContainer.setVisibility(View.VISIBLE);
        boolean stageEmpty = binding.clipStage.getVisibility() != View.VISIBLE;
        if (stageEmpty) {
            boolean isLoading = message == R.string.short_video_loading;
            binding.clipStatusProgress.setVisibility(isLoading ? View.VISIBLE : View.GONE);
            binding.clipEmptyIcon.setVisibility(message == R.string.short_video_empty ? View.VISIBLE : View.GONE);
            binding.clipStatus.setTextAppearance(isLoading
                    ? R.style.TextAppearance_NexaChat_BodyMedium
                    : R.style.TextAppearance_NexaChat_TitleMedium);
            binding.clipStatus.setTextColor(requireContext().getColor(R.color.nexa_on_media_meta));
        } else {
            binding.clipStatusProgress.setVisibility(View.GONE);
            binding.clipEmptyIcon.setVisibility(View.GONE);
            binding.clipStatus.setTextAppearance(R.style.TextAppearance_NexaChat_BodyMedium);
            binding.clipStatus.setTextColor(requireContext().getColor(R.color.nexa_on_media_meta));
        }
    }

    private void showPagingStatus(int message) {
        binding.clipReload.setVisibility(View.GONE);
        if (binding.clipPlaybackError.getVisibility() == View.VISIBLE || message == 0) {
            binding.clipStatusContainer.setVisibility(View.GONE);
        } else {
            showStatus(message);
        }
        renderPaging();
    }

    private void requestFailed(Throwable error) {
        requestFailed(error, this::load, false);
    }

    private void requestFailed(Throwable error, Runnable retry, boolean paging) {
        loading = false;
        if (!isAdded() || binding == null) return;
        if (error instanceof FeedApiException failure) {
            if (failure.getStatus() == 401) {
                requireSignIn();
                return;
            }
            if (failure.isGone() || failure.getStatus() == 403) {
                clearClip(R.string.short_video_unavailable);
                return;
            }
        }
        if (paging && binding.clipStage.getVisibility() == View.VISIBLE) {
            showPagingStatus(R.string.short_video_paging_failed);
            if (binding.clipPlaybackError.getVisibility() == View.VISIBLE) return;
        } else {
            clearClip(R.string.feed_error);
        }
        showAction(R.string.action_retry, retry);
    }

    private void requireSignIn() {
        cancelSelectionValidation();
        signedIn = false;
        clearClip(R.string.short_video_sign_in);
        showAction(R.string.action_sign_in, () -> {
            Bundle args = new Bundle();
            args.putString(ARG_RETURN_POST_ID, selected);
            nav().navigate(R.id.action_global_login, args);
        });
    }

    private void showAction(int label, Runnable action) {
        if (binding == null) return;
        binding.clipReload.setText(label);
        binding.clipReload.setVisibility(View.VISIBLE);
        binding.clipReload.setOnClickListener(ignored -> action.run());
    }

    private void share() {
        String link = visible == null ? null : ShortVideoLinks.shareUrl(visible.id());
        if (link == null || shareSheet != null || loadingShareChats) return;
        loadingShareChats = true;
        requests.add(conversationRepository.inboxFlow()
                .first(List.of())
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        chats -> {
                            loadingShareChats = false;
                            if (!isAdded() || binding == null || shareSheet != null) return;
                            showSharePicker(link, chats);
                        },
                        ignored -> {
                            loadingShareChats = false;
                            if (!isAdded() || binding == null || shareSheet != null) return;
                            showSharePicker(link, List.of());
                        }));
    }

    private void showSharePicker(@NonNull String link, @NonNull List<ConversationSummary> chats) {
        if (getChildFragmentManager().isStateSaved()
                || getChildFragmentManager().findFragmentByTag(ShareToChatBottomSheet.TAG) != null) {
            return;
        }
        ShareToChatBottomSheet sheet = ShareToChatBottomSheet.newInstance(
                link,
                chats,
                new ShareToChatBottomSheet.Listener() {
                    @Override
                    public void onConversationChosen(
                            @NonNull String conversationId, @NonNull String shareText) {
                        shareSheet = null;
                        Bundle args = new Bundle();
                        args.putString("conversationId", conversationId);
                        args.putString(ARG_SHARE_LINK, shareText);
                        nav().navigate(R.id.chatFragment, args);
                    }

                    @Override
                    public void onCopyShareText(@NonNull String shareText) {
                        shareSheet = null;
                        copy(shareText);
                    }

                    @Override
                    public void onDismissed() {
                        shareSheet = null;
                    }
                });
        shareSheet = sheet;
        sheet.show(getChildFragmentManager(), ShareToChatBottomSheet.TAG);
    }

    private void copy(String link) {
        ClipboardManager clipboard = requireContext().getSystemService(ClipboardManager.class);
        if (clipboard == null) return;
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.short_video_title), link));
        Snackbar.make(binding.getRoot(), R.string.short_video_link_copied, Snackbar.LENGTH_SHORT).show();
    }

    private NavController nav() {
        return NavHostFragment.findNavController(this);
    }

    /** Retains pagination state across rotation. Every selected post is revalidated. */
    public static final class ClipHistory extends ViewModel {
        final List<String> ids = new ArrayList<>();
        /** Loaded posts retained with {@link #ids} so rotation restores the pager. */
        final List<FeedRepository.Post> posts = new ArrayList<>();
        String nextCursor;
        boolean canLoadMore = true;
        boolean muted = true;
        private boolean loadedPage;

        void recordPage(@Nullable String cursor, @Nullable String returnedCursor) {
            nextCursor = returnedCursor;
            canLoadMore = nextCursor != null && !nextCursor.equals(cursor);
            loadedPage = true;
        }

        void rejectInvalidLink() {
            canLoadMore = false;
            loadedPage = false;
        }

        @StringRes
        int exhaustedStatus() {
            return loadedPage && ids.isEmpty() ? R.string.short_video_empty : R.string.short_video_unavailable;
        }
    }
}
