package com.nexachat.activity.listener;

import com.nexachat.activity.dto.ActivityModels.ActivityCreatedEvent;
import com.nexachat.activity.dto.ActivityModels.ActivityRealtimePayload;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.model.EventEnvelope;
import com.nexachat.ws.model.WsEventType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import java.time.Clock;
/**
 * AFTER_COMMIT per-user fan-out for {@link ActivityCreatedEvent} on
 * {@code /user/queue/activity}.
 *
 * <p>Each frame is an {@link EventEnvelope} with
 * {@link WsEventType#ACTIVITY_CREATED} and an
 * {@link ActivityRealtimePayload} payload, addressed only to the recipient's
 * own STOMP sessions through {@code convertAndSendToUser}. Actor display name
 * and relative avatar URL are resolved from the user row; phone and email are
 * never included. Nothing is sent when either account is missing, deleted or
 * suspended, when a block exists in either direction, or for self-activity.
 */
@Component
public class ActivityBroadcastListener {

    public static final String ACTIVITY_QUEUE = "/queue/activity";

    private final SimpMessagingTemplate messaging;
    private final UserRepository userRepository;
    private final UserBlockRepository blockRepository;
    private final Clock clock;

    public ActivityBroadcastListener(SimpMessagingTemplate messaging,
                                     UserRepository userRepository,
                                     UserBlockRepository blockRepository,
                                     Clock clock) {
        this.messaging = messaging;
        this.userRepository = userRepository;
        this.blockRepository = blockRepository;
        this.clock = clock;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onActivityCreated(ActivityCreatedEvent event) {
        if (event == null || event.recipientId() == null || event.actorId() == null
                || event.notificationId() == null || event.kind() == null) {
            return;
        }
        if (event.recipientId().equals(event.actorId())) {
            return;
        }
        User recipient = userRepository.findById(event.recipientId()).orElse(null);
        if (recipient == null || recipient.getDeletedAt() != null || recipient.getSuspendedAt() != null) {
            return;
        }
        User actor = userRepository.findById(event.actorId()).orElse(null);
        if (actor == null || actor.getDeletedAt() != null || actor.getSuspendedAt() != null) {
            return;
        }
        if (blockRepository.existsBetweenEitherDirection(event.recipientId(), event.actorId())) {
            return;
        }
        ActivityRealtimePayload payload = new ActivityRealtimePayload(
                event.notificationId(),
                event.kind(),
                event.actorId(),
                actor.getDisplayName(),
                actor.getAvatarUrl(),
                event.targetId(),
                clock.instant());
        EventEnvelope envelope = EventEnvelope.of(WsEventType.ACTIVITY_CREATED, null, payload);
        messaging.convertAndSendToUser(event.recipientId().toString(), ACTIVITY_QUEUE, envelope);
    }
}
