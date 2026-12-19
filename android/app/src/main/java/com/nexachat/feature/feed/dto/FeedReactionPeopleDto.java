package com.nexachat.feature.feed.dto;

import androidx.annotation.Nullable;
import com.squareup.moshi.Json;
import java.util.List;

/** Public profiles for one reaction. */
public final class FeedReactionPeopleDto {
    @Nullable private final List<FeedAuthorDto> items;
    @Json(name = "nextCursor") @Nullable private final String nextCursor;

    public FeedReactionPeopleDto() {
        this(null, null);
    }

    public FeedReactionPeopleDto(
            @Nullable List<FeedAuthorDto> items, @Nullable String nextCursor) {
        this.items = items;
        this.nextCursor = nextCursor;
    }

    public List<FeedAuthorDto> getItems() {
        return items == null ? List.of() : items;
    }

    @Nullable public String getNextCursor() { return nextCursor; }
}
