package com.nexachat.feature.feed.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.R;
import java.util.List;
import org.junit.Test;
import com.nexachat.feature.feed.repository.FeedRepository;
public final class FeedAudienceRulesTest {

    @Test public void restrictedAudiencesMapToTheirBadgeLabels() {
        assertEquals(R.string.feed_audience_friends, FeedAudienceRules.labelRes("FRIENDS"));
        assertEquals(R.string.feed_audience_only_me, FeedAudienceRules.labelRes("ONLY_ME"));
    }

    @Test public void publicLegacyAndUnknownAudiencesShowNoBadge() {
        assertEquals(0, FeedAudienceRules.labelRes("EVERYONE"));
        assertEquals(0, FeedAudienceRules.labelRes(null));
        assertEquals(0, FeedAudienceRules.labelRes(""));
        assertEquals(0, FeedAudienceRules.labelRes("friends"));
        assertEquals(0, FeedAudienceRules.labelRes("CLOSE_FRIENDS"));
    }

    @Test public void onlyFriendsAndOnlyMeCountAsRestricted() {
        assertTrue(FeedAudienceRules.isRestricted("FRIENDS"));
        assertTrue(FeedAudienceRules.isRestricted("ONLY_ME"));
        assertFalse(FeedAudienceRules.isRestricted("EVERYONE"));
        assertFalse(FeedAudienceRules.isRestricted(null));
        assertFalse(FeedAudienceRules.isRestricted("unknown"));
    }

    @Test public void postCopiesPreserveTheAudience() {
        FeedRepository.Post post = new FeedRepository.Post(
                "post-1",
                new FeedRepository.Author("author-1", "An", null),
                "hello",
                null,
                null,
                null,
                "2026-02-25T05:33:20Z",
                null,
                0,
                List.of(),
                true,
                "FRIENDS");

        assertEquals("FRIENDS", post.audience());
        assertEquals("FRIENDS", post.withReactions(List.of()).audience());
        assertEquals("FRIENDS", post.withCommentCount(3).audience());
    }
}
