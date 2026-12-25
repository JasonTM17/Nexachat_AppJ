package com.nexachat.notification.service;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.network.api.DeviceTokenApi;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.data.support.TimeAndJwt;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import javax.inject.Singleton;
import retrofit2.Call;
import retrofit2.Response;
import com.nexachat.notification.policy.DeviceTokenDiagnostics;
/** Persists FCM token changes and queues authenticated server synchronization. */
@Singleton
public final class DeviceTokenRegistrationManager {
    /** Logout waits briefly for the unregister so it lands before bearer revocation. */
    private static final long LOGOUT_UNREGISTER_TIMEOUT_SECONDS = 5L;

    private final TokenStore tokenStore;
    private final DeviceTokenApi deviceTokenApi;
    private final DeviceTokenWorkScheduler scheduler;
    private final Moshi moshi;

    @Inject
    public DeviceTokenRegistrationManager(
            @NonNull TokenStore tokenStore,
            @NonNull DeviceTokenApi deviceTokenApi,
            @NonNull DeviceTokenWorkScheduler scheduler,
            @NonNull Moshi moshi) {
        this.tokenStore = Objects.requireNonNull(tokenStore, "tokenStore");
        this.deviceTokenApi = Objects.requireNonNull(deviceTokenApi, "deviceTokenApi");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.moshi = Objects.requireNonNull(moshi, "moshi");
    }

    /** Saves every token callback and queues registration only for an active session. */
    @NonNull
    public Completable onNewToken(@NonNull String token) {
        if (token.isBlank()) {
            DeviceTokenDiagnostics.info(DeviceTokenDiagnostics.TOKEN_BLANK);
            return Completable.complete();
        }
        return tokenStore.saveFcmDeviceToken(token)
                .andThen(tokenStore.readTokens()
                        .map(ignored -> true)
                        .defaultIfEmpty(false)
                        .doOnSuccess(hasSession -> {
                            if (hasSession) {
                                DeviceTokenDiagnostics.info(
                                        DeviceTokenDiagnostics.TOKEN_STORED_SESSION);
                                scheduler.enqueueSync();
                            } else {
                                DeviceTokenDiagnostics.info(
                                        DeviceTokenDiagnostics.TOKEN_STORED_NO_SESSION);
                            }
                        })
                        .ignoreElement())
                .doOnError(error -> DeviceTokenDiagnostics.warnError(error.getClass()));
    }

    /** Called after login and successful or transient session restoration. */
    @NonNull
    public Completable onSessionAvailable() {
        DeviceTokenDiagnostics.info(DeviceTokenDiagnostics.SESSION_AVAILABLE);
        return Completable.fromAction(scheduler::enqueueSync);
    }

    /**
     * Persists a pending unregister before logout clears the active session,
     * then awaits a bounded server DELETE while the session bearer is still
     * valid. Offline/5xx/timeout failures keep the encrypted pending request
     * and schedule WorkManager retry without failing the logout call.
     */
    @NonNull
    public Completable onLogout() {
        return tokenStore.readTokens()
                .flatMapCompletable(tokens -> tokenStore.readFcmDeviceToken()
                        .flatMapCompletable(token -> {
                            String ownerUserId = TimeAndJwt.userIdFromJwt(
                                    tokens.getAccessToken(), moshi);
                            return tokenStore.savePendingDeviceTokenUnregister(
                                            token, ownerUserId)
                                    .andThen(attemptUnregister(
                                            token, ownerUserId, tokens.getAccessToken()));
                        }))
                .onErrorComplete();
    }

    private Completable attemptUnregister(
            @NonNull String token,
            @Nullable String ownerUserId,
            @NonNull String accessToken) {
        return Completable.defer(() -> {
            final Call<Void> call;
            try {
                call = deviceTokenApi.unregister(
                        new DeviceTokenApi.UnregisterRequest(token), "Bearer " + accessToken);
            } catch (RuntimeException unavailable) {
                scheduleRetry();
                return Completable.complete();
            }
            return Single.fromCallable(call::execute)
                    .timeout(LOGOUT_UNREGISTER_TIMEOUT_SECONDS, TimeUnit.SECONDS,
                            Schedulers.io())
                    .flatMapCompletable(response -> {
                        if (response.isSuccessful()) {
                            return tokenStore.clearPendingDeviceTokenUnregister(
                                    token, ownerUserId);
                        }
                        scheduleRetry();
                        return Completable.complete();
                    })
                    .onErrorResumeNext(error -> {
                        scheduleRetry();
                        return Completable.complete();
                    });
        });
    }

    private void scheduleRetry() {
        try {
            scheduler.enqueueSync();
        } catch (RuntimeException ignored) {
            // The encrypted pending request remains for the next session-triggered sync.
        }
    }
}
