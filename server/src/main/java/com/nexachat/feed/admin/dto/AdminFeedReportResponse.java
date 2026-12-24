package com.nexachat.feed.admin.dto;

import com.nexachat.report.entity.Report;
import java.time.Instant;
import java.util.UUID;
/**
 * One feed report as the admin console needs it: the report itself, the
 * reporter, the current state of the post/comment/note it targets, resolution
 * provenance/SLA state, and hide provenance ({@code hiddenBy} etc.).
 * {@code targetBody} is the server's copy of the content (the report snapshot
 * is the same text for feed targets).
 */
public record AdminFeedReportResponse(
        UUID id,
        Report.TargetType targetType,
        UUID targetId,
        Report.Reason reason,
        String details,
        String messageSnapshot,
        Report.Status status,
        Instant createdAt,
        UUID reporterId,
        String reporterName,
        UUID authorId,
        String authorName,
        String targetBody,
        boolean targetDeleted,
        boolean targetHidden,
        Instant targetCreatedAt,
        boolean targetHasVideo,
        boolean shortVideo,
        boolean targetChanged,
        UUID assigneeId,
        String assigneeName,
        long assignmentRevision,
        UUID resolvedBy,
        String resolvedByName,
        Instant resolvedAt,
        String resolutionReason,
        long resolutionRevision,
        Instant updatedAt,
        boolean overdue,
        Instant slaDueAt,
        UUID hiddenBy,
        String hiddenByName,
        Instant hiddenAt,
        String hiddenReason
) {
}
