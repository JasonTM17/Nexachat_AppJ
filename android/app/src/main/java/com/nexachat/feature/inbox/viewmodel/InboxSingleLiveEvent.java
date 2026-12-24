package com.nexachat.feature.inbox.viewmodel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;
import java.util.concurrent.atomic.AtomicBoolean;
/** LiveData event wrapper: an event is consumed once. */
public final class InboxSingleLiveEvent<T> extends MutableLiveData<InboxSingleLiveEvent.Event<T>> {
    private long sequence;

    public void postEvent(T value) {
        postValue(new Event<>(++sequence, value));
    }

    public static final class Event<T> {
        private final long sequence;
        private final T value;
        private boolean consumed;

        public Event(long sequence, T value) {
            this.sequence = sequence;
            this.value = value;
        }

        public long getSequence() {
            return sequence;
        }

        @Nullable
        public synchronized T consume() {
            if (consumed) {
                return null;
            }
            consumed = true;
            return value;
        }
    }
}
