package com.nexachat.admin.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import com.nexachat.admin.service.AdminAuditService;
/**
 * RFC 4180 CSV rendering for the append-only audit log export.
 *
 * <p>Only fields already exposed by the audit list are written; detail is the
 * stored JSON object. String cells starting with a spreadsheet formula trigger
 * ({@code =}, {@code +}, {@code -}, {@code @}, tab or carriage return) - also
 * when the trigger follows leading whitespace - are prefixed with an apostrophe
 * so spreadsheet apps treat them as inert text.
 */
public final class AdminAuditCsv {

    static final List<String> HEADERS = List.of(
            "id", "createdAt", "actorId", "actorName", "actorRole", "action",
            "targetType", "targetId", "reason", "ip", "detail");

    private static final String LINE_END = "\r\n";

    private AdminAuditCsv() {
    }

    public static String render(List<AdminAuditService.Entry> entries, ObjectMapper objectMapper) {
        StringBuilder out = new StringBuilder();
        appendRows(out, entries, objectMapper);
        return out.toString();
    }

    /** Header row including the trailing CRLF, for chunked export assembly. */
    public static String headerLine() {
        StringBuilder out = new StringBuilder();
        appendRow(out, HEADERS, false);
        return out.toString();
    }

    /** Appends the header (when the buffer is empty) followed by each row. */
    public static void appendRows(StringBuilder out, List<AdminAuditService.Entry> entries,
                                  ObjectMapper objectMapper) {
        if (out.isEmpty()) {
            appendRow(out, HEADERS, false);
        }
        for (AdminAuditService.Entry entry : entries) {
            appendRow(out, List.of(
                    Long.toString(entry.id()),
                    instant(entry.createdAt()),
                    entry.actorId() == null ? "" : entry.actorId().toString(),
                    nullToEmpty(entry.actorName()),
                    nullToEmpty(entry.actorRole()),
                    nullToEmpty(entry.action()),
                    nullToEmpty(entry.targetType()),
                    nullToEmpty(entry.targetId()),
                    nullToEmpty(entry.reason()),
                    nullToEmpty(entry.ip()),
                    detailJson(entry.detail(), objectMapper)), true);
        }
    }

    private static void appendRow(StringBuilder out, List<String> cells, boolean neutralize) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            String value = cells.get(i);
            if (neutralize) {
                value = neutralizeFormula(value);
            }
            out.append(escape(value));
        }
        out.append(LINE_END);
    }

    private static String instant(Instant value) {
        return value == null ? "" : value.toString();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    /** Prefix an apostrophe when a spreadsheet would interpret the cell as a formula. */
    static String neutralizeFormula(String value) {
        if (value.isEmpty()) {
            return value;
        }
        if (isFormulaTrigger(value.charAt(0))) {
            return "'" + value;
        }
        // Some importers trim leading whitespace before classifying a cell;
        // neutralize a trigger at the first non-whitespace character too.
        int index = 0;
        while (index < value.length()) {
            char current = value.charAt(index);
            if (!Character.isWhitespace(current) && !Character.isSpaceChar(current)) {
                break;
            }
            index++;
        }
        if (index > 0 && index < value.length() && isFormulaTrigger(value.charAt(index))) {
            return "'" + value;
        }
        return value;
    }

    private static boolean isFormulaTrigger(char value) {
        return value == '=' || value == '+' || value == '-' || value == '@'
                || value == '\t' || value == '\r';
    }

    /** RFC 4180 quoting: wrap fields containing comma, quote, CR or LF and double quotes. */
    static String escape(String value) {
        if (value.indexOf(',') < 0 && value.indexOf('"') < 0
                && value.indexOf('\n') < 0 && value.indexOf('\r') < 0) {
            return value;
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private static String detailJson(Map<String, Object> detail, ObjectMapper objectMapper) {
        if (detail == null) {
            return "";
        }
        try {
            return objectMapper.writeValueAsString(detail);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize audit detail", e);
        }
    }
}
