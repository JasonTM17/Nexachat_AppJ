package com.nexachat.call.event;

import java.util.Objects;
import com.nexachat.call.model.CallSession;
/** Immutable committed call snapshot for optional, non-authoritative status projections. */
public record CallStatusProjectionEvent(CallSession session) {

    public CallStatusProjectionEvent {
        Objects.requireNonNull(session, "session");
    }
}
