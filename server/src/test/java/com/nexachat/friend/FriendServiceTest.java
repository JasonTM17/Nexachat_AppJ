package com.nexachat.friend;

import com.nexachat.activity.ActivityModels.ActivityKind;
import com.nexachat.activity.ActivityService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.UserBlockRepository;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class FriendServiceTest {
    private final FriendRepository repository = mock(FriendRepository.class);
    private final UserBlockRepository blocks = mock(UserBlockRepository.class);
    private final ActivityService activity = mock(ActivityService.class);
    private final FriendService friends = new FriendService(repository, blocks, activity,
            mock(com.nexachat.presence.PresenceSessionState.class));
    private final UUID me = UUID.randomUUID();
    private final UUID peer = UUID.randomUUID();

    @Test
    void rejectsSelfAndBlockedTargetsBeforeRecordingAnything() {
        expect(ApiErrorCode.VALIDATION_FAILED, () -> friends.request(me, me));
        verifyNoInteractions(repository, blocks);
        when(repository.lockActivePair(me, peer)).thenReturn(true);
        when(blocks.existsBetweenEitherDirection(me, peer)).thenReturn(true);
        expect(ApiErrorCode.USER_NOT_FOUND, () -> friends.request(me, peer));
        expect(ApiErrorCode.USER_NOT_FOUND, () -> friends.accept(me, peer));
        verify(repository, never()).send(any(), any());
        verify(repository, never()).connect(any(), any());
        verifyNoInteractions(activity);
    }

    @Test
    void appliesSendLimitAndRequiresExplicitAcceptanceOfCrossedRequest() {
        when(repository.lockActivePair(me, peer)).thenReturn(true);
        when(repository.state(me, peer)).thenReturn(FriendRepository.State.AVAILABLE,
                FriendRepository.State.RECEIVED, FriendRepository.State.COOLDOWN, FriendRepository.State.SENT);
        expect(ApiErrorCode.RATE_LIMITED, () -> friends.request(me, peer));
        expect(ApiErrorCode.FRIEND_REQUEST_PENDING, () -> friends.request(me, peer));
        expect(ApiErrorCode.RATE_LIMITED, () -> friends.request(me, peer));
        friends.request(me, peer);
        verify(repository, never()).send(any(), any());
        verify(repository, never()).connect(any(), any());
        verifyNoInteractions(activity);
    }

    @Test
    void acceptingConsumesTheInboundRequestExactlyOnce() {
        when(repository.lockActivePair(me, peer)).thenReturn(true);
        when(repository.close(peer, me)).thenReturn(true, false);
        friends.accept(me, peer);
        expect(ApiErrorCode.NOT_FOUND, () -> friends.accept(me, peer));
        verify(repository).connect(me, peer);
        verify(activity).removeFriendRequest(me, peer);
        verify(activity).record(peer, me, ActivityKind.FRIEND_ACCEPTED, me, null, null);
        verifyNoMoreInteractions(activity);
    }

    private static void expect(ApiErrorCode code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ApiException.class,
                error -> org.assertj.core.api.Assertions.assertThat(error.getCode()).isEqualTo(code));
    }
}
