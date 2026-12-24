package com.nexachat.firebase.projection.listener;

import com.nexachat.conversation.event.ConversationMembershipChangedEvent;
import com.nexachat.firebase.support.FirebaseFailures;
import com.nexachat.firebase.client.exception.FirebaseProviderException;
import com.nexachat.user.event.UserAccountDeletedEvent;
import com.nexachat.user.event.UserAccountCreatedEvent;
import com.nexachat.user.event.UserBlockChangedEvent;
import com.nexachat.user.event.UserPresenceVisibilityChangedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import com.nexachat.firebase.projection.service.FirebaseAuthorizationProjectionService;
import com.nexachat.firebase.projection.support.FirebaseProjectionRetryQueue;
/** Applies current PostgreSQL authorization state after its transaction commits. */
public class FirebaseAuthorizationProjectionListener {

    private static final Logger log = LoggerFactory.getLogger(FirebaseAuthorizationProjectionListener.class);

    private final FirebaseAuthorizationProjectionService projections;
    private final FirebaseProjectionRetryQueue retries;

    public FirebaseAuthorizationProjectionListener(FirebaseAuthorizationProjectionService projections,
                                                   FirebaseProjectionRetryQueue retries) {
        this.projections = projections;
        this.retries = retries;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMembershipChanged(ConversationMembershipChangedEvent event) {
        for (var removedUserId : event.removedUserIds()) {
            runOrQueue("member:" + event.conversationId() + ":" + removedUserId,
                    () -> projections.revokeMember(event.conversationId(), removedUserId), true);
        }
        runOrQueue("conversation:" + event.conversationId(),
                () -> projections.reconcileConversation(event.conversationId()), false);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onAccountCreated(UserAccountCreatedEvent event) {
        runOrQueue("account:" + event.userId(),
                () -> projections.refreshAccount(event.userId()), false);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onPresenceVisibilityChanged(UserPresenceVisibilityChangedEvent event) {
        runOrQueue("account:" + event.userId(),
                () -> projections.refreshAccount(event.userId()), !event.showPresence());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onAccountDeleted(UserAccountDeletedEvent event) {
        runOrQueue("deleted-account:" + event.userId(),
                () -> projections.deleteAccount(event), true);
    }

    /**
     * Projects the {@code blocked/{blocker}/{blocked}} RTDB edge after a
     * block or unblock commits. A block denial must land (fail closed), so a
     * failed projection is retried via the queue and re-thrown; an unblock
     * is best-effort like the other mirror writes.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onUserBlockChanged(UserBlockChangedEvent event) {
        runOrQueue("block:" + event.blockerId() + ":" + event.blockedId(),
                () -> projections.syncBlockEdge(event.blockerId(), event.blockedId()),
                event.blocked());
    }

    private void runOrQueue(String key, Runnable operation, boolean denyMustSucceed) {
        try {
            operation.run();
        } catch (RuntimeException failure) {
            boolean queued = retries.enqueue(key, operation);
            if (queued) {
                log.warn("Firebase authorization projection deferred ({})",
                        FirebaseFailures.describe(failure));
            } else {
                log.error("Firebase authorization projection retry was rejected ({})",
                        FirebaseFailures.describe(failure));
            }
            if (denyMustSucceed) {
                throw new FirebaseProviderException(queued
                        ? "Firebase authorization deny update did not complete"
                        : "Firebase authorization deny update could not be queued");
            }
        }
    }
}
