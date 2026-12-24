package com.nexachat.summary.repository;

import android.os.SystemClock;
import com.nexachat.core.network.client.ApiCalls;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.TokenRefresher;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.LongPredicate;
import java.util.function.LongSupplier;
import retrofit2.Call;
import retrofit2.Response;
import com.nexachat.summary.api.SummaryApi;
import com.nexachat.summary.dto.SummaryRequest;
import com.nexachat.summary.dto.SummaryResponse;
import com.nexachat.summary.model.SummaryError;
import com.nexachat.summary.model.SummaryErrorMapper;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.model.SummaryScope;
/**
 * Summary API boundary with typed errors and a process-local five-minute cache.
 *
 * <p>The cache key names the conversation, the engine selection, the scope, the LAST_N count,
 * the language, the device zone and,
 * for TODAY, the local date the result belongs to. A summary is therefore never replayed for a
 * different scope, day or zone. Membership/consent changes and session boundaries invalidate
 * cached and pending work. The repository monitor also orders cache clears with UI publication.
 */
public final class SummaryRepository {
    public static final long CACHE_TTL_MILLIS = 5 * 60 * 1000L;
    private static final int MAX_CACHE_ENTRIES = 100;

    private final SummaryApi api;
    private final LongSupplier clock;
    private final LongSupplier elapsedRealtime;
    private final LongSupplier sessionEpoch;
    private final LongPredicate sessionAdmission;
    private final Map<CacheKey, CacheEntry> cache = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<CacheKey, RequestHandle> latestFills = new HashMap<>();
    private final Set<RequestHandle> activeRequests = new HashSet<>();
    private final CopyOnWriteArrayList<Consumer<SummaryError>> invalidationListeners =
            new CopyOnWriteArrayList<>();
    // The repository is a process singleton, matching the lifetime of these subscriptions.
    private final CompositeDisposable sessionSubscriptions = new CompositeDisposable();
    private long cacheEpoch;
    private boolean sessionOpen = true;
    private Long retryAvailableAtMillis;

    public SummaryRepository(SummaryApi api) {
        this(api, System::currentTimeMillis);
    }

    public SummaryRepository(SummaryApi api, SessionEvents sessionEvents) {
        this(api, sessionEvents, System::currentTimeMillis, SystemClock::elapsedRealtime);
    }

    public SummaryRepository(SummaryApi api, SessionEvents sessionEvents, TokenRefresher tokenRefresher) {
        this(api, sessionEvents, System::currentTimeMillis, SystemClock::elapsedRealtime,
                Objects.requireNonNull(tokenRefresher, "tokenRefresher")::sessionEpoch,
                tokenRefresher::isSessionCurrent);
    }

    public SummaryRepository(SummaryApi api, SessionEvents sessionEvents,
            LongSupplier clock, LongSupplier elapsedRealtime) {
        this(api, sessionEvents, clock, elapsedRealtime, () -> 0L, ignored -> true);
    }

    public SummaryRepository(SummaryApi api, SessionEvents sessionEvents,
            LongSupplier clock, LongSupplier elapsedRealtime,
            LongSupplier sessionEpoch, LongPredicate sessionAdmission) {
        this(api, clock, elapsedRealtime, sessionEpoch, sessionAdmission);
        Objects.requireNonNull(sessionEvents, "sessionEvents");
        sessionSubscriptions.add(sessionEvents.getEvents().subscribe(this::onSessionEvent));
        sessionSubscriptions.add(sessionEvents.getLifecycleEvents().subscribe(this::onSessionEvent));
    }

    private void onSessionEvent(SessionEvents.Event event) {
        if (event instanceof SessionEvents.Event.SessionClosing
                || event instanceof SessionEvents.Event.LoggedOut
                || event instanceof SessionEvents.Event.ReauthenticationRequired) {
            synchronized (this) {
                sessionOpen = false;
                retryAvailableAtMillis = null;
                clearCache();
            }
        } else if (event instanceof SessionEvents.Event.SessionAvailable) {
            synchronized (this) {
                sessionOpen = true;
                retryAvailableAtMillis = null;
                // Also handles replacing an account without an intervening logout event.
                clearCache();
            }
        }
    }

    public SummaryRepository(SummaryApi api, LongSupplier clock) {
        this(api, clock, SystemClock::elapsedRealtime);
    }

    public SummaryRepository(SummaryApi api, LongSupplier clock, LongSupplier elapsedRealtime) {
        this(api, clock, elapsedRealtime, () -> 0L, ignored -> true);
    }

    private SummaryRepository(SummaryApi api, LongSupplier clock, LongSupplier elapsedRealtime,
            LongSupplier sessionEpoch, LongPredicate sessionAdmission) {
        this.api = Objects.requireNonNull(api, "api");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.elapsedRealtime = Objects.requireNonNull(elapsedRealtime, "elapsedRealtime");
        this.sessionEpoch = Objects.requireNonNull(sessionEpoch, "sessionEpoch");
        this.sessionAdmission = Objects.requireNonNull(sessionAdmission, "sessionAdmission");
    }

    public Cancellable request(
            String conversationId,
            SummaryRequest request,
            Callback callback) {
        return request(conversationId, request, false, callback);
    }

    public Cancellable requestLocally(String conversationId, SummaryRequest request, Callback callback) {
        return request(conversationId, request, true, callback);
    }

    private Cancellable request(String conversationId, SummaryRequest request, boolean localOnly,
            Callback callback) {
        Objects.requireNonNull(conversationId, "conversationId");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(callback, "callback");

        CacheKey key = keyFor(conversationId, request, localOnly);
        final RequestHandle handle;
        final long authorizedEpoch;
        synchronized (this) {
            if (!sessionOpen) {
                callback.onError(SummaryError.UNKNOWN);
                return new RequestHandle(key, cacheEpoch, 0L);
            }
            if (!request.isRefresh()) {
                SummaryResponse cached = findCached(key);
                if (cached != null) {
                    callback.onSuccess(cached.asCached());
                    return new RequestHandle(key, cacheEpoch, 0L);
                }
            }
            if (remainingRetryMillis() > 0) {
                callback.onError(SummaryError.RATE_LIMITED);
                return new RequestHandle(key, cacheEpoch, 0L);
            }
            authorizedEpoch = sessionEpoch.getAsLong();
            if (!sessionAdmission.test(authorizedEpoch)) {
                callback.onError(SummaryError.UNKNOWN);
                return new RequestHandle(key, cacheEpoch, authorizedEpoch);
            }
            handle = new RequestHandle(key, cacheEpoch, authorizedEpoch);
            latestFills.put(key, handle);
            activeRequests.add(handle);
        }

        final Call<SummaryResponse> call;
        try {
            SessionBoundRequest session = new SessionBoundRequest(authorizedEpoch);
            call = Objects.requireNonNull(localOnly
                    ? api.summarizeLocally(conversationId, request, session)
                    : api.summarize(conversationId, request, session), "summary call");
        } catch (RuntimeException failure) {
            handle.finishError(SummaryErrorMapper.fromFailure(failure), callback);
            return handle;
        }

        handle.call = call;
        boolean stillAuthorized;
        synchronized (this) {
            stillAuthorized = !handle.cancelled && !handle.finished && sessionOpen
                    && handle.epoch == cacheEpoch
                    && isSessionEpochCurrent(authorizedEpoch);
        }
        if (!stillAuthorized) {
            call.cancel();
            boolean deliverError;
            synchronized (this) {
                deliverError = !handle.cancelled && !handle.finished;
            }
            if (deliverError) {
                handle.finishError(SummaryError.UNKNOWN, callback);
            }
            return handle;
        }
        try {
            call.enqueue(new retrofit2.Callback<SummaryResponse>() {
                @Override
                public void onResponse(Call<SummaryResponse> ignored, Response<SummaryResponse> response) {
                    if (response.isSuccessful() && response.body() != null) {
                        SummaryResponse summary = response.body();
                        if (localOnly && !"LOCAL".equals(summary.getGeneratedBy())) {
                            handle.finishError(SummaryError.LOCAL_MODE_UNAVAILABLE, callback);
                        } else {
                            handle.finishSuccess(summary, callback);
                        }
                        return;
                    }
                    ApiCalls.Failure failure = ApiCalls.failureOf(response);
                    SummaryError error = SummaryErrorMapper.fromHttpFailure(failure, localOnly);
                    handle.finishError(error, failure.getRetryAfterSeconds(), callback);
                }

                @Override
                public void onFailure(Call<SummaryResponse> ignored, Throwable failure) {
                    handle.finishError(SummaryErrorMapper.fromFailure(failure), callback);
                }
            });
        } catch (RuntimeException failure) {
            handle.finishError(SummaryErrorMapper.fromFailure(failure), callback);
        }
        return handle;
    }

    /** Returns a still-valid cached response only when its id matches saved UI state. */
    public Optional<SummaryResponse> findCachedById(
            String conversationId,
            SummaryRequest request,
            String summaryId) {
        return findCachedById(conversationId, request, summaryId, false);
    }

    public Optional<SummaryResponse> findCachedLocalById(String conversationId, SummaryRequest request,
            String summaryId) {
        return findCachedById(conversationId, request, summaryId, true);
    }

    public synchronized Optional<SummaryResponse> findCachedResponse(
            String conversationId, SummaryRequest request, boolean localOnly) {
        if (!sessionOpen || conversationId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(findCached(keyFor(conversationId, request, localOnly)));
    }

    private Optional<SummaryResponse> findCachedById(String conversationId, SummaryRequest request,
            String summaryId, boolean localOnly) {
        if (conversationId == null || request == null || summaryId == null) {
            return Optional.empty();
        }
        return findCachedResponse(conversationId, request, localOnly)
                .filter(response -> summaryId.equals(response.getSummaryId()));
    }

    /** Drops cached and pending summaries at the same epoch boundary as UI publication. */
    public void clearCache() {
        invalidateCache(null);
    }

    private void invalidateCache(SummaryError reason) {
        com.nexachat.feature.summary.ui.SummaryBottomSheetFragment.clearCitationContextCache();
        List<RequestHandle> pending;
        synchronized (this) {
            cacheEpoch++;
            cache.clear();
            latestFills.clear();
            pending = new ArrayList<>(activeRequests);
            activeRequests.clear();
            for (RequestHandle handle : pending) {
                handle.cancelled = true;
            }
            for (Consumer<SummaryError> listener : invalidationListeners) {
                listener.accept(reason);
            }
        }
        for (RequestHandle handle : pending) {
            Call<?> call = handle.call;
            if (call != null) {
                call.cancel();
            }
        }
    }

    private boolean isSessionEpochCurrent(long expectedEpoch) {
        return sessionEpoch.getAsLong() == expectedEpoch && sessionAdmission.test(expectedEpoch);
    }

    public synchronized long cacheEpoch() {
        return cacheEpoch;
    }

    public synchronized long remainingRetryMillis() {
        return retryAvailableAtMillis == null
                ? 0 : Math.max(0, retryAvailableAtMillis - elapsedRealtime.getAsLong());
    }

    public synchronized Cancellable onCacheInvalidated(Consumer<SummaryError> listener) {
        Objects.requireNonNull(listener, "listener");
        invalidationListeners.add(listener);
        return () -> invalidationListeners.remove(listener);
    }

    private CacheKey keyFor(String conversationId, SummaryRequest request, boolean localOnly) {
        String zone = request.getTimeZone();
        String localDate = request.getScope() == SummaryScope.TODAY ? localDate(zone) : null;
        return new CacheKey(conversationId, request.getScope(), request.getLimit(),
                request.getLanguage(), zone, localDate, localOnly);
    }

    private String localDate(String zone) {
        long now = clock.getAsLong();
        try {
            ZoneId zoneId = zone == null || zone.trim().isEmpty()
                    ? ZoneId.systemDefault()
                    : ZoneId.of(zone);
            return Instant.ofEpochMilli(now).atZone(zoneId).toLocalDate().toString();
        } catch (DateTimeException invalidZone) {
            return Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate().toString();
        }
    }

    private SummaryResponse findCached(CacheKey key) {
        synchronized (this) {
            CacheEntry entry = cache.get(key);
            if (entry == null) {
                return null;
            }
            long age = clock.getAsLong() - entry.createdAtMillis;
            if (age < 0 || age >= CACHE_TTL_MILLIS) {
                cache.remove(key);
                return null;
            }
            return entry.response;
        }
    }

    private void putCached(CacheKey key, SummaryResponse response) {
        synchronized (this) {
            cache.put(key, new CacheEntry(response, clock.getAsLong()));
            while (cache.size() > MAX_CACHE_ENTRIES) {
                Iterator<CacheKey> keys = cache.keySet().iterator();
                keys.next();
                keys.remove();
            }
        }
    }

    public interface Callback {
        void onSuccess(SummaryResponse response);

        void onError(SummaryError error);
    }

    public interface Cancellable {
        void cancel();
    }

    private final class RequestHandle implements Cancellable {
        private final CacheKey key;
        private final long epoch;
        private final long sessionEpoch;
        private volatile Call<?> call;
        private volatile boolean cancelled;
        private boolean finished;

        private RequestHandle(CacheKey key, long epoch, long sessionEpoch) {
            this.key = key;
            this.epoch = epoch;
            this.sessionEpoch = sessionEpoch;
        }

        @Override
        public void cancel() {
            Call<?> pending;
            synchronized (SummaryRepository.this) {
                if (cancelled) {
                    return;
                }
                cancelled = true;
                latestFills.remove(key, this);
                activeRequests.remove(this);
                pending = call;
            }
            if (pending != null) {
                pending.cancel();
            }
        }

        private void finishSuccess(SummaryResponse response, Callback callback) {
            synchronized (SummaryRepository.this) {
                if (cancelled || finished) {
                    return;
                }
                finished = true;
                activeRequests.remove(this);
                boolean currentEpoch = epoch == cacheEpoch && isSessionEpochCurrent(sessionEpoch);
                // A newer request owns this key even if it has already failed or finished.
                if (latestFills.remove(key, this) && currentEpoch) {
                    putCached(key, response);
                }
                // Delivery and invalidation have one ordering point. A consent clear that
                // already ran cannot be followed by success from its old request epoch.
                if (currentEpoch) {
                    callback.onSuccess(response);
                } else {
                    callback.onError(SummaryError.UNKNOWN);
                }
            }
        }

        private void finishError(SummaryError error, Callback callback) {
            finishError(error, 0, callback);
        }

        private void finishError(SummaryError error, int retryAfterSeconds, Callback callback) {
            synchronized (SummaryRepository.this) {
                if (cancelled || finished) {
                    return;
                }
                finished = true;
                latestFills.remove(key, this);
                activeRequests.remove(this);
                if (epoch != cacheEpoch || !isSessionEpochCurrent(sessionEpoch)) {
                    callback.onError(SummaryError.UNKNOWN);
                    return;
                }
                if (error == SummaryError.NOT_MEMBER || error == SummaryError.CONSENT_CHANGED) {
                    invalidateCache(error);
                }
                if (error == SummaryError.RATE_LIMITED && retryAfterSeconds > 0) {
                    long deadline = elapsedRealtime.getAsLong() + retryAfterSeconds * 1000L;
                    if (retryAvailableAtMillis == null || deadline > retryAvailableAtMillis) {
                        retryAvailableAtMillis = deadline;
                    }
                }
                callback.onError(error);
            }
        }
    }

    private static final class CacheKey {
        private final String conversationId;
        private final SummaryScope scope;
        private final Integer limit;
        private final SummaryLanguage language;
        private final String timeZone;
        private final String localDate;
        private final boolean localOnly;

        private CacheKey(
                String conversationId,
                SummaryScope scope,
                Integer limit,
                SummaryLanguage language,
                String timeZone,
                String localDate,
                boolean localOnly) {
            this.conversationId = conversationId;
            this.scope = scope;
            this.limit = limit;
            this.language = language;
            this.timeZone = timeZone;
            this.localDate = localDate;
            this.localOnly = localOnly;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof CacheKey)) {
                return false;
            }
            CacheKey that = (CacheKey) other;
            return conversationId.equals(that.conversationId)
                    && localOnly == that.localOnly
                    && scope == that.scope
                    && Objects.equals(limit, that.limit)
                    && language == that.language
                    && Objects.equals(timeZone, that.timeZone)
                    && Objects.equals(localDate, that.localDate);
        }

        @Override
        public int hashCode() {
            return Objects.hash(conversationId, scope, limit, language, timeZone, localDate, localOnly);
        }
    }

    private static final class CacheEntry {
        private final SummaryResponse response;
        private final long createdAtMillis;

        private CacheEntry(SummaryResponse response, long createdAtMillis) {
            this.response = response;
            this.createdAtMillis = createdAtMillis;
        }
    }
}
