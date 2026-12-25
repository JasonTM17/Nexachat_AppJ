package com.nexachat.feature.profile.viewmodel;

import android.net.Uri;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.dto.CoverResponse;
import com.nexachat.core.network.dto.UserDto;
import com.nexachat.data.repository.AuthRepository;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.data.repository.SettingsRepository;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.SingleSubject;
import com.nexachat.core.common.Unit;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
public final class ProfileViewModelTest {

    @Rule public final InstantTaskExecutorRule taskExecutorRule = new InstantTaskExecutorRule();

    private ContactsRepository contactsRepository;
    private AuthRepository authRepository;
    private SettingsRepository settingsRepository;
    private Flowable<Boolean> showPresenceFlow;
    private final UserDto me = new UserDto("me-1", "+84900000000", "Son", null);

    @Before
    public void setUp() {
        RxJavaPlugins.setIoSchedulerHandler(scheduler -> Schedulers.trampoline());
        contactsRepository = mock(ContactsRepository.class);
        authRepository = mock(AuthRepository.class);
        settingsRepository = mock(SettingsRepository.class);
        showPresenceFlow = Flowable.just(true);
        when(settingsRepository.getShowPresence()).thenReturn(showPresenceFlow);
        when(settingsRepository.getShowSeen()).thenReturn(Flowable.just(true));
    }

    @After
    public void tearDown() {
        RxJavaPlugins.reset();
    }

    private ProfileViewModel createViewModel(Result<UserDto> meResult) {
        when(contactsRepository.getMe()).thenReturn(Single.just(meResult));
        return new ProfileViewModel(contactsRepository, authRepository, settingsRepository);
    }

    private ProfileViewModel createViewModel(Result<UserDto> meResult, SessionEvents sessionEvents) {
        when(contactsRepository.getMe()).thenReturn(Single.just(meResult));
        return new ProfileViewModel(
                contactsRepository, authRepository, settingsRepository, sessionEvents);
    }

    @Test
    public void initLoadsOwnUserRecord() {
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(me, state.getUser());
        assertFalse(state.isLoading());
        assertNull(state.getError());
    }

    @Test
    public void reloadFailurePreservesCachedUserAndSurfacesLoadError() {
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        when(contactsRepository.getMe()).thenReturn(Single.just(
                Result.failure(new ApiError.Network("down"))));

        viewModel.load();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(me, state.getUser());
        assertEquals(new ApiError.Network("down"), state.getError());
        assertFalse(state.isLoading());
    }

    @Test
    public void loadFailureSurfacesErrorAndReloadRetries() {
        ProfileViewModel viewModel = createViewModel(
                Result.failure(new ApiError.Network("down")));
        assertEquals(new ApiError.Network("down"), viewModel.getUiState().getValue().getError());
        assertNull(viewModel.getUiState().getValue().getUser());

        when(contactsRepository.getMe()).thenReturn(Single.just(new Result.Success<>(me)));
        viewModel.load();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(me, state.getUser());
        assertNull(state.getError());
        verify(contactsRepository, times(2)).getMe();
    }

    @Test
    public void newerProfileLoadCancelsPendingRequestAndWins() {
        SingleSubject<Result<UserDto>> first = SingleSubject.create();
        SingleSubject<Result<UserDto>> second = SingleSubject.create();
        when(contactsRepository.getMe()).thenReturn(first, second);
        ProfileViewModel viewModel = new ProfileViewModel(
                contactsRepository, authRepository, settingsRepository);
        assertTrue(first.hasObservers());

        viewModel.load();

        assertFalse("The superseded request must release its observer", first.hasObservers());
        assertTrue(second.hasObservers());
        assertTrue(viewModel.getUiState().getValue().isLoading());
        UserDto updated = me.withDisplayName("Updated");
        second.onSuccess(new Result.Success<>(updated));
        first.onSuccess(new Result.Success<>(me));

        assertEquals(updated, viewModel.getUiState().getValue().getUser());
        assertFalse(viewModel.getUiState().getValue().isLoading());
        assertNull(viewModel.getUiState().getValue().getError());
    }

    @Test
    public void supersededFailureDoesNotStopCurrentLoadingOrShowError() {
        SingleSubject<Result<UserDto>> first = SingleSubject.create();
        SingleSubject<Result<UserDto>> second = SingleSubject.create();
        when(contactsRepository.getMe()).thenReturn(first, second);
        ProfileViewModel viewModel = new ProfileViewModel(
                contactsRepository, authRepository, settingsRepository);

        viewModel.load();
        first.onSuccess(Result.failure(new ApiError.Network("old request failed")));

        assertTrue(viewModel.getUiState().getValue().isLoading());
        assertNull(viewModel.getUiState().getValue().getError());
        second.onSuccess(new Result.Success<>(me));
        assertEquals(me, viewModel.getUiState().getValue().getUser());
    }

    @Test
    public void signOutCancelsProfileLoadInsteadOfOnlyIgnoringItsResult() {
        SingleSubject<Result<UserDto>> pending = SingleSubject.create();
        when(contactsRepository.getMe()).thenReturn(pending);
        SessionEvents events = new SessionEvents();
        ProfileViewModel viewModel = new ProfileViewModel(
                contactsRepository, authRepository, settingsRepository, events);
        assertTrue(pending.hasObservers());

        events.emitLoggedOut();

        assertFalse(pending.hasObservers());
        assertFalse(viewModel.getUiState().getValue().isLoading());
        assertNull(viewModel.getUiState().getValue().getUser());
    }

    @Test
    public void startEditNamePrefillsFieldAndCancelClearsIt() {
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));

        viewModel.startEditName();
        assertTrue(viewModel.getUiState().getValue().isEditingName());
        assertEquals("Son", viewModel.getUiState().getValue().getNameInput());

        viewModel.cancelEditName();
        assertFalse(viewModel.getUiState().getValue().isEditingName());
        assertEquals("", viewModel.getUiState().getValue().getNameInput());
    }

    @Test
    public void saveDisplayNamePostsTrimmedNameAndUpdatesUser() {
        UserDto renamed = me.withDisplayName("Tien Son");
        when(contactsRepository.updateDisplayName(anyString()))
                .thenReturn(Single.just(new Result.Success<>(renamed)));

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.startEditName();
        viewModel.onNameInputChange("  Tien Son  ");
        viewModel.saveDisplayName();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(renamed, state.getUser());
        assertFalse(state.isEditingName());
        assertFalse(state.isSaving());
        assertNull(state.getSaveError());
        verify(contactsRepository, times(1)).updateDisplayName("Tien Son");
    }

    @Test
    public void renameKeepsTheCurrentAvatarWhenTheSaveResponseIsStale() {
        UserDto withAvatar = new UserDto(me.getId(), me.getPhone(), me.getDisplayName(),
                "https://cdn.example/a.png");
        UserDto staleResponse = new UserDto(me.getId(), me.getPhone(), "Tien Son", null);
        when(contactsRepository.updateDisplayName(anyString()))
                .thenReturn(Single.just(new Result.Success<>(staleResponse)));

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(withAvatar));
        viewModel.startEditName();
        viewModel.onNameInputChange("Tien Son");
        viewModel.saveDisplayName();

        UserDto saved = viewModel.getUiState().getValue().getUser();
        assertEquals("Tien Son", saved.getDisplayName());
        assertEquals("https://cdn.example/a.png", saved.getAvatarUrl());
    }

    @Test
    public void blankNameInputIsBlockedBeforeRepository() {
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.startEditName();
        viewModel.onNameInputChange("   ");
        viewModel.saveDisplayName();

        assertTrue(viewModel.getUiState().getValue().isEditingName());
        verify(contactsRepository, never()).updateDisplayName(anyString());
    }

    @Test
    public void overlongDisplayNameIsBlockedBeforeRepository() {
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.startEditName();
        viewModel.onNameInputChange("a".repeat(61));
        viewModel.saveDisplayName();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertTrue(state.isEditingName());
        assertEquals(new ApiError.Unknown("DISPLAY_NAME_TOO_LONG"), state.getSaveError());
        verify(contactsRepository, never()).updateDisplayName(anyString());
    }

    @Test
    public void overlongBioIsBlockedBeforeRepository() {
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.startEditBio();
        viewModel.onBioInputChange("a".repeat(281));
        viewModel.saveBio();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertTrue(state.isEditingBio());
        assertEquals(new ApiError.Unknown("BIO_TOO_LONG"), state.getSaveError());
        verify(contactsRepository, never()).updateBio(any());
    }

    @Test
    public void saveFailureSurfacesSaveErrorAndKeepsEditorOpen() {
        when(contactsRepository.updateDisplayName(anyString())).thenReturn(Single.just(
                Result.failure(new ApiError.Network("down"))));

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.startEditName();
        viewModel.onNameInputChange("New name");
        viewModel.saveDisplayName();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(new ApiError.Network("down"), state.getSaveError());
        assertTrue(state.isEditingName());
        assertFalse(state.isSaving());
    }

    @Test
    public void loggedOutEventDropsTheCachedUser() {
        SessionEvents sessionEvents = new SessionEvents();
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me), sessionEvents);
        assertEquals(me, viewModel.getUiState().getValue().getUser());

        sessionEvents.emitLoggedOut();

        assertNull(viewModel.getUiState().getValue().getUser());
        assertFalse(viewModel.getUiState().getValue().isEditingName());
        // The reset must be an idle state: a lingering loading flag would block
        // the inbox identity check that reloads the new account's profile.
        assertFalse(viewModel.getUiState().getValue().isLoading());
    }

    @Test
    public void reauthenticationRequiredEventDropsTheCachedUser() {
        SessionEvents sessionEvents = new SessionEvents();
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me), sessionEvents);
        assertEquals(me, viewModel.getUiState().getValue().getUser());

        sessionEvents.emitReauthenticationRequired();

        assertNull(viewModel.getUiState().getValue().getUser());
    }

    @Test
    public void lateLoadResultAfterSignOutDoesNotRecacheThePreviousUser() {
        SingleSubject<Result<UserDto>> pending = SingleSubject.create();
        when(contactsRepository.getMe()).thenReturn(pending);
        SessionEvents sessionEvents = new SessionEvents();
        ProfileViewModel viewModel = new ProfileViewModel(
                contactsRepository, authRepository, settingsRepository, sessionEvents);

        sessionEvents.emitLoggedOut();
        pending.onSuccess(new Result.Success<>(me));

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertNull(state.getUser());
        assertFalse(state.isLoading());
    }

    @Test
    public void lateDisplayNameSaveAfterSignOutDoesNotRecacheThePreviousUser() {
        SessionEvents sessionEvents = new SessionEvents();
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me), sessionEvents);
        SingleSubject<Result<UserDto>> pendingSave = SingleSubject.create();
        when(contactsRepository.updateDisplayName(anyString())).thenReturn(pendingSave);
        viewModel.startEditName();
        viewModel.onNameInputChange("New name");
        viewModel.saveDisplayName();

        sessionEvents.emitLoggedOut();
        pendingSave.onSuccess(new Result.Success<>(me.withDisplayName("New name")));

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertNull(state.getUser());
        assertFalse(state.isSaving());
    }

    @Test
    public void lateAvatarUploadAfterSignOutDoesNotRecacheThePreviousUser() {
        Uri uri = mock(Uri.class);
        SingleSubject<Result<UserDto>> pendingUpload = SingleSubject.create();
        when(contactsRepository.uploadAvatar(uri)).thenReturn(pendingUpload);
        SessionEvents sessionEvents = new SessionEvents();
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me), sessionEvents);
        viewModel.uploadAvatar(uri);

        sessionEvents.emitLoggedOut();
        pendingUpload.onSuccess(new Result.Success<>(me.withAvatarUrl("/avatars/old.png")));

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertNull(state.getUser());
        assertFalse(state.isAvatarUploading());
    }

    @Test
    public void accountSwitchShowsTheNewUserAndNeverThePreviousOne() {
        UserDto previous = new UserDto("user-a", "+84900000201", "Lan Anh", null);
        UserDto signedIn = new UserDto("user-b", "+84900000202", "Minh Khoa", null);
        SessionEvents sessionEvents = new SessionEvents();
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(previous), sessionEvents);
        assertEquals(previous, viewModel.getUiState().getValue().getUser());

        sessionEvents.emitLoggedOut();
        assertNull(viewModel.getUiState().getValue().getUser());

        when(contactsRepository.getMe()).thenReturn(Single.just(new Result.Success<>(signedIn)));
        viewModel.load();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(signedIn, state.getUser());
        assertEquals("user-b", state.getUser().getId());
    }

    @Test
    public void logoutDelegatesToAuthRepository() {
        when(authRepository.logout()).thenReturn(Single.just(new Result.Success<>(Unit.INSTANCE)));

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.logout();

        verify(authRepository, times(1)).logout();
    }

    @Test
    public void logoutAllDelegatesToAuthRepository() {
        when(authRepository.logoutAll()).thenReturn(Single.just(new Result.Success<>(Unit.INSTANCE)));

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.logoutAll();

        verify(authRepository, times(1)).logoutAll();
    }

    @Test
    public void passwordChangeSuccessClosesDialogAndRaisesPasswordChanged() {
        when(authRepository.changePassword(anyString(), anyString()))
                .thenReturn(Single.just(new Result.Success<>(Unit.INSTANCE)));

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        openAndFillPassword(viewModel, "oldpass123", "newpass456", "newpass456");
        viewModel.submitPasswordChange();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertFalse(state.isShowPasswordDialog());
        assertTrue(state.isPasswordChanged());
        assertFalse(state.isPasswordSaving());
        assertNull(state.getPasswordError());
        assertEquals("", state.getOldPassword());
        assertEquals("", state.getNewPassword());
        assertEquals("", state.getConfirmPassword());
        verify(authRepository, times(1)).changePassword("oldpass123", "newpass456");
    }

    @Test
    public void dismissingPasswordDialogClearsEnteredCredentials() {
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        openAndFillPassword(viewModel, "old-marker", "new-marker", "new-marker");

        viewModel.dismissPasswordDialog();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals("", state.getOldPassword());
        assertEquals("", state.getNewPassword());
        assertEquals("", state.getConfirmPassword());
    }

    @Test
    public void uiStateStringDoesNotExposePasswordFields() {
        ProfileViewModel.UiState state = new ProfileViewModel.UiState()
                .withOldPassword("old-marker")
                .withNewPassword("new-marker")
                .withConfirmPassword("confirm-marker")
                .withPhonePassword("phone-marker");

        String description = state.toString();
        assertFalse(description.contains("old-marker"));
        assertFalse(description.contains("new-marker"));
        assertFalse(description.contains("confirm-marker"));
        assertFalse(description.contains("phone-marker"));
    }

    @Test
    public void mismatchedConfirmIsBlockedLocallyBeforeRepository() {
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        openAndFillPassword(viewModel, "oldpass123", "newpass456", "different1");
        viewModel.submitPasswordChange();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertTrue(state.isConfirmMismatch());
        assertTrue(state.isShowPasswordDialog());
        verify(authRepository, never()).changePassword(anyString(), anyString());
    }

    @Test
    public void shortNewPasswordAndEmptyOldAreFlaggedPerField() {
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        openAndFillPassword(viewModel, "", "short", "short");
        viewModel.submitPasswordChange();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertTrue(state.isOldPasswordError());
        assertTrue(state.isNewPasswordError());
        verify(authRepository, never()).changePassword(anyString(), anyString());
    }

    @Test
    public void serverFailureKeepsPasswordDialogOpenWithError() {
        when(authRepository.changePassword(anyString(), anyString())).thenReturn(Single.just(
                Result.failure(ApiError.InvalidCredentials.INSTANCE)));

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        openAndFillPassword(viewModel, "oldpass123", "newpass456", "newpass456");
        viewModel.submitPasswordChange();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertTrue(state.isShowPasswordDialog());
        assertEquals(ApiError.InvalidCredentials.INSTANCE, state.getPasswordError());
        assertFalse(state.isPasswordSaving());
    }

    @Test
    public void coverIsOwnerBoundAndFailureKeepsPublicPhoto() {
        UserDto before = me.withCoverUrl("/api/v1/files/avatars/cover.jpg");
        ProfileViewModel model = createViewModel(new Result.Success<>(before));
        model.saveCover("another", null);
        org.mockito.Mockito.verify(contactsRepository, org.mockito.Mockito.never()).removeCover();
        byte[] jpeg = new byte[]{1};
        when(contactsRepository.uploadCover(jpeg)).thenReturn(Single.just(
                Result.failure(new ApiError.Network("offline"))));
        model.saveCover(me.getId(), jpeg);
        assertEquals(before, model.getUiState().getValue().getUser());
        assertFalse(model.getUiState().getValue().isAvatarUploading());
        assertEquals(new ApiError.Network("offline"), model.getUiState().getValue().getAvatarError());
    }

    @Test
    public void removingCoverRetainsAvatar() {
        UserDto before = me.withAvatarUrl("/api/v1/files/avatars/avatar.jpg")
                .withCoverUrl("/api/v1/files/avatars/cover.jpg");
        ProfileViewModel model = createViewModel(new Result.Success<>(before));
        when(contactsRepository.removeCover()).thenReturn(Single.just(new Result.Success<Void>(null)));
        model.saveCover(me.getId(), null);
        var current = model.getUiState().getValue().getUser();
        assertNull(current.getCoverUrl());
        assertEquals(before.getAvatarUrl(), current.getAvatarUrl());
    }

    @Test
    public void avatarUploadSuccessRefreshesUserRecordFromRepository() {
        Uri uri = mock(Uri.class);
        UserDto withAvatar = me.withAvatarUrl("/api/v1/files/avatars/me-1.png");
        when(contactsRepository.uploadAvatar(uri))
                .thenReturn(Single.just(new Result.Success<>(withAvatar)));

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.uploadAvatar(uri);

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(withAvatar, state.getUser());
        assertEquals("/api/v1/files/avatars/me-1.png", state.getUser().getAvatarUrl());
        assertFalse(state.isAvatarUploading());
        assertNull(state.getAvatarError());
    }

    @Test
    public void avatarUploadFailureSurfacesErrorAndKeepsOldRecord() {
        Uri uri = mock(Uri.class);
        when(contactsRepository.uploadAvatar(uri)).thenReturn(Single.just(
                Result.failure(new ApiError.Network("avatar read failed"))));

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.uploadAvatar(uri);

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(me, state.getUser());
        assertEquals(new ApiError.Network("avatar read failed"), state.getAvatarError());
        assertFalse(state.isAvatarUploading());
    }

    @Test
    public void secondPickWhileUploadingIsIgnored() {
        Uri uri = mock(Uri.class);
        Uri other = mock(Uri.class);
        UserDto withAvatar = me.withAvatarUrl("/api/v1/files/avatars/me-1.png");
        SingleSubject<Result<UserDto>> pending = SingleSubject.create();
        when(contactsRepository.uploadAvatar(any(Uri.class))).thenReturn(pending);

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.uploadAvatar(uri);
        viewModel.uploadAvatar(other);
        pending.onSuccess(new Result.Success<>(withAvatar));

        verify(contactsRepository, never()).uploadAvatar(other);
        assertEquals(withAvatar, viewModel.getUiState().getValue().getUser());
    }

    @Test
    public void avatarUploadDoesNotReportTheCoverAsSaving() {
        Uri uri = mock(Uri.class);
        SingleSubject<Result<UserDto>> pending = SingleSubject.create();
        when(contactsRepository.uploadAvatar(uri)).thenReturn(pending);
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));

        viewModel.uploadAvatar(uri);

        ProfileViewModel.UiState uploading = viewModel.getUiState().getValue();
        assertTrue(uploading.isAvatarUploading());
        assertFalse(uploading.isCoverSaving());
        assertTrue(uploading.isPhotoSaving());

        pending.onSuccess(new Result.Success<>(me.withAvatarUrl("/api/v1/files/avatars/me-1.png")));

        ProfileViewModel.UiState done = viewModel.getUiState().getValue();
        assertFalse(done.isAvatarUploading());
        assertFalse(done.isCoverSaving());
        assertFalse(done.isPhotoSaving());
    }

    @Test
    public void coverSaveReportsCoverSavingNotAvatarUploading() {
        byte[] jpeg = new byte[]{1};
        SingleSubject<Result<CoverResponse>> pending = SingleSubject.create();
        when(contactsRepository.uploadCover(jpeg)).thenReturn(pending);
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));

        viewModel.saveCover(me.getId(), jpeg);

        ProfileViewModel.UiState saving = viewModel.getUiState().getValue();
        assertTrue(saving.isCoverSaving());
        assertFalse(saving.isAvatarUploading());
        assertTrue(saving.isPhotoSaving());

        CoverResponse response = mock(CoverResponse.class);
        when(response.getCoverUrl()).thenReturn("/api/v1/files/avatars/cover.jpg");
        pending.onSuccess(new Result.Success<>(response));

        ProfileViewModel.UiState done = viewModel.getUiState().getValue();
        assertFalse(done.isCoverSaving());
        assertFalse(done.isAvatarUploading());
        assertFalse(done.isPhotoSaving());
        assertEquals("/api/v1/files/avatars/cover.jpg", done.getUser().getCoverUrl());
    }

    @Test
    public void coverRemovalReportsCoverSavingUntilThePhotoIsGone() {
        UserDto before = me.withCoverUrl("/api/v1/files/avatars/cover.jpg");
        SingleSubject<Result<Void>> pending = SingleSubject.create();
        when(contactsRepository.removeCover()).thenReturn(pending);
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(before));

        viewModel.saveCover(me.getId(), null);

        ProfileViewModel.UiState saving = viewModel.getUiState().getValue();
        assertTrue(saving.isCoverSaving());
        assertFalse(saving.isAvatarUploading());
        assertTrue(saving.isPhotoSaving());

        pending.onSuccess(new Result.Success<>(null));

        ProfileViewModel.UiState done = viewModel.getUiState().getValue();
        assertFalse(done.isCoverSaving());
        assertFalse(done.isPhotoSaving());
        assertNull(done.getUser().getCoverUrl());
    }

    @Test
    public void avatarUploadAndCoverSaveNeverRunAtTheSameTime() {
        Uri uri = mock(Uri.class);
        byte[] jpeg = new byte[]{1};
        SingleSubject<Result<UserDto>> avatarPending = SingleSubject.create();
        SingleSubject<Result<CoverResponse>> coverPending = SingleSubject.create();
        when(contactsRepository.uploadAvatar(uri)).thenReturn(avatarPending);
        when(contactsRepository.uploadCover(jpeg)).thenReturn(coverPending);
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));

        viewModel.uploadAvatar(uri);
        viewModel.saveCover(me.getId(), jpeg);
        verify(contactsRepository, never()).uploadCover(jpeg);
        avatarPending.onSuccess(new Result.Success<>(me));

        viewModel.saveCover(me.getId(), jpeg);
        viewModel.saveCover(me.getId(), jpeg);
        viewModel.uploadAvatar(uri);
        verify(contactsRepository, times(1)).uploadCover(jpeg);
        verify(contactsRepository, times(1)).uploadAvatar(uri);
        assertTrue(viewModel.getUiState().getValue().isCoverSaving());
        assertFalse(viewModel.getUiState().getValue().isAvatarUploading());
    }

    @Test
    public void presenceToggleDelegatesToSettingsRepository() {
        when(settingsRepository.setShowPresence(anyBoolean()))
                .thenReturn(Single.just(new Result.Success<>(Unit.INSTANCE)));
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));

        viewModel.setShowPresence(false);

        verify(settingsRepository, times(1)).setShowPresence(false);
        assertNull(viewModel.getPresenceSave().getValue().error());
    }

    @Test
    public void rejectedPresenceToggleSurfacesError() {
        when(settingsRepository.setShowPresence(anyBoolean())).thenReturn(Single.just(
                Result.failure(ApiError.RateLimited.INSTANCE)));
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));

        viewModel.setShowPresence(false);

        assertEquals(ApiError.RateLimited.INSTANCE, viewModel.getPresenceSave().getValue().error());
        assertEquals(Boolean.FALSE, viewModel.getPresenceSave().getValue().retryValue());
    }

    @Test
    public void seenToggleDelegatesToSettingsRepository() {
        when(settingsRepository.setShowSeen(anyBoolean()))
                .thenReturn(Single.just(new Result.Success<>(Unit.INSTANCE)));
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));

        viewModel.setShowSeen(false);

        verify(settingsRepository, times(1)).setShowSeen(false);
        assertNull(viewModel.getSeenSave().getValue().error());
    }

    @Test
    public void rejectedSeenToggleSurfacesError() {
        when(settingsRepository.setShowSeen(anyBoolean())).thenReturn(Single.just(
                Result.failure(ApiError.RateLimited.INSTANCE)));
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));

        viewModel.setShowSeen(false);

        assertEquals(ApiError.RateLimited.INSTANCE, viewModel.getSeenSave().getValue().error());
        assertEquals(Boolean.FALSE, viewModel.getSeenSave().getValue().retryValue());
    }

    @Test
    public void aPendingPrivacyWriteBlocksTheSameFieldAndResetsOnSessionEnd() {
        SingleSubject<Result<Unit>> pending = SingleSubject.create();
        when(settingsRepository.setShowPresence(false)).thenReturn(pending);
        when(settingsRepository.setShowSeen(false)).thenReturn(Single.just(new Result.Success<>(Unit.INSTANCE)));
        SessionEvents events = new SessionEvents();
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me), events);

        viewModel.setShowPresence(false);
        assertTrue(viewModel.getPresenceSave().getValue().saving());
        viewModel.setShowPresence(true);
        verify(settingsRepository, never()).setShowPresence(true);
        viewModel.setShowSeen(false);
        verify(settingsRepository).setShowSeen(false);
        assertFalse(viewModel.getSeenSave().getValue().saving());

        events.emitLoggedOut();
        pending.onSuccess(Result.failure(ApiError.RateLimited.INSTANCE));
        assertFalse(viewModel.getPresenceSave().getValue().saving());
        assertNull(viewModel.getPresenceSave().getValue().retryValue());
    }

    @Test
    public void openPhoneDialogPrefillsTheCurrentNumber() {
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));

        viewModel.openPhoneDialog();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertTrue(state.isShowPhoneDialog());
        assertEquals(me.getPhone(), state.getPhoneInput());
        assertEquals("", state.getPhonePassword());
        assertFalse(state.isPhoneInvalid());
        assertFalse(state.isPhonePasswordMissing());
        assertNull(state.getPhoneError());
    }

    @Test
    public void openPhoneDialogStartsEmptyWithoutANumber() {
        UserDto emailOnly = new UserDto("me-1", null, "Son", null, "a@b.c", true, false);
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(emailOnly));

        viewModel.openPhoneDialog();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertTrue(state.isShowPhoneDialog());
        assertEquals("", state.getPhoneInput());
    }

    @Test
    public void unloadedProfileCannotOpenPhoneDialog() {
        ProfileViewModel viewModel = createViewModel(
                Result.failure(new ApiError.Network("down")));

        viewModel.openPhoneDialog();

        assertFalse(viewModel.getUiState().getValue().isShowPhoneDialog());
    }

    @Test
    public void dismissingPhoneDialogClearsEnteredNumber() {
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.openPhoneDialog();
        viewModel.onPhoneInputChange("+84999999999");
        viewModel.onPhonePasswordChange("current-pass-1");

        viewModel.dismissPhoneDialog();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertFalse(state.isShowPhoneDialog());
        assertEquals("", state.getPhoneInput());
        assertEquals("", state.getPhonePassword());
    }

    @Test
    public void firstPhoneLinkSendsNoPassword() {
        UserDto noPhone = new UserDto("me-1", null, "Son", null);
        UserDto linked = new UserDto("me-1", "+84901234567", "Son", null);
        when(contactsRepository.linkPhone(anyString(), any()))
                .thenReturn(Single.just(new Result.Success<>(linked)));

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(noPhone));
        viewModel.openPhoneDialog();
        assertFalse(viewModel.getUiState().getValue().isPhonePasswordRequired());
        viewModel.onPhoneInputChange("+84 901 234 567");
        viewModel.submitPhoneChange();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(linked, state.getUser());
        assertFalse(state.isShowPhoneDialog());
        verify(contactsRepository, times(1)).linkPhone(eq("+84901234567"), isNull());
    }

    @Test
    public void submitPhoneChangeSendsNormalizedNumberAndUpdatesUser() {
        UserDto linked = new UserDto("me-1", "+84901234567", "Son", null);
        when(contactsRepository.linkPhone(anyString(), any()))
                .thenReturn(Single.just(new Result.Success<>(linked)));

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.openPhoneDialog();
        assertTrue(viewModel.getUiState().getValue().isPhonePasswordRequired());
        viewModel.onPhoneInputChange("+84 901 234 567");
        viewModel.onPhonePasswordChange("current-pass-1");
        viewModel.submitPhoneChange();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(linked, state.getUser());
        assertFalse(state.isShowPhoneDialog());
        assertFalse(state.isPhoneSaving());
        assertNull(state.getPhoneError());
        verify(contactsRepository, times(1)).linkPhone("+84901234567", "current-pass-1");
    }

    @Test
    public void replacingPhoneWithoutPasswordIsBlockedBeforeRepository() {
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.openPhoneDialog();
        viewModel.onPhoneInputChange("+84901234567");
        viewModel.submitPhoneChange();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertTrue(state.isPhonePasswordMissing());
        assertTrue(state.isShowPhoneDialog());
        assertFalse(state.isPhoneSaving());
        assertFalse(state.canSubmitPhone());
        verify(contactsRepository, never()).linkPhone(anyString(), any());
    }

    @Test
    public void invalidPhoneInputIsBlockedBeforeRepository() {
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.openPhoneDialog();
        viewModel.onPhoneInputChange("0901 234");
        viewModel.submitPhoneChange();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertTrue(state.isPhoneInvalid());
        assertTrue(state.isShowPhoneDialog());
        verify(contactsRepository, never()).linkPhone(anyString(), any());
    }

    @Test
    public void phoneInvalidFlagClearsWhenTheNumberIsEdited() {
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.openPhoneDialog();
        viewModel.onPhoneInputChange("not a number");
        viewModel.submitPhoneChange();
        assertTrue(viewModel.getUiState().getValue().isPhoneInvalid());

        viewModel.onPhoneInputChange("+84901234567");

        assertFalse(viewModel.getUiState().getValue().isPhoneInvalid());
    }

    @Test
    public void linkPhoneFailureKeepsDialogOpenWithError() {
        when(contactsRepository.linkPhone(anyString(), any())).thenReturn(Single.just(
                Result.failure(ApiError.PhoneExists.INSTANCE)));

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.openPhoneDialog();
        viewModel.onPhoneInputChange("+84901234567");
        viewModel.onPhonePasswordChange("current-pass-1");
        viewModel.submitPhoneChange();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertTrue(state.isShowPhoneDialog());
        assertEquals(ApiError.PhoneExists.INSTANCE, state.getPhoneError());
        assertFalse(state.isPhoneSaving());
    }

    @Test
    public void wrongPasswordKeepsPhoneDialogOpenAndRetainsTheTypedSecret() {
        when(contactsRepository.linkPhone(anyString(), any())).thenReturn(Single.just(
                Result.failure(ApiError.WrongPassword.INSTANCE)));

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.openPhoneDialog();
        viewModel.onPhoneInputChange("+84901234567");
        viewModel.onPhonePasswordChange("current-pass-1");
        viewModel.submitPhoneChange();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertTrue(state.isShowPhoneDialog());
        assertEquals(ApiError.WrongPassword.INSTANCE, state.getPhoneError());
        assertEquals("+84901234567", state.getPhoneInput());
        assertEquals("current-pass-1", state.getPhonePassword());
        assertFalse(state.isPhoneSaving());
    }

    @Test
    public void accountWithoutPasswordNeverAsksForOneOnReplace() {
        UserDto noPassword = new UserDto(
                "me-1", "+84900000000", "Son", null, "a@b.c", true, false);
        UserDto linked = new UserDto("me-1", "+84901234567", "Son", null, "a@b.c", true, false);
        when(contactsRepository.linkPhone(anyString(), any()))
                .thenReturn(Single.just(new Result.Success<>(linked)));

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(noPassword));
        viewModel.openPhoneDialog();
        assertFalse(viewModel.getUiState().getValue().isPhonePasswordRequired());
        assertTrue(viewModel.getUiState().getValue().canSubmitPhone());
        viewModel.onPhoneInputChange("+84901234567");
        viewModel.submitPhoneChange();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(linked, state.getUser());
        assertFalse(state.isShowPhoneDialog());
        verify(contactsRepository, times(1)).linkPhone(eq("+84901234567"), isNull());
    }

    @Test
    public void secondPhoneSubmitWhileSavingIsIgnored() {
        SingleSubject<Result<UserDto>> pending = SingleSubject.create();
        when(contactsRepository.linkPhone(anyString(), any())).thenReturn(pending);

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.openPhoneDialog();
        viewModel.onPhoneInputChange("+84901234567");
        viewModel.onPhonePasswordChange("current-pass-1");
        viewModel.submitPhoneChange();
        viewModel.onPhoneInputChange("+84988888777");
        viewModel.submitPhoneChange();

        verify(contactsRepository, times(1)).linkPhone("+84901234567", "current-pass-1");
    }

    @Test
    public void removePhoneSuccessUpdatesUserAndClosesDialog() {
        UserDto phoneless = new UserDto("me-1", null, "Son", null);
        when(contactsRepository.removePhone(null))
                .thenReturn(Single.just(new Result.Success<>(phoneless)));

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.openPhoneDialog();
        viewModel.removePhone();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(phoneless, state.getUser());
        assertNull(state.getUser().getPhone());
        assertFalse(state.isShowPhoneDialog());
        assertFalse(state.isPhoneSaving());
        verify(contactsRepository, times(1)).removePhone(null);
    }

    @Test
    public void removePhoneWithPasswordPassesPasswordToRepository() {
        UserDto phoneless = new UserDto("me-1", null, "Son", null);
        when(contactsRepository.removePhone("current-pass-1"))
                .thenReturn(Single.just(new Result.Success<>(phoneless)));

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.openPhoneDialog();
        viewModel.removePhone("current-pass-1");

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(phoneless, state.getUser());
        assertFalse(state.isShowPhoneDialog());
        verify(contactsRepository, times(1)).removePhone("current-pass-1");
    }

    @Test
    public void removePhoneFailureKeepsDialogOpenWithError() {
        ApiError lastMethod = new ApiError.Unknown("LAST_SIGN_IN_METHOD", 409);
        when(contactsRepository.removePhone(null)).thenReturn(Single.just(
                Result.failure(lastMethod)));

        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        viewModel.openPhoneDialog();
        viewModel.removePhone();

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertTrue(state.isShowPhoneDialog());
        assertEquals(lastMethod, state.getPhoneError());
        assertFalse(state.isPhoneSaving());
    }

    @Test
    public void latePhoneSaveAfterSignOutDoesNotRecacheThePreviousUser() {
        SessionEvents sessionEvents = new SessionEvents();
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me), sessionEvents);
        SingleSubject<Result<UserDto>> pendingSave = SingleSubject.create();
        when(contactsRepository.linkPhone(anyString(), any())).thenReturn(pendingSave);
        viewModel.openPhoneDialog();
        viewModel.onPhoneInputChange("+84901234567");
        viewModel.onPhonePasswordChange("current-pass-1");
        viewModel.submitPhoneChange();

        sessionEvents.emitLoggedOut();
        pendingSave.onSuccess(new Result.Success<>(
                new UserDto("me-1", "+84901234567", "Son", null)));

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertNull(state.getUser());
        assertFalse(state.isPhoneSaving());
    }

    @Test
    public void latePasswordChangeAfterSignOutIsIgnoredWithoutSettingPasswordChanged() {
        SessionEvents sessionEvents = new SessionEvents();
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me), sessionEvents);
        SingleSubject<Result<Unit>> pendingChange = SingleSubject.create();
        when(authRepository.changePassword(anyString(), anyString())).thenReturn(pendingChange);
        openAndFillPassword(viewModel, "old-pass-1", "new-pass-1", "new-pass-1");
        viewModel.submitPasswordChange();

        sessionEvents.emitLoggedOut();
        pendingChange.onSuccess(new Result.Success<>(Unit.INSTANCE));

        ProfileViewModel.UiState state = viewModel.getUiState().getValue();
        assertNull(state.getUser());
        assertFalse(state.isPasswordSaving());
        assertFalse(state.isPasswordChanged());
    }

    @Test
    public void notificationPermissionPromptChecksSharedCooldownAndRecordsResult() {
        ProfileViewModel viewModel = createViewModel(new Result.Success<>(me));
        when(settingsRepository.shouldPromptNotificationPermission()).thenReturn(true);
        assertTrue(viewModel.shouldPromptNotificationPermission());
        verify(settingsRepository, never()).recordNotificationPermissionPrompt();

        viewModel.recordNotificationPermissionPrompt();
        verify(settingsRepository, times(1)).recordNotificationPermissionPrompt();

        when(settingsRepository.shouldPromptNotificationPermission()).thenReturn(false);
        assertFalse(viewModel.shouldPromptNotificationPermission());
        verify(settingsRepository, times(1)).recordNotificationPermissionPrompt();
    }

    private static void openAndFillPassword(
            ProfileViewModel viewModel, String old, String password, String confirm) {
        viewModel.openPasswordDialog();
        viewModel.onOldPasswordChange(old);
        viewModel.onNewPasswordChange(password);
        viewModel.onConfirmPasswordChange(confirm);
    }
}
