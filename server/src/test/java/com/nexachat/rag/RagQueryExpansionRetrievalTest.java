package com.nexachat.rag;

import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.llm.support.Redactor;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.model.RetrievalResult;
import com.nexachat.rag.service.RagEmbeddingService;
import com.nexachat.rag.service.RagRetrievalService;
import com.nexachat.rag.support.AskDeadline;
import com.nexachat.rag.support.RagEmbeddingProviders;
import com.nexachat.rag.support.RagQueryExpansion;
import com.nexachat.rag.support.RagStats;
import com.nexachat.rag.support.VectorCache;
public class RagQueryExpansionRetrievalTest {

    private static final String[] FILLERS = {
            "Hôm nay trời mát mẻ và dễ chịu.",
            "Mình vừa uống cà phê ở quán quen.",
            "Cuối tuần mình định đi xem phim.",
            "Mình dọn lại hộp thư cho gọn gàng.",
            "Chiều nay mình tranh thủ chạy bộ.",
            "Tối nay mình nấu mì cho nhanh.",
            "Mình vừa đọc xong một cuốn sách hay.",
            "Trời tối nay hơi lạnh, nhớ mặc áo ấm."
    };

    private final InMemoryRagMessageIndex index = new InMemoryRagMessageIndex();
    private final RagProperties properties = new RagProperties();
    private final RagStats stats = new RagStats();
    private final RagEmbeddingService embeddings = new RagEmbeddingService(
            new RagEmbeddingProviders(properties), index, new VectorCache(1024), properties, stats,
            new Redactor());
    private final UUID conversationId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID peerId = UUID.randomUUID();

    @Test
    public void longConversationUsesExpansionToRecoverAnEarlyCrossLingualFact() {
        properties.getRetrieval().setMaxContextChars(300);
        // The deterministic lexical embedding has no cross-lingual semantics; disable its
        // noisy vector candidates here to model the real miss (the production probe also
        // showed the early fact was absent from the provider context without expansion).
        properties.getRetrieval().setVectorCandidateLimit(0);
        RagMessage budget = add(1, "Ngân sách dự án Sao Biển là 7,5 triệu đồng.");
        for (int i = 0; i < 40; i++) {
            add(2 + i, FILLERS[i % FILLERS.length] + " Ghi chú " + i + ".");
        }
        RagRetrievalService baseline = retrieval(null);
        RetrievalResult withoutExpansion = baseline.retrieveForProvider(
                conversationId, userId, "What is the budget?", SummaryLanguage.EN,
                null, AskDeadline.start(30_000));
        assertThat(withoutExpansion.messages()).doesNotContainKey(budget.id());

        AtomicReference<String> calledWith = new AtomicReference<>();
        AtomicReference<SummaryLanguage> target = new AtomicReference<>();
        RagQueryExpansion expander = (uid, question, language, targetLanguage, deadline) -> {
            calledWith.set(question);
            target.set(targetLanguage);
            return Optional.of(new RagQueryExpansion.Expansion(
                    "Ngân sách dự án là bao nhiêu?", List.of("ngân sách", "chi phí", "dự án")));
        };
        RetrievalResult expanded = retrieval(expander).retrieveForProvider(
                conversationId, userId, "What is the budget?", SummaryLanguage.EN,
                null, AskDeadline.start(30_000));

        assertThat(calledWith.get()).isEqualTo("What is the budget?");
        assertThat(target.get()).isEqualTo(SummaryLanguage.VI);
        assertThat(expanded.messages()).containsKey(budget.id());
        assertThat(expanded.context()).anySatisfy(item -> assertThat(item.text()).contains("7,5"));
    }

    @Test
    public void sameLanguagePrefilterMissIsRescuedByExpansion() {
        RagMessage lodging = add(1, "Homestay Mây Xanh có 4 phòng.");
        add(2, "Chuyến đi khởi hành lúc 6 giờ sáng.");
        RagRetrievalService baseline = retrieval(null);
        RetrievalResult rejected = baseline.retrieveForProvider(
                conversationId, userId, "Chỗ ngủ của nhóm ở đâu?", SummaryLanguage.VI,
                null, AskDeadline.start(30_000));
        assertThat(rejected.isEmpty()).isTrue();

        AtomicReference<SummaryLanguage> target = new AtomicReference<>();
        RagQueryExpansion expander = (uid, question, language, targetLanguage, deadline) -> {
            target.set(targetLanguage);
            return Optional.of(new RagQueryExpansion.Expansion(
                    "Chỗ nghỉ của nhóm ở đâu?", List.of("homestay", "chỗ nghỉ", "phòng")));
        };
        RetrievalResult expanded = retrieval(expander).retrieveForProvider(
                conversationId, userId, "Chỗ ngủ của nhóm ở đâu?", SummaryLanguage.VI,
                null, AskDeadline.start(30_000));

        assertThat(target.get()).isEqualTo(SummaryLanguage.VI);
        assertThat(expanded.messages()).containsKey(lodging.id());
        assertThat(expanded.context()).anySatisfy(item -> assertThat(item.text()).contains("Homestay"));
    }

    @Test
    public void prefilterRescueCannotSpendASecondExternalEmbeddingAllowance() {
        add(1, "Homestay Mây Xanh có 4 phòng.");
        add(2, "Chuyến đi khởi hành lúc 6 giờ sáng.");
        RagEmbeddingService observed = spy(embeddings);
        RagQueryExpansion expansion = (uid, question, language, target, deadline) ->
                Optional.of(new RagQueryExpansion.Expansion("Chỗ nghỉ", List.of("homestay")));
        var service = new RagRetrievalService(index, observed, properties, null, null, expansion);
        service.retrieveForProvider(conversationId, userId, "Chỗ ngủ của nhóm ở đâu?",
                SummaryLanguage.VI, null, AskDeadline.start(30_000));

        verify(observed).embedForRetrieval(eq(userId), any(), any(), anyInt(), eq(true), any());
        verify(observed).embedForRetrieval(eq(userId), any(), any(), anyInt(), eq(false), any());
    }

    @Test
    public void rewrittenHistoryDoesNotInvokeQueryExpansion() {
        properties.getRetrieval().setMaxContextChars(300);
        for (int i = 0; i < 20; i++) {
            add(i + 1, FILLERS[i % FILLERS.length]);
        }
        AtomicBoolean called = new AtomicBoolean();
        RagQueryExpansion expander = (uid, question, language, target, deadline) -> {
            called.set(true);
            return Optional.empty();
        };
        retrieval(expander).retrieveForProvider(conversationId, userId, "Where is it? prior-answer",
                SummaryLanguage.EN, null, AskDeadline.start(30_000), false, "Where is it?");

        assertThat(called.get()).isFalse();
    }

    @Test
    public void broadAggregationUsesTheLargerBudgetAndSkipsExpansion() {
        properties.getRetrieval().setMaxContextChars(300);
        properties.getRetrieval().setBroadMaxContextChars(10_000);
        properties.getRetrieval().setVectorCandidateLimit(0);
        RagMessage early = add(1, "Chốt lịch họp dự án Sao Biển lúc 14 giờ 30 thứ Sáu.");
        for (int i = 0; i < 40; i++) {
            add(2 + i, FILLERS[i % FILLERS.length] + " Ghi chú " + i + ".");
        }
        AtomicBoolean called = new AtomicBoolean();
        RagQueryExpansion expander = (uid, question, language, target, deadline) -> {
            called.set(true);
            return Optional.of(new RagQueryExpansion.Expansion("tóm tắt", List.of("tóm tắt")));
        };

        RetrievalResult result = retrieval(expander).retrieveForProvider(
                conversationId, userId, "Tóm tắt cuộc trò chuyện.", SummaryLanguage.VI,
                null, AskDeadline.start(30_000), true);

        assertThat(called.get()).isFalse();
        assertThat(result.messages()).containsKey(early.id());
        assertThat(result.context()).anySatisfy(item -> assertThat(item.text()).contains("14 giờ 30"));
        assertThat(result.inputChars()).isGreaterThan(1_000);
    }

    @Test
    public void expandedRetrievalUsesEnoughTermsForKeywordsPastTheNormalLimit() {
        properties.getRetrieval().setMaxContextChars(300);
        properties.getRetrieval().setVectorCandidateLimit(0);
        RagMessage lodging = add(1, "Cả nhóm sẽ nghỉ tại homestay Mây Xanh trên đường Trần Phú.");
        for (int i = 0; i < 40; i++) {
            add(2 + i, FILLERS[i % FILLERS.length] + " Ghi chú " + i + ".");
        }
        RagQueryExpansion expander = (uid, question, language, target, deadline) ->
                Optional.of(new RagQueryExpansion.Expansion("Mọi người ngủ ở đâu?",
                        List.of("ngủ", "chỗ ngủ", "nơi ngủ", "phòng ngủ", "khách sạn", "nhà nghỉ",
                                "chỗ ở", "lưu trú")));

        RetrievalResult result = retrieval(expander).retrieveForProvider(
                conversationId, userId, "Mọi người ngủ ở đâu?", SummaryLanguage.VI,
                null, AskDeadline.start(30_000));

        assertThat(result.messages()).containsKey(lodging.id());
        assertThat(result.context()).anySatisfy(item -> assertThat(item.text()).contains("homestay"));
    }

    private RagMessage add(long seq, String content) {
        RagMessage message = RagTestSupport.message(conversationId, UUID.randomUUID(), seq,
                seq % 2 == 0 ? peerId : userId, seq % 2 == 0 ? "Minh Khoa" : "Trần Lan", content);
        index.add(message);
        return message;
    }

    private RagRetrievalService retrieval(RagQueryExpansion expansion) {
        return new RagRetrievalService(index, embeddings, properties, null, null, expansion);
    }
}
