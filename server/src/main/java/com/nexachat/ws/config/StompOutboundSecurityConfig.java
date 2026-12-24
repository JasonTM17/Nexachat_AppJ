package com.nexachat.ws.config;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
/** Registers authenticated-session, recipient and receipt-privacy checks on server-to-client deliveries. */
@Configuration
public class StompOutboundSecurityConfig implements WebSocketMessageBrokerConfigurer {

    private final StompConversationMembershipOutboundInterceptor membershipInterceptor;
    private final StompSeenPrivacyOutboundInterceptor seenPrivacyInterceptor;
    private final StompAuthChannelInterceptor revocationGuard;
    private final int outboundCorePoolSize;
    private final int outboundMaxPoolSize;
    private final int outboundQueueCapacity;

    public StompOutboundSecurityConfig(
            StompConversationMembershipOutboundInterceptor membershipInterceptor,
            StompSeenPrivacyOutboundInterceptor seenPrivacyInterceptor,
            StompAuthChannelInterceptor revocationGuard) {
        this(membershipInterceptor, seenPrivacyInterceptor, revocationGuard, 4, 8, 1000);
    }

    @Autowired
    public StompOutboundSecurityConfig(
            StompConversationMembershipOutboundInterceptor membershipInterceptor,
            StompSeenPrivacyOutboundInterceptor seenPrivacyInterceptor,
            StompAuthChannelInterceptor revocationGuard,
            @Value("${nexachat.ws.outbound-core-pool-size:4}") int outboundCorePoolSize,
            @Value("${nexachat.ws.outbound-max-pool-size:8}") int outboundMaxPoolSize,
            @Value("${nexachat.ws.outbound-queue-capacity:1000}") int outboundQueueCapacity) {
        this.membershipInterceptor = membershipInterceptor;
        this.seenPrivacyInterceptor = seenPrivacyInterceptor;
        this.revocationGuard = revocationGuard;
        this.outboundCorePoolSize = Math.max(1, outboundCorePoolSize);
        this.outboundMaxPoolSize = Math.max(this.outboundCorePoolSize, outboundMaxPoolSize);
        this.outboundQueueCapacity = Math.max(16, outboundQueueCapacity);
    }

    @Override
    public void configureClientOutboundChannel(ChannelRegistration registration) {
        // Per-recipient delivery frames run blocking membership/privacy
        // probes; the default pool (2xCPU = 2 threads on Render Free)
        // serializes fan-out. A small pool overlaps the Neon waits; the
        // bounded queue keeps overload backpressured rather than queued
        // unboundedly.
        registration.taskExecutor()
                .corePoolSize(outboundCorePoolSize)
                .maxPoolSize(outboundMaxPoolSize)
                .queueCapacity(outboundQueueCapacity);
        registration.interceptors(revocationGuard, membershipInterceptor, seenPrivacyInterceptor);
    }
}
