package com.nexachat.admin.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import java.net.URI;
import java.util.List;
/**
 * Binds {@code nexachat.admin.*} for the admin console:
 * <ul>
 *   <li>{@code allowed-origins} — browser origins admitted by the dedicated
 *       admin CORS registration (empty = deny all cross-origin admin calls).
 *       WebAuthn ceremonies also validate {@code clientData.origin} against
 *       this list.</li>
 *   <li>{@code passkey.*} — WebAuthn relying-party settings for staff
 *       passkeys: RP ID (blank = host of the first allowed origin, falling
 *       back to {@code nexachat.io.vn}), display name and ceremony
 *       timeout.</li>
 *   <li>{@code alerts.*} — sensitive-message scanning pipeline: kill switch,
 *       dry-run mode, bounded queue/backpressure, drain cadence.</li>
 *   <li>{@code reveal.*} — rate budget for audited content reveals.</li>
 *   <li>{@code retention.*} — purge of closed alerts (opt-in, dry-run first,
 *       matching the global retention-job convention).</li>
 * </ul>
 */
@ConfigurationProperties(prefix = "nexachat.admin")
public record AdminProperties(
        List<String> allowedOrigins,
        Alerts alerts,
        Reveal reveal,
        Passkey passkey) {

    public record Alerts(
            boolean enabled,
            boolean dryRun,
            int queueCapacity,
            int batchSize,
            long drainIntervalMs,
            int snippetMaxChars,
            int revealContextRadius,
            int rulesCacheSeconds,
            Retention retention,
            @DefaultValue("true") boolean referenceOnly) {

        public record Retention(boolean enabled, boolean dryRun, int retentionDays,
                                int batchSize, long intervalMs) {
        }
    }

    public record Reveal(long perMinute) {
    }

    /**
     * WebAuthn relying-party configuration. {@code rpId} blank derives the RP
     * ID from the first {@code allowed-origins} host; {@code timeoutMs} is
     * clamped to a sane 10 s–10 min window (default 5 min, matching the
     * challenge TTL).
     */
    public record Passkey(String rpId, String rpName, Long timeoutMs) {

        public static final String DEFAULT_RP_NAME = "NexaChat Admin";
        public static final long DEFAULT_TIMEOUT_MS = 300_000L;
        private static final long MIN_TIMEOUT_MS = 10_000L;
        private static final long MAX_TIMEOUT_MS = 600_000L;

        public Passkey {
            rpId = rpId == null ? "" : rpId.strip();
            rpName = rpName == null || rpName.isBlank() ? DEFAULT_RP_NAME : rpName.strip();
            timeoutMs = timeoutMs == null || timeoutMs < MIN_TIMEOUT_MS || timeoutMs > MAX_TIMEOUT_MS
                    ? DEFAULT_TIMEOUT_MS : timeoutMs;
        }

        public static Passkey defaults() {
            return new Passkey("", DEFAULT_RP_NAME, DEFAULT_TIMEOUT_MS);
        }
    }

    public AdminProperties {
        allowedOrigins = allowedOrigins == null ? List.of() : List.copyOf(allowedOrigins);
        alerts = alerts == null
                ? new Alerts(true, false, 1_000, 32, 500, 120, 3, 10,
                        new Alerts.Retention(false, true, 90, 200, 3_600_000), true)
                : alerts;
        reveal = reveal == null ? new Reveal(10) : reveal;
        passkey = passkey == null ? Passkey.defaults() : passkey;
    }

    public boolean isAllowedOrigin(String origin) {
        return origin != null && allowedOrigins.contains(origin);
    }

    /**
     * Effective WebAuthn RP ID: the configured {@code passkey.rp-id} when set,
     * otherwise the host of the first allowed admin origin, otherwise
     * {@code nexachat.io.vn}. Browsers still require the RP ID to be a
     * registrable suffix of the admin console origin; operators configuring a
     * separate console origin should set {@code NEXACHAT_ADMIN_PASSKEY_RP_ID}
     * when the first origin host is not the desired shared suffix.
     */
    public String effectivePasskeyRpId() {
        if (passkey != null && passkey.rpId() != null && !passkey.rpId().isBlank()) {
            return passkey.rpId();
        }
        for (String origin : allowedOrigins) {
            if (origin == null || origin.isBlank()) {
                continue;
            }
            try {
                URI uri = URI.create(origin);
                String host = uri.getHost();
                if (host != null && !host.isBlank()) {
                    return host;
                }
            } catch (IllegalArgumentException ignored) {
                // Try the next configured origin; an invalid origin can never
                // match clientData.origin anyway.
            }
        }
        return "nexachat.io.vn";
    }
}
