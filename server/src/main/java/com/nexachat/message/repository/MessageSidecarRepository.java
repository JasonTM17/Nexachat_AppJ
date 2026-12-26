package com.nexachat.message.repository;

import com.nexachat.message.dto.MessageE2eeRow;
import com.nexachat.message.dto.MessageMentionResponse;
import com.nexachat.message.dto.MessageSidecarSnapshot;
import com.nexachat.message.dto.MessageSidecarSnapshot.AttachmentRow;
import com.nexachat.message.dto.ReactionRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Repository;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Single-statement page hydration for message sidecars (attachments, reactions,
 * mentions, E2EE rows). Only read-only page paths use this; single-message write
 * paths keep the entity repositories so pending JPA attachment bindings flush
 * before assembly.
 */
@Repository
public class MessageSidecarRepository {

    private static final String SIDECAR_SQL = """
            WITH page_ids AS (
                SELECT unnest(?::uuid[]) AS id
            )
            SELECT sidecars.kind, sidecars.message_id, sidecars.id, sidecars.storage_key,
                   sidecars.original_name, sidecars.mime_type, sidecars.size_bytes,
                   sidecars.width, sidecars.height, sidecars.duration_ms, sidecars.blur_hash,
                   sidecars.user_id, sidecars.emoji, sidecars.mention_offset, sidecars.mention_length,
                   sidecars.encryption, sidecars.e2ee_envelopes
            FROM (
                SELECT 'ATTACHMENT' AS kind, 1 AS kind_order, a.message_id, a.id AS id,
                       a.storage_key::text AS storage_key, a.original_name::text AS original_name,
                       a.mime_type::text AS mime_type, a.size_bytes, a.width, a.height, a.duration_ms,
                       a.blur_hash::text AS blur_hash, NULL::uuid AS user_id, NULL::text AS emoji,
                       NULL::int AS mention_offset, NULL::int AS mention_length,
                       NULL::text AS encryption, NULL::text AS e2ee_envelopes,
                       a.created_at AS order_time, a.id AS order_id
                FROM message_attachments a
                JOIN page_ids p ON p.id = a.message_id
                UNION ALL
                SELECT 'REACTION', 2, r.message_id, NULL,
                       NULL, NULL, NULL, NULL::bigint, NULL::int, NULL::int, NULL::int,
                       NULL, r.user_id, r.emoji::text, NULL, NULL, NULL, NULL, NULL, NULL
                FROM message_reactions r
                JOIN page_ids p ON p.id = r.message_id
                UNION ALL
                SELECT 'MENTION', 3, mm.message_id, NULL,
                       NULL, NULL, NULL, NULL::bigint, NULL::int, NULL::int, NULL::int,
                       NULL, mm.user_id, NULL, mm.mention_offset, mm.mention_length, NULL, NULL, NULL, NULL
                FROM message_mentions mm
                JOIN page_ids p ON p.id = mm.message_id
                UNION ALL
                SELECT 'E2EE', 4, msg.id, NULL,
                       NULL, NULL, NULL, NULL::bigint, NULL::int, NULL::int, NULL::int,
                       NULL, NULL::uuid, NULL, NULL, NULL, msg.encryption::text, msg.e2ee_envelopes::text, NULL, NULL
                FROM messages msg
                JOIN page_ids p ON p.id = msg.id
                WHERE msg.encryption IS NOT NULL
            ) sidecars
            ORDER BY sidecars.kind_order, sidecars.message_id,
                     CASE WHEN sidecars.kind = 'ATTACHMENT' THEN sidecars.order_time END NULLS LAST,
                     CASE WHEN sidecars.kind = 'MENTION' THEN sidecars.mention_offset END NULLS LAST,
                     sidecars.order_id NULLS LAST,
                     sidecars.user_id NULLS LAST
            """;

    private final JdbcTemplate jdbcTemplate;

    public MessageSidecarRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public MessageSidecarSnapshot load(Collection<UUID> messageIds) {
        if (messageIds == null || messageIds.isEmpty()) {
            return MessageSidecarSnapshot.EMPTY;
        }
        List<UUID> ids = messageIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return MessageSidecarSnapshot.EMPTY;
        }
        return jdbcTemplate.query(SIDECAR_SQL, statement -> setUuidArray(statement, ids),
                (ResultSetExtractor<MessageSidecarSnapshot>) rows -> {
                    Map<UUID, List<AttachmentRow>> attachmentsByMessage = new HashMap<>();
                    List<ReactionRow> reactions = new ArrayList<>();
                    Map<UUID, List<MessageMentionResponse>> mentionsByMessage = new LinkedHashMap<>();
                    Map<UUID, MessageE2eeRow> e2eeByMessage = new HashMap<>();
                    while (rows.next()) {
                        UUID messageId = rows.getObject("message_id", UUID.class);
                        switch (rows.getString("kind")) {
                            case "ATTACHMENT" -> attachmentsByMessage
                                    .computeIfAbsent(messageId, ignored -> new ArrayList<>())
                                    .add(new AttachmentRow(
                                            messageId,
                                            rows.getObject("id", UUID.class),
                                            rows.getString("storage_key"),
                                            rows.getString("original_name"),
                                            rows.getString("mime_type"),
                                            rows.getLong("size_bytes"),
                                            rows.getObject("width", Integer.class),
                                            rows.getObject("height", Integer.class),
                                            rows.getObject("duration_ms", Integer.class),
                                            rows.getString("blur_hash")));
                            case "REACTION" -> reactions.add(new ReactionRow(
                                    messageId,
                                    rows.getObject("user_id", UUID.class),
                                    rows.getString("emoji")));
                            case "MENTION" -> mentionsByMessage
                                    .computeIfAbsent(messageId, ignored -> new ArrayList<>())
                                    .add(new MessageMentionResponse(
                                            rows.getObject("user_id", UUID.class),
                                            rows.getInt("mention_offset"),
                                            rows.getInt("mention_length")));
                            case "E2EE" -> e2eeByMessage.put(messageId, new MessageE2eeRow(
                                    messageId,
                                    rows.getString("encryption"),
                                    rows.getString("e2ee_envelopes")));
                            default -> {
                                // Unknown discriminator: ignore defensively.
                            }
                        }
                    }
                    return new MessageSidecarSnapshot(
                            attachmentsByMessage, reactions, mentionsByMessage, e2eeByMessage);
                });
    }

    private static void setUuidArray(PreparedStatement statement, List<UUID> ids) throws SQLException {
        statement.setArray(1, statement.getConnection().createArrayOf("uuid", ids.toArray(UUID[]::new)));
    }
}
