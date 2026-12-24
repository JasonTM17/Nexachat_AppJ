package com.nexachat.feature.profile.ui;

import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.nexachat.R;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.SafeNavigation;
import com.nexachat.core.network.dto.UserDto;
import com.nexachat.databinding.FragmentRecoveryEmailManageBinding;
import com.nexachat.feature.auth.model.ApiErrorText;
import com.nexachat.feature.ui.model.FormDialogs;
import dagger.hilt.android.AndroidEntryPoint;
import com.nexachat.feature.profile.model.RecoveryEmailManageUiRules;
import com.nexachat.feature.profile.viewmodel.RecoveryEmailManageViewModel;
@AndroidEntryPoint
public final class RecoveryEmailManageFragment extends Fragment {
    private FragmentRecoveryEmailManageBinding binding;
    private RecoveryEmailManageViewModel viewModel;
    private final com.nexachat.core.common.ViewDialogTracker dialogTracker =
            new com.nexachat.core.common.ViewDialogTracker();

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle state) {
        binding = FragmentRecoveryEmailManageBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        viewModel = new ViewModelProvider(this).get(RecoveryEmailManageViewModel.class);
        binding.recoveryEmailToolbar.setTitle(R.string.recovery_email_title);
        binding.recoveryEmailToolbar.setNavigationOnClickListener(
                v -> NavHostFragment.findNavController(this).navigateUp());
        binding.recoveryEmailChange.setOnClickListener(v -> navigateToForm());
        binding.recoveryEmailAdd.setOnClickListener(v -> navigateToForm());
        binding.recoveryEmailRemove.setOnClickListener(v -> confirmRemove());
        binding.recoveryEmailRetry.setOnClickListener(v -> viewModel.load());
        viewModel.getUiState().observe(getViewLifecycleOwner(), this::render);
    }

    private void navigateToForm() {
        SafeNavigation.navigateIfAt(
                this,
                R.id.recoveryEmailManageFragment,
                R.id.action_recoveryEmailManage_to_recoveryEmailForm);
    }

    private void confirmRemove() {
        RecoveryEmailManageViewModel.UiState current = viewModel.getUiState().getValue();
        UserDto user = current == null ? null : current.getUser();
        if (user != null && user.isPasswordSet()) {
            TextInputLayout layout = new TextInputLayout(
                    FormDialogs.dialogContext(requireContext()),
                    null,
                    com.google.android.material.R.attr.textInputStyle);
            layout.setHint(getString(R.string.auth_current_password_label));
            layout.setStartIconDrawable(R.drawable.ic_lock);
            layout.setStartIconTintList(ColorStateList.valueOf(MaterialColors.getColor(
                    layout, com.google.android.material.R.attr.colorOnSurfaceVariant)));
            layout.setEndIconMode(TextInputLayout.END_ICON_PASSWORD_TOGGLE);
            layout.setEndIconContentDescription(getString(R.string.cd_password_visibility));
            int pad = getResources().getDimensionPixelSize(R.dimen.space_md);
            layout.setPadding(pad, getResources().getDimensionPixelSize(R.dimen.space_sm), pad, 0);
            TextInputEditText input = new TextInputEditText(layout.getContext());
            input.setSaveEnabled(false);
            input.setSingleLine(true);
            Typeface bodyTypeface = input.getTypeface();
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            input.setTypeface(bodyTypeface);
            input.setAutofillHints(View.AUTOFILL_HINT_PASSWORD);
            input.setImeOptions(EditorInfo.IME_ACTION_DONE);
            layout.addView(input);

            AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.recovery_email_remove)
                    .setMessage(R.string.recovery_email_remove_confirm)
                    .setView(layout)
                    .setNegativeButton(R.string.action_cancel, null)
                    .setPositiveButton(R.string.recovery_email_remove, null)
                    .create();
            dialog.setOnShowListener(ignored -> {
                FormDialogs.resizeAboveIme(dialog);
                FormDialogs.markDestructive(dialog);
                android.widget.Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                positive.setOnClickListener(v -> {
                    String value = input.getText() == null ? "" : input.getText().toString();
                    if (value.isBlank()) {
                        layout.setError(getString(R.string.error_current_password_required));
                        return;
                    }
                    layout.setError(null);
                    dialog.dismiss();
                    viewModel.removeEmail(value);
                });
                input.setOnEditorActionListener((v, actionId, event) -> {
                    if (actionId == EditorInfo.IME_ACTION_DONE) {
                        positive.performClick();
                        return true;
                    }
                    return false;
                });
            });
            dialogTracker.track(dialog);
            dialog.show();
            return;
        }
        dialogTracker.track(FormDialogs.markDestructive(new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.recovery_email_remove)
                .setMessage(R.string.recovery_email_remove_confirm)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.recovery_email_remove, (dialog, which) -> viewModel.removeEmail())
                .show()));
    }

    private void render(RecoveryEmailManageViewModel.UiState state) {
        UserDto user = state.getUser();
        boolean initialLoading = RecoveryEmailManageUiRules.showInitialLoading(
                state.isLoading(), user, state.getError());
        boolean loadFailed = !state.isLoading() && user == null && state.getError() != null;
        boolean verified = user != null && user.hasVerifiedRecoveryEmail();

        if (loadFailed) {
            binding.recoveryEmailStatus.setText(R.string.recovery_email_load_failed);
            binding.recoveryEmailChange.setVisibility(View.GONE);
            binding.recoveryEmailRemove.setVisibility(View.GONE);
            binding.recoveryEmailAdd.setVisibility(View.GONE);
            binding.recoveryEmailRetry.setVisibility(View.VISIBLE);
        } else if (initialLoading) {
            binding.recoveryEmailStatus.setText(R.string.loading_status);
            binding.recoveryEmailChange.setVisibility(View.GONE);
            binding.recoveryEmailRemove.setVisibility(View.GONE);
            binding.recoveryEmailAdd.setVisibility(View.GONE);
            binding.recoveryEmailRetry.setVisibility(View.GONE);
        } else {
            binding.recoveryEmailStatus.setText(verified
                    ? getString(R.string.recovery_email_verified_status, user.getEmail())
                    : getString(R.string.recovery_email_none_status));
            binding.recoveryEmailChange.setVisibility(verified ? View.VISIBLE : View.GONE);
            binding.recoveryEmailRemove.setVisibility(verified ? View.VISIBLE : View.GONE);
            binding.recoveryEmailAdd.setVisibility(verified ? View.GONE : View.VISIBLE);
            binding.recoveryEmailRetry.setVisibility(View.GONE);
            binding.recoveryEmailAdd.setEnabled(!state.isLoading());
        }

        binding.recoveryEmailRemove.setEnabled(!state.isRemoving());
        binding.recoveryEmailChange.setEnabled(!state.isRemoving());

        ApiError error = state.getError();
        binding.recoveryEmailError.setVisibility(error == null ? View.GONE : View.VISIBLE);
        if (error != null) {
            binding.recoveryEmailError.setText(ApiErrorText.text(requireContext(), error));
        }
        if (state.isRemoveComplete()) {
            viewModel.consumeRemoveComplete();
            Bundle result = new Bundle();
            result.putBoolean(RecoveryEmailManageViewModel.RESULT_PROFILE_RELOAD, true);
            getParentFragmentManager().setFragmentResult(
                    RecoveryEmailManageViewModel.RESULT_PROFILE_RELOAD, result);
            NavHostFragment.findNavController(this).popBackStack(R.id.profileFragment, false);
        }
    }

    @Override
    public void onDestroyView() {
        dialogTracker.dismissAll();
        super.onDestroyView();
        binding = null;
    }
}
