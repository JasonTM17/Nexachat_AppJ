package com.nexachat.summary.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.nexachat.summary.model.SummaryActionItem;
import com.nexachat.summary.model.SummaryContent;
import com.nexachat.summary.model.SummaryGeneration;
import com.nexachat.summary.model.SummaryItem;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.model.SummaryParticipant;
import com.nexachat.summary.model.SummaryPeriod;
import com.nexachat.summary.model.SummaryScope;
import com.nexachat.summary.model.SummaryWindow;
public record SummaryResponse(
        UUID summaryId,
        UUID conversationId,
        long fromSeq,
        long toSeq,
        int messageCount,
        SummaryLanguage language,
        String generatedBy,
        String model,
        String provider,
        String fallbackReason,
        boolean cached,
        boolean contextOmitted,
        Instant createdAt,
        String overview,
        List<SummaryItem> keyPoints,
        List<SummaryItem> decisions,
        List<SummaryActionItem> actionItems,
        List<SummaryItem> questions,
        List<String> topics,
        List<SummaryParticipant> participants,
        SummaryScope scope,
        Integer limit,
        SummaryPeriod period) {

    public SummaryResponse {
        keyPoints = immutable(keyPoints);
        decisions = immutable(decisions);
        actionItems = immutable(actionItems);
        questions = immutable(questions);
        topics = immutable(topics);
        participants = immutable(participants);
    }

    public static SummaryResponse create(
            UUID summaryId,
            SummaryWindow window,
            SummaryGeneration generated,
            boolean cached,
            boolean contextOmitted,
            Instant createdAt,
            SummaryRequest request,
            SummaryPeriod period) {
        SummaryContent content = generated.content();
        return new SummaryResponse(
                summaryId,
                window.conversationId(),
                window.fromSeq(),
                window.toSeq(),
                window.messageCount(),
                generated.language(),
                generated.generatedBy(),
                generated.model(),
                generated.provider(),
                generated.fallbackReason() == null ? null : generated.fallbackReason().name(),
                cached,
                contextOmitted,
                createdAt,
                content.overview(),
                content.keyPoints(),
                content.decisions(),
                content.actionItems(),
                content.questions(),
                content.topics(),
                content.participants(),
                request.scope(),
                request.scope() == SummaryScope.LAST_N ? request.limit() : null,
                period);
    }

    public SummaryResponse asCached() {
        return new SummaryResponse(summaryId, conversationId, fromSeq, toSeq, messageCount,
                language, generatedBy, model, provider, fallbackReason, true, contextOmitted, createdAt,
                overview, keyPoints, decisions, actionItems, questions, topics, participants,
                scope, limit, period);
    }

    public SummaryContent content() {
        return new SummaryContent(overview, keyPoints, decisions, actionItems, questions, topics, participants);
    }

    private static <T> List<T> immutable(List<T> values) {
        return values == null ? List.of() : List.copyOf(values);
    }
}
