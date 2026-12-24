package com.nexachat.admin.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.nexachat.admin.dto.AlertRuleRow;
import com.nexachat.admin.exception.SensitiveMessageScanner;
import com.nexachat.admin.model.AlertCategory;
import com.nexachat.admin.model.AlertSeverity;
import com.nexachat.admin.repository.AlertRuleRepository;
/**
 * CRUD for {@code alert_rules}. Built-in rules are immutable — they may only
 * be toggled or re-severitied — while custom rules are fully editable and
 * deletable. Every pattern is validated at write time by
 * {@link SensitiveMessageScanner#validatePattern} so a bad regex can never
 * reach the scan loop.
 */
@Service
public class AlertRuleService {

    /** Stored in {@code pattern} for CARD rules — the column is NOT NULL and the detector ignores it. */
    private static final String CARD_PATTERN_SENTINEL = "card-detector";
    private static final int MAX_LOCALE_CHARS = 8;
    private static final int MAX_DESCRIPTION_CHARS = 500;

    private final AlertRuleRepository repository;
    private final SensitiveMessageScanner scanner;
    private final AdminAuditService auditService;
    private final AdminAuthorityService authority;

    public AlertRuleService(AlertRuleRepository repository,
                            SensitiveMessageScanner scanner,
                            AdminAuditService auditService,
                            AdminAuthorityService authority) {
        this.repository = repository;
        this.scanner = scanner;
        this.auditService = auditService;
        this.authority = authority;
    }

    @Transactional(readOnly = true)
    public List<AlertRuleRow> list() {
        return repository.findAll();
    }

    @Transactional
    public AlertRuleRow create(String name, String category, String severity,
                               String patternType, String pattern, String locale,
                               String description, Boolean enabled, String reason,
                               UUID actorId, User.Role actorRole, String ip) {
        User.Role liveRole = authority.lockActiveStaff(actorId, User.Role.ADMIN);
        rejectNul(reason, "reason");
        AlertCategory cat = AlertCategory.parse(category);
        AlertSeverity sev = AlertSeverity.parse(severity);
        String type = normalizeType(patternType);
        // Validate the exact trimmed value that will be persisted; validating
        // raw padded text could accept a regex whose trimmed form is invalid.
        String normalizedPattern;
        if ("CARD".equals(type)) {
            normalizedPattern = CARD_PATTERN_SENTINEL;
        } else {
            rejectNul(pattern, "pattern");
            normalizedPattern = pattern == null ? null : pattern.trim();
            scanner.validatePattern(type, normalizedPattern);
        }
        UUID id = UUID.randomUUID();
        boolean newEnabled = enabled == null || enabled;
        String normalizedName = requireText(name, "name", 200);
        String normalizedLocale = normalizeLocale(locale);
        String normalizedDescription = normalizeDescription(description);
        repository.insert(id, normalizedName, cat.name(), sev.name(), type,
                normalizedPattern, normalizedLocale, false, newEnabled, normalizedDescription,
                actorId);
        // Rule creation is a safety-routing mutation just like update/delete;
        // keep the operator's confirmation reason and the effective rule
        // definition on the audit row. Older clients can omit reason and still
        // audit null exactly as before.
        auditService.record(actorId, liveRole, "RULE_CREATE", "alert_rule", id.toString(),
                reason, ruleDetail(normalizedName, cat.name(), sev.name(), type, normalizedPattern,
                        normalizedLocale, normalizedDescription, newEnabled), ip);
        return repository.findById(id).orElseThrow();
    }

    @Transactional
    public AlertRuleRow update(UUID ruleId, String name, String category, String severity,
                               String patternType, String pattern, String locale,
                               String description, Boolean enabled, String reason,
                               UUID actorId, User.Role actorRole, String ip) {
        User.Role liveRole = authority.lockActiveStaff(actorId, User.Role.ADMIN);
        rejectNul(reason, "reason");
        AlertRuleRow existing = requireRule(ruleId);
        if (existing.builtIn() && (name != null || category != null || patternType != null
                || pattern != null || locale != null || description != null)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Built-in rules can only change severity or be enabled and disabled");
        }
        String newSeverity = severity == null || severity.isBlank()
                ? existing.severity() : AlertSeverity.parse(severity).name();
        String newType = patternType == null ? existing.patternType() : normalizeType(patternType);
        final String newPattern;
        if ("CARD".equals(newType)) {
            newPattern = CARD_PATTERN_SENTINEL;
        } else {
            if (pattern == null && "CARD".equals(existing.patternType())) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "pattern is required when changing away from the card detector");
            }
            newPattern = pattern == null ? existing.pattern() : pattern.trim();
            rejectNul(newPattern, "pattern");
            // Re-validate the effective (type, pattern) pair so a regex or
            // keyword rule can never be saved with an invalid shape after an
            // edit, including when only the pattern type changed.
            scanner.validatePattern(newType, newPattern);
        }
        String newCategory = category == null
                ? existing.category() : AlertCategory.parse(category).name();
        String newName = name == null || name.isBlank() ? existing.name()
                : requireText(name, "name", 200);
        String newLocale = locale == null ? existing.locale() : normalizeLocale(locale);
        String newDescription = description == null
                ? existing.description() : normalizeDescription(description);
        boolean newEnabled = enabled == null ? existing.enabled() : enabled;
        repository.update(ruleId, newName, newCategory, newSeverity, newType, newPattern,
                newLocale, newDescription, newEnabled);
        // C5-03: the rule editor's optional justification lands on the audit
        // row instead of the fixed null: old clients that send no reason keep
        // auditing exactly as before. Record the full effective definition so
        // a pattern/category/locale edit is reconstructable from the audit log.
        auditService.record(actorId, liveRole, "RULE_UPDATE", "alert_rule", ruleId.toString(),
                reason, ruleDetail(newName, newCategory, newSeverity, newType, newPattern,
                        newLocale, newDescription, newEnabled), ip);
        return repository.findById(ruleId).orElseThrow();
    }

    @Transactional
    public void delete(UUID ruleId, String reason, UUID actorId, User.Role actorRole, String ip) {
        User.Role liveRole = authority.lockActiveStaff(actorId, User.Role.ADMIN);
        rejectNul(reason, "reason");
        AlertRuleRow existing = requireRule(ruleId);
        if (existing.builtIn()) {
            // Contract: DELETE on a built-in disables it instead of refusing.
            repository.setEnabled(ruleId, false);
            // The delete dialog's optional justification lands on the audit
            // row instead of the fixed null — same contract as the PATCH
            // reason above: body-less deletes (curl, old clients) keep
            // auditing exactly as before.
            auditService.record(actorId, liveRole, "RULE_UPDATE", "alert_rule", ruleId.toString(),
                    reason, Map.of("enabled", false, "severity", existing.severity(),
                            "name", existing.name()), ip);
            return;
        }
        repository.delete(ruleId);
        auditService.record(actorId, liveRole, "RULE_DELETE", "alert_rule", ruleId.toString(),
                reason, Map.of("name", existing.name()), ip);
    }

    /**
     * Dry-run an arbitrary pattern against operator-supplied sample text.
     * Returns match offsets and the same redacted snippet the pipeline would
     * store — the rule editor's live preview.
     */
    public Map<String, Object> test(String patternType, String pattern, String sampleText) {
        String type = normalizeType(patternType);
        String probePattern;
        if ("CARD".equals(type)) {
            probePattern = CARD_PATTERN_SENTINEL;
        } else {
            rejectNul(pattern, "pattern");
            probePattern = pattern == null ? null : pattern.trim();
            scanner.validatePattern(type, probePattern);
        }
        rejectNul(sampleText, "sampleText");
        String sample = sampleText == null ? "" : sampleText;
        AlertRuleRow probe = new AlertRuleRow(UUID.randomUUID(), "probe",
                "CUSTOM", "MEDIUM", type, probePattern,
                "any", false, true, null, null, null, null);
        List<SensitiveMessageScanner.Match> matches = scanner.scan(sample, List.of(probe));
        List<Map<String, Object>> hits = matches.stream()
                .map(m -> Map.<String, Object>of(
                        "offset", m.offset(),
                        "length", m.length(),
                        "snippet", scanner.snippet(sample, m, 80)))
                .toList();
        return Map.of("matched", !hits.isEmpty(), "matches", hits);
    }

    private AlertRuleRow requireRule(UUID ruleId) {
        return repository.findById(ruleId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.ALERT_RULE_NOT_FOUND,
                        "Rule not found"));
    }

    private static String normalizeType(String patternType) {
        String type = patternType == null ? "" : patternType.trim().toUpperCase(java.util.Locale.ROOT);
        if (!type.equals("KEYWORD") && !type.equals("REGEX") && !type.equals("CARD")) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown pattern type");
        }
        return type;
    }

    private static String requireText(String value, String field, int max) {
        rejectNul(value, field);
        if (value == null || value.isBlank() || value.trim().length() > max) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    field + " must be 1-" + max + " characters");
        }
        return value.trim();
    }

    private static Map<String, Object> ruleDetail(String name, String category, String severity,
                                                  String patternType, String pattern, String locale,
                                                  String description, boolean enabled) {
        Map<String, Object> detail = new java.util.LinkedHashMap<>();
        detail.put("name", name);
        detail.put("category", category);
        detail.put("severity", severity);
        detail.put("patternType", patternType);
        detail.put("pattern", pattern);
        detail.put("locale", locale);
        detail.put("description", description);
        detail.put("enabled", enabled);
        return detail;
    }

    private static void rejectNul(String value, String field) {
        if (value != null && value.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    field + " must not contain NUL bytes");
        }
    }

    /**
     * Locales are short metadata tags ({@code any}, {@code en}, {@code vi});
     * null or blank means the catch-all {@code any}. Normalized to lower case
     * so filtering and display stay predictable.
     */
    private static String normalizeLocale(String locale) {
        if (locale == null) {
            return "any";
        }
        String normalized = locale.trim().toLowerCase(java.util.Locale.ROOT);
        if (normalized.isEmpty()) {
            return "any";
        }
        if (normalized.length() > MAX_LOCALE_CHARS || !normalized.matches("[a-z0-9_-]+")) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "locale must be 1-" + MAX_LOCALE_CHARS + " characters");
        }
        return normalized;
    }

    /** Blank descriptions clear to null; longer than the column bound is rejected. */
    private static String normalizeDescription(String description) {
        if (description == null) {
            return null;
        }
        rejectNul(description, "description");
        String trimmed = description.trim();
        if (trimmed.length() > MAX_DESCRIPTION_CHARS) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "description must be at most " + MAX_DESCRIPTION_CHARS + " characters");
        }
        return trimmed.isEmpty() ? null : trimmed;
    }
}
