package com.nexachat.data.support;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.common.Result;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import retrofit2.Call;
/**
 * Serializes caller-scoped preference REST writes per conversation lane. While
 * one HTTP request is in flight, newer intents for the same lane are coalesced
 * and only the latest value is sent after the in-flight call completes. When
 * the latest intent already matches server-confirmed state, no request is sent.
 *
 * <p>Every {@link ConversationPreferenceLanes.Ticket} submitted here must be
 * settled exactly once. Flown versions settle through {@link OutcomeHandler};
 * versions that never fly (already-satisfied or superseded intents) settle in
 * this queue via {@link ConversationPreferenceLanes#finish}.
 */
public final class ConversationPreferenceNetworkQueue {

    public interface Executor {
        @NonNull
        Single<Result<Void>> execute(@NonNull Call<Void> call);
    }

    public interface OutcomeHandler {
        @NonNull
        Single<Result<Void>> onArchiveNetworkComplete(
                @NonNull String conversationId,
                long version,
                boolean attemptedArchived,
                @NonNull Result<Void> result);

        @NonNull
        Single<Result<Void>> onMuteNetworkComplete(
                @NonNull String conversationId,
                long version,
                @NonNull MuteState attempted,
                @NonNull Result<Void> result);

        @NonNull
        Single<Result<Void>> onPinNetworkComplete(
                @NonNull String conversationId,
                long version,
                @NonNull PinState attempted,
                @NonNull Result<Void> result);
    }

    public static final class MuteState {
        public final boolean muted;
        @Nullable public final Long mutedUntilEpochMs;

        public MuteState(boolean muted, @Nullable Long mutedUntilEpochMs) {
            this.muted = muted;
            this.mutedUntilEpochMs = mutedUntilEpochMs;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof MuteState state)) return false;
            return muted == state.muted
                    && Objects.equals(mutedUntilEpochMs, state.mutedUntilEpochMs);
        }

        @Override
        public int hashCode() {
            return Objects.hash(muted, mutedUntilEpochMs);
        }
    }

    public static final class PinState {
        public final boolean pinned;
        @Nullable public final Long pinnedAtEpochMs;

        public PinState(boolean pinned, @Nullable Long pinnedAtEpochMs) {
            this.pinned = pinned;
            this.pinnedAtEpochMs = pinnedAtEpochMs;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof PinState state)) return false;
            return pinned == state.pinned
                    && Objects.equals(pinnedAtEpochMs, state.pinnedAtEpochMs);
        }

        @Override
        public int hashCode() {
            return Objects.hash(pinned, pinnedAtEpochMs);
        }
    }

    private static final class ArchiveLane {
        public boolean seeded;
        public boolean confirmedArchived;
        @Nullable public Boolean pendingArchived;
        public long pendingVersion;
        public boolean networkBusy;
    }

    private static final class MuteLane {
        public boolean seeded;
        public boolean confirmedMuted;
        @Nullable public Long confirmedUntil;
        @Nullable public MuteState pending;
        public long pendingVersion;
        public boolean networkBusy;
    }

    private static final class PinLane {
        public boolean seeded;
        public boolean confirmedPinned;
        @Nullable public Long confirmedPinnedAt;
        @Nullable public PinState pending;
        public long pendingVersion;
        public boolean networkBusy;
    }

    private final Executor executor;
    private final OutcomeHandler outcomeHandler;
    private final ConversationPreferenceLanes preferenceLanes;
    private final Map<String, ArchiveLane> archiveLanes = new HashMap<>();
    private final Map<String, MuteLane> muteLanes = new HashMap<>();
    private final Map<String, PinLane> pinLanes = new HashMap<>();
    private final AtomicLong sessionGeneration = new AtomicLong();
    private final CompositeDisposable followUps = new CompositeDisposable();

    public ConversationPreferenceNetworkQueue(
            @NonNull Executor executor,
            @NonNull OutcomeHandler outcomeHandler,
            @NonNull ConversationPreferenceLanes preferenceLanes) {
        this.executor = Objects.requireNonNull(executor, "executor");
        this.outcomeHandler = Objects.requireNonNull(outcomeHandler, "outcomeHandler");
        this.preferenceLanes = Objects.requireNonNull(preferenceLanes, "preferenceLanes");
    }

    public void seedArchiveIfUnknown(@NonNull String conversationId, boolean archived) {
        synchronized (archiveLanes) {
            ArchiveLane lane = archiveLane(conversationId);
            if (!lane.seeded) {
                lane.seeded = true;
                lane.confirmedArchived = archived;
            }
        }
    }

    public void noteServerArchive(@NonNull String conversationId, boolean archived) {
        synchronized (archiveLanes) {
            ArchiveLane lane = archiveLane(conversationId);
            lane.seeded = true;
            lane.confirmedArchived = archived;
        }
    }

    public boolean confirmedArchived(@NonNull String conversationId) {
        synchronized (archiveLanes) {
            return archiveLane(conversationId).confirmedArchived;
        }
    }

  public void seedMuteIfUnknown(
            @NonNull String conversationId, boolean muted, @Nullable Long until) {
        synchronized (muteLanes) {
            MuteLane lane = muteLane(conversationId);
            if (!lane.seeded) {
                lane.seeded = true;
                lane.confirmedMuted = muted;
                lane.confirmedUntil = until;
            }
        }
    }

    public void noteServerMute(
            @NonNull String conversationId, boolean muted, @Nullable Long until) {
        synchronized (muteLanes) {
            MuteLane lane = muteLane(conversationId);
            lane.seeded = true;
            lane.confirmedMuted = muted;
            lane.confirmedUntil = until;
        }
    }

    @NonNull
    public MuteState confirmedMute(@NonNull String conversationId) {
        synchronized (muteLanes) {
            MuteLane lane = muteLane(conversationId);
            return new MuteState(lane.confirmedMuted, lane.confirmedUntil);
        }
    }

    public void seedPinIfUnknown(
            @NonNull String conversationId, boolean pinned, @Nullable Long pinnedAt) {
        synchronized (pinLanes) {
            PinLane lane = pinLane(conversationId);
            if (!lane.seeded) {
                lane.seeded = true;
                lane.confirmedPinned = pinned;
                lane.confirmedPinnedAt = pinnedAt;
            }
        }
    }

    public void noteServerPin(
            @NonNull String conversationId, boolean pinned, @Nullable Long pinnedAt) {
        synchronized (pinLanes) {
            PinLane lane = pinLane(conversationId);
            lane.seeded = true;
            lane.confirmedPinned = pinned;
            lane.confirmedPinnedAt = pinnedAt;
        }
    }

    @NonNull
    public PinState confirmedPin(@NonNull String conversationId) {
        synchronized (pinLanes) {
            PinLane lane = pinLane(conversationId);
            return new PinState(lane.confirmedPinned, lane.confirmedPinnedAt);
        }
    }

    @NonNull
    public Single<Result<Void>> submitArchive(
            @NonNull String conversationId,
            @NonNull ConversationPreferenceLanes.Ticket ticket,
            boolean archived,
            @NonNull Function<Boolean, Call<Void>> callForArchived) {
        Objects.requireNonNull(conversationId, "conversationId");
        synchronized (archiveLanes) {
            ArchiveLane lane = archiveLane(conversationId);
            if (lane.pendingArchived != null) {
                // A still-undelivered intent is superseded before it could fly;
                // settle its ticket so the lane does not latch inFlight.
                preferenceLanes.finish(
                        conversationId,
                        ConversationPreferenceLanes.Kind.ARCHIVE,
                        lane.pendingVersion);
            }
            lane.pendingArchived = archived;
            lane.pendingVersion = ticket.version;
            if (lane.networkBusy) {
                return Single.just(success());
            }
            return drainArchive(conversationId, callForArchived, ticket.version);
        }
    }

    @NonNull
    public Single<Result<Void>> submitMute(
            @NonNull String conversationId,
            @NonNull ConversationPreferenceLanes.Ticket ticket,
            @NonNull MuteState desired,
            @NonNull Function<MuteState, Call<Void>> callForState) {
        synchronized (muteLanes) {
            MuteLane lane = muteLane(conversationId);
            if (lane.pending != null) {
                // A still-undelivered intent is superseded before it could fly;
                // settle its ticket so the lane does not latch inFlight.
                preferenceLanes.finish(
                        conversationId,
                        ConversationPreferenceLanes.Kind.MUTE,
                        lane.pendingVersion);
            }
            lane.pending = desired;
            lane.pendingVersion = ticket.version;
            if (lane.networkBusy) {
                return Single.just(success());
            }
            return drainMute(conversationId, callForState, ticket.version);
        }
    }

    @NonNull
    public Single<Result<Void>> submitPin(
            @NonNull String conversationId,
            @NonNull ConversationPreferenceLanes.Ticket ticket,
            @NonNull PinState desired,
            @NonNull Function<PinState, Call<Void>> callForState) {
        synchronized (pinLanes) {
            PinLane lane = pinLane(conversationId);
            if (lane.pending != null) {
                // A still-undelivered intent is superseded before it could fly;
                // settle its ticket so the lane does not latch inFlight.
                preferenceLanes.finish(
                        conversationId,
                        ConversationPreferenceLanes.Kind.PIN,
                        lane.pendingVersion);
            }
            lane.pending = desired;
            lane.pendingVersion = ticket.version;
            if (lane.networkBusy) {
                return Single.just(success());
            }
            return drainPin(conversationId, callForState, ticket.version);
        }
    }

    @NonNull
    private Single<Result<Void>> drainArchive(
            @NonNull String conversationId,
            @NonNull Function<Boolean, Call<Void>> callForArchived,
            long awaitVersion) {
        final long gen = sessionGeneration.get();
        ArchiveLane lane = archiveLane(conversationId);
        if (lane.pendingArchived == null) {
            return Single.just(success());
        }
        boolean target = lane.pendingArchived;
        long flightVersion = lane.pendingVersion;
        lane.pendingArchived = null;
        // Guards the terminal handler so a mid-flight dispose settles the ticket
        // exactly once instead of wedging the lane.
        AtomicBoolean settled = new AtomicBoolean(false);
        Single<Result<Void>> flight;
        if (target == lane.confirmedArchived) {
            flight = finishArchiveLane(
                    conversationId, callForArchived, awaitVersion, flightVersion, gen, settled);
        } else {
            lane.networkBusy = true;
            flight = executor.execute(callForArchived.apply(target))
                    .flatMap(result -> {
                        if (gen != sessionGeneration.get()) {
                            return Single.just(success());
                        }
                        // Only a real server acknowledgement confirms state. The
                        // OutcomeHandler may resolve a stale flight to a synthetic
                        // success; that terminal resolution must not mark confirmed.
                        if (result instanceof Result.Success<?>) {
                            synchronized (archiveLanes) {
                                if (gen == sessionGeneration.get()) {
                                    archiveLane(conversationId).confirmedArchived = target;
                                }
                            }
                        }
                        return outcomeHandler.onArchiveNetworkComplete(
                                conversationId, flightVersion, target, result);
                    })
                    .flatMap(resolved -> afterArchiveFlight(
                            conversationId, callForArchived, flightVersion, awaitVersion,
                            gen, resolved, settled));
        }
        return flight.doFinally(() -> settleDisposedArchiveFlight(
                conversationId, callForArchived, flightVersion, gen, settled));
    }

    /**
     * Runs when the downstream of a flight is disposed mid-flight: the terminal
     * handler never ran, so the ticket is settled here exactly once and the lane
     * either drains the next pending intent or releases {@code networkBusy}.
     */
    private void settleDisposedArchiveFlight(
            @NonNull String conversationId,
            @NonNull Function<Boolean, Call<Void>> callForArchived,
            long flightVersion,
            long gen,
            @NonNull AtomicBoolean settled) {
        Single<Result<Void>> followUp = null;
        synchronized (archiveLanes) {
            if (!settled.compareAndSet(false, true) || gen != sessionGeneration.get()) {
                return;
            }
            ArchiveLane lane = archiveLane(conversationId);
            if (lane.pendingArchived != null) {
                followUp = drainArchive(conversationId, callForArchived, lane.pendingVersion);
            } else {
                lane.networkBusy = false;
            }
        }
        if (gen == sessionGeneration.get()) {
            preferenceLanes.finish(
                    conversationId, ConversationPreferenceLanes.Kind.ARCHIVE, flightVersion);
            if (followUp != null) {
                followUp.subscribeOn(Schedulers.io()).subscribe(ignored -> { }, ignored -> { }, followUps);
            }
        }
    }

    @NonNull
    private Single<Result<Void>> afterArchiveFlight(
            @NonNull String conversationId,
            @NonNull Function<Boolean, Call<Void>> callForArchived,
            long flightVersion,
            long awaitVersion,
            long gen,
            @NonNull Result<Void> resolved,
            @NonNull AtomicBoolean settled) {
        synchronized (archiveLanes) {
            if (!settled.compareAndSet(false, true) || gen != sessionGeneration.get()) {
                return Single.just(success());
            }
            ArchiveLane lane = archiveLane(conversationId);
            if (lane.pendingArchived != null) {
                long nextAwait = lane.pendingVersion;
                return drainArchive(conversationId, callForArchived, nextAwait)
                        .map(ignored -> flightVersion == awaitVersion ? resolved : success());
            }
            lane.networkBusy = false;
        }
        return flightVersion == awaitVersion ? Single.just(resolved) : Single.just(success());
    }

    @NonNull
    private Single<Result<Void>> finishArchiveLane(
            @NonNull String conversationId,
            @NonNull Function<Boolean, Call<Void>> callForArchived,
            long awaitVersion,
            long settledVersion,
            long gen,
            @NonNull AtomicBoolean settled) {
        // The coalesced intent already matches confirmed state, so no request
        // flies; the ticket still settles exactly once here.
        Single<Result<Void>> followUp = null;
        synchronized (archiveLanes) {
            if (!settled.compareAndSet(false, true) || gen != sessionGeneration.get()) {
                return Single.just(success());
            }
            ArchiveLane lane = archiveLane(conversationId);
            if (lane.pendingArchived != null) {
                long nextAwait = lane.pendingVersion;
                followUp = drainArchive(conversationId, callForArchived, nextAwait)
                        .map(ignored -> settledVersion == awaitVersion ? success() : success());
            } else {
                lane.networkBusy = false;
            }
        }
        if (gen == sessionGeneration.get()) {
            preferenceLanes.finish(
                    conversationId, ConversationPreferenceLanes.Kind.ARCHIVE, settledVersion);
        }
        return followUp != null ? followUp : Single.just(success());
    }

    @NonNull
    private Single<Result<Void>> drainMute(
            @NonNull String conversationId,
            @NonNull Function<MuteState, Call<Void>> callForState,
            long awaitVersion) {
        final long gen = sessionGeneration.get();
        MuteLane lane = muteLane(conversationId);
        if (lane.pending == null) {
            return Single.just(success());
        }
        MuteState target = lane.pending;
        long flightVersion = lane.pendingVersion;
        lane.pending = null;
        MuteState confirmed = new MuteState(lane.confirmedMuted, lane.confirmedUntil);
        AtomicBoolean settled = new AtomicBoolean(false);
        Single<Result<Void>> flight;
        if (target.equals(confirmed)) {
            flight = finishMuteLane(conversationId, callForState, awaitVersion, flightVersion, gen, settled);
        } else {
            lane.networkBusy = true;
            flight = executor.execute(callForState.apply(target))
                    .flatMap(result -> {
                        if (gen != sessionGeneration.get()) {
                            return Single.just(success());
                        }
                        // Only a real server acknowledgement confirms state. The
                        // OutcomeHandler may resolve a stale flight to a synthetic
                        // success; that terminal resolution must not mark confirmed.
                        if (result instanceof Result.Success<?>) {
                            synchronized (muteLanes) {
                                if (gen == sessionGeneration.get()) {
                                    lane.confirmedMuted = target.muted;
                                    lane.confirmedUntil = target.mutedUntilEpochMs;
                                }
                            }
                        }
                        return outcomeHandler.onMuteNetworkComplete(
                                conversationId, flightVersion, target, result);
                    })
                    .flatMap(resolved -> afterMuteFlight(
                            conversationId, callForState, flightVersion, awaitVersion,
                            gen, resolved, settled));
        }
        return flight.doFinally(() -> settleDisposedMuteFlight(
                conversationId, callForState, flightVersion, gen, settled));
    }

    private void settleDisposedMuteFlight(
            @NonNull String conversationId,
            @NonNull Function<MuteState, Call<Void>> callForState,
            long flightVersion,
            long gen,
            @NonNull AtomicBoolean settled) {
        Single<Result<Void>> followUp = null;
        synchronized (muteLanes) {
            if (!settled.compareAndSet(false, true) || gen != sessionGeneration.get()) {
                return;
            }
            MuteLane lane = muteLane(conversationId);
            if (lane.pending != null) {
                followUp = drainMute(conversationId, callForState, lane.pendingVersion);
            } else {
                lane.networkBusy = false;
            }
        }
        if (gen == sessionGeneration.get()) {
            preferenceLanes.finish(
                    conversationId, ConversationPreferenceLanes.Kind.MUTE, flightVersion);
            if (followUp != null) {
                followUp.subscribeOn(Schedulers.io()).subscribe(ignored -> { }, ignored -> { }, followUps);
            }
        }
    }

    @NonNull
    private Single<Result<Void>> afterMuteFlight(
            @NonNull String conversationId,
            @NonNull Function<MuteState, Call<Void>> callForState,
            long flightVersion,
            long awaitVersion,
            long gen,
            @NonNull Result<Void> resolved,
            @NonNull AtomicBoolean settled) {
        synchronized (muteLanes) {
            if (!settled.compareAndSet(false, true) || gen != sessionGeneration.get()) {
                return Single.just(success());
            }
            MuteLane lane = muteLane(conversationId);
            if (lane.pending != null) {
                long nextAwait = lane.pendingVersion;
                return drainMute(conversationId, callForState, nextAwait)
                        .map(ignored -> flightVersion == awaitVersion ? resolved : success());
            }
            lane.networkBusy = false;
        }
        return flightVersion == awaitVersion ? Single.just(resolved) : Single.just(success());
    }

    @NonNull
    private Single<Result<Void>> finishMuteLane(
            @NonNull String conversationId,
            @NonNull Function<MuteState, Call<Void>> callForState,
            long awaitVersion,
            long settledVersion,
            long gen,
            @NonNull AtomicBoolean settled) {
        // The coalesced intent already matches confirmed state, so no request
        // flies; the ticket still settles exactly once here.
        Single<Result<Void>> followUp = null;
        synchronized (muteLanes) {
            if (!settled.compareAndSet(false, true) || gen != sessionGeneration.get()) {
                return Single.just(success());
            }
            MuteLane lane = muteLane(conversationId);
            if (lane.pending != null) {
                long nextAwait = lane.pendingVersion;
                followUp = drainMute(conversationId, callForState, nextAwait)
                        .map(ignored -> settledVersion == awaitVersion ? success() : success());
            } else {
                lane.networkBusy = false;
            }
        }
        if (gen == sessionGeneration.get()) {
            preferenceLanes.finish(
                    conversationId, ConversationPreferenceLanes.Kind.MUTE, settledVersion);
        }
        return followUp != null ? followUp : Single.just(success());
    }

    @NonNull
    private Single<Result<Void>> drainPin(
            @NonNull String conversationId,
            @NonNull Function<PinState, Call<Void>> callForState,
            long awaitVersion) {
        final long gen = sessionGeneration.get();
        PinLane lane = pinLane(conversationId);
        if (lane.pending == null) {
            return Single.just(success());
        }
        PinState target = lane.pending;
        long flightVersion = lane.pendingVersion;
        lane.pending = null;
        PinState confirmed = new PinState(lane.confirmedPinned, lane.confirmedPinnedAt);
        AtomicBoolean settled = new AtomicBoolean(false);
        Single<Result<Void>> flight;
        if (target.equals(confirmed)) {
            flight = finishPinLane(conversationId, callForState, awaitVersion, flightVersion, gen, settled);
        } else {
            lane.networkBusy = true;
            flight = executor.execute(callForState.apply(target))
                    .flatMap(result -> {
                        if (gen != sessionGeneration.get()) {
                            return Single.just(success());
                        }
                        // Only a real server acknowledgement confirms state. The
                        // OutcomeHandler may resolve a stale flight to a synthetic
                        // success; that terminal resolution must not mark confirmed.
                        if (result instanceof Result.Success<?>) {
                            synchronized (pinLanes) {
                                if (gen == sessionGeneration.get()) {
                                    lane.confirmedPinned = target.pinned;
                                    lane.confirmedPinnedAt = target.pinnedAtEpochMs;
                                }
                            }
                        }
                        return outcomeHandler.onPinNetworkComplete(
                                conversationId, flightVersion, target, result);
                    })
                    .flatMap(resolved -> afterPinFlight(
                            conversationId, callForState, flightVersion, awaitVersion,
                            gen, resolved, settled));
        }
        return flight.doFinally(() -> settleDisposedPinFlight(
                conversationId, callForState, flightVersion, gen, settled));
    }

    private void settleDisposedPinFlight(
            @NonNull String conversationId,
            @NonNull Function<PinState, Call<Void>> callForState,
            long flightVersion,
            long gen,
            @NonNull AtomicBoolean settled) {
        Single<Result<Void>> followUp = null;
        synchronized (pinLanes) {
            if (!settled.compareAndSet(false, true) || gen != sessionGeneration.get()) {
                return;
            }
            PinLane lane = pinLane(conversationId);
            if (lane.pending != null) {
                followUp = drainPin(conversationId, callForState, lane.pendingVersion);
            } else {
                lane.networkBusy = false;
            }
        }
        if (gen == sessionGeneration.get()) {
            preferenceLanes.finish(
                    conversationId, ConversationPreferenceLanes.Kind.PIN, flightVersion);
            if (followUp != null) {
                followUp.subscribeOn(Schedulers.io()).subscribe(ignored -> { }, ignored -> { }, followUps);
            }
        }
    }

    @NonNull
    private Single<Result<Void>> afterPinFlight(
            @NonNull String conversationId,
            @NonNull Function<PinState, Call<Void>> callForState,
            long flightVersion,
            long awaitVersion,
            long gen,
            @NonNull Result<Void> resolved,
            @NonNull AtomicBoolean settled) {
        synchronized (pinLanes) {
            if (!settled.compareAndSet(false, true) || gen != sessionGeneration.get()) {
                return Single.just(success());
            }
            PinLane lane = pinLane(conversationId);
            if (lane.pending != null) {
                long nextAwait = lane.pendingVersion;
                return drainPin(conversationId, callForState, nextAwait)
                        .map(ignored -> flightVersion == awaitVersion ? resolved : success());
            }
            lane.networkBusy = false;
        }
        return flightVersion == awaitVersion ? Single.just(resolved) : Single.just(success());
    }

    @NonNull
    private Single<Result<Void>> finishPinLane(
            @NonNull String conversationId,
            @NonNull Function<PinState, Call<Void>> callForState,
            long awaitVersion,
            long settledVersion,
            long gen,
            @NonNull AtomicBoolean settled) {
        // The coalesced intent already matches confirmed state, so no request
        // flies; the ticket still settles exactly once here.
        Single<Result<Void>> followUp = null;
        synchronized (pinLanes) {
            if (!settled.compareAndSet(false, true) || gen != sessionGeneration.get()) {
                return Single.just(success());
            }
            PinLane lane = pinLane(conversationId);
            if (lane.pending != null) {
                long nextAwait = lane.pendingVersion;
                followUp = drainPin(conversationId, callForState, nextAwait)
                        .map(ignored -> settledVersion == awaitVersion ? success() : success());
            } else {
                lane.networkBusy = false;
            }
        }
        if (gen == sessionGeneration.get()) {
            preferenceLanes.finish(
                    conversationId, ConversationPreferenceLanes.Kind.PIN, settledVersion);
        }
        return followUp != null ? followUp : Single.just(success());
    }

    @NonNull
    private ArchiveLane archiveLane(@NonNull String conversationId) {
        return archiveLanes.computeIfAbsent(conversationId, ignored -> new ArchiveLane());
    }

    @NonNull
    private MuteLane muteLane(@NonNull String conversationId) {
        return muteLanes.computeIfAbsent(conversationId, ignored -> new MuteLane());
    }

    @NonNull
    private PinLane pinLane(@NonNull String conversationId) {
        return pinLanes.computeIfAbsent(conversationId, ignored -> new PinLane());
    }

    public void resetForTests() {
        resetForSessionBoundary();
    }

    /**
     * Drops every per-conversation lane and bumps the session generation so a
     * new account never observes or mutates state from the previous session.
     */
    public void resetForSessionBoundary() {
        sessionGeneration.incrementAndGet();
        synchronized (archiveLanes) {
            archiveLanes.clear();
        }
        synchronized (muteLanes) {
            muteLanes.clear();
        }
        synchronized (pinLanes) {
            pinLanes.clear();
        }
    }

    @NonNull
    private static Result<Void> success() {
        return new Result.Success<>(null);
    }
}
