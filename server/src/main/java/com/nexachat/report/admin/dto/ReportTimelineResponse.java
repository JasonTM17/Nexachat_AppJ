package com.nexachat.report.admin.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
/**
 * Case timeline for one report: workflow events (resolution etc.) plus staff
 * notes. Staff-only, returned with {@code Cache-Control: no-store}.
 */
public record ReportTimelineResponse(List<Event> events, List<Note> notes) {

    public record Event(long id, String kind, UUID actorId, String actorName, String body,
                        Map<String, Object> detail, Instant createdAt) {
    }

    public record Note(long id, UUID actorId, String actorName, String body, Instant createdAt) {
    }
}
