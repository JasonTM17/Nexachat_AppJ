package com.nexachat.auth;

import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * B-M3 end-to-end: deleting an account through {@code DELETE /api/v1/users/me}
 * must scrub {@code users.bio} and remove the account's
 * {@code activity_notifications} and {@code user_notices} rows — not just the
 * rows the earlier scrub already covered.
 */
public class AccountDeletionScrubIT extends SecurityITBase {

    @Test
    public void accountDeletionScrubsBioActivityNotificationsAndUserNotices() throws Exception {
        // SecurityITBase truncates users before each test, so fixed phones are safe.
        String phone = ItPhoneRanges.phoneFor(AccountDeletionScrubIT.class, "victim");
        Registered user = register(phone);
        jdbcTemplate.update("UPDATE users SET cover_url = ? WHERE id = ?",
                "/api/v1/files/avatars/" + UUID.randomUUID() + ".jpg", user.userId());
        UUID actorId = register(ItPhoneRanges.phoneFor(AccountDeletionScrubIT.class, "actor")).userId();

        patchWithAuth("/api/v1/users/me", Map.of("bio", "private bio text"),
                        user.accessToken())
                .andExpect(status().isOk());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT bio FROM users WHERE id = ?", String.class, user.userId()))
                .isEqualTo("private bio text");

        jdbcTemplate.update("""
                INSERT INTO activity_notifications (id, recipient_id, actor_id, kind, target_id)
                VALUES (?, ?, ?, 'CONTACT_ADDED', ?)
                """, UUID.randomUUID(), user.userId(), actorId, UUID.randomUUID());
        jdbcTemplate.update(
                "INSERT INTO user_notices (id, user_id, kind, body) VALUES (?, ?, 'WARNING', 'review')",
                UUID.randomUUID(), user.userId());
        jdbcTemplate.update(
                "INSERT INTO user_follows (follower_id, followee_id) VALUES (?, ?)",
                user.userId(), actorId);
        jdbcTemplate.update(
                "INSERT INTO user_follows (follower_id, followee_id) VALUES (?, ?)",
                actorId, user.userId());

        mockMvc.perform(delete("/api/v1/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("password", "secret123"))))
                .andExpect(status().isNoContent());

        assertThat(jdbcTemplate.queryForObject(
                "SELECT bio FROM users WHERE id = ?", String.class, user.userId())).isNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT cover_url FROM users WHERE id = ?", String.class, user.userId())).isNull();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM account_login_events WHERE user_id = ?",
                Integer.class, user.userId())).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT deleted_at IS NOT NULL FROM users WHERE id = ?", Boolean.class, user.userId()))
                .isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM activity_notifications WHERE recipient_id = ? OR actor_id = ?",
                Integer.class, user.userId(), user.userId())).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM user_notices WHERE user_id = ?", Integer.class, user.userId()))
                .isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM user_follows WHERE follower_id = ? OR followee_id = ?",
                Integer.class, user.userId(), user.userId()))
                .isZero();
    }
}
