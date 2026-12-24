package com.nexachat.admin.support;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.lang.Nullable;
/** Shared input guards for admin audit reasons, notes and free-form investigation text. */
public final class AdminText {

    private AdminText() {
    }

    /**
     * PostgreSQL text columns reject NUL bytes; catch them at the API boundary
     * so malformed input is a 400 VALIDATION_FAILED instead of a 500 after the
     * transaction or rate-limit token has already been spent.
     */
    public static void rejectNul(@Nullable String value, String field) {
        if (value != null && value.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    field + " must not contain NUL bytes");
        }
    }
}
