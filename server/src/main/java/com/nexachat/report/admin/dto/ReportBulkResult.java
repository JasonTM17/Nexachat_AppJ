package com.nexachat.report.admin.dto;

import com.nexachat.common.error.ApiErrorCode;
import java.util.List;
import java.util.UUID;
/**
 * Per-target outcome of a bulk report action. A conflict on one target is
 * reported in its own item instead of failing the whole batch.
 */
public record ReportBulkResult(int succeeded, int failed, List<Item> results) {

    public record Item(UUID reportId, boolean success, String outcome, String errorCode,
                       String message) {

        public static Item succeeded(UUID reportId, String outcome) {
            return new Item(reportId, true, outcome, null, null);
        }

        public static Item failed(UUID reportId, String outcome, ApiErrorCode code, String message) {
            return new Item(reportId, false, outcome, code.getCode(), message);
        }
    }

    public static ReportBulkResult of(List<Item> results) {
        int succeeded = (int) results.stream().filter(Item::success).count();
        return new ReportBulkResult(succeeded, results.size() - succeeded, List.copyOf(results));
    }
}
