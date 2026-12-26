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

    /**
     * Appends the header (when the buffer is empty) followed by each row.
     *
     * @return UTF-8 byte length of the appended text, so chunked exports can
     *         enforce the content budget without allocating an encoded copy
     */
    public static long appendRows(StringBuilder out, List<AdminAuditService.Entry> entries,
                                  ObjectMapper objectMapper) {
        int start = out.length();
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
        return utf8Length(out, start, out.length());
    }

    /** UTF-8 encoded length of {@code value} without allocating an encoded copy. */
    public static long utf8Length(CharSequence value) {
        return utf8Length(value, 0, value.length());
    }

    /**
     * UTF-8 encoded length of the {@code [start, end)} slice, matching
     * {@code value.subSequence(start, end).toString().getBytes(UTF_8).length}
     * including the encoder's replacement of unpaired surrogates.
     */
    public static long utf8Length(CharSequence value, int start, int end) {
        long bytes = 0;
        int index = start;
        while (index < end) {
            char current = value.charAt(index);
            if (current < 0x80) {
                bytes += 1;
            } else if (current < 0x800) {
                bytes += 2;
            } else if (Character.isHighSurrogate(current)
                    && index + 1 < end
                    && Character.isLowSurrogate(value.charAt(index + 1))) {
                bytes += 4;
                index++;
            } else if (Character.isSurrogate(current)) {
                // Malformed surrogate: the JDK UTF-8 encoder emits one '?' byte.
                bytes += 1;
            } else {
                bytes += 3;
            }
            index++;
        }
        return bytes;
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
