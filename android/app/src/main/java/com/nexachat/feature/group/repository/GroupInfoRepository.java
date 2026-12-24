package com.nexachat.feature.group.repository;

import androidx.annotation.Nullable;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.data.support.SessionOperationTracker;
import com.nexachat.feature.groupcall.dto.GroupCallActiveDto;
import io.reactivex.rxjava3.core.Single;
import java.io.IOException;
import java.util.Map;
import javax.inject.Inject;
import retrofit2.Call;
import retrofit2.Retrofit;
import com.nexachat.feature.group.api.GroupInfoApi;
import com.nexachat.feature.group.dto.GroupInfoDto;
public final class GroupInfoRepository {
    private final GroupInfoApi api;
    private final SessionOperationTracker operations;

    @Inject
    public GroupInfoRepository(Retrofit retrofit, SessionOperationTracker operations) {
        this.api = retrofit.create(GroupInfoApi.class);
        this.operations = operations;
    }

    public Single<GroupInfoDto> load(String id) {
        return execute(api.load(id));
    }

    public Single<GroupInfoDto> update(String id, String field, String value) {
        return execute(api.update(id, Map.of(field, value)));
    }

    /**
     * Lightweight active group-call status for banners/room discovery. Falls
     * back to the member-scoped group-info fields when an older server has no
     * {@code /group-call/active} route (404/405) or returns a 2xx body without
     * the new {@code {active, participants, video}} shape (empty/old payload);
     * the legacy answer must not shadow valid group-info call fields. Other
     * failures propagate so callers can keep the last known state.
     */
    public Single<GroupCallActiveDto> activeCall(String id) {
        return operations.track(ApiResult.safeApiCall(api.activeCall(id)).flatMap(result -> {
            if (result instanceof ApiResult.Success<?> ok
                    && ok.getBody() instanceof GroupCallActiveDto status && status.hasActiveFlag()) {
                return Single.just(status);
            }
            if (result instanceof ApiResult.Success<?>
                    || (result instanceof ApiResult.HttpError<?> http
                    && (http.getStatus() == 404 || http.getStatus() == 405))) {
                return legacyActiveCall(id);
            }
            return Single.error(new IOException("Group call status unavailable"));
        }));
    }

    private Single<GroupCallActiveDto> legacyActiveCall(String id) {
        return ApiResult.safeApiCall(api.load(id)).flatMap(legacy -> {
            if (legacy instanceof ApiResult.Success<?> ok
                    && ok.getBody() instanceof GroupInfoDto info) {
                return Single.just(new GroupCallActiveDto(
                        info.isCallActive(), info.activeCallParticipants(), info.isCallVideo()));
            }
            return Single.error(new IOException("Group call status unavailable"));
        });
    }

    private Single<GroupInfoDto> execute(Call<GroupInfoDto> call) {
        return operations.track(ApiResult.safeApiCall(call).map(result -> {
            if (result instanceof ApiResult.Success<?> ok && ok.getBody() instanceof GroupInfoDto info) {
                return info;
            }
            throw new IOException("Group information unavailable");
        }));
    }
}
