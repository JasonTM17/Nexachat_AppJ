package com.nexachat.data.support;

import androidx.annotation.Nullable;
import com.nexachat.core.database.entity.PinnedMessageEntity;
import com.nexachat.core.network.dto.MessageDto;
import com.squareup.moshi.JsonAdapter;
import com.squareup.moshi.Moshi;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
/** Decodes the supported GET /pins envelopes. Persistence remains with the repository. */
public final class PinResponseParser {
    /** Envelope keys that may wrap the id list returned by {@code GET /pins}. */
    private static final List<String> PIN_LIST_KEYS =
            List.of("items", "pins", "messageIds", "pinnedMessageIds");
    private final JsonAdapter<Object> anyAdapter;
    private final JsonAdapter<MessageDto> messageAdapter;

    public PinResponseParser(Moshi moshi) {
        anyAdapter = moshi.adapter(Object.class);
        messageAdapter = moshi.adapter(MessageDto.class);
    }

    public record PinsBody(List<PinnedMessageEntity> pins, List<MessageDto> embedded) {}

    /**
     * Parses GET /pins variants into rows, preserving wire order through
     * descending pinnedAt timestamps for deterministic banner ordering.
     */
    public PinsBody parse(String conversationId, String body, long now) throws IOException {
        Object parsed = anyAdapter.fromJson(body);
        List<?> entries;
        if (parsed instanceof List<?> list) {
            entries = list;
        } else if (parsed instanceof Map<?, ?> map) {
            List<?> found = null;
            for (String key : PIN_LIST_KEYS) if (map.get(key) instanceof List<?> list) { found = list; break; }
            if (found == null) {
                for (Object value : map.values()) if (value instanceof List<?> list) { found = list; break; }
            }
            if (found == null) return new PinsBody(Collections.emptyList(), Collections.emptyList());
            entries = found;
        } else {
            return new PinsBody(Collections.emptyList(), Collections.emptyList());
        }
        List<PinnedMessageEntity> pins = new ArrayList<>();
        List<MessageDto> embedded = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            Object entry = entries.get(i);
            String id = pinMessageIdOf(entry);
            if (id != null) pins.add(new PinnedMessageEntity(conversationId, id, now - i));
            if (entry instanceof Map<?, ?> map && map.containsKey("message")) {
                try {
                    MessageDto dto = messageAdapter.fromJsonValue(map.get("message"));
                    if (dto != null) embedded.add(dto);
                } catch (RuntimeException ignored) {
                    // Ignore malformed embedded rows, while retaining valid pin ids.
                }
            }
        }
        return new PinsBody(pins, embedded);
    }

    @Nullable
    /** Extracts a pin id from a bare string or an object containing the id. */
    private String pinMessageIdOf(Object entry) {
        if (entry instanceof String value) return value.isBlank() ? null : value;
        if (!(entry instanceof Map<?, ?> map)) return null;
        Object value = map.get("messageId");
        if (!(value instanceof String)) value = map.get("id");
        if (value instanceof String id) return id;
        Object message = map.get("message");
        if (message instanceof Map<?, ?> nested) {
            value = nested.get("id");
            if (!(value instanceof String)) value = nested.get("messageId");
            if (value instanceof String id) return id;
        }
        return null;
    }
}
