package com.nexachat.admin.service;

import com.nexachat.rag.safety.service.SafetyRagService;
import com.nexachat.summary.support.ConversationAiOptOuts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import java.util.List;
import java.util.Map;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.dto.AlertRuleRow;
import com.nexachat.admin.exception.SensitiveMessageScanner;
import com.nexachat.admin.repository.AlertRepository;
import com.nexachat.admin.repository.AlertRuleRepository;
import com.nexachat.admin.repository.SafetySignalRepository;
import com.nexachat.admin.support.AlertScanQueue;
/**
 * Executes one queued scan task: opt-out check, rule scan, per-category
 * merge and reference-only high-risk signal (legacy mode retains snippets). Runs on the bounded queue drain —
 * never inside the send transaction.
 *
 * <p>Privacy boundary enforced here (not only at enqueue): the sender's AI
 * opt-out state is re-read per task, so an opt-out taken between send and
 * drain still suppresses analysis.
 */
@Service
public class AlertScanService {

    private static final Logger log = LoggerFactory.getLogger(AlertScanService.class);

    /** Signals "skipped because the sender opted out" so the queue can count it. */
    public static final class OptedOutSkip extends RuntimeException {
        private OptedOutSkip() {
            super(null, null, false, false);
        }
    }

    private final AlertRuleRepository ruleRepository;
    private final AlertRepository alertRepository;
    private final SensitiveMessageScanner scanner;
    private final ConversationAiOptOuts optOuts;
    private final AdminProperties properties;
    private final AdminOpsSettingsService runtimeSettings;
    private final SafetyRagService guidance;
    private final SafetySignalRepository signals;

    /** Legacy constructor: uses {@link AdminProperties} for alert pipeline flags only. */
    public AlertScanService(AlertRuleRepository ruleRepository,
                            AlertRepository alertRepository,
                            SensitiveMessageScanner scanner,
                            ConversationAiOptOuts optOuts,
                            AdminProperties properties, SafetyRagService guidance,
                            SafetySignalRepository signals) {
        this(ruleRepository, alertRepository, scanner, optOuts, properties, null, guidance, signals);
    }

    @Autowired
    public AlertScanService(AlertRuleRepository ruleRepository,
                            AlertRepository alertRepository,
                            SensitiveMessageScanner scanner,
                            ConversationAiOptOuts optOuts,
                            AdminProperties properties,
                            AdminOpsSettingsService runtimeSettings,
                            SafetyRagService guidance,
                            SafetySignalRepository signals) {
        this.guidance = guidance;
        this.signals = signals;
        this.ruleRepository = ruleRepository;
        this.alertRepository = alertRepository;
        this.scanner = scanner;
        this.optOuts = optOuts;
        this.properties = properties;
        this.runtimeSettings = runtimeSettings;
    }

    /**
     * Effective controls for this task: runtime DB settings when wired (change
     * without restart), else the static AdminProperties fallback.
     */
    private AdminOpsSettingsService.RuntimeAlertPipeline flags() {
        if (runtimeSettings != null) {
            return runtimeSettings.runtimeAlertPipeline();
        }
        AdminProperties.Alerts alerts = properties.alerts();
        return new AdminOpsSettingsService.RuntimeAlertPipeline(
                alerts.enabled(), alerts.dryRun(), alerts.referenceOnly());
    }

    /**
     * Scans one queued message and persists its alerts.
     *
     * @return number of alert rows written (0 in dry-run mode or on no-match)
     * @throws OptedOutSkip when the sender opted out of AI analysis here
     */
    public int process(AlertScanQueue.ScanTask task) {
        AdminOpsSettingsService.RuntimeAlertPipeline flags = flags();
        if (!flags.enabled()) return 0;
        if (optOuts.isOptedOut(task.conversationId(), task.senderId())) {
            throw new OptedOutSkip();
        }
        if (!alertRepository.isMessageScannable(task.messageId(), task.conversationId(), task.senderId())) {
            return 0;
        }
        List<AlertRuleRow> rules = ruleRepository.enabledRules();
        List<SensitiveMessageScanner.Match> matches;
        try {
            matches = scanner.scan(task.content(), rules);
        } catch (SensitiveMessageScanner.ScanStepBudgetExceededException budgetExceeded) {
            // The per-rule step budget already catches this inside the scanner;
            // this outer guard keeps a queued scan bounded no matter what a rule does.
            log.warn("Alert scan aborted: a rule exceeded the step budget");
            return 0;
        }
        if (flags.referenceOnly()) {
            var warning = guidance.assess(task.content(), true);
            if (flags.dryRun()) return 0;
            // Generic built-in keywords alone are insufficient evidence for these three risks.
            String category = matches.stream().map(SensitiveMessageScanner.Match::rule)
                    .filter(rule -> "CRITICAL".equals(rule.severity()) || "HIGH".equals(rule.severity()))
                    .filter(rule -> !rule.builtIn() || "CARD".equals(rule.patternType())
                            || !List.of("SCAM_PHISHING", "CREDENTIAL_SHARING", "ID_NUMBER").contains(rule.category()))
                    .sorted(java.util.Comparator.comparing(rule -> !"CRITICAL".equals(rule.severity())))
                    .map(AlertRuleRow::category).findFirst()
                    .orElse(warning != null && warning.high() ? warning.category() : null);
            return category == null ? 0 : signals.record(task, category);
        }
        if (matches.isEmpty()) {
            return 0;
        }
        Map<String, SensitiveMessageScanner.CategoryMatch> grouped = scanner.byCategory(matches);
        boolean dryRun = flags.dryRun();
        int created = 0;
        for (SensitiveMessageScanner.CategoryMatch group : grouped.values()) {
            if (dryRun) {
                log.info("Alert dry-run match: category={} severity={} rules={}",
                        group.category(), group.severity(), group.ruleIds().size());
                continue;
            }
            String snippet = scanner.snippet(task.content(), group.firstMatch(),
                    properties.alerts().snippetMaxChars());
            if (alertRepository.insertAlert(task.messageId(), task.conversationId(), task.senderId(),
                    task.seq(), group.category(), group.severity().name(), group.ruleIds(),
                    snippet, false, task.rescan())) {
                created++;
            }
        }
        return created;
    }
}
