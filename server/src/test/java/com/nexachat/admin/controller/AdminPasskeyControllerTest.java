package com.nexachat.admin.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.support.ClientIpResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.admin.service.AdminPasskeyService;
import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.admin.support.WebAuthnCrypto;
class AdminPasskeyControllerTest {

    private final AdminPasskeyService service = mock(AdminPasskeyService.class);
    private final ClientIpResolver ipResolver = mock(ClientIpResolver.class);
    private final UUID actorId = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private final JwtPrincipal actor = new JwtPrincipal(actorId,
            Instant.now().minusSeconds(5), Instant.now().plusSeconds(600), 0L);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        when(ipResolver.rateLimitClientIp(any())).thenReturn("203.0.113.10");
        mockMvc = MockMvcBuilders.standaloneSetup(new AdminPasskeyController(service, ipResolver)).build();
        authenticate("ROLE_ADMIN");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void authenticate(String authority) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(actor, null,
                        List.of(new SimpleGrantedAuthority(authority))));
    }

    @Test
    void registrationOptionsReturnsWebAuthnCreationOptionsNoStore() throws Exception {
        String userId = WebAuthnCrypto.encodeBase64Url(WebAuthnCrypto.uuidBytes(actorId));
        AdminPasskeyService.RegistrationOptions options = new AdminPasskeyService.RegistrationOptions(
                "challenge-value", new AdminPasskeyService.RelyingParty("example.com", "NexaChat Admin"),
                new AdminPasskeyService.UserDescriptor(userId, "admin@example.com", "Admin"),
                List.of(new AdminPasskeyService.PubKeyCredParam("public-key", -7),
                        new AdminPasskeyService.PubKeyCredParam("public-key", -257)),
                300_000L, "none",
                new AdminPasskeyService.AuthenticatorSelection("preferred", "required"),
                List.of(new AdminPasskeyService.CredentialDescriptor(
                        "public-key", "credential-1", List.of("internal", "hybrid"))));
        when(service.registrationOptions(eq(actor), eq("203.0.113.10"), any())).thenReturn(options);

        mockMvc.perform(post("/api/v1/admin/mfa/passkeys/registration/options")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.challenge").value("challenge-value"))
                .andExpect(jsonPath("$.rp.id").value("example.com"))
                .andExpect(jsonPath("$.rp.name").value("NexaChat Admin"))
                .andExpect(jsonPath("$.user.id").value(userId))
                .andExpect(jsonPath("$.user.name").value("admin@example.com"))
                .andExpect(jsonPath("$.user.displayName").value("Admin"))
                .andExpect(jsonPath("$.pubKeyCredParams[0].type").value("public-key"))
                .andExpect(jsonPath("$.pubKeyCredParams[0].alg").value(-7))
                .andExpect(jsonPath("$.pubKeyCredParams[1].alg").value(-257))
                .andExpect(jsonPath("$.timeout").value(300000))
                .andExpect(jsonPath("$.attestation").value("none"))
                .andExpect(jsonPath("$.authenticatorSelection.residentKey").value("preferred"))
                .andExpect(jsonPath("$.authenticatorSelection.userVerification").value("required"))
                .andExpect(jsonPath("$.excludeCredentials[0].id").value("credential-1"))
                .andExpect(jsonPath("$.excludeCredentials[0].transports[0]").value("internal"));
    }

    @Test
    void registrationVerifyListAndRevokeDelegateWithNoStore() throws Exception {
        UUID passkeyId = UUID.randomUUID();
        UUID aaguid = UUID.fromString("01234567-89ab-cdef-0123-456789abcdef");
        AdminPasskeyService.PasskeySummary summary = new AdminPasskeyService.PasskeySummary(
                passkeyId, "credential-1", "Laptop", List.of("internal"),
                Instant.parse("2026-12-23T01:02:03Z"), null, 0L, aaguid);
        when(service.verifyRegistration(eq(actor), any(), eq("203.0.113.10"), any()))
                .thenReturn(summary);
        when(service.listPasskeys(eq(actor), eq("203.0.113.10")))
                .thenReturn(new AdminPasskeyService.PasskeyList(List.of(summary)));

        String verifyBody = """
                {"label":"Laptop","credential":{"id":"credential-1","rawId":"credential-1",
                 "type":"public-key","response":{"clientDataJSON":"eyJ0eXBlIjoid2ViYXV0aG4uY3JlYXRlIn0",
                 "attestationObject":"o2NmbXRkbm9uZQ","transports":["internal"]}}}
                """;
        mockMvc.perform(post("/api/v1/admin/mfa/passkeys/registration/verify")
                        .contentType(MediaType.APPLICATION_JSON).content(verifyBody))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.id").value(passkeyId.toString()))
                .andExpect(jsonPath("$.credentialId").value("credential-1"))
                .andExpect(jsonPath("$.label").value("Laptop"))
                .andExpect(jsonPath("$.transports[0]").value("internal"))
                .andExpect(jsonPath("$.createdAt").value("2026-12-23T01:02:03Z"))
                .andExpect(jsonPath("$.aaguid").value(aaguid.toString()))
                .andExpect(jsonPath("$.publicKeyCose").doesNotExist());

        mockMvc.perform(get("/api/v1/admin/mfa/passkeys"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items[0].id").value(passkeyId.toString()))
                .andExpect(jsonPath("$.items[0].signCount").value(0));

        mockMvc.perform(delete("/api/v1/admin/mfa/passkeys/" + passkeyId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"secret123\"}"))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Cache-Control", "no-store"));
        verify(service).revoke(eq(actor), eq(passkeyId), eq("secret123"), eq("203.0.113.10"));
    }

    @Test
    void stepUpPasskeyOptionsAndVerifyReturnNoStore() throws Exception {
        when(service.stepUpOptions(eq(actor), eq("ROLE_CHANGE"), eq("203.0.113.10"), any()))
                .thenReturn(new AdminPasskeyService.StepUpOptions(
                        "step-up-challenge", "example.com", 300_000L, "required",
                        List.of(new AdminPasskeyService.CredentialDescriptor(
                                "public-key", "credential-1", List.of("internal")))));
        when(service.verifyStepUp(eq(actor), eq("ROLE_CHANGE"), any(), eq("203.0.113.10"), any()))
                .thenReturn(new AdminStepUpService.StepUpResponse(
                        "opaque-step-up-token", Instant.parse("2026-12-23T01:07:03Z"),
                        "ROLE_CHANGE", true, "passkey"));

        mockMvc.perform(post("/api/v1/admin/step-up/passkey/options")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"purpose\":\"ROLE_CHANGE\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.challenge").value("step-up-challenge"))
                .andExpect(jsonPath("$.rpId").value("example.com"))
                .andExpect(jsonPath("$.userVerification").value("required"))
                .andExpect(jsonPath("$.allowCredentials[0].id").value("credential-1"));

        String verifyBody = """
                {"purpose":"ROLE_CHANGE","credential":{"id":"credential-1","rawId":"credential-1",
                 "type":"public-key","response":{"clientDataJSON":"eyJ0eXBlIjoid2ViYXV0aG4uZ2V0In0",
                 "authenticatorData":"AAAA","signature":"AAAA"}}}
                """;
        mockMvc.perform(post("/api/v1/admin/step-up/passkey/verify")
                        .contentType(MediaType.APPLICATION_JSON).content(verifyBody))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.token").value("opaque-step-up-token"))
                .andExpect(jsonPath("$.purpose").value("ROLE_CHANGE"))
                .andExpect(jsonPath("$.mfaRequired").value(true))
                .andExpect(jsonPath("$.method").value("passkey"));
    }

    @Test
    void nonStaffAuthorityIsRejectedByTheGuard() {
        authenticate("ROLE_USER");
        ApiException denied = catchThrowableOfType(ApiException.class,
                () -> new AdminPasskeyController(service, ipResolver).list(new MockHttpServletRequest()));
        assertThat(denied).isNotNull();
        assertThat(denied.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);
    }
}
