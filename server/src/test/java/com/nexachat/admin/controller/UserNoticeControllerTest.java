package com.nexachat.admin.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.GlobalExceptionHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.admin.support.AdminUserNoticeText;
/** Web contract for notices: localized reads and idempotent read acknowledgement. */
public class UserNoticeControllerTest {

    private JdbcTemplate jdbcTemplate;
    private MockMvc mockMvc;

    @BeforeEach
    public void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new UserNoticeController(jdbcTemplate))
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
    }

    @AfterEach
    public void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    public void markReadReturnsNoContentForFirstReadAndIdempotentReplay() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID noticeId = UUID.randomUUID();
        signInAs(userId);
        when(jdbcTemplate.update(contains("UPDATE user_notices"), eq(noticeId), eq(userId)))
                .thenReturn(1)
                .thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("SELECT EXISTS"), eq(Boolean.class),
                eq(noticeId), eq(userId))).thenReturn(true);

        mockMvc.perform(post("/api/v1/users/me/notices/" + noticeId + "/read"))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));
        mockMvc.perform(post("/api/v1/users/me/notices/" + noticeId + "/read"))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        verify(jdbcTemplate).queryForObject(contains("SELECT EXISTS"), eq(Boolean.class),
                eq(noticeId), eq(userId));
    }

    @Test
    public void markReadReturnsNotFoundForForeignOrUnknownNotice() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID foreignNoticeId = UUID.randomUUID();
        signInAs(userId);
        when(jdbcTemplate.update(contains("UPDATE user_notices"), eq(foreignNoticeId), eq(userId)))
                .thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("SELECT EXISTS"), eq(Boolean.class),
                eq(foreignNoticeId), eq(userId))).thenReturn(false);

        mockMvc.perform(post("/api/v1/users/me/notices/" + foreignNoticeId + "/read"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOTICE_NOT_FOUND"));
    }

    @Test
    public void markReadRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/v1/users/me/notices/" + UUID.randomUUID() + "/read"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));

        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    @SuppressWarnings("unchecked")
    void listLocalizesStructuredNoticesAndKeepsCustomAndLegacyBodies() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        UUID customId = UUID.randomUUID();
        UUID legacyId = UUID.randomUUID();
        signInAs(userId);
        when(jdbcTemplate.query(contains("COALESCE(translate_target_lang)"), any(RowMapper.class),
                eq(userId))).thenReturn(List.of("vi"));
        when(jdbcTemplate.query(contains("FROM user_notices WHERE user_id = ?"), any(RowMapper.class),
                eq(userId))).thenAnswer(invocation -> {
            RowMapper<Object> mapper = invocation.getArgument(1);
            ResultSet account = noticeRow(accountId, "stored en", "ACCOUNT", null);
            ResultSet custom = noticeRow(customId, "Custom user text", "MESSAGE", "Custom user text");
            ResultSet legacy = noticeRow(legacyId, "Legacy stored body", "LEGACY", null);
            return List.of(mapper.mapRow(account, 0), mapper.mapRow(custom, 1),
                    mapper.mapRow(legacy, 2));
        });

        mockMvc.perform(get("/api/v1/users/me/notices")
                        .header("Accept-Language", "fr-FR,vi;q=0.9,en;q=0.8"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(accountId.toString()))
                .andExpect(jsonPath("$[0].body").value(AdminUserNoticeText.VI_ACCOUNT_BODY))
                .andExpect(jsonPath("$[0].category").value("ACCOUNT"))
                .andExpect(jsonPath("$[0].custom").value(false))
                .andExpect(jsonPath("$[1].id").value(customId.toString()))
                .andExpect(jsonPath("$[1].body").value("Custom user text"))
                .andExpect(jsonPath("$[1].category").value("MESSAGE"))
                .andExpect(jsonPath("$[1].custom").value(true))
                .andExpect(jsonPath("$[2].id").value(legacyId.toString()))
                .andExpect(jsonPath("$[2].body").value("Legacy stored body"))
                .andExpect(jsonPath("$[2].category").value("LEGACY"))
                .andExpect(jsonPath("$[2].custom").value(false));
    }

    @Test
    @SuppressWarnings("unchecked")
    void listExplicitLangOverridesHeaderAndRejectsUnsupportedLang() throws Exception {
        UUID userId = UUID.randomUUID();
        signInAs(userId);
        when(jdbcTemplate.query(contains("COALESCE(translate_target_lang)"), any(RowMapper.class),
                eq(userId))).thenReturn(List.of("vi"));
        when(jdbcTemplate.query(contains("FROM user_notices WHERE user_id = ?"), any(RowMapper.class),
                eq(userId))).thenAnswer(invocation -> {
            RowMapper<Object> mapper = invocation.getArgument(1);
            ResultSet account = noticeRow(UUID.randomUUID(), "stored en", "ACCOUNT", null);
            return List.of(mapper.mapRow(account, 0));
        });

        mockMvc.perform(get("/api/v1/users/me/notices?lang=en")
                        .header("Accept-Language", "vi-VN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].body").value(AdminUserNoticeText.EN_ACCOUNT_BODY));

        mockMvc.perform(get("/api/v1/users/me/notices?lang=fr"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }

    private static ResultSet noticeRow(UUID id, String body, String category, String userMessage)
            throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getObject("id", UUID.class)).thenReturn(id);
        when(rs.getString("kind")).thenReturn("WARNING");
        when(rs.getString("body")).thenReturn(body);
        when(rs.getObject("alert_id", UUID.class)).thenReturn(null);
        when(rs.getTimestamp("created_at")).thenReturn(Timestamp.from(Instant.now()));
        when(rs.getTimestamp("read_at")).thenReturn(null);
        when(rs.getString("category")).thenReturn(category);
        when(rs.getString("user_message")).thenReturn(userMessage);
        return rs;
    }

    private static void signInAs(UUID userId) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(userId), null, List.of()));
    }
}
