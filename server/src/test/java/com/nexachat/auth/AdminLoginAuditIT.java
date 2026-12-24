package com.nexachat.auth;

import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.auth.model.LoginIssued;
import com.nexachat.auth.support.LoginEventStore;
public class AdminLoginAuditIT extends SecurityITBase {
    private static final Map<String, Object> QUERY = Map.of("purpose", "FRAUD", "days", 30, "page", 0);

    @Autowired public LoginEventStore store;
    @Autowired public TransactionTemplate tx;

    private static String path(Registered user) {
        return "/api/v1/admin/users/" + user.userId() + "/login-history";
    }

    @Test
    public void onlyAdminCanInspectAndCompare() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered user = register(ItPhoneRanges.nextPhone(getClass()));
        Registered mod = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role = 'MODERATOR' WHERE id = ?", mod.userId());
        UUID eventId = jdbcTemplate.queryForObject("SELECT id FROM account_login_events WHERE user_id = ?",
                UUID.class, user.userId());
        String related = "/" + eventId + "/shared-ip";
        for (String url : new String[]{path(user), path(user) + related}) {
            postJson(url, QUERY).andExpect(status().isUnauthorized());
            postJson(url, QUERY, user.accessToken()).andExpect(status().isForbidden());
            postJson(url, QUERY, mod.accessToken()).andExpect(status().isForbidden());
            postJson(url, Map.of("days", 30), admin.accessToken()).andExpect(status().isBadRequest());
            postJson(url, Map.of("purpose", "FRAUD", "days", 31), admin.accessToken())
                    .andExpect(status().isBadRequest());
        }
        jdbcTemplate.update("UPDATE account_login_events SET ip = '2001:db8::5' WHERE user_id <> ?", admin.userId());
        jdbcTemplate.update("""
                INSERT INTO account_login_events(user_id, method, registration, ip)
                VALUES (?, 'EMAIL', false, '2001:db8::5')
                """, mod.userId());
        postJson(path(user), QUERY, admin.accessToken()).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items[0].ip").value("2001:db8::5"))
                .andExpect(jsonPath("$.items[0].registration").value(true));
        postJson(path(user) + related, QUERY, admin.accessToken()).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].userId").value(mod.userId().toString()))
                .andExpect(jsonPath("$.items[0].occurrences").value(2))
                .andExpect(jsonPath("$.items[0].registeredHere").value(true));
        postJson(path(mod) + related, QUERY, admin.accessToken()).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
        assertThat(jdbcTemplate.queryForList("""
                SELECT action FROM admin_audit_log WHERE actor_id = ? AND target_id = ? AND reason = 'FRAUD'
                  AND detail::text NOT LIKE '%2001:db8%' ORDER BY id
                """, String.class, admin.userId(), user.userId().toString()))
                .containsExactly("LOGIN_HISTORY_VIEW", "LOGIN_IP_COMPARE");
        jdbcTemplate.update("UPDATE account_login_events SET occurred_at = now() - interval '31 days' WHERE id = ?", eventId);
        postJson(path(user) + related, QUERY, admin.accessToken()).andExpect(jsonPath("$.items").isEmpty());
        postJson(path(user), QUERY, admin.accessToken()).andExpect(jsonPath("$.items").isEmpty());
        store.purgeExpired();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM account_login_events WHERE id = ?",
                Integer.class, eventId)).isZero();
    }

    @Test
    public void pagesAreScopedToTheRequestedWindowAndAccessRequiresAudit() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered user = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("""
                INSERT INTO account_login_events(user_id, method, registration, occurred_at)
                SELECT ?, 'EMAIL', false, now() - n * interval '1 day' FROM generate_series(1, 10) n
                """, user.userId());
        postJson(path(user), QUERY, admin.accessToken()).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(10)).andExpect(jsonPath("$.hasMore").value(true));
        postJson(path(user), Map.of("purpose", "FRAUD", "days", 30, "page", 1), admin.accessToken())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].method").value("EMAIL"))
                .andExpect(jsonPath("$.hasMore").value(false));
        postJson(path(user), Map.of("purpose", "FRAUD", "days", 1), admin.accessToken())
                .andExpect(jsonPath("$.items.length()").value(1));
        jdbcTemplate.update("UPDATE users SET role = 'MODERATOR' WHERE id = ?", admin.userId());
        postJson(path(user), QUERY, admin.accessToken()).andExpect(status().isForbidden());
    }

    @Test
    public void loginAuditRateLimitCarriesRetryAfterDetailsAndHeader() throws Exception {
        Registered admin = registerAdmin(ADMIN_PHONE);
        Registered user = register(ItPhoneRanges.nextPhone(getClass()));
        for (int attempt = 0; attempt < 10; attempt++) {
            postJson(path(user), QUERY, admin.accessToken()).andExpect(status().isOk());
        }
        postJson(path(user), QUERY, admin.accessToken())
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.error.details.retryAfterSeconds").exists())
                .andExpect(header().string("Retry-After", org.hamcrest.Matchers.matchesPattern("\\d+")));
    }

    @Test
    public void recordsActualIdentifiersButNotRotationFailureOrRollback() throws Exception {
        String phone = ItPhoneRanges.nextPhone(getClass());
        Registered user = register(phone);
        jdbcTemplate.update("UPDATE users SET email = 'test@example.org', email_verified_at = now() WHERE id = ?",
                user.userId());
        postJson("/api/v1/auth/refresh", Map.of("refreshToken", user.refreshToken())).andExpect(status().isOk());
        postJson("/api/v1/auth/login", Map.of("phone", phone, "password", "wrong"))
                .andExpect(status().isUnauthorized());
        login(phone);
        Boolean previous = jdbcTemplate.queryForObject(
                "SELECT web_enabled FROM social_settings WHERE id = 1", Boolean.class);
        jdbcTemplate.update("UPDATE social_settings SET web_enabled = true WHERE id = 1");
        try {
            postJson("/api/social/v1/session/login",
                    Map.of("identifier", "test@example.org", "password", "secret123"), null, request -> {
                        request.setSecure(true);
                        request.addHeader("X-NexaChat-Social-Client", "web");
                        request.setRemoteAddr("192.0.2.7");
                        request.addHeader("X-Forwarded-For", "192.0.2.9");
                        return request;
                    }).andExpect(status().isOk());
        } finally {
            jdbcTemplate.update("UPDATE social_settings SET web_enabled = ? WHERE id = 1", previous);
        }
        tx.executeWithoutResult(status -> {
            store.record(new LoginIssued(user.userId(), LoginIssued.Method.GOOGLE, false));
            status.setRollbackOnly();
        });
        assertThat(jdbcTemplate.queryForList("""
                SELECT method || ':' || registration::text || ':' || host(ip)
                FROM account_login_events WHERE user_id = ? ORDER BY occurred_at
                """, String.class, user.userId()))
                .containsExactly("PHONE:true:127.0.0.1", "PHONE:false:127.0.0.1", "EMAIL:false:192.0.2.7");
    }
}
