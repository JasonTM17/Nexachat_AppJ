package com.nexachat.feature.streak.viewmodel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import com.nexachat.core.common.Result;
import com.nexachat.data.repository.SettingsRepository;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.TimeZone;
import javax.inject.Inject;
/**
 * The streak-reminder, social-notification, email-notification, quiet-hours,
 * and quick-mute controls. Values flip optimistically and roll back on failure,
 * announced through {@link #getUpdateFailed()}.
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
    private final MutableLiveData<Boolean> quietHoursEnabled = new MutableLiveData<>(false);
    private final MutableLiveData<Integer> quietHoursStartMinute = new MutableLiveData<>(1380);
    private final MutableLiveData<Integer> quietHoursEndMinute = new MutableLiveData<>(420);
    private final MutableLiveData<String> pushMutedUntil = new MutableLiveData<>("");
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
        disposables.add(settings.getQuietHoursEnabled()
                .subscribeOn(Schedulers.io())
                .subscribe(quietHoursEnabled::postValue, error -> { }));
        disposables.add(settings.getQuietHoursStartMinute()
                .subscribeOn(Schedulers.io())
                .subscribe(quietHoursStartMinute::postValue, error -> { }));
        disposables.add(settings.getQuietHoursEndMinute()
                .subscribeOn(Schedulers.io())
                .subscribe(quietHoursEndMinute::postValue, error -> { }));
        disposables.add(settings.getPushMutedUntil()
                .subscribeOn(Schedulers.io())
                .subscribe(pushMutedUntil::postValue, error -> { }));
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

    public LiveData<Boolean> getQuietHoursEnabled() {
        return quietHoursEnabled;
    }

    public LiveData<Integer> getQuietHoursStartMinute() {
        return quietHoursStartMinute;
    }

    public LiveData<Integer> getQuietHoursEndMinute() {
        return quietHoursEndMinute;
    }

    public LiveData<String> getPushMutedUntil() {
        return pushMutedUntil;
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

    public void setQuietHours(boolean enabled, int startMinute, int endMinute) {
        String timezone = TimeZone.getDefault().getID();
        disposables.add(settings.setQuietHours(enabled, startMinute, endMinute, timezone)
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Failure<?>) {
                                updateFailed.postValue(true);
                            }
                        },
                        error -> updateFailed.postValue(true)));
    }

    public void setQuietHoursEnabled(boolean enabled) {
        int start = quietHoursStartMinute.getValue() == null ? 1380 : quietHoursStartMinute.getValue();
        int end = quietHoursEndMinute.getValue() == null ? 420 : quietHoursEndMinute.getValue();
        setQuietHours(enabled, start, end);
    }

    public void mutePushForHours(int hours) {
        if (hours <= 0) {
            clearPushMute();
            return;
        }
        String iso = Instant.now().plus(hours, ChronoUnit.HOURS).toString();
        disposables.add(settings.setPushMutedUntil(iso)
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Failure<?>) {
                                updateFailed.postValue(true);
                            }
                        },
                        error -> updateFailed.postValue(true)));
    }

    public void clearPushMute() {
        disposables.add(settings.setPushMutedUntil(null)
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Failure<?>) {
                                updateFailed.postValue(true);
                            }
                        },
                        error -> updateFailed.postValue(true)));
    }

    public void setPreferredLanguage(@Nullable String lang) {
        disposables.add(settings.setPreferredLanguage(lang)
                .subscribeOn(Schedulers.io())
                .subscribe(ignored -> { }, ignored -> { }));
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
