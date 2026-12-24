package com.nexachat.auth;

import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.admin.service.AlertRuleService;
import com.nexachat.admin.service.AlertService;
import com.nexachat.admin.service.AdminUserService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.e2ee.service.E2eeSettingsService;
import com.nexachat.feed.admin.service.AdminFeedService;
import com.nexachat.report.admin.service.AdminSafetyReportService;
import com.nexachat.social.service.SocialSettingsService;
import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletRequest;
import java.time.Instant;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
/**
 * Live-actor enforcement inside admin service transactions: even when a stale
 * request authority still claims ADMIN, a demoted, suspended or deleted actor
 * is rejected by the FOR SHARE database re-check before any mutation happens.
 */
class AdminLiveAuthorityIT extends SecurityITBase {

    @Autowired
    private AlertRuleService alertRuleService;
    @Autowired
    private AlertService alertService;
    @Autowired
    private SocialSettingsService socialSettingsService;
    @Autowired
    private AdminFeedService adminFeedService;
    @Autowired
    private E2eeSettingsService e2eeSettingsService;
    @Autowired
    private AdminSafetyReportService adminSafetyReportService;
    @Autowired
    private AdminUserService adminUserService;
    @Autowired
    private AdminStepUpService adminStepUpService;

    private UUID createAlertFixture(UUID senderId) {
        UUID chat = jdbcTemplate.queryForObject("""
                INSERT INTO conversations (type, created_by, direct_key)
                VALUES ('DIRECT', ?, ?) RETURNING id
                """, UUID.class, senderId, "live-authority-" + UUID.randomUUID());
        UUID message = jdbcTemplate.queryForObject("""
                INSERT INTO messages (conversation_id, sender_id, client_message_id, type, content)
                VALUES (?, ?, gen_random_uuid(), 'TEXT', 'live authority alert body') RETURNING id
                """, UUID.class, chat, senderId);
        return jdbcTemplate.queryForObject("""
                INSERT INTO message_alerts
                    (message_id, conversation_id, sender_id, message_seq, category, severity,
                     matched_rule_ids, snippet, status)
                VALUES (?, ?, ?, 1, 'CUSTOM', 'LOW', '{}'::uuid[], 'snippet', 'OPEN')
                RETURNING id
                """, UUID.class, message, chat, senderId);
    }

    @Test
    void demotedActorWithStaleAdminRoleIsRejectedByEveryRepresentativeService() throws Exception {
        Registered actor = register(ItPhoneRanges.nextPhone(getClass()));
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", actor.userId());
        UUID alertId = createAlertFixture(target.userId());
        UUID randomReportId = UUID.randomUUID();

        // Demote in the database without touching the caller's stale role claim.
        jdbcTemplate.update("UPDATE users SET role = 'AUDITOR' WHERE id = ?", actor.userId());

        ApiException rule = catchThrowableOfType(ApiException.class,
                () -> alertRuleService.create("stale rule", "CUSTOM", "LOW", "KEYWORD", "probe",
                        null, null, true, null, actor.userId(), User.Role.ADMIN, "127.0.0.1"));
        assertThat(rule.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);

        ApiException note = catchThrowableOfType(ApiException.class,
                () -> alertService.addNote(alertId, "stale note", actor.userId(),
                        User.Role.ADMIN, "127.0.0.1"));
        assertThat(note.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);

        ApiException social = catchThrowableOfType(ApiException.class,
                () -> socialSettingsService.updateFlags(1L, true, true, null, actor.userId(),
                        User.Role.ADMIN, "127.0.0.1"));
        assertThat(social.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);

        ApiException feed = catchThrowableOfType(ApiException.class,
                () -> adminFeedService.hidePost(actor.userId(), User.Role.ADMIN, UUID.randomUUID(),
                        "stale hide", "127.0.0.1"));
        assertThat(feed.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);

        ApiException e2ee = catchThrowableOfType(ApiException.class,
                () -> e2eeSettingsService.updatePolicy(1L, null, false, null, 10, "stale update",
                        actor.userId(), User.Role.ADMIN, "127.0.0.1"));
        assertThat(e2ee.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);

        ApiException report = catchThrowableOfType(ApiException.class,
                () -> adminSafetyReportService.resolve(actor.userId(), User.Role.ADMIN,
                        randomReportId, "REVIEWED", "stale resolve", "127.0.0.1"));
        assertThat(report.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);

        // No side effects from any rejected call.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM alert_notes WHERE alert_id = ?", Integer.class, alertId))
                .isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM alert_rules WHERE name = 'stale rule'", Integer.class))
                .isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT revision FROM social_settings WHERE id = 1", Long.class)).isEqualTo(1L);
    }

    @Test
    void suspendedOrDeletedActorWithStaleAdminRoleIsRejectedByServices() throws Exception {
        Registered actor = register(ItPhoneRanges.nextPhone(getClass()));
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", actor.userId());
        UUID alertId = createAlertFixture(target.userId());

        for (String state : new String[]{
                "UPDATE users SET suspended_at = now() WHERE id = ?",
                "UPDATE users SET suspended_at = NULL, deleted_at = now() WHERE id = ?"}) {
            jdbcTemplate.update("UPDATE users SET suspended_at = NULL, deleted_at = NULL WHERE id = ?",
                    actor.userId());
            jdbcTemplate.update(state, actor.userId());

            ApiException note = catchThrowableOfType(ApiException.class,
                    () -> alertService.addNote(alertId, "inactive note", actor.userId(),
                            User.Role.ADMIN, "127.0.0.1"));
            assertThat(note.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);

            ApiException suspend = catchThrowableOfType(ApiException.class,
                    () -> adminUserService.suspend(target.userId(), "inactive suspend",
                            actor.userId(), User.Role.ADMIN, "127.0.0.1"));
            assertThat(suspend.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);

            ApiException feed = catchThrowableOfType(ApiException.class,
                    () -> adminFeedService.hidePost(actor.userId(), User.Role.ADMIN,
                            UUID.randomUUID(), "inactive hide", "127.0.0.1"));
            assertThat(feed.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);

            JwtPrincipal principal = new JwtPrincipal(actor.userId(), Instant.now().minusSeconds(2),
                    Instant.now().plusSeconds(600), 0L);
            ApiException stepUp = catchThrowableOfType(ApiException.class,
                    () -> adminStepUpService.issue(principal, "ROLE_CHANGE", "secret123",
                            null, null, "127.0.0.1", new MockHttpServletRequest()));
            assertThat(stepUp.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);
        }
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM alert_notes WHERE alert_id = ?", Integer.class, alertId))
                .isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT suspended_at IS NULL FROM users WHERE id = ?", Boolean.class, target.userId()))
                .isTrue();
    }
}
