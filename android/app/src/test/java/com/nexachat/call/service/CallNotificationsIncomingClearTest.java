package com.nexachat.call.service;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Guard that keeps a stale decline from cancelling a newer incoming notification. */
public final class CallNotificationsIncomingClearTest {

    @Test
    public void clearsWhenNoIncomingNotificationIsTracked() {
        assertTrue(CallNotifications.shouldClearIncoming(null, "old"));
        assertTrue(CallNotifications.shouldClearIncoming(null, null));
    }

    @Test
    public void clearsWhenTheActionDoesNotNameACall() {
        assertTrue(CallNotifications.shouldClearIncoming("new", null));
    }

    @Test
    public void clearsOnlyTheCallThatOwnsTheNotification() {
        assertTrue(CallNotifications.shouldClearIncoming("old", "old"));
        assertFalse(CallNotifications.shouldClearIncoming("new", "old"));
    }

    @Test
    public void freshProcessKeepsANewerNotificationWhenAnotherCallTerminates() {
        assertFalse(CallNotifications.shouldClearIncoming(null, "call-a", "call-b"));
        assertTrue(CallNotifications.shouldClearIncoming(null, "call-b", "call-b"));
        // The in-process ring id takes precedence over a stale on-notification identity.
        assertTrue(CallNotifications.shouldClearIncoming("call-b", "call-a", "call-b"));
        assertFalse(CallNotifications.shouldClearIncoming("call-b", "call-a", "call-a"));
        // Legacy notifications without an embedded call id keep the old clear behavior.
        assertTrue(CallNotifications.shouldClearIncoming(null, null, "call-b"));
    }

    @Test
    public void duplicatePostForTheSameCallIsSkippedButANewCallIsNot() {
        assertTrue(CallNotifications.shouldSkipDuplicateIncoming("call-1", "call-1"));
        assertFalse(CallNotifications.shouldSkipDuplicateIncoming("call-1", "call-2"));
        assertFalse(CallNotifications.shouldSkipDuplicateIncoming(null, "call-1"));
        assertFalse(CallNotifications.shouldSkipDuplicateIncoming("call-1", null));
    }
}
