package com.nexachat.summary.llm.model;

import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.model.SummaryParticipant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
public record Prompt(
        String systemMessage,
        String userMessage,
        Map<Integer, UUID> messageIdsByIndex,
        Map<String, UUID> senderIdsByLabel,
        List<SummaryParticipant> participants,
        SummaryLanguage language,
        boolean structuredOutput) {

    public Prompt {
        messageIdsByIndex = Map.copyOf(messageIdsByIndex);
        senderIdsByLabel = Map.copyOf(senderIdsByLabel);
        participants = List.copyOf(participants);
    }

    public Prompt(
            String systemMessage,
            String userMessage,
            Map<Integer, UUID> messageIdsByIndex,
            Map<String, UUID> senderIdsByLabel,
            List<SummaryParticipant> participants,
            SummaryLanguage language) {
        this(systemMessage, userMessage, messageIdsByIndex, senderIdsByLabel, participants, language, false);
    }
}
