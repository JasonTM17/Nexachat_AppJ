package com.nexachat.report.admin.dto;

/**
 * Queue-level triage counters returned beside every report page. Counters are
 * scoped to the queue family (and the feed content filter when present) and
 * ignore the caller's status/assignee/overdue filters so dashboards can render
 * totals alongside a narrowed slice.
 */
public record ReportQueueSummary(
        long open,
        long reviewed,
        long dismissed,
        long overdue,
        long unassigned,
        long total,
        int slaHours
) {
}
