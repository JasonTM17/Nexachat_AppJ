package com.nexachat.feature.feed.ui;

import static com.nexachat.feature.feed.model.ShortVideoLinks.ARG_POST_ID;
import static com.nexachat.feature.feed.model.ShortVideoLinks.ARG_RETURN_POST_ID;
import static com.nexachat.feature.feed.model.ShortVideoLinks.ARG_SHARE_LINK;
import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.annotation.StringRes;
import androidx.appcompat.widget.TooltipCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import androidx.fragment.app.DialogFragment;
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
import com.nexachat.core.ui.policy.BottomNavPolicy;
import com.nexachat.core.ui.components.A11yContainerRules;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.databinding.FragmentShortVideoBinding;
import com.nexachat.feature.feed.model.ShortVideoFeedPolicy.FeedMode;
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
import com.nexachat.feature.feed.adapter.ReactionPeopleSheet;
import com.nexachat.feature.feed.adapter.ShortVideoPagerAdapter;
import com.nexachat.feature.feed.model.FeedApiException;
import com.nexachat.feature.feed.model.FeedRules;
import com.nexachat.feature.feed.model.FeedSyncBus;
import com.nexachat.feature.feed.model.ShortVideoCommentsPolicy;
import com.nexachat.feature.feed.model.ShortVideoFeedPolicy;
import com.nexachat.feature.feed.model.ShortVideoFormat;
import com.nexachat.feature.feed.model.ShortVideoLayoutPolicy;
import com.nexachat.feature.feed.model.ShortVideoLinks;
import com.nexachat.feature.feed.model.ShortVideoPlayerPool;
import com.nexachat.feature.feed.model.ShortVideoResumePolicy;
import com.nexachat.feature.feed.model.ShortsPlayerPoolPolicy;
import com.nexachat.feature.feed.repository.FeedMediaCache;
import com.nexachat.feature.feed.repository.FeedRepository;
/** Plays one published clip at a time and refreshes access whenever a clip is opened. */
@AndroidEntryPoint
@OptIn(markerClass = UnstableApi.class)
public final class ShortVideoFragment extends Fragment {
    private static final int PAGE_SIZE = 12;
    private static final int PAGE_LOAD_AHEAD = 3;
    private static final String ARG_MUTED = "clipMuted";
    private static final String ARG_FEED_MODE = "clipFeedMode";
    private static final String ARG_LAUNCH_RESOLVED = "clipLaunchResolved";
    private static final int COMPACT_WIDTH_DP = 360;
    private static final int COMPACT_HEIGHT_DP = 440;
    private static final float LARGE_FONT_SCALE = 1.5f;
    private static final long SCRUBBER_TICK_MS = 100L;

    @Inject public FeedRepository repository;
    @Inject public FeedSyncBus syncBus;
    @Inject public TokenStore tokenStore;
    @Inject public OkHttpClient client;
    @Inject public ConversationRepository conversationRepository;

    private final CompositeDisposable requests = new CompositeDisposable();
    private final CompositeDisposable syncRequests = new CompositeDisposable();
    private final SerialDisposable selectionRequest = new SerialDisposable();
    private final com.nexachat.core.common.ViewDialogTracker dialogTracker =
            new com.nexachat.core.common.ViewDialogTracker();
    private final ShortVideoFeedPolicy.Epoch feedEpoch = new ShortVideoFeedPolicy.Epoch();
    private final Handler scrubberHandler = new Handler(Looper.getMainLooper());
    private int emptyPagesSkipped;
    private ClipHistory history;
    private FragmentShortVideoBinding binding;
    @Nullable private ShortVideoPlayerPool pool;
    private ShortVideoPagerAdapter pagerAdapter;
    @Nullable private ViewPager2.OnPageChangeCallback clipPageChangeCallback;
    private final Set<String> reactionsInFlight = new HashSet<>();
    private final List<FeedRepository.Post> loadedPosts = new ArrayList<>();
    private final List<String> windowIds = new ArrayList<>();
    private final Map<String, String> windowUrls = new HashMap<>();
    @Nullable private LinearLayout overlayRailColumn;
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
    private boolean confirmingLastClip;
    private long confirmLastGeneration;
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
            scrubberHandler.postDelayed(this, SCRUBBER_TICK_MS);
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
    @Nullable private String confirmedLastId;
    /** Monotonic time of the last onPause; -1 when no resume-in-place candidate exists. */
    private long pausedAtElapsedMs = -1L;
    /** Feed epoch captured at onPause so a mode/view reset forces the validated reload. */
    private int pausedFeedEpoch = -1;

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
        boolean restored = state != null;
        if (state != null) {
            history.muted = state.getBoolean(ARG_MUTED, history.muted);
            history.launchResolved = state.getBoolean(ARG_LAUNCH_RESOLVED, true);
        }
        String argPostId = getArguments() == null ? null : getArguments().getString(ARG_POST_ID);
        boolean hasArgDeepLink = ShortVideoLinks.normalizePostId(argPostId) != null;
        boolean freshOpen = ShortVideoFeedPolicy.isFreshLaunch(restored, history.launchResolved);
        history.mode = ShortVideoFeedPolicy.resolveLaunchMode(freshOpen, hasArgDeepLink,
                state == null ? null : state.getString(ARG_FEED_MODE), history.mode);
        // The deep-link argument is one-shot: once this launch has been resolved, a
        // back-stack view re-creation must reuse the retained mode instead of forcing For You.
        history.launchResolved = true;
        setupFeedTabs();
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
        if (initial == null && freshOpen
                && ShortVideoFeedPolicy.resolvesDeepLink(argPostId, history.mode)) {
            initial = argPostId;
        }
        openedViaDeepLink = ShortVideoFeedPolicy.openedViaDeepLink(freshOpen, initial);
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
        binding.clipOverlayBack.setOnClickListener(ignored -> leaveShorts());
        Configuration config = getResources().getConfiguration();
        boolean hidesDock = ShortVideoLayoutPolicy.hidesDock(
                config.screenWidthDp, config.screenHeightDp, config.fontScale,
                config.orientation == Configuration.ORIENTATION_LANDSCAPE);
        if (!BottomNavPolicy.shouldShowToolbarUpNavigation(
                R.id.shortVideoFragment, openedViaDeepLink, hidesDock)) {
            binding.clipToolbar.setNavigationIcon(null);
            binding.clipToolbar.setNavigationContentDescription(null);
        } else {
            binding.clipToolbar.setNavigationOnClickListener(ignored -> leaveShorts());
        }
        binding.clipShare.setOnClickListener(ignored -> share());
        binding.clipOriginal.setOnClickListener(ignored -> {
            FeedRepository.Post post = visible;
            if (post == null) return;
            openPostDetail(post.id());
        });
        getChildFragmentManager().setFragmentResultListener(
                ShareToChatBottomSheet.RESULT_KEY, getViewLifecycleOwner(), (key, result) -> {
                    String action = result.getString(ShareToChatBottomSheet.RESULT_ACTION);
                    shareSheet = null;
                    if (ShareToChatBottomSheet.ACTION_CONVERSATION.equals(action)) {
                        String conversationId = result.getString(ShareToChatBottomSheet.RESULT_CONVERSATION_ID);
                        String shareText = result.getString(ShareToChatBottomSheet.RESULT_SHARE_TEXT, "");
                        if (conversationId != null && !conversationId.isBlank()) {
                            Bundle args = new Bundle();
                            args.putString("conversationId", conversationId);
                            args.putString(ARG_SHARE_LINK, shareText);
                            com.nexachat.core.common.SafeNavigation.navigateIfAt(
                                    this, R.id.shortVideoFragment, R.id.chatFragment, args);
                        }
                    } else if (ShareToChatBottomSheet.ACTION_COPY.equals(action)) {
                        String shareText = result.getString(ShareToChatBottomSheet.RESULT_SHARE_TEXT, "");
                        if (!shareText.isEmpty()) {
                            copy(shareText);
                        }
                    }
                });
        syncRequests.add(syncBus.observe()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::applyFeedSync, ignored -> { }));
        clearClip(R.string.short_video_loading);
    }

    /** Wires the centered For You / Following tabs with selected state and D-pad switching. */
    private void setupFeedTabs() {
        A11yContainerRules.suppressFocusTarget(binding.clipFeedTabsScroll);
        ViewCompat.setAccessibilityHeading(binding.clipFeedTabs, true);
        ViewCompat.setAccessibilityDelegate(binding.clipFeedTabs, new AccessibilityDelegateCompat() {
            @Override
            public void onInitializeAccessibilityNodeInfo(
                    @NonNull View host, @NonNull AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setCollectionInfo(AccessibilityNodeInfoCompat.CollectionInfoCompat.obtain(
                        1, ShortVideoFeedPolicy.TAB_COUNT, false,
                        AccessibilityNodeInfoCompat.CollectionInfoCompat.SELECTION_MODE_SINGLE));
            }
        });
        bindFeedTab(binding.clipTabFollowing, ShortVideoFeedPolicy.TAB_FOLLOWING);
        bindFeedTab(binding.clipTabForYou, ShortVideoFeedPolicy.TAB_FOR_YOU);
        syncFeedTabs();
    }

    private void bindFeedTab(TextView tab, int tabIndex) {
        tab.setOnClickListener(ignored -> switchFeedMode(ShortVideoFeedPolicy.modeForTab(tabIndex)));
        ViewCompat.setAccessibilityDelegate(tab, new AccessibilityDelegateCompat() {
            @Override
            public void onInitializeAccessibilityNodeInfo(
                    @NonNull View host, @NonNull AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setSelected(host.isSelected());
                info.setCollectionItemInfo(AccessibilityNodeInfoCompat.CollectionItemInfoCompat.obtain(
                        0, 1, tabIndex, 1, false, host.isSelected()));
            }
        });
        tab.setOnKeyListener((view, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() > 0) return false;
            int direction = keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? -1
                    : keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
            if (direction == 0) return false;
            int target = ShortVideoFeedPolicy.moveTab(tabIndex, direction);
            if (target < 0) return false;
            TextView sibling = target == ShortVideoFeedPolicy.TAB_FOLLOWING
                    ? binding.clipTabFollowing : binding.clipTabForYou;
            sibling.requestFocus();
            switchFeedMode(ShortVideoFeedPolicy.modeForTab(target));
            return true;
        });
    }

    private void syncFeedTabs() {
        if (binding == null || history == null) return;
        ShortVideoFeedPolicy.applyTabSelection(
                binding.clipTabFollowing, binding.clipTabForYou, history.mode);
    }

    /** Switches between For You and Following, discarding the previous feed and stale responses. */
    private void switchFeedMode(@NonNull FeedMode next) {
        if (binding == null || history == null) return;
        if (next == history.mode) {
            syncFeedTabs();
            return;
        }
        if (commentsShowing()) dismissComments();
        feedEpoch.next();
        confirmLastGeneration++;
        confirmingLastClip = false;
        loading = false;
        loadingShareChats = false;
        cancelSelectionValidation();
        requests.clear();
        scrubberHandler.removeCallbacks(scrubberTick);
        cancelAvatarPrefetch();
        reactionsInFlight.clear();
        emptyPagesSkipped = 0;
        history.resetForMode(next);
        loadedPosts.clear();
        windowIds.clear();
        windowUrls.clear();
        index = -1;
        selected = null;
        openedViaDeepLink = false;
        resetViewCaches();
        if (pagerAdapter != null) {
            pagerAdapter.setActivePostId(null);
            pagerAdapter.submitList(new ArrayList<>());
        }
        confirmedLastId = null;
        if (binding.clipPager.getCurrentItem() != 0) {
            binding.clipPager.setCurrentItem(0, false);
        }
        clearClip(R.string.short_video_loading);
        syncFeedTabs();
        if (!isResumed()) return;
        if (signedIn) {
            loadPage();
        } else {
            load();
        }
    }

    /** Leaves the immersive Shorts tab back to the previous destination (never a dead end). */
    private void leaveShorts() {
        if (!isAdded()) return;
        // An open comments sheet closes first; only a closed sheet lets Shorts leave.
        if (ShortVideoCommentsPolicy.backAction(commentsShowing())
                == ShortVideoCommentsPolicy.BackAction.CLOSE_SHEET) {
            dismissComments();
            return;
        }
        NavController controller = nav();
        if (!controller.navigateUp()) {
            controller.navigate(R.id.inboxFragment);
        }
    }

    /** Opens the in-place comments sheet over the playing clip instead of leaving Shorts. */
    private void openComments() {
        FeedRepository.Post post = visible;
        if (post == null || !isAdded() || getChildFragmentManager().isStateSaved()
                || getChildFragmentManager().findFragmentByTag(ShortVideoCommentsSheet.TAG) != null) {
            return;
        }
        ShortVideoCommentsSheet.newInstance(post.id(), post.commentCount())
                .show(getChildFragmentManager(), ShortVideoCommentsSheet.TAG);
    }

    private boolean commentsShowing() {
        return isAdded()
                && getChildFragmentManager().findFragmentByTag(ShortVideoCommentsSheet.TAG) != null;
    }

    private void dismissComments() {
        if (!isAdded()) return;
        Fragment sheet = getChildFragmentManager().findFragmentByTag(ShortVideoCommentsSheet.TAG);
        if (sheet instanceof DialogFragment dialog) {
            dialog.dismiss();
        }
    }

    /** Keeps the playing clip and its pager page in sync with comment/reaction mutations. */
    private void applyFeedSync(@NonNull FeedSyncBus.Event event) {
        if (binding == null || !(event instanceof FeedSyncBus.PostUpdated updated)) return;
        FeedRepository.Post post = updated.post();
        int idx = findLoadedPostIndex(post.id());
        if (idx < 0) return;
        FeedRepository.Post current = loadedPosts.get(idx);
        FeedRepository.Post merged = post.video() == null && current.video() != null
                ? new FeedRepository.Post(
                        post.id(), post.author(), post.body(), post.image(), post.images(),
                        current.video(), post.createdAt(), post.editedAt(), post.commentCount(),
                        post.reactions(), post.mine(), post.audience())
                : post;
        if (merged.equals(current)) return;
        loadedPosts.set(idx, merged);
        rememberLoadedPosts();
        if (pagerAdapter != null) {
            pagerAdapter.submitList(new ArrayList<>(loadedPosts));
        }
        if (visible != null && visible.id().equals(merged.id())) {
            revealClip(merged);
        }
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
        clipPageChangeCallback = new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                if (binding == null || pool == null || position < 0 || position >= loadedPosts.size()) {
                    return;
                }
                confirmLastGeneration++;
                if (confirmingLastClip) {
                    confirmingLastClip = false;
                    loading = false;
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
                if (position == loadedPosts.size() - 1 && !history.canLoadMore && !loading
                        && !post.id().equals(confirmedLastId)) {
                    confirmLastClip();
                } else if (position >= loadedPosts.size() - PAGE_LOAD_AHEAD && history.canLoadMore && !loading) {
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
        };
        binding.clipPager.registerOnPageChangeCallback(clipPageChangeCallback);
    }

    /** Keeps page views laid out without change animations so swipes/settle do no extra rebinds. */
    private void tunePagerRecyclerView() {
        View child = binding.clipPager.getChildAt(0);
        if (child instanceof RecyclerView recycler) {
            recycler.setHasFixedSize(true);
            recycler.setItemAnimator(null);
            recycler.setItemViewCacheSize(ShortsPlayerPoolPolicy.PAGE_VIEW_CACHE_SIZE);
            recycler.setOverScrollMode(View.OVER_SCROLL_NEVER);
        }
    }

    private void setupRightRailAndScrubber() {
        binding.clipReactionCount.setOnClickListener(this::openReactionPeople);
        binding.clipLikeButton.setOnClickListener(ignored -> toggleLike());
        binding.clipLikeButton.setOnLongClickListener(ignored -> {
            if (pagerAdapter == null) return false;
            return pagerAdapter.openReactionPicker();
        });
        ViewCompat.replaceAccessibilityAction(binding.clipLikeButton,
                AccessibilityActionCompat.ACTION_LONG_CLICK, getString(R.string.feed_react_cd),
                (view, arguments) -> view.performLongClick());
        binding.clipCommentButton.setOnClickListener(ignored -> openComments());
        binding.clipCommentCount.setOnClickListener(ignored -> openComments());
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

    /** Opens the reaction people list; multiple reaction kinds offer a small chooser first. */
    private void openReactionPeople(View anchor) {
        FeedRepository.Post post = visible;
        if (post == null || post.reactions().isEmpty()) return;
        if (post.reactions().size() == 1) {
            ReactionPeopleSheet.show(getChildFragmentManager(), post.id(), post.reactions().get(0).emoji());
            return;
        }
        PopupMenu menu = dialogTracker.track(new PopupMenu(requireContext(), anchor));
        for (FeedRepository.Reaction reaction : post.reactions()) {
            menu.getMenu().add(getString(R.string.feed_reaction_pill, reaction.emoji(), reaction.count()))
                    .setOnMenuItemClickListener(item -> {
                        ReactionPeopleSheet.show(getChildFragmentManager(), post.id(), reaction.emoji());
                        return true;
                    });
        }
        menu.show();
    }

    /** Tap on the heart toggles the ❤️ reaction; the pulse mirrors the optimistic press feedback. */
    private void toggleLike() {
        FeedRepository.Post post = visible;
        if (post == null || binding == null) return;
        toggleReelReaction(post, "❤️");
        if (ValueAnimator.areAnimatorsEnabled()) {
            binding.clipLikeButton.setScaleX(0.82f);
            binding.clipLikeButton.setScaleY(0.82f);
            binding.clipLikeButton.animate().scaleX(1f).scaleY(1f).setDuration(160L).start();
        }
    }

    private void openPostDetail(@NonNull String postId) {
        Bundle args = new Bundle();
        args.putString("postId", postId);
        com.nexachat.core.common.SafeNavigation.navigateIfAt(
                this, R.id.shortVideoFragment, R.id.postDetailFragment, args);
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
        } else {
            if (ShortVideoLayoutPolicy.inlineLandscapeHeader(config.screenWidthDp,
                    config.screenHeightDp, config.fontScale, landscape)) {
                arrangeOverlayHeaderTabs();
            }
            arrangeCompactRail();
            if (landscape && !largeText && !(shortWindow && narrow)) {
                arrangeLandscapeSplitBody();
            } else {
                arrangeScrollableBody(config.screenHeightDp, largeText);
            }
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
        int match = ViewGroup.LayoutParams.MATCH_PARENT;
        int wrap = ViewGroup.LayoutParams.WRAP_CONTENT;
        LinearLayout root = (LinearLayout) binding.getRoot();
        binding.clipBody.removeView(binding.clipStage);
        binding.clipBody.removeView(binding.clipSide);
        root.removeView(binding.clipBody);
        root.removeView(binding.clipHeader);

        FrameLayout canvas = new FrameLayout(requireContext());
        canvas.setBackgroundColor(requireContext().getColor(R.color.nexa_short_video_surface));
        root.addView(canvas, new LinearLayout.LayoutParams(match, match));
        canvas.addView(binding.clipStage, new FrameLayout.LayoutParams(match, match));
        canvas.addView(binding.clipSide, new FrameLayout.LayoutParams(match, wrap, Gravity.BOTTOM));
        ViewParent scrubberParent = binding.clipScrubber.getParent();
        if (scrubberParent instanceof ViewGroup scrubberGroup) {
            scrubberGroup.removeView(binding.clipScrubber);
        }
        canvas.addView(binding.clipScrubber, new FrameLayout.LayoutParams(match,
                getResources().getDimensionPixelSize(R.dimen.min_touch_target), Gravity.BOTTOM));
        canvas.addView(binding.clipHeader, new FrameLayout.LayoutParams(match, wrap, Gravity.TOP));

        binding.clipStage.setBackgroundColor(requireContext().getColor(R.color.nexa_short_video_surface));
        binding.clipHeader.setBackgroundResource(R.drawable.bg_short_video_top_fade);
        binding.clipToolbar.setVisibility(View.GONE);
        binding.clipOverlayBack.setVisibility(View.VISIBLE);
        arrangeOverlayHeaderTabs();
        arrangeOverlayActions();
        arrangeCompactRow(binding.clipDetails, wrap);
        binding.clipDetails.setHeightLimit(
                getResources().getDimensionPixelSize(R.dimen.short_video_overlay_caption_max_height));
        binding.clipDetails.setNestedScrollingEnabled(true);
        applyOverlayInsets(canvas, binding.clipHeader, binding.clipSide, binding.clipScrubber);
    }

    /**
     * Moves the scrollable tab strip into the overlay top bar between the back and mute
     * controls. Margins equal the circular buttons plus their edge gap so the tabs stay
     * centered without overlapping either button; long labels/locales scroll horizontally.
     */
    private void arrangeOverlayHeaderTabs() {
        int wrap = ViewGroup.LayoutParams.WRAP_CONTENT;
        int target = getResources().getDimensionPixelSize(R.dimen.min_touch_target);
        int edge = getResources().getDimensionPixelSize(R.dimen.space_sm);
        int gap = getResources().getDimensionPixelSize(R.dimen.space_xs);
        ViewParent tabsParent = binding.clipFeedTabsScroll.getParent();
        if (tabsParent instanceof ViewGroup parentGroup) {
            parentGroup.removeView(binding.clipFeedTabsScroll);
        }
        FrameLayout.LayoutParams tabsParams = new FrameLayout.LayoutParams(
                wrap, wrap, Gravity.CENTER);
        tabsParams.setMarginStart(target + edge + gap);
        tabsParams.setMarginEnd(target + edge + gap);
        binding.clipHeaderBar.addView(binding.clipFeedTabsScroll, tabsParams);
    }

    private void arrangeOverlayActions() {
        int target = getResources().getDimensionPixelSize(R.dimen.min_touch_target);
        int edge = getResources().getDimensionPixelSize(R.dimen.space_md);
        int match = ViewGroup.LayoutParams.MATCH_PARENT;
        int wrap = ViewGroup.LayoutParams.WRAP_CONTENT;
        ViewParent actionsParent = binding.clipActions.getParent();
        if (actionsParent instanceof ViewGroup actionsGroup) actionsGroup.removeView(binding.clipActions);
        binding.clipSide.removeView(binding.clipChrome);
        LinearLayout row = new LinearLayout(requireContext());
        row.setGravity(Gravity.BOTTOM);
        row.setBaselineAligned(false);
        binding.clipSide.addView(row, new LinearLayout.LayoutParams(match, wrap));
        row.addView(binding.clipChrome, new LinearLayout.LayoutParams(0, wrap, 1f));
        LinearLayout rightColumn = new LinearLayout(requireContext());
        rightColumn.setOrientation(LinearLayout.VERTICAL);
        rightColumn.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams railColumn = new LinearLayout.LayoutParams(wrap, wrap);
        railColumn.setMarginEnd(edge);
        row.addView(rightColumn, railColumn);
        ViewParent railParent = binding.clipRightRail.getParent();
        if (railParent instanceof ViewGroup parentGroup) parentGroup.removeView(binding.clipRightRail);
        rightColumn.addView(binding.clipRightRail, new LinearLayout.LayoutParams(wrap, wrap));
        rightColumn.addView(binding.clipActions, new LinearLayout.LayoutParams(wrap, wrap));
        overlayRailColumn = rightColumn;
        styleOverlayRail(target);
    }

    private void styleOverlayRail(int target) {
        boolean compact = ShortVideoLayoutPolicy.useCompactRail(
                getResources().getConfiguration().screenHeightDp);
        int gap = getResources().getDimensionPixelSize(R.dimen.space_sm);
        int tight = getResources().getDimensionPixelSize(R.dimen.space_xs);
        int wrap = ViewGroup.LayoutParams.WRAP_CONTENT;
        binding.clipRightRail.setOrientation(LinearLayout.VERTICAL);
        binding.clipRightRail.setGravity(Gravity.CENTER_HORIZONTAL);
        int avatarSize = getResources().getDimensionPixelSize(compact
                ? R.dimen.short_video_avatar_compact_size : R.dimen.short_video_avatar_size);
        LinearLayout.LayoutParams avatarLp = new LinearLayout.LayoutParams(avatarSize, avatarSize);
        avatarLp.bottomMargin = compact ? tight : gap;
        binding.clipAvatarFrame.setLayoutParams(avatarLp);
        binding.clipLikeGroup.setLayoutParams(new LinearLayout.LayoutParams(wrap, wrap));
        LinearLayout.LayoutParams commentLp = new LinearLayout.LayoutParams(wrap, wrap);
        commentLp.bottomMargin = compact ? tight : gap;
        binding.clipCommentGroup.setLayoutParams(commentLp);
        binding.clipShareLabel.setVisibility(compact ? View.GONE : View.VISIBLE);
        binding.clipOriginalLabel.setVisibility(compact ? View.GONE : View.VISIBLE);
        binding.clipActions.setOrientation(LinearLayout.VERTICAL);
        binding.clipActions.setGravity(Gravity.CENTER_HORIZONTAL);
        styleOverlayAction(binding.clipShare, target, R.drawable.ic_short_video_share, R.color.nexa_short_video_glass);
        styleOverlayAction(binding.clipOriginal, target, R.drawable.ic_description, R.color.nexa_short_video_glass);
        LinearLayout.LayoutParams shareGroupLp = new LinearLayout.LayoutParams(wrap, wrap);
        shareGroupLp.bottomMargin = compact ? tight : gap;
        binding.clipShareGroup.setLayoutParams(shareGroupLp);
        binding.clipOriginalGroup.setLayoutParams(new LinearLayout.LayoutParams(wrap, wrap));
    }

    private void styleOverlayAction(MaterialButton action, int target, int icon, int tint) {
        action.setLayoutParams(new LinearLayout.LayoutParams(target, target));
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
        action.setStrokeColor(ColorStateList.valueOf(
                requireContext().getColor(R.color.nexa_short_video_action_stroke)));
        action.setStrokeWidth(getResources().getDimensionPixelSize(R.dimen.control_stroke_width));
        action.setRippleColor(ColorStateList.valueOf(
                requireContext().getColor(R.color.nexa_short_video_control_ripple)));
    }

    /** Non-overlay layouts show the engagement controls as a compact row under the video. */
    private void arrangeCompactRail() {
        int wrap = ViewGroup.LayoutParams.WRAP_CONTENT;
        int gap = getResources().getDimensionPixelSize(R.dimen.space_md);
        ViewParent parent = binding.clipRightRail.getParent();
        if (parent instanceof ViewGroup group) {
            group.removeView(binding.clipRightRail);
        }
        binding.clipRightRail.setOrientation(LinearLayout.HORIZONTAL);
        binding.clipRightRail.setGravity(Gravity.CENTER_VERTICAL);
        int avatarSize = getResources().getDimensionPixelSize(R.dimen.short_video_avatar_compact_size);
        LinearLayout.LayoutParams avatarLp = new LinearLayout.LayoutParams(avatarSize, avatarSize);
        avatarLp.setMarginEnd(gap);
        binding.clipAvatarFrame.setLayoutParams(avatarLp);
        LinearLayout.LayoutParams likeLp = new LinearLayout.LayoutParams(wrap, wrap);
        likeLp.setMarginEnd(gap);
        binding.clipLikeGroup.setLayoutParams(likeLp);
        binding.clipCommentGroup.setLayoutParams(new LinearLayout.LayoutParams(wrap, wrap));
        binding.clipShareLabel.setVisibility(View.GONE);
        binding.clipOriginalLabel.setVisibility(View.GONE);
        LinearLayout.LayoutParams railLp = new LinearLayout.LayoutParams(wrap, wrap);
        railLp.setMarginStart(getResources().getDimensionPixelSize(R.dimen.space_md));
        railLp.topMargin = getResources().getDimensionPixelSize(R.dimen.space_sm);
        railLp.bottomMargin = getResources().getDimensionPixelSize(R.dimen.space_xs);
        binding.clipChrome.addView(binding.clipRightRail, 0, railLp);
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
    private static void applyOverlayInsets(View host, View topOverlay, View bottomOverlay, View scrubber) {
        final int topBaseLeft = topOverlay.getPaddingLeft();
        final int topBaseTop = topOverlay.getPaddingTop();
        final int topBaseRight = topOverlay.getPaddingRight();
        final int topBaseBottom = topOverlay.getPaddingBottom();
        final int bottomBaseLeft = bottomOverlay.getPaddingLeft();
        final int bottomBaseTop = bottomOverlay.getPaddingTop();
        final int bottomBaseRight = bottomOverlay.getPaddingRight();
        final int bottomBaseBottom = bottomOverlay.getPaddingBottom();
        final int clearance = host.getResources().getDimensionPixelSize(R.dimen.short_video_scrubber_clearance);
        final int scrubberEdge = host.getResources().getDimensionPixelSize(R.dimen.space_xs);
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
                    bottomBaseBottom + safe.bottom + clearance);
            ViewGroup.LayoutParams raw = scrubber.getLayoutParams();
            if (raw instanceof FrameLayout.LayoutParams scrubberLp) {
                scrubberLp.leftMargin = safe.left + scrubberEdge;
                scrubberLp.rightMargin = safe.right + scrubberEdge;
                scrubberLp.bottomMargin = safe.bottom;
                scrubberLp.gravity = Gravity.BOTTOM;
                scrubber.setLayoutParams(scrubberLp);
            }
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(host);
    }

    private static void arrangeCompactRow(View view, int height) {
        ViewGroup.LayoutParams raw = view.getLayoutParams();
        if (raw instanceof LinearLayout.LayoutParams params) {
            params.height = height;
            params.weight = 0f;
            view.setLayoutParams(params);
        } else if (raw instanceof ViewGroup.MarginLayoutParams params) {
            // A landscape split wraps clipSide in a ScrollView (ScrollView.LayoutParams).
            params.height = height;
            view.setLayoutParams(params);
        } else if (raw != null) {
            raw.height = height;
            view.setLayoutParams(raw);
        }
    }

    private void stackClipActions() {
        int match = ViewGroup.LayoutParams.MATCH_PARENT;
        int wrap = ViewGroup.LayoutParams.WRAP_CONTENT;
        binding.clipActions.setOrientation(LinearLayout.VERTICAL);
        binding.clipShareGroup.setLayoutParams(new LinearLayout.LayoutParams(match, wrap));
        LinearLayout.LayoutParams originalGroupLp = new LinearLayout.LayoutParams(match, wrap);
        originalGroupLp.topMargin = getResources().getDimensionPixelSize(R.dimen.space_sm);
        binding.clipOriginalGroup.setLayoutParams(originalGroupLp);
        binding.clipShare.setLayoutParams(new LinearLayout.LayoutParams(match, wrap));
        binding.clipOriginal.setLayoutParams(new LinearLayout.LayoutParams(match, wrap));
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
        if (!canResumePlaybackInPlace()) {
            pausedAtElapsedMs = -1L;
            load();
            return;
        }
        final int epoch = feedEpoch.current();
        pausedAtElapsedMs = -1L;
        // Local token read only (no HTTP): a session cleared while backgrounded must route to the
        // sign-in state instead of resuming a stale clip.
        requests.add(tokenStore.readTokens().map(tokens -> true).defaultIfEmpty(false)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(hasSession -> {
                    if (binding == null || !isResumed() || !feedEpoch.isCurrent(epoch)) return;
                    if (hasSession && resumePlaybackInPlace()) return;
                    load();
                }, error -> {
                    if (binding != null && isResumed()) load();
                }));
    }

    /**
     * True when returning from background can continue the revealed clip on its pooled player:
     * visible clip, prepared active player, same feed/view epoch and a background stay within
     * {@link ShortVideoResumePolicy#RESUME_TTL_MS}. Otherwise onResume falls back to the
     * validated {@link #load()} path.
     */
    private boolean canResumePlaybackInPlace() {
        if (!signedIn || isHidden() || binding == null || pool == null || visible == null) return false;
        FeedRepository.Post post = visible;
        if (!post.id().equals(selected)) return false;
        String url = post.video() == null ? null : AppConfig.absoluteMediaUrl(post.video().url());
        if (url == null) return false;
        long backgroundedMs = pausedAtElapsedMs < 0L
                ? -1L : android.os.SystemClock.elapsedRealtime() - pausedAtElapsedMs;
        return ShortVideoResumePolicy.canResumeInPlace(
                true,
                pool.isActivePrepared(post.id(), url),
                pausedFeedEpoch == feedEpoch.current(),
                binding != null,
                backgroundedMs);
    }

    /** Resumes the paused active clip in place: no REST revalidation and no player rebuild. */
    private boolean resumePlaybackInPlace() {
        if (pool == null || binding == null || visible == null || !pool.resumeActive()) return false;
        revealClip(visible);
        scrubberHandler.removeCallbacks(scrubberTick);
        scrubberHandler.post(scrubberTick);
        renderPaging();
        return true;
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
        if (pool == null) return;
        if (hidden) {
            pool.pauseBackground();
            scrubberHandler.removeCallbacks(scrubberTick);
            cancelAvatarPrefetch();
        } else if (isResumed() && visible != null) {
            scrubberHandler.removeCallbacks(scrubberTick);
            scrubberHandler.post(scrubberTick);
        }
    }

    @Override public void onPause() {
        scrubberHandler.removeCallbacks(scrubberTick);
        cancelAvatarPrefetch();
        cancelSelectionValidation();
        requests.clear();
        confirmLastGeneration++;
        confirmingLastClip = false;
        loading = false;
        loadingShareChats = false;
        if (shareSheet != null) {
            shareSheet.dismissAllowingStateLoss();
            shareSheet = null;
        }
        // Keep the revealed clip, pooled players and rendered chrome: returning from background
        // resumes the prepared player in place instead of resetting the pool and revalidating the
        // clip over HTTP. Playback still stops here so audio never continues in background.
        pausedAtElapsedMs = android.os.SystemClock.elapsedRealtime();
        pausedFeedEpoch = feedEpoch.current();
        if (pool != null) pool.pauseBackground();
        super.onPause();
    }

    @Override public void onDestroyView() {
        dialogTracker.dismissAll();
        scrubberHandler.removeCallbacks(scrubberTick);
        scrubberHandler.removeCallbacks(avatarPrefetch);
        avatarPrefetchUrl = null;
        feedEpoch.next();
        confirmLastGeneration++;
        confirmingLastClip = false;
        cancelSelectionValidation();
        requests.clear();
        syncRequests.clear();
        if (binding != null && binding.clipPager != null) {
            if (clipPageChangeCallback != null) {
                binding.clipPager.unregisterOnPageChangeCallback(clipPageChangeCallback);
                clipPageChangeCallback = null;
            }
            binding.clipPager.setAdapter(null);
        }
        clipPageChangeCallback = null;
        pagerAdapter = null;
        if (pool != null) {
            pool.release();
            pool = null;
        }
        loadedPosts.clear();
        visible = null;
        renderedChrome = null;
        waitingForMedia = null;
        pausedAtElapsedMs = -1L;
        pausedFeedEpoch = -1;
        overlayRailColumn = null;
        immersiveMode = false;
        binding = null;
        super.onDestroyView();
    }

    @Override public void onSaveInstanceState(@NonNull Bundle state) {
        state.putString(ARG_POST_ID, selected);
        if (history != null) {
            state.putBoolean(ARG_MUTED, history.muted);
            state.putString(ARG_FEED_MODE, history.mode.wire());
            state.putBoolean(ARG_LAUNCH_RESOLVED, history.launchResolved);
        }
        super.onSaveInstanceState(state);
    }

    private void load() {
        loading = true;
        signedIn = false;
        clearClip(R.string.short_video_loading);
        final int epoch = feedEpoch.current();
        final FeedMode mode = history.mode;
        requests.add(tokenStore.readTokens().map(tokens -> true).defaultIfEmpty(false)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(hasSession -> {
                    if (!feedEpoch.isCurrent(epoch) || mode != history.mode || binding == null) return;
                    loading = false;
                    signedIn = hasSession;
                    if (!signedIn) {
                        requireSignIn();
                    } else if (selected != null) {
                        validateSelected();
                    } else if (history.canLoadMore) {
                        loadPage();
                    } else {
                        showExhausted();
                    }
                }, error -> {
                    if (!feedEpoch.isCurrent(epoch) || mode != history.mode || binding == null) return;
                    requestFailed(error);
                }));
    }

    /** Shows the exhausted feed state and, for an empty Following feed, a way back to For You. */
    private void showExhausted() {
        if (binding == null) return;
        clearClip(history.exhaustedStatus());
        if (ShortVideoFeedPolicy.showsFollowingEmptyAction(
                history.mode, history.hasLoadedPage(), !history.ids.isEmpty())) {
            showAction(R.string.short_video_empty_following_action,
                    () -> switchFeedMode(FeedMode.FOR_YOU));
        }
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
        final int epoch = feedEpoch.current();
        final FeedMode mode = history.mode;
        loading = true;
        String cursor = history.nextCursor;
        if (binding.clipStage.getVisibility() != View.VISIBLE) clearClip(R.string.short_video_loading);
        else showPagingStatus(R.string.short_video_loading);
        requests.add(repository.listShortVideos(PAGE_SIZE, cursor, ShortVideoFeedPolicy.followingOnly(mode))
                .subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                .subscribe(page -> {
                    if (!feedEpoch.isCurrent(epoch) || mode != history.mode || binding == null) return;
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
                    boolean appended = loadedPosts.size() > firstNew;
                    // A Following page can be empty while still carrying a cursor; skip a bounded
                    // number of those instead of flashing the empty state before the feed ends.
                    if (!appended && index < 0 && history.canLoadMore
                            && emptyPagesSkipped < ShortVideoFeedPolicy.MAX_EMPTY_PAGES) {
                        emptyPagesSkipped++;
                        loadPage();
                        return;
                    }
                    emptyPagesSkipped = 0;
                    if (appended) confirmedLastId = null;
                    rememberLoadedPosts();
                    if (!loadedPosts.isEmpty() && pagerAdapter != null) {
                        pagerAdapter.submitList(new ArrayList<>(loadedPosts));
                    }
                    boolean selectedNew = false;
                    if (appended && index < 0) {
                        index = firstNew;
                        selected = loadedPosts.get(index).id();
                        showClip(loadedPosts.get(index));
                        selectedNew = true;
                    } else if (!history.canLoadMore && selected != null) {
                        if (binding.clipStage.getVisibility() != View.VISIBLE) {
                            validateSelected();
                        } else if (visible != null && index >= loadedPosts.size() - 1) {
                            // Only validate/show the end status when the viewer is actually on the
                            // final clip; mid-list final pages must not flash "end of list".
                            if (!visible.id().equals(confirmedLastId)) confirmLastClip();
                            else showPagingStatus(R.string.short_video_end);
                        } else {
                            showPagingStatus(0);
                        }
                    } else if (binding.clipStage.getVisibility() != View.VISIBLE) {
                        showExhausted();
                    } else {
                        showPagingStatus(0);
                    }
                    // New pages may extend the preload window one clip further; refresh it.
                    if (!selectedNew && index >= 0) refreshPlaybackWindow();
                }, error -> {
                    if (!feedEpoch.isCurrent(epoch) || mode != history.mode || binding == null) return;
                    requestFailed(error, this::loadPage, true);
                }));
    }

    private void confirmLastClip() {
        FeedRepository.Post playing = visible;
        if (playing == null) return;
        final int epoch = feedEpoch.current();
        final FeedMode mode = history.mode;
        final String clipId = playing.id();
        final long generation = ++confirmLastGeneration;
        confirmingLastClip = true;
        loading = true;
        showPagingStatus(R.string.short_video_loading);
        requests.add(repository.getPost(clipId).subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(post -> {
                    if (!isCurrentConfirmLast(generation, epoch, mode, clipId)) return;
                    confirmingLastClip = false;
                    loading = false;
                    if (!ShortVideoLinks.eligible(post) || !clipId.equalsIgnoreCase(post.id())
                            || !playing.video().url().equals(post.video().url())) {
                        showUnavailableSelection();
                    } else if (visible != null) {
                        confirmedLastId = clipId;
                        revealClip(post);
                        showPagingStatus(R.string.short_video_end);
                    } else {
                        renderPaging();
                    }
                }, error -> {
                    if (!isCurrentConfirmLast(generation, epoch, mode, clipId)) return;
                    confirmingLastClip = false;
                    loading = false;
                    if (isSelectionUnavailable(error)) showUnavailableSelection();
                    else requestFailed(error, this::confirmLastClip, true);
                }));
    }

    private boolean isCurrentConfirmLast(
            long generation, int epoch, FeedMode mode, String clipId) {
        return generation == confirmLastGeneration
                && feedEpoch.isCurrent(epoch)
                && mode == history.mode
                && binding != null
                && clipId.equals(selected);
    }

    private void validateSelected() {
        String id = selected;
        if (id == null || loading || !signedIn) return;
        cancelSelectionValidation();
        long generation = selectionGeneration;
        final int epoch = feedEpoch.current();
        final FeedMode mode = history.mode;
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
                    if (!isCurrentSelection(generation, id) || !feedEpoch.isCurrent(epoch)
                            || mode != history.mode) return;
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
                    if (!isCurrentSelection(generation, id) || !feedEpoch.isCurrent(epoch)
                            || mode != history.mode) return;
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
        List<String> orderedIds = windowIds;
        Map<String, String> urls = windowUrls;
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
        List<String> orderedIds = windowIds;
        Map<String, String> urls = windowUrls;
        collectWindow(orderedIds, urls);
        List<String> keepIds = ShortsPlayerPoolPolicy.retentionIds(index, orderedIds);
        pool.onActiveChanged(post.id(), url, keepIds, urls);
    }

    private void collectWindow(List<String> orderedIds, Map<String, String> urls) {
        orderedIds.clear();
        urls.clear();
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
        for (FeedRepository.Reaction reaction : post.reactions()) {
            total += reaction.count();
        }
        boolean liked = FeedRules.hasReaction(post.reactions(), "❤️");
        binding.clipLikeButton.setSelected(liked);
        binding.clipLikeButton.setImageResource(liked ? R.drawable.ic_heart_filled : R.drawable.ic_heart_outline);
        binding.clipLikeButton.setImageTintList(ColorStateList.valueOf(requireContext().getColor(
                liked ? R.color.nexa_short_video_like : R.color.nexa_on_media_meta)));
        binding.clipLikeButton.setContentDescription(getString(
                liked ? R.string.short_video_unlike_cd : R.string.short_video_like_cd));
        binding.clipReactionCount.setVisibility(View.VISIBLE);
        binding.clipReactionCount.setText(ShortVideoFormat.compactCount(total));
        binding.clipReactionCount.setClickable(total > 0);
        binding.clipReactionCount.setFocusable(total > 0);
        binding.clipReactionCount.setContentDescription(total > 0
                ? getString(R.string.video_reactions_cd, total) : null);
        binding.clipCommentCount.setText(ShortVideoFormat.compactCount(post.commentCount()));
        binding.clipCommentCount.setContentDescription(getResources().getQuantityString(
                R.plurals.feed_comment_count, post.commentCount(), post.commentCount()));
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
            if (overlayRailColumn != null) {
                overlayRailColumn.setVisibility(empty ? View.GONE : View.VISIBLE);
            }
            binding.clipChrome.setGravity(empty ? Gravity.CENTER_HORIZONTAL : Gravity.NO_GRAVITY);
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
        boolean showHint = hint != 0 && (!immersiveMode
                || (visible == null && binding.clipStage.getVisibility() == View.VISIBLE));
        if (showHint != pagingHintVisible) {
            pagingHintVisible = showHint;
            binding.clipSwipeHint.setVisibility(showHint ? View.VISIBLE : View.GONE);
        }
    }

    @StringRes
    public static int swipeHint(boolean stageVisible, boolean previous, boolean next) {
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
            if (failure.isRateLimited()) {
                if (paging && binding.clipStage.getVisibility() == View.VISIBLE) {
                    showPagingStatus(R.string.short_video_rate_limited);
                    if (binding.clipPlaybackError.getVisibility() == View.VISIBLE) return;
                } else {
                    clearClip(R.string.short_video_rate_limited);
                }
                showAction(R.string.action_retry, retry);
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
        ShareToChatBottomSheet sheet = ShareToChatBottomSheet.newInstance(link, chats);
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
        public final List<String> ids = new ArrayList<>();
        /** Loaded posts retained with {@link #ids} so rotation restores the pager. */
        public final List<FeedRepository.Post> posts = new ArrayList<>();
        public String nextCursor;
        public boolean canLoadMore = true;
        public boolean muted = true;
        public FeedMode mode = FeedMode.FOR_YOU;
        /** One-shot deep-link launch marker; retained across view re-creation and tab switches. */
        public boolean launchResolved;
        private boolean loadedPage;

        public void recordPage(@Nullable String cursor, @Nullable String returnedCursor) {
            nextCursor = returnedCursor;
            canLoadMore = nextCursor != null && !nextCursor.equals(cursor);
            loadedPage = true;
        }

        public void rejectInvalidLink() {
            canLoadMore = false;
            loadedPage = false;
        }

        /** Clears every cursor, clip and page marker when the viewer switches feed tabs. */
        public void resetForMode(@NonNull FeedMode next) {
            ids.clear();
            posts.clear();
            nextCursor = null;
            canLoadMore = true;
            loadedPage = false;
            mode = next;
        }

        public boolean hasLoadedPage() {
            return loadedPage;
        }

        public boolean isEmptyFeed() {
            return loadedPage && ids.isEmpty();
        }

        @StringRes
        public int emptyStatus() {
            return ShortVideoFeedPolicy.emptyMessage(mode);
        }

        @StringRes
        public int exhaustedStatus() {
            return loadedPage && ids.isEmpty() ? emptyStatus() : R.string.short_video_unavailable;
        }
    }
}
