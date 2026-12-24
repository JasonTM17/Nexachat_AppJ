package com.nexachat.admin.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.admin.dto.AlertRuleRow;
import com.nexachat.admin.exception.SensitiveMessageScanner;
import com.nexachat.admin.repository.AlertRuleRepository;
/** C5-03: the rule editor's optional PATCH and DELETE reasons land on the audit row. */
@ExtendWith(MockitoExtension.class)
public class AlertRuleServiceTest {

    @Mock
    private AlertRuleRepository repository;
    @Mock
    private SensitiveMessageScanner scanner;
    @Mock
    private AdminAuditService auditService;
    @Mock
    private AdminAuthorityService authority;

    private AlertRuleService service;

    private final UUID actorId = UUID.randomUUID();
    private final UUID ruleId = UUID.randomUUID();

    @BeforeEach
    public void setUp() {
        org.mockito.Mockito.lenient().when(authority.lockActiveStaff(any(), any(User.Role[].class)))
                .thenReturn(User.Role.ADMIN);
        service = new AlertRuleService(repository, scanner, auditService, authority);
    }

    @Test
    public void patchedReasonIsAuditedWithTheRuleUpdate() {
        AlertRuleRow rule = customRule();
        when(repository.findById(ruleId)).thenReturn(Optional.of(rule), Optional.of(rule));

        AlertRuleRow updated = service.update(ruleId, null, null, null, null, null, null, null,
                true, "disabling during the payments migration", actorId, User.Role.ADMIN,
                "203.0.113.7");

        assertThat(updated).isSameAs(rule);
        verify(auditService).record(eq(actorId), eq(User.Role.ADMIN), eq("RULE_UPDATE"),
                eq("alert_rule"), eq(ruleId.toString()), eq("disabling during the payments migration"),
                eq(ruleDetail("Payments keyword", "CUSTOM", "MEDIUM", "KEYWORD", "invoice",
                        "any", null, true)),
                eq("203.0.113.7"));
    }

    @Test
    public void patchedRuleWithoutAReasonAuditsANullReason() {
        AlertRuleRow rule = customRule();
        when(repository.findById(ruleId)).thenReturn(Optional.of(rule), Optional.of(rule));

        service.update(ruleId, null, null, null, null, null, null, null, false, null,
                actorId, User.Role.ADMIN, "203.0.113.7");

        verify(auditService).record(eq(actorId), eq(User.Role.ADMIN), eq("RULE_UPDATE"),
                eq("alert_rule"), eq(ruleId.toString()), isNull(),
                eq(ruleDetail("Payments keyword", "CUSTOM", "MEDIUM", "KEYWORD", "invoice",
                        "any", null, false)),
                eq("203.0.113.7"));
    }

    @Test
    public void deletedReasonIsAuditedWithTheRuleDelete() {
        AlertRuleRow rule = customRule();
        when(repository.findById(ruleId)).thenReturn(Optional.of(rule));

        service.delete(ruleId, "duplicate of rule X", actorId, User.Role.ADMIN, "203.0.113.7");

        verify(repository).delete(ruleId);
        verify(auditService).record(eq(actorId), eq(User.Role.ADMIN), eq("RULE_DELETE"),
                eq("alert_rule"), eq(ruleId.toString()), eq("duplicate of rule X"),
                eq(Map.of("name", "Payments keyword")), eq("203.0.113.7"));
    }

    @Test
    public void deletedRuleWithoutAReasonAuditsANullReason() {
        AlertRuleRow rule = customRule();
        when(repository.findById(ruleId)).thenReturn(Optional.of(rule));

        service.delete(ruleId, null, actorId, User.Role.ADMIN, "203.0.113.7");

        verify(repository).delete(ruleId);
        verify(auditService).record(eq(actorId), eq(User.Role.ADMIN), eq("RULE_DELETE"),
                eq("alert_rule"), eq(ruleId.toString()), isNull(),
                eq(Map.of("name", "Payments keyword")), eq("203.0.113.7"));
    }

    @Test
    public void builtinDeleteReasonIsAuditedWithTheDisable() {
        AlertRuleRow builtIn = new AlertRuleRow(ruleId, "Built-in scanner", "BUILT_IN", "MEDIUM",
                "REGEX", "pattern", "any", true, true, null, null, Instant.EPOCH, Instant.EPOCH);
        when(repository.findById(ruleId)).thenReturn(Optional.of(builtIn));

        service.delete(ruleId, "rule was superseded by the new scanner", actorId,
                User.Role.ADMIN, "203.0.113.7");

        verify(repository).setEnabled(ruleId, false);
        verify(auditService).record(eq(actorId), eq(User.Role.ADMIN), eq("RULE_UPDATE"),
                eq("alert_rule"), eq(ruleId.toString()), eq("rule was superseded by the new scanner"),
                eq(Map.of("enabled", false, "severity", "MEDIUM", "name", "Built-in scanner")),
                eq("203.0.113.7"));
    }

    @Test
    public void createdReasonIsAuditedWithTheRuleCreate() {
        AlertRuleRow rule = customRule();
        when(repository.findById(any())).thenReturn(Optional.of(rule));

        AlertRuleRow created = service.create("Payments keyword", "CUSTOM", "MEDIUM", "KEYWORD",
                "invoice", "any", null, null, "new invoice scam wave", actorId, User.Role.ADMIN,
                "203.0.113.7");

        assertThat(created).isSameAs(rule);
        verify(auditService).record(eq(actorId), eq(User.Role.ADMIN), eq("RULE_CREATE"),
                eq("alert_rule"), any(), eq("new invoice scam wave"),
                eq(ruleDetail("Payments keyword", "CUSTOM", "MEDIUM", "KEYWORD", "invoice",
                        "any", null, true)),
                eq("203.0.113.7"));
    }

    @Test
    public void createdRuleWithoutAReasonStillAuditsANullReason() {
        AlertRuleRow rule = customRule();
        when(repository.findById(any())).thenReturn(Optional.of(rule));

        service.create("Payments keyword", "CUSTOM", "MEDIUM", "KEYWORD",
                "invoice", "any", null, false, null, actorId, User.Role.ADMIN, "203.0.113.7");

        verify(auditService).record(eq(actorId), eq(User.Role.ADMIN), eq("RULE_CREATE"),
                eq("alert_rule"), any(), isNull(),
                eq(ruleDetail("Payments keyword", "CUSTOM", "MEDIUM", "KEYWORD", "invoice",
                        "any", null, false)),
                eq("203.0.113.7"));
    }

    @Test
    void customRuleUpdatePersistsAllEditableFieldsAndRevalidatesThePattern() {
        AlertRuleRow rule = customRule();
        when(repository.findById(ruleId)).thenReturn(Optional.of(rule), Optional.of(rule));

        service.update(ruleId, "Renamed", "SCAM_PHISHING", "HIGH", "REGEX",
                "  zebra\\s+unicorn  ", "VI", "  updated description  ", false, "retune",
                actorId, User.Role.ADMIN, "203.0.113.7");

        verify(scanner).validatePattern("REGEX", "zebra\\s+unicorn");
        verify(repository).update(ruleId, "Renamed", "SCAM_PHISHING", "HIGH", "REGEX",
                "zebra\\s+unicorn", "vi", "updated description", false);
        verify(auditService).record(eq(actorId), eq(User.Role.ADMIN), eq("RULE_UPDATE"),
                eq("alert_rule"), eq(ruleId.toString()), eq("retune"),
                eq(ruleDetail("Renamed", "SCAM_PHISHING", "HIGH", "REGEX",
                        "zebra\\s+unicorn", "vi", "updated description", false)),
                eq("203.0.113.7"));
    }

    @Test
    void customRuleBlankLocaleAndDescriptionResetToDefaults() {
        AlertRuleRow rule = new AlertRuleRow(ruleId, "Payments keyword", "CUSTOM", "MEDIUM",
                "KEYWORD", "invoice", "vi", false, true, "old description", actorId,
                Instant.EPOCH, Instant.EPOCH);
        when(repository.findById(ruleId)).thenReturn(Optional.of(rule), Optional.of(rule));

        service.update(ruleId, null, null, null, null, null, "  ", "   ", true, null,
                actorId, User.Role.ADMIN, "203.0.113.7");

        verify(repository).update(ruleId, rule.name(), rule.category(), rule.severity(),
                rule.patternType(), rule.pattern(), "any", null, true);
    }

    @Test
    void customRuleTypeChangeToCardStoresSentinelWithoutValidatingPattern() {
        AlertRuleRow rule = customRule();
        when(repository.findById(ruleId)).thenReturn(Optional.of(rule), Optional.of(rule));

        service.update(ruleId, null, null, null, "card", "ignored", null, null, null, null,
                actorId, User.Role.ADMIN, "203.0.113.7");

        verify(scanner, never()).validatePattern(any(), any());
        verify(repository).update(ruleId, rule.name(), rule.category(), rule.severity(),
                "CARD", "card-detector", rule.locale(), rule.description(), true);
    }

    @Test
    void customRuleTypeChangeFromCardRequiresAPattern() {
        AlertRuleRow cardRule = new AlertRuleRow(ruleId, "Card detector", "CUSTOM", "MEDIUM",
                "CARD", "card-detector", "any", false, true, null, actorId,
                Instant.EPOCH, Instant.EPOCH);
        when(repository.findById(ruleId)).thenReturn(Optional.of(cardRule));

        assertThatThrownBy(() -> service.update(ruleId, null, null, null, "KEYWORD", null,
                null, null, null, null, actorId, User.Role.ADMIN, "203.0.113.7"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(repository, never()).update(any(), any(), any(), any(), any(), any(), any(),
                any(), anyBoolean());
    }

    @Test
    void customRuleTypeChangeFromCardWithPatternValidatesTheNewType() {
        AlertRuleRow cardRule = new AlertRuleRow(ruleId, "Card detector", "CUSTOM", "MEDIUM",
                "CARD", "card-detector", "any", false, true, null, actorId,
                Instant.EPOCH, Instant.EPOCH);
        when(repository.findById(ruleId)).thenReturn(Optional.of(cardRule), Optional.of(cardRule));

        service.update(ruleId, null, null, null, "KEYWORD", "new keyword", null, null, null,
                null, actorId, User.Role.ADMIN, "203.0.113.7");

        verify(scanner).validatePattern("KEYWORD", "new keyword");
        verify(repository).update(ruleId, cardRule.name(), cardRule.category(),
                cardRule.severity(), "KEYWORD", "new keyword", cardRule.locale(),
                cardRule.description(), true);
    }

    @Test
    void builtInRuleRejectsEveryFieldOutsideSeverityAndEnabled() {
        AlertRuleRow builtIn = new AlertRuleRow(ruleId, "Built-in scanner", "SELF_HARM", "MEDIUM",
                "KEYWORD", "pattern", "en", true, true, "built-in description", null,
                Instant.EPOCH, Instant.EPOCH);
        when(repository.findById(ruleId)).thenReturn(Optional.of(builtIn));

        record Attempt(String name, String category, String severity, String patternType,
                       String pattern, String locale, String description, Boolean enabled) {
        }
        var attempts = java.util.List.of(
                new Attempt("renamed", null, null, null, null, null, null, null),
                new Attempt(null, "CUSTOM", null, null, null, null, null, null),
                new Attempt(null, null, null, "REGEX", null, null, null, null),
                new Attempt(null, null, null, null, "other", null, null, null),
                new Attempt(null, null, null, null, null, "vi", null, null),
                new Attempt(null, null, null, null, null, null, "edited", null));
        for (Attempt attempt : attempts) {
            assertThatThrownBy(() -> service.update(ruleId, attempt.name(), attempt.category(),
                    attempt.severity(), attempt.patternType(), attempt.pattern(),
                    attempt.locale(), attempt.description(), attempt.enabled(), "probe",
                    actorId, User.Role.ADMIN, "203.0.113.7"))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getCode())
                    .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        }
        verify(repository, never()).update(any(), any(), any(), any(), any(), any(), any(),
                any(), anyBoolean());
    }

    @Test
    void builtInRuleStillAcceptsSeverityAndEnabledChanges() {
        AlertRuleRow builtIn = new AlertRuleRow(ruleId, "Built-in scanner", "SELF_HARM", "MEDIUM",
                "KEYWORD", "pattern", "en", true, true, "built-in description", null,
                Instant.EPOCH, Instant.EPOCH);
        when(repository.findById(ruleId)).thenReturn(Optional.of(builtIn), Optional.of(builtIn));

        service.update(ruleId, null, null, "HIGH", null, null, null, null, false, "tune",
                actorId, User.Role.ADMIN, "203.0.113.7");

        verify(repository).update(ruleId, "Built-in scanner", "SELF_HARM", "HIGH", "KEYWORD",
                "pattern", "en", "built-in description", false);
    }

    @Test
    void customRuleUpdateRejectsUnknownCategoryOrPatternType() {
        AlertRuleRow rule = customRule();
        when(repository.findById(ruleId)).thenReturn(Optional.of(rule));

        assertThatThrownBy(() -> service.update(ruleId, null, "BOGUS", null, null, null,
                null, null, null, null, actorId, User.Role.ADMIN, "203.0.113.7"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> service.update(ruleId, null, null, null, "BOGUS", null,
                null, null, null, null, actorId, User.Role.ADMIN, "203.0.113.7"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> service.update(ruleId, null, null, null, null, null,
                "toolonglocale", null, null, null, actorId, User.Role.ADMIN, "203.0.113.7"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(repository, never()).update(any(), any(), any(), any(), any(), any(), any(),
                any(), anyBoolean());
    }

    @Test
    void createNormalizesLocalePatternAndDescription() {
        AlertRuleRow rule = customRule();
        when(repository.findById(any())).thenReturn(Optional.of(rule));

        service.create("  Payments keyword  ", "CUSTOM", "MEDIUM", "KEYWORD",
                "  invoice  ", "  ", "  new description  ", true, "create",
                actorId, User.Role.ADMIN, "203.0.113.7");

        verify(repository).insert(any(UUID.class), eq("Payments keyword"), eq("CUSTOM"),
                eq("MEDIUM"), eq("KEYWORD"), eq("invoice"), eq("any"), eq(false), eq(true),
                eq("new description"), eq(actorId));
    }

    @Test
    void createValidatesAndStoresTheExactTrimmedPattern() {
        when(repository.findById(any())).thenReturn(Optional.of(customRule()));

        service.create("  trimmed rule  ", "CUSTOM", "MEDIUM", "REGEX",
                "  zebra\\s+unicorn  ", "EN", "  desc  ", true, "create",
                actorId, User.Role.ADMIN, "203.0.113.7");

        verify(scanner).validatePattern("REGEX", "zebra\\s+unicorn");
        verify(repository).insert(any(UUID.class), eq("trimmed rule"), eq("CUSTOM"),
                eq("MEDIUM"), eq("REGEX"), eq("zebra\\s+unicorn"), eq("en"), eq(false),
                eq(true), eq("desc"), eq(actorId));
        verify(auditService).record(eq(actorId), eq(User.Role.ADMIN), eq("RULE_CREATE"),
                eq("alert_rule"), any(), eq("create"),
                eq(ruleDetail("trimmed rule", "CUSTOM", "MEDIUM", "REGEX",
                        "zebra\\s+unicorn", "en", "desc", true)),
                eq("203.0.113.7"));
    }

    @Test
    void dryRunTrimsPatternLikeCreateAndRejectsNulBytes() {
        when(scanner.scan(any(), any())).thenReturn(List.of());
        service.test("KEYWORD", "  foo  ", "foo");
        verify(scanner).validatePattern("KEYWORD", "foo");

        ApiException patternNul = catchThrowableOfType(ApiException.class,
                () -> service.test("KEYWORD", "fo\0o", "foo"));
        assertThat(patternNul.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        ApiException sampleNul = catchThrowableOfType(ApiException.class,
                () -> service.test("KEYWORD", "foo", "fo\0o"));
        assertThat(sampleNul.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        ApiException createNul = catchThrowableOfType(ApiException.class,
                () -> service.create("nul-rule", "CUSTOM", "MEDIUM", "KEYWORD",
                        "pa\0ttern", "any", null, true, "reason",
                        actorId, User.Role.ADMIN, "203.0.113.7"));
        assertThat(createNul.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    private static Map<String, Object> ruleDetail(String name, String category, String severity,
                                                  String patternType, String pattern, String locale,
                                                  String description, boolean enabled) {
        Map<String, Object> detail = new LinkedHashMap<>();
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

    private AlertRuleRow customRule() {
        return new AlertRuleRow(ruleId, "Payments keyword", "CUSTOM", "MEDIUM", "KEYWORD",
                "invoice", "any", false, true, null, actorId, Instant.EPOCH, Instant.EPOCH);
    }
}
