package com.nexachat.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.auth.google.GoogleTestKeys;
import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.auth.google.JwksServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
@org.springframework.context.annotation.Import(AccountRecoveryFlowTest.MailTestConfiguration.class)
public class GoogleSignInSignupIT extends SecurityITBase {

    @org.springframework.beans.factory.annotation.Autowired
    private AccountRecoveryFlowTest.CapturingMailSender mail;

    private static final String SIGNUP_SUBJECT = "google-subject-signup-only";
    private static final JwksServer JWKS = JwksServer.start(List.of(GoogleTestKeys.keyA()));

    @DynamicPropertySource
    public static void googleSignupProperties(DynamicPropertyRegistry registry) {
        registry.add("nexachat.google.signin.enabled", () -> "true");
        registry.add("nexachat.google.signin.signup-enabled", () -> "true");
        registry.add("nexachat.google.signin.web-client-id", () -> GoogleTestKeys.AUDIENCE);
        registry.add("nexachat.google.signin.android-client-ids", () -> GoogleTestKeys.ANDROID_CLIENT_ID);
        registry.add("nexachat.google.signin.jwks-uri", JWKS::uri);
    }

    @AfterAll
    public static void stopJwks() {
        JWKS.close();
    }

    @BeforeEach
    public void cleanGoogleTables() {
        mail.clear();
        jdbcTemplate.update("DELETE FROM google_signin_nonces");
        jdbcTemplate.update("DELETE FROM user_identities");
    }

    private static final String NEW_EMAIL = "new-owner@example.com";

    @Test
    public void recoveryNeedsFreshSubjectBoundProofAndNewMailboxCode() throws Exception {
        String access = signUpGoogleOnly();
        String nonce = recoveryNonce(access, NEW_EMAIL);
        String token = tokenForNewSubject(nonce);
        requestEmail(access, NEW_EMAIL, nonce, token).andExpect(status().isAccepted());
        var otp = mail.take();
        assertThat(otp).isNotNull();
        assertThat(otp.recipient()).isEqualTo(NEW_EMAIL);
        getWithAuth("/api/v1/users/me", access)
                .andExpect(jsonPath("$.email").value(GoogleTestKeys.EMAIL.toLowerCase()));
        requestEmail(access, NEW_EMAIL, nonce, token).andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("REAUTH_REQUIRED"));
        postJson("/api/v1/users/me/email/verify", Map.of("code", otp.code()), access)
                .andExpect(status().isOk());
        getWithAuth("/api/v1/users/me", access).andExpect(jsonPath("$.email").value(NEW_EMAIL));
    }

    @Test
    public void recoveryRejectsStaleProofWrongSubjectSameEmailAndCrossPurposeOrSessionReuse() throws Exception {
        String access = signUpGoogleOnly();
        String nonce = recoveryNonce(access, NEW_EMAIL);
        requestEmail(access, NEW_EMAIL, nonce, GoogleTestKeys.token(nonce))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("REAUTH_REQUIRED"));
        String stale = recoveryNonce(access, NEW_EMAIL);
        jdbcTemplate.update("UPDATE google_signin_nonces SET created_at = now() - interval '10 minutes', "
                + "expires_at = now() - interval '1 minute' WHERE nonce_hash = ?",
                com.nexachat.auth.google.service.GoogleNonceService.sha256Hex(stale));
        requestEmail(access, NEW_EMAIL, stale, tokenForNewSubject(stale))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("REAUTH_REQUIRED"));
        String link = recoveryNonce(access, null);
        requestEmail(access, NEW_EMAIL, link, tokenForNewSubject(link))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("REAUTH_REQUIRED"));
        String bound = recoveryNonce(access, NEW_EMAIL);
        requestEmail(access, "other@example.com", bound, tokenForNewSubject(bound))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("REAUTH_REQUIRED"));
        String secondSession = signUpGoogleOnly();
        requestEmail(secondSession, NEW_EMAIL, bound, tokenForNewSubject(bound))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("REAUTH_REQUIRED"));
        assertThat(mail.messages()).isEmpty();
    }

    @Test
    public void googleProofCannotBypassPasswordOrReplaceTheLinkNonce() throws Exception {
        String access = signUpGoogleOnly();
        String nonce = recoveryNonce(access, NEW_EMAIL);
        jdbcTemplate.update("UPDATE users SET password_hash = 'now-set' WHERE email = ?",
                GoogleTestKeys.EMAIL.toLowerCase());
        requestEmail(access, NEW_EMAIL, nonce, tokenForNewSubject(nonce))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("REAUTH_REQUIRED"));
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/v1/auth/identities/google/nonce").header("Authorization", "Bearer " + access))
                .andExpect(status().isOk()).andExpect(jsonPath("$.nonce").isString());
        assertThat(mail.messages()).isEmpty();
    }

    private String signUpGoogleOnly() throws Exception {
        String nonce = issueNonce();
        var result = postJson("/api/v1/auth/google",
                Map.of("idToken", tokenForNewSubject(nonce), "nonce", nonce))
                .andExpect(status().is2xxSuccessful()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("accessToken").asText();
    }

    private String recoveryNonce(String access, String email) throws Exception {
        var result = postJson("/api/v1/auth/identities/google/nonce",
                email == null ? Map.of() : Map.of("recoveryEmail", email), access)
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("nonce").asText();
    }

    private org.springframework.test.web.servlet.ResultActions requestEmail(
            String access, String email, String nonce, String token) throws Exception {
        return mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put("/api/v1/users/me/email").header("Authorization", "Bearer " + access)
                .contentType("application/json").content(objectMapper.writeValueAsString(Map.of(
                        "email", email, "googleIdToken", token, "googleNonce", nonce))));
    }

    @Test
    public void unknownSubjectCreatesAccountWith201() throws Exception {
        String nonce = issueNonce();
        String token = tokenForNewSubject(nonce);
        var result = postJson("/api/v1/auth/google", Map.of("idToken", token, "nonce", nonce))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.newAccount").value(true))
                .andExpect(jsonPath("$.user.phone").doesNotExist())
                .andExpect(jsonPath("$.accessToken").isString())
                .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        String userId = body.path("user").path("id").asText();

        assertThat(jdbcTemplate.queryForObject(
                "SELECT phone IS NULL AND password_hash IS NULL FROM users WHERE id = ?::uuid",
                Boolean.class, userId)).isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_identities WHERE subject = ?", Integer.class,
                SIGNUP_SUBJECT)).isEqualTo(1);
    }

    @Test
    public void secondSignInReturns200WithoutNewAccountFlag() throws Exception {
        String nonce = issueNonce();
        String token = tokenForNewSubject(nonce);
        postJson("/api/v1/auth/google", Map.of("idToken", token, "nonce", nonce))
                .andExpect(status().isCreated());

        String againNonce = issueNonce();
        postJson("/api/v1/auth/google",
                        Map.of("idToken", tokenForNewSubject(againNonce), "nonce", againNonce))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.newAccount").doesNotExist());
        assertThat(jdbcTemplate.queryForList(
                "SELECT registration FROM account_login_events WHERE method = 'GOOGLE' ORDER BY occurred_at",
                Boolean.class)).containsExactly(true, false);
    }

    @Test
    public void signupOffKeepsNotLinked() throws Exception {
        // This class enables signup; disable per-request is not available — use a fresh
        // subject against the default-disabled sibling coverage in GoogleSignInIT.
        // Here we assert email conflict instead of re-testing flag off.
        Registered phoneUser = register(ItPhoneRanges.nextPhone(GoogleSignInSignupIT.class));
        jdbcTemplate.update(
                "UPDATE users SET email = ?, email_verified_at = now() WHERE id = ?",
                GoogleTestKeys.EMAIL.toLowerCase(), phoneUser.userId());

        String nonce = issueNonce();
        postJson("/api/v1/auth/google",
                        Map.of("idToken", tokenForNewSubject(nonce), "nonce", nonce))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("GOOGLE_EMAIL_IN_USE"));
    }

    @Test
    public void unverifiedEmailFailsGenerically() throws Exception {
        String nonce = issueNonce();
        String token = GoogleTestKeys.token(claims -> {
            claims.nonce = nonce;
            claims.subject = SIGNUP_SUBJECT + "-unverified";
            claims.emailVerified = false;
        });
        postJson("/api/v1/auth/google", Map.of("idToken", token, "nonce", nonce))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("GOOGLE_SIGN_IN_FAILED"));
    }

    @Test
    public void concurrentFirstSignInCreatesOneUser() throws Exception {
        String firstNonce = issueNonce();
        String secondNonce = issueNonce();
        String raceSubject = SIGNUP_SUBJECT + "-race";
        String firstToken = GoogleTestKeys.token(claims -> {
            claims.nonce = firstNonce;
            claims.subject = raceSubject;
        });
        String secondToken = GoogleTestKeys.token(claims -> {
            claims.nonce = secondNonce;
            claims.subject = raceSubject;
        });
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> first = executor.submit(() -> signInAfterBarrier(
                    firstToken, firstNonce, ready, start));
            Future<Integer> second = executor.submit(() -> signInAfterBarrier(
                    secondToken, secondNonce, ready, start));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<Integer> statuses = List.of(
                    first.get(30, TimeUnit.SECONDS),
                    second.get(30, TimeUnit.SECONDS));
            assertThat(statuses).contains(201);
            assertThat(statuses).anyMatch(code -> code == 200 || code == 201);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM user_identities WHERE subject = ?", Integer.class,
                    raceSubject)).isEqualTo(1);
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    private int signInAfterBarrier(String token, String nonce, CountDownLatch ready, CountDownLatch start)
            throws Exception {
        ready.countDown();
        if (!start.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Barrier timed out");
        }
        return postJson("/api/v1/auth/google", Map.of("idToken", token, "nonce", nonce))
                .andReturn().getResponse().getStatus();
    }

    private String issueNonce() throws Exception {
        var result = postJson("/api/v1/auth/google/nonce", Map.of())
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("nonce").asText();
    }

    private static String tokenForNewSubject(String nonce) {
        return GoogleTestKeys.token(claims -> {
            claims.nonce = nonce;
            claims.subject = SIGNUP_SUBJECT;
        });
    }

}
