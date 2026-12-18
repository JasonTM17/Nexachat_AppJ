package com.nexachat.feature.chat;

/** Empty, loading, and error are mutually exclusive and never cover cached messages. */
final class ChatEmptyPolicy {
    private ChatEmptyPolicy() {
    }

    static boolean showEmpty(boolean loading, boolean hasError, boolean hasMessages) {
        return !loading && !hasError && !hasMessages;
    }

    static boolean showLoading(boolean loading, boolean hasError, boolean hasMessages) {
        return loading && !hasError && !hasMessages;
    }

    static boolean showError(boolean hasError, boolean hasMessages) {
        return hasError && !hasMessages;
    }
}
