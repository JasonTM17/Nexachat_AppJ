package com.nexachat.activity.listener;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nexachat.activity.dto.ActivityModels.ActivityCreatedEvent;
import com.nexachat.activity.dto.ActivityModels.ActivityKind;
import com.nexachat.activity.dto.ActivityModels.ActivityRealtimePayload;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.model.EventEnvelope;
import com.nexachat.ws.model.WsEventType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
@ExtendWith(MockitoExtension.class)
public class ActivityBroadcastListenerTest {

    @Mock
    private SimpMessagingTemplate messaging;
    @Mock
    private UserRepository userRepository;
    @Mock
    private UserBlockRepository blockRepository;

    private static final Instant NOW = Instant.parse("2026-12-19T09:30:00Z");
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private ActivityBroadcastListener listener;

    private final UUID notificationId = UUID.randomUUID();
    private final UUID recipientId = UUID.randomUUID();
    private final UUID actorId = UUID.randomUUID();
    private final UUID targetId = UUID.randomUUID();

    @BeforeEach
    public void setUp() {
        listener = new ActivityBroadcastListener(messaging, userRepository, blockRepository, clock);
    }

    @Test
    public void broadcastsActivityCreatedEnvelopeOnlyToRecipientQueue() {
        User recipient = mock(User.class);
        User actor = mock(User.class);
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(recipient));
        when(userRepository.findById(actorId)).thenReturn(Optional.of(actor));
        when(actor.getDisplayName()).thenReturn("An Nguyễn");
        when(actor.getAvatarUrl()).thenReturn("/api/v1/files/avatars/an.png");
        when(blockRepository.existsBetweenEitherDirection(recipientId, actorId)).thenReturn(false);

        listener.onActivityCreated(new ActivityCreatedEvent(
                notificationId, recipientId, actorId, ActivityKind.FRIEND_REQUEST, targetId));

        ArgumentCaptor<EventEnvelope> envelopeCaptor = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(messaging).convertAndSendToUser(
                eq(recipientId.toString()), eq("/queue/activity"), envelopeCaptor.capture());
        verifyNoMoreInteractions(messaging);

        EventEnvelope envelope = envelopeCaptor.getValue();
        assertThat(envelope.eventType()).isEqualTo(WsEventType.ACTIVITY_CREATED);
        assertThat(envelope.conversationId()).isNull();
        assertThat(envelope.serverTs()).isNotNull();
        assertThat(envelope.payload()).isEqualTo(new ActivityRealtimePayload(
                notificationId, ActivityKind.FRIEND_REQUEST, actorId, "An Nguyễn",
                "/api/v1/files/avatars/an.png", targetId, NOW));
    }

    @Test
    public void payloadSerializesExactContractFieldsWithoutPrivateData() throws Exception {
        ObjectMapper mapper = new ObjectMapper()
                .findAndRegisterModules()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        ActivityRealtimePayload payload = new ActivityRealtimePayload(
                notificationId, ActivityKind.FRIEND_REQUEST, actorId, "An Nguyễn",
                "/api/v1/files/avatars/an.png", targetId, NOW);

        JsonNode json = mapper.readTree(mapper.writeValueAsString(payload));

        List<String> fields = new ArrayList<>();
        json.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder(
                "id", "kind", "actorId", "actorName", "actorAvatarUrl", "targetId", "createdAt");
        assertThat(json.get("id").asText()).isEqualTo(notificationId.toString());
        assertThat(json.get("kind").asText()).isEqualTo("FRIEND_REQUEST");
        assertThat(json.get("actorId").asText()).isEqualTo(actorId.toString());
        assertThat(json.get("actorName").asText()).isEqualTo("An Nguyễn");
        assertThat(json.get("actorAvatarUrl").asText()).isEqualTo("/api/v1/files/avatars/an.png");
        assertThat(json.get("targetId").asText()).isEqualTo(targetId.toString());
        assertThat(Instant.parse(json.get("createdAt").asText())).isEqualTo(NOW);
        assertThat(json.has("phone")).isFalse();
        assertThat(json.has("email")).isFalse();
        assertThat(json.has("snippet")).isFalse();
        assertThat(json.has("secondaryId")).isFalse();
        assertThat(json.has("read")).isFalse();
    }

    @Test
    public void nullAvatarIsOmittedFromRealtimePayload() throws Exception {
        User recipient = mock(User.class);
        User actor = mock(User.class);
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(recipient));
        when(userRepository.findById(actorId)).thenReturn(Optional.of(actor));
        when(actor.getDisplayName()).thenReturn("Bình");
        when(actor.getAvatarUrl()).thenReturn(null);
        when(blockRepository.existsBetweenEitherDirection(recipientId, actorId)).thenReturn(false);

        listener.onActivityCreated(new ActivityCreatedEvent(
                notificationId, recipientId, actorId, ActivityKind.POST_REACTION, targetId));

        ArgumentCaptor<EventEnvelope> envelopeCaptor = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(messaging).convertAndSendToUser(
                eq(recipientId.toString()), eq("/queue/activity"), envelopeCaptor.capture());
        ObjectMapper mapper = new ObjectMapper()
                .findAndRegisterModules()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        ObjectNode json = (ObjectNode) mapper.readTree(
                mapper.writeValueAsString(envelopeCaptor.getValue()));

        assertThat(json.get("eventType").asText()).isEqualTo("ACTIVITY_CREATED");
        assertThat(json.get("conversationId").isNull()).isTrue();
        JsonNode payload = json.get("payload");
        assertThat(payload.has("actorAvatarUrl")).isFalse();
        assertThat(payload.get("actorName").asText()).isEqualTo("Bình");
        assertThat(payload.get("kind").asText()).isEqualTo("POST_REACTION");
    }

    @Test
    public void missingActorOrRecipientIsNoOp() {
        User recipient = mock(User.class);
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(recipient));
        when(userRepository.findById(actorId)).thenReturn(Optional.empty());

        listener.onActivityCreated(new ActivityCreatedEvent(
                notificationId, recipientId, actorId, ActivityKind.FRIEND_REQUEST, targetId));

        verifyNoInteractions(messaging, blockRepository);
    }

    @Test
    public void missingRecipientIsNoOp() {
        when(userRepository.findById(recipientId)).thenReturn(Optional.empty());

        listener.onActivityCreated(new ActivityCreatedEvent(
                notificationId, recipientId, actorId, ActivityKind.FRIEND_REQUEST, targetId));

        verifyNoInteractions(messaging, blockRepository);
    }

    @Test
    public void blockedPairIsNoOp() {
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(mock(User.class)));
        when(userRepository.findById(actorId)).thenReturn(Optional.of(mock(User.class)));
        when(blockRepository.existsBetweenEitherDirection(recipientId, actorId)).thenReturn(true);

        listener.onActivityCreated(new ActivityCreatedEvent(
                notificationId, recipientId, actorId, ActivityKind.FRIEND_REQUEST, targetId));

        verifyNoInteractions(messaging);
    }

    @Test
    public void deletedRecipientAndSuspendedActorAreNoOp() {
        User deletedRecipient = mock(User.class);
        when(deletedRecipient.getDeletedAt()).thenReturn(Instant.parse("2026-12-18T00:00:00Z"));
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(deletedRecipient));

        listener.onActivityCreated(new ActivityCreatedEvent(
                notificationId, recipientId, actorId, ActivityKind.FRIEND_REQUEST, targetId));
        verifyNoInteractions(messaging, blockRepository);

        User activeRecipient = mock(User.class);
        User suspendedActor = mock(User.class);
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(activeRecipient));
        when(suspendedActor.getSuspendedAt()).thenReturn(Instant.parse("2026-12-18T00:00:00Z"));
        when(userRepository.findById(actorId)).thenReturn(Optional.of(suspendedActor));

        listener.onActivityCreated(new ActivityCreatedEvent(
                notificationId, recipientId, actorId, ActivityKind.FRIEND_REQUEST, targetId));

        verifyNoInteractions(messaging);
    }

    @Test
    public void nullOrIncompleteEventsAreNoOp() {
        assertThatCode(() -> listener.onActivityCreated(null)).doesNotThrowAnyException();
        assertThatCode(() -> listener.onActivityCreated(new ActivityCreatedEvent(
                notificationId, null, actorId, ActivityKind.FRIEND_REQUEST, targetId)))
                .doesNotThrowAnyException();
        assertThatCode(() -> listener.onActivityCreated(new ActivityCreatedEvent(
                notificationId, recipientId, null, ActivityKind.FRIEND_REQUEST, targetId)))
                .doesNotThrowAnyException();
        assertThatCode(() -> listener.onActivityCreated(new ActivityCreatedEvent(
                null, recipientId, actorId, ActivityKind.FRIEND_REQUEST, targetId)))
                .doesNotThrowAnyException();
        assertThatCode(() -> listener.onActivityCreated(new ActivityCreatedEvent(
                notificationId, recipientId, actorId, null, targetId)))
                .doesNotThrowAnyException();

        verifyNoInteractions(messaging, userRepository, blockRepository);
    }

    @Test
    public void selfActivityIsNoOp() {
        listener.onActivityCreated(new ActivityCreatedEvent(
                notificationId, recipientId, recipientId, ActivityKind.CONTACT_ADDED, recipientId));

        verifyNoInteractions(messaging, userRepository, blockRepository);
    }
}
