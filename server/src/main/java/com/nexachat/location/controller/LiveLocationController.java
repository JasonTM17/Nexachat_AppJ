package com.nexachat.location.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.nexachat.location.dto.LiveLocationPayload;
import com.nexachat.location.service.LiveLocationService;
/**
 * REST entry points for live-location (used by Android and web senders; delivery
 * to peers is over STOMP by the service's topic broadcast). Thin: auth + delegate.
 */
@RestController
@RequestMapping("/api/v1/conversations/{conversationId}/location-live")
public class LiveLocationController {

    private final LiveLocationService service;

    public LiveLocationController(LiveLocationService service) {
        this.service = service;
    }

    public record StartRequest(long durationSeconds, double lat, double lon) {
    }

    public record UpdateRequest(@NotNull UUID sessionId, double lat, double lon) {
    }

    public record StopRequest(@NotNull UUID sessionId) {
    }

    @PostMapping("/start")
    public LiveLocationPayload start(@AuthenticationPrincipal JwtPrincipal principal,
                                     @PathVariable UUID conversationId,
                                     @RequestBody StartRequest request) {
        return service.start(requireUserId(principal), conversationId,
                request.durationSeconds(), request.lat(), request.lon());
    }

    @PostMapping("/update")
    public LiveLocationPayload update(@AuthenticationPrincipal JwtPrincipal principal,
                                      @PathVariable UUID conversationId,
                                      @Valid @RequestBody UpdateRequest request) {
        return service.update(requireUserId(principal), conversationId, request.sessionId(), request.lat(), request.lon());
    }

    @PostMapping("/stop")
    public Map<String, Object> stop(@AuthenticationPrincipal JwtPrincipal principal,
                                    @PathVariable UUID conversationId,
                                    @Valid @RequestBody StopRequest request) {
        service.stop(requireUserId(principal), conversationId, request.sessionId());
        return Map.of("stopped", true);
    }

    private static UUID requireUserId(JwtPrincipal principal) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return principal.userId();
    }
}
