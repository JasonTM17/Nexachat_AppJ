package com.nexachat.notification;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import com.nexachat.core.network.api.PresenceApi;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import com.nexachat.notification.policy.ForegroundConversationTracker;
/** Server-focus reporting behavior of the {@link ForegroundConversationTracker}. */
public final class ForegroundConversationTrackerReportTest {

    private static final class RecordingApi implements PresenceApi {
        public final List<String> reported = new CopyOnWriteArrayList<>();
        public int cleared;

        @Override
        public retrofit2.Call<Void> report(ActiveConversationRequest body) {
            reported.add(body.getConversationId());
            return noopCall();
        }

        @Override
        public retrofit2.Call<Void> clear() {
            cleared++;
            return noopCall();
        }
    }

    /** Runs scheduled refreshes inline so the test observes them deterministically. */
    private static final class ImmediateScheduler
            extends AbstractExecutorService implements ScheduledExecutorService {
        public final List<Runnable> periodic = new CopyOnWriteArrayList<>();

        @Override
        public ScheduledFuture<?> scheduleAtFixedRate(
                Runnable command, long initialDelay, long period, TimeUnit unit) {
            throw new AssertionError("Fixed-rate refreshes can replay missed ticks after process suspension");
        }

        final List<ScheduledFuture<?>> scheduledFutures = new CopyOnWriteArrayList<>();

        @Override
        public ScheduledFuture<?> scheduleWithFixedDelay(
                Runnable command, long initialDelay, long delay, TimeUnit unit) {
            assertEquals(ForegroundConversationTracker.REFRESH_INTERVAL_MS, unit.toMillis(initialDelay));
            assertEquals(ForegroundConversationTracker.REFRESH_INTERVAL_MS, unit.toMillis(delay));
            periodic.add(command);
            ScheduledFuture<?> future = mock(ScheduledFuture.class);
            scheduledFutures.add(future);
            return future;
        }

        @Override
        public <V> ScheduledFuture<V> schedule(Callable<V> callable, long delay, TimeUnit unit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            command.run();
            return mock(ScheduledFuture.class);
        }

        @Override
        public void execute(Runnable command) {
            command.run();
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

        public void tick() {
            for (Runnable command : periodic) {
                command.run();
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static retrofit2.Call<Void> noopCall() {
        retrofit2.Call<Void> call = mock(retrofit2.Call.class);
        lenient().doNothing().when(call).enqueue(any());
        return call;
    }

    @Test
    public void resumeReportsFocusAndRefreshKeepsItFresh() {
        RecordingApi api = new RecordingApi();
        ImmediateScheduler scheduler = new ImmediateScheduler();
        ForegroundConversationTracker tracker = new ForegroundConversationTracker(api, scheduler);

        tracker.onConversationResumed("conv-1");

        assertTrue(tracker.isForegroundConversation("conv-1"));
        // The immediate refresh fires once on schedule creation.
        assertEquals(List.of("conv-1"), api.reported);

        scheduler.tick();
        assertEquals(List.of("conv-1", "conv-1"), api.reported);
        assertEquals(0, api.cleared);
    }

    @Test
    public void pausingTheTrackedConversationClearsServerFocus() {
        RecordingApi api = new RecordingApi();
        ForegroundConversationTracker tracker =
                new ForegroundConversationTracker(api, new ImmediateScheduler());

        tracker.onConversationResumed("conv-1");
        tracker.onConversationPaused("conv-1");

        assertFalse(tracker.isForegroundConversation("conv-1"));
        assertEquals(1, api.cleared);
    }

    @Test
    public void staleFragmentPauseNeverClearsANewerConversationFocus() {
        RecordingApi api = new RecordingApi();
        ImmediateScheduler scheduler = new ImmediateScheduler();
        ForegroundConversationTracker tracker = new ForegroundConversationTracker(api, scheduler);

        tracker.onConversationResumed("conv-1");
        tracker.onConversationResumed("conv-2");
        // The stale conv-1 fragment pauses: the server focus must stay on conv-2.
        tracker.onConversationPaused("conv-1");

        assertTrue(tracker.isForegroundConversation("conv-2"));
        assertEquals(0, api.cleared);
        verify(scheduler.scheduledFutures.get(1), never()).cancel(false);
        tracker.onConversationPaused("conv-2");
        assertEquals(1, api.cleared);
        verify(scheduler.scheduledFutures.get(1)).cancel(false);
    }

    @Test
    public void blankConversationIdNeverReports() {
        RecordingApi api = new RecordingApi();
        ForegroundConversationTracker tracker =
                new ForegroundConversationTracker(api, new ImmediateScheduler());

        tracker.onConversationResumed("  ");

        assertFalse(tracker.isForegroundConversation("  "));
        assertTrue(api.reported.isEmpty());
        assertEquals(0, api.cleared);
    }
}
