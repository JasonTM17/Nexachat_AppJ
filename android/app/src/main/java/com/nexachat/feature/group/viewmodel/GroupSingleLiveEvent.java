package com.nexachat.feature.group.viewmodel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;
import java.util.concurrent.atomic.AtomicBoolean;
/** LiveData event wrapper shared by the two group destinations. */
public final class GroupSingleLiveEvent<T> extends MutableLiveData<GroupSingleLiveEvent.Event<T>> {
    private long sequence;

    public void emit(T value) {
        setValue(new Event<>(++sequence, value));
    }

    public static final class Event<T> {
        private final long sequence;
        private final T value;
        private final AtomicBoolean consumed = new AtomicBoolean();

        public Event(long sequence, T value) {
            this.sequence = sequence;
            this.value = value;
        }

        public long getSequence() {
            return sequence;
        }

        @Nullable
        public T consume() {
            return consumed.compareAndSet(false, true) ? value : null;
        }
    }
}
