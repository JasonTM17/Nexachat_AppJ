package com.nexachat.firebase.projection.scheduler;

import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.firebase.support.FirebaseFailures;
import com.nexachat.firebase.client.service.FirebaseRtdbClient;
import com.nexachat.user.event.UserBlockChangedEvent;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import com.nexachat.firebase.projection.service.FirebaseAuthorizationProjectionService;
import com.nexachat.firebase.projection.support.FirebaseProjectionMetrics;
/** Bounded-keyset account and direct-reader reconciliation after server startup. */
public class FirebaseAuthorizationBackfillJob {

    public static final int PAGE_SIZE = 200;
    private static final Logger log = LoggerFactory.getLogger(FirebaseAuthorizationBackfillJob.class);

    private final UserRepository users;
    private final ConversationRepository conversations;
    private final UserBlockRepository blocks;
    private final FirebaseAuthorizationProjectionService projections;
    private final FirebaseRtdbClient rtdb;
    private final FirebaseProjectionMetrics metrics;
    private final AtomicBoolean running = new AtomicBoolean();
    private static final int PRESENCE_MIGRATION_BATCH_SIZE = 100;

    public FirebaseAuthorizationBackfillJob(UserRepository users,
                                            ConversationRepository conversations,
                                            UserBlockRepository blocks,
                                            FirebaseAuthorizationProjectionService projections,
                                            FirebaseRtdbClient rtdb,
                                            FirebaseProjectionMetrics metrics) {
        this.users = users;
        this.conversations = conversations;
        this.blocks = blocks;
        this.projections = projections;
        this.rtdb = rtdb;
        this.metrics = metrics;
    }

    /**
     * Legacy wiring kept for tests that do not exercise the block-edge
     * backfill: behaves as if no block edges exist.
     */
    public FirebaseAuthorizationBackfillJob(UserRepository users,
                                            ConversationRepository conversations,
                                            FirebaseAuthorizationProjectionService projections,
                                            FirebaseRtdbClient rtdb,
                                            FirebaseProjectionMetrics metrics) {
        this(users, conversations, null, projections, rtdb, metrics);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void closeAdmissionUntilReconciled() {
        try {
            metrics.write("control", () -> rtdb.applyAuthorizationProjection(Map.of("control/enabled", false)));
        } catch (RuntimeException failure) {
            log.warn("Firebase authorization admission could not be closed at startup ({})",
                    FirebaseFailures.describe(failure));
        }
    }

    @Scheduled(fixedDelayString = "${nexachat.firebase.projection.backfill-interval-ms:3600000}",
            initialDelayString = "${nexachat.firebase.projection.backfill-initial-delay-ms:10000}")
    public void scheduledBackfill() {
        try {
            backfill();
        } catch (RuntimeException failure) {
            log.warn("Firebase authorization backfill did not complete ({})",
                    FirebaseFailures.describe(failure));
        }
    }

    /** Exposed for deterministic fake-client tests and controlled operator runs. */
    public void backfill() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            rtdb.applyAuthorizationProjection(Map.of("control/enabled", false));
            if (rtdb.isAdministrativelyDisabled()) {
                return;
            }
            boolean migratePresencePrivacy = !rtdb.presencePrivacyMigrationComplete();
            UUID afterUserId = null;
            while (true) {
                var page = users.findIdsAfter(afterUserId, PageRequest.of(0, PAGE_SIZE));
                if (page.isEmpty()) {
                    break;
                }
                for (UUID userId : page) {
                    if (migratePresencePrivacy) {
                        while (rtdb.removeLegacyOfflinePresenceEntries(userId, PRESENCE_MIGRATION_BATCH_SIZE)
                                == PRESENCE_MIGRATION_BATCH_SIZE) {
                            // Keep requesting bounded pages until every legacy timestamp row has been handled.
                        }
                    }
                    projections.refreshAccount(userId);
                }
                metrics.backfillRows("accounts", page.size());
                afterUserId = page.get(page.size() - 1);
            }

            UUID afterConversationId = null;
            while (true) {
                var page = conversations.findIdsAfterByType(
                        afterConversationId, Conversation.Type.DIRECT, PageRequest.of(0, PAGE_SIZE));
                if (page.isEmpty()) {
                    break;
                }
                for (UUID conversationId : page) {
                    projections.reconcileConversation(conversationId);
                }
                metrics.backfillRows("direct-readers", page.size());
                afterConversationId = page.get(page.size() - 1);
            }

            // Reconcile every stored block edge into the RTDB blocked mirror,
            // bounded keyset pagination over user_blocks.
            if (blocks != null) {
                UUID afterBlockerId = null;
                UUID afterBlockedId = null;
                while (true) {
                    var page = blocks.findBlockEdgesAfter(
                            afterBlockerId, afterBlockedId, PageRequest.of(0, PAGE_SIZE));
                    if (page.isEmpty()) {
                        break;
                    }
                    for (UserBlockChangedEvent edge : page) {
                        projections.syncBlockEdge(edge.blockerId(), edge.blockedId());
                    }
                    metrics.backfillRows("blocked-edges", page.size());
                    UserBlockChangedEvent last = page.get(page.size() - 1);
                    afterBlockerId = last.blockerId();
                    afterBlockedId = last.blockedId();
                }
            }
            if (rtdb.isAdministrativelyDisabled()) {
                return;
            }
            Map<String, Object> admission = new java.util.LinkedHashMap<>();
            admission.put("control/enabled", true);
            if (migratePresencePrivacy) {
                admission.put("control/presencePrivacyVersion", 2);
            }
            metrics.write("control", () -> rtdb.applyAuthorizationProjection(admission));
        } finally {
            running.set(false);
        }
    }
}
