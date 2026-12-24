package com.nexachat.firebase.projection.listener;

import com.nexachat.conversation.event.ConversationMembershipChangedEvent;
import com.nexachat.firebase.client.exception.FirebaseProviderException;
import com.nexachat.user.event.UserAccountDeletedEvent;
import com.nexachat.user.event.UserAccountCreatedEvent;
import com.nexachat.user.event.UserBlockChangedEvent;
import com.nexachat.user.event.UserPresenceVisibilityChangedEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import com.nexachat.firebase.projection.service.FirebaseAuthorizationProjectionService;
import com.nexachat.firebase.projection.support.FirebaseProjectionMetrics;
import com.nexachat.firebase.projection.support.FirebaseProjectionRetryQueue;
public class FirebaseAuthorizationProjectionListenerTest {

    private static final UUID USER_ID = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID CONVERSATION_ID = UUID.fromString("22222222-2222-4222-8222-222222222222");

    @Test
    public void removalIsAppliedBeforeConversationReconciliation() {
        FirebaseAuthorizationProjectionService projections = mock(FirebaseAuthorizationProjectionService.class);
        FirebaseProjectionRetryQueue retries = new FirebaseProjectionRetryQueue(
                Clock.systemUTC(), new FirebaseProjectionMetrics(new SimpleMeterRegistry()));
        FirebaseAuthorizationProjectionListener listener =
                new FirebaseAuthorizationProjectionListener(projections, retries);

        listener.onMembershipChanged(new ConversationMembershipChangedEvent(
                CONVERSATION_ID, List.of(USER_ID)));

        var order = inOrder(projections);
        order.verify(projections).revokeMember(CONVERSATION_ID, USER_ID);
        order.verify(projections).reconcileConversation(CONVERSATION_ID);
    }

    @Test
    public void failedPrivacyHideIsQueuedAndDoesNotReturnSuccess() {
        FirebaseAuthorizationProjectionService projections = mock(FirebaseAuthorizationProjectionService.class);
        FirebaseProjectionRetryQueue retries = new FirebaseProjectionRetryQueue(Clock.fixed(
                Instant.parse("2026-11-10T12:00:00Z"), ZoneOffset.UTC),
                new FirebaseProjectionMetrics(new SimpleMeterRegistry()));
        FirebaseAuthorizationProjectionListener listener =
                new FirebaseAuthorizationProjectionListener(projections, retries);
        doThrow(new IllegalStateException("provider failure")).when(projections).refreshAccount(USER_ID);

        assertThatThrownBy(() -> listener.onPresenceVisibilityChanged(
                new UserPresenceVisibilityChangedEvent(USER_ID, false)))
                .isInstanceOf(FirebaseProviderException.class);
        org.assertj.core.api.Assertions.assertThat(retries.pendingCount()).isEqualTo(1);
    }

    @Test
    public void failedPrivacyHideAtQueueCapacityIsRejectedAndDoesNotReturnSuccess() {
        FirebaseAuthorizationProjectionService projections = mock(FirebaseAuthorizationProjectionService.class);
        FirebaseProjectionRetryQueue retries = new FirebaseProjectionRetryQueue(
                Clock.systemUTC(), new FirebaseProjectionMetrics(new SimpleMeterRegistry()), 1);
        retries.enqueue("other:pending", () -> { });
        FirebaseAuthorizationProjectionListener listener =
                new FirebaseAuthorizationProjectionListener(projections, retries);
        doThrow(new IllegalStateException("provider failure")).when(projections).refreshAccount(USER_ID);

        assertThatThrownBy(() -> listener.onPresenceVisibilityChanged(
                new UserPresenceVisibilityChangedEvent(USER_ID, false)))
                .isInstanceOf(FirebaseProviderException.class)
                .hasMessage("Firebase authorization deny update could not be queued");
        org.assertj.core.api.Assertions.assertThat(retries.pendingCount()).isEqualTo(1);
    }

    @Test
    public void blockEdgeChangeProjectsTheBlockedMirror() {
        FirebaseAuthorizationProjectionService projections = mock(FirebaseAuthorizationProjectionService.class);
        FirebaseProjectionRetryQueue retries = new FirebaseProjectionRetryQueue(
                Clock.systemUTC(), new FirebaseProjectionMetrics(new SimpleMeterRegistry()));
        FirebaseAuthorizationProjectionListener listener =
                new FirebaseAuthorizationProjectionListener(projections, retries);

        listener.onUserBlockChanged(new UserBlockChangedEvent(USER_ID, CONVERSATION_ID, true));
        listener.onUserBlockChanged(new UserBlockChangedEvent(USER_ID, CONVERSATION_ID, false));

        var order = inOrder(projections);
        order.verify(projections, org.mockito.Mockito.times(2)).syncBlockEdge(USER_ID, CONVERSATION_ID);
    }

    @Test
    public void failedBlockProjectionIsQueuedAndFailsClosed() {
        FirebaseAuthorizationProjectionService projections = mock(FirebaseAuthorizationProjectionService.class);
        FirebaseProjectionRetryQueue retries = new FirebaseProjectionRetryQueue(
                Clock.systemUTC(), new FirebaseProjectionMetrics(new SimpleMeterRegistry()));
        FirebaseAuthorizationProjectionListener listener =
                new FirebaseAuthorizationProjectionListener(projections, retries);
        doThrow(new IllegalStateException("provider failure")).when(projections)
                .syncBlockEdge(USER_ID, CONVERSATION_ID);

        // A block denial must land: the failure is queued for retry and re-thrown.
        assertThatThrownBy(() -> listener.onUserBlockChanged(
                new UserBlockChangedEvent(USER_ID, CONVERSATION_ID, true)))
                .isInstanceOf(FirebaseProviderException.class);
        org.assertj.core.api.Assertions.assertThat(retries.pendingCount()).isEqualTo(1);

        // An unblock denial is best-effort: the same retry key is already
        // pending (deduped), but it is not re-thrown.
        listener.onUserBlockChanged(new UserBlockChangedEvent(USER_ID, CONVERSATION_ID, false));
        org.assertj.core.api.Assertions.assertThat(retries.pendingCount()).isEqualTo(1);
    }

    @Test
    public void accountCreationAndDeletionEventsReachTheirProjectionHooks() {
        FirebaseAuthorizationProjectionService projections = mock(FirebaseAuthorizationProjectionService.class);
        FirebaseProjectionRetryQueue retries = new FirebaseProjectionRetryQueue(
                Clock.systemUTC(), new FirebaseProjectionMetrics(new SimpleMeterRegistry()));
        FirebaseAuthorizationProjectionListener listener =
                new FirebaseAuthorizationProjectionListener(projections, retries);
        UserAccountDeletedEvent deleted = new UserAccountDeletedEvent(
                USER_ID, List.of(CONVERSATION_ID), List.of(), List.of(), List.of());

        listener.onAccountCreated(new UserAccountCreatedEvent(USER_ID));
        listener.onAccountDeleted(deleted);

        var order = inOrder(projections);
        order.verify(projections).refreshAccount(USER_ID);
        order.verify(projections).deleteAccount(deleted);
    }
}
