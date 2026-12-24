package com.nexachat.message.service;

import com.nexachat.common.util.ReactionEmoji;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.dto.ReactRequest;
import com.nexachat.message.dto.ReactionRow;
import com.nexachat.message.dto.ReactionSlice;
import com.nexachat.message.dto.ReactionUpdatedPayload;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import com.nexachat.message.entity.Message;
import com.nexachat.message.entity.ReactionEvent;
import com.nexachat.message.event.ReactionUpdatedEvent;
import com.nexachat.message.repository.MessageReactionRepository;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.message.repository.ReactionEventRepository;
/**
 * Emoji-reaction use case (phase-10 creative feature, plan §10.2):
 * {@code POST /messages/{id}/reactions} with TOGGLE semantics — posting an
 * emoji the caller already placed removes it, otherwise it is added. The
 * idempotent verbs {@code PUT/DELETE /messages/{id}/reactions/{emoji}} add or
 * remove without toggling, so an offline outbox retry cannot invert state.
 *
 * <p><b>Race safety:</b> no check-then-act window exists in service code.
 * The toggle is a plain {@code DELETE} followed (when nothing was removed)
 * by {@code INSERT ... ON CONFLICT DO NOTHING} — the composite PK
 * {@code (message_id, user_id, emoji)} resolves any interleaving, so two
 * concurrent toggles can never duplicate or corrupt a reaction.
 *
 * <p><b>Audit:</b> every add/remove also appends a {@link ReactionEvent} in
 * the same transaction, so the delta sync can report removals that leave no
 * {@code message_reactions} row behind.
 *
 * <p><b>Broadcast:</b> persist-before-broadcast like {@link MessageService}
 * — the aggregate is computed in-transaction and a {@link ReactionUpdatedEvent}
 * fans out AFTER COMMIT, so the frame only ever describes durable state.
 */
@Service
public class ReactionService {

    private static final Logger log = LoggerFactory.getLogger(ReactionService.class);

    /** {@code message_reactions.emoji} is {@code VARCHAR(16)}. */
    public static final int MAX_EMOJI_LENGTH = ReactionEmoji.MAX_LENGTH;

    private final MessageRepository messageRepository;
    private final MessageReactionRepository reactionRepository;
    private final ReactionEventRepository reactionEventRepository;
    private final ConversationMemberRepository memberRepository;
    private final ConversationRepository conversationRepository;
    private final UserRepository userRepository;
    private final UserBlockRepository blockRepository;
    private final ApplicationEventPublisher eventPublisher;

    public ReactionService(MessageRepository messageRepository,
                           MessageReactionRepository reactionRepository,
                           ReactionEventRepository reactionEventRepository,
                           ConversationMemberRepository memberRepository,
                           ConversationRepository conversationRepository,
                           UserRepository userRepository,
                           ApplicationEventPublisher eventPublisher) {
        this(messageRepository, reactionRepository, reactionEventRepository, memberRepository,
                conversationRepository, userRepository, null, eventPublisher);
    }

    @Autowired
    public ReactionService(MessageRepository messageRepository,
                           MessageReactionRepository reactionRepository,
                           ReactionEventRepository reactionEventRepository,
                           ConversationMemberRepository memberRepository,
                           ConversationRepository conversationRepository,
                           UserRepository userRepository,
                           UserBlockRepository blockRepository,
                           ApplicationEventPublisher eventPublisher) {
        this.messageRepository = messageRepository;
        this.reactionRepository = reactionRepository;
        this.reactionEventRepository = reactionEventRepository;
        this.memberRepository = memberRepository;
        this.conversationRepository = conversationRepository;
        this.userRepository = userRepository;
        this.blockRepository = blockRepository;
        this.eventPublisher = eventPublisher;
    }

    /**
     * Toggles {@code emoji} on {@code messageId} for {@code userId}: removes
     * it when present, adds it when absent. Member-only on the message's
     * conversation. Always broadcasts the post-toggle aggregate — a replayed
     * frame is truthful and idempotent for receivers (the payload replaces,
     * never merges, client state).
     *
     * @throws ApiException {@code VALIDATION_FAILED} (blank / &gt;16-char
     *                      emoji), {@code MESSAGE_NOT_FOUND},
     *                      {@code NOT_MEMBER}
     */
    @Transactional
    public void toggle(UUID userId, UUID messageId, ReactRequest request) {
        String emoji = normalizeEmoji(request == null ? null : request.emoji());
        Message message = requireReactableMessage(userId, messageId);
        UUID conversationId = message.getConversation().getId();

        int removed = reactionRepository.deleteOne(messageId, userId, emoji);
        boolean added = removed == 0;
        if (added) {
            reactionRepository.insertIgnoringConflict(messageId, userId, emoji);
        }
        recordEvent(conversationId, messageId, userId, emoji,
                added ? ReactionEvent.Action.ADD : ReactionEvent.Action.REMOVE);

        eventPublisher.publishEvent(new ReactionUpdatedEvent(
                conversationId, new ReactionUpdatedPayload(messageId, aggregate(messageId),
                        message.getCreatedAt())));
        log.info("Reaction {} {} on message {} by {}", emoji,
                added ? "added" : "removed", messageId, userId);
    }

    /**
     * Idempotent add: places {@code emoji} if the caller does not already have
     * it, and is a no-op when they do. A replay therefore never inverts state —
     * the safe verb for an offline outbox retry.
     *
     * @throws ApiException {@code VALIDATION_FAILED} (blank / &gt;16-char
     *                      emoji), {@code MESSAGE_NOT_FOUND},
     *                      {@code NOT_MEMBER}, {@code MESSAGE_DELETED}
     */
    @Transactional
    public void add(UUID userId, UUID messageId, String emoji) {
        String normalized = normalizeEmoji(emoji);
        Message message = requireReactableMessage(userId, messageId);
        UUID conversationId = message.getConversation().getId();

        if (reactionRepository.insertIgnoringConflict(messageId, userId, normalized) > 0) {
            recordEvent(conversationId, messageId, userId, normalized, ReactionEvent.Action.ADD);
        }
        eventPublisher.publishEvent(new ReactionUpdatedEvent(
                conversationId, new ReactionUpdatedPayload(messageId, aggregate(messageId),
                        message.getCreatedAt())));
        log.info("Reaction {} added on message {} by {}", normalized, messageId, userId);
    }

    /**
     * Idempotent remove: deletes the caller's {@code emoji} if present and is a
     * no-op when it is already absent.
     *
     * @throws ApiException {@code VALIDATION_FAILED} (blank / &gt;16-char
     *                      emoji), {@code MESSAGE_NOT_FOUND},
     *                      {@code NOT_MEMBER}, {@code MESSAGE_DELETED}
     */
    @Transactional
    public void remove(UUID userId, UUID messageId, String emoji) {
        String normalized = normalizeEmoji(emoji);
        Message message = requireReactableMessage(userId, messageId);
        UUID conversationId = message.getConversation().getId();

        if (reactionRepository.deleteOne(messageId, userId, normalized) > 0) {
            recordEvent(conversationId, messageId, userId, normalized, ReactionEvent.Action.REMOVE);
        }
        eventPublisher.publishEvent(new ReactionUpdatedEvent(
                conversationId, new ReactionUpdatedPayload(messageId, aggregate(messageId),
                        message.getCreatedAt())));
        log.info("Reaction {} removed on message {} by {}", normalized, messageId, userId);
    }

    /**
     * Loads the message and enforces the reaction policy: the caller must be a
     * member of the message's conversation and the message must not be deleted.
     *
     * <p><b>Lock order:</b> the reacting user is locked {@code FOR KEY SHARE}
     * first, then the message's conversation, then the message row itself. The
     * non-locking projection only discovers the conversation id; membership,
     * conversation presence and deletion state are revalidated after the locks
     * are held. A plain non-locking entity read here would leave a stale managed
     * {@code Message} behind and would take the message lock before the
     * conversation lock, inverting the canonical order.
     */
    private Message requireReactableMessage(UUID userId, UUID messageId) {
        Optional<UUID> knownConversationId = messageRepository.findConversationIdById(messageId);
        userRepository.lockForKeyShareSorted(List.of(userId));
        Conversation conversation = knownConversationId.map(id -> conversationRepository.findByIdForUpdate(id)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"))).orElse(null);
        Message message = messageRepository.findByIdForUpdate(messageId)
                .orElseThrow(() -> ApiException.of(
                        ApiErrorCode.MESSAGE_NOT_FOUND, "Message not found"));
        UUID conversationId = message.getConversation().getId();
        if (knownConversationId.isPresent() && !knownConversationId.get().equals(conversationId)) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR,
                    "Message conversation changed while locking the reaction");
        }
        if (!memberRepository.existsAdmittedAt(conversationId, userId, message.getCreatedAt())) {
            throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation");
        }
        if (message.isPeerSuppressed() && !message.getSender().getId().equals(userId)) {
            throw ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND, "Message not found");
        }
        if (message.getDeletedAt() != null
                || (message.getExpiresAt() != null
                        && !message.getExpiresAt().isAfter(java.time.Instant.now()))) {
            throw ApiException.of(ApiErrorCode.MESSAGE_DELETED, "Message was deleted");
        }
        if (conversation == null) {
            conversation = message.getConversation();
        }
        enforceDirectBlockPolicy(conversation, userId);
        return message;
    }

    private void enforceDirectBlockPolicy(Conversation conversation, UUID userId) {
        if (blockRepository == null || conversation == null
                || conversation.getType() != Conversation.Type.DIRECT) {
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
                    "Cannot react in this conversation");
        }
    }

    /** Appends the change to the audit log in the same transaction as the toggle. */
    private void recordEvent(UUID conversationId, UUID messageId, UUID userId, String emoji,
                             ReactionEvent.Action action) {
        reactionEventRepository.lockConversationEvents(conversationId);
        reactionEventRepository.insert(conversationId, messageId, userId, emoji, action.name());
    }

    /**
     * Post-toggle aggregate for the broadcast: every emoji on the message
     * with its reactor id list, ordered by emoji for a stable wire shape.
     */
    private List<ReactionSlice> aggregate(UUID messageId) {
        Map<String, List<UUID>> byEmoji = new TreeMap<>();
        for (ReactionRow row : reactionRepository.findRowsByMessageIdIn(List.of(messageId))) {
            byEmoji.computeIfAbsent(row.emoji(), k -> new ArrayList<>()).add(row.userId());
        }
        return byEmoji.entrySet().stream()
                .map(e -> new ReactionSlice(e.getKey(), e.getValue().size(), List.copyOf(e.getValue())))
                .toList();
    }

    /** The shared message/feed emoji rule. */
    private static String normalizeEmoji(String raw) {
        return ReactionEmoji.normalize(raw);
    }
}
