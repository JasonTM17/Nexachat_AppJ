package com.nexachat.feature.chat.live;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nexachat.core.network.ApiResult;
import io.reactivex.rxjava3.core.Single;
import java.io.IOException;
import java.time.Instant;
import org.junit.Before;
import org.junit.Test;

/**
 * The sender decides when a position may leave the device, so a rejected
 * duration, a throttled fix or an ended server session must never start, keep or
 * revive a sharing loop.
 */
public final class LiveLocationSenderTest {

    private static final String CONVERSATION = "conv-1";
    private static final String SESSION = "sess-1";
    private static final long START = 1_800_000_000_000L;

    private final LiveLocationRepository repository = mock(LiveLocationRepository.class);
    private long now = START;
    private LiveLocationSender sender;

    @Before
    public void setUp() {
        sender = new LiveLocationSender(repository, () -> now);
    }

    @Test
    public void disallowedDurationIsRejectedBeforeAnyCall() {
        sender.startSharing(CONVERSATION, 60L, 10.5, 106.25);

        assertEquals(LiveLocationSender.Phase.IDLE, sender.current().phase());
        assertEquals(LiveLocationSender.FAILURE_DURATION, sender.current().failure());
        verify(repository, never()).start(anyString(), anyLong(), anyDouble(), anyDouble());
    }

    @Test
    public void unusableCoordinateIsRejectedBeforeAnyCall() {
        sender.startSharing(CONVERSATION, 900L, 91.0, 106.25);

        assertEquals(LiveLocationSender.FAILURE_COORDINATE, sender.current().failure());
        verify(repository, never()).start(anyString(), anyLong(), anyDouble(), anyDouble());
    }

    @Test
    public void successfulStartSharesUntilTheServerExpiry() {
        stubStart(new ApiResult.Success<>(dto(instant(START + 900_000L), "ACTIVE")));

        sender.startSharing(CONVERSATION, 900L, 10.5, 106.25);

        LiveLocationSender.Share share = sender.current();
        assertTrue(share.isSharing());
        assertEquals(SESSION, share.sessionId());
        assertNull(share.failure());
        assertEquals(900L, share.remainingSeconds(START));
        assertEquals(899L, share.remainingSeconds(START + 1_000L));
    }

    @Test
    public void serverRefusalSurfacesItsOwnCode() {
        stubStart(new ApiResult.HttpError<>(400, "VALIDATION_FAILED"));

        sender.startSharing(CONVERSATION, 900L, 10.5, 106.25);

        assertEquals(LiveLocationSender.Phase.IDLE, sender.current().phase());
        assertEquals("VALIDATION_FAILED", sender.current().failure());
    }

    @Test
    public void transportFailureIsReportedAsNetwork() {
        stubStart(new ApiResult.NetworkError<>(new IOException("offline")));

        sender.startSharing(CONVERSATION, 900L, 10.5, 106.25);

        assertEquals(LiveLocationSender.FAILURE_NETWORK, sender.current().failure());
        assertFalse(sender.isSharing());
    }

    @Test
    public void aSessionThatIsAlreadyExpiredOnArrivalNeverShares() {
        stubStart(new ApiResult.Success<>(dto(instant(START - 1L), "ACTIVE")));

        sender.startSharing(CONVERSATION, 900L, 10.5, 106.25);

        assertEquals(LiveLocationSender.FAILURE_ENDED, sender.current().failure());
        assertFalse(sender.isSharing());
    }

    @Test
    public void sharingStartsOnceEvenWhenTappedTwice() {
        stubStart(new ApiResult.Success<>(dto(instant(START + 900_000L), "ACTIVE")));

        sender.startSharing(CONVERSATION, 900L, 10.5, 106.25);
        sender.startSharing(CONVERSATION, 3600L, 10.5, 106.25);

        verify(repository, times(1)).start(anyString(), anyLong(), anyDouble(), anyDouble());
        assertEquals(900L, sender.current().durationSeconds());
    }

    @Test
    public void fixesInsideTheServerMinimumIntervalAreDropped() {
        startSharing();
        stubUpdate(new ApiResult.Success<>(dto(instant(START + 900_000L), "ACTIVE")));

        sender.onFix(10.6, 106.3);
        now += LiveLocationRules.UPDATE_MIN_INTERVAL_MILLIS - 1L;
        sender.onFix(10.7, 106.4);

        verify(repository, never()).update(anyString(), anyString(), anyDouble(), anyDouble());
        assertTrue(sender.isSharing());
    }

    @Test
    public void aFixAfterTheIntervalPublishesAndMovesTheSession() {
        startSharing();
        stubUpdate(new ApiResult.Success<>(new LiveLocationDto(
                SESSION, "user-1", 10.6, 106.3, instant(START + 900_000L), "ACTIVE")));

        now += LiveLocationRules.UPDATE_MIN_INTERVAL_MILLIS;
        sender.onFix(10.6, 106.3);

        verify(repository).update(CONVERSATION, SESSION, 10.6, 106.3);
        assertEquals(10.6, sender.current().lat(), 0.000001);
        assertEquals(106.3, sender.current().lon(), 0.000001);
        assertEquals(now, sender.current().lastUpdateMillis());
    }

    @Test
    public void onlyOneUpdateIsInFlightAtATime() {
        startSharing();
        when(repository.update(anyString(), anyString(), anyDouble(), anyDouble()))
                .thenReturn(Single.never());

        now += LiveLocationRules.UPDATE_MIN_INTERVAL_MILLIS;
        sender.onFix(10.6, 106.3);
        now += LiveLocationRules.UPDATE_MIN_INTERVAL_MILLIS;
        sender.onFix(10.7, 106.4);

        verify(repository, times(1)).update(anyString(), anyString(), anyDouble(), anyDouble());
    }

    @Test
    public void aThrottledUpdateKeepsTheSessionAlive() {
        startSharing();
        stubUpdate(new ApiResult.HttpError<>(429, "RATE_LIMITED"));

        now += LiveLocationRules.UPDATE_MIN_INTERVAL_MILLIS;
        sender.onFix(10.6, 106.3);

        assertTrue(sender.isSharing());
        assertNull(sender.current().failure());
    }

    @Test
    public void aTerminalRefusalEndsSharing() {
        startSharing();
        stubUpdate(new ApiResult.HttpError<>(400, "VALIDATION_FAILED"));

        now += LiveLocationRules.UPDATE_MIN_INTERVAL_MILLIS;
        sender.onFix(10.6, 106.3);

        assertFalse(sender.isSharing());
        assertEquals(LiveLocationSender.Phase.IDLE, sender.current().phase());
    }

    @Test
    public void anUpdateFailureRetriesAtTheNextFix() {
        startSharing();
        stubUpdate(new ApiResult.NetworkError<>(new IOException("offline")));

        now += LiveLocationRules.UPDATE_MIN_INTERVAL_MILLIS;
        sender.onFix(10.6, 106.3);
        assertTrue(sender.isSharing());

        stubUpdate(new ApiResult.Success<>(dto(instant(START + 900_000L), "ACTIVE")));
        now += LiveLocationRules.UPDATE_MIN_INTERVAL_MILLIS;
        sender.onFix(10.8, 106.5);

        verify(repository, times(2)).update(anyString(), anyString(), anyDouble(), anyDouble());
        assertTrue(sender.isSharing());
    }

    @Test
    public void aTerminalFrameStatusFromTheServerEndsSharing() {
        startSharing();
        stubUpdate(new ApiResult.Success<>(dto(instant(START + 900_000L), "STOPPED")));

        now += LiveLocationRules.UPDATE_MIN_INTERVAL_MILLIS;
        sender.onFix(10.6, 106.3);

        assertFalse(sender.isSharing());
    }

    @Test
    public void theAbsoluteExpiryEndsSharingWithoutACall() {
        startSharing();

        now += 900_000L;
        sender.expireIfDue();

        assertFalse(sender.isSharing());
        verify(repository, never()).update(anyString(), anyString(), anyDouble(), anyDouble());
        verify(repository, never()).stop(anyString(), anyString());
    }

    @Test
    public void aFixAfterTheExpiryEndsSharingInsteadOfPublishing() {
        startSharing();

        now += 900_000L;
        sender.onFix(10.6, 106.3);

        assertFalse(sender.isSharing());
        verify(repository, never()).update(anyString(), anyString(), anyDouble(), anyDouble());
    }

    @Test
    public void stoppingTellsTheServerAndClearsTheSession() {
        startSharing();
        when(repository.stop(anyString(), anyString()))
                .thenReturn(Single.just(new ApiResult.Success<>(new LiveLocationStopDto())));

        sender.stopSharing();

        verify(repository).stop(eq(CONVERSATION), eq(SESSION));
        assertFalse(sender.isSharing());
        assertNull(sender.current().sessionId());
    }

    @Test
    public void stoppingAfterAFailedStopStillEndsSharingLocally() {
        startSharing();
        when(repository.stop(anyString(), anyString()))
                .thenReturn(Single.just(new ApiResult.NetworkError<>(new IOException("offline"))));

        sender.stopSharing();

        assertFalse(sender.isSharing());
    }

    @Test
    public void fixesAreIgnoredWhileIdle() {
        sender.onFix(10.6, 106.3);

        verify(repository, never()).update(anyString(), anyString(), anyDouble(), anyDouble());
        assertEquals(LiveLocationSender.Phase.IDLE, sender.current().phase());
    }

    @Test
    public void sharesEmitsTheIdleStartTransitionAndTheEnd() {
        java.util.List<LiveLocationSender.Share> emitted = new java.util.ArrayList<>();
        io.reactivex.rxjava3.disposables.Disposable subscription =
                sender.shares().subscribe(emitted::add);
        stubStart(new ApiResult.Success<>(dto(instant(START + 900_000L), "ACTIVE")));
        when(repository.stop(anyString(), anyString()))
                .thenReturn(Single.just(new ApiResult.Success<>(new LiveLocationStopDto())));

        sender.startSharing(CONVERSATION, 900L, 10.5, 106.25);
        sender.stopSharing();
        subscription.dispose();

        assertEquals(5, emitted.size());
        assertEquals(LiveLocationSender.Phase.IDLE, emitted.get(0).phase());
        assertEquals(LiveLocationSender.Phase.STARTING, emitted.get(1).phase());
        assertEquals(LiveLocationSender.Phase.SHARING, emitted.get(2).phase());
        assertEquals(LiveLocationSender.Phase.STOPPING, emitted.get(3).phase());
        assertEquals(LiveLocationSender.Phase.IDLE, emitted.get(4).phase());
        assertFalse(sender.isSharing());
    }

    @Test
    public void resetForSessionBoundaryDropsInFlightWorkAndReturnsToIdle() {
        java.util.List<LiveLocationSender.Share> emitted = new java.util.ArrayList<>();
        io.reactivex.rxjava3.disposables.Disposable subscription =
                sender.shares().subscribe(emitted::add);
        // A start call that never completes keeps the sender in flight.
        when(repository.start(anyString(), anyLong(), anyDouble(), anyDouble()))
                .thenReturn(Single.never());
        sender.startSharing(CONVERSATION, 900L, 10.5, 106.25);
        assertTrue(sender.current().isInFlight());

        sender.resetForSessionBoundary();

        assertFalse(sender.isSharing());
        assertFalse(sender.current().isInFlight());
        assertEquals(LiveLocationSender.Phase.IDLE, sender.current().phase());
        assertEquals(LiveLocationSender.Share.idle(), sender.current());
        assertEquals(LiveLocationSender.Phase.IDLE, emitted.get(emitted.size() - 1).phase());
        // A fix after the reset must not publish anything for the old account.
        int emissions = emitted.size();
        sender.onFix(10.6, 106.3);
        assertEquals(emissions, emitted.size());
        verify(repository, never()).update(anyString(), anyString(), anyDouble(), anyDouble());
        subscription.dispose();
    }

    @Test
    public void staleStartCompletingAfterStopOrResetCancelsServerSessionAndStaysIdle() {
        io.reactivex.rxjava3.subjects.SingleSubject<ApiResult<LiveLocationDto>> pendingStart =
                io.reactivex.rxjava3.subjects.SingleSubject.create();
        when(repository.start(anyString(), anyLong(), anyDouble(), anyDouble()))
                .thenReturn(pendingStart);
        org.mockito.Mockito.lenient().when(repository.stop(CONVERSATION, SESSION))
                .thenReturn(Single.just(new ApiResult.Success<>(new LiveLocationStopDto())));

        sender.startSharing(CONVERSATION, 900L, 10.5, 106.25);
        sender.stopSharing();
        assertEquals(LiveLocationSender.Phase.IDLE, sender.current().phase());

        pendingStart.onSuccess(new ApiResult.Success<>(dto(instant(START + 900_000L), "ACTIVE")));
        assertEquals(LiveLocationSender.Phase.IDLE, sender.current().phase());
        assertFalse(sender.isSharing());
    }

    private void startSharing() {
        stubStart(new ApiResult.Success<>(dto(instant(START + 900_000L), "ACTIVE")));
        sender.startSharing(CONVERSATION, 900L, 10.5, 106.25);
        assertTrue(sender.isSharing());
    }

    private void stubStart(ApiResult<LiveLocationDto> result) {
        when(repository.start(anyString(), anyLong(), anyDouble(), anyDouble()))
                .thenReturn(Single.just(result));
    }

    private void stubUpdate(ApiResult<LiveLocationDto> result) {
        when(repository.update(anyString(), anyString(), anyDouble(), anyDouble()))
                .thenReturn(Single.just(result));
    }

    private static LiveLocationDto dto(String expiresAt, String status) {
        return new LiveLocationDto(SESSION, "user-1", 10.5, 106.25, expiresAt, status);
    }

    private static String instant(long epochMillis) {
        return Instant.ofEpochMilli(epochMillis).toString();
    }
}
