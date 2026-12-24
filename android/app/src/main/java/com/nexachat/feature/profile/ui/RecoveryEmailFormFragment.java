package com.nexachat.feature.profile.ui;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import com.nexachat.R;
import com.nexachat.core.common.ApiError;
import com.nexachat.databinding.FragmentRecoveryEmailFormBinding;
import com.nexachat.feature.auth.model.ApiErrorText;
import com.nexachat.feature.auth.ui.AuthLoadingOverlay;
import dagger.hilt.android.AndroidEntryPoint;
import com.nexachat.feature.profile.viewmodel.RecoveryEmailFormViewModel;
import com.nexachat.feature.profile.viewmodel.RecoveryEmailOtpViewModel;
@AndroidEntryPoint
public final class RecoveryEmailFormFragment extends Fragment {
    private FragmentRecoveryEmailFormBinding binding;
    private RecoveryEmailFormViewModel viewModel;
    private boolean rendering;
    @javax.inject.Inject public com.nexachat.core.auth.GoogleSignInClient google;
    private android.os.CancellationSignal credentialSignal;

    private void sendCode() {
        if (!google.isConfigured()) {
            viewModel.sendCode();
            return;
        }
        android.os.CancellationSignal signal = new android.os.CancellationSignal();
        credentialSignal = signal;
        var host = new java.lang.ref.WeakReference<>(requireActivity());
        var client = google;
        viewModel.sendCode(nonce -> io.reactivex.rxjava3.core.Single.defer(() -> {
            var activity = host.get();
            if (activity == null || signal.isCanceled()) {
                return io.reactivex.rxjava3.core.Single.<String>error(new IllegalStateException());
            }
            return client.idToken(activity, nonce, signal);
        }).subscribeOn(io.reactivex.rxjava3.android.schedulers.AndroidSchedulers.mainThread()));
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle state) {
        binding = FragmentRecoveryEmailFormBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        viewModel = new ViewModelProvider(this).get(RecoveryEmailFormViewModel.class);
        binding.recoveryFormToolbar.setTitle(R.string.recovery_email_title);
        binding.recoveryFormToolbar.setNavigationOnClickListener(
                v -> NavHostFragment.findNavController(this).navigateUp());
        binding.recoveryFormEmailInput.addTextChangedListener(new EmailTextWatcher());
        binding.recoveryFormEmailInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_NEXT
                    && binding.recoveryFormPasswordLayout.getVisibility() == View.VISIBLE) {
                binding.recoveryFormPasswordInput.requestFocus();
                return true;
            }
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                sendCode();
                return true;
            }
            return false;
        });
        binding.recoveryFormPasswordInput.addTextChangedListener(new PasswordTextWatcher());
        binding.recoveryFormPasswordInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                sendCode();
                return true;
            }
            return false;
        });
        binding.recoveryFormSend.setOnClickListener(v -> sendCode());
        if (binding.recoveryFormLoading.getContentDescription() == null) {
            binding.recoveryFormLoading.setContentDescription(
                    getString(AuthLoadingOverlay.contentDescriptionResId()));
        }
        viewModel.getUiState().observe(getViewLifecycleOwner(), this::render);
    }

    private void render(RecoveryEmailFormViewModel.UiState state) {
        rendering = true;
        if (!binding.recoveryFormEmailInput.getText().toString().equals(state.getEmailInput())) {
            binding.recoveryFormEmailInput.setText(state.getEmailInput());
            binding.recoveryFormEmailInput.setSelection(state.getEmailInput().length());
        }
        if (!binding.recoveryFormPasswordInput.getText().toString().equals(state.getPasswordInput())) {
            binding.recoveryFormPasswordInput.setText(state.getPasswordInput());
            binding.recoveryFormPasswordInput.setSelection(state.getPasswordInput().length());
        }
        boolean passwordless = state.isPasswordless();
        binding.recoveryFormPasswordLayout.setVisibility(passwordless ? View.GONE : View.VISIBLE);
        binding.recoveryFormEmailInput.setImeOptions(passwordless
                ? EditorInfo.IME_ACTION_DONE
                : EditorInfo.IME_ACTION_NEXT);
        binding.recoveryFormEmailLayout.setError(state.isEmailInvalid()
                ? getString(R.string.recovery_email_invalid)
                : null);
        binding.recoveryFormPasswordLayout.setError(state.isPasswordMissing()
                ? getString(R.string.recovery_email_password_required)
                : null);
        binding.recoveryFormEmailInput.setEnabled(!state.isSending());
        binding.recoveryFormPasswordInput.setEnabled(!state.isSending() && !passwordless);
        binding.recoveryFormSend.setEnabled(!state.isSending() && (!passwordless || google.isConfigured()));
        binding.recoveryFormSend.setText(passwordless
                ? R.string.recovery_email_google : R.string.recovery_email_send_code);
        ApiError error = state.getError();
        if (error != null) {
            binding.recoveryFormError.setVisibility(View.VISIBLE);
            binding.recoveryFormError.setText(ApiErrorText.text(requireContext(), error));
        } else if (passwordless && !google.isConfigured()) {
            binding.recoveryFormError.setVisibility(View.VISIBLE);
            binding.recoveryFormError.setText(R.string.error_reauth_required);
        } else {
            binding.recoveryFormError.setVisibility(View.GONE);
        }
        binding.recoveryFormLoading.setVisibility(
                state.isSending() ? View.VISIBLE : View.GONE);
        if (state.isCodeSent() && state.getPendingEmail() != null) {
            viewModel.consumeCodeSent();
            Bundle args = new Bundle();
            args.putString(RecoveryEmailOtpViewModel.ARG_EMAIL, state.getPendingEmail());
            NavHostFragment.findNavController(this)
                    .navigate(R.id.action_recoveryEmailForm_to_recoveryEmailOtp, args);
        }
        rendering = false;
    }

    @Override
    public void onDestroyView() {
        if (credentialSignal != null) {
            credentialSignal.cancel();
            credentialSignal = null;
        }
        super.onDestroyView();
        binding = null;
    }

    private final class EmailTextWatcher implements TextWatcher {
        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {
        }

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {
            if (!rendering) {
                viewModel.onEmailChanged(s.toString());
            }
        }

        @Override
        public void afterTextChanged(Editable e) {
        }
    }

    private final class PasswordTextWatcher implements TextWatcher {
        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {
        }

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {
            if (!rendering) {
                viewModel.onPasswordChanged(s.toString());
            }
        }

        @Override
        public void afterTextChanged(Editable e) {
        }
    }
}
