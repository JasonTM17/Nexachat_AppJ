package com.nexachat.rag.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.model.SummaryLanguage;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import java.sql.Array;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.model.AskExtraction;
import com.nexachat.rag.model.AskProvenance;
import com.nexachat.rag.model.AskReason;
import com.nexachat.rag.model.RagCitation;
import com.nexachat.rag.support.RagHashes;
import com.nexachat.rag.support.RagMessageIndex;
import com.nexachat.rag.support.VectorCodec;
/**
 * Exact and semantic question cache. A cached answer is replayed only when the
 * cited messages still exist, are not deleted and their content hash matches
 * the hash recorded when the answer was cached.
 */
@Repository
@Profile("!test")
public class RagQuestionCache {

    private static final int SEMANTIC_SCAN_LIMIT = 200;
    private static final String CONVERSATION_LOCK_PREFIX = "rag-question-cache:";
    private static final String ANSWER_POLICY = "ask-grounding-v20:";
    private static final String NEGATIVE_CITED_HASH = RagHashes.sha256("rag-negative-cache");
    private static final String LIGHT_CONTEXT_SQL = """
            SELECT ai_context_version, ai_context_seq,
                   (now() >= CAST(? AS timestamptz)) AS expiry_passed
            FROM conversations WHERE id = ?
            """;
    private static final String LOCK_RESPONSE_SCOPE_SQL = """
            SELECT c.ai_context_version, c.ai_context_seq, cm.joined_at,
                   (now() >= CAST(? AS timestamptz)) AS expiry_passed
            FROM conversations c
            JOIN conversation_members cm ON cm.conversation_id = c.id AND cm.user_id = ?
            WHERE c.id = ?
            FOR SHARE OF c, cm
            """;

    /**
     * Served by the V82 partial index idx_messages_conv_expires_active
     * (conversation_id, expires_at) WHERE expires_at IS NOT NULL AND deleted_at IS NULL.
     */
    public static final String CONTEXT_SNAPSHOT_SQL = """
            SELECT c.ai_context_version, c.ai_context_seq, (
                SELECT MIN(m.expires_at) FROM messages m
                JOIN users u ON u.id = m.sender_id
                WHERE m.conversation_id = c.id
                  AND m.type IN ('TEXT', 'IMAGE', 'VIDEO', 'AUDIO', 'FILE')
                  AND u.deleted_at IS NULL
                  AND NOT m.peer_suppressed
                  AND m.deleted_at IS NULL AND m.encryption IS NULL
                  AND (
                      (m.content IS NOT NULL AND btrim(m.content) <> '')
                      OR m.type IN ('IMAGE', 'VIDEO', 'AUDIO', 'FILE')
                      OR EXISTS (SELECT 1 FROM message_attachments a WHERE a.message_id = m.id)
                  )
                  AND m.expires_at > now()
                  AND NOT EXISTS (SELECT 1 FROM conversation_ai_opt_outs o
                      WHERE o.conversation_id = m.conversation_id AND o.user_id = m.sender_id)
            ) AS context_expiry
            FROM conversations c WHERE c.id = ?
            """;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final RagMessageIndex index;
    private final Clock clock;
    private final RagProperties properties;

    public RagQuestionCache(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            RagMessageIndex index,
            Clock clock,
            RagProperties properties) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.index = index;
        this.clock = clock;
        this.properties = properties;
    }

    public Optional<CachedAsk> findExact(UUID conversationId, String model, String questionHash, UUID userId) {
        List<CachedAsk> entries = jdbcTemplate.query(
                """
                SELECT a.payload_json::text AS payload_json, a.cited_message_ids, a.cited_content_hash,
                       a.language, a.created_at, a.expires_at, a.context_version, a.context_seq
                FROM rag_ask_cache a JOIN conversations c ON c.id = a.conversation_id
                WHERE a.conversation_id = ? AND a.model = ? AND a.question_hash = ? AND a.expires_at > ?
                  AND a.context_version = c.ai_context_version
                  AND a.context_seq = c.ai_context_seq
                """,
                statement -> {
                    statement.setObject(1, conversationId);
                    statement.setString(2, storageModel(model, userId));
                    statement.setString(3, questionHash);
                    statement.setObject(4, now());
                },
                mapper());
        return entries.stream().findFirst();
    }

    public List<CachedQuestion> findCandidates(UUID conversationId, String model, UUID userId) {
        return jdbcTemplate.query(
                """
                SELECT a.payload_json::text AS payload_json, a.cited_message_ids, a.cited_content_hash,
                       a.language, a.question_vector, a.question_hash, a.created_at, a.expires_at,
                       a.context_version, a.context_seq
                FROM rag_ask_cache a JOIN conversations c ON c.id = a.conversation_id
                WHERE a.conversation_id = ? AND a.model = ? AND a.expires_at > ?
                  AND a.context_version = c.ai_context_version
                  AND a.context_seq = c.ai_context_seq
                ORDER BY a.created_at DESC
                LIMIT ?
                """,
                statement -> {
                    statement.setObject(1, conversationId);
                    statement.setString(2, storageModel(model, userId));
                    statement.setObject(3, now());
                    statement.setInt(4, SEMANTIC_SCAN_LIMIT);
                },
                (rs, rowNum) -> {
                    CachedAskPayload payload = readPayload(rs.getString("payload_json"));
                    CachedAsk ask = mapAsk(rs, payload);
                    float[] vector = VectorCodec.decode(rs.getBytes("question_vector"),
                            rs.getBytes("question_vector").length / Float.BYTES);
                    return new CachedQuestion(ask, vector, rs.getString("question_hash"),
                            payload.questionSkeleton());
                });
    }

    public long contentVersion(UUID conversationId) {
        return contextSnapshot(conversationId).revision();
    }

    /** One SQL snapshot binds mutation epoch, append sequence, and time-based expiry before any provider work. */
    public ContextSnapshot contextSnapshot(UUID conversationId) {
        List<ContextSnapshot> snapshots = jdbcTemplate.query(CONTEXT_SNAPSHOT_SQL, (rs, rowNum) -> {
            Timestamp expiry = rs.getTimestamp("context_expiry");
            return new ContextSnapshot(
                    rs.getLong("ai_context_seq"),
                    expiry == null ? null : expiry.toInstant(),
                    rs.getLong("ai_context_version"));
        }, conversationId);
        return snapshots.stream().findFirst().orElse(new ContextSnapshot(-1, null, -1));
    }

    /**
     * Validates the context against the version/sequence pair that every source
     * mutation advances (V60/V79 triggers) and the time-based expiry boundary.
     * Unlike the initial {@link #contextSnapshot}, this never reruns the correlated
     * MIN(expires_at) subquery: an earlier expiry can only appear with a message
     * change, which advances the sequence/version compared here.
     */
    public boolean contextUnchanged(UUID conversationId, ContextSnapshot expected) {
        if (!expiryCurrent(expected, clock)) {
            return false;
        }
        List<long[]> current = jdbcTemplate.query(
                LIGHT_CONTEXT_SQL,
                (rs, rowNum) -> new long[]{
                        rs.getLong("ai_context_version"),
                        rs.getLong("ai_context_seq"),
                        rs.getBoolean("expiry_passed") ? 1L : 0L},
                expiryParameter(expected),
                conversationId);
        return !current.isEmpty()
                && current.getFirst()[0] == expected.epoch()
                && current.getFirst()[1] == expected.revision()
                && current.getFirst()[2] == 0L;
    }

    public boolean epochUnchanged(UUID conversationId, ContextSnapshot expected) {
        if (expected == null || expected.epoch() < 0 || !expiryCurrent(expected, clock)) {
            return false;
        }
        return expected.sameEpoch(contextSnapshot(conversationId));
    }

    /** The caller holds a transaction; source mutations conflict with this parent lock. */
    public boolean lockContextForResponse(UUID conversationId, ContextSnapshot expected) {
        if (expected == null || expected.revision() < 0) {
            return false;
        }
        List<long[]> versions = jdbcTemplate.query(
                """
                SELECT ai_context_version, ai_context_seq,
                       (now() >= CAST(? AS timestamptz)) AS expiry_passed
                FROM conversations WHERE id = ? FOR SHARE
                """,
                (rs, rowNum) -> new long[]{
                        rs.getLong("ai_context_version"),
                        rs.getLong("ai_context_seq"),
                        rs.getBoolean("expiry_passed") ? 1L : 0L},
                expiryParameter(expected),
                conversationId);
        return !versions.isEmpty()
                && versions.getFirst()[0] == expected.epoch()
                && versions.getFirst()[1] == expected.revision()
                && versions.getFirst()[2] == 0L
                && expiryCurrent(expected, clock);
    }

    /**
     * Locks the conversation row and the requester's membership row together and
     * validates the context snapshot and admission time in one round trip. While
     * the transaction holds these shared locks neither a source mutation nor a
     * membership change can commit before the response is serialized.
     */
    public boolean lockResponseScope(
            UUID conversationId,
            UUID userId,
            ContextSnapshot expected,
            Instant expectedAdmittedFrom) {
        if (expected == null || expected.revision() < 0 || expectedAdmittedFrom == null) {
            return false;
        }
        List<LockedScope> rows = jdbcTemplate.query(
                LOCK_RESPONSE_SCOPE_SQL,
                (rs, rowNum) -> new LockedScope(
                        rs.getLong("ai_context_version"),
                        rs.getLong("ai_context_seq"),
                        rs.getObject("joined_at", OffsetDateTime.class).toInstant(),
                        rs.getBoolean("expiry_passed")),
                expiryParameter(expected),
                userId,
                conversationId);
        if (rows.size() != 1) {
            return false;
        }
        LockedScope locked = rows.getFirst();
        return locked.epoch() == expected.epoch()
                && locked.revision() == expected.revision()
                && locked.joinedAt().equals(expectedAdmittedFrom)
                && !locked.expiryPassed()
                && expiryCurrent(expected, clock);
    }

    private static OffsetDateTime expiryParameter(ContextSnapshot expected) {
        return expected.expiresAt() == null ? null
                : OffsetDateTime.ofInstant(expected.expiresAt(), ZoneOffset.UTC);
    }

    public static boolean expiryCurrent(ContextSnapshot expected, Clock clock) {
        return expected != null && expected.revision() >= 0
                && (expected.expiresAt() == null || clock.instant().isBefore(expected.expiresAt()));
    }

    @Transactional
    public boolean saveIfConsentSnapshotMatches(
            UUID userId,
            SummaryConsentRepository.ConsentSnapshot expectedConsent,
            UUID conversationId,
            String model,
            String questionHash,
            float[] questionVector,
            CachedAsk ask) {
        if (!expectedConsent.consented() || ask.expectedContentVersion() < 0) {
            return false;
        }
        List<SummaryConsentRepository.ConsentSnapshot> consentSnapshots = jdbcTemplate.query(
                """
                SELECT ai_summary_consent, ai_summary_consent_epoch
                FROM users
                WHERE id = ?
                FOR SHARE
                """,
                (rs, rowNum) -> new SummaryConsentRepository.ConsentSnapshot(
                        rs.getBoolean("ai_summary_consent"), rs.getLong("ai_summary_consent_epoch")),
                userId);
        if (consentSnapshots.isEmpty() || !expectedConsent.equals(consentSnapshots.getFirst())) {
            return false;
        }
        // Source transactions hold the parent row before their cache-invalidation advisory lock.
        // Take the locks in that same order so a cache fill cannot deadlock with an edit.
        List<long[]> versions = jdbcTemplate.query(
                "SELECT ai_context_version, ai_context_seq FROM conversations WHERE id = ? FOR SHARE",
                (rs, rowNum) -> new long[]{rs.getLong("ai_context_version"), rs.getLong("ai_context_seq")},
                conversationId);
        if (versions.isEmpty()) {
            return false;
        }
        long lockedEpoch = versions.getFirst()[0];
        long lockedSeq = versions.getFirst()[1];
        if (lockedSeq != ask.expectedContentVersion()) {
            return false;
        }
        lockConversation(conversationId);
        boolean negative = ask.negative() != null;
        if (!contextUnchanged(conversationId,
                new ContextSnapshot(ask.expectedContentVersion(), ask.expectedContextExpiry(), lockedEpoch))) {
            return false;
        }
        if (negative) {
            if (ask.negative().expectedConsentEpoch() != expectedConsent.epoch()
                    || ask.answer() != null || !ask.citations().isEmpty() || !ask.citedIds().isEmpty()) {
                return false;
            }
        } else if (!citationsValid(ask.citedIds(), ask.citedHash())) {
            return false;
        }

        Instant createdAt = clock.instant();
        long ttlSeconds = negative
                ? Math.max(1, properties.getAsk().getNegativeCacheTtlMinutes()) * 60L
                : Math.max(1, properties.getAsk().getCacheTtlHours()) * 3600L;
        Instant expiresAt = createdAt.plusSeconds(ttlSeconds);
        if (ask.expectedContextExpiry() != null && ask.expectedContextExpiry().isBefore(expiresAt)) {
            expiresAt = ask.expectedContextExpiry();
        }
        Instant cacheExpiry = expiresAt;
        String payload;
        try {
            payload = objectMapper.writeValueAsString(new CachedAskPayload(
                    ask.answer(), ask.citations(), ask.mode(), ask.provenance(),
                    ask.sensitiveContentRedacted(), ask.extraction(),
                    ask.negative(), ask.questionSkeleton()));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("ask cache payload is invalid", exception);
        }
        jdbcTemplate.update(
                """
                INSERT INTO rag_ask_cache
                    (conversation_id, model, question_hash, question_vector, language,
                     payload_json, cited_message_ids, cited_content_hash, created_at, expires_at,
                     context_version, context_seq)
                VALUES (?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (conversation_id, model, question_hash) DO UPDATE SET
                    question_vector = EXCLUDED.question_vector,
                    language = EXCLUDED.language,
                    payload_json = EXCLUDED.payload_json,
                    cited_message_ids = EXCLUDED.cited_message_ids,
                    cited_content_hash = EXCLUDED.cited_content_hash,
                    created_at = EXCLUDED.created_at,
                    expires_at = EXCLUDED.expires_at,
                    context_version = EXCLUDED.context_version,
                    context_seq = EXCLUDED.context_seq
                """,
                statement -> {
                    statement.setObject(1, conversationId);
                    statement.setString(2, storageModel(model, userId));
                    statement.setString(3, questionHash);
                    statement.setBytes(4, VectorCodec.encode(questionVector));
                    statement.setString(5, ask.language().name());
                    statement.setString(6, payload);
                    statement.setArray(7, statement.getConnection().createArrayOf(
                            "uuid", ask.citedIds().toArray(UUID[]::new)));
                    statement.setString(8, negative || ask.citedHash() == null
                            ? NEGATIVE_CITED_HASH : ask.citedHash());
                    statement.setObject(9, OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC));
                    statement.setObject(10, OffsetDateTime.ofInstant(cacheExpiry, ZoneOffset.UTC));
                    statement.setLong(11, lockedEpoch);
                    statement.setLong(12, ask.expectedContentVersion());
                });
        return true;
    }

    /**
     * Drops every cached ask answer for the conversation. Recall and opt-out
     * both invalidate the full conversation cache because rows record only
     * citations, not the full prompt message set.
     */
    @Transactional
    public void deleteAllForConversation(UUID conversationId) {
        lockConversation(conversationId);
        jdbcTemplate.update("DELETE FROM rag_ask_cache WHERE conversation_id = ?", conversationId);
    }

    public boolean citationsValid(List<UUID> citedIds, String citedHash) {
        if (citedIds == null || citedIds.isEmpty() || citedHash == null) {
            return false;
        }
        Map<UUID, String> current = index.loadMessageContentHashes(citedIds);
        if (current.size() != citedIds.size()) {
            return false;
        }
        return citedHash.equals(RagHashes.combineHashes(current));
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private void lockConversation(UUID conversationId) {
        jdbcTemplate.query(
                "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                (org.springframework.jdbc.core.RowCallbackHandler) resultSet -> { },
                CONVERSATION_LOCK_PREFIX + conversationId);
    }

    private RowMapper<CachedAsk> mapper() {
        return (rs, rowNum) -> mapAsk(rs);
    }

    private CachedAsk mapAsk(java.sql.ResultSet rs) throws java.sql.SQLException {
        return mapAsk(rs, readPayload(rs.getString("payload_json")));
    }

    private CachedAskPayload readPayload(String payloadJson) {
        try {
            return objectMapper.readValue(payloadJson, CachedAskPayload.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("ask cache payload is invalid", exception);
        }
    }

    private CachedAsk mapAsk(java.sql.ResultSet rs, CachedAskPayload payload) throws java.sql.SQLException {
        UUID[] citedIds = new UUID[0];
        Array array = rs.getArray("cited_message_ids");
        if (array != null) {
            Object values = array.getArray();
            if (values instanceof UUID[] uuids) {
                citedIds = uuids;
            }
        }
        return new CachedAsk(
                payload.answer(),
                payload.citations(),
                payload.mode(),
                List.of(citedIds),
                rs.getString("cited_content_hash"),
                SummaryLanguage.valueOf(rs.getString("language")),
                rs.getLong("context_seq"),
                null,
                payload.provenance(),
                payload.sensitiveContentRedacted() != null && payload.sensitiveContentRedacted(),
                payload.extraction(),
                payload.negative(),
                payload.questionSkeleton());
    }

    private static String storageModel(String embeddingModel, UUID userId) {
        // Both exact and semantic replay use this partition. Answers can contain
        // viewer-relative labels ("you") even when the cited messages are shared.
        // Keep embedding identities unchanged and fit the existing 64-character key.
        return RagHashes.sha256(ANSWER_POLICY + userId + ":" + embeddingModel);
    }

    public record CachedAsk(
            String answer,
            List<RagCitation> citations,
            String mode,
            List<UUID> citedIds,
            String citedHash,
            SummaryLanguage language,
            long expectedContentVersion,
            Instant expectedContextExpiry,
            AskProvenance provenance,
            boolean sensitiveContentRedacted,
            AskExtraction extraction,
            CachedNegative negative,
            String questionSkeleton) {

        public CachedAsk(String answer, List<RagCitation> citations, String mode, List<UUID> citedIds,
                         String citedHash, SummaryLanguage language, long expectedContentVersion,
                         Instant expectedContextExpiry, AskProvenance provenance,
                         boolean sensitiveContentRedacted, AskExtraction extraction) {
            this(answer, citations, mode, citedIds, citedHash, language, expectedContentVersion,
                    expectedContextExpiry, provenance, sensitiveContentRedacted, extraction, null, null);
        }

        public CachedAsk(String answer, List<RagCitation> citations, String mode, List<UUID> citedIds,
                         String citedHash, SummaryLanguage language, long expectedContentVersion,
                         Instant expectedContextExpiry) {
            this(answer, citations, mode, citedIds, citedHash, language, expectedContentVersion,
                    expectedContextExpiry, null, false, null, null, null);
        }

        public CachedAsk(String answer, List<RagCitation> citations, String mode, List<UUID> citedIds,
                         String citedHash, SummaryLanguage language, long expectedContentVersion) {
            this(answer, citations, mode, citedIds, citedHash, language, expectedContentVersion, null);
        }

        public CachedAsk(
                String answer,
                List<RagCitation> citations,
                String mode,
                List<UUID> citedIds,
                String citedHash,
                SummaryLanguage language) {
            this(answer, citations, mode, citedIds, citedHash, language, -1);
        }

        public CachedAsk {
            citations = citations == null ? List.of() : List.copyOf(citations);
            citedIds = citedIds == null ? List.of() : List.copyOf(citedIds);
        }
    }

    public record CachedNegative(AskReason reason, boolean evidenceOmitted, long expectedConsentEpoch) {
    }

    public record CachedQuestion(CachedAsk ask, float[] vector, String questionHash, String questionSkeleton) {
        public CachedQuestion(CachedAsk ask, float[] vector, String questionHash) {
            this(ask, vector, questionHash, null);
        }
    }

    private record LockedScope(long epoch, long revision, Instant joinedAt, boolean expiryPassed) {
    }

    public record ContextSnapshot(long revision, Instant expiresAt, long epoch) {
        public ContextSnapshot(long revision, Instant expiresAt) {
            this(revision, expiresAt, revision);
        }

        public boolean sameEpoch(ContextSnapshot other) {
            return other != null && this.epoch >= 0 && this.epoch == other.epoch;
        }
    }

    public record CachedAskPayload(
            String answer,
            List<RagCitation> citations,
            String mode,
            AskProvenance provenance,
            Boolean sensitiveContentRedacted,
            AskExtraction extraction,
            CachedNegative negative,
            String questionSkeleton) {
    }
}
