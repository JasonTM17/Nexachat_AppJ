package com.nexachat.bot.delivery;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.bot.dto.BotOwnerDtos;
import com.nexachat.bot.repository.BotDeliveryRepository;
import com.nexachat.bot.repository.BotRegistryRepository;
import com.nexachat.bot.service.BotTokenService;
import com.nexachat.bot.repository.BotUpdateRepository;
import com.nexachat.bot.dto.BotOwnerDtos.DeliveryDto;
import com.nexachat.bot.dto.BotOwnerDtos.WebhookTestResultDto;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Shared current-mode webhook control for owner-JWT and Bot API routes.
 *
 * <p>Every mutation re-checks the current principal under the canonical
 * users -> bot -> delivery lock order (sorted user parents, bot row, delivery
 * row). Destination URLs are validated through the public HTTPS/DNS policy on
 * every configuration change (and again by the transport on every delivery
 * attempt); configuration itself performs no HTTP request. Webhook secrets are
 * encrypted with the stable deployment key and are never returned, logged or
 * stored as plaintext. Setting/removing a webhook bumps the authoritative
 * {@code bots.delivery_generation}, clears any poll lease and resets
 * unacknowledged CLAIMED updates to READY while preserving ACKED and pending
 * rows unless an explicit drop is requested.</p>
 */
@Service
public class BotWebhookService {

    private static final String SECRET_FIELD_OWNER = "secretToken";
    private static final String SECRET_FIELD_BOT = "secret_token";
    private static final String DROP_REASON_CONFIG = "webhook_config";
    private static final String DROP_REASON_DELETED = "webhook_deleted";
    private static final long WEBHOOK_TEST_RATE_CAPACITY = 10;

    public enum SecretAction {
        KEEP,
        REPLACE,
        CLEAR
    }

    /** Owner PUT webhook input; {@code secretAction} is parsed strictly by this service. */
    public record OwnerWebhookInput(String url, String secretAction, String secretToken,
                                    boolean dropPendingUpdates) {
        @Override
        public String toString() {
            return "OwnerWebhookInput[url=" + url + ", secretAction=" + secretAction
                    + ", secretToken=" + (secretToken == null ? "null" : "<redacted>")
                    + ", dropPendingUpdates=" + dropPendingUpdates + "]";
        }
    }

    /**
     * Bot API setWebhook input. A null {@code secretToken} means the field was
     * omitted (KEEP); any supplied value is validated and replaces the stored
     * secret. An empty {@code url} deletes the webhook.
     */
    public record BotWebhookInput(String url, String secretToken, boolean dropPendingUpdates) {
        @Override
        public String toString() {
            return "BotWebhookInput[url=" + url
                    + ", secretToken=" + (secretToken == null ? "null" : "<redacted>")
                    + ", dropPendingUpdates=" + dropPendingUpdates + "]";
        }
    }

    private record OwnerState(String accountKind, boolean deleted, boolean suspended) {
    }

    private record ApiBotRow(String kind, boolean enabled, boolean deleted, boolean tokenActive,
                             long credentialGeneration, UUID ownerId, String ownerKind,
                             boolean ownerDeleted, boolean ownerSuspended) {
    }

    private record TestTarget(String url, byte[] ciphertext, byte[] nonce, int keyVersion) {
    }

    private final JdbcTemplate jdbc;
    private final WebhookDestinationPolicy destinationPolicy;
    private final WebhookSecretCipher cipher;
    private final BotDeliveryRepository deliveries;
    private final BotUpdateRepository updates;
    private final BotRegistryRepository registry;
    private final BotTokenService tokens;
    private final PinnedWebhookTransport transport;
    private final RateLimitService rateLimitService;
    private final TransactionTemplate transactions;

    public BotWebhookService(JdbcTemplate jdbc, WebhookDestinationPolicy destinationPolicy,
                             WebhookSecretCipher cipher, BotDeliveryRepository deliveries,
                             BotUpdateRepository updates, BotRegistryRepository registry,
                             BotTokenService tokens, PinnedWebhookTransport transport,
                             RateLimitService rateLimitService,
                             ObjectProvider<PlatformTransactionManager> transactionManagers) {
        this.jdbc = jdbc;
        this.destinationPolicy = destinationPolicy;
        this.cipher = cipher;
        this.deliveries = deliveries;
        this.updates = updates;
        this.registry = registry;
        this.tokens = tokens;
        this.transport = transport;
        this.rateLimitService = rateLimitService;
        PlatformTransactionManager transactionManager = transactionManagers.getIfAvailable();
        this.transactions = transactionManager == null
                ? null : new TransactionTemplate(transactionManager);
    }

    // ------------------------------------------------------------ owner API

    public DeliveryDto setOwnerWebhook(UUID ownerId, UUID botId, OwnerWebhookInput input) {
        if (input == null) {
            throw validation("Request body is required", "body");
        }
        SecretAction action = parseSecretAction(input.secretAction());
        String secret = validateSecretForAction(action, input.secretToken(), SECRET_FIELD_OWNER);
        if (input.url() == null || input.url().isBlank()) {
            throw validation("url is required", "url");
        }
        // Verify active human owner and ownership in a short transaction before
        // running key checks or DNS outside any database transaction.
        inTransaction(() -> {
            lockUsers(List.of(ownerId), false);
            requireActiveHumanOwner(ownerId);
            requireOwnedBotExists(ownerId, botId);
            return null;
        });
        requireEncryptionKey();
        String canonicalUrl = resolveWebhookUrl(input.url());

        return inTransaction(() -> {
            lockUsers(List.of(ownerId, botId), true);
            requireActiveHumanOwner(ownerId);
            lockOwnedBotForUpdate(ownerId, botId);
            BotDeliveryRepository.WebhookConfig config = deliveries.lockWebhookConfig(botId);
            installWebhook(botId, canonicalUrl, action, secret, config,
                    input.dropPendingUpdates(), SECRET_FIELD_OWNER);
            return currentDeliveryDto(botId, 0L);
        });
    }

    @Transactional
    public DeliveryDto deleteOwnerWebhook(UUID ownerId, UUID botId, boolean dropPendingUpdates) {
        requireOwnedBotExists(ownerId, botId);
        lockUsers(List.of(ownerId, botId), true);
        requireActiveHumanOwner(ownerId);
        lockOwnedBotForUpdate(ownerId, botId);
        return deleteWebhookAfterLock(botId, dropPendingUpdates);
    }

    @Transactional
    public DeliveryDto getOwnerDelivery(UUID ownerId, UUID botId) {
        lockUsers(List.of(ownerId), false);
        requireActiveHumanOwner(ownerId);
        BotRegistryRepository.BotProfile profile = registry.findOwned(ownerId, botId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.BOT_NOT_FOUND, "Bot not found"));
        return currentDeliveryDto(botId, profile.deliveryGeneration());
    }

    /**
     * Sends a signed {@code ping} event to the bot's configured webhook without
     * holding any database transaction during DNS/HTTPS and without mutating
     * {@code bot_updates} or {@code bot_dispatch_config}.
     */
    public WebhookTestResultDto testOwnerWebhook(UUID ownerId, UUID botId) {
        Supplier<TestTarget> readTarget = () -> {
            lockUsers(List.of(ownerId), false);
            requireActiveHumanOwner(ownerId);
            BotRegistryRepository.BotProfile profile = registry.findOwned(ownerId, botId)
                    .orElseThrow(() -> ApiException.of(ApiErrorCode.BOT_NOT_FOUND, "Bot not found"));
            if (profile.adminDisabled()) {
                throw ApiException.of(ApiErrorCode.BOT_UNAVAILABLE,
                        "Bot is disabled by an administrator");
            }
            if (!profile.enabled()) {
                throw ApiException.of(ApiErrorCode.BOT_UNAVAILABLE, "Bot is disabled");
            }
            List<Map<String, Object>> rows = jdbc.queryForList("""
                    SELECT mode, webhook_url, webhook_secret_ciphertext,
                           webhook_secret_nonce, webhook_key_version
                    FROM bot_dispatch_config
                    WHERE bot_id = ?
                    """, botId);
            if (rows.isEmpty() || !"WEBHOOK".equals(rows.getFirst().get("mode"))
                    || rows.getFirst().get("webhook_url") == null) {
                throw validation("Webhook is not configured", "webhook");
            }
            Map<String, Object> row = rows.getFirst();
            byte[] ciphertext = (byte[]) row.get("webhook_secret_ciphertext");
            byte[] nonce = (byte[]) row.get("webhook_secret_nonce");
            Integer keyVersion = row.get("webhook_key_version") instanceof Number n
                    ? n.intValue() : null;
            if (ciphertext == null || nonce == null || keyVersion == null) {
                throw validation("Webhook secret must be configured before testing",
                        SECRET_FIELD_OWNER);
            }
            // Check encryption key after ownership/state checks (3af8b5565)
            // and before consuming the rate-limit quota.
            requireEncryptionKey();
            RateLimitService.Consumption consumption = rateLimitService.tryConsume(
                    "bot-owner:webhook-test:" + ownerId + ":" + botId,
                    WEBHOOK_TEST_RATE_CAPACITY, Duration.ofMinutes(1));
            if (!consumption.allowed()) {
                throw ApiException.of(ApiErrorCode.RATE_LIMITED,
                        "Too many webhook test requests",
                        Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
            }
            return new TestTarget((String) row.get("webhook_url"), ciphertext, nonce, keyVersion);
        };
        TestTarget target = inTransaction(readTarget);
        if (target == null) {
            throw validation("Webhook is not configured", "webhook");
        }
        Optional<String> secret = cipher.decrypt(botId, target.keyVersion(),
                target.ciphertext(), target.nonce());
        if (secret.isEmpty()) {
            return new WebhookTestResultDto(false, 0, "SECRET_UNAVAILABLE", 0L, Instant.now());
        }
        long epochSeconds = Instant.now().getEpochSecond();
        String timestamp = Long.toString(epochSeconds);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", "ping");
        payload.put("bot_id", botId.toString());
        payload.put("timestamp", epochSeconds);
        byte[] body;
        try {
            body = BotOwnerDtos.strictMapper().writeValueAsBytes(payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize webhook ping payload", ex);
        }
        String signature = PinnedWebhookTransport.computeSignature(secret.get(), timestamp, body);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(PinnedWebhookTransport.EVENT_HEADER, "ping");
        headers.put(PinnedWebhookTransport.BOT_ID_HEADER, botId.toString());
        headers.put(PinnedWebhookTransport.DELIVERY_HEADER, UUID.randomUUID().toString());
        headers.put(PinnedWebhookTransport.ATTEMPT_HEADER, "1");
        headers.put(PinnedWebhookTransport.TIMESTAMP_HEADER, timestamp);
        headers.put(PinnedWebhookTransport.SIGNATURE_HEADER, signature);
        PinnedWebhookTransport.DeliveryOutcome outcome =
                transport.deliver(target.url(), secret.get(), body, headers, () -> false);
        return new WebhookTestResultDto(
                outcome.success(),
                outcome.statusCode(),
                outcome.success() ? null : outcome.errorCode(),
                outcome.durationMs(),
                Instant.now());
    }

    // -------------------------------------------------------------- Bot API

    public boolean setBotWebhook(UUID botId, long credentialGeneration, BotWebhookInput input) {
        if (input == null) {
            throw validation("Request body is required", "body");
        }
        if (input.url() == null) {
            throw validation("url is required", "url");
        }
        if (input.url().isEmpty()) {
            if (input.secretToken() != null
                    && !WebhookSecretCipher.isValidSecret(input.secretToken())) {
                throw invalidSecret(SECRET_FIELD_BOT);
            }
            return Boolean.TRUE.equals(inTransaction(() -> {
                lockApiBot(botId, credentialGeneration, true);
                deleteWebhookAfterLock(botId, input.dropPendingUpdates());
                return true;
            }));
        }
        String secret = input.secretToken();
        boolean replace = secret != null;
        if (replace && !WebhookSecretCipher.isValidSecret(secret)) {
            throw invalidSecret(SECRET_FIELD_BOT);
        }
        // Verify active API bot before key checks and resolve DNS outside any transaction.
        inTransaction(() -> {
            lockApiBot(botId, credentialGeneration, false);
            return null;
        });
        requireEncryptionKey();
        String canonicalUrl = resolveWebhookUrl(input.url());

        return Boolean.TRUE.equals(inTransaction(() -> {
            lockApiBot(botId, credentialGeneration, true);
            BotDeliveryRepository.WebhookConfig config = deliveries.lockWebhookConfig(botId);
            installWebhook(botId, canonicalUrl,
                    replace ? SecretAction.REPLACE : SecretAction.KEEP,
                    secret, config, input.dropPendingUpdates(), SECRET_FIELD_BOT);
            return true;
        }));
    }

    @Transactional
    public boolean deleteBotWebhook(UUID botId, long credentialGeneration,
                                    boolean dropPendingUpdates) {
        lockApiBot(botId, credentialGeneration, true);
        deleteWebhookAfterLock(botId, dropPendingUpdates);
        return true;
    }

    @Transactional
    public DeliveryDto getBotWebhookInfo(UUID botId, long credentialGeneration) {
        lockApiBot(botId, credentialGeneration, false);
        return currentDeliveryDto(botId, 0L);
    }

    // ------------------------------------------------------------ mutations

    private void installWebhook(UUID botId, String canonicalUrl, SecretAction action, String secret,
                                BotDeliveryRepository.WebhookConfig config, boolean dropPendingUpdates,
                                String secretField) {
        switch (action) {
            case REPLACE -> {
                WebhookSecretCipher.EncryptedSecret encrypted;
                try {
                    encrypted = cipher.encrypt(botId, secret);
                } catch (WebhookSecretCipher.KeyUnavailableException unavailable) {
                    throw keyMissing();
                }
                deliveries.writeWebhookConfigWithSecret(botId, canonicalUrl,
                        encrypted.ciphertext(), encrypted.nonce(), encrypted.keyVersion());
            }
            case KEEP -> {
                requireExistingSecret(config, secretField);
                deliveries.writeWebhookConfigKeepSecret(botId, canonicalUrl);
            }
            case CLEAR -> {
                requireExistingSecret(config, secretField);
                deliveries.writeWebhookConfigWithoutSecret(botId, canonicalUrl);
            }
        }
        deliveries.bumpDeliveryGeneration(botId);
        tokens.fenceDeliveryLeases(botId);
        updates.resetBackoff(botId);
        if (dropPendingUpdates) {
            updates.dropPending(botId, DROP_REASON_CONFIG);
        }
    }

    private DeliveryDto deleteWebhookAfterLock(UUID botId, boolean dropPendingUpdates) {
        deliveries.lockWebhookConfig(botId);
        deliveries.clearWebhookConfig(botId);
        deliveries.bumpDeliveryGeneration(botId);
        tokens.fenceDeliveryLeases(botId);
        updates.resetBackoff(botId);
        if (dropPendingUpdates) {
            updates.dropPending(botId, DROP_REASON_DELETED);
        }
        return currentDeliveryDto(botId, 0L);
    }

    private void requireExistingSecret(BotDeliveryRepository.WebhookConfig config,
                                       String secretField) {
        if (!config.secretConfigured()) {
            throw validation("Webhook secret is required for the first configuration", secretField);
        }
    }

    // ---------------------------------------------------------- validation

    private static SecretAction parseSecretAction(String raw) {
        if (raw == null) {
            throw validation("secretAction is required", "secretAction");
        }
        try {
            return SecretAction.valueOf(raw);
        } catch (IllegalArgumentException invalid) {
            throw validation("secretAction must be KEEP, REPLACE or CLEAR", "secretAction");
        }
    }

    private static String validateSecretForAction(SecretAction action, String secretToken,
                                                  String field) {
        if (action == SecretAction.REPLACE) {
            if (!WebhookSecretCipher.isValidSecret(secretToken)) {
                throw invalidSecret(field);
            }
            return secretToken;
        }
        if (secretToken != null) {
            throw validation("Secret must be omitted unless replacing it", field);
        }
        return null;
    }

    private static ApiException invalidSecret(String field) {
        return validation("Webhook secret must match [A-Za-z0-9_-]{1,256}", field);
    }

    private String resolveWebhookUrl(String url) {
        try {
            WebhookDestinationPolicy.PinnedDestination destination = destinationPolicy.resolve(url);
            return destination.canonicalUri().toString();
        } catch (WebhookDestinationPolicy.InvalidDestinationException invalid) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Webhook URL is invalid",
                    Map.of("field", "url", "reason", invalid.code()));
        }
    }

    private void requireEncryptionKey() {
        if (!cipher.isKeyAvailable()) {
            throw keyMissing();
        }
    }

    private static ApiException keyMissing() {
        return ApiException.of(ApiErrorCode.BOT_WEBHOOK_KEY_MISSING,
                "Webhook secret encryption is not configured");
    }

    private static ApiException validation(String message, String field) {
        return ApiException.of(ApiErrorCode.VALIDATION_FAILED, message, Map.of("field", field));
    }

    // ----------------------------------------------------------- lock/recheck

    private void lockUsers(Collection<UUID> ids, boolean write) {
        List<UUID> sorted = ids.stream().filter(Objects::nonNull).distinct().sorted().toList();
        if (sorted.isEmpty()) {
            return;
        }
        String placeholders = String.join(",", Collections.nCopies(sorted.size(), "?"));
        String sql = "SELECT id FROM users WHERE id IN (" + placeholders + ") ORDER BY id FOR "
                + (write ? "NO KEY UPDATE" : "SHARE");
        jdbc.query(sql, (java.sql.ResultSet rs) -> {
        }, sorted.toArray());
    }

    private void requireActiveHumanOwner(UUID ownerId) {
        List<OwnerState> rows = jdbc.query("""
                SELECT account_kind, deleted_at IS NOT NULL AS deleted,
                       suspended_at IS NOT NULL AS suspended
                FROM users WHERE id = ?
                """, (rs, rowNum) -> new OwnerState(
                rs.getString("account_kind"), rs.getBoolean("deleted"),
                rs.getBoolean("suspended")), ownerId);
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.TOKEN_INVALID, "Access token is not valid");
        }
        OwnerState state = rows.getFirst();
        if (state.deleted()) {
            throw ApiException.of(ApiErrorCode.TOKEN_INVALID, "Access token is not valid");
        }
        if (!"HUMAN".equals(state.accountKind()) || state.suspended()) {
            throw ApiException.of(ApiErrorCode.ACCOUNT_SUSPENDED, "Account is suspended");
        }
    }

    private void requireOwnedBotExists(UUID ownerId, UUID botId) {
        if (ownerId == null || botId == null) {
            throw ApiException.of(ApiErrorCode.BOT_NOT_FOUND, "Bot not found");
        }
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM bots
                WHERE id = ? AND owner_id = ? AND kind = 'EXTERNAL' AND deleted_at IS NULL
                """, Integer.class, botId, ownerId);
        if (count == null || count == 0) {
            throw ApiException.of(ApiErrorCode.BOT_NOT_FOUND, "Bot not found");
        }
    }

    private void lockOwnedBotForUpdate(UUID ownerId, UUID botId) {
        List<UUID> rows = jdbc.query("""
                SELECT b.id FROM bots b
                WHERE b.id = ? AND b.owner_id = ? AND b.kind = 'EXTERNAL'
                  AND b.deleted_at IS NULL
                FOR UPDATE OF b
                """, (rs, rowNum) -> rs.getObject("id", UUID.class), botId, ownerId);
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.BOT_NOT_FOUND, "Bot not found");
        }
    }

    private void lockApiBot(UUID botId, long expectedCredentialGeneration, boolean write) {
        if (botId == null) {
            throw ApiException.of(ApiErrorCode.BOT_TOKEN_INVALID, "Bot token is not valid");
        }
        List<UUID> ownerIds = jdbc.query("SELECT owner_id FROM bots WHERE id = ?",
                (rs, rowNum) -> rs.getObject("owner_id", UUID.class), botId);
        UUID ownerId = ownerIds.isEmpty() ? null : ownerIds.getFirst();
        List<UUID> ids = new ArrayList<>();
        ids.add(botId);
        if (ownerId != null) {
            ids.add(ownerId);
        }
        lockUsers(ids, write);
        String lockClause = write ? "FOR UPDATE OF b" : "FOR SHARE OF b";
        List<ApiBotRow> rows = jdbc.query("""
                SELECT b.kind, b.enabled, b.deleted_at IS NOT NULL AS deleted,
                       (b.token_hash IS NOT NULL) AS token_active, b.credential_generation,
                       b.owner_id, o.account_kind AS owner_kind,
                       o.deleted_at IS NOT NULL AS owner_deleted,
                       o.suspended_at IS NOT NULL AS owner_suspended
                FROM bots b
                LEFT JOIN users o ON o.id = b.owner_id
                WHERE b.id = ?
                """ + lockClause, (rs, rowNum) -> new ApiBotRow(
                rs.getString("kind"), rs.getBoolean("enabled"), rs.getBoolean("deleted"),
                rs.getBoolean("token_active"), rs.getLong("credential_generation"),
                rs.getObject("owner_id", UUID.class), rs.getString("owner_kind"),
                rs.getBoolean("owner_deleted"), rs.getBoolean("owner_suspended")), botId);
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.BOT_TOKEN_INVALID, "Bot token is not valid");
        }
        ApiBotRow row = rows.getFirst();
        if (!"EXTERNAL".equals(row.kind()) || row.deleted() || !row.tokenActive()
                || row.credentialGeneration() != expectedCredentialGeneration) {
            throw ApiException.of(ApiErrorCode.BOT_TOKEN_INVALID, "Bot token is not valid");
        }
        if (!row.enabled() || row.ownerId() == null || !"HUMAN".equals(row.ownerKind())
                || row.ownerDeleted() || row.ownerSuspended()) {
            throw ApiException.of(ApiErrorCode.BOT_UNAVAILABLE, "Bot is unavailable");
        }
    }

    private <T> T inTransaction(Supplier<T> action) {
        return transactions == null
                ? action.get()
                : transactions.execute(status -> action.get());
    }

    private DeliveryDto currentDeliveryDto(UUID botId, long fallbackGeneration) {
        BotRegistryRepository.DeliverySnapshot snapshot = registry.currentDelivery(botId)
                .orElse(new BotRegistryRepository.DeliverySnapshot(
                        "POLLING", null, false, 0, 0, null, null, null, null,
                        fallbackGeneration));
        return new DeliveryDto(
                snapshot.mode(), snapshot.url(), snapshot.secretConfigured(),
                snapshot.pendingUpdateCount(), snapshot.inFlightCount(),
                snapshot.lastSuccessAt(), snapshot.lastErrorAt(),
                snapshot.lastErrorCode(), snapshot.nextRetryAt(), snapshot.generation());
    }
}
