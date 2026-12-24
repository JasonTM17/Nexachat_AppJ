package com.nexachat.message.config;

import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.ErrorResponse;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.error.GlobalExceptionHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.time.Duration;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
public class MessageRateLimitInterceptorTest {

    private final RateLimitService rateLimitService = mock(RateLimitService.class);
    private final MessageRateLimitInterceptor interceptor =
            new MessageRateLimitInterceptor(rateLimitService, 30, 10, 30, 60, 60, 60, 30, 120, 10, 10, 30, 10);
    private final UUID userId = UUID.randomUUID();

    @AfterEach
    public void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    public void editAndDeleteShareThirtyPerMinuteUserBucket() {
        authenticate();
        when(rateLimitService.tryConsume("message-write|user:" + userId, 30, Duration.ofMinutes(1)))
                .thenReturn(new RateLimitService.Consumption(true, 0));

        assertThat(preHandle("PATCH", "/api/v1/conversations/room/messages/message")).isTrue();
        assertThat(preHandle("DELETE", "/api/v1/conversations/room/messages/message")).isTrue();
        verify(rateLimitService, org.mockito.Mockito.times(2)).tryConsume(
                "message-write|user:" + userId, 30, Duration.ofMinutes(1));
    }

    @Test
    public void searchUsesSixtyPerMinuteUserBucketAndRejectsExcess() {
        authenticate();
        when(rateLimitService.tryConsume("message-search|user:" + userId, 60, Duration.ofMinutes(1)))
                .thenReturn(new RateLimitService.Consumption(false, 17));

        ApiException error = catchThrowableOfType(ApiException.class,
                () -> preHandle("GET", "/api/v1/conversations/room/messages/search"));

        assertThat(error.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(error.getHttpStatus()).isEqualTo(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS.value());
        assertThat(error.getDetails()).containsEntry("retryAfterSeconds", 17L);
    }

    @Test
    public void restMessageSendAllowsThirtiethRejectsThirtyFirstAndSeparatesPrincipals() {
        RateLimitService realRateLimitService = new RateLimitService();
        MessageRateLimitInterceptor sendInterceptor =
                new MessageRateLimitInterceptor(realRateLimitService, 30, 10, 30, 60, 60, 60, 30, 120, 10, 10, 30, 10);
        UUID firstUserId = UUID.randomUUID();
        UUID secondUserId = UUID.randomUUID();
        authenticate(firstUserId);
        String path = "/api/v1/conversations/" + UUID.randomUUID() + "/messages";

        for (int request = 0; request < 30; request++) {
            assertThat(preHandle(sendInterceptor, "POST", path)).isTrue();
        }
        ApiException error = catchThrowableOfType(ApiException.class,
                () -> preHandle(sendInterceptor, "POST", path));

        assertThat(error.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(error.getHttpStatus()).isEqualTo(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS.value());
        assertThat(error.getDetails()).containsKey("retryAfterSeconds");

        authenticate(secondUserId);
        assertThat(preHandle(sendInterceptor, "POST", path)).isTrue();
    }

    @Test
    public void otherMethodsAndMessageSubroutesAreNotLimitedBySendBucket() {
        authenticate();

        assertThat(preHandle("GET", "/api/v1/conversations/room/messages")).isTrue();
        assertThat(preHandle("PATCH", "/api/v1/conversations/room/messages")).isTrue();
        assertThat(preHandle("POST", "/api/v1/conversations/room/messages/message/reactions")).isTrue();
        assertThat(preHandle("GET", "/api/v1/notes")).isTrue();
        assertThat(preHandle("GET", "/api/v1/notes/close-friends")).isTrue();
        org.mockito.Mockito.verifyNoInteractions(rateLimitService);
    }

    @Test
    public void reactionsReadDeliveredAndPinsUseDedicatedUserBuckets() {
        authenticate();
        when(rateLimitService.tryConsume("message-reaction|user:" + userId, 60, Duration.ofMinutes(1)))
                .thenReturn(new RateLimitService.Consumption(true, 0))
                .thenReturn(new RateLimitService.Consumption(true, 0))
                .thenReturn(new RateLimitService.Consumption(false, 5));
        when(rateLimitService.tryConsume("message-ack|user:" + userId, 120, Duration.ofSeconds(10)))
                .thenReturn(new RateLimitService.Consumption(true, 0))
                .thenReturn(new RateLimitService.Consumption(true, 0));
        when(rateLimitService.tryConsume("message-pin|user:" + userId, 30, Duration.ofMinutes(1)))
                .thenReturn(new RateLimitService.Consumption(true, 0))
                .thenReturn(new RateLimitService.Consumption(true, 0));

        String messageId = UUID.randomUUID().toString();
        assertThat(preHandle("POST", "/api/v1/messages/" + messageId + "/reactions")).isTrue();
        assertThat(preHandle("PUT", "/api/v1/messages/" + messageId + "/reactions/x")).isTrue();
        ApiException reactionLimited = catchThrowableOfType(ApiException.class,
                () -> preHandle("DELETE", "/api/v1/messages/" + messageId + "/reactions/x"));
        assertThat(reactionLimited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);

        assertThat(preHandle("POST", "/api/v1/conversations/room/read")).isTrue();
        assertThat(preHandle("POST", "/api/v1/conversations/room/delivered")).isTrue();
        assertThat(preHandle("POST", "/api/v1/conversations/room/pins")).isTrue();
        assertThat(preHandle("DELETE", "/api/v1/conversations/room/pins/" + messageId)).isTrue();

        verify(rateLimitService, org.mockito.Mockito.times(3))
                .tryConsume("message-reaction|user:" + userId, 60, Duration.ofMinutes(1));
        verify(rateLimitService, org.mockito.Mockito.times(2))
                .tryConsume("message-ack|user:" + userId, 120, Duration.ofSeconds(10));
        verify(rateLimitService, org.mockito.Mockito.times(2))
                .tryConsume("message-pin|user:" + userId, 30, Duration.ofMinutes(1));
    }


    @Test
    public void conversationMutationsMembershipAndStreakCheckInUseDedicatedBuckets() {
        authenticate();
        RateLimitService.Consumption allowed = new RateLimitService.Consumption(true, 0);
        when(rateLimitService.tryConsume(
                "conversation-mutation|user:" + userId, 10, Duration.ofMinutes(1)))
                .thenReturn(allowed, allowed, allowed, new RateLimitService.Consumption(false, 6));
        when(rateLimitService.tryConsume(
                "conversation-membership|user:" + userId, 30, Duration.ofMinutes(1)))
                .thenReturn(allowed, new RateLimitService.Consumption(false, 7));
        when(rateLimitService.tryConsume(
                "streak-check-in|user:" + userId, 10, Duration.ofMinutes(1)))
                .thenReturn(new RateLimitService.Consumption(false, 8));

        assertThat(preHandle("POST", "/api/v1/conversations/group")).isTrue();
        assertThat(preHandle("PATCH", "/api/v1/conversations/room")).isTrue();
        assertThat(preHandle("PUT", "/api/v1/conversations/room/disappearing")).isTrue();
        ApiException mutationLimited = catchThrowableOfType(ApiException.class,
                () -> preHandle("POST", "/api/v1/conversations/group"));
        assertThat(mutationLimited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);

        assertThat(preHandle("POST", "/api/v1/conversations/room/members")).isTrue();
        ApiException membershipLimited = catchThrowableOfType(ApiException.class,
                () -> preHandle("DELETE", "/api/v1/conversations/room/members/other"));
        assertThat(membershipLimited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);

        ApiException streakLimited = catchThrowableOfType(ApiException.class,
                () -> preHandle("POST", "/api/v1/streaks/check-in"));
        assertThat(streakLimited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(streakLimited.getDetails()).containsEntry("retryAfterSeconds", 8L);
    }

    @Test
    public void directConversationCreationUsesTenPerMinuteConversationMutationBucket() {
        RateLimitService realRateLimitService = new RateLimitService();
        MessageRateLimitInterceptor target = new MessageRateLimitInterceptor(
                realRateLimitService, 30, 10, 30, 60, 60, 60, 30, 120, 10, 10, 30, 10);
        authenticate();
        String directPath = "/api/v1/conversations/direct";

        // First open and idempotent re-open of an existing chat both pass within budget.
        for (int request = 0; request < 10; request++) {
            assertThat(preHandle(target, "POST", directPath)).isTrue();
        }
        ApiException error = catchThrowableOfType(ApiException.class,
                () -> preHandle(target, "POST", directPath));

        assertThat(error.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(error.getHttpStatus()).isEqualTo(429);
        assertThat(error.getDetails()).containsKey("retryAfterSeconds");
        ResponseEntity<ErrorResponse> rendered = new GlobalExceptionHandler().handleApi(error);
        assertThat(rendered.getStatusCode().value()).isEqualTo(429);
        assertThat(rendered.getBody().error().code()).isEqualTo("RATE_LIMITED");
        assertThat(rendered.getHeaders().getFirst(HttpHeaders.RETRY_AFTER))
                .isEqualTo(String.valueOf(error.getDetails().get("retryAfterSeconds")));

        // Group creation shares the same conversation-mutation budget.
        ApiException groupLimited = catchThrowableOfType(ApiException.class,
                () -> preHandle(target, "POST", "/api/v1/conversations/group"));
        assertThat(groupLimited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);

        // Other methods stay unlimited and a second caller has an independent bucket.
        assertThat(preHandle(target, "GET", directPath)).isTrue();
        authenticate(UUID.randomUUID());
        assertThat(preHandle(target, "POST", directPath)).isTrue();
    }

    @Test
    public void joinRequestReviewAndE2eeToggleUseConversationBuckets() {
        authenticate();
        RateLimitService.Consumption allowed = new RateLimitService.Consumption(true, 0);
        when(rateLimitService.tryConsume(
                "conversation-membership|user:" + userId, 30, Duration.ofMinutes(1)))
                .thenReturn(allowed, new RateLimitService.Consumption(false, 7));
        when(rateLimitService.tryConsume(
                "conversation-mutation|user:" + userId, 10, Duration.ofMinutes(1)))
                .thenReturn(allowed, new RateLimitService.Consumption(false, 6));

        String approvePath = "/api/v1/conversations/room/join-requests/"
                + UUID.randomUUID() + "/approve";
        String rejectPath = "/api/v1/conversations/room/join-requests/"
                + UUID.randomUUID() + "/reject";
        assertThat(preHandle("POST", approvePath)).isTrue();
        ApiException membershipLimited = catchThrowableOfType(ApiException.class,
                () -> preHandle("POST", rejectPath));
        assertThat(membershipLimited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(membershipLimited.getDetails()).containsEntry("retryAfterSeconds", 7L);

        assertThat(preHandle("PUT", "/api/v1/conversations/room/e2ee")).isTrue();
        ApiException mutationLimited = catchThrowableOfType(ApiException.class,
                () -> preHandle("PUT", "/api/v1/conversations/room/e2ee"));
        assertThat(mutationLimited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(mutationLimited.getDetails()).containsEntry("retryAfterSeconds", 6L);

        verify(rateLimitService, org.mockito.Mockito.times(2)).tryConsume(
                "conversation-membership|user:" + userId, 30, Duration.ofMinutes(1));
        verify(rateLimitService, org.mockito.Mockito.times(2)).tryConsume(
                "conversation-mutation|user:" + userId, 10, Duration.ofMinutes(1));
    }

    @Test
    public void aiOptOutWritesUseDedicatedBucketButReadsStayUnlimited() {
        authenticate();
        RateLimitService.Consumption allowed = new RateLimitService.Consumption(true, 0);
        when(rateLimitService.tryConsume(
                "conversation-ai-opt-out|user:" + userId, 10, Duration.ofMinutes(1)))
                .thenReturn(allowed, allowed, new RateLimitService.Consumption(false, 5));

        assertThat(preHandle("PUT", "/api/v1/conversations/room/ai-opt-out")).isTrue();
        assertThat(preHandle("DELETE", "/api/v1/conversations/room/ai-opt-out")).isTrue();
        ApiException limited = catchThrowableOfType(ApiException.class,
                () -> preHandle("PUT", "/api/v1/conversations/room/ai-opt-out"));
        assertThat(limited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(limited.getDetails()).containsEntry("retryAfterSeconds", 5L);

        assertThat(preHandle("GET", "/api/v1/conversations/room/ai-opt-out")).isTrue();
        verify(rateLimitService, org.mockito.Mockito.times(3)).tryConsume(
                "conversation-ai-opt-out|user:" + userId, 10, Duration.ofMinutes(1));
    }

    @Test
    public void notesMutationsAndAttachmentUploadsUseDedicatedUserBuckets() {
        authenticate();
        when(rateLimitService.tryConsume("notes-write|user:" + userId, 30, Duration.ofMinutes(1)))
                .thenReturn(new RateLimitService.Consumption(true, 0))
                .thenReturn(new RateLimitService.Consumption(true, 0))
                .thenReturn(new RateLimitService.Consumption(true, 0))
                .thenReturn(new RateLimitService.Consumption(false, 9));
        when(rateLimitService.tryConsume("attachment-upload|user:" + userId, 30, Duration.ofMinutes(1)))
                .thenReturn(new RateLimitService.Consumption(true, 0))
                .thenReturn(new RateLimitService.Consumption(false, 12));

        assertThat(preHandle("PUT", "/api/v1/notes/me")).isTrue();
        assertThat(preHandle("DELETE", "/api/v1/notes/" + UUID.randomUUID())).isTrue();
        assertThat(preHandle("PUT", "/api/v1/notes/close-friends/" + UUID.randomUUID())).isTrue();
        ApiException notesLimited = catchThrowableOfType(ApiException.class,
                () -> preHandle("DELETE", "/api/social/v1/notes/close-friends/" + UUID.randomUUID()));
        assertThat(notesLimited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(notesLimited.getHttpStatus()).isEqualTo(429);

        assertThat(preHandle("POST", "/api/v1/attachments")).isTrue();
        ApiException uploadLimited = catchThrowableOfType(ApiException.class,
                () -> preHandle("POST", "/api/v1/attachments"));
        assertThat(uploadLimited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(uploadLimited.getHttpStatus()).isEqualTo(429);
    }

    @Test
    public void starsAndNotesImageDeleteUseDedicatedUserBuckets() {
        authenticate();
        when(rateLimitService.tryConsume("message-star|user:" + userId, 60, Duration.ofMinutes(1)))
                .thenReturn(new RateLimitService.Consumption(true, 0))
                .thenReturn(new RateLimitService.Consumption(true, 0))
                .thenReturn(new RateLimitService.Consumption(false, 4));
        when(rateLimitService.tryConsume("notes-write|user:" + userId, 30, Duration.ofMinutes(1)))
                .thenReturn(new RateLimitService.Consumption(true, 0));

        String messageId = UUID.randomUUID().toString();
        assertThat(preHandle("PUT", "/api/v1/messages/" + messageId + "/star")).isTrue();
        assertThat(preHandle("DELETE", "/api/v1/messages/" + messageId + "/star")).isTrue();
        ApiException starLimited = catchThrowableOfType(ApiException.class,
                () -> preHandle("PUT", "/api/v1/messages/" + messageId + "/star"));
        assertThat(starLimited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        verify(rateLimitService, org.mockito.Mockito.times(3))
                .tryConsume("message-star|user:" + userId, 60, Duration.ofMinutes(1));

        assertThat(preHandle("DELETE", "/api/v1/notes/me/image")).isTrue();
        assertThat(preHandle("DELETE", "/api/v1/notes/me/image")).isTrue();
        verify(rateLimitService, org.mockito.Mockito.times(2))
                .tryConsume("notes-write|user:" + userId, 30, Duration.ofMinutes(1));
    }

    @Test
    public void presignCopyNoteImageLinkPreviewAndFirebaseBridgeAreRateLimited() {
        authenticate();
        when(rateLimitService.tryConsume("attachment-upload|user:" + userId, 30, Duration.ofMinutes(1)))
                .thenReturn(new RateLimitService.Consumption(true, 0));
        when(rateLimitService.tryConsume("notes-write|user:" + userId, 30, Duration.ofMinutes(1)))
                .thenReturn(new RateLimitService.Consumption(true, 0));
        when(rateLimitService.tryConsume("link-preview|user:" + userId, 30, Duration.ofMinutes(1)))
                .thenReturn(new RateLimitService.Consumption(false, 9));
        when(rateLimitService.tryConsume("firebase-realtime|user:" + userId, 60, Duration.ofMinutes(1)))
                .thenReturn(new RateLimitService.Consumption(true, 0));

        assertThat(preHandle("POST", "/api/v1/attachments/presign")).isTrue();
        assertThat(preHandle("POST", "/api/v1/attachments/" + UUID.randomUUID() + "/copy")).isTrue();
        assertThat(preHandle("POST", "/api/v1/attachments/" + UUID.randomUUID() + "/finalize")).isTrue();
        assertThat(preHandle("POST", "/api/v1/feed/media/presign")).isTrue();
        assertThat(preHandle("POST", "/api/social/v1/media/presign")).isTrue();
        assertThat(preHandle("POST", "/api/v1/notes/me/image")).isTrue();
        assertThat(preHandle("POST", "/api/social/v1/notes/me/image")).isTrue();
        assertThat(preHandle("POST", "/api/v1/realtime/firebase-token")).isTrue();
        assertThat(preHandle("POST", "/api/v1/realtime/firebase-lease")).isTrue();

        ApiException previewLimited = catchThrowableOfType(ApiException.class,
                () -> preHandle("POST", "/api/v1/links/preview"));
        assertThat(previewLimited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(previewLimited.getHttpStatus()).isEqualTo(429);
    }

    @Test
    public void groupCallSignalingAndDiscoveryRoutesAreNotChargedByTheMessageInterceptor() {
        authenticate();
        String room = "/api/v1/conversations/" + UUID.randomUUID();

        assertThat(preHandle("GET", room + "/group-call/active")).isTrue();
        assertThat(preHandle("POST", room + "/group-call/join")).isTrue();
        assertThat(preHandle("POST", room + "/group-call/poll")).isTrue();
        assertThat(preHandle("POST", room + "/group-call/signal")).isTrue();
        assertThat(preHandle("POST", room + "/group-call/leave")).isTrue();
        org.mockito.Mockito.verifyNoInteractions(rateLimitService);
    }

    private void authenticate() {
        authenticate(userId);
    }

    private void authenticate(UUID authenticatedUserId) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        new JwtPrincipal(authenticatedUserId), "", java.util.List.of()));
    }

    private boolean preHandle(String method, String path) {
        return preHandle(interceptor, method, path);
    }

    private boolean preHandle(MessageRateLimitInterceptor target, String method, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setRequestURI(path);
        return target.preHandle(request, new MockHttpServletResponse(), new Object());
    }
}
