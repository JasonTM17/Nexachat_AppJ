package com.nexachat.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.rag.controller.AskController;
import com.nexachat.rag.service.AskHistoryService;
import com.nexachat.rag.service.AskResponseWriter;
import com.nexachat.rag.service.AskService;
public class AskControllerHistoryValidationTest {

    @Test
    public void historyValidationReturnsValidAndReasonsInRequestOrder() throws Exception {
        AskService askService = mock(AskService.class);
        AskResponseWriter responseWriter = mock(AskResponseWriter.class);
        AskHistoryService history = mock(AskHistoryService.class);
        UUID userId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        List<String> receipts = List.of("first-receipt", "second-receipt");
        when(history.validate(userId, conversationId, receipts)).thenReturn(List.of(
                new AskHistoryService.ValidationResult(true, AskHistoryService.ValidationReason.VALID),
                new AskHistoryService.ValidationResult(false, AskHistoryService.ValidationReason.REVOKED)));

        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AskController(askService, responseWriter, history))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setMessageConverters(new JacksonJsonHttpMessageConverter())
                .build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(userId), null, List.of()));
        try {
            MvcResult result = mvc.perform(post("/api/v1/conversations/" + conversationId + "/ask/history/validate")
                            .accept(MediaType.APPLICATION_JSON)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"receipts\":[\"first-receipt\",\"second-receipt\"]}"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andReturn();

            JsonNode body = new ObjectMapper().readTree(result.getResponse().getContentAsString());
            assertThat(body.size()).isEqualTo(2);
            assertThat(body.has("valid")).isTrue();
            assertThat(body.has("reasons")).isTrue();
            assertThat(body.get("valid")).hasSize(2);
            assertThat(body.get("valid").get(0).asBoolean()).isTrue();
            assertThat(body.get("valid").get(1).asBoolean()).isFalse();
            assertThat(body.get("reasons")).hasSize(2);
            assertThat(body.get("reasons").get(0).asText()).isEqualTo("VALID");
            assertThat(body.get("reasons").get(1).asText()).isEqualTo("REVOKED");
        } finally {
            SecurityContextHolder.clearContext();
        }
        verify(history).validate(userId, conversationId, receipts);
    }
}
