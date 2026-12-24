package com.nexachat.feature.inbox.viewmodel;

import androidx.annotation.Nullable;
import java.util.Objects;
/** Successful preference write with an optional Undo action. */
public final class InboxPreferenceSuccess implements InboxEvent {
    private final int messageId;
    @Nullable private final Runnable undo;

    public InboxPreferenceSuccess(int messageId, @Nullable Runnable undo) {
        this.messageId = messageId;
        this.undo = undo;
    }

    public int getMessageId() {
        return messageId;
    }

    @Nullable public Runnable getUndo() {
        return undo;
    }
}
