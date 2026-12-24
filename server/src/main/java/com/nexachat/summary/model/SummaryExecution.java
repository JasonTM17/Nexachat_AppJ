package com.nexachat.summary.model;

import java.util.Set;
import java.util.UUID;
import com.nexachat.summary.dto.SummaryResponse;
import com.nexachat.summary.repository.SummaryConsentRepository;
/** Internal authorization facts travel with the selected response, never in public JSON. */
public record SummaryExecution(SummaryConsentRepository.ConsentSnapshot consentSnapshot,
                        Set<UUID> expectedExclusions, SummaryReadContext context, SummaryResponse response) {
    public SummaryExecution {
        if ("LLM".equals(response.generatedBy())) {
            expectedExclusions = Set.copyOf(expectedExclusions);
        } else {
            consentSnapshot = null;
            expectedExclusions = Set.of();
        }
    }
}
