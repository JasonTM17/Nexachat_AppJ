package com.nexachat.bot.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * Opaque bot credential generation/digest and current-state admission.
 *
 * <p>Tokens are {@code nxb_<bot UUID>.<32 random bytes base64url>}; the
 * selector is non-secret and only the SHA-256 digest of the full token is
 * stored in {@code bots.token_hash}. Verification is a fixed 32-byte
 * constant-time comparison against the current row, with no credential cache
 * and no JWT/password conversion.</p>
 */
@Service
public class BotTokenService {

    public static final String TOKEN_PREFIX = "nxb_";
    public static final int TOKEN_SECRET_BYTES = 32;
    public static final int DIGEST_BYTES = 32;
    private static final int MAX_TOKEN_LENGTH = 256;

    private final JdbcTemplate jdbc;
    private final SecureRandom secureRandom;

    @Autowired
    public BotTokenService(JdbcTemplate jdbc) {
        this(jdbc, new SecureRandom());
    }

    BotTokenService(JdbcTemplate jdbc, SecureRandom secureRandom) {
        this.jdbc = jdbc;
        this.secureRandom = secureRandom;
    }

    /** One freshly generated token; {@code toString()} never includes the raw secret. */
    public static final class IssuedToken {
        private final String rawToken;
        private final byte[] digest;

        private IssuedToken(String rawToken, byte[] digest) {
            this.rawToken = rawToken;
            this.digest = digest;
        }

        public String rawToken() {
            return rawToken;
        }

        public byte[] digest() {
            return digest.clone();
        }

        @Override
        public String toString() {
            return "IssuedToken[rawToken=<redacted>]";
        }
    }

    /**
     * Result of a current credential admission. {@code unavailable} means the
     * token digest matched but the bot/owner is currently unavailable; both
     * invalid states collapse to {@code valid=false, unavailable=false}.
     */
    public record CredentialCheck(boolean valid, boolean unavailable, UUID botId,
                                  long credentialGeneration) {
        public static CredentialCheck invalid() {
            return new CredentialCheck(false, false, null, 0);
        }

        public static CredentialCheck unavailableBot() {
            return new CredentialCheck(false, true, null, 0);
        }

        public static CredentialCheck admitted(UUID botId, long credentialGeneration) {
            return new CredentialCheck(true, false, botId, credentialGeneration);
        }
    }

    /** Generates a fresh 32-byte secret token bound to the bot's selector UUID. */
    public IssuedToken generate(UUID botId) {
        byte[] secret = new byte[TOKEN_SECRET_BYTES];
        secureRandom.nextBytes(secret);
        String raw = TOKEN_PREFIX + botId + "."
                + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        return new IssuedToken(raw, digest(raw));
    }

    /** SHA-256 over the full raw token UTF-8 bytes, always 32 bytes. */
    public byte[] digest(String rawToken) {
        if (rawToken == null) {
            throw new IllegalArgumentException("rawToken must not be null");
        }
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            return sha.digest(rawToken.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    /** Fixed-length constant-time comparison of a stored 32-byte digest. */
    public boolean matches(byte[] storedHash, String rawToken) {
        if (storedHash == null || storedHash.length != DIGEST_BYTES || rawToken == null
                || rawToken.length() > MAX_TOKEN_LENGTH) {
            return false;
        }
        return MessageDigest.isEqual(storedHash, digest(rawToken));
    }

    /**
     * Deterministic 32-byte fingerprint of operation request parts. Parts are
     * length-prefixed so null, empty and separator characters cannot collide.
     */
    public byte[] fingerprint(String... parts) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes)) {
                if (parts != null) {
                    for (String part : parts) {
                        if (part == null) {
                            out.writeInt(-1);
                        } else {
                            byte[] encoded = part.getBytes(StandardCharsets.UTF_8);
                            out.writeInt(encoded.length);
                            out.write(encoded);
                        }
                    }
                }
            }
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            return sha.digest(bytes.toByteArray());
        } catch (IOException impossible) {
            throw new IllegalStateException("Can't happen with a byte array", impossible);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    /**
     * Fresh database admission for {@code X-NexaChat-Bot-Token}: current token
     * digest, current credential generation, bot enabled/not-deleted and owner
     * HUMAN active/not-suspended/not-deleted. Never cached.
     */
    @Transactional(readOnly = true)
    public CredentialCheck checkCurrentCredential(String rawToken) {
        UUID selector = selector(rawToken);
        if (selector == null) {
            return CredentialCheck.invalid();
        }
        List<CredentialCheck> rows = jdbc.query("""
                SELECT b.kind, b.token_hash, b.credential_generation, b.enabled, b.deleted_at,
                       u.account_kind AS bot_kind, u.deleted_at AS bot_deleted,
                       b.owner_id,
                       o.account_kind AS owner_kind, o.deleted_at AS owner_deleted,
                       o.suspended_at AS owner_suspended
                FROM bots b
                JOIN users u ON u.id = b.id
                LEFT JOIN users o ON o.id = b.owner_id
                WHERE b.id = ?
                """, (rs, rowNum) -> {
            byte[] hash = rs.getBytes("token_hash");
            boolean external = "EXTERNAL".equals(rs.getString("kind"));
            boolean botKind = "BOT".equals(rs.getString("bot_kind"));
            boolean botAlive = rs.getObject("bot_deleted") == null;
            boolean tokenMatches = external && botKind && botAlive && matches(hash, rawToken);
            if (!tokenMatches) {
                return CredentialCheck.invalid();
            }
            UUID ownerId = rs.getObject("owner_id", UUID.class);
            boolean ownerPresent = ownerId != null
                    && "HUMAN".equals(rs.getString("owner_kind"))
                    && rs.getObject("owner_deleted") == null
                    && rs.getObject("owner_suspended") == null;
            if (!ownerPresent || !rs.getBoolean("enabled")) {
                return CredentialCheck.unavailableBot();
            }
            return CredentialCheck.admitted(selector, rs.getLong("credential_generation"));
        }, selector);
        return rows.isEmpty() ? CredentialCheck.invalid() : rows.getFirst();
    }

    /**
     * Clears leases and resets unacknowledged CLAIMED updates to READY on a
     * credential/delivery generation change. Pending and ACKED rows stay.
     */
    public void fenceDeliveryLeases(UUID botId) {
        jdbc.update("""
                UPDATE bot_dispatch_config
                SET poll_lease_id = NULL, poll_lease_until = NULL, updated_at = now()
                WHERE bot_id = ?
                """, botId);
        jdbc.update("""
                UPDATE bot_updates
                SET state = 'READY', lease_id = NULL, lease_until = NULL
                WHERE bot_id = ? AND state = 'CLAIMED'
                """, botId);
    }

    private static UUID selector(String rawToken) {
        if (rawToken == null || rawToken.length() > MAX_TOKEN_LENGTH
                || !rawToken.startsWith(TOKEN_PREFIX)) {
            return null;
        }
        int dot = rawToken.indexOf('.', TOKEN_PREFIX.length());
        if (dot != TOKEN_PREFIX.length() + 36 || dot + 1 >= rawToken.length()) {
            return null;
        }
        try {
            return UUID.fromString(rawToken.substring(TOKEN_PREFIX.length(), dot));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }
}
