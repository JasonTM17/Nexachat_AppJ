package com.nexachat.admin.controller;

import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;
import java.util.UUID;
import com.nexachat.admin.service.AdminAuditGovernanceService;
import com.nexachat.admin.support.AdminGuard;
/**
 * Audit governance endpoints: retention/archive policy, immutable archive
 * snapshots and hash-chain verification ({@code /api/v1/admin/audit/**}).
 */
@RestController
@RequestMapping("/api/v1/admin/audit")
public class AdminAuditGovernanceController {

    private final AdminAuditGovernanceService service;
    private final ClientIpResolver clientIpResolver;

    public AdminAuditGovernanceController(AdminAuditGovernanceService service,
                                          ClientIpResolver clientIpResolver) {
        this.service = service;
        this.clientIpResolver = clientIpResolver;
    }

    @GetMapping("/governance")
    public ResponseEntity<AdminAuditGovernanceService.GovernancePolicy> getPolicy() {
        UUID actor = AdminGuard.requireStaff().userId();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.getPolicy(actor));
    }

    @PutMapping("/governance")
    public ResponseEntity<AdminAuditGovernanceService.GovernancePolicy> updatePolicy(
            @RequestBody(required = false) AdminAuditGovernanceService.UpdatePolicyRequest body,
            HttpServletRequest request) {
        UUID actor = AdminGuard.requireAdmin().userId();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.updatePolicy(actor, body,
                        clientIpResolver.rateLimitClientIp(request)));
    }

    @PostMapping("/archive/preview")
    public ResponseEntity<AdminAuditGovernanceService.ArchivePreview> previewArchive(
            @RequestBody(required = false) AdminAuditGovernanceService.ArchivePreviewRequest body,
            HttpServletRequest request) {
        UUID actor = AdminGuard.requireAdmin().userId();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.previewArchive(actor, body,
                        clientIpResolver.rateLimitClientIp(request)));
    }

    @PostMapping("/archive")
    public ResponseEntity<AdminAuditGovernanceService.ArchiveRunResult> runArchive(
            @RequestBody(required = false) AdminAuditGovernanceService.ArchiveRunRequest body,
            HttpServletRequest request) {
        UUID actor = AdminGuard.requireAdmin().userId();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.runArchive(actor, body,
                        clientIpResolver.rateLimitClientIp(request)));
    }

    @GetMapping("/archive/batches")
    public ResponseEntity<List<AdminAuditGovernanceService.ArchiveBatchSummary>> listBatches(
            @RequestParam(defaultValue = "25") int limit) {
        UUID actor = AdminGuard.requireStaff().userId();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.listArchiveBatches(actor, limit));
    }

    @GetMapping("/chain/verify")
    public ResponseEntity<AdminAuditGovernanceService.ChainVerifyResult> verifyChain(
            @RequestParam(required = false) Long fromId,
            @RequestParam(required = false) Long toId,
            @RequestParam(required = false) String purpose,
            HttpServletRequest request) {
        UUID actor = AdminGuard.requireAdmin().userId();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.verifyChain(actor, fromId, toId, purpose,
                        clientIpResolver.rateLimitClientIp(request)));
    }
}
