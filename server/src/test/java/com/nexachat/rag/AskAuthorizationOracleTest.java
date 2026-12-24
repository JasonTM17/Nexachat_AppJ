package com.nexachat.rag;

import com.nexachat.common.dto.ErrorResponse;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.error.GlobalExceptionHandler;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.summary.support.ConversationAiOptOuts;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.dto.SummaryRequest;
import com.nexachat.summary.model.SummaryScope;
import com.nexachat.summary.repository.SummaryWindowRepository;
import com.nexachat.summary.service.SummaryWindowService;
import com.nexachat.summary.llm.config.HardeningP6Properties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.rag.config.HardeningP5Properties;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.dto.AskRequest;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.service.AskRateLimiter;
import com.nexachat.rag.service.AskService;
import com.nexachat.rag.service.RagEmbeddingService;
import com.nexachat.rag.service.RagLlmAnswerService;
import com.nexachat.rag.service.RagRetrievalService;
import com.nexachat.rag.support.RagStats;
public class AskAuthorizationOracleTest {

    @Test
    public void askAndSummaryReturnIdentical404ConversationNotFoundForUnknownIdAndNonMember() {
        UUID existingConversationId = UUID.randomUUID();
        UUID unknownConversationId = UUID.randomUUID();
        UUID outsiderId = UUID.randomUUID();

        ConversationRepository conversationRepository = mock(ConversationRepository.class);
        Conversation existingConv = mock(Conversation.class);
        when(conversationRepository.existsById(existingConversationId)).thenReturn(true);
        when(conversationRepository.existsById(unknownConversationId)).thenReturn(false);
        when(conversationRepository.findById(existingConversationId)).thenReturn(Optional.of(existingConv));
        when(conversationRepository.findById(unknownConversationId)).thenReturn(Optional.empty());

        ConversationMemberRepository memberRepository = mock(ConversationMemberRepository.class);
        when(memberRepository.findJoinedAt(existingConversationId, outsiderId)).thenReturn(Optional.empty());
        when(memberRepository.findByConversation_IdAndUser_Id(existingConversationId, outsiderId))
                .thenReturn(Optional.empty());

        HardeningP6Properties p6 = new HardeningP6Properties();
        p6.setNormalizeNotMemberOracle(true);
        ObjectProvider<HardeningP5Properties> p5Provider = mock(ObjectProvider.class);
        when(p5Provider.getIfAvailable(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new HardeningP5Properties());
        ObjectProvider<HardeningP6Properties> p6Provider = mock(ObjectProvider.class);
        when(p6Provider.getIfAvailable(org.mockito.ArgumentMatchers.any())).thenReturn(p6);

        AskService askService = new AskService(
                mock(AskRateLimiter.class),
                conversationRepository,
                memberRepository,
                mock(SummaryConsentRepository.class),
                mock(RagEmbeddingService.class),
                mock(RagRetrievalService.class),
                mock(RagQuestionCache.class),
                mock(RagLlmAnswerService.class),
                new RagProperties(),
                new RagStats(),
                ConversationAiOptOuts.none(),
                Clock.systemUTC(),
                null,
                p5Provider,
                p6Provider);

        SummaryWindowService summaryWindowService = new SummaryWindowService(
                conversationRepository,
                memberRepository,
                mock(SummaryConsentRepository.class),
                mock(SummaryWindowRepository.class),
                Clock.systemUTC(),
                p6);

        AskRequest askRequest = new AskRequest("What happened?", SummaryLanguage.EN);
        ApiException askUnknown = catchThrowableOfType(
                () -> askService.ask(unknownConversationId, outsiderId, askRequest), ApiException.class);
        ApiException askNonMember = catchThrowableOfType(
                () -> askService.ask(existingConversationId, outsiderId, askRequest), ApiException.class);

        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        var askUnknownResp = handler.handleApi(askUnknown);
        var askNonMemberResp = handler.handleApi(askNonMember);
        assertThat(askUnknownResp.getStatusCode().value()).isEqualTo(404);
        assertThat(askNonMemberResp.getStatusCode().value()).isEqualTo(404);
        assertThat(askUnknown.getCode()).isEqualTo(ApiErrorCode.CONVERSATION_NOT_FOUND);
        assertThat(askNonMember.getCode()).isEqualTo(ApiErrorCode.CONVERSATION_NOT_FOUND);
        ErrorResponse askUnknownBody = askUnknownResp.getBody();
        ErrorResponse askNonMemberBody = askNonMemberResp.getBody();
        assertThat(askUnknownBody.error().code()).isEqualTo(askNonMemberBody.error().code());
        assertThat(askUnknownBody.error().message()).isEqualTo(askNonMemberBody.error().message());

        SummaryRequest summaryRequest = new SummaryRequest(SummaryScope.LAST_N, 10, SummaryLanguage.EN, false);
        ApiException sumUnknown = catchThrowableOfType(
                () -> summaryWindowService.load(unknownConversationId, outsiderId, summaryRequest),
                ApiException.class);
        ApiException sumNonMember = catchThrowableOfType(
                () -> summaryWindowService.load(existingConversationId, outsiderId, summaryRequest),
                ApiException.class);

        var sumUnknownResp = handler.handleApi(sumUnknown);
        var sumNonMemberResp = handler.handleApi(sumNonMember);
        assertThat(sumUnknownResp.getStatusCode().value()).isEqualTo(404);
        assertThat(sumNonMemberResp.getStatusCode().value()).isEqualTo(404);
        assertThat(sumUnknown.getCode()).isEqualTo(ApiErrorCode.CONVERSATION_NOT_FOUND);
        assertThat(sumNonMember.getCode()).isEqualTo(ApiErrorCode.CONVERSATION_NOT_FOUND);
        assertThat(sumUnknownResp.getBody().error().message())
                .isEqualTo(sumNonMemberResp.getBody().error().message());
    }
}
