package com.nexachat.feature.safety.viewmodel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.inject.Inject;
import com.nexachat.feature.safety.repository.SafetyRepository;
/** Paged blocked-user list with unblock actions. */
@HiltViewModel
public final class BlockedUsersViewModel extends ViewModel {

    public static final int PAGE_SIZE = 50;

    public static final class UiState {
        private final List<SafetyRepository.BlockedUser> items;
        private final boolean loading;
        private final boolean error;
        @Nullable private final String nextCursor;

        public UiState(
                List<SafetyRepository.BlockedUser> items,
                boolean loading,
                boolean error,
                @Nullable String nextCursor) {
            this.items = items;
            this.loading = loading;
            this.error = error;
            this.nextCursor = nextCursor;
        }

        @NonNull public List<SafetyRepository.BlockedUser> getItems() {
            return items;
        }

        public boolean isLoading() {
            return loading;
        }

        public boolean isError() {
            return error;
        }

        public boolean hasMore() {
            return nextCursor != null;
        }

        @Nullable public String getNextCursor() {
            return nextCursor;
        }
    }

    private final SafetyRepository safetyRepository;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final MutableLiveData<UiState> uiState =
            new MutableLiveData<>(new UiState(List.of(), false, false, null));
    private final MutableLiveData<String> unblockedEvent = new MutableLiveData<>();
    private int listGeneration;

    @Inject
    public BlockedUsersViewModel(SafetyRepository safetyRepository) {
        this.safetyRepository = safetyRepository;
        loadFirstPage();
    }

    @NonNull public LiveData<UiState> getUiState() {
        return uiState;
    }

    @NonNull public LiveData<String> getUnblockedEvent() {
        return unblockedEvent;
    }

    public void consumeUnblockedEvent() {
        if (unblockedEvent.getValue() != null) {
            unblockedEvent.setValue(null);
        }
    }

    public void loadMore() {
        UiState state = uiState.getValue();
        if (state == null || state.loading || state.nextCursor == null) {
            return;
        }
        uiState.setValue(new UiState(state.items, true, false, state.nextCursor));
        loadPage(state.nextCursor);
    }

    public void unblock(@NonNull String userId) {
        UiState state = uiState.getValue();
        if (state == null) {
            return;
        }
        int removedIndex = -1;
        SafetyRepository.BlockedUser removed = null;
        List<SafetyRepository.BlockedUser> remaining = new ArrayList<>();
        for (SafetyRepository.BlockedUser row : state.items) {
            if (userId.equals(row.userId())) {
                removed = row;
                removedIndex = remaining.size();
            } else {
                remaining.add(row);
            }
        }
        if (removed == null) {
            return;
        }
        listGeneration++;
        // Invalidated page loads never deliver a completion, so drop the spinner
        // instead of leaving loading=true forever. The cursor stays for a retry.
        uiState.setValue(new UiState(remaining, false, false, state.nextCursor));
        SafetyRepository.BlockedUser failedRow = removed;
        int failedIndex = removedIndex;
        disposables.add(safetyRepository.unblockUser(userId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> unblockedEvent.setValue(userId),
                        ignored -> restoreAfterFailedUnblock(failedRow, failedIndex)));
    }

    /**
     * A failed unblock restores the optimistically removed row in place and
     * raises the one-shot error flag so the screen shows a failure snackbar
     * instead of silently flashing a full reload.
     */
    private void restoreAfterFailedUnblock(
            @NonNull SafetyRepository.BlockedUser removed, int originalIndex) {
        UiState state = uiState.getValue();
        if (state == null) {
            return;
        }
        List<SafetyRepository.BlockedUser> restored = new ArrayList<>(state.items.size() + 1);
        boolean present = false;
        for (SafetyRepository.BlockedUser row : state.items) {
            if (removed.userId().equals(row.userId())) {
                present = true;
                break;
            }
        }
        if (!present) {
            int insertAt = Math.max(0, Math.min(originalIndex, state.items.size()));
            restored.addAll(state.items.subList(0, insertAt));
            restored.add(removed);
            restored.addAll(state.items.subList(insertAt, state.items.size()));
        } else {
            restored.addAll(state.items);
        }
        uiState.setValue(new UiState(restored, state.loading, true, state.nextCursor));
    }

    public void refresh() {
        listGeneration++;
        uiState.setValue(new UiState(List.of(), true, false, null));
        loadFirstPage();
    }

    /** Clears the one-shot error flag after the UI has surfaced it. */
    public void consumeError() {
        UiState state = uiState.getValue();
        if (state != null && state.error) {
            uiState.setValue(new UiState(state.items, state.loading, false, state.nextCursor));
        }
    }

    private void loadFirstPage() {
        UiState state = uiState.getValue();
        if (state != null && !state.loading) {
            uiState.setValue(new UiState(state.items, true, false, state.nextCursor));
        }
        loadPage(null);
    }

    private void loadPage(@Nullable String cursor) {
        int requestGeneration = listGeneration;
        disposables.add(safetyRepository.listBlocked(PAGE_SIZE, cursor)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(page -> {
                    if (requestGeneration != listGeneration) {
                        return;
                    }
                    UiState state = uiState.getValue();
                    List<SafetyRepository.BlockedUser> merged = new ArrayList<>();
                    Set<String> seen = new HashSet<>();
                    if (cursor != null && state != null) {
                        for (SafetyRepository.BlockedUser existing : state.items) {
                            if (seen.add(existing.userId())) {
                                merged.add(existing);
                            }
                        }
                    }
                    for (SafetyRepository.BlockedUser row : page.items()) {
                        if (seen.add(row.userId())) {
                            merged.add(row);
                        }
                    }
                    uiState.setValue(new UiState(merged, false, false, page.nextCursor()));
                }, error -> {
                    if (requestGeneration != listGeneration) {
                        return;
                    }
                    UiState state = uiState.getValue();
                    // Keep nextCursor so a failed next-page load can be retried.
                    uiState.setValue(new UiState(
                            state == null ? List.of() : state.items, false, true,
                            state == null ? null : state.nextCursor));
                }));
    }

    @Override protected void onCleared() {
        disposables.clear();
    }
}
