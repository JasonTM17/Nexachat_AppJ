package com.nexachat.notes;

import com.nexachat.attachment.StorageService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.ConversationService;
import com.nexachat.message.MessageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotesServiceTest {

    @Mock
    private NotesRepository repository;
    @Mock
    private ConversationService conversations;
    @Mock
    private MessageService messages;

    private NotesService service;
    private final UUID viewerId = UUID.randomUUID();
    private final UUID friendId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new NotesService(repository, conversations, messages, true);
    }

    @Test
    void selectCloseFriend_selfOrIneligible_doesNotAcquireRowLocks() {
        ApiException selfEx = catchThrowableOfType(ApiException.class,
                () -> service.selectCloseFriend(viewerId, viewerId));
        assertThat(selfEx.getCode()).isEqualTo(ApiErrorCode.NOTE_UNAVAILABLE);

        when(repository.eligibleFriend(viewerId, friendId)).thenReturn(false);
        ApiException ineligibleEx = catchThrowableOfType(ApiException.class,
                () -> service.selectCloseFriend(viewerId, friendId));
        assertThat(ineligibleEx.getCode()).isEqualTo(ApiErrorCode.NOTE_UNAVAILABLE);

        verify(repository, never()).lockActiveUsers(any(), any());
        verify(repository, never()).selectCloseFriend(any(), any());
    }

    @Test
    void deselectCloseFriend_unknownPair_doesNotAcquireRowLocks() {
        when(repository.isCloseFriend(viewerId, friendId)).thenReturn(false);

        service.deselectCloseFriend(viewerId, friendId);

        verify(repository, never()).lockActiveUsers(any(), any());
        verify(repository, never()).deselectCloseFriend(any(), any());
    }

    @Test
    void deselectCloseFriend_suspendedTarget_locksOnlyViewerAndRemovesEntry() {
        when(repository.isCloseFriend(viewerId, friendId)).thenReturn(true);
        when(repository.lockActiveUsers(viewerId, viewerId)).thenReturn(1);

        service.deselectCloseFriend(viewerId, friendId);

        verify(repository).lockActiveUsers(viewerId, viewerId);
        verify(repository, never()).lockActiveUsers(viewerId, friendId);
        verify(repository).deselectCloseFriend(viewerId, friendId);
    }

    // ------------------------------------------------------------------ delete

    @Test
    void deleteOfAModerationHiddenNoteStillDeletesTheStoredImageAfterCommit() {
        StorageService storage = mock(StorageService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<StorageService> storageProvider = mock(ObjectProvider.class);
        when(storageProvider.getIfAvailable()).thenReturn(storage);
        @SuppressWarnings("unchecked")
        ObjectProvider<com.nexachat.activity.ActivityService> activityProvider = mock(ObjectProvider.class);
        NotesService svc = new NotesService(repository, conversations, messages, true,
                activityProvider, storageProvider);
        UUID noteId = UUID.randomUUID();
        when(repository.lockActiveUsers(viewerId, viewerId)).thenReturn(1);
        // ownImageKey filters hidden_at IS NULL, so for a hidden note the
        // pre-fix code saw no key and leaked the file.
        lenient().when(repository.ownImageKey(eq(viewerId), any())).thenReturn(Optional.empty());
        when(repository.deleteReturningImageKey(eq(viewerId), eq(noteId), any()))
                .thenReturn(Optional.of(new NotesRepository.DeletedNote(true, "notes/hidden.png")));

        TransactionSynchronizationManager.initSynchronization();
        try {
            svc.delete(viewerId, noteId);
            for (TransactionSynchronization synchronization
                    : TransactionSynchronizationManager.getSynchronizations()) {
                synchronization.afterCommit();
            }
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        verify(repository).deleteReturningImageKey(eq(viewerId), eq(noteId), any());
        verify(storage).deleteIfExists("notes/hidden.png");
    }

    @Test
    void deleteOfANoteWithoutImageDoesNotTouchStorage() {
        StorageService storage = mock(StorageService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<StorageService> storageProvider = mock(ObjectProvider.class);
        lenient().when(storageProvider.getIfAvailable()).thenReturn(storage);
        @SuppressWarnings("unchecked")
        ObjectProvider<com.nexachat.activity.ActivityService> activityProvider = mock(ObjectProvider.class);
        NotesService svc = new NotesService(repository, conversations, messages, true,
                activityProvider, storageProvider);
        UUID noteId = UUID.randomUUID();
        when(repository.lockActiveUsers(viewerId, viewerId)).thenReturn(1);
        when(repository.deleteReturningImageKey(eq(viewerId), eq(noteId), any()))
                .thenReturn(Optional.of(new NotesRepository.DeletedNote(true, null)));

        svc.delete(viewerId, noteId);

        verify(storage, never()).deleteIfExists(any());
    }

    @Test
    void deleteOfAMissingNoteIsUnavailable() {
        UUID noteId = UUID.randomUUID();
        when(repository.lockActiveUsers(viewerId, viewerId)).thenReturn(1);
        when(repository.deleteReturningImageKey(eq(viewerId), eq(noteId), any()))
                .thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class, () -> service.delete(viewerId, noteId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOTE_UNAVAILABLE);
    }
}
