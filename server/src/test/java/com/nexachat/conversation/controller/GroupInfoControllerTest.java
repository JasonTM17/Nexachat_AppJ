package com.nexachat.conversation.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.GlobalExceptionHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/** Additive JSON contract for group-info call state; SQL semantics live in GroupInfoIT. */
public class GroupInfoControllerTest {

    private final UUID user = UUID.randomUUID();
    private final UUID conversation = UUID.randomUUID();
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    public void authenticate() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(user), null, List.of()));
    }

    @AfterEach
    public void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    public void groupInfoKeepsLegacyFieldsAndAddsCallActiveAndCallVideo() throws Exception {
        member();
        overview(new GroupInfoController.Info("Friends", "ALWAYS", 2, 1, 0, 3, true, true));
        MockMvc mvc = mvc();

        MvcResult result = mvc.perform(get("/api/v1/conversations/" + conversation + "/group-info"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.description").value("Friends"))
                .andExpect(jsonPath("$.savePhotos").value("ALWAYS"))
                .andExpect(jsonPath("$.mediaCount").value(2))
                .andExpect(jsonPath("$.starredCount").value(1))
                .andExpect(jsonPath("$.scheduledCount").value(0))
                .andExpect(jsonPath("$.callParticipants").value(3))
                .andExpect(jsonPath("$.callActive").value(true))
                .andExpect(jsonPath("$.callVideo").value(true))
                .andReturn();

        JsonNode body = json.readTree(result.getResponse().getContentAsString());
        assertThat(body.size()).isEqualTo(8);
        assertThat(body.get("callActive").isBoolean()).isTrue();
        assertThat(body.get("callVideo").isBoolean()).isTrue();
    }

    @Test
    public void idleGroupReportsInactiveAudioFlagsAndZeroParticipants() throws Exception {
        member();
        overview(new GroupInfoController.Info("Friends", "DEFAULT", 0, 0, 0, 0, false, false));

        mvc().perform(get("/api/v1/conversations/" + conversation + "/group-info"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.callParticipants").value(0))
                .andExpect(jsonPath("$.callActive").value(false))
                .andExpect(jsonPath("$.callVideo").value(false));
    }

    @Test
    public void audioOnlyCallReportsActiveWithoutVideo() throws Exception {
        member();
        overview(new GroupInfoController.Info("Friends", "NEVER", 0, 0, 0, 2, true, false));

        mvc().perform(get("/api/v1/conversations/" + conversation + "/group-info"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.callParticipants").value(2))
                .andExpect(jsonPath("$.callActive").value(true))
                .andExpect(jsonPath("$.callVideo").value(false));
    }

    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new GroupInfoController(jdbc))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setMessageConverters(new JacksonJsonHttpMessageConverter())
                .build();
    }

    private void member() {
        when(jdbc.query(contains("SELECT c.type, cm.role"),
                ArgumentMatchers.<ResultSetExtractor<String>>any(), any(), any()))
                .thenReturn("MEMBER");
    }

    private void overview(GroupInfoController.Info info) {
        when(jdbc.query(contains("SELECT c.group_description, cm.save_photos"),
                ArgumentMatchers.<ResultSetExtractor<GroupInfoController.Info>>any(), any(), any()))
                .thenReturn(info);
    }
}
