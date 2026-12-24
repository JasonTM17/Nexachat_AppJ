package com.nexachat.feature.bot.owner.repository;


import com.nexachat.feature.bot.owner.dto.FreshBotCredentialDto;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandsDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandsRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CreateBotRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.DeliveryDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotPageDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.PatchBotRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.WebhookRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.WebhookTestResultDto;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Cancellable owner data boundary; every call issues at most one request. */
public interface MyBotsRepository {
    interface Cancellable { void cancel(); }

    interface Callback<T> {
        void onSuccess(@NonNull T value);
        void onFailure(@NonNull Failure failure);
    }

    interface CompletionCallback {
        void onSuccess();
        void onFailure(@NonNull Failure failure);
    }

    Cancellable listBots(int limit, @Nullable String cursor,
                         @NonNull Callback<OwnerBotPageDto> callback);

    Cancellable createBot(@NonNull String idempotencyKey, @NonNull CreateBotRequest request,
                          @NonNull Callback<FreshBotCredentialDto> callback);

    Cancellable getBot(@NonNull String botId, @NonNull Callback<OwnerBotDto> callback);

    Cancellable updateBot(@NonNull String botId, @NonNull PatchBotRequest request,
                          @NonNull Callback<OwnerBotDto> callback);

    Cancellable replaceCommands(@NonNull String botId, @NonNull CommandsRequest request,
                                @NonNull Callback<CommandsDto> callback);

    Cancellable rotateToken(@NonNull String botId, @NonNull String idempotencyKey,
                            @NonNull Callback<FreshBotCredentialDto> callback);

    Cancellable revokeToken(@NonNull String botId, @NonNull Callback<OwnerBotDto> callback);

    Cancellable deleteBot(@NonNull String botId, @NonNull CompletionCallback callback);

    Cancellable putWebhook(@NonNull String botId, @NonNull WebhookRequest request,
                           @NonNull Callback<DeliveryDto> callback);

    Cancellable deleteWebhook(@NonNull String botId, boolean dropPendingUpdates,
                              @NonNull Callback<DeliveryDto> callback);

    Cancellable getDelivery(@NonNull String botId, @NonNull Callback<DeliveryDto> callback);

    default Cancellable testWebhook(@NonNull String botId,
                                    @NonNull Callback<WebhookTestResultDto> callback) {
        callback.onFailure(Failure.unknown(false));
        return () -> { };
    }

    /** Safe typed failure; server exception text is never carried into UI state. */
    final class Failure {
        public enum Kind {
            OFFLINE, UNAUTHORIZED, VALIDATION, PAYLOAD_TOO_LARGE, NOT_FOUND,
            CONFLICT, RATE_LIMITED, SERVICE_UNAVAILABLE, UNKNOWN
        }

        private final Kind kind;
        private final int status;
        @Nullable private final String code;
        private final Map<String, Object> details;
        private final int retryAfterSeconds;
        private final boolean offline;
        private final boolean uncertain;

        Failure(Kind kind, int status, @Nullable String code,
                @Nullable Map<String, Object> details, int retryAfterSeconds,
                boolean offline, boolean uncertain) {
            this.kind = kind;
            this.status = status;
            this.code = code;
            this.details = details == null || details.isEmpty()
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(details));
            this.retryAfterSeconds = Math.max(0, retryAfterSeconds);
            this.offline = offline;
            this.uncertain = uncertain;
        }

        public static Failure offline(boolean uncertain) {
            return new Failure(Kind.OFFLINE, 0, null, null, 0, true, uncertain);
        }

        public static Failure unknown(boolean uncertain) {
            return new Failure(Kind.UNKNOWN, 0, null, null, 0, false, uncertain);
        }

        public static Failure local(Kind kind, int status, String code, String field) {
            return new Failure(kind, status, code, Map.of("field", field), 0, false, false);
        }

        public Kind getKind() { return kind; }
        public int getStatus() { return status; }
        @Nullable public String getCode() { return code; }
        public Map<String, Object> getDetails() { return details; }
        public int getRetryAfterSeconds() { return retryAfterSeconds; }
        public boolean isOffline() { return offline; }

        /**
         * True when a mutation may have completed on the server without a
         * receipt (network loss/408/5xx). Callers must reconcile explicitly and
         * must never auto-retry create/rotate.
         */
        public boolean isUncertain() { return uncertain; }

        public boolean isRateLimited() {
            return kind == Kind.RATE_LIMITED || status == 429 || "RATE_LIMITED".equals(code);
        }

        public boolean requiresReconcile() {
            return uncertain || "TOKEN_ALREADY_ISSUED".equals(code)
                    || "BOT_IDEMPOTENCY_CONFLICT".equals(code);
        }

        @Nullable public String getBotId() {
            Object value = details.get("botId");
            return value instanceof String text && !text.isBlank() ? text : null;
        }

        @Nullable public String getField() {
            Object value = details.get("field");
            return value instanceof String text && !text.isBlank() ? text : null;
        }

        public boolean hasCode(String expected) {
            return expected != null && expected.equals(code);
        }
    }
}
