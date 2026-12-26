package com.nexachat.feature.streak.viewmodel;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import com.nexachat.core.common.Result;
import com.nexachat.data.repository.SettingsRepository;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.Objects;
import javax.inject.Inject;
/**
 * The streak-reminder, social-notification, and email-notification switches. The repository flips
 * values at once and rolls them back when the server rejects the change; a rollback is announced
 * through {@link #getUpdateFailed()}.
 */
@HiltViewModel
public final class StreakSettingsViewModel extends ViewModel {

    public enum ReminderState { LOADING, READY, FETCH_FAILED, SAVING }

    private final MutableLiveData<ReminderState> reminderState = new MutableLiveData<>();
    private final SettingsRepository settings;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final MutableLiveData<Boolean> reminders = new MutableLiveData<>(false);
    private final MutableLiveData<Boolean> socialNotifications = new MutableLiveData<>(false);
    private final MutableLiveData<Boolean> emailNotifications = new MutableLiveData<>(false);
    private final MutableLiveData<Boolean> updateFailed = new MutableLiveData<>();

    @Inject
    public StreakSettingsViewModel(@NonNull SettingsRepository settings) {
        this.settings = Objects.requireNonNull(settings, "settings");
        disposables.add(settings.getStreakReminders()
                .subscribeOn(Schedulers.io())
                .subscribe(reminders::postValue, error -> { }));
        disposables.add(settings.getSocialNotifications()
                .subscribeOn(Schedulers.io())
                .subscribe(socialNotifications::postValue, error -> { }));
        disposables.add(settings.getEmailNotifications()
                .subscribeOn(Schedulers.io())
                .subscribe(emailNotifications::postValue, error -> { }));
    }

    public LiveData<Boolean> getReminders() {
        return reminders;
    }

    public LiveData<Boolean> getSocialNotifications() {
        return socialNotifications;
    }

    public LiveData<Boolean> getEmailNotifications() {
        return emailNotifications;
    }

    /** True once after a change could not be saved; consume with {@link #onUpdateFailureShown()}. */
    public LiveData<Boolean> getUpdateFailed() {
        return updateFailed;
    }

    public LiveData<ReminderState> getReminderState() {
        return reminderState;
    }

    public void setReminders(boolean enabled) {
        reminderState.setValue(ReminderState.SAVING);
        disposables.add(settings.setStreakReminders(enabled)
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Failure<?>) {
                                updateFailed.postValue(true);
                            }
                            reminderState.postValue(ReminderState.READY);
                        },
                        error -> {
                            updateFailed.postValue(true);
                            reminderState.postValue(ReminderState.READY);
                        }));
    }

    public void setSocialNotifications(boolean enabled) {
        disposables.add(settings.setSocialNotifications(enabled)
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Failure<?>) {
                                updateFailed.postValue(true);
                            }
                        },
                        error -> updateFailed.postValue(true)));
    }

    public void setEmailNotifications(boolean enabled) {
        disposables.add(settings.setEmailNotifications(enabled)
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Failure<?>) {
                                updateFailed.postValue(true);
                            }
                        },
                        error -> updateFailed.postValue(true)));
    }

    /** Re-reads the server value, for example when the profile opens. */
    public void refresh() {
        reminderState.setValue(ReminderState.LOADING);
        disposables.add(settings.refreshSettings()
                .subscribeOn(Schedulers.io())
                .subscribe(result -> reminderState.postValue(result instanceof Result.Success<?>
                                ? ReminderState.READY : ReminderState.FETCH_FAILED),
                        error -> reminderState.postValue(ReminderState.FETCH_FAILED)));
    }

    public void onUpdateFailureShown() {
        updateFailed.setValue(null);
    }

    @Override
    protected void onCleared() {
        disposables.clear();
    }
}
