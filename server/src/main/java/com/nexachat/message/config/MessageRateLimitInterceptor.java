package com.nexachat.message.config;

import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.RequestPaths;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.NonNull;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Pattern;
import com.nexachat.message.support.MessageRateLimitKeys;
@Component
public class MessageRateLimitInterceptor implements HandlerInterceptor {

    private static final Pattern MESSAGE_SEND =
            Pattern.compile("^/api/v1/conversations/[^/]+/messages$");
    private static final Pattern NOTE_REPLY =
            Pattern.compile("^/api/(?:v1|social/v1)/notes/[^/]+/reply$");
    private static final Pattern NOTE_IMAGE_UPLOAD =
            Pattern.compile("^/api/(?:v1|social/v1)/notes/me/image$");
    private static final Pattern NOTE_MUTATION =
            Pattern.compile("^/api/(?:v1|social/v1)/notes/(?:me|close-friends/[^/]+|[^/]+)$");
    private static final Pattern ATTACHMENT_UPLOAD =
            Pattern.compile("^/api/v1/attachments(?:/presign|/[^/]+/(?:copy|finalize))?$");
    private static final Pattern FEED_MEDIA_WRITE =
            Pattern.compile("^/api/(?:v1/feed/media|social/v1/media)/(?:presign|[^/]+/finalize)$");
    private static final Pattern LINK_PREVIEW =
            Pattern.compile("^/api/v1/links/preview$");
    private static final Pattern FIREBASE_REALTIME =
            Pattern.compile("^/api/v1/realtime/firebase-(?:token|lease)$");
    private static final Pattern MESSAGE_MUTATION =
            Pattern.compile("^/api/v1/conversations/[^/]+/messages/[^/]+$");
    private static final Pattern MESSAGE_REACTION =
            Pattern.compile("^/api/v1/messages/[^/]+/reactions(?:/[^/]+)?$");
    private static final Pattern MESSAGE_STAR =
            Pattern.compile("^/api/v1/messages/[^/]+/star$");
    private static final Pattern MESSAGE_ACK =
            Pattern.compile("^/api/v1/conversations/[^/]+/(?:read|delivered)$");
    private static final Pattern PIN_MUTATION =
            Pattern.compile("^/api/v1/conversations/[^/]+/pins(?:/[^/]+)?$");
    private static final String CONVERSATION_GROUP_CREATE = "/api/v1/conversations/group";
    private static final String CONVERSATION_DIRECT_CREATE = "/api/v1/conversations/direct";
    private static final Pattern CONVERSATION_RENAME =
            Pattern.compile("^/api/v1/conversations/[^/]+$");
    private static final Pattern CONVERSATION_DISAPPEARING =
            Pattern.compile("^/api/v1/conversations/[^/]+/disappearing$");
    private static final Pattern CONVERSATION_MEMBERSHIP =
            Pattern.compile("^/api/v1/conversations/[^/]+/(?:members|members/[^/]+|leave)$");
    private static final Pattern CONVERSATION_JOIN_REVIEW =
            Pattern.compile("^/api/v1/conversations/[^/]+/join-requests/[^/]+/(?:approve|reject)$");
    private static final Pattern CONVERSATION_E2EE =
            Pattern.compile("^/api/v1/conversations/[^/]+/e2ee$");
    private static final Pattern CONVERSATION_AI_OPT_OUT =
            Pattern.compile("^/api/v1/conversations/[^/]+/ai-opt-out$");
    private static final Pattern STREAK_CHECK_IN =
            Pattern.compile("^/api/v1/streaks/check-in$");
    private static final String SEARCH_PATH = "/messages/search";

    private final RateLimitService rateLimitService;
    private final long sendPerWindow;
    private final long sendWindowSeconds;
    private final long editDeletePerMinute;
    private final long searchPerMinute;
    private final long reactionPerMinute;
    private final long starPerMinute;
    private final long pinPerMinute;
    private final long acksPerWindow;
    private final long ackWindowSeconds;
    private final long conversationMutationPerMinute;
    private final long conversationMembershipPerMinute;
    private final long streakCheckInPerMinute;

    public MessageRateLimitInterceptor(
            RateLimitService rateLimitService,
            @Value("${nexachat.rate-limit.stomp.messages-per-window:30}") long sendPerWindow,
            @Value("${nexachat.rate-limit.stomp.window-seconds:10}") long sendWindowSeconds,
            @Value("${nexachat.rate-limit.messages.edit-delete-per-minute:30}") long editDeletePerMinute,
            @Value("${nexachat.rate-limit.messages.search-per-minute:60}") long searchPerMinute,
            @Value("${nexachat.rate-limit.messages.reaction-per-minute:60}") long reactionPerMinute,
            @Value("${nexachat.rate-limit.messages.star-per-minute:60}") long starPerMinute,
            @Value("${nexachat.rate-limit.messages.pin-per-minute:30}") long pinPerMinute,
            @Value("${nexachat.rate-limit.stomp.acks-per-window:120}") long acksPerWindow,
            @Value("${nexachat.rate-limit.stomp.ack-window-seconds:10}") long ackWindowSeconds,
            @Value("${nexachat.rate-limit.messages.conversation-mutation-per-minute:10}")
            long conversationMutationPerMinute,
            @Value("${nexachat.rate-limit.messages.conversation-membership-per-minute:30}")
            long conversationMembershipPerMinute,
            @Value("${nexachat.rate-limit.messages.streak-check-in-per-minute:10}")
            long streakCheckInPerMinute) {
        this.rateLimitService = rateLimitService;
        this.sendPerWindow = sendPerWindow;
        this.sendWindowSeconds = sendWindowSeconds;
        this.editDeletePerMinute = editDeletePerMinute;
        this.searchPerMinute = searchPerMinute;
        this.reactionPerMinute = reactionPerMinute;
        this.starPerMinute = starPerMinute;
        this.pinPerMinute = pinPerMinute;
        this.acksPerWindow = acksPerWindow;
        this.ackWindowSeconds = ackWindowSeconds;
        this.conversationMutationPerMinute = conversationMutationPerMinute;
        this.conversationMembershipPerMinute = conversationMembershipPerMinute;
        this.streakCheckInPerMinute = streakCheckInPerMinute;
    }

    @Override
    public boolean preHandle(@NonNull HttpServletRequest request,
                             @NonNull HttpServletResponse response,
                             @NonNull Object handler) {
        String method = request.getMethod();
        String path = RequestPaths.normalizedPath(request);
        String bucket;
        long capacity;
        Duration refillPeriod;
        if ("POST".equals(method) && (MESSAGE_SEND.matcher(path).matches() || NOTE_REPLY.matcher(path).matches())) {
            return consume(MessageRateLimitKeys.send(principalKey()),
                    sendPerWindow, Duration.ofSeconds(sendWindowSeconds));
        } else if (("PATCH".equals(method) || "DELETE".equals(method))
                && MESSAGE_MUTATION.matcher(path).matches()) {
            bucket = "message-write|";
            capacity = editDeletePerMinute;
            refillPeriod = Duration.ofMinutes(1);
        } else if (("POST".equals(method) || "PUT".equals(method) || "DELETE".equals(method))
                && MESSAGE_REACTION.matcher(path).matches()) {
            bucket = "message-reaction|";
            capacity = reactionPerMinute;
            refillPeriod = Duration.ofMinutes(1);
        } else if (("PUT".equals(method) || "DELETE".equals(method))
                && MESSAGE_STAR.matcher(path).matches()) {
            bucket = "message-star|";
            capacity = starPerMinute;
            refillPeriod = Duration.ofMinutes(1);
        } else if ("POST".equals(method) && MESSAGE_ACK.matcher(path).matches()) {
            return consume(MessageRateLimitKeys.ack(principalKey()),
                    acksPerWindow, Duration.ofSeconds(ackWindowSeconds));
        } else if (("POST".equals(method) || "DELETE".equals(method))
                && PIN_MUTATION.matcher(path).matches()) {
            bucket = "message-pin|";
            capacity = pinPerMinute;
            refillPeriod = Duration.ofMinutes(1);
        } else if ((("PUT".equals(method) || "DELETE".equals(method))
                && NOTE_MUTATION.matcher(path).matches())
                || (("POST".equals(method) || "DELETE".equals(method))
                && NOTE_IMAGE_UPLOAD.matcher(path).matches())) {
            bucket = "notes-write|";
            capacity = editDeletePerMinute;
            refillPeriod = Duration.ofMinutes(1);
        } else if ("POST".equals(method) && (ATTACHMENT_UPLOAD.matcher(path).matches()
                || FEED_MEDIA_WRITE.matcher(path).matches())) {
            bucket = "attachment-upload|";
            capacity = editDeletePerMinute;
            refillPeriod = Duration.ofMinutes(1);
        } else if ("POST".equals(method) && LINK_PREVIEW.matcher(path).matches()) {
            bucket = "link-preview|";
            capacity = editDeletePerMinute;
            refillPeriod = Duration.ofMinutes(1);
        } else if ("POST".equals(method) && FIREBASE_REALTIME.matcher(path).matches()) {
            bucket = "firebase-realtime|";
            capacity = searchPerMinute;
            refillPeriod = Duration.ofMinutes(1);
        } else if (("POST".equals(method) && (CONVERSATION_GROUP_CREATE.equals(path)
                || CONVERSATION_DIRECT_CREATE.equals(path)))
                || ("PATCH".equals(method) && CONVERSATION_RENAME.matcher(path).matches())
                || ("PUT".equals(method) && (CONVERSATION_DISAPPEARING.matcher(path).matches()
                        || CONVERSATION_E2EE.matcher(path).matches()))) {
            // Group/direct creation, rename, disappearing-timer and E2EE toggles
            // share one mutation budget. Direct open stays idempotent for an
            // existing pair but still charges the budget so opening chats with
            // many distinct targets cannot grow conversation/member rows freely.
            bucket = "conversation-mutation|";
            capacity = conversationMutationPerMinute;
            refillPeriod = Duration.ofMinutes(1);
        } else if (("POST".equals(method) || "DELETE".equals(method))
                && (CONVERSATION_MEMBERSHIP.matcher(path).matches()
                        || ("POST".equals(method) && CONVERSATION_JOIN_REVIEW.matcher(path).matches()))) {
            bucket = "conversation-membership|";
            capacity = conversationMembershipPerMinute;
            refillPeriod = Duration.ofMinutes(1);
        } else if (("PUT".equals(method) || "DELETE".equals(method))
                && CONVERSATION_AI_OPT_OUT.matcher(path).matches()) {
            // Opting out purges conversation-wide derived caches. Keep repeated
            // writes from turning idempotent privacy controls into a free purge
            // loop; reads remain unlimited so the state can always be checked.
            bucket = "conversation-ai-opt-out|";
            capacity = conversationMutationPerMinute;
            refillPeriod = Duration.ofMinutes(1);
        } else if ("POST".equals(method) && STREAK_CHECK_IN.matcher(path).matches()) {
            bucket = "streak-check-in|";
            capacity = streakCheckInPerMinute;
            refillPeriod = Duration.ofMinutes(1);
        } else if ("GET".equals(method) && path.endsWith(SEARCH_PATH)) {
            bucket = "message-search|";
            capacity = searchPerMinute;
            refillPeriod = Duration.ofMinutes(1);
        } else {
            return true;
        }

        return consume(bucket + principalKey(), capacity, refillPeriod);
    }

    private boolean consume(String bucketKey, long capacity, Duration refillPeriod) {
        RateLimitService.Consumption consumption = rateLimitService.tryConsume(
                bucketKey, capacity, refillPeriod);
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED,
                    "Rate limit exceeded, try again later",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
        return true;
    }

    private static String principalKey() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof JwtPrincipal principal) {
            return "user:" + principal.userId();
        }
        return MessageRateLimitKeys.ANONYMOUS;
    }
}
