package com.nexachat.admin;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;

/** Shared validation for audit/data-governance request text fields. */
final class AdminAuditRequests {

    static final int MAX_PURPOSE = 200;
    static final int MAX_REASON = 500;

    private AdminAuditRequests() {
    }

    /** Required audit-read purpose: 1..200 chars after trim, no NUL bytes. */
    static String requirePurpose(String raw) {
        return requireText(raw, MAX_PURPOSE, "purpose");
    }

    /** Optional purpose: blank normalizes to {@code null}; otherwise 1..200 chars. */
    static String optionalPurpose(String raw) {
        return optionalText(raw, MAX_PURPOSE, "purpose");
    }

    static String requireReason(String raw) {
        return requireText(raw, MAX_REASON, "reason");
    }

    static String optionalReason(String raw) {
        return optionalText(raw, MAX_REASON, "reason");
    }

    static String requireText(String raw, int maxLength, String field) {
        String value = optionalText(raw, maxLength, field);
        if (value == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A " + field + " between 1 and " + maxLength + " characters is required");
        }
        return value;
    }

    static String optionalText(String raw, int maxLength, String field) {
        if (raw == null) {
            return null;
        }
        AdminText.rejectNul(raw, field);
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > maxLength) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    field + " must be at most " + maxLength + " characters");
        }
        return trimmed;
    }
}
