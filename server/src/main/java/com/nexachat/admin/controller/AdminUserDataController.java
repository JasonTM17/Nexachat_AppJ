package com.nexachat.admin.controller;

import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.util.UUID;
import com.nexachat.admin.service.AdminUserDataService;
import com.nexachat.admin.support.AdminGuard;
/**
 * ADMIN-only data-subject export and account-deletion verification endpoints
 * under {@code /api/v1/admin/users/{userId}/**}. Responses are {@code no-store}.
 */
@RestController
@RequestMapping("/api/v1/admin/users/{userId}")
public class AdminUserDataController {

    private final AdminUserDataService service;
    private final ClientIpResolver clientIpResolver;

    public AdminUserDataController(AdminUserDataService service,
                                   ClientIpResolver clientIpResolver) {
        this.service = service;
        this.clientIpResolver = clientIpResolver;
    }

    @PostMapping("/data-export")
    public ResponseEntity<AdminUserDataService.DataExportBundle> dataExport(
            @PathVariable UUID userId,
            @RequestBody(required = false) AdminUserDataService.DataExportRequest body,
            HttpServletRequest request) {
        UUID actor = AdminGuard.requireAdmin().userId();
        AdminUserDataService.DataExportBundle bundle = service.dataExport(actor, userId, body,
                clientIpResolver.rateLimitClientIp(request));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(bundle);
    }

    @GetMapping("/deletion-status")
    public ResponseEntity<AdminUserDataService.DeletionStatus> deletionStatus(
            @PathVariable UUID userId,
            @RequestParam(required = false) String purpose,
            HttpServletRequest request) {
        UUID actor = AdminGuard.requireAdmin().userId();
        AdminUserDataService.DeletionStatus status = service.deletionStatus(actor, userId,
                purpose, clientIpResolver.rateLimitClientIp(request));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(status);
    }
}
