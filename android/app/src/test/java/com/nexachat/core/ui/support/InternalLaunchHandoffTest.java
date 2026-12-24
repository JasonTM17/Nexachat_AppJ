package com.nexachat.core.ui.support;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
public final class InternalLaunchHandoffTest {

    @Test
    public void notificationTargetIsBoundToOneAdmissionAndCannotBeReplayed() {
        var target = new InternalLaunchHandoff.NotificationTarget("group", 17L, true, true);
        String nonce = InternalLaunchHandoff.prepareNotification(target);
        org.junit.Assert.assertNull(InternalLaunchHandoff.takeNotification("forged"));
        org.junit.Assert.assertEquals(target, InternalLaunchHandoff.takeNotification(nonce));
        org.junit.Assert.assertNull(InternalLaunchHandoff.takeNotification(nonce));
        String bubble = InternalLaunchHandoff.prepare("other", null);
        org.junit.Assert.assertNull(InternalLaunchHandoff.takeNotification(bubble));
        assertTrue(InternalLaunchHandoff.consume(bubble, "other", null));
    }

    @Test
    public void acceptsOnlyThePreparedTargetAndConsumesItOnce() {
        String nonce = InternalLaunchHandoff.prepare("conversation-1", null);

        assertTrue(InternalLaunchHandoff.consume(nonce, "conversation-1", null));
        assertFalse(InternalLaunchHandoff.consume(nonce, "conversation-1", null));
    }

    @Test
    public void externalOrMismatchedIntentCannotConsumeOrCancelAHandoff() {
        String nonce = InternalLaunchHandoff.prepare("conversation-2", "clip-2");

        assertFalse(InternalLaunchHandoff.consume(null, "conversation-2", "clip-2"));
        assertFalse(InternalLaunchHandoff.consume("forged", "conversation-2", "clip-2"));
        assertTrue(InternalLaunchHandoff.consume(nonce, "conversation-2", "clip-2"));
        assertFalse(InternalLaunchHandoff.consume(nonce, "conversation-2", "clip-2"));
    }

    @Test
    public void activityCenterTargetRequiresPreparedNonceAndIsOneShot() {
        var target = new InternalLaunchHandoff.ActivityTarget(
                "row-1", "POST_COMMENT", "post-1", "actor-1", "Actor", 9L);
        String nonce = InternalLaunchHandoff.prepareActivity(target);

        org.junit.Assert.assertNull(InternalLaunchHandoff.takeActivity(null));
        org.junit.Assert.assertNull(InternalLaunchHandoff.takeActivity("forged"));
        org.junit.Assert.assertNull(InternalLaunchHandoff.takeNotification(nonce));
        org.junit.Assert.assertEquals(target, InternalLaunchHandoff.takeActivity(nonce));
        org.junit.Assert.assertNull(InternalLaunchHandoff.takeActivity(nonce));

        String chatNonce = InternalLaunchHandoff.prepare("conversation-3", null);
        org.junit.Assert.assertNull("unprepared activity target must be rejected",
                InternalLaunchHandoff.takeActivity(chatNonce));
        assertTrue(InternalLaunchHandoff.consume(chatNonce, "conversation-3", null));
    }
}
