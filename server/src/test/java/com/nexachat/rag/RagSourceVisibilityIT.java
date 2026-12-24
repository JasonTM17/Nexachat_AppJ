package com.nexachat.rag;

import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.message.dto.MessageRow;
import com.nexachat.summary.support.ConversationAiOptOuts;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.model.SummaryMessage;
import com.nexachat.summary.dto.SummaryRequest;
import com.nexachat.summary.model.SummaryScope;
import com.nexachat.summary.repository.SummaryWindowRepository;
import com.nexachat.testutil.FeatureItSupport;
import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.user.entity.User;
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
import static org.junit.jupiter.api.Assertions.assertAll;
import com.nexachat.rag.model.RagCitation;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.support.RagHashes;
import com.nexachat.rag.support.RagMessageIndex;
/** Shared AI source queries must honor the recipient-visible scope of direct messages. */
public class RagSourceVisibilityIT extends FeatureItSupport {
    private static final String EMBEDDING_MODEL = "source-visibility-fixture";
    private static final List<String> TERMS = List.of("milestone");
    private static final long SHARED_SEQ = 1;

    @Autowired private ConversationRepository conversations;
    @Autowired private RagMessageIndex index;
    @Autowired private RagQuestionCache cache;
    @Autowired private ConversationAiOptOuts optOuts;
    @Autowired private SummaryWindowRepository summaries;
    @Autowired private MessageRepository messages;

    private User sender;
    private User recipient;
    private UUID conversationId;
    private UUID sharedId;
    private UUID senderOnlyId;

    @BeforeEach
    public void setUpDirectConversation() {
        sender = userRepository.saveAndFlush(User.create(ItPhoneRanges.nextPhone(getClass()),
                "x".repeat(60), "Sender Fixture"));
        recipient = userRepository.saveAndFlush(User.create(ItPhoneRanges.nextPhone(getClass()),
                "x".repeat(60), "Recipient Fixture"));
        String directKey = sender.getId() + ":" + recipient.getId();
        conversationId = conversations.saveAndFlush(Conversation.direct(sender, directKey)).getId();
        for (User member : List.of(sender, recipient)) {
            jdbcTemplate.update("""
                    INSERT INTO conversation_members (conversation_id, user_id, joined_at)
                    VALUES (?, ?, ?)
                    """, conversationId, member.getId(), OffsetDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC));
        }
        sharedId = addText(recipient, SHARED_SEQ, "Shared milestone fixture.", false);
        senderOnlyId = addText(sender, 2, "Sender-only milestone fixture.", true);
    }

    @AfterEach
    public void removeFixture() {
        if (conversationId != null) {
            jdbcTemplate.update("DELETE FROM conversations WHERE id = ?", conversationId);
        }
        if (sender != null) {
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", sender.getId());
        }
        if (recipient != null) {
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", recipient.getId());
        }
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    public void partialNameMustRemainAmbiguousBeyondFiftyEligibleSpeakers() {
        // No arbitrary subset of 50 can include both authors in every pair.
        for (int i = 0; i < 52; i++) {
            User speaker = userRepository.saveAndFlush(User.create(ItPhoneRanges.nextPhone(getClass()),
                    "x".repeat(60), "Speaker" + (i / 2) + (i % 2 == 0 ? " North" : " South")));
            addText(speaker, 100 + i, "milestone", false);
        }
        for (int pair = 0; pair < 26; pair++) {
            assertThat(index.findEligibleSpeakerIds(conversationId, Instant.EPOCH, "Speaker" + pair))
                    .as("pair %s", pair).hasSize(2);
        }
    }

    @Test
    public void sharedAskRetrievalAndCitationInputsExcludeSenderOnlyText() {
        assertAll(
                () -> assertThat(index.recentMessages(conversationId, 10).stream().map(RagMessage::id))
                        .containsExactly(sharedId),
                () -> assertThat(index.lexicalCandidates(conversationId, TERMS, 10).stream().map(RagMessage::id))
                        .containsExactly(sharedId),
                () -> assertThat(index.recentMessagesBySpeaker(conversationId, sender.getId(), 10, Instant.EPOCH))
                        .isEmpty(),
                () -> assertThat(index.lexicalCandidatesBySpeaker(conversationId, sender.getId(), TERMS, 10,
                        Instant.EPOCH)).isEmpty(),
                () -> assertThat(index.messagesAroundSeq(conversationId, SHARED_SEQ, 2, Instant.EPOCH)
                        .stream().map(RagMessage::id)).containsExactly(sharedId),
                () -> assertThat(index.findMessage(conversationId, senderOnlyId)).isNull(),
                () -> assertThat(index.findMessage(conversationId, sharedId)).isNotNull(),
                () -> assertThat(index.findEligibleSpeakerIds(conversationId, Instant.EPOCH, sender.getDisplayName()))
                        .isEmpty(),
                () -> assertThat(index.findEligibleSpeakerIds(conversationId, Instant.EPOCH, recipient.getDisplayName()))
                        .containsExactly(recipient.getId()),
                () -> assertThat(index.loadMessageContentHashes(List.of(senderOnlyId, sharedId)))
                        .containsOnlyKeys(sharedId));
    }

    @Test
    public void embeddingBackfillOmitsSenderOnlyText() {
        assertAll(
                () -> assertThat(index.findUnindexed(EMBEDDING_MODEL, 100).stream()
                        .filter(message -> conversationId.equals(message.conversationId()))
                        .map(RagMessage::id)).containsExactly(sharedId),
                () -> assertThat(index.excludedEmbeddingMessageIds(List.of(senderOnlyId, sharedId)))
                        .containsExactly(senderOnlyId));
    }

    @Test
    public void summaryUsesSharedTextAndChatRetainsTheSenderOwnRow() {
        SummaryRequest request = new SummaryRequest(SummaryScope.LAST_N, 10, SummaryLanguage.EN, false);
        assertAll(
                () -> assertThat(summaries.findWindow(conversationId, request, null, null, null, Instant.EPOCH)
                        .stream().map(SummaryMessage::id)).containsExactly(sharedId),
                () -> assertThat(messages.findPageRows(sender.getId(), conversationId, null, PageRequest.of(0, 10)))
                        .extracting(MessageRow::id).containsExactly(senderOnlyId, sharedId),
                () -> assertThat(messages.findPageRows(recipient.getId(), conversationId, null, PageRequest.of(0, 10)))
                        .extracting(MessageRow::id).containsExactly(sharedId));
    }

    @Test
    public void senderOnlyTextDoesNotCountAsOptedOutEvidence() {
        optOut(sender);
        assertAll(
                () -> assertThat(index.hasOptedOutLexicalCandidates(conversationId, TERMS, Instant.EPOCH)).isFalse(),
                () -> assertThat(index.hasOptedOutMessages(conversationId, Instant.EPOCH)).isFalse(),
                () -> assertThat(optOuts.hasOptedOutMessages(conversationId)).isFalse());

        optOut(recipient);
        assertAll(
                () -> assertThat(index.hasOptedOutLexicalCandidates(conversationId, TERMS, Instant.EPOCH)).isTrue(),
                () -> assertThat(index.hasOptedOutMessages(conversationId, Instant.EPOCH)).isTrue(),
                () -> assertThat(optOuts.hasOptedOutMessages(conversationId)).isTrue());
    }

    @Test
    public void contextRevisionTracksSharedChangesAndIgnoresSenderOnlyInserts() {
        var initial = cache.contextSnapshot(conversationId);
        addText(sender, 3, "Another sender-only fixture.", true);
        var afterSenderOnlyInsert = cache.contextSnapshot(conversationId);
        jdbcTemplate.update("UPDATE messages SET expires_at = now() + interval '1 hour' WHERE id = ?", senderOnlyId);
        var afterSenderOnlyExpiryUpdate = cache.contextSnapshot(conversationId);
        addText(sender, 4, "Another shared fixture.", false);
        var afterSharedInsert = cache.contextSnapshot(conversationId);
        // The visibility transition is synthetic. Normal send paths set this flag at insert.
        jdbcTemplate.update("UPDATE messages SET peer_suppressed = TRUE WHERE id = ?", sharedId);
        var afterEligibilityChange = cache.contextSnapshot(conversationId);

        assertAll(
                () -> assertThat(afterSenderOnlyInsert).isEqualTo(initial),
                () -> assertThat(afterSenderOnlyExpiryUpdate).isEqualTo(afterSenderOnlyInsert),
                () -> assertThat(afterSharedInsert.revision()).isGreaterThan(afterSenderOnlyInsert.revision()),
                () -> assertThat(afterEligibilityChange.revision()).isGreaterThan(afterSharedInsert.revision()));
    }

    @Test
    public void exactAndSemanticCacheReadsIgnoreThePreviousSourcePolicy() {
        jdbcTemplate.update("UPDATE users SET ai_summary_consent = TRUE WHERE id = ?", recipient.getId());
        var snapshot = cache.contextSnapshot(conversationId);
        RagMessage shared = index.findMessage(conversationId, sharedId);
        var answer = new RagQuestionCache.CachedAsk("The shared milestone.",
                List.of(new RagCitation(sharedId, shared.seq(), shared.content())), "LLM", List.of(sharedId),
                RagHashes.citationsHash(List.of(shared)), SummaryLanguage.EN, snapshot.revision(), snapshot.expiresAt());
        var consent = new SummaryConsentRepository.ConsentSnapshot(true, 0);
        assertThat(cache.saveIfConsentSnapshotMatches(recipient.getId(), consent, conversationId, EMBEDDING_MODEL,
                "question-fixture", new float[]{1, 0}, answer)).isTrue();
        assertThat(jdbcTemplate.update("UPDATE rag_ask_cache SET model = ? WHERE conversation_id = ?",
                RagHashes.sha256("ask-grounding-v5:" + EMBEDDING_MODEL), conversationId)).isEqualTo(1);

        assertAll(
                () -> assertThat(cache.findExact(conversationId, EMBEDDING_MODEL, "question-fixture", recipient.getId())).isEmpty(),
                () -> assertThat(cache.findCandidates(conversationId, EMBEDDING_MODEL, recipient.getId())).isEmpty());
    }

    @Test
    public void messagesAroundSeqFindsNeighborsAcrossLargeGlobalSeqGaps() {
        UUID prevId = addText(recipient, 100, "Before gap", false);
        UUID centerId = addText(recipient, 500, "Center gap", false);
        UUID nextId = addText(recipient, 900, "After gap", false);

        assertThat(index.messagesAroundSeq(conversationId, 500, 1, Instant.EPOCH))
                .extracting(RagMessage::id)
                .containsExactly(prevId, centerId, nextId);
    }

    private UUID addText(User author, long seq, String content, boolean senderOnly) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO messages (id, conversation_id, sender_id, client_message_id, type, content, seq, peer_suppressed)
                VALUES (?, ?, ?, ?, 'TEXT', ?, ?, ?)
                """, id, conversationId, author.getId(), UUID.randomUUID(), content, seq, senderOnly);
        return id;
    }

    private void optOut(User author) {
        jdbcTemplate.update("INSERT INTO conversation_ai_opt_outs (conversation_id, user_id) VALUES (?, ?)",
                conversationId, author.getId());
    }

    @Test
    public void embeddingExclusionsAndAtomicSaveVectorsBlockDeletedExpiredEncryptedOptedOutAndE2ee() {
        UUID deletedId = addText(sender, 20, "deleted text", false);
        jdbcTemplate.update("UPDATE messages SET deleted_at = now() WHERE id = ?", deletedId);
        UUID expiredId = addText(sender, 21, "expired text", false);
        jdbcTemplate.update("UPDATE messages SET expires_at = now() - interval '1 minute' WHERE id = ?", expiredId);
        UUID encryptedId = addText(sender, 22, "encrypted payload", false);
        jdbcTemplate.update("UPDATE messages SET encryption = 'E2EE_V1', e2ee_envelopes = '{}'::jsonb WHERE id = ?",
                encryptedId);
        UUID optOutAuthorId = addText(sender, 23, "opted out author", false);
        optOut(sender);
        optOut(recipient);

        assertThat(index.excludedEmbeddingMessageIds(List.of(sharedId, senderOnlyId, deletedId, expiredId,
                encryptedId, optOutAuthorId)))
                .containsExactlyInAnyOrder(sharedId, senderOnlyId, deletedId, expiredId, encryptedId, optOutAuthorId);

        RagMessage sharedMsg = new RagMessage(sharedId, conversationId, SHARED_SEQ, recipient.getId(),
                recipient.getDisplayName(), "Shared milestone fixture.", Instant.now(), null, null);
        RagMessage deletedMsg = new RagMessage(deletedId, conversationId, 20, sender.getId(),
                sender.getDisplayName(), "deleted", Instant.now(), null, null);
        RagMessage missingVecMsg = new RagMessage(UUID.randomUUID(), conversationId, 24, recipient.getId(),
                recipient.getDisplayName(), "missing vector", Instant.now(), null, null);

        // Pre-filtered missingVecMsg does not break batchUpdate; SQL WHERE blocks deleted/opted-out rows.
        index.saveVectors(EMBEDDING_MODEL, 2, List.of(deletedMsg, sharedMsg, missingVecMsg),
                java.util.Map.of(deletedId, new float[] {1f, 0f}, sharedId, new float[] {0f, 1f}),
                java.util.Map.of(deletedId, "h-del", sharedId, "h-shared"));

        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM message_embeddings WHERE message_id = ?", Integer.class, deletedId))
                .isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM message_embeddings WHERE message_id = ?", Integer.class, sharedId))
                .isZero();

        // Also verify conversation e2ee_enabled blocks saving even non-opted-out message vectors.
        UUID cleanId = addText(recipient, 25, "e2ee upgraded", false);
        jdbcTemplate.update("DELETE FROM conversation_ai_opt_outs WHERE conversation_id = ?", conversationId);
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = TRUE WHERE id = ?", conversationId);
        RagMessage cleanMsg = new RagMessage(cleanId, conversationId, 25, recipient.getId(),
                recipient.getDisplayName(), "e2ee upgraded", Instant.now(), null, null);
        index.saveVectors(EMBEDDING_MODEL, 2, List.of(cleanMsg),
                java.util.Map.of(cleanId, new float[] {1f, 0f}),
                java.util.Map.of(cleanId, "h-clean"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM message_embeddings WHERE message_id = ?", Integer.class, cleanId))
                .isZero();
    }
}
