package com.nexachat.feature.activity.viewmodel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import javax.inject.Inject;
import com.nexachat.feature.activity.model.ActivityNotificationTarget;
import com.nexachat.feature.activity.model.ActivityRow;
import com.nexachat.feature.activity.repository.ActivityRepository;
/** Fragment-scoped. All state transitions run on the main thread. */
@HiltViewModel
public final class ActivityViewModel extends ViewModel {
    /** Additional pages opened for a notification target before handing control back to scroll. */
    public static final int TARGET_PAGE_LIMIT = 10;

    public enum Feedback { ACCEPTED, DECLINED, RESPONSE_FAILED, LOAD_FAILED, READ_FAILED }

    private final ActivityRepository repository;
    private final MutableLiveData<ActivityUiState> state = new MutableLiveData<>();
    private final MutableLiveData<Feedback> feedback = new MutableLiveData<>();
    private final SerialDisposable pageRequest = new SerialDisposable();
    private final CompositeDisposable actions = new CompositeDisposable();
    private final LinkedHashMap<String, ActivityRow> rows = new LinkedHashMap<>();
    private final Set<String> pendingReads = new HashSet<>();
    private final Set<String> readsDuringLoad = new HashSet<>();
    private final Set<String> seenCursors = new HashSet<>();
    @Nullable private String nextCursor;
    private long unreadCount;
    private boolean loading;
    private boolean loadFailed;
    private boolean markingAll;
    private boolean responding;
    @Nullable private ActivityNotificationTarget targetSeek;
    private int targetPagesRequested;
    private boolean targetSeeking;

    @Inject
    public ActivityViewModel(ActivityRepository repository) {
        this.repository = repository;
        refresh();
    }

    public LiveData<ActivityUiState> state() { return state; }
    public LiveData<Feedback> feedback() { return feedback; }
    public void consumeFeedback() { feedback.setValue(null); }

    private void publish() {
        state.setValue(new ActivityUiState(List.copyOf(rows.values()), loading, loadFailed,
                markingAll || !pendingReads.isEmpty(), responding, unreadCount));
    }

    public void refresh() {
        load(null);
    }

    public void loadNextPage() {
        if (canLoadNextPage()) {
            load(nextCursor);
        }
    }

    private boolean canLoadNextPage() {
        return !loading && nextCursor != null && !nextCursor.isBlank()
                && !seenCursors.contains(nextCursor);
    }

    /**
     * Opens later pages, within {@link #TARGET_PAGE_LIMIT}, until the row behind a
     * notification target is loaded. The caller opens the row from the observable list.
     */
    public void seekTarget(@NonNull ActivityNotificationTarget target) {
        if (target.equals(targetSeek)) {
            return;
        }
        targetSeek = target;
        targetPagesRequested = 0;
        targetSeeking = true;
        loadNextTargetPageIfNeeded();
    }

    private void loadNextTargetPageIfNeeded() {
        if (!targetSeeking || targetSeek == null || loading || loadFailed) {
            return;
        }
        if (ActivityNotificationTarget.match(targetSeek, List.copyOf(rows.values())) != null) {
            targetSeeking = false;
            return;
        }
        if (targetPagesRequested >= TARGET_PAGE_LIMIT || !canLoadNextPage()) {
            targetSeeking = false;
            return;
        }
        String cursor = nextCursor;
        targetPagesRequested++;
        load(cursor);
    }

    private void load(@Nullable String cursor) {
        // Refresh supersedes pagination, including a page started before an invitation was handled.
        pageRequest.set(null);
        readsDuringLoad.clear();
        loading = true;
        loadFailed = false;
        publish();
        pageRequest.set(repository.page(cursor).observeOn(AndroidSchedulers.mainThread())
                .subscribe(page -> {
                    if (cursor == null) {
                        rows.clear();
                        seenCursors.clear();
                    } else {
                        seenCursors.add(cursor);
                    }
                    long unread = page.unreadCount();
                    for (ActivityRow row : page.rows()) {
                        ActivityRow old = rows.get(row.id());
                        boolean read = pendingReads.contains(row.id()) || readsDuringLoad.contains(row.id())
                                || (old != null && old.read());
                        if (read && !row.read()) unread--;
                        rows.put(row.id(), read ? row.asRead() : row);
                    }
                    nextCursor = page.nextCursor();
                    // A cursor page belongs to the earlier inbox snapshot. Its global
                    // count can predate a receipt for a row on a different page.
                    if (cursor == null) unreadCount = Math.max(0, unread);
                    loading = false;
                    publish();
                    loadNextTargetPageIfNeeded();
                }, failure -> {
                    loading = false;
                    loadFailed = true;
                    publish();
                    if (!rows.isEmpty()) feedback.setValue(Feedback.LOAD_FAILED);
                }));
    }

    public void markRead(ActivityRow item) {
        ActivityRow row = rows.get(item.id());
        if (row == null || row.read() || markingAll || !pendingReads.add(row.id())) return;
        rows.put(row.id(), row.asRead());
        unreadCount = Math.max(0, unreadCount - 1);
        publish();
        actions.add(repository.markRead(row.id()).observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {
                    pendingReads.remove(row.id());
                    if (loading) readsDuringLoad.add(row.id());
                    publish();
                }, failure -> {
                    pendingReads.remove(row.id());
                    if (rows.containsKey(row.id()) && !markingAll) {
                        rows.put(row.id(), row);
                        unreadCount++;
                    }
                    feedback.setValue(Feedback.READ_FAILED);
                    refresh();
                }));
    }

    public void markAllRead() {
        if (markingAll || !pendingReads.isEmpty() || unreadCount == 0) return;
        markingAll = true;
        publish();
        actions.add(repository.markAllRead().observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {
                    markingAll = false;
                    rows.replaceAll((id, row) -> row.asRead());
                    unreadCount = 0;
                    refresh();
                }, failure -> {
                    markingAll = false;
                    publish();
                    feedback.setValue(Feedback.READ_FAILED);
                }));
    }

    public boolean canRespond(String actorId) {
        if (responding || actorId == null || actorId.isBlank()) return false;
        for (ActivityRow row : rows.values()) {
            if (isInvitation(row, actorId)) return true;
        }
        return false;
    }

    private static boolean isInvitation(ActivityRow row, String actorId) {
        return "FRIEND_REQUEST".equals(row.kind()) && actorId.equals(row.actorId());
    }

    public void respond(String actorId, boolean accept) {
        if (!canRespond(actorId)) return;
        responding = true;
        publish();
        actions.add(repository.respond(actorId, accept).observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> finishResponse(actorId, accept ? Feedback.ACCEPTED : Feedback.DECLINED),
                        failure -> finishResponse(actorId, Feedback.RESPONSE_FAILED)));
    }

    private void finishResponse(String actorId, Feedback result) {
        if (result != Feedback.RESPONSE_FAILED) {
            rows.values().removeIf(row -> {
                if (!isInvitation(row, actorId)) return false;
                if (!row.read()) unreadCount = Math.max(0, unreadCount - 1);
                return true;
            });
        }
        responding = false;
        feedback.setValue(result);
        refresh();
    }

    @Override
    protected void onCleared() {
        pageRequest.dispose();
        actions.dispose();
    }
}
