package com.nexachat.feature.scheduled.model;

import androidx.lifecycle.MutableLiveData;
import java.util.concurrent.atomic.AtomicBoolean;
/** One-shot row-action failures (cancel) shared with the scheduled list sheet. */
public final class ScheduledMessageEventLiveData
        extends MutableLiveData<ScheduledMessageEventLiveData.Event> {

    private long sequence;

    public void emit(ScheduledMessageEditorError error) {
        setValue(new Event(++sequence, error));
    }

    public static final class Event {
        private final long sequence;
        private final ScheduledMessageEditorError error;
        private final AtomicBoolean consumed = new AtomicBoolean();

        public Event(long sequence, ScheduledMessageEditorError error) {
            this.sequence = sequence;
            this.error = error;
        }

        public long getSequence() {
            return sequence;
        }

        public ScheduledMessageEditorError consume() {
            return consumed.compareAndSet(false, true) ? error : null;
        }
    }
}
