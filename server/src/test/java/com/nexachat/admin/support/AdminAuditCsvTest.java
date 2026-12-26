package com.nexachat.admin.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.admin.service.AdminAuditService;
class AdminAuditCsvTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private static AdminAuditService.Entry entry(long id, String actorName, String reason,
                                                 String targetId, Map<String, Object> detail) {
        return new AdminAuditService.Entry(id, UUID.fromString("11111111-1111-1111-1111-111111111111"),
                actorName, "ADMIN", "USER_SUSPEND", "USER", targetId, reason, detail,
                "203.0.113.7", Instant.parse("2026-12-22T10:00:00Z"));
    }

    @Test
    void rendersHeaderAndEscapesRfc4180FieldsPlusFormulas() {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("note", "a,b\"c\nd");
        detail.put("nested", Map.of("k", "v"));

        String csv = AdminAuditCsv.render(List.of(
                entry(1, "=HYPERLINK(\"http://evil\")", "line1,\"quoted\"\nline2",
                        "-target", detail),
                entry(2, "+Command", " leading space", "@SUM(A1)", null),
                entry(3, "-2+3", "\ttabbed", "=1+1", null),
                entry(4, "\rcr", "plain", "ok", null)), objectMapper);

        String[] lines = csv.split("\r\n", -1);
        assertThat(lines[0]).isEqualTo(
                "id,createdAt,actorId,actorName,actorRole,action,targetType,targetId,reason,ip,detail");
        // Row 1: formula-neutralized actor name, RFC4180-quoted reason with embedded
        // newline, neutralized target id and quoted JSON detail containing commas/quotes.
        assertThat(lines[1]).startsWith("1,2026-12-22T10:00:00Z,"
                + "11111111-1111-1111-1111-111111111111,"
                + "\"'=HYPERLINK(\"\"http://evil\"\")\",ADMIN,USER_SUSPEND,USER,'-target,");
        assertThat(csv).contains("\"line1,\"\"quoted\"\"\nline2\"");
        assertThat(csv).contains("203.0.113.7,\"{");
        assertThat(csv).contains("\"\"note\"\":\"\"a,b\\\"\"c\\nd\"\"");
        assertThat(csv).contains("'=1+1");
        assertThat(csv).contains("'-2+3");
        assertThat(csv).contains("'+Command");
        assertThat(csv).contains("'@SUM(A1)");
        assertThat(csv).contains("'\ttabbed");
        assertThat(csv).contains("'\rcr");
        // Plain values are kept intact.
        assertThat(csv).contains(", leading space,");
        assertThat(csv).contains(",ok,");
        assertThat(csv.endsWith("\r\n")).isTrue();
    }

    @Test
    void neutralizesEveryFormulaTriggerAndEscapesQuotes() {
        assertThat(AdminAuditCsv.neutralizeFormula("=1")).isEqualTo("'=1");
        assertThat(AdminAuditCsv.neutralizeFormula("+1")).isEqualTo("'+1");
        assertThat(AdminAuditCsv.neutralizeFormula("-1")).isEqualTo("'-1");
        assertThat(AdminAuditCsv.neutralizeFormula("@x")).isEqualTo("'@x");
        assertThat(AdminAuditCsv.neutralizeFormula("\tx")).isEqualTo("'\tx");
        assertThat(AdminAuditCsv.neutralizeFormula("\rx")).isEqualTo("'\rx");
        assertThat(AdminAuditCsv.neutralizeFormula("plain")).isEqualTo("plain");
        assertThat(AdminAuditCsv.neutralizeFormula("")).isEmpty();
        // A formula trigger after leading whitespace is neutralized too, while
        // ordinary leading whitespace remains untouched.
        assertThat(AdminAuditCsv.neutralizeFormula(" =1+1")).isEqualTo("' =1+1");
        assertThat(AdminAuditCsv.neutralizeFormula("   +SUM(A1)")).isEqualTo("'   +SUM(A1)");
        assertThat(AdminAuditCsv.neutralizeFormula("\n@cmd")).isEqualTo("'\n@cmd");
        assertThat(AdminAuditCsv.neutralizeFormula("\u00a0=1+1")).isEqualTo("'\u00a0=1+1");
        assertThat(AdminAuditCsv.neutralizeFormula(" - text")).isEqualTo("' - text");
        assertThat(AdminAuditCsv.neutralizeFormula(" leading space")).isEqualTo(" leading space");
        assertThat(AdminAuditCsv.neutralizeFormula("   ")).isEqualTo("   ");

        assertThat(AdminAuditCsv.escape("a,b")).isEqualTo("\"a,b\"");
        assertThat(AdminAuditCsv.escape("a\"b")).isEqualTo("\"a\"\"b\"");
        assertThat(AdminAuditCsv.escape("a\r\nb")).isEqualTo("\"a\r\nb\"");
        assertThat(AdminAuditCsv.escape("plain")).isEqualTo("plain");
    }

    @Test
    void rendersEmptyDetailAsEmptyCellAndNoEntriesAsHeaderOnly() {
        String one = AdminAuditCsv.render(List.of(entry(1, null, null, null, null)), objectMapper);
        String[] oneLines = one.split("\r\n");
        assertThat(oneLines).hasSize(2);
        assertThat(oneLines[1])
                .isEqualTo("1,2026-12-22T10:00:00Z,11111111-1111-1111-1111-111111111111,"
                        + ",ADMIN,USER_SUSPEND,USER,,,203.0.113.7,");

        String empty = AdminAuditCsv.render(List.of(), objectMapper);
        assertThat(empty).isEqualTo(
                "id,createdAt,actorId,actorName,actorRole,action,targetType,targetId,reason,ip,detail\r\n");
    }

    @Test
    void utf8LengthMatchesEncodedBytesWithoutSurrogateDrift() {
        String[] samples = {
                "",
                "plain ascii",
                "Nguyễn Văn Sơn — kiểm duyệt",
                "emoji \uD83D\uDE00 and \uD83C\uDDEE\uD83C\uDDF3",
                "unpaired \uD83D high and \uDE00 low",
        };
        for (String sample : samples) {
            assertThat(AdminAuditCsv.utf8Length(sample))
                    .as("utf8 length of %s", sample)
                    .isEqualTo(sample.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        }
        StringBuilder buffer = new StringBuilder("prefix-").append("Tiếng Việt \uD83D\uDE00");
        int offset = "prefix-".length();
        assertThat(AdminAuditCsv.utf8Length(buffer, offset, buffer.length()))
                .isEqualTo("Tiếng Việt \uD83D\uDE00"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
    }

    @Test
    void appendRowsReturnsUtf8BytesAppendedForIncrementalBudgeting() {
        StringBuilder out = new StringBuilder(AdminAuditCsv.headerLine());
        long headerBytes = AdminAuditCsv.utf8Length(out);
        assertThat(headerBytes).isEqualTo(AdminAuditCsv.headerLine().length());

        long first = AdminAuditCsv.appendRows(out,
                List.of(entry(1, "Nguyễn", "Lý do", null, null)), objectMapper);
        long total = AdminAuditCsv.utf8Length(out);
        assertThat(first).isEqualTo(total - headerBytes).isPositive();

        long second = AdminAuditCsv.appendRows(out,
                List.of(entry(2, "emoji \uD83D\uDE00", "ok", null, null)), objectMapper);
        assertThat(second).isEqualTo(AdminAuditCsv.utf8Length(out) - total).isPositive();
        assertThat(AdminAuditCsv.utf8Length(out, 0, 0)).isZero();
    }
}
