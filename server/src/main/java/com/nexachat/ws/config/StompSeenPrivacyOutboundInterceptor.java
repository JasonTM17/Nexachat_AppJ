package com.nexachat.ws.config;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.config.HardeningP3Properties;
import com.nexachat.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.NonNull;
import org.springframework.lang.Nullable;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.nexachat.ws.model.EventEnvelope;
import com.nexachat.ws.model.WsEventType;
import com.nexachat.ws.service.StompSessionRegistry;
import com.nexachat.ws.support.StompFrameAuthContext;
/**
 * Reciprocity half of the "seen" privacy switch: a user who hides read
 * receipts also stops receiving other members' {@code MESSAGE_READ} frames.
 *
 * <p>The simple broker fans a topic frame out to every subscriber, so the
 * client outbound channel — which runs once per recipient session — is the
 * only place where a per-recipient receipt filter is possible without changing
 * the frozen topic contract. Only {@code MESSAGE_READ} envelopes are
 * inspected; every other frame passes untouched.
 */
@Component
public class StompSeenPrivacyOutboundInterceptor implements ChannelInterceptor {

    private static final Logger log = LoggerFactory.getLogger(StompSeenPrivacyOutboundInterceptor.class);

    private static final String UUID_PATTERN =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    private static final Pattern CONVERSATION_TOPIC =
            Pattern.compile("^/topic/conversations\\.(" + UUID_PATTERN + ")$");
    private static final String MESSAGE_READ = WsEventType.MESSAGE_READ.name();

    private final UserRepository userRepository;
    private final StompSessionRegistry sessionRegistry;
    private final ObjectMapper objectMapper;
    private final StompFrameAuthContext frameAuthContext;
    private final HardeningP3Properties p3Properties;

    public StompSeenPrivacyOutboundInterceptor(UserRepository userRepository,
                                               StompSessionRegistry sessionRegistry,
                                               ObjectMapper objectMapper) {
        this(userRepository, sessionRegistry, objectMapper, (StompFrameAuthContext) null, null);
    }

    @Autowired
    public StompSeenPrivacyOutboundInterceptor(UserRepository userRepository,
                                               StompSessionRegistry sessionRegistry,
                                               ObjectMapper objectMapper,
                                               ObjectProvider<StompFrameAuthContext> frameAuthContextProvider,
                                               ObjectProvider<HardeningP3Properties> p3PropertiesProvider) {
        this(userRepository, sessionRegistry, objectMapper,
                frameAuthContextProvider != null ? frameAuthContextProvider.getIfAvailable() : null,
                p3PropertiesProvider != null ? p3PropertiesProvider.getIfAvailable(HardeningP3Properties::new) : null);
    }

    public StompSeenPrivacyOutboundInterceptor(UserRepository userRepository,
                                        StompSessionRegistry sessionRegistry,
                                        ObjectMapper objectMapper,
                                        @Nullable StompFrameAuthContext frameAuthContext,
                                        @Nullable HardeningP3Properties p3Properties) {
        this.userRepository = userRepository;
        this.sessionRegistry = sessionRegistry;
        this.objectMapper = objectMapper;
        this.frameAuthContext = frameAuthContext;
        this.p3Properties = p3Properties != null ? p3Properties : new HardeningP3Properties();
    }

    @Override
    @Nullable
    public Message<?> preSend(@NonNull Message<?> message, @NonNull MessageChannel channel) {
        String destination = SimpMessageHeaderAccessor.getDestination(message.getHeaders());
        Matcher topic = destination == null ? null : CONVERSATION_TOPIC.matcher(destination);
        if (topic == null || !topic.matches() || !isReadReceipt(message.getPayload())) {
            return message;
        }
        UUID userId = sessionRegistry.userIdForSession(
                SimpMessageHeaderAccessor.getSessionId(message.getHeaders()));
        if (userId == null) {
            // Unbound sessions are already dropped by the membership
            // interceptor; without a recipient there is no privacy decision.
            return message;
        }
        HardeningP3Properties.Mode mode = p3Properties.getStompBatch().getMode();
        if (frameAuthContext != null
                && mode == HardeningP3Properties.Mode.ENFORCE
                && message.getPayload() instanceof byte[] bytes) {
            UUID conversationId = UUID.fromString(topic.group(1));
            return frameAuthContext.isShowSeen(conversationId, userId, bytes) ? message : null;
        }
        boolean legacyShowSeen = userRepository.findShowSeenById(userId).orElse(true);
        if (frameAuthContext != null
                && mode == HardeningP3Properties.Mode.DRY_RUN
                && message.getPayload() instanceof byte[] bytes) {
            UUID conversationId = UUID.fromString(topic.group(1));
            boolean batchedShowSeen = frameAuthContext.isShowSeen(conversationId, userId, bytes);
            if (legacyShowSeen != batchedShowSeen) {
                log.warn("STOMP seen-privacy dry-run mismatch for conversation {} user {}: legacy={}, batched={}",
                        conversationId, userId, legacyShowSeen, batchedShowSeen);
            }
        }
        return legacyShowSeen ? message : null;
    }

    /**
     * Reads only the {@code eventType} field of the envelope, so a large
     * {@code MESSAGE_CREATED} payload is never materialised just to decide
     * that it is not a receipt.
     */
    private boolean isReadReceipt(Object payload) {
        if (payload instanceof EventEnvelope envelope) {
            return envelope.eventType() == WsEventType.MESSAGE_READ;
        }
        JsonParser parser = null;
        try {
            if (payload instanceof byte[] bytes) {
                parser = objectMapper.getFactory().createParser(bytes);
            } else if (payload instanceof String text) {
                parser = objectMapper.getFactory().createParser(text);
            } else {
                return false;
            }
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return false;
            }
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String field = parser.currentName();
                JsonToken value = parser.nextToken();
                if ("eventType".equals(field)) {
                    return value == JsonToken.VALUE_STRING
                            && MESSAGE_READ.equals(parser.getText());
                }
                parser.skipChildren();
            }
        } catch (IOException ignored) {
            // Not a JSON envelope: nothing to filter.
        } finally {
            if (parser != null) {
                try {
                    parser.close();
                } catch (IOException ignored) {
                    // Nothing actionable.
                }
            }
        }
        return false;
    }
}
