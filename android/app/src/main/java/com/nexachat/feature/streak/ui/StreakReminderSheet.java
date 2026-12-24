package com.nexachat.feature.streak.ui;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.ViewModelProvider;
import com.nexachat.R;
import com.nexachat.databinding.SheetStreakReminderBinding;
import com.nexachat.feature.streak.viewmodel.StreakSettingsViewModel.ReminderState;
import com.nexachat.feature.ui.ui.NexaBottomSheetFragment;
import com.nexachat.notification.service.StreakNotifications;
import dagger.hilt.android.AndroidEntryPoint;
import javax.inject.Inject;
import com.nexachat.feature.streak.viewmodel.StreakSettingsViewModel;
/** The same account-wide opt-in as Profile, reached from a direct chat's streak badge. */
@AndroidEntryPoint
public final class StreakReminderSheet extends NexaBottomSheetFragment {
    private static final String TAG = "streak_reminder_sheet";

    @Inject public StreakNotifications notifications;
    private SheetStreakReminderBinding binding;
    private boolean syncing;

    public static void showForChat(@NonNull FragmentManager manager) {
        if (!manager.isStateSaved() && manager.findFragmentByTag(TAG) == null) {
            new StreakReminderSheet().show(manager, TAG);
        }
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle state) {
        binding = SheetStreakReminderBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        applySheetInsets(view);
        var model = new ViewModelProvider(this).get(StreakSettingsViewModel.class);
        if (model.getReminderState().getValue() == null) model.refresh();

        binding.done.setOnClickListener(v -> dismiss());
        binding.retry.setOnClickListener(v -> model.refresh());
        binding.openSettings.setOnClickListener(v -> openNotificationSettings());
        // setChecked during a refresh or rollback must never write the setting back.
        binding.reminderSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (!syncing && button.isEnabled()) model.setReminders(checked);
        });
        model.getReminders().observe(getViewLifecycleOwner(), enabled -> {
            syncing = true;
            binding.reminderSwitch.setChecked(Boolean.TRUE.equals(enabled));
            syncing = false;
            updateDeviceWarning();
        });
        model.getReminderState().observe(getViewLifecycleOwner(), status -> {
            boolean saving = status == ReminderState.SAVING;
            boolean failed = status == ReminderState.FETCH_FAILED;
            setCancelable(!saving);
            binding.done.setEnabled(!saving);
            binding.reminderSwitch.setEnabled(status == ReminderState.READY);
            binding.progress.setVisibility(saving || status == ReminderState.LOADING ? View.VISIBLE : View.GONE);
            binding.retry.setVisibility(failed ? View.VISIBLE : View.GONE);
            if (failed) showError(R.string.streak_reminders_fetch_failed);
            else if (status != ReminderState.READY) binding.error.setVisibility(View.GONE);
            updateDeviceWarning();
        });
        model.getUpdateFailed().observe(getViewLifecycleOwner(), failed -> {
            if (Boolean.TRUE.equals(failed)) {
                showError(R.string.streak_reminders_update_failed);
                model.onUpdateFailureShown();
            }
        });
    }

    private void showError(int message) {
        binding.error.setText(message);
        binding.error.setVisibility(View.VISIBLE);
    }

    @Override
    public void onResume() {
        super.onResume();
        updateDeviceWarning();
    }

    private void updateDeviceWarning() {
        boolean blocked = binding.reminderSwitch.isEnabled()
                && binding.reminderSwitch.isChecked() && !notifications.isEnabled();
        binding.blocked.setVisibility(blocked ? View.VISIBLE : View.GONE);
        binding.openSettings.setVisibility(blocked ? View.VISIBLE : View.GONE);
    }

    private void openNotificationSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, requireContext().getPackageName()));
        } catch (ActivityNotFoundException | SecurityException ignored) {
            showError(R.string.error_generic);
        }
    }

    @Override
    public void onDestroyView() {
        binding = null;
        super.onDestroyView();
    }
}
