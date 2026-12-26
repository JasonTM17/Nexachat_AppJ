package com.nexachat.feature.streak.viewmodel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.Unit;
import com.nexachat.data.repository.SettingsRepository;
import com.nexachat.feature.streak.viewmodel.StreakSettingsViewModel.ReminderState;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.SingleSubject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
public final class StreakSettingsViewModelTest {
    @Rule public final InstantTaskExecutorRule instant = new InstantTaskExecutorRule();
    private final SettingsRepository settings = mock(SettingsRepository.class);
    private final BehaviorProcessor<Boolean> reminders = BehaviorProcessor.createDefault(false);
    private final BehaviorProcessor<Boolean> emailNotifications = BehaviorProcessor.createDefault(false);
    private StreakSettingsViewModel model;

    @Before public void setup() {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        when(settings.getStreakReminders()).thenReturn(reminders);
        when(settings.getSocialNotifications()).thenReturn(Flowable.just(false));
        when(settings.getEmailNotifications()).thenReturn(emailNotifications);
        model = new StreakSettingsViewModel(settings);
    }

    @After public void cleanup() {
        try {
            if (model != null) {
                model.onCleared();
            }
        } finally {
            RxJavaPlugins.reset();
        }
    }

    @Test public void openingAndRetryingNeverOptIn() {
        SingleSubject<Result<Unit>> fetch = SingleSubject.create();
        when(settings.refreshSettings()).thenReturn(fetch);
        model.refresh();
        assertEquals(ReminderState.LOADING, model.getReminderState().getValue());
        fetch.onSuccess(Result.failure(new ApiError.Unknown()));
        assertEquals(ReminderState.FETCH_FAILED, model.getReminderState().getValue());
        when(settings.refreshSettings()).thenReturn(Single.just(new Result.Success<>(Unit.INSTANCE)));
        reminders.onNext(true);
        model.refresh();
        assertEquals(ReminderState.READY, model.getReminderState().getValue());
        assertEquals(Boolean.TRUE, model.getReminders().getValue());
        verify(settings, never()).setStreakReminders(anyBoolean());
    }

    @Test public void savingShowsPendingStateAndReportsRejectionOnce() {
        SingleSubject<Result<Unit>> save = SingleSubject.create();
        when(settings.setStreakReminders(true)).thenReturn(save);
        model.setReminders(true);
        reminders.onNext(true);
        assertEquals(ReminderState.SAVING, model.getReminderState().getValue());
        reminders.onNext(false);
        save.onSuccess(Result.failure(new ApiError.Unknown()));
        assertEquals(ReminderState.READY, model.getReminderState().getValue());
        assertEquals(Boolean.FALSE, model.getReminders().getValue());
        assertEquals(Boolean.TRUE, model.getUpdateFailed().getValue());
        model.onUpdateFailureShown();
        assertNull(model.getUpdateFailed().getValue());
        verify(settings).setStreakReminders(true);
    }

    @Test public void savingEmailNotificationsDelegatesAndReportsRejectionOnce() {
        assertEquals(Boolean.FALSE, model.getEmailNotifications().getValue());
        SingleSubject<Result<Unit>> save = SingleSubject.create();
        when(settings.setEmailNotifications(true)).thenReturn(save);
        model.setEmailNotifications(true);
        emailNotifications.onNext(true);
        assertEquals(Boolean.TRUE, model.getEmailNotifications().getValue());
        emailNotifications.onNext(false);
        save.onSuccess(Result.failure(new ApiError.Unknown()));
        assertEquals(Boolean.FALSE, model.getEmailNotifications().getValue());
        assertEquals(Boolean.TRUE, model.getUpdateFailed().getValue());
        model.onUpdateFailureShown();
        assertNull(model.getUpdateFailed().getValue());
        verify(settings).setEmailNotifications(true);
    }
}
