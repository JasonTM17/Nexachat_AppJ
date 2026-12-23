package com.nexachat.admin;

import com.nexachat.summary.SafetyConsentLock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public class SafetySignalRepository {
    public record Signal(String category, UUID reference) {}

    private static final String ELIGIBLE = """
             AND m.deleted_at IS NULL AND NOT m.peer_suppressed AND m.encryption IS NULL
             AND m.type = 'TEXT' AND m.content IS NOT NULL
             AND (m.expires_at IS NULL OR m.expires_at > now())
             AND NOT EXISTS (SELECT 1 FROM conversations c WHERE c.id = m.conversation_id AND c.e2ee_enabled)
             AND NOT EXISTS (SELECT 1 FROM conversation_ai_opt_outs o
                             WHERE o.conversation_id = m.conversation_id AND o.user_id = m.sender_id)
            """;
    private final JdbcTemplate jdbc;

    public SafetySignalRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Recheck the exact message revision at write time. A retry cannot refresh the TTL. */
    @Transactional
    public int record(AlertScanQueue.ScanTask task, String category) {
        if (!SafetyConsentLock.tryScan(jdbc, task.conversationId(), task.senderId())) return 0;
        return jdbc.update("""
                INSERT INTO safety_signals(message_id, category, edited_at)
                SELECT m.id, ?, m.edited_at FROM messages m
                WHERE m.id = ? AND m.conversation_id = ? AND m.sender_id = ? AND m.content = ?
                """ + ELIGIBLE + """
                ON CONFLICT (message_id) DO UPDATE
                SET category = excluded.category, edited_at = excluded.edited_at,
                    created_at = now(), reference = excluded.reference
                WHERE safety_signals.edited_at IS DISTINCT FROM excluded.edited_at
                """, category, task.messageId(), task.conversationId(), task.senderId(), task.content());
    }

    public List<Signal> recent() {
        return jdbc.query("""
                SELECT s.category, s.reference FROM safety_signals s JOIN messages m ON s.message_id = m.id
                WHERE s.created_at > now() - interval '7 days'
                  AND s.edited_at IS NOT DISTINCT FROM m.edited_at
                """ + ELIGIBLE + """
                ORDER BY s.created_at DESC, s.reference LIMIT 50
                """, (rs, row) -> new Signal(rs.getString(1), rs.getObject(2, UUID.class)));
    }

    @Scheduled(initialDelay = 3600000, fixedDelay = 3600000)
    public void expire() {
        jdbc.update("DELETE FROM safety_signals WHERE created_at <= now() - interval '7 days'");
    }
}
