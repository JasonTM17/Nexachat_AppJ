package com.nexachat.auth;

import com.nexachat.admin.service.AdminAuditExportService;
import com.nexachat.admin.service.AdminAuditGovernanceService;
import com.nexachat.admin.service.AdminAuditSavedViewService;
import com.nexachat.admin.service.AdminNotificationService;
import com.nexachat.admin.service.AdminOpsSettingsService;
import com.nexachat.admin.service.AdminRetentionService;
import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.admin.service.AdminUserDataService;
import com.nexachat.admin.service.AdminUserService;
import com.nexachat.admin.service.AlertRuleService;
import com.nexachat.admin.service.AlertService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.e2ee.service.E2eeSettingsService;
import com.nexachat.feed.admin.service.AdminFeedService;
import com.nexachat.report.admin.service.AdminSafetyReportService;
import com.nexachat.social.service.SocialSettingsService;
import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.testutil.TestWaits;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletRequest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
    @Autowired
    private AdminAuditExportService adminAuditExportService;
    @Autowired
    private AdminAuditGovernanceService adminAuditGovernanceService;
    @Autowired
    private AdminAuditSavedViewService adminAuditSavedViewService;
    @Autowired
    private AdminNotificationService adminNotificationService;
    @Autowired
    private AdminOpsSettingsService adminOpsSettingsService;
    @Autowired
    private AdminRetentionService adminRetentionService;
    @Autowired
    private AdminUserDataService adminUserDataService;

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

    @Test
    void demotedActorIsRejectedByEveryHardenedAdminService() throws Exception {
        Registered actor = register(ItPhoneRanges.nextPhone(getClass()));
        Registered target = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", actor.userId());
        // A plain USER is neither ADMIN nor staff: admin-only checks fail NOT_ADMIN
        // and the staff-level saved-view check fails FORBIDDEN.
        jdbcTemplate.update("UPDATE users SET role = 'USER' WHERE id = ?", actor.userId());

        String viewName = "stale-view-" + UUID.randomUUID();
        ApiException view = catchThrowableOfType(ApiException.class,
                () -> adminAuditSavedViewService.create(actor.userId(),
                        new AdminAuditSavedViewService.SaveViewRequest(viewName, Map.of()),
                        "127.0.0.1"));
        assertThat(view.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);

        ApiException ops = catchThrowableOfType(ApiException.class,
                () -> adminOpsSettingsService.updateAlertPipeline(0L, true, false, true,
                        "stale update", actor.userId(), User.Role.ADMIN, "127.0.0.1"));
        assertThat(ops.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);

        ApiException governance = catchThrowableOfType(ApiException.class,
                () -> adminAuditGovernanceService.updatePolicy(actor.userId(),
                        new AdminAuditGovernanceService.UpdatePolicyRequest(
                                90, true, 30, null, "stale governance"),
                        "127.0.0.1"));
        assertThat(governance.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);

        ApiException export = catchThrowableOfType(ApiException.class,
                () -> adminAuditExportService.create(new AdminAuditExportService.ExportRequest(
                        "compliance", null, null, null, null, null, null, null, 10),
                        actor.userId(), "127.0.0.1"));
        assertThat(export.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);

        ApiException retention = catchThrowableOfType(ApiException.class,
                () -> adminRetentionService.status(actor.userId(), null, "127.0.0.1"));
        assertThat(retention.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);

        ApiException userData = catchThrowableOfType(ApiException.class,
                () -> adminUserDataService.dataExport(actor.userId(), target.userId(),
                        new AdminUserDataService.DataExportRequest("stale export", null),
                        "127.0.0.1"));
        assertThat(userData.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);

        ApiException push = catchThrowableOfType(ApiException.class,
                () -> adminNotificationService.testPush(actor.userId(),
                        new AdminNotificationService.TestPushRequest(
                                target.userId(), "title", "body", "reason"),
                        "127.0.0.1"));
        assertThat(push.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM admin_audit_saved_views WHERE user_id = ? AND name = ?",
                Integer.class, actor.userId(), viewName)).isZero();
    }

    @Test
    void staffLockedAdminServiceWaitsForConcurrentDemotionThenFailsWithoutSideEffects() throws Exception {
        Registered actor = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", actor.userId());
        String viewName = "race-view-" + UUID.randomUUID();

        try (Connection gate = directConnection()) {
            gate.setAutoCommit(false);
            try (PreparedStatement lock = gate.prepareStatement(
                    "UPDATE users SET role = 'USER' WHERE id = ?")) {
                lock.setObject(1, actor.userId());
                lock.executeUpdate();
            }
            int gatePid = backendPid(gate);
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                Future<ApiException> mutation = executor.submit(() -> catchThrowableOfType(ApiException.class,
                        () -> adminAuditSavedViewService.create(actor.userId(),
                                new AdminAuditSavedViewService.SaveViewRequest(viewName, Map.of()),
                                "127.0.0.1")));
                TestWaits.until("the admin mutation to wait on the actor row FOR SHARE lock",
                        Duration.ofSeconds(10), () -> blockedByCount(gatePid) > 0);
                assertThat(mutation.isDone())
                        .as("a concurrent demotion must block the in-flight admin mutation")
                        .isFalse();
                gate.commit();
                ApiException failure = mutation.get(15, TimeUnit.SECONDS);
                assertThat(failure).isNotNull();
                assertThat(failure.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);
            } finally {
                executor.shutdownNow();
            }
        }
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM admin_audit_saved_views WHERE user_id = ? AND name = ?",
                Integer.class, actor.userId(), viewName)).isZero();
    }

    @Test
    void adminLockedGovernanceServiceWaitsForConcurrentDemotionThenFailsWithoutSideEffects() throws Exception {
        Registered actor = register(ItPhoneRanges.nextPhone(getClass()));
        jdbcTemplate.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", actor.userId());
        long revisionBefore = jdbcTemplate.queryForObject(
                "SELECT revision FROM admin_audit_governance WHERE id = 1", Long.class);

        try (Connection gate = directConnection()) {
            gate.setAutoCommit(false);
            try (PreparedStatement lock = gate.prepareStatement(
                    "UPDATE users SET role = 'AUDITOR' WHERE id = ?")) {
                lock.setObject(1, actor.userId());
                lock.executeUpdate();
            }
            int gatePid = backendPid(gate);
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                Future<ApiException> mutation = executor.submit(() -> catchThrowableOfType(ApiException.class,
                        () -> adminAuditGovernanceService.updatePolicy(actor.userId(),
                                new AdminAuditGovernanceService.UpdatePolicyRequest(
                                        90, true, 30, null, "race governance"),
                                "127.0.0.1")));
                TestWaits.until("the governance mutation to wait on the actor row FOR SHARE lock",
                        Duration.ofSeconds(10), () -> blockedByCount(gatePid) > 0);
                assertThat(mutation.isDone())
                        .as("a concurrent demotion must block the in-flight governance update")
                        .isFalse();
                gate.commit();
                ApiException failure = mutation.get(15, TimeUnit.SECONDS);
                assertThat(failure).isNotNull();
                assertThat(failure.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);
            } finally {
                executor.shutdownNow();
            }
        }
        assertThat(jdbcTemplate.queryForObject(
                "SELECT revision FROM admin_audit_governance WHERE id = 1", Long.class))
                .isEqualTo(revisionBefore);
    }

    private static int backendPid(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT pg_backend_pid()");
             ResultSet result = statement.executeQuery()) {
            result.next();
            return result.getInt(1);
        }
    }

    /** Sessions currently blocked by the gate session (row-lock / transactionid waits). */
    private static int blockedByCount(int gatePid) {
        try (Connection probe = directConnection();
             PreparedStatement statement = probe.prepareStatement("""
                     SELECT count(*) FROM pg_stat_activity
                     WHERE datname = current_database()
                       AND ? = ANY(pg_blocking_pids(pid))
                     """)) {
            statement.setInt(1, gatePid);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static Connection directConnection() throws SQLException {
        String url = System.getenv("IT_DB_URL");
        String user = System.getenv("IT_DB_USER");
        String password = System.getenv("IT_DB_PASSWORD");
        return DriverManager.getConnection(
                url == null || url.isBlank() ? "jdbc:postgresql://localhost:5433/nexachat_test" : url,
                user == null || user.isBlank() ? "nexachat" : user,
                password == null || password.isBlank() ? "nexachat" : password);
    }
}
