package com.nexachat.feature.chat.live.repository;

import androidx.annotation.NonNull;
import com.nexachat.core.network.client.ApiResult;
import io.reactivex.rxjava3.core.Single;
import com.nexachat.feature.chat.live.api.LiveLocationApi;
import com.nexachat.feature.chat.live.dto.LiveLocationDto;
import com.nexachat.feature.chat.live.dto.LiveLocationStartRequest;
import com.nexachat.feature.chat.live.dto.LiveLocationStopDto;
import com.nexachat.feature.chat.live.dto.LiveLocationStopRequest;
import com.nexachat.feature.chat.live.dto.LiveLocationUpdateRequest;
import com.nexachat.feature.chat.live.model.LiveLocationRules;
/** Retrofit-backed live-location repository. Coordinates are rounded on the way out. */
public final class RetrofitLiveLocationRepository implements LiveLocationRepository {

    private final LiveLocationApi api;

    public RetrofitLiveLocationRepository(@NonNull LiveLocationApi api) {
        this.api = api;
    }

    @Override
    public Single<ApiResult<LiveLocationDto>> start(
            String conversationId, long durationSeconds, double lat, double lon) {
        return ApiResult.safeApiCall(api.start(conversationId, new LiveLocationStartRequest(
                durationSeconds,
                LiveLocationRules.roundCoordinate(lat),
                LiveLocationRules.roundCoordinate(lon))));
    }

    @Override
    public Single<ApiResult<LiveLocationDto>> update(
            String conversationId, String sessionId, double lat, double lon) {
        return ApiResult.safeApiCall(api.update(conversationId, new LiveLocationUpdateRequest(
                sessionId,
                LiveLocationRules.roundCoordinate(lat),
                LiveLocationRules.roundCoordinate(lon))));
    }

    @Override
    public Single<ApiResult<LiveLocationStopDto>> stop(String conversationId, String sessionId) {
        return ApiResult.safeApiCall(api.stop(conversationId, new LiveLocationStopRequest(sessionId)));
    }
}
