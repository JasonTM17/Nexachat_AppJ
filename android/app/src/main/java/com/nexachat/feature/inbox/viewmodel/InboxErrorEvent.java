package com.nexachat.feature.inbox.viewmodel;

import com.nexachat.core.common.ApiError;
import java.util.Objects;
/** Preference failure surfaced as a snackbar. */
public final class InboxErrorEvent implements InboxEvent {
    private final ApiError error;

    public InboxErrorEvent(ApiError error) {
        this.error = Objects.requireNonNull(error, "error");
    }

    public ApiError getError() {
        return error;
    }
}
