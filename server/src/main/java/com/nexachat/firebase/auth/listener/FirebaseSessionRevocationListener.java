package com.nexachat.firebase.auth.listener;

import com.nexachat.auth.event.AccessTokensRevokedEvent;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.firebase.support.FirebaseFailures;
import com.nexachat.firebase.client.service.FirebaseRtdbClient;
import com.nexachat.firebase.projection.support.FirebaseProjectionRetryQueue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import java.util.List;
import java.util.UUID;
import com.nexachat.firebase.auth.service.FirebaseAdminClient;
import com.nexachat.firebase.auth.support.FirebaseBridgeLock;
/** Best-effort remote cleanup after the durable Nexa access-token cutoff commits. */
public final class FirebaseSessionRevocationListener {

    private static final Logger log = LoggerFactory.getLogger(FirebaseSessionRevocationListener.class);

    private final FirebaseBridgeLock locks;
    private final FirebaseRtdbClient rtdb;
    private final FirebaseAdminClient admin;
    private final ConversationMemberRepository members;
    private final FirebaseProjectionRetryQueue retries;

    public FirebaseSessionRevocationListener(FirebaseBridgeLock locks,
                                             FirebaseRtdbClient rtdb,
                                             FirebaseAdminClient admin,
                                             ConversationMemberRepository members,
                                             FirebaseProjectionRetryQueue retries) {
        this.locks = locks;
        this.rtdb = rtdb;
        this.admin = admin;
        this.members = members;
        this.retries = retries;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onAccessTokensRevoked(AccessTokensRevokedEvent event) {
        UUID userId = event.userId();
        try {
            locks.withUserLock(userId, () -> revoke(userId));
        } catch (RuntimeException failure) {
            log.warn("Firebase realtime session revocation failed ({})", FirebaseFailures.describe(failure));
            boolean queued = retries.enqueue("session-revocation:" + userId,
                    () -> locks.withUserLock(userId, () -> revoke(userId)));
            if (!queued) {
                log.error("Firebase realtime session revocation could not be queued");
            }
        }
    }

    private void revoke(UUID userId) {
        List<UUID> conversationIds = members.findConversationIdsByUserId(userId);
        rtdb.revokeUser(userId, conversationIds);
        admin.revokeRefreshTokens(userId.toString());
    }
}
