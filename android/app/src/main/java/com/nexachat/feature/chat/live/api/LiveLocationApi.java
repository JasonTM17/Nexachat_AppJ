package com.nexachat.feature.chat.live.api;

import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.POST;
import retrofit2.http.Path;
import com.nexachat.feature.chat.live.dto.LiveLocationDto;
import com.nexachat.feature.chat.live.dto.LiveLocationStartRequest;
import com.nexachat.feature.chat.live.dto.LiveLocationStopDto;
import com.nexachat.feature.chat.live.dto.LiveLocationStopRequest;
import com.nexachat.feature.chat.live.dto.LiveLocationUpdateRequest;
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
