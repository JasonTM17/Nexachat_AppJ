package com.nexachat.recovery.model;

import java.time.Instant;
import java.util.UUID;
public record EmailOtpRecord(
        UUID id,
        UUID userId,
        OtpPurpose purpose,
        String email,
        String codeHash,
        Instant expiresAt,
        int attempts,
        Instant consumedAt) {
}
