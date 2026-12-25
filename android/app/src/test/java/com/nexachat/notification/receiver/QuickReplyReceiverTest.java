package com.nexachat.notification.receiver;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import android.os.Bundle;
import io.reactivex.rxjava3.core.Single;
import org.junit.Test;
public final class QuickReplyReceiverTest {

    @Test
    public void onlyAcceptedOrDurablyQueuedRepliesCanUpdateNotification() {
        assertTrue(QuickReplyReceiver.awaitReply(Single.just(true), 1));
        assertFalse(QuickReplyReceiver.awaitReply(Single.just(false), 1));
        assertFalse(QuickReplyReceiver.awaitReply(Single.error(new IllegalStateException()), 1));
        assertFalse(QuickReplyReceiver.awaitReply(Single.never(), 0));
    }

    @Test
    public void admissionCheckRejectsFalseErrorAndTimeout() {
        assertTrue(QuickReplyReceiver.awaitAdmission(Single.just(true), 1));
        assertFalse(QuickReplyReceiver.awaitAdmission(Single.just(false), 1));
        assertFalse(QuickReplyReceiver.awaitAdmission(Single.error(new IllegalStateException()), 1));
        assertFalse(QuickReplyReceiver.awaitAdmission(Single.never(), 0));
        assertEquals(2L, QuickReplyReceiver.ADMISSION_TIMEOUT_SECONDS);
        assertEquals(5L, QuickReplyReceiver.REPLY_TIMEOUT_SECONDS);
    }

    @Test
    public void extractReplyTextTrimsAndRejectsBlankOrMissingInput() {
        assertNull(QuickReplyReceiver.extractReplyText(null));

        Bundle empty = mock(Bundle.class);
        when(empty.getCharSequence(QuickReplyReceiver.KEY_TEXT_REPLY)).thenReturn("   \n ");
        assertNull(QuickReplyReceiver.extractReplyText(empty));

        Bundle valid = mock(Bundle.class);
        when(valid.getCharSequence(QuickReplyReceiver.KEY_TEXT_REPLY)).thenReturn("  On my way!  ");
        assertEquals("On my way!", QuickReplyReceiver.extractReplyText(valid));
    }

    @Test
    public void extractReplyTextClampsOversizedMessagesCleanly() {
        Bundle oversized = mock(Bundle.class);
        String over = "a".repeat(QuickReplyReceiver.MAX_REPLY_LENGTH + 250);
        when(oversized.getCharSequence(QuickReplyReceiver.KEY_TEXT_REPLY)).thenReturn(over);

        String extracted = QuickReplyReceiver.extractReplyText(oversized);
        assertEquals(QuickReplyReceiver.MAX_REPLY_LENGTH, extracted.length());
    }
}
