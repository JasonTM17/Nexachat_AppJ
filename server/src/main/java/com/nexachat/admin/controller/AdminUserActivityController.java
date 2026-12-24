package com.nexachat.admin.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.util.UUID;
import com.nexachat.admin.service.AdminUserActivityService;
/**
 * ADMIN-only user activity history endpoint
 * ({@code GET /api/v1/admin/users/{userId}/activity}).
 */
@RestController
@RequestMapping("/api/v1/admin/users/{userId}/activity")
public class AdminUserActivityController {

    private final AdminUserActivityService service;

    public AdminUserActivityController(AdminUserActivityService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<AdminUserActivityService.ActivityPage> activity(
            @PathVariable UUID userId,
            @RequestParam(required = false) String purpose,
            @RequestParam(required = false) String kind,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            HttpServletRequest request) {
        AdminUserActivityService.ActivityPage body =
                service.read(userId, purpose, kind, page, size, request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
