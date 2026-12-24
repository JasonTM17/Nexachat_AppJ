package com.nexachat.feature.chat.map.dto;

import androidx.annotation.Nullable;
/**
 * Reflective Moshi bean for one geocoder result from {@code /api/v1/maps/search}.
 * The server normalizes Nominatim into these five camelCase keys, so no
 * {@code @Json} aliases are needed and R8 keeps preserve the names.
 */
public final class MapPlaceDto {
    @Nullable private final String name;
    @Nullable private final String displayName;
    @Nullable private final Double lat;
    @Nullable private final Double lon;
    @Nullable private final String address;

    public MapPlaceDto() {
        this(null, null, null, null, null);
    }

    public MapPlaceDto(
            @Nullable String name,
            @Nullable String displayName,
            @Nullable Double lat,
            @Nullable Double lon,
            @Nullable String address) {
        this.name = name;
        this.displayName = displayName;
        this.lat = lat;
        this.lon = lon;
        this.address = address;
    }

    @Nullable public String getName() {
        return name;
    }

    @Nullable public String getDisplayName() {
        return displayName;
    }

    @Nullable public Double getLat() {
        return lat;
    }

    @Nullable public Double getLon() {
        return lon;
    }

    @Nullable public String getAddress() {
        return address;
    }
}
