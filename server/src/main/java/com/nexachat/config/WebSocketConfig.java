package com.nexachat.config;

import com.nexachat.ws.config.StompAuthChannelInterceptor;
import com.nexachat.ws.support.StompSessionWriteLockDecoratorFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;
import com.nexachat.config.properties.SecurityProperties;
/**
 * STOMP over raw WebSocket (plan §11.1/T12):
 *
 * <ul>
 *   <li>Endpoint {@code /ws} WITHOUT SockJS — the client is a native Android
 *       app, no browser fallback transport needed.</li>
 *   <li>{@code enableSimpleBroker("/topic","/queue")}: in-process fan-out;
 *       multi-instance would need a broker relay (documented limitation,
 *       §11.3.7).</li>
 *   <li>{@code setApplicationDestinationPrefixes("/app")}: SEND destinations
 *       routed to {@code @MessageMapping}.</li>
 *   <li>{@code setUserDestinationPrefix("/user")}: {@code /user/queue/inbox}
 *       and {@code /user/queue/errors} resolve per session.</li>
 * </ul>
 *
 * <p>Security lives at the STOMP layer, not the HTTP handshake (plan §13):
 * the HTTP upgrade is permitted through the security chain (see
 * {@code SecurityConfig}), then {@link StompAuthChannelInterceptor} enforces
 * authN on CONNECT and authZ on SUBSCRIBE/SEND — the JWT never travels in a
 * URL query param (access-log leak). Default path matcher stays in effect
 * ({@code AntPathMatcher} with '/' separator — verified for spring-messaging
 * 6.2.x), so {@code /app/conversations/{id}/messages} binds
 * {@code @DestinationVariable} cleanly while {@code /topic/conversations.{id}}
 * stays a literal segment.
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final StompAuthChannelInterceptor authChannelInterceptor;
    private final StompSessionWriteLockDecoratorFactory sessionWriteLockDecoratorFactory;
    private final SecurityProperties securityProperties;
    private final int inboundCorePoolSize;
    private final int inboundMaxPoolSize;
    private final int inboundQueueCapacity;

    public WebSocketConfig(StompAuthChannelInterceptor authChannelInterceptor,
                           StompSessionWriteLockDecoratorFactory sessionWriteLockDecoratorFactory,
                           SecurityProperties securityProperties) {
        this(authChannelInterceptor, sessionWriteLockDecoratorFactory, securityProperties, 4, 8, 500);
    }

    @Autowired
    public WebSocketConfig(StompAuthChannelInterceptor authChannelInterceptor,
                           StompSessionWriteLockDecoratorFactory sessionWriteLockDecoratorFactory,
                           SecurityProperties securityProperties,
                           @Value("${nexachat.ws.inbound-core-pool-size:4}") int inboundCorePoolSize,
                           @Value("${nexachat.ws.inbound-max-pool-size:8}") int inboundMaxPoolSize,
                           @Value("${nexachat.ws.inbound-queue-capacity:500}") int inboundQueueCapacity) {
        this.authChannelInterceptor = authChannelInterceptor;
        this.sessionWriteLockDecoratorFactory = sessionWriteLockDecoratorFactory;
        this.securityProperties = securityProperties;
        this.inboundCorePoolSize = Math.max(1, inboundCorePoolSize);
        this.inboundMaxPoolSize = Math.max(this.inboundCorePoolSize, inboundMaxPoolSize);
        this.inboundQueueCapacity = Math.max(16, inboundQueueCapacity);
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry
                .addEndpoint("/ws")
                // Same per-environment allow-list as REST CORS. A native client
                // sends no Origin header, which the handshake interceptor admits
                // regardless; a browser origin outside the list is rejected.
                .setAllowedOrigins(securityProperties.corsAllowedOrigins().toArray(new String[0]));
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.configureBrokerChannel().interceptors(authChannelInterceptor);
        // The SimpleBroker only answers the client heart-beat header when it has a
        // scheduler; without one the server advertises 0,0 and an idle socket
        // (e.g. a ringing caller) trips the client's 30 s liveness guard.
        registry.enableSimpleBroker("/topic", "/queue")
                .setHeartbeatValue(new long[] {10_000, 10_000})
                .setTaskScheduler(brokerHeartbeatScheduler());
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
    }

    private ThreadPoolTaskScheduler brokerHeartbeatScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("stomp-heartbeat-");
        scheduler.setDaemon(true);
        scheduler.initialize();
        return scheduler;
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        // Frames block on Postgres round-trips (auth probe, membership), so
        // the default pool — 2xCPU, i.e. 2 threads under the Render Free
        // ActiveProcessorCount=1 — serializes concurrent SEND/SUBSCRIBE work.
        // A small IO-sized pool overlaps those waits; a bounded queue keeps
        // backpressure real instead of queueing unboundedly.
        registration.taskExecutor()
                .corePoolSize(inboundCorePoolSize)
                .maxPoolSize(inboundMaxPoolSize)
                .queueCapacity(inboundQueueCapacity);
        registration.interceptors(authChannelInterceptor);
    }

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registration) {
        registration.addDecoratorFactory(sessionWriteLockDecoratorFactory);
    }
}
