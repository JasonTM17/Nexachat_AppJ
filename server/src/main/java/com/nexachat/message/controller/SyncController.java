package com.nexachat.message.controller;

import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.message.dto.SyncRequest;
import com.nexachat.message.dto.SyncResponse;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.Nullable;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import com.nexachat.message.service.MessageService;
@RestController
@Validated
@RequestMapping("/api/v1")
public class SyncController {

    public static final long SYNC_PER_MINUTE = 30L;

    private final MessageService messageService;
    @Nullable
    private final RateLimitService rateLimitService;

    public SyncController(MessageService messageService) {
        this(messageService, null);
    }

    @Autowired
    public SyncController(MessageService messageService,
                          @Autowired(required = false) @Nullable RateLimitService rateLimitService) {
        this.messageService = messageService;
        this.rateLimitService = rateLimitService;
    }

    @PostMapping({"/sync", "/chat/sync"})
    public ResponseEntity<SyncResponse> syncDelta(
            @AuthenticationPrincipal JwtPrincipal principal,
            @Valid @RequestBody SyncRequest request) {
        UUID userId = requireUserId(principal);
        if (rateLimitService != null) {
            RateLimitService.Consumption consumption = rateLimitService.tryConsume(
                    "sync:delta:" + userId, SYNC_PER_MINUTE, Duration.ofMinutes(1));
            if (!consumption.allowed()) {
                throw ApiException.of(ApiErrorCode.RATE_LIMITED,
                        "Too many sync requests",
                        Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
            }
        }
        SyncResponse response = messageService.syncDelta(userId, request);
        return ResponseEntity.ok(response);
    }

    private static UUID requireUserId(JwtPrincipal principal) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return principal.userId();
    }
}
