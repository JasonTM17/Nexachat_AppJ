package com.nexachat.admin.service;


import com.nexachat.admin.AdminRuntimeSettingsFixture;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.model.OpsReleaseMetadata;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AdminOpsSettingsServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-23T08:00:00Z"));

    @AfterEach
    void clearTransactionSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void defaultsInheritAdminPropertiesWithoutAnyDatabaseRow() {
        AdminRuntimeSettingsFixture db = AdminRuntimeSettingsFixture.create();
        AdminOpsSettingsService service = service(db, properties(true, false, true), null);

        AdminOpsSettingsService.AlertPipelineSettings effective = service.effectiveAlertPipeline();

        assertThat(effective.enabled()).isTrue();
        assertThat(effective.dryRun()).isFalse();
        assertThat(effective.referenceOnly()).isTrue();
        assertThat(effective.revision()).isZero();
        assertThat(effective.source()).isEqualTo("defaults");
        assertThat(effective.overrides()).isEqualTo(
                new AdminOpsSettingsService.AlertPipelineOverrides(null, null, null));
        assertThat(effective.defaults()).isEqualTo(
                new AdminOpsSettingsService.AlertPipelineDefaults(true, false, true));
        assertThat(effective.updatedBy()).isNull();
        assertThat(service.runtimeAlertPipeline())
                .isEqualTo(new AdminOpsSettingsService.RuntimeAlertPipeline(true, false, true));
    }

    @Test
    void updateInsertsRevisionOneAuditsBeforeAfterAndUpdatesRuntimeWithoutRestart() {
        AdminRuntimeSettingsFixture db = AdminRuntimeSettingsFixture.create();
        AdminAuditService audit = mock(AdminAuditService.class);
        AdminOpsSettingsService service = service(db, properties(true, false, true), audit);
        UUID actor = UUID.randomUUID();

        AdminOpsSettingsService.AlertPipelineSettings updated = service.updateAlertPipeline(
                0L, true, true, false, "drill mode for review",
                actor, User.Role.ADMIN, "203.0.113.9");

        assertThat(updated.enabled()).isTrue();
        assertThat(updated.dryRun()).isTrue();
        assertThat(updated.referenceOnly()).isFalse();
        assertThat(updated.revision()).isEqualTo(1L);
        assertThat(updated.source()).isEqualTo("runtime");
        assertThat(updated.overrides()).isEqualTo(
                new AdminOpsSettingsService.AlertPipelineOverrides(true, true, false));
        assertThat(updated.updatedBy()).isEqualTo(actor);
        assertThat(updated.updatedAt()).isEqualTo(clock.instant());
        assertThat(db.rows).containsKey(AdminOpsSettingsService.ALERT_PIPELINE_KEY);
        // Hot-path readers see the change immediately; no restart or cache wait.
        assertThat(service.runtimeAlertPipeline())
                .isEqualTo(new AdminOpsSettingsService.RuntimeAlertPipeline(true, true, false));
        verify(audit).record(eq(actor), eq(User.Role.ADMIN),
                eq(AdminOpsSettingsService.AUDIT_ACTION_ALERT_PIPELINE),
                eq("admin_runtime_settings"), eq(AdminOpsSettingsService.ALERT_PIPELINE_KEY),
                eq("drill mode for review"), anyMap(), eq("203.0.113.9"));
    }

    @Test
    void updateWithStaleRevisionConflicts409AndAuditsAttempt() {
        AdminRuntimeSettingsFixture db = AdminRuntimeSettingsFixture.create();
        db.put(AdminOpsSettingsService.ALERT_PIPELINE_KEY,
                "{\"enabled\":false,\"dryRun\":false,\"referenceOnly\":true}", 2L);
        AdminAuditService audit = mock(AdminAuditService.class);
        AdminOpsSettingsService service = service(db, properties(true, false, true), audit);
        UUID actor = UUID.randomUUID();

        assertThatThrownBy(() -> service.updateAlertPipeline(
                1L, true, false, true, "stale edit", actor, User.Role.ADMIN, "203.0.113.9"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException ex = (ApiException) e;
                    assertThat(ex.getCode()).isEqualTo(ApiErrorCode.ADMIN_OPS_SETTINGS_CONFLICT);
                    assertThat(ex.getHttpStatus()).isEqualTo(409);
                });
        verify(audit).recordAttempt(eq(actor), eq(User.Role.ADMIN),
                eq(AdminOpsSettingsService.AUDIT_ACTION_ALERT_PIPELINE),
                eq("admin_runtime_settings"), eq(AdminOpsSettingsService.ALERT_PIPELINE_KEY),
                eq("stale edit"), anyMap(), eq("203.0.113.9"));
        assertThat(db.rows.get(AdminOpsSettingsService.ALERT_PIPELINE_KEY).revision()).isEqualTo(2L);
    }

    @Test
    void updateValidatesReasonAndRequiredFlagsBeforeWriting() {
        AdminRuntimeSettingsFixture db = AdminRuntimeSettingsFixture.create();
        AdminAuditService audit = mock(AdminAuditService.class);
        AdminOpsSettingsService service = service(db, properties(true, false, true), audit);
        UUID actor = UUID.randomUUID();

        assertThatThrownBy(() -> service.updateAlertPipeline(
                0L, true, false, true, "   ", actor, User.Role.ADMIN, "1.2.3.4"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> service.updateAlertPipeline(
                0L, null, false, true, "missing flag", actor, User.Role.ADMIN, "1.2.3.4"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> service.updateAlertPipeline(
                -1L, true, false, true, "negative revision", actor, User.Role.ADMIN, "1.2.3.4"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(db.rows).isEmpty();
        verifyNoInteractions(audit);
    }

    @Test
    void runtimeCacheRefreshesAfterTtlForCrossInstanceChangesAndKeepsLastKnownOnDbFailure() {
        AdminRuntimeSettingsFixture db = AdminRuntimeSettingsFixture.create();
        AdminProperties props = properties(true, false, true);
        AdminOpsSettingsService first = service(db, props, mock(AdminAuditService.class));
        AdminOpsSettingsService second = service(db, props, mock(AdminAuditService.class));
        UUID actor = UUID.randomUUID();

        // Instance A warms its hot cache with the current (enabled) value.
        assertThat(first.runtimeAlertPipeline().enabled()).isTrue();
        // Instance B writes disabled; instance A's hot cache still holds the old value briefly.
        second.updateAlertPipeline(0L, false, false, true, "kill switch",
                actor, User.Role.ADMIN, "203.0.113.9");
        assertThat(first.runtimeAlertPipeline().enabled()).isTrue();

        clock.advanceMillis(AdminOpsSettingsService.HOT_CACHE_TTL_MS + 1);
        assertThat(first.runtimeAlertPipeline())
                .isEqualTo(new AdminOpsSettingsService.RuntimeAlertPipeline(false, false, true));

        // A broken DB read must not flip a disabled pipeline back on.
        clock.advanceMillis(AdminOpsSettingsService.HOT_CACHE_TTL_MS + 1);
        when(db.jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class), any()))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));
        assertThat(first.runtimeAlertPipeline().enabled()).isFalse();

        // A brand-new instance without any cached value falls back to AdminProperties defaults.
        AdminOpsSettingsService fresh = service(db, props, mock(AdminAuditService.class));
        assertThat(fresh.runtimeAlertPipeline())
                .isEqualTo(new AdminOpsSettingsService.RuntimeAlertPipeline(true, false, true));
    }

    @Test
    void runtimeCacheRefreshDoesNotBlockCallersWhileDatabaseLoadIsWaiting() throws Exception {
        AdminRuntimeSettingsFixture db = AdminRuntimeSettingsFixture.create();
        AdminOpsSettingsService service = service(db, properties(true, false, true),
                mock(AdminAuditService.class));
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(db.jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class), any()))
                .thenAnswer(inv -> {
                    entered.countDown();
                    assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
                    return List.of();
                });
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<AdminOpsSettingsService.RuntimeAlertPipeline> loader =
                    executor.submit(service::runtimeAlertPipeline);
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

            // A second caller (for example an AFTER_COMMIT listener still
            // holding its pool connection) must not wait behind the DB read.
            AdminOpsSettingsService.RuntimeAlertPipeline fallback =
                    service.runtimeAlertPipeline();
            assertThat(fallback).isEqualTo(
                    new AdminOpsSettingsService.RuntimeAlertPipeline(true, false, true));

            release.countDown();
            assertThat(loader.get(5, TimeUnit.SECONDS)).isEqualTo(fallback);
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void releaseExpectationDefaultsToOwnInstanceAndUpdateIsValidatedAudited() {
        AdminRuntimeSettingsFixture db = AdminRuntimeSettingsFixture.create();
        AdminAuditService audit = mock(AdminAuditService.class);
        OpsReleaseMetadata release = releaseMetadata();
        AdminOpsSettingsService service = new AdminOpsSettingsService(
                db.jdbc, MAPPER, properties(true, false, true), audit, release, clock);

        AdminOpsSettingsService.ReleaseExpectationView defaults = service.effectiveReleaseExpectation();
        assertThat(defaults.sha()).isEqualTo("3d1273be4");
        assertThat(defaults.version()).isEqualTo("v1.2.102");
        assertThat(defaults.tag()).isNull();
        assertThat(defaults.source()).isEqualTo("own_instance");
        assertThat(defaults.revision()).isZero();

        UUID actor = UUID.randomUUID();
        AdminOpsSettingsService.ReleaseExpectationView updated = service.updateReleaseExpectation(
                "abcdef1234567890", "v1.2.103", "v1.2.103", 0L, "release train",
                actor, User.Role.ADMIN, "203.0.113.9");
        assertThat(updated.sha()).isEqualTo("abcdef1234567890");
        assertThat(updated.version()).isEqualTo("v1.2.103");
        assertThat(updated.tag()).isEqualTo("v1.2.103");
        assertThat(updated.revision()).isEqualTo(1L);
        assertThat(updated.source()).isEqualTo("runtime");
        verify(audit).record(eq(actor), eq(User.Role.ADMIN),
                eq(AdminOpsSettingsService.AUDIT_ACTION_RELEASE_EXPECTATION),
                eq("admin_runtime_settings"), eq(AdminOpsSettingsService.EXPECTED_RELEASE_KEY),
                eq("release train"), anyMap(), eq("203.0.113.9"));

        assertThat(service.effectiveReleaseExpectation().sha()).isEqualTo("abcdef1234567890");

        assertThatThrownBy(() -> service.updateReleaseExpectation(
                "not-hex!", "v1.2.103", null, 1L, "bad", actor, User.Role.ADMIN, "1.2.3.4"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> service.updateReleaseExpectation(
                "  ", null, null, 1L, "empty", actor, User.Role.ADMIN, "1.2.3.4"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> service.updateReleaseExpectation(
                "abcdef1", null, null, 0L, "stale", actor, User.Role.ADMIN, "1.2.3.4"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.ADMIN_OPS_SETTINGS_CONFLICT);
    }

    @Test
    void mutationsRejectAnActorWithoutLiveAdminRoleBeforeWritingOrAuditing() {
        AdminRuntimeSettingsFixture db = AdminRuntimeSettingsFixture.create();
        UUID nonAdmin = UUID.randomUUID();
        when(db.jdbc.queryForList(contains("role = 'ADMIN'"), eq(UUID.class), eq(nonAdmin)))
                .thenReturn(java.util.List.of());
        AdminAuditService audit = mock(AdminAuditService.class);
        AdminOpsSettingsService service = service(db, properties(true, false, true), audit);

        assertThatThrownBy(() -> service.updateAlertPipeline(
                0L, false, false, true, "pause scanning", nonAdmin, User.Role.ADMIN, "1.2.3.4"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.NOT_ADMIN);
        assertThatThrownBy(() -> service.updateReleaseExpectation(
                "abcdef1", "v1.2.103", null, 0L, "release train",
                nonAdmin, User.Role.ADMIN, "1.2.3.4"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.NOT_ADMIN);
        assertThatThrownBy(() -> service.resetAlertPipeline(
                0L, "restore defaults", nonAdmin, User.Role.ADMIN, "1.2.3.4"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.NOT_ADMIN);
        assertThatThrownBy(() -> service.resetReleaseExpectation(
                0L, "restore defaults", nonAdmin, User.Role.ADMIN, "1.2.3.4"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.NOT_ADMIN);
        assertThat(db.rows).isEmpty();
        verifyNoInteractions(audit);
    }

    @Test
    void resetAlertPipelineRemovesOverrideAuditsAndRestoresInheritedDefaults() {
        AdminRuntimeSettingsFixture db = AdminRuntimeSettingsFixture.create();
        AdminAuditService audit = mock(AdminAuditService.class);
        AdminOpsSettingsService service = service(db, properties(true, false, true), audit);
        UUID actor = UUID.randomUUID();
        service.updateAlertPipeline(0L, false, true, false, "temporary kill switch",
                actor, User.Role.ADMIN, "203.0.113.9");
        assertThat(service.runtimeAlertPipeline())
                .isEqualTo(new AdminOpsSettingsService.RuntimeAlertPipeline(false, true, false));

        AdminOpsSettingsService.AlertPipelineSettings reset = service.resetAlertPipeline(
                1L, "restore env defaults", actor, User.Role.ADMIN, "203.0.113.9");

        assertThat(reset.enabled()).isTrue();
        assertThat(reset.dryRun()).isFalse();
        assertThat(reset.referenceOnly()).isTrue();
        assertThat(reset.revision()).isZero();
        assertThat(reset.source()).isEqualTo("defaults");
        assertThat(reset.overrides())
                .isEqualTo(new AdminOpsSettingsService.AlertPipelineOverrides(null, null, null));
        assertThat(reset.updatedBy()).isNull();
        assertThat(db.rows).doesNotContainKey(AdminOpsSettingsService.ALERT_PIPELINE_KEY);
        assertThat(service.runtimeAlertPipeline())
                .isEqualTo(new AdminOpsSettingsService.RuntimeAlertPipeline(true, false, true));
        verify(audit).record(eq(actor), eq(User.Role.ADMIN),
                eq(AdminOpsSettingsService.AUDIT_ACTION_ALERT_PIPELINE_RESET),
                eq("admin_runtime_settings"), eq(AdminOpsSettingsService.ALERT_PIPELINE_KEY),
                eq("restore env defaults"), anyMap(), eq("203.0.113.9"));
    }

    @Test
    void resetWithStaleRevisionConflictsAndMissingOverrideIsANoOp() {
        AdminRuntimeSettingsFixture db = AdminRuntimeSettingsFixture.create();
        AdminAuditService audit = mock(AdminAuditService.class);
        AdminOpsSettingsService service = service(db, properties(true, false, true), audit);
        UUID actor = UUID.randomUUID();

        AdminOpsSettingsService.AlertPipelineSettings defaults =
                service.resetAlertPipeline(0L, "already defaults", actor, User.Role.ADMIN,
                        "203.0.113.9");
        assertThat(defaults.source()).isEqualTo("defaults");
        verifyNoInteractions(audit);

        service.updateAlertPipeline(0L, false, false, true, "pause scanning",
                actor, User.Role.ADMIN, "203.0.113.9");
        assertThatThrownBy(() -> service.resetAlertPipeline(
                0L, "stale reset", actor, User.Role.ADMIN, "203.0.113.9"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    ApiException ex = (ApiException) e;
                    assertThat(ex.getCode()).isEqualTo(ApiErrorCode.ADMIN_OPS_SETTINGS_CONFLICT);
                    assertThat(ex.getHttpStatus()).isEqualTo(409);
                });
        verify(audit).recordAttempt(eq(actor), eq(User.Role.ADMIN),
                eq(AdminOpsSettingsService.AUDIT_ACTION_ALERT_PIPELINE_RESET),
                eq("admin_runtime_settings"), eq(AdminOpsSettingsService.ALERT_PIPELINE_KEY),
                eq("stale reset"), anyMap(), eq("203.0.113.9"));
        assertThat(db.rows.get(AdminOpsSettingsService.ALERT_PIPELINE_KEY).revision()).isEqualTo(1L);
    }

    @Test
    void resetReleaseExpectationRestoresOwnInstanceAndAuditsStaleConflicts() {
        AdminRuntimeSettingsFixture db = AdminRuntimeSettingsFixture.create();
        AdminAuditService audit = mock(AdminAuditService.class);
        AdminOpsSettingsService service = new AdminOpsSettingsService(
                db.jdbc, MAPPER, properties(true, false, true), audit, releaseMetadata(), clock);
        UUID actor = UUID.randomUUID();
        service.updateReleaseExpectation("abcdef1234567890", "v1.2.103", "v1.2.103", 0L,
                "release train", actor, User.Role.ADMIN, "203.0.113.9");

        AdminOpsSettingsService.ReleaseExpectationView reset = service.resetReleaseExpectation(
                1L, "back to own release", actor, User.Role.ADMIN, "203.0.113.9");

        assertThat(reset.sha()).isEqualTo("3d1273be4");
        assertThat(reset.version()).isEqualTo("v1.2.102");
        assertThat(reset.tag()).isNull();
        assertThat(reset.source()).isEqualTo("own_instance");
        assertThat(reset.revision()).isZero();
        assertThat(db.rows).doesNotContainKey(AdminOpsSettingsService.EXPECTED_RELEASE_KEY);
        verify(audit).record(eq(actor), eq(User.Role.ADMIN),
                eq(AdminOpsSettingsService.AUDIT_ACTION_RELEASE_EXPECTATION_RESET),
                eq("admin_runtime_settings"), eq(AdminOpsSettingsService.EXPECTED_RELEASE_KEY),
                eq("back to own release"), anyMap(), eq("203.0.113.9"));

        service.updateReleaseExpectation(null, "v1.2.104", null, 0L,
                "next release", actor, User.Role.ADMIN, "203.0.113.9");
        assertThatThrownBy(() -> service.resetReleaseExpectation(
                0L, "stale reset", actor, User.Role.ADMIN, "203.0.113.9"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode())
                        .isEqualTo(ApiErrorCode.ADMIN_OPS_SETTINGS_CONFLICT));
        assertThat(db.rows.get(AdminOpsSettingsService.EXPECTED_RELEASE_KEY).revision()).isEqualTo(1L);
    }

    @Test
    void updateAlertPipelineDefersCachePublishUntilAfterCommitAndRollbackKeepsPriorRuntime() {
        AdminRuntimeSettingsFixture db = AdminRuntimeSettingsFixture.create();
        AdminAuditService audit = mock(AdminAuditService.class);
        AdminOpsSettingsService service = service(db, properties(true, false, true), audit);
        UUID actor = UUID.randomUUID();
        AdminOpsSettingsService.RuntimeAlertPipeline defaults =
                new AdminOpsSettingsService.RuntimeAlertPipeline(true, false, true);
        assertThat(service.runtimeAlertPipeline()).isEqualTo(defaults);

        beginTransaction();
        service.updateAlertPipeline(0L, false, true, false, "pause scanning",
                actor, User.Role.ADMIN, "203.0.113.9");

        // Uncommitted: the DB mock row exists but this instance still serves the prior committed snapshot.
        assertThat(db.rows).containsKey(AdminOpsSettingsService.ALERT_PIPELINE_KEY);
        assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);
        assertThat(service.runtimeAlertPipeline()).isEqualTo(defaults);

        // Rollback discards both the row and the pending afterCommit publication.
        db.rows.remove(AdminOpsSettingsService.ALERT_PIPELINE_KEY);
        rollback();
        assertThat(service.runtimeAlertPipeline()).isEqualTo(defaults);
        clock.advanceMillis(AdminOpsSettingsService.HOT_CACHE_TTL_MS + 1);
        assertThat(service.runtimeAlertPipeline()).isEqualTo(defaults);
    }

    @Test
    void resetAlertPipelinePublishesDefaultsOnlyAfterCommit() {
        AdminRuntimeSettingsFixture db = AdminRuntimeSettingsFixture.create();
        db.put(AdminOpsSettingsService.ALERT_PIPELINE_KEY,
                "{\"enabled\":false,\"dryRun\":true,\"referenceOnly\":false}", 1L);
        AdminAuditService audit = mock(AdminAuditService.class);
        AdminOpsSettingsService service = service(db, properties(true, false, true), audit);
        UUID actor = UUID.randomUUID();
        AdminOpsSettingsService.RuntimeAlertPipeline override =
                new AdminOpsSettingsService.RuntimeAlertPipeline(false, true, false);
        AdminOpsSettingsService.RuntimeAlertPipeline defaults =
                new AdminOpsSettingsService.RuntimeAlertPipeline(true, false, true);
        assertThat(service.runtimeAlertPipeline()).isEqualTo(override);

        beginTransaction();
        service.resetAlertPipeline(1L, "restore env defaults", actor, User.Role.ADMIN,
                "203.0.113.9");

        // Row is deleted inside the transaction, but the cache still serves the committed override.
        assertThat(db.rows).doesNotContainKey(AdminOpsSettingsService.ALERT_PIPELINE_KEY);
        assertThat(service.runtimeAlertPipeline()).isEqualTo(override);
        commit();
        assertThat(service.runtimeAlertPipeline()).isEqualTo(defaults);
    }

    @Test
    void resetAuditFailureLeavesCachedRuntimeOnPriorCommittedOverrideAndRegistersNoPublish() {
        AdminRuntimeSettingsFixture db = AdminRuntimeSettingsFixture.create();
        String overrideJson =
                "{\"enabled\":false,\"dryRun\":true,\"referenceOnly\":false}";
        db.put(AdminOpsSettingsService.ALERT_PIPELINE_KEY, overrideJson, 1L);
        AdminAuditService audit = mock(AdminAuditService.class);
        AdminOpsSettingsService service = service(db, properties(true, false, true), audit);
        UUID actor = UUID.randomUUID();
        AdminOpsSettingsService.RuntimeAlertPipeline override =
                new AdminOpsSettingsService.RuntimeAlertPipeline(false, true, false);
        assertThat(service.runtimeAlertPipeline()).isEqualTo(override);
        doThrow(new IllegalStateException("audit store down")).when(audit).record(
                eq(actor), eq(User.Role.ADMIN),
                eq(AdminOpsSettingsService.AUDIT_ACTION_ALERT_PIPELINE_RESET),
                eq("admin_runtime_settings"), eq(AdminOpsSettingsService.ALERT_PIPELINE_KEY),
                eq("restore env defaults"), anyMap(), eq("203.0.113.9"));

        beginTransaction();
        assertThatThrownBy(() -> service.resetAlertPipeline(1L, "restore env defaults",
                actor, User.Role.ADMIN, "203.0.113.9"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("audit store down");

        // Failed audit -> no afterCommit hook; rollback restores the row, cache still serves it.
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
        assertThat(service.runtimeAlertPipeline()).isEqualTo(override);
        db.put(AdminOpsSettingsService.ALERT_PIPELINE_KEY, overrideJson, 1L);
        rollback();
        assertThat(service.runtimeAlertPipeline()).isEqualTo(override);
    }

    private static void beginTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
    }

    private static void commit() {
        List<TransactionSynchronization> synchronizations =
                List.copyOf(TransactionSynchronizationManager.getSynchronizations());
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
        synchronizations.forEach(TransactionSynchronization::afterCommit);
    }

    private static void rollback() {
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    private AdminOpsSettingsService service(AdminRuntimeSettingsFixture db, AdminProperties props,
                                            AdminAuditService audit) {
        return new AdminOpsSettingsService(db.jdbc, MAPPER, props, audit, releaseMetadata(), clock);
    }

    private static AdminProperties properties(boolean enabled, boolean dryRun, boolean referenceOnly) {
        return new AdminProperties(null,
                new AdminProperties.Alerts(enabled, dryRun, 1000, 32, 500, 120, 3, 10,
                        new AdminProperties.Alerts.Retention(false, true, 90, 200, 3_600_000),
                        referenceOnly),
                new AdminProperties.Reveal(10), null);
    }

    private static OpsReleaseMetadata releaseMetadata() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("NEXACHAT_BUILD_SHA", "3d1273be4");
        env.setProperty("nexachat.build.version", "v1.2.102");
        return new OpsReleaseMetadata(env);
    }

    static final class MutableClock extends Clock {
        private final AtomicLong millis;

        MutableClock(Instant start) {
            this.millis = new AtomicLong(start.toEpochMilli());
        }

        void advanceMillis(long delta) {
            millis.addAndGet(delta);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }
    }
}
