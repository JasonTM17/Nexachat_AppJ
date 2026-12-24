package com.nexachat.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.notification.service.FcmGateway;
import com.nexachat.retention.service.RetentionJobRunner;
import com.nexachat.retention.config.RetentionProperties;
import com.nexachat.user.entity.User;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.AdminNotificationService;
import com.nexachat.admin.service.AdminRetentionService;
import com.nexachat.admin.service.AdminUserDataService;
/** Unit validation/audit contract for P3.10 admin ops services. */
class AdminOpsServicesTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AdminAuditService audit = mock(AdminAuditService.class);
    private final QuotaStore limits = mock(QuotaStore.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final UUID actor = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();

    private void stubLiveAdmin() {
        when(jdbc.queryForList(contains("role = 'ADMIN'"), eq(UUID.class), eq(actor)))
                .thenReturn(List.of(actor));
    }

    @Test
    void testPushValidatesUserIdTitleBodyAndReasonBeforeRateLimitOrFcm() {
        stubLiveAdmin();
        FcmGateway gateway = mock(FcmGateway.class);
        AdminNotificationService service = new AdminNotificationService(
                jdbc, gateway, audit, limits, mapper, null);
        ApiException missingUser = catchThrowableOfType(
                () -> service.testPush(actor, new AdminNotificationService.TestPushRequest(
                        null, "Title", "Body", "reason"), "127.0.0.1"), ApiException.class);
        ApiException longTitle = catchThrowableOfType(
                () -> service.testPush(actor, new AdminNotificationService.TestPushRequest(
                        target, "t".repeat(81), "Body", "reason"), "127.0.0.1"), ApiException.class);
        ApiException longBody = catchThrowableOfType(
                () -> service.testPush(actor, new AdminNotificationService.TestPushRequest(
                        target, "Title", "b".repeat(201), "reason"), "127.0.0.1"), ApiException.class);
        ApiException missingReason = catchThrowableOfType(
                () -> service.testPush(actor, new AdminNotificationService.TestPushRequest(
                        target, "Title", "Body", "  "), "127.0.0.1"), ApiException.class);
        ApiException nulBody = catchThrowableOfType(
                () -> service.testPush(actor, new AdminNotificationService.TestPushRequest(
                        target, "Title", "bad\0body", "reason"), "127.0.0.1"), ApiException.class);
        for (ApiException ex : List.of(missingUser, longTitle, longBody, missingReason, nulBody)) {
            assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        }
        verifyNoInteractions(gateway, limits, audit);
    }

    @Test
    void dataExportRequiresReasonAndLiveAdminBeforeQueriesOrLimits() {
        stubLiveAdmin();
        AdminUserDataService service = new AdminUserDataService(jdbc, audit, limits);
        ApiException missing = catchThrowableOfType(
                () -> service.dataExport(actor, target,
                        new AdminUserDataService.DataExportRequest("   ", null), "127.0.0.1"),
                ApiException.class);
        ApiException nul = catchThrowableOfType(
                () -> service.dataExport(actor, target,
                        new AdminUserDataService.DataExportRequest("bad\0reason", null), "127.0.0.1"),
                ApiException.class);
        assertThat(missing.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(nul.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(limits, audit);
        verify(jdbc, never()).query(anyString(), any(RowMapper.class), any(Object[].class));
    }

    @Test
    void deletionStatusRejectsOverlongPurposeBeforeRateLimitOrQueries() {
        stubLiveAdmin();
        AdminUserDataService service = new AdminUserDataService(jdbc, audit, limits);
        ApiException ex = catchThrowableOfType(
                () -> service.deletionStatus(actor, target, "p".repeat(201), "127.0.0.1"),
                ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(limits, audit);
    }

    @Test
    @SuppressWarnings("unchecked")
    void retentionPreviewMapsJobsToTablesSumsEligibleRowsAndAudits() {
        when(jdbc.queryForList(contains("role = 'ADMIN'"), eq(UUID.class), eq(actor)))
                .thenReturn(List.of(actor));
        when(limits.tryConsume(eq("admin-retention-preview:" + actor), eq(30L), any(Duration.class)))
                .thenReturn(new RateLimitService.Consumption(true, 0));
        RetentionJobRunner runner = mock(RetentionJobRunner.class);
        when(runner.previewAll()).thenReturn(List.of(
                new RetentionJobRunner.JobPreview("refresh-tokens", 3, true, null),
                new RetentionJobRunner.JobPreview("polls", 0, false, null),
                new RetentionJobRunner.JobPreview("public-feed", 2, true, "IllegalStateException")));
        ObjectProvider<RetentionJobRunner> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(runner);
        AdminRetentionService service = new AdminRetentionService(jdbc, provider, audit, limits,
                new RetentionProperties(), new SimpleMeterRegistry());

        AdminRetentionService.RetentionPreview preview = service.preview(actor, "quarterly ops review", "203.0.113.4");

        assertThat(preview.readOnly()).isTrue();
        assertThat(preview.totalEligible()).isEqualTo(5L);
        assertThat(preview.jobs()).hasSize(3);
        assertThat(preview.jobs().get(0).table()).isEqualTo("refresh_tokens");
        assertThat(preview.jobs().get(0).eligibleRows()).isEqualTo(3);
        assertThat(preview.jobs().get(2).error()).isEqualTo("IllegalStateException");
        ArgumentCaptorMap detail = captureAudit();
        assertThat(detail.value).containsEntry("totalEligible", 5L);
        verify(runner).previewAll();
        org.mockito.Mockito.verifyNoMoreInteractions(runner);
    }

    @Test
    @SuppressWarnings("unchecked")
    void retentionPreviewRateLimitDenialStopsBeforeRunnerAndAudit() {
        when(jdbc.queryForList(contains("role = 'ADMIN'"), eq(UUID.class), eq(actor)))
                .thenReturn(List.of(actor));
        when(limits.tryConsume(eq("admin-retention-preview:" + actor), eq(30L), any(Duration.class)))
                .thenReturn(new RateLimitService.Consumption(false, 19));
        ObjectProvider<RetentionJobRunner> provider = mock(ObjectProvider.class);
        AdminRetentionService service = new AdminRetentionService(jdbc, provider, audit, limits,
                new RetentionProperties(), new SimpleMeterRegistry());
        ApiException ex = catchThrowableOfType(
                () -> service.preview(actor, "ops review", "127.0.0.1"), ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(ex.getDetails()).containsEntry("retryAfterSeconds", 19L);
        verifyNoInteractions(provider, audit);
    }

    @Test
    void retentionPreviewRejectsOverlongPurposeBeforeRateLimitOrRunner() {
        when(jdbc.queryForList(contains("role = 'ADMIN'"), eq(UUID.class), eq(actor)))
                .thenReturn(List.of(actor));
        @SuppressWarnings("unchecked")
        ObjectProvider<RetentionJobRunner> provider = mock(ObjectProvider.class);
        AdminRetentionService service = new AdminRetentionService(jdbc, provider, audit, limits,
                new RetentionProperties(), new SimpleMeterRegistry());
        ApiException ex = catchThrowableOfType(
                () -> service.preview(actor, "p".repeat(201), "127.0.0.1"), ApiException.class);
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(limits, audit, provider);
    }

    @Test
    @SuppressWarnings("unchecked")
    void retentionStatusReportsConfigurationJobsAndProcessCountersAndAudits() {
        when(jdbc.queryForList(contains("role = 'ADMIN'"), eq(UUID.class), eq(actor)))
                .thenReturn(List.of(actor));
        when(limits.tryConsume(eq("admin-retention-status:" + actor), eq(60L), any(Duration.class)))
                .thenReturn(new RateLimitService.Consumption(true, 0));
        RetentionProperties props = new RetentionProperties();
        props.setEnabled(true);
        props.setDryRun(false);
        props.setBatchSize(50);
        props.setIntervalMs(600_000L);
        props.getJobs().getJoinRequests().setEnabled(true);
        props.getJobs().getJoinRequests().setRetentionDays(45);
        props.getJobs().getPresignedUploads().setEnabled(true);
        props.getJobs().getPresignedUploads().setGraceHours(2);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        registry.counter("nexachat.retention.job.runs",
                "job", "join-requests", "outcome", "success").increment(3);
        registry.counter("nexachat.retention.job.runs",
                "job", "join-requests", "outcome", "dry_run").increment(2);
        registry.counter("nexachat.retention.job.runs",
                "job", "join-requests", "outcome", "failure").increment(1);
        registry.counter("nexachat.retention.rows.deleted", "job", "join-requests").increment(12);
        registry.counter("nexachat.retention.rows.observed", "job", "join-requests").increment(20);
        registry.counter("nexachat.retention.files.deleted", "job", "join-requests").increment(4);
        registry.counter("nexachat.retention.job.errors", "job", "join-requests").increment(5);
        @SuppressWarnings("unchecked")
        ObjectProvider<RetentionJobRunner> provider = mock(ObjectProvider.class);
        AdminRetentionService service = new AdminRetentionService(
                jdbc, provider, audit, limits, props, registry);

        AdminRetentionService.RetentionStatus status =
                service.status(actor, "quarterly review", "203.0.113.4");

        assertThat(status.enabled()).isTrue();
        assertThat(status.dryRun()).isFalse();
        assertThat(status.batchSize()).isEqualTo(50);
        assertThat(status.intervalMs()).isEqualTo(600_000L);
        assertThat(status.totalJobs()).isEqualTo(RetentionJobRunner.Job.values().length);
        assertThat(status.enabledJobs()).isEqualTo(2);
        assertThat(status.jobs()).hasSize(RetentionJobRunner.Job.values().length);
        AdminRetentionService.RetentionJobStatus join = status.jobs().stream()
                .filter(job -> "join-requests".equals(job.job())).findFirst().orElseThrow();
        assertThat(join.table()).isEqualTo("group_join_requests");
        assertThat(join.enabled()).isTrue();
        assertThat(join.parameters()).containsEntry("retentionDays", 45);
        assertThat(join.runs()).isEqualTo(6L);
        assertThat(join.dryRuns()).isEqualTo(2L);
        assertThat(join.failures()).isEqualTo(1L);
        assertThat(join.rowsDeleted()).isEqualTo(12L);
        assertThat(join.rowsObserved()).isEqualTo(20L);
        assertThat(join.filesDeleted()).isEqualTo(4L);
        assertThat(join.errors()).isEqualTo(5L);
        AdminRetentionService.RetentionJobStatus uploads = status.jobs().stream()
                .filter(job -> "presigned-uploads".equals(job.job())).findFirst().orElseThrow();
        assertThat(uploads.enabled()).isTrue();
        assertThat(uploads.parameters()).containsEntry("graceHours", 2);
        assertThat(uploads.runs()).isZero();
        verify(audit).record(eq(actor), eq(User.Role.ADMIN), eq("RETENTION_STATUS_VIEW"),
                eq("RETENTION"), org.mockito.ArgumentMatchers.isNull(), eq("quarterly review"),
                anyMap(), eq("203.0.113.4"));
        verifyNoInteractions(provider);
    }

    @Test
    void retentionStatusRateLimitStopsBeforeAuditAndRequiresLiveAdmin() {
        when(jdbc.queryForList(contains("role = 'ADMIN'"), eq(UUID.class), eq(actor)))
                .thenReturn(List.of(actor));
        when(limits.tryConsume(eq("admin-retention-status:" + actor), eq(60L), any(Duration.class)))
                .thenReturn(new RateLimitService.Consumption(false, 12));
        @SuppressWarnings("unchecked")
        ObjectProvider<RetentionJobRunner> provider = mock(ObjectProvider.class);
        AdminRetentionService service = new AdminRetentionService(jdbc, provider, audit, limits,
                new RetentionProperties(), new SimpleMeterRegistry());
        ApiException limited = catchThrowableOfType(
                () -> service.status(actor, "ops review", "127.0.0.1"), ApiException.class);
        assertThat(limited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(limited.getDetails()).containsEntry("retryAfterSeconds", 12L);

        UUID nonAdmin = UUID.randomUUID();
        when(jdbc.queryForList(contains("role = 'ADMIN'"), eq(UUID.class), eq(nonAdmin)))
                .thenReturn(List.of());
        ApiException forbidden = catchThrowableOfType(
                () -> service.status(nonAdmin, "ops review", "127.0.0.1"), ApiException.class);
        assertThat(forbidden.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);
        verifyNoInteractions(audit);
    }

    private ArgumentCaptorMap captureAudit() {
        org.mockito.ArgumentCaptor<Map<String, Object>> captor =
                org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(audit).record(eq(actor), eq(User.Role.ADMIN), eq("RETENTION_PREVIEW"),
                eq("RETENTION"), org.mockito.ArgumentMatchers.isNull(),
                eq("quarterly ops review"), captor.capture(), eq("203.0.113.4"));
        return new ArgumentCaptorMap(captor.getValue());
    }

    private record ArgumentCaptorMap(Map<String, Object> value) {
    }
}
