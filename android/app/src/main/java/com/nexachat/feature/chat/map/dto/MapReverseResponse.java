package com.nexachat.feature.chat.map.dto;

import androidx.annotation.Nullable;
/** Reflective Moshi bean for {@code /api/v1/maps/reverse}: {@code {"address": "..."}}. */
public final class MapReverseResponse {
    @Nullable private final String address;

    public MapReverseResponse() {
        this(null);
    }

    public MapReverseResponse(@Nullable String address) {
        this.address = address;
    }

    @Nullable public String getAddress() {
        return address;
    }
}
