package com.nexachat.rag;

import com.nexachat.summary.SummaryConsentRepository;
import com.nexachat.summary.SummaryLanguage;

import java.util.UUID;

/** Internal response and consent snapshot kept out of the public JSON shape. */
public record AskExecution(SummaryConsentRepository.ConsentSnapshot consentSnapshot, AskResponse response,
                    UUID conversationId, RagQuestionCache.ContextSnapshot contextSnapshot,
                    AskSpeakerLookup.Binding speaker, Publication publication, SummaryLanguage language) {

    public AskExecution(SummaryConsentRepository.ConsentSnapshot consentSnapshot, AskResponse response,
                        UUID conversationId, RagQuestionCache.ContextSnapshot contextSnapshot,
                        AskSpeakerLookup.Binding speaker, Publication publication) {
        this(consentSnapshot, response, conversationId, contextSnapshot, speaker, publication, null);
    }

    AskExecution(SummaryConsentRepository.ConsentSnapshot consentSnapshot, AskResponse response,
                 UUID conversationId, RagQuestionCache.ContextSnapshot contextSnapshot) {
        this(consentSnapshot, response, conversationId, contextSnapshot, null, null, null);
    }

    AskExecution(SummaryConsentRepository.ConsentSnapshot consentSnapshot, AskResponse response) {
        this(consentSnapshot, response, null, null);
    }

    record Publication(AskHistoryReceiptCodec.Scope scope, String question,
                       AskHistoryService.VerifiedHistory history) {
    }
}
