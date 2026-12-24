package com.nexachat.feature.chat.map.dto;

import androidx.annotation.Nullable;
import java.util.List;
/** Reflective Moshi bean for {@code /api/v1/maps/search}: {@code {"results": [...]}}. */
public final class MapSearchResponse {
    @Nullable private final List<MapPlaceDto> results;

    public MapSearchResponse() {
        this(null);
    }

    public MapSearchResponse(@Nullable List<MapPlaceDto> results) {
        this.results = results;
    }

    @Nullable public List<MapPlaceDto> getResults() {
        return results;
    }
}
