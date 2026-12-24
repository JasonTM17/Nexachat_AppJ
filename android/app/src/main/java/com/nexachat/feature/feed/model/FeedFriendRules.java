package com.nexachat.feature.feed.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Locale;
import com.nexachat.feature.feed.repository.FeedRepository;
/** Pure friendship and friend-request rules for the author profile sheet; no Android types. */
public final class FeedFriendRules {

    /** What the Add Friend button should show for the current relationship. */
    public enum ButtonState { HIDDEN, ADD, REQUEST_SENT, RESPOND_IN_ACTIVITY, FRIENDS }

    /** Localized feedback buckets for a failed friend request. */
    public enum Failure { RATE_LIMITED, UNAVAILABLE, GENERIC }

    private FeedFriendRules() { }

    /** Parses the server's {@code friendshipStatus}; missing or unknown values stay UNKNOWN. */
    @NonNull
    public static FeedRepository.Friendship friendshipFromWire(@Nullable String raw) {
        if (raw == null) {
            return FeedRepository.Friendship.UNKNOWN;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "NONE" -> FeedRepository.Friendship.NONE;
            case "OUTGOING_PENDING" -> FeedRepository.Friendship.OUTGOING_PENDING;
            case "INCOMING_PENDING" -> FeedRepository.Friendship.INCOMING_PENDING;
            case "FRIENDS" -> FeedRepository.Friendship.FRIENDS;
            case "SELF" -> FeedRepository.Friendship.SELF;
            default -> FeedRepository.Friendship.UNKNOWN;
        };
    }

    /** Maps a relationship to the button state; UNKNOWN keeps the legacy actionable Add state. */
    @NonNull
    public static ButtonState buttonFor(@Nullable FeedRepository.Friendship friendship) {
        if (friendship == null) {
            return ButtonState.ADD;
        }
        return switch (friendship) {
            case SELF -> ButtonState.HIDDEN;
            case FRIENDS -> ButtonState.FRIENDS;
            case OUTGOING_PENDING -> ButtonState.REQUEST_SENT;
            case INCOMING_PENDING -> ButtonState.RESPOND_IN_ACTIVITY;
            case NONE, UNKNOWN -> ButtonState.ADD;
        };
    }

    /** Only the plain Add state may send a request; pending and friends states never resend. */
    public static boolean canRequest(@Nullable FeedRepository.Friendship friendship) {
        return buttonFor(friendship) == ButtonState.ADD;
    }

    /** Buckets a failed request using the friend-route error codes from the API contract. */
    @NonNull
    public static Failure failureFor(@Nullable Throwable error) {
        if (error instanceof FeedApiException api) {
            if (api.isRateLimited()) {
                return Failure.RATE_LIMITED;
            }
            String code = api.getCode();
            if (api.getStatus() == 404 || "USER_NOT_FOUND".equals(code)
                    || api.getStatus() == 400 || "VALIDATION_FAILED".equals(code)) {
                return Failure.UNAVAILABLE;
            }
        }
        return Failure.GENERIC;
    }
}
