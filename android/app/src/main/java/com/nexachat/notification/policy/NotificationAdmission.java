package com.nexachat.notification.policy;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.database.AppDatabase;
import com.nexachat.core.database.dao.ConversationDao;
import com.nexachat.core.database.entity.ConversationEntity;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.sync.SyncEngine;
import com.nexachat.data.support.TimeAndJwt;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Scheduler;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.IOException;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javax.inject.Inject;
import javax.inject.Provider;
import javax.inject.Singleton;
/** Fails closed unless the current account, session revision and cached membership all match. */
@Singleton
public final class NotificationAdmission {
    private final TokenRefresher tokenRefresher;
    private final TokenStore tokenStore;
    private final AppDatabase appDatabase;
    private final ConversationDao conversationDao;
    private final SyncEngine syncEngine;
    private final Moshi moshi;
    private final Scheduler ioScheduler;
    /** Lazily resolved so the cold FCM path never builds the inbox graph unnecessarily. */
    @Nullable private final Provider<ConversationRepository> conversationRepositoryProvider;

    @Inject
    public NotificationAdmission(
            @NonNull TokenRefresher tokenRefresher,
            @NonNull TokenStore tokenStore,
            @NonNull AppDatabase appDatabase,
            @NonNull ConversationDao conversationDao,
            @NonNull SyncEngine syncEngine,
            @NonNull Moshi moshi,
            @NonNull Provider<ConversationRepository> conversationRepositoryProvider) {
        this(tokenRefresher, tokenStore, appDatabase, conversationDao, syncEngine, moshi,
                Schedulers.io(), conversationRepositoryProvider);
    }

    @VisibleForTesting
    public NotificationAdmission(
            @NonNull TokenRefresher tokenRefresher,
            @NonNull TokenStore tokenStore,
            @NonNull AppDatabase appDatabase,
            @NonNull ConversationDao conversationDao,
            @NonNull SyncEngine syncEngine,
            @NonNull Moshi moshi) {
        this(tokenRefresher, tokenStore, appDatabase, conversationDao, syncEngine, moshi,
                Schedulers.io(), null);
    }

    @VisibleForTesting
    public NotificationAdmission(
            @NonNull TokenRefresher tokenRefresher,
            @NonNull TokenStore tokenStore,
            @NonNull AppDatabase appDatabase,
            @NonNull ConversationDao conversationDao,
            @NonNull SyncEngine syncEngine,
            @NonNull Moshi moshi,
            @NonNull Scheduler ioScheduler) {
        this(tokenRefresher, tokenStore, appDatabase, conversationDao, syncEngine, moshi,
                ioScheduler, null);
    }

    @VisibleForTesting
    NotificationAdmission(
            @NonNull TokenRefresher tokenRefresher,
            @NonNull TokenStore tokenStore,
            @NonNull AppDatabase appDatabase,
            @NonNull ConversationDao conversationDao,
            @NonNull SyncEngine syncEngine,
            @NonNull Moshi moshi,
            @NonNull Scheduler ioScheduler,
            @Nullable Provider<ConversationRepository> conversationRepositoryProvider) {
        this.tokenRefresher = tokenRefresher;
        this.tokenStore = tokenStore;
        this.appDatabase = appDatabase;
        this.conversationDao = conversationDao;
        this.syncEngine = syncEngine;
        this.moshi = moshi;
        this.ioScheduler = ioScheduler;
        this.conversationRepositoryProvider = conversationRepositoryProvider;
    }

    /**
     * Captures the current account epoch for a recipient-bound push without
     * reading or syncing conversation membership. Durable message work uses
     * this on a cold FCM wake so a slow sync cannot drop the push; the worker
     * hydrates membership with WorkManager retries before publishing.
     */
    @NonNull
    public Maybe<NotificationSession> admitAudience(@Nullable String recipientId) {
        if (!hasText(recipientId)) return Maybe.empty();
        return currentCredential(null)
                .filter(credential -> recipientId.equals(
                        TimeAndJwt.userIdFromJwt(credential.accessToken, moshi)))
                .filter(credential -> tokenRefresher.isSessionCurrent(credential.epoch))
                .map(credential -> new NotificationSession(recipientId, credential.epoch))
                .subscribeOn(ioScheduler);
    }

    /**
     * Worker preflight: true when the queued account/epoch/membership is
     * current, hydrating a never-cached conversation through an authoritative
     * sync (and then the newest inbox page for a brand-new chat) when needed.
     * Retryable network failures propagate so WorkManager retries.
     */
    @NonNull
    public Single<Boolean> ensureCurrent(
            @NonNull String recipientId, long sessionEpoch, @NonNull String conversationId) {
        if (!hasText(recipientId) || !hasText(conversationId) || sessionEpoch <= 0L) {
            return Single.just(false);
        }
        return isCurrent(recipientId, sessionEpoch, conversationId)
                .flatMap(current -> {
                    if (current) return Single.just(true);
                    return currentCredential(sessionEpoch)
                            .filter(credential -> recipientId.equals(
                                    TimeAndJwt.userIdFromJwt(credential.accessToken, moshi)))
                            .flatMap(ignored -> hydrateConversationRow(conversationId, sessionEpoch))
                            .map(ignored -> true)
                            .defaultIfEmpty(false);
                })
                .subscribeOn(ioScheduler);
    }

    /** Captures a currently active account epoch only when it matches the push audience. */
    @NonNull
    public Maybe<NotificationSession> admitPush(
            @Nullable String recipientId, @Nullable String conversationId) {
        if (!hasText(recipientId) || !hasText(conversationId)) return Maybe.empty();
        return currentCredential(null)
                .filter(credential -> recipientId.equals(
                        TimeAndJwt.userIdFromJwt(credential.accessToken, moshi)))
                .filter(credential -> tokenRefresher.isSessionCurrent(credential.epoch))
                .flatMap(credential -> hydrateConversationRow(conversationId, credential.epoch)
                        .map(ignored -> new NotificationSession(recipientId, credential.epoch)))
                .subscribeOn(ioScheduler);
    }

    /**
     * Captures the signed-in account for a push that names no audience, such as
     * a streak reminder. The subject is read from the stored token rather than
     * the payload, so a push can never address an account that is not signed in.
     */
    @NonNull
    public Maybe<NotificationSession> admitCurrentSession(@Nullable String conversationId) {
        if (!hasText(conversationId)) return Maybe.empty();
        return currentCredential(null)
                .flatMap(credential -> {
                    String recipientId = TimeAndJwt.userIdFromJwt(credential.accessToken, moshi);
                    if (!hasText(recipientId)) return Maybe.empty();
                    return hydrateConversationRow(conversationId, credential.epoch)
                            .filter(ignored -> tokenRefresher.isSessionCurrent(credential.epoch))
                            .map(ignored -> new NotificationSession(recipientId, credential.epoch));
                })
                .subscribeOn(ioScheduler);
    }

    /**
     * Membership row for the push's conversation, hydrating through an
     * authoritative delta sync and then a page-one inbox refresh when Room has
     * never cached a brand-new conversation (fresh install, cleared storage, or a
     * new chat created while the app was closed). A conversation absent after
     * both authoritative reads still fails closed.
     */
    @NonNull
    private Maybe<ConversationEntity> hydrateConversationRow(
            @NonNull String conversationId, long epoch) {
        return Maybe.defer(() -> {
            if (!tokenRefresher.isSessionCurrent(epoch)) return Maybe.empty();
            return conversationDao.byId(conversationId)
                    .filter(ignored -> tokenRefresher.isSessionCurrent(epoch))
                    .switchIfEmpty(Maybe.defer(() -> {
                        // A stale epoch must not trigger a sync/inbox read under a newer account.
                        if (!tokenRefresher.isSessionCurrent(epoch)) return Maybe.empty();
                        return syncEngine.sync()
                                .andThen(Maybe.defer(() -> conversationDao.byId(conversationId)
                                        .filter(ignored -> tokenRefresher.isSessionCurrent(epoch))));
                    }))
                    .switchIfEmpty(Maybe.defer(() -> {
                        if (!tokenRefresher.isSessionCurrent(epoch)) return Maybe.empty();
                        return hydrateFromInbox(conversationId, epoch)
                                .flatMapMaybe(optional -> optional.isPresent()
                                        ? Maybe.just(optional.get())
                                        : Maybe.empty());
                    }));
        });
    }

    /**
     * Refreshes the default inbox page, then the archived page, so a push for a
     * new conversation has a local membership row. Retryable failures propagate so
     * WorkManager can retry instead of silently dropping the alert.
     */
    @NonNull
    private Single<Optional<ConversationEntity>> hydrateFromInbox(
            @NonNull String conversationId, long epoch) {
        Provider<ConversationRepository> provider = conversationRepositoryProvider;
        if (provider == null) return Single.just(Optional.empty());
        final ConversationRepository repository;
        try {
            repository = provider.get();
        } catch (RuntimeException unavailable) {
            return Single.error(new IOException("inbox repository unavailable"));
        }
        return refreshInboxPage(repository, false, conversationId, epoch)
                .flatMap(found -> found.isPresent()
                        ? Single.just(found)
                        : refreshInboxPage(repository, true, conversationId, epoch));
    }

    @NonNull
    private Single<Optional<ConversationEntity>> refreshInboxPage(
            @NonNull ConversationRepository repository,
            boolean archived,
            @NonNull String conversationId,
            long epoch) {
        final Single<Result<Boolean>> refresh;
        try {
            refresh = repository.hydrateConversationFromInbox(conversationId, archived);
        } catch (RuntimeException failure) {
            return Single.error(new IOException("inbox refresh unavailable"));
        }
        return refresh
                .flatMap(result -> {
                    if (result instanceof Result.Failure<?> failure) {
                        if (isRetryable(failure.getError())) {
                            return Single.error(new IOException("inbox refresh failed"));
                        }
                        return Single.just(Optional.empty());
                    }
                    if (!tokenRefresher.isSessionCurrent(epoch)) {
                        return Single.just(Optional.empty());
                    }
                    return conversationDao.byId(conversationId)
                            .filter(ignored -> tokenRefresher.isSessionCurrent(epoch))
                            .map(Optional::of)
                            .defaultIfEmpty(Optional.empty());
                });
    }

    private static boolean isRetryable(@Nullable ApiError error) {
        if (error instanceof ApiError.Network || error instanceof ApiError.Timeout
                || error instanceof ApiError.RateLimited) {
            return true;
        }
        if (error instanceof ApiError.Unknown unknown) {
            int status = unknown.getHttpStatus();
            return status < 0 || status == 401 || status == 408 || status == 425
                    || status == 429 || status >= 500;
        }
        return false;
    }

    /** Rechecks audience and local membership before and after authoritative delta sync. */
    @NonNull
    public Single<Boolean> syncAndCheck(
            @NonNull String recipientId, long sessionEpoch, @NonNull String conversationId) {
        return isCurrent(recipientId, sessionEpoch, conversationId)
                .flatMap(current -> current
                        ? syncEngine.sync().andThen(isCurrent(
                                recipientId, sessionEpoch, conversationId))
                        : Single.just(false))
                .subscribeOn(ioScheduler);
    }

    @NonNull
    public Single<Boolean> isCurrent(
            @NonNull String recipientId, long sessionEpoch, @NonNull String conversationId) {
        return currentCredential(sessionEpoch)
                .filter(credential -> recipientId.equals(
                        TimeAndJwt.userIdFromJwt(credential.accessToken, moshi)))
                .filter(credential -> tokenRefresher.isSessionCurrent(credential.epoch))
                .flatMap(ignored -> conversationDao.byId(conversationId)
                        .map(row -> tokenRefresher.isSessionCurrent(sessionEpoch)))
                .defaultIfEmpty(false);
    }

    /**
     * Fences a short notification or navigation side effect with the session
     * epoch, token subject, and local membership row in the same Room transaction.
     * This uses the same session-lock then database-lock order as SyncEngine.
     */
    public boolean runIfCurrent(
            @NonNull String recipientId,
            long sessionEpoch,
            @NonNull String conversationId,
            @NonNull Consumer<ConversationEntity> action) {
        if (!hasText(recipientId) || !hasText(conversationId) || sessionEpoch <= 0L) {
            return false;
        }
        AtomicBoolean actionRan = new AtomicBoolean(false);
        boolean sessionCurrent = tokenRefresher.runIfSessionCurrent(sessionEpoch, () ->
                {
                    Tokens tokens = tokenStore.readTokens().blockingGet();
                    if (tokens == null || !recipientId.equals(
                            TimeAndJwt.userIdFromJwt(tokens.getAccessToken(), moshi))) {
                        return;
                    }
                    appDatabase.runInTransaction(() -> {
                        if (!tokenRefresher.isSessionCurrent(sessionEpoch)) return;
                        ConversationEntity conversation = conversationDao.byIdSync(conversationId);
                        if (conversation == null) return;
                        action.accept(conversation);
                        actionRan.set(true);
                    });
                });
        return sessionCurrent && actionRan.get();
    }

    private Maybe<SessionCredential> currentCredential(@Nullable Long expectedEpoch) {
        long observedEpoch = tokenRefresher.sessionEpoch();
        if (expectedEpoch != null) {
            if (observedEpoch != expectedEpoch || !tokenRefresher.isSessionCurrent(expectedEpoch)) {
                return Maybe.empty();
            }
            return tokenStore.readTokens()
                    .filter(ignored -> tokenRefresher.isSessionCurrent(expectedEpoch))
                    .map(tokens -> new SessionCredential(tokens, expectedEpoch));
        }
        if (tokenRefresher.isSessionCurrent(observedEpoch)) {
            return tokenStore.readTokens()
                    .filter(ignored -> tokenRefresher.isSessionCurrent(observedEpoch))
                    .map(tokens -> new SessionCredential(tokens, observedEpoch));
        }
        return tokenRefresher.refreshIfNeeded(null).flatMapMaybe(accessToken -> {
            Optional<String> restored = accessToken;
            if (restored.isEmpty()) return Maybe.empty();
            long currentEpoch = tokenRefresher.sessionEpoch();
            return tokenRefresher.isSessionCurrent(currentEpoch)
                    ? Maybe.just(new SessionCredential(restored.get(), currentEpoch))
                    : Maybe.empty();
        });
    }

    private static boolean hasText(@Nullable String value) {
        return value != null && !value.isBlank();
    }

    private static final class SessionCredential {
        private final String accessToken;
        private final long epoch;

        private SessionCredential(Tokens tokens, long epoch) {
            this(tokens.getAccessToken(), epoch);
        }

        private SessionCredential(String accessToken, long epoch) {
            this.accessToken = accessToken;
            this.epoch = epoch;
        }
    }

    public record NotificationSession(String recipientId, long sessionEpoch) { }
}
