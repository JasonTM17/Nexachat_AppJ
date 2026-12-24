package com.nexachat.feature.group;

import static org.junit.Assert.assertEquals;
import com.nexachat.feature.scheduled.model.ScheduledMessage;
import com.nexachat.feature.scheduled.model.ScheduledMessageStatus;
import java.time.Instant;
import java.util.List;
import org.junit.Test;
import com.nexachat.feature.group.service.GroupInfoActions;
/** Audit B-09: the group-info scheduled badge must count only PENDING rows. */
public final class GroupInfoScheduledCountTest {

    @Test
    public void countsOnlyPendingRows() {
        List<ScheduledMessage> messages = List.of(
                message("p1", ScheduledMessageStatus.PENDING),
                message("s1", ScheduledMessageStatus.SENT),
                message("f1", ScheduledMessageStatus.FAILED),
                message("c1", ScheduledMessageStatus.CANCELED),
                message("p2", ScheduledMessageStatus.PENDING));

        assertEquals(2, GroupInfoActions.pendingScheduledCount(messages));
    }

    @Test
    public void emptyOrNullListIsZero() {
        assertEquals(0, GroupInfoActions.pendingScheduledCount(List.of()));
        assertEquals(0, GroupInfoActions.pendingScheduledCount(null));
    }

    @Test
    public void terminalRowsOnlyIsZero() {
        assertEquals(0, GroupInfoActions.pendingScheduledCount(List.of(
                message("s1", ScheduledMessageStatus.SENT),
                message("f1", ScheduledMessageStatus.FAILED))));
    }

    private static ScheduledMessage message(String id, ScheduledMessageStatus status) {
        return new ScheduledMessage(
                id, "conversation-1", "client-" + id, "body",
                Instant.parse("2026-12-18T01:00:00Z"), status, null, null, null, null);
    }
}
