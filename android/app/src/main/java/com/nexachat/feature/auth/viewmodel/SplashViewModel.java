package com.nexachat.feature.auth.viewmodel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.data.repository.AuthRepository;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.Objects;
import javax.inject.Inject;
import com.nexachat.feature.auth.model.SplashNavEvent;
import com.nexachat.feature.auth.model.SplashSession;
/** Session restore behind SplashScreen; emits exactly one navigation destination. */
@HiltViewModel
public final class SplashViewModel extends ViewModel {

    private final CompositeDisposable disposables = new CompositeDisposable();
    private final OneShotLiveData<SplashNavEvent> navEvents = new OneShotLiveData<>();
    private final MutableLiveData<Boolean> serverStarting = new MutableLiveData<>(false);
    @Nullable private SplashNavEvent deferredNav;

    @Inject
    public SplashViewModel(TokenStore tokenStore, AuthRepository authRepository) {
        Objects.requireNonNull(tokenStore, "tokenStore");
        Objects.requireNonNull(authRepository, "authRepository");
        Flowable<Boolean> wakeState = authRepository.getServerWakeState();
        if (wakeState != null) {
            disposables.add(wakeState.subscribe(
                    serverStarting::postValue,
                    ignored -> serverStarting.postValue(false)));
        }

        disposables.add(SplashSession.restoreDestination(
                        tokenStore.getHasValidRefresh().first(false),
                        tokenStore.hasStoredRefreshCredential(),
                        Single.defer(authRepository::refresh))
                .subscribeOn(Schedulers.io())
                .subscribe(
                        navEvents::postValue,
                        error -> navEvents.postValue(new SplashNavEvent.ToLogin(false))));
    }

    @NonNull
    public LiveData<SplashNavEvent> getNavEvents() {
        return navEvents;
    }

    @NonNull
    public LiveData<Boolean> getServerStarting() {
        return serverStarting;
    }

    public void deferNav(@Nullable SplashNavEvent event) {
        deferredNav = event;
    }

    @Nullable
    public SplashNavEvent takeDeferredNav() {
        SplashNavEvent event = deferredNav;
        deferredNav = null;
        return event;
    }

    @Override
    protected void onCleared() {
        disposables.clear();
    }
}
