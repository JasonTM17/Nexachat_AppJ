package com.nexachat.feed;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.streak.service.StreakService;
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.feed.service.FeedService;
import com.nexachat.feed.support.FeedRateLimits;
import com.nexachat.feed.support.FeedStore;
/** B2-T5: Reaction rate limit rejects before any Postgres INSERT/DELETE or advisory lock runs. */
public class FeedServiceReactOrderTest {

    private static final Instant NOW = Instant.parse("2026-12-09T12:00:00Z");

    private final FeedStore store = mock(FeedStore.class);
    private final FeedRateLimits rateLimits = mock(FeedRateLimits.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<StreakService> streakService = mock(ObjectProvider.class);
    private final FeedService service = new FeedService(store, rateLimits, streakService,
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    public void rateLimitedReactExecutesZeroInsertOrDeleteWrites() {
        UUID userId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        when(store.findVisiblePost(userId, postId)).thenReturn(Optional.of(new FeedStore.PostRow(
                postId, UUID.randomUUID(), "Author", null, "body",
                null, null, null, null, null, null, 0, NOW.minusSeconds(10), null, "EVERYONE")));
        doThrow(ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many reactions", Map.of("retryAfterSeconds", 5)))
                .when(rateLimits).consume(anyString(), any(Long.class), any(), anyString());

        assertThatThrownBy(() -> service.react(userId, postId, "👍", true))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED));

        assertThatThrownBy(() -> service.react(userId, postId, "👍", false))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED));

        verify(store, never()).setReaction(any(), any(), anyString());
        verify(store, never()).removeReaction(any(), any(), anyString());
    }
}
