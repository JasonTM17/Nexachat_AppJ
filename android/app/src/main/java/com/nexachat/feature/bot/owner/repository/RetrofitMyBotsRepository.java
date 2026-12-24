package com.nexachat.feature.bot.owner.repository;


import com.nexachat.feature.bot.owner.dto.FreshBotCredentialDto;
import com.nexachat.feature.bot.owner.api.MyBotsApi;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.network.client.ApiCalls;
import com.nexachat.core.network.dto.ErrorResponse;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandsDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandsRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CreateBotRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.DeliveryDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotPageDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.PatchBotRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.WebhookRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.WebhookTestResultDto;
import com.squareup.moshi.JsonAdapter;
import com.squareup.moshi.Moshi;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import okhttp3.ResponseBody;
import retrofit2.Call;
import retrofit2.Response;

/**
 * Owner JWT repository over the existing Retrofit/TokenRefresher stack. Calls
 * are cancellable with a publication gate, never auto-retried, and map errors
 * to safe typed failures (HTTP status/code/details/retry-after) without server
 * message text. Secret request references are cleared on terminal/cancel and
 * fresh credentials are never cached.
 */
public final class RetrofitMyBotsRepository implements MyBotsRepository {
    private final MyBotsApi api;
    private final Moshi moshi;

    public RetrofitMyBotsRepository(@NonNull MyBotsApi api, @NonNull Moshi moshi) {
        this.api = Objects.requireNonNull(api, "api");
        this.moshi = Objects.requireNonNull(moshi, "moshi");
    }

    @Override public Cancellable listBots(int limit, @Nullable String cursor,
                                          @NonNull Callback<OwnerBotPageDto> callback) {
        Objects.requireNonNull(callback, "callback");
        return enqueue(() -> api.list(limit, cursor), new Result<OwnerBotPageDto>() {
            @Override public void success(@Nullable OwnerBotPageDto body) {
                OwnerBotPageDto verified = body == null ? null : body.verifiedCopy();
                if (verified == null) callback.onFailure(Failure.unknown(false));
                else callback.onSuccess(verified);
            }
            @Override public void failure(Failure failure) { callback.onFailure(failure); }
        }, () -> { }, false, false);
    }

    @Override public Cancellable createBot(@NonNull String idempotencyKey,
                                           @NonNull CreateBotRequest request,
                                           @NonNull Callback<FreshBotCredentialDto> callback) {
        Objects.requireNonNull(callback, "callback");
        Failure invalid = preflight(idempotencyKey, request, OwnerBotDtos.MAX_GENERAL_BODY_BYTES);
        if (invalid != null) {
            callback.onFailure(invalid);
            return () -> { };
        }
        return enqueue(() -> api.create(idempotencyKey, request),
                new Result<FreshBotCredentialDto>() {
                    @Override public void success(@Nullable FreshBotCredentialDto body) {
                        credentials(body, callback);
                    }
                    @Override public void failure(Failure failure) { callback.onFailure(failure); }
                }, () -> { }, true, false);
    }

    @Override public Cancellable getBot(@NonNull String botId,
                                        @NonNull Callback<OwnerBotDto> callback) {
        Objects.requireNonNull(callback, "callback");
        return enqueue(() -> api.get(botId), ownerBotResult(callback), () -> { }, false, false);
    }

    @Override public Cancellable updateBot(@NonNull String botId,
                                           @NonNull PatchBotRequest request,
                                           @NonNull Callback<OwnerBotDto> callback) {
        Objects.requireNonNull(callback, "callback");
        Failure invalid = preflight(null, request, OwnerBotDtos.MAX_GENERAL_BODY_BYTES);
        if (invalid != null) {
            callback.onFailure(invalid);
            return () -> { };
        }
        return enqueue(() -> api.update(botId, request), ownerBotResult(callback),
                () -> { }, true, false);
    }

    @Override public Cancellable replaceCommands(@NonNull String botId,
                                                 @NonNull CommandsRequest request,
                                                 @NonNull Callback<CommandsDto> callback) {
        Objects.requireNonNull(callback, "callback");
        Failure invalid = preflightCommands(request);
        if (invalid != null) {
            callback.onFailure(invalid);
            return () -> { };
        }
        return enqueue(() -> api.replaceCommands(botId, request), new Result<CommandsDto>() {
            @Override public void success(@Nullable CommandsDto body) {
                CommandsDto verified = body == null ? null : body.verifiedCopy();
                if (verified == null) callback.onFailure(Failure.unknown(true));
                else callback.onSuccess(verified);
            }
            @Override public void failure(Failure failure) { callback.onFailure(failure); }
        }, () -> { }, true, false);
    }

    @Override public Cancellable rotateToken(@NonNull String botId,
                                             @NonNull String idempotencyKey,
                                             @NonNull Callback<FreshBotCredentialDto> callback) {
        Objects.requireNonNull(callback, "callback");
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            callback.onFailure(Failure.local(Failure.Kind.VALIDATION, 400,
                    "VALIDATION_FAILED", "Idempotency-Key"));
            return () -> { };
        }
        return enqueue(() -> api.rotateToken(botId, idempotencyKey),
                new Result<FreshBotCredentialDto>() {
                    @Override public void success(@Nullable FreshBotCredentialDto body) {
                        credentials(body, callback);
                    }
                    @Override public void failure(Failure failure) { callback.onFailure(failure); }
                }, () -> { }, true, false);
    }

    @Override public Cancellable revokeToken(@NonNull String botId,
                                             @NonNull Callback<OwnerBotDto> callback) {
        Objects.requireNonNull(callback, "callback");
        return enqueue(() -> api.revokeToken(botId), ownerBotResult(callback),
                () -> { }, true, false);
    }

    @Override public Cancellable deleteBot(@NonNull String botId,
                                           @NonNull CompletionCallback callback) {
        Objects.requireNonNull(callback, "callback");
        return enqueue(() -> api.delete(botId), new Result<Void>() {
            @Override public void success(@Nullable Void body) { callback.onSuccess(); }
            @Override public void failure(Failure failure) { callback.onFailure(failure); }
        }, () -> { }, true, true);
    }

    @Override public Cancellable putWebhook(@NonNull String botId,
                                            @NonNull WebhookRequest request,
                                            @NonNull Callback<DeliveryDto> callback) {
        Objects.requireNonNull(callback, "callback");
        Failure invalid = preflight(null, request, OwnerBotDtos.MAX_GENERAL_BODY_BYTES);
        if (invalid != null) {
            request.clearSecret();
            callback.onFailure(invalid);
            return () -> { };
        }
        return enqueue(() -> api.putWebhook(botId, request), deliveryResult(callback),
                request::clearSecret, true, false);
    }

    @Override public Cancellable deleteWebhook(@NonNull String botId, boolean dropPendingUpdates,
                                               @NonNull Callback<DeliveryDto> callback) {
        Objects.requireNonNull(callback, "callback");
        return enqueue(() -> api.deleteWebhook(botId, dropPendingUpdates),
                deliveryResult(callback), () -> { }, true, false);
    }

    @Override public Cancellable getDelivery(@NonNull String botId,
                                             @NonNull Callback<DeliveryDto> callback) {
        Objects.requireNonNull(callback, "callback");
        return enqueue(() -> api.delivery(botId), deliveryResult(callback),
                () -> { }, false, false);
    }

    @Override public Cancellable testWebhook(@NonNull String botId,
                                             @NonNull Callback<WebhookTestResultDto> callback) {
        Objects.requireNonNull(callback, "callback");
        return enqueue(() -> api.testWebhook(botId), new Result<WebhookTestResultDto>() {
            @Override public void success(@Nullable WebhookTestResultDto body) {
                WebhookTestResultDto verified = body == null ? null : body.verifiedCopy();
                if (verified == null) callback.onFailure(Failure.unknown(false));
                else callback.onSuccess(verified);
            }
            @Override public void failure(Failure failure) { callback.onFailure(failure); }
        }, () -> { }, false, false);
    }

    // ------------------------------------------------------------- results

    private static Result<OwnerBotDto> ownerBotResult(Callback<OwnerBotDto> callback) {
        return new Result<OwnerBotDto>() {
            @Override public void success(@Nullable OwnerBotDto body) {
                OwnerBotDto verified = body == null ? null : body.verifiedCopy();
                if (verified == null) callback.onFailure(Failure.unknown(true));
                else callback.onSuccess(verified);
            }
            @Override public void failure(Failure failure) { callback.onFailure(failure); }
        };
    }

    private static Result<DeliveryDto> deliveryResult(Callback<DeliveryDto> callback) {
        return new Result<DeliveryDto>() {
            @Override public void success(@Nullable DeliveryDto body) {
                DeliveryDto verified = body == null ? null : body.verifiedCopy();
                if (verified == null) callback.onFailure(Failure.unknown(true));
                else callback.onSuccess(verified);
            }
            @Override public void failure(Failure failure) { callback.onFailure(failure); }
        };
    }

    private static void credentials(@Nullable FreshBotCredentialDto body,
                                    Callback<FreshBotCredentialDto> callback) {
        if (body == null || !body.isValid()) {
            if (body != null) body.takeToken();
            callback.onFailure(Failure.unknown(true));
            return;
        }
        callback.onSuccess(body);
    }

    // ----------------------------------------------------------- preflight

    @Nullable private Failure preflight(@Nullable String idempotencyKey, @Nullable Object body,
                                        int maxBytes) {
        if (idempotencyKey != null && idempotencyKey.isBlank()) {
            return Failure.local(Failure.Kind.VALIDATION, 400,
                    "VALIDATION_FAILED", "Idempotency-Key");
        }
        if (body == null) {
            return Failure.local(Failure.Kind.VALIDATION, 400, "VALIDATION_FAILED", "body");
        }
        byte[] encoded = encode(body);
        if (encoded == null) {
            return Failure.local(Failure.Kind.VALIDATION, 400, "VALIDATION_FAILED", "body");
        }
        if (encoded.length > maxBytes) {
            return Failure.local(Failure.Kind.PAYLOAD_TOO_LARGE, 413,
                    "PAYLOAD_TOO_LARGE", "body");
        }
        return null;
    }

    @Nullable private Failure preflightCommands(@Nullable CommandsRequest request) {
        if (request == null) {
            return Failure.local(Failure.Kind.VALIDATION, 400, "VALIDATION_FAILED", "commands");
        }
        byte[] encoded = encode(request);
        if (encoded == null) {
            return Failure.local(Failure.Kind.VALIDATION, 400, "VALIDATION_FAILED", "commands");
        }
        if (encoded.length > OwnerBotDtos.MAX_COMMAND_BODY_BYTES) {
            return Failure.local(Failure.Kind.PAYLOAD_TOO_LARGE, 413,
                    "PAYLOAD_TOO_LARGE", "body");
        }
        if (!OwnerBotDtos.isValidCommandsRequest(request)) {
            return Failure.local(Failure.Kind.VALIDATION, 400, "VALIDATION_FAILED", "commands");
        }
        return null;
    }

    @Nullable private byte[] encode(@Nullable Object body) {
        if (body == null) return null;
        try {
            @SuppressWarnings("unchecked")
            JsonAdapter<Object> adapter = (JsonAdapter<Object>) moshi.adapter(body.getClass());
            String json = adapter.toJson(body);
            return json == null ? null : json.getBytes(StandardCharsets.UTF_8);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    // -------------------------------------------------------------- enqueue

    private interface Result<T> {
        void success(@Nullable T body);
        void failure(Failure failure);
    }

    private static final class Gate<T> {
        boolean cancelled;
        boolean terminated;
        Result<T> result;
        Runnable cleanup;
        Call<T> call;
    }

    /**
     * Cancellable single-call gate. Terminal/cancel paths null the callback,
     * cleanup and Retrofit call references so cancelled or late responses cannot
     * publish or retain secret-bearing request/callback closures.
     */
    private static <T> Cancellable enqueue(Supplier<Call<T>> factory, Result<T> result,
                                           Runnable cleanup, boolean mutation,
                                           boolean allowEmptyBody) {
        final Call<T> call;
        try {
            call = Objects.requireNonNull(factory.get());
        } catch (RuntimeException failure) {
            cleanup.run();
            result.failure(Failure.unknown(mutation));
            return () -> { };
        }
        Gate<T> gate = new Gate<>();
        gate.result = result;
        gate.cleanup = cleanup;
        gate.call = call;
        try {
            call.enqueue(new retrofit2.Callback<T>() {
                @Override public void onResponse(Call<T> ignored, Response<T> response) {
                    synchronized (gate) {
                        if (gate.cancelled || gate.terminated) return;
                        Result<T> publish = gate.result;
                        Runnable clean = gate.cleanup;
                        if (!response.isSuccessful()) {
                            Failure failure = mapFailure(response.code(),
                                    response.errorBody(), response.headers().get("Retry-After"),
                                    mutation);
                            terminate(gate);
                            if (clean != null) clean.run();
                            if (publish != null) publish.failure(failure);
                            return;
                        }
                        T body = response.body();
                        if (body == null && !allowEmptyBody) {
                            terminate(gate);
                            if (clean != null) clean.run();
                            if (publish != null) publish.failure(Failure.unknown(mutation));
                            return;
                        }
                        terminate(gate);
                        if (clean != null) clean.run();
                        if (publish != null) publish.success(body);
                    }
                }

                @Override public void onFailure(Call<T> ignored, Throwable failure) {
                    synchronized (gate) {
                        if (gate.cancelled || gate.terminated) return;
                        Result<T> publish = gate.result;
                        Runnable clean = gate.cleanup;
                        terminate(gate);
                        if (clean != null) clean.run();
                        if (publish != null) publish.failure(failure instanceof IOException
                                ? Failure.offline(mutation)
                                : Failure.unknown(mutation));
                    }
                }
            });
        } catch (RuntimeException failure) {
            synchronized (gate) {
                if (!gate.terminated) {
                    Result<T> publish = gate.result;
                    Runnable clean = gate.cleanup;
                    terminate(gate);
                    if (clean != null) clean.run();
                    if (publish != null) publish.failure(Failure.unknown(mutation));
                }
            }
        }
        return () -> {
            Call<T> toCancel;
            Runnable clean;
            synchronized (gate) {
                if (gate.cancelled || gate.terminated) return;
                gate.cancelled = true;
                toCancel = gate.call;
                clean = gate.cleanup;
                terminate(gate);
            }
            if (clean != null) clean.run();
            if (toCancel != null) toCancel.cancel();
        };
    }

    private static <T> void terminate(Gate<T> gate) {
        gate.terminated = true;
        gate.result = null;
        gate.cleanup = null;
        gate.call = null;
    }

    // -------------------------------------------------------------- failure

    static Failure mapFailure(int status, @Nullable ResponseBody body,
                              @Nullable String retryAfterHeader, boolean mutation) {
        String raw = null;
        if (body != null) {
            try {
                raw = body.string();
            } catch (IOException ignored) {
                raw = null;
            }
        }
        return mapFailureBody(status, raw, retryAfterHeader, mutation);
    }

    static Failure mapFailureBody(int status, @Nullable String raw,
                                  @Nullable String retryAfterHeader, boolean mutation) {
        String code = null;
        Map<String, Object> details = Collections.emptyMap();
        if (raw != null && !raw.isBlank()) {
            try {
                ErrorResponse parsed = errorAdapterForParsing().fromJson(raw);
                if (parsed != null && parsed.getError() != null) {
                    code = parsed.getError().getCode();
                    Map<String, Object> rawDetails = parsed.getError().getDetails();
                    if (rawDetails != null && !rawDetails.isEmpty()) {
                        details = new java.util.LinkedHashMap<>(rawDetails);
                    }
                }
            } catch (IOException | RuntimeException ignored) {
                details = Collections.emptyMap();
            }
        }
        ApiCalls.Failure base = ApiCalls.parseFailure(status, raw, retryAfterHeader);
        if ((code == null || code.isBlank()) && base.getCode() != null) {
            code = base.getCode();
        }
        Failure.Kind kind = kindOf(status, code);
        boolean uncertain = mutation && (status == 0 || status == 408 || status >= 500);
        return new Failure(kind, status, code, details, base.getRetryAfterSeconds(),
                false, uncertain);
    }

    private static JsonAdapter<ErrorResponse> errorAdapterForParsing() {
        return PARSING_ERROR_ADAPTER;
    }

    private static final JsonAdapter<ErrorResponse> PARSING_ERROR_ADAPTER =
            new Moshi.Builder().build().adapter(ErrorResponse.class);

    private static Failure.Kind kindOf(int status, @Nullable String code) {
        if ("TOKEN_ALREADY_ISSUED".equals(code) || "BOT_IDEMPOTENCY_CONFLICT".equals(code)
                || "BOT_USERNAME_TAKEN".equals(code) || "BOT_WEBHOOK_ACTIVE".equals(code)
                || "BOT_POLL_CONFLICT".equals(code) || "BOT_DELIVERY_CHANGED".equals(code)
                || status == 409) {
            return Failure.Kind.CONFLICT;
        }
        if ("RATE_LIMITED".equals(code) || "BOT_QUEUE_FULL".equals(code) || status == 429) {
            return Failure.Kind.RATE_LIMITED;
        }
        if ("BOT_WEBHOOK_KEY_MISSING".equals(code) || status == 503) {
            return Failure.Kind.SERVICE_UNAVAILABLE;
        }
        if ("PAYLOAD_TOO_LARGE".equals(code) || status == 413) {
            return Failure.Kind.PAYLOAD_TOO_LARGE;
        }
        if (status == 401) return Failure.Kind.UNAUTHORIZED;
        if (status == 404 || "BOT_NOT_FOUND".equals(code)) return Failure.Kind.NOT_FOUND;
        if (status == 400 || status == 422 || "VALIDATION_FAILED".equals(code)) {
            return Failure.Kind.VALIDATION;
        }
        if (status >= 500) return Failure.Kind.SERVICE_UNAVAILABLE;
        return Failure.Kind.UNKNOWN;
    }
}
