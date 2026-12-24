package com.nexachat.feed.service;

import com.nexachat.activity.dto.ActivityModels;
import com.nexachat.activity.service.ActivityService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.feed.dto.FollowListResponse;
import com.nexachat.feed.dto.FollowStatusResponse;
import com.nexachat.user.event.UserBlockChangedEvent;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import com.nexachat.feed.support.FeedCursor;
import com.nexachat.feed.support.FeedRateLimits;
import com.nexachat.feed.support.FollowStore;
/** Directional author follow/unfollow use cases and block cleanup. */
@Service
public class FollowService {

    public static final int FOLLOWS_PER_MINUTE = 60;
    /** Minimum gap between USER_FOLLOWED notifications for one pair (M-08). */
    public static final Duration FOLLOW_NOTIFY_COOLDOWN = Duration.ofMinutes(10);
    public static final int DEFAULT_LIST_LIMIT = 20;
    public static final int MAX_LIST_LIMIT = 50;

    private final FollowStore store;
    private final FeedRateLimits rateLimits;
    private final ObjectProvider<ActivityService> activityService;
    private final Clock clock;

    public FollowService(FollowStore store, FeedRateLimits rateLimits, Clock clock) {
        this(store, rateLimits, null, clock);
    }

    @Autowired
    public FollowService(FollowStore store,
                         FeedRateLimits rateLimits,
                         ObjectProvider<ActivityService> activityService,
                         Clock clock) {
        this.store = store;
        this.rateLimits = rateLimits;
        this.activityService = activityService;
        this.clock = clock;
    }

    @Transactional
    public FollowStatusResponse follow(UUID viewerId, UUID targetId) {
        return setFollowState(viewerId, targetId, true);
    }

    @Transactional
    public FollowStatusResponse unfollow(UUID viewerId, UUID targetId) {
        return setFollowState(viewerId, targetId, false);
    }

    @Transactional(readOnly = true)
    public FollowListResponse followers(UUID viewerId, UUID targetId, Integer limit, String cursorToken) {
        return listConnections(viewerId, targetId, true, limit, cursorToken);
    }

    @Transactional(readOnly = true)
    public FollowListResponse following(UUID viewerId, UUID targetId, Integer limit, String cursorToken) {
        return listConnections(viewerId, targetId, false, limit, cursorToken);
    }

    @EventListener
    public void onBlock(UserBlockChangedEvent event) {
        if (event != null && event.blocked()) {
            store.deleteEitherDirection(event.blockerId(), event.blockedId());
            ActivityService activity = activityService == null ? null : activityService.getIfAvailable();
            if (activity != null) {
                activity.removeFollow(event.blockerId(), event.blockedId());
                activity.removeFollow(event.blockedId(), event.blockerId());
            }
        }
    }

    private FollowStatusResponse setFollowState(UUID viewerId, UUID targetId, boolean follow) {
        if (viewerId.equals(targetId)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Cannot follow yourself");
        }
        if (!store.lockActivePair(viewerId, targetId)) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        requireVisibleUser(viewerId, targetId);
        rateLimits.consume("feed:follow:minute:" + viewerId, FOLLOWS_PER_MINUTE,
                Duration.ofMinutes(1), "Too many follow changes");
        ActivityService activity = activityService == null ? null : activityService.getIfAvailable();
        if (follow) {
            int inserted = store.insertFollow(viewerId, targetId, clock.instant());
            // A follow -> unfollow -> follow cycle deletes/recreates the row, so
            // the DB row cannot carry the cooldown; gate the side effect here.
            if (inserted == 1 && activity != null
                    && rateLimits.tryConsume("feed:follow:notify:" + viewerId + ":" + targetId,
                            1, FOLLOW_NOTIFY_COOLDOWN)) {
                activity.record(targetId, viewerId, ActivityModels.ActivityKind.USER_FOLLOWED,
                        viewerId, null, null);
            }
        } else {
            int deleted = store.deleteFollow(viewerId, targetId);
            if (deleted > 0 && activity != null) {
                activity.removeFollow(targetId, viewerId);
            }
        }
        FollowStore.Counts counts = store.countsFor(viewerId, targetId);
        return new FollowStatusResponse(counts.following(), counts.followerCount(), counts.followingCount());
    }

    private FollowListResponse listConnections(UUID viewerId, UUID targetId, boolean followers,
                                               Integer limit, String cursorToken) {
        requireVisibleUser(viewerId, targetId);
        int pageSize = normalizeLimit(limit);
        FeedCursor.Position cursor = cursorToken == null || cursorToken.isBlank()
                ? null : FeedCursor.decode(cursorToken);
        List<FollowStore.ConnectionRow> rows =
                store.listConnections(viewerId, targetId, followers, cursor, pageSize + 1);
        boolean hasMore = rows.size() > pageSize;
        List<FollowStore.ConnectionRow> page = hasMore ? rows.subList(0, pageSize) : rows;
        String nextCursor = hasMore && !page.isEmpty()
                ? FeedCursor.encode(new FeedCursor.Position(
                        page.get(page.size() - 1).followedAt(),
                        page.get(page.size() - 1).userId()))
                : null;
        List<FollowListResponse.Person> items = page.stream()
                .map(row -> new FollowListResponse.Person(
                        row.userId(), row.displayName(), row.avatarUrl(), row.bio(), row.following()))
                .toList();
        return new FollowListResponse(items, nextCursor);
    }

    private void requireVisibleUser(UUID viewerId, UUID targetId) {
        if (!store.isVisibleUser(viewerId, targetId)) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
    }

    private static int normalizeLimit(Integer raw) {
        if (raw == null) {
            return DEFAULT_LIST_LIMIT;
        }
        return Math.max(1, Math.min(raw, MAX_LIST_LIMIT));
    }
}
