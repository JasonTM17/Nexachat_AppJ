package com.nexachat.feature.profile.viewmodel;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.lifecycle.SavedStateHandle;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.Unit;
import com.nexachat.core.network.dto.UserDto;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.data.support.RecoveryEmailReauthStore;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.SingleSubject;
import java.util.Set;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
public final class RecoveryEmailFormViewModelTest {

    @Rule public final InstantTaskExecutorRule task = new InstantTaskExecutorRule();

    private com.nexachat.data.repository.RecoveryEmailRepository repository;
    private ContactsRepository contactsRepository;
    private RecoveryEmailReauthStore reauthStore;

    @Before
    public void setUp() {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        repository = mock(com.nexachat.data.repository.RecoveryEmailRepository.class);
        contactsRepository = mock(ContactsRepository.class);
        reauthStore = new RecoveryEmailReauthStore();
        stubProfile(new UserDto("u1", "+1", "Demo", null, null, null, true));
    }

    @After
    public void tearDown() {
        RxJavaPlugins.reset();
    }

    private void stubProfile(UserDto user) {
        when(contactsRepository.getMe())
                .thenReturn(Single.just(new Result.Success<>(user)));
    }

    private RecoveryEmailFormViewModel createViewModel() {
        return createViewModel(new SavedStateHandle());
    }

    private RecoveryEmailFormViewModel createViewModel(SavedStateHandle handle) {
        return new RecoveryEmailFormViewModel(repository, contactsRepository, reauthStore, handle);
    }

    private RecoveryEmailFormViewModel viewModelWithEmailAndPassword() {
        RecoveryEmailFormViewModel viewModel = createViewModel();
        viewModel.onEmailChanged("user@test.com");
        viewModel.onPasswordChanged("current-secret");
        return viewModel;
    }

    @Test
    public void invalidEmailDoesNotCallApi() {
        RecoveryEmailFormViewModel viewModel = viewModelWithEmailAndPassword();
        viewModel.onEmailChanged("not-an-email");
        viewModel.sendCode();

        assertTrue(viewModel.getUiState().getValue().isEmailInvalid());
        verify(repository, never()).requestVerificationCode(anyString(), anyString());
    }

    @Test
    public void missingPasswordIsRejectedBeforeRepository() {
        RecoveryEmailFormViewModel viewModel = createViewModel();
        viewModel.onEmailChanged("user@test.com");
        viewModel.sendCode();

        RecoveryEmailFormViewModel.UiState state = viewModel.getUiState().getValue();
        assertTrue(state.isPasswordRequired());
        assertTrue(state.isPasswordMissing());
        assertNull(state.getError());
        verify(repository, never()).requestVerificationCode(anyString(), anyString());
    }

    @Test
    public void unknownProfileKeepsPasswordRequired() {
        when(contactsRepository.getMe()).thenReturn(Single.never());
        RecoveryEmailFormViewModel viewModel = createViewModel();

        RecoveryEmailFormViewModel.UiState state = viewModel.getUiState().getValue();
        assertNull(state.getPasswordSet());
        assertTrue(state.isPasswordRequired());
        assertFalse(state.isPasswordless());

        viewModel.onEmailChanged("user@test.com");
        viewModel.sendCode();
        assertTrue(viewModel.getUiState().getValue().isPasswordMissing());
        verify(repository, never()).requestVerificationCode(anyString(), anyString());
    }

    @Test
    public void failedProfileLoadKeepsPasswordRequired() {
        when(contactsRepository.getMe())
                .thenReturn(Single.just(Result.failure(new ApiError.Network("offline"))));
        RecoveryEmailFormViewModel viewModel = createViewModel();

        RecoveryEmailFormViewModel.UiState state = viewModel.getUiState().getValue();
        assertNull(state.getPasswordSet());
        assertTrue(state.isPasswordRequired());
    }

    @Test
    public void passwordlessProfileBlocksRequestAndSurfacesReauthGuidance() {
        stubProfile(new UserDto("u1", null, "Demo", null, null, null, false));
        RecoveryEmailFormViewModel viewModel = createViewModel();
        viewModel.onEmailChanged("user@test.com");
        viewModel.onPasswordChanged("stale-password");

        RecoveryEmailFormViewModel.UiState state = viewModel.getUiState().getValue();
        assertTrue(state.isPasswordless());
        assertFalse(state.isPasswordRequired());

        viewModel.sendCode();

        RecoveryEmailFormViewModel.UiState after = viewModel.getUiState().getValue();
        assertEquals(ApiError.ReauthRequired.INSTANCE, after.getError());
        verify(repository, never()).requestVerificationCode(anyString(), anyString());
    }

    @Test
    public void passwordlessUsesGoogleAndClearsResidualPassword() {
        stubProfile(new UserDto("u1", null, "Demo", null, null, null, false));
        reauthStore.remember("old-password");
        RecoveryEmailFormViewModel vm = createViewModel();
        vm.onEmailChanged("user@test.com");
        java.util.function.Function<String, Single<String>> acquire = nonce -> Single.just("fixture");
        when(repository.requestWithGoogle("user@test.com", acquire))
                .thenReturn(Single.just(new Result.Success<>(Unit.INSTANCE)));
        vm.sendCode(acquire);
        assertTrue(vm.getUiState().getValue().isCodeSent());
        assertNull(reauthStore.currentPassword());
        verify(repository, never()).requestVerificationCode(anyString(), anyString());
    }

    @Test
    public void sendSuccessMarksCodeSentAndRemembersPasswordForResend() {
        when(repository.requestVerificationCode("user@test.com", "current-secret"))
                .thenReturn(Single.just(new Result.Success<>(Unit.INSTANCE)));
        RecoveryEmailFormViewModel viewModel = viewModelWithEmailAndPassword();
        viewModel.sendCode();

        RecoveryEmailFormViewModel.UiState state = viewModel.getUiState().getValue();
        assertTrue(state.isCodeSent());
        assertEquals("user@test.com", state.getPendingEmail());
        assertFalse(state.isSending());
        assertEquals("", state.getPasswordInput());
        assertEquals("current-secret", reauthStore.currentPassword());
    }

    @Test
    public void passwordIsNotPersistedInSavedStateHandle() {
        when(repository.requestVerificationCode("user@test.com", "current-secret"))
                .thenReturn(Single.just(new Result.Success<>(Unit.INSTANCE)));
        SavedStateHandle handle = new SavedStateHandle();
        RecoveryEmailFormViewModel viewModel =
                new RecoveryEmailFormViewModel(repository, contactsRepository, reauthStore, handle);
        viewModel.onEmailChanged("user@test.com");
        viewModel.onPasswordChanged("current-secret");
        viewModel.sendCode();

        Set<String> keys = handle.keys();
        for (String key : keys) {
            assertFalse("password key persisted: " + key, key.toLowerCase().contains("password"));
        }
        assertNull(handle.get("recovery_form_password"));
        assertEquals("user@test.com", handle.get("recovery_form_email"));
    }

    @Test
    public void mailUnavailableSurfacesError() {
        when(repository.requestVerificationCode(anyString(), anyString()))
                .thenReturn(Single.just(Result.failure(ApiError.MailUnavailable.INSTANCE)));
        RecoveryEmailFormViewModel viewModel = viewModelWithEmailAndPassword();
        viewModel.sendCode();

        assertEquals(
                ApiError.MailUnavailable.INSTANCE,
                viewModel.getUiState().getValue().getError());
        assertFalse(viewModel.getUiState().getValue().isCodeSent());
    }

    @Test
    public void wrongPasswordSurfacesErrorAndKeepsPasswordForCorrection() {
        when(repository.requestVerificationCode("user@test.com", "bad-secret"))
                .thenReturn(Single.just(Result.failure(ApiError.WrongPassword.INSTANCE)));
        RecoveryEmailFormViewModel viewModel = createViewModel();
        viewModel.onEmailChanged("user@test.com");
        viewModel.onPasswordChanged("bad-secret");
        viewModel.sendCode();

        RecoveryEmailFormViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(ApiError.WrongPassword.INSTANCE, state.getError());
        assertEquals("bad-secret", state.getPasswordInput());
        assertTrue(state.isPasswordRequired());
        assertFalse(state.isCodeSent());
        assertNull(reauthStore.currentPassword());
    }

    @Test
    public void serverReauthRequiredForStaleProfileSwitchesToPasswordlessGuidance() {
        when(repository.requestVerificationCode("user@test.com", "stale-secret"))
                .thenReturn(Single.just(Result.failure(ApiError.ReauthRequired.INSTANCE)));
        RecoveryEmailFormViewModel viewModel = createViewModel();
        viewModel.onEmailChanged("user@test.com");
        viewModel.onPasswordChanged("stale-secret");
        viewModel.sendCode();

        RecoveryEmailFormViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(ApiError.ReauthRequired.INSTANCE, state.getError());
        assertTrue(state.isPasswordless());
        assertFalse(state.isCodeSent());
    }

    @Test
    public void changingPasswordClearsMissingAndErrorState() {
        RecoveryEmailFormViewModel viewModel = createViewModel();
        viewModel.onEmailChanged("user@test.com");
        viewModel.sendCode();
        assertTrue(viewModel.getUiState().getValue().isPasswordMissing());

        viewModel.onPasswordChanged("filled");

        RecoveryEmailFormViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals("filled", state.getPasswordInput());
        assertFalse(state.isPasswordMissing());
        assertNull(state.getError());
    }

    @Test
    public void editWhileSendingDoesNotOpenTheOtpStepForTheOldAddress() {
        SingleSubject<Result<Unit>> pending = SingleSubject.create();
        when(repository.requestVerificationCode(anyString(), anyString())).thenReturn(pending);
        RecoveryEmailFormViewModel viewModel = viewModelWithEmailAndPassword();
        viewModel.sendCode();
        assertTrue(viewModel.getUiState().getValue().isSending());

        viewModel.onEmailChanged("second@test.com");
        pending.onSuccess(new Result.Success<>(Unit.INSTANCE));

        RecoveryEmailFormViewModel.UiState state = viewModel.getUiState().getValue();
        assertFalse(state.isSending());
        assertFalse(state.isCodeSent());
        assertEquals("second@test.com", state.getEmailInput());
        assertNull(reauthStore.currentPassword());
    }

    @Test
    public void rotationRestoresEmailInputFromSavedStateButNotPassword() {
        SavedStateHandle handle = new SavedStateHandle();
        handle.set("recovery_form_email", "kept@test.com");
        handle.set("recovery_form_password", "must-not-be-restored");
        RecoveryEmailFormViewModel viewModel = createViewModel(handle);

        RecoveryEmailFormViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals("kept@test.com", state.getEmailInput());
        assertEquals("", state.getPasswordInput());
        assertNull(state.getError());
    }
}
