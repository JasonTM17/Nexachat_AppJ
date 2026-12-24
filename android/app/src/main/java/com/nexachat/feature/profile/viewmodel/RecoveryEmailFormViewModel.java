package com.nexachat.feature.profile.viewmodel;

import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.SavedStateHandle;
import androidx.lifecycle.ViewModel;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.Unit;
import com.nexachat.core.network.dto.UserDto;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.data.support.RecoveryEmailReauthStore;
import com.nexachat.data.repository.RecoveryEmailRepository;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.Locale;
import java.util.Objects;
import java.util.function.UnaryOperator;
import javax.inject.Inject;
import com.nexachat.feature.profile.model.RecoveryEmailAddressValidator;
@HiltViewModel
public final class RecoveryEmailFormViewModel extends ViewModel {

    private static final String KEY_EMAIL_INPUT = "recovery_form_email";

    private final RecoveryEmailRepository repository;
    private final ContactsRepository contactsRepository;
    private final RecoveryEmailReauthStore reauthStore;
    private final SavedStateHandle savedState;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final MutableLiveData<UiState> mutableUiState = new MutableLiveData<>(new UiState());
    private UiState currentState = mutableUiState.getValue();

    @Inject
    public RecoveryEmailFormViewModel(
            RecoveryEmailRepository repository,
            ContactsRepository contactsRepository,
            RecoveryEmailReauthStore reauthStore,
            SavedStateHandle savedState) {
        this.repository = Objects.requireNonNull(repository);
        this.contactsRepository = Objects.requireNonNull(contactsRepository);
        this.reauthStore = Objects.requireNonNull(reauthStore);
        this.savedState = Objects.requireNonNull(savedState);
        String restored = savedState.get(KEY_EMAIL_INPUT);
        if (restored != null) {
            updateState(state -> state.withEmailInput(restored));
        }
        loadProfile();
    }

    public LiveData<UiState> getUiState() {
        return mutableUiState;
    }

    /**
     * Reads {@code passwordSet} from the account profile. When the profile cannot
     * be loaded the credential mode stays unknown and the form keeps the password
     * field visible and required; the server still enforces re-authentication.
     */
    private void loadProfile() {
        disposables.add(contactsRepository.getMe()
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Success<?> success) {
                                UserDto user = (UserDto) success.getValue();
                                Boolean passwordSet = user.getPasswordSet();
                                updateState(state -> state.withPasswordSet(passwordSet));
                            }
                        },
                        error -> {
                            // Keep credential mode unknown; never block on a failed profile read.
                        }));
    }

    public void onEmailChanged(@Nullable String value) {
        String next = value == null ? "" : value;
        savedState.set(KEY_EMAIL_INPUT, next);
        updateState(state -> state
                .withEmailInput(next)
                .withEmailInvalid(false)
                .withError(null)
                .withCodeSent(false));
    }

    public void onPasswordChanged(@Nullable String value) {
        String next = value == null ? "" : value;
        updateState(state -> state
                .withPasswordInput(next)
                .withPasswordMissing(false)
                .withError(null));
    }

    public void sendCode() {
        sendCode(null);
    }

    public void sendCode(@Nullable java.util.function.Function<String,
            io.reactivex.rxjava3.core.Single<String>> acquireGoogleToken) {
        UiState state = currentState();
        if (state.isSending()) {
            return;
        }
        String email = state.getEmailInput().trim();
        if (!RecoveryEmailAddressValidator.isValid(email)) {
            updateState(current -> current.withEmailInvalid(true));
            return;
        }
        if (state.isPasswordless() && acquireGoogleToken == null) {
            updateState(current -> current.withError(ApiError.ReauthRequired.INSTANCE));
            return;
        }
        String password = state.getPasswordInput();
        if (!state.isPasswordless() && password.isEmpty()) {
            updateState(current -> current.withPasswordMissing(true).withError(null));
            return;
        }
        final String submittedEmail = email.trim().toLowerCase(Locale.ROOT);
        final String submittedPassword = state.isPasswordless() ? null : password;
        updateState(current -> current
                .withSending(true)
                .withError(null)
                .withCodeSent(false)
                .withEmailInvalid(false)
                .withPasswordMissing(false));
        var request = state.isPasswordless()
                ? repository.requestWithGoogle(email, acquireGoogleToken)
                : repository.requestVerificationCode(email, password);
        disposables.add(request
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> updateState(current -> {
                            if (result instanceof Result.Success<?>) {
                                String currentInput = current.getEmailInput().trim().toLowerCase(Locale.ROOT);
                                if (!submittedEmail.equals(currentInput)) {
                                    return current.withSending(false);
                                }
                                reauthStore.remember(submittedPassword);
                                return current.withSending(false)
                                        .withPendingEmail(submittedEmail)
                                        .withCodeSent(true)
                                        .withPasswordInput("")
                                        .withPasswordMissing(false);
                            }
                            ApiError error = ((Result.Failure<Unit>) result).getError();
                            boolean passwordless = error instanceof ApiError.ReauthRequired;
                            return current.withSending(false)
                                    .withError(error)
                                    .withPasswordSet(passwordless ? Boolean.FALSE : current.getPasswordSet());
                        }),
                        error -> updateState(current -> current.withSending(false).withError(
                                new ApiError.Network(error.getMessage())))));
    }

    public void consumeCodeSent() {
        updateState(state -> state.withCodeSent(false));
    }

    private synchronized UiState currentState() {
        return currentState;
    }

    private synchronized void updateState(UnaryOperator<UiState> reducer) {
        currentState = Objects.requireNonNull(reducer.apply(currentState), "state");
        mutableUiState.postValue(currentState);
    }

    @Override
    protected void onCleared() {
        if (currentState.getPasswordInput().isEmpty()) {
            reauthStore.clear();
        }
        disposables.clear();
    }

    public static final class UiState {
        private final String emailInput;
        @Nullable private final String pendingEmail;
        private final boolean emailInvalid;
        private final boolean sending;
        @Nullable private final ApiError error;
        private final boolean codeSent;
        private final String passwordInput;
        private final boolean passwordMissing;
        @Nullable private final Boolean passwordSet;

        public UiState() {
            emailInput = "";
            pendingEmail = null;
            emailInvalid = false;
            sending = false;
            error = null;
            codeSent = false;
            passwordInput = "";
            passwordMissing = false;
            passwordSet = null;
        }

        private UiState(
                String emailInput,
                @Nullable String pendingEmail,
                boolean emailInvalid,
                boolean sending,
                @Nullable ApiError error,
                boolean codeSent,
                String passwordInput,
                boolean passwordMissing,
                @Nullable Boolean passwordSet) {
            this.emailInput = emailInput;
            this.pendingEmail = pendingEmail;
            this.emailInvalid = emailInvalid;
            this.sending = sending;
            this.error = error;
            this.codeSent = codeSent;
            this.passwordInput = passwordInput;
            this.passwordMissing = passwordMissing;
            this.passwordSet = passwordSet;
        }

        public String getEmailInput() {
            return emailInput;
        }

        @Nullable
        public String getPendingEmail() {
            return pendingEmail;
        }

        public boolean isEmailInvalid() {
            return emailInvalid;
        }

        public boolean isSending() {
            return sending;
        }

        @Nullable
        public ApiError getError() {
            return error;
        }

        public boolean isCodeSent() {
            return codeSent;
        }

        public String getPasswordInput() {
            return passwordInput;
        }

        public boolean isPasswordMissing() {
            return passwordMissing;
        }

        @Nullable
        public Boolean getPasswordSet() {
            return passwordSet;
        }

        /** Unknown credential mode is treated as password-protected. */
        public boolean isPasswordRequired() {
            return !Boolean.FALSE.equals(passwordSet);
        }

        /** Profile confirmed the account has no password. */
        public boolean isPasswordless() {
            return Boolean.FALSE.equals(passwordSet);
        }

        public UiState withEmailInput(String value) {
            return new UiState(value, pendingEmail, emailInvalid, sending, error, codeSent,
                    passwordInput, passwordMissing, passwordSet);
        }

        public UiState withPendingEmail(@Nullable String value) {
            return new UiState(emailInput, value, emailInvalid, sending, error, codeSent,
                    passwordInput, passwordMissing, passwordSet);
        }

        public UiState withEmailInvalid(boolean value) {
            return new UiState(emailInput, pendingEmail, value, sending, error, codeSent,
                    passwordInput, passwordMissing, passwordSet);
        }

        public UiState withSending(boolean value) {
            return new UiState(emailInput, pendingEmail, emailInvalid, value, error, codeSent,
                    passwordInput, passwordMissing, passwordSet);
        }

        public UiState withError(@Nullable ApiError value) {
            return new UiState(emailInput, pendingEmail, emailInvalid, sending, value, codeSent,
                    passwordInput, passwordMissing, passwordSet);
        }

        public UiState withCodeSent(boolean value) {
            return new UiState(emailInput, pendingEmail, emailInvalid, sending, error, value,
                    passwordInput, passwordMissing, passwordSet);
        }

        public UiState withPasswordInput(String value) {
            return new UiState(emailInput, pendingEmail, emailInvalid, sending, error, codeSent,
                    value, passwordMissing, passwordSet);
        }

        public UiState withPasswordMissing(boolean value) {
            return new UiState(emailInput, pendingEmail, emailInvalid, sending, error, codeSent,
                    passwordInput, value, passwordSet);
        }

        public UiState withPasswordSet(@Nullable Boolean value) {
            return new UiState(emailInput, pendingEmail, emailInvalid, sending, error, codeSent,
                    passwordInput, passwordMissing, value);
        }
    }
}
