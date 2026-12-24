package com.nexachat.summary.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.observability.metrics.ObservabilityMetrics;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import com.nexachat.summary.dto.SummaryResponse;
import com.nexachat.summary.model.SummaryExecution;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.support.ConversationAiOptOuts;
/** Serializes under user then conversation locks; HTTP I/O starts after transaction completion. */
@Component
@Profile("!test")
public class SummaryResponseWriter {
    private final ObjectMapper objectMapper;
    private final SummaryWindowService windowService;
    private final ConversationAiOptOuts aiOptOuts;
    private final ObservabilityMetrics metrics;

    public SummaryResponseWriter(ObjectMapper objectMapper, SummaryWindowService windowService,
            ConversationAiOptOuts aiOptOuts, ObservabilityMetrics metrics) {
        this.objectMapper = objectMapper;
        this.windowService = windowService;
        this.aiOptOuts = aiOptOuts;
        this.metrics = metrics;
    }

    public void write(UUID userId, SummaryExecution execution, HttpServletResponse response) throws IOException {
        byte[] body;
        try {
            body = windowService.withCurrentSources(userId, execution.context(),
                    consent -> serializeAuthorized(execution, consent));
        } catch (UncheckedIOException exception) {
            throw exception.getCause();
        }
        SummaryResponse selected = execution.response();
        // The controller now calls the internal execution path. Keep its existing request metrics.
        metrics.recordSummaryRequest(selected.generatedBy(), selected.cached() ? "CACHE" : "GENERATE",
                selected.fallbackReason() == null ? "NONE" : selected.fallbackReason());
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
        response.flushBuffer();
    }

    private byte[] serializeAuthorized(SummaryExecution execution, SummaryConsentRepository.ConsentSnapshot current) {
        SummaryResponse selected = execution.response();
        // The conversation lock and the opt-out trigger serialize this read with a change.
        if ("LLM".equals(selected.generatedBy())) {
            Set<UUID> exclusions = aiOptOuts.optedOutUserIds(selected.conversationId());
            if (!current.equals(execution.consentSnapshot()) || !execution.expectedExclusions().equals(exclusions)
                    || !SummaryService.externalContentAllowed(selected.generatedBy(), selected.content(),
                            execution.context().window(), exclusions)) {
                throw ApiException.of(ApiErrorCode.AI_CONSENT_REQUIRED,
                        "AI summary authorization changed before the response was serialized");
            }
        }
        return serialize(selected);
    }

    private byte[] serialize(SummaryResponse response) {
        try {
            return objectMapper.writeValueAsBytes(response);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
