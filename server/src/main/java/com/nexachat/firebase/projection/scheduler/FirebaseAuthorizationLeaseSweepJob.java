package com.nexachat.firebase.projection.scheduler;

import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.firebase.client.exception.FirebaseProviderException;
import com.nexachat.firebase.client.service.FirebaseRtdbClient;
import com.nexachat.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import java.time.Clock;
import java.util.UUID;
import com.nexachat.firebase.projection.support.FirebaseProjectionMetrics;
/** Bounded sweeps for expired RTDB bridge, membership, typing, and presence leases. */
public class FirebaseAuthorizationLeaseSweepJob {

    private static final Logger log = LoggerFactory.getLogger(FirebaseAuthorizationLeaseSweepJob.class);

    public static final int PAGE_SIZE = 100;
    public static final int CHILD_BATCH_SIZE = 100;

    private final UserRepository users;
    private final ConversationRepository conversations;
    private final FirebaseRtdbClient rtdb;
    private final Clock clock;
    private final FirebaseProjectionMetrics metrics;
    private UUID conversationCursor;
    private UUID userCursor;

    public FirebaseAuthorizationLeaseSweepJob(UserRepository users,
                                              ConversationRepository conversations,
                                              FirebaseRtdbClient rtdb,
                                              Clock clock,
                                              FirebaseProjectionMetrics metrics) {
        this.users = users;
        this.conversations = conversations;
        this.rtdb = rtdb;
        this.clock = clock;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${nexachat.firebase.projection.lease-sweep-interval-ms:60000}",
            initialDelayString = "${nexachat.firebase.projection.lease-sweep-initial-delay-ms:15000}")
    public void scheduledSweep() {
        try {
            sweepOneBatch();
        } catch (FirebaseProviderException exception) {
            log.warn("Firebase lease sweep skipped: {}", exception.getMessage());
        }
    }

    /** Runs one keyset page, keeping work bounded and safe to repeat after restart. */
    public void sweepOneBatch() {
        long now = clock.millis();
        var conversationPage = conversations.findIdsAfter(conversationCursor, PageRequest.of(0, PAGE_SIZE));
        for (UUID conversationId : conversationPage) {
            metrics.expiredRows("members", rtdb.deleteExpiredChildren(
                    "members/" + conversationId, "$value", now, CHILD_BATCH_SIZE));
            metrics.expiredRows("typing", rtdb.deleteExpiredChildren(
                    "typing/" + conversationId, "expiresAt", now, CHILD_BATCH_SIZE));
            conversationCursor = conversationId;
        }
        if (conversationPage.size() < PAGE_SIZE) {
            conversationCursor = null;
        }

        var userPage = users.findIdsAfter(userCursor, PageRequest.of(0, PAGE_SIZE));
        for (UUID userId : userPage) {
            metrics.expiredRows("sessions", rtdb.deleteExpiredChildren(
                    "sessions/" + userId, "until", now, CHILD_BATCH_SIZE));
            metrics.expiredRows("presence", rtdb.expirePresenceEntries(userId, now, CHILD_BATCH_SIZE));
            userCursor = userId;
        }
        if (userPage.size() < PAGE_SIZE) {
            userCursor = null;
        }
        metrics.expiredRows("calls", rtdb.deleteExpiredChildren(
                "calls", "expiresAt", now, CHILD_BATCH_SIZE));
    }
}
