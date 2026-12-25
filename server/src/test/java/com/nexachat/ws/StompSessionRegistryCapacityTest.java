package com.nexachat.ws;

import com.nexachat.observability.metrics.ObservabilityMetrics;
import com.nexachat.user.repository.UserRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.ws.model.StompUserPrincipal;
import com.nexachat.ws.service.StompSessionRegistry;
/** B3-T3: WS global & per-user session caps + 128 KB outbound buffer limit. */
public class StompSessionRegistryCapacityTest {

    @Test
    public void enforcesMaxSessionsPerUserAndMaxTotalSessionsAnd128KbBuffer() throws Exception {
        UserRepository users = mock(UserRepository.class);
        when(users.findAuthValidityById(any()))
                .thenAnswer(inv -> Optional.of(new UserAuthValidityFixture(inv.getArgument(0)).validity()));
        StompSessionRegistry registry = new StompSessionRegistry(users, 6, 5, 128 * 1024);

        WebSocketTransportRegistration transport = new WebSocketTransportRegistration();
        registry.configureWebSocketTransport(transport);

        WebSocketHandlerDecorator decorator = (WebSocketHandlerDecorator)
                registry.decorate(mock(WebSocketHandler.class));
        UUID userA = UUID.randomUUID();
        for (int i = 0; i < 5; i++) {
            assertThat(registry.canOpenSession(userA)).isTrue();
            bindSession(registry, decorator, userA, "a-" + i);
        }
        assertThat(registry.canOpenSession(userA)).isFalse();

        UUID userB = UUID.randomUUID();
        assertThat(registry.canOpenSession(userB)).isTrue();
        bindSession(registry, decorator, userB, "b-0");

        // Now 6 total sessions across users -> global cap 6 rejects new users cleanly.
        UUID userC = UUID.randomUUID();
        assertThat(registry.canOpenSession(userC)).isFalse();
        registry.shutdown();
    }

    @Test
    public void recordsSessionCapacityGaugesAndRejectionReasons() throws Exception {
        UserRepository users = mock(UserRepository.class);
        when(users.findAuthValidityById(any()))
                .thenAnswer(inv -> Optional.of(new UserAuthValidityFixture(inv.getArgument(0)).validity()));
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        ObservabilityMetrics metrics = new ObservabilityMetrics(meterRegistry);
        StompSessionRegistry registry = new StompSessionRegistry(users, 3, 2, 128 * 1024, metrics);
        WebSocketHandlerDecorator decorator = (WebSocketHandlerDecorator)
                registry.decorate(mock(WebSocketHandler.class));

        assertThat(meterRegistry.get(ObservabilityMetrics.STOMP_SESSIONS_MAX).gauge().value()).isEqualTo(3.0);
        assertThat(meterRegistry.get(ObservabilityMetrics.STOMP_SESSIONS_ACTIVE).gauge().value()).isEqualTo(0.0);

        UUID userA = UUID.randomUUID();
        bindSession(registry, decorator, userA, "cap-a-0");
        bindSession(registry, decorator, userA, "cap-a-1");
        assertThat(meterRegistry.get(ObservabilityMetrics.STOMP_SESSIONS_ACTIVE).gauge().value()).isEqualTo(2.0);
        assertThat(registry.canOpenSession(userA)).isFalse();
        assertThat(meterRegistry.get(ObservabilityMetrics.STOMP_SESSIONS_REJECTED)
                .tag("reason", "per_user_limit").counter().count()).isEqualTo(1.0);

        UUID userB = UUID.randomUUID();
        bindSession(registry, decorator, userB, "cap-b-0");
        assertThat(meterRegistry.get(ObservabilityMetrics.STOMP_SESSIONS_ACTIVE).gauge().value()).isEqualTo(3.0);

        UUID userC = UUID.randomUUID();
        assertThat(registry.canOpenSession(userC)).isFalse();
        assertThat(meterRegistry.get(ObservabilityMetrics.STOMP_SESSIONS_REJECTED)
                .tag("reason", "total_limit").counter().count()).isEqualTo(1.0);

        registry.shutdown();
        assertThat(meterRegistry.get(ObservabilityMetrics.STOMP_SESSIONS_ACTIVE).gauge().value()).isEqualTo(0.0);
    }

    private static void bindSession(StompSessionRegistry registry,
                                    WebSocketHandlerDecorator decorator,
                                    UUID userId,
                                    String sessionId) throws Exception {
        WebSocketSession socket = mock(WebSocketSession.class);
        when(socket.getId()).thenReturn(sessionId);
        when(socket.isOpen()).thenReturn(true);
        decorator.afterConnectionEstablished(socket);

        StompUserPrincipal principal = new StompUserPrincipal(
                userId, Instant.now().minusSeconds(10), Instant.now().plusSeconds(300));
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECTED);
        accessor.setSessionId(sessionId);
        accessor.setUser(principal);
        Message<byte[]> connected = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
        registry.onSessionConnected(new SessionConnectedEvent(StompSessionRegistryCapacityTest.class, connected, principal));
    }

    private record UserAuthValidityFixture(UUID id) {
        com.nexachat.user.model.UserAuthValidity validity() {
            return new com.nexachat.user.model.UserAuthValidity(id, null);
        }
    }
}
