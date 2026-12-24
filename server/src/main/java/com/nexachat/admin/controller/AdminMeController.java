package com.nexachat.admin.controller;

import com.nexachat.admin.dto.AdminMeResponse;
import com.nexachat.common.dto.JwtPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.nexachat.admin.service.AdminMeService;
import com.nexachat.admin.support.AdminGuard;
/**
 * The admin-web session bootstrap: who the caller is, with the effective
 * server-side role. Login there calls the shared auth endpoint and then this
 * to verify the caller actually has staff privileges.
 */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminMeController {

    private final AdminMeService adminMeService;

    public AdminMeController(AdminMeService adminMeService) {
        this.adminMeService = adminMeService;
    }

    @GetMapping("/me")
    public AdminMeResponse me() {
        JwtPrincipal principal = AdminGuard.requireStaff();
        return adminMeService.resolveCurrentStaff(principal, AdminGuard.role().name());
    }
}
