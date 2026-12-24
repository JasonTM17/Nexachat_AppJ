package com.nexachat.ws.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.config.HardeningP3Properties;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.user.repository.UserBlockRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.NonNull;
import org.springframework.lang.Nullable;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.stereotype.Component;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.nexachat.ws.service.StompSessionRegistry;
import com.nexachat.ws.support.StompFrameAuthContext;
/**
 * Re-checks membership for every conversation-topic delivery. The simple
 * broker shares a topic subscription across sessions and cannot filter its
 * recipients when membership changes.
 */
@Component
public class StompConversationMembershipOutboundInterceptor implements ChannelInterceptor {

    private static final Logger log = LoggerFactory.getLogger(StompConversationMembershipOutboundInterceptor.class);

    private static final String UUID_PATTERN =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    private static final Pattern CONVERSATION_TOPIC =
            Pattern.compile("^/topic/conversations\\.(" + UUID_PATTERN + ")$");

    private static final ObjectMapper FRAME_READER = new ObjectMapper();

    private final ConversationMemberRepository memberRepository;
    private final MessageRepository messageRepository;
    private final UserBlockRepository blockRepository;
    private final StompSessionRegistry sessionRegistry;
    private final StompFrameAuthContext frameAuthContext;
    private final HardeningP3Properties p3Properties;

    public StompConversationMembershipOutboundInterceptor(
            ConversationMemberRepository memberRepository,
            MessageRepository messageRepository,
            UserBlockRepository blockRepository,
            StompSessionRegistry sessionRegistry) {
        this(memberRepository, messageRepository, blockRepository, sessionRegistry,
                (StompFrameAuthContext) null, (HardeningP3Properties) null);
    }

    @Autowired
    public StompConversationMembershipOutboundInterceptor(
            ConversationMemberRepository memberRepository,
            MessageRepository messageRepository,
            UserBlockRepository blockRepository,
            StompSessionRegistry sessionRegistry,
            ObjectProvider<StompFrameAuthContext> frameAuthContextProvider,
            ObjectProvider<HardeningP3Properties> p3PropertiesProvider) {
        this(memberRepository, messageRepository, blockRepository, sessionRegistry,
                frameAuthContextProvider != null ? frameAuthContextProvider.getIfAvailable() : null,
                p3PropertiesProvider != null ? p3PropertiesProvider.getIfAvailable(HardeningP3Properties::new) : null);
    }

    public StompConversationMembershipOutboundInterceptor(
            ConversationMemberRepository memberRepository,
            MessageRepository messageRepository,
            UserBlockRepository blockRepository,
            StompSessionRegistry sessionRegistry,
            @Nullable StompFrameAuthContext frameAuthContext,
            @Nullable HardeningP3Properties p3Properties) {
        this.memberRepository = memberRepository;
        this.messageRepository = messageRepository;
        this.blockRepository = blockRepository;
        this.sessionRegistry = sessionRegistry;
        this.frameAuthContext = frameAuthContext;
        this.p3Properties = p3Properties != null ? p3Properties : new HardeningP3Properties();
    }

    @Override
    @Nullable
    public Message<?> preSend(@NonNull Message<?> message, @NonNull MessageChannel channel) {
        // The broker sends CONNECTED before SessionConnectedEvent binds the
        // authenticated session. This empty handshake frame is safe to pass;
        // application payloads remain gated until binding is complete.
        SimpMessageType messageType = SimpMessageHeaderAccessor.getMessageType(message.getHeaders());
        if (StompHeaderAccessor.getCommand(message.getHeaders()) == StompCommand.CONNECTED
                || messageType == SimpMessageType.CONNECT_ACK
                || messageType == SimpMessageType.DISCONNECT_ACK
                || messageType == SimpMessageType.HEARTBEAT) {
            return message;
        }
        String sessionId = SimpMessageHeaderAccessor.getSessionId(message.getHeaders());
        if (sessionId != null && !sessionRegistry.isAuthenticatedSession(sessionId)) {
            return null;
        }
        String destination = SimpMessageHeaderAccessor.getDestination(message.getHeaders());
        Matcher topic = destination == null ? null : CONVERSATION_TOPIC.matcher(destination);
        if (topic == null || !topic.matches()) {
            return isAuthenticatedOrInternalMessage(sessionId) ? message : null;
        }

        UUID conversationId = UUID.fromString(topic.group(1));
        UUID userId = userIdForSession(sessionId);
        if (userId == null) {
            return null;
        }
        if (!(message.getPayload() instanceof byte[] bytes)) {
            if (!memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)) {
                return null;
            }
            return isAuthenticatedOrInternalMessage(sessionId) ? message : null;
        }
        HardeningP3Properties.Mode batchMode = p3Properties.getStompBatch().getMode();
        if (frameAuthContext != null && batchMode == HardeningP3Properties.Mode.ENFORCE) {
            return preSendBatched(conversationId, userId, sessionId, message, bytes);
        }
        if (frameAuthContext != null && batchMode == HardeningP3Properties.Mode.DRY_RUN) {
            Message<?> legacy = preSendLegacy(conversationId, userId, sessionId, message, bytes);
            Message<?> batched = preSendBatched(conversationId, userId, sessionId, message, bytes);
            if (!equivalentOutcome(legacy, batched)) {
                log.warn("STOMP batch dry-run mismatch for conversation {} user {}: legacyPresent={}, batchedPresent={}",
                        conversationId, userId, legacy != null, batched != null);
            }
            return legacy;
        }
        return preSendLegacy(conversationId, userId, sessionId, message, bytes);
    }

    private static boolean equivalentOutcome(@Nullable Message<?> a, @Nullable Message<?> b) {
        if ((a == null) != (b == null)) {
            return false;
        }
        if (a == null) {
            return true;
        }
        if (a.getPayload() instanceof byte[] bytesA && b.getPayload() instanceof byte[] bytesB) {
            return java.util.Arrays.equals(bytesA, bytesB);
        }
        return java.util.Objects.equals(a.getPayload(), b.getPayload());
    }

    @Nullable
    private Message<?> preSendBatched(UUID conversationId, UUID userId, @Nullable String sessionId,
                                      Message<?> message, byte[] bytes) {
        StompFrameAuthContext.FrameSnapshot snapshot = frameAuthContext.forFrame(conversationId, bytes);
        if (!snapshot.isMember(userId)) {
            return null;
        }
        final JsonNode root;
        try {
            root = snapshot.parsedRoot(bytes);
        } catch (java.io.IOException e) {
            return null;
        }
        if (!admittedToFrameBatched(snapshot, userId, root)) {
            return null;
        }
        if (!visiblePastBlocksBatched(snapshot, userId, root)) {
            return null;
        }
        Message<?> released = withoutUnadmittedQuoteBatched(snapshot, userId, message, root);
        return isAuthenticatedOrInternalMessage(sessionId) ? released : null;
    }

    @Nullable
    private Message<?> preSendLegacy(UUID conversationId, UUID userId, @Nullable String sessionId,
                                     Message<?> message, byte[] bytes) {
        if (!memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)) {
            return null;
        }
        // One parse per delivered frame — admission, block and quote checks
        // each used to re-read the same bytes.
        final JsonNode root;
        try {
            root = FRAME_READER.readTree(bytes);
        } catch (java.io.IOException e) {
            // An unreadable frame was already admitted by creation time; drop
            // it rather than risk releasing a quote the recipient may not read.
            return null;
        }
        if (!admittedToFrame(conversationId, userId, root)) {
            return null;
        }
        if (!visiblePastBlocks(userId, root)) {
            return null;
        }
        Message<?> released = withoutUnadmittedQuote(conversationId, userId, message, root);
        // The membership lookup can block while revocation unbinds and closes
        // the socket, so validate the session again before releasing the frame.
        return isAuthenticatedOrInternalMessage(sessionId) ? released : null;
    }

    @Nullable
    private Message<?> withoutUnadmittedQuoteBatched(StompFrameAuthContext.FrameSnapshot snapshot,
                                                     UUID userId,
                                                     Message<?> message,
                                                     JsonNode root) {
        try {
            String type = root.path("eventType").asText("");
            if (!"MESSAGE_CREATED".equals(type) && !"MESSAGE_UPDATED".equals(type)) {
                return message;
            }
            JsonNode payload = root.path("payload");
            JsonNode replyTo = payload.path("replyTo");
            if (!replyTo.isObject()) {
                return message;
            }
            Instant quotedAt = parseInstant(replyTo.path("createdAt"));
            UUID quotedId = parseUuid(replyTo.path("id"));
            boolean admitted = quotedAt != null && snapshot.isAdmittedAt(userId, quotedAt);
            boolean hidden = quotedId != null && snapshot.peerSuppressedSenderId(quotedId)
                    .map(senderId -> !senderId.equals(userId))
                    .orElse(false);
            if (admitted && !hidden && quotedId != null) {
                return message;
            }
            // Copy before mutating so shared cached JsonNode keeps replyTo for other admitted subscribers.
            com.fasterxml.jackson.databind.node.ObjectNode clonedRoot =
                    (com.fasterxml.jackson.databind.node.ObjectNode) root.deepCopy();
            ((com.fasterxml.jackson.databind.node.ObjectNode) clonedRoot.path("payload")).remove("replyTo");
            return org.springframework.messaging.support.MessageBuilder
                    .createMessage(FRAME_READER.writeValueAsBytes(clonedRoot), message.getHeaders());
        } catch (java.io.IOException | ClassCastException e) {
            return null;
        }
    }

    private boolean visiblePastBlocksBatched(StompFrameAuthContext.FrameSnapshot snapshot,
                                             UUID recipientId,
                                             JsonNode root) {
        JsonNode payloadNode = root.path("payload");
        return switch (root.path("eventType").asText("")) {
            case "USER_TYPING", "MESSAGE_READ", "MESSAGE_DELIVERED", "LOCATION_LIVE_UPDATED" -> {
                UUID actorId = parseUuid(payloadNode.path("userId"));
                yield actorId == null || actorId.equals(recipientId)
                        || !snapshot.hasBlockEdge(actorId, recipientId);
            }
            case "MESSAGE_CREATED", "MESSAGE_UPDATED" -> {
                UUID messageId = parseUuid(payloadNode.path("id"));
                yield messageId == null || snapshot.peerSuppressedSenderId(messageId)
                        .map(senderId -> senderId.equals(recipientId))
                        .orElse(true);
            }
            case "MESSAGE_DELETED", "PIN_UPDATED", "REACTION_UPDATED" -> {
                UUID messageId = parseUuid(payloadNode.path("messageId"));
                yield messageId == null || snapshot.peerSuppressedSenderId(messageId)
                        .map(senderId -> senderId.equals(recipientId))
                        .orElse(true);
            }
            default -> true;
        };
    }

    private boolean admittedToFrameBatched(StompFrameAuthContext.FrameSnapshot snapshot,
                                           UUID userId,
                                           JsonNode root) {
        JsonNode created = messageCreatedAtNode(root);
        if (created == null) {
            return true;
        }
        Instant createdAt = parseInstant(created);
        return createdAt != null && snapshot.isAdmittedAt(userId, createdAt);
    }

    /**
     * A message frame may quote an older message. The quote preview is removed for a recipient who
     * was not a member when the quoted message was sent, matching what history shows them.
     */
    @Nullable
    private Message<?> withoutUnadmittedQuote(UUID conversationId, UUID userId, Message<?> message,
                                              JsonNode root) {
        try {
            String type = root.path("eventType").asText("");
            if (!"MESSAGE_CREATED".equals(type) && !"MESSAGE_UPDATED".equals(type)) {
                return message;
            }
            JsonNode payload = root.path("payload");
            JsonNode replyTo = payload.path("replyTo");
            if (!replyTo.isObject()) {
                return message;
            }
            Instant quotedAt = parseInstant(replyTo.path("createdAt"));
            if (quotedAt != null && memberRepository.existsAdmittedAt(conversationId, userId, quotedAt)
                    && !quoteIsHiddenFrom(replyTo.path("id"), userId)) {
                return message;
            }
            ((com.fasterxml.jackson.databind.node.ObjectNode) payload).remove("replyTo");
            return org.springframework.messaging.support.MessageBuilder
                    .createMessage(FRAME_READER.writeValueAsBytes(root), message.getHeaders());
        } catch (java.io.IOException | ClassCastException e) {
            // Admission of the outer message does not authorize its quote.
            // If stripping fails, releasing the original bytes leaks the
            // forbidden preview; drop the frame instead.
            return null;
        }
    }

    /**
     * V38 block gate, per recipient. Two frame families:
     *
     * <ul>
     *   <li><b>Suppressed content:</b> any frame naming a peer-suppressed
     *       message reaches only that message's sender (the durable flag is
     *       probed by id, so edit/recall/pin/reaction frames about a hidden
     *       row are dropped with it).</li>
     *   <li><b>Activity signals:</b> {@code USER_TYPING}, {@code MESSAGE_READ}
     *       and {@code MESSAGE_DELIVERED} carry the acting member's
     *       {@code userId}; a block edge in either direction stops each side
     *       seeing the other's activity — including inside shared groups.
     *       The actor's own sessions always pass (a self-edge cannot exist).</li>
     * </ul>
     *
     * Runs AFTER the membership gate so only members pay the probe cost.
     */
    private boolean visiblePastBlocks(UUID recipientId, JsonNode root) {
        JsonNode payloadNode = root.path("payload");
        switch (root.path("eventType").asText("")) {
            case "USER_TYPING", "MESSAGE_READ", "MESSAGE_DELIVERED" -> {
                UUID actorId = parseUuid(payloadNode.path("userId"));
                if (actorId == null || actorId.equals(recipientId)) {
                    return true;
                }
                return !blockRepository.existsBetweenEitherDirection(actorId, recipientId);
            }
            // Live-location frames name the sharing member: a block edge in either
            // direction must stop the peer from receiving the actor's real-time
            // position, exactly like the activity signals above. Without this case
            // the default below would let LOCATION_LIVE_UPDATED leak past blocks.
            case "LOCATION_LIVE_UPDATED" -> {
                UUID actorId = parseUuid(payloadNode.path("userId"));
                if (actorId == null || actorId.equals(recipientId)) {
                    return true;
                }
                return !blockRepository.existsBetweenEitherDirection(actorId, recipientId);
            }
            case "MESSAGE_CREATED", "MESSAGE_UPDATED" -> {
                UUID messageId = parseUuid(payloadNode.path("id"));
                return messageId == null || reachesRecipient(messageId, recipientId);
            }
            case "MESSAGE_DELETED", "PIN_UPDATED", "REACTION_UPDATED" -> {
                UUID messageId = parseUuid(payloadNode.path("messageId"));
                return messageId == null || reachesRecipient(messageId, recipientId);
            }
            default -> {
                return true;
            }
        }
    }

    /** A quote of a peer-suppressed message is shown only to that message's own sender. */
    private boolean quoteIsHiddenFrom(JsonNode quotedId, UUID recipientId) {
        try {
            return messageRepository.findPeerSuppressedSenderId(UUID.fromString(quotedId.asText("")))
                    .map(senderId -> !senderId.equals(recipientId))
                    .orElse(false);
        } catch (IllegalArgumentException e) {
            // A quote without a readable id cannot be shown safely.
            return true;
        }
    }

    /** A suppressed row's frames reach only its sender; every other message reaches everyone. */
    private boolean reachesRecipient(UUID messageId, UUID recipientId) {
        return messageRepository.findPeerSuppressedSenderId(messageId)
                .map(senderId -> senderId.equals(recipientId))
                .orElse(true);
    }

    @Nullable
    private static UUID parseUuid(JsonNode node) {
        try {
            return node.isTextual() ? UUID.fromString(node.asText()) : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * A per-message frame reaches only members who were in the conversation when the message was
     * created, so a member admitted later never receives an edit, recall, pin or reaction naming
     * content from their absence.
     */
    private boolean admittedToFrame(UUID conversationId, UUID userId, JsonNode root) {
        JsonNode created = messageCreatedAtNode(root);
        if (created == null) {
            return true;
        }
        Instant createdAt = parseInstant(created);
        // A message frame without a readable creation time cannot be admitted: fail closed.
        return createdAt != null && memberRepository.existsAdmittedAt(conversationId, userId, createdAt);
    }

    /**
     * The field that scopes a per-message frame to the recipient's admission: message frames carry
     * the row's own {@code createdAt}; interaction and recall frames carry {@code messageCreatedAt}
     * for the same check. {@code null} when the event type does not name one message; a missing
     * field on a gated type fails closed in {@link #admittedToFrame}.
     */
    @Nullable
    private static JsonNode messageCreatedAtNode(JsonNode root) {
        JsonNode payload = root.path("payload");
        return switch (root.path("eventType").asText("")) {
            case "MESSAGE_CREATED", "MESSAGE_UPDATED" -> payload.path("createdAt");
            case "MESSAGE_DELETED", "PIN_UPDATED", "REACTION_UPDATED" ->
                    payload.path("messageCreatedAt");
            default -> null;
        };
    }

    @Nullable
    private static Instant parseInstant(JsonNode node) {
        try {
            if (node.isNumber()) {
                java.math.BigDecimal seconds = node.decimalValue();
                long whole = seconds.longValue();
                return Instant.ofEpochSecond(whole, seconds.subtract(java.math.BigDecimal.valueOf(whole))
                        .movePointRight(9).longValue());
            }
            return node.isTextual() ? Instant.parse(node.asText()) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private boolean isAuthenticatedOrInternalMessage(@Nullable String sessionId) {
        return sessionId == null || sessionRegistry.isAuthenticatedSession(sessionId);
    }

    @Nullable
    private UUID userIdForSession(@Nullable String sessionId) {
        // O(1) lookup in the authenticated-session map; the registry scan the
        // SimpUserRegistry would require is O(all sessions) and this runs once
        // per subscriber session per broadcast.
        return sessionRegistry.userIdForSession(sessionId);
    }
}
