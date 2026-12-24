package com.nexachat.summary.model;

import java.util.UUID;
public record SummaryParticipant(UUID userId, String displayName, int messageCount) {
}
