package com.nexachat.feature.activity.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import java.util.List;
import org.junit.Test;
public final class ActivityNotificationTargetTest {

    private static ActivityRow row(
            String id, String kind, String actorId, String targetId) {
        return new ActivityRow(id, kind, actorId, "An", null, targetId, null, null, false, null);
    }

    @Test
    public void matchesByNotificationId() {
        ActivityRow match = row("notification-1", "POST_REACTION", "actor-1", "post-1");
        ActivityNotificationTarget target = new ActivityNotificationTarget(
                "notification-1", null, null, null, null, 7L);

        assertEquals(match, ActivityNotificationTarget.match(target, List.of(match)));
    }

    @Test
    public void matchesByKindTargetAndActorWhenNotificationIdIsAbsent() {
        ActivityRow match = row("activity-1", "POST_COMMENT", "actor-1", "post-1");
        ActivityRow other = row("activity-2", "POST_COMMENT", "actor-2", "post-1");
        ActivityNotificationTarget target = new ActivityNotificationTarget(
                null, "POST_COMMENT", "post-1", "actor-1", "An", 7L);

        assertEquals(match, ActivityNotificationTarget.match(target, List.of(other, match)));
    }

    @Test
    public void doesNotOpenUnrelatedRowWhenOnlyKindMatches() {
        ActivityRow row = row("activity-1", "POST_COMMENT", "actor-1", "post-1");
        ActivityNotificationTarget target = new ActivityNotificationTarget(
                "missing-notification", "POST_COMMENT", null, null, null, 7L);
        ActivityNotificationTarget actorOnlyWrong = new ActivityNotificationTarget(
                null, "POST_COMMENT", null, "other-actor", null, 7L);

        assertNull(ActivityNotificationTarget.match(target, List.of(row)));
        assertNull(ActivityNotificationTarget.match(actorOnlyWrong, List.of(row)));
        assertFalse(ActivityNotificationTarget.matches(target, row));
    }

    @Test
    public void doesNotMatchWrongTargetOrActor() {
        ActivityRow row = row("activity-1", "POST_COMMENT", "actor-1", "post-1");

        assertNull(ActivityNotificationTarget.match(new ActivityNotificationTarget(
                null, "POST_COMMENT", "post-2", "actor-1", null, 7L), List.of(row)));
        assertNull(ActivityNotificationTarget.match(new ActivityNotificationTarget(
                null, "POST_COMMENT", "post-1", "actor-2", null, 7L), List.of(row)));
        assertNull(ActivityNotificationTarget.match(new ActivityNotificationTarget(
                null, "POST_REACTION", "post-1", "actor-1", null, 7L), List.of(row)));
    }

    @Test
    public void emptyListYieldsNoTarget() {
        ActivityNotificationTarget target = new ActivityNotificationTarget(
                "notification-1", "FRIEND_REQUEST", null, null, "An", 7L);

        assertNull(ActivityNotificationTarget.match(target, List.of()));
        assertTrue(ActivityNotificationTarget.matches(
                target, row("notification-1", "FRIEND_REQUEST", "actor-1", null)));
    }
}
