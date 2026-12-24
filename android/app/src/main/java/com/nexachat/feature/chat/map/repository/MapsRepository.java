package com.nexachat.feature.chat.map.repository;

import com.nexachat.core.network.client.ApiResult;
import io.reactivex.rxjava3.core.Single;
import java.util.List;
import com.nexachat.feature.chat.map.dto.MapPlaceDto;
/**
 * Place search and reverse geocoding for the map picker. Both are read-only and
 * go through the server proxy, which owns the upstream rate limit and the
 * identifying user-agent.
 */
public interface MapsRepository {

    /** Results in server relevance order; the caller shows at most ten. */
    Single<ApiResult<List<MapPlaceDto>>> search(String query, int limit);

    /**
     * A formatted address for a pinned coordinate, or an empty string when the
     * geocoder has nothing. Only call this for a conversation that is not
     * end-to-end encrypted: it hands a position to a third-party geocoder.
     */
    Single<ApiResult<String>> reverse(double lat, double lon);
}
