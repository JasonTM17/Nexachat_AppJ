package com.nexachat.feature.groupcall.service;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.notification.policy.ForegroundConversationTracker;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import com.nexachat.feature.groupcall.model.GroupCallAlertLedger;
import com.nexachat.feature.groupcall.model.GroupCallEvents;
public final class GroupCallAlertControllerTest {

    @Test
    public void suppressesForegroundChatRoomAndBusyDirectCallAndDismissesOnEnd() {
        GroupCallEvents store = new GroupCallEvents();
        ForegroundConversationTracker tracker = mock(ForegroundConversationTracker.class);
        GroupCallAlertLedger ledger = new GroupCallAlertLedger(() -> 1_000L);
        AtomicBoolean directBusy = new AtomicBoolean(false);
        List<String> shown = new ArrayList<>();
        List<String> dismissed = new ArrayList<>();

        GroupCallAlertController controller = new GroupCallAlertController(
                store, tracker, ledger, epoch -> epoch == 1L, directBusy::get,
                new GroupCallAlertController.Presenter() {
                    @Override
                    public void showAlert(GroupCallEvents.IncomingGroupCall alert) {
                        shown.add(alert.conversationId());
                    }

                    @Override
                    public void dismissAlert(String conversationId) {
                        dismissed.add(conversationId);
                    }
                },
                Schedulers.trampoline());
        controller.start();

        var g1Alert = new GroupCallEvents.IncomingGroupCall(
                "g1", "Team", "alice", "Alice", true, 1, 1_000L, 1L);

        // Suppressed when viewing g1
        when(tracker.isForegroundConversation("g1")).thenReturn(true);
        store.emitIncoming(g1Alert);
        assertEquals(0, shown.size());

        // Suppressed when direct call busy
        when(tracker.isForegroundConversation("g1")).thenReturn(false);
        directBusy.set(true);
        store.emitIncoming(g1Alert);
        assertEquals(0, shown.size());

        // Suppressed when already in room
        directBusy.set(false);
        store.enterRoom("g2");
        store.emitIncoming(g1Alert);
        assertEquals(0, shown.size());

        // Shown once when eligible
        store.leaveRoom("g2");
        store.updateCall("g1", true, 1, true);
        store.emitIncoming(g1Alert);
        assertEquals(List.of("g1"), shown);

        // Duplicate suppressed by ledger
        store.emitIncoming(g1Alert);
        assertEquals(List.of("g1"), shown);

        // Auto-dismisses when call ends
        store.updateCall("g1", false, 0, false);
        assertEquals(List.of("g1"), dismissed);

        controller.stop();
    }
}
