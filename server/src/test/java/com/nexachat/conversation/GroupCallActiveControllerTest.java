package com.nexachat.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.RateLimitService;
import com.nexachat.call.CallRegistry;
import com.nexachat.call.TurnCredentialsProvider;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.GlobalExceptionHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.http.MediaType;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Controller-wiring checks for GET /group-call/active that do not need a
 * database: membership refusal, JSON shape, no-store caching and the active
 * rate-limit bucket. Row-level block/expiry/media semantics are covered by
 * GroupCallActiveIT against PostgreSQL.
 */
class GroupCallActiveControllerTest {

    private final UUID user = UUID.randomUUID();
    private final UUID conversation = UUID.randomUUID();
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final TurnCredentialsProvider turn = mock(TurnCredentialsProvider.class);
    private final CallRegistry calls = mock(CallRegistry.class);
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void authenticate() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(user), null, List.of()));
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void activeReturnsLiveSnapshotWithNoStorePrivateCaching() throws Exception {
        member(true);
        snapshot(new GroupCallController.Active(true, 2, true));
        MockMvc mvc = mvc(120);

        MvcResult result = mvc.perform(get("/api/v1/conversations/" + conversation + "/group-call/active")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store, private"))
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.participants").value(2))
                .andExpect(jsonPath("$.video").value(true))
                .andReturn();

        JsonNode body = json.readTree(result.getResponse().getContentAsString());
        assertThat(body.size()).isEqualTo(3);
        assertThat(body.get("participants").isInt()).isTrue();
        assertThat(body.get("active").isBoolean()).isTrue();
        assertThat(body.get("video").isBoolean()).isTrue();
    }

    @Test
    void idleRoomReturnsZeroCountAndFalseFlags() throws Exception {
        member(true);
        snapshot(new GroupCallController.Active(false, 0, false));
        MockMvc mvc = mvc(120);

        mvc.perform(get("/api/v1/conversations/" + conversation + "/group-call/active"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store, private"))
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.participants").value(0))
                .andExpect(jsonPath("$.video").value(false));
    }

    @Test
    void nonMemberIsRefusedWithTheSignalingNotMemberError() throws Exception {
        member(false);
        MockMvc mvc = mvc(120);

        mvc.perform(get("/api/v1/conversations/" + conversation + "/group-call/active")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_MEMBER"));
    }

    @Test
    void activeDiscoveryHasItsOwnRateLimitWithRetryHint() throws Exception {
        member(true);
        snapshot(new GroupCallController.Active(true, 1, false));
        MockMvc mvc = mvc(2);
        String path = "/api/v1/conversations/" + conversation + "/group-call/active";

        mvc.perform(get(path)).andExpect(status().isOk());
        mvc.perform(get(path)).andExpect(status().isOk());
        MvcResult limited = mvc.perform(get(path).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.error.message").value(
                        org.hamcrest.Matchers.containsString("active")))
                .andReturn();
        JsonNode error = json.readTree(limited.getResponse().getContentAsString());
        long retryAfter = error.at("/error/details/retryAfterSeconds").asLong();
        assertThat(retryAfter).isPositive();
        assertThat(limited.getResponse().getHeader("Retry-After"))
                .isEqualTo(String.valueOf(retryAfter));
    }

    private MockMvc mvc(long activePerMinute) {
        GroupCallRateLimiter limiter = new GroupCallRateLimiter(
                new RateLimitService(), 10, 120, activePerMinute, 300, 90, 60);
        return MockMvcBuilders.standaloneSetup(new GroupCallController(jdbc, turn, calls, limiter))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setMessageConverters(new JacksonJsonHttpMessageConverter())
                .build();
    }

    private void member(boolean allowed) {
        when(jdbc.query(contains("FOR KEY SHARE OF m"),
                ArgumentMatchers.<ResultSetExtractor<Boolean>>any(), any(), any()))
                .thenReturn(allowed);
    }

    private void snapshot(GroupCallController.Active active) {
        when(jdbc.query(contains("COALESCE(bool_or(s.video)"),
                ArgumentMatchers.<ResultSetExtractor<GroupCallController.Active>>any(),
                any(), any(), any()))
                .thenReturn(active);
    }
}
