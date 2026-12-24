package com.nexachat.e2ee;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.service.AuthService;
import com.nexachat.auth.dto.AuthResponse;
import com.nexachat.auth.dto.RegisterRequest;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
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
import java.util.List;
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
import com.nexachat.e2ee.service.E2eeSettingsService;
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
    @Autowired private E2eeSettingsService settingsService;

    private record TestUser(UUID id, String token) {
    }

    @BeforeAll
    void resetBefore() {
        resetSettings();
        ItPhoneRanges.clean(jdbcTemplate, AdminE2eeControlIT.class);
    }

    @BeforeEach
    void resetBeforeEach() {
        resetSettings();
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
                    updated_at = now(),
                    updated_reason = NULL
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
                        .header("Authorization", "Bearer " + mod.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Lost device"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        mockMvc.perform(post("/api/v1/admin/e2ee/devices/" + aliceDev + "/revoke")
                        .header("Authorization", "Bearer " + alice.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Lost device"))))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/admin/e2ee/devices/" + aliceDev + "/revoke")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Lost device"))))
                .andExpect(status().isNoContent());
        // Replay is idempotent and must not overwrite the original provenance.
        mockMvc.perform(post("/api/v1/admin/e2ee/devices/" + aliceDev + "/revoke")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Second reason"))))
                .andExpect(status().isNoContent());
        mockMvc.perform(post("/api/v1/admin/e2ee/devices/" + UUID.randomUUID() + "/revoke")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Missing device"))))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/admin/e2ee/users/" + alice.id() + "/devices")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].revokedAt").isNotEmpty())
                .andExpect(jsonPath("$[0].revokedBy").value(admin.id().toString()))
                .andExpect(jsonPath("$[0].revokeReason").value("Lost device"));

        // Roster filters by exact deviceId and LIKE-escaped query, and exposes provenance.
        mockMvc.perform(get("/api/v1/admin/e2ee/devices")
                        .param("status", "ALL")
                        .param("deviceId", aliceDev.toString())
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(aliceDev.toString()))
                .andExpect(jsonPath("$.items[0].revokedBy").value(admin.id().toString()))
                .andExpect(jsonPath("$.items[0].revokeReason").value("Lost device"))
                .andExpect(jsonPath("$.items[0].publicKey").doesNotExist());
        MvcResult byQuery = mockMvc.perform(get("/api/v1/admin/e2ee/devices")
                        .param("status", "ALL").param("q", "aLiCe")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode queried = objectMapper.readTree(byQuery.getResponse().getContentAsString())
                .get("items");
        boolean foundAlice = false;
        for (JsonNode item : queried) {
            if (aliceDev.toString().equals(item.get("id").asText())) {
                foundAlice = true;
                assertThat(item.get("revokeReason").asText()).isEqualTo("Lost device");
            }
        }
        assertThat(foundAlice).isTrue();
        mockMvc.perform(get("/api/v1/admin/e2ee/devices")
                        .param("q", "x".repeat(101))
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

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

    @Test
    void conversationDetailAndOverCapExposeOnlySafeFleetMetadata() throws Exception {
        TestUser admin = register("Fleet Admin", "ADMIN");
        TestUser mod = register("Fleet Mod", "MODERATOR");
        TestUser alice = register("Alice Fleet", "USER");
        TestUser bob = register("Bob Fleet", "USER");
        TestUser carol = register("Carol Fleet", "USER");

        UUID aliceDev = UUID.randomUUID();
        UUID bobDev = UUID.randomUUID();
        UUID carolDev1 = UUID.randomUUID();
        UUID carolDev2 = UUID.randomUUID();
        registerDevice(alice, aliceDev, 11, true);
        registerDevice(bob, bobDev, 12, true);
        registerDevice(carol, carolDev1, 13, false);
        registerDevice(carol, carolDev2, 14, true);

        mockMvc.perform(patch("/api/v1/admin/e2ee/settings")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "expectedRevision", 1,
                                "activationEnabled", true,
                                "requireV2", true,
                                "settingsUiEnabled", true,
                                "maxActiveDevices", 10,
                                "reason", "Enable v2 for fleet detail"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settings.revision").value(2));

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
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.version").value(2));
        Map<String, Object> encryptedSend = Map.of(
                "clientMessageId", UUID.randomUUID().toString(),
                "type", "TEXT",
                "content", "e2ee2:" + "B".repeat(64),
                "encryption", "E2EE_V2",
                "e2eeEnvelopes", List.of(
                        Map.of("deviceId", aliceDev.toString(), "wrappedKey", "d3JhcHBlZA"),
                        Map.of("deviceId", bobDev.toString(), "wrappedKey", "d3JhcHBlZA")),
                "attachmentIds", List.of());
        mockMvc.perform(post("/api/v1/conversations/" + convId + "/messages")
                        .header("Authorization", "Bearer " + alice.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(encryptedSend)))
                .andExpect(status().isCreated());

        // Effective cap 1 => Carol (2 active devices) is over cap.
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
                                "reason", "Tighten cap for over-cap list"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settings.revision").value(3));

        MvcResult overCapRes = mockMvc.perform(get("/api/v1/admin/e2ee/over-cap")
                        .param("page", "0").param("size", "25")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.maxActiveDevices").value(1))
                .andReturn();
        String overCapJson = overCapRes.getResponse().getContentAsString();
        assertThat(overCapJson).doesNotContain("publicKey");
        JsonNode overCap = objectMapper.readTree(overCapJson);
        JsonNode carolOverCap = null;
        for (JsonNode item : overCap.get("items")) {
            if (carol.id().toString().equals(item.get("userId").asText())) {
                carolOverCap = item;
            }
        }
        assertThat(carolOverCap).isNotNull();
        assertThat(carolOverCap.get("userName").asText()).isEqualTo("Carol Fleet");
        assertThat(carolOverCap.get("activeDeviceCount").asInt()).isEqualTo(2);
        assertThat(carolOverCap.get("overBy").asInt()).isEqualTo(1);
        assertThat(carolOverCap.get("devices")).hasSize(2);
        for (JsonNode device : carolOverCap.get("devices")) {
            assertThat(device.get("fingerprint").asText()).isNotBlank();
            assertThat(device.has("publicKey")).isFalse();
        }
        mockMvc.perform(get("/api/v1/admin/e2ee/over-cap")
                        .param("q", "Carol Fleet")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].userId").value(carol.id().toString()));
        mockMvc.perform(get("/api/v1/admin/e2ee/over-cap")
                        .header("Authorization", "Bearer " + mod.token()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        mockMvc.perform(get("/api/v1/admin/e2ee/over-cap")
                        .header("Authorization", "Bearer " + alice.token()))
                .andExpect(status().isForbidden());

        // Conversation detail drawer: safe metadata, member devices, revocation summary.
        MvcResult detailRes = mockMvc.perform(get("/api/v1/admin/e2ee/conversations/" + convId)
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andReturn();
        String detailJson = detailRes.getResponse().getContentAsString();
        assertThat(detailJson)
                .doesNotContain("publicKey")
                .doesNotContain("e2eeEnvelopes")
                .doesNotContain("\"content\"")
                .doesNotContain("e2ee2:");
        JsonNode detail = objectMapper.readTree(detailJson);
        assertThat(detail.get("conversationId").asText()).isEqualTo(convId.toString());
        assertThat(detail.get("type").asText()).isEqualTo("DIRECT");
        assertThat(detail.get("e2eeEnabled").asBoolean()).isTrue();
        assertThat(detail.get("e2eeVersion").asInt()).isEqualTo(2);
        assertThat(detail.get("memberCount").asInt()).isEqualTo(2);
        assertThat(detail.get("encryptedMessageCount").asLong()).isEqualTo(1);
        assertThat(detail.get("deviceSummary").get("activeDevices").asInt()).isEqualTo(2);
        assertThat(detail.get("deviceSummary").get("revokedDevices").asInt()).isZero();
        assertThat(detail.get("deviceSummary").get("v2CapableActiveDevices").asInt()).isEqualTo(2);
        assertThat(detail.get("deviceSummary").get("allMembersHaveActiveDevice").asBoolean()).isTrue();
        assertThat(detail.get("deviceSummary").get("allActiveDevicesSupportV2").asBoolean()).isTrue();
        assertThat(detail.get("members")).hasSize(2);
        for (JsonNode member : detail.get("members")) {
            assertThat(member.get("hasActiveDevice").asBoolean()).isTrue();
            assertThat(member.get("activeDeviceCount").asInt()).isEqualTo(1);
            assertThat(member.get("devices").get(0).get("fingerprint").asText()).isNotBlank();
            assertThat(member.get("devices").get(0).has("publicKey")).isFalse();
        }
        mockMvc.perform(get("/api/v1/admin/e2ee/conversations/" + convId)
                        .header("Authorization", "Bearer " + mod.token()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        mockMvc.perform(get("/api/v1/admin/e2ee/conversations/" + convId)
                        .header("Authorization", "Bearer " + alice.token()))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/admin/e2ee/conversations/" + UUID.randomUUID())
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("CONVERSATION_NOT_FOUND"));

        mockMvc.perform(post("/api/v1/admin/e2ee/devices/" + aliceDev + "/revoke")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Lost phone"))))
                .andExpect(status().isNoContent());
        MvcResult afterRevokeRes = mockMvc.perform(get("/api/v1/admin/e2ee/conversations/" + convId)
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode afterRevoke = objectMapper.readTree(afterRevokeRes.getResponse().getContentAsString());
        JsonNode aliceMember = null;
        for (JsonNode member : afterRevoke.get("members")) {
            if (alice.id().toString().equals(member.get("userId").asText())) {
                aliceMember = member;
            }
        }
        assertThat(aliceMember).isNotNull();
        assertThat(aliceMember.get("activeDeviceCount").asInt()).isZero();
        assertThat(aliceMember.get("revokedDeviceCount").asInt()).isEqualTo(1);
        assertThat(aliceMember.get("hasActiveDevice").asBoolean()).isFalse();
        JsonNode revokedDevice = aliceMember.get("devices").get(0);
        assertThat(revokedDevice.get("revokedAt").asText()).isNotBlank();
        assertThat(revokedDevice.get("revokedBy").asText()).isEqualTo(admin.id().toString());
        assertThat(revokedDevice.get("revokeReason").asText()).isEqualTo("Lost phone");
        assertThat(afterRevoke.get("revocationSummary").get("revokedDevices").asInt()).isEqualTo(1);
        assertThat(afterRevoke.get("revocationSummary").get("activeDevices").asInt()).isEqualTo(1);
        assertThat(afterRevoke.get("revocationSummary").get("membersWithRevokedDevices").asInt()).isEqualTo(1);
        assertThat(afterRevoke.get("revocationSummary").get("lastRevokedAt").asText()).isNotBlank();
        assertThat(afterRevoke.get("deviceSummary").get("allMembersHaveActiveDevice").asBoolean()).isFalse();
        assertThat(afterRevoke.get("deviceSummary").get("allActiveDevicesSupportV2").asBoolean()).isFalse();
    }

    @Test
    void revokeAllDevicesRevokesEveryActiveDeviceWithProvenanceAuditAndIdempotency() throws Exception {
        TestUser admin = register("RevokeAll Admin", "ADMIN");
        TestUser mod = register("RevokeAll Mod", "MODERATOR");
        TestUser dave = register("Dave Fleet", "USER");
        TestUser other = register("Other Fleet", "USER");

        UUID dev1 = UUID.randomUUID();
        UUID dev2 = UUID.randomUUID();
        UUID dev3 = UUID.randomUUID();
        UUID otherDev = UUID.randomUUID();
        registerDevice(dave, dev1, 21, false);
        registerDevice(dave, dev2, 22, true);
        registerDevice(dave, dev3, 23, false);
        registerDevice(other, otherDev, 24, true);

        mockMvc.perform(post("/api/v1/admin/e2ee/devices/" + dev1 + "/revoke")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Single first"))))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/v1/admin/e2ee/users/" + dave.id() + "/revoke-all")
                        .header("Authorization", "Bearer " + mod.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Account compromise"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        mockMvc.perform(post("/api/v1/admin/e2ee/users/" + dave.id() + "/revoke-all")
                        .header("Authorization", "Bearer " + dave.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Account compromise"))))
                .andExpect(status().isForbidden());

        MvcResult revokeAllRes = mockMvc.perform(post("/api/v1/admin/e2ee/users/" + dave.id() + "/revoke-all")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Account compromise"))))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andReturn();
        JsonNode revokeAll = objectMapper.readTree(revokeAllRes.getResponse().getContentAsString());
        assertThat(revokeAll.get("userId").asText()).isEqualTo(dave.id().toString());
        assertThat(revokeAll.get("revokedCount").asInt()).isEqualTo(2);
        assertThat(revokeAll.get("revokedAt").asText()).isNotBlank();
        List<String> revokedIds = new java.util.ArrayList<>();
        revokeAll.get("revokedDeviceIds").forEach(node -> revokedIds.add(node.asText()));
        assertThat(revokedIds).containsExactlyInAnyOrder(dev2.toString(), dev3.toString());
        assertThat(revokedIds).doesNotContain(dev1.toString());

        MvcResult daveDevicesRes = mockMvc.perform(get("/api/v1/admin/e2ee/users/" + dave.id() + "/devices")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode daveDevices = objectMapper.readTree(daveDevicesRes.getResponse().getContentAsString());
        assertThat(daveDevices).hasSize(3);
        for (JsonNode device : daveDevices) {
            String id = device.get("id").asText();
            assertThat(device.get("revokedAt").asText()).isNotBlank();
            assertThat(device.get("revokedBy").asText()).isEqualTo(admin.id().toString());
            String expectedReason = id.equals(dev1.toString()) ? "Single first" : "Account compromise";
            assertThat(device.get("revokeReason").asText()).isEqualTo(expectedReason);
        }
        mockMvc.perform(get("/api/v1/admin/e2ee/devices")
                        .param("status", "ACTIVE").param("userId", other.id().toString())
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(otherDev.toString()));

        // Repeat is idempotent: zero active devices, no provenance overwrite.
        mockMvc.perform(post("/api/v1/admin/e2ee/users/" + dave.id() + "/revoke-all")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Again"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revokedCount").value(0))
                .andExpect(jsonPath("$.revokedDeviceIds").isEmpty());
        mockMvc.perform(get("/api/v1/admin/e2ee/users/" + dave.id() + "/devices")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].revokeReason").value("Account compromise"))
                .andExpect(jsonPath("$[0].revokedBy").value(admin.id().toString()));

        mockMvc.perform(post("/api/v1/admin/e2ee/users/" + UUID.randomUUID() + "/revoke-all")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Unknown user"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"));
        mockMvc.perform(post("/api/v1/admin/e2ee/users/" + dave.id() + "/revoke-all")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "   "))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        mockMvc.perform(post("/api/v1/admin/e2ee/users/" + dave.id() + "/revoke-all")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "bad\u0000reason"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        mockMvc.perform(post("/api/v1/admin/e2ee/users/" + dave.id() + "/revoke-all")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "x".repeat(501)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        // Live-admin check rejects a valid-format actor whose DB role is not ADMIN.
        assertThat(org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> settingsService.adminRevokeAllDevices(
                        other.id(), "not admin", dave.id(),
                        com.nexachat.user.entity.User.Role.ADMIN, "127.0.0.1"),
                ApiException.class).getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);
        assertThat(org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> settingsService.adminRevokeDevice(
                        otherDev, "not admin", dave.id(),
                        com.nexachat.user.entity.User.Role.ADMIN, "127.0.0.1"),
                ApiException.class).getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);
        mockMvc.perform(get("/api/v1/admin/e2ee/devices")
                        .param("status", "ACTIVE").param("userId", other.id().toString())
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1));
        settingsService.requireLiveAdmin(admin.id());
        assertThat(org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> settingsService.requireLiveAdmin(dave.id()), ApiException.class).getCode())
                .isEqualTo(ApiErrorCode.NOT_ADMIN);

        // Summary audit rows carry actor, reason and revoked device ids.
        MvcResult auditRes = mockMvc.perform(get("/api/v1/admin/audit")
                        .param("purpose", "e2ee_revoke_all_audit")
                        .param("action", "E2EE_USER_DEVICES_REVOKE")
                        .param("targetId", dave.id().toString())
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode auditItems = objectMapper.readTree(auditRes.getResponse().getContentAsString())
                .get("items");
        boolean foundRevokeAllAudit = false;
        for (JsonNode item : auditItems) {
            if ("Account compromise".equals(item.get("reason").asText())) {
                foundRevokeAllAudit = true;
                assertThat(item.get("actorId").asText()).isEqualTo(admin.id().toString());
                assertThat(item.get("actorRole").asText()).isEqualTo("ADMIN");
                assertThat(item.get("detail").get("revokedCount").asInt()).isEqualTo(2);
                assertThat(item.get("detail").get("revokedDeviceIds")).hasSize(2);
            }
        }
        assertThat(foundRevokeAllAudit).isTrue();
    }

    @Test
    void policyUpdatesRecordHistoryProvenanceAndRevisionGuard() throws Exception {
        TestUser admin = register("History Admin", "ADMIN");
        TestUser mod = register("History Mod", "MODERATOR");
        TestUser user = register("History User", "USER");

        Map<String, Object> first = new java.util.LinkedHashMap<>();
        first.put("expectedRevision", 1);
        first.put("activationEnabled", true);
        first.put("requireV2", false);
        first.put("settingsUiEnabled", true);
        first.put("maxActiveDevices", 8);
        first.put("reason", "Pilot one");
        mockMvc.perform(patch("/api/v1/admin/e2ee/settings")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(first)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settings.revision").value(2))
                .andExpect(jsonPath("$.settings.updatedBy").value(admin.id().toString()))
                .andExpect(jsonPath("$.settings.updatedReason").value("Pilot one"));

        Map<String, Object> second = new java.util.LinkedHashMap<>();
        second.put("expectedRevision", 2);
        second.put("activationEnabled", true);
        second.put("requireV2", true);
        second.put("settingsUiEnabled", null);
        second.put("maxActiveDevices", 4);
        second.put("reason", "Tighten two");
        mockMvc.perform(patch("/api/v1/admin/e2ee/settings")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(second)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settings.revision").value(3))
                .andExpect(jsonPath("$.settings.updatedBy").value(admin.id().toString()))
                .andExpect(jsonPath("$.settings.updatedAt").isNotEmpty())
                .andExpect(jsonPath("$.settings.updatedReason").value("Tighten two"))
                .andExpect(jsonPath("$.settings.requireV2").value(true))
                .andExpect(jsonPath("$.settings.settingsUiOverride").value(nullValue()))
                .andExpect(jsonPath("$.settings.settingsUiEnabled").value(false))
                .andExpect(jsonPath("$.settings.maxActiveDevices").value(4));

        Map<String, Object> stale = new java.util.LinkedHashMap<>(second);
        stale.put("reason", "Stale should not record");
        mockMvc.perform(patch("/api/v1/admin/e2ee/settings")
                        .header("Authorization", "Bearer " + admin.token())
                        .header("X-Admin-Step-Up", stepUp(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(stale)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("E2EE_SETTINGS_CONFLICT"));
        Integer staleHistory = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM e2ee_policy_history WHERE reason = ?",
                Integer.class, "Stale should not record");
        assertThat(staleHistory).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT updated_reason FROM e2ee_settings WHERE id = 1", String.class))
                .isEqualTo("Tighten two");

        MvcResult historyRes = mockMvc.perform(get("/api/v1/admin/e2ee/policy/history")
                        .param("page", "0").param("size", "2")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andReturn();
        JsonNode history = objectMapper.readTree(historyRes.getResponse().getContentAsString());
        assertThat(history.get("total").asLong()).isGreaterThanOrEqualTo(2);
        assertThat(history.get("items")).hasSize(2);
        JsonNode latest = history.get("items").get(0);
        assertThat(latest.get("revision").asLong()).isEqualTo(3);
        assertThat(latest.get("reason").asText()).isEqualTo("Tighten two");
        assertThat(latest.get("actorId").asText()).isEqualTo(admin.id().toString());
        assertThat(latest.get("actorName").asText()).isEqualTo("History Admin");
        assertThat(latest.get("actorRole").asText()).isEqualTo("ADMIN");
        assertThat(latest.get("before").get("revision").asLong()).isEqualTo(2);
        assertThat(latest.get("before").get("maxActiveDevices").asInt()).isEqualTo(8);
        assertThat(latest.get("before").get("requireV2").asBoolean()).isFalse();
        assertThat(latest.get("before").get("activationOverride").asBoolean()).isTrue();
        assertThat(latest.get("before").get("settingsUiOverride").asBoolean()).isTrue();
        assertThat(latest.get("after").get("revision").asLong()).isEqualTo(3);
        assertThat(latest.get("after").get("maxActiveDevices").asInt()).isEqualTo(4);
        assertThat(latest.get("after").get("requireV2").asBoolean()).isTrue();
        assertThat(latest.get("after").get("activationEnabled").asBoolean()).isTrue();
        assertThat(latest.get("after").get("settingsUiOverride").isNull()).isTrue();
        JsonNode older = history.get("items").get(1);
        assertThat(older.get("revision").asLong()).isEqualTo(2);
        assertThat(older.get("reason").asText()).isEqualTo("Pilot one");
        assertThat(older.get("before").get("revision").asLong()).isEqualTo(1);
        assertThat(older.get("before").get("maxActiveDevices").asInt()).isEqualTo(10);
        assertThat(older.get("before").get("requireV2").asBoolean()).isFalse();
        assertThat(older.get("before").get("activationOverride").isNull()).isTrue();
        assertThat(older.get("after").get("maxActiveDevices").asInt()).isEqualTo(8);

        mockMvc.perform(get("/api/v1/admin/e2ee/policy/history")
                        .param("page", "1").param("size", "1")
                        .header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(1))
                .andExpect(jsonPath("$.items[0].revision").value(2));
        mockMvc.perform(get("/api/v1/admin/e2ee/policy/history")
                        .header("Authorization", "Bearer " + mod.token()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        mockMvc.perform(get("/api/v1/admin/e2ee/policy/history")
                        .header("Authorization", "Bearer " + user.token()))
                .andExpect(status().isForbidden());
    }

    private void registerDevice(TestUser user, UUID deviceId, int seed, boolean withSigningKey)
            throws Exception {
        Map<String, Object> body = withSigningKey
                ? Map.of("publicKey", key32(seed), "signingPublicKey", key32(seed + 100))
                : Map.of("publicKey", key32(seed));
        mockMvc.perform(put("/api/v1/e2ee/devices/" + deviceId)
                        .header("Authorization", "Bearer " + user.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk());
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
