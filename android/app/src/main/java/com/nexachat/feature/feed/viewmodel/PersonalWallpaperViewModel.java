package com.nexachat.feature.feed.viewmodel;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.core.network.dto.PersonalWallpaperDto;
import com.nexachat.data.repository.PersonalWallpaperRepository;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import java.util.Objects;
import javax.inject.Inject;
@HiltViewModel
public final class PersonalWallpaperViewModel extends ViewModel {
    public record State(long epoch, PersonalWallpaperDto value, boolean busy, boolean failed, boolean conflict) {}
    private final MutableLiveData<State> state = new MutableLiveData<>();
    private final PersonalWallpaperRepository repository;
    private final SerialDisposable requests = new SerialDisposable();
    private final Disposable sessions;
    private long version;
    private boolean writing;

    @Inject public PersonalWallpaperViewModel(PersonalWallpaperRepository repository) {
        this.repository = repository;
        sessions = repository.changes().observeOn(AndroidSchedulers.mainThread()).subscribe(epoch -> {
            version++;
            requests.set(null);
            state.setValue(null);
            if (repository.current(epoch)) refresh();
        });
    }

    public LiveData<State> state() { return state; }

    public void refresh() {
        State before = state.getValue();
        if (before != null && before.busy() && repository.current(before.epoch())) return;
        request(repository.epoch(), null);
    }

    public void save(State original, String preset, String photo) {
        State now = state.getValue();
        // A picker brings the fragment back through onResume, which starts a read.
        // A confirmed write supersedes that read, but never another pending write.
        if (original == null || original.value() == null || now == null || (now.busy() && writing)
                || now.epoch() != original.epoch() || !repository.current(original.epoch())) return;
        if (now.value() == null || !Objects.equals(original.value().revision, now.value().revision)) {
            state.setValue(new State(now.epoch(), now.value(), false, false, true));
            return;
        }
        request(original.epoch(), new PersonalWallpaperDto(original.value().revision, preset, photo));
    }

    private void request(long epoch, PersonalWallpaperDto change) {
        if (!repository.current(epoch)) { state.setValue(null); return; }
        long ticket = ++version;
        writing = change != null;
        State old = state.getValue();
        PersonalWallpaperDto previous = old != null && old.epoch() == epoch ? old.value() : null;
        state.setValue(new State(epoch, previous, true, false, false));
        requests.set(repository.request(epoch, change).observeOn(AndroidSchedulers.mainThread()).subscribe(
                result -> {
                    if (version != ticket || !repository.current(epoch)) return;
                    if (result instanceof ApiResult.Success<PersonalWallpaperDto> ok && ok.getBody() != null) {
                        state.setValue(new State(epoch, ok.getBody(), false, false, false));
                    } else {
                        boolean conflict = result instanceof ApiResult.HttpError<?> err && err.getStatus() == 409;
                        state.setValue(new State(epoch, previous, false, !conflict, conflict));
                    }
                }, error -> {
                    if (version == ticket && repository.current(epoch))
                        state.setValue(new State(epoch, previous, false, true, false));
                }));
    }

    @Override protected void onCleared() {
        requests.dispose();
        sessions.dispose();
    }
}
