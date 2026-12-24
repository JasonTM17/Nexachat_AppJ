package com.nexachat.message.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.dto.MessageRow;
import com.nexachat.message.dto.MessageResponse;
import com.nexachat.message.dto.PinRequest;
import com.nexachat.message.dto.PinUpdatedPayload;
import com.nexachat.message.dto.PinnedMessageView;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import com.nexachat.message.entity.Message;
import com.nexachat.message.entity.PinnedMessage;
import com.nexachat.message.event.PinUpdatedEvent;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.message.repository.PinnedMessageRepository;
/**
 * Pinned-message use cases (phase-10 creative feature, plan §10.2):
 * {@code GET/POST/DELETE /conversations/{id}/pins}.
 *
 * <p><b>Policy:</b> any member pins in a DIRECT conversation; GROUP pinning
 * is ADMIN-only ({@code NOT_ADMIN} otherwise). A conversation holds at most
 * {@value #MAX_PINS_PER_CONVERSATION} pins — a 4th pin fails
 * {@code PIN_LIMIT} (409).
 *
 * <p><b>Race safety:</b> pin and unpin both take a
 * {@code SELECT ... FOR UPDATE} on the conversation row, so the
 * exists/count/insert sequence is serialized per conversation — two racing
 * pins cannot both slip under the ceiling. The composite PK
 * {@code (conversation_id, message_id)} additionally makes a repeat pin a
 * no-op at the DB level.
 *
 * <p><b>Broadcast:</b> persist-before-broadcast — a {@link PinUpdatedEvent}
 * is published inside the transaction and fans out AFTER COMMIT as
 * {@code PIN_UPDATED {messageId, pinned}}. Like the read-watermark path, the
 * event is published even on a no-op: a replayed frame states the truth and
 * is idempotent for receivers.
 */
@Service
public class PinService {

    private static final Logger log = LoggerFactory.getLogger(PinService.class);

    /** Plan §10.2: "tối đa 3" pins per conversation. */
    public static final int MAX_PINS_PER_CONVERSATION = 3;

    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository memberRepository;
    private final MessageRepository messageRepository;
    private final PinnedMessageRepository pinRepository;
    private final MessageService messageService;
    private final UserRepository userRepository;
    private final UserBlockRepository blockRepository;
    private final ApplicationEventPublisher eventPublisher;

    public PinService(ConversationRepository conversationRepository,
                      ConversationMemberRepository memberRepository,
                      MessageRepository messageRepository,
                      PinnedMessageRepository pinRepository,
                      MessageService messageService,
                      UserRepository userRepository,
                      ApplicationEventPublisher eventPublisher) {
        this(conversationRepository, memberRepository, messageRepository, pinRepository,
                messageService, userRepository, null, eventPublisher);
    }

    @Autowired
    public PinService(ConversationRepository conversationRepository,
                      ConversationMemberRepository memberRepository,
                      MessageRepository messageRepository,
                      PinnedMessageRepository pinRepository,
                      MessageService messageService,
                      UserRepository userRepository,
                      UserBlockRepository blockRepository,
                      ApplicationEventPublisher eventPublisher) {
        this.conversationRepository = conversationRepository;
        this.memberRepository = memberRepository;
        this.messageRepository = messageRepository;
        this.pinRepository = pinRepository;
        this.messageService = messageService;
        this.userRepository = userRepository;
        this.blockRepository = blockRepository;
        this.eventPublisher = eventPublisher;
    }

    /**
     * The conversation's pinned list, newest pin first (PinnedBanner order).
     * Each entry carries the full {@code MessageResponse}; attachments,
     * reactions and reply previews are batch-hydrated for the bounded list.
     *
     * @throws ApiException {@code CONVERSATION_NOT_FOUND}, {@code NOT_MEMBER}
     */
    @Transactional(readOnly = true)
    public List<PinnedMessageView> listPins(UUID userId, UUID conversationId) {
        if (!memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)) {
            if (!conversationRepository.existsById(conversationId)) {
                throw ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found");
            }
            throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation");
        }

        List<PinnedMessage> pins =
                pinRepository.findByConversation_IdOrderByPinnedAtDesc(conversationId);
        if (pins.isEmpty()) {
            return List.of();
        }
        Map<UUID, MessageRow> rowsById = messageRepository.findAdmittedRowsByIdIn(userId,
                        pins.stream().map(p -> p.getMessage().getId()).toList())
                .stream()
                .collect(Collectors.toMap(MessageRow::id, Function.identity()));

        List<MessageRow> rows = pins.stream()
                .map(pin -> rowsById.get(pin.getMessage().getId()))
                .filter(Objects::nonNull)
                .toList();
        Map<UUID, MessageResponse> responsesById = messageService.toResponses(rows, userId).stream()
                .collect(Collectors.toMap(MessageResponse::id, Function.identity()));

        return pins.stream()
                .map(pin -> {
                    UUID messageId = pin.getMessage().getId();
                    MessageResponse response = responsesById.get(messageId);
                    return response == null ? null : new PinnedMessageView(
                            messageId, pin.getPinnedBy().getId(), pin.getPinnedAt(), response);
                })
                .filter(Objects::nonNull)
                .toList();
    }

    /**
     * Pins {@code messageId} in {@code conversationId}. Idempotent: an
     * already-pinned message is a no-op (not a PIN_LIMIT hit — the ceiling
     * only guards NEW pins).
     *
     * @throws ApiException {@code CONVERSATION_NOT_FOUND}, {@code NOT_MEMBER},
     *                      {@code NOT_ADMIN} (GROUP non-admin),
     *                      {@code MESSAGE_NOT_FOUND},
     *                      {@code VALIDATION_FAILED} (message belongs to
     *                      another conversation), {@code PIN_LIMIT}
     */
    @Transactional
    public void pin(UUID userId, UUID conversationId, PinRequest request) {
        if (request == null || request.messageId() == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "messageId is required");
        }
        UUID messageId = request.messageId();
        // Identity-first authorization stays first (no join on a foreign id);
        // the pinning user is then locked FOR KEY SHARE before the conversation
        // row so the pinned_messages user FK never inverts user -> conversation.
        requireMember(conversationId, userId);
        userRepository.lockForKeyShareSorted(List.of(userId));
        Conversation conversation = lockConversation(conversationId);
        ConversationMember.Role currentRole = memberRepository.findCurrentRole(conversationId, userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation"));
        requirePinRole(conversation, currentRole);
        enforceDirectBlockPolicy(conversation, userId);
        Message message = requireConversationMessage(conversationId, messageId, true);
        if (!memberRepository.existsAdmittedAt(conversationId, userId, message.getCreatedAt())) {
            throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation");
        }

        // A suppressed row is invisible to everyone but its sender: a member
        // who could not see it must not pin it into shared visibility either —
        // the refusal is the same MESSAGE_NOT_FOUND a foreign id gives.
        if (message.isPeerSuppressed() && !message.getSender().getId().equals(userId)) {
            throw ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Message not found");
        }

        if (!pinRepository.existsByConversation_IdAndMessage_Id(conversationId, messageId)) {
            pinRepository.deleteExpiredForConversation(conversationId, java.time.Instant.now());
            // The ceiling is enforced against the pins the pinner can see —
            // a silently blocked peer's peer_suppressed pins must not consume
            // the victim's 3-pin budget. Pinning a suppressed message (only
            // its sender can) counts against the suppressed pins instead, so
            // both sides stay within the same per-conversation ceiling without
            // the victim ever learning that hidden pins exist.
            long currentPins = message.isPeerSuppressed()
                    ? pinRepository.countSuppressedByConversation(conversationId)
                    : pinRepository.countVisibleByConversation(conversationId, userId);
            if (currentPins >= MAX_PINS_PER_CONVERSATION) {
                throw ApiException.of(ApiErrorCode.PIN_LIMIT,
                        "At most " + MAX_PINS_PER_CONVERSATION + " pins per conversation");
            }
            pinRepository.insertIgnoringConflict(conversationId, messageId, userId);
            log.info("Message {} pinned in {} by {}", messageId, conversationId, userId);
        }
        eventPublisher.publishEvent(new PinUpdatedEvent(conversationId,
                new PinUpdatedPayload(messageId, true, message.getCreatedAt())));
    }

    /**
     * Removes the pin on {@code messageId}; idempotent — unpinning a
     * not-pinned message is a no-op still broadcast as
     * {@code PIN_UPDATED {pinned:false}} (truthful, receivers converge).
     *
     * @throws ApiException {@code CONVERSATION_NOT_FOUND}, {@code NOT_MEMBER},
     *                      {@code NOT_ADMIN} (GROUP non-admin)
     */
    @Transactional
    public void unpin(UUID userId, UUID conversationId, UUID messageId) {
        requireMember(conversationId, userId);
        userRepository.lockForKeyShareSorted(List.of(userId));
        Conversation conversation = lockConversation(conversationId);
        ConversationMember.Role currentRole = memberRepository.findCurrentRole(conversationId, userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation"));
        requirePinRole(conversation, currentRole);
        enforceDirectBlockPolicy(conversation, userId);
        // Same-conversation + admission check as pin() — allow unpinning stale
        // deleted or expired disappearing pins while blocking pre-join leaks.
        Message message = requireConversationMessage(conversationId, messageId, false);
        if (!memberRepository.existsAdmittedAt(conversationId, userId, message.getCreatedAt())) {
            throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation");
        }
        if (message.isPeerSuppressed() && !message.getSender().getId().equals(userId)) {
            throw ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Message not found");
        }

        int removed = pinRepository.deleteOne(conversationId, messageId);
        if (removed > 0) {
            log.info("Message {} unpinned in {} by {}", messageId, conversationId, userId);
        }
        eventPublisher.publishEvent(new PinUpdatedEvent(conversationId,
                new PinUpdatedPayload(messageId, false, message.getCreatedAt())));
    }

    // ------------------------------------------------------------- internals

    /**
     * {@code FOR UPDATE} fetch — the lock that serializes pin/unpin per
     * conversation (see class doc); also doubles as the existence check and
     * the type source for the DIRECT/GROUP policy.
     */
    private Conversation lockConversation(UUID conversationId) {
        return conversationRepository.findByIdForUpdate(conversationId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
    }

    private ConversationMember requireMember(UUID conversationId, UUID userId) {
        return memberRepository.findByConversation_IdAndUser_Id(conversationId, userId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.NOT_MEMBER, "Not a member of this conversation"));
    }

    private void enforceDirectBlockPolicy(Conversation conversation, UUID userId) {
        if (blockRepository == null || conversation.getType() != Conversation.Type.DIRECT) {
            return;
        }
        List<UUID> peers = memberRepository.findOtherMemberIds(conversation.getId(), userId);
        if (peers.isEmpty()) {
            return;
        }
        UUID peerId = peers.get(0);
        if (blockRepository.existsByBlocker_IdAndBlocked_Id(userId, peerId)) {
            throw ApiException.of(ApiErrorCode.BLOCKED, "You blocked this user");
        }
        if (blockRepository.existsByBlocker_IdAndBlocked_Id(peerId, userId)) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN,
                    "Cannot change pins in this conversation");
        }
    }

    /** DIRECT: any member; GROUP: ADMIN only (plan §10.2 authz column). */
    private static void requirePinRole(Conversation conversation, ConversationMember.Role role) {
        if (conversation.getType() == Conversation.Type.GROUP
                && role != ConversationMember.Role.ADMIN) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Group admin role required");
        }
    }

    /** The pinned target must live in THIS conversation — same rule as reply targets. */
    private Message requireConversationMessage(UUID conversationId, UUID messageId, boolean requireAlive) {
        Message message = messageRepository.findById(messageId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.MESSAGE_NOT_FOUND, "Message not found"));
        if (!conversationId.equals(message.getConversation().getId())) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "messageId belongs to a different conversation");
        }
        if (requireAlive && (message.getDeletedAt() != null
                || (message.getExpiresAt() != null
                && !message.getExpiresAt().isAfter(java.time.Instant.now())))) {
            throw ApiException.of(ApiErrorCode.MESSAGE_DELETED, "Message was deleted");
        }
        return message;
    }
}
