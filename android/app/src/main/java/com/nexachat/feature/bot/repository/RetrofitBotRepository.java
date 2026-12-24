package com.nexachat.feature.bot.repository;


import com.nexachat.feature.bot.api.BotApi;
import com.nexachat.feature.bot.dto.BotDto;
import com.nexachat.feature.bot.dto.BotPageDto;
import com.nexachat.feature.bot.dto.ConversationBotsDto;
import androidx.annotation.Nullable;
import com.nexachat.core.network.dto.ErrorResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import okhttp3.ResponseBody;
import retrofit2.Call;
import retrofit2.Response;

/** Network failures are typed; raw server messages never become UI copy. */
public final class RetrofitBotRepository implements BotRepository {
    public static final int MAX_DISCOVERY_QUERY_LENGTH = 32;
    public static final int MIN_DISCOVERY_LIMIT = 1;
    public static final int MAX_DISCOVERY_LIMIT = 50;
    private static final Pattern CURSOR = Pattern.compile("[A-Za-z0-9_-]{1,"
            + BotPageDto.MAX_CURSOR_LENGTH + "}");

    private final BotApi api;
    public RetrofitBotRepository(BotApi api) { this.api = Objects.requireNonNull(api); }

    @Override public Cancellable catalog(CatalogCallback callback) {
        return enqueue(api::catalog, new Result<List<BotDto>>() {
            public void success(List<BotDto> body) {
                List<BotDto> verified = new ArrayList<>();
                for (BotDto bot : body) {
                    BotDto copy = bot == null ? null : bot.verifiedCopy();
                    if (copy == null) { callback.onFailure(Failure.UNKNOWN); return; }
                    verified.add(copy);
                }
                callback.onSuccess(List.copyOf(verified));
            }
            public void failure(Failure failure) { callback.onFailure(failure); }
        });
    }
    @Override public Cancellable load(String conversationId, Callback callback) {
        return conversation(() -> api.list(conversationId), callback);
    }
    @Override public Cancellable setInstalled(String conversationId, String username,
                                              boolean installed, Callback callback) {
        return conversation(() -> installed ? api.install(conversationId, username)
                : api.remove(conversationId, username), callback);
    }
    @Override public Cancellable discover(String query, int limit, @Nullable String cursor,
                                          DiscoveryCallback callback) {
        if (callback == null) return () -> { };
        String normalized;
        try { normalized = normalizeDiscoveryQuery(query); }
        catch (IllegalArgumentException invalid) {
            callback.onFailure(Failure.VALIDATION);
            return () -> { };
        }
        if (limit < MIN_DISCOVERY_LIMIT || limit > MAX_DISCOVERY_LIMIT) {
            callback.onFailure(Failure.VALIDATION);
            return () -> { };
        }
        String boundCursor = cursor == null || cursor.isBlank() ? null : cursor;
        if (boundCursor != null && !CURSOR.matcher(boundCursor).matches()) {
            callback.onFailure(Failure.VALIDATION);
            return () -> { };
        }
        final String queryValue = normalized;
        return enqueue(() -> api.discover(queryValue, limit, boundCursor), new Result<BotPageDto>() {
            public void success(BotPageDto body) {
                BotPageDto verified = body == null ? null : body.verifiedCopy();
                if (verified == null) callback.onFailure(Failure.UNKNOWN);
                else callback.onSuccess(verified);
            }
            public void failure(Failure failure) { callback.onFailure(failure); }
        });
    }
    /** Same normalization as discovery UI: trim, drop one leading @, lowercase, bounded. */
    public static String normalizeDiscoveryQuery(@Nullable String raw) {
        String normalized = raw == null ? "" : raw.trim();
        if (normalized.startsWith("@")) normalized = normalized.substring(1);
        normalized = normalized.toLowerCase(Locale.ROOT);
        if (normalized.length() > MAX_DISCOVERY_QUERY_LENGTH) {
            throw new IllegalArgumentException("Discovery query is too long");
        }
        if (normalized.indexOf('\u0000') >= 0) {
            throw new IllegalArgumentException("Discovery query contains an unsupported character");
        }
        return normalized;
    }
    private Cancellable conversation(Supplier<Call<ConversationBotsDto>> factory, Callback callback) {
        return enqueue(factory, new Result<ConversationBotsDto>() {
            public void success(ConversationBotsDto body) {
                ConversationBotsDto verified = body == null ? null : body.verifiedCopy();
                if (verified == null) callback.onFailure(Failure.UNKNOWN);
                else callback.onSuccess(verified);
            }
            public void failure(Failure failure) { callback.onFailure(failure); }
        });
    }
    private interface Result<T> {
        void success(T body);
        void failure(Failure failure);
    }

    private static final class Gate<T> {
        final Object lock = new Object();
        boolean cancelled;
        boolean terminal;
        Call<T> call;
        Result<T> result;
        Gate(Result<T> result) { this.result = result; }
    }

    private static <T> Cancellable enqueue(Supplier<Call<T>> factory, Result<T> result) {
        final Call<T> call;
        try { call = Objects.requireNonNull(factory.get()); }
        catch (RuntimeException failure) {
            result.failure(Failure.UNKNOWN);
            return () -> { };
        }
        Gate<T> gate = new Gate<>(result);
        gate.call = call;
        try {
            call.enqueue(new retrofit2.Callback<T>() {
                @Override public void onResponse(Call<T> ignored, Response<T> response) {
                    Result<T> deliver;
                    Failure failure = null;
                    synchronized (gate.lock) {
                        if (gate.cancelled || gate.terminal) return;
                        gate.terminal = true;
                        gate.call = null;
                        if (!response.isSuccessful()) {
                            failure = mapFailure(response.code(), response.errorBody());
                        } else if (response.body() == null) {
                            failure = Failure.UNKNOWN;
                        }
                        deliver = gate.result;
                        gate.result = null;
                    }
                    if (failure != null) deliver.failure(failure);
                    else deliver.success(response.body());
                }
                @Override public void onFailure(Call<T> ignored, Throwable failure) {
                    Result<T> deliver;
                    synchronized (gate.lock) {
                        if (gate.cancelled || gate.terminal) return;
                        gate.terminal = true;
                        gate.call = null;
                        deliver = gate.result;
                        gate.result = null;
                    }
                    deliver.failure(failure instanceof IOException ? Failure.OFFLINE : Failure.UNKNOWN);
                }
            });
        } catch (RuntimeException failure) {
            Result<T> deliver;
            synchronized (gate.lock) {
                if (gate.cancelled || gate.terminal) return () -> { };
                gate.terminal = true;
                gate.call = null;
                deliver = gate.result;
                gate.result = null;
            }
            deliver.failure(Failure.UNKNOWN);
        }
        return () -> {
            Call<T> toCancel;
            synchronized (gate.lock) {
                if (gate.terminal || gate.cancelled) return;
                gate.cancelled = true;
                toCancel = gate.call;
                gate.call = null;
                gate.result = null;
            }
            if (toCancel != null) toCancel.cancel();
        };
    }

    public static Failure mapFailure(int status, @Nullable ResponseBody body) {
        String code = ErrorResponse.errorCodeOf(readBody(body));
        if (status == 429 || "RATE_LIMITED".equals(code)) return Failure.RATE_LIMITED;
        if ("NOT_ADMIN".equals(code)) return Failure.NOT_ADMIN;
        if ("BLOCKED".equals(code)) return Failure.BLOCKED;
        if ("E2EE_AI_UNAVAILABLE".equals(code) || "E2EE_ENABLED".equals(code) || "E2EE_REQUIRED".equals(code)
                || "E2EE_NOT_SUPPORTED".equals(code)) return Failure.E2EE;
        if ("NOT_MEMBER".equals(code) || status == 403) return Failure.NOT_MEMBER;
        if (status == 401) return Failure.UNAUTHORIZED;
        if (status == 404) return Failure.NOT_FOUND;
        if ("VALIDATION_FAILED".equals(code) || status == 400) return Failure.VALIDATION;
        return Failure.UNKNOWN;
    }
    private static String readBody(ResponseBody body) {
        if (body == null) return null;
        try { return body.string(); }
        catch (IOException ignored) { return null; }
    }
}
