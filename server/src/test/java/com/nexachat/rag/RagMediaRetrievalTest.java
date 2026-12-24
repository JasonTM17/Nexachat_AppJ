package com.nexachat.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.FakeOpenAiServer;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.repository.SummaryConsentRepository.ConsentSnapshot;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.llm.support.CircuitBreaker;
import com.nexachat.summary.llm.service.LlmClient;
import com.nexachat.summary.llm.config.LlmFallbackProperties;
import com.nexachat.summary.llm.config.LlmProperties;
import com.nexachat.summary.llm.support.Redactor;
import org.junit.jupiter.api.AfterEach;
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
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.dto.AskRequest;
import com.nexachat.rag.dto.AskResponse;
import com.nexachat.rag.model.AskMode;
import com.nexachat.rag.model.AskSpeakerLookup;
import com.nexachat.rag.model.RagCitation;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.model.RetrievalResult;
import com.nexachat.rag.model.ScoredMessage;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.service.AskRateLimiter;
import com.nexachat.rag.service.AskService;
import com.nexachat.rag.service.RagEmbeddingService;
import com.nexachat.rag.service.RagLlmAnswerService;
import com.nexachat.rag.service.RagRetrievalService;
import com.nexachat.rag.support.RagEmbeddingProviders;
import com.nexachat.rag.support.RagMessageText;
import com.nexachat.rag.support.RagOutputValidator;
import com.nexachat.rag.support.RagPromptBuilder;
import com.nexachat.rag.support.RagStats;
import com.nexachat.rag.support.VectorCache;
public class RagMediaRetrievalTest {

    private FakeOpenAiServer openAi;
    private LlmClient llmClient;

    @AfterEach
    public void tearDown() {
        if (llmClient != null) llmClient.close();
        if (openAi != null) openAi.close();
    }

    @Test
    public void formatsMediaAttachmentsAndStructuredPayloadsWithoutChangingPlainText() {
        assertThat(RagMessageText.format("TEXT", "Họp lúc 9h", null)).isEqualTo("Họp lúc 9h");
        assertThat(RagMessageText.format("IMAGE", null, "capybara.jpg")).isEqualTo("[Ảnh: capybara.jpg]");
        assertThat(RagMessageText.format("IMAGE", "capybara.jpg", "capybara.jpg")).isEqualTo("[Ảnh: capybara.jpg]");
        assertThat(RagMessageText.format("IMAGE", "Ảnh đi biển", "bien.jpg")).isEqualTo("[Ảnh: bien.jpg] Ảnh đi biển");
        assertThat(RagMessageText.format("VIDEO", "Clip 1 phút", "clip.mp4")).isEqualTo("[Video: clip.mp4] Clip 1 phút");
        assertThat(RagMessageText.format("FILE", null, "bao_cao.pdf")).isEqualTo("[Tệp: bao_cao.pdf]");
        assertThat(RagMessageText.format("TEXT", "nexachat:sticker:v1 gc-capybara/cry", null))
                .isEqualTo("[Nhãn dán: Capybara - Khóc]");
        assertThat(RagMessageText.format("TEXT", "nexachat:loc:v1 10.7626,106.6601 Quận 1", null))
                .isEqualTo("[Vị trí: Quận 1 (10.7626,106.6601)]");
    }

    @Test
    public void parsesMediaQuestionsForNamedSpeakersAndAdmitsBroadOverviewQuestions() {
        AskSpeakerLookup photoAsk = AskSpeakerLookup.parse("Quyên đã gửi ảnh gì");
        assertThat(photoAsk).isNotNull();
        assertThat(photoAsk.name()).isEqualTo("Quyên");
        assertThat(photoAsk.recentSpeech()).isTrue();

        AskSpeakerLookup stickerAsk = AskSpeakerLookup.parse("Quyên vừa gửi nhãn dán gì vậy?");
        assertThat(stickerAsk).isNotNull();
        assertThat(stickerAsk.name()).isEqualTo("Quyên");
        assertThat(stickerAsk.recentSpeech()).isTrue();

        AskSpeakerLookup enPhoto = AskSpeakerLookup.parse("What photo did Quyen send recently?");
        assertThat(enPhoto).isNotNull();
        assertThat(enPhoto.name()).isEqualTo("Quyen");
        assertThat(enPhoto.recentSpeech()).isTrue();

        RagMessage photoMsg = RagTestSupport.message(UUID.randomUUID(), UUID.randomUUID(), 1L,
                UUID.randomUUID(), "Quyên Ngọc", "[Ảnh: capybara_buon.jpg]");
        RetrievalResult retrieval = new RetrievalResult(
                List.of(new ScoredMessage(photoMsg, 0.8)), photoMsg, List.of(), 0.8, 0,
                java.util.Map.of(photoMsg.id(), photoMsg));
        assertThat(RagRetrievalService.providerPrefilterAdmits(
                "Tóm tắt những gì vừa trao đổi gần đây?", SummaryLanguage.VI, List.of(photoMsg), retrieval)).isTrue();
        assertThat(RagRetrievalService.providerPrefilterAdmits(
                "Nhóm đã chốt những việc gì?", SummaryLanguage.VI, List.of(photoMsg), retrieval)).isTrue();
        assertThat(RagRetrievalService.providerPrefilterAdmits(
                "Các ảnh đã gửi là gì?", SummaryLanguage.VI, List.of(photoMsg), retrieval)).isTrue();
    }

    @Test
    public void askServiceAnswersSpeakerPhotoQueryUsingLlmAndExtractiveFallback() throws Exception {
        InMemoryRagMessageIndex index = new InMemoryRagMessageIndex();
        UUID conversationId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID quyenId = UUID.randomUUID();

        RagMessage photo = RagTestSupport.message(conversationId, UUID.randomUUID(), 1L,
                quyenId, "Quyên Ngọc", "[Ảnh: ban-thiet-ke.png] Ảnh thiết kế mới nè");
        RagMessage chatter = RagTestSupport.message(conversationId, UUID.randomUUID(), 2L,
                quyenId, "Quyên Ngọc", "Chiều nay uống trà sữa nhé");
        index.add(photo);
        index.add(chatter);

        openAi = new FakeOpenAiServer();
        openAi.handle((exchange, body, auth) -> FakeOpenAiServer.respond(exchange, 200,
                FakeOpenAiServer.jsonResponse("{\"answer\":\"Quyên đã gửi ảnh ban-thiet-ke.png (Ảnh thiết kế mới nè).\",\"citations\":[1]}")));

        LlmProperties llmProps = new LlmProperties();
        llmProps.setEnabled(true);
        llmProps.setModel("gpt-test");
        llmProps.setApiKey("k");
        llmProps.setBaseUrl(openAi.baseUrl());
        llmProps.setTimeoutMs(5_000);
        LlmFallbackProperties fallbackProps = new LlmFallbackProperties();
        llmClient = new LlmClient(llmProps, fallbackProps, new ObjectMapper());

        RagProperties props = new RagProperties();
        RagStats stats = new RagStats();
        RagEmbeddingService embeddings = new RagEmbeddingService(
                new RagEmbeddingProviders(props), index, new VectorCache(128), props, stats, new Redactor());
        RagRetrievalService retrieval = new RagRetrievalService(index, embeddings, props);

        ConversationRepository convRepo = mock(ConversationRepository.class);
        ConversationMemberRepository memberRepo = mock(ConversationMemberRepository.class);
        SummaryConsentRepository consentRepo = mock(SummaryConsentRepository.class);
        RagQuestionCache cache = mock(RagQuestionCache.class);
        AskRateLimiter limiter = mock(AskRateLimiter.class);

        when(convRepo.existsById(conversationId)).thenReturn(true);
        when(memberRepo.findJoinedAt(conversationId, userId)).thenReturn(Optional.of(Instant.EPOCH));
        when(consentRepo.isConsented(userId)).thenReturn(true);
        when(consentRepo.snapshot(userId)).thenReturn(new ConsentSnapshot(true, 1));
        when(cache.contextSnapshot(conversationId)).thenReturn(new RagQuestionCache.ContextSnapshot(2L, null, 1L));
        when(cache.contextUnchanged(any(), any())).thenReturn(true);

        RagLlmAnswerService llmAnswerService = new RagLlmAnswerService(
                llmClient, new RagPromptBuilder(new ObjectMapper(), new Redactor()),
                new RagOutputValidator(new ObjectMapper()), new CircuitBreaker(Clock.systemUTC()),
                consentRepo, stats);
        AskService service = new AskService(
                limiter, convRepo, memberRepo, consentRepo, embeddings, retrieval,
                cache, llmAnswerService, props, stats, Clock.systemUTC());

        AskResponse llmRes = service.ask(conversationId, userId, new AskRequest("Quyên đã gửi ảnh gì", SummaryLanguage.VI));
        assertThat(llmRes.mode()).isEqualTo(AskMode.LLM);
        assertThat(llmRes.answer()).contains("ban-thiet-ke.png");
        assertThat(llmRes.citations()).extracting(RagCitation::messageId).contains(photo.id());

        // Without external LLM consent, prioritizes the photo message deterministically and cites it.
        when(consentRepo.isConsented(userId)).thenReturn(false);
        when(consentRepo.snapshot(userId)).thenReturn(new ConsentSnapshot(false, 2));
        AskResponse extractiveRes = service.ask(conversationId, userId, new AskRequest("Quyên đã gửi ảnh gì", SummaryLanguage.VI));
        assertThat(extractiveRes.mode()).isEqualTo(AskMode.EXTRACTIVE);
        assertThat(extractiveRes.answer()).contains("ban-thiet-ke.png");
        assertThat(extractiveRes.citations()).extracting(RagCitation::messageId).contains(photo.id());
    }
}
