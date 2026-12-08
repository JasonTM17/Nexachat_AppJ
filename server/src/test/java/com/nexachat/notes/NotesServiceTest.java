package com.nexachat.notes;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.ConversationService;
import com.nexachat.message.MessageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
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
}
