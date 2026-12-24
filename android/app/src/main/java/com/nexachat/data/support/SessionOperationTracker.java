package com.nexachat.data.support;

import androidx.annotation.NonNull;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
/** Cancels account-scoped repository work at a local session boundary. */
@Singleton
public final class SessionOperationTracker {
    private final Object lock = new Object();
    private final CompositeDisposable operations = new CompositeDisposable();
    private boolean active = true;
    private long generation;

    @Inject
    public SessionOperationTracker() { }

    /** Prevents new work and disposes requests accepted by the previous session. */
    public long invalidate() {
        synchronized (lock) {
            active = false;
            generation++;
            operations.clear();
            return generation;
        }
    }

    /** The boundary a request started under; compare with {@link #invalidateIfCurrent}. */
    public long currentGeneration() {
        synchronized (lock) {
            return generation;
        }
    }

    /** Like {@link #invalidate()}, but refuses (returns -1) when a newer boundary already passed. */
    public long invalidateIfCurrent(long expectedGeneration) {
        synchronized (lock) {
            if (generation != expectedGeneration) return -1L;
            return invalidate();
        }
    }

    /** Enables work only if no newer session boundary has superseded this login. */
    public boolean activate(long expectedGeneration) {
        synchronized (lock) {
            if (generation != expectedGeneration) return false;
            active = true;
            return true;
        }
    }

    public boolean isActive() {
        synchronized (lock) {
            return active;
        }
    }

    /** Checks that deferred account work still belongs to the active session. */
    public boolean isCurrent(long expectedGeneration) {
        synchronized (lock) {
            return active && generation == expectedGeneration;
        }
    }

    @NonNull
    public <T> Single<T> track(@NonNull Single<T> source) {
        return Single.create(emitter -> {
            SerialDisposable operation = new SerialDisposable();
            AtomicBoolean settled = new AtomicBoolean();
            Disposable trackerHandle = Disposable.fromRunnable(() -> {
                operation.dispose();
                if (settled.compareAndSet(false, true)) {
                    emitter.tryOnError(new CancellationException("No active account session"));
                }
            });
            emitter.setCancellable(() -> {
                settled.set(true);
                operations.delete(trackerHandle);
                operation.dispose();
            });
            synchronized (lock) {
                if (!active) {
                    if (settled.compareAndSet(false, true)) {
                        emitter.tryOnError(new CancellationException("No active account session"));
                    }
                    return;
                }
                operations.add(trackerHandle);
            }
            Disposable upstream = source.subscribe(value -> {
                operations.delete(trackerHandle);
                if (settled.compareAndSet(false, true)) {
                    emitter.onSuccess(value);
                }
            }, error -> {
                operations.delete(trackerHandle);
                if (settled.compareAndSet(false, true)) {
                    emitter.tryOnError(error);
                }
            });
            operation.set(upstream);
        });
    }

    @NonNull
    public Completable track(@NonNull Completable source) {
        return Completable.create(emitter -> {
            SerialDisposable operation = new SerialDisposable();
            AtomicBoolean settled = new AtomicBoolean();
            Disposable trackerHandle = Disposable.fromRunnable(() -> {
                operation.dispose();
                if (settled.compareAndSet(false, true)) {
                    emitter.onComplete();
                }
            });
            emitter.setCancellable(() -> {
                settled.set(true);
                operations.delete(trackerHandle);
                operation.dispose();
            });
            synchronized (lock) {
                if (!active) {
                    if (settled.compareAndSet(false, true)) {
                        emitter.onComplete();
                    }
                    return;
                }
                operations.add(trackerHandle);
            }
            Disposable upstream = source.subscribe(() -> {
                operations.delete(trackerHandle);
                if (settled.compareAndSet(false, true)) {
                    emitter.onComplete();
                }
            }, error -> {
                operations.delete(trackerHandle);
                if (settled.compareAndSet(false, true)) {
                    emitter.tryOnError(error);
                }
            });
            operation.set(upstream);
        });
    }

    /**
     * Variant for work whose success is user-visible (for example "message
     * sent"). A session boundary cancels it with an error instead of a silent
     * completion, so the caller can report that the work did not happen.
     */
    @NonNull
    public Completable trackCancellable(@NonNull Completable source) {
        return Completable.create(emitter -> {
            SerialDisposable operation = new SerialDisposable();
            AtomicBoolean settled = new AtomicBoolean();
            Disposable trackerHandle = Disposable.fromRunnable(() -> {
                operation.dispose();
                if (settled.compareAndSet(false, true)) {
                    emitter.tryOnError(new CancellationException("No active account session"));
                }
            });
            emitter.setCancellable(() -> {
                settled.set(true);
                operations.delete(trackerHandle);
                operation.dispose();
            });
            synchronized (lock) {
                if (!active) {
                    if (settled.compareAndSet(false, true)) {
                        emitter.tryOnError(new CancellationException("No active account session"));
                    }
                    return;
                }
                operations.add(trackerHandle);
            }
            Disposable upstream = source.subscribe(() -> {
                operations.delete(trackerHandle);
                if (settled.compareAndSet(false, true)) {
                    emitter.onComplete();
                }
            }, error -> {
                operations.delete(trackerHandle);
                if (settled.compareAndSet(false, true)) {
                    emitter.tryOnError(error);
                }
            });
            operation.set(upstream);
        });
    }
}
