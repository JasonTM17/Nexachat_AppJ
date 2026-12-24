package com.nexachat.translate.repository;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
/**
 * Read-through cache for generated translations (V37). The key folds in the
 * message's sync revision and the caller's prompt scope, so message edits
 * and scope changes make old rows unreachable without a backfill. The
 * invalidation listener still deletes eagerly on edit/recall so recalled
 * text never lingers in the cache.
 */
@Repository
@Profile("!test")
public class TranslationCacheRepository {

    private static final int EXPIRED_SWEEP_BATCH = 50;

    private static final String HIT_SQL = """
            SELECT translated_text, source_lang, model, provider
            FROM message_translations
            WHERE message_id = ? AND change_version = ? AND target_lang = ?
              AND glossary_hash = ? AND expires_at > now()
            """;

    private final JdbcTemplate jdbcTemplate;

    public TranslationCacheRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<CacheEntry> find(UUID messageId, long changeVersion,
                                     String targetLang, String scopeHash) {
        List<CacheEntry> entries = jdbcTemplate.query(
                HIT_SQL,
                (rs, rowNum) -> new CacheEntry(
                        rs.getString("translated_text"),
                        rs.getString("source_lang"),
                        rs.getString("model"),
                        rs.getString("provider")),
                messageId, changeVersion, targetLang, scopeHash);
        return entries.stream().findFirst();
    }

    /**
     * Insert-or-replace plus per-message language cap. The cap keeps the
     * newest {@code maxLangsPerMessage} rows of the current revision; older
     * revisions are removed wholesale because the invalidation listener may
     * have already deleted them.
     *
     * <p>Lock the same message row as edit and recall before writing the cache.
     * An earlier revision cannot upsert or trim after a mutation commits.
     * The lock and cache changes share this short transaction, after the
     * provider call has finished.
     *
     * @return whether the source was still current and the translation saved
     */
    @Transactional
    public boolean save(UUID messageId, long changeVersion, String targetLang,
                        String scopeHash, CacheEntry entry, Instant expiresAt,
                        int maxLangsPerMessage) {
        return saveInternal(messageId, changeVersion, targetLang, scopeHash,
                entry, expiresAt, maxLangsPerMessage, null, 0L);
    }

    /** Atomic cache save gated on message, conversation, viewer membership/admission, opt-out, and viewer consent epoch. */
    @Transactional
    public boolean save(UUID messageId, long changeVersion, String targetLang,
                        String scopeHash, CacheEntry entry, Instant expiresAt,
                        int maxLangsPerMessage, UUID viewerId, long consentEpoch) {
        return saveInternal(messageId, changeVersion, targetLang, scopeHash,
                entry, expiresAt, maxLangsPerMessage, viewerId, consentEpoch);
    }

    private boolean saveInternal(UUID messageId, long changeVersion, String targetLang,
                                 String scopeHash, CacheEntry entry, Instant expiresAt,
                                 int maxLangsPerMessage, UUID viewerId, long consentEpoch) {
        OffsetDateTime expiry = OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC);
        int saved;
        if (viewerId != null) {
            saved = jdbcTemplate.update("""
                    WITH source_message AS MATERIALIZED (
                        SELECT m.id, m.change_version, m.expires_at
                        FROM messages m
                        JOIN conversations c ON c.id = m.conversation_id
                        JOIN users u ON u.id = ?
                        JOIN conversation_members cm
                          ON cm.conversation_id = m.conversation_id
                         AND cm.user_id = u.id
                         AND m.created_at >= cm.joined_at
                        WHERE m.id = ?
                          AND m.change_version = ?
                          AND m.deleted_at IS NULL
                          AND (NOT m.peer_suppressed OR m.sender_id = u.id)
                          AND m.encryption IS NULL
                          AND NOT c.e2ee_enabled
                          AND u.ai_summary_consent = TRUE
                          AND u.ai_summary_consent_epoch = ?
                          AND NOT EXISTS (
                              SELECT 1 FROM conversation_ai_opt_outs o
                              WHERE o.conversation_id = m.conversation_id
                                AND o.user_id = m.sender_id
                          )
                        FOR NO KEY UPDATE OF m
                    )
                    INSERT INTO message_translations
                        (message_id, change_version, target_lang, glossary_hash,
                         source_lang, translated_text, model, provider, expires_at)
                    SELECT id, change_version, ?, ?, ?, ?, ?, ?, ?
                    FROM source_message
                    WHERE expires_at IS NULL OR expires_at > clock_timestamp()
                    ON CONFLICT (message_id, change_version, target_lang, glossary_hash)
                    DO UPDATE SET translated_text = EXCLUDED.translated_text,
                                  source_lang = EXCLUDED.source_lang,
                                  model = EXCLUDED.model,
                                  provider = EXCLUDED.provider,
                                  created_at = now(),
                                  expires_at = EXCLUDED.expires_at
                    """,
                    viewerId, messageId, changeVersion, consentEpoch,
                    targetLang, scopeHash, entry.sourceLang(), entry.translatedText(),
                    entry.model(), entry.provider(), expiry);
        } else {
            saved = jdbcTemplate.update("""
                    WITH source_message AS MATERIALIZED (
                        SELECT m.id, m.change_version, m.expires_at
                        FROM messages m
                        JOIN conversations c ON c.id = m.conversation_id
                        WHERE m.id = ?
                          AND m.change_version = ?
                          AND m.deleted_at IS NULL
                          AND NOT m.peer_suppressed
                          AND m.encryption IS NULL
                          AND NOT c.e2ee_enabled
                          AND NOT EXISTS (
                              SELECT 1 FROM conversation_ai_opt_outs o
                              WHERE o.conversation_id = m.conversation_id
                                AND o.user_id = m.sender_id
                          )
                        FOR NO KEY UPDATE OF m
                    )
                    INSERT INTO message_translations
                        (message_id, change_version, target_lang, glossary_hash,
                         source_lang, translated_text, model, provider, expires_at)
                    SELECT id, change_version, ?, ?, ?, ?, ?, ?, ?
                    FROM source_message
                    WHERE expires_at IS NULL OR expires_at > clock_timestamp()
                    ON CONFLICT (message_id, change_version, target_lang, glossary_hash)
                    DO UPDATE SET translated_text = EXCLUDED.translated_text,
                                  source_lang = EXCLUDED.source_lang,
                                  model = EXCLUDED.model,
                                  provider = EXCLUDED.provider,
                                  created_at = now(),
                                  expires_at = EXCLUDED.expires_at
                    """,
                    messageId, changeVersion, targetLang, scopeHash,
                    entry.sourceLang(), entry.translatedText(), entry.model(), entry.provider(),
                    expiry);
        }
        if (saved == 0) {
            return false;
        }
        jdbcTemplate.update("""
                DELETE FROM message_translations t
                WHERE t.message_id = ?
                  AND (t.change_version <> ?
                       OR (t.change_version, t.target_lang, t.glossary_hash) NOT IN (
                           SELECT change_version, target_lang, glossary_hash
                           FROM message_translations
                           WHERE message_id = ? AND change_version = ?
                           ORDER BY created_at DESC
                           LIMIT ?
                       ))
                """,
                messageId, changeVersion, messageId, changeVersion, maxLangsPerMessage);
        purgeExpiredBatch();
        return true;
    }

    /** Drops every cached translation of one message (edit, recall, opt-out). */
    public void deleteByMessageId(UUID messageId) {
        jdbcTemplate.update("DELETE FROM message_translations WHERE message_id = ?", messageId);
    }

    /**
     * Drops one exact cache row. Used when a result stored by this request is
     * refused by the post-save scope check, so only the just-written row is
     * removed and other viewers' or languages' entries stay intact.
     */
    @Transactional
    public void delete(UUID messageId, long changeVersion, String targetLang, String scopeHash) {
        jdbcTemplate.update("""
                DELETE FROM message_translations
                WHERE message_id = ? AND change_version = ? AND target_lang = ? AND glossary_hash = ?
                """, messageId, changeVersion, targetLang, scopeHash);
    }

    /**
     * Bounded sweep of expired rows, run on each cache write so the TTL is
     * enforced without a dedicated scheduler (which would wake a scaled-to-zero
     * database on its own).
     */
    private void purgeExpiredBatch() {
        jdbcTemplate.update("""
                DELETE FROM message_translations
                WHERE ctid IN (
                    SELECT ctid FROM message_translations
                    WHERE expires_at <= now()
                    LIMIT ?
                )
                """, EXPIRED_SWEEP_BATCH);
    }

    public record CacheEntry(String translatedText, String sourceLang,
                             String model, String provider) {
    }
}
