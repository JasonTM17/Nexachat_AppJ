package com.nexachat.rag.service;

import com.nexachat.auth.config.JwtProperties;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.summary.repository.SummaryConsentRepository;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.rag.model.AskSpeakerLookup;
import com.nexachat.rag.model.VerifiedAskPriorTurn;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.support.AskHistoryReceiptCodec;
public class AskHistoryServiceTest {
    private static final Instant NOW = Instant.parse("2026-01-02T00:00:00Z");
    private static final String QUESTION = "\u2003When did Thu confirm the date?";
    private static final String ANSWER = "Thu confirmed the date yesterday.";

    private final AskHistoryReceiptCodec codec = new AskHistoryReceiptCodec(
            new JwtProperties("fixture-signing-material-".repeat(3), 900, 30));
    private final RagRetrievalService retrieval = mock(RagRetrievalService.class);
    private final AskHistoryService history = new AskHistoryService(codec, mock(ConversationRepository.class),
            mock(ConversationMemberRepository.class), mock(SummaryConsentRepository.class),
            mock(RagQuestionCache.class), retrieval, mock(RateLimitService.class), Clock.fixed(NOW, ZoneOffset.UTC));
    private final AskHistoryReceiptCodec.Scope scope = new AskHistoryReceiptCodec.Scope(
            UUID.randomUUID(), UUID.randomUUID(), NOW.minusSeconds(120),
            new RagQuestionCache.ContextSnapshot(3, null), new SummaryConsentRepository.ConsentSnapshot(true, 7));

    @Test
    public void followUpInheritsAncestorExpiryAndNamedSpeakerBinding() {
        var speaker = new AskSpeakerLookup.Binding("Thu", UUID.randomUUID(), scope.admittedFrom());
        when(retrieval.speakerUnchanged(scope.conversationId(), speaker)).thenReturn(true);
        Instant ancestorExpiry = NOW.plusSeconds(40);
        String token = codec.encode(scope, List.of(speaker), ancestorExpiry, QUESTION, ANSWER);

        var prior = history.verifyTurns(scope, List.of(new VerifiedAskPriorTurn(QUESTION, ANSWER, token)));
        assertThat(prior.valid()).isTrue();
        var derived = codec.decode(history.issue(scope, prior, null, "Which day?", "Yesterday.")).orElseThrow();
        assertThat(derived.expiresAt()).isEqualTo(ancestorExpiry);
        assertThat(derived.speakers()).containsExactly(speaker);

        when(retrieval.speakerUnchanged(scope.conversationId(), speaker)).thenReturn(false);
        assertThat(history.dependenciesCurrent(scope, prior)).isFalse();
    }

    @Test
    public void priorTurnDoesNotNormalizeAwayTheOriginalQuestionOrExtendExpiredPermission() {
        String valid = codec.encode(scope, List.of(), NOW.plusSeconds(1), QUESTION, ANSWER);
        String expired = codec.encode(scope, List.of(), NOW, QUESTION, ANSWER);

        assertThat(history.verifyTurns(scope, List.of(new VerifiedAskPriorTurn(QUESTION, ANSWER, valid))).valid())
                .isTrue();
        assertThat(history.verifyTurns(scope, List.of(new VerifiedAskPriorTurn(QUESTION.strip(), ANSWER, valid))).valid())
                .isFalse();
        assertThat(history.verifyTurns(scope, List.of(new VerifiedAskPriorTurn(QUESTION, ANSWER, expired))).valid())
                .isFalse();
    }

    @Test
    public void aClockBeforeAdmissionOmitsTheOptionalReceipt() {
        var newerAdmission = new AskHistoryReceiptCodec.Scope(scope.userId(), scope.conversationId(),
                NOW.plusSeconds(1_800), scope.context(), scope.consent());

        assertThat(history.issue(newerAdmission, AskHistoryService.VerifiedHistory.NONE, null, QUESTION, ANSWER))
                .isNull();
    }
}
