package com.nexachat.feature.auth.ui;

import android.graphics.Rect;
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
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.common.SafeNavigation;
import com.nexachat.databinding.FragmentLoginBinding;
import dagger.hilt.android.AndroidEntryPoint;
import javax.inject.Inject;
import com.nexachat.feature.auth.model.AuthFieldValidators;
import com.nexachat.feature.auth.model.GoogleAuthErrors;
import com.nexachat.feature.auth.model.LoginErrorBannerState;
import com.nexachat.feature.auth.model.LoginNotice;
import com.nexachat.feature.auth.service.AuthNav;
import com.nexachat.feature.auth.viewmodel.AuthViewModel;
import com.nexachat.feature.auth.viewmodel.ForgotPasswordViewModel;
@AndroidEntryPoint
public final class LoginFragment extends Fragment {
    @Inject public LoginNotice loginNotice;

    private FragmentLoginBinding binding;
    private AuthViewModel viewModel;
    private boolean rendering;
    private boolean sessionExpired;
    private boolean serverStarting;
    private boolean invalidIdentifierDisplayed;
    @Nullable private Integer persistedNoticeResId;
    @Nullable private android.os.CancellationSignal googleSignInCancelSignal;
    private static final String STATE_NOTICE_RES_ID = "loginNoticeResId";
    private static final String STATE_INVALID_IDENTIFIER = "invalidIdentifierDisplayed";

    @Nullable @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentLoginBinding.inflate(inflater, container, false);
        if (state != null) {
            invalidIdentifierDisplayed = state.getBoolean(STATE_INVALID_IDENTIFIER);
        }
        return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        viewModel = new ViewModelProvider(this).get(AuthViewModel.class);
        sessionExpired = getArguments() != null
                && getArguments().getBoolean("showSessionExpired", false);
        binding.phoneInput.addTextChangedListener(watcher(value -> {
            invalidIdentifierDisplayed = false;
            viewModel.onPhoneChange(value);
        }));
        binding.passwordInput.addTextChangedListener(watcher(viewModel::onPasswordChange));
        binding.passwordInput.setOnEditorActionListener((v, action, event) -> { if (action == EditorInfo.IME_ACTION_DONE) { submit(); return true; } return false; });
        binding.primaryAction.setText(R.string.action_sign_in);
        binding.primaryAction.setOnClickListener(v -> submit());
        int googleVisibility = viewModel.isGoogleSignInAvailable() ? View.VISIBLE : View.GONE;
        binding.googleSignIn.setVisibility(googleVisibility);
        binding.authOrDivider.getRoot().setVisibility(googleVisibility);
        binding.googleSignIn.setOnClickListener(v -> viewModel.requestGoogleSignIn());
        if (googleVisibility == View.VISIBLE) {
            viewModel.prefetchGoogleSignInNonce();
        }
        View.OnClickListener openRegister = v -> SafeNavigation.navigateIfAt(
                this,
                R.id.loginFragment,
                R.id.registerFragment,
                AuthNav.returnArgs(getArguments()),
                AuthNav.authTabSwitchOptions());
        binding.authModeRegister.setOnClickListener(openRegister);
        // Report this screen's mode as checked to accessibility; clicks never
        // toggle it back off (toggleCheckedStateOnClick is off in the layout).
        binding.authModeLogin.setChecked(true);
        if (binding.loadingState.getContentDescription() == null) {
            binding.loadingState.setContentDescription(
                    getString(AuthLoadingOverlay.contentDescriptionResId()));
        }
        binding.forgotPasswordAction.setOnClickListener(v -> {
            String typed = binding.phoneInput.getText() == null
                    ? "" : binding.phoneInput.getText().toString();
            Bundle args = new Bundle();
            args.putString(ForgotPasswordViewModel.ARG_PREFILL_PHONE, typed);
            SafeNavigation.navigateIfAt(
                    this, R.id.loginFragment, R.id.forgotPasswordFragment, args);
        });
        getParentFragmentManager().setFragmentResultListener(
                ForgotPasswordViewModel.RESULT_PASSWORD_CHANGED,
                getViewLifecycleOwner(),
                (key, bundle) -> Snackbar.make(
                                binding.getRoot(), R.string.forgot_password_changed, Snackbar.LENGTH_LONG)
                        .show());
        viewModel.getUiState().observe(getViewLifecycleOwner(), this::render);
        viewModel.getServerStarting().observe(getViewLifecycleOwner(), starting -> {
            serverStarting = Boolean.TRUE.equals(starting);
            AuthViewModel.UiState current = viewModel.getUiState().getValue();
            if (current != null) render(current);
        });
        if (state != null && state.containsKey(STATE_NOTICE_RES_ID)) {
            persistedNoticeResId = state.getInt(STATE_NOTICE_RES_ID);
        }
        if (persistedNoticeResId == null) {
            persistedNoticeResId = loginNotice.consume();
        }
        if (persistedNoticeResId != null) {
            binding.noticeBanner.setText(persistedNoticeResId);
            binding.noticeBanner.setVisibility(View.VISIBLE);
        }
        viewModel.getGoogleSignInNonces().observe(getViewLifecycleOwner(), nonce -> {
            if (nonce == null || !isAdded()) {
                return;
            }
            cancelGoogleSignInSignal();
            googleSignInCancelSignal = new android.os.CancellationSignal();
            viewModel.completeGoogleSignIn(requireActivity(), nonce, googleSignInCancelSignal);
        });
        viewModel.getEvents().observe(getViewLifecycleOwner(), this::onAuthEvent);
        if (viewModel.hasPendingCompleteProfile()) {
            navigateToCompleteProfile();
        }
    }

    private void onAuthEvent(AuthViewModel.Event event) {
        if (event == AuthViewModel.Event.CompleteProfile) {
            navigateToCompleteProfile();
            return;
        }
        if (event == AuthViewModel.Event.LoggedIn) {
            AuthNav.openSignedIn(NavHostFragment.findNavController(this), getArguments());
        }
    }

    private void navigateToCompleteProfile() {
        if (!viewModel.onCompleteProfileNavigationHandled()) {
            return;
        }
        SafeNavigation.navigateIfAt(
                this,
                R.id.loginFragment,
                R.id.completeProfileFragment,
                AuthNav.returnArgs(getArguments()),
                AuthNav.signedInOptions());
    }

    private TextWatcher watcher(java.util.function.Consumer<String> change) { return new TextWatcher() {
        @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
        @Override public void onTextChanged(CharSequence s, int start, int before, int count) { if (!rendering) change.accept(s.toString()); }
        @Override public void afterTextChanged(Editable s) {}
    }; }

    private void submit() {
        String identifier = AuthFieldValidators.normalizeLoginIdentifier(binding.phoneInput.getText().toString());
        invalidIdentifierDisplayed = !identifier.isEmpty() && !AuthFieldValidators.isLoginIdentifier(identifier);
        if (invalidIdentifierDisplayed) {
            binding.phoneLayout.setError(getString(R.string.error_login_identifier_invalid));
            revealField(binding.phoneLayout, binding.phoneInput);
            return;
        }
        // Let the shared form validation report both required fields on an empty submission.
        viewModel.onPhoneChange(identifier);
        viewModel.login();
        if (identifier.isEmpty()) {
            revealField(binding.phoneLayout, binding.phoneInput);
        } else if (binding.passwordInput.length() < AuthViewModel.MIN_PASSWORD_LENGTH) {
            revealField(binding.passwordLayout, binding.passwordInput);
        }
    }

    /**
     * Focuses a field whose validation just failed and scrolls the whole
     * layout (including any error line that grew) into view after the IME has
     * had time to resize the window.
     */
    private void revealField(@NonNull View container, @NonNull View field) {
        field.requestFocus();
        field.postDelayed(() -> {
            if (binding == null) {
                return;
            }
            Rect bounds = new Rect();
            container.getDrawingRect(bounds);
            container.requestRectangleOnScreen(bounds, true);
        }, 250);
    }

    private void render(AuthViewModel.UiState state) {
        rendering = true;
        if (!binding.phoneInput.getText().toString().equals(state.getPhone())) binding.phoneInput.setText(state.getPhone());
        if (!binding.passwordInput.getText().toString().equals(state.getPassword())) binding.passwordInput.setText(state.getPassword());
        if (state.getPhoneError()) {
            binding.phoneLayout.setError(getString(R.string.error_login_identifier_required));
        } else if (invalidIdentifierDisplayed) {
            binding.phoneLayout.setError(getString(R.string.error_login_identifier_invalid));
        } else {
            binding.phoneLayout.setError(null);
        }
        binding.passwordLayout.setError(state.getPasswordError() ? getString(R.string.error_password_short) : null);
        boolean googleEmailInUse = GoogleAuthErrors.isGoogleEmailInUse(state.getError());
        binding.googleEmailInUseError.getRoot().setVisibility(
                googleEmailInUse ? View.VISIBLE : View.GONE);
        LoginErrorBannerState banner = LoginErrorBannerState.resolve(
                sessionExpired, state.getError(), serverStarting, state.getLoading());
        binding.errorBanner.setVisibility(banner.isVisible() ? View.VISIBLE : View.GONE);
        if (banner.isVisible()) {
            binding.errorBanner.setText(banner.getMessageRes());
        }
        if (persistedNoticeResId != null) {
            binding.noticeBanner.setText(persistedNoticeResId);
            binding.noticeBanner.setVisibility(View.VISIBLE);
        }
        boolean notLoading = !state.getLoading();
        binding.phoneInput.setEnabled(notLoading);
        binding.passwordInput.setEnabled(notLoading);
        binding.primaryAction.setEnabled(notLoading);
        binding.googleSignIn.setEnabled(notLoading);
        binding.forgotPasswordAction.setEnabled(notLoading);
        binding.authModeRegister.setEnabled(notLoading);
        binding.loadingState.setLabel(
                state.getLoading() && serverStarting ? getString(R.string.server_starting) : null);
        binding.loadingState.setVisibility(state.getLoading() ? View.VISIBLE : View.GONE);
        binding.primaryAction.setText(R.string.action_sign_in);
        rendering = false;
    }

    private void cancelGoogleSignInSignal() {
        if (googleSignInCancelSignal != null) {
            googleSignInCancelSignal.cancel();
            googleSignInCancelSignal = null;
        }
    }

    @Override
    public void onStop() {
        cancelGoogleSignInSignal();
        super.onStop();
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (persistedNoticeResId != null) {
            outState.putInt(STATE_NOTICE_RES_ID, persistedNoticeResId);
        }
        outState.putBoolean(STATE_INVALID_IDENTIFIER, invalidIdentifierDisplayed);
    }

    @Override public void onDestroyView() {
        cancelGoogleSignInSignal();
        super.onDestroyView();
        binding = null;
    }
}
