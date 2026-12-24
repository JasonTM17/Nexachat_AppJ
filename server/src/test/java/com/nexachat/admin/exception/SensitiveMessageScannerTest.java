package com.nexachat.admin.exception;

import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import com.nexachat.admin.dto.AlertRuleRow;
import com.nexachat.admin.support.TextNormalizer;
/**
 * Keyword matches are found in the folded/leet views but reported against the
 * ORIGINAL text: the fold collapses whitespace runs and trims the edges, so a
 * folded offset names the wrong span in the original and the alert snippet
 * brackets the wrong evidence. These cases pin the mapping back.
 */
public class SensitiveMessageScannerTest {

    private final SensitiveMessageScanner scanner = new SensitiveMessageScanner();

    private static AlertRuleRow keywordRule(String pattern) {
        return new AlertRuleRow(UUID.randomUUID(), "probe", "SELF_HARM", "HIGH",
                "KEYWORD", pattern, "any", false, true, null, null, null, null);
    }

    @Test
    public void keywordOffsetLandsOnTheOriginalPhrase() {
        // Leading spaces and a widened gap shift folded indices away from
        // original indices; the flagged phrase sits at original index 46.
        String content = "    nhắn tin linh tinh        tự tử là điều đáng buồn";
        int phraseAt = content.indexOf("tự tử");

        List<SensitiveMessageScanner.Match> matches =
                scanner.scan(content, List.of(keywordRule("tự tử")));

        assertThat(matches).hasSize(1);
        SensitiveMessageScanner.Match match = matches.get(0);
        assertThat(match.offset()).isEqualTo(phraseAt);
        assertThat(content.substring(match.offset(), match.offset() + match.length()))
                .isEqualTo("tự tử");
    }

    @Test
    public void keywordSnippetBracketsTheFlaggedPhrase() {
        String content = "chào bạn   hôm nay      trời đẹp        tự tử không phải lời giải";
        int phraseAt = content.indexOf("tự tử");

        List<SensitiveMessageScanner.Match> matches =
                scanner.scan(content, List.of(keywordRule("tự tử")));

        String snippet = scanner.snippet(content, matches.get(0), 120);
        assertThat(snippet).contains("tự tử");
        assertThat(snippet).doesNotContain("…chào bạn");
        assertThat(matches.get(0).offset()).isEqualTo(phraseAt);
    }

    @Test
    public void leetMatchOffsetIsMappedBackToTheOriginalText() {
        String content = "   đừng   s3nd   tiền cho ai đó";

        List<SensitiveMessageScanner.Match> matches =
                scanner.scan(content, List.of(keywordRule("send")));

        assertThat(matches).hasSize(1);
        SensitiveMessageScanner.Match match = matches.get(0);
        assertThat(content.substring(match.offset(), match.offset() + match.length()))
                .isEqualTo("s3nd");
    }

    @Test
    public void matchAtTheFoldedEndMapsToTheOriginalEnd() {
        String content = "loạn xa xà      tự   tử";
        int phraseAt = content.indexOf("tự");

        List<SensitiveMessageScanner.Match> matches =
                scanner.scan(content, List.of(keywordRule("tự tử")));

        assertThat(matches).hasSize(1);
        SensitiveMessageScanner.Match match = matches.get(0);
        assertThat(match.offset()).isEqualTo(phraseAt);
        assertThat(content.substring(match.offset(), match.offset() + match.length()))
                .isEqualTo("tự   tử");
    }

    @Test
    public void foldViewLengthSpansOriginalWhitespaceRuns() {
        // Folded "tu tu" from original "tự  tử" (two-space run): the offsets
        // carry each folded char's original start plus a trailing sentinel.
        assertThat(new TextNormalizer.FoldedView("tu tu", new int[]{0, 1, 2, 4, 5, 6})
                .originalLength(0, 5))
                .isEqualTo(6);
    }

    private static AlertRuleRow regexRule(String pattern) {
        return new AlertRuleRow(UUID.randomUUID(), "probe", "SELF_HARM", "HIGH",
                "REGEX", pattern, "any", false, true, null, null, null, null);
    }

    // ------------------------------------------------- B-M1 write-time ReDoS shapes

    @Test
    public void validatePattern_rejectsLookaroundsDeepNestingExcessiveQuantifiersAndAlternationInQuantifiedGroups() {
        SensitiveMessageScanner scanner = new SensitiveMessageScanner();
        for (String evil : new String[] {
                "(?=secret)word",            // lookahead
                "word(?!x)",                  // negative lookahead
                "(?<=a)b",                    // lookbehind
                "(a|a)+",                    // overlapping alternation in quantified group
                "(ab|a)+$",                  // overlapping alternation, quantified
                "(((a)))",                   // group depth 3
                "a*a*a*a*a*a*a*",            // 7 quantifiers
                ".*.*",                      // adjacent unbounded wildcards
                "\\d+\\d+",                  // repeated unbounded character classes
                "[a-z]+[0-9]*"               // repeated character classes, one unbounded
        }) {
            assertThatThrownBy(() -> scanner.validatePattern("REGEX", evil))
                    .as("pattern %s must be rejected", evil)
                    .isInstanceOf(ApiException.class);
        }
    }

    @Test
    public void validatePattern_acceptsBenignBoundedShapes() {
        SensitiveMessageScanner scanner = new SensitiveMessageScanner();
        for (String benign : new String[] {
                "invoice\\s*#?\\d{1,4}",
                "(ab|cd)\\d{2}",
                "[A-Z]{2}\\d{3}",
                "a+b"
        }) {
            assertThatCode(() -> scanner.validatePattern("REGEX", benign))
                    .as("pattern %s must be accepted", benign)
                    .doesNotThrowAnyException();
        }
    }

    // ------------------------------------------------- B-M1 runtime step budget

    @Test
    public void scan_abortsWorstCaseBacktrackingRuleInBoundedTime() {
        SensitiveMessageScanner scanner = new SensitiveMessageScanner();
        // Persisted before the stricter write-time validation: still must not
        // hang. The required trailing 'b' is absent, which is the
        // exponential-backtracking case.
        AlertRuleRow evil = regexRule("(a+)+b");
        String content = "a".repeat(SensitiveMessageScanner.MAX_SCAN_CHARS);

        long start = System.nanoTime();
        List<SensitiveMessageScanner.Match> matches = assertTimeoutPreemptively(
                Duration.ofSeconds(10),
                () -> scanner.scan(content, List.of(evil)));
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

        assertThat(matches).isEmpty();
        // The 10 s assertTimeout above is the regression gate (the old code
        // hangs forever); the wall-clock bound must tolerate a loaded test JVM.
        assertThat(elapsedMs)
                .as("step-bounded scan must abort in bounded CPU, not hang")
                .isLessThan(1_000L);
    }

    @Test
    public void scan_stillMatchesBenignRegexRule() {
        SensitiveMessageScanner scanner = new SensitiveMessageScanner();
        AlertRuleRow rule = regexRule("invoice\\s*#?\\d{1,4}");

        List<SensitiveMessageScanner.Match> matches =
                scanner.scan("please pay invoice #4242 now", List.of(rule));

        assertThat(matches).hasSize(1);
        assertThat("please pay invoice #4242 now".substring(
                matches.get(0).offset(), matches.get(0).offset() + matches.get(0).length()))
                .isEqualTo("invoice #4242");
    }
}
