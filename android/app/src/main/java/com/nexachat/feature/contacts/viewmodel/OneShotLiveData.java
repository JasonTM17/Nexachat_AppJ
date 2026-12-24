package com.nexachat.feature.contacts.viewmodel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.MutableLiveData;
import java.util.concurrent.atomic.AtomicBoolean;
/** LiveData event stream that does not redeliver a consumed value after rotation. */
public final class OneShotLiveData<T> extends MutableLiveData<T> {

    private final AtomicBoolean pending = new AtomicBoolean(false);
    private final java.util.Map<androidx.lifecycle.Observer<? super T>,
            androidx.lifecycle.Observer<T>> foreverObservers = new java.util.IdentityHashMap<>();

    @Override
    public void observe(
            @androidx.annotation.NonNull androidx.lifecycle.LifecycleOwner owner,
            @androidx.annotation.NonNull androidx.lifecycle.Observer<? super T> observer) {
        super.observe(owner, gated(observer));
    }

    @Override
    public void observeForever(
            @androidx.annotation.NonNull androidx.lifecycle.Observer<? super T> observer) {
        androidx.lifecycle.Observer<T> wrapper = gated(observer);
        synchronized (foreverObservers) {
            foreverObservers.put(observer, wrapper);
        }
        super.observeForever(wrapper);
    }

    @Override
    public void removeObserver(
            @androidx.annotation.NonNull androidx.lifecycle.Observer<? super T> observer) {
        androidx.lifecycle.Observer<T> wrapper;
        synchronized (foreverObservers) {
            wrapper = foreverObservers.remove(observer);
        }
        super.removeObserver(wrapper == null ? observer : wrapper);
    }

    @Override
    public void postValue(@Nullable T value) {
        pending.set(true);
        super.postValue(value);
    }

    @Override
    public void setValue(@Nullable T value) {
        pending.set(true);
        super.setValue(value);
    }

    private androidx.lifecycle.Observer<T> gated(
            androidx.lifecycle.Observer<? super T> observer) {
        return value -> {
            if (pending.compareAndSet(true, false)) {
                observer.onChanged(value);
            }
        };
    }
}
