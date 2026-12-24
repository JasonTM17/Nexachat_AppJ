package com.nexachat.admin.controller;

import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.util.UUID;
import com.nexachat.admin.service.AdminRetentionService;
import com.nexachat.admin.support.AdminGuard;
/** ADMIN-only read-only retention preview endpoint. */
@RestController
@RequestMapping("/api/v1/admin/retention")
public class AdminRetentionController {

    private final AdminRetentionService service;
    private final ClientIpResolver clientIpResolver;

    public AdminRetentionController(AdminRetentionService service,
                                    ClientIpResolver clientIpResolver) {
        this.service = service;
        this.clientIpResolver = clientIpResolver;
    }

    @GetMapping("/preview")
    public ResponseEntity<AdminRetentionService.RetentionPreview> preview(
            @RequestParam(required = false) String purpose,
            HttpServletRequest request) {
        UUID actor = AdminGuard.requireAdmin().userId();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.preview(actor, purpose, clientIpResolver.rateLimitClientIp(request)));
    }

    @GetMapping("/status")
    public ResponseEntity<AdminRetentionService.RetentionStatus> status(
            @RequestParam(required = false) String purpose,
            HttpServletRequest request) {
        UUID actor = AdminGuard.requireAdmin().userId();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.status(actor, purpose, clientIpResolver.rateLimitClientIp(request)));
    }
}
