package com.nexachat.feature.inbox.viewmodel;

import androidx.annotation.Nullable;
/** The server evicted this user from a group; rendered as a named snackbar. */
public final class InboxGroupRemovalEvent implements InboxEvent {
    @Nullable private final String groupTitle;

    public InboxGroupRemovalEvent(@Nullable String groupTitle) {
        this.groupTitle = groupTitle;
    }

    @Nullable public String getGroupTitle() {
        return groupTitle;
    }
}
