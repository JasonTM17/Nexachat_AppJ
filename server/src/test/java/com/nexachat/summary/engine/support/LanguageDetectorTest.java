package com.nexachat.summary.engine.support;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import com.nexachat.summary.engine.model.SummaryLanguage;
import com.nexachat.summary.engine.model.SummaryMessage;
import com.nexachat.summary.engine.model.SummaryWindow;
public class LanguageDetectorTest {

    @Test
    public void vietnameseDiacriticsAndStopWordsSelectVietnamese() {
        SummaryWindow window = new SummaryWindow(java.util.List.of(
                new SummaryMessage("m1", 1, "u1", "An", "Nhóm sẽ chốt việc ngày mai")));

        assertEquals(SummaryLanguage.VI, LanguageDetector.detect(window));
    }

    @Test
    public void englishTextSelectsEnglishAndNullMessagesAreSkipped() {
        SummaryWindow window = new SummaryWindow(Arrays.asList(
                null,
                new SummaryMessage("m1", 1, "u1", "An", "The team will review the budget")));

        assertEquals(SummaryLanguage.EN, LanguageDetector.detect(window));
    }

    @Test
    public void emptyWindowFallsBackToEnglish() {
        assertEquals(SummaryLanguage.EN, LanguageDetector.detect(new SummaryWindow(java.util.List.of())));
    }
}
