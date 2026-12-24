package com.nexachat.admin.model;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
/**
 * Validated audit-log filter set shared by cursor pages, synchronous and
 * asynchronous exports, and saved views. String limits mirror the existing
 * query-parameter contract; blank strings normalize to {@code null}.
 */
public record AdminAuditFilters(UUID actorId, String action, String targetType, String targetId,
                                String ip, Instant from, Instant to) {

    public static final int MAX_ACTION = 50;
    public static final int MAX_TARGET_TYPE = 50;
    public static final int MAX_TARGET_ID = 64;
    public static final int MAX_IP = 64;

    private static final Set<String> KEYS = Set.of(
            "actorId", "action", "targetType", "targetId", "ip", "from", "to");

    public AdminAuditFilters {
        action = normalize(action, MAX_ACTION, "action");
        targetType = normalize(targetType, MAX_TARGET_TYPE, "targetType");
        targetId = normalize(targetId, MAX_TARGET_ID, "targetId");
        ip = normalize(ip, MAX_IP, "ip");
        if (from != null && to != null && from.isAfter(to)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "from must not be after to");
        }
    }

    public static AdminAuditFilters of(UUID actorId, String action, String targetType,
                                       String targetId, String ip, Instant from, Instant to) {
        return new AdminAuditFilters(actorId, action, targetType, targetId, ip, from, to);
    }

    public static AdminAuditFilters parseJson(String json, ObjectMapper mapper) {
        if (json == null || json.isBlank()) {
            return new AdminAuditFilters(null, null, null, null, null, null, null);
        }
        try {
            Map<String, Object> raw = mapper.readValue(json,
                    new TypeReference<Map<String, Object>>() { });
            return parseMap(raw);
        } catch (JsonProcessingException failure) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid filters");
        }
    }

    public static AdminAuditFilters parseMap(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return new AdminAuditFilters(null, null, null, null, null, null, null);
        }
        for (String key : raw.keySet()) {
            if (!KEYS.contains(key)) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Unknown filter field: " + sanitizeKey(key));
            }
        }
        UUID actorId = null;
        Object rawActor = raw.get("actorId");
        if (rawActor != null) {
            if (!(rawActor instanceof String text)) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid actorId filter");
            }
            String trimmed = text.trim();
            if (!trimmed.isEmpty()) {
                try {
                    actorId = UUID.fromString(trimmed);
                } catch (IllegalArgumentException failure) {
                    throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid actorId filter");
                }
            }
        }
        return new AdminAuditFilters(actorId,
                stringValue(raw.get("action"), "action", MAX_ACTION),
                stringValue(raw.get("targetType"), "targetType", MAX_TARGET_TYPE),
                stringValue(raw.get("targetId"), "targetId", MAX_TARGET_ID),
                stringValue(raw.get("ip"), "ip", MAX_IP),
                instantValue(raw.get("from"), "from"),
                instantValue(raw.get("to"), "to"));
    }

    /** Serializes only populated filters; timestamps are ISO-8601 UTC instants. */
    public Map<String, Object> toMap() {
        Map<String, Object> out = new LinkedHashMap<>();
        if (actorId != null) {
            out.put("actorId", actorId.toString());
        }
        if (action != null) {
            out.put("action", action);
        }
        if (targetType != null) {
            out.put("targetType", targetType);
        }
        if (targetId != null) {
            out.put("targetId", targetId);
        }
        if (ip != null) {
            out.put("ip", ip);
        }
        if (from != null) {
            out.put("from", from.toString());
        }
        if (to != null) {
            out.put("to", to.toString());
        }
        return out;
    }

    /** Stable key for throttled AUDIT_READ rows (actor + purpose + filter shape). */
    public String signature() {
        StringBuilder out = new StringBuilder();
        out.append(actorId == null ? "" : actorId).append('|')
                .append(action == null ? "" : action).append('|')
                .append(targetType == null ? "" : targetType).append('|')
                .append(targetId == null ? "" : targetId).append('|')
                .append(ip == null ? "" : ip).append('|')
                .append(from == null ? "" : from).append('|')
                .append(to == null ? "" : to);
        return out.toString();
    }

    private static String stringValue(Object value, String field, int maxLength) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof String text)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid " + field + " filter");
        }
        return normalize(text, maxLength, field);
    }

    private static Instant instantValue(Object value, String field) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof String text)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid " + field + " filter");
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid " + field + " filter");
        }
        try {
            return Instant.parse(trimmed);
        } catch (DateTimeParseException failure) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid " + field + " filter");
        }
    }

    private static String normalize(String value, int maxLength, String field) {
        if (value == null) {
            return null;
        }
        if (value.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    field + " must not contain NUL bytes");
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > maxLength) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    field + " must be at most " + maxLength + " characters");
        }
        return trimmed;
    }

    private static String sanitizeKey(String key) {
        if (key == null) {
            return "";
        }
        String cleaned = key.replaceAll("[^A-Za-z0-9_.-]", "?");
        return cleaned.length() > 40 ? cleaned.substring(0, 40) : cleaned;
    }
}
