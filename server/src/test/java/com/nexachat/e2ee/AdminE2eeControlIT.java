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
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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

    private String stepUp(TestUser admin) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/admin/step-up")
                        .header("Authorization", "Bearer " + admin.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("purpose", "E2EE_ADMIN", "password", "secret123"))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("token").asText();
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
                        .header("X-Admin-Step-Up", stepUp(admin))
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
                        .header("X-Admin-Step-Up", stepUp(admin))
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

        // Send one encrypted v2 message so the conversation has encrypted history.
        Map<String, Object> encryptedSend = Map.of(
                "clientMessageId", UUID.randomUUID().toString(),
                "type", "TEXT",
                "content", "e2ee2:" + "A".repeat(64),
                "encryption", "E2EE_V2",
                "e2eeEnvelopes", java.util.List.of(
                        Map.of("deviceId", aliceDev.toString(), "wrappedKey", "d3JhcHBlZA"),
                        Map.of("deviceId", bobDev.toString(), "wrappedKey", "d3JhcHBlZA")),
                "attachmentIds", java.util.List.of());
        mockMvc.perform(post("/api/v1/conversations/" + convId + "/messages")
                        .header("Authorization", "Bearer " + alice.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(encryptedSend)))
                .andExpect(status().isCreated());

        // Admin disables conversation E2EE and revokes Alice's device (both audited).
        mockMvc.perform(post("/api/v1/admin/e2ee/conversations/" + convId + "/disable")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Incident response"))))
                .andExpect(status().isNoContent());

        // Disabled filter surfaces chats with encrypted history; filters never leak bodies.
        MvcResult disabledRes = mockMvc.perform(get(
                        "/api/v1/admin/e2ee/conversations?state=DISABLED&page=0&size=25")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode disabledConv = findConversation(disabledRes, convId);
        assertThat(disabledConv).isNotNull();
        assertThat(disabledConv.get("e2eeEnabled").asBoolean()).isFalse();
        assertThat(disabledConv.get("e2eeVersion").asInt()).isEqualTo(2);
        assertThat(disabledConv.get("encryptedMessageCount").asLong()).isEqualTo(1);
        assertThat(disabledConv.get("members")).hasSize(2);
        assertThat(disabledConv.has("content")).isFalse();

        MvcResult enabledAfter = mockMvc.perform(get(
                        "/api/v1/admin/e2ee/conversations?state=ENABLED&page=0&size=100")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(findConversation(enabledAfter, convId)).isNull();

        // Search matches conversation UUID text and member display name case-insensitively.
        MvcResult byId = mockMvc.perform(get("/api/v1/admin/e2ee/conversations")
                        .param("state", "ALL").param("version", "2")
                        .param("q", convId.toString().toUpperCase())
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(findConversation(byId, convId)).isNotNull();
        MvcResult byMember = mockMvc.perform(get("/api/v1/admin/e2ee/conversations")
                        .param("state", "DISABLED").param("version", "2").param("q", "aLiCe")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(findConversation(byMember, convId)).isNotNull();
        MvcResult wrongVersion = mockMvc.perform(get("/api/v1/admin/e2ee/conversations")
                        .param("state", "DISABLED").param("version", "1")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(findConversation(wrongVersion, convId)).isNull();

        mockMvc.perform(get("/api/v1/admin/e2ee/conversations?state=bogus")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        mockMvc.perform(get("/api/v1/admin/e2ee/users/" + alice.id() + "/devices")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].supportsV2").value(true))
                .andExpect(jsonPath("$[0].signingKeyFingerprint").isNotEmpty());

        mockMvc.perform(post("/api/v1/admin/e2ee/devices/" + aliceDev + "/revoke")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Lost device"))))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/admin/e2ee/users/" + alice.id() + "/devices")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].revokedAt").isNotEmpty());

        // Global device roster: ADMIN-only, no-store, public fingerprints only.
        TestUser carol = register("Carol", "USER");
        UUID carolDev1 = UUID.randomUUID();
        UUID carolDev2 = UUID.randomUUID();
        for (UUID dev : new UUID[] { carolDev1, carolDev2 }) {
            mockMvc.perform(put("/api/v1/e2ee/devices/" + dev)
                            .header("Authorization", "Bearer " + carol.token())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("publicKey", key32(7)))))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(get("/api/v1/admin/e2ee/devices")
                        .header("Authorization", "Bearer " + mod.token()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        mockMvc.perform(get("/api/v1/admin/e2ee/devices")
                        .header("Authorization", "Bearer " + carol.token()))
                .andExpect(status().isForbidden());

        MvcResult carolDevices = mockMvc.perform(get("/api/v1/admin/e2ee/devices")
                        .param("status", "ACTIVE").param("supportsV2", "false")
                        .param("userId", carol.id().toString()).param("page", "0").param("size", "500")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.size").value(100))
                .andReturn();
        JsonNode carolItems = objectMapper.readTree(carolDevices.getResponse().getContentAsString())
                .get("items");
        assertThat(carolItems).hasSize(2);
        for (JsonNode item : carolItems) {
            assertThat(item.get("userName").asText()).isEqualTo("Carol");
            assertThat(item.get("supportsV2").asBoolean()).isFalse();
            assertThat(item.path("signingKeyFingerprint").isMissingNode()
                    || item.path("signingKeyFingerprint").isNull()).isTrue();
            assertThat(item.get("fingerprint").asText()).isNotBlank();
            assertThat(item.get("createdAt").asText()).isNotBlank();
            assertThat(item.has("publicKey")).isFalse();
        }

        MvcResult activeAlice = mockMvc.perform(get("/api/v1/admin/e2ee/devices")
                        .param("status", "ACTIVE").param("userId", alice.id().toString())
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(objectMapper.readTree(activeAlice.getResponse().getContentAsString())
                .get("items")).isEmpty();

        MvcResult revokedAlice = mockMvc.perform(get("/api/v1/admin/e2ee/devices")
                        .param("status", "REVOKED").param("userId", alice.id().toString())
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode revokedItems = objectMapper.readTree(revokedAlice.getResponse().getContentAsString())
                .get("items");
        assertThat(revokedItems).hasSize(1);
        assertThat(revokedItems.get(0).get("id").asText()).isEqualTo(aliceDev.toString());
        assertThat(revokedItems.get(0).get("revokedAt").asText()).isNotBlank();
        assertThat(revokedItems.get(0).get("supportsV2").asBoolean()).isTrue();

        // Over-cap users count follows the effective maxActiveDevices policy (Carol has 2 active).
        mockMvc.perform(patch("/api/v1/admin/e2ee/settings")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "expectedRevision", 2,
                                "activationEnabled", true,
                                "requireV2", true,
                                "settingsUiEnabled", true,
                                "maxActiveDevices", 1,
                                "reason", "Tighten device cap"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overview.overCapUsers",
                        org.hamcrest.Matchers.greaterThanOrEqualTo(1)));

        Integer auditCount = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE actor_id = ?
                  AND action IN ('E2EE_SETTINGS_UPDATE', 'E2EE_CONVERSATION_DISABLE', 'E2EE_DEVICE_REVOKE')
                """, Integer.class, admin.id());
        assertThat(auditCount).isGreaterThanOrEqualTo(3);
    }

    private JsonNode findConversation(MvcResult result, UUID conversationId) throws Exception {
        JsonNode items = objectMapper.readTree(result.getResponse().getContentAsString()).get("items");
        for (JsonNode item : items) {
            if (conversationId.toString().equals(item.get("conversationId").asText())) {
                return item;
            }
        }
        return null;
    }
}
