package com.nexachat.data.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.observers.TestObserver;
import io.reactivex.rxjava3.subjects.CompletableSubject;
import io.reactivex.rxjava3.subjects.SingleSubject;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
public final class SessionOperationTrackerTest {
    @Test
    public void releasingAnOperationDuringLogoutCannotAuthorizeItsWaitingContinuation() {
        SessionOperationTracker tracker = new SessionOperationTracker();
        long original = tracker.currentGeneration();
        AtomicInteger accepted = new AtomicInteger();
        tracker.track(Completable.never().doFinally(() -> {
            if (tracker.isCurrent(original)) accepted.incrementAndGet();
        })).test().assertNotComplete();

        assertTrue(tracker.isCurrent(original));
        long next = tracker.invalidate();
        assertEquals(0, accepted.get());
        assertFalse(tracker.isCurrent(next));
        assertTrue(tracker.activate(next));
        assertFalse(tracker.isCurrent(original));
        assertTrue(tracker.isCurrent(next));
    }

    @Test
    public void delayedAccountAResponseCannotWriteAfterAccountBCanStart() {
        SessionOperationTracker tracker = new SessionOperationTracker();
        SingleSubject<String> delayedResponse = SingleSubject.create();
        AtomicInteger persistedAccountA = new AtomicInteger();
        AtomicInteger persistedAccountB = new AtomicInteger();

        tracker.track(delayedResponse.flatMapCompletable(ignored ->
                Completable.fromAction(persistedAccountA::incrementAndGet)))
                .test().assertNotComplete();

        long generation = tracker.invalidate();
        tracker.activate(generation);
        tracker.track(Completable.fromAction(persistedAccountB::incrementAndGet))
                .test().assertComplete();
        delayedResponse.onSuccess("account-a-response");

        assertEquals(0, persistedAccountA.get());
        assertEquals(1, persistedAccountB.get());
    }

    @Test
    public void invalidateTerminatesInFlightSingleAndCompletableDownstreamImmediately() {
        SessionOperationTracker tracker = new SessionOperationTracker();
        SingleSubject<String> pendingSingle = SingleSubject.create();
        CompletableSubject pendingCompletable = CompletableSubject.create();

        TestObserver<String> singleObserver = tracker.track(pendingSingle).test();
        TestObserver<Void> completableObserver = tracker.track(pendingCompletable).test();

        singleObserver.assertNotComplete();
        completableObserver.assertNotComplete();

        tracker.invalidate();

        singleObserver.assertError(CancellationException.class);
        completableObserver.assertComplete();
    }

    @Test
    public void invalidateReportsCancellableCompletableAsAnError() {
        SessionOperationTracker tracker = new SessionOperationTracker();
        CompletableSubject pendingCompletable = CompletableSubject.create();

        TestObserver<Void> observer = tracker.trackCancellable(pendingCompletable).test();
        observer.assertNotComplete();

        tracker.invalidate();

        observer.assertError(CancellationException.class);
    }

    @Test
    public void inactiveSessionRejectsCancellableCompletableWithAnError() {
        SessionOperationTracker tracker = new SessionOperationTracker();
        tracker.invalidate();

        tracker.trackCancellable(Completable.complete()).test()
                .assertError(CancellationException.class);
    }
}
