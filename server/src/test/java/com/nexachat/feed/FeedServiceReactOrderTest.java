package com.nexachat.feed;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.streak.StreakService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** B2-T5: Reaction rate limit rejects before any Postgres INSERT/DELETE or advisory lock runs. */
class FeedServiceReactOrderTest {

    private static final Instant NOW = Instant.parse("2026-12-09T12:00:00Z");

    private final FeedStore store = mock(FeedStore.class);
    private final FeedRateLimits rateLimits = mock(FeedRateLimits.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<StreakService> streakService = mock(ObjectProvider.class);
    private final FeedService service = new FeedService(store, rateLimits, streakService,
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void rateLimitedReactExecutesZeroInsertOrDeleteWrites() {
        UUID userId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        when(store.findVisiblePost(userId, postId)).thenReturn(Optional.of(new FeedStore.PostRow(
                postId, UUID.randomUUID(), "Author", null, "body",
                null, null, null, null, null, null, 0, NOW.minusSeconds(10), null)));
        doThrow(ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many reactions", Map.of("retryAfterSeconds", 5)))
                .when(rateLimits).consume(anyString(), any(Long.class), any(), anyString());

        assertThatThrownBy(() -> service.react(userId, postId, "👍", true))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED));

        assertThatThrownBy(() -> service.react(userId, postId, "👍", false))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED));

        verify(store, never()).addReaction(any(), any(), anyString(), anyInt());
        verify(store, never()).removeReaction(any(), any(), anyString());
    }

    @Test
    void readOnlyCapRejectionDoesNotBurnReactionQuota() {
        UUID userId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        when(store.findVisiblePost(userId, postId)).thenReturn(Optional.of(new FeedStore.PostRow(
                postId, UUID.randomUUID(), "Author", null, "body",
                null, null, null, null, null, null, 0, NOW.minusSeconds(10), null)));
        when(store.hasReaction(postId, userId, "🤯")).thenReturn(false);
        when(store.countReactionsByUser(postId, userId)).thenReturn(FeedService.MAX_DISTINCT_REACTIONS_PER_USER);

        assertThatThrownBy(() -> service.react(userId, postId, "🤯", true))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED));

        verify(rateLimits, never()).consume(anyString(), any(Long.class), any(), anyString());
        verify(store, never()).addReaction(any(), any(), anyString(), anyInt());
    }
}
