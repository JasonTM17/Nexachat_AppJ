package com.nexachat.feature.notices.viewmodel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.inject.Inject;
import com.nexachat.feature.notices.model.NoticesMapper;
import com.nexachat.feature.notices.repository.NoticesRepository;
/** Loads the caller's staff notices and acknowledges them one at a time. */
@HiltViewModel
public final class NoticesViewModel extends ViewModel {

    public static final class UiState {
        private final List<NoticesRepository.StaffNotice> items;
        private final boolean loading;
        private final boolean error;

        public UiState(List<NoticesRepository.StaffNotice> items, boolean loading, boolean error) {
            this.items = items;
            this.loading = loading;
            this.error = error;
        }

        @NonNull public List<NoticesRepository.StaffNotice> getItems() {
            return items;
        }

        public boolean isLoading() {
            return loading;
        }

        public boolean isError() {
            return error;
        }
    }

    private final NoticesRepository repository;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final MutableLiveData<UiState> uiState =
            new MutableLiveData<>(new UiState(List.of(), true, false));
    private final MutableLiveData<String> readErrorEvent = new MutableLiveData<>();
    private final Set<String> pendingReadIds = new HashSet<>();
    private int listGeneration;

    @Inject
    public NoticesViewModel(NoticesRepository repository) {
        this.repository = repository;
        load();
    }

    @NonNull public LiveData<UiState> getUiState() {
        return uiState;
    }

    @NonNull public LiveData<String> getReadErrorEvent() {
        return readErrorEvent;
    }

    public void consumeReadErrorEvent() {
        if (readErrorEvent.getValue() != null) {
            readErrorEvent.setValue(null);
        }
    }

    /** Reloads from scratch; used by the full-surface error retry. */
    public void refresh() {
        listGeneration++;
        uiState.setValue(new UiState(List.of(), true, false));
        load();
    }

    /**
     * Marks a notice read optimistically and acknowledges it on the server.
     * A failed request restores the unread state and emits a one-shot error event.
     */
    public void markRead(@NonNull String noticeId) {
        UiState state = uiState.getValue();
        if (state == null || pendingReadIds.contains(noticeId)) {
            return;
        }
        NoticesRepository.StaffNotice target = find(state.items, noticeId);
        if (target == null || !target.unread()) {
            return;
        }
        pendingReadIds.add(noticeId);
        String now = Instant.now().toString();
        uiState.setValue(new UiState(
                replace(state.items, target.markedRead(now)), state.loading, state.error));
        disposables.add(repository.markRead(noticeId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> pendingReadIds.remove(noticeId), error -> {
                    pendingReadIds.remove(noticeId);
                    UiState current = uiState.getValue();
                    if (current != null) {
                        NoticesRepository.StaffNotice original = find(current.items, noticeId);
                        if (original != null) {
                            uiState.setValue(new UiState(
                                    replace(current.items, original.markedRead(null)),
                                    current.loading,
                                    current.error));
                        }
                    }
                    readErrorEvent.setValue(noticeId);
                }));
    }

    /** Clears the one-shot list error flag after the UI has surfaced it. */
    public void consumeError() {
        UiState state = uiState.getValue();
        if (state != null && state.error) {
            uiState.setValue(new UiState(state.items, state.loading, false));
        }
    }

    private void load() {
        int requestGeneration = listGeneration;
        disposables.add(repository.listNotices()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(notices -> {
                    if (requestGeneration != listGeneration) {
                        return;
                    }
                    List<NoticesRepository.StaffNotice> fresh = notices == null ? List.of() : notices;
                    uiState.setValue(new UiState(
                            NoticesMapper.withPendingRead(
                                    fresh, pendingReadIds, Instant.now().toString()),
                            false,
                            false));
                }, error -> {
                    if (requestGeneration != listGeneration) {
                        return;
                    }
                    UiState state = uiState.getValue();
                    uiState.setValue(new UiState(
                            state == null ? List.of() : state.items, false, true));
                }));
    }

    @Nullable
    private static NoticesRepository.StaffNotice find(
            List<NoticesRepository.StaffNotice> items, String noticeId) {
        for (NoticesRepository.StaffNotice item : items) {
            if (item != null && noticeId.equals(item.id())) {
                return item;
            }
        }
        return null;
    }

    private static List<NoticesRepository.StaffNotice> replace(
            List<NoticesRepository.StaffNotice> items,
            NoticesRepository.StaffNotice updated) {
        List<NoticesRepository.StaffNotice> copy = new ArrayList<>(items.size());
        for (NoticesRepository.StaffNotice item : items) {
            copy.add(item != null && updated.id().equals(item.id()) ? updated : item);
        }
        return List.copyOf(copy);
    }

    @Override protected void onCleared() {
        disposables.clear();
    }
}
