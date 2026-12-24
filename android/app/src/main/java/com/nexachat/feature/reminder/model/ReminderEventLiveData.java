package com.nexachat.feature.reminder.model;

import androidx.lifecycle.MutableLiveData;
import java.util.concurrent.atomic.AtomicBoolean;
/** One-shot coordinator failures (delete) shared with the reminder fragment. */
public final class ReminderEventLiveData
        extends MutableLiveData<ReminderEventLiveData.Event> {

    private long sequence;

    public void emit(ReminderEditorError error) {
        setValue(new Event(++sequence, error));
    }

    public static final class Event {
        private final long sequence;
        private final ReminderEditorError error;
        private final AtomicBoolean consumed = new AtomicBoolean();

        public Event(long sequence, ReminderEditorError error) {
            this.sequence = sequence;
            this.error = error;
        }

        public long getSequence() {
            return sequence;
        }

        public ReminderEditorError consume() {
            return consumed.compareAndSet(false, true) ? error : null;
        }
    }
}
