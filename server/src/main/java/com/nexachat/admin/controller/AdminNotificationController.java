package com.nexachat.admin.controller;

import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;
import java.util.UUID;
import com.nexachat.admin.service.AdminNotificationService;
import com.nexachat.admin.support.AdminGuard;
/** ADMIN-only notification test push and broadcast history. */
@RestController
@RequestMapping("/api/v1/admin/notifications")
public class AdminNotificationController {

    private final AdminNotificationService service;
    private final ClientIpResolver clientIpResolver;

    public AdminNotificationController(AdminNotificationService service,
                                       ClientIpResolver clientIpResolver) {
        this.service = service;
        this.clientIpResolver = clientIpResolver;
    }

    @PostMapping("/test-push")
    public ResponseEntity<AdminNotificationService.TestPushResult> testPush(
            @RequestBody(required = false) AdminNotificationService.TestPushRequest body,
            HttpServletRequest request) {
        UUID actor = AdminGuard.requireAdmin().userId();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.testPush(actor, body, clientIpResolver.rateLimitClientIp(request)));
    }

    @GetMapping("/history")
    public ResponseEntity<List<AdminNotificationService.BroadcastHistoryRow>> history(
            @RequestParam(required = false) UUID targetUserId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "50") int limit) {
        UUID actor = AdminGuard.requireAdmin().userId();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.history(actor, targetUserId, status, limit));
    }
}
