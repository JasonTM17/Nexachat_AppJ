package com.nexachat.activity.controller;

import com.nexachat.activity.dto.ActivityModels.ActivityPage;
import com.nexachat.activity.dto.ActivityModels.MarkReadRequest;
import com.nexachat.activity.dto.ActivityModels.UnreadCount;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.util.UUID;
import com.nexachat.activity.service.ActivityService;
@RestController
@RequestMapping({"/api/v1/activity", "/api/social/v1/activity"})
public class ActivityController {

    private final ActivityService service;

    public ActivityController(ActivityService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<ActivityPage> list(
            @AuthenticationPrincipal JwtPrincipal principal,
            @RequestParam(name = "limit", required = false) Integer limit,
            @RequestParam(name = "cursor", required = false) String cursor) {
        return privateOk(service.list(requireUserId(principal), limit, cursor));
    }

    @GetMapping("/unread-count")
    public ResponseEntity<UnreadCount> unreadCount(
            @AuthenticationPrincipal JwtPrincipal principal) {
        return privateOk(service.unreadCount(requireUserId(principal)));
    }

    @PostMapping("/read")
    public ResponseEntity<UnreadCount> markRead(
            @AuthenticationPrincipal JwtPrincipal principal,
            @Valid @RequestBody(required = false) MarkReadRequest request) {
        return privateOk(service.markRead(
                requireUserId(principal),
                request == null ? null : request.ids()));
    }

    private static <T> ResponseEntity<T> privateOk(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    private static UUID requireUserId(JwtPrincipal principal) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return principal.userId();
    }
}
