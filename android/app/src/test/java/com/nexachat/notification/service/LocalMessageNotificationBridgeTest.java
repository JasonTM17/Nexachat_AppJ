package com.nexachat.notification.service;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.stomp.ChatEvent;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.core.storage.SessionSnapshot;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import com.nexachat.notification.policy.FirebaseTokenProvider;
import com.nexachat.notification.policy.NotificationWorkRequest;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.processors.PublishProcessor;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

public final class LocalMessageNotificationBridgeTest {
    private static final long EPOCH = 3L;
    private static final String ACCOUNT = "user-1";

    private RealtimeSession session;
    private TokenStore tokenStore;
    private NotificationWorkScheduler scheduler;
    private FirebaseTokenProvider firebaseTokenProvider;
    private LocalMessageNotificationBridge bridge;

    @Before
    public void setUp() {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        session = mock(RealtimeSession.class);
        tokenStore = mock(TokenStore.class);
        scheduler = mock(NotificationWorkScheduler.class);
        firebaseTokenProvider = mock(FirebaseTokenProvider.class);
        bridge = new LocalMessageNotificationBridge(
                session, tokenStore, scheduler, firebaseTokenProvider,
                new Moshi.Builder().build());
        when(tokenStore.readSessionSnapshot()).thenReturn(
                Single.just(new SessionSnapshot(EPOCH, SessionSnapshot.Lifecycle.ACTIVE)));
        when(tokenStore.readTokensForSession(EPOCH)).thenReturn(
                Maybe.just(tokens(ACCOUNT)));
    }

    @After
    public void tearDown() {
        bridge.stop();
        RxJavaPlugins.reset();
    }

    @Test
    public void fallbackRunsOnlyWhenFirebaseOrPlayServicesIsUnavailable() {
        assertTrue(LocalMessageNotificationBridge.shouldUseLocalFallback(false, true));
        assertTrue(LocalMessageNotificationBridge.shouldUseLocalFallback(true, false));
        assertTrue(LocalMessageNotificationBridge.shouldUseLocalFallback(false, false));
        assertFalse(LocalMessageNotificationBridge.shouldUseLocalFallback(true, true));
    }

    @Test
    public void disabledWhenFirebaseAndPlayServicesAreHealthy() {
        when(firebaseTokenProvider.isConfigured()).thenReturn(true);
        when(firebaseTokenProvider.isPlayServicesAvailable()).thenReturn(true);

        assertFalse(bridge.start());
        verify(session, never()).getEvents();
    }

    @Test
    public void connectedFallbackEnqueuesTheSameDeferredWorkAsFcm() {
        when(firebaseTokenProvider.isConfigured()).thenReturn(false);
        PublishProcessor<ChatEvent> events = PublishProcessor.create();
        when(session.getEvents()).thenReturn(events);

        assertTrue(bridge.start());
        events.onNext(messageEvent(ACCOUNT, "me", "conversation-1", "message-1", 8L, "TEXT", "hi"));

        ArgumentCaptor<NotificationWorkRequest> captor =
                ArgumentCaptor.forClass(NotificationWorkRequest.class);
        verify(scheduler).enqueue(captor.capture());
        NotificationWorkRequest request = captor.getValue();
        assertNotNull(request);
        assertTrue(NotificationWorkRequest.TYPE_DEFERRED_MESSAGE.equals(request.getType()));
        assertTrue(("dmsg:" + ACCOUNT + ":message-1").equals(request.uniqueWorkName()));
    }

    @Test
    public void ownEchoOrCallSummaryOrClosedSessionNeverEnqueues() {
        bridge.onMessageCreated(event(ACCOUNT, ACCOUNT, "conversation-1", "message-1", 8L, "TEXT", "hi"));
        bridge.onMessageCreated(event(ACCOUNT, "peer", "conversation-1", "message-2", 9L,
                "SYSTEM", "CALL|MISSED|0|peer"));
        when(tokenStore.readSessionSnapshot()).thenReturn(
                Single.just(new SessionSnapshot(EPOCH, SessionSnapshot.Lifecycle.CLOSED)));
        bridge.onMessageCreated(event(ACCOUNT, "peer", "conversation-1", "message-3", 10L,
                "TEXT", "later"));

        verify(scheduler, never()).enqueue(any());
    }

    @Test
    public void malformedMessagePointerNeverEnqueues() {
        bridge.onMessageCreated(new ChatEvent.MessageCreated(
                message("peer", "message-1", 0L, "TEXT", "hi"), "conversation-1", null));
        bridge.onMessageCreated(new ChatEvent.MessageCreated(
                message("peer", " ", 4L, "TEXT", "hi"), "conversation-1", null));

        verify(scheduler, never()).enqueue(any());
    }

    private static ChatEvent.MessageCreated messageEvent(
            String recipient, String sender, String conversationId, String messageId,
            long seq, String type, String content) {
        return new ChatEvent.MessageCreated(
                message(sender, messageId, seq, type, content), conversationId, null);
    }

    private static ChatEvent.MessageCreated event(
            String recipient, String sender, String conversationId, String messageId,
            long seq, String type, String content) {
        return messageEvent(recipient, sender, conversationId, messageId, seq, type, content);
    }

    private static MessageDto message(
            String senderId, String id, long seq, String type, String content) {
        MessageDto dto = mock(MessageDto.class);
        when(dto.getSenderId()).thenReturn(senderId);
        when(dto.getId()).thenReturn(id);
        when(dto.getSeq()).thenReturn(seq);
        when(dto.getType()).thenReturn(type);
        when(dto.getContent()).thenReturn(content);
        when(dto.getConversationId()).thenReturn("conversation-1");
        return dto;
    }

    private static Tokens tokens(String userId) {
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("{\"sub\":\"" + userId + "\"}").getBytes(StandardCharsets.UTF_8));
        return new Tokens("header." + payload + ".signature", Long.MAX_VALUE, "refresh-fixture");
    }
}
