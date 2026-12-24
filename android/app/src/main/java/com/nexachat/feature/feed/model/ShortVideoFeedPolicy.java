package com.nexachat.feature.feed.model;

import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import com.nexachat.R;
/**
 * Pure mode, deep-link and presentation decisions for the Shorts For You / Following feed.
 *
 * <p>For You is the default feed (all short videos). Following restricts the same
 * {@code GET /api/v1/feed/posts?media=SHORT_VIDEO} endpoint with {@code following=true} and keeps
 * that flag on every subsequent page. Deep-link arguments only resolve against For You; once a
 * viewer switches modes the previous feed's clips, cursor and in-flight responses are discarded.
 */
public final class ShortVideoFeedPolicy {

    /** The two top feed tabs in visual order: Following (left) then For You (right). */
    public static final int TAB_FOLLOWING = 0;
    public static final int TAB_FOR_YOU = 1;
    public static final int TAB_COUNT = 2;

    /** Empty Following pages that still carry a cursor are skipped, bounded like the web feed. */
    public static final int MAX_EMPTY_PAGES = 5;

    public enum FeedMode {
        FOR_YOU(false, "FOR_YOU"),
        FOLLOWING(true, "FOLLOWING");

        private final boolean followingOnly;
        private final String wire;

        FeedMode(boolean followingOnly, String wire) {
            this.followingOnly = followingOnly;
            this.wire = wire;
        }

        public boolean followingOnly() {
            return followingOnly;
        }

        public String wire() {
            return wire;
        }

        /** Parses a saved mode; unknown or blank values return {@code null}. */
        @Nullable
        public static FeedMode fromWire(@Nullable String value) {
            if (value == null) return null;
            String trimmed = value.trim();
            for (FeedMode mode : values()) {
                if (mode.wire.equalsIgnoreCase(trimmed)) return mode;
            }
            return null;
        }
    }

    private ShortVideoFeedPolicy() { }

    /**
     * Resolves the mode for a view creation pass.
     *
     * <ul>
     *   <li>A fresh deep-link open ({@link #isFreshLaunch} plus a deep-link argument) always
     *       starts in For You so the shared clip resolves in the public feed.</li>
     *   <li>A restored state bundle (rotation or process death) wins over the retained
     *       ViewModel so Following survives configuration changes.</li>
     *   <li>Otherwise the retained ViewModel mode, or For You, is used.</li>
     * </ul>
     */
    @NonNull
    public static FeedMode resolveLaunchMode(
            boolean freshOpen,
            boolean hasDeepLink,
            @Nullable String savedMode,
            @Nullable FeedMode retainedMode) {
        if (freshOpen && hasDeepLink) return FeedMode.FOR_YOU;
        FeedMode saved = FeedMode.fromWire(savedMode);
        if (saved != null) return saved;
        return retainedMode == null ? FeedMode.FOR_YOU : retainedMode;
    }

    /**
     * True only for the first view creation of a brand-new launch. Rotation and process-death
     * restores carry saved view state; back-stack view re-creation reuses a retained ViewModel
     * whose launch was already resolved. Neither is a fresh deep-link launch.
     */
    public static boolean isFreshLaunch(boolean hasSavedState, boolean launchResolved) {
        return !hasSavedState && !launchResolved;
    }

    /**
     * The toolbar up affordance belongs only to the view created by a fresh launch, never to a
     * restored/recreated view that merely restored a selected clip id.
     */
    public static boolean openedViaDeepLink(boolean freshLaunch, @Nullable String initialSelection) {
        return freshLaunch && initialSelection != null && !initialSelection.isBlank();
    }

    /** Deep-link arguments only ever resolve against the For You (all clips) feed. */
    public static boolean resolvesDeepLink(@Nullable String deepLinkPostId, @NonNull FeedMode mode) {
        return mode == FeedMode.FOR_YOU && deepLinkPostId != null && !deepLinkPostId.isBlank();
    }

    public static int tabIndex(@NonNull FeedMode mode) {
        return mode == FeedMode.FOLLOWING ? TAB_FOLLOWING : TAB_FOR_YOU;
    }

    @NonNull
    public static FeedMode modeForTab(int tabIndex) {
        return tabIndex == TAB_FOLLOWING ? FeedMode.FOLLOWING : FeedMode.FOR_YOU;
    }

    public static boolean followingOnly(@NonNull FeedMode mode) {
        return mode.followingOnly();
    }

    @StringRes
    public static int emptyMessage(@NonNull FeedMode mode) {
        return mode == FeedMode.FOLLOWING
                ? R.string.short_video_empty_following
                : R.string.short_video_empty;
    }

    /**
     * Following with a successful empty page offers a one-tap way back to For You in addition
     * to the always-visible top tabs.
     */
    public static boolean showsFollowingEmptyAction(
            @NonNull FeedMode mode, boolean loadedPage, boolean hasClips) {
        return mode == FeedMode.FOLLOWING && loadedPage && !hasClips;
    }

    /**
     * Moves focus one tab left ({@code direction < 0}) or right ({@code direction > 0}).
     * Returns {@code -1} at the ends so the platform focus search can move on to the
     * neighbouring controls (or stay put) instead of trapping focus in a wrap-around loop.
     */
    public static int moveTab(int currentTab, int direction) {
        if (direction == 0) return -1;
        int next = currentTab + (direction < 0 ? -1 : 1);
        return next >= 0 && next < TAB_COUNT ? next : -1;
    }

    /**
     * Applies tab selection to the two tab views. Selected tabs expose {@link View#setSelected}
     * so accessibility services announce the active tab and the state-list drawables update.
     */
    public static void applyTabSelection(
            @NonNull View followingTab, @NonNull View forYouTab, @NonNull FeedMode mode) {
        followingTab.setSelected(mode == FeedMode.FOLLOWING);
        forYouTab.setSelected(mode == FeedMode.FOR_YOU);
    }

    /**
     * Monotonic token for feed page/detail requests. Switching modes advances the epoch so any
     * response that raced past subscription disposal is ignored before touching feed state.
     */
    public static final class Epoch {
        private int current;

        /** Token to capture when a request starts. */
        public int current() {
            return current;
        }

        /** Invalidates every earlier token; called when the feed is reset. */
        public int next() {
            return ++current;
        }

        public boolean isCurrent(int token) {
            return token == current;
        }
    }
}
