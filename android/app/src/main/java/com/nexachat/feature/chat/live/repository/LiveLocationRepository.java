package com.nexachat.feature.chat.live.repository;

import com.nexachat.core.network.client.ApiResult;
import io.reactivex.rxjava3.core.Single;
import com.nexachat.feature.chat.live.dto.LiveLocationDto;
import com.nexachat.feature.chat.live.dto.LiveLocationStopDto;
/**
 * Live-location session lifecycle. Peers never poll these calls: their positions
 * arrive as {@code LOCATION_LIVE_UPDATED} frames on the conversation topic.
 */
public interface LiveLocationRepository {

    /** Opens a session for one of the three server-allowlisted durations. */
    Single<ApiResult<LiveLocationDto>> start(
            String conversationId, long durationSeconds, double lat, double lon);

    /** Publishes a new position; the server answers 429 inside its minimum interval. */
    Single<ApiResult<LiveLocationDto>> update(
            String conversationId, String sessionId, double lat, double lon);

    /** Ends a session early. Unknown sessions are a no-op on the server. */
    Single<ApiResult<LiveLocationStopDto>> stop(String conversationId, String sessionId);
}
