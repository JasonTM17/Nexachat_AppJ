package com.nexachat.feature.bot.dto;

import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Verified bounded discovery page. nextCursor is opaque and bound to the normalized query. */
public final class BotPageDto {
    public static final int MAX_ITEMS = 50;
    public static final int MAX_CURSOR_LENGTH = 512;
    private static final Pattern CURSOR = Pattern.compile("[A-Za-z0-9_-]{1," + MAX_CURSOR_LENGTH + "}");

    @Nullable private final List<BotDto> items;
    @Nullable private final String nextCursor;

    public BotPageDto() { this(null, null); }
    public BotPageDto(List<BotDto> items, String nextCursor) {
        this.items = items == null ? null : List.copyOf(items);
        this.nextCursor = nextCursor;
    }

    public List<BotDto> getItems() { return items == null ? List.of() : items; }
    @Nullable public String getNextCursor() { return nextCursor; }

    @Nullable
    public BotPageDto verifiedCopy() {
        if (items == null || items.size() > MAX_ITEMS) return null;
        List<BotDto> copy = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (BotDto bot : items) {
            BotDto verified = bot == null ? null : bot.verifiedCopy();
            if (verified == null || !ids.add(verified.getId())) return null;
            copy.add(verified);
        }
        String cursor = nextCursor == null || nextCursor.isBlank() ? null : nextCursor;
        if (cursor != null && !CURSOR.matcher(cursor).matches()) return null;
        if (cursor != null && copy.isEmpty()) return null;
        return new BotPageDto(copy, cursor);
    }
}
