package com.nexachat.notification.policy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import com.nexachat.core.network.stomp.ChatEvent;
import io.reactivex.rxjava3.processors.PublishProcessor;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
public final class SocialActivityAlertControllerTest {

    private final PublishProcessor<ChatEvent.ActivityCreated> source =
            PublishProcessor.create();
    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private final AtomicLong epoch = new AtomicLong(7L);
    private final AtomicLong allowedEpoch = new AtomicLong(7L);
    private final AtomicBoolean sessionCurrent = new AtomicBoolean(true);
    private final RecordingPresenter presenter = new RecordingPresenter();
    private final SocialActivityAlertLedger ledger =
            new SocialActivityAlertLedger(clock::get);
    private final SocialActivityAlertController controller = new SocialActivityAlertController(
            source,
            epoch::get,
            value -> sessionCurrent.get() && value == allowedEpoch.get(),
            ledger,
            presenter,
            Schedulers.trampoline());

    @Test
    public void friendRequestAndAcceptedEventsShowAlertWithCurrentEpoch() {
        controller.start();

        source.onNext(activity("act-1", "FRIEND_REQUEST", "u-1", "Lan"));
        source.onNext(activity("act-2", "FRIEND_ACCEPTED", "u-2", "Minh"));

        assertEquals(List.of("act-1@7", "act-2@7"), presenter.shown);
    }

    @Test
    public void sameActivityIdIsPresentedOnlyOnce() {
        controller.start();

        source.onNext(activity("act-1", "FRIEND_REQUEST", "u-1", "Lan"));
        source.onNext(activity("act-1", "FRIEND_REQUEST", "u-1", "Lan"));

        assertEquals(List.of("act-1@7"), presenter.shown);
    }

    @Test
    public void systemNotificationClaimSuppressesInAppAlert() {
        assertTrue(ledger.tryClaim("act-1", 7L, SocialActivityAlertLedger.Surface.SYSTEM));
        controller.start();

        source.onNext(activity("act-1", "FRIEND_REQUEST", "u-1", "Lan"));

        assertTrue(presenter.shown.isEmpty());
    }

    @Test
    public void nonFriendKindsAreIgnored() {
        controller.start();

        source.onNext(activity("act-1", "POST_REACTION", "u-1", "Lan"));
        source.onNext(activity("act-2", "USER_FOLLOWED", "u-1", "Lan"));

        assertTrue(presenter.shown.isEmpty());
    }

    @Test
    public void staleOrMismatchedSessionEpochIsIgnored() {
        controller.start();

        sessionCurrent.set(false);
        source.onNext(activity("act-1", "FRIEND_REQUEST", "u-1", "Lan"));

        epoch.set(8L);
        sessionCurrent.set(true);
        source.onNext(activity("act-2", "FRIEND_REQUEST", "u-1", "Lan"));

        epoch.set(-1L);
        source.onNext(activity("act-3", "FRIEND_REQUEST", "u-1", "Lan"));

        assertTrue(presenter.shown.isEmpty());
    }

    @Test
    public void stoppedControllerDropsEventsAndRestartResumes() {
        controller.start();
        controller.stop();
        source.onNext(activity("act-1", "FRIEND_REQUEST", "u-1", "Lan"));
        assertTrue(presenter.shown.isEmpty());

        controller.start();
        source.onNext(activity("act-2", "FRIEND_REQUEST", "u-1", "Lan"));
        assertEquals(List.of("act-2@7"), presenter.shown);
    }

    @Test
    public void dismissDelegatesToPresenter() {
        controller.dismiss();
        assertEquals(1, presenter.dismissed);
    }

    private static ChatEvent.ActivityCreated activity(
            String id, String kind, String actorId, String actorName) {
        return new ChatEvent.ActivityCreated(
                id, kind, actorId, actorName, null, "u-1",
                "2026-12-19T03:00:00Z", "2026-12-19T03:00:01Z");
    }

    private static final class RecordingPresenter implements SocialActivityAlertController.Presenter {
        public final List<String> shown = new ArrayList<>();
        public int dismissed;

        @Override
        public void showAlert(ChatEvent.ActivityCreated activity, long sessionEpoch) {
            shown.add(activity.id() + "@" + sessionEpoch);
        }

        @Override
        public void dismissAlert() {
            dismissed++;
        }
    }
}
