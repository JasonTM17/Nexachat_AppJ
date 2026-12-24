package com.nexachat.feature.bot.repository;


import com.nexachat.feature.bot.dto.BotDto;
import com.nexachat.feature.bot.dto.BotPageDto;
import com.nexachat.feature.bot.dto.ConversationBotsDto;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.List;

/** Cancellable data boundary; callers retain only server-confirmed installation state. */
public interface BotRepository {
    Cancellable catalog(@NonNull CatalogCallback callback);
    Cancellable load(@NonNull String conversationId, @NonNull Callback callback);
    Cancellable setInstalled(@NonNull String conversationId, @NonNull String username,
                             boolean installed, @NonNull Callback callback);
    /** Separate bounded discovery request; never mutates confirmed installation state. */
    Cancellable discover(@NonNull String query, int limit, @Nullable String cursor,
                         @NonNull DiscoveryCallback callback);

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
    interface DiscoveryCallback {
        void onSuccess(@NonNull BotPageDto page);
        void onFailure(@NonNull Failure failure);
    }
}
