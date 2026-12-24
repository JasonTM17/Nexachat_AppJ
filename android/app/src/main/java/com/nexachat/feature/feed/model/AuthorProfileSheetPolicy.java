package com.nexachat.feature.feed.model;

import androidx.annotation.NonNull;
/**
 * Outcome policy for the author-profile sheet's Message action once the
 * direct conversation id has been resolved.
 */
public final class AuthorProfileSheetPolicy {

    public enum ChatAction { NAVIGATE, DISMISS, ERROR }

    private AuthorProfileSheetPolicy() {
    }

    /**
     * Decides what Message does from the destination the sheet is currently
     * over. Already being inside that direct chat just closes the sheet;
     * feed/post/shorts/activity/group-info origins open the chat; an unknown
     * destination surfaces an inline error instead of leaving a dead button.
     */
    @NonNull
    public static ChatAction afterConversationOpened(
            boolean navAvailable, int currentDestinationId, int chatDestinationId) {
        if (!navAvailable || currentDestinationId == 0) {
            return ChatAction.ERROR;
        }
        return currentDestinationId == chatDestinationId
                ? ChatAction.DISMISS
                : ChatAction.NAVIGATE;
    }
}
