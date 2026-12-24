package com.nexachat.feature.scheduled.model;

import static org.junit.Assert.assertEquals;
import org.junit.Test;
public final class ScheduledStatusStyleTest {

    @Test
    public void pendingUsesAccentTone() {
        assertEquals(ScheduledStatusStyle.Tone.PENDING,
                ScheduledStatusStyle.toneFor(ScheduledMessageStatus.PENDING));
    }

    @Test
    public void failedUsesErrorTone() {
        assertEquals(ScheduledStatusStyle.Tone.ERROR,
                ScheduledStatusStyle.toneFor(ScheduledMessageStatus.FAILED));
    }

    @Test
    public void terminalSentAndCanceledUseNeutralTone() {
        assertEquals(ScheduledStatusStyle.Tone.NEUTRAL,
                ScheduledStatusStyle.toneFor(ScheduledMessageStatus.SENT));
        assertEquals(ScheduledStatusStyle.Tone.NEUTRAL,
                ScheduledStatusStyle.toneFor(ScheduledMessageStatus.CANCELED));
    }
}
