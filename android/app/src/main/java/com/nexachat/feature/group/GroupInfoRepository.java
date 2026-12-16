package com.nexachat.feature.group;

import com.nexachat.core.network.ApiResult;
import com.nexachat.data.SessionOperationTracker;
import io.reactivex.rxjava3.core.Single;
import java.io.IOException;
import java.util.Map;
import javax.inject.Inject;
import retrofit2.Call;
import retrofit2.Retrofit;

public final class GroupInfoRepository {
    private final GroupInfoApi api;
    private final SessionOperationTracker operations;

    @Inject GroupInfoRepository(Retrofit retrofit, SessionOperationTracker operations) {
        this.api = retrofit.create(GroupInfoApi.class);
        this.operations = operations;
    }

    Single<GroupInfoDto> load(String id) {
        return execute(api.load(id));
    }

    Single<GroupInfoDto> update(String id, String field, String value) {
        return execute(api.update(id, Map.of(field, value)));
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
