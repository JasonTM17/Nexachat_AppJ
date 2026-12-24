package com.nexachat.feature.feed.model;

import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import com.nexachat.R;
/**
 * Pure mapping from a post's wire {@code audience} value to its header badge. Public posts
 * (and legacy payloads without the field) show nothing; only restricted posts are labelled.
 */
public final class FeedAudienceRules {

    public static final String EVERYONE = "EVERYONE";
    public static final String FRIENDS = "FRIENDS";
    public static final String ONLY_ME = "ONLY_ME";

    private FeedAudienceRules() { }

    /** True only for the two audiences narrower than the public default. */
    public static boolean isRestricted(@Nullable String audience) {
        return FRIENDS.equals(audience) || ONLY_ME.equals(audience);
    }

    /** Label resource for the post header, or 0 when the badge must stay hidden. */
    @StringRes
    public static int labelRes(@Nullable String audience) {
        if (FRIENDS.equals(audience)) {
            return R.string.feed_audience_friends;
        }
        if (ONLY_ME.equals(audience)) {
            return R.string.feed_audience_only_me;
        }
        return 0;
    }
}
