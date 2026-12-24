package com.nexachat.admin.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.GlobalExceptionHandler;
import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.List;
import java.util.UUID;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.admin.service.AdminOpsSettingsService;
import com.nexachat.admin.service.AdminOpsStatusService;
/** HTTP validation/role contract for the Admin Ops endpoints (standalone MockMvc). */
class AdminOpsControllerValidationTest {

    private final AdminOpsStatusService statusService = mock(AdminOpsStatusService.class);
    private final AdminOpsSettingsService settingsService = mock(AdminOpsSettingsService.class);
    private final ClientIpResolver clientIpResolver = mock(ClientIpResolver.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new AdminOpsController(statusService, settingsService, clientIpResolver))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void putAlertPipelineRequiresReasonAndRejectsModerator() throws Exception {
        signIn(User.Role.ADMIN);
        when(clientIpResolver.rateLimitClientIp(org.mockito.ArgumentMatchers.any()))
                .thenReturn("203.0.113.9");
        mockMvc.perform(put("/api/v1/admin/ops/alert-pipeline")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"enabled":false,"dryRun":false,"referenceOnly":true,
                                 "expectedRevision":0,"reason":" "}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        signIn(User.Role.MODERATOR);
        mockMvc.perform(put("/api/v1/admin/ops/alert-pipeline")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"enabled":false,"dryRun":false,"referenceOnly":true,
                                 "expectedRevision":0,"reason":"pause scanning"}
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
    }

    @Test
    void moderatorCanReadStatusButNotAlertPipelineSettings() throws Exception {
        signIn(User.Role.MODERATOR);
        when(statusService.status()).thenReturn(mock(AdminOpsStatusService.OpsStatus.class));

        mockMvc.perform(get("/api/v1/admin/ops/status"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"));
        mockMvc.perform(get("/api/v1/admin/ops/alert-pipeline"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
    }

    @Test
    void alertPipelineConflictMapsTo409() throws Exception {
        signIn(User.Role.ADMIN);
        when(clientIpResolver.rateLimitClientIp(org.mockito.ArgumentMatchers.any()))
                .thenReturn("203.0.113.9");
        when(settingsService.updateAlertPipeline(
                org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq(false),
                org.mockito.ArgumentMatchers.eq(false),
                org.mockito.ArgumentMatchers.eq(true),
                org.mockito.ArgumentMatchers.eq("stale"),
                org.mockito.ArgumentMatchers.any(UUID.class),
                org.mockito.ArgumentMatchers.eq(User.Role.ADMIN),
                org.mockito.ArgumentMatchers.eq("203.0.113.9")))
                .thenThrow(com.nexachat.common.error.ApiException.of(
                        com.nexachat.common.error.ApiErrorCode.ADMIN_OPS_SETTINGS_CONFLICT,
                        "Admin ops settings changed; reload and retry"));

        mockMvc.perform(put("/api/v1/admin/ops/alert-pipeline")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"enabled":false,"dryRun":false,"referenceOnly":true,
                                 "expectedRevision":1,"reason":"stale"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("ADMIN_OPS_SETTINGS_CONFLICT"));
    }

    @Test
    void deleteResetRequiresReasonAndAdminRole() throws Exception {
        signIn(User.Role.ADMIN);
        when(clientIpResolver.rateLimitClientIp(org.mockito.ArgumentMatchers.any()))
                .thenReturn("203.0.113.9");
        mockMvc.perform(delete("/api/v1/admin/ops/alert-pipeline")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedRevision":1,"reason":" "}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        signIn(User.Role.MODERATOR);
        mockMvc.perform(delete("/api/v1/admin/ops/release-expectation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedRevision":1,"reason":"restore defaults"}
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));

        UUID adminId = signIn(User.Role.ADMIN);
        when(clientIpResolver.rateLimitClientIp(org.mockito.ArgumentMatchers.any()))
                .thenReturn("203.0.113.9");
        AdminOpsSettingsService.AlertPipelineSettings defaults =
                new AdminOpsSettingsService.AlertPipelineSettings(
                        true, false, true, 0L, "defaults",
                        new AdminOpsSettingsService.AlertPipelineOverrides(null, null, null),
                        new AdminOpsSettingsService.AlertPipelineDefaults(true, false, true),
                        null, null);
        when(settingsService.resetAlertPipeline(org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("restore defaults"),
                org.mockito.ArgumentMatchers.eq(adminId),
                org.mockito.ArgumentMatchers.eq(User.Role.ADMIN),
                org.mockito.ArgumentMatchers.eq("203.0.113.9"))).thenReturn(defaults);
        mockMvc.perform(delete("/api/v1/admin/ops/alert-pipeline")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedRevision":1,"reason":"restore defaults"}
                                """))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.source").value("defaults"))
                .andExpect(jsonPath("$.revision").value(0));
    }

    private UUID signIn(User.Role role) {
        UUID id = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(id), null,
                        List.of(() -> "ROLE_" + role.name())));
        return id;
    }
}
