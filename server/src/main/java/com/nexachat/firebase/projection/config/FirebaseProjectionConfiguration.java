package com.nexachat.firebase.projection.config;

import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.firebase.auth.support.FirebaseBridgeLock;
import com.nexachat.firebase.client.service.FirebaseRtdbClient;
import com.nexachat.firebase.config.config.FirebaseRealtimeAvailableCondition;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Conditional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Clock;
import com.nexachat.firebase.projection.listener.FirebaseAuthorizationProjectionListener;
import com.nexachat.firebase.projection.scheduler.FirebaseAuthorizationBackfillJob;
import com.nexachat.firebase.projection.scheduler.FirebaseAuthorizationLeaseSweepJob;
import com.nexachat.firebase.projection.service.FirebaseAuthorizationProjectionService;
import com.nexachat.firebase.projection.support.FirebaseProjectionMetrics;
import com.nexachat.firebase.projection.support.FirebaseProjectionRetryQueue;
/** Projection jobs and hooks are absent unless the S1 Firebase bridge is opted in. */
@Configuration(proxyBeanMethods = false)
@Conditional(FirebaseRealtimeAvailableCondition.class)
public class FirebaseProjectionConfiguration {

    @Bean
    public FirebaseProjectionMetrics firebaseProjectionMetrics(MeterRegistry registry) {
        return new FirebaseProjectionMetrics(registry);
    }

    @Bean
    public FirebaseAuthorizationProjectionService firebaseAuthorizationProjectionService(
            UserRepository users,
            ConversationRepository conversations,
            ConversationMemberRepository members,
            UserBlockRepository blocks,
            FirebaseRtdbClient rtdb,
            FirebaseBridgeLock locks,
            FirebaseProjectionMetrics metrics,
            PlatformTransactionManager transactionManager) {
        // A short always-new transaction per projection step: it commits and
        // releases all row locks + the pooled connection BEFORE the RTDB
        // HTTP write runs outside it.
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return new FirebaseAuthorizationProjectionService(
                users, conversations, members, blocks, rtdb, locks, metrics, transactionTemplate);
    }

    @Bean
    public FirebaseProjectionRetryQueue firebaseProjectionRetryQueue(FirebaseProjectionMetrics metrics) {
        return new FirebaseProjectionRetryQueue(Clock.systemUTC(), metrics);
    }

    @Bean
    public FirebaseAuthorizationProjectionListener firebaseAuthorizationProjectionListener(
            FirebaseAuthorizationProjectionService projections,
            FirebaseProjectionRetryQueue retries) {
        return new FirebaseAuthorizationProjectionListener(projections, retries);
    }

    @Bean
    public FirebaseAuthorizationBackfillJob firebaseAuthorizationBackfillJob(
            UserRepository users,
            ConversationRepository conversations,
            UserBlockRepository blocks,
            FirebaseAuthorizationProjectionService projections,
            FirebaseRtdbClient rtdb,
            FirebaseProjectionMetrics metrics) {
        return new FirebaseAuthorizationBackfillJob(users, conversations, blocks, projections, rtdb, metrics);
    }

    @Bean
    public FirebaseAuthorizationLeaseSweepJob firebaseAuthorizationLeaseSweepJob(
            UserRepository users,
            ConversationRepository conversations,
            FirebaseRtdbClient rtdb,
            FirebaseProjectionMetrics metrics) {
        return new FirebaseAuthorizationLeaseSweepJob(users, conversations, rtdb, Clock.systemUTC(), metrics);
    }
}
