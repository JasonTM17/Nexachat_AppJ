package com.nexachat.core.ui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class InternalLaunchHandoffTest {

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
}
