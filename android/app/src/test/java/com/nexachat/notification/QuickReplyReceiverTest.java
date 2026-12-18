package com.nexachat.notification;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.os.Bundle;
import com.nexachat.data.MessageRepository;
import io.reactivex.rxjava3.core.Completable;
import org.junit.Test;

public final class QuickReplyReceiverTest {

    @Test
    public void onlyCompletedOrDurablyQueuedRepliesCanUpdateNotification() {
        assertTrue(QuickReplyReceiver.awaitReply(Completable.complete(), 0));
        assertTrue(QuickReplyReceiver.awaitReply(Completable.error(
                new MessageRepository.QueuedForDeliveryException(new IllegalStateException())), 0));
        assertFalse(QuickReplyReceiver.awaitReply(Completable.error(new IllegalStateException()), 0));
        assertFalse(QuickReplyReceiver.awaitReply(Completable.never(), 0));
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
