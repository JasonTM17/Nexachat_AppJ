package com.nexachat.auth;

import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import java.util.Map;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * CORS contract of the admin console routes. The console is served from a
 * dedicated origin, so the session-issue routes and logout revocation route
 * are registered separately from the broad application CORS configuration.
 */
public class AdminConsoleCorsIT extends SecurityITBase {

    private static final String ADMIN_ORIGIN = "https://admin.nexachat.test";

    @DynamicPropertySource
    public static void adminConsoleCorsProperties(DynamicPropertyRegistry registry) {
        registry.add("nexachat.admin.allowed-origins", () -> ADMIN_ORIGIN);
    }

    @Test
    public void logoutPreflightAllowsTheAdminConsoleToRevokeItsHttpOnlyCookie() throws Exception {
        preflight("/api/v1/auth/logout", ADMIN_ORIGIN, "POST", "authorization,content-type")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ADMIN_ORIGIN))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"));
    }

    @Test
    public void sessionPreflightsRejectUnregisteredOriginsAndUnexpectedMethods() throws Exception {
        for (String path : new String[]{"/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout"}) {
            for (String origin : new String[]{"https://evil.example.com", ADMIN_ORIGIN + ".example.com", "null"}) {
                preflight(path, origin, "POST", "content-type")
                        .andExpect(status().isForbidden())
                        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
                        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS));
            }
            preflight(path, ADMIN_ORIGIN, "DELETE", "content-type")
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS));
        }
    }

    @Test
    public void adminDataRoutesRemainBearerOnly() throws Exception {
        preflight("/api/v1/admin/me", ADMIN_ORIGIN, "GET", "authorization")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ADMIN_ORIGIN))
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS));
    }

    @Test
    public void loginAndRefreshPreflightsAdmitTheProtectedBrowserSessionHeaders() throws Exception {
        for (String path : new String[]{"/api/v1/auth/login", "/api/v1/auth/refresh"}) {
            String custom = path.endsWith("/login") ? "x-nexachat-admin-session" : "idempotency-key";
            preflight(path, ADMIN_ORIGIN, "POST", "content-type," + custom)
                    .andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ADMIN_ORIGIN))
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"))
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS,
                            org.hamcrest.Matchers.containsString(custom)));
        }
    }

    @Test
    public void realLogoutFromAdminConsoleOriginRevokesTheRefreshToken() throws Exception {
        Registered user = register(ItPhoneRanges.phoneFor(AdminConsoleCorsIT.class, "+84377001001-key"));

        mockMvc.perform(post("/api/v1/auth/logout")
                        .header(HttpHeaders.ORIGIN, ADMIN_ORIGIN)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", user.refreshToken()))))
                .andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ADMIN_ORIGIN));

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", user.refreshToken()))))
                .andExpect(status().isUnauthorized());
    }

    private ResultActions preflight(String path, String origin, String method, String headers) throws Exception {
        return mockMvc.perform(options(path)
                .header(HttpHeaders.ORIGIN, origin)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, method)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, headers));
    }
}
