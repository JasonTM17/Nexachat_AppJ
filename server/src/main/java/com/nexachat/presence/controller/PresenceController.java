package com.nexachat.presence.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.UUID;
import com.nexachat.presence.support.PresenceSessionState;
/**
 * Active-conversation focus reporting for push admission: the Android client
 * POSTs the conversation it is viewing (refreshing while the chat stays
 * open) and clears it when leaving, so {@code NEW_MESSAGE} pushes are
 * suppressed only for genuine same-conversation focus and never for a
 * backgrounded or half-open device.
 */
@RestController
@RequestMapping("/api/v1")
public class PresenceController {

    private final PresenceSessionState sessionState;

    public PresenceController(PresenceSessionState sessionState) {
        this.sessionState = sessionState;
    }

    @PostMapping("/presence/active-conversation")
    public ResponseEntity<Void> reportActiveConversation(
            @AuthenticationPrincipal JwtPrincipal principal,
            @RequestBody(required = false)
            com.nexachat.presence.dto.ActiveConversationRequest request) {
        UUID userId = requireUserId(principal);
        if (request == null || request.conversationId() == null) {
            sessionState.clearActiveConversation(userId);
        } else {
            sessionState.markActiveConversation(userId, request.conversationId());
        }
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/presence/active-conversation")
    public ResponseEntity<Void> clearActiveConversation(
            @AuthenticationPrincipal JwtPrincipal principal) {
        UUID userId = requireUserId(principal);
        sessionState.clearActiveConversation(userId);
        return ResponseEntity.noContent().build();
    }

    private static UUID requireUserId(JwtPrincipal principal) {
        if (principal == null || principal.userId() == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return principal.userId();
    }
}
