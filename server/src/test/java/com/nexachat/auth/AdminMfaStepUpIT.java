package com.nexachat.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.admin.support.TotpCodec;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.auth.config.JwtAuthFilter;
import com.nexachat.auth.service.JwtService;
class AdminMfaStepUpIT extends SecurityITBase {

    @Autowired
    private AdminStepUpService stepUpService;
    @Autowired
    private JwtService jwtService;

    private ResultActions stepUp(Registered actor, String purpose, String password,
                                 String totpCode, String recoveryCode) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("purpose", purpose);
        body.put("password", password);
        if (totpCode != null) {
            body.put("totpCode", totpCode);
        }
        if (recoveryCode != null) {
            body.put("recoveryCode", recoveryCode);
        }
        return postJson("/api/v1/admin/step-up", body, actor.accessToken());
    }

    private String token(ResultActions actions) throws Exception {
        MvcResult result = actions.andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("token").asText();
    }

    @Test
    void roleChangeAndStaffSuspendValidationRefusalsDoNotBurnTheStepUpToken() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        String roleToken = adminStepUp(admin, "ROLE_CHANGE");

        // Missing target (404) is pre-validated before the step-up token is redeemed.
        patchWithAuthAndStepUp("/api/v1/admin/users/" + UUID.randomUUID() + "/role",
                Map.of("role", "AUDITOR", "reason", "missing target"), admin.accessToken(), roleToken)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"));
        // The unconsumed token still works for the real target.
        patchWithAuthAndStepUp("/api/v1/admin/users/" + target.userId() + "/role",
                Map.of("role", "AUDITOR", "reason", "real role change"), admin.accessToken(), roleToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("AUDITOR"));

        // Blank reason for a staff suspend is a 400 before the token is redeemed.
        String suspendToken = adminStepUp(admin, "USER_SUSPEND");
        postJson("/api/v1/admin/users/" + target.userId() + "/suspend",
                Map.of("reason", "   "), admin.accessToken(), withStepUp(suspendToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        postJson("/api/v1/admin/users/" + target.userId() + "/suspend",
                Map.of("reason", "real staff suspend"), admin.accessToken(), withStepUp(suspendToken))
                .andExpect(status().isNoContent());
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void totpEnrollmentStepUpReplayRecoveryAndDisableLifecycle() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));

        getWithAuth("/api/v1/admin/mfa/status", admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enrolled").value(false))
                .andExpect(jsonPath("$.confirmed").value(false))
                .andExpect(jsonPath("$.recoveryCodesRemaining").value(0));

        MvcResult setup = postJson("/api/v1/admin/mfa/totp/setup", Map.of(), admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .header().string("Cache-Control", "no-store"))
                .andReturn();
        JsonNode setupBody = objectMapper.readTree(setup.getResponse().getContentAsString());
        String secret = setupBody.path("secret").asText();
        assertThat(secret).matches("[A-Z2-7]{32}");
        assertThat(setupBody.path("otpauthUri").asText())
                .startsWith("otpauth://totp/")
                .contains("secret=" + secret)
                .contains("issuer=NexaChat%20Admin");
        String storedCiphertext = jdbcTemplate.queryForObject(
                "SELECT totp_secret FROM admin_mfa_credentials WHERE user_id = ?",
                String.class, admin.userId());
        assertThat(storedCiphertext).startsWith("v1:").doesNotContain(secret);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'MFA_TOTP_SETUP' AND actor_id = ? AND detail::text NOT LIKE ?
                """, Integer.class, admin.userId(), "%" + secret + "%")).isOne();

        getWithAuth("/api/v1/admin/mfa/status", admin.accessToken())
                .andExpect(jsonPath("$.enrolled").value(true))
                .andExpect(jsonPath("$.confirmed").value(false));

        // Invalid code is rejected and audited.
        postJson("/api/v1/admin/mfa/totp/confirm", Map.of("code", "abc"), admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MFA_CODE_INVALID"));
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'MFA_TOTP_CONFIRM' AND actor_id = ? AND detail->>'outcome' = 'invalid-code'
                """, Integer.class, admin.userId())).isOne();

        long step = TotpCodec.currentStep(Instant.now().getEpochSecond());
        String confirmCode = TotpCodec.codeAt(secret, step);
        MvcResult confirm = postJson("/api/v1/admin/mfa/totp/confirm",
                Map.of("code", confirmCode), admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .header().string("Cache-Control", "no-store"))
                .andReturn();
        List<String> recoveryCodes = objectMapper.readValue(
                objectMapper.readTree(confirm.getResponse().getContentAsString())
                        .path("recoveryCodes").toString(),
                objectMapper.getTypeFactory().constructCollectionType(List.class, String.class));
        assertThat(recoveryCodes).hasSize(10).allMatch(code -> code.matches("[A-Z2-9]{4}-[A-Z2-9]{4}"));
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_mfa_recovery_codes WHERE user_id = ? AND used_at IS NULL
                """, Integer.class, admin.userId())).isEqualTo(10);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT detail::text FROM admin_audit_log
                WHERE action = 'MFA_TOTP_CONFIRM' AND actor_id = ? AND reason IS NULL
                  AND detail->>'recoveryCodes' = '10'
                """, String.class, admin.userId())).doesNotContain(secret, confirmCode);

        getWithAuth("/api/v1/admin/mfa/status", admin.accessToken())
                .andExpect(jsonPath("$.enrolled").value(true))
                .andExpect(jsonPath("$.confirmed").value(true))
                .andExpect(jsonPath("$.recoveryCodesRemaining").value(10));
        postJson("/api/v1/admin/mfa/totp/setup", Map.of(), admin.accessToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("MFA_ALREADY_ENABLED"));

        // Step-up now requires both the password and a second factor.
        stepUp(admin, "ROLE_CHANGE", "wrong-password", null, null)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("WRONG_PASSWORD"));
        assertThat(jdbcTemplate.queryForObject("""
                SELECT detail::text FROM admin_audit_log
                WHERE action = 'STEP_UP_FAILED' AND actor_id = ? AND detail->>'reason' = 'invalid-password'
                """, String.class, admin.userId())).doesNotContain("wrong-password");

        stepUp(admin, "ROLE_CHANGE", "secret123", null, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MFA_CODE_INVALID"));
        stepUp(admin, "ROLE_CHANGE", "secret123", "00000", null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MFA_CODE_INVALID"));

        // Current/next-step TOTP succeeds once; the same time step cannot be replayed.
        String nextStepCode = TotpCodec.codeAt(secret, step + 1);
        String totpStepUpToken = token(stepUp(admin, "ROLE_CHANGE", "secret123", nextStepCode, null));
        assertThat(totpStepUpToken).hasSize(43);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT token_hash FROM admin_step_up_tokens WHERE actor_id = ?
                ORDER BY issued_at DESC LIMIT 1
                """, String.class, admin.userId())).isEqualTo(sha256(totpStepUpToken))
                .isNotEqualTo(totpStepUpToken);
        stepUp(admin, "ROLE_CHANGE", "secret123", nextStepCode, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MFA_CODE_INVALID"));
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'STEP_UP_FAILED' AND actor_id = ? AND detail->>'reason' = 'invalid-mfa'
                """, Integer.class, admin.userId())).isGreaterThanOrEqualTo(1);

        // Recovery codes are single-use alternatives.
        String recoveryToken = token(stepUp(admin, "ROLE_CHANGE", "secret123", null, recoveryCodes.get(0)));
        stepUp(admin, "ROLE_CHANGE", "secret123", null, recoveryCodes.get(0))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MFA_CODE_INVALID"));
        getWithAuth("/api/v1/admin/mfa/status", admin.accessToken())
                .andExpect(jsonPath("$.recoveryCodesRemaining").value(9));

        // The step-up token is single-use and purpose bound.
        patchWithAuthAndStepUp("/api/v1/admin/users/" + target.userId() + "/role",
                Map.of("role", "AUDITOR", "reason", "mfa step-up probe"), admin.accessToken(),
                recoveryToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("AUDITOR"));
        patchWithAuthAndStepUp("/api/v1/admin/users/" + target.userId() + "/role",
                Map.of("role", "SUPPORT", "reason", "token replay probe"), admin.accessToken(),
                recoveryToken)
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.error.code").value("STEP_UP_REQUIRED"));
        patchWithAuth("/api/v1/admin/users/" + target.userId() + "/role",
                Map.of("role", "SUPPORT", "reason", "missing step-up probe"), admin.accessToken())
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.error.code").value("STEP_UP_REQUIRED"));

        String revealToken = token(stepUp(admin, "CONTENT_REVEAL", "secret123", null, recoveryCodes.get(1)));
        patchWithAuthAndStepUp("/api/v1/admin/users/" + target.userId() + "/role",
                Map.of("role", "SUPPORT", "reason", "wrong purpose probe"), admin.accessToken(),
                revealToken)
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.error.code").value("STEP_UP_REQUIRED"));

        // Disable requires password + second factor; wrong password consumes no factor.
        postJson("/api/v1/admin/mfa/totp/disable",
                Map.of("password", "wrong", "recoveryCode", recoveryCodes.get(2)), admin.accessToken())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("WRONG_PASSWORD"));
        postJson("/api/v1/admin/mfa/totp/disable",
                Map.of("password", "secret123", "recoveryCode", recoveryCodes.get(2)), admin.accessToken())
                .andExpect(status().isNoContent());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM admin_mfa_credentials WHERE user_id = ?",
                Integer.class, admin.userId())).isZero();
        getWithAuth("/api/v1/admin/mfa/status", admin.accessToken())
                .andExpect(jsonPath("$.enrolled").value(false))
                .andExpect(jsonPath("$.confirmed").value(false));
        postJson("/api/v1/admin/mfa/totp/disable",
                Map.of("password", "secret123", "recoveryCode", recoveryCodes.get(3)), admin.accessToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("MFA_NOT_ENROLLED"));

        // Without MFA, password-only step-up works again.
        var passwordOnly = stepUp(admin, "ROLE_CHANGE", "secret123", null, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfaRequired").value(false))
                .andReturn();
        assertThat(objectMapper.readTree(passwordOnly.getResponse().getContentAsString())
                .path("token").asText()).hasSize(43);
    }

    @Test
    void stepUpTokensExpireArePurposeBoundAndRejectAccountChanges() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        Registered otherAdmin = registerAdmin(ItPhoneRanges.nextPhone(getClass()));
        String rolePath = "/api/v1/admin/users/" + target.userId() + "/role";

        // Plain user is rejected before the handler.
        Registered plain = register(ItPhoneRanges.nextPhone(getClass()));
        postJson("/api/v1/admin/step-up", Map.of("purpose", "ROLE_CHANGE", "password", "secret123"),
                plain.accessToken())
                .andExpect(status().isForbidden());

        // Expired token is rejected with 428.
        String expiringToken = adminStepUp(admin, "ROLE_CHANGE");
        jdbcTemplate.update("""
                UPDATE admin_step_up_tokens
                SET issued_at = now() - interval '10 minutes',
                    expires_at = now() - interval '1 second'
                WHERE token_hash = ?
                """, sha256(expiringToken));
        patchWithAuthAndStepUp(rolePath, Map.of("role", "AUDITOR", "reason", "expired token probe"),
                admin.accessToken(), expiringToken)
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.error.code").value("STEP_UP_REQUIRED"));
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'STEP_UP_DENIED' AND actor_id = ? AND detail->>'reason' = 'invalid-or-expired'
                """, Integer.class, admin.userId())).isOne();

        // Tokens are bound to the actor: another admin cannot spend them.
        String adminToken = adminStepUp(admin, "ROLE_CHANGE");
        String tokenId = jwtService.parseAccessTokenClaims(admin.accessToken()).tokenId();
        MockHttpServletRequest wrongActorRequest = new MockHttpServletRequest();
        wrongActorRequest.addHeader(AdminStepUpService.HEADER, adminToken);
        wrongActorRequest.setAttribute(JwtAuthFilter.ACCESS_TOKEN_ID_ATTRIBUTE, tokenId);
        JwtPrincipal wrongActor = new JwtPrincipal(otherAdmin.userId(), Instant.now().minusSeconds(2),
                Instant.now().plusSeconds(600), 0L);
        ApiException wrongActorFailure = catchThrowableOfType(ApiException.class,
                () -> stepUpService.require(wrongActorRequest, wrongActor, "ROLE_CHANGE"));
        assertThat(wrongActorFailure.getCode()).isEqualTo(ApiErrorCode.STEP_UP_REQUIRED);

        // Account change: access-token version bump after issuance invalidates the token.
        String preChangeToken = adminStepUp(admin, "ROLE_CHANGE");
        String preChangeTokenId = jwtService.parseAccessTokenClaims(admin.accessToken()).tokenId();
        long version = jdbcTemplate.queryForObject(
                "SELECT access_token_version FROM users WHERE id = ?", Long.class, admin.userId());
        jdbcTemplate.update(
                "UPDATE users SET access_token_version = access_token_version + 1 WHERE id = ?",
                admin.userId());
        MockHttpServletRequest changedAccountRequest = new MockHttpServletRequest();
        changedAccountRequest.addHeader(AdminStepUpService.HEADER, preChangeToken);
        changedAccountRequest.setAttribute(JwtAuthFilter.ACCESS_TOKEN_ID_ATTRIBUTE, preChangeTokenId);
        JwtPrincipal stalePrincipal = new JwtPrincipal(admin.userId(), Instant.now().minusSeconds(2),
                Instant.now().plusSeconds(600), version);
        ApiException changedFailure = catchThrowableOfType(ApiException.class,
                () -> stepUpService.require(changedAccountRequest, stalePrincipal, "ROLE_CHANGE"));
        assertThat(changedFailure.getCode()).isEqualTo(ApiErrorCode.STEP_UP_REQUIRED);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'STEP_UP_DENIED' AND actor_id = ? AND detail->>'reason' = 'token-version-changed'
                """, Integer.class, admin.userId())).isOne();

        // Suspended or deleted accounts reject issued tokens at the live check.
        for (String change : new String[]{
                "UPDATE users SET suspended_at = now() WHERE id = ?",
                "UPDATE users SET suspended_at = NULL, deleted_at = now() WHERE id = ?"}) {
            // Re-activate the actor long enough to mint a fresh token, then apply the change.
            jdbcTemplate.update("""
                    UPDATE users SET suspended_at = NULL, deleted_at = NULL,
                        role = 'ADMIN', access_token_version = access_token_version + 1
                    WHERE id = ?
                    """, admin.userId());
            String freshAccess = login(phoneOf(admin.userId())).accessToken();
            String freshStepUp = postJson("/api/v1/admin/step-up",
                    Map.of("purpose", "ROLE_CHANGE", "password", "secret123"), freshAccess)
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            String freshToken = objectMapper.readTree(freshStepUp).path("token").asText();
            String freshTokenId = jwtService.parseAccessTokenClaims(freshAccess).tokenId();
            long liveVersion = jdbcTemplate.queryForObject(
                    "SELECT access_token_version FROM users WHERE id = ?", Long.class, admin.userId());
            jdbcTemplate.update(change, admin.userId());
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.addHeader(AdminStepUpService.HEADER, freshToken);
            request.setAttribute(JwtAuthFilter.ACCESS_TOKEN_ID_ATTRIBUTE, freshTokenId);
            JwtPrincipal principal = new JwtPrincipal(admin.userId(), Instant.now().minusSeconds(2),
                    Instant.now().plusSeconds(600), liveVersion);
            ApiException inactive = catchThrowableOfType(ApiException.class,
                    () -> stepUpService.require(request, principal, "ROLE_CHANGE"));
            assertThat(inactive.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);
        }
    }

    @Test
    void mfaEndpointsRequireLiveStaffAndUnknownPurposeIsValidated() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        postJson("/api/v1/admin/step-up", Map.of("purpose", "NOT_A_PURPOSE", "password", "secret123"),
                admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        // MFA status/setup are self-service for any active staff role.
        Registered auditor = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role = 'AUDITOR' WHERE id = ?", auditor.userId());
        getWithAuth("/api/v1/admin/mfa/status", auditor.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enrolled").value(false));
        postJson("/api/v1/admin/mfa/totp/setup", Map.of(), auditor.accessToken())
                .andExpect(status().isOk());
    }

    private String phoneOf(java.util.UUID userId) {
        return jdbcTemplate.queryForObject("SELECT phone FROM users WHERE id = ?", String.class, userId);
    }
}
