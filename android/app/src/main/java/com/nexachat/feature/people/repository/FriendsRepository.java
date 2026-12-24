package com.nexachat.feature.people.repository;


import com.nexachat.feature.people.api.FriendsApi;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.dto.FriendOverviewDto;
import com.nexachat.core.network.dto.FriendPersonDto;
import com.nexachat.data.support.SessionOperationTracker;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import javax.inject.Inject;
import javax.inject.Singleton;
import retrofit2.Call;

/**
 * Wire boundary for the web-parity friends overview. Maps the server's
 * deliberately public person rows into immutable models, binds each call to
 * the originating session epoch, and keeps HTTP status information available
 * for stale/cooldown classification.
 */
@Singleton
public final class FriendsRepository {

    public record Person(
            @NonNull String userId,
            @NonNull String displayName,
            @Nullable String avatarUrl,
            @Nullable String aliasName) {
        public Person {
            Objects.requireNonNull(userId, "userId");
            Objects.requireNonNull(displayName, "displayName");
        }

        public Person(
                @NonNull String userId, @NonNull String displayName, @Nullable String avatarUrl) {
            this(userId, displayName, avatarUrl, null);
        }

        /** Label shown in rows: the owner alias beats the profile name when non-blank. */
        @NonNull
        public String label() {
            return aliasName != null && !aliasName.isBlank() ? aliasName.trim() : displayName;
        }

        /** Copy carrying the alias resolved from the owner's contact directory. */
        @NonNull
        public Person withAlias(@Nullable String rawAlias) {
            String normalized = rawAlias == null ? null : rawAlias.trim();
            if (normalized != null && normalized.isEmpty()) {
                normalized = null;
            }
            return Objects.equals(aliasName, normalized)
                    ? this
                    : new Person(userId, displayName, avatarUrl, normalized);
        }
    }

    public record Overview(
            @NonNull List<Person> suggestions,
            @NonNull List<Person> incoming,
            @NonNull List<Person> outgoing,
            @NonNull List<Person> friends) {
        public Overview {
            suggestions = List.copyOf(suggestions);
            incoming = List.copyOf(incoming);
            outgoing = List.copyOf(outgoing);
            friends = List.copyOf(friends);
        }
    }

    public enum Action {
        REQUEST("request"),
        ACCEPT("accept"),
        DECLINE("decline"),
        CANCEL("cancel"),
        HIDE("hide");

        private final String route;

        Action(String route) {
            this.route = route;
        }

        public String route() {
            return route;
        }
    }

    private final FriendsApi api;
    private final SessionOperationTracker operations;
    private final TokenRefresher tokenRefresher;

    @Inject
    public FriendsRepository(
            @NonNull FriendsApi api,
            @NonNull SessionOperationTracker operations,
            @NonNull TokenRefresher tokenRefresher) {
        this.api = Objects.requireNonNull(api, "api");
        this.operations = Objects.requireNonNull(operations, "operations");
        this.tokenRefresher = Objects.requireNonNull(tokenRefresher, "tokenRefresher");
    }

    @NonNull
    public Single<Result<Overview>> overview() {
        return request(api::overview, FriendsRepository::mapOverviewResult);
    }

    @NonNull
    public Single<Result<Void>> act(@NonNull Action action, @NonNull String userId) {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(userId, "userId");
        String target = userId.trim();
        if (target.isEmpty()) {
            return Single.just(Result.failure(new ApiError.Unknown("VALIDATION_FAILED")));
        }
        return request(
                session -> actCall(action, target, session),
                FriendsRepository::mapActResult);
    }

    private Call<Void> actCall(
            @NonNull Action action,
            @NonNull String userId,
            @NonNull SessionBoundRequest session) {
        return switch (action) {
            case REQUEST -> api.request(userId, session);
            case ACCEPT -> api.accept(userId, session);
            case DECLINE -> api.decline(userId, session);
            case CANCEL -> api.cancel(userId, session);
            case HIDE -> api.hide(userId, session);
        };
    }

    private <W, T> Single<Result<T>> request(
            @NonNull Function<SessionBoundRequest, Call<W>> callFactory,
            @NonNull Function<ApiResult<W>, Result<T>> mapper) {
        long generation = operations.currentGeneration();
        return Single.<Result<T>>defer(() -> {
            if (!operations.isCurrent(generation)) {
                return Single.just(sessionExpired());
            }
            return operations.track(Single.<Result<T>>defer(() -> {
                        long epoch = tokenRefresher.sessionEpoch();
                        if (!operations.isCurrent(generation)) {
                            return Single.just(sessionExpired());
                        }
                        return ApiResult.safeApiCall(callFactory.apply(new SessionBoundRequest(epoch)))
                                .map(result -> operations.isCurrent(generation)
                                        && tokenRefresher.isSessionCurrent(epoch)
                                        ? mapper.apply(result)
                                        : FriendsRepository.<T>sessionExpired());
                    }))
                    .onErrorResumeNext(error -> operations.isCurrent(generation)
                            ? Single.error(error) : Single.just(sessionExpired()));
        }).subscribeOn(Schedulers.io());
    }

    private static <T> Result<T> sessionExpired() {
        return Result.failure(ApiError.SessionExpired.INSTANCE);
    }

    private static Result<Overview> mapOverviewResult(ApiResult<FriendOverviewDto> result) {
        if (result instanceof ApiResult.Success<?> success) {
            FriendOverviewDto body = (FriendOverviewDto) success.getBody();
            if (body == null) {
                return Result.failure(new ApiError.Unknown("UNEXPECTED_EMPTY_BODY"));
            }
            try {
                return new Result.Success<>(toModel(body));
            } catch (RuntimeException malformed) {
                return Result.failure(new ApiError.Unknown("UNEXPECTED_SHAPE"));
            }
        }
        return Result.failure(httpOrNetworkError(result));
    }

    private static Result<Void> mapActResult(ApiResult<Void> result) {
        if (result instanceof ApiResult.Success<?>) {
            return new Result.Success<>(null);
        }
        return Result.failure(httpOrNetworkError(result));
    }

    private static ApiError httpOrNetworkError(ApiResult<?> result) {
        if (result instanceof ApiResult.HttpError<?> http) {
            return ApiError.from(http.getStatus(), http.getErrorCode());
        }
        ApiResult.NetworkError<?> network = (ApiResult.NetworkError<?>) result;
        return new ApiError.Network(network.getCause().getMessage());
    }

    /** Keeps the mapping surface separate so tests can build models directly. */
    public static Overview toModel(@Nullable FriendOverviewDto dto) {
        if (dto == null) {
            throw new IllegalArgumentException("overview");
        }
        return new Overview(
                mapPeople(dto.getSuggestions()),
                mapPeople(dto.getIncoming()),
                mapPeople(dto.getOutgoing()),
                mapPeople(dto.getFriends()));
    }

    private static List<Person> mapPeople(@Nullable List<FriendPersonDto> rows) {
        if (rows == null) {
            return List.of();
        }
        List<Person> people = new ArrayList<>(rows.size());
        Set<String> seen = new LinkedHashSet<>();
        for (FriendPersonDto row : rows) {
            if (row == null) {
                continue;
            }
            String id = normalizeId(row.getUserId());
            if (id == null || !seen.add(id)) {
                continue;
            }
            String name = normalizeName(row.getDisplayName());
            String avatar = normalizeAvatar(row.getAvatarUrl());
            people.add(new Person(id, name, avatar));
        }
        return people;
    }

    @Nullable
    private static String normalizeId(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String normalizeName(@Nullable String raw) {
        if (raw == null) {
            return "NexaChat";
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? "NexaChat" : trimmed;
    }

    @Nullable
    private static String normalizeAvatar(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
