package com.nexachat.core.crypto;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.BuildConfig;
import com.nexachat.core.crypto.DeviceKeyStore.Identity;
import com.nexachat.core.crypto.E2eeCrypto.DevicePublicKey;
import com.nexachat.core.crypto.E2eeCrypto.Envelope;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.core.network.api.E2eeApi;
import com.nexachat.core.network.dto.E2eeDeviceDtos.ConversationE2eeDto;
import com.nexachat.core.network.dto.E2eeDeviceDtos.DeviceDto;
import com.nexachat.core.network.dto.E2eeDeviceDtos.MemberDeviceDto;
import com.nexachat.core.network.dto.E2eeDeviceDtos.PolicyDto;
import com.nexachat.core.network.dto.E2eeDeviceDtos.RegisterDeviceRequest;
import com.nexachat.core.network.dto.E2eeDeviceDtos.SetE2eeRequest;
import com.nexachat.core.network.dto.E2eeEnvelopeDto;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import com.nexachat.data.support.TimeAndJwt;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Scheduler;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.inject.Inject;
import javax.inject.Singleton;
/**
 * Owns the device's E2EE identity for the signed-in user and the per-
 * conversation member-device list used by the encrypted send path.
 *
 * <p>The private key never leaves {@link DeviceKeyStore} unsealed. Registration
 * is required before any encrypted send: only an HTTP success marks this
 * device ready, transient transport and 5xx failures retry at most three
 * total calls (2s then 4s, then a terminal error), a device-id conflict
 * regenerates key material exactly once, and any other 4xx is terminal.
 * Readiness is memoized per user+device+key for the session so steady-state
 * sends never re-register (the server budgets registrations per hour).
 *
 * <p>A monotonically increasing session epoch retires every in-flight
 * operation on wipe, revocation, or a real account switch, so a delayed
 * retry can never recreate keys or mark readiness for a signed-out
 * account. A same-user session refresh keeps the epoch: concurrent sends
 * keep their right to finish and the memoized registration still applies.
 * The member-device list is cached briefly and invalidated on
 * conversation-updated events, on {@code E2EE_STALE_DEVICES}, and whenever a
 * fresh registration lands.
 */
@Singleton
public final class E2eeSession {

    /** How long a cached member-device list is reused before a re-fetch. */
    static final long DEVICES_TTL_MS = TimeUnit.MINUTES.toMillis(5);
    private static final long POLICY_TTL_MS = TimeUnit.SECONDS.toMillis(30);
    private static final int REGISTER_MAX_ATTEMPTS = 3;
    private static final long REGISTER_BACKOFF_MS = 2_000L;
    /** Fence value meaning "no session boundary applies to this operation". */
    private static final int NO_FENCE = -1;

    private final E2eeApi api;
    private final DeviceKeyStore keyStore;
    private final TokenStore tokenStore;
    private final Moshi moshi;
    private final E2eeCrypto crypto;
    private final Scheduler delayScheduler;
    private final KeysetTrustStore trustStore;
    private final Object identityLock = new Object();
    /**
     * Session epoch, read and bumped only under {@link #identityLock}. Every
     * account boundary (wipe, revoke, real account switch) retires operations
     * that captured an older epoch; because boundaries also clear the device
     * cache inside the same lock, the epoch binds cache entries to their owner.
     */
    private int sessionGeneration;
    /** Memoized registration marker for the live session; guarded by {@link #identityLock}. */
    private String registrationProof;
    /**
     * One shared in-flight registration per account, guarded by
     * {@link #identityLock}. Concurrent same-user callers join it instead of
     * registering (and possibly rotating keys) independently; the matching
     * {@link #registrationFlightId} prevents a terminating stale flight from
     * clearing a newer one.
     */
    private Single<Identity> registrationFlight;
    /** Account that owns {@link #registrationFlight}; guarded by {@link #identityLock}. */
    private String registrationFlightKey;
    /** Monotonic id of {@link #registrationFlight}; guarded by {@link #identityLock}. */
    private long registrationFlightId;
    private final Map<String, CachedDevices> deviceCache = new ConcurrentHashMap<>();
    @Nullable private volatile PolicyDto cachedPolicy;
    private volatile long policyExpiresAtMs;

    @Inject
    public E2eeSession(@NonNull E2eeApi api, @NonNull DeviceKeyStore keyStore,
            @NonNull TokenStore tokenStore, @NonNull Moshi moshi,
            @NonNull KeysetTrustStore trustStore) {
        this(api, keyStore, tokenStore, moshi, new E2eeCrypto(), trustStore);
    }

    E2eeSession(@NonNull E2eeApi api, @NonNull DeviceKeyStore keyStore,
            @NonNull TokenStore tokenStore, @NonNull Moshi moshi,
            @NonNull E2eeCrypto crypto, @NonNull KeysetTrustStore trustStore) {
        this(api, keyStore, tokenStore, moshi, crypto, Schedulers.computation(),
                trustStore);
    }

    /** Test seam: registration backoff runs on the supplied scheduler. */
    E2eeSession(@NonNull E2eeApi api, @NonNull DeviceKeyStore keyStore,
            @NonNull TokenStore tokenStore, @NonNull Moshi moshi,
            @NonNull E2eeCrypto crypto, @NonNull Scheduler delayScheduler,
            @NonNull KeysetTrustStore trustStore) {
        this.api = Objects.requireNonNull(api, "api");
        this.keyStore = Objects.requireNonNull(keyStore, "keyStore");
        this.tokenStore = Objects.requireNonNull(tokenStore, "tokenStore");
        this.moshi = Objects.requireNonNull(moshi, "moshi");
        this.crypto = Objects.requireNonNull(crypto, "crypto");
        this.delayScheduler = Objects.requireNonNull(delayScheduler, "delayScheduler");
        this.trustStore = Objects.requireNonNull(trustStore, "trustStore");
    }

    /**
     * Ensures this installation has an identity and registers it with the
     * server. Called once per session boundary; errors are the caller's to
     * swallow (registration retries on the next boundary or first send).
     */
    @NonNull
    public Completable onSessionAvailable() {
        // The epoch is captured when the operation starts, before the token
        // read is even subscribed: a Maybe that resolves after an account
        // boundary is stale and must not be allowed to remember the old user
        // or mint its keys. Capturing inside the reactive chain would race
        // with the io scheduler that hosts the subscription.
        final int startEpoch;
        synchronized (identityLock) {
            startEpoch = sessionGeneration;
        }
        return tokenStore.readTokens()
                .flatMapCompletable(tokens -> {
                    String userId = TimeAndJwt.userIdFromJwt(
                            tokens.getAccessToken(), moshi);
                    if (userId == null) {
                        return Completable.error(new E2eeException("E2EE_NO_SESSION"));
                    }
                    final int epoch;
                    synchronized (identityLock) {
                        if (isStale(startEpoch)) {
                            return Completable.error(staleSessionError());
                        }
                        // Only a real account switch retires in-flight
                        // work; a same-user refresh shares the epoch and
                        // the memoized registration so concurrent sends
                        // keep their right to finish.
                        String previous = keyStore.currentUserId();
                        if (previous != null && !previous.equals(userId)) {
                            sessionGeneration++;
                            registrationProof = null;
                            registrationFlight = null;
                            registrationFlightKey = null;
                            deviceCache.clear();
                        }
                        keyStore.rememberCurrentUser(userId);
                        epoch = sessionGeneration;
                    }
                    return ensureRegisteredIdentity(userId, epoch).ignoreElement();
                })
                .subscribeOn(Schedulers.io());
    }

    /**
     * Resolves the stored identity (generating one when absent) and confirms
     * it with the server. Success is memoized for the session so callers can
     * invoke this before every encrypted send without paying the server's
     * registration rate budget again.
     */
    @NonNull
    private Single<Identity> ensureRegisteredIdentity(@NonNull String userId, int epoch) {
        return ensureIdentity(userId, epoch)
                .flatMap(identity -> {
                    synchronized (identityLock) {
                        if (isStale(epoch)) {
                            return Single.error(staleSessionError());
                        }
                        if (registrationMarker(userId, identity).equals(registrationProof)) {
                            return Single.just(identity);
                        }
                        if (registrationFlight != null
                                && userId.equals(registrationFlightKey)) {
                            return registrationFlight;
                        }
                        // One shared flight per account: concurrent callers
                        // join it instead of each registering — and possibly
                        // rotating keys — independently. Epoch boundaries
                        // null the pointer; the terminating stale flight can
                        // then only clear itself via the matching id. The
                        // Single is only composed here, never subscribed: no
                        // network runs under the lock.
                        long flightId = ++registrationFlightId;
                        registrationFlightKey = userId;
                        registrationFlight = registerDeviceAttempts(
                                        userId, identity, false, 0, epoch)
                                .map(confirmed -> {
                                    synchronized (identityLock) {
                                        if (isStale(epoch)) {
                                            throw staleSessionError();
                                        }
                                        // New or regenerated key material just
                                        // landed on the directory: cached
                                        // member lists may predate this
                                        // device, so drop them all. The stale
                                        // check and the proof publish are one
                                        // critical section so a wiped session
                                        // can never mark readiness.
                                        deviceCache.clear();
                                        registrationProof =
                                                registrationMarker(userId, confirmed);
                                    }
                                    return confirmed;
                                })
                                .doFinally(() -> {
                                    synchronized (identityLock) {
                                        if (registrationFlightId == flightId) {
                                            registrationFlight = null;
                                            registrationFlightKey = null;
                                        }
                                    }
                                })
                                .cache();
                        return registrationFlight;
                    }
                });
    }

    /**
     * Performs one logical device registration. Only {@code ApiResult.Success}
     * confirms the identity. {@code E2EE_DEVICE_CONFLICT} regenerates the key
     * pair and id exactly once, and only while another call remains (the
     * second conflict is terminal). Transport failures and 5xx retry with
     * 2s/4s backoff; the whole logical registration — original and
     * regenerated attempts together — places at most
     * {@value #REGISTER_MAX_ATTEMPTS} HTTP calls. Every other 4xx is a
     * terminal {@link E2eeException} carrying the server error code.
     */
    @NonNull
    private Single<Identity> registerDeviceAttempts(@NonNull String userId,
            @NonNull Identity identity, boolean regenerated, int callsMade,
            int epoch) {
        // Each attempt builds its own Call inside defer so a retry never
        // replays an already-executed request object, and the fence is
        // re-checked at execution time: a wipe during backoff suppresses the
        // armed retry instead of firing an old-account call.
        return Single.defer(() -> {
                    synchronized (identityLock) {
                        if (isStale(epoch)) {
                            return Single.<ApiResult<DeviceDto>>error(
                                    staleSessionError());
                        }
                    }
                    return ApiResult.safeApiCall(api.registerDevice(
                            identity.getDeviceId(),
                            new RegisterDeviceRequest(identity.publicKeyBase64Url(),
                                    identity.signingPublicKeyBase64Url())));
                })
                .flatMap(result -> {
                    synchronized (identityLock) {
                        if (isStale(epoch)) {
                            return Single.error(staleSessionError());
                        }
                    }
                    int calls = callsMade + 1;
                    if (result instanceof ApiResult.Success) {
                        return Single.just(identity);
                    }
                    if (result instanceof ApiResult.HttpError<?> http) {
                        if ("E2EE_DEVICE_CONFLICT".equals(http.getErrorCode())
                                && !regenerated) {
                            if (calls >= REGISTER_MAX_ATTEMPTS) {
                                return Single.error(
                                        new E2eeException("E2EE_DEVICE_CONFLICT"));
                            }
                            return regenerateIdentity(userId, epoch)
                                    .flatMap(fresh -> registerDeviceAttempts(
                                            userId, fresh, true, calls, epoch));
                        }
                        if (http.getStatus() >= 500 && calls < REGISTER_MAX_ATTEMPTS) {
                            return delayFor(calls).andThen(registerDeviceAttempts(
                                    userId, identity, regenerated, calls, epoch));
                        }
                        return Single.error(new E2eeException(http.getErrorCode() != null
                                ? http.getErrorCode() : "E2EE_HTTP_" + http.getStatus()));
                    }
                    // ApiResult.NetworkError: transient transport failure.
                    if (calls < REGISTER_MAX_ATTEMPTS) {
                        return delayFor(calls).andThen(registerDeviceAttempts(
                                userId, identity, regenerated, calls, epoch));
                    }
                    return Single.error(new E2eeException("E2EE_NETWORK"));
                });
    }

    @NonNull
    private Completable delayFor(int attempt) {
        return Completable.timer(REGISTER_BACKOFF_MS * attempt, TimeUnit.MILLISECONDS,
                delayScheduler);
    }

    /** Loads the stored identity or generates, seals, and returns a new one. */
    @NonNull
    public Single<Identity> ensureIdentity(@NonNull String userId) {
        return ensureIdentity(userId, NO_FENCE);
    }

    /**
     * Fenced variant of {@link #ensureIdentity(String)}: read, generate, and
     * persist happen inside one lock so concurrent first uses mint exactly one
     * key pair, and a stale session never recreates keys after a wipe.
     */
    @NonNull
    private Single<Identity> ensureIdentity(@NonNull String userId, int epoch) {
        return Single.fromCallable(() -> {
            synchronized (identityLock) {
                if (isStale(epoch)) {
                    throw staleSessionError();
                }
                return ensureIdentityLocked(userId);
            }
        });
    }

    @NonNull
    private Identity ensureIdentityLocked(@NonNull String userId)
            throws GeneralSecurityException {
        Identity existing = keyStore.identity(userId);
        if (existing != null) return existing;
        E2eeCrypto.KeyPair pair = E2eeCrypto.generateDeviceKeyPair();
        E2eeCrypto.SigningKeyPair signing = E2eeCrypto.generateSigningKeyPair();
        String deviceId = keyStore.deviceId(userId);
        keyStore.put(userId, deviceId, pair, signing);
        return new Identity(deviceId, pair.publicKey(), pair.privateKey(),
                signing.publicKey(), signing.privateKey());
    }

    /** Drops the stored pair and mints a fresh one under the identity lock. */
    @NonNull
    private Single<Identity> regenerateIdentity(@NonNull String userId, int epoch) {
        return Single.fromCallable(() -> {
            synchronized (identityLock) {
                if (isStale(epoch)) {
                    throw staleSessionError();
                }
                keyStore.clear(userId);
                return ensureIdentityLocked(userId);
            }
        });
    }

    /**
     * Best-effort server revocation plus local wipe; used at plain sign-out.
     * The local teardown happens up front inside the lock — retire in-flight
     * work, drop the stored pair and the session pointer — so a late DELETE
     * response performs no local mutation and can never clear a newer
     * (same- or different-user) identity minted while it was in flight.
     */
    @NonNull
    public Completable revokeCurrentDevice(@NonNull String userId) {
        Identity snapshot;
        synchronized (identityLock) {
            snapshot = keyStore.identity(userId);
            sessionGeneration++;
            registrationProof = null;
            registrationFlight = null;
            registrationFlightKey = null;
            deviceCache.clear();
            keyStore.clear(userId);
            String current = keyStore.currentUserId();
            if (current == null || userId.equals(current)) {
                keyStore.forgetCurrentUser();
            }
        }
        if (snapshot == null) {
            return Completable.complete().subscribeOn(Schedulers.io());
        }
        return ApiResult.safeApiCall(api.revokeDevice(snapshot.getDeviceId()))
                .ignoreElement()
                .onErrorComplete()
                .subscribeOn(Schedulers.io());
    }

    /**
     * Revokes one of this account's other active devices. Only the server-side
     * registration and cached member rosters change; this installation's own
     * identity is untouched. The current device is rejected here because
     * signing out is the boundary that must also wipe its local identity —
     * callers use {@link #revokeCurrentDevice(String)} for that.
     *
     * <p>The call is fenced by the same session epoch as every other identity
     * operation: an account boundary during the request discards the result
     * and never publishes a stale roster cache.
     */
    @NonNull
    public Completable revokeOtherDevice(@NonNull String deviceId) {
        final int epoch;
        synchronized (identityLock) {
            epoch = sessionGeneration;
        }
        return Completable.defer(() -> {
                    synchronized (identityLock) {
                        if (isStale(epoch)) {
                            return Completable.error(staleSessionError());
                        }
                        if (deviceId.equals(currentDeviceId())) {
                            return Completable.error(new E2eeException("E2EE_DEVICE_SELF"));
                        }
                    }
                    return ApiResult.safeApiCall(api.revokeDevice(deviceId))
                            .flatMapCompletable(result -> {
                                if (result instanceof ApiResult.Success<?>) {
                                    synchronized (identityLock) {
                                        if (isStale(epoch)) {
                                            return Completable.error(staleSessionError());
                                        }
                                        // The revoked device is gone from every
                                        // conversation's active roster.
                                        deviceCache.clear();
                                    }
                                    return Completable.complete();
                                }
                                if (result instanceof ApiResult.HttpError<?> http) {
                                    return Completable.error(new E2eeException(
                                            http.getErrorCode() != null
                                                    ? http.getErrorCode()
                                                    : "E2EE_HTTP_" + http.getStatus()));
                                }
                                return Completable.error(
                                        new E2eeException("E2EE_NETWORK"));
                            });
                })
                .subscribeOn(Schedulers.io());
    }

    /** Wipes whichever identity is current; safe no-op when none exists. */
    public void wipeCurrent() {
        synchronized (identityLock) {
            sessionGeneration++;
            registrationProof = null;
            registrationFlight = null;
            registrationFlightKey = null;
            deviceCache.clear();
            String userId = keyStore.currentUserId();
            if (userId != null) {
                keyStore.clear(userId);
                keyStore.forgetCurrentUser();
            }
        }
    }

    /**
     * Local-only wipe for the account-deletion / clear-all boundary. When
     * {@code userId} is the live account (or none is live) this is a full
     * session wipe; when a different account is current it only drops that
     * user's stored pair and never touches the live epoch, readiness, or
     * caches.
     */
    public void wipeLocal(@NonNull String userId) {
        synchronized (identityLock) {
            String current = keyStore.currentUserId();
            if (current == null || userId.equals(current)) {
                wipeIdentityLocked(userId);
            } else {
                keyStore.clear(userId);
            }
        }
    }

    /**
     * Full session-boundary wipe under the lock: bumps the epoch so in-flight
     * work dies, clears readiness proof, the shared flight, cached device
     * lists, the sealed identity, and the current-user pointer.
     */
    private void wipeIdentityLocked(@NonNull String userId) {
        sessionGeneration++;
        registrationProof = null;
        registrationFlight = null;
        registrationFlightKey = null;
        deviceCache.clear();
        cachedPolicy = null;
        policyExpiresAtMs = 0L;
        keyStore.clear(userId);
        keyStore.forgetCurrentUser();
    }

    /** This device's stable id for the signed-in user, or null when no identity exists yet. */
    @Nullable
    public String currentDeviceId() {
        String userId = keyStore.currentUserId();
        return userId == null ? null : keyStore.storedDeviceId(userId);
    }

    /** The signed-in account id backing the device identity, or null before first registration. */
    @Nullable
    public String currentUserId() {
        return keyStore.currentUserId();
    }

    /** Drops the cached member-device list for one conversation. */
    public void invalidateDevices(@NonNull String conversationId) {
        deviceCache.remove(conversationId);
    }

    /** Drops all cached member-device lists (account boundary). */
    public void invalidateAllDevices() {
        deviceCache.clear();
        cachedPolicy = null;
        policyExpiresAtMs = 0L;
    }

    /** True when the compiled flag or cached server runtime policy shows the Encryption UI. */
    public boolean isSettingsUiAllowed() {
        if (BuildConfig.E2EE_SETTINGS_UI_ENABLED) {
            return true;
        }
        PolicyDto policy = cachedPolicy;
        return policy != null && policy.isSettingsUiEnabled();
    }

    /** Fetches (with 30s TTL) the server runtime E2EE policy; fails closed on errors. */
    @NonNull
    public Single<PolicyDto> policy() {
        return Single.defer(() -> {
            PolicyDto existing = cachedPolicy;
            if (existing != null && policyExpiresAtMs > System.currentTimeMillis()) {
                return Single.just(existing);
            }
            return ApiResult.safeApiCall(api.getPolicy())
                    .map(result -> {
                        if (result instanceof ApiResult.Success<PolicyDto> success
                                && success.getBody() != null) {
                            PolicyDto body = success.getBody();
                            cachedPolicy = body;
                            policyExpiresAtMs = System.currentTimeMillis() + POLICY_TTL_MS;
                            return body;
                        }
                        return new PolicyDto(false, false, false, 10, false);
                    });
        }).subscribeOn(Schedulers.io());
    }

    /**
     * Fetches (or returns the cached) E2EE state + member devices for one
     * conversation. Cache misses and expired entries hit the network.
     */
    @NonNull
    public Single<ConversationE2eeDto> e2eeState(@NonNull String conversationId) {
        final int epoch;
        synchronized (identityLock) {
            epoch = sessionGeneration;
        }
        return e2eeState(conversationId, epoch).subscribeOn(Schedulers.io());
    }

    /**
     * Fenced fetch: the epoch captured by the caller gates both the cache hit
     * and the response handling, so a request started before an account
     * boundary can neither emit old-account state nor write the cache after
     * the boundary cleared it.
     */
    @NonNull
    private Single<ConversationE2eeDto> e2eeState(@NonNull String conversationId,
            int epoch) {
        return Single.defer(() -> {
            CachedDevices cached;
            synchronized (identityLock) {
                if (isStale(epoch)) {
                    return Single.<ConversationE2eeDto>error(staleSessionError());
                }
                cached = deviceCache.get(conversationId);
            }
            if (cached != null && cached.expiresAtMs > System.currentTimeMillis()) {
                return fencedEmit(epoch, cached.state);
            }
            return ApiResult.safeApiCall(api.getE2ee(conversationId))
                    .flatMap(result -> {
                        if (result instanceof ApiResult.Success<ConversationE2eeDto> success) {
                            synchronized (identityLock) {
                                if (isStale(epoch)) {
                                    return Single.<ConversationE2eeDto>error(
                                            staleSessionError());
                                }
                                deviceCache.put(conversationId, new CachedDevices(
                                        success.getBody(),
                                        System.currentTimeMillis() + DEVICES_TTL_MS));
                            }
                            return fencedEmit(epoch, success.getBody());
                        }
                        if (result instanceof ApiResult.HttpError<?> http) {
                            return Single.<ConversationE2eeDto>error(new E2eeException(
                                    http.getErrorCode() != null ? http.getErrorCode()
                                            : "E2EE_HTTP_" + http.getStatus()));
                        }
                        return Single.<ConversationE2eeDto>error(
                                new E2eeException("E2EE_NETWORK"));
                    });
        });
    }

    /** Server toggle for the conversation screen; refreshes the cache on success. */
    @NonNull
    public Single<ConversationE2eeDto> setE2ee(@NonNull String conversationId, boolean enabled) {
        final int epoch;
        synchronized (identityLock) {
            epoch = sessionGeneration;
        }
        return Single.defer(() -> {
                    synchronized (identityLock) {
                        if (isStale(epoch)) {
                            return Single.<ConversationE2eeDto>error(
                                    staleSessionError());
                        }
                    }
                    return ApiResult.safeApiCall(api.setE2ee(
                            conversationId, new SetE2eeRequest(enabled)))
                    .flatMap(result -> {
                        if (result instanceof ApiResult.Success<ConversationE2eeDto> success) {
                            synchronized (identityLock) {
                                if (isStale(epoch)) {
                                    return Single.<ConversationE2eeDto>error(
                                            staleSessionError());
                                }
                                deviceCache.remove(conversationId);
                            }
                            return fencedEmit(epoch, success.getBody());
                        }
                        if (result instanceof ApiResult.HttpError<?> http) {
                            return Single.<ConversationE2eeDto>error(new E2eeException(
                                    http.getErrorCode() != null ? http.getErrorCode()
                                            : "E2EE_HTTP_" + http.getStatus()));
                        }
                        return Single.<ConversationE2eeDto>error(
                                new E2eeException("E2EE_NETWORK"));
                    });
        }).subscribeOn(Schedulers.io());
    }

    /**
     * Encrypts {@code plaintext} for every active member device of
     * {@code conversationId}, including this device. The token's user must
     * equal {@code senderId} and this device must be registered and listed in
     * the member device set; otherwise the send fails with an
     * {@link E2eeException} and never falls back to plaintext.
     */
    @NonNull
    public Single<E2eeCrypto.EncryptedMessage> encryptFor(
            @NonNull String conversationId, @NonNull String plaintext,
            @NonNull String senderId, @NonNull String clientMessageId) {
        // The epoch is bound when the call starts — capturing it inside the
        // io-scheduled chain could pick up a fresh epoch minted by a boundary
        // that raced ahead of the subscription.
        final int startEpoch;
        synchronized (identityLock) {
            startEpoch = sessionGeneration;
        }
        return tokenStore.readTokens()
                .switchIfEmpty(Single.<Tokens>error(new E2eeException("E2EE_NO_SESSION")))
                .flatMap(tokens -> {
                    String userId = TimeAndJwt.userIdFromJwt(
                            tokens.getAccessToken(), moshi);
                    if (userId == null) {
                        return Single.error(new E2eeException("E2EE_NO_SESSION"));
                    }
                    if (!userId.equals(senderId)) {
                        return Single.error(new E2eeException("E2EE_SENDER_MISMATCH"));
                    }
                    final int epoch;
                    synchronized (identityLock) {
                        if (isStale(startEpoch)) {
                            return Single.<E2eeCrypto.EncryptedMessage>error(
                                    staleSessionError());
                        }
                        epoch = sessionGeneration;
                    }
                    return ensureRegisteredIdentity(userId, epoch)
                            .flatMap(identity -> encryptForConversation(
                                    conversationId, plaintext, senderId,
                                    clientMessageId, userId, identity,
                                    false, epoch));
                })
                .subscribeOn(Schedulers.io());
    }

    /**
     * Encrypts against the member-device snapshot, failing closed:
     * {@code E2EE_NOT_ENABLED} when the conversation is off,
     * {@code E2EE_STALE_DEVICES} when the snapshot is malformed, lacks this
     * device's exact key, or lists no peer device. A snapshot missing the
     * just-registered own device is refetched once before erroring. For a
     * direct roster the {@link KeysetTrustStore} verdict gates the crypto:
     * {@code E2EE_KEYSET_CHANGED} when the verified keyset no longer matches,
     * {@code E2EE_KEYSET_INVALID} when the roster cannot be parsed. A roster
     * that cannot produce a direct transcript still consults the record — a
     * verified direct shape that was reshaped is itself a keyset change,
     * while an untracked roster keeps its previous behavior.
     */
    @NonNull
    private Single<E2eeCrypto.EncryptedMessage> encryptForConversation(
            @NonNull String conversationId, @NonNull String plaintext,
            @NonNull String senderId, @NonNull String clientMessageId,
            @NonNull String selfUserId, @NonNull Identity identity,
            boolean refetched, int epoch) {
        return e2eeState(conversationId, epoch).flatMap(state -> {
            if (!state.isEnabled()) {
                return Single.error(new E2eeException("E2EE_NOT_ENABLED"));
            }
            final boolean v2 = state.getVersion() == 2;
            if (v2 && !identity.hasSigningKey()) {
                // A v2 conversation requires the local Ed25519 signing pair;
                // an old identity without one can only act as a v1 device.
                return Single.<E2eeCrypto.EncryptedMessage>error(
                        new E2eeException("E2EE_KEYSET_INVALID"));
            }
            List<DevicePublicKey> recipients = new ArrayList<>(state.getDevices().size());
            boolean ownListed = false;
            boolean peerListed = false;
            for (MemberDeviceDto device : state.getDevices()) {
                if (device == null || device.getUserId() == null
                        || device.getDeviceId() == null
                        || device.getPublicKey() == null) {
                    return Single.<E2eeCrypto.EncryptedMessage>error(
                            new E2eeException("E2EE_STALE_DEVICES"));
                }
                byte[] publicKey = E2eeCrypto.memberPublicKey(device.getPublicKey());
                if (publicKey == null) {
                    return Single.<E2eeCrypto.EncryptedMessage>error(
                            new E2eeException("E2EE_STALE_DEVICES"));
                }
                if (v2 && E2eeCrypto.memberSigningPublicKey(
                        device.getSigningPublicKey()) == null) {
                    return Single.<E2eeCrypto.EncryptedMessage>error(
                            new E2eeException("E2EE_STALE_DEVICES"));
                }
                if (device.getDeviceId().equals(identity.getDeviceId())) {
                    ownListed = Arrays.equals(publicKey, identity.getPublicKey());
                }
                if (!selfUserId.equals(device.getUserId())) {
                    peerListed = true;
                }
                recipients.add(new DevicePublicKey(device.getDeviceId(), publicKey));
            }
            if (!ownListed || !peerListed) {
                if (!refetched) {
                    invalidateDevices(conversationId);
                    return encryptForConversation(conversationId, plaintext, senderId,
                            clientMessageId, selfUserId, identity, true, epoch);
                }
                // A roster that stayed undeliverable after the refetch still
                // gets the trust verdict when it can no longer form a direct
                // transcript: a stored record means the verified shape was
                // reshaped, which is a keyset change, not stale devices.
                return directKeysetTranscript(conversationId, state.getDevices(), v2) == null
                        ? continueIfUntracked(selfUserId, conversationId,
                                () -> Single.error(new E2eeException("E2EE_STALE_DEVICES")))
                        : Single.<E2eeCrypto.EncryptedMessage>error(
                                new E2eeException("E2EE_STALE_DEVICES"));
            }
            // The verified-roster check runs on the exact member-device list
            // that is about to receive envelopes, before any crypto work. A
            // CHANGED verdict fails the send. A roster that cannot produce a
            // direct transcript is not let through unchecked either: a stored
            // record means a verified direct shape was reshaped, which fails
            // the same way; only untracked rosters (groups, never-verified
            // chats) keep the previous behavior.
            byte[] transcript = directKeysetTranscript(conversationId, state.getDevices(), v2);
            if (transcript == null) {
                return continueIfUntracked(selfUserId, conversationId,
                        () -> encryptAndFence(epoch, plaintext, conversationId,
                                senderId, clientMessageId, recipients, identity, v2));
            }
            return trustStore.checkBeforeEncrypt(selfUserId, conversationId, transcript)
                    .flatMap(result -> result == KeysetTrustStore.CheckResult.CHANGED
                            ? Single.<E2eeCrypto.EncryptedMessage>error(
                                    new E2eeException("E2EE_KEYSET_CHANGED"))
                            : encryptAndFence(epoch, plaintext, conversationId,
                                    senderId, clientMessageId, recipients, identity, v2));
        });
    }

    /**
     * The canonical {@link KeysetCheck} transcript for a direct (exactly two
     * distinct users) member list, or {@code null} when the roster is not a
     * direct chat — a {@code null} shape still answers to the trust record
     * through {@link #continueIfUntracked}, never a free pass. Any id or
     * key that cannot be parsed into the transcript fails closed with
     * {@code E2EE_KEYSET_INVALID}; a malformed roster is never skipped.
     */
    @Nullable
    private static byte[] directKeysetTranscript(@NonNull String conversationId,
            @NonNull List<MemberDeviceDto> devices, boolean v2) {
        Map<String, List<MemberDeviceDto>> byUser = new LinkedHashMap<>();
        int malformedRows = 0;
        for (MemberDeviceDto device : devices) {
            String userId = device == null ? null : device.getUserId();
            if (userId == null || device.getDeviceId() == null
                    || device.getPublicKey() == null) {
                malformedRows++;
                continue;
            }
            byUser.computeIfAbsent(userId, key -> new ArrayList<>()).add(device);
            if (byUser.size() > 2) {
                return null;
            }
        }
        if (byUser.size() != 2) {
            return null;
        }
        if (malformedRows > 0) {
            throw new E2eeException("E2EE_KEYSET_INVALID");
        }
        try {
            List<KeysetCheck.UserRoster> rosters = new ArrayList<>(2);
            for (Map.Entry<String, List<MemberDeviceDto>> entry : byUser.entrySet()) {
                List<KeysetCheck.Device> keys = new ArrayList<>(entry.getValue().size());
                for (MemberDeviceDto device : entry.getValue()) {
                    byte[] signingKey = v2
                            ? E2eeCrypto.memberSigningPublicKey(
                                    device.getSigningPublicKey())
                            : null;
                    if (v2 && signingKey == null) {
                        throw new E2eeException("E2EE_KEYSET_INVALID");
                    }
                    keys.add(new KeysetCheck.Device(
                            UUID.fromString(device.getDeviceId()),
                            KeysetCheck.ALGORITHM_X25519,
                            E2eeCrypto.b64urlDecode(device.getPublicKey()),
                            signingKey));
                }
                rosters.add(new KeysetCheck.UserRoster(
                        UUID.fromString(entry.getKey()), keys));
            }
            return v2
                    ? KeysetCheck.transcriptV2(UUID.fromString(conversationId), rosters)
                    : KeysetCheck.transcript(UUID.fromString(conversationId), rosters);
        } catch (KeysetCheck.InvalidKeysetException | RuntimeException invalid) {
            throw new E2eeException("E2EE_KEYSET_INVALID");
        }
    }

    /**
     * Verdict for a roster that produced no direct transcript: a stored trust
     * record means a verified direct shape was reshaped — itself a keyset
     * change — so the send fails before any crypto work. An untracked roster
     * defers to {@code fallback}, supplied lazily so the fallback's work
     * (such as envelope encryption) never runs on the failure path.
     */
    @NonNull
    private Single<E2eeCrypto.EncryptedMessage> continueIfUntracked(
            @NonNull String selfUserId, @NonNull String conversationId,
            @NonNull Supplier<Single<E2eeCrypto.EncryptedMessage>> fallback) {
        return trustStore.checkUntrackedShape(selfUserId, conversationId)
                .flatMap(result -> result == KeysetTrustStore.ShapeResult.CHANGED
                        ? Single.<E2eeCrypto.EncryptedMessage>error(
                                new E2eeException("E2EE_KEYSET_CHANGED"))
                        : fallback.get());
    }

    /**
     * The ciphertext is computed without the lock, then delivered through the
     * fenced emitter: a member GET released after a boundary can never emit a
     * sendable message for the retired account.
     */
    @NonNull
    private Single<E2eeCrypto.EncryptedMessage> encryptAndFence(int epoch,
            @NonNull String plaintext, @NonNull String conversationId,
            @NonNull String senderId, @NonNull String clientMessageId,
            @NonNull List<DevicePublicKey> recipients, @NonNull Identity identity,
            boolean v2) {
        try {
            if (v2 && !identity.hasSigningKey()) {
                return Single.error(new E2eeException("E2EE_KEYSET_INVALID"));
            }
            E2eeCrypto.EncryptedMessage encrypted = v2
                    ? crypto.encryptV2(plaintext, conversationId, senderId,
                            identity.getDeviceId(), identity.getSigningPrivateKey(),
                            clientMessageId, recipients)
                    : crypto.encrypt(plaintext, conversationId, senderId,
                            clientMessageId, recipients);
            return fencedEmit(epoch, encrypted);
        } catch (GeneralSecurityException | IllegalArgumentException failure) {
            return Single.<E2eeCrypto.EncryptedMessage>error(
                    new E2eeException("E2EE_CRYPTO"));
        }
    }

    /**
     * The canonical {@link KeysetCheck} transcript of the conversation's
     * current member-device roster — the same snapshot source and parsing as
     * the encrypt path. The verification screen displays the {@code NC1} code
     * over these exact bytes and hands them back to {@link #markVerified}.
     * Errors with {@code E2EE_NOT_ENABLED} when the conversation is off and
     * {@code E2EE_KEYSET_INVALID} when the roster is not a parseable direct
     * chat; a later fetch can never silently stand in for the bytes shown.
     */
    @NonNull
    public Single<byte[]> currentTranscript(@NonNull String conversationId) {
        final int epoch;
        synchronized (identityLock) {
            epoch = sessionGeneration;
        }
        return e2eeState(conversationId, epoch).flatMap(state -> {
            if (!state.isEnabled()) {
                return Single.<byte[]>error(new E2eeException("E2EE_NOT_ENABLED"));
            }
            byte[] transcript = directKeysetTranscript(conversationId, state.getDevices(),
                    state.getVersion() == 2);
            if (transcript == null) {
                return Single.<byte[]>error(new E2eeException("E2EE_KEYSET_INVALID"));
            }
            return fencedEmit(epoch, transcript);
        }).subscribeOn(Schedulers.io());
    }

    /**
     * Persists {@code transcript} — the bytes shown to the user for comparison
     * — as the verified keyset for this conversation under the signed-in
     * account. Binding to the displayed bytes (never a fresh fetch) means a
     * roster change between display and tap cannot be approved silently.
     */
    @NonNull
    public Completable markVerified(@NonNull String conversationId,
            @NonNull byte[] transcript) {
        final int startEpoch;
        synchronized (identityLock) {
            startEpoch = sessionGeneration;
        }
        return tokenStore.readTokens()
                .switchIfEmpty(Single.<Tokens>error(new E2eeException("E2EE_NO_SESSION")))
                .flatMapCompletable(tokens -> {
                    String userId = TimeAndJwt.userIdFromJwt(
                            tokens.getAccessToken(), moshi);
                    if (userId == null) {
                        return Completable.error(new E2eeException("E2EE_NO_SESSION"));
                    }
                    synchronized (identityLock) {
                        if (isStale(startEpoch)) {
                            return Completable.error(staleSessionError());
                        }
                    }
                    return trustStore.markVerified(userId, conversationId, transcript);
                })
                .subscribeOn(Schedulers.io());
    }

    /**
     * Synchronous decrypt for the Room-mapping ingest points, where suspending
     * on a token read would block the caller. Uses the identity owner recorded
     * by {@link #onSessionAvailable}; returns empty when no usable identity or
     * any crypto failure — callers then persist the placeholder state.
     */
    @NonNull
    public Optional<String> decryptNow(@NonNull String conversationId,
            @NonNull String senderId, @NonNull String clientMessageId,
            @Nullable String content, @Nullable List<E2eeEnvelopeDto> envelopes) {
        String userId = keyStore.currentUserId();
        if (userId == null) return Optional.empty();
        Identity identity = keyStore.identity(userId);
        if (identity == null) return Optional.empty();
        List<Envelope> parsed = new ArrayList<>(envelopes == null ? 0 : envelopes.size());
        if (envelopes != null) {
            for (E2eeEnvelopeDto envelope : envelopes) {
                if (envelope != null && envelope.getDeviceId() != null
                        && envelope.getWrappedKey() != null) {
                    parsed.add(new Envelope(envelope.getDeviceId(), envelope.getWrappedKey()));
                }
            }
        }
        return decryptForIdentity(identity, userId, conversationId, senderId,
                clientMessageId, content, parsed);
    }

    /**
     * Decrypts a server row for the current device. Returns empty when the
     * identity is missing or decryption fails — callers render the placeholder.
     */
    @NonNull
    public Maybe<String> decryptMessage(@NonNull String conversationId,
            @NonNull String senderId, @NonNull String clientMessageId,
            @Nullable String content, @Nullable List<E2eeEnvelopeDto> envelopes) {
        return tokenStore.readTokens()
                .flatMap(tokens -> Maybe.fromCallable(() -> {
                    String userId = TimeAndJwt.userIdFromJwt(tokens.getAccessToken(), moshi);
                    if (userId == null) return null;
                    Identity identity = keyStore.identity(userId);
                    if (identity == null) return null;
                    List<Envelope> parsed = new ArrayList<>(
                            envelopes == null ? 0 : envelopes.size());
                    if (envelopes != null) {
                        for (E2eeEnvelopeDto envelope : envelopes) {
                            if (envelope != null && envelope.getDeviceId() != null
                                    && envelope.getWrappedKey() != null) {
                                parsed.add(new Envelope(envelope.getDeviceId(),
                                        envelope.getWrappedKey()));
                            }
                        }
                    }
                    Optional<String> plain = decryptForIdentity(identity, userId,
                            conversationId, senderId, clientMessageId, content, parsed);
                    return plain.orElse(null);
                }))
                .subscribeOn(Schedulers.io());
    }

    /**
     * v2 messages are verified against the pinned v2 transcript (deviceId →
     * signing key) when one exists; a v1 record or no record falls back to
     * TOFU (the signing key embedded in the message), matching v1's trust
     * level. v1 messages keep the original path unchanged.
     */
    @NonNull
    private Optional<String> decryptForIdentity(@NonNull Identity identity,
            @NonNull String ownerUserId, @NonNull String conversationId,
            @NonNull String senderId, @NonNull String clientMessageId,
            @Nullable String content, @NonNull List<Envelope> parsed) {
        KeysetTrustStore.Record record = trustStore == null ? null
                : trustStore.snapshot(ownerUserId, conversationId);
        boolean pinnedV2 = record != null
                && KeysetCheck.isV2Transcript(record.verifiedTranscript());
        if (pinnedV2) {
            // Once a v2 keyset is verified, v1/legacy ciphertext is a
            // downgrade: only sender-signed e2ee2: rows may decrypt.
            if (content == null || !content.startsWith(E2eeCrypto.CONTENT_PREFIX_V2)) {
                return Optional.empty();
            }
            try {
                Map<String, byte[]> pinnedKeys = KeysetCheck.v2SigningKeys(
                        record.verifiedTranscript(), UUID.fromString(senderId));
                return crypto.decryptV2(content, parsed, identity.getDeviceId(),
                        identity.getPrivateKey(), conversationId, senderId,
                        clientMessageId, pinnedKeys);
            } catch (RuntimeException malformed) {
                return Optional.empty();
            }
        }
        if (content != null && content.startsWith(E2eeCrypto.CONTENT_PREFIX_V2)) {
            return crypto.decryptV2(content, parsed, identity.getDeviceId(),
                    identity.getPrivateKey(), conversationId, senderId,
                    clientMessageId, null);
        }
        return crypto.decrypt(content, parsed, identity.getDeviceId(),
                identity.getPrivateKey(), conversationId, senderId, clientMessageId);
    }

    /**
     * True when {@code epoch} was captured before the latest account boundary.
     * Callers must hold {@link #identityLock} so the check is atomic with the
     * mutation it protects.
     */
    private boolean isStale(int epoch) {
        return epoch != NO_FENCE && sessionGeneration != epoch;
    }

    /**
     * Emits {@code value} only while {@code epoch} is still current. Returning
     * {@code Single.just(value)} from a synchronized block is not an atomic
     * check-and-emit — Rx subscribes the result after the lock is released —
     * so the stale check and the actual {@code onSuccess} both run inside
     * {@link #identityLock} here. A boundary between the upstream result and
     * this delivery can never emit an old-account value downstream.
     */
    @NonNull
    private <T> Single<T> fencedEmit(int epoch, @NonNull T value) {
        return Single.create(emitter -> {
            synchronized (identityLock) {
                if (emitter.isDisposed()) {
                    return;
                }
                if (isStale(epoch)) {
                    emitter.onError(staleSessionError());
                } else {
                    emitter.onSuccess(value);
                }
            }
        });
    }

    @NonNull
    private static E2eeException staleSessionError() {
        return new E2eeException("E2EE_SESSION_RESET");
    }

    @NonNull
    private static String registrationMarker(@NonNull String userId,
            @NonNull Identity identity) {
        return userId + '|' + identity.getDeviceId() + '|' + identity.publicKeyBase64Url()
                + '|' + (identity.signingPublicKeyBase64Url() == null ? ""
                        : identity.signingPublicKeyBase64Url());
    }

    /** Error whose message is the server error code, so UI can branch on it. */
    public static final class E2eeException extends RuntimeException {
        public E2eeException(@NonNull String code) {
            super(code);
        }
    }

    private static final class CachedDevices {
        @NonNull final ConversationE2eeDto state;
        final long expiresAtMs;

        CachedDevices(@NonNull ConversationE2eeDto state, long expiresAtMs) {
            this.state = state;
            this.expiresAtMs = expiresAtMs;
        }
    }
}
