package com.nexachat.feature.chat.live;

import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.POST;
import retrofit2.http.Path;

/**
 * Authenticated Retrofit contract for ephemeral live-location sessions. Peers
 * never poll these routes: position frames arrive on the conversation topic as
 * {@code LOCATION_LIVE_UPDATED} events.
 */
public interface LiveLocationApi {

    @POST("api/v1/conversations/{id}/location-live/start")
    Call<LiveLocationDto> start(
            @Path("id") String conversationId,
            @Body LiveLocationStartRequest request);

    @POST("api/v1/conversations/{id}/location-live/update")
    Call<LiveLocationDto> update(
            @Path("id") String conversationId,
            @Body LiveLocationUpdateRequest request);

    @POST("api/v1/conversations/{id}/location-live/stop")
    Call<LiveLocationStopDto> stop(
            @Path("id") String conversationId,
            @Body LiveLocationStopRequest request);
}
