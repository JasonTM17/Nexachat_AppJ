package com.nexachat.admin.controller;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.time.Instant;
import com.nexachat.admin.repository.SafetySignalRepository;
import com.nexachat.admin.support.AdminGuard;
/**
 * ADMIN-only paged read over reference-only message safety signals
 * ({@code /api/v1/admin/safety-signals}). The opaque reference, category and
 * seven-day visibility window are the only fields exposed; message content,
 * sender and message identifiers never cross this API. Responses are
 * {@code no-store}.
 */
@RestController
@RequestMapping("/api/v1/admin/safety-signals")
public class SafetySignalController {

    private final SafetySignalRepository signals;

    public SafetySignalController(SafetySignalRepository signals) {
        this.signals = signals;
    }

    @GetMapping
    public ResponseEntity<SafetySignalRepository.SignalPage> page(
            @RequestParam(required = false) String category,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        AdminGuard.requireAdmin();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(signals.page(category, from, to, page, size));
    }
}
