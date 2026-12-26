package com.nexachat.notification.webpush;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/web-push/subscriptions")
public class WebPushController {

    public record SubscribeRequest(String endpoint, String p256dh, String auth) {
    }

    private final WebPushService webPushService;

    public WebPushController(WebPushService webPushService) {
        this.webPushService = webPushService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void subscribe(
            @AuthenticationPrincipal JwtPrincipal principal,
            @RequestBody(required = false) SubscribeRequest request,
            @RequestHeader(value = "User-Agent", required = false) String userAgent
    ) {
        UUID userId = requireUserId(principal);
        if (request == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Subscription body is required");
        }
        webPushService.upsertSubscription(userId, request.endpoint(), request.p256dh(), request.auth(), userAgent);
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unsubscribe(
            @AuthenticationPrincipal JwtPrincipal principal,
            @RequestParam(name = "endpoint", required = false) String endpoint
    ) {
        UUID userId = requireUserId(principal);
        if (endpoint == null || endpoint.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "endpoint is required");
        }
        webPushService.deleteSubscription(userId, endpoint);
    }

    private static UUID requireUserId(JwtPrincipal principal) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return principal.userId();
    }
}
