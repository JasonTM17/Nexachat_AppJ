package com.nexachat.feature.bot;

import androidx.annotation.NonNull;
import java.util.List;

/** Cancellable data boundary; callers retain only server-confirmed installation state. */
public interface BotRepository {
    Cancellable catalog(@NonNull CatalogCallback callback);
    Cancellable load(@NonNull String conversationId, @NonNull Callback callback);
    Cancellable setInstalled(@NonNull String conversationId, @NonNull String username,
                             boolean installed, @NonNull Callback callback);

    enum Failure {
        OFFLINE, NOT_MEMBER, NOT_ADMIN, BLOCKED, E2EE, RATE_LIMITED,
        NOT_FOUND, VALIDATION, UNAUTHORIZED, UNKNOWN
    }
    interface Cancellable { void cancel(); }
    interface Callback {
        void onSuccess(@NonNull ConversationBotsDto state);
        void onFailure(@NonNull Failure failure);
    }
    interface CatalogCallback {
        void onSuccess(@NonNull List<BotDto> bots);
        void onFailure(@NonNull Failure failure);
    }
}
