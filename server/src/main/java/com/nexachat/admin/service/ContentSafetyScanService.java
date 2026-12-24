package com.nexachat.admin.service;

import com.nexachat.rag.safety.service.SafetyRagService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import java.util.Comparator;
import java.util.List;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.dto.AlertRuleRow;
import com.nexachat.admin.exception.SensitiveMessageScanner;
import com.nexachat.admin.repository.AlertRuleRepository;
import com.nexachat.admin.repository.ContentSafetySignalRepository;
/**
 * Runs one queued public-content scan after commit: plaintext rule scan plus
 * local RAG warning assessment, then the same reference-only category policy
 * used by the private message pipeline: a qualifying non-generic HIGH/CRITICAL
 * rule wins, otherwise a high RAG warning, otherwise no signal.
 *
 * <p>Respects the admin alert kill switch and dry-run flag at drain time, so
 * toggling either suppresses new writes (and removals) without touching
 * stored rows. No content leaves this class.
 */
@Service
public class ContentSafetyScanService {

    private static final Logger log = LoggerFactory.getLogger(ContentSafetyScanService.class);

    /** Generic built-in categories need a stronger signal than a bare keyword. */
    private static final List<String> GENERIC_BUILT_IN_CATEGORIES =
            List.of("SCAM_PHISHING", "CREDENTIAL_SHARING", "ID_NUMBER");

    private final AlertRuleRepository ruleRepository;
    private final SensitiveMessageScanner scanner;
    private final AdminProperties properties;
    private final SafetyRagService guidance;
    private final ContentSafetySignalRepository signals;

    public ContentSafetyScanService(AlertRuleRepository ruleRepository,
                                    SensitiveMessageScanner scanner,
                                    AdminProperties properties,
                                    SafetyRagService guidance,
                                    ContentSafetySignalRepository signals) {
        this.ruleRepository = ruleRepository;
        this.scanner = scanner;
        this.properties = properties;
        this.guidance = guidance;
        this.signals = signals;
    }

    /**
     * Scans one public post/comment body and persists or clears its signal.
     *
     * @return rows inserted, updated or removed (0 when disabled, dry-run, or
     *         the source no longer matches)
     */
    public int process(com.nexachat.feed.event.ContentSafetyEvent task) {
        if (task == null || !properties.alerts().enabled()) {
            return 0;
        }
        String content = task.content();
        if (content == null || content.isBlank()) {
            return 0;
        }
        List<AlertRuleRow> rules = ruleRepository.enabledRules();
        List<SensitiveMessageScanner.Match> matches;
        try {
            matches = scanner.scan(content, rules);
        } catch (SensitiveMessageScanner.ScanStepBudgetExceededException budgetExceeded) {
            log.warn("Content safety scan aborted: a rule exceeded the step budget");
            return 0;
        }
        com.nexachat.rag.safety.support.SafetyGuidance.Warning warning = guidance.assess(content, true);
        String category = matches.stream().map(SensitiveMessageScanner.Match::rule)
                .filter(rule -> "CRITICAL".equals(rule.severity()) || "HIGH".equals(rule.severity()))
                .filter(rule -> !rule.builtIn() || "CARD".equals(rule.patternType())
                        || !GENERIC_BUILT_IN_CATEGORIES.contains(rule.category()))
                .sorted(Comparator.comparing(rule -> !"CRITICAL".equals(rule.severity())))
                .map(AlertRuleRow::category).findFirst()
                .orElse(warning != null && warning.high() ? warning.category() : null);
        if (properties.alerts().dryRun()) {
            return 0;
        }
        return signals.apply(task, category);
    }
}
