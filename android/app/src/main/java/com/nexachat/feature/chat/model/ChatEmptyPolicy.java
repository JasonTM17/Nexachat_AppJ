package com.nexachat.feature.chat.model;

/** Empty, loading, and error are mutually exclusive and never cover cached messages. */
public final class ChatEmptyPolicy {
    private ChatEmptyPolicy() {
    }

    public static boolean showEmpty(boolean loading, boolean hasError, boolean hasMessages) {
        return !loading && !hasError && !hasMessages;
    }

    public static boolean showLoading(boolean loading, boolean hasError, boolean hasMessages) {
        return loading && !hasError && !hasMessages;
    }

    public static boolean showError(boolean hasError, boolean hasMessages) {
        return hasError && !hasMessages;
    }
}
