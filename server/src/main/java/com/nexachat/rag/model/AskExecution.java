package com.nexachat.rag.model;

import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.model.SummaryLanguage;
import java.util.UUID;
import com.nexachat.rag.dto.AskResponse;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.service.AskHistoryService;
import com.nexachat.rag.support.AskHistoryReceiptCodec;
/** Internal response and consent snapshot kept out of the public JSON shape. */
public record AskExecution(SummaryConsentRepository.ConsentSnapshot consentSnapshot, AskResponse response,
                    UUID conversationId, RagQuestionCache.ContextSnapshot contextSnapshot,
                    AskSpeakerLookup.Binding speaker, Publication publication, SummaryLanguage language) {

    public AskExecution(SummaryConsentRepository.ConsentSnapshot consentSnapshot, AskResponse response,
                        UUID conversationId, RagQuestionCache.ContextSnapshot contextSnapshot,
                        AskSpeakerLookup.Binding speaker, Publication publication) {
        this(consentSnapshot, response, conversationId, contextSnapshot, speaker, publication, null);
    }

    public AskExecution(SummaryConsentRepository.ConsentSnapshot consentSnapshot, AskResponse response,
                 UUID conversationId, RagQuestionCache.ContextSnapshot contextSnapshot) {
        this(consentSnapshot, response, conversationId, contextSnapshot, null, null, null);
    }

    public AskExecution(SummaryConsentRepository.ConsentSnapshot consentSnapshot, AskResponse response) {
        this(consentSnapshot, response, null, null);
    }

    public record Publication(AskHistoryReceiptCodec.Scope scope, String question,
                       AskHistoryService.VerifiedHistory history) {
    }
}
