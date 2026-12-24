package com.nexachat.admin.service;

import com.nexachat.feed.event.ContentSafetyEvent;
import com.nexachat.rag.safety.service.SafetyRagService;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.dto.AlertRuleRow;
import com.nexachat.admin.exception.SensitiveMessageScanner;
import com.nexachat.admin.repository.AlertRuleRepository;
import com.nexachat.admin.repository.ContentSafetySignalRepository;
public class ContentSafetyScanServiceTest {

    private final AlertRuleRepository rules = mock(AlertRuleRepository.class);
    private final ContentSafetySignalRepository signals = mock(ContentSafetySignalRepository.class);
    private final SensitiveMessageScanner scanner = new SensitiveMessageScanner();
    private final SafetyRagService guidance = new SafetyRagService();

    private ContentSafetyScanService service(AdminProperties properties) {
        return new ContentSafetyScanService(rules, scanner, properties, guidance, signals);
    }

    private static AdminProperties props(boolean enabled, boolean dryRun) {
        return new AdminProperties(null,
                new AdminProperties.Alerts(enabled, dryRun, 100, 4, 500, 120, 3, 10, null, true),
                null, null);
    }

    private static AlertRuleRow rule(boolean builtIn, String category, String severity,
                                     String patternType, String pattern) {
        return new AlertRuleRow(UUID.randomUUID(), "probe", category, severity, patternType,
                pattern, "any", builtIn, true, null, null, Instant.EPOCH, Instant.EPOCH);
    }

    private static ContentSafetyEvent post(String content) {
        return new ContentSafetyEvent(ContentSafetyEvent.SourceType.POST, UUID.randomUUID(),
                UUID.randomUUID(), content);
    }

    @Test
    public void genericBuiltInKeywordAloneDoesNotCreateASignal() {
        when(rules.enabledRules()).thenReturn(List.of(
                rule(true, "CREDENTIAL_SHARING", "HIGH", "KEYWORD", "zebra")));
        ContentSafetyEvent task = post("zebra");

        assertThat(service(props(true, false)).process(task)).isZero();
        verify(signals).apply(task, null);
    }

    @Test
    public void customHighRuleBecomesTheCategory() {
        when(rules.enabledRules()).thenReturn(List.of(
                rule(false, "CUSTOM", "HIGH", "KEYWORD", "zebra")));
        when(signals.apply(any(), eq("CUSTOM"))).thenReturn(1);
        ContentSafetyEvent task = post("zebra crossing");

        assertThat(service(props(true, false)).process(task)).isOne();
        verify(signals).apply(task, "CUSTOM");
    }

    @Test
    public void builtInCardDetectorQualifiesDespiteItsGenericCategory() {
        when(rules.enabledRules()).thenReturn(List.of(
                rule(true, "ID_NUMBER", "HIGH", "CARD", "")));
        when(signals.apply(any(), eq("ID_NUMBER"))).thenReturn(1);
        ContentSafetyEvent task = post("my card is 4111111111111111 exp 12/28");

        assertThat(service(props(true, false)).process(task)).isOne();
        verify(signals).apply(task, "ID_NUMBER");
    }

    @Test
    public void criticalRuleOutranksHighAndRagFallbackUsesHighWarningCategory() {
        when(rules.enabledRules()).thenReturn(List.of(
                rule(false, "CUSTOM", "HIGH", "KEYWORD", "alpha"),
                rule(false, "THREAT_VIOLENCE", "CRITICAL", "KEYWORD", "alert")));
        ContentSafetyEvent task = post("alpha alert");
        when(signals.apply(any(), eq("THREAT_VIOLENCE"))).thenReturn(1);
        assertThat(service(props(true, false)).process(task)).isOne();
        verify(signals).apply(task, "THREAT_VIOLENCE");

        when(rules.enabledRules()).thenReturn(List.of());
        ContentSafetyEvent scam = post("Chuyển khoản gấp để nhận thưởng");
        when(signals.apply(any(), eq("SCAM_PHISHING"))).thenReturn(1);
        assertThat(service(props(true, false)).process(scam)).isOne();
        verify(signals).apply(scam, "SCAM_PHISHING");
    }

    @Test
    public void benignTextWithNoRuleOrRagHitClearsRatherThanCreatesASignal() {
        when(rules.enabledRules()).thenReturn(List.of());
        ContentSafetyEvent task = post("hello everyone");
        when(signals.apply(task, null)).thenReturn(0);

        assertThat(service(props(true, false)).process(task)).isZero();
        verify(signals).apply(task, null);
    }

    @Test
    public void serviceTypeCommentIsPassedThrough() {
        when(rules.enabledRules()).thenReturn(List.of(
                rule(false, "CUSTOM", "HIGH", "KEYWORD", "zebra")));
        ContentSafetyEvent task = new ContentSafetyEvent(ContentSafetyEvent.SourceType.COMMENT,
                UUID.randomUUID(), UUID.randomUUID(), "zebra");
        when(signals.apply(task, "CUSTOM")).thenReturn(1);

        assertThat(service(props(true, false)).process(task)).isOne();
        verify(signals).apply(task, "CUSTOM");
    }

    @Test
    public void dryRunDisabledAndBlankContentNeverTouchTheRepository() {
        ContentSafetyEvent task = post("zebra");
        when(rules.enabledRules()).thenReturn(List.of(
                rule(false, "CUSTOM", "HIGH", "KEYWORD", "zebra")));

        assertThat(service(props(true, true)).process(task)).isZero();
        assertThat(service(props(false, false)).process(task)).isZero();
        assertThat(service(props(true, false)).process(post("   "))).isZero();
        verifyNoInteractions(signals);
    }

    @Test
    public void disabledPipelineDoesNotEvenReadRules() {
        assertThat(service(props(false, false)).process(post("zebra"))).isZero();
        verifyNoInteractions(rules, signals);
    }
}
