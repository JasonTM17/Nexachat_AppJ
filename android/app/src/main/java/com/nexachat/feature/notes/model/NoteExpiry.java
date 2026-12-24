package com.nexachat.feature.notes.model;

import androidx.annotation.Nullable;
import java.time.DateTimeException;
import java.time.Instant;
public final class NoteExpiry {
    private NoteExpiry() {}

    public static long deadline(@Nullable String serverNow, @Nullable String expiresAt, long requestStart) {
        if (serverNow == null || expiresAt == null) {
            return 0;
        }
        try {
            long lifetime = Instant.parse(expiresAt).toEpochMilli() - Instant.parse(serverNow).toEpochMilli();
            return lifetime > 0 && lifetime <= 86_400_000 ? requestStart + lifetime : 0;
        } catch (DateTimeException | ArithmeticException ex) {
            return 0;
        }
    }
}
