package com.nexachat.admin;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.GlobalExceptionHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.jdbc.core.JdbcTemplate;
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

import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Web contract for acknowledging staff notices: 204 (also on replay), 404, 401. */
class UserNoticeControllerTest {

    private JdbcTemplate jdbcTemplate;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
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
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void markReadReturnsNoContentForFirstReadAndIdempotentReplay() throws Exception {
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
    void markReadReturnsNotFoundForForeignOrUnknownNotice() throws Exception {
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
    void markReadRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/v1/users/me/notices/" + UUID.randomUUID() + "/read"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));

        verifyNoInteractions(jdbcTemplate);
    }

    private static void signInAs(UUID userId) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(userId), null, List.of()));
    }
}
