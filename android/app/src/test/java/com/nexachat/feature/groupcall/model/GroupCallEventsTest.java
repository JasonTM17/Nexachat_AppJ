package com.nexachat.feature.groupcall.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import com.nexachat.core.network.dto.ConversationInboxDto;
import com.nexachat.core.network.stomp.ChatEvent;
import java.util.List;
import org.junit.Test;
import com.nexachat.feature.groupcall.dto.GroupCallActiveDto;
public final class GroupCallEventsTest {

    @Test
    public void inboxSnapshotTracksActiveGroupCallsAndClearsOnFirstPageRefresh() {
        GroupCallEvents store = new GroupCallEvents();
        ConversationInboxDto activeGroup = new ConversationInboxDto("g1", "GROUP", "Team", List.of());
        activeGroup.setActiveGroupCall(2, true);
        ConversationInboxDto dm = new ConversationInboxDto("dm1", "DIRECT", null, List.of());
        dm.setActiveGroupCall(3, true);

        store.applyInboxSnapshot(List.of(activeGroup, dm), true);
        GroupCallActiveDto dto = store.get("g1");
        assertNotNull(dto);
        assertTrue(dto.isActive());
        assertEquals(2, dto.getParticipants());
        assertTrue(dto.isVideo());
        assertNull("DIRECT conversations never track group calls", store.get("dm1"));

        store.applyInboxSnapshot(List.of(), true);
        assertNull(store.get("g1"));
    }

    @Test
    public void realtimeEventsUpdateStoreAndEmitIncomingOnlyOnStarted() {
        GroupCallEvents store = new GroupCallEvents();
        var alerts = store.observeIncomingAlerts().test();

        store.onRealtimeEvent(new ChatEvent.GroupCallUpdated(
                "g1", true, 1, true, true, false, "alice", "Alice", "Team", 1234L, null));
        assertEquals(1, store.get("g1").getParticipants());
        assertTrue(store.get("g1").isVideo());
        alerts.assertValueCount(1);

        store.onRealtimeEvent(new ChatEvent.GroupCallUpdated(
                "g1", true, 2, true, false, false, "bob", "Bob", "Team", 0L, null));
        assertEquals(2, store.get("g1").getParticipants());
        alerts.assertValueCount(1);

        store.onRealtimeEvent(new ChatEvent.GroupCallUpdated(
                "g1", false, 0, false, false, true, "bob", "Bob", "Team", 0L, null));
        assertNull(store.get("g1"));
        alerts.assertValueCount(1);
    }

    @Test
    public void roomTrackingSwitchesCleanly() {
        GroupCallEvents store = new GroupCallEvents();
        assertFalse(store.isInRoom());
        store.enterRoom("g1");
        assertTrue(store.isInRoom("g1"));
        assertFalse(store.isInRoom("g2"));
        store.leaveRoom("g2");
        assertTrue("leaving another room must not clear active room", store.isInRoom("g1"));
        store.leaveRoom("g1");
        assertFalse(store.isInRoom());
    }
}
