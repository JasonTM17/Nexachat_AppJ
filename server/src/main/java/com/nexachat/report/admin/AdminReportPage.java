package com.nexachat.report.admin;

import java.util.List;

/**
 * Report queue page with the same keys as
 * {@link com.nexachat.admin.AdminAuditService.Page} plus a dashboard summary.
 */
public record AdminReportPage<T>(
        List<T> items,
        int page,
        int size,
        long total,
        boolean hasMore,
        ReportQueueSummary summary
) {
}
