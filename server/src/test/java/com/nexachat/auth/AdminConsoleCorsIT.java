package com.nexachat.auth;

import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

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
class AdminConsoleCorsIT extends SecurityITBase {

    private static final String ADMIN_ORIGIN = "https://admin.nexachat.test";

    @DynamicPropertySource
    static void adminConsoleCorsProperties(DynamicPropertyRegistry registry) {
        registry.add("nexachat.admin.allowed-origins", () -> ADMIN_ORIGIN);
    }

    @Test
    void logoutPreflightAdmitsTheAdminConsoleOrigin() throws Exception {
        logoutPreflight(ADMIN_ORIGIN)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ADMIN_ORIGIN))
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS));
    }

    @Test
    void logoutPreflightRejectsAnUnregisteredOrigin() throws Exception {
        logoutPreflight("https://evil.example.com")
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    @Test
    void loginAndRefreshPreflightsStillAdmitTheAdminConsoleOrigin() throws Exception {
        for (String path : new String[]{"/api/v1/auth/login", "/api/v1/auth/refresh"}) {
            mockMvc.perform(options(path)
                            .header(HttpHeaders.ORIGIN, ADMIN_ORIGIN)
                            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "content-type"))
                    .andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ADMIN_ORIGIN));
        }
    }

    @Test
    void realLogoutFromAdminConsoleOriginRevokesTheRefreshToken() throws Exception {
        Registered user = register(ItPhoneRanges.phoneFor(AdminConsoleCorsIT.class, "+84377001001-key"));

        mockMvc.perform(post("/api/v1/auth/logout")
                        .header(HttpHeaders.ORIGIN, ADMIN_ORIGIN)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", user.refreshToken()))))
                .andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ADMIN_ORIGIN));

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", user.refreshToken()))))
                .andExpect(status().isUnauthorized());
    }

    private org.springframework.test.web.servlet.ResultActions logoutPreflight(String origin) throws Exception {
        return mockMvc.perform(options("/api/v1/auth/logout")
                .header(HttpHeaders.ORIGIN, origin)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,content-type"));
    }
}
