package com.nexachat.notification.service;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.network.api.DeviceTokenApi;
import com.nexachat.core.storage.SessionSnapshot;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.TokenStore.PendingDeviceTokenUnregister;
import com.nexachat.core.storage.Tokens;
import com.nexachat.data.support.TimeAndJwt;
import com.squareup.moshi.Moshi;
import java.util.Objects;
import javax.inject.Inject;
import javax.inject.Singleton;
import retrofit2.Response;
import com.nexachat.notification.policy.DeviceTokenDiagnostics;
import com.nexachat.notification.policy.DeviceTokenRetryPolicy;
import com.nexachat.notification.policy.FirebaseTokenProvider;
/** Performs one bounded, idempotent reconciliation of the local FCM token and server state. */
@Singleton
public final class DeviceTokenSyncExecutor {
    public enum Outcome { SUCCESS, RETRY, FAILURE }

    private final TokenStore tokenStore;
    private final DeviceTokenApi deviceTokenApi;
    private final FirebaseTokenProvider firebaseTokenProvider;
    private final Moshi moshi;
    /** Serializes overlapping one-time/periodic/cancelled worker bodies. */
    private final Object reconcileLock = new Object();

    @Inject
    public DeviceTokenSyncExecutor(
            @NonNull TokenStore tokenStore,
            @NonNull DeviceTokenApi deviceTokenApi,
            @NonNull FirebaseTokenProvider firebaseTokenProvider,
            @NonNull Moshi moshi) {
        this.tokenStore = Objects.requireNonNull(tokenStore, "tokenStore");
        this.deviceTokenApi = Objects.requireNonNull(deviceTokenApi, "deviceTokenApi");
        this.firebaseTokenProvider = Objects.requireNonNull(firebaseTokenProvider, "firebaseTokenProvider");
        this.moshi = Objects.requireNonNull(moshi, "moshi");
    }

    @NonNull
    public Outcome execute(int runAttemptCount) {
        try {
            synchronized (reconcileLock) {
                return reconcile(runAttemptCount);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            DeviceTokenDiagnostics.warnError(InterruptedException.class);
            return retryOrFail(runAttemptCount);
        } catch (Exception failedRequest) {
            DeviceTokenDiagnostics.warnError(failedRequest.getClass());
            return retryOrFail(runAttemptCount);
        }
    }

    private Outcome reconcile(int runAttemptCount) throws Exception {
        PendingDeviceTokenUnregister pending =
                tokenStore.readPendingDeviceTokenUnregister().blockingGet();
        SessionSnapshot snapshot = tokenStore.readSessionSnapshot().blockingGet();
        Tokens session = null;
        if (snapshot != null && snapshot.admitsRefresh()) {
            session = tokenStore.readTokensForSession(snapshot.getEpoch()).blockingGet();
        }
        if (session == null) {
            if (snapshot != null && snapshot.getLifecycle() != SessionSnapshot.Lifecycle.ACTIVE) {
                DeviceTokenDiagnostics.info(DeviceTokenDiagnostics.SESSION_INACTIVE);
            } else if (pending != null) {
                // Keep the encrypted pending request for the owner's next active
                // session instead of burning retries with no bearer to send it.
                DeviceTokenDiagnostics.warn(DeviceTokenDiagnostics.PENDING_UNREGISTER_NO_SESSION);
            } else {
                DeviceTokenDiagnostics.info(DeviceTokenDiagnostics.NO_SESSION);
            }
            return Outcome.SUCCESS;
        }

        String userId = TimeAndJwt.userIdFromJwt(session.getAccessToken(), moshi);
        boolean firebaseConfigured = firebaseTokenProvider.isConfigured();
        if (firebaseConfigured && !firebaseTokenProvider.isPlayServicesAvailable()) {
            // A build with google-services resources on a device without Google
            // Play Services cannot obtain or refresh an FCM token. Fail fast
            // instead of retrying four long timeouts on every foreground.
            DeviceTokenDiagnostics.warn(DeviceTokenDiagnostics.PLAY_SERVICES_UNAVAILABLE);
            return Outcome.SUCCESS;
        }

        String storedToken = tokenStore.readFcmDeviceToken().blockingGet();
        String deviceToken = storedToken;
        if (firebaseConfigured) {
            String fetched = null;
            try {
                fetched = firebaseTokenProvider.getTokenIfConfigured();
            } catch (Exception fetchFailure) {
                if (storedToken == null) {
                    DeviceTokenDiagnostics.warn(DeviceTokenDiagnostics.TOKEN_NULL);
                    return retryOrFail(runAttemptCount);
                }
                // Keep the last known token usable while Firebase recovers; the
                // next sync still re-fetches and reconciles a rotated token.
                DeviceTokenDiagnostics.warn(DeviceTokenDiagnostics.TOKEN_REFRESH_FAILED);
            }
            if (fetched != null && !fetched.isBlank()) {
                if (!fetched.equals(storedToken)) {
                    tokenStore.saveFcmDeviceToken(fetched).blockingAwait();
                }
                deviceToken = fetched;
            } else if (storedToken == null) {
                DeviceTokenDiagnostics.warn(DeviceTokenDiagnostics.TOKEN_NULL);
                return retryOrFail(runAttemptCount);
            }
        }

        boolean pendingForCurrentOwner = pending != null
                && (pending.getOwnerUserId() == null
                        || pending.getOwnerUserId().equals(userId));
        if (pendingForCurrentOwner) {
            if (deviceToken != null && deviceToken.equals(pending.getToken())) {
                // The owner signed back in on the same install; registering this
                // token again supersedes the logout unregister.
                tokenStore.clearPendingDeviceTokenUnregister(
                        pending.getToken(), pending.getOwnerUserId()).blockingAwait();
                pending = null;
            } else {
                Response<Void> unregisterResponse = deviceTokenApi
                        .unregister(new DeviceTokenApi.UnregisterRequest(pending.getToken()), null)
                        .execute();
                if (unregisterResponse.isSuccessful()) {
                    tokenStore.clearPendingDeviceTokenUnregister(
                            pending.getToken(), pending.getOwnerUserId()).blockingAwait();
                    DeviceTokenDiagnostics.info(DeviceTokenDiagnostics.UNREGISTERED);
                    pending = null;
                } else {
                    // Leave the pending request for a later sync; never block
                    // registering the active session's token behind it.
                    DeviceTokenDiagnostics.warnHttp(unregisterResponse.code());
                }
            }
        }

        if (deviceToken == null) {
            if (!firebaseConfigured) {
                DeviceTokenDiagnostics.info(DeviceTokenDiagnostics.FIREBASE_NOT_CONFIGURED);
                return Outcome.SUCCESS;
            }
            DeviceTokenDiagnostics.warn(DeviceTokenDiagnostics.TOKEN_NULL);
            return retryOrFail(runAttemptCount);
        }

        Response<DeviceTokenApi.RegistrationResponse> registerResponse = deviceTokenApi.register(
                new DeviceTokenApi.RegistrationRequest(deviceToken)).execute();
        if (!registerResponse.isSuccessful()) {
            DeviceTokenDiagnostics.warnHttp(registerResponse.code());
            return shouldRetryHttp(registerResponse.code())
                    ? retryOrFail(runAttemptCount)
                    : Outcome.FAILURE;
        }

        // A successful registration transfers a shared token to this session on
        // the server. Clear only a pending unregister owned by this account (or
        // ownerless); another signed-out account's pending request stays intact.
        if (pending != null && pendingForCurrentOwner
                && deviceToken.equals(pending.getToken())) {
            tokenStore.clearPendingDeviceTokenUnregister(
                    pending.getToken(), pending.getOwnerUserId()).blockingAwait();
        }
        DeviceTokenDiagnostics.info(DeviceTokenDiagnostics.REGISTERED);
        return Outcome.SUCCESS;
    }

    private static boolean shouldRetryHttp(int status) {
        return status == 408 || status == 425 || status == 429 || status >= 500;
    }

    private static Outcome retryOrFail(int runAttemptCount) {
        return DeviceTokenRetryPolicy.shouldRetry(runAttemptCount)
                ? Outcome.RETRY
                : Outcome.FAILURE;
    }
}
