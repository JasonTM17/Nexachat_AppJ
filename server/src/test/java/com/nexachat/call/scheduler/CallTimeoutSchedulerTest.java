package com.nexachat.call.scheduler;

import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.Delayed;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import com.nexachat.call.event.CallRingingEvent;
import com.nexachat.call.model.CallState;
import com.nexachat.call.service.CallRegistry;
import com.nexachat.call.service.CallService;
public class CallTimeoutSchedulerTest {

    private static final Instant START = Instant.parse("2026-11-05T08:00:00Z");

    @Test
    public void accountEventsNeverWaitForAnotherConnectionOnTheCommitThread() {
        CallRegistry registry = new CallRegistry(new MutableClock(START), 45_000);
        CallService service = mock(CallService.class);
        RecordingScheduler executor = new RecordingScheduler();
        CallTimeoutScheduler scheduler = new CallTimeoutScheduler(service, registry, 45_000, executor);
        UUID caller = UUID.randomUUID();
        UUID peer = UUID.randomUUID();
        UUID callId = UUID.randomUUID();
        var suspended = new com.nexachat.admin.event.UserAccountSuspendedEvent(caller);
        scheduler.onAccountSuspended(suspended);
        assertThat(executor.tasks).isEmpty();
        registry.invite(callId, UUID.randomUUID(), caller, peer, START);
        scheduler.onAccountSuspended(suspended);
        scheduler.onAccountDeleted(new com.nexachat.user.event.UserAccountDeletedEvent(
                peer, List.of(), List.of(), List.of(), List.of()));
        org.mockito.Mockito.verifyNoInteractions(service);
        assertThat(executor.delays).containsExactly(0L, 0L);
        executor.tasks.forEach(Runnable::run);
        verify(service).disconnectIfCurrent(caller, callId);
        verify(service).disconnectIfCurrent(peer, callId);
    }

    @Test
    public void timerFiringBeforeTheRingDeadlineIsRearmedInsteadOfLeavingTheCallRinging() {
        MutableClock clock = new MutableClock(START);
        CallRegistry registry = new CallRegistry(clock, 45_000);
        CallService service = mock(CallService.class);
        RecordingScheduler executor = new RecordingScheduler();
        CallTimeoutScheduler scheduler = new CallTimeoutScheduler(service, registry, 45_000, executor);
        UUID callId = UUID.randomUUID();
        registry.invite(callId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), START);

        scheduler.onCallRinging(new CallRingingEvent(callId));
        assertThat(executor.tasks).hasSize(1);
        assertThat(executor.delays.get(0)).isEqualTo(45_000L);

        // The timer fires slightly before the registry clock reaches the deadline.
        clock.set(START.plusMillis(44_999));
        executor.tasks.remove(0).run();

        verify(service, times(1)).timeout(callId);
        assertThat(executor.tasks).as("re-armed while still ringing").hasSize(1);
    }

    @Test
    public void settledCallsAreNotRearmed() {
        MutableClock clock = new MutableClock(START);
        CallRegistry registry = new CallRegistry(clock, 45_000);
        CallService service = mock(CallService.class);
        RecordingScheduler executor = new RecordingScheduler();
        CallTimeoutScheduler scheduler = new CallTimeoutScheduler(service, registry, 45_000, executor);
        UUID conversation = UUID.randomUUID();
        UUID caller = UUID.randomUUID();
        UUID callId = UUID.randomUUID();
        registry.invite(callId, conversation, caller, UUID.randomUUID(), START);
        scheduler.onCallRinging(new CallRingingEvent(callId));

        registry.cancel(callId, conversation, caller, START.plusSeconds(1));
        executor.tasks.remove(0).run();

        assertThat(executor.tasks).isEmpty();
    }

    @Test
    public void persistenceFailureRetriesTimeoutWithoutEndingTheInMemoryCall() {
        MutableClock clock = new MutableClock(START);
        CallRegistry registry = new CallRegistry(clock, 45_000);
        CallService service = mock(CallService.class);
        RecordingScheduler executor = new RecordingScheduler();
        CallTimeoutScheduler scheduler = new CallTimeoutScheduler(service, registry, 45_000, executor);
        UUID callId = UUID.randomUUID();
        UUID caller = UUID.randomUUID();
        UUID callee = UUID.randomUUID();
        registry.invite(callId, UUID.randomUUID(), caller, callee, START);
        scheduler.onCallRinging(new CallRingingEvent(callId));
        doThrow(new IllegalStateException("database unavailable")).when(service).timeout(callId);

        clock.set(START.plusMillis(45_000));
        executor.tasks.remove(0).run();

        verify(service, times(1)).timeout(callId);
        assertThat(registry.find(callId).orElseThrow().state()).isEqualTo(CallState.RINGING);
        assertThat(executor.tasks).hasSize(1);
        assertThat(executor.delays.get(1)).isEqualTo(1_000L);
    }

    @Test
    public void persistenceRetriesBackOffAndStopAfterFiveFailures() {
        MutableClock clock = new MutableClock(START);
        CallRegistry registry = new CallRegistry(clock, 45_000);
        CallService service = mock(CallService.class);
        RecordingScheduler executor = new RecordingScheduler();
        CallTimeoutScheduler scheduler = new CallTimeoutScheduler(service, registry, 45_000, executor);
        UUID callId = UUID.randomUUID();
        UUID callerId = UUID.randomUUID();
        UUID calleeId = UUID.randomUUID();
        registry.invite(callId, UUID.randomUUID(), callerId, calleeId, START);
        scheduler.onCallRinging(new CallRingingEvent(callId));
        doThrow(new IllegalStateException("database unavailable")).when(service).timeout(callId);
        clock.set(START.plusMillis(45_000));

        executor.tasks.remove(0).run();
        for (int retry = 1; retry <= CallTimeoutScheduler.MAX_PERSISTENCE_RETRIES; retry++) {
            assertThat(executor.tasks).hasSize(1);
            assertThat(executor.delays.remove(executor.delays.size() - 1))
                    .isEqualTo(CallTimeoutScheduler.backoffMillis(retry));
            executor.tasks.remove(0).run();
        }

        verify(service, times(1 + CallTimeoutScheduler.MAX_PERSISTENCE_RETRIES)).timeout(callId);
        assertThat(executor.tasks).isEmpty();
        assertThat(registry.find(callId)).isEmpty();
        assertThat(registry.activeCallForUser(callerId)).isEmpty();
        assertThat(registry.activeCallForUser(calleeId)).isEmpty();
    }

    @Test
    public void staleDisconnectTaskDoesNotCancelReplacementGraceTimer() {
        MutableClock clock = new MutableClock(START);
        CallRegistry registry = new CallRegistry(clock, 45_000);
        CallService service = mock(CallService.class);
        RecordingScheduler executor = new RecordingScheduler();
        CallTimeoutScheduler scheduler = new CallTimeoutScheduler(service, registry, 45_000, executor);

        UUID userId = UUID.randomUUID();
        Runnable firstCleanup = mock(Runnable.class);
        Runnable secondCleanup = mock(Runnable.class);

        scheduler.checkDisconnectedUser(userId, firstCleanup);
        scheduler.checkDisconnectedUser(userId, secondCleanup);
        assertThat(executor.tasks).hasSize(2);

        // First scheduled runnable fires late after being superseded by secondCleanup.
        executor.tasks.get(0).run();
        org.mockito.Mockito.verify(firstCleanup, org.mockito.Mockito.never()).run();

        // Replacement runnable fires normally.
        executor.tasks.get(1).run();
        org.mockito.Mockito.verify(secondCleanup, org.mockito.Mockito.times(1)).run();
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        public MutableClock(Instant now) {
            this.now = now;
        }

        public void set(Instant value) {
            this.now = value;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static final class RecordingScheduler extends AbstractExecutorService
            implements ScheduledExecutorService {
        public final List<Runnable> tasks = new ArrayList<>();
        public final List<Long> delays = new ArrayList<>();

        @Override
        public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            tasks.add(command);
            delays.add(unit.toMillis(delay));
            return new NoopFuture();
        }

        @Override
        public <V> ScheduledFuture<V> schedule(Callable<V> callable, long delay, TimeUnit unit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ScheduledFuture<?> scheduleAtFixedRate(Runnable command, long initialDelay,
                                                      long period, TimeUnit unit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ScheduledFuture<?> scheduleWithFixedDelay(Runnable command, long initialDelay,
                                                         long delay, TimeUnit unit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void shutdown() {
        }

        @Override
        public List<Runnable> shutdownNow() {
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return false;
        }

        @Override
        public boolean isTerminated() {
            return false;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return true;
        }

        @Override
        public void execute(Runnable command) {
            throw new RejectedExecutionException();
        }
    }

    private static final class NoopFuture implements ScheduledFuture<Object> {
        @Override
        public long getDelay(TimeUnit unit) {
            return 0;
        }

        @Override
        public int compareTo(Delayed other) {
            return 0;
        }

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            return true;
        }

        @Override
        public boolean isCancelled() {
            return false;
        }

        @Override
        public boolean isDone() {
            return false;
        }

        @Override
        public Object get() {
            return null;
        }

        @Override
        public Object get(long timeout, TimeUnit unit) {
            return null;
        }
    }
}
