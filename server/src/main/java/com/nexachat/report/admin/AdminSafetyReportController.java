package com.nexachat.report.admin;

import com.nexachat.admin.AdminAuditService;
import com.nexachat.admin.AdminGuard;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.config.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Staff triage queue for safety-domain abuse reports ({@code USER},
 * {@code MESSAGE}, {@code CONVERSATION}). The {@code ADMIN|MODERATOR} gate is
 * applied by the security filter chain; the response is {@code no-store}
 * because message reports may carry report evidence text.
 */
@RestController
@RequestMapping("/api/v1/admin/reports")
public class AdminSafetyReportController {

    private final AdminSafetyReportService service;
    private final ClientIpResolver clientIpResolver;

    public AdminSafetyReportController(AdminSafetyReportService service,
                                       ClientIpResolver clientIpResolver) {
        this.service = service;
        this.clientIpResolver = clientIpResolver;
    }

    public record ResolveRequest(@NotBlank String status, @Size(max = 500) String reason) {
    }

    @GetMapping
    public ResponseEntity<AdminAuditService.Page<AdminSafetyReportResponse>> reports(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String targetType,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        AdminGuard.requireStaff();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.reports(status, targetType, page, size));
    }

    @PostMapping("/{reportId}/resolve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resolve(@PathVariable UUID reportId, @Valid @RequestBody ResolveRequest body,
                        HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        service.resolve(actor.userId(), AdminGuard.role(), reportId, body.status(), body.reason(),
                clientIpResolver.rateLimitClientIp(request));
    }
}
