package com.nexachat.auth;

import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * B-H2: registering the configured {@code NEXACHAT_ADMIN_PHONES} number
 * without any OTP proof must NOT yield {@code ROLE_ADMIN}. The account stays
 * USER and admin routes answer 403 for it (the startup sweep — not the
 * register path — is what promotes operator-seeded accounts).
 */
class AdminPhoneHijackIT extends SecurityITBase {

    @AfterEach
    void cleanAdminPhoneRows() {
        // ADMIN_PHONE lives outside this suite's registered range, so pass it explicitly.
        ItPhoneRanges.clean(jdbcTemplate, AdminPhoneHijackIT.class, ADMIN_PHONE);
    }

    @Test
    void unverifiedRegistrationOfTheConfiguredAdminPhoneStaysUser() throws Exception {
        Registered attacker = register(ADMIN_PHONE);

        // The account exists and can authenticate, but holds no staff role.
        login(ADMIN_PHONE);

        getWithAuth("/api/v1/admin/overview", attacker.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));

        getWithAuth("/api/v1/admin/rules", attacker.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    @Test
    void seededOperatorPhoneStillReachesAdminRoutes() throws Exception {
        // Operator-seeded (startup-sweep equivalent) admin: register then set the
        // role directly, exactly like promoteConfiguredAdminsOnStartup does.
        Registered operator = registerAdmin(ADMIN_PHONE);

        getWithAuth("/api/v1/admin/overview", operator.accessToken())
                .andExpect(status().isOk());
    }
}
