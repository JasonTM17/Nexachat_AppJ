package com.nexachat.feature.feed.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.IOException;
import org.junit.Test;
import com.nexachat.feature.feed.repository.FeedRepository;
public final class FeedFriendRulesTest {

    @Test public void parsesEveryServerFriendshipStatusAndLeavesUnknownAlone() {
        assertEquals(FeedRepository.Friendship.NONE,
                FeedFriendRules.friendshipFromWire("NONE"));
        assertEquals(FeedRepository.Friendship.OUTGOING_PENDING,
                FeedFriendRules.friendshipFromWire("OUTGOING_PENDING"));
        assertEquals(FeedRepository.Friendship.INCOMING_PENDING,
                FeedFriendRules.friendshipFromWire("INCOMING_PENDING"));
        assertEquals(FeedRepository.Friendship.FRIENDS,
                FeedFriendRules.friendshipFromWire("FRIENDS"));
        assertEquals(FeedRepository.Friendship.SELF,
                FeedFriendRules.friendshipFromWire("SELF"));
        assertEquals(FeedRepository.Friendship.OUTGOING_PENDING,
                FeedFriendRules.friendshipFromWire(" outgoing_pending "));
        assertEquals(FeedRepository.Friendship.UNKNOWN, FeedFriendRules.friendshipFromWire(null));
        assertEquals(FeedRepository.Friendship.UNKNOWN, FeedFriendRules.friendshipFromWire(""));
        assertEquals(FeedRepository.Friendship.UNKNOWN, FeedFriendRules.friendshipFromWire("BLOCKED"));
    }

    @Test public void mapsEachRelationshipToTheHonestButtonState() {
        assertEquals(FeedFriendRules.ButtonState.HIDDEN,
                FeedFriendRules.buttonFor(FeedRepository.Friendship.SELF));
        assertEquals(FeedFriendRules.ButtonState.FRIENDS,
                FeedFriendRules.buttonFor(FeedRepository.Friendship.FRIENDS));
        assertEquals(FeedFriendRules.ButtonState.REQUEST_SENT,
                FeedFriendRules.buttonFor(FeedRepository.Friendship.OUTGOING_PENDING));
        assertEquals(FeedFriendRules.ButtonState.RESPOND_IN_ACTIVITY,
                FeedFriendRules.buttonFor(FeedRepository.Friendship.INCOMING_PENDING));
        assertEquals(FeedFriendRules.ButtonState.ADD,
                FeedFriendRules.buttonFor(FeedRepository.Friendship.NONE));
        assertEquals(FeedFriendRules.ButtonState.ADD,
                FeedFriendRules.buttonFor(FeedRepository.Friendship.UNKNOWN));
        assertEquals(FeedFriendRules.ButtonState.ADD, FeedFriendRules.buttonFor(null));
    }

    @Test public void onlyTheAddStateMaySendARequest() {
        assertTrue(FeedFriendRules.canRequest(FeedRepository.Friendship.NONE));
        assertFalse(FeedFriendRules.canRequest(FeedRepository.Friendship.OUTGOING_PENDING));
        assertFalse(FeedFriendRules.canRequest(FeedRepository.Friendship.INCOMING_PENDING));
        assertFalse(FeedFriendRules.canRequest(FeedRepository.Friendship.FRIENDS));
        assertFalse(FeedFriendRules.canRequest(FeedRepository.Friendship.SELF));
    }

    @Test public void bucketsFailureCodesFromTheFriendRequestContract() {
        assertEquals(FeedFriendRules.Failure.RATE_LIMITED,
                FeedFriendRules.failureFor(new FeedApiException(429, "RATE_LIMITED")));
        assertEquals(FeedFriendRules.Failure.RATE_LIMITED,
                FeedFriendRules.failureFor(new FeedApiException(429, null)));
        assertEquals(FeedFriendRules.Failure.UNAVAILABLE,
                FeedFriendRules.failureFor(new FeedApiException(404, "USER_NOT_FOUND")));
        assertEquals(FeedFriendRules.Failure.UNAVAILABLE,
                FeedFriendRules.failureFor(new FeedApiException(400, "VALIDATION_FAILED")));
        assertEquals(FeedFriendRules.Failure.GENERIC,
                FeedFriendRules.failureFor(new FeedApiException(500, "INTERNAL_ERROR")));
        assertEquals(FeedFriendRules.Failure.GENERIC,
                FeedFriendRules.failureFor(new FeedApiException(409, "ALREADY_CONTACT")));
        assertEquals(FeedFriendRules.Failure.GENERIC,
                FeedFriendRules.failureFor(new IOException("offline")));
        assertEquals(FeedFriendRules.Failure.GENERIC, FeedFriendRules.failureFor(null));
    }
}
