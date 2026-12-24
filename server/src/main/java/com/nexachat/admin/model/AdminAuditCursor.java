package com.nexachat.admin.model;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
/**
 * Opaque keyset cursor for the audit log ({@code id < afterId} descending).
 * The encoding is versioned so a future cursor shape can be introduced without
 * ambiguity; malformed or non-canonical values are rejected by the caller.
 */
public final class AdminAuditCursor {

    private static final String PREFIX = "v1:";

    private AdminAuditCursor() {
    }

    public static String encode(long lastId) {
        if (lastId < 1) {
            throw new IllegalArgumentException("Cursor id must be positive");
        }
        String raw = PREFIX + lastId;
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Decodes a cursor into the last seen row id.
     *
     * @throws IllegalArgumentException when the value is malformed or not a
     *                                  positive numeric id
     */
    public static long decode(String cursor) {
        if (cursor == null || cursor.isBlank() || cursor.length() > 128) {
            throw new IllegalArgumentException("Invalid cursor");
        }
        String raw;
        try {
            raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("Invalid cursor", failure);
        }
        if (!raw.startsWith(PREFIX)) {
            throw new IllegalArgumentException("Invalid cursor");
        }
        String digits = raw.substring(PREFIX.length());
        if (digits.isEmpty() || digits.length() > 18) {
            throw new IllegalArgumentException("Invalid cursor");
        }
        for (int i = 0; i < digits.length(); i++) {
            char c = digits.charAt(i);
            if (c < '0' || c > '9') {
                throw new IllegalArgumentException("Invalid cursor");
            }
        }
        long id;
        try {
            id = Long.parseLong(digits);
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("Invalid cursor", failure);
        }
        if (id < 1 || !encode(id).equals(cursor)) {
            throw new IllegalArgumentException("Invalid cursor");
        }
        return id;
    }
}
