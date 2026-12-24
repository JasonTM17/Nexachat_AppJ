package com.nexachat.rag.model;

import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.engine.support.Tokenizer;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;
import com.nexachat.rag.support.RagQuestionNormalizer;
/** A subject identifier such as "dock 17", distinct from an unrelated number in the same message. */
public record RagNumberedSubject(String label, String number) {
    private static final Pattern EN = mentions("room|classroom|locker|dock|gate|hall|building|floor|bay|platform|suite");
    private static final Pattern VI = mentions("phòng|phong|tủ|tu|bến|ben|cổng|cong|sảnh|sanh|kho|tầng|tang");

    private static Pattern mentions(String labels) {
        return Pattern.compile("(?<![\\p{L}\\p{N}])(" + labels + ") (?:# ?)?([0-9]{1,8})"
                + "(?![\\p{L}\\p{N}]|[.,:][0-9]|[/\\p{Pd}][\\p{L}\\p{N}])");
    }

    public static Set<RagNumberedSubject> in(String text, SummaryLanguage language) {
        Pattern pattern = language == SummaryLanguage.VI ? VI : EN;
        var matcher = pattern.matcher(RagQuestionNormalizer.normalizeForCache(text));
        Set<RagNumberedSubject> found = new LinkedHashSet<>();
        while (matcher.find()) {
            found.add(new RagNumberedSubject(Tokenizer.foldForMatching(matcher.group(1)), matcher.group(2)));
        }
        return found;
    }

    public static boolean matches(String statement, SummaryLanguage language, Set<RagNumberedSubject> expected) {
        if (expected.isEmpty()) {
            return true;
        }
        Set<RagNumberedSubject> actual = in(statement, language);
        return actual.containsAll(expected) && actual.stream().noneMatch(mention ->
                !expected.contains(mention) && expected.stream().anyMatch(requested -> requested.label().equals(mention.label())));
    }
}
