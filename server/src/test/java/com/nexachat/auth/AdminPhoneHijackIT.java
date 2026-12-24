package com.nexachat.auth;

import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * B-H2: an unverified caller must not be able to claim the configured
 * {@code NEXACHAT_ADMIN_PHONES} number, because the next startup sweep would
 * promote that account to {@code ROLE_ADMIN}. Registration refuses the number;
 * operator-seeded accounts are created directly and still reach admin routes
 * once seeded.
 */
public class AdminPhoneHijackIT extends SecurityITBase {

    @AfterEach
    public void cleanAdminPhoneRows() {
        // ADMIN_PHONE lives outside this suite's registered range, so pass it explicitly.
        ItPhoneRanges.clean(jdbcTemplate, AdminPhoneHijackIT.class, ADMIN_PHONE);
    }

    @Test
    public void registrationOfTheConfiguredAdminPhoneIsRefused() throws Exception {
        postJson("/api/v1/auth/register", Map.of(
                        "phone", ADMIN_PHONE,
                        "password", "secret123",
                        "displayName", "Claimant"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PHONE_EXISTS"));

        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM users WHERE phone = ?", Integer.class, ADMIN_PHONE)).isZero();
    }

    @Test
    public void seededOperatorPhoneStillReachesAdminRoutes() throws Exception {
        // Operator-seeded (startup-sweep equivalent) admin: register then set the
        // role directly under the configured operator phone, exactly like
        // promoteConfiguredAdminsOnStartup does.
        Registered operator = registerAdmin(ADMIN_PHONE);

        getWithAuth("/api/v1/admin/overview", operator.accessToken())
                .andExpect(status().isOk());
    }
}
