package com.nexachat.feed.service;

import com.nexachat.activity.dto.ActivityModels;
import com.nexachat.activity.service.ActivityService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.feed.dto.FollowListResponse;
import com.nexachat.feed.dto.FollowStatusResponse;
import com.nexachat.user.event.UserBlockChangedEvent;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.feed.support.FeedRateLimits;
import com.nexachat.feed.support.FollowStore;
public class FollowServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-17T05:00:00Z");

    private final FollowStore store = mock(FollowStore.class);
    private final FeedRateLimits rateLimits = mock(FeedRateLimits.class);
    private final ActivityService activityService = mock(ActivityService.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<ActivityService> activityProvider = mock(ObjectProvider.class);
    private final FollowService service;

    public FollowServiceTest() {
        when(activityProvider.getIfAvailable()).thenReturn(activityService);
        when(store.lockActivePair(any(), any())).thenReturn(true);
        lenient().when(rateLimits.tryConsume(anyString(), any(Long.class), any())).thenReturn(true);
        this.service = new FollowService(store, rateLimits, activityProvider, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    public void followRejectsSelfAndHiddenTarget() {
        UUID userId = UUID.randomUUID();
        assertThatThrownBy(() -> service.follow(userId, userId))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED));

        UUID hiddenId = UUID.randomUUID();
        when(store.isVisibleUser(userId, hiddenId)).thenReturn(false);
        assertThatThrownBy(() -> service.follow(userId, hiddenId))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND));
        verify(rateLimits, never()).consume(any(), any(Long.class), any(), any());
    }

    @Test
    public void followAndUnfollowAreIdempotentAndOnlyNotifyOncePerNewFollow() {
        UUID viewerId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        when(store.isVisibleUser(viewerId, targetId)).thenReturn(true);
        when(store.insertFollow(viewerId, targetId, NOW)).thenReturn(1, 0);
        when(store.countsFor(viewerId, targetId)).thenReturn(
                new FollowStore.Counts(1L, 0L, true),
                new FollowStore.Counts(1L, 0L, true),
                new FollowStore.Counts(0L, 0L, false),
                new FollowStore.Counts(1L, 0L, true));

        FollowStatusResponse first = service.follow(viewerId, targetId);
        assertThat(first.following()).isTrue();
        assertThat(first.followerCount()).isEqualTo(1L);
        verify(activityService).record(targetId, viewerId, ActivityModels.ActivityKind.USER_FOLLOWED,
                viewerId, null, null);

        FollowStatusResponse second = service.follow(viewerId, targetId);
        assertThat(second.following()).isTrue();
        verify(activityService, org.mockito.Mockito.times(1))
                .record(any(), any(), any(), any(), any(), any());

        when(store.deleteFollow(viewerId, targetId)).thenReturn(1);
        FollowStatusResponse unfollowed = service.unfollow(viewerId, targetId);
        assertThat(unfollowed.following()).isFalse();
        assertThat(unfollowed.followerCount()).isZero();
        verify(activityService).removeFollow(targetId, viewerId);

        // Rapid follow -> unfollow -> follow: the edge returns, but the
        // per-pair cooldown suppresses another notification/FCM (M-08).
        when(rateLimits.tryConsume(eq("feed:follow:notify:" + viewerId + ":" + targetId),
                eq(1L), any())).thenReturn(false);
        when(store.insertFollow(viewerId, targetId, NOW)).thenReturn(1);
        assertThat(service.follow(viewerId, targetId).following()).isTrue();
        verify(activityService, org.mockito.Mockito.times(1))
                .record(any(), any(), any(), any(), any(), any());
    }

    @Test
    public void blockEventClearsFollowsInBothDirectionsAndConnectionsPaginate() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        service.onBlock(new UserBlockChangedEvent(a, b, true));
        verify(store).deleteEitherDirection(a, b);
        verify(activityService).removeFollow(a, b);
        verify(activityService).removeFollow(b, a);

        UUID target = UUID.randomUUID();
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        when(store.isVisibleUser(a, target)).thenReturn(true);
        when(store.listConnections(eq(a), eq(target), eq(true), isNull(), eq(2)))
                .thenReturn(List.of(
                        new FollowStore.ConnectionRow(p1, "One", null, "Bio 1", true, NOW),
                        new FollowStore.ConnectionRow(p2, "Two", null, null, false, NOW.minusSeconds(5))));

        FollowListResponse page = service.followers(a, target, 1, null);
        assertThat(page.items()).hasSize(1);
        assertThat(page.items().getFirst().userId()).isEqualTo(p1);
        assertThat(page.items().getFirst().following()).isTrue();
        assertThat(page.nextCursor()).isNotBlank();
        verify(store).listConnections(a, target, true, null, 2);
        verify(store, never()).listConnections(any(), any(), eq(false), any(), anyInt());
    }
}
