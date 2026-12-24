package com.nexachat.report.admin.dto;

import com.nexachat.report.entity.Report;
import java.time.Instant;
import java.util.UUID;
/**
 * One safety-domain abuse report ({@code USER}, {@code MESSAGE} or
 * {@code CONVERSATION}) as the staff queue needs it: the report itself, the
 * reporter, optional assignment, resolution provenance/SLA state, and a
 * bounded snapshot of the target's current state. Feed targets
 * ({@code POST}/{@code COMMENT}/{@code NOTE}) stay on
 * {@code /api/v1/admin/feed/reports}.
 *
 * <p>{@code messageSnapshot} is the evidence copy captured at submit time.
 * For E2EE messages {@code snapshotReporterProvided} is true and the text is
 * reporter-supplied, never server-verified plaintext.
 */
public record AdminSafetyReportResponse(
        UUID id,
        Report.TargetType targetType,
        UUID targetId,
        Report.Reason reason,
        String details,
        String messageSnapshot,
        boolean snapshotReporterProvided,
        Report.Status status,
        Instant createdAt,
        UUID reporterId,
        String reporterName,
        UUID assigneeId,
        String assigneeName,
        long assignmentRevision,
        UUID targetUserId,
        String targetUserName,
        boolean targetUserDeleted,
        boolean targetUserSuspended,
        UUID conversationId,
        String conversationType,
        String conversationName,
        UUID senderId,
        String senderName,
        String messageType,
        Long messageSeq,
        Instant targetCreatedAt,
        boolean targetDeleted,
        boolean targetExpired,
        UUID resolvedBy,
        String resolvedByName,
        Instant resolvedAt,
        String resolutionReason,
        long resolutionRevision,
        Instant updatedAt,
        boolean overdue,
        Instant slaDueAt
) {
}
