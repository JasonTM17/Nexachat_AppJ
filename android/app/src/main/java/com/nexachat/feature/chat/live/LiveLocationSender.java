package com.nexachat.feature.chat.live;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.network.ApiResult;
import com.nexachat.data.TimeAndJwt;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.processors.FlowableProcessor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.inject.Inject;
import javax.inject.Singleton;

/**
 * Owns the sharer's side of one ephemeral live-location session: it opens the
 * session, publishes positions on the server's cadence, and ends the session
 * when the user stops it or the absolute expiry passes. No Android types, so the
 * cadence and expiry decisions are unit-testable on the JVM; the foreground
 * service supplies the fixes and follows {@link #shares()}.
 */
@Singleton
public final class LiveLocationSender {

    /** Injectable wall clock so a test can walk a session to its expiry. */
    public interface Clock {
        long nowMillis();
    }

    public static final Clock SYSTEM_CLOCK = System::currentTimeMillis;

    public enum Phase { IDLE, STARTING, SHARING, STOPPING }

    /** Failure codes surfaced to the UI; each maps to one localized message. */
    public static final String FAILURE_DURATION = "DURATION_NOT_ALLOWED";
    public static final String FAILURE_COORDINATE = "COORDINATE_INVALID";
    public static final String FAILURE_SESSION = "SESSION_INVALID";
    public static final String FAILURE_NETWORK = "NETWORK";
    public static final String FAILURE_ENDED = "SESSION_ENDED";

    /** One sharing attempt. {@code failure} is set only on a rejected attempt. */
    public record Share(
            @NonNull Phase phase,
            @Nullable String conversationId,
            @Nullable String sessionId,
            long durationSeconds,
            long expiresAtEpochMillis,
            long lastUpdateMillis,
            double lat,
            double lon,
            @Nullable String failure) {

        @NonNull
        public static Share idle() {
            return new Share(Phase.IDLE, null, null, 0L, 0L, 0L, 0.0, 0.0, null);
        }

        public boolean isSharing() {
            return phase == Phase.SHARING;
        }

        /** True while a start or stop call is outstanding. */
        public boolean isInFlight() {
            return phase == Phase.STARTING || phase == Phase.STOPPING;
        }

        public long remainingSeconds(long nowMillis) {
            return LiveLocationRules.remainingSeconds(expiresAtEpochMillis, nowMillis);
        }
    }

    private final LiveLocationRepository repository;
    private final Clock clock;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final SerialDisposable startDisposable = new SerialDisposable();
    private final AtomicLong startGeneration = new AtomicLong();
    private final BehaviorProcessor<Share> rawShares = BehaviorProcessor.createDefault(Share.idle());
    private final FlowableProcessor<Share> shares = rawShares.toSerialized();
    private final AtomicBoolean updateInFlight = new AtomicBoolean(false);

    @Inject
    public LiveLocationSender(@NonNull LiveLocationRepository repository) {
        this(repository, SYSTEM_CLOCK);
    }

    public LiveLocationSender(@NonNull LiveLocationRepository repository, @NonNull Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /** Emits every sharing transition, starting with the current state. */
    @NonNull
    public Flowable<Share> shares() {
        return shares.hide();
    }

    @NonNull
    public Share current() {
        Share value = rawShares.getValue();
        return value == null ? Share.idle() : value;
    }

    public boolean isSharing() {
        return current().isSharing();
    }

    /**
     * Opens a session carrying the first fix. A duration outside the server
     * allow-list or an unusable coordinate is rejected locally, before any call.
     */
    public void startSharing(
            @NonNull String conversationId, long durationSeconds, double lat, double lon) {
        Share current = current();
        if (current.isInFlight() || current.isSharing()) {
            return;
        }
        if (!LiveLocationRules.isAllowedDuration(durationSeconds)) {
            publish(new Share(Phase.IDLE, conversationId, null, durationSeconds, 0L, 0L,
                    lat, lon, FAILURE_DURATION));
            return;
        }
        if (!LiveLocationRules.isValidCoordinate(lat, lon)) {
            publish(new Share(Phase.IDLE, conversationId, null, durationSeconds, 0L, 0L,
                    lat, lon, FAILURE_COORDINATE));
            return;
        }
        long generation = startGeneration.incrementAndGet();
        publish(new Share(Phase.STARTING, conversationId, null, durationSeconds, 0L,
                clock.nowMillis(), lat, lon, null));
        startDisposable.set(repository.start(conversationId, durationSeconds, lat, lon)
                .subscribe(result -> onStartResult(conversationId, durationSeconds, lat, lon, generation, result),
                        ignored -> {
                            if (generation == startGeneration.get()) {
                                publish(Share.idle());
                            }
                        }));
    }

    /**
     * Offers a new position. Fixes are dropped while the server minimum interval
     * has not elapsed or another update is still in flight, and a session past
     * its absolute expiry ends here without a round-trip.
     */
    public void onFix(double lat, double lon) {
        Share share = current();
        if (!share.isSharing()) {
            return;
        }
        long now = clock.nowMillis();
        if (LiveLocationRules.isExpired(share.expiresAtEpochMillis(), now)) {
            publish(ended(share));
            return;
        }
        if (!LiveLocationRules.isValidCoordinate(lat, lon)) {
            return;
        }
        if (!LiveLocationRules.canSendUpdate(share.lastUpdateMillis(), now)
                || !updateInFlight.compareAndSet(false, true)) {
            return;
        }
        String conversationId = share.conversationId();
        String sessionId = share.sessionId();
        disposables.add(repository.update(conversationId, sessionId, lat, lon)
                .subscribe(result -> onUpdateResult(share, lat, lon, result),
                        ignored -> onUpdateFailure(share)));
    }

    /** Ends the session on the server and locally; safe to call twice. */
    public void stopSharing() {
        Share share = current();
        if (!share.isSharing() || share.conversationId() == null || share.sessionId() == null) {
            if (share.phase() == Phase.STARTING) {
                startGeneration.incrementAndGet();
                startDisposable.set(null);
                publish(Share.idle());
            }
            return;
        }
        startGeneration.incrementAndGet();
        startDisposable.set(null);
        publish(new Share(Phase.STOPPING, share.conversationId(), share.sessionId(),
                share.durationSeconds(), share.expiresAtEpochMillis(), share.lastUpdateMillis(),
                share.lat(), share.lon(), null));
        disposables.add(repository.stop(share.conversationId(), share.sessionId())
                .subscribe(ignored -> publish(Share.idle()), ignored -> publish(Share.idle())));
    }

    /** Lets a periodic ticker finalize a session whose expiry has passed. */
    public void expireIfDue() {
        Share share = current();
        if (share.isSharing()
                && LiveLocationRules.isExpired(share.expiresAtEpochMillis(), clock.nowMillis())) {
            publish(ended(share));
        }
    }

    public void close() {
        startGeneration.incrementAndGet();
        startDisposable.dispose();
        disposables.clear();
        updateInFlight.set(false);
    }

    /**
     * Session boundary (logout or account switch): every in-flight call is
     * dropped, the update gate is released and the published state returns to
     * idle so no position of the previous account keeps flowing.
     */
    public void resetForSessionBoundary() {
        startGeneration.incrementAndGet();
        startDisposable.set(null);
        disposables.clear();
        updateInFlight.set(false);
        publish(Share.idle());
    }

    private void onStartResult(
            String conversationId, long durationSeconds, double lat, double lon,
            long generation, ApiResult<LiveLocationDto> result) {
        if (generation != startGeneration.get()) {
            if (result instanceof ApiResult.Success<LiveLocationDto> staleSuccess
                    && staleSuccess.getBody() != null
                    && staleSuccess.getBody().getSessionId() != null
                    && !staleSuccess.getBody().getSessionId().isBlank()) {
                repository.stop(conversationId, staleSuccess.getBody().getSessionId())
                        .subscribe(ignored -> { }, ignored -> { });
            }
            return;
        }
        if (!(result instanceof ApiResult.Success<LiveLocationDto> success)) {
            publish(rejected(conversationId, durationSeconds, lat, lon, result));
            return;
        }
        LiveLocationDto body = success.getBody();
        Long expiresAt = body == null ? null : TimeAndJwt.isoToEpochMsOrNull(body.getExpiresAt());
        if (body == null || body.getSessionId() == null || body.getSessionId().isBlank()
                || expiresAt == null) {
            publish(new Share(Phase.IDLE, conversationId, null, durationSeconds, 0L, 0L,
                    lat, lon, FAILURE_SESSION));
            return;
        }
        long now = clock.nowMillis();
        if (LiveLocationRules.isExpired(expiresAt, now)) {
            publish(new Share(Phase.IDLE, conversationId, body.getSessionId(), durationSeconds,
                    expiresAt, now, lat, lon, FAILURE_ENDED));
            return;
        }
        publish(new Share(Phase.SHARING, conversationId, body.getSessionId(), durationSeconds,
                expiresAt, now, coordinate(body.getLat(), lat), coordinate(body.getLon(), lon),
                null));
    }

    private void onUpdateResult(Share share, double lat, double lon,
                                ApiResult<LiveLocationDto> result) {
        updateInFlight.set(false);
        long now = clock.nowMillis();
        if (result instanceof ApiResult.Success<LiveLocationDto> success) {
            LiveLocationDto body = success.getBody();
            if (body != null && LiveLocationRules.endsSession(body.getStatus())) {
                publish(ended(share));
                return;
            }
            if (!current().isSharing() || !sessionMatches(share)) {
                return;
            }
            publish(new Share(Phase.SHARING, share.conversationId(), share.sessionId(),
                    share.durationSeconds(), share.expiresAtEpochMillis(), now,
                    coordinate(body == null ? null : body.getLat(), lat),
                    coordinate(body == null ? null : body.getLon(), lon), null));
            return;
        }
        if (result instanceof ApiResult.HttpError<LiveLocationDto> http && isTerminal(http)) {
            publish(ended(share));
            return;
        }
        onUpdateFailure(share);
    }

    private void onUpdateFailure(Share share) {
        updateInFlight.set(false);
        if (!current().isSharing() || !sessionMatches(share)) {
            return;
        }
        // Keep the session: a dropped update is retried at the next fix, and only
        // the absolute expiry or an explicit stop ends sharing.
        publish(new Share(Phase.SHARING, share.conversationId(), share.sessionId(),
                share.durationSeconds(), share.expiresAtEpochMillis(), clock.nowMillis(),
                share.lat(), share.lon(), null));
    }

    private boolean sessionMatches(Share share) {
        Share current = current();
        return LiveLocationRules.matchesSession(share.sessionId(), current.sessionId())
                && share.conversationId() != null
                && share.conversationId().equals(current.conversationId());
    }

    /**
     * Only the server's 429 throttle is worth retrying. Every other refusal means
     * the server no longer holds this session — unknown or already ended,
     * feature disabled, conversation encrypted, blocked, membership revoked, or
     * auth expired — and a bad coordinate cannot reach here because the sender
     * validates with the same bounds the server uses.
     */
    private static boolean isTerminal(ApiResult.HttpError<LiveLocationDto> http) {
        return !"RATE_LIMITED".equals(http.getErrorCode());
    }

    private static Share rejected(
            String conversationId, long durationSeconds, double lat, double lon,
            ApiResult<LiveLocationDto> result) {
        String failure = FAILURE_NETWORK;
        if (result instanceof ApiResult.HttpError<LiveLocationDto> http) {
            failure = http.getErrorCode() != null ? http.getErrorCode()
                    : "HTTP_" + http.getStatus();
        }
        return new Share(Phase.IDLE, conversationId, null, durationSeconds, 0L, 0L,
                lat, lon, failure);
    }

    private static Share ended(Share share) {
        return new Share(Phase.IDLE, share.conversationId(), null, share.durationSeconds(),
                share.expiresAtEpochMillis(), share.lastUpdateMillis(), share.lat(), share.lon(),
                null);
    }

    private static double coordinate(@Nullable Double value, double fallback) {
        return value == null ? fallback : value;
    }

    private void publish(Share next) {
        shares.onNext(next);
    }
}
