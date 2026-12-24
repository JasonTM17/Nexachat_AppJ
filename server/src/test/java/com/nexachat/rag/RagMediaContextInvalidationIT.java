package com.nexachat.rag;

import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.summary.support.ConversationAiOptOuts;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.testutil.FeatureItSupport;
import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.rag.model.RagCitation;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.service.AskHistoryService;
import com.nexachat.rag.support.AskHistoryReceiptCodec;
import com.nexachat.rag.support.RagHashes;
import com.nexachat.rag.support.RagMessageIndex;
/**
 * V79 regression coverage: RAG indexes media messages (IMAGE/VIDEO/AUDIO/FILE),
 * so adding or mutating one must move the same Ask watermark, exact answer cache
 * and history-receipt guard that shared TEXT already moves. The opt-out
 * eligibility probe must also see an opted-out member whose only eligible
 * message is media.
 *
 * <p>Uses dedicated synthetic phone numbers so it does not share a range with
 * other IT suites; {@link FeatureItSupport} truncates users before each test.
 */
public class RagMediaContextInvalidationIT extends FeatureItSupport {

    private static final String EMBEDDING_MODEL = "media-context-invalidation-fixture";
    private static final String QUESTION = "When is the budget review?";
    private static final String ANSWER = "Friday.";

    @Autowired private ConversationRepository conversations;
    @Autowired private RagMessageIndex index;
    @Autowired private RagQuestionCache cache;
    @Autowired private ConversationAiOptOuts optOuts;
    @Autowired private SummaryConsentRepository consentRepository;
    @Autowired private AskHistoryReceiptCodec receiptCodec;
    @Autowired private AskHistoryService historyService;

    private User sender;
    private User recipient;
    private UUID conversationId;

    private enum MediaMutation {
        EDIT,
        DELETE,
        SUPPRESS
    }

    @BeforeEach
    public void setUpDirectConversation() {
        sender = userRepository.saveAndFlush(User.create(ItPhoneRanges.nextPhone(RagMediaContextInvalidationIT.class),
                "x".repeat(60), "Media Sender"));
        recipient = userRepository.saveAndFlush(User.create(ItPhoneRanges.nextPhone(RagMediaContextInvalidationIT.class),
                "x".repeat(60), "Media Recipient"));
        String directKey = sender.getId() + ":" + recipient.getId();
        conversationId = conversations.saveAndFlush(Conversation.direct(sender, directKey)).getId();
        for (User member : List.of(sender, recipient)) {
            jdbcTemplate.update("""
                    INSERT INTO conversation_members (conversation_id, user_id, joined_at)
                    VALUES (?, ?, ?)
                    """, conversationId, member.getId(), OffsetDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC));
        }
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

    private UUID addMessage(User author, long seq, String type, String content, boolean senderOnly) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO messages (id, conversation_id, sender_id, client_message_id, type, content, seq, peer_suppressed)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, id, conversationId, author.getId(), UUID.randomUUID(), type, content, seq, senderOnly);
        return id;
    }

    private void optOut(User author) {
        jdbcTemplate.update("INSERT INTO conversation_ai_opt_outs (conversation_id, user_id) VALUES (?, ?)",
                conversationId, author.getId());
    }

    private String receiptFor(RagQuestionCache.ContextSnapshot context,
                              SummaryConsentRepository.ConsentSnapshot consent) {
        var scope = new AskHistoryReceiptCodec.Scope(
                recipient.getId(), conversationId, Instant.EPOCH, context, consent);
        return receiptCodec.encode(scope, List.of(), Instant.now().plusSeconds(600), QUESTION, ANSWER);
    }

    @Test
    public void mediaInsertAdvancesTheContextRevisionAndInvalidatesAnExactCacheHit() {
        UUID textId = addMessage(recipient, 1, "TEXT", "The budget review is on Friday.", false);
        jdbcTemplate.update("UPDATE users SET ai_summary_consent = TRUE WHERE id = ?", recipient.getId());
        var consent = consentRepository.snapshot(recipient.getId());
        var before = cache.contextSnapshot(conversationId);
        RagMessage shared = index.findMessage(conversationId, textId);
        var answer = new RagQuestionCache.CachedAsk(ANSWER,
                List.of(new RagCitation(textId, shared.seq(), shared.content())), "LLM", List.of(textId),
                RagHashes.citationsHash(List.of(shared)), SummaryLanguage.EN,
                before.revision(), before.expiresAt());
        assertThat(cache.saveIfConsentSnapshotMatches(recipient.getId(), consent, conversationId,
                EMBEDDING_MODEL, "question-hash", new float[] {1f, 0f}, answer)).isTrue();
        assertThat(cache.findExact(conversationId, EMBEDDING_MODEL, "question-hash", recipient.getId()))
                .isPresent();

        addMessage(recipient, 2, "IMAGE", "receipt.png", false);

        var after = cache.contextSnapshot(conversationId);
        assertThat(after.revision())
                .as("a new RAG-eligible media message must advance the context revision")
                .isGreaterThan(before.revision());
        assertThat(after).isNotEqualTo(before);
        assertThat(cache.findExact(conversationId, EMBEDDING_MODEL, "question-hash", recipient.getId()))
                .as("an exact cached answer must not replay after a new RAG-eligible media message")
                .isEmpty();
    }

    @ParameterizedTest
    @EnumSource(MediaMutation.class)
    public void mediaMutationCrossesEligibilityAndStalesAnIssuedHistoryReceipt(MediaMutation mutation) {
        addMessage(recipient, 1, "TEXT", "The budget review is on Friday.", false);
        UUID mediaId = addMessage(recipient, 2, "IMAGE", "receipt.png", false);
        var before = cache.contextSnapshot(conversationId);
        var consent = consentRepository.snapshot(recipient.getId());
        String receipt = receiptFor(before, consent);
        assertThat(historyService.validate(recipient.getId(), conversationId, List.of(receipt)))
                .singleElement()
                .satisfies(result -> {
                    assertThat(result.valid()).isTrue();
                    assertThat(result.reason()).isEqualTo(AskHistoryService.ValidationReason.VALID);
                });

        switch (mutation) {
            case EDIT -> jdbcTemplate.update("UPDATE messages SET content = ? WHERE id = ?",
                    "receipt-final.png", mediaId);
            case DELETE -> jdbcTemplate.update("UPDATE messages SET deleted_at = now() WHERE id = ?", mediaId);
            case SUPPRESS -> jdbcTemplate.update("UPDATE messages SET peer_suppressed = TRUE WHERE id = ?", mediaId);
        }

        var after = cache.contextSnapshot(conversationId);
        assertThat(after.epoch())
                .as("%s of an eligible media message must advance the mutation epoch", mutation)
                .isGreaterThan(before.epoch());
        assertThat(after.revision()).isGreaterThan(before.revision());
        assertThat(historyService.validate(recipient.getId(), conversationId, List.of(receipt)))
                .singleElement()
                .satisfies(result -> {
                    assertThat(result.valid()).isFalse();
                    assertThat(result.reason()).isIn(
                            AskHistoryService.ValidationReason.STALE, AskHistoryService.ValidationReason.REVOKED);
                });
    }

    @Test
    public void senderOnlyMediaInsertDoesNotAdvanceTheContextSnapshot() {
        addMessage(recipient, 1, "TEXT", "The budget review is on Friday.", false);
        var before = cache.contextSnapshot(conversationId);
        UUID suppressedId = addMessage(sender, 2, "IMAGE", "private.png", true);
        var after = cache.contextSnapshot(conversationId);

        assertThat(index.findMessage(conversationId, suppressedId)).isNull();
        assertThat(after).isEqualTo(before);
    }

    @Test
    public void optedOutEligibleMediaIsExcludedFromRagAndReportedAsOmitted() {
        optOut(sender);
        UUID suppressedId = addMessage(sender, 1, "IMAGE", "hidden.png", true);
        assertThat(index.findMessage(conversationId, suppressedId)).isNull();
        assertThat(optOuts.hasOptedOutMessages(conversationId))
                .as("sender-only media must not count as omitted evidence")
                .isFalse();

        UUID mediaId = addMessage(sender, 2, "IMAGE", "diagram.png", false);
        assertThat(index.findMessage(conversationId, mediaId)).isNull();
        assertThat(index.hasOptedOutMessages(conversationId, null)).isTrue();
        assertThat(optOuts.hasOptedOutMessages(conversationId))
                .as("an eligible opted-out media message must set contextOmitted")
                .isTrue();
    }
}
