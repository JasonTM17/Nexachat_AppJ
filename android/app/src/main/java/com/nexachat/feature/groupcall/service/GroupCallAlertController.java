package com.nexachat.feature.groupcall.service;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.nexachat.notification.policy.ForegroundConversationTracker;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Scheduler;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.LongPredicate;
import com.nexachat.feature.groupcall.dto.GroupCallActiveDto;
import com.nexachat.feature.groupcall.model.GroupCallAlertLedger;
import com.nexachat.feature.groupcall.model.GroupCallEvents;
/**
 * Foreground in-app alert controller for newly started group calls.
 * Suppresses alerts when the user is already viewing the target group chat,
 * inside a group-call room, or on a direct call. Automatically dismisses when
 * the call ends.
 */
public final class GroupCallAlertController {

    public interface Presenter {
        void showAlert(@NonNull GroupCallEvents.IncomingGroupCall alert);

        void dismissAlert(@NonNull String conversationId);
    }

    private final GroupCallEvents store;
    private final ForegroundConversationTracker foregroundConversations;
    private final GroupCallAlertLedger ledger;
    private final LongPredicate sessionCurrent;
    private final BooleanSupplier directCallBusy;
    private final Presenter presenter;
    private final Scheduler uiScheduler;
    private final CompositeDisposable subscriptions = new CompositeDisposable();
    @Nullable private String shownConversationId;

    public GroupCallAlertController(
            @NonNull GroupCallEvents store,
            @NonNull ForegroundConversationTracker foregroundConversations,
            @NonNull GroupCallAlertLedger ledger,
            @NonNull LongPredicate sessionCurrent,
            @NonNull BooleanSupplier directCallBusy,
            @NonNull Presenter presenter) {
        this(store, foregroundConversations, ledger, sessionCurrent, directCallBusy,
                presenter, AndroidSchedulers.mainThread());
    }

    @VisibleForTesting
    public GroupCallAlertController(
            @NonNull GroupCallEvents store,
            @NonNull ForegroundConversationTracker foregroundConversations,
            @NonNull GroupCallAlertLedger ledger,
            @NonNull LongPredicate sessionCurrent,
            @NonNull BooleanSupplier directCallBusy,
            @NonNull Presenter presenter,
            @NonNull Scheduler uiScheduler) {
        this.store = Objects.requireNonNull(store, "store");
        this.foregroundConversations = Objects.requireNonNull(
                foregroundConversations, "foregroundConversations");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.sessionCurrent = Objects.requireNonNull(sessionCurrent, "sessionCurrent");
        this.directCallBusy = Objects.requireNonNull(directCallBusy, "directCallBusy");
        this.presenter = Objects.requireNonNull(presenter, "presenter");
        this.uiScheduler = Objects.requireNonNull(uiScheduler, "uiScheduler");
    }

    public void start() {
        if (subscriptions.size() > 0) return;
        subscriptions.add(store.observeIncomingAlerts()
                .observeOn(uiScheduler)
                .subscribe(this::onIncoming, ignored -> { }));
        subscriptions.add(Flowable.defer(store::observeAll)
                .observeOn(uiScheduler)
                .subscribe(active -> {
                    if (shownConversationId == null) return;
                    GroupCallActiveDto dto = active.get(shownConversationId);
                    if (dto == null || !dto.isActive()) {
                        String dismissed = shownConversationId;
                        shownConversationId = null;
                        presenter.dismissAlert(dismissed);
                    }
                }, ignored -> { }));
    }

    public void stop() {
        subscriptions.clear();
        shownConversationId = null;
    }

    @VisibleForTesting
    public void onIncoming(@Nullable GroupCallEvents.IncomingGroupCall alert) {
        if (alert == null) return;
        if (!sessionCurrent.test(alert.sessionEpoch())) return;
        String convId = alert.conversationId();
        if (store.isInRoom() || directCallBusy.getAsBoolean()) return;
        if (foregroundConversations.isForegroundConversation(convId)) return;
        if (!ledger.tryClaim(convId, alert.startedAtMs(), alert.sessionEpoch(),
                GroupCallAlertLedger.Surface.IN_APP)) {
            return;
        }
        shownConversationId = convId;
        presenter.showAlert(alert);
    }

    public void onAlertDismissed(@NonNull String conversationId) {
        if (Objects.equals(shownConversationId, conversationId)) {
            shownConversationId = null;
        }
    }
}
