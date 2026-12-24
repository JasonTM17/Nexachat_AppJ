package com.nexachat.rag;

import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.summary.support.ConversationAiOptOuts;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.repository.SummaryConsentRepository.ConsentSnapshot;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.llm.support.Redactor;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.rag.config.HardeningP5Properties;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.dto.AskRequest;
import com.nexachat.rag.dto.AskResponse;
import com.nexachat.rag.model.AskMode;
import com.nexachat.rag.model.AskPriorTurn;
import com.nexachat.rag.model.RagContextItem;
import com.nexachat.rag.model.RagLlmAnswer;
import com.nexachat.rag.model.RagLlmOutcome;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.model.RetrievalResult;
import com.nexachat.rag.model.ScoredMessage;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.service.AskRateLimiter;
import com.nexachat.rag.service.AskService;
import com.nexachat.rag.service.RagEmbeddingService;
import com.nexachat.rag.service.RagLlmAnswerService;
import com.nexachat.rag.service.RagRetrievalService;
import com.nexachat.rag.support.RagContextBuilder;
import com.nexachat.rag.support.RagEmbeddingProviders;
import com.nexachat.rag.support.RagQueryRewriter;
import com.nexachat.rag.support.RagScorer;
import com.nexachat.rag.support.RagStats;
import com.nexachat.rag.support.VectorCache;
public class RagGoldenQuestionsTest {

    @Test
    public void allEightEnAndViStarterChipsRetrieveContextOnActiveChat() {
        InMemoryRagMessageIndex index = new InMemoryRagMessageIndex();
        UUID convId = UUID.randomUUID();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        index.add(RagTestSupport.message(convId, UUID.randomUUID(), 1, alice, "Alice",
                "Nhóm thống nhất chốt lịch phát hành vào thứ Sáu lúc 15h."));
        index.add(RagTestSupport.message(convId, UUID.randomUUID(), 2, bob, "Bob",
                "Minh phụ trách kiểm thử và Alice phụ trách phát hành nhé."));

        RagProperties props = new RagProperties();
        HardeningP5Properties p5 = new HardeningP5Properties();
        RagRetrievalService retrieval = new RagRetrievalService(
                index,
                new RagEmbeddingService(new RagEmbeddingProviders(props), index, new VectorCache(256),
                        props, new RagStats(), new Redactor()),
                props,
                p5);

        ConversationRepository conversations = mock(ConversationRepository.class);
        ConversationMemberRepository members = mock(ConversationMemberRepository.class);
        SummaryConsentRepository consent = mock(SummaryConsentRepository.class);
        RagQuestionCache cache = mock(RagQuestionCache.class);
        RagLlmAnswerService llm = mock(RagLlmAnswerService.class);
        when(conversations.existsById(convId)).thenReturn(true);
        when(members.findJoinedAt(any(), any())).thenReturn(Optional.of(Instant.EPOCH));
        when(consent.snapshot(any())).thenReturn(new ConsentSnapshot(true, 1));
        when(cache.contextSnapshot(convId)).thenReturn(new RagQuestionCache.ContextSnapshot(1, null, 0));
        when(cache.contextUnchanged(any(), any())).thenReturn(true);
        when(llm.answerDetailed(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(inv -> {
                    @SuppressWarnings("unchecked")
                    List<RagContextItem> ctx = inv.getArgument(4);
                    assertThat(ctx).isNotEmpty();
                    UUID firstId = ctx.getFirst().messageIds().getFirst();
                    SummaryLanguage lang = inv.getArgument(3);
                    String ans = lang == SummaryLanguage.VI
                            ? "Nhóm đã chốt phát hành thứ Sáu lúc 15h."
                            : "The team decided to release on Friday at 15:00.";
                    return RagLlmOutcome.answer(new RagLlmAnswer(ans, List.of(firstId)), false);
                });

        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<HardeningP5Properties> p5Provider =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        when(p5Provider.getIfAvailable(any())).thenReturn(p5);

        AskService askService = new AskService(
                mock(AskRateLimiter.class), conversations, members, consent,
                new RagEmbeddingService(new RagEmbeddingProviders(props), index, new VectorCache(256),
                        props, new RagStats(), new Redactor()),
                retrieval, cache, llm, props, new RagStats(), ConversationAiOptOuts.none(),
                Clock.systemUTC(), null, p5Provider);

        List<String> chips = List.of(
                "What did we decide?",
                "When is this happening?",
                "Who is involved?",
                "What is the next step?",
                "Chúng ta đã quyết định gì?",
                "Việc này diễn ra khi nào?",
                "Ai đang tham gia?",
                "Bước tiếp theo là gì?");

        UUID userId = UUID.randomUUID();
        for (String chip : chips) {
            AskResponse response = askService.ask(convId, userId, new AskRequest(chip, SummaryLanguage.AUTO));
            assertThat(response.mode())
                    .as("Starter chip '%s' must not fail with NOT_FOUND", chip)
                    .isNotEqualTo(AskMode.NOT_FOUND);
            assertThat(response.citations()).isNotEmpty();
        }
    }

    @Test
    public void multiMessageAdjacentWindowAndFollowUpRewriteSucceedWhileNoiseVectorsStayBounded() {
        InMemoryRagMessageIndex index = new InMemoryRagMessageIndex();
        UUID convId = UUID.randomUUID();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();

        UUID qId = UUID.randomUUID();
        UUID aId = UUID.randomUUID();
        index.add(RagTestSupport.message(convId, qId, 1, alice, "Alice", "Họp dự án Alpha thế nào?"));
        index.add(new RagMessage(aId, convId, 2, bob, "Bob", "Thứ 5 lúc 3h",
                Instant.now().plusSeconds(5), null, qId));

        RagProperties props = new RagProperties();
        HardeningP5Properties p5 = new HardeningP5Properties();
        RagRetrievalService retrieval = new RagRetrievalService(
                index,
                new RagEmbeddingService(new RagEmbeddingProviders(props), index, new VectorCache(256),
                        props, new RagStats(), new Redactor()),
                props, p5);

        RetrievalResult c5t1 = retrieval.retrieve(
                convId, "Họp dự án Alpha khi nào?", SummaryLanguage.VI, false, null, true);
        assertThat(c5t1.isEmpty()).isFalse();
        assertThat(c5t1.messages()).containsKey(aId);
        assertThat(c5t1.messages()).containsKey(qId);

        String rewritten = RagQueryRewriter.rewrite(
                "Ai chủ trì nó?",
                List.of(new AskPriorTurn("Họp dự án Alpha khi nào?", "Thứ 5 lúc 3h.")),
                SummaryLanguage.VI);
        assertThat(rewritten.toLowerCase()).contains("alpha");

        // Short 3-4 char transposition / double letter matches, while "plan" vs "plain" still rejects.
        UUID typoConv = UUID.randomUUID();
        index.add(RagTestSupport.message(typoConv, UUID.randomUUID(), 1, alice, "Alice",
                "Lịch hopp nhóm dự án vào sáng mai."));
        RetrievalResult shortFuzzy = retrieval.retrieve(
                typoConv, "Lịch họp nhóm dự án nào?", SummaryLanguage.VI, false, null, true);
        assertThat(shortFuzzy.isEmpty()).isFalse();

        // RagContextBuilder preserves highest-ranked late hit when earlier low-ranked noise overflows budget.
        RagMessage oldNoise = RagTestSupport.message(convId, UUID.randomUUID(), 10, alice, "Alice", "a".repeat(80));
        RagMessage topHit = RagTestSupport.message(convId, UUID.randomUUID(), 90, bob, "Bob", "Target hit");
        RagProperties.Retrieval rConfig = new RagProperties.Retrieval();
        rConfig.setMaxContextChars(40);
        rConfig.setNeighborRadius(0);
        var built = RagContextBuilder.build(
                List.of(new ScoredMessage(topHit, 1.0), new ScoredMessage(oldNoise, 0.2)),
                List.of(oldNoise, topHit), index, rConfig);
        assertThat(built.messages()).containsKey(topHit.id());
        assertThat(built.messages()).doesNotContainKey(oldNoise.id());

        // Weak orthogonal vector <= 0.05 is pruned before RRF rank-1 elevation.
        RagMessage weak = RagTestSupport.message(convId, UUID.randomUUID(), 3, alice, "Alice", "unrelated");
        assertThat(RagScorer.fuse(List.of(), List.of(new ScoredMessage(weak, 0.04)), 60)).isEmpty();
    }
}
