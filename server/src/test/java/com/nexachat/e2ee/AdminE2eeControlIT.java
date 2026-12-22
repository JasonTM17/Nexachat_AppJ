package com.nexachat.e2ee;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.AuthService;
import com.nexachat.auth.dto.AuthResponse;
import com.nexachat.auth.dto.RegisterRequest;
import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Base64;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end Postgres verification for V84 e2ee_settings, /api/v1/e2ee/policy,
 * and every /api/v1/admin/e2ee/** route including optimistic concurrency,
 * requireV2 enforcement, batched member lookups, device revocation, emergency
 * conversation disablement, and immutable audit entries.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AdminE2eeControlIT {

    @DynamicPropertySource
    static void datasourceProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> env("IT_DB_URL", "jdbc:postgresql://localhost:5433/nexachat"));
        registry.add("spring.datasource.username", () -> env("IT_DB_USER", "nexachat"));
        registry.add("spring.datasource.password", () -> env("IT_DB_PASSWORD", "nexachat"));
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "4");
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return (value == null || value.isBlank()) ? fallback : value;
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private AuthService authService;

    private record TestUser(UUID id, String token) {
    }

    @BeforeAll
    void resetBefore() {
        resetSettings();
        ItPhoneRanges.clean(jdbcTemplate, AdminE2eeControlIT.class);
    }

    @AfterAll
    void resetAfter() {
        resetSettings();
    }

    private void resetSettings() {
        jdbcTemplate.update("""
                UPDATE e2ee_settings
                SET revision = 1,
                    activation_enabled = NULL,
                    require_v2 = FALSE,
                    settings_ui_enabled = NULL,
                    max_active_devices = 10,
                    updated_by = NULL,
                    updated_at = now()
                WHERE id = 1
                """);
    }

    private TestUser register(String name, String role) {
        AuthResponse res = authService.register(
                new RegisterRequest(ItPhoneRanges.nextPhone(AdminE2eeControlIT.class), "secret123", name), null);
        UUID id = res.user().id();
        if (!"USER".equals(role)) {
            jdbcTemplate.update("UPDATE users SET role = ? WHERE id = ?", role, id);
        }
        return new TestUser(id, res.accessToken());
    }

    private static String key32(int seed) {
        byte[] bytes = new byte[32];
        bytes[0] = (byte) seed;
        bytes[31] = (byte) (seed * 3 + 1);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    @Test
    void fullAdminE2eeControlLifecycleEnforcesAuthPolicyConcurrencyAndAudits() throws Exception {
        TestUser admin = register("E2ee Admin", "ADMIN");
        TestUser mod = register("E2ee Mod", "MODERATOR");
        TestUser alice = register("Alice", "USER");
        TestUser bob = register("Bob", "USER");

        // Non-ADMIN roles rejected on reads and mutations.
        mockMvc.perform(get("/api/v1/admin/e2ee").header("Authorization", "Bearer " + mod.token()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        mockMvc.perform(get("/api/v1/admin/e2ee").header("Authorization", "Bearer " + alice.token()))
                .andExpect(status().isForbidden());

        // Default client policy: env unset and DB overrides NULL. settingsUiEnabled
        // stays null so clients can inherit their own compiled default.
        mockMvc.perform(get("/api/v1/e2ee/policy").header("Authorization", "Bearer " + alice.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activationEnabled").value(false))
                .andExpect(jsonPath("$.requireV2").value(false))
                .andExpect(jsonPath("$.settingsUiEnabled").value(nullValue()))
                .andExpect(jsonPath("$.serverManagedActivation").value(false));

        // ADMIN enables activation override + requireV2 + settingsUi + maxActiveDevices=12.
        String updateBody = objectMapper.writeValueAsString(Map.of(
                "expectedRevision", 1,
                "activationEnabled", true,
                "requireV2", true,
                "settingsUiEnabled", true,
                "maxActiveDevices", 12,
                "reason", "Enable signed v2 pilot"));
        mockMvc.perform(patch("/api/v1/admin/e2ee/settings")
                        .header("Authorization", "Bearer " + admin.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settings.revision").value(2))
                .andExpect(jsonPath("$.settings.activationEnabled").value(true))
                .andExpect(jsonPath("$.settings.requireV2").value(true))
                .andExpect(jsonPath("$.settings.settingsUiEnabled").value(true))
                .andExpect(jsonPath("$.settings.activationOverride").value(true))
                .andExpect(jsonPath("$.settings.maxActiveDevices").value(12));

        // Client policy endpoint reflects the live override immediately.
        mockMvc.perform(get("/api/v1/e2ee/policy").header("Authorization", "Bearer " + alice.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activationEnabled").value(true))
                .andExpect(jsonPath("$.requireV2").value(true))
                .andExpect(jsonPath("$.settingsUiEnabled").value(true))
                .andExpect(jsonPath("$.maxActiveDevices").value(12))
                .andExpect(jsonPath("$.serverManagedActivation").value(true));

        // Stale expectedRevision fails with E2EE_SETTINGS_CONFLICT (409).
        mockMvc.perform(patch("/api/v1/admin/e2ee/settings")
                        .header("Authorization", "Bearer " + admin.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("E2EE_SETTINGS_CONFLICT"));

        // Register v1 device for Alice and v2 device for Bob; requireV2 must block activation.
        UUID aliceDev = UUID.randomUUID();
        UUID bobDev = UUID.randomUUID();
        mockMvc.perform(put("/api/v1/e2ee/devices/" + aliceDev)
                        .header("Authorization", "Bearer " + alice.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("publicKey", key32(1)))))
                .andExpect(status().isOk());
        mockMvc.perform(put("/api/v1/e2ee/devices/" + bobDev)
                        .header("Authorization", "Bearer " + bob.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "publicKey", key32(2), "signingPublicKey", key32(3)))))
                .andExpect(status().isOk());

        MvcResult convRes = mockMvc.perform(post("/api/v1/conversations/direct")
                        .header("Authorization", "Bearer " + alice.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("userId", bob.id().toString()))))
                .andExpect(status().is2xxSuccessful())
                .andReturn();
        UUID convId = UUID.fromString(objectMapper.readTree(convRes.getResponse().getContentAsString())
                .get("id").asText());

        mockMvc.perform(put("/api/v1/conversations/" + convId + "/e2ee")
                        .header("Authorization", "Bearer " + alice.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("E2EE_V2_REQUIRED"));

        // Upgrade Alice's device with Ed25519 signing key -> activation selects v2.
        mockMvc.perform(put("/api/v1/e2ee/devices/" + aliceDev)
                        .header("Authorization", "Bearer " + alice.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "publicKey", key32(1), "signingPublicKey", key32(4)))))
                .andExpect(status().isOk());

        mockMvc.perform(put("/api/v1/conversations/" + convId + "/e2ee")
                        .header("Authorization", "Bearer " + alice.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.requireV2").value(true))
                .andExpect(jsonPath("$.settingsUiEnabled").value(true))
                .andExpect(jsonPath("$.serverManagedActivation").value(true));

        // Batched encrypted conversation listing executes cleanly on Postgres.
        MvcResult listRes = mockMvc.perform(get("/api/v1/admin/e2ee/conversations?page=0&size=25")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode items = objectMapper.readTree(listRes.getResponse().getContentAsString()).get("items");
        boolean foundConv = false;
        for (JsonNode item : items) {
            if (convId.toString().equals(item.get("conversationId").asText())) {
                foundConv = true;
                assertThat(item.get("e2eeVersion").asInt()).isEqualTo(2);
                assertThat(item.get("members")).hasSize(2);
            }
        }
        assertThat(foundConv).isTrue();

        // Admin disables conversation E2EE and revokes Alice's device (both audited).
        mockMvc.perform(post("/api/v1/admin/e2ee/conversations/" + convId + "/disable")
                        .header("Authorization", "Bearer " + admin.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Incident response"))))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/admin/e2ee/users/" + alice.id() + "/devices")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].supportsV2").value(true))
                .andExpect(jsonPath("$[0].signingKeyFingerprint").isNotEmpty());

        mockMvc.perform(post("/api/v1/admin/e2ee/devices/" + aliceDev + "/revoke")
                        .header("Authorization", "Bearer " + admin.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Lost device"))))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/admin/e2ee/users/" + alice.id() + "/devices")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].revokedAt").isNotEmpty());

        Integer auditCount = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE actor_id = ?
                  AND action IN ('E2EE_SETTINGS_UPDATE', 'E2EE_CONVERSATION_DISABLE', 'E2EE_DEVICE_REVOKE')
                """, Integer.class, admin.id());
        assertThat(auditCount).isGreaterThanOrEqualTo(3);
    }
}
