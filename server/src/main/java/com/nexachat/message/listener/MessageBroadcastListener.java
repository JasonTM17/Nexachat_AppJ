package com.nexachat.message.listener;

import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.message.dto.DeliveryReceiptPayload;
import com.nexachat.message.dto.MessageDeletedPayload;
import com.nexachat.message.dto.MessageResponse;
import com.nexachat.message.dto.ReadReceiptPayload;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.model.EventEnvelope;
import com.nexachat.ws.model.WsEventType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import com.nexachat.message.event.MessageCreatedEvent;
import com.nexachat.message.event.MessageDeletedEvent;
import com.nexachat.message.event.MessageDeliveredEvent;
import com.nexachat.message.event.MessageReadEvent;
import com.nexachat.message.event.MessageUpdatedEvent;
import com.nexachat.message.repository.MessageRepository;
/**
 * AFTER_COMMIT fan-out (plan §11.3.1 — persist-before-broadcast): the broker
 * only ever delivers frames for committed rows, so a reconnecting client can
 * resync purely via REST without a special recovery channel.
 *
 * <p>Runs without a transaction by design — every statement here is a fresh
 * read or a broker send, never a continuation of the just-committed tx.
 */
@Component
public class MessageBroadcastListener {

    private static final Logger log = LoggerFactory.getLogger(MessageBroadcastListener.class);

    private final SimpMessagingTemplate messaging;
    private final ConversationMemberRepository memberRepository;
    private final MessageRepository messageRepository;
    private final UserRepository userRepository;
    private final UserBlockRepository blockRepository;

    public MessageBroadcastListener(SimpMessagingTemplate messaging,
                                    ConversationMemberRepository memberRepository,
                                    MessageRepository messageRepository,
                                    UserRepository userRepository) {
        this(messaging, memberRepository, messageRepository, userRepository, null);
    }

    @Autowired
    public MessageBroadcastListener(SimpMessagingTemplate messaging,
                                    ConversationMemberRepository memberRepository,
                                    MessageRepository messageRepository,
                                    UserRepository userRepository,
                                    UserBlockRepository blockRepository) {
        this.messaging = messaging;
        this.memberRepository = memberRepository;
        this.messageRepository = messageRepository;
        this.userRepository = userRepository;
        this.blockRepository = blockRepository;
    }

    /**
     * Topic broadcast + per-member inbox push (plan §11.2): members that are
     * not subscribed to the conversation topic still get
     * {@code /user/queue/inbox} so their unread badge updates.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMessageCreated(MessageCreatedEvent event) {
        EventEnvelope envelope = EventEnvelope.of(
                WsEventType.MESSAGE_CREATED, event.conversationId(), event.message());
        messaging.convertAndSend(topicDestination(event.conversationId()), envelope);
        fanOutMessageEnvelopeToInboxes(
                event.conversationId(),
                WsEventType.MESSAGE_CREATED,
                envelope,
                event.message(),
                event.admittedUserIds(),
                event.peerSuppressedSenderId());
    }

    /**
     * Read receipts broadcast to conversation watchers (when {@code showSeen}
     * allows) AND push to participants' {@code /user/queue/inbox} so peers
     * outside the chat update {@code peerReadSeq} while the reader's other
     * devices clear unread badges even when {@code showSeen} is off.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMessageRead(MessageReadEvent event) {
        EventEnvelope envelope = EventEnvelope.of(
                WsEventType.MESSAGE_READ, event.conversationId(),
                new ReadReceiptPayload(event.userId(), event.upToSeq()));
        // Reader's own other devices always clear unread state privately.
        messaging.convertAndSendToUser(event.userId().toString(), "/queue/inbox", envelope);

        if (!userRepository.findShowSeenById(event.userId()).orElse(true)) {
            return;
        }
        messaging.convertAndSend(topicDestination(event.conversationId()), envelope);

        List<UUID> otherMembers = memberRepository.findOtherMemberIds(
                event.conversationId(), event.userId());
        if (otherMembers.isEmpty()) {
            return;
        }
        Map<UUID, Boolean> showSeenByMember = loadShowSeenMap(otherMembers);
        Set<UUID> blockedPeers = blockedPeersFor(event.userId(), otherMembers);
        for (UUID memberId : otherMembers) {
            if (blockedPeers.contains(memberId)) {
                continue;
            }
            if (!showSeenByMember.getOrDefault(memberId, true)) {
                continue;
            }
            messaging.convertAndSendToUser(memberId.toString(), "/queue/inbox", envelope);
        }
    }

    /**
     * Delivery watermark fan-out: broadcasts to topic watchers AND pushes to
     * non-blocked peers' {@code /user/queue/inbox} so senders outside the chat
     * advance {@code peerDeliveredSeq} without waiting for an inbox poll.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMessageDelivered(MessageDeliveredEvent event) {
        EventEnvelope envelope = EventEnvelope.of(
                WsEventType.MESSAGE_DELIVERED, event.conversationId(),
                new DeliveryReceiptPayload(event.userId(), event.upToSeq()));
        messaging.convertAndSend(topicDestination(event.conversationId()), envelope);

        List<UUID> otherMembers = memberRepository.findOtherMemberIds(
                event.conversationId(), event.userId());
        if (otherMembers.isEmpty()) {
            return;
        }
        Set<UUID> blockedPeers = blockedPeersFor(event.userId(), otherMembers);
        for (UUID memberId : otherMembers) {
            if (blockedPeers.contains(memberId)) {
                continue;
            }
            messaging.convertAndSendToUser(memberId.toString(), "/queue/inbox", envelope);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMessageUpdated(MessageUpdatedEvent event) {
        EventEnvelope envelope = EventEnvelope.of(
                WsEventType.MESSAGE_UPDATED, event.conversationId(), event.message());
        messaging.convertAndSend(topicDestination(event.conversationId()), envelope);
        fanOutMessageEnvelopeToInboxes(
                event.conversationId(),
                WsEventType.MESSAGE_UPDATED,
                envelope,
                event.message(),
                null,
                null);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMessageDeleted(MessageDeletedEvent event) {
        EventEnvelope envelope = EventEnvelope.of(
                WsEventType.MESSAGE_DELETED, event.conversationId(), event.payload());
        messaging.convertAndSend(topicDestination(event.conversationId()), envelope);

        MessageDeletedPayload payload = event.payload();
        if (payload == null || payload.messageCreatedAt() == null) {
            return;
        }
        Optional<UUID> suppressedSenderId = messageRepository
                .findPeerSuppressedSenderId(payload.messageId());
        List<UUID> admittedUserIds = memberRepository.findAdmittedUserIds(
                event.conversationId(), payload.messageCreatedAt());
        for (UUID memberId : admittedUserIds) {
            if (suppressedSenderId.isPresent() && !suppressedSenderId.get().equals(memberId)) {
                continue;
            }
            messaging.convertAndSendToUser(memberId.toString(), "/queue/inbox", envelope);
        }
    }

    private void fanOutMessageEnvelopeToInboxes(
            UUID conversationId,
            WsEventType eventType,
            EventEnvelope envelope,
            MessageResponse message,
            List<UUID> precomputedAdmittedUserIds,
            UUID precomputedSuppressedSenderId) {
        var replyTo = message.replyTo();
        Set<UUID> admittedToQuote = replyTo == null || replyTo.createdAt() == null
                ? Set.of()
                : Set.copyOf(memberRepository.findAdmittedUserIds(
                        conversationId, replyTo.createdAt()));
        Optional<UUID> quoteSuppressedSender = replyTo == null
                ? Optional.empty()
                : messageRepository.findPeerSuppressedSenderId(replyTo.id());
        EventEnvelope withoutQuote = replyTo == null
                ? envelope
                : EventEnvelope.of(eventType, conversationId, message.withoutReplyPreview());
        boolean fanOutPrecomputed = precomputedAdmittedUserIds != null;
        Optional<UUID> suppressedSenderId = fanOutPrecomputed
                ? Optional.ofNullable(precomputedSuppressedSenderId)
                : messageRepository.findPeerSuppressedSenderId(message.id());
        List<UUID> admittedUserIds = fanOutPrecomputed
                ? precomputedAdmittedUserIds
                : memberRepository.findAdmittedUserIds(conversationId, message.createdAt());
        for (UUID memberId : admittedUserIds) {
            if (suppressedSenderId.isPresent() && !suppressedSenderId.get().equals(memberId)) {
                continue;
            }
            boolean canSeeQuote = replyTo == null
                    || (admittedToQuote.contains(memberId)
                            && quoteSuppressedSender.map(memberId::equals).orElse(true));
            messaging.convertAndSendToUser(memberId.toString(), "/queue/inbox",
                    canSeeQuote ? envelope : withoutQuote);
        }
    }

    private Map<UUID, Boolean> loadShowSeenMap(List<UUID> userIds) {
        List<Object[]> rows = userRepository.findShowSeenByIdIn(userIds);
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Boolean> result = new HashMap<>(rows.size());
        for (Object[] row : rows) {
            if (row != null && row.length >= 2 && row[0] instanceof UUID id) {
                result.put(id, row[1] == null || Boolean.TRUE.equals(row[1]));
            }
        }
        return result;
    }

    private Set<UUID> blockedPeersFor(UUID actorId, List<UUID> candidates) {
        if (blockRepository == null || candidates.isEmpty()) {
            return Set.of();
        }
        List<UUID> blocked = blockRepository.findRelatedIdsEitherDirection(actorId, candidates);
        return blocked == null || blocked.isEmpty() ? Set.of() : Set.copyOf(blocked);
    }

    private static String topicDestination(UUID conversationId) {
        return "/topic/conversations." + conversationId;
    }
}
