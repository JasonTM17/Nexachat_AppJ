package com.nexachat.message.controller;


import com.nexachat.message.service.MessageService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.GlobalExceptionHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * REST web-layer contract for the E2EE envelope ceiling. The service accepts
 * up to {@code 2 * maxActiveDevices} (40) envelopes and the docs promise
 * 1-40, so bean validation must not reject 21-40 before the service runs.
 */
class MessageControllerValidationTest {

    private MessageService messageService;
    private MockMvc mockMvc;
    private UUID userId;
    private UUID conversationId;

    @BeforeEach
    void setUp() {
        messageService = mock(MessageService.class);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new MessageController(messageService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new HandlerMethodArgumentResolver() {
                    @Override
                    public boolean supportsParameter(MethodParameter parameter) {
                        return parameter.getParameterType() == JwtPrincipal.class;
                    }

                    @Override
                    public Object resolveArgument(MethodParameter parameter,
                                                  ModelAndViewContainer container,
                                                  NativeWebRequest request,
                                                  WebDataBinderFactory binderFactory) {
                        Authentication authentication =
                                SecurityContextHolder.getContext().getAuthentication();
                        return authentication != null
                                && authentication.getPrincipal() instanceof JwtPrincipal principal
                                ? principal : null;
                    }
                })
                .build();
        userId = UUID.randomUUID();
        conversationId = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(userId), null, List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void fortyEnvelopesReachTheServiceOverRest() throws Exception {
        when(messageService.sendStrictAdmission(eq(userId), eq(conversationId), any()))
                .thenReturn(new MessageService.SendResult(null, true));

        mockMvc.perform(post("/api/v1/conversations/{id}/messages", conversationId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload(40)))
                .andExpect(status().isCreated());

        ArgumentCaptor<com.nexachat.message.dto.SendMessageRequest> captor =
                ArgumentCaptor.forClass(com.nexachat.message.dto.SendMessageRequest.class);
        verify(messageService).sendStrictAdmission(eq(userId), eq(conversationId), captor.capture());
        assertThat(captor.getValue().e2eeEnvelopes()).hasSize(40);
    }

    @Test
    void fortyOneEnvelopesAreRejectedByBeanValidationBeforeTheService() throws Exception {
        mockMvc.perform(post("/api/v1/conversations/{id}/messages", conversationId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload(41)))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(messageService);
    }

    private static String payload(int envelopeCount) {
        StringBuilder json = new StringBuilder()
                .append("{\"clientMessageId\":\"").append(UUID.randomUUID())
                .append("\",\"type\":\"TEXT\",\"content\":\"e2ee1:AAAA\"")
                .append(",\"encryption\":\"E2EE_V1\",\"e2eeEnvelopes\":[");
        for (int i = 0; i < envelopeCount; i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"deviceId\":\"").append(UUID.randomUUID())
                    .append("\",\"wrappedKey\":\"wrapped-").append(i).append("\"}");
        }
        return json.append("]}").toString();
    }
}
