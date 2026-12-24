package com.nexachat.bot.service;


import com.nexachat.bot.support.BotCommands;
import com.nexachat.bot.repository.BotDeliveryRepository;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.repository.UserRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Fresh locked publication admission for an already queued update (used by
 * poll selection and the webhook worker after bounded DNS preparation).
 *
 * <p>Only the parents of the one update are captured and locked: sorted user
 * parents FOR SHARE -> bot row FOR SHARE -> conversation FOR SHARE. No install
 * set expansion happens and no HTTP or long wait occurs inside this
 * transaction. The stored queue row is references/revision/epochs only; the
 * minimal wire update fields are reconstructed only after these current
 * guards pass.</p>
 *
 * <p>The webhook admission additionally fences the current claim lease and
 * claim generation, the authoritative delivery generation, the current
 * WEBHOOK mode/URL/encrypted secret pair and the expected credential
 * generation. A policy/source/chat change committed before admission is
 * classified as a fenced drop or retry, while a stale lease/generation is
 * left untouched so an old worker can never consume a newer generation.</p>
 */
@Component
public class BotUpdateMaterializer {

    /** Minimal Update payload fields reconstructed from current authoritative state. */
    public record MaterializedUpdate(long updateId, UUID botId, UUID sourceMessageId,
                                     UUID conversationId, String chatType, UUID senderId,
                                     String senderDisplayName, String text, Instant date,
                                     String commandName, String targetUsername,
                                     String arguments, Instant expiresAt,
                                     UUID installationEpoch, UUID requesterMembershipEpoch,
                                     long sourceRevision) {
    }

    public record MaterializeResult(MaterializedUpdate update, ApiErrorCode error,
                                    String message) {
        public boolean valid() {
            return update != null;
        }
    }

    public enum WebhookAdmissionState {
        ADMITTED,
        DROPPED,
        RETRY,
        STALE
    }

    /** Result of fresh locked webhook publication admission after DNS preparation. */
    public record WebhookAdmission(WebhookAdmissionState state, MaterializedUpdate update,
                                   String url, byte[] secretCiphertext, byte[] secretNonce,
                                   int secretKeyVersion, long deliveryGeneration,
                                   String reason, ApiErrorCode error) {
        public WebhookAdmission {
            secretCiphertext = secretCiphertext == null ? null : secretCiphertext.clone();
            secretNonce = secretNonce == null ? null : secretNonce.clone();
        }

        @Override
        public byte[] secretCiphertext() {
            return secretCiphertext == null ? null : secretCiphertext.clone();
        }

        @Override
        public byte[] secretNonce() {
            return secretNonce == null ? null : secretNonce.clone();
        }

        @Override
        public String toString() {
            return "WebhookAdmission[state=" + state + ", update=" + update
                    + ", url=" + url + ", secret=<redacted>, deliveryGeneration="
                    + deliveryGeneration + ", reason=" + reason + ", error=" + error + "]";
        }
    }

    private record LeaseRow(String state, UUID leaseId, long claimGeneration, boolean live) {
    }

    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final BotSourceAdmission admission;
    private final BotDeliveryRepository deliveries;

    public BotUpdateMaterializer(JdbcTemplate jdbc, UserRepository users,
                                 BotSourceAdmission admission,
                                 BotDeliveryRepository deliveries) {
        this.jdbc = jdbc;
        this.users = users;
        this.admission = admission;
        this.deliveries = deliveries;
    }

    @Transactional
    public MaterializeResult materialize(UUID botId, long updateId) {
        if (botId == null) {
            return invalid(ApiErrorCode.BOT_SOURCE_NOT_FOUND, "Bot update not found");
        }
        BotSourceAdmission.ReplyCapture capture = admission.captureReplyParents(botId, updateId);
        if (capture == null) {
            return invalid(ApiErrorCode.BOT_SOURCE_NOT_FOUND, "Bot update not found");
        }
        users.lockForShareSorted(capture.parentUserIds());
        admission.lockBotForShare(botId);
        List<UUID> conversations = jdbc.query("""
                SELECT id FROM conversations WHERE id = ? FOR SHARE
                """, (rs, rowNum) -> rs.getObject("id", UUID.class), capture.conversationId());
        if (conversations.isEmpty()) {
            return invalid(ApiErrorCode.BOT_CHAT_UNAVAILABLE, "Chat is not available");
        }
        BotSourceAdmission.ReplyCapability capability;
        try {
            capability = admission.validateReplyCapability(botId, null, updateId,
                    capture.conversationId(), capture.sourceMessageId());
        } catch (ApiException rejected) {
            return new MaterializeResult(null, rejected.getCode(), rejected.getMessage());
        }
        return new MaterializeResult(toUpdate(updateId, botId, capability), null, null);
    }

    /**
     * Bounded non-locking parent capture for the webhook worker before DNS
     * preparation. The returned sorted parent set is later locked without any
     * expansion or discovery of newly committed parents.
     */
    public BotSourceAdmission.ReplyCapture captureWebhookParents(UUID botId, long updateId) {
        if (botId == null) {
            return null;
        }
        return admission.captureReplyParents(botId, updateId);
    }

    /**
     * Fresh locked webhook publication admission. Locks only the captured
     * users (sorted FOR SHARE) -> bot row (FOR SHARE) -> delivery row (FOR
     * SHARE) -> conversation (FOR SHARE), then fences the current claim lease,
     * claim generation, delivery generation, WEBHOOK config/secret and current
     * source/owner/token/install/member/privacy capability. No HTTP or long
     * wait happens here and no new parent is ever locked after capture.
     */
    @Transactional
    public WebhookAdmission admitWebhook(UUID botId, long updateId,
                                         BotSourceAdmission.ReplyCapture captured,
                                         UUID leaseId, long claimGeneration,
                                         long expectedCredentialGeneration,
                                         long expectedDeliveryGeneration) {
        if (botId == null || captured == null || leaseId == null
                || !botId.equals(captured.botId()) || captured.updateId() != updateId) {
            return stale();
        }
        BotSourceAdmission.ReplyCapture current = admission.captureReplyParents(botId, updateId);
        if (current == null) {
            return stale();
        }
        if (!sameCapture(current, captured)) {
            return retry("CAPTURE_CHANGED", null);
        }

        users.lockForShareSorted(captured.parentUserIds());
        admission.lockBotForShare(botId);

        List<LeaseRow> leases = jdbc.query("""
                SELECT state, lease_id, claim_generation, (expires_at > now()) AS live
                FROM bot_updates
                WHERE bot_id = ? AND update_id = ?
                FOR SHARE
                """, (rs, rowNum) -> new LeaseRow(
                rs.getString("state"),
                rs.getObject("lease_id", UUID.class),
                rs.getLong("claim_generation"),
                rs.getBoolean("live")), botId, updateId);
        if (leases.isEmpty()) {
            return stale();
        }
        LeaseRow lease = leases.getFirst();
        if (!"CLAIMED".equals(lease.state()) || !lease.live()
                || !leaseId.equals(lease.leaseId())
                || lease.claimGeneration() != claimGeneration) {
            return stale();
        }

        List<Long> generations = jdbc.query("""
                SELECT delivery_generation FROM bots WHERE id = ?
                """, (rs, rowNum) -> rs.getLong("delivery_generation"), botId);
        if (generations.isEmpty() || generations.getFirst() != expectedDeliveryGeneration) {
            return stale();
        }
        Optional<BotDeliveryRepository.WebhookPublicationConfig> webhook =
                deliveries.currentWebhookForPublication(botId, expectedDeliveryGeneration);
        if (webhook.isEmpty()) {
            return stale();
        }

        List<UUID> conversations = jdbc.query("""
                SELECT id FROM conversations WHERE id = ? FOR SHARE
                """, (rs, rowNum) -> rs.getObject("id", UUID.class), captured.conversationId());
        if (conversations.isEmpty()) {
            return dropped("chat_unavailable", ApiErrorCode.BOT_CHAT_UNAVAILABLE);
        }

        // Post-lock revalidation of the bounded captured set without expansion.
        BotSourceAdmission.ReplyCapture afterLocks = admission.captureReplyParents(botId, updateId);
        if (afterLocks == null || !sameCapture(afterLocks, captured)) {
            return retry("CAPTURE_CHANGED", null);
        }

        BotSourceAdmission.ReplyCapability capability;
        try {
            capability = admission.validateReplyCapability(botId, expectedCredentialGeneration,
                    updateId, captured.conversationId(), captured.sourceMessageId());
        } catch (ApiException rejected) {
            ApiErrorCode code = rejected.getCode();
            if (code == ApiErrorCode.BOT_SOURCE_NOT_FOUND) {
                return dropped("source_ineligible", code);
            }
            if (code == ApiErrorCode.BOT_CHAT_UNAVAILABLE) {
                return dropped("chat_unavailable", code);
            }
            if (code == ApiErrorCode.BOT_TOKEN_INVALID) {
                return retry("TOKEN_INVALID", code);
            }
            if (code == ApiErrorCode.BOT_UNAVAILABLE) {
                return retry("BOT_UNAVAILABLE", code);
            }
            return retry("ADMISSION_REJECTED", code);
        }
        BotDeliveryRepository.WebhookPublicationConfig config = webhook.get();
        return new WebhookAdmission(WebhookAdmissionState.ADMITTED,
                toUpdate(updateId, botId, capability), config.url(),
                config.ciphertext(), config.nonce(), config.keyVersion(),
                expectedDeliveryGeneration, null, null);
    }

    private static MaterializedUpdate toUpdate(long updateId, UUID botId,
                                               BotSourceAdmission.ReplyCapability capability) {
        BotCommands.ParsedCommand parsed = BotCommands.parse(capability.sourceText()).orElse(null);
        return new MaterializedUpdate(
                updateId,
                botId,
                capability.sourceMessageId(),
                capability.conversationId(),
                "DIRECT".equals(capability.conversationType()) ? "direct" : "group",
                capability.sourceSenderId(),
                capability.sourceSenderDisplayName(),
                capability.sourceText(),
                capability.sourceCreatedAt(),
                parsed == null ? null : parsed.command(),
                parsed == null ? null : parsed.targetUsername(),
                parsed == null ? "" : parsed.arguments(),
                capability.updateExpiresAt(),
                capability.installationEpoch(),
                capability.requesterMembershipEpoch(),
                capability.sourceRevision());
    }

    private static boolean sameCapture(BotSourceAdmission.ReplyCapture left,
                                       BotSourceAdmission.ReplyCapture right) {
        return left.botId().equals(right.botId())
                && left.updateId() == right.updateId()
                && Objects.equals(left.conversationId(), right.conversationId())
                && Objects.equals(left.sourceMessageId(), right.sourceMessageId())
                && Objects.equals(left.sourceSenderId(), right.sourceSenderId())
                && Objects.equals(left.conversationType(), right.conversationType())
                && Objects.equals(left.directKey(), right.directKey())
                && left.parentUserIds().equals(right.parentUserIds());
    }

    private static WebhookAdmission stale() {
        return new WebhookAdmission(WebhookAdmissionState.STALE, null, null, null, null,
                0, 0, null, null);
    }

    private static WebhookAdmission dropped(String reason, ApiErrorCode error) {
        return new WebhookAdmission(WebhookAdmissionState.DROPPED, null, null, null, null,
                0, 0, reason, error);
    }

    private static WebhookAdmission retry(String reason, ApiErrorCode error) {
        return new WebhookAdmission(WebhookAdmissionState.RETRY, null, null, null, null,
                0, 0, reason, error);
    }

    private static MaterializeResult invalid(ApiErrorCode code, String message) {
        return new MaterializeResult(null, code, message);
    }
}
