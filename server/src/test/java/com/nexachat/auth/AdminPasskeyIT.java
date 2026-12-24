package com.nexachat.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.admin.support.TotpCodec;
import com.nexachat.admin.support.WebAuthnCrypto;
import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.testutil.WebAuthnTestFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.auth.service.JwtService;
/**
 * Staff passkey (WebAuthn) lifecycle against real PostgreSQL: registration with
 * generated ES256/RS256 keys, duplicate/expired/session-bound challenges,
 * passkey step-up token issuance and consumption, signature-counter replay,
 * password-confirmed revocation, TOTP/password coexistence, staff self-service
 * roles and audit rows. The admin console origin and RP ID are overridden to
 * deterministic test values.
 */
class AdminPasskeyIT extends SecurityITBase {

    private static final String ORIGIN = "https://admin.example.com";
    private static final String RP_ID = "example.com";
    private static final int UP = WebAuthnTestFixtures.UP;
    private static final int UV = WebAuthnTestFixtures.UV;
    private static final int AT = WebAuthnTestFixtures.AT;

    @DynamicPropertySource
    static void passkeyProperties(DynamicPropertyRegistry registry) {
        registry.add("nexachat.admin.allowed-origins", () -> ORIGIN);
        registry.add("nexachat.admin.passkey.rp-id", () -> RP_ID);
        registry.add("nexachat.admin.passkey.rp-name", () -> "NexaChat Admin");
    }

    @Autowired
    private JwtService jwtService;

    // --------------------------------------------------------------- lifecycle

    @Test
    void registrationListDuplicateAndPasskeyStepUpLifecycle() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        String adminTokenId = jwtService.parseAccessTokenClaims(admin.accessToken()).tokenId();
        String expectedBinding = "jti:" + adminTokenId;

        getWithAuth("/api/v1/admin/mfa/status", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.enrolled").value(false))
                .andExpect(jsonPath("$.confirmed").value(false))
                .andExpect(jsonPath("$.recoveryCodesRemaining").value(0))
                .andExpect(jsonPath("$.passkeyCount").value(0));
        getWithAuth("/api/v1/admin/mfa/passkeys", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items").isEmpty());

        // No passkey yet: step-up options answer MFA_NOT_ENROLLED and audit the denial.
        postJson("/api/v1/admin/step-up/passkey/options", Map.of("purpose", "ROLE_CHANGE"),
                admin.accessToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("MFA_NOT_ENROLLED"));
        assertThat(auditRowExists("STEP_UP_FAILED", admin.userId(), "reason", "passkey-not-enrolled"))
                .isTrue();

        Map<String, Object> options = registrationOptions(admin);
        String firstChallenge = (String) options.get("challenge");
        assertThat(firstChallenge).matches("[A-Za-z0-9_-]{43}");
        assertThat(((Number) options.get("timeout")).longValue()).isEqualTo(300_000L);
        assertThat(options.get("attestation")).isEqualTo("none");
        assertThat(options.get("pubKeyCredParams")).isEqualTo(List.of(
                Map.of("type", "public-key", "alg", -7),
                Map.of("type", "public-key", "alg", -257)));
        assertThat(options.get("authenticatorSelection")).isEqualTo(Map.of(
                "residentKey", "preferred", "userVerification", "required"));
        assertThat(options.get("excludeCredentials")).isEqualTo(List.of());
        @SuppressWarnings("unchecked")
        Map<String, Object> rp = (Map<String, Object>) options.get("rp");
        assertThat(rp).containsEntry("id", RP_ID).containsEntry("name", "NexaChat Admin");
        @SuppressWarnings("unchecked")
        Map<String, Object> user = (Map<String, Object>) options.get("user");
        assertThat(user.get("id")).isEqualTo(WebAuthnTestFixtures.b64(
                WebAuthnCrypto.uuidBytes(admin.userId())));
        assertThat((String) user.get("name")).isNotBlank();
        assertThat((String) user.get("displayName")).isNotBlank();
        Map<String, Object> challengeRow = jdbcTemplate.queryForMap("""
                SELECT purpose, step_up_purpose, session_binding, consumed_at
                FROM admin_webauthn_challenges WHERE challenge = ?
                """, firstChallenge);
        assertThat(challengeRow.get("purpose")).isEqualTo("REGISTER");
        assertThat(challengeRow.get("step_up_purpose")).isNull();
        assertThat(challengeRow.get("session_binding")).isEqualTo(expectedBinding);
        assertThat(challengeRow.get("consumed_at")).isNull();

        // ES256 registration with a stripped label and transports.
        KeyPair ec = WebAuthnTestFixtures.ecP256();
        byte[] credentialId = new byte[20];
        for (int i = 0; i < credentialId.length; i++) {
            credentialId[i] = (byte) (0x90 + i);
        }
        String credentialB64 = WebAuthnTestFixtures.b64(credentialId);
        byte[] esCose = WebAuthnTestFixtures.coseKeyEs256(
                (java.security.interfaces.ECPublicKey) ec.getPublic());
        byte[] esClientData = WebAuthnTestFixtures.clientDataJson("webauthn.create", firstChallenge, ORIGIN);
        byte[] esAttestation = WebAuthnTestFixtures.attestationObjectNone(
                WebAuthnTestFixtures.registrationAuthData(RP_ID, UP | UV | AT, 0, null,
                        credentialId, esCose));
        Map<String, Object> verifyBody = registrationVerifyBody("  Windows Hello  ", credentialB64,
                credentialB64, esClientData, esAttestation, List.of("internal", "hybrid"));
        MvcResult verifyResult = postJson("/api/v1/admin/mfa/passkeys/registration/verify",
                verifyBody, admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();
        JsonNode firstSummary = objectMapper.readTree(verifyResult.getResponse().getContentAsString());
        UUID firstPasskeyId = UUID.fromString(firstSummary.path("id").asText());
        assertThat(firstSummary.path("credentialId").asText()).isEqualTo(credentialB64);
        assertThat(firstSummary.path("label").asText()).isEqualTo("Windows Hello");
        assertThat(firstSummary.path("transports").toString()).isEqualTo("[\"internal\",\"hybrid\"]");
        assertThat(firstSummary.path("createdAt").asText()).isNotBlank();
        assertThat(firstSummary.path("aaguid").isNull()).isTrue();
        assertThat(firstSummary.has("publicKeyCose")).isFalse();
        assertThat(verifyResult.getResponse().getContentAsString()).doesNotContain("publicKeyCose");

        Map<String, Object> stored = jdbcTemplate.queryForMap("""
                SELECT credential_id, public_key_cose, sign_count, transports, label, aaguid,
                       revoked_at, last_used_at
                FROM admin_webauthn_credentials WHERE id = ?
                """, firstPasskeyId);
        assertThat(stored.get("credential_id")).isEqualTo(credentialB64);
        assertThat((byte[]) stored.get("public_key_cose")).isEqualTo(esCose);
        assertThat(((Number) stored.get("sign_count")).longValue()).isZero();
        assertThat(stored.get("transports")).isEqualTo("internal,hybrid");
        assertThat(stored.get("label")).isEqualTo("Windows Hello");
        assertThat(stored.get("aaguid")).isNull();
        assertThat(stored.get("revoked_at")).isNull();
        assertThat(stored.get("last_used_at")).isNull();
        Map<String, Object> consumedChallenge = jdbcTemplate.queryForMap("""
                SELECT consumed_at FROM admin_webauthn_challenges WHERE challenge = ?
                """, firstChallenge);
        assertThat(consumedChallenge.get("consumed_at")).isNotNull();
        assertThat(auditRowExists("MFA_PASSKEY_REGISTERED", admin.userId(), "outcome", null))
                .isTrue();
        Map<String, Object> registeredAudit = jdbcTemplate.queryForMap("""
                SELECT reason, detail::text AS detail FROM admin_audit_log
                WHERE action = 'MFA_PASSKEY_REGISTERED' AND actor_id = ? ORDER BY id DESC LIMIT 1
                """, admin.userId());
        assertThat(registeredAudit.get("reason")).isNull();
        String registeredDetail = (String) registeredAudit.get("detail");
        assertThat(registeredDetail)
                .contains(firstPasskeyId.toString())
                .contains("ES256")
                .doesNotContain(WebAuthnTestFixtures.b64(esCose))
                .doesNotContain(firstChallenge);

        getWithAuth("/api/v1/admin/mfa/status", admin.accessToken())
                .andExpect(jsonPath("$.enrolled").value(false))
                .andExpect(jsonPath("$.confirmed").value(false))
                .andExpect(jsonPath("$.passkeyCount").value(1));
        MvcResult listResult = getWithAuth("/api/v1/admin/mfa/passkeys", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(firstPasskeyId.toString()))
                .andExpect(jsonPath("$.items[0].credentialId").value(credentialB64))
                .andExpect(jsonPath("$.items[0].label").value("Windows Hello"))
                .andExpect(jsonPath("$.items[0].transports[0]").value("internal"))
                .andExpect(jsonPath("$.items[0].transports[1]").value("hybrid"))
                .andExpect(jsonPath("$.items[0].lastUsedAt").isEmpty())
                .andExpect(jsonPath("$.items[0].signCount").value(0))
                .andReturn();
        assertThat(listResult.getResponse().getContentAsString())
                .doesNotContain("publicKeyCose")
                .doesNotContain("public_key")
                .doesNotContain("cose");

        // A new options call excludes the active credential.
        Map<String, Object> secondOptions = registrationOptions(admin);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> excluded = (List<Map<String, Object>>) secondOptions.get("excludeCredentials");
        assertThat(excluded).hasSize(1);
        assertThat(excluded.getFirst())
                .containsEntry("type", "public-key")
                .containsEntry("id", credentialB64)
                .containsEntry("transports", List.of("internal", "hybrid"));

        // Replaying the consumed registration payload fails and is audited.
        postJson("/api/v1/admin/mfa/passkeys/registration/verify", verifyBody, admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        assertThat(auditRowExists("MFA_PASSKEY_REGISTER", admin.userId(), "outcome", "invalid-challenge"))
                .isTrue();

        // Re-registering the same credential id while active is 409 CONFLICT.
        String replayChallenge = (String) secondOptions.get("challenge");
        byte[] replayClientData = WebAuthnTestFixtures.clientDataJson("webauthn.create",
                replayChallenge, ORIGIN);
        Map<String, Object> duplicateBody = registrationVerifyBody("Duplicate", credentialB64,
                credentialB64, replayClientData, WebAuthnTestFixtures.attestationObjectFor(ec, -7,
                        credentialId, RP_ID, UP | UV | AT, 0, null), List.of("internal"));
        postJson("/api/v1/admin/mfa/passkeys/registration/verify", duplicateBody, admin.accessToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("CONFLICT"));
        assertThat(auditRowExists("MFA_PASSKEY_REGISTER", admin.userId(), "outcome", "already-registered"))
                .isTrue();
        assertThat(activePasskeys(admin.userId())).isEqualTo(1);

        // RS256 registration with a non-zero AAGUID.
        KeyPair rsa = WebAuthnTestFixtures.rsa(2048);
        byte[] rsaCredentialId = new byte[32];
        for (int i = 0; i < rsaCredentialId.length; i++) {
            rsaCredentialId[i] = (byte) (0x30 + i);
        }
        String rsaCredentialB64 = WebAuthnTestFixtures.b64(rsaCredentialId);
        byte[] aaguidBytes = new byte[16];
        for (int i = 0; i < aaguidBytes.length; i++) {
            aaguidBytes[i] = (byte) (0x10 + i);
        }
        UUID expectedAaguid = WebAuthnCrypto.aaguidToUuid(aaguidBytes);
        Map<String, Object> rsaOptions = registrationOptions(admin);
        String rsaChallenge = (String) rsaOptions.get("challenge");
        byte[] rsaClientData = WebAuthnTestFixtures.clientDataJson("webauthn.create", rsaChallenge, ORIGIN);
        byte[] rsaAttestation = WebAuthnTestFixtures.attestationObjectFor(rsa, -257,
                rsaCredentialId, RP_ID, UP | UV | AT, 3, aaguidBytes);
        MvcResult rsaResult = postJson("/api/v1/admin/mfa/passkeys/registration/verify",
                registrationVerifyBody("Security key", rsaCredentialB64, rsaCredentialB64,
                        rsaClientData, rsaAttestation, List.of("usb")), admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.credentialId").value(rsaCredentialB64))
                .andExpect(jsonPath("$.transports[0]").value("usb"))
                .andExpect(jsonPath("$.aaguid").value(expectedAaguid.toString()))
                .andExpect(jsonPath("$.signCount").value(3))
                .andReturn();
        UUID secondPasskeyId = UUID.fromString(objectMapper.readTree(
                rsaResult.getResponse().getContentAsString()).path("id").asText());
        assertThat(secondPasskeyId).isNotEqualTo(firstPasskeyId);
        assertThat(activePasskeys(admin.userId())).isEqualTo(2);
        getWithAuth("/api/v1/admin/mfa/status", admin.accessToken())
                .andExpect(jsonPath("$.passkeyCount").value(2));
        getWithAuth("/api/v1/admin/mfa/passkeys", admin.accessToken())
                .andExpect(jsonPath("$.items.length()").value(2));

        // Step-up options list both active credentials and bind the challenge to actor/purpose/session.
        Map<String, Object> stepUpOptions = stepUpOptions(admin, "ROLE_CHANGE");
        String stepUpChallenge = (String) stepUpOptions.get("challenge");
        assertThat(stepUpChallenge).matches("[A-Za-z0-9_-]{43}").isNotEqualTo(rsaChallenge);
        assertThat(stepUpOptions.get("rpId")).isEqualTo(RP_ID);
        assertThat(((Number) stepUpOptions.get("timeout")).longValue()).isEqualTo(300_000L);
        assertThat(stepUpOptions.get("userVerification")).isEqualTo("required");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> allowCredentials =
                (List<Map<String, Object>>) stepUpOptions.get("allowCredentials");
        assertThat(allowCredentials).hasSize(2);
        assertThat(allowCredentials.get(0))
                .containsEntry("type", "public-key")
                .containsEntry("id", credentialB64)
                .containsEntry("transports", List.of("internal", "hybrid"));
        assertThat(allowCredentials.get(1))
                .containsEntry("id", rsaCredentialB64)
                .containsEntry("transports", List.of("usb"));
        Map<String, Object> stepChallengeRow = jdbcTemplate.queryForMap("""
                SELECT purpose, step_up_purpose, session_binding
                FROM admin_webauthn_challenges WHERE challenge = ?
                """, stepUpChallenge);
        assertThat(stepChallengeRow.get("purpose")).isEqualTo("STEP_UP");
        assertThat(stepChallengeRow.get("step_up_purpose")).isEqualTo("ROLE_CHANGE");
        assertThat(stepChallengeRow.get("session_binding")).isEqualTo(expectedBinding);

        // ES256 assertion with raw 64-byte r||s signature, matching userHandle and signCount 1.
        byte[] userHandle = WebAuthnCrypto.uuidBytes(admin.userId());
        Map<String, Object> esAssertion = signedAssertion("ROLE_CHANGE", stepUpChallenge, ec, -7,
                credentialId, UP | UV, 1, userHandle, false);
        MvcResult stepUpResult = postJson("/api/v1/admin/step-up/passkey/verify", esAssertion,
                admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.purpose").value("ROLE_CHANGE"))
                .andExpect(jsonPath("$.mfaRequired").value(true))
                .andExpect(jsonPath("$.method").value("passkey"))
                .andReturn();
        JsonNode stepUpBody = objectMapper.readTree(stepUpResult.getResponse().getContentAsString());
        String stepUpToken = stepUpBody.path("token").asText();
        assertThat(stepUpToken).hasSize(43);
        assertThat(Instant.parse(stepUpBody.path("expiresAt").asText())).isAfter(Instant.now());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT token_hash FROM admin_step_up_tokens WHERE actor_id = ?
                ORDER BY issued_at DESC LIMIT 1
                """, String.class, admin.userId())).isEqualTo(sha256(stepUpToken)).isNotEqualTo(stepUpToken);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT session_binding FROM admin_step_up_tokens WHERE token_hash = ?
                """, String.class, sha256(stepUpToken))).isEqualTo(expectedBinding);
        Map<String, Object> usedCredential = jdbcTemplate.queryForMap("""
                SELECT sign_count, last_used_at FROM admin_webauthn_credentials WHERE id = ?
                """, firstPasskeyId);
        assertThat(((Number) usedCredential.get("sign_count")).longValue()).isEqualTo(1L);
        assertThat(usedCredential.get("last_used_at")).isNotNull();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT detail::text FROM admin_audit_log
                WHERE action = 'STEP_UP_ISSUED' AND actor_id = ? ORDER BY id DESC LIMIT 1
                """, String.class, admin.userId()))
                .contains("\"method\": \"passkey\"")
                .contains("\"purpose\": \"ROLE_CHANGE\"")
                .contains("\"mfa\": true")
                .doesNotContain(stepUpToken);

        // The passkey-issued token is accepted once on a step-up-protected endpoint, then burned.
        patchWithAuthAndStepUp("/api/v1/admin/users/" + target.userId() + "/role",
                Map.of("role", "AUDITOR", "reason", "passkey step-up probe"),
                admin.accessToken(), stepUpToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("AUDITOR"));
        patchWithAuthAndStepUp("/api/v1/admin/users/" + target.userId() + "/role",
                Map.of("role", "SUPPORT", "reason", "passkey token replay probe"),
                admin.accessToken(), stepUpToken)
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.error.code").value("STEP_UP_REQUIRED"));

        // Replaying the assertion fails on the consumed challenge and audits STEP_UP_FAILED.
        postJson("/api/v1/admin/step-up/passkey/verify", esAssertion, admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MFA_CODE_INVALID"));
        assertThat(auditRowExists("STEP_UP_FAILED", admin.userId(), "reason", "invalid-challenge"))
                .isTrue();

        // Signature-counter clone: stored 1, new 1 -> rejected; no token or counter change.
        int tokensBeforeClone = stepUpTokenCount(admin.userId());
        String cloneChallenge = (String) stepUpOptions(admin, "ROLE_CHANGE").get("challenge");
        Map<String, Object> cloneAssertion = signedAssertion("ROLE_CHANGE", cloneChallenge, ec, -7,
                credentialId, UP | UV, 1, null, true);
        postJson("/api/v1/admin/step-up/passkey/verify", cloneAssertion, admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MFA_CODE_INVALID"));
        assertThat(auditRowExists("STEP_UP_FAILED", admin.userId(), "reason", "sign-count")).isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT sign_count FROM admin_webauthn_credentials WHERE id = ?",
                Long.class, firstPasskeyId)).isEqualTo(1L);
        assertThat(stepUpTokenCount(admin.userId())).isEqualTo(tokensBeforeClone);

        // Stored 1, new 2 with DER signature -> accepted.
        String derChallenge = (String) stepUpOptions(admin, "ROLE_CHANGE").get("challenge");
        Map<String, Object> derAssertion = signedAssertion("ROLE_CHANGE", derChallenge, ec, -7,
                credentialId, UP | UV, 2, null, false);
        postJson("/api/v1/admin/step-up/passkey/verify", derAssertion, admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.method").value("passkey"))
                .andExpect(jsonPath("$.purpose").value("ROLE_CHANGE"))
                .andExpect(jsonPath("$.mfaRequired").value(true));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT sign_count FROM admin_webauthn_credentials WHERE id = ?",
                Long.class, firstPasskeyId)).isEqualTo(2L);

        // RS256 assertion for another purpose (stored 3, new 4).
        String rsaChallengeForStepUp = (String) stepUpOptions(admin, "E2EE_ADMIN").get("challenge");
        Map<String, Object> rsaAssertion = signedAssertion("E2EE_ADMIN", rsaChallengeForStepUp, rsa, -257,
                rsaCredentialId, UP | UV, 4, null, false);
        postJson("/api/v1/admin/step-up/passkey/verify", rsaAssertion, admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.purpose").value("E2EE_ADMIN"))
                .andExpect(jsonPath("$.method").value("passkey"))
                .andExpect(jsonPath("$.mfaRequired").value(true));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT sign_count FROM admin_webauthn_credentials WHERE id = ?",
                Long.class, secondPasskeyId)).isEqualTo(4L);

        // Purpose binding: a CONTENT_REVEAL challenge cannot be spent for ROLE_CHANGE, and
        // the mismatched attempt does not burn it; the right purpose succeeds afterwards.
        String boundChallenge = (String) stepUpOptions(admin, "CONTENT_REVEAL").get("challenge");
        Map<String, Object> wrongPurposeAssertion = signedAssertion("ROLE_CHANGE", boundChallenge, ec, -7,
                credentialId, UP | UV, 3, null, false);
        postJson("/api/v1/admin/step-up/passkey/verify", wrongPurposeAssertion, admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MFA_CODE_INVALID"));
        assertThat(auditRowExists("STEP_UP_FAILED", admin.userId(), "reason", "invalid-challenge")).isTrue();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT consumed_at FROM admin_webauthn_challenges WHERE challenge = ?
                """, Object.class, boundChallenge)).isNull();
        Map<String, Object> rightPurposeAssertion = signedAssertion("CONTENT_REVEAL", boundChallenge, ec, -7,
                credentialId, UP | UV, 3, null, false);
        postJson("/api/v1/admin/step-up/passkey/verify", rightPurposeAssertion, admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.purpose").value("CONTENT_REVEAL"))
                .andExpect(jsonPath("$.method").value("passkey"));

        // Origin, RP ID hash, UV flag, signature and unknown-credential failures are audited.
        String evilOriginChallenge = (String) stepUpOptions(admin, "ROLE_CHANGE").get("challenge");
        byte[] evilAuthData = WebAuthnTestFixtures.assertionAuthData(RP_ID, UP | UV, 4);
        byte[] evilClientData = WebAuthnTestFixtures.clientDataJson("webauthn.get",
                evilOriginChallenge, "https://evil.example.com");
        byte[] evilSignature = WebAuthnTestFixtures.signEs256Raw(ec, evilAuthData, evilClientData);
        postJson("/api/v1/admin/step-up/passkey/verify",
                stepUpVerifyBody("ROLE_CHANGE", credentialId, evilClientData, evilAuthData, evilSignature, null),
                admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MFA_CODE_INVALID"));
        assertThat(auditRowExists("STEP_UP_FAILED", admin.userId(), "reason", "invalid-origin")).isTrue();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT consumed_at FROM admin_webauthn_challenges WHERE challenge = ?
                """, Object.class, evilOriginChallenge)).isNotNull();

        String rpChallenge = (String) stepUpOptions(admin, "ROLE_CHANGE").get("challenge");
        byte[] rpAuthData = WebAuthnTestFixtures.assertionAuthData("other.example.com", UP | UV, 4);
        byte[] rpClientData = WebAuthnTestFixtures.clientDataJson("webauthn.get", rpChallenge, ORIGIN);
        byte[] rpSignature = WebAuthnTestFixtures.signEs256Raw(ec, rpAuthData, rpClientData);
        postJson("/api/v1/admin/step-up/passkey/verify",
                stepUpVerifyBody("ROLE_CHANGE", credentialId, rpClientData, rpAuthData, rpSignature, null),
                admin.accessToken())
                .andExpect(status().isBadRequest());
        assertThat(auditRowExists("STEP_UP_FAILED", admin.userId(), "reason", "invalid-rp-id-hash")).isTrue();

        String uvChallenge = (String) stepUpOptions(admin, "ROLE_CHANGE").get("challenge");
        Map<String, Object> noUvAssertion = signedAssertion("ROLE_CHANGE", uvChallenge, ec, -7,
                credentialId, UP, 4, null, false);
        postJson("/api/v1/admin/step-up/passkey/verify", noUvAssertion, admin.accessToken())
                .andExpect(status().isBadRequest());
        assertThat(auditRowExists("STEP_UP_FAILED", admin.userId(), "reason", "user-verification-required"))
                .isTrue();

        String badSigChallenge = (String) stepUpOptions(admin, "ROLE_CHANGE").get("challenge");
        Map<String, Object> badSigAssertion = signedAssertion("ROLE_CHANGE", badSigChallenge, ec, -7,
                credentialId, UP | UV, 4, null, false);
        byte[] signature = java.util.Base64.getUrlDecoder().decode(
                (String) ((Map<?, ?>) ((Map<?, ?>) badSigAssertion.get("credential")).get("response"))
                        .get("signature"));
        signature[signature.length - 1] ^= 0x01;
        @SuppressWarnings("unchecked")
        Map<String, Object> badSigResponse = (Map<String, Object>) ((Map<String, Object>)
                badSigAssertion.get("credential")).get("response");
        badSigResponse.put("signature", WebAuthnTestFixtures.b64(signature));
        postJson("/api/v1/admin/step-up/passkey/verify", badSigAssertion, admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MFA_CODE_INVALID"));
        assertThat(auditRowExists("STEP_UP_FAILED", admin.userId(), "reason", "invalid-signature")).isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT sign_count FROM admin_webauthn_credentials WHERE id = ?",
                Long.class, firstPasskeyId)).isEqualTo(3L);

        String unknownChallenge = (String) stepUpOptions(admin, "ROLE_CHANGE").get("challenge");
        byte[] unknownCredentialId = new byte[16];
        java.util.Arrays.fill(unknownCredentialId, (byte) 0x5A);
        Map<String, Object> unknownAssertion = signedAssertion("ROLE_CHANGE", unknownChallenge, ec, -7,
                unknownCredentialId, UP | UV, 99, null, false);
        postJson("/api/v1/admin/step-up/passkey/verify", unknownAssertion, admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MFA_CODE_INVALID"));
        assertThat(auditRowExists("STEP_UP_FAILED", admin.userId(), "reason", "unknown-credential")).isTrue();
    }

    // --------------------------------------------------------------- revocation

    @Test
    void passkeyRevocationRequiresPasswordAndOwnerAndSupportsReEnrollment() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered otherAdmin = registerAdmin(ItPhoneRanges.nextPhone(getClass()));
        KeyPair ec = WebAuthnTestFixtures.ecP256();
        byte[] credentialId = new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
        JsonNode registered = enrollPasskey(admin, ec, -7, credentialId, "Laptop", List.of("internal"),
                0, null);
        UUID passkeyId = UUID.fromString(registered.path("id").asText());

        // Unknown id and another actor's passkey answer 404.
        deletePasskey(admin, UUID.randomUUID(), "secret123")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
        assertThat(auditRowExists("MFA_PASSKEY_REVOKE", admin.userId(), "outcome", "not-found")).isTrue();
        deletePasskey(otherAdmin, passkeyId, "secret123")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT revoked_at IS NULL FROM admin_webauthn_credentials WHERE id = ?",
                Boolean.class, passkeyId)).isTrue();

        // Wrong password is 401 and leaves the credential active; blank password fails validation.
        deletePasskey(admin, passkeyId, "wrong-password")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("WRONG_PASSWORD"));
        assertThat(auditRowExists("MFA_PASSKEY_REVOKE", admin.userId(), "outcome", "invalid-password"))
                .isTrue();
        deletePasskey(admin, passkeyId, "  ")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT revoked_at IS NULL FROM admin_webauthn_credentials WHERE id = ?",
                Boolean.class, passkeyId)).isTrue();

        // Correct password soft-revokes; list/status reflect it and audit records only the row id.
        deletePasskey(admin, passkeyId, "secret123")
                .andExpect(status().isNoContent())
                .andExpect(header().string("Cache-Control", "no-store"));
        Map<String, Object> revoked = jdbcTemplate.queryForMap("""
                SELECT revoked_at, revoked_by FROM admin_webauthn_credentials WHERE id = ?
                """, passkeyId);
        assertThat(revoked.get("revoked_at")).isNotNull();
        assertThat(revoked.get("revoked_by")).isEqualTo(admin.userId());
        Map<String, Object> revokeAudit = jdbcTemplate.queryForMap("""
                SELECT detail::text AS detail FROM admin_audit_log
                WHERE action = 'MFA_PASSKEY_REVOKED' AND actor_id = ? ORDER BY id DESC LIMIT 1
                """, admin.userId());
        assertThat((String) revokeAudit.get("detail"))
                .contains(passkeyId.toString())
                .doesNotContain("secret123");
        getWithAuth("/api/v1/admin/mfa/passkeys", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
        getWithAuth("/api/v1/admin/mfa/status", admin.accessToken())
                .andExpect(jsonPath("$.passkeyCount").value(0));
        postJson("/api/v1/admin/step-up/passkey/options", Map.of("purpose", "ROLE_CHANGE"),
                admin.accessToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("MFA_NOT_ENROLLED"));

        // A revoked credential cannot be used even against a freshly planted challenge.
        String tokenId = jwtService.parseAccessTokenClaims(admin.accessToken()).tokenId();
        String manualChallenge = WebAuthnTestFixtures.b64(new byte[]{9, 8, 7, 6, 5, 4, 3, 2, 1, 0,
                1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23});
        jdbcTemplate.update("""
                INSERT INTO admin_webauthn_challenges
                    (id, user_id, purpose, challenge, step_up_purpose, session_binding, expires_at, created_at)
                VALUES (?, ?, 'STEP_UP', ?, 'ROLE_CHANGE', ?, now() + interval '5 minutes', now())
                """, UUID.randomUUID(), admin.userId(), manualChallenge, "jti:" + tokenId);
        Map<String, Object> revokedAssertion = signedAssertion("ROLE_CHANGE", manualChallenge, ec, -7,
                credentialId, UP | UV, 1, null, false);
        postJson("/api/v1/admin/step-up/passkey/verify", revokedAssertion, admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MFA_CODE_INVALID"));
        assertThat(auditRowExists("STEP_UP_FAILED", admin.userId(), "reason", "unknown-credential"))
                .isTrue();

        // A fresh registration ceremony for the same authenticator re-activates the row.
        JsonNode reRegistered = enrollPasskey(admin, ec, -7, credentialId, "Laptop again",
                List.of("internal"), 0, null);
        assertThat(UUID.fromString(reRegistered.path("id").asText())).isEqualTo(passkeyId);
        Map<String, Object> reactivated = jdbcTemplate.queryForMap("""
                SELECT revoked_at, revoked_by, label, sign_count, last_used_at
                FROM admin_webauthn_credentials WHERE id = ?
                """, passkeyId);
        assertThat(reactivated.get("revoked_at")).isNull();
        assertThat(reactivated.get("revoked_by")).isNull();
        assertThat(reactivated.get("label")).isEqualTo("Laptop again");
        assertThat(((Number) reactivated.get("sign_count")).longValue()).isZero();
        assertThat(reactivated.get("last_used_at")).isNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM admin_webauthn_credentials WHERE user_id = ?",
                Integer.class, admin.userId())).isOne();
        assertThat(auditRowExists("MFA_PASSKEY_REGISTERED", admin.userId(), "outcome", null)).isTrue();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT detail->>'reactivated' FROM admin_audit_log
                WHERE action = 'MFA_PASSKEY_REGISTERED' AND actor_id = ? ORDER BY id DESC LIMIT 1
                """, String.class, admin.userId())).isEqualTo("true");

        // The re-activated passkey works for step-up again.
        String stepChallenge = (String) stepUpOptions(admin, "ROLE_CHANGE").get("challenge");
        postJson("/api/v1/admin/step-up/passkey/verify",
                signedAssertion("ROLE_CHANGE", stepChallenge, ec, -7, credentialId, UP | UV, 1, null, false),
                admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.method").value("passkey"));
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'MFA_PASSKEY_REVOKED' AND actor_id = ?
                """, Integer.class, admin.userId())).isOne();
    }

    // ------------------------------------------------------------ RBAC + input

    @Test
    void passkeyEndpointsAreStaffSelfServiceAndValidateInputs() throws Exception {
        Registered plain = register(ItPhoneRanges.nextPhone(getClass()));
        List<String> staffPaths = List.of(
                "/api/v1/admin/mfa/passkeys/registration/options",
                "/api/v1/admin/mfa/passkeys/registration/verify",
                "/api/v1/admin/mfa/passkeys",
                "/api/v1/admin/step-up/passkey/options",
                "/api/v1/admin/step-up/passkey/verify");
        postJson("/api/v1/admin/mfa/passkeys/registration/options", Map.of(), plain.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        getWithAuth("/api/v1/admin/mfa/passkeys", plain.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        deletePasskey(plain, UUID.randomUUID(), "secret123")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        postJson("/api/v1/admin/step-up/passkey/options", Map.of("purpose", "ROLE_CHANGE"),
                plain.accessToken())
                .andExpect(status().isForbidden());
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/admin/mfa/passkeys"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
        mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/admin/step-up/passkey/options")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"purpose\":\"ROLE_CHANGE\"}"))
                .andExpect(status().isUnauthorized());
        assertThat(staffPaths).hasSize(5);

        // AUDITOR, SUPPORT and MODERATOR are all staff for MFA self-service; AUDITOR can
        // enroll and use a passkey for step-up even though role-gated ADMIN routes stay closed.
        for (String role : new String[]{"AUDITOR", "SUPPORT", "MODERATOR"}) {
            Registered staff = register(ItPhoneRanges.nextPhone(getClass()));
            jdbcTemplate.update("UPDATE users SET role = ? WHERE id = ?", role, staff.userId());
            getWithAuth("/api/v1/admin/mfa/status", staff.accessToken())
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.passkeyCount").value(0));
            getWithAuth("/api/v1/admin/mfa/passkeys", staff.accessToken())
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items").isEmpty());
            assertThat(registrationOptions(staff).get("challenge")).isNotNull();
            postJson("/api/v1/admin/step-up/passkey/options", Map.of("purpose", "ROLE_CHANGE"),
                    staff.accessToken())
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error.code").value("MFA_NOT_ENROLLED"));
            deletePasskey(staff, UUID.randomUUID(), "secret123")
                    .andExpect(status().isNotFound());
            if ("AUDITOR".equals(role)) {
                KeyPair ec = WebAuthnTestFixtures.ecP256();
                byte[] credId = new byte[]{7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7};
                enrollPasskey(staff, ec, -7, credId, "Auditor key", List.of("internal"), 0, null);
                String challenge = (String) stepUpOptions(staff, "ROLE_CHANGE").get("challenge");
                postJson("/api/v1/admin/step-up/passkey/verify",
                        signedAssertion("ROLE_CHANGE", challenge, ec, -7, credId, UP | UV, 1, null, false),
                        staff.accessToken())
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.method").value("passkey"))
                        .andExpect(jsonPath("$.purpose").value("ROLE_CHANGE"));
            }
        }

        Registered admin = registerAdmin(ADMIN_PHONE);
        postJson("/api/v1/admin/step-up/passkey/options", Map.of("purpose", "NOT_A_PURPOSE"),
                admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        postJson("/api/v1/admin/step-up/passkey/verify",
                Map.of("purpose", "ROLE_CHANGE"), admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        KeyPair ec = WebAuthnTestFixtures.ecP256();
        byte[] credentialId = new byte[]{4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4};
        String credB64 = WebAuthnTestFixtures.b64(credentialId);

        // Label >100 and NUL labels fail validation and are audited.
        Map<String, Object> longLabelOptions = registrationOptions(admin);
        String longLabelChallenge = (String) longLabelOptions.get("challenge");
        byte[] longLabelClientData = WebAuthnTestFixtures.clientDataJson("webauthn.create",
                longLabelChallenge, ORIGIN);
        byte[] validAttestation = WebAuthnTestFixtures.attestationObjectFor(ec, -7, credentialId, RP_ID,
                UP | UV | AT, 0, null);
        postJson("/api/v1/admin/mfa/passkeys/registration/verify",
                registrationVerifyBody("x".repeat(101), credB64, credB64, longLabelClientData,
                        validAttestation, List.of("internal")), admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        assertThat(auditRowExists("MFA_PASSKEY_REGISTER", admin.userId(), "outcome", "label-too-long"))
                .isTrue();
        Map<String, Object> nulLabelOptions = registrationOptions(admin);
        postJson("/api/v1/admin/mfa/passkeys/registration/verify",
                registrationVerifyBody("Bad\u0000Label", credB64, credB64,
                        WebAuthnTestFixtures.clientDataJson("webauthn.create",
                                (String) nulLabelOptions.get("challenge"), ORIGIN),
                        validAttestation, List.of("internal")), admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        assertThat(auditRowExists("MFA_PASSKEY_REGISTER", admin.userId(), "outcome", "label-invalid"))
                .isTrue();

        // Registration payload validation failures are all 400 and audited with a reason.
        String mismatchChallenge = (String) registrationOptions(admin).get("challenge");
        byte[] mismatchClientData = WebAuthnTestFixtures.clientDataJson("webauthn.create",
                mismatchChallenge, ORIGIN);
        Map<String, Object> mismatch = registrationVerifyBody("Label", credB64,
                WebAuthnTestFixtures.b64(new byte[]{1, 2, 3}), mismatchClientData, validAttestation,
                List.of("internal"));
        postJson("/api/v1/admin/mfa/passkeys/registration/verify", mismatch, admin.accessToken())
                .andExpect(status().isBadRequest());
        assertThat(auditRowExists("MFA_PASSKEY_REGISTER", admin.userId(), "outcome", "credential-id-mismatch"))
                .isTrue();

        for (String outcome : new String[]{"invalid-type", "malformed-request"}) {
            String challenge = (String) registrationOptions(admin).get("challenge");
            byte[] clientData = WebAuthnTestFixtures.clientDataJson("webauthn.create", challenge, ORIGIN);
            Map<String, Object> body = registrationVerifyBody("Label", credB64, credB64, clientData,
                    validAttestation, List.of("internal"));
            @SuppressWarnings("unchecked")
            Map<String, Object> credential = (Map<String, Object>) body.get("credential");
            if ("invalid-type".equals(outcome)) {
                credential.put("type", "password");
            } else {
                @SuppressWarnings("unchecked")
                Map<String, Object> response = (Map<String, Object>) credential.get("response");
                response.put("clientDataJSON", "not*valid*base64");
            }
            postJson("/api/v1/admin/mfa/passkeys/registration/verify", body, admin.accessToken())
                    .andExpect(status().isBadRequest());
            assertThat(auditRowExists("MFA_PASSKEY_REGISTER", admin.userId(), "outcome", outcome)).isTrue();
        }

        // packed attestation, unsupported algorithm, malformed CBOR and oversized payloads.
        String packedChallenge = (String) registrationOptions(admin).get("challenge");
        byte[] packedAuth = WebAuthnTestFixtures.registrationAuthData(RP_ID, UP | UV | AT, 0, null,
                credentialId, WebAuthnTestFixtures.coseKey(ec, -7));
        postJson("/api/v1/admin/mfa/passkeys/registration/verify",
                registrationVerifyBody("Label", credB64, credB64,
                        WebAuthnTestFixtures.clientDataJson("webauthn.create", packedChallenge, ORIGIN),
                        WebAuthnTestFixtures.attestationObject(packedAuth, "packed", Map.of()),
                        List.of("internal")), admin.accessToken())
                .andExpect(status().isBadRequest());
        assertThat(auditRowExists("MFA_PASSKEY_REGISTER", admin.userId(), "outcome", "unsupported-attestation"))
                .isTrue();

        String algChallenge = (String) registrationOptions(admin).get("challenge");
        Map<Object, Object> edCose = new LinkedHashMap<>();
        edCose.put(1L, 1L);
        edCose.put(3L, -8L);
        byte[] edAuth = WebAuthnTestFixtures.registrationAuthData(RP_ID, UP | UV | AT, 0, null,
                credentialId, WebAuthnTestFixtures.cbor(edCose));
        postJson("/api/v1/admin/mfa/passkeys/registration/verify",
                registrationVerifyBody("Label", credB64, credB64,
                        WebAuthnTestFixtures.clientDataJson("webauthn.create", algChallenge, ORIGIN),
                        WebAuthnTestFixtures.attestationObjectNone(edAuth), List.of("internal")),
                admin.accessToken())
                .andExpect(status().isBadRequest());
        assertThat(auditRowExists("MFA_PASSKEY_REGISTER", admin.userId(), "outcome", "unsupported-algorithm"))
                .isTrue();

        String cborChallenge = (String) registrationOptions(admin).get("challenge");
        postJson("/api/v1/admin/mfa/passkeys/registration/verify",
                registrationVerifyBody("Label", credB64, credB64,
                        WebAuthnTestFixtures.clientDataJson("webauthn.create", cborChallenge, ORIGIN),
                        new byte[]{0x18}, List.of("internal")), admin.accessToken())
                .andExpect(status().isBadRequest());
        assertThat(auditRowExists("MFA_PASSKEY_REGISTER", admin.userId(), "outcome", "malformed-cbor"))
                .isTrue();

        String oversizedChallenge = (String) registrationOptions(admin).get("challenge");
        byte[] oversizedAttestation = new byte[WebAuthnCrypto.MAX_ATTESTATION_BYTES + 1];
        // Base64url of 64 KiB + 1 fits the DTO bound (<= 90000 chars) and fails decoded-size checks.
        postJson("/api/v1/admin/mfa/passkeys/registration/verify",
                registrationVerifyBody("Label", credB64, credB64,
                        WebAuthnTestFixtures.clientDataJson("webauthn.create", oversizedChallenge, ORIGIN),
                        oversizedAttestation, List.of("internal")), admin.accessToken())
                .andExpect(status().isBadRequest());
        assertThat(auditRowExists("MFA_PASSKEY_REGISTER", admin.userId(), "outcome", "payload-too-large"))
                .isTrue();

        // Wrong origin burns the challenge; session binding requires the same access token.
        String originChallenge = (String) registrationOptions(admin).get("challenge");
        postJson("/api/v1/admin/mfa/passkeys/registration/verify",
                registrationVerifyBody("Label", credB64, credB64,
                        WebAuthnTestFixtures.clientDataJson("webauthn.create", originChallenge,
                                "https://evil.example.com"),
                        validAttestation, List.of("internal")), admin.accessToken())
                .andExpect(status().isBadRequest());
        assertThat(auditRowExists("MFA_PASSKEY_REGISTER", admin.userId(), "outcome", "invalid-origin"))
                .isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT consumed_at FROM admin_webauthn_challenges WHERE challenge = ?",
                Object.class, originChallenge)).isNotNull();

        Map<String, Object> sessionOptions = registrationOptions(admin);
        String sessionChallenge = (String) sessionOptions.get("challenge");
        String phone = jdbcTemplate.queryForObject("SELECT phone FROM users WHERE id = ?",
                String.class, admin.userId());
        Registered secondSession = login(phone);
        byte[] sessionClientData = WebAuthnTestFixtures.clientDataJson("webauthn.create",
                sessionChallenge, ORIGIN);
        Map<String, Object> sessionBody = registrationVerifyBody("Label", credB64, credB64,
                sessionClientData, validAttestation, List.of("internal"));
        postJson("/api/v1/admin/mfa/passkeys/registration/verify", sessionBody, secondSession.accessToken())
                .andExpect(status().isBadRequest());
        assertThat(auditRowExists("MFA_PASSKEY_REGISTER", admin.userId(), "outcome", "invalid-challenge"))
                .isTrue();
        // Mismatched session did not consume the challenge; the original token can still use it.
        postJson("/api/v1/admin/mfa/passkeys/registration/verify", sessionBody, admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.label").value("Label"));

        // Expired registration challenge is rejected.
        String expiredOptionsChallenge = (String) registrationOptions(admin).get("challenge");
        jdbcTemplate.update("""
                UPDATE admin_webauthn_challenges
                SET created_at = now() - interval '10 minutes', expires_at = now() - interval '1 second'
                WHERE challenge = ?
                """, expiredOptionsChallenge);
        byte[] expiredCredId = new byte[]{6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 6};
        String expiredCredB64 = WebAuthnTestFixtures.b64(expiredCredId);
        postJson("/api/v1/admin/mfa/passkeys/registration/verify",
                registrationVerifyBody("Expired", expiredCredB64, expiredCredB64,
                        WebAuthnTestFixtures.clientDataJson("webauthn.create", expiredOptionsChallenge, ORIGIN),
                        WebAuthnTestFixtures.attestationObjectFor(ec, -7, expiredCredId, RP_ID,
                                UP | UV | AT, 0, null), List.of("internal")), admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }

    // ------------------------------------------------------- password + TOTP

    @Test
    void passwordAndTotpStepUpStayUnchangedAlongsidePasskey() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        KeyPair ec = WebAuthnTestFixtures.ecP256();
        byte[] credentialId = new byte[]{2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2};
        enrollPasskey(admin, ec, -7, credentialId, "Passkey", List.of("internal"), 0, null);

        // Passkey-only staff (no TOTP) can still use the unchanged password-only path.
        MvcResult passwordOnly = postJson("/api/v1/admin/step-up",
                Map.of("purpose", "ROLE_CHANGE", "password", "secret123"), admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfaRequired").value(false))
                .andExpect(jsonPath("$.method").value("password"))
                .andReturn();
        assertThat(objectMapper.readTree(passwordOnly.getResponse().getContentAsString())
                .path("token").asText()).hasSize(43);
        postJson("/api/v1/admin/step-up",
                Map.of("purpose", "ROLE_CHANGE", "password", "wrong-password"), admin.accessToken())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("WRONG_PASSWORD"));

        // Confirming TOTP keeps the password path gated by TOTP/recovery codes.
        MvcResult setup = postJson("/api/v1/admin/mfa/totp/setup", Map.of(), admin.accessToken())
                .andExpect(status().isOk()).andReturn();
        String secret = objectMapper.readTree(setup.getResponse().getContentAsString()).path("secret").asText();
        long step = TotpCodec.currentStep(Instant.now().getEpochSecond());
        postJson("/api/v1/admin/mfa/totp/confirm",
                Map.of("code", TotpCodec.codeAt(secret, step)), admin.accessToken())
                .andExpect(status().isOk());
        postJson("/api/v1/admin/step-up",
                Map.of("purpose", "ROLE_CHANGE", "password", "secret123"), admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MFA_CODE_INVALID"));
        postJson("/api/v1/admin/step-up", Map.of("purpose", "ROLE_CHANGE", "password", "secret123",
                        "totpCode", TotpCodec.codeAt(secret, step + 1)), admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfaRequired").value(true))
                .andExpect(jsonPath("$.method").value("password"));

        // The passkey path remains an alternative fresh-auth route while TOTP is confirmed.
        String challenge = (String) stepUpOptions(admin, "ROLE_CHANGE").get("challenge");
        postJson("/api/v1/admin/step-up/passkey/verify",
                signedAssertion("ROLE_CHANGE", challenge, ec, -7, credentialId, UP | UV, 1, null, false),
                admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfaRequired").value(true))
                .andExpect(jsonPath("$.method").value("passkey"));
        getWithAuth("/api/v1/admin/mfa/status", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enrolled").value(true))
                .andExpect(jsonPath("$.confirmed").value(true))
                .andExpect(jsonPath("$.recoveryCodesRemaining").value(10))
                .andExpect(jsonPath("$.passkeyCount").value(1));
    }

    // ----------------------------------------------------------------- helpers

    private Map<String, Object> registrationOptions(Registered actor) throws Exception {
        MvcResult result = postJson("/api/v1/admin/mfa/passkeys/registration/options", Map.of(),
                actor.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();
        return objectMapper.readValue(result.getResponse().getContentAsString(),
                objectMapper.getTypeFactory().constructMapType(LinkedHashMap.class, String.class, Object.class));
    }

    private JsonNode enrollPasskey(Registered actor, KeyPair keyPair, int algorithm, byte[] credentialId,
                                   String label, List<String> transports, long signCount, byte[] aaguid)
            throws Exception {
        String challenge = (String) registrationOptions(actor).get("challenge");
        String credentialB64 = WebAuthnTestFixtures.b64(credentialId);
        byte[] clientData = WebAuthnTestFixtures.clientDataJson("webauthn.create", challenge, ORIGIN);
        byte[] attestation = WebAuthnTestFixtures.attestationObjectFor(keyPair, algorithm, credentialId,
                RP_ID, UP | UV | AT, signCount, aaguid);
        MvcResult result = postJson("/api/v1/admin/mfa/passkeys/registration/verify",
                registrationVerifyBody(label, credentialB64, credentialB64, clientData, attestation, transports),
                actor.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private Map<String, Object> stepUpOptions(Registered actor, String purpose) throws Exception {
        MvcResult result = postJson("/api/v1/admin/step-up/passkey/options", Map.of("purpose", purpose),
                actor.accessToken())
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();
        return objectMapper.readValue(result.getResponse().getContentAsString(),
                objectMapper.getTypeFactory().constructMapType(LinkedHashMap.class, String.class, Object.class));
    }

    private static Map<String, Object> registrationVerifyBody(String label, String credentialIdB64,
                                                              String rawIdB64, byte[] clientData,
                                                              byte[] attestation, List<String> transports) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("clientDataJSON", WebAuthnTestFixtures.b64(clientData));
        response.put("attestationObject", WebAuthnTestFixtures.b64(attestation));
        if (transports != null) {
            response.put("transports", transports);
        }
        Map<String, Object> credential = new LinkedHashMap<>();
        credential.put("id", credentialIdB64);
        credential.put("rawId", rawIdB64);
        credential.put("type", "public-key");
        credential.put("response", response);
        Map<String, Object> body = new LinkedHashMap<>();
        if (label != null) {
            body.put("label", label);
        }
        body.put("credential", credential);
        return body;
    }

    private static Map<String, Object> stepUpVerifyBody(String purpose, byte[] credentialId,
                                                        byte[] clientData, byte[] authenticatorData,
                                                        byte[] signature, byte[] userHandle) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("clientDataJSON", WebAuthnTestFixtures.b64(clientData));
        response.put("authenticatorData", WebAuthnTestFixtures.b64(authenticatorData));
        response.put("signature", WebAuthnTestFixtures.b64(signature));
        if (userHandle != null) {
            response.put("userHandle", WebAuthnTestFixtures.b64(userHandle));
        }
        Map<String, Object> credential = new LinkedHashMap<>();
        credential.put("id", WebAuthnTestFixtures.b64(credentialId));
        credential.put("rawId", WebAuthnTestFixtures.b64(credentialId));
        credential.put("type", "public-key");
        credential.put("response", response);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("purpose", purpose);
        body.put("credential", credential);
        return body;
    }

    private static Map<String, Object> signedAssertion(String purpose, String challenge, KeyPair keyPair,
                                                       int algorithm, byte[] credentialId, int flags,
                                                       long signCount, byte[] userHandle, boolean forceDer)
            throws Exception {
        byte[] authData = WebAuthnTestFixtures.assertionAuthData(RP_ID, flags, signCount);
        byte[] clientData = WebAuthnTestFixtures.clientDataJson("webauthn.get", challenge, ORIGIN);
        byte[] signature;
        if (algorithm == -7) {
            signature = forceDer ? WebAuthnTestFixtures.signEs256Der(keyPair, authData, clientData)
                    : WebAuthnTestFixtures.signEs256Raw(keyPair, authData, clientData);
        } else {
            signature = WebAuthnTestFixtures.signRs256(keyPair, authData, clientData);
        }
        return stepUpVerifyBody(purpose, credentialId, clientData, authData, signature, userHandle);
    }

    private ResultActions deletePasskey(Registered actor, UUID passkeyId, String password) throws Exception {
        return mockMvc.perform(MockMvcRequestBuilders.delete("/api/v1/admin/mfa/passkeys/" + passkeyId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + actor.accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("password", password))));
    }

    private int activePasskeys(UUID userId) {
        Integer count = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_webauthn_credentials
                WHERE user_id = ? AND revoked_at IS NULL
                """, Integer.class, userId);
        return count == null ? 0 : count;
    }

    private int stepUpTokenCount(UUID actorId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM admin_step_up_tokens WHERE actor_id = ?", Integer.class, actorId);
        return count == null ? 0 : count;
    }

    private boolean auditRowExists(String action, UUID actorId, String detailKey, String detailValue) {
        Integer count;
        if (detailValue == null) {
            count = jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM admin_audit_log
                    WHERE action = ? AND actor_id = ? AND reason IS NULL
                    """, Integer.class, action, actorId);
        } else {
            count = jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM admin_audit_log
                    WHERE action = ? AND actor_id = ? AND detail->>? = ?
                    """, Integer.class, action, actorId, detailKey, detailValue);
        }
        return count != null && count > 0;
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }
}
