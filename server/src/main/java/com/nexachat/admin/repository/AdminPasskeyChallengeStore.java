package com.nexachat.admin.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
/**
 * Atomic single-use consumption of WebAuthn challenges.
 *
 * <p>Consumption runs in its own {@code REQUIRES_NEW} transaction: the caller's
 * verification transaction rolls back when an assertion/attestation fails, but
 * the challenge must stay burned so a failed ceremony (or a captured response)
 * cannot be replayed. The conditional {@code UPDATE ... RETURNING} matches
 * actor, purpose (+ step-up purpose) and the same session binding used by
 * {@link AdminStepUpService}, so a challenge issued to one access token or
 * purpose cannot be consumed by another.
 */
@Component
public class AdminPasskeyChallengeStore {

    public static final String PURPOSE_REGISTER = "REGISTER";
    public static final String PURPOSE_STEP_UP = "STEP_UP";

    private final JdbcTemplate jdbcTemplate;

    public AdminPasskeyChallengeStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<String> consumeRegistration(UUID actorId, String challenge,
                                                String sessionBinding, Instant now) {
        return consume(actorId, challenge, PURPOSE_REGISTER, null, sessionBinding, now);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<String> consumeStepUp(UUID actorId, String challenge, String stepUpPurpose,
                                          String sessionBinding, Instant now) {
        return consume(actorId, challenge, PURPOSE_STEP_UP, stepUpPurpose, sessionBinding, now);
    }

    private Optional<String> consume(UUID actorId, String challenge, String purpose, String stepUpPurpose,
                                     String sessionBinding, Instant now) {
        if (actorId == null || challenge == null || challenge.isBlank()
                || sessionBinding == null || sessionBinding.isBlank()) {
            return Optional.empty();
        }
        List<String> rows = jdbcTemplate.query("""
                UPDATE admin_webauthn_challenges SET consumed_at = ?
                WHERE challenge = ? AND user_id = ? AND purpose = ?
                  AND step_up_purpose IS NOT DISTINCT FROM ?
                  AND session_binding = ? AND consumed_at IS NULL AND expires_at > ?
                RETURNING challenge
                """, (rs, rowNum) -> rs.getString(1),
                utc(now), challenge, actorId, purpose, stepUpPurpose, sessionBinding, utc(now));
        return rows.stream().findFirst();
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
