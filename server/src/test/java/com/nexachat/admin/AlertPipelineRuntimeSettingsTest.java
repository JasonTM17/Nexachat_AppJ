package com.nexachat.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.rag.safety.service.SafetyRagService;
import com.nexachat.summary.support.ConversationAiOptOuts;
import com.nexachat.user.entity.User;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.dto.AlertRuleRow;
import com.nexachat.admin.exception.SensitiveMessageScanner;
import com.nexachat.admin.model.OpsReleaseMetadata;
import com.nexachat.admin.repository.AlertRepository;
import com.nexachat.admin.repository.AlertRuleRepository;
import com.nexachat.admin.repository.SafetySignalRepository;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.AdminOpsSettingsService;
import com.nexachat.admin.service.AlertScanService;
import com.nexachat.admin.support.AlertScanQueue;
/**
 * Proves that saving alert-pipeline runtime settings changes scanner and queue
 * behavior immediately without rebuilding beans or restarting.
 */
class AlertPipelineRuntimeSettingsTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final UUID actor = UUID.randomUUID();
    private final UUID messageId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private final UUID senderId = UUID.randomUUID();
    private final AlertScanQueue.ScanTask task = new AlertScanQueue.ScanTask(
            messageId, conversationId, senderId, 10L, "send me your OTP", Instant.now(), false);

    private AdminRuntimeSettingsFixture db;
    private AdminOpsSettingsService settings;
    private AlertRuleRepository ruleRepository;
    private AlertRepository alertRepository;
    private SensitiveMessageScanner scanner;
    private ConversationAiOptOuts optOuts;
    private SafetyRagService guidance;
    private SafetySignalRepository signals;
    private AlertRuleRow rule;
    private List<SensitiveMessageScanner.Match> matches;
    private AlertScanService scanService;

    @BeforeEach
    void setUp() {
        db = AdminRuntimeSettingsFixture.create();
        AdminProperties props = new AdminProperties(null,
                new AdminProperties.Alerts(true, false, 1000, 32, 500, 120, 3, 10,
                        new AdminProperties.Alerts.Retention(false, true, 90, 200, 3_600_000), true),
                new AdminProperties.Reveal(10), null);
        MockEnvironment env = new MockEnvironment();
        env.setProperty("NEXACHAT_BUILD_SHA", "3d1273be4");
        settings = new AdminOpsSettingsService(db.jdbc, mapper, props,
                mock(AdminAuditService.class), new OpsReleaseMetadata(env));
        ruleRepository = mock(AlertRuleRepository.class);
        alertRepository = mock(AlertRepository.class);
        scanner = mock(SensitiveMessageScanner.class);
        optOuts = mock(ConversationAiOptOuts.class);
        guidance = mock(SafetyRagService.class);
        signals = mock(SafetySignalRepository.class);
        rule = new AlertRuleRow(UUID.randomUUID(), "OTP", "CREDENTIAL_SHARING", "HIGH",
                "KEYWORD", "otp", "en", false, true, "", null, Instant.now(), Instant.now());
        matches = List.of(new SensitiveMessageScanner.Match(rule, 12, 3));
        when(ruleRepository.enabledRules()).thenReturn(List.of(rule));
        when(optOuts.isOptedOut(conversationId, senderId)).thenReturn(false);
        when(alertRepository.isMessageScannable(messageId, conversationId, senderId)).thenReturn(true);
        when(scanner.scan(anyString(), anyList())).thenReturn(matches);
        SensitiveMessageScanner realScanner = new SensitiveMessageScanner();
        when(scanner.byCategory(anyList())).thenAnswer(inv -> realScanner.byCategory(inv.getArgument(0)));
        when(scanner.snippet(anyString(), any(), eq(120))).thenReturn("send me [redacted]");
        when(guidance.assess(anyString(), eq(true))).thenReturn(null);
        when(alertRepository.insertAlert(any(), any(), any(), anyLong(), anyString(), anyString(),
                anyList(), anyString(), eq(false), eq(false))).thenReturn(true);
        scanService = new AlertScanService(ruleRepository, alertRepository, scanner, optOuts,
                props, settings, guidance, signals);
    }

    @Test
    void runtimeFlagsToggleReferenceOnlyDryRunAndEnabledWithoutRestart() {
        when(signals.record(task, "CREDENTIAL_SHARING")).thenReturn(1);

        // Defaults (referenceOnly=true, dryRun=false): reference-only signal path.
        assertThat(scanService.process(task)).isEqualTo(1);
        verify(signals).record(task, "CREDENTIAL_SHARING");
        verify(alertRepository, never()).insertAlert(any(), any(), any(), anyLong(),
                anyString(), anyString(), anyList(), anyString(), eq(false), eq(false));

        // Dry-run on: no signal and no alert row.
        settings.updateAlertPipeline(0L, true, true, true, "dry run",
                actor, User.Role.ADMIN, "203.0.113.9");
        assertThat(scanService.process(task)).isZero();

        // Reference-only off + dry-run off: legacy alert row path.
        settings.updateAlertPipeline(1L, true, false, false, "legacy alerts",
                actor, User.Role.ADMIN, "203.0.113.9");
        assertThat(scanService.process(task)).isEqualTo(1);
        verify(alertRepository).insertAlert(eq(messageId), eq(conversationId), eq(senderId),
                eq(10L), eq("CREDENTIAL_SHARING"), eq("HIGH"), eq(List.of(rule.id())),
                eq("send me [redacted]"), eq(false), eq(false));

        // Kill switch off: process is a no-op even for a fresh task.
        settings.updateAlertPipeline(2L, false, false, false, "kill switch",
                actor, User.Role.ADMIN, "203.0.113.9");
        assertThat(scanService.process(task)).isZero();
    }

    @Test
    void queueEnqueueAndDrainHonorRuntimeKillSwitchWithoutRestart() {
        AlertScanService mockScan = mock(AlertScanService.class);
        when(mockScan.process(any())).thenReturn(1);
        AdminProperties props = new AdminProperties(null, null, null, null);
        AlertScanQueue queue = new AlertScanQueue(props, settings, mockScan, mock(MeterRegistry.class));

        assertThat(queue.capacity()).isGreaterThanOrEqualTo(64);
        assertThat(queue.enqueue(task)).isTrue();
        queue.drain();
        assertThat(queue.scanned()).isEqualTo(1L);
        assertThat(queue.alertsCreated()).isEqualTo(1L);

        settings.updateAlertPipeline(0L, false, false, true, "pause scanning",
                actor, User.Role.ADMIN, "203.0.113.9");
        assertThat(queue.enqueue(task)).isFalse();
        assertThat(queue.depth()).isZero();
        queue.drain();
        assertThat(queue.scanned()).isEqualTo(1L);

        settings.updateAlertPipeline(1L, true, false, true, "resume scanning",
                actor, User.Role.ADMIN, "203.0.113.9");
        assertThat(queue.enqueue(task)).isTrue();
        queue.drain();
        assertThat(queue.scanned()).isEqualTo(2L);
    }
}
