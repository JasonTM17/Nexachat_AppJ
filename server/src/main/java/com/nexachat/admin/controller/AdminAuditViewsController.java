package com.nexachat.admin.controller;

import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;
import java.util.UUID;
import com.nexachat.admin.service.AdminAuditSavedViewService;
import com.nexachat.admin.support.AdminGuard;
/** Per-staff saved audit filter views. */
@RestController
@RequestMapping("/api/v1/admin/audit/views")
public class AdminAuditViewsController {

    private final AdminAuditSavedViewService service;
    private final ClientIpResolver clientIpResolver;

    public AdminAuditViewsController(AdminAuditSavedViewService service,
                                     ClientIpResolver clientIpResolver) {
        this.service = service;
        this.clientIpResolver = clientIpResolver;
    }

    @GetMapping
    public ResponseEntity<List<AdminAuditSavedViewService.SavedView>> list() {
        UUID actor = AdminGuard.requireStaff().userId();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.list(actor));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ResponseEntity<AdminAuditSavedViewService.SavedView> create(
            @RequestBody(required = false) AdminAuditSavedViewService.SaveViewRequest body,
            HttpServletRequest request) {
        UUID actor = AdminGuard.requireStaff().userId();
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(service.create(actor, body, clientIpResolver.rateLimitClientIp(request)));
    }

    @PutMapping("/{viewId}")
    public ResponseEntity<AdminAuditSavedViewService.SavedView> update(
            @PathVariable UUID viewId,
            @RequestBody(required = false) AdminAuditSavedViewService.SaveViewRequest body,
            HttpServletRequest request) {
        UUID actor = AdminGuard.requireStaff().userId();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.update(actor, viewId, body,
                        clientIpResolver.rateLimitClientIp(request)));
    }

    @DeleteMapping("/{viewId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID viewId, HttpServletRequest request) {
        UUID actor = AdminGuard.requireStaff().userId();
        service.delete(actor, viewId, clientIpResolver.rateLimitClientIp(request));
    }
}
