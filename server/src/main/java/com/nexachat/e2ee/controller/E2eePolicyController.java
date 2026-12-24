package com.nexachat.e2ee.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.nexachat.e2ee.service.E2eeSettingsService;
/** Authenticated read-only E2EE rollout policy for client UI gating. */
@RestController
@Profile("!test")
@RequestMapping("/api/v1/e2ee")
public class E2eePolicyController {

    private final E2eeSettingsService settingsService;

    public E2eePolicyController(E2eeSettingsService settingsService) {
        this.settingsService = settingsService;
    }

    @GetMapping("/policy")
    public E2eeSettingsService.ClientPolicy policy(@AuthenticationPrincipal JwtPrincipal principal) {
        if (principal == null || principal.userId() == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return settingsService.clientPolicy();
    }
}
