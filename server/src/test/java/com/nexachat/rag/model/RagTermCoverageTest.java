package com.nexachat.rag.model;

import com.nexachat.summary.model.SummaryLanguage;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
public class RagTermCoverageTest {
    @Test
    public void onlyUsesShortFuzzyTermsWhenEnabled() {
        var terms = List.of("desk");
        assertThat(new RagTermCoverage(SummaryLanguage.EN, terms, false, false, false)
                .covers("desK", 1)).isTrue();
        assertThat(new RagTermCoverage(SummaryLanguage.EN, terms, false, false, false)
                .covers("deks", 1)).isFalse();
        assertThat(new RagTermCoverage(SummaryLanguage.EN, terms, false, false, true)
                .covers("deks", 1)).isTrue();
    }

    @Test
    public void gradedWindowCannotBorrowTermsFromUnrelatedMessages() {
        var coverage = new RagTermCoverage(SummaryLanguage.EN,
                List.of("budget", "travel", "winter"), false, false, false);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        var terms = Map.of(second, Set.of("winter"));
        assertThat(coverage.graded("travel budget", first, null, 0.6, terms)).isFalse();
        assertThat(coverage.graded("travel budget", first, second, 0.6, terms)).isTrue();
    }
}
