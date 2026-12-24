package com.nexachat.feature.chat.live.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.data.support.TimeAndJwt;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.processors.FlowableProcessor;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.feature.chat.live.dto.LiveLocationDto;
import com.nexachat.feature.chat.live.repository.LiveLocationRepository;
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
    private long accountGeneration;
    private volatile Share state = Share.idle();
    private final FlowableProcessor<Share> shares = BehaviorProcessor.createDefault(state).toSerialized();
    @Nullable private Share updateInFlight;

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
        return state;
    }

    public boolean isSharing() {
        return current().isSharing();
    }

    /**
     * Opens a session carrying the first fix. A duration outside the server
     * allow-list or an unusable coordinate is rejected locally, before any call.
     */
    public synchronized void startSharing(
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
        long account = accountGeneration;
        Share starting = new Share(Phase.STARTING, conversationId, null, durationSeconds, 0L,
                clock.nowMillis(), lat, lon, null);
        publish(starting);
        if (current() != starting) return;
        // A cancelled start may already have created a server session. Keep its
        // reply until we know which session to stop, even if a new start follows.
        repository.start(conversationId, durationSeconds, lat, lon)
                .subscribe(result -> onStartResult(starting, account, result),
                        ignored -> finishIfCurrent(starting), disposables);
    }

    /**
     * Offers a new position. Fixes are dropped while the server minimum interval
     * has not elapsed or another update is still in flight, and a session past
     * its absolute expiry ends here without a round-trip.
     */
    public synchronized void onFix(double lat, double lon) {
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
                || updateInFlight == share) {
            return;
        }
        updateInFlight = share;
        String conversationId = share.conversationId();
        String sessionId = share.sessionId();
        repository.update(conversationId, sessionId, lat, lon)
                .subscribe(result -> onUpdateResult(share, lat, lon, result),
                        ignored -> onUpdateFailure(share), disposables);
    }

    /** Ends the session on the server and locally; safe to call twice. */
    public synchronized void stopSharing() {
        Share share = current();
        if (!share.isSharing() || share.conversationId() == null || share.sessionId() == null) {
            if (share.phase() == Phase.STARTING) {
                publish(Share.idle());
            }
            return;
        }
        Share stopping = new Share(Phase.STOPPING, share.conversationId(), share.sessionId(),
                share.durationSeconds(), share.expiresAtEpochMillis(), share.lastUpdateMillis(),
                share.lat(), share.lon(), null);
        publish(stopping);
        if (current() != stopping) return;
        repository.stop(share.conversationId(), share.sessionId())
                .subscribe(ignored -> finishIfCurrent(stopping),
                        ignored -> finishIfCurrent(stopping), disposables);
    }

    private synchronized void finishIfCurrent(Share expected) {
        if (current() == expected) publish(Share.idle());
    }

    /** Lets a periodic ticker finalize a session whose expiry has passed. */
    public synchronized void expireIfDue() {
        Share share = current();
        if (share.isSharing()
                && LiveLocationRules.isExpired(share.expiresAtEpochMillis(), clock.nowMillis())) {
            publish(ended(share));
        }
    }

    public void close() {
        resetForSessionBoundary();
    }

    /**
     * Session boundary (logout or account switch): every in-flight call is
     * dropped, the update gate is released and the published state returns to
     * idle so no position of the previous account keeps flowing.
     */
    public synchronized void resetForSessionBoundary() {
        accountGeneration++;
        disposables.clear();
        publish(Share.idle());
    }

    private synchronized void onStartResult(
            Share starting, long account, ApiResult<LiveLocationDto> result) {
        if (account != accountGeneration) return;
        String conversationId = starting.conversationId();
        if (current() != starting) {
            if (result instanceof ApiResult.Success<LiveLocationDto> staleSuccess
                    && staleSuccess.getBody() != null
                    && staleSuccess.getBody().getSessionId() != null
                    && !staleSuccess.getBody().getSessionId().isBlank()) {
                repository.stop(conversationId, staleSuccess.getBody().getSessionId())
                        .subscribe(ignored -> { }, ignored -> { }, disposables);
            }
            return;
        }
        long durationSeconds = starting.durationSeconds();
        double lat = starting.lat();
        double lon = starting.lon();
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

    private synchronized void onUpdateResult(Share share, double lat, double lon,
                                             ApiResult<LiveLocationDto> result) {
        if (updateInFlight != share) return;
        long now = clock.nowMillis();
        if (result instanceof ApiResult.Success<LiveLocationDto> success) {
            LiveLocationDto body = success.getBody();
            if (body != null && LiveLocationRules.endsSession(body.getStatus())) {
                publish(ended(share));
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

    private synchronized void onUpdateFailure(Share share) {
        if (updateInFlight != share) return;
        // Keep the session: a dropped update is retried at the next fix, and only
        // the absolute expiry or an explicit stop ends sharing.
        publish(new Share(Phase.SHARING, share.conversationId(), share.sessionId(),
                share.durationSeconds(), share.expiresAtEpochMillis(), clock.nowMillis(),
                share.lat(), share.lon(), null));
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
        // Each immutable snapshot owns its update. A late reply must neither
        // release another snapshot's request nor end a replacement session.
        updateInFlight = null;
        // A subscriber may stop immediately. Serialized delivery queues nested
        // emissions, so the current state must advance before notifying it.
        state = next;
        shares.onNext(next);
    }
}
