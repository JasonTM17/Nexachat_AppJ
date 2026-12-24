package com.nexachat.admin.controller;

import com.nexachat.common.error.GlobalExceptionHandler;
import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.admin.service.AlertRuleService;
/**
 * Web-layer contract matrix for the alert-rule DELETE reason body (the
 * audit delete-reason fix): the body is optional, an absent or
 * null reason keeps the historical 204, a reason over 500 characters is a
 * 400 VALIDATION_FAILED, junk JSON is a 400, and a body shipped with a
 * non-JSON content type is rejected with 415 by the controller guard (the
 * shared advice maps the exception), instead of being silently dropped as a
 * null reason the way an unparseable optional body resolves by default.
 */
@ExtendWith(MockitoExtension.class)
public class AlertRuleControllerValidationTest {

    private static final String RULE_PATH = "/api/v1/admin/rules/{ruleId}";

    @Mock
    private AlertRuleService service;
    @Mock
    private ClientIpResolver clientIpResolver;

    private MockMvc mockMvc;
    private UUID ruleId;

    @BeforeEach
    public void setUp() {
        mockMvc = MockMvcBuilders
                .standaloneSetup(new AlertRuleController(service, clientIpResolver))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        ruleId = UUID.randomUUID();
        lenient().when(clientIpResolver.rateLimitClientIp(any())).thenReturn("127.0.0.1");
    }

    @AfterEach
    public void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    public void createPassesTheOptionalAuditReasonToTheService() throws Exception {
        signInAsAdmin();

        mockMvc.perform(post("/api/v1/admin/rules")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{"
                                + "\"name\":\"Payments keyword\","
                                + "\"category\":\"CUSTOM\","
                                + "\"severity\":\"MEDIUM\","
                                + "\"patternType\":\"KEYWORD\","
                                + "\"pattern\":\"invoice\","
                                + "\"reason\":\"new invoice scam wave\""
                                + "}"))
                .andExpect(status().isCreated());

        verify(service).create(eq("Payments keyword"), eq("CUSTOM"), eq("MEDIUM"), eq("KEYWORD"),
                eq("invoice"), isNull(), isNull(), isNull(), eq("new invoice scam wave"), any(),
                eq(User.Role.ADMIN), any());
    }

    @Test
    public void createHonorsTheEnabledFlag() throws Exception {
        signInAsAdmin();

        mockMvc.perform(post("/api/v1/admin/rules")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{"
                                + "\"name\":\"Payments keyword\","
                                + "\"category\":\"CUSTOM\","
                                + "\"severity\":\"MEDIUM\","
                                + "\"patternType\":\"KEYWORD\","
                                + "\"pattern\":\"invoice\","
                                + "\"enabled\":false"
                                + "}"))
                .andExpect(status().isCreated());

        verify(service).create(eq("Payments keyword"), eq("CUSTOM"), eq("MEDIUM"), eq("KEYWORD"),
                eq("invoice"), isNull(), isNull(), eq(false), isNull(), any(),
                eq(User.Role.ADMIN), any());
    }

    @Test
    void patchPassesEditableCustomRuleFieldsToTheService() throws Exception {
        signInAsAdmin();

        mockMvc.perform(patch(RULE_PATH, ruleId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{"
                                + "\"name\":\"Renamed rule\","
                                + "\"category\":\"SCAM_PHISHING\","
                                + "\"severity\":\"HIGH\","
                                + "\"patternType\":\"REGEX\","
                                + "\"pattern\":\"zebra\\\\s+unicorn\","
                                + "\"locale\":\"vi\","
                                + "\"description\":\"Updated description\","
                                + "\"enabled\":false,"
                                + "\"reason\":\"retune coverage\""
                                + "}"))
                .andExpect(status().isOk());

        verify(service).update(eq(ruleId), eq("Renamed rule"), eq("SCAM_PHISHING"), eq("HIGH"),
                eq("REGEX"), eq("zebra\\s+unicorn"), eq("vi"), eq("Updated description"),
                eq(false), eq("retune coverage"), any(), eq(User.Role.ADMIN), any());
    }

    @Test
    void patchKeepsOmittedFieldsNull() throws Exception {
        signInAsAdmin();

        mockMvc.perform(patch(RULE_PATH, ruleId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isOk());

        verify(service).update(eq(ruleId), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), isNull(), eq(true), isNull(), any(), eq(User.Role.ADMIN), any());
    }

    @Test
    void patchRejectsOverlongDescriptionAndLocaleWith400() throws Exception {
        signInAsAdmin();

        mockMvc.perform(patch(RULE_PATH, ruleId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"" + "x".repeat(501) + "\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch(RULE_PATH, ruleId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"locale\":\"toolonglocale\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch(RULE_PATH, ruleId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + "x".repeat(201) + "\"}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(service);
    }

    @Test
    public void deleteWithoutBodyIsStill204WithNullReason() throws Exception {
        signInAsAdmin();

        mockMvc.perform(delete(RULE_PATH, ruleId))
                .andExpect(status().isNoContent());

        verify(service).delete(eq(ruleId), isNull(), any(), eq(User.Role.ADMIN), any());
    }

    @Test
    public void deleteWithEmptyJsonObjectKeeps204AndNullReason() throws Exception {
        signInAsAdmin();

        mockMvc.perform(delete(RULE_PATH, ruleId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isNoContent());

        verify(service).delete(eq(ruleId), isNull(), any(), eq(User.Role.ADMIN), any());
    }

    @Test
    public void deleteWithExplicitNullReasonKeeps204() throws Exception {
        signInAsAdmin();

        mockMvc.perform(delete(RULE_PATH, ruleId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\": null}"))
                .andExpect(status().isNoContent());

        verify(service).delete(eq(ruleId), isNull(), any(), eq(User.Role.ADMIN), any());
    }

    @Test
    public void deleteAcceptsAReasonOfExactly500Characters() throws Exception {
        signInAsAdmin();
        String boundary = "x".repeat(500);

        mockMvc.perform(delete(RULE_PATH, ruleId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\": \"" + boundary + "\"}"))
                .andExpect(status().isNoContent());

        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(service).delete(eq(ruleId), reason.capture(), any(), eq(User.Role.ADMIN), any());
        assertThat(reason.getValue()).isEqualTo(boundary);
    }

    @Test
    public void deleteRejectsAReasonOver500CharactersWith400() throws Exception {
        signInAsAdmin();

        mockMvc.perform(delete(RULE_PATH, ruleId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\": \"" + "x".repeat(501) + "\"}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(service);
    }

    @Test
    public void deleteRejectsJunkJsonWith400() throws Exception {
        signInAsAdmin();

        mockMvc.perform(delete(RULE_PATH, ruleId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("not json"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(service);
    }

    @Test
    public void deleteRejectsANonJsonContentTypeWith415() throws Exception {
        signInAsAdmin();

        mockMvc.perform(delete(RULE_PATH, ruleId)
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("password123"))
                .andExpect(status().isUnsupportedMediaType());

        verifyNoInteractions(service);
    }

    @Test
    public void deleteRejectsAMalformedContentTypeWith415Not500() throws Exception {
        // B-L1: a syntactically invalid Content-Type used to blow up during
        // @RequestBody argument resolution with a 500; it must be a 415.
        signInAsAdmin();

        mockMvc.perform(delete(RULE_PATH, ruleId)
                        .contentType("not-a-media-type")
                        .content("{\"reason\":\"x\"}"))
                .andExpect(status().isUnsupportedMediaType());

        verifyNoInteractions(service);
    }

    @Test
    public void deleteRejectsAJsonScalarBodyWith400() throws Exception {
        signInAsAdmin();

        mockMvc.perform(delete(RULE_PATH, ruleId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("2222"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(service);
    }

    @Test
    public void deleteWithChunkedJsonBodyParsesReasonWhenContentLengthIsMinusOne() throws Exception {
        signInAsAdmin();

        mockMvc.perform(chunkedDelete(ruleId, MediaType.APPLICATION_JSON_VALUE, "{\"reason\":\"chunked transfer reason\"}"))
                .andExpect(status().isNoContent());

        verify(service).delete(eq(ruleId), eq("chunked transfer reason"), any(), eq(User.Role.ADMIN), any());
    }

    @Test
    public void deleteWithChunkedNonJsonBodyRejectsWith415() throws Exception {
        signInAsAdmin();

        mockMvc.perform(chunkedDelete(ruleId, MediaType.TEXT_PLAIN_VALUE, "plain chunked body"))
                .andExpect(status().isUnsupportedMediaType());

        verifyNoInteractions(service);
    }

    private static org.springframework.test.web.servlet.RequestBuilder chunkedDelete(
            UUID ruleId, String contentType, String body) {
        return servletContext -> {
            org.springframework.mock.web.MockHttpServletRequest base = delete(RULE_PATH, ruleId)
                    .contentType(contentType)
                    .content(body)
                    .buildRequest(servletContext);
            org.springframework.mock.web.MockHttpServletRequest req =
                    new org.springframework.mock.web.MockHttpServletRequest(
                            servletContext, base.getMethod(), base.getRequestURI()) {
                        @Override
                        public int getContentLength() {
                            return -1;
                        }

                        @Override
                        public long getContentLengthLong() {
                            return -1L;
                        }
                    };
            req.setPathInfo(base.getPathInfo());
            req.setServletPath(base.getServletPath());
            req.setContentType(contentType);
            req.setContent(base.getContentAsByteArray());
            req.addHeader("Transfer-Encoding", "chunked");
            return req;
        };
    }

    private void signInAsAdmin() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new com.nexachat.common.dto.JwtPrincipal(UUID.randomUUID()), null,
                List.of(() -> "ROLE_ADMIN")));
    }
}
