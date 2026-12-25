package com.nexachat.conversation;


import com.nexachat.conversation.controller.GroupCallController;
import com.nexachat.conversation.support.GroupCallRateLimiter;
import com.nexachat.conversation.event.GroupCallStateEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.call.service.CallRegistry;
import com.nexachat.call.service.TurnCredentialsProvider;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
        snapshot(null);
        MockMvc mvc = mvc(120);

        mvc.perform(get("/api/v1/conversations/" + conversation + "/group-call/active")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_MEMBER"));
    }

    @Test
    void activeDiscoveryHasItsOwnRateLimitWithRetryHint() throws Exception {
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

    @Test
    void joinAndLeaveEmitStartedOnlyOnZeroToOneAndEndedOnlyOnLastLeave() throws Exception {
        List<GroupCallStateEvent> emitted = new ArrayList<>();
        GroupCallRateLimiter limiter = new GroupCallRateLimiter(
                new RateLimitService(), 10, 120, 120, 300, 90, 60);
        GroupCallController controller = new GroupCallController(
                jdbc, turn, calls, limiter, event -> {
                    if (event instanceof GroupCallStateEvent e) {
                        emitted.add(e);
                    }
                });
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setMessageConverters(new JacksonJsonHttpMessageConverter())
                .build();

        when(jdbc.query(contains("FOR NO KEY UPDATE OF c"),
                ArgumentMatchers.<ResultSetExtractor<Boolean>>any(), any(), any()))
                .thenReturn(true);
        member(true);
        when(calls.activeCallForUser(user)).thenReturn(Optional.empty());
        when(turn.currentIceConfig()).thenReturn(new com.nexachat.call.config.CallIceConfig(List.of(), 3600));
        when(jdbc.query(contains("SELECT s.id, s.conversation_id"),
                ArgumentMatchers.<ResultSetExtractor<Object>>any(), any()))
                .thenReturn(null);
        when(jdbc.query(contains("SELECT s.id,u.display_name"),
                ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<GroupCallController.Peer>>any(),
                any(), any(), any(), any()))
                .thenReturn(List.of());
        when(jdbc.query(contains("SELECT title FROM conversations"),
                ArgumentMatchers.<ResultSetExtractor<String>>any(), any()))
                .thenReturn("Core Team");
        when(jdbc.query(contains("SELECT display_name FROM users"),
                ArgumentMatchers.<ResultSetExtractor<String>>any(), any()))
                .thenReturn("Alice");
        when(jdbc.queryForObject(contains("SELECT count(*) FROM group_call_sessions"),
                ArgumentMatchers.eq(Integer.class), any()))
                .thenReturn(0, 0, 1, 1);
        when(jdbc.update(contains("INSERT INTO group_call_sessions"),
                any(), any(), any(), anyBoolean()))
                .thenReturn(1, 1, 0);

        String joinPath = "/api/v1/conversations/" + conversation + "/group-call/join";
        String leavePath = "/api/v1/conversations/" + conversation + "/group-call/leave";

        // 0 -> 1 emits started=true
        mvc.perform(post(joinPath).contentType(MediaType.APPLICATION_JSON).content("{\"video\":true}"))
                .andExpect(status().isOk());
        org.mockito.InOrder joinLockOrder = org.mockito.Mockito.inOrder(jdbc);
        joinLockOrder.verify(jdbc).queryForList(
                contains("FROM users WHERE id=? FOR NO KEY UPDATE"),
                ArgumentMatchers.eq(UUID.class), ArgumentMatchers.eq(user));
        joinLockOrder.verify(jdbc).query(contains("FOR NO KEY UPDATE OF c"),
                ArgumentMatchers.<ResultSetExtractor<Boolean>>any(), any(), any());
        // 1 -> 2 emits started=false
        mvc.perform(post(joinPath).contentType(MediaType.APPLICATION_JSON).content("{\"video\":false}"))
                .andExpect(status().isOk());
        // idempotent/raced insert == 0 emits nothing
        mvc.perform(post(joinPath).contentType(MediaType.APPLICATION_JSON).content("{\"video\":true}"))
                .andExpect(status().is4xxClientError());

        assertThat(emitted).hasSize(2);
        assertThat(emitted.get(0).started()).isTrue();
        assertThat(emitted.get(0).video()).isTrue();
        assertThat(emitted.get(0).groupTitle()).isEqualTo("Core Team");
        assertThat(emitted.get(1).started()).isFalse();
        assertThat(emitted.get(1).ended()).isFalse();

        // last leave emits ended=true
        UUID sid = UUID.randomUUID();
        when(jdbc.update(contains("DELETE FROM group_call_sessions WHERE id=?"), any(), any(), any()))
                .thenReturn(1);
        snapshot(new GroupCallController.Active(false, 0, false));
        mvc.perform(post(leavePath).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sessionId\":\"" + sid + "\"}"))
                .andExpect(status().isNoContent());

        assertThat(emitted).hasSize(3);
        assertThat(emitted.get(2).ended()).isTrue();
        assertThat(emitted.get(2).started()).isFalse();
    }

    @Test
    public void lastLeavePostsCallEndedSystemMessageOnlyWhenRoomBecomesEmpty() throws Exception {
        com.nexachat.message.service.MessageService messages =
                org.mockito.Mockito.mock(com.nexachat.message.service.MessageService.class);
        GroupCallRateLimiter limiter = new GroupCallRateLimiter(
                new RateLimitService(), 10, 120, 120, 300, 90, 60);
        GroupCallController controller = new GroupCallController(
                jdbc, turn, calls, limiter, event -> {}, messages);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setMessageConverters(new JacksonJsonHttpMessageConverter())
                .build();

        when(jdbc.query(contains("FOR NO KEY UPDATE OF c"),
                ArgumentMatchers.<ResultSetExtractor<Boolean>>any(), any(), any()))
                .thenReturn(true);
        member(true);
        when(jdbc.query(contains("SELECT title FROM conversations"),
                ArgumentMatchers.<ResultSetExtractor<String>>any(), any()))
                .thenReturn("Nhóm thuyết trình");
        when(jdbc.query(contains("SELECT display_name FROM users"),
                ArgumentMatchers.<ResultSetExtractor<String>>any(), any()))
                .thenReturn("Admin");
        when(jdbc.update(contains("DELETE FROM group_call_sessions WHERE id=?"), any(), any(), any()))
                .thenReturn(1);
        when(jdbc.query(contains("COALESCE(bool_or(s.video), false)"),
                ArgumentMatchers.<ResultSetExtractor<GroupCallController.Active>>any(), any()))
                .thenReturn(
                        new GroupCallController.Active(true, 2, true),
                        new GroupCallController.Active(true, 1, true),
                        new GroupCallController.Active(true, 1, true),
                        new GroupCallController.Active(false, 0, false));

        String leavePath = "/api/v1/conversations/" + conversation + "/group-call/leave";
        // First leave keeps 1 participant: no system message yet.
        mvc.perform(post(leavePath).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sessionId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isNoContent());
        org.mockito.Mockito.verifyNoInteractions(messages);

        // Last leave empties the room: post video CALL|COMPLETED system message.
        mvc.perform(post(leavePath).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sessionId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isNoContent());
        org.mockito.Mockito.verify(messages).postSystemMessage(
                user, conversation, "CALL|COMPLETED|0|" + user + "|VIDEO");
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
        when(jdbc.query(contains("SELECT live.participants, live.video"),
                ArgumentMatchers.<ResultSetExtractor<GroupCallController.Active>>any(),
                any(), any(), any(), any()))
                .thenReturn(active);
    }
}
