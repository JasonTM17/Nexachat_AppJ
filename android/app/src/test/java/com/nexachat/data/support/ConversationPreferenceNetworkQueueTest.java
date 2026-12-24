package com.nexachat.data.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.core.common.Result;
import io.reactivex.rxjava3.core.Single;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.Before;
import org.junit.Test;
import retrofit2.Call;
import retrofit2.Response;
public final class ConversationPreferenceNetworkQueueTest {

    private ConversationPreferenceLanes lanes;
    private ConversationPreferenceNetworkQueue queue;
    private final AtomicInteger concurrent = new AtomicInteger();
    private final List<Boolean> archiveRequests = new CopyOnWriteArrayList<>();

    @Before
    public void setUp() {
        lanes = new ConversationPreferenceLanes();
        concurrent.set(0);
        archiveRequests.clear();
        queue = new ConversationPreferenceNetworkQueue(
                call -> Single.defer(() -> {
                    int active = concurrent.incrementAndGet();
                    try {
                        assertEquals(1, active);
                        Response<Void> response = call.execute();
                        return Single.just(response.isSuccessful()
                                ? new Result.Success<>(null)
                                : Result.failure(
                                        new com.nexachat.core.common.ApiError.Network("fail")));
                    } finally {
                        concurrent.decrementAndGet();
                    }
                }),
                new ConversationPreferenceNetworkQueue.OutcomeHandler() {
                    @Override
                    public Single<Result<Void>> onArchiveNetworkComplete(
                            String conversationId,
                            long version,
                            boolean attemptedArchived,
                            Result<Void> result) {
                        return resolveLane(
                                conversationId,
                                ConversationPreferenceLanes.Kind.ARCHIVE,
                                version,
                                result);
                    }

                    @Override
                    public Single<Result<Void>> onMuteNetworkComplete(
                            String conversationId,
                            long version,
                            ConversationPreferenceNetworkQueue.MuteState attempted,
                            Result<Void> result) {
                        return resolveLane(
                                conversationId,
                                ConversationPreferenceLanes.Kind.MUTE,
                                version,
                                result);
                    }

                    @Override
                    public Single<Result<Void>> onPinNetworkComplete(
                            String conversationId,
                            long version,
                            ConversationPreferenceNetworkQueue.PinState attempted,
                            Result<Void> result) {
                        return resolveLane(
                                conversationId,
                                ConversationPreferenceLanes.Kind.PIN,
                                version,
                                result);
                    }
                },
                lanes);
        queue.seedArchiveIfUnknown("c-1", false);
    }

    /**
     * A queue whose executor blocks inside {@code fromCallable}, so the
     * subscription's onSubscribe has already propagated when a test disposes
     * mid-flight (the production {@code callVoid} executor has the same shape).
     */
    private ConversationPreferenceNetworkQueue blockingQueue() {
        return new ConversationPreferenceNetworkQueue(
                call -> Single.fromCallable(() -> {
                    concurrent.incrementAndGet();
                    try {
                        Response<Void> response = call.execute();
                        return response.isSuccessful()
                                ? new Result.Success<Void>(null)
                                : Result.failure(
                                        new com.nexachat.core.common.ApiError.Network("fail"));
                    } finally {
                        concurrent.decrementAndGet();
                    }
                }),
                outcomeHandler(),
                lanes);
    }

    private ConversationPreferenceNetworkQueue.OutcomeHandler outcomeHandler() {
        return new ConversationPreferenceNetworkQueue.OutcomeHandler() {
            @Override
            public Single<Result<Void>> onArchiveNetworkComplete(
                    String conversationId,
                    long version,
                    boolean attemptedArchived,
                    Result<Void> result) {
                return resolveLane(
                        conversationId,
                        ConversationPreferenceLanes.Kind.ARCHIVE,
                        version,
                        result);
            }

            @Override
            public Single<Result<Void>> onMuteNetworkComplete(
                    String conversationId,
                    long version,
                    ConversationPreferenceNetworkQueue.MuteState attempted,
                    Result<Void> result) {
                return resolveLane(
                        conversationId,
                        ConversationPreferenceLanes.Kind.MUTE,
                        version,
                        result);
            }

            @Override
            public Single<Result<Void>> onPinNetworkComplete(
                    String conversationId,
                    long version,
                    ConversationPreferenceNetworkQueue.PinState attempted,
                    Result<Void> result) {
                return resolveLane(
                        conversationId,
                        ConversationPreferenceLanes.Kind.PIN,
                        version,
                        result);
            }
        };
    }

    /**
     * Mirrors {@code ConversationRepository.resolveOrderedPreferenceResult}
     * minus the Room rollback: a stale completion settles to a synthetic
     * success; a fresh completion passes its real result through.
     */
    private Single<Result<Void>> resolveLane(
            String conversationId,
            ConversationPreferenceLanes.Kind kind,
            long version,
            Result<Void> result) {
        if (lanes.isStale(conversationId, kind, version)) {
            lanes.finish(conversationId, kind, version);
            return Single.just(new Result.Success<>(null));
        }
        lanes.finish(conversationId, kind, version);
        return Single.just(result);
    }

    @Test
    public void archiveUndoArchiveCoalescesWhileFirstArchiveInFlight() throws Exception {
        HoldArchiveCall held = new HoldArchiveCall(new ArrayList<>());
        Function<Boolean, Call<Void>> calls = archived -> {
            archiveRequests.add(archived);
            return archived ? held : new ImmediateVoidCall(false);
        };
        ConversationPreferenceLanes.Ticket first =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.ARCHIVE);
        Thread flight = new Thread(
                () -> queue.submitArchive("c-1", first, true, calls).blockingGet(),
                "archive-flight");
        flight.start();
        held.awaitExecuteReached();
        ConversationPreferenceLanes.Ticket undo =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.ARCHIVE);
        queue.submitArchive("c-1", undo, false, calls).ignoreElement().blockingAwait();
        ConversationPreferenceLanes.Ticket again =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.ARCHIVE);
        queue.submitArchive("c-1", again, true, calls).ignoreElement().blockingAwait();

        held.completeSuccess();
        flight.join(5_000);

        assertEquals(List.of(true), archiveRequests);
        assertTrue(queue.confirmedArchived("c-1"));
    }

    @Test
    public void archiveUndoWhileInFlightWaitsForFirstRequest() throws Exception {
        List<String> order = new ArrayList<>();
        HoldArchiveCall held = new HoldArchiveCall(order);
        Function<Boolean, Call<Void>> calls = archived -> {
            if (archived) return held;
            order.add("unarchive-http");
            return new ImmediateVoidCall(false);
        };

        ConversationPreferenceLanes.Ticket archiveTicket =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.ARCHIVE);
        Single<Result<Void>> first =
                queue.submitArchive("c-1", archiveTicket, true, calls);
        Thread archiveThread = new Thread(first::blockingGet, "archive-flight");
        archiveThread.start();
        held.awaitExecuteReached();
        assertTrue(order.isEmpty());

        ConversationPreferenceLanes.Ticket undoTicket =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.ARCHIVE);
        assertTrue(queue.submitArchive("c-1", undoTicket, false, calls).blockingGet()
                instanceof Result.Success<?>);
        assertEquals(List.of(), order);

        held.completeSuccess();
        try {
            archiveThread.join(5_000);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }

        assertEquals(List.of("archive-http", "unarchive-http"), order);
        assertFalse(queue.confirmedArchived("c-1"));
        assertFalse(lanes.preserveLocalOverServer(
                "c-1", ConversationPreferenceLanes.Kind.ARCHIVE));
    }

    @Test
    public void archiveNoopMatchingConfirmedStillFinishesTheLane() {
        Function<Boolean, Call<Void>> calls = archived -> {
            archiveRequests.add(archived);
            return new ImmediateVoidCall(archived);
        };
        ConversationPreferenceLanes.Ticket ticket =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.ARCHIVE);

        assertTrue(queue.submitArchive("c-1", ticket, false, calls).blockingGet()
                instanceof Result.Success<?>);

        assertTrue(archiveRequests.isEmpty());
        assertFalse(lanes.preserveLocalOverServer(
                "c-1", ConversationPreferenceLanes.Kind.ARCHIVE));
        queue.noteServerArchive("c-1", true);
        assertTrue(queue.confirmedArchived("c-1"));
    }

    @Test
    public void muteNoopMatchingConfirmedStillFinishesTheLane() {
        queue.seedMuteIfUnknown("c-1", false, null);
        List<ConversationPreferenceNetworkQueue.MuteState> requests = new ArrayList<>();
        Function<ConversationPreferenceNetworkQueue.MuteState, Call<Void>> calls =
                state -> {
                    requests.add(state);
                    return new ImmediateVoidCall(false);
                };
        ConversationPreferenceLanes.Ticket ticket =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.MUTE);

        assertTrue(queue.submitMute(
                        "c-1",
                        ticket,
                        new ConversationPreferenceNetworkQueue.MuteState(false, null),
                        calls)
                .blockingGet() instanceof Result.Success<?>);

        assertTrue(requests.isEmpty());
        assertFalse(lanes.preserveLocalOverServer(
                "c-1", ConversationPreferenceLanes.Kind.MUTE));
        queue.noteServerMute("c-1", true, 42L);
        assertEquals(
                new ConversationPreferenceNetworkQueue.MuteState(true, 42L),
                queue.confirmedMute("c-1"));
    }

    @Test
    public void pinNoopMatchingConfirmedStillFinishesTheLane() {
        queue.seedPinIfUnknown("c-1", false, null);
        List<ConversationPreferenceNetworkQueue.PinState> requests = new ArrayList<>();
        Function<ConversationPreferenceNetworkQueue.PinState, Call<Void>> calls =
                state -> {
                    requests.add(state);
                    return new ImmediateVoidCall(false);
                };
        ConversationPreferenceLanes.Ticket ticket =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.PIN);

        assertTrue(queue.submitPin(
                        "c-1",
                        ticket,
                        new ConversationPreferenceNetworkQueue.PinState(false, null),
                        calls)
                .blockingGet() instanceof Result.Success<?>);

        assertTrue(requests.isEmpty());
        assertFalse(lanes.preserveLocalOverServer(
                "c-1", ConversationPreferenceLanes.Kind.PIN));
        queue.noteServerPin("c-1", true, 7L);
        assertEquals(
                new ConversationPreferenceNetworkQueue.PinState(true, 7L),
                queue.confirmedPin("c-1"));
    }

    @Test
    public void supersededPendingTicketStillFinishesTheArchiveLane() throws Exception {
        List<String> order = new ArrayList<>();
        HoldArchiveCall held = new HoldArchiveCall(order);
        Function<Boolean, Call<Void>> calls = archived -> {
            archiveRequests.add(archived);
            return archived ? held : new ImmediateVoidCall(archived);
        };
        ConversationPreferenceLanes.Ticket first =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.ARCHIVE);
        Thread flight = new Thread(
                () -> queue.submitArchive("c-1", first, true, calls).blockingGet(),
                "archive-flight");
        flight.start();
        held.awaitExecuteReached();

        ConversationPreferenceLanes.Ticket superseded =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.ARCHIVE);
        queue.submitArchive("c-1", superseded, false, calls).ignoreElement().blockingAwait();
        ConversationPreferenceLanes.Ticket latest =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.ARCHIVE);
        queue.submitArchive("c-1", latest, true, calls).ignoreElement().blockingAwait();

        held.completeSuccess();
        flight.join(5_000);

        assertEquals(List.of(true), archiveRequests);
        assertTrue(queue.confirmedArchived("c-1"));
        assertFalse(lanes.preserveLocalOverServer(
                "c-1", ConversationPreferenceLanes.Kind.ARCHIVE));
    }

    @Test
    public void staleFailedArchiveFlightDoesNotConfirmOrSkipFollowUp() throws Exception {
        HoldArchiveCall heldFail = new HoldArchiveCall(new ArrayList<>(), true);
        Function<Boolean, Call<Void>> calls = archived -> {
            archiveRequests.add(archived);
            return archiveRequests.size() == 1 ? heldFail : new ImmediateVoidCall(archived);
        };
        ConversationPreferenceLanes.Ticket first =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.ARCHIVE);
        Thread flight = new Thread(
                () -> queue.submitArchive("c-1", first, true, calls).blockingGet(),
                "archive-fail-flight");
        flight.start();
        heldFail.awaitExecuteReached();

        ConversationPreferenceLanes.Ticket again =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.ARCHIVE);
        queue.submitArchive("c-1", again, true, calls).ignoreElement().blockingAwait();

        heldFail.completeSuccess();
        flight.join(5_000);

        // The stale failure must not count as confirmed; the pending intent
        // still needs its own request because the server never archived.
        assertEquals(List.of(true, true), archiveRequests);
        assertTrue(queue.confirmedArchived("c-1"));
        assertFalse(lanes.preserveLocalOverServer(
                "c-1", ConversationPreferenceLanes.Kind.ARCHIVE));
        queue.noteServerArchive("c-1", false);
        assertFalse(queue.confirmedArchived("c-1"));
    }

    @Test
    public void staleFailedMuteFlightDoesNotConfirmOrSkipFollowUp() throws Exception {
        queue.seedMuteIfUnknown("c-1", false, null);
        List<ConversationPreferenceNetworkQueue.MuteState> requests = new ArrayList<>();
        HoldArchiveCall heldFail = new HoldArchiveCall(new ArrayList<>(), true);
        ConversationPreferenceNetworkQueue.MuteState mutedForever =
                new ConversationPreferenceNetworkQueue.MuteState(true, null);
        Function<ConversationPreferenceNetworkQueue.MuteState, Call<Void>> calls =
                state -> {
                    requests.add(state);
                    return requests.size() == 1 ? heldFail : new ImmediateVoidCall(false);
                };
        ConversationPreferenceLanes.Ticket first =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.MUTE);
        Thread flight = new Thread(
                () -> queue.submitMute("c-1", first, mutedForever, calls).blockingGet(),
                "mute-fail-flight");
        flight.start();
        heldFail.awaitExecuteReached();

        ConversationPreferenceLanes.Ticket again =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.MUTE);
        queue.submitMute("c-1", again, mutedForever, calls).ignoreElement().blockingAwait();

        heldFail.completeSuccess();
        flight.join(5_000);

        assertEquals(
                List.of(mutedForever, mutedForever), requests);
        assertEquals(mutedForever, queue.confirmedMute("c-1"));
        assertFalse(lanes.preserveLocalOverServer(
                "c-1", ConversationPreferenceLanes.Kind.MUTE));
        queue.noteServerMute("c-1", false, null);
        assertEquals(
                new ConversationPreferenceNetworkQueue.MuteState(false, null),
                queue.confirmedMute("c-1"));
    }

    @Test
    public void staleFailedPinFlightDoesNotConfirmOrSkipFollowUp() throws Exception {
        queue.seedPinIfUnknown("c-1", false, null);
        List<ConversationPreferenceNetworkQueue.PinState> requests = new ArrayList<>();
        HoldArchiveCall heldFail = new HoldArchiveCall(new ArrayList<>(), true);
        ConversationPreferenceNetworkQueue.PinState pinned =
                new ConversationPreferenceNetworkQueue.PinState(true, 100L);
        Function<ConversationPreferenceNetworkQueue.PinState, Call<Void>> calls =
                state -> {
                    requests.add(state);
                    return requests.size() == 1 ? heldFail : new ImmediateVoidCall(false);
                };
        ConversationPreferenceLanes.Ticket first =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.PIN);
        Thread flight = new Thread(
                () -> queue.submitPin("c-1", first, pinned, calls).blockingGet(),
                "pin-fail-flight");
        flight.start();
        heldFail.awaitExecuteReached();

        ConversationPreferenceLanes.Ticket again =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.PIN);
        queue.submitPin("c-1", again, pinned, calls).ignoreElement().blockingAwait();

        heldFail.completeSuccess();
        flight.join(5_000);

        assertEquals(List.of(pinned, pinned), requests);
        assertEquals(pinned, queue.confirmedPin("c-1"));
        assertFalse(lanes.preserveLocalOverServer(
                "c-1", ConversationPreferenceLanes.Kind.PIN));
        queue.noteServerPin("c-1", false, null);
        assertEquals(
                new ConversationPreferenceNetworkQueue.PinState(false, null),
                queue.confirmedPin("c-1"));
    }

    @Test
    public void disposingAMidFlightArchiveSettlesTheTicketAndUnblocksTheLane() throws Exception {
        HoldArchiveCall held = new HoldArchiveCall(new ArrayList<>());
        AtomicInteger flights = new AtomicInteger();
        Function<Boolean, Call<Void>> calls = archived -> {
            archiveRequests.add(archived);
            return flights.incrementAndGet() == 1 ? held : new ImmediateVoidCall(archived);
        };
        ConversationPreferenceLanes.Ticket first =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.ARCHIVE);
        ConversationPreferenceNetworkQueue disposeQueue = blockingQueue();
        disposeQueue.seedArchiveIfUnknown("c-1", false);
        io.reactivex.rxjava3.disposables.Disposable flight = disposeQueue.submitArchive("c-1", first, true, calls)
                .subscribeOn(io.reactivex.rxjava3.schedulers.Schedulers.io())
                .subscribe(ignored -> { }, ignored -> { });
        held.awaitExecuteReached();

        flight.dispose();

        // The disposed flight never reached its terminal handler, so its ticket
        // is settled exactly once and the lane no longer reports a busy network.
        assertFalse(lanes.preserveLocalOverServer(
                "c-1", ConversationPreferenceLanes.Kind.ARCHIVE));

        ConversationPreferenceLanes.Ticket second =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.ARCHIVE);
        disposeQueue.submitArchive("c-1", second, true, calls).ignoreElement().blockingAwait();

        assertEquals(List.of(true, true), archiveRequests);
        assertTrue(disposeQueue.confirmedArchived("c-1"));
        assertFalse(lanes.preserveLocalOverServer(
                "c-1", ConversationPreferenceLanes.Kind.ARCHIVE));
        held.completeSuccess();
    }

    @Test
    public void disposingAMidFlightMuteSettlesTheTicketAndUnblocksTheLane() throws Exception {
        HoldArchiveCall held = new HoldArchiveCall(new ArrayList<>());
        AtomicInteger flights = new AtomicInteger();
        ConversationPreferenceNetworkQueue.MuteState muted =
                new ConversationPreferenceNetworkQueue.MuteState(true, null);
        Function<ConversationPreferenceNetworkQueue.MuteState, Call<Void>> calls = state ->
                flights.incrementAndGet() == 1 ? held : new ImmediateVoidCall(false);
        ConversationPreferenceLanes.Ticket first =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.MUTE);
        ConversationPreferenceNetworkQueue disposeQueue = blockingQueue();
        disposeQueue.seedMuteIfUnknown("c-1", false, null);
        io.reactivex.rxjava3.disposables.Disposable flight = disposeQueue.submitMute("c-1", first, muted, calls)
                .subscribeOn(io.reactivex.rxjava3.schedulers.Schedulers.io())
                .subscribe(ignored -> { }, ignored -> { });
        held.awaitExecuteReached();

        flight.dispose();

        assertFalse(lanes.preserveLocalOverServer("c-1", ConversationPreferenceLanes.Kind.MUTE));
        ConversationPreferenceLanes.Ticket second =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.MUTE);
        disposeQueue.submitMute("c-1", second, muted, calls).ignoreElement().blockingAwait();
        assertEquals(muted, disposeQueue.confirmedMute("c-1"));
        held.completeSuccess();
    }

    @Test
    public void disposingAMidFlightPinSettlesTheTicketAndUnblocksTheLane() throws Exception {
        HoldArchiveCall held = new HoldArchiveCall(new ArrayList<>());
        AtomicInteger flights = new AtomicInteger();
        ConversationPreferenceNetworkQueue.PinState pinned =
                new ConversationPreferenceNetworkQueue.PinState(true, 7L);
        Function<ConversationPreferenceNetworkQueue.PinState, Call<Void>> calls = state ->
                flights.incrementAndGet() == 1 ? held : new ImmediateVoidCall(false);
        ConversationPreferenceLanes.Ticket first =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.PIN);
        ConversationPreferenceNetworkQueue disposeQueue = blockingQueue();
        disposeQueue.seedPinIfUnknown("c-1", false, null);
        io.reactivex.rxjava3.disposables.Disposable flight = disposeQueue.submitPin("c-1", first, pinned, calls)
                .subscribeOn(io.reactivex.rxjava3.schedulers.Schedulers.io())
                .subscribe(ignored -> { }, ignored -> { });
        held.awaitExecuteReached();

        flight.dispose();

        assertFalse(lanes.preserveLocalOverServer("c-1", ConversationPreferenceLanes.Kind.PIN));
        ConversationPreferenceLanes.Ticket second =
                lanes.begin("c-1", ConversationPreferenceLanes.Kind.PIN);
        disposeQueue.submitPin("c-1", second, pinned, calls).ignoreElement().blockingAwait();
        assertEquals(pinned, disposeQueue.confirmedPin("c-1"));
        held.completeSuccess();
    }

    @Test
    public void resetForSessionBoundaryDropsEveryLaneOfThePreviousAccount() {
        queue.seedArchiveIfUnknown("c-1", true);
        queue.seedMuteIfUnknown("c-1", true, 99L);
        queue.seedPinIfUnknown("c-1", true, 5L);
        lanes.begin("c-1", ConversationPreferenceLanes.Kind.ARCHIVE);

        queue.resetForSessionBoundary();

        assertFalse(queue.confirmedArchived("c-1"));
        assertEquals(new ConversationPreferenceNetworkQueue.MuteState(false, null),
                queue.confirmedMute("c-1"));
        assertEquals(new ConversationPreferenceNetworkQueue.PinState(false, null),
                queue.confirmedPin("c-1"));
    }

    @Test
    public void flightErrorSettlesTicketAndUnblocksLane() {
        AtomicInteger calls = new AtomicInteger();
        ConversationPreferenceNetworkQueue errorQueue = new ConversationPreferenceNetworkQueue(
                call -> {
                    if (calls.incrementAndGet() == 1) {
                        return Single.error(new RuntimeException("unexpected boom"));
                    }
                    return Single.just(new Result.Success<>(null));
                },
                new ConversationPreferenceNetworkQueue.OutcomeHandler() {
                    @Override
                    public Single<Result<Void>> onArchiveNetworkComplete(
                            String conversationId, long version, boolean attempted, Result<Void> result) {
                        return resolveLane(conversationId, ConversationPreferenceLanes.Kind.ARCHIVE, version, result);
                    }

                    @Override
                    public Single<Result<Void>> onMuteNetworkComplete(
                            String conversationId, long version,
                            ConversationPreferenceNetworkQueue.MuteState attempted, Result<Void> result) {
                        return resolveLane(conversationId, ConversationPreferenceLanes.Kind.MUTE, version, result);
                    }

                    @Override
                    public Single<Result<Void>> onPinNetworkComplete(
                            String conversationId, long version,
                            ConversationPreferenceNetworkQueue.PinState attempted, Result<Void> result) {
                        return resolveLane(conversationId, ConversationPreferenceLanes.Kind.PIN, version, result);
                    }
                },
                lanes);
        ConversationPreferenceLanes.Ticket first =
                lanes.begin("c-err", ConversationPreferenceLanes.Kind.ARCHIVE);
        try {
            errorQueue.submitArchive("c-err", first, true, ImmediateVoidCall::new).blockingGet();
        } catch (RuntimeException expected) {
            // expected
        }
        assertFalse(lanes.preserveLocalOverServer("c-err", ConversationPreferenceLanes.Kind.ARCHIVE));

        // Subsequent request on the SAME queue must not be wedged behind networkBusy=true.
        ConversationPreferenceLanes.Ticket second =
                lanes.begin("c-err", ConversationPreferenceLanes.Kind.ARCHIVE);
        errorQueue.submitArchive("c-err", second, true, ImmediateVoidCall::new).ignoreElement().blockingAwait();
        assertEquals(2, calls.get());
        assertTrue(errorQueue.confirmedArchived("c-err"));
    }

    @Test
    public void staleFlightCompletingAfterSessionResetDoesNotMutateNewSessionState() {
        io.reactivex.rxjava3.subjects.SingleSubject<Result<Void>> oldFlight =
                io.reactivex.rxjava3.subjects.SingleSubject.create();
        ConversationPreferenceNetworkQueue genQueue = new ConversationPreferenceNetworkQueue(
                call -> oldFlight,
                outcomeHandler(),
                lanes);
        genQueue.seedArchiveIfUnknown("c-reset", false);
        ConversationPreferenceLanes.Ticket oldTicket =
                lanes.begin("c-reset", ConversationPreferenceLanes.Kind.ARCHIVE);
        var observer = genQueue.submitArchive("c-reset", oldTicket, true, ImmediateVoidCall::new)
                .test();

        genQueue.resetForSessionBoundary();
        genQueue.seedArchiveIfUnknown("c-reset", false);
        oldFlight.onSuccess(new Result.Success<>(null));

        observer.assertComplete();
        assertFalse(genQueue.confirmedArchived("c-reset"));
    }

    private static final class ImmediateVoidCall implements Call<Void> {
        private final boolean archived;

        public ImmediateVoidCall(boolean archived) {
            this.archived = archived;
        }

        @Override
        public Response<Void> execute() {
            return Response.success(204, null);
        }

        @Override
        public void enqueue(retrofit2.Callback<Void> callback) {
            callback.onResponse(this, execute());
        }

        @Override
        public boolean isExecuted() {
            return true;
        }

        @Override
        public void cancel() {
        }

        @Override
        public boolean isCanceled() {
            return false;
        }

        @Override
        public Call<Void> clone() {
            return this;
        }

        @Override
        public okhttp3.Request request() {
            return new okhttp3.Request.Builder().url("https://example.invalid/" + archived).build();
        }

        @Override
        public okio.Timeout timeout() {
            return okio.Timeout.NONE;
        }
    }

    private static final class HoldArchiveCall implements Call<Void> {
        private final List<String> order;
        private final boolean fails;
        private final java.util.concurrent.CountDownLatch release =
                new java.util.concurrent.CountDownLatch(1);
        private final java.util.concurrent.CountDownLatch reachedExecute =
                new java.util.concurrent.CountDownLatch(1);

        public HoldArchiveCall(List<String> order) {
            this(order, false);
        }

        public HoldArchiveCall(List<String> order, boolean fails) {
            this.order = order;
            this.fails = fails;
        }

        public void awaitExecuteReached() throws InterruptedException {
            assertTrue(reachedExecute.await(5, java.util.concurrent.TimeUnit.SECONDS));
        }

        public void completeSuccess() {
            release.countDown();
        }

        @Override
        public Response<Void> execute() throws java.io.IOException {
            reachedExecute.countDown();
            try {
                if (!release.await(30, java.util.concurrent.TimeUnit.SECONDS)) {
                    throw new java.io.IOException("timeout");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException(interrupted);
            }
            order.add("archive-http");
            if (fails) {
                return Response.error(500, okhttp3.ResponseBody.create(
                        okhttp3.MediaType.parse("text/plain"), "boom"));
            }
            return Response.success(204, null);
        }

        @Override
        public void enqueue(retrofit2.Callback<Void> callback) {
            try {
                callback.onResponse(this, execute());
            } catch (java.io.IOException failure) {
                callback.onFailure(this, failure);
            }
        }

        @Override
        public boolean isExecuted() {
            return false;
        }

        @Override
        public void cancel() {
            release.countDown();
        }

        @Override
        public boolean isCanceled() {
            return false;
        }

        @Override
        public Call<Void> clone() {
            return this;
        }

        @Override
        public okhttp3.Request request() {
            return new okhttp3.Request.Builder().url("https://example.invalid/hold").build();
        }

        @Override
        public okio.Timeout timeout() {
            return okio.Timeout.NONE;
        }
    }
}
