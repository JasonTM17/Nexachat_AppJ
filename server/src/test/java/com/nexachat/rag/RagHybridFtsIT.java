package com.nexachat.rag;

import com.nexachat.archive.repository.ArchiveRepository;
import com.nexachat.archive.dto.ArchiveLinkRow;
import com.nexachat.testutil.FeatureItSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.rag.model.ScoredMessage;
import com.nexachat.rag.support.HybridRagRetriever;
public class RagHybridFtsIT extends FeatureItSupport {

    @Autowired
    private HybridRagRetriever hybridRagRetriever;
    @Autowired
    private ArchiveRepository archiveRepository;

    private Actor caller;
    private Actor peer;
    private Actor optedOutUser;
    private Actor deletedUser;
    private Actor outsider;
    private UUID conversationId;
    private UUID e2eeConversationId;

    @BeforeEach
    public void setUp() throws Exception {
        caller = newUser("Hybrid caller");
        peer = newUser("Hybrid peer");
        optedOutUser = newUser("Hybrid optedout");
        deletedUser = newUser("Hybrid deleted");
        outsider = newUser("Hybrid outsider");

        conversationId = createGroup(caller, "Hybrid Group",
                caller, peer, optedOutUser, deletedUser);
        e2eeConversationId = openDirect(caller, peer);
    }

    @AfterEach
    public void cleanUp() {
        if (conversationId != null) {
            jdbcTemplate.update("DELETE FROM conversations WHERE id = ?", conversationId);
        }
        if (e2eeConversationId != null) {
            jdbcTemplate.update("DELETE FROM conversations WHERE id = ?", e2eeConversationId);
        }
        for (Actor a : new Actor[]{caller, peer, optedOutUser, deletedUser, outsider}) {
            if (a != null) {
                jdbcTemplate.update("DELETE FROM users WHERE id = ?", a.id());
            }
        }
    }

    @Test
    public void v61PartialGinIndexExistsAndFtsEnforcesAllAclAndPrivacyInvariants() {
        Integer indexCount = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM pg_indexes
                WHERE schemaname = 'public'
                  AND tablename = 'messages'
                  AND indexname = 'idx_messages_rag_fts_simple_unaccent'
                """, Integer.class);
        assertThat(indexCount).isEqualTo(1);

        // Eligible Vietnamese accented message + Archive link message
        UUID allowedId = addMessage(peer.id(),
                "Lịch kiểm kê kho tháng Mười Hai diễn ra ngày 22/12 https://example.vn/keke.",
                null, null, false, Instant.now());

        // Excluded by opt-out
        UUID optedOutMsgId = addMessage(optedOutUser.id(), "Lịch kiểm kê kho bí mật.", null, null, false, Instant.now());
        jdbcTemplate.update("INSERT INTO conversation_ai_opt_outs (conversation_id, user_id) VALUES (?, ?)",
                conversationId, optedOutUser.id());

        // Excluded by deleted user
        addMessage(deletedUser.id(), "Lịch kiểm kê kho từ người đã xóa.", null, null, false, Instant.now());
        jdbcTemplate.update("UPDATE users SET deleted_at = now() WHERE id = ?", deletedUser.id());

        // Excluded by tombstone, expired timestamp, and peer_suppressed
        addMessage(peer.id(), "Lịch kiểm kê kho đã xóa.", Instant.now(), null, false, Instant.now());
        addMessage(peer.id(), "Lịch kiểm kê kho hết hạn.", null, Instant.now().minusSeconds(60), false, Instant.now());
        addMessage(peer.id(), "Lịch kiểm kê kho bị ẩn.", null, null, true, Instant.now());

        // Excluded by pre-admission watermark
        UUID lateJoinerId = caller.id();
        Instant cutoff = Instant.now().plusSeconds(30);
        UUID afterJoinId = addMessage(peer.id(), "Lịch kiểm kê kho sau khi gia nhập.", null, null, false, cutoff.plusSeconds(5));
        jdbcTemplate.update("UPDATE conversation_members SET joined_at = ? WHERE conversation_id = ? AND user_id = ?",
                OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC), conversationId, lateJoinerId);

        List<ScoredMessage> hitsForLateJoiner = hybridRagRetriever.retrieveFtsCandidates(
                conversationId, lateJoinerId, List.of("kiem", "ke"), cutoff, null);
        assertThat(hitsForLateJoiner.stream().map(s -> s.message().id()))
                .containsExactly(afterJoinId)
                .doesNotContain(allowedId, optedOutMsgId);

        // Outsider never receives any FTS hit
        List<ScoredMessage> outsiderHits = hybridRagRetriever.retrieveFtsCandidates(
                conversationId, outsider.id(), List.of("kiem", "ke"), null, null);
        assertThat(outsiderHits).isEmpty();

        // Full admission for peer returns allowed + afterJoin only
        List<ScoredMessage> peerHits = hybridRagRetriever.retrieveFtsCandidates(
                conversationId, peer.id(), List.of("kiem", "ke"), null, null);
        assertThat(peerHits.stream().map(s -> s.message().id()))
                .containsExactlyInAnyOrder(allowedId, afterJoinId);

        // E2EE conversation returns empty
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = TRUE WHERE id = ?", e2eeConversationId);
        addDirectMessage(e2eeConversationId, peer.id(), "Lịch kiểm kê kho e2ee.");
        assertThat(hybridRagRetriever.retrieveFtsCandidates(
                e2eeConversationId, caller.id(), List.of("kiem", "ke"), null, null)).isEmpty();

        // ArchiveRepository link query with trigram prefilter matches http link cleanly
        var links = archiveRepository.findLinkMessagePage(
                peer.id(), conversationId, null, null, null, null, PageRequest.of(0, 10));
        assertThat(links.stream().map(ArchiveLinkRow::getMessageId))
                .containsExactly(allowedId);
    }

    private UUID addMessage(
            UUID senderId, String content, Instant deletedAt, Instant expiresAt, boolean suppressed, Instant createdAt) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO messages
                    (id, conversation_id, sender_id, client_message_id, type, content,
                     deleted_at, expires_at, peer_suppressed, created_at)
                VALUES (?, ?, ?, ?, 'TEXT', ?, ?, ?, ?, ?)
                """,
                id, conversationId, senderId, UUID.randomUUID(), content,
                deletedAt == null ? null : OffsetDateTime.ofInstant(deletedAt, ZoneOffset.UTC),
                expiresAt == null ? null : OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC),
                suppressed,
                OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC));
        return id;
    }

    private void addDirectMessage(UUID convId, UUID senderId, String content) {
        jdbcTemplate.update("""
                INSERT INTO messages (id, conversation_id, sender_id, client_message_id, type, content)
                VALUES (?, ?, ?, ?, 'TEXT', ?)
                """, UUID.randomUUID(), convId, senderId, UUID.randomUUID(), content);
    }
}
