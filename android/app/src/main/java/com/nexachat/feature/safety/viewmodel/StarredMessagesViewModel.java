package com.nexachat.feature.safety.viewmodel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.SavedStateHandle;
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
/** Paged starred-message list, newest star first. */
@HiltViewModel
public final class StarredMessagesViewModel extends ViewModel {

    public static final int PAGE_SIZE = 50;

    public static final class UiState {
        private final List<SafetyRepository.StarredMessage> items;
        private final boolean loading;
        private final boolean error;
        @Nullable private final String nextCursor;

        public UiState(
                List<SafetyRepository.StarredMessage> items,
                boolean loading,
                boolean error,
                @Nullable String nextCursor) {
            this.items = items;
            this.loading = loading;
            this.error = error;
            this.nextCursor = nextCursor;
        }

        @NonNull public List<SafetyRepository.StarredMessage> getItems() {
            return items;
        }

        public boolean isLoading() {
            return loading;
        }

        public boolean isError() {
            return error;
        }

        @Nullable public String getNextCursor() {
            return nextCursor;
        }
    }

    private final SafetyRepository safetyRepository;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final MutableLiveData<UiState> uiState =
            new MutableLiveData<>(new UiState(List.of(), true, false, null));

    @Nullable private final String conversationId;

    @androidx.annotation.VisibleForTesting
    public StarredMessagesViewModel(SafetyRepository safetyRepository) {
        this(safetyRepository, new SavedStateHandle());
    }

    @Inject
    public StarredMessagesViewModel(SafetyRepository safetyRepository, SavedStateHandle state) {
        this.conversationId = state.get("conversationId");
        this.safetyRepository = safetyRepository;
        loadPage(null);
    }

    @NonNull public LiveData<UiState> getUiState() {
        return uiState;
    }

    public void loadMore() {
        UiState state = uiState.getValue();
        if (state == null || state.loading || state.nextCursor == null) {
            return;
        }
        uiState.setValue(new UiState(state.items, true, false, state.nextCursor));
        loadPage(state.nextCursor);
    }

    /** Reloads from scratch after a failure (error state retry). */
    public void retry() {
        UiState state = uiState.getValue();
        if (state != null && state.loading) {
            return;
        }
        uiState.setValue(new UiState(List.of(), true, false, null));
        loadPage(null);
    }

    /** Clears the one-shot error flag after the UI has surfaced it. */
    public void consumeError() {
        UiState state = uiState.getValue();
        if (state != null && state.error) {
            uiState.setValue(new UiState(state.items, state.loading, false, state.nextCursor));
        }
    }

    private void loadPage(@Nullable String cursor) {
        disposables.add(safetyRepository.listStarred(PAGE_SIZE, cursor, conversationId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(page -> {
                    UiState state = uiState.getValue();
                    List<SafetyRepository.StarredMessage> merged = new ArrayList<>();
                    Set<String> seen = new HashSet<>();
                    if (cursor != null && state != null) {
                        for (SafetyRepository.StarredMessage existing : state.items) {
                            String key = existing.message() != null ? existing.message().getId() : existing.starredAt();
                            if (key == null || seen.add(key)) {
                                merged.add(existing);
                            }
                        }
                    }
                    for (SafetyRepository.StarredMessage row : page.items()) {
                        // Older servers may ignore the optional conversation filter.
                        if (conversationId != null && (row.message() == null
                                || !conversationId.equals(row.message().getConversationId()))) {
                            continue;
                        }
                        String key = row.message() != null ? row.message().getId() : row.starredAt();
                        if (key == null || seen.add(key)) {
                            merged.add(row);
                        }
                    }
                    uiState.setValue(new UiState(merged, false, false, page.nextCursor()));
                }, error -> {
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
