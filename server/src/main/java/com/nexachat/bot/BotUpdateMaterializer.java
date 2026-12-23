package com.nexachat.bot;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.UserRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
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

    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final BotSourceAdmission admission;

    public BotUpdateMaterializer(JdbcTemplate jdbc, UserRepository users,
                                 BotSourceAdmission admission) {
        this.jdbc = jdbc;
        this.users = users;
        this.admission = admission;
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
        BotCommands.ParsedCommand parsed = BotCommands.parse(capability.sourceText()).orElse(null);
        MaterializedUpdate update = new MaterializedUpdate(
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
        return new MaterializeResult(update, null, null);
    }

    private static MaterializeResult invalid(ApiErrorCode code, String message) {
        return new MaterializeResult(null, code, message);
    }
}
