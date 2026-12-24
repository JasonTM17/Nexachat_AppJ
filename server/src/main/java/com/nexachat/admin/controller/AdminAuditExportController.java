package com.nexachat.admin.controller;

import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import com.nexachat.admin.service.AdminAuditExportService;
import com.nexachat.admin.support.AdminGuard;
/** ADMIN-only asynchronous audit export requests, status polling and download. */
@RestController
@RequestMapping("/api/v1/admin/audit/exports")
public class AdminAuditExportController {

    private static final MediaType CSV_UTF8 = MediaType.parseMediaType("text/csv; charset=utf-8");

    private final AdminAuditExportService service;
    private final ClientIpResolver clientIpResolver;

    public AdminAuditExportController(AdminAuditExportService service,
                                      ClientIpResolver clientIpResolver) {
        this.service = service;
        this.clientIpResolver = clientIpResolver;
    }

    @PostMapping
    public ResponseEntity<AdminAuditExportService.ExportJobSummary> create(
            @RequestBody(required = false) AdminAuditExportService.ExportRequest body,
            HttpServletRequest request) {
        UUID actor = AdminGuard.requireAdmin().userId();
        AdminAuditExportService.ExportJobSummary job = service.create(body, actor,
                clientIpResolver.rateLimitClientIp(request));
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/admin/audit/exports/" + job.id()))
                .cacheControl(CacheControl.noStore())
                .body(job);
    }

    @GetMapping
    public ResponseEntity<List<AdminAuditExportService.ExportJobSummary>> list(
            @RequestParam(defaultValue = "50") int limit) {
        UUID actor = AdminGuard.requireAdmin().userId();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.listOwn(actor, limit));
    }

    @GetMapping("/{exportId}")
    public ResponseEntity<AdminAuditExportService.ExportJobSummary> status(
            @PathVariable UUID exportId) {
        UUID actor = AdminGuard.requireAdmin().userId();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.getOwn(actor, exportId));
    }

    @GetMapping("/{exportId}/download")
    public ResponseEntity<byte[]> download(@PathVariable UUID exportId,
                                           HttpServletRequest request) {
        UUID actor = AdminGuard.requireAdmin().userId();
        AdminAuditExportService.ExportDownload download = service.download(actor, exportId,
                clientIpResolver.rateLimitClientIp(request));
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(CSV_UTF8);
        headers.setCacheControl(CacheControl.noStore());
        headers.set(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"" + download.filename() + "\"");
        return new ResponseEntity<>(download.content(), headers, HttpStatus.OK);
    }
}
