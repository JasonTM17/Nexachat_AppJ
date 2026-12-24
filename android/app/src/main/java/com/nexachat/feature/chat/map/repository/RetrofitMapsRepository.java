package com.nexachat.feature.chat.map.repository;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.network.client.ApiResult;
import io.reactivex.rxjava3.core.Single;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import com.nexachat.feature.chat.map.api.MapsApi;
import com.nexachat.feature.chat.map.dto.MapPlaceDto;
import com.nexachat.feature.chat.map.dto.MapReverseResponse;
import com.nexachat.feature.chat.map.dto.MapSearchResponse;
/** Retrofit-backed maps repository. Unlocatable results are dropped here. */
public final class RetrofitMapsRepository implements MapsRepository {

    public static final int MAX_RESULTS = 10;

    private final MapsApi api;

    public RetrofitMapsRepository(@NonNull MapsApi api) {
        this.api = api;
    }

    @Override
    public Single<ApiResult<List<MapPlaceDto>>> search(String query, int limit) {
        return ApiResult.safeApiCall(api.search(query, clampLimit(limit)))
                .map(RetrofitMapsRepository::remapSearch);
    }

    @Override
    public Single<ApiResult<String>> reverse(double lat, double lon) {
        return ApiResult.safeApiCall(api.reverse(lat, lon)).map(RetrofitMapsRepository::remapReverse);
    }

    /** The server accepts 1-10; a wider client request would only be clamped anyway. */
    public static int clampLimit(int limit) {
        return Math.max(1, Math.min(MAX_RESULTS, limit));
    }

    private static ApiResult<List<MapPlaceDto>> remapSearch(ApiResult<MapSearchResponse> result) {
        if (result instanceof ApiResult.Success<MapSearchResponse> success) {
            return new ApiResult.Success<>(usable(success.getBody()), success.getStatusCode());
        }
        if (result instanceof ApiResult.HttpError<?> http) {
            return new ApiResult.HttpError<>(http.getStatus(), http.getErrorCode());
        }
        return new ApiResult.NetworkError<>(networkCause(result));
    }

    private static ApiResult<String> remapReverse(ApiResult<MapReverseResponse> result) {
        if (result instanceof ApiResult.Success<MapReverseResponse> success) {
            MapReverseResponse body = success.getBody();
            String address = body == null || body.getAddress() == null ? "" : body.getAddress();
            return new ApiResult.Success<>(address, success.getStatusCode());
        }
        if (result instanceof ApiResult.HttpError<?> http) {
            return new ApiResult.HttpError<>(http.getStatus(), http.getErrorCode());
        }
        return new ApiResult.NetworkError<>(networkCause(result));
    }

    private static java.io.IOException networkCause(ApiResult<?> result) {
        return result instanceof ApiResult.NetworkError<?> network
                ? network.getCause()
                : new java.io.IOException("maps request failed");
    }

    /** A place the picker cannot center on is worse than no place: drop it. */
    public static List<MapPlaceDto> usable(@Nullable MapSearchResponse response) {
        List<MapPlaceDto> results = response == null ? null : response.getResults();
        if (results == null || results.isEmpty()) {
            return Collections.emptyList();
        }
        List<MapPlaceDto> usable = new ArrayList<>(results.size());
        for (MapPlaceDto place : results) {
            if (place != null && place.getLat() != null && place.getLon() != null
                    && com.nexachat.feature.chat.model.LocationPickerRules.isPlaceable(
                            place.getLat(), place.getLon())) {
                usable.add(place);
            }
        }
        return Collections.unmodifiableList(usable);
    }
}
