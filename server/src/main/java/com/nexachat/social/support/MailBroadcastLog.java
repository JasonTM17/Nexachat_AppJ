package com.nexachat.social.support;

import com.nexachat.mail.model.AnnouncementEmailCategory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
/**
 * Persistence helper for aggregate email-broadcast delivery history
 * ({@code mail_broadcast_log}). Stores counts and release keys only — never
 * recipient addresses, display names, or message bodies.
 */
@Component
public class MailBroadcastLog {

    public record Entry(
            UUID id,
            String sourceType,
            String releaseKey,
            String category,
            Integer versionCode,
            String versionName,
            String status,
            int totalCount,
            int sentCount,
            int failedCount,
            int skippedCount,
            Instant startedAt,
            Instant completedAt
    ) {
    }

    private final JdbcTemplate jdbcTemplate;

    public MailBroadcastLog(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public UUID start(String sourceType,
                      String releaseKey,
                      AnnouncementEmailCategory category,
                      @Nullable Integer versionCode,
                      @Nullable String versionName,
                      int totalCount,
                      @Nullable UUID triggeredBy) {
        UUID id = UUID.randomUUID();
        String safeKey = truncate(releaseKey, 96);
        String safeVersion = truncate(versionName, 64);
        jdbcTemplate.update("""
                INSERT INTO mail_broadcast_log (
                    id, source_type, release_key, category, version_code, version_name,
                    status, total_count, triggered_by
                ) VALUES (?, ?, ?, ?, ?, ?, 'IN_PROGRESS', ?, ?)
                """,
                id,
                sourceType,
                safeKey,
                category.name(),
                versionCode,
                safeVersion,
                Math.max(0, totalCount),
                triggeredBy);
        return id;
    }

    public void finish(UUID id, String status, int sent, int failed, int skipped) {
        jdbcTemplate.update("""
                UPDATE mail_broadcast_log
                SET status = ?,
                    sent_count = ?,
                    failed_count = ?,
                    skipped_count = ?,
                    completed_at = now()
                WHERE id = ?
                """,
                status,
                Math.max(0, sent),
                Math.max(0, failed),
                Math.max(0, skipped),
                id);
    }

    public List<Entry> recent(int limit) {
        int bounded = Math.clamp(limit, 1, 20);
        return jdbcTemplate.query("""
                SELECT id, source_type, release_key, category, version_code, version_name,
                       status, total_count, sent_count, failed_count, skipped_count,
                       started_at, completed_at
                FROM mail_broadcast_log
                ORDER BY started_at DESC
                LIMIT ?
                """, (rs, rowNum) -> mapEntry(rs), bounded);
    }

    private static Entry mapEntry(ResultSet rs) throws SQLException {
        Integer versionCode = rs.getObject("version_code", Integer.class);
        return new Entry(
                rs.getObject("id", UUID.class),
                rs.getString("source_type"),
                rs.getString("release_key"),
                rs.getString("category"),
                versionCode,
                rs.getString("version_name"),
                rs.getString("status"),
                rs.getInt("total_count"),
                rs.getInt("sent_count"),
                rs.getInt("failed_count"),
                rs.getInt("skipped_count"),
                rs.getTimestamp("started_at").toInstant(),
                rs.getTimestamp("completed_at") == null ? null : rs.getTimestamp("completed_at").toInstant());
    }

    private static String truncate(@Nullable String value, int maxLen) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }
}
