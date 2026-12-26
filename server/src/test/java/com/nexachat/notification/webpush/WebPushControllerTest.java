package com.nexachat.notification.webpush;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.GlobalExceptionHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WebPushControllerTest {

    private WebPushService webPushService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        webPushService = mock(WebPushService.class);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new WebPushController(webPushService))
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
                        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
                        return auth != null && auth.getPrincipal() instanceof JwtPrincipal p ? p : null;
                    }
                })
                .build();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void subscribeAndUnsubscribeRequireAuthAndValidateInputs() throws Exception {
        mockMvc.perform(post("/api/v1/web-push/subscriptions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"endpoint\":\"https://fcm.googleapis.com/fcm/send/a\",\"p256dh\":\"k\",\"auth\":\"a\"}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(webPushService);

        UUID userId = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(userId), null, List.of()));

        mockMvc.perform(post("/api/v1/web-push/subscriptions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("User-Agent", "Mozilla/5.0")
                        .content("{\"endpoint\":\"https://fcm.googleapis.com/fcm/send/a\",\"p256dh\":\"k\",\"auth\":\"a\"}"))
                .andExpect(status().isNoContent());
        verify(webPushService).upsertSubscription(userId, "https://fcm.googleapis.com/fcm/send/a", "k", "a", "Mozilla/5.0");

        mockMvc.perform(delete("/api/v1/web-push/subscriptions"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        mockMvc.perform(delete("/api/v1/web-push/subscriptions")
                        .param("endpoint", "https://fcm.googleapis.com/fcm/send/a"))
                .andExpect(status().isNoContent());
        verify(webPushService).deleteSubscription(userId, "https://fcm.googleapis.com/fcm/send/a");
    }
}
