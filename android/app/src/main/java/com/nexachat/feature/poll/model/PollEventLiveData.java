package com.nexachat.feature.poll.model;

import androidx.lifecycle.MutableLiveData;
import java.util.concurrent.atomic.AtomicBoolean;
/** One-shot poll failures shared with the poll fragment. */
public final class PollEventLiveData extends MutableLiveData<PollEventLiveData.Event> {

    private long sequence;

    public void emit(PollActionError error) {
        setValue(new Event(++sequence, error));
    }

    public static final class Event {
        private final long sequence;
        private final PollActionError error;
        private final AtomicBoolean consumed = new AtomicBoolean();

        public Event(long sequence, PollActionError error) {
            this.sequence = sequence;
            this.error = error;
        }

        public long getSequence() {
            return sequence;
        }

        public PollActionError consume() {
            return consumed.compareAndSet(false, true) ? error : null;
        }
    }
}
