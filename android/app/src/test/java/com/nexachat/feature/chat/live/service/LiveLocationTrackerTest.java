package com.nexachat.feature.chat.live.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.core.network.stomp.dto.LiveLocationFrameDto;
import java.time.Instant;
import java.util.List;
import org.junit.Test;
/**
 * The tracker is the only client-side view of who is sharing right now, so it
 * must never keep a marker for a session the server has ended or expired.
 */
public final class LiveLocationTrackerTest {

    private static final long NOW = 1_800_000_000_000L;
    private static final String CONVERSATION = "conv-1";
    private static final String SESSION = "sess-1";
    private static final String USER = "user-1";

    private final LiveLocationTracker tracker = new LiveLocationTracker();

    @Test
    public void activeFrameIsVisibleForItsConversationOnly() {
        tracker.onFrame(CONVERSATION, frame(SESSION, USER, 10.5, 106.25, inFuture(60_000L), "ACTIVE"), NOW);

        List<LiveLocationTracker.LiveSession> sessions = tracker.current(CONVERSATION);
        assertEquals(1, sessions.size());
        LiveLocationTracker.LiveSession session = sessions.get(0);
        assertEquals(SESSION, session.sessionId());
        assertEquals(USER, session.userId());
        assertEquals(10.5, session.lat(), 0.000001);
        assertEquals(106.25, session.lon(), 0.000001);
        assertEquals(60L, session.remainingSeconds(NOW));
        assertTrue(tracker.isSharing(CONVERSATION, USER));
        assertFalse(tracker.isSharing(CONVERSATION, "someone-else"));
        assertTrue(tracker.current("conv-2").isEmpty());
    }

    @Test
    public void clearAllDropsEveryConversationMarkerAcrossAnAccountSwitch() {
        tracker.onFrame(CONVERSATION, frame(SESSION, USER, 10.5, 106.25, inFuture(60_000L), "ACTIVE"), NOW);
        tracker.onFrame("conv-2", frame("sess-2", "user-2", 1.0, 2.0, inFuture(60_000L), "ACTIVE"), NOW);
        java.util.List<List<LiveLocationTracker.LiveSession>> observed = new java.util.ArrayList<>();
        io.reactivex.rxjava3.disposables.Disposable subscription =
                tracker.observe(CONVERSATION).subscribe(observed::add);
        assertTrue(tracker.isSharing(CONVERSATION, USER));
        assertTrue(tracker.isSharing("conv-2", "user-2"));

        tracker.clearAll();

        assertTrue(tracker.current(CONVERSATION).isEmpty());
        assertTrue(tracker.current("conv-2").isEmpty());
        assertFalse(tracker.isSharing(CONVERSATION, USER));
        assertFalse(tracker.isSharing("conv-2", "user-2"));
        assertTrue(observed.get(observed.size() - 1).isEmpty());
        subscription.dispose();
    }

    @Test
    public void stoppedFrameRemovesTheMarker() {
        tracker.onFrame(CONVERSATION, frame(SESSION, USER, 10.5, 106.25, inFuture(60_000L), "ACTIVE"), NOW);
        tracker.onFrame(CONVERSATION, frame(SESSION, USER, 10.6, 106.3, inFuture(30_000L), "STOPPED"), NOW);

        assertTrue(tracker.current(CONVERSATION).isEmpty());
        assertFalse(tracker.isSharing(CONVERSATION, USER));
    }

    @Test
    public void expiredAndMalformedFramesNeverCreateAMarker() {
        tracker.onFrame(CONVERSATION, frame(SESSION, USER, 10.5, 106.25, instant(NOW - 1L), "ACTIVE"), NOW);
        tracker.onFrame(CONVERSATION, frame("sess-2", USER, 10.5, 106.25, "not-a-timestamp", "ACTIVE"), NOW);
        tracker.onFrame(CONVERSATION, frame("sess-3", USER, 10.5, 106.25, null, "ACTIVE"), NOW);

        assertTrue(tracker.current(CONVERSATION).isEmpty());
    }

    @Test
    public void framesWithoutASessionOrSharerAreIgnored() {
        tracker.onFrame(CONVERSATION, frame(null, USER, 10.5, 106.25, inFuture(60_000L), "ACTIVE"), NOW);
        tracker.onFrame(CONVERSATION, frame(SESSION, " ", 10.5, 106.25, inFuture(60_000L), "ACTIVE"), NOW);
        tracker.onFrame(null, frame(SESSION, USER, 10.5, 106.25, inFuture(60_000L), "ACTIVE"), NOW);
        tracker.onFrame(CONVERSATION, null, NOW);

        assertTrue(tracker.current(CONVERSATION).isEmpty());
    }

    @Test
    public void laterFrameOfTheSameSessionReplacesThePosition() {
        tracker.onFrame(CONVERSATION, frame(SESSION, USER, 10.5, 106.25, inFuture(60_000L), "ACTIVE"), NOW);
        tracker.onFrame(CONVERSATION, frame(SESSION, USER, 10.9, 106.9, inFuture(45_000L), "ACTIVE"), NOW);

        List<LiveLocationTracker.LiveSession> sessions = tracker.current(CONVERSATION);
        assertEquals(1, sessions.size());
        assertEquals(10.9, sessions.get(0).lat(), 0.000001);
        assertEquals(106.9, sessions.get(0).lon(), 0.000001);
    }

    @Test
    public void markersAreOrderedBySharerAndClearedPerConversation() {
        tracker.onFrame(CONVERSATION, frame("sess-b", "user-b", 1.0, 1.0, inFuture(60_000L), "ACTIVE"), NOW);
        tracker.onFrame(CONVERSATION, frame("sess-a", "user-a", 2.0, 2.0, inFuture(60_000L), "ACTIVE"), NOW);
        tracker.onFrame("conv-2", frame("sess-c", "user-c", 3.0, 3.0, inFuture(60_000L), "ACTIVE"), NOW);

        List<LiveLocationTracker.LiveSession> sessions = tracker.current(CONVERSATION);
        assertEquals(2, sessions.size());
        assertEquals("user-a", sessions.get(0).userId());
        assertEquals("user-b", sessions.get(1).userId());

        tracker.clear(CONVERSATION);

        assertTrue(tracker.current(CONVERSATION).isEmpty());
        assertEquals(1, tracker.current("conv-2").size());
    }

    @Test
    public void observeEmitsTheCurrentStateAndEveryChange() {
        List<List<LiveLocationTracker.LiveSession>> emitted = new java.util.ArrayList<>();
        io.reactivex.rxjava3.disposables.Disposable subscription = tracker.observe(CONVERSATION)
                .subscribe(emitted::add);

        tracker.onFrame(CONVERSATION, frame(SESSION, USER, 10.5, 106.25, inFuture(60_000L), "ACTIVE"), NOW);
        tracker.onFrame(CONVERSATION, frame(SESSION, USER, 10.5, 106.25, inFuture(30_000L), "STOPPED"), NOW);
        subscription.dispose();

        assertEquals(3, emitted.size());
        assertTrue(emitted.get(0).isEmpty());
        assertEquals(1, emitted.get(1).size());
        assertTrue(emitted.get(2).isEmpty());
    }

    private static LiveLocationFrameDto frame(
            String sessionId, String userId, double lat, double lon, String expiresAt, String status) {
        return new LiveLocationFrameDto(sessionId, userId, lat, lon, expiresAt, status);
    }

    private static String inFuture(long millisFromNow) {
        return instant(NOW + millisFromNow);
    }

    private static String instant(long epochMillis) {
        return Instant.ofEpochMilli(epochMillis).toString();
    }
}
