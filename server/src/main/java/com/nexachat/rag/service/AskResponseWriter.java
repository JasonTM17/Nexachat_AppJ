package com.nexachat.rag.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.support.ConversationAiOptOuts;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.UUID;
import com.nexachat.rag.dto.AskResponse;
import com.nexachat.rag.model.AskExecution;
import com.nexachat.rag.model.AskReason;
import com.nexachat.rag.model.AskSpeakerLookup;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.support.AskGuidance;
import com.nexachat.rag.support.RagStats;
/** Serializes under consent and source locks, then writes after releasing the database transaction. */
@Component
@Profile("!test")
public class AskResponseWriter {

    private final ObjectMapper objectMapper;
    private final SummaryConsentRepository consentRepository;
    private final RagStats stats;
    private final RagQuestionCache questionCache;
    private final RagRetrievalService retrievalService;
    private final AskHistoryService history;
    private final ConversationAiOptOuts aiOptOuts;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public AskResponseWriter(
            ObjectMapper objectMapper,
            SummaryConsentRepository consentRepository,
            RagStats stats,
            PlatformTransactionManager transactionManager,
            RagQuestionCache questionCache,
            RagRetrievalService retrievalService,
            AskHistoryService history,
            ConversationAiOptOuts aiOptOuts) {
        this(objectMapper, consentRepository, stats, transactionManager, questionCache,
                retrievalService, history, aiOptOuts, Clock.systemUTC());
    }

    @Autowired
    public AskResponseWriter(
            ObjectMapper objectMapper,
            SummaryConsentRepository consentRepository,
            RagStats stats,
            PlatformTransactionManager transactionManager,
            RagQuestionCache questionCache,
            RagRetrievalService retrievalService,
            AskHistoryService history,
            ConversationAiOptOuts aiOptOuts,
            Clock clock) {
        this.objectMapper = objectMapper;
        this.consentRepository = consentRepository;
        this.stats = stats;
        this.questionCache = questionCache;
        this.retrievalService = retrievalService;
        this.history = history;
        this.aiOptOuts = aiOptOuts;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    public void write(UUID userId, AskExecution execution, HttpServletResponse response) throws IOException {
        byte[] body;
        try {
            body = transactionTemplate.execute(status -> {
                SummaryConsentRepository.ConsentSnapshot current = consentRepository.lockForResponse(userId);
                boolean consentUnchanged = execution.consentSnapshot().equals(current);
                boolean admissionLocked = false;
                boolean contextUnchanged;
                if (execution.conversationId() == null) {
                    contextUnchanged = true;
                } else {
                    AskExecution.Publication publication = execution.publication();
                    if (publication != null && execution.speaker() == null
                            && publication.history().isEmpty()) {
                        // One FOR SHARE query locks the conversation and the requester's
                        // membership row and validates both the context snapshot and the
                        // admission time. Shared locks block source and membership mutations
                        // until this transaction commits, so the post-serialization guard
                        // only has to recheck the time-based expiry boundary.
                        contextUnchanged = questionCache.lockResponseScope(
                                execution.conversationId(), publication.scope().userId(),
                                execution.contextSnapshot(), publication.scope().admittedFrom());
                        admissionLocked = contextUnchanged;
                    } else {
                        contextUnchanged = questionCache.lockContextForResponse(
                                execution.conversationId(), execution.contextSnapshot());
                    }
                }
                boolean allowed = consentUnchanged && contextUnchanged
                        && publicationCurrent(execution, admissionLocked);
                if (!allowed) {
                    stats.recordNotFound();
                }
                AskResponse responseBody = allowed
                        ? publishedResponse(execution)
                        : suppressed(execution, consentUnchanged
                            ? AskReason.CONTEXT_CHANGED
                            : AskReason.CONSENT_REQUIRED);
                try {
                    byte[] bytes = objectMapper.writeValueAsBytes(responseBody);
                    // Expiry and profile/history changes are not covered by the locked context revision.
                    if (allowed && execution.conversationId() != null
                            && (!RagQuestionCache.expiryCurrent(execution.contextSnapshot(), clock)
                            || !publicationCurrent(execution, admissionLocked))) {
                        stats.recordNotFound();
                        return objectMapper.writeValueAsBytes(
                                suppressed(execution, AskReason.CONTEXT_CHANGED));
                    }
                    return bytes;
                } catch (IOException exception) {
                    throw new UncheckedIOException(exception);
                }
            });
        } catch (UncheckedIOException exception) {
            throw exception.getCause();
        }

        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
        response.flushBuffer();
    }

    private boolean publicationCurrent(AskExecution execution, boolean admissionLocked) {
        AskExecution.Publication publication = execution.publication();
        if (publication == null) {
            return execution.response().answer() == null;
        }
        AskSpeakerLookup.Binding speaker = execution.speaker();
        return (admissionLocked || history.admittedFromUnchanged(publication.scope()))
                && (speaker == null || retrievalService.speakerUnchanged(execution.conversationId(), speaker))
                && history.dependenciesCurrent(publication.scope(), publication.history());
    }

    private AskResponse publishedResponse(AskExecution execution) {
        AskResponse result = execution.response();
        AskExecution.Publication publication = execution.publication();
        if (publication == null || result.answer() == null || result.citations().isEmpty()) {
            return result;
        }
        return result.withHistoryReceipt(history.issue(publication.scope(), publication.history(),
                execution.speaker(), publication.question(), result.answer()));
    }

    private AskResponse suppressed(AskExecution execution, AskReason reason) {
        boolean omitted = execution.conversationId() == null ? execution.response().contextOmitted()
                : aiOptOuts.hasOptedOutMessages(execution.conversationId());
        boolean contextChanged = reason == AskReason.CONTEXT_CHANGED;
        boolean llmAttempted = execution.response() != null
                && execution.response().provenance() != null
                && execution.response().provenance().llmAttempted();
        AskResponse suppressed = AskResponse.notFound(
                omitted,
                reason,
                contextChanged,
                contextChanged ? 1 : null,
                false,
                llmAttempted);
        SummaryLanguage language = execution.language() == null ? SummaryLanguage.EN : execution.language();
        return AskGuidance.apply(suppressed, language);
    }
}
