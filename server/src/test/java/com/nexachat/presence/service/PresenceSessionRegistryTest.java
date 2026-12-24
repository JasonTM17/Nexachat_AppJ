package com.nexachat.presence.service;

import com.nexachat.ws.model.StompUserPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.presence.support.PresenceSessionState;
@ExtendWith(MockitoExtension.class)
public class PresenceSessionRegistryTest {

    @Mock
    private PresenceService presenceService;
    @Mock
    private ScheduledExecutorService scheduler;
    @Mock
    private ScheduledFuture<?> offlineFuture;

    private final PresenceSessionState sessionState = new PresenceSessionState();
    private final UUID userId = UUID.randomUUID();
    private PresenceSessionRegistry registry;

    @BeforeEach
    public void setUp() {
        registry = new PresenceSessionRegistry(presenceService, sessionState, 5_000, scheduler);
        lenient().doReturn(offlineFuture).when(scheduler)
                .schedule(any(Runnable.class), eq(5_000L), eq(TimeUnit.MILLISECONDS));
    }

    @Test
    public void expiredTokenNeverMarksTheUserOnline() {
        StompUserPrincipal principal = new StompUserPrincipal(userId,
                Instant.now().minusSeconds(120), Instant.now().minusSeconds(60));
        registry.onSessionConnected(connectedEvent(principal));

        assertThat(sessionState.isOnline(userId)).isFalse();
        verify(presenceService, never()).connected(userId);
    }

    private static SessionConnectedEvent connectedEvent(StompUserPrincipal principal) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECTED);
        accessor.setSessionId("expired-session");
        accessor.setUser(principal);
        Message<byte[]> message = MessageBuilder.createMessage(
                new byte[0], accessor.getMessageHeaders());
        return new SessionConnectedEvent(new Object(), message, principal);
    }

    @Test
    public void firstAndLastSessionEmitTransitionsOnceAndUnknownDisconnectIsIgnored() {
        Instant lastSeenAt = Instant.parse("2026-11-05T12:00:00Z");
        when(presenceService.recordLastSeen(userId)).thenReturn(lastSeenAt);

        registry.connect("session-a", userId);
        registry.connect("session-a", userId); // duplicate CONNECT event
        registry.connect("session-b", userId);
        assertThat(sessionState.isOnline(userId)).isTrue();
        verify(presenceService).connected(userId);

        registry.disconnect("unknown-session"); // lost/unmatched disconnect cannot decrement
        registry.disconnect("session-a");
        verify(presenceService, never()).recordLastSeen(userId);
        registry.disconnect("session-b");
        registry.disconnect("session-b"); // duplicate DISCONNECT event

        assertThat(sessionState.isOnline(userId)).isFalse();
        verify(presenceService).recordLastSeen(userId);
        ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).schedule(task.capture(), eq(5_000L), eq(TimeUnit.MILLISECONDS));
        task.getValue().run();
        verify(presenceService).disconnected(userId, lastSeenAt);
    }

    @Test
    public void reconnectWithinWindowCancelsOfflineAndEmitsNoTransientOfflineOrSecondOnline() {
        Instant lastSeenAt = Instant.parse("2026-11-05T12:01:00Z");
        when(presenceService.recordLastSeen(userId)).thenReturn(lastSeenAt);

        registry.connect("session-a", userId);
        registry.disconnect("session-a");
        ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).schedule(task.capture(), eq(5_000L), eq(TimeUnit.MILLISECONDS));
        registry.connect("session-b", userId);
        task.getValue().run(); // deterministic scheduler: run canceled callback explicitly

        assertThat(sessionState.isOnline(userId)).isTrue();
        verify(offlineFuture).cancel(false);
        verify(presenceService).connected(userId);
        verify(presenceService, never()).disconnected(any(), any());
    }

    @Test
    public void registryDropsTheUserEntryOnceTheCoalescedOfflinePublishes() throws Exception {
        Instant lastSeenAt = Instant.parse("2026-11-05T12:02:00Z");
        when(presenceService.recordLastSeen(userId)).thenReturn(lastSeenAt);

        registry.connect("session-a", userId);
        registry.disconnect("session-a");
        ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).schedule(task.capture(), eq(5_000L), eq(TimeUnit.MILLISECONDS));

        assertThat(sessionsByUser()).containsKey(userId);
        task.getValue().run();
        assertThat(sessionsByUser()).doesNotContainKey(userId);
        verify(presenceService).disconnected(userId, lastSeenAt);
    }

    @Test
    public void staleOfflineTaskCannotEvictTheEntryAReconnectReused() throws Exception {
        when(presenceService.recordLastSeen(userId)).thenReturn(Instant.parse("2026-11-05T12:03:00Z"));

        registry.connect("session-a", userId);
        registry.disconnect("session-a");
        ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).schedule(task.capture(), eq(5_000L), eq(TimeUnit.MILLISECONDS));

        // A reconnect inside the coalesce window reuses the live entry; running
        // the cancelled task afterwards must neither publish offline nor evict it.
        registry.connect("session-b", userId);
        task.getValue().run();

        assertThat(sessionsByUser()).containsKey(userId);
        assertThat(sessionState.isOnline(userId)).isTrue();
        verify(presenceService, never()).disconnected(any(), any());
    }

    @SuppressWarnings("unchecked")
    private Map<UUID, ?> sessionsByUser() throws Exception {
        Field field = PresenceSessionRegistry.class.getDeclaredField("sessionsByUser");
        field.setAccessible(true);
        return (Map<UUID, ?>) field.get(registry);
    }
}
