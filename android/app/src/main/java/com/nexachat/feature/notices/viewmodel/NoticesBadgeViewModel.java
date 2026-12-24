package com.nexachat.feature.notices.viewmodel;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import javax.inject.Inject;
import com.nexachat.feature.notices.model.NoticesMapper;
import com.nexachat.feature.notices.repository.NoticesRepository;
/** Unread-notice count for the Profile row badge; failures stay silent. */
@HiltViewModel
public final class NoticesBadgeViewModel extends ViewModel {

    private final NoticesRepository repository;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final MutableLiveData<Integer> unreadCount = new MutableLiveData<>();
    private boolean inFlight;

    @Inject
    public NoticesBadgeViewModel(NoticesRepository repository) {
        this.repository = repository;
    }

    @NonNull public LiveData<Integer> getUnreadCount() {
        return unreadCount;
    }

    /** Refreshes the count; a failed read keeps the last known value. */
    public void refresh() {
        if (inFlight) {
            return;
        }
        inFlight = true;
        disposables.add(repository.listNotices()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(notices -> {
                    inFlight = false;
                    unreadCount.setValue(NoticesMapper.unreadCount(notices));
                }, error -> inFlight = false));
    }

    @Override protected void onCleared() {
        disposables.clear();
    }
}
