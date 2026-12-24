package com.nexachat.rag.support;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.nexachat.rag.model.RagLlmAnswer;
import com.nexachat.rag.model.RagMessage;
/**
 * Last-resort check for provider-first answers: the reply must cite at least one
 * supplied message and may not invent numbers. Every maximal numeric value in the
 * answer (raw digit runs such as "9", "20/12" or "HoaMai2026", thousands-grouped
 * amounts such as "2.000.000", scaled numerals, clock times and Vietnamese number
 * words) has to occur in a faithful form inside the cited messages, the question,
 * or a canonical numeric equivalence of them (for example "3 giờ chiều" and
 * "15:00", "2 triệu" and "2.000.000", "hai mươi triệu" and "20.000.000",
 * "ba kỹ sư" and "3 kỹ sư", "19h30" and "19:30").
 *
 * <p>Runs are still compared as maximal sequences, so "40" is not grounded by
 * "402" and a run inside "1900" does not ground "19". Three numeric shapes never
 * carry information the model could invent: anonymized sender labels such as
 * "U2" are identifiers, so their digits are excluded; leading zeros are
 * formatting ("09" and "9" name the same value), so runs compare zero-stripped;
 * and a zero-only clock padding is handled by the clock equivalence.</p>
 */
public final class RagProviderFirstGrounding {

    private static final Pattern DIGIT_RUN = Pattern.compile("\\d+");
    private static final Pattern SENDER_LABEL_TOKEN = Pattern.compile("\\b[Uu]\\d+\\b");
    private static final Pattern LETTER_TOKEN = Pattern.compile("[\\p{L}]+");
    private static final String VIETNAMESE_PERIOD =
            "sáng|sang|trưa|trua|chiều|chieu|tối|toi|đêm|dem|am|pm";
    private static final String CLOCK_TIME =
            "(?:(?<![\\p{L}\\p{N}])(?<leadingPeriod>" + VIETNAMESE_PERIOD + ")"
                    + "\\s+(?:(?:nay|qua|mai|nữa|nua)\\s+)?(?:lúc\\s+|luc\\s+)?)?"
                    + "(?<![\\p{L}\\p{N}:])(?<hour>\\d{1,2})"
                    + "(?:"
                    + "\\s*[:hH]\\s*(?<minutesColon>\\d{1,2})?"
                    + "|\\s*(?:giờ|gio)\\s*(?:(?<minutesWord>\\d{1,2})(?!\\d))?"
                    + "|(?=\\s*(?:" + VIETNAMESE_PERIOD + ")(?![\\p{L}\\p{N}]))"
                    + ")"
                    + "(?:\\s*(?<period>" + VIETNAMESE_PERIOD + "))?"
                    + "(?![\\p{L}\\p{N}])";
    private static final Pattern CLOCK = Pattern.compile("(?iu)" + CLOCK_TIME);
    private static final Pattern GROUPED_NUMBER = Pattern.compile(
            "(?<![\\d\\p{L}])\\d{1,3}(?:[.,]\\d{3})+(?!\\d)");
    private static final String SCALE_SUFFIX =
            "nghìn|nghin|ngàn|ngan|triệu|trieu|tỷ|ty|tr|k";
    private static final Pattern SCALED_NUMBER = Pattern.compile(
            "(?iu)(?<![\\p{L}\\p{N}])(\\d+(?:[.,]\\d+)?)\\s*(" + SCALE_SUFFIX + ")(?![\\p{L}\\p{N}])");
    private static final Pattern ANSWER_VALUE = Pattern.compile(
            "(?iu)(?<clock>" + CLOCK_TIME + ")"
                    + "|(?<scaled>(?<![\\p{L}\\p{N}])(\\d+(?:[.,]\\d+)?)\\s*(?:" + SCALE_SUFFIX
                    + ")(?![\\p{L}\\p{N}]))"
                    + "|(?<grouped>(?<![\\d\\p{L}])\\d{1,3}(?:[.,]\\d{3})+(?!\\d))"
                    + "|(?<raw>\\d+)");

    private static final Map<String, String> EXACT_NUMBER_WORDS = Map.ofEntries(
            Map.entry("một", "mot"), Map.entry("mốt", "mot"),
            Map.entry("hai", "hai"), Map.entry("ba", "ba"),
            Map.entry("bốn", "bon"), Map.entry("tư", "tu"),
            Map.entry("năm", "nam"), Map.entry("lăm", "lam"),
            Map.entry("sáu", "sau"), Map.entry("bảy", "bay"),
            Map.entry("tám", "tam"), Map.entry("chín", "chin"),
            Map.entry("mười", "muoi"), Map.entry("trăm", "tram"),
            Map.entry("nghìn", "nghin"), Map.entry("ngàn", "ngan"),
            Map.entry("triệu", "trieu"), Map.entry("tỷ", "ty"),
            Map.entry("linh", "linh"), Map.entry("lẻ", "le"));
    private static final Map<String, String> FOLDED_NUMBER_WORDS = Map.ofEntries(
            Map.entry("mot", "mot"), Map.entry("hai", "hai"), Map.entry("ba", "ba"),
            Map.entry("bon", "bon"), Map.entry("tu", "tu"), Map.entry("nam", "nam"),
            Map.entry("lam", "lam"), Map.entry("sau", "sau"), Map.entry("bay", "bay"),
            Map.entry("tam", "tam"), Map.entry("chin", "chin"), Map.entry("muoi", "muoi"),
            Map.entry("tram", "tram"), Map.entry("nghin", "nghin"), Map.entry("ngan", "ngan"),
            Map.entry("trieu", "trieu"), Map.entry("ty", "ty"),
            Map.entry("linh", "linh"), Map.entry("le", "le"));
    /**
     * Follow words that make a standalone Vietnamese number word a quantity or measurement
     * rather than an ambiguous common word ("ba mẹ", "tư vấn", "một chút").
     */
    private static final Set<String> NUMERIC_FOLLOW_WORDS = Set.of(
            "nguoi", "ban", "con", "cai", "chiec", "cuon", "quyen", "to", "bo", "doi", "lan", "luot",
            "phan", "suat", "gio", "phut", "giay", "ngay", "tuan", "thang", "nam", "quy", "mua",
            "buoi", "sang", "trua", "chieu", "toi", "dem",
            "trieu", "nghin", "ngan", "tram", "muoi", "ty",
            "dong", "do", "usd", "vnd", "euro", "yen", "kg", "gam", "lit", "met", "km", "cm", "mm",
            "phong", "tang", "ghe", "ve", "cho", "mon", "bua", "ly", "chai", "hop", "goi", "tam",
            "manh", "man", "buoc", "vong", "diem", "trang", "muc", "loai", "khoa", "canh", "ky",
            "nhan", "vien", "chuyen", "ca", "dua", "bong", "can", "cay", "qua", "trai", "hat");
    private static final Map<String, Integer> UNITS = Map.ofEntries(
            Map.entry("mot", 1), Map.entry("hai", 2), Map.entry("ba", 3),
            Map.entry("bon", 4), Map.entry("tu", 4), Map.entry("nam", 5),
            Map.entry("lam", 5), Map.entry("sau", 6), Map.entry("bay", 7),
            Map.entry("tam", 8), Map.entry("chin", 9));

    private RagProviderFirstGrounding() {
    }

    public static boolean grounded(RagLlmAnswer answer, Map<UUID, RagMessage> messages, String question) {
        if (answer == null || answer.citationIds().isEmpty()) {
            return false;
        }
        GroundingForms forms = new GroundingForms();
        for (UUID citationId : answer.citationIds()) {
            RagMessage message = messages.get(citationId);
            if (message != null) {
                forms.collect(message.content());
            }
        }
        forms.collect(question);
        String answerText = answer.answer() == null ? "" : answer.answer();
        String scrubbed = SENDER_LABEL_TOKEN.matcher(answerText).replaceAll(" ");
        Matcher matcher = ANSWER_VALUE.matcher(scrubbed);
        while (matcher.find()) {
            if (matcher.group("clock") != null) {
                String clock = canonicalClock(matcher.group("clock"));
                if (clock == null || !forms.clocks.contains(clock)) {
                    return false;
                }
                continue;
            }
            if (matcher.group("scaled") != null) {
                Matcher scaled = SCALED_NUMBER.matcher(matcher.group("scaled"));
                String value = scaled.matches() ? scaledValue(scaled.group(1), scaled.group(2)) : null;
                if (value == null || !forms.numbers.contains(value)) {
                    return false;
                }
                continue;
            }
            if (matcher.group("grouped") != null) {
                String value = groupedValue(matcher.group("grouped"));
                if (value == null || !forms.numbers.contains(value)) {
                    return false;
                }
                continue;
            }
            String run = zeroStripped(matcher.group());
            if (!forms.rawRuns.contains(run) && !forms.numbers.contains(run)) {
                return false;
            }
        }
        return true;
    }

    private static final class GroundingForms {
        private final Set<String> rawRuns = new HashSet<>();
        private final Set<String> numbers = new HashSet<>();
        private final Set<String> clocks = new HashSet<>();

        private void collect(String text) {
            if (text == null || text.isEmpty()) {
                return;
            }
            Matcher raw = DIGIT_RUN.matcher(text);
            while (raw.find()) {
                rawRuns.add(zeroStripped(raw.group()));
            }
            Matcher grouped = GROUPED_NUMBER.matcher(text);
            while (grouped.find()) {
                String value = groupedValue(grouped.group());
                if (value != null) {
                    numbers.add(value);
                }
            }
            Matcher scaled = SCALED_NUMBER.matcher(text);
            while (scaled.find()) {
                String value = scaledValue(scaled.group(1), scaled.group(2));
                if (value != null) {
                    numbers.add(value);
                }
            }
            Matcher clock = CLOCK.matcher(text);
            while (clock.find()) {
                String value = canonicalClock(clock.group());
                if (value != null) {
                    clocks.add(value);
                }
            }
            collectVietnameseNumbers(text);
        }

        private void collectVietnameseNumbers(String text) {
            String normalized = Normalizer.normalize(text, Normalizer.Form.NFC);
            List<WordToken> words = new ArrayList<>();
            Matcher matcher = LETTER_TOKEN.matcher(normalized);
            while (matcher.find()) {
                String surface = matcher.group().toLowerCase(Locale.ROOT);
                String key = EXACT_NUMBER_WORDS.get(surface);
                boolean exact = key != null;
                if (key == null) {
                    String folded = fold(surface);
                    key = FOLDED_NUMBER_WORDS.get(folded);
                }
                words.add(new WordToken(matcher.start(), matcher.end(), surface, key, exact));
            }
            List<WordToken> sequence = new ArrayList<>();
            int sequenceEnd = -1;
            for (WordToken token : words) {
                if (token.key == null) {
                    String nextSurface = !sequence.isEmpty()
                            && normalized.substring(sequenceEnd, token.start).isBlank()
                            ? token.surface : null;
                    flush(sequence, nextSurface, numbers);
                    sequence = new ArrayList<>();
                    sequenceEnd = -1;
                    continue;
                }
                boolean adjacent = sequence.isEmpty()
                        || normalized.substring(sequenceEnd, token.start).isBlank();
                if (!adjacent) {
                    flush(sequence, null, numbers);
                    sequence = new ArrayList<>();
                    sequenceEnd = -1;
                }
                if (!sequence.isEmpty() && sequence.getLast().key.equals("muoi")
                        && token.key.equals("nam")) {
                    // "mười năm" / "hai mươi năm" means ten/twenty (years), not fifteen/twenty-five.
                    flush(sequence, "nam", numbers);
                    sequence = new ArrayList<>();
                    sequenceEnd = -1;
                    continue;
                }
                sequence.add(token);
                sequenceEnd = token.end;
            }
            flush(sequence, null, numbers);
        }

        private static void flush(List<WordToken> sequence, String nextSurface, Set<String> numbers) {
            if (sequence.isEmpty()) {
                return;
            }
            if (sequence.size() == 1) {
                WordToken only = sequence.getFirst();
                // "tư" is also a common non-numeric word ("tư nhân", "tư bản", "tư trang");
                // only compound numerals such as "hai mươi tư" may convert it.
                if (only.key.equals("tu") || !hasNumericContext(nextSurface)) {
                    return;
                }
                if (only.key.equals("nam") && nextSurface != null && nextSurface.equals("nay")) {
                    return;
                }
            }
            List<String> keys = new ArrayList<>(sequence.size());
            for (WordToken token : sequence) {
                keys.add(token.key);
            }
            Long value = parseVietnamese(keys);
            if (value != null) {
                numbers.add(Long.toString(value));
            }
        }

        private static boolean hasNumericContext(String followWord) {
            return followWord != null && NUMERIC_FOLLOW_WORDS.contains(fold(followWord));
        }
    }

    private static final class WordToken {
        private final int start;
        private final int end;
        private final String surface;
        private final String key;
        private final boolean exact;

        private WordToken(int start, int end, String surface, String key, boolean exact) {
            this.start = start;
            this.end = end;
            this.surface = surface;
            this.key = key;
            this.exact = exact;
        }
    }

    private static Long parseVietnamese(List<String> keys) {
        if (keys.isEmpty()) {
            return null;
        }
        long total = 0;
        List<String> group = new ArrayList<>();
        for (String key : keys) {
            long factor = switch (key) {
                case "nghin", "ngan" -> 1_000L;
                case "trieu" -> 1_000_000L;
                case "ty" -> 1_000_000_000L;
                default -> 0L;
            };
            if (factor > 0) {
                if (group.isEmpty()) {
                    return null;
                }
                Long value = parseVietnameseGroup(group);
                if (value == null) {
                    return null;
                }
                total += value * factor;
                group.clear();
            } else {
                group.add(key);
            }
        }
        if (!group.isEmpty()) {
            Long value = parseVietnameseGroup(group);
            if (value == null) {
                return null;
            }
            total += value;
        }
        return total > 0 ? total : null;
    }

    private static Long parseVietnameseGroup(List<String> keys) {
        int index = 0;
        int value = 0;
        int size = keys.size();
        Integer first = UNITS.get(keys.getFirst());
        if (first != null && size >= 2 && keys.get(1).equals("tram")) {
            value += first * 100;
            index = 2;
        } else if (keys.getFirst().equals("tram")) {
            return null;
        }
        if (index < size && (keys.get(index).equals("linh") || keys.get(index).equals("le"))) {
            index++;
        }
        if (index < size) {
            if (keys.get(index).equals("muoi")) {
                value += 10;
                index++;
                if (index < size) {
                    Integer unit = UNITS.get(keys.get(index));
                    if (unit == null) {
                        return null;
                    }
                    value += unit;
                    index++;
                }
            } else {
                Integer unit = UNITS.get(keys.get(index));
                if (unit == null) {
                    return null;
                }
                index++;
                if (index < size && keys.get(index).equals("muoi")) {
                    value += unit * 10;
                    index++;
                    if (index < size) {
                        Integer tail = UNITS.get(keys.get(index));
                        if (tail == null || keys.get(index).equals("nam")) {
                            return null;
                        }
                        value += tail;
                        index++;
                    }
                } else {
                    value += unit;
                }
            }
        }
        if (index != size) {
            return null;
        }
        return value > 0 ? (long) value : null;
    }

    private static String groupedValue(String raw) {
        String digits = raw.replace(".", "").replace(",", "");
        if (digits.isEmpty()) {
            return null;
        }
        return zeroStripped(digits);
    }

    private static String scaledValue(String baseRaw, String suffix) {
        if (baseRaw == null || suffix == null) {
            return null;
        }
        long factor = switch (suffix.toLowerCase(Locale.ROOT)) {
            case "k", "nghìn", "nghin", "ngàn", "ngan" -> 1_000L;
            case "tr", "triệu", "trieu" -> 1_000_000L;
            case "tỷ", "ty" -> 1_000_000_000L;
            default -> 0L;
        };
        if (factor == 0) {
            return null;
        }
        try {
            BigDecimal base = new BigDecimal(baseRaw.replace(',', '.'));
            BigDecimal value = base.multiply(BigDecimal.valueOf(factor)).setScale(0, RoundingMode.HALF_UP);
            return value.stripTrailingZeros().toPlainString();
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private static String canonicalClock(String clock) {
        Matcher matcher = Pattern.compile(CLOCK_TIME, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                .matcher(clock.strip());
        if (!matcher.matches()) {
            return null;
        }
        int hour;
        try {
            hour = Integer.parseInt(matcher.group("hour"));
        } catch (RuntimeException exception) {
            return null;
        }
        String minutesRaw = matcher.group("minutesColon") != null
                ? matcher.group("minutesColon") : matcher.group("minutesWord");
        int minutes = 0;
        if (minutesRaw != null) {
            try {
                minutes = Integer.parseInt(minutesRaw);
            } catch (RuntimeException exception) {
                return null;
            }
        }
        if (hour > 23 || minutes > 59) {
            return null;
        }
        String period = matcher.group("period") != null
                ? matcher.group("period") : matcher.group("leadingPeriod");
        if (period != null) {
            String folded = fold(period);
            boolean afternoon = folded.equals("chieu") || folded.equals("toi") || folded.equals("dem")
                    || folded.equals("pm");
            if (afternoon && hour < 12) {
                hour += 12;
            }
        }
        return hour + ":" + (minutes < 10 ? "0" : "") + minutes;
    }

    private static String fold(String text) {
        String decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "");
        return decomposed.replace('đ', 'd').replace('Đ', 'D').toLowerCase(Locale.ROOT);
    }

    private static String zeroStripped(String run) {
        int leading = 0;
        while (leading < run.length() - 1 && run.charAt(leading) == '0') {
            leading++;
        }
        return run.substring(leading);
    }
}
