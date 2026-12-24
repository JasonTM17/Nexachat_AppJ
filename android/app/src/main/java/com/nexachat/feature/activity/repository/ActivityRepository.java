package com.nexachat.feature.activity.repository;

import androidx.annotation.Nullable;
import com.nexachat.core.network.client.ApiResult;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import java.util.ArrayList;
import java.util.List;
import javax.inject.Inject;
import com.nexachat.feature.activity.api.ActivityApi;
import com.nexachat.feature.activity.dto.ActivityDto;
import com.nexachat.feature.activity.model.ActivityRow;
/** Owns the wire contract, including the distinct all-read and single-id requests. */
public final class ActivityRepository {
    private static final int PAGE_SIZE = 30;
    private final ActivityApi api;

    @Inject
    public ActivityRepository(ActivityApi api) {
        this.api = api;
    }

    public record Page(List<ActivityRow> rows, @Nullable String nextCursor, long unreadCount) {
        public Page {
            rows = List.copyOf(rows);
        }
    }

    public static ActivityRow map(ActivityDto.ActivityItem item) {
        return new ActivityRow(item.id, item.kind, item.actorId, item.actorName, item.actorAvatarUrl,
                item.targetId, item.secondaryId, item.snippet, item.read, item.createdAt);
    }

    public Single<Page> page(@Nullable String cursor) {
        return Single.defer(() -> ApiResult.safeApiCall(api.list(PAGE_SIZE, cursor))).map(result -> {
            if (!(result instanceof ApiResult.Success<ActivityDto.ActivityPage> ok) || ok.getBody() == null) {
                throw new IllegalStateException("Could not load activity");
            }
            ActivityDto.ActivityPage dto = ok.getBody();
            List<ActivityRow> rows = new ArrayList<>();
            if (dto.items != null) {
                for (ActivityDto.ActivityItem item : dto.items) {
                    if (item != null && item.id != null && !item.id.isBlank()) rows.add(map(item));
                }
            }
            return new Page(rows, dto.nextCursor, Math.max(0, dto.unreadCount));
        });
    }

    public Completable markRead(String id) {
        if (id == null || id.isBlank()) return Completable.error(new IllegalArgumentException("Missing id"));
        return mark(List.of(id));
    }

    public Completable markAllRead() {
        return mark(null);
    }

    private Completable mark(@Nullable List<String> ids) {
        return Completable.defer(() -> ApiResult.safeApiCall(api.markRead(new ActivityDto.MarkReadRequest(ids)))
                .flatMapCompletable(ActivityRepository::requireSuccess));
    }

    public Completable respond(String actorId, boolean accept) {
        return Completable.defer(() -> ApiResult.safeApiCall(
                accept ? api.acceptFriend(actorId) : api.declineFriend(actorId))
                .flatMapCompletable(ActivityRepository::requireSuccess));
    }

    private static Completable requireSuccess(ApiResult<?> result) {
        return result instanceof ApiResult.Success<?> ? Completable.complete()
                : Completable.error(new IllegalStateException("Activity action failed"));
    }
}
