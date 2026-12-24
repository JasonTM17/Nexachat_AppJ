package com.nexachat.friend.service;

import com.nexachat.activity.dto.ActivityModels.ActivityKind;
import com.nexachat.activity.service.ActivityService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.repository.UserBlockRepository;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.*;
import com.nexachat.friend.repository.FriendRepository;
public class FriendServiceTest {
    private final FriendRepository repository = mock(FriendRepository.class);
    private final UserBlockRepository blocks = mock(UserBlockRepository.class);
    private final ActivityService activity = mock(ActivityService.class);
    private final FriendService friends = new FriendService(repository, blocks, activity,
            mock(com.nexachat.presence.support.PresenceSessionState.class));
    private final UUID me = UUID.randomUUID();
    private final UUID peer = UUID.randomUUID();

    @Test
    public void rejectsSelfAndBlockedTargetsBeforeRecordingAnything() {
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
    public void appliesSendLimitAndRequiresExplicitAcceptanceOfCrossedRequest() {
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
    public void cooldownRejectionCarriesRetryAfterSeconds() {
        when(repository.lockActivePair(me, peer)).thenReturn(true);
        when(repository.state(me, peer)).thenReturn(FriendRepository.State.COOLDOWN);
        when(repository.cooldownRetryAfterSeconds(me, peer)).thenReturn(3600L);

        ApiException error = catchThrowableOfType(() -> friends.request(me, peer), ApiException.class);

        assertThat(error.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(error.getDetails()).containsEntry("retryAfterSeconds", 3600L);
        verify(repository, never()).send(any(), any());
        verifyNoInteractions(activity);
    }

    @Test
    public void capacityRejectionCarriesRetryAfterSeconds() {
        when(repository.lockActivePair(me, peer)).thenReturn(true);
        when(repository.state(me, peer)).thenReturn(FriendRepository.State.AVAILABLE);
        when(repository.hasCapacity(me)).thenReturn(false);
        when(repository.capacityRetryAfterSeconds(me)).thenReturn(7200L);

        ApiException error = catchThrowableOfType(() -> friends.request(me, peer), ApiException.class);

        assertThat(error.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(error.getDetails()).containsEntry("retryAfterSeconds", 7200L);
        verify(repository, never()).send(any(), any());
        verifyNoInteractions(activity);
    }

    @Test
    public void acceptingConsumesTheInboundRequestExactlyOnce() {
        when(repository.lockActivePair(me, peer)).thenReturn(true);
        when(repository.close(peer, me)).thenReturn(true, false);
        friends.accept(me, peer);
        expect(ApiErrorCode.NOT_FOUND, () -> friends.accept(me, peer));
        verify(repository).connect(me, peer);
        verify(activity).removeFriendRequest(me, peer);
        verify(activity).record(peer, me, ActivityKind.FRIEND_ACCEPTED, me, null, null);
        verifyNoMoreInteractions(activity);
    }

    @Test
    public void acceptIsIdempotentOnceThePairIsAlreadyMutual() {
        when(repository.lockActivePair(me, peer)).thenReturn(true);
        when(repository.mutual(me, peer)).thenReturn(true);

        friends.accept(me, peer);

        verify(repository, never()).close(any(), any());
        verify(repository, never()).connect(any(), any());
        verifyNoInteractions(activity);
    }

    @Test
    public void declineAndCancelAreIdempotentAfterTheirRequestWasClosed() {
        when(repository.lockActivePair(me, peer)).thenReturn(true);
        when(repository.close(peer, me)).thenReturn(false);
        when(repository.closed(peer, me)).thenReturn(true);
        friends.decline(me, peer);

        when(repository.close(me, peer)).thenReturn(false);
        when(repository.closed(me, peer)).thenReturn(true);
        friends.cancel(me, peer);

        verifyNoInteractions(activity);
    }

    @Test
    public void declineAndCancelStillReportMissingRequests() {
        when(repository.lockActivePair(me, peer)).thenReturn(true);
        when(repository.close(peer, me)).thenReturn(false);
        when(repository.closed(peer, me)).thenReturn(false);
        expect(ApiErrorCode.NOT_FOUND, () -> friends.decline(me, peer));

        when(repository.close(me, peer)).thenReturn(false);
        when(repository.closed(me, peer)).thenReturn(false);
        expect(ApiErrorCode.NOT_FOUND, () -> friends.cancel(me, peer));
    }

    private static void expect(ApiErrorCode code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ApiException.class,
                error -> assertThat(error.getCode()).isEqualTo(code));
    }
}
