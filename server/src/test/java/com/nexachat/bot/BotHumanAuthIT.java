package com.nexachat.bot;


import com.nexachat.bot.support.BotCatalog;
import com.nexachat.auth.service.AuthService;
import com.nexachat.auth.service.TokenService;
import com.nexachat.auth.dto.ChangePasswordRequest;
import com.nexachat.auth.dto.LoginRequest;
import com.nexachat.auth.dto.RefreshRequest;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import com.nexachat.ws.config.StompAuthChannelInterceptor;
import com.nexachat.ws.model.StompUserPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ExecutorSubscribableChannel;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Human credential/JWT/STOMP boundary evidence: BOT identities are rejected on
 * every human admission path (REST JWT, STOMP CONNECT/SEND, credential/token
 * services, credential SQL triggers) while HUMAN registration, refresh,
 * suspension and password flows keep their existing policy. No OAuth provider
 * is contacted; Google credential SQL is proven through the database triggers.
 */
class BotHumanAuthIT extends BotTestSupport {

    @Autowired
    private AuthService authService;

    @Autowired
    private TokenService tokenService;

    @Autowired
    private StompAuthChannelInterceptor stompInterceptor;

    private final MessageChannel stompChannel = new ExecutorSubscribableChannel();
    private static final AtomicInteger HTTP_PHONE_SEQUENCE = new AtomicInteger(0);

    /**
     * Valid Vietnamese mobile number for HTTP auth flows. The class's DB-fixture
     * range (+84504) is not a valid libphonenumber mobile prefix, so HTTP
     * registration uses this bounded +8432 range (valid 032 mobile prefix, not
     * overlapping any registered IT range or the reserved +849 stem); every test truncates users
     * first and the registered accounts are removed at the end of the test.
     */
    private static String nextHttpPhone() {
        return "+8432" + String.format("%07d", HTTP_PHONE_SEQUENCE.incrementAndGet());
    }

    // ------------------------------------------------------- forged JWT/STOMP

    @Test
    void forgedBotJwtIsRejectedByRestAndStompWhileHumanPoliciesStayIntact() throws Exception {
        Actor human = newUser("Human");
        getAs(human, "/api/v1/users/me").andExpect(status().isOk());

        UUID dynamicBotId = createBotUser("Forged Dynamic Bot");
        for (UUID botId : java.util.List.of(BotCatalog.all().getFirst().id(), dynamicBotId)) {
            User bot = userRepository.findById(botId).orElseThrow();
            String forgedToken = jwtService.generateAccessToken(bot);

            mockMvc.perform(get("/api/v1/users/me")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + forgedToken))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code").value("ACCOUNT_SUSPENDED"));
            mockMvc.perform(get("/api/v1/bots")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + forgedToken))
                    .andExpect(status().isForbidden());

            // CONNECT: the forged bearer token never opens a human STOMP session.
            StompHeaderAccessor connectAccessor = StompHeaderAccessor.create(StompCommand.CONNECT);
            connectAccessor.setSessionId("bot-connect-" + UUID.randomUUID());
            connectAccessor.setNativeHeader("Authorization", "Bearer " + forgedToken);
            assertThat(stompInterceptor.preSend(message(connectAccessor), stompChannel)).isNull();

            // SEND: a forged BOT principal cannot reach an application destination.
            StompHeaderAccessor sendAccessor = StompHeaderAccessor.create(StompCommand.SEND);
            sendAccessor.setSessionId("bot-send-" + UUID.randomUUID());
            sendAccessor.setDestination("/app/conversations/" + UUID.randomUUID() + "/typing");
            sendAccessor.setUser(new StompUserPrincipal(
                    botId, Instant.now().minusSeconds(10), Instant.now().plusSeconds(300)));
            assertThat(stompInterceptor.preSend(message(sendAccessor), stompChannel)).isNull();
        }

        // HUMAN STOMP admission still succeeds with a real token.
        StompHeaderAccessor humanConnect = StompHeaderAccessor.create(StompCommand.CONNECT);
        humanConnect.setSessionId("human-connect-" + UUID.randomUUID());
        humanConnect.setNativeHeader("Authorization", "Bearer " + human.token());
        Message<?> accepted = stompInterceptor.preSend(message(humanConnect), stompChannel);
        assertThat(accepted).isNotNull();
        StompUserPrincipal principal = (StompUserPrincipal) MessageHeaderAccessor
                .getAccessor(accepted, StompHeaderAccessor.class).getUser();
        assertThat(principal.userId()).isEqualTo(human.id());

        // Suspended HUMAN policy is preserved (403 ACCOUNT_SUSPENDED, not a BOT-only path).
        Actor suspended = newUser("Suspended Human");
        jdbcTemplate.update("UPDATE users SET suspended_at = now(), suspended_reason = 'Policy check' WHERE id = ?",
                suspended.id());
        mockMvc.perform(get("/api/v1/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + suspended.token()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("ACCOUNT_SUSPENDED"));
    }

    // ---------------------------------------- service and credential SQL guards

    @Test
    void botCredentialServicePathsAndSqlGuardsRejectBots() {
        UUID botId = createBotUser("Service Guard Bot");
        User bot = userRepository.findById(botId).orElseThrow();
        assertThat(bot.isBot()).isTrue();

        ApiException issueFailure = catchThrowableOfType(ApiException.class,
                () -> tokenService.issue(bot, "it-device"));
        assertThat(issueFailure.getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(countRows("SELECT count(*) FROM refresh_tokens WHERE user_id = ?", botId)).isZero();

        ApiException refreshFailure = catchThrowableOfType(ApiException.class,
                () -> authService.refresh(new RefreshRequest("not-a-bot-refresh-token"), "it-device"));
        assertThat(refreshFailure.getCode()).isEqualTo(ApiErrorCode.TOKEN_INVALID);

        ApiException loginFailure = catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest("+84900000000", "secret123"), "it-device"));
        assertThat(loginFailure.getCode()).isEqualTo(ApiErrorCode.INVALID_CREDENTIALS);

        ApiException changeFailure = catchThrowableOfType(ApiException.class,
                () -> authService.changePassword(botId,
                        new ChangePasswordRequest("old-password", "new-password-1", null)));
        assertThat(changeFailure.getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND);

        ApiException resetFailure = catchThrowableOfType(ApiException.class,
                () -> authService.resetPassword(botId, "new-password-1"));
        assertThat(resetFailure.getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(countRows("SELECT count(*) FROM refresh_tokens WHERE user_id = ?", botId)).isZero();

        // Direct SQL credential writers stay closed for BOT parents (final defense,
        // including Google link identities without any live OAuth exchange).
        assertThat(jdbcRejectsBot("""
                INSERT INTO refresh_tokens (user_id, token_hash, expires_at)
                VALUES (?, ?, now() + interval '1 day')
                """, "refresh_tokens cannot reference BOT account", botId, "a".repeat(64))).isTrue();
        assertThat(jdbcRejectsBot("""
                INSERT INTO email_otps (id, user_id, purpose, email, code_hash, expires_at, created_at)
                VALUES (?, ?, 'VERIFY_EMAIL', 'bot@example.com', ?, now() + interval '10 minutes', now())
                """, "email_otps cannot reference BOT account",
                UUID.randomUUID(), botId, "b".repeat(64))).isTrue();
        assertThat(jdbcRejectsBot("""
                INSERT INTO user_identities (user_id, provider, subject)
                VALUES (?, 'google', 'bot-google-subject')
                """, "user_identities cannot reference BOT account", botId)).isTrue();
        assertThat(jdbcRejectsBot("""
                INSERT INTO user_device_tokens (user_id, token)
                VALUES (?, 'bot-device-token')
                """, "user_device_tokens cannot reference BOT account", botId)).isTrue();
        assertThat(jdbcRejectsBot("""
                INSERT INTO e2ee_devices (id, user_id, public_key)
                VALUES (?, ?, ?)
                """, "e2ee_devices cannot reference BOT account",
                UUID.randomUUID(), botId, new byte[32])).isTrue();
    }

    // ----------------------------------------- preserved HUMAN auth policy

    @Test
    void humanRegistrationLoginRefreshAndPasswordPolicyIsPreserved() throws Exception {
        String phone = nextHttpPhone();
        MvcResult registered = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "phone", phone,
                                "password", "secret123",
                                "displayName", "Human Policy"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accessToken").isString())
                .andExpect(jsonPath("$.refreshToken").isString())
                .andReturn();
        var registeredBody = objectMapper.readTree(registered.getResponse().getContentAsString());
        String refreshToken1 = registeredBody.get("refreshToken").asText();

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "phone", phone, "password", "secret123"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isString());

        MvcResult rotated = mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", refreshToken1))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refreshToken").isString())
                .andReturn();
        String accessToken2 = objectMapper.readTree(rotated.getResponse().getContentAsString())
                .get("accessToken").asText();
        String refreshToken2 = objectMapper.readTree(rotated.getResponse().getContentAsString())
                .get("refreshToken").asText();
        assertThat(refreshToken2).isNotEqualTo(refreshToken1);

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", refreshToken1))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_REUSED"));

        // HUMAN password change stays available (BOT guards do not close human policy).
        String phone2 = nextHttpPhone();
        MvcResult second = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "phone", phone2, "password", "secret123", "displayName", "Password Human"))))
                .andExpect(status().isCreated())
                .andReturn();
        String secondAccess = objectMapper.readTree(second.getResponse().getContentAsString())
                .get("accessToken").asText();
        mockMvc.perform(patch("/api/v1/auth/password")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + secondAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "oldPassword", "secret123", "newPassword", "newsecret123"))))
                .andExpect(status().isNoContent());
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "phone", phone2, "password", "newsecret123"))))
                .andExpect(status().isOk());

        assertThat(accessToken2).isNotBlank();
        assertThat(countRows("SELECT count(*) FROM users WHERE phone = ? AND account_kind = 'HUMAN'", phone))
                .isEqualTo(1);
        jdbcTemplate.update("DELETE FROM users WHERE phone IN (?, ?)", phone, phone2);
    }

    // -------------------------------------------------------------- helpers

    private UUID createBotUser(String displayName) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO users (id, display_name, show_presence, show_seen,
                                   suspended_at, suspended_reason, account_kind)
                VALUES (?, ?, FALSE, FALSE, now(), 'Bot identity', 'BOT')
                """, id, displayName);
        return id;
    }

    private boolean jdbcRejectsBot(String sql, String expectedMessage, Object... args) {
        try {
            jdbcTemplate.update(sql, args);
            return false;
        } catch (DataIntegrityViolationException failure) {
            return failure.getMessage() != null && failure.getMessage().contains(expectedMessage);
        }
    }

    private static Message<?> message(StompHeaderAccessor accessor) {
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }
}
