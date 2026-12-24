package com.nexachat.notification.policy;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.nexachat.core.network.stomp.ChatEvent;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Scheduler;
import io.reactivex.rxjava3.disposables.Disposable;
import java.util.Objects;
import java.util.function.LongPredicate;
import java.util.function.LongSupplier;
/**
 * Foreground in-app friend-request alert controller. Started while the host
 * activity is visible and stopped when it leaves the foreground, so background
 * events are left to the FCM notification path. Every alert is session-epoch
 * checked and deduplicated with the system notification through
 * {@link SocialActivityAlertLedger}.
 */
public final class SocialActivityAlertController {

    public interface Presenter {
        void showAlert(@NonNull ChatEvent.ActivityCreated activity, long sessionEpoch);

        void dismissAlert();
    }

    private final Flowable<ChatEvent.ActivityCreated> events;
    private final LongSupplier currentEpoch;
    private final LongPredicate sessionCurrent;
    private final SocialActivityAlertLedger ledger;
    private final Presenter presenter;
    private final Scheduler uiScheduler;
    @Nullable private Disposable subscription;

    public SocialActivityAlertController(
            @NonNull Flowable<ChatEvent.ActivityCreated> events,
            @NonNull LongSupplier currentEpoch,
            @NonNull LongPredicate sessionCurrent,
            @NonNull SocialActivityAlertLedger ledger,
            @NonNull Presenter presenter) {
        this(events, currentEpoch, sessionCurrent, ledger, presenter,
                AndroidSchedulers.mainThread());
    }

    @VisibleForTesting
    public SocialActivityAlertController(
            @NonNull Flowable<ChatEvent.ActivityCreated> events,
            @NonNull LongSupplier currentEpoch,
            @NonNull LongPredicate sessionCurrent,
            @NonNull SocialActivityAlertLedger ledger,
            @NonNull Presenter presenter,
            @NonNull Scheduler uiScheduler) {
        this.events = Objects.requireNonNull(events, "events");
        this.currentEpoch = Objects.requireNonNull(currentEpoch, "currentEpoch");
        this.sessionCurrent = Objects.requireNonNull(sessionCurrent, "sessionCurrent");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.presenter = Objects.requireNonNull(presenter, "presenter");
        this.uiScheduler = Objects.requireNonNull(uiScheduler, "uiScheduler");
    }

    /** Subscribes to activity events while the host is in the foreground. */
    public void start() {
        if (subscription != null && !subscription.isDisposed()) {
            return;
        }
        subscription = events
                .observeOn(uiScheduler)
                .subscribe(this::onActivity, ignored -> { });
    }

    /** Stops delivering in-app alerts; background events are covered by FCM. */
    public void stop() {
        if (subscription != null) {
            subscription.dispose();
            subscription = null;
        }
    }

    public void dismiss() {
        presenter.dismissAlert();
    }

    @VisibleForTesting
    public void onActivity(@Nullable ChatEvent.ActivityCreated activity) {
        if (activity == null) {
            return;
        }
        if (!SocialActivityAlertPolicy.isFriendRequestKind(activity.kind())) {
            return;
        }
        long epoch = currentEpoch.getAsLong();
        if (epoch < 0L || !sessionCurrent.test(epoch)) {
            return;
        }
        if (!ledger.tryClaim(activity.id(), epoch, SocialActivityAlertLedger.Surface.IN_APP)) {
            return;
        }
        presenter.showAlert(activity, epoch);
    }
}
