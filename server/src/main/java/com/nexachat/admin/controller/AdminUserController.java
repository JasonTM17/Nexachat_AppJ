package com.nexachat.admin.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.user.entity.User;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.AdminBulkUserService;
import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.admin.service.AdminUserService;
import com.nexachat.admin.support.AdminGuard;
import com.nexachat.admin.support.AdminText;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
/**
 * Account administration REST surface ({@code /api/v1/admin/users**}).
 * Role gate ({@code ADMIN|MODERATOR}) is applied by the security filter chain;
 * per-action splits are enforced inside {@link AdminUserService}.
 */
@RestController
@Validated
@RequestMapping("/api/v1/admin/users")
public class AdminUserController {

    private final AdminUserService service;
    private final AdminBulkUserService bulkService;
    private final AdminStepUpService stepUpService;
    private final ClientIpResolver clientIpResolver;

    public AdminUserController(AdminUserService service, AdminBulkUserService bulkService,
                               AdminStepUpService stepUpService,
                               ClientIpResolver clientIpResolver) {
        this.service = service;
        this.bulkService = bulkService;
        this.stepUpService = stepUpService;
        this.clientIpResolver = clientIpResolver;
    }

    public record ReasonRequest(@Size(max = 500) String reason) {
    }

    public record BulkRequest(@NotBlank @Size(max = 32) String action,
                              @NotNull @Size(min = 1, max = 50) List<@NotNull UUID> userIds,
                              @Size(max = 500) String reason,
                              @Size(max = 16) String category,
                              @Size(max = 500) String message) {
    }

    public record RoleRequest(@NotBlank String role, @NotBlank @Size(max = 500) String reason) {
    }

    public record WarnRequest(@NotBlank @Size(max = 500) String reason, UUID alertId,
                              @Size(max = 16) String category,
                              @Size(max = 500) String message) {
    }

    @GetMapping
    public AdminAuditService.Page<AdminUserService.UserSummary> list(
            @RequestParam(required = false) @Size(max = 254) String search,
            @RequestParam(required = false) @Size(max = 20) String status,
            @RequestParam(required = false) @Size(max = 20) String role,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant createdFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant createdTo,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        AdminGuard.requireStaff();
        return service.list(search, status, role, createdFrom, createdTo, page, size);
    }

    /** Literal route wins over {@code /{userId}} — scheduled-deletion view. */
    @GetMapping("/deleted")
    public List<AdminUserService.UserSummary> deleted(@RequestParam(defaultValue = "50") int limit) {
        AdminGuard.requireStaff();
        return service.deletedAccounts(limit);
    }

    @GetMapping("/{userId}")
    public AdminUserService.UserDetail detail(@PathVariable UUID userId) {
        AdminGuard.requireStaff();
        return service.detail(userId);
    }

    /** Moderation notices sent to this account, with delivery/read state. */
    @GetMapping("/{userId}/notices")
    public ResponseEntity<AdminAuditService.Page<AdminUserService.Notice>> notices(
            @PathVariable UUID userId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(required = false) String lang) {
        AdminGuard.requireStaff();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.notices(userId, page, size, lang));
    }

    /** Bulk moderation (1..50 unique targets, per-target result + audit rows). */
    @PostMapping("/bulk")
    public AdminBulkUserService.BulkResult bulk(@Valid @RequestBody BulkRequest body,
                                                HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        AdminText.rejectNul(body.action(), "action");
        AdminText.rejectNul(body.reason(), "reason");
        AdminText.rejectNul(body.category(), "category");
        AdminText.rejectNul(body.message(), "message");
        AdminBulkUserService.BulkAction parsedAction = AdminBulkUserService.parseAction(body.action());
        AdminBulkUserService.validateTargets(body.userIds());
        AdminBulkUserService.validateReason(parsedAction, body.reason());
        // Bulk suspension that reaches any staff account requires the same
        // fresh re-authentication as single-target staff suspension.
        if (AdminGuard.role() == User.Role.ADMIN
                && parsedAction == AdminBulkUserService.BulkAction.SUSPEND
                && bulkService.requiresSuspendStepUp(body.userIds(), actor.userId())) {
            stepUpService.require(request, actor, AdminStepUpService.PURPOSE_USER_SUSPEND);
        }
        return bulkService.bulk(body.action(), body.userIds(), body.reason(),
                body.category(), body.message(),
                actor.userId(), AdminGuard.role(), clientIp(request));
    }

    @PostMapping("/{userId}/suspend")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void suspend(@PathVariable UUID userId,
                        @Valid @RequestBody ReasonRequest body,
                        HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        AdminText.rejectNul(body.reason(), "reason");
        // Match AdminUserService.requireReason so a blank/over-long reason is a
        // 400 before the single-use step-up token is redeemed.
        if (body.reason() == null || body.reason().isBlank()
                || body.reason().trim().length() > 500) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason between 1 and 500 characters is required");
        }
        // Suspending any staff account is a dangerous action requiring fresh
        // step-up from the ADMIN actor; plain-account suspensions keep their
        // existing moderation flow. Self-suspension falls through to the
        // service's explicit self-guard (403). requireIfTargetIsStaff skips
        // missing/deleted targets, so those reach the service's 404 without
        // spending the token.
        if (AdminGuard.role() == User.Role.ADMIN && !actor.userId().equals(userId)) {
            stepUpService.requireIfTargetIsStaff(request, actor, userId,
                    AdminStepUpService.PURPOSE_USER_SUSPEND);
        }
        service.suspend(userId, body.reason(), actor.userId(), AdminGuard.role(), clientIp(request));
    }

    @PostMapping("/{userId}/unsuspend")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unsuspend(@PathVariable UUID userId,
                          @Valid @RequestBody(required = false) ReasonRequest body,
                          HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        service.unsuspend(userId, body == null ? null : body.reason(),
                actor.userId(), AdminGuard.role(), clientIp(request));
    }

    @PostMapping("/{userId}/revoke-sessions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeSessions(@PathVariable UUID userId,
                               @Valid @RequestBody(required = false) ReasonRequest body,
                               HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        service.revokeSessions(userId, body == null ? null : body.reason(),
                actor.userId(), AdminGuard.role(), clientIp(request));
    }

    @PatchMapping("/{userId}/role")
    public AdminUserService.UserDetail changeRole(@PathVariable UUID userId,
                                                @Valid @RequestBody RoleRequest body,
                                                HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        AdminText.rejectNul(body.role(), "role");
        AdminText.rejectNul(body.reason(), "reason");
        if (body.reason() == null || body.reason().isBlank() || body.reason().trim().length() > 500) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason between 1 and 500 characters is required");
        }
        User.Role targetRole = parseRole(body.role());
        // Only an ADMIN can change roles; require step-up before the mutation.
        // Non-admin callers fall through to the service's NOT_ADMIN denial and
        // self-changes fall through to its self-guard. A missing/deleted target
        // (404) or last-admin demotion (409) is pre-validated before the
        // single-use step-up token is redeemed; changeRole re-checks under lock.
        if (AdminGuard.role() == User.Role.ADMIN && !actor.userId().equals(userId)) {
            service.precheckRoleChange(userId, targetRole, body.reason(),
                    actor.userId(), AdminGuard.role(), clientIp(request));
            stepUpService.require(request, actor, AdminStepUpService.PURPOSE_ROLE_CHANGE);
        }
        service.changeRole(userId, targetRole, body.reason(),
                actor.userId(), AdminGuard.role(), clientIp(request));
        return service.detail(userId);
    }

    @PostMapping("/{userId}/actions")
    public AdminUserService.NoticeResult warnUser(@PathVariable UUID userId,
                                                  @Valid @RequestBody WarnRequest body,
                                                  HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        return service.warnUser(userId, body.alertId(), body.reason(),
                body.category(), body.message(),
                actor.userId(), AdminGuard.role(), clientIp(request));
    }

    private static User.Role parseRole(String raw) {
        try {
            return User.Role.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw com.nexachat.common.error.ApiException.of(
                    com.nexachat.common.error.ApiErrorCode.VALIDATION_FAILED, "Unknown role");
        }
    }

    private String clientIp(HttpServletRequest request) {
        return clientIpResolver.rateLimitClientIp(request);
    }
}
