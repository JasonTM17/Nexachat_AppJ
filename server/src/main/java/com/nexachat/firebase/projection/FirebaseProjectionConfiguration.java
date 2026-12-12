package com.nexachat.firebase.projection;

import com.nexachat.conversation.ConversationMemberRepository;
import com.nexachat.conversation.ConversationRepository;
import com.nexachat.firebase.auth.FirebaseBridgeLock;
import com.nexachat.firebase.client.FirebaseRtdbClient;
import com.nexachat.firebase.config.FirebaseRealtimeAvailableCondition;
import com.nexachat.user.UserBlockRepository;
import com.nexachat.user.UserRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Conditional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;

/** Projection jobs and hooks are absent unless the S1 Firebase bridge is opted in. */
@Configuration(proxyBeanMethods = false)
@Conditional(FirebaseRealtimeAvailableCondition.class)
public class FirebaseProjectionConfiguration {

    @Bean
    FirebaseProjectionMetrics firebaseProjectionMetrics(MeterRegistry registry) {
        return new FirebaseProjectionMetrics(registry);
    }

    @Bean
    FirebaseAuthorizationProjectionService firebaseAuthorizationProjectionService(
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
    FirebaseProjectionRetryQueue firebaseProjectionRetryQueue(FirebaseProjectionMetrics metrics) {
        return new FirebaseProjectionRetryQueue(Clock.systemUTC(), metrics);
    }

    @Bean
    FirebaseAuthorizationProjectionListener firebaseAuthorizationProjectionListener(
            FirebaseAuthorizationProjectionService projections,
            FirebaseProjectionRetryQueue retries) {
        return new FirebaseAuthorizationProjectionListener(projections, retries);
    }

    @Bean
    FirebaseAuthorizationBackfillJob firebaseAuthorizationBackfillJob(
            UserRepository users,
            ConversationRepository conversations,
            UserBlockRepository blocks,
            FirebaseAuthorizationProjectionService projections,
            FirebaseRtdbClient rtdb,
            FirebaseProjectionMetrics metrics) {
        return new FirebaseAuthorizationBackfillJob(users, conversations, blocks, projections, rtdb, metrics);
    }

    @Bean
    FirebaseAuthorizationLeaseSweepJob firebaseAuthorizationLeaseSweepJob(
            UserRepository users,
            ConversationRepository conversations,
            FirebaseRtdbClient rtdb,
            FirebaseProjectionMetrics metrics) {
        return new FirebaseAuthorizationLeaseSweepJob(users, conversations, rtdb, Clock.systemUTC(), metrics);
    }
}
